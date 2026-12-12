package com.phonepad.ds4.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

/**
 * Binary UDP Wire Protocol v1 — exact byte-for-byte parity with PROTOCOL_CONTRACT.md.
 * All multi-byte fields are Little-Endian.
 */
object PhonePadProtocol {
    const val DEFAULT_GAMEPAD_PORT = 42420
    const val DEFAULT_DISCOVERY_PORT = 42421
    const val DEFAULT_HTTP_PORT = 8080

    const val MAGIC_0: Byte = 0x50 // 'P'
    const val MAGIC_1: Byte = 0x50 // 'P'
    const val VERSION: Byte = 1

    const val MSG_INPUT: Byte = 0x01
    const val MSG_PING: Byte = 0x02
    const val MSG_HELLO: Byte = 0x03
    const val MSG_BYE: Byte = 0x04
    const val MSG_FEEDBACK: Byte = 0x10

    const val INPUT_PACKET_SIZE = 48
    const val PING_PACKET_SIZE = 16
    const val BYE_PACKET_SIZE = 8
    const val FEEDBACK_PACKET_SIZE = 20
    const val MAX_DEVICE_NAME_BYTES = 64

    val DISCOVERY_PROBE_BYTES: ByteArray = "PP?1".toByteArray(Charsets.US_ASCII)

    // Touchpad coordinate ranges (DS4 standard)
    const val TOUCHPAD_MAX_X = 1919
    const val TOUCHPAD_MAX_Y = 942
    const val TOUCH_ID_MASK = 0x7F

    // Touch flags (byte 37)
    const val TOUCH_FLAG_F1_ACTIVE = 0x01
    const val TOUCH_FLAG_F2_ACTIVE = 0x02

    // DS4 D-Pad Hat values (bits 0..3 of wButtons)
    const val DPAD_N = 0
    const val DPAD_NE = 1
    const val DPAD_E = 2
    const val DPAD_SE = 3
    const val DPAD_S = 4
    const val DPAD_SW = 5
    const val DPAD_W = 6
    const val DPAD_NW = 7
    const val DPAD_NONE = 8
    const val DPAD_MASK = 0x000F

    // DS4 Button Bitmasks (bytes 16..17 u16 wButtons)
    const val BTN_SQUARE = 1 shl 4       // 0x0010
    const val BTN_CROSS = 1 shl 5        // 0x0020
    const val BTN_CIRCLE = 1 shl 6       // 0x0040
    const val BTN_TRIANGLE = 1 shl 7     // 0x0080
    const val BTN_L1 = 1 shl 8           // 0x0100
    const val BTN_R1 = 1 shl 9           // 0x0200
    const val BTN_L2_DIGITAL = 1 shl 10  // 0x0400
    const val BTN_R2_DIGITAL = 1 shl 11  // 0x0800
    const val BTN_SHARE = 1 shl 12       // 0x1000
    const val BTN_OPTIONS = 1 shl 13     // 0x2000
    const val BTN_L3 = 1 shl 14          // 0x4000
    const val BTN_R3 = 1 shl 15          // 0x8000

    // Special byte (byte 18)
    const val SPECIAL_PS = 0x01
    const val SPECIAL_TOUCHPAD = 0x02

    // Feedback flags (byte 10 of MSG_FEEDBACK)
    const val FEEDBACK_FLAG_PING_REPLY = 0x01
    const val FEEDBACK_FLAG_KICKED = 0x02
    const val FEEDBACK_FLAG_SLOTS_FULL = 0x04

    const val SLOT_REJECTED = 255

