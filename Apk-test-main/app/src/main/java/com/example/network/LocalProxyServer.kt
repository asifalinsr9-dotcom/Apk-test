package com.example.network

import android.util.Base64
import com.example.data.ProxyEntity
import com.example.data.ProxyProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.random.Random

/**
 * Local loopback HTTP/CONNECT proxy server on 127.0.0.1 that bridges Android WebView traffic
 * to upstream HTTP, HTTPS (TLS), and SOCKS5 proxies with automatic failover across live proxies.
 */
class LocalProxyServer {
    private val relayDispatcher = Executors.newCachedThreadPool().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + relayDispatcher)
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    private val userAgentToProxy = ConcurrentHashMap<String, ProxyEntity>()
    private val livePool = CopyOnWriteArrayList<ProxyEntity>()
    private val distinctIpPool = CopyOnWriteArrayList<ProxyEntity>()
    private val slotPinnedProxies = ConcurrentHashMap<Int, ProxyEntity>()
    private val slotServers = ConcurrentHashMap<Int, ServerSocket>()
    private val slotAcceptJobs = ConcurrentHashMap<Int, Job>()
    private val rrIndex = AtomicInteger(0)
    private val routedCounter = AtomicLong(0L)

    private val _port = MutableStateFlow<Int?>(null)
    val port: StateFlow<Int?> = _port.asStateFlow()

    private val _requestsRouted = MutableStateFlow(0L)
    val requestsRouted: StateFlow<Long> = _requestsRouted.asStateFlow()

    @Volatile
    var strictSingleMode: Boolean = false

    fun updateRoutingTable(
        proxies: List<ProxyEntity>,
        uaMappings: Map<String, ProxyEntity>
    ) {
        livePool.clear()
        livePool.addAll(proxies)
        userAgentToProxy.clear()
        userAgentToProxy.putAll(uaMappings)

        // Build a deduplicated pool ordered by unique exit IP so consecutive requests spread across locations
        val seenIps = HashSet<String>()
        val deduped = mutableListOf<ProxyEntity>()
        val duplicates = mutableListOf<ProxyEntity>()
        val combined = (uaMappings.values + proxies).distinctBy { it.credentialKey }
        for (p in combined) {
            val ip = p.exitIp?.trim().orEmpty()
            if (ip.isEmpty() || seenIps.add(ip)) {
                deduped.add(p)
            } else {
                duplicates.add(p)
            }
        }
        distinctIpPool.clear()
        distinctIpPool.addAll(deduped.ifEmpty { duplicates })
    }

    fun start(): Int {
        serverSocket?.let { existing ->
            if (!existing.isClosed) return existing.localPort
        }
        val server = ServerSocket(0, 128, InetAddress.getByName("127.0.0.1"))
        serverSocket = server
        val boundPort = server.localPort
        _port.value = boundPort
        routedCounter.set(0L)
        _requestsRouted.value = 0L

        acceptJob = scope.launch {
            while (isActive && !server.isClosed) {
                try {
                    val client = server.accept()
                    launch { handleClient(client) }
                } catch (_: Throwable) {
                    if (server.isClosed) break
                }
            }
        }
        return boundPort
    }

    fun registerSlotProxy(slotIdx: Int, proxy: ProxyEntity): Int {
        slotPinnedProxies[slotIdx] = proxy
        slotServers[slotIdx]?.let { existing ->
            if (!existing.isClosed) return existing.localPort
        }
        val server = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
        slotServers[slotIdx] = server
        slotAcceptJobs[slotIdx]?.cancel()
        slotAcceptJobs[slotIdx] = scope.launch {
            while (isActive && !server.isClosed) {
                try {
                    val client = server.accept()
                    launch { handleClient(client, pinnedSlotIdx = slotIdx) }
                } catch (_: Throwable) {
                    if (server.isClosed) break
                }
            }
        }
        return server.localPort
    }

    fun unregisterSlotProxy(slotIdx: Int) {
        slotPinnedProxies.remove(slotIdx)
        slotAcceptJobs.remove(slotIdx)?.cancel()
        runCatching { slotServers.remove(slotIdx)?.close() }
    }

    internal fun getPinnedProxyForSlot(slotIdx: Int): ProxyEntity? = slotPinnedProxies[slotIdx]

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        slotAcceptJobs.values.forEach { it.cancel() }
        slotAcceptJobs.clear()
        slotServers.values.forEach { srv -> runCatching { srv.close() } }
        slotServers.clear()
        slotPinnedProxies.clear()
        _port.value = null
        userAgentToProxy.clear()
        livePool.clear()
        distinctIpPool.clear()
    }

    internal fun buildCandidateList(userAgent: String?): List<ProxyEntity> {
        val uniquePool = distinctIpPool.toList()
        val fallbackPool = livePool.toList()
        val activePool = if (uniquePool.isNotEmpty()) uniquePool else fallbackPool
        if (activePool.isEmpty()) return emptyList()

        val ordered = mutableListOf<ProxyEntity>()
        val matched = if (!userAgent.isNullOrBlank()) userAgentToProxy[userAgent] else null
        if (matched != null) {
            if (strictSingleMode) {
                return listOf(matched)
            }
            ordered.add(matched)
        }

        // Strict atomic round-robin across unique exit-IP proxies so HTTPS CONNECT tunnels
        // (which may omit custom WebView User-Agent headers) never pile onto a single proxy/location.
        val size = activePool.size
        val startIdx = Math.floorMod(rrIndex.getAndIncrement(), size)
        for (offset in 0 until size) {
            val cand = activePool[(startIdx + offset) % size]
            if (ordered.none { it.credentialKey == cand.credentialKey }) {
                ordered.add(cand)
            }
        }
        for (cand in fallbackPool) {
            if (ordered.size >= 5) break
            if (ordered.none { it.credentialKey == cand.credentialKey }) {
                ordered.add(cand)
            }
        }
        return ordered.take(5)
    }

    private suspend fun handleClient(clientSocket: Socket, pinnedSlotIdx: Int? = null) {
        clientSocket.use { client ->
            try {
                client.soTimeout = 45000
                val clientIn = BufferedInputStream(client.getInputStream())
                val clientOut = client.getOutputStream()

                val rawHeader = ProxyChecker.readHttpHeaderBlock(clientIn)
                if (rawHeader.isBlank()) return

                val lines = rawHeader.split("\r\n").filter { it.isNotEmpty() }
                if (lines.isEmpty()) return

                val requestLine = lines.first()
                val parts = requestLine.split(' ')
                if (parts.size < 3) return
                val method = parts[0].uppercase()
                val target = parts[1]

                var userAgent: String? = null
                for (i in 1 until lines.size) {
                    val line = lines[i]
                    if (line.startsWith("User-Agent:", ignoreCase = true)) {
                        userAgent = line.substringAfter(':').trim()
                        break
                    }
                }

                // Strictly pin slot traffic to ONLY that slot's assigned proxy/location (zero cross-city leakage)
                val candidates = if (pinnedSlotIdx != null) {
                    slotPinnedProxies[pinnedSlotIdx]?.let { listOf(it) }
                        ?: if (strictSingleMode) emptyList() else buildCandidateList(userAgent)
                } else {
                    buildCandidateList(userAgent)
                }
                _requestsRouted.value = routedCounter.incrementAndGet()

                if (method == "CONNECT") {
                    handleConnect(target, client, clientIn, clientOut, candidates)
                } else {
                    handlePlainHttp(method, target, lines, client, clientIn, clientOut, candidates)
                }
            } catch (_: Throwable) {
                // Socket closed or upstream unreachable
            }
        }
    }

    private suspend fun handleConnect(
        target: String,
        clientSocket: Socket,
        clientIn: InputStream,
        clientOut: OutputStream,
        candidates: List<ProxyEntity>
    ) {
        val hostPort = target.split(':')
        val destHost = hostPort[0]
        val destPort = hostPort.getOrNull(1)?.toIntOrNull() ?: 443

        var remoteSocket: Socket? = null
        if (candidates.isEmpty()) {
            remoteSocket = Socket().apply {
                connect(InetSocketAddress(destHost, destPort), 12000)
                soTimeout = 35000
            }
        } else {
            for (candidate in candidates) {
                try {
                    remoteSocket = openConnectTunnel(candidate, destHost, destPort)
                    break
                } catch (_: Throwable) {
                    // Failover to next live proxy candidate
                }
            }
        }

        val remote = remoteSocket ?: return
        remote.use { tunnel ->
            clientOut.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.US_ASCII))
            clientOut.flush()
            relayBidirectional(clientSocket, clientIn, clientOut, tunnel.getInputStream(), tunnel.getOutputStream(), tunnel)
        }
    }

    private fun openConnectTunnel(
        upstream: ProxyEntity,
        destHost: String,
        destPort: Int
    ): Socket {
        return when (upstream.protocolEnum) {
            ProxyProtocol.HTTP -> {
                val tcp = Socket()
                tcp.connect(InetSocketAddress(upstream.host, upstream.port), 12000)
                tcp.soTimeout = 60000
                try {
                    sendHttpConnectHandshake(tcp.getInputStream(), tcp.getOutputStream(), upstream, destHost, destPort)
                    tcp
                } catch (t: Throwable) {
                    runCatching { tcp.close() }
                    throw t
                }
            }
            ProxyProtocol.HTTPS -> {
                val tcp = Socket()
                tcp.connect(InetSocketAddress(upstream.host, upstream.port), 12000)
                tcp.soTimeout = 60000
                val sslFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
                val tls = sslFactory.createSocket(tcp, upstream.host, upstream.port, true) as SSLSocket
                tls.soTimeout = 60000
                try {
                    tls.startHandshake()
                    sendHttpConnectHandshake(tls.inputStream, tls.outputStream, upstream, destHost, destPort)
                    tls
                } catch (t: Throwable) {
                    runCatching { tls.close() }
                    throw t
                }
            }
            ProxyProtocol.SOCKS5 -> {
                val tcp = Socket()
                tcp.connect(InetSocketAddress(upstream.host, upstream.port), 12000)
                tcp.soTimeout = 60000
                try {
                    ProxyChecker.performSocks5Handshake(
                        input = tcp.getInputStream(),
                        out = tcp.getOutputStream(),
                        targetHost = destHost,
                        targetPort = destPort,
                        username = upstream.username,
                        password = upstream.password
                    )
                    tcp
                } catch (t: Throwable) {
                    runCatching { tcp.close() }
                    throw t
                }
            }
        }
    }

    private fun sendHttpConnectHandshake(
        remoteIn: InputStream,
        remoteOut: OutputStream,
        upstream: ProxyEntity,
        destHost: String,
        destPort: Int
    ) {
        val req = buildString {
            append("CONNECT $destHost:$destPort HTTP/1.1\r\n")
            append("Host: $destHost:$destPort\r\n")
            if (upstream.username.isNotEmpty() || upstream.password.isNotEmpty()) {
                val token = Base64.encodeToString(
                    "${upstream.username}:${upstream.password}".toByteArray(Charsets.UTF_8),
                    Base64.NO_WRAP
                )
                append("Proxy-Authorization: Basic $token\r\n")
            }
            append("Proxy-Connection: keep-alive\r\n\r\n")
        }
        remoteOut.write(req.toByteArray(Charsets.US_ASCII))
        remoteOut.flush()

        val header = readRawHttpHeaderBlock(remoteIn)
        val statusLine = header.lineSequence().firstOrNull().orEmpty()
        val code = statusLine.split(' ').getOrNull(1)?.toIntOrNull()
        if (code !in 200..299) {
            throw IllegalStateException("Upstream proxy CONNECT failed: $statusLine")
        }
    }

    private fun readRawHttpHeaderBlock(input: InputStream): String {
        val baos = ByteArrayOutputStream()
        var prev1 = -1
        var prev2 = -1
        var prev3 = -1
        while (true) {
            val b = input.read()
            if (b == -1) break
            baos.write(b)
            if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) {
                break
            }
            if (baos.size() > 32768) break
            prev3 = prev2
            prev2 = prev1
            prev1 = b
        }
        return baos.toString(Charsets.ISO_8859_1.name())
    }

    private suspend fun handlePlainHttp(
        method: String,
        target: String,
        headerLines: List<String>,
        clientSocket: Socket,
        clientIn: InputStream,
        clientOut: OutputStream,
        candidates: List<ProxyEntity>
    ) {
        val uri = runCatching { URI(target) }.getOrNull()
        val hostHeader = headerLines.firstOrNull { it.startsWith("Host:", ignoreCase = true) }
            ?.substringAfter(':')?.trim()
        val destHost = uri?.host ?: hostHeader?.substringBefore(':') ?: return
        val destPort = if (uri != null && uri.port > 0) uri.port
        else hostHeader?.substringAfter(':', "")?.toIntOrNull() ?: 80

        val pathAndQuery = buildString {
            append(uri?.rawPath?.takeIf { it.isNotEmpty() } ?: "/")
            uri?.rawQuery?.let { append("?$it") }
        }
        val absoluteHttpTarget = if (target.startsWith("http://", ignoreCase = true) ||
            target.startsWith("https://", ignoreCase = true)
        ) {
            target
        } else {
            "http://$destHost${if (destPort != 80) ":$destPort" else ""}$pathAndQuery"
        }

        if (candidates.isEmpty()) {
            Socket().use { remote ->
                remote.connect(InetSocketAddress(destHost, destPort), 12000)
                remote.soTimeout = 35000
                val rewritten = buildRewrittenRequest(method, pathAndQuery, headerLines, null)
                remote.getOutputStream().write(rewritten)
                remote.getOutputStream().flush()
                relayBidirectional(clientSocket, clientIn, clientOut, remote.getInputStream(), remote.getOutputStream(), remote)
            }
            return
        }

        for (upstream in candidates) {
            try {
                when (upstream.protocolEnum) {
                    ProxyProtocol.SOCKS5 -> {
                        Socket().use { remote ->
                            remote.connect(InetSocketAddress(upstream.host, upstream.port), 12000)
                            remote.soTimeout = 35000
                            ProxyChecker.performSocks5Handshake(
                                input = remote.getInputStream(),
                                out = remote.getOutputStream(),
                                targetHost = destHost,
                                targetPort = destPort,
                                username = upstream.username,
                                password = upstream.password
                            )
                            val rewritten = buildRewrittenRequest(method, pathAndQuery, headerLines, null)
                            remote.getOutputStream().write(rewritten)
                            remote.getOutputStream().flush()
                            relayBidirectional(clientSocket, clientIn, clientOut, remote.getInputStream(), remote.getOutputStream(), remote)
                        }
                        return
                    }
                    ProxyProtocol.HTTP -> {
                        Socket().use { remote ->
                            remote.connect(InetSocketAddress(upstream.host, upstream.port), 12000)
                            remote.soTimeout = 35000
                            val rewritten = buildRewrittenRequest(method, absoluteHttpTarget, headerLines, upstream)
                            remote.getOutputStream().write(rewritten)
                            remote.getOutputStream().flush()
                            relayBidirectional(clientSocket, clientIn, clientOut, remote.getInputStream(), remote.getOutputStream(), remote)
                        }
                        return
                    }
                    ProxyProtocol.HTTPS -> {
                        val tcp = Socket()
                        tcp.connect(InetSocketAddress(upstream.host, upstream.port), 12000)
                        tcp.soTimeout = 35000
                        val sslFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
                        val tls = sslFactory.createSocket(tcp, upstream.host, upstream.port, true) as SSLSocket
                        tls.use { remote ->
                            remote.soTimeout = 35000
                            remote.startHandshake()
                            val rewritten = buildRewrittenRequest(method, absoluteHttpTarget, headerLines, upstream)
                            remote.outputStream.write(rewritten)
                            remote.outputStream.flush()
                            relayBidirectional(clientSocket, clientIn, clientOut, remote.inputStream, remote.outputStream, remote)
                        }
                        return
                    }
                }
            } catch (_: Throwable) {
                // Failover to next live proxy
            }
        }
    }

    private fun buildRewrittenRequest(
        method: String,
        target: String,
        headerLines: List<String>,
        upstreamWithProxyAuth: ProxyEntity?
    ): ByteArray {
        val sb = StringBuilder()
        sb.append("$method $target HTTP/1.1\r\n")
        for (i in 1 until headerLines.size) {
            val line = headerLines[i]
            if (!line.startsWith("Proxy-Connection:", ignoreCase = true) &&
                !line.startsWith("Connection:", ignoreCase = true) &&
                !line.startsWith("Proxy-Authorization:", ignoreCase = true)
            ) {
                sb.append(line).append("\r\n")
            }
        }
        sb.append("Connection: close\r\n")
        if (upstreamWithProxyAuth != null &&
            (upstreamWithProxyAuth.username.isNotEmpty() || upstreamWithProxyAuth.password.isNotEmpty())
        ) {
            val token = Base64.encodeToString(
                "${upstreamWithProxyAuth.username}:${upstreamWithProxyAuth.password}".toByteArray(Charsets.UTF_8),
                Base64.NO_WRAP
            )
            sb.append("Proxy-Authorization: Basic $token\r\n")
        }
        sb.append("\r\n")
        return sb.toString().toByteArray(Charsets.ISO_8859_1)
    }

    private suspend fun relayBidirectional(
        clientSocket: Socket,
        clientIn: InputStream,
        clientOut: OutputStream,
        remoteIn: InputStream,
        remoteOut: OutputStream,
        remoteSocket: Socket
    ) = coroutineScope {
        val upstreamJob = launch(relayDispatcher) {
            pipe(clientIn, remoteOut)
            if (remoteSocket !is SSLSocket) {
                runCatching { remoteSocket.shutdownOutput() }
            }
        }
        try {
            pipe(remoteIn, clientOut)
        } finally {
            // Close both sockets immediately once server stream closes so clientIn.read() unblocks in <1ms
            // instead of blocking a relay thread for 45 seconds.
            runCatching { clientSocket.close() }
            runCatching { remoteSocket.close() }
            upstreamJob.cancel()
        }
    }

    private fun pipe(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(16384)
        try {
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                output.write(buffer, 0, read)
                output.flush()
            }
        } catch (_: Throwable) {
            // Stream closed
        }
    }
}
