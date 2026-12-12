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
import com.phonepad.ds4.sensors.GyroMode
import com.phonepad.ds4.ui.theme.MonoTelemetryStyle
import com.phonepad.ds4.ui.theme.PhonePadColors
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun SettingsSheet(
    settings: ControllerSettings,
    calibrationProgress: Float?,
    hasGyro: Boolean,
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

                // --- CALIBRATE GYRO ---
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(PhonePadColors.RecessedWell)
                        .border(1.dp, PhonePadColors.HairlineEngraving, RoundedCornerShape(10.dp))
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "ZERO-RATE GYRO CALIBRATION",
                            style = MonoTelemetryStyle.copy(
                                fontSize = 11.sp,
                                color = PhonePadColors.TextPrimary,
                            ),
                        )
                        Spacer(Modifier.height(2.dp))
                        val calSub = when {
                            !hasGyro -> "No hardware gyroscope detected on device"
                            calibrationProgress != null ->
                                "Hold phone flat & still · ${(calibrationProgress * 100f).roundToInt()}%"
                            else -> "Averages 100 stationary samples to remove drift"
                        }
                        Text(
                            text = calSub,
                            fontSize = 11.sp,
                            color = if (calibrationProgress != null) PhonePadColors.MintPhosphor
                            else PhonePadColors.TextSecondary,
                        )
                        if (calibrationProgress != null) {
                            Spacer(Modifier.height(8.dp))
                            LinearProgressIndicator(
                                progress = { calibrationProgress.coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(RoundedCornerShape(3.dp)),
                                color = PhonePadColors.MintPhosphor,
                                trackColor = PhonePadColors.HairlineEngraving,
                            )
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Button(
                        onClick = onCalibrateGyro,
                        enabled = hasGyro && calibrationProgress == null,
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = PhonePadColors.SignalVermilion,
                            contentColor = PhonePadColors.WarmObsidian,
                            disabledContainerColor = PhonePadColors.BrushedGraphite,
                            disabledContentColor = PhonePadColors.TextEngraved,
                        ),
                    ) {
                        Text(
                            text = if (calibrationProgress != null) "SAMPLING" else "CALIBRATE",
                            style = MonoTelemetryStyle.copy(
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (calibrationProgress != null) PhonePadColors.TextEngraved
                                else PhonePadColors.WarmObsidian,
                            ),
                        )
                    }
                }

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
