package com.phonepad.ds4.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.phonepad.ds4.data.ControllerSettings
import com.phonepad.ds4.network.DiscoveredHost
import com.phonepad.ds4.protocol.PhonePadProtocol
import com.phonepad.ds4.sensors.ControllerLayout
import com.phonepad.ds4.ui.theme.MonoTelemetryStyle
import com.phonepad.ds4.ui.theme.PhonePadColors
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

@Composable
fun ConnectScreen(
    discoveredHosts: List<DiscoveredHost>,
    isScanning: Boolean,
    initialHostInput: String,
    clientId: Int,
    settings: ControllerSettings,
    statusBanner: String?,
    onSelectLayout: (ControllerLayout) -> Unit,
    onConnect: (host: String, port: Int, httpPort: Int) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val context = LocalContext.current
    var manualInput by remember(initialHostInput) { mutableStateOf(initialHostInput) }
    var inputError by remember { mutableStateOf<String?>(null) }
    var showQrScanner by remember { mutableStateOf(false) }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            showQrScanner = true
        } else {
            inputError = "Camera permission denied — enter IP:Port manually or tap a LAN host"
        }
    }

    fun launchQrScanner() {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA,
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            showQrScanner = true
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    fun resolveHttpPort(host: String): Int {
        return discoveredHosts.firstOrNull { it.ip.equals(host, ignoreCase = true) }?.httpPort
            ?: PhonePadProtocol.DEFAULT_HTTP_PORT
    }

    fun submitManual() {
        val parsed = PhonePadProtocol.parsePairingUri(manualInput)
        if (parsed == null) {
            inputError = "Enter valid IP, IP:Port, or phonepad://ip:port"
        } else {
            inputError = null
            onConnect(parsed.host, parsed.port, resolveHttpPort(parsed.host))
        }
    }

    val pulseTransition = rememberInfiniteTransition(label = "radarPulse")
    val radarAlpha by pulseTransition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "radarAlpha",
    )

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = PhonePadColors.WarmObsidian,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // === TOP INDUSTRIAL WORDMARK HEADER ===
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(PhonePadColors.SignalVermilion),
                    )
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "PHONEPAD",
                                style = MonoTelemetryStyle.copy(
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 2.0.sp,
                                ),
                            )
                            Text(
                                text = " // DS4",
                                style = MonoTelemetryStyle.copy(
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.6.sp,
                                    color = PhonePadColors.SignalVermilion,
                                ),
                            )
                        }
                        Text(
                            text = "VIRTUAL DUALSHOCK 4 · PROTO v1 · ID ${
                                String.format("%08X", clientId)
                            }",
                            style = MonoTelemetryStyle.copy(
                                fontSize = 10.sp,
                                letterSpacing = 1.0.sp,
                                color = PhonePadColors.TextEngraved,
                            ),
                        )
                    }
                }

                // Tactile Settings Gear Button
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(PhonePadColors.MachinedCharcoal)
                        .border(1.dp, PhonePadColors.HairlineEngraving, RoundedCornerShape(10.dp))
                        .clickable { onOpenSettings() },
                    contentAlignment = Alignment.Center,
                ) {
                    GearIcon(
                        color = PhonePadColors.TextPrimary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            if (!statusBanner.isNullOrBlank()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(PhonePadColors.CrimsonCoral.copy(alpha = 0.14f))
                        .border(1.dp, PhonePadColors.CrimsonCoral, RoundedCornerShape(10.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = statusBanner,
                        style = MonoTelemetryStyle.copy(
                            fontSize = 11.sp,
                            color = PhonePadColors.CrimsonCoral,
                        ),
                    )
                }
            }

            // === CONTROLLER LAYOUT SELECTOR (DS4 LANDSCAPE vs WII REMOTE PORTRAIT) ===
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(PhonePadColors.MachinedCharcoal)
                    .border(1.dp, PhonePadColors.HairlineEngraving, RoundedCornerShape(10.dp))
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ControllerLayout.entries.forEach { layout ->
                    val active = settings.controllerLayout == layout
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(7.dp))
                            .background(
                                if (active) PhonePadColors.SignalVermilionDim
                                else PhonePadColors.RecessedWell,
                            )
                            .border(
                                width = 1.dp,
                                color = if (active) PhonePadColors.SignalVermilion
                                else PhonePadColors.HairlineEngraving,
                                shape = RoundedCornerShape(7.dp),
                            )
                            .clickable { onSelectLayout(layout) }
                            .padding(vertical = 10.dp, horizontal = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = if (layout == ControllerLayout.WII_PORTRAIT) "WII REMOTE" else "DUALSHOCK 4",
                                style = MonoTelemetryStyle.copy(
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (active) PhonePadColors.SignalVermilion
                                    else PhonePadColors.TextPrimary,
                                ),
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = if (layout == ControllerLayout.WII_PORTRAIT) "Portrait · Dolphin IMU"
                                else "Landscape · Full DS4",
                                fontSize = 10.sp,
                                color = PhonePadColors.TextSecondary,
                            )
                        }
                    }
                }
            }

            // === PRIMARY CTA: SCAN PAIRING QR ===
            Button(
                onClick = { launchQrScanner() },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(58.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = PhonePadColors.SignalVermilion,
                    contentColor = PhonePadColors.WarmObsidian,
                ),
            ) {
                QrIcon(
                    color = PhonePadColors.WarmObsidian,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "SCAN PAIRING QR",
                    style = MonoTelemetryStyle.copy(
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.5.sp,
                        color = PhonePadColors.WarmObsidian,
                    ),
                )
            }

            // === LAN RADAR / AUTO-DISCOVERED PC HOSTS ===
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(PhonePadColors.MachinedCharcoal)
                    .border(1.dp, PhonePadColors.HairlineEngraving, RoundedCornerShape(12.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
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
                                .background(
                                    PhonePadColors.MintPhosphor.copy(
                                        alpha = if (isScanning) radarAlpha else 0.3f,
                                    ),
                                ),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "LAN RADAR",
                            style = MonoTelemetryStyle.copy(
                                fontSize = 12.sp,
                                letterSpacing = 1.4.sp,
                            ),
                        )
                    }
                    Text(
                        text = if (isScanning) "BROADCAST :42421" else "IDLE",
                        style = MonoTelemetryStyle.copy(
                            fontSize = 10.sp,
                            color = PhonePadColors.TextEngraved,
                        ),
                    )
                }

                if (discoveredHosts.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(PhonePadColors.RecessedWell)
                            .border(1.dp, PhonePadColors.HairlineEngraving, RoundedCornerShape(8.dp))
                            .padding(horizontal = 14.dp, vertical = 18.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "Listening for PhonePad PC Hosts on Wi-Fi...",
                                fontSize = 13.sp,
                                color = PhonePadColors.TextSecondary,
                            )
                            Text(
                                text = "Start PhonePad PC Host on the same LAN, or scan its QR code.",
                                fontSize = 11.sp,
                                color = PhonePadColors.TextEngraved,
                            )
                        }
                    }
                } else {
                    discoveredHosts.forEach { host ->
                        DiscoveredHostCard(
                            host = host,
                            onConnect = { onConnect(host.ip, host.udpPort, host.httpPort) },
                        )
                    }
                }
            }

            // === MANUAL IP:PORT CONNECTION ===
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(PhonePadColors.MachinedCharcoal)
                    .border(1.dp, PhonePadColors.HairlineEngraving, RoundedCornerShape(12.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "DIRECT ENDPOINT",
                    style = MonoTelemetryStyle.copy(
                        fontSize = 12.sp,
                        letterSpacing = 1.4.sp,
                        color = PhonePadColors.TextSecondary,
                    ),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = manualInput,
                        onValueChange = {
                            manualInput = it
                            inputError = null
                        },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        placeholder = {
                            Text(
                                text = "192.168.1.50:42420",
                                style = MonoTelemetryStyle.copy(
                                    fontSize = 13.sp,
                                    color = PhonePadColors.TextEngraved,
                                ),
                            )
                        },
                        textStyle = MonoTelemetryStyle.copy(fontSize = 13.sp),
                        shape = RoundedCornerShape(8.dp),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            imeAction = ImeAction.Go,
                        ),
                        keyboardActions = KeyboardActions(onGo = { submitManual() }),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = PhonePadColors.RecessedWell,
                            unfocusedContainerColor = PhonePadColors.RecessedWell,
                            focusedBorderColor = PhonePadColors.SignalVermilion,
                            unfocusedBorderColor = PhonePadColors.HairlineEngraving,
                            cursorColor = PhonePadColors.SignalVermilion,
                            focusedTextColor = PhonePadColors.TextPrimary,
                            unfocusedTextColor = PhonePadColors.TextPrimary,
                        ),
                    )

                    OutlinedButton(
                        onClick = { submitManual() },
                        modifier = Modifier.height(54.dp),
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, PhonePadColors.SignalVermilion),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = PhonePadColors.BrushedGraphite,
                            contentColor = PhonePadColors.TextPrimary,
                        ),
                    ) {
                        Text(
                            text = "LINK",
                            style = MonoTelemetryStyle.copy(
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.2.sp,
                            ),
                        )
                    }
                }

                if (inputError != null) {
                    Text(
                        text = inputError ?: "",
                        fontSize = 11.sp,
                        color = PhonePadColors.CrimsonCoral,
                    )
                }
            }

            // === HARDWARE CONFIG QUICK STRIP ===
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(PhonePadColors.MachinedCharcoal)
                    .border(1.dp, PhonePadColors.HairlineEngraving, RoundedCornerShape(12.dp))
                    .clickable { onOpenSettings() }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ConfigStat("GYRO", settings.gyroMode.shortLabel)
                ConfigStat("RUMBLE", "${(settings.rumbleIntensity * 100f).roundToInt()}%")
                ConfigStat("DEADZONE", "${(settings.analogDeadzone * 100f).roundToInt()}%")
                ConfigStat("CLICK", if (settings.tactileClickEnabled) "ON" else "OFF")
            }
        }
    }

    if (showQrScanner) {
        QrScannerDialog(
            onEndpointScanned = { endpoint ->
                showQrScanner = false
                manualInput = "${endpoint.host}:${endpoint.port}"
                onConnect(endpoint.host, endpoint.port, resolveHttpPort(endpoint.host))
            },
            onDismiss = { showQrScanner = false },
        )
    }
}

