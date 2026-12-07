package com.example.core.projection

import android.content.Context
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Build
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
    private val savedController = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle
        get() = registry

    override val viewModelStore: ViewModelStore
        get() = store

    override val savedStateRegistry: SavedStateRegistry
        get() = savedController.savedStateRegistry

    fun start() {
        savedController.performRestore(null)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    fun stop() {
        registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        store.clear()
    }
}

/**
 * Floating 4-button system navigation bar anchored strictly at the bottom strip
 * `[0, workspaceBottom, totalWidth, totalHeight]` on the Head Unit `VirtualDisplay`
 * while an external app runs via Shizuku so it never overlaps app content.
 */
class ShizukuSystemBarOverlay(
    private val appContext: Context,
    private val onMicClick: () -> Unit,
    private val onRecentsClick: () -> Unit,
    private val onHomeClick: () -> Unit,
    private val onBackClick: () -> Unit
) {
    private var displayWindowManager: WindowManager? = null
    private var overlayView: ComposeView? = null
    private var lifecycleOwner: SystemBarOverlayLifecycleOwner? = null
    private var attachedDisplayId: Int = Display.INVALID_DISPLAY
    private var attachedWidthPx: Int = 0
    private var attachedBarHeightPx: Int = 0
    private var attachedBarTopPx: Int = 0

    val rootView: View?
        get() = overlayView

    fun show(
        display: Display,
        totalWidthPx: Int,
        barTopPx: Int,
        barHeightPx: Int
    ) {
        val targetDisplayId = display.displayId
        if (overlayView != null &&
            attachedDisplayId == targetDisplayId &&
            attachedWidthPx == totalWidthPx &&
            attachedBarTopPx == barTopPx &&
            attachedBarHeightPx == barHeightPx
        ) {
            return
        }
        dismiss()

        try {
            val dm = appContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            val displayContext = appContext.createDisplayContext(display)
            val wm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val winCtx = displayContext.createWindowContext(
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    null
                )
                winCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            } else {
                displayContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            } ?: (dm?.let { displayContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager })

            if (wm == null) {
                Log.w(TAG, "WindowManager unavailable for ShizukuSystemBarOverlay on VD #$targetDisplayId")
                return
            }

            val owner = SystemBarOverlayLifecycleOwner().apply { start() }
            val composeView = ComposeView(displayContext).apply {
                setViewTreeLifecycleOwner(owner)
                setViewTreeViewModelStoreOwner(owner)
                setViewTreeSavedStateRegistryOwner(owner)
                setContent {
                    val activeThemeMode by ThemePreferences.themeMode.collectAsState()
                    MyApplicationTheme(themeMode = activeThemeMode) {
                        CarLifeSystemControlBar(
                            onMicClick = onMicClick,
                            onRecentsClick = onRecentsClick,
                            onHomeClick = onHomeClick,
                            onBackClick = onBackClick,
                            barHeight = barHeightPx.dp,
                            respectNavigationBarInsets = false
                        )
                    }
                }
            }

            val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }

            val params = WindowManager.LayoutParams(
                totalWidthPx,
                barHeightPx,
                windowType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 0
                y = barTopPx
            }

            wm.addView(composeView, params)
            displayWindowManager = wm
            overlayView = composeView
            lifecycleOwner = owner
            attachedDisplayId = targetDisplayId
            attachedWidthPx = totalWidthPx
            attachedBarTopPx = barTopPx
            attachedBarHeightPx = barHeightPx
            Log.i(TAG, "ShizukuSystemBarOverlay shown (${totalWidthPx}x$barHeightPx at y=$barTopPx) on VD #$targetDisplayId")
        } catch (e: Throwable) {
            Log.w(TAG, "Failed to attach ShizukuSystemBarOverlay on VD #$targetDisplayId: ${e.message}")
            dismiss()
        }
    }

    fun dismiss() {
        val wm = displayWindowManager
        val view = overlayView
        val owner = lifecycleOwner
        displayWindowManager = null
        overlayView = null
        lifecycleOwner = null
        attachedDisplayId = Display.INVALID_DISPLAY
        attachedWidthPx = 0
        attachedBarTopPx = 0
        attachedBarHeightPx = 0

        if (wm != null && view != null) {
            runCatching { wm.removeViewImmediate(view) }.onFailure {
                runCatching { wm.removeView(view) }
            }
        }
        runCatching { owner?.stop() }
    }

    companion object {
        private const val TAG = "ShizukuSysBarOverlay"
    }
}
