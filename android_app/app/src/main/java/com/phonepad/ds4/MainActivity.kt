package com.phonepad.ds4

import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.phonepad.ds4.data.ControllerSettings
import com.phonepad.ds4.data.PhonePadPrefs
import com.phonepad.ds4.haptics.RumbleEngine
import com.phonepad.ds4.network.LanHostDiscoverer
import com.phonepad.ds4.network.UdpGamepadClient
import com.phonepad.ds4.protocol.PhonePadProtocol
import com.phonepad.ds4.sensors.ControllerLayout
import com.phonepad.ds4.sensors.ImuTracker
import com.phonepad.ds4.ui.ConnectScreen
import com.phonepad.ds4.ui.ControllerScreen
import com.phonepad.ds4.ui.SettingsSheet
import com.phonepad.ds4.ui.theme.PhonePadTheme

class MainActivity : ComponentActivity() {

    private lateinit var prefs: PhonePadPrefs
    private lateinit var rumbleEngine: RumbleEngine
    private lateinit var imuTracker: ImuTracker
    private lateinit var discoverer: LanHostDiscoverer
    private lateinit var udpClient: UdpGamepadClient
    private lateinit var displayManager: DisplayManager

    private var inControllerMode by mutableStateOf(false)
    private var showSettings by mutableStateOf(false)
    private var settingsState by mutableStateOf(ControllerSettings())
    private var statusBanner by mutableStateOf<String?>(null)

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            updateDisplayRotation()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        prefs = PhonePadPrefs(this)
        settingsState = prefs.loadSettings()

        rumbleEngine = RumbleEngine(this).apply {
            intensity = settingsState.rumbleIntensity
            tactileClickEnabled = settingsState.tactileClickEnabled
        }

        imuTracker = ImuTracker(
            context = this,
            initialBiasX = settingsState.gyroBiasX,
            initialBiasY = settingsState.gyroBiasY,
            initialBiasZ = settingsState.gyroBiasZ,
            initialNoiseX = settingsState.gyroNoiseX,
            initialNoiseY = settingsState.gyroNoiseY,
            initialNoiseZ = settingsState.gyroNoiseZ,
            onCalibrationComplete = { result ->
                prefs.saveCalibration(result)
                runOnUiThread {
                    settingsState = settingsState.copy(
                        gyroBiasX = result.biasX,
                        gyroBiasY = result.biasY,
                        gyroBiasZ = result.biasZ,
                        gyroNoiseX = result.noiseFloorX,
                        gyroNoiseY = result.noiseFloorY,
                        gyroNoiseZ = result.noiseFloorZ,
                    )
                }
            },
        ).apply {
            controllerLayout = settingsState.controllerLayout
            antiDriftEnabled = settingsState.antiDriftEnabled
            gyroMode = settingsState.gyroMode
            gyroSensitivity = settingsState.gyroSensitivity
            invertGyroX = settingsState.invertGyroX
            invertGyroY = settingsState.invertGyroY
        }

        discoverer = LanHostDiscoverer(this)
        udpClient = UdpGamepadClient(
            context = this,
            clientId = prefs.clientId,
            imuTracker = imuTracker,
            rumbleEngine = rumbleEngine,
            onLayoutSynced = { host, rev, rawJson ->
                prefs.saveCachedLayout(host, rev, rawJson)
            },
        )

        displayManager = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        displayManager.registerDisplayListener(displayListener, Handler(Looper.getMainLooper()))
        updateDisplayRotation()

        // Handle phonepad:// deep link if launched from QR / browser
        handlePairingIntent(intent)

        val initialHostString = if (prefs.lastHost.isNotBlank()) {
            "${prefs.lastHost}:${prefs.lastPort}"
        } else {
            ""
        }

