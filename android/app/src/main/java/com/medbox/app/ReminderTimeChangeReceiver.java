package com.medbox.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Re-evaluates native medication alarm schedules after wall-clock or timezone changes. */
public class ReminderTimeChangeReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (Intent.ACTION_TIME_CHANGED.equals(action) || Intent.ACTION_TIMEZONE_CHANGED.equals(action)) {
            MedicationAlarmContract.restoreScheduled(context);
            PendingResult pending = goAsync();
            com.medbox.app.nativeapp.platform.reminders.NativeAlarmRescheduleHelper
                .rescheduleIfNativeActive(context, pending::finish);
        }
    }
}
