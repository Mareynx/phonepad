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
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sqrt

enum class ControllerLayout(val label: String, val shortLabel: String) {
    DS4_LANDSCAPE("DualShock 4 (Landscape)", "DS4"),
    WII_PORTRAIT("Wii Remote (Portrait)", "WII"),
}

enum class GyroMode(val label: String, val shortLabel: String) {
    STEAM_NATIVE("Steam / Dolphin Native", "NATIVE"),
    TILT_STEER_LX("Tilt Steer → LX", "TILT"),
    GYRO_AIM_RX_RY("Gyro Aim → RX/RY", "AIM"),
}

enum class GyroSource(val label: String) {
    HARDWARE("Hardware MEMS Gyro"),
    HARDWARE_UNCALIBRATED("Hardware Gyro (Uncalibrated)"),
    VIRTUAL_ACCEL_MAG("Virtual Gyro (Accel + Compass)"),
    VIRTUAL_ACCEL_ONLY("Virtual Gyro (Accel Pitch/Roll)"),
    NONE("No Motion Sensors"),
}

data class CalibrationStatus(
    val active: Boolean = false,
    val progress: Float = 0f,
    val movementWarning: Boolean = false,
    val noiseFloorDps: Float = 0f,
    val zuptActive: Boolean = false,
    val gyroEventsPerSec: Int = 0,
    val accelEventsPerSec: Int = 0,
    val liveGyroDpsX: Float = 0f,
    val liveGyroDpsY: Float = 0f,
    val liveGyroDpsZ: Float = 0f,
)

data class CalibrationResult(
    val biasX: Float,
    val biasY: Float,
    val biasZ: Float,
    val noiseFloorX: Float,
    val noiseFloorY: Float,
    val noiseFloorZ: Float,
)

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
 * Pure JVM-testable IMU orientation remapping, DS4 scaling, anti-drift calibration math,
 * and gyro-to-stick math.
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
     * Remaps raw Android portrait-frame sensor vector (x, y, z) for a phone held in Portrait
     * Mode like a Wii Remote (screen facing up, earpiece pointing forward at the TV/monitor)
     * into Sony DualShock 4 HID hardware axes (matching Dolphin Emulator's SDL PS4 driver):
     *   DS4 +X = Right (+rawX)            -> Gyro Pitch Up (nose up)
     *   DS4 +Y = Up out of screen (+rawZ) -> Flat table = +1g; Gyro Yaw Left
     *   DS4 +Z = Toward player (-rawY)    -> Gyro Roll Left
     *
     * Determinant = +1 (exact proper right-handed 3D rotation).
     */
    fun remapPortraitWiiToDs4(
        x: Float,
        y: Float,
        z: Float,
        out: FloatArray = FloatArray(3),
    ): FloatArray {
        out[0] = x
        out[1] = z
        out[2] = -y
        return out
    }

    /**
     * Computes a 20% trimmed mean (drops lowest 10% and highest 10% outlier spikes)
     * and standard deviation (noise floor) over [count] samples in [samples].
     */
    fun computeTrimmedMeanAndStd(samples: FloatArray, count: Int): Pair<Float, Float> {
        if (count <= 0) return 0f to 0f
        val sorted = samples.copyOf(count)
        sorted.sort()
        val trim = (count * 0.10f).toInt().coerceAtMost((count - 1) / 2)
        val start = trim
        val end = count - trim
        val n = (end - start).coerceAtLeast(1)

        var sum = 0.0
        for (i in start until end) {
            sum += sorted[i]
        }
        val mean = sum / n

        var sqSum = 0.0
        for (i in start until end) {
            val d = sorted[i] - mean
            sqSum += d * d
        }
        val std = sqrt(sqSum / n).toFloat()
        return mean.toFloat() to std
    }

    /**
     * Continuous C0 soft deadband to squelch sub-noise-floor MEMS micro-jitter to exact 0
     * without introducing a jump when starting to aim in Dolphin.
     */
    fun applySoftDeadband(rateRadPerSec: Float, thresholdRadPerSec: Float): Float {
        if (thresholdRadPerSec <= 0f) return rateRadPerSec
        val mag = abs(rateRadPerSec)
        if (mag <= thresholdRadPerSec) return 0f
        // Smooth transition up to 3x threshold, then 1:1 linear pass-through for zero gain loss
        val blendEnd = thresholdRadPerSec * 3f
        return if (mag < blendEnd) {
            val t = (mag - thresholdRadPerSec) / (blendEnd - thresholdRadPerSec)
            sign(rateRadPerSec) * (t * t * blendEnd)
        } else {
            rateRadPerSec
        }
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
     * Computes tilt-steering offset (-128..+127) for LX from remapped accelerometer.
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
        val rollRad = atan2(-accelX.toDouble(), denom.toDouble()).toFloat()
        val fullLockRad = (PI / 4.0).toFloat() // 45 degrees
        var norm = (rollRad / fullLockRad) * sensitivity
        if (invertX) norm = -norm
        return (norm.coerceIn(-1f, 1f) * 127f).roundToInt()
    }

    /**
     * Computes gyro aim stick delta (dx, dy in -127..+127) for RX/RY from remapped gyro rad/s.
     */
    fun computeGyroAimOffsets(
        gyroXRad: Float,
        gyroYRad: Float,
        sensitivity: Float,
        invertX: Boolean,
        invertY: Boolean,
    ): Pair<Int, Int> {
        val fullRateRad = 3.0f
        var normX = (-gyroYRad / fullRateRad) * sensitivity
        var normY = (-gyroXRad / fullRateRad) * sensitivity
        if (invertX) normX = -normX
        if (invertY) normY = -normY
        val dx = (normX.coerceIn(-1f, 1f) * 127f).roundToInt()
        val dy = (normY.coerceIn(-1f, 1f) * 127f).roundToInt()
        return dx to dy
    }

    fun blendStickByte(baseByte: Int, offset: Int): Int {
        return (baseByte + offset).coerceIn(0, 255)
    }
}

