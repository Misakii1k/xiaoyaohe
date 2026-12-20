package com.medbox.app.nativeapp.platform.reminders

import android.content.Context
import com.medbox.app.nativeapp.data.MedboxDatabase
import com.medbox.app.nativeapp.data.preferences.NativePreferencesStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Safe entry point called by Boot / TimeChange receivers to re-project Room-backed alarms
 * when native data migration is complete (leaves legacy WebView alarms untouched before cutover).
 */
object NativeAlarmRescheduleHelper {
    @JvmStatic
    fun rescheduleIfNativeActive(context: Context, onFinished: Runnable? = null) {
        val appContext = context.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val prefs = NativePreferencesStore(appContext)
                if (prefs.snapshot().legacyMigrationCompleted) {
                    val db = MedboxDatabase.getInstance(appContext)
                    AlarmScheduler(appContext, db, prefs).reconcileFromDatabase()
                }
            } catch (_: Throwable) {
                // Keep boot/time-change receivers resilient; existing restoreScheduled already restored payloads.
            } finally {
                onFinished?.run()
            }
        }
    }
}
