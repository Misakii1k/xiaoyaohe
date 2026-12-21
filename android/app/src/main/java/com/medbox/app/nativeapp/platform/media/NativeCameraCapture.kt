package com.medbox.app.nativeapp.platform.media

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.medbox.app.BuildConfig
import java.io.File

/**
 * Reusable system camera capture launcher backed by FileProvider (`cacheDir/camera_capture/`).
 * Requests `CAMERA` permission on demand and delivers the full-resolution captured photo [Uri].
 */
@Composable
fun rememberCameraCaptureLauncher(
    onPhotoCaptured: (Uri) -> Unit
): () -> Unit {
    val context = LocalContext.current
    var pendingUri by remember { mutableStateOf<Uri?>(null) }

    val takePictureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success ->
        val uri = pendingUri
        pendingUri = null
        if (success && uri != null) {
            onPhotoCaptured(uri)
        }
    }

    fun launchCameraNow() {
        runCatching {
            val dir = File(context.cacheDir, "camera_capture").apply { mkdirs() }
            val photoFile = File(dir, "cap_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(
                context,
                "${BuildConfig.APPLICATION_ID}.fileprovider",
                photoFile
            )
            pendingUri = uri
            takePictureLauncher.launch(uri)
        }.onFailure {
            pendingUri = null
            Toast.makeText(context, "无法启动相机，请检查相机权限或改用相册选择", Toast.LENGTH_SHORT).show()
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            launchCameraNow()
        } else {
            Toast.makeText(context, "未授予相机权限，可先从相册选择照片", Toast.LENGTH_SHORT).show()
        }
    }

    return {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) {
            launchCameraNow()
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }
}
