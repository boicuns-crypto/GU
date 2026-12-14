package com.example

import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.os.ParcelFileDescriptor
import android.os.Parcel
import androidx.test.core.app.ApplicationProvider
import com.example.core.usb.BridgeForegroundService
import com.example.core.usb.BridgeTelemetryBus
import com.example.core.usb.UsbAccessoryTransport
import com.example.core.usb.UsbTransportState
import com.example.protocol.carlife.CarLifeChannel
import com.example.protocol.carlife.CarLifeFrame
import com.example.protocol.carlife.CarLifeFrameCodec
import com.example.protocol.carlife.CarLifeMsgType
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowUsbManager

@Implements(UsbManager::class)
class FakeReconnectUsbManagerShadow : ShadowUsbManager() {
    @Implementation
    override fun getAccessoryList(): Array<UsbAccessory>? {
        return accessories.toTypedArray().takeIf { it.isNotEmpty() }
    }

    @Implementation
    override fun hasPermission(accessory: UsbAccessory): Boolean {
        return hasPerm
    }

    @Implementation
    override fun openAccessory(accessory: UsbAccessory): ParcelFileDescriptor? {
        openAttempts++
        if (nullOpenRemaining > 0) {
            nullOpenRemaining--
            return null
        }
        if (brokenPfdRemaining > 0) {
            brokenPfdRemaining--
            val pipe = ParcelFileDescriptor.createPipe()
            pipe[0].close()
            pipe[1].close()
            return pipe[0]
        }
        val fifoDir = Files.createTempDirectory("carlife-usb-test-").toFile()
        val fifoFile = File(fifoDir, "usb_accessory")
        ProcessBuilder("mkfifo", fifoFile.absolutePath).start().waitFor()
        val pfd = ParcelFileDescriptor.open(fifoFile, ParcelFileDescriptor.MODE_READ_WRITE)
        openedFifos.add(fifoFile)
        openedDirs.add(fifoDir)
        openedPfds.add(pfd)
        return pfd
    }

    companion object {
        var accessories: List<UsbAccessory> = emptyList()
        var hasPerm: Boolean = true
        var nullOpenRemaining: Int = 0
        var brokenPfdRemaining: Int = 0
        var openAttempts: Int = 0
        val openedPfds = mutableListOf<ParcelFileDescriptor>()
        val openedFifos = mutableListOf<File>()
        val openedDirs = mutableListOf<File>()

        fun reset() {
            accessories = emptyList()
            hasPerm = true
            nullOpenRemaining = 0
            brokenPfdRemaining = 0
            openAttempts = 0
            openedPfds.forEach { runCatching { it.close() } }
            openedFifos.forEach { runCatching { it.delete() } }
            openedDirs.forEach { runCatching { it.deleteRecursively() } }
            openedPfds.clear()
            openedFifos.clear()
            openedDirs.clear()
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], shadows = [FakeReconnectUsbManagerShadow::class])
class UsbReconnectRobolectricTest {

    @Before
    fun setUp() {
        FakeReconnectUsbManagerShadow.reset()
        BridgeTelemetryBus.clearLogs()
    }

    @After
    fun tearDown() {
        FakeReconnectUsbManagerShadow.reset()
    }

    @Test
    fun `usbAccessoryTransport retries transient null openAccessory and connects cleanly`(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val accessory = createFakeCarLifeAccessory()
        FakeReconnectUsbManagerShadow.accessories = listOf(accessory)
        FakeReconnectUsbManagerShadow.nullOpenRemaining = 2

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val transport = UsbAccessoryTransport(
            context = context,
            ioDispatcher = Dispatchers.IO,
            externalScope = scope,
            openRetryDelaysMs = longArrayOf(0L, 15L, 15L, 15L)
        )

        val connected = transport.connect(accessory)
        assertTrue("Expected openAccessory() to succeed after transient EBUSY retries", connected)
        assertEquals(3, FakeReconnectUsbManagerShadow.openAttempts)
        assertTrue(transport.state.value is UsbTransportState.Connected)
        assertTrue(transport.currentSessionId > 0L)

        transport.shutdown()
        scope.cancel()
    }

