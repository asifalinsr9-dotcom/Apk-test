package com.example.data

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.dataStore by preferencesDataStore(
    name = "runner_prefs",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)

data class RunnerSettings(
    val targetUrl: String = "https://example.com",
    val profileCount: Int = 5,
    val allowDirectFallback: Boolean = true,
    val cookiesEnabled: Boolean = false,
    val rawCookies: String = "",
    val trafficSource: TrafficSource = TrafficSource.GOOGLE_SEARCH,
    val proxyPoolMode: ProxyPoolMode = ProxyPoolMode.ROTATING,
    val savedLicenseKey: String = "",
    val targetBounceRateTenths: Int = 200,
    val autoUtmEnabled: Boolean = true,
    val avgSessionDurationMinutes: Int = 3,
    val videoUrl: String = "",
    val targetVideoViews: Int = 0,
    val videoWatchDurationMinutes: Int = 3
) {
    val targetBouncePercent: Float
        get() = targetBounceRateTenths.coerceIn(0, 400) / 10f

    val targetEngagementPercent: Float
        get() = (1000 - targetBounceRateTenths.coerceIn(0, 400)) / 10f
}

class ProxyRepository(
    private val context: Context,
    private val proxyDao: ProxyDao
) {
    private object Keys {
        val TARGET_URL = stringPreferencesKey("target_url")
        val PROFILE_COUNT = intPreferencesKey("profile_count")
        val ALLOW_DIRECT_FALLBACK = booleanPreferencesKey("allow_direct_fallback")
        val COOKIES_ENABLED = booleanPreferencesKey("cookies_enabled")
        val RAW_COOKIES = stringPreferencesKey("raw_cookies")
        val TRAFFIC_SOURCE = stringPreferencesKey("traffic_source")
        val PROXY_POOL_MODE = stringPreferencesKey("proxy_pool_mode")
        val SAVED_LICENSE_KEY = stringPreferencesKey("saved_license_key")
        val TARGET_BOUNCE_RATE_TENTHS = intPreferencesKey("target_bounce_rate_tenths")
        val AUTO_UTM_ENABLED = booleanPreferencesKey("auto_utm_enabled")
        val AVG_SESSION_DURATION_MINUTES = intPreferencesKey("avg_session_duration_minutes")
        val VIDEO_URL = stringPreferencesKey("video_url")
        val TARGET_VIDEO_VIEWS = intPreferencesKey("target_video_views")
        val VIDEO_WATCH_DURATION_MINUTES = intPreferencesKey("video_watch_duration_minutes")
    }

    val allProxies: Flow<List<ProxyEntity>> = proxyDao.observeAllProxies()
        .catch { emit(emptyList()) }
    val liveProxies: Flow<List<ProxyEntity>> = proxyDao.observeLiveProxies()
        .catch { emit(emptyList()) }

    val settings: Flow<RunnerSettings> = context.dataStore.data
        .catch { e ->
            if (e is IOException) emit(emptyPreferences()) else emit(emptyPreferences())
        }
        .map { prefs ->
            val savedSource = prefs[Keys.TRAFFIC_SOURCE]?.let { name ->
                runCatching { TrafficSource.valueOf(name) }.getOrNull()
            } ?: TrafficSource.GOOGLE_SEARCH
            val savedPoolMode = prefs[Keys.PROXY_POOL_MODE]?.let { name ->
                runCatching { ProxyPoolMode.valueOf(name) }.getOrNull()
            } ?: ProxyPoolMode.ROTATING
            RunnerSettings(
                targetUrl = prefs[Keys.TARGET_URL] ?: "https://example.com",
                profileCount = (prefs[Keys.PROFILE_COUNT] ?: 5).let { if (it in listOf(5, 10, 20)) it else 5 },
                allowDirectFallback = prefs[Keys.ALLOW_DIRECT_FALLBACK] ?: true,
                cookiesEnabled = prefs[Keys.COOKIES_ENABLED] ?: false,
                rawCookies = prefs[Keys.RAW_COOKIES] ?: "",
                trafficSource = savedSource,
                proxyPoolMode = savedPoolMode,
                savedLicenseKey = prefs[Keys.SAVED_LICENSE_KEY] ?: "",
                targetBounceRateTenths = (prefs[Keys.TARGET_BOUNCE_RATE_TENTHS] ?: 200).coerceIn(0, 400),
                autoUtmEnabled = prefs[Keys.AUTO_UTM_ENABLED] ?: true,
                avgSessionDurationMinutes = (prefs[Keys.AVG_SESSION_DURATION_MINUTES] ?: 3).coerceIn(1, 10),
                videoUrl = prefs[Keys.VIDEO_URL] ?: "",
                targetVideoViews = (prefs[Keys.TARGET_VIDEO_VIEWS] ?: 0).coerceIn(0, 1_000_000),
                videoWatchDurationMinutes = (prefs[Keys.VIDEO_WATCH_DURATION_MINUTES] ?: 3).coerceIn(1, 30)
            )
        }
        .catch { emit(RunnerSettings()) }

    suspend fun getAllProxiesSnapshot(): List<ProxyEntity> = proxyDao.getAllProxiesSnapshot()

    suspend fun getUnusedProxiesByCategory(category: ProxyCategory): List<ProxyEntity> =
        proxyDao.getUnusedProxiesByCategory(category.name)

    suspend fun addProxy(proxy: ProxyEntity): Long = proxyDao.insertProxy(proxy)

    suspend fun addProxies(proxies: List<ProxyEntity>) = proxyDao.insertProxies(proxies)

    suspend fun markChecking(id: Long) {
        proxyDao.updateCheckStatus(
            id = id,
            status = ProxyStatus.CHECKING.name,
            latencyMs = null,
            exitIp = null,
            checkedAt = null,
            error = null
        )
    }

    suspend fun updateCheckResult(id: Long, result: ProxyCheckResult) {
        proxyDao.updateCheckStatus(
            id = id,
            status = if (result.isLive) ProxyStatus.LIVE.name else ProxyStatus.DEAD.name,
            latencyMs = result.latencyMs,
            exitIp = result.exitIp,
            checkedAt = System.currentTimeMillis(),
            error = result.error
        )
    }

    suspend fun markProxyUsed(id: Long, exitIp: String?) {
        proxyDao.markProxyUsed(
            id = id,
            usedAt = System.currentTimeMillis(),
            exitIp = exitIp?.takeIf { it.isNotBlank() }
        )
    }

    suspend fun deleteProxy(id: Long) = proxyDao.deleteProxyById(id)

    suspend fun deleteDeadProxies() = proxyDao.deleteDeadProxies()

    suspend fun deleteDeadProxiesByCategory(category: ProxyCategory) =
        proxyDao.deleteDeadProxiesByCategory(category.name)

    suspend fun deleteUsedProxies() = proxyDao.deleteUsedProxies()

    suspend fun saveTargetUrl(url: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.TARGET_URL] = url
        }
    }

    suspend fun saveProfileCount(count: Int) {
        context.dataStore.edit { prefs ->
            prefs[Keys.PROFILE_COUNT] = count
        }
    }

    suspend fun saveAllowDirectFallback(allow: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.ALLOW_DIRECT_FALLBACK] = allow
        }
    }

    suspend fun saveCookiesEnabled(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.COOKIES_ENABLED] = enabled
        }
    }

    suspend fun saveRawCookies(raw: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.RAW_COOKIES] = raw
        }
    }

    suspend fun saveTrafficSource(source: TrafficSource) {
        context.dataStore.edit { prefs ->
            prefs[Keys.TRAFFIC_SOURCE] = source.name
        }
    }

    suspend fun saveProxyPoolMode(mode: ProxyPoolMode) {
        context.dataStore.edit { prefs ->
            prefs[Keys.PROXY_POOL_MODE] = mode.name
        }
    }

    suspend fun saveLicenseKey(keyCode: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.SAVED_LICENSE_KEY] = keyCode
        }
    }

    suspend fun saveTargetBounceRateTenths(tenths: Int) {
        context.dataStore.edit { prefs ->
            prefs[Keys.TARGET_BOUNCE_RATE_TENTHS] = tenths.coerceIn(0, 400)
        }
    }

    suspend fun saveAutoUtmEnabled(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.AUTO_UTM_ENABLED] = enabled
        }
    }

    suspend fun saveAvgSessionDurationMinutes(minutes: Int) {
        context.dataStore.edit { prefs ->
            prefs[Keys.AVG_SESSION_DURATION_MINUTES] = minutes.coerceIn(1, 10)
        }
    }

    suspend fun saveVideoUrl(url: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.VIDEO_URL] = url
        }
    }

    suspend fun saveTargetVideoViews(views: Int) {
        context.dataStore.edit { prefs ->
            prefs[Keys.TARGET_VIDEO_VIEWS] = views.coerceIn(0, 1_000_000)
        }
    }

    suspend fun saveVideoWatchDurationMinutes(minutes: Int) {
        context.dataStore.edit { prefs ->
            prefs[Keys.VIDEO_WATCH_DURATION_MINUTES] = minutes.coerceIn(1, 30)
        }
    }
}
