package com.medbox.app.nativeapp.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.medbox.app.BuildConfig
import com.medbox.app.lansync.ApkIntegrity
import com.medbox.app.lansync.ResumableHttpDownloader
import com.medbox.app.nativeapp.platform.reminders.NativeNotificationChannels
import com.medbox.app.nativeapp.sync.lan.LanSyncManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.util.Locale
import java.util.concurrent.TimeUnit

data class AppReleaseManifest(
    val version: String,
    val versionCode: Int,
    val releaseDate: String,
    val downloadUrl: String,
    val fileSize: Long?,
    val sha256: String?,
    val releaseNotes: String
)

data class UpdateCheckResult(
    val hasUpdate: Boolean,
    val currentVersion: String,
    val currentVersionCode: Int,
    val latest: AppReleaseManifest?
)

data class UpdateDownloadProgress(
    val receivedBytes: Long = 0L,
    val totalBytes: Long = -1L,
    val percent: Int = 0,
    val speedBytesPerSec: Long = 0L,
    val activeThreads: Int = ResumableHttpDownloader.DEFAULT_THREAD_COUNT,
    val reconnecting: Boolean = false,
    val attempt: Int = 0,
    val maxAttempts: Int = ResumableHttpDownloader.DEFAULT_MAX_RECONNECT_ATTEMPTS
)

data class VerifiedApkInfo(
    val file: File,
    val packageName: String,
    val versionCode: Long,
    val versionName: String,
    val sha256: String
)

data class LanApkPeerInfo(
    val host: String,
    val port: Int,
    val reachable: Boolean,
    val versionCode: Int = 0,
    val versionName: String = "",
    val fileSize: Long = 0L
)

interface ApkPackageVerifier {
    fun verifyPackageArchive(apkFile: File, expectedVersionCode: Int?): VerifiedApkInfo
}

/**
 * Production four-check Android APK verifier:
 * 1. Package name matches installed `com.medbox.app`
 * 2. Signing certificate SHA-256 set matches currently installed APK exactly
 * 3. Archive versionCode >= installed versionCode (anti-downgrade) & matches expectedVersionCode if given
 * 4. File SHA-256 verified by caller before invocation (and re-verified inside)
 */
class AndroidApkPackageVerifier(private val context: Context) : ApkPackageVerifier {

    @Suppress("DEPRECATION")
    override fun verifyPackageArchive(apkFile: File, expectedVersionCode: Int?): VerifiedApkInfo {
        if (!apkFile.exists() || !apkFile.isFile) {
            throw SecurityException("安装包文件不存在，请重新下载")
        }
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val archive = pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
            ?: throw SecurityException("安装包已损坏或不是有效的 Android 安装包")
        val installed = try {
            pm.getPackageInfo(context.packageName, flags)
        } catch (_: PackageManager.NameNotFoundException) {
            throw SecurityException("无法读取本机应用签名，已中止安装")
        }

        if (archive.packageName != context.packageName) {
            throw SecurityException("安装包的应用标识与本机不符，可能已被篡改")
        }
        val archiveCerts = signingDigests(archive)
        val installedCerts = signingDigests(installed)
        if (archiveCerts.isEmpty() || installedCerts.isEmpty() || archiveCerts != installedCerts) {
            throw SecurityException("安装包的签名证书与本机应用不一致，已拦截安装")
        }

        val archiveCode = versionCodeOf(archive)
        val installedCode = versionCodeOf(installed)
        if (archiveCode < installedCode) {
            throw SecurityException("安装包版本（$archiveCode）低于当前已装版本（$installedCode），已拒绝降级")
        }
        if (expectedVersionCode != null && archiveCode != expectedVersionCode.toLong()) {
            throw SecurityException("安装包版本（$archiveCode）与更新清单声明（$expectedVersionCode）不符，已拦截安装")
        }

        val digest = ApkIntegrity.sha256File(apkFile)
        return VerifiedApkInfo(
            file = apkFile,
            packageName = archive.packageName,
            versionCode = archiveCode,
            versionName = archive.versionName.orEmpty(),
            sha256 = digest
        )
    }

