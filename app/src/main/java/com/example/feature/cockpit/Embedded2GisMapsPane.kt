package com.example.feature.cockpit

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.http.SslError
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.core.projection.CarLifeUiLayoutPreferences
import com.example.core.projection.CockpitMapProvider
import com.example.ui.theme.CockpitIcons
import java.lang.ref.WeakReference
import kotlinx.coroutines.delay

/**
 * Controller holding a weak reference to the persistent embedded 2GIS [WebView]
 * so the left VW panel («Назад», «Карта») and Split-Screen panes can interact with it
 * without destroying or reloading the map.
 */
class Embedded2GisMapsController {
    private var webViewRef: WeakReference<WebView>? = null

    internal fun attach(webView: WebView) {
        webViewRef = WeakReference(webView)
    }

    internal fun detach(webView: WebView) {
        if (webViewRef?.get() === webView) {
            webViewRef = null
        }
    }

    fun canGoBack(): Boolean =
        runCatching { webViewRef?.get()?.canGoBack() == true }.getOrDefault(false)

    fun goBack(): Boolean {
        val wv = webViewRef?.get() ?: return false
        return runCatching {
            if (wv.canGoBack()) {
                wv.goBack()
                true
            } else {
                false
            }
        }.getOrDefault(false)
    }

    fun reload(url: String? = null) {
        val wv = webViewRef?.get() ?: return
        runCatching {
            if (!url.isNullOrBlank()) {
                wv.loadUrl(url)
            } else {
                wv.reload()
            }
        }
    }

    fun zoomIn() {
        val wv = webViewRef?.get() ?: return
        runCatching {
            wv.evaluateJavascript(
                """
                (function() {
                  var btn = document.querySelector('[aria-label*="Приблизить"], [title*="Приблизить"], [class*="zoom"][aria-label*="+"]');
                  if (btn) { btn.click(); return true; }
                  return false;
                })();
                """.trimIndent()
            ) { result ->
                if (result != "true") {
                    runCatching { wv.zoomIn() }
                }
            }
        }
    }

    fun zoomOut() {
        val wv = webViewRef?.get() ?: return
        runCatching {
            wv.evaluateJavascript(
                """
                (function() {
                  var btn = document.querySelector('[aria-label*="Отдалить"], [title*="Отдалить"], [class*="zoom"][aria-label*="-"]');
                  if (btn) { btn.click(); return true; }
                  return false;
                })();
                """.trimIndent()
            ) { result ->
                if (result != "true") {
                    runCatching { wv.zoomOut() }
                }
            }
        }
    }

    fun recenterAndShowTraffic(provider: CockpitMapProvider = CockpitMapProvider.DGIS) {
        val wv = webViewRef?.get() ?: return
        runCatching {
            wv.evaluateJavascript(
                """
                (function() {
                  var locBtn = document.querySelector('[aria-label*="Моё местоположение"], [aria-label*="Геолокация"], [class*="geolocation"], [class*="UserLocation"]');
                  if (locBtn) { locBtn.click(); return true; }
                  return false;
                })();
                """.trimIndent()
            ) { clicked ->
                runCatching {
                    val currentUrl = wv.url.orEmpty()
                    val expectedHost = if (provider == CockpitMapProvider.YANDEX) "yandex" else "2gis"
                    if (clicked != "true" || !currentUrl.contains(expectedHost)) {
                        wv.loadUrl(provider.webMainUrl)
                    }
                }
            }
        }
    }

