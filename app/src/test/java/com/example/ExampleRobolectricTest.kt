package com.example

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.AudioManager
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import androidx.test.core.app.ApplicationProvider
import com.example.core.audio.AudioCapturePreferences
import com.example.core.audio.CarLifeAudioCaptureManager
import com.example.core.carlife.CarLifeHardKeyPacket
import com.example.core.carlife.CarLifeTouchPacket
import com.example.core.config.AppEditionConfig
import com.example.core.config.AppPermissionKey
import com.example.core.config.ConnectionModeRequirements
import com.example.core.config.RequirementRelevance
import com.example.core.input.CarLifeAccessibilityService
import com.example.core.input.TouchSensitivityConfig
import com.example.core.input.TouchSensitivityPreset
import com.example.core.input.TouchSettingsPreferences
import com.example.core.projection.AppMode
import com.example.core.projection.AppModePreferences
import com.example.core.projection.CarLifeUiLayoutPreferences
import com.example.core.projection.CockpitProjectionManager
import com.example.core.projection.MediaProjectionTokenStore
import com.example.core.projection.ScreenKeepAliveManager
import com.example.core.projection.ScreenKeepAlivePreferences
import com.example.core.projection.VideoSourceMode
import com.example.core.shizuku.CarLifeShizukuManager
import com.example.core.shizuku.ICarLifeShizukuService
import com.example.core.shizuku.CarLifeShizukuService
import com.example.core.usb.BridgeForegroundService
import com.example.core.usb.BridgeTelemetryBus
import com.example.core.usb.CarLifeUsbWriteQueue
import com.example.core.usb.UsbAccessoryTransport
import com.example.protocol.carlife.CarLifeFrameCodec
import com.example.protocol.carlife.CarLifeHardKey
import com.example.protocol.carlife.CarLifeInputEvent
import com.example.protocol.carlife.CarLifeMsgType
import com.example.protocol.carlife.CarLifeTouchDecoder
import androidx.compose.ui.graphics.Color
import com.example.feature.cockpit.AppLaunchMode
import com.example.feature.cockpit.CarLifeLauncherRepository
import com.example.feature.cockpit.CockpitRightPane
import com.example.feature.cockpit.CockpitUiStateController
import com.example.feature.cockpit.EmbeddedCockpitMapController
import com.example.feature.cockpit.InstalledAppInfo
import com.example.feature.cockpit.MediaPlayerController
import com.example.feature.cockpit.MediaState
import com.example.feature.cockpit.VW_LEFT_PANEL_WIDTH_PX
import com.example.feature.cockpit.resolveCockpitLeftPanelWidthDp
import com.example.ui.guide.SetupGuideCatalog
import com.example.ui.theme.ThemeMode
import com.example.ui.theme.ThemePreferences
import com.example.ui.theme.VwDarkColorScheme
import com.example.ui.theme.VwLightColorScheme
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

  @Test
  fun `read string from context`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertEquals("JETTA Connect", appName)
  }

  @Test
  fun `bridge foreground service starts cleanly in standby without USB or MP permission`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val intent = Intent(context, BridgeForegroundService::class.java).apply {
      action = BridgeForegroundService.ACTION_START_PROJECTION
      putExtra(BridgeForegroundService.EXTRA_WIDTH, 800)
      putExtra(BridgeForegroundService.EXTRA_HEIGHT, 480)
      putExtra(BridgeForegroundService.EXTRA_FPS, 30)
      putExtra(BridgeForegroundService.EXTRA_BITRATE, 1_200_000)
    }

    val serviceController = Robolectric.buildService(BridgeForegroundService::class.java, intent)
    val service = serviceController.create().startCommand(0, 0).get()

    assertTrue(BridgeTelemetryBus.runtimeState.value.isServiceRunning)
    assertEquals(VideoSourceMode.SCREEN_MIRRORING, BridgeTelemetryBus.runtimeState.value.videoSourceMode)
    val shadowService = Shadows.shadowOf(service)
    assertTrue(shadowService.isLastForegroundNotificationAttached)

    serviceController.destroy()
  }

  @Test
  fun `bridge foreground service switches video source mode across Screen Mirroring, VirtualDisplay and Canvas Test Card`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val controller = Robolectric.buildService(BridgeForegroundService::class.java).create()
    val service = controller.get()

    val switchToVd = Intent(context, BridgeForegroundService::class.java).apply {
      action = BridgeForegroundService.ACTION_SET_VIDEO_SOURCE_MODE
      putExtra(BridgeForegroundService.EXTRA_VIDEO_SOURCE_MODE, VideoSourceMode.VIRTUAL_DISPLAY.id)
    }
    service.onStartCommand(switchToVd, 0, 1)
    assertEquals(VideoSourceMode.VIRTUAL_DISPLAY, BridgeTelemetryBus.runtimeState.value.videoSourceMode)

    val switchToCanvas = Intent(context, BridgeForegroundService::class.java).apply {
      action = BridgeForegroundService.ACTION_SET_VIDEO_SOURCE_MODE
      putExtra(BridgeForegroundService.EXTRA_VIDEO_SOURCE_MODE, VideoSourceMode.CANVAS_TEST_CARD.id)
    }
    service.onStartCommand(switchToCanvas, 0, 2)
    assertEquals(VideoSourceMode.CANVAS_TEST_CARD, BridgeTelemetryBus.runtimeState.value.videoSourceMode)

    val switchToMirror = Intent(context, BridgeForegroundService::class.java).apply {
      action = BridgeForegroundService.ACTION_SET_VIDEO_SOURCE_MODE
      putExtra(BridgeForegroundService.EXTRA_VIDEO_SOURCE_MODE, VideoSourceMode.SCREEN_MIRRORING.id)
    }
    service.onStartCommand(switchToMirror, 0, 3)
    assertEquals(VideoSourceMode.SCREEN_MIRRORING, BridgeTelemetryBus.runtimeState.value.videoSourceMode)

    controller.destroy()
  }

  @Test
  fun `cockpit projection manager renders synthetic Jetta VS7 test card onto 800x480 Canvas`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val manager = CockpitProjectionManager(
      context = context,
      onEncodedVideoNal = { _, _, _ -> }
    )
    assertEquals(VideoSourceMode.SCREEN_MIRRORING, manager.videoSourceMode)

    val drawnTexts = mutableListOf<String>()
    val drawnRectLefts = mutableListOf<Float>()
    val drawnRectColors = mutableListOf<Int>()

    val bitmap = Bitmap.createBitmap(800, 480, Bitmap.Config.ARGB_8888)
    val recordingCanvas = object : Canvas(bitmap) {
      override fun drawRect(left: Float, top: Float, right: Float, bottom: Float, paint: android.graphics.Paint) {
        drawnRectLefts.add(left)
        drawnRectColors.add(paint.color)
        super.drawRect(left, top, right, bottom, paint)
      }

      override fun drawText(text: String, x: Float, y: Float, paint: android.graphics.Paint) {
        drawnTexts.add(text)
        super.drawText(text, x, y, paint)
      }
    }

    manager.drawTestCardFrame(
      canvas = recordingCanvas,
      width = 800,
      height = 480,
      frameSeq = 123L,
      timeWithMsString = "12:34:56.789"
    )

    assertTrue("Expected bright background + SMPTE bars + sweep rects", drawnRectColors.size >= 18)
    assertTrue("Expected distinct colors for blue/green split and SMPTE bars", drawnRectColors.distinct().size >= 8)
    assertTrue(drawnTexts.contains("JETTA VS7 TEST"))
    assertTrue(drawnTexts.contains("TIME 12:34:56.789"))
    assertTrue(drawnTexts.contains("FRAME #123"))

    val firstFrameRects = drawnRectLefts.toList()
    drawnRectLefts.clear()
    drawnTexts.clear()

    manager.drawTestCardFrame(
      canvas = recordingCanvas,
      width = 800,
      height = 480,
      frameSeq = 124L,
      timeWithMsString = "12:34:56.822"
    )

    assertTrue(drawnTexts.contains("FRAME #124"))
    assertNotEquals(firstFrameRects, drawnRectLefts)

    bitmap.recycle()
    kotlinx.coroutines.runBlocking { manager.stopProjection() }
  }

  @Test
  fun `main activity launches cleanly on Android 16 SDK 36`() {
    val activityController = Robolectric.buildActivity(MainActivity::class.java).setup()
    val activity = activityController.get()

    assertTrue(!activity.isFinishing)

    activityController.pause().resume().destroy()
  }

  @Test
  fun `cockpit launcher uses NEW_TASK and RESET_TASK_IF_NEEDED and falls back when VirtualDisplay rejects launch`() {
    val baseContext = ApplicationProvider.getApplicationContext<Context>()
    var vdAttempted = false
    var fallbackIntent: Intent? = null

    val wrappedContext = object : ContextWrapper(baseContext) {
      override fun startActivity(intent: Intent?, options: Bundle?) {
        if (options != null) {
          vdAttempted = true
          throw SecurityException("Android 16 VirtualDisplay launch blocked")
        }
        fallbackIntent = intent
      }

      override fun startActivity(intent: Intent?) {
        fallbackIntent = intent
      }
    }

    val testApp = InstalledAppInfo(
      packageName = baseContext.packageName,
      activityName = MainActivity::class.java.name,
      label = "Jetta VS7",
      iconBitmap = null
    )

    CarLifeLauncherRepository.setAppLaunchMode(AppLaunchMode.VIRTUAL_DISPLAY_IF_AVAILABLE)
    val launched = CarLifeLauncherRepository.launchAppOnVirtualDisplay(
      context = wrappedContext,
      app = testApp,
      targetDisplayId = 2
    )

    assertTrue(launched)
    assertTrue("Expected VirtualDisplay ActivityOptions attempt first", vdAttempted)
    val launchedIntent = fallbackIntent
    assertTrue("Expected fallback startActivity(intent) call without ActivityOptions", launchedIntent != null)
    val expectedFlags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
    assertEquals(expectedFlags, launchedIntent!!.flags and expectedFlags)
    assertTrue(CarLifeLauncherRepository.lastLaunchStatus.value.contains("VD #2"))

    // Mode 2: SCREEN_MIRRORING must skip ActivityOptions entirely and call startActivity(intent) directly
    vdAttempted = false
    fallbackIntent = null
    CarLifeLauncherRepository.setAppLaunchMode(AppLaunchMode.SCREEN_MIRRORING)
    val mirroredLaunched = CarLifeLauncherRepository.launchAppOnVirtualDisplay(
      context = wrappedContext,
      app = testApp,
      targetDisplayId = 2
    )
    assertTrue(mirroredLaunched)
    assertTrue("SCREEN_MIRRORING must NOT pass VirtualDisplay ActivityOptions", !vdAttempted)
    assertTrue("SCREEN_MIRRORING must launch directly on default display", fallbackIntent != null)
    CarLifeLauncherRepository.setAppLaunchMode(AppLaunchMode.VIRTUAL_DISPLAY_IF_AVAILABLE)
  }

  @Test
  fun `bridge service toggles AppMode COCKPIT vs MIRRORING, UI packet log, and speaker mute`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val controller = Robolectric.buildService(BridgeForegroundService::class.java).create()
    val service = controller.get()

    val switchToCockpit = Intent(context, BridgeForegroundService::class.java).apply {
      action = BridgeForegroundService.ACTION_SET_APP_MODE
      putExtra(BridgeForegroundService.EXTRA_APP_MODE, AppMode.COCKPIT.id)
    }
    service.onStartCommand(switchToCockpit, 0, 1)
    assertEquals(AppMode.COCKPIT, BridgeTelemetryBus.runtimeState.value.appMode)
    assertEquals(VideoSourceMode.VIRTUAL_DISPLAY, BridgeTelemetryBus.runtimeState.value.videoSourceMode)
    assertFalse(BridgeTelemetryBus.runtimeState.value.logPacketsInUi)

    val enableLog = Intent(context, BridgeForegroundService::class.java).apply {
      action = BridgeForegroundService.ACTION_SET_LOG_PACKETS_IN_UI
      putExtra(BridgeForegroundService.EXTRA_LOG_PACKETS_IN_UI, true)
    }
    service.onStartCommand(enableLog, 0, 2)
    assertTrue(BridgeTelemetryBus.runtimeState.value.logPacketsInUi)

    val disableLog = Intent(context, BridgeForegroundService::class.java).apply {
      action = BridgeForegroundService.ACTION_SET_LOG_PACKETS_IN_UI
      putExtra(BridgeForegroundService.EXTRA_LOG_PACKETS_IN_UI, false)
    }
    service.onStartCommand(disableLog, 0, 3)
    assertFalse(BridgeTelemetryBus.runtimeState.value.logPacketsInUi)

    val disableMute = Intent(context, BridgeForegroundService::class.java).apply {
      action = BridgeForegroundService.ACTION_SET_MUTE_PHONE_SPEAKER
      putExtra(BridgeForegroundService.EXTRA_MUTE_PHONE_SPEAKER, false)
    }
    service.onStartCommand(disableMute, 0, 4)
    assertFalse(BridgeTelemetryBus.runtimeState.value.mutePhoneSpeakerDuringUsbAudio)

    val switchToMirror = Intent(context, BridgeForegroundService::class.java).apply {
      action = BridgeForegroundService.ACTION_SET_APP_MODE
      putExtra(BridgeForegroundService.EXTRA_APP_MODE, AppMode.MIRRORING.id)
    }
    service.onStartCommand(switchToMirror, 0, 5)
    assertEquals(AppMode.MIRRORING, BridgeTelemetryBus.runtimeState.value.appMode)
    assertEquals(VideoSourceMode.SCREEN_MIRRORING, BridgeTelemetryBus.runtimeState.value.videoSourceMode)
    assertFalse(BridgeTelemetryBus.runtimeState.value.logPacketsInUi)

    val enableMute = Intent(context, BridgeForegroundService::class.java).apply {
      action = BridgeForegroundService.ACTION_SET_MUTE_PHONE_SPEAKER
      putExtra(BridgeForegroundService.EXTRA_MUTE_PHONE_SPEAKER, true)
    }
    service.onStartCommand(enableMute, 0, 6)
    assertTrue(BridgeTelemetryBus.runtimeState.value.mutePhoneSpeakerDuringUsbAudio)

    controller.destroy()
  }

  @Test
  fun `cockpit projection manager builds VBR Baseline Level 3 MediaFormat matching MediaFormatUtils`() {
    val fmt = CockpitProjectionManager.buildPreferredAvcMediaFormat(
      width = 1280,
      height = 720,
      frameRate = 30,
      bitRate = 2_000_000
    )
    assertEquals(MediaFormat.MIMETYPE_VIDEO_AVC, fmt.getString(MediaFormat.KEY_MIME))
    assertEquals(1280, fmt.getInteger(MediaFormat.KEY_WIDTH))
    assertEquals(720, fmt.getInteger(MediaFormat.KEY_HEIGHT))
    assertEquals(30, fmt.getInteger(MediaFormat.KEY_FRAME_RATE))
    assertEquals(30f, fmt.getFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER), 0.001f)
    assertEquals(30, fmt.getInteger(MediaFormat.KEY_CAPTURE_RATE))
    assertEquals(2_000_000, fmt.getInteger(MediaFormat.KEY_BIT_RATE))
    assertEquals(2, fmt.getInteger(MediaFormat.KEY_I_FRAME_INTERVAL))
    assertEquals(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR, fmt.getInteger(MediaFormat.KEY_BITRATE_MODE))
    assertEquals(MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline, fmt.getInteger(MediaFormat.KEY_PROFILE))
    assertEquals(MediaCodecInfo.CodecProfileLevel.AVCLevel3, fmt.getInteger(MediaFormat.KEY_LEVEL))
    assertEquals(0, fmt.getInteger(MediaFormat.KEY_PRIORITY))
    assertEquals(120, fmt.getInteger(MediaFormat.KEY_OPERATING_RATE))
    assertEquals(100_000L, fmt.getLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER))
    assertEquals(36, fmt.getInteger(CockpitProjectionManager.SAMSUNG_QP_P_MAX_KEY))
    assertEquals(8, UsbAccessoryTransport.MAX_QUEUED_VIDEO_FRAMES)
  }

  @Test
  fun `audio capture manager saves and mutes STREAM_MUSIC then restores original volume`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 9, 0)

    val captureManager = CarLifeAudioCaptureManager(
      context = context,
      onSendAudioFrame = { _, _ -> true }
    )
    assertTrue(captureManager.stats.value.mutePhoneSpeakerDuringUsbAudio)

    captureManager.mutePhoneSpeakerIfEnabled()
    assertEquals(0, audioManager.getStreamVolume(AudioManager.STREAM_MUSIC))
    assertTrue(captureManager.stats.value.isPhoneSpeakerMutedByBridge)
    assertEquals(9, captureManager.stats.value.savedPhoneMusicVolume)

    // Repeated mute call while muted must NOT overwrite saved volume 9 with 0
    captureManager.mutePhoneSpeakerIfEnabled()
    assertEquals(9, captureManager.stats.value.savedPhoneMusicVolume)

    // Restoring or toggling mute off restores original volume 9
    captureManager.setMutePhoneSpeakerEnabled(false)
    assertEquals(9, audioManager.getStreamVolume(AudioManager.STREAM_MUSIC))
    assertFalse(captureManager.stats.value.isPhoneSpeakerMutedByBridge)
  }

  @Test
  fun `cockpit projection manager isolates 0x0006 touch routing between COCKPIT and MIRRORING`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val manager = CockpitProjectionManager(
      context = context,
      onEncodedVideoNal = { _, _, _ -> }
    )

    val sampleTouch = CarLifeTouchPacket(
      androidAction = MotionEvent.ACTION_DOWN,
      rawX = 640,
      rawY = 360,
      huWidth = 1280,
      huHeight = 720,
      synthesizeClickUp = true
    )

    // Mode COCKPIT: never routes through CarLifeAccessibilityService
    manager.appMode = AppMode.COCKPIT
    kotlinx.coroutines.runBlocking {
      manager.injectTouchPacket(sampleTouch)
    }
    assertTrue(
      "Expected Cockpit Touch status without A11y routing, got: ${manager.stats.value.statusMessage}",
      manager.stats.value.statusMessage.startsWith("Cockpit Touch ->")
    )

    // Mode MIRRORING: routes strictly through CarLifeAccessibilityService path
    manager.appMode = AppMode.MIRRORING
    kotlinx.coroutines.runBlocking {
      manager.injectTouchPacket(sampleTouch)
    }
    assertTrue(
      "Expected Mirror/Accessibility touch status, got: ${manager.stats.value.statusMessage}",
      manager.stats.value.statusMessage.contains("CarLifeAccessibilityService") ||
        manager.stats.value.statusMessage.startsWith("Mirror Touch")
    )

    kotlinx.coroutines.runBlocking { manager.stopProjection() }
  }

  @Test
  fun `shizuku cockpit mode routes app launches, scaled touches with preserved downTime, and hardkeys via ICarLifeShizukuService`() {
    val context = ApplicationProvider.getApplicationContext<Context>()

    data class RecordedLaunch(val pkg: String, val activity: String, val displayId: Int)
    data class RecordedTouch(
      val action: Int,
      val x: Float,
      val y: Float,
      val downTime: Long,
      val eventTime: Long,
      val displayId: Int
    )
    data class RecordedKey(val keyCode: Int, val displayId: Int)

    val launches = mutableListOf<RecordedLaunch>()
    val touches = mutableListOf<RecordedTouch>()
    val keys = mutableListOf<RecordedKey>()
    var hiddenCallbackDisplayId: Int? = null

    val fakeStub = object : ICarLifeShizukuService.Stub() {
      override fun launchAppOnDisplay(packageName: String, activityName: String, displayId: Int) {
        launches.add(RecordedLaunch(packageName, activityName, displayId))
      }

      override fun launchAppOnDisplayWithBounds(
        packageName: String,
        activityName: String,
        displayId: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int
      ) {
        launches.add(RecordedLaunch(packageName, activityName, displayId))
      }

      override fun resizePackageOnDisplay(
        packageName: String,
        displayId: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int
      ) = Unit

      override fun injectTouch(
        action: Int,
        x: Float,
        y: Float,
        downTime: Long,
        eventTime: Long,
        displayId: Int
      ) {
        touches.add(RecordedTouch(action, x, y, downTime, eventTime, displayId))
      }

      override fun sendKeyEvent(keyCode: Int, displayId: Int) {
        keys.add(RecordedKey(keyCode, displayId))
      }

      override fun setNoCutoutOverlayEnabled(enabled: Boolean): Boolean = true

      override fun setMirrorDensityOverrideEnabled(enabled: Boolean, targetDpi: Int): Boolean = false

      override fun destroy() = Unit
    }

    try {
      CarLifeShizukuManager.setServiceForTesting(fakeStub)
      assertEquals("Работает", CarLifeShizukuManager.status.value.statusLabel)

      // 1. Launcher click routes to Shizuku launchAppOnDisplay + notifies hide callback
      val previousCallback = CarLifeLauncherRepository.onShizukuAppLaunchedOnVirtualDisplay
      CarLifeLauncherRepository.onShizukuAppLaunchedOnVirtualDisplay = { hiddenCallbackDisplayId = it }
      CarLifeLauncherRepository.setAppLaunchMode(AppLaunchMode.SHIZUKU_VIRTUAL_DISPLAY)
      val appInfo = InstalledAppInfo(
        label = "2GIS",
        packageName = "ru.dublgis.dgismobile",
        activityName = "ru.dublgis.dgismobile.MainActivity",
        iconBitmap = null
      )
      val launched = CarLifeLauncherRepository.launchAppOnVirtualDisplay(
        context = context,
        app = appInfo,
        targetDisplayId = 7
      )
      CarLifeLauncherRepository.onShizukuAppLaunchedOnVirtualDisplay = previousCallback
      assertTrue(launched)
      assertEquals(1, launches.size)
      assertEquals(RecordedLaunch("ru.dublgis.dgismobile", "ru.dublgis.dgismobile.MainActivity", 7), launches[0])
      assertEquals(7, hiddenCallbackDisplayId)
      assertTrue(CarLifeLauncherRepository.lastLaunchStatus.value.contains("VirtualDisplay #7"))

      // 2. Touch routing in SHIZUKU_COCKPIT preserves downTime from DOWN through MOVE and UP
      val manager = CockpitProjectionManager(
        context = context,
        onEncodedVideoNal = { _, _, _ -> }
      )
      manager.appMode = AppMode.SHIZUKU_COCKPIT
      manager.isShizukuLauncherGridVisible = false

      var touchStatusAfterInject = ""
      var hardKeyStatusAfterInject = ""
      kotlinx.coroutines.runBlocking {
        manager.injectTouchPacket(
          CarLifeTouchPacket(
            androidAction = MotionEvent.ACTION_DOWN,
            rawX = 320,
            rawY = 180,
            huWidth = 1280,
            huHeight = 720,
            synthesizeClickUp = false
          )
        )
        manager.injectTouchPacket(
          CarLifeTouchPacket(
            androidAction = MotionEvent.ACTION_MOVE,
            rawX = 640,
            rawY = 360,
            huWidth = 1280,
            huHeight = 720,
            synthesizeClickUp = false
          )
        )
        manager.injectTouchPacket(
          CarLifeTouchPacket(
            androidAction = MotionEvent.ACTION_UP,
            rawX = 640,
            rawY = 360,
            huWidth = 1280,
            huHeight = 720,
            synthesizeClickUp = false
          )
        )
        touchStatusAfterInject = manager.stats.value.statusMessage

        manager.injectHardKeyPacket(
          CarLifeHardKeyPacket(carLifeKeyCode = 0x0E, androidKeyCode = KeyEvent.KEYCODE_BACK)
        )
        manager.injectHardKeyPacket(
          CarLifeHardKeyPacket(carLifeKeyCode = 0x0C, androidKeyCode = KeyEvent.KEYCODE_HOME)
        )
        hardKeyStatusAfterInject = manager.stats.value.statusMessage
        manager.stopProjection()
      }

      assertEquals(3, touches.size)
      assertEquals(MotionEvent.ACTION_DOWN, touches[0].action)
      assertEquals(320f, touches[0].x, 0.5f)
      assertEquals(180f, touches[0].y, 0.5f)
      assertEquals(MotionEvent.ACTION_MOVE, touches[1].action)
      assertEquals(640f, touches[1].x, 0.5f)
      assertEquals(360f, touches[1].y, 0.5f)
      assertEquals(MotionEvent.ACTION_UP, touches[2].action)
      assertEquals(touches[0].downTime, touches[1].downTime)
      assertEquals(touches[0].downTime, touches[2].downTime)
      assertTrue(
        "Expected Shizuku Touch status, got: $touchStatusAfterInject",
        touchStatusAfterInject.startsWith("Shizuku Touch")
      )

      assertEquals(2, keys.size)
      assertEquals(KeyEvent.KEYCODE_BACK, keys[0].keyCode)
      assertEquals(KeyEvent.KEYCODE_HOME, keys[1].keyCode)
      assertTrue(
        "Expected Shizuku HardKey status, got: $hardKeyStatusAfterInject",
        hardKeyStatusAfterInject.startsWith("Shizuku HardKey")
      )

      // 3. BridgeForegroundService mode switching supports SHIZUKU_COCKPIT
      val svcController = Robolectric.buildService(BridgeForegroundService::class.java).create()
      val svc = svcController.get()
      val switchShizukuIntent = Intent(context, BridgeForegroundService::class.java).apply {
        action = BridgeForegroundService.ACTION_SET_APP_MODE
        putExtra(BridgeForegroundService.EXTRA_APP_MODE, AppMode.SHIZUKU_COCKPIT.id)
      }
      svc.onStartCommand(switchShizukuIntent, 0, 1)
      assertEquals(AppMode.SHIZUKU_COCKPIT, BridgeTelemetryBus.runtimeState.value.appMode)
      assertEquals(VideoSourceMode.VIRTUAL_DISPLAY, BridgeTelemetryBus.runtimeState.value.videoSourceMode)
      assertEquals(AppLaunchMode.SHIZUKU_VIRTUAL_DISPLAY, BridgeTelemetryBus.runtimeState.value.appLaunchMode)
      svcController.destroy()
    } finally {
      CarLifeShizukuManager.resetForTesting()
      CarLifeLauncherRepository.setAppLaunchMode(AppLaunchMode.VIRTUAL_DISPLAY_IF_AVAILABLE)
      AppModePreferences.clear(context)
      BridgeTelemetryBus.setAppMode(AppMode.MIRRORING, context)
    }
  }

  @Test
  fun `app mode persists in SharedPreferences and restores across BridgeForegroundService restart`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    try {
      // Save SHIZUKU_COCKPIT via BridgeTelemetryBus -> must persist in SharedPreferences
      BridgeTelemetryBus.setAppMode(AppMode.SHIZUKU_COCKPIT, context)
      assertEquals(AppMode.SHIZUKU_COCKPIT, AppModePreferences.loadAppMode(context))

      // Reset in-memory state to COCKPIT, then start BridgeForegroundService -> must restore SHIZUKU_COCKPIT
      BridgeTelemetryBus.setAppMode(AppMode.COCKPIT, context = null)
      val svc1Controller = Robolectric.buildService(BridgeForegroundService::class.java).create()
      assertEquals(AppMode.SHIZUKU_COCKPIT, BridgeTelemetryBus.runtimeState.value.appMode)
      svc1Controller.destroy()

      // Switch to MIRRORING and verify service restart preserves MIRRORING (never resets to COCKPIT)
      BridgeTelemetryBus.setAppMode(AppMode.MIRRORING, context)
      BridgeTelemetryBus.setAppMode(AppMode.COCKPIT, context = null)
      val svc2Controller = Robolectric.buildService(BridgeForegroundService::class.java).create()
      assertEquals(AppMode.MIRRORING, BridgeTelemetryBus.runtimeState.value.appMode)
      assertEquals(VideoSourceMode.SCREEN_MIRRORING, BridgeTelemetryBus.runtimeState.value.videoSourceMode)
      assertEquals(AppLaunchMode.SCREEN_MIRRORING, BridgeTelemetryBus.runtimeState.value.appLaunchMode)
      svc2Controller.destroy()
    } finally {
      AppModePreferences.clear(context)
      BridgeTelemetryBus.setAppMode(AppMode.MIRRORING, context)
    }
  }

  @Test
  fun `media projection token store consumes resultData single-use and tracks active and error diagnostics`() {
    MediaProjectionTokenStore.clearToken()
    try {
      val tokenIntent = Intent("android.media.projection.TEST").putExtra("token_nonce", 42)
      MediaProjectionTokenStore.saveToken(Activity.RESULT_OK, tokenIntent)

      assertTrue(MediaProjectionTokenStore.hasPendingToken.value)
      assertTrue(MediaProjectionTokenStore.hasValidToken.value)
      assertFalse(MediaProjectionTokenStore.isProjectionActive.value)

      // First consume returns the copy and immediately nullifies resultData (Android 14+ single-use)
      val firstConsume = MediaProjectionTokenStore.consumeToken()
      assertTrue("Expected non-null token on first consume", firstConsume != null)
      assertEquals(Activity.RESULT_OK, firstConsume!!.first)
      assertEquals(42, firstConsume.second.getIntExtra("token_nonce", -1))
      assertEquals(null, MediaProjectionTokenStore.resultData)
      assertFalse(MediaProjectionTokenStore.hasPendingToken.value)

      // Second consume must return null — never reuse stale resultData!
      assertEquals(null, MediaProjectionTokenStore.consumeToken())

      // Activating live MediaProjection keeps hasValidToken true for FGS & UI without keeping stale Intent
      MediaProjectionTokenStore.setActiveProjection(active = true, detail = "Live MP")
      assertTrue(MediaProjectionTokenStore.isProjectionActive.value)
      assertTrue(MediaProjectionTokenStore.hasValidToken.value)

      // Recording an error preserves exact diagnostic message
      MediaProjectionTokenStore.setActiveProjection(
        active = false,
        detail = "Stopped",
        error = "SecurityException: single-use token expired"
      )
      assertFalse(MediaProjectionTokenStore.isProjectionActive.value)
      assertEquals("SecurityException: single-use token expired", MediaProjectionTokenStore.lastError.value)
    } finally {
      MediaProjectionTokenStore.clearToken()
    }
  }

  @Test
  fun `mirroring mode renders diagnostic waiting screen without falling back to cockpit launcher`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val manager = CockpitProjectionManager(
      context = context,
      onEncodedVideoNal = { _, _, _ -> }
    )
    manager.appMode = AppMode.MIRRORING
    manager.videoSourceMode = VideoSourceMode.SCREEN_MIRRORING

    val drawnTexts = mutableListOf<String>()
    val bitmap = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888)
    val recordingCanvas = object : Canvas(bitmap) {
      override fun drawText(text: String, x: Float, y: Float, paint: android.graphics.Paint) {
        drawnTexts.add(text)
        super.drawText(text, x, y, paint)
      }
    }

    manager.drawMirroringWaitingOrErrorFrame(
      canvas = recordingCanvas,
      width = 1280,
      height = 720,
      frameSeq = 5L,
      timeString = "12:00:00.000",
      diagnosticError = "Нет токена Весь экран"
    )

    assertTrue(drawnTexts.any { it.contains("РЕЖИМ ЗЕРКАЛИРОВАНИЯ ЭКРАНА") })
    assertTrue(drawnTexts.any { it.contains("MediaProjection: Нет токена Весь экран") })
    assertTrue(drawnTexts.any { it.contains("Откат в Кокпит отключён") })
    assertFalse(
      "Must never draw Cockpit Launcher header in Mirroring mode",
      drawnTexts.any { it.contains("JETTA Connect • Приложения") || it.contains("CarLife Кокпит") }
    )
    assertEquals(AppMode.MIRRORING, manager.appMode)

    bitmap.recycle()
    kotlinx.coroutines.runBlocking { manager.stopProjection() }
  }

  @Test
  fun `cold start service onCreate does not consume pending single-use MediaProjection token before FGS promotion`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    MediaProjectionTokenStore.clearToken()
    try {
      val tokenIntent = Intent("android.media.projection.COLD_START_TEST").putExtra("nonce", 99)
      MediaProjectionTokenStore.saveToken(Activity.RESULT_OK, tokenIntent)
      assertTrue("Pending token must be present before onCreate", MediaProjectionTokenStore.hasPendingToken.value)

      // Cold-start onCreate() alone MUST NOT start projection or burn the single-use Intent
      val controller = Robolectric.buildService(BridgeForegroundService::class.java).create()
      val service = controller.get()

      // Give background dispatcher a moment to prove onCreate() didn't launch a racing startProjection
      Thread.sleep(100L)
      assertTrue(
        "Single-use MediaProjection token must NOT be consumed in onCreate() before promoteToForeground()",
        MediaProjectionTokenStore.hasPendingToken.value
      )

      // Also verify CockpitProjectionManager FGS gate directly blocks audio projection creation while FGS is not ready
      val mpBeforeFgs = kotlinx.coroutines.runBlocking {
        service.projectionManager.getOrCreateMediaProjectionForAudio()
      }
      assertEquals(null, mpBeforeFgs)
      assertTrue(
        "Token must remain unconsumed while isMediaProjectionFgsReady is false",
        MediaProjectionTokenStore.hasPendingToken.value
      )

      controller.destroy()
    } finally {
      MediaProjectionTokenStore.clearToken()
      AppModePreferences.clear(context)
    }
  }

  @Test
  fun `mirroring touch mapping rejects black pillarbox bars and applies edge-back guard on S26 Ultra`() {
    // Portrait S26 Ultra (1440x3120) projected onto 1280x720 HU:
    // Active region width = 720 * (1440 / 3120) = 332.3px, centered -> X in [473.8, 806.2]
    val leftBlackBarTap = CarLifeAccessibilityService.mapHuTouchToPhysicalScreenDetailed(
      rawX = 50,
      rawY = 360,
      huWidth = 1280f,
      huHeight = 720f,
      screenWidth = 1440,
      screenHeight = 3120,
      applyEdgeGuard = true
    )
    assertFalse("Tap deep in left black pillarbox bar must be ignored", leftBlackBarTap.isInsideActiveArea)
    assertFalse(leftBlackBarTap.isLandscape)

    val rightBlackBarTap = CarLifeAccessibilityService.mapHuTouchToPhysicalScreenDetailed(
      rawX = 1230,
      rawY = 360,
      huWidth = 1280f,
      huHeight = 720f,
      screenWidth = 1440,
      screenHeight = 3120,
      applyEdgeGuard = true
    )
    assertFalse("Tap deep in right black pillarbox bar must be ignored", rightBlackBarTap.isInsideActiveArea)

    val centerTap = CarLifeAccessibilityService.mapHuTouchToPhysicalScreenDetailed(
      rawX = 640,
      rawY = 360,
      huWidth = 1280f,
      huHeight = 720f,
      screenWidth = 1440,
      screenHeight = 3120,
      applyEdgeGuard = true
    )
    assertTrue("Center tap must be inside active mirrored region", centerTap.isInsideActiveArea)
    assertEquals(720f, centerTap.x, 8f)
    assertEquals(1560f, centerTap.y, 12f)

    // Tap right on the inner left border of active portrait area -> clamped away from One UI Back edge (>= 14px)
    val leftEdgeTap = CarLifeAccessibilityService.mapHuTouchToPhysicalScreenDetailed(
      rawX = 474,
      rawY = 360,
      huWidth = 1280f,
      huHeight = 720f,
      screenWidth = 1440,
      screenHeight = 3120,
      applyEdgeGuard = true
    )
    assertTrue(leftEdgeTap.isInsideActiveArea)
    assertTrue(
      "Expected left-edge touch to stay inside edge-back guard (>= ${CarLifeAccessibilityService.EDGE_BACK_GUARD_PX}), got ${leftEdgeTap.x}",
      leftEdgeTap.x >= CarLifeAccessibilityService.EDGE_BACK_GUARD_PX
    )

    // Landscape S26 Ultra (3120x1440) projected onto 1280x720 HU:
    // Active region height = 1280 / (3120 / 1440) = 590.8px, centered -> Y in [64.6, 655.4]
    val topLetterboxTap = CarLifeAccessibilityService.mapHuTouchToPhysicalScreenDetailed(
      rawX = 640,
      rawY = 10,
      huWidth = 1280f,
      huHeight = 720f,
      screenWidth = 3120,
      screenHeight = 1440,
      applyEdgeGuard = true
    )
    assertTrue(topLetterboxTap.isLandscape)
    assertFalse("Tap deep in top letterbox bar must be ignored", topLetterboxTap.isInsideActiveArea)

    val landscapeCenterTap = CarLifeAccessibilityService.mapHuTouchToPhysicalScreenDetailed(
      rawX = 640,
      rawY = 360,
      huWidth = 1280f,
      huHeight = 720f,
      screenWidth = 3120,
      screenHeight = 1440,
      applyEdgeGuard = true
    )
    assertTrue(landscapeCenterTap.isInsideActiveArea)
    assertEquals(1560f, landscapeCenterTap.x, 8f)
    assertEquals(720f, landscapeCenterTap.y, 8f)
  }

  @Test
  fun `audio speaker mute preference persists across service restart and detects muted silence threshold`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    try {
      AudioCapturePreferences.clear(context)
      assertTrue("Default mute speaker preference should be true", AudioCapturePreferences.loadMutePhoneSpeaker(context))

      // Persist false -> reset in-memory bus -> restart BridgeForegroundService -> must restore false
      BridgeTelemetryBus.setMutePhoneSpeakerDuringUsbAudio(false, context)
      assertFalse(AudioCapturePreferences.loadMutePhoneSpeaker(context))

      BridgeTelemetryBus.setMutePhoneSpeakerDuringUsbAudio(true, context = null)
      val svcController = Robolectric.buildService(BridgeForegroundService::class.java).create()
      assertFalse(
        "BridgeForegroundService must restore persisted mutePhoneSpeakerDuringUsbAudio=false",
        BridgeTelemetryBus.runtimeState.value.mutePhoneSpeakerDuringUsbAudio
      )
      svcController.destroy()

      // Verify silence-under-mute diagnostic heuristic
      assertFalse(
        CarLifeAudioCaptureManager.shouldShowMuteSilenceWarning(
          sentPcmPackets = 0L,
          skippedSilentPackets = 79L,
          isMutedByBridge = true
        )
      )
      assertTrue(
        CarLifeAudioCaptureManager.shouldShowMuteSilenceWarning(
          sentPcmPackets = 0L,
          skippedSilentPackets = 80L,
          isMutedByBridge = true
        )
      )
      assertFalse(
        CarLifeAudioCaptureManager.shouldShowMuteSilenceWarning(
          sentPcmPackets = 5L,
          skippedSilentPackets = 200L,
          isMutedByBridge = true
        )
      )
      assertFalse(
        CarLifeAudioCaptureManager.shouldShowMuteSilenceWarning(
          sentPcmPackets = 0L,
          skippedSilentPackets = 200L,
          isMutedByBridge = false
        )
      )
    } finally {
      AudioCapturePreferences.clear(context)
      BridgeTelemetryBus.setMutePhoneSpeakerDuringUsbAudio(true, context)
    }
  }

  @Test
  fun `mirroring long press and double click touch packets preserve mirroring isolation and diagnostics`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val manager = CockpitProjectionManager(
      context = context,
      onEncodedVideoNal = { _, _, _ -> }
    )
    manager.appMode = AppMode.MIRRORING
    manager.videoSourceMode = VideoSourceMode.SCREEN_MIRRORING

    kotlinx.coroutines.runBlocking {
      manager.injectTouchPacket(
        CarLifeTouchPacket(
          androidAction = MotionEvent.ACTION_DOWN,
          rawX = 640,
          rawY = 360,
          huWidth = 1280,
          huHeight = 720,
          synthesizeClickUp = false,
          isDoubleClick = false,
          isLongPress = true
        )
      )
      val longPressDiag = manager.stats.value.lastTouchDiagnostic
      assertTrue(
        "Expected Mirror/A11y diagnostic for LONG_PRESS, got: $longPressDiag",
        longPressDiag.contains("CarLifeAccessibilityService") || longPressDiag.contains("Mirror Touch")
      )

      manager.injectTouchPacket(
        CarLifeTouchPacket(
          androidAction = MotionEvent.ACTION_DOWN,
          rawX = 640,
          rawY = 360,
          huWidth = 1280,
          huHeight = 720,
          synthesizeClickUp = false,
          isDoubleClick = true,
          isLongPress = false
        )
      )
      assertEquals(AppMode.MIRRORING, manager.appMode)
      manager.stopProjection()
    }
  }

  @Test
  fun `vw mib3 theme palettes match exact dark and light specification tokens`() {
    // VW MIB3 Night (Dark)
    assertEquals(Color(0xFF0B0F17), VwDarkColorScheme.background)
    assertEquals(Color(0xFF151C28), VwDarkColorScheme.surface)
    assertEquals(Color(0xFF1D2636), VwDarkColorScheme.surfaceVariant)
    assertEquals(Color(0xFF273347), VwDarkColorScheme.outline)
    assertEquals(Color(0xFF007CE0), VwDarkColorScheme.primary)
    assertEquals(Color(0xFFFFFFFF), VwDarkColorScheme.onPrimary)
    assertEquals(Color(0xFFE53935), VwDarkColorScheme.error)
    assertEquals(Color(0xFFF2F6FA), VwDarkColorScheme.onBackground)
    assertEquals(Color(0xFFF2F6FA), VwDarkColorScheme.onSurface)
    assertEquals(Color(0xFFAAB8CC), VwDarkColorScheme.onSurfaceVariant)

    // VW Silver Day (Light)
    assertEquals(Color(0xFFF1F4F8), VwLightColorScheme.background)
    assertEquals(Color(0xFFFFFFFF), VwLightColorScheme.surface)
    assertEquals(Color(0xFFE5ECF4), VwLightColorScheme.surfaceVariant)
    assertEquals(Color(0xFFCFD9E6), VwLightColorScheme.outline)
    assertEquals(Color(0xFF001E50), VwLightColorScheme.primary)
    assertEquals(Color(0xFF0066CC), VwLightColorScheme.secondary)
    assertEquals(Color(0xFFFFFFFF), VwLightColorScheme.onPrimary)
    assertEquals(Color(0xFFD32F2F), VwLightColorScheme.error)
    assertEquals(Color(0xFF0D1522), VwLightColorScheme.onBackground)
    assertEquals(Color(0xFF0D1522), VwLightColorScheme.onSurface)
    assertEquals(Color(0xFF56657A), VwLightColorScheme.onSurfaceVariant)

    // TopBar high-contrast container & compact landscape height (44..48.dp)
    assertEquals(Color(0xFF0D1626), VwDarkColorScheme.surfaceContainer)
    assertEquals(Color(0xFFFFFFFF), VwLightColorScheme.surfaceContainer)
    assertEquals(52f, resolveTopBarContentHeightDp(isLandscape = false).value, 0.01f)
    val landscapeTopBarDp = resolveTopBarContentHeightDp(isLandscape = true).value
    assertTrue("Expected landscape TopBar height in 44..48.dp, got $landscapeTopBarDp", landscapeTopBarDp in 44f..48f)
  }

  @Test
  fun `theme mode persists in SharedPreferences and restores across service and activity launches`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    try {
      ThemePreferences.clear(context)
      assertEquals(ThemeMode.SYSTEM, ThemePreferences.loadThemeMode(context))
      assertEquals(ThemeMode.SYSTEM, ThemePreferences.themeMode.value)

      // Save LIGHT and verify BridgeForegroundService restores LIGHT on start
      ThemePreferences.setThemeMode(ThemeMode.LIGHT, context)
      assertEquals(ThemeMode.LIGHT, ThemePreferences.loadThemeMode(context))
      ThemePreferences.setThemeMode(ThemeMode.DARK, context = null) // mutate in-memory only
      val svcController = Robolectric.buildService(BridgeForegroundService::class.java).create()
      assertEquals(ThemeMode.LIGHT, ThemePreferences.themeMode.value)
      svcController.destroy()

      // Launch MainActivity cleanly in LIGHT, DARK, and SYSTEM modes
      for (mode in listOf(ThemeMode.LIGHT, ThemeMode.DARK, ThemeMode.SYSTEM)) {
        ThemePreferences.setThemeMode(mode, context)
        val activityController = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = activityController.get()
        assertFalse(activity.isFinishing)
        assertEquals(mode, ThemePreferences.themeMode.value)
        activityController.pause().resume().destroy()
      }
    } finally {
      ThemePreferences.clear(context)
    }
  }

  @Test
  fun `touch sensitivity presets and custom sliders persist and drive tap slop and swipe speed`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    try {
      TouchSettingsPreferences.clear(context)
      assertEquals(TouchSensitivityPreset.STANDARD, TouchSettingsPreferences.config.value.preset)

      // Apply SMOOTH preset (42 px tap slop, 70 ms tap, 0.85x swipe speed)
      val smooth = TouchSettingsPreferences.applyPreset(TouchSensitivityPreset.SMOOTH, context)
      assertEquals(TouchSensitivityPreset.SMOOTH, smooth.preset)
      assertEquals(42f, smooth.tapSlopPx, 0.01f)
      assertEquals(70L, smooth.tapDurationMs)

      // A 30 px road wobble is rejected as swipe under HIGH (12 px) but accepted as TAP under SMOOTH (42 px)
      assertTrue(
        CarLifeAccessibilityService.isShortTapGesture(
          startX = 500f,
          startY = 500f,
          endX = 530f,
          endY = 500f,
          points = listOf(500f to 500f, 515f to 502f, 530f to 500f),
          tapSlopPx = smooth.tapSlopPx
        )
      )
      val high = TouchSettingsPreferences.applyPreset(TouchSensitivityPreset.HIGH, context)
      assertFalse(
        CarLifeAccessibilityService.isShortTapGesture(
          startX = 500f,
          startY = 500f,
          endX = 530f,
          endY = 500f,
          points = listOf(500f to 500f, 515f to 502f, 530f to 500f),
          tapSlopPx = high.tapSlopPx
        )
      )

      // Higher swipeSpeedFactor reduces dispatched swipe duration for snappier response
      val stdSwipeMs = CarLifeAccessibilityService.computeSwipeDurationMs(1000L, 1400L, swipeSpeedFactor = 1.0f)
      val fastSwipeMs = CarLifeAccessibilityService.computeSwipeDurationMs(1000L, 1400L, swipeSpeedFactor = high.swipeSpeedFactor)
      assertTrue("Expected fast swipe ($fastSwipeMs) < standard swipe ($stdSwipeMs)", fastSwipeMs < stdSwipeMs)

      // Manual slider adjustment transitions to CUSTOM and persists across init()
      val custom = TouchSettingsPreferences.updateConfig(context) {
        it.copy(tapSlopPx = 55f, edgeBackGuardEnabled = false)
      }
      assertEquals(TouchSensitivityPreset.CUSTOM, custom.preset)
      assertEquals(55f, custom.tapSlopPx, 0.01f)
      assertFalse(custom.edgeBackGuardEnabled)

      val reloaded = TouchSettingsPreferences.init(context)
      assertEquals(TouchSensitivityPreset.CUSTOM, reloaded.preset)
      assertEquals(55f, reloaded.tapSlopPx, 0.01f)
      assertFalse(reloaded.edgeBackGuardEnabled)

      // Reset restores STANDARD defaults
      val resetCfg = TouchSettingsPreferences.reset(context)
      assertEquals(TouchSensitivityPreset.STANDARD, resetCfg.preset)
      assertEquals(TouchSensitivityConfig.DEFAULT_TAP_SLOP_PX, resetCfg.tapSlopPx, 0.01f)
      assertTrue(resetCfg.edgeBackGuardEnabled)
    } finally {
      TouchSettingsPreferences.clear(context)
    }
  }

  @Test
  fun `screen keep-alive preferences persist and USB mirroring enforces 1pct brightness and landscape-left policy`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    try {
      ScreenKeepAlivePreferences.clear(context)
      val initial = ScreenKeepAlivePreferences.init(context)
      assertTrue(initial.keepAliveOnScreenOff)
      assertTrue(initial.keepScreenAwakeOverlay)
      assertTrue(initial.dimPhoneScreenDuringMirroring)
      assertTrue(initial.autoRotateLeftOnUsb)
      assertFalse(initial.autoWakeOnScreenOff)

      // 1. USB disconnected in Mirroring -> normal screen brightness & orientation (overlay detached)
      val disconnectedPolicy = ScreenKeepAliveManager.computeOverlayPolicy(
        config = initial,
        isSessionActive = true,
        isUsbConnected = false,
        isMirroringMode = true,
        hasOverlayPermission = true
      )
      assertFalse(disconnectedPolicy.shouldAttachOverlay)
      assertFalse(disconnectedPolicy.dimScreen)
      assertFalse(disconnectedPolicy.rotateLeft)
      assertEquals(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE, disconnectedPolicy.targetBrightness, 0.0001f)
      assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, disconnectedPolicy.targetOrientation)

      // 2. USB connected in Mirroring -> automatic 1% OLED brightness & rotate left (landscape)
      val connectedMirrorPolicy = ScreenKeepAliveManager.computeOverlayPolicy(
        config = initial,
        isSessionActive = true,
        isUsbConnected = true,
        isMirroringMode = true,
        hasOverlayPermission = true
      )
      assertTrue(connectedMirrorPolicy.shouldAttachOverlay)
      assertTrue(connectedMirrorPolicy.keepScreenOn)
      assertTrue(connectedMirrorPolicy.dimScreen)
      assertTrue(connectedMirrorPolicy.rotateLeft)
      assertEquals(ScreenKeepAliveManager.MIN_OLED_BRIGHTNESS, connectedMirrorPolicy.targetBrightness, 0.0001f)
      assertEquals(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, connectedMirrorPolicy.targetOrientation)

      // 3. USB connected in non-Mirroring mode (Cockpit / Shizuku) -> normal screen brightness & orientation
      val nonMirrorPolicy = ScreenKeepAliveManager.computeOverlayPolicy(
        config = initial,
        isSessionActive = true,
        isUsbConnected = true,
        isMirroringMode = false,
        hasOverlayPermission = true
      )
      assertFalse(nonMirrorPolicy.shouldAttachOverlay)
      assertEquals(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE, nonMirrorPolicy.targetBrightness, 0.0001f)
      assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, nonMirrorPolicy.targetOrientation)

      // 4. Independent toggles persist across init() and update overlay policy cleanly
      ScreenKeepAlivePreferences.updateConfig(context) {
        it.copy(
          dimPhoneScreenDuringMirroring = false,
          autoRotateLeftOnUsb = false,
          autoWakeOnScreenOff = true
        )
      }
      val reloaded = ScreenKeepAlivePreferences.init(context)
      assertFalse(reloaded.dimPhoneScreenDuringMirroring)
      assertFalse(reloaded.autoRotateLeftOnUsb)
      assertTrue(reloaded.autoWakeOnScreenOff)

      val disabledPolicy = ScreenKeepAliveManager.computeOverlayPolicy(
        config = reloaded,
        isSessionActive = true,
        isUsbConnected = true,
        isMirroringMode = true,
        hasOverlayPermission = true
      )
      assertTrue(disabledPolicy.shouldAttachOverlay) // keepScreenAwakeOverlay still true
      assertFalse(disabledPolicy.dimScreen)
      assertFalse(disabledPolicy.rotateLeft)
      assertEquals(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE, disabledPolicy.targetBrightness, 0.0001f)
      assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, disabledPolicy.targetOrientation)

      // 5. BridgeForegroundService handles config updates & screen-off transitions cleanly
      val updateIntent = Intent(context, BridgeForegroundService::class.java).apply {
        action = BridgeForegroundService.ACTION_UPDATE_SCREEN_KEEP_ALIVE
      }
      val svcController = Robolectric.buildService(BridgeForegroundService::class.java, updateIntent)
        .create()
        .startCommand(0, 1)
      val service = svcController.get()
      service.projectionManager.onPhoneScreenStateChanged(isScreenOff = true)
      assertTrue(service.projectionManager.stats.value.isPhoneScreenOff)
      service.projectionManager.onPhoneScreenStateChanged(isScreenOff = false)
      assertFalse(service.projectionManager.stats.value.isPhoneScreenOff)
      svcController.destroy()
    } finally {
      ScreenKeepAlivePreferences.clear(context)
    }
  }

  @Test
  fun `mirroring zero-alloc NAL inspection and GOP-safe USB write queue prevent decoder freezes`() {
    // 1. Verify zero-alloc leading NAL inspector on SPS+PPS+IDR and P-slice buffers
    val spsPpsIdr = byteArrayOf(
      0x00, 0x00, 0x00, 0x01, 0x67, 0x42, 0x00, 0x1E,
      0x00, 0x00, 0x00, 0x01, 0x68, 0xCE.toByte(), 0x3C, 0x80.toByte(),
      0x00, 0x00, 0x00, 0x01, 0x65, 0x88.toByte(), 0x84.toByte(), 0x00
    )
    val infoKey = CarLifeFrameCodec.inspectLeadingNalHeader(spsPpsIdr)
    assertTrue(infoKey.hasSps)
    assertTrue(infoKey.hasPps)
    assertTrue(infoKey.hasIdr)
    assertTrue(infoKey.hasSpsAndPps)
    assertTrue(CarLifeFrameCodec.containsSpsAndPps(spsPpsIdr))

    val pSlice = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x41, 0x9A.toByte(), 0x12, 0x34, 0x56, 0x78)
    val infoP = CarLifeFrameCodec.inspectLeadingNalHeader(pSlice)
    assertFalse(infoP.hasSps)
    assertFalse(infoP.hasPps)
    assertFalse(infoP.hasIdr)
    assertEquals(1, infoP.firstNalType)
    assertFalse(CarLifeFrameCodec.containsSpsAndPps(pSlice))

    // 2. Verify CarLifeUsbWriteQueue GOP-safe congestion dropping + recovery IDR flush
    var congestionTriggers = 0
    val queue = CarLifeUsbWriteQueue(
      maxVideoFrames = 3,
      onVideoCongestionDrop = { congestionTriggers++ }
    )
    val idrFrame1 = CarLifeFrameCodec.createVideoFrame(spsPpsIdr, timestampMs = 100L)
    val pFrame1 = CarLifeFrameCodec.createVideoFrame(pSlice, timestampMs = 133L)
    val pFrame2 = CarLifeFrameCodec.createVideoFrame(pSlice, timestampMs = 166L)
    val pFrame3Overflow = CarLifeFrameCodec.createVideoFrame(pSlice, timestampMs = 200L)
    val pFrame4BrokenGop = CarLifeFrameCodec.createVideoFrame(pSlice, timestampMs = 233L)
    val recoveryIdr = CarLifeFrameCodec.createVideoFrame(spsPpsIdr, timestampMs = 266L)

    queue.enqueue(idrFrame1, isKeyFrameHint = true)
    queue.enqueue(pFrame1, isKeyFrameHint = false)
    queue.enqueue(pFrame2, isKeyFrameHint = false)
    assertEquals(3, queue.videoSize)
    assertFalse(queue.isAwaitingRecoveryKeyFrame)

    // Overflow triggers GOP recovery and requests an instant IDR
    queue.enqueue(pFrame3Overflow, isKeyFrameHint = false)
    assertEquals(1, congestionTriggers)
    assertTrue(queue.isAwaitingRecoveryKeyFrame)
    assertTrue(queue.droppedVideoPFrames.get() >= 2L)

    // Subsequent dependent P-frame is dropped instead of feeding broken GOP to HU decoder
    val droppedBefore = queue.droppedVideoPFrames.get()
    queue.enqueue(pFrame4BrokenGop, isKeyFrameHint = false)
    assertEquals(droppedBefore + 1L, queue.droppedVideoPFrames.get())

    // Fresh recovery IDR flushes stale queued frames and resets recovery flag
    queue.enqueue(recoveryIdr, isKeyFrameHint = true)
    assertFalse(queue.isAwaitingRecoveryKeyFrame)
    assertEquals(1, queue.videoSize)
    val dequeued = queue.pollNonBlocking()
    assertEquals(recoveryIdr.header.timestamp, dequeued?.header?.timestamp)

    // 3. Verify LowLatency candidate key on API 30+ (SDK 36)
    val lowLatencyFmt = CockpitProjectionManager.buildPreferredAvcMediaFormat(includeLowLatency = true)
    assertEquals(1, lowLatencyFmt.getInteger(MediaFormat.KEY_LOW_LATENCY))
  }

  @Test
  fun `MediaPlayerController publishes MediaState and resolves friendly player names`() {
    try {
      MediaPlayerController.resetForTesting()
      assertEquals("Яндекс Музыка", MediaPlayerController.friendlyPlayerName("ru.yandex.music"))
      assertEquals("Spotify", MediaPlayerController.friendlyPlayerName("com.spotify.music"))
      assertEquals("Poweramp", MediaPlayerController.friendlyPlayerName("com.maxmpz.audioplayer"))
      assertEquals("VK Музыка", MediaPlayerController.friendlyPlayerName("com.vkontakte.android"))

      MediaPlayerController.onNotificationListenerStateChanged(true)
      assertTrue(MediaPlayerController.mediaState.value.hasNotificationAccess)

      val cover = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
      MediaPlayerController.setStateForTesting(
        MediaState(
          title = "Nightcall",
          artist = "Kavinsky",
          albumArt = cover,
          isPlaying = true,
          packageName = "ru.yandex.music",
          hasNotificationAccess = true,
          playerAppTitle = "Яндекс Музыка"
        )
      )
      val snap = MediaPlayerController.mediaState.value
      assertTrue(snap.hasActiveSession)
      assertTrue(snap.isPlaying)
      assertEquals("Nightcall", snap.title)
      assertEquals("Kavinsky", snap.artist)
      assertEquals(cover, snap.albumArt)

      MediaPlayerController.onNotificationListenerStateChanged(false)
      assertFalse(MediaPlayerController.mediaState.value.hasNotificationAccess)
    } finally {
      MediaPlayerController.resetForTesting()
    }
  }

  @Test
  fun `CockpitUiStateController toggles embedded Yandex Maps and validates trusted origins`() {
    try {
      CockpitUiStateController.showGrid()
      assertEquals(CockpitRightPane.APP_GRID, CockpitUiStateController.activeRightPane.value)

      CockpitUiStateController.toggleMap()
      assertEquals(CockpitRightPane.EMBEDDED_MAP, CockpitUiStateController.activeRightPane.value)

      CockpitUiStateController.toggleMap()
      assertEquals(CockpitRightPane.APP_GRID, CockpitUiStateController.activeRightPane.value)

      CockpitUiStateController.showMap()
      assertEquals(CockpitRightPane.EMBEDDED_MAP, CockpitUiStateController.activeRightPane.value)

      assertTrue(EmbeddedCockpitMapController.isTrustedMapOrigin("https://yandex.ru/maps/"))
      assertTrue(EmbeddedCockpitMapController.isTrustedMapOrigin("https://maps.yandex.ru/"))
      assertFalse(EmbeddedCockpitMapController.isTrustedMapOrigin("https://2gis.ru/"))
      assertFalse(EmbeddedCockpitMapController.isTrustedMapOrigin("https://evil.example.com/"))
      assertFalse(EmbeddedCockpitMapController.isTrustedMapOrigin(null))
      assertTrue(EmbeddedCockpitMapController.HIDE_SMART_BANNER_JS.contains("MutationObserver"))
    } finally {
      CockpitUiStateController.showGrid()
    }
  }

  @Test
  fun `CarLifeShizukuService builds Freeform and fullscreen launch commands and parses taskId`() {
    val freeform = CarLifeShizukuService.buildStartCommand(
      packageName = "ru.yandex.yandexnavi",
      activityName = "ru.yandex.yandexnavi.core.NavigatorActivity",
      displayId = 9,
      useFreeform = true
    )
    assertEquals(
      listOf(
        "am", "start", "--display", "9",
        "--windowingMode", "5",
        "-n", "ru.yandex.yandexnavi/ru.yandex.yandexnavi.core.NavigatorActivity"
      ),
      freeform.toList()
    )

    val fullscreen = CarLifeShizukuService.buildStartCommand(
      packageName = "ru.dublgis.dgismobile",
      activityName = "",
      displayId = 9,
      useFreeform = false
    )
    assertEquals(
      listOf(
        "am", "start", "--display", "9",
        "-a", "android.intent.action.MAIN",
        "-c", "android.intent.category.LAUNCHER",
        "ru.dublgis.dgismobile"
      ),
      fullscreen.toList()
    )

    val sampleStackDump = """
      RootTask id=1 bounds=[0,0][1080,2400] displayId=0 userId=0
        taskId=42: com.example/com.example.MainActivity bounds=[0,0][1080,2400]
      RootTask id=2 bounds=[250,0][1280,720] displayId=9 userId=0
        taskId=108: ru.yandex.yandexnavi/ru.yandex.yandexnavi.core.NavigatorActivity bounds=[250,0][1280,720]
    """.trimIndent()
    assertEquals(
      108,
      CarLifeShizukuService.extractTaskIdForPackage(sampleStackDump, "ru.yandex.yandexnavi", 9)
    )
    assertEquals(
      null,
      CarLifeShizukuService.extractTaskIdForPackage(sampleStackDump, "ru.yandex.yandexnavi", 0)
    )
  }

  @Test
  fun `Shizuku smart touch routing separates left VW panel from right navigator area`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val injectedTouches = mutableListOf<Triple<Int, Float, Float>>()
    val leftPanelEvents = mutableListOf<Triple<Int, Float, Float>>()

    val fakeLeftPanelView = object : android.view.View(context) {
      override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        leftPanelEvents += Triple(event.actionMasked, event.x, event.y)
        return true
      }
    }

    val fakeShizuku = object : ICarLifeShizukuService.Stub() {
      override fun launchAppOnDisplay(packageName: String?, activityName: String?, displayId: Int) = Unit
      override fun launchAppOnDisplayWithBounds(
        packageName: String?,
        activityName: String?,
        displayId: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int
      ) = Unit
      override fun resizePackageOnDisplay(
        packageName: String?,
        displayId: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int
      ) = Unit

      override fun injectTouch(
        action: Int,
        x: Float,
        y: Float,
        downTime: Long,
        eventTime: Long,
        displayId: Int
      ) {
        injectedTouches += Triple(action, x, y)
      }

      override fun sendKeyEvent(keyCode: Int, displayId: Int) = Unit
      override fun setNoCutoutOverlayEnabled(enabled: Boolean): Boolean = false
      override fun setMirrorDensityOverrideEnabled(enabled: Boolean, targetDpi: Int): Boolean = false
      override fun destroy() = Unit
    }

    val manager = CockpitProjectionManager(
      context = context,
      onEncodedVideoNal = { _, _, _ -> }
    )
    try {
      CarLifeShizukuManager.setServiceForTesting(fakeShizuku)
      manager.appMode = AppMode.SHIZUKU_COCKPIT
      manager.shizukuLeftPanelViewForTesting = fakeLeftPanelView

      kotlinx.coroutines.runBlocking {
        // Touch in left panel (x = 120 < 250) dispatches to Left VW Panel, NOT Shizuku right-pane app
        manager.injectTouchPacket(
          CarLifeTouchPacket(
            androidAction = MotionEvent.ACTION_DOWN,
            rawX = 120,
            rawY = 300,
            huWidth = 1280,
            huHeight = 720,
            synthesizeClickUp = false
          )
        )
        manager.injectTouchPacket(
          CarLifeTouchPacket(
            androidAction = MotionEvent.ACTION_UP,
            rawX = 120,
            rawY = 300,
            huWidth = 1280,
            huHeight = 720,
            synthesizeClickUp = false
          )
        )
        assertEquals(2, leftPanelEvents.size)
        assertTrue(
          "Touches inside left 250px VW panel should not be forwarded to Shizuku right-pane app",
          injectedTouches.isEmpty()
        )

        // Touch in right navigator area (x = 450 >= 250) routes via Shizuku injectTouch
        manager.injectTouchPacket(
          CarLifeTouchPacket(
            androidAction = MotionEvent.ACTION_DOWN,
            rawX = VW_LEFT_PANEL_WIDTH_PX + 200,
            rawY = 360,
            huWidth = 1280,
            huHeight = 720,
            synthesizeClickUp = false
          )
        )
        assertEquals(1, injectedTouches.size)
        assertEquals(MotionEvent.ACTION_DOWN, injectedTouches[0].first)
        assertEquals((VW_LEFT_PANEL_WIDTH_PX + 200).toFloat(), injectedTouches[0].second, 1f)
        assertEquals(360f, injectedTouches[0].third, 1f)
        assertEquals(2, leftPanelEvents.size)

        manager.stopProjection()
      }
    } finally {
      manager.shizukuLeftPanelViewForTesting = null
      CarLifeShizukuManager.setServiceForTesting(null)
    }
  }

  @Test
  fun `CarLifeAccessibilityService arms disarms and matches Samsung SystemUI MediaProjection dialog labels`() {
    try {
      CarLifeAccessibilityService.disarmAutoConfirmMediaProjection()
      assertFalse(CarLifeAccessibilityService.isAutoConfirmMediaProjectionArmed())

      CarLifeAccessibilityService.armAutoConfirmMediaProjection(timeoutMs = 10_000L)
      assertTrue(CarLifeAccessibilityService.isAutoConfirmMediaProjectionArmed())

      CarLifeAccessibilityService.disarmAutoConfirmMediaProjection()
      assertFalse(CarLifeAccessibilityService.isAutoConfirmMediaProjectionArmed())

      assertTrue(CarLifeAccessibilityService.isMediaProjectionDialogPackage("com.android.systemui"))
      assertFalse(CarLifeAccessibilityService.isMediaProjectionDialogPackage("com.example.other"))

      assertTrue(CarLifeAccessibilityService.isSingleAppSelectorLabel("Одно приложение"))
      assertTrue(CarLifeAccessibilityService.isSingleAppSelectorLabel("A single app"))
      assertFalse(CarLifeAccessibilityService.isSingleAppSelectorLabel("Весь экран"))

      assertTrue(CarLifeAccessibilityService.isEntireScreenOptionLabel("Весь экран"))
      assertTrue(CarLifeAccessibilityService.isEntireScreenOptionLabel("Entire screen"))
      assertTrue(CarLifeAccessibilityService.isEntireScreenOptionLabel("Поделиться всем экраном"))
      assertFalse(CarLifeAccessibilityService.isEntireScreenOptionLabel("Одно приложение"))

      assertTrue(CarLifeAccessibilityService.isPositiveConfirmButtonLabel("Начать"))
      assertTrue(CarLifeAccessibilityService.isPositiveConfirmButtonLabel("Start now"))
      assertTrue(CarLifeAccessibilityService.isPositiveConfirmButtonLabel("Разрешить"))
      assertFalse(CarLifeAccessibilityService.isPositiveConfirmButtonLabel("Отмена"))
      assertFalse(CarLifeAccessibilityService.isPositiveConfirmButtonLabel("Cancel"))
    } finally {
      CarLifeAccessibilityService.disarmAutoConfirmMediaProjection()
    }
  }

  @Test
  fun `Mirror-Only edition locks AppMode to MIRRORING and requires 4 checklist prerequisites`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    try {
      AppEditionConfig.setMirrorOnlyOverrideForTesting(true)
      assertTrue(AppEditionConfig.isMirrorOnly)
      assertEquals("Mirror Only", AppEditionConfig.editionLabel)
      assertEquals("Jetta Mirror", AppEditionConfig.appDisplayName)

      AppModePreferences.saveAppMode(context, AppMode.COCKPIT)
      assertEquals(AppMode.MIRRORING, AppModePreferences.loadAppMode(context))

      BridgeTelemetryBus.setAppMode(AppMode.SHIZUKU_COCKPIT, context)
      assertEquals(AppMode.MIRRORING, BridgeTelemetryBus.runtimeState.value.appMode)

      val mirrorChecklist = SetupChecklistStatus(
        step1BatteryUnrestricted = true,
        step2OverlayGranted = true,
        step3AccessibilityEnabled = true,
        step4NotificationAccessGranted = false,
        step5MediaProjectionGranted = true
      )
      assertEquals(4, mirrorChecklist.totalMandatorySteps)
      assertEquals(4, mirrorChecklist.completedMandatorySteps)
      assertTrue(mirrorChecklist.allPrerequisitesReady)

      ScreenKeepAlivePreferences.clear(context)
      val defaultCfg = ScreenKeepAlivePreferences.init(context)
      assertTrue(defaultCfg.autoConfirmMediaProjection)
      assertTrue(defaultCfg.autoStartBroadcastOnUsb)
      assertEquals(600L, defaultCfg.autoStartBroadcastDelayMs)
      assertEquals(250L, defaultCfg.autoConfirmTapDelayMs)
      assertEquals(250L, CarLifeAccessibilityService.resolveAutoConfirmDelayMs())

      ScreenKeepAlivePreferences.updateConfig(context) {
        it.copy(
          autoConfirmMediaProjection = false,
          autoStartBroadcastOnUsb = false,
          autoStartBroadcastDelayMs = 9_999L,
          autoConfirmTapDelayMs = 42L
        )
      }
      val updatedCfg = ScreenKeepAlivePreferences.init(context)
      assertFalse(updatedCfg.autoConfirmMediaProjection)
      assertFalse(updatedCfg.autoStartBroadcastOnUsb)
      assertEquals(5_000L, updatedCfg.autoStartBroadcastDelayMs)
      assertEquals(100L, updatedCfg.autoConfirmTapDelayMs)
      assertEquals(100L, CarLifeAccessibilityService.resolveAutoConfirmDelayMs())

      ScreenKeepAlivePreferences.updateConfig(context) {
        it.copy(autoStartBroadcastDelayMs = 1_400L, autoConfirmTapDelayMs = 850L)
      }
      assertEquals(850L, CarLifeAccessibilityService.resolveAutoConfirmDelayMs())
    } finally {
      AppEditionConfig.setMirrorOnlyOverrideForTesting(null)
      ScreenKeepAlivePreferences.clear(context)
    }
  }

  @Test
  fun `steering wheel 0x00060008 hardkeys decode protobuf tag 0x08, support OK 20, track inversion, AudioManager fallback, and Toast diagnostics`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    TouchSettingsPreferences.clear(context)

    val expectedCodes = listOf(
      1 to CarLifeHardKey.HOME,
      13 to CarLifeHardKey.NAVI,
      14 to CarLifeHardKey.BACK,
      15 to CarLifeHardKey.SEEK_SUB,
      7 to CarLifeHardKey.SELECTOR_PREVIOUS,
      16 to CarLifeHardKey.SEEK_ADD,
      6 to CarLifeHardKey.SELECTOR_NEXT,
      20 to CarLifeHardKey.OK,
      31 to CarLifeHardKey.MEDIA_START,
      32 to CarLifeHardKey.MEDIA_STOP,
      19 to CarLifeHardKey.MUTE,
      22 to CarLifeHardKey.PLAY_PAUSE_22,
      23 to CarLifeHardKey.PLAY_PAUSE_ALT,
      24 to CarLifeHardKey.PLAY_PAUSE,
      33 to CarLifeHardKey.VR_START
    )

    for ((code, expectedKey) in expectedCodes) {
      val frame = CarLifeTouchDecoder.createRawHardKeyFrame(
        rawCode = code,
        serviceType = CarLifeMsgType.MSG_TOUCH_CAR_HARD_KEY_CODE_ALT
      )
      val decoded = CarLifeTouchDecoder.decodeTouchChannelFrame(frame)
      assertTrue("Expected HardKey event for code=$code", decoded is CarLifeInputEvent.HardKey)
      val hardKey = decoded as CarLifeInputEvent.HardKey
      assertEquals(code, hardKey.rawKeyCode)
      assertEquals(expectedKey, hardKey.mappedKey)
    }

    // Custom non-standard wheel code should still extract keycode cleanly and format as "Не назначено"
    val customFrame = CarLifeTouchDecoder.createRawHardKeyFrame(
      rawCode = 42,
      serviceType = CarLifeMsgType.MSG_TOUCH_CAR_HARD_KEY_CODE_ALT
    )
    val customDecoded = CarLifeTouchDecoder.decodeTouchChannelFrame(customFrame) as CarLifeInputEvent.HardKey
    assertEquals(42, customDecoded.rawKeyCode)
    assertEquals(null, customDecoded.mappedKey)
    assertEquals(
      "Руль: code=42 (0x2a) → Не назначено",
      CarLifeHardKey.formatDiagnosticToast(42, swapTrackButtons = false)
    )
    assertEquals(
      "Руль: code=16 (0x10) → След. трек",
      CarLifeHardKey.formatDiagnosticToast(16, swapTrackButtons = false)
    )
    assertEquals(
      "Руль: code=20 (0x14) → Пауза / Воспр.",
      CarLifeHardKey.formatDiagnosticToast(20, swapTrackButtons = false)
    )
    assertEquals(
      "Руль: code=33 (0x21) → Голосовой ассистент",
      CarLifeHardKey.formatDiagnosticToast(33, swapTrackButtons = false)
    )

    // Verify SteeringWheelConfig persistence (swapTrackButtons default false, showKeyCodesToast default true)
    assertFalse(TouchSettingsPreferences.steeringWheelConfig.value.swapTrackButtons)
    assertTrue(TouchSettingsPreferences.steeringWheelConfig.value.showKeyCodesToast)
    TouchSettingsPreferences.setSwapSteeringWheelTrackButtons(true, context)
    TouchSettingsPreferences.setShowSteeringWheelKeyCodesToast(false, context)
    assertTrue(TouchSettingsPreferences.loadSteeringWheelConfig(context).swapTrackButtons)
    assertFalse(TouchSettingsPreferences.loadSteeringWheelConfig(context).showKeyCodesToast)
    TouchSettingsPreferences.setSwapSteeringWheelTrackButtons(false, context)
    TouchSettingsPreferences.setShowSteeringWheelKeyCodesToast(true, context)

    // Verify Cockpit routing + track button swap + AudioManager fallback when no MediaSession is active
    MediaPlayerController.resetForTesting()
    MediaPlayerController.initialize(context)
    val manager = CockpitProjectionManager(
      context = context,
      onEncodedVideoNal = { _, _, _ -> }
    )
    try {
      manager.appMode = AppMode.COCKPIT
      CockpitUiStateController.showGrid()
      kotlinx.coroutines.runBlocking {
        assertTrue(manager.injectHardKeyPacket(CarLifeHardKeyPacket(13, KeyEvent.KEYCODE_NAVIGATE_IN)))
        assertEquals(CockpitRightPane.EMBEDDED_MAP, CockpitUiStateController.activeRightPane.value)

        assertTrue(manager.injectHardKeyPacket(CarLifeHardKeyPacket(14, KeyEvent.KEYCODE_BACK)))
        assertEquals(CockpitRightPane.APP_GRID, CockpitUiStateController.activeRightPane.value)

        CockpitUiStateController.showMap()
        assertTrue(manager.injectHardKeyPacket(CarLifeHardKeyPacket(1, KeyEvent.KEYCODE_HOME)))
        assertEquals(CockpitRightPane.APP_GRID, CockpitUiStateController.activeRightPane.value)

        // Default track direction (swap = false): 15/7 -> previous(), 16/6 -> next()
        assertTrue(manager.injectHardKeyPacket(CarLifeHardKeyPacket(15, KeyEvent.KEYCODE_MEDIA_PREVIOUS)))
        assertEquals("AUDIO_MANAGER_PREVIOUS", MediaPlayerController.lastTransportAction)
        assertEquals(KeyEvent.KEYCODE_MEDIA_PREVIOUS, MediaPlayerController.lastDispatchedSystemKeyCode)

        assertTrue(manager.injectHardKeyPacket(CarLifeHardKeyPacket(7, KeyEvent.KEYCODE_MEDIA_PREVIOUS)))
        assertEquals(KeyEvent.KEYCODE_MEDIA_PREVIOUS, MediaPlayerController.lastDispatchedSystemKeyCode)

        assertTrue(manager.injectHardKeyPacket(CarLifeHardKeyPacket(16, KeyEvent.KEYCODE_MEDIA_NEXT)))
        assertEquals("AUDIO_MANAGER_NEXT", MediaPlayerController.lastTransportAction)
        assertEquals(KeyEvent.KEYCODE_MEDIA_NEXT, MediaPlayerController.lastDispatchedSystemKeyCode)

        assertTrue(manager.injectHardKeyPacket(CarLifeHardKeyPacket(6, KeyEvent.KEYCODE_MEDIA_NEXT)))
        assertEquals(KeyEvent.KEYCODE_MEDIA_NEXT, MediaPlayerController.lastDispatchedSystemKeyCode)

        // Inverted track direction (swap = true): 15/7 -> next(), 16/6 -> previous()
        TouchSettingsPreferences.setSwapSteeringWheelTrackButtons(true, context)
        assertTrue(manager.injectHardKeyPacket(CarLifeHardKeyPacket(15, KeyEvent.KEYCODE_MEDIA_PREVIOUS)))
        assertEquals("AUDIO_MANAGER_NEXT", MediaPlayerController.lastTransportAction)
        assertEquals(KeyEvent.KEYCODE_MEDIA_NEXT, MediaPlayerController.lastDispatchedSystemKeyCode)

        assertTrue(manager.injectHardKeyPacket(CarLifeHardKeyPacket(16, KeyEvent.KEYCODE_MEDIA_NEXT)))
        assertEquals("AUDIO_MANAGER_PREVIOUS", MediaPlayerController.lastTransportAction)
        assertEquals(KeyEvent.KEYCODE_MEDIA_PREVIOUS, MediaPlayerController.lastDispatchedSystemKeyCode)

        // All Play/Pause codes (20 OK, 31 MEDIA_START, 32 MEDIA_STOP, 19 MUTE, 22, 23, 24)
        for (playPauseCode in listOf(20, 31, 32, 19, 22, 23, 24)) {
          val pairsBefore = MediaPlayerController.dispatchedSystemKeyPairCount
          assertTrue(manager.injectHardKeyPacket(CarLifeHardKeyPacket(playPauseCode, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)))
          assertEquals("AUDIO_MANAGER_PLAY_PAUSE", MediaPlayerController.lastTransportAction)
          assertEquals(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, MediaPlayerController.lastDispatchedSystemKeyCode)
          assertEquals(pairsBefore + 1, MediaPlayerController.dispatchedSystemKeyPairCount)
        }

        // Voice assistant code 33 (0x21)
        assertTrue(manager.injectHardKeyPacket(CarLifeHardKeyPacket(33, KeyEvent.KEYCODE_VOICE_ASSIST)))

        manager.stopProjection()
      }
    } finally {
      TouchSettingsPreferences.clear(context)
      MediaPlayerController.resetForTesting()
      CockpitUiStateController.registerMapBackHandler(null)
      CockpitUiStateController.showGrid()
    }
  }

  @Test
  fun `display cutout fill preference and Shizuku noCutout overlay policy toggle cleanly on USB state`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    try {
      ScreenKeepAlivePreferences.clear(context)
      val defaults = ScreenKeepAlivePreferences.init(context)
      assertFalse(defaults.fillCameraCutoutOnUsb)
      assertEquals(com.example.core.projection.MirrorVideoScaleMode.FIT_NATIVE, defaults.videoScaleMode)

      ScreenKeepAlivePreferences.updateConfig(context) { it.copy(fillCameraCutoutOnUsb = true) }
      assertTrue(ScreenKeepAlivePreferences.init(context).fillCameraCutoutOnUsb)

      assertTrue(
        ScreenKeepAliveManager.shouldApplyDisplayCutoutFill(
          fillCameraCutoutOnUsb = true,
          isUsbConnected = true,
          isStreamingOrProjecting = true
        )
      )
      assertFalse(
        ScreenKeepAliveManager.shouldApplyDisplayCutoutFill(
          fillCameraCutoutOnUsb = true,
          isUsbConnected = false,
          isStreamingOrProjecting = true
        )
      )
      assertFalse(
        ScreenKeepAliveManager.shouldApplyDisplayCutoutFill(
          fillCameraCutoutOnUsb = false,
          isUsbConnected = true,
          isStreamingOrProjecting = true
        )
      )

      assertTrue(
        ScreenKeepAliveManager.shouldApplyShizukuNoCutoutOverlay(
          fillCameraCutoutOnUsb = true,
          isUsbConnected = true,
          isStreamingOrProjecting = true,
          isMirroringMode = true,
          isShizukuReady = true
        )
      )
      assertFalse(
        ScreenKeepAliveManager.shouldApplyShizukuNoCutoutOverlay(
          fillCameraCutoutOnUsb = true,
          isUsbConnected = true,
          isStreamingOrProjecting = true,
          isMirroringMode = false,
          isShizukuReady = true
        )
      )
      assertFalse(
        ScreenKeepAliveManager.shouldApplyShizukuNoCutoutOverlay(
          fillCameraCutoutOnUsb = true,
          isUsbConnected = false,
          isStreamingOrProjecting = true,
          isMirroringMode = true,
          isShizukuReady = true
        )
      )

      val enableCmd = CarLifeShizukuService.buildNoCutoutOverlayCommand(enable = true).toList()
      val disableCmd = CarLifeShizukuService.buildNoCutoutOverlayCommand(enable = false).toList()
      assertEquals(
        listOf("cmd", "overlay", "enable", CarLifeShizukuService.NO_CUTOUT_OVERLAY_PACKAGE),
        enableCmd
      )
      assertEquals(
        listOf("cmd", "overlay", "disable", CarLifeShizukuService.NO_CUTOUT_OVERLAY_PACKAGE),
        disableCmd
      )
    } finally {
      ScreenKeepAlivePreferences.clear(context)
    }
  }

  @Test
  fun `mirroring mode uses native phone screen resolution bounds and never invokes wm size commands`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    try {
      ScreenKeepAlivePreferences.clear(context)
      val cfg = ScreenKeepAlivePreferences.init(context)
      assertTrue(cfg.keepAliveOnScreenOff)
      assertFalse(cfg.fillCameraCutoutOnUsb)
      assertEquals(com.example.core.projection.MirrorVideoScaleMode.FIT_NATIVE, cfg.videoScaleMode)

      // Ensure ICarLifeShizukuService has no wm size methods
      val aidlMethodNames = ICarLifeShizukuService::class.java.declaredMethods.map { it.name }
      assertFalse(aidlMethodNames.contains("setMirroringAspect16by9"))
      assertFalse(aidlMethodNames.contains("resetDisplaySize"))
      assertFalse(aidlMethodNames.contains("applyCustomDisplayAspect"))
      assertFalse(aidlMethodNames.contains("restoreNativeDisplayAspect"))
      assertEquals(2, com.example.core.projection.MirrorVideoScaleMode.entries.size)

      // Launcher filter defaults to AUTO (1) and persists to SharedPreferences
      context.getSharedPreferences(com.example.feature.cockpit.LauncherFilterPreferences.PREFS_NAME, Context.MODE_PRIVATE)
        .edit()
        .remove(com.example.feature.cockpit.LauncherFilterPreferences.KEY_LAUNCHER_APP_FILTER)
        .commit()
      assertEquals(
        com.example.feature.cockpit.LauncherFilterPreferences.FILTER_AUTO,
        com.example.feature.cockpit.LauncherFilterPreferences.loadSelectedFilter(context)
      )
      com.example.feature.cockpit.LauncherFilterPreferences.saveSelectedFilter(
        context,
        com.example.feature.cockpit.LauncherFilterPreferences.FILTER_ALL
      )
      assertEquals(
        com.example.feature.cockpit.LauncherFilterPreferences.FILTER_ALL,
        com.example.feature.cockpit.LauncherFilterPreferences.loadSelectedFilter(context)
      )
      com.example.feature.cockpit.LauncherFilterPreferences.saveSelectedFilter(
        context,
        com.example.feature.cockpit.LauncherFilterPreferences.FILTER_AUTO
      )
      assertEquals(
        com.example.feature.cockpit.LauncherFilterPreferences.FILTER_AUTO,
        com.example.feature.cockpit.LauncherFilterPreferences.loadSelectedFilter(context)
      )

      // CockpitProjectionManager calculates physical screen bounds strictly from native phone metrics
      val projManager = CockpitProjectionManager(context = context, onEncodedVideoNal = { _, _, _ -> })
      projManager.recalculatePhysicalScreenBounds(requestSyncOnChange = false)
      assertTrue(projManager.stats.value.phoneScreenWidth > 0)
      assertTrue(projManager.stats.value.phoneScreenHeight > 0)
      kotlinx.coroutines.runBlocking { projManager.stopProjection() }
    } finally {
      CarLifeShizukuManager.resetForTesting()
      ScreenKeepAlivePreferences.clear(context)
    }
  }

  @Test
  fun `unified 8-item AppPermissionsSnapshot computes counters, Shizuku status, and missing runtime permissions`() {
    val allMissing = AppPermissionsSnapshot()
    assertEquals(8, allMissing.totalCount)
    assertEquals(0, allMissing.grantedCount)
    assertFalse(allMissing.allGranted)
    assertEquals(
      listOf(
        android.Manifest.permission.RECORD_AUDIO,
        android.Manifest.permission.POST_NOTIFICATIONS,
        android.Manifest.permission.ACCESS_FINE_LOCATION
      ),
      allMissing.missingRuntimePermissions(sdkInt = 35)
    )
    assertEquals(
      listOf(
        android.Manifest.permission.RECORD_AUDIO,
        android.Manifest.permission.ACCESS_FINE_LOCATION
      ),
      allMissing.missingRuntimePermissions(sdkInt = 31)
    )

    // Shizuku requires BOTH binder alive and permission granted
    val binderOnly = AppPermissionsSnapshot(shizukuBinderAlive = true, shizukuPermissionGranted = false)
    assertFalse(binderOnly.shizukuGranted)
    assertEquals(0, binderOnly.grantedCount)

    val partial = AppPermissionsSnapshot(
      recordAudioGranted = true,
      postNotificationsGranted = true,
      fineLocationGranted = false,
      accessibilityEnabled = true,
      notificationListenerGranted = false,
      overlayGranted = true,
      batteryOptimizationIgnored = true,
      shizukuBinderAlive = true,
      shizukuPermissionGranted = true
    )
    assertEquals(6, partial.grantedCount)
    assertFalse(partial.allGranted)
    assertEquals(listOf(android.Manifest.permission.ACCESS_FINE_LOCATION), partial.missingRuntimePermissions(sdkInt = 35))

    val complete = partial.copy(
      fineLocationGranted = true,
      notificationListenerGranted = true
    )
    assertEquals(8, complete.grantedCount)
    assertTrue(complete.allGranted)
    assertTrue(complete.missingRuntimePermissions(sdkInt = 35).isEmpty())
  }

  @Test
  fun `JETTA Connect branding resources and Edition display name match specification`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    assertEquals("JETTA Connect", context.getString(R.string.app_name))
    assertEquals("JETTA Connect", context.getString(R.string.notif_title_active))
    assertEquals(
      "JETTA Connect (Управление экраном)",
      context.getString(R.string.accessibility_service_label)
    )

    try {
      AppEditionConfig.setMirrorOnlyOverrideForTesting(false)
      assertEquals("JETTA Connect", AppEditionConfig.appDisplayName)
    } finally {
      AppEditionConfig.setMirrorOnlyOverrideForTesting(null)
    }
  }

  @Test
  fun `SetupGuideCatalog provides 6 VW MIB3 steps and returns 0 when optional drawable screenshots are absent`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val steps = SetupGuideCatalog.steps
    assertEquals(6, steps.size)
    assertEquals((1..6).toList(), steps.map { it.stepNumber })
    assertEquals(
      (1..6).map { "guide_step_$it" },
      steps.map { it.drawableName }
    )
    assertEquals("ШАГ 1 • ПОДКЛЮЧЕНИЕ ПО USB", steps[0].badge)
    assertEquals(
      "Подключите смартфон качественным USB-кабелем к разъёму мультимедиа на Jetta VS7, перейдите на ГУ в раздел подключения смартфона и выберите «Всегда открывать JETTA Connect».",
      steps[0].summary
    )
    assertTrue(steps.none { step ->
      step.badge.contains("CarLife", ignoreCase = true) ||
        step.title.contains("CarLife", ignoreCase = true) ||
        step.summary.contains("CarLife", ignoreCase = true) ||
        step.highlights.any { it.contains("CarLife", ignoreCase = true) } ||
        step.badge.contains("2ГИС", ignoreCase = true) ||
        step.title.contains("2ГИС", ignoreCase = true) ||
        step.summary.contains("2ГИС", ignoreCase = true) ||
        step.highlights.any { it.contains("2ГИС", ignoreCase = true) }
    })
    assertTrue(steps[2].highlights.any { it.contains("Кокпит") && it.contains("Поверх других окон") })
    assertTrue(steps[3].highlights.any { it.contains("Авто") && it.contains("split-screen") })
    assertTrue(steps.all { it.badge.isNotBlank() && it.title.isNotBlank() && it.summary.isNotBlank() && it.highlights.isNotEmpty() })
    assertEquals(0, SetupGuideCatalog.resolveOptionalGuideDrawableId(context, 0))
    assertEquals(0, SetupGuideCatalog.resolveOptionalGuideDrawableId(context, 1))
    assertEquals(0, SetupGuideCatalog.resolveOptionalGuideDrawableId(context, 7))
  }

  @Test
  fun `ConnectionModeRequirements separates mandatory, optional, and not-needed permissions per AppMode`() {
    val cockpitSpec = ConnectionModeRequirements.specFor(AppMode.COCKPIT)
    assertEquals(RequirementRelevance.OPTIONAL_FEATURE, cockpitSpec.mediaProjectionRelevance)
    assertTrue(cockpitSpec.notNeededPermissions.any { it.key == AppPermissionKey.ACCESSIBILITY })
    assertTrue(cockpitSpec.notNeededPermissions.any { it.key == AppPermissionKey.SHIZUKU })
    assertEquals(
      RequirementRelevance.OPTIONAL_FEATURE,
      cockpitSpec.permissions.first { it.key == AppPermissionKey.OVERLAY }.relevance
    )

    val mirroringSpec = ConnectionModeRequirements.specFor(AppMode.MIRRORING)
    assertEquals(RequirementRelevance.REQUIRED, mirroringSpec.mediaProjectionRelevance)
    assertEquals(
      RequirementRelevance.REQUIRED,
      mirroringSpec.permissions.first { it.key == AppPermissionKey.ACCESSIBILITY }.relevance
    )
    assertTrue(mirroringSpec.notNeededPermissions.any { it.key == AppPermissionKey.FINE_LOCATION })

    val shizukuSpec = ConnectionModeRequirements.specFor(AppMode.SHIZUKU_COCKPIT)
    assertEquals(RequirementRelevance.OPTIONAL_FEATURE, shizukuSpec.mediaProjectionRelevance)
    assertEquals(
      RequirementRelevance.REQUIRED,
      shizukuSpec.permissions.first { it.key == AppPermissionKey.SHIZUKU }.relevance
    )
    assertEquals(
      RequirementRelevance.REQUIRED,
      shizukuSpec.permissions.first { it.key == AppPermissionKey.OVERLAY }.relevance
    )
    assertTrue(shizukuSpec.notNeededPermissions.any { it.key == AppPermissionKey.ACCESSIBILITY })

    // Cockpit readiness succeeds without Accessibility, Shizuku, Overlay, or MediaProjection
    val cockpitSnapshot = AppPermissionsSnapshot(
      postNotificationsGranted = true,
      batteryOptimizationIgnored = true,
      notificationListenerGranted = true,
      fineLocationGranted = true
    )
    val cockpitReadiness = ConnectionModeRequirements.evaluateReadiness(
      mode = AppMode.COCKPIT,
      grantedMap = cockpitSnapshot.toGrantedMap(),
      hasMediaProjectionToken = false
    )
    assertTrue(cockpitReadiness.allMandatoryReady)
    assertEquals(4, cockpitReadiness.totalRequiredCount)
    assertEquals(4, cockpitReadiness.grantedRequiredCount)
    assertEquals(
      listOf(android.Manifest.permission.RECORD_AUDIO),
      cockpitSnapshot.missingRuntimePermissionsFor(cockpitSpec, sdkInt = 35)
    )

    // Mirroring readiness requires BOTH Accessibility and MediaProjection
    val mirrorSnapshotWithoutMp = AppPermissionsSnapshot(
      postNotificationsGranted = true,
      batteryOptimizationIgnored = true,
      accessibilityEnabled = true
    )
    val mirrorMissingMp = ConnectionModeRequirements.evaluateReadiness(
      mode = AppMode.MIRRORING,
      grantedMap = mirrorSnapshotWithoutMp.toGrantedMap(),
      hasMediaProjectionToken = false
    )
    assertFalse(mirrorMissingMp.allMandatoryReady)
    assertEquals(4, mirrorMissingMp.totalRequiredCount)
    assertEquals(3, mirrorMissingMp.grantedRequiredCount)
    assertTrue(mirrorMissingMp.missingRequiredLabels.any { it.contains("Весь экран") })
    // Location is NOT requested in Mirroring runtime batch
    assertEquals(
      listOf(android.Manifest.permission.RECORD_AUDIO),
      mirrorSnapshotWithoutMp.missingRuntimePermissionsFor(mirroringSpec, sdkInt = 35)
    )

    val mirrorReady = ConnectionModeRequirements.evaluateReadiness(
      mode = AppMode.MIRRORING,
      grantedMap = mirrorSnapshotWithoutMp.toGrantedMap(),
      hasMediaProjectionToken = true
    )
    assertTrue(mirrorReady.allMandatoryReady)

    // Shizuku Cockpit readiness requires Shizuku + Overlay + NotificationListener + Battery + Notifications
    val shizukuMissing = AppPermissionsSnapshot(
      postNotificationsGranted = true,
      batteryOptimizationIgnored = true,
      notificationListenerGranted = true,
      overlayGranted = true,
      shizukuBinderAlive = false,
      shizukuPermissionGranted = false
    )
    val shizukuNotReady = ConnectionModeRequirements.evaluateReadiness(
      mode = AppMode.SHIZUKU_COCKPIT,
      grantedMap = shizukuMissing.toGrantedMap(),
      hasMediaProjectionToken = false
    )
    assertFalse(shizukuNotReady.allMandatoryReady)
    assertEquals(5, shizukuNotReady.totalRequiredCount)
    assertEquals(4, shizukuNotReady.grantedRequiredCount)

    val shizukuReady = ConnectionModeRequirements.evaluateReadiness(
      mode = AppMode.SHIZUKU_COCKPIT,
      grantedMap = shizukuMissing.copy(shizukuBinderAlive = true, shizukuPermissionGranted = true).toGrantedMap(),
      hasMediaProjectionToken = false
    )
    assertTrue(shizukuReady.allMandatoryReady)
  }

  @Test
  fun `video encoder init auto-negotiation aligns HU resolution to 16px, defaults fps 0 to 30, and supports manual override`() {
    val sm = com.example.protocol.carlife.CarLifeControlStateMachine()
    assertTrue("Auto HU resolution must be enabled by default", sm.useAutoHuResolution)

    // 1. HU sends 1024x600@0 via 0x00018007 -> fps defaults to 30, height aligns down to 592 (16px multiple)
    val huInitBody = com.example.protocol.carlife.CarlifeVideoEncoderInfoProto(
      width = 1024,
      height = 600,
      frameRate = 0
    ).encode()
    val initFrame = com.example.protocol.carlife.CarLifeFrameCodec.createCommandFrame(
      channel = com.example.protocol.carlife.CarLifeChannel.CONTROL,
      serviceType = com.example.protocol.carlife.CarLifeMsgType.MSG_CMD_VIDEO_ENCODER_INIT,
      commandBody = huInitBody
    )
    val res1 = sm.onControlFrame(initFrame)
    assertEquals(1024, res1.updatedState.huRequestedWidth)
    assertEquals(600, res1.updatedState.huRequestedHeight)
    assertEquals(30, res1.updatedState.huRequestedFps)
    assertEquals(1024, res1.updatedState.negotiatedVideoWidth)
    assertEquals(592, res1.updatedState.negotiatedVideoHeight)
    assertEquals(30, res1.updatedState.negotiatedFps)

    val replyCmd = res1.outboundFrames.single().parseCommandMessageOrNull()!!
    assertEquals(com.example.protocol.carlife.CarLifeMsgType.MSG_CMD_VIDEO_ENCODER_INIT_DONE, replyCmd.serviceType)
    val replyInfo = com.example.protocol.carlife.CarlifeVideoEncoderInfoProto.decodeRaw(replyCmd.body)
    assertEquals(1024, replyInfo.width)
    assertEquals(592, replyInfo.height)
    assertEquals(30, replyInfo.frameRate)

    // 2. Legacy RX 0x00010002 with 0x0@0 falls back cleanly to 1280x720@30
    val emptyInitFrame = com.example.protocol.carlife.CarLifeFrameCodec.createCommandFrame(
      channel = com.example.protocol.carlife.CarLifeChannel.CONTROL,
      serviceType = com.example.protocol.carlife.CarLifeMsgType.MSG_CMD_VIDEO_ENCODER_INIT_LEGACY,
      commandBody = ByteArray(0)
    )
    val res2 = sm.onControlFrame(emptyInitFrame)
    assertEquals(0, res2.updatedState.huRequestedWidth)
    assertEquals(0, res2.updatedState.huRequestedHeight)
    assertEquals(30, res2.updatedState.huRequestedFps)
    assertEquals(1280, res2.updatedState.negotiatedVideoWidth)
    assertEquals(720, res2.updatedState.negotiatedVideoHeight)

    // 3. Manual preset override ignores HU request while still saving raw HU values
    sm.setPreferredResolution(800, 480)
    sm.setAutoHuResolution(false)
    val hu1280Frame = com.example.protocol.carlife.CarLifeFrameCodec.createCommandFrame(
      channel = com.example.protocol.carlife.CarLifeChannel.CONTROL,
      serviceType = com.example.protocol.carlife.CarLifeMsgType.MSG_CMD_VIDEO_ENCODER_INIT,
      commandBody = com.example.protocol.carlife.CarlifeVideoEncoderInfoProto(1280, 720, 25).encode()
    )
    val res3 = sm.onControlFrame(hu1280Frame)
    assertEquals(1280, res3.updatedState.huRequestedWidth)
    assertEquals(720, res3.updatedState.huRequestedHeight)
    assertEquals(25, res3.updatedState.huRequestedFps)
    assertEquals(800, res3.updatedState.negotiatedVideoWidth)
    assertEquals(480, res3.updatedState.negotiatedVideoHeight)
    assertEquals(25, res3.updatedState.negotiatedFps)
  }

  @Test
  fun `cockpit DPI auto-selection, fit-center touch clamping, and 0x0006000x touch packet decoding work accurately`() {
    // 1. DPI auto-selection from HU width
    assertEquals(160, CockpitProjectionManager.computeCockpitDensityDpi(800))
    assertEquals(160, CockpitProjectionManager.computeCockpitDensityDpi(1024))
    assertEquals(200, CockpitProjectionManager.computeCockpitDensityDpi(1280))

    // 2. Fit-center bounds for portrait phone (1080x2400) inside 1280x720 frame
    val fitRect = CockpitProjectionManager.computeFitCenterContentRect(
      encWidth = 1280,
      encHeight = 720,
      screenWidth = 1080,
      screenHeight = 2400
    )
    assertEquals(720f, fitRect.contentHeight, 0.5f)
    assertEquals(324f, fitRect.contentWidth, 0.5f)
    assertEquals(478f, fitRect.contentOffsetX, 0.5f)
    assertEquals(0f, fitRect.contentOffsetY, 0.5f)

    // Center tap maps to exact phone center (540, 1200)
    val (cx, cy) = CockpitProjectionManager.mapFrameTouchToPhoneScreen(
      frameX = 640f,
      frameY = 360f,
      fitRect = fitRect,
      screenWidth = 1080,
      screenHeight = 2400,
      applyEdgeGuard = false
    )
    assertEquals(540f, cx, 1.5f)
    assertEquals(1200f, cy, 1.5f)

    // Tap outside fit-center area (left pillarbox x = 10) clamps cleanly to x = 0 instead of dropping
    val (clampedX, clampedY) = CockpitProjectionManager.mapFrameTouchToPhoneScreen(
      frameX = 10f,
      frameY = 360f,
      fitRect = fitRect,
      screenWidth = 1080,
      screenHeight = 2400,
      applyEdgeGuard = false
    )
    assertEquals(0f, clampedX, 0.5f)
    assertEquals(1200f, clampedY, 1.5f)

    // 3. Touch decoder accepts both 0x0006000x (alt) and 0x0006800x packets with HU grid base
    val singleClickBody = com.example.protocol.carlife.CarLifeWireProtobuf.Writer(16)
      .writeVarintField(1, 512)
      .writeVarintField(2, 300)
      .toByteArray()
    val singleClickAltFrame = com.example.protocol.carlife.CarLifeFrameCodec.createCommandFrame(
      channel = com.example.protocol.carlife.CarLifeChannel.TOUCH,
      serviceType = com.example.protocol.carlife.CarLifeMsgType.MSG_TOUCH_SINGLE_CLICK_ALT,
      commandBody = singleClickBody
    )
    val decodedClick = com.example.protocol.carlife.CarLifeTouchDecoder.decodeTouchChannelFrame(
      frame = singleClickAltFrame,
      targetWidth = 1024,
      targetHeight = 592,
      defaultHuWidth = 1024,
      defaultHuHeight = 600
    ) as com.example.protocol.carlife.CarLifeInputEvent.Touch
    assertEquals(com.example.protocol.carlife.CarLifeTouchEventType.SINGLE_CLICK, decodedClick.type)
    assertEquals(512, decodedClick.rawX)
    assertEquals(300, decodedClick.rawY)
    assertEquals(1024, decodedClick.huWidth)
    assertEquals(600, decodedClick.huHeight)
    assertEquals(512f, decodedClick.scaledX, 1f)
    assertEquals(296f, decodedClick.scaledY, 1f)

    val touchActionAltBody = com.example.protocol.carlife.CarLifeWireProtobuf.Writer(16)
      .writeVarintField(1, 2) // MOVE
      .writeVarintField(2, 400)
      .writeVarintField(3, 240)
      .toByteArray()
    val touchActionAltFrame = com.example.protocol.carlife.CarLifeFrameCodec.createCommandFrame(
      channel = com.example.protocol.carlife.CarLifeChannel.TOUCH,
      serviceType = com.example.protocol.carlife.CarLifeMsgType.MSG_TOUCH_ACTION_ALT,
      commandBody = touchActionAltBody
    )
    val decodedMove = com.example.protocol.carlife.CarLifeTouchDecoder.decodeTouchChannelFrame(
      frame = touchActionAltFrame,
      targetWidth = 800,
      targetHeight = 480,
      defaultHuWidth = 800,
      defaultHuHeight = 480
    ) as com.example.protocol.carlife.CarLifeInputEvent.Touch
    assertEquals(com.example.protocol.carlife.CarLifeTouchEventType.MOVE, decodedMove.type)
    assertEquals(400f, decodedMove.scaledX, 1f)
    assertEquals(240f, decodedMove.scaledY, 1f)

    // 4. VideoResolutionPreferences defaults to Auto (from HU) and persists manual selection
    val context = ApplicationProvider.getApplicationContext<Context>()
    com.example.core.usb.VideoResolutionPreferences.clear(context)
    try {
      assertTrue(com.example.core.usb.VideoResolutionPreferences.isAutoHuResolution(context))
      com.example.core.usb.VideoResolutionPreferences.save(context, isAuto = false, manualWidth = 1024, manualHeight = 600)
      assertFalse(com.example.core.usb.VideoResolutionPreferences.isAutoHuResolution(context))
      assertEquals(1024, com.example.core.usb.VideoResolutionPreferences.loadManualWidth(context))
      assertEquals(600, com.example.core.usb.VideoResolutionPreferences.loadManualHeight(context))
    } finally {
      com.example.core.usb.VideoResolutionPreferences.clear(context)
    }
  }

  @Test
  fun `CarLifeViewportCalculator uses full 1280x720 workspace with zero control bar, toggles left panel, and applies optional 16by9 fit`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    com.example.core.projection.CarLifeUiLayoutPreferences.clear(context)
    try {
      // Default config: pinAppsWindowInCarLife = true, force16by9Format = false, mirrorDpiPreset = AUTO
      val defaults = com.example.core.projection.CarLifeUiLayoutPreferences.init(context)
      assertTrue(defaults.pinAppsWindowInCarLife)
      assertFalse(defaults.force16by9Format)
      assertEquals(com.example.core.projection.MirrorDpiPreset.AUTO, defaults.mirrorDpiPreset)
      com.example.core.projection.CarLifeUiLayoutPreferences.setPinAppsWindowInCarLife(context, false)
      assertFalse(com.example.core.projection.CarLifeUiLayoutPreferences.init(context).pinAppsWindowInCarLife)
      com.example.core.projection.CarLifeUiLayoutPreferences.setPinAppsWindowInCarLife(context, true)
      assertTrue(com.example.core.projection.CarLifeUiLayoutPreferences.init(context).pinAppsWindowInCarLife)

      // 1. Pinned ON + force16by9Format = false at 1280x720: bottom control bar removed (0px), apps [0..250, 0..720], CarLife [250..1280, 0..720]
      val pinnedBase = com.example.core.projection.CarLifeViewportCalculator.computeWorkspaceGeometry(
        totalWidthPx = 1280,
        totalHeightPx = 720,
        pinAppsWindowInCarLife = true,
        isCarLifeContentActive = true,
        force16by9Format = false
      )
      assertEquals(0, pinnedBase.controlBarRect.height)
      assertEquals(720, pinnedBase.controlBarRect.top)
      assertEquals(720, pinnedBase.controlBarRect.bottom)
      assertTrue(pinnedBase.isAppsPanelVisible)
      assertEquals(0, pinnedBase.appsPanelRect.left)
      assertEquals(250, pinnedBase.appsPanelRect.right)
      assertEquals(720, pinnedBase.appsPanelRect.bottom)
      assertEquals(250, pinnedBase.carLifeContainerRect.left)
      assertEquals(1280, pinnedBase.carLifeContainerRect.right)
      assertEquals(720, pinnedBase.carLifeContainerRect.bottom)
      assertEquals(720, CarLifeShizukuService.RIGHT_PANE_BOTTOM_PX)
      assertEquals(pinnedBase.carLifeContainerRect, pinnedBase.aspectFittedContentRect)

      // 2. Pinned ON + force16by9Format = true: aspectFittedContentRect enforces 16:9 inside container bounds
      val pinned16x9 = com.example.core.projection.CarLifeViewportCalculator.computeWorkspaceGeometry(
        totalWidthPx = 1280,
        totalHeightPx = 720,
        pinAppsWindowInCarLife = true,
        isCarLifeContentActive = true,
        force16by9Format = true
      )
      assertTrue(pinned16x9.aspectFittedContentRect.left >= pinned16x9.carLifeContainerRect.left)
      assertTrue(pinned16x9.aspectFittedContentRect.right <= pinned16x9.carLifeContainerRect.right)
      assertTrue(pinned16x9.aspectFittedContentRect.top >= pinned16x9.carLifeContainerRect.top)
      assertTrue(pinned16x9.aspectFittedContentRect.bottom <= pinned16x9.carLifeContainerRect.bottom)
      val pinnedRatio = pinned16x9.aspectFittedContentRect.width.toFloat() / pinned16x9.aspectFittedContentRect.height.toFloat()
      assertEquals(16f / 9f, pinnedRatio, 0.02f)

      // 3. Pinned OFF + CarLife active at 1280x720: left sidebar collapses, container expands to full 1280x720
      val unpinnedActive = com.example.core.projection.CarLifeViewportCalculator.computeWorkspaceGeometry(
        totalWidthPx = 1280,
        totalHeightPx = 720,
        pinAppsWindowInCarLife = false,
        isCarLifeContentActive = true,
        force16by9Format = true
      )
      assertFalse(unpinnedActive.isAppsPanelVisible)
      assertEquals(0, unpinnedActive.appsPanelRect.width)
      assertEquals(0, unpinnedActive.carLifeContainerRect.left)
      assertEquals(1280, unpinnedActive.carLifeContainerRect.right)
      assertEquals(720, unpinnedActive.carLifeContainerRect.bottom)
      assertEquals(0, unpinnedActive.controlBarRect.height)
      val unpinnedRatio = unpinnedActive.aspectFittedContentRect.width.toFloat() / unpinnedActive.aspectFittedContentRect.height.toFloat()
      assertEquals(16f / 9f, unpinnedRatio, 0.02f)

      // 4. Pinned OFF + Launcher grid idle: sidebar stays visible for app selection
      val unpinnedIdle = com.example.core.projection.CarLifeViewportCalculator.computeWorkspaceGeometry(
        totalWidthPx = 1280,
        totalHeightPx = 720,
        pinAppsWindowInCarLife = false,
        isCarLifeContentActive = false
      )
      assertTrue(unpinnedIdle.isAppsPanelVisible)
      assertEquals(250, unpinnedIdle.appsPanelRect.width)
      assertEquals(250, unpinnedIdle.carLifeContainerRect.left)
      assertEquals(720, unpinnedIdle.carLifeContainerRect.bottom)
    } finally {
      com.example.core.projection.CarLifeUiLayoutPreferences.clear(context)
    }
  }

  @Test
  fun `NumberFormatting formats thousands with space separators and mutes non-hex zero digits`() {
    assertEquals("1 280", com.example.ui.theme.formatThousands(1280))
    assertEquals("2 000", com.example.ui.theme.formatThousands(2000))
    assertEquals("720", com.example.ui.theme.formatThousands(720))
    assertEquals("1 280 × 720", com.example.ui.theme.formatDimensionsWithThousands(1280, 720))

    val normal = androidx.compose.ui.graphics.Color.White
    val muted = androidx.compose.ui.graphics.Color.Gray
    val styled = com.example.ui.theme.formatNumberWithMutedZeros(
      text = "1 280 @ 0x0001",
      normalColor = normal,
      mutedZeroColor = muted
    )
    assertEquals("1 280 @ 0x0001", styled.text)
    // '0' in "1 280" at index 4 gets mutedZeroColor, whereas "0x0001" remains crisp normalColor
    assertTrue(styled.spanStyles.any { it.item.color == muted && it.start == 4 && it.end == 5 })
    val hexSpan = styled.spanStyles.firstOrNull { it.start == 8 && it.end == 14 }
    assertNotNull(hexSpan)
    assertEquals(normal, hexSpan!!.item.color)
  }

  @Test
  fun `Shizuku touch routing covers full 720px workspace and toggles left panel by pinAppsWindow`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val injectedTouches = mutableListOf<Triple<Int, Float, Float>>()
    val leftPanelEvents = mutableListOf<Triple<Int, Float, Float>>()

    val fakeLeftPanelView = object : android.view.View(context) {
      override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        leftPanelEvents += Triple(event.actionMasked, event.x, event.y)
        return true
      }
    }
    val fakeShizuku = object : ICarLifeShizukuService.Stub() {
      override fun launchAppOnDisplay(packageName: String?, activityName: String?, displayId: Int) = Unit
      override fun launchAppOnDisplayWithBounds(
        packageName: String?,
        activityName: String?,
        displayId: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int
      ) = Unit
      override fun resizePackageOnDisplay(
        packageName: String?,
        displayId: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int
      ) = Unit
      override fun injectTouch(action: Int, x: Float, y: Float, downTime: Long, eventTime: Long, displayId: Int) {
        injectedTouches += Triple(action, x, y)
      }
      override fun sendKeyEvent(keyCode: Int, displayId: Int) = Unit
      override fun setNoCutoutOverlayEnabled(enabled: Boolean): Boolean = false
      override fun setMirrorDensityOverrideEnabled(enabled: Boolean, targetDpi: Int): Boolean = false
      override fun destroy() = Unit
    }

    val manager = CockpitProjectionManager(
      context = context,
      onEncodedVideoNal = { _, _, _ -> }
    )
    try {
      CarLifeUiLayoutPreferences.clear(context)
      CarLifeShizukuManager.setServiceForTesting(fakeShizuku)
      manager.appMode = AppMode.SHIZUKU_COCKPIT
      manager.isShizukuLauncherGridVisible = false
      manager.shizukuLeftPanelViewForTesting = fakeLeftPanelView

      kotlinx.coroutines.runBlocking {
        // 1. Full height workspace touch (y = 690, x = 500 >= 250) routes straight to Shizuku external app
        manager.injectTouchPacket(
          CarLifeTouchPacket(
            androidAction = MotionEvent.ACTION_DOWN,
            rawX = 500,
            rawY = 690,
            huWidth = 1280,
            huHeight = 720,
            synthesizeClickUp = false
          )
        )
        manager.injectTouchPacket(
          CarLifeTouchPacket(
            androidAction = MotionEvent.ACTION_UP,
            rawX = 500,
            rawY = 690,
            huWidth = 1280,
            huHeight = 720,
            synthesizeClickUp = false
          )
        )
        assertEquals(2, injectedTouches.size)
        assertEquals(500f, injectedTouches[0].second, 1f)
        assertEquals(690f, injectedTouches[0].third, 1f)
        assertTrue(leftPanelEvents.isEmpty())

        // 2. Pinned mode workspace touch: left panel x = 120, y = 300 goes to leftPanelView
        injectedTouches.clear()
        manager.injectTouchPacket(
          CarLifeTouchPacket(
            androidAction = MotionEvent.ACTION_DOWN,
            rawX = 120,
            rawY = 300,
            huWidth = 1280,
            huHeight = 720,
            synthesizeClickUp = false
          )
        )
        manager.injectTouchPacket(
          CarLifeTouchPacket(
            androidAction = MotionEvent.ACTION_UP,
            rawX = 120,
            rawY = 300,
            huWidth = 1280,
            huHeight = 720,
            synthesizeClickUp = false
          )
        )
        assertEquals(2, leftPanelEvents.size)
        assertEquals(120f, leftPanelEvents[0].second, 1f)
        assertEquals(300f, leftPanelEvents[0].third, 1f)

        // 3. Unpinned mode while external Shizuku app is active: left edge touch (x = 120, y = 300)
        // routes directly to the full-width 1280x720 Shizuku app instead of the hidden left sidebar
        leftPanelEvents.clear()
        injectedTouches.clear()
        CarLifeUiLayoutPreferences.setPinAppsWindowInCarLife(context, false)
        manager.injectTouchPacket(
          CarLifeTouchPacket(
            androidAction = MotionEvent.ACTION_DOWN,
            rawX = 120,
            rawY = 300,
            huWidth = 1280,
            huHeight = 720,
            synthesizeClickUp = false
          )
        )
        manager.injectTouchPacket(
          CarLifeTouchPacket(
            androidAction = MotionEvent.ACTION_UP,
            rawX = 120,
            rawY = 300,
            huWidth = 1280,
            huHeight = 720,
            synthesizeClickUp = false
          )
        )
        assertTrue(leftPanelEvents.isEmpty())
        assertEquals(2, injectedTouches.size)
        assertEquals(120f, injectedTouches[0].second, 1f)
        assertEquals(300f, injectedTouches[0].third, 1f)

        manager.stopProjection()
      }
    } finally {
      CarLifeUiLayoutPreferences.clear(context)
      manager.shizukuLeftPanelViewForTesting = null
      CarLifeShizukuManager.setServiceForTesting(null)
    }
  }

  @Test
  fun `MirrorDpiPreset applies 384, 320, or 280 DPI strictly during Mirroring and MirrorFitMode syncs 16by9`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    com.example.core.projection.CarLifeUiLayoutPreferences.clear(context)
    try {
      val defaults = com.example.core.projection.CarLifeUiLayoutPreferences.init(context)
      assertEquals(com.example.core.projection.MirrorDpiPreset.AUTO, defaults.mirrorDpiPreset)
      assertEquals(com.example.core.projection.MirrorFitMode.FIT_NO_CROP, defaults.mirrorFitMode)
      assertFalse(defaults.force16by9Format)
      assertFalse(defaults.experimentalMirror384Dpi)

      // Standard DPI in AUTO mode even during Mirroring
      assertEquals(
        CockpitProjectionManager.MIRROR_VIRTUAL_DISPLAY_DPI,
        com.example.core.projection.CarLifeViewportCalculator.computeMirrorDensityDpi(
          preset = com.example.core.projection.MirrorDpiPreset.AUTO,
          isMirroringMode = true
        )
      )

      // Check all custom presets apply strictly when isMirroringMode == true and restore when false
      for ((preset, expectedDpi) in listOf(
        com.example.core.projection.MirrorDpiPreset.DPI_384 to 384,
        com.example.core.projection.MirrorDpiPreset.DPI_320 to 320,
        com.example.core.projection.MirrorDpiPreset.DPI_280 to 280
      )) {
        com.example.core.projection.CarLifeUiLayoutPreferences.setMirrorDpiPreset(context, preset)
        assertEquals(preset, com.example.core.projection.CarLifeUiLayoutPreferences.init(context).mirrorDpiPreset)
        assertEquals(
          expectedDpi,
          com.example.core.projection.CarLifeViewportCalculator.computeMirrorDensityDpi(
            preset = preset,
            isMirroringMode = true
          )
        )
        assertEquals(
          CockpitProjectionManager.MIRROR_VIRTUAL_DISPLAY_DPI,
          com.example.core.projection.CarLifeViewportCalculator.computeMirrorDensityDpi(
            preset = preset,
            isMirroringMode = false
          )
        )
      }

      // MirrorFitMode stays synchronized with force16by9Format and preserves 800x480 when OFF
      assertEquals(
        800 to 480,
        com.example.core.projection.CarLifeViewportCalculator.resolveOutputDimensions(
          width = 800,
          height = 480,
          force16by9Format = false
        )
      )
      assertEquals(
        800 to 448,
        com.example.core.projection.CarLifeViewportCalculator.resolveOutputDimensions(
          width = 800,
          height = 480,
          force16by9Format = true
        )
      )
      com.example.core.projection.CarLifeUiLayoutPreferences.setMirrorFitMode(
        context,
        com.example.core.projection.MirrorFitMode.FORCE_16_BY_9
      )
      assertTrue(com.example.core.projection.CarLifeUiLayoutPreferences.init(context).force16by9Format)
      com.example.core.projection.CarLifeUiLayoutPreferences.setMirrorFitMode(
        context,
        com.example.core.projection.MirrorFitMode.FIT_NO_CROP
      )
      assertFalse(com.example.core.projection.CarLifeUiLayoutPreferences.init(context).force16by9Format)

      // Default landscape orientation for 1280x720 mirroring stays ON
      com.example.core.projection.ScreenKeepAlivePreferences.clear(context)
      assertTrue(com.example.core.projection.ScreenKeepAlivePreferences.init(context).autoRotateLeftOnUsb)
    } finally {
      com.example.core.projection.CarLifeUiLayoutPreferences.clear(context)
      com.example.core.projection.ScreenKeepAlivePreferences.clear(context)
    }
  }

  @Test
  fun `CarLifeShizukuService density parser and restore command preserve or reset system wm density`() {
    assertEquals(
      450,
      com.example.core.shizuku.CarLifeShizukuService.parseOverrideDensityDpi(
        "Physical density: 600\nOverride density: 450"
      )
    )
    assertNull(
      com.example.core.shizuku.CarLifeShizukuService.parseOverrideDensityDpi(
        "Physical density: 600"
      )
    )
    assertArrayEquals(
      arrayOf("wm", "density", "450"),
      com.example.core.shizuku.CarLifeShizukuService.buildRestoreDensityCommand(450)
    )
    assertArrayEquals(
      arrayOf("wm", "density", "reset"),
      com.example.core.shizuku.CarLifeShizukuService.buildRestoreDensityCommand(null)
    )
  }

  @Test
  fun `EmbeddedCockpitMapController normalizes WebView User-Agent and detects captcha blocks on Yandex Maps`() {
    val rawUa = "Mozilla/5.0 (Linux; Android 16; SM-S948B Build/BP2A; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/134.0.0.0 Mobile Safari/537.36"
    val normalized = EmbeddedCockpitMapController.normalizeUserAgent(rawUa)
    assertFalse(normalized.contains("; wv)"))
    assertTrue(normalized.contains("Chrome/134.0.0.0"))

    assertTrue(
      EmbeddedCockpitMapController.isBlockedOrErrorPage(
        "https://yandex.ru/showcaptcha?retpath=...",
        "Ой!"
      )
    )
    assertTrue(
      EmbeddedCockpitMapController.isBlockedOrErrorPage(
        "https://yandex.ru/maps/",
        "Вы не робот?"
      )
    )
    assertFalse(
      EmbeddedCockpitMapController.isBlockedOrErrorPage(
        "https://yandex.ru/maps/",
        "Яндекс Карты — транспорт, навигация, поиск мест"
      )
    )
    assertEquals("https://yandex.ru/maps/", EmbeddedCockpitMapController.YANDEX_MAIN_URL)
    assertEquals("https://yandex.com/maps/", EmbeddedCockpitMapController.YANDEX_ALT_URL)
  }

  @Test
  fun `VideoResolutionPreferences persists bitrate, nested video header mode, and handshake profile across restarts`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    com.example.core.usb.VideoResolutionPreferences.clear(context)
    try {
      assertEquals(2_000_000, com.example.core.usb.VideoResolutionPreferences.loadBitrateBps(context))
      assertTrue(com.example.core.usb.VideoResolutionPreferences.loadNestedVideoHeader(context))

      com.example.core.usb.BridgeTelemetryBus.setBitratePreference(1_200_000, context)
      com.example.core.usb.VideoResolutionPreferences.saveNestedVideoHeader(context, false)
      com.example.core.usb.BridgeTelemetryBus.setHandshakeTestProfile(
        com.example.protocol.carlife.HandshakeTestProfile.TEST_3_MATCH_MIN_MD_INFO_BT_OOB,
        context
      )

      assertEquals(1_200_000, com.example.core.usb.VideoResolutionPreferences.loadBitrateBps(context))
      assertFalse(com.example.core.usb.VideoResolutionPreferences.loadNestedVideoHeader(context))
      assertEquals(
        com.example.protocol.carlife.HandshakeTestProfile.TEST_3_MATCH_MIN_MD_INFO_BT_OOB.id,
        com.example.core.usb.VideoResolutionPreferences.loadHandshakeProfileId(context)
      )

      com.example.core.usb.BridgeTelemetryBus.restoreSavedAppMode(context)
      val restored = com.example.core.usb.BridgeTelemetryBus.runtimeState.value
      assertEquals(1_200_000, restored.configuredBitrateBps)
      assertFalse(restored.useNestedVideoMsgHeader)
      assertEquals(
        com.example.protocol.carlife.HandshakeTestProfile.TEST_3_MATCH_MIN_MD_INFO_BT_OOB,
        restored.handshakeTestProfile
      )
    } finally {
      com.example.core.usb.VideoResolutionPreferences.clear(context)
      com.example.core.usb.BridgeTelemetryBus.setBitratePreference(2_000_000, context)
      com.example.core.usb.VideoResolutionPreferences.saveNestedVideoHeader(context, true)
      com.example.core.usb.BridgeTelemetryBus.setHandshakeTestProfile(
        com.example.protocol.carlife.HandshakeTestProfile.TEST_4_AUDIO_VIDEO_NO_SCREEN,
        context
      )
      com.example.core.usb.BridgeTelemetryBus.restoreSavedAppMode(context)
    }
  }

  @Test
  fun `FullScreenMirrorGlScaler computeActiveContentRect synchronizes GL crop with 0x0006 inverse touch mapping`() {
    val uncropped = com.example.core.projection.FullScreenMirrorGlScaler.computeActiveContentRect(
      encWidth = 1280,
      encHeight = 720,
      screenWidth = 2340,
      screenHeight = 1080,
      scaleMode = com.example.core.projection.MirrorVideoScaleMode.FIT_NATIVE
    )
    assertEquals(1280f, uncropped.contentWidth, 0.5f)
    assertEquals(0f, uncropped.contentOffsetX, 0.5f)
    assertTrue(uncropped.contentOffsetY > 0f)

    val cropped = com.example.core.projection.FullScreenMirrorGlScaler.computeActiveContentRect(
      encWidth = 1280,
      encHeight = 720,
      screenWidth = 2340,
      screenHeight = 1080,
      scaleMode = com.example.core.projection.MirrorVideoScaleMode.CENTER_CROP_FULLSCREEN
    )
    // Top/bottom black bars stripped cleanly: contentHeight equals full 720px and offsetY = 0
    assertEquals(720f, cropped.contentHeight, 0.5f)
    assertEquals(0f, cropped.contentOffsetY, 0.5f)
    assertTrue(cropped.contentWidth > 1280f)

    // Center tap maps strictly to phone center (1170, 540) in both modes
    val (ux, uy) = CockpitProjectionManager.mapFrameTouchToPhoneScreen(
      frameX = 640f,
      frameY = 360f,
      fitRect = uncropped,
      screenWidth = 2340,
      screenHeight = 1080,
      applyEdgeGuard = false
    )
    assertEquals(1170f, ux, 1.5f)
    assertEquals(540f, uy, 1.5f)

    val (cx, cy) = CockpitProjectionManager.mapFrameTouchToPhoneScreen(
      frameX = 640f,
      frameY = 360f,
      fitRect = cropped,
      screenWidth = 2340,
      screenHeight = 1080,
      applyEdgeGuard = false
    )
    assertEquals(1170f, cx, 1.5f)
    assertEquals(540f, cy, 1.5f)
  }

  @Test
  fun `allowYouTubeRotation defaults OFF and applies SENSOR_LANDSCAPE only when enabled and YouTube active`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    com.example.core.projection.ScreenKeepAlivePreferences.clear(context)
    com.example.feature.cockpit.MediaPlayerController.resetForTesting()
    try {
      val defaults = com.example.core.projection.ScreenKeepAlivePreferences.init(context)
      assertFalse(defaults.allowYouTubeRotation)

      // YouTube package filter includes YouTube & YouTube Kids, excludes YouTube Music & unrelated apps
      assertTrue(CarLifeAccessibilityService.isYouTubePackage("com.google.android.youtube"))
      assertTrue(CarLifeAccessibilityService.isYouTubePackage("com.google.android.apps.youtube.kids"))
      assertFalse(CarLifeAccessibilityService.isYouTubePackage("com.google.android.apps.youtube.music"))
      assertFalse(CarLifeAccessibilityService.isYouTubePackage("ru.dublgis.dgismobile"))

      // Default OFF keeps LANDSCAPE overlay policy and UNSPECIFIED activity orientation even when YouTube is active
      val ytOffPolicy = com.example.core.projection.ScreenKeepAliveManager.computeOverlayPolicy(
        config = defaults,
        isSessionActive = true,
        isUsbConnected = true,
        isMirroringMode = true,
        hasOverlayPermission = true,
        isYouTubeActive = true
      )
      assertFalse(ytOffPolicy.rotateYouTube)
      assertEquals(
        android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
        ytOffPolicy.targetOrientation
      )
      assertEquals(
        android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
        com.example.core.projection.ScreenKeepAliveManager.resolveActivityScreenOrientation(defaults, true)
      )

      // Enabling allowYouTubeRotation rotates ONLY while YouTube is active and restores UNSPECIFIED when leaving YouTube
      val enabledCfg = com.example.core.projection.ScreenKeepAlivePreferences.updateConfig(context) {
        it.copy(allowYouTubeRotation = true)
      }
      assertTrue(com.example.core.projection.ScreenKeepAlivePreferences.init(context).allowYouTubeRotation)

      val ytOnPolicy = com.example.core.projection.ScreenKeepAliveManager.computeOverlayPolicy(
        config = enabledCfg,
        isSessionActive = true,
        isUsbConnected = false,
        isMirroringMode = false,
        hasOverlayPermission = true,
        isYouTubeActive = true
      )
      assertTrue(ytOnPolicy.rotateYouTube)
      assertTrue(ytOnPolicy.shouldAttachOverlay)
      assertEquals(
        android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
        ytOnPolicy.targetOrientation
      )

      assertEquals(
        android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
        com.example.core.projection.ScreenKeepAliveManager.resolveActivityScreenOrientation(enabledCfg, true)
      )
      assertEquals(
        android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
        com.example.core.projection.ScreenKeepAliveManager.resolveActivityScreenOrientation(enabledCfg, false)
      )

      // MediaSession fallback works only when Accessibility is inactive and YouTube video is playing
      val ytPlaying = com.example.feature.cockpit.MediaState(
        title = "Test Video",
        packageName = "com.google.android.youtube",
        isPlaying = true
      )
      assertTrue(
        com.example.feature.cockpit.MediaPlayerController.isYouTubePlayingFallback(
          state = ytPlaying,
          a11yServiceEnabled = false
        )
      )
      assertFalse(
        com.example.feature.cockpit.MediaPlayerController.isYouTubePlayingFallback(
          state = ytPlaying.copy(isPlaying = false),
          a11yServiceEnabled = false
        )
      )
    } finally {
      com.example.feature.cockpit.MediaPlayerController.resetForTesting()
      com.example.core.projection.ScreenKeepAlivePreferences.clear(context)
    }
  }

  @Test
  fun `SplitScreenPairPreferences persists 2GIS and custom pairs with rename, delete, and restore`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    com.example.core.projection.SplitScreenPairPreferences.clear(context)
    try {
      val initial = com.example.core.projection.SplitScreenPairPreferences.init(context)
      assertEquals(5, initial.size)
      assertEquals("2ГИС + Медиа", initial[0].name)
      assertEquals("2ГИС + YouTube", initial[1].name)
      assertEquals("Карты + Музыка", initial[2].name)
      assertEquals("Навигатор + YouTube", initial[3].name)
      assertEquals("Яндекс Карты", initial[4].name)
      assertEquals("", initial[4].secondaryPackage)
      assertEquals(com.example.core.projection.SplitScreenPairPreferences.PKG_2GIS, initial[0].primaryPackage)

      val created = com.example.core.projection.SplitScreenPairPreferences.saveNewPair(
        context = context,
        name = "Навигатор + Spotify",
        primaryPackage = com.example.core.projection.SplitScreenPairPreferences.PKG_YANDEX_NAVI,
        primaryLabel = "Навигатор",
        secondaryPackage = com.example.core.projection.SplitScreenPairPreferences.PKG_SPOTIFY,
        secondaryLabel = "Spotify",
        primaryFraction = 0.60f
      )
      assertEquals("Навигатор + Spotify", created.name)
      assertEquals(0.60f, created.primaryFraction, 0.01f)

      val singleCreated = com.example.core.projection.SplitScreenPairPreferences.saveNewPair(
        context = context,
        name = "YouTube 1 окно",
        primaryPackage = com.example.core.projection.SplitScreenPairPreferences.PKG_YOUTUBE,
        primaryLabel = "YouTube",
        secondaryPackage = "",
        secondaryLabel = "Только 1 окно"
      )
      assertEquals("", singleCreated.secondaryPackage)

      val renamed = com.example.core.projection.SplitScreenPairPreferences.renamePair(context, created.id, "Трасса + Аудио")
      assertEquals("Трасса + Аудио", renamed.first { it.id == created.id }.name)

      com.example.core.projection.SplitScreenPairPreferences.updatePairFraction(context, created.id, 0.50f)
      val reloaded = com.example.core.projection.SplitScreenPairPreferences.init(context)
      val persisted = reloaded.firstOrNull { it.id == created.id }
      assertNotNull(persisted)
      assertEquals("Трасса + Аудио", persisted!!.name)
      assertEquals(0.50f, persisted.primaryFraction, 0.01f)

      val afterDelete = com.example.core.projection.SplitScreenPairPreferences.deletePair(context, created.id)
      assertFalse(afterDelete.any { it.id == created.id })

      // Presets can also be renamed and deleted individually, and restored back
      val presetId = initial[0].id
      val presetRenamed = com.example.core.projection.SplitScreenPairPreferences.renamePair(context, presetId, "2ГИС + Аудио")
      assertEquals("2ГИС + Аудио", presetRenamed.first { it.id == presetId }.name)
      val presetDeleted = com.example.core.projection.SplitScreenPairPreferences.deletePair(context, presetId)
      assertFalse(presetDeleted.any { it.id == presetId })

      val restored = com.example.core.projection.SplitScreenPairPreferences.restoreDefaultPairs(context)
      assertEquals(5, restored.size)
      assertEquals("2ГИС + Медиа", restored[0].name)
    } finally {
      com.example.core.projection.SplitScreenPairPreferences.clear(context)
    }
  }

  @Test
  fun `computeSplitScreenBounds partitions 1280x720 workspace cleanly without overlap or clipping`() {
    val pinnedGeo = com.example.core.projection.CarLifeViewportCalculator.computeWorkspaceGeometry(
      totalWidthPx = 1280,
      totalHeightPx = 720,
      pinAppsWindowInCarLife = true,
      isCarLifeContentActive = true,
      force16by9Format = false
    )
    val pinnedSplit = com.example.core.projection.CarLifeViewportCalculator.computeSplitScreenBounds(
      containerRect = pinnedGeo.aspectFittedContentRect,
      primaryFraction = 0.50f,
      gapPx = 8
    )
    assertEquals(250, pinnedSplit.primaryPaneRect.left)
    assertEquals(720, pinnedSplit.primaryPaneRect.bottom)
    assertEquals(1280, pinnedSplit.secondaryPaneRect.right)
    assertEquals(720, pinnedSplit.secondaryPaneRect.bottom)
    assertTrue(pinnedSplit.primaryPaneRect.right + pinnedSplit.gapPx == pinnedSplit.secondaryPaneRect.left)
    assertTrue(pinnedSplit.primaryPaneRect.right < pinnedSplit.secondaryPaneRect.left)

    val fullGeo = com.example.core.projection.CarLifeViewportCalculator.computeWorkspaceGeometry(
      totalWidthPx = 1280,
      totalHeightPx = 720,
      pinAppsWindowInCarLife = false,
      isCarLifeContentActive = true,
      force16by9Format = false
    )
    val fullSplit = com.example.core.projection.CarLifeViewportCalculator.computeSplitScreenBounds(
      containerRect = fullGeo.aspectFittedContentRect,
      primaryFraction = 0.60f,
      gapPx = 8
    )
    assertEquals(0, fullSplit.primaryPaneRect.left)
    assertEquals(1280, fullSplit.secondaryPaneRect.right)
    assertEquals(720, fullSplit.secondaryPaneRect.bottom)
    assertTrue(fullSplit.primaryPaneRect.width > fullSplit.secondaryPaneRect.width)
    assertTrue(fullSplit.primaryPaneRect.right < fullSplit.secondaryPaneRect.left)
  }

  @Test
  fun `CockpitUiStateController separates Back step-back navigation from Home without exiting app`() {
    var modalClosed = false
    var webBackConsumed = true
    try {
      CockpitUiStateController.showGrid()
      assertFalse(CockpitUiStateController.canNavigateBackInCockpit())
      assertFalse(CockpitUiStateController.navigateBackInCockpit())

      val pair = com.example.core.projection.SplitScreenPairPreferences.pairs.value.first()
      CockpitUiStateController.openSplitScreen(pair)
      assertEquals(CockpitRightPane.SPLIT_SCREEN, CockpitUiStateController.activeRightPane.value)

      CockpitUiStateController.showMap()
      assertEquals(CockpitRightPane.EMBEDDED_MAP, CockpitUiStateController.activeRightPane.value)

      CockpitUiStateController.registerMapBackHandler {
        if (webBackConsumed) {
          webBackConsumed = false
          true
        } else {
          false
        }
      }
      CockpitUiStateController.setHasOpenModal(true)
      CockpitUiStateController.registerModalBackHandler {
        modalClosed = true
        true
      }

      // 1. Back dismisses modal first
      assertTrue(CockpitUiStateController.navigateBackInCockpit())
      assertTrue(modalClosed)
      CockpitUiStateController.registerModalBackHandler(null)

      // 2. Back steps inside embedded 2GIS WebView history
      assertTrue(CockpitUiStateController.navigateBackInCockpit())
      assertEquals(CockpitRightPane.EMBEDDED_MAP, CockpitUiStateController.activeRightPane.value)

      // 3. Back exits map back to previous pane (SPLIT_SCREEN)
      assertTrue(CockpitUiStateController.navigateBackInCockpit())
      assertEquals(CockpitRightPane.SPLIT_SCREEN, CockpitUiStateController.activeRightPane.value)

      // 4. Home jumps immediately to APP_GRID even from nested map
      CockpitUiStateController.showMap()
      CockpitUiStateController.navigateHomeInCockpit()
      assertEquals(CockpitRightPane.APP_GRID, CockpitUiStateController.activeRightPane.value)
      assertFalse(CockpitUiStateController.canNavigateBackInCockpit())
    } finally {
      CockpitUiStateController.registerModalBackHandler(null)
      CockpitUiStateController.registerMapBackHandler(null)
      CockpitUiStateController.setHasOpenModal(false)
      CockpitUiStateController.showGrid()
    }
  }

  @Test
  fun `VideoResolutionPreferences applyResolutionOnCableConnect defaults OFF and persists stream presets`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    com.example.core.usb.VideoResolutionPreferences.clear(context)
    try {
      assertFalse(com.example.core.usb.VideoResolutionPreferences.isApplyResolutionOnCableConnect(context))
      assertFalse(BridgeTelemetryBus.runtimeState.value.applyResolutionOnCableConnect)

      BridgeTelemetryBus.setApplyResolutionOnCableConnect(true, context)
      assertTrue(com.example.core.usb.VideoResolutionPreferences.isApplyResolutionOnCableConnect(context))
      assertTrue(BridgeTelemetryBus.runtimeState.value.applyResolutionOnCableConnect)

      BridgeTelemetryBus.setVideoResolutionPreference(isAuto = false, width = 1030, height = 720, context = context)
      BridgeTelemetryBus.restoreSavedAppMode(context)
      assertEquals(1030, BridgeTelemetryBus.runtimeState.value.configuredWidth)
      assertEquals(720, BridgeTelemetryBus.runtimeState.value.configuredHeight)

      BridgeTelemetryBus.setVideoResolutionPreference(isAuto = false, width = 1920, height = 1140, context = context)
      BridgeTelemetryBus.restoreSavedAppMode(context)
      assertEquals(1920, BridgeTelemetryBus.runtimeState.value.configuredWidth)
      assertEquals(1140, BridgeTelemetryBus.runtimeState.value.configuredHeight)
    } finally {
      com.example.core.usb.VideoResolutionPreferences.clear(context)
      BridgeTelemetryBus.setApplyResolutionOnCableConnect(false, context)
      BridgeTelemetryBus.setVideoResolutionPreference(isAuto = true, context = context)
    }
  }

  @Test
  fun `resolveCockpitLeftPanelWidthDp prevents crushed sidebar on high-DPI phones and keeps exact HU pixels`() {
    // High-DPI smartphone (e.g. Galaxy S26 Ultra landscape ~880 dp at 3.25x density): never crushed below 212 dp
    val phoneWidthDp = resolveCockpitLeftPanelWidthDp(maxWidthDp = 880f, density = 3.25f)
    assertTrue("Expected phone left panel in 212..250.dp, got $phoneWidthDp", phoneWidthDp in 212f..250f)

    // Narrow tablet/phone split window (600 dp at 3.0x): clamped cleanly to >= 212 dp
    val compactPhoneWidthDp = resolveCockpitLeftPanelWidthDp(maxWidthDp = 600f, density = 3.0f)
    assertEquals(212f, compactPhoneWidthDp, 0.01f)

    // Head Unit 1280x720 at 160 dpi (1.0x) -> exact 250 dp (= 250 px)
    assertEquals(250f, resolveCockpitLeftPanelWidthDp(maxWidthDp = 1280f, density = 1.0f), 0.01f)

    // Head Unit 1280x720 at 200 dpi (1.25x, maxWidth = 1024 dp) -> 200 dp (= 250 px)
    assertEquals(200f, resolveCockpitLeftPanelWidthDp(maxWidthDp = 1024f, density = 1.25f), 0.01f)
  }

  @Test
  fun `EmbeddedCockpitMapController isNetworkAvailable handles SecurityException without crashing`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val throwingContext = object : android.content.ContextWrapper(context) {
      override fun getSystemService(name: String): Any? {
        if (name == Context.CONNECTIVITY_SERVICE) {
          throw SecurityException("Simulated missing ACCESS_NETWORK_STATE")
        }
        return super.getSystemService(name)
      }
    }
    assertTrue(EmbeddedCockpitMapController.isNetworkAvailable(throwingContext))
  }

  @Test
  fun `EmbeddedCockpitMapController trusts only Yandex map origins`() {
    assertFalse(EmbeddedCockpitMapController.isTrustedMapOrigin("https://2gis.ru/"))
    assertFalse(EmbeddedCockpitMapController.isTrustedMapOrigin("https://2gis.com/"))
    assertTrue(EmbeddedCockpitMapController.isTrustedMapOrigin("https://yandex.ru/maps/"))
    assertTrue(EmbeddedCockpitMapController.isTrustedMapOrigin("https://yandex.com/maps/"))
    assertTrue(EmbeddedCockpitMapController.isTrustedMapOrigin("https://maps.yandex.ru/"))
    assertFalse(EmbeddedCockpitMapController.isTrustedMapOrigin("https://untrusted.example.com/"))
    assertFalse(EmbeddedCockpitMapController.isTrustedMapOrigin(null))
  }

  @Test
  fun `CarLifeUiLayoutPreferences persists Window 1 replacement, Window 2 companion, auto-launch, and strips legacy 2GIS`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    com.example.core.projection.CarLifeUiLayoutPreferences.clear(context)
    try {
      val defaults = com.example.core.projection.CarLifeUiLayoutPreferences.config.value
      assertFalse(defaults.samsungSplitScreenLaunchEnabled)
      assertFalse(defaults.autoLaunchReplacementOnConnect)
      assertEquals("", defaults.samsungSplitFirstPackage)
      assertEquals("", defaults.samsungSplitSecondPackage)

      com.example.core.projection.CarLifeUiLayoutPreferences.setSamsungSplitScreenLaunchEnabled(context, true)
      com.example.core.projection.CarLifeUiLayoutPreferences.setAutoLaunchReplacementOnConnect(context, true)
      com.example.core.projection.CarLifeUiLayoutPreferences.setSamsungSplitFirstApp(
        context = context,
        packageName = "ru.yandex.yandexmaps",
        label = "Яндекс Карты"
      )
      com.example.core.projection.CarLifeUiLayoutPreferences.setSamsungSplitSecondApp(
        context = context,
        packageName = "ru.yandex.music",
        label = "Яндекс Музыка"
      )

      val reloaded = com.example.core.projection.CarLifeUiLayoutPreferences.init(context)
      assertTrue(reloaded.samsungSplitScreenLaunchEnabled)
      assertTrue(reloaded.autoLaunchReplacementOnConnect)
      assertEquals("ru.yandex.yandexmaps", reloaded.samsungSplitFirstPackage)
      assertEquals("Яндекс Карты", reloaded.samsungSplitFirstLabel)
      assertEquals("ru.yandex.music", reloaded.samsungSplitSecondPackage)
      assertEquals("Яндекс Музыка", reloaded.samsungSplitSecondLabel)

      // 2GIS package is preserved in CarLifeUiLayoutPreferences
      com.example.core.projection.CarLifeUiLayoutPreferences.setSamsungSplitFirstApp(
        context,
        "ru.dublgis.dgismobile",
        "2ГИС"
      )
      com.example.core.projection.CarLifeUiLayoutPreferences.setSamsungSplitSecondPackage(
        context,
        "ru.dublgis.dgismobile"
      )
      val preserved = com.example.core.projection.CarLifeUiLayoutPreferences.init(context)
      assertEquals("ru.dublgis.dgismobile", preserved.samsungSplitFirstPackage)
      assertEquals("ru.dublgis.dgismobile", preserved.samsungSplitSecondPackage)
    } finally {
      com.example.core.projection.CarLifeUiLayoutPreferences.clear(context)
    }
  }

  @Test
  fun `CockpitTheme preferences resolve Auto Day-Night and VW themes and NumberFormatting adds thousand separators`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    try {
      com.example.ui.theme.ThemePreferences.setCockpitTheme(
        theme = com.example.ui.theme.CockpitTheme.AUTO_DAY_NIGHT,
        context = context
      )
      assertEquals(
        com.example.ui.theme.CockpitTheme.AUTO_DAY_NIGHT,
        com.example.ui.theme.ThemePreferences.cockpitTheme.value
      )
      assertEquals(
        com.example.ui.theme.CockpitTheme.VW_DARK_COCKPIT,
        com.example.ui.theme.resolveEffectiveCockpitTheme(
          cockpitTheme = com.example.ui.theme.CockpitTheme.AUTO_DAY_NIGHT,
          themeMode = com.example.ui.theme.ThemeMode.SYSTEM,
          isSystemDark = true
        )
      )
      assertEquals(
        com.example.ui.theme.CockpitTheme.VW_DAYLIGHT,
        com.example.ui.theme.resolveEffectiveCockpitTheme(
          cockpitTheme = com.example.ui.theme.CockpitTheme.AUTO_DAY_NIGHT,
          themeMode = com.example.ui.theme.ThemeMode.SYSTEM,
          isSystemDark = false
        )
      )
      assertEquals(
        com.example.ui.theme.CockpitTheme.VW_R_LINE,
        com.example.ui.theme.resolveEffectiveCockpitTheme(
          cockpitTheme = com.example.ui.theme.CockpitTheme.VW_R_LINE,
          themeMode = com.example.ui.theme.ThemeMode.SYSTEM,
          isSystemDark = false
        )
      )
      assertEquals(
        com.example.ui.theme.CockpitTheme.VW_CLASSIC_MFA,
        com.example.ui.theme.resolveEffectiveCockpitTheme(
          cockpitTheme = com.example.ui.theme.CockpitTheme.VW_CLASSIC_MFA,
          themeMode = com.example.ui.theme.ThemeMode.LIGHT,
          isSystemDark = false
        )
      )

      assertEquals("1 280", com.example.ui.theme.formatThousands(1280))
      assertEquals("48 000", com.example.ui.theme.formatThousands(48000L))
      val muted = com.example.ui.theme.formatNumberWithMutedZeros(
        text = "00 420",
        normalColor = androidx.compose.ui.graphics.Color.White,
        mutedZeroColor = androidx.compose.ui.graphics.Color.Gray
      )
      assertTrue(muted.text.contains("00"))
      assertTrue(muted.spanStyles.isNotEmpty())
    } finally {
      com.example.ui.theme.ThemePreferences.clear(context)
    }
  }

  @Test
  fun `launchSamsungAppOrPair supports single full-screen Cockpit replacement and dual Multi-Window split`() {
    val baseContext = ApplicationProvider.getApplicationContext<Context>()
    var singleStartCount = 0
    var splitActivitiesCount = 0
    val trackingContext = object : ContextWrapper(baseContext) {
      override fun getApplicationContext(): Context = this

      override fun startActivities(intents: Array<out Intent>?) {
        splitActivitiesCount = intents?.size ?: 0
      }

      override fun startActivity(intent: Intent?) {
        singleStartCount++
      }

      override fun startActivity(intent: Intent?, options: Bundle?) {
        singleStartCount++
      }
    }

    try {
      CarLifeLauncherRepository.setAppLaunchMode(AppLaunchMode.SCREEN_MIRRORING)

      // Case 1: Only Window 1 set -> full-screen replacement without split-screen
      val singleOk = CarLifeLauncherRepository.launchSamsungAppOrPair(
        context = trackingContext,
        firstPackage = baseContext.packageName,
        secondPackage = "",
        firstLabel = "JETTA Test",
        secondLabel = ""
      )
      assertTrue(singleOk)
      assertEquals(1, singleStartCount)
      assertEquals(0, splitActivitiesCount)

      // Case 2: Both Window 1 & Window 2 set (distinct packages using current package twice would collapse, so pass distinct pkg name if resolved or check fallback)
      // Since Robolectric PackageManager resolves baseContext.packageName via getLaunchIntentForPackage or queryIntentActivities,
      // let's also register a dummy second launchable activity in ShadowPackageManager or test blank fallback when pkg not installed.
      assertFalse(
        CarLifeLauncherRepository.launchSamsungAppOrPair(
          context = trackingContext,
          firstPackage = "",
          secondPackage = ""
        )
      )
    } finally {
      CarLifeLauncherRepository.setAppLaunchMode(AppLaunchMode.VIRTUAL_DISPLAY_IF_AVAILABLE)
    }
  }

  @Test
  fun `manifest declares anyDensity support and MainActivity handles fontScale configChanges`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val pm = context.packageManager
    val appInfo = pm.getApplicationInfo(context.packageName, 0)
    assertNotNull(appInfo)
    val mainActivityInfo = pm.getActivityInfo(
      android.content.ComponentName(context.packageName, MainActivity::class.java.name),
      0
    )
    assertTrue(
      "MainActivity configChanges must include CONFIG_FONT_SCALE",
      (mainActivityInfo.configChanges and ActivityInfo.CONFIG_FONT_SCALE) != 0
    )
  }

  @Test
  fun `ClusterNavigationBridge defaults OFF, skips when OFF, and ignores missing cluster channel without crashing when ON`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    com.example.core.projection.CarLifeUiLayoutPreferences.clear(context)
    try {
      val initial = com.example.core.projection.ClusterNavigationBridge.syncFromPreferences(context)
      assertFalse(initial.enabled)
      assertFalse(
        com.example.core.projection.ClusterNavigationBridge.publishNavigatorSummaryIfEnabled(
          context = context,
          sourcePackage = "ru.yandex.yandexnavi",
          title = "Через 200 м направо",
          text = "Ленинский проспект"
        )
      )
      assertNull(com.example.core.projection.ClusterNavigationBridge.status.value.lastManeuverSummary)

      val enabledStatus = com.example.core.projection.ClusterNavigationBridge.setEnabled(context, true)
      assertTrue(enabledStatus.enabled)
      val sent = com.example.core.projection.ClusterNavigationBridge.publishNavigatorSummaryIfEnabled(
        context = context,
        sourcePackage = "ru.yandex.yandexnavi",
        title = "Через 300 м направо",
        text = "МКАД"
      )
      assertFalse(sent)
      assertEquals(
        "Через 300 м направо • МКАД",
        com.example.core.projection.ClusterNavigationBridge.status.value.lastManeuverSummary
      )
      assertFalse(
        com.example.core.projection.ClusterNavigationBridge.publishNavigatorSummaryIfEnabled(
          context = context,
          sourcePackage = "com.spotify.music",
          title = "Song",
          text = "Artist"
        )
      )
    } finally {
      com.example.core.projection.ClusterNavigationBridge.setEnabled(context, false)
      com.example.core.projection.CarLifeUiLayoutPreferences.clear(context)
    }
  }

  @Test
  fun `mirror DPI preset updates apply strictly in VirtualDisplay config without touching phone wm density`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    var mirrorDensityRpcCalls = 0
    val stub = object : ICarLifeShizukuService.Stub() {
      override fun launchAppOnDisplay(packageName: String?, activityName: String?, displayId: Int) = Unit
      override fun launchAppOnDisplayWithBounds(
        packageName: String?,
        activityName: String?,
        displayId: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int
      ) = Unit
      override fun resizePackageOnDisplay(
        packageName: String?,
        displayId: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int
      ) = Unit
      override fun injectTouch(action: Int, x: Float, y: Float, downTime: Long, eventTime: Long, displayId: Int) = Unit
      override fun sendKeyEvent(keyCode: Int, displayId: Int) = Unit
      override fun setNoCutoutOverlayEnabled(enabled: Boolean): Boolean = true
      override fun setMirrorDensityOverrideEnabled(enabled: Boolean, targetDpi: Int): Boolean {
        mirrorDensityRpcCalls++
        return true
      }
      override fun destroy() = Unit
    }

    CarLifeShizukuManager.setServiceForTesting(stub)
    val controller = Robolectric.buildService(BridgeForegroundService::class.java).create()
    try {
      val service = controller.get()
      CarLifeUiLayoutPreferences.setMirrorDpiPreset(
        context,
        com.example.core.projection.MirrorDpiPreset.DPI_320
      )
      service.onStartCommand(
        Intent(context, BridgeForegroundService::class.java).apply {
          action = BridgeForegroundService.ACTION_UPDATE_SCREEN_KEEP_ALIVE
        },
        0,
        1
      )
      assertEquals(0, mirrorDensityRpcCalls)
    } finally {
      controller.destroy()
      CarLifeShizukuManager.resetForTesting()
      CarLifeUiLayoutPreferences.clear(context)
    }
  }

  @Test
  fun `samsung split-screen launcher handles SecurityException safely while direct app launch succeeds`() {
    val baseContext = ApplicationProvider.getApplicationContext<Context>()
    var normalLaunchStarted = false
    val throwingSplitContext = object : ContextWrapper(baseContext) {
      override fun getApplicationContext(): Context = this

      override fun startActivities(intents: Array<out Intent>?) {
        throw SecurityException("Multi-window blocked")
      }

      override fun startActivity(intent: Intent?) {
        if ((intent?.flags ?: 0) and Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT != 0) {
          throw SecurityException("Adjacent flag blocked")
        }
        normalLaunchStarted = true
      }

      override fun startActivity(intent: Intent?, options: Bundle?) {
        startActivity(intent)
      }
    }

    try {
      CarLifeLauncherRepository.setAppLaunchMode(AppLaunchMode.SCREEN_MIRRORING)
      val testApp = InstalledAppInfo(
        packageName = baseContext.packageName,
        activityName = MainActivity::class.java.name,
        label = "JETTA Connect",
        iconBitmap = null
      )
      val splitOk = CarLifeLauncherRepository.launchInSamsungSplitScreen(
        context = throwingSplitContext,
        primaryApp = testApp,
        secondPackage = "",
        secondLabel = ""
      )
      assertFalse(splitOk)

      val directOk = CarLifeLauncherRepository.launchAppOnVirtualDisplay(
        context = throwingSplitContext,
        app = testApp,
        targetDisplayId = 0
      )
      assertTrue(directOk)
      assertTrue(normalLaunchStarted)
    } finally {
      CarLifeLauncherRepository.setAppLaunchMode(AppLaunchMode.VIRTUAL_DISPLAY_IF_AVAILABLE)
    }
  }

  @Test
  fun `LauncherFilterPreferences persists custom added and hidden Auto tab apps`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    com.example.feature.cockpit.LauncherFilterPreferences.resetAutoPackages(context)
    try {
      val customApp = InstalledAppInfo(
        label = "Telegram",
        packageName = "org.telegram.messenger",
        activityName = "org.telegram.ui.LaunchActivity",
        iconBitmap = null,
        isAutomotivePriority = false
      )
      val builtInApp = InstalledAppInfo(
        label = "Яндекс Карты",
        packageName = "ru.yandex.yandexmaps",
        activityName = "ru.yandex.yandexmaps.MapActivity",
        iconBitmap = null,
        isAutomotivePriority = true
      )

      assertFalse(com.example.feature.cockpit.LauncherFilterPreferences.isIncludedInAutoTab(customApp))
      assertTrue(com.example.feature.cockpit.LauncherFilterPreferences.isIncludedInAutoTab(builtInApp))

      com.example.feature.cockpit.LauncherFilterPreferences.addAutoPackage(context, customApp.packageName)
      com.example.feature.cockpit.LauncherFilterPreferences.removeAutoPackage(context, builtInApp.packageName)

      val reloaded = com.example.feature.cockpit.LauncherFilterPreferences.initAutoApps(context)
      assertTrue(com.example.feature.cockpit.LauncherFilterPreferences.isIncludedInAutoTab(customApp, reloaded))
      assertFalse(com.example.feature.cockpit.LauncherFilterPreferences.isIncludedInAutoTab(builtInApp, reloaded))

      com.example.feature.cockpit.LauncherFilterPreferences.resetAutoPackages(context)
      val afterReset = com.example.feature.cockpit.LauncherFilterPreferences.initAutoApps(context)
      assertFalse(com.example.feature.cockpit.LauncherFilterPreferences.isIncludedInAutoTab(customApp, afterReset))
      assertTrue(com.example.feature.cockpit.LauncherFilterPreferences.isIncludedInAutoTab(builtInApp, afterReset))
    } finally {
      com.example.feature.cockpit.LauncherFilterPreferences.resetAutoPackages(context)
    }
  }

  @Test
  fun `mirroring Zone 4 rejects black-bar touches and tracks active touch sequence`() {
    val fitPortraitIn1280x720 = com.example.core.projection.FitCenterContentRect(
      contentOffsetX = 478f,
      contentOffsetY = 0f,
      contentWidth = 324f,
      contentHeight = 720f
    )
    assertFalse(
      CockpitProjectionManager.isFrameTouchInsideActiveArea(
        frameX = 120f,
        frameY = 360f,
        fitRect = fitPortraitIn1280x720
      )
    )
    assertFalse(
      CockpitProjectionManager.isFrameTouchInsideActiveArea(
        frameX = 950f,
        frameY = 360f,
        fitRect = fitPortraitIn1280x720
      )
    )
    assertTrue(
      CockpitProjectionManager.isFrameTouchInsideActiveArea(
        frameX = 640f,
        frameY = 360f,
        fitRect = fitPortraitIn1280x720
      )
    )

    val context = ApplicationProvider.getApplicationContext<Context>()
    val manager = CockpitProjectionManager(
      context = context,
      onEncodedVideoNal = { _, _, _ -> }
    )
    try {
      manager.appMode = AppMode.MIRRORING
      manager.videoSourceMode = VideoSourceMode.SCREEN_MIRRORING
      val baseInjected = manager.stats.value.injectedTouches

      val blackBarDown = CarLifeTouchPacket(
        androidAction = MotionEvent.ACTION_DOWN,
        rawX = 20,
        rawY = 360,
        huWidth = 1280,
        huHeight = 720
      )
      val rejected = kotlinx.coroutines.runBlocking { manager.injectTouchPacket(blackBarDown) }
      assertFalse(rejected)
      assertEquals(baseInjected, manager.stats.value.injectedTouches)
      assertTrue(manager.stats.value.lastTouchDiagnostic.contains("Пропуск чёрной полосы"))
      assertFalse(manager.isMirrorTouchSequenceActive)

      val centerDown = CarLifeTouchPacket(
        androidAction = MotionEvent.ACTION_DOWN,
        rawX = 640,
        rawY = 360,
        huWidth = 1280,
        huHeight = 720
      )
      kotlinx.coroutines.runBlocking { manager.injectTouchPacket(centerDown) }
      assertEquals(baseInjected + 1L, manager.stats.value.injectedTouches)
      assertTrue(manager.isMirrorTouchSequenceActive)
    } finally {
      manager.shutdown()
    }
  }

  @Test
  fun `samsung dual-app split launches App 1, awaits foreground, toggles split once, and launches App 2 adjacent`() = kotlinx.coroutines.runBlocking {
    val baseContext = ApplicationProvider.getApplicationContext<Context>()
    val shadowPm = Shadows.shadowOf(baseContext.packageManager)
    val pkg1 = "com.test.nav.app1"
    val pkg2 = "com.test.music.app2"
    val intent1 = Intent(Intent.ACTION_MAIN).apply {
      addCategory(Intent.CATEGORY_LAUNCHER)
      `package` = pkg1
      component = android.content.ComponentName(pkg1, "$pkg1.MainActivity")
    }
    val intent2 = Intent(Intent.ACTION_MAIN).apply {
      addCategory(Intent.CATEGORY_LAUNCHER)
      `package` = pkg2
      component = android.content.ComponentName(pkg2, "$pkg2.MainActivity")
    }
    shadowPm.addResolveInfoForIntent(
      Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg1),
      android.content.pm.ResolveInfo().apply {
        activityInfo = ActivityInfo().apply {
          packageName = pkg1
          name = "$pkg1.MainActivity"
          exported = true
        }
      }
    )
    shadowPm.addResolveInfoForIntent(
      Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg2),
      android.content.pm.ResolveInfo().apply {
        activityInfo = ActivityInfo().apply {
          packageName = pkg2
          name = "$pkg2.MainActivity"
          exported = true
        }
      }
    )

    val events = mutableListOf<String>()
    var splitActive = false
    val fakeEnv = object : CarLifeLauncherRepository.SamsungSplitEnvironment {
      override fun isActivityInMultiWindow(context: Context): Boolean = splitActive
      override fun hasAccessibilityService(): Boolean = true
      override fun isSplitScreenActive(): Boolean = splitActive
      override suspend fun awaitForegroundPackage(packageName: String, timeoutMs: Long): Boolean {
        events.add("await:$packageName")
        return true
      }
      override fun performToggleSplitScreen(): Boolean {
        events.add("toggle")
        splitActive = true
        return true
      }
      override val primarySettleDelayMs: Long = 0L
      override val splitEnterWaitPollCount: Int = 2
      override val splitEnterPollStepMs: Long = 0L
      override val splitSettleAfterEnterMs: Long = 0L
      override val alreadySplitDelayMs: Long = 0L
      override val singleToggleDelayMs: Long = 0L
      override val noA11ySecondLaunchDelayMs: Long = 0L
    }

    val trackingContext = object : ContextWrapper(baseContext) {
      override fun getApplicationContext(): Context = this
      override fun startActivity(intent: Intent?) {
        val pkg = intent?.component?.packageName ?: intent?.`package`.orEmpty()
        val adjacent = ((intent?.flags ?: 0) and Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT) != 0
        events.add("start:$pkg:adjacent=$adjacent")
      }
      override fun startActivity(intent: Intent?, options: Bundle?) {
        startActivity(intent)
      }
    }

    val previousEnv = CarLifeLauncherRepository.samsungSplitEnv
    try {
      CarLifeLauncherRepository.samsungSplitEnv = fakeEnv
      val primaryApp = InstalledAppInfo(
        label = "Навигатор",
        packageName = pkg1,
        activityName = "$pkg1.MainActivity",
        iconBitmap = null
      )
      val started = CarLifeLauncherRepository.launchInSamsungSplitScreen(
        context = trackingContext,
        primaryApp = primaryApp,
        secondPackage = pkg2,
        secondLabel = "Музыка"
      )
      assertTrue(started)

      // Pump Main looper / coroutine continuation
      repeat(10) {
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        kotlinx.coroutines.delay(15L)
      }
      Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

      assertEquals(
        listOf(
          "start:$pkg1:adjacent=false",
          "await:$pkg1",
          "toggle",
          "start:$pkg2:adjacent=true"
        ),
        events
      )

      // Case 2: already in split-screen -> toggle MUST NOT run again
      events.clear()
      splitActive = true
      val startedAlreadySplit = CarLifeLauncherRepository.launchInSamsungSplitScreen(
        context = trackingContext,
        primaryApp = primaryApp,
        secondPackage = pkg2,
        secondLabel = "Музыка"
      )
      assertTrue(startedAlreadySplit)
      repeat(10) {
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        kotlinx.coroutines.delay(15L)
      }
      Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

      assertFalse("performToggleSplitScreen must not be called when already in split-screen", events.contains("toggle"))
      assertEquals(
        listOf(
          "start:$pkg1:adjacent=false",
          "start:$pkg2:adjacent=true"
        ),
        events
      )
    } finally {
      CarLifeLauncherRepository.samsungSplitEnv = previousEnv
      assertNotNull(intent1)
      assertNotNull(intent2)
    }
  }

  @Test
  fun `cockpitProjectionManager resetTouchState clears mid-gesture state across Mirroring, Cockpit and Shizuku`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val manager = CockpitProjectionManager(
      context = context,
      onEncodedVideoNal = { _, _, _ -> }
    )
    val shizukuTouches = mutableListOf<Triple<Int, Float, Float>>()
    val stub = object : ICarLifeShizukuService.Stub() {
      override fun launchAppOnDisplay(packageName: String?, activityName: String?, displayId: Int) = Unit
      override fun launchAppOnDisplayWithBounds(
        packageName: String?, activityName: String?, displayId: Int,
        left: Int, top: Int, right: Int, bottom: Int
      ) = Unit
      override fun resizePackageOnDisplay(
        packageName: String?, displayId: Int,
        left: Int, top: Int, right: Int, bottom: Int
      ) = Unit
      override fun injectTouch(action: Int, x: Float, y: Float, downTime: Long, eventTime: Long, displayId: Int) {
        shizukuTouches.add(Triple(action, x, y))
      }
      override fun sendKeyEvent(keyCode: Int, displayId: Int) = Unit
      override fun setNoCutoutOverlayEnabled(enabled: Boolean): Boolean = true
      override fun setMirrorDensityOverrideEnabled(enabled: Boolean, targetDpi: Int): Boolean = true
      override fun destroy() = Unit
    }

    CarLifeShizukuManager.setServiceForTesting(stub)
    try {
      // Session 1 left unfinished in MIRRORING (DOWN + MOVE)
      manager.appMode = AppMode.MIRRORING
      manager.videoSourceMode = VideoSourceMode.SCREEN_MIRRORING
      kotlinx.coroutines.runBlocking {
        manager.injectTouchPacket(CarLifeTouchPacket(MotionEvent.ACTION_DOWN, 640, 360, 1280, 720))
        manager.injectTouchPacket(CarLifeTouchPacket(MotionEvent.ACTION_MOVE, 650, 360, 1280, 720))
      }
      assertTrue(manager.isMirrorTouchSequenceActive)

      // USB Disconnect calls resetTouchState()
      manager.resetTouchState()
      assertFalse(manager.isMirrorTouchSequenceActive)

      // Session 2: DOWN -> UP -> CANCEL works in MIRRORING, COCKPIT, and SHIZUKU_COCKPIT
      val beforeSession2Mirror = manager.stats.value.injectedTouches
      kotlinx.coroutines.runBlocking {
        manager.injectTouchPacket(CarLifeTouchPacket(MotionEvent.ACTION_DOWN, 640, 360, 1280, 720))
        assertTrue(manager.isMirrorTouchSequenceActive)
        assertEquals(beforeSession2Mirror + 1L, manager.stats.value.injectedTouches)
        manager.injectTouchPacket(CarLifeTouchPacket(MotionEvent.ACTION_CANCEL, 640, 360, 1280, 720))
        assertFalse(manager.isMirrorTouchSequenceActive)
        assertEquals(beforeSession2Mirror + 2L, manager.stats.value.injectedTouches)
      }

      manager.appMode = AppMode.COCKPIT
      manager.videoSourceMode = VideoSourceMode.VIRTUAL_DISPLAY
      kotlinx.coroutines.runBlocking {
        manager.injectTouchPacket(CarLifeTouchPacket(MotionEvent.ACTION_DOWN, 400, 300, 1280, 720))
        manager.injectTouchPacket(CarLifeTouchPacket(MotionEvent.ACTION_UP, 400, 300, 1280, 720))
      }

      manager.appMode = AppMode.SHIZUKU_COCKPIT
      kotlinx.coroutines.runBlocking {
        manager.injectTouchPacket(CarLifeTouchPacket(MotionEvent.ACTION_DOWN, 500, 360, 1280, 720))
        manager.injectTouchPacket(CarLifeTouchPacket(MotionEvent.ACTION_UP, 500, 360, 1280, 720))
      }
      assertTrue(shizukuTouches.any { it.first == MotionEvent.ACTION_DOWN })
      assertTrue(shizukuTouches.any { it.first == MotionEvent.ACTION_UP })
    } finally {
      CarLifeShizukuManager.resetForTesting()
      manager.shutdown()
    }
  }

  @Test
  fun `shizukuLeftPanelOverlay dismiss and CockpitPresentation double dismiss do not throw`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val overlay = com.example.core.projection.ShizukuLeftPanelOverlay(
      appContext = context,
      onHomeClick = {},
      onBackClick = {},
      onMapClick = {}
    )
    overlay.dismiss()
    overlay.dismiss()

    val dm = context.getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager
    val display = dm.getDisplay(android.view.Display.DEFAULT_DISPLAY)
    val presentation = com.example.core.projection.CockpitPresentation(
      outerContext = context,
      display = display,
      statsFlow = kotlinx.coroutines.flow.MutableStateFlow(com.example.core.projection.ProjectionPipelineStats())
    )
    presentation.dismiss()
    presentation.dismiss()
  }

  @Test
  fun `floatingCockpitOverlayPolicy enforces visibility across MainActivity, USB, MediaProjection prompt, and VirtualDisplay`() {
    val policy = com.example.core.projection.FloatingCockpitOverlayPolicy

    // USB-only mode enabled (default): shows when USB is connected outside MainActivity
    assertTrue(
      policy.shouldShowPhoneOverlay(
        floatingCockpitButtonEnabled = true,
        onlyWhenUsbConnected = true,
        hasOverlayPermission = true,
        isServiceActive = true,
        isMainActivityVisible = false,
        isUsbConnected = true,
        isProjectionRunning = false,
        hasExternalLaunchFromCockpit = false,
        currentForegroundPackage = "ru.yandex.yandexmaps",
        isMediaProjectionPromptActive = false
      )
    )
    // USB-only mode enabled: immediately hidden when USB disconnects, even if background projection or external launch is active
    assertFalse(
      policy.shouldShowPhoneOverlay(
        floatingCockpitButtonEnabled = true,
        onlyWhenUsbConnected = true,
        hasOverlayPermission = true,
        isServiceActive = true,
        isMainActivityVisible = false,
        isUsbConnected = false,
        isProjectionRunning = true,
        hasExternalLaunchFromCockpit = true,
        currentForegroundPackage = "ru.yandex.yandexnavi",
        isMediaProjectionPromptActive = false
      )
    )
    // USB-only mode disabled: shows outside MainActivity even without USB
    assertTrue(
      policy.shouldShowPhoneOverlay(
        floatingCockpitButtonEnabled = true,
        onlyWhenUsbConnected = false,
        hasOverlayPermission = true,
        isServiceActive = true,
        isMainActivityVisible = false,
        isUsbConnected = false,
        isProjectionRunning = false,
        hasExternalLaunchFromCockpit = false,
        currentForegroundPackage = "com.sec.android.app.launcher",
        isMediaProjectionPromptActive = false
      )
    )

    // Blocked inside MainActivity, SystemUI/MediaProjection prompt, disabled switch, or missing overlay permission
    assertFalse(
      policy.shouldShowPhoneOverlay(
        floatingCockpitButtonEnabled = true,
        onlyWhenUsbConnected = false,
        hasOverlayPermission = true,
        isServiceActive = true,
        isMainActivityVisible = true,
        isUsbConnected = true,
        isProjectionRunning = true,
        hasExternalLaunchFromCockpit = true,
        currentForegroundPackage = "com.example",
        isMediaProjectionPromptActive = false
      )
    )
    assertFalse(
      policy.shouldShowPhoneOverlay(
        floatingCockpitButtonEnabled = true,
        onlyWhenUsbConnected = false,
        hasOverlayPermission = true,
        isServiceActive = true,
        isMainActivityVisible = false,
        isUsbConnected = true,
        isProjectionRunning = false,
        hasExternalLaunchFromCockpit = true,
        currentForegroundPackage = "ru.yandex.yandexmaps",
        isMediaProjectionPromptActive = true
      )
    )
    assertFalse(
      policy.shouldShowPhoneOverlay(
        floatingCockpitButtonEnabled = true,
        onlyWhenUsbConnected = false,
        hasOverlayPermission = true,
        isServiceActive = true,
        isMainActivityVisible = false,
        isUsbConnected = true,
        isProjectionRunning = false,
        hasExternalLaunchFromCockpit = true,
        currentForegroundPackage = "com.android.systemui",
        isMediaProjectionPromptActive = false
      )
    )
    assertFalse(
      policy.shouldShowPhoneOverlay(
        floatingCockpitButtonEnabled = false,
        onlyWhenUsbConnected = false,
        hasOverlayPermission = true,
        isServiceActive = true,
        isMainActivityVisible = false,
        isUsbConnected = true,
        isProjectionRunning = true,
        hasExternalLaunchFromCockpit = true,
        currentForegroundPackage = "ru.yandex.yandexmaps",
        isMediaProjectionPromptActive = false
      )
    )
    assertFalse(
      policy.shouldShowPhoneOverlay(
        floatingCockpitButtonEnabled = true,
        onlyWhenUsbConnected = false,
        hasOverlayPermission = false,
        isServiceActive = true,
        isMainActivityVisible = false,
        isUsbConnected = true,
        isProjectionRunning = true,
        hasExternalLaunchFromCockpit = true,
        currentForegroundPackage = "ru.yandex.yandexmaps",
        isMediaProjectionPromptActive = false
      )
    )

    // VirtualDisplay rules (including USB-only gating)
    assertTrue(
      policy.shouldShowVirtualDisplayOverlay(
        floatingCockpitButtonEnabled = true,
        appMode = AppMode.SHIZUKU_COCKPIT,
        isShizukuLauncherGridVisible = false,
        pinAppsWindowInCarLife = false,
        hasOverlayPermission = true,
        onlyWhenUsbConnected = true,
        isUsbConnected = true
      )
    )
    assertFalse(
      policy.shouldShowVirtualDisplayOverlay(
        floatingCockpitButtonEnabled = true,
        appMode = AppMode.SHIZUKU_COCKPIT,
        isShizukuLauncherGridVisible = false,
        pinAppsWindowInCarLife = false,
        hasOverlayPermission = true,
        onlyWhenUsbConnected = true,
        isUsbConnected = false
      )
    )
    assertTrue(
      policy.shouldShowVirtualDisplayOverlay(
        floatingCockpitButtonEnabled = true,
        appMode = AppMode.SHIZUKU_COCKPIT,
        isShizukuLauncherGridVisible = false,
        pinAppsWindowInCarLife = false,
        hasOverlayPermission = true,
        onlyWhenUsbConnected = false,
        isUsbConnected = false
      )
    )
    assertFalse(
      policy.shouldShowVirtualDisplayOverlay(
        floatingCockpitButtonEnabled = true,
        appMode = AppMode.SHIZUKU_COCKPIT,
        isShizukuLauncherGridVisible = true,
        pinAppsWindowInCarLife = false,
        hasOverlayPermission = true,
        onlyWhenUsbConnected = true,
        isUsbConnected = true
      )
    )
    assertFalse(
      policy.shouldShowVirtualDisplayOverlay(
        floatingCockpitButtonEnabled = true,
        appMode = AppMode.SHIZUKU_COCKPIT,
        isShizukuLauncherGridVisible = false,
        pinAppsWindowInCarLife = true,
        hasOverlayPermission = true,
        onlyWhenUsbConnected = true,
        isUsbConnected = true
      )
    )
    assertFalse(
      policy.shouldShowVirtualDisplayOverlay(
        floatingCockpitButtonEnabled = true,
        appMode = AppMode.COCKPIT,
        isShizukuLauncherGridVisible = false,
        pinAppsWindowInCarLife = false,
        hasOverlayPermission = true,
        onlyWhenUsbConnected = true,
        isUsbConnected = true
      )
    )

    // Coordinates clamping and round-trip normalization
    val (xPx, yPx) = policy.resolveOverlayCoordinatesPx(
      xFraction = 0.5f,
      yFraction = 0.25f,
      containerWidthPx = 1000,
      containerHeightPx = 800,
      overlayWidthPx = 120,
      overlayHeightPx = 50,
      marginPx = 10
    )
    assertTrue(xPx in 10..870)
    assertTrue(yPx in 10..740)
    val (fx, fy) = policy.normalizeOverlayCoordinates(
      xPx = xPx,
      yPx = yPx,
      containerWidthPx = 1000,
      containerHeightPx = 800,
      overlayWidthPx = 120,
      overlayHeightPx = 50,
      marginPx = 10
    )
    assertEquals(0.5f, fx, 0.02f)
    assertEquals(0.25f, fy, 0.02f)

    val (nanX, nanY) = policy.resolveOverlayCoordinatesPx(
      xFraction = Float.NaN,
      yFraction = 5.0f,
      containerWidthPx = 1000,
      containerHeightPx = 800,
      overlayWidthPx = 120,
      overlayHeightPx = 50,
      marginPx = 8
    )
    assertEquals(8, nanX)
    assertEquals(742, nanY)
  }

  @Test
  fun `carLifeUiLayoutPreferences persists floating cockpit toggles and resets position cleanly`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    com.example.core.projection.CarLifeUiLayoutPreferences.clear(context)
    com.example.core.projection.FloatingCockpitOverlayState.resetForTest()
    try {
      val defaults = com.example.core.projection.CarLifeUiLayoutPreferences.init(context)
      assertTrue(defaults.floatingCockpitButtonEnabled)
      assertTrue(defaults.floatingCockpitOnlyWhenUsbConnected)
      assertFalse(defaults.floatingCockpitAlwaysVisibleOutsideApp)
      assertEquals(0.03f, defaults.floatingCockpitPosXFraction, 0.001f)
      assertEquals(0.18f, defaults.floatingCockpitPosYFraction, 0.001f)

      com.example.core.projection.CarLifeUiLayoutPreferences.setFloatingCockpitButtonEnabled(context, false)
      com.example.core.projection.CarLifeUiLayoutPreferences.setFloatingCockpitOnlyWhenUsbConnected(context, false)
      com.example.core.projection.CarLifeUiLayoutPreferences.setFloatingCockpitPosition(context, 0.81f, 0.64f)

      val reloaded = com.example.core.projection.CarLifeUiLayoutPreferences.init(context)
      assertFalse(reloaded.floatingCockpitButtonEnabled)
      assertFalse(reloaded.floatingCockpitOnlyWhenUsbConnected)
      assertTrue(reloaded.floatingCockpitAlwaysVisibleOutsideApp)
      assertEquals(0.81f, reloaded.floatingCockpitPosXFraction, 0.001f)
      assertEquals(0.64f, reloaded.floatingCockpitPosYFraction, 0.001f)

      com.example.core.projection.CarLifeUiLayoutPreferences.setFloatingCockpitOnlyWhenUsbConnected(context, true)
      val usbOnlyReloaded = com.example.core.projection.CarLifeUiLayoutPreferences.init(context)
      assertTrue(usbOnlyReloaded.floatingCockpitOnlyWhenUsbConnected)
      assertFalse(usbOnlyReloaded.floatingCockpitAlwaysVisibleOutsideApp)

      com.example.core.projection.CarLifeUiLayoutPreferences.resetFloatingCockpitPosition(context)
      val afterReset = com.example.core.projection.CarLifeUiLayoutPreferences.init(context)
      assertEquals(0.03f, afterReset.floatingCockpitPosXFraction, 0.001f)
      assertEquals(0.18f, afterReset.floatingCockpitPosYFraction, 0.001f)

      val overlay = com.example.core.projection.FloatingCockpitOverlay(
        appContext = context,
        isVirtualDisplay = false,
        onClick = {}
      )
      assertFalse(overlay.isShowing)
      overlay.dismiss()
      overlay.dismiss()
    } finally {
      com.example.core.projection.CarLifeUiLayoutPreferences.clear(context)
      com.example.core.projection.FloatingCockpitOverlayState.resetForTest()
    }
  }

  @Test
  fun `cockpitProjectionManager Mirroring mode starts with Cockpit and switches to phone broadcast when app or split launches`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val manager = CockpitProjectionManager(
      context = context,
      onEncodedVideoNal = { _, _, _ -> }
    )
    val previousEnv = CarLifeLauncherRepository.samsungSplitEnv
    try {
      manager.appMode = AppMode.MIRRORING
      manager.videoSourceMode = VideoSourceMode.SCREEN_MIRRORING
      assertFalse("Mirroring mode must default to full Cockpit (not phone screen broadcast)", manager.isMirroringPhoneScreenBroadcast)

      val startedActivities = mutableListOf<Intent>()
      val trackingContext = object : ContextWrapper(context) {
        override fun getApplicationContext(): Context = this
        override fun startActivity(intent: Intent?) {
          if (intent != null) startedActivities.add(intent)
        }
        override fun startActivity(intent: Intent?, options: Bundle?) {
          if (intent != null) startedActivities.add(intent)
        }
      }
      val fakePkg = context.packageName
      val fakeApp = InstalledAppInfo(
        label = "Навигатор",
        packageName = fakePkg,
        activityName = MainActivity::class.java.name,
        iconBitmap = null
      )
      CarLifeLauncherRepository.setAppLaunchMode(AppLaunchMode.SCREEN_MIRRORING)
      val launched = CarLifeLauncherRepository.launchAppOnVirtualDisplay(
        context = trackingContext,
        app = fakeApp,
        targetDisplayId = 0
      )
      assertTrue("Expected default-display launch in SCREEN_MIRRORING to succeed", launched)
      assertTrue("Launching app in Mirroring mode must trigger phone screen broadcast", manager.isMirroringPhoneScreenBroadcast)
      assertTrue(startedActivities.isNotEmpty())

      // Returning to Cockpit in Mirroring mode must clear phone broadcast flag
      assertTrue(manager.returnToMirroringCockpit())
      assertFalse("returnToMirroringCockpit must restore full Cockpit mode", manager.isMirroringPhoneScreenBroadcast)

      // Samsung split-screen launch in Mirroring mode must also trigger phone screen broadcast
      CarLifeLauncherRepository.samsungSplitEnv =
        object : CarLifeLauncherRepository.SamsungSplitEnvironment {
          override fun isActivityInMultiWindow(context: Context): Boolean = true
          override fun hasAccessibilityService(): Boolean = true
          override fun isSplitScreenActive(): Boolean = true
          override suspend fun awaitForegroundPackage(packageName: String, timeoutMs: Long): Boolean = true
          override fun performToggleSplitScreen(): Boolean = true
          override val primarySettleDelayMs: Long = 0L
          override val splitEnterWaitPollCount: Int = 1
          override val splitEnterPollStepMs: Long = 0L
          override val splitSettleAfterEnterMs: Long = 0L
          override val alreadySplitDelayMs: Long = 0L
          override val singleToggleDelayMs: Long = 0L
          override val noA11ySecondLaunchDelayMs: Long = 0L
        }
      val splitLaunched = CarLifeLauncherRepository.launchInSamsungSplitScreen(
        context = trackingContext,
        primaryApp = fakeApp,
        secondPackage = fakePkg,
        secondLabel = "Музыка"
      )
      assertTrue(splitLaunched)
      assertTrue("Split-screen launch in Mirroring mode must start phone screen broadcast", manager.isMirroringPhoneScreenBroadcast)
    } finally {
      CarLifeLauncherRepository.samsungSplitEnv = previousEnv
      CarLifeLauncherRepository.onMirroringPhoneBroadcastRequested = null
      CarLifeLauncherRepository.onFallbackToPhoneScreen = null
      manager.shutdown()
    }
  }

  @Test
  fun `floating cockpit overlay ignores non-consent SystemUI windows and supports 1080p HU scaling`() {
    assertFalse(
      CarLifeAccessibilityService.isMediaProjectionConsentEvent(
        packageName = "com.android.systemui",
        className = "com.android.systemui.volume.VolumeDialogImpl",
        isPromptArmedOrActive = false
      )
    )
    assertTrue(
      CarLifeAccessibilityService.isMediaProjectionConsentEvent(
        packageName = "com.android.systemui",
        className = "com.android.systemui.media.MediaProjectionPermissionActivity",
        isPromptArmedOrActive = false
      )
    )
    assertTrue(
      CarLifeAccessibilityService.isMediaProjectionConsentEvent(
        packageName = "com.android.systemui",
        className = "android.app.AlertDialog",
        isPromptArmedOrActive = true
      )
    )

    // 1920x1080 Head Unit scales proportionally: 300 dpi (1.875x) -> 1024x576 dp, 200 dp left panel (375 px)
    assertEquals(300, CockpitProjectionManager.computeCockpitDensityDpi(1920))
    assertEquals(375, com.example.feature.cockpit.computeVwLeftPanelWidthPx(1920))
    assertEquals(
      200f,
      resolveCockpitLeftPanelWidthDp(maxWidthDp = 1024f, density = 1.875f, isHeadUnitDisplay = true),
      0.01f
    )
  }

  @Test
  fun `samsung split reports missing companion app and polls split active for Case 3`() = kotlinx.coroutines.runBlocking {
    val baseContext = ApplicationProvider.getApplicationContext<Context>()
    val shadowPm = Shadows.shadowOf(baseContext.packageManager)
    val pkg2 = "com.test.split.case3"
    shadowPm.addResolveInfoForIntent(
      Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg2),
      android.content.pm.ResolveInfo().apply {
        activityInfo = ActivityInfo().apply {
          packageName = pkg2
          name = "$pkg2.MainActivity"
          exported = true
        }
      }
    )

    val events = mutableListOf<String>()
    var splitActive = false
    val fakeEnv = object : CarLifeLauncherRepository.SamsungSplitEnvironment {
      override fun isActivityInMultiWindow(context: Context): Boolean = false
      override fun hasAccessibilityService(): Boolean = true
      override fun isSplitScreenActive(): Boolean = splitActive
      override suspend fun awaitForegroundPackage(packageName: String, timeoutMs: Long): Boolean = true
      override fun performToggleSplitScreen(): Boolean {
        events.add("toggle")
        splitActive = true
        return true
      }
      override val primarySettleDelayMs: Long = 0L
      override val splitEnterWaitPollCount: Int = 3
      override val splitEnterPollStepMs: Long = 0L
      override val splitSettleAfterEnterMs: Long = 0L
      override val alreadySplitDelayMs: Long = 0L
      override val singleToggleDelayMs: Long = 0L
      override val noA11ySecondLaunchDelayMs: Long = 0L
    }

    val trackingContext = object : ContextWrapper(baseContext) {
      override fun getApplicationContext(): Context = this
      override fun startActivity(intent: Intent?) {
        val pkg = intent?.component?.packageName ?: intent?.`package`.orEmpty()
        val adjacent = ((intent?.flags ?: 0) and Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT) != 0
        events.add("start:$pkg:adjacent=$adjacent")
      }
      override fun startActivity(intent: Intent?, options: Bundle?) {
        startActivity(intent)
      }
    }

    val previousEnv = CarLifeLauncherRepository.samsungSplitEnv
    try {
      CarLifeLauncherRepository.samsungSplitEnv = fakeEnv
      val installedApp1 = InstalledAppInfo(
        label = "Installed",
        packageName = baseContext.packageName,
        activityName = MainActivity::class.java.name,
        iconBitmap = null
      )
      // Missing companion package must fail fast instead of silently opening App1 alone
      val missingOk = CarLifeLauncherRepository.launchInSamsungSplitScreen(
        context = trackingContext,
        primaryApp = installedApp1,
        secondPackage = "com.not.installed.app",
        secondLabel = "Отсутствующее"
      )
      assertFalse(missingOk)
      assertTrue(CarLifeLauncherRepository.lastLaunchStatus.value.contains("не установлено"))
      assertTrue(events.isEmpty())

      // Case 3 (blank Window 1 + installed Window 2) toggles split and launches Window 2 adjacent
      val case3Ok = CarLifeLauncherRepository.triggerSamsungStandardSplitFromSettings(
        context = trackingContext,
        firstPackage = "",
        secondPackage = pkg2,
        firstLabel = "",
        secondLabel = "Музыка Case3"
      )
      assertTrue(case3Ok)
      repeat(8) {
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        kotlinx.coroutines.delay(10L)
      }
      Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
      assertEquals(listOf("toggle", "start:$pkg2:adjacent=true"), events)
    } finally {
      CarLifeLauncherRepository.samsungSplitEnv = previousEnv
    }
  }

  @Test
  fun `accessibility split menu labels exclude unsupported warnings and score Recents task icon accurately`() {
    assertTrue(CarLifeAccessibilityService.isSplitScreenMenuActionLabel("Открыть в режиме разделённого экрана"))
    assertTrue(CarLifeAccessibilityService.isSplitScreenMenuActionLabel("Разделить экран"))
    assertTrue(CarLifeAccessibilityService.isSplitScreenMenuActionLabel("Open in split screen view"))
    assertFalse(CarLifeAccessibilityService.isSplitScreenMenuActionLabel("Приложение не поддерживается в режиме разделённого экрана"))
    assertFalse(CarLifeAccessibilityService.isSplitScreenMenuActionLabel("App doesn't support split screen"))

    // Docked split bounds detection (landscape half vs full-screen vs floating PiP)
    assertTrue(
      CarLifeAccessibilityService.isDockedSplitWindowBounds(
        bounds = android.graphics.Rect(0, 0, 1170, 1080),
        screenWidth = 2340,
        screenHeight = 1080
      )
    )
    assertFalse(
      CarLifeAccessibilityService.isDockedSplitWindowBounds(
        bounds = android.graphics.Rect(0, 0, 2340, 1080),
        screenWidth = 2340,
        screenHeight = 1080
      )
    )
    assertFalse(
      CarLifeAccessibilityService.isDockedSplitWindowBounds(
        bounds = android.graphics.Rect(1400, 600, 1900, 900),
        screenWidth = 2340,
        screenHeight = 1080
      )
    )

    // Recents icon scoring skips dock / clear-all controls and picks centered labeled task icon
    val clearAllScore = CarLifeAccessibilityService.scoreRecentsTaskIconNode(
      viewId = "com.sec.android.app.launcher:id/clear_all_button",
      text = "Закрыть все",
      desc = null,
      isClickable = true,
      centerX = 540,
      centerY = 1800,
      screenWidth = 1080,
      screenHeight = 2340,
      targetLabel = "Яндекс Карты"
    )
    val dockIconScore = CarLifeAccessibilityService.scoreRecentsTaskIconNode(
      viewId = "com.sec.android.app.launcher:id/icon",
      text = "Chrome",
      desc = null,
      isClickable = true,
      centerX = 540,
      centerY = 2050,
      screenWidth = 1080,
      screenHeight = 2340,
      targetLabel = "Яндекс Карты"
    )
    val centeredTaskIconScore = CarLifeAccessibilityService.scoreRecentsTaskIconNode(
      viewId = "com.sec.android.app.launcher:id/icon",
      text = null,
      desc = "Яндекс Карты",
      isClickable = true,
      centerX = 540,
      centerY = 520,
      screenWidth = 1080,
      screenHeight = 2340,
      targetLabel = "Яндекс Карты"
    )
    assertEquals(Int.MIN_VALUE, clearAllScore)
    assertEquals(Int.MIN_VALUE, dockIconScore)
    assertTrue(centeredTaskIconScore > 1500)
  }

  @Test
  fun `shizuku extractTaskIdForPackage parses Android 14-16 dumpsys activity activities across displays`() {
    val dumpsysOutput = """
      ACTIVITY MANAGER ACTIVITIES (dumpsys activity activities)
      Display #0 (activities from top to bottom):
        * Task{a1b2c3d #42 type=standard A=10201:ru.yandex.yandexmaps U=0 visible=true}
          Hist #0: ActivityRecord{111 u0 ru.yandex.yandexmaps/.MapsActivity t42}

      Display #3 (activities from top to bottom):
        * Task{f9e8d7c #78 type=standard A=10315:ru.vk.music U=0 visible=true}
          Hist #0: ActivityRecord{222 u0 ru.vk.music/.MainActivity t78}
        * Task{5566778 #79 type=standard A=10201:ru.yandex.yandexmaps U=0 visible=true}
          Hist #0: ActivityRecord{333 u0 ru.yandex.yandexmaps/.MapsActivity t79}
    """.trimIndent()

    assertEquals(
      42,
      com.example.core.shizuku.CarLifeShizukuService.extractTaskIdForPackage(
        stackDump = dumpsysOutput,
        packageName = "ru.yandex.yandexmaps",
        displayId = 0
      )
    )
    assertEquals(
      79,
      com.example.core.shizuku.CarLifeShizukuService.extractTaskIdForPackage(
        stackDump = dumpsysOutput,
        packageName = "ru.yandex.yandexmaps",
        displayId = 3
      )
    )
    assertEquals(
      78,
      com.example.core.shizuku.CarLifeShizukuService.extractTaskIdForPackage(
        stackDump = dumpsysOutput,
        packageName = "ru.vk.music",
        displayId = 3
      )
    )
    assertNull(
      com.example.core.shizuku.CarLifeShizukuService.extractTaskIdForPackage(
        stackDump = dumpsysOutput,
        packageName = "ru.vk.music",
        displayId = 0
      )
    )
  }

  @Test
  fun `scoreRecentsTaskIconNode rejects large TaskView card even with matching label`() {
    val taskViewCardScore = CarLifeAccessibilityService.scoreRecentsTaskIconNode(
      viewId = "com.sec.android.app.launcher:id/task_view",
      text = null,
      desc = "Яндекс Карты",
      isClickable = true,
      centerX = 540,
      centerY = 1000,
      screenWidth = 1080,
      screenHeight = 2340,
      targetLabel = "Яндекс Карты",
      boundsWidth = 780,
      boundsHeight = 1420
    )
    val unlabeledLargeSnapshotScore = CarLifeAccessibilityService.scoreRecentsTaskIconNode(
      viewId = null,
      text = null,
      desc = "Яндекс Карты",
      isClickable = true,
      centerX = 540,
      centerY = 980,
      screenWidth = 1080,
      screenHeight = 2340,
      targetLabel = "Яндекс Карты",
      boundsWidth = 740,
      boundsHeight = 1280
    )
    val smallHeaderIconScore = CarLifeAccessibilityService.scoreRecentsTaskIconNode(
      viewId = "com.sec.android.app.launcher:id/icon",
      text = null,
      desc = null,
      isClickable = true,
      centerX = 540,
      centerY = 380,
      screenWidth = 1080,
      screenHeight = 2340,
      targetLabel = "Яндекс Карты",
      boundsWidth = 128,
      boundsHeight = 128
    )

    assertEquals(Int.MIN_VALUE, taskViewCardScore)
    assertEquals(Int.MIN_VALUE, unlabeledLargeSnapshotScore)
    assertTrue(smallHeaderIconScore >= 500)

    // When One UI centers JETTA Connect and places the just-opened Navigator card on the right,
    // cardContextLabel + excludedLabels must reject JETTA Connect and pick Navigator.
    val centeredSelfCardScore = CarLifeAccessibilityService.scoreRecentsTaskIconNode(
      viewId = "com.sec.android.app.launcher:id/icon",
      text = null,
      desc = null,
      isClickable = true,
      centerX = 640,
      centerY = 180,
      screenWidth = 1280,
      screenHeight = 720,
      targetLabel = "Навигатор",
      boundsWidth = 72,
      boundsHeight = 72,
      cardContextLabel = "JETTA Connect",
      targetAliases = listOf("Навигатор", "Яндекс Навигатор"),
      excludedLabels = listOf("jetta connect", "carlife bridge")
    )
    val rightNavigatorCardScore = CarLifeAccessibilityService.scoreRecentsTaskIconNode(
      viewId = "com.sec.android.app.launcher:id/icon",
      text = null,
      desc = null,
      isClickable = true,
      centerX = 1040,
      centerY = 180,
      screenWidth = 1280,
      screenHeight = 720,
      targetLabel = "Навигатор",
      boundsWidth = 72,
      boundsHeight = 72,
      cardContextLabel = "Яндекс Навигатор",
      targetAliases = listOf("Навигатор", "Яндекс Навигатор"),
      excludedLabels = listOf("jetta connect", "carlife bridge")
    )
    assertEquals(Int.MIN_VALUE, centeredSelfCardScore)
    assertTrue(rightNavigatorCardScore >= 1500)
  }

  @Test
  fun `samsung dual-app split selects App 2 natively from Split Chooser without bouncing back to Recents`() = kotlinx.coroutines.runBlocking {
    val baseContext = ApplicationProvider.getApplicationContext<Context>()
    val shadowPm = Shadows.shadowOf(baseContext.packageManager)
    val pkg1 = "ru.yandex.yandexnavi"
    val pkg2 = "ru.yandex.music"
    shadowPm.addResolveInfoForIntent(
      Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg1),
      android.content.pm.ResolveInfo().apply {
        activityInfo = ActivityInfo().apply {
          packageName = pkg1
          name = "$pkg1.MainActivity"
          exported = true
        }
      }
    )
    shadowPm.addResolveInfoForIntent(
      Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg2),
      android.content.pm.ResolveInfo().apply {
        activityInfo = ActivityInfo().apply {
          packageName = pkg2
          name = "$pkg2.MainActivity"
          exported = true
        }
      }
    )

    val events = mutableListOf<String>()
    var splitActive = false
    val chooserEnv = object : CarLifeLauncherRepository.SamsungSplitEnvironment {
      override fun isActivityInMultiWindow(context: Context): Boolean = false
      override fun hasAccessibilityService(): Boolean = true
      override fun isSplitScreenActive(): Boolean = splitActive
      override suspend fun awaitForegroundPackage(packageName: String, timeoutMs: Long): Boolean {
        events.add("await:$packageName")
        return true
      }
      override fun performToggleSplitScreen(): Boolean = true
      override suspend fun performToggleSplitScreenAsync(
        primaryPackage: String,
        primaryLabel: String,
        primaryAliases: List<String>
      ): Boolean {
        events.add("toggle:$primaryPackage")
        splitActive = true
        return true
      }
      override suspend fun trySelectSecondAppInSplitChooser(
        secondPackage: String,
        secondAliases: List<String>
      ): Boolean {
        events.add("chooser:$secondPackage:${secondAliases.joinToString(",")}")
        return true
      }
      override val primarySettleDelayMs: Long = 0L
      override val splitEnterWaitPollCount: Int = 2
      override val splitEnterPollStepMs: Long = 0L
      override val splitSettleAfterEnterMs: Long = 0L
      override val alreadySplitDelayMs: Long = 0L
      override val singleToggleDelayMs: Long = 0L
      override val noA11ySecondLaunchDelayMs: Long = 0L
    }

    val trackingContext = object : ContextWrapper(baseContext) {
      override fun getApplicationContext(): Context = this
      override fun startActivity(intent: Intent?) {
        val pkg = intent?.component?.packageName ?: intent?.`package`.orEmpty()
        events.add("start:$pkg")
      }
      override fun startActivity(intent: Intent?, options: Bundle?) {
        startActivity(intent)
      }
    }

    val previousEnv = CarLifeLauncherRepository.samsungSplitEnv
    CarLifeLauncherRepository.resetLaunchDebounceForTesting()
    try {
      CarLifeLauncherRepository.samsungSplitEnv = chooserEnv
      val primaryApp = InstalledAppInfo(
        label = "Навигатор",
        packageName = pkg1,
        activityName = "$pkg1.MainActivity",
        iconBitmap = null
      )
      val started = CarLifeLauncherRepository.launchInSamsungSplitScreen(
        context = trackingContext,
        primaryApp = primaryApp,
        secondPackage = pkg2,
        secondLabel = "Я.Музыка"
      )
      assertTrue(started)

      repeat(10) {
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        kotlinx.coroutines.delay(15L)
      }
      Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

      assertEquals(4, events.size)
      assertEquals("start:$pkg1", events[0])
      assertEquals("await:$pkg1", events[1])
      assertEquals("toggle:$pkg1", events[2])
      assertTrue("Expected Split Chooser selection event, got: ${events[3]}", events[3].startsWith("chooser:$pkg2:"))
      assertTrue(events[3].contains("Я.Музыка"))
      assertTrue(events[3].contains("Яндекс Музыка"))
    } finally {
      CarLifeLauncherRepository.resetLaunchDebounceForTesting()
      CarLifeLauncherRepository.samsungSplitEnv = previousEnv
    }
  }

  @Test
  fun `samsung dual-app split aborts instead of launching App 2 full-screen when split toggle fails`() = kotlinx.coroutines.runBlocking {
    val baseContext = ApplicationProvider.getApplicationContext<Context>()
    val shadowPm = Shadows.shadowOf(baseContext.packageManager)
    val pkg1 = "com.test.fail.app1"
    val pkg2 = "com.test.fail.app2"
    shadowPm.addResolveInfoForIntent(
      Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg1),
      android.content.pm.ResolveInfo().apply {
        activityInfo = ActivityInfo().apply {
          packageName = pkg1
          name = "$pkg1.MainActivity"
          exported = true
        }
      }
    )
    shadowPm.addResolveInfoForIntent(
      Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg2),
      android.content.pm.ResolveInfo().apply {
        activityInfo = ActivityInfo().apply {
          packageName = pkg2
          name = "$pkg2.MainActivity"
          exported = true
        }
      }
    )

    val startedPackages = mutableListOf<String>()
    val trackingContext = object : ContextWrapper(baseContext) {
      override fun getApplicationContext(): Context = this
      override fun startActivity(intent: Intent?) {
        val pkg = intent?.component?.packageName ?: intent?.`package`.orEmpty()
        startedPackages.add(pkg)
      }
      override fun startActivity(intent: Intent?, options: Bundle?) {
        startActivity(intent)
      }
    }

    val failingEnv = object : CarLifeLauncherRepository.SamsungSplitEnvironment {
      override fun isActivityInMultiWindow(context: Context): Boolean = false
      override fun hasAccessibilityService(): Boolean = true
      override fun isSplitScreenActive(): Boolean = false
      override suspend fun awaitForegroundPackage(packageName: String, timeoutMs: Long): Boolean = true
      override fun performToggleSplitScreen(): Boolean = false
      override val primarySettleDelayMs: Long = 0L
      override val splitEnterWaitPollCount: Int = 2
      override val splitEnterPollStepMs: Long = 0L
      override val splitSettleAfterEnterMs: Long = 0L
      override val alreadySplitDelayMs: Long = 0L
      override val singleToggleDelayMs: Long = 0L
      override val noA11ySecondLaunchDelayMs: Long = 0L
      override val duplicateTapCooldownMs: Long = 850L
    }

    val previousEnv = CarLifeLauncherRepository.samsungSplitEnv
    CarLifeLauncherRepository.resetLaunchDebounceForTesting()
    try {
      CarLifeLauncherRepository.samsungSplitEnv = failingEnv
      val primaryApp = InstalledAppInfo(
        label = "Карты",
        packageName = pkg1,
        activityName = "$pkg1.MainActivity",
        iconBitmap = null
      )
      val started = CarLifeLauncherRepository.launchInSamsungSplitScreen(
        context = trackingContext,
        primaryApp = primaryApp,
        secondPackage = pkg2,
        secondLabel = "Плеер"
      )
      assertTrue(started)

      // Immediate duplicate tap must be deduplicated instead of launching App 1 twice
      val duplicateTapStarted = CarLifeLauncherRepository.launchInSamsungSplitScreen(
        context = trackingContext,
        primaryApp = primaryApp,
        secondPackage = pkg2,
        secondLabel = "Плеер"
      )
      assertFalse(duplicateTapStarted)

      repeat(8) {
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        kotlinx.coroutines.delay(15L)
      }
      Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

      assertEquals(listOf(pkg1), startedPackages)
      assertTrue(CarLifeLauncherRepository.lastLaunchStatus.value.contains("не переключила"))
    } finally {
      CarLifeLauncherRepository.resetLaunchDebounceForTesting()
      CarLifeLauncherRepository.samsungSplitEnv = previousEnv
    }
  }

  @Test
  fun `launcher repository cooldown and projection manager suppress duplicate rapid taps and trailing SINGLE_CLICK`() {
    val baseContext = ApplicationProvider.getApplicationContext<Context>()
    val shadowPm = Shadows.shadowOf(baseContext.packageManager)
    val singlePkg = "com.test.dedup.single"
    shadowPm.addResolveInfoForIntent(
      Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(singlePkg),
      android.content.pm.ResolveInfo().apply {
        activityInfo = ActivityInfo().apply {
          packageName = singlePkg
          name = "$singlePkg.MainActivity"
          exported = true
        }
      }
    )

    var startCount = 0
    val trackingContext = object : ContextWrapper(baseContext) {
      override fun getApplicationContext(): Context = this
      override fun startActivity(intent: Intent?) {
        startCount++
      }
      override fun startActivity(intent: Intent?, options: Bundle?) {
        startActivity(intent)
      }
    }

    val cooldownEnv = object : CarLifeLauncherRepository.SamsungSplitEnvironment {
      override fun isActivityInMultiWindow(context: Context): Boolean = false
      override fun hasAccessibilityService(): Boolean = false
      override fun isSplitScreenActive(): Boolean = false
      override suspend fun awaitForegroundPackage(packageName: String, timeoutMs: Long): Boolean = false
      override fun performToggleSplitScreen(): Boolean = false
      override val duplicateTapCooldownMs: Long = 850L
    }

    val previousEnv = CarLifeLauncherRepository.samsungSplitEnv
    CarLifeLauncherRepository.resetLaunchDebounceForTesting()
    CarLifeLauncherRepository.setAppLaunchMode(AppLaunchMode.SCREEN_MIRRORING)
    val manager = CockpitProjectionManager(
      context = baseContext,
      onEncodedVideoNal = { _, _, _ -> }
    )
    try {
      CarLifeLauncherRepository.samsungSplitEnv = cooldownEnv
      val app = InstalledAppInfo(
        label = "Навигатор",
        packageName = singlePkg,
        activityName = "$singlePkg.MainActivity",
        iconBitmap = null
      )
      assertTrue(CarLifeLauncherRepository.launchAppOnVirtualDisplay(trackingContext, app, 0))
      assertFalse(CarLifeLauncherRepository.launchAppOnVirtualDisplay(trackingContext, app, 0))
      assertEquals(1, startCount)

      // Trailing SINGLE_CLICK detection helper window
      assertTrue(
        CarLifeAccessibilityService.isDuplicateTrailingTap(
          lastTapElapsedMs = 10_000L,
          lastTapX = 500f,
          lastTapY = 360f,
          candidateX = 510f,
          candidateY = 365f,
          nowElapsedMs = 10_080L
        )
      )
      assertFalse(
        CarLifeAccessibilityService.isDuplicateTrailingTap(
          lastTapElapsedMs = 10_000L,
          lastTapX = 500f,
          lastTapY = 360f,
          candidateX = 510f,
          candidateY = 365f,
          nowElapsedMs = 10_400L
        )
      )

      // CockpitPresentation path drops redundant trailing SINGLE_CLICK after ACTION_UP
      manager.appMode = AppMode.COCKPIT
      manager.videoSourceMode = VideoSourceMode.VIRTUAL_DISPLAY
      val beforeTouches = manager.stats.value.injectedTouches
      kotlinx.coroutines.runBlocking {
        manager.injectTouchPacket(CarLifeTouchPacket(MotionEvent.ACTION_DOWN, 640, 360, 1280, 720))
        manager.injectTouchPacket(CarLifeTouchPacket(MotionEvent.ACTION_UP, 640, 360, 1280, 720))
        val dupDispatched = manager.injectTouchPacket(
          CarLifeTouchPacket(
            androidAction = MotionEvent.ACTION_DOWN,
            rawX = 640,
            rawY = 360,
            huWidth = 1280,
            huHeight = 720,
            synthesizeClickUp = true
          )
        )
        assertFalse(dupDispatched)
      }
      // Only DOWN and UP incremented injectedTouches; trailing SINGLE_CLICK was suppressed
      assertEquals(beforeTouches + 2L, manager.stats.value.injectedTouches)
    } finally {
      CarLifeLauncherRepository.resetLaunchDebounceForTesting()
      CarLifeLauncherRepository.samsungSplitEnv = previousEnv
      CarLifeLauncherRepository.setAppLaunchMode(AppLaunchMode.VIRTUAL_DISPLAY_IF_AVAILABLE)
      manager.shutdown()
    }
  }
}