/**
 * Pure JVM-testable online Zero-Velocity Update (ZUPT) tracker that gently cancels thermal
 * MEMS gyro drift whenever the handset is held/placed stationary without ever corrupting
 * active motion or swings.
 */
class ZuptDriftTracker(
    private val gyroStillThresholdRad: Float = 0.042f,   // ~2.4 deg/s
    private val accelGravityTolMs2: Float = 0.45f,
    private val accelDeltaTolMs2: Float = 0.18f,
    private val requiredStillSamples: Int = 90,          // ~0.45s at 200 Hz
    private val alpha: Float = 0.008f,
) {
    private var stillCount = 0
    private var prevAx = 0f
    private var prevAy = 0f
    private var prevAz = ImuMath.GRAVITY_MS2
    private var hasPrevAccel = false

    @Volatile
    var isLockedStill: Boolean = false
        private set

    fun reset() {
        stillCount = 0
        hasPrevAccel = false
        isLockedStill = false
    }

    /**
     * Evaluates stillness and updates [bias] in place if the phone has been stationary for
     * at least [requiredStillSamples]. Returns true if ZUPT is actively tracking bias.
     */
    fun update(
        rawGx: Float,
        rawGy: Float,
        rawGz: Float,
        ax: Float,
        ay: Float,
        az: Float,
        bias: FloatArray,
    ): Boolean {
        val cx = rawGx - bias[0]
        val cy = rawGy - bias[1]
        val cz = rawGz - bias[2]
        val gyroMag = sqrt((cx * cx + cy * cy + cz * cz).toDouble()).toFloat()

        val accelMag = sqrt((ax * ax + ay * ay + az * az).toDouble()).toFloat()
        val gravityErr = abs(accelMag - ImuMath.GRAVITY_MS2)

        val accelDelta = if (hasPrevAccel) {
            val dx = ax - prevAx
            val dy = ay - prevAy
            val dz = az - prevAz
            sqrt((dx * dx + dy * dy + dz * dz).toDouble()).toFloat()
        } else {
            0f
        }
        prevAx = ax
        prevAy = ay
        prevAz = az
        hasPrevAccel = true

        val stillNow = gyroMag < gyroStillThresholdRad &&
            gravityErr < accelGravityTolMs2 &&
            accelDelta < accelDeltaTolMs2

        if (stillNow) {
            stillCount++
            if (stillCount >= requiredStillSamples) {
                isLockedStill = true
                bias[0] += alpha * (rawGx - bias[0])
                bias[1] += alpha * (rawGy - bias[1])
                bias[2] += alpha * (rawGz - bias[2])
                return true
            }
        } else {
            stillCount = 0
            isLockedStill = false
        }
        return false
    }
}

