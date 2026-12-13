package com.example.core.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.protocol.carlife.CarLifeChannel
import com.example.protocol.carlife.CarLifeFrame
import com.example.protocol.carlife.CarLifeFrameCodec
import com.example.protocol.carlife.CarLifeStreamAssembler
import java.io.EOFException
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Snapshot of the USB AOA Accessory metadata negotiated with the Jetta VS7 (MQB) Head Unit.
 */
data class UsbAccessoryInfo(
    val manufacturer: String,
    val model: String,
    val description: String,
    val version: String,
    val uri: String,
    val serial: String
) {
    companion object {
        fun from(accessory: UsbAccessory): UsbAccessoryInfo = UsbAccessoryInfo(
            manufacturer = accessory.manufacturer.orEmpty(),
            model = accessory.model.orEmpty(),
            description = accessory.description.orEmpty(),
            version = accessory.version.orEmpty(),
            uri = accessory.uri.orEmpty(),
            serial = runCatching { accessory.serial.orEmpty() }.getOrDefault("Restricted")
        )
    }
}

/**
 * Connection states of the USB Open Accessory transport layer.
 */
sealed interface UsbTransportState {
    data object Disconnected : UsbTransportState
    data class WaitingForPermission(val accessory: UsbAccessoryInfo) : UsbTransportState
    data class Connecting(val accessory: UsbAccessoryInfo) : UsbTransportState
    data class Connected(
        val accessory: UsbAccessoryInfo,
        val fdNumber: Int,
        val connectedAtEpochMs: Long
    ) : UsbTransportState
    data class Error(val reason: String, val recoverable: Boolean = true) : UsbTransportState
}

/**
 * High-speed full-duplex USB Open Accessory (AOA) transport for Baidu CarLife on
 * Samsung Galaxy S26 Ultra connected to a Jetta VS7 (MQB) Head Unit.
 *
 * Uses `FileInputStream.channel` / `FileOutputStream.channel` ([FileChannel]) backed by
 * pooled native direct [ByteBuffer]s (`ByteBuffer.allocateDirect`) via [CarLifeFrameCodec.readNextFrameDirect]
 * and [CarLifeFrameCodec.writeFrameDirect] to minimize GC pressure on the 60fps H.264 & Touch hot paths.
 */
