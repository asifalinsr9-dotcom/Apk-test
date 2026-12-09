package com.example.browser

import com.example.data.CustomCookie
import java.util.UUID
import kotlin.random.Random

data class BrowserFingerprint(
    val profileId: String,
    val cycleNumber: Int,
    val deviceId: String,
    val userAgent: String,
    val platform: String,
    val vendor: String,
    val screenWidth: Int,
    val screenHeight: Int,
    val devicePixelRatio: Double,
    val hardwareConcurrency: Int,
    val deviceMemory: Int,
    val maxTouchPoints: Int,
    val canvasNoiseSeed: Int,
    val canvasHash: String,
    val webglVendor: String,
    val webglRenderer: String,
    val language: String,
    val isMobile: Boolean
) {
    val screenSummary: String
        get() = "${screenWidth}x${screenHeight} @${devicePixelRatio}x"

    fun buildInjectionScript(
        isolateStorage: Boolean = false,
        customCookies: List<CustomCookie> = emptyList(),
        trafficReferrer: String? = null
    ): String {
        val escapedUa = escapeJs(userAgent)
        val escapedPlatform = escapeJs(platform)
        val escapedVendor = escapeJs(vendor)
        val escapedWebglVendor = escapeJs(webglVendor)
        val escapedWebglRenderer = escapeJs(webglRenderer)
        val escapedDeviceId = escapeJs(deviceId)
        val escapedLang = escapeJs(language)
        val langShort = escapeJs(language.substringBefore('-'))
        val seedCookiesJson = FingerprintGenerator.cookiesToJsArray(customCookies)
        val cleanReferrer = trafficReferrer?.trim()?.takeIf { it.isNotEmpty() }
        val referrerOverrideJs = if (cleanReferrer != null) {
            val escapedReferrer = escapeJs(cleanReferrer)
            """
            try {
              const origRefDesc = Object.getOwnPropertyDescriptor(Document.prototype, 'referrer');
              const nativeRefGetter = origRefDesc && origRefDesc.get ? origRefDesc.get : null;
              Object.defineProperty(Document.prototype, 'referrer', {
                get: function() {
                  try {
                    const nr = nativeRefGetter ? (nativeRefGetter.call(this) || '') : '';
                    const curHost = (window.location && window.location.hostname ? window.location.hostname : '').toLowerCase();
                    if (nr && curHost && nr.toLowerCase().indexOf(curHost) !== -1) {
                      return nr;
                    }
                    return '$escapedReferrer';
                  } catch (e) {
                    return '$escapedReferrer';
                  }
                },
                configurable: true
              });
            } catch (e) {}
            """.trimIndent()
        } else {
            ""
        }

        val storageSandboxJs = if (isolateStorage) {
            """
            try {
              const cookieStore = new Map();
              const applyCookieList = (items) => {
                if (!Array.isArray(items)) return;
                const curHost = (window.location && window.location.hostname ? window.location.hostname : '').toLowerCase();
                items.forEach(c => {
                  try {
                    const dom = String(c.domain || '').replace(/^\./, '').toLowerCase();
                    if (!dom || !curHost || curHost === dom || curHost.endsWith('.' + dom)) {
                      if (c.name) cookieStore.set(String(c.name), String(c.value || ''));
                    }
                  } catch (e) {}
                });
              };
              applyCookieList($seedCookiesJson);
              window.__ppInjectCookies = applyCookieList;
              Object.defineProperty(Document.prototype, 'cookie', {
                get: function() {
                  const pairs = [];
                  cookieStore.forEach((v, k) => pairs.push(k + '=' + v));
                  return pairs.join('; ');
                },
                set: function(raw) {
                  if (!raw) return;
                  const first = String(raw).split(';')[0];
                  const eq = first.indexOf('=');
                  if (eq > 0) {
                    const k = first.slice(0, eq).trim();
                    const v = first.slice(eq + 1).trim();
                    if (raw.toLowerCase().includes('max-age=0')) {
                      cookieStore.delete(k);
                    } else {
                      cookieStore.set(k, v);
                    }
                  }
                },
                configurable: true
              });
              const createMemStorage = () => {
                const m = new Map();
                return {
                  getItem: (k) => m.has(String(k)) ? m.get(String(k)) : null,
                  setItem: (k, v) => { m.set(String(k), String(v)); },
                  removeItem: (k) => { m.delete(String(k)); },
                  clear: () => { m.clear(); },
                  key: (i) => Array.from(m.keys())[i] || null,
                  get length() { return m.size; }
                };
              };
              const ls = createMemStorage();
              const ss = createMemStorage();
              Object.defineProperty(window, 'localStorage', { get: () => ls, configurable: true });
              Object.defineProperty(window, 'sessionStorage', { get: () => ss, configurable: true });
            } catch (e) {}
            """.trimIndent()
        } else {
            ""
        }

        return """
            (function() {
              if (window.__ppFingerprintApplied) return;
              window.__ppFingerprintApplied = true;
              const def = function(obj, prop, getter) {
                try {
                  Object.defineProperty(obj, prop, {
                    get: getter,
                    configurable: true
                  });
                } catch (e) {}
              };

              def(Navigator.prototype, 'userAgent', () => '$escapedUa');
              def(Navigator.prototype, 'appVersion', () => '${escapedUa.removePrefix("Mozilla/")}');
              def(Navigator.prototype, 'platform', () => '$escapedPlatform');
              def(Navigator.prototype, 'vendor', () => '$escapedVendor');
              def(Navigator.prototype, 'hardwareConcurrency', () => $hardwareConcurrency);
              def(Navigator.prototype, 'deviceMemory', () => $deviceMemory);
              def(Navigator.prototype, 'maxTouchPoints', () => $maxTouchPoints);
              def(Navigator.prototype, 'language', () => '$escapedLang');
              def(Navigator.prototype, 'languages', () => ['$escapedLang', '$langShort']);
              def(Navigator.prototype, 'webdriver', () => false);

              // Ensure analytics trackers treat every active in-app browser as foreground & visible
              def(Document.prototype, 'hidden', () => false);
              def(Document.prototype, 'visibilityState', () => 'visible');
              def(Document.prototype, 'webkitHidden', () => false);
              def(Document.prototype, 'webkitVisibilityState', () => 'visible');
              try {
                Document.prototype.hasFocus = function() { return true; };
              } catch (e) {}

              $referrerOverrideJs

              $storageSandboxJs

              def(Screen.prototype, 'width', () => $screenWidth);
              def(Screen.prototype, 'height', () => $screenHeight);
              def(Screen.prototype, 'availWidth', () => $screenWidth);
              def(Screen.prototype, 'availHeight', () => ${screenHeight - 48});
              def(Screen.prototype, 'colorDepth', () => 24);
              def(Screen.prototype, 'pixelDepth', () => 24);
              def(window, 'devicePixelRatio', () => $devicePixelRatio);

              const seed = $canvasNoiseSeed;
              const noise = (i) => ((seed * 9301 + i * 49297 + 233280) % 3) - 1;
              try {
                const origGetImageData = CanvasRenderingContext2D.prototype.getImageData;
                CanvasRenderingContext2D.prototype.getImageData = function(sx, sy, sw, sh) {
                  const img = origGetImageData.apply(this, arguments);
                  for (let i = 0; i < img.data.length && i < 120; i += 16) {
                    img.data[i] = Math.max(0, Math.min(255, img.data[i] + noise(i)));
                  }
                  return img;
                };
                const origToDataURL = HTMLCanvasElement.prototype.toDataURL;
                HTMLCanvasElement.prototype.toDataURL = function() {
                  try {
                    const ctx = this.getContext('2d');
                    if (ctx && this.width > 0 && this.height > 0) {
                      const img = origGetImageData.call(ctx, 0, 0, Math.min(4, this.width), Math.min(4, this.height));
                      img.data[0] = Math.max(0, Math.min(255, img.data[0] + noise(7)));
                      ctx.putImageData(img, 0, 0);
                    }
                  } catch (e) {}
                  return origToDataURL.apply(this, arguments);
                };
              } catch (e) {}

              const patchWebGL = (proto) => {
                if (!proto || !proto.getParameter) return;
                const orig = proto.getParameter;
                proto.getParameter = function(param) {
                  if (param === 37445) return '$escapedWebglVendor';
                  if (param === 37446) return '$escapedWebglRenderer';
                  if (param === 7936) return '$escapedWebglVendor';
                  if (param === 7937) return '$escapedWebglRenderer';
                  return orig.apply(this, arguments);
                };
              };
              try { patchWebGL(WebGLRenderingContext && WebGLRenderingContext.prototype); } catch (e) {}
              try { patchWebGL(WebGL2RenderingContext && WebGL2RenderingContext.prototype); } catch (e) {}

              try {
                if (navigator.mediaDevices && navigator.mediaDevices.enumerateDevices) {
                  const origEnum = navigator.mediaDevices.enumerateDevices.bind(navigator.mediaDevices);
                  navigator.mediaDevices.enumerateDevices = async function() {
                    const list = await origEnum();
                    return list.map((d, idx) => ({
                      deviceId: '$escapedDeviceId-' + idx,
                      groupId: '$escapedDeviceId-grp',
                      kind: d.kind,
                      label: d.label
                    }));
                  };
                }
              } catch (e) {}

              window.__proxyPulseProfile = {
                deviceId: '$escapedDeviceId',
                canvasHash: '${escapeJs(canvasHash)}',
                webglVendor: '$escapedWebglVendor',
                webglRenderer: '$escapedWebglRenderer',
                screen: '${screenWidth}x${screenHeight}'
              };
            })();
        """.trimIndent()
    }

    private fun escapeJs(raw: String): String {
        return raw.replace("\\", "\\\\")
            .replace("'", "\\'")
            .replace("\n", "")
            .replace("\r", "")
    }
}

