package com.medbox.app.nativeapp.platform.reminders

import android.content.Context
import com.medbox.app.AlarmContractBridge
import com.medbox.app.nativeapp.data.MedboxDatabase
import com.medbox.app.nativeapp.data.preferences.NativePreferencesStore
import com.medbox.app.nativeapp.domain.schedule.MedicationScheduleEngine
import com.medbox.app.nativeapp.domain.schedule.ReminderPlanBuilder
import com.medbox.app.nativeapp.domain.schedule.ScheduledReminderAlarm
import org.json.JSONObject
import java.time.ZoneId

data class ReminderPermissionStatus(
    val notificationsEnabled: Boolean,
    val exactAlarmAllowed: Boolean,
    val fullScreenAllowed: Boolean,
    val overlayAllowed: Boolean
) {
    val allCriticalReady: Boolean
        get() = notificationsEnabled && exactAlarmAllowed && fullScreenAllowed
}

interface AlarmPlatformAdapter {
    fun ensureChannels()
    fun reconcileAlarms(alarms: List<ScheduledReminderAlarm>)
    fun cancelTag(tag: String)
    fun cancelAll()
    fun cancelActiveAlarmNotifications()
    fun checkPermissions(): ReminderPermissionStatus
}

class AndroidAlarmPlatformAdapter(
    private val context: Context
) : AlarmPlatformAdapter {
    private val appContext = context.applicationContext

    override fun ensureChannels() {
        NativeNotificationChannels.ensureAllChannels(appContext)
    }

    override fun reconcileAlarms(alarms: List<ScheduledReminderAlarm>) {
        val payloads = alarms.map { it.toAlarmPayloadJson() }
        AlarmContractBridge.reconcile(appContext, payloads)
    }

    override fun cancelTag(tag: String) {
        AlarmContractBridge.cancelTag(appContext, tag)
    }

    override fun cancelAll() {
        AlarmContractBridge.cancelAll(appContext)
    }

    override fun cancelActiveAlarmNotifications() {
        AlarmContractBridge.cancelAllActiveAlarmNotifications(appContext)
    }

    override fun checkPermissions(): ReminderPermissionStatus = ReminderPermissionStatus(
        notificationsEnabled = AlarmContractBridge.areNotificationsEnabled(appContext),
        exactAlarmAllowed = AlarmContractBridge.canScheduleExactAlarms(appContext),
        fullScreenAllowed = AlarmContractBridge.canUseFullScreen(appContext),
        overlayAllowed = AlarmContractBridge.canDrawOverlays(appContext)
    )
}

/**
 * Pure native reminder scheduler decoupled from Capacitor plugins.
 * Builds deterministic alarm plans directly from Room + DataStore and keeps AlarmManager synchronized
 * across intake check-ins, undos, edits, reboots, timezone changes, and package replacements.
 */
class AlarmScheduler(
    private val db: MedboxDatabase,
    private val preferencesStore: NativePreferencesStore,
    private val platform: AlarmPlatformAdapter,
    private val zoneProvider: () -> ZoneId = { ZoneId.systemDefault() }
) {
    constructor(context: Context, db: MedboxDatabase, preferencesStore: NativePreferencesStore) : this(
        db = db,
        preferencesStore = preferencesStore,
        platform = AndroidAlarmPlatformAdapter(context)
    )

    fun checkPermissions(): ReminderPermissionStatus = platform.checkPermissions()

    suspend fun reconcileFromDatabase(
        nowMillis: Long = System.currentTimeMillis(),
        horizonDays: Int = ReminderPlanBuilder.DEFAULT_HORIZON_DAYS
    ): List<ScheduledReminderAlarm> {
        platform.ensureChannels()
        val prefs = preferencesStore.snapshot()
        if (!prefs.notificationsEnabled) {
            platform.cancelAll()
            return emptyList()
        }

        val zone = zoneProvider()
        val today = MedicationScheduleEngine.toLocalDate(nowMillis, zone)
        val meds = db.medicationDao().listActive()
        val rules = db.reminderRuleDao().listActive()
        val storedRevs = db.scheduleRevisionDao().listAll()
        val periods = db.reminderPeriodDao().listAll()
        val (startMillis, _) = MedicationScheduleEngine.localDayBounds(today, zone)
        val endDate = MedicationScheduleEngine.addLocalDays(today, horizonDays.toLong())
        val (_, endMillis) = MedicationScheduleEngine.localDayBounds(endDate, zone)
        val logs = db.intakeLogDao().listByDueRange(startMillis, endMillis)

        val revisions = MedicationScheduleEngine.resolveEffectiveRevisions(
            meds = meds,
            rules = rules,
            storedRevisions = storedRevs,
            today = today,
            zoneId = zone
        )

        val alarms = ReminderPlanBuilder.buildPlan(
            meds = meds,
            revisions = revisions,
            logs = logs,
            periods = periods,
            nowMillis = nowMillis,
            horizonDays = horizonDays,
            scanVerifyEnabled = prefs.alarmScanVerifyEnabled,
            scanVerifyToken = prefs.alarmScanVerifyToken,
            slideUnlockEnabled = prefs.alarmSlideUnlockEnabled,
            zoneId = zone
        )

        platform.reconcileAlarms(alarms)
        return alarms
    }

    fun cancelGroupReminder(localDate: String, slot: String) {
        platform.cancelTag(ReminderPlanBuilder.groupTag(localDate, slot))
        platform.cancelActiveAlarmNotifications()
    }

    fun cancelAll() {
        platform.cancelAll()
        platform.cancelActiveAlarmNotifications()
    }
}
