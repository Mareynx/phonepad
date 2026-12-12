package com.phonepad.ds4.ui

import android.app.Activity
import android.content.pm.ActivityInfo
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.phonepad.ds4.data.ControllerSettings
import com.phonepad.ds4.layout.SyncedLayoutSpec
import com.phonepad.ds4.network.ConnectionTelemetry
import com.phonepad.ds4.sensors.CalibrationStatus
import com.phonepad.ds4.sensors.ControllerLayout
import com.phonepad.ds4.sensors.GyroMode
import com.phonepad.ds4.ui.theme.MonoTelemetryStyle
import com.phonepad.ds4.ui.theme.PhonePadColors
import java.util.Locale

@Composable
fun ControllerScreen(
    telemetry: ConnectionTelemetry,
    settings: ControllerSettings,
    calibrationStatus: CalibrationStatus,
    syncedLayout: SyncedLayoutSpec? = null,
    syncedLayoutRev: Int = 0,
    onInputChanged: (
        dpad: Int,
        buttonMask: Int,
        special: Int,
        lx: Int,
        ly: Int,
        rx: Int,
        ry: Int,
        l2: Int,
        r2: Int,
        f1Active: Boolean,
        f1Id: Int,
        f1X: Int,
        f1Y: Int,
        f2Active: Boolean,
        f2Id: Int,
        f2X: Int,
        f2Y: Int,
    ) -> Unit,
    onTactileClick: () -> Unit,
    onToggleNunchuk: () -> Unit,
    onOpenSettings: () -> Unit,
    onDisconnect: () -> Unit,
) {
    val context = LocalContext.current
    var showDisconnectDialog by remember { mutableStateOf(false) }
    val activeSyncedLayout = if (settings.syncLayoutFromPc) syncedLayout else null
    val useSyncedLayout = activeSyncedLayout != null
    val isWiiMode = !useSyncedLayout && settings.controllerLayout == ControllerLayout.WII_PORTRAIT
    val lockPortrait = if (activeSyncedLayout != null) {
        activeSyncedLayout.isPortrait
    } else {
        settings.controllerLayout == ControllerLayout.WII_PORTRAIT
    }

    BackHandler {
        showDisconnectDialog = true
    }

    // Keep screen on + immersive edge-to-edge fullscreen for the entire controller session.
    DisposableEffect(Unit) {
        val activity = context as? Activity
        val window = activity?.window
        if (activity != null && window != null) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            WindowCompat.setDecorFitsSystemWindows(window, false)
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }

        onDispose {
            if (activity != null && window != null) {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                val controller = WindowCompat.getInsetsController(window, window.decorView)
                controller.show(WindowInsetsCompat.Type.systemBars())
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
        }
    }

    // Dynamically lock fixed orientation per active layout (never sensor-rotates).
    LaunchedEffect(lockPortrait) {
        val activity = context as? Activity
        val window = activity?.window
        if (activity != null && window != null) {
            activity.requestedOrientation = if (lockPortrait) {
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            } else {
                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            }
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(PhonePadColors.WarmObsidian),
    ) {
        if (activeSyncedLayout != null) {
            // Full-bleed raw multi-touch PC-synced custom YAML controller surface
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    CustomLayoutTouchView(ctx).apply {
                        analogDeadzone = settings.analogDeadzone
                        invertTriggerSlider = settings.invertTriggerSlider
                        layoutSpec = activeSyncedLayout
                        setLightbarColor(telemetry.ledR, telemetry.ledG, telemetry.ledB)
                        this.onInputChanged = onInputChanged
                        this.onTactileClick = onTactileClick
                    }
                },
                update = { view ->
                    view.analogDeadzone = settings.analogDeadzone
                    view.invertTriggerSlider = settings.invertTriggerSlider
                    view.layoutSpec = activeSyncedLayout
                    view.setLightbarColor(telemetry.ledR, telemetry.ledG, telemetry.ledB)
                    view.onInputChanged = onInputChanged
                    view.onTactileClick = onTactileClick
                },
            )
        } else if (isWiiMode) {
            // Full-bleed raw multi-touch Portrait Wii Remote (emits DS4 internally)
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WiiRemoteTouchView(ctx).apply {
                        analogDeadzone = settings.analogDeadzone
                        nunchukEnabled = settings.wiiNunchukEnabled
                        updateVisualTelemetry(
                            telemetry.slotIndex,
                            telemetry.ledR,
                            telemetry.ledG,
                            telemetry.ledB,
                            telemetry.largeMotor,
                            telemetry.smallMotor,
                        )
                        this.onInputChanged = onInputChanged
                        this.onTactileClick = onTactileClick
                    }
                },
                update = { view ->
                    view.analogDeadzone = settings.analogDeadzone
                    view.nunchukEnabled = settings.wiiNunchukEnabled
                    view.updateVisualTelemetry(
                        telemetry.slotIndex,
                        telemetry.ledR,
                        telemetry.ledG,
                        telemetry.ledB,
                        telemetry.largeMotor,
                        telemetry.smallMotor,
                    )
                    view.onInputChanged = onInputChanged
                    view.onTactileClick = onTactileClick
                },
            )
        } else {
            // Full-bleed raw multi-touch DS4 controller surface
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    GamepadTouchView(ctx).apply {
                        analogDeadzone = settings.analogDeadzone
                        invertTriggerSlider = settings.invertTriggerSlider
                        setLightbarColor(telemetry.ledR, telemetry.ledG, telemetry.ledB)
                        listener = object : GamepadTouchView.Listener {
                            override fun onInputChanged(
                                dpad: Int,
                                buttonMask: Int,
                                special: Int,
                                lx: Int,
                                ly: Int,
                                rx: Int,
                                ry: Int,
                                l2: Int,
                                r2: Int,
                                f1Active: Boolean,
                                f1Id: Int,
                                f1X: Int,
                                f1Y: Int,
                                f2Active: Boolean,
                                f2Id: Int,
                                f2X: Int,
                                f2Y: Int,
                            ) {
                                onInputChanged(
                                    dpad, buttonMask, special,
                                    lx, ly, rx, ry, l2, r2,
                                    f1Active, f1Id, f1X, f1Y,
                                    f2Active, f2Id, f2X, f2Y,
                                )
                            }

                            override fun onTactileClick() {
                                onTactileClick()
                            }
                        }
                    }
                },
                update = { view ->
                    view.analogDeadzone = settings.analogDeadzone
                    view.invertTriggerSlider = settings.invertTriggerSlider
                    view.setLightbarColor(telemetry.ledR, telemetry.ledG, telemetry.ledB)
                },
            )
        }

        // Minimal translucent top-center telemetry pill (strictly out of thumb zones)
        val ledColor = Color(telemetry.ledR, telemetry.ledG, telemetry.ledB)
        val slotLabel = when {
            telemetry.kicked -> "KICKED"
            telemetry.slotsFull -> "FULL"
            telemetry.connected && telemetry.slotIndex >= 0 -> "P${telemetry.slotIndex + 1}"
            else -> "SYNC"
        }
        val rttText = if (telemetry.connected && telemetry.rttMs >= 0f) {
            String.format(Locale.US, "%.0fms", telemetry.rttMs)
        } else {
            "--ms"
        }
        val rttColor = when {
            telemetry.kicked || telemetry.slotsFull -> PhonePadColors.CrimsonCoral
            !telemetry.connected -> PhonePadColors.AmberSignal
            else -> PhonePadColors.latencyColor(telemetry.rttMs)
        }

        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 6.dp)
                .height(28.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xD9181A1E))
                .border(1.dp, PhonePadColors.HairlineEngraving, RoundedCornerShape(14.dp))
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Synced lightbar LED indicator
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(if (telemetry.connected) ledColor else PhonePadColors.AmberSignal),
            )

            // Player slot + latency readout
            Text(
                text = "$slotLabel · $rttText",
                style = MonoTelemetryStyle.copy(
                    fontSize = 11.sp,
                    color = rttColor,
                ),
            )

            // Active PC-synced layout pill OR local Wii / gyro badge
            if (activeSyncedLayout != null) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color(0x222DD4BF))
                        .border(1.dp, Color(0x552DD4BF), RoundedCornerShape(4.dp))
                        .padding(horizontal = 6.dp, vertical = 1.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(PhonePadColors.MintPhosphor),
                    )
                    Text(
                        text = "PC",
                        style = MonoTelemetryStyle.copy(
                            fontSize = 8.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = PhonePadColors.MintPhosphor,
                        ),
                    )
                    Text(
                        text = activeSyncedLayout.hudBadgeName,
                        style = MonoTelemetryStyle.copy(
                            fontSize = 9.sp,
                            color = PhonePadColors.TextPrimary,
                        ),
                    )
                }
                if (activeSyncedLayout.isWiiImuProfile && settings.antiDriftEnabled && calibrationStatus.zuptActive) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color(0x262DD4BF))
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    ) {
                        Text(
                            text = "0-DRIFT",
                            style = MonoTelemetryStyle.copy(
                                fontSize = 8.5.sp,
                                color = PhonePadColors.MintPhosphor,
                            ),
                        )
                    }
                }
            } else if (isWiiMode) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(
                            if (settings.wiiNunchukEnabled) PhonePadColors.SignalVermilionDim
                            else PhonePadColors.RecessedWell,
                        )
                        .border(
                            width = 1.dp,
                            color = if (settings.wiiNunchukEnabled) PhonePadColors.SignalVermilion
                            else PhonePadColors.HairlineEngraving,
                            shape = RoundedCornerShape(4.dp),
                        )
                        .clickable { onToggleNunchuk() }
                        .padding(horizontal = 6.dp, vertical = 1.dp),
                ) {
                    Text(
                        text = if (settings.wiiNunchukEnabled) "+NUNCHUK" else "WII",
                        style = MonoTelemetryStyle.copy(
                            fontSize = 9.sp,
                            color = if (settings.wiiNunchukEnabled) PhonePadColors.SignalVermilion
                            else PhonePadColors.TextSecondary,
                        ),
                    )
                }
                if (settings.antiDriftEnabled && calibrationStatus.zuptActive) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color(0x262DD4BF))
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    ) {
                        Text(
                            text = "0-DRIFT",
                            style = MonoTelemetryStyle.copy(
                                fontSize = 8.5.sp,
                                color = PhonePadColors.MintPhosphor,
                            ),
                        )
                    }
                }
            } else if (settings.gyroMode != GyroMode.STEAM_NATIVE) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(PhonePadColors.SignalVermilionDim)
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                ) {
                    Text(
                        text = settings.gyroMode.shortLabel,
                        style = MonoTelemetryStyle.copy(
                            fontSize = 9.sp,
                            color = PhonePadColors.SignalVermilion,
                        ),
                    )
                }
            }

            // Hairline separator
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(14.dp)
                    .background(PhonePadColors.HairlineEngraving),
            )

            // Settings gear trigger
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .clickable { onOpenSettings() },
                contentAlignment = Alignment.Center,
            ) {
                GearIcon(
                    color = PhonePadColors.TextSecondary,
                    modifier = Modifier.size(14.dp),
                )
            }

            // Disconnect trigger
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .clickable { showDisconnectDialog = true },
                contentAlignment = Alignment.Center,
            ) {
                DisconnectPowerIcon(
                    color = PhonePadColors.CrimsonCoral,
                    modifier = Modifier.size(13.dp),
                )
            }
        }

        // Non-intrusive alert pill at bottom-center if kicked or slots full
        if (telemetry.kicked || telemetry.slotsFull) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 14.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xEE181A1E))
                    .border(1.dp, PhonePadColors.CrimsonCoral, RoundedCornerShape(10.dp))
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = telemetry.errorMessage ?: "Disconnected",
                    style = MonoTelemetryStyle.copy(
                        fontSize = 11.sp,
                        color = PhonePadColors.CrimsonCoral,
                    ),
                )
                OutlinedButton(
                    onClick = onDisconnect,
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(1.dp, PhonePadColors.CrimsonCoral),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        horizontal = 10.dp,
                        vertical = 2.dp,
                    ),
                ) {
                    Text(
                        text = "EXIT",
                        style = MonoTelemetryStyle.copy(
                            fontSize = 10.sp,
                            color = PhonePadColors.TextPrimary,
                        ),
                    )
                }
            }
        }
    }

    if (showDisconnectDialog) {
        DisconnectConfirmDialog(
            hostLabel = "${telemetry.host}:${telemetry.port}",
            onConfirm = {
                showDisconnectDialog = false
                onDisconnect()
            },
            onDismiss = { showDisconnectDialog = false },
        )
    }
}

