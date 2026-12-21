package com.medbox.app.nativeapp.ui.sorting

import android.content.Context
import android.util.AtomicFile
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.medbox.app.nativeapp.NativeAppContainer
import com.medbox.app.nativeapp.data.MedboxDatabase
import com.medbox.app.nativeapp.data.entity.*
import com.medbox.app.nativeapp.data.preferences.NativePreferencesStore
import com.medbox.app.nativeapp.data.preferences.InventoryDeductionMode
import com.medbox.app.nativeapp.data.repository.MedboxJson
import com.medbox.app.nativeapp.domain.schedule.MedicationScheduleEngine
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.time.ZoneId
import java.util.UUID

class WeekRecoveryTest {
    @Test fun resumeFourthAndSettleOnce() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(ctx, MedboxDatabase::class.java).build()
        val file = AtomicFile(File(ctx.cacheDir, "week-${UUID.randomUUID()}"))
        val pref = File(ctx.cacheDir, "${UUID.randomUUID()}.preferences_pb")
        val jobs = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = NativePreferencesStore(PreferenceDataStoreFactory.create(scope = jobs, produceFile = { pref }))
            store.setInventoryDeductionMode(InventoryDeductionMode.Sort)
            val app = NativeAppContainer(ctx, database = db, preferencesStore = store)
            val date = "2026-12-21"
            val now = MedicationScheduleEngine.localDateAtTime(date, "06:00")
            repeat(6) {
                val med = MedicationEntity("m$it", "药$it", doseQuantity = 1.0, doseUnit = "片",
                    inventoryJson = MedboxJson.encodeToString(MedicationInventoryData(10.0, "片")),
                    createdAt = 12, updatedAt = 12)
                val rule = ReminderRuleEntity("r$it", med.id, "morning", "08:00", createdAt = 12, updatedAt = 12)
                app.medicationRepository.saveMedicationWithRules(med, listOf(rule), date, 12)
            }
            fun wizard() = WeeklySorting(app, this, { now }, { ZoneId.systemDefault() }, file) {}
            suspend fun WeeklySorting.waitForSave() = withTimeout(8000) { ui.first { !it.busy } }
            val w = wizard()
            w.refresh()
            assertEquals(6, w.waitForSave().plan!!.cards.size)
            w.refresh(open = true)
            assertTrue(w.waitForSave().active)
            repeat(3) {
                w.move(it, it + 1)
                w.waitForSave()
            }
            assertEquals(0, db.inventoryOperationDao().countAll())
            val restored = wizard()
            restored.refresh()
            assertEquals(3, restored.waitForSave().draft!!.index)
            restored.refresh(open = true)
            assertTrue(restored.waitForSave().active)
            for (i in 3..5) {
                restored.move(i, i + 1)
                restored.waitForSave()
            }
            restored.confirm()
            restored.confirm()
            assertTrue(restored.waitForSave().plan!!.cards.isEmpty())
            assertEquals(6, db.inventoryOperationDao().countAll())
        } finally {
            jobs.cancel()
            file.delete()
            pref.delete()
            db.close()
        }
    }
}