    @Test
    fun `usbAccessoryTransport ignores stale closeSession and stale DETACHED from session 1 after replug`(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val accessory = createFakeCarLifeAccessory()
        FakeReconnectUsbManagerShadow.accessories = listOf(accessory)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val transport = UsbAccessoryTransport(
            context = context,
            ioDispatcher = Dispatchers.IO,
            externalScope = scope,
            openRetryDelaysMs = longArrayOf(0L, 10L)
        )

        assertTrue(transport.connect(accessory))
        val session1Id = transport.currentSessionId
        assertTrue(session1Id > 0L)

        // Disconnect session 1 cleanly, then immediately replug session 2
        transport.closeSession("Session 1 unplugged", expectedSessionId = session1Id)
        assertTrue(transport.state.value is UsbTransportState.Disconnected)

        assertTrue(transport.connect(accessory))
        val session2Id = transport.currentSessionId
        assertTrue("Expected monotonically increasing session ID", session2Id > session1Id)
        assertTrue(transport.state.value is UsbTransportState.Connected)

        // Stale IO error / close from session 1 MUST NOT close session 2
        transport.closeSession("Stale Session 1 IO error", expectedSessionId = session1Id)
        assertEquals(session2Id, transport.currentSessionId)
        assertTrue(transport.state.value is UsbTransportState.Connected)

        // Stale ACTION_USB_ACCESSORY_DETACHED broadcast arriving right after session 2 opened while accessory is still present
        context.sendBroadcast(
            Intent(UsbManager.ACTION_USB_ACCESSORY_DETACHED).apply {
                setPackage(context.packageName)
                putExtra(UsbManager.EXTRA_ACCESSORY, accessory)
            }
        )
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        delay(50L)

        assertEquals(session2Id, transport.currentSessionId)
        assertTrue("Session 2 must remain Connected on stale DETACHED", transport.state.value is UsbTransportState.Connected)

        // Explicit close for active session closes cleanly
        transport.closeSession("Normal unplug", expectedSessionId = session2Id)
        assertTrue(transport.state.value is UsbTransportState.Disconnected)

        transport.shutdown()
        scope.cancel()
    }

    @Test
    fun `bridgeService unplug and replug handshake unlocks video gate reliably on session 2`(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val accessory = createFakeCarLifeAccessory()
        FakeReconnectUsbManagerShadow.accessories = listOf(accessory)

        val controller = Robolectric.buildService(BridgeForegroundService::class.java).create()
        val service = controller.get()
        val transport = service.usbTransportForTest

        // Session 1 connect + HU version handshake
        assertTrue(transport.connect(accessory))
        val huVersionFrame = CarLifeFrameCodec.createCommandFrame(
            serviceType = CarLifeMsgType.MSG_CMD_HU_PROTOCOL_VERSION,
            commandBody = byteArrayOf(0x08, 0x01, 0x10, 0x00)
        )
        service.handleIncomingCarLifeFrameForTest(huVersionFrame)
        assertTrue("Session 1 must unlock video gate", service.isVideoChannelReadyForStreaming)

        // Unplug session 1
        transport.closeSession("Cable unplugged", expectedSessionId = transport.currentSessionId)
        delay(80L)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertFalse("Video gate must lock after disconnect", service.isVideoChannelReadyForStreaming)

        // Replug session 2 and fire handshake immediately (stressing StateFlow vs incomingFrames race)
        assertTrue(transport.connect(accessory))
        service.handleIncomingCarLifeFrameForTest(huVersionFrame)
        delay(100L)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        assertTrue("Session 2 must unlock video gate without StateFlow race wiping it", service.isVideoChannelReadyForStreaming)
        assertTrue(
            "Telemetry bus must report Connected + Video Gate Ready on session 2",
            BridgeTelemetryBus.runtimeState.value.isVideoChannelReadyForStreaming
        )
        assertTrue(BridgeTelemetryBus.runtimeState.value.transportState is UsbTransportState.Connected)

        controller.destroy()
    }

    @Test
    fun `bridgeService automatically reconnects on USB_STATE broadcast when replugged`(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val accessory = createFakeCarLifeAccessory()

        val controller = Robolectric.buildService(BridgeForegroundService::class.java).create()
        val service = controller.get()
        val transport = service.usbTransportForTest

        // Initially detached
        assertTrue(transport.state.value is UsbTransportState.Disconnected)

        // Replug accessory and fire Android USB_STATE accessory broadcast
        FakeReconnectUsbManagerShadow.accessories = listOf(accessory)
        context.sendBroadcast(
            Intent(BridgeForegroundService.ACTION_SYSTEM_USB_STATE).apply {
                putExtra("connected", true)
                putExtra("accessory", true)
            }
        )
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        repeat(20) {
            if (transport.state.value is UsbTransportState.Connected) return@repeat
            delay(25L)
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        }

        assertTrue(
            "BridgeForegroundService must auto-reconnect on USB_STATE broadcast",
            transport.state.value is UsbTransportState.Connected
        )

        controller.destroy()
    }

    @Test
    fun `mainActivity onResume reconnects listed USB accessory when transport is disconnected`() {
        val accessory = createFakeCarLifeAccessory()
        FakeReconnectUsbManagerShadow.accessories = listOf(accessory)
        BridgeTelemetryBus.updateState {
            it.copy(transportState = UsbTransportState.Disconnected)
        }

        val activityController = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        val activity = activityController.get()
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        val startedIntent = Shadows.shadowOf(activity).peekNextStartedService()
        assertNotNull("Expected MainActivity.onResume() to trigger BridgeForegroundService connect", startedIntent)
        assertEquals(BridgeForegroundService.ACTION_ATTACH_ACCESSORY, startedIntent?.action)

        activityController.pause().destroy()
    }

