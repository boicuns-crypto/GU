package com.example.core.projection

import android.content.Context
import com.example.feature.cockpit.computeVwLeftPanelWidthPx
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * Selectable density (DPI) presets applied strictly during active [AppMode.MIRRORING].
 * Selecting [AUTO] or leaving Mirroring immediately restores standard system / default density.
 */
enum class MirrorDpiPreset(
    val id: String,
    val label: String,
    val shortDescription: String,
    val overrideDpi: Int?
) {
    AUTO(
        id = "auto",
        label = "Авто",
        shortDescription = "Стандарт (180 dpi)",
        overrideDpi = null
    ),
    DPI_384(
        id = "384",
        label = "384 DPI",
        shortDescription = "Эксперимент",
        overrideDpi = 384
    ),
    DPI_320(
        id = "320",
        label = "320 DPI",
        shortDescription = "Средний масштаб",
        overrideDpi = 320
    ),
    DPI_280(
        id = "280",
        label = "280 DPI",
        shortDescription = "Крупный масштаб",
        overrideDpi = 280
    );

    companion object {
        fun fromId(id: String?): MirrorDpiPreset =
            entries.firstOrNull { it.id == id } ?: AUTO
    }
}

/**
 * Display fit modes inside the active Mirroring / CarLife workspace:
 * - [FIT_NO_CROP]: Default — fits entire picture inside available workspace without cropping edges or notch cutout.
 * - [FORCE_16_BY_9]: Forced 16:9 geometry inside available bounds without crossing pinned panels or adding camera cutout.
 */
enum class MirrorFitMode(
    val id: String,
    val title: String,
    val shortTitle: String,
    val description: String
) {
    FIT_NO_CROP(
        id = "fit_no_crop",
        title = "Без обрезания (во всю доступную область)",
        shortTitle = "Без обрезания",
        description = "По умолчанию: картинка помещается целиком внутри рабочей области 1 280 × 720 без срезания краёв и без выреза камеры"
    ),
    FORCE_16_BY_9(
        id = "force_16_9",
        title = "Принудительно 16:9",
        shortTitle = "Принудительно 16:9",
        description = "Принудительный формат 16:9 с пересчётом размеров без выхода за закреплённые панели и без выреза под камеру (notch cutout)"
    );

    companion object {
        fun fromForce16by9(force16by9: Boolean): MirrorFitMode =
            if (force16by9) FORCE_16_BY_9 else FIT_NO_CROP
    }
}

/**
 * Reactive configuration for CarLife Cockpit & Phone workspace partitioning at base `1280×720`.
 */
data class CarLifeUiLayoutConfig(
    val pinAppsWindowInCarLife: Boolean = true,
    val force16by9Format: Boolean = false,
    val mirrorDpiPreset: MirrorDpiPreset = MirrorDpiPreset.AUTO,
    val samsungSplitScreenLaunchEnabled: Boolean = false,
    val samsungSplitFirstPackage: String = "",
    val samsungSplitFirstLabel: String = "",
    val samsungSplitSecondPackage: String = "",
    val samsungSplitSecondLabel: String = "",
    val autoLaunchReplacementOnConnect: Boolean = false,
    val clusterNavigationOutputEnabled: Boolean = false,
    val floatingCockpitButtonEnabled: Boolean = true,
    val floatingCockpitOnlyWhenUsbConnected: Boolean = true,
    val floatingCockpitAlwaysVisibleOutsideApp: Boolean = false,
    val floatingCockpitPosXFraction: Float = CarLifeUiLayoutPreferences.DEFAULT_FLOATING_COCKPIT_POS_X_FRACTION,
    val floatingCockpitPosYFraction: Float = CarLifeUiLayoutPreferences.DEFAULT_FLOATING_COCKPIT_POS_Y_FRACTION,
    val baseWidthPx: Int = 1280,
    val baseHeightPx: Int = 720,
    val controlBarHeightDp: Int = CarLifeViewportCalculator.DEFAULT_CONTROL_BAR_HEIGHT_DP
) {
    val experimentalMirror384Dpi: Boolean
        get() = mirrorDpiPreset == MirrorDpiPreset.DPI_384

    val mirrorFitMode: MirrorFitMode
        get() = MirrorFitMode.fromForce16by9(force16by9Format)
}

/**
 * SharedPreferences-backed store for [CarLifeUiLayoutConfig]:
 * - «Фиксировать окно приложений в CarLife» (`pinAppsWindowInCarLife`, default `true`)
 * - «Принудительный формат 16:9» (`force16by9Format`, default `false`)
 * - «Пресет DPI при зеркалировании» (`mirrorDpiPreset`, default [MirrorDpiPreset.AUTO])
 * - «Замена Кокпита и разделение экрана Samsung» (`samsungSplitFirstPackage`, `samsungSplitSecondPackage`, `autoLaunchReplacementOnConnect`)
 * - «Кнопка Кокпит поверх всех приложений» (`floatingCockpitButtonEnabled`, position fractions)
 */
