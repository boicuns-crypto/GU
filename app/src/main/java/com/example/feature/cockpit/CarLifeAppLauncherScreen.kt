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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items as lazyItems
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.example.core.input.CarLifeAccessibilityService
import com.example.core.projection.CarLifeUiLayoutPreferences
import com.example.core.projection.CarLifeViewportCalculator
import com.example.core.projection.CockpitMapProvider
import com.example.core.projection.LayoutRectPx
import com.example.core.projection.SplitScreenPair
import com.example.core.projection.SplitScreenPairPreferences
import com.example.core.shizuku.CarLifeShizukuManager
import com.example.ui.theme.CockpitIcons
import com.example.ui.theme.tabular
import com.example.ui.theme.vwColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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

/**
 * Persistent SharedPreferences store for the selected Launcher app filter (`Авто` vs `Все`),
 * defaulting to [FILTER_AUTO] (`1`) on startup.
 */
object LauncherFilterPreferences {
    const val PREFS_NAME = "carlife_bridge_prefs"
    const val KEY_LAUNCHER_APP_FILTER = "launcher_app_filter"
    const val FILTER_ALL = 0
    const val FILTER_AUTO = 1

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
        "ru.dublgis.dgismobile",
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
    var onShizukuAppLaunchedOnVirtualDisplay: ((Int) -> Unit)? = null

    @Volatile
    var lastLaunchedShizukuPackage: String? = null
        private set