    companion object {
        const val DGIS_MAIN_URL = "https://2gis.ru/"
        const val DGIS_ALT_URL = "https://2gis.com/"
        const val DGIS_TRAFFIC_URL = "https://2gis.ru/?traffic"
        const val YANDEX_MAIN_URL = "https://yandex.ru/maps/"
        const val YANDEX_ALT_URL = "https://yandex.com/maps/"

        fun buildCityUrl(
            lon: Double = 37.617635,
            lat: Double = 55.755814,
            zoom: Int = 12
        ): String = "https://2gis.ru/geo/$lon%2C$lat?m=$lon%2C$lat%2F$zoom"

        fun isBlockedOrErrorPage(url: String?, title: String?): Boolean {
            val u = url.orEmpty().lowercase()
            val t = title.orEmpty().lowercase()
            return u.contains("captcha") ||
                t.contains("вы не робот") ||
                t.contains("robot") ||
                t.contains("captcha") ||
                t.contains("access denied") ||
                t.contains("ошибка 403")
        }

        fun isNetworkAvailable(context: Context): Boolean {
            return runCatching {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                    ?: return@runCatching true
                val network = cm.activeNetwork ?: return@runCatching false
                val caps = cm.getNetworkCapabilities(network) ?: return@runCatching false
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            }.getOrDefault(true)
        }

        /**
         * Strips Android WebView `; wv` marker from User-Agent so 2GIS serves the full
         * interactive web map cleanly instead of showing a mobile app interstitial.
         */
        fun normalizeUserAgent(rawUa: String?): String {
            val base = rawUa.orEmpty().trim()
            if (base.isEmpty()) {
                return "Mozilla/5.0 (Linux; Android 15; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
            }
            return base
                .replace("; wv)", ")")
                .replace("; wv;", ";")
                .replace("Version/4.0 ", "")
        }

        /**
         * Lightweight DOM/CSS cleanup hiding 2GIS "Открыть в приложении / Скачать 2ГИС"
         * overlays so the embedded map uses 100% of the Cockpit viewport cleanly.
         */
        internal const val HIDE_SMART_BANNER_JS = """
            (function() {
              try {
                if (!document.getElementById('vw-jetta-clean-2gis-style')) {
                  var style = document.createElement('style');
                  style.id = 'vw-jetta-clean-2gis-style';
                  style.textContent = [
                    '[class*="smartBanner"]',
                    '[class*="smart-banner"]',
                    '[class*="appBanner"]',
                    '[class*="app-promo"]',
                    '[class*="downloadBanner"]'
                  ].join(',') + '{ display: none !important; height: 0 !important; visibility: hidden !important; pointer-events: none !important; }';
                  (document.head || document.documentElement).appendChild(style);
                }
                function hideAppInstallBanners() {
                  var nodes = document.querySelectorAll('div, section, header, aside');
                  for (var i = 0; i < nodes.length; i++) {
                    var el = nodes[i];
                    if (!el || el.offsetHeight <= 0 || el.offsetHeight > 110) continue;
                    var txt = (el.innerText || '').trim();
                    if ((txt.indexOf('Открыть в 2ГИС') !== -1 || txt.indexOf('Открыть в Яндексе') !== -1 || txt.indexOf('Яндекс Картах') !== -1 || txt.indexOf('Открыть в приложении') !== -1 || txt.indexOf('Продолжить в приложении') !== -1) &&
                        (txt.indexOf('Скачать') !== -1 || txt.indexOf('Открыть') !== -1 || txt.indexOf('Перейти') !== -1)) {
                      el.style.setProperty('display', 'none', 'important');
                    }
                  }
                }
                hideAppInstallBanners();
                if (!window.__vwBannerObserver && typeof MutationObserver !== 'undefined') {
                  window.__vwBannerObserver = new MutationObserver(hideAppInstallBanners);
                  window.__vwBannerObserver.observe(document.documentElement, { childList: true, subtree: true });
                }
              } catch (e) {}
            })();
        """

        internal fun isTrusted2GisOrigin(origin: String?): Boolean {
            if (origin.isNullOrBlank()) return false
            val lower = origin.lowercase()
            return lower.startsWith("https://2gis.ru") ||
                lower.startsWith("https://www.2gis.ru") ||
                lower.startsWith("https://m.2gis.ru") ||
                lower.startsWith("https://2gis.com") ||
                lower.startsWith("https://www.2gis.com") ||
                lower.startsWith("https://m.2gis.com") ||
                lower.startsWith("https://2gis.kz") ||
                lower.startsWith("https://2gis.kg") ||
                lower.startsWith("https://2gis.ae") ||
                lower.startsWith("https://2gis.az")
        }

        internal fun isTrustedMapOrigin(origin: String?): Boolean {
            if (origin.isNullOrBlank()) return false
            if (isTrusted2GisOrigin(origin)) return true
            val lower = origin.lowercase()
            return lower.startsWith("https://yandex.ru") ||
                lower.startsWith("https://yandex.com") ||
                lower.startsWith("https://m.yandex.ru") ||
                lower.startsWith("https://maps.yandex.ru") ||
                lower.startsWith("https://yandex.by") ||
                lower.startsWith("https://yandex.kz")
        }
    }
}

