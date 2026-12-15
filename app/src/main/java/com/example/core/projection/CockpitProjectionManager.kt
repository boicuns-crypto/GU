package com.example.core.projection

import android.app.Activity
import android.app.Presentation
import android.content.Context
import android.content.Intent
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.Log
import android.content.res.Configuration
import android.view.Display
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.ViewGroup
import android.view.WindowManager
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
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
import com.example.core.carlife.CarLifeHardKeyPacket
import com.example.core.carlife.CarLifeTouchPacket
import com.example.core.input.CarLifeAccessibilityService
import com.example.core.input.TouchSettingsPreferences
import com.example.core.shizuku.CarLifeShizukuManager
import com.example.feature.cockpit.AppLaunchMode
import com.example.feature.cockpit.CarLifeAppLauncherScreen
import com.example.feature.cockpit.CarLifeLauncherRepository
import com.example.feature.cockpit.CockpitUiStateController
import com.example.feature.cockpit.MediaControllerRepository
import com.example.feature.cockpit.MediaPlayerController
import com.example.feature.cockpit.VW_LEFT_PANEL_WIDTH_PX
import com.example.feature.cockpit.computeVwLeftPanelWidthPx
import com.example.protocol.carlife.CarLifeFrameCodec
import com.example.protocol.carlife.CarLifeHardKey
import com.example.protocol.carlife.CarLifeTouchDecoder
import com.example.protocol.carlife.SteeringWheelAction
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.ThemePreferences
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

/**
 * Holds the single-use [MediaProjection] consent result (`resultCode` + `data` [Intent])
 * from Android 14–16 screen capture prompt as well as active projection lifecycle & diagnostic state.
 *
 * On Android 14+, the `Intent` token is strictly single-use: [consumeToken] clears `resultData`
 * immediately upon calling `mediaProjectionManager.getMediaProjection(...)`.
 */
object MediaProjectionTokenStore {
    @Volatile
    var resultCode: Int = Activity.RESULT_CANCELED
        private set

    @Volatile
    var resultData: Intent? = null
        private set

    private val _hasPendingToken = MutableStateFlow(false)
    val hasPendingToken: StateFlow<Boolean> = _hasPendingToken.asStateFlow()

    private val _isProjectionActive = MutableStateFlow(false)
    val isProjectionActive: StateFlow<Boolean> = _isProjectionActive.asStateFlow()

    private val _hasValidToken = MutableStateFlow(false)
    val hasValidToken: StateFlow<Boolean> = _hasValidToken.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _statusDetail = MutableStateFlow("Разрешение MediaProjection («Весь экран») не выдано")
    val statusDetail: StateFlow<String> = _statusDetail.asStateFlow()

    @Synchronized
    fun saveToken(code: Int, data: Intent?) {
        if (code == Activity.RESULT_OK && data != null) {
            resultCode = code
            resultData = Intent(data)
            _hasPendingToken.value = true
            _hasValidToken.value = true
            _lastError.value = null
            _statusDetail.value = "Одноразовый токен «Весь экран» получен"
        }
    }

    /**
     * Atomically extracts and clears the single-use `resultData` [Intent] so it is NEVER reused
     * on Android 14–16 after calling `getMediaProjection(...)`.
     */
    @Synchronized
    fun consumeToken(): Pair<Int, Intent>? {
        val code = resultCode
        val data = resultData
        if (code != Activity.RESULT_OK || data == null) {
            return null
        }
        val copy = Intent(data)
        resultCode = Activity.RESULT_CANCELED
        resultData = null
        _hasPendingToken.value = false
        _hasValidToken.value = _isProjectionActive.value
        _statusDetail.value = "Одноразовый токен передан в MediaProjection"
        return code to copy
    }

    @Synchronized
    fun setActiveProjection(
        active: Boolean,
        detail: String? = null,
        error: String? = null
    ) {
        _isProjectionActive.value = active
        _hasValidToken.value = active || (_hasPendingToken.value && resultData != null)
        if (error != null) {
            _lastError.value = error
        } else if (active) {
            _lastError.value = null
        }
        _statusDetail.value = detail ?: if (active) {
            "MediaProjection активен (Весь экран)"
        } else {
            error ?: "MediaProjection не активен"
        }
    }

    @Synchronized
    fun recordError(errorMessage: String) {
        _lastError.value = errorMessage
        _statusDetail.value = errorMessage
    }

    @Synchronized
    fun clearToken(reason: String? = null) {
        resultCode = Activity.RESULT_CANCELED
        resultData = null
        _hasPendingToken.value = false
        _isProjectionActive.value = false
        _hasValidToken.value = false
        if (reason != null) {
            _lastError.value = reason
            _statusDetail.value = reason
        } else {
            _statusDetail.value = "Токен MediaProjection сброшен"
        }
    }
}

/**
 * Persistent SharedPreferences store for the selected [AppMode] so reconnecting USB AOA or restarting
 * the Activity/Service never silently resets `MIRRORING` or `SHIZUKU_COCKPIT` back to `COCKPIT`.
 */
object AppModePreferences {
    private const val PREFS_NAME = "carlife_bridge_prefs"
    private const val KEY_APP_MODE = "selected_app_mode"

    fun saveAppMode(context: Context, mode: AppMode) {
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_APP_MODE, mode.id)
                .commit()
        }
    }

    fun loadAppMode(context: Context): AppMode {
        if (com.example.core.config.AppEditionConfig.isMirrorOnly) {
            return AppMode.MIRRORING
        }
        val savedId = runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_APP_MODE, null)
        }.getOrNull()
        return AppMode.fromId(savedId)
    }

    fun clear(context: Context) {
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_APP_MODE)
                .commit()
        }
    }
}

/**
 * Главный режим работы приложения:
 * - [COCKPIT]: Виртуальный экран (`VirtualDisplay` + `CockpitPresentation`), тач `0x0006` идёт строго в `decorView.dispatchTouchEvent`.
 * - [MIRRORING]: Зеркалирование экрана телефона (`MediaProjection` без `Presentation`), тач `0x0006` идёт строго через `CarLifeAccessibilityService`.
 * - [SHIZUKU_COCKPIT]: Второй экран (`VirtualDisplay` 1280×720@30fps VBR 160 dpi) с запуском любых приложений через Shizuku (`am start --display`) и тачем через `InputManager`.
 */
enum class AppMode(
    val id: String,
    val title: String,
    val subtitle: String
) {
    COCKPIT(
        id = "cockpit",
        title = "Кокпит (Стандартный)",
        subtitle = "Лаунчер ГУ на VirtualDisplay (Presentation). Тач 0x0006 идёт строго в Presentation.decorView без AccessibilityService."
    ),
    MIRRORING(
        id = "mirroring",
        title = "Зеркалирование (Экран телефона)",
        subtitle = "Прямой захват экрана смартфона (MediaProjection, 1280×720@30fps). Тач 0x0006 идёт строго через службу Спец. возможностей JETTA Connect."
    ),
    SHIZUKU_COCKPIT(
        id = "shizuku_cockpit",
        title = "Кокпит + Shizuku (Второй экран)",
        subtitle = "VirtualDisplay (1280×720@30fps, 160 dpi) + запуск Яндекс Карт/Навигатора/YouTube через Shizuku (--display) и прямой тач через InputManager."
    );

    companion object {
        fun fromId(id: String?): AppMode =
            entries.firstOrNull { it.id == id } ?: MIRRORING
    }
}

/**
 * Selectable video input source for the H.264 `MediaCodec` pipeline:
 * - [SCREEN_MIRRORING]: Direct `MediaProjection` mirroring of the smartphone screen without `Presentation`.
 * - [VIRTUAL_DISPLAY]: Captures `VirtualDisplay` / `MediaProjection` + CarLife Launcher UI (`CockpitPresentation`).
 * - [CANVAS_TEST_CARD]: Draws a bright 30fps synthetic test card directly onto `MediaCodec.createInputSurface()` without `VirtualDisplay`.
 */
enum class VideoSourceMode(
    val id: String,
    val title: String,
    val subtitle: String
) {
    SCREEN_MIRRORING(
        id = "screen_mirroring",
        title = "Зеркалирование экрана (MediaProjection)",
        subtitle = "Прямой захват реального экрана смартфона (1280×720@30fps, 2000 kbps) без Presentation + тач через AccessibilityService"
    ),
    VIRTUAL_DISPLAY(
        id = "virtual_display",
        title = "Виртуальный экран (VD + Лаунчер)",
        subtitle = "Захват VirtualDisplay / MediaProjection + оверлей лаунчера JETTA Connect (Presentation)"
    ),
    CANVAS_TEST_CARD(
        id = "canvas_test_card",
        title = "Тест-карта (Canvas)",
        subtitle = "Прямая отрисовка 30 fps в inputSurface без VirtualDisplay (JETTA VS7 TEST + время + FRAME #)"
    );

    companion object {
        fun fromId(id: String?): VideoSourceMode =
            entries.firstOrNull { it.id == id } ?: SCREEN_MIRRORING
    }
}

/**
 * Fit-center content rectangle of the smartphone screen inside the encoded H.264 frame (`encWidth × encHeight`).
 */
data class FitCenterContentRect(
    val contentOffsetX: Float = 0f,
    val contentOffsetY: Float = 0f,
    val contentWidth: Float = 1280f,
    val contentHeight: Float = 720f
)

/**
 * Live telemetry of the Video Source + Hardware H.264 MediaCodec + Touch Injection pipeline.
 */
data class ProjectionPipelineStats(
    val isRunning: Boolean = false,
    val appMode: AppMode = AppMode.MIRRORING,
    val videoSourceMode: VideoSourceMode = VideoSourceMode.SCREEN_MIRRORING,
    val usingMediaProjection: Boolean = false,
    val isMediaProjectionFgsActive: Boolean = false,
    val virtualDisplayId: Int = Display.DEFAULT_DISPLAY,
    val virtualDisplayDpi: Int = CockpitProjectionManager.MIRROR_VIRTUAL_DISPLAY_DPI,
    val mediaProjectionState: String = "Ожидает разрешения («Весь экран»)",
    val lastMediaProjectionError: String? = null,
    val width: Int = 1280,
    val height: Int = 720,
    val fps: Int = 30,
    val actualFps: Float = 0f,
    val idrPerSec: Float = 0f,
    val activeEncoderProfile: String = "AVCProfileBaseline+Level3+VBR",
    val isLowLatencyEncoderActive: Boolean = false,
    val isPhoneScreenOff: Boolean = false,
    val droppedVideoPFrames: Long = 0L,
    val phoneScreenWidth: Int = 0,
    val phoneScreenHeight: Int = 0,
    val isPhoneLandscape: Boolean = false,
    val contentOffsetX: Float = 0f,
    val contentOffsetY: Float = 0f,
    val contentWidth: Float = 1280f,
    val contentHeight: Float = 720f,
    val bitRateMbps: Int = 2,
    val bitRateKbps: Int = 2000,
    val encodedNalFrames: Long = 0L,
    val encodedBytes: Long = 0L,
    val lastIdrBytes: Int = 0,
    val spsPpsConfigured: Boolean = false,
    val injectedTouches: Long = 0L,
    val lastTouchPoint: Pair<Float, Float>? = null,
    val lastTouchDiagnostic: String = "Ожидание касаний 0x0006",
    val activeCockpitWidget: String = "Зеркалирование экрана (MediaProjection) готово",
    val statusMessage: String = "Зеркалирование экрана (1280×720 @ 2.0 Мбит/с, VBR 30fps, AOA 20B)"
)

/**
 * Core 2 (`:core:projection`):
 * - Hardware H.264 `MediaCodec` (`COLOR_FormatSurface`) that immediately emits Packet #1 (`SPS+PPS`
 *   with `BUFFER_FLAG_CODEC_CONFIG`) followed by Packet #2 (`SPS+PPS+IDR` keyframe) into channel `0x0002`.
 * - Supports both `MediaProjection` full-screen mirroring and a guaranteed 33ms (30fps)
 *   `Canvas`-to-`Surface` Launcher generator so the Head Unit NEVER hangs at "Connecting... 90%"
 *   even if `MediaProjection` has not yet been started or `VirtualDisplay` has not rendered a frame.
 */
