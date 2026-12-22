package com.medbox.app.nativeapp.platform.power

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

data class NativeDeviceInfo(
    val manufacturer: String,
    val brand: String,
    val model: String,
    val sdkInt: Int,
    val matchedOem: String
) {
    val oemDisplayName: String
        get() = when (matchedOem) {
            "xiaomi" -> "小米 / 红米 (HyperOS / MIUI)"
            "huawei" -> "华为 / 荣耀 (HarmonyOS / EMUI)"
            "oppo" -> "OPPO / 一加 / realme (ColorOS)"
            "vivo" -> "vivo / iQOO (OriginOS)"
            else -> manufacturer.ifBlank { "Android 标准系统" }
        }
}

/**
 * Pure Kotlin Android system power, permission, and OEM keep-alive helper
 * replacing Capacitor `PowerSettingsPlugin.java`.
 */
object NativePowerSettings {

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun requestIgnoreBatteryOptimizations(context: Context): Boolean {
        if (isIgnoringBatteryOptimizations(context)) return true
        return tryStart(
            context,
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                .setData(Uri.parse("package:${context.packageName}"))
        ) || openAppSettings(context)
    }

    fun openAppSettings(context: Context): Boolean = tryStart(
        context,
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            .setData(Uri.fromParts("package", context.packageName, null))
    )

    fun openNotificationSettings(context: Context): Boolean {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(Uri.fromParts("package", context.packageName, null))
        }
        return tryStart(context, intent) || openAppSettings(context)
    }

    fun openExactAlarmSettings(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                .setData(Uri.parse("package:${context.packageName}"))
            if (tryStart(context, intent)) return true
        }
        return openAppSettings(context)
    }

    fun openFullScreenIntentSettings(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val intent = Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT)
                .setData(Uri.parse("package:${context.packageName}"))
            if (tryStart(context, intent)) return true
        }
        return openNotificationSettings(context)
    }

    fun openOverlaySettings(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
                .setData(Uri.parse("package:${context.packageName}"))
            if (tryStart(context, intent)) return true
        }
        return openAppSettings(context)
    }

    fun getDeviceInfo(): NativeDeviceInfo {
        val manufacturer = Build.MANUFACTURER.orEmpty()
        val brand = Build.BRAND.orEmpty()
        return NativeDeviceInfo(
            manufacturer = manufacturer,
            brand = brand,
            model = Build.MODEL.orEmpty(),
            sdkInt = Build.VERSION.SDK_INT,
            matchedOem = detectOemBrand(manufacturer, brand)
        )
    }

    fun detectOemBrand(manufacturer: String?, brand: String?): String {
        val m = manufacturer.orEmpty().lowercase()
        val b = brand.orEmpty().lowercase()
        return when {
            "xiaomi" in m || "redmi" in m || "xiaomi" in b || "redmi" in b -> "xiaomi"
            "huawei" in m || "honor" in m || "huawei" in b || "honor" in b -> "huawei"
            "oppo" in m || "oneplus" in m || "realme" in m || "oppo" in b || "oneplus" in b || "realme" in b -> "oppo"
            "vivo" in m || "iqoo" in m || "vivo" in b || "iqoo" in b -> "vivo"
            else -> "generic"
        }
    }

    fun openOemKeepAliveSettings(context: Context, brandOverride: String? = null): Pair<Boolean, String> {
        val oem = brandOverride?.lowercase()?.takeIf { it.isNotBlank() }
            ?: detectOemBrand(Build.MANUFACTURER, Build.BRAND)
        val pkg = context.packageName
        val opened = when (oem) {
            "xiaomi" -> tryStart(context, Intent("miui.intent.action.APP_PERM_EDITOR").putExtra("extra_pkgname", pkg))
                || tryStart(context, Intent("miui.intent.action.OP_AUTO_START").addCategory(Intent.CATEGORY_DEFAULT).putExtra("extra_pkgname", pkg))
                || tryStart(context, Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")).putExtra("extra_pkgname", pkg))
                || tryStart(context, Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")).putExtra("extra_pkgname", pkg))
            "huawei" -> tryStart(context, Intent().setComponent(ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity")).putExtra("package_name", pkg))
                || tryStart(context, Intent().setComponent(ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.bootstart.BootStartActivity")))
                || tryStart(context, Intent().setComponent(ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity")))
            "oppo" -> tryStart(context, Intent().setComponent(ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity")))
                || tryStart(context, Intent().setComponent(ComponentName("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity")))
                || tryStart(context, Intent().setComponent(ComponentName("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity")))
                || tryStart(context, Intent().setComponent(ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.singlepage.PermissionSinglePageActivity")).putExtra("package_name", pkg))
            "vivo" -> tryStart(context, Intent().setComponent(ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.SoftPermissionDetailActivity")).putExtra("packagename", pkg))
                || tryStart(context, Intent().setComponent(ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.PurviewTabActivity")))
                || tryStart(context, Intent().setComponent(ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity")))
            else -> false
        }
        if (opened) return true to "${oem}_keep_alive"
        val fallback = openAppSettings(context)
        return fallback to "app_details_fallback"
    }

    private fun tryStart(context: Context, intent: Intent): Boolean = runCatching {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    }.getOrDefault(false)
}