    /**
     * Mutable input state snapshot passed into zero-GC packet encoder.
     */
    data class InputState(
        var dpad: Int = DPAD_NONE,
        var buttonMask: Int = 0, // bits 4..15 only (combined with dpad into u16)
        var special: Int = 0,
        var lx: Int = 128,
        var ly: Int = 128,
        var rx: Int = 128,
        var ry: Int = 128,
        var l2: Int = 0,
        var r2: Int = 0,
        var gyroX: Short = 0,
        var gyroY: Short = 0,
        var gyroZ: Short = 0,
        var accelX: Short = 0,
        var accelY: Short = 0,
        var accelZ: Short = 8192,
        var f1Active: Boolean = false,
        var f1Id: Int = 0,
        var f1X: Int = 0,
        var f1Y: Int = 0,
        var f2Active: Boolean = false,
        var f2Id: Int = 0,
        var f2X: Int = 0,
        var f2Y: Int = 0,
    ) {
        fun reset() {
            dpad = DPAD_NONE
            buttonMask = 0
            special = 0
            lx = 128
            ly = 128
            rx = 128
            ry = 128
            l2 = 0
            r2 = 0
            gyroX = 0
            gyroY = 0
            gyroZ = 0
            accelX = 0
            accelY = 0
            accelZ = 8192
            f1Active = false
            f1Id = 0
            f1X = 0
            f1Y = 0
            f2Active = false
            f2Id = 0
            f2X = 0
            f2Y = 0
        }

        fun combinedButtons(): Int {
            val hat = dpad.coerceIn(0, DPAD_NONE) and DPAD_MASK
            return (buttonMask and 0xFFF0) or hat
        }
    }

    data class FeedbackPacket(
        val slotIndex: Int,
        val largeMotor: Int,
        val smallMotor: Int,
        val ledR: Int,
        val ledG: Int,
        val ledB: Int,
        val flags: Int,
        val layoutRev: Int = 0,
        val echoTimeUs: Long,
        val serverSeq: Long,
    ) {
        val isPingReply: Boolean get() = (flags and FEEDBACK_FLAG_PING_REPLY) != 0
        val isKicked: Boolean get() = (flags and FEEDBACK_FLAG_KICKED) != 0
        val isSlotsFull: Boolean get() = (flags and FEEDBACK_FLAG_SLOTS_FULL) != 0
    }

    data class ParsedEndpoint(
        val host: String,
        val port: Int = DEFAULT_GAMEPAD_PORT,
    )

    /**
     * Allocate a reusable little-endian ByteBuffer for zero-GC MSG_INPUT encoding.
     */
    fun allocateInputBuffer(): ByteBuffer =
        ByteBuffer.allocate(INPUT_PACKET_SIZE).order(ByteOrder.LITTLE_ENDIAN)

