package com.example.feature.cockpit

import android.app.Activity
import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items as lazyItems
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.example.core.input.CarLifeAccessibilityService
import com.example.core.projection.CarLifeUiLayoutConfig
import com.example.core.projection.CarLifeUiLayoutPreferences
import com.example.core.projection.CarLifeViewportCalculator
import com.example.core.projection.LayoutRectPx
import com.example.core.projection.SplitScreenPair
import com.example.core.projection.SplitScreenPairPreferences
import com.example.core.shizuku.CarLifeShizukuManager
import com.example.core.usb.BridgeRuntimeState
import com.example.core.usb.BridgeTelemetryBus
import com.example.core.usb.UsbTransportState
import com.example.ui.theme.CockpitIcons
import com.example.ui.theme.CockpitTheme
import com.example.ui.theme.ThemeMode
import com.example.ui.theme.ThemePreferences
import com.example.ui.theme.formatDimensionsWithThousands
import com.example.ui.theme.formatNumberWithMutedZeros
import com.example.ui.theme.formatThousands
import com.example.ui.theme.tabular
import com.example.ui.theme.vwColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.annotation.VisibleForTesting
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray

/**
 * Installed launchable application entry resolved via [PackageManager.queryIntentActivities].
 */
data class InstalledAppInfo(
    val label: String,
    val packageName: String,
    val activityName: String,
    val iconBitmap: ImageBitmap?,
    val isAutomotivePriority: Boolean = false
)

/**
 * Selectable launch strategy for apps clicked inside «CarLife Кокпит».
 */
enum class AppLaunchMode(
    val id: String,
    val title: String,
    val subtitle: String
) {
    VIRTUAL_DISPLAY_IF_AVAILABLE(
        id = "virtual_display",
        title = "На VirtualDisplay (если доступно)",
        subtitle = "Сначала запуск через ActivityOptions(launchDisplayId); при SecurityException — мгновенный запасной запуск без ActivityOptions."
    ),
    SCREEN_MIRRORING(
        id = "screen_mirroring",
        title = "Зеркалирование экрана (MediaProjection)",
        subtitle = "Запуск приложений сразу на основном экране телефона без ActivityOptions для зеркалирования через MediaProjection."
    ),
    SHIZUKU_VIRTUAL_DISPLAY(
        id = "shizuku_virtual_display",
        title = "Через Shizuku на VirtualDisplay",
        subtitle = "Запуск через Shizuku UserService (am start --display <id>) на второй экран в обход ограничений Android 16."
    );

    companion object {
        fun fromId(id: String?): AppLaunchMode =
            entries.firstOrNull { it.id == id } ?: VIRTUAL_DISPLAY_IF_AVAILABLE
    }
}

data class AutoTabCustomization(
    val customPackages: Set<String> = emptySet(),
    val hiddenPackages: Set<String> = emptySet()
)

/**
 * Persistent SharedPreferences store for the selected Launcher app filter (`Авто` vs `Все`)
 * and user-curated applications inside the `Авто` tab, defaulting to [FILTER_AUTO] (`1`).
 */
object LauncherFilterPreferences {
    const val PREFS_NAME = "carlife_bridge_prefs"
    const val KEY_LAUNCHER_APP_FILTER = "launcher_app_filter"
    const val KEY_CUSTOM_AUTO_PACKAGES = "custom_auto_packages_json"
    const val KEY_HIDDEN_AUTO_PACKAGES = "hidden_auto_packages_json"
    const val FILTER_ALL = 0
    const val FILTER_AUTO = 1

    private val _autoAppsCustomization = MutableStateFlow(AutoTabCustomization())
    val autoAppsCustomization: StateFlow<AutoTabCustomization> = _autoAppsCustomization.asStateFlow()

    fun loadSelectedFilter(context: Context): Int {
        return runCatching {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            when (val raw = prefs.all[KEY_LAUNCHER_APP_FILTER]) {
                is Int -> if (raw == FILTER_ALL) FILTER_ALL else FILTER_AUTO
                is String -> if (raw.equals("ALL", ignoreCase = true) || raw == "0") FILTER_ALL else FILTER_AUTO
                else -> FILTER_AUTO
            }
        }.getOrDefault(FILTER_AUTO)
    }

    fun saveSelectedFilter(context: Context, filter: Int) {
        val normalized = if (filter == FILTER_ALL) FILTER_ALL else FILTER_AUTO
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_LAUNCHER_APP_FILTER, normalized)
                .apply()
        }
    }

    fun initAutoApps(context: Context): AutoTabCustomization {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val loaded = AutoTabCustomization(
            customPackages = decodePackageSet(prefs.getString(KEY_CUSTOM_AUTO_PACKAGES, null)),
            hiddenPackages = decodePackageSet(prefs.getString(KEY_HIDDEN_AUTO_PACKAGES, null))
        )
        _autoAppsCustomization.value = loaded
        return loaded
    }

    fun isIncludedInAutoTab(
        app: InstalledAppInfo,
        customization: AutoTabCustomization = _autoAppsCustomization.value
    ): Boolean {
        val pkg = app.packageName
        if (customization.hiddenPackages.contains(pkg)) return false
        return app.isAutomotivePriority || customization.customPackages.contains(pkg)
    }

    fun addAutoPackage(context: Context?, packageName: String): AutoTabCustomization {
        val cleanPkg = packageName.trim()
        if (cleanPkg.isEmpty()) return _autoAppsCustomization.value
        val cur = _autoAppsCustomization.value
        val updated = AutoTabCustomization(
            customPackages = cur.customPackages + cleanPkg,
            hiddenPackages = cur.hiddenPackages - cleanPkg
        )
        persistAutoCustomization(context, updated)
        _autoAppsCustomization.value = updated
        return updated
    }

    fun removeAutoPackage(context: Context?, packageName: String): AutoTabCustomization {
        val cleanPkg = packageName.trim()
        if (cleanPkg.isEmpty()) return _autoAppsCustomization.value
        val cur = _autoAppsCustomization.value
        val updated = AutoTabCustomization(
            customPackages = cur.customPackages - cleanPkg,
            hiddenPackages = cur.hiddenPackages + cleanPkg
        )
        persistAutoCustomization(context, updated)
        _autoAppsCustomization.value = updated
        return updated
    }

    fun toggleAutoPackage(context: Context?, app: InstalledAppInfo): AutoTabCustomization {
        return if (isIncludedInAutoTab(app, _autoAppsCustomization.value)) {
            removeAutoPackage(context, app.packageName)
        } else {
            addAutoPackage(context, app.packageName)
        }
    }

    fun resetAutoPackages(context: Context?): AutoTabCustomization {
        val cleared = AutoTabCustomization()
        persistAutoCustomization(context, cleared)
        _autoAppsCustomization.value = cleared
        return cleared
    }

    private fun persistAutoCustomization(context: Context?, customization: AutoTabCustomization) {
        if (context == null) return
        runCatching {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit()
                .putString(KEY_CUSTOM_AUTO_PACKAGES, encodePackageSet(customization.customPackages))
                .putString(KEY_HIDDEN_AUTO_PACKAGES, encodePackageSet(customization.hiddenPackages))
                .commit()
        }
    }

    private fun encodePackageSet(packages: Set<String>): String {
        val array = JSONArray()
        packages.sorted().forEach { array.put(it) }
        return array.toString()
    }

    private fun decodePackageSet(raw: String?): Set<String> {
        if (raw.isNullOrBlank()) return emptySet()
        return runCatching {
            val array = JSONArray(raw)
            buildSet {
                for (i in 0 until array.length()) {
                    val pkg = array.optString(i).trim()
                    if (pkg.isNotEmpty()) add(pkg)
                }
            }
        }.getOrDefault(emptySet())
    }
}

/**
 * Right-pane content mode in Standard Cockpit (`Presentation`, `x = 250..1280`).
 */
enum class CockpitRightPane {
    APP_GRID,
    EMBEDDED_MAP,
    SPLIT_SCREEN
}

/**
 * Reactive controller tracking Cockpit right-pane state (App Grid, embedded 2GIS map, or
 * Split-Screen pair) plus cleanly separated non-exiting «Назад» / «Домой» actions.
 */
object CockpitUiStateController {
    private val _activeRightPane = MutableStateFlow(CockpitRightPane.APP_GRID)
    val activeRightPane: StateFlow<CockpitRightPane> = _activeRightPane.asStateFlow()

    private val _activeSplitPair = MutableStateFlow<SplitScreenPair?>(null)
    val activeSplitPair: StateFlow<SplitScreenPair?> = _activeSplitPair.asStateFlow()

    private val _paneBackStack = MutableStateFlow<List<CockpitRightPane>>(emptyList())

    @Volatile
    private var embeddedMapBackHandler: (() -> Boolean)? = null

    @Volatile
    private var modalDismissBackHandler: (() -> Boolean)? = null

    fun registerMapBackHandler(handler: (() -> Boolean)?) {
        embeddedMapBackHandler = handler
    }

    fun registerModalBackHandler(handler: (() -> Boolean)?) {
        modalDismissBackHandler = handler
    }

    fun canNavigateBackInCockpit(): Boolean {
        return _hasOpenModal.value ||
            _activeRightPane.value != CockpitRightPane.APP_GRID ||
            _paneBackStack.value.isNotEmpty()
    }

    private val _hasOpenModal = MutableStateFlow(false)

    fun setHasOpenModal(open: Boolean) {
        _hasOpenModal.value = open
    }

    fun showGrid() {
        _paneBackStack.value = emptyList()
        _activeSplitPair.value = null
        _activeRightPane.value = CockpitRightPane.APP_GRID
        SplitScreenPairPreferences.setActivePair(null, null)
    }

    fun showMap() {
        if (_activeRightPane.value != CockpitRightPane.EMBEDDED_MAP) {
            _paneBackStack.value = (_paneBackStack.value + _activeRightPane.value).distinct()
            _activeRightPane.value = CockpitRightPane.EMBEDDED_MAP
        }
    }

    fun openSplitScreen(pair: SplitScreenPair, context: Context? = null) {
        if (_activeRightPane.value != CockpitRightPane.SPLIT_SCREEN) {
            _paneBackStack.value = (_paneBackStack.value + _activeRightPane.value).distinct()
        }
        _activeSplitPair.value = pair
        SplitScreenPairPreferences.setActivePair(context, pair.id)
        _activeRightPane.value = CockpitRightPane.SPLIT_SCREEN
    }

    fun updateActiveSplitPair(pair: SplitScreenPair) {
        if (_activeSplitPair.value?.id == pair.id || _activeRightPane.value == CockpitRightPane.SPLIT_SCREEN) {
            _activeSplitPair.value = pair
        }
    }

    /**
     * «Домой»: immediately returns to the primary Cockpit grid (`APP_GRID`) and dismisses any modal
     * dialog WITHOUT closing the app or interrupting active streaming/media sessions.
     */
    fun navigateHomeInCockpit() {
        runCatching { modalDismissBackHandler?.invoke() }
        _hasOpenModal.value = false
        showGrid()
    }

    /**
     * «Назад»: steps back inside Cockpit UI (dismisses dialog -> steps WebView history -> leaves
     * Split-Screen/2GIS back to previous pane or `APP_GRID`) and NEVER minimizes/exits `MainActivity`.
     */
    fun navigateBackInCockpit(): Boolean {
        val dismissedModal = runCatching { modalDismissBackHandler?.invoke() == true }.getOrDefault(false)
        if (dismissedModal) {
            _hasOpenModal.value = false
            return true
        }
        return when (_activeRightPane.value) {
            CockpitRightPane.EMBEDDED_MAP -> {
                val navigatedInsideMap = runCatching { embeddedMapBackHandler?.invoke() == true }.getOrDefault(false)
                if (!navigatedInsideMap) {
                    val prev = _paneBackStack.value.lastOrNull() ?: CockpitRightPane.APP_GRID
                    _paneBackStack.value = _paneBackStack.value.dropLast(1)
                    _activeRightPane.value = prev
                }
                true
            }
            CockpitRightPane.SPLIT_SCREEN -> {
                val prev = _paneBackStack.value.lastOrNull() ?: CockpitRightPane.APP_GRID
                _paneBackStack.value = _paneBackStack.value.dropLast(1)
                _activeSplitPair.value = null
                SplitScreenPairPreferences.setActivePair(null, null)
                _activeRightPane.value = prev
                true
            }
            CockpitRightPane.APP_GRID -> false
        }
    }

    fun handleCockpitBack(): Boolean = navigateBackInCockpit()

    fun toggleMap() {
        if (_activeRightPane.value == CockpitRightPane.EMBEDDED_MAP) {
            showGrid()
        } else {
            showMap()
        }
    }
}

/**
 * Repository that queries all installed `CATEGORY_LAUNCHER` applications on the smartphone
 * and launches any selected application onto the target CarLife `VirtualDisplay` (`displayId`)
 * or directly onto the default display without `ActivityOptions` on fallback / Screen Mirroring.
 */
object CarLifeLauncherRepository {
    private const val TAG = "CarLifeLauncherRepo"

    val PREFERRED_NAV_PACKAGES = listOf(
        "ru.yandex.yandexmaps",
        "ru.yandex.yandexnavi"
    )

    private val priorityPackages = listOf(
        "ru.dublgis.dgismobile",
        "ru.yandex.yandexmaps",
        "ru.yandex.yandexnavi",
        "com.google.android.apps.maps",
        "ru.yandex.music",
        "com.spotify.music",
        "com.maxmpz.audioplayer",
        "com.google.android.apps.youtube.music",
        "com.google.android.youtube",
        "com.android.chrome",
        "com.sec.android.app.sbrowser",
        "org.videolan.vlc"
    )

    private val _installedApps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    val installedApps: StateFlow<List<InstalledAppInfo>> = _installedApps.asStateFlow()

    private val _lastLaunchStatus = MutableStateFlow(
        "Лаунчер ГУ активен — готов к выводу на VirtualDisplay автомобиля"
    )
    val lastLaunchStatus: StateFlow<String> = _lastLaunchStatus.asStateFlow()

    private val _appLaunchMode = MutableStateFlow(AppLaunchMode.VIRTUAL_DISPLAY_IF_AVAILABLE)
    val appLaunchMode: StateFlow<AppLaunchMode> = _appLaunchMode.asStateFlow()

    @Volatile
    var onFallbackToPhoneScreen: (() -> Unit)? = null

    @Volatile
    var onMirroringPhoneBroadcastRequested: (() -> Unit)? = null

    @Volatile
    var onShizukuAppLaunchedOnVirtualDisplay: ((Int) -> Unit)? = null

    @Volatile
    var lastLaunchedShizukuPackage: String? = null
        private set

    @Volatile
    var virtualDisplayDimensionsProvider: (() -> Pair<Int, Int>)? = null

    internal interface SamsungSplitEnvironment {
        fun isActivityInMultiWindow(context: Context): Boolean
        fun hasAccessibilityService(): Boolean
        fun isSplitScreenActive(): Boolean
        suspend fun awaitForegroundPackage(packageName: String, timeoutMs: Long): Boolean
        fun performToggleSplitScreen(): Boolean
        suspend fun performToggleSplitScreenAsync(
            primaryPackage: String = "",
            primaryLabel: String = "",
            primaryAliases: List<String> = emptyList()
        ): Boolean = performToggleSplitScreen()
        suspend fun trySelectSecondAppInSplitChooser(
            secondPackage: String,
            secondAliases: List<String>
        ): Boolean = false
        val primaryForegroundTimeoutMs: Long get() = 1_500L
        val primarySettleDelayMs: Long get() = 110L
        val splitEnterWaitPollCount: Int get() = 14
        val splitEnterPollStepMs: Long get() = 50L
        val splitSettleAfterEnterMs: Long get() = 130L
        val alreadySplitDelayMs: Long get() = 120L
        val singleToggleDelayMs: Long get() = 240L
        val noA11ySecondLaunchDelayMs: Long get() = 240L
        val duplicateTapCooldownMs: Long get() = 0L
        val splitInFlightDebounceMs: Long get() = 2_500L
        val splitVerifyHoldDelayMs: Long get() = if (splitSettleAfterEnterMs == 0L) 0L else 180L
    }

