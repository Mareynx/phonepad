package com.phonepad.ds4.sensors

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

enum class GyroMode(val label: String, val shortLabel: String) {
    STEAM_NATIVE("Steam Native DS4", "NATIVE"),
    TILT_STEER_LX("Tilt Steer → LX", "TILT"),
    GYRO_AIM_RX_RY("Gyro Aim → RX/RY", "AIM"),
}

data class ImuSnapshot(
    val gyroX: Short = 0,
    val gyroY: Short = 0,
    val gyroZ: Short = 0,
    val accelX: Short = 0,
    val accelY: Short = 0,
    val accelZ: Short = 8192,
    val rawRemappedGyroX: Float = 0f,
    val rawRemappedGyroY: Float = 0f,
    val rawRemappedGyroZ: Float = 0f,
    val rawRemappedAccelX: Float = 0f,
    val rawRemappedAccelY: Float = 0f,
    val rawRemappedAccelZ: Float = 9.80665f,
)

/**
 * Pure JVM-testable IMU orientation remapping, DS4 scaling, and gyro-to-stick math.
 */
object ImuMath {
    const val RAD_TO_DEG = 57.2957795f
    const val DS4_GYRO_SCALE = 16f // 16 counts per deg/s
    const val GRAVITY_MS2 = 9.80665f
    const val DS4_ACCEL_SCALE = 8192f // 8192 counts per g

    // Mirrors Surface.ROTATION_* constants so JVM tests need no Android stubbing
    const val ROTATION_0 = 0
    const val ROTATION_90 = 1
    const val ROTATION_180 = 2
    const val ROTATION_270 = 3

    /**
     * Remaps raw Android portrait-frame sensor vector (x, y, z) into DS4 right-handed
     * landscape HID axes (X=right, Y=up, Z=out-of-screen toward user).
     */
    fun remapToDs4Landscape(
        x: Float,
        y: Float,
        z: Float,
        displayRotation: Int,
        out: FloatArray = FloatArray(3),
    ): FloatArray {
        when (displayRotation) {
            ROTATION_90 -> {
                // Counter-clockwise 90°: screen-right = -y, screen-up = +x, out = +z
                out[0] = -y
                out[1] = x
                out[2] = z
            }
            ROTATION_270 -> {
                // Clockwise 90° (270° CCW): screen-right = +y, screen-up = -x, out = +z
                out[0] = y
                out[1] = -x
                out[2] = z
            }
            ROTATION_180 -> {
                out[0] = -x
                out[1] = -y
                out[2] = z
            }
            else -> {
                out[0] = x
                out[1] = y
                out[2] = z
            }
        }
        return out
    }

    /**
     * Exact DS4 Gyro scale: 16 counts per deg/s -> round(rad_s * 57.2957795 * 16).
     */
    fun scaleGyroToDs4(radPerSec: Float): Short {
        return (radPerSec * RAD_TO_DEG * DS4_GYRO_SCALE)
            .roundToInt()
            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            .toShort()
    }

    /**
     * Exact DS4 Accel scale: 8192 counts per g -> round((m_s2 / 9.80665) * 8192).
     */
    fun scaleAccelToDs4(mPerSec2: Float): Short {
        return ((mPerSec2 / GRAVITY_MS2) * DS4_ACCEL_SCALE)
            .roundToInt()
            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            .toShort()
    }

    /**
     * Computes tilt-steering offset (-128..+127) for LX from remapped landscape accelerometer.
     * Turning the phone clockwise like a steering wheel yields positive deflection (steer right).
     */
    fun computeTiltSteerOffset(
        accelX: Float,
        accelY: Float,
        accelZ: Float,
        sensitivity: Float,
        invertX: Boolean,
    ): Int {
        val denom = hypot(accelY.toDouble(), accelZ.toDouble()).toFloat().coerceAtLeast(0.5f)
        // Tilt angle in radians (-PI/2 .. +PI/2); 45 deg = full lock at 1.0x sensitivity
        val rollRad = atan2(-accelX.toDouble(), denom.toDouble()).toFloat()
        val fullLockRad = (PI / 4.0).toFloat() // 45 degrees
        var norm = (rollRad / fullLockRad) * sensitivity
        if (invertX) norm = -norm
        return (norm.coerceIn(-1f, 1f) * 127f).roundToInt()
    }

