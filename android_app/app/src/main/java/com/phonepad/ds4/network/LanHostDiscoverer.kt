package com.phonepad.ds4.network

import android.content.Context
import android.net.wifi.WifiManager
import android.os.SystemClock
import com.phonepad.ds4.protocol.PhonePadProtocol
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean

data class DiscoveredHost(
    val ip: String,
    val name: String,
    val udpPort: Int,
    val httpPort: Int,
    val slotsUsed: Int,
    val slotsMax: Int,
    val protocol: Int,
    val lastSeenMs: Long,
)

/**
 * Broadcasts `PP?1` to 255.255.255.255:42421 and active IPv4 subnet broadcast addresses
 * every 1.2s while on the Connect screen, collecting PhonePad PC hosts on the LAN.
 */
class LanHostDiscoverer(private val context: Context) {

    private val _hosts = MutableStateFlow<List<DiscoveredHost>>(emptyList())
    val hosts: StateFlow<List<DiscoveredHost>> = _hosts.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val running = AtomicBoolean(false)
    private var workerThread: Thread? = null
    @Volatile
    private var activeSocket: DatagramSocket? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        _isScanning.value = true

        workerThread = Thread({
            var multicastLock: WifiManager.MulticastLock? = null
            try {
                val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                multicastLock = wifi?.createMulticastLock("PhonePadDiscovery")?.apply {
                    setReferenceCounted(false)
                    runCatching { acquire() }
                }

                val socket = DatagramSocket().apply {
                    broadcast = true
                    soTimeout = 300
                }
                activeSocket = socket

                val foundMap = LinkedHashMap<String, DiscoveredHost>()
                val rxBuf = ByteArray(1024)
                val rxPacket = DatagramPacket(rxBuf, rxBuf.size)
                var lastProbeMs = 0L

                while (running.get()) {
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastProbeMs >= PROBE_INTERVAL_MS) {
                        lastProbeMs = now
                        sendProbes(socket)
                        pruneStaleHosts(foundMap, now)
                    }

                    try {
                        rxPacket.length = rxBuf.size
                        socket.receive(rxPacket)
                        val senderIp = rxPacket.address?.hostAddress ?: continue
                        val payload = String(rxPacket.data, 0, rxPacket.length, Charsets.UTF_8).trim()
                        val parsed = parseDiscoveryJson(senderIp, payload, SystemClock.elapsedRealtime())
                        if (parsed != null) {
                            foundMap["${parsed.ip}:${parsed.udpPort}"] = parsed
                            emitSorted(foundMap)
                        }
                    } catch (_: SocketTimeoutException) {
                        pruneStaleHosts(foundMap, SystemClock.elapsedRealtime())
                    } catch (_: Throwable) {
                        if (!running.get()) break
                    }
                }
            } catch (_: Throwable) {
                // Network unavailable or socket closed
            } finally {
                runCatching { activeSocket?.close() }
                activeSocket = null
                runCatching {
                    if (multicastLock?.isHeld == true) multicastLock.release()
                }
                _isScanning.value = false
            }
        }, "PhonePad-LanDiscovery").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        runCatching { activeSocket?.close() }
        workerThread?.interrupt()
        workerThread = null
        _isScanning.value = false
    }

    private fun sendProbes(socket: DatagramSocket) {
        val probe = PhonePadProtocol.DISCOVERY_PROBE_BYTES
        val targets = LinkedHashSet<InetAddress>()
        runCatching { targets.add(InetAddress.getByName("255.255.255.255")) }

        // Add per-interface subnet broadcast addresses (helps on strict routers & hotspots)
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces != null && ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                for (ifaceAddr in iface.interfaceAddresses) {
                    val addr = ifaceAddr.address
                    val bcast = ifaceAddr.broadcast
                    if (addr is Inet4Address && bcast != null) {
                        targets.add(bcast)
                    }
                }
            }
        }

        for (target in targets) {
            runCatching {
                val pkt = DatagramPacket(probe, probe.size, target, PhonePadProtocol.DEFAULT_DISCOVERY_PORT)
                socket.send(pkt)
            }
        }
    }

    private fun pruneStaleHosts(map: MutableMap<String, DiscoveredHost>, nowMs: Long) {
        val before = map.size
        val iter = map.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if (nowMs - entry.value.lastSeenMs > HOST_STALE_MS) {
                iter.remove()
            }
        }
        if (map.size != before) {
            emitSorted(map)
        }
    }

    private fun emitSorted(map: Map<String, DiscoveredHost>) {
        _hosts.value = map.values.sortedWith(compareBy<DiscoveredHost> { it.name }.thenBy { it.ip })
    }

    companion object {
        private const val PROBE_INTERVAL_MS = 1200L
        private const val HOST_STALE_MS = 4800L

        fun parseDiscoveryJson(senderIp: String, jsonText: String, seenAtMs: Long): DiscoveredHost? {
            if (!jsonText.startsWith("{")) return null
            return runCatching {
                val obj = JSONObject(jsonText)
                val protocol = obj.optInt("protocol", 1)
                if (protocol != PhonePadProtocol.VERSION.toInt()) return null
                val name = obj.optString("name", senderIp).ifBlank { senderIp }
                val udpPort = obj.optInt("udp_port", PhonePadProtocol.DEFAULT_GAMEPAD_PORT)
                    .coerceIn(1, 65535)
                val httpPort = obj.optInt("http_port", PhonePadProtocol.DEFAULT_HTTP_PORT)
                    .coerceIn(1, 65535)
                val slotsUsed = obj.optInt("slots_used", 0).coerceAtLeast(0)
                val slotsMax = obj.optInt("slots_max", 4).coerceAtLeast(1)
                DiscoveredHost(
                    ip = senderIp,
                    name = name,
                    udpPort = udpPort,
                    httpPort = httpPort,
                    slotsUsed = slotsUsed,
                    slotsMax = slotsMax,
                    protocol = protocol,
                    lastSeenMs = seenAtMs,
                )
            }.getOrNull()
        }
    }
}