@Composable
private fun DiscoveredHostCard(
    host: DiscoveredHost,
    onConnect: () -> Unit,
) {
    val full = host.slotsUsed >= host.slotsMax
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(PhonePadColors.BrushedGraphite)
            .border(1.dp, PhonePadColors.HairlineEngraving, RoundedCornerShape(10.dp))
            .clickable(enabled = !full) { onConnect() }
            .padding(horizontal = 12.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = host.name,
                style = MonoTelemetryStyle.copy(
                    fontSize = 14.sp,
                    color = PhonePadColors.TextPrimary,
                ),
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = "${host.ip}:${host.udpPort}",
                style = MonoTelemetryStyle.copy(
                    fontSize = 11.sp,
                    color = PhonePadColors.TextSecondary,
                ),
            )
            Spacer(Modifier.height(6.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                for (slot in 0 until host.slotsMax.coerceAtMost(8)) {
                    val occupied = slot < host.slotsUsed
                    Box(
                        modifier = Modifier
                            .size(width = 14.dp, height = 5.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(
                                if (occupied) PhonePadColors.slotColor(slot)
                                else PhonePadColors.RecessedWell,
                            )
                            .border(
                                0.5.dp,
                                PhonePadColors.HairlineEngraving,
                                RoundedCornerShape(2.dp),
                            ),
                    )
                }
                Spacer(Modifier.width(4.dp))
                Text(
                    text = "${host.slotsUsed}/${host.slotsMax} SLOTS",
                    style = MonoTelemetryStyle.copy(
                        fontSize = 10.sp,
                        color = PhonePadColors.TextEngraved,
                    ),
                )
            }
        }

        Spacer(Modifier.width(10.dp))

        Button(
            onClick = onConnect,
            enabled = !full,
            shape = RoundedCornerShape(8.dp),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = PhonePadColors.MintPhosphor,
                contentColor = PhonePadColors.WarmObsidian,
                disabledContainerColor = PhonePadColors.RecessedWell,
                disabledContentColor = PhonePadColors.TextEngraved,
            ),
        ) {
            Text(
                text = if (full) "FULL" else "CONNECT",
                style = MonoTelemetryStyle.copy(
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (full) PhonePadColors.TextEngraved else PhonePadColors.WarmObsidian,
                ),
            )
        }
    }
}

