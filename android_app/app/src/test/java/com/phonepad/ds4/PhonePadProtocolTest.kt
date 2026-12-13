package com.phonepad.ds4

import com.phonepad.ds4.layout.SyncedLayoutSpec
import com.phonepad.ds4.layout.parseActiveLayoutResponse
import com.phonepad.ds4.protocol.PhonePadProtocol
import com.phonepad.ds4.sensors.ImuMath
import com.phonepad.ds4.sensors.VirtualGyroSynthesizer
import com.phonepad.ds4.sensors.ZuptDriftTracker
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs

class PhonePadProtocolTest {

    @Test
    fun encodeInput_matchesExact48ByteLittleEndianContract() {
        val buf = PhonePadProtocol.allocateInputBuffer()
        val state = PhonePadProtocol.InputState(
            dpad = PhonePadProtocol.DPAD_NE, // 1
            buttonMask = PhonePadProtocol.BTN_CROSS or PhonePadProtocol.BTN_R1 or PhonePadProtocol.BTN_L2_DIGITAL,
            special = PhonePadProtocol.SPECIAL_PS or PhonePadProtocol.SPECIAL_TOUCHPAD, // 0x03
            lx = 10,
            ly = 240,
            rx = 128,
            ry = 0,
            l2 = 199,
            r2 = 255,
            gyroX = -1600,
            gyroY = 3200,
            gyroZ = -480,
            accelX = 1024,
            accelY = -2048,
            accelZ = 8192,
            f1Active = true,
            f1Id = 42,
            f1X = 1919,
            f1Y = 942,
            f2Active = true,
            f2Id = 77,
            f2X = 300,
            f2Y = 120,
        )

        PhonePadProtocol.encodeInput(
            buffer = buf,
            clientId = 0x11223344,
            seq = 0x00000102,
            timestampUs = 0xAABBCCDD.toInt(),
            state = state,
        )

        assertEquals(48, buf.limit())
        val bytes = buf.array()
        assertEquals(48, bytes.size)

        // Verify raw byte offsets directly against PROTOCOL_CONTRACT.md
        // 0..1 magic "PP"
        assertEquals(0x50.toByte(), bytes[0])
        assertEquals(0x50.toByte(), bytes[1])
        // 2 msg_type = 0x01
        assertEquals(0x01.toByte(), bytes[2])
        // 3 version = 1
        assertEquals(0x01.toByte(), bytes[3])

        val reader = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        // 4..7 client_id
        assertEquals(0x11223344, reader.getInt(4))
        // 8..11 seq
        assertEquals(0x00000102, reader.getInt(8))
        // 12..15 timestamp_us
        assertEquals(0xAABBCCDD.toInt(), reader.getInt(12))
        // 16..17 buttons (u16)
        val expectedButtons =
            PhonePadProtocol.DPAD_NE or
                PhonePadProtocol.BTN_CROSS or
                PhonePadProtocol.BTN_R1 or
                PhonePadProtocol.BTN_L2_DIGITAL
        assertEquals(expectedButtons, reader.getShort(16).toInt() and 0xFFFF)
        // 18 special
        assertEquals(0x03, reader.get(18).toInt() and 0xFF)
        // 19..22 lx, ly, rx, ry
        assertEquals(10, reader.get(19).toInt() and 0xFF)
        assertEquals(240, reader.get(20).toInt() and 0xFF)
        assertEquals(128, reader.get(21).toInt() and 0xFF)
        assertEquals(0, reader.get(22).toInt() and 0xFF)
        // 23..24 l2, r2
        assertEquals(199, reader.get(23).toInt() and 0xFF)
        assertEquals(255, reader.get(24).toInt() and 0xFF)
        // 25..30 gyro_x, gyro_y, gyro_z (i16 x 3)
        assertEquals((-1600).toShort(), reader.getShort(25))
        assertEquals(3200.toShort(), reader.getShort(27))
        assertEquals((-480).toShort(), reader.getShort(29))
        // 31..36 accel_x, accel_y, accel_z (i16 x 3)
        assertEquals(1024.toShort(), reader.getShort(31))
        assertEquals((-2048).toShort(), reader.getShort(33))
        assertEquals(8192.toShort(), reader.getShort(35))
        // 37 touch_flags (both fingers active = 0x03)
        assertEquals(0x03, reader.get(37).toInt() and 0xFF)
        // 38..42 f1_id, f1_x, f1_y
        assertEquals(42, reader.get(38).toInt() and 0xFF)
        assertEquals(1919, reader.getShort(39).toInt() and 0xFFFF)
        assertEquals(942, reader.getShort(41).toInt() and 0xFFFF)
        // 43..47 f2_id, f2_x, f2_y
        assertEquals(77, reader.get(43).toInt() and 0xFF)
        assertEquals(300, reader.getShort(44).toInt() and 0xFFFF)
        assertEquals(120, reader.getShort(46).toInt() and 0xFFFF)
    }