class CockpitProjectionManager(
    context: Context,
    private val onEncodedVideoNal: (nalBytes: ByteArray, timestampMs: Long, isKeyFrame: Boolean) -> Unit,
    private val onVideoIdleHeartbeat: (timestampMs: Long) -> Unit = {},
    private val onMediaProjectionStopped: () -> Unit = {},
    private val externalScope: CoroutineScope = CoroutineScope(
        SupervisorJob() +
            Dispatchers.Default +
            CoroutineExceptionHandler { _, t ->
                Log.w(TAG, "Projection scope error: ${t.message}")
            }
    )
) {
    private val appContext = context.applicationContext
    private val displayManager = appContext.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private val mediaProjectionManager =
        appContext.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var mediaProjection: MediaProjection? = null
    private var mediaProjectionCallback: MediaProjection.Callback? = null
    private var mediaCodec: MediaCodec? = null
    private var encoderInputSurface: Surface? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var virtualDisplayWidth: Int = 0
    private var virtualDisplayHeight: Int = 0
    private var virtualDisplayDpi: Int = 0
    private var virtualDisplayIsMirrorOnly: Boolean = false
    private var virtualDisplayFlags: Int = 0
    private var cockpitPresentation: CockpitPresentation? = null
    private var shizukuLeftPanelOverlay: ShizukuLeftPanelOverlay? = null
    private var floatingCockpitVdOverlay: FloatingCockpitOverlay? = null
    @Volatile
    internal var isShizukuLauncherGridVisible: Boolean = true
    private var shizukuTouchDownTarget: ShizukuTouchTarget = ShizukuTouchTarget.NONE
    @Volatile
    internal var shizukuLeftPanelViewForTesting: android.view.View? = null
    private var encoderDrainJob: Job? = null
    private var canvasFeederJob: Job? = null
    private var mirroringCockpitAttachJob: Job? = null

    private val projectionMutex = Mutex()
    private val isEncoding = AtomicBoolean(false)
    private val lastCongestionIdrRequestMs = AtomicLong(0L)
    private val isDisplayListenerRegistered = AtomicBoolean(false)

    // Dedicated high-priority H.264 drain thread so encoder frames never wait behind Dispatchers.IO tasks
    private val encoderDrainDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread({
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY) }
            runnable.run()
        }, "CarLifeH264DrainThread").apply {
            isDaemon = true
            priority = Thread.MAX_PRIORITY
        }
    }.asCoroutineDispatcher()

    @Volatile
    private var lastKnownScreenSize: Pair<Int, Int>? = null

    @Volatile
    private var lastMirrorTouchStatsUpdateMs: Long = 0L

    @Volatile
    private var isPhoneScreenOffFlag: Boolean = false

    @Volatile
    private var lastConfiguredLowLatency: Boolean = false

    @Volatile
    private var fullScreenGlScaler: FullScreenMirrorGlScaler? = null

    private var lastCockpitMoveX: Float = Float.NaN
    private var lastCockpitMoveY: Float = Float.NaN
    private var lastShizukuMoveX: Float = Float.NaN
    private var lastShizukuMoveY: Float = Float.NaN
    private var lastPresentedTapUpElapsedMs: Long = 0L
    private var lastPresentedTapUpX: Float = Float.NaN
    private var lastPresentedTapUpY: Float = Float.NaN

    @Volatile
    internal var isMirrorTouchSequenceActive: Boolean = false

    @Volatile
    var appMode: AppMode = AppMode.MIRRORING

    @Volatile
    var videoSourceMode: VideoSourceMode = VideoSourceMode.SCREEN_MIRRORING

    @Volatile
    var appLaunchMode: AppLaunchMode = AppLaunchMode.SCREEN_MIRRORING
        private set

    /**
     * In [AppMode.MIRRORING], defaults to `false` so the Head Unit shows the full [CockpitPresentation] app;
     * switches to `true` when launching an app or split-screen pair to broadcast `Display.DEFAULT_DISPLAY`.
     */
    @Volatile
    var isMirroringPhoneScreenBroadcast: Boolean = false
        internal set

    /**
     * Android 14–16 FGS gate: must be `true` (set by `BridgeForegroundService.promoteToForeground()`)
     * before consuming the single-use `resultData` Intent in `getMediaProjection(...)`.
     * Defaults to `true` for standalone unit tests; `BridgeForegroundService` initializes it to `false`
     * until `startForeground(..., FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)` succeeds.
     */
    @Volatile
    var isMediaProjectionFgsReady: Boolean = true
        private set

    @Volatile
    private var lastConfiguredEncoderProfile: String = "AVCProfileBaseline+Level3+VBR"

    private val defaultDisplayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY || appMode != AppMode.MIRRORING) return
            refreshPhysicalScreenOrientation(requestSyncOnChange = isMirroringPhoneScreenBroadcast)
        }
    }

    private fun registerDisplayListenerIfNeeded() {
        if (isDisplayListenerRegistered.compareAndSet(false, true)) {
            runCatching {
                displayManager.registerDisplayListener(defaultDisplayListener, mainHandler)
            }.onFailure {
                isDisplayListenerRegistered.set(false)
            }
        }
    }

    private fun unregisterDisplayListenerIfNeeded() {
        if (isDisplayListenerRegistered.compareAndSet(true, false)) {
            runCatching { displayManager.unregisterDisplayListener(defaultDisplayListener) }
        }
    }

    fun recalculatePhysicalScreenBounds(requestSyncOnChange: Boolean = true) {
        lastKnownScreenSize = null
        refreshPhysicalScreenOrientation(requestSyncOnChange = requestSyncOnChange)
    }

    private fun isMirroringCockpitActive(): Boolean =
        appMode == AppMode.MIRRORING && !isMirroringPhoneScreenBroadcast

    private fun activeMirrorScaleMode(): MirrorVideoScaleMode {
        if (isMirroringCockpitActive()) {
            return MirrorVideoScaleMode.FIT_NATIVE
        }
        val scaler = fullScreenGlScaler
        if (scaler == null || !scaler.isInitialized) return MirrorVideoScaleMode.FIT_NATIVE
        return FullScreenMirrorGlScaler.scaleModeForForce16by9(
            CarLifeUiLayoutPreferences.config.value.force16by9Format
        )
    }

    private fun computeMirrorContentRect(
        encWidth: Int,
        encHeight: Int,
        screenWidth: Int,
        screenHeight: Int
    ): FitCenterContentRect = FullScreenMirrorGlScaler.computeActiveContentRect(
        encWidth = encWidth,
        encHeight = encHeight,
        screenWidth = screenWidth,
        screenHeight = screenHeight,
        scaleMode = activeMirrorScaleMode()
    )

    private fun refreshPhysicalScreenOrientation(requestSyncOnChange: Boolean) {
        val currentSize = CarLifeAccessibilityService.instance?.getPhysicalScreenSize()
            ?: CarLifeAccessibilityService.computePhysicalScreenSize(appContext)
        val prev = lastKnownScreenSize
        val currentStats = _stats.value
        fullScreenGlScaler?.updateGeometry(
            newTargetWidth = currentStats.width.coerceAtLeast(1),
            newTargetHeight = currentStats.height.coerceAtLeast(1),
            newPhoneWidth = currentSize.first,
            newPhoneHeight = currentSize.second,
            newScaleMode = activeMirrorScaleMode()
        )
        if (prev != currentSize) {
            lastKnownScreenSize = currentSize
            _stats.update { current ->
                val fitRect = computeMirrorContentRect(
                    encWidth = current.width.coerceAtLeast(1),
                    encHeight = current.height.coerceAtLeast(1),
                    screenWidth = currentSize.first,
                    screenHeight = currentSize.second
                )
                current.copy(
                    phoneScreenWidth = currentSize.first,
                    phoneScreenHeight = currentSize.second,
                    isPhoneLandscape = currentSize.first > currentSize.second,
                    contentOffsetX = fitRect.contentOffsetX,
                    contentOffsetY = fitRect.contentOffsetY,
                    contentWidth = fitRect.contentWidth,
                    contentHeight = fitRect.contentHeight
                )
            }
            if (requestSyncOnChange && prev != null && isVideoChannelReadyForStreaming) {
                requestEncoderSyncFrameOnly()
            }
        }
    }

    private fun requestEncoderSyncFrameOnly() {
        val codec = mediaCodec ?: return
        runCatching {
            val syncParams = Bundle().apply {
                putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            }
            codec.setParameters(syncParams)
        }
    }

    fun setMediaProjectionFgsReady(ready: Boolean) {
        isMediaProjectionFgsReady = ready
        _stats.update { it.copy(isMediaProjectionFgsActive = ready) }
    }

    init {
        CarLifeUiLayoutPreferences.init(appContext)
        CarLifeLauncherRepository.virtualDisplayDimensionsProvider = {
            val st = _stats.value
            st.width.coerceAtLeast(DEFAULT_WIDTH) to st.height.coerceAtLeast(DEFAULT_HEIGHT)
        }
        CarLifeLauncherRepository.onFallbackToPhoneScreen = {
            if (_stats.value.usingMediaProjection && appMode == AppMode.MIRRORING) {
                mainHandler.post {
                    beginMirroringPhoneScreenBroadcast()
                }
            }
        }
        CarLifeLauncherRepository.onMirroringPhoneBroadcastRequested = {
            if (appMode == AppMode.MIRRORING && (!isMirroringPhoneScreenBroadcast || cockpitPresentation != null)) {
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    beginMirroringPhoneScreenBroadcast()
                } else {
                    isMirroringPhoneScreenBroadcast = true
                    mainHandler.post {
                        beginMirroringPhoneScreenBroadcast()
                    }
                }
            }
        }
        CarLifeLauncherRepository.onShizukuAppLaunchedOnVirtualDisplay = {
            if (appMode == AppMode.SHIZUKU_COCKPIT) {
                mainHandler.post {
                    onExternalAppShownInShizukuMode()
                }
            }
        }
        externalScope.launch {
            CarLifeUiLayoutPreferences.config.collect { cfg ->
                if (appMode == AppMode.SHIZUKU_COCKPIT && !isShizukuLauncherGridVisible) {
                    mainHandler.post {
                        syncShizukuOverlaysAndTaskBounds(cfg.pinAppsWindowInCarLife, cfg.force16by9Format)
                    }
                } else if (appMode == AppMode.MIRRORING && isEncoding.get()) {
                    syncMirroringScaleConfig(cfg.force16by9Format)
                }
            }
        }
    }

    /**
     * Switches an active [AppMode.MIRRORING] session from [CockpitPresentation] into live
     * smartphone screen broadcasting (`Display.DEFAULT_DISPLAY`) without tearing down the
     * `VirtualDisplay` or `MediaProjection` token.
     */
    fun beginMirroringPhoneScreenBroadcast(): Boolean {
        if (appMode != AppMode.MIRRORING) return false
        isMirroringPhoneScreenBroadcast = true
        mirroringCockpitAttachJob?.cancel()
        mirroringCockpitAttachJob = null
        presentationRefreshJob?.cancel()
        presentationRefreshJob = null
        dismissPresentationSafely()
        resetTouchState()
        val layoutCfg = CarLifeUiLayoutPreferences.config.value
        val force16by9 = layoutCfg.force16by9Format
        val st = _stats.value
        val safeW = st.width.coerceAtLeast(DEFAULT_WIDTH)
        val safeH = st.height.coerceAtLeast(DEFAULT_HEIGHT)
        val targetMirrorDpi = CarLifeViewportCalculator.computeMirrorDensityDpi(
            preset = layoutCfg.mirrorDpiPreset,
            isMirroringMode = true
        )
        val activeVd = virtualDisplay
        if (activeVd != null && virtualDisplayDpi != targetMirrorDpi) {
            runCatching {
                activeVd.resize(safeW, safeH, targetMirrorDpi)
                virtualDisplayWidth = safeW
                virtualDisplayHeight = safeH
                virtualDisplayDpi = targetMirrorDpi
            }.onFailure { err ->
                Log.w(TAG, "Mirror broadcast VD resize to ${targetMirrorDpi}dpi skipped: ${err.message}")
            }
        }
        syncMirroringScaleConfig(force16by9)
        _stats.update { current ->
            val vdId = virtualDisplay?.display?.displayId ?: current.virtualDisplayId
            val dpi = virtualDisplayDpi.takeIf { it > 0 } ?: targetMirrorDpi
            current.copy(
                virtualDisplayDpi = dpi,
                activeCockpitWidget = "Зеркалирование экрана активно (${current.width}×${current.height} @ ${current.fps}fps, ${dpi}dpi)",
                statusMessage = "Трансляция экрана телефона (MediaProjection): ${current.width}×${current.height} @ ${current.bitRateKbps} кбит/с (VD #$vdId)"
            )
        }
        fullScreenGlScaler?.requestRedrawLastFrame()
        if (isVideoChannelReadyForStreaming && isEncoding.get()) {
            requestInstantIdrKeyFrame()
        }
        return true
    }

    /**
     * Returns an active [AppMode.MIRRORING] session from smartphone screen broadcast back to
     * the full [CockpitPresentation] app on the existing `VirtualDisplay`.
     */
    fun returnToMirroringCockpit(): Boolean {
        if (appMode != AppMode.MIRRORING) return false
        CockpitUiStateController.navigateHomeInCockpit()
        isMirroringPhoneScreenBroadcast = false
        resetTouchState()
        val vd = virtualDisplay
        val display = vd?.display
        val st = _stats.value
        if (display != null && display.isValid && st.usingMediaProjection) {
            mirroringCockpitAttachJob?.cancel()
            mirroringCockpitAttachJob = externalScope.launch(Dispatchers.Main.immediate) {
                val safeW = st.width.coerceAtLeast(DEFAULT_WIDTH)
                val safeH = st.height.coerceAtLeast(DEFAULT_HEIGHT)
                val cockpitDpi = computeCockpitDensityDpi(safeW)
                if (virtualDisplayDpi != cockpitDpi) {
                    runCatching {
                        vd.resize(safeW, safeH, cockpitDpi)
                        virtualDisplayWidth = safeW
                        virtualDisplayHeight = safeH
                        virtualDisplayDpi = cockpitDpi
                    }.onFailure { err ->
                        Log.w(TAG, "Mirror cockpit VD resize to ${cockpitDpi}dpi skipped: ${err.message}")
                    }
                }
                if (!isActive || appMode != AppMode.MIRRORING || isMirroringPhoneScreenBroadcast) {
                    return@launch
                }
                val attached = ensureMirroringCockpitPresentationAttached(
                    createdDisplay = display,
                    safeWidth = safeW,
                    safeHeight = safeH
                )
                if (attached && isActive && appMode == AppMode.MIRRORING && !isMirroringPhoneScreenBroadcast) {
                    startPresentationRefreshLoop()
                    syncMirroringScaleConfig(CarLifeUiLayoutPreferences.config.value.force16by9Format)
                    _stats.update { current ->
                        current.copy(
                            virtualDisplayDpi = cockpitDpi,
                            activeCockpitWidget = "Кокпит активен в режиме зеркалирования (VD #${display.displayId})",
                            statusMessage = "Кокпит (Зеркалирование, VD #${display.displayId}): ${current.width}×${current.height} @ ${cockpitDpi}dpi"
                        )
                    }
                    fullScreenGlScaler?.requestRedrawLastFrame()
                    if (isVideoChannelReadyForStreaming && isEncoding.get()) {
                        requestInstantIdrKeyFrame()
                    }
                } else if (!attached && !isMirroringPhoneScreenBroadcast) {
                    isMirroringPhoneScreenBroadcast = true
                    syncMirroringScaleConfig(CarLifeUiLayoutPreferences.config.value.force16by9Format)
                }
            }
        } else {
            syncMirroringScaleConfig(CarLifeUiLayoutPreferences.config.value.force16by9Format)
        }
        return true
    }

    private suspend fun ensureMirroringCockpitPresentationAttached(
        createdDisplay: Display,
        safeWidth: Int,
        safeHeight: Int
    ): Boolean {
        if (appMode != AppMode.MIRRORING || isMirroringPhoneScreenBroadcast) return false
        if (cockpitPresentation != null &&
            cockpitPresentation?.display?.displayId == createdDisplay.displayId &&
            cockpitPresentation?.targetWidth == safeWidth &&
            cockpitPresentation?.targetHeight == safeHeight
        ) {
            return withContext(Dispatchers.Main.immediate) {
                if (appMode != AppMode.MIRRORING || isMirroringPhoneScreenBroadcast) {
                    return@withContext false
                }
                runCatching { cockpitPresentation?.show() }
                cockpitPresentation?.window?.decorView?.requestLayout()
                cockpitPresentation?.window?.decorView?.postInvalidate()
                true
            }
        }
        return runCatching {
            dismissPresentationSafelySuspend()
            if (appMode != AppMode.MIRRORING || isMirroringPhoneScreenBroadcast) {
                return@runCatching false
            }
            val presentation = showPresentationWithRetry(
                display = createdDisplay,
                targetWidth = safeWidth,
                targetHeight = safeHeight
            )
            withContext(Dispatchers.Main.immediate) {
                if (appMode != AppMode.MIRRORING || isMirroringPhoneScreenBroadcast) {
                    runCatching { presentation.dismiss() }
                    return@withContext false
                }
                shizukuLeftPanelOverlay?.dismiss()
                floatingCockpitVdOverlay?.dismiss()
                isShizukuLauncherGridVisible = true
                cockpitPresentation = presentation
                presentation.window?.decorView?.postInvalidate()
                true
            }
        }.onFailure { e ->
            Log.w(TAG, "Mirroring CockpitPresentation attach skipped: ${e.message}")
        }.getOrDefault(false)
    }

    private fun syncMirroringScaleConfig(force16by9Format: Boolean) {
        val st = _stats.value
        val targetScaleMode = if (isMirroringCockpitActive()) {
            MirrorVideoScaleMode.FIT_NATIVE
        } else {
            FullScreenMirrorGlScaler.scaleModeForForce16by9(force16by9Format)
        }
        val (phoneW, phoneH) = if (isMirroringCockpitActive()) {
            st.width.coerceAtLeast(DEFAULT_WIDTH) to st.height.coerceAtLeast(DEFAULT_HEIGHT)
        } else {
            lastKnownScreenSize
                ?: (CarLifeAccessibilityService.instance?.getPhysicalScreenSize()
                    ?: CarLifeAccessibilityService.computePhysicalScreenSize(appContext))
        }
        fullScreenGlScaler?.updateGeometry(
            newTargetWidth = st.width.coerceAtLeast(1),
            newTargetHeight = st.height.coerceAtLeast(1),
            newPhoneWidth = phoneW,
            newPhoneHeight = phoneH,
            newScaleMode = targetScaleMode
        )
        val fitRect = FullScreenMirrorGlScaler.computeActiveContentRect(
            encWidth = st.width.coerceAtLeast(1),
            encHeight = st.height.coerceAtLeast(1),
            screenWidth = phoneW,
            screenHeight = phoneH,
            scaleMode = targetScaleMode
        )
        _stats.update { current ->
            current.copy(
                phoneScreenWidth = phoneW,
                phoneScreenHeight = phoneH,
                isPhoneLandscape = phoneW > phoneH,
                contentOffsetX = fitRect.contentOffsetX,
                contentOffsetY = fitRect.contentOffsetY,
                contentWidth = fitRect.contentWidth,
                contentHeight = fitRect.contentHeight
            )
        }
        if (isVideoChannelReadyForStreaming) {
            requestEncoderSyncFrameOnly()
        }
    }

    private fun onExternalAppShownInShizukuMode() {
        isShizukuLauncherGridVisible = false
        runCatching { cockpitPresentation?.hide() }
        val cfg = CarLifeUiLayoutPreferences.config.value
        syncShizukuOverlaysAndTaskBounds(cfg.pinAppsWindowInCarLife, cfg.force16by9Format)
    }

    private fun syncShizukuOverlaysAndTaskBounds(
        pinAppsWindow: Boolean,
        force16by9Format: Boolean = CarLifeUiLayoutPreferences.config.value.force16by9Format
    ) {
        val display = virtualDisplay?.display ?: return
        val widthPx = _stats.value.width.coerceAtLeast(DEFAULT_WIDTH)
        val heightPx = _stats.value.height.coerceAtLeast(DEFAULT_HEIGHT)
        val geometry = CarLifeViewportCalculator.computeWorkspaceGeometry(
            totalWidthPx = widthPx,
            totalHeightPx = heightPx,
            pinAppsWindowInCarLife = pinAppsWindow,
            isCarLifeContentActive = true,
            force16by9Format = force16by9Format
        )

        if (geometry.isAppsPanelVisible && geometry.appsPanelRect.width > 0) {
            val overlay = shizukuLeftPanelOverlay ?: ShizukuLeftPanelOverlay(
                appContext = appContext,
                onHomeClick = {
                    mainHandler.post { showShizukuLauncherGrid() }
                },
                onBackClick = {
                    val vdId = virtualDisplay?.display?.displayId ?: _stats.value.virtualDisplayId
                    CarLifeShizukuManager.sendKeyEventAsync(KeyEvent.KEYCODE_BACK, vdId)
                },
                onMapClick = {
                    val vdId = virtualDisplay?.display?.displayId ?: _stats.value.virtualDisplayId
                    openShizukuNavigatorOrFallbackMap(vdId)
                }
            ).also { shizukuLeftPanelOverlay = it }
            overlay.show(
                display = display,
                panelWidthPx = geometry.appsPanelRect.width,
                displayHeightPx = geometry.appsPanelRect.height
            )
        } else {
            shizukuLeftPanelOverlay?.dismiss()
        }

        val canOverlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(appContext)
        val cfgNow = CarLifeUiLayoutPreferences.config.value
        val shouldShowVdFloating = FloatingCockpitOverlayPolicy.shouldShowVirtualDisplayOverlay(
            floatingCockpitButtonEnabled = cfgNow.floatingCockpitButtonEnabled,
            appMode = appMode,
            isShizukuLauncherGridVisible = isShizukuLauncherGridVisible,
            pinAppsWindowInCarLife = pinAppsWindow,
            hasOverlayPermission = canOverlay,
            onlyWhenUsbConnected = cfgNow.floatingCockpitOnlyWhenUsbConnected,
            isUsbConnected = isVideoChannelReadyForStreaming
        )
        if (shouldShowVdFloating) {
            val vdOverlay = floatingCockpitVdOverlay ?: FloatingCockpitOverlay(
                appContext = appContext,
                isVirtualDisplay = true,
                onClick = {
                    mainHandler.post { showShizukuLauncherGrid() }
                }
            ).also { floatingCockpitVdOverlay = it }
            vdOverlay.show(
                display = display,
                xFraction = cfgNow.floatingCockpitPosXFraction,
                yFraction = cfgNow.floatingCockpitPosYFraction,
                isUsbConnected = isVideoChannelReadyForStreaming
            )
            vdOverlay.updatePositionFromConfig(
                xFraction = cfgNow.floatingCockpitPosXFraction,
                yFraction = cfgNow.floatingCockpitPosYFraction
            )
        } else {
            floatingCockpitVdOverlay?.dismiss()
        }

        val activePkg = CarLifeLauncherRepository.lastLaunchedShizukuPackage
        if (!activePkg.isNullOrBlank()) {
            val vdId = display.displayId
            val container = if (force16by9Format) geometry.aspectFittedContentRect else geometry.carLifeContainerRect
            CarLifeShizukuManager.resizePackageOnDisplayAsync(
                packageName = activePkg,
                displayId = vdId,
                left = container.left,
                top = container.top,
                right = container.right,
                bottom = container.bottom
            )
        }
    }

    private fun showShizukuLauncherGrid() {
        shizukuLeftPanelOverlay?.dismiss()
        floatingCockpitVdOverlay?.dismiss()
        isShizukuLauncherGridVisible = true
        CockpitUiStateController.showGrid()
        runCatching { cockpitPresentation?.show() }
        cockpitPresentation?.window?.decorView?.postInvalidate()
    }

    private fun openShizukuNavigatorOrFallbackMap(displayId: Int) {
        val launchedNative = CarLifeLauncherRepository.launchPreferredNavigatorOnShizuku(
            context = appContext,
            targetDisplayId = displayId
        )
        if (!launchedNative) {
            mainHandler.post {
                shizukuLeftPanelOverlay?.dismiss()
                floatingCockpitVdOverlay?.dismiss()
                isShizukuLauncherGridVisible = true
                CockpitUiStateController.showMap()
                runCatching { cockpitPresentation?.show() }
            }
        }
    }

    fun setAppLaunchMode(mode: AppLaunchMode) {
        appLaunchMode = mode
        CarLifeLauncherRepository.setAppLaunchMode(mode)
        if (mode == AppLaunchMode.SCREEN_MIRRORING &&
            appMode == AppMode.MIRRORING &&
            isMirroringPhoneScreenBroadcast
        ) {
            dismissPresentationSafely()
        }
    }

    /**
     * Resets any in-flight touch gesture tracking (`0x0006`) across USB disconnect/reconnect so a
     * lost `ACTION_UP` from Session 1 never poisons Session 2 in Mirroring, Cockpit, or Shizuku mode.
     */
    fun resetTouchState() {
        isMirrorTouchSequenceActive = false
        lastKnownScreenSize = null
        lastDownTime.set(0L)
        lastCockpitMoveX = Float.NaN
        lastCockpitMoveY = Float.NaN
        lastShizukuMoveX = Float.NaN
        lastShizukuMoveY = Float.NaN
        shizukuTouchDownTarget = ShizukuTouchTarget.NONE
        lastMirrorTouchStatsUpdateMs = 0L
        lastPresentedTapUpElapsedMs = 0L
        lastPresentedTapUpX = Float.NaN
        lastPresentedTapUpY = Float.NaN
        CarLifeAccessibilityService.instance?.resetGestureState()
    }

    /**
     * Invalidates a dead [MediaProjection] reference when `AudioPlaybackCapture` or `VirtualDisplay`
     * creation throws `IllegalStateException`/`SecurityException` after system revocation.
     */
    suspend fun invalidateMediaProjectionIfUnusable(failedProjection: MediaProjection?) = projectionMutex.withLock {
        val current = mediaProjection ?: return@withLock
        if (failedProjection != null && failedProjection !== current) return@withLock
        runCatching {
            mediaProjectionCallback?.let { cb -> current.unregisterCallback(cb) }
            current.stop()
        }
        mediaProjectionCallback = null
        mediaProjection = null
        val reason = "MediaProjection недействителен — требуется повторное разрешение «Весь экран»"
        MediaProjectionTokenStore.setActiveProjection(
            active = false,
            detail = reason,
            error = reason
        )
        runCatching { onMediaProjectionStopped() }
        _stats.update {
            it.copy(
                usingMediaProjection = false,
                mediaProjectionState = "Остановлена",
                lastMediaProjectionError = reason
            )
        }
    }

    /**
     * Active [MediaProjection] instance (when granted by the user) shared with
     * `CarLifeAudioCaptureManager` for Android 10+ `AudioPlaybackCapture`.
     */
    val activeMediaProjection: MediaProjection?
        get() = mediaProjection

    private fun createMediaProjectionCallback(targetMp: MediaProjection): MediaProjection.Callback {
        return object : MediaProjection.Callback() {
            override fun onStop() {
                if (mediaProjection !== targetMp && mediaProjection != null) {
                    Log.d(TAG, "Ignoring stale MediaProjection.Callback.onStop()")
                    return
                }
                Log.w(TAG, "MediaProjection stopped by system (onStop)")
                val stopReason = "MediaProjection остановлен системой (onStop)"
                MediaProjectionTokenStore.setActiveProjection(
                    active = false,
                    detail = stopReason,
                    error = stopReason
                )
                runCatching { onMediaProjectionStopped() }
                externalScope.launch {
                    projectionMutex.withLock {
                        if (mediaProjection === targetMp) {
                            mediaProjection = null
                            mediaProjectionCallback = null
                        }
                        runCatching { virtualDisplay?.surface = null }
                        runCatching { virtualDisplay?.release() }
                        virtualDisplay = null
                        virtualDisplayWidth = 0
                        virtualDisplayHeight = 0
                        virtualDisplayDpi = 0
                        virtualDisplayIsMirrorOnly = false
                        virtualDisplayFlags = 0
                        runCatching { fullScreenGlScaler?.release() }
                        fullScreenGlScaler = null
                        if (appMode == AppMode.MIRRORING) {
                            dismissPresentationSafely()
                        }
                        _stats.update {
                            it.copy(
                                usingMediaProjection = false,
                                virtualDisplayId = Display.DEFAULT_DISPLAY,
                                virtualDisplayDpi = 0,
                                mediaProjectionState = "Остановлен системой (onStop)",
                                lastMediaProjectionError = stopReason,
                                statusMessage = if (appMode == AppMode.MIRRORING) {
                                    "Зеркалирование остановлено системой — требуется «Весь экран» (откат в Кокпит ЗАПРЕЩЁН)"
                                } else {
                                    stopReason
                                }
                            )
                        }
                        val surface = encoderInputSurface
                        if (isEncoding.get() && surface != null && surface.isValid) {
                            startCanvasFeederLoopIfNeeded(
                                surface = surface,
                                width = _stats.value.width,
                                height = _stats.value.height,
                                frameRate = _stats.value.fps,
                                sourceMode = videoSourceMode,
                                targetAppMode = appMode,
                                diagnosticError = stopReason
                            )
                        }
                    }
                }
            }
        }
    }

    /**
     * Returns the active [MediaProjection], or consumes the single-use [MediaProjectionTokenStore]
     * intent token once to instantiate it so `AudioPlaybackCapture` works even while video is in `CANVAS_TEST_CARD` mode.
     */
    suspend fun getOrCreateMediaProjectionForAudio(): MediaProjection? = projectionMutex.withLock {
        val currentMp = mediaProjection
        if (currentMp != null && !MediaProjectionTokenStore.hasPendingToken.value) {
            return@withLock currentMp
        }
        if (!isMediaProjectionFgsReady) {
            Log.w(TAG, "Skipping getMediaProjection(audio) until FGS FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION is active")
            return@withLock currentMp
        }
        val (tokenCode, tokenData) = MediaProjectionTokenStore.consumeToken()
            ?: return@withLock currentMp

        return@withLock runCatching {
            val mp = mediaProjectionManager.getMediaProjection(tokenCode, tokenData)
            if (mp != null) {
                if (currentMp != null && currentMp !== mp) {
                    runCatching {
                        mediaProjectionCallback?.let { cb -> currentMp.unregisterCallback(cb) }
                        currentMp.stop()
                    }
                    mediaProjectionCallback = null
                }
                val callback = createMediaProjectionCallback(mp)
                mp.registerCallback(callback, mainHandler)
                mediaProjectionCallback = callback
                mediaProjection = mp
                MediaProjectionTokenStore.setActiveProjection(
                    active = true,
                    detail = "MediaProjection активен (аудио/видео)"
                )
            }
            mp
        }.onFailure { e ->
            val err = "Ошибка getMediaProjection (audio): ${e.javaClass.simpleName}: ${e.message}"
            Log.w(TAG, err)
            MediaProjectionTokenStore.setActiveProjection(
                active = false,
                detail = err,
                error = err
            )
            _stats.update {
                it.copy(
                    mediaProjectionState = "Ошибка",
                    lastMediaProjectionError = err
                )
            }
        }.getOrNull()
    }

    /**
     * Gate for channel `0x0002` video streaming:
     * Remains `false` until USB AOA connects and receives `MSG_CMD_HU_PROTOCOL_VERSION (0x00018001)`.
     * Force-unlocked immediately upon proactive handshake completion (`unlockVideoChannelAndRequestSyncFrame`).
     */
    @Volatile
    var isVideoChannelReadyForStreaming: Boolean = false
        private set

    private val awaitingFirstIdrAfterGateOpen = AtomicBoolean(true)

    @Volatile
    private var cachedSpsPps: ByteArray? = null

    @Volatile
    private var cachedSpsAnnexB: ByteArray? = null

    @Volatile
    private var cachedPpsAnnexB: ByteArray? = null

    @Volatile
    private var lastKeyFrameAnnexB: ByteArray? = null

    @Volatile
    private var lastCodecFrameElapsedMs: Long = 0L

    @Volatile
    private var lastLiveOutputElapsedMs: Long = 0L

    private val lastDownTime = AtomicLong(0L)

    private val _stats = MutableStateFlow(ProjectionPipelineStats())
    val stats: StateFlow<ProjectionPipelineStats> = _stats.asStateFlow()

    fun setVideoChannelReady(ready: Boolean) {
        if (!ready) {
            isVideoChannelReadyForStreaming = false
            awaitingFirstIdrAfterGateOpen.set(true)
            syncPulseJob?.cancel()
            syncPulseJob = null
        } else {
            awaitingFirstIdrAfterGateOpen.set(true)
            isVideoChannelReadyForStreaming = true
        }
        if (virtualDisplay != null && appMode == AppMode.SHIZUKU_COCKPIT) {
            mainHandler.post {
                val cfg = CarLifeUiLayoutPreferences.config.value
                syncShizukuOverlaysAndTaskBounds(cfg.pinAppsWindowInCarLife, cfg.force16by9Format)
            }
        }
    }

    private var presentationRefreshJob: Job? = null
    private var syncPulseJob: Job? = null

    /**
     * Stops ONLY the active video encoder, canvas feeder, presentation, and virtual display
     * while preserving any granted [MediaProjection] instance so switching between [AppMode.COCKPIT]
     * and [AppMode.MIRRORING] never invalidates the single-use Android 14+ MediaProjection token.
     */
    suspend fun stopVideoSourceForModeSwitch() = projectionMutex.withLock {
        stopVideoSourceLocked(stopMediaProjection = false, updateStatus = true)
    }

    suspend fun ensureProjectionStarted(
        width: Int = 1280,
        height: Int = 720,
        frameRate: Int = 30,
        bitRate: Int = DEFAULT_BITRATE_BPS,
        densityDpi: Int = FIXED_VIRTUAL_DISPLAY_DPI,
        sourceMode: VideoSourceMode = this.videoSourceMode,
        targetAppMode: AppMode = this.appMode
    ): Boolean {
        val layoutCfg = CarLifeUiLayoutPreferences.config.value
        val (resolvedWidth, resolvedHeight) = CarLifeViewportCalculator.resolveOutputDimensions(
            width = width,
            height = height,
            force16by9Format = layoutCfg.force16by9Format
        )
        val safeWidth = if (resolvedWidth in 480..3840) resolvedWidth else 1280
        val safeHeight = if (resolvedHeight in 272..2160) resolvedHeight else 720
        val safeFps = if (frameRate in 15..60) frameRate else 30
        val safeBitRate = bitRate.coerceIn(400_000, 12_000_000)

        val isMirrorTarget = targetAppMode == AppMode.MIRRORING || sourceMode == VideoSourceMode.SCREEN_MIRRORING
        val isMirrorBroadcastActive = isMirrorTarget && isMirroringPhoneScreenBroadcast
        val effectiveDpi = if (isMirrorBroadcastActive) {
            CarLifeViewportCalculator.computeMirrorDensityDpi(
                preset = layoutCfg.mirrorDpiPreset,
                isMirroringMode = true
            )
        } else {
            computeCockpitDensityDpi(safeWidth)
        }

        val usesMpSource = sourceMode == VideoSourceMode.SCREEN_MIRRORING ||
            sourceMode == VideoSourceMode.VIRTUAL_DISPLAY
        val alreadyActive = projectionMutex.withLock {
            val current = _stats.value
            val needsFreshMpAttach = usesMpSource &&
                !current.usingMediaProjection &&
                (MediaProjectionTokenStore.hasPendingToken.value || mediaProjection != null)
            val drainAlive = encoderDrainJob?.isActive == true
            val surfaceAlive = encoderInputSurface?.isValid == true
            val canvasAliveIfNeeded = (sourceMode != VideoSourceMode.CANVAS_TEST_CARD && current.usingMediaProjection) ||
                (canvasFeederJob?.isActive == true)
            val vdAliveIfMp = !current.usingMediaProjection ||
                (virtualDisplay != null && virtualDisplay?.display?.isValid != false && mediaProjection != null)
            val glAliveIfPresent = fullScreenGlScaler?.let {
                it.isInitialized && it.captureSurface?.isValid == true
            } ?: true
            val active = isEncoding.get() &&
                mediaCodec != null &&
                drainAlive &&
                surfaceAlive &&
                canvasAliveIfNeeded &&
                vdAliveIfMp &&
                glAliveIfPresent &&
                !needsFreshMpAttach &&
                current.appMode == targetAppMode &&
                current.videoSourceMode == sourceMode &&
                current.width == safeWidth &&
                current.height == safeHeight &&
                current.fps == safeFps &&
                current.virtualDisplayDpi == effectiveDpi &&
                current.bitRateKbps == (safeBitRate / 1_000)
            if (active && isMirrorTarget) {
                syncMirroringScaleConfig(layoutCfg.force16by9Format)
            } else if (active && targetAppMode == AppMode.SHIZUKU_COCKPIT && !isShizukuLauncherGridVisible) {
                mainHandler.post {
                    syncShizukuOverlaysAndTaskBounds(layoutCfg.pinAppsWindowInCarLife, layoutCfg.force16by9Format)
                }
            }
            active
        }
        if (alreadyActive) return true
        return startProjection(safeWidth, safeHeight, safeFps, safeBitRate, effectiveDpi, sourceMode, targetAppMode)
    }

    /**
     * Applies layout updates (`force16by9Format`, `pinAppsWindowInCarLife`, physical screen bounds)
     * in-place on an active projection without tearing down `MediaCodec` or `VirtualDisplay` mid-stream.
     */
    fun syncLiveLayoutWithoutRestart(
        force16by9Format: Boolean,
        pinAppsWindowInCarLife: Boolean,
        requestSyncOnChange: Boolean
    ) {
        if (!isEncoding.get()) return
        if (appMode == AppMode.MIRRORING || videoSourceMode == VideoSourceMode.SCREEN_MIRRORING) {
            syncMirroringScaleConfig(force16by9Format)
        } else if (appMode == AppMode.SHIZUKU_COCKPIT && !isShizukuLauncherGridVisible) {
            mainHandler.post {
                syncShizukuOverlaysAndTaskBounds(pinAppsWindowInCarLife, force16by9Format)
            }
        }
        recalculatePhysicalScreenBounds(requestSyncOnChange = requestSyncOnChange)
    }

    suspend fun startProjection(
        width: Int = 1280,
        height: Int = 720,
        frameRate: Int = 30,
        bitRate: Int = DEFAULT_BITRATE_BPS,
        densityDpi: Int = FIXED_VIRTUAL_DISPLAY_DPI,
        sourceMode: VideoSourceMode = this.videoSourceMode,
        targetAppMode: AppMode = when (sourceMode) {
            VideoSourceMode.SCREEN_MIRRORING -> AppMode.MIRRORING
            VideoSourceMode.VIRTUAL_DISPLAY, VideoSourceMode.CANVAS_TEST_CARD ->
                if (appMode == AppMode.SHIZUKU_COCKPIT) AppMode.SHIZUKU_COCKPIT else AppMode.COCKPIT
        }
    ): Boolean = projectionMutex.withLock {
        val modeChanged = appMode != targetAppMode || videoSourceMode != sourceMode
        appMode = targetAppMode
        videoSourceMode = sourceMode

        if (modeChanged) {
            isMirroringPhoneScreenBroadcast = false
            // Stop previous video source (encoder, canvas feeder, presentation, old VirtualDisplay)
            // cleanly when switching modes while keeping MediaProjection token intact.
            stopVideoSourceLocked(stopMediaProjection = false, updateStatus = false)
        } else {
            stopEncoderOnlyLocked()
        }

        val layoutCfg = CarLifeUiLayoutPreferences.config.value
        val (resolvedWidth, resolvedHeight) = CarLifeViewportCalculator.resolveOutputDimensions(
            width = width,
            height = height,
            force16by9Format = layoutCfg.force16by9Format
        )
        var safeWidth = if (resolvedWidth in 480..3840) resolvedWidth else 1280
        var safeHeight = if (resolvedHeight in 272..2160) resolvedHeight else 720
        val safeFps = if (frameRate in 15..60) frameRate else 30
        val safeBitRate = bitRate.coerceIn(400_000, 12_000_000)
        // Auto-select Cockpit / Shizuku VirtualDisplay DPI from HU width when CockpitPresentation is active:
        // <= 1024 -> 160 dpi, 1025..1440 -> 200 dpi, > 1440 (e.g. 1920x1080) -> scaled proportionally (~300 dpi).
        // Mirroring phone broadcast uses 180 dpi standard or selected MirrorDpiPreset (384 / 320 / 280 dpi).
        val isMirrorBroadcastActive = (targetAppMode == AppMode.MIRRORING || sourceMode == VideoSourceMode.SCREEN_MIRRORING) &&
            isMirroringPhoneScreenBroadcast
        val effectiveDpi = if (isMirrorBroadcastActive) {
            val presetDpi = layoutCfg.mirrorDpiPreset.overrideDpi
            if (presetDpi != null) {
                presetDpi
            } else {
                densityDpi.coerceIn(160, 480).let {
                    if (it == FIXED_VIRTUAL_DISPLAY_DPI || MirrorDpiPreset.entries.any { p -> p.overrideDpi == it }) {
                        MIRROR_VIRTUAL_DISPLAY_DPI
                    } else {
                        it
                    }
                }
            }
        } else {
            computeCockpitDensityDpi(safeWidth)
        }

        if (sourceMode == VideoSourceMode.VIRTUAL_DISPLAY && CarLifeLauncherRepository.installedApps.value.isEmpty()) {
            externalScope.launch(Dispatchers.IO) {
                CarLifeLauncherRepository.loadInstalledApps(appContext)
            }
        }

        if (sourceMode == VideoSourceMode.CANVAS_TEST_CARD) {
            // Canvas mode: Strictly DO NOT create or keep a VirtualDisplay; render 30fps test card directly to MediaCodec inputSurface.
            dismissPresentationSafely()
            runCatching { virtualDisplay?.surface = null }
            runCatching { virtualDisplay?.release() }
            virtualDisplay = null
            virtualDisplayWidth = 0
            virtualDisplayHeight = 0
            virtualDisplayDpi = 0
            virtualDisplayIsMirrorOnly = false
            virtualDisplayFlags = 0
        } else if ((targetAppMode == AppMode.MIRRORING || sourceMode == VideoSourceMode.SCREEN_MIRRORING) &&
            isMirroringPhoneScreenBroadcast
        ) {
            // Phone screen broadcast active in Mirroring mode: keep CockpitPresentation dismissed so AUTO_MIRROR shows phone screen.
            mirroringCockpitAttachJob?.cancel()
            mirroringCockpitAttachJob = null
            dismissPresentationSafelySuspend()
            presentationRefreshJob?.cancel()
            presentationRefreshJob = null
        }

        val usesMediaProjectionSource =
            sourceMode == VideoSourceMode.SCREEN_MIRRORING || sourceMode == VideoSourceMode.VIRTUAL_DISPLAY
        val wantMirrorOnlyFlags = targetAppMode == AppMode.MIRRORING || sourceMode == VideoSourceMode.SCREEN_MIRRORING
        val targetVdFlags = when {
            wantMirrorOnlyFlags ->
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR or
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
            targetAppMode == AppMode.SHIZUKU_COCKPIT ->
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
            else ->
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR or
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
        }

        var codec: MediaCodec? = null
        var inputSurface: Surface? = null
        var vDisplay: VirtualDisplay? = if (usesMediaProjectionSource) virtualDisplay else null
        var activeMp: MediaProjection? = if (usesMediaProjectionSource) mediaProjection else null
        val hasFreshPendingToken = usesMediaProjectionSource && MediaProjectionTokenStore.hasPendingToken.value
        if (hasFreshPendingToken && vDisplay != null) {
            // User explicitly re-granted a fresh MediaProjection token: release stale VD/MP so the new token takes over cleanly.
            dismissPresentationSafely()
            runCatching { vDisplay.surface = null }
            runCatching { vDisplay.release() }
            vDisplay = null
            virtualDisplay = null
            virtualDisplayWidth = 0
            virtualDisplayHeight = 0
            virtualDisplayDpi = 0
            virtualDisplayIsMirrorOnly = false
            virtualDisplayFlags = 0
        }
        var usedMediaProjection = (usesMediaProjectionSource && vDisplay != null && activeMp != null && !hasFreshPendingToken)
        var mpErrorMessage: String? = MediaProjectionTokenStore.lastError.value

        return@withLock try {
            codec = runCatching {
                configureLowLatencyAvcEncoder(safeWidth, safeHeight, safeFps, safeBitRate)
            }.getOrElse { primaryCodecErr ->
                if (safeWidth != 1280 || safeHeight != 720) {
                    Log.w(
                        TAG,
                        "Codec init failed for ${safeWidth}x${safeHeight} (${primaryCodecErr.message}); falling back safely to 1280x720"
                    )
                    safeWidth = 1280
                    safeHeight = 720
                    configureLowLatencyAvcEncoder(1280, 720, safeFps, safeBitRate)
                } else {
                    throw primaryCodecErr
                }
            }
            inputSurface = codec.createInputSurface()
            codec.start()

            mediaCodec = codec
            encoderInputSurface = inputSurface
            isEncoding.set(true)

            // Event-driven orientation tracking via DisplayListener (zero Binder IPC inside encoder drain loop)
            registerDisplayListenerIfNeeded()
            refreshPhysicalScreenOrientation(requestSyncOnChange = false)

            // Start draining MediaCodec immediately on dedicated high-priority thread
            encoderDrainJob = externalScope.launch(encoderDrainDispatcher) {
                drainHardwareEncoderLoop(codec, safeBitRate)
            }

            if (sourceMode == VideoSourceMode.CANVAS_TEST_CARD) {
                startCanvasFeederLoopIfNeeded(
                    surface = inputSurface,
                    width = safeWidth,
                    height = safeHeight,
                    frameRate = safeFps,
                    sourceMode = VideoSourceMode.CANVAS_TEST_CARD,
                    targetAppMode = targetAppMode
                )

                _stats.update {
                    it.copy(
                        isRunning = true,
                        appMode = targetAppMode,
                        videoSourceMode = VideoSourceMode.CANVAS_TEST_CARD,
                        usingMediaProjection = false,
                        virtualDisplayId = Display.DEFAULT_DISPLAY,
                        virtualDisplayDpi = 0,
                        mediaProjectionState = if (MediaProjectionTokenStore.isProjectionActive.value) "Активен (в фоне)" else "Не требуется (Canvas)",
                        lastMediaProjectionError = null,
                        width = safeWidth,
                        height = safeHeight,
                        fps = safeFps,
                        bitRateMbps = (safeBitRate / 1_000_000).coerceAtLeast(1),
                        bitRateKbps = safeBitRate / 1_000,
                        activeCockpitWidget = "Тест-карта Canvas (${safeWidth}×${safeHeight} @ ${safeFps}fps)",
                        statusMessage = "Тест-карта (Canvas) активна (${safeWidth}×${safeHeight} @ ${safeBitRate / 1000} кбит/с, ${safeFps} fps)"
                    )
                }
            } else {
                val (initialPhoneW, initialPhoneH) = CarLifeAccessibilityService.instance?.getPhysicalScreenSize()
                    ?: CarLifeAccessibilityService.computePhysicalScreenSize(appContext)
                lastKnownScreenSize = initialPhoneW to initialPhoneH

                var virtualDisplayTargetSurface: Surface = inputSurface
                if (wantMirrorOnlyFlags) {
                    val glScaleMode = if (targetAppMode == AppMode.MIRRORING && !isMirroringPhoneScreenBroadcast) {
                        MirrorVideoScaleMode.FIT_NATIVE
                    } else {
                        FullScreenMirrorGlScaler.scaleModeForForce16by9(layoutCfg.force16by9Format)
                    }
                    val scaler = FullScreenMirrorGlScaler(
                        encoderOutputSurface = inputSurface,
                        initialWidth = safeWidth,
                        initialHeight = safeHeight,
                        initialPhoneWidth = initialPhoneW,
                        initialPhoneHeight = initialPhoneH,
                        initialScaleMode = glScaleMode
                    )
                    val glCaptureSurface = runCatching { scaler.start() }.getOrNull()
                    if (glCaptureSurface != null && glCaptureSurface.isValid) {
                        fullScreenGlScaler = scaler
                        virtualDisplayTargetSurface = glCaptureSurface
                    } else {
                        runCatching { scaler.release() }
                        fullScreenGlScaler = null
                    }
                }

                if (usedMediaProjection && vDisplay != null) {
                    val flagsMatch =
                        virtualDisplayIsMirrorOnly == wantMirrorOnlyFlags &&
                            virtualDisplayFlags == targetVdFlags
                    if (flagsMatch) {
                        // Android 14–16 best practice: NEVER release+recreate VirtualDisplay when only surface/size/dpi changed.
                        // Resize in-place if dimensions or DPI changed, then attach the active capture surface.
                        val dimensionsChanged =
                            virtualDisplayWidth != safeWidth ||
                                virtualDisplayHeight != safeHeight ||
                                virtualDisplayDpi != effectiveDpi
                        val activeDisplay = vDisplay
                        if (activeDisplay != null) {
                            runCatching {
                                if (dimensionsChanged) {
                                    activeDisplay.resize(safeWidth, safeHeight, effectiveDpi)
                                    virtualDisplayWidth = safeWidth
                                    virtualDisplayHeight = safeHeight
                                    virtualDisplayDpi = effectiveDpi
                                }
                                activeDisplay.surface = virtualDisplayTargetSurface
                            }.onFailure { e ->
                                Log.w(TAG, "VirtualDisplay resize/setSurface failed (${e.message}), recreating cleanly")
                                runCatching { vDisplay?.release() }
                                vDisplay = null
                                virtualDisplayWidth = 0
                                virtualDisplayHeight = 0
                                virtualDisplayDpi = 0
                                virtualDisplayIsMirrorOnly = false
                                virtualDisplayFlags = 0
                                usedMediaProjection = false
                            }
                        }
                    } else {
                        // Mirroring vs Presentation flags changed: release old VirtualDisplay cleanly.
                        dismissPresentationSafely()
                        runCatching { vDisplay?.surface = null }
                        runCatching { vDisplay?.release() }
                        vDisplay = null
                        virtualDisplayWidth = 0
                        virtualDisplayHeight = 0
                        virtualDisplayDpi = 0
                        virtualDisplayIsMirrorOnly = false
                        virtualDisplayFlags = 0
                        usedMediaProjection = false
                    }
                }

                // If no existing VirtualDisplay, obtain MediaProjection from a newly consumed single-use token or reuse live activeMp
                if (!usedMediaProjection) {
                    if (!isMediaProjectionFgsReady && activeMp == null && MediaProjectionTokenStore.hasPendingToken.value) {
                        // CRITICAL for Android 14–16: DO NOT consume/burn the single-use Intent token before FGS mediaProjection is active!
                        mpErrorMessage = "Ожидание FGS mediaProjection (одноразовый токен сохранён)"
                        Log.w(TAG, "Deferred MediaProjection creation: FGS FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION not yet active")
                    } else {
                        val consumedToken = if (isMediaProjectionFgsReady) {
                            MediaProjectionTokenStore.consumeToken()
                        } else {
                            null
                        }
                        if (consumedToken != null || activeMp != null) {
                            val reusedWithoutFreshToken = (consumedToken == null && activeMp != null)
                            runCatching {
                                val mp: MediaProjection? = if (consumedToken != null) {
                                    // Stop any stale MediaProjection before exchanging the fresh single-use Intent
                                    activeMp?.let { oldMp ->
                                        runCatching {
                                            mediaProjectionCallback?.let { cb -> oldMp.unregisterCallback(cb) }
                                            oldMp.stop()
                                        }
                                        mediaProjectionCallback = null
                                        mediaProjection = null
                                    }
                                    mediaProjectionManager.getMediaProjection(consumedToken.first, consumedToken.second)
                                } else {
                                    activeMp
                                }

                                if (mp != null) {
                                    if (mediaProjectionCallback == null || mp !== activeMp) {
                                        val callback = createMediaProjectionCallback(mp)
                                        mp.registerCallback(callback, mainHandler)
                                        mediaProjectionCallback = callback
                                    }
                                    activeMp = mp
                                    mediaProjection = mp
                                    MediaProjectionTokenStore.setActiveProjection(
                                        active = true,
                                        detail = "MediaProjection активен (${if (wantMirrorOnlyFlags) "Зеркало" else "VD"})"
                                    )

                                    var createdFlags = targetVdFlags
                                    vDisplay = runCatching {
                                        mp.createVirtualDisplay(
                                            VIRTUAL_DISPLAY_NAME,
                                            safeWidth,
                                            safeHeight,
                                            effectiveDpi,
                                            createdFlags,
                                            virtualDisplayTargetSurface,
                                            null,
                                            mainHandler
                                        )
                                    }.getOrElse { firstErr ->
                                        if (targetAppMode == AppMode.SHIZUKU_COCKPIT) {
                                            createdFlags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
                                                DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
                                            mp.createVirtualDisplay(
                                                VIRTUAL_DISPLAY_NAME,
                                                safeWidth,
                                                safeHeight,
                                                effectiveDpi,
                                                createdFlags,
                                                virtualDisplayTargetSurface,
                                                null,
                                                mainHandler
                                            )
                                        } else if (wantMirrorOnlyFlags) {
                                            createdFlags = DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR
                                            isMirroringPhoneScreenBroadcast = true
                                            mp.createVirtualDisplay(
                                                VIRTUAL_DISPLAY_NAME,
                                                safeWidth,
                                                safeHeight,
                                                effectiveDpi,
                                                createdFlags,
                                                virtualDisplayTargetSurface,
                                                null,
                                                mainHandler
                                            )
                                        } else {
                                            throw firstErr
                                        }
                                    }
                                    virtualDisplayWidth = safeWidth
                                    virtualDisplayHeight = safeHeight
                                    virtualDisplayDpi = effectiveDpi
                                    virtualDisplayIsMirrorOnly = wantMirrorOnlyFlags
                                    virtualDisplayFlags = createdFlags
                                    usedMediaProjection = true
                                    mpErrorMessage = null
                                } else {
                                    mpErrorMessage = "getMediaProjection() вернул null — требуется повторно выдать «Весь экран»"
                                    MediaProjectionTokenStore.setActiveProjection(
                                        active = false,
                                        detail = mpErrorMessage,
                                        error = mpErrorMessage
                                    )
                                }
                            }.onFailure { e ->
                                mpErrorMessage = if (reusedWithoutFreshToken &&
                                    (e is SecurityException || e is IllegalStateException)
                                ) {
                                    "Android 14–16 требует повторно выдать «Весь экран» после смены режима VirtualDisplay (${e.javaClass.simpleName})"
                                } else {
                                    "${e.javaClass.simpleName}: ${e.message ?: "Ошибка MediaProjection"}"
                                }
                                Log.w(TAG, "MediaProjection / VirtualDisplay failed ($mpErrorMessage)")
                                runCatching {
                                    mediaProjectionCallback?.let { cb -> activeMp?.unregisterCallback(cb) }
                                    activeMp?.stop()
                                }
                                mediaProjectionCallback = null
                                mediaProjection = null
                                activeMp = null
                                vDisplay = null
                                virtualDisplay = null
                                virtualDisplayWidth = 0
                                virtualDisplayHeight = 0
                                virtualDisplayDpi = 0
                                virtualDisplayIsMirrorOnly = false
                                virtualDisplayFlags = 0
                                MediaProjectionTokenStore.setActiveProjection(
                                    active = false,
                                    detail = mpErrorMessage,
                                    error = mpErrorMessage
                                )
                            }
                        } else {
                            mpErrorMessage = MediaProjectionTokenStore.lastError.value
                                ?: "Токен MediaProjection отсутствует — выдайте «Весь экран»"
                        }
                    }
                }

                val currentVDisplay = vDisplay
                if (usedMediaProjection && currentVDisplay != null) {
                    val createdDisplay = currentVDisplay.display
                    awaitDisplayRegistered(createdDisplay.displayId)

                    // Attach CockpitPresentation by default even in MIRRORING mode; suppress only when
                    // actively broadcasting the smartphone screen (after launching an app or split pair).
                    val shouldSuppressPresentation =
                        (targetAppMode == AppMode.MIRRORING && isMirroringPhoneScreenBroadcast) ||
                            (sourceMode == VideoSourceMode.CANVAS_TEST_CARD)

                    if (shouldSuppressPresentation) {
                        mirroringCockpitAttachJob?.cancel()
                        mirroringCockpitAttachJob = null
                        dismissPresentationSafelySuspend()
                    } else if (
                        cockpitPresentation == null ||
                        cockpitPresentation?.display?.displayId != createdDisplay.displayId ||
                        cockpitPresentation?.targetWidth != safeWidth ||
                        cockpitPresentation?.targetHeight != safeHeight
                    ) {
                        runCatching {
                            dismissPresentationSafely()
                            val presentation = showPresentationWithRetry(
                                display = createdDisplay,
                                targetWidth = safeWidth,
                                targetHeight = safeHeight
                            )
                            withContext(Dispatchers.Main.immediate) {
                                shizukuLeftPanelOverlay?.dismiss()
                                floatingCockpitVdOverlay?.dismiss()
                                isShizukuLauncherGridVisible = true
                                cockpitPresentation = presentation
                                presentation.window?.decorView?.postInvalidate()
                            }
                        }.onFailure { e ->
                            if (targetAppMode == AppMode.MIRRORING) {
                                isMirroringPhoneScreenBroadcast = true
                                syncMirroringScaleConfig(layoutCfg.force16by9Format)
                            }
                            Log.w(TAG, "Presentation overlay skipped (MediaProjection Auto-Mirror still active): ${e.message}")
                        }
                    } else {
                        withContext(Dispatchers.Main.immediate) {
                            cockpitPresentation?.window?.decorView?.requestLayout()
                            cockpitPresentation?.window?.decorView?.postInvalidate()
                        }
                    }

                    mediaProjection = activeMp
                    virtualDisplay = vDisplay

                    if (!shouldSuppressPresentation && cockpitPresentation != null) {
                        // Periodically invalidate CockpitPresentation so VirtualDisplay continuously feeds MediaCodec
                        startPresentationRefreshLoop()
                    } else {
                        presentationRefreshJob?.cancel()
                        presentationRefreshJob = null
                    }

                    CarLifeLauncherRepository.markLauncherActiveOnDisplay(
                        displayId = createdDisplay.displayId,
                        width = safeWidth,
                        height = safeHeight,
                        bitrateBps = safeBitRate
                    )

                    val (livePhoneW, livePhoneH) = CarLifeAccessibilityService.instance?.getPhysicalScreenSize()
                        ?: CarLifeAccessibilityService.computePhysicalScreenSize(appContext)
                    val isMirroringCockpitShown =
                        targetAppMode == AppMode.MIRRORING && !isMirroringPhoneScreenBroadcast && cockpitPresentation != null
                    val fitRect = computeMirrorContentRect(
                        encWidth = safeWidth,
                        encHeight = safeHeight,
                        screenWidth = if (isMirroringCockpitShown) safeWidth else livePhoneW,
                        screenHeight = if (isMirroringCockpitShown) safeHeight else livePhoneH
                    )

                    _stats.update {
                        it.copy(
                            isRunning = true,
                            appMode = targetAppMode,
                            videoSourceMode = sourceMode,
                            usingMediaProjection = true,
                            isMediaProjectionFgsActive = isMediaProjectionFgsReady,
                            virtualDisplayId = createdDisplay.displayId,
                            virtualDisplayDpi = effectiveDpi,
                            mediaProjectionState = "Активен (Весь экран)",
                            lastMediaProjectionError = null,
                            width = safeWidth,
                            height = safeHeight,
                            fps = safeFps,
                            activeEncoderProfile = lastConfiguredEncoderProfile,
                            phoneScreenWidth = livePhoneW,
                            phoneScreenHeight = livePhoneH,
                            isPhoneLandscape = livePhoneW > livePhoneH,
                            contentOffsetX = fitRect.contentOffsetX,
                            contentOffsetY = fitRect.contentOffsetY,
                            contentWidth = fitRect.contentWidth,
                            contentHeight = fitRect.contentHeight,
                            bitRateMbps = (safeBitRate / 1_000_000).coerceAtLeast(1),
                            bitRateKbps = safeBitRate / 1_000,
                            activeCockpitWidget = when {
                                isMirroringCockpitShown ->
                                    "Кокпит активен в режиме зеркалирования (VD #${createdDisplay.displayId}, $safeWidth×$safeHeight)"
                                wantMirrorOnlyFlags ->
                                    "Зеркалирование экрана активно ($safeWidth×$safeHeight @ ${safeFps}fps, ${effectiveDpi}dpi)"
                                targetAppMode == AppMode.SHIZUKU_COCKPIT ->
                                    "Shizuku Второй экран на VD #${createdDisplay.displayId} ($safeWidth×$safeHeight @ ${effectiveDpi}dpi)"
                                else ->
                                    "Кокпит активен на VD #${createdDisplay.displayId} ($safeWidth×$safeHeight)"
                            },
                            statusMessage = when {
                                isMirroringCockpitShown ->
                                    "Кокпит (Зеркалирование, VD #${createdDisplay.displayId}): $safeWidth×$safeHeight @ ${safeBitRate / 1000} кбит/с"
                                wantMirrorOnlyFlags ->
                                    "Зеркалирование экрана (MediaProjection): $safeWidth×$safeHeight @ ${safeBitRate / 1000} кбит/с, ${safeFps}fps, ${effectiveDpi}dpi"
                                targetAppMode == AppMode.SHIZUKU_COCKPIT ->
                                    "Кокпит + Shizuku (VD #${createdDisplay.displayId}): $safeWidth×$safeHeight @ ${safeBitRate / 1000} кбит/с, ${safeFps}fps, ${effectiveDpi}dpi"
                                else ->
                                    "Кокпит (VD #${createdDisplay.displayId}): $safeWidth×$safeHeight @ ${safeBitRate / 1000} кбит/с, ${effectiveDpi}dpi"
                            }
                        )
                    }

                    // Watchdog for COCKPIT VirtualDisplay Presentation mode ONLY: never detach live Screen Mirroring VirtualDisplay!
                    if (!wantMirrorOnlyFlags && sourceMode == VideoSourceMode.VIRTUAL_DISPLAY) {
                        externalScope.launch(Dispatchers.IO) {
                            delay(350L)
                            if (isEncoding.get() &&
                                appMode == AppMode.COCKPIT &&
                                videoSourceMode == VideoSourceMode.VIRTUAL_DISPLAY &&
                                lastKeyFrameAnnexB == null
                            ) {
                                Log.w(TAG, "MediaProjection produced 0 frames in 350ms; activating Canvas Surface Feeder fallback")
                                runCatching { vDisplay?.surface = null }
                                startCanvasFeederLoopIfNeeded(
                                    surface = inputSurface,
                                    width = safeWidth,
                                    height = safeHeight,
                                    frameRate = safeFps,
                                    sourceMode = VideoSourceMode.VIRTUAL_DISPLAY,
                                    targetAppMode = targetAppMode
                                )
                            }
                        }
                    }
                } else {
                    // MediaProjection missing or failed:
                    // STRICT NO-FALLBACK RULE: When MIRRORING is selected, NEVER show CockpitPresentation or drawCarLifeLauncherFrame!
                    // Instead keep appMode = MIRRORING and feed a dedicated Mirroring standby/error diagnostic frame so USB 0x0002 stays alive.
                    if (targetAppMode == AppMode.MIRRORING) {
                        dismissPresentationSafely()
                    }
                    runCatching { fullScreenGlScaler?.release() }
                    fullScreenGlScaler = null
                    startCanvasFeederLoopIfNeeded(
                        surface = inputSurface,
                        width = safeWidth,
                        height = safeHeight,
                        frameRate = safeFps,
                        sourceMode = sourceMode,
                        targetAppMode = targetAppMode,
                        diagnosticError = mpErrorMessage
                    )
                    val mpErr = mpErrorMessage
                    val mpStateLabel = if (MediaProjectionTokenStore.lastError.value != null ||
                        (mpErr != null && !mpErr.startsWith("Токен MediaProjection отсутствует"))
                    ) {
                        "Ошибка MediaProjection"
                    } else {
                        "Ожидает разрешения («Весь экран»)"
                    }
                    _stats.update {
                        it.copy(
                            isRunning = true,
                            appMode = targetAppMode,
                            videoSourceMode = sourceMode,
                            usingMediaProjection = false,
                            virtualDisplayId = Display.DEFAULT_DISPLAY,
                            virtualDisplayDpi = 0,
                            mediaProjectionState = mpStateLabel,
                            lastMediaProjectionError = mpErrorMessage,
                            width = safeWidth,
                            height = safeHeight,
                            fps = safeFps,
                            bitRateMbps = (safeBitRate / 1_000_000).coerceAtLeast(1),
                            bitRateKbps = safeBitRate / 1_000,
                            activeCockpitWidget = if (targetAppMode == AppMode.MIRRORING) {
                                mpErrorMessage ?: "Ожидание MediaProjection («Весь экран») — откат в Кокпит отключён"
                            } else {
                                "Ожидание MediaProjection («Весь экран»)"
                            },
                            statusMessage = if (targetAppMode == AppMode.MIRRORING) {
                                "Зеркалирование: ${mpErrorMessage ?: "ожидание разрешения «Весь экран»"} (откат в Кокпит запрещён)"
                            } else {
                                "Ожидание разрешения MediaProjection («Весь экран») — резервный H.264 поток активен"
                            }
                        )
                    }
                }
            }

            true
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to initialize CockpitProjectionManager", t)
            runCatching { fullScreenGlScaler?.release() }
            fullScreenGlScaler = null
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { inputSurface?.release() }
            stopVideoSourceLocked(stopMediaProjection = false, updateStatus = false)
            _stats.update {
                it.copy(
                    isRunning = false,
                    appMode = targetAppMode,
                    videoSourceMode = sourceMode,
                    usingMediaProjection = false,
                    virtualDisplayId = Display.DEFAULT_DISPLAY,
                    spsPpsConfigured = false,
                    statusMessage = "Projection Init Error: ${t.message}"
                )
            }
            false
        }
    }

    private fun startPresentationRefreshLoop() {
        presentationRefreshJob?.cancel()
        presentationRefreshJob = externalScope.launch(Dispatchers.Main) {
            while (isActive && isEncoding.get()) {
                cockpitPresentation?.window?.decorView?.postInvalidate()
                delay(100L)
            }
        }
    }

    /**
     * Renders either the bright 30fps Synthetic Test Card ([VideoSourceMode.CANVAS_TEST_CARD])
     * or the CarLife Cockpit Launcher ([VideoSourceMode.VIRTUAL_DISPLAY] fallback) directly into
     * [surface] (`mediaCodec.createInputSurface()`) every ~33ms (`30 fps`) so `MediaCodec`
     * continuously emits live `SPS + PPS` and changing `IDR / P` frames and never goes idle.
     */
    private fun startCanvasFeederLoopIfNeeded(
        surface: Surface,
        width: Int,
        height: Int,
        frameRate: Int,
        sourceMode: VideoSourceMode,
        targetAppMode: AppMode = this.appMode,
        diagnosticError: String? = null
    ) {
        if (canvasFeederJob?.isActive == true) return
        val frameIntervalMs = if (frameRate == 30) {
            33L
        } else {
            (1_000L / frameRate.coerceIn(15, 60)).coerceAtLeast(16L)
        }

        canvasFeederJob = externalScope.launch(Dispatchers.Default) {
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = AndroidColor.parseColor("#0B0E14")
                style = Paint.Style.FILL
            }
            val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = AndroidColor.parseColor("#151A24")
                style = Paint.Style.FILL
            }
            val tilePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = AndroidColor.parseColor("#1E2636")
                style = Paint.Style.FILL
            }
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = AndroidColor.parseColor("#222938")
                style = Paint.Style.STROKE
                strokeWidth = 2f
            }
            val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = AndroidColor.parseColor("#00B4D8")
                style = Paint.Style.FILL
            }
            val emeraldBadgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = AndroidColor.parseColor("#064E3B")
                style = Paint.Style.FILL
            }
            val emeraldTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = AndroidColor.parseColor("#10B981")
                textSize = 20f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            val clockPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = AndroidColor.parseColor("#F1F5F9")
                textSize = 46f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = AndroidColor.parseColor("#F1F5F9")
                textSize = 24f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            val subtitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = AndroidColor.parseColor("#94A3B8")
                textSize = 18f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            }
            val appLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = AndroidColor.parseColor("#F1F5F9")
                textSize = 18f
                textAlign = Paint.Align.CENTER
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            }
            val testCardPaint = Paint(Paint.ANTI_ALIAS_FLAG)
            val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
            val testTimeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

            var frameSeq = 0L
            while (isActive && isEncoding.get() && surface.isValid) {
                val loopStart = SystemClock.uptimeMillis()
                try {
                    val canvas: AndroidCanvas? = surface.lockCanvas(null)
                    if (canvas != null) {
                        try {
                            val currentSeq = frameSeq++
                            when {
                                sourceMode == VideoSourceMode.CANVAS_TEST_CARD -> {
                                    drawTestCardFrame(
                                        canvas = canvas,
                                        width = width,
                                        height = height,
                                        frameSeq = currentSeq,
                                        timeWithMsString = testTimeFmt.format(Date()),
                                        paint = testCardPaint
                                    )
                                }
                                targetAppMode == AppMode.MIRRORING || sourceMode == VideoSourceMode.SCREEN_MIRRORING -> {
                                    // Strict No-Fallback rule: never render Cockpit Launcher UI in MIRRORING mode
                                    drawMirroringWaitingOrErrorFrame(
                                        canvas = canvas,
                                        width = width,
                                        height = height,
                                        frameSeq = currentSeq,
                                        timeString = testTimeFmt.format(Date()),
                                        diagnosticError = diagnosticError ?: _stats.value.lastMediaProjectionError,
                                        paint = testCardPaint
                                    )
                                }
                                else -> {
                                    drawCarLifeLauncherFrame(
                                        canvas = canvas,
                                        width = width,
                                        height = height,
                                        frameSeq = currentSeq,
                                        timeString = timeFmt.format(Date()),
                                        bgPaint = bgPaint,
                                        cardPaint = cardPaint,
                                        tilePaint = tilePaint,
                                        borderPaint = borderPaint,
                                        accentPaint = accentPaint,
                                        emeraldBadgeBgPaint = emeraldBadgeBgPaint,
                                        emeraldTextPaint = emeraldTextPaint,
                                        clockPaint = clockPaint,
                                        titlePaint = titlePaint,
                                        subtitlePaint = subtitlePaint,
                                        appLabelPaint = appLabelPaint
                                    )
                                }
                            }
                        } finally {
                            surface.unlockCanvasAndPost(canvas)
                        }
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "Canvas surface feeder stopped: ${t.message}")
                    break
                }

                val elapsed = SystemClock.uptimeMillis() - loopStart
                val sleepMs = (frameIntervalMs - elapsed).coerceAtLeast(4L)
                delay(sleepMs)
            }
        }
    }

    /**
     * Dedicated diagnostic frame rendered ONLY when [AppMode.MIRRORING] is selected and
     * `MediaProjection` has not yet been granted or threw an error, so the HU never receives
     * Cockpit Launcher UI by mistake and H.264 keep-alive stays active.
     */
    fun drawMirroringWaitingOrErrorFrame(
        canvas: AndroidCanvas,
        width: Int,
        height: Int,
        frameSeq: Long,
        timeString: String,
        diagnosticError: String?,
        paint: Paint = Paint(Paint.ANTI_ALIAS_FLAG)
    ) {
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)
        val scale = (h / 720f).coerceIn(0.6f, 1.4f)

        paint.style = Paint.Style.FILL
        paint.setShadowLayer(0f, 0f, 0f, AndroidColor.TRANSPARENT)
        paint.color = AndroidColor.parseColor("#0B0E14")
        canvas.drawRect(0f, 0f, w, h, paint)

        val cardRect = RectF(w * 0.08f, h * 0.14f, w * 0.92f, h * 0.86f)
        paint.color = AndroidColor.parseColor("#151A24")
        canvas.drawRoundRect(cardRect, 24f * scale, 24f * scale, paint)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3f * scale
        paint.color = if (diagnosticError != null) AndroidColor.parseColor("#F59E0B") else AndroidColor.parseColor("#00B4D8")
        canvas.drawRoundRect(cardRect, 24f * scale, 24f * scale, paint)

        paint.style = Paint.Style.FILL
        paint.textAlign = Paint.Align.CENTER
        paint.color = AndroidColor.parseColor("#00B4D8")
        paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        paint.textSize = 36f * scale
        canvas.drawText(
            "РЕЖИМ ЗЕРКАЛИРОВАНИЯ ЭКРАНА",
            w * 0.5f,
            h * 0.34f,
            paint
        )

        paint.color = if (diagnosticError != null) AndroidColor.parseColor("#F59E0B") else AndroidColor.WHITE
        paint.textSize = 26f * scale
        val mainMsg = if (diagnosticError != null) {
            "MediaProjection: ${diagnosticError.take(64)}"
        } else {
            "Подтвердите захват «Весь экран» на телефоне"
        }
        canvas.drawText(mainMsg, w * 0.5f, h * 0.48f, paint)

        paint.color = AndroidColor.parseColor("#94A3B8")
        paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        paint.textSize = 20f * scale
        canvas.drawText(
            "Откат в Кокпит отключён • $timeString • Кадр #$frameSeq",
            w * 0.5f,
            h * 0.62f,
            paint
        )

        val barWidth = (cardRect.width() - 80f * scale).coerceAtLeast(40f)
        val progress = ((frameSeq % 30L) / 30f) * barWidth
        paint.color = AndroidColor.parseColor("#00B4D8")
        canvas.drawRect(
            cardRect.left + 40f * scale,
            cardRect.bottom - 48f * scale,
            cardRect.left + 40f * scale + progress.coerceAtLeast(16f),
            cardRect.bottom - 40f * scale,
            paint
        )
    }

    /**
     * Bright 30fps synthetic Test Card rendered onto `MediaCodec.createInputSurface()`:
     * - Vibrant blue & green split backdrop + 7-color SMPTE bars at top and bottom
     * - Moving horizontal progress bar driven by [frameSeq] so every single frame changes pixels
     * - Large centered white text: `"JETTA VS7 TEST"`, current timestamp, and `"FRAME #<seq>"`.
     */
    fun drawTestCardFrame(
        canvas: AndroidCanvas,
        width: Int,
        height: Int,
        frameSeq: Long,
        timeWithMsString: String,
        paint: Paint = Paint(Paint.ANTI_ALIAS_FLAG)
    ) {
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)
        val scale = (h / 480f).coerceIn(0.6f, 2.5f)

        // 1. Bright split background: deep cobalt blue (left) + vivid emerald green (right)
        paint.style = Paint.Style.FILL
        paint.setShadowLayer(0f, 0f, 0f, AndroidColor.TRANSPARENT)
        paint.color = AndroidColor.rgb(0, 82, 204) // Bright blue
        canvas.drawRect(0f, 0f, w * 0.5f, h, paint)
        paint.color = AndroidColor.rgb(0, 148, 86) // Bright green
        canvas.drawRect(w * 0.5f, 0f, w, h, paint)

        // 2. Color bars (top 16% and bottom 16%)
        val barColors = intArrayOf(
            AndroidColor.WHITE,
            AndroidColor.rgb(255, 214, 0),   // Yellow
            AndroidColor.rgb(0, 229, 255),   // Cyan
            AndroidColor.rgb(0, 230, 118),   // Bright Green
            AndroidColor.rgb(255, 0, 229),   // Magenta
            AndroidColor.rgb(255, 23, 68),   // Red
            AndroidColor.rgb(41, 121, 255)   // Blue
        )
        val topBandH = h * 0.16f
        val bottomBandTop = h * 0.84f
        val barW = w / barColors.size.toFloat()
        for (i in barColors.indices) {
            paint.color = barColors[i]
            val left = i * barW
            val right = if (i == barColors.lastIndex) w else (i + 1) * barW
            canvas.drawRect(left, 0f, right, topBandH, paint)
            canvas.drawRect(
                left,
                bottomBandTop,
                right,
                h,
                paint.apply { color = barColors[barColors.lastIndex - i] }
            )
        }

        // 3. Moving frame sweep bar across top & bottom transitions so every 33ms frame has motion
        val sweepPos = ((frameSeq % 60L).toFloat() / 60f) * w
        val sweepW = (w * 0.12f).coerceAtLeast(24f)
        paint.color = AndroidColor.YELLOW
        canvas.drawRect(sweepPos, topBandH, (sweepPos + sweepW).coerceAtMost(w), topBandH + 10f * scale, paint)
        paint.color = AndroidColor.CYAN
        val revPos = w - sweepPos - sweepW
        canvas.drawRect(revPos.coerceAtLeast(0f), bottomBandTop - 10f * scale, (revPos + sweepW).coerceAtMost(w), bottomBandTop, paint)

        // 4. Crisp outer frame border
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 4f * scale
        paint.color = AndroidColor.WHITE
        canvas.drawRect(2f * scale, 2f * scale, w - 2f * scale, h - 2f * scale, paint)

        // 5. Semi-opaque dark center badge for maximum contrast of white text
        paint.style = Paint.Style.FILL
        paint.color = AndroidColor.argb(175, 8, 16, 32)
        val boxMarginX = w * 0.10f
        val boxTop = topBandH + 22f * scale
        val boxBottom = bottomBandTop - 22f * scale
        canvas.drawRoundRect(
            RectF(boxMarginX, boxTop, w - boxMarginX, boxBottom),
            24f * scale,
            24f * scale,
            paint
        )
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3f * scale
        paint.color = AndroidColor.WHITE
        canvas.drawRoundRect(
            RectF(boxMarginX, boxTop, w - boxMarginX, boxBottom),
            24f * scale,
            24f * scale,
            paint
        )

        // 6. Centered bold white text: "JETTA VS7 TEST", current time, and FRAME #N
        paint.style = Paint.Style.FILL
        paint.textAlign = Paint.Align.CENTER
        paint.color = AndroidColor.WHITE
        paint.setShadowLayer(4f * scale, 2f * scale, 2f * scale, AndroidColor.BLACK)

        val centerX = w * 0.5f
        val centerY = h * 0.5f

        paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        paint.textSize = 54f * scale
        canvas.drawText("JETTA VS7 TEST", centerX, centerY - 46f * scale, paint)

        paint.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        paint.textSize = 32f * scale
        canvas.drawText("TIME $timeWithMsString", centerX, centerY + 12f * scale, paint)

        paint.color = AndroidColor.rgb(255, 245, 157) // High-contrast bright warm white/yellow
        paint.textSize = 42f * scale
        canvas.drawText("FRAME #$frameSeq", centerX, centerY + 66f * scale, paint)

        paint.color = AndroidColor.WHITE
        paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        paint.textSize = 18f * scale
        canvas.drawText(
            "CANVAS INPUT SURFACE • ${width}x${height} • 30 FPS CBR",
            centerX,
            centerY + 104f * scale,
            paint
        )
        paint.setShadowLayer(0f, 0f, 0f, AndroidColor.TRANSPARENT)
    }

    private fun drawCarLifeLauncherFrame(
        canvas: AndroidCanvas,
        width: Int,
        height: Int,
        frameSeq: Long,
        timeString: String,
        bgPaint: Paint,
        cardPaint: Paint,
        tilePaint: Paint,
        borderPaint: Paint,
        accentPaint: Paint,
        emeraldBadgeBgPaint: Paint,
        emeraldTextPaint: Paint,
        clockPaint: Paint,
        titlePaint: Paint,
        subtitlePaint: Paint,
        appLabelPaint: Paint
    ) {
        val w = width.toFloat()
        val h = height.toFloat()
        val scale = (h / 720f).coerceIn(0.62f, 1.2f)
        clockPaint.textSize = 44f * scale
        titlePaint.textSize = 23f * scale
        subtitlePaint.textSize = 17f * scale
        appLabelPaint.textSize = 17f * scale
        emeraldTextPaint.textSize = 18f * scale

        // 1. Background (#0B0E14)
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        // 2. Left Dock Card
        val dockRight = (w * 0.25f).coerceIn(190f, 320f)
        val margin = 12f * scale
        val dockRect = RectF(margin, margin, dockRight, h - margin)
        canvas.drawRoundRect(dockRect, 20f * scale, 20f * scale, cardPaint)
        canvas.drawRoundRect(dockRect, 20f * scale, 20f * scale, borderPaint)

        // Clock & Live H.264 Badge
        val clockBaseline = margin + 48f * scale
        canvas.drawText(timeString, dockRect.left + 16f * scale, clockBaseline, clockPaint)
        val badgeW = 78f * scale
        val badgeH = 30f * scale
        val badgeRect = RectF(
            dockRight - badgeW - 12f * scale,
            margin + 18f * scale,
            dockRight - 12f * scale,
            margin + 18f * scale + badgeH
        )
        canvas.drawRoundRect(badgeRect, 10f * scale, 10f * scale, emeraldBadgeBgPaint)
        canvas.drawText("LIVE", badgeRect.left + 18f * scale, badgeRect.centerY() + 6f * scale, emeraldTextPaint)

        // Home & Back buttons in Dock
        val btnTop = margin + 68f * scale
        val btnHeight = 52f * scale
        val btnGap = 10f * scale
        val btnWidth = (dockRect.width() - 24f * scale - btnGap) / 2f
        val homeRect = RectF(dockRect.left + 12f * scale, btnTop, dockRect.left + 12f * scale + btnWidth, btnTop + btnHeight)
        val backRect = RectF(homeRect.right + btnGap, btnTop, dockRight - 12f * scale, btnTop + btnHeight)
        canvas.drawRoundRect(homeRect, 12f * scale, 12f * scale, tilePaint)
        canvas.drawRoundRect(homeRect, 12f * scale, 12f * scale, borderPaint)
        canvas.drawRoundRect(backRect, 12f * scale, 12f * scale, tilePaint)
        canvas.drawRoundRect(backRect, 12f * scale, 12f * scale, borderPaint)
        canvas.drawText("Домой", homeRect.centerX(), homeRect.centerY() + 6f * scale, appLabelPaint)
        canvas.drawText("Назад", backRect.centerX(), backRect.centerY() + 6f * scale, appLabelPaint)

        // Media Widget Card in Dock
        val mediaState = MediaControllerRepository.mediaState.value
        val mediaTop = (btnTop + btnHeight + 14f * scale).coerceAtLeast(h - 195f * scale)
        val mediaRect = RectF(dockRect.left + 10f * scale, mediaTop, dockRight - 10f * scale, h - margin - 10f * scale)
        canvas.drawRoundRect(mediaRect, 16f * scale, 16f * scale, tilePaint)
        canvas.drawRoundRect(mediaRect, 16f * scale, 16f * scale, borderPaint)
        canvas.drawText(
            mediaState.playerAppTitle.take(20),
            mediaRect.left + 12f * scale,
            mediaRect.top + 26f * scale,
            emeraldTextPaint
        )
        canvas.drawText(
            mediaState.trackTitle.take(16),
            mediaRect.left + 12f * scale,
            mediaRect.top + 52f * scale,
            titlePaint
        )
        canvas.drawText(
            mediaState.artistName.take(20),
            mediaRect.left + 12f * scale,
            mediaRect.top + 76f * scale,
            subtitlePaint
        )
        // Play button circle
        canvas.drawCircle(mediaRect.centerX(), mediaRect.bottom - 30f * scale, 20f * scale, accentPaint)

        // 3. Right App Grid Panel
        val gridPanelRect = RectF(dockRight + margin, margin, w - margin, h - margin)
        canvas.drawRoundRect(gridPanelRect, 20f * scale, 20f * scale, cardPaint)
        canvas.drawRoundRect(gridPanelRect, 20f * scale, 20f * scale, borderPaint)

        canvas.drawText(
            "JETTA Connect",
            gridPanelRect.left + 18f * scale,
            gridPanelRect.top + 36f * scale,
            titlePaint
        )

        // Subtle animated heartbeat indicator
        val pulseOffset = ((frameSeq % 60L) / 60f) * (gridPanelRect.width() - 36f * scale)
        canvas.drawCircle(gridPanelRect.right - 24f * scale, gridPanelRect.top + 28f * scale, 6f * scale, accentPaint)
        canvas.drawRect(
            gridPanelRect.left + 18f * scale,
            gridPanelRect.top + 48f * scale,
            gridPanelRect.left + 18f * scale + pulseOffset.coerceAtLeast(10f),
            gridPanelRect.top + 51f * scale,
            accentPaint
        )

        // Draw installed apps in a 4x3 grid
        val apps = CarLifeLauncherRepository.installedApps.value.take(12)
        val cols = 4
        val rows = 3
        val gridGap = 12f * scale
        val gridLeft = gridPanelRect.left + 18f * scale
        val gridTop = gridPanelRect.top + 64f * scale
        val availW = gridPanelRect.width() - 36f * scale
        val availH = gridPanelRect.height() - 80f * scale
        val cellW = (availW - (cols - 1) * gridGap) / cols
        val cellH = (availH - (rows - 1) * gridGap) / rows
        val iconSize = (cellH * 0.46f).toInt().coerceIn(32, 64)

        for (index in apps.indices) {
            val app = apps[index]
            val col = index % cols
            val row = index / cols
            val left = gridLeft + col * (cellW + gridGap)
            val top = gridTop + row * (cellH + gridGap)
            val cellRect = RectF(left, top, left + cellW, top + cellH)
            canvas.drawRoundRect(cellRect, 14f * scale, 14f * scale, tilePaint)
            canvas.drawRoundRect(cellRect, 14f * scale, 14f * scale, borderPaint)

            val iconBmp = runCatching { app.iconBitmap?.asAndroidBitmap() }.getOrNull()
            val iconLeft = (cellRect.centerX() - iconSize / 2f).toInt()
            val iconTop = (cellRect.top + 12f * scale).toInt()
            if (iconBmp != null && !iconBmp.isRecycled) {
                val dstRect = Rect(iconLeft, iconTop, iconLeft + iconSize, iconTop + iconSize)
                canvas.drawBitmap(iconBmp, null, dstRect, null)
            } else {
                canvas.drawCircle(cellRect.centerX(), iconTop + iconSize / 2f, iconSize * 0.42f, accentPaint)
            }

            val label = if (app.label.length > 13) app.label.take(12) + "…" else app.label
            canvas.drawText(
                label,
                cellRect.centerX(),
                cellRect.bottom - 12f * scale,
                appLabelPaint
            )
        }

        // Draw last touch feedback ring if present
        _stats.value.lastTouchPoint?.let { (tx, ty) ->
            canvas.drawCircle(tx, ty, 18f * scale, accentPaint)
        }
    }

    private suspend fun awaitDisplayRegistered(displayId: Int) {
        repeat(12) { attempt ->
            val resolved = displayManager.getDisplay(displayId)
            if (resolved != null && resolved.isValid) {
                if (attempt > 0) {
                    Log.d(TAG, "VirtualDisplay id=$displayId became ready after ${attempt * 25}ms")
                }
                return
            }
            delay(25L)
        }
    }

    private suspend fun showPresentationWithRetry(
        display: Display,
        targetWidth: Int,
        targetHeight: Int
    ): CockpitPresentation {
        var lastError: Throwable? = null
        val isPrivateDisplay = (display.flags and Display.FLAG_PRIVATE) != 0
        val windowType = if (isPrivateDisplay) {
            WINDOW_TYPE_PRIVATE_PRESENTATION
        } else {
            WINDOW_TYPE_PRESENTATION
        }

        for (attempt in 0 until 3) {
            try {
                return withContext(Dispatchers.Main.immediate) {
                    val baseDisplayContext = runCatching { appContext.createDisplayContext(display) }.getOrElse { appContext }
                    val effectiveDpi = computeCockpitDensityDpi(targetWidth)
                    // Synchronize Presentation densityDpi, fontScale=1.0, and exact encWidth x encHeight
                    val fixedConfig = Configuration(baseDisplayContext.resources.configuration).apply {
                        fontScale = 1.0f
                        densityDpi = effectiveDpi
                        screenWidthDp = (targetWidth * 160 / effectiveDpi).coerceAtLeast(320)
                        screenHeightDp = (targetHeight * 160 / effectiveDpi).coerceAtLeast(240)
                        smallestScreenWidthDp = minOf(screenWidthDp, screenHeightDp)
                    }
                    val displayContext = runCatching {
                        baseDisplayContext.createConfigurationContext(fixedConfig)
                    }.getOrElse { baseDisplayContext }

                    val presentation = runCatching {
                        CockpitPresentation(
                            outerContext = displayContext,
                            display = display,
                            statsFlow = _stats,
                            targetWidth = targetWidth,
                            targetHeight = targetHeight
                        ).also { it.show() }
                    }.getOrElse {
                        val winContext = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            runCatching {
                                displayContext.createWindowContext(display, windowType, null)
                            }.getOrElse { displayContext }
                        } else {
                            displayContext
                        }
                        CockpitPresentation(
                            outerContext = winContext,
                            display = display,
                            statsFlow = _stats,
                            targetWidth = targetWidth,
                            targetHeight = targetHeight
                        ).also { it.show() }
                    }
                    presentation
                }
            } catch (e: Throwable) {
                lastError = e
                delay(50L * (attempt + 1))
            }
        }
        throw (lastError as? WindowManager.InvalidDisplayException)
            ?: WindowManager.InvalidDisplayException("Unable to show Presentation on display ${display.displayId}: ${lastError?.message}")
    }

    /**
     * Force-unlocked immediately after `MSG_CMD_HU_PROTOCOL_VERSION (0x00018001)` / `VIDEO_ENCODER_START (0x00018009)`.
     *
     * 1. Sets `isVideoChannelReadyForStreaming = true`.
     * 2. Forces `MediaCodec` to generate a fresh sync keyframe (`PARAMETER_KEY_REQUEST_SYNC_FRAME = 0`).
     * 3. If `cachedSpsPps` and `lastKeyFrameAnnexB` are already cached in memory, immediately sends
     *    ONE combined `0x0002` packet (`cachedSpsPps + idrBytes`) per `VideoOutputThread.smali`.
     */
    fun unlockVideoChannelAndRequestSyncFrame() {
        val gateOpenElapsed = SystemClock.elapsedRealtime()
        awaitingFirstIdrAfterGateOpen.set(true)
        lastCodecFrameElapsedMs = gateOpenElapsed
        isVideoChannelReadyForStreaming = true
        mainHandler.post {
            cockpitPresentation?.window?.decorView?.postInvalidate()
        }
        fullScreenGlScaler?.requestRedrawLastFrame()

        val codec = mediaCodec ?: return
        runCatching {
            val params = Bundle().apply {
                putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            }
            codec.setParameters(params)
        }

        val idr = lastKeyFrameAnnexB
        if (cachedSpsPps != null &&
            idr != null &&
            awaitingFirstIdrAfterGateOpen.compareAndSet(true, false)
        ) {
            val tsMs = SystemClock.uptimeMillis() and 0x7FFF_FFFFL
            emitCombinedSpsPpsAndIdr(
                idrBytes = idr,
                timestampMs = tsMs
            )
        }

        // Nudge static displays / GL scaler if no fresh live encoded frame follows gate open.
        syncPulseJob?.cancel()
        syncPulseJob = externalScope.launch {
            for (waitMs in longArrayOf(250L, 450L)) {
                delay(waitMs)
                if (!isActive || !isVideoChannelReadyForStreaming || !isEncoding.get()) break
                if (lastLiveOutputElapsedMs >= gateOpenElapsed) break
                mainHandler.post {
                    cockpitPresentation?.window?.decorView?.postInvalidate()
                }
                fullScreenGlScaler?.requestRedrawLastFrame()
                requestEncoderSyncFrameOnly()
            }
        }
    }

    /**
     * Requests a fresh `IDR` sync frame from `MediaCodec` and sends ONE combined `SPS+PPS+IDR`
     * packet on `0x0002` ONLY if `isVideoChannelReadyForStreaming` is `true`.
     */
    fun requestInstantIdrKeyFrame() {
        mainHandler.post {
            cockpitPresentation?.window?.decorView?.postInvalidate()
        }
        val codec = mediaCodec ?: return
        runCatching {
            val params = Bundle().apply {
                putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            }
            codec.setParameters(params)
        }
        if (!isVideoChannelReadyForStreaming) return

        val idr = lastKeyFrameAnnexB
        if (idr != null) {
            val tsMs = SystemClock.uptimeMillis() and 0x7FFF_FFFFL
            emitCombinedSpsPpsAndIdr(
                idrBytes = idr,
                timestampMs = tsMs
            )
        }
    }

    /**
     * Rate-limited recovery IDR request invoked when [CarLifeUsbWriteQueue] drops stale P-frames
     * under USB congestion so the Jetta VS7 decoder heals immediately without IDR storms.
     */
    fun requestRecoveryIdrOnCongestion() {
        if (!isVideoChannelReadyForStreaming || !isEncoding.get()) return
        val now = SystemClock.elapsedRealtime()
        val prev = lastCongestionIdrRequestMs.get()
        if (now - prev < CONGESTION_IDR_COOLDOWN_MS) return
        if (lastCongestionIdrRequestMs.compareAndSet(prev, now)) {
            requestEncoderSyncFrameOnly()
        }
    }

    /**
     * Updates the observed dropped P-frame counter from USB transport for live diagnostics.
     */
    fun updateDroppedVideoPFrames(droppedCount: Long) {
        if (_stats.value.droppedVideoPFrames != droppedCount) {
            _stats.update { it.copy(droppedVideoPFrames = droppedCount) }
        }
    }

    /**
     * Notifies the projection pipeline when the physical phone display turns off or back on:
     * - On screen OFF: NEVER stops `MediaProjection` or `MediaCodec`; keeps CarLife `0x0002` alive.
     * - On screen ON: immediately requests a crisp IDR keyframe so the Head Unit resumes live video without delay.
     */
    fun onPhoneScreenStateChanged(isScreenOff: Boolean) {
        isPhoneScreenOffFlag = isScreenOff
        _stats.update { it.copy(isPhoneScreenOff = isScreenOff) }
        if (!isScreenOff && isVideoChannelReadyForStreaming && isEncoding.get()) {
            requestInstantIdrKeyFrame()
        }
    }

    /**
     * Matches original `VideoOutputThread.smali` (`outputSpsPpsAndFirstFrame` / `firstSendEncodeFrame`):
     * merges `cachedSpsPps + idrBytes` (avoiding duplicate SPS/PPS if the codec already prepended them)
     * and dispatches the entire keyframe in ONE `onEncodedVideoNal` call (ONE `sendVideoFrame` header).
     */
    private fun emitCombinedSpsPpsAndIdr(
        idrBytes: ByteArray,
        timestampMs: Long
    ): Int {
        if (idrBytes.isEmpty()) return 0
        val combinedPacket = CarLifeFrameCodec.mergeSpsPpsWithIdr(
            cachedSpsPps = cachedSpsPps,
            idrBytes = idrBytes
        )
        if (combinedPacket.isEmpty()) return 0

        onEncodedVideoNal(combinedPacket, timestampMs, true)
        _stats.update {
            it.copy(
                spsPpsConfigured = (cachedSpsPps != null || it.spsPpsConfigured),
                encodedNalFrames = it.encodedNalFrames + 1L,
                encodedBytes = it.encodedBytes + combinedPacket.size.toLong(),
                lastIdrBytes = combinedPacket.size
            )
        }
        return combinedPacket.size
    }

    /**
     * Isolated channel `0x0006` (`MSG_TOUCH_ACTION`) routing:
     * - **[AppMode.MIRRORING]:** dispatches **STRICTLY** through [CarLifeAccessibilityService] (`dispatchGesture`),
     *   mapping Head Unit `(1280×720)` coordinates into real smartphone screen bounds (`WindowManager.currentWindowMetrics.bounds`).
     * - **[AppMode.SHIZUKU_COCKPIT]:** scales `(1280×720)`, preserves `lastDownTime` from `ACTION_DOWN` to `ACTION_UP`,
     *   and forwards directly to [CarLifeShizukuManager.injectTouch] (`ICarLifeShizukuService`) with `virtualDisplayId`.
     * - **[AppMode.COCKPIT]:** dispatches **STRICTLY** into `presentation.window.decorView.dispatchTouchEvent(event)`
     *   with `lastDownTime` preserved from `ACTION_DOWN` to `ACTION_UP` and `1280×720` scaling. NEVER invokes
     *   [CarLifeAccessibilityService] in Cockpit mode.
     */
    suspend fun injectTouchPacket(packet: CarLifeTouchPacket): Boolean {
        val currentStats = _stats.value
        val touchCfg = TouchSettingsPreferences.config.value
        val encWidth = currentStats.width.coerceAtLeast(1)
        val encHeight = currentStats.height.coerceAtLeast(1)
        val touchBaseW = packet.huWidth.takeIf { it > 0 }?.toFloat() ?: encWidth.toFloat()
        val touchBaseH = packet.huHeight.takeIf { it > 0 }?.toFloat() ?: encHeight.toFloat()

        // Convert raw HU coordinates (huX, huY) into encoded video frame coordinates (frameX, frameY)
        val frameX = ((packet.rawX.toFloat() / touchBaseW) * encWidth.toFloat()).coerceIn(0f, encWidth.toFloat())
        val frameY = ((packet.rawY.toFloat() / touchBaseH) * encHeight.toFloat()).coerceIn(0f, encHeight.toFloat())

        return withContext(Dispatchers.Main.immediate) {
            if (appMode == AppMode.MIRRORING && (isMirroringPhoneScreenBroadcast || cockpitPresentation == null)) {
                val a11yService = CarLifeAccessibilityService.instance
                val cachedSize = lastKnownScreenSize
                val (screenW, screenH) = if (cachedSize != null && packet.androidAction != MotionEvent.ACTION_DOWN) {
                    cachedSize
                } else {
                    (a11yService?.getPhysicalScreenSize()
                        ?: CarLifeAccessibilityService.computePhysicalScreenSize(appContext)).also {
                        lastKnownScreenSize = it
                    }
                }
                val fitRect = computeMirrorContentRect(
                    encWidth = encWidth,
                    encHeight = encHeight,
                    screenWidth = screenW,
                    screenHeight = screenH
                )
                val isInsideActive = isFrameTouchInsideActiveArea(
                    frameX = frameX,
                    frameY = frameY,
                    fitRect = fitRect
                )
                val isSingleTapOrSynthetic = packet.synthesizeClickUp || packet.isLongPress || packet.isDoubleClick
                val isClosingActiveGestureUp =
                    !isInsideActive &&
                        !isSingleTapOrSynthetic &&
                        (packet.androidAction == MotionEvent.ACTION_UP || packet.androidAction == MotionEvent.ACTION_CANCEL) &&
                        isMirrorTouchSequenceActive

                if (!isInsideActive && !isClosingActiveGestureUp) {
                    if (packet.androidAction == MotionEvent.ACTION_MOVE && isMirrorTouchSequenceActive) {
                        return@withContext true
                    }
                    val skipDiag = "Пропуск чёрной полосы HU(${packet.rawX}, ${packet.rawY}) [Зеркалирование]"
                    _stats.update {
                        it.copy(
                            phoneScreenWidth = screenW,
                            phoneScreenHeight = screenH,
                            isPhoneLandscape = screenW > screenH,
                            contentOffsetX = fitRect.contentOffsetX,
                            contentOffsetY = fitRect.contentOffsetY,
                            contentWidth = fitRect.contentWidth,
                            contentHeight = fitRect.contentHeight,
                            lastTouchDiagnostic = skipDiag,
                            activeCockpitWidget = skipDiag,
                            statusMessage = skipDiag
                        )
                    }
                    return@withContext false
                }

                when {
                    isSingleTapOrSynthetic -> isMirrorTouchSequenceActive = false
                    packet.androidAction == MotionEvent.ACTION_DOWN -> isMirrorTouchSequenceActive = true
                    packet.androidAction == MotionEvent.ACTION_UP ||
                        packet.androidAction == MotionEvent.ACTION_CANCEL -> isMirrorTouchSequenceActive = false
                }

                val (phoneX, phoneY) = mapFrameTouchToPhoneScreen(
                    frameX = frameX,
                    frameY = frameY,
                    fitRect = fitRect,
                    screenWidth = screenW,
                    screenHeight = screenH,
                    applyEdgeGuard = touchCfg.edgeBackGuardEnabled
                )
                val isLandscape = screenW > screenH

                val a11yDispatched = a11yService?.handleMotionStream(
                    displayId = Display.DEFAULT_DISPLAY,
                    action = packet.androidAction,
                    x = phoneX,
                    y = phoneY,
                    synthesizeClickUp = packet.synthesizeClickUp,
                    isDoubleClick = packet.isDoubleClick,
                    isLongPress = packet.isLongPress
                ) ?: false

                val nowMs = SystemClock.elapsedRealtime()
                val shouldPublishStats = packet.androidAction != MotionEvent.ACTION_MOVE ||
                    a11yService == null ||
                    (nowMs - lastMirrorTouchStatsUpdateMs) >= 120L
                if (shouldPublishStats) {
                    lastMirrorTouchStatsUpdateMs = nowMs
                    val diagLine = if (a11yService != null) {
                        "HU(${packet.rawX}, ${packet.rawY}) → Target(${phoneX.toInt()}, ${phoneY.toInt()}) [Зеркалирование]"
                    } else {
                        "HU(${packet.rawX}, ${packet.rawY}) → Target(${phoneX.toInt()}, ${phoneY.toInt()}) [Зеркалирование • CarLifeAccessibilityService ВЫКЛ]"
                    }

                    _stats.update {
                        it.copy(
                            injectedTouches = it.injectedTouches + 1L,
                            lastTouchPoint = phoneX to phoneY,
                            phoneScreenWidth = screenW,
                            phoneScreenHeight = screenH,
                            isPhoneLandscape = isLandscape,
                            contentOffsetX = fitRect.contentOffsetX,
                            contentOffsetY = fitRect.contentOffsetY,
                            contentWidth = fitRect.contentWidth,
                            contentHeight = fitRect.contentHeight,
                            lastTouchDiagnostic = diagLine,
                            activeCockpitWidget = diagLine,
                            statusMessage = diagLine
                        )
                    }
                }
                return@withContext a11yDispatched
            }

            if (appMode == AppMode.SHIZUKU_COCKPIT) {
                val vDisplayId = virtualDisplay?.display?.displayId ?: currentStats.virtualDisplayId
                val scaledX = frameX
                val scaledY = frameY
                val layoutCfg = CarLifeUiLayoutPreferences.config.value
                val geometry = CarLifeViewportCalculator.computeWorkspaceGeometry(
                    totalWidthPx = encWidth,
                    totalHeightPx = encHeight,
                    pinAppsWindowInCarLife = layoutCfg.pinAppsWindowInCarLife,
                    isCarLifeContentActive = !isShizukuLauncherGridVisible,
                    force16by9Format = layoutCfg.force16by9Format
                )

                // Suppress sub-deadzone coordinate micro-jitter on ACTION_MOVE
                if (packet.androidAction == MotionEvent.ACTION_MOVE && !lastShizukuMoveX.isNaN()) {
                    val dx = scaledX - lastShizukuMoveX
                    val dy = scaledY - lastShizukuMoveY
                    if (dx * dx + dy * dy < touchCfg.moveDeadzonePxSq) {
                        return@withContext true
                    }
                }
                if (packet.androidAction == MotionEvent.ACTION_DOWN || packet.androidAction == MotionEvent.ACTION_MOVE) {
                    lastShizukuMoveX = scaledX
                    lastShizukuMoveY = scaledY
                } else if (packet.androidAction == MotionEvent.ACTION_UP || packet.androidAction == MotionEvent.ACTION_CANCEL) {
                    lastShizukuMoveX = Float.NaN
                    lastShizukuMoveY = Float.NaN
                }

                val nowUptime = SystemClock.uptimeMillis()
                val hitTarget = when {
                    isShizukuLauncherGridVisible && cockpitPresentation?.isShowing == true ->
                        ShizukuTouchTarget.PRESENTATION
                    geometry.isAppsPanelVisible && scaledX < geometry.appsPanelRect.right.toFloat() ->
                        ShizukuTouchTarget.LEFT_PANEL_OVERLAY
                    else ->
                        ShizukuTouchTarget.EXTERNAL_APP_SHIZUKU
                }

                val downTime = when (packet.androidAction) {
                    MotionEvent.ACTION_DOWN -> {
                        lastDownTime.set(nowUptime)
                        shizukuTouchDownTarget = hitTarget
                        nowUptime
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val saved = lastDownTime.get()
                        if (saved > 0L && (nowUptime - saved) <= 10_000L) {
                            saved
                        } else {
                            lastDownTime.set(nowUptime)
                            nowUptime
                        }
                    }
                    MotionEvent.ACTION_UP,
                    MotionEvent.ACTION_CANCEL -> {
                        val saved = lastDownTime.getAndSet(0L)
                        if (saved > 0L && (nowUptime - saved) <= 10_000L) saved else nowUptime
                    }
                    else -> {
                        val saved = lastDownTime.get()
                        if (saved > 0L && (nowUptime - saved) <= 10_000L) saved else nowUptime
                    }
                }
                val eventTime = maxOf(downTime, nowUptime)
                val activeTarget = if (shizukuTouchDownTarget != ShizukuTouchTarget.NONE) {
                    shizukuTouchDownTarget
                } else {
                    hitTarget
                }
                if (packet.androidAction == MotionEvent.ACTION_UP ||
                    packet.androidAction == MotionEvent.ACTION_CANCEL ||
                    packet.synthesizeClickUp
                ) {
                    shizukuTouchDownTarget = ShizukuTouchTarget.NONE
                    if (packet.synthesizeClickUp) {
                        lastDownTime.set(0L)
                    }
                }

                // Smart touch routing for SHIZUKU_COCKPIT:
                // 1) Presentation showing -> full 1280x720 decorView
                // 2) Pinned left apps panel (only when visible) -> ShizukuLeftPanelOverlay
                // 3) Remaining CarLife container -> Shizuku injectTouch -> VirtualDisplay
                val (directPanelView, localX, localY) = when (activeTarget) {
                    ShizukuTouchTarget.PRESENTATION ->
                        Triple(cockpitPresentation?.window?.decorView, scaledX, scaledY)
                    ShizukuTouchTarget.LEFT_PANEL_OVERLAY -> {
                        val panelView = shizukuLeftPanelViewForTesting
                            ?: shizukuLeftPanelOverlay?.rootView
                            ?: cockpitPresentation?.window?.decorView
                        Triple(panelView, scaledX, scaledY)
                    }
                    else -> Triple(null, scaledX, scaledY)
                }

                val diagLine = "HU(${packet.rawX}, ${packet.rawY}) → Target(${scaledX.toInt()}, ${scaledY.toInt()}) [Кокпит + Shizuku]"
                val nowElapsedMs = SystemClock.elapsedRealtime()
                val isTrailingDuplicateSyntheticClick =
                    packet.synthesizeClickUp &&
                        !packet.isDoubleClick &&
                        !packet.isLongPress &&
                        CarLifeAccessibilityService.isDuplicateTrailingTap(
                            lastTapElapsedMs = lastPresentedTapUpElapsedMs,
                            lastTapX = lastPresentedTapUpX,
                            lastTapY = lastPresentedTapUpY,
                            candidateX = scaledX,
                            candidateY = scaledY,
                            nowElapsedMs = nowElapsedMs
                        )
                if (isTrailingDuplicateSyntheticClick) {
                    return@withContext false
                }
                if (directPanelView != null) {
                    val dispatched = dispatchSynthesizedMotionEvent(
                        decorView = directPanelView,
                        downTime = downTime,
                        eventTime = eventTime,
                        action = packet.androidAction,
                        x = localX,
                        y = localY
                    )
                    if (packet.synthesizeClickUp) {
                        val clickDur = touchCfg.tapDurationMs.coerceIn(16L, 120L)
                        val upTime = maxOf(downTime + clickDur, SystemClock.uptimeMillis())
                        dispatchSynthesizedMotionEvent(
                            decorView = directPanelView,
                            downTime = downTime,
                            eventTime = upTime,
                            action = MotionEvent.ACTION_UP,
                            x = localX,
                            y = localY
                        )
                    }
                    if ((packet.androidAction == MotionEvent.ACTION_UP || packet.synthesizeClickUp) &&
                        !packet.isDoubleClick &&
                        !packet.isLongPress
                    ) {
                        lastPresentedTapUpElapsedMs = nowElapsedMs
                        lastPresentedTapUpX = scaledX
                        lastPresentedTapUpY = scaledY
                    }
                    _stats.update {
                        it.copy(
                            injectedTouches = it.injectedTouches + 1L,
                            lastTouchPoint = scaledX to scaledY,
                            lastTouchDiagnostic = diagLine,
                            activeCockpitWidget = diagLine,
                            statusMessage = diagLine
                        )
                    }
                    return@withContext dispatched
                }

                val shizukuDispatched = CarLifeShizukuManager.injectTouch(
                    action = packet.androidAction,
                    x = scaledX,
                    y = scaledY,
                    downTime = downTime,
                    eventTime = eventTime,
                    displayId = vDisplayId
                )
                if (shizukuDispatched && packet.synthesizeClickUp) {
                    val clickDur = touchCfg.tapDurationMs.coerceIn(16L, 120L)
                    val upTime = maxOf(downTime + clickDur, SystemClock.uptimeMillis())
                    CarLifeShizukuManager.injectTouch(
                        action = MotionEvent.ACTION_UP,
                        x = scaledX,
                        y = scaledY,
                        downTime = downTime,
                        eventTime = upTime,
                        displayId = vDisplayId
                    )
                }
                if ((packet.androidAction == MotionEvent.ACTION_UP || packet.synthesizeClickUp) &&
                    !packet.isDoubleClick &&
                    !packet.isLongPress
                ) {
                    lastPresentedTapUpElapsedMs = nowElapsedMs
                    lastPresentedTapUpX = scaledX
                    lastPresentedTapUpY = scaledY
                }

                val shizukuStatusMsg = if (shizukuDispatched) {
                    "Shizuku Touch ($diagLine) -> VD #$vDisplayId"
                } else {
                    "Touch 0x0006 получен, но Shizuku UserService (${CarLifeShizukuManager.status.value.statusLabel})"
                }

                _stats.update {
                    it.copy(
                        injectedTouches = it.injectedTouches + 1L,
                        lastTouchPoint = scaledX to scaledY,
                        lastTouchDiagnostic = diagLine,
                        activeCockpitWidget = diagLine,
                        statusMessage = shizukuStatusMsg
                    )
                }
                return@withContext shizukuDispatched
            }

            // AppMode.COCKPIT: Strictly dispatch to presentation.window.decorView.dispatchTouchEvent(event)
            // on main thread, preserving lastDownTime from ACTION_DOWN to ACTION_UP. Never invoke CarLifeAccessibilityService.
            val vDisplayId = virtualDisplay?.display?.displayId ?: Display.DEFAULT_DISPLAY
            val decorView = cockpitPresentation?.window?.decorView
            val currentSurfaceWidth = decorView?.width?.takeIf { it > 0 } ?: encWidth
            val currentSurfaceHeight = decorView?.height?.takeIf { it > 0 } ?: encHeight

            val scaledX = if (currentSurfaceWidth == encWidth) {
                frameX
            } else {
                (frameX * (currentSurfaceWidth.toFloat() / encWidth.toFloat())).coerceIn(0f, currentSurfaceWidth.toFloat())
            }
            val scaledY = if (currentSurfaceHeight == encHeight) {
                frameY
            } else {
                (frameY * (currentSurfaceHeight.toFloat() / encHeight.toFloat())).coerceIn(0f, currentSurfaceHeight.toFloat())
            }

            // Suppress sub-deadzone coordinate micro-jitter on ACTION_MOVE
            if (packet.androidAction == MotionEvent.ACTION_MOVE && !lastCockpitMoveX.isNaN()) {
                val dx = scaledX - lastCockpitMoveX
                val dy = scaledY - lastCockpitMoveY
                if (dx * dx + dy * dy < touchCfg.moveDeadzonePxSq) {
                    return@withContext true
                }
            }
            if (packet.androidAction == MotionEvent.ACTION_DOWN || packet.androidAction == MotionEvent.ACTION_MOVE) {
                lastCockpitMoveX = scaledX
                lastCockpitMoveY = scaledY
            } else if (packet.androidAction == MotionEvent.ACTION_UP || packet.androidAction == MotionEvent.ACTION_CANCEL) {
                lastCockpitMoveX = Float.NaN
                lastCockpitMoveY = Float.NaN
            }

            val nowElapsedMs = SystemClock.elapsedRealtime()
            val isTrailingDuplicateSyntheticClick =
                packet.synthesizeClickUp &&
                    !packet.isDoubleClick &&
                    !packet.isLongPress &&
                    CarLifeAccessibilityService.isDuplicateTrailingTap(
                        lastTapElapsedMs = lastPresentedTapUpElapsedMs,
                        lastTapX = lastPresentedTapUpX,
                        lastTapY = lastPresentedTapUpY,
                        candidateX = scaledX,
                        candidateY = scaledY,
                        nowElapsedMs = nowElapsedMs
                    )
            if (isTrailingDuplicateSyntheticClick) {
                return@withContext false
            }

            var viewDispatched = false
            if (decorView != null) {
                val nowUptime = SystemClock.uptimeMillis()
                val downTime = when (packet.androidAction) {
                    MotionEvent.ACTION_DOWN -> {
                        lastDownTime.set(nowUptime)
                        nowUptime
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val saved = lastDownTime.get()
                        if (saved > 0L && (nowUptime - saved) <= 10_000L) {
                            saved
                        } else {
                            lastDownTime.set(nowUptime)
                            nowUptime
                        }
                    }
                    MotionEvent.ACTION_UP,
                    MotionEvent.ACTION_CANCEL -> {
                        val saved = lastDownTime.getAndSet(0L)
                        if (saved > 0L && (nowUptime - saved) <= 10_000L) saved else nowUptime
                    }
                    else -> {
                        val saved = lastDownTime.get()
                        if (saved > 0L && (nowUptime - saved) <= 10_000L) saved else nowUptime
                    }
                }
                val eventTime = maxOf(downTime, nowUptime)

                viewDispatched = dispatchSynthesizedMotionEvent(
                    decorView = decorView,
                    downTime = downTime,
                    eventTime = eventTime,
                    action = packet.androidAction,
                    x = scaledX,
                    y = scaledY
                )

                if (packet.synthesizeClickUp) {
                    lastDownTime.set(0L)
                    val clickDur = touchCfg.tapDurationMs.coerceIn(16L, 120L)
                    val upTime = maxOf(downTime + clickDur, SystemClock.uptimeMillis())
                    dispatchSynthesizedMotionEvent(
                        decorView = decorView,
                        downTime = downTime,
                        eventTime = upTime,
                        action = MotionEvent.ACTION_UP,
                        x = scaledX,
                        y = scaledY
                    )
                }
            } else if (packet.androidAction == MotionEvent.ACTION_UP || packet.synthesizeClickUp) {
                // Canvas Test Card hit-test for app launch and media controls
                handleCanvasLauncherTap(
                    scaledX,
                    scaledY,
                    currentSurfaceWidth.toFloat(),
                    currentSurfaceHeight.toFloat(),
                    vDisplayId
                )
            }
            if ((packet.androidAction == MotionEvent.ACTION_UP || packet.synthesizeClickUp) &&
                !packet.isDoubleClick &&
                !packet.isLongPress
            ) {
                lastPresentedTapUpElapsedMs = nowElapsedMs
                lastPresentedTapUpX = scaledX
                lastPresentedTapUpY = scaledY
            }

            val diagLine = "HU(${packet.rawX}, ${packet.rawY}) → Target(${scaledX.toInt()}, ${scaledY.toInt()}) [Кокпит]"
            _stats.update {
                it.copy(
                    injectedTouches = it.injectedTouches + 1L,
                    lastTouchPoint = scaledX to scaledY,
                    lastTouchDiagnostic = diagLine,
                    activeCockpitWidget = diagLine,
                    statusMessage = "Cockpit Touch -> $diagLine"
                )
            }
            viewDispatched
        }
    }

    private fun handleCanvasLauncherTap(
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        vDisplayId: Int
    ) {
        val dockRight = (w * 0.24f).coerceIn(260f, 340f)
        if (x <= dockRight) {
            if (y >= h - 100f) {
                MediaControllerRepository.togglePlayPause()
            } else if (y in 90f..175f && x > dockRight / 2f) {
                runCatching { cockpitPresentation?.show() }
            }
            return
        }

        val apps = CarLifeLauncherRepository.installedApps.value.take(12)
        if (apps.isEmpty()) return
        val gridLeft = dockRight + 40f
        val gridTop = 100f
        val availW = (w - 16f) - dockRight - 64f
        val availH = (h - 32f) - 104f
        if (x < gridLeft || y < gridTop) return
        val col = (((x - gridLeft) / availW) * 4f).toInt().coerceIn(0, 3)
        val row = (((y - gridTop) / availH) * 3f).toInt().coerceIn(0, 2)
        val index = row * 4 + col
        if (index in apps.indices) {
            CarLifeLauncherRepository.launchAppOnVirtualDisplay(
                context = appContext,
                app = apps[index],
                targetDisplayId = vDisplayId
            )
        }
    }

    suspend fun injectHardKeyPacket(packet: CarLifeHardKeyPacket): Boolean {
        val code = packet.carLifeKeyCode
        val androidKey = packet.androidKeyCode
        val swapTracks = TouchSettingsPreferences.steeringWheelConfig.value.swapTrackButtons
        val resolvedAction = CarLifeHardKey.resolveAction(code, swapTrackButtons = swapTracks).let { action ->
            if (action != SteeringWheelAction.UNASSIGNED) {
                action
            } else {
                when (androidKey) {
                    KeyEvent.KEYCODE_MEDIA_PREVIOUS ->
                        if (swapTracks) SteeringWheelAction.NEXT_TRACK else SteeringWheelAction.PREVIOUS_TRACK
                    KeyEvent.KEYCODE_MEDIA_NEXT ->
                        if (swapTracks) SteeringWheelAction.PREVIOUS_TRACK else SteeringWheelAction.NEXT_TRACK
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> SteeringWheelAction.PLAY_PAUSE
                    KeyEvent.KEYCODE_VOICE_ASSIST -> SteeringWheelAction.VOICE_ASSISTANT
                    KeyEvent.KEYCODE_NAVIGATE_IN -> SteeringWheelAction.NAVIGATION
                    KeyEvent.KEYCODE_HOME -> SteeringWheelAction.HOME
                    KeyEvent.KEYCODE_BACK -> SteeringWheelAction.BACK
                    else -> SteeringWheelAction.UNASSIGNED
                }
            }
        }

        return withContext(Dispatchers.Main.immediate) {
            // 1. Media & Tracks (works across ALL 3 modes via MediaPlayerController + AudioManager fallback)
            when (resolvedAction) {
                SteeringWheelAction.PREVIOUS_TRACK -> {
                    MediaPlayerController.previous()
                    _stats.update {
                        it.copy(statusMessage = "HardKey PREV (code=$code, swap=$swapTracks) -> MediaPlayerController.previous()")
                    }
                    return@withContext true
                }

                SteeringWheelAction.NEXT_TRACK -> {
                    MediaPlayerController.next()
                    _stats.update {
                        it.copy(statusMessage = "HardKey NEXT (code=$code, swap=$swapTracks) -> MediaPlayerController.next()")
                    }
                    return@withContext true
                }

                SteeringWheelAction.PLAY_PAUSE -> {
                    MediaPlayerController.playPause()
                    _stats.update {
                        it.copy(statusMessage = "HardKey PLAY_PAUSE (code=$code) -> MediaPlayerController.playPause()")
                    }
                    return@withContext true
                }

                // 2. Voice Assistant (33 / 0x21 KEYCODE_VR_START)
                SteeringWheelAction.VOICE_ASSISTANT -> {
                    val launched = runCatching {
                        val voiceIntent = Intent(Intent.ACTION_VOICE_COMMAND).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        appContext.startActivity(voiceIntent)
                        true
                    }.getOrDefault(false)
                    _stats.update {
                        it.copy(
                            statusMessage = if (launched) {
                                "HardKey VR_START (code=$code) -> Voice Assistant"
                            } else {
                                "HardKey VR_START (code=$code) -> Voice Assistant не найден"
                            }
                        )
                    }
                    return@withContext launched
                }

                // 3. NAVI (13 / 0x0D)
                SteeringWheelAction.NAVIGATION -> {
                    val handled = when (appMode) {
                        AppMode.COCKPIT -> {
                            CockpitUiStateController.showMap()
                            runCatching { cockpitPresentation?.show() }
                            cockpitPresentation?.window?.decorView?.postInvalidate()
                            true
                        }
                        AppMode.SHIZUKU_COCKPIT -> {
                            val vDisplayId = virtualDisplay?.display?.displayId ?: _stats.value.virtualDisplayId
                            openShizukuNavigatorOrFallbackMap(vDisplayId)
                            true
                        }
                        AppMode.MIRRORING -> {
                            if (isMirroringPhoneScreenBroadcast || cockpitPresentation == null) {
                                val launched = CarLifeLauncherRepository.launchPreferredNavigatorOnDefaultDisplay(appContext)
                                if (launched) {
                                    true
                                } else {
                                    returnToMirroringCockpit()
                                    CockpitUiStateController.showMap()
                                    true
                                }
                            } else {
                                val launched = CarLifeLauncherRepository.launchPreferredNavigatorOnDefaultDisplay(appContext)
                                if (!launched) {
                                    CockpitUiStateController.showMap()
                                    runCatching { cockpitPresentation?.show() }
                                    cockpitPresentation?.window?.decorView?.postInvalidate()
                                }
                                true
                            }
                        }
                    }
                    _stats.update {
                        it.copy(statusMessage = "HardKey NAVI (code=$code) -> ${appMode.title}")
                    }
                    return@withContext handled
                }

                // 4. HOME (1 / 0x01)
                SteeringWheelAction.HOME -> {
                    return@withContext when (appMode) {
                        AppMode.MIRRORING -> {
                            if (!isMirroringPhoneScreenBroadcast && cockpitPresentation != null) {
                                CockpitUiStateController.navigateHomeInCockpit()
                                runCatching { cockpitPresentation?.show() }
                                cockpitPresentation?.window?.decorView?.postInvalidate()
                                _stats.update {
                                    it.copy(statusMessage = "Mirror Cockpit HardKey -> Домой (сетка приложений)")
                                }
                                true
                            } else {
                                val ok = CarLifeAccessibilityService.instance?.performHomeAction() == true
                                _stats.update {
                                    it.copy(statusMessage = "Mirror HardKey -> HOME (KeyCode=${KeyEvent.KEYCODE_HOME})")
                                }
                                ok
                            }
                        }
                        AppMode.SHIZUKU_COCKPIT -> {
                            val vDisplayId = virtualDisplay?.display?.displayId ?: _stats.value.virtualDisplayId
                            showShizukuLauncherGrid()
                            val sent = CarLifeShizukuManager.sendKeyEvent(KeyEvent.KEYCODE_HOME, vDisplayId)
                            _stats.update {
                                it.copy(statusMessage = "Shizuku HardKey -> HOME KeyCode=${KeyEvent.KEYCODE_HOME} (VD #$vDisplayId)")
                            }
                            sent || isShizukuLauncherGridVisible
                        }
                        AppMode.COCKPIT -> {
                            CockpitUiStateController.navigateHomeInCockpit()
                            runCatching { cockpitPresentation?.show() }
                            cockpitPresentation?.window?.decorView?.postInvalidate()
                            _stats.update {
                                it.copy(statusMessage = "Cockpit HardKey -> Домой (сетка приложений)")
                            }
                            true
                        }
                    }
                }

                // 5. BACK (14 / 0x0E)
                SteeringWheelAction.BACK -> {
                    return@withContext when (appMode) {
                        AppMode.MIRRORING -> {
                            if (!isMirroringPhoneScreenBroadcast && cockpitPresentation != null) {
                                val handledInCockpit = CockpitUiStateController.navigateBackInCockpit()
                                _stats.update {
                                    it.copy(statusMessage = "Mirror Cockpit HardKey -> Назад")
                                }
                                handledInCockpit || true
                            } else {
                                val ok = CarLifeAccessibilityService.instance?.performBackAction() == true
                                _stats.update {
                                    it.copy(statusMessage = "Mirror HardKey -> BACK (GLOBAL_ACTION_BACK)")
                                }
                                ok
                            }
                        }
                        AppMode.SHIZUKU_COCKPIT -> {
                            val vDisplayId = virtualDisplay?.display?.displayId ?: _stats.value.virtualDisplayId
                            val handledInCockpit = CockpitUiStateController.navigateBackInCockpit()
                            val handled = if (handledInCockpit) {
                                true
                            } else if (!isShizukuLauncherGridVisible) {
                                CarLifeShizukuManager.sendKeyEvent(KeyEvent.KEYCODE_BACK, vDisplayId)
                            } else {
                                true
                            }
                            _stats.update {
                                it.copy(statusMessage = "Shizuku HardKey -> Назад (VD #$vDisplayId)")
                            }
                            handled
                        }
                        AppMode.COCKPIT -> {
                            val handledInCockpit = CockpitUiStateController.navigateBackInCockpit()
                            _stats.update {
                                it.copy(statusMessage = "Cockpit HardKey -> Назад")
                            }
                            handledInCockpit || true
                        }
                    }
                }

                SteeringWheelAction.UNASSIGNED -> Unit
            }

            if (androidKey == KeyEvent.KEYCODE_UNKNOWN) {
                return@withContext false
            }

            if (appMode == AppMode.MIRRORING) {
                val a11yHandled = CarLifeAccessibilityService.instance
                    ?.handleSystemHardKey(androidKey) ?: false
                _stats.update {
                    it.copy(statusMessage = "Mirror HardKey -> KeyCode=$androidKey")
                }
                return@withContext a11yHandled
            }
            if (appMode == AppMode.SHIZUKU_COCKPIT) {
                val vDisplayId = virtualDisplay?.display?.displayId ?: _stats.value.virtualDisplayId
                val sent = CarLifeShizukuManager.sendKeyEvent(androidKey, vDisplayId)
                _stats.update {
                    it.copy(statusMessage = "Shizuku HardKey -> KeyCode=$androidKey (VD #$vDisplayId)")
                }
                return@withContext sent
            }
            val decorView = cockpitPresentation?.window?.decorView ?: return@withContext false
            val now = SystemClock.uptimeMillis()
            val downEvent = KeyEvent(now, now, KeyEvent.ACTION_DOWN, androidKey, 0)
            val upEvent = KeyEvent(now, now + 15L, KeyEvent.ACTION_UP, androidKey, 0)
            val downHandled = runCatching { decorView.dispatchKeyEvent(downEvent) }.getOrDefault(false)
            val upHandled = runCatching { decorView.dispatchKeyEvent(upEvent) }.getOrDefault(false)
            _stats.update {
                it.copy(
                    statusMessage = "Cockpit HardKey -> KeyCode=$androidKey"
                )
            }
            downHandled || upHandled
        }
    }

    suspend fun stopProjection() = projectionMutex.withLock {
        stopProjectionLocked(updateStatus = true)
    }

    private suspend fun stopEncoderOnlyLocked() {
        isEncoding.set(false)
        syncPulseJob?.cancel()
        syncPulseJob = null
        presentationRefreshJob?.cancel()
        presentationRefreshJob = null
        val feeder = canvasFeederJob
        canvasFeederJob = null
        val drainer = encoderDrainJob
        encoderDrainJob = null

        withContext(NonCancellable) {
            runCatching { feeder?.cancelAndJoin() }
            runCatching { drainer?.cancelAndJoin() }
        }

        runCatching { virtualDisplay?.surface = null }
        runCatching { fullScreenGlScaler?.release() }
        fullScreenGlScaler = null

        runCatching { mediaCodec?.stop() }
        runCatching { mediaCodec?.release() }
        mediaCodec = null

        runCatching { encoderInputSurface?.release() }
        encoderInputSurface = null
        cachedSpsPps = null
        cachedSpsAnnexB = null
        cachedPpsAnnexB = null
        lastKeyFrameAnnexB = null
    }

    private fun dismissPresentationSafely() {
        val existingOverlay = shizukuLeftPanelOverlay
        shizukuLeftPanelOverlay = null
        val existingFloatingOverlay = floatingCockpitVdOverlay
        floatingCockpitVdOverlay = null
        isShizukuLauncherGridVisible = true
        val existing = cockpitPresentation
        cockpitPresentation = null
        if (existingOverlay == null && existingFloatingOverlay == null && existing == null) return
        val dismissAction: () -> Unit = {
            runCatching { existingOverlay?.dismiss() }
            runCatching { existingFloatingOverlay?.dismiss() }
            runCatching { existing?.dismiss() }
            Unit
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            dismissAction()
        } else {
            mainHandler.post(dismissAction)
        }
    }

    private suspend fun dismissPresentationSafelySuspend() {
        val existingOverlay = shizukuLeftPanelOverlay
        shizukuLeftPanelOverlay = null
        val existingFloatingOverlay = floatingCockpitVdOverlay
        floatingCockpitVdOverlay = null
        isShizukuLauncherGridVisible = true
        val existing = cockpitPresentation
        cockpitPresentation = null
        if (existingOverlay == null && existingFloatingOverlay == null && existing == null) return
        withContext(NonCancellable + Dispatchers.Main.immediate) {
            runCatching { existingOverlay?.dismiss() }
            runCatching { existingFloatingOverlay?.dismiss() }
            runCatching { existing?.dismiss() }
        }
    }

    private suspend fun stopVideoSourceLocked(
        stopMediaProjection: Boolean,
        updateStatus: Boolean
    ) {
        mirroringCockpitAttachJob?.cancel()
        mirroringCockpitAttachJob = null
        stopEncoderOnlyLocked()
        resetTouchState()

        dismissPresentationSafelySuspend()

        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        virtualDisplayWidth = 0
        virtualDisplayHeight = 0
        virtualDisplayDpi = 0
        virtualDisplayIsMirrorOnly = false
        virtualDisplayFlags = 0

        if (stopMediaProjection) {
            runCatching {
                mediaProjectionCallback?.let { cb ->
                    mediaProjection?.unregisterCallback(cb)
                }
                mediaProjection?.stop()
            }
            mediaProjectionCallback = null
            mediaProjection = null
            MediaProjectionTokenStore.setActiveProjection(
                active = false,
                detail = "Проекция остановлена"
            )
        }

        if (updateStatus) {
            _stats.update {
                it.copy(
                    isRunning = false,
                    usingMediaProjection = false,
                    virtualDisplayId = Display.DEFAULT_DISPLAY,
                    virtualDisplayDpi = 0,
                    mediaProjectionState = if (stopMediaProjection) "Остановлена" else it.mediaProjectionState,
                    spsPpsConfigured = false,
                    statusMessage = "Projection Stopped"
                )
            }
        }
    }

    private suspend fun stopProjectionLocked(updateStatus: Boolean = true) {
        unregisterDisplayListenerIfNeeded()
        stopVideoSourceLocked(stopMediaProjection = true, updateStatus = updateStatus)
    }

    fun shutdown() {
        unregisterDisplayListenerIfNeeded()
        runCatching { encoderDrainDispatcher.close() }
    }

    private fun configureLowLatencyAvcEncoder(
        width: Int,
        height: Int,
        frameRate: Int,
        bitRate: Int
    ): MediaCodec {
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val caps = runCatching {
            codec.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
        }.getOrNull()

        val supportsBaseline = caps?.profileLevels?.any {
            it.profile == MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline
        } ?: true
        val supportsBaselineLevel3 = caps?.profileLevels?.any {
            it.profile == MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline &&
                it.level >= MediaCodecInfo.CodecProfileLevel.AVCLevel3
        } ?: true
        val supportsBaselineLevel31 = caps?.profileLevels?.any {
            it.profile == MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline &&
                it.level >= MediaCodecInfo.CodecProfileLevel.AVCLevel31
        } ?: true
        val supportsVbr = caps?.encoderCapabilities?.isBitrateModeSupported(
            MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
        ) ?: true

        val candidates = buildList {
            if (supportsBaseline && supportsBaselineLevel3 && supportsVbr) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    add(
                        "AVCProfileBaseline+Level3+VBR+LowLatency+SamsungQP" to buildPreferredAvcMediaFormat(
                            width = width,
                            height = height,
                            frameRate = frameRate,
                            bitRate = bitRate,
                            includeBaselineProfile = true,
                            targetLevel = MediaCodecInfo.CodecProfileLevel.AVCLevel3,
                            includeVbr = true,
                            includeVendorTimingKeys = true,
                            includeSamsungQpMax = true,
                            includeLowLatency = true
                        )
                    )
                }
                add(
                    "AVCProfileBaseline+Level3+VBR+SamsungQP" to buildPreferredAvcMediaFormat(
                        width = width,
                        height = height,
                        frameRate = frameRate,
                        bitRate = bitRate,
                        includeBaselineProfile = true,
                        targetLevel = MediaCodecInfo.CodecProfileLevel.AVCLevel3,
                        includeVbr = true,
                        includeVendorTimingKeys = true,
                        includeSamsungQpMax = true
                    )
                )
                add(
                    "AVCProfileBaseline+Level3+VBR" to buildPreferredAvcMediaFormat(
                        width = width,
                        height = height,
                        frameRate = frameRate,
                        bitRate = bitRate,
                        includeBaselineProfile = true,
                        targetLevel = MediaCodecInfo.CodecProfileLevel.AVCLevel3,
                        includeVbr = true,
                        includeVendorTimingKeys = true,
                        includeSamsungQpMax = false
                    )
                )
            }
            if (supportsBaseline && supportsBaselineLevel31 && supportsVbr) {
                add(
                    "AVCProfileBaseline+Level31+VBR" to buildPreferredAvcMediaFormat(
                        width = width,
                        height = height,
                        frameRate = frameRate,
                        bitRate = bitRate,
                        includeBaselineProfile = true,
                        targetLevel = MediaCodecInfo.CodecProfileLevel.AVCLevel31,
                        includeVbr = true,
                        includeVendorTimingKeys = true,
                        includeSamsungQpMax = true
                    )
                )
            }
            if (supportsBaseline && supportsVbr) {
                add(
                    "AVCProfileBaseline+VBR" to buildPreferredAvcMediaFormat(
                        width = width,
                        height = height,
                        frameRate = frameRate,
                        bitRate = bitRate,
                        includeBaselineProfile = true,
                        targetLevel = null,
                        includeVbr = true,
                        includeVendorTimingKeys = true,
                        includeSamsungQpMax = false
                    )
                )
            }
            if (supportsVbr) {
                add(
                    "GenericAVC+VBR" to buildPreferredAvcMediaFormat(
                        width = width,
                        height = height,
                        frameRate = frameRate,
                        bitRate = bitRate,
                        includeBaselineProfile = false,
                        targetLevel = null,
                        includeVbr = true,
                        includeVendorTimingKeys = true,
                        includeSamsungQpMax = false
                    )
                )
            }
            add(
                "GenericAVC+DefaultBitrateMode" to buildPreferredAvcMediaFormat(
                    width = width,
                    height = height,
                    frameRate = frameRate,
                    bitRate = bitRate,
                    includeBaselineProfile = false,
                    targetLevel = null,
                    includeVbr = false,
                    includeVendorTimingKeys = true,
                    includeSamsungQpMax = false
                )
            )
            add(
                "MinimalAVC+30fpsCap" to buildPreferredAvcMediaFormat(
                    width = width,
                    height = height,
                    frameRate = frameRate,
                    bitRate = bitRate,
                    includeBaselineProfile = false,
                    targetLevel = null,
                    includeVbr = false,
                    includeVendorTimingKeys = false,
                    includeSamsungQpMax = false,
                    includeFpsLimitKeys = true
                )
            )
            add(
                "MinimalAVC" to buildPreferredAvcMediaFormat(
                    width = width,
                    height = height,
                    frameRate = frameRate,
                    bitRate = bitRate,
                    includeBaselineProfile = false,
                    targetLevel = null,
                    includeVbr = false,
                    includeVendorTimingKeys = false,
                    includeSamsungQpMax = false,
                    includeFpsLimitKeys = false
                )
            )
        }

        var lastError: Exception? = null
        candidates.forEachIndexed { index, (label, candidate) ->
            try {
                if (index > 0) {
                    codec.reset()
                }
                codec.configure(candidate, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                lastConfiguredEncoderProfile = label
                lastConfiguredLowLatency = label.contains("LowLatency", ignoreCase = true)
                _stats.update {
                    it.copy(
                        activeEncoderProfile = label,
                        isLowLatencyEncoderActive = lastConfiguredLowLatency
                    )
                }
                Log.i(TAG, "Configured H.264 encoder in $label ($width×$height @ ${frameRate}fps, ${bitRate / 1000}kbps)")
                return codec
            } catch (e: Exception) {
                lastError = e
                Log.w(TAG, "H.264 config candidate $label rejected (${e.message}), trying next...")
            }
        }

        runCatching { codec.release() }
        throw lastError ?: IllegalStateException("Failed to configure H.264 MediaCodec encoder")
    }

    private fun rebuildCachedSpsPps(fallbackConfig: ByteArray? = null) {
        val sps = cachedSpsAnnexB
        val pps = cachedPpsAnnexB
        cachedSpsPps = when {
            sps != null && pps != null -> {
                ByteArray(sps.size + pps.size).apply {
                    System.arraycopy(sps, 0, this, 0, sps.size)
                    System.arraycopy(pps, 0, this, sps.size, pps.size)
                }
            }
            fallbackConfig != null && fallbackConfig.isNotEmpty() -> {
                CarLifeFrameCodec.normalizeConfigBuffer(fallbackConfig)
            }
            sps != null -> sps
            pps != null -> pps
            else -> null
        }
        _stats.update {
            it.copy(spsPpsConfigured = cachedSpsPps != null)
        }
    }

    private fun cacheConfigNalUnits(buffer: ByteArray, saveWholeBufferAsFallback: Boolean = false) {
        if (buffer.isEmpty()) return
        val nals = CarLifeFrameCodec.splitAnnexBNalUnits(buffer)
        var updated = false
        for (nal in nals) {
            val nalType = if (nal.size > 4) (nal[4].toInt() and 0x1F) else 0
            when (nalType) {
                7 -> {
                    cachedSpsAnnexB = nal
                    updated = true
                }
                8 -> {
                    cachedPpsAnnexB = nal
                    updated = true
                }
            }
        }
        if (updated || saveWholeBufferAsFallback) {
            rebuildCachedSpsPps(fallbackConfig = if (saveWholeBufferAsFallback) buffer else null)
        }
    }

    private suspend fun CoroutineScope.drainHardwareEncoderLoop(
        codec: MediaCodec,
        initialBitRate: Int
    ) {
        val bufferInfo = MediaCodec.BufferInfo()
        var pendingSliceFrames = 0L
        var pendingSliceBytes = 0L
        var fpsWindowStartMs = SystemClock.elapsedRealtime()
        var fpsWindowFrames = 0
        var fpsWindowIdrs = 0
        var lastScreenOffKeepAliveIdrMs = 0L

        fun maybePublishFps(nowMs: Long) {
            val elapsedFpsMs = nowMs - fpsWindowStartMs
            if (elapsedFpsMs >= 1000L) {
                val measuredFps = (fpsWindowFrames * 1000f) / elapsedFpsMs.coerceAtLeast(1L)
                val measuredIdrRate = (fpsWindowIdrs * 1000f) / elapsedFpsMs.coerceAtLeast(1L)
                fpsWindowStartMs = nowMs
                fpsWindowFrames = 0
                fpsWindowIdrs = 0
                _stats.update {
                    it.copy(
                        actualFps = measuredFps,
                        idrPerSec = measuredIdrRate,
                        activeEncoderProfile = lastConfiguredEncoderProfile,
                        isLowLatencyEncoderActive = lastConfiguredLowLatency
                    )
                }
            }
        }

        try {
            while (isActive && isEncoding.get()) {
                val outIndex = codec.dequeueOutputBuffer(bufferInfo, DEQUEUE_TIMEOUT_US)
                val loopNowMs = SystemClock.elapsedRealtime()
                maybePublishFps(loopNowMs)
                when {
                    outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        val nowElapsed = loopNowMs
                        // Per VideoOutputThread.smali: if no frame arrives from MediaCodec for >200 ms,
                        // send an empty MSG_VIDEO_HEARTBEAT (0x00020002, payloadLen = 0) instead of standalone SPS/PPS.
                        if (isVideoChannelReadyForStreaming &&
                            lastCodecFrameElapsedMs > 0L &&
                            (nowElapsed - lastCodecFrameElapsedMs) >= 200L
                        ) {
                            lastCodecFrameElapsedMs = nowElapsed
                            val keepAliveTs = SystemClock.uptimeMillis() and 0x7FFF_FFFFL
                            onVideoIdleHeartbeat(keepAliveTs)
                            if (isPhoneScreenOffFlag && (nowElapsed - lastScreenOffKeepAliveIdrMs) >= 2_000L) {
                                // While phone display is off, push a cached IDR every 2s so the HU stays locked on CarLife
                                val cachedIdr = lastKeyFrameAnnexB
                                if (cachedIdr != null) {
                                    lastScreenOffKeepAliveIdrMs = nowElapsed
                                    emitCombinedSpsPpsAndIdr(idrBytes = cachedIdr, timestampMs = keepAliveTs)
                                }
                            }
                            if (awaitingFirstIdrAfterGateOpen.get()) {
                                requestEncoderSyncFrameOnly()
                            }
                        }
                    }

                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFormat = codec.outputFormat
                        val sps = outFormat.getByteBuffer("csd-0")
                        val pps = outFormat.getByteBuffer("csd-1")
                        if (sps != null) {
                            val spsDup = sps.duplicate()
                            val bytes = ByteArray(spsDup.remaining())
                            spsDup.get(bytes)
                            cacheConfigNalUnits(bytes)
                        }
                        if (pps != null) {
                            val ppsDup = pps.duplicate()
                            val bytes = ByteArray(ppsDup.remaining())
                            ppsDup.get(bytes)
                            cacheConfigNalUnits(bytes)
                        }
                    }

                    outIndex >= 0 -> {
                        val encodedBuffer = codec.getOutputBuffer(outIndex)
                        if (encodedBuffer != null && bufferInfo.size > 0) {
                            val isCodecConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                            val isKeyFrameFlag = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0

                            encodedBuffer.position(bufferInfo.offset)
                            encodedBuffer.limit(bufferInfo.offset + bufferInfo.size)
                            val rawNal = ByteArray(bufferInfo.size)
                            encodedBuffer.get(rawNal)

                            val timestampMs = SystemClock.uptimeMillis() and 0x7FFF_FFFFL

                            // Per VideoOutputThread.smali: cache BUFFER_FLAG_CODEC_CONFIG (SPS+PPS) into cachedSpsPps
                            // and NEVER transmit it as a standalone packet.
                            if (isCodecConfig && !isKeyFrameFlag) {
                                cacheConfigNalUnits(rawNal, saveWholeBufferAsFallback = true)
                                codec.releaseOutputBuffer(outIndex, false)
                                continue
                            }

                            // Zero-allocation leading NAL header scan (only splits on rare inline SPS/PPS or non-Annex-B buffers)
                            val leading = CarLifeFrameCodec.inspectLeadingNalHeader(rawNal)
                            var containsIdrNal = isKeyFrameFlag || leading.hasIdr
                            if (leading.hasSps || leading.hasPps || !leading.hasAnnexBStartCode) {
                                cacheConfigNalUnits(rawNal)
                                if (!containsIdrNal && !leading.hasAnnexBStartCode) {
                                    containsIdrNal = CarLifeFrameCodec.splitAnnexBNalUnits(rawNal).any { nal ->
                                        nal.size > 4 && (nal[4].toInt() and 0x1F) == 5
                                    }
                                }
                            }

                            if (containsIdrNal) {
                                lastKeyFrameAnnexB = CarLifeFrameCodec.ensureAnnexBStartCode(rawNal)
                            }

                            // Pure config-only buffer without any video slice: never send standalone.
                            if (isCodecConfig && !containsIdrNal) {
                                codec.releaseOutputBuffer(outIndex, false)
                                continue
                            }

                            // STRICT GATE: Do NOT send any 0x0002 packets or increment counters
                            // while isVideoChannelReadyForStreaming == false (only cache SPS+PPS and last IDR).
                            if (!isVideoChannelReadyForStreaming) {
                                codec.releaseOutputBuffer(outIndex, false)
                                continue
                            }

                            if (containsIdrNal) {
                                fpsWindowFrames++
                                fpsWindowIdrs++
                                val nowLiveMs = SystemClock.elapsedRealtime()
                                lastCodecFrameElapsedMs = nowLiveMs
                                lastLiveOutputElapsedMs = nowLiveMs
                                awaitingFirstIdrAfterGateOpen.set(false)
                                if (pendingSliceFrames > 0L) {
                                    val flushFrames = pendingSliceFrames
                                    val flushBytes = pendingSliceBytes
                                    pendingSliceFrames = 0L
                                    pendingSliceBytes = 0L
                                    _stats.update {
                                        it.copy(
                                            encodedNalFrames = it.encodedNalFrames + flushFrames,
                                            encodedBytes = it.encodedBytes + flushBytes
                                        )
                                    }
                                }
                                // Send ONE combined packet: cachedSpsPps + idrBytes (unless already prepended)
                                emitCombinedSpsPpsAndIdr(
                                    idrBytes = rawNal,
                                    timestampMs = timestampMs
                                )
                            } else if (!awaitingFirstIdrAfterGateOpen.get()) {
                                fpsWindowFrames++
                                val nowLiveMs = SystemClock.elapsedRealtime()
                                lastCodecFrameElapsedMs = nowLiveMs
                                lastLiveOutputElapsedMs = nowLiveMs
                                // Regular P-frame (Slice): send as-is in ONE packet without splitting
                                val slicePacket = CarLifeFrameCodec.ensureAnnexBStartCode(rawNal)
                                onEncodedVideoNal(slicePacket, timestampMs, false)
                                pendingSliceFrames++
                                pendingSliceBytes += slicePacket.size.toLong()
                                if (pendingSliceFrames >= 15L) {
                                    val flushFrames = pendingSliceFrames
                                    val flushBytes = pendingSliceBytes
                                    pendingSliceFrames = 0L
                                    pendingSliceBytes = 0L
                                    _stats.update {
                                        it.copy(
                                            encodedNalFrames = it.encodedNalFrames + flushFrames,
                                            encodedBytes = it.encodedBytes + flushBytes
                                        )
                                    }
                                }
                            } else {
                                // Waiting for initial IDR after gate open: request sync frame and skip stale P-slice
                                requestEncoderSyncFrameOnly()
                            }
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "Hardware H.264 encoder drain loop ended: ${t.message}")
        } finally {
            if (mediaCodec === codec && isEncoding.compareAndSet(true, false)) {
                Log.w(TAG, "Hardware H.264 encoder drain loop exited unexpectedly; marking pipeline inactive for recovery")
                _stats.update { it.copy(isRunning = false) }
            }
        }
    }

    private fun dispatchSynthesizedMotionEvent(
        decorView: android.view.View,
        downTime: Long,
        eventTime: Long,
        action: Int,
        x: Float,
        y: Float
    ): Boolean {
        if (!x.isFinite() || !y.isFinite()) return false
        val event = MotionEvent.obtain(
            downTime,
            eventTime,
            action,
            x,
            y,
            0
        ).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        return try {
            runCatching { decorView.dispatchTouchEvent(event) }.getOrDefault(false)
        } finally {
            event.recycle()
        }
    }

    companion object {
        private const val TAG = "CockpitProjectionMgr"
        private const val VIRTUAL_DISPLAY_NAME = "CarLife_AppMirroring_Display"
        private const val DEQUEUE_TIMEOUT_US = 10_000L
        private const val CONGESTION_IDR_COOLDOWN_MS = 200L
        private const val WINDOW_TYPE_PRIVATE_PRESENTATION = 2030
        private const val WINDOW_TYPE_PRESENTATION = 2037
        const val DEFAULT_WIDTH = 1280
        const val DEFAULT_HEIGHT = 720
        const val DEFAULT_BITRATE_BPS = 2_000_000
        const val FIXED_VIRTUAL_DISPLAY_DPI = DisplayMetrics.DENSITY_MEDIUM // 160 dpi
        const val HD_VIRTUAL_DISPLAY_DPI = 200 // 200 dpi for 1280×720+ Cockpit / Shizuku displays
        const val MIRROR_VIRTUAL_DISPLAY_DPI = 180 // 160..200 dpi for smooth QHD+ -> 720p mirroring
        const val SAMSUNG_QP_P_MAX_KEY = "video-qp-p-max"
        const val SAMSUNG_QP_P_MAX_VALUE = 36

        /**
         * Auto-selects Cockpit / Cockpit+Shizuku VirtualDisplay DPI from the negotiated encoder width:
         * - `<= 1024` (e.g. `800×480`, `1024×600`, `1024×800`) → `160 dpi`
         * - `1025..1440` (e.g. `1280×720`) → `200 dpi`
         * - `> 1440` (e.g. `1920×1080`) → scaled proportionally (`~300 dpi`) to keep identical DP geometry
         */
        fun computeCockpitDensityDpi(encWidth: Int): Int = when {
            encWidth <= 1024 -> FIXED_VIRTUAL_DISPLAY_DPI
            encWidth <= 1440 -> HD_VIRTUAL_DISPLAY_DPI
            else -> kotlin.math.round((encWidth * HD_VIRTUAL_DISPLAY_DPI.toFloat()) / DEFAULT_WIDTH.toFloat())
                .toInt()
                .coerceIn(220, 320)
        }

        /**
         * Computes the `fit-center` content rectangle of the smartphone physical screen inside the
         * encoded H.264 frame (`encWidth × encHeight`), preserving aspect ratio without stretching.
         */
        fun computeFitCenterContentRect(
            encWidth: Int,
            encHeight: Int,
            screenWidth: Int,
            screenHeight: Int
        ): FitCenterContentRect {
            val safeEncW = encWidth.coerceAtLeast(1).toFloat()
            val safeEncH = encHeight.coerceAtLeast(1).toFloat()
            val safeScreenW = screenWidth.coerceAtLeast(1).toFloat()
            val safeScreenH = screenHeight.coerceAtLeast(1).toFloat()
            val scale = minOf(safeEncW / safeScreenW, safeEncH / safeScreenH)
            val contentW = (safeScreenW * scale).coerceAtLeast(1f)
            val contentH = (safeScreenH * scale).coerceAtLeast(1f)
            val offsetX = (safeEncW - contentW) / 2f
            val offsetY = (safeEncH - contentH) / 2f
            return FitCenterContentRect(
                contentOffsetX = offsetX,
                contentOffsetY = offsetY,
                contentWidth = contentW,
                contentHeight = contentH
            )
        }

        const val MIRROR_BORDER_TOLERANCE_PX = 6f

        /**
         * Returns `true` when `(frameX, frameY)` lies inside the active projected smartphone rectangle
         * ([FitCenterContentRect]) inside the encoded H.264 frame (with [borderTolerancePx] margin),
         * rejecting deep pillarbox/letterbox black-bar touches in Mirroring mode.
         */
        fun isFrameTouchInsideActiveArea(
            frameX: Float,
            frameY: Float,
            fitRect: FitCenterContentRect,
            borderTolerancePx: Float = MIRROR_BORDER_TOLERANCE_PX
        ): Boolean {
            val minX = fitRect.contentOffsetX - borderTolerancePx
            val maxX = fitRect.contentOffsetX + fitRect.contentWidth + borderTolerancePx
            val minY = fitRect.contentOffsetY - borderTolerancePx
            val maxY = fitRect.contentOffsetY + fitRect.contentHeight + borderTolerancePx
            return frameX in minX..maxX && frameY in minY..maxY
        }

        /**
         * Maps encoded-frame coordinates `(frameX, frameY)` to smartphone screen pixels `(phoneX, phoneY)`
         * using `fit-center` bounds and clamping outside clicks (`coerceIn(0f, 1f)`).
         */
        fun mapFrameTouchToPhoneScreen(
            frameX: Float,
            frameY: Float,
            fitRect: FitCenterContentRect,
            screenWidth: Int,
            screenHeight: Int,
            applyEdgeGuard: Boolean = true
        ): Pair<Float, Float> {
            val safeScreenW = screenWidth.coerceAtLeast(1).toFloat()
            val safeScreenH = screenHeight.coerceAtLeast(1).toFloat()
            val normX = ((frameX - fitRect.contentOffsetX) / fitRect.contentWidth.coerceAtLeast(1f)).coerceIn(0f, 1f)
            val normY = ((frameY - fitRect.contentOffsetY) / fitRect.contentHeight.coerceAtLeast(1f)).coerceIn(0f, 1f)
            var phoneX = (normX * safeScreenW).coerceIn(0f, (safeScreenW - 1f).coerceAtLeast(0f))
            val phoneY = (normY * safeScreenH).coerceIn(0f, (safeScreenH - 1f).coerceAtLeast(0f))
            if (applyEdgeGuard && safeScreenW > CarLifeAccessibilityService.EDGE_BACK_GUARD_PX * 4f) {
                phoneX = phoneX.coerceIn(
                    CarLifeAccessibilityService.EDGE_BACK_GUARD_PX,
                    (safeScreenW - 1f) - CarLifeAccessibilityService.EDGE_BACK_GUARD_PX
                )
            }
            return phoneX to phoneY
        }

        /**
         * Builds the preferred H.264 [MediaFormat] matching `MediaFormatUtils.smali` with strict
         * 30 FPS input capping for 120 Hz Samsung displays:
         * `1280×720`, VBR (`BITRATE_MODE_VBR = 1`), `AVCProfileBaseline (1)`, `AVCLevel3 (0x100)`,
         * `KEY_FRAME_RATE = 30`, `KEY_MAX_FPS_TO_ENCODER = 30f`, `KEY_CAPTURE_RATE = 30`,
         * `KEY_I_FRAME_INTERVAL = 2`, `KEY_OPERATING_RATE = 120`, `KEY_REPEAT_PREVIOUS_FRAME_AFTER = 100_000L`,
         * `KEY_PRIORITY = 0` (realtime), optional `KEY_LOW_LATENCY = 1` (API 30+),
         * and Samsung `video-qp-p-max = 36`.
         */
        internal fun buildPreferredAvcMediaFormat(
            width: Int = DEFAULT_WIDTH,
            height: Int = DEFAULT_HEIGHT,
            frameRate: Int = 30,
            bitRate: Int = DEFAULT_BITRATE_BPS,
            includeBaselineProfile: Boolean = true,
            targetLevel: Int? = MediaCodecInfo.CodecProfileLevel.AVCLevel3,
            includeVbr: Boolean = true,
            includeVendorTimingKeys: Boolean = true,
            includeSamsungQpMax: Boolean = true,
            includeFpsLimitKeys: Boolean = true,
            includeLowLatency: Boolean = false
        ): MediaFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
            )
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
            setInteger(MediaFormat.KEY_FRAME_RATE, frameRate)
            if (includeFpsLimitKeys) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, frameRate.toFloat())
                }
                setInteger(MediaFormat.KEY_CAPTURE_RATE, frameRate)
            }
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            if (includeBaselineProfile) {
                setInteger(
                    MediaFormat.KEY_PROFILE,
                    MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline
                )
                if (targetLevel != null) {
                    setInteger(MediaFormat.KEY_LEVEL, targetLevel)
                }
            }
            if (includeVbr) {
                setInteger(
                    MediaFormat.KEY_BITRATE_MODE,
                    MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
                )
            }
            if (includeVendorTimingKeys) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    setInteger(MediaFormat.KEY_PRIORITY, 0) // 0 = realtime priority
                    setInteger(MediaFormat.KEY_OPERATING_RATE, 120)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                }
                if (includeLowLatency && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                }
                setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L)
                if (includeSamsungQpMax) {
                    setInteger(SAMSUNG_QP_P_MAX_KEY, SAMSUNG_QP_P_MAX_VALUE)
                }
            }
        }
    }
}