    @Test
    fun `usbAccessoryTransport handles closed ParcelFileDescriptor without crashing and emits recoverable Error`(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val accessory = createFakeCarLifeAccessory()
        FakeReconnectUsbManagerShadow.accessories = listOf(accessory)
        FakeReconnectUsbManagerShadow.brokenPfdRemaining = 1

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val transport = UsbAccessoryTransport(
            context = context,
            ioDispatcher = Dispatchers.IO,
            externalScope = scope,
            openRetryDelaysMs = longArrayOf(0L)
        )

        val connected = transport.connect(accessory)
        assertFalse("Broken PFD must fail cleanly without crashing", connected)
        val state = transport.state.value
        assertTrue("Expected recoverable Error state on closed PFD, got $state", state is UsbTransportState.Error && state.recoverable)

        transport.shutdown()
        scope.cancel()
    }

    @Test
    fun `bridgeService resets 0x0006 touch sequence and serializes 0x0003 audio across disconnect and session 2 replug`(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val accessory = createFakeCarLifeAccessory()
        FakeReconnectUsbManagerShadow.accessories = listOf(accessory)

        val controller = Robolectric.buildService(BridgeForegroundService::class.java).create()
        val service = controller.get()
        val transport = service.usbTransportForTest
        val projectionManager = service.projectionManager

        fun buildTouchActionFrame(action: Int, x: Int, y: Int): CarLifeFrame {
            val baos = java.io.ByteArrayOutputStream()
            fun writeField(num: Int, v0: Int) {
                baos.write((num shl 3) or 0)
                var v = v0
                while ((v and 0x7F.inv()) != 0) {
                    baos.write((v and 0x7F) or 0x80)
                    v = v ushr 7
                }
                baos.write(v and 0x7F)
            }
            writeField(1, action)
            writeField(2, x)
            writeField(3, y)
            return CarLifeFrameCodec.createCommandFrame(
                channel = CarLifeChannel.TOUCH,
                serviceType = CarLifeMsgType.MSG_TOUCH_ACTION,
                commandBody = baos.toByteArray()
            )
        }

        try {
            projectionManager.appMode = com.example.core.projection.AppMode.MIRRORING
            projectionManager.videoSourceMode = com.example.core.projection.VideoSourceMode.SCREEN_MIRRORING

            // Session 1 connect + unfinished touch gesture (ACTION_DOWN without ACTION_UP)
            assertTrue(transport.connect(accessory))
            val huVersionFrame = CarLifeFrameCodec.createCommandFrame(
                serviceType = CarLifeMsgType.MSG_CMD_HU_PROTOCOL_VERSION,
                commandBody = byteArrayOf(0x08, 0x01, 0x10, 0x00)
            )
            service.handleIncomingCarLifeFrameForTest(huVersionFrame)
            val downFrame = com.example.protocol.carlife.CarLifeTouchDecoder.createTouchActionFrame(
                action = 0,
                x = 640,
                y = 360,
                huWidth = 1280,
                huHeight = 720
            )
            service.handleIncomingCarLifeFrameForTest(downFrame)
            assertTrue(
                "Session 1 DOWN must mark touch sequence active",
                projectionManager.isMirrorTouchSequenceActive
            )

            val touchesBeforeUnplug = projectionManager.stats.value.injectedTouches

            // Unplug cable cleanly -> must not crash and must reset touch sequence before session 2
            transport.closeSession("Cable unplugged mid-touch", expectedSessionId = transport.currentSessionId)
            delay(120L)
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertFalse("Disconnect must reset mid-gesture touch sequence", projectionManager.isMirrorTouchSequenceActive)

            // Replug Session 2 immediately and run audio + touch path
            assertTrue(transport.connect(accessory))
            service.handleIncomingCarLifeFrameForTest(huVersionFrame)
            service.startAudioCaptureIfReadyForTest("Session 2 Audio Replug Audit")
            delay(100L)
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

            assertTrue(
                "Audio init 0x00030001 must succeed cleanly on Session 2 replug",
                service.audioCaptureManagerForTest.stats.value.sentInitPackets >= 1L
            )

            service.handleIncomingCarLifeFrameForTest(buildTouchActionFrame(action = 0, x = 640, y = 360))
            assertTrue("Session 2 DOWN must mark touch sequence active", projectionManager.isMirrorTouchSequenceActive)
            service.handleIncomingCarLifeFrameForTest(buildTouchActionFrame(action = 1, x = 640, y = 360))
            assertFalse("Session 2 UP must complete touch sequence cleanly", projectionManager.isMirrorTouchSequenceActive)
            assertTrue(
                "Session 2 must inject both DOWN and UP",
                projectionManager.stats.value.injectedTouches >= touchesBeforeUnplug + 2L
            )
        } finally {
            controller.destroy()
        }
    }