    @Test
    fun encodePingHelloBye_matchExactWireFormat() {
        // MSG_PING (16 bytes)
        val pingBuf = ByteBuffer.allocate(PhonePadProtocol.PING_PACKET_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        PhonePadProtocol.encodePing(pingBuf, clientId = 42, seq = 99, clientTimeUs = 1234567)
        assertEquals(16, pingBuf.limit())
        assertEquals(PhonePadProtocol.MSG_PING, pingBuf.get(2))
        assertEquals(42, pingBuf.getInt(4))
        assertEquals(99, pingBuf.getInt(8))
        assertEquals(1234567, pingBuf.getInt(12))

        // MSG_HELLO (10 + name_len bytes)
        val hello = PhonePadProtocol.encodeHello(clientId = 777, batteryPct = 84, deviceName = "Pixel 9 Pro")
        assertEquals(10 + "Pixel 9 Pro".length, hello.size)
        val helloBuf = ByteBuffer.wrap(hello).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(PhonePadProtocol.MSG_HELLO, helloBuf.get(2))
        assertEquals(777, helloBuf.getInt(4))
        assertEquals(84, helloBuf.get(8).toInt() and 0xFF)
        assertEquals(11, helloBuf.get(9).toInt() and 0xFF)
        assertEquals("Pixel 9 Pro", String(hello, 10, 11, Charsets.UTF_8))

        // MSG_HELLO clamps long names to 64 bytes and out-of-range battery to 255
        val longNameHello = PhonePadProtocol.encodeHello(1, batteryPct = -1, deviceName = "A".repeat(100))
        assertEquals(10 + 64, longNameHello.size)
        assertEquals(255, longNameHello[8].toInt() and 0xFF)
        assertEquals(64, longNameHello[9].toInt() and 0xFF)

        // MSG_BYE (8 bytes)
        val bye = PhonePadProtocol.encodeBye(0x0BADF00D)
        assertEquals(8, bye.size)
        val byeBuf = ByteBuffer.wrap(bye).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(PhonePadProtocol.MSG_BYE, byeBuf.get(2))
        assertEquals(0x0BADF00D, byeBuf.getInt(4))
    }

    @Test
    fun decodeFeedback_parsesAll20BytesAndFlags() {
        val raw = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN).apply {
            put(PhonePadProtocol.MAGIC_0)
            put(PhonePadProtocol.MAGIC_1)
            put(PhonePadProtocol.MSG_FEEDBACK)
            put(PhonePadProtocol.VERSION)
            put(2.toByte()) // slot_index = 2 (P3)
            put(200.toByte()) // large_motor
            put(140.toByte()) // small_motor
            put(16.toByte()) // led_r
            put(185.toByte()) // led_g
            put(129.toByte()) // led_b
            put((PhonePadProtocol.FEEDBACK_FLAG_PING_REPLY or PhonePadProtocol.FEEDBACK_FLAG_KICKED).toByte())
            put(0.toByte()) // reserved
            putInt(0xF0001234.toInt()) // unsigned echo_time_us
            putInt(555) // server_seq
        }.array()

        val fb = PhonePadProtocol.decodeFeedback(raw)
        assertNotNull(fb)
        fb!!
        assertEquals(2, fb.slotIndex)
        assertEquals(200, fb.largeMotor)
        assertEquals(140, fb.smallMotor)
        assertEquals(16, fb.ledR)
        assertEquals(185, fb.ledG)
        assertEquals(129, fb.ledB)
        assertTrue(fb.isPingReply)
        assertTrue(fb.isKicked)
        assertFalse(fb.isSlotsFull)
        assertEquals(0xF0001234L, fb.echoTimeUs)
        assertEquals(555L, fb.serverSeq)

        // Invalid packets return null
        assertNull(PhonePadProtocol.decodeFeedback(ByteArray(19)))
        val badMagic = raw.copyOf().apply { this[0] = 'X'.code.toByte() }
        assertNull(PhonePadProtocol.decodeFeedback(badMagic))
    }

