package com.medbox.app.nativeapp.ui.medications

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.medbox.app.nativeapp.NativeAppContainer
import com.medbox.app.nativeapp.ai.PackagePhotoClient
import com.medbox.app.nativeapp.ai.PhotoEditFailure
import com.medbox.app.nativeapp.ui.components.*
import com.medbox.app.nativeapp.ui.settings.AiProviders
import com.medbox.app.nativeapp.ui.settings.AiTask
import com.medbox.app.nativeapp.ui.settings.SecureAiLlmConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.ByteArrayOutputStream

private fun Bitmap.photoJpeg(): ByteArray = ByteArrayOutputStream().use {
    check(compress(Bitmap.CompressFormat.JPEG, 91, it))
    it.toByteArray()
}

private fun decodeEnhanced(data: ByteArray): Bitmap {
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(data, 0, data.size, opts)
    require(opts.outWidth in 1..8192 && opts.outHeight in 1..8192)
    opts.inJustDecodeBounds = false
    opts.inSampleSize = 1
    while (maxOf(opts.outWidth, opts.outHeight) / opts.inSampleSize > 1800) opts.inSampleSize *= 2
    return requireNotNull(BitmapFactory.decodeByteArray(data, 0, data.size, opts))
}

@Composable
internal fun PackageEnhancement(original: ImageBitmap, dismiss: () -> Unit, applyPhoto: (ByteArray) -> Unit) {
    val context = LocalContext.current.applicationContext
    var provider by remember { mutableStateOf<SecureAiLlmConfig?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var enhanced by remember { mutableStateOf<Pair<ImageBitmap, ByteArray>?>(null) }
    LaunchedEffect(Unit) {
        provider = withContext(Dispatchers.IO) {
            runCatching { AiProviders(NativeAppContainer.getInstance(context).secretStore).resolve(AiTask.Enhance) }.getOrNull()
        }
        if (provider == null) error = "请先在「设置 → AI 助手」选择照片增强模型"
    }
    val cfg = provider
    LaunchedEffect(busy) {
        if (!busy || cfg == null) return@LaunchedEffect
        try {
            enhanced = withContext(Dispatchers.IO) {
                val bytes = PackagePhotoClient().enhance(cfg, original.asAndroidBitmap().photoJpeg())
                val photo = decodeEnhanced(bytes)
                photo.asImageBitmap() to photo.photoJpeg()
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (e: PhotoEditFailure) {
            error = e.hint
        } catch (_: Exception) {
            error = "照片增强失败，原图已保留"
        } finally {
            busy = false
        }
    }
    MedboxBottomSheet("药盒照片增强", onDismissRequest = dismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val result = enhanced
            if (result == null) {
                Image(original, "药盒原图", Modifier.fillMaxWidth().height(210.dp), contentScale = ContentScale.Fit)
                if (cfg != null) Text("${cfg.baseUrl.toHttpUrl().host}  ·  ${cfg.model}", style = MaterialTheme.typography.bodyMedium)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (cfg != null && !busy) MedboxButton("上传这张照片并增强", { error = null; busy = true },
                    Modifier.fillMaxWidth().testTag("enhance_upload"))
                MedboxButton(if (busy) "取消" else "关闭", dismiss, Modifier.fillMaxWidth(), variant = MedboxButtonVariant.Text)
            } else {
                var showOriginal by remember { mutableStateOf(false) }
                MedboxSegmentedControl(
                    options = listOf(MedboxSegmentOption(true, "原图"), MedboxSegmentOption(false, "增强后")),
                    selectedValue = showOriginal, onSelect = { showOriginal = it }, itemTagPrefix = "enhance_compare"
                )
                Image(if (showOriginal) original else result.first, "药盒照片对比",
                    Modifier.fillMaxWidth().height(290.dp), contentScale = ContentScale.Fit)
                Text("请对照原图核对药名、规格和包装，增强可能改变文字。", style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MedboxButton("保留原图", dismiss, Modifier.weight(1f), variant = MedboxButtonVariant.Outlined)
                    MedboxButton("使用增强图", { applyPhoto(result.second) }, Modifier.weight(1f), enabled = !showOriginal)
                }
            }
        }
    }
}
