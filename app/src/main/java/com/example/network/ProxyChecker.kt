package com.example.network

import android.util.Base64
import com.example.data.ProxyCheckResult
import com.example.data.ProxyEntity
import com.example.data.ProxyProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

data class IpGeoInfo(
    val ip: String,
    val countryCode: String,
    val timezone: String,
    val isp: String,
    val isHosting: Boolean,
    val city: String = ""
) {
    val hasCity: Boolean
        get() = city.isNotBlank() &&
            !city.equals("unknown", ignoreCase = true) &&
            !city.equals("not set", ignoreCase = true) &&
            !city.equals("(not set)", ignoreCase = true)

    val timezoneOffsetMinutes: Int
        get() {
            val tz = TimeZone.getTimeZone(timezone)
            // JS Date.getTimezoneOffset() returns UTC - local in minutes (e.g. UTC-5 => +300)
            return -tz.getOffset(System.currentTimeMillis()) / 60000
        }

    val summaryBadge: String
        get() = buildString {
            if (countryCode.isNotBlank()) append(countryCode)
            if (timezone.isNotBlank()) {
                if (isNotEmpty()) append(" • ")
                append(timezone.substringAfter('/'))
            }
            if (isHosting) {
                if (isNotEmpty()) append(" • ")
                append("Datacenter")
            }
        }
}