    /**
     * Encodes MSG_INPUT (exact 48 bytes) into a pre-allocated little-endian ByteBuffer.
     * Performs ZERO heap allocations.
     */
    fun encodeInput(
        buffer: ByteBuffer,
        clientId: Int,
        seq: Int,
        timestampUs: Int,
        state: InputState,
    ): ByteBuffer {
        buffer.order(ByteOrder.LITTLE_ENDIAN)
        buffer.clear()

        // 0..1 magic
        buffer.put(MAGIC_0)
        buffer.put(MAGIC_1)
        // 2 msg_type
        buffer.put(MSG_INPUT)
        // 3 version
        buffer.put(VERSION)
        // 4..7 client_id (u32)
        buffer.putInt(clientId)
        // 8..11 seq (u32)
        buffer.putInt(seq)
        // 12..15 timestamp_us (u32)
        buffer.putInt(timestampUs)
        // 16..17 buttons (u16)
        buffer.putShort(state.combinedButtons().toShort())
        // 18 special (u8)
        buffer.put((state.special and 0xFF).toByte())
        // 19..22 lx, ly, rx, ry (u8 x 4)
        buffer.put(state.lx.coerceIn(0, 255).toByte())
        buffer.put(state.ly.coerceIn(0, 255).toByte())
        buffer.put(state.rx.coerceIn(0, 255).toByte())
        buffer.put(state.ry.coerceIn(0, 255).toByte())
        // 23..24 l2, r2 (u8 x 2)
        buffer.put(state.l2.coerceIn(0, 255).toByte())
        buffer.put(state.r2.coerceIn(0, 255).toByte())
        // 25..30 gyro_x, gyro_y, gyro_z (i16 x 3)
        buffer.putShort(state.gyroX)
        buffer.putShort(state.gyroY)
        buffer.putShort(state.gyroZ)
        // 31..36 accel_x, accel_y, accel_z (i16 x 3)
        buffer.putShort(state.accelX)
        buffer.putShort(state.accelY)
        buffer.putShort(state.accelZ)
        // 37 touch_flags (u8)
        val touchFlags = (if (state.f1Active) TOUCH_FLAG_F1_ACTIVE else 0) or
            (if (state.f2Active) TOUCH_FLAG_F2_ACTIVE else 0)
        buffer.put(touchFlags.toByte())
        // 38 f1_id (u8, 0..127)
        buffer.put((state.f1Id and TOUCH_ID_MASK).toByte())
        // 39..40 f1_x (u16, 0..1919)
        buffer.putShort(state.f1X.coerceIn(0, TOUCHPAD_MAX_X).toShort())
        // 41..42 f1_y (u16, 0..942)
        buffer.putShort(state.f1Y.coerceIn(0, TOUCHPAD_MAX_Y).toShort())
        // 43 f2_id (u8, 0..127)
        buffer.put((state.f2Id and TOUCH_ID_MASK).toByte())
        // 44..45 f2_x (u16, 0..1919)
        buffer.putShort(state.f2X.coerceIn(0, TOUCHPAD_MAX_X).toShort())
        // 46..47 f2_y (u16, 0..942)
        buffer.putShort(state.f2Y.coerceIn(0, TOUCHPAD_MAX_Y).toShort())

        buffer.flip()
        return buffer
    }

    /**
     * Encodes MSG_PING (exact 16 bytes): <2sBBIII
     */
    fun encodePing(
        buffer: ByteBuffer,
        clientId: Int,
        seq: Int,
        clientTimeUs: Int,
    ): ByteBuffer {
        buffer.order(ByteOrder.LITTLE_ENDIAN)
        buffer.clear()
        buffer.put(MAGIC_0)
        buffer.put(MAGIC_1)
        buffer.put(MSG_PING)
        buffer.put(VERSION)
        buffer.putInt(clientId)
        buffer.putInt(seq)
        buffer.putInt(clientTimeUs)
        buffer.flip()
        return buffer
    }

    /**
     * Encodes MSG_HELLO (10 + name_len bytes): <2sBBIBB + utf8_name
     */
    fun encodeHello(
        clientId: Int,
        batteryPct: Int,
        deviceName: String,
    ): ByteArray {
        val rawUtf8 = deviceName.toByteArray(Charsets.UTF_8)
        val safeLen = min(rawUtf8.size, MAX_DEVICE_NAME_BYTES)
        val clampedBattery = if (batteryPct in 0..100) batteryPct else 255
        val buf = ByteBuffer.allocate(10 + safeLen).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(MAGIC_0)
        buf.put(MAGIC_1)
        buf.put(MSG_HELLO)
        buf.put(VERSION)
        buf.putInt(clientId)
        buf.put(clampedBattery.toByte())
        buf.put(safeLen.toByte())
        if (safeLen > 0) {
            buf.put(rawUtf8, 0, safeLen)
        }
        return buf.array()
    }