private class PresentationLifecycleOwner :
    LifecycleOwner,
    ViewModelStoreOwner,
    SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val store = ViewModelStore()
    private val savedStateController = SavedStateRegistryController.create(this)
    private var destroyed = false

    override val lifecycle: Lifecycle
        get() = lifecycleRegistry

    override val viewModelStore: ViewModelStore
        get() = store

    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateController.savedStateRegistry

    fun onCreate() {
        if (destroyed || lifecycleRegistry.currentState != Lifecycle.State.INITIALIZED) return
        runCatching {
            savedStateController.performRestore(null)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        }
    }

    fun onStart() {
        if (destroyed) return
        runCatching {
            if (lifecycleRegistry.currentState == Lifecycle.State.INITIALIZED) {
                savedStateController.performRestore(null)
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
            }
            if (!lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            }
            if (!lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            }
        }
    }

    fun onStop() {
        if (destroyed) return
        runCatching {
            if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            }
            if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            }
        }
    }

    fun onDestroy() {
        if (destroyed) return
        destroyed = true
        runCatching {
            if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            }
            if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            }
            if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.CREATED)) {
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
            }
        }
        runCatching { store.clear() }
    }
}

/**
 * Android [Presentation] window rendered onto the `VirtualDisplay` when `MediaProjection` is active.
 */
