package com.example

import com.example.browser.FingerprintGenerator
import com.example.data.ProxyParser
import com.example.data.ProxyProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProxyAndFingerprintTest {

    @Test
    fun parseLines_supportsHttpHttpsSocks5AndAuthFormats() {
        val raw = """
            http://10.0.0.1:8080
            https://user1:pass1@10.0.0.2:443
            socks5://user2:pass2@10.0.0.3:1080
            10.0.0.4:3128:u4:p4
            10.0.0.5:8888
        """.trimIndent()

        val parsed = ProxyParser.parseLines(raw, ProxyProtocol.HTTP)
        assertEquals(5, parsed.size)

        assertEquals(ProxyProtocol.HTTP, parsed[0].protocolEnum)
        assertEquals("10.0.0.1", parsed[0].host)
        assertEquals(8080, parsed[0].port)

        assertEquals(ProxyProtocol.HTTPS, parsed[1].protocolEnum)
        assertEquals("user1", parsed[1].username)
        assertEquals("pass1", parsed[1].password)

        assertEquals(ProxyProtocol.SOCKS5, parsed[2].protocolEnum)
        assertEquals(1080, parsed[2].port)
        assertEquals("user2", parsed[2].username)

        assertEquals("u4", parsed[3].username)
        assertEquals("p4", parsed[3].password)

        assertEquals(ProxyProtocol.HTTP, parsed[4].protocolEnum)
        assertEquals(8888, parsed[4].port)
    }

    @Test
    fun fingerprintGenerator_createsUniqueRandomizedIdentitiesPerProfile() {
        val profiles = (1..20).map { idx ->
            FingerprintGenerator.generate(cycleNumber = 1, profileIndex = idx)
        }
        val deviceIds = profiles.map { it.deviceId }.toSet()
        val canvasSeeds = profiles.map { it.canvasNoiseSeed }.toSet()

        assertEquals(20, deviceIds.size)
        assertTrue(canvasSeeds.size >= 18)

        val script = profiles.first().buildInjectionScript(isolateStorage = true)
        assertTrue(script.contains("WebGLRenderingContext"))
        assertTrue(script.contains("toDataURL"))
        assertTrue(script.contains("visibilityState"))
        assertTrue(script.contains("localStorage"))
        assertTrue(script.contains(profiles.first().deviceId))

        val nextCycleProfile = FingerprintGenerator.generate(cycleNumber = 2, profileIndex = 1)
        assertNotEquals(profiles.first().deviceId, nextCycleProfile.deviceId)
    }

    @Test
    fun urlParser_handlesSingleAndHundredBulkLinks() {
        val single = com.example.data.UrlParser.parseLinks("example.com/home")
        assertEquals(listOf("https://example.com/home"), single)

        val hundredRaw = (1..100).joinToString("\n") { "https://site$it.example.com/page-$it" }
        val hundred = com.example.data.UrlParser.parseLinks(hundredRaw)
        assertEquals(100, hundred.size)
        assertEquals("https://site1.example.com/page-1", hundred.first())
        assertEquals("https://site100.example.com/page-100", hundred.last())
    }

    @Test
    fun cookieParser_and_fingerprintInjection_workForHeaderAndNetscapeFormats() {
        val headerCookies = com.example.data.CookieParser.parse("session_id=xyz123; consent=accepted; Path=/")
        assertEquals(2, headerCookies.size)
        assertEquals("session_id", headerCookies[0].name)
        assertEquals("xyz123", headerCookies[0].value)

        val netscape = ".example.com\tTRUE\t/\tFALSE\t1893456000\tauth_token\tsecret_99"
        val netscapeCookies = com.example.data.CookieParser.parse(netscape)
        assertEquals(1, netscapeCookies.size)
        assertEquals("auth_token", netscapeCookies[0].name)
        assertEquals(".example.com", netscapeCookies[0].domain)

        val fp = FingerprintGenerator.generate(cycleNumber = 1, profileIndex = 1)
        val js = fp.buildInjectionScript(isolateStorage = true, customCookies = headerCookies + netscapeCookies)
        assertTrue(js.contains("session_id"))
        assertTrue(js.contains("auth_token"))
        assertTrue(js.contains("__ppInjectCookies"))
    }

    @Test
    fun trafficSource_presetsAndReferrerInjection_matchAnalyticsSources() {
        assertEquals("https://www.google.com/", com.example.data.TrafficSource.GOOGLE_SEARCH.referrerUrl)
        assertEquals("https://www.bing.com/", com.example.data.TrafficSource.BING_SEARCH.referrerUrl)
        assertEquals("https://l.facebook.com/", com.example.data.TrafficSource.FACEBOOK.referrerUrl)
        assertEquals("https://www.pinterest.com/", com.example.data.TrafficSource.PINTEREST.referrerUrl)
        assertEquals("https://t.co/", com.example.data.TrafficSource.TWITTER.referrerUrl)
        assertEquals(null, com.example.data.TrafficSource.DIRECT.referrerUrl)

        val fp = FingerprintGenerator.generate(cycleNumber = 1, profileIndex = 1)
        val googleJs = fp.buildInjectionScript(
            isolateStorage = true,
            trafficReferrer = com.example.data.TrafficSource.GOOGLE_SEARCH.referrerUrl
        )
        assertTrue(googleJs.contains("Document.prototype, 'referrer'"))
        assertTrue(googleJs.contains("https://www.google.com/"))

        val directJs = fp.buildInjectionScript(
            isolateStorage = true,
            trafficReferrer = com.example.data.TrafficSource.DIRECT.referrerUrl
        )
        assertTrue(!directJs.contains("Document.prototype, 'referrer'"))
    }

    @Test
    fun userAgentPool_loadsAll1207AndServesUniqueAgentsPerBrowser() {
        assertEquals(1207, FingerprintGenerator.userAgentPoolSize)

        val generatedUas = (1..250).map { idx ->
            FingerprintGenerator.generate(cycleNumber = idx, profileIndex = (idx % 20) + 1).userAgent
        }
        assertEquals(250, generatedUas.toSet().size)
        assertTrue(generatedUas.none { it.contains("MSIE", ignoreCase = true) || it.contains("Trident", ignoreCase = true) || it.contains("Opera/9") || it.contains("; wv", ignoreCase = true) })
        assertTrue("Expected Android UAs", generatedUas.any { it.contains("Android", ignoreCase = true) })
        assertTrue("Expected Windows PC UAs", generatedUas.any { it.contains("Windows NT 10.0", ignoreCase = true) })
        assertTrue("Expected Mac UAs", generatedUas.any { it.contains("Macintosh", ignoreCase = true) })
        assertTrue("Expected Linux UAs", generatedUas.any { it.contains("X11;", ignoreCase = true) && it.contains("Linux", ignoreCase = true) })
    }

    @Test
    fun localProxyServer_roundRobinsDistinctIpsWhenConnectOmitsUserAgent() {
        val server = com.example.network.LocalProxyServer()
        val p1 = com.example.data.ProxyEntity(id = 1, host = "1.1.1.1", port = 8080, exitIp = "198.51.100.1")
        val p2Dup = com.example.data.ProxyEntity(id = 2, host = "2.2.2.2", port = 8080, exitIp = "198.51.100.1")
        val p3 = com.example.data.ProxyEntity(id = 3, host = "3.3.3.3", port = 8080, exitIp = "203.0.113.2")
        val p4 = com.example.data.ProxyEntity(id = 4, host = "4.4.4.4", port = 8080, exitIp = "192.0.2.3")

        server.updateRoutingTable(
            proxies = listOf(p1, p2Dup, p3, p4),
            uaMappings = mapOf("UA-1" to p1, "UA-3" to p3, "UA-4" to p4)
        )

        val firstPicks = (1..3).map { server.buildCandidateList(null).first().exitIp }
        assertEquals(3, firstPicks.toSet().size)
    }

    @Test
    fun localProxyServer_pinsPerSlotPortsAndAnalyticsBridgeScriptPresent() {
        val server = com.example.network.LocalProxyServer()
        try {
            val ny = com.example.data.ProxyEntity(id = 10, host = "10.1.1.1", port = 8080, exitIp = "198.51.100.10")
            val de = com.example.data.ProxyEntity(id = 11, host = "10.2.2.2", port = 8080, exitIp = "203.0.113.20")
            val port1 = server.registerSlotProxy(1, ny)
            val port2 = server.registerSlotProxy(2, de)
            assertNotEquals(port1, port2)
            assertEquals("198.51.100.10", server.getPinnedProxyForSlot(1)?.exitIp)
            assertEquals("203.0.113.20", server.getPinnedProxyForSlot(2)?.exitIp)
        } finally {
            server.stop()
        }

        val fp = FingerprintGenerator.generate(cycleNumber = 1, profileIndex = 1)
        val js = fp.buildInjectionScript(isolateStorage = true)
        assertTrue(js.contains("__ppAnalyticsBridge"))
        assertTrue(js.contains("sendRequest"))
        assertTrue(js.contains("new Response(null, { status: 204 })"))
        assertTrue(js.contains("isVisitorAnalyticsCookie"))
        assertTrue(js.contains("userAgentData"))
        assertTrue(js.contains("googlesyndication.com"))
        assertTrue(js.contains("this.__ppMethod === 'POST'"))

        assertTrue(com.example.browser.BrowserSessionManager.isAnalyticsVisitorCookieName("_ga"))
        assertTrue(com.example.browser.BrowserSessionManager.isAnalyticsVisitorCookieName("_ga_XYZ123"))
        assertTrue(com.example.browser.BrowserSessionManager.isAnalyticsVisitorCookieName("_clck"))
        assertTrue(!com.example.browser.BrowserSessionManager.isAnalyticsVisitorCookieName("cf_clearance"))
        assertTrue(!com.example.browser.BrowserSessionManager.isAnalyticsVisitorCookieName("IDE"))
    }

    @Test
    fun proxyChecker_extractsRealExitIpFromCloudflareTraceAndNot1111() {
        val webshare = ProxyParser.parseLines("p.webshare.io:80:unifwmgf-CA-rotate:hqzgj1wpiqpi", ProxyProtocol.HTTP)
        assertEquals(1, webshare.size)
        assertEquals("p.webshare.io", webshare[0].host)
        assertEquals(80, webshare[0].port)
        assertEquals("unifwmgf-CA-rotate", webshare[0].username)
        assertEquals("hqzgj1wpiqpi", webshare[0].password)

        val traceBody = """
            fl=29f412
            h=1.1.1.1
            ip=142.118.45.99
            ts=1733800000.123
            visit_scheme=https
            colo=YYZ
        """.trimIndent()
        assertEquals("142.118.45.99", com.example.network.ProxyChecker.parseIpFromJsonOrText(traceBody))

        val traceMissingIp = "fl=29f412\nh=1.1.1.1\ncolo=YYZ"
        assertEquals(null, com.example.network.ProxyChecker.parseIpFromJsonOrText(traceMissingIp))

        assertEquals("198.51.100.7", com.example.network.ProxyChecker.parseIpFromJsonOrText("""{"ip":"198.51.100.7"}"""))
        assertEquals("142.118.12.34", com.example.network.ProxyChecker.parseIpFromJsonOrText("142.118.12.34\n"))
        assertEquals(null, com.example.network.ProxyChecker.parseIpFromJsonOrText("1.1.1.1"))
        assertEquals(null, com.example.network.ProxyChecker.parseIpFromJsonOrText("192.168.1.10"))
    }

    @Test
    fun proxyCategory_and_singleProxyOneTimeLock_neverReuseUsedProxies() {
        val rotating = ProxyParser.parseLines(
            "p.webshare.io:80:unifwmgf-CA-rotate:hqzgj1wpiqpi",
            ProxyProtocol.HTTP,
            com.example.data.ProxyCategory.ROTATING
        )
        assertEquals(1, rotating.size)
        assertEquals(com.example.data.ProxyCategory.ROTATING, rotating[0].categoryEnum)
        assertEquals(false, rotating[0].isUsed)

        val single1 = com.example.data.ProxyEntity(
            id = 101L,
            host = "10.0.0.1",
            port = 8080,
            category = com.example.data.ProxyCategory.SINGLE.name,
            isUsed = false
        )
        val single2 = com.example.data.ProxyEntity(
            id = 102L,
            host = "10.0.0.2",
            port = 8080,
            category = com.example.data.ProxyCategory.SINGLE.name,
            isUsed = false
        )
        val alreadyUsedInDb = com.example.data.ProxyEntity(
            id = 103L,
            host = "10.0.0.3",
            port = 8080,
            category = com.example.data.ProxyCategory.SINGLE.name,
            isUsed = true
        )

        val duplicateCredentialCopy = com.example.data.ProxyEntity(
            id = 104L,
            host = "10.0.0.1",
            port = 8080,
            category = com.example.data.ProxyCategory.SINGLE.name,
            isUsed = false
        )

        val pool = listOf(single1, single2, alreadyUsedInDb, duplicateCredentialCopy)
        val consumed = mutableSetOf<Long>()
        val consumedKeys = mutableSetOf<String>()
        val picked1 = com.example.browser.BrowserSessionManager.selectNextUnusedSingleProxyCandidate(
            pool = pool,
            consumedIds = consumed,
            attemptedIds = emptySet(),
            consumedKeys = consumedKeys
        )
        assertTrue(picked1 != null && picked1.id in setOf(101L, 102L, 104L))
        consumed.add(picked1!!.id)
        consumedKeys.add(picked1.credentialKey)

        val picked2 = com.example.browser.BrowserSessionManager.selectNextUnusedSingleProxyCandidate(
            pool = pool,
            consumedIds = consumed,
            attemptedIds = emptySet(),
            consumedKeys = consumedKeys
        )
        assertTrue(picked2 != null && picked2.id in setOf(101L, 102L, 104L))
        assertNotEquals(picked1.credentialKey, picked2!!.credentialKey)
        consumed.add(picked2.id)
        consumedKeys.add(picked2.credentialKey)

        // Duplicate copy (104L) has same credentialKey as 101L, and all unique Single proxies are now consumed
        val picked3 = com.example.browser.BrowserSessionManager.selectNextUnusedSingleProxyCandidate(
            pool = pool,
            consumedIds = consumed,
            attemptedIds = emptySet(),
            consumedKeys = consumedKeys
        )
        assertEquals(null, picked3)

        // Verify strictSingleMode returns only the matched proxy (no borrowing other slots)
        val server = com.example.network.LocalProxyServer().apply { strictSingleMode = true }
        server.updateRoutingTable(
            proxies = listOf(single1, single2),
            uaMappings = mapOf("UA-SLOT-1" to single1, "UA-SLOT-2" to single2)
        )
        val strictCandidates = server.buildCandidateList("UA-SLOT-1")
        assertEquals(listOf(single1), strictCandidates)

        // Verify extra browsers auto-close when Single proxies run out (e.g. 7 proxies across 5 browsers -> 2 continue, 3 close)
        assertTrue(
            com.example.browser.BrowserSessionManager.shouldCloseSlotWhenSingleExhausted(
                proxyPoolMode = com.example.data.ProxyPoolMode.SINGLE,
                hadLiveProxies = true,
                nextProxy = null
            )
        )
        assertTrue(
            !com.example.browser.BrowserSessionManager.shouldCloseSlotWhenSingleExhausted(
                proxyPoolMode = com.example.data.ProxyPoolMode.SINGLE,
                hadLiveProxies = true,
                nextProxy = single1
            )
        )
        assertTrue(
            !com.example.browser.BrowserSessionManager.shouldCloseSlotWhenSingleExhausted(
                proxyPoolMode = com.example.data.ProxyPoolMode.ROTATING,
                hadLiveProxies = true,
                nextProxy = null
            )
        )
    }

    @Test
    fun localProxyServer_connectTunnelAndPlainHttpRelay_completesImmediatelyWithoutHang() {
        val targetServer = java.net.ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1"))
        val proxyServer = com.example.network.LocalProxyServer()
        try {
            val targetPort = targetServer.localPort
            val serverThread = Thread {
                targetServer.accept().use { s ->
                    val reader = java.io.BufferedReader(java.io.InputStreamReader(s.getInputStream()))
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val body = "HELLO_OK"
                    val resp = "HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                    s.getOutputStream().write(resp.toByteArray(Charsets.US_ASCII))
                    s.getOutputStream().flush()
                }
            }.apply { isDaemon = true; start() }

            val localPort = proxyServer.start()
            val startMs = System.currentTimeMillis()
            java.net.Socket("127.0.0.1", localPort).use { client ->
                client.soTimeout = 3000
                val req = "GET http://127.0.0.1:$targetPort/ping HTTP/1.1\r\nHost: 127.0.0.1:$targetPort\r\n\r\n"
                client.getOutputStream().write(req.toByteArray(Charsets.US_ASCII))
                client.getOutputStream().flush()
                val text = client.getInputStream().bufferedReader().readText()
                assertTrue(text.contains("HELLO_OK"))
            }
            val elapsedMs = System.currentTimeMillis() - startMs
            assertTrue("Expected fast relay < 3000ms, took ${elapsedMs}ms", elapsedMs < 3000L)
            serverThread.join(1000L)
        } finally {
            proxyServer.stop()
            runCatching { targetServer.close() }
        }
    }

    @Test
    fun ipGeoParser_and_fingerprintHardening_alignTimezoneLocaleAndClientHints() {
        val residentialJson = """
            {
              "success": true,
              "country_code": "GB",
              "timezone": { "id": "Europe/London" },
              "connection": { "isp": "British Telecommunications PLC" },
              "type": "isp"
            }
        """.trimIndent()
        val resGeo = com.example.network.ProxyChecker.parseIpGeoJson("81.149.10.2", residentialJson)
        assertTrue(resGeo != null)
        assertEquals("GB", resGeo!!.countryCode)
        assertEquals("Europe/London", resGeo.timezone)
        assertEquals(false, resGeo.isHosting)
        assertEquals("en-GB", com.example.network.ProxyChecker.localeForCountryCode(resGeo.countryCode))

        val datacenterJson = """
            {
              "success": true,
              "country_code": "DE",
              "timezone": { "id": "Europe/Berlin" },
              "connection": { "isp": "Hetzner Online GmbH" }
            }
        """.trimIndent()
        val dcGeo = com.example.network.ProxyChecker.parseIpGeoJson("95.216.10.2", datacenterJson)
        assertTrue(dcGeo != null)
        assertEquals(true, dcGeo!!.isHosting)
        assertEquals("de-DE", com.example.network.ProxyChecker.localeForCountryCode(dcGeo.countryCode))

        val chromeFp = FingerprintGenerator.generate(
            cycleNumber = 1,
            profileIndex = 1,
            preferredLanguage = "en-GB",
            timezone = "Europe/London",
            timezoneOffsetMinutes = 0,
            countryCode = "GB"
        ).copy(
            userAgent = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
            isMobile = true
        )
        assertEquals("\"Chromium\";v=\"131\", \"Google Chrome\";v=\"131\", \"Not-A.Brand\";v=\"24\"", chromeFp.secChUaHeader)
        assertEquals("?1", chromeFp.secChUaMobileHeader)
        assertEquals("\"Android\"", chromeFp.secChUaPlatformHeader)

        val js = chromeFp.buildInjectionScript(isolateStorage = true)
        assertTrue(js.contains("Europe/London"))
        assertTrue(js.contains("getTimezoneOffset"))
        assertTrue(js.contains("AudioBuffer"))
        assertTrue(js.contains("matchMedia"))
        assertTrue(js.contains("RTCPeerConnection"))
        assertTrue(js.contains("SafePeerConnection"))
        assertTrue(js.contains("Intl.DateTimeFormat"))

        val safariFp = chromeFp.copy(
            userAgent = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_1_1 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1"
        )
        assertEquals(null, safariFp.secChUaHeader)
        assertEquals(null, safariFp.secChUaPlatformHeader)
    }

    @Test
    fun proxyChecker_extractsTraceLoc_usernameCountryHint_and_ipinfoGeojsFormats() {
        val traceNl = """
            fl=520f29
            h=www.cloudflare.com
            ip=185.107.56.10
            colo=AMS
            loc=NL
        """.trimIndent()
        assertEquals("185.107.56.10", com.example.network.ProxyChecker.parseIpFromJsonOrText(traceNl))
        assertEquals("NL", com.example.network.ProxyChecker.parseTraceCountryCode(traceNl))
        assertEquals(null, com.example.network.ProxyChecker.parseTraceCountryCode("loc=XX"))

        assertEquals("NL", com.example.network.ProxyChecker.parseCountryHintFromUsername("unifwmgf-NL-rotate"))
        assertEquals("CA", com.example.network.ProxyChecker.parseCountryHintFromUsername("unifwmgf-CA-rotate"))
        assertEquals("DE", com.example.network.ProxyChecker.parseCountryHintFromUsername("user-country-de-session1"))
        assertEquals("GB", com.example.network.ProxyChecker.parseCountryHintFromUsername("user_uk_rotate"))
        assertEquals("Europe/Amsterdam", com.example.network.ProxyChecker.defaultTimezoneForCountry("NL"))
        assertEquals("nl-NL", com.example.network.ProxyChecker.localeForCountryCode("NL"))

        val ipinfoNl = """
            {
              "ip": "185.107.56.10",
              "country": "NL",
              "timezone": "Europe/Amsterdam",
              "org": "AS12345 KPN B.V."
            }
        """.trimIndent()
        val parsedIpinfo = com.example.network.ProxyChecker.parseIpGeoJson("185.107.56.10", ipinfoNl)
        assertTrue(parsedIpinfo != null)
        assertEquals("NL", parsedIpinfo!!.countryCode)
        assertEquals("Europe/Amsterdam", parsedIpinfo.timezone)
        assertEquals(false, parsedIpinfo.isHosting)

        val geojsNl = """
            {
              "country_code": "NL",
              "timezone": "Europe/Amsterdam",
              "organization_name": "Leaseweb Netherlands B.V."
            }
        """.trimIndent()
        val parsedGeojs = com.example.network.ProxyChecker.parseIpGeoJson("185.107.56.11", geojsNl)
        assertTrue(parsedGeojs != null)
        assertEquals("NL", parsedGeojs!!.countryCode)
        assertEquals("Europe/Amsterdam", parsedGeojs.timezone)
        assertEquals(true, parsedGeojs.isHosting)
    }

    @Test
    fun bounceRatePacing_maintainsRealisticOrganicSweetSpotAnd29TenthsTarget() {
        val defaultSettings = com.example.data.RunnerSettings()
        assertEquals(200, defaultSettings.targetBounceRateTenths)
        assertEquals(20.0f, defaultSettings.targetBouncePercent, 0.01f)
        assertEquals(80.0f, defaultSettings.targetEngagementPercent, 0.01f)

        // 1. Default Organic Sweet Spot (20% Bounce / 80% Engagement -> strictly inside 15%-25% bounce / 75%-85% engagement)
        val rngSweet = kotlin.random.Random(20261211)
        var sweetBounces = 0
        var sweetLastIdx = -10
        for (i in 0 until 1000) {
            val isBounce = com.example.browser.BrowserSessionManager.decideIsBounceSession(
                targetBounceRateTenths = 200,
                totalSoFar = i,
                bouncesSoFar = sweetBounces,
                sessionsSinceLastBounce = i - sweetLastIdx,
                randomUnit = rngSweet.nextDouble()
            )
            if (isBounce) {
                sweetBounces++
                sweetLastIdx = i
            }
        }
        assertTrue("Expected sweet-spot bounces inside 150..250/1000 (15%-25%), got $sweetBounces", sweetBounces in 185..215)

        // 2. Ultra-low 2.9% Bounce / 97.1% Engagement preset
        val rngLow = kotlin.random.Random(20261211)
        var bounces = 0
        var lastBounceIdx = -10
        var minGapObserved = Int.MAX_VALUE
        val totalRuns = 1000

        for (i in 0 until totalRuns) {
            val isBounce = com.example.browser.BrowserSessionManager.decideIsBounceSession(
                targetBounceRateTenths = 29,
                totalSoFar = i,
                bouncesSoFar = bounces,
                sessionsSinceLastBounce = i - lastBounceIdx,
                randomUnit = rngLow.nextDouble()
            )
            if (isBounce) {
                if (lastBounceIdx >= 0) {
                    minGapObserved = minOf(minGapObserved, i - lastBounceIdx)
                }
                bounces++
                lastBounceIdx = i
            }
        }

        // Over 1000 sessions, 2.9% bounce = ~29 bounces (97.1% engagement), no back-to-back bounce clusters
        assertTrue("Expected bounces around 29/1000, got $bounces", bounces in 25..33)
        assertTrue("Expected natural spacing >= 5 sessions between bounces, got $minGapObserved", minGapObserved >= 5)

        val bounceArch = com.example.browser.BrowserSessionManager.pickSessionArchetype(
            isBounceSession = true,
            isArticleExplorer = true,
            roll = 10
        )
        assertEquals(com.example.browser.SessionArchetype.QUICK_BOUNCE, bounceArch)
        assertTrue(bounceArch.isBounce)
        assertEquals(0, bounceArch.maxArticleHops)

        val engagedArch = com.example.browser.BrowserSessionManager.pickSessionArchetype(
            isBounceSession = false,
            isArticleExplorer = false,
            roll = 40
        )
        assertTrue(!engagedArch.isBounce)
        assertTrue(engagedArch.durationRange.first >= 20)

        val fp = FingerprintGenerator.generate(cycleNumber = 1, profileIndex = 1)
        val js = fp.buildInjectionScript(isolateStorage = true)
        assertTrue(js.contains("__ppFlushEngagementUnload"))
    }

    @Test
    fun trafficSource_autoUtmAndLandingReferrerProtection_preventNotSet() {
        val g = com.example.data.TrafficSource.GOOGLE_SEARCH
        assertEquals(
            "https://example.com/post?utm_source=google&utm_medium=organic&utm_campaign=organic_search",
            g.appendUtmParamsIfMissing("https://example.com/post")
        )
        assertEquals(
            "https://example.com/post?id=5&utm_source=google&utm_medium=organic&utm_campaign=organic_search#top",
            g.appendUtmParamsIfMissing("https://example.com/post?id=5#top")
        )
        assertEquals(
            "https://example.com/post?utm_source=custom",
            g.appendUtmParamsIfMissing("https://example.com/post?utm_source=custom")
        )
        assertEquals(
            "https://example.com/post",
            com.example.data.TrafficSource.DIRECT.appendUtmParamsIfMissing("https://example.com/post")
        )

        val fp = FingerprintGenerator.generate(cycleNumber = 1, profileIndex = 1)
        val js = fp.buildInjectionScript(
            isolateStorage = true,
            trafficReferrer = g.referrerUrl
        )
        assertTrue(js.contains("isLandingEntryPage"))
        assertTrue(js.contains("ppReferrerGetter"))
    }

    @Test
    fun avgSessionDuration_defaultsToThreeMinutesAndScalesBetweenOneAndTenMinutes() {
        val defaultSettings = com.example.data.RunnerSettings()
        assertEquals(3, defaultSettings.avgSessionDurationMinutes)

        val std = com.example.browser.SessionArchetype.STANDARD_READ
        assertEquals(std.durationRange, com.example.browser.BrowserSessionManager.scaledDurationRange(std, 3))

        val oneMin = com.example.browser.BrowserSessionManager.scaledDurationRange(std, 1)
        val tenMin = com.example.browser.BrowserSessionManager.scaledDurationRange(std, 10)
        assertTrue(oneMin.first >= 18)
        assertTrue(oneMin.last < std.durationRange.first)
        assertTrue(tenMin.first > std.durationRange.last)

        val clampedLow = com.example.browser.BrowserSessionManager.scaledDurationRange(std, 0)
        val clampedHigh = com.example.browser.BrowserSessionManager.scaledDurationRange(std, 25)
        assertEquals(oneMin, clampedLow)
        assertEquals(tenMin, clampedHigh)

        val bounce = com.example.browser.SessionArchetype.QUICK_BOUNCE
        assertEquals(bounce.durationRange, com.example.browser.BrowserSessionManager.scaledDurationRange(bounce, 1))
        assertEquals(bounce.durationRange, com.example.browser.BrowserSessionManager.scaledDurationRange(bounce, 10))
    }

    @Test
    fun engagementIdleWindows_maintainsRealisticActiveEngagementRatio() {
        val fp = FingerprintGenerator.generate(cycleNumber = 1, profileIndex = 1)
        val js = fp.buildInjectionScript(isolateStorage = true)
        assertTrue(js.contains("__ppSetEngagementActive"))
        assertTrue(js.contains("__ppFlushedUnload"))

        // Short bounce/under-32s sessions keep zero idle windows
        assertTrue(com.example.browser.BrowserSessionManager.planEngagementIdleWindows(10_000L).isEmpty())
        assertTrue(com.example.browser.BrowserSessionManager.planEngagementIdleWindows(28_000L).isEmpty())

        val rng = kotlin.random.Random(20261218)
        listOf(180_000L, 315_000L, 600_000L).forEach { sessionMs ->
            var activeRatioSum = 0.0
            val runs = 40
            repeat(runs) {
                val windows = com.example.browser.BrowserSessionManager.planEngagementIdleWindows(sessionMs, rng)
                assertTrue("Expected at least 1 idle window for ${sessionMs}ms", windows.isNotEmpty())
                // Opening active buffer must stay >= 14s so GA4 always counts engaged session
                assertTrue(windows.first().startOffsetMs >= 14_000L)
                // Closing active buffer must stay visible for final scroll + user_engagement flush
                assertTrue(windows.last().endOffsetMs <= sessionMs - 8_000L)
                // Windows must be strictly ordered and non-overlapping
                for (i in 0 until windows.size - 1) {
                    assertTrue(windows[i].endOffsetMs <= windows[i + 1].startOffsetMs)
                }
                val idleMs = windows.sumOf { it.endOffsetMs - it.startOffsetMs }
                val activeRatio = (sessionMs - idleMs).toDouble() / sessionMs
                assertTrue(
                    "Expected realistic active ratio in 0.50..0.72 for ${sessionMs}ms, got $activeRatio",
                    activeRatio in 0.50..0.72
                )
                activeRatioSum += activeRatio
            }
            val avgActiveRatio = activeRatioSum / runs
            assertTrue(
                "Expected avg active ratio in 0.54..0.69 for ${sessionMs}ms, got $avgActiveRatio",
                avgActiveRatio in 0.54..0.69
            )
        }
    }

    @Test
    fun videoLinks_defaultsEmptyAndMatchesNormalizedRumbleUrls() {
        val defaultSettings = com.example.data.RunnerSettings()
        assertEquals("", defaultSettings.videoUrl)

        val rawRumble = """
            https://rumble.com/v1abcde-sample-video.html
            rumble.com/v2xyz12-another-clip.html/
        """.trimIndent()
        val parsed = com.example.data.UrlParser.parseLinks(rawRumble)
        assertEquals(2, parsed.size)

        val normalizedSet = parsed.map { it.trim().trimEnd('/').lowercase() }.toSet()
        assertTrue(
            com.example.browser.BrowserSessionManager.isVideoSessionUrl(
                "https://rumble.com/v1abcde-sample-video.html",
                normalizedSet
            )
        )
        assertTrue(
            com.example.browser.BrowserSessionManager.isVideoSessionUrl(
                "https://rumble.com/v2xyz12-another-clip.html",
                normalizedSet
            )
        )
        assertTrue(
            !com.example.browser.BrowserSessionManager.isVideoSessionUrl(
                "https://example.com/article",
                normalizedSet
            )
        )
        assertTrue(
            !com.example.browser.BrowserSessionManager.isVideoSessionUrl(
                "https://rumble.com/v1abcde-sample-video.html",
                emptySet()
            )
        )
    }

    @Test
    fun targetVideoViews_defaultsUnlimitedAndStopsAtExactTarget() {
        val defaultSettings = com.example.data.RunnerSettings()
        assertEquals(0, defaultSettings.targetVideoViews)

        // 0 means unlimited -> never auto-stops
        assertTrue(!com.example.browser.BrowserSessionManager.hasReachedVideoViewTarget(100, 0))
        assertTrue(!com.example.browser.BrowserSessionManager.hasReachedVideoViewTarget(10_000, 0))

        // Positive targets stop exactly once completed >= target
        assertTrue(!com.example.browser.BrowserSessionManager.hasReachedVideoViewTarget(99, 100))
        assertTrue(com.example.browser.BrowserSessionManager.hasReachedVideoViewTarget(100, 100))
        assertTrue(com.example.browser.BrowserSessionManager.hasReachedVideoViewTarget(101, 100))
        assertTrue(!com.example.browser.BrowserSessionManager.hasReachedVideoViewTarget(9_999, 10_000))
        assertTrue(com.example.browser.BrowserSessionManager.hasReachedVideoViewTarget(10_000, 10_000))
    }

    @Test
    fun shouldFinishVideoWatch_watchesFullVideoAndFallsBackSafely() {
        // 7-min video should NOT stop at 3-min fallback timer while still playing
        assertTrue(
            !com.example.browser.BrowserSessionManager.shouldFinishVideoWatch(
                elapsedMs = 180_000L,
                fallbackTargetMs = 180_000L,
                videoFound = true,
                videoEnded = false,
                videoDurationSec = 420.0,
                videoCurrentTimeSec = 175.0
            )
        )
        // Stops once video finishes
        assertTrue(
            com.example.browser.BrowserSessionManager.shouldFinishVideoWatch(
                elapsedMs = 421_000L,
                fallbackTargetMs = 180_000L,
                videoFound = true,
                videoEnded = true,
                videoDurationSec = 420.0,
                videoCurrentTimeSec = 420.0
            )
        )
        // Stops once within last second of full video duration
        assertTrue(
            com.example.browser.BrowserSessionManager.shouldFinishVideoWatch(
                elapsedMs = 90_000L,
                fallbackTargetMs = 180_000L,
                videoFound = true,
                videoEnded = false,
                videoDurationSec = 90.0,
                videoCurrentTimeSec = 89.2
            )
        )
        // Falls back to session duration when no <video> duration is exposed
        assertTrue(
            !com.example.browser.BrowserSessionManager.shouldFinishVideoWatch(
                elapsedMs = 120_000L,
                fallbackTargetMs = 180_000L,
                videoFound = false,
                videoEnded = false,
                videoDurationSec = 0.0,
                videoCurrentTimeSec = 0.0
            )
        )
        assertTrue(
            com.example.browser.BrowserSessionManager.shouldFinishVideoWatch(
                elapsedMs = 180_000L,
                fallbackTargetMs = 180_000L,
                videoFound = false,
                videoEnded = false,
                videoDurationSec = 0.0,
                videoCurrentTimeSec = 0.0
            )
        )
    }

    @Test
    fun shouldTriggerInitialPlayClick_waitsForPageLoadAndVisibleButton() {
        // Still loading -> never click
        assertTrue(
            !com.example.browser.BrowserSessionManager.shouldTriggerInitialPlayClick(
                pageReady = false,
                videoPlaying = false,
                videoEnded = false,
                playButtonVisible = true
            )
        )
        // Page ready, play button not rendered yet -> wait
        assertTrue(
            !com.example.browser.BrowserSessionManager.shouldTriggerInitialPlayClick(
                pageReady = true,
                videoPlaying = false,
                videoEnded = false,
                playButtonVisible = false
            )
        )
        // Already playing or ended -> never click
        assertTrue(
            !com.example.browser.BrowserSessionManager.shouldTriggerInitialPlayClick(
                pageReady = true,
                videoPlaying = true,
                videoEnded = false,
                playButtonVisible = true
            )
        )
        assertTrue(
            !com.example.browser.BrowserSessionManager.shouldTriggerInitialPlayClick(
                pageReady = true,
                videoPlaying = false,
                videoEnded = true,
                playButtonVisible = true
            )
        )
        // Page loaded AND play button visible AND paused -> click Play
        assertTrue(
            com.example.browser.BrowserSessionManager.shouldTriggerInitialPlayClick(
                pageReady = true,
                videoPlaying = false,
                videoEnded = false,
                playButtonVisible = true
            )
        )
    }

    @Test
    fun videoWatchDuration_defaultsThreeMinutesAndRotatesOnSelectedTimer() {
        val defaultSettings = com.example.data.RunnerSettings()
        assertEquals(3, defaultSettings.videoWatchDurationMinutes)

        // Separate video timer runs until selected minutes are reached
        assertTrue(!com.example.browser.BrowserSessionManager.shouldFinishVideoTimer(119_000L, 2))
        assertTrue(com.example.browser.BrowserSessionManager.shouldFinishVideoTimer(120_000L, 2))
        assertTrue(!com.example.browser.BrowserSessionManager.shouldFinishVideoTimer(299_000L, 5))
        assertTrue(com.example.browser.BrowserSessionManager.shouldFinishVideoTimer(300_000L, 5))

        // Clamped between 1 and 30 minutes
        assertTrue(com.example.browser.BrowserSessionManager.shouldFinishVideoTimer(60_000L, 0))
        assertTrue(!com.example.browser.BrowserSessionManager.shouldFinishVideoTimer(59_000L, 0))
        assertTrue(!com.example.browser.BrowserSessionManager.shouldFinishVideoTimer(29 * 60_000L, 60))
        assertTrue(com.example.browser.BrowserSessionManager.shouldFinishVideoTimer(30 * 60_000L, 60))
    }

    @Test
    fun directVideoPlayer_detectsStreamUrlsAndBuildsAutoplayHtml() {
        assertTrue(com.example.browser.BrowserSessionManager.isDirectVideoFileUrl("https://cdn.example.com/clip.mp4"))
        assertTrue(com.example.browser.BrowserSessionManager.isDirectVideoFileUrl("https://cdn.example.com/live/stream.m3u8?token=abc"))
        assertTrue(com.example.browser.BrowserSessionManager.isDirectVideoFileUrl("https://cdn.example.com/video.WEBM#t=10"))
        assertTrue(!com.example.browser.BrowserSessionManager.isDirectVideoFileUrl("https://rumble.com/v1abcde-sample-video.html"))
        assertTrue(!com.example.browser.BrowserSessionManager.isDirectVideoFileUrl("https://example.com/article"))

        val html = com.example.browser.BrowserSessionManager.buildDirectVideoPlayerHtml("https://cdn.example.com/clip.mp4?a=1&b=2")
        assertTrue(html.contains("autoplay"))
        assertTrue(html.contains("muted"))
        assertTrue(html.contains("playsinline"))
        assertTrue(html.contains("a=1&amp;b=2"))
        assertTrue(html.contains("if (!v.paused || v.ended) return;"))
        assertTrue(html.contains("once: true"))
    }

    @Test
    fun videoPlayCheck_retriesAtMostOnceAndNeverTogglesPlayingOrIframeVideo() {
        // Already playing -> never retry / toggle
        assertTrue(
            !com.example.browser.BrowserSessionManager.shouldRetryVideoPlayAfterCheck(
                alreadyRetried = false,
                videoPlaying = true,
                videoEnded = false,
                timeAdvancing = false,
                videoElementFound = true,
                pageReady = true
            )
        )
        // Playback time advancing -> never retry / toggle
        assertTrue(
            !com.example.browser.BrowserSessionManager.shouldRetryVideoPlayAfterCheck(
                alreadyRetried = false,
                videoPlaying = false,
                videoEnded = false,
                timeAdvancing = true,
                videoElementFound = true,
                pageReady = true
            )
        )
        // Cross-origin iframe (video element not inspectable) -> never blindly retry / toggle
        assertTrue(
            !com.example.browser.BrowserSessionManager.shouldRetryVideoPlayAfterCheck(
                alreadyRetried = false,
                videoPlaying = false,
                videoEnded = false,
                timeAdvancing = false,
                videoElementFound = false,
                pageReady = true
            )
        )
        // Already retried once -> stop completely
        assertTrue(
            !com.example.browser.BrowserSessionManager.shouldRetryVideoPlayAfterCheck(
                alreadyRetried = true,
                videoPlaying = false,
                videoEnded = false,
                timeAdvancing = false,
                videoElementFound = true,
                pageReady = true
            )
        )
        // Provably paused real <video> element on loaded page, first check -> allow single retry
        assertTrue(
            com.example.browser.BrowserSessionManager.shouldRetryVideoPlayAfterCheck(
                alreadyRetried = false,
                videoPlaying = false,
                videoEnded = false,
                timeAdvancing = false,
                videoElementFound = true,
                pageReady = true
            )
        )
    }
}