    private val defaultSamsungSplitEnvironment = object : SamsungSplitEnvironment {
        override fun isActivityInMultiWindow(context: Context): Boolean =
            (context as? Activity)?.isInMultiWindowMode == true

        override fun hasAccessibilityService(): Boolean =
            CarLifeAccessibilityService.instance != null

        override fun isSplitScreenActive(): Boolean =
            CarLifeAccessibilityService.instance?.isSplitScreenActive() == true

        override suspend fun awaitForegroundPackage(packageName: String, timeoutMs: Long): Boolean =
            CarLifeAccessibilityService.instance?.awaitForegroundPackage(packageName, timeoutMs) == true

        override fun performToggleSplitScreen(): Boolean =
            CarLifeAccessibilityService.instance?.performToggleSplitScreenAction() == true

        override suspend fun performToggleSplitScreenAsync(
            primaryPackage: String,
            primaryLabel: String,
            primaryAliases: List<String>
        ): Boolean =
            CarLifeAccessibilityService.instance?.performToggleSplitScreenSuspend(
                targetPackage = primaryPackage,
                targetLabel = primaryLabel,
                targetAliases = primaryAliases
            ) == true

        override suspend fun trySelectSecondAppInSplitChooser(
            secondPackage: String,
            secondAliases: List<String>
        ): Boolean =
            CarLifeAccessibilityService.instance?.trySelectSecondAppInSplitChooser(
                targetPackage = secondPackage,
                targetLabels = secondAliases
            ) == true

        override val duplicateTapCooldownMs: Long = 850L
    }

    @VisibleForTesting
    @Volatile
    internal var samsungSplitEnv: SamsungSplitEnvironment = defaultSamsungSplitEnvironment

    private val splitScope by lazy {
        CoroutineScope(
            SupervisorJob() +
                Dispatchers.Main.immediate +
                CoroutineExceptionHandler { _, err ->
                    Log.w(TAG, "Samsung split-screen coroutine error: ${err.message}")
                }
        )
    }

    @Volatile
    private var pendingSplitLaunchJob: Job? = null

    @Volatile
    private var pendingSplitLaunchSignature: String = ""

    @Volatile
    private var pendingSplitLaunchStartedElapsedMs: Long = 0L

    @Volatile
    private var lastLaunchSignature: String = ""

    @Volatile
    private var lastLaunchCompletedElapsedMs: Long = 0L

