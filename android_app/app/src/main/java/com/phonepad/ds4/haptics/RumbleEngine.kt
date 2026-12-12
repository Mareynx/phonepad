package com.phonepad.ds4.haptics

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.CombinedVibration
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Maps DualShock 4 dual-motor rumble (largeMotor 0..255 + smallMotor 0..255) to Android
 * VibratorManager (API 31+) or Vibrator (API 26-30).
 *
 * Uses explicit [VibrationAttributes.USAGE_MEDIA] on API 33+ (Android 13/14/15/16, including
 * Pixel 8) so game rumble routes to the Media vibration channel instead of being silently
 * dropped as USAGE_UNKNOWN in Silent Mode, and uses sustained durations with immediate cancel
 * on zero-motor reports.
 */
class RumbleEngine(context: Context) {

    private val vibratorManager: VibratorManager? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                context.applicationContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE)
                    as? VibratorManager
            }.getOrNull()
        } else {
            null
        }

    private val vibrator: Vibrator? = resolveVibrator(context.applicationContext, vibratorManager)
    private val hasAmplitudeControl: Boolean = vibrator?.hasAmplitudeControl() == true

    private val mediaVibrationAttrs: VibrationAttributes? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            VibrationAttributes.Builder()
                .setUsage(VibrationAttributes.USAGE_MEDIA)
                .build()
        } else {
            null
        }

    private val touchVibrationAttrs: VibrationAttributes? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            VibrationAttributes.Builder()
                .setUsage(VibrationAttributes.USAGE_TOUCH)
                .build()
        } else {
            null
        }

    @Suppress("DEPRECATION")
    private val legacyGameAudioAttrs: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_GAME)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    @Volatile
    var intensity: Float = 0.85f

    @Volatile
    var tactileClickEnabled: Boolean = true

    private var lastAppliedAmplitude = 0
    private var lastRumbleTriggerMs = 0L
    private var lastClickTriggerMs = 0L

    @Volatile
    private var isGameRumbleActive = false

    fun updateRumble(largeMotor: Int, smallMotor: Int) {
        val vib = vibrator ?: return
        if (!vib.hasVibrator()) return

        val clampedLarge = largeMotor.coerceIn(0, 255)
        val clampedSmall = smallMotor.coerceIn(0, 255)
        val scale = intensity.coerceIn(0f, 1f)

        // Blend heavy low-freq motor with light high-freq motor
        val blended = max(
            clampedLarge.toFloat(),
            clampedLarge * 0.75f + clampedSmall * 0.65f,
        ).coerceAtMost(255f)

        val now = SystemClock.elapsedRealtime()

        if (blended < 3f || scale <= 0.01f) {
            if (isGameRumbleActive || lastAppliedAmplitude > 0) {
                isGameRumbleActive = false
                lastAppliedAmplitude = 0
                cancelAll()
            }
            return
        }

        // Perceptual LRA boost curve so light game rumbles remain clearly tactile on Pixel 8 LRA
        val normalized = (blended / 255f).toDouble().pow(0.78).toFloat()
        val rawAmp = (32f + normalized * 223f) * scale
        val targetAmplitude = rawAmp.roundToInt().coerceIn(1, 255)

        isGameRumbleActive = true
        val ampDelta = abs(targetAmplitude - lastAppliedAmplitude)
        val elapsed = now - lastRumbleTriggerMs

        // Sustain continuously (1.5s window refreshed on change or every ~900ms, cancelled immediately on 0,0)
        if (ampDelta >= 10 || elapsed >= 900L || lastAppliedAmplitude == 0) {
            lastAppliedAmplitude = targetAmplitude
            lastRumbleTriggerMs = now
            val durationMs = 1500L
            val effect = if (hasAmplitudeControl) {
                VibrationEffect.createOneShot(durationMs, targetAmplitude)
            } else {
                VibrationEffect.createOneShot(
                    (durationMs * (targetAmplitude / 255f)).toLong().coerceIn(40L, 1500L),
                    VibrationEffect.DEFAULT_AMPLITUDE,
                )
            }
            vibrateWithAttributes(effect, isTouchClick = false)
        }
    }

    /**
     * Plays a crisp tactile click for mechanical keycap feedback when enabled.
     */
    fun triggerTactileClick() {
        if (!tactileClickEnabled || isGameRumbleActive) return
        val vib = vibrator ?: return
        if (!vib.hasVibrator()) return

        val now = SystemClock.elapsedRealtime()
        if (now - lastClickTriggerMs < 14L) return
        lastClickTriggerMs = now

        val effect = if (hasAmplitudeControl) {
            VibrationEffect.createOneShot(12L, 96)
        } else {
            VibrationEffect.createOneShot(12L, VibrationEffect.DEFAULT_AMPLITUDE)
        }
        vibrateWithAttributes(effect, isTouchClick = true)
    }

    /**
     * Plays a strong test pulse from Settings.
     */
    fun triggerTestPulse() {
        val vib = vibrator ?: return
        if (!vib.hasVibrator()) return
        val amp = (230f * intensity.coerceIn(0.25f, 1f)).roundToInt().coerceIn(32, 255)
        val effect = if (hasAmplitudeControl) {
            VibrationEffect.createOneShot(260L, amp)
        } else {
            VibrationEffect.createOneShot(260L, VibrationEffect.DEFAULT_AMPLITUDE)
        }
        vibrateWithAttributes(effect, isTouchClick = false)
    }

    fun stop() {
        isGameRumbleActive = false
        lastAppliedAmplitude = 0
        cancelAll()
    }

    private fun cancelAll() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && vibratorManager != null) {
                vibratorManager.cancel()
            } else {
                vibrator?.cancel()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun vibrateWithAttributes(effect: VibrationEffect, isTouchClick: Boolean) {
        runCatching {
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                    val attrs = (if (isTouchClick) touchVibrationAttrs else mediaVibrationAttrs)!!
                    if (vibratorManager != null) {
                        vibratorManager.vibrate(CombinedVibration.createParallel(effect), attrs)
                    } else {
                        vibrator?.vibrate(effect, attrs)
                    }
                }
                else -> {
                    vibrator?.vibrate(effect, legacyGameAudioAttrs)
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveVibrator(appContext: Context, mgr: VibratorManager?): Vibrator? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && mgr != null) {
                mgr.defaultVibrator
            } else {
                appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
        } catch (_: Throwable) {
            null
        }
    }
}