    @Test
    fun computeRttMs_handlesUnsigned32BitWraparound() {
        val echo = 0xFFFFFC18L // 1000 us before 2^32 wrap
        val now = 0x000005DCL  // 1500 us after wrap -> total delta = 2500 us = 2.5 ms
        val rtt = PhonePadProtocol.computeRttMs(now, echo)
        assertNotNull(rtt)
        assertEquals(2.5f, rtt!!, 0.01f)
    }

    @Test
    fun parsePairingUri_handlesAllValidFormatsAndRejectsInvalid() {
        assertEquals(
            PhonePadProtocol.ParsedEndpoint("192.168.1.50", 42420),
            PhonePadProtocol.parsePairingUri("phonepad://192.168.1.50:42420"),
        )
        assertEquals(
            PhonePadProtocol.ParsedEndpoint("192.168.1.50", 42420),
            PhonePadProtocol.parsePairingUri("phonepad://192.168.1.50"),
        )
        assertEquals(
            PhonePadProtocol.ParsedEndpoint("10.0.0.12", 42425),
            PhonePadProtocol.parsePairingUri("  10.0.0.12:42425  "),
        )
        assertEquals(
            PhonePadProtocol.ParsedEndpoint("desktop-gaming.local", 42420),
            PhonePadProtocol.parsePairingUri("desktop-gaming.local"),
        )
        assertNull(PhonePadProtocol.parsePairingUri("http://192.168.1.50:8080/download/phonepad.apk"))
        assertNull(PhonePadProtocol.parsePairingUri("192.168.1.50:99999"))
        assertNull(PhonePadProtocol.parsePairingUri(""))
    }

    @Test
    fun imuMath_remapsLandscapeAxesAndScalesToDs4() {
        // ROTATION_90: (x, y, z) -> (-y, +x, +z)
        assertArrayEquals(
            floatArrayOf(-2f, 1f, 3f),
            ImuMath.remapToDs4Landscape(1f, 2f, 3f, ImuMath.ROTATION_90),
            1e-5f,
        )
        // ROTATION_270: (x, y, z) -> (+y, -x, +z)
        assertArrayEquals(
            floatArrayOf(2f, -1f, 3f),
            ImuMath.remapToDs4Landscape(1f, 2f, 3f, ImuMath.ROTATION_270),
            1e-5f,
        )

        // Gyro scaling: 1 deg/s = (PI/180) rad/s -> 16 DS4 counts
        val oneDegPerSecRad = (PI / 180.0).toFloat()
        assertEquals(16.toShort(), ImuMath.scaleGyroToDs4(oneDegPerSecRad))
        assertEquals((-160).toShort(), ImuMath.scaleGyroToDs4(-10f * oneDegPerSecRad))
        // Saturation clamping
        assertEquals(Short.MAX_VALUE, ImuMath.scaleGyroToDs4(1000f))
        assertEquals(Short.MIN_VALUE, ImuMath.scaleGyroToDs4(-1000f))

        // Accel scaling: 1g (9.80665 m/s^2) -> 8192 DS4 counts
        assertEquals(8192.toShort(), ImuMath.scaleAccelToDs4(9.80665f))
        assertEquals((-8192).toShort(), ImuMath.scaleAccelToDs4(-9.80665f))

        // Tilt steering: upright = 0, clockwise right tilt (accelX < 0) = positive LX offset
        assertEquals(0, ImuMath.computeTiltSteerOffset(0f, 9.80665f, 0f, 1.0f, false))
        val rightSteer = ImuMath.computeTiltSteerOffset(-6.93f, 6.93f, 0f, 1.0f, false)
        assertTrue("Expected strong positive steer right, got $rightSteer", rightSteer > 100)
        val invertedSteer = ImuMath.computeTiltSteerOffset(-6.93f, 6.93f, 0f, 1.0f, true)
        assertTrue("Expected inverted negative steer, got $invertedSteer", invertedSteer < -100)

        // Gyro aim: turning right (negative gyroY) -> positive RX; pitching up (positive gyroX) -> negative RY
        val (dx, dy) = ImuMath.computeGyroAimOffsets(
            gyroXRad = 1.5f,
            gyroYRad = -1.5f,
            sensitivity = 1.0f,
            invertX = false,
            invertY = false,
        )
        assertTrue("Expected positive RX for right yaw, got $dx", dx > 50)
        assertTrue("Expected negative RY for upward pitch, got $dy", dy < -50)
        assertEquals(128, ImuMath.blendStickByte(128, 0))
        assertTrue(abs(dx) in 60..66)
    }

