package com.example.core.projection

import android.content.Context
import com.example.feature.cockpit.computeVwLeftPanelWidthPx
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
 */
object CarLifeUiLayoutPreferences {
    const val PREFS_NAME = "carlife_ui_layout_prefs"
    const val KEY_PIN_APPS_WINDOW_IN_CARLIFE = "pin_apps_window_in_carlife"
    const val KEY_FORCE_16_BY_9_FORMAT = "force_16_by_9_format"
    const val KEY_EXPERIMENTAL_MIRROR_384_DPI = "experimental_mirror_384_dpi"
    const val KEY_MIRROR_DPI_PRESET = "mirror_dpi_preset"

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
        val loaded = CarLifeUiLayoutConfig(
            pinAppsWindowInCarLife = prefs.getBoolean(KEY_PIN_APPS_WINDOW_IN_CARLIFE, true),
            force16by9Format = prefs.getBoolean(KEY_FORCE_16_BY_9_FORMAT, false),
            mirrorDpiPreset = preset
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
 * 1) Fixed 4-button system control bar ([controlBarRect]) always sits at `[0, workspaceBottom, totalW, totalH]`
 *    without overlapping apps sidebar or CarLife content.
 * 2) When [isAppsPanelPinned] is true, the apps sidebar stays pinned on the left and [carLifeContainerRect]
 *    shrinks to the exact remaining area cleanly without cropping.
 * 3) When [isAppsPanelPinned] is false and CarLife content is active, [appsPanelRect] collapses (`width == 0`)
 *    and [carLifeContainerRect] expands right up to the top edge of the fixed 4-button control bar.
 * 4) When [force16by9Format] is true, [aspectFittedContentRect] forces a strict `16:9` container inside
 *    [carLifeContainerRect] without crossing pinned panels or control bar and without camera cutout;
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

object CarLifeViewportCalculator {
    const val BASE_WIDTH_PX = 1280
    const val BASE_HEIGHT_PX = 720
    const val DEFAULT_CONTROL_BAR_HEIGHT_DP = 56
    const val COMPACT_CONTROL_BAR_HEIGHT_DP = 48
    const val DEFAULT_CONTROL_BAR_HEIGHT_PX = 56
    const val COMPACT_CONTROL_BAR_HEIGHT_PX = 48
    const val EXPERIMENTAL_MIRROR_DPI = 384

    fun computeControlBarHeightPx(totalHeightPx: Int): Int =
        if (totalHeightPx in 1..520) COMPACT_CONTROL_BAR_HEIGHT_PX else DEFAULT_CONTROL_BAR_HEIGHT_PX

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
        controlBarHeightPx: Int = computeControlBarHeightPx(totalHeightPx)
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
}