/**
 * Zero-allocation software Virtual Gyroscope for gyro-less handsets (e.g. Samsung Galaxy A15 5G / SM-A156B).
 *
 * Synthesizes 3-axis body-frame angular velocity (rad/s) via gimbal-lock-free rotation matrix
 * differentiation (R_delta = R_prev^T * R_curr) from Accelerometer + Magnetometer, with automatic
 * fallback to pure-Accelerometer gravity-vector cross-product (Pitch/Roll) if compass data is absent.
 */
class VirtualGyroSynthesizer(
    private val accelSmoothAlpha: Float = 0.35f,
    private val magSmoothAlpha: Float = 0.25f,
    private val omegaSmoothAlpha: Float = 0.42f,
    private val deadbandRadPerSec: Float = 0.032f,
) {
    private var hasAccel = false
    private var hasMag = false
    private var sAx = 0f
    private var sAy = 0f
    private var sAz = ImuMath.GRAVITY_MS2
    private var sMx = 0f
    private var sMy = 0f
    private var sMz = 0f

    private var hasPrevRot = false
    private var prevRotTimeNs = 0L
    private val prevR = FloatArray(9)
    private val currR = FloatArray(9)

    private var hasPrevGrav = false
    private var prevGravTimeNs = 0L
    private var prevGx = 0f
    private var prevGy = 0f
    private var prevGz = 1f

    private var outWx = 0f
    private var outWy = 0f
    private var outWz = 0f

    fun reset() {
        hasAccel = false
        hasMag = false
        hasPrevRot = false
        hasPrevGrav = false
        prevRotTimeNs = 0L
        prevGravTimeNs = 0L
        outWx = 0f
        outWy = 0f
        outWz = 0f
    }

    fun onMagSample(mx: Float, my: Float, mz: Float) {
        if (!hasMag) {
            sMx = mx
            sMy = my
            sMz = mz
            hasMag = true
        } else {
            sMx += magSmoothAlpha * (mx - sMx)
            sMy += magSmoothAlpha * (my - sMy)
            sMz += magSmoothAlpha * (mz - sMz)
        }
    }

    /**
     * Updates synthesizer on an accelerometer event and writes synthesized (wx, wy, wz) rad/s into [outOmega].
     * Returns true when a valid angular velocity sample was produced.
     */
    fun onAccelSample(
        ax: Float,
        ay: Float,
        az: Float,
        timestampNs: Long,
        outOmega: FloatArray,
    ): Boolean {
        if (!hasAccel) {
            sAx = ax
            sAy = ay
            sAz = az
            hasAccel = true
        } else {
            sAx += accelSmoothAlpha * (ax - sAx)
            sAy += accelSmoothAlpha * (ay - sAy)
            sAz += accelSmoothAlpha * (az - sAz)
        }

        // Preferred path: Full 3-axis Pitch + Yaw + Roll from Accel + Magnetometer rotation matrix
        if (hasMag && computeEnuRotationMatrix(sAx, sAy, sAz, sMx, sMy, sMz, currR)) {
            if (hasPrevRot) {
                val dt = (timestampNs - prevRotTimeNs) * 1e-9f
                if (dt in 0.001f..0.25f) {
                    // R_delta = prevR^T * currR; skew-symmetric off-diagonals give exact body-frame omega
                    val r21 = prevR[2] * currR[1] + prevR[5] * currR[4] + prevR[8] * currR[7]
                    val r12 = prevR[1] * currR[2] + prevR[4] * currR[5] + prevR[7] * currR[8]
                    val r02 = prevR[0] * currR[2] + prevR[3] * currR[5] + prevR[6] * currR[8]
                    val r20 = prevR[2] * currR[0] + prevR[5] * currR[3] + prevR[8] * currR[6]
                    val r10 = prevR[1] * currR[0] + prevR[4] * currR[3] + prevR[7] * currR[6]
                    val r01 = prevR[0] * currR[1] + prevR[3] * currR[4] + prevR[6] * currR[7]

                    val inv2Dt = 0.5f / dt
                    val rawWx = ((r21 - r12) * inv2Dt).coerceIn(-MAX_OMEGA_RAD, MAX_OMEGA_RAD)
                    val rawWy = ((r02 - r20) * inv2Dt).coerceIn(-MAX_OMEGA_RAD, MAX_OMEGA_RAD)
                    val rawWz = ((r10 - r01) * inv2Dt).coerceIn(-MAX_OMEGA_RAD, MAX_OMEGA_RAD)

                    emitSmoothed(rawWx, rawWy, rawWz, outOmega)
                    System.arraycopy(currR, 0, prevR, 0, 9)
                    prevRotTimeNs = timestampNs
                    return true
                }
            }
            System.arraycopy(currR, 0, prevR, 0, 9)
            prevRotTimeNs = timestampNs
            hasPrevRot = true
            outOmega[0] = 0f
            outOmega[1] = 0f
            outOmega[2] = 0f
            return false
        }

        // Fallback path: Pure accelerometer Pitch + Roll via gravity vector rotation (g_curr x g_prev) / dt
        val aMag = sqrt((sAx * sAx + sAy * sAy + sAz * sAz).toDouble()).toFloat()
        if (aMag < 2.0f) return false
        val gx = sAx / aMag
        val gy = sAy / aMag
        val gz = sAz / aMag

        if (hasPrevGrav) {
            val dt = (timestampNs - prevGravTimeNs) * 1e-9f
            if (dt in 0.001f..0.25f) {
                val invDt = 1f / dt
                val rawWx = ((gy * prevGz - gz * prevGy) * invDt).coerceIn(-MAX_OMEGA_RAD, MAX_OMEGA_RAD)
                val rawWy = ((gz * prevGx - gx * prevGz) * invDt).coerceIn(-MAX_OMEGA_RAD, MAX_OMEGA_RAD)
                val rawWz = ((gx * prevGy - gy * prevGx) * invDt).coerceIn(-MAX_OMEGA_RAD, MAX_OMEGA_RAD)
                emitSmoothed(rawWx, rawWy, rawWz, outOmega)
                prevGx = gx
                prevGy = gy
                prevGz = gz
                prevGravTimeNs = timestampNs
                return true
            }
        }
        prevGx = gx
        prevGy = gy
        prevGz = gz
        prevGravTimeNs = timestampNs
        hasPrevGrav = true
        outOmega[0] = 0f
        outOmega[1] = 0f
        outOmega[2] = 0f
        return false
    }

    private fun emitSmoothed(rawWx: Float, rawWy: Float, rawWz: Float, outOmega: FloatArray) {
        outWx += omegaSmoothAlpha * (rawWx - outWx)
        outWy += omegaSmoothAlpha * (rawWy - outWy)
        outWz += omegaSmoothAlpha * (rawWz - outWz)
        outOmega[0] = ImuMath.applySoftDeadband(outWx, deadbandRadPerSec)
        outOmega[1] = ImuMath.applySoftDeadband(outWy, deadbandRadPerSec)
        outOmega[2] = ImuMath.applySoftDeadband(outWz, deadbandRadPerSec)
    }

    companion object {
        private const val MAX_OMEGA_RAD = 18f

        /**
         * Pure-math equivalent of Android SensorManager.getRotationMatrix() (device body -> world ENU).
         */
        fun computeEnuRotationMatrix(
            ax: Float,
            ay: Float,
            az: Float,
            mx: Float,
            my: Float,
            mz: Float,
            outR: FloatArray,
        ): Boolean {
            val normA = sqrt((ax * ax + ay * ay + az * az).toDouble()).toFloat()
            if (normA < 2.0f) return false

            // H = M x A (world East in body coords)
            val hx = my * az - mz * ay
            val hy = mz * ax - mx * az
            val hz = mx * ay - my * ax
            val normH = sqrt((hx * hx + hy * hy + hz * hz).toDouble()).toFloat()
            if (normH < 0.1f) return false

            val invH = 1f / normH
            val ex = hx * invH
            val ey = hy * invH
            val ez = hz * invH

            val invA = 1f / normA
            val ux = ax * invA
            val uy = ay * invA
            val uz = az * invA

            // N = U x E (world North in body coords)
            val nx = uy * ez - uz * ey
            val ny = uz * ex - ux * ez
            val nz = ux * ey - uy * ex

            outR[0] = ex; outR[1] = ey; outR[2] = ez
            outR[3] = nx; outR[4] = ny; outR[5] = nz
            outR[6] = ux; outR[7] = uy; outR[8] = uz
            return true
        }
    }
}