    /**
     * Encodes MSG_BYE (exact 8 bytes): <2sBBI
     */
    fun encodeBye(clientId: Int): ByteArray {
        val buf = ByteBuffer.allocate(BYE_PACKET_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(MAGIC_0)
        buf.put(MAGIC_1)
        buf.put(MSG_BYE)
        buf.put(VERSION)
        buf.putInt(clientId)
        return buf.array()
    }

    /**
     * Decodes MSG_FEEDBACK (exact 20 bytes): <2sBBBBBBBBBBII
     * Returns null if packet is malformed or wrong type/version.
     */
    fun decodeFeedback(data: ByteArray, length: Int = data.size): FeedbackPacket? {
        if (length < FEEDBACK_PACKET_SIZE || data.size < FEEDBACK_PACKET_SIZE) return null
        if (data[0] != MAGIC_0 || data[1] != MAGIC_1) return null
        if (data[2] != MSG_FEEDBACK || data[3] != VERSION) return null

        val buf = ByteBuffer.wrap(data, 0, FEEDBACK_PACKET_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        val slotIndex = buf.get(4).toInt() and 0xFF
        val largeMotor = buf.get(5).toInt() and 0xFF
        val smallMotor = buf.get(6).toInt() and 0xFF
        val ledR = buf.get(7).toInt() and 0xFF
        val ledG = buf.get(8).toInt() and 0xFF
        val ledB = buf.get(9).toInt() and 0xFF
        val flags = buf.get(10).toInt() and 0xFF
        val layoutRev = buf.get(11).toInt() and 0xFF
        val echoTimeUs = buf.getInt(12).toLong() and 0xFFFFFFFFL
        val serverSeq = buf.getInt(16).toLong() and 0xFFFFFFFFL

        return FeedbackPacket(
            slotIndex = slotIndex,
            largeMotor = largeMotor,
            smallMotor = smallMotor,
            ledR = ledR,
            ledG = ledG,
            ledB = ledB,
            flags = flags,
            layoutRev = layoutRev,
            echoTimeUs = echoTimeUs,
            serverSeq = serverSeq,
        )
    }

    /**
     * Parses pairing URIs such as:
     * - `phonepad://192.168.1.50:42420`
     * - `phonepad://192.168.1.50`
     * - `192.168.1.50:42420`
     * - `192.168.1.50`
     */
    fun parsePairingUri(raw: String): ParsedEndpoint? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null

        var body = trimmed
        if (body.startsWith("phonepad://", ignoreCase = true)) {
            body = body.substring("phonepad://".length)
        } else if (body.contains("://")) {
            // Reject unrelated schemes (e.g. http:// APK download QR)
            return null
        }

        // Strip trailing path/query if present
        val slashIdx = body.indexOf('/')
        if (slashIdx >= 0) {
            body = body.substring(0, slashIdx)
        }
        val queryIdx = body.indexOf('?')
        if (queryIdx >= 0) {
            body = body.substring(0, queryIdx)
        }
        body = body.trim()
        if (body.isEmpty()) return null

        val colonIdx = body.lastIndexOf(':')
        return if (colonIdx > 0) {
            val host = body.substring(0, colonIdx).trim()
            val portStr = body.substring(colonIdx + 1).trim()
            val port = portStr.toIntOrNull() ?: return null
            if (host.isEmpty() || port !in 1..65535) return null
            if (!isValidHostToken(host)) return null
            ParsedEndpoint(host = host, port = port)
        } else {
            if (!isValidHostToken(body)) return null
            ParsedEndpoint(host = body, port = DEFAULT_GAMEPAD_PORT)
        }
    }

    private fun isValidHostToken(host: String): Boolean {
        if (host.length > 253 || host.any { it.isWhitespace() }) return false
        return host.all { it.isLetterOrDigit() || it == '.' || it == '-' }
    }

    /**
     * Computes unsigned 32-bit microsecond delta `(nowUs - echoTimeUs) & 0xFFFFFFFF` in milliseconds.
     */
    fun computeRttMs(nowUs32: Long, echoTimeUs32: Long): Float? {
        val deltaUs = (nowUs32 - echoTimeUs32) and 0xFFFFFFFFL
        // Reject impossible/stale echoes (> 5 seconds)
        if (deltaUs > 5_000_000L) return null
        return deltaUs / 1000f
    }
}
