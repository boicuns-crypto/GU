package com.example.core.usb

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import androidx.core.content.ContextCompat
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.MotionEvent
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.core.audio.AudioCapturePreferences
import com.example.core.audio.AudioCaptureStats
import com.example.core.audio.CarLifeAudioCaptureManager
import com.example.core.carlife.CarLifeHardKeyPacket
import com.example.core.carlife.CarLifeTouchPacket
import com.example.core.config.AppEditionConfig
import com.example.core.input.CarLifeAccessibilityService
import com.example.core.input.TouchSettingsPreferences
import com.example.core.projection.AppMode
import com.example.core.projection.AppModePreferences
import com.example.core.projection.CarLifeUiLayoutPreferences
import com.example.core.projection.CarLifeViewportCalculator
import com.example.core.projection.CockpitProjectionManager
import com.example.core.projection.FloatingCockpitOverlay
import com.example.core.projection.FloatingCockpitOverlayPolicy
import com.example.core.projection.FloatingCockpitOverlayState
import com.example.core.projection.MediaProjectionTokenStore
import com.example.core.projection.ProjectionPipelineStats
import com.example.core.projection.ScreenKeepAliveManager
import com.example.core.projection.ScreenKeepAlivePreferences
import com.example.core.projection.ScreenKeepAliveState
import com.example.core.projection.VideoSourceMode
import com.example.core.shizuku.CarLifeShizukuManager
import com.example.feature.cockpit.AppLaunchMode
import com.example.feature.cockpit.CarLifeLauncherRepository
import com.example.feature.cockpit.CockpitUiStateController
import com.example.feature.cockpit.MediaPlayerController
import com.example.protocol.carlife.CarLifeChannel
import com.example.protocol.carlife.CarLifeControlSessionState
import com.example.protocol.carlife.CarLifeControlStateMachine
import com.example.protocol.carlife.CarLifeFrame
import com.example.protocol.carlife.CarLifeFrameCodec
import com.example.protocol.carlife.CarLifeHardKey
import com.example.protocol.carlife.CarLifeInputEvent
import com.example.protocol.carlife.CarLifeMsgType
import com.example.protocol.carlife.CarLifeTouchDecoder
import com.example.protocol.carlife.CarLifeTouchEventType
import com.example.protocol.carlife.HandshakeTestProfile
import com.example.ui.theme.ThemePreferences
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Diagnostic log entry representing a captured or injected CarLife binary packet.
 */
data class PacketLogEntry(
    val id: Long,
    val timestampFormatted: String,
    val direction: String,
    val channel: CarLifeChannel,
    val headerSizeBytes: Int,
    val payloadSizeBytes: Int,
    val mediaTimestampMs: Long,
    val serviceName: String?,
    val hexPreview: String
)

/**
 * Profile candidate tested by the Auto-Tester loop to unlock the Head Unit 90% screen.
 */
data class AutoTestProfile(
    val stepNumber: Int,
    val label: String,
    val width: Int,
    val height: Int,
    val bitrateBps: Int,
    val useNestedVideoHeader: Boolean = true,
    val forceAudioMultiplexerInit: Boolean = false
)

/**
 * Live progress state of the Auto-Tester (`Автоподбор параметров ГУ`).
 */
data class AutoTestState(
    val isRunning: Boolean = false,
    val currentStep: Int = 0,
    val totalSteps: Int = 0,
    val activeProfileLabel: String = "1280×720 • 2.0 Мбит/с • VBR 30fps • Baseline L3 • AOA 20B (0x00020001)",
    val statusMessage: String = "Авто-тестер отключён: зафиксирован профиль Jetta VS7 (1280×720 • 2.0 Мбит/с • VBR 30fps • AOA 20B)",
    val matchedProfileLabel: String? = "1280×720 • 2.0 Мбит/с • VBR 30fps • Baseline L3 • AOA 20B (0x00020001)",
    val audioInitForced: Boolean = true
)

/**
 * Real-time state exposed by [BridgeForegroundService] to the diagnostic UI and protocol modules.
 */
data class BridgeRuntimeState(
    val isServiceRunning: Boolean = false,
    val wakeLockHeld: Boolean = false,
    val transportState: UsbTransportState = UsbTransportState.Disconnected,
    val controlSession: CarLifeControlSessionState = CarLifeControlSessionState(),
    val projectionStats: ProjectionPipelineStats = ProjectionPipelineStats(),
    val audioCaptureStats: AudioCaptureStats = AudioCaptureStats(),
    val screenKeepAliveState: ScreenKeepAliveState = ScreenKeepAliveState(),
    val droppedVideoPFrames: Long = 0L,
    val isVideoChannelReadyForStreaming: Boolean = false,
    val useNestedVideoMsgHeader: Boolean = true,
    val appMode: AppMode = AppMode.MIRRORING,
    val logPacketsInUi: Boolean = false,
    val mutePhoneSpeakerDuringUsbAudio: Boolean = true,
    val videoSourceMode: VideoSourceMode = VideoSourceMode.SCREEN_MIRRORING,
    val appLaunchMode: AppLaunchMode = AppLaunchMode.VIRTUAL_DISPLAY_IF_AVAILABLE,
    val handshakeTestProfile: HandshakeTestProfile = HandshakeTestProfile.TEST_4_AUDIO_VIDEO_NO_SCREEN,
    val isAutoHuResolution: Boolean = true,
    val configuredWidth: Int = 1280,
    val configuredHeight: Int = 720,
    val configuredBitrateBps: Int = 2_000_000,
    val applyResolutionOnCableConnect: Boolean = false,
    val autoTestState: AutoTestState = AutoTestState(),
    val lastTouchOrKeyEvent: String = "None — Waiting for Touch/Hardkey Channel (0x0006)",
    val lastSteeringWheelKeyEvent: String = "Ожидание нажатия кнопки на руле (0x00060008)",
    val rxBytes: Long = 0L,
    val txBytes: Long = 0L,
    val rxFrames: Long = 0L,
    val txFrames: Long = 0L,
    val channelFrameCounts: Map<CarLifeChannel, Long> = CarLifeChannel.entries.associateWith { 0L },
    val commandPacketLogs: List<PacketLogEntry> = emptyList(),
    val videoPacketLogs: List<PacketLogEntry> = emptyList(),
    val packetLogs: List<PacketLogEntry> = emptyList(),
    val lastProtocolEvent: String = "Idle — Waiting for Jetta VS7 (MQB) Baidu CarLife USB AOA attachment"
)

/**
 * Process-wide reactive telemetry bus so [MainActivity] and protocol engines can observe
 * live USB AOA state, `CockpitProjectionManager` H.264 stats, Touch/Hardkey events, and binary frame dumps.
 */
object BridgeTelemetryBus {
    private val _runtimeState = MutableStateFlow(BridgeRuntimeState())
    val runtimeState: StateFlow<BridgeRuntimeState> = _runtimeState.asStateFlow()

    private var logSequence = 0L

    fun setHandshakeTestProfile(profile: HandshakeTestProfile, context: Context? = null) {
        if (context != null) {
            VideoResolutionPreferences.saveHandshakeProfileId(context, profile.id)
        }
        _runtimeState.update {
            it.copy(
                handshakeTestProfile = profile,
                lastProtocolEvent = "Профиль 0x00018001 выбран: ${profile.shortTitle}"
            )
        }
    }

    fun setBitratePreference(bitrateBps: Int, context: Context? = null) {
        val safeBps = bitrateBps.coerceIn(400_000, 12_000_000)
        if (context != null) {
            VideoResolutionPreferences.saveBitrateBps(context, safeBps)
        }
        _runtimeState.update {
            it.copy(configuredBitrateBps = safeBps)
        }
    }

    fun restoreSavedAppMode(context: Context): AppMode {
        val saved = if (AppEditionConfig.isMirrorOnly) {
            AppMode.MIRRORING
        } else {
            AppModePreferences.loadAppMode(context)
        }
        val savedMuteSpeaker = AudioCapturePreferences.loadMutePhoneSpeaker(context)
        val savedAutoRes = VideoResolutionPreferences.isAutoHuResolution(context)
        val savedManualW = VideoResolutionPreferences.loadManualWidth(context)
        val savedManualH = VideoResolutionPreferences.loadManualHeight(context)
        val savedBitrateBps = VideoResolutionPreferences.loadBitrateBps(context)
        val savedNestedHeader = VideoResolutionPreferences.loadNestedVideoHeader(context)
        val savedApplyOnCable = VideoResolutionPreferences.isApplyResolutionOnCableConnect(context)
        val savedProfile = HandshakeTestProfile.fromId(
            VideoResolutionPreferences.loadHandshakeProfileId(context)
        )
        applyAppModeState(saved, eventNote = "Восстановлен режим: ${saved.title}")
        _runtimeState.update {
            it.copy(
                isAutoHuResolution = savedAutoRes,
                configuredWidth = if (savedAutoRes) it.configuredWidth else savedManualW,
                configuredHeight = if (savedAutoRes) it.configuredHeight else savedManualH,
                configuredBitrateBps = savedBitrateBps,
                applyResolutionOnCableConnect = savedApplyOnCable,
                useNestedVideoMsgHeader = savedNestedHeader,
                handshakeTestProfile = savedProfile,
                controlSession = it.controlSession.copy(
                    isAutoHuResolution = savedAutoRes,
                    negotiatedVideoWidth = if (savedAutoRes) it.controlSession.negotiatedVideoWidth else savedManualW,
                    negotiatedVideoHeight = if (savedAutoRes) it.controlSession.negotiatedVideoHeight else savedManualH
                ),
                mutePhoneSpeakerDuringUsbAudio = savedMuteSpeaker,
                audioCaptureStats = it.audioCaptureStats.copy(
                    mutePhoneSpeakerDuringUsbAudio = savedMuteSpeaker
                )
            )
        }
        return saved
    }

    fun setApplyResolutionOnCableConnect(enabled: Boolean, context: Context? = null) {
        if (context != null) {
            VideoResolutionPreferences.saveApplyResolutionOnCableConnect(context, enabled)
        }
        _runtimeState.update { current ->
            current.copy(
                applyResolutionOnCableConnect = enabled,
                lastProtocolEvent = if (enabled) {
                    "Разрешение потока при подключении кабеля: ВКЛ (со след. сессии, без изменения экрана телефона)"
                } else {
                    "Разрешение потока при подключении кабеля: ВЫКЛ"
                }
            )
        }
    }

    fun setVideoResolutionPreference(
        isAuto: Boolean,
        width: Int = _runtimeState.value.configuredWidth,
        height: Int = _runtimeState.value.configuredHeight,
        context: Context? = null
    ) {
        if (context != null) {
            VideoResolutionPreferences.save(context, isAuto = isAuto, manualWidth = width, manualHeight = height)
        }
        _runtimeState.update { current ->
            val targetW = if (isAuto) {
                val reqW = current.controlSession.huRequestedWidth
                if (reqW in 480..3840) {
                    com.example.protocol.carlife.CarlifeVideoEncoderInfoProto.alignToMultipleOf16(reqW, 480, 3840)
                } else {
                    1280
                }
            } else {
                width.coerceIn(480, 3840)
            }
            val targetH = if (isAuto) {
                val reqH = current.controlSession.huRequestedHeight
                if (reqH in 272..2160) {
                    com.example.protocol.carlife.CarlifeVideoEncoderInfoProto.alignToMultipleOf16(reqH, 272, 2160)
                } else {
                    720
                }
            } else {
                height.coerceIn(272, 2160)
            }
            current.copy(
                isAutoHuResolution = isAuto,
                configuredWidth = targetW,
                configuredHeight = targetH,
                controlSession = current.controlSession.copy(
                    isAutoHuResolution = isAuto,
                    negotiatedVideoWidth = targetW,
                    negotiatedVideoHeight = targetH
                ),
                lastProtocolEvent = if (isAuto) {
                    "Разрешение видео: Авто (от ГУ) → ${targetW}×${targetH}"
                } else {
                    "Разрешение видео (ручное): ${targetW}×${targetH}"
                }
            )
        }
    }

    fun setAppMode(mode: AppMode, context: Context? = null) {
        val effectiveMode = if (AppEditionConfig.isMirrorOnly) AppMode.MIRRORING else mode
        if (context != null) {
            AppModePreferences.saveAppMode(context, effectiveMode)
        }
        applyAppModeState(effectiveMode, eventNote = "Режим работы: ${effectiveMode.title}")
    }

    private fun applyAppModeState(mode: AppMode, eventNote: String) {
        val mappedSource = when (mode) {
            AppMode.MIRRORING -> VideoSourceMode.SCREEN_MIRRORING
            AppMode.COCKPIT, AppMode.SHIZUKU_COCKPIT -> VideoSourceMode.VIRTUAL_DISPLAY
        }
        val mappedLaunch = when (mode) {
            AppMode.MIRRORING -> AppLaunchMode.SCREEN_MIRRORING
            AppMode.COCKPIT -> AppLaunchMode.VIRTUAL_DISPLAY_IF_AVAILABLE
            AppMode.SHIZUKU_COCKPIT -> AppLaunchMode.SHIZUKU_VIRTUAL_DISPLAY
        }
        CarLifeLauncherRepository.setAppLaunchMode(mappedLaunch)
        _runtimeState.update {
            it.copy(
                appMode = mode,
                videoSourceMode = mappedSource,
                appLaunchMode = mappedLaunch,
                lastProtocolEvent = eventNote
            )
        }
    }

    fun setLogPacketsInUi(enabled: Boolean) {
        _runtimeState.update {
            it.copy(
                logPacketsInUi = enabled,
                lastProtocolEvent = if (enabled) {
                    "Логирование пакетов в UI: ВКЛ"
                } else {
                    "Логирование пакетов в UI: ВЫКЛ (макс. производительность)"
                }
            )
        }
    }

    fun setMutePhoneSpeakerDuringUsbAudio(enabled: Boolean, context: Context? = null) {
        if (context != null) {
            AudioCapturePreferences.saveMutePhoneSpeaker(context, enabled)
        }
        _runtimeState.update {
            it.copy(
                mutePhoneSpeakerDuringUsbAudio = enabled,
                audioCaptureStats = it.audioCaptureStats.copy(
                    mutePhoneSpeakerDuringUsbAudio = enabled,
                    isSilenceWarningActive = if (enabled) it.audioCaptureStats.isSilenceWarningActive else false,
                    silenceWarningMessage = if (enabled) it.audioCaptureStats.silenceWarningMessage else null
                ),
                lastProtocolEvent = if (enabled) {
                    "Глушить динамик телефона при USB-звуке: ВКЛ"
                } else {
                    "Глушить динамик телефона при USB-звуке: ВЫКЛ"
                }
            )
        }
    }

    fun setVideoSourceMode(mode: VideoSourceMode, context: Context? = null) {
        val effectiveSource = if (AppEditionConfig.isMirrorOnly) VideoSourceMode.SCREEN_MIRRORING else mode
        val mappedAppMode = when {
            effectiveSource == VideoSourceMode.SCREEN_MIRRORING -> AppMode.MIRRORING
            _runtimeState.value.appMode == AppMode.SHIZUKU_COCKPIT -> AppMode.SHIZUKU_COCKPIT
            else -> AppMode.COCKPIT
        }
        val mappedLaunch = when (mappedAppMode) {
            AppMode.MIRRORING -> AppLaunchMode.SCREEN_MIRRORING
            AppMode.SHIZUKU_COCKPIT -> AppLaunchMode.SHIZUKU_VIRTUAL_DISPLAY
            AppMode.COCKPIT -> AppLaunchMode.VIRTUAL_DISPLAY_IF_AVAILABLE
        }
        if (context != null) {
            AppModePreferences.saveAppMode(context, mappedAppMode)
        }
        CarLifeLauncherRepository.setAppLaunchMode(mappedLaunch)
        _runtimeState.update {
            it.copy(
                appMode = mappedAppMode,
                videoSourceMode = effectiveSource,
                appLaunchMode = mappedLaunch,
                lastProtocolEvent = "Источник видео: ${effectiveSource.title}"
            )
        }
    }

    fun setAppLaunchMode(mode: AppLaunchMode) {
        CarLifeLauncherRepository.setAppLaunchMode(mode)
        _runtimeState.update {
            it.copy(
                appLaunchMode = mode,
                lastProtocolEvent = "Режим запуска приложений: ${mode.title}"
            )
        }
    }

    fun updateState(transform: (BridgeRuntimeState) -> BridgeRuntimeState) {
        _runtimeState.update(transform)
    }

