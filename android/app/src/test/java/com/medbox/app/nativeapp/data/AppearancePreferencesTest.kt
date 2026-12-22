package com.medbox.app.nativeapp.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.medbox.app.nativeapp.data.preferences.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class AppearancePreferencesTest {
    private val storage = object : DataStore<Preferences> {
        override val data = MutableStateFlow(emptyPreferences())
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            transform(data.value).also { data.value = it }
    }

    @Test fun localPreferencesSurviveReopeningWithoutOverwritingTheManualPalette() = runTest {
        val store = NativePreferencesStore(storage)
        assertEquals(LayoutDensity.Standard, store.snapshot().layoutDensity)
        store.setLayoutDensity(LayoutDensity.Compact)
        store.setMotionLevel(MotionLevel.Gentle)
        store.setTextScale(TextScale.Large)
        store.setAccent(ThemeAccent.Ocean)
        store.setDynamicColorEnabled(true)
        val reopened = NativePreferencesStore(storage)
        val prefs = reopened.snapshot()
        assertEquals(LayoutDensity.Compact, prefs.layoutDensity)
        assertTrue(prefs.dynamicColorEnabled)
        assertEquals(ThemeAccent.Ocean, prefs.appearance.accent)
        assertEquals(MotionLevel.Gentle, prefs.appearance.motion)
        assertEquals(TextScale.Large, prefs.appearance.text)
        reopened.setAccent(ThemeAccent.Iris)
        assertFalse(reopened.snapshot().dynamicColorEnabled)
        reopened.setLayoutDensity(LayoutDensity.Care)
        assertTrue(reopened.snapshot().careModeEnabled)
        reopened.setLayoutDensity(LayoutDensity.Standard)
        assertEquals(LayoutDensity.Standard, reopened.snapshot().layoutDensity)
        assertEquals(TextScale.Large, reopened.snapshot().appearance.text)
    }

    @Test fun reviewedTimesKeepOnlyTheMostRecentDecisionPerSlot() = runTest {
        val store = NativePreferencesStore(storage)
        store.acknowledgeTime("evening", "08:00")
        store.acknowledgeTime("noon", "09:00")
        store.acknowledgeTime("evening", "07:00")
        assertEquals(setOf("evening=07:00", "noon=09:00"), store.snapshot().reviewedReminderTimes)
    }
}
