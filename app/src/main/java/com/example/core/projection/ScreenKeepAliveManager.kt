package com.example.core.projection

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.annotation.VisibleForTesting
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Selectable video frame scaling variants configured in «Параметры видеопотока H.264» (Settings):
 * 1. [FIT_NATIVE]: Variant 1 — Renders Cockpit/Shizuku natively at Head Unit resolution (`targetWidth × targetHeight`),
 *    and in Mirroring mode fits the smartphone screen `1:1` with zero cropping and zero vertical stretching.
 * 2. [CENTER_CROP_FULLSCREEN]: Variant 2 — Fills 100% of the Head Unit height & width in Mirroring mode without top/bottom
 *    black bars and without oval distortion (`1:1` uniform zoom, cropping only the extra 19.5:9 side margins where the
 *    camera cutout and navigation bar sit).
 */
enum class MirrorVideoScaleMode(
    val id: String,
    val shortTitle: String,
    val fullTitle: String,
    val description: String
) {
    FIT_NATIVE(
        id = "fit_native",
        shortTitle = "1. Кокпит / 1:1",
        fullTitle = "Вариант 1 • Кокпит на весь экран / Зеркало 1:1",
        description = "В режимах «Кокпит» и «Shizuku» рендерит лаунчер сразу в родном разрешении ГУ (100% экрана без полос). В режиме «Зеркало» передаёт весь экран смартфона 1:1 без обрезки краёв и без растягивания."
    ),
    CENTER_CROP_FULLSCREEN(
        id = "center_crop",
        shortTitle = "2. Без полос (Crop)",
        fullTitle = "Вариант 2 • Полный экран без полос (Умная обрезка краёв 1:1)",
        description = "Заполняет 100% высоты и ширины ГУ без чёрных полос сверху/снизу и без искажения пропорций (круги остаются круглыми): лишние боковые края 19.5:9 (область камеры и полоса навигации) аккуратно обрезаются."
    );

    companion object {
        fun fromId(id: String?): MirrorVideoScaleMode =
            entries.firstOrNull { it.id == id } ?: CENTER_CROP_FULLSCREEN
    }
}

/**
 * Persistent settings controlling display keep-awake, automatic 1% AMOLED physical brightness
 * on USB connect, automatic left-landscape rotation on USB connect, and screen-off survival
 * for Mirroring (`MediaProjection`) and USB Audio (`0x0003`).
 */
