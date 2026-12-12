package com.phonepad.ds4.data

import android.content.Context
import android.content.SharedPreferences
import com.phonepad.ds4.protocol.PhonePadProtocol
import com.phonepad.ds4.sensors.GyroMode
import java.security.SecureRandom

data class ControllerSettings(
    val gyroMode: GyroMode = GyroMode.STEAM_NATIVE,
    val gyroSensitivity: Float = 1.0f,
    val invertGyroX: Boolean = false,
    val invertGyroY: Boolean = false,
    val rumbleIntensity: Float = 0.85f,
    val analogDeadzone: Float = 0.06f,
    val tactileClickEnabled: Boolean = true,
    val gyroBiasX: Float = 0f,
    val gyroBiasY: Float = 0f,
    val gyroBiasZ: Float = 0f,
)

class PhonePadPrefs(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    val clientId: Int
        get() {
            var existing = prefs.getInt(KEY_CLIENT_ID, 0)
            if (existing == 0) {
                val rng = SecureRandom()
                while (existing == 0) {
                    existing = rng.nextInt()
                }
                prefs.edit().putInt(KEY_CLIENT_ID, existing).apply()
            }
            return existing
        }

    var lastHost: String
        get() = prefs.getString(KEY_LAST_HOST, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_LAST_HOST, value.trim()).apply()
        }

    var lastPort: Int
        get() = prefs.getInt(KEY_LAST_PORT, PhonePadProtocol.DEFAULT_GAMEPAD_PORT)
        set(value) {
            prefs.edit().putInt(KEY_LAST_PORT, value.coerceIn(1, 65535)).apply()
        }

    fun loadSettings(): ControllerSettings {
        val modeName = prefs.getString(KEY_GYRO_MODE, GyroMode.STEAM_NATIVE.name)
        val gyroMode = runCatching { GyroMode.valueOf(modeName ?: "") }
            .getOrDefault(GyroMode.STEAM_NATIVE)

        return ControllerSettings(
            gyroMode = gyroMode,
            gyroSensitivity = prefs.getFloat(KEY_GYRO_SENS, 1.0f).coerceIn(0.25f, 3.0f),
            invertGyroX = prefs.getBoolean(KEY_INVERT_X, false),
            invertGyroY = prefs.getBoolean(KEY_INVERT_Y, false),
            rumbleIntensity = prefs.getFloat(KEY_RUMBLE_INTENSITY, 0.85f).coerceIn(0f, 1f),
            analogDeadzone = prefs.getFloat(KEY_ANALOG_DEADZONE, 0.06f).coerceIn(0f, 0.25f),
            tactileClickEnabled = prefs.getBoolean(KEY_TACTILE_CLICK, true),
            gyroBiasX = prefs.getFloat(KEY_BIAS_X, 0f),
            gyroBiasY = prefs.getFloat(KEY_BIAS_Y, 0f),
            gyroBiasZ = prefs.getFloat(KEY_BIAS_Z, 0f),
        )
    }

    fun saveSettings(settings: ControllerSettings) {
        prefs.edit()
            .putString(KEY_GYRO_MODE, settings.gyroMode.name)
            .putFloat(KEY_GYRO_SENS, settings.gyroSensitivity.coerceIn(0.25f, 3.0f))
            .putBoolean(KEY_INVERT_X, settings.invertGyroX)
            .putBoolean(KEY_INVERT_Y, settings.invertGyroY)
            .putFloat(KEY_RUMBLE_INTENSITY, settings.rumbleIntensity.coerceIn(0f, 1f))
            .putFloat(KEY_ANALOG_DEADZONE, settings.analogDeadzone.coerceIn(0f, 0.25f))
            .putBoolean(KEY_TACTILE_CLICK, settings.tactileClickEnabled)
            .putFloat(KEY_BIAS_X, settings.gyroBiasX)
            .putFloat(KEY_BIAS_Y, settings.gyroBiasY)
            .putFloat(KEY_BIAS_Z, settings.gyroBiasZ)
            .apply()
    }

    fun saveGyroBias(bx: Float, by: Float, bz: Float) {
        prefs.edit()
            .putFloat(KEY_BIAS_X, bx)
            .putFloat(KEY_BIAS_Y, by)
            .putFloat(KEY_BIAS_Z, bz)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "phonepad_ds4_prefs"
        private const val KEY_CLIENT_ID = "client_id"
        private const val KEY_LAST_HOST = "last_host"
        private const val KEY_LAST_PORT = "last_port"
        private const val KEY_GYRO_MODE = "gyro_mode"
        private const val KEY_GYRO_SENS = "gyro_sensitivity"
        private const val KEY_INVERT_X = "invert_gyro_x"
        private const val KEY_INVERT_Y = "invert_gyro_y"
        private const val KEY_RUMBLE_INTENSITY = "rumble_intensity"
        private const val KEY_ANALOG_DEADZONE = "analog_deadzone"
        private const val KEY_TACTILE_CLICK = "tactile_click"
        private const val KEY_BIAS_X = "gyro_bias_x"
        private const val KEY_BIAS_Y = "gyro_bias_y"
        private const val KEY_BIAS_Z = "gyro_bias_z"
    }
}
