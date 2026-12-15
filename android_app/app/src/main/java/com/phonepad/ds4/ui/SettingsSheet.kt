package com.phonepad.ds4.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.phonepad.ds4.data.ControllerSettings
import com.phonepad.ds4.layout.SyncedLayoutSpec
import com.phonepad.ds4.sensors.CalibrationStatus
import com.phonepad.ds4.sensors.ControllerLayout
import com.phonepad.ds4.sensors.GyroMode
import com.phonepad.ds4.ui.theme.MonoTelemetryStyle
import com.phonepad.ds4.ui.theme.PhonePadColors
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun SettingsSheet(
    settings: ControllerSettings,
    calibrationStatus: CalibrationStatus,
    hasGyro: Boolean,
    gyroSourceLabel: String = "Hardware MEMS Gyro",
    isVirtualGyro: Boolean = false,
    syncedLayout: SyncedLayoutSpec? = null,
    syncedLayoutRev: Int = 0,
    onUpdateSettings: (ControllerSettings) -> Unit,
    onCalibrateGyro: () -> Unit,
    onTestRumble: () -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .padding(horizontal = 16.dp, vertical = 14.dp)
                .widthIn(max = 540.dp)
                .fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = PhonePadColors.MachinedCharcoal,
            border = BorderStroke(1.dp, PhonePadColors.HairlineEngraving),
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(18.dp),
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(PhonePadColors.SignalVermilion),
                        )
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "HARDWARE CONFIG",
                                style = MonoTelemetryStyle.copy(
                                    fontSize = 14.sp,
                                    letterSpacing = 1.6.sp,
                                    color = PhonePadColors.TextPrimary,
                                ),
                            )
                            Text(
                                text = "IMU · HAPTICS · STICK RESPONSE",
                                style = MonoTelemetryStyle.copy(
                                    fontSize = 10.sp,
                                    letterSpacing = 1.1.sp,
                                    color = PhonePadColors.TextEngraved,
                                ),
                            )
                        }
                    }

                    OutlinedButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, PhonePadColors.HairlineEngraving),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = PhonePadColors.TextPrimary,
                        ),
                    ) {
                        Text(
                            text = "DONE",
                            style = MonoTelemetryStyle.copy(fontSize = 11.sp),
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))
                HorizontalDivider(color = PhonePadColors.HairlineEngraving)
                Spacer(Modifier.height(14.dp))

                // --- CONTROLLER LAYOUT ---
                SectionLabel("CONTROLLER UI LAYOUT (INTERNAL DS4)")
                Spacer(Modifier.height(8.dp))

                ToggleTile(
                    modifier = Modifier.fillMaxWidth(),
                    label = "SYNC LAYOUT FROM PC HUB",
                    checked = settings.syncLayoutFromPc,
                    onCheckedChange = { onUpdateSettings(settings.copy(syncLayoutFromPc = it)) },
                )

                if (settings.syncLayoutFromPc) {
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(PhonePadColors.RecessedWell)
                            .border(
                                1.dp,
                                if (syncedLayout != null) PhonePadColors.MintPhosphor.copy(alpha = 0.45f)
                                else PhonePadColors.HairlineEngraving,
                                RoundedCornerShape(8.dp),
                            )
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(
                                    if (syncedLayout != null) PhonePadColors.MintPhosphor
                                    else PhonePadColors.TextEngraved,
                                ),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (syncedLayout != null) {
                                    "SYNCED · ${syncedLayout.name.uppercase(Locale.US)}"
                                } else {
                                    "AUTO-SYNC ARMED"
                                },
                                style = MonoTelemetryStyle.copy(
                                    fontSize = 10.sp,
                                    color = if (syncedLayout != null) PhonePadColors.MintPhosphor
                                    else PhonePadColors.TextSecondary,
                                ),
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = if (syncedLayout != null) {
                                    val orient = if (syncedLayout.isPortrait) "Portrait" else "Landscape"
                                    val imu = if (syncedLayout.isWiiImuProfile) "Wii IMU" else "DS4 IMU"
                                    "Rev #$syncedLayoutRev · $orient · $imu · ${syncedLayout.controls.size} controls"
                                } else {
                                    "Uses active YAML layout from PC Hub; falls back to local layout below when offline."
                                },
                                fontSize = 10.sp,
                                lineHeight = 13.sp,
                                color = PhonePadColors.TextSecondary,
                            )
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ControllerLayout.entries.forEach { layout ->
                        val selected = settings.controllerLayout == layout
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    if (selected) PhonePadColors.SignalVermilionDim
                                    else PhonePadColors.RecessedWell,
                                )
                                .border(
                                    width = 1.dp,
                                    color = if (selected) PhonePadColors.SignalVermilion
                                    else PhonePadColors.HairlineEngraving,
                                    shape = RoundedCornerShape(8.dp),
                                )
                                .clickable {
                                    onUpdateSettings(settings.copy(controllerLayout = layout))
                                }
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = layout.shortLabel,
                                    style = MonoTelemetryStyle.copy(
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (selected) PhonePadColors.SignalVermilion
                                        else PhonePadColors.TextPrimary,
                                    ),
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = if (layout == ControllerLayout.WII_PORTRAIT) "Portrait · Dolphin"
                                    else "Landscape · DS4",
                                    fontSize = 10.sp,
                                    color = PhonePadColors.TextSecondary,
                                )
                            }
                        }
                    }
                }

                if (settings.controllerLayout == ControllerLayout.WII_PORTRAIT) {
                    Spacer(Modifier.height(10.dp))
                    ToggleTile(
                        modifier = Modifier.fillMaxWidth(),
                        label = "WII NUNCHUK EXTENSION (STICK · C · Z)",
                        checked = settings.wiiNunchukEnabled,
                        onCheckedChange = { onUpdateSettings(settings.copy(wiiNunchukEnabled = it)) },
                    )
                    Spacer(Modifier.height(8.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(PhonePadColors.RecessedWell)
                            .border(1.dp, PhonePadColors.HairlineEngraving, RoundedCornerShape(8.dp))
                            .padding(10.dp),
                    ) {
                        Text(
                            text = "DOLPHIN SDL/DS4 MAPPING REFERENCE",
                            style = MonoTelemetryStyle.copy(
                                fontSize = 10.sp,
                                color = PhonePadColors.MintPhosphor,
                            ),
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = "A=Cross · B=R2 · 1=Square · 2=Circle · -=Share · +=Options · HOME=PS · Recenter=R3 · Nunchuk=L-Stick/L1/L2",
                            fontSize = 10.sp,
                            lineHeight = 14.sp,
                            color = PhonePadColors.TextSecondary,
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))
                HorizontalDivider(color = PhonePadColors.HairlineEngraving)
                Spacer(Modifier.height(14.dp))

                // --- GYRO MODE ---
                SectionLabel("GYROSCOPE MODE")
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    GyroMode.entries.forEach { mode ->
                        val selected = settings.gyroMode == mode
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    if (selected) PhonePadColors.SignalVermilionDim
                                    else PhonePadColors.RecessedWell,
                                )
                                .border(
                                    width = 1.dp,
                                    color = if (selected) PhonePadColors.SignalVermilion
                                    else PhonePadColors.HairlineEngraving,
                                    shape = RoundedCornerShape(8.dp),
                                )
                                .clickable {
                                    onUpdateSettings(settings.copy(gyroMode = mode))
                                }
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = mode.shortLabel,
                                    style = MonoTelemetryStyle.copy(
                                        fontSize = 11.sp,
                                        color = if (selected) PhonePadColors.SignalVermilion
                                        else PhonePadColors.TextPrimary,
                                    ),
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = when (mode) {
                                        GyroMode.STEAM_NATIVE -> "DS4 Native"
                                        GyroMode.TILT_STEER_LX -> "Tilt → LX"
                                        GyroMode.GYRO_AIM_RX_RY -> "Aim → RX/RY"
                                    },
                                    fontSize = 10.sp,
                                    color = PhonePadColors.TextSecondary,
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))

                // --- ADVANCED ANTI-DRIFT CALIBRATION ---
                val isCalibrating = calibrationStatus.active
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(PhonePadColors.RecessedWell)
                        .border(
                            1.dp,
                            if (calibrationStatus.movementWarning) PhonePadColors.AmberSignal
                            else PhonePadColors.HairlineEngraving,
                            RoundedCornerShape(10.dp),
                        )
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (isVirtualGyro) "VIRTUAL GYRO CALIBRATION" else "PRECISION GYRO CALIBRATION",
                            style = MonoTelemetryStyle.copy(
                                fontSize = 11.sp,
                                color = PhonePadColors.TextPrimary,
                            ),
                        )
                        Spacer(Modifier.height(2.dp))
                        val calSub = when {
                            !hasGyro -> "No motion sensors detected on device"
                            isCalibrating && calibrationStatus.movementWarning ->
                                "Movement detected — place phone flat & still"
                            isCalibrating ->
                                "Sampling 300 pts (trimmed mean) · ${(calibrationStatus.progress * 100f).roundToInt()}%"
                            isVirtualGyro -> String.format(
                                Locale.US,
                                "%s · σ %.2f°/s",
                                gyroSourceLabel,
                                calibrationStatus.noiseFloorDps,
                            )
                            else -> String.format(
                                Locale.US,
                                "%s · σ %.2f°/s · %s",
                                gyroSourceLabel,
                                calibrationStatus.noiseFloorDps,
                                if (settings.antiDriftEnabled && calibrationStatus.zuptActive) "ZUPT Locked"
                                else "Tap Calibrate",
                            )
                        }
                        Text(
                            text = calSub,
                            fontSize = 11.sp,
                            color = when {
                                isCalibrating && calibrationStatus.movementWarning -> PhonePadColors.AmberSignal
                                isCalibrating -> PhonePadColors.MintPhosphor
                                settings.antiDriftEnabled && calibrationStatus.zuptActive -> PhonePadColors.MintPhosphor
                                else -> PhonePadColors.TextSecondary
                            },
                        )
                        if (isCalibrating) {
                            Spacer(Modifier.height(8.dp))
                            LinearProgressIndicator(
                                progress = { calibrationStatus.progress.coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(RoundedCornerShape(3.dp)),
                                color = if (calibrationStatus.movementWarning) PhonePadColors.AmberSignal
                                else PhonePadColors.MintPhosphor,
                                trackColor = PhonePadColors.HairlineEngraving,
                            )
                        } else if (hasGyro) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = String.format(
                                    Locale.US,
                                    "LIVE %d Hz · X %+.0f  Y %+.0f  Z %+.0f °/s",
                                    calibrationStatus.gyroEventsPerSec,
                                    calibrationStatus.liveGyroDpsX,
                                    calibrationStatus.liveGyroDpsY,
                                    calibrationStatus.liveGyroDpsZ,
                                ),
                                style = MonoTelemetryStyle.copy(
                                    fontSize = 10.sp,
                                    color = if (calibrationStatus.gyroEventsPerSec > 0) PhonePadColors.MintPhosphor
                                    else PhonePadColors.AmberSignal,
                                ),
                            )
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Button(
                        onClick = onCalibrateGyro,
                        enabled = hasGyro && !isCalibrating,
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = PhonePadColors.SignalVermilion,
                            contentColor = PhonePadColors.WarmObsidian,
                            disabledContainerColor = PhonePadColors.BrushedGraphite,
                            disabledContentColor = PhonePadColors.TextEngraved,
                        ),
                    ) {
                        Text(
                            text = if (isCalibrating) "SAMPLING" else "CALIBRATE",
                            style = MonoTelemetryStyle.copy(
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (isCalibrating) PhonePadColors.TextEngraved
                                else PhonePadColors.WarmObsidian,
                            ),
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))

                ToggleTile(
                    modifier = Modifier.fillMaxWidth(),
                    label = "ANTI-DRIFT FILTER (ZUPT + NOISE SQUELCH)",
                    checked = settings.antiDriftEnabled,
                    onCheckedChange = { onUpdateSettings(settings.copy(antiDriftEnabled = it)) },
                )

                Spacer(Modifier.height(14.dp))

                // --- GYRO SENSITIVITY ---
                SliderRow(
                    title = "GYRO SENSITIVITY",
                    valueText = String.format(Locale.US, "%.2f×", settings.gyroSensitivity),
                    value = settings.gyroSensitivity,
                    valueRange = 0.25f..3.0f,
                    onValueChange = { onUpdateSettings(settings.copy(gyroSensitivity = it)) },
                )

                // --- AXIS INVERT TOGGLES ---
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ToggleTile(
                        modifier = Modifier.weight(1f),
                        label = "INVERT GYRO X",
                        checked = settings.invertGyroX,
                        onCheckedChange = { onUpdateSettings(settings.copy(invertGyroX = it)) },
                    )
                    ToggleTile(
                        modifier = Modifier.weight(1f),
                        label = "INVERT GYRO Y",
                        checked = settings.invertGyroY,
                        onCheckedChange = { onUpdateSettings(settings.copy(invertGyroY = it)) },
                    )
                }

                Spacer(Modifier.height(14.dp))
                HorizontalDivider(color = PhonePadColors.HairlineEngraving)
                Spacer(Modifier.height(14.dp))

                // --- RUMBLE INTENSITY + TEST PULSE ---
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SectionLabel("RUMBLE INTENSITY")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "${(settings.rumbleIntensity * 100f).roundToInt()}%",
                            style = MonoTelemetryStyle.copy(
                                fontSize = 12.sp,
                                color = PhonePadColors.SignalVermilion,
                            ),
                        )
                        Spacer(Modifier.width(10.dp))
                        OutlinedButton(
                            onClick = onTestRumble,
                            shape = RoundedCornerShape(6.dp),
                            border = BorderStroke(1.dp, PhonePadColors.HairlineEngraving),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                horizontal = 10.dp,
                                vertical = 4.dp,
                            ),
                        ) {
                            Text(
                                text = "TEST",
                                style = MonoTelemetryStyle.copy(
                                    fontSize = 10.sp,
                                    color = PhonePadColors.TextPrimary,
                                ),
                            )
                        }
                    }
                }
                Slider(
                    value = settings.rumbleIntensity,
                    onValueChange = { onUpdateSettings(settings.copy(rumbleIntensity = it)) },
                    valueRange = 0f..1f,
                    colors = industrialSliderColors(),
                )

                Spacer(Modifier.height(6.dp))

                // --- ANALOG DEADZONE ---
                SliderRow(
                    title = "ANALOG STICK DEADZONE",
                    valueText = "${(settings.analogDeadzone * 100f).roundToInt()}%",
                    value = settings.analogDeadzone,
                    valueRange = 0f..0.25f,
                    onValueChange = { onUpdateSettings(settings.copy(analogDeadzone = it)) },
                )

                Spacer(Modifier.height(8.dp))

                // --- TACTILE BUTTON CLICK ---
                ToggleTile(
                    modifier = Modifier.fillMaxWidth(),
                    label = "TACTILE BUTTON CLICK (8 MS)",
                    checked = settings.tactileClickEnabled,
                    onCheckedChange = { onUpdateSettings(settings.copy(tactileClickEnabled = it)) },
                )
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MonoTelemetryStyle.copy(
            fontSize = 11.sp,
            letterSpacing = 1.2.sp,
            color = PhonePadColors.TextSecondary,
        ),
    )
}