    private fun createFakeCarLifeAccessory(): UsbAccessory {
        val ctors = UsbAccessory::class.java.declaredConstructors
        val sixArgCtor = ctors.firstOrNull { it.parameterTypes.size == 6 }
        if (sixArgCtor != null) {
            sixArgCtor.isAccessible = true
            val paramTypes = sixArgCtor.parameterTypes
            val sixthArg: Any? = if (paramTypes[5] == String::class.java) {
                "VS7-SERIAL-001"
            } else {
                // SDK 30+ takes IUsbSerialReader
                Proxy.newProxyInstance(
                    paramTypes[5].classLoader,
                    arrayOf(paramTypes[5])
                ) { _, method, _ ->
                    when (method.name) {
                        "getSerial" -> "VS7-SERIAL-001"
                        "asBinder" -> null
                        else -> null
                    }
                }
            }
            return sixArgCtor.newInstance(
                "Baidu",
                "CarLife",
                "Baidu CarLife Accessory",
                "1.0",
                "https://carlife.baidu.com",
                sixthArg
            ) as UsbAccessory
        }
        val parcel = Parcel.obtain()
        return try {
            parcel.writeString("Baidu")
            parcel.writeString("CarLife")
            parcel.writeString("Baidu CarLife Accessory")
            parcel.writeString("1.0")
            parcel.writeString("https://carlife.baidu.com")
            parcel.writeStrongBinder(null)
            parcel.setDataPosition(0)
            UsbAccessory.CREATOR.createFromParcel(parcel)
        } finally {
            parcel.recycle()
        }
    }

    @Test
    fun `usbDisconnect resets ScreenKeepAliveManager overrides and clears MainActivity keepScreenOn brightness and orientation`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val keepAliveMgr = com.example.core.projection.ScreenKeepAliveManager(context)
        com.example.core.projection.ScreenKeepAlivePreferences.updateConfig(context) {
            it.copy(
                keepScreenAwakeOverlay = true,
                dimPhoneScreenDuringMirroring = true,
                autoRotateLeftOnUsb = true
            )
        }

        val activityController = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        val activity = activityController.get()
        try {
            // Simulate active USB connection with brightness and orientation overrides on activity window
            BridgeTelemetryBus.updateState {
                it.copy(
                    transportState = UsbTransportState.Connected(
                        accessory = com.example.core.usb.UsbAccessoryInfo.from(createFakeCarLifeAccessory()),
                        fdNumber = 42,
                        connectedAtEpochMs = System.currentTimeMillis()
                    )
                )
            }
            activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            activity.window.attributes = activity.window.attributes.apply {
                screenBrightness = 0.01f
            }
            activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE

            keepAliveMgr.start(
                isSessionActive = true,
                isUsbConnected = true,
                isMirroringMode = true
            )
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

            // Simulate physical USB cable unplug (USB_STATE disconnected + ACTION_USB_ACCESSORY_DETACHED)
            FakeReconnectUsbManagerShadow.accessories = emptyList()
            BridgeTelemetryBus.updateState {
                it.copy(transportState = UsbTransportState.Disconnected)
            }
            keepAliveMgr.updateSessionState(
                isSessionActive = true,
                isUsbConnected = false,
                isMirroringMode = true
            )
            context.sendBroadcast(Intent(UsbManager.ACTION_USB_ACCESSORY_DETACHED))
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

            val kaState = keepAliveMgr.state.value
            assertFalse("KeepAwake overlay flag must clear on USB disconnect", kaState.isKeepAwakeOverlayActive)
            assertFalse("Dimming flag must clear on USB disconnect", kaState.isDimmingActive)
            assertFalse("AutoRotateLeft flag must clear on USB disconnect", kaState.isAutoRotateLeftActive)

            val flags = activity.window.attributes.flags
            assertEquals(
                "FLAG_KEEP_SCREEN_ON must be cleared after USB disconnect",
                0,
                flags and android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            )
            assertEquals(
                "screenBrightness must reset to BRIGHTNESS_OVERRIDE_NONE after USB disconnect",
                android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE,
                activity.window.attributes.screenBrightness,
                0.001f
            )
            assertEquals(
                "requestedOrientation must reset to UNSPECIFIED after USB disconnect",
                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
                activity.requestedOrientation
            )
        } finally {
            keepAliveMgr.stop()
            com.example.core.projection.ScreenKeepAlivePreferences.clear(context)
            BridgeTelemetryBus.updateState {
                it.copy(transportState = UsbTransportState.Disconnected)
            }
            activityController.pause().destroy()
        }
    }
}