object CarLifeUiLayoutPreferences {
    const val PREFS_NAME = "carlife_ui_layout_prefs"
    const val KEY_PIN_APPS_WINDOW_IN_CARLIFE = "pin_apps_window_in_carlife"
    const val KEY_FORCE_16_BY_9_FORMAT = "force_16_by_9_format"
    const val KEY_EXPERIMENTAL_MIRROR_384_DPI = "experimental_mirror_384_dpi"
    const val KEY_MIRROR_DPI_PRESET = "mirror_dpi_preset"
    const val KEY_SAMSUNG_SPLIT_SCREEN_LAUNCH = "samsung_split_screen_launch"
    const val KEY_SAMSUNG_SPLIT_FIRST_PACKAGE = "samsung_split_first_package"
    const val KEY_SAMSUNG_SPLIT_FIRST_LABEL = "samsung_split_first_label"
    const val KEY_SAMSUNG_SPLIT_SECOND_PACKAGE = "samsung_split_second_package"
    const val KEY_SAMSUNG_SPLIT_SECOND_LABEL = "samsung_split_second_label"
    const val KEY_AUTO_LAUNCH_REPLACEMENT_ON_CONNECT = "auto_launch_replacement_on_connect"
    const val KEY_CLUSTER_NAV_OUTPUT_ENABLED = "cluster_nav_output_enabled"
    const val KEY_FLOATING_COCKPIT_BUTTON_ENABLED = "floating_cockpit_button_enabled"
    const val KEY_FLOATING_COCKPIT_ONLY_USB = "floating_cockpit_only_when_usb_connected"
    const val KEY_FLOATING_COCKPIT_ALWAYS_VISIBLE = "floating_cockpit_always_visible"
    const val KEY_FLOATING_COCKPIT_POS_X = "floating_cockpit_pos_x"
    const val KEY_FLOATING_COCKPIT_POS_Y = "floating_cockpit_pos_y"

    const val DEFAULT_FLOATING_COCKPIT_POS_X_FRACTION = 0.03f
    const val DEFAULT_FLOATING_COCKPIT_POS_Y_FRACTION = 0.18f

    private val _config = MutableStateFlow(CarLifeUiLayoutConfig())
    val config: StateFlow<CarLifeUiLayoutConfig> = _config.asStateFlow()

    fun init(context: Context): CarLifeUiLayoutConfig {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedPresetId = prefs.getString(KEY_MIRROR_DPI_PRESET, null)
        val legacy384 = prefs.getBoolean(KEY_EXPERIMENTAL_MIRROR_384_DPI, false)
        val preset = if (savedPresetId != null) {
            MirrorDpiPreset.fromId(savedPresetId)
        } else if (legacy384) {
            MirrorDpiPreset.DPI_384
        } else {
            MirrorDpiPreset.AUTO
        }
        val samsungSplitEnabled = prefs.getBoolean(KEY_SAMSUNG_SPLIT_SCREEN_LAUNCH, false)
        val samsungSplitFirstPkg = prefs.getString(KEY_SAMSUNG_SPLIT_FIRST_PACKAGE, "").orEmpty().trim()
        val samsungSplitFirstLabel = if (samsungSplitFirstPkg.isBlank()) {
            ""
        } else {
            prefs.getString(KEY_SAMSUNG_SPLIT_FIRST_LABEL, "").orEmpty()
        }
        val samsungSplitSecondPkg = prefs.getString(KEY_SAMSUNG_SPLIT_SECOND_PACKAGE, "").orEmpty().trim()
        val samsungSplitSecondLabel = if (samsungSplitSecondPkg.isBlank()) {
            ""
        } else {
            prefs.getString(KEY_SAMSUNG_SPLIT_SECOND_LABEL, "").orEmpty()
        }
        val autoLaunchReplacement = prefs.getBoolean(KEY_AUTO_LAUNCH_REPLACEMENT_ON_CONNECT, false)
        val clusterNavEnabled = prefs.getBoolean(KEY_CLUSTER_NAV_OUTPUT_ENABLED, false)
        val floatingEnabled = prefs.getBoolean(KEY_FLOATING_COCKPIT_BUTTON_ENABLED, true)
        val floatingOnlyWhenUsb = if (prefs.contains(KEY_FLOATING_COCKPIT_ONLY_USB)) {
            prefs.getBoolean(KEY_FLOATING_COCKPIT_ONLY_USB, true)
        } else if (prefs.contains(KEY_FLOATING_COCKPIT_ALWAYS_VISIBLE)) {
            !prefs.getBoolean(KEY_FLOATING_COCKPIT_ALWAYS_VISIBLE, false)
        } else {
            true
        }
        val floatingAlwaysVisible = !floatingOnlyWhenUsb
        val floatingPosX = prefs.getFloat(KEY_FLOATING_COCKPIT_POS_X, DEFAULT_FLOATING_COCKPIT_POS_X_FRACTION)
            .takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: DEFAULT_FLOATING_COCKPIT_POS_X_FRACTION
        val floatingPosY = prefs.getFloat(KEY_FLOATING_COCKPIT_POS_Y, DEFAULT_FLOATING_COCKPIT_POS_Y_FRACTION)
            .takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: DEFAULT_FLOATING_COCKPIT_POS_Y_FRACTION
        val loaded = CarLifeUiLayoutConfig(
            pinAppsWindowInCarLife = prefs.getBoolean(KEY_PIN_APPS_WINDOW_IN_CARLIFE, true),
            force16by9Format = prefs.getBoolean(KEY_FORCE_16_BY_9_FORMAT, false),
            mirrorDpiPreset = preset,
            samsungSplitScreenLaunchEnabled = samsungSplitEnabled,
            samsungSplitFirstPackage = samsungSplitFirstPkg,
            samsungSplitFirstLabel = samsungSplitFirstLabel,
            samsungSplitSecondPackage = samsungSplitSecondPkg,
            samsungSplitSecondLabel = samsungSplitSecondLabel,
            autoLaunchReplacementOnConnect = autoLaunchReplacement,
            clusterNavigationOutputEnabled = clusterNavEnabled,
            floatingCockpitButtonEnabled = floatingEnabled,
            floatingCockpitOnlyWhenUsbConnected = floatingOnlyWhenUsb,
            floatingCockpitAlwaysVisibleOutsideApp = floatingAlwaysVisible,
            floatingCockpitPosXFraction = floatingPosX,
            floatingCockpitPosYFraction = floatingPosY
        )
        _config.value = loaded
        return loaded
    }