    /**
     * Computes gyro aim stick delta (dx, dy in -127..+127) for RX/RY from remapped gyro rad/s.
     * Turning phone right (negative yaw around Y) -> positive RX.
     * Pitching top up (positive pitch around X) -> negative RY (DS4 up = 0).
     */
    fun computeGyroAimOffsets(
        gyroXRad: Float,
        gyroYRad: Float,
        sensitivity: Float,
        invertX: Boolean,
        invertY: Boolean,
    ): Pair<Int, Int> {
        // 3.0 rad/s (~172 deg/s) maps to full right-stick deflection at 1.0x sensitivity
        val fullRateRad = 3.0f
        var normX = (-gyroYRad / fullRateRad) * sensitivity
        var normY = (-gyroXRad / fullRateRad) * sensitivity
        if (invertX) normX = -normX
        if (invertY) normY = -normY
        val dx = (normX.coerceIn(-1f, 1f) * 127f).roundToInt()
        val dy = (normY.coerceIn(-1f, 1f) * 127f).roundToInt()
        return dx to dy
    }

    /**
     * Combines base thumbstick byte (0..255, 128=center) with an additive offset (-127..+127).
     */
    fun blendStickByte(baseByte: Int, offset: Int): Int {
        return (baseByte + offset).coerceIn(0, 255)
    }
}

/**
 * Hardware 200 Hz IMU tracker (Gyroscope + Accelerometer) with landscape axis remapping
 * and 100-sample zero-rate gyro bias calibration.
 */
