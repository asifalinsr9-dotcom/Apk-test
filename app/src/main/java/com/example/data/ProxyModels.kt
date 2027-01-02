package com.example.data

import androidx.room.Entity
import androidx.room.PrimaryKey

enum class ProxyProtocol(val label: String) {
    HTTP("HTTP"),
    HTTPS("HTTPS"),
    SOCKS5("SOCKS5")
}

enum class ProxyStatus(val label: String) {
    UNCHECKED("Unchecked"),
    CHECKING("Checking"),
    LIVE("Live"),
    DEAD("Dead")
}

enum class ProxyCategory(val label: String) {
    ROTATING("Rotating Proxy"),
    SINGLE("Single Proxy")
}

enum class ProxyPoolMode(val label: String) {
    ROTATING("Rotating"),
    SINGLE("Single (1x Use)")
}

@Entity(tableName = "proxies")
data class ProxyEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val host: String,
    val port: Int,
    val protocol: String = ProxyProtocol.HTTP.name,
    val username: String = "",
    val password: String = "",
    val status: String = ProxyStatus.UNCHECKED.name,
    val latencyMs: Long? = null,
    val exitIp: String? = null,
    val lastCheckedAt: Long? = null,
    val lastError: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val category: String = ProxyCategory.SINGLE.name,
    val isUsed: Boolean = false,
    val usedAt: Long? = null
) {
    val protocolEnum: ProxyProtocol
        get() = runCatching { ProxyProtocol.valueOf(protocol) }.getOrDefault(ProxyProtocol.HTTP)

    val statusEnum: ProxyStatus
        get() = runCatching { ProxyStatus.valueOf(status) }.getOrDefault(ProxyStatus.UNCHECKED)

    val categoryEnum: ProxyCategory
        get() = runCatching { ProxyCategory.valueOf(category) }.getOrDefault(ProxyCategory.SINGLE)

    val endpointDisplay: String
        get() = "$host:$port"

    val credentialKey: String
        get() = "${protocolEnum.name}:${host.trim().lowercase()}:$port:${username.trim()}:$password"
}

data class ProxyCheckResult(
    val isLive: Boolean,
    val latencyMs: Long?,
    val exitIp: String?,
    val error: String?,
    val countryCode: String? = null
)

object ProxyParser {
    /**
     * Parses single or multi-line proxy entries in formats:
     * - protocol://user:pass@host:port
     * - protocol://host:port
     * - user:pass@host:port
     * - host:port:user:pass
     * - host:port
     */
    fun parseLines(
        raw: String,
        defaultProtocol: ProxyProtocol,
        category: ProxyCategory = ProxyCategory.SINGLE
    ): List<ProxyEntity> {
        val result = mutableListOf<ProxyEntity>()
        raw.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .forEach { line ->
                parseSingle(line, defaultProtocol, category)?.let { result.add(it) }
            }
        return result
    }

    fun parseSingle(
        input: String,
        defaultProtocol: ProxyProtocol,
        category: ProxyCategory = ProxyCategory.SINGLE
    ): ProxyEntity? {
        var text = input.trim()
        if (text.isEmpty()) return null

        var protocol = defaultProtocol
        val schemeIdx = text.indexOf("://")
        if (schemeIdx > 0) {
            val scheme = text.substring(0, schemeIdx).uppercase()
            protocol = when (scheme) {
                "HTTP" -> ProxyProtocol.HTTP
                "HTTPS" -> ProxyProtocol.HTTPS
                "SOCKS5", "SOCKS" -> ProxyProtocol.SOCKS5
                else -> return null
            }
            text = text.substring(schemeIdx + 3)
        }

        var username = ""
        var password = ""

        val atIdx = text.lastIndexOf('@')
        if (atIdx > 0) {
            val creds = text.substring(0, atIdx)
            text = text.substring(atIdx + 1)
            val colonIdx = creds.indexOf(':')
            if (colonIdx >= 0) {
                username = creds.substring(0, colonIdx)
                password = creds.substring(colonIdx + 1)
            } else {
                username = creds
            }
        }

        val parts = text.split(':')
        return when (parts.size) {
            2 -> {
                val host = parts[0].trim()
                val port = parts[1].trim().toIntOrNull() ?: return null
                if (host.isEmpty() || port !in 1..65535) return null
                ProxyEntity(
                    host = host,
                    port = port,
                    protocol = protocol.name,
                    username = username,
                    password = password,
                    category = category.name
                )
            }
            4 -> {
                val host = parts[0].trim()
                val port = parts[1].trim().toIntOrNull() ?: return null
                if (host.isEmpty() || port !in 1..65535) return null
                ProxyEntity(
                    host = host,
                    port = port,
                    protocol = protocol.name,
                    username = parts[2].trim(),
                    password = parts[3].trim(),
                    category = category.name
                )
            }
            else -> null
        }
    }
}

object UrlParser {
    /**
     * Parses single or bulk target links (1 per line, or whitespace/comma separated).
     * Works identically for 1 link or 100+ links.
     */
    fun parseLinks(raw: String): List<String> {
        return raw.lineSequence()
            .flatMap { line -> line.split(',', ';').asSequence() }
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && it.contains('.') }
            .map { link ->
                if (link.startsWith("http://", ignoreCase = true) ||
                    link.startsWith("https://", ignoreCase = true)
                ) {
                    link
                } else {
                    "https://$link"
                }
            }
            .distinct()
            .toList()
    }
}

data class CustomCookie(
    val name: String,
    val value: String,
    val domain: String = "",
    val path: String = "/"
)