    private fun shouldSuppressDuplicateLaunch(
        signature: String,
        env: SamsungSplitEnvironment = samsungSplitEnv
    ): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        val inFlightWindowMs = env.splitInFlightDebounceMs.coerceAtLeast(0L)
        if (pendingSplitLaunchJob?.isActive == true &&
            pendingSplitLaunchSignature == signature &&
            inFlightWindowMs > 0L &&
            (now - pendingSplitLaunchStartedElapsedMs) in 0L until inFlightWindowMs
        ) {
            return true
        }
        val cooldownMs = env.duplicateTapCooldownMs.coerceAtLeast(0L)
        if (cooldownMs > 0L &&
            lastLaunchSignature == signature &&
            (now - lastLaunchCompletedElapsedMs) in 0L until cooldownMs
        ) {
            return true
        }
        return false
    }

    private fun recordCompletedLaunch(signature: String) {
        lastLaunchSignature = signature
        lastLaunchCompletedElapsedMs = android.os.SystemClock.elapsedRealtime()
    }

    @VisibleForTesting
    internal fun resetLaunchDebounceForTesting() {
        pendingSplitLaunchJob?.cancel()
        pendingSplitLaunchJob = null
        pendingSplitLaunchSignature = ""
        pendingSplitLaunchStartedElapsedMs = 0L
        lastLaunchSignature = ""
        lastLaunchCompletedElapsedMs = 0L
    }

    private fun computeShizukuContentBounds(): com.example.core.projection.LayoutRectPx {
        val (dispW, dispH) = virtualDisplayDimensionsProvider?.invoke()
            ?: (com.example.core.projection.CarLifeViewportCalculator.BASE_WIDTH_PX to
                com.example.core.projection.CarLifeViewportCalculator.BASE_HEIGHT_PX)
        val layoutCfg = com.example.core.projection.CarLifeUiLayoutPreferences.config.value
        val geometry = com.example.core.projection.CarLifeViewportCalculator.computeWorkspaceGeometry(
            totalWidthPx = dispW,
            totalHeightPx = dispH,
            pinAppsWindowInCarLife = layoutCfg.pinAppsWindowInCarLife,
            isCarLifeContentActive = true,
            force16by9Format = layoutCfg.force16by9Format
        )
        return if (layoutCfg.force16by9Format) {
            geometry.aspectFittedContentRect
        } else {
            geometry.carLifeContainerRect
        }
    }

    fun setAppLaunchMode(mode: AppLaunchMode) {
        _appLaunchMode.value = mode
        _lastLaunchStatus.value = "Режим запуска: ${mode.title}"
    }

    /**
     * Resolves the Cockpit Yandex navigator (`ru.yandex.yandexmaps` or `ru.yandex.yandexnavi`)
     * and launches / brings it to front on [targetDisplayId] via Shizuku.
     */
    fun launchPreferredNavigatorOnShizuku(
        context: Context,
        targetDisplayId: Int
    ): Boolean {
        if (targetDisplayId == Display.DEFAULT_DISPLAY) return false
        val pm = (context.applicationContext ?: context).packageManager
        val cached = _installedApps.value

        for (pkg in PREFERRED_NAV_PACKAGES) {
            val fromCache = cached.firstOrNull { it.packageName == pkg }
            val resolvedActivity = fromCache?.activityName
                ?: runCatching { pm.getLaunchIntentForPackage(pkg)?.component?.className }.getOrNull()
            val isInstalled = fromCache != null ||
                resolvedActivity != null ||
                runCatching { pm.getPackageInfo(pkg, 0); true }.getOrDefault(false)

            if (isInstalled) {
                val bounds = computeShizukuContentBounds()
                val launched = CarLifeShizukuManager.launchAppOnDisplay(
                    packageName = pkg,
                    activityName = resolvedActivity.orEmpty(),
                    displayId = targetDisplayId,
                    boundsLeft = bounds.left,
                    boundsTop = bounds.top,
                    boundsRight = bounds.right,
                    boundsBottom = bounds.bottom
                )
                if (launched) {
                    lastLaunchedShizukuPackage = pkg
                    val label = fromCache?.label ?: "Яндекс Карты"
                    SplitScreenPairPreferences.recordRecentApp(pkg, label)
                    _lastLaunchStatus.value = "Shizuku Карта: $label ($pkg) -> VD #$targetDisplayId"
                    onShizukuAppLaunchedOnVirtualDisplay?.invoke(targetDisplayId)
                    return true
                }
            }
        }
        return false
    }

    /**
     * Launches a saved [SplitScreenPair] onto [targetDisplayId] using exact non-overlapping
     * split bounds (`computeSplitScreenBounds`) or full content bounds for a single-app replacement.
     */
    fun launchSplitScreenPairOnShizuku(
        context: Context,
        pair: SplitScreenPair,
        targetDisplayId: Int
    ): Boolean {
        if (targetDisplayId == Display.DEFAULT_DISPLAY) return false
        val shizukuSig = "shizuku:${pair.primaryPackage.trim()}|${pair.secondaryPackage.trim()}|$targetDisplayId"
        if (shouldSuppressDuplicateLaunch(shizukuSig)) {
            Log.d(TAG, "Suppressed duplicate Shizuku pair launch: $shizukuSig")
            return false
        }
        val pm = (context.applicationContext ?: context).packageManager
        val cached = _installedApps.value
        val container = computeShizukuContentBounds()
        val isSingleApp = pair.secondaryPackage.isBlank() ||
            pair.secondaryPackage.equals(pair.primaryPackage, ignoreCase = true)

        fun launchSlot(pkg: String, bounds: LayoutRectPx): Boolean {
            if (pkg.isBlank() || pkg == SplitScreenPairPreferences.SLOT_APP_MEDIA) {
                return false
            }
            val fromCache = cached.firstOrNull { it.packageName == pkg }
            val resolvedActivity = fromCache?.activityName
                ?: runCatching { pm.getLaunchIntentForPackage(pkg)?.component?.className }.getOrNull()
            val isInstalled = fromCache != null ||
                resolvedActivity != null ||
                runCatching { pm.getPackageInfo(pkg, 0); true }.getOrDefault(false)
            if (!isInstalled) return false

            val ok = CarLifeShizukuManager.launchAppOnDisplay(
                packageName = pkg,
                activityName = resolvedActivity.orEmpty(),
                displayId = targetDisplayId,
                boundsLeft = bounds.left,
                boundsTop = bounds.top,
                boundsRight = bounds.right,
                boundsBottom = bounds.bottom
            )
            if (ok) {
                lastLaunchedShizukuPackage = pkg
            }
            return ok
        }

        val anyLaunched = if (isSingleApp) {
            val targetPkg = pair.primaryPackage.ifBlank { pair.secondaryPackage }
            launchSlot(targetPkg, container)
        } else {
            val splitGeo = CarLifeViewportCalculator.computeSplitScreenBounds(
                containerRect = container,
                primaryFraction = pair.primaryFraction,
                gapPx = 8
            )
            val firstOk = launchSlot(pair.primaryPackage, splitGeo.primaryPaneRect)
            val secondOk = launchSlot(pair.secondaryPackage, splitGeo.secondaryPaneRect)
            firstOk || secondOk
        }
        if (anyLaunched) {
            recordCompletedLaunch(shizukuSig)
            _lastLaunchStatus.value = "Split-Screen: ${pair.name} -> VD #$targetDisplayId"
            onShizukuAppLaunchedOnVirtualDisplay?.invoke(targetDisplayId)
        }
        return anyLaunched
    }

    /**
     * Best-effort launch of Yandex Maps / Navigator on the default phone display
     * (used when pressing the steering-wheel NAVI button in `MIRRORING` mode).
     */
    fun launchPreferredNavigatorOnDefaultDisplay(
        context: Context
    ): Boolean {
        val appCtx = context.applicationContext ?: context
        val pm = appCtx.packageManager
        for (pkg in PREFERRED_NAV_PACKAGES) {
            val launchIntent = runCatching { pm.getLaunchIntentForPackage(pkg) }.getOrNull()
            if (launchIntent != null) {
                launchIntent.addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                )
                val started = runCatching {
                    startOnDefaultDisplayWithoutOptions(
                        context = appCtx,
                        launchIntent = launchIntent,
                        preferAccessibility = true
                    )
                    true
                }.getOrDefault(false)
                if (started) {
                    com.example.core.projection.FloatingCockpitOverlayState.markExternalLaunchFromCockpit()
                    onMirroringPhoneBroadcastRequested?.invoke()
                    SplitScreenPairPreferences.recordRecentApp(pkg, "Яндекс Карты")
                    _lastLaunchStatus.value = "Навигация ($pkg) открыта на экране телефона"
                    return true
                }
            }
        }
        return false
    }

    fun markLauncherActiveOnDisplay(
        displayId: Int,
        width: Int,
        height: Int,
        bitrateBps: Int
    ) {
        val displayLabel = if (displayId == Display.DEFAULT_DISPLAY) {
            "Surface (VD #0)"
        } else {
            "VD #$displayId"
        }
        _lastLaunchStatus.value =
            "Лаунчер ГУ отрисован на $displayLabel (${width}×${height}, ${bitrateBps / 1000} кбит/с)"
    }

    suspend fun loadInstalledApps(context: Context) {
        withContext(Dispatchers.IO) {
            runCatching {
                val pm = context.packageManager
                val selfPkg = context.packageName
                val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                }

                val resolveInfos: List<ResolveInfo> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.queryIntentActivities(
                        mainIntent,
                        PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong())
                    )
                } else {
                    @Suppress("DEPRECATION")
                    pm.queryIntentActivities(mainIntent, 0)
                }

                val mapped = resolveInfos
                    .mapNotNull { info ->
                        val activityInfo = info.activityInfo ?: return@mapNotNull null
                        val pkg = activityInfo.packageName ?: return@mapNotNull null
                        if (pkg == selfPkg) return@mapNotNull null
                        val name = activityInfo.name ?: return@mapNotNull null
                        val label = info.loadLabel(pm)?.toString()?.trim().takeUnless { it.isNullOrEmpty() } ?: pkg
                        val iconDrawable = runCatching { info.loadIcon(pm) }.getOrNull()
                        val iconBmp = iconDrawable?.let { drawableToImageBitmap(it, 112) }
                        val isPriority = priorityPackages.any { pkg.contains(it, ignoreCase = true) }
                        InstalledAppInfo(
                            label = label,
                            packageName = pkg,
                            activityName = name,
                            iconBitmap = iconBmp,
                            isAutomotivePriority = isPriority
                        )
                    }
                    .distinctBy { "${it.packageName}/${it.activityName}" }
                    .sortedWith(
                        compareByDescending<InstalledAppInfo> { it.isAutomotivePriority }
                            .thenBy { it.label.lowercase(Locale.getDefault()) }
                    )

                _installedApps.value = mapped
            }.onFailure { e ->
                Log.w(TAG, "Failed to query installed LAUNCHER apps: ${e.message}")
            }
        }
    }

    private fun showLaunchToast(context: Context, message: String) {
        runCatching {
            val appCtx = context.applicationContext ?: context
            if (Looper.myLooper() == Looper.getMainLooper()) {
                Toast.makeText(appCtx, message, Toast.LENGTH_SHORT).show()
            } else {
                Handler(Looper.getMainLooper()).post {
                    runCatching {
                        Toast.makeText(appCtx, message, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun buildLaunchIntent(context: Context, app: InstalledAppInfo): Intent? {
        val pm = (context.applicationContext ?: context).packageManager
        val intent = pm.getLaunchIntentForPackage(app.packageName)
            ?: if (app.activityName.isNotBlank()) {
                Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                    component = ComponentName(app.packageName, app.activityName)
                }
            } else {
                null
            }
        return intent?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }
    }

    private fun resolveDefaultDisplayContext(context: Context): Context {
        val isNonDefaultDisplayContext = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { context.display?.displayId }.getOrNull().let {
                it != null && it != Display.DEFAULT_DISPLAY
            }
        } else {
            false
        }
        return if (isNonDefaultDisplayContext) {
            context.applicationContext ?: context
        } else {
            context
        }
    }

    private fun buildSamsungSplitIntent(
        context: Context,
        packageName: String,
        activityName: String = "",
        adjacent: Boolean
    ): Intent? {
        val pm = (context.applicationContext ?: context).packageManager
        val intent = pm.getLaunchIntentForPackage(packageName)
            ?: if (activityName.isNotBlank()) {
                Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                    component = ComponentName(packageName, activityName)
                }
            } else {
                null
            }
        return intent?.apply {
            if (adjacent) {
                // Omit FLAG_ACTIVITY_RESET_TASK_IF_NEEDED and FLAG_ACTIVITY_MULTIPLE_TASK on adjacent
                // split launches so Samsung One UI / Android Multi-Window places the task into Split Slot 2
                // without promoting an existing singleTask root to fullscreen.
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT
            } else {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            }
        }
    }

    private fun startOnDefaultDisplayWithoutOptions(
        context: Context,
        launchIntent: Intent,
        preferAccessibility: Boolean = false
    ) {
        val a11yService = CarLifeAccessibilityService.instance
        val shouldPreferA11y = a11yService != null && (
            preferAccessibility ||
                context !is Activity ||
                !com.example.core.projection.FloatingCockpitOverlayState.isMainActivityVisible.value ||
                (launchIntent.flags and Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT) != 0
            )
        if (shouldPreferA11y) {
            if (runCatching { a11yService.startActivity(launchIntent) }.isSuccess) {
                return
            }
        }
        val primaryFallbackCtx = resolveDefaultDisplayContext(context)
        try {
            primaryFallbackCtx.startActivity(launchIntent)
        } catch (err: Throwable) {
            val appCtx = context.applicationContext
            if (appCtx != null && appCtx !== primaryFallbackCtx) {
                try {
                    appCtx.startActivity(launchIntent)
                    return
                } catch (appErr: Throwable) {
                    if (a11yService != null && runCatching { a11yService.startActivity(launchIntent) }.isSuccess) {
                        return
                    }
                    throw appErr
                }
            }
            if (a11yService != null && err !is SecurityException &&
                runCatching { a11yService.startActivity(launchIntent) }.isSuccess
            ) {
                return
            }
            throw err
        }
    }

    /**
     * Resolves a human-readable display name for [packageName] from cached apps or [PackageManager].
     */
    fun resolveAppDisplayName(
        context: Context,
        packageName: String,
        preferredLabel: String = ""
    ): String {
        val cleanPkg = packageName.trim()
        if (cleanPkg.isBlank()) return ""
        if (preferredLabel.isNotBlank()) return preferredLabel.trim()
        _installedApps.value.firstOrNull { it.packageName == cleanPkg }?.let { return it.label }
        val pm = (context.applicationContext ?: context).packageManager
        val appLabel = runCatching {
            val info = pm.getApplicationInfo(cleanPkg, 0)
            pm.getApplicationLabel(info)?.toString()?.trim()
        }.getOrNull()
        return appLabel?.takeIf { it.isNotBlank() } ?: cleanPkg
    }

    internal fun buildAppLabelAliases(
        context: Context,
        packageName: String,
        preferredLabel: String = ""
    ): List<String> {
        val cleanPkg = packageName.trim()
        val aliases = LinkedHashSet<String>()
        val pmLabel = resolveAppDisplayName(context, cleanPkg, preferredLabel = "")
        if (pmLabel.isNotBlank() && pmLabel != cleanPkg) aliases.add(pmLabel)
        val cleanPref = preferredLabel.trim()
        if (cleanPref.isNotBlank() && cleanPref != cleanPkg) aliases.add(cleanPref)
        _installedApps.value.firstOrNull { it.packageName == cleanPkg }?.label?.trim()
            ?.takeIf { it.isNotBlank() }?.let { aliases.add(it) }
        when {
            cleanPkg.contains("yandexnavi", ignoreCase = true) -> {
                aliases.add("Яндекс Навигатор")
                aliases.add("Навигатор")
            }
            cleanPkg.contains("yandexmaps", ignoreCase = true) -> {
                aliases.add("Яндекс Карты")
                aliases.add("Карты")
            }
            cleanPkg.contains("yandex.music", ignoreCase = true) -> {
                aliases.add("Яндекс Музыка")
                aliases.add("Я.Музыка")
            }
            cleanPkg.contains("dgis", ignoreCase = true) -> {
                aliases.add("2ГИС")
                aliases.add("2GIS")
            }
            cleanPkg.contains("youtube", ignoreCase = true) && !cleanPkg.contains("music", ignoreCase = true) -> {
                aliases.add("YouTube")
            }
        }
        return aliases.toList()
    }

    /**
     * Launches a configurable replacement for JETTA Connect Cockpit using Option 1 / Option 3:
     * - If both [firstPackage] and [secondPackage] are non-blank (and distinct), launches BOTH apps
     *   in standard Samsung Multi-Window Split-Screen without Cockpit occupying Window 1.
     * - If only [firstPackage] is non-blank, launches that single app full-screen instead of Cockpit.
     * - If [firstPackage] is blank (JETTA Connect Cockpit stays in Window 1) and [secondPackage] is non-blank,
     *   toggles standard Samsung Split-Screen and opens [secondPackage] adjacent to JETTA Connect.
     */
    fun launchSamsungAppOrPair(
        context: Context,
        firstPackage: String = CarLifeUiLayoutPreferences.config.value.samsungSplitFirstPackage,
        secondPackage: String = CarLifeUiLayoutPreferences.config.value.samsungSplitSecondPackage,
        firstLabel: String = CarLifeUiLayoutPreferences.config.value.samsungSplitFirstLabel,
        secondLabel: String = CarLifeUiLayoutPreferences.config.value.samsungSplitSecondLabel,
        targetDisplayId: Int = Display.DEFAULT_DISPLAY
    ): Boolean {
        val firstPkg = firstPackage.trim()
        val secondPkg = secondPackage.trim()
        if (firstPkg.isBlank() && secondPkg.isBlank()) {
            return false
        }

        val resolvedFirstName = resolveAppDisplayName(context, firstPkg, firstLabel)
        val resolvedSecondName = resolveAppDisplayName(context, secondPkg, secondLabel)

        // Virtual Cockpit media slot pair (e.g. «2ГИС + Медиа»): open inside 1280×720 Cockpit split
        // pane and, when Shizuku VirtualDisplay is active, also launch the app slot into its rect.
        if (firstPkg == SplitScreenPairPreferences.SLOT_APP_MEDIA ||
            secondPkg == SplitScreenPairPreferences.SLOT_APP_MEDIA
        ) {
            val activePair = SplitScreenPairPreferences.pairs.value.firstOrNull {
                it.primaryPackage == firstPkg && it.secondaryPackage == secondPkg
            } ?: SplitScreenPair(
                id = "virtual_media_split_${System.currentTimeMillis()}",
                name = "${resolvedFirstName.ifBlank { "Кокпит" }} + ${resolvedSecondName.ifBlank { "Медиа" }}",
                primaryPackage = firstPkg,
                primaryLabel = resolvedFirstName.ifBlank { "Медиа" },
                secondaryPackage = secondPkg,
                secondaryLabel = resolvedSecondName.ifBlank { "Медиа" },
                primaryFraction = 0.55f,
                isPreset = false
            )
            CockpitUiStateController.openSplitScreen(activePair, context)
            if (_appLaunchMode.value == AppLaunchMode.SHIZUKU_VIRTUAL_DISPLAY &&
                targetDisplayId != Display.DEFAULT_DISPLAY
            ) {
                launchSplitScreenPairOnShizuku(context, activePair, targetDisplayId)
            } else {
                val appPkg = if (firstPkg == SplitScreenPairPreferences.SLOT_APP_MEDIA) secondPkg else firstPkg
                val appLabel = if (firstPkg == SplitScreenPairPreferences.SLOT_APP_MEDIA) resolvedSecondName else resolvedFirstName
                if (appPkg.isNotBlank()) {
                    SplitScreenPairPreferences.recordRecentApp(appPkg, appLabel)
                }
            }
            _lastLaunchStatus.value = "Раздельный экран: ${activePair.name}"
            return true
        }

        if (_appLaunchMode.value == AppLaunchMode.SHIZUKU_VIRTUAL_DISPLAY &&
            targetDisplayId != Display.DEFAULT_DISPLAY
        ) {
            val syntheticPair = SplitScreenPair(
                id = "samsung_pair_active",
                name = if (secondPkg.isBlank()) resolvedFirstName else "$resolvedFirstName + $resolvedSecondName",
                primaryPackage = firstPkg,
                primaryLabel = resolvedFirstName.ifBlank { "Кокпит" },
                secondaryPackage = secondPkg,
                secondaryLabel = resolvedSecondName.ifBlank { "1 окно" },
                primaryFraction = if (secondPkg.isBlank()) 1.0f else 0.50f,
                isPreset = false
            )
            if (launchSplitScreenPairOnShizuku(context, syntheticPair, targetDisplayId)) {
                return true
            }
        }

        // Case 1: Only Window 1 is configured -> replace Cockpit with a single full-screen app
        if (firstPkg.isNotBlank() && (secondPkg.isBlank() || secondPkg.equals(firstPkg, ignoreCase = true))) {
            val case1Sig = "case1:$firstPkg"
            if (shouldSuppressDuplicateLaunch(case1Sig)) {
                Log.d(TAG, "Suppressed duplicate Case 1 launch: $case1Sig")
                return false
            }
            val singleIntent = buildSamsungSplitIntent(
                context = context,
                packageName = firstPkg,
                adjacent = false
            )
            if (singleIntent == null) {
                val msg = "Приложение $resolvedFirstName ($firstPkg) не установлено"
                _lastLaunchStatus.value = msg
                showLaunchToast(context, msg)
                return false
            }
            return runCatching {
                startOnDefaultDisplayWithoutOptions(context, singleIntent)
                com.example.core.projection.FloatingCockpitOverlayState.markExternalLaunchFromCockpit()
                onMirroringPhoneBroadcastRequested?.invoke()
                SplitScreenPairPreferences.recordRecentApp(firstPkg, resolvedFirstName)
                recordCompletedLaunch(case1Sig)
                _lastLaunchStatus.value = "Заменено вместо Кокпита: $resolvedFirstName"
                true
            }.onFailure { err ->
                val msg = "Ошибка запуска $resolvedFirstName: ${err.message ?: err.javaClass.simpleName}"
                _lastLaunchStatus.value = msg
                showLaunchToast(context, msg)
            }.getOrDefault(false)
        }

        // Case 2: Both Window 1 and Window 2 are external apps -> launch both in Samsung Split-Screen
        if (firstPkg.isNotBlank() && secondPkg.isNotBlank()) {
            val cachedFirstActivity = _installedApps.value
                .firstOrNull { it.packageName == firstPkg }?.activityName.orEmpty()
            val primaryApp = InstalledAppInfo(
                label = resolvedFirstName,
                packageName = firstPkg,
                activityName = cachedFirstActivity,
                iconBitmap = null
            )
            return launchInSamsungSplitScreen(
                context = context,
                primaryApp = primaryApp,
                secondPackage = secondPkg,
                secondLabel = resolvedSecondName
            )
        }

        // Case 3: Window 1 is JETTA Connect Cockpit (""), Window 2 is external -> split beside JETTA Connect
        return triggerSamsungStandardSplitFromSettings(
            context = context,
            firstPackage = "",
            secondPackage = secondPkg,
            firstLabel = "",
            secondLabel = resolvedSecondName
        )
    }

    internal suspend fun executeDualAppSplitSequence(
        context: Context,
        primaryPackage: String,
        primaryLabel: String,
        secondIntent: Intent,
        secondLabel: String,
        alreadySplitInitially: Boolean,
        env: SamsungSplitEnvironment = samsungSplitEnv
    ): Boolean {
        val primaryAliases = buildAppLabelAliases(context, primaryPackage, primaryLabel)
        val secondPkg = secondIntent.component?.packageName ?: secondIntent.`package`.orEmpty()
        val secondAliases = buildAppLabelAliases(context, secondPkg, secondLabel)

        val foregroundReached = if (!alreadySplitInitially && env.hasAccessibilityService()) {
            env.awaitForegroundPackage(primaryPackage, env.primaryForegroundTimeoutMs)
        } else {
            false
        }
        if (foregroundReached && env.primarySettleDelayMs > 0L) {
            delay(env.primarySettleDelayMs)
        }

        var canLaunchSecond = alreadySplitInitially || env.isSplitScreenActive()
        if (!canLaunchSecond) {
            if (env.hasAccessibilityService()) {
                val toggled = runCatching {
                    env.performToggleSplitScreenAsync(primaryPackage, primaryLabel, primaryAliases)
                }.getOrDefault(false)
                if (toggled) {
                    var becameSplit = env.isSplitScreenActive()
                    if (!becameSplit) {
                        repeat(env.splitEnterWaitPollCount.coerceAtLeast(1)) {
                            if (env.isSplitScreenActive()) {
                                becameSplit = true
                                return@repeat
                            }
                            delay(env.splitEnterPollStepMs)
                        }
                    }
                    if (becameSplit && env.splitSettleAfterEnterMs > 0L) {
                        delay(env.splitSettleAfterEnterMs)
                    }
                    canLaunchSecond = becameSplit || env.isSplitScreenActive()
                }
                if (!canLaunchSecond) {
                    val hint = "Система не переключила $primaryLabel в разделение экрана — второе окно не запущено"
                    _lastLaunchStatus.value = hint
                    showLaunchToast(context, hint)
                    return false
                }
            } else {
                if (env.noA11ySecondLaunchDelayMs > 0L) {
                    delay(env.noA11ySecondLaunchDelayMs)
                }
                val hint = "Включите Спецвозможности JETTA Connect для авто-разделения 2 приложений ($primaryLabel + $secondLabel)"
                _lastLaunchStatus.value = hint
                showLaunchToast(context, hint)
                canLaunchSecond = true
            }
        } else if (env.alreadySplitDelayMs > 0L) {
            delay(env.alreadySplitDelayMs)
        }

        if (!canLaunchSecond) return false

        return runCatching {
            val selectedFromChooser = if (!alreadySplitInitially && env.hasAccessibilityService() && secondAliases.isNotEmpty()) {
                runCatching {
                    env.trySelectSecondAppInSplitChooser(secondPkg, secondAliases)
                }.getOrDefault(false)
            } else {
                false
            }
            if (!selectedFromChooser) {
                startOnDefaultDisplayWithoutOptions(
                    context = context,
                    launchIntent = secondIntent,
                    preferAccessibility = true
                )
            }
            if (!alreadySplitInitially && env.hasAccessibilityService() && env.splitVerifyHoldDelayMs > 0L) {
                delay(env.splitVerifyHoldDelayMs)
            }
            _lastLaunchStatus.value = "Раздельный экран: $primaryLabel + $secondLabel"
            true
        }.onFailure { err ->
            val msg = "Ошибка открытия 2-го окна ($secondLabel): ${err.message ?: err.javaClass.simpleName}"
            Log.w(TAG, msg)
            _lastLaunchStatus.value = msg
            showLaunchToast(context, msg)
        }.getOrDefault(false)
    }

    /**
     * Launches [primaryApp] using standard Android / Samsung One UI Multi-Window Split-Screen:
     * - If a companion [secondPackage] is selected (different from [primaryApp]), starts [primaryApp]
     *   in foreground, waits for its window, triggers Samsung Multi-Window Split-Screen via
     *   [CarLifeAccessibilityService] (when not already in split-screen), and then launches
     *   [secondPackage] with `FLAG_ACTIVITY_LAUNCH_ADJACENT`.
     * - Otherwise toggles standard system split screen via [CarLifeAccessibilityService] (when not
     *   already in multi-window) and launches [primaryApp] with `FLAG_ACTIVITY_LAUNCH_ADJACENT`.
     */
    fun launchInSamsungSplitScreen(
        context: Context,
        primaryApp: InstalledAppInfo,
        secondPackage: String = CarLifeUiLayoutPreferences.config.value.samsungSplitSecondPackage,
        secondLabel: String = CarLifeUiLayoutPreferences.config.value.samsungSplitSecondLabel
    ): Boolean {
        val env = samsungSplitEnv
        val companionPkg = secondPackage.trim()
        val hasSeparateCompanion = companionPkg.isNotBlank() &&
            !companionPkg.equals(primaryApp.packageName, ignoreCase = true)

        if (hasSeparateCompanion) {
            val pairSig = "pair:${primaryApp.packageName.trim()}|$companionPkg"
            if (shouldSuppressDuplicateLaunch(pairSig, env)) {
                Log.d(TAG, "Suppressed duplicate split pair launch: $pairSig")
                return false
            }
            val resolvedSecondName = resolveAppDisplayName(context, companionPkg, secondLabel)
            val primaryIntent = buildSamsungSplitIntent(
                context = context,
                packageName = primaryApp.packageName,
                activityName = primaryApp.activityName,
                adjacent = false
            )
            if (primaryIntent == null) {
                val msg = "Приложение ${primaryApp.label} (${primaryApp.packageName}) не установлено"
                _lastLaunchStatus.value = msg
                showLaunchToast(context, msg)
                return false
            }
            val secondIntent = buildSamsungSplitIntent(
                context = context,
                packageName = companionPkg,
                adjacent = true
            )
            if (secondIntent == null) {
                val msg = "Второе приложение ($resolvedSecondName) не установлено на смартфоне"
                _lastLaunchStatus.value = msg
                showLaunchToast(context, msg)
                return false
            }
            pendingSplitLaunchJob?.cancel()
            val alreadySplit = env.isActivityInMultiWindow(context) || env.isSplitScreenActive()
            val primaryStarted = runCatching {
                startOnDefaultDisplayWithoutOptions(context, primaryIntent)
                true
            }.onFailure { err ->
                Log.w(TAG, "Samsung split primary launch failed for ${primaryApp.packageName}: ${err.message}")
            }.getOrDefault(false)
            if (primaryStarted) {
                pendingSplitLaunchSignature = pairSig
                pendingSplitLaunchStartedElapsedMs = android.os.SystemClock.elapsedRealtime()
                recordCompletedLaunch(pairSig)
                com.example.core.projection.FloatingCockpitOverlayState.markExternalLaunchFromCockpit()
                onMirroringPhoneBroadcastRequested?.invoke()
                _lastLaunchStatus.value = "Samsung Split-Screen: ${primaryApp.label} + $resolvedSecondName"
                pendingSplitLaunchJob = splitScope.launch {
                    try {
                        executeDualAppSplitSequence(
                            context = context,
                            primaryPackage = primaryApp.packageName,
                            primaryLabel = primaryApp.label,
                            secondIntent = secondIntent,
                            secondLabel = resolvedSecondName,
                            alreadySplitInitially = alreadySplit,
                            env = env
                        )
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        Log.w(TAG, "Dual-app split orchestration failed: ${t.message}")
                    } finally {
                        if (pendingSplitLaunchSignature == pairSig) {
                            pendingSplitLaunchSignature = ""
                        }
                    }
                }
                return true
            }
            val failMsg = "Не удалось запустить ${primaryApp.label} для разделения экрана"
            _lastLaunchStatus.value = failMsg
            showLaunchToast(context, failMsg)
            return false
        }

        val singleSplitSig = "single_split:${primaryApp.packageName.trim()}"
        if (shouldSuppressDuplicateLaunch(singleSplitSig, env)) {
            Log.d(TAG, "Suppressed duplicate single adjacent split launch: $singleSplitSig")
            return false
        }
        val adjacentIntent = buildSamsungSplitIntent(
            context = context,
            packageName = primaryApp.packageName,
            activityName = primaryApp.activityName,
            adjacent = true
        ) ?: return false

        val alreadySplit = env.isActivityInMultiWindow(context) || env.isSplitScreenActive()
        if (!alreadySplit && env.hasAccessibilityService()) {
            pendingSplitLaunchSignature = singleSplitSig
            pendingSplitLaunchStartedElapsedMs = android.os.SystemClock.elapsedRealtime()
            recordCompletedLaunch(singleSplitSig)
            com.example.core.projection.FloatingCockpitOverlayState.markExternalLaunchFromCockpit()
            onMirroringPhoneBroadcastRequested?.invoke()
            pendingSplitLaunchJob?.cancel()
            pendingSplitLaunchJob = splitScope.launch {
                try {
                    val toggled = runCatching {
                        env.performToggleSplitScreenAsync(primaryApp.packageName, primaryApp.label)
                    }.getOrDefault(false)
                    var canLaunchAdjacent = env.isSplitScreenActive()
                    if (toggled && !canLaunchAdjacent) {
                        repeat(env.splitEnterWaitPollCount.coerceAtLeast(1)) {
                            if (env.isSplitScreenActive()) {
                                canLaunchAdjacent = true
                                return@repeat
                            }
                            delay(env.splitEnterPollStepMs)
                        }
                    }
                    if (toggled && canLaunchAdjacent && env.splitSettleAfterEnterMs > 0L) {
                        delay(env.splitSettleAfterEnterMs)
                    }
                    if (!toggled && !canLaunchAdjacent) {
                        val hint = "Система не переключила экран в разделение для ${primaryApp.label}"
                        _lastLaunchStatus.value = hint
                        showLaunchToast(context, hint)
                        return@launch
                    }
                    if (canLaunchAdjacent) {
                        runCatching {
                            startOnDefaultDisplayWithoutOptions(
                                context = context,
                                launchIntent = adjacentIntent,
                                preferAccessibility = true
                            )
                        }.onFailure { err ->
                            Log.w(TAG, "Adjacent launch after toggle failed: ${err.message}")
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Log.w(TAG, "Adjacent launch after toggle failed: ${t.message}")
                } finally {
                    if (pendingSplitLaunchSignature == singleSplitSig) {
                        pendingSplitLaunchSignature = ""
                    }
                }
            }
            _lastLaunchStatus.value = "Samsung Split-Screen: ${primaryApp.label} (рядом с текущим окном)"
            return true
        }

        return runCatching {
            startOnDefaultDisplayWithoutOptions(context, adjacentIntent)
            recordCompletedLaunch(singleSplitSig)
            com.example.core.projection.FloatingCockpitOverlayState.markExternalLaunchFromCockpit()
            onMirroringPhoneBroadcastRequested?.invoke()
            _lastLaunchStatus.value = "Samsung Split-Screen: ${primaryApp.label} (FLAG_ACTIVITY_LAUNCH_ADJACENT)"
            true
        }.onFailure { err ->
            Log.w(TAG, "Samsung adjacent split fallback failed for ${primaryApp.packageName}: ${err.message}")
        }.getOrDefault(false)
    }

    /**
     * Manually activates standard Samsung Split-Screen from Settings or Cockpit replacement banner.
     * Supports both launching an external Window 1 + Window 2 pair and splitting beside JETTA Connect.
     */
    fun triggerSamsungStandardSplitFromSettings(
        context: Context,
        firstPackage: String = CarLifeUiLayoutPreferences.config.value.samsungSplitFirstPackage,
        secondPackage: String = CarLifeUiLayoutPreferences.config.value.samsungSplitSecondPackage,
        firstLabel: String = CarLifeUiLayoutPreferences.config.value.samsungSplitFirstLabel,
        secondLabel: String = CarLifeUiLayoutPreferences.config.value.samsungSplitSecondLabel
    ): Boolean {
        val cleanFirst = firstPackage.trim()
        val cleanSecond = secondPackage.trim()
        if (cleanFirst.isNotBlank()) {
            return launchSamsungAppOrPair(
                context = context,
                firstPackage = cleanFirst,
                secondPackage = cleanSecond,
                firstLabel = firstLabel,
                secondLabel = secondLabel
            )
        }
        val env = samsungSplitEnv
        val alreadySplit = env.isActivityInMultiWindow(context) || env.isSplitScreenActive()
        if (cleanSecond.isNotBlank()) {
            val case3Sig = "case3:$cleanSecond"
            if (shouldSuppressDuplicateLaunch(case3Sig, env)) {
                Log.d(TAG, "Suppressed duplicate Case 3 split launch: $case3Sig")
                return false
            }
            val secondName = resolveAppDisplayName(context, cleanSecond, secondLabel)
            val secondIntent = buildSamsungSplitIntent(context, cleanSecond, adjacent = true)
            if (secondIntent == null) {
                val msg = "Приложение $secondName ($cleanSecond) не установлено на смартфоне"
                _lastLaunchStatus.value = msg
                showLaunchToast(context, msg)
                return false
            }
            if (!alreadySplit && !env.hasAccessibilityService()) {
                showLaunchToast(
                    context,
                    "Включите Спецвозможности JETTA Connect для авто-разделения с $secondName"
                )
            }
            pendingSplitLaunchJob?.cancel()
            pendingSplitLaunchSignature = case3Sig
            pendingSplitLaunchStartedElapsedMs = android.os.SystemClock.elapsedRealtime()
            recordCompletedLaunch(case3Sig)
            pendingSplitLaunchJob = splitScope.launch {
                try {
                    var canLaunchSecond = alreadySplit || env.isSplitScreenActive()
                    if (!canLaunchSecond && env.hasAccessibilityService()) {
                        val toggled = runCatching {
                            env.performToggleSplitScreenAsync("", "JETTA Connect")
                        }.getOrDefault(false)
                        if (toggled) {
                            var becameSplit = env.isSplitScreenActive()
                            if (!becameSplit) {
                                repeat(env.splitEnterWaitPollCount.coerceAtLeast(1)) {
                                    if (env.isSplitScreenActive()) {
                                        becameSplit = true
                                        return@repeat
                                    }
                                    delay(env.splitEnterPollStepMs)
                                }
                            }
                            if (becameSplit && env.splitSettleAfterEnterMs > 0L) {
                                delay(env.splitSettleAfterEnterMs)
                            }
                            canLaunchSecond = becameSplit || env.isSplitScreenActive()
                        }
                        if (!canLaunchSecond) {
                            val hint = "Не удалось включить разделение экрана для $secondName"
                            _lastLaunchStatus.value = hint
                            showLaunchToast(context, hint)
                            return@launch
                        }
                    } else {
                        if (alreadySplit && env.alreadySplitDelayMs > 0L) {
                            delay(env.alreadySplitDelayMs)
                        }
                        canLaunchSecond = true
                    }
                    if (canLaunchSecond) {
                        runCatching {
                            startOnDefaultDisplayWithoutOptions(
                                context = context,
                                launchIntent = secondIntent,
                                preferAccessibility = true
                            )
                        }.onFailure { err ->
                            Log.w(TAG, "Cockpit+App2 adjacent start failed: ${err.message}")
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Log.w(TAG, "Cockpit+App2 split launch error: ${t.message}")
                } finally {
                    if (pendingSplitLaunchSignature == case3Sig) {
                        pendingSplitLaunchSignature = ""
                    }
                }
            }
            com.example.core.projection.FloatingCockpitOverlayState.markExternalLaunchFromCockpit()
            onMirroringPhoneBroadcastRequested?.invoke()
            _lastLaunchStatus.value = "Samsung Split-Screen: открыто окно $secondName"
            return true
        }
        val toggled = if (!alreadySplit && env.hasAccessibilityService()) {
            runCatching { env.performToggleSplitScreen() }.getOrDefault(false)
        } else {
            false
        }
        if (toggled || alreadySplit) {
            onMirroringPhoneBroadcastRequested?.invoke()
            _lastLaunchStatus.value = "Стандартный режим разделения экрана Samsung активирован"
            return true
        }
        val hint = "Выберите приложение вместо Кокпита / второе окно или включите Спецвозможности JETTA Connect"
        _lastLaunchStatus.value = hint
        showLaunchToast(context, hint)
        return false
    }

    /**
     * Launches [app] using `packageManager.getLaunchIntentForPackage(pkg)` with
     * `FLAG_ACTIVITY_NEW_TASK or FLAG_ACTIVITY_RESET_TASK_IF_NEEDED`.
     *
     * - In [AppLaunchMode.VIRTUAL_DISPLAY_IF_AVAILABLE]:
     *   1. First tries `context.startActivity(intent, ActivityOptions.makeBasic().setLaunchDisplayId(targetDisplayId).toBundle())`.
     *   2. On `SecurityException` (e.g. Android 16 Permission Denial) or any launch failure, does NOT stop at Toast:
     *      immediately runs fallback `startActivity(intent)` WITHOUT `ActivityOptions` on the default display.
     * - In [AppLaunchMode.SCREEN_MIRRORING]:
     *   Launches directly on the phone's default display without `ActivityOptions` for MediaProjection mirroring.
     */
    fun launchAppOnVirtualDisplay(
        context: Context,
        app: InstalledAppInfo,
        targetDisplayId: Int
    ): Boolean {
        val currentMode = _appLaunchMode.value
        val singleAppSig = "app:${app.packageName.trim()}:$targetDisplayId:${currentMode.id}"
        if (shouldSuppressDuplicateLaunch(singleAppSig)) {
            Log.d(TAG, "Suppressed duplicate single app launch: $singleAppSig")
            return false
        }
        SplitScreenPairPreferences.recordRecentApp(app.packageName, app.label)
        val launchIntent = buildLaunchIntent(context, app)
        if (launchIntent == null) {
            val reason = "Не найден LaunchIntent для ${app.label} (${app.packageName})"
            Log.w(TAG, reason)
            _lastLaunchStatus.value = reason
            showLaunchToast(context, reason)
            return false
        }

        if (currentMode == AppLaunchMode.SHIZUKU_VIRTUAL_DISPLAY) {
            if (targetDisplayId == Display.DEFAULT_DISPLAY) {
                val msg = "VirtualDisplay #0 не готов для Shizuku — разрешите MediaProjection («Весь экран»)"
                Log.w(TAG, msg)
                _lastLaunchStatus.value = msg
                showLaunchToast(context, msg)
                return false
            }
            val bounds = computeShizukuContentBounds()
            val launched = CarLifeShizukuManager.launchAppOnDisplay(
                packageName = app.packageName,
                activityName = app.activityName,
                displayId = targetDisplayId,
                boundsLeft = bounds.left,
                boundsTop = bounds.top,
                boundsRight = bounds.right,
                boundsBottom = bounds.bottom
            )
            if (launched) {
                lastLaunchedShizukuPackage = app.packageName
                recordCompletedLaunch(singleAppSig)
                _lastLaunchStatus.value =
                    "Shizuku: ${app.label} (${app.packageName}) -> VirtualDisplay #$targetDisplayId"
                onShizukuAppLaunchedOnVirtualDisplay?.invoke(targetDisplayId)
                return true
            } else {
                val shizukuLabel = CarLifeShizukuManager.status.value.statusLabel
                val errMsg = "Shizuku ($shizukuLabel): не удалось запустить ${app.label} на VD #$targetDisplayId"
                Log.w(TAG, errMsg)
                _lastLaunchStatus.value = errMsg
                showLaunchToast(context, errMsg)
                return false
            }
        }

        val shouldTryVirtualDisplay =
            currentMode == AppLaunchMode.VIRTUAL_DISPLAY_IF_AVAILABLE &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                targetDisplayId != Display.DEFAULT_DISPLAY

        if (shouldTryVirtualDisplay) {
            try {
                val options = ActivityOptions.makeBasic()
                    .setLaunchDisplayId(targetDisplayId)
                    .toBundle()
                context.startActivity(launchIntent, options)
                recordCompletedLaunch(singleAppSig)
                _lastLaunchStatus.value = "Запущено: ${app.label} (${app.packageName}) -> VirtualDisplay #$targetDisplayId"
                return true
            } catch (secErr: SecurityException) {
                val vdReason = secErr.message ?: "Permission Denial"
                Log.w(
                    TAG,
                    "SecurityException launching ${app.packageName} on VD #$targetDisplayId ($vdReason) — executing immediate fallback startActivity(intent) without ActivityOptions",
                    secErr
                )
                return try {
                    onFallbackToPhoneScreen?.invoke()
                    startOnDefaultDisplayWithoutOptions(context, launchIntent)
                    com.example.core.projection.FloatingCockpitOverlayState.markExternalLaunchFromCockpit()
                    onMirroringPhoneBroadcastRequested?.invoke()
                    recordCompletedLaunch(singleAppSig)
                    val fallbackMsg = "VD #$targetDisplayId отклонён (Permission Denial): ${app.label} запущено на экране телефона"
                    _lastLaunchStatus.value = fallbackMsg
                    showLaunchToast(context, fallbackMsg)
                    true
                } catch (fallbackError: Throwable) {
                    val errMsg = "Ошибка запасного запуска ${app.label}: ${fallbackError.message ?: fallbackError.javaClass.simpleName}"
                    Log.e(TAG, "Fallback launch failed for ${app.packageName}", fallbackError)
                    _lastLaunchStatus.value = errMsg
                    showLaunchToast(context, errMsg)
                    false
                }
            } catch (vdError: Throwable) {
                val vdReason = vdError.message ?: vdError.javaClass.simpleName
                Log.w(
                    TAG,
                    "VirtualDisplay #$targetDisplayId launch failed for ${app.packageName} ($vdReason) — executing fallback startActivity(intent) without ActivityOptions",
                    vdError
                )
                return try {
                    onFallbackToPhoneScreen?.invoke()
                    startOnDefaultDisplayWithoutOptions(context, launchIntent)
                    com.example.core.projection.FloatingCockpitOverlayState.markExternalLaunchFromCockpit()
                    onMirroringPhoneBroadcastRequested?.invoke()
                    recordCompletedLaunch(singleAppSig)
                    val fallbackMsg = "VD #$targetDisplayId недоступен ($vdReason): ${app.label} запущено на экране телефона"
                    _lastLaunchStatus.value = fallbackMsg
                    showLaunchToast(context, fallbackMsg)
                    true
                } catch (fallbackError: Throwable) {
                    val errMsg = "Ошибка запуска ${app.label}: ${fallbackError.message ?: fallbackError.javaClass.simpleName}"
                    Log.e(TAG, "Fallback launch failed for ${app.packageName}", fallbackError)
                    _lastLaunchStatus.value = errMsg
                    showLaunchToast(context, errMsg)
                    false
                }
            }
        }

        return try {
            startOnDefaultDisplayWithoutOptions(context, launchIntent)
            com.example.core.projection.FloatingCockpitOverlayState.markExternalLaunchFromCockpit()
            onMirroringPhoneBroadcastRequested?.invoke()
            recordCompletedLaunch(singleAppSig)
            val modeSuffix = if (currentMode == AppLaunchMode.SCREEN_MIRRORING) {
                "Зеркалирование экрана (MediaProjection)"
            } else {
                "Default Display (0)"
            }
            _lastLaunchStatus.value = "Запущено: ${app.label} (${app.packageName}) -> $modeSuffix"
            true
        } catch (t: Throwable) {
            val errMsg = "Ошибка запуска ${app.label}: ${t.message ?: t.javaClass.simpleName}"
            Log.e(TAG, "Error launching ${app.packageName} on Default Display", t)
            _lastLaunchStatus.value = errMsg
            showLaunchToast(context, errMsg)
            false
        }
    }

    private fun drawableToImageBitmap(drawable: Drawable, sizePx: Int): ImageBitmap? {
        return runCatching {
            if (drawable is BitmapDrawable && drawable.bitmap != null) {
                return@runCatching drawable.bitmap.asImageBitmap()
            }
            val w = drawable.intrinsicWidth.coerceAtLeast(sizePx).coerceAtMost(192)
            val h = drawable.intrinsicHeight.coerceAtLeast(sizePx).coerceAtMost(192)
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            drawable.setBounds(0, 0, canvas.width, canvas.height)
            drawable.draw(canvas)
            bitmap.asImageBitmap()
        }.getOrNull()
    }
}

/**
 * Unified Volkswagen MIB3 / Digital Cockpit Launcher rendered onto the Head Unit `VirtualDisplay`
 * (and previewable on smartphone). Automatically adapts to Light (`VW Silver Day`) and Dark (`VW MIB3 Night`).
 *
 * Layout:
 * - **Left Panel (`250.dp` == `250 px` at `160 dpi`)**: [VwCockpitLeftPanel] with tabular clock,
 *   `JETTA VS7` badge, Day/Night button, separated «Домой» / «Назад» / «Карта» keys, and VW Music Player (`⏮ ⏯ ⏭`).
 * - **Right Panel (`x = 250..1280`)**:
 *   - `APP_GRID`: «Пары для раздельного экрана» quick switcher + `4×3` App Grid.
 *   - `EMBEDDED_MAP`: persistent embedded Яндекс Карты WebView (`https://yandex.ru/maps/`).
 *   - `SPLIT_SCREEN`: side-by-side dual pane inside the remaining `1280×720` area without overlap.
 */
@Composable
fun CarLifeAppLauncherScreen(
    virtualDisplayId: Int,
    mediaState: MediaState,
    onPlayPause: () -> Unit,
    onNextTrack: () -> Unit,
    onPreviousTrack: () -> Unit,
    onRequestNotificationAccess: () -> Unit,
    onHomePressed: () -> Unit,
    onBackPressed: () -> Unit,
    isShizukuMode: Boolean = false,
    onMapPressed: (() -> Unit)? = null,
    selectedTab: Int? = null,
    onSelectTab: ((Int) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val apps by CarLifeLauncherRepository.installedApps.collectAsState()
    val activeRightPane by CockpitUiStateController.activeRightPane.collectAsState()
    val activeSplitPair by CockpitUiStateController.activeSplitPair.collectAsState()
    val splitScenarios by SplitScreenPairPreferences.pairs.collectAsState()
    val activeScenarioId by SplitScreenPairPreferences.activePairId.collectAsState()
    val runtimeState by BridgeTelemetryBus.runtimeState.collectAsState()
    val autoCustomization by LauncherFilterPreferences.autoAppsCustomization.collectAsState()
    val mapController = remember { EmbeddedCockpitMapController() }

    var selectedFilter by remember {
        mutableIntStateOf(LauncherFilterPreferences.loadSelectedFilter(context))
    } // 1 = AUTO (default), 0 = ALL
    val updateSelectedFilter: (Int) -> Unit = { newFilter ->
        selectedFilter = newFilter
        LauncherFilterPreferences.saveSelectedFilter(context, newFilter)
    }
    var hasEverOpenedEmbeddedMap by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        LauncherFilterPreferences.initAutoApps(context)
        SplitScreenPairPreferences.init(context)
        CarLifeLauncherRepository.loadInstalledApps(context)
    }

    LaunchedEffect(activeRightPane) {
        if (activeRightPane == CockpitRightPane.EMBEDDED_MAP) {
            hasEverOpenedEmbeddedMap = true
        }
    }

    DisposableEffect(mapController) {
        CockpitUiStateController.registerMapBackHandler { mapController.goBack() }
        onDispose {
            CockpitUiStateController.registerMapBackHandler(null)
            CockpitUiStateController.registerModalBackHandler(null)
            CockpitUiStateController.setHasOpenModal(false)
        }
    }

    val filteredApps = remember(apps, selectedFilter, autoCustomization) {
        when (selectedFilter) {
            LauncherFilterPreferences.FILTER_AUTO -> apps.filter {
                LauncherFilterPreferences.isIncludedInAutoTab(it, autoCustomization)
            }
            else -> apps
        }
    }

    val isEmbeddedMapVisible = activeRightPane == CockpitRightPane.EMBEDDED_MAP
    val isSplitScreenVisible = activeRightPane == CockpitRightPane.SPLIT_SCREEN && activeSplitPair != null
    val isCarLifeContentVisible = isEmbeddedMapVisible || isSplitScreenVisible
    val layoutConfig by CarLifeUiLayoutPreferences.config.collectAsState()
    val pinAppsWindow = layoutConfig.pinAppsWindowInCarLife
    val showAppsSidebar = pinAppsWindow || !isCarLifeContentVisible

    val handleHomeAction = {
        CockpitUiStateController.navigateHomeInCockpit()
        onHomePressed()
    }

    val handleBackAction = {
        val handledInternally = CockpitUiStateController.navigateBackInCockpit()
        if (!handledInternally) {
            onBackPressed()
        }
    }

    val handleMapAction: () -> Unit = {
        runCatching {
            if (onMapPressed != null) {
                onMapPressed()
            } else if (isShizukuMode && virtualDisplayId != Display.DEFAULT_DISPLAY) {
                val launchedNative = CarLifeLauncherRepository.launchPreferredNavigatorOnShizuku(
                    context = context,
                    targetDisplayId = virtualDisplayId
                )
                if (!launchedNative) {
                    hasEverOpenedEmbeddedMap = true
                    CockpitUiStateController.toggleMap()
                }
            } else {
                hasEverOpenedEmbeddedMap = true
                CockpitUiStateController.toggleMap()
            }
        }
    }

    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize()
        ) {
            val density = androidx.compose.ui.platform.LocalDensity.current
            val isWideScreen = maxWidth >= 560.dp
            val targetLeftWidthDp = resolveCockpitLeftPanelWidthDp(
                maxWidthDp = maxWidth.value,
                density = density.density,
                isHeadUnitDisplay = virtualDisplayId != Display.DEFAULT_DISPLAY || isShizukuMode
            ).dp
            val animatedLeftWidth by animateDpAsState(
                targetValue = if (showAppsSidebar) targetLeftWidthDp else 0.dp,
                animationSpec = tween(durationMillis = 200),
                label = "cockpit_left_panel_width"
            )

            if (isWideScreen) {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.Top
                ) {
                    if (animatedLeftWidth > 1.dp) {
                        VwCockpitLeftPanel(
                            virtualDisplayId = virtualDisplayId,
                            mediaState = mediaState,
                            isMapActive = isEmbeddedMapVisible,
                            onHomeClick = handleHomeAction,
                            onBackClick = handleBackAction,
                            onMapClick = handleMapAction,
                            onPlayPause = onPlayPause,
                            onNextTrack = onNextTrack,
                            onPreviousTrack = onPreviousTrack,
                            onRequestNotificationAccess = onRequestNotificationAccess,
                            isFloatingOverlay = false,
                            panelWidthDp = kotlin.math.round(targetLeftWidthDp.value).toInt(),
                            selectedTab = selectedTab,
                            onSelectTab = onSelectTab,
                            modifier = Modifier
                                .padding(start = 4.dp, top = 4.dp, bottom = 6.dp)
                                .width(animatedLeftWidth)
                                .fillMaxHeight()
                        )
                    }

                    BoxWithConstraints(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .padding(
                                start = if (animatedLeftWidth > 1.dp) 6.dp else 4.dp,
                                top = 4.dp,
                                end = 4.dp,
                                bottom = 6.dp
                            ),
                        contentAlignment = if (isCarLifeContentVisible) Alignment.Center else Alignment.TopStart
                    ) {
                        val contentModifier = if (layoutConfig.force16by9Format && isCarLifeContentVisible) {
                            val availW = with(density) { maxWidth.roundToPx() }.coerceAtLeast(1)
                            val availH = with(density) { maxHeight.roundToPx() }.coerceAtLeast(1)
                            val fitted = CarLifeViewportCalculator.computeAspectFitRectInside(
                                container = LayoutRectPx(0, 0, availW, availH),
                                contentWidth = 16,
                                contentHeight = 9
                            )
                            val fittedW = with(density) { fitted.width.toDp() }
                            val fittedH = with(density) { fitted.height.toDp() }
                            Modifier.size(width = fittedW, height = fittedH)
                        } else {
                            Modifier.fillMaxSize()
                        }

                        Box(modifier = contentModifier) {
                            if ((hasEverOpenedEmbeddedMap || isEmbeddedMapVisible) && !isSplitScreenVisible) {
                                EmbeddedCockpitMapPane(
                                    isVisible = isEmbeddedMapVisible,
                                    controller = mapController,
                                    onCloseToGrid = { CockpitUiStateController.showGrid() },
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .zIndex(if (isEmbeddedMapVisible) 2f else 0f)
                                        .alpha(if (isEmbeddedMapVisible) 1f else 0f)
                                )
                            }

                            val currentWidePair = activeSplitPair
                            if (isSplitScreenVisible && currentWidePair != null) {
                                SplitScreenWorkspacePane(
                                    pair = currentWidePair,
                                    mediaState = mediaState,
                                    installedApps = apps,
                                    isShizukuMode = isShizukuMode,
                                    virtualDisplayId = virtualDisplayId,
                                    onPlayPause = onPlayPause,
                                    onNextTrack = onNextTrack,
                                    onPreviousTrack = onPreviousTrack,
                                    onRequestNotificationAccess = onRequestNotificationAccess,
                                    onToggleRatio = {
                                        val livePair = CockpitUiStateController.activeSplitPair.value ?: currentWidePair
                                        val nextFrac = if (livePair.primaryFraction > 0.54f) 0.50f else 0.60f
                                        SplitScreenPairPreferences.updatePairFraction(
                                            context = context,
                                            pairId = livePair.id,
                                            fraction = nextFrac
                                        )
                                        CockpitUiStateController.updateActiveSplitPair(
                                            livePair.copy(primaryFraction = nextFrac)
                                        )
                                    },
                                    onSwapSides = {
                                        val livePair = CockpitUiStateController.activeSplitPair.value ?: currentWidePair
                                        val swapped = livePair.copy(
                                            primaryPackage = livePair.secondaryPackage,
                                            primaryLabel = livePair.secondaryLabel,
                                            secondaryPackage = livePair.primaryPackage,
                                            secondaryLabel = livePair.primaryLabel
                                        )
                                        CockpitUiStateController.updateActiveSplitPair(swapped)
                                    },
                                    onCloseToGrid = { CockpitUiStateController.showGrid() },
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .zIndex(3f)
                                )
                            } else if (!isEmbeddedMapVisible) {
                                InstalledAppsGridPanel(
                                    apps = filteredApps,
                                    allApps = apps,
                                    totalAppCount = apps.size,
                                    selectedFilter = selectedFilter,
                                    autoCustomization = autoCustomization,
                                    splitScenarios = splitScenarios,
                                    activeScenarioId = activeScenarioId,
                                    mediaState = mediaState,
                                    runtimeState = runtimeState,
                                    isWideScreen = true,
                                    onSelectFilter = updateSelectedFilter,
                                    onRefreshApps = {
                                        scope.launch {
                                            CarLifeLauncherRepository.loadInstalledApps(context)
                                        }
                                    },
                                    onLaunchApp = { app ->
                                        CarLifeLauncherRepository.launchAppOnVirtualDisplay(
                                            context = context,
                                            app = app,
                                            targetDisplayId = virtualDisplayId
                                        )
                                    },
                                    onQuickLaunchNavigator = {
                                        val launchedNative = CarLifeLauncherRepository.launchPreferredNavigatorOnShizuku(
                                            context = context,
                                            targetDisplayId = virtualDisplayId
                                        )
                                        if (!launchedNative) {
                                            hasEverOpenedEmbeddedMap = true
                                            CockpitUiStateController.showMap()
                                        }
                                    },
                                    onPlayPause = onPlayPause,
                                    onNextTrack = onNextTrack,
                                    onToggleAutoApp = { app ->
                                        LauncherFilterPreferences.toggleAutoPackage(context, app)
                                    },
                                    onResetAutoApps = {
                                        LauncherFilterPreferences.resetAutoPackages(context)
                                    },
                                    onLaunchScenario = { pair ->
                                        SplitScreenPairPreferences.setActivePair(context, pair.id)
                                        CarLifeLauncherRepository.launchSamsungAppOrPair(
                                            context = context,
                                            firstPackage = pair.primaryPackage,
                                            secondPackage = pair.secondaryPackage,
                                            firstLabel = pair.primaryLabel,
                                            secondLabel = pair.secondaryLabel,
                                            targetDisplayId = virtualDisplayId
                                        )
                                    },
                                    onAddScenario = { name, pPkg, pLabel, sPkg, sLabel ->
                                        SplitScreenPairPreferences.saveNewPair(
                                            context = context,
                                            name = name,
                                            primaryPackage = pPkg,
                                            primaryLabel = pLabel,
                                            secondaryPackage = sPkg,
                                            secondaryLabel = sLabel
                                        )
                                    },
                                    onRenameScenario = { pairId, newName ->
                                        SplitScreenPairPreferences.renamePair(context, pairId, newName)
                                        if (CockpitUiStateController.activeSplitPair.value?.id == pairId) {
                                            CockpitUiStateController.activeSplitPair.value?.let {
                                                CockpitUiStateController.updateActiveSplitPair(it.copy(name = newName))
                                            }
                                        }
                                    },
                                    onDeleteScenario = { pairId ->
                                        SplitScreenPairPreferences.deletePair(context, pairId)
                                    },
                                    onRestoreDefaultScenarios = {
                                        SplitScreenPairPreferences.restoreDefaultPairs(context)
                                    },
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .zIndex(1f)
                                )
                            }
                        }
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = 10.dp, top = 4.dp, end = 10.dp, bottom = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AnimatedVisibility(visible = showAppsSidebar) {
                        CompactTopDockBar(
                            virtualDisplayId = virtualDisplayId,
                            mediaState = mediaState,
                            isMapActive = isEmbeddedMapVisible,
                            onHomeClick = handleHomeAction,
                            onBackClick = handleBackAction,
                            onMapClick = handleMapAction,
                            onPlayPause = onPlayPause,
                            onNextTrack = onNextTrack,
                            onPreviousTrack = onPreviousTrack,
                            onRequestNotificationAccess = onRequestNotificationAccess,
                            selectedTab = selectedTab,
                            onSelectTab = onSelectTab
                        )
                    }

                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = if (isCarLifeContentVisible) Alignment.Center else Alignment.TopStart
                    ) {
                        val compactContentModifier = if (layoutConfig.force16by9Format && isCarLifeContentVisible) {
                            val availW = with(density) { maxWidth.roundToPx() }.coerceAtLeast(1)
                            val availH = with(density) { maxHeight.roundToPx() }.coerceAtLeast(1)
                            val fitted = CarLifeViewportCalculator.computeAspectFitRectInside(
                                container = LayoutRectPx(0, 0, availW, availH),
                                contentWidth = 16,
                                contentHeight = 9
                            )
                            val fittedW = with(density) { fitted.width.toDp() }
                            val fittedH = with(density) { fitted.height.toDp() }
                            Modifier.size(width = fittedW, height = fittedH)
                        } else {
                            Modifier.fillMaxSize()
                        }

                        Box(modifier = compactContentModifier) {
                            if ((hasEverOpenedEmbeddedMap || isEmbeddedMapVisible) && !isSplitScreenVisible) {
                                EmbeddedCockpitMapPane(
                                    isVisible = isEmbeddedMapVisible,
                                    controller = mapController,
                                    onCloseToGrid = { CockpitUiStateController.showGrid() },
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .zIndex(if (isEmbeddedMapVisible) 2f else 0f)
                                        .alpha(if (isEmbeddedMapVisible) 1f else 0f)
                                )
                            }

                            val currentCompactPair = activeSplitPair
                            if (isSplitScreenVisible && currentCompactPair != null) {
                                SplitScreenWorkspacePane(
                                    pair = currentCompactPair,
                                    mediaState = mediaState,
                                    installedApps = apps,
                                    isShizukuMode = isShizukuMode,
                                    virtualDisplayId = virtualDisplayId,
                                    onPlayPause = onPlayPause,
                                    onNextTrack = onNextTrack,
                                    onPreviousTrack = onPreviousTrack,
                                    onRequestNotificationAccess = onRequestNotificationAccess,
                                    onToggleRatio = {
                                        val livePair = CockpitUiStateController.activeSplitPair.value ?: currentCompactPair
                                        val nextFrac = if (livePair.primaryFraction > 0.54f) 0.50f else 0.60f
                                        SplitScreenPairPreferences.updatePairFraction(
                                            context = context,
                                            pairId = livePair.id,
                                            fraction = nextFrac
                                        )
                                        CockpitUiStateController.updateActiveSplitPair(
                                            livePair.copy(primaryFraction = nextFrac)
                                        )
                                    },
                                    onSwapSides = {
                                        val livePair = CockpitUiStateController.activeSplitPair.value ?: currentCompactPair
                                        val swapped = livePair.copy(
                                            primaryPackage = livePair.secondaryPackage,
                                            primaryLabel = livePair.secondaryLabel,
                                            secondaryPackage = livePair.primaryPackage,
                                            secondaryLabel = livePair.primaryLabel
                                        )
                                        CockpitUiStateController.updateActiveSplitPair(swapped)
                                    },
                                    onCloseToGrid = { CockpitUiStateController.showGrid() },
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .zIndex(3f)
                                )
                            } else if (!isEmbeddedMapVisible) {
                                InstalledAppsGridPanel(
                                    apps = filteredApps,
                                    allApps = apps,
                                    totalAppCount = apps.size,
                                    selectedFilter = selectedFilter,
                                    autoCustomization = autoCustomization,
                                    splitScenarios = splitScenarios,
                                    activeScenarioId = activeScenarioId,
                                    mediaState = mediaState,
                                    runtimeState = runtimeState,
                                    isWideScreen = false,
                                    onSelectFilter = updateSelectedFilter,
                                    onRefreshApps = {
                                        scope.launch {
                                            CarLifeLauncherRepository.loadInstalledApps(context)
                                        }
                                    },
                                    onLaunchApp = { app ->
                                        CarLifeLauncherRepository.launchAppOnVirtualDisplay(
                                            context = context,
                                            app = app,
                                            targetDisplayId = virtualDisplayId
                                        )
                                    },
                                    onQuickLaunchNavigator = {
                                        val launchedNative = CarLifeLauncherRepository.launchPreferredNavigatorOnShizuku(
                                            context = context,
                                            targetDisplayId = virtualDisplayId
                                        )
                                        if (!launchedNative) {
                                            hasEverOpenedEmbeddedMap = true
                                            CockpitUiStateController.showMap()
                                        }
                                    },
                                    onPlayPause = onPlayPause,
                                    onNextTrack = onNextTrack,
                                    onToggleAutoApp = { app ->
                                        LauncherFilterPreferences.toggleAutoPackage(context, app)
                                    },
                                    onResetAutoApps = {
                                        LauncherFilterPreferences.resetAutoPackages(context)
                                    },
                                    onLaunchScenario = { pair ->
                                        SplitScreenPairPreferences.setActivePair(context, pair.id)
                                        CarLifeLauncherRepository.launchSamsungAppOrPair(
                                            context = context,
                                            firstPackage = pair.primaryPackage,
                                            secondPackage = pair.secondaryPackage,
                                            firstLabel = pair.primaryLabel,
                                            secondLabel = pair.secondaryLabel,
                                            targetDisplayId = virtualDisplayId
                                        )
                                    },
                                    onAddScenario = { name, pPkg, pLabel, sPkg, sLabel ->
                                        SplitScreenPairPreferences.saveNewPair(
                                            context = context,
                                            name = name,
                                            primaryPackage = pPkg,
                                            primaryLabel = pLabel,
                                            secondaryPackage = sPkg,
                                            secondaryLabel = sLabel
                                        )
                                    },
                                    onRenameScenario = { pairId, newName ->
                                        SplitScreenPairPreferences.renamePair(context, pairId, newName)
                                        if (CockpitUiStateController.activeSplitPair.value?.id == pairId) {
                                            CockpitUiStateController.activeSplitPair.value?.let {
                                                CockpitUiStateController.updateActiveSplitPair(it.copy(name = newName))
                                            }
                                        }
                                    },
                                    onDeleteScenario = { pairId ->
                                        SplitScreenPairPreferences.deletePair(context, pairId)
                                    },
                                    onRestoreDefaultScenarios = {
                                        SplitScreenPairPreferences.restoreDefaultPairs(context)
                                    },
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .zIndex(1f)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactTopDockBar(
    virtualDisplayId: Int,
    mediaState: MediaState,
    isMapActive: Boolean,
    onHomeClick: () -> Unit,
    onBackClick: () -> Unit,
    onMapClick: () -> Unit,
    onPlayPause: () -> Unit,
    onNextTrack: () -> Unit,
    onPreviousTrack: () -> Unit,
    onRequestNotificationAccess: () -> Unit,
    selectedTab: Int? = null,
    onSelectTab: ((Int) -> Unit)? = null
) {
    val context = LocalContext.current
    val colorScheme = MaterialTheme.colorScheme
    val vw = MaterialTheme.vwColors

    var currentTime by remember { mutableStateOf("12:00") }
    LaunchedEffect(Unit) {
        val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        while (true) {
            currentTime = fmt.format(Date())
            delay(10_000L)
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(1.dp, colorScheme.outline)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = currentTime,
                        style = MaterialTheme.typography.headlineMedium.tabular().copy(
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = colorScheme.onSurface
                    )
                    Surface(
                        color = colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(6.dp),
                        border = BorderStroke(1.dp, colorScheme.outline)
                    ) {
                        Text(
                            text = if (virtualDisplayId != Display.DEFAULT_DISPLAY) {
                                "JETTA Connect • VD #$virtualDisplayId"
                            } else {
                                "JETTA Connect"
                            },
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.7.sp
                            ),
                            color = colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                        )
                    }
                }

                IconButton(
                    onClick = {
                        if (vw.isDark) {
                            ThemePreferences.setCockpitTheme(CockpitTheme.VW_DAYLIGHT, context)
                            ThemePreferences.setThemeMode(ThemeMode.LIGHT, context)
                        } else {
                            ThemePreferences.setCockpitTheme(CockpitTheme.VW_DARK_COCKPIT, context)
                            ThemePreferences.setThemeMode(ThemeMode.DARK, context)
                        }
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(colorScheme.surfaceVariant)
                        .border(1.dp, colorScheme.outline, RoundedCornerShape(10.dp))
                        .testTag("compact_theme_toggle_button")
                ) {
                    Icon(
                        imageVector = if (vw.isDark) CockpitIcons.LightMode else CockpitIcons.DarkMode,
                        contentDescription = "Сменить тему День/Ночь",
                        tint = colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                VwDockNavKey(
                    label = "Домой",
                    icon = CockpitIcons.Home,
                    active = !isMapActive,
                    testTag = "dock_home_button",
                    onClick = onHomeClick,
                    compact = true,
                    modifier = Modifier.weight(1f)
                )
                VwDockNavKey(
                    label = "Назад",
                    icon = CockpitIcons.ArrowBack,
                    active = false,
                    testTag = "dock_back_button",
                    onClick = onBackClick,
                    compact = true,
                    modifier = Modifier.weight(1f)
                )
                VwDockNavKey(
                    label = "Карта",
                    icon = CockpitIcons.Map,
                    active = isMapActive,
                    testTag = "dock_map_button",
                    onClick = onMapClick,
                    compact = true,
                    modifier = Modifier.weight(1f)
                )
            }

            if (onSelectTab != null && selectedTab != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("compact_dock_section_tabs"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 42.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .clickable { onSelectTab(0) }
                            .testTag("nav_app_launcher"),
                        color = if (selectedTab == 0) colorScheme.primaryContainer else colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(9.dp),
                        border = BorderStroke(
                            1.dp,
                            if (selectedTab == 0) colorScheme.primary else colorScheme.outline
                        )
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = "Лаунчер",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.SansSerif,
                                    fontWeight = if (selectedTab == 0) FontWeight.SemiBold else FontWeight.Medium
                                ),
                                color = if (selectedTab == 0) colorScheme.onPrimaryContainer else colorScheme.onSurface,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    Surface(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .clickable { onSelectTab(2) }
                            .testTag("nav_settings"),
                        color = if (selectedTab == 2) colorScheme.primaryContainer else colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(9.dp),
                        border = BorderStroke(
                            1.dp,
                            if (selectedTab == 2) colorScheme.primary else colorScheme.outline
                        )
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Settings,
                                contentDescription = "Настройки",
                                tint = if (selectedTab == 2) colorScheme.primary else colorScheme.onSurface,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                }
            }

            VwCompactMediaPlayerWidget(
                mediaState = mediaState,
                onPlayPause = onPlayPause,
                onNextTrack = onNextTrack,
                onPreviousTrack = onPreviousTrack,
                onRequestNotificationAccess = onRequestNotificationAccess,
                showGrantAccessCta = !mediaState.hasNotificationAccess
            )
        }
    }
}

@Composable
private fun InstalledAppsGridPanel(
    apps: List<InstalledAppInfo>,
    allApps: List<InstalledAppInfo>,
    totalAppCount: Int,
    selectedFilter: Int,
    autoCustomization: AutoTabCustomization,
    splitScenarios: List<SplitScreenPair>,
    activeScenarioId: String?,
    mediaState: MediaState,
    runtimeState: BridgeRuntimeState,
    isWideScreen: Boolean,
    onSelectFilter: (Int) -> Unit,
    onRefreshApps: () -> Unit,
    onLaunchApp: (InstalledAppInfo) -> Unit,
    onQuickLaunchNavigator: () -> Unit,
    onPlayPause: () -> Unit,
    onNextTrack: () -> Unit,
    onToggleAutoApp: (InstalledAppInfo) -> Unit,
    onResetAutoApps: () -> Unit,
    onLaunchScenario: (SplitScreenPair) -> Unit,
    onAddScenario: (String, String, String, String, String) -> Unit,
    onRenameScenario: (String, String) -> Unit,
    onDeleteScenario: (String) -> Unit,
    onRestoreDefaultScenarios: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val vw = MaterialTheme.vwColors
    var showAddScenarioDialog by remember { mutableStateOf(false) }
    var renameTargetScenario by remember { mutableStateOf<SplitScreenPair?>(null) }
    var showManageAutoAppsDialog by remember { mutableStateOf(false) }
    val isAutoTabSelected = selectedFilter == LauncherFilterPreferences.FILTER_AUTO

    Card(
        modifier = modifier.fillMaxSize(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(1.dp, colorScheme.outline)
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val isComfortHuScale = isWideScreen && maxHeight >= 520.dp && maxWidth >= 480.dp
            val isCompactHuScale = isWideScreen && !isComfortHuScale && maxHeight >= 430.dp && maxWidth >= 420.dp
            val gridColumns = when {
                maxWidth >= 980.dp -> 6
                isComfortHuScale && maxWidth >= 660.dp -> 5
                isComfortHuScale -> 4
                isCompactHuScale -> 4
                maxWidth >= 360.dp -> 4
                else -> 3
            }
            val tileHeight = when {
                isComfortHuScale -> 92.dp
                isCompactHuScale -> 80.dp
                else -> 68.dp
            }
            val tileIconSize = when {
                isComfortHuScale -> 42.dp
                isCompactHuScale -> 36.dp
                else -> 30.dp
            }
            val tileFontSp = when {
                isComfortHuScale -> 12.5f
                isCompactHuScale -> 11.5f
                else -> 11f
            }
            val gridGap = if (isComfortHuScale) 8.dp else if (isCompactHuScale) 7.dp else 6.dp
            val actionSquareSize = if (isComfortHuScale) 38.dp else 34.dp
            val scenarioChipMinHeight = if (isComfortHuScale) 44.dp else 40.dp

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(
                        horizontal = if (isComfortHuScale) 12.dp else 10.dp,
                        vertical = if (isComfortHuScale) 10.dp else 8.dp
                    ),
                verticalArrangement = Arrangement.spacedBy(if (isComfortHuScale) 8.dp else 6.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(if (isComfortHuScale) 7.dp else 5.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "JETTA Connect",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontSize = if (isComfortHuScale) 17.sp else 15.sp
                            ),
                            color = colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("launcher_panel_title")
                        )

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(if (isComfortHuScale) 6.dp else 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FilterTabChip(
                                label = "Авто",
                                selected = isAutoTabSelected,
                                largeScale = isComfortHuScale,
                                testTag = "filter_auto_apps_chip",
                                onClick = { onSelectFilter(LauncherFilterPreferences.FILTER_AUTO) }
                            )
                            if (isAutoTabSelected) {
                                Surface(
                                    modifier = Modifier
                                        .size(actionSquareSize)
                                        .clip(RoundedCornerShape(9.dp))
                                        .clickable { showManageAutoAppsDialog = true }
                                        .testTag("manage_auto_apps_button"),
                                    color = colorScheme.primaryContainer.copy(alpha = 0.65f),
                                    shape = RoundedCornerShape(9.dp),
                                    border = BorderStroke(1.dp, colorScheme.primary.copy(alpha = 0.55f))
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.Default.Add,
                                            contentDescription = "Добавить приложения во вкладку Авто",
                                            tint = colorScheme.primary,
                                            modifier = Modifier.size(if (isComfortHuScale) 19.dp else 16.dp)
                                        )
                                    }
                                }
                            }
                            FilterTabChip(
                                label = "Все (${com.example.ui.theme.formatThousands(totalAppCount)})",
                                selected = selectedFilter == LauncherFilterPreferences.FILTER_ALL,
                                largeScale = isComfortHuScale,
                                testTag = "filter_all_apps_chip",
                                onClick = { onSelectFilter(LauncherFilterPreferences.FILTER_ALL) }
                            )
                            Surface(
                                modifier = Modifier
                                    .size(actionSquareSize)
                                    .clip(RoundedCornerShape(9.dp))
                                    .clickable(onClick = onRefreshApps)
                                    .testTag("refresh_apps_button"),
                                color = colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(9.dp),
                                border = BorderStroke(1.dp, colorScheme.outline)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.Refresh,
                                        contentDescription = "Обновить список приложений",
                                        tint = vw.accentBlue,
                                        modifier = Modifier.size(if (isComfortHuScale) 19.dp else 16.dp)
                                    )
                                }
                            }
                        }
                    }

                    // Split-screen scenarios menu with pinned '+' button (reliably opens picker & refreshes if needed)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("cockpit_scenarios_menu_row"),
                        horizontalArrangement = Arrangement.spacedBy(if (isComfortHuScale) 8.dp else 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            modifier = Modifier
                                .widthIn(min = 48.dp)
                                .heightIn(min = scenarioChipMinHeight)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    if (allApps.isEmpty()) {
                                        onRefreshApps()
                                    }
                                    showAddScenarioDialog = true
                                }
                                .testTag("add_scenario_button"),
                            color = colorScheme.primaryContainer.copy(alpha = 0.7f),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, colorScheme.primary.copy(alpha = 0.6f))
                        ) {
                            Box(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Add,
                                    contentDescription = "Добавить разделение экрана",
                                    tint = colorScheme.primary,
                                    modifier = Modifier.size(if (isComfortHuScale) 20.dp else 18.dp)
                                )
                            }
                        }

                        if (splitScenarios.isEmpty()) {
                            Surface(
                                modifier = Modifier
                                    .heightIn(min = scenarioChipMinHeight)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { onRestoreDefaultScenarios() }
                                    .testTag("restore_default_scenarios_btn"),
                                color = colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, colorScheme.outline)
                            ) {
                                Text(
                                    text = "Восстановить пары (2ГИС, Навигатор)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = vw.accentBlue,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                                )
                            }
                        } else {
                            LazyRow(
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("cockpit_scenarios_bar"),
                                horizontalArrangement = Arrangement.spacedBy(if (isComfortHuScale) 8.dp else 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                lazyItems(
                                    items = splitScenarios,
                                    key = { it.id }
                                ) { scenario ->
                                    val isCurrentPair = activeScenarioId == scenario.id
                                    Surface(
                                        modifier = Modifier
                                            .heightIn(min = scenarioChipMinHeight)
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable { onLaunchScenario(scenario) }
                                            .testTag("scenario_chip_${scenario.id}"),
                                        color = if (isCurrentPair) colorScheme.primaryContainer.copy(alpha = 0.55f) else colorScheme.surfaceVariant,
                                        shape = RoundedCornerShape(10.dp),
                                        border = BorderStroke(
                                            1.dp,
                                            if (isCurrentPair) colorScheme.primary else colorScheme.outline
                                        )
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(
                                                horizontal = if (isComfortHuScale) 10.dp else 8.dp,
                                                vertical = if (isComfortHuScale) 7.dp else 6.dp
                                            ),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.PlayArrow,
                                                contentDescription = null,
                                                tint = if (isCurrentPair) colorScheme.primary else vw.accentBlue,
                                                modifier = Modifier.size(if (isComfortHuScale) 15.dp else 14.dp)
                                            )
                                            Text(
                                                text = scenario.name,
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontFamily = FontFamily.SansSerif,
                                                    fontSize = if (isComfortHuScale) 12.5.sp else 11.5.sp,
                                                    fontWeight = FontWeight.SemiBold
                                                ),
                                                color = if (isCurrentPair) colorScheme.onPrimaryContainer else colorScheme.onSurface,
                                                maxLines = 1
                                            )
                                            Icon(
                                                imageVector = Icons.Default.Edit,
                                                contentDescription = "Переименовать пару ${scenario.name}",
                                                tint = colorScheme.onSurfaceVariant,
                                                modifier = Modifier
                                                    .size(if (isComfortHuScale) 17.dp else 15.dp)
                                                    .clip(CircleShape)
                                                    .clickable { renameTargetScenario = scenario }
                                                    .testTag("rename_scenario_${scenario.id}")
                                            )
                                            Icon(
                                                imageVector = Icons.Default.Close,
                                                contentDescription = "Удалить пару ${scenario.name}",
                                                tint = colorScheme.onSurfaceVariant,
                                                modifier = Modifier
                                                    .size(if (isComfortHuScale) 17.dp else 15.dp)
                                                    .clip(CircleShape)
                                                    .clickable { onDeleteScenario(scenario.id) }
                                                    .testTag("delete_scenario_${scenario.id}")
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // VW-style compact telemetry, ambient music, navigator quick-start & stream status widgets
                    VwCockpitDashboardWidgets(
                        mediaState = mediaState,
                        runtimeState = runtimeState,
                        compact = !isComfortHuScale,
                        onQuickLaunchNavigator = onQuickLaunchNavigator,
                        onPlayPause = onPlayPause,
                        onNextTrack = onNextTrack
                    )

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp)
                            .background(
                                Brush.horizontalGradient(
                                    colors = listOf(
                                        vw.accentBlue,
                                        vw.accentBlue.copy(alpha = 0.45f),
                                        colorScheme.outline.copy(alpha = 0.25f)
                                    )
                                )
                            )
                    )
                }

                if (allApps.isEmpty() && !isAutoTabSelected) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = CockpitIcons.AppsGrid,
                                contentDescription = "Загрузка приложений",
                                tint = vw.accentBlue,
                                modifier = Modifier.size(36.dp)
                            )
                            Text(
                                text = "Загрузка приложений смартфона...",
                                style = MaterialTheme.typography.bodyMedium,
                                color = colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(gridColumns),
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .testTag("installed_apps_grid"),
                        contentPadding = PaddingValues(1.dp),
                        horizontalArrangement = Arrangement.spacedBy(gridGap),
                        verticalArrangement = Arrangement.spacedBy(gridGap)
                    ) {
                        items(
                            items = apps,
                            key = { "${it.packageName}/${it.activityName}" }
                        ) { app ->
                            AppLauncherTile(
                                app = app,
                                tileHeight = tileHeight,
                                iconSize = tileIconSize,
                                fontSizeSp = tileFontSp,
                                onClick = { onLaunchApp(app) }
                            )
                        }

                        if (isAutoTabSelected) {
                            item(key = "add_auto_app_tile") {
                                AddAutoAppGridTile(
                                    tileHeight = tileHeight,
                                    iconSize = tileIconSize,
                                    fontSizeSp = tileFontSp,
                                    onClick = { showManageAutoAppsDialog = true }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showManageAutoAppsDialog) {
        ManageAutoAppsDialog(
            installedApps = allApps,
            customization = autoCustomization,
            onToggleApp = onToggleAutoApp,
            onResetDefaults = onResetAutoApps,
            onDismiss = { showManageAutoAppsDialog = false }
        )
    }

    if (showAddScenarioDialog) {
        CreateSplitScenarioDialog(
            installedApps = allApps.ifEmpty { apps },
            onRefreshApps = onRefreshApps,
            onDismiss = { showAddScenarioDialog = false },
            onSave = { name, pPkg, pLabel, sPkg, sLabel ->
                onAddScenario(name, pPkg, pLabel, sPkg, sLabel)
                showAddScenarioDialog = false
            }
        )
    }

    renameTargetScenario?.let { target ->
        RenameSplitScenarioDialog(
            pair = target,
            onDismiss = { renameTargetScenario = null },
            onConfirm = { newName ->
                onRenameScenario(target.id, newName)
                renameTargetScenario = null
            }
        )
    }
}

@Composable
private fun AddAutoAppGridTile(
    tileHeight: Dp = 92.dp,
    iconSize: Dp = 42.dp,
    fontSizeSp: Float = 12.5f,
    onClick: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height(tileHeight)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .testTag("add_auto_app_tile"),
        color = colorScheme.primaryContainer.copy(alpha = 0.45f),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, colorScheme.primary.copy(alpha = 0.55f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 6.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                modifier = Modifier
                    .size(iconSize)
                    .clip(RoundedCornerShape(10.dp))
                    .background(colorScheme.primary.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = "Добавить приложение во вкладку Авто",
                    tint = colorScheme.primary,
                    modifier = Modifier.size((iconSize.value * 0.58f).dp)
                )
            }
            Spacer(modifier = Modifier.height(5.dp))
            Text(
                text = "Добавить",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.SansSerif,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = fontSizeSp.sp,
                    lineHeight = (fontSizeSp + 2f).sp
                ),
                color = colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun ManageAutoAppsDialog(
    installedApps: List<InstalledAppInfo>,
    customization: AutoTabCustomization,
    onToggleApp: (InstalledAppInfo) -> Unit,
    onResetDefaults: () -> Unit,
    onDismiss: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    var searchQuery by remember { mutableStateOf("") }

    // Keep ordering stable during a dialog session so toggling an item doesn't make rows jump
    val orderedApps = remember(installedApps) {
        val initialCustomization = LauncherFilterPreferences.autoAppsCustomization.value
        installedApps.sortedWith(
            compareByDescending<InstalledAppInfo> {
                LauncherFilterPreferences.isIncludedInAutoTab(it, initialCustomization)
            }.thenBy { it.label.lowercase(Locale.getDefault()) }
        )
    }

    val filtered = remember(orderedApps, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) orderedApps
        else orderedApps.filter {
            it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q)
        }
    }
    val selectedCount = remember(installedApps, customization) {
        installedApps.count { LauncherFilterPreferences.isIncludedInAutoTab(it, customization) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("auto_apps_picker_dialog"),
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Приложения во вкладке «Авто»",
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    text = "Выбрано: $selectedCount из ${installedApps.size}",
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onSurfaceVariant
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Поиск приложения…") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Default.Close, contentDescription = "Очистить поиск")
                            }
                        }
                    },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("auto_apps_search_input")
                )

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 180.dp, max = 260.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    lazyItems(
                        items = filtered,
                        key = { "${it.packageName}/${it.activityName}" }
                    ) { app ->
                        val included = LauncherFilterPreferences.isIncludedInAutoTab(app, customization)
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onToggleApp(app) }
                                .testTag("auto_app_toggle_${app.packageName}"),
                            color = if (included) {
                                colorScheme.primaryContainer.copy(alpha = 0.5f)
                            } else {
                                colorScheme.surface
                            },
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(
                                1.dp,
                                if (included) colorScheme.primary.copy(alpha = 0.6f)
                                else colorScheme.outline.copy(alpha = 0.5f)
                            )
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (app.iconBitmap != null) {
                                    Image(
                                        bitmap = app.iconBitmap,
                                        contentDescription = app.label,
                                        modifier = Modifier
                                            .size(26.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                    )
                                } else {
                                    Icon(
                                        imageVector = CockpitIcons.AppsGrid,
                                        contentDescription = app.label,
                                        tint = colorScheme.primary,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = app.label,
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontWeight = FontWeight.SemiBold
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = app.packageName,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Surface(
                                    color = if (included) colorScheme.primary else colorScheme.surfaceVariant,
                                    shape = RoundedCornerShape(7.dp)
                                ) {
                                    Icon(
                                        imageVector = if (included) Icons.Default.Check else Icons.Default.Add,
                                        contentDescription = if (included) "Добавлено в Авто" else "Добавить в Авто",
                                        tint = if (included) colorScheme.onPrimary else colorScheme.onSurfaceVariant,
                                        modifier = Modifier
                                            .padding(6.dp)
                                            .size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                modifier = Modifier.testTag("auto_apps_done_btn")
            ) {
                Text("Готово")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onResetDefaults,
                modifier = Modifier.testTag("auto_apps_reset_btn")
            ) {
                Text("Сброс")
            }
        }
    )
}

@Composable
private fun CreateSplitScenarioDialog(
    installedApps: List<InstalledAppInfo>,
    onRefreshApps: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (String, String, String, String, String) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    var searchQuery by remember { mutableStateOf("") }
    var customPairName by remember { mutableStateOf("") }
    var editingSlot by remember { mutableIntStateOf(1) }

    LaunchedEffect(Unit) {
        if (installedApps.isEmpty()) {
            onRefreshApps()
        }
    }

    val initialFirst = remember(installedApps) {
        installedApps.firstOrNull { it.packageName == SplitScreenPairPreferences.PKG_2GIS }
            ?: installedApps.firstOrNull { it.packageName == SplitScreenPairPreferences.PKG_YANDEX_MAPS }
            ?: installedApps.firstOrNull()
    }
    val initialSecond = remember(installedApps, initialFirst) {
        installedApps.firstOrNull {
            it.packageName == SplitScreenPairPreferences.PKG_YANDEX_MUSIC &&
                it.packageName != initialFirst?.packageName
        } ?: installedApps.firstOrNull { it.packageName != initialFirst?.packageName }
    }
    var firstPkg by remember {
        mutableStateOf(initialFirst?.packageName ?: SplitScreenPairPreferences.PKG_2GIS)
    }
    var firstLabel by remember {
        mutableStateOf(initialFirst?.label ?: "2ГИС")
    }
    var secondPkg by remember {
        mutableStateOf(
            initialSecond?.packageName ?: SplitScreenPairPreferences.SLOT_APP_MEDIA
        )
    }
    var secondLabel by remember {
        mutableStateOf(
            initialSecond?.label ?: "Медиа"
        )
    }

    val filtered = remember(installedApps, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) installedApps
        else installedApps.filter {
            it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("create_split_scenario_dialog"),
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Выбор пары для разделения экрана",
                    style = MaterialTheme.typography.titleMedium
                )
                val summary = when {
                    firstPkg.isBlank() && secondPkg.isBlank() -> "Выберите приложения"
                    firstPkg.isBlank() -> "Кокпит + $secondLabel"
                    secondPkg.isBlank() -> "$firstLabel (1 окно)"
                    else -> "$firstLabel + $secondLabel"
                }
                Text(
                    text = "Пара: $summary",
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = customPairName,
                    onValueChange = { customPairName = it },
                    placeholder = { Text("Название пары (необязательно)") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("scenario_name_input")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { editingSlot = 1 }
                            .testTag("scenario_slot_1_btn"),
                        color = if (editingSlot == 1) colorScheme.primaryContainer else colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, if (editingSlot == 1) colorScheme.primary else colorScheme.outline)
                    ) {
                        Column(modifier = Modifier.padding(8.dp)) {
                            Text("Окно 1 (левое)", style = MaterialTheme.typography.labelSmall, color = colorScheme.onSurfaceVariant)
                            Text(
                                text = firstLabel.ifBlank { "Кокпит" },
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { editingSlot = 2 }
                            .testTag("scenario_slot_2_btn"),
                        color = if (editingSlot == 2) colorScheme.primaryContainer else colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, if (editingSlot == 2) colorScheme.primary else colorScheme.outline)
                    ) {
                        Column(modifier = Modifier.padding(8.dp)) {
                            Text("Окно 2 (правое)", style = MaterialTheme.typography.labelSmall, color = colorScheme.onSurfaceVariant)
                            Text(
                                text = if (secondPkg.isBlank()) "Только 1 окно" else secondLabel,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Поиск приложения…") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("scenario_app_search_input")
                )

                val currentSlotPkg = if (editingSlot == 1) firstPkg else secondPkg
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(210.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    item(key = "slot_media_option") {
                        val isMediaSelected = currentSlotPkg == SplitScreenPairPreferences.SLOT_APP_MEDIA
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    if (editingSlot == 1) {
                                        firstPkg = SplitScreenPairPreferences.SLOT_APP_MEDIA
                                        firstLabel = "Медиа"
                                    } else {
                                        secondPkg = SplitScreenPairPreferences.SLOT_APP_MEDIA
                                        secondLabel = "Медиа"
                                    }
                                }
                                .testTag("scenario_picker_media_option"),
                            color = if (isMediaSelected) {
                                colorScheme.primaryContainer.copy(alpha = 0.55f)
                            } else {
                                colorScheme.surfaceVariant
                            },
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(
                                1.dp,
                                if (isMediaSelected) colorScheme.primary else colorScheme.outline.copy(alpha = 0.4f)
                            )
                        ) {
                            Text(
                                text = "Медиаплеер Кокпита (встроенный плеер VW)",
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp)
                            )
                        }
                    }

                    item(key = "slot_none_option") {
                        val isNoneSelected = currentSlotPkg.isBlank()
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    if (editingSlot == 1) {
                                        firstPkg = ""
                                        firstLabel = "Кокпит"
                                    } else {
                                        secondPkg = ""
                                        secondLabel = "Только 1 окно"
                                    }
                                },
                            color = if (isNoneSelected) {
                                colorScheme.primaryContainer.copy(alpha = 0.55f)
                            } else {
                                colorScheme.surfaceVariant
                            },
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(
                                1.dp,
                                if (isNoneSelected) colorScheme.primary else colorScheme.outline.copy(alpha = 0.4f)
                            )
                        ) {
                            Text(
                                text = if (editingSlot == 1) "Кокпит JETTA Connect (по умолчанию)" else "Только 1 окно (без второго приложения)",
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp)
                            )
                        }
                    }

                    lazyItems(
                        items = filtered,
                        key = { "${it.packageName}/${it.activityName}" }
                    ) { app ->
                        val isSlotSelected = currentSlotPkg == app.packageName
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    if (editingSlot == 1) {
                                        firstPkg = app.packageName
                                        firstLabel = app.label
                                    } else {
                                        secondPkg = app.packageName
                                        secondLabel = app.label
                                    }
                                }
                                .testTag("scenario_picker_app_${app.packageName}"),
                            color = if (isSlotSelected) {
                                colorScheme.primaryContainer.copy(alpha = 0.55f)
                            } else {
                                colorScheme.surface
                            },
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(
                                1.dp,
                                if (isSlotSelected) colorScheme.primary else colorScheme.outline.copy(alpha = 0.5f)
                            )
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (app.iconBitmap != null) {
                                    Image(
                                        bitmap = app.iconBitmap,
                                        contentDescription = app.label,
                                        modifier = Modifier
                                            .size(24.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = app.label,
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = app.packageName,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (isSlotSelected) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = "Выбрано",
                                        tint = colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = firstPkg.isNotBlank() || secondPkg.isNotBlank(),
                onClick = {
                    val autoName = when {
                        customPairName.trim().isNotEmpty() -> customPairName.trim()
                        firstPkg.isBlank() -> "Кокпит + $secondLabel"
                        secondPkg.isBlank() -> firstLabel
                        else -> "$firstLabel + $secondLabel"
                    }
                    onSave(autoName, firstPkg, firstLabel, secondPkg, secondLabel)
                },
                modifier = Modifier.testTag("scenario_save_confirm_btn")
            ) {
                Text("Сохранить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Отмена")
            }
        }
    )
}

@Composable
private fun RenameSplitScenarioDialog(
    pair: SplitScreenPair,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var pairName by remember(pair.id) { mutableStateOf(pair.name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("rename_split_scenario_dialog"),
        title = {
            Text(
                text = "Переименовать пару",
                style = MaterialTheme.typography.titleMedium
            )
        },
        text = {
            OutlinedTextField(
                value = pairName,
                onValueChange = { pairName = it },
                placeholder = { Text("Введите название пары…") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("rename_scenario_input")
            )
        },
        confirmButton = {
            Button(
                enabled = pairName.trim().isNotEmpty(),
                onClick = { onConfirm(pairName.trim()) },
                modifier = Modifier.testTag("rename_scenario_confirm_btn")
            ) {
                Text("Сохранить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Отмена")
            }
        }
    )
}

@Composable
private fun VwCockpitDashboardWidgets(
    mediaState: MediaState,
    runtimeState: BridgeRuntimeState,
    compact: Boolean,
    onQuickLaunchNavigator: () -> Unit,
    onPlayPause: () -> Unit,
    onNextTrack: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val vw = MaterialTheme.vwColors
    val cardHeight = if (compact) 58.dp else 64.dp
    val projStats = runtimeState.projectionStats
    val w = projStats.width.takeIf { it > 0 } ?: runtimeState.configuredWidth
    val h = projStats.height.takeIf { it > 0 } ?: runtimeState.configuredHeight
    val fps = projStats.fps.takeIf { it > 0 } ?: 30
    val bitrateKbps = (runtimeState.configuredBitrateBps / 1_000).coerceAtLeast(800)
    val isUsbConnected = runtimeState.transportState is UsbTransportState.Connected

    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("vw_cockpit_widgets_row"),
        horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 1. Бортовой компьютер / МФА
        item(key = "widget_mfa") {
            Surface(
                modifier = Modifier
                    .widthIn(min = 148.dp, max = 186.dp)
                    .height(cardHeight)
                    .testTag("vw_widget_mfa"),
                color = colorScheme.surfaceVariant,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, colorScheme.outline)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "МФА • ПОТОК",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.5.sp
                        ),
                        color = vw.mfaNumberAccent,
                        maxLines = 1
                    )
                    Text(
                        text = formatNumberWithMutedZeros(
                            text = "${formatDimensionsWithThousands(w, h)} • ${formatThousands(fps)} fps",
                            normalColor = colorScheme.onSurface,
                            mutedZeroColor = vw.mutedZeroColor
                        ),
                        style = MaterialTheme.typography.labelMedium.tabular().copy(
                            fontWeight = FontWeight.SemiBold,
                            fontSize = if (compact) 11.5.sp else 12.5.sp
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // 2. Медиаплеер со спокойной светомузыкой
        item(key = "widget_media") {
            Surface(
                modifier = Modifier
                    .widthIn(min = 185.dp, max = 230.dp)
                    .height(cardHeight)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = onPlayPause)
                    .testTag("vw_widget_media"),
                color = colorScheme.surfaceVariant,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, colorScheme.outline)
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    VwAmbientMusicBar(
                        isPlaying = mediaState.isPlaying,
                        modifier = Modifier.fillMaxWidth(),
                        height = 2.5.dp
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = mediaState.title,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 11.5.sp
                                ),
                                color = colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = mediaState.artist,
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                color = colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(
                            onClick = onNextTrack,
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                imageVector = CockpitIcons.SkipNext,
                                contentDescription = "Следующий трек",
                                tint = vw.accentBlue,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }

        // 3. Быстрый запуск Яндекс Навигатора
        item(key = "widget_navigator") {
            Surface(
                modifier = Modifier
                    .widthIn(min = 148.dp, max = 184.dp)
                    .height(cardHeight)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = onQuickLaunchNavigator)
                    .testTag("vw_widget_navigator"),
                color = colorScheme.primaryContainer.copy(alpha = 0.55f),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, colorScheme.primary.copy(alpha = 0.55f))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = CockpitIcons.Map,
                        contentDescription = "Яндекс Навигатор",
                        tint = colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(
                            text = "Навигатор",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 12.sp
                            ),
                            color = colorScheme.onSurface,
                            maxLines = 1
                        )
                        Text(
                            text = "Быстрый старт",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                            color = colorScheme.primary,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        // 4. Статус подключения и потока
        item(key = "widget_connection") {
            Surface(
                modifier = Modifier
                    .widthIn(min = 152.dp, max = 196.dp)
                    .height(cardHeight)
                    .testTag("vw_widget_connection"),
                color = colorScheme.surfaceVariant,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, colorScheme.outline)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(if (isUsbConnected) vw.statusActiveDot else vw.accentBlue)
                        )
                        Text(
                            text = if (isUsbConnected) "USB АКТИВЕН" else "ОЖИДАНИЕ USB",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            ),
                            color = if (isUsbConnected) vw.statusActiveDot else vw.accentBlue,
                            maxLines = 1
                        )
                    }
                    val videoFrames = runtimeState.channelFrameCounts[com.example.protocol.carlife.CarLifeChannel.VIDEO] ?: 0L
                    Text(
                        text = formatNumberWithMutedZeros(
                            text = "${formatThousands(bitrateKbps)} кбит/с • ${formatThousands(videoFrames)} к.",
                            normalColor = colorScheme.onSurface,
                            mutedZeroColor = vw.mutedZeroColor
                        ),
                        style = MaterialTheme.typography.labelSmall.tabular().copy(fontSize = 11.sp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun SplitScreenWorkspacePane(
    pair: SplitScreenPair,
    mediaState: MediaState,
    installedApps: List<InstalledAppInfo>,
    isShizukuMode: Boolean,
    virtualDisplayId: Int,
    onPlayPause: () -> Unit,
    onNextTrack: () -> Unit,
    onPreviousTrack: () -> Unit,
    onRequestNotificationAccess: () -> Unit,
    onToggleRatio: () -> Unit,
    onSwapSides: () -> Unit,
    onCloseToGrid: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme

    val primaryWeight = pair.primaryFraction.coerceIn(0.35f, 0.70f)
    val secondaryWeight = (1f - primaryWeight).coerceAtLeast(0.25f)
    val ratioLabel = if (primaryWeight > 0.54f) "60/40" else "50/50"

    Card(
        modifier = modifier
            .fillMaxSize()
            .testTag("split_screen_workspace_pane"),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = colorScheme.surface),
        border = BorderStroke(1.dp, colorScheme.outline)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Раздельный экран: ${pair.name}",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = onToggleRatio,
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier
                            .heightIn(min = 44.dp)
                            .testTag("split_toggle_ratio_btn")
                    ) {
                        Text(ratioLabel, style = MaterialTheme.typography.labelMedium)
                    }
                    OutlinedButton(
                        onClick = onSwapSides,
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier
                            .heightIn(min = 44.dp)
                            .testTag("split_swap_sides_btn")
                    ) {
                        Text("⇄", style = MaterialTheme.typography.labelMedium)
                    }
                    IconButton(
                        onClick = onCloseToGrid,
                        modifier = Modifier
                            .size(44.dp)
                            .testTag("split_close_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Закрыть раздельный экран",
                            tint = colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SplitSlotContentCard(
                    packageName = pair.primaryPackage,
                    label = pair.primaryLabel,
                    mediaState = mediaState,
                    installedApps = installedApps,
                    isShizukuMode = isShizukuMode,
                    virtualDisplayId = virtualDisplayId,
                    onPlayPause = onPlayPause,
                    onNextTrack = onNextTrack,
                    onPreviousTrack = onPreviousTrack,
                    onRequestNotificationAccess = onRequestNotificationAccess,
                    modifier = Modifier
                        .weight(primaryWeight)
                        .fillMaxHeight()
                )
                if (pair.secondaryPackage.isNotBlank()) {
                    SplitSlotContentCard(
                        packageName = pair.secondaryPackage,
                        label = pair.secondaryLabel,
                        mediaState = mediaState,
                        installedApps = installedApps,
                        isShizukuMode = isShizukuMode,
                        virtualDisplayId = virtualDisplayId,
                        onPlayPause = onPlayPause,
                        onNextTrack = onNextTrack,
                        onPreviousTrack = onPreviousTrack,
                        onRequestNotificationAccess = onRequestNotificationAccess,
                        modifier = Modifier
                            .weight(secondaryWeight)
                            .fillMaxHeight()
                    )
                }
            }
        }
    }
}

@Composable
private fun SplitSlotContentCard(
    packageName: String,
    label: String,
    mediaState: MediaState,
    installedApps: List<InstalledAppInfo>,
    isShizukuMode: Boolean,
    virtualDisplayId: Int,
    onPlayPause: () -> Unit,
    onNextTrack: () -> Unit,
    onPreviousTrack: () -> Unit,
    onRequestNotificationAccess: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val colorScheme = MaterialTheme.colorScheme
    val vw = MaterialTheme.vwColors

    when {
        packageName == SplitScreenPairPreferences.SLOT_APP_MEDIA -> {
            Surface(
                modifier = modifier,
                shape = RoundedCornerShape(12.dp),
                color = colorScheme.surfaceVariant.copy(alpha = 0.7f),
                border = BorderStroke(1.dp, colorScheme.outline)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = mediaState.playerAppTitle.ifBlank { "Медиаплеер" },
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = vw.accentBlue,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    VwCompactMediaPlayerWidget(
                        mediaState = mediaState,
                        onPlayPause = onPlayPause,
                        onNextTrack = onNextTrack,
                        onPreviousTrack = onPreviousTrack,
                        onRequestNotificationAccess = onRequestNotificationAccess,
                        showGrantAccessCta = !mediaState.hasNotificationAccess
                    )
                    Text(
                        text = if (mediaState.isPlaying) "Воспроизведение активно" else "Готово к управлению треками",
                        style = MaterialTheme.typography.labelSmall,
                        color = colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        else -> {
            val matchedApp = installedApps.firstOrNull { it.packageName == packageName }
            Surface(
                modifier = modifier,
                shape = RoundedCornerShape(12.dp),
                color = colorScheme.surfaceVariant.copy(alpha = 0.65f),
                border = BorderStroke(1.dp, colorScheme.outline)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    if (matchedApp?.iconBitmap != null) {
                        Image(
                            bitmap = matchedApp.iconBitmap,
                            contentDescription = matchedApp.label,
                            modifier = Modifier
                                .size(52.dp)
                                .clip(RoundedCornerShape(12.dp))
                        )
                    } else {
                        Icon(
                            imageVector = CockpitIcons.AppsGrid,
                            contentDescription = label,
                            tint = vw.accentBlue,
                            modifier = Modifier.size(44.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = matchedApp?.label ?: label,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = colorScheme.onSurface,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = if (isShizukuMode) {
                            "Область Shizuku на VirtualDisplay #$virtualDisplayId"
                        } else {
                            "Запуск без перекрытия боковой панели"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Button(
                        onClick = {
                            val appToLaunch = matchedApp ?: InstalledAppInfo(
                                label = label,
                                packageName = packageName,
                                activityName = "",
                                iconBitmap = null
                            )
                            CarLifeLauncherRepository.launchAppOnVirtualDisplay(
                                context = context,
                                app = appToLaunch,
                                targetDisplayId = virtualDisplayId
                            )
                        },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.testTag("split_launch_slot_$packageName")
                    ) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.size(6.dp))
                        Text("Открыть ${matchedApp?.label ?: label}")
                    }
                }
            }
        }
    }
}

@Composable
private fun FilterTabChip(
    label: String,
    selected: Boolean,
    largeScale: Boolean = false,
    testTag: String,
    onClick: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier
            .heightIn(min = if (largeScale) 38.dp else 34.dp)
            .clip(RoundedCornerShape(9.dp))
            .clickable(onClick = onClick)
            .testTag(testTag),
        color = if (selected) colorScheme.primary else colorScheme.surfaceVariant,
        shape = RoundedCornerShape(9.dp),
        border = BorderStroke(1.dp, if (selected) colorScheme.primary else colorScheme.outline)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.tabular().copy(
                    fontFamily = FontFamily.SansSerif,
                    fontSize = if (largeScale) 12.5.sp else 11.5.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                ),
                color = if (selected) colorScheme.onPrimary else colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(
                    horizontal = if (largeScale) 12.dp else 9.dp,
                    vertical = if (largeScale) 7.dp else 5.dp
                )
            )
        }
    }
}

@Composable
private fun AppLauncherTile(
    app: InstalledAppInfo,
    tileHeight: Dp = 92.dp,
    iconSize: Dp = 42.dp,
    fontSizeSp: Float = 12.5f,
    onClick: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val vw = MaterialTheme.vwColors

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height(tileHeight)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .testTag("app_tile_${app.packageName}"),
        color = colorScheme.surface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(
            width = 1.dp,
            color = colorScheme.outline
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 6.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            if (app.iconBitmap != null) {
                Image(
                    bitmap = app.iconBitmap,
                    contentDescription = app.label,
                    modifier = Modifier
                        .size(iconSize)
                        .clip(RoundedCornerShape(10.dp)),
                    contentScale = ContentScale.Fit
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(iconSize)
                        .clip(RoundedCornerShape(10.dp))
                        .background(colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = CockpitIcons.AppsGrid,
                        contentDescription = app.label,
                        tint = vw.accentBlue,
                        modifier = Modifier.size((iconSize.value * 0.56f).dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(5.dp))

            Text(
                text = app.label,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.SansSerif,
                    fontWeight = FontWeight.Medium,
                    fontSize = fontSizeSp.sp,
                    lineHeight = (fontSizeSp + 2f).sp
                ),
                color = colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