class CockpitPresentation(
    outerContext: Context,
    display: Display,
    private val statsFlow: StateFlow<ProjectionPipelineStats>,
    val targetWidth: Int = CockpitProjectionManager.DEFAULT_WIDTH,
    val targetHeight: Int = CockpitProjectionManager.DEFAULT_HEIGHT
) : Presentation(outerContext, display) {

    private val lifecycleOwner = PresentationLifecycleOwner()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching {
            window?.apply {
                setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
                setGravity(android.view.Gravity.TOP or android.view.Gravity.START)
                setFlags(
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                )
                decorView.setPadding(0, 0, 0, 0)
                setLayout(targetWidth, targetHeight)
            }
        }

        lifecycleOwner.onCreate()

        val decorView = window?.decorView
        decorView?.setViewTreeLifecycleOwner(lifecycleOwner)
        decorView?.setViewTreeViewModelStoreOwner(lifecycleOwner)
        decorView?.setViewTreeSavedStateRegistryOwner(lifecycleOwner)

        val targetDisplayId = display.displayId
        val composeView = ComposeView(context).apply {
            layoutParams = ViewGroup.LayoutParams(targetWidth, targetHeight)
            setViewTreeLifecycleOwner(lifecycleOwner)
            setViewTreeViewModelStoreOwner(lifecycleOwner)
            setViewTreeSavedStateRegistryOwner(lifecycleOwner)
            setContent {
                val activeThemeMode by ThemePreferences.themeMode.collectAsState()
                MyApplicationTheme(themeMode = activeThemeMode) {
                    ProjectedCarLifeLauncherContainer(
                        virtualDisplayId = targetDisplayId,
                        statsFlow = statsFlow,
                        onBringLauncherToFront = {
                            runCatching { show() }
                        }
                    )
                }
            }
        }
        runCatching {
            setContentView(composeView, ViewGroup.LayoutParams(targetWidth, targetHeight))
            window?.setLayout(targetWidth, targetHeight)
        }
    }

    override fun onStart() {
        runCatching { super.onStart() }
        lifecycleOwner.onStart()
    }

    override fun onStop() {
        lifecycleOwner.onStop()
        runCatching { super.onStop() }
    }

    override fun dismiss() {
        runCatching { super.dismiss() }
        lifecycleOwner.onDestroy()
    }
}