    fun recordFrame(
        direction: String,
        frame: CarLifeFrame,
        rxBytesTotal: Long? = null,
        txBytesTotal: Long? = null,
        rxFramesTotal: Long? = null,
        txFramesTotal: Long? = null,
        protocolNote: String? = null,
        serviceNameOverride: String? = null,
        forceLog: Boolean = false
    ) {
        if (!_runtimeState.value.logPacketsInUi && !forceLog) {
            recordFrameCountersOnly(
                channel = frame.channel,
                rxBytesTotal = rxBytesTotal,
                txBytesTotal = txBytesTotal,
                rxFramesTotal = rxFramesTotal,
                txFramesTotal = txFramesTotal
            )
            return
        }
        val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        val cmdMsg = frame.parseCommandMessageOrNull()
        val isVideo = frame.channel == CarLifeChannel.VIDEO
        val isAoA20BVideo = isVideo && !frame.header.includeOuterTimestamp && frame.payload.size >= 12
        val effectiveHeaderBytes = if (isAoA20BVideo) 20 else frame.header.headerSizeBytes
        val effectivePayloadBytes = if (isAoA20BVideo) (frame.payload.size - 12) else frame.payload.size
        val hexMaxBytes = when {
            direction.startsWith("RX") -> Int.MAX_VALUE
            !isVideo -> frame.payload.size.coerceAtLeast(16)
            else -> 48
        }

        val entry = PacketLogEntry(
            id = ++logSequence,
            timestampFormatted = timeFmt,
            direction = direction,
            channel = frame.channel,
            headerSizeBytes = effectiveHeaderBytes,
            payloadSizeBytes = effectivePayloadBytes,
            mediaTimestampMs = frame.header.timestamp,
            serviceName = serviceNameOverride ?: cmdMsg?.serviceName,
            hexPreview = CarLifeFrameCodec.formatHexPreview(frame, maxPayloadBytes = hexMaxBytes)
        )

        _runtimeState.update { current ->
            val updatedChannelCounts = current.channelFrameCounts.toMutableMap()
            updatedChannelCounts[frame.channel] = (updatedChannelCounts[frame.channel] ?: 0L) + 1L

            // Task 5: Strictly separate Tab 1 (Commands 0x0001 & 0x0006 RX/TX, up to 200 items, NO video)
            // from Tab 2 (Video stream 0x0002, up to 60 items).
            val updatedCommandLogs = if (!isVideo) {
                (listOf(entry) + current.commandPacketLogs).take(200)
            } else {
                current.commandPacketLogs
            }

            val updatedVideoLogs = if (isVideo) {
                (listOf(entry) + current.videoPacketLogs).take(60)
            } else {
                current.videoPacketLogs
            }

            val updatedCombined = (listOf(entry) + current.packetLogs).take(200)

            current.copy(
                rxBytes = rxBytesTotal ?: current.rxBytes,
                txBytes = txBytesTotal ?: current.txBytes,
                rxFrames = rxFramesTotal ?: current.rxFrames,
                txFrames = txFramesTotal ?: current.txFrames,
                channelFrameCounts = updatedChannelCounts,
                commandPacketLogs = updatedCommandLogs,
                videoPacketLogs = updatedVideoLogs,
                packetLogs = updatedCombined,
                lastProtocolEvent = protocolNote ?: current.lastProtocolEvent
            )
        }
    }

    fun recordVideoFrameCountersOnly(
        rxBytesTotal: Long? = null,
        txBytesTotal: Long? = null,
        rxFramesTotal: Long? = null,
        txFramesTotal: Long? = null
    ) {
        recordFrameCountersOnly(
            channel = CarLifeChannel.VIDEO,
            rxBytesTotal = rxBytesTotal,
            txBytesTotal = txBytesTotal,
            rxFramesTotal = rxFramesTotal,
            txFramesTotal = txFramesTotal
        )
    }

    fun recordFrameCountersOnly(
        channel: CarLifeChannel,
        rxBytesTotal: Long? = null,
        txBytesTotal: Long? = null,
        rxFramesTotal: Long? = null,
        txFramesTotal: Long? = null
    ) {
        _runtimeState.update { current ->
            val updatedChannelCounts = current.channelFrameCounts.toMutableMap()
            updatedChannelCounts[channel] = (updatedChannelCounts[channel] ?: 0L) + 1L
            current.copy(
                rxBytes = rxBytesTotal ?: current.rxBytes,
                txBytes = txBytesTotal ?: current.txBytes,
                rxFrames = rxFramesTotal ?: current.rxFrames,
                txFrames = txFramesTotal ?: current.txFrames,
                channelFrameCounts = updatedChannelCounts
            )
        }
    }

    fun clearLogs() {
        _runtimeState.update {
            it.copy(
                commandPacketLogs = emptyList(),
                videoPacketLogs = emptyList(),
                packetLogs = emptyList(),
                channelFrameCounts = CarLifeChannel.entries.associateWith { 0L },
                lastProtocolEvent = "Packet log cleared"
            )
        }
    }
}

/**
 * Persists user's H.264 resolution mode (`Авто (от ГУ)` by default vs manual preset) in `SharedPreferences`.
 */
object VideoResolutionPreferences {
    private const val PREFS_NAME = "carlife_video_resolution_prefs"
    private const val KEY_AUTO_HU_RESOLUTION = "auto_hu_resolution"
    private const val KEY_MANUAL_WIDTH = "manual_width"
    private const val KEY_MANUAL_HEIGHT = "manual_height"
    private const val KEY_BITRATE_BPS = "configured_bitrate_bps"
    private const val KEY_NESTED_VIDEO_HEADER = "use_nested_video_header"
    private const val KEY_HANDSHAKE_PROFILE_ID = "handshake_test_profile_id"
    private const val KEY_APPLY_RESOLUTION_ON_CABLE_CONNECT = "apply_resolution_on_cable_connect"

    fun isApplyResolutionOnCableConnect(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_APPLY_RESOLUTION_ON_CABLE_CONNECT, false)

    fun saveApplyResolutionOnCableConnect(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_APPLY_RESOLUTION_ON_CABLE_CONNECT, enabled)
            .commit()
    }

    fun isAutoHuResolution(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_HU_RESOLUTION, true)

    fun loadManualWidth(context: Context): Int =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_MANUAL_WIDTH, 1280)
            .coerceIn(480, 3840)

    fun loadManualHeight(context: Context): Int =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_MANUAL_HEIGHT, 720)
            .coerceIn(272, 2160)

    fun loadBitrateBps(context: Context): Int =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_BITRATE_BPS, 2_000_000)
            .coerceIn(400_000, 12_000_000)

    fun saveBitrateBps(context: Context, bitrateBps: Int) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_BITRATE_BPS, bitrateBps.coerceIn(400_000, 12_000_000))
            .apply()
    }

    fun loadNestedVideoHeader(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_NESTED_VIDEO_HEADER, true)

    fun saveNestedVideoHeader(context: Context, useNested: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_NESTED_VIDEO_HEADER, useNested)
            .apply()
    }

    fun loadHandshakeProfileId(context: Context): Int =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_HANDSHAKE_PROFILE_ID, HandshakeTestProfile.TEST_4_AUDIO_VIDEO_NO_SCREEN.id)

    fun saveHandshakeProfileId(context: Context, profileId: Int) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_HANDSHAKE_PROFILE_ID, profileId)
            .apply()
    }

    fun save(context: Context, isAuto: Boolean, manualWidth: Int, manualHeight: Int) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_HU_RESOLUTION, isAuto)
            .apply {
                if (!isAuto) {
                    putInt(KEY_MANUAL_WIDTH, manualWidth.coerceIn(480, 3840))
                    putInt(KEY_MANUAL_HEIGHT, manualHeight.coerceIn(272, 2160))
                }
            }
            .apply()
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()
    }
}

/**
 * Foreground Service (`connectedDevice|microphone` type) with `PARTIAL_WAKE_LOCK` orchestrating:
 * - **Core 1**: [UsbAccessoryTransport] + [CarLifeControlStateMachine] (USB AOA + Control Handshake + Heartbeat)
 * - **Core 2**: [CockpitProjectionManager] (`MediaCodec` H.264 + `VirtualDisplay` + `CockpitPresentation` + `dispatchTouchEvent`)
 */
class BridgeForegroundService : Service() {

    inner class LocalBinder : Binder() {
        fun getService(): BridgeForegroundService = this@BridgeForegroundService
    }

    private val binder = LocalBinder()
    private val serviceScope = CoroutineScope(
        SupervisorJob() +
            Dispatchers.IO +
            CoroutineExceptionHandler { _, t ->
                Log.w(TAG, "Bridge service scope error: ${t.message}")
            }
    )
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioLifecycleMutex = Mutex()
    private val audioResetLock = Any()

    @Volatile
    private var pendingAudioResetJob: Job? = null

    @Volatile
    private var lastHardKeyTimestampMs: Long = 0L

    @Volatile
    private var lastHardKeyCode: Int = Int.MIN_VALUE

    private var wakeLock: PowerManager.WakeLock? = null
    private var screenWakeLock: PowerManager.WakeLock? = null

    lateinit var usbTransport: UsbAccessoryTransport
        private set

    lateinit var projectionManager: CockpitProjectionManager
        private set

    lateinit var audioCaptureManager: CarLifeAudioCaptureManager
        private set

    private lateinit var screenKeepAliveManager: ScreenKeepAliveManager
    private lateinit var floatingCockpitOverlay: FloatingCockpitOverlay

    private val controlStateMachine = CarLifeControlStateMachine()
    private val videoPacketCounter = java.util.concurrent.atomic.AtomicLong(0L)
    private val audioPacketCounter = java.util.concurrent.atomic.AtomicLong(0L)

    /**
     * Gate for channel `0x0002` H.264 streaming:
     * Starts `false` until USB AOA connects and receives `MSG_CMD_HU_PROTOCOL_VERSION (0x00018001)`
     * and the active handshake/video negotiation unlocks streaming.
     */
    @Volatile
    var isVideoChannelReadyForStreaming: Boolean = false
        private set

    @Volatile
    private var activeHandshakeSessionTimestampMs: Long = -1L

    @Volatile
    private var isAutoHuResolution: Boolean = true

    @Volatile
    private var activeWidth: Int = 1280

    @Volatile
    private var activeHeight: Int = 720

    @Volatile
    private var activeFps: Int = 30

    @Volatile
    private var activeBitrateBps: Int = 2_000_000

    @Volatile
    private var hasSentMdInfoInSession: Boolean = false

    @Volatile
    private var hasSentEncoderInitDoneInSession: Boolean = false

    @Volatile
    private var hasSentAudioInitInSession: Boolean = false

    @Volatile
    private var forceAudioInitForSession: Boolean = true

    @Volatile
    private var activeAppMode: AppMode = AppMode.MIRRORING

    @Volatile
    private var activeVideoSourceMode: VideoSourceMode = VideoSourceMode.SCREEN_MIRRORING

    private val huConfirmationSeq = java.util.concurrent.atomic.AtomicLong(0L)

    @Volatile
    private var lastHuConfirmationSource: String = ""

    @Volatile
    private var lastVideoTxElapsedMs: Long = 0L

    @Volatile
    private var lastRealVideoFrameElapsedMs: Long = 0L

    @Volatile
    private var lastDroppedVideoPFramesSent: Long = -1L

    @Volatile
    private var lastSyncedKeepAliveTuple: Triple<Boolean, Boolean, Boolean>? = null

    @Volatile
    private var lastSyncedYouTubeActive: Boolean = false

    private var autoTestJob: kotlinx.coroutines.Job? = null
    private var usbReconnectWatcherJob: Job? = null
    private val isMediaProjectionFgsActive = java.util.concurrent.atomic.AtomicBoolean(false)
    private val hasStartedInitialProjection = java.util.concurrent.atomic.AtomicBoolean(false)
    private val sessionStateLock = Any()

    @Volatile
    private var currentTransportSessionEpochMs: Long = -1L

    @Volatile
    private var isManualStopRequested: Boolean = false

    @Volatile
    private var isUsbStateReceiverRegistered: Boolean = false

    @Volatile
    private var lastAutoReconnectAttemptMs: Long = -1L

    @Volatile
    private var lastPermissionRequestedAccessoryKey: String? = null

