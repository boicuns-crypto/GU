package com.example.core.projection

import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.example.core.input.CarLifeAccessibilityService
import com.example.ui.theme.CockpitIcons
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.ThemePreferences
import com.example.ui.theme.resolveIsDarkTheme
import com.example.ui.theme.vwColors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Pure policy & geometry helpers for the floating "Кокпит" return button overlay.
 */
object FloatingCockpitOverlayPolicy {

    fun shouldShowPhoneOverlay(
        floatingCockpitButtonEnabled: Boolean,
        onlyWhenUsbConnected: Boolean = true,
        alwaysVisibleOutsideApp: Boolean = !onlyWhenUsbConnected,
        hasOverlayPermission: Boolean,
        isServiceActive: Boolean,
        isMainActivityVisible: Boolean,
        isUsbConnected: Boolean,
        isProjectionRunning: Boolean,
        hasExternalLaunchFromCockpit: Boolean,
        currentForegroundPackage: String?,
        isMediaProjectionPromptActive: Boolean = false
    ): Boolean {
        if (!floatingCockpitButtonEnabled || !hasOverlayPermission || !isServiceActive) {
            return false
        }
        if (isMainActivityVisible || isMediaProjectionPromptActive) {
            return false
        }
        if (CarLifeAccessibilityService.isMediaProjectionDialogPackage(currentForegroundPackage, null)) {
            return false
        }
        if (onlyWhenUsbConnected) {
            return isUsbConnected
        }
        return alwaysVisibleOutsideApp ||
            !onlyWhenUsbConnected ||
            isUsbConnected ||
            isProjectionRunning ||
            hasExternalLaunchFromCockpit
    }

    fun shouldShowVirtualDisplayOverlay(
        floatingCockpitButtonEnabled: Boolean,
        appMode: AppMode,
        isShizukuLauncherGridVisible: Boolean,
        pinAppsWindowInCarLife: Boolean,
        hasOverlayPermission: Boolean,
        onlyWhenUsbConnected: Boolean = true,
        isUsbConnected: Boolean = true
    ): Boolean {
        if (onlyWhenUsbConnected && !isUsbConnected) {
            return false
        }
        return floatingCockpitButtonEnabled &&
            hasOverlayPermission &&
            appMode == AppMode.SHIZUKU_COCKPIT &&
            !isShizukuLauncherGridVisible &&
            !pinAppsWindowInCarLife
    }

    fun resolveOverlayCoordinatesPx(
        xFraction: Float,
        yFraction: Float,
        containerWidthPx: Int,
        containerHeightPx: Int,
        overlayWidthPx: Int,
        overlayHeightPx: Int,
        marginPx: Int = 8
    ): Pair<Int, Int> {
        val minX = marginPx.coerceAtLeast(0)
        val minY = marginPx.coerceAtLeast(0)
        val maxX = (containerWidthPx - overlayWidthPx - minX).coerceAtLeast(minX)
        val maxY = (containerHeightPx - overlayHeightPx - minY).coerceAtLeast(minY)
        val spanX = (maxX - minX).coerceAtLeast(0)
        val spanY = (maxY - minY).coerceAtLeast(0)
        val fx = if (xFraction.isFinite()) xFraction.coerceIn(0f, 1f) else 0f
        val fy = if (yFraction.isFinite()) yFraction.coerceIn(0f, 1f) else 0f
        val xPx = (minX + (spanX * fx).roundToInt()).coerceIn(minX, maxX)
        val yPx = (minY + (spanY * fy).roundToInt()).coerceIn(minY, maxY)
        return xPx to yPx
    }

    fun normalizeOverlayCoordinates(
        xPx: Int,
        yPx: Int,
        containerWidthPx: Int,
        containerHeightPx: Int,
        overlayWidthPx: Int,
        overlayHeightPx: Int,
        marginPx: Int = 8
    ): Pair<Float, Float> {
        val minX = marginPx.coerceAtLeast(0)
        val minY = marginPx.coerceAtLeast(0)
        val maxX = (containerWidthPx - overlayWidthPx - minX).coerceAtLeast(minX)
        val maxY = (containerHeightPx - overlayHeightPx - minY).coerceAtLeast(minY)
        val spanX = maxX - minX
        val spanY = maxY - minY
        val fx = if (spanX <= 0) 0f else ((xPx - minX).toFloat() / spanX.toFloat()).coerceIn(0f, 1f)
        val fy = if (spanY <= 0) 0f else ((yPx - minY).toFloat() / spanY.toFloat()).coerceIn(0f, 1f)
        return fx to fy
    }
}