data class ScreenKeepAliveConfig(
    /**
     * Never stop `MediaProjection`, H.264 encoder, or `AudioPlaybackCapture` (`0x0003`)
     * when the physical phone display turns off; maintain CarLife keepalive heartbeat
     * and instantly recover video/audio on screen-on.
     */
    val keepAliveOnScreenOff: Boolean = true,
    /**
     * Maintains a tiny `1×1 px` non-touchable `TYPE_APPLICATION_OVERLAY` window with
     * `FLAG_KEEP_SCREEN_ON` while USB Mirroring is active so the display never times out
     * when third-party apps (2GIS, YouTube, Media Players) are open.
     */
    val keepScreenAwakeOverlay: Boolean = true,
    /**
     * Automatically dims ONLY the physical phone OLED panel (`screenBrightness = 0.01f`)
     * when the USB cable connects in Mirroring mode, and restores normal brightness
     * immediately when the USB cable is disconnected.
     */
    val dimPhoneScreenDuringMirroring: Boolean = true,
    /**
     * Automatically rotates the phone screen left (`ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE`)
     * when the USB cable connects in Mirroring mode, and restores normal system orientation
     * (`ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED`) when the USB cable is disconnected.
     */
    val autoRotateLeftOnUsb: Boolean = true,
    /**
     * Optional safety pulse: if the user accidentally presses the Power button during active
     * USB Mirroring, briefly wakes the screen so SurfaceFlinger continues rendering frames.
     */
    val autoWakeOnScreenOff: Boolean = false,
    /**
     * Automatically requests and starts `MediaProjection` screen broadcast when the USB accessory
     * connects (after [autoStartBroadcastDelayMs] ms).
     */
    val autoStartBroadcastOnUsb: Boolean = true,
    /**
     * Configurable delay (ms) between USB accessory attach and launching the `MediaProjection`
     * broadcast request (`0..5000 ms`).
     */
    val autoStartBroadcastDelayMs: Long = ScreenKeepAlivePreferences.DEFAULT_AUTO_START_BROADCAST_DELAY_MS,
    /**
     * Automatically confirms Android's «Весь экран» (`MediaProjection`) consent dialog
     * via `CarLifeAccessibilityService` during the armed request window so mirroring starts
     * hands-free when the USB cable connects.
     */
    val autoConfirmMediaProjection: Boolean = true,
    /**
     * Configurable delay (ms) before `CarLifeAccessibilityService` clicks «Весь экран» /
     * «Начать трансляцию» once the system MediaProjection dialog appears (`100..3000 ms`).
     */
    val autoConfirmTapDelayMs: Long = ScreenKeepAlivePreferences.DEFAULT_AUTO_CONFIRM_TAP_DELAY_MS,
    /**
     * Optional camera cutout fill while USB streaming is active.
     * Defaults to `false` so base 1280×720 rendering never enters the notch/camera cutout region.
     */
    val fillCameraCutoutOnUsb: Boolean = false,
    /**
     * Active H.264 video scaling / aspect-ratio variant across all Head Unit resolutions.
     * Defaults to [MirrorVideoScaleMode.FIT_NATIVE] (proportional fit without forced 16:9 cropping).
     */
    val videoScaleMode: MirrorVideoScaleMode = MirrorVideoScaleMode.FIT_NATIVE,
    /**
     * Allows automatic horizontal (`SENSOR_LANDSCAPE`) screen rotation specifically when YouTube
     * playback/window is active, restoring previous orientation as soon as YouTube exits.
     */
    val allowYouTubeRotation: Boolean = false
)

/**
 * Live runtime status of [ScreenKeepAliveManager] shown in diagnostics UI.
 */
data class ScreenKeepAliveState(
    val isPhoneScreenOff: Boolean = false,
    val isUsbConnected: Boolean = false,
    val isMirroringMode: Boolean = false,
    val isKeepAwakeOverlayActive: Boolean = false,
    val isDimmingActive: Boolean = false,
    val isAutoRotateLeftActive: Boolean = false,
    val isYouTubeRotationActive: Boolean = false,
    val hasOverlayPermission: Boolean = false,
    val screenOffCount: Int = 0,
    val statusSummary: String = "USB отключён • Обычный режим экрана"
)

/**
 * Pure computed overlay parameters for deterministic testing and window updates.
 */
internal data class ScreenOverlayPolicy(
    val shouldAttachOverlay: Boolean,
    val keepScreenOn: Boolean,
    val dimScreen: Boolean,
    val rotateLeft: Boolean,
    val rotateYouTube: Boolean = false,
    val targetBrightness: Float,
    val targetOrientation: Int
)

/**
 * SharedPreferences-backed reactive store for [ScreenKeepAliveConfig].
 */
object ScreenKeepAlivePreferences {
    private const val PREFS_NAME = "carlife_bridge_prefs"
    private const val KEY_KEEP_ALIVE_SCREEN_OFF = "screen_keep_alive_on_off"
    private const val KEY_KEEP_AWAKE_OVERLAY = "screen_keep_awake_overlay"
    private const val KEY_DIM_PHONE_SCREEN_USB = "screen_auto_dim_1pct_on_usb_v2"
    private const val KEY_AUTO_ROTATE_LEFT_USB = "screen_auto_rotate_left_on_usb"
    private const val KEY_AUTO_WAKE_SCREEN_OFF = "screen_auto_wake_on_off"
    private const val KEY_AUTO_START_BROADCAST_USB = "screen_auto_start_broadcast_on_usb"
    private const val KEY_AUTO_START_BROADCAST_DELAY_MS = "screen_auto_start_broadcast_delay_ms"
    private const val KEY_AUTO_CONFIRM_MP = "screen_auto_confirm_media_projection"
    private const val KEY_AUTO_CONFIRM_TAP_DELAY_MS = "screen_auto_confirm_tap_delay_ms"
    private const val KEY_FILL_CAMERA_CUTOUT_USB = "screen_fill_camera_cutout_on_usb"
    private const val KEY_VIDEO_SCALE_MODE = "mirror_video_scale_mode_v2"
    private const val KEY_ALLOW_YOUTUBE_ROTATION = "screen_allow_youtube_rotation"