    fun setPinAppsWindowInCarLife(context: Context?, pinned: Boolean): CarLifeUiLayoutConfig {
        val updated = _config.value.copy(pinAppsWindowInCarLife = pinned)
        if (context != null) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().putBoolean(KEY_PIN_APPS_WINDOW_IN_CARLIFE, pinned).commit()
        }
        _config.value = updated
        return updated
    }

    fun setForce16by9Format(context: Context?, enabled: Boolean): CarLifeUiLayoutConfig {
        val updated = _config.value.copy(force16by9Format = enabled)
        if (context != null) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().putBoolean(KEY_FORCE_16_BY_9_FORMAT, enabled).commit()
        }
        _config.value = updated
        return updated
    }

    fun setMirrorFitMode(context: Context?, fitMode: MirrorFitMode): CarLifeUiLayoutConfig =
        setForce16by9Format(context, fitMode == MirrorFitMode.FORCE_16_BY_9)

    fun setMirrorDpiPreset(context: Context?, preset: MirrorDpiPreset): CarLifeUiLayoutConfig {
        val updated = _config.value.copy(mirrorDpiPreset = preset)
        if (context != null) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit()
                .putString(KEY_MIRROR_DPI_PRESET, preset.id)
                .putBoolean(KEY_EXPERIMENTAL_MIRROR_384_DPI, preset == MirrorDpiPreset.DPI_384)
                .commit()
        }
        _config.value = updated
        return updated
    }

    fun setSamsungSplitScreenLaunchEnabled(context: Context?, enabled: Boolean): CarLifeUiLayoutConfig {
        val updated = _config.value.copy(samsungSplitScreenLaunchEnabled = enabled)
        if (context != null) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit()
                .putBoolean(KEY_SAMSUNG_SPLIT_SCREEN_LAUNCH, enabled)
                .commit()
        }
        _config.value = updated
        return updated
    }

    fun setSamsungSplitFirstApp(
        context: Context?,
        packageName: String,
        label: String = ""
    ): CarLifeUiLayoutConfig {
        val normalizedPkg = packageName.trim()
        val normalizedLabel = if (normalizedPkg.isBlank()) "" else label.trim()
        val updated = _config.value.copy(
            samsungSplitFirstPackage = normalizedPkg,
            samsungSplitFirstLabel = normalizedLabel
        )
        if (context != null) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit()
                .putString(KEY_SAMSUNG_SPLIT_FIRST_PACKAGE, normalizedPkg)
                .putString(KEY_SAMSUNG_SPLIT_FIRST_LABEL, normalizedLabel)
                .commit()
        }
        _config.value = updated
        return updated
    }

    fun setSamsungSplitSecondApp(
        context: Context?,
        packageName: String,
        label: String = ""
    ): CarLifeUiLayoutConfig {
        val normalizedPkg = packageName.trim()
        val normalizedLabel = if (normalizedPkg.isBlank()) "" else label.trim()
        val updated = _config.value.copy(
            samsungSplitSecondPackage = normalizedPkg,
            samsungSplitSecondLabel = normalizedLabel
        )
        if (context != null) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit()
                .putString(KEY_SAMSUNG_SPLIT_SECOND_PACKAGE, normalizedPkg)
                .putString(KEY_SAMSUNG_SPLIT_SECOND_LABEL, normalizedLabel)
                .commit()
        }
        _config.value = updated
        return updated
    }

    fun setSamsungSplitSecondPackage(context: Context?, packageName: String): CarLifeUiLayoutConfig =
        setSamsungSplitSecondApp(context, packageName, "")

    fun setAutoLaunchReplacementOnConnect(context: Context?, enabled: Boolean): CarLifeUiLayoutConfig {
        val updated = _config.value.copy(autoLaunchReplacementOnConnect = enabled)
        if (context != null) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit()
                .putBoolean(KEY_AUTO_LAUNCH_REPLACEMENT_ON_CONNECT, enabled)
                .commit()
        }
        _config.value = updated
        return updated
    }

    fun setClusterNavigationOutputEnabled(context: Context?, enabled: Boolean): CarLifeUiLayoutConfig {
        val updated = _config.value.copy(clusterNavigationOutputEnabled = enabled)
        if (context != null) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit()
                .putBoolean(KEY_CLUSTER_NAV_OUTPUT_ENABLED, enabled)
                .commit()
        }
        _config.value = updated
        return updated
    }

    fun setFloatingCockpitButtonEnabled(context: Context?, enabled: Boolean): CarLifeUiLayoutConfig {
        val updated = _config.value.copy(floatingCockpitButtonEnabled = enabled)
        if (context != null) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit()
                .putBoolean(KEY_FLOATING_COCKPIT_BUTTON_ENABLED, enabled)
                .commit()
        }
        _config.value = updated
        return updated
    }

    fun setFloatingCockpitOnlyWhenUsbConnected(context: Context?, onlyWhenUsb: Boolean): CarLifeUiLayoutConfig {
        val updated = _config.value.copy(
            floatingCockpitOnlyWhenUsbConnected = onlyWhenUsb,
            floatingCockpitAlwaysVisibleOutsideApp = !onlyWhenUsb
        )
        if (context != null) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit()
                .putBoolean(KEY_FLOATING_COCKPIT_ONLY_USB, onlyWhenUsb)
                .putBoolean(KEY_FLOATING_COCKPIT_ALWAYS_VISIBLE, !onlyWhenUsb)
                .commit()
        }
        _config.value = updated
        return updated
    }

    fun setFloatingCockpitAlwaysVisibleOutsideApp(context: Context?, alwaysVisible: Boolean): CarLifeUiLayoutConfig =
        setFloatingCockpitOnlyWhenUsbConnected(context, !alwaysVisible)

    fun setFloatingCockpitPosition(
        context: Context?,
        xFraction: Float,
        yFraction: Float
    ): CarLifeUiLayoutConfig {
        val clampedX = if (xFraction.isFinite()) xFraction.coerceIn(0f, 1f) else DEFAULT_FLOATING_COCKPIT_POS_X_FRACTION
        val clampedY = if (yFraction.isFinite()) yFraction.coerceIn(0f, 1f) else DEFAULT_FLOATING_COCKPIT_POS_Y_FRACTION
        val updated = _config.value.copy(
            floatingCockpitPosXFraction = clampedX,
            floatingCockpitPosYFraction = clampedY
        )
        if (context != null) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit()
                .putFloat(KEY_FLOATING_COCKPIT_POS_X, clampedX)
                .putFloat(KEY_FLOATING_COCKPIT_POS_Y, clampedY)
                .commit()
        }
        _config.value = updated
        return updated
    }

    fun resetFloatingCockpitPosition(context: Context?): CarLifeUiLayoutConfig =
        setFloatingCockpitPosition(
            context = context,
            xFraction = DEFAULT_FLOATING_COCKPIT_POS_X_FRACTION,
            yFraction = DEFAULT_FLOATING_COCKPIT_POS_Y_FRACTION
        )

    fun setExperimentalMirror384Dpi(context: Context?, enabled: Boolean): CarLifeUiLayoutConfig =
        setMirrorDpiPreset(context, if (enabled) MirrorDpiPreset.DPI_384 else MirrorDpiPreset.AUTO)

    fun clear(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        _config.value = CarLifeUiLayoutConfig()
    }
}

