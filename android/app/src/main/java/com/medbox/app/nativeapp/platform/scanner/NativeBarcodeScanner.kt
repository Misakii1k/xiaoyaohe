package com.medbox.app.nativeapp.platform.scanner

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.medbox.app.nativeapp.ui.components.MedboxBottomSheet
import com.medbox.app.nativeapp.ui.components.MedboxButton
import com.medbox.app.nativeapp.ui.components.MedboxButtonVariant
import com.medbox.app.nativeapp.ui.theme.MedboxElevation
import com.medbox.app.nativeapp.ui.theme.MedboxShapes
import com.medbox.app.nativeapp.ui.theme.MedboxSpacing
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

object NativeBarcodeDecoder {
    private val hints = mapOf(
        DecodeHintType.POSSIBLE_FORMATS to listOf(
            BarcodeFormat.EAN_13,
            BarcodeFormat.EAN_8,
            BarcodeFormat.CODE_128,
            BarcodeFormat.UPC_A,
            BarcodeFormat.QR_CODE,
            BarcodeFormat.DATA_MATRIX
        ),
        DecodeHintType.TRY_HARDER to true
    )

    fun decodeYuvImage(image: ImageProxy): String? {
        if (image.format != ImageFormat.YUV_420_888) return null
        val yPlane = image.planes.firstOrNull() ?: return null
        val buffer = yPlane.buffer
        val rowStride = yPlane.rowStride
        val width = image.width
        val height = image.height
        if (width <= 0 || height <= 0) return null
        val data = ByteArray(width * height)
        val rowBytes = ByteArray(rowStride)
        buffer.rewind()
        for (row in 0 until height) {
            val remaining = buffer.remaining()
            if (remaining <= 0) break
            val toRead = minOf(rowStride, remaining)
            buffer.get(rowBytes, 0, toRead)
            System.arraycopy(rowBytes, 0, data, row * width, minOf(width, toRead))
        }
        return runCatching {
            val source = PlanarYUVLuminanceSource(data, width, height, 0, 0, width, height, false)
            val reader = MultiFormatReader().apply { setHints(hints) }
            reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
        }.getOrNull()
    }

    fun decodeBitmap(bitmap: Bitmap): String? {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return null
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        return runCatching {
            val source = RGBLuminanceSource(w, h, pixels)
            val reader = MultiFormatReader().apply { setHints(hints) }
            reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
        }.getOrNull()
    }
}

/**
 * Reusable CameraX + ZXing barcode / QR scanner sheet with explicit permission explanation
 * and manual code input fallback when camera permission is denied.
 */
@Composable
fun NativeBarcodeScannerSheet(
    title: String = "扫码认药",
    onCodeDetected: (String) -> Unit,
    onDismiss: () -> Unit,
    qrOnly: Boolean = false
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }
    var torchOn by remember { mutableStateOf(false) }
    var manualCode by remember { mutableStateOf("") }
    val delivered = remember { AtomicBoolean(false) }
    val analyzerExecutor = remember { Executors.newSingleThreadExecutor() }
    var boundCamera by remember { mutableStateOf<androidx.camera.core.Camera?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
    }

    val cleanup = remember { arrayOfNulls<() -> Unit>(1) }
    DisposableEffect(Unit) {
        onDispose {
            delivered.set(true)
            cleanup[0]?.invoke()
            analyzerExecutor.shutdown()
        }
    }

    MedboxBottomSheet(title = title, onDismissRequest = onDismiss) {
        Column(verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3)) {
            if (hasCameraPermission) {
                Surface(
                    shape = MedboxShapes.large,
                    border = BorderStroke(MedboxElevation.BorderWidth, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(240.dp)
                        .clip(MedboxShapes.large)
                        .testTag("barcode_camera_preview")
                ) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        AndroidView(
                            factory = { ctx ->
                                val previewView = PreviewView(ctx).apply {
                                    scaleType = PreviewView.ScaleType.FILL_CENTER
                                }
                                val providerFuture = ProcessCameraProvider.getInstance(ctx)
                                providerFuture.addListener({
                                    if (analyzerExecutor.isShutdown) return@addListener
                                    val provider = runCatching { providerFuture.get() }.getOrNull() ?: return@addListener
                                    val preview = Preview.Builder().build().also {
                                        it.surfaceProvider = previewView.surfaceProvider
                                    }
                                    val analysis = ImageAnalysis.Builder()
                                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                        .build()
                                    analysis.setAnalyzer(analyzerExecutor) { proxy ->
                                        try {
                                            if (!delivered.get()) {
                                                val code = NativeBarcodeDecoder.decodeYuvImage(proxy)
                                                if (!code.isNullOrBlank() && delivered.compareAndSet(false, true)) {
                                                    ContextCompat.getMainExecutor(ctx).execute {
                                                        if (!analyzerExecutor.isShutdown) onCodeDetected(code.trim())
                                                    }
                                                }
                                            }
                                        } finally {
                                            proxy.close()
                                        }
                                    }
                                    runCatching {
                                        cleanup[0] = { provider.unbind(preview, analysis) }
                                        boundCamera = provider.bindToLifecycle(
                                            lifecycleOwner,
                                            CameraSelector.DEFAULT_BACK_CAMERA,
                                            preview,
                                            analysis
                                        )
                                    }
                                }, ContextCompat.getMainExecutor(ctx))
                                previewView
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    MedboxButton(
                        text = if (torchOn) "关闭闪光灯" else "打开闪光灯",
                        onClick = {
                            torchOn = !torchOn
                            runCatching { boundCamera?.cameraControl?.enableTorch(torchOn) }
                        },
                        variant = MedboxButtonVariant.Tonal,
                        leadingIcon = if (torchOn) Icons.Rounded.FlashOff else Icons.Rounded.FlashOn,
                        modifier = Modifier.weight(1f)
                    )
                }
            } else {
                Surface(
                    shape = MedboxShapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(MedboxElevation.BorderWidth, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                        modifier = Modifier.padding(MedboxSpacing.Space4)
                    ) {
                        Text(
                            text = if (qrOnly) "需要相机权限以扫描二维码" else "需要相机权限以扫描药盒 69 码与追溯码",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = if (qrOnly) "仅在本机识别二维码，不上传画面。" else "相机仅在本机实时识别条码，不会上传画面。您也可以直接手动输入条码。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        MedboxButton(
                            text = "授予相机权限",
                            onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                            leadingIcon = Icons.Rounded.CameraAlt,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            if (qrOnly) return@Column
            OutlinedTextField(
                value = manualCode,
                onValueChange = { manualCode = it },
                label = { Text("或手动输入 69 码 / 追溯码") },
                singleLine = true,
                shape = MedboxShapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("barcode_manual_input")
            )
            MedboxButton(
                text = "确认条码",
                onClick = {
                    val code = manualCode.trim()
                    if (code.isNotEmpty()) onCodeDetected(code)
                },
                enabled = manualCode.trim().isNotEmpty(),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("barcode_manual_confirm_btn")
            )
        }
    }
}