@Composable
private fun ProjectedCarLifeLauncherContainer(
    virtualDisplayId: Int,
    statsFlow: StateFlow<ProjectionPipelineStats>,
    onBringLauncherToFront: () -> Unit
) {
    val stats by statsFlow.collectAsState()
    val media by MediaPlayerController.mediaState.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current

    val infiniteTransition = rememberInfiniteTransition(label = "h264_surface_keepalive")
    val pulsePhase by infiniteTransition.animateFloat(
        initialValue = 0.2f,
        targetValue = 0.9f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1000, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse_alpha"
    )

    Box(modifier = Modifier.fillMaxSize()) {
        CarLifeAppLauncherScreen(
            virtualDisplayId = virtualDisplayId,
            mediaState = media,
            onPlayPause = { MediaPlayerController.playPause() },
            onNextTrack = { MediaPlayerController.next() },
            onPreviousTrack = { MediaPlayerController.previous() },
            onRequestNotificationAccess = {},
            isShizukuMode = stats.appMode == AppMode.SHIZUKU_COCKPIT,
            onHomePressed = {
                CockpitUiStateController.navigateHomeInCockpit()
                if (stats.appMode == AppMode.SHIZUKU_COCKPIT) {
                    CarLifeShizukuManager.sendKeyEventAsync(KeyEvent.KEYCODE_HOME, virtualDisplayId)
                }
                onBringLauncherToFront()
            },
            onBackPressed = {
                if (!CockpitUiStateController.navigateBackInCockpit()) {
                    if (stats.appMode == AppMode.SHIZUKU_COCKPIT) {
                        CarLifeShizukuManager.sendKeyEventAsync(KeyEvent.KEYCODE_BACK, virtualDisplayId)
                    }
                }
            },
            onMapPressed = {
                if (stats.appMode == AppMode.SHIZUKU_COCKPIT) {
                    val launchedNative = CarLifeLauncherRepository.launchPreferredNavigatorOnShizuku(
                        context = context,
                        targetDisplayId = virtualDisplayId
                    )
                    if (!launchedNative) {
                        CockpitUiStateController.toggleMap()
                    }
                } else {
                    CockpitUiStateController.toggleMap()
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        val primaryAccent = MaterialTheme.colorScheme.primary
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawCircle(
                color = primaryAccent.copy(alpha = pulsePhase * 0.25f),
                radius = 3.dp.toPx(),
                center = Offset(size.width - 8.dp.toPx(), 8.dp.toPx())
            )

            stats.lastTouchPoint?.let { (tx, ty) ->
                val normX = (tx / stats.width.coerceAtLeast(1).toFloat()) * size.width
                val normY = (ty / stats.height.coerceAtLeast(1).toFloat()) * size.height
                val center = Offset(
                    normX.coerceIn(0f, size.width),
                    normY.coerceIn(0f, size.height)
                )
                drawCircle(
                    color = primaryAccent.copy(alpha = 0.28f),
                    radius = 24.dp.toPx(),
                    center = center
                )
                drawCircle(
                    color = Color.White,
                    radius = 24.dp.toPx(),
                    center = center,
                    style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.9f),
                    radius = 4.dp.toPx(),
                    center = center
                )
            }
        }
    }
}

private enum class ShizukuTouchTarget {
    NONE,
    PRESENTATION,
    LEFT_PANEL_OVERLAY,
    EXTERNAL_APP_SHIZUKU
}
