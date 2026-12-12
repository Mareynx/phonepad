package com.phonepad.ds4.layout

import com.phonepad.ds4.protocol.PhonePadProtocol
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class LayoutFetchResult(
    val rev: Int,
    val layout: SyncedLayoutSpec,
    val rawJson: String,
)

/**
 * Lightweight zero-dependency HTTP client that fetches the active PC Hub custom layout
 * (`GET http://<host>:<httpPort>/api/layouts/active?slot=<slotIndex>`) on a background thread.
 */
class LayoutSyncClient(
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
) {
    fun fetchActiveLayout(
        host: String,
        httpPort: Int = PhonePadProtocol.DEFAULT_HTTP_PORT,
        slotIndex: Int? = null,
    ): LayoutFetchResult? {
        val cleanHost = host.trim()
        if (cleanHost.isEmpty()) return null
        val safePort = httpPort.coerceIn(1, 65535)
        val slotQuery = if (slotIndex != null && slotIndex in 0..7) "?slot=$slotIndex" else ""
        val urlStr = "http://$cleanHost:$safePort/api/layouts/active$slotQuery"

        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                useCaches = false
                doInput = true
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Connection", "close")
            }

            val code = conn.responseCode
            if (code !in 200..299) return null

            val body = conn.inputStream.use { stream ->
                val out = ByteArrayOutputStream(4096)
                val chunk = ByteArray(4096)
                var total = 0
                while (true) {
                    val read = stream.read(chunk)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_RESPONSE_BYTES) return null
                    out.write(chunk, 0, read)
                }
                out.toString(Charsets.UTF_8.name())
            }

            val parsed = parseActiveLayoutResponse(body) ?: return null
            LayoutFetchResult(
                rev = parsed.first,
                layout = parsed.second,
                rawJson = body,
            )
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    companion object {
        const val DEFAULT_CONNECT_TIMEOUT_MS = 2000
        const val DEFAULT_READ_TIMEOUT_MS = 2500
        private const val MAX_RESPONSE_BYTES = 512 * 1024 // 512 KB guard
    }
}
