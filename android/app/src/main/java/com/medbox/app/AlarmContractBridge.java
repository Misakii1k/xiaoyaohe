package com.medbox.app;

import android.app.AlarmManager;
import android.content.Context;
import android.os.Build;
import androidx.core.app.NotificationManagerCompat;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.List;

/**
 * Pure Android bridge exposing package-private [MedicationAlarmContract] operations to
 * Kotlin native services without depending on Capacitor plugins.
 */
public final class AlarmContractBridge {
    public static final String CHANNEL_STRONG = MedicationAlarmContract.CHANNEL_STRONG;
    public static final String CHANNEL_ALARM = MedicationAlarmContract.CHANNEL_ALARM;

    private AlarmContractBridge() {}

    public static void ensureAlarmChannels(Context context) {
        MedicationAlarmContract.ensureChannels(context);
    }

    public static void testStrongAlarm(Context context, boolean slideUnlock) throws JSONException {
        JSONObject payload = new JSONObject()
            .put("id", 0x5445)
            .put("tag", "medbox-test-strong")
            .put("at", System.currentTimeMillis())
            .put("mode", "strong")
            .put("title", "测试强提醒")
            .put("body", "本次测试不会记录服药或扣除库存")
            .put("testAlarm", true)
            .put("slideUnlock", slideUnlock);
        MedicationAlarmContract.showNotification(context, payload);
    }

    public static boolean areNotificationsEnabled(Context context) {
        return NotificationManagerCompat.from(context).areNotificationsEnabled();
    }

    public static boolean canScheduleExactAlarms(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true;
        AlarmManager manager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        return manager != null && manager.canScheduleExactAlarms();
    }

    public static boolean canUseFullScreen(Context context) {
        return MedicationAlarmContract.canUseFullScreen(context);
    }

    public static boolean canDrawOverlays(Context context) {
        return MedicationAlarmContract.canDrawOverlays(context);
    }

    public static void reconcile(Context context, List<JSONObject> payloads) throws JSONException {
        MedicationAlarmContract.ensureChannels(context);
        MedicationAlarmContract.cancelAll(context);
        for (JSONObject payload : payloads) {
            MedicationAlarmContract.schedule(context, payload);
        }
    }

    public static void cancelTag(Context context, String tag) {
        if (tag == null || tag.isEmpty()) return;
        MedicationAlarmContract.cancelTag(context, tag);
    }

    public static void cancelAll(Context context) {
        MedicationAlarmContract.cancelAll(context);
    }

    public static void cancelAllActiveAlarmNotifications(Context context) {
        MedicationAlarmContract.cancelAllAlarmNotifications(context);
    }

    public static int restoreScheduled(Context context) {
        return MedicationAlarmContract.restoreScheduled(context);
    }

    public static JSONArray getPendingActions(Context context) {
        return MedicationAlarmContract.getPendingActions(context);
    }

    public static void acknowledgeActions(Context context, List<String> ids) {
        if (ids == null || ids.isEmpty()) return;
        JSONArray arr = new JSONArray();
        for (String id : ids) arr.put(id);
        MedicationAlarmContract.acknowledgeActions(context, arr);
    }

    public static void setRingtonePreference(Context context, String ringtone) {
        String normalized = (ringtone == null || ringtone.trim().isEmpty() || "morning_energy".equals(ringtone.trim()))
            ? "system"
            : ringtone.trim();
        context.getSharedPreferences("medication_alarm_v1", Context.MODE_PRIVATE)
            .edit()
            .putString("alarm_ringtone", normalized)
            .apply();
    }

    public static void setCareModePreference(Context context, boolean enabled) {
        context.getSharedPreferences("medication_alarm_v1", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("care_mode", enabled)
            .apply();
    }
}