    @Test
    fun imuMath_remapsPortraitWiiToDs4Properly() {
        // Holding phone flat in portrait pointing at TV: Android accel = (0, 0, +9.80665)
        // Maps to DS4 flat-on-table: (0, +9.80665, 0) -> wAccelY = +8192
        val flatAccel = ImuMath.remapPortraitWiiToDs4(0f, 0f, ImuMath.GRAVITY_MS2)
        assertArrayEquals(floatArrayOf(0f, ImuMath.GRAVITY_MS2, 0f), flatAccel, 1e-5f)
        assertEquals(8192.toShort(), ImuMath.scaleAccelToDs4(flatAccel[1]))

        // Pointing nose UP (+gx), Yawing LEFT (+gz), Rolling LEFT (-gy) -> (+X, +Y, +Z) in DS4 HID
        val motion = ImuMath.remapPortraitWiiToDs4(1.2f, -0.5f, 0.8f)
        assertArrayEquals(floatArrayOf(1.2f, 0.8f, 0.5f), motion, 1e-5f)
    }

    @Test
    fun antiDrift_trimmedMeanRejectsOutliersAndSoftDeadbandSquelchesNoise() {
        val samples = FloatArray(100) { 0.015f }
        // Inject severe vibration spikes at ends (should be dropped by 20% trimmed mean)
        samples[0] = 5.0f
        samples[1] = -4.5f
        samples[98] = 3.2f
        samples[99] = -2.8f

        val (mean, std) = ImuMath.computeTrimmedMeanAndStd(samples, samples.size)
        assertEquals(0.015f, mean, 1e-4f)
        assertTrue("Expected near-zero std after outlier trim, got $std", std < 0.001f)

        // Soft deadband squelches micro-noise to exact 0, passes real movement 1:1
        assertEquals(0f, ImuMath.applySoftDeadband(0.005f, 0.008f), 1e-6f)
        assertEquals(0f, ImuMath.applySoftDeadband(-0.007f, 0.008f), 1e-6f)
        assertEquals(0.50f, ImuMath.applySoftDeadband(0.50f, 0.008f), 1e-6f)
        assertEquals(-0.50f, ImuMath.applySoftDeadband(-0.50f, 0.008f), 1e-6f)
    }

    @Test
    fun zuptDriftTracker_cancelsThermalDriftWhenStillAndFreezesOnMotion() {
        val tracker = ZuptDriftTracker(requiredStillSamples = 20, alpha = 0.05f)
        val bias = floatArrayOf(0f, 0f, 0f)
        val thermalDriftX = 0.018f
        val thermalDriftZ = -0.012f

        // Hold stationary for 120 samples -> ZUPT locks and pulls bias toward thermal drift
        repeat(120) {
            tracker.update(
                rawGx = thermalDriftX,
                rawGy = 0f,
                rawGz = thermalDriftZ,
                ax = 0f,
                ay = 0f,
                az = ImuMath.GRAVITY_MS2,
                bias = bias,
            )
        }
        assertTrue("Expected ZUPT still lock", tracker.isLockedStill)
        assertEquals(thermalDriftX, bias[0], 0.002f)
        assertEquals(thermalDriftZ, bias[2], 0.002f)

        // Sudden Wii swing -> immediately unlocks without corrupting bias
        val biasBeforeSwing = bias[0]
        val lockedDuringSwing = tracker.update(
            rawGx = 2.5f,
            rawGy = 0.1f,
            rawGz = -1.2f,
            ax = 4.0f,
            ay = 0f,
            az = ImuMath.GRAVITY_MS2,
            bias = bias,
        )
        assertEquals(false, lockedDuringSwing)
        assertEquals(false, tracker.isLockedStill)
        assertEquals(biasBeforeSwing, bias[0], 1e-6f)
    }