    const val MIN_AUTO_START_BROADCAST_DELAY_MS = 0L
    const val MAX_AUTO_START_BROADCAST_DELAY_MS = 5_000L
    const val DEFAULT_AUTO_START_BROADCAST_DELAY_MS = 600L

    const val MIN_AUTO_CONFIRM_TAP_DELAY_MS = 100L
    const val MAX_AUTO_CONFIRM_TAP_DELAY_MS = 3_000L
    const val DEFAULT_AUTO_CONFIRM_TAP_DELAY_MS = 250L

    private val _config = MutableStateFlow(ScreenKeepAliveConfig())
    val config: StateFlow<ScreenKeepAliveConfig> = _config.asStateFlow()

    fun init(context: Context): ScreenKeepAliveConfig {
        val loaded = load(context)
        _config.value = loaded
        return loaded
    }

    fun load(context: Context): ScreenKeepAliveConfig {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val rawStartDelay = prefs.getLong(
            KEY_AUTO_START_BROADCAST_DELAY_MS,
            DEFAULT_AUTO_START_BROADCAST_DELAY_MS
        ).coerceIn(MIN_AUTO_START_BROADCAST_DELAY_MS, MAX_AUTO_START_BROADCAST_DELAY_MS)
        val rawTapDelay = prefs.getLong(
            KEY_AUTO_CONFIRM_TAP_DELAY_MS,
            DEFAULT_AUTO_CONFIRM_TAP_DELAY_MS
        ).coerceIn(MIN_AUTO_CONFIRM_TAP_DELAY_MS, MAX_AUTO_CONFIRM_TAP_DELAY_MS)
        return ScreenKeepAliveConfig(
            keepAliveOnScreenOff = prefs.getBoolean(KEY_KEEP_ALIVE_SCREEN_OFF, true),
            keepScreenAwakeOverlay = prefs.getBoolean(KEY_KEEP_AWAKE_OVERLAY, true),
            dimPhoneScreenDuringMirroring = prefs.getBoolean(KEY_DIM_PHONE_SCREEN_USB, true),
            autoRotateLeftOnUsb = prefs.getBoolean(KEY_AUTO_ROTATE_LEFT_USB, true),
            autoWakeOnScreenOff = prefs.getBoolean(KEY_AUTO_WAKE_SCREEN_OFF, false),
            autoStartBroadcastOnUsb = prefs.getBoolean(KEY_AUTO_START_BROADCAST_USB, true),
            autoStartBroadcastDelayMs = rawStartDelay,
            autoConfirmMediaProjection = prefs.getBoolean(KEY_AUTO_CONFIRM_MP, true),
            autoConfirmTapDelayMs = rawTapDelay,
            fillCameraCutoutOnUsb = prefs.getBoolean(KEY_FILL_CAMERA_CUTOUT_USB, false),
            videoScaleMode = MirrorVideoScaleMode.fromId(
                prefs.getString(KEY_VIDEO_SCALE_MODE, MirrorVideoScaleMode.FIT_NATIVE.id)
            ),
            allowYouTubeRotation = prefs.getBoolean(KEY_ALLOW_YOUTUBE_ROTATION, false)
        )
    }