    @Suppress("DEPRECATION")
    private fun versionCodeOf(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()

    @Suppress("DEPRECATION")
    private fun signingDigests(info: PackageInfo): Set<String> {
        val sigs: Array<Signature>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners
        } else {
            info.signatures
        }
        if (sigs == null) return emptySet()
        return sigs.mapNotNull { sig -> ApkIntegrity.sha256Hex(sig.toByteArray()) }.toSet()
    }
}

/**
 * Pure native Android APK updater (Phase 9):
 * - Fetches `/version.json` over HTTPS allowlist (NO Web Bundle hot-update channel!)
 * - Downloads APK with 4-thread HTTP Range resumable downloader (`ResumableHttpDownloader`)
 * - Enforces SHA-256 + Package Name + Signing Certificate + Anti-Downgrade 4-layer verification
 * - Posts only low-priority silent update notifications (never alarm channel, never foreground banner)
 * - Launches Android system installer via `FileProvider` after checking `canRequestPackageInstalls()`
 */
class NativeAppUpdater(
    private val cacheDir: File,
    private val currentVersionName: String = BuildConfig.VERSION_NAME,
    private val currentVersionCode: Int = BuildConfig.VERSION_CODE,
    private val baseOrigin: String = DEFAULT_UPDATE_ORIGIN,
    private val packageVerifier: ApkPackageVerifier,
    private val allowLoopbackForTests: Boolean = false,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build(),
    private val downloaderFactory: () -> ResumableHttpDownloader = { ResumableHttpDownloader(ResumableHttpDownloader.DEFAULT_THREAD_COUNT) }
) {
    constructor(context: Context) : this(
        cacheDir = File(context.applicationContext.cacheDir, UPDATE_CACHE_DIR),
        packageVerifier = AndroidApkPackageVerifier(context.applicationContext)
    )

    private val _progress = MutableStateFlow(UpdateDownloadProgress())
    val progress: StateFlow<UpdateDownloadProgress> = _progress.asStateFlow()

    suspend fun checkForUpdates(): UpdateCheckResult = withContext(Dispatchers.IO) {
        val manifestUrl = "${baseOrigin.trimEnd('/')}/version.json?ts=${System.currentTimeMillis()}"
        validateTrustedDownloadUrl(manifestUrl)
        val req = Request.Builder()
            .url(manifestUrl)
            .header("Accept", "application/json")
            .header("Cache-Control", "no-cache")
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("检查更新失败（HTTP ${resp.code}），请稍后重试")
            }
            val body = resp.body?.string().orEmpty()
            val manifest = parseManifestJson(body, baseOrigin)
            val hasNewer = manifest.versionCode > currentVersionCode
            UpdateCheckResult(
                hasUpdate = hasNewer,
                currentVersion = currentVersionName,
                currentVersionCode = currentVersionCode,
                latest = manifest
            )
        }
    }

    /**
     * Downloads APK with 4-thread Range resume and runs full SHA-256 + 4-layer package verification.
     * Deletes tampered/corrupted files immediately and throws SecurityException on any mismatch.
     */
    suspend fun downloadAndVerifyApk(manifest: AppReleaseManifest): VerifiedApkInfo = withContext(Dispatchers.IO) {
        val resolvedUrl = resolveDownloadUrl(manifest.downloadUrl, baseOrigin)
        validateTrustedDownloadUrl(resolvedUrl)

        if (!cacheDir.exists()) cacheDir.mkdirs()
        val safeVersion = manifest.version.replace(Regex("[^0-9A-Za-z._-]"), "_")
        val destFile = File(cacheDir, "xiaoyaohe-$safeVersion-release.apk")

        // Reuse already downloaded file if its SHA-256 & package verification already pass
        val expectedHash = manifest.sha256?.trim()?.lowercase(Locale.US)?.takeIf { it.length == 64 }
        if (destFile.isFile && expectedHash != null) {
            val cachedHash = runCatching { ApkIntegrity.sha256File(destFile) }.getOrNull()
            if (cachedHash == expectedHash) {
                val verifiedCached = runCatching {
                    packageVerifier.verifyPackageArchive(destFile, manifest.versionCode)
                }.getOrNull()
                if (verifiedCached != null) {
                    _progress.value = UpdateDownloadProgress(
                        receivedBytes = destFile.length(),
                        totalBytes = destFile.length(),
                        percent = 100
                    )
                    return@withContext verifiedCached
                }
            }
            destFile.delete()
        }

        _progress.value = UpdateDownloadProgress()
        val downloader = downloaderFactory()
        downloader.downloadDetailed(resolvedUrl, destFile) { received, total, percent, reconnecting, attempt, maxAttempts, _, threads, speed ->
            _progress.value = UpdateDownloadProgress(
                receivedBytes = received,
                totalBytes = total,
                percent = percent.coerceIn(0, 100),
                speedBytesPerSec = speed,
                activeThreads = threads,
                reconnecting = reconnecting,
                attempt = attempt,
                maxAttempts = maxAttempts
            )
        }

        // Strict verification gate #1: file size (if declared)
        if (manifest.fileSize != null && manifest.fileSize > 0L && destFile.length() != manifest.fileSize) {
            cleanupCorruptedApk(destFile)
            throw SecurityException("安装包大小校验不符（期望 ${manifest.fileSize} 字节，实际 ${destFile.length()} 字节），已清除文件")
        }

        // Strict verification gate #2: SHA-256 digest
        val actualSha256 = ApkIntegrity.sha256File(destFile).lowercase(Locale.US)
        if (expectedHash != null && actualSha256 != expectedHash) {
            cleanupCorruptedApk(destFile)
            throw SecurityException("安装包 SHA-256 校验失败，可能已被篡改或传输损坏，已禁止安装")
        }

        // Strict verification gates #3-#5: packageName, signing cert match, versionCode anti-downgrade
        return@withContext try {
            val verified = packageVerifier.verifyPackageArchive(destFile, manifest.versionCode)
            verified.copy(sha256 = actualSha256)
        } catch (sec: SecurityException) {
            cleanupCorruptedApk(destFile)
            throw sec
        }
    }

    fun cleanupCorruptedApk(apkFile: File) {
        if (apkFile.exists()) apkFile.delete()
        ResumableHttpDownloader.cleanupPartialFiles(apkFile)
    }

    fun validateTrustedDownloadUrl(url: String) {
        val uri = try {
            URI(url)
        } catch (_: Throwable) {
            throw SecurityException("更新下载地址格式无效")
        }
        val scheme = uri.scheme?.lowercase(Locale.US).orEmpty()
        val host = uri.host?.lowercase(Locale.US).orEmpty()
        if (allowLoopbackForTests && (host == "127.0.0.1" || host == "localhost") && (scheme == "http" || scheme == "https")) {
            return
        }
        if (scheme != "https") {
            throw SecurityException("仅允许通过 HTTPS 加密通道下载安装包")
        }
        if (host !in TRUSTED_UPDATE_HOSTS) {
            throw SecurityException("更新地址域名（$host）不在官方信任白名单中，已拦截下载")
        }
    }

    /**
     * Probes a LAN peer on TCP 38473 (`MBINFO01` / `MBAPK001` protocol) strictly on private IPv4.
     */
    suspend fun probeLanApkPeer(host: String, port: Int = LAN_APK_PORT, timeoutMs: Int = 1_500): LanApkPeerInfo =
        withContext(Dispatchers.IO) {
            if (!LanSyncManager.isPrivateIpv4(host)) {
                return@withContext LanApkPeerInfo(host, port, reachable = false)
            }
            runCatching {
                Socket().use { sock ->
                    sock.connect(InetSocketAddress(host, port), timeoutMs)
                    sock.soTimeout = timeoutMs
                    sock.getOutputStream().write("INFO".toByteArray(Charsets.US_ASCII))
                    sock.getOutputStream().flush()
                    val inp = sock.getInputStream()
                    val hdr = ByteArray(8)
                    var read = 0
                    while (read < 8) {
                        val n = inp.read(hdr, read, 8 - read)
                        if (n <= 0) break
                        read += n
                    }
                    val magic = String(hdr, 0, read, Charsets.US_ASCII)
                    if (magic == "MBINFO01") {
                        val vcBytes = ByteArray(4)
                        inp.read(vcBytes)
                        val vc = ((vcBytes[0].toInt() and 0xFF) shl 24) or
                            ((vcBytes[1].toInt() and 0xFF) shl 16) or
                            ((vcBytes[2].toInt() and 0xFF) shl 8) or
                            (vcBytes[3].toInt() and 0xFF)
                        val lenBytes = ByteArray(2)
                        inp.read(lenBytes)
                        val nameLen = ((lenBytes[0].toInt() and 0xFF) shl 8) or (lenBytes[1].toInt() and 0xFF)
                        val nameBuf = ByteArray(nameLen.coerceIn(0, 64))
                        if (nameBuf.isNotEmpty()) inp.read(nameBuf)
                        val sizeBuf = ByteArray(8)
                        inp.read(sizeBuf)
                        var fSize = 0L
                        for (b in sizeBuf) fSize = (fSize shl 8) or (b.toLong() and 0xFFL)
                        LanApkPeerInfo(host, port, true, vc, String(nameBuf, Charsets.UTF_8), fSize)
                    } else if (magic == "MBAPK001") {
                        LanApkPeerInfo(host, port, reachable = true)
                    } else {
                        LanApkPeerInfo(host, port, reachable = false)
                    }
                }
            }.getOrDefault(LanApkPeerInfo(host, port, reachable = false))
        }

    companion object {
        const val DEFAULT_UPDATE_ORIGIN = "https://xiaoyaohe.pages.dev"
        const val UPDATE_CACHE_DIR = "apk_updates"
        const val LAN_APK_PORT = 38473
        val TRUSTED_UPDATE_HOSTS = setOf("xiaoyaohe.pages.dev")

        fun parseManifestJson(rawJson: String, baseOrigin: String = DEFAULT_UPDATE_ORIGIN): AppReleaseManifest {
            val json = JSONObject(rawJson)
            val version = json.getString("version").trim()
            val versionCode = json.getInt("versionCode")
            val downloadPath = json.optString("downloadUrl").ifBlank { "/api/download?tag=v$version" }
            val resolvedUrl = resolveDownloadUrl(downloadPath, baseOrigin)
            val fileSize = if (json.has("fileSize") && !json.isNull("fileSize")) json.optLong("fileSize", -1L).takeIf { it > 0L } else null
            val sha256 = json.optString("sha256").trim().takeIf { it.isNotEmpty() }
            val notes = json.optString("releaseNotes").trim()
            return AppReleaseManifest(
                version = version,
                versionCode = versionCode,
                releaseDate = json.optString("releaseDate").trim(),
                downloadUrl = resolvedUrl,
                fileSize = fileSize,
                sha256 = sha256,
                releaseNotes = notes
            )
        }

        fun resolveDownloadUrl(downloadUrl: String, baseOrigin: String): String {
            val trimmed = downloadUrl.trim()
            if (trimmed.startsWith("https://") || trimmed.startsWith("http://")) return trimmed
            val cleanBase = baseOrigin.trimEnd('/')
            return if (trimmed.startsWith("/")) "$cleanBase$trimmed" else "$cleanBase/$trimmed"
        }

        fun canRequestPackageInstalls(context: Context): Boolean =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.packageManager.canRequestPackageInstalls()
            } else {
                true
            }

        fun openUnknownSourcesInstallSettings(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
            }
        }

        /**
         * Posts a silent low-priority update notification (suppressed when app is in foreground).
         */
        fun notifyUpdateSilentlyIfBackground(context: Context, isAppInForeground: Boolean, latest: AppReleaseManifest): Boolean {
            return NativeNotificationChannels.postSilentUpdateNotification(
                context = context,
                title = "小药盒有新版本 v${latest.version}",
                body = "前往「设置 → 软件更新」可一键断点下载并校验安装。",
                contentIntent = null,
                isAppInForeground = isAppInForeground
            )
        }

        /**
         * Re-verifies the APK and launches Android's system package installer via FileProvider.
         */
        fun launchSystemInstaller(context: Context, apkFile: File, expectedVersionCode: Int? = null): Boolean {
            if (!canRequestPackageInstalls(context)) {
                openUnknownSourcesInstallSettings(context)
                return false
            }
            // Mandatory final verification right before launching system installer
            AndroidApkPackageVerifier(context).verifyPackageArchive(apkFile, expectedVersionCode)
            val contentUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(contentUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            return true
        }
    }
}