    @Volatile
    var virtualDisplayDimensionsProvider: (() -> Pair<Int, Int>)? = null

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
     * Resolves the user-selected Cockpit navigator ([CockpitMapProvider.DGIS] or [CockpitMapProvider.YANDEX])
     * and launches / brings it to front on [targetDisplayId] via Shizuku.
     *
     * @return `true` if the selected navigator app was found and launched via Shizuku, `false` otherwise
     * (caller opens embedded Cockpit map WebView for that provider).
     */
    fun launchPreferredNavigatorOnShizuku(
        context: Context,
        targetDisplayId: Int,
        mapProvider: CockpitMapProvider = CarLifeUiLayoutPreferences.config.value.cockpitMapProvider
    ): Boolean {
        if (targetDisplayId == Display.DEFAULT_DISPLAY) return false
        val pm = (context.applicationContext ?: context).packageManager
        val cached = _installedApps.value

        for (pkg in mapProvider.packageNames) {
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
                    val label = fromCache?.label ?: mapProvider.label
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
     * split bounds (`computeSplitScreenBounds`) so neither pane clips edges or covers pinned panels.
     */
    fun launchSplitScreenPairOnShizuku(
        context: Context,
        pair: SplitScreenPair,
        targetDisplayId: Int
    ): Boolean {
        if (targetDisplayId == Display.DEFAULT_DISPLAY) return false
        val pm = (context.applicationContext ?: context).packageManager
        val cached = _installedApps.value
        val container = computeShizukuContentBounds()
        val splitGeo = CarLifeViewportCalculator.computeSplitScreenBounds(
            containerRect = container,
            primaryFraction = pair.primaryFraction,
            gapPx = 8
        )

        var anyLaunched = false

        fun launchSlot(pkg: String, bounds: LayoutRectPx): Boolean {
            if (pkg == SplitScreenPairPreferences.SLOT_APP_MEDIA ||
                pkg == SplitScreenPairPreferences.SLOT_APP_2GIS_EMBEDDED
            ) {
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
                anyLaunched = true
            }
            return ok
        }

        launchSlot(pair.primaryPackage, splitGeo.primaryPaneRect)
        launchSlot(pair.secondaryPackage, splitGeo.secondaryPaneRect)
        if (anyLaunched) {
            _lastLaunchStatus.value = "Split-Screen: ${pair.name} -> VD #$targetDisplayId"
            onShizukuAppLaunchedOnVirtualDisplay?.invoke(targetDisplayId)
        }
        return anyLaunched
    }

    /**
     * Best-effort launch of the selected navigator ([CockpitMapProvider]) on the default phone display
     * (used when pressing the steering-wheel NAVI button in `MIRRORING` mode).
     */
    fun launchPreferredNavigatorOnDefaultDisplay(
        context: Context,
        mapProvider: CockpitMapProvider = CarLifeUiLayoutPreferences.config.value.cockpitMapProvider
    ): Boolean {
        val appCtx = context.applicationContext ?: context
        val pm = appCtx.packageManager
        for (pkg in mapProvider.packageNames) {
            val launchIntent = runCatching { pm.getLaunchIntentForPackage(pkg) }.getOrNull()
            if (launchIntent != null) {
                launchIntent.addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                )
                val started = runCatching {
                    appCtx.startActivity(launchIntent)
                    true
                }.getOrDefault(false)
                if (started) {
                    SplitScreenPairPreferences.recordRecentApp(pkg, mapProvider.label)
                    _lastLaunchStatus.value = "Навигация ${mapProvider.label} ($pkg) открыта на экране телефона"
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
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            if (adjacent) {
                addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
            }
        }
    }

    private fun startOnDefaultDisplayWithoutOptions(
        context: Context,
        launchIntent: Intent
    ) {
        val primaryFallbackCtx = resolveDefaultDisplayContext(context)
        try {
            primaryFallbackCtx.startActivity(launchIntent)
        } catch (sec: SecurityException) {
            val appCtx = context.applicationContext
            if (appCtx != null && appCtx !== primaryFallbackCtx) {
                appCtx.startActivity(launchIntent)
            } else {
                throw sec
            }
        }
    }

    /**
     * Launches [primaryApp] using standard Android / Samsung One UI Multi-Window Split-Screen:
     * - If a companion [secondPackage] is selected (different from [primaryApp]), starts both apps
     *   with `FLAG_ACTIVITY_NEW_TASK` + `FLAG_ACTIVITY_LAUNCH_ADJACENT`.
     * - Otherwise toggles standard system split screen via [CarLifeAccessibilityService] (when not
     *   already in multi-window) and launches [primaryApp] with `FLAG_ACTIVITY_LAUNCH_ADJACENT`.
     */
    fun launchInSamsungSplitScreen(
        context: Context,
        primaryApp: InstalledAppInfo,
        secondPackage: String = CarLifeUiLayoutPreferences.config.value.samsungSplitSecondPackage
    ): Boolean {
        val appCtx = resolveDefaultDisplayContext(context)
        val companionPkg = secondPackage.trim()
        val hasSeparateCompanion = companionPkg.isNotBlank() &&
            !companionPkg.equals(primaryApp.packageName, ignoreCase = true)

        if (hasSeparateCompanion) {
            val primaryIntent = buildSamsungSplitIntent(
                context = context,
                packageName = primaryApp.packageName,
                activityName = primaryApp.activityName,
                adjacent = false
            )
            val secondIntent = buildSamsungSplitIntent(
                context = context,
                packageName = companionPkg,
                adjacent = true
            )
            if (primaryIntent != null && secondIntent != null) {
                val startedBoth = runCatching {
                    appCtx.startActivities(arrayOf(primaryIntent, secondIntent))
                    true
                }.getOrDefault(false)
                if (startedBoth) {
                    _lastLaunchStatus.value = "Samsung Split-Screen: ${primaryApp.label} + $companionPkg"
                    return true
                }
                val primaryStarted = runCatching {
                    startOnDefaultDisplayWithoutOptions(context, primaryIntent)
                    true
                }.onFailure { err ->
                    Log.w(TAG, "Samsung split primary launch failed for ${primaryApp.packageName}: ${err.message}")
                }.getOrDefault(false)
                if (primaryStarted) {
                    Handler(Looper.getMainLooper()).postDelayed({
                        runCatching { startOnDefaultDisplayWithoutOptions(context, secondIntent) }
                    }, 240L)
                    _lastLaunchStatus.value = "Samsung Split-Screen: ${primaryApp.label} + $companionPkg"
                    return true
                }
            }
        }

        val adjacentIntent = buildSamsungSplitIntent(
            context = context,
            packageName = primaryApp.packageName,
            activityName = primaryApp.activityName,
            adjacent = true
        ) ?: return false

        val alreadySplit = (context as? Activity)?.isInMultiWindowMode == true
        val svc = CarLifeAccessibilityService.instance
        if (!alreadySplit && svc != null && runCatching { svc.performToggleSplitScreenAction() }.getOrDefault(false)) {
            Handler(Looper.getMainLooper()).postDelayed({
                runCatching { startOnDefaultDisplayWithoutOptions(context, adjacentIntent) }
            }, 260L)
            _lastLaunchStatus.value = "Samsung Split-Screen: ${primaryApp.label} (рядом с текущим окном)"
            return true
        }

        return runCatching {
            startOnDefaultDisplayWithoutOptions(context, adjacentIntent)
            _lastLaunchStatus.value = "Samsung Split-Screen: ${primaryApp.label} (FLAG_ACTIVITY_LAUNCH_ADJACENT)"
            true
        }.onFailure { err ->
            Log.w(TAG, "Samsung adjacent split fallback failed for ${primaryApp.packageName}: ${err.message}")
        }.getOrDefault(false)
    }

    /**
     * Manually activates standard Samsung Split-Screen from Settings and optionally opens the
     * selected companion app in the adjacent pane.
     */
    fun triggerSamsungStandardSplitFromSettings(
        context: Context,
        secondPackage: String = CarLifeUiLayoutPreferences.config.value.samsungSplitSecondPackage
    ): Boolean {
        val svc = CarLifeAccessibilityService.instance
        val toggled = runCatching { svc?.performToggleSplitScreenAction() == true }.getOrDefault(false)
        val pkg = secondPackage.trim()
        if (pkg.isNotBlank()) {
            val secondIntent = buildSamsungSplitIntent(context, pkg, adjacent = true)
            if (secondIntent != null) {
                val delayMs = if (toggled) 260L else 0L
                Handler(Looper.getMainLooper()).postDelayed({
                    runCatching { startOnDefaultDisplayWithoutOptions(context, secondIntent) }
                }, delayMs)
                _lastLaunchStatus.value = "Samsung Split-Screen: открыто окно $pkg"
                return true
            }
        }
        if (toggled) {
            _lastLaunchStatus.value = "Стандартный режим разделения экрана Samsung активирован"
            return true
        }
        val hint = "Включите Спецвозможности JETTA Connect или выберите второе приложение для запуска рядом"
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
        SplitScreenPairPreferences.recordRecentApp(app.packageName, app.label)
        val launchIntent = buildLaunchIntent(context, app)
        if (launchIntent == null) {
            val reason = "Не найден LaunchIntent для ${app.label} (${app.packageName})"
            Log.w(TAG, reason)
            _lastLaunchStatus.value = reason
            showLaunchToast(context, reason)
            return false
        }

        val currentMode = _appLaunchMode.value
        val useSamsungSplit = CarLifeUiLayoutPreferences.config.value.samsungSplitScreenLaunchEnabled &&
            currentMode != AppLaunchMode.SHIZUKU_VIRTUAL_DISPLAY
        if (useSamsungSplit) {
            val splitStarted = runCatching { launchInSamsungSplitScreen(context, app) }.getOrDefault(false)
            if (splitStarted) {
                return true
            }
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
 *   - `EMBEDDED_MAP`: persistent embedded 2ГИС WebView (`https://2gis.ru/`).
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
    val splitPairs by SplitScreenPairPreferences.pairs.collectAsState()
    val activeSplitPairId by SplitScreenPairPreferences.activePairId.collectAsState()
    val mapController = remember { Embedded2GisMapsController() }

    var selectedFilter by remember {
        mutableIntStateOf(LauncherFilterPreferences.loadSelectedFilter(context))
    } // 1 = AUTO (default), 0 = ALL
    val updateSelectedFilter: (Int) -> Unit = { newFilter ->
        selectedFilter = newFilter
        LauncherFilterPreferences.saveSelectedFilter(context, newFilter)
    }
    var hasEverOpenedEmbeddedMap by remember { mutableStateOf(false) }
    var showSavePairOverlay by remember { mutableStateOf(false) }
    var savePairNameDraft by remember { mutableStateOf("") }
    var pairBeingRenamed by remember { mutableStateOf<SplitScreenPair?>(null) }
    var renamePairDraft by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        SplitScreenPairPreferences.init(context)
        CarLifeLauncherRepository.loadInstalledApps(context)
    }

    LaunchedEffect(showSavePairOverlay, pairBeingRenamed) {
        val open = showSavePairOverlay || pairBeingRenamed != null
        CockpitUiStateController.setHasOpenModal(open)
        if (open) {
            CockpitUiStateController.registerModalBackHandler {
                showSavePairOverlay = false
                pairBeingRenamed = null
                true
            }
        } else {
            CockpitUiStateController.registerModalBackHandler(null)
        }
    }

    val splitUsesEmbedded2Gis = activeRightPane == CockpitRightPane.SPLIT_SCREEN &&
        activeSplitPair?.let {
            it.primaryPackage == SplitScreenPairPreferences.PKG_2GIS ||
                it.primaryPackage == SplitScreenPairPreferences.SLOT_APP_2GIS_EMBEDDED ||
                it.secondaryPackage == SplitScreenPairPreferences.PKG_2GIS ||
                it.secondaryPackage == SplitScreenPairPreferences.SLOT_APP_2GIS_EMBEDDED
        } == true

    LaunchedEffect(activeRightPane, splitUsesEmbedded2Gis) {
        if (activeRightPane == CockpitRightPane.EMBEDDED_MAP || splitUsesEmbedded2Gis) {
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

    val filteredApps = remember(apps, selectedFilter) {
        when (selectedFilter) {
            LauncherFilterPreferences.FILTER_AUTO -> apps.filter { it.isAutomotivePriority }.ifEmpty { apps }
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
        showSavePairOverlay = false
        pairBeingRenamed = null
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
                    targetDisplayId = virtualDisplayId,
                    mapProvider = layoutConfig.cockpitMapProvider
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

    val handleLaunchSplitPair: (SplitScreenPair) -> Unit = { pair ->
        runCatching {
            CockpitUiStateController.openSplitScreen(pair, context)
            if (isShizukuMode && virtualDisplayId != Display.DEFAULT_DISPLAY) {
                CarLifeLauncherRepository.launchSplitScreenPairOnShizuku(
                    context = context,
                    pair = pair,
                    targetDisplayId = virtualDisplayId
                )
            }
        }
    }

    val openSavePairModal = {
        val candidate = SplitScreenPairPreferences.getCurrentPairForSaving()
        savePairNameDraft = candidate.name
        showSavePairOverlay = true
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
                density = density.density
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
                                Embedded2GisMapsPane(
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
                                    mapController = mapController,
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
                                    totalAppCount = apps.size,
                                    selectedFilter = selectedFilter,
                                    selectedMapProvider = layoutConfig.cockpitMapProvider,
                                    onSelectMapProvider = { provider ->
                                        CarLifeUiLayoutPreferences.setCockpitMapProvider(context, provider)
                                    },
                                    splitPairs = splitPairs,
                                    activeSplitPairId = activeSplitPairId,
                                    onLaunchSplitPair = handleLaunchSplitPair,
                                    onSaveCurrentPairClick = openSavePairModal,
                                    onRenameSplitPairClick = { pair ->
                                        renamePairDraft = pair.name
                                        pairBeingRenamed = pair
                                    },
                                    onDeleteSplitPairClick = { pair ->
                                        SplitScreenPairPreferences.deletePair(context, pair.id)
                                    },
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
                                Embedded2GisMapsPane(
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
                                    mapController = mapController,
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
                                    totalAppCount = apps.size,
                                    selectedFilter = selectedFilter,
                                    selectedMapProvider = layoutConfig.cockpitMapProvider,
                                    onSelectMapProvider = { provider ->
                                        CarLifeUiLayoutPreferences.setCockpitMapProvider(context, provider)
                                    },
                                    splitPairs = splitPairs,
                                    activeSplitPairId = activeSplitPairId,
                                    onLaunchSplitPair = handleLaunchSplitPair,
                                    onSaveCurrentPairClick = openSavePairModal,
                                    onRenameSplitPairClick = { pair ->
                                        renamePairDraft = pair.name
                                        pairBeingRenamed = pair
                                    },
                                    onDeleteSplitPairClick = { pair ->
                                        SplitScreenPairPreferences.deletePair(context, pair.id)
                                    },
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
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .zIndex(1f)
                                )
                            }
                        }
                    }
                }
            }

            if (showSavePairOverlay) {
                val candidatePair = SplitScreenPairPreferences.getCurrentPairForSaving()
                CockpitSplitPairModalOverlay(
                    title = "Сохранить текущую пару",
                    subtitle = "${candidatePair.primaryLabel} + ${candidatePair.secondaryLabel}",
                    textFieldValue = savePairNameDraft,
                    onTextFieldChange = { savePairNameDraft = it },
                    confirmLabel = "Сохранить",
                    testTagPrefix = "save_split_pair",
                    onConfirm = {
                        SplitScreenPairPreferences.saveNewPair(
                            context = context,
                            name = savePairNameDraft.ifBlank { candidatePair.name },
                            primaryPackage = candidatePair.primaryPackage,
                            primaryLabel = candidatePair.primaryLabel,
                            secondaryPackage = candidatePair.secondaryPackage,
                            secondaryLabel = candidatePair.secondaryLabel,
                            primaryFraction = candidatePair.primaryFraction
                        )
                        showSavePairOverlay = false
                    },
                    onDismiss = { showSavePairOverlay = false }
                )
            }

            val editingPair = pairBeingRenamed
            if (editingPair != null) {
                CockpitSplitPairModalOverlay(
                    title = "Переименовать пару",
                    subtitle = "${editingPair.primaryLabel} + ${editingPair.secondaryLabel}",
                    textFieldValue = renamePairDraft,
                    onTextFieldChange = { renamePairDraft = it },
                    confirmLabel = "Готово",
                    testTagPrefix = "rename_split_pair",
                    onConfirm = {
                        SplitScreenPairPreferences.renamePair(
                            context = context,
                            pairId = editingPair.id,
                            newName = renamePairDraft
                        )
                        pairBeingRenamed = null
                    },
                    onDismiss = { pairBeingRenamed = null }
                )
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
                        val nextMode = if (vw.isDark) com.example.ui.theme.ThemeMode.LIGHT else com.example.ui.theme.ThemeMode.DARK
                        com.example.ui.theme.ThemePreferences.setThemeMode(nextMode, context)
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
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        0 to "Лаунчер",
                        1 to "Подключение",
                        2 to "Настройки"
                    ).forEach { (idx, title) ->
                        val active = selectedTab == idx
                        val tag = when (idx) {
                            0 -> "nav_app_launcher"
                            1 -> "nav_setup_checklist"
                            else -> "nav_settings"
                        }
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 38.dp)
                                .clip(RoundedCornerShape(9.dp))
                                .clickable { onSelectTab(idx) }
                                .testTag(tag),
                            color = if (active) colorScheme.primaryContainer else colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(9.dp),
                            border = BorderStroke(1.dp, if (active) colorScheme.primary else colorScheme.outline)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = title,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = FontFamily.SansSerif,
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
                                    ),
                                    color = if (active) colorScheme.onPrimaryContainer else colorScheme.onSurface,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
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
    totalAppCount: Int,
    selectedFilter: Int,
    selectedMapProvider: CockpitMapProvider,
    onSelectMapProvider: (CockpitMapProvider) -> Unit,
    splitPairs: List<SplitScreenPair>,
    activeSplitPairId: String?,
    onLaunchSplitPair: (SplitScreenPair) -> Unit,
    onSaveCurrentPairClick: () -> Unit,
    onRenameSplitPairClick: (SplitScreenPair) -> Unit,
    onDeleteSplitPairClick: (SplitScreenPair) -> Unit,
    isWideScreen: Boolean,
    onSelectFilter: (Int) -> Unit,
    onRefreshApps: () -> Unit,
    onLaunchApp: (InstalledAppInfo) -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val vw = MaterialTheme.vwColors

    Card(
        modifier = modifier.fillMaxSize(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(1.dp, colorScheme.outline)
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val showInlineMapToggle = maxWidth >= 420.dp
            val gridColumns = when {
                maxWidth >= 440.dp -> 6
                isWideScreen -> 5
                else -> 4
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "JETTA Connect",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 15.sp
                            ),
                            color = colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("launcher_panel_title")
                        )

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (showInlineMapToggle) {
                                CockpitMapProviderSelectorPill(
                                    selectedProvider = selectedMapProvider,
                                    onSelectProvider = onSelectMapProvider
                                )
                            }
                            FilterTabChip(
                                label = "Авто",
                                selected = selectedFilter == LauncherFilterPreferences.FILTER_AUTO,
                                testTag = "filter_auto_apps_chip",
                                onClick = { onSelectFilter(LauncherFilterPreferences.FILTER_AUTO) }
                            )
                            FilterTabChip(
                                label = "Все (${com.example.ui.theme.formatThousands(totalAppCount)})",
                                selected = selectedFilter == LauncherFilterPreferences.FILTER_ALL,
                                testTag = "filter_all_apps_chip",
                                onClick = { onSelectFilter(LauncherFilterPreferences.FILTER_ALL) }
                            )
                            Surface(
                                modifier = Modifier
                                    .size(32.dp)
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
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }

                    if (!showInlineMapToggle) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Карта для кнопки «Карта»:",
                                style = MaterialTheme.typography.labelSmall,
                                color = colorScheme.onSurfaceVariant
                            )
                            CockpitMapProviderSelectorPill(
                                selectedProvider = selectedMapProvider,
                                onSelectProvider = onSelectMapProvider
                            )
                        }
                    }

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

                // Inline Split-Screen pairs bar inside Cockpit launcher menu (zero extra sidebar)
                CockpitSplitScreenPairsBar(
                    pairs = splitPairs,
                    activePairId = activeSplitPairId,
                    onLaunchPair = onLaunchSplitPair,
                    onSaveCurrentPair = onSaveCurrentPairClick,
                    onRenamePair = onRenameSplitPairClick,
                    onDeletePair = onDeleteSplitPairClick
                )

                if (apps.isEmpty()) {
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
                                modifier = Modifier.size(32.dp)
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
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(
                            items = apps,
                            key = { "${it.packageName}/${it.activityName}" }
                        ) { app ->
                            AppLauncherTile(
                                app = app,
                                onClick = { onLaunchApp(app) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CockpitSplitScreenPairsBar(
    pairs: List<SplitScreenPair>,
    activePairId: String?,
    onLaunchPair: (SplitScreenPair) -> Unit,
    onSaveCurrentPair: () -> Unit,
    onRenamePair: (SplitScreenPair) -> Unit,
    onDeletePair: (SplitScreenPair) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val vw = MaterialTheme.vwColors

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("cockpit_split_pairs_bar"),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Пары для раздельного экрана",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Surface(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onSaveCurrentPair)
                    .testTag("cockpit_save_current_pair_btn"),
                color = colorScheme.primaryContainer,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, colorScheme.primary.copy(alpha = 0.45f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = "Сохранить текущую пару",
                        tint = colorScheme.primary,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "Сохранить текущую пару",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = colorScheme.onPrimaryContainer,
                        maxLines = 1
                    )
                }
            }
        }

        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("cockpit_split_pairs_row"),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            lazyItems(pairs, key = { it.id }) { pair ->
                val isSelected = activePairId == pair.id
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .clickable { onLaunchPair(pair) }
                        .testTag("split_pair_chip_${pair.id}"),
                    color = if (isSelected) colorScheme.primaryContainer else colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(9.dp),
                    border = BorderStroke(1.dp, if (isSelected) colorScheme.primary else colorScheme.outline)
                ) {
                    Row(
                        modifier = Modifier.padding(start = 9.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = pair.name,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.SansSerif,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = if (isSelected) colorScheme.onPrimaryContainer else colorScheme.onSurface,
                            maxLines = 1
                        )
                        Icon(
                            imageVector = Icons.Default.Edit,
                            contentDescription = "Переименовать ${pair.name}",
                            tint = vw.accentBlue,
                            modifier = Modifier
                                .size(22.dp)
                                .clip(RoundedCornerShape(5.dp))
                                .clickable { onRenamePair(pair) }
                                .padding(3.dp)
                                .testTag("edit_split_pair_${pair.id}")
                        )
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = "Удалить ${pair.name}",
                            tint = colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .size(22.dp)
                                .clip(RoundedCornerShape(5.dp))
                                .clickable { onDeletePair(pair) }
                                .padding(3.dp)
                                .testTag("delete_split_pair_${pair.id}")
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CockpitSplitPairModalOverlay(
    title: String,
    subtitle: String,
    textFieldValue: String,
    onTextFieldChange: (String) -> Unit,
    confirmLabel: String,
    testTagPrefix: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .fillMaxSize()
            .zIndex(10f)
            .background(Color.Black.copy(alpha = 0.56f))
            .clickable(onClick = onDismiss)
            .testTag("${testTagPrefix}_overlay"),
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth(0.86f)
                .clickable(enabled = false, onClick = {}),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = colorScheme.surface),
            border = BorderStroke(1.dp, colorScheme.outline)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = colorScheme.onSurface
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = textFieldValue,
                    onValueChange = onTextFieldChange,
                    singleLine = true,
                    label = { Text("Название пары") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("${testTagPrefix}_input")
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("${testTagPrefix}_cancel_btn")
                    ) {
                        Text("Отмена")
                    }
                    Button(
                        onClick = onConfirm,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("${testTagPrefix}_confirm_btn")
                    ) {
                        Text(confirmLabel)
                    }
                }
            }
        }
    }
}

@Composable
private fun CockpitMapProviderSelectorPill(
    selectedProvider: CockpitMapProvider,
    onSelectProvider: (CockpitMapProvider) -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.testTag("cockpit_map_provider_selector"),
        shape = RoundedCornerShape(9.dp),
        color = colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, colorScheme.outline)
    ) {
        Row(
            modifier = Modifier.padding(2.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CockpitMapProvider.entries.forEach { provider ->
                val selected = selectedProvider == provider
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .clickable { onSelectProvider(provider) }
                        .testTag("cockpit_map_provider_${provider.id}"),
                    color = if (selected) colorScheme.primary else Color.Transparent,
                    shape = RoundedCornerShape(7.dp)
                ) {
                    Text(
                        text = provider.shortLabel,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.SansSerif,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                        ),
                        color = if (selected) colorScheme.onPrimary else colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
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
    mapController: Embedded2GisMapsController,
    onPlayPause: () -> Unit,
    onNextTrack: () -> Unit,
    onPreviousTrack: () -> Unit,
    onRequestNotificationAccess: () -> Unit,
    onToggleRatio: () -> Unit,
    onSwapSides: () -> Unit,
    onCloseToGrid: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val colorScheme = MaterialTheme.colorScheme
    val vw = MaterialTheme.vwColors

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
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier
                            .heightIn(min = 38.dp)
                            .testTag("split_toggle_ratio_btn")
                    ) {
                        Text(ratioLabel, style = MaterialTheme.typography.labelSmall)
                    }
                    OutlinedButton(
                        onClick = onSwapSides,
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier
                            .heightIn(min = 38.dp)
                            .testTag("split_swap_sides_btn")
                    ) {
                        Text("⇄", style = MaterialTheme.typography.labelSmall)
                    }
                    IconButton(
                        onClick = onCloseToGrid,
                        modifier = Modifier
                            .size(36.dp)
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
                    mapController = mapController,
                    onPlayPause = onPlayPause,
                    onNextTrack = onNextTrack,
                    onPreviousTrack = onPreviousTrack,
                    onRequestNotificationAccess = onRequestNotificationAccess,
                    onCloseToGrid = onCloseToGrid,
                    modifier = Modifier
                        .weight(primaryWeight)
                        .fillMaxHeight()
                )
                SplitSlotContentCard(
                    packageName = pair.secondaryPackage,
                    label = pair.secondaryLabel,
                    mediaState = mediaState,
                    installedApps = installedApps,
                    isShizukuMode = isShizukuMode,
                    virtualDisplayId = virtualDisplayId,
                    mapController = mapController,
                    onPlayPause = onPlayPause,
                    onNextTrack = onNextTrack,
                    onPreviousTrack = onPreviousTrack,
                    onRequestNotificationAccess = onRequestNotificationAccess,
                    onCloseToGrid = onCloseToGrid,
                    modifier = Modifier
                        .weight(secondaryWeight)
                        .fillMaxHeight()
                )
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
    mapController: Embedded2GisMapsController,
    onPlayPause: () -> Unit,
    onNextTrack: () -> Unit,
    onPreviousTrack: () -> Unit,
    onRequestNotificationAccess: () -> Unit,
    onCloseToGrid: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val colorScheme = MaterialTheme.colorScheme
    val vw = MaterialTheme.vwColors

    when {
        packageName == SplitScreenPairPreferences.PKG_2GIS ||
            packageName == SplitScreenPairPreferences.SLOT_APP_2GIS_EMBEDDED -> {
            Embedded2GisMapsPane(
                isVisible = true,
                controller = mapController,
                onCloseToGrid = onCloseToGrid,
                modifier = modifier
            )
        }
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
    testTag: String,
    onClick: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier
            .clip(RoundedCornerShape(9.dp))
            .clickable(onClick = onClick)
            .testTag(testTag),
        color = if (selected) colorScheme.primary else colorScheme.surfaceVariant,
        shape = RoundedCornerShape(9.dp),
        border = BorderStroke(1.dp, if (selected) colorScheme.primary else colorScheme.outline)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.tabular().copy(
                fontFamily = FontFamily.SansSerif,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
            ),
            color = if (selected) colorScheme.onPrimary else colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
        )
    }
}

@Composable
private fun AppLauncherTile(
    app: InstalledAppInfo,
    onClick: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val vw = MaterialTheme.vwColors

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height(62.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .testTag("app_tile_${app.packageName}"),
        color = colorScheme.surface,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(
            width = 1.dp,
            color = colorScheme.outline
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 3.dp, vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            if (app.iconBitmap != null) {
                Image(
                    bitmap = app.iconBitmap,
                    contentDescription = app.label,
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(7.dp)),
                    contentScale = ContentScale.Fit
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = CockpitIcons.AppsGrid,
                        contentDescription = app.label,
                        tint = vw.accentBlue,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = app.label,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.SansSerif,
                    fontWeight = FontWeight.Medium,
                    fontSize = 10.5.sp,
                    lineHeight = 12.sp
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
