package com.phonepad.ds4.data

import android.content.Context
import android.content.SharedPreferences
import com.phonepad.ds4.layout.SyncedLayoutSpec
import com.phonepad.ds4.layout.parseActiveLayoutResponse
import com.phonepad.ds4.protocol.PhonePadProtocol
import com.phonepad.ds4.sensors.CalibrationResult
import com.phonepad.ds4.sensors.ControllerLayout
import com.phonepad.ds4.sensors.GyroMode
import com.phonepad.ds4.sensors.ImuTracker
import java.security.SecureRandom

data class ControllerSettings(
    val controllerLayout: ControllerLayout = ControllerLayout.DS4_LANDSCAPE,
    val syncLayoutFromPc: Boolean = true,
    val wiiNunchukEnabled: Boolean = false,
    val antiDriftEnabled: Boolean = true,
    val gyroMode: GyroMode = GyroMode.STEAM_NATIVE,
    val gyroSensitivity: Float = 1.0f,
    val invertGyroX: Boolean = false,
    val invertGyroY: Boolean = false,
    val rumbleIntensity: Float = 0.85f,
    val analogDeadzone: Float = 0.06f,
    val invertTriggerSlider: Boolean = false,
    val tactileClickEnabled: Boolean = true,
    val gyroBiasX: Float = 0f,
    val gyroBiasY: Float = 0f,
    val gyroBiasZ: Float = 0f,
    val gyroNoiseX: Float = ImuTracker.DEFAULT_NOISE_FLOOR_RAD,
    val gyroNoiseY: Float = ImuTracker.DEFAULT_NOISE_FLOOR_RAD,
    val gyroNoiseZ: Float = ImuTracker.DEFAULT_NOISE_FLOOR_RAD,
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

    var lastHttpPort: Int
        get() = prefs.getInt(KEY_LAST_HTTP_PORT, PhonePadProtocol.DEFAULT_HTTP_PORT)
        set(value) {
            prefs.edit().putInt(KEY_LAST_HTTP_PORT, value.coerceIn(1, 65535)).apply()
        }

    fun saveCachedLayout(host: String, rev: Int, rawJson: String) {
        prefs.edit()
            .putString(KEY_CACHED_LAYOUT_HOST, host.trim())
            .putInt(KEY_CACHED_LAYOUT_REV, rev.coerceIn(0, 255))
            .putString(KEY_CACHED_LAYOUT_JSON, rawJson)
            .apply()
    }

    fun loadCachedLayoutForHost(host: String): Pair<Int, SyncedLayoutSpec>? {
        val cleanHost = host.trim()
        if (cleanHost.isEmpty()) return null
        val savedHost = prefs.getString(KEY_CACHED_LAYOUT_HOST, "") ?: ""
        if (!savedHost.equals(cleanHost, ignoreCase = true)) return null
        val raw = prefs.getString(KEY_CACHED_LAYOUT_JSON, null) ?: return null
        val parsed = parseActiveLayoutResponse(raw) ?: return null
        val savedRev = prefs.getInt(KEY_CACHED_LAYOUT_REV, parsed.first).coerceIn(0, 255)
        val effectiveRev = if (parsed.first > 0) parsed.first else savedRev
        return effectiveRev to parsed.second
    }

    fun loadSettings(): ControllerSettings {
        val layoutName = prefs.getString(KEY_CONTROLLER_LAYOUT, ControllerLayout.DS4_LANDSCAPE.name)
        val controllerLayout = runCatching { ControllerLayout.valueOf(layoutName ?: "") }
            .getOrDefault(ControllerLayout.DS4_LANDSCAPE)

        val modeName = prefs.getString(KEY_GYRO_MODE, GyroMode.STEAM_NATIVE.name)
        val gyroMode = runCatching { GyroMode.valueOf(modeName ?: "") }
            .getOrDefault(GyroMode.STEAM_NATIVE)

        return ControllerSettings(
            controllerLayout = controllerLayout,
            syncLayoutFromPc = prefs.getBoolean(KEY_SYNC_LAYOUT_FROM_PC, true),
            wiiNunchukEnabled = prefs.getBoolean(KEY_WII_NUNCHUK, false),
            antiDriftEnabled = prefs.getBoolean(KEY_ANTI_DRIFT, true),
            gyroMode = gyroMode,
            gyroSensitivity = prefs.getFloat(KEY_GYRO_SENS, 1.0f).coerceIn(0.25f, 3.0f),
            invertGyroX = prefs.getBoolean(KEY_INVERT_X, false),
            invertGyroY = prefs.getBoolean(KEY_INVERT_Y, false),
            rumbleIntensity = prefs.getFloat(KEY_RUMBLE_INTENSITY, 0.85f).coerceIn(0f, 1f),
            analogDeadzone = prefs.getFloat(KEY_ANALOG_DEADZONE, 0.06f).coerceIn(0f, 0.25f),
            invertTriggerSlider = prefs.getBoolean(KEY_INVERT_TRIGGER_SLIDER, false),
            tactileClickEnabled = prefs.getBoolean(KEY_TACTILE_CLICK, true),
            gyroBiasX = prefs.getFloat(KEY_BIAS_X, 0f),
            gyroBiasY = prefs.getFloat(KEY_BIAS_Y, 0f),
            gyroBiasZ = prefs.getFloat(KEY_BIAS_Z, 0f),
            gyroNoiseX = prefs.getFloat(KEY_NOISE_X, ImuTracker.DEFAULT_NOISE_FLOOR_RAD),
            gyroNoiseY = prefs.getFloat(KEY_NOISE_Y, ImuTracker.DEFAULT_NOISE_FLOOR_RAD),
            gyroNoiseZ = prefs.getFloat(KEY_NOISE_Z, ImuTracker.DEFAULT_NOISE_FLOOR_RAD),
        )
    }

    fun saveSettings(settings: ControllerSettings) {
        prefs.edit()
            .putString(KEY_CONTROLLER_LAYOUT, settings.controllerLayout.name)
            .putBoolean(KEY_SYNC_LAYOUT_FROM_PC, settings.syncLayoutFromPc)
            .putBoolean(KEY_WII_NUNCHUK, settings.wiiNunchukEnabled)
            .putBoolean(KEY_ANTI_DRIFT, settings.antiDriftEnabled)
            .putString(KEY_GYRO_MODE, settings.gyroMode.name)
            .putFloat(KEY_GYRO_SENS, settings.gyroSensitivity.coerceIn(0.25f, 3.0f))
            .putBoolean(KEY_INVERT_X, settings.invertGyroX)
            .putBoolean(KEY_INVERT_Y, settings.invertGyroY)
            .putFloat(KEY_RUMBLE_INTENSITY, settings.rumbleIntensity.coerceIn(0f, 1f))
            .putFloat(KEY_ANALOG_DEADZONE, settings.analogDeadzone.coerceIn(0f, 0.25f))
            .putBoolean(KEY_INVERT_TRIGGER_SLIDER, settings.invertTriggerSlider)
            .putBoolean(KEY_TACTILE_CLICK, settings.tactileClickEnabled)
            .putFloat(KEY_BIAS_X, settings.gyroBiasX)
            .putFloat(KEY_BIAS_Y, settings.gyroBiasY)
            .putFloat(KEY_BIAS_Z, settings.gyroBiasZ)
            .putFloat(KEY_NOISE_X, settings.gyroNoiseX)
            .putFloat(KEY_NOISE_Y, settings.gyroNoiseY)
            .putFloat(KEY_NOISE_Z, settings.gyroNoiseZ)
            .apply()
    }

    fun saveCalibration(result: CalibrationResult) {
        prefs.edit()
            .putFloat(KEY_BIAS_X, result.biasX)
            .putFloat(KEY_BIAS_Y, result.biasY)
            .putFloat(KEY_BIAS_Z, result.biasZ)
            .putFloat(KEY_NOISE_X, result.noiseFloorX)
            .putFloat(KEY_NOISE_Y, result.noiseFloorY)
            .putFloat(KEY_NOISE_Z, result.noiseFloorZ)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "phonepad_ds4_prefs"
        private const val KEY_CLIENT_ID = "client_id"
        private const val KEY_LAST_HOST = "last_host"
        private const val KEY_LAST_PORT = "last_port"
        private const val KEY_LAST_HTTP_PORT = "last_http_port"
        private const val KEY_CACHED_LAYOUT_HOST = "cached_layout_host"
        private const val KEY_CACHED_LAYOUT_REV = "cached_layout_rev"
        private const val KEY_CACHED_LAYOUT_JSON = "cached_layout_json"
        private const val KEY_CONTROLLER_LAYOUT = "controller_layout"
        private const val KEY_SYNC_LAYOUT_FROM_PC = "sync_layout_from_pc"
        private const val KEY_WII_NUNCHUK = "wii_nunchuk_enabled"
        private const val KEY_ANTI_DRIFT = "anti_drift_enabled"
        private const val KEY_GYRO_MODE = "gyro_mode"
        private const val KEY_GYRO_SENS = "gyro_sensitivity"
        private const val KEY_INVERT_X = "invert_gyro_x"
        private const val KEY_INVERT_Y = "invert_gyro_y"
        private const val KEY_RUMBLE_INTENSITY = "rumble_intensity"
        private const val KEY_ANALOG_DEADZONE = "analog_deadzone"
        private const val KEY_INVERT_TRIGGER_SLIDER = "invert_trigger_slider"
        private const val KEY_TACTILE_CLICK = "tactile_click"
        private const val KEY_BIAS_X = "gyro_bias_x"
        private const val KEY_BIAS_Y = "gyro_bias_y"
        private const val KEY_BIAS_Z = "gyro_bias_z"
        private const val KEY_NOISE_X = "gyro_noise_x"
        private const val KEY_NOISE_Y = "gyro_noise_y"
        private const val KEY_NOISE_Z = "gyro_noise_z"
    }
}