    private val usbStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            runCatching {
                when (intent.action) {
                    ACTION_SYSTEM_USB_STATE -> {
                        val connected = intent.getBooleanExtra("connected", false)
                        val accessoryMode = intent.getBooleanExtra("accessory", false)
                        if (!connected && !accessoryMode) {
                            lastPermissionRequestedAccessoryKey = null
                            lastAutoReconnectAttemptMs = -1L
                            if (::usbTransport.isInitialized && usbTransport.findCarLifeAccessory() == null) {
                                if (usbTransport.state.value !is UsbTransportState.Disconnected) {
                                    serviceScope.launch {
                                        usbTransport.closeSession("USB cable disconnected (USB_STATE)")
                                    }
                                }
                                ensureSessionStateSyncedLocked(-1L)
                                FloatingCockpitOverlayState.clearExternalLaunchFromCockpit()
                                syncScreenKeepAliveState(usbConnectedOverride = false, force = true)
                                syncPhoneFloatingCockpitOverlay()
                            }
                            return
                        }
                        if (isManualStopRequested) return
                        val currentState = if (::usbTransport.isInitialized) {
                            usbTransport.state.value
                        } else {
                            return
                        }
                        if (currentState is UsbTransportState.Disconnected ||
                            currentState is UsbTransportState.Error
                        ) {
                            triggerAutoReconnectIfAccessoryPresent("USB_STATE connected/accessory")
                        }
                    }

                    UsbManager.ACTION_USB_ACCESSORY_DETACHED -> {
                        if (::usbTransport.isInitialized && usbTransport.findCarLifeAccessory() == null) {
                            lastPermissionRequestedAccessoryKey = null
                            lastAutoReconnectAttemptMs = -1L
                            if (usbTransport.state.value !is UsbTransportState.Disconnected) {
                                serviceScope.launch {
                                    usbTransport.closeSession("USB accessory detached")
                                }
                            }
                            ensureSessionStateSyncedLocked(-1L)
                            val preserveExternalBroadcast =
                                FloatingCockpitOverlayState.hasExternalLaunchFromCockpit.value &&
                                    !FloatingCockpitOverlayState.isMainActivityVisible.value
                            if (!preserveExternalBroadcast) {
                                FloatingCockpitOverlayState.clearExternalLaunchFromCockpit()
                                if (::projectionManager.isInitialized) {
                                    projectionManager.isMirroringPhoneScreenBroadcast = false
                                }
                            }
                            syncScreenKeepAliveState(usbConnectedOverride = false, force = true)
                            syncPhoneFloatingCockpitOverlay()
                        }
                    }

                    UsbManager.ACTION_USB_ACCESSORY_ATTACHED -> {
                        if (!::usbTransport.isInitialized) return
                        isManualStopRequested = false
                        lastPermissionRequestedAccessoryKey = null
                        lastAutoReconnectAttemptMs = -1L
                        val attached = extractAccessory(intent)
                        serviceScope.launch {
                            usbTransport.connect(
                                accessory = attached ?: usbTransport.findCarLifeAccessory(),
                                forceReopen = false
                            )
                        }
                    }
                }
            }.onFailure { err ->
                Log.w(TAG, "usbStateReceiver error: ${err.message}")
            }
        }
    }

    private fun ensureSessionStateSyncedLocked(targetSessionEpochMs: Long): Boolean {
        synchronized(sessionStateLock) {
            if (targetSessionEpochMs > 0L) {
                if (currentTransportSessionEpochMs == targetSessionEpochMs) {
                    return false
                }
                currentTransportSessionEpochMs = targetSessionEpochMs
                activeHandshakeSessionTimestampMs = targetSessionEpochMs
                hasSentMdInfoInSession = false
                hasSentEncoderInitDoneInSession = false
                hasSentAudioInitInSession = false
                setVideoStreamingReady(false)
                resetVideoLogFlags()
                audioPacketCounter.set(0L)
                controlStateMachine.reset()
                if (::projectionManager.isInitialized) {
                    projectionManager.resetTouchState()
                }
                if (VideoResolutionPreferences.isApplyResolutionOnCableConnect(applicationContext)) {
                    val nextAuto = VideoResolutionPreferences.isAutoHuResolution(applicationContext)
                    val nextW = if (nextAuto) {
                        val reqW = controlStateMachine.sessionState.value.huRequestedWidth
                        if (reqW in 480..3840) {
                            com.example.protocol.carlife.CarlifeVideoEncoderInfoProto.alignToMultipleOf16(reqW, 480, 3840)
                        } else {
                            1280
                        }
                    } else {
                        VideoResolutionPreferences.loadManualWidth(applicationContext)
                    }
                    val nextH = if (nextAuto) {
                        val reqH = controlStateMachine.sessionState.value.huRequestedHeight
                        if (reqH in 272..2160) {
                            com.example.protocol.carlife.CarlifeVideoEncoderInfoProto.alignToMultipleOf16(reqH, 272, 2160)
                        } else {
                            720
                        }
                    } else {
                        VideoResolutionPreferences.loadManualHeight(applicationContext)
                    }
                    isAutoHuResolution = nextAuto
                    activeWidth = nextW
                    activeHeight = nextH
                    controlStateMachine.setAutoHuResolution(nextAuto)
                    controlStateMachine.setPreferredResolution(nextW, nextH)
                    BridgeTelemetryBus.updateState {
                        it.copy(
                            isAutoHuResolution = nextAuto,
                            configuredWidth = nextW,
                            configuredHeight = nextH,
                            controlSession = controlStateMachine.sessionState.value
                        )
                    }
                } else {
                    controlStateMachine.setAutoHuResolution(isAutoHuResolution)
                    controlStateMachine.setPreferredResolution(activeWidth, activeHeight)
                }
                return true
            } else {
                val alreadyReset = currentTransportSessionEpochMs == -1L &&
                    !isVideoChannelReadyForStreaming &&
                    !hasSentMdInfoInSession &&
                    !hasSentEncoderInitDoneInSession &&
                    !hasSentAudioInitInSession
                if (alreadyReset) {
                    return false
                }
                currentTransportSessionEpochMs = -1L
                activeHandshakeSessionTimestampMs = -1L
                hasSentMdInfoInSession = false
                hasSentEncoderInitDoneInSession = false
                hasSentAudioInitInSession = false
                setVideoStreamingReady(false)
                resetVideoLogFlags()
                audioPacketCounter.set(0L)
                controlStateMachine.reset()
                if (::projectionManager.isInitialized) {
                    projectionManager.resetTouchState()
                }
                controlStateMachine.setAutoHuResolution(isAutoHuResolution)
                controlStateMachine.setPreferredResolution(activeWidth, activeHeight)
                return true
            }
        }
    }

    private fun registerUsbStateReceiverIfNeeded() {
        if (isUsbStateReceiverRegistered) return
        runCatching {
            val filter = IntentFilter().apply {
                addAction(ACTION_SYSTEM_USB_STATE)
                addAction(UsbManager.ACTION_USB_ACCESSORY_ATTACHED)
                addAction(UsbManager.ACTION_USB_ACCESSORY_DETACHED)
            }
            ContextCompat.registerReceiver(
                applicationContext,
                usbStateReceiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED
            )
            isUsbStateReceiverRegistered = true
        }
    }

    private fun triggerAutoReconnectIfAccessoryPresent(reason: String) {
        if (isManualStopRequested || !::usbTransport.isInitialized) return
        val candidate = usbTransport.findCarLifeAccessory() ?: return
        val now = SystemClock.elapsedRealtime()
        if (lastAutoReconnectAttemptMs >= 0L && (now - lastAutoReconnectAttemptMs) < AUTO_RECONNECT_THROTTLE_MS) return
        lastAutoReconnectAttemptMs = now
        val accessoryKey = "${candidate.manufacturer}|${candidate.model}|${runCatching { candidate.serial }.getOrDefault("")}"
        if (!usbTransport.hasAccessoryPermission(candidate)) {
            if (lastPermissionRequestedAccessoryKey == accessoryKey) return
            lastPermissionRequestedAccessoryKey = accessoryKey
        }
        Log.i(TAG, "Auto-reconnecting USB AOA accessory ($reason)")
        serviceScope.launch {
            usbTransport.connect(candidate, forceReopen = false)
        }
    }

    private fun startUsbReconnectWatcherIfNeeded() {
        if (isManualStopRequested || !::usbTransport.isInitialized) return
        if (usbReconnectWatcherJob?.isActive == true) return
        usbReconnectWatcherJob = serviceScope.launch {
            while (isActive && !isManualStopRequested) {
                delay(USB_RECONNECT_POLL_INTERVAL_MS)
                if (isManualStopRequested) break
                val stateNow = usbTransport.state.value
                if (stateNow is UsbTransportState.Connected) {
                    lastPermissionRequestedAccessoryKey = null
                    break
                }
                if (stateNow is UsbTransportState.Connecting) continue
                val candidate = usbTransport.findCarLifeAccessory()
                if (candidate == null) {
                    lastPermissionRequestedAccessoryKey = null
                    continue
                }
                if (stateNow is UsbTransportState.WaitingForPermission && !usbTransport.hasAccessoryPermission(candidate)) {
                    continue
                }
                triggerAutoReconnectIfAccessoryPresent("background reconnect watcher")
            }
        }
    }

    private fun setVideoStreamingReady(ready: Boolean) {
        isVideoChannelReadyForStreaming = ready
        if (!ready) {
            lastVideoTxElapsedMs = 0L
            lastRealVideoFrameElapsedMs = 0L
        } else {
            val now = SystemClock.elapsedRealtime()
            lastVideoTxElapsedMs = now
            lastRealVideoFrameElapsedMs = now
        }
        if (::projectionManager.isInitialized) {
            projectionManager.setVideoChannelReady(ready)
        }
        BridgeTelemetryBus.updateState {
            it.copy(isVideoChannelReadyForStreaming = ready)
        }
        syncScreenKeepAliveState(force = true)
    }

    private fun resetVideoLogFlags() {
        videoPacketCounter.set(0L)
    }

    /**
     * Wraps a complete H.264 frame (combined `SPS+PPS+IDR` keyframe OR single `P-slice` frame)
     * into ONE CarLife `0x0002` video packet (default: Mode 1 AOA 20B with `0x00020001`) and
     * enqueues it directly into [UsbAccessoryTransport.enqueueFrameNonBlocking] (zero intermediate
     * thread/channel hops) without splitting NAL units.
     */
    private fun sendVideoFrameDirect(
        nalBytes: ByteArray,
        timestampMs: Long,
        isKeyFrame: Boolean = false
    ): Boolean {
        if (!isVideoChannelReadyForStreaming || usbTransport.state.value !is UsbTransportState.Connected) {
            return false
        }
        val annexB4Frame = CarLifeFrameCodec.ensureAnnexBStartCode(nalBytes)
        val leading = CarLifeFrameCodec.inspectLeadingNalHeader(annexB4Frame)
        val hasSpsPpsPrefix = leading.hasSpsAndPps
        val isBundledKeyFrame = isKeyFrame || leading.hasIdr || hasSpsPpsPrefix
        val pktIndex = videoPacketCounter.incrementAndGet()

        val videoFrame = CarLifeFrameCodec.createVideoFrame(
            nalData = annexB4Frame,
            timestampMs = timestampMs
        )
        val sentOk = usbTransport.enqueueFrameNonBlocking(videoFrame, isKeyFrameHint = isBundledKeyFrame)
        if (!sentOk) return false
        val now = SystemClock.elapsedRealtime()
        lastVideoTxElapsedMs = now
        lastRealVideoFrameElapsedMs = now

        val droppedNow = usbTransport.droppedVideoPFrames
        if (droppedNow != lastDroppedVideoPFramesSent) {
            lastDroppedVideoPFramesSent = droppedNow
            if (::projectionManager.isInitialized) {
                projectionManager.updateDroppedVideoPFrames(droppedNow)
            }
            if (BridgeTelemetryBus.runtimeState.value.droppedVideoPFrames != droppedNow) {
                BridgeTelemetryBus.updateState { it.copy(droppedVideoPFrames = droppedNow) }
            }
        }

        val logPacketsInUi = BridgeTelemetryBus.runtimeState.value.logPacketsInUi
        if (logPacketsInUi) {
            // Log every SPS+PPS+IDR keyframe, the first 6 packets, and every 15th Slice to the Video Tab (0x0002)
            val shouldLogToVideoTab = isBundledKeyFrame || pktIndex <= 6L || (pktIndex % 15L == 0L)
            if (shouldLogToVideoTab) {
                val nalLabel = when {
                    isBundledKeyFrame && hasSpsPpsPrefix -> "SPS+PPS+IDR KeyFrame #$pktIndex"
                    isBundledKeyFrame -> "IDR KeyFrame #$pktIndex (NAL=5)"
                    else -> "H.264 Slice #$pktIndex"
                }
                val hdrMode = if (CarLifeFrameCodec.useNestedVideoMsgHeader) "Режим 1: AOA 20B" else "Режим 2: Direct 12B"
                BridgeTelemetryBus.recordFrame(
                    direction = "TX (S26U -> HU)",
                    frame = videoFrame,
                    rxBytesTotal = usbTransport.rxBytes,
                    txBytesTotal = usbTransport.txBytes,
                    rxFramesTotal = usbTransport.rxFrames,
                    txFramesTotal = usbTransport.txFrames,
                    protocolNote = "TX H.264 Video (0x0002 $hdrMode) $nalLabel (${annexB4Frame.size}B, ts=${timestampMs}ms)",
                    serviceNameOverride = nalLabel
                )
            } else {
                BridgeTelemetryBus.recordVideoFrameCountersOnly(
                    rxBytesTotal = usbTransport.rxBytes,
                    txBytesTotal = usbTransport.txBytes,
                    rxFramesTotal = usbTransport.rxFrames,
                    txFramesTotal = usbTransport.txFrames
                )
            }
        } else if (pktIndex % 30L == 0L) {
            BridgeTelemetryBus.recordVideoFrameCountersOnly(
                rxBytesTotal = usbTransport.rxBytes,
                txBytesTotal = usbTransport.txBytes,
                rxFramesTotal = usbTransport.rxFrames,
                txFramesTotal = usbTransport.txFrames
            )
        }
        return true
    }

    /**
     * Sends an empty `MSG_VIDEO_HEARTBEAT (0x00020002, payloadLen = 0)` packet in AOA 20B mode
     * when no H.264 frames have arrived from the codec for > 200 ms.
     */
    private fun sendVideoHeartbeatIfStillIdleDirect(timestampMs: Long): Boolean {
        if (!isVideoChannelReadyForStreaming ||
            usbTransport.state.value !is UsbTransportState.Connected ||
            !CarLifeFrameCodec.useNestedVideoMsgHeader
        ) {
            return false
        }
        val now = SystemClock.elapsedRealtime()
        if (lastRealVideoFrameElapsedMs > 0L && (now - lastRealVideoFrameElapsedMs) < 180L) {
            return false
        }
        if (lastVideoTxElapsedMs > 0L && (now - lastVideoTxElapsedMs) < 180L) {
            return false
        }
        val hb = CarLifeFrameCodec.createVideoHeartbeatFrame(timestampMs = timestampMs)
        val sentOk = usbTransport.enqueueFrameNonBlocking(hb, isKeyFrameHint = true)
        if (!sentOk) return false
        lastVideoTxElapsedMs = SystemClock.elapsedRealtime()
        BridgeTelemetryBus.recordFrame(
            direction = "TX (S26U -> HU)",
            frame = hb,
            rxBytesTotal = usbTransport.rxBytes,
            txBytesTotal = usbTransport.txBytes,
            rxFramesTotal = usbTransport.rxFrames,
            txFramesTotal = usbTransport.txFrames,
            protocolNote = "TX MSG_VIDEO_HEARTBEAT (0x00020002, idle >200ms, payloadLen=0)",
            serviceNameOverride = "MSG_VIDEO_HEARTBEAT (0x00020002)"
        )
        return true
    }

    /**
     * Initializes Audio channel `0x0003` using official AOA 20B `MSG_MEDIA_INIT (0x00030001)`
     * (`CarlifeMusicInit`: 48000 Hz, Stereo, 16-bit PCM) and optional `0x0004` TTS empty header.
     */
    private suspend fun sendAudioMultiplexerInitPackets() {
        if (usbTransport.state.value !is UsbTransportState.Connected) return
        if (::audioCaptureManager.isInitialized) {
            audioCaptureManager.sendMediaInitPacket()
        }
        hasSentAudioInitInSession = true
    }

    private fun scheduleAudioCaptureReset(expectedSessionEpochMs: Long) {
        if (!::audioCaptureManager.isInitialized) return
        val job = serviceScope.launch {
            audioLifecycleMutex.withLock {
                // If scheduled from a disconnect (-1L), skip if a newer USB session is already active & capturing.
                val liveEpoch = synchronized(sessionStateLock) { currentTransportSessionEpochMs }
                if (expectedSessionEpochMs <= 0L && liveEpoch > 0L) {
                    return@withLock
                }
                runCatching {
                    audioCaptureManager.stopCapture(sendMediaStop = false)
                    audioCaptureManager.restorePhoneSpeakerVolume()
                }.onFailure { err ->
                    Log.w(TAG, "Audio capture reset error: ${err.message}")
                }
            }
        }
        synchronized(audioResetLock) {
            pendingAudioResetJob = job
        }
    }

    /**
     * Starts `AudioPlaybackCapture` (`48000 Hz`, Stereo, 16-bit PCM -> 4096B `MSG_MEDIA_DATA 0x00030006`)
     * when USB AOA is connected, `MediaProjection` is granted, and `RECORD_AUDIO` permission is granted.
     * Falls back gracefully to `MSG_MEDIA_INIT (0x00030001)` if permission/projection is pending or capture init fails.
     */
    private suspend fun startAudioCaptureIfReady(reason: String) {
        val resetJob = synchronized(audioResetLock) { pendingAudioResetJob }
        runCatching { resetJob?.join() }
        if (!::audioCaptureManager.isInitialized) return
        audioLifecycleMutex.withLock {
            if (usbTransport.state.value !is UsbTransportState.Connected) return@withLock
            val hasAudioPerm = audioCaptureManager.refreshPermissionState()
            val mp = projectionManager.getOrCreateMediaProjectionForAudio()
            if (mp != null && hasAudioPerm) {
                val started = audioCaptureManager.startCapture(mp)
                if (started) {
                    hasSentAudioInitInSession = true
                    Log.i(TAG, "AudioPlaybackCapture started on 0x0003 ($reason)")
                } else if (!hasSentAudioInitInSession) {
                    sendAudioMultiplexerInitPackets()
                }
            } else if (!hasSentAudioInitInSession) {
                sendAudioMultiplexerInitPackets()
            }
        }
    }

    /**
     * Proactive Video Start chain upon `MSG_CMD_HU_PROTOCOL_VERSION (0x00018001)`:
     * after `MATCH_STATUS (0x00010002)` -> `MD_INFO (0x00010004)` -> `AUDIO_INIT (0x0003 & 0x0004)`:
     * 5. `MSG_CMD_VIDEO_ENCODER_INIT_DONE (0x00010008, 800x480@30fps)`
     * 6. `MSG_CMD_SCREEN_ON (0x00010018)` + `MSG_CMD_SCREEN_USERPRESENT (0x0001001A)` +
     *    `MSG_CMD_FOREGROUND (0x0001001B)` + `MSG_CMD_REQUEST_GO_TO_FOREGROUND (0x00010038)`
     * 7. Immediately sets `isVideoChannelReadyForStreaming = true`, requests `SYNC_FRAME`, and streams NAL units.
     */
    private suspend fun triggerAutoVideoEncoderStart(
        reason: String,
        sendAudioInitIfNeeded: Boolean = true,
        includeForegroundAndScreenOn: Boolean = true
    ) {
        if (usbTransport.state.value !is UsbTransportState.Connected) return

        val targetW = activeWidth.coerceIn(480, 3840)
        val targetH = activeHeight.coerceIn(272, 2160)
        val targetFps = 30

        projectionManager.ensureProjectionStarted(
            width = targetW,
            height = targetH,
            frameRate = targetFps,
            bitRate = activeBitrateBps,
            sourceMode = activeVideoSourceMode,
            targetAppMode = activeAppMode
        )

        if (sendAudioInitIfNeeded && (!hasSentAudioInitInSession || forceAudioInitForSession)) {
            sendAudioMultiplexerInitPackets()
        }

        controlStateMachine.setPreferredResolution(targetW, targetH)
        val autoTransition = controlStateMachine.buildAutoVideoEncoderInitAndStartFrames(
            width = targetW,
            height = targetH,
            fps = targetFps,
            reason = reason,
            includeForegroundAndScreenOn = includeForegroundAndScreenOn
        )

        for (reply in autoTransition.outboundFrames) {
            if (usbTransport.sendFrameImmediate(reply)) {
                BridgeTelemetryBus.recordFrame(
                    direction = "TX (S26U -> HU)",
                    frame = reply,
                    rxBytesTotal = usbTransport.rxBytes,
                    txBytesTotal = usbTransport.txBytes,
                    rxFramesTotal = usbTransport.rxFrames,
                    txFramesTotal = usbTransport.txFrames,
                    protocolNote = "Proactive Handshake: ${reply.parseCommandMessageOrNull()?.serviceName ?: "Frame"} ($targetW×$targetH@${targetFps}fps)"
                )
            }
        }

        resetVideoLogFlags()
        setVideoStreamingReady(true)
        projectionManager.unlockVideoChannelAndRequestSyncFrame()
        startAudioCaptureIfReady(reason = reason)
    }

    /**
     * Auto-Tester loop is disabled: enforces the verified Jetta VS7 working profile
     * (`1280×720`, `30fps`, `1800 kbps CBR`, `AOA 20B` + mandatory Audio Init `0x0003`/`0x0004`,
     * never sending `MSG_MEDIA_DATA 0x00030006` so Bluetooth audio stays on the Head Unit)
     * without cycling or overriding settings.
     */
    private fun startAutoTestCycle() {
        autoTestJob?.cancel()
        autoTestJob = null

        CarLifeFrameCodec.useNestedVideoMsgHeader = true
        activeWidth = 1280
        activeHeight = 720
        activeBitrateBps = 2_000_000
        forceAudioInitForSession = true
        controlStateMachine.setPreferredResolution(1280, 720)

        BridgeTelemetryBus.updateState { current ->
            current.copy(
                configuredWidth = 1280,
                configuredHeight = 720,
                configuredBitrateBps = 2_000_000,
                useNestedVideoMsgHeader = true,
                autoTestState = AutoTestState(
                    isRunning = false,
                    currentStep = 0,
                    totalSteps = 0,
                    activeProfileLabel = "1280×720 • 2.0 Мбит/с • VBR 30fps • Baseline L3 • AOA 20B (0x00020001)",
                    statusMessage = "Авто-тестер отключён: зафиксирован профиль Jetta VS7 (1280×720 • 2.0 Мбит/с • VBR 30fps • AOA 20B)",
                    matchedProfileLabel = "1280×720 • 2.0 Мбит/с • VBR 30fps • Baseline L3 • AOA 20B (0x00020001)",
                    audioInitForced = true
                ),
                lastProtocolEvent = "Locked Jetta VS7 Profile: 1280×720 @ 2.0 Mbps VBR 30fps (Baseline L3), AOA 20B (0x00020001) + Audio Init"
            )
        }

        serviceScope.launch {
            projectionManager.startProjection(
                width = 1280,
                height = 720,
                frameRate = 30,
                bitRate = 2_000_000,
                sourceMode = activeVideoSourceMode,
                targetAppMode = activeAppMode
            )
            if (usbTransport.state.value is UsbTransportState.Connected) {
                sendAudioMultiplexerInitPackets()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        acquireWakeLock()

        // Restore persisted AppMode, ThemeMode, Touch Sensitivity, Screen Keep-Alive, and UI Layout before initializing engines
        ThemePreferences.init(applicationContext)
        TouchSettingsPreferences.init(applicationContext)
        ScreenKeepAlivePreferences.init(applicationContext)
        CarLifeUiLayoutPreferences.init(applicationContext)
        BridgeTelemetryBus.restoreSavedAppMode(applicationContext)
        // Default Jetta VS7 Mode 1: AOA 20B (8B AOA [00 00 00 02][len+12] + 12B video header [len][ts][00 02 00 01])
        val initialRuntime = BridgeTelemetryBus.runtimeState.value
        val currentNestedMode = initialRuntime.useNestedVideoMsgHeader
        activeAppMode = initialRuntime.appMode
        activeVideoSourceMode = initialRuntime.videoSourceMode
        isAutoHuResolution = initialRuntime.isAutoHuResolution
        activeWidth = initialRuntime.configuredWidth
        activeHeight = initialRuntime.configuredHeight
        activeBitrateBps = initialRuntime.configuredBitrateBps
        controlStateMachine.handshakeTestProfile = initialRuntime.handshakeTestProfile
        controlStateMachine.useAutoHuResolution = isAutoHuResolution
        controlStateMachine.setPreferredResolution(activeWidth, activeHeight)
        controlStateMachine.setAutoHuResolution(isAutoHuResolution)
        CarLifeFrameCodec.useNestedVideoMsgHeader = currentNestedMode
        isVideoChannelReadyForStreaming = false

        MediaPlayerController.initialize(applicationContext)
        if (!AppEditionConfig.isMirrorOnly) {
            CarLifeShizukuManager.init(applicationContext)
            val shizukuSnap = CarLifeShizukuManager.refreshStatus(applicationContext)
            val cfg = ScreenKeepAlivePreferences.config.value
            if (activeAppMode == AppMode.SHIZUKU_COCKPIT ||
                (activeAppMode == AppMode.MIRRORING &&
                    cfg.fillCameraCutoutOnUsb &&
                    shizukuSnap.isBinderAlive &&
                    shizukuSnap.hasPermission)
            ) {
                CarLifeShizukuManager.bindUserServiceIfReady(applicationContext)
            }
        }

        usbTransport = UsbAccessoryTransport(
            context = applicationContext,
            ioDispatcher = Dispatchers.IO,
            externalScope = serviceScope
        )
        usbTransport.onVideoCongestionDrop = {
            if (::projectionManager.isInitialized) {
                projectionManager.requestRecoveryIdrOnCongestion()
            }
        }

        projectionManager = CockpitProjectionManager(
            context = applicationContext,
            onEncodedVideoNal = { frameBytes, timestampMs, isKeyFrame ->
                // STRICT GATE: While isVideoChannelReadyForStreaming == false, NEVER send 0x0002 packets
                // to usbOutputStream and NEVER increment 0x0002 packet counters!
                if (!isVideoChannelReadyForStreaming || usbTransport.state.value !is UsbTransportState.Connected) {
                    return@CockpitProjectionManager
                }

                // Direct non-blocking enqueue onto dedicated CarLifeUsbWriterThread (zero intermediate queue hop)
                sendVideoFrameDirect(
                    nalBytes = frameBytes,
                    timestampMs = timestampMs,
                    isKeyFrame = isKeyFrame
                )
            },
            onVideoIdleHeartbeat = { timestampMs ->
                if (isVideoChannelReadyForStreaming &&
                    usbTransport.state.value is UsbTransportState.Connected &&
                    CarLifeFrameCodec.useNestedVideoMsgHeader
                ) {
                    sendVideoHeartbeatIfStillIdleDirect(timestampMs = timestampMs)
                }
            },
            onMediaProjectionStopped = {
                serviceScope.launch {
                    audioLifecycleMutex.withLock {
                        if (::audioCaptureManager.isInitialized) {
                            runCatching {
                                audioCaptureManager.stopCapture(
                                    sendMediaStop = usbTransport.state.value is UsbTransportState.Connected
                                )
                                audioCaptureManager.restorePhoneSpeakerVolume()
                            }
                        }
                    }
                }
            },
            externalScope = serviceScope
        )
        projectionManager.appMode = activeAppMode
        projectionManager.videoSourceMode = activeVideoSourceMode
        projectionManager.setMediaProjectionFgsReady(false)
        projectionManager.setVideoChannelReady(false)

        screenKeepAliveManager = ScreenKeepAliveManager(
            context = applicationContext,
            onScreenOff = {
                // Keep MediaProjection, H.264, USB AOA, and AudioPlaybackCapture strictly ALIVE when phone display turns off
                if (::projectionManager.isInitialized) {
                    projectionManager.onPhoneScreenStateChanged(isScreenOff = true)
                }
                BridgeTelemetryBus.updateState {
                    it.copy(
                        lastProtocolEvent = "Экран погашен — Зеркалирование и звук 0x0003 продолжают работу (KeepAlive)"
                    )
                }
                serviceScope.launch {
                    kotlinx.coroutines.delay(500L)
                    if (ScreenKeepAlivePreferences.config.value.keepAliveOnScreenOff &&
                        usbTransport.state.value is UsbTransportState.Connected &&
                        ::audioCaptureManager.isInitialized &&
                        !audioCaptureManager.isCapturing
                    ) {
                        startAudioCaptureIfReady(reason = "ScreenOff Audio KeepAlive Recovery")
                    }
                }
            },
            onScreenOn = {
                if (::projectionManager.isInitialized) {
                    projectionManager.onPhoneScreenStateChanged(isScreenOff = false)
                }
                if (!AppEditionConfig.isMirrorOnly) {
                    runCatching { MediaPlayerController.refreshSessions() }
                }
                serviceScope.launch {
                    if (usbTransport.state.value is UsbTransportState.Connected &&
                        ::audioCaptureManager.isInitialized &&
                        !audioCaptureManager.isCapturing
                    ) {
                        startAudioCaptureIfReady(reason = "ScreenOn Audio Recovery")
                    }
                }
            }
        )
        screenKeepAliveManager.start(
            isSessionActive = true,
            isUsbConnected = false,
            isMirroringMode = activeAppMode == AppMode.MIRRORING
        )

        floatingCockpitOverlay = FloatingCockpitOverlay(
            appContext = applicationContext,
            isVirtualDisplay = false,
            onClick = {
                CockpitUiStateController.navigateHomeInCockpit()
                FloatingCockpitOverlayState.requestReturnToCockpit()
                FloatingCockpitOverlayState.clearExternalLaunchFromCockpit()
                if (::projectionManager.isInitialized) {
                    projectionManager.returnToMirroringCockpit()
                }
                floatingCockpitOverlay.dismiss()
                val returnIntent = Intent(applicationContext, MainActivity::class.java).apply {
                    action = MainActivity.ACTION_RETURN_TO_COCKPIT
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP
                    )
                }
                runCatching { startActivity(returnIntent) }
                    .onFailure { err ->
                        Log.w(TAG, "Floating Cockpit return startActivity failed: ${err.message}")
                    }
            },
            onPositionChanged = { fx, fy ->
                CarLifeUiLayoutPreferences.setFloatingCockpitPosition(applicationContext, fx, fy)
            }
        )

        audioCaptureManager = CarLifeAudioCaptureManager(
            context = applicationContext,
            onSendAudioFrame = { audioFrame, isControlMsg ->
                if (usbTransport.state.value !is UsbTransportState.Connected) {
                    return@CarLifeAudioCaptureManager false
                }
                val sent = usbTransport.sendFrameImmediate(audioFrame)
                if (sent) {
                    val audioIdx = audioPacketCounter.incrementAndGet()
                    val logPacketsInUi = BridgeTelemetryBus.runtimeState.value.logPacketsInUi
                    if (logPacketsInUi) {
                        val parsed = audioFrame.parseCommandMessageOrNull()
                        val svcName = parsed?.serviceName ?: "MEDIA_AUDIO"
                        val shouldLog = isControlMsg || audioIdx <= 3L || (audioIdx % 100L == 0L)
                        if (shouldLog) {
                            val bodyLen = parsed?.body?.size ?: (audioFrame.payload.size - 12).coerceAtLeast(0)
                            BridgeTelemetryBus.recordFrame(
                                direction = "TX (S26U -> HU)",
                                frame = audioFrame,
                                rxBytesTotal = usbTransport.rxBytes,
                                txBytesTotal = usbTransport.txBytes,
                                rxFramesTotal = usbTransport.rxFrames,
                                txFramesTotal = usbTransport.txFrames,
                                protocolNote = when (parsed?.serviceType) {
                                    CarLifeMsgType.MSG_MEDIA_INIT ->
                                        "Audio 0x0003 INIT: 48000 Hz, Stereo (2ch), 16-bit PCM (AOA 20B)"
                                    CarLifeMsgType.MSG_MEDIA_STOP ->
                                        "Audio 0x0003 STOP: MSG_MEDIA_STOP (0x00030002)"
                                    else ->
                                        "Audio 0x0003 PCM #$audioIdx (${bodyLen}B, ts=${audioFrame.header.timestamp}s)"
                                },
                                serviceNameOverride = svcName
                            )
                        } else {
                            BridgeTelemetryBus.recordFrameCountersOnly(
                                channel = CarLifeChannel.MEDIA_AUDIO,
                                rxBytesTotal = usbTransport.rxBytes,
                                txBytesTotal = usbTransport.txBytes,
                                rxFramesTotal = usbTransport.rxFrames,
                                txFramesTotal = usbTransport.txFrames
                            )
                        }
                    } else if (isControlMsg || audioIdx % 25L == 0L) {
                        BridgeTelemetryBus.recordFrameCountersOnly(
                            channel = CarLifeChannel.MEDIA_AUDIO,
                            rxBytesTotal = usbTransport.rxBytes,
                            txBytesTotal = usbTransport.txBytes,
                            rxFramesTotal = usbTransport.rxFrames,
                            txFramesTotal = usbTransport.txFrames
                        )
                    }
                }
                sent
            },
            externalScope = serviceScope,
            onMediaProjectionInvalidated = { deadProjection ->
                serviceScope.launch {
                    if (::projectionManager.isInitialized) {
                        projectionManager.invalidateMediaProjectionIfUnusable(deadProjection)
                    }
                }
            }
        )
        audioCaptureManager.setMutePhoneSpeakerEnabled(initialRuntime.mutePhoneSpeakerDuringUsbAudio)
        registerUsbStateReceiverIfNeeded()

        BridgeTelemetryBus.updateState {
            it.copy(
                isServiceRunning = true,
                wakeLockHeld = wakeLock?.isHeld == true,
                isVideoChannelReadyForStreaming = false,
                useNestedVideoMsgHeader = currentNestedMode,
                appMode = activeAppMode,
                videoSourceMode = activeVideoSourceMode,
                configuredWidth = activeWidth,
                configuredHeight = activeHeight,
                configuredBitrateBps = activeBitrateBps,
                lastProtocolEvent = "BridgeForegroundService active (${activeWidth}×${activeHeight} @ ${activeBitrateBps / 1000}kbps VBR 30fps, ${activeAppMode.title}; Awaiting 0x00018001)"
            )
        }

        // NOTE: Do NOT call projectionManager.startProjection() inside onCreate().
        // On Android 14–16 cold start, startForeground(..., FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        // runs in onStartCommand(). Starting projection here would race ahead of FGS promotion
        // and burn a single-use MediaProjection token before FGS is active.
        // Initial projection is started inside onStartCommand() right after promoteToForeground().

        // Observe Projection Pipeline stats
        serviceScope.launch {
            var lastProjRunning: Boolean? = null
            projectionManager.stats.collect { projStats ->
                try {
                    BridgeTelemetryBus.updateState { current ->
                        current.copy(projectionStats = projStats)
                    }
                    if (lastProjRunning != projStats.isRunning) {
                        lastProjRunning = projStats.isRunning
                        syncScreenKeepAliveState(force = true)
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Log.w(TAG, "Projection stats collector error: ${t.message}")
                }
            }
        }

        // Observe Shizuku UserService connection to immediately apply 16:9 / noCutout when bound
        if (!AppEditionConfig.isMirrorOnly) {
            serviceScope.launch {
                var wasUserServiceBound = false
                CarLifeShizukuManager.status.collect { shizukuState ->
                    try {
                        if (shizukuState.isUserServiceBound && !wasUserServiceBound) {
                            wasUserServiceBound = true
                            syncScreenKeepAliveState(force = true)
                        } else if (!shizukuState.isUserServiceBound) {
                            wasUserServiceBound = false
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        Log.w(TAG, "Shizuku status collector error: ${t.message}")
                    }
                }
            }
        }

        // Observe Screen Keep-Alive & OLED Dimming state
        serviceScope.launch {
            screenKeepAliveManager.state.collect { keepAliveState ->
                try {
                    BridgeTelemetryBus.updateState { current ->
                        current.copy(screenKeepAliveState = keepAliveState)
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Log.w(TAG, "KeepAlive stats collector error: ${t.message}")
                }
            }
        }

        // Observe YouTube foreground / active playback state for allowYouTubeRotation policy
        serviceScope.launch {
            combine(
                CarLifeAccessibilityService.isServiceEnabled,
                CarLifeAccessibilityService.isYouTubeForegroundActive,
                MediaPlayerController.mediaState,
                ScreenKeepAlivePreferences.config
            ) { a11yEnabled, a11yYouTube, mediaState, _ ->
                if (a11yEnabled) {
                    a11yYouTube
                } else {
                    MediaPlayerController.isYouTubePlayingFallback(mediaState, a11yServiceEnabled = false)
                }
            }.collect { ytActive ->
                try {
                    if (lastSyncedYouTubeActive != ytActive) {
                        lastSyncedYouTubeActive = ytActive
                        screenKeepAliveManager.setYouTubeActive(ytActive)
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Log.w(TAG, "YouTube rotation collector error: ${t.message}")
                }
            }
        }

        // Observe Audio Capture stats (Channel 0x0003)
        serviceScope.launch {
            audioCaptureManager.stats.collect { audioStats ->
                try {
                    BridgeTelemetryBus.updateState { current ->
                        current.copy(audioCaptureStats = audioStats)
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Log.w(TAG, "Audio stats collector error: ${t.message}")
                }
            }
        }

        // Observe Control Channel State Machine
        serviceScope.launch {
            controlStateMachine.sessionState.collect { session ->
                try {
                    BridgeTelemetryBus.updateState { current ->
                        current.copy(controlSession = session)
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Log.w(TAG, "Control session collector error: ${t.message}")
                }
            }
        }

        // Observe USB transport state changes
        serviceScope.launch {
            usbTransport.state.collect { newState ->
                try {
                    if (newState !is UsbTransportState.Connected &&
                        usbTransport.state.value is UsbTransportState.Connected
                    ) {
                        // Ignore lagged pre-connect emissions once a newer Connected session is active.
                        return@collect
                    }
                    when (newState) {
                        is UsbTransportState.Connected -> {
                            usbReconnectWatcherJob?.cancel()
                            usbReconnectWatcherJob = null
                            lastPermissionRequestedAccessoryKey = null
                            val isNewSession = ensureSessionStateSyncedLocked(newState.connectedAtEpochMs)
                            if (isNewSession) {
                                scheduleAudioCaptureReset(expectedSessionEpochMs = newState.connectedAtEpochMs)
                            }
                            val alreadyHandshakedThisSession = !isNewSession &&
                                (isVideoChannelReadyForStreaming || hasSentMdInfoInSession || hasSentEncoderInitDoneInSession)
                            BridgeTelemetryBus.updateState { current ->
                                current.copy(
                                    transportState = newState,
                                    isVideoChannelReadyForStreaming = if (alreadyHandshakedThisSession) {
                                        isVideoChannelReadyForStreaming
                                    } else {
                                        false
                                    },
                                    rxBytes = usbTransport.rxBytes,
                                    txBytes = usbTransport.txBytes,
                                    rxFrames = usbTransport.rxFrames,
                                    txFrames = usbTransport.txFrames,
                                    lastProtocolEvent = if (alreadyHandshakedThisSession) {
                                        current.lastProtocolEvent
                                    } else {
                                        "AOA Connected: ${newState.accessory.manufacturer} ${newState.accessory.model} (fd=${newState.fdNumber}) — Awaiting 0x00018001"
                                    }
                                )
                            }
                        }

                        is UsbTransportState.Connecting,
                        is UsbTransportState.WaitingForPermission,
                        is UsbTransportState.Error,
                        UsbTransportState.Disconnected -> {
                            val didReset = ensureSessionStateSyncedLocked(-1L)
                            if (didReset || (::audioCaptureManager.isInitialized && audioCaptureManager.isCapturing)) {
                                scheduleAudioCaptureReset(expectedSessionEpochMs = -1L)
                            }
                            BridgeTelemetryBus.updateState { current ->
                                current.copy(
                                    transportState = newState,
                                    isVideoChannelReadyForStreaming = false,
                                    rxBytes = usbTransport.rxBytes,
                                    txBytes = usbTransport.txBytes,
                                    rxFrames = usbTransport.rxFrames,
                                    txFrames = usbTransport.txFrames,
                                    lastProtocolEvent = when (newState) {
                                        is UsbTransportState.Connecting ->
                                            "Opening Direct-IO FileChannel for ${newState.accessory.manufacturer} ${newState.accessory.model}..."
                                        is UsbTransportState.WaitingForPermission ->
                                            "Waiting for USB AOA permission: ${newState.accessory.manufacturer} ${newState.accessory.model}"
                                        is UsbTransportState.Error ->
                                            "AOA Status: ${newState.reason}"
                                        UsbTransportState.Disconnected ->
                                            "USB AOA Disconnected (0x0002 Video Gate Locked)"
                                        is UsbTransportState.Connected -> current.lastProtocolEvent
                                    }
                                )
                            }
                            if ((newState is UsbTransportState.Disconnected ||
                                    (newState is UsbTransportState.Error && newState.recoverable)) &&
                                !isManualStopRequested
                            ) {
                                startUsbReconnectWatcherIfNeeded()
                            }
                        }
                    }
                    updateForegroundNotification(newState)
                    syncScreenKeepAliveState(usbConnectedOverride = newState is UsbTransportState.Connected)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Log.w(TAG, "USB transport state collector error: ${t.message}", t)
                }
            }
        }

        // Observe state changes that govern the smartphone floating "Кокпит" return pill overlay
        serviceScope.launch(Dispatchers.Main.immediate) {
            combine(
                combine(
                    CarLifeUiLayoutPreferences.config,
                    FloatingCockpitOverlayState.isMainActivityVisible,
                    FloatingCockpitOverlayState.hasExternalLaunchFromCockpit,
                    FloatingCockpitOverlayState.isMediaProjectionPromptActive,
                    FloatingCockpitOverlayState.overlayPermissionRevision
                ) { layoutCfg, mainVisible, externalLaunch, promptActive, _ ->
                    arrayOf<Any?>(layoutCfg, mainVisible, externalLaunch, promptActive)
                },
                combine(
                    usbTransport.state,
                    projectionManager.stats,
                    CarLifeAccessibilityService.currentForegroundPackageFlow,
                    CarLifeAccessibilityService.isMediaProjectionDialogOpen,
                    FloatingCockpitOverlayState.overlayDetachedRevision
                ) { transport, projStats, fgPkg, dialogOpen, _ ->
                    arrayOf<Any?>(transport, projStats, fgPkg, dialogOpen)
                }
            ) { _, _ -> Unit }.collect {
                try {
                    syncPhoneFloatingCockpitOverlay()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Log.w(TAG, "FloatingCockpitOverlay collector error: ${t.message}")
                }
            }
        }

        // Demultiplex incoming CarLife frames from Jetta VS7 Head Unit
        serviceScope.launch {
            usbTransport.incomingFrames.collect { frame ->
                try {
                    handleIncomingCarLifeFrame(frame)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Log.w(TAG, "Incoming frame handling error: ${t.message}", t)
                }
            }
        }

        // Video Heartbeat watchdog per VideoOutputThread.smali:
        // if no frames arrive from the codec for > 200 ms, send an empty MSG_VIDEO_HEARTBEAT (0x00020002, payloadLen = 0).
        serviceScope.launch {
            while (isActive) {
                kotlinx.coroutines.delay(50L)
                try {
                    if (usbTransport.state.value is UsbTransportState.Connected &&
                        isVideoChannelReadyForStreaming &&
                        CarLifeFrameCodec.useNestedVideoMsgHeader
                    ) {
                        val now = SystemClock.elapsedRealtime()
                        if (lastVideoTxElapsedMs == 0L || (now - lastVideoTxElapsedMs) >= 200L) {
                            val tsMs = SystemClock.uptimeMillis() and 0x7FFF_FFFFL
                            sendVideoHeartbeatIfStillIdleDirect(timestampMs = tsMs)
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Log.w(TAG, "Video heartbeat loop error: ${t.message}")
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        promoteToForeground(usbTransport.state.value)

        val action = intent?.action
        val handlesProjectionExplicitly = action == ACTION_GRANT_MEDIA_PROJECTION ||
            action == ACTION_START_PROJECTION ||
            action == ACTION_SET_APP_MODE ||
            action == ACTION_SET_VIDEO_SOURCE_MODE ||
            action == ACTION_STOP_PROJECTION ||
            action == ACTION_DISCONNECT_STOP ||
            action == ACTION_START_AUTO_TEST ||
            action == ACTION_UPDATE_SCREEN_KEEP_ALIVE

        if (!handlesProjectionExplicitly && hasStartedInitialProjection.compareAndSet(false, true)) {
            serviceScope.launch {
                projectionManager.startProjection(
                    width = activeWidth,
                    height = activeHeight,
                    frameRate = 30,
                    bitRate = activeBitrateBps,
                    sourceMode = activeVideoSourceMode,
                    targetAppMode = activeAppMode
                )
            }
        }

        when (action) {
            ACTION_ATTACH_ACCESSORY -> {
                isManualStopRequested = false
                lastPermissionRequestedAccessoryKey = null
                val accessory = extractAccessory(intent)
                serviceScope.launch {
                    usbTransport.connect(accessory, forceReopen = true)
                }
            }

            ACTION_SCAN_AND_CONNECT -> {
                isManualStopRequested = false
                lastPermissionRequestedAccessoryKey = null
                serviceScope.launch {
                    usbTransport.connect(usbTransport.findCarLifeAccessory(), forceReopen = false)
                }
            }

            ACTION_GRANT_MEDIA_PROJECTION -> {
                hasStartedInitialProjection.set(true)
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                val requestedW = intent.getIntExtra(EXTRA_WIDTH, activeWidth).coerceIn(480, 3840)
                val requestedH = intent.getIntExtra(EXTRA_HEIGHT, activeHeight).coerceIn(272, 2160)
                val requestedBitrate = intent.getIntExtra(EXTRA_BITRATE, activeBitrateBps).coerceIn(400_000, 12_000_000)
                activeWidth = requestedW
                activeHeight = requestedH
                activeBitrateBps = requestedBitrate
                controlStateMachine.setPreferredResolution(requestedW, requestedH)

                if (resultCode == Activity.RESULT_OK && resultData != null) {
                    if (!MediaProjectionTokenStore.hasPendingToken.value) {
                        MediaProjectionTokenStore.saveToken(resultCode, resultData)
                    }
                    promoteToForeground(usbTransport.state.value)
                    if (!isMediaProjectionFgsActive.get() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val fgsErr = "FGS mediaProjection не подтверждён ОС — токен сохранён, повторите выдачу «Весь экран»"
                        MediaProjectionTokenStore.recordError(fgsErr)
                        BridgeTelemetryBus.updateState {
                            it.copy(
                                lastProtocolEvent = fgsErr,
                                projectionStats = it.projectionStats.copy(
                                    isMediaProjectionFgsActive = false,
                                    mediaProjectionState = "Ошибка FGS",
                                    lastMediaProjectionError = fgsErr
                                )
                            )
                        }
                    } else {
                        val targetW = activeWidth
                        val targetH = activeHeight
                        val targetFps = 30
                        val wasHandshakeReady = (usbTransport.state.value is UsbTransportState.Connected) &&
                            (isVideoChannelReadyForStreaming ||
                                hasSentMdInfoInSession ||
                                controlStateMachine.sessionState.value.phase == com.example.protocol.carlife.CarLifeSessionPhase.VIDEO_STREAMING)
                        if (!wasHandshakeReady) {
                            setVideoStreamingReady(false)
                        }
                        serviceScope.launch {
                            resetVideoLogFlags()
                            val effectiveReady = wasHandshakeReady || isVideoChannelReadyForStreaming || hasSentMdInfoInSession
                            projectionManager.setVideoChannelReady(effectiveReady)
                            projectionManager.startProjection(
                                width = targetW,
                                height = targetH,
                                frameRate = targetFps,
                                bitRate = activeBitrateBps,
                                sourceMode = activeVideoSourceMode,
                                targetAppMode = activeAppMode
                            )
                            if (effectiveReady || isVideoChannelReadyForStreaming || hasSentMdInfoInSession) {
                                setVideoStreamingReady(true)
                                projectionManager.unlockVideoChannelAndRequestSyncFrame()
                                startAudioCaptureIfReady(reason = "MediaProjection Granted")
                            }
                        }
                        BridgeTelemetryBus.updateState {
                            it.copy(
                                configuredWidth = targetW,
                                configuredHeight = targetH,
                                configuredBitrateBps = activeBitrateBps,
                                lastProtocolEvent = if (wasHandshakeReady) {
                                    "MediaProjection granted — Streaming 0x0002 ($targetW×$targetH @ ${activeBitrateBps / 1000} kbps)"
                                } else {
                                    "MediaProjection granted ($targetW×$targetH) — SPS/PPS cached in memory"
                                }
                            )
                        }
                    }
                } else {
                    val deniedMsg = "Разрешение MediaProjection («Весь экран») отклонено (code=$resultCode)"
                    MediaProjectionTokenStore.recordError(deniedMsg)
                    BridgeTelemetryBus.updateState {
                        it.copy(
                            lastProtocolEvent = deniedMsg,
                            projectionStats = it.projectionStats.copy(
                                mediaProjectionState = "Отклонено",
                                lastMediaProjectionError = deniedMsg
                            )
                        )
                    }
                }
            }

            ACTION_SET_VIDEO_CONFIG -> {
                val hasAutoFlag = intent.hasExtra(EXTRA_AUTO_HU_RESOLUTION)
                val requestedAuto = if (hasAutoFlag) {
                    intent.getBooleanExtra(EXTRA_AUTO_HU_RESOLUTION, isAutoHuResolution)
                } else {
                    isAutoHuResolution
                }
                val bitrate = intent.getIntExtra(EXTRA_BITRATE, activeBitrateBps).coerceIn(400_000, 12_000_000)
                activeBitrateBps = bitrate
                VideoResolutionPreferences.saveBitrateBps(applicationContext, bitrate)
                isAutoHuResolution = requestedAuto

                val targetWidth: Int
                val targetHeight: Int
                val targetFps: Int
                if (requestedAuto) {
                    VideoResolutionPreferences.save(applicationContext, isAuto = true, manualWidth = activeWidth, manualHeight = activeHeight)
                    controlStateMachine.setAutoHuResolution(true)
                    val sess = controlStateMachine.sessionState.value
                    val (encW, encH, encFps) = controlStateMachine.resolveNegotiatedEncoderConfig(
                        rawHuWidth = sess.huRequestedWidth,
                        rawHuHeight = sess.huRequestedHeight,
                        rawHuFps = sess.huRequestedFps
                    )
                    targetWidth = encW
                    targetHeight = encH
                    targetFps = encFps
                } else {
                    val manualW = intent.getIntExtra(EXTRA_WIDTH, activeWidth).coerceIn(480, 3840)
                    val manualH = intent.getIntExtra(EXTRA_HEIGHT, activeHeight).coerceIn(272, 2160)
                    VideoResolutionPreferences.save(applicationContext, isAuto = false, manualWidth = manualW, manualHeight = manualH)
                    controlStateMachine.setPreferredResolution(manualW, manualH)
                    controlStateMachine.setAutoHuResolution(false)
                    targetWidth = manualW
                    targetHeight = manualH
                    targetFps = activeFps
                }

                val isSessionBusy = projectionManager.stats.value.isRunning ||
                    isVideoChannelReadyForStreaming ||
                    usbTransport.state.value is UsbTransportState.Connected

                if (!isSessionBusy) {
                    activeWidth = targetWidth
                    activeHeight = targetHeight
                    activeFps = targetFps
                    controlStateMachine.setPreferredResolution(targetWidth, targetHeight)
                }

                BridgeTelemetryBus.updateState {
                    it.copy(
                        isAutoHuResolution = isAutoHuResolution,
                        configuredWidth = targetWidth,
                        configuredHeight = targetHeight,
                        configuredBitrateBps = bitrate,
                        controlSession = controlStateMachine.sessionState.value,
                        lastProtocolEvent = when {
                            isSessionBusy ->
                                "Сохранено (${targetWidth}×${targetHeight} @ ${bitrate / 1000} kbps) — применится со следующей сессии трансляции"
                            isAutoHuResolution ->
                                "Video Config: Авто (от ГУ) → ${targetWidth}×${targetHeight} @ ${bitrate / 1000} kbps"
                            else ->
                                "Video Config Set: ${targetWidth}×${targetHeight} @ ${bitrate / 1000} kbps"
                        }
                    )
                }
            }

            ACTION_START_PROJECTION -> {
                isManualStopRequested = false
                hasStartedInitialProjection.set(true)
                val width = intent.getIntExtra(EXTRA_WIDTH, activeWidth).coerceIn(480, 3840)
                val height = intent.getIntExtra(EXTRA_HEIGHT, activeHeight).coerceIn(272, 2160)
                val fps = intent.getIntExtra(EXTRA_FPS, 30)
                val bitrate = intent.getIntExtra(EXTRA_BITRATE, activeBitrateBps).coerceIn(400_000, 12_000_000)
                activeWidth = width
                activeHeight = height
                activeBitrateBps = bitrate
                controlStateMachine.setPreferredResolution(width, height)
                val wasHandshakeReady = (usbTransport.state.value is UsbTransportState.Connected) &&
                    (isVideoChannelReadyForStreaming ||
                        hasSentMdInfoInSession ||
                        controlStateMachine.sessionState.value.phase == com.example.protocol.carlife.CarLifeSessionPhase.VIDEO_STREAMING)
                if (!wasHandshakeReady) {
                    setVideoStreamingReady(false)
                }
                BridgeTelemetryBus.updateState {
                    it.copy(
                        configuredWidth = width,
                        configuredHeight = height,
                        configuredBitrateBps = bitrate
                    )
                }
                serviceScope.launch {
                    val effectiveReadyBeforeStart = wasHandshakeReady || isVideoChannelReadyForStreaming || hasSentMdInfoInSession
                    if (!effectiveReadyBeforeStart) {
                        resetVideoLogFlags()
                    }
                    projectionManager.setVideoChannelReady(effectiveReadyBeforeStart)
                    projectionManager.ensureProjectionStarted(
                        width = width,
                        height = height,
                        frameRate = fps,
                        bitRate = bitrate,
                        sourceMode = activeVideoSourceMode,
                        targetAppMode = activeAppMode
                    )
                    if (effectiveReadyBeforeStart || isVideoChannelReadyForStreaming || hasSentMdInfoInSession) {
                        setVideoStreamingReady(true)
                        projectionManager.unlockVideoChannelAndRequestSyncFrame()
                    }
                }
            }

            ACTION_SET_APP_MODE -> {
                hasStartedInitialProjection.set(true)
                val requestedMode = AppMode.fromId(intent.getStringExtra(EXTRA_APP_MODE))
                val mode = if (AppEditionConfig.isMirrorOnly) AppMode.MIRRORING else requestedMode
                val previousMode = activeAppMode
                activeAppMode = mode
                val targetSource = when (mode) {
                    AppMode.MIRRORING -> VideoSourceMode.SCREEN_MIRRORING
                    AppMode.COCKPIT, AppMode.SHIZUKU_COCKPIT -> VideoSourceMode.VIRTUAL_DISPLAY
                }
                val targetLaunch = when (mode) {
                    AppMode.MIRRORING -> AppLaunchMode.SCREEN_MIRRORING
                    AppMode.COCKPIT -> AppLaunchMode.VIRTUAL_DISPLAY_IF_AVAILABLE
                    AppMode.SHIZUKU_COCKPIT -> AppLaunchMode.SHIZUKU_VIRTUAL_DISPLAY
                }
                activeVideoSourceMode = targetSource
                projectionManager.appMode = mode
                projectionManager.videoSourceMode = targetSource
                projectionManager.setAppLaunchMode(targetLaunch)
                BridgeTelemetryBus.setAppMode(mode, applicationContext)

                if (mode != AppMode.COCKPIT && MediaProjectionTokenStore.hasValidToken.value && !isMediaProjectionFgsActive.get()) {
                    promoteToForeground(usbTransport.state.value)
                }

                if (!AppEditionConfig.isMirrorOnly) {
                    val shizukuSnap = CarLifeShizukuManager.refreshStatus(applicationContext)
                    val keepAliveCfg = ScreenKeepAlivePreferences.config.value
                    val needShizukuForMirroring = mode == AppMode.MIRRORING &&
                        keepAliveCfg.fillCameraCutoutOnUsb &&
                        shizukuSnap.isBinderAlive &&
                        shizukuSnap.hasPermission
                    if (mode == AppMode.SHIZUKU_COCKPIT || needShizukuForMirroring) {
                        CarLifeShizukuManager.init(applicationContext)
                        CarLifeShizukuManager.bindUserServiceIfReady(applicationContext)
                    } else if (previousMode == AppMode.SHIZUKU_COCKPIT || previousMode == AppMode.MIRRORING) {
                        CarLifeShizukuManager.cleanupAndResetThenUnbind(applicationContext)
                    }
                    if (mode != AppMode.MIRRORING && CarLifeShizukuManager.noCutoutOverlayEnabledByBridge) {
                        CarLifeShizukuManager.setNoCutoutOverlayEnabledAsync(false)
                    }
                    if (CarLifeShizukuManager.mirrorDensityOverrideAppliedByBridge) {
                        CarLifeShizukuManager.setMirrorDensityOverrideEnabledAsync(false)
                    }
                }
                syncScreenKeepAliveState(force = true)

                serviceScope.launch {
                    val wasReady = isVideoChannelReadyForStreaming
                    resetVideoLogFlags()
                    projectionManager.stopVideoSourceForModeSwitch()
                    projectionManager.setVideoChannelReady(wasReady)
                    projectionManager.startProjection(
                        width = activeWidth,
                        height = activeHeight,
                        frameRate = 30,
                        bitRate = activeBitrateBps,
                        sourceMode = targetSource,
                        targetAppMode = mode
                    )
                    if (wasReady && usbTransport.state.value is UsbTransportState.Connected) {
                        setVideoStreamingReady(true)
                        projectionManager.unlockVideoChannelAndRequestSyncFrame()
                    }
                }
            }

            ACTION_SET_LOG_PACKETS_IN_UI -> {
                val enabled = intent.getBooleanExtra(EXTRA_LOG_PACKETS_IN_UI, false)
                BridgeTelemetryBus.setLogPacketsInUi(enabled)
            }

            ACTION_SET_MUTE_PHONE_SPEAKER -> {
                val enabled = intent.getBooleanExtra(EXTRA_MUTE_PHONE_SPEAKER, true)
                BridgeTelemetryBus.setMutePhoneSpeakerDuringUsbAudio(enabled, applicationContext)
                if (::audioCaptureManager.isInitialized) {
                    audioCaptureManager.setMutePhoneSpeakerEnabled(enabled)
                }
            }

            ACTION_SET_APP_LAUNCH_MODE -> {
                val modeId = intent.getStringExtra(EXTRA_APP_LAUNCH_MODE)
                val selectedMode = AppLaunchMode.fromId(modeId)
                projectionManager.setAppLaunchMode(selectedMode)
                BridgeTelemetryBus.setAppLaunchMode(selectedMode)
                if ((activeVideoSourceMode == VideoSourceMode.VIRTUAL_DISPLAY ||
                        activeVideoSourceMode == VideoSourceMode.SCREEN_MIRRORING) &&
                    projectionManager.stats.value.isRunning
                ) {
                    serviceScope.launch {
                        projectionManager.ensureProjectionStarted(
                            width = activeWidth,
                            height = activeHeight,
                            frameRate = 30,
                            bitRate = activeBitrateBps,
                            sourceMode = activeVideoSourceMode,
                            targetAppMode = activeAppMode
                        )
                    }
                }
            }

            ACTION_STOP_PROJECTION -> {
                setVideoStreamingReady(false)
                CarLifeShizukuManager.setMirrorDensityOverrideEnabledAsync(false)
                serviceScope.launch {
                    audioCaptureManager.stopCapture(
                        sendMediaStop = usbTransport.state.value is UsbTransportState.Connected
                    )
                    projectionManager.stopProjection()
                    syncScreenKeepAliveState(force = true)
                }
            }

            ACTION_START_AUDIO_CAPTURE -> {
                serviceScope.launch {
                    audioCaptureManager.refreshPermissionState()
                    if (usbTransport.state.value is UsbTransportState.Connected) {
                        startAudioCaptureIfReady(reason = "User / Permission Granted")
                    }
                }
            }

            ACTION_STOP_AUDIO_CAPTURE -> {
                serviceScope.launch {
                    audioCaptureManager.stopCapture(
                        sendMediaStop = usbTransport.state.value is UsbTransportState.Connected
                    )
                }
            }

            ACTION_INJECT_TEST_TOUCH -> {
                val x = intent.getIntExtra(EXTRA_TOUCH_X, 640)
                val y = intent.getIntExtra(EXTRA_TOUCH_Y, 360)
                val w = intent.getIntExtra(EXTRA_WIDTH, 1280)
                val h = intent.getIntExtra(EXTRA_HEIGHT, 720)
                serviceScope.launch {
                    val pkt = CarLifeTouchPacket(
                        androidAction = MotionEvent.ACTION_DOWN,
                        rawX = x,
                        rawY = y,
                        huWidth = w,
                        huHeight = h,
                        synthesizeClickUp = true
                    )
                    projectionManager.injectTouchPacket(pkt)
                }
            }

            ACTION_SEND_VERSION_MATCH -> {
                serviceScope.launch {
                    val hb = controlStateMachine.createHeartbeatFrame()
                    if (usbTransport.sendFrameImmediate(hb)) {
                        BridgeTelemetryBus.recordFrame(
                            direction = "TX (S26U -> HU)",
                            frame = hb,
                            rxBytesTotal = usbTransport.rxBytes,
                            txBytesTotal = usbTransport.txBytes,
                            rxFramesTotal = usbTransport.rxFrames,
                            txFramesTotal = usbTransport.txFrames,
                            protocolNote = "TX MSG_VIDEO_HEARTBEAT"
                        )
                    }
                }
            }

            ACTION_SEND_VIDEO_HEARTBEAT -> {
                serviceScope.launch {
                    val hbFrame = controlStateMachine.createHeartbeatFrame()
                    if (usbTransport.sendFrameImmediate(hbFrame)) {
                        BridgeTelemetryBus.recordFrame(
                            direction = "TX (S26U -> HU)",
                            frame = hbFrame,
                            rxBytesTotal = usbTransport.rxBytes,
                            txBytesTotal = usbTransport.txBytes,
                            rxFramesTotal = usbTransport.rxFrames,
                            txFramesTotal = usbTransport.txFrames,
                            protocolNote = "TX MSG_VIDEO_HEARTBEAT (0x00020002)",
                            serviceNameOverride = "MSG_VIDEO_HEARTBEAT (0x00020002)"
                        )
                    }
                }
            }

            ACTION_TOGGLE_VIDEO_HEADER_MODE -> {
                val newMode = if (intent.hasExtra(EXTRA_USE_NESTED_VIDEO_HEADER)) {
                    intent.getBooleanExtra(EXTRA_USE_NESTED_VIDEO_HEADER, true)
                } else {
                    !CarLifeFrameCodec.useNestedVideoMsgHeader
                }
                CarLifeFrameCodec.useNestedVideoMsgHeader = newMode
                VideoResolutionPreferences.saveNestedVideoHeader(applicationContext, newMode)
                resetVideoLogFlags()
                if (isVideoChannelReadyForStreaming) {
                    projectionManager.requestInstantIdrKeyFrame()
                }
                BridgeTelemetryBus.updateState {
                    it.copy(
                        useNestedVideoMsgHeader = newMode,
                        lastProtocolEvent = if (newMode) {
                            "Video 0x0002 Framing: Режим 1: AOA 20B (8B AOA + 12B 0x00020001) active"
                        } else {
                            "Video 0x0002 Framing: Режим 2: Direct 12B ([00 00 00 02][nalSize][ts]) active"
                        }
                    )
                }
            }

            ACTION_SET_VIDEO_SOURCE_MODE -> {
                hasStartedInitialProjection.set(true)
                val requestedSource = VideoSourceMode.fromId(intent.getStringExtra(EXTRA_VIDEO_SOURCE_MODE))
                val mode = if (AppEditionConfig.isMirrorOnly) VideoSourceMode.SCREEN_MIRRORING else requestedSource
                val mappedAppMode = when {
                    mode == VideoSourceMode.SCREEN_MIRRORING -> AppMode.MIRRORING
                    activeAppMode == AppMode.SHIZUKU_COCKPIT -> AppMode.SHIZUKU_COCKPIT
                    else -> AppMode.COCKPIT
                }
                val mappedLaunch = when (mappedAppMode) {
                    AppMode.MIRRORING -> AppLaunchMode.SCREEN_MIRRORING
                    AppMode.SHIZUKU_COCKPIT -> AppLaunchMode.SHIZUKU_VIRTUAL_DISPLAY
                    AppMode.COCKPIT -> AppLaunchMode.VIRTUAL_DISPLAY_IF_AVAILABLE
                }
                activeAppMode = mappedAppMode
                activeVideoSourceMode = mode
                projectionManager.appMode = mappedAppMode
                projectionManager.videoSourceMode = mode
                projectionManager.setAppLaunchMode(mappedLaunch)
                BridgeTelemetryBus.setVideoSourceMode(mode, applicationContext)
                if (mappedAppMode != AppMode.COCKPIT && MediaProjectionTokenStore.hasValidToken.value && !isMediaProjectionFgsActive.get()) {
                    promoteToForeground(usbTransport.state.value)
                }
                serviceScope.launch {
                    val wasReady = isVideoChannelReadyForStreaming
                    resetVideoLogFlags()
                    projectionManager.setVideoChannelReady(wasReady)
                    projectionManager.startProjection(
                        width = activeWidth,
                        height = activeHeight,
                        frameRate = 30,
                        bitRate = activeBitrateBps,
                        sourceMode = mode,
                        targetAppMode = mappedAppMode
                    )
                    if (wasReady && usbTransport.state.value is UsbTransportState.Connected) {
                        setVideoStreamingReady(true)
                        projectionManager.unlockVideoChannelAndRequestSyncFrame()
                    }
                }
            }

            ACTION_SET_HANDSHAKE_PROFILE -> {
                val profileId = intent.getIntExtra(
                    EXTRA_HANDSHAKE_PROFILE_ID,
                    HandshakeTestProfile.TEST_4_AUDIO_VIDEO_NO_SCREEN.id
                )
                val profile = HandshakeTestProfile.fromId(profileId)
                controlStateMachine.handshakeTestProfile = profile
                BridgeTelemetryBus.setHandshakeTestProfile(profile, applicationContext)
            }

            ACTION_START_AUTO_TEST -> {
                hasStartedInitialProjection.set(true)
                startAutoTestCycle()
            }

            ACTION_STOP_AUTO_TEST -> {
                autoTestJob?.cancel()
                autoTestJob = null
                BridgeTelemetryBus.updateState { current ->
                    current.copy(
                        autoTestState = current.autoTestState.copy(
                            isRunning = false,
                            statusMessage = "Автоподбор остановлен пользователем (Шаг ${current.autoTestState.currentStep})"
                        )
                    )
                }
            }

            ACTION_UPDATE_SCREEN_KEEP_ALIVE -> {
                ScreenKeepAlivePreferences.init(applicationContext)
                CarLifeUiLayoutPreferences.init(applicationContext)
                syncScreenKeepAliveState(force = true)
                syncPhoneFloatingCockpitOverlay()
                if (::projectionManager.isInitialized && projectionManager.stats.value.isRunning) {
                    val wasReady = isVideoChannelReadyForStreaming
                    val layoutCfg = CarLifeUiLayoutPreferences.config.value
                    projectionManager.syncLiveLayoutWithoutRestart(
                        force16by9Format = layoutCfg.force16by9Format,
                        pinAppsWindowInCarLife = layoutCfg.pinAppsWindowInCarLife,
                        requestSyncOnChange = wasReady && usbTransport.state.value is UsbTransportState.Connected
                    )
                }
            }

            ACTION_RETURN_TO_COCKPIT -> {
                CockpitUiStateController.navigateHomeInCockpit()
                FloatingCockpitOverlayState.clearExternalLaunchFromCockpit()
                if (::projectionManager.isInitialized) {
                    projectionManager.returnToMirroringCockpit()
                }
                syncPhoneFloatingCockpitOverlay()
            }

            ACTION_DISCONNECT_STOP -> {
                isManualStopRequested = true
                usbReconnectWatcherJob?.cancel()
                usbReconnectWatcherJob = null
                autoTestJob?.cancel()
                autoTestJob = null
                setVideoStreamingReady(false)
                FloatingCockpitOverlayState.clearExternalLaunchFromCockpit()
                if (::floatingCockpitOverlay.isInitialized) {
                    floatingCockpitOverlay.dismiss()
                }
                if (::screenKeepAliveManager.isInitialized) {
                    screenKeepAliveManager.stop()
                }
                serviceScope.launch {
                    try {
                        runCatching { CarLifeShizukuManager.setNoCutoutOverlayEnabled(false) }
                        runCatching { CarLifeShizukuManager.setMirrorDensityOverrideEnabled(false) }
                        audioLifecycleMutex.withLock {
                            runCatching {
                                audioCaptureManager.stopCapture(
                                    sendMediaStop = usbTransport.state.value is UsbTransportState.Connected
                                )
                                audioCaptureManager.restorePhoneSpeakerVolume()
                            }
                        }
                        runCatching { projectionManager.stopProjection() }
                        runCatching { usbTransport.closeSession("Stopped by user") }
                        releaseWakeLock()
                        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
                        stopSelf()
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        Log.w(TAG, "ACTION_DISCONNECT_STOP cleanup error: ${t.message}")
                        stopSelf()
                    }
                }
            }
        }

        return START_STICKY
    }

    private fun syncPhoneFloatingCockpitOverlay() {
        if (!::floatingCockpitOverlay.isInitialized) return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { syncPhoneFloatingCockpitOverlay() }
            return
        }
        val layoutCfg = CarLifeUiLayoutPreferences.config.value
        val hasOverlayPerm = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(applicationContext)
        val isUsbConnected = ::usbTransport.isInitialized && usbTransport.state.value is UsbTransportState.Connected
        val isProjRunning = ::projectionManager.isInitialized && projectionManager.stats.value.isRunning
        val a11yPkg = CarLifeAccessibilityService.currentForegroundPackageFlow.value
            ?: CarLifeAccessibilityService.instance?.currentForegroundPackage
        val promptActive = FloatingCockpitOverlayState.isMediaProjectionPromptActive.value ||
            CarLifeAccessibilityService.isMediaProjectionDialogOpen.value
        val shouldShow = FloatingCockpitOverlayPolicy.shouldShowPhoneOverlay(
            floatingCockpitButtonEnabled = layoutCfg.floatingCockpitButtonEnabled,
            onlyWhenUsbConnected = layoutCfg.floatingCockpitOnlyWhenUsbConnected,
            alwaysVisibleOutsideApp = layoutCfg.floatingCockpitAlwaysVisibleOutsideApp,
            hasOverlayPermission = hasOverlayPerm,
            isServiceActive = !isManualStopRequested,
            isMainActivityVisible = FloatingCockpitOverlayState.isMainActivityVisible.value,
            isUsbConnected = isUsbConnected,
            isProjectionRunning = isProjRunning,
            hasExternalLaunchFromCockpit = FloatingCockpitOverlayState.hasExternalLaunchFromCockpit.value,
            currentForegroundPackage = a11yPkg,
            isMediaProjectionPromptActive = promptActive
        )
        if (!shouldShow) {
            floatingCockpitOverlay.dismiss()
            return
        }
        val displayManager = applicationContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        val defaultDisplay = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)
        if (defaultDisplay == null) {
            floatingCockpitOverlay.dismiss()
            return
        }
        floatingCockpitOverlay.show(
            display = defaultDisplay,
            xFraction = layoutCfg.floatingCockpitPosXFraction,
            yFraction = layoutCfg.floatingCockpitPosYFraction,
            isUsbConnected = isUsbConnected
        )
        floatingCockpitOverlay.updatePositionFromConfig(
            xFraction = layoutCfg.floatingCockpitPosXFraction,
            yFraction = layoutCfg.floatingCockpitPosYFraction
        )
    }

    private fun syncScreenKeepAliveState(
        usbConnectedOverride: Boolean? = null,
        force: Boolean = false
    ) {
        if (!::screenKeepAliveManager.isInitialized) return
        val usbConnected = usbConnectedOverride
            ?: (::usbTransport.isInitialized && usbTransport.state.value is UsbTransportState.Connected)
        val mirroringMode = activeAppMode == AppMode.MIRRORING
        val cfg = ScreenKeepAlivePreferences.config.value
        val layoutCfg = CarLifeUiLayoutPreferences.config.value
        val isStreamingOrProjecting = isVideoChannelReadyForStreaming ||
            (::projectionManager.isInitialized && projectionManager.stats.value.isRunning)

        val shizukuStatus = CarLifeShizukuManager.status.value
        val isShizukuReady = shizukuStatus.isBinderAlive && shizukuStatus.hasPermission
        val shouldApplyShizukuCutout = ScreenKeepAliveManager.shouldApplyShizukuNoCutoutOverlay(
            fillCameraCutoutOnUsb = cfg.fillCameraCutoutOnUsb,
            isUsbConnected = usbConnected,
            isStreamingOrProjecting = isStreamingOrProjecting,
            isMirroringMode = mirroringMode,
            isShizukuReady = isShizukuReady
        )
        if (shouldApplyShizukuCutout && CarLifeShizukuManager.userService == null) {
            CarLifeShizukuManager.bindUserServiceIfReady(applicationContext)
        }

        if (shouldApplyShizukuCutout) {
            if (CarLifeShizukuManager.userService != null && !CarLifeShizukuManager.noCutoutOverlayEnabledByBridge) {
                CarLifeShizukuManager.setNoCutoutOverlayEnabledAsync(true)
            }
        } else if (CarLifeShizukuManager.noCutoutOverlayEnabledByBridge) {
            CarLifeShizukuManager.setNoCutoutOverlayEnabledAsync(false)
        }

        // System wm density on smartphone MUST NEVER be overridden: VirtualDisplay DPI applies cleanly inside CockpitProjectionManager on next session.
        if (CarLifeShizukuManager.mirrorDensityOverrideAppliedByBridge) {
            CarLifeShizukuManager.setMirrorDensityOverrideEnabledAsync(false)
        }

        val a11yEnabled = CarLifeAccessibilityService.isServiceEnabled.value
        val youtubeActive = if (a11yEnabled) {
            CarLifeAccessibilityService.isYouTubeForegroundActive.value
        } else {
            MediaPlayerController.isYouTubePlayingFallback(a11yServiceEnabled = false)
        }
        val currentTuple = Triple(true, usbConnected, mirroringMode)
        if (!force && lastSyncedKeepAliveTuple == currentTuple && lastSyncedYouTubeActive == youtubeActive) {
            return
        }
        lastSyncedKeepAliveTuple = currentTuple
        lastSyncedYouTubeActive = youtubeActive
        screenKeepAliveManager.updateSessionState(
            isSessionActive = true,
            isUsbConnected = usbConnected,
            isMirroringMode = mirroringMode,
            isYouTubeActive = youtubeActive
        )
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        usbReconnectWatcherJob?.cancel()
        usbReconnectWatcherJob = null
        if (isUsbStateReceiverRegistered) {
            runCatching { applicationContext.unregisterReceiver(usbStateReceiver) }
            isUsbStateReceiverRegistered = false
        }
        FloatingCockpitOverlayState.clearExternalLaunchFromCockpit()
        if (::floatingCockpitOverlay.isInitialized) {
            floatingCockpitOverlay.dismiss()
        }
        if (::screenKeepAliveManager.isInitialized) {
            screenKeepAliveManager.stop()
        }
        releaseWakeLock()
        val wasConnected = ::usbTransport.isInitialized && usbTransport.state.value is UsbTransportState.Connected
        runCatching {
            kotlinx.coroutines.runBlocking(Dispatchers.IO) {
                kotlinx.coroutines.withTimeoutOrNull(1_500L) {
                    if (::audioCaptureManager.isInitialized) {
                        audioCaptureManager.stopCapture(sendMediaStop = wasConnected)
                        audioCaptureManager.restorePhoneSpeakerVolume()
                        audioCaptureManager.shutdown()
                    }
                    if (::projectionManager.isInitialized) {
                        projectionManager.stopProjection()
                        projectionManager.shutdown()
                    }
                    if (::usbTransport.isInitialized) {
                        usbTransport.shutdown()
                    }
                }
            }
        }
        BridgeTelemetryBus.updateState {
            it.copy(
                isServiceRunning = false,
                wakeLockHeld = false,
                transportState = UsbTransportState.Disconnected,
                lastProtocolEvent = "BridgeForegroundService stopped"
            )
        }
        runCatching { CarLifeShizukuManager.setNoCutoutOverlayEnabled(false) }
        runCatching { CarLifeShizukuManager.setMirrorDensityOverrideEnabled(false) }
        if (!AppEditionConfig.isMirrorOnly) {
            runCatching { CarLifeShizukuManager.unbindUserService(applicationContext) }
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    internal val usbTransportForTest: UsbAccessoryTransport
        get() = usbTransport

    internal val audioCaptureManagerForTest: CarLifeAudioCaptureManager
        get() = audioCaptureManager

    internal suspend fun handleIncomingCarLifeFrameForTest(frame: CarLifeFrame) =
        handleIncomingCarLifeFrame(frame)

    internal suspend fun startAudioCaptureIfReadyForTest(reason: String) =
        startAudioCaptureIfReady(reason)

    internal fun startReconnectWatcherForTest() = startUsbReconnectWatcherIfNeeded()

    private suspend fun handleIncomingCarLifeFrame(frame: CarLifeFrame) {
        val currentUsb = usbTransport.state.value as? UsbTransportState.Connected
        if (currentUsb != null && ensureSessionStateSyncedLocked(currentUsb.connectedAtEpochMs)) {
            scheduleAudioCaptureReset(expectedSessionEpochMs = currentUsb.connectedAtEpochMs)
        }
        when (frame.channel) {
            CarLifeChannel.CONTROL -> {
                val activeProfile = BridgeTelemetryBus.runtimeState.value.handshakeTestProfile
                controlStateMachine.handshakeTestProfile = activeProfile
                val cmd = frame.parseCommandMessageOrNull()
                val transition = controlStateMachine.onControlFrame(frame)
                val rxServiceLabel = when {
                    cmd == null -> "AUTH / UNKNOWN (RAW ${frame.payload.size}B)"
                    else -> cmd.serviceName
                }
                BridgeTelemetryBus.recordFrame(
                    direction = "RX (HU -> S26U)",
                    frame = frame,
                    rxBytesTotal = usbTransport.rxBytes,
                    txBytesTotal = usbTransport.txBytes,
                    rxFramesTotal = usbTransport.rxFrames,
                    txFramesTotal = usbTransport.txFrames,
                    protocolNote = transition.summary,
                    serviceNameOverride = rxServiceLabel
                )

                if (cmd?.serviceType == CarLifeMsgType.MSG_CMD_HU_PROTOCOL_VERSION ||
                    cmd?.serviceType == CarLifeMsgType.MSG_CMD_HU_PROTOCOL_VERSION_ALT
                ) {
                    hasSentAudioInitInSession = false
                    hasSentEncoderInitDoneInSession = false
                }

                // Send mandatory Audio-Init (0x0003 & 0x0004) BEFORE INIT_DONE/START_DONE if HU explicitly sent VIDEO_INIT/START
                if ((cmd?.serviceType == CarLifeMsgType.MSG_CMD_VIDEO_ENCODER_INIT ||
                        cmd?.serviceType == CarLifeMsgType.MSG_CMD_VIDEO_ENCODER_INIT_ALT ||
                        cmd?.serviceType == CarLifeMsgType.MSG_CMD_VIDEO_ENCODER_INIT_LEGACY ||
                        cmd?.serviceType == CarLifeMsgType.MSG_CMD_VIDEO_ENCODER_START ||
                        cmd?.serviceType == CarLifeMsgType.MSG_CMD_VIDEO_ENCODER_START_ALT ||
                        cmd?.serviceType == CarLifeMsgType.MSG_CMD_VIDEO_ENCODER_START_LEGACY) &&
                    !hasSentAudioInitInSession
                ) {
                    sendAudioMultiplexerInitPackets()
                }

                for (reply in transition.outboundFrames) {
                    if (usbTransport.sendFrameImmediate(reply)) {
                        val replyService = reply.parseCommandMessageOrNull()?.serviceType
                        BridgeTelemetryBus.recordFrame(
                            direction = "TX (S26U -> HU)",
                            frame = reply,
                            rxBytesTotal = usbTransport.rxBytes,
                            txBytesTotal = usbTransport.txBytes,
                            rxFramesTotal = usbTransport.rxFrames,
                            txFramesTotal = usbTransport.txFrames,
                            protocolNote = "Auto-Reply: ${reply.parseCommandMessageOrNull()?.serviceName ?: "Frame"}"
                        )
                        // Strictly send Audio-Init after MD_INFO ONLY in Test 4 (Tests 1-3 omit Audio-Init cleanly)
                        if (replyService == CarLifeMsgType.MSG_CMD_MD_INFO &&
                            !hasSentAudioInitInSession &&
                            activeProfile == HandshakeTestProfile.TEST_4_AUDIO_VIDEO_NO_SCREEN
                        ) {
                            sendAudioMultiplexerInitPackets()
                        }
                    }
                }

                lastHuConfirmationSource = "0x0001 $rxServiceLabel"
                huConfirmationSeq.incrementAndGet()
                when (cmd?.serviceType) {
                    CarLifeMsgType.MSG_CMD_HU_PROTOCOL_VERSION,
                    CarLifeMsgType.MSG_CMD_HU_PROTOCOL_VERSION_ALT -> {
                        val connectedState = usbTransport.state.value as? UsbTransportState.Connected
                        activeHandshakeSessionTimestampMs = connectedState?.connectedAtEpochMs ?: System.currentTimeMillis()
                        if (activeProfile == HandshakeTestProfile.TEST_4_AUDIO_VIDEO_NO_SCREEN) {
                            hasSentMdInfoInSession = true
                            if (!hasSentEncoderInitDoneInSession) {
                                hasSentEncoderInitDoneInSession = true
                                triggerAutoVideoEncoderStart(
                                    reason = "Тест 4: Audio + Video + FG + ScreenOn",
                                    sendAudioInitIfNeeded = false,
                                    includeForegroundAndScreenOn = true
                                )
                            }
                            setVideoStreamingReady(true)
                            projectionManager.unlockVideoChannelAndRequestSyncFrame()
                        } else {
                            // Tests 1-3: strictly wait for the next RX packet from the Head Unit without Audio, Video, FG, or ScreenOn.
                            hasSentMdInfoInSession = false
                            hasSentEncoderInitDoneInSession = false
                            setVideoStreamingReady(false)
                        }
                    }

                    CarLifeMsgType.MSG_CMD_HU_INFO -> {
                        hasSentMdInfoInSession = true
                        if (activeProfile == HandshakeTestProfile.TEST_4_AUDIO_VIDEO_NO_SCREEN) {
                            // После 0x00018003 (HU_INFO) и отправки полного MD_INFO (0x00010004):
                            // Отправляем AUDIO_INIT (если ещё не отправлен) и запускаем видео/FG/ScreenOn строго 1 раз за сессию.
                            if (!hasSentAudioInitInSession) {
                                sendAudioMultiplexerInitPackets()
                            }
                            if (!hasSentEncoderInitDoneInSession) {
                                hasSentEncoderInitDoneInSession = true
                                triggerAutoVideoEncoderStart(
                                    reason = "Пост-HU_INFO (0x00018003): Audio + Video + FG + ScreenOn",
                                    sendAudioInitIfNeeded = false,
                                    includeForegroundAndScreenOn = true
                                )
                            } else if (isVideoChannelReadyForStreaming) {
                                projectionManager.requestInstantIdrKeyFrame()
                            }
                            setVideoStreamingReady(true)
                            projectionManager.unlockVideoChannelAndRequestSyncFrame()
                        } else if (isVideoChannelReadyForStreaming) {
                            projectionManager.requestInstantIdrKeyFrame()
                        }
                    }

                    CarLifeMsgType.MSG_CMD_VIDEO_ENCODER_INIT,
                    CarLifeMsgType.MSG_CMD_VIDEO_ENCODER_INIT_ALT,
                    CarLifeMsgType.MSG_CMD_VIDEO_ENCODER_INIT_LEGACY -> {
                        // HU sent VIDEO_ENCODER_INIT: use negotiated encWidth × encHeight @ encFps
                        // (Auto from HU aligned to 16, or manual override), configure MediaCodec & VirtualDisplay,
                        // and wait for MSG_CMD_VIDEO_ENCODER_START to open the 0x0002 stream gate (if not already open).
                        val negotiated = transition.updatedState
                        val targetW = negotiated.negotiatedVideoWidth.coerceIn(480, 3840)
                        val targetH = negotiated.negotiatedVideoHeight.coerceIn(272, 2160)
                        val targetFps = negotiated.negotiatedFps.coerceIn(15, 60)
                        activeWidth = targetW
                        activeHeight = targetH
                        activeFps = targetFps
                        BridgeTelemetryBus.updateState {
                            it.copy(
                                configuredWidth = targetW,
                                configuredHeight = targetH,
                                controlSession = negotiated
                            )
                        }
                        projectionManager.ensureProjectionStarted(
                            width = targetW,
                            height = targetH,
                            frameRate = targetFps,
                            bitRate = activeBitrateBps,
                            sourceMode = activeVideoSourceMode,
                            targetAppMode = activeAppMode
                        )
                        if (isVideoChannelReadyForStreaming) {
                            projectionManager.requestInstantIdrKeyFrame()
                        }
                    }

                    CarLifeMsgType.MSG_CMD_VIDEO_ENCODER_START,
                    CarLifeMsgType.MSG_CMD_VIDEO_ENCODER_START_ALT,
                    CarLifeMsgType.MSG_CMD_VIDEO_ENCODER_START_LEGACY -> {
                        // HU sent VIDEO_ENCODER_START: preserve negotiated dimensions when present
                        val negotiated = transition.updatedState
                        val targetW = negotiated.negotiatedVideoWidth.takeIf { it in 480..3840 } ?: activeWidth
                        val targetH = negotiated.negotiatedVideoHeight.takeIf { it in 272..2160 } ?: activeHeight
                        val targetFps = negotiated.negotiatedFps.takeIf { it in 15..60 } ?: activeFps
                        activeWidth = targetW
                        activeHeight = targetH
                        activeFps = targetFps
                        projectionManager.ensureProjectionStarted(
                            width = targetW,
                            height = targetH,
                            frameRate = targetFps,
                            bitRate = activeBitrateBps,
                            sourceMode = activeVideoSourceMode,
                            targetAppMode = activeAppMode
                        )
                        if (!isVideoChannelReadyForStreaming) {
                            resetVideoLogFlags()
                            setVideoStreamingReady(true)
                            projectionManager.unlockVideoChannelAndRequestSyncFrame()
                        } else {
                            projectionManager.requestInstantIdrKeyFrame()
                        }
                        startAudioCaptureIfReady(reason = "RX MSG_CMD_VIDEO_ENCODER_START")
                    }

                    CarLifeMsgType.MSG_CMD_VIDEO_ENCODER_PAUSE,
                    CarLifeMsgType.MSG_CMD_VIDEO_ENCODER_PAUSE_ALT -> {
                        setVideoStreamingReady(false)
                    }

                    CarLifeMsgType.MSG_CMD_VIDEO_ENCODER_RESET -> {
                        if (isVideoChannelReadyForStreaming) {
                            projectionManager.requestInstantIdrKeyFrame()
                        }
                    }

                    CarLifeMsgType.MSG_CMD_AUTHEN_REQUEST_0B,
                    CarLifeMsgType.MSG_CMD_AUTHEN_REQUEST_0C,
                    CarLifeMsgType.MSG_CMD_AUTHEN_REQUEST_0D,
                    CarLifeMsgType.MSG_CMD_HU_STATS_REQUEST,
                    CarLifeMsgType.MSG_CMD_HU_RSA_PUBLIC_KEY_REQUEST,
                    CarLifeMsgType.MSG_CMD_VEHICLE_CERTIFICATE_REQUEST,
                    CarLifeMsgType.MSG_CMD_HU_AUTHEN_REQUEST,
                    CarLifeMsgType.MSG_CMD_HU_AUTHEN_REQUEST_ALT,
                    CarLifeMsgType.MSG_CMD_HU_AUTHEN_REQUEST_LEGACY,
                    CarLifeMsgType.MSG_CMD_HU_AUTHEN_RESULT,
                    CarLifeMsgType.MSG_CMD_HU_AUTHEN_RESULT_ALT,
                    CarLifeMsgType.MSG_CMD_MD_AES_KEY_REQUEST,
                    CarLifeMsgType.MSG_CMD_MD_AES_KEY_REQUEST_ALT,
                    CarLifeMsgType.MSG_CMD_HU_AES_KEY_REQUEST,
                    CarLifeMsgType.MSG_CMD_HU_FEATURE_CONFIG_REQUEST,
                    CarLifeMsgType.MSG_CMD_MD_FEATURE_CONFIG_REQUEST,
                    CarLifeMsgType.MSG_CMD_MODULE_CONTROL,
                    CarLifeMsgType.MSG_CMD_MODULE_CONTROL_ALT,
                    CarLifeMsgType.MSG_CMD_HU_BT_OOB_INFO,
                    CarLifeMsgType.MSG_CMD_HU_BT_OOB_INFO_ALT -> {
                        // Auth / stats / module negotiation response already sent via transition.outboundFrames.
                    }

                    else -> {
                        val unknownHex = cmd?.serviceType?.let {
                            "0x${it.toUInt().toString(16).uppercase().padStart(8, '0')}"
                        } ?: "RAW(${frame.payload.size}B)"
                        Log.w(TAG, "AUTH / UNKNOWN ($unknownHex): ${CarLifeFrameCodec.formatHexPreview(frame, 64)}")
                    }
                }
            }

            CarLifeChannel.TOUCH -> {
                lastHuConfirmationSource = "0x0006 Touch/HardKey"
                huConfirmationSeq.incrementAndGet()
                val projStats = projectionManager.stats.value
                val ctrlSession = controlStateMachine.sessionState.value
                val encWidth = projStats.width.coerceAtLeast(1)
                val encHeight = projStats.height.coerceAtLeast(1)
                val hasValidHuTouchBounds =
                    ctrlSession.huRequestedWidth >= 320 && ctrlSession.huRequestedHeight >= 200
                val touchBaseW = if (hasValidHuTouchBounds) ctrlSession.huRequestedWidth else encWidth
                val touchBaseH = if (hasValidHuTouchBounds) ctrlSession.huRequestedHeight else encHeight
                val decodedEvent = CarLifeTouchDecoder.decodeTouchChannelFrame(
                    frame = frame,
                    targetWidth = encWidth,
                    targetHeight = encHeight,
                    defaultHuWidth = touchBaseW,
                    defaultHuHeight = touchBaseH
                )
                when (decodedEvent) {
                    is CarLifeInputEvent.Touch -> {
                        val isSingleClick = decodedEvent.type == CarLifeTouchEventType.SINGLE_CLICK
                        val isDoubleClick = decodedEvent.type == CarLifeTouchEventType.DOUBLE_CLICK
                        val isLongPress = decodedEvent.type == CarLifeTouchEventType.LONG_PRESS
                        val actionForPacket = if (isSingleClick || isDoubleClick || isLongPress) {
                            MotionEvent.ACTION_DOWN
                        } else {
                            decodedEvent.type.androidMotionAction
                        }
                        projectionManager.injectTouchPacket(
                            CarLifeTouchPacket(
                                androidAction = actionForPacket,
                                rawX = decodedEvent.rawX,
                                rawY = decodedEvent.rawY,
                                huWidth = decodedEvent.huWidth,
                                huHeight = decodedEvent.huHeight,
                                synthesizeClickUp = isSingleClick,
                                isDoubleClick = isDoubleClick,
                                isLongPress = isLongPress
                            )
                        )
                    }
                    is CarLifeInputEvent.HardKey -> {
                        val steeringCfg = TouchSettingsPreferences.steeringWheelConfig.value
                        val toastText = CarLifeHardKey.formatDiagnosticToast(
                            keycode = decodedEvent.rawKeyCode,
                            swapTrackButtons = steeringCfg.swapTrackButtons
                        )
                        Log.i(TAG, toastText)
                        if (steeringCfg.showKeyCodesToast) {
                            mainHandler.post {
                                runCatching {
                                    Toast.makeText(
                                        applicationContext,
                                        toastText,
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        }
                        val nowElapsed = SystemClock.elapsedRealtime()
                        val shouldExecute = (nowElapsed - lastHardKeyTimestampMs >= HARD_KEY_DEBOUNCE_MS) ||
                            (decodedEvent.rawKeyCode != lastHardKeyCode)
                        if (shouldExecute) {
                            lastHardKeyTimestampMs = nowElapsed
                            lastHardKeyCode = decodedEvent.rawKeyCode
                            val pkt = CarLifeHardKeyPacket(
                                carLifeKeyCode = decodedEvent.rawKeyCode,
                                androidKeyCode = decodedEvent.androidKeyCode
                            )
                            serviceScope.launch(Dispatchers.Default) {
                                projectionManager.injectHardKeyPacket(pkt)
                            }
                        }
                    }
                    null -> Unit
                }

                val eventSummary = when (decodedEvent) {
                    is CarLifeInputEvent.Touch -> projectionManager.stats.value.lastTouchDiagnostic
                    is CarLifeInputEvent.HardKey -> {
                        val steeringCfg = TouchSettingsPreferences.steeringWheelConfig.value
                        CarLifeHardKey.formatDiagnosticToast(
                            keycode = decodedEvent.rawKeyCode,
                            swapTrackButtons = steeringCfg.swapTrackButtons
                        )
                    }
                    null -> "Raw Touch Frame (${frame.payload.size}B)"
                }
                BridgeTelemetryBus.updateState {
                    if (decodedEvent is CarLifeInputEvent.HardKey) {
                        it.copy(
                            lastTouchOrKeyEvent = eventSummary,
                            lastSteeringWheelKeyEvent = eventSummary
                        )
                    } else {
                        it.copy(lastTouchOrKeyEvent = eventSummary)
                    }
                }
                BridgeTelemetryBus.recordFrame(
                    direction = "RX (HU -> S26U)",
                    frame = frame,
                    rxBytesTotal = usbTransport.rxBytes,
                    txBytesTotal = usbTransport.txBytes,
                    rxFramesTotal = usbTransport.rxFrames,
                    txFramesTotal = usbTransport.txFrames,
                    protocolNote = eventSummary,
                    forceLog = decodedEvent is CarLifeInputEvent.HardKey
                )
            }

            CarLifeChannel.VIDEO,
            CarLifeChannel.MEDIA_AUDIO,
            CarLifeChannel.TTS_AUDIO,
            CarLifeChannel.VR_AUDIO -> {
                BridgeTelemetryBus.recordFrame(
                    direction = "RX (HU -> S26U)",
                    frame = frame,
                    rxBytesTotal = usbTransport.rxBytes,
                    txBytesTotal = usbTransport.txBytes,
                    rxFramesTotal = usbTransport.rxFrames,
                    txFramesTotal = usbTransport.txFrames,
                    protocolNote = "RX ${frame.channel.label}: ts=${frame.header.timestamp}ms, len=${frame.payload.size}B"
                )
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun acquireWakeLock() {
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (wakeLock?.isHeld != true) {
                wakeLock = pm.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "CarLifeBridge::UsbAoaStreamingWakeLock"
                ).apply {
                    setReferenceCounted(false)
                    acquire(8 * 60 * 60 * 1000L)
                }
            }
            if (screenWakeLock?.isHeld != true) {
                screenWakeLock = pm.newWakeLock(
                    PowerManager.SCREEN_DIM_WAKE_LOCK or PowerManager.ON_AFTER_RELEASE,
                    "CarLifeBridge::ScreenMirrorKeepAwake"
                ).apply {
                    setReferenceCounted(false)
                    acquire(8 * 60 * 60 * 1000L)
                }
            }
        }.onFailure { e ->
            Log.w(TAG, "WakeLock unavailable: ${e.message}")
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (screenWakeLock?.isHeld == true) {
                screenWakeLock?.release()
            }
        }
        screenWakeLock = null
        runCatching {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        }
        wakeLock = null
    }

    private fun promoteToForeground(state: UsbTransportState) {
        val notification = buildNotification(state)
        var mpFgsGranted = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val hasMpToken = MediaProjectionTokenStore.hasValidToken.value ||
                (::projectionManager.isInitialized && projectionManager.activeMediaProjection != null)
            val isUsbSessionActive = state is UsbTransportState.Connected || state is UsbTransportState.Connecting

            var desiredType = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            if (isUsbSessionActive) {
                desiredType = desiredType or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            }
            if (hasMpToken) {
                desiredType = desiredType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            }

            try {
                startForeground(NOTIFICATION_ID, notification, desiredType)
                mpFgsGranted = hasMpToken
            } catch (e: RuntimeException) {
                mpFgsGranted = false
                Log.w(TAG, "FGS promotion with type=$desiredType failed (${e.message}); falling back to dataSync")
                if (hasMpToken) {
                    val fgsErr = "FGS mediaProjection отклонён ОС (${e.javaClass.simpleName}: ${e.message}) — повторно выдайте «Весь экран»"
                    MediaProjectionTokenStore.recordError(fgsErr)
                }
                runCatching {
                    startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                    )
                }.onFailure { fallbackErr ->
                    Log.e(TAG, "FGS dataSync fallback failed: ${fallbackErr.message}")
                }
            }
        } else {
            runCatching { startForeground(NOTIFICATION_ID, notification) }
            mpFgsGranted = true
        }

        isMediaProjectionFgsActive.set(mpFgsGranted)
        if (::projectionManager.isInitialized) {
            projectionManager.setMediaProjectionFgsReady(mpFgsGranted)
        }
    }

    private fun updateForegroundNotification(state: UsbTransportState) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        runCatching {
            manager.notify(NOTIFICATION_ID, buildNotification(state))
        }
    }

    private fun buildNotification(state: UsbTransportState): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = Intent(this, BridgeForegroundService::class.java).apply {
            action = ACTION_DISCONNECT_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val statusText = when (state) {
            is UsbTransportState.Connected ->
                "Connected to ${state.accessory.manufacturer} ${state.accessory.model} (FD #${state.fdNumber})"
            is UsbTransportState.Connecting ->
                "Opening AOA Direct-IO FileChannel (${state.accessory.manufacturer} ${state.accessory.model})..."
            is UsbTransportState.WaitingForPermission ->
                "Awaiting USB AOA permission for ${state.accessory.model}"
            is UsbTransportState.Error ->
                state.reason
            UsbTransportState.Disconnected ->
                "JETTA Connect — ожидание USB-подключения к ГУ Jetta VS7"
        }

        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_usb_notification)
            .setContentTitle(getString(R.string.notif_title_active))
            .setContentText(statusText)
            .setContentIntent(contentPendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                getString(R.string.notif_Action_stop),
                stopPendingIntent
            )
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notif_channel_desc)
                setShowBadge(false)
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    private fun extractAccessory(intent: Intent): UsbAccessory? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY)
        }
    }

    companion object {
        private const val TAG = "BridgeForegroundService"
        const val NOTIFICATION_CHANNEL_ID = "carlife_usb_aoa_bridge_channel"
        const val NOTIFICATION_ID = 2601

        const val ACTION_ATTACH_ACCESSORY = "com.example.core.usb.action.ATTACH_ACCESSORY"
        const val ACTION_SCAN_AND_CONNECT = "com.example.core.usb.action.SCAN_AND_CONNECT"
        const val ACTION_GRANT_MEDIA_PROJECTION = "com.example.core.usb.action.GRANT_MEDIA_PROJECTION"
        const val ACTION_SET_VIDEO_CONFIG = "com.example.core.usb.action.SET_VIDEO_CONFIG"
        const val ACTION_START_PROJECTION = "com.example.core.usb.action.START_PROJECTION"
        const val ACTION_STOP_PROJECTION = "com.example.core.usb.action.STOP_PROJECTION"
        const val ACTION_INJECT_TEST_TOUCH = "com.example.core.usb.action.INJECT_TEST_TOUCH"
        const val ACTION_SEND_VERSION_MATCH = "com.example.core.usb.action.SEND_VERSION_MATCH"
        const val ACTION_SEND_VIDEO_HEARTBEAT = "com.example.core.usb.action.SEND_VIDEO_HEARTBEAT"
        const val ACTION_TOGGLE_VIDEO_HEADER_MODE = "com.example.core.usb.action.TOGGLE_VIDEO_HEADER_MODE"
        const val ACTION_SET_APP_MODE = "com.example.core.usb.action.SET_APP_MODE"
        const val ACTION_SET_LOG_PACKETS_IN_UI = "com.example.core.usb.action.SET_LOG_PACKETS_IN_UI"
        const val ACTION_SET_MUTE_PHONE_SPEAKER = "com.example.core.usb.action.SET_MUTE_PHONE_SPEAKER"
        const val ACTION_SET_VIDEO_SOURCE_MODE = "com.example.core.usb.action.SET_VIDEO_SOURCE_MODE"
        const val ACTION_SET_APP_LAUNCH_MODE = "com.example.core.usb.action.SET_APP_LAUNCH_MODE"
        const val ACTION_SET_HANDSHAKE_PROFILE = "com.example.core.usb.action.SET_HANDSHAKE_PROFILE"
        const val ACTION_START_AUTO_TEST = "com.example.core.usb.action.START_AUTO_TEST"
        const val ACTION_STOP_AUTO_TEST = "com.example.core.usb.action.STOP_AUTO_TEST"
        const val ACTION_START_AUDIO_CAPTURE = "com.example.core.usb.action.START_AUDIO_CAPTURE"
        const val ACTION_STOP_AUDIO_CAPTURE = "com.example.core.usb.action.STOP_AUDIO_CAPTURE"
        const val ACTION_UPDATE_SCREEN_KEEP_ALIVE = "com.example.core.usb.action.UPDATE_SCREEN_KEEP_ALIVE"
        const val ACTION_RETURN_TO_COCKPIT = "com.example.core.usb.action.RETURN_TO_COCKPIT"
        const val ACTION_DISCONNECT_STOP = "com.example.core.usb.action.DISCONNECT_STOP"
        const val ACTION_SYSTEM_USB_STATE = "android.hardware.usb.action.USB_STATE"
        const val HARD_KEY_DEBOUNCE_MS = 250L
        const val USB_RECONNECT_POLL_INTERVAL_MS = 650L
        const val AUTO_RECONNECT_THROTTLE_MS = 1_200L

        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        const val EXTRA_AUTO_HU_RESOLUTION = "extra_auto_hu_resolution"
        const val EXTRA_WIDTH = "extra_width"
        const val EXTRA_HEIGHT = "extra_height"
        const val EXTRA_FPS = "extra_fps"
        const val EXTRA_BITRATE = "extra_bitrate"
        const val EXTRA_TOUCH_X = "extra_touch_x"
        const val EXTRA_TOUCH_Y = "extra_touch_y"
        const val EXTRA_USE_NESTED_VIDEO_HEADER = "extra_use_nested_video_header"
        const val EXTRA_APP_MODE = "extra_app_mode"
        const val EXTRA_LOG_PACKETS_IN_UI = "extra_log_packets_in_ui"
        const val EXTRA_MUTE_PHONE_SPEAKER = "extra_mute_phone_speaker"
        const val EXTRA_VIDEO_SOURCE_MODE = "extra_video_source_mode"
        const val EXTRA_APP_LAUNCH_MODE = "extra_app_launch_mode"
        const val EXTRA_HANDSHAKE_PROFILE_ID = "extra_handshake_profile_id"

        const val AUTO_TEST_STEP_TIMEOUT_MS = 1_500L
        const val AUTO_TEST_STEP_POLL_MS = 50L
        const val AUTO_TEST_STEP_POLL_COUNT = (AUTO_TEST_STEP_TIMEOUT_MS / AUTO_TEST_STEP_POLL_MS).toInt()

        val AUTO_TEST_PROFILES: List<AutoTestProfile> = listOf(
            AutoTestProfile(
                stepNumber = 1,
                label = "1280×720 • 2.0 Мбит/с • CBR 30fps • 160 dpi • AOA 20B (0x00020001) + Audio Init (0x0003/0x0004)",
                width = 1280,
                height = 720,
                bitrateBps = 2_000_000,
                useNestedVideoHeader = true,
                forceAudioMultiplexerInit = true
            )
        )

        fun startDefaultProjection(context: Context) {
            val savedAuto = VideoResolutionPreferences.isAutoHuResolution(context)
            val width = if (savedAuto) 1280 else VideoResolutionPreferences.loadManualWidth(context)
            val height = if (savedAuto) 720 else VideoResolutionPreferences.loadManualHeight(context)
            val bitrateBps = VideoResolutionPreferences.loadBitrateBps(context)
            val intent = Intent(context, BridgeForegroundService::class.java).apply {
                action = ACTION_START_PROJECTION
                putExtra(EXTRA_WIDTH, width)
                putExtra(EXTRA_HEIGHT, height)
                putExtra(EXTRA_FPS, 30)
                putExtra(EXTRA_BITRATE, bitrateBps)
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }.onFailure { e ->
                Log.w(TAG, "startDefaultProjection skipped: ${e.message}")
            }
        }

        fun grantMediaProjection(context: Context, resultCode: Int, resultData: Intent) {
            MediaProjectionTokenStore.saveToken(resultCode, resultData)
            val currentState = BridgeTelemetryBus.runtimeState.value
            val intent = Intent(context, BridgeForegroundService::class.java).apply {
                action = ACTION_GRANT_MEDIA_PROJECTION
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, resultData)
                putExtra(EXTRA_WIDTH, currentState.configuredWidth)
                putExtra(EXTRA_HEIGHT, currentState.configuredHeight)
                putExtra(EXTRA_BITRATE, currentState.configuredBitrateBps)
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }.onFailure { e ->
                Log.w(TAG, "grantMediaProjection service start failed: ${e.message}")
            }
        }

        fun startWithAccessory(context: Context, accessory: UsbAccessory?) {
            val intent = Intent(context, BridgeForegroundService::class.java).apply {
                action = if (accessory != null) ACTION_ATTACH_ACCESSORY else ACTION_SCAN_AND_CONNECT
                if (accessory != null) {
                    putExtra(UsbManager.EXTRA_ACCESSORY, accessory)
                }
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }.onFailure { e ->
                Log.w(TAG, "startWithAccessory skipped: ${e.message}")
            }
        }
    }
}
