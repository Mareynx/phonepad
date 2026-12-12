package com.phonepad.ds4.network

import android.content.Context
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Process
import android.os.SystemClock
import com.phonepad.ds4.haptics.RumbleEngine
import com.phonepad.ds4.layout.LayoutSyncClient
import com.phonepad.ds4.layout.SyncedLayoutSpec
import com.phonepad.ds4.protocol.PhonePadProtocol
import com.phonepad.ds4.sensors.GyroMode
import com.phonepad.ds4.sensors.ImuMath
import com.phonepad.ds4.sensors.ImuTracker
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.LockSupport

data class ConnectionTelemetry(
    val active: Boolean = false,
    val connected: Boolean = false,
    val host: String = "",
    val port: Int = PhonePadProtocol.DEFAULT_GAMEPAD_PORT,
    val slotIndex: Int = -1,
    val ledR: Int = 59,
    val ledG: Int = 130,
    val ledB: Int = 246,
    val largeMotor: Int = 0,
    val smallMotor: Int = 0,
    val layoutRev: Int = 0,
    val rttMs: Float = -1f,
    val kicked: Boolean = false,
    val slotsFull: Boolean = false,
    val errorMessage: String? = null,
)

/**
 * Low-latency UDP Gamepad Client:
 * - Acquires WIFI_MODE_FULL_LOW_LATENCY (API 29+) / WIFI_MODE_FULL_HIGH_PERF (API 26-28).
 * - High-priority sender thread wakes immediately on any touch/button change (0 ms wait)
 *   AND ticks at a steady 150 Hz cadence for live IMU telemetry.
 * - Zero heap allocations per MSG_INPUT packet (reuses pre-allocated 48-byte ByteBuffer).
 * - Dedicated receiver thread decodes MSG_FEEDBACK, computes EWMA RTT, drives RumbleEngine,
 *   and publishes ConnectionTelemetry.
 */
