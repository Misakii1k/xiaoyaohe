package com.medbox.app.nativeapp.platform.media

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream

/**
 * Pure Kotlin MediaStore gallery saver and FileProvider image sharer
 * replacing Capacitor `MedboxImageSaverPlugin`.
 */
object NativeImageSaver {

    private const val ALBUM_NAME = "小药盒"

    fun needsLegacyStoragePermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return false
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.WRITE_EXTERNAL_STORAGE
        ) != PackageManager.PERMISSION_GRANTED
    }

    fun sanitizePngFileName(raw: String?): String {
        val cleaned = raw?.trim()?.replace(Regex("""[\\/:*?"<>|\r\n]"""), "-").orEmpty()
        val base = cleaned.ifEmpty { "小药盒-购药对账单.png" }
        return if (base.lowercase().endsWith(".png")) base else "$base.png"
    }

    fun savePngToGallery(context: Context, pngBytes: ByteArray, fileName: String): Result<Uri> = runCatching {
        val safeName = sanitizePngFileName(fileName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, safeName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$ALBUM_NAME")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("系统相册未返回写入位置")
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    out.write(pngBytes)
                    out.flush()
                } ?: error("无法打开相册写入流")
                val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
                uri
            } catch (err: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw err
            }
        } else {
            if (needsLegacyStoragePermission(context)) {
                throw SecurityException("需要存储权限才能保存到相册")
            }
            @Suppress("DEPRECATION")
            val album = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                ALBUM_NAME
            )
            if (!album.exists() && !album.mkdirs()) error("无法创建相册目录")
            val target = File(album, safeName)
            FileOutputStream(target).use { out ->
                out.write(pngBytes)
                out.flush()
            }
            MediaScannerConnection.scanFile(
                context,
                arrayOf(target.absolutePath),
                arrayOf("image/png"),
                null
            )
            Uri.fromFile(target)
        }
    }

    fun sharePng(
        context: Context,
        pngBytes: ByteArray,
        fileName: String,
        subject: String = "小药盒·购药对账单"
    ): Result<Unit> = runCatching {
        val safeName = sanitizePngFileName(fileName)
        val dir = File(context.cacheDir, "restock-share")
        if (!dir.exists() && !dir.mkdirs()) error("无法创建分享缓存目录")
        val file = File(dir, safeName)
        FileOutputStream(file).use { out ->
            out.write(pngBytes)
            out.flush()
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, subject)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(sendIntent, "分享购药对账单").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }
}
