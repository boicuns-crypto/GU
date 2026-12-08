package com.example.feature.cockpit

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.http.SslError
import android.os.Build
import android.view.View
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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.ui.theme.CockpitIcons
import java.lang.ref.WeakReference
import kotlinx.coroutines.delay

/**
 * Controller holding a weak reference to the persistent embedded Yandex Maps [WebView]
 * so the left VW panel («Назад», «Карта») can interact with it without ever destroying
 * or reloading the map.
 */
class EmbeddedYandexMapsController {
    private var webViewRef: WeakReference<WebView>? = null

    internal fun attach(webView: WebView) {
        webViewRef = WeakReference(webView)
    }

    internal fun detach(webView: WebView) {
        if (webViewRef?.get() === webView) {
            webViewRef = null
        }
    }

    fun canGoBack(): Boolean = webViewRef?.get()?.canGoBack() == true

    fun goBack(): Boolean {
        val wv = webViewRef?.get() ?: return false
        return if (wv.canGoBack()) {
            wv.goBack()
            true
        } else {
            false
        }
    }

    fun reload(url: String? = null) {
        val wv = webViewRef?.get() ?: return
        if (!url.isNullOrBlank()) {
            wv.loadUrl(url)
        } else {
            wv.reload()
        }
    }

    fun zoomIn() {
        val wv = webViewRef?.get() ?: return
        wv.evaluateJavascript(
            """
            (function() {
              var btn = document.querySelector('[aria-label*="Приблизить"], [class*="zoom-control__zoom-in"], [data-action="zoom-in"]');
              if (btn) { btn.click(); return true; }
              return false;
            })();
            """.trimIndent()
        ) { result ->
            if (result != "true") {
                wv.zoomIn()
            }
        }
    }

    fun zoomOut() {
        val wv = webViewRef?.get() ?: return
        wv.evaluateJavascript(
            """
            (function() {
              var btn = document.querySelector('[aria-label*="Отдалить"], [class*="zoom-control__zoom-out"], [data-action="zoom-out"]');
              if (btn) { btn.click(); return true; }
              return false;
            })();
            """.trimIndent()
        ) { result ->
            if (result != "true") {
                wv.zoomOut()
            }
        }
    }

    fun recenterAndShowTraffic() {
        val wv = webViewRef?.get() ?: return
        wv.evaluateJavascript(
            """
            (function() {
              var locBtn = document.querySelector('[aria-label*="Моё местоположение"], [aria-label*="местоположение"], [class*="geolocation-control"]');
              if (locBtn) { locBtn.click(); return true; }
              return false;
            })();
            """.trimIndent()
        ) { clicked ->
            val currentUrl = wv.url.orEmpty()
            if (clicked != "true" || !currentUrl.contains("yandex")) {
                wv.loadUrl(YANDEX_MAPS_TRAFFIC_URL)
            }
        }
    }