        setContent {
            PhonePadTheme {
                val hosts by discoverer.hosts.collectAsState()
                val scanning by discoverer.isScanning.collectAsState()
                val telemetry by udpClient.telemetry.collectAsState()
                val syncedLayout by udpClient.syncedLayout.collectAsState()
                val syncedLayoutRev by udpClient.syncedLayoutRev.collectAsState()
                val calStatus by imuTracker.calibrationStatus.collectAsState()

                val effectiveImuLayout = if (settingsState.syncLayoutFromPc && syncedLayout != null) {
                    if (syncedLayout!!.isWiiImuProfile) {
                        ControllerLayout.WII_PORTRAIT
                    } else {
                        ControllerLayout.DS4_LANDSCAPE
                    }
                } else {
                    settingsState.controllerLayout
                }

                LaunchedEffect(effectiveImuLayout) {
                    imuTracker.controllerLayout = effectiveImuLayout
                }

                LaunchedEffect(inControllerMode, showSettings) {
                    if (inControllerMode) {
                        discoverer.stop()
                        imuTracker.start()
                    } else if (showSettings) {
                        // Keep IMU live while Settings is open so live gyro Hz & calibration work from lobby
                        imuTracker.start()
                        discoverer.start()
                    } else {
                        imuTracker.stop()
                        discoverer.start()
                    }
                }

                if (inControllerMode) {
                    ControllerScreen(
                        telemetry = telemetry,
                        settings = settingsState,
                        calibrationStatus = calStatus,
                        syncedLayout = syncedLayout,
                        syncedLayoutRev = syncedLayoutRev,
                        onInputChanged = { dpad, buttons, special, lx, ly, rx, ry, l2, r2,
                            f1Active, f1Id, f1X, f1Y, f2Active, f2Id, f2X, f2Y ->
                            udpClient.updateTouchState(
                                dpad, buttons, special,
                                lx, ly, rx, ry, l2, r2,
                                f1Active, f1Id, f1X, f1Y,
                                f2Active, f2Id, f2X, f2Y,
                            )
                        },
                        onTactileClick = { rumbleEngine.triggerTactileClick() },
                        onToggleNunchuk = {
                            applySettings(
                                settingsState.copy(
                                    wiiNunchukEnabled = !settingsState.wiiNunchukEnabled,
                                ),
                            )
                        },
                        onOpenSettings = { showSettings = true },
                        onDisconnect = {
                            val err = telemetry.errorMessage
                            disconnectToLobby(err)
                        },
                    )
                } else {
                    ConnectScreen(
                        discoveredHosts = hosts,
                        isScanning = scanning,
                        initialHostInput = initialHostString,
                        clientId = prefs.clientId,
                        settings = settingsState,
                        statusBanner = statusBanner,
                        onSelectLayout = { layout ->
                            applySettings(settingsState.copy(controllerLayout = layout))
                        },
                        onConnect = { host, port, httpPort ->
                            connectToHost(host, port, httpPort)
                        },
                        onOpenSettings = { showSettings = true },
                    )
                }

                if (showSettings) {
                    SettingsSheet(
                        settings = settingsState,
                        calibrationStatus = calStatus,
                        hasGyro = imuTracker.hasGyro,
                        gyroSourceLabel = imuTracker.gyroSource.label,
                        isVirtualGyro = imuTracker.isVirtualGyro,
                        syncedLayout = syncedLayout,
                        syncedLayoutRev = syncedLayoutRev,
                        onUpdateSettings = { updated ->
                            applySettings(updated)
                        },
                        onCalibrateGyro = {
                            imuTracker.startCalibration()
                        },
                        onTestRumble = {
                            rumbleEngine.triggerTestPulse()
                        },
                        onDismiss = { showSettings = false },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handlePairingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        updateDisplayRotation()
        if (inControllerMode) {
            imuTracker.start()
        } else {
            discoverer.start()
        }
    }

    override fun onPause() {
        super.onPause()
        discoverer.stop()
        if (!inControllerMode) {
            imuTracker.stop()
        }
        rumbleEngine.stop()
    }

    override fun onDestroy() {
        super.onDestroy()
        runCatching { displayManager.unregisterDisplayListener(displayListener) }
        discoverer.stop()
        imuTracker.stop()
        udpClient.disconnect()
        rumbleEngine.stop()
    }

    private fun handlePairingIntent(intent: Intent?) {
        val dataStr = intent?.dataString ?: return
        val parsed = PhonePadProtocol.parsePairingUri(dataStr) ?: return
        val httpPort = if (parsed.host.equals(prefs.lastHost, ignoreCase = true)) {
            prefs.lastHttpPort
        } else {
            PhonePadProtocol.DEFAULT_HTTP_PORT
        }
        connectToHost(parsed.host, parsed.port, httpPort)
    }

    private fun connectToHost(
        host: String,
        port: Int,
        httpPort: Int = PhonePadProtocol.DEFAULT_HTTP_PORT,
    ) {
        statusBanner = null
        prefs.lastHost = host
        prefs.lastPort = port
        prefs.lastHttpPort = httpPort
        updateDisplayRotation()
        val cached = prefs.loadCachedLayoutForHost(host)
        udpClient.connect(
            host = host,
            port = port,
            httpPort = httpPort,
            cachedLayoutRev = cached?.first ?: 0,
            cachedLayout = cached?.second,
        )
        inControllerMode = true
    }

    private fun disconnectToLobby(banner: String?) {
        udpClient.disconnect()
        inControllerMode = false
        statusBanner = banner
    }

    private fun applySettings(updated: ControllerSettings) {
        settingsState = updated
        prefs.saveSettings(updated)
        val activeSynced = if (updated.syncLayoutFromPc) udpClient.syncedLayout.value else null
        imuTracker.controllerLayout = if (activeSynced != null) {
            if (activeSynced.isWiiImuProfile) ControllerLayout.WII_PORTRAIT
            else ControllerLayout.DS4_LANDSCAPE
        } else {
            updated.controllerLayout
        }
        imuTracker.antiDriftEnabled = updated.antiDriftEnabled
        imuTracker.gyroMode = updated.gyroMode
        imuTracker.gyroSensitivity = updated.gyroSensitivity
        imuTracker.invertGyroX = updated.invertGyroX
        imuTracker.invertGyroY = updated.invertGyroY
        rumbleEngine.intensity = updated.rumbleIntensity
        rumbleEngine.tactileClickEnabled = updated.tactileClickEnabled
    }

    @Suppress("DEPRECATION")
    private fun updateDisplayRotation() {
        val rot = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display?.rotation ?: Surface.ROTATION_90
        } else {
            windowManager.defaultDisplay?.rotation ?: Surface.ROTATION_90
        }
        imuTracker.displayRotation = rot
    }
}
