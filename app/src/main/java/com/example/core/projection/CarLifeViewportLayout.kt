package com.example.core.projection

import android.content.Context
import com.example.feature.cockpit.computeVwLeftPanelWidthPx
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

/**
 * Reactive configuration for CarLife Cockpit & Phone workspace partitioning at base `1280×720`.
 */
data class CarLifeUiLayoutConfig(
    val pinAppsWindowInCarLife: Boolean = true,
    val baseWidthPx: Int = 1280,
    val baseHeightPx: Int = 720,
    val controlBarHeightDp: Int = 56
)

/**
 * SharedPreferences-backed store for [CarLifeUiLayoutConfig], including
 * «Фиксировать окно приложений в CarLife» ([CarLifeUiLayoutConfig.pinAppsWindowInCarLife]).
 */
object CarLifeUiLayoutPreferences {
    const val PREFS_NAME = "carlife_ui_layout_prefs"
    const val KEY_PIN_APPS_WINDOW_IN_CARLIFE = "pin_apps_window_in_carlife"

    private val _config = MutableStateFlow(CarLifeUiLayoutConfig())
    val config: StateFlow<CarLifeUiLayoutConfig> = _config.asStateFlow()

    fun init(context: Context): CarLifeUiLayoutConfig {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val loaded = CarLifeUiLayoutConfig(
            pinAppsWindowInCarLife = prefs.getBoolean(KEY_PIN_APPS_WINDOW_IN_CARLIFE, true)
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
 * 1) Fixed 4-button navigation control bar stays strictly outside/below the workspace (never overlaps content).
 * 2) When [isAppsPanelPinned] is true, the apps sidebar stays pinned on the left and [carLifeContainerRect]
 *    shrinks to the exact remaining area cleanly without cropping.
 * 3) When [isAppsPanelPinned] is false and CarLife content is active, [appsPanelRect] collapses (`width == 0`)
 *    and [carLifeContainerRect] expands to 100% of the workspace width up to [controlBarRect].
 */
data class CarLifeWorkspaceGeometry(
    val totalWidthPx: Int,
    val totalHeightPx: Int,
    val controlBarRect: LayoutRectPx,
    val appsPanelRect: LayoutRectPx,
    val carLifeContainerRect: LayoutRectPx,
    val aspectFittedContentRect: LayoutRectPx,
    val isAppsPanelPinned: Boolean,
    val isAppsPanelVisible: Boolean
)

object CarLifeViewportCalculator {
    const val BASE_WIDTH_PX = 1280
    const val BASE_HEIGHT_PX = 720
    const val DEFAULT_CONTROL_BAR_HEIGHT_PX = 56

    fun computeControlBarHeightPx(totalHeightPx: Int): Int {
        if (totalHeightPx <= 0) return DEFAULT_CONTROL_BAR_HEIGHT_PX
        if (totalHeightPx == BASE_HEIGHT_PX) return DEFAULT_CONTROL_BAR_HEIGHT_PX
        return ((totalHeightPx * DEFAULT_CONTROL_BAR_HEIGHT_PX) / BASE_HEIGHT_PX.toFloat())
            .roundToInt()
            .coerceIn(48, 72)
    }

    fun computeWorkspaceGeometry(
        totalWidthPx: Int,
        totalHeightPx: Int,
        pinAppsWindowInCarLife: Boolean,
        isCarLifeContentActive: Boolean,
        baseAspectWidth: Int = BASE_WIDTH_PX,
        baseAspectHeight: Int = BASE_HEIGHT_PX,
        controlBarHeightPx: Int = computeControlBarHeightPx(totalHeightPx)
    ): CarLifeWorkspaceGeometry {
        val safeTotalW = totalWidthPx.coerceAtLeast(1)
        val safeTotalH = totalHeightPx.coerceAtLeast(1)
        val safeBarH = controlBarHeightPx.coerceIn(1, (safeTotalH / 3).coerceAtLeast(1))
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

        val fittedRect = computeAspectFitRectInside(
            container = containerRect,
            contentWidth = baseAspectWidth.coerceAtLeast(1),
            contentHeight = baseAspectHeight.coerceAtLeast(1)
        )

        return CarLifeWorkspaceGeometry(
            totalWidthPx = safeTotalW,
            totalHeightPx = safeTotalH,
            controlBarRect = controlBarRect,
            appsPanelRect = appsPanelRect,
            carLifeContainerRect = containerRect,
            aspectFittedContentRect = fittedRect,
            isAppsPanelPinned = pinAppsWindowInCarLife,
            isAppsPanelVisible = isAppsVisible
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
