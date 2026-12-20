package com.medbox.app.nativeapp.platform.security

import android.app.NotificationManager
import android.content.Context
import android.os.Build
import com.medbox.app.BuildConfig
import com.medbox.app.nativeapp.data.MedboxDatabase
import com.medbox.app.nativeapp.data.repository.PhotoStorageRepository
import com.medbox.app.nativeapp.platform.power.NativePowerSettings
import com.medbox.app.nativeapp.platform.reminders.NativeNotificationChannels
import com.medbox.app.nativeapp.platform.reminders.ReminderPermissionStatus
import java.io.File

data class StorageUsageSummary(
    val dbBytes: Long,
    val photosBytes: Long,
    val cacheBytes: Long,
    val photoCount: Int,
    val medCount: Int,
    val intakeLogCount: Int,
    val inventoryOpCount: Int
)

data class ChannelGradeSnapshot(
    val alarmChannelImportance: Int?,
    val updateChannelImportance: Int?,
    val updateChannelSilentVerified: Boolean
)

/**
 * Native storage breakdown, avatar private persistence, safe cache pruning, and
 * secret-redacted diagnostics collector. Never reads or includes Keystore secrets.
 */
class NativeSecurityAndStorageService(
    private val context: Context,
    private val db: MedboxDatabase,
    private val photoDir: File
) {
    private val avatarFile = File(context.applicationContext.filesDir, "user_profile_avatar.jpg")

    fun getAvatarPathIfExists(): String? = avatarFile.takeIf { it.isFile && it.length() > 0L }?.absolutePath

    fun saveAvatarBytes(jpegBytes: ByteArray): String {
        val tmp = File(avatarFile.parentFile, "${avatarFile.name}.tmp")
        tmp.writeBytes(jpegBytes)
        if (avatarFile.exists()) avatarFile.delete()
        if (!tmp.renameTo(avatarFile)) {
            avatarFile.writeBytes(jpegBytes)
            tmp.delete()
        }
        return avatarFile.absolutePath
    }

    fun clearAvatar() {
        runCatching { if (avatarFile.exists()) avatarFile.delete() }
    }

    suspend fun computeStorageSummary(): StorageUsageSummary {
        val dbFile = context.getDatabasePath(MedboxDatabase.DATABASE_NAME)
        val dbBytes = (dbFile?.length() ?: 0L) +
            File("${dbFile?.path}-wal").takeIf { it.isFile }?.length().let { it ?: 0L }
        val photosBytes = directorySize(photoDir)
        val cacheBytes = directorySize(context.cacheDir)
        return StorageUsageSummary(
            dbBytes = dbBytes,
            photosBytes = photosBytes,
            cacheBytes = cacheBytes,
            photoCount = db.photoDao().countAll(),
            medCount = db.medicationDao().listActive().size,
            intakeLogCount = db.intakeLogDao().countAll(),
            inventoryOpCount = db.inventoryOperationDao().countAll()
        )
    }

    /**
     * Deletes temporary cache files and unreferenced orphan photo files only.
     * Never deletes active database tables or referenced medication photos.
     */
    suspend fun cleanSafeCacheAndOrphans(): Long {
        var reclaimed = 0L
        context.cacheDir?.listFiles()?.forEach { child ->
            if (child.name != "legacy_migration_staging") {
                reclaimed += deleteRecursivelyCountBytes(child)
            }
        }
        if (photoDir.isDirectory) {
            val referencedPaths = db.photoDao().listAll().flatMap { p ->
                listOfNotNull(p.filePath, p.originalFilePath)
            }.toSet()
            photoDir.listFiles()?.forEach { f ->
                if (f.isFile && f.absolutePath !in referencedPaths) {
                    val len = f.length()
                    if (f.delete()) reclaimed += len
                }
            }
        }
        return reclaimed
    }

    fun inspectNotificationChannels(): ChannelGradeSnapshot {
        NativeNotificationChannels.ensureAllChannels(context)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return ChannelGradeSnapshot(null, null, true)
        }
        val nm = context.getSystemService(NotificationManager::class.java)
        val alarm = nm?.getNotificationChannel(NativeNotificationChannels.CHANNEL_ALARM)
        val update = nm?.getNotificationChannel(NativeNotificationChannels.CHANNEL_APP_UPDATE)
        val updateSilent = update != null &&
            update.importance <= NotificationManager.IMPORTANCE_LOW &&
            update.sound == null &&
            !update.shouldVibrate()
        return ChannelGradeSnapshot(
            alarmChannelImportance = alarm?.importance,
            updateChannelImportance = update?.importance,
            updateChannelSilentVerified = updateSilent
        )
    }

    /**
     * Builds a plain, shareable diagnostics summary containing zero secrets or personal tokens.
     */
    suspend fun buildSanitizedDiagnosticsReport(
        permissions: ReminderPermissionStatus,
        batteryWhitelist: Boolean
    ): String {
        val device = NativePowerSettings.getDeviceInfo()
        val usage = computeStorageSummary()
        val channels = inspectNotificationChannels()
        return buildString {
            appendLine("小药盒原生诊断摘要（已脱敏，不含任何密钥或令牌）")
            appendLine("应用版本：${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})")
            appendLine("设备型号：${device.manufacturer} ${device.model} (Android API ${device.sdkInt}, OEM=${device.matchedOem})")
            appendLine("权限状态：通知=${permissions.notificationsEnabled}，精确闹钟=${permissions.exactAlarmAllowed}，全屏提醒=${permissions.fullScreenAllowed}，悬浮窗=${permissions.overlayAllowed}，电池白名单=$batteryWhitelist")
            appendLine("通知通道：用药强提醒等级=${channels.alarmChannelImportance ?: "N/A"}，更新静默通道等级=${channels.updateChannelImportance ?: "N/A"}（静默验证=${channels.updateChannelSilentVerified}）")
            appendLine("数据统计：在库药品=${usage.medCount}，服药记录=${usage.intakeLogCount}，库存流水=${usage.inventoryOpCount}，药盒照片=${usage.photoCount}")
            appendLine("存储占用：数据库=${formatBytes(usage.dbBytes)}，照片=${formatBytes(usage.photosBytes)}，缓存=${formatBytes(usage.cacheBytes)}")
            appendLine("后台保活：纯原生 AlarmManager 调度，已移除 WebView 常驻保活依赖")
        }
    }

    private fun directorySize(dir: File?): Long {
        if (dir == null || !dir.exists()) return 0L
        if (dir.isFile) return dir.length()
        return dir.listFiles()?.sumOf { directorySize(it) } ?: 0L
    }

    private fun deleteRecursivelyCountBytes(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) {
            val len = file.length()
            return if (file.delete()) len else 0L
        }
        var freed = 0L
        file.listFiles()?.forEach { freed += deleteRecursivelyCountBytes(it) }
        file.delete()
        return freed
    }

    companion object {
        fun formatBytes(bytes: Long): String = when {
            bytes < 1024L -> "${bytes} B"
            bytes < 1024L * 1024L -> "${bytes / 1024L} KB"
            else -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
        }
    }
}
