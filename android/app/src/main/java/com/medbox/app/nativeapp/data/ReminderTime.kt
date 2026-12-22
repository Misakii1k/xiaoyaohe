package com.medbox.app.nativeapp.data

internal val reminderClock = Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]")

/** Android writes time, while the legacy web client writes timeLocal. */
internal fun readReminderTime(time: String?, timeLocal: String?, fallback: String = "08:00"): String =
    time?.trim()?.takeIf(reminderClock::matches)
        ?: timeLocal?.trim()?.takeIf(reminderClock::matches)
        ?: fallback