    fun updateConfig(
        context: Context? = null,
        transform: (ScreenKeepAliveConfig) -> ScreenKeepAliveConfig
    ): ScreenKeepAliveConfig {
        val rawNext = transform(_config.value)
        val next = rawNext.copy(
            autoStartBroadcastDelayMs = rawNext.autoStartBroadcastDelayMs.coerceIn(
                MIN_AUTO_START_BROADCAST_DELAY_MS,
                MAX_AUTO_START_BROADCAST_DELAY_MS
            ),
            autoConfirmTapDelayMs = rawNext.autoConfirmTapDelayMs.coerceIn(
                MIN_AUTO_CONFIRM_TAP_DELAY_MS,
                MAX_AUTO_CONFIRM_TAP_DELAY_MS
            )
        )
        _config.value = next
        if (context != null) {
            save(context, next)
        }
        return next
    }

    fun clear(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_KEEP_ALIVE_SCREEN_OFF)
            .remove(KEY_KEEP_AWAKE_OVERLAY)
            .remove(KEY_DIM_PHONE_SCREEN_USB)
            .remove(KEY_AUTO_ROTATE_LEFT_USB)
            .remove(KEY_AUTO_WAKE_SCREEN_OFF)
            .remove(KEY_AUTO_START_BROADCAST_USB)
            .remove(KEY_AUTO_START_BROADCAST_DELAY_MS)
            .remove(KEY_AUTO_CONFIRM_MP)
            .remove(KEY_AUTO_CONFIRM_TAP_DELAY_MS)
            .remove(KEY_FILL_CAMERA_CUTOUT_USB)
            .remove(KEY_VIDEO_SCALE_MODE)
            .remove(KEY_ALLOW_YOUTUBE_ROTATION)
            .apply()
        _config.value = ScreenKeepAliveConfig()
    }

    private fun save(context: Context, cfg: ScreenKeepAliveConfig) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_KEEP_ALIVE_SCREEN_OFF, cfg.keepAliveOnScreenOff)
            .putBoolean(KEY_KEEP_AWAKE_OVERLAY, cfg.keepScreenAwakeOverlay)
            .putBoolean(KEY_DIM_PHONE_SCREEN_USB, cfg.dimPhoneScreenDuringMirroring)
            .putBoolean(KEY_AUTO_ROTATE_LEFT_USB, cfg.autoRotateLeftOnUsb)
            .putBoolean(KEY_AUTO_WAKE_SCREEN_OFF, cfg.autoWakeOnScreenOff)
            .putBoolean(KEY_AUTO_START_BROADCAST_USB, cfg.autoStartBroadcastOnUsb)
            .putLong(KEY_AUTO_START_BROADCAST_DELAY_MS, cfg.autoStartBroadcastDelayMs)
            .putBoolean(KEY_AUTO_CONFIRM_MP, cfg.autoConfirmMediaProjection)
            .putLong(KEY_AUTO_CONFIRM_TAP_DELAY_MS, cfg.autoConfirmTapDelayMs)
            .putBoolean(KEY_FILL_CAMERA_CUTOUT_USB, cfg.fillCameraCutoutOnUsb)
            .putString(KEY_VIDEO_SCALE_MODE, cfg.videoScaleMode.id)
            .putBoolean(KEY_ALLOW_YOUTUBE_ROTATION, cfg.allowYouTubeRotation)
            .apply()
    }
}

/**
 * Manages screen-off survival for Mirroring & `0x0003` audio, cross-app `FLAG_KEEP_SCREEN_ON`,
 * automatic AMOLED-safe 1% hardware brightness (`screenBrightness = 0.01f`), and automatic
 * left-landscape rotation (`ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE`) on USB cable connect —
 * restoring normal brightness and orientation immediately when the USB cable is disconnected.
 */