class ImuTracker(
    context: Context,
    initialBiasX: Float = 0f,
    initialBiasY: Float = 0f,
    initialBiasZ: Float = 0f,
    private val onBiasCalibrated: ((Float, Float, Float) -> Unit)? = null,
) : SensorEventListener {

    private val sensorManager =
        context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val gyroSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val accelSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    val hasGyro: Boolean get() = gyroSensor != null
    val hasAccel: Boolean get() = accelSensor != null

    @Volatile
    var displayRotation: Int = Surface.ROTATION_90

    @Volatile
    var gyroSensitivity: Float = 1.0f

    @Volatile
    var invertGyroX: Boolean = false

    @Volatile
    var invertGyroY: Boolean = false

    @Volatile
    var gyroMode: GyroMode = GyroMode.STEAM_NATIVE

    @Volatile
    private var biasX: Float = initialBiasX

    @Volatile
    private var biasY: Float = initialBiasY

    @Volatile
    private var biasZ: Float = initialBiasZ

    // Calibration state (accessed on sensor thread + main thread trigger)
    private val calibrationLock = Any()
    private var calibrating = false
    private var calSamples = 0
    private var calSumX = 0.0
    private var calSumY = 0.0
    private var calSumZ = 0.0

    private val _calibrationProgress = MutableStateFlow<Float?>(null)
    val calibrationProgress: StateFlow<Float?> = _calibrationProgress.asStateFlow()

    // Lock-free latest scaled values read by UDP sender thread
    @Volatile var gyroX: Short = 0; private set
    @Volatile var gyroY: Short = 0; private set
    @Volatile var gyroZ: Short = 0; private set
    @Volatile var accelX: Short = 0; private set
    @Volatile var accelY: Short = 0; private set
    @Volatile var accelZ: Short = 8192; private set

    @Volatile var remappedGyroXRad: Float = 0f; private set
    @Volatile var remappedGyroYRad: Float = 0f; private set
    @Volatile var remappedGyroZRad: Float = 0f; private set
    @Volatile var remappedAccelX: Float = 0f; private set
    @Volatile var remappedAccelY: Float = 0f; private set
    @Volatile var remappedAccelZ: Float = ImuMath.GRAVITY_MS2; private set

    private val tempRemap = FloatArray(3)
    private var isRegistered = false

    fun start() {
        if (isRegistered) return
        val samplingPeriodUs = 5000 // 200 Hz
        gyroSensor?.let {
            sensorManager.registerListener(this, it, samplingPeriodUs)
        }
        accelSensor?.let {
            sensorManager.registerListener(this, it, samplingPeriodUs)
        }
        isRegistered = true
    }

    fun stop() {
        if (!isRegistered) return
        sensorManager.unregisterListener(this)
        isRegistered = false
    }

    fun startCalibration() {
        synchronized(calibrationLock) {
            if (gyroSensor == null) {
                _calibrationProgress.value = null
                return
            }
            calibrating = true
            calSamples = 0
            calSumX = 0.0
            calSumY = 0.0
            calSumZ = 0.0
            _calibrationProgress.value = 0f
        }
        // Ensure sensors are actively listening during calibration (even from Connect screen)
        if (!isRegistered) {
            start()
        }
    }

    fun snapshot(): ImuSnapshot = ImuSnapshot(
        gyroX = gyroX,
        gyroY = gyroY,
        gyroZ = gyroZ,
        accelX = accelX,
        accelY = accelY,
        accelZ = accelZ,
        rawRemappedGyroX = remappedGyroXRad,
        rawRemappedGyroY = remappedGyroYRad,
        rawRemappedGyroZ = remappedGyroZRad,
        rawRemappedAccelX = remappedAccelX,
        rawRemappedAccelY = remappedAccelY,
        rawRemappedAccelZ = remappedAccelZ,
    )

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_GYROSCOPE -> {
                val rawX = event.values[0]
                val rawY = event.values[1]
                val rawZ = event.values[2]

                var finishedBias: Triple<Float, Float, Float>? = null
                synchronized(calibrationLock) {
                    if (calibrating) {
                        calSumX += rawX
                        calSumY += rawY
                        calSumZ += rawZ
                        calSamples++
                        _calibrationProgress.value = calSamples.toFloat() / CALIBRATION_SAMPLE_COUNT
                        if (calSamples >= CALIBRATION_SAMPLE_COUNT) {
                            biasX = (calSumX / calSamples).toFloat()
                            biasY = (calSumY / calSamples).toFloat()
                            biasZ = (calSumZ / calSamples).toFloat()
                            calibrating = false
                            _calibrationProgress.value = null
                            finishedBias = Triple(biasX, biasY, biasZ)
                        }
                    }
                }
                finishedBias?.let { (bx, by, bz) ->
                    onBiasCalibrated?.invoke(bx, by, bz)
                }

                val cx = rawX - biasX
                val cy = rawY - biasY
                val cz = rawZ - biasZ
                ImuMath.remapToDs4Landscape(cx, cy, cz, displayRotation, tempRemap)

                var gx = tempRemap[0]
                var gy = tempRemap[1]
                val gz = tempRemap[2]

                remappedGyroXRad = gx
                remappedGyroYRad = gy
                remappedGyroZRad = gz

                val sens = gyroSensitivity
                if (invertGyroX) gx = -gx
                if (invertGyroY) gy = -gy

                gyroX = ImuMath.scaleGyroToDs4(gx * sens)
                gyroY = ImuMath.scaleGyroToDs4(gy * sens)
                gyroZ = ImuMath.scaleGyroToDs4(gz * sens)
            }

            Sensor.TYPE_ACCELEROMETER -> {
                ImuMath.remapToDs4Landscape(
                    event.values[0],
                    event.values[1],
                    event.values[2],
                    displayRotation,
                    tempRemap,
                )
                remappedAccelX = tempRemap[0]
                remappedAccelY = tempRemap[1]
                remappedAccelZ = tempRemap[2]

                accelX = ImuMath.scaleAccelToDs4(tempRemap[0])
                accelY = ImuMath.scaleAccelToDs4(tempRemap[1])
                accelZ = ImuMath.scaleAccelToDs4(tempRemap[2])
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    companion object {
        const val CALIBRATION_SAMPLE_COUNT = 100
    }
}