@Composable
private fun ConfigStat(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = label,
            style = MonoTelemetryStyle.copy(
                fontSize = 9.sp,
                letterSpacing = 1.0.sp,
                color = PhonePadColors.TextEngraved,
            ),
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = value,
            style = MonoTelemetryStyle.copy(
                fontSize = 12.sp,
                color = PhonePadColors.TextPrimary,
            ),
        )
    }
}

@Composable
internal fun GearIcon(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val cx = size.width * 0.5f
        val cy = size.height * 0.5f
        val outerR = size.minDimension * 0.44f
        val innerR = size.minDimension * 0.30f
        val holeR = size.minDimension * 0.14f
        val strokeW = size.minDimension * 0.11f

        drawCircle(color = color, radius = innerR, center = Offset(cx, cy), style = Stroke(strokeW))
        drawCircle(color = color, radius = holeR, center = Offset(cx, cy), style = Stroke(strokeW * 0.7f))
        for (i in 0 until 8) {
            val a = i * (Math.PI / 4.0)
            val p1 = Offset(cx + (cos(a) * (innerR + strokeW * 0.3f)).toFloat(), cy + (sin(a) * (innerR + strokeW * 0.3f)).toFloat())
            val p2 = Offset(cx + (cos(a) * outerR).toFloat(), cy + (sin(a) * outerR).toFloat())
            drawLine(color = color, start = p1, end = p2, strokeWidth = strokeW)
        }
    }
}

@Composable
private fun QrIcon(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val u = size.minDimension / 7f
        val stroke = Stroke(width = u * 0.65f)
        // Three finder squares
        drawRoundRect(color, Offset(u * 0.4f, u * 0.4f), Size(u * 2.2f, u * 2.2f), CornerRadius(u * 0.3f), style = stroke)
        drawRoundRect(color, Offset(u * 4.4f, u * 0.4f), Size(u * 2.2f, u * 2.2f), CornerRadius(u * 0.3f), style = stroke)
        drawRoundRect(color, Offset(u * 0.4f, u * 4.4f), Size(u * 2.2f, u * 2.2f), CornerRadius(u * 0.3f), style = stroke)
        // Data blocks bottom-right
        drawRect(color, Offset(u * 4.2f, u * 4.2f), Size(u * 1.1f, u * 1.1f))
        drawRect(color, Offset(u * 5.6f, u * 5.6f), Size(u * 1.1f, u * 1.1f))
        drawRect(color, Offset(u * 5.6f, u * 4.2f), Size(u * 0.9f, u * 0.9f))
    }
}