/**
 * Shared reactive state synchronizing `MainActivity`, `BridgeForegroundService`,
 * `CarLifeLauncherRepository`, and `CarLifeAccessibilityService` for the floating return pill.
 */
object FloatingCockpitOverlayState {
    private val _isMainActivityVisible = MutableStateFlow(false)
    val isMainActivityVisible: StateFlow<Boolean> = _isMainActivityVisible.asStateFlow()

    private val _hasExternalLaunchFromCockpit = MutableStateFlow(false)
    val hasExternalLaunchFromCockpit: StateFlow<Boolean> = _hasExternalLaunchFromCockpit.asStateFlow()

    private val _isMediaProjectionPromptActive = MutableStateFlow(false)
    val isMediaProjectionPromptActive: StateFlow<Boolean> = _isMediaProjectionPromptActive.asStateFlow()

    private val _returnToCockpitNonce = MutableStateFlow(0L)
    val returnToCockpitNonce: StateFlow<Long> = _returnToCockpitNonce.asStateFlow()

    private val _overlayPermissionRevision = MutableStateFlow(0L)
    val overlayPermissionRevision: StateFlow<Long> = _overlayPermissionRevision.asStateFlow()

    private val _overlayDetachedRevision = MutableStateFlow(0L)
    val overlayDetachedRevision: StateFlow<Long> = _overlayDetachedRevision.asStateFlow()

    fun setMainActivityVisible(visible: Boolean) {
        _isMainActivityVisible.value = visible
    }

    fun markExternalLaunchFromCockpit() {
        _hasExternalLaunchFromCockpit.value = true
    }

    fun clearExternalLaunchFromCockpit() {
        _hasExternalLaunchFromCockpit.value = false
    }

    fun setMediaProjectionPromptActive(active: Boolean) {
        _isMediaProjectionPromptActive.value = active
    }

    fun requestReturnToCockpit(): Long {
        var nextValue = 0L
        _returnToCockpitNonce.update { current ->
            nextValue = current + 1L
            nextValue
        }
        return nextValue
    }

    fun notifyOverlayPermissionChanged() {
        _overlayPermissionRevision.update { it + 1L }
    }

    fun notifyOverlayDetachedExternally() {
        _overlayDetachedRevision.update { it + 1L }
    }

    fun resetForTest() {
        _isMainActivityVisible.value = false
        _hasExternalLaunchFromCockpit.value = false
        _isMediaProjectionPromptActive.value = false
        _returnToCockpitNonce.value = 0L
        _overlayPermissionRevision.value = 0L
        _overlayDetachedRevision.value = 0L
    }
}