object CookieParser {
    /**
     * Parses cookies from:
     * 1. JSON array (Chrome Cookie-Editor / EditThisCookie export)
     * 2. Netscape tab-separated format (domain\tflag\tpath\tsecure\texp\tname\tvalue)
     * 3. Semicolon-separated header string (a=1; b=2) or 1 per line (name=value)
     */
    fun parse(raw: String): List<CustomCookie> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyList()

        if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
            parseJsonCookies(trimmed)?.let { if (it.isNotEmpty()) return it }
        }

        val map = LinkedHashMap<Pair<String, String>, CustomCookie>()
        trimmed.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .forEach { line ->
                val tabParts = line.split('\t')
                if (tabParts.size >= 7) {
                    val domain = tabParts[0].trim()
                    val path = tabParts[2].trim().ifEmpty { "/" }
                    val name = tabParts[5].trim()
                    val value = tabParts[6].trim()
                    if (name.isNotEmpty()) {
                        map[domain.lowercase() to name] = CustomCookie(name, value, domain, path)
                    }
                    return@forEach
                }

                line.split(';')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .forEach { segment ->
                        val eqIdx = segment.indexOf('=')
                        if (eqIdx > 0) {
                            val name = segment.substring(0, eqIdx).trim()
                            val value = segment.substring(eqIdx + 1).trim()
                            val lowerName = name.lowercase()
                            if (name.isNotEmpty() &&
                                lowerName !in setOf("path", "domain", "expires", "max-age", "samesite", "secure", "httponly")
                            ) {
                                map["" to name] = CustomCookie(name = name, value = value)
                            }
                        }
                    }
            }
        return map.values.toList()
    }

    private fun parseJsonCookies(trimmed: String): List<CustomCookie>? {
        return runCatching {
            val array = if (trimmed.startsWith("[")) {
                org.json.JSONArray(trimmed)
            } else {
                org.json.JSONArray().put(org.json.JSONObject(trimmed))
            }
            val map = LinkedHashMap<Pair<String, String>, CustomCookie>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val name = obj.optString("name").trim()
                val value = obj.optString("value")
                val domain = obj.optString("domain").trim()
                val path = obj.optString("path").trim().ifEmpty { "/" }
                if (name.isNotEmpty()) {
                    map[domain.lowercase() to name] = CustomCookie(name, value, domain, path)
                }
            }
            map.values.toList()
        }.getOrNull()
    }
}

enum class TrafficSource(
    val label: String,
    val referrerUrl: String?,
    val analyticsChannel: String,
    val utmSource: String?,
    val utmMedium: String?,
    val utmCampaign: String?
) {
    GOOGLE_SEARCH("Google Search", "https://www.google.com/", "google / organic", "google", "organic", "organic_search"),
    BING_SEARCH("Bing Search", "https://www.bing.com/", "bing / organic", "bing", "organic", "bing_search"),
    YAHOO("Yahoo Search", "https://search.yahoo.com/", "yahoo / organic", "yahoo", "organic", "yahoo_search"),
    DUCKDUCKGO("DuckDuckGo", "https://duckduckgo.com/", "duckduckgo / organic", "duckduckgo", "organic", "ddg_search"),
    ECOSIA("Ecosia", "https://www.ecosia.org/", "ecosia.org / organic", "ecosia.org", "organic", "ecosia_search"),
    FACEBOOK("Facebook", "https://l.facebook.com/", "facebook / social", "facebook", "social", "social_feed"),
    PINTEREST("Pinterest", "https://www.pinterest.com/", "pinterest / organic", "pinterest", "organic", "pin_discovery"),
    TWITTER("Twitter", "https://t.co/", "twitter / social", "twitter", "social", "social_share"),
    YOUTUBE("YouTube", "https://www.youtube.com/", "youtube / video", "youtube", "video", "video_referral"),
    CHATGPT("ChatGPT", "https://chatgpt.com/", "chatgpt.com / ai-assistant", "chatgpt.com", "ai-assistant", "ai_referral"),
    REFERRAL("Referral", "https://www.reddit.com/", "referral / web", "referral", "referral", "web_referral"),
    DIRECT("Direct (None)", null, "direct / none", null, null, null),
    MIX("Mix (All Sources)", null, "mix / auto", null, null, null),
    MEDIAVINE("Mediavine (Journey)", null, "mediavine / auto", null, null, null);

    fun resolveForSession(): TrafficSource {
        if (this == MEDIAVINE) {
            val roll = kotlin.random.Random.nextInt(100)
            return when {
                roll < 30 -> GOOGLE_SEARCH
                roll < 40 -> BING_SEARCH
                roll < 48 -> YAHOO
                roll < 55 -> DUCKDUCKGO
                roll < 60 -> ECOSIA
                roll < 75 -> PINTEREST
                roll < 83 -> FACEBOOK
                roll < 90 -> YOUTUBE
                roll < 95 -> CHATGPT
                else -> REFERRAL
            }
        }
        if (this != MIX) return this
        val pool = entries.filter { it != MIX && it != MEDIAVINE }
        return pool.random()
    }

    fun appendUtmParamsIfMissing(rawUrl: String): String {
        val src = utmSource ?: return rawUrl
        val med = utmMedium ?: return rawUrl
        val camp = utmCampaign ?: return rawUrl
        if (rawUrl.isBlank()) return rawUrl

        val hashIdx = rawUrl.indexOf('#')
        val base = if (hashIdx >= 0) rawUrl.substring(0, hashIdx) else rawUrl
        val fragment = if (hashIdx >= 0) rawUrl.substring(hashIdx) else ""
        if (base.contains("utm_source=", ignoreCase = true)) return rawUrl

        val sep = if (base.contains('?')) "&" else "?"
        return "${base}${sep}utm_source=${src}&utm_medium=${med}&utm_campaign=${camp}${fragment}"
    }
}


