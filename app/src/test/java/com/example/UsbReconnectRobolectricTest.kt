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
        var openAttempts: Int = 0
        val openedPfds = mutableListOf<ParcelFileDescriptor>()
        val openedFifos = mutableListOf<File>()
        val openedDirs = mutableListOf<File>()

        fun reset() {
            accessories = emptyList()
            hasPerm = true
            nullOpenRemaining = 0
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
}
