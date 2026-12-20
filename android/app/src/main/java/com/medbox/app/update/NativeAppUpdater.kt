package com.medbox.app.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.medbox.app.BuildConfig
import com.medbox.app.lansync.ApkIntegrity
import com.medbox.app.lansync.ResumableHttpDownloader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

data class ReleaseInfo(
    val version: String,
    val versionCode: Int,
    val apkUrl: String,
    val fileSize: Long,
    val sha256: String,
    val notes: List<String>,
    val publishedAt: String,
)

sealed interface NativeUpdateState {
    data object Idle : NativeUpdateState
    data object Checking : NativeUpdateState
    data class UpToDate(val currentVersion: String, val currentCode: Int) : NativeUpdateState
    data class Available(val release: ReleaseInfo) : NativeUpdateState
    data class Downloading(
        val release: ReleaseInfo,
        val receivedBytes: Long,
        val totalBytes: Long,
        val percent: Int,
        val speedBytesPerSec: Long,
        val threads: Int,
        val reconnecting: Boolean,
        val attempt: Int,
        val maxAttempts: Int,
    ) : NativeUpdateState
    data class Verifying(val release: ReleaseInfo) : NativeUpdateState
    data class ReadyToInstall(val release: ReleaseInfo, val apkFile: File) : NativeUpdateState
    data class Error(val message: String, val release: ReleaseInfo? = null) : NativeUpdateState
}

/**
 * 小药盒纯安卓云更新引擎（彻底废除 Web 增量包，仅走原生 APK 2 线程分片断点续传 + SHA-256 校验 + 系统安装器）。
 */
class NativeAppUpdater(private val appContext: Context) {

    companion object {
        const val CLOUD_ORIGIN = "https://xiaoyaohe.pages.dev"
        const val VERSION_MANIFEST_URL = "$CLOUD_ORIGIN/version.json"
        const val DOWNLOAD_THREADS = ResumableHttpDownloader.DEFAULT_THREAD_COUNT // 2 线程
        private const val PREFS_NAME = "medbox_native_updater"
        private const val KEY_SKIPPED_CODE = "skipped_version_code"
        private const val KEY_SNOOZE_UNTIL = "snooze_until_ms"
    }

    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val _state = MutableStateFlow<NativeUpdateState>(NativeUpdateState.Idle)
    val state: StateFlow<NativeUpdateState> = _state.asStateFlow()