    companion object {
        const val YANDEX_MAPS_TRAFFIC_URL = "https://yandex.ru/maps/?l=trf"
        const val YANDEX_MAPS_WIDGET_URL = "https://yandex.ru/map-widget/v1/?ll=37.617635%2C55.755814&z=11&l=map%2Ctrf"
        const val YANDEX_MAPS_ALT_URL = "https://yandex.com/maps/?l=trf"

        fun buildWidgetUrl(
            lon: Double = 37.617635,
            lat: Double = 55.755814,
            zoom: Int = 11
        ): String = "https://yandex.ru/map-widget/v1/?ll=$lon%2C$lat&z=$zoom&l=map%2Ctrf"

        fun isSmartCaptchaOrErrorPage(url: String?, title: String?): Boolean {
            val u = url.orEmpty().lowercase()
            val t = title.orEmpty().lowercase()
            return u.contains("showcaptcha") ||
                u.contains("captcha") ||
                t.contains("вы не робот") ||
                t.contains("robot") ||
                t.contains("captcha") ||
                t.contains("access denied") ||
                t.contains("ошибка 403")
        }

        fun isNetworkAvailable(context: Context): Boolean {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return true
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }

        /**
         * Strips Android WebView `; wv` marker from User-Agent so Yandex Maps serves full
         * interactive web maps rather than blocking inside a redirect/app-install interstitial.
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
         * Lightweight DOM/CSS cleanup hiding only Yandex's "Продолжить в приложении / Скачать"
         * smart-app banner so the embedded map uses 100% of the Cockpit viewport cleanly.
         */
        internal const val HIDE_SMART_BANNER_JS = """
            (function() {
              try {
                if (!document.getElementById('vw-jetta-clean-map-style')) {
                  var style = document.createElement('style');
                  style.id = 'vw-jetta-clean-map-style';
                  style.textContent = [
                    '[class*="smart-banner"]',
                    '[class*="smartbanner"]',
                    '[class*="app-promo"]',
                    '[class*="promo-banner"]',
                    '[class*="download-banner"]',
                    '[class*="mobile-app-banner"]',
                    '[data-testid*="smart-banner"]'
                  ].join(',') + '{ display: none !important; height: 0 !important; visibility: hidden !important; pointer-events: none !important; }';
                  (document.head || document.documentElement).appendChild(style);
                }
                function hideAppInstallBanners() {
                  var nodes = document.querySelectorAll('div, section, header, aside');
                  for (var i = 0; i < nodes.length; i++) {
                    var el = nodes[i];
                    if (!el || el.offsetHeight <= 0 || el.offsetHeight > 110) continue;
                    var txt = (el.innerText || '').trim();
                    if ((txt.indexOf('Продолжить в приложении') !== -1 || txt.indexOf('Открыть в приложении') !== -1) &&
                        (txt.indexOf('Скачать') !== -1 || txt.indexOf('Открыть') !== -1)) {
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

        internal fun isTrustedYandexOrigin(origin: String?): Boolean {
            if (origin.isNullOrBlank()) return false
            val lower = origin.lowercase()
            return lower.startsWith("https://yandex.ru") ||
                lower.startsWith("https://www.yandex.ru") ||
                lower.startsWith("https://maps.yandex.ru") ||
                lower.startsWith("https://m.yandex.ru") ||
                lower.startsWith("https://yandex.com") ||
                lower.startsWith("https://www.yandex.com") ||
                lower.startsWith("https://ya.ru")
        }
    }
}

/**
 * Persistent embedded Yandex Maps (`https://yandex.ru/maps/?l=trf`) pane for Standard Cockpit mode.
 *
 * Kept alive in the composition tree and toggled via visibility (`isVisible`) so switching between
 * the 4×3 App Grid and Yandex Maps is instant with zero WebView recreation.
 *
 * Uses `RENDERER_PRIORITY_IMPORTANT` on VirtualDisplay Presentation, verifies network availability,
 * auto-recovers from WebView renderer kills (with software-layer fallback if needed), detects
 * SmartCaptcha / blank SPA stalls cleanly with automatic fallback to `map-widget/v1`, and provides
 * a quick Full / Widget toggle in the error or toolbar controls.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun EmbeddedYandexMapsPane(
    isVisible: Boolean,
    controller: EmbeddedYandexMapsController,
    onCloseToGrid: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val colorScheme = MaterialTheme.colorScheme
    var isPageLoading by remember { mutableStateOf(true) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var loadErrorMessage by remember { mutableStateOf<String?>(null) }
    var activeUrl by remember { mutableStateOf(EmbeddedYandexMapsController.YANDEX_MAPS_TRAFFIC_URL) }
    var attemptedWidgetFallback by remember { mutableStateOf(false) }
    var attemptedComFallback by remember { mutableStateOf(false) }
    var renderRecreateEpoch by remember { mutableIntStateOf(0) }
    var useSoftwareLayerFallback by remember { mutableStateOf(false) }
    var webViewHolder by remember { mutableStateOf<WebView?>(null) }

    fun switchToWidgetFallback() {
        attemptedWidgetFallback = true
        val widgetUrl = EmbeddedYandexMapsController.buildWidgetUrl()
        activeUrl = widgetUrl
        loadErrorMessage = null
        isPageLoading = true
        loadProgress = 10
        webViewHolder?.loadUrl(widgetUrl)
    }

    LaunchedEffect(isVisible) {
        if (isVisible && !EmbeddedYandexMapsController.isNetworkAvailable(context)) {
            isPageLoading = false
            loadErrorMessage = "Нет подключения к интернету на смартфоне для загрузки Яндекс Карт."
        }
    }

    LaunchedEffect(isPageLoading, isVisible, activeUrl, renderRecreateEpoch) {
        if (isVisible && isPageLoading) {
            delay(12_000L)
            if (isPageLoading && loadErrorMessage == null) {
                if (!attemptedWidgetFallback && activeUrl == EmbeddedYandexMapsController.YANDEX_MAPS_TRAFFIC_URL) {
                    switchToWidgetFallback()
                } else if (!attemptedComFallback && activeUrl != EmbeddedYandexMapsController.YANDEX_MAPS_ALT_URL) {
                    attemptedComFallback = true
                    activeUrl = EmbeddedYandexMapsController.YANDEX_MAPS_ALT_URL
                    webViewHolder?.loadUrl(EmbeddedYandexMapsController.YANDEX_MAPS_ALT_URL)
                } else {
                    loadErrorMessage = "Превышено время ожидания загрузки Яндекс Карт. Проверьте интернет-соединение на смартфоне."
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
            .testTag("embedded_yandex_maps_pane"),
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
                        .testTag("yandex_maps_webview"),
                    factory = { ctx ->
                        WebView(ctx).apply {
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
                                userAgentString = EmbeddedYandexMapsController.normalizeUserAgent(userAgentString)
                            }

                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): Boolean {
                                    val urlStr = request?.url?.toString().orEmpty()
                                    val scheme = request?.url?.scheme?.lowercase().orEmpty()
                                    if (scheme != "http" && scheme != "https") {
                                        return true
                                    }
                                    if (!attemptedWidgetFallback &&
                                        EmbeddedYandexMapsController.isSmartCaptchaOrErrorPage(urlStr, null)
                                    ) {
                                        switchToWidgetFallback()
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
                                    if (!attemptedWidgetFallback &&
                                        EmbeddedYandexMapsController.isSmartCaptchaOrErrorPage(url, title)
                                    ) {
                                        switchToWidgetFallback()
                                        return
                                    }
                                    isPageLoading = false
                                    loadProgress = 100
                                    view?.evaluateJavascript(
                                        EmbeddedYandexMapsController.HIDE_SMART_BANNER_JS,
                                        null
                                    )
                                }

                                override fun onReceivedError(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                    error: WebResourceError?
                                ) {
                                    if (request?.isForMainFrame != true) return
                                    val desc = error?.description?.toString().orEmpty()
                                    if (!attemptedWidgetFallback && activeUrl == EmbeddedYandexMapsController.YANDEX_MAPS_TRAFFIC_URL) {
                                        view?.post { switchToWidgetFallback() }
                                        return
                                    }
                                    if (!attemptedComFallback && activeUrl != EmbeddedYandexMapsController.YANDEX_MAPS_ALT_URL) {
                                        attemptedComFallback = true
                                        activeUrl = EmbeddedYandexMapsController.YANDEX_MAPS_ALT_URL
                                        view?.post {
                                            view.loadUrl(EmbeddedYandexMapsController.YANDEX_MAPS_ALT_URL)
                                        }
                                        return
                                    }
                                    isPageLoading = false
                                    loadErrorMessage = if (!EmbeddedYandexMapsController.isNetworkAvailable(ctx)) {
                                        "Нет интернет-соединения на смартфоне для загрузки Яндекс Карт."
                                    } else if (desc.isNotBlank()) {
                                        "Не удалось загрузить Яндекс Карты: $desc"
                                    } else {
                                        "Не удалось загрузить Яндекс Карты. Проверьте доступ к интернету."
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
                                        if (!attemptedWidgetFallback && !activeUrl.contains("map-widget")) {
                                            view?.post { switchToWidgetFallback() }
                                            return
                                        }
                                        isPageLoading = false
                                        loadErrorMessage = "Сервер Яндекс Карт ответил с ошибкой HTTP $code"
                                    }
                                }

                                override fun onReceivedSslError(
                                    view: WebView?,
                                    handler: SslErrorHandler?,
                                    error: SslError?
                                ) {
                                    handler?.cancel()
                                    isPageLoading = false
                                    loadErrorMessage = "Ошибка защищённого соединения SSL при открытии Яндекс Карт"
                                }

                                override fun onRenderProcessGone(
                                    view: WebView?,
                                    detail: RenderProcessGoneDetail?
                                ): Boolean {
                                    view?.let {
                                        controller.detach(it)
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
                                        loadErrorMessage = "Рендер карты был остановлен системой. Нажмите «Обновить»."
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
                                    val allow = EmbeddedYandexMapsController.isTrustedYandexOrigin(origin)
                                    callback?.invoke(origin, allow, false)
                                }
                            }

                            visibility = if (isVisible) View.VISIBLE else View.INVISIBLE
                            if (EmbeddedYandexMapsController.isNetworkAvailable(ctx)) {
                                loadUrl(activeUrl)
                            } else {
                                isPageLoading = false
                                loadErrorMessage = "Нет интернет-соединения на смартфоне для загрузки Яндекс Карт."
                            }
                            controller.attach(this)
                            webViewHolder = this
                        }
                    },
                    update = { wv ->
                        val targetVis = if (isVisible) View.VISIBLE else View.INVISIBLE
                        if (wv.visibility != targetVis) {
                            wv.visibility = targetVis
                        }
                        if (isVisible) {
                            wv.onResume()
                        }
                    }
                )
            }

            // Progress indicator shown ONLY while loading
            if (isPageLoading) {
                LinearProgressIndicator(
                    progress = { (loadProgress / 100f).coerceIn(0.05f, 1f) },
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(3.dp)
                        .testTag("yandex_maps_loading_indicator"),
                    color = colorScheme.primary,
                    trackColor = colorScheme.surfaceVariant
                )
            }

            // Manual quick switch Full <-> Widget in corner for easy recovery on VirtualDisplay
            OutlinedButton(
                onClick = {
                    val isCurrentlyWidget = activeUrl.contains("map-widget")
                    val nextUrl = if (isCurrentlyWidget) {
                        attemptedWidgetFallback = false
                        EmbeddedYandexMapsController.YANDEX_MAPS_TRAFFIC_URL
                    } else {
                        attemptedWidgetFallback = true
                        EmbeddedYandexMapsController.buildWidgetUrl()
                    }
                    activeUrl = nextUrl
                    loadErrorMessage = null
                    isPageLoading = true
                    loadProgress = 10
                    webViewHolder?.loadUrl(nextUrl)
                },
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp)
                    .testTag("yandex_maps_mode_toggle_btn"),
                shape = RoundedCornerShape(8.dp)
            ) {
                Text(
                    text = if (activeUrl.contains("map-widget")) "Полная" else "Виджет",
                    style = MaterialTheme.typography.labelSmall
                )
            }

            // Clear diagnostic fallback overlay when WebView cannot reach Yandex
            val err = loadErrorMessage
            if (err != null) {
                Surface(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp)
                        .testTag("yandex_maps_error_overlay"),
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
                            contentDescription = "Яндекс Карты",
                            tint = colorScheme.primary,
                            modifier = Modifier.size(36.dp)
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "Яндекс Карты не загрузились",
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
                                    if (!EmbeddedYandexMapsController.isNetworkAvailable(context)) {
                                        loadErrorMessage = "Нет интернет-соединения на смартфоне для загрузки Яндекс Карт."
                                        isPageLoading = false
                                        return@Button
                                    }
                                    loadErrorMessage = null
                                    isPageLoading = true
                                    loadProgress = 0
                                    if (webViewHolder == null) {
                                        renderRecreateEpoch++
                                    } else {
                                        webViewHolder?.loadUrl(activeUrl)
                                    }
                                },
                                modifier = Modifier.testTag("yandex_maps_retry_btn")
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
                                onClick = {
                                    val nextUrl = when {
                                        !activeUrl.contains("map-widget") -> {
                                            attemptedWidgetFallback = true
                                            EmbeddedYandexMapsController.buildWidgetUrl()
                                        }
                                        activeUrl != EmbeddedYandexMapsController.YANDEX_MAPS_ALT_URL -> {
                                            attemptedComFallback = true
                                            EmbeddedYandexMapsController.YANDEX_MAPS_ALT_URL
                                        }
                                        else -> EmbeddedYandexMapsController.YANDEX_MAPS_TRAFFIC_URL
                                    }
                                    activeUrl = nextUrl
                                    loadErrorMessage = null
                                    isPageLoading = true
                                    loadProgress = 0
                                    webViewHolder?.loadUrl(nextUrl)
                                },
                                modifier = Modifier.testTag("yandex_maps_switch_mirror_btn")
                            ) {
                                Text(
                                    when {
                                        !activeUrl.contains("map-widget") -> "Виджет"
                                        activeUrl != EmbeddedYandexMapsController.YANDEX_MAPS_ALT_URL -> "yandex.com/maps"
                                        else -> "yandex.ru/maps"
                                    }
                                )
                            }
                            OutlinedButton(
                                onClick = onCloseToGrid,
                                modifier = Modifier.testTag("yandex_maps_close_btn")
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