/**
 * Integer screen-space rectangle (`[left, top, right, bottom)`).
 */
data class LayoutRectPx(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)

    fun contains(x: Float, y: Float): Boolean =
        x >= left.toFloat() && x < right.toFloat() && y >= top.toFloat() && y < bottom.toFloat()
}

/**
 * Partitioned screen geometry guaranteeing:
 * 1) The bottom system control bar is removed ([controlBarRect] has `height == 0`, top == `totalH`),
 *    so workspace reclaims the entire `1280×720` vertical height (`workspaceBottom == totalH`).
 * 2) When [isAppsPanelPinned] is true, the apps sidebar stays pinned on the left and [carLifeContainerRect]
 *    shrinks to the exact remaining area cleanly without cropping.
 * 3) When [isAppsPanelPinned] is false and CarLife content is active, [appsPanelRect] collapses (`width == 0`)
 *    and [carLifeContainerRect] expands to fill `[0, 0, totalW, totalH]`.
 * 4) When [force16by9Format] is true, [aspectFittedContentRect] forces a strict `16:9` container inside
 *    [carLifeContainerRect] without crossing pinned panels and without camera cutout;
 *    when false, keeps base container geometry (`aspectFittedContentRect == carLifeContainerRect`).
 */
data class CarLifeWorkspaceGeometry(
    val totalWidthPx: Int,
    val totalHeightPx: Int,
    val controlBarRect: LayoutRectPx,
    val appsPanelRect: LayoutRectPx,
    val carLifeContainerRect: LayoutRectPx,
    val aspectFittedContentRect: LayoutRectPx,
    val isAppsPanelPinned: Boolean,
    val isAppsPanelVisible: Boolean,
    val isForced16by9: Boolean
)