class UdpGamepadClient(
    private val context: Context,
    private val clientId: Int,
    private val imuTracker: ImuTracker,
    private val rumbleEngine: RumbleEngine,
    private val layoutSyncClient: LayoutSyncClient = LayoutSyncClient(),
    private val onLayoutSynced: ((host: String, rev: Int, rawJson: String) -> Unit)? = null,
) {
    private val _telemetry = MutableStateFlow(ConnectionTelemetry())
    val telemetry: StateFlow<ConnectionTelemetry> = _telemetry.asStateFlow()

    private val _syncedLayout = MutableStateFlow<SyncedLayoutSpec?>(null)
    val syncedLayout: StateFlow<SyncedLayoutSpec?> = _syncedLayout.asStateFlow()

    private val _syncedLayoutRev = MutableStateFlow(0)
    val syncedLayoutRev: StateFlow<Int> = _syncedLayoutRev.asStateFlow()

    private val running = AtomicBoolean(false)
    private val inputDirty = AtomicBoolean(false)
    private val connectionGen = AtomicInteger(0)
    private val layoutFetchInFlight = AtomicBoolean(false)

    // Layout sync tracking (updated from receiver/sync background threads)
    @Volatile private var activeHost: String = ""
    @Volatile private var activeHttpPort: Int = PhonePadProtocol.DEFAULT_HTTP_PORT
    @Volatile private var lastSyncedRev: Int = 0
    @Volatile private var lastSyncedSlot: Int = -1
    @Volatile private var lastFailedRev: Int = -1
    @Volatile private var lastFailedAttemptMs: Long = 0L

    // Shared lock-free touch/button state updated by GamepadTouchView on UI thread
    private val inputLock = Any()
    private val liveInput = PhonePadProtocol.InputState()

    @Volatile
    private var senderThread: Thread? = null
    @Volatile
    private var receiverThread: Thread? = null
    @Volatile
    private var socket: DatagramSocket? = null
    @Volatile
    private var wifiLock: WifiManager.WifiLock? = null

    /**
     * Copies touch/button state from GamepadTouchView and wakes the sender thread immediately.
     */
    fun updateTouchState(
        dpad: Int,
        buttonMask: Int,
        special: Int,
        lx: Int,
        ly: Int,
        rx: Int,
        ry: Int,
        l2: Int,
        r2: Int,
        f1Active: Boolean,
        f1Id: Int,
        f1X: Int,
        f1Y: Int,
        f2Active: Boolean,
        f2Id: Int,
        f2X: Int,
        f2Y: Int,
    ) {
        synchronized(inputLock) {
            liveInput.dpad = dpad
            liveInput.buttonMask = buttonMask
            liveInput.special = special
            liveInput.lx = lx
            liveInput.ly = ly
            liveInput.rx = rx
            liveInput.ry = ry
            liveInput.l2 = l2
            liveInput.r2 = r2
            liveInput.f1Active = f1Active
            liveInput.f1Id = f1Id
            liveInput.f1X = f1X
            liveInput.f1Y = f1Y
            liveInput.f2Active = f2Active
            liveInput.f2Id = f2Id
            liveInput.f2X = f2X
            liveInput.f2Y = f2Y
        }
        inputDirty.set(true)
        senderThread?.let { LockSupport.unpark(it) }
    }

    fun connect(
        host: String,
        port: Int,
        httpPort: Int = PhonePadProtocol.DEFAULT_HTTP_PORT,
        cachedLayoutRev: Int = 0,
        cachedLayout: SyncedLayoutSpec? = null,
    ) {
        disconnect()
        val cleanHost = host.trim()
        if (cleanHost.isEmpty()) return

        val gen = connectionGen.incrementAndGet()
        activeHost = cleanHost
        activeHttpPort = httpPort.coerceIn(1, 65535)
        lastSyncedRev = if (cachedLayout != null) cachedLayoutRev.coerceIn(0, 255) else 0
        lastSyncedSlot = -1 // Verify slot override once on first feedback even when preloaded
        lastFailedRev = -1
        lastFailedAttemptMs = 0L
        layoutFetchInFlight.set(false)

        if (cachedLayout != null) {
            _syncedLayout.value = cachedLayout
            _syncedLayoutRev.value = lastSyncedRev
        } else {
            _syncedLayout.value = null
            _syncedLayoutRev.value = 0
        }

        running.set(true)
        synchronized(inputLock) { liveInput.reset() }
        acquireWifiLock()

        _telemetry.value = ConnectionTelemetry(
            active = true,
            connected = false,
            host = cleanHost,
            port = port,
            slotIndex = -1,
            layoutRev = lastSyncedRev,
        )

        val worker = Thread({
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            } catch (_: Throwable) {
                // Ignore if priority elevation unavailable
            }

            val resolvedAddr = try {
                InetAddress.getByName(cleanHost)
            } catch (t: Throwable) {
                _telemetry.value = _telemetry.value.copy(
                    active = false,
                    connected = false,
                    errorMessage = "Unable to resolve $cleanHost",
                )
                running.set(false)
                releaseWifiLock()
                return@Thread
            }

            val udpSocket = try {
                DatagramSocket().apply {
                    soTimeout = 450
                    runCatching { trafficClass = 0x10 } // IPTOS_LOWDELAY
                    runCatching { sendBufferSize = 65536 }
                    runCatching { receiveBufferSize = 65536 }
                }
            } catch (t: Throwable) {
                _telemetry.value = _telemetry.value.copy(
                    active = false,
                    connected = false,
                    errorMessage = "Socket error: ${t.message}",
                )
                running.set(false)
                releaseWifiLock()
                return@Thread
            }
            socket = udpSocket

            // Start receiver thread
            val rx = Thread({
                runReceiverLoop(udpSocket, gen)
            }, "PhonePad-UdpRx").apply {
                isDaemon = true
                start()
            }
            receiverThread = rx

            // Pre-allocated zero-GC buffers & DatagramPackets
            val inputBuffer: ByteBuffer = PhonePadProtocol.allocateInputBuffer()
            val inputPacket = DatagramPacket(
                inputBuffer.array(),
                PhonePadProtocol.INPUT_PACKET_SIZE,
                resolvedAddr,
                port,
            )

            val pingBuffer: ByteBuffer =
                ByteBuffer.allocate(PhonePadProtocol.PING_PACKET_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            val pingPacket = DatagramPacket(
                pingBuffer.array(),
                PhonePadProtocol.PING_PACKET_SIZE,
                resolvedAddr,
                port,
            )

            val localCopy = PhonePadProtocol.InputState()
            var seq = 1
            var pingSeq = 1
            var lastHelloMs = 0L
            var lastPingMs = 0L
            var nextTickNs = System.nanoTime()

            // Send immediate HELLO + PING on connect
            sendHello(udpSocket, resolvedAddr, port)
            lastHelloMs = SystemClock.elapsedRealtime()

            while (running.get()) {
                val nowMs = SystemClock.elapsedRealtime()
                if (nowMs - lastHelloMs >= HELLO_INTERVAL_MS) {
                    lastHelloMs = nowMs
                    sendHello(udpSocket, resolvedAddr, port)
                }

                if (nowMs - lastPingMs >= PING_INTERVAL_MS) {
                    lastPingMs = nowMs
                    val nowUs = monotonicMicros32()
                    PhonePadProtocol.encodePing(pingBuffer, clientId, pingSeq++, nowUs)
                    runCatching { udpSocket.send(pingPacket) }
                }

                // Snapshot touch state into localCopy (zero allocation)
                synchronized(inputLock) {
                    localCopy.dpad = liveInput.dpad
                    localCopy.buttonMask = liveInput.buttonMask
                    localCopy.special = liveInput.special
                    localCopy.lx = liveInput.lx
                    localCopy.ly = liveInput.ly
                    localCopy.rx = liveInput.rx
                    localCopy.ry = liveInput.ry
                    localCopy.l2 = liveInput.l2
                    localCopy.r2 = liveInput.r2
                    localCopy.f1Active = liveInput.f1Active
                    localCopy.f1Id = liveInput.f1Id
                    localCopy.f1X = liveInput.f1X
                    localCopy.f1Y = liveInput.f1Y
                    localCopy.f2Active = liveInput.f2Active
                    localCopy.f2Id = liveInput.f2Id
                    localCopy.f2X = liveInput.f2X
                    localCopy.f2Y = liveInput.f2Y
                }

                // Merge live IMU telemetry (200 Hz sensor values)
                localCopy.gyroX = imuTracker.gyroX
                localCopy.gyroY = imuTracker.gyroY
                localCopy.gyroZ = imuTracker.gyroZ
                localCopy.accelX = imuTracker.accelX
                localCopy.accelY = imuTracker.accelY
                localCopy.accelZ = imuTracker.accelZ

                // Apply optional Tilt-Steer or Gyro-Aim modes on top of thumbsticks
                when (imuTracker.gyroMode) {
                    GyroMode.STEAM_NATIVE -> Unit
                    GyroMode.TILT_STEER_LX -> {
                        val offset = ImuMath.computeTiltSteerOffset(
                            accelX = imuTracker.remappedAccelX,
                            accelY = imuTracker.remappedAccelY,
                            accelZ = imuTracker.remappedAccelZ,
                            sensitivity = imuTracker.gyroSensitivity,
                            invertX = imuTracker.invertGyroX,
                        )
                        localCopy.lx = ImuMath.blendStickByte(localCopy.lx, offset)
                    }
                    GyroMode.GYRO_AIM_RX_RY -> {
                        val (dx, dy) = ImuMath.computeGyroAimOffsets(
                            gyroXRad = imuTracker.remappedGyroXRad,
                            gyroYRad = imuTracker.remappedGyroYRad,
                            sensitivity = imuTracker.gyroSensitivity,
                            invertX = imuTracker.invertGyroX,
                            invertY = imuTracker.invertGyroY,
                        )
                        localCopy.rx = ImuMath.blendStickByte(localCopy.rx, dx)
                        localCopy.ry = ImuMath.blendStickByte(localCopy.ry, dy)
                    }
                }

                val tsUs = monotonicMicros32()
                PhonePadProtocol.encodeInput(
                    buffer = inputBuffer,
                    clientId = clientId,
                    seq = seq++,
                    timestampUs = tsUs,
                    state = localCopy,
                )
                runCatching { udpSocket.send(inputPacket) }

                inputDirty.set(false)
                val nowNs = System.nanoTime()
                nextTickNs = if (nextTickNs + CADENCE_NS < nowNs) {
                    nowNs + CADENCE_NS
                } else {
                    nextTickNs + CADENCE_NS
                }

                // Wait until next 150 Hz tick OR wake immediately if inputDirty becomes true!
                val remainingNs = nextTickNs - System.nanoTime()
                if (remainingNs > 0L && !inputDirty.get() && running.get()) {
                    LockSupport.parkNanos(remainingNs)
                }
            }

            // Send MSG_BYE cleanly twice to guard against single UDP drop
            val byeBytes = PhonePadProtocol.encodeBye(clientId)
            val byePacket = DatagramPacket(byeBytes, byeBytes.size, resolvedAddr, port)
            repeat(2) {
                runCatching { udpSocket.send(byePacket) }
            }

            runCatching { udpSocket.close() }
            socket = null
            rumbleEngine.stop()
            releaseWifiLock()
        }, "PhonePad-UdpTx").apply {
            isDaemon = true
            start()
        }
        senderThread = worker
    }

    fun disconnect() {
        connectionGen.incrementAndGet()
        val wasRunning = running.getAndSet(false)
        senderThread?.let { LockSupport.unpark(it) }
        if (wasRunning) {
            runCatching { senderThread?.join(250) }
        }
        runCatching { socket?.close() }
        socket = null
        senderThread = null
        receiverThread = null
        lastSyncedRev = 0
        lastSyncedSlot = -1
        lastFailedRev = -1
        lastFailedAttemptMs = 0L
        layoutFetchInFlight.set(false)
        _syncedLayout.value = null
        _syncedLayoutRev.value = 0
        rumbleEngine.stop()
        releaseWifiLock()
        _telemetry.value = ConnectionTelemetry(active = false, connected = false)
    }

    private fun runReceiverLoop(udpSocket: DatagramSocket, gen: Int) {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)
        } catch (_: Throwable) {
            // Ignore
        }

        val rxBuf = ByteArray(128)
        val rxPacket = DatagramPacket(rxBuf, rxBuf.size)
        var ewmaRttMs = -1f
        var lastFeedbackMs = 0L

        while (running.get()) {
            try {
                rxPacket.length = rxBuf.size
                udpSocket.receive(rxPacket)
                val fb = PhonePadProtocol.decodeFeedback(rxPacket.data, rxPacket.length) ?: continue
                val nowMs = SystemClock.elapsedRealtime()
                lastFeedbackMs = nowMs

                if (fb.isPingReply && fb.echoTimeUs != 0L) {
                    val nowUs32 = monotonicMicros32().toLong() and 0xFFFFFFFFL
                    val sampleRtt = PhonePadProtocol.computeRttMs(nowUs32, fb.echoTimeUs)
                    if (sampleRtt != null) {
                        ewmaRttMs = if (ewmaRttMs < 0f) {
                            sampleRtt
                        } else {
                            ewmaRttMs * 0.75f + sampleRtt * 0.25f
                        }
                    }
                }

                if (fb.isKicked || fb.isSlotsFull) {
                    rumbleEngine.stop()
                } else {
                    rumbleEngine.updateRumble(fb.largeMotor, fb.smallMotor)
                }

                val current = _telemetry.value
                val validSlot = fb.slotIndex in 0..7
                val resolvedRgb = resolveLightbarRgb(fb.slotIndex, fb.ledR, fb.ledG, fb.ledB)

                _telemetry.value = current.copy(
                    connected = validSlot && !fb.isKicked && !fb.isSlotsFull,
                    slotIndex = if (validSlot) fb.slotIndex else -1,
                    ledR = resolvedRgb.first,
                    ledG = resolvedRgb.second,
                    ledB = resolvedRgb.third,
                    largeMotor = fb.largeMotor,
                    smallMotor = fb.smallMotor,
                    layoutRev = fb.layoutRev,
                    rttMs = ewmaRttMs,
                    kicked = fb.isKicked,
                    slotsFull = fb.isSlotsFull,
                    errorMessage = when {
                        fb.isKicked -> "Disconnected by PC Host"
                        fb.isSlotsFull -> "All controller slots full on PC"
                        else -> null
                    },
                )

                // Live PC-to-Phone custom layout auto-sync when revision or slot changes
                if (validSlot && !fb.isKicked && !fb.isSlotsFull && fb.layoutRev != 0) {
                    val needsSync = (fb.layoutRev != lastSyncedRev) || (fb.slotIndex != lastSyncedSlot)
                    if (needsSync) {
                        maybeFetchActiveLayout(
                            host = activeHost,
                            httpPort = activeHttpPort,
                            slotIndex = fb.slotIndex,
                            requestedRev = fb.layoutRev,
                            nowMs = nowMs,
                            gen = gen,
                        )
                    }
                }
            } catch (_: SocketTimeoutException) {
                val nowMs = SystemClock.elapsedRealtime()
                if (lastFeedbackMs > 0L && nowMs - lastFeedbackMs > LINK_TIMEOUT_MS) {
                    rumbleEngine.stop()
                    val current = _telemetry.value
                    if (current.connected) {
                        _telemetry.value = current.copy(connected = false)
                    }
                }
            } catch (_: Throwable) {
                if (!running.get()) break
            }
        }
    }

    private fun maybeFetchActiveLayout(
        host: String,
        httpPort: Int,
        slotIndex: Int,
        requestedRev: Int,
        nowMs: Long,
        gen: Int,
    ) {
        if (host.isBlank()) return
        if (requestedRev == lastFailedRev && (nowMs - lastFailedAttemptMs) < LAYOUT_RETRY_BACKOFF_MS) {
            return
        }
        if (!layoutFetchInFlight.compareAndSet(false, true)) return

        Thread({
            try {
                val fetched = layoutSyncClient.fetchActiveLayout(
                    host = host,
                    httpPort = httpPort,
                    slotIndex = slotIndex,
                )
                if (fetched != null && running.get() && connectionGen.get() == gen) {
                    val effectiveRev = if (fetched.rev > 0) fetched.rev else requestedRev
                    lastSyncedRev = effectiveRev
                    lastSyncedSlot = slotIndex
                    lastFailedRev = -1
                    _syncedLayoutRev.value = effectiveRev
                    _syncedLayout.value = fetched.layout
                    onLayoutSynced?.invoke(host, effectiveRev, fetched.rawJson)
                } else if (running.get() && connectionGen.get() == gen) {
                    lastFailedRev = requestedRev
                    lastFailedAttemptMs = SystemClock.elapsedRealtime()
                }
            } finally {
                layoutFetchInFlight.set(false)
            }
        }, "PhonePad-LayoutSync").apply {
            isDaemon = true
            start()
        }
    }

    private fun sendHello(udpSocket: DatagramSocket, addr: InetAddress, port: Int) {
        val battery = readBatteryPct()
        val deviceName = buildDeviceName()
        val bytes = PhonePadProtocol.encodeHello(clientId, battery, deviceName)
        runCatching {
            udpSocket.send(DatagramPacket(bytes, bytes.size, addr, port))
        }
    }

    private fun readBatteryPct(): Int {
        return try {
            val bm = context.applicationContext.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            val pct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
            if (pct in 0..100) pct else 255
        } catch (_: Throwable) {
            255
        }
    }

    private fun buildDeviceName(): String {
        val model = Build.MODEL?.trim().orEmpty()
        val manufacturer = Build.MANUFACTURER?.trim().orEmpty()
        return when {
            model.isEmpty() -> "Android PhonePad"
            manufacturer.isNotEmpty() && !model.startsWith(manufacturer, ignoreCase = true) ->
                "$manufacturer $model"
            else -> model
        }.take(48)
    }

    private fun monotonicMicros32(): Int {
        return ((System.nanoTime() / 1000L) and 0xFFFFFFFFL).toInt()
    }

    private fun resolveLightbarRgb(slot: Int, r: Int, g: Int, b: Int): Triple<Int, Int, Int> {
        if (r != 0 || g != 0 || b != 0) return Triple(r, g, b)
        return when (slot) {
            0 -> Triple(0x3B, 0x82, 0xF6) // P1 Blue
            1 -> Triple(0xEF, 0x44, 0x44) // P2 Red
            2 -> Triple(0x10, 0xB9, 0x81) // P3 Emerald
            3 -> Triple(0xEC, 0x48, 0x99) // P4 Pink
            else -> Triple(0x3B, 0x82, 0xF6)
        }
    }

    @Suppress("DEPRECATION")
    private fun acquireWifiLock() {
        try {
            val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                ?: return
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            val lock = wifi.createWifiLock(mode, "PhonePad:LowLatencyGamepad").apply {
                setReferenceCounted(false)
                acquire()
            }
            wifiLock = lock
        } catch (_: Throwable) {
            // Best-effort WifiLock
        }
    }

    private fun releaseWifiLock() {
        runCatching {
            val lock = wifiLock
            wifiLock = null
            if (lock != null && lock.isHeld) {
                lock.release()
            }
        }
    }

    companion object {
        private const val CADENCE_NS = 6_666_666L // 150 Hz steady IMU + keepalive cadence
        private const val PING_INTERVAL_MS = 500L
        private const val HELLO_INTERVAL_MS = 4000L
        private const val LINK_TIMEOUT_MS = 3500L
        private const val LAYOUT_RETRY_BACKOFF_MS = 1500L
    }
}