private class FloatingOverlayLifecycleOwner :
    LifecycleOwner,
    ViewModelStoreOwner,
    SavedStateRegistryOwner {

    private val registry = LifecycleRegistry(this)
    private val store = ViewModelStore()
    private val savedStateController = SavedStateRegistryController.create(this)
    private var destroyed = false

    override val lifecycle: Lifecycle
        get() = registry

    override val viewModelStore: ViewModelStore
        get() = store

    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateController.savedStateRegistry

    fun start() {
        if (destroyed || registry.currentState != Lifecycle.State.INITIALIZED) return
        runCatching {
            savedStateController.performRestore(null)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        runCatching {
            val state = registry.currentState
            if (state.isAtLeast(Lifecycle.State.RESUMED)) {
                registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            }
            if (registry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            }
            if (registry.currentState.isAtLeast(Lifecycle.State.CREATED)) {
                registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
            }
        }
        runCatching { store.clear() }
    }
}

/**
 * Draggable, non-focusable floating "Кокпит" button rendered over external apps via
 * `TYPE_APPLICATION_OVERLAY` on either the smartphone default display or a CarLife `VirtualDisplay`.
 *
 * Uses `FLAG_NOT_FOCUSABLE | FLAG_LAYOUT_IN_SCREEN` so it never steals keyboard/IME focus from
 * navigation apps while supporting smooth drag repositioning and instant 1-tap return to Cockpit.
 */
class FloatingCockpitOverlay(
    private val appContext: Context,
    private val isVirtualDisplay: Boolean = false,
    private val onClick: () -> Unit,
    private val onPositionChanged: ((Float, Float) -> Unit)? = null
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val usbConnectedState = MutableStateFlow(false)

    private var windowManager: WindowManager? = null
    private var rootContainer: DraggableOverlayContainer? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var lifecycleOwner: FloatingOverlayLifecycleOwner? = null
    private var attachedDisplayId: Int = Display.DEFAULT_DISPLAY
    private var attachedContext: Context? = null
    @Volatile
    private var hasDetachedExternally: Boolean = false

    val isShowing: Boolean
        get() = rootContainer != null && !hasDetachedExternally

    val rootView: View?
        get() = rootContainer

    fun show(
        display: Display,
        xFraction: Float,
        yFraction: Float,
        isUsbConnected: Boolean
    ): Boolean {
        usbConnectedState.value = isUsbConnected

        if (rootContainer != null &&
            attachedDisplayId == display.displayId &&
            !hasDetachedExternally
        ) {
            updatePositionFromConfig(xFraction, yFraction)
            return true
        }
        dismiss()
        hasDetachedExternally = false

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(appContext)) {
            Log.w(TAG, "Cannot show FloatingCockpitOverlay: SYSTEM_ALERT_WINDOW not granted")
            return false
        }

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
        }

        return runCatching {
            val baseDisplayCtx = if (display.displayId == Display.DEFAULT_DISPLAY) {
                appContext
            } else {
                appContext.createDisplayContext(display)
            }

            val configuredCtx = if (isVirtualDisplay) {
                val vdW = display.mode?.physicalWidth?.takeIf { it > 0 } ?: CockpitProjectionManager.DEFAULT_WIDTH
                val vdH = display.mode?.physicalHeight?.takeIf { it > 0 } ?: CockpitProjectionManager.DEFAULT_HEIGHT
                val targetDpi = CockpitProjectionManager.computeCockpitDensityDpi(encWidth = vdW)
                val densityScale = (targetDpi.toFloat() / 160f).coerceAtLeast(1f)
                val fixedConfig = Configuration(baseDisplayCtx.resources.configuration).apply {
                    densityDpi = targetDpi
                    fontScale = 1.0f
                    screenWidthDp = (vdW / densityScale).toInt().coerceAtLeast(320)
                    screenHeightDp = (vdH / densityScale).toInt().coerceAtLeast(240)
                    smallestScreenWidthDp = minOf(screenWidthDp, screenHeightDp)
                }
                runCatching { baseDisplayCtx.createConfigurationContext(fixedConfig) }.getOrElse { baseDisplayCtx }
            } else {
                baseDisplayCtx
            }

            val windowCtx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching {
                    configuredCtx.createWindowContext(display, overlayType, null)
                }.getOrElse { configuredCtx }
            } else {
                configuredCtx
            }

            val wm = windowCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val owner = FloatingOverlayLifecycleOwner().apply { start() }

            val composeView = ComposeView(windowCtx).apply {
                setViewTreeLifecycleOwner(owner)
                setViewTreeViewModelStoreOwner(owner)
                setViewTreeSavedStateRegistryOwner(owner)
                setContent {
                    val activeTheme by ThemePreferences.themeMode.collectAsState()
                    val usbActive by usbConnectedState.collectAsState()
                    MyApplicationTheme(themeMode = activeTheme) {
                        FloatingCockpitPill(
                            isUsbConnected = usbActive,
                            onClick = onClick
                        )
                    }
                }
            }

            val container = DraggableOverlayContainer(
                context = windowCtx,
                windowManager = wm,
                onDragCommitted = { fx, fy ->
                    onPositionChanged?.invoke(fx, fy)
                },
                onBoundsUpdated = {
                    repositionToSavedFractions()
                }
            ).apply {
                setViewTreeLifecycleOwner(owner)
                setViewTreeViewModelStoreOwner(owner)
                setViewTreeSavedStateRegistryOwner(owner)
                addView(
                    composeView,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT
                    )
                )
            }

            val (containerW, containerH) = resolveContainerSizePx(wm, windowCtx)
            val estWidth = dpToPx(windowCtx, COMPACT_BUTTON_SIZE_DP)
            val estHeight = dpToPx(windowCtx, COMPACT_BUTTON_SIZE_DP)
            val marginPx = dpToPx(windowCtx, 8f)
            val (initialX, initialY) = FloatingCockpitOverlayPolicy.resolveOverlayCoordinatesPx(
                xFraction = xFraction,
                yFraction = yFraction,
                containerWidthPx = containerW,
                containerHeightPx = containerH,
                overlayWidthPx = estWidth,
                overlayHeightPx = estHeight,
                marginPx = marginPx
            )

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = initialX
                y = initialY
                title = if (isVirtualDisplay) "JettaVS7_FloatingCockpit_VD" else "JettaVS7_FloatingCockpit_Phone"
            }

            wm.addView(container, params)
            windowManager = wm
            rootContainer = container
            layoutParams = params
            lifecycleOwner = owner
            attachedDisplayId = display.displayId
            attachedContext = windowCtx
            Log.i(TAG, "FloatingCockpitOverlay attached on display #${display.displayId} at ($initialX, $initialY)")
            true
        }.onFailure { e ->
            Log.w(TAG, "Failed to attach FloatingCockpitOverlay on display #${display.displayId}: ${e.message}")
            dismiss()
        }.getOrDefault(false)
    }

    fun updatePositionFromConfig(xFraction: Float, yFraction: Float) {
        val wm = windowManager ?: return
        val view = rootContainer ?: return
        val params = layoutParams ?: return
        val ctx = attachedContext ?: return
        val (containerW, containerH) = resolveContainerSizePx(wm, ctx)
        val viewW = view.width.takeIf { it > 0 } ?: dpToPx(ctx, COMPACT_BUTTON_SIZE_DP)
        val viewH = view.height.takeIf { it > 0 } ?: dpToPx(ctx, COMPACT_BUTTON_SIZE_DP)
        val marginPx = dpToPx(ctx, 8f)
        val (targetX, targetY) = FloatingCockpitOverlayPolicy.resolveOverlayCoordinatesPx(
            xFraction = xFraction,
            yFraction = yFraction,
            containerWidthPx = containerW,
            containerHeightPx = containerH,
            overlayWidthPx = viewW,
            overlayHeightPx = viewH,
            marginPx = marginPx
        )
        if (params.x != targetX || params.y != targetY) {
            params.x = targetX
            params.y = targetY
            runCatching { wm.updateViewLayout(view, params) }
        }
    }

    private fun repositionToSavedFractions() {
        val cfg = CarLifeUiLayoutPreferences.config.value
        updatePositionFromConfig(cfg.floatingCockpitPosXFraction, cfg.floatingCockpitPosYFraction)
    }

    fun dismiss() {
        val view = rootContainer
        val wm = windowManager
        val owner = lifecycleOwner
        rootContainer = null
        windowManager = null
        layoutParams = null
        lifecycleOwner = null
        attachedContext = null
        attachedDisplayId = Display.DEFAULT_DISPLAY
        if (view == null && wm == null && owner == null) return
        val teardown = {
            if (view != null && wm != null) {
                runCatching { wm.removeViewImmediate(view) }
                    .onFailure { runCatching { wm.removeView(view) } }
            }
            runCatching { owner?.destroy() }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            teardown()
        } else {
            mainHandler.post { teardown() }
        }
    }

    private inner class DraggableOverlayContainer(
        context: Context,
        private val windowManager: WindowManager,
        private val onDragCommitted: (Float, Float) -> Unit,
        private val onBoundsUpdated: () -> Unit
    ) : FrameLayout(context) {

        private val touchSlopPx = ViewConfiguration.get(context).scaledTouchSlop.toFloat().coerceAtLeast(8f)
        private var downRawX = 0f
        private var downRawY = 0f
        private var startParamX = 0
        private var startParamY = 0
        private var isDragging = false

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            val lp = (layoutParams as? WindowManager.LayoutParams) ?: return false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    startParamX = lp.x
                    startParamY = lp.y
                    isDragging = false
                    return false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dist = hypot((ev.rawX - downRawX).toDouble(), (ev.rawY - downRawY).toDouble())
                    if (dist > touchSlopPx) {
                        isDragging = true
                        return true
                    }
                    return false
                }
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL -> {
                    val wasDragging = isDragging
                    isDragging = false
                    return wasDragging
                }
            }
            return false
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val lp = (layoutParams as? WindowManager.LayoutParams) ?: return super.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    val (containerW, containerH) = resolveContainerSizePx(windowManager, context)
                    val viewW = width.takeIf { it > 0 } ?: dpToPx(context, COMPACT_BUTTON_SIZE_DP)
                    val viewH = height.takeIf { it > 0 } ?: dpToPx(context, COMPACT_BUTTON_SIZE_DP)
                    val marginPx = dpToPx(context, 8f)
                    val maxX = (containerW - viewW - marginPx).coerceAtLeast(marginPx)
                    val maxY = (containerH - viewH - marginPx).coerceAtLeast(marginPx)
                    val dx = (event.rawX - downRawX).roundToInt()
                    val dy = (event.rawY - downRawY).roundToInt()
                    lp.x = (startParamX + dx).coerceIn(marginPx, maxX)
                    lp.y = (startParamY + dy).coerceIn(marginPx, maxY)
                    runCatching { windowManager.updateViewLayout(this, lp) }
                    return true
                }
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL -> {
                    if (isDragging) {
                        val (containerW, containerH) = resolveContainerSizePx(windowManager, context)
                        val viewW = width.takeIf { it > 0 } ?: dpToPx(context, COMPACT_BUTTON_SIZE_DP)
                        val viewH = height.takeIf { it > 0 } ?: dpToPx(context, COMPACT_BUTTON_SIZE_DP)
                        val marginPx = dpToPx(context, 8f)
                        val (fx, fy) = FloatingCockpitOverlayPolicy.normalizeOverlayCoordinates(
                            xPx = lp.x,
                            yPx = lp.y,
                            containerWidthPx = containerW,
                            containerHeightPx = containerH,
                            overlayWidthPx = viewW,
                            overlayHeightPx = viewH,
                            marginPx = marginPx
                        )
                        onDragCommitted(fx, fy)
                    }
                    isDragging = false
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            if (rootContainer === this) {
                hasDetachedExternally = false
            }
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            if (rootContainer === this) {
                hasDetachedExternally = true
                if (!isVirtualDisplay) {
                    mainHandler.post {
                        FloatingCockpitOverlayState.notifyOverlayDetachedExternally()
                    }
                }
            }
        }

        override fun onConfigurationChanged(newConfig: Configuration?) {
            super.onConfigurationChanged(newConfig)
            post { onBoundsUpdated() }
        }
    }

    companion object {
        private const val TAG = "FloatingCockpitOverlay"
        private const val COMPACT_BUTTON_SIZE_DP = 48f

        private fun dpToPx(context: Context, dp: Float): Int =
            (dp * context.resources.displayMetrics.density).roundToInt().coerceAtLeast(1)

        private fun resolveContainerSizePx(wm: WindowManager, context: Context): Pair<Int, Int> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bounds = runCatching { wm.currentWindowMetrics.bounds }.getOrNull()
                if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                    return bounds.width() to bounds.height()
                }
            }
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            runCatching { wm.defaultDisplay?.getRealMetrics(dm) }
            if (dm.widthPixels > 0 && dm.heightPixels > 0) {
                return dm.widthPixels to dm.heightPixels
            }
            val fallback = context.resources.displayMetrics
            return fallback.widthPixels.coerceAtLeast(320) to fallback.heightPixels.coerceAtLeast(240)
        }
    }
}

@Composable
fun FloatingCockpitPill(
    isUsbConnected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val vw = MaterialTheme.vwColors
    val themeMode by ThemePreferences.themeMode.collectAsState()
    val isDark = resolveIsDarkTheme(themeMode)

    val containerBg = if (isDark) {
        Color(0xEB0E1520)
    } else {
        Color(0xF2F8FAFC)
    }
    val borderStrokeColor = if (isUsbConnected) {
        vw.statusActiveDot
    } else {
        vw.accentBlue
    }
    val dotColor = if (isUsbConnected) {
        vw.statusActiveDot
    } else {
        vw.accentBlue
    }

    Surface(
        onClick = onClick,
        modifier = modifier
            .size(48.dp)
            .testTag("floating_cockpit_return_button"),
        shape = CircleShape,
        color = containerBg,
        contentColor = borderStrokeColor,
        shadowElevation = 6.dp,
        border = BorderStroke(1.5.dp, borderStrokeColor)
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Icon(
                imageVector = CockpitIcons.AppsGrid,
                contentDescription = "Вернуться в Кокпит",
                tint = borderStrokeColor,
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(20.dp)
            )
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(7.dp)
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
        }
    }
}
