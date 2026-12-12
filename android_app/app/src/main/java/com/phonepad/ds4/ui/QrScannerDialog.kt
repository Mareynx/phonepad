package com.phonepad.ds4.ui

import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.phonepad.ds4.protocol.PhonePadProtocol
import com.phonepad.ds4.ui.theme.MonoTelemetryStyle
import com.phonepad.ds4.ui.theme.PhonePadColors
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Live CameraX + pure-Java ZXing QR Pairing Scanner (zero Google Play Services required).
 */
@Composable
fun QrScannerDialog(
    onEndpointScanned: (PhonePadProtocol.ParsedEndpoint) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var statusText by remember { mutableStateOf("POINT AT PC DASHBOARD PAIRING QR") }
    var cameraError by remember { mutableStateOf<String?>(null) }
    val decodedOnce = remember { AtomicBoolean(false) }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }

    DisposableEffect(Unit) {
        onDispose {
            analysisExecutor.shutdownNow()
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = PhonePadColors.WarmObsidian,
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                if (cameraError == null) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            val previewView = PreviewView(ctx).apply {
                                scaleType = PreviewView.ScaleType.FILL_CENTER
                            }
                            val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                            cameraProviderFuture.addListener({
                                try {
                                    val cameraProvider = cameraProviderFuture.get()
                                    val preview = Preview.Builder().build().also {
                                        it.surfaceProvider = previewView.surfaceProvider
                                    }
                                    val analyzer = ImageAnalysis.Builder()
                                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                        .build()
                                        .also { analysis ->
                                            analysis.setAnalyzer(
                                                analysisExecutor,
                                                ZxingQrAnalyzer { rawText ->
                                                    val parsed = PhonePadProtocol.parsePairingUri(rawText)
                                                    if (parsed != null) {
                                                        if (decodedOnce.compareAndSet(false, true)) {
                                                            ContextCompat.getMainExecutor(ctx).execute {
                                                                onEndpointScanned(parsed)
                                                            }
                                                        }
                                                    } else {
                                                        ContextCompat.getMainExecutor(ctx).execute {
                                                            statusText = "NOT A PHONEPAD PAIRING QR"
                                                        }
                                                    }
                                                },
                                            )
                                        }

                                    cameraProvider.unbindAll()
                                    cameraProvider.bindToLifecycle(
                                        lifecycleOwner,
                                        CameraSelector.DEFAULT_BACK_CAMERA,
                                        preview,
                                        analyzer,
                                    )
                                } catch (t: Throwable) {
                                    cameraError = t.message ?: "Camera unavailable"
                                }
                            }, ContextCompat.getMainExecutor(ctx))
                            previewView
                        },
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = "CAMERA UNAVAILABLE",
                            style = MonoTelemetryStyle.copy(
                                fontSize = 15.sp,
                                color = PhonePadColors.CrimsonCoral,
                            ),
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = cameraError ?: "",
                            fontSize = 13.sp,
                            color = PhonePadColors.TextSecondary,
                        )
                    }
                }

                // Industrial viewfinder bracket reticle
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(240.dp),
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val stroke = 4.dp.toPx()
                        val arm = 34.dp.toPx()
                        val w = size.width
                        val h = size.height
                        val c = PhonePadColors.SignalVermilion

                        // Top-left
                        drawLine(c, Offset(0f, 0f), Offset(arm, 0f), stroke, StrokeCap.Square)
                        drawLine(c, Offset(0f, 0f), Offset(0f, arm), stroke, StrokeCap.Square)
                        // Top-right
                        drawLine(c, Offset(w, 0f), Offset(w - arm, 0f), stroke, StrokeCap.Square)
                        drawLine(c, Offset(w, 0f), Offset(w, arm), stroke, StrokeCap.Square)
                        // Bottom-left
                        drawLine(c, Offset(0f, h), Offset(arm, h), stroke, StrokeCap.Square)
                        drawLine(c, Offset(0f, h), Offset(0f, h - arm), stroke, StrokeCap.Square)
                        // Bottom-right
                        drawLine(c, Offset(w, h), Offset(w - arm, h), stroke, StrokeCap.Square)
                        drawLine(c, Offset(w, h), Offset(w, h - arm), stroke, StrokeCap.Square)

                        // Center horizontal laser hairline
                        drawLine(
                            color = PhonePadColors.SignalVermilion.copy(alpha = 0.55f),
                            start = Offset(18.dp.toPx(), h * 0.5f),
                            end = Offset(w - 18.dp.toPx(), h * 0.5f),
                            strokeWidth = 1.5.dp.toPx(),
                        )
                    }
                }

                // Top header bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .background(Color(0xCC111214))
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text(
                            text = "OPTICAL PAIRING",
                            style = MonoTelemetryStyle.copy(
                                fontSize = 14.sp,
                                letterSpacing = 1.6.sp,
                            ),
                        )
                        Text(
                            text = "phonepad://<ip>:<port>",
                            style = MonoTelemetryStyle.copy(
                                fontSize = 11.sp,
                                color = PhonePadColors.TextSecondary,
                            ),
                        )
                    }

                    OutlinedButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, PhonePadColors.HairlineEngraving),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = PhonePadColors.TextPrimary,
                        ),
                    ) {
                        Text("CLOSE", style = MonoTelemetryStyle.copy(fontSize = 11.sp))
                    }
                }

                // Bottom status strip
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter)
                        .background(Color(0xCC111214))
                        .padding(18.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = statusText,
                        style = MonoTelemetryStyle.copy(
                            fontSize = 12.sp,
                            letterSpacing = 1.2.sp,
                            color = PhonePadColors.TextPrimary,
                        ),
                    )
                }
            }
        }
    }
}

private class ZxingQrAnalyzer(
    private val onQrDecoded: (String) -> Unit,
) : ImageAnalysis.Analyzer {

    private val reader = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true,
            ),
        )
    }

    private var yBuffer = ByteArray(0)

    override fun analyze(image: ImageProxy) {
        try {
            val plane = image.planes.firstOrNull() ?: return
            val buffer = plane.buffer
            val rowStride = plane.rowStride
            val width = image.width
            val height = image.height

            val needed = width * height
            if (yBuffer.size != needed) {
                yBuffer = ByteArray(needed)
            }

            if (rowStride == width) {
                buffer.rewind()
                buffer.get(yBuffer, 0, needed)
            } else {
                for (row in 0 until height) {
                    buffer.position(row * rowStride)
                    buffer.get(yBuffer, row * width, width)
                }
            }

            val source = PlanarYUVLuminanceSource(
                yBuffer,
                width,
                height,
                0,
                0,
                width,
                height,
                false,
            )
            val bitmap = BinaryBitmap(HybridBinarizer(source))
            val result = reader.decodeWithState(bitmap)
            if (!result.text.isNullOrBlank()) {
                onQrDecoded(result.text)
            }
        } catch (_: Throwable) {
            // No QR code found in this frame
        } finally {
            reader.reset()
            image.close()
        }
    }
}