    @Test
    fun decodeFeedback_decodesLayoutRevByte11FullUnsignedRange() {
        for (expectedRev in intArrayOf(0, 1, 42, 127, 128, 255)) {
            val raw = ByteBuffer.allocate(PhonePadProtocol.FEEDBACK_PACKET_SIZE)
                .order(ByteOrder.LITTLE_ENDIAN)
                .apply {
                    put(PhonePadProtocol.MAGIC_0)
                    put(PhonePadProtocol.MAGIC_1)
                    put(PhonePadProtocol.MSG_FEEDBACK)
                    put(PhonePadProtocol.VERSION)
                    put(1.toByte()) // slot_index
                    put(120.toByte()) // large_motor
                    put(80.toByte()) // small_motor
                    put(239.toByte()) // led_r
                    put(68.toByte()) // led_g
                    put(68.toByte()) // led_b
                    put(PhonePadProtocol.FEEDBACK_FLAG_PING_REPLY.toByte())
                    put(expectedRev.toByte()) // byte 11 = layout_rev (u8)
                    putInt(987654) // echo_time_us
                    putInt(77) // server_seq
                }.array()

            val fb = PhonePadProtocol.decodeFeedback(raw)
            assertNotNull(fb)
            fb!!
            assertEquals(1, fb.slotIndex)
            assertEquals(expectedRev, fb.layoutRev)
            assertTrue(fb.isPingReply)
            assertEquals(987654L, fb.echoTimeUs)
            assertEquals(77L, fb.serverSeq)
        }
    }