class ScreenKeepAliveManager(
    context: Context,
    private val onScreenOff: () -> Unit = {},
    private val onScreenOn: () -> Unit = {}
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    private val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager

    private val isStarted = AtomicBoolean(false)
    private val isReceiverRegistered = AtomicBoolean(false)

    @Volatile
    private var isServiceSessionActive: Boolean = false

    @Volatile
    private var isUsbConnected: Boolean = false

    @Volatile
    private var isMirroringMode: Boolean = false

    @Volatile
    private var isYouTubeForeground: Boolean = false

    private var keepAliveView: View? = null
    private var currentOverlayParams: WindowManager.LayoutParams? = null
    private var pendingRemoveRunnable: Runnable? = null
    @Volatile
    private var isPendingOverlayRemoval: Boolean = false
    private var screenOffCounter: Int = 0

    private val _state = MutableStateFlow(
        ScreenKeepAliveState(
            isPhoneScreenOff = !(powerManager?.isInteractive ?: true),
            hasOverlayPermission = canDrawOverlaysSafe()
        )
    )
    val state: StateFlow<ScreenKeepAliveState> = _state.asStateFlow()

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    screenOffCounter++
                    val cfg = ScreenKeepAlivePreferences.config.value
                    Log.i(
                        TAG,
                        "ACTION_SCREEN_OFF received (keepAlive=${cfg.keepAliveOnScreenOff}, autoWake=${cfg.autoWakeOnScreenOff}, usb=$isUsbConnected, mirror=$isMirroringMode)"
                    )
                    updateStateSnapshot(isScreenOff = true)
                    if (cfg.keepAliveOnScreenOff) {
                        onScreenOff()
                    }
                    if (cfg.autoWakeOnScreenOff && isUsbConnected && isMirroringMode) {
                        triggerBriefWakePulse()
                    }
                }

                Intent.ACTION_SCREEN_ON,
                Intent.ACTION_USER_PRESENT -> {
                    Log.i(TAG, "${intent.action} received — resuming live video/audio check")
                    updateStateSnapshot(isScreenOff = false)
                    onScreenOn()
                    applyCurrentConfig()
                }
            }
        }
    }

    fun start(
        isSessionActive: Boolean = true,
        isUsbConnected: Boolean = false,
        isMirroringMode: Boolean = false
    ) {
        this.isServiceSessionActive = isSessionActive
        this.isUsbConnected = isUsbConnected
        this.isMirroringMode = isMirroringMode
        if (isStarted.compareAndSet(false, true)) {
            registerScreenReceiverIfNeeded()
        }
        applyCurrentConfig()
    }

    fun updateSessionState(
        isSessionActive: Boolean,
        isUsbConnected: Boolean,
        isMirroringMode: Boolean,
        isYouTubeActive: Boolean = this.isYouTubeForeground
    ) {
        this.isServiceSessionActive = isSessionActive
        this.isUsbConnected = isUsbConnected
        this.isMirroringMode = isMirroringMode
        this.isYouTubeForeground = isYouTubeActive
        applyCurrentConfig()
    }

    fun setYouTubeActive(active: Boolean) {
        if (this.isYouTubeForeground != active) {
            this.isYouTubeForeground = active
            applyCurrentConfig()
        }
    }

    fun applyCurrentConfig() {
        val cfg = ScreenKeepAlivePreferences.config.value
        val hasOverlayPerm = canDrawOverlaysSafe()
        val policy = computeOverlayPolicy(
            config = cfg,
            isSessionActive = isServiceSessionActive,
            isUsbConnected = isUsbConnected,
            isMirroringMode = isMirroringMode,
            hasOverlayPermission = hasOverlayPerm,
            isYouTubeActive = isYouTubeForeground
        )

        runOnMain {
            if (!policy.shouldAttachOverlay) {
                removeOverlayWindowLocked(immediate = false)
            } else {
                attachOrUpdateOverlayWindowLocked(policy)
            }
            val attached = keepAliveView != null && !isPendingOverlayRemoval
            updateStateSnapshot(
                isScreenOff = !(powerManager?.isInteractive ?: true),
                hasOverlayPerm = hasOverlayPerm,
                overlayActive = attached && policy.keepScreenOn,
                dimActive = attached && policy.dimScreen,
                rotateLeftActive = attached && policy.rotateLeft,
                youtubeRotationActive = attached && policy.rotateYouTube
            )
        }
    }

    @Suppress("DEPRECATION")
    fun triggerBriefWakePulse() {
        val pm = powerManager ?: return
        runCatching {
            val wakePulse = pm.newWakeLock(
                PowerManager.SCREEN_DIM_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "CarLifeBridge::MirrorAutoWakePulse"
            )
            wakePulse.setReferenceCounted(false)
            wakePulse.acquire(1_500L)
            mainHandler.postDelayed({
                runCatching {
                    if (wakePulse.isHeld) wakePulse.release()
                }
            }, 1_600L)
        }.onFailure { e ->
            Log.w(TAG, "Auto-wake pulse unavailable: ${e.message}")
        }
    }

    fun stop() {
        isServiceSessionActive = false
        isUsbConnected = false
        isMirroringMode = false
        isYouTubeForeground = false
        isStarted.set(false)
        if (isReceiverRegistered.compareAndSet(true, false)) {
            runCatching { appContext.unregisterReceiver(screenReceiver) }
        }
        runOnMain {
            removeOverlayWindowLocked(immediate = true)
            updateStateSnapshot(
                isScreenOff = !(powerManager?.isInteractive ?: true),
                overlayActive = false,
                dimActive = false,
                rotateLeftActive = false,
                youtubeRotationActive = false
            )
        }
    }

    private fun registerScreenReceiverIfNeeded() {
        if (isReceiverRegistered.compareAndSet(false, true)) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            runCatching {
                ContextCompat.registerReceiver(
                    appContext,
                    screenReceiver,
                    filter,
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
            }.onFailure { e ->
                isReceiverRegistered.set(false)
                Log.w(TAG, "Failed to register screen state receiver: ${e.message}")
            }
        }
    }

    private fun attachOrUpdateOverlayWindowLocked(policy: ScreenOverlayPolicy) {
        val wm = windowManager ?: return
        pendingRemoveRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingRemoveRunnable = null
        isPendingOverlayRemoval = false
        val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        if (policy.keepScreenOn) {
            flags = flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        }

        val existingView = keepAliveView
        val existingParams = currentOverlayParams
        if (existingView != null && existingParams != null) {
            if (existingParams.flags != flags ||
                existingParams.screenBrightness != policy.targetBrightness ||
                existingParams.screenOrientation != policy.targetOrientation ||
                existingParams.alpha != 1.0f
            ) {
                existingParams.alpha = 1.0f
                existingParams.flags = flags
                existingParams.screenBrightness = policy.targetBrightness
                existingParams.screenOrientation = policy.targetOrientation
                runCatching {
                    wm.updateViewLayout(existingView, existingParams)
                }.onFailure { e ->
                    Log.w(TAG, "updateViewLayout failed for 1x1 screen overlay: ${e.message}")
                }
            }
            return
        }

        val params = WindowManager.LayoutParams(
            1,
            1,
            windowType,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            // Transparent 1x1 view with alpha=1f guarantees WindowManager respects
            // both screenBrightness (0.01f) and screenOrientation (LANDSCAPE) on Android 14-16
            // while remaining 100% invisible on both phone and MediaProjection stream.
            alpha = 1.0f
            screenBrightness = policy.targetBrightness
            screenOrientation = policy.targetOrientation
        }

        val view = View(appContext).apply {
            setBackgroundColor(Color.TRANSPARENT)
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        runCatching {
            wm.addView(view, params)
            keepAliveView = view
            currentOverlayParams = params
            Log.i(
                TAG,
                "Attached 1x1 USB Mirroring overlay (dim=${policy.dimScreen}, rotateLeft=${policy.rotateLeft}, keepOn=${policy.keepScreenOn})"
            )
        }.onFailure { e ->
            Log.w(TAG, "Failed to attach 1x1 screen overlay: ${e.message}")
            keepAliveView = null
            currentOverlayParams = null
        }
    }

    private fun removeOverlayWindowLocked(immediate: Boolean = false) {
        val wm = windowManager ?: return
        val view = keepAliveView ?: return
        val params = currentOverlayParams
        pendingRemoveRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingRemoveRunnable = null

        // Reset brightness, keep-screen-on, and orientation FIRST, then allow One UI
        // WindowManager a brief commit window before detaching the 1x1 overlay.
        if (params != null) {
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON.inv()
            params.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            params.screenOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            params.alpha = 0.0f
            runCatching { wm.updateViewLayout(view, params) }
        }

        if (immediate) {
            isPendingOverlayRemoval = false
            runCatching { wm.removeViewImmediate(view) }
                .onFailure { runCatching { wm.removeView(view) } }
            keepAliveView = null
            currentOverlayParams = null
            Log.i(TAG, "Removed 1x1 USB Mirroring overlay — normal brightness and orientation restored")
            return
        }

        isPendingOverlayRemoval = true
        val removeTask = Runnable {
            pendingRemoveRunnable = null
            if (!isPendingOverlayRemoval || keepAliveView !== view) return@Runnable
            isPendingOverlayRemoval = false
            runCatching { wm.removeViewImmediate(view) }
                .onFailure { runCatching { wm.removeView(view) } }
            if (keepAliveView === view) {
                keepAliveView = null
                currentOverlayParams = null
            }
            Log.i(TAG, "Removed 1x1 USB Mirroring overlay after reset commit — normal brightness and orientation restored")
        }
        pendingRemoveRunnable = removeTask
        mainHandler.postDelayed(removeTask, RESTORE_COMMIT_DELAY_MS)
    }

    private fun updateStateSnapshot(
        isScreenOff: Boolean,
        hasOverlayPerm: Boolean = canDrawOverlaysSafe(),
        overlayActive: Boolean = (keepAliveView != null && !isPendingOverlayRemoval) &&
            isUsbConnected &&
            isMirroringMode &&
            ScreenKeepAlivePreferences.config.value.keepScreenAwakeOverlay,
        dimActive: Boolean = (keepAliveView != null && !isPendingOverlayRemoval) &&
            isUsbConnected &&
            isMirroringMode &&
            ScreenKeepAlivePreferences.config.value.dimPhoneScreenDuringMirroring,
        rotateLeftActive: Boolean = (keepAliveView != null && !isPendingOverlayRemoval) &&
            isUsbConnected &&
            isMirroringMode &&
            ScreenKeepAlivePreferences.config.value.autoRotateLeftOnUsb,
        youtubeRotationActive: Boolean = (keepAliveView != null && !isPendingOverlayRemoval) &&
            isServiceSessionActive &&
            isYouTubeForeground &&
            ScreenKeepAlivePreferences.config.value.allowYouTubeRotation
    ) {
        val cfg = ScreenKeepAlivePreferences.config.value
        val needsOverlay = cfg.keepScreenAwakeOverlay ||
            cfg.dimPhoneScreenDuringMirroring ||
            cfg.autoRotateLeftOnUsb ||
            cfg.allowYouTubeRotation
        val summary = when {
            isScreenOff && cfg.keepAliveOnScreenOff ->
                "Экран погашен • Зеркало и звук 0x0003 удерживаются (KeepAlive)"
            isScreenOff ->
                "Экран погашен"
            !hasOverlayPerm && needsOverlay ->
                "Выдайте разрешение Overlay для автояркости 1% и автоповорота влево по USB"
            youtubeRotationActive ->
                "YouTube активен • Разрешён альбомный поворот (sensorLandscape)"
            dimActive && rotateLeftActive ->
                "USB подключён • Яркость телефона 1% (на ГУ 100%) • Экран повёрнут влево"
            dimActive ->
                "USB подключён • Яркость телефона 1% (на ГУ 100%)"
            rotateLeftActive ->
                "USB подключён • Экран повёрнут влево (альбомно)"
            overlayActive ->
                "USB подключён • Экран удерживается активным"
            isUsbConnected && !isMirroringMode ->
                "USB подключён • Обычный режим экрана (активно только в режиме «Зеркало»)"
            else ->
                "USB отключён • Обычный режим экрана и ориентации"
        }
        _state.value = ScreenKeepAliveState(
            isPhoneScreenOff = isScreenOff,
            isUsbConnected = isUsbConnected,
            isMirroringMode = isMirroringMode,
            isKeepAwakeOverlayActive = overlayActive,
            isDimmingActive = dimActive,
            isAutoRotateLeftActive = rotateLeftActive,
            isYouTubeRotationActive = youtubeRotationActive,
            hasOverlayPermission = hasOverlayPerm,
            screenOffCount = screenOffCounter,
            statusSummary = summary
        )
    }

    private fun canDrawOverlaysSafe(): Boolean =
        runCatching { Settings.canDrawOverlays(appContext) }.getOrDefault(false)

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runCatching { block() }.onFailure { Log.w(TAG, "runOnMain error: ${it.message}") }
        } else {
            mainHandler.post {
                runCatching { block() }.onFailure { Log.w(TAG, "runOnMain error: ${it.message}") }
            }
        }
    }

    companion object {
        private const val TAG = "ScreenKeepAliveMgr"
        const val MIN_OLED_BRIGHTNESS = 0.01f
        private const val RESTORE_COMMIT_DELAY_MS = 120L

        @VisibleForTesting
        internal fun computeOverlayPolicy(
            config: ScreenKeepAliveConfig,
            isSessionActive: Boolean,
            isUsbConnected: Boolean,
            isMirroringMode: Boolean,
            hasOverlayPermission: Boolean,
            isYouTubeActive: Boolean = false
        ): ScreenOverlayPolicy {
            val activeUsbMirroring = isSessionActive && isUsbConnected && isMirroringMode
            val keepScreenOn = activeUsbMirroring && config.keepScreenAwakeOverlay
            val dimScreen = activeUsbMirroring && config.dimPhoneScreenDuringMirroring
            val rotateLeft = activeUsbMirroring && config.autoRotateLeftOnUsb
            val rotateYouTube = isSessionActive && config.allowYouTubeRotation && isYouTubeActive
            val shouldAttach = hasOverlayPermission && (keepScreenOn || dimScreen || rotateLeft || rotateYouTube)
            val targetOrientation = when {
                rotateYouTube -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                rotateLeft -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
            return ScreenOverlayPolicy(
                shouldAttachOverlay = shouldAttach,
                keepScreenOn = keepScreenOn,
                dimScreen = dimScreen,
                rotateLeft = rotateLeft,
                rotateYouTube = rotateYouTube,
                targetBrightness = if (dimScreen) {
                    MIN_OLED_BRIGHTNESS
                } else {
                    WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                },
                targetOrientation = targetOrientation
            )
        }

        fun resolveActivityScreenOrientation(
            config: ScreenKeepAliveConfig,
            isYouTubeActive: Boolean
        ): Int = if (config.allowYouTubeRotation && isYouTubeActive) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }

        fun shouldApplyDisplayCutoutFill(
            fillCameraCutoutOnUsb: Boolean,
            isUsbConnected: Boolean,
            isStreamingOrProjecting: Boolean
        ): Boolean = fillCameraCutoutOnUsb && isUsbConnected && isStreamingOrProjecting

        fun shouldApplyShizukuNoCutoutOverlay(
            fillCameraCutoutOnUsb: Boolean,
            isUsbConnected: Boolean,
            isStreamingOrProjecting: Boolean,
            isMirroringMode: Boolean,
            isShizukuReady: Boolean
        ): Boolean = fillCameraCutoutOnUsb &&
            isUsbConnected &&
            isStreamingOrProjecting &&
            isMirroringMode &&
            isShizukuReady
    }
}