/**
 * Hardware 200 Hz IMU tracker (Gyroscope + Accelerometer) with automatic Virtual Software Gyroscope
 * fallback (Accelerometer + Compass) for phones without a physical gyro chip (e.g. Samsung SM-A156B).
 */
class ImuTracker(
    context: Context,
    initialBiasX: Float = 0f,
    initialBiasY: Float = 0f,
    initialBiasZ: Float = 0f,
    initialNoiseX: Float = DEFAULT_NOISE_FLOOR_RAD,
    initialNoiseY: Float = DEFAULT_NOISE_FLOOR_RAD,
    initialNoiseZ: Float = DEFAULT_NOISE_FLOOR_RAD,
    private val onCalibrationComplete: ((CalibrationResult) -> Unit)? = null,
) : SensorEventListener {

    private val sensorManager =
        context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val calGyroSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val uncalGyroSensor: Sensor? =
        if (calGyroSensor == null) sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE_UNCALIBRATED) else null
    private val activeGyroSensor: Sensor? = calGyroSensor ?: uncalGyroSensor
    private val accelSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val magSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)

    val gyroSource: GyroSource = when {
        calGyroSensor != null -> GyroSource.HARDWARE
        uncalGyroSensor != null -> GyroSource.HARDWARE_UNCALIBRATED
        accelSensor != null && magSensor != null -> GyroSource.VIRTUAL_ACCEL_MAG
        accelSensor != null -> GyroSource.VIRTUAL_ACCEL_ONLY
        else -> GyroSource.NONE
    }

    @Volatile
    private var runtimeForceVirtualGyro = false

    val isVirtualGyro: Boolean
        get() = runtimeForceVirtualGyro ||
            gyroSource == GyroSource.VIRTUAL_ACCEL_MAG ||
            gyroSource == GyroSource.VIRTUAL_ACCEL_ONLY

    val hasGyro: Boolean get() = gyroSource != GyroSource.NONE
    val hasAccel: Boolean get() = accelSensor != null

    @Volatile
    var controllerLayout: ControllerLayout = ControllerLayout.DS4_LANDSCAPE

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
    var antiDriftEnabled: Boolean = true

    // Live bias array [x, y, z] in raw Android sensor frame (rad/s)
    private val bias = floatArrayOf(initialBiasX, initialBiasY, initialBiasZ)

    // Measured per-axis hardware noise standard deviation (rad/s)
    private val noiseFloor = floatArrayOf(
        initialNoiseX.coerceIn(0f, 0.05f),
        initialNoiseY.coerceIn(0f, 0.05f),
        initialNoiseZ.coerceIn(0f, 0.05f),
    )

    private val zuptTracker = ZuptDriftTracker()

    // Calibration state (300-sample trimmed-mean + stillness gating)
    private val calibrationLock = Any()
    private var calibrating = false
    private var calCount = 0
    private val calBufX = FloatArray(CALIBRATION_SAMPLE_COUNT)
    private val calBufY = FloatArray(CALIBRATION_SAMPLE_COUNT)
    private val calBufZ = FloatArray(CALIBRATION_SAMPLE_COUNT)
    private var calRefAx = 0f
    private var calRefAy = 0f
    private var calRefAz = ImuMath.GRAVITY_MS2
    private var calHasRefAccel = false

    // Latest raw accelerometer (for stillness gating & ZUPT)
    @Volatile private var rawAx = 0f
    @Volatile private var rawAy = 0f
    @Volatile private var rawAz = ImuMath.GRAVITY_MS2

    private val _calibrationStatus = MutableStateFlow(
        CalibrationStatus(
            noiseFloorDps = max(noiseFloor[0], max(noiseFloor[1], noiseFloor[2])) * ImuMath.RAD_TO_DEG,
        ),
    )
    val calibrationStatus: StateFlow<CalibrationStatus> = _calibrationStatus.asStateFlow()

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
    private val virtualGyro = VirtualGyroSynthesizer()
    private val tempVirtualOmega = FloatArray(3)
    private var isRegistered = false
    private var zuptUiEmitCounter = 0

    // Live sensor telemetry counters (for Settings diagnostics on Samsung/OEMs)
    private var gyroEventCount = 0
    private var accelEventCount = 0
    private var lastRateCalcMs = 0L
    @Volatile private var measuredGyroHz = 0
    @Volatile private var measuredAccelHz = 0

    private fun registerSensorSafe(sensor: Sensor): Boolean {
        val minDelayUs = sensor.minDelay.coerceAtLeast(0)
        // Request 200 Hz (5000us) or sensor's own minDelay, with maxReportLatencyUs=0 (no FIFO batching),
        // falling back cleanly through Android standard game/UI rates if OEM rejects raw microsecond delays.
        val preferredUs = max(5000, minDelayUs)
        val candidates = intArrayOf(
            preferredUs,
            SensorManager.SENSOR_DELAY_GAME,
            SensorManager.SENSOR_DELAY_UI,
            SensorManager.SENSOR_DELAY_NORMAL,
        )
        for (delay in candidates) {
            val ok = runCatching {
                sensorManager.registerListener(this, sensor, delay, 0)
            }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }

    fun start() {
        if (isRegistered) return
        zuptTracker.reset()
        virtualGyro.reset()
        gyroEventCount = 0
        accelEventCount = 0
        lastRateCalcMs = android.os.SystemClock.elapsedRealtime()

        val gyroRegistered = activeGyroSensor?.let { registerSensorSafe(it) } ?: false
        val accelRegistered = accelSensor?.let { registerSensorSafe(it) } ?: false

        // If hardware gyro registration unexpectedly failed on an OEM HAL, fall back to Virtual Gyro
        runtimeForceVirtualGyro = !gyroRegistered && accelRegistered
        if (isVirtualGyro) {
            magSensor?.let { registerSensorSafe(it) }
        }
        isRegistered = gyroRegistered || accelRegistered
    }

    fun stop() {
        if (!isRegistered) return
        runCatching { sensorManager.unregisterListener(this) }
        isRegistered = false
        measuredGyroHz = 0
        measuredAccelHz = 0
    }

    fun startCalibration() {
        synchronized(calibrationLock) {
            if (!hasGyro) {
                _calibrationStatus.value = _calibrationStatus.value.copy(active = false, progress = 0f)
                return
            }
            calibrating = true
            calCount = 0
            calHasRefAccel = false
            zuptTracker.reset()
            if (isVirtualGyro) virtualGyro.reset()
            _calibrationStatus.value = _calibrationStatus.value.copy(
                active = true,
                progress = 0f,
                movementWarning = false,
            )
        }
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
            Sensor.TYPE_GYROSCOPE,
            Sensor.TYPE_GYROSCOPE_UNCALIBRATED -> {
                handleGyroEvent(event.values[0], event.values[1], event.values[2])
            }
            Sensor.TYPE_MAGNETIC_FIELD -> {
                if (isVirtualGyro) {
                    virtualGyro.onMagSample(event.values[0], event.values[1], event.values[2])
                }
            }
            Sensor.TYPE_ACCELEROMETER -> {
                handleAccelEvent(event.values[0], event.values[1], event.values[2], event.timestamp)
            }
        }
    }

    private fun handleGyroEvent(rawX: Float, rawY: Float, rawZ: Float) {
        var finishedResult: CalibrationResult? = null
        synchronized(calibrationLock) {
            if (calibrating) {
                val ax = rawAx
                val ay = rawAy
                val az = rawAz
                if (!calHasRefAccel) {
                    calRefAx = ax
                    calRefAy = ay
                    calRefAz = az
                    calHasRefAccel = true
                }

                val gyroMag = sqrt((rawX * rawX + rawY * rawY + rawZ * rawZ).toDouble()).toFloat()
                val dAx = ax - calRefAx
                val dAy = ay - calRefAy
                val dAz = az - calRefAz
                val accelShift = sqrt((dAx * dAx + dAy * dAy + dAz * dAz).toDouble()).toFloat()

                // Motion gate: if bumped or moving, restart cleanly so bias is never corrupted
                if (gyroMag > CAL_MAX_GYRO_RAD || accelShift > CAL_MAX_ACCEL_SHIFT_MS2) {
                    calCount = 0
                    calRefAx = ax
                    calRefAy = ay
                    calRefAz = az
                    _calibrationStatus.value = _calibrationStatus.value.copy(
                        active = true,
                        progress = 0f,
                        movementWarning = true,
                    )
                } else {
                    calBufX[calCount] = rawX
                    calBufY[calCount] = rawY
                    calBufZ[calCount] = rawZ
                    calCount++
                    if (calCount % 10 == 0 || calCount >= CALIBRATION_SAMPLE_COUNT) {
                        _calibrationStatus.value = _calibrationStatus.value.copy(
                            active = true,
                            progress = calCount.toFloat() / CALIBRATION_SAMPLE_COUNT,
                            movementWarning = false,
                        )
                    }

                    if (calCount >= CALIBRATION_SAMPLE_COUNT) {
                        val (bx, sx) = ImuMath.computeTrimmedMeanAndStd(calBufX, calCount)
                        val (by, sy) = ImuMath.computeTrimmedMeanAndStd(calBufY, calCount)
                        val (bz, sz) = ImuMath.computeTrimmedMeanAndStd(calBufZ, calCount)
                        bias[0] = bx
                        bias[1] = by
                        bias[2] = bz
                        noiseFloor[0] = sx.coerceIn(MIN_NOISE_FLOOR_RAD, 0.05f)
                        noiseFloor[1] = sy.coerceIn(MIN_NOISE_FLOOR_RAD, 0.05f)
                        noiseFloor[2] = sz.coerceIn(MIN_NOISE_FLOOR_RAD, 0.05f)
                        calibrating = false
                        zuptTracker.reset()
                        val maxNoiseDps = max(noiseFloor[0], max(noiseFloor[1], noiseFloor[2])) *
                            ImuMath.RAD_TO_DEG
                        _calibrationStatus.value = CalibrationStatus(
                            active = false,
                            progress = 1f,
                            movementWarning = false,
                            noiseFloorDps = maxNoiseDps,
                            zuptActive = true,
                        )
                        finishedResult = CalibrationResult(
                            biasX = bx,
                            biasY = by,
                            biasZ = bz,
                            noiseFloorX = noiseFloor[0],
                            noiseFloorY = noiseFloor[1],
                            noiseFloorZ = noiseFloor[2],
                        )
                    }
                }
            }
        }
        finishedResult?.let { res ->
            onCalibrationComplete?.invoke(res)
        }

        // Online ZUPT thermal drift tracking when anti-drift is enabled and not calibrating
        val zuptLocked = if (antiDriftEnabled && !calibrating) {
            zuptTracker.update(rawX, rawY, rawZ, rawAx, rawAy, rawAz, bias)
        } else {
            false
        }

        // Update UI diagnostics & ZUPT indicator lazily (~5-10 Hz) to avoid StateFlow churn on sensor thread
        gyroEventCount++
        val nowMs = android.os.SystemClock.elapsedRealtime()
        val dtRateMs = nowMs - lastRateCalcMs
        if (dtRateMs >= 500L) {
            measuredGyroHz = ((gyroEventCount * 1000L) / dtRateMs).toInt()
            measuredAccelHz = ((accelEventCount * 1000L) / dtRateMs).toInt()
            gyroEventCount = 0
            accelEventCount = 0
            lastRateCalcMs = nowMs
        }

        if (++zuptUiEmitCounter >= 15) {
            zuptUiEmitCounter = 0
            val cur = _calibrationStatus.value
            if (!cur.active) {
                _calibrationStatus.value = cur.copy(
                    zuptActive = zuptLocked,
                    gyroEventsPerSec = measuredGyroHz,
                    accelEventsPerSec = measuredAccelHz,
                    liveGyroDpsX = remappedGyroXRad * ImuMath.RAD_TO_DEG,
                    liveGyroDpsY = remappedGyroYRad * ImuMath.RAD_TO_DEG,
                    liveGyroDpsZ = remappedGyroZRad * ImuMath.RAD_TO_DEG,
                )
            }
        }

        var cx = rawX - bias[0]
        var cy = rawY - bias[1]
        var cz = rawZ - bias[2]

        // Adaptive soft deadband using measured per-axis hardware noise floor (2.6 * sigma)
        if (antiDriftEnabled) {
            val threshX = max(MIN_DEADBAND_RAD, noiseFloor[0] * NOISE_SIGMA_MULTIPLIER)
            val threshY = max(MIN_DEADBAND_RAD, noiseFloor[1] * NOISE_SIGMA_MULTIPLIER)
            val threshZ = max(MIN_DEADBAND_RAD, noiseFloor[2] * NOISE_SIGMA_MULTIPLIER)
            cx = ImuMath.applySoftDeadband(cx, threshX)
            cy = ImuMath.applySoftDeadband(cy, threshY)
            cz = ImuMath.applySoftDeadband(cz, threshZ)
        }

        when (controllerLayout) {
            ControllerLayout.WII_PORTRAIT -> {
                ImuMath.remapPortraitWiiToDs4(cx, cy, cz, tempRemap)
            }
            ControllerLayout.DS4_LANDSCAPE -> {
                ImuMath.remapToDs4Landscape(cx, cy, cz, displayRotation, tempRemap)
            }
        }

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

    private fun handleAccelEvent(ax: Float, ay: Float, az: Float, timestampNs: Long) {
        accelEventCount++
        rawAx = ax
        rawAy = ay
        rawAz = az

        when (controllerLayout) {
            ControllerLayout.WII_PORTRAIT -> {
                ImuMath.remapPortraitWiiToDs4(ax, ay, az, tempRemap)
            }
            ControllerLayout.DS4_LANDSCAPE -> {
                ImuMath.remapToDs4Landscape(ax, ay, az, displayRotation, tempRemap)
            }
        }
        remappedAccelX = tempRemap[0]
        remappedAccelY = tempRemap[1]
        remappedAccelZ = tempRemap[2]

        accelX = ImuMath.scaleAccelToDs4(tempRemap[0])
        accelY = ImuMath.scaleAccelToDs4(tempRemap[1])
        accelZ = ImuMath.scaleAccelToDs4(tempRemap[2])

        // On gyro-less phones (e.g. Samsung SM-A156B), synthesize 3-axis gyro from Accel (+ Compass)
        if (isVirtualGyro && virtualGyro.onAccelSample(ax, ay, az, timestampNs, tempVirtualOmega)) {
            handleGyroEvent(tempVirtualOmega[0], tempVirtualOmega[1], tempVirtualOmega[2])
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    companion object {
        const val CALIBRATION_SAMPLE_COUNT = 300 // ~1.5 s at 200 Hz
        const val CAL_MAX_GYRO_RAD = 0.14f       // ~8 deg/s motion rejection during calibration
        const val CAL_MAX_ACCEL_SHIFT_MS2 = 0.45f
        const val DEFAULT_NOISE_FLOOR_RAD = 0.0025f
        const val MIN_NOISE_FLOOR_RAD = 0.001f
        const val MIN_DEADBAND_RAD = 0.006f      // ~0.34 deg/s floor
        const val NOISE_SIGMA_MULTIPLIER = 2.6f
    }
}