/**
 * Persistent embedded Cockpit navigation map pane supporting both 2ГИС (`https://2gis.ru/`)
 * and Яндекс Карты (`https://yandex.ru/maps/`) in Standard Cockpit mode & Split-Screen.
 *
 * Kept alive in the composition tree when visible so switching between the App Grid, Split-Screen,
 * and maps is fast without recreating the WebView unnecessarily.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun Embedded2GisMapsPane(
    isVisible: Boolean,
    controller: Embedded2GisMapsController,
    onCloseToGrid: () -> Unit,
    providerOverride: CockpitMapProvider? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val colorScheme = MaterialTheme.colorScheme
    val layoutConfig by CarLifeUiLayoutPreferences.config.collectAsState()
    val mapProvider = providerOverride ?: layoutConfig.cockpitMapProvider
    var isPageLoading by remember { mutableStateOf(true) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var loadErrorMessage by remember { mutableStateOf<String?>(null) }
    var activeUrl by remember { mutableStateOf(mapProvider.webMainUrl) }
    var attemptedComFallback by remember { mutableStateOf(false) }
    var renderRecreateEpoch by remember { mutableIntStateOf(0) }
    var useSoftwareLayerFallback by remember { mutableStateOf(false) }
    var webViewHolder by remember { mutableStateOf<WebView?>(null) }

    fun switchToComFallback() {
        attemptedComFallback = true
        activeUrl = mapProvider.webAltUrl
        loadErrorMessage = null
        isPageLoading = true
        loadProgress = 10
        runCatching { webViewHolder?.loadUrl(mapProvider.webAltUrl) }
    }

    LaunchedEffect(mapProvider) {
        val targetMain = mapProvider.webMainUrl
        if (activeUrl != mapProvider.webMainUrl && activeUrl != mapProvider.webAltUrl) {
            attemptedComFallback = false
            activeUrl = targetMain
            loadErrorMessage = null
            isPageLoading = true
            loadProgress = 10
            runCatching { webViewHolder?.loadUrl(targetMain) }
        }
    }

    LaunchedEffect(isVisible, mapProvider) {
        if (isVisible && !Embedded2GisMapsController.isNetworkAvailable(context)) {
            isPageLoading = false
            loadErrorMessage = "Нет подключения к интернету на смартфоне для загрузки ${mapProvider.label}."
        }
    }

    LaunchedEffect(isPageLoading, isVisible, activeUrl, renderRecreateEpoch, mapProvider) {
        if (isVisible && isPageLoading) {
            delay(12_000L)
            if (isPageLoading && loadErrorMessage == null) {
                if (!attemptedComFallback && activeUrl != mapProvider.webAltUrl) {
                    switchToComFallback()
                } else {
                    loadErrorMessage = "Превышено время ожидания загрузки ${mapProvider.label}. Проверьте интернет-соединение на смартфоне."
                    isPageLoading = false
                }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            webViewHolder?.let { wv ->
                controller.detach(wv)
                runCatching {
                    wv.stopLoading()
                    wv.destroy()
                }
            }
            webViewHolder = null
        }
    }

    Card(
        modifier = modifier
            .fillMaxSize()
            .testTag("embedded_2gis_maps_pane"),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(1.dp, colorScheme.outline)
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            key(renderRecreateEpoch) {
                AndroidView(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("dgis_maps_webview"),
                    factory = { ctx ->
                        val host = FrameLayout(ctx).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                        }
                        val safeWebViewContext = if (ctx is android.app.Activity) {
                            ctx
                        } else {
                            ctx.applicationContext ?: ctx
                        }
                        val createdWebView = runCatching {
                            WebView(safeWebViewContext)
                        }.recoverCatching {
                            WebView(ctx)
                        }.onFailure { err ->
                            isPageLoading = false
                            loadErrorMessage = "WebView недоступен (${err.javaClass.simpleName}): ${err.message ?: "проверьте System WebView"}"
                        }.getOrNull()

                        if (createdWebView != null) {
                            runCatching {
                                createdWebView.apply {
                                    layoutParams = FrameLayout.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT
                                    )
                                    setLayerType(
                                        if (useSoftwareLayerFallback) View.LAYER_TYPE_SOFTWARE else View.LAYER_TYPE_NONE,
                                        null
                                    )
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                        runCatching {
                                            setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
                                        }
                                    }

                                    runCatching {
                                        val cm = CookieManager.getInstance()
                                        cm.setAcceptCookie(true)
                                        cm.setAcceptThirdPartyCookies(this, true)
                                    }

                                    settings.apply {
                                        javaScriptEnabled = true
                                        domStorageEnabled = true
                                        databaseEnabled = true
                                        setGeolocationEnabled(true)
                                        useWideViewPort = true
                                        loadWithOverviewMode = true
                                        builtInZoomControls = false
                                        displayZoomControls = false
                                        setSupportZoom(true)
                                        javaScriptCanOpenWindowsAutomatically = false
                                        allowFileAccess = false
                                        mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                        cacheMode = WebSettings.LOAD_DEFAULT
                                        mediaPlaybackRequiresUserGesture = false
                                        userAgentString = Embedded2GisMapsController.normalizeUserAgent(userAgentString)
                                    }

                                    webViewClient = object : WebViewClient() {
                                        override fun shouldOverrideUrlLoading(
                                            view: WebView?,
                                            request: WebResourceRequest?
                                        ): Boolean {
                                            val scheme = request?.url?.scheme?.lowercase().orEmpty()
                                            if (scheme != "http" && scheme != "https") {
                                                return true
                                            }
                                            return false
                                        }

                                        override fun onPageStarted(
                                            view: WebView?,
                                            url: String?,
                                            favicon: android.graphics.Bitmap?
                                        ) {
                                            isPageLoading = true
                                            loadErrorMessage = null
                                        }

                                        override fun onPageFinished(view: WebView?, url: String?) {
                                            val title = view?.title
                                            if (!attemptedComFallback &&
                                                Embedded2GisMapsController.isBlockedOrErrorPage(url, title)
                                            ) {
                                                switchToComFallback()
                                                return
                                            }
                                            isPageLoading = false
                                            loadProgress = 100
                                            runCatching {
                                                view?.evaluateJavascript(
                                                    Embedded2GisMapsController.HIDE_SMART_BANNER_JS,
                                                    null
                                                )
                                            }
                                        }

                                        override fun onReceivedError(
                                            view: WebView?,
                                            request: WebResourceRequest?,
                                            error: WebResourceError?
                                        ) {
                                            if (request?.isForMainFrame != true) return
                                            val desc = error?.description?.toString().orEmpty()
                                            if (!attemptedComFallback && activeUrl != mapProvider.webAltUrl) {
                                                view?.post { switchToComFallback() }
                                                return
                                            }
                                            isPageLoading = false
                                            loadErrorMessage = if (!Embedded2GisMapsController.isNetworkAvailable(ctx)) {
                                                "Нет интернет-соединения на смартфоне для загрузки ${mapProvider.label}."
                                            } else if (desc.isNotBlank()) {
                                                "Не удалось загрузить ${mapProvider.label}: $desc"
                                            } else {
                                                "Не удалось загрузить ${mapProvider.label}. Проверьте доступ к интернету."
                                            }
                                        }

                                        override fun onReceivedHttpError(
                                            view: WebView?,
                                            request: WebResourceRequest?,
                                            errorResponse: WebResourceResponse?
                                        ) {
                                            if (request?.isForMainFrame != true) return
                                            val code = errorResponse?.statusCode ?: 0
                                            if (code >= 400) {
                                                if (!attemptedComFallback && activeUrl != mapProvider.webAltUrl) {
                                                    view?.post { switchToComFallback() }
                                                    return
                                                }
                                                isPageLoading = false
                                                loadErrorMessage = "Сервер ${mapProvider.label} ответил с ошибкой HTTP $code"
                                            }
                                        }

                                        override fun onReceivedSslError(
                                            view: WebView?,
                                            handler: SslErrorHandler?,
                                            error: SslError?
                                        ) {
                                            handler?.cancel()
                                            isPageLoading = false
                                            loadErrorMessage = "Ошибка защищённого соединения SSL при открытии ${mapProvider.label}"
                                        }

                                        override fun onRenderProcessGone(
                                            view: WebView?,
                                            detail: RenderProcessGoneDetail?
                                        ): Boolean {
                                            view?.let {
                                                controller.detach(it)
                                                runCatching { (it.parent as? ViewGroup)?.removeView(it) }
                                                runCatching { it.destroy() }
                                            }
                                            if (webViewHolder === view) {
                                                webViewHolder = null
                                            }
                                            if (renderRecreateEpoch < 2) {
                                                useSoftwareLayerFallback = true
                                                isPageLoading = true
                                                loadErrorMessage = null
                                                renderRecreateEpoch++
                                            } else {
                                                isPageLoading = false
                                                loadErrorMessage = "Рендер ${mapProvider.label} был остановлен системой. Нажмите «Обновить»."
                                            }
                                            return true
                                        }
                                    }

                                    webChromeClient = object : WebChromeClient() {
                                        override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                            loadProgress = newProgress.coerceIn(0, 100)
                                            if (newProgress >= 95 && loadErrorMessage == null) {
                                                isPageLoading = false
                                            }
                                        }

                                        override fun onGeolocationPermissionsShowPrompt(
                                            origin: String?,
                                            callback: GeolocationPermissions.Callback?
                                        ) {
                                            val allow = Embedded2GisMapsController.isTrustedMapOrigin(origin)
                                            callback?.invoke(origin, allow, false)
                                        }
                                    }

                                    visibility = if (isVisible) View.VISIBLE else View.INVISIBLE
                                    if (Embedded2GisMapsController.isNetworkAvailable(ctx)) {
                                        loadUrl(activeUrl)
                                    } else {
                                        isPageLoading = false
                                        loadErrorMessage = "Нет интернет-соединения на смартфоне для загрузки ${mapProvider.label}."
                                    }
                                    controller.attach(this)
                                    webViewHolder = this
                                    host.addView(this)
                                }
                            }.onFailure { err ->
                                isPageLoading = false
                                loadErrorMessage = "Ошибка инициализации WebView (${mapProvider.label}): ${err.message ?: err.javaClass.simpleName}"
                            }
                        }
                        host
                    },
                    update = { host ->
                        val wv = webViewHolder ?: (host.getChildAt(0) as? WebView)
                        if (wv != null) {
                            val targetVis = if (isVisible) View.VISIBLE else View.INVISIBLE
                            if (wv.visibility != targetVis) {
                                wv.visibility = targetVis
                            }
                            if (isVisible) {
                                runCatching { wv.onResume() }
                            }
                        }
                    }
                )
            }

            if (isPageLoading) {
                LinearProgressIndicator(
                    progress = { (loadProgress / 100f).coerceIn(0.05f, 1f) },
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(3.dp)
                        .testTag("dgis_maps_loading_indicator"),
                    color = colorScheme.primary,
                    trackColor = colorScheme.surfaceVariant
                )
            }

            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (providerOverride == null) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = colorScheme.surface.copy(alpha = 0.92f),
                        border = BorderStroke(1.dp, colorScheme.outline),
                        modifier = Modifier.testTag("embedded_map_provider_pill")
                    ) {
                        Row(
                            modifier = Modifier.padding(2.dp),
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            CockpitMapProvider.entries.forEach { provider ->
                                val selected = mapProvider == provider
                                Surface(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable {
                                            CarLifeUiLayoutPreferences.setCockpitMapProvider(context, provider)
                                        }
                                        .testTag("embedded_map_switch_${provider.id}"),
                                    color = if (selected) colorScheme.primary else colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                    shape = RoundedCornerShape(6.dp)
                                ) {
                                    Text(
                                        text = provider.shortLabel,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                                        ),
                                        color = if (selected) colorScheme.onPrimary else colorScheme.onSurface,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                OutlinedButton(
                    onClick = {
                        val nextUrl = if (activeUrl == mapProvider.webMainUrl) {
                            mapProvider.webAltUrl
                        } else {
                            mapProvider.webMainUrl
                        }
                        activeUrl = nextUrl
                        loadErrorMessage = null
                        isPageLoading = true
                        loadProgress = 10
                        runCatching { webViewHolder?.loadUrl(nextUrl) }
                    },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.testTag("dgis_maps_mode_toggle_btn"),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    val altLabel = if (mapProvider == CockpitMapProvider.YANDEX) {
                        if (activeUrl == mapProvider.webMainUrl) "yandex.com" else "yandex.ru"
                    } else {
                        if (activeUrl == mapProvider.webMainUrl) "2gis.com" else "2gis.ru"
                    }
                    Text(
                        text = altLabel,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }

            val err = loadErrorMessage
            if (err != null) {
                Surface(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp)
                        .testTag("dgis_maps_error_overlay"),
                    color = colorScheme.surface.copy(alpha = 0.96f),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, colorScheme.outline)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = CockpitIcons.Map,
                            contentDescription = mapProvider.label,
                            tint = colorScheme.primary,
                            modifier = Modifier.size(36.dp)
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "${mapProvider.label} не загрузился",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = colorScheme.onSurface,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.widthIn(max = 460.dp)
                        )
                        Spacer(modifier = Modifier.height(14.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    if (!Embedded2GisMapsController.isNetworkAvailable(context)) {
                                        loadErrorMessage = "Нет интернет-соединения на смартфоне для загрузки ${mapProvider.label}."
                                        isPageLoading = false
                                        return@Button
                                    }
                                    loadErrorMessage = null
                                    isPageLoading = true
                                    loadProgress = 0
                                    if (webViewHolder == null) {
                                        renderRecreateEpoch++
                                    } else {
                                        runCatching { webViewHolder?.loadUrl(activeUrl) }
                                    }
                                },
                                modifier = Modifier.testTag("dgis_maps_retry_btn")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.size(6.dp))
                                Text("Обновить")
                            }
                            OutlinedButton(
                                onClick = { switchToComFallback() },
                                modifier = Modifier.testTag("dgis_maps_switch_mirror_btn")
                            ) {
                                Text(if (mapProvider == CockpitMapProvider.YANDEX) "yandex.com" else "2gis.com")
                            }
                            OutlinedButton(
                                onClick = onCloseToGrid,
                                modifier = Modifier.testTag("dgis_maps_close_btn")
                            ) {
                                Text("К приложениям")
                            }
                        }
                    }
                }
            }
        }
    }
}