@Composable
private fun DisconnectConfirmDialog(
    hostLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = PhonePadColors.MachinedCharcoal,
            border = BorderStroke(1.dp, PhonePadColors.HairlineEngraving),
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "DISCONNECT CONTROLLER?",
                    style = MonoTelemetryStyle.copy(
                        fontSize = 13.sp,
                        letterSpacing = 1.4.sp,
                    ),
                )
                Text(
                    text = "This releases your virtual DS4 slot on $hostLabel.",
                    fontSize = 12.sp,
                    color = PhonePadColors.TextSecondary,
                )
                Spacer(Modifier.height(4.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.align(Alignment.End),
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, PhonePadColors.HairlineEngraving),
                    ) {
                        Text(
                            text = "CANCEL",
                            style = MonoTelemetryStyle.copy(
                                fontSize = 11.sp,
                                color = PhonePadColors.TextSecondary,
                            ),
                        )
                    }
                    Button(
                        onClick = onConfirm,
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = PhonePadColors.CrimsonCoral,
                            contentColor = PhonePadColors.WarmObsidian,
                        ),
                    ) {
                        Text(
                            text = "DISCONNECT",
                            style = MonoTelemetryStyle.copy(
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = PhonePadColors.WarmObsidian,
                            ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DisconnectPowerIcon(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val stroke = size.minDimension * 0.14f
        val pad = stroke
        drawArc(
            color = color,
            startAngle = -55f,
            sweepAngle = 290f,
            useCenter = false,
            topLeft = Offset(pad, pad),
            size = androidx.compose.ui.geometry.Size(size.width - pad * 2f, size.height - pad * 2f),
            style = androidx.compose.ui.graphics.drawscope.Stroke(
                width = stroke,
                cap = StrokeCap.Round,
            ),
        )
        drawLine(
            color = color,
            start = Offset(size.width * 0.5f, pad * 0.5f),
            end = Offset(size.width * 0.5f, size.height * 0.48f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}