@Composable
private fun SliderRow(
    title: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SectionLabel(title)
            Text(
                text = valueText,
                style = MonoTelemetryStyle.copy(
                    fontSize = 12.sp,
                    color = PhonePadColors.SignalVermilion,
                ),
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            colors = industrialSliderColors(),
        )
    }
}

@Composable
private fun ToggleTile(
    modifier: Modifier = Modifier,
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(PhonePadColors.RecessedWell)
            .border(1.dp, PhonePadColors.HairlineEngraving, RoundedCornerShape(8.dp))
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MonoTelemetryStyle.copy(
                fontSize = 10.sp,
                color = PhonePadColors.TextPrimary,
            ),
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = PhonePadColors.WarmObsidian,
                checkedTrackColor = PhonePadColors.SignalVermilion,
                uncheckedThumbColor = PhonePadColors.TextSecondary,
                uncheckedTrackColor = PhonePadColors.BrushedGraphite,
                uncheckedBorderColor = PhonePadColors.HairlineEngraving,
            ),
        )
    }
}

@Composable
private fun industrialSliderColors() = SliderDefaults.colors(
    thumbColor = PhonePadColors.SignalVermilion,
    activeTrackColor = PhonePadColors.SignalVermilion,
    inactiveTrackColor = PhonePadColors.HairlineEngraving,
)