object FingerprintGenerator {

    private data class DevicePreset(
        val uaTemplate: String,
        val platform: String,
        val vendor: String,
        val screens: List<Triple<Int, Int, Double>>,
        val gpus: List<Pair<String, String>>,
        val isMobile: Boolean,
        val touchPoints: Int
    )

    private val presets = listOf(
        DevicePreset(
            uaTemplate = "Mozilla/5.0 (Linux; Android 14; Pixel 8 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/{CHROME} Mobile Safari/537.36",
            platform = "Linux armv8l",
            vendor = "Google Inc.",
            screens = listOf(Triple(412, 915, 2.625), Triple(393, 851, 2.75), Triple(448, 998, 3.0)),
            gpus = listOf("Google Inc. (ARM)" to "Mali-G715 Immortalis MP7", "Qualcomm" to "Adreno (TM) 740"),
            isMobile = true,
            touchPoints = 5
        ),
        DevicePreset(
            uaTemplate = "Mozilla/5.0 (Linux; Android 15; SM-S928B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/{CHROME} Mobile Safari/537.36",
            platform = "Linux aarch64",
            vendor = "Google Inc.",
            screens = listOf(Triple(384, 854, 3.0), Triple(412, 915, 2.625), Triple(360, 800, 3.0)),
            gpus = listOf("Qualcomm" to "Adreno (TM) 750", "Samsung" to "Xclipse 940"),
            isMobile = true,
            touchPoints = 5
        ),
        DevicePreset(
            uaTemplate = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_{MINOR} like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.{MINOR} Mobile/15E148 Safari/604.{PATCH}",
            platform = "iPhone",
            vendor = "Apple Computer, Inc.",
            screens = listOf(Triple(390, 844, 3.0), Triple(393, 852, 3.0), Triple(430, 932, 3.0)),
            gpus = listOf("Apple Inc." to "Apple GPU"),
            isMobile = true,
            touchPoints = 5
        ),
        DevicePreset(
            uaTemplate = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/{CHROME} Safari/537.36",
            platform = "Win32",
            vendor = "Google Inc.",
            screens = listOf(Triple(1920, 1080, 1.0), Triple(1366, 768, 1.0), Triple(1536, 864, 1.25), Triple(2560, 1440, 1.0)),
            gpus = listOf(
                "Google Inc. (NVIDIA)" to "ANGLE (NVIDIA, NVIDIA GeForce RTX 3060 Direct3D11 vs_5_0 ps_5_0)",
                "Google Inc. (Intel)" to "ANGLE (Intel, Intel(R) Iris(R) Xe Graphics Direct3D11 vs_5_0 ps_5_0)",
                "Google Inc. (AMD)" to "ANGLE (AMD, AMD Radeon RX 6700 XT Direct3D11 vs_5_0 ps_5_0)"
            ),
            isMobile = false,
            touchPoints = 0
        ),
        DevicePreset(
            uaTemplate = "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_6_1) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/{CHROME} Safari/537.36",
            platform = "MacIntel",
            vendor = "Google Inc.",
            screens = listOf(Triple(1440, 900, 2.0), Triple(1680, 1050, 2.0), Triple(1728, 1117, 2.0)),
            gpus = listOf("Apple" to "Apple M2 Pro", "Apple" to "Apple M3", "Intel Inc." to "Intel Iris Plus OpenGL Engine"),
            isMobile = false,
            touchPoints = 0
        ),
        DevicePreset(
            uaTemplate = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/{CHROME} Safari/537.36",
            platform = "Linux x86_64",
            vendor = "Google Inc.",
            screens = listOf(Triple(1920, 1080, 1.0), Triple(1280, 720, 1.0), Triple(1600, 900, 1.0)),
            gpus = listOf("Mesa" to "Mesa Intel(R) UHD Graphics 630", "NVIDIA Corporation" to "NVIDIA GeForce GTX 1660/PCIe/SSE2"),
            isMobile = false,
            touchPoints = 0
        )
    )