    @Test
    fun parseActiveLayoutResponse_parsesAllControlTypesAndMetadata() {
        val json = """
            {
              "rev": 19,
              "layout": {
                "id": "wii_dolphin",
                "name": "Wii Remote + Nunchuk",
                "orientation": "portrait",
                "imu_profile": "wii_portrait",
                "description": "Portrait Wii Remote mapped to DS4",
                "controls": [
                  {
                    "id": "dpad",
                    "type": "dpad",
                    "binding": "dpad",
                    "label": "D-PAD",
                    "glyph": "none",
                    "x": 0.5,
                    "y": 0.18,
                    "size": 0.28,
                    "height": 0.28,
                    "shape": "cross",
                    "accent": "default"
                  },
                  {
                    "id": "btn_a",
                    "type": "button",
                    "binding": "cross",
                    "label": "A",
                    "glyph": "cross",
                    "x": 0.5,
                    "y": 0.38,
                    "size": 0.22,
                    "height": 0.22,
                    "shape": "circle",
                    "accent": "cobalt"
                  },
                  {
                    "id": "btn_home",
                    "type": "button",
                    "binding": "ps",
                    "label": "HOME",
                    "glyph": "home",
                    "x": 0.5,
                    "y": 0.54,
                    "size": 0.14,
                    "height": 0.08,
                    "shape": "pill",
                    "accent": "mint"
                  },
                  {
                    "id": "trig_r2",
                    "type": "trigger",
                    "binding": "r2",
                    "label": "B",
                    "glyph": "none",
                    "x": 0.86,
                    "y": 0.38,
                    "size": 0.16,
                    "height": 0.24,
                    "shape": "rect",
                    "accent": "vermilion"
                  },
                  {
                    "id": "stick_l",
                    "type": "stick",
                    "binding": "left_stick",
                    "label": "L",
                    "glyph": "none",
                    "x": 0.30,
                    "y": 0.80,
                    "size": 0.26,
                    "height": 0.26,
                    "shape": "circle",
                    "accent": "emerald"
                  },
                  {
                    "id": "pad",
                    "type": "touchpad",
                    "binding": "touchpad",
                    "label": "TOUCH",
                    "glyph": "none",
                    "x": 0.72,
                    "y": 0.80,
                    "size": 0.34,
                    "height": 0.18,
                    "shape": "rect",
                    "accent": "orchid"
                  }
                ]
              }
            }
        """.trimIndent()

        val parsed = parseActiveLayoutResponse(json)
        assertNotNull(parsed)
        val (rev, layout) = parsed!!
        assertEquals(19, rev)
        assertEquals("wii_dolphin", layout.id)
        assertEquals("Wii Remote + Nunchuk", layout.name)
        assertEquals(SyncedLayoutSpec.ORIENTATION_PORTRAIT, layout.orientation)
        assertEquals(SyncedLayoutSpec.IMU_WII_PORTRAIT, layout.imuProfile)
        assertTrue(layout.isPortrait)
        assertTrue(layout.isWiiImuProfile)
        assertEquals("Portrait Wii Remote mapped to DS4", layout.description)
        assertEquals(6, layout.controls.size)

        val dpad = layout.controls[0]
        assertEquals("dpad", dpad.type)
        assertEquals("cross", dpad.shape)
        assertEquals(0.5f, dpad.x, 1e-5f)
        assertEquals(0.28f, dpad.size, 1e-5f)

        val btnA = layout.controls[1]
        assertEquals("button", btnA.type)
        assertEquals("cross", btnA.binding)
        assertEquals("cross", btnA.glyph)
        assertEquals("cobalt", btnA.accent)

        val btnHome = layout.controls[2]
        assertEquals("ps", btnHome.binding)
        assertEquals("home", btnHome.glyph)
        assertEquals("pill", btnHome.shape)
        assertEquals("mint", btnHome.accent)

        val trig = layout.controls[3]
        assertEquals("trigger", trig.type)
        assertEquals("r2", trig.binding)
        assertEquals(0.16f, trig.size, 1e-5f)
        assertEquals(0.24f, trig.height, 1e-5f)

        val stick = layout.controls[4]
        assertEquals("stick", stick.type)
        assertEquals("left_stick", stick.binding)
        assertEquals("emerald", stick.accent)

        val pad = layout.controls[5]
        assertEquals("touchpad", pad.type)
        assertEquals("touchpad", pad.binding)
        assertEquals("orchid", pad.accent)
    }

    @Test
    fun parseActiveLayoutResponse_clampsValuesAndAppliesDefaults() {
        val json = """
            {
              "rev": 999,
              "layout": {
                "id": "",
                "name": null,
                "orientation": "upside_down",
                "imu_profile": "unknown_imu",
                "description": null,
                "controls": [
                  {
                    "id": "",
                    "type": "mystery_type",
                    "binding": "invalid_binding",
                    "glyph": "star",
                    "x": -0.5,
                    "y": 1.8,
                    "size": 0.001,
                    "height": 5.0,
                    "shape": "hexagon",
                    "accent": "neon_purple"
                  }
                ]
              }
            }
        """.trimIndent()

        val parsed = parseActiveLayoutResponse(json)
        assertNotNull(parsed)
        val (rev, layout) = parsed!!
        assertEquals(255, rev)
        assertEquals("custom", layout.id)
        assertEquals("custom", layout.name)
        assertEquals(SyncedLayoutSpec.ORIENTATION_LANDSCAPE, layout.orientation)
        assertEquals(SyncedLayoutSpec.IMU_DS4_LANDSCAPE, layout.imuProfile)
        assertFalse(layout.isPortrait)
        assertFalse(layout.isWiiImuProfile)
        assertEquals("", layout.description)
        assertEquals(1, layout.controls.size)

        val ctrl = layout.controls[0]
        assertEquals("ctrl_0", ctrl.id)
        assertEquals("button", ctrl.type)
        assertEquals("cross", ctrl.binding)
        assertEquals("none", ctrl.glyph)
        assertEquals(0f, ctrl.x, 1e-5f)
        assertEquals(1f, ctrl.y, 1e-5f)
        assertEquals(0.04f, ctrl.size, 1e-5f)
        assertEquals(1f, ctrl.height, 1e-5f)
        assertEquals("circle", ctrl.shape)
        assertEquals("default", ctrl.accent)
    }