/**
 * Dual split-screen partition inside the active [containerRect] (`1280×720` minus pinned panel if any).
 * Ensures [primaryPaneRect] and [secondaryPaneRect] stay cleanly inside [containerRect] with zero
 * clipping and zero overlap with pinned panels.
 */
data class SplitScreenWorkspaceGeometry(
    val containerRect: LayoutRectPx,
    val primaryPaneRect: LayoutRectPx,
    val secondaryPaneRect: LayoutRectPx,
    val gapPx: Int,
    val primaryFraction: Float
)

data class SplitSlotCandidate(
    val packageName: String,
    val label: String
)

data class SplitScreenPair(
    val id: String,
    val name: String,
    val primaryPackage: String,
    val primaryLabel: String,
    val secondaryPackage: String,
    val secondaryLabel: String,
    val primaryFraction: Float = 0.50f,
    val isPreset: Boolean = false
)

/**
 * SharedPreferences-backed manager for Cockpit split-screen and app-replacement scenarios
 * («Карты + Музыка», «Навигатор + YouTube», «Яндекс Карты (1 окно)», plus custom user pairs).
 */
object SplitScreenPairPreferences {
    const val PREFS_NAME = "carlife_split_screen_pairs_prefs"
    const val KEY_PAIRS_JSON = "pairs_json"
    const val KEY_ACTIVE_PAIR_ID = "active_pair_id"
    const val SLOT_APP_MEDIA = "__cockpit_media__"
    const val PKG_2GIS = "ru.dublgis.dgismobile"
    const val PKG_YANDEX_MAPS = "ru.yandex.yandexmaps"
    const val PKG_YANDEX_NAVI = "ru.yandex.yandexnavi"
    const val PKG_YANDEX_MUSIC = "ru.yandex.music"
    const val PKG_SPOTIFY = "com.spotify.music"
    const val PKG_YOUTUBE = "com.google.android.youtube"

    private val defaultPairs = listOf(
        SplitScreenPair(
            id = "preset_2gis_media",
            name = "2ГИС + Медиа",
            primaryPackage = PKG_2GIS,
            primaryLabel = "2ГИС",
            secondaryPackage = SLOT_APP_MEDIA,
            secondaryLabel = "Медиа",
            primaryFraction = 0.55f,
            isPreset = true
        ),
        SplitScreenPair(
            id = "preset_2gis_youtube",
            name = "2ГИС + YouTube",
            primaryPackage = PKG_2GIS,
            primaryLabel = "2ГИС",
            secondaryPackage = PKG_YOUTUBE,
            secondaryLabel = "YouTube",
            primaryFraction = 0.55f,
            isPreset = true
        ),
        SplitScreenPair(
            id = "preset_ymaps_ymusic",
            name = "Карты + Музыка",
            primaryPackage = PKG_YANDEX_MAPS,
            primaryLabel = "Яндекс Карты",
            secondaryPackage = PKG_YANDEX_MUSIC,
            secondaryLabel = "Яндекс Музыка",
            primaryFraction = 0.55f,
            isPreset = true
        ),
        SplitScreenPair(
            id = "preset_ynavi_youtube",
            name = "Навигатор + YouTube",
            primaryPackage = PKG_YANDEX_NAVI,
            primaryLabel = "Яндекс Навигатор",
            secondaryPackage = PKG_YOUTUBE,
            secondaryLabel = "YouTube",
            primaryFraction = 0.50f,
            isPreset = true
        ),
        SplitScreenPair(
            id = "preset_ymaps_single",
            name = "Яндекс Карты",
            primaryPackage = PKG_YANDEX_MAPS,
            primaryLabel = "Яндекс Карты",
            secondaryPackage = "",
            secondaryLabel = "1 окно",
            primaryFraction = 1.0f,
            isPreset = true
        )
    )

    private val _pairs = MutableStateFlow(defaultPairs)
    val pairs: StateFlow<List<SplitScreenPair>> = _pairs.asStateFlow()

    private val _activePairId = MutableStateFlow<String?>(null)
    val activePairId: StateFlow<String?> = _activePairId.asStateFlow()

    private val _recentSlots = MutableStateFlow(
        SplitSlotCandidate(PKG_YANDEX_MAPS, "Яндекс Карты") to SplitSlotCandidate(PKG_YANDEX_MUSIC, "Яндекс Музыка")
    )
    val recentSlots: StateFlow<Pair<SplitSlotCandidate, SplitSlotCandidate>> = _recentSlots.asStateFlow()