    private val languages = listOf("en-US", "en-GB", "en-CA", "en-AU")
    private val cores = listOf(4, 6, 8, 12, 16)
    private val memories = listOf(4, 8, 16)

    fun generate(cycleNumber: Int, profileIndex: Int): BrowserFingerprint {
        val preset = presets.random()
        val chromeMajor = Random.nextInt(128, 136)
        val chromeBuild = Random.nextInt(6100, 6999)
        val chromePatch = 10 + ((profileIndex * 11 + Random.nextInt(0, 9)) % 240)
        val chromeVersion = "$chromeMajor.0.$chromeBuild.$chromePatch"

        val baseUa = preset.uaTemplate
            .replace("{CHROME}", chromeVersion)
            .replace("{MINOR}", Random.nextInt(0, 4).toString())
            .replace("{PATCH}", (1 + profileIndex).toString())
        val seed = Random.nextInt(100000, 999999)
        val screen = preset.screens.random()
        val gpu = preset.gpus.random()
        val rawUuid = UUID.randomUUID().toString().uppercase().replace("-", "")
        val deviceId = "DEV-${rawUuid.substring(0, 4)}-${rawUuid.substring(4, 8)}-${rawUuid.substring(8, 12)}"
        val canvasHash = "CV-${rawUuid.substring(12, 20)}"

        return BrowserFingerprint(
            profileId = "P${cycleNumber}_${profileIndex}_${rawUuid.substring(0, 6)}",
            cycleNumber = cycleNumber,
            deviceId = deviceId,
            userAgent = baseUa,
            platform = preset.platform,
            vendor = preset.vendor,
            screenWidth = screen.first,
            screenHeight = screen.second,
            devicePixelRatio = screen.third,
            hardwareConcurrency = cores.random(),
            deviceMemory = memories.random(),
            maxTouchPoints = preset.touchPoints,
            canvasNoiseSeed = seed,
            canvasHash = canvasHash,
            webglVendor = gpu.first,
            webglRenderer = gpu.second,
            language = languages.random(),
            isMobile = preset.isMobile
        )
    }

    fun cookiesToJsArray(cookies: List<CustomCookie>): String {
        if (cookies.isEmpty()) return "[]"
        fun esc(s: String): String = s
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "")
            .replace("\r", "")
        return cookies.joinToString(prefix = "[", postfix = "]", separator = ",") { c ->
            """{"name":"${esc(c.name)}","value":"${esc(c.value)}","domain":"${esc(c.domain)}","path":"${esc(c.path)}"}"""
        }
    }

    fun buildLiveCookieInjectJs(cookies: List<CustomCookie>): String {
        val json = cookiesToJsArray(cookies)
        return """
            (function() {
              try {
                const list = $json;
                if (typeof window.__ppInjectCookies === 'function') {
                  window.__ppInjectCookies(list);
                } else {
                  const curHost = (window.location && window.location.hostname ? window.location.hostname : '').toLowerCase();
                  list.forEach(c => {
                    const dom = String(c.domain || '').replace(/^\./, '').toLowerCase();
                    if (!dom || !curHost || curHost === dom || curHost.endsWith('.' + dom)) {
                      document.cookie = c.name + '=' + (c.value || '') + '; path=' + (c.path || '/');
                    }
                  });
                }
              } catch (e) {}
            })();
        """.trimIndent()
    }
}