class UsbAccessoryTransport(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val externalScope: CoroutineScope = CoroutineScope(
        SupervisorJob() +
            ioDispatcher +
            CoroutineExceptionHandler { _, t ->
                Log.w(TAG, "USB transport scope error: ${t.message}")
            }
    ),
    private val openRetryDelaysMs: LongArray = DEFAULT_OPEN_RETRY_DELAYS_MS
) {
    private val appContext = context.applicationContext
    private val usbManager: UsbManager =
        appContext.getSystemService(Context.USB_SERVICE) as UsbManager

    private val lifecycleMutex = Mutex()
    private val isReceiverRegistered = AtomicBoolean(false)
    private val writerRunning = AtomicBoolean(false)
    private val sessionGeneration = AtomicLong(0L)

    @Volatile
    private var activeSessionId: Long = 0L

    @Volatile
    private var activeSessionOpenedElapsedMs: Long = -1L

    @Volatile
    private var lastConnectedEpochMs: Long = 0L

    private var parcelFd: ParcelFileDescriptor? = null
    private var fileInputStream: FileInputStream? = null
    private var fileOutputStream: FileOutputStream? = null
    private var activeAccessory: UsbAccessory? = null

    private var readJob: Job? = null
    private var writerThread: Thread? = null

    @Volatile
    var onVideoCongestionDrop: (() -> Unit)? = null

    @Volatile
    private var outgoingQueue: CarLifeUsbWriteQueue = CarLifeUsbWriteQueue(
        maxVideoFrames = MAX_QUEUED_VIDEO_FRAMES,
        onVideoCongestionDrop = { onVideoCongestionDrop?.invoke() }
    )

    val droppedVideoPFrames: Long
        get() = outgoingQueue.droppedVideoPFrames.get()

    val videoQueueDepth: Int
        get() = outgoingQueue.videoSize

    val currentSessionId: Long
        get() = activeSessionId

    private val _state = MutableStateFlow<UsbTransportState>(UsbTransportState.Disconnected)
    val state: StateFlow<UsbTransportState> = _state.asStateFlow()

    private val _incomingFrames = MutableSharedFlow<CarLifeFrame>(
        replay = 0,
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.SUSPEND
    )
    val incomingFrames: SharedFlow<CarLifeFrame> = _incomingFrames.asSharedFlow()

    private val _rxBytes = AtomicLong(0L)
    private val _txBytes = AtomicLong(0L)
    private val _rxFrames = AtomicLong(0L)
    private val _txFrames = AtomicLong(0L)

    val rxBytes: Long get() = _rxBytes.get()
    val txBytes: Long get() = _txBytes.get()
    val rxFrames: Long get() = _rxFrames.get()
    val txFrames: Long get() = _txFrames.get()

    private val usbBroadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            runCatching {
                when (intent.action) {
                    ACTION_USB_PERMISSION -> {
                        val accessory = extractAccessoryFromIntent(intent)
                        val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                        if (granted && accessory != null) {
                            Log.i(TAG, "USB AOA permission granted for ${accessory.manufacturer}/${accessory.model}")
                            externalScope.launch { openAccessorySession(accessory) }
                        } else {
                            Log.w(TAG, "USB AOA permission denied by user")
                            _state.value = UsbTransportState.Error(
                                reason = "USB Accessory permission denied for Jetta VS7 / CarLife Head Unit",
                                recoverable = true
                            )
                        }
                    }

                    UsbManager.ACTION_USB_ACCESSORY_DETACHED -> {
                        val detached = extractAccessoryFromIntent(intent)
                        val snapshotSessionId = activeSessionId
                        val snapshotOpenedElapsed = activeSessionOpenedElapsedMs
                        val snapshotAccessory = activeAccessory
                        if (snapshotSessionId != 0L && (detached == null || detached == snapshotAccessory)) {
                            val elapsedSinceOpen = SystemClock.elapsedRealtime() - snapshotOpenedElapsed
                            val accessoryStillPresent = detached != null &&
                                runCatching { usbManager.accessoryList?.any { it == detached } == true }
                                    .getOrDefault(false)
                            if (snapshotOpenedElapsed >= 0L &&
                                elapsedSinceOpen in 0L until STALE_DETACH_GUARD_MS &&
                                accessoryStillPresent
                            ) {
                                Log.w(
                                    TAG,
                                    "Ignoring stale DETACHED broadcast (${elapsedSinceOpen}ms after open; accessory still present)"
                                )
                                return
                            }
                            Log.i(TAG, "USB AOA accessory detached from Head Unit (session=$snapshotSessionId)")
                            externalScope.launch {
                                closeSession(
                                    reason = "USB cable / Head Unit disconnected",
                                    expectedSessionId = snapshotSessionId
                                )
                            }
                        } else if (snapshotSessionId == 0L && _state.value !is UsbTransportState.Disconnected) {
                            val anyPresent = runCatching { usbManager.accessoryList?.isNotEmpty() == true }
                                .getOrDefault(false)
                            if (!anyPresent) {
                                externalScope.launch {
                                    closeSession(
                                        reason = "USB cable detached while idle",
                                        expectedSessionId = 0L
                                    )
                                }
                            }
                        }
                    }
                }
            }.onFailure { err ->
                Log.w(TAG, "usbBroadcastReceiver error: ${err.message}")
            }
        }
    }

    init {
        registerUsbReceiverIfNeeded()
    }

    fun findCarLifeAccessory(): UsbAccessory? {
        val list = runCatching { usbManager.accessoryList }.getOrNull() ?: return null
        return list.firstOrNull { isCarLifeCompatible(it) } ?: list.firstOrNull()
    }

    fun hasAccessoryPermission(accessory: UsbAccessory): Boolean =
        runCatching { usbManager.hasPermission(accessory) }.getOrDefault(false)

    fun isCarLifeCompatible(accessory: UsbAccessory): Boolean {
        val manufacturer = accessory.manufacturer.orEmpty().trim()
        val model = accessory.model.orEmpty().trim()
        val matchesManufacturer = KNOWN_MANUFACTURERS.any { it.equals(manufacturer, ignoreCase = true) }
        val matchesModel = KNOWN_MODELS.any { it.equals(model, ignoreCase = true) }
        return matchesManufacturer || matchesModel
    }

    internal fun isSessionHealthyLocked(): Boolean {
        return activeSessionId != 0L &&
            _state.value is UsbTransportState.Connected &&
            parcelFd != null &&
            writerRunning.get() &&
            readJob?.isActive == true &&
            writerThread?.isAlive == true
    }

    suspend fun connect(
        accessory: UsbAccessory? = findCarLifeAccessory(),
        forceReopen: Boolean = false
    ): Boolean {
        registerUsbReceiverIfNeeded()
        val target = accessory ?: run {
            lifecycleMutex.withLock {
                if (isSessionHealthyLocked() && !forceReopen) {
                    return true
                }
                closeResourcesLocked()
                _state.value = UsbTransportState.Error(
                    reason = "No USB AOA Accessory detected on Type-C port (Connect Jetta VS7 Head Unit)",
                    recoverable = true
                )
            }
            return false
        }

        val shouldSkipReopen = lifecycleMutex.withLock {
            if (!isSessionHealthyLocked() || activeAccessory != target) {
                false
            } else if (!forceReopen) {
                true
            } else {
                // Avoid tearing down an identical session that was just opened by the other
                // discovery path (e.g., background USB watcher vs MainActivity.onNewIntent).
                val ageMs = SystemClock.elapsedRealtime() - activeSessionOpenedElapsedMs
                ageMs in 0L until REOPEN_COOLDOWN_MS
            }
        }
        if (shouldSkipReopen) {
            Log.d(TAG, "USB AOA session already open and healthy (session=$activeSessionId); skipping redundant open")
            return true
        }

        if (!usbManager.hasPermission(target)) {
            val info = UsbAccessoryInfo.from(target)
            _state.value = UsbTransportState.WaitingForPermission(info)
            requestAccessoryPermission(target)
            return false
        }

        return openAccessorySession(target)
    }

    suspend fun openAccessorySession(accessory: UsbAccessory): Boolean = lifecycleMutex.withLock {
        closeResourcesLocked()

        val info = UsbAccessoryInfo.from(accessory)
        _state.value = UsbTransportState.Connecting(info)

        var pfd: ParcelFileDescriptor? = null
        val delays = if (openRetryDelaysMs.isEmpty()) longArrayOf(0L) else openRetryDelaysMs
        for ((attemptIdx, delayMs) in delays.withIndex()) {
            if (delayMs > 0L) {
                delay(delayMs)
            }
            if (!coroutineContext.isActive || !usbManager.hasPermission(accessory)) {
                break
            }
            pfd = withContext(ioDispatcher) {
                runCatching { usbManager.openAccessory(accessory) }.getOrNull()
            }
            if (pfd != null) break
            Log.w(
                TAG,
                "UsbManager.openAccessory() returned null (attempt ${attemptIdx + 1}/${delays.size}) for ${info.manufacturer}/${info.model}"
            )
        }

        if (pfd == null) {
            val msg = "UsbManager.openAccessory() returned null for ${info.manufacturer}/${info.model}"
            Log.e(TAG, msg)
            _state.value = UsbTransportState.Error(reason = msg, recoverable = true)
            return@withLock false
        }

        var fis: FileInputStream? = null
        var fos: FileOutputStream? = null
        try {
            val rawFd = pfd.fileDescriptor
            if (!rawFd.valid()) {
                throw java.io.IOException("Closed or invalid USB AOA FileDescriptor")
            }
            fis = FileInputStream(rawFd)
            fos = FileOutputStream(rawFd)
        } catch (t: Throwable) {
            runCatching { fis?.close() }
            runCatching { fos?.close() }
            runCatching { pfd.close() }
            val msg = "Failed to open USB AOA FD streams for ${info.manufacturer}/${info.model}: ${t.message}"
            Log.e(TAG, msg, t)
            _state.value = UsbTransportState.Error(reason = msg, recoverable = true)
            return@withLock false
        }
        val newSessionId = sessionGeneration.incrementAndGet()

        parcelFd = pfd
        fileInputStream = fis
        fileOutputStream = fos
        activeAccessory = accessory
        activeSessionId = newSessionId
        activeSessionOpenedElapsedMs = SystemClock.elapsedRealtime()

        val writeQueue = CarLifeUsbWriteQueue(
            maxVideoFrames = MAX_QUEUED_VIDEO_FRAMES,
            onVideoCongestionDrop = { onVideoCongestionDrop?.invoke() }
        )
        outgoingQueue = writeQueue
        writerRunning.set(true)

        val fdNum = runCatching { pfd.fd }.getOrDefault(-1)
        val nowEpoch = System.currentTimeMillis()
        val monotonicConnectedAt = maxOf(nowEpoch, lastConnectedEpochMs + 1L)
        lastConnectedEpochMs = monotonicConnectedAt
        _state.value = UsbTransportState.Connected(
            accessory = info,
            fdNumber = fdNum,
            connectedAtEpochMs = monotonicConnectedAt
        )
        Log.i(TAG, "Opened CarLife Direct-IO USB AOA session #$newSessionId: ${info.manufacturer} ${info.model} (fd=$fdNum)")

        readJob = externalScope.launch(ioDispatcher) {
            runDirectReadLoop(fis, newSessionId)
        }
        writerThread = Thread({
            runCatching {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            }
            runDedicatedUsbWriterLoop(fos, writeQueue, newSessionId)
        }, "CarLifeUsbWriter-$newSessionId").apply {
            isDaemon = true
            priority = Thread.MAX_PRIORITY
            start()
        }
        return@withLock true
    }

    /**
     * Enqueues a [CarLifeFrame] into [CarLifeUsbWriteQueue] without blocking `MediaCodec` (`0x0002`)
     * or `AudioRecord` (`0x0003`) threads on USB I/O:
     * - Audio (`0x0003`) and Control (`0x0001`) packets take strict priority over video frames.
     * - Stale video `0x0002` P-frames are evicted when > 8 video frames accumulate in the queue.
     */
    fun enqueueFrameNonBlocking(
        frame: CarLifeFrame,
        isKeyFrameHint: Boolean? = null
    ): Boolean {
        if (_state.value !is UsbTransportState.Connected || !writerRunning.get()) return false
        return outgoingQueue.enqueue(frame, isKeyFrameHint)
    }

    suspend fun sendFrame(frame: CarLifeFrame, isKeyFrameHint: Boolean? = null): Boolean =
        enqueueFrameNonBlocking(frame, isKeyFrameHint)

    suspend fun sendFrameImmediate(frame: CarLifeFrame, isKeyFrameHint: Boolean? = null): Boolean =
        enqueueFrameNonBlocking(frame, isKeyFrameHint)

    /**
     * Writes any CarLife frame to `/dev/usb_accessory` (`FileOutputStream`) in strict
     * **16,384-byte (16 KB)** chunks on the dedicated high-priority [writerThread] using a
     * reusable scratch buffer (zero per-frame heap copies) so the Linux kernel `f_accessory`
     * driver never drops or truncates >16KB H.264 IDR keyframes and ART GC stays quiet.
     */
    @Throws(IOException::class)
    private fun writeFrameChunked16K(
        usbOutputStream: FileOutputStream,
        frame: CarLifeFrame,
        chunkScratch: ByteArray
    ) {
        val header = frame.header
        val payload = frame.payload
        val headerSize = header.headerSizeBytes
        val rawChannelId = header.rawChannelId
        val payloadLen = payload.size

        // Big-Endian outer header: [rawChannelId (4B)][payloadLen (4B)][optional timestamp (4B)]
        chunkScratch[0] = (rawChannelId ushr 24).toByte()
        chunkScratch[1] = (rawChannelId ushr 16).toByte()
        chunkScratch[2] = (rawChannelId ushr 8).toByte()
        chunkScratch[3] = rawChannelId.toByte()
        chunkScratch[4] = (payloadLen ushr 24).toByte()
        chunkScratch[5] = (payloadLen ushr 16).toByte()
        chunkScratch[6] = (payloadLen ushr 8).toByte()
        chunkScratch[7] = payloadLen.toByte()
        if (header.includeOuterTimestamp) {
            val ts = (header.timestamp and 0x7FFF_FFFFL).toInt()
            chunkScratch[8] = (ts ushr 24).toByte()
            chunkScratch[9] = (ts ushr 16).toByte()
            chunkScratch[10] = (ts ushr 8).toByte()
            chunkScratch[11] = ts.toByte()
        }

        val firstPayloadChunk = minOf(payloadLen, MAX_AOA_WRITE_SIZE - headerSize)
        if (firstPayloadChunk > 0) {
            System.arraycopy(payload, 0, chunkScratch, headerSize, firstPayloadChunk)
        }
        usbOutputStream.write(chunkScratch, 0, headerSize + firstPayloadChunk)

        var payloadOffset = firstPayloadChunk
        while (payloadOffset < payloadLen) {
            val chunk = minOf(MAX_AOA_WRITE_SIZE, payloadLen - payloadOffset)
            usbOutputStream.write(payload, payloadOffset, chunk)
            payloadOffset += chunk
        }
    }

    /**
     * Ring-buffer stream read loop over [FileInputStream]:
     * Reads up to [MAX_AOA_WRITE_SIZE] (16,384 bytes) per `fis.read()` syscall and reassembles
     * coalesced or fragmented packets in [CarLifeStreamAssembler] strictly by `8 + payloadLen`
     * (Control `0x0001` / Touch `0x0006`) and `12 + payloadLen` (Video/Audio `0x0002..0x0005`).
     */
    private suspend fun CoroutineScope.runDirectReadLoop(
        fis: FileInputStream,
        sessionId: Long
    ) {
        val readBuffer = ByteArray(MAX_AOA_WRITE_SIZE)
        val streamAssembler = CarLifeStreamAssembler(initialCapacity = 65_536)

        try {
            while (isActive && activeSessionId == sessionId) {
                val bytesRead = fis.read(readBuffer, 0, MAX_AOA_WRITE_SIZE)
                if (bytesRead < 0) {
                    throw EOFException("USB AOA input stream reached EOF")
                }
                if (bytesRead == 0) continue

                val rawSnapshot = readBuffer.copyOf(bytesRead)
                val rawCh = if (bytesRead >= 8) {
                    ByteBuffer.wrap(rawSnapshot, 0, 4).order(ByteOrder.BIG_ENDIAN).int
                } else {
                    0
                }
                val rawLen = if (bytesRead >= 8) {
                    ByteBuffer.wrap(rawSnapshot, 4, 4).order(ByteOrder.BIG_ENDIAN).int
                } else {
                    0
                }
                val hasZeroInnerLenPrefix = bytesRead > 8 &&
                    bytesRead >= 12 &&
                    rawSnapshot[8] == 0.toByte() &&
                    rawSnapshot[9] == 0.toByte() &&
                    rawSnapshot[10] == 0.toByte() &&
                    rawSnapshot[11] == 0.toByte()

                // Fast-path guard against "Payload: 0B" on >8-byte reads where HU sends a no-Protobuf command:
                // bytes[0..3]=ch, bytes[4..7]=0, bytes[8..11]=[00 00 00 00], bytes[12..15]=serviceId
                if (bytesRead > 8 && rawCh in 1..6 && rawLen == 0 && hasZeroInnerLenPrefix && bytesRead >= 16) {
                    streamAssembler.reset()
                    val resolvedChannel = com.example.protocol.carlife.CarLifeChannel.fromId(rawCh)
                        ?: com.example.protocol.carlife.CarLifeChannel.CONTROL
                    val extractedPayload = rawSnapshot.copyOfRange(8, rawSnapshot.size)
                    val noProtoFrame = CarLifeFrame(
                        header = com.example.protocol.carlife.CarLifeHeader(
                            channel = resolvedChannel,
                            rawChannelId = rawCh,
                            payloadLength = extractedPayload.size,
                            timestamp = 0L,
                            includeOuterTimestamp = false
                        ),
                        payload = extractedPayload
                    )
                    _rxFrames.incrementAndGet()
                    _rxBytes.addAndGet(noProtoFrame.totalFrameBytes.toLong())
                    _incomingFrames.emit(noProtoFrame)
                    continue
                }

                streamAssembler.append(readBuffer, 0, bytesRead)
                val frames = streamAssembler.drainFrames()

                if (frames.isEmpty() && bytesRead > 8) {
                    // Fallback if HU sent a raw packet >8B that didn't match standard outer length (e.g. rawLen == 0 or non-standard header)
                    if (rawCh !in 1..6 || rawLen == 0 || hasZeroInnerLenPrefix) {
                        val rawHex = rawSnapshot.take(64).joinToString(" ") { "%02X".format(it) }
                        Log.w(TAG, "USB AOA raw read ($bytesRead B, ch=$rawCh, len=$rawLen): $rawHex")
                        streamAssembler.reset()
                        val fallbackPayload = if (rawCh in 1..6) {
                            rawSnapshot.copyOfRange(8, rawSnapshot.size)
                        } else {
                            rawSnapshot
                        }
                        val fallbackFrame = CarLifeFrame(
                            header = com.example.protocol.carlife.CarLifeHeader(
                                channel = com.example.protocol.carlife.CarLifeChannel.fromId(rawCh)
                                    ?: com.example.protocol.carlife.CarLifeChannel.CONTROL,
                                rawChannelId = if (rawCh in 1..6) rawCh else 1,
                                payloadLength = fallbackPayload.size,
                                timestamp = 0L,
                                includeOuterTimestamp = false
                            ),
                            payload = fallbackPayload
                        )
                        _rxFrames.incrementAndGet()
                        _rxBytes.addAndGet(bytesRead.toLong())
                        _incomingFrames.emit(fallbackFrame)
                        continue
                    }
                } else if (frames.isEmpty() && bytesRead in 4..8 && rawCh !in 1..6) {
                    // Recover split USB AOA transfer (4..8B) carrying [00 00 00 00][serviceId] or [serviceId]
                    val word0 = ByteBuffer.wrap(rawSnapshot, 0, 4).order(ByteOrder.BIG_ENDIAN).int
                    val word4 = if (bytesRead == 8) {
                        ByteBuffer.wrap(rawSnapshot, 4, 4).order(ByteOrder.BIG_ENDIAN).int
                    } else {
                        0
                    }
                    val hasServiceAt4 = bytesRead == 8 && com.example.protocol.carlife.CarLifeMsgType.isCarLifeServiceId(word4)
                    val hasServiceAt0 = com.example.protocol.carlife.CarLifeMsgType.isCarLifeServiceId(word0)
                    if (hasServiceAt4 || hasServiceAt0) {
                        val rawHex = rawSnapshot.joinToString(" ") { "%02X".format(it) }
                        Log.w(TAG, "USB AOA split tail read ($bytesRead B): $rawHex")
                        streamAssembler.reset()
                        val recoveredFrame = CarLifeFrame(
                            header = com.example.protocol.carlife.CarLifeHeader(
                                channel = com.example.protocol.carlife.CarLifeChannel.CONTROL,
                                rawChannelId = 1,
                                payloadLength = rawSnapshot.size,
                                timestamp = 0L,
                                includeOuterTimestamp = false
                            ),
                            payload = rawSnapshot
                        )
                        _rxFrames.incrementAndGet()
                        _rxBytes.addAndGet(bytesRead.toLong())
                        _incomingFrames.emit(recoveredFrame)
                        continue
                    }
                }

                for (frame in frames) {
                    val effectiveFrame = if (frame.payload.isEmpty() && bytesRead > 8) {
                        val rawHex = rawSnapshot.take(64).joinToString(" ") { "%02X".format(it) }
                        Log.w(
                            TAG,
                            "USB AOA RX frame with payloadLen=0 (raw bytesRead=$bytesRead B): [$rawHex]"
                        )
                        val extractedPayload = if (rawCh in 1..6) {
                            rawSnapshot.copyOfRange(8, rawSnapshot.size)
                        } else {
                            rawSnapshot
                        }
                        frame.copy(
                            header = frame.header.copy(payloadLength = extractedPayload.size),
                            payload = extractedPayload
                        )
                    } else {
                        frame
                    }
                    _rxFrames.incrementAndGet()
                    _rxBytes.addAndGet(effectiveFrame.totalFrameBytes.toLong())
                    _incomingFrames.emit(effectiveFrame)
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (ioe: IOException) {
            Log.w(TAG, "USB AOA bulk IN stream terminated (session=$sessionId): ${ioe.message}")
            if (isActive && activeSessionId == sessionId) {
                externalScope.launch {
                    closeSession(
                        reason = "Head Unit stream closed (${ioe.javaClass.simpleName}: ${ioe.message})",
                        expectedSessionId = sessionId
                    )
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Unexpected error in USB AOA read loop (session=$sessionId)", t)
            if (isActive && activeSessionId == sessionId) {
                externalScope.launch {
                    closeSession(
                        reason = "Fatal transport error: ${t.message}",
                        expectedSessionId = sessionId
                    )
                }
            }
        }
    }

    /**
     * Dedicated high-priority writer loop draining [CarLifeUsbWriteQueue] (`0x0003` audio & `0x0001` control
     * prioritized ahead of `0x0002` video) into [FileOutputStream] in 16,384-byte chunks without
     * blocking `MediaCodec` or `AudioRecord`.
     */
    private fun runDedicatedUsbWriterLoop(
        fos: FileOutputStream,
        queue: CarLifeUsbWriteQueue,
        sessionId: Long
    ) {
        val chunkScratch = ByteArray(MAX_AOA_WRITE_SIZE)
        try {
            while (writerRunning.get() && activeSessionId == sessionId && !Thread.currentThread().isInterrupted) {
                val frame = queue.take()
                if (!writerRunning.get() || activeSessionId != sessionId) break
                writeFrameChunked16K(fos, frame, chunkScratch)
                _txFrames.incrementAndGet()
                _txBytes.addAndGet(frame.totalFrameBytes.toLong())
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (ioe: IOException) {
            Log.w(TAG, "USB AOA bulk OUT stream terminated (session=$sessionId): ${ioe.message}")
            if (writerRunning.get() && activeSessionId == sessionId) {
                externalScope.launch {
                    closeSession(
                        reason = "USB bulk OUT write error: ${ioe.message}",
                        expectedSessionId = sessionId
                    )
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Unexpected error in USB writer thread (session=$sessionId): ${t.message}", t)
            if (writerRunning.get() && activeSessionId == sessionId) {
                externalScope.launch {
                    closeSession(
                        reason = "USB writer error: ${t.message}",
                        expectedSessionId = sessionId
                    )
                }
            }
        }
    }

    suspend fun closeSession(
        reason: String = "Session closed by user",
        expectedSessionId: Long? = null
    ) {
        lifecycleMutex.withLock {
            if (expectedSessionId != null && activeSessionId != expectedSessionId) {
                Log.d(
                    TAG,
                    "Ignoring stale closeSession(expected=$expectedSessionId, current=$activeSessionId): $reason"
                )
                return@withLock
            }
            val alreadyIdle = activeSessionId == 0L &&
                parcelFd == null &&
                _state.value is UsbTransportState.Disconnected
            if (alreadyIdle) {
                return@withLock
            }
            closeResourcesLocked()
            _state.value = UsbTransportState.Disconnected
            Log.i(TAG, "USB AOA session closed: $reason")
        }
    }

    suspend fun shutdown() {
        closeSession("Service shutdown")
        if (isReceiverRegistered.compareAndSet(true, false)) {
            runCatching { appContext.unregisterReceiver(usbBroadcastReceiver) }
        }
    }

    /**
     * Releases the active `/dev/usb_accessory` file descriptor and joins reader/writer workers
     * BEFORE returning so Linux `f_accessory` clears `open_excl` (`acc_release`) prior to any
     * subsequent `usbManager.openAccessory()` call on replug.
     */
    private suspend fun closeResourcesLocked() {
        activeSessionId = 0L
        activeSessionOpenedElapsedMs = -1L
        writerRunning.set(false)

        val prevReadJob = readJob
        readJob = null
        val prevWriterThread = writerThread
        writerThread = null
        val prevQueue = outgoingQueue
        val prevPfd = parcelFd
        val prevFis = fileInputStream
        val prevFos = fileOutputStream

        parcelFd = null
        fileInputStream = null
        fileOutputStream = null
        activeAccessory = null

        prevQueue.clear()
        prevReadJob?.cancel()
        prevWriterThread?.interrupt()

        withContext(NonCancellable + ioDispatcher) {
            // Closing ParcelFileDescriptor first signals blocked acc_read/acc_write syscalls via IoBridge.
            runCatching { prevPfd?.close() }
            runCatching { prevFis?.close() }
            runCatching { prevFos?.close() }
            withTimeoutOrNull(450L) {
                prevReadJob?.cancelAndJoin()
            }
            runCatching {
                if (prevWriterThread != null && prevWriterThread !== Thread.currentThread()) {
                    prevWriterThread.join(350L)
                }
            }
        }
    }

    private fun requestAccessoryPermission(accessory: UsbAccessory) {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val permissionIntent = Intent(ACTION_USB_PERMISSION).apply {
            setPackage(appContext.packageName)
        }
        val pendingIntent = PendingIntent.getBroadcast(
            appContext,
            0,
            permissionIntent,
            flags
        )
        usbManager.requestPermission(accessory, pendingIntent)
    }

    private fun registerUsbReceiverIfNeeded() {
        if (isReceiverRegistered.compareAndSet(false, true)) {
            val filter = IntentFilter().apply {
                addAction(ACTION_USB_PERMISSION)
                addAction(UsbManager.ACTION_USB_ACCESSORY_DETACHED)
            }
            ContextCompat.registerReceiver(
                appContext,
                usbBroadcastReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }
    }

    private fun extractAccessoryFromIntent(intent: Intent): UsbAccessory? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY)
        }
    }

    companion object {
        private const val TAG = "UsbAccessoryTransport"
        const val ACTION_USB_PERMISSION = "com.example.core.usb.ACTION_USB_PERMISSION"
        const val MAX_AOA_CHUNK = 16_384
        const val MAX_AOA_WRITE_SIZE = MAX_AOA_CHUNK
        const val WRITER_QUEUE_CAPACITY = 512
        const val MAX_QUEUED_VIDEO_FRAMES = 8
        const val STALE_DETACH_GUARD_MS = 1_500L
        const val REOPEN_COOLDOWN_MS = 2_000L
        val DEFAULT_OPEN_RETRY_DELAYS_MS = longArrayOf(0L, 120L, 250L, 400L, 650L)

        val KNOWN_MANUFACTURERS = setOf(
            "Baidu",
            "Baidu_CarLife",
            "Baidu Inc.",
            "Baidu CarLife",
            "Analysis",
            "Google, Inc."
        )

        val KNOWN_MODELS = setOf(
            "CarLife",
            "CarLife_Module"
        )
    }
}

/**
 * Thread-safe USB AOA write queue backed by [LinkedBlockingQueue]s with two guarantees:
 * 1. Audio (`0x0003`) and Control (`0x0001`) packets ALWAYS dequeue ahead of buffered `0x0002` video frames.
 * 2. When more than [maxVideoFrames] (default `8`) video frames build up in the queue, stale `0x0002`
 *    P-frames are evicted cleanly so head-unit latency never accumulates.
 */
internal class CarLifeUsbWriteQueue(
    val maxVideoFrames: Int = UsbAccessoryTransport.MAX_QUEUED_VIDEO_FRAMES,
    private val onVideoCongestionDrop: (() -> Unit)? = null,
    private val gopSafeRecoveryEnabled: Boolean = (onVideoCongestionDrop != null)
) {
    private data class QueuedVideoFrame(
        val frame: CarLifeFrame,
        val isKeyFrame: Boolean,
        val isHeartbeat: Boolean = false
    )

    private val priorityQueue = LinkedBlockingQueue<CarLifeFrame>(UsbAccessoryTransport.WRITER_QUEUE_CAPACITY)
    private val videoQueue = LinkedBlockingQueue<QueuedVideoFrame>()
    private val lock = ReentrantLock()
    private val notEmpty = lock.newCondition()
    private var awaitingRecoveryKeyFrame: Boolean = false

    val droppedVideoPFrames = AtomicLong(0L)

    val prioritySize: Int
        get() = priorityQueue.size

    val videoSize: Int
        get() = videoQueue.size

    val isAwaitingRecoveryKeyFrame: Boolean
        get() = lock.withLock { awaitingRecoveryKeyFrame }

    fun enqueue(frame: CarLifeFrame, isKeyFrameHint: Boolean? = null): Boolean {
        var triggerCongestionCallback = false
        lock.withLock {
            if (frame.channel != CarLifeChannel.VIDEO) {
                if (!priorityQueue.offer(frame)) {
                    // Preserve audio/control responsiveness even under extreme burst
                    priorityQueue.poll()
                    priorityQueue.offer(frame)
                }
            } else {
                val isHeartbeat = isVideoHeartbeat(frame)
                val isKeyOrConfig = if (isHeartbeat) {
                    true
                } else {
                    isKeyFrameHint ?: isVideoKeyFrameOrHeartbeat(frame)
                }

                if (isHeartbeat) {
                    if (videoQueue.size < maxVideoFrames) {
                        videoQueue.offer(QueuedVideoFrame(frame = frame, isKeyFrame = true, isHeartbeat = true))
                    }
                } else if (isKeyOrConfig) {
                    // Fresh IDR keyframe heals any broken GOP and evicts stale buffered video frames on congestion/recovery
                    val wasRecovering = awaitingRecoveryKeyFrame
                    awaitingRecoveryKeyFrame = false
                    if (wasRecovering || (gopSafeRecoveryEnabled && videoQueue.size >= maxVideoFrames)) {
                        evictAllStaleNonHeartbeatFramesLocked()
                    } else {
                        while (videoQueue.size >= maxVideoFrames) {
                            val dropped = evictOldestStaleVideoFrameLocked()
                            if (!dropped) break
                        }
                    }
                    videoQueue.offer(QueuedVideoFrame(frame = frame, isKeyFrame = true, isHeartbeat = false))
                } else {
                    // Regular dependent P-frame
                    if (gopSafeRecoveryEnabled && awaitingRecoveryKeyFrame) {
                        // Do NOT feed broken-GOP P-frames to the Head Unit H.264 decoder while waiting for a recovery IDR
                        droppedVideoPFrames.incrementAndGet()
                        return true
                    }
                    if (videoQueue.size >= maxVideoFrames) {
                        while (videoQueue.size >= maxVideoFrames) {
                            val dropped = evictOldestStaleVideoFrameLocked()
                            if (!dropped) break
                        }
                        if (gopSafeRecoveryEnabled) {
                            // Congestion detected with active IDR callback: enter GOP recovery mode and request crisp IDR
                            awaitingRecoveryKeyFrame = true
                            droppedVideoPFrames.incrementAndGet()
                            triggerCongestionCallback = true
                        } else {
                            videoQueue.offer(QueuedVideoFrame(frame = frame, isKeyFrame = false, isHeartbeat = false))
                        }
                    } else {
                        videoQueue.offer(QueuedVideoFrame(frame = frame, isKeyFrame = false, isHeartbeat = false))
                    }
                }
            }
            notEmpty.signal()
        }
        if (triggerCongestionCallback) {
            onVideoCongestionDrop?.invoke()
        }
        return true
    }

    @Throws(InterruptedException::class)
    fun take(): CarLifeFrame {
        lock.withLock {
            while (true) {
                priorityQueue.poll()?.let { return it }
                videoQueue.poll()?.let { return it.frame }
                notEmpty.await()
            }
        }
    }

    fun pollNonBlocking(): CarLifeFrame? {
        lock.withLock {
            priorityQueue.poll()?.let { return it }
            return videoQueue.poll()?.frame
        }
    }

    fun clear() {
        lock.withLock {
            priorityQueue.clear()
            videoQueue.clear()
            awaitingRecoveryKeyFrame = false
        }
    }

    private fun evictAllStaleNonHeartbeatFramesLocked() {
        val iterator = videoQueue.iterator()
        while (iterator.hasNext()) {
            val candidate = iterator.next()
            if (!candidate.isHeartbeat) {
                iterator.remove()
                if (!candidate.isKeyFrame) {
                    droppedVideoPFrames.incrementAndGet()
                }
            }
        }
    }

    private fun evictOldestStaleVideoFrameLocked(): Boolean {
        val iterator = videoQueue.iterator()
        while (iterator.hasNext()) {
            val candidate = iterator.next()
            if (!candidate.isKeyFrame) {
                iterator.remove()
                droppedVideoPFrames.incrementAndGet()
                return true
            }
        }
        // If only keyframes remain above limit, drop the oldest queued video frame
        val oldest = videoQueue.poll()
        if (oldest != null) {
            if (!oldest.isKeyFrame) droppedVideoPFrames.incrementAndGet()
            return true
        }
        return false
    }

    companion object {
        fun isVideoHeartbeat(frame: CarLifeFrame): Boolean {
            if (frame.channel != CarLifeChannel.VIDEO) return false
            val payload = frame.payload
            if (payload.isEmpty()) return true
            val isAoA20B = !frame.header.includeOuterTimestamp && payload.size >= 12
            if (!isAoA20B) return false
            val serviceType = ((payload[8].toInt() and 0xFF) shl 24) or
                ((payload[9].toInt() and 0xFF) shl 16) or
                ((payload[10].toInt() and 0xFF) shl 8) or
                (payload[11].toInt() and 0xFF)
            return serviceType == com.example.protocol.carlife.CarLifeMsgType.MSG_VIDEO_HEARTBEAT
        }

        fun isVideoKeyFrameOrHeartbeat(frame: CarLifeFrame): Boolean {
            if (frame.channel != CarLifeChannel.VIDEO) return false
            val payload = frame.payload
            if (payload.isEmpty()) return true
            val isAoA20B = !frame.header.includeOuterTimestamp && payload.size >= 12
            val nalOffset = if (isAoA20B) {
                val serviceType = ((payload[8].toInt() and 0xFF) shl 24) or
                    ((payload[9].toInt() and 0xFF) shl 16) or
                    ((payload[10].toInt() and 0xFF) shl 8) or
                    (payload[11].toInt() and 0xFF)
                if (serviceType == com.example.protocol.carlife.CarLifeMsgType.MSG_VIDEO_HEARTBEAT) {
                    return true
                }
                12
            } else {
                0
            }
            if (payload.size <= nalOffset + 4) return false
            // Scan the leading bytes of the frame for Annex-B start codes marking SPS(7), PPS(8), or IDR(5)
            val scanLimit = minOf(payload.size - 4, nalOffset + 128)
            var i = nalOffset
            while (i < scanLimit) {
                if (payload[i] == 0.toByte() &&
                    payload[i + 1] == 0.toByte() &&
                    payload[i + 2] == 0.toByte() &&
                    payload[i + 3] == 1.toByte() &&
                    i + 4 < payload.size
                ) {
                    val nalType = payload[i + 4].toInt() and 0x1F
                    if (nalType == 5 || nalType == 7 || nalType == 8) return true
                    i += 4
                    continue
                }
                if (payload[i] == 0.toByte() &&
                    payload[i + 1] == 0.toByte() &&
                    payload[i + 2] == 1.toByte() &&
                    i + 3 < payload.size
                ) {
                    val nalType = payload[i + 3].toInt() and 0x1F
                    if (nalType == 5 || nalType == 7 || nalType == 8) return true
                    i += 3
                    continue
                }
                i++
            }
            return false
        }
    }
}