    fun init(context: Context): List<SplitScreenPair> {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val rawJson = prefs.getString(KEY_PAIRS_JSON, null)
        val loaded = if (rawJson.isNullOrBlank()) {
            persistPairs(prefs, defaultPairs)
            defaultPairs
        } else {
            val parsed = parsePairs(rawJson)
            if (parsed.isEmpty()) {
                persistPairs(prefs, defaultPairs)
                defaultPairs
            } else {
                parsed
            }
        }
        _pairs.value = loaded
        _activePairId.value = prefs.getString(KEY_ACTIVE_PAIR_ID, null)
        return loaded
    }

    fun restoreDefaultPairs(context: Context?): List<SplitScreenPair> {
        val existingIds = _pairs.value.mapTo(HashSet()) { it.id }
        val merged = _pairs.value + defaultPairs.filterNot { it.id in existingIds }
        val resolved = merged.ifEmpty { defaultPairs }
        _pairs.value = resolved
        if (context != null) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            persistPairs(prefs, resolved)
        }
        return resolved
    }

    fun recordRecentApp(packageName: String, label: String) {
        if (packageName.isBlank()) return
        val candidate = SplitSlotCandidate(
            packageName = packageName.trim(),
            label = label.trim().ifBlank { packageName.trim() }
        )
        val (first, second) = _recentSlots.value
        if (first.packageName == candidate.packageName) {
            _recentSlots.value = candidate to second
        } else if (second.packageName == candidate.packageName) {
            _recentSlots.value = first to candidate
        } else {
            _recentSlots.value = candidate to first
        }
    }

    fun getCurrentPairForSaving(): SplitScreenPair {
        val active = _pairs.value.firstOrNull { it.id == _activePairId.value }
        if (active != null) {
            return active
        }
        val (first, second) = _recentSlots.value
        val pLabel = first.label.ifBlank { "Яндекс Карты" }
        val sLabel = second.label.ifBlank { "Музыка" }
        return SplitScreenPair(
            id = "custom_${System.currentTimeMillis()}",
            name = "$pLabel + $sLabel",
            primaryPackage = first.packageName,
            primaryLabel = pLabel,
            secondaryPackage = second.packageName,
            secondaryLabel = sLabel,
            primaryFraction = 0.50f,
            isPreset = false
        )
    }

    fun saveNewPair(
        context: Context?,
        name: String,
        primaryPackage: String,
        primaryLabel: String,
        secondaryPackage: String,
        secondaryLabel: String,
        primaryFraction: Float = 0.50f
    ): SplitScreenPair {
        val cleanPrimaryPkg = primaryPackage.trim()
        val cleanSecondaryPkg = secondaryPackage.trim()
        val cleanPrimaryLabel = primaryLabel.trim().ifBlank {
            if (cleanPrimaryPkg.isBlank()) "Кокпит" else cleanPrimaryPkg
        }
        val cleanSecondaryLabel = secondaryLabel.trim().ifBlank {
            if (cleanSecondaryPkg.isBlank()) "1 окно" else cleanSecondaryPkg
        }
        val defaultName = if (cleanSecondaryPkg.isBlank()) {
            cleanPrimaryLabel
        } else {
            "$cleanPrimaryLabel + $cleanSecondaryLabel"
        }
        val cleanName = name.trim().ifBlank { defaultName }
        val created = SplitScreenPair(
            id = "pair_${System.currentTimeMillis()}_${_pairs.value.size}",
            name = cleanName,
            primaryPackage = cleanPrimaryPkg,
            primaryLabel = cleanPrimaryLabel,
            secondaryPackage = cleanSecondaryPkg,
            secondaryLabel = cleanSecondaryLabel,
            primaryFraction = if (cleanSecondaryPkg.isBlank()) 1.0f else primaryFraction.coerceIn(0.35f, 0.70f),
            isPreset = false
        )
        val updated = listOf(created) + _pairs.value
        _pairs.value = updated
        if (context != null) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            persistPairs(prefs, updated)
        }
        return created
    }

    fun renamePair(context: Context?, pairId: String, newName: String): List<SplitScreenPair> {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return _pairs.value
        val updated = _pairs.value.map { pair ->
            if (pair.id == pairId) pair.copy(name = trimmed) else pair
        }
        _pairs.value = updated
        if (context != null) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            persistPairs(prefs, updated)
        }
        return updated
    }

    fun deletePair(context: Context?, pairId: String): List<SplitScreenPair> {
        val updated = _pairs.value.filterNot { it.id == pairId }
        _pairs.value = updated
        if (_activePairId.value == pairId) {
            _activePairId.value = null
        }
        if (context != null) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            persistPairs(prefs, updated)
            if (prefs.getString(KEY_ACTIVE_PAIR_ID, null) == pairId) {
                prefs.edit().remove(KEY_ACTIVE_PAIR_ID).commit()
            }
        }
        return updated
    }

    fun setActivePair(context: Context?, pairId: String?) {
        _activePairId.value = pairId
        if (context != null) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().apply {
                if (pairId == null) remove(KEY_ACTIVE_PAIR_ID) else putString(KEY_ACTIVE_PAIR_ID, pairId)
            }.commit()
        }
    }

    fun updatePairFraction(context: Context?, pairId: String, fraction: Float): List<SplitScreenPair> {
        val clamped = fraction.coerceIn(0.35f, 0.70f)
        val updated = _pairs.value.map { pair ->
            if (pair.id == pairId) pair.copy(primaryFraction = clamped) else pair
        }
        _pairs.value = updated
        if (context != null) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            persistPairs(prefs, updated)
        }
        return updated
    }

    fun clear(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        _pairs.value = defaultPairs
        _activePairId.value = null
        _recentSlots.value = SplitSlotCandidate(PKG_YANDEX_MAPS, "Яндекс Карты") to SplitSlotCandidate(PKG_YANDEX_MUSIC, "Яндекс Музыка")
    }

    private fun persistPairs(prefs: android.content.SharedPreferences, items: List<SplitScreenPair>) {
        val array = JSONArray()
        items.forEach { item ->
            array.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("name", item.name)
                    put("primaryPackage", item.primaryPackage)
                    put("primaryLabel", item.primaryLabel)
                    put("secondaryPackage", item.secondaryPackage)
                    put("secondaryLabel", item.secondaryLabel)
                    put("primaryFraction", item.primaryFraction.toDouble())
                    put("isPreset", item.isPreset)
                }
            )
        }
        prefs.edit().putString(KEY_PAIRS_JSON, array.toString()).commit()
    }

    private fun parsePairs(rawJson: String): List<SplitScreenPair> {
        return runCatching {
            val array = JSONArray(rawJson)
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val id = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
                    val name = obj.optString("name").takeIf { it.isNotBlank() } ?: continue
                    val pPkg = obj.optString("primaryPackage").trim()
                    val sPkg = obj.optString("secondaryPackage").trim()
                    if (pPkg.isBlank() && sPkg.isBlank()) continue
                    val pLabel = obj.optString("primaryLabel").takeIf { it.isNotBlank() } ?: if (pPkg.isBlank()) "Кокпит" else pPkg
                    val sLabel = obj.optString("secondaryLabel").takeIf { it.isNotBlank() } ?: if (sPkg.isBlank()) "1 окно" else sPkg
                    val fraction = obj.optDouble("primaryFraction", 0.50).toFloat().coerceIn(0.35f, 1.0f)
                    val isPreset = obj.optBoolean("isPreset", false)
                    add(
                        SplitScreenPair(
                            id = id,
                            name = name,
                            primaryPackage = pPkg,
                            primaryLabel = pLabel,
                            secondaryPackage = sPkg,
                            secondaryLabel = sLabel,
                            primaryFraction = fraction,
                            isPreset = isPreset
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }
}

object CarLifeViewportCalculator {
    const val BASE_WIDTH_PX = 1280
    const val BASE_HEIGHT_PX = 720
    const val DEFAULT_CONTROL_BAR_HEIGHT_DP = 0
    const val COMPACT_CONTROL_BAR_HEIGHT_DP = 0
    const val DEFAULT_CONTROL_BAR_HEIGHT_PX = 0
    const val COMPACT_CONTROL_BAR_HEIGHT_PX = 0
    const val EXPERIMENTAL_MIRROR_DPI = 384

    fun computeControlBarHeightPx(@Suppress("UNUSED_PARAMETER") totalHeightPx: Int): Int = 0

    fun computeMirrorDensityDpi(
        preset: MirrorDpiPreset,
        isMirroringMode: Boolean,
        standardMirrorDpi: Int = CockpitProjectionManager.MIRROR_VIRTUAL_DISPLAY_DPI
    ): Int = if (isMirroringMode && preset.overrideDpi != null) preset.overrideDpi else standardMirrorDpi

    fun computeMirrorDensityDpi(
        experimentalMirror384Dpi: Boolean,
        isMirroringMode: Boolean,
        standardMirrorDpi: Int = CockpitProjectionManager.MIRROR_VIRTUAL_DISPLAY_DPI
    ): Int = if (experimentalMirror384Dpi && isMirroringMode) EXPERIMENTAL_MIRROR_DPI else standardMirrorDpi

    /**
     * Resolves output frame dimensions when «Принудительный формат 16:9» is enabled vs disabled:
     * - When OFF: preserves base `(width, height)` as-is without forced 16:9 conversion.
     * - When ON: computes clean 16-aligned `16:9` height for `width` (keeping `1280×720` exact).
     */
    fun resolveOutputDimensions(
        width: Int,
        height: Int,
        force16by9Format: Boolean
    ): Pair<Int, Int> {
        val safeW = width.coerceIn(480, 3840)
        val safeH = height.coerceIn(272, 2160)
        if (!force16by9Format) {
            return safeW to safeH
        }
        val alignedW = ((safeW / 16) * 16).coerceIn(480, 3840)
        val raw16x9H = (alignedW * 9f / 16f).roundToInt()
        val alignedH = (((raw16x9H + 8) / 16) * 16).coerceIn(272, 2160)
        return alignedW to alignedH
    }

    fun computeWorkspaceGeometry(
        totalWidthPx: Int,
        totalHeightPx: Int,
        pinAppsWindowInCarLife: Boolean,
        isCarLifeContentActive: Boolean,
        force16by9Format: Boolean = false,
        controlBarHeightPx: Int = 0
    ): CarLifeWorkspaceGeometry {
        val safeTotalW = totalWidthPx.coerceAtLeast(1)
        val safeTotalH = totalHeightPx.coerceAtLeast(1)
        val safeBarH = controlBarHeightPx.coerceIn(0, (safeTotalH / 3).coerceAtLeast(0))
        val workspaceBottom = (safeTotalH - safeBarH).coerceAtLeast(1)

        val controlBarRect = LayoutRectPx(
            left = 0,
            top = workspaceBottom,
            right = safeTotalW,
            bottom = safeTotalH
        )

        val isAppsVisible = pinAppsWindowInCarLife || !isCarLifeContentActive
        val rawPanelW = if (isAppsVisible) {
            computeVwLeftPanelWidthPx(safeTotalW).coerceIn(0, safeTotalW / 2)
        } else {
            0
        }

        val appsPanelRect = LayoutRectPx(
            left = 0,
            top = 0,
            right = rawPanelW,
            bottom = workspaceBottom
        )

        val containerRect = LayoutRectPx(
            left = rawPanelW,
            top = 0,
            right = safeTotalW,
            bottom = workspaceBottom
        )

        val fittedRect = if (force16by9Format) {
            computeAspectFitRectInside(
                container = containerRect,
                contentWidth = 16,
                contentHeight = 9
            )
        } else {
            containerRect
        }

        return CarLifeWorkspaceGeometry(
            totalWidthPx = safeTotalW,
            totalHeightPx = safeTotalH,
            controlBarRect = controlBarRect,
            appsPanelRect = appsPanelRect,
            carLifeContainerRect = containerRect,
            aspectFittedContentRect = fittedRect,
            isAppsPanelPinned = pinAppsWindowInCarLife,
            isAppsPanelVisible = isAppsVisible,
            isForced16by9 = force16by9Format
        )
    }

    /**
     * Aspect-preserving non-cropping fit (`fit-center`) inside [container].
     * Never extends outside [container] and never crops source aspect ratio.
     */
    fun computeAspectFitRectInside(
        container: LayoutRectPx,
        contentWidth: Int,
        contentHeight: Int
    ): LayoutRectPx {
        val availW = container.width.coerceAtLeast(1)
        val availH = container.height.coerceAtLeast(1)
        val targetAspect = contentWidth.coerceAtLeast(1).toFloat() / contentHeight.coerceAtLeast(1).toFloat()
        val availAspect = availW.toFloat() / availH.toFloat()

        val fitW: Int
        val fitH: Int
        if (availAspect > targetAspect) {
            fitH = availH
            fitW = (availH * targetAspect).roundToInt().coerceIn(1, availW)
        } else {
            fitW = availW
            fitH = (availW / targetAspect).roundToInt().coerceIn(1, availH)
        }

        val left = container.left + ((availW - fitW) / 2)
        val top = container.top + ((availH - fitH) / 2)
        return LayoutRectPx(
            left = left,
            top = top,
            right = left + fitW,
            bottom = top + fitH
        )
    }

    /**
     * Partitions [containerRect] into non-overlapping left ([primaryPaneRect]) and right
     * ([secondaryPaneRect]) regions separated by [gapPx], respecting `1280×720` bounds
     * and any pinned side panel outside [containerRect].
     */
    fun computeSplitScreenBounds(
        containerRect: LayoutRectPx,
        primaryFraction: Float = 0.50f,
        gapPx: Int = 8
    ): SplitScreenWorkspaceGeometry {
        val safeW = containerRect.width.coerceAtLeast(16)
        val safeGap = gapPx.coerceIn(0, (safeW / 6).coerceAtLeast(0))
        val clampedFraction = primaryFraction.coerceIn(0.35f, 0.70f)
        val availW = (safeW - safeGap).coerceAtLeast(2)
        val primaryW = (availW * clampedFraction).roundToInt().coerceIn(1, availW - 1)
        val secondaryLeft = (containerRect.left + primaryW + safeGap).coerceAtMost(containerRect.right)
        return SplitScreenWorkspaceGeometry(
            containerRect = containerRect,
            primaryPaneRect = LayoutRectPx(
                left = containerRect.left,
                top = containerRect.top,
                right = containerRect.left + primaryW,
                bottom = containerRect.bottom
            ),
            secondaryPaneRect = LayoutRectPx(
                left = secondaryLeft,
                top = containerRect.top,
                right = containerRect.right,
                bottom = containerRect.bottom
            ),
            gapPx = safeGap,
            primaryFraction = clampedFraction
        )
    }
}
