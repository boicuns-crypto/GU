package com.example.core.projection

import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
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
import com.example.ui.components.CarLifeSystemControlBar
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.ThemePreferences

private class SystemBarOverlayLifecycleOwner :
    LifecycleOwner,
    ViewModelStoreOwner,
    SavedStateRegistryOwner {

    private val registry = LifecycleRegistry(this)
    private val store = ViewModelStore()
    private val savedStateController = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle
        get() = registry

    override val viewModelStore: ViewModelStore
        get() = store

    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateController.savedStateRegistry

    fun start() {
        savedStateController.performRestore(null)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    fun destroy() {
        registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        store.clear()
    }
}

/**
 * Fixed non-focusable `WindowManager` bottom overlay bar rendered onto `VirtualDisplay`
 * in `SHIZUKU_COCKPIT` mode while a third-party app is foregrounded, guaranteeing the
 * 4-button navigation strip (Mic, Recents |||, Home, Back) stays strictly on top without
 * covering interactive app bounds (Freeform apps resize to stop above this bar).
 */
class ShizukuSystemBarOverlay(
    private val appContext: Context,
    private val onMicClick: () -> Unit,
    private val onRecentsClick: () -> Unit,
    private val onHomeClick: () -> Unit,
    private val onBackClick: () -> Unit
) {
    private var windowManager: WindowManager? = null
    private var composeView: ComposeView? = null
    private var lifecycleOwner: SystemBarOverlayLifecycleOwner? = null
    private var attachedDisplayId: Int = Display.DEFAULT_DISPLAY
    private var attachedWidthPx: Int = 0
    private var attachedBarHeightPx: Int = 0

    val isShowing: Boolean
        get() = composeView != null

    val rootView: View?
        get() = composeView

    fun show(
        display: Display,
        displayWidthPx: Int = CarLifeViewportCalculator.BASE_WIDTH_PX,
        displayHeightPx: Int = CarLifeViewportCalculator.BASE_HEIGHT_PX,
        barHeightPx: Int = CarLifeViewportCalculator.computeControlBarHeightPx(displayHeightPx)
    ): Boolean {
        if (composeView != null &&
            attachedDisplayId == display.displayId &&
            attachedWidthPx == displayWidthPx &&
            attachedBarHeightPx == barHeightPx
        ) {
            return true
        }
        dismiss()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(appContext)) {
            Log.w(TAG, "Cannot show ShizukuSystemBarOverlay: SYSTEM_ALERT_WINDOW not granted")
            return false
        }

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
        }

        return runCatching {
            val baseDisplayCtx = appContext.createDisplayContext(display)
            val fixedConfig = Configuration(baseDisplayCtx.resources.configuration).apply {
                densityDpi = CockpitProjectionManager.FIXED_VIRTUAL_DISPLAY_DPI
                screenWidthDp = displayWidthPx
                screenHeightDp = barHeightPx
                smallestScreenWidthDp = minOf(displayWidthPx, barHeightPx)
            }
            val configCtx = runCatching {
                baseDisplayCtx.createConfigurationContext(fixedConfig)
            }.getOrElse { baseDisplayCtx }

            val windowCtx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching {
                    configCtx.createWindowContext(display, overlayType, null)
                }.getOrElse { configCtx }
            } else {
                configCtx
            }

            val wm = windowCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val owner = SystemBarOverlayLifecycleOwner().apply { start() }

            val view = ComposeView(windowCtx).apply {
                setViewTreeLifecycleOwner(owner)
                setViewTreeViewModelStoreOwner(owner)
                setViewTreeSavedStateRegistryOwner(owner)
                setContent {
                    val activeTheme by ThemePreferences.themeMode.collectAsState()
                    MyApplicationTheme(themeMode = activeTheme) {
                        CarLifeSystemControlBar(
                            onMicClick = onMicClick,
                            onRecentsClick = onRecentsClick,
                            onHomeClick = onHomeClick,
                            onBackClick = onBackClick,
                            barHeight = barHeightPx.dp,
                            respectSystemBottomInsets = false
                        )
                    }
                }
            }

            val yPos = (displayHeightPx - barHeightPx).coerceAtLeast(0)
            val params = WindowManager.LayoutParams(
                displayWidthPx,
                barHeightPx,
                overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 0
                y = yPos
                title = "JettaVS7_SystemNav_Overlay"
            }

            wm.addView(view, params)
            windowManager = wm
            composeView = view
            lifecycleOwner = owner
            attachedDisplayId = display.displayId
            attachedWidthPx = displayWidthPx
            attachedBarHeightPx = barHeightPx
            Log.i(TAG, "ShizukuSystemBarOverlay shown (${displayWidthPx}x$barHeightPx @ y=$yPos) on VD #${display.displayId}")
            true
        }.onFailure { e ->
            Log.w(TAG, "Failed to attach ShizukuSystemBarOverlay on VD #${display.displayId}: ${e.message}")
            dismiss()
        }.getOrDefault(false)
    }

    fun dismiss() {
        val view = composeView
        val wm = windowManager
        val owner = lifecycleOwner
        composeView = null
        windowManager = null
        lifecycleOwner = null
        attachedDisplayId = Display.DEFAULT_DISPLAY
        attachedWidthPx = 0
        attachedBarHeightPx = 0
        if (view != null && wm != null) {
            runCatching { wm.removeViewImmediate(view) }
        }
        runCatching { owner?.destroy() }
    }

    companion object {
        private const val TAG = "ShizukuSysBarOverlay"
    }
}