    suspend fun checkForUpdate(manual: Boolean = false): NativeUpdateState {
        _state.value = NativeUpdateState.Checking
        return withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder()
                    .url(VERSION_MANIFEST_URL)
                    .header("Accept", "application/json")
                    .header("User-Agent", "Xiaoyaohe/${BuildConfig.VERSION_NAME} (Android)")
                    .build()

                val bodyStr = httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IllegalStateException("检查更新失败（HTTP ${response.code}）")
                    }
                    response.body?.string().orEmpty()
                }

                val release = parseManifest(bodyStr)
                    ?: throw IllegalStateException("版本信息格式无效，请稍后重试")

                val currentCode = BuildConfig.VERSION_CODE
                if (release.versionCode <= currentCode) {
                    val upToDate = NativeUpdateState.UpToDate(BuildConfig.VERSION_NAME, currentCode)
                    _state.value = upToDate
                    return@withContext upToDate
                }

                if (!manual && isSuppressed(release.versionCode)) {
                    val idle = NativeUpdateState.Idle
                    _state.value = idle
                    return@withContext idle
                }

                val available = NativeUpdateState.Available(release)
                _state.value = available
                available
            } catch (error: Throwable) {
                val err = NativeUpdateState.Error(
                    message = error.message?.takeIf { it.isNotBlank() } ?: "网络连接异常，请稍后重试",
                )
                _state.value = err
                err
            }
        }
    }

    suspend fun downloadAndVerify(release: ReleaseInfo): NativeUpdateState {
        return withContext(Dispatchers.IO) {
            val updateDir = File(appContext.cacheDir, "apk-updates").apply { mkdirs() }
            val destFile = File(updateDir, "xiaoyaohe-${release.version}-android-release.apk")

            try {
                // 如果已有同版本完整安装包且 SHA-256 吻合，直接复用免重复下载
                if (destFile.exists() && release.sha256.isNotBlank()) {
                    _state.value = NativeUpdateState.Verifying(release)
                    val existingHash = ApkIntegrity.sha256Hex(destFile)
                    if (existingHash.equals(release.sha256, ignoreCase = true)) {
                        val ready = NativeUpdateState.ReadyToInstall(release, destFile)
                        _state.value = ready
                        return@withContext ready
                    } else {
                        destFile.delete()
                    }
                }

                _state.value = NativeUpdateState.Downloading(
                    release = release,
                    receivedBytes = 0L,
                    totalBytes = release.fileSize,
                    percent = 0,
                    speedBytesPerSec = 0L,
                    threads = DOWNLOAD_THREADS,
                    reconnecting = false,
                    attempt = 0,
                    maxAttempts = 6,
                )

                val downloader = ResumableHttpDownloader(DOWNLOAD_THREADS)
                downloader.downloadDetailed(
                    release.apkUrl,
                    destFile,
                ) { received, total, percent, reconnecting, attempt, maxAttempts, _, threads, speedBps ->
                    _state.value = NativeUpdateState.Downloading(
                        release = release,
                        receivedBytes = received,
                        totalBytes = if (total > 0) total else release.fileSize,
                        percent = percent.coerceIn(0, 100),
                        speedBytesPerSec = speedBps.coerceAtLeast(0L),
                        threads = if (threads > 0) threads else DOWNLOAD_THREADS,
                        reconnecting = reconnecting,
                        attempt = attempt,
                        maxAttempts = maxAttempts,
                    )
                }

                _state.value = NativeUpdateState.Verifying(release)
                if (release.sha256.isNotBlank()) {
                    val actualHash = ApkIntegrity.sha256Hex(destFile)
                    if (!actualHash.equals(release.sha256, ignoreCase = true)) {
                        destFile.delete()
                        ResumableHttpDownloader.cleanupPartialFiles(destFile)
                        throw IllegalStateException("安装包完整性校验未通过，已清理损坏文件，请重新下载")
                    }
                }

                val ready = NativeUpdateState.ReadyToInstall(release, destFile)
                _state.value = ready
                ready
            } catch (error: Throwable) {
                val err = NativeUpdateState.Error(
                    message = error.message?.takeIf { it.isNotBlank() } ?: "下载中断，点击可从断点继续",
                    release = release,
                )
                _state.value = err
                err
            }
        }
    }

    /**
     * 拉起系统原生安装器；若未授予「安装未知应用」权限，先引导至系统授权页。
     * @return true 表示已拉起安装器；false 表示跳转了授权设置页。
     */
    fun launchSystemInstaller(apkFile: File): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !appContext.packageManager.canRequestPackageInstalls()
        ) {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${appContext.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            appContext.startActivity(intent)
            return false
        }

        val uri = FileProvider.getUriForFile(
            appContext,
            "${BuildConfig.APPLICATION_ID}.fileprovider",
            apkFile,
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        appContext.startActivity(installIntent)
        return true
    }

    fun snoozeUntilTomorrow() {
        val tomorrow = System.currentTimeMillis() + TimeUnit.HOURS.toMillis(24)
        prefs.edit().putLong(KEY_SNOOZE_UNTIL, tomorrow).apply()
        _state.value = NativeUpdateState.Idle
    }

    fun skipVersion(versionCode: Int) {
        prefs.edit().putInt(KEY_SKIPPED_CODE, versionCode).apply()
        _state.value = NativeUpdateState.Idle
    }

    private fun isSuppressed(versionCode: Int): Boolean {
        if (prefs.getInt(KEY_SKIPPED_CODE, -1) == versionCode) return true
        val snoozeUntil = prefs.getLong(KEY_SNOOZE_UNTIL, 0L)
        return snoozeUntil > System.currentTimeMillis()
    }

    private fun parseManifest(raw: String): ReleaseInfo? {
        val json = JSONObject(raw)
        val version = json.optString("version").trim()
        val versionCode = json.optInt("versionCode", -1)
        if (version.isBlank() || versionCode <= 0) return null

        val rawUrl = json.optString("apkUrl").ifBlank { json.optString("downloadUrl") }.trim()
        val resolvedUrl = when {
            rawUrl.startsWith("http://") || rawUrl.startsWith("https://") -> rawUrl
            rawUrl.startsWith("/") -> "$CLOUD_ORIGIN$rawUrl"
            else -> "$CLOUD_ORIGIN/api/download?tag=v$version"
        }

        val notesList = buildList {
            val notesArray = json.optJSONArray("notes")
            if (notesArray != null) {
                for (i in 0 until notesArray.length()) {
                    val line = notesArray.optString(i).trim()
                    if (line.isNotBlank()) add(line)
                }
            } else {
                val notesText = json.optString("releaseNotes").ifBlank { json.optString("notes") }
                notesText.lines()
                    .map { it.trim().removePrefix("-").removePrefix("•").trim() }
                    .filter { it.isNotBlank() }
                    .take(4)
                    .forEach { add(it) }
            }
        }

        return ReleaseInfo(
            version = version,
            versionCode = versionCode,
            apkUrl = resolvedUrl,
            fileSize = json.optLong("fileSize", 0L),
            sha256 = json.optString("sha256").trim(),
            notes = notesList.ifEmpty { listOf("优化整体使用流畅度与稳定性") },
            publishedAt = json.optString("publishedAt").trim(),
        )
    }
}

fun formatByteSize(bytes: Long): String {
    if (bytes <= 0L) return "--"
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1.0) String.format("%.1f MB", mb) else String.format("%d KB", bytes / 1024)
}

fun formatSpeed(bytesPerSec: Long): String {
    if (bytesPerSec <= 0L) return "连接中..."
    val mb = bytesPerSec / (1024.0 * 1024.0)
    return if (mb >= 1.0) String.format("%.2f MB/s", mb) else String.format("%d KB/s", bytesPerSec / 1024)
}