    @Test
    fun parseActiveLayoutResponse_rejectsInvalidJson() {
        assertNull(parseActiveLayoutResponse(""))
        assertNull(parseActiveLayoutResponse("not json"))
        assertNull(parseActiveLayoutResponse("{}"))
        assertNull(parseActiveLayoutResponse("""{"rev": 2}"""))
        assertNull(parseActiveLayoutResponse("""{"rev": 2, "layout": {"id": "broken"}}"""))
        assertNull(parseActiveLayoutResponse("""{"rev": 2, "layout": "not_an_object"}"""))
    }

    @Test
    fun parseActiveLayoutResponse_parsesIndependentTriggerInvertAxisAndInvertFill() {
        val json = """
            {
              "rev": 7,
              "layout": {
                "id": "custom_triggers",
                "name": "Custom Triggers",
                "orientation": "landscape",
                "imu_profile": "ds4_landscape",
                "controls": [
                  {
                    "id": "l2",
                    "type": "trigger",
                    "binding": "l2",
                    "x": 0.1, "y": 0.2, "size": 0.14, "height": 0.3,
                    "invert_axis": true,
                    "invert_fill": false
                  },
                  {
                    "id": "r2",
                    "type": "trigger",
                    "binding": "r2",
                    "x": 0.9, "y": 0.2, "size": 0.14, "height": 0.3,
                    "invert_axis": false,
                    "invert_fill": true
                  }
                ]
              }
            }
        """.trimIndent()
        val parsed = parseActiveLayoutResponse(json)
        assertNotNull(parsed)
        val ctrls = parsed!!.second.controls
        assertEquals(2, ctrls.size)
        assertEquals(true, ctrls[0].invertAxis)
        assertEquals(false, ctrls[0].invertFill)
        assertEquals(false, ctrls[1].invertAxis)
        assertEquals(true, ctrls[1].invertFill)
    }

    @Test
    fun virtualGyroSynthesizer_recoversYawAndPitchFromAccelAndCompass() {
        // Use alpha=1.0 for exact analytical verification of body-frame omega signs
        val synth = VirtualGyroSynthesizer(
            accelSmoothAlpha = 1.0f,
            magSmoothAlpha = 1.0f,
            omegaSmoothAlpha = 1.0f,
            deadbandRadPerSec = 0.0f,
        )
        val out = FloatArray(3)
        val g = ImuMath.GRAVITY_MS2
        val dtNs = 20_000_000L // 20 ms -> 50 Hz
        val dTheta = 0.04 // 0.04 rad over 0.02s -> exact 2.0 rad/s

        // 1. Flat on table, yawing CCW (+Z): world North rotates clockwise in body frame
        synth.onMagSample(0f, 40f, -20f)
        synth.onAccelSample(0f, 0f, g, 1_000_000_000L, out)

        val mx = (40.0 * kotlin.math.sin(dTheta)).toFloat()
        val my = (40.0 * kotlin.math.cos(dTheta)).toFloat()
        synth.onMagSample(mx, my, -20f)
        val okYaw = synth.onAccelSample(0f, 0f, g, 1_000_000_000L + dtNs, out)
        assertTrue(okYaw)
        assertEquals(0f, out[0], 0.05f)
        assertEquals(0f, out[1], 0.05f)
        assertEquals(2.0f, out[2], 0.08f)

        // 2. Accel-only fallback (no compass): pitching nose UP (+X) -> positive wx
        val accelOnly = VirtualGyroSynthesizer(
            accelSmoothAlpha = 1.0f,
            magSmoothAlpha = 1.0f,
            omegaSmoothAlpha = 1.0f,
            deadbandRadPerSec = 0.0f,
        )
        accelOnly.onAccelSample(0f, 0f, g, 2_000_000_000L, out)
        val okPitch = accelOnly.onAccelSample(
            0f,
            (g * kotlin.math.sin(dTheta)).toFloat(),
            (g * kotlin.math.cos(dTheta)).toFloat(),
            2_000_000_000L + dtNs,
            out,
        )
        assertTrue(okPitch)
        assertEquals(2.0f, out[0], 0.08f)
        assertEquals(0f, out[1], 0.05f)
    }
}