object ProxyChecker {
    private val geoCache = ConcurrentHashMap<String, IpGeoInfo>()
    private val traceCountryCache = ConcurrentHashMap<String, String>()
    private val geoClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(4000L, TimeUnit.MILLISECONDS)
            .readTimeout(4500L, TimeUnit.MILLISECONDS)
            .build()
    }
    private const val CHECK_HOST = "api.ipify.org"
    private const val CHECK_PORT = 443
    private const val TIMEOUT_MS = 6000

    private val CHECK_URLS = listOf(
        "https://www.cloudflare.com/cdn-cgi/trace",
        "https://$CHECK_HOST/?format=json",
        "https://ipinfo.io/ip"
    )

    suspend fun checkProxy(proxy: ProxyEntity): ProxyCheckResult = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        try {
            val (exitIp, traceCountry) = when (proxy.protocolEnum) {
                ProxyProtocol.HTTP -> checkHttpProxy(proxy)
                ProxyProtocol.HTTPS -> checkHttpsProxy(proxy) to null
                ProxyProtocol.SOCKS5 -> checkSocks5Proxy(proxy) to null
            }
            val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
            val resolvedCountry = traceCountry
                ?: traceCountryCache[exitIp]
                ?: parseCountryHintFromUsername(proxy.username)
            ProxyCheckResult(
                isLive = true,
                latencyMs = elapsed,
                exitIp = exitIp,
                error = null,
                countryCode = resolvedCountry
            )
        } catch (t: Throwable) {
            ProxyCheckResult(
                isLive = false,
                latencyMs = null,
                exitIp = null,
                error = t.message?.take(80) ?: t.javaClass.simpleName,
                countryCode = null
            )
        }
    }

    suspend fun checkDirectExitIp(): String? = withContext(Dispatchers.IO) {
        val client = OkHttpClient.Builder()
            .connectTimeout(5000L, TimeUnit.MILLISECONDS)
            .readTimeout(5000L, TimeUnit.MILLISECONDS)
            .build()
        try {
            for (url in CHECK_URLS) {
                try {
                    val request = Request.Builder()
                        .url(url)
                        .header("User-Agent", "ProxyPulse-HealthCheck/1.0")
                        .header("Connection", "close")
                        .build()
                    client.newCall(request).execute().use { response ->
                        if (response.isSuccessful) {
                            val body = response.body?.string().orEmpty()
                            val ip = parseIpFromJsonOrText(body)
                            if (!ip.isNullOrBlank()) {
                                parseTraceCountryCode(body)?.let { loc ->
                                    traceCountryCache[ip] = loc
                                }
                                return@withContext ip
                            }
                        }
                    }
                } catch (_: Throwable) {
                    // try next endpoint
                }
            }
            null
        } finally {
            runCatching { client.connectionPool.evictAll() }
        }
    }

    fun getCachedIpGeo(ip: String?): IpGeoInfo? {
        val cleanIp = ip?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return geoCache[cleanIp]
    }

    suspend fun lookupIpGeo(ip: String, countryHint: String? = null): IpGeoInfo? = withContext(Dispatchers.IO) {
        val cleanIp = ip.trim()
        if (!isValidPublicExitIp(cleanIp)) return@withContext null
        geoCache[cleanIp]?.let { return@withContext it }

        val urls = listOf(
            "https://ipwho.is/$cleanIp",
            "https://get.geojs.io/v1/ip/geo/$cleanIp.json",
            "https://ipinfo.io/$cleanIp/json",
            "https://ipapi.co/$cleanIp/json/"
        )
        for (url in urls) {
            try {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
                    .header("Accept", "application/json")
                    .build()
                geoClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string().orEmpty()
                        val parsed = parseIpGeoJson(cleanIp, body)
                        if (parsed != null) {
                            geoCache[cleanIp] = parsed
                            return@withContext parsed
                        }
                    }
                }
            } catch (_: Throwable) {
                // try fallback endpoint
            }
        }

        val fallbackCc = (traceCountryCache[cleanIp] ?: normalizeCountryCode(countryHint))
            ?.takeIf { it.isNotBlank() }
        if (fallbackCc != null) {
            val synthesized = IpGeoInfo(
                ip = cleanIp,
                countryCode = fallbackCc,
                timezone = defaultTimezoneForCountry(fallbackCc),
                isp = "",
                isHosting = false
            )
            geoCache[cleanIp] = synthesized
            return@withContext synthesized
        }
        null
    }

    internal fun parseTraceCountryCode(body: String): String? {
        val loc = Regex("""(?m)^loc\s*=\s*([A-Za-z]{2})\s*$""")
            .find(body.trim())
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
            ?.uppercase()
            ?: return null
        return normalizeCountryCode(loc)
    }

    internal fun parseCountryHintFromUsername(username: String?): String? {
        val raw = username?.trim().orEmpty()
        if (raw.isEmpty()) return null
        // Matches patterns like: unifwmgf-NL-rotate, user-country-de, user_GB_rotate, user-nl
        val tokenMatch = Regex("""(?:^|[-_.:])([A-Za-z]{2})(?:[-_.:]rotate|[-_.:]session|[-_.:]res|$)""", RegexOption.IGNORE_CASE)
            .find(raw)
            ?.groupValues
            ?.getOrNull(1)
        val explicitCountryMatch = Regex("""(?:country[-_:]|cc[-_:])([A-Za-z]{2})\b""", RegexOption.IGNORE_CASE)
            .find(raw)
            ?.groupValues
            ?.getOrNull(1)
        return normalizeCountryCode(explicitCountryMatch ?: tokenMatch)
    }

    internal fun normalizeCountryCode(raw: String?): String? {
        val cc = raw?.trim()?.uppercase().orEmpty()
        if (cc.length != 2 || !cc.all { it in 'A'..'Z' }) return null
        if (cc in setOf("XX", "T1", "ZZ")) return null
        return if (cc == "UK") "GB" else cc
    }

    internal fun parseIpGeoJson(ip: String, rawJson: String): IpGeoInfo? {
        val trimmed = rawJson.trim()
        if (!trimmed.startsWith("{")) return null

        val successFalse = Regex(""""success"\s*:\s*false\b""").containsMatchIn(trimmed)
        val bogonTrue = Regex(""""bogon"\s*:\s*true\b""").containsMatchIn(trimmed)
        if (successFalse || bogonTrue) return null

        fun extractJsonString(key: String): String {
            return Regex(""""$key"\s*:\s*"((?:\\.|[^"\\])*)"""")
                .find(trimmed)
                ?.groupValues
                ?.getOrNull(1)
                ?.replace("\\/", "/")
                ?.replace("\\\"", "\"")
                ?.trim()
                .orEmpty()
        }

        val country = normalizeCountryCode(
            extractJsonString("country_code")
                .ifBlank { extractJsonString("countryCode") }
                .ifBlank { extractJsonString("country") }
        ).orEmpty()

        val city = extractJsonString("city")
            .ifBlank { extractJsonString("city_name") }

        // ipwho.is nests "timezone": { "id": "Europe/London", ... }, while ipapi.co / ipinfo.io / geojs use "timezone": "Europe/London"
        val nestedTz = Regex(""""timezone"\s*:\s*\{[^}]*"id"\s*:\s*"([^"]+)"""")
            .find(trimmed)
            ?.groupValues
            ?.getOrNull(1)
            ?.replace("\\/", "/")
            ?.trim()
            .orEmpty()
        val flatTz = extractJsonString("timezone")
        val timezone = nestedTz.ifBlank { flatTz }.ifBlank { defaultTimezoneForCountry(country) }

        val isp = extractJsonString("isp")
            .ifBlank { extractJsonString("organization_name") }
            .ifBlank { extractJsonString("org") }
        val typeStr = extractJsonString("type").lowercase()
        val ispLower = isp.lowercase()
        val hostingFlag = Regex(""""hosting"\s*:\s*true\b""").containsMatchIn(trimmed)
        val hostingKeywords = listOf(
            "amazon", "aws", "google cloud", "microsoft", "azure", "digitalocean",
            "linode", "akamai", "vultr", "hetzner", "ovh", "contabo", "oracle",
            "m247", "leaseweb", "datacamp", "choopa", "hostinger", "datacenter", "hosting"
        )
        val isHosting = hostingFlag ||
            typeStr == "hosting" ||
            hostingKeywords.any { ispLower.contains(it) }

        if (country.isBlank() && nestedTz.isBlank() && flatTz.isBlank()) return null
        return IpGeoInfo(
            ip = ip,
            countryCode = country.ifBlank { "US" },
            timezone = timezone.ifBlank { "America/New_York" },
            isp = isp,
            isHosting = isHosting,
            city = city
        )
    }

    internal fun defaultTimezoneForCountry(countryCode: String): String {
        return when (countryCode.trim().uppercase()) {
            "US" -> "America/New_York"
            "CA" -> "America/Toronto"
            "MX" -> "America/Mexico_City"
            "GB", "UK" -> "Europe/London"
            "IE" -> "Europe/Dublin"
            "AU" -> "Australia/Sydney"
            "NZ" -> "Pacific/Auckland"
            "DE" -> "Europe/Berlin"
            "FR" -> "Europe/Paris"
            "NL" -> "Europe/Amsterdam"
            "BE" -> "Europe/Brussels"
            "LU" -> "Europe/Luxembourg"
            "CH" -> "Europe/Zurich"
            "AT" -> "Europe/Vienna"
            "SE" -> "Europe/Stockholm"
            "NO" -> "Europe/Oslo"
            "DK" -> "Europe/Copenhagen"
            "FI" -> "Europe/Helsinki"
            "PL" -> "Europe/Warsaw"
            "PT" -> "Europe/Lisbon"
            "ES" -> "Europe/Madrid"
            "IT" -> "Europe/Rome"
            "GR" -> "Europe/Athens"
            "TR" -> "Europe/Istanbul"
            "RO" -> "Europe/Bucharest"
            "IN" -> "Asia/Kolkata"
            "PK" -> "Asia/Karachi"
            "AE" -> "Asia/Dubai"
            "SG" -> "Asia/Singapore"
            "JP" -> "Asia/Tokyo"
            "KR" -> "Asia/Seoul"
            "HK" -> "Asia/Hong_Kong"
            "TW" -> "Asia/Taipei"
            "BR" -> "America/Sao_Paulo"
            "ZA" -> "Africa/Johannesburg"
            else -> "America/New_York"
        }
    }

    internal fun localeForCountryCode(countryCode: String?): String {
        return when (countryCode?.trim()?.uppercase()) {
            "US" -> "en-US"
            "GB", "UK" -> "en-GB"
            "CA" -> "en-CA"
            "AU" -> "en-AU"
            "NZ" -> "en-NZ"
            "IE" -> "en-IE"
            "DE" -> "de-DE"
            "AT" -> "de-AT"
            "CH" -> "de-CH"
            "FR" -> "fr-FR"
            "BE" -> "nl-BE"
            "NL" -> "nl-NL"
            "ES" -> "es-ES"
            "MX" -> "es-MX"
            "IT" -> "it-IT"
            "PT" -> "pt-PT"
            "SE" -> "sv-SE"
            "NO" -> "nb-NO"
            "DK" -> "da-DK"
            "FI" -> "fi-FI"
            "PL" -> "pl-PL"
            "TR" -> "tr-TR"
            "IN" -> "en-IN"
            "SG" -> "en-SG"
            "JP" -> "ja-JP"
            "KR" -> "ko-KR"
            "HK" -> "zh-HK"
            "TW" -> "zh-TW"
            "BR" -> "pt-BR"
            else -> "en-US"
        }
    }

    private fun checkHttpProxy(proxy: ProxyEntity): Pair<String, String?> {
        val javaProxy = Proxy(Proxy.Type.HTTP, InetSocketAddress(proxy.host, proxy.port))
        val clientBuilder = OkHttpClient.Builder()
            .proxy(javaProxy)
            .connectTimeout(TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            .writeTimeout(TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)

        if (proxy.username.isNotEmpty() || proxy.password.isNotEmpty()) {
            val credential = Credentials.basic(proxy.username, proxy.password)
            clientBuilder.proxyAuthenticator { _, response ->
                if (response.request.header("Proxy-Authorization") != null) {
                    null
                } else {
                    response.request.newBuilder()
                        .header("Proxy-Authorization", credential)
                        .build()
                }
            }
        }

        val client = clientBuilder.build()
        try {
            var lastError: Throwable? = null
            for (url in CHECK_URLS) {
                try {
                    val request = Request.Builder()
                        .url(url)
                        .header("User-Agent", "ProxyPulse-HealthCheck/1.0")
                        .header("Connection", "close")
                        .build()
                    client.newCall(request).execute().use { response ->
                        if (response.code == 407) {
                            throw IllegalStateException("Proxy Auth Failed (HTTP 407)")
                        }
                        if (!response.isSuccessful) {
                            throw IllegalStateException("HTTP ${response.code}")
                        }
                        val body = response.body?.string().orEmpty()
                        val ip = parseIpFromJsonOrText(body)
                        if (!ip.isNullOrBlank()) {
                            val loc = parseTraceCountryCode(body)
                            if (loc != null) {
                                traceCountryCache[ip] = loc
                            }
                            return ip to loc
                        }
                    }
                } catch (t: Throwable) {
                    lastError = t
                    if (t is java.net.ConnectException ||
                        t is java.net.UnknownHostException ||
                        t.message?.contains("407") == true
                    ) {
                        break
                    }
                }
            }
            throw (lastError ?: IllegalStateException("Unable to detect exit IP"))
        } finally {
            runCatching { client.connectionPool.evictAll() }
        }
    }

    private fun checkHttpsProxy(proxy: ProxyEntity): String {
        val sslFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
        val rawSocket = Socket()
        rawSocket.connect(InetSocketAddress(proxy.host, proxy.port), TIMEOUT_MS)
        rawSocket.soTimeout = TIMEOUT_MS

        val proxyTls = (sslFactory.createSocket(rawSocket, proxy.host, proxy.port, true) as SSLSocket)
        proxyTls.use { tlsSocket ->
            tlsSocket.soTimeout = TIMEOUT_MS
            tlsSocket.startHandshake()

            val out = tlsSocket.outputStream
            val input = BufferedInputStream(tlsSocket.inputStream)

            val connectReq = buildString {
                append("CONNECT $CHECK_HOST:$CHECK_PORT HTTP/1.1\r\n")
                append("Host: $CHECK_HOST:$CHECK_PORT\r\n")
                if (proxy.username.isNotEmpty() || proxy.password.isNotEmpty()) {
                    val token = Base64.encodeToString(
                        "${proxy.username}:${proxy.password}".toByteArray(Charsets.UTF_8),
                        Base64.NO_WRAP
                    )
                    append("Proxy-Authorization: Basic $token\r\n")
                }
                append("Proxy-Connection: keep-alive\r\n\r\n")
            }
            out.write(connectReq.toByteArray(Charsets.US_ASCII))
            out.flush()

            val statusHeader = readHttpHeaderBlock(input)
            val statusLine = statusHeader.lineSequence().firstOrNull().orEmpty()
            val code = statusLine.split(' ').getOrNull(1)?.toIntOrNull()
            if (code !in 200..299) {
                throw IllegalStateException("HTTPS proxy rejected: $statusLine")
            }

            val innerTls = sslFactory.createSocket(tlsSocket, CHECK_HOST, CHECK_PORT, true) as SSLSocket
            innerTls.use { targetSocket ->
                targetSocket.soTimeout = TIMEOUT_MS
                targetSocket.startHandshake()
                val req = "GET /?format=json HTTP/1.1\r\nHost: $CHECK_HOST\r\nUser-Agent: ProxyPulse-HealthCheck/1.0\r\nConnection: close\r\n\r\n"
                targetSocket.outputStream.write(req.toByteArray(Charsets.US_ASCII))
                targetSocket.outputStream.flush()
                val responseText = targetSocket.inputStream.bufferedReader().readText()
                val body = responseText.substringAfter("\r\n\r\n", responseText)
                return parseIpFromJsonOrText(body)
                    ?: throw IllegalStateException("HTTPS proxy returned no exit IP")
            }
        }
    }

    private fun checkSocks5Proxy(proxy: ProxyEntity): String {
        val socket = Socket()
        socket.connect(InetSocketAddress(proxy.host, proxy.port), TIMEOUT_MS)
        socket.soTimeout = TIMEOUT_MS

        socket.use { tcp ->
            val out = tcp.outputStream
            val input = tcp.inputStream

            performSocks5Handshake(
                input = input,
                out = out,
                targetHost = CHECK_HOST,
                targetPort = CHECK_PORT,
                username = proxy.username,
                password = proxy.password
            )

            val sslFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
            val tlsSocket = sslFactory.createSocket(tcp, CHECK_HOST, CHECK_PORT, true) as SSLSocket
            tlsSocket.use { inner ->
                inner.soTimeout = TIMEOUT_MS
                inner.startHandshake()
                val req = "GET /?format=json HTTP/1.1\r\nHost: $CHECK_HOST\r\nUser-Agent: ProxyPulse-HealthCheck/1.0\r\nConnection: close\r\n\r\n"
                inner.outputStream.write(req.toByteArray(Charsets.US_ASCII))
                inner.outputStream.flush()
                val responseText = inner.inputStream.bufferedReader().readText()
                val body = responseText.substringAfter("\r\n\r\n", responseText)
                return parseIpFromJsonOrText(body)
                    ?: throw IllegalStateException("SOCKS5 proxy returned no exit IP")
            }
        }
    }

    internal fun performSocks5Handshake(
        input: InputStream,
        out: OutputStream,
        targetHost: String,
        targetPort: Int,
        username: String,
        password: String
    ) {
        val hasCreds = username.isNotEmpty() || password.isNotEmpty()
        if (hasCreds) {
            out.write(byteArrayOf(0x05, 0x02, 0x00, 0x02))
        } else {
            out.write(byteArrayOf(0x05, 0x01, 0x00))
        }
        out.flush()

        val greetingReply = readExactBytes(input, 2)
        if (greetingReply[0] != 0x05.toByte()) {
            throw IllegalStateException("Invalid SOCKS5 version")
        }
        when (greetingReply[1].toInt() and 0xFF) {
            0x00 -> Unit // No auth required
            0x02 -> {
                if (!hasCreds) throw IllegalStateException("SOCKS5 requires auth")
                val uBytes = username.toByteArray(Charsets.UTF_8)
                val pBytes = password.toByteArray(Charsets.UTF_8)
                val authBuf = ByteArrayOutputStream().apply {
                    write(0x01)
                    write(uBytes.size.coerceAtMost(255))
                    write(uBytes, 0, uBytes.size.coerceAtMost(255))
                    write(pBytes.size.coerceAtMost(255))
                    write(pBytes, 0, pBytes.size.coerceAtMost(255))
                }.toByteArray()
                out.write(authBuf)
                out.flush()
                val authReply = readExactBytes(input, 2)
                if (authReply[1] != 0x00.toByte()) {
                    throw IllegalStateException("SOCKS5 auth failed")
                }
            }
            0xFF -> throw IllegalStateException("SOCKS5 no acceptable auth method")
            else -> throw IllegalStateException("Unsupported SOCKS5 auth method")
        }

        val hostBytes = targetHost.toByteArray(Charsets.US_ASCII)
        val connectPacket = ByteArrayOutputStream().apply {
            write(0x05) // VER
            write(0x01) // CMD: CONNECT
            write(0x00) // RSV
            write(0x03) // ATYP: DOMAINNAME
            write(hostBytes.size.coerceAtMost(255))
            write(hostBytes, 0, hostBytes.size.coerceAtMost(255))
            write((targetPort ushr 8) and 0xFF)
            write(targetPort and 0xFF)
        }.toByteArray()
        out.write(connectPacket)
        out.flush()

        val replyHead = readExactBytes(input, 4)
        val rep = replyHead[1].toInt() and 0xFF
        if (rep != 0x00) {
            throw IllegalStateException("SOCKS5 CONNECT failed (code $rep)")
        }
        when (replyHead[3].toInt() and 0xFF) {
            0x01 -> readExactBytes(input, 4 + 2)
            0x03 -> {
                val len = input.read()
                if (len > 0) readExactBytes(input, len + 2)
            }
            0x04 -> readExactBytes(input, 16 + 2)
        }
    }

    internal fun readExactBytes(input: InputStream, count: Int): ByteArray {
        val buf = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(buf, offset, count - offset)
            if (read < 0) throw IllegalStateException("Unexpected EOF from proxy")
            offset += read
        }
        return buf
    }

    internal fun readHttpHeaderBlock(input: BufferedInputStream): String {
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

    internal fun parseIpFromJsonOrText(body: String): String? {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return null

        // 1. Cloudflare /cdn-cgi/trace format puts "h=1.1.1.1" BEFORE "ip=<real_exit_ip>".
        // Always extract the explicit "ip=..." line first so "h=1.1.1.1" is never picked.
        val traceIp = Regex("""(?m)^ip\s*=\s*([^\s]+)\s*$""")
            .find(trimmed)
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
        if (traceIp != null && isValidPublicExitIp(traceIp)) {
            return traceIp
        }

        // 2. JSON format (e.g. {"ip":"203.0.113.5"}) - pure regex works identically in JVM tests & Android
        val jsonRegexIp = Regex(""""ip"\s*:\s*"([^"]+)"""")
            .find(trimmed)
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
        if (jsonRegexIp != null && isValidPublicExitIp(jsonRegexIp)) {
            return jsonRegexIp
        }

        val jsonObjectIp = runCatching {
            JSONObject(trimmed).optString("ip").trim()
        }.getOrNull()
        if (jsonObjectIp != null && isValidPublicExitIp(jsonObjectIp)) {
            return jsonObjectIp
        }

        // 3. Plain-text IPv4 fallback (e.g. ipinfo.io/ip), skipping any non-public or DNS dummy IPs
        val ipv4Match = Regex("""\b(?:\d{1,3}\.){3}\d{1,3}\b""")
            .findAll(trimmed)
            .map { it.value }
            .firstOrNull { isValidPublicExitIp(it) }
        if (ipv4Match != null) {
            return ipv4Match
        }

        // 4. Single-token IPv6 fallback (e.g. ipinfo.io/ip on an IPv6 proxy)
        val firstToken = trimmed.lineSequence().firstOrNull()?.trim().orEmpty()
        if (firstToken.contains(':') &&
            !firstToken.contains(' ') &&
            isValidPublicExitIp(firstToken)
        ) {
            return firstToken
        }

        return null
    }

    internal fun isValidPublicExitIp(ip: String): Boolean {
        val candidate = ip.trim()
        if (candidate.isEmpty()) return false
        val lower = candidate.lowercase()
        if (lower in setOf("1.1.1.1", "1.0.0.1", "0.0.0.0", "8.8.8.8", "8.8.4.4", "9.9.9.9", "::1", "::")) {
            return false
        }

        val ipv4Parts = candidate.split('.')
        if (ipv4Parts.size == 4) {
            val octets = ipv4Parts.map { it.toIntOrNull() ?: return false }
            if (octets.any { it !in 0..255 }) return false
            val (a, b, _, _) = octets
            if (a == 0 || a == 10 || a == 127) return false
            if (a == 169 && b == 254) return false
            if (a == 192 && b == 168) return false
            if (a == 172 && b in 16..31) return false
            return true
        }

        // Basic IPv6 validation
        if (candidate.contains(':')) {
            if (lower.startsWith("fe80:") || lower.startsWith("fc") || lower.startsWith("fd")) {
                return false
            }
            return candidate.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' }
        }

        return false
    }
}
