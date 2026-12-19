package com.example.browser

import com.example.data.CustomCookie
import java.io.File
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
    val isMobile: Boolean,
    val timezone: String = "America/New_York",
    val timezoneOffsetMinutes: Int = 300,
    val countryCode: String? = null
) {
    val screenSummary: String
        get() = "${screenWidth}x${screenHeight} @${devicePixelRatio}x"

    private val isAppleOrFirefoxUa: Boolean
        get() = userAgent.contains("iPhone") ||
            userAgent.contains("iPad") ||
            userAgent.contains("Firefox/") ||
            (userAgent.contains("Safari/") && !userAgent.contains("Chrome/") && !userAgent.contains("Chromium/"))

    private val chromeMajorVersion: String?
        get() = Regex("""Chrome/(\d+)""").find(userAgent)?.groupValues?.getOrNull(1)

    private val edgeMajorVersion: String?
        get() = Regex("""Edg(?:A|iOS)?/(\d+)""").find(userAgent)?.groupValues?.getOrNull(1)

    private val clientHintPlatformName: String
        get() = when {
            userAgent.contains("Android") -> "Android"
            userAgent.contains("Windows") -> "Windows"
            userAgent.contains("Macintosh") || userAgent.contains("Mac OS") -> "macOS"
            else -> "Linux"
        }

    val secChUaHeader: String?
        get() {
            if (isAppleOrFirefoxUa) return null
            val chromeMajor = chromeMajorVersion ?: return null
            val edgeMajor = edgeMajorVersion
            val brand = if (edgeMajor != null) "Microsoft Edge" else "Google Chrome"
            val ver = edgeMajor ?: chromeMajor
            return "\"Chromium\";v=\"$chromeMajor\", \"$brand\";v=\"$ver\", \"Not-A.Brand\";v=\"24\""
        }

    val secChUaMobileHeader: String?
        get() = if (secChUaHeader != null) (if (isMobile) "?1" else "?0") else null

    val secChUaPlatformHeader: String?
        get() = if (secChUaHeader != null) "\"$clientHintPlatformName\"" else null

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
        val escapedTz = escapeJs(timezone.ifBlank { "America/New_York" })
        val seedCookiesJson = FingerprintGenerator.cookiesToJsArray(customCookies)
        val cleanReferrer = trafficReferrer?.trim()?.takeIf { it.isNotEmpty() }
        val referrerOverrideJs = if (cleanReferrer != null) {
            val escapedReferrer = escapeJs(cleanReferrer)
            """
            try {
              const origRefDesc = Object.getOwnPropertyDescriptor(Document.prototype, 'referrer');
              const nativeRefGetter = origRefDesc && origRefDesc.get ? origRefDesc.get : null;
              const ppReferrerGetter = function() {
                try {
                  const b = window.__ppAnalyticsBridge;
                  const onLanding = (b && typeof b.isLandingEntryPage === 'function') ? !!b.isLandingEntryPage() : false;
                  if (onLanding) {
                    return '$escapedReferrer';
                  }
                  const nr = nativeRefGetter ? (nativeRefGetter.call(this) || '') : '';
                  const curHost = (window.location && window.location.hostname ? window.location.hostname : '').replace(/^www\./, '').toLowerCase();
                  if (nr && curHost && nr.toLowerCase().indexOf(curHost) !== -1) {
                    return nr;
                  }
                  return '$escapedReferrer';
                } catch (e) {
                  return '$escapedReferrer';
                }
              };
              try {
                Object.defineProperty(Document.prototype, 'referrer', {
                  get: ppReferrerGetter,
                  configurable: true
                });
              } catch (eProto) {}
              try {
                if (document && document.referrer !== '$escapedReferrer') {
                  Object.defineProperty(document, 'referrer', {
                    get: ppReferrerGetter,
                    configurable: true
                  });
                }
              } catch (eDoc) {}
            } catch (e) {}
            """.trimIndent()
        } else {
            ""
        }

        val storageSandboxJs = if (isolateStorage) {
            """
            try {
              const cookieStore = new Map();
              const isVisitorAnalyticsCookie = (name) => {
                const n = String(name || '').trim();
                return /^(_ga(_.*)?|_gid|_gat.*|_gali|_gcl_.*|_fbp|_fbc|_clck|_clsk|_ym_.*|_uetsid|_uetvid|__utm.*|_pin_unauth|_ttp|_tt_enable_cookie)$/.test(n);
              };
              const curHostSafe = () => (window.location && window.location.hostname ? window.location.hostname : '').toLowerCase();
              try {
                if (window.__ppAnalyticsBridge && window.__ppAnalyticsBridge.loadProfileCookies) {
                  const savedJson = window.__ppAnalyticsBridge.loadProfileCookies(curHostSafe());
                  const savedPairs = JSON.parse(savedJson || '[]');
                  if (Array.isArray(savedPairs)) {
                    savedPairs.forEach(pair => {
                      if (Array.isArray(pair) && pair.length >= 2 && pair[0]) {
                        cookieStore.set(String(pair[0]), String(pair[1] || ''));
                      }
                    });
                  }
                }
              } catch (e) {}
              const applyCookieList = (items) => {
                if (!Array.isArray(items)) return;
                const curHost = curHostSafe();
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
              try {
                Object.defineProperty(window, '__ppInjectCookies', {
                  value: applyCookieList,
                  enumerable: false,
                  configurable: true
                });
              } catch (e) { window.__ppInjectCookies = applyCookieList; }
              const origCookieDesc = Object.getOwnPropertyDescriptor(Document.prototype, 'cookie');
              const nativeCookieGet = origCookieDesc && origCookieDesc.get ? origCookieDesc.get : null;
              const nativeCookieSet = origCookieDesc && origCookieDesc.set ? origCookieDesc.set : null;
              Object.defineProperty(Document.prototype, 'cookie', {
                get: function() {
                  const merged = new Map();
                  try {
                    const nativeRaw = nativeCookieGet ? String(nativeCookieGet.call(this) || '') : '';
                    if (nativeRaw) {
                      nativeRaw.split(';').forEach(part => {
                        const eq = part.indexOf('=');
                        if (eq > 0) {
                          const k = part.slice(0, eq).trim();
                          if (!isVisitorAnalyticsCookie(k)) {
                            merged.set(k, part.slice(eq + 1).trim());
                          }
                        }
                      });
                    }
                  } catch (e) {}
                  cookieStore.forEach((v, k) => merged.set(k, v));
                  const pairs = [];
                  merged.forEach((v, k) => pairs.push(k + '=' + v));
                  return pairs.join('; ');
                },
                set: function(raw) {
                  if (!raw) return;
                  const first = String(raw).split(';')[0];
                  const eq = first.indexOf('=');
                  if (eq > 0) {
                    const k = first.slice(0, eq).trim();
                    const v = first.slice(eq + 1).trim();
                    const isDelete = raw.toLowerCase().includes('max-age=0');
                    const analyticsOnly = isVisitorAnalyticsCookie(k);
                    if (!analyticsOnly) {
                      try {
                        if (nativeCookieSet) nativeCookieSet.call(this, raw);
                      } catch (e) {}
                    } else {
                      try {
                        if (window.__ppAnalyticsBridge && window.__ppAnalyticsBridge.saveProfileCookie) {
                          window.__ppAnalyticsBridge.saveProfileCookie(curHostSafe(), k, v, isDelete);
                        }
                      } catch (e) {}
                    }
                    if (isDelete) {
                      cookieStore.delete(k);
                    } else {
                      cookieStore.set(k, v);
                    }
                  } else {
                    try {
                      if (nativeCookieSet) nativeCookieSet.call(this, raw);
                    } catch (e) {}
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

        val chromeMajor = chromeMajorVersion
        val edgeMajor = edgeMajorVersion
        val isAppleOrFirefox = isAppleOrFirefoxUa
        val uadPlatform = clientHintPlatformName
        val uaDataSpoofJs = if (isAppleOrFirefox || chromeMajor == null) {
            "def(Navigator.prototype, 'userAgentData', () => undefined);"
        } else {
            val secondBrand = if (edgeMajor != null) "Microsoft Edge" else "Google Chrome"
            val secondVer = edgeMajor ?: chromeMajor
            val pVer = if (uadPlatform == "Windows") "15.0.0" else if (uadPlatform == "Android") "14.0.0" else "14.5.0"
            """
            try {
              const uaBrands = [
                { brand: 'Chromium', version: '$chromeMajor' },
                { brand: '$secondBrand', version: '$secondVer' },
                { brand: 'Not-A.Brand', version: '24' }
              ];
              const uaFullBrands = [
                { brand: 'Chromium', version: '$chromeMajor.0.0.0' },
                { brand: '$secondBrand', version: '$secondVer.0.0.0' },
                { brand: 'Not-A.Brand', version: '24.0.0.0' }
              ];
              const fakeUaData = {
                brands: uaBrands,
                mobile: $isMobile,
                platform: '$uadPlatform',
                getHighEntropyValues: async function(hints) {
                  return {
                    architecture: ${if (isMobile) "'arm'" else "'x86'"},
                    bitness: '64',
                    brands: uaBrands,
                    fullVersionList: uaFullBrands,
                    mobile: $isMobile,
                    model: '',
                    platform: '$uadPlatform',
                    platformVersion: '$pVer',
                    uaFullVersion: '$chromeMajor.0.0.0'
                  };
                },
                toJSON: function() {
                  return { brands: uaBrands, mobile: $isMobile, platform: '$uadPlatform' };
                }
              };
              def(Navigator.prototype, 'userAgentData', () => fakeUaData);
            } catch (e) {}
            """.trimIndent()
        }
        val chromeWindowJs = if (!isAppleOrFirefox && chromeMajor != null) {
            """
            try {
              if (!window.chrome) {
                Object.defineProperty(window, 'chrome', {
                  value: {
                    app: { isInstalled: false, InstallState: { DISABLED: 'disabled', INSTALLED: 'installed', NOT_INSTALLED: 'not_installed' } },
                    csi: function() { return { startE: Date.now(), onloadT: Date.now(), pageT: 420, tran: 15 }; },
                    loadTimes: function() { return { requestTime: Date.now() / 1000, startLoadTime: Date.now() / 1000, finishLoadTime: Date.now() / 1000, wasFetchedViaSpdy: true, npnNegotiatedProtocol: 'h2' }; }
                  },
                  enumerable: true,
                  configurable: true
                });
              }
            } catch (e) {}
            """.trimIndent()
        } else {
            "try { if (window.chrome) { Object.defineProperty(window, 'chrome', { get: () => undefined, configurable: true }); } } catch (e) {}"
        }

        return """
            (function() {
              if (window.__ppFingerprintApplied) return;
              try {
                Object.defineProperty(window, '__ppFingerprintApplied', {
                  value: true,
                  enumerable: false,
                  configurable: true
                });
              } catch (e) { window.__ppFingerprintApplied = true; }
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
              $uaDataSpoofJs

              // Ensure analytics trackers treat every active in-app browser as foreground & visible,
              // then allow clean hidden/pagehide transition when an engaged session finishes so GA4 flushes user_engagement.
              let __ppAllowHidden = false;
              let __ppFlushedUnload = false;
              def(Document.prototype, 'hidden', () => __ppAllowHidden);
              def(Document.prototype, 'visibilityState', () => (__ppAllowHidden ? 'hidden' : 'visible'));
              def(Document.prototype, 'webkitHidden', () => __ppAllowHidden);
              def(Document.prototype, 'webkitVisibilityState', () => (__ppAllowHidden ? 'hidden' : 'visible'));
              try {
                Document.prototype.hasFocus = function() { return !__ppAllowHidden; };
              } catch (e) {}
              try {
                Object.defineProperty(window, '__ppSetEngagementActive', {
                  value: function(isActive) {
                    try {
                      if (__ppFlushedUnload) return;
                      const nextHidden = !isActive;
                      if (__ppAllowHidden === nextHidden) return;
                      __ppAllowHidden = nextHidden;
                      if (nextHidden) {
                        window.dispatchEvent(new Event('blur'));
                        document.dispatchEvent(new Event('visibilitychange'));
                      } else {
                        document.dispatchEvent(new Event('visibilitychange'));
                        window.dispatchEvent(new Event('focus'));
                      }
                    } catch (e) {}
                  },
                  enumerable: false,
                  configurable: true
                });
              } catch (e) {}
              try {
                Object.defineProperty(window, '__ppFlushEngagementUnload', {
                  value: function() {
                    try {
                      __ppFlushedUnload = true;
                      __ppAllowHidden = true;
                      document.dispatchEvent(new Event('visibilitychange'));
                      window.dispatchEvent(new Event('pagehide'));
                    } catch (e) {}
                  },
                  enumerable: false,
                  configurable: true
                });
              } catch (e) {}

              $referrerOverrideJs

              $storageSandboxJs

              try {
                const canSendViaBridge = () => {
                  try {
                    const b = window.__ppAnalyticsBridge;
                    if (!b) return false;
                    if (typeof b.shouldInterceptBeacons === 'function') return !!b.shouldInterceptBeacons();
                    return !!(b.sendRequest || b.sendBeacon);
                  } catch (e) { return false; }
                };
                const isAnalyticsUrl = (rawUrl) => {
                  try {
                    const u = new URL(String(rawUrl || ''), window.location.href);
                    const h = u.hostname.toLowerCase();
                    const p = u.pathname.toLowerCase();
                    if (h === 'stats.g.doubleclick.net' &&
                        (p.indexOf('/g/collect') !== -1 || p.indexOf('/j/collect') !== -1)) {
                      return true;
                    }
                    if (h.indexOf('doubleclick.net') !== -1 ||
                        h.indexOf('googlesyndication.com') !== -1 ||
                        h.indexOf('googleadservices.com') !== -1 ||
                        h.indexOf('adservice.google') !== -1) {
                      return false;
                    }
                    if (h.indexOf('google-analytics.com') !== -1 ||
                        h.indexOf('analytics.google.com') !== -1 ||
                        h.indexOf('mc.yandex.ru') !== -1 ||
                        h.indexOf('clarity.ms') !== -1 ||
                        h.indexOf('bat.bing.com') !== -1 ||
                        h.indexOf('ct.pinterest.com') !== -1 ||
                        h.indexOf('analytics.tiktok.com') !== -1) {
                      return true;
                    }
                    if (h.indexOf('facebook.com') !== -1 && p.indexOf('/tr') === 0) return true;
                    if (p.indexOf('/g/collect') !== -1 || p.indexOf('/j/collect') !== -1) return true;
                    return false;
                  } catch (e) { return false; }
                };
                const serializeBodySync = (data) => {
                  if (data == null) return '';
                  if (typeof data === 'string') return data;
                  if (data instanceof URLSearchParams) return data.toString();
                  if (typeof FormData !== 'undefined' && data instanceof FormData) {
                    const sp = new URLSearchParams();
                    data.forEach((v, k) => { if (typeof v === 'string') sp.append(k, v); });
                    return sp.toString();
                  }
                  if (data instanceof ArrayBuffer || ArrayBuffer.isView(data)) {
                    try {
                      const bytes = data instanceof ArrayBuffer ? new Uint8Array(data) : new Uint8Array(data.buffer, data.byteOffset, data.byteLength);
                      return new TextDecoder().decode(bytes);
                    } catch (e) { return ''; }
                  }
                  try { return String(data); } catch (e) { return ''; }
                };
                const dispatchViaBridge = (absUrl, method, data, explicitCt) => {
                  const b = window.__ppAnalyticsBridge;
                  if (!b) return;
                  const ct = explicitCt || (data && data.type ? String(data.type) : 'text/plain;charset=UTF-8');
                  const sendNow = (bodyStr) => {
                    if (typeof b.sendRequest === 'function') {
                      b.sendRequest(absUrl, method || 'POST', bodyStr || '', ct);
                    } else if (typeof b.sendBeacon === 'function') {
                      b.sendBeacon(absUrl, bodyStr || '', ct);
                    }
                  };
                  if (typeof Blob !== 'undefined' && data instanceof Blob) {
                    if (typeof data.text === 'function') {
                      data.text().then(txt => sendNow(txt)).catch(() => sendNow(''));
                    } else {
                      const reader = new FileReader();
                      reader.onloadend = () => sendNow(typeof reader.result === 'string' ? reader.result : '');
                      reader.readAsText(data);
                    }
                    return;
                  }
                  sendNow(serializeBodySync(data));
                };
                if (navigator.sendBeacon) {
                  const origBeacon = navigator.sendBeacon.bind(navigator);
                  navigator.sendBeacon = function(url, data) {
                    try {
                      if (canSendViaBridge()) {
                        const abs = new URL(String(url), window.location.href).href;
                        dispatchViaBridge(abs, 'POST', data, null);
                        return true;
                      }
                    } catch (e) {}
                    return origBeacon(url, data);
                  };
                }
                if (window.fetch) {
                  const origFetch = window.fetch.bind(window);
                  window.fetch = function(input, init) {
                    try {
                      const reqUrl = typeof input === 'string' ? input : (input && input.url ? input.url : '');
                      const method = ((init && init.method) || (input && input.method) || 'GET').toUpperCase();
                      if (canSendViaBridge() && isAnalyticsUrl(reqUrl) &&
                          (method === 'POST' || (init && init.keepalive))) {
                        const abs = new URL(String(reqUrl), window.location.href).href;
                        const ct = (init && init.headers && (init.headers['Content-Type'] || init.headers['content-type'])) || null;
                        dispatchViaBridge(abs, method, init ? init.body : null, ct);
                        return Promise.resolve(new Response(null, { status: 204 }));
                      }
                    } catch (e) {}
                    return origFetch(input, init);
                  };
                }
                if (window.XMLHttpRequest) {
                  const origOpen = XMLHttpRequest.prototype.open;
                  const origSend = XMLHttpRequest.prototype.send;
                  XMLHttpRequest.prototype.open = function(method, url) {
                    this.__ppMethod = String(method || 'GET').toUpperCase();
                    this.__ppUrl = String(url || '');
                    return origOpen.apply(this, arguments);
                  };
                  XMLHttpRequest.prototype.send = function(body) {
                    try {
                      if (canSendViaBridge() &&
                          this.__ppMethod === 'POST' &&
                          this.__ppUrl && isAnalyticsUrl(this.__ppUrl)) {
                        const abs = new URL(this.__ppUrl, window.location.href).href;
                        dispatchViaBridge(abs, 'POST', body, null);
                        try {
                          Object.defineProperty(this, 'readyState', { value: 4, configurable: true });
                          Object.defineProperty(this, 'status', { value: 204, configurable: true });
                          this.dispatchEvent(new Event('readystatechange'));
                          this.dispatchEvent(new Event('load'));
                          this.dispatchEvent(new Event('loadend'));
                        } catch (e2) {}
                        return;
                      }
                    } catch (e) {}
                    return origSend.apply(this, arguments);
                  };
                }
              } catch (e) {}

              def(Screen.prototype, 'width', () => $screenWidth);
              def(Screen.prototype, 'height', () => $screenHeight);
              def(Screen.prototype, 'availWidth', () => $screenWidth);
              def(Screen.prototype, 'availHeight', () => ${screenHeight - 48});
              def(Screen.prototype, 'colorDepth', () => 24);
              def(Screen.prototype, 'pixelDepth', () => 24);
              def(window, 'devicePixelRatio', () => $devicePixelRatio);
              def(window, 'outerWidth', () => ${if (isMobile) screenWidth else screenWidth});
              def(window, 'outerHeight', () => ${if (isMobile) screenHeight else screenHeight - 40});

              // Sync Intl timezone & Date offset with proxy exit location + block WebRTC IP leaks
              try {
                const OrigDateTimeFormat = Intl.DateTimeFormat;
                const WrappedDateTimeFormat = function(locales, options) {
                  const opts = options && typeof options === 'object' ? Object.assign({}, options) : {};
                  if (!opts.timeZone) opts.timeZone = '$escapedTz';
                  return new OrigDateTimeFormat(locales || '$escapedLang', opts);
                };
                WrappedDateTimeFormat.prototype = OrigDateTimeFormat.prototype;
                WrappedDateTimeFormat.supportedLocalesOf = OrigDateTimeFormat.supportedLocalesOf.bind(OrigDateTimeFormat);
                Intl.DateTimeFormat = WrappedDateTimeFormat;
                const origResolvedOptions = OrigDateTimeFormat.prototype.resolvedOptions;
                OrigDateTimeFormat.prototype.resolvedOptions = function() {
                  const res = origResolvedOptions.apply(this, arguments);
                  if (res && typeof res === 'object') {
                    res.timeZone = '$escapedTz';
                    if (!res.locale) res.locale = '$escapedLang';
                  }
                  return res;
                };
                Date.prototype.getTimezoneOffset = function() {
                  return $timezoneOffsetMinutes;
                };
              } catch (e) {}

              // Prevent WebRTC STUN/ICE UDP packets from leaking real device/VPN IP without breaking ad scripts
              try {
                const SafePeerConnection = function() {
                  this.localDescription = null;
                  this.remoteDescription = null;
                  this.iceConnectionState = 'closed';
                  this.connectionState = 'closed';
                  this.signalingState = 'stable';
                  this.onicecandidate = null;
                  this.onconnectionstatechange = null;
                  this.oniceconnectionstatechange = null;
                };
                SafePeerConnection.prototype = {
                  createOffer: async function() { return { type: 'offer', sdp: '' }; },
                  createAnswer: async function() { return { type: 'answer', sdp: '' }; },
                  setLocalDescription: async function() {},
                  setRemoteDescription: async function() {},
                  addIceCandidate: async function() {},
                  createDataChannel: function() { return { close: function(){}, send: function(){}, readyState: 'closed' }; },
                  getStats: async function() { return new Map(); },
                  addEventListener: function() {},
                  removeEventListener: function() {},
                  close: function() {}
                };
                ['RTCPeerConnection', 'webkitRTCPeerConnection', 'mozRTCPeerConnection'].forEach(name => {
                  try {
                    if (name in window) {
                      Object.defineProperty(window, name, {
                        get: () => SafePeerConnection,
                        configurable: true
                      });
                    }
                  } catch (e2) {}
                });
              } catch (e) {}

              // Realistic network connection & Chrome/pointer matchMedia consistency
              try {
                const rttVal = 35 + (($canvasNoiseSeed % 5) * 10);
                const dlVal = 6 + ($canvasNoiseSeed % 18);
                def(Navigator.prototype, 'connection', () => ({
                  effectiveType: '4g',
                  rtt: rttVal,
                  downlink: dlVal,
                  saveData: false
                }));
              } catch (e) {}
              $chromeWindowJs
              try {
                if (window.matchMedia) {
                  const origMatchMedia = window.matchMedia.bind(window);
                  window.matchMedia = function(query) {
                    const q = String(query || '').toLowerCase();
                    if (q.includes('pointer: coarse') || q.includes('any-pointer: coarse')) {
                      const m = origMatchMedia(query);
                      return { matches: $isMobile, media: query, onchange: null, addListener: m.addListener?.bind(m) || function(){}, removeListener: m.removeListener?.bind(m) || function(){}, addEventListener: m.addEventListener?.bind(m) || function(){}, removeEventListener: m.removeEventListener?.bind(m) || function(){}, dispatchEvent: function(){ return false; } };
                    }
                    if (q.includes('pointer: fine') || q.includes('any-pointer: fine') || q.includes('hover: hover')) {
                      const m = origMatchMedia(query);
                      return { matches: ${!isMobile}, media: query, onchange: null, addListener: m.addListener?.bind(m) || function(){}, removeListener: m.removeListener?.bind(m) || function(){}, addEventListener: m.addEventListener?.bind(m) || function(){}, removeEventListener: m.removeEventListener?.bind(m) || function(){}, dispatchEvent: function(){ return false; } };
                    }
                    return origMatchMedia(query);
                  };
                }
              } catch (e) {}

              const seed = $canvasNoiseSeed;
              const noise = (i) => ((seed * 9301 + i * 49297 + 233280) % 3) - 1;
              try {
                const origGetImageData = CanvasRenderingContext2D.prototype.getImageData;
                CanvasRenderingContext2D.prototype.getImageData = function(sx, sy, sw, sh) {
                  const img = origGetImageData.apply(this, arguments);
                  try {
                    for (let i = 0; i < img.data.length && i < 120; i += 16) {
                      img.data[i] = Math.max(0, Math.min(255, img.data[i] + noise(i)));
                    }
                  } catch (e) {}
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

              // Subtle per-profile AudioBuffer micro-noise
              try {
                if (window.AudioBuffer && AudioBuffer.prototype.getChannelData) {
                  const origChannelData = AudioBuffer.prototype.getChannelData;
                  AudioBuffer.prototype.getChannelData = function() {
                    const arr = origChannelData.apply(this, arguments);
                    try {
                      if (arr && arr.length > 16 && !arr.__ppNoised) {
                        Object.defineProperty(arr, '__ppNoised', { value: true, enumerable: false });
                        const delta = (((seed % 11) - 5) * 1e-7);
                        arr[0] = arr[0] + delta;
                        arr[8] = arr[8] - delta;
                      }
                    } catch (e) {}
                    return arr;
                  };
                }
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

              try {
                Object.defineProperty(window, '__proxyPulseProfile', {
                  value: {
                    deviceId: '$escapedDeviceId',
                    canvasHash: '${escapeJs(canvasHash)}',
                    webglVendor: '$escapedWebglVendor',
                    webglRenderer: '$escapedWebglRenderer',
                    screen: '${screenWidth}x${screenHeight}',
                    timezone: '$escapedTz'
                  },
                  enumerable: false,
                  configurable: true
                });
              } catch (e) {}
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

    private data class DeviceHardwareProfile(
        val platform: String,
        val vendor: String,
        val screens: List<Triple<Int, Int, Double>>,
        val gpus: List<Pair<String, String>>,
        val isMobile: Boolean,
        val touchPoints: Int
    )

    private val androidProfile = DeviceHardwareProfile(
        platform = "Linux armv8l",
        vendor = "Google Inc.",
        screens = listOf(Triple(412, 915, 2.625), Triple(393, 851, 2.75), Triple(448, 998, 3.0), Triple(360, 800, 3.0), Triple(384, 854, 3.0)),
        gpus = listOf("Google Inc. (ARM)" to "Mali-G715 Immortalis MP7", "Qualcomm" to "Adreno (TM) 740", "Qualcomm" to "Adreno (TM) 750", "Samsung" to "Xclipse 940"),
        isMobile = true,
        touchPoints = 5
    )

    private val iphoneProfile = DeviceHardwareProfile(
        platform = "iPhone",
        vendor = "Apple Computer, Inc.",
        screens = listOf(Triple(390, 844, 3.0), Triple(393, 852, 3.0), Triple(430, 932, 3.0), Triple(375, 812, 3.0)),
        gpus = listOf("Apple Inc." to "Apple GPU"),
        isMobile = true,
        touchPoints = 5
    )

    private val ipadProfile = DeviceHardwareProfile(
        platform = "iPad",
        vendor = "Apple Computer, Inc.",
        screens = listOf(Triple(768, 1024, 2.0), Triple(810, 1080, 2.0), Triple(834, 1194, 2.0)),
        gpus = listOf("Apple Inc." to "Apple GPU"),
        isMobile = true,
        touchPoints = 5
    )

    private val windowsProfile = DeviceHardwareProfile(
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
    )

    private val macProfile = DeviceHardwareProfile(
        platform = "MacIntel",
        vendor = "Google Inc.",
        screens = listOf(Triple(1440, 900, 2.0), Triple(1680, 1050, 2.0), Triple(1728, 1117, 2.0)),
        gpus = listOf("Apple" to "Apple M2 Pro", "Apple" to "Apple M3", "Intel Inc." to "Intel Iris Plus OpenGL Engine"),
        isMobile = false,
        touchPoints = 0
    )

    private val linuxProfile = DeviceHardwareProfile(
        platform = "Linux x86_64",
        vendor = "Google Inc.",
        screens = listOf(Triple(1920, 1080, 1.0), Triple(1280, 720, 1.0), Triple(1600, 900, 1.0)),
        gpus = listOf("Mesa" to "Mesa Intel(R) UHD Graphics 630", "NVIDIA Corporation" to "NVIDIA GeForce GTX 1660/PCIe/SSE2"),
        isMobile = false,
        touchPoints = 0
    )

    private val fallbackUserAgents = listOf(
        "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/121.0.0.0 Mobile Safari/537.3",
        "Mozilla/5.0 (Linux; Android 13; SAMSUNG SM-A326B) AppleWebKit/537.36 (KHTML, like Gecko) SamsungBrowser/23.0 Chrome/115.0.0.0 Mobile Safari/537.36",
        "Mozilla/5.0 (iPhone; CPU iPhone OS 17_2 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) CriOS/121.0.6167.171 Mobile/15E148 Safari/604",
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36",
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/129.0.0.0 Safari/537.36"
    )

    private val modernGeneratedUserAgents: List<String> by lazy {
        val chromeVers = listOf(
            "124.0.0.0", "126.0.0.0", "128.0.0.0", "129.0.0.0",
            "130.0.0.0", "131.0.0.0", "132.0.0.0", "133.0.0.0", "134.0.0.0"
        )
        val firefoxVers = listOf("128.0", "130.0", "132.0", "134.0", "135.0")
        val list = ArrayList<String>(420)

        // 1. Latest Android Mobile
        val androidModels = listOf(
            "14; SM-S928B", "14; SM-S918B", "14; SM-S921B", "14; SM-A556E", "14; SM-A356B",
            "13; SM-A546B", "14; SM-A155F", "14; Pixel 8 Pro", "14; Pixel 8", "14; Pixel 8a",
            "15; Pixel 9", "15; Pixel 9 Pro", "13; Pixel 7", "14; 23127PN0CG", "14; 24030PN60G",
            "14; CPH2581", "14; CPH2449", "14; V2307", "14; RMX3771", "14; XQ-DQ54"
        )
        for (model in androidModels) {
            for (cv in chromeVers) {
                list.add("Mozilla/5.0 (Linux; Android $model) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$cv Mobile Safari/537.36")
            }
        }

        // 2. Latest Windows PC (Chrome, Edge, Firefox)
        for (cv in chromeVers) {
            list.add("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$cv Safari/537.36")
            list.add("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$cv Safari/537.36 Edg/$cv")
        }
        for (fv in firefoxVers) {
            list.add("Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:$fv) Gecko/20100101 Firefox/$fv")
        }

        // 3. Latest macOS / Mac (Chrome, Safari, Firefox)
        val macOsVersions = listOf("10_15_7", "14_7_2", "15_1_1", "15_2", "15_3")
        for (cv in chromeVers) {
            list.add("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$cv Safari/537.36")
        }
        val safariPairs = listOf("17.6" to "14_7", "18.0" to "15_0", "18.1" to "15_1", "18.2" to "15_2", "18.3" to "15_3")
        for ((safVer, osVer) in safariPairs) {
            list.add("Mozilla/5.0 (Macintosh; Intel Mac OS X $osVer) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/$safVer Safari/605.1.15")
        }
        for (fv in firefoxVers) {
            for (osVer in macOsVersions.take(3)) {
                list.add("Mozilla/5.0 (Macintosh; Intel Mac OS X $osVer; rv:$fv) Gecko/20100101 Firefox/$fv")
            }
        }

        // 4. Latest Linux PC (Chrome, Chromium, Firefox)
        for (cv in chromeVers) {
            list.add("Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$cv Safari/537.36")
            list.add("Mozilla/5.0 (X11; Ubuntu; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$cv Safari/537.36")
        }
        for (fv in firefoxVers) {
            list.add("Mozilla/5.0 (X11; Linux x86_64; rv:$fv) Gecko/20100101 Firefox/$fv")
            list.add("Mozilla/5.0 (X11; Ubuntu; Linux x86_64; rv:$fv) Gecko/20100101 Firefox/$fv")
        }

        // 5. Latest iPhone & iPad (iOS Safari & Chrome)
        val iosVersions = listOf("17_6_1" to "17.6", "18_0" to "18.0", "18_1_1" to "18.1", "18_2" to "18.2", "18_3" to "18.3")
        for ((iosUnderscore, iosDot) in iosVersions) {
            list.add("Mozilla/5.0 (iPhone; CPU iPhone OS $iosUnderscore like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/$iosDot Mobile/15E148 Safari/604.1")
            list.add("Mozilla/5.0 (iPhone; CPU iPhone OS $iosUnderscore like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) CriOS/131.0.6778.134 Mobile/15E148 Safari/604.1")
            list.add("Mozilla/5.0 (iPad; CPU OS $iosUnderscore like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/$iosDot Mobile/15E148 Safari/604.1")
        }

        list.distinct()
    }

    private fun isModernUserAgent(ua: String): Boolean {
        val obsoleteMarkers = listOf(
            "MSIE", "Trident", "Opera/9", "Presto", "BlackBerry", "Symbian",
            "; wv", "Version/4.0",
            "Windows NT 5.", "Windows NT 6.",
            "Android 4.", "Android 5.", "Android 6.", "Android 7.", "Android 8.", "Android 9.",
            "Mac OS X 10_9", "Mac OS X 10_10", "Mac OS X 10_11", "Mac OS X 10_12", "Mac OS X 10_13"
        )
        if (obsoleteMarkers.any { ua.contains(it, ignoreCase = true) }) return false

        val chromeMajor = Regex("""Chrome/(\d+)""").find(ua)?.groupValues?.getOrNull(1)?.toIntOrNull()
        if (chromeMajor != null) return chromeMajor >= 115

        val firefoxMajor = Regex("""Firefox/(\d+)""").find(ua)?.groupValues?.getOrNull(1)?.toIntOrNull()
        if (firefoxMajor != null) return firefoxMajor >= 115

        val safariMajor = Regex("""Version/(\d+)""").find(ua)?.groupValues?.getOrNull(1)?.toIntOrNull()
        if (safariMajor != null && ua.contains("Safari/", ignoreCase = true)) return safariMajor >= 16

        return ua.contains("CriOS/1", ignoreCase = true)
    }

    private val uaLock = Any()
    private val customUaPool = mutableListOf<String>()
    private val modernUaPool = mutableListOf<String>()
    private val uaDeck = ArrayDeque<String>()

    private val languages = listOf("en-US", "en-GB", "en-CA", "en-AU")
    private val cores = listOf(4, 6, 8, 12, 16)
    private val memories = listOf(4, 8, 16)

    fun init(context: android.content.Context) {
        synchronized(uaLock) {
            if (customUaPool.size > 20 && modernUaPool.isNotEmpty()) return
            runCatching {
                context.assets.open("user_agents.json").bufferedReader().use { reader ->
                    val parsed = parseJsonStringArray(reader.readText())
                    if (parsed.isNotEmpty()) {
                        customUaPool.clear()
                        customUaPool.addAll(parsed.distinct())
                        rebuildModernUaPoolLocked()
                        uaDeck.clear()
                    }
                }
            }
        }
    }

    val userAgentPoolSize: Int
        get() = synchronized(uaLock) {
            ensurePoolLoadedLocked()
            customUaPool.size
        }

    private fun rebuildModernUaPoolLocked() {
        val modernFromAssets = customUaPool.filter { isModernUserAgent(it) }
        modernUaPool.clear()
        modernUaPool.addAll((modernFromAssets + modernGeneratedUserAgents).distinct())
    }

    private fun ensurePoolLoadedLocked() {
        if (customUaPool.isNotEmpty() && modernUaPool.isNotEmpty()) return
        val devFiles = listOf(
            File("app/src/main/assets/user_agents.json"),
            File("src/main/assets/user_agents.json")
        )
        for (file in devFiles) {
            if (file.isFile) {
                val parsed = runCatching { parseJsonStringArray(file.readText()) }.getOrNull().orEmpty()
                if (parsed.isNotEmpty()) {
                    customUaPool.clear()
                    customUaPool.addAll(parsed.distinct())
                    rebuildModernUaPoolLocked()
                    return
                }
            }
        }
        if (customUaPool.isEmpty()) {
            customUaPool.addAll(fallbackUserAgents)
        }
        rebuildModernUaPoolLocked()
    }

    fun nextUniqueUserAgent(excludeUa: String? = null): String {
        synchronized(uaLock) {
            ensurePoolLoadedLocked()
            if (uaDeck.isEmpty()) {
                val source = if (modernUaPool.isNotEmpty()) modernUaPool else customUaPool
                uaDeck.addAll(source.shuffled(Random))
            }
            var chosen = uaDeck.removeFirst()
            if (chosen == excludeUa && uaDeck.isNotEmpty()) {
                uaDeck.addLast(chosen)
                chosen = uaDeck.removeFirst()
            }
            return chosen
        }
    }

    internal fun parseJsonStringArray(raw: String): List<String> {
        val result = ArrayList<String>(1300)
        var i = 0
        val n = raw.length
        while (i < n) {
            if (raw[i] == '"') {
                i++
                val sb = StringBuilder()
                while (i < n) {
                    val ch = raw[i]
                    if (ch == '\\' && i + 1 < n) {
                        when (val next = raw[i + 1]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            else -> sb.append(next)
                        }
                        i += 2
                    } else if (ch == '"') {
                        i++
                        break
                    } else {
                        sb.append(ch)
                        i++
                    }
                }
                val ua = sb.toString().trim()
                if (ua.isNotEmpty()) result.add(ua)
            } else {
                i++
            }
        }
        return result
    }

    private fun hardwareProfileForUa(ua: String): DeviceHardwareProfile {
        val lower = ua.lowercase()
        return when {
            lower.contains("iphone") || lower.contains("ipod") -> iphoneProfile
            lower.contains("ipad") -> ipadProfile
            lower.contains("android") || lower.contains("mobile") -> androidProfile
            lower.contains("macintosh") || lower.contains("mac os x") -> macProfile
            lower.contains("windows") -> windowsProfile
            else -> linuxProfile
        }
    }

    fun generate(
        cycleNumber: Int,
        profileIndex: Int,
        excludeUserAgent: String? = null,
        preferredLanguage: String? = null,
        timezone: String = "America/New_York",
        timezoneOffsetMinutes: Int = 300,
        countryCode: String? = null
    ): BrowserFingerprint {
        val selectedUa = nextUniqueUserAgent(excludeUserAgent)
        val preset = hardwareProfileForUa(selectedUa)
        val seed = Random.nextInt(100000, 999999)
        val screen = preset.screens.random()
        val gpu = preset.gpus.random()
        val rawUuid = UUID.randomUUID().toString().uppercase().replace("-", "")
        val deviceId = "DEV-${rawUuid.substring(0, 4)}-${rawUuid.substring(4, 8)}-${rawUuid.substring(8, 12)}"
        val canvasHash = "CV-${rawUuid.substring(12, 20)}"
        val resolvedLang = preferredLanguage?.takeIf { it.isNotBlank() } ?: languages.random()

        return BrowserFingerprint(
            profileId = "P${cycleNumber}_${profileIndex}_${rawUuid.substring(0, 6)}",
            cycleNumber = cycleNumber,
            deviceId = deviceId,
            userAgent = selectedUa,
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
            language = resolvedLang,
            isMobile = preset.isMobile,
            timezone = timezone,
            timezoneOffsetMinutes = timezoneOffsetMinutes,
            countryCode = countryCode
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
