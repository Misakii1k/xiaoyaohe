package com.medbox.app.nativeapp.migration

import com.medbox.app.nativeapp.data.preferences.AlarmRingtonePreference
import com.medbox.app.nativeapp.data.preferences.AssistantPermissionMode
import com.medbox.app.nativeapp.data.preferences.InventoryDeductionMode
import com.medbox.app.nativeapp.data.preferences.NativeUserPreferences
import com.medbox.app.nativeapp.data.preferences.SortTtsRate
import com.medbox.app.nativeapp.data.preferences.ThemePreference
import com.medbox.app.nativeapp.data.repository.MedboxJson
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.Base64

class LegacyIndexedDbMigratorUnitTest {

    @Test
    fun rulesRevisionsAndPeriodsPreserveValidLocalTimes() {
        for ((raw, expected) in listOf(
            """{"timeLocal":"21:35"}""" to "21:35",
            """{"time":"00:00","timeLocal":"21:35"}""" to "00:00",
            """{"time":"24:00","timeLocal":"23:59"}""" to "23:59",
            """{"time":" ","timeLocal":" 06:05 "}""" to "06:05",
            """{"time":null,"timeLocal":"12:60"}""" to "08:00",
            "{}" to "08:00"
        )) {
            val record = StagedRecord("r", MedboxJson.parseToJsonElement(raw).jsonObject)
            val rule = LegacyIndexedDbMigrator.parseRule(record, 0L)
            val period = LegacyIndexedDbMigrator.parsePeriod(record, 0L)
            assertEquals(raw, expected, rule.time)
            assertEquals(raw, expected, period.time)
            assertEquals(raw, expected, LegacyIndexedDbMigrator.parseRevision(record, 0L).time)
            assertNull(rule.extraJson)
            assertNull(period.extraJson)
        }
    }

    @Test
    fun stagingStoreValidatesChunkedPhotosAndRejectsCorruptionOrDuplicateIds() {
        val dir = Files.createTempDirectory("medbox-stage-test").toFile()
        try {
            val staging = LegacyStagingStore(dir)
            staging.reset()

            staging.appendStoreBatch(
                "meds",
                """[{"key":"m1","value":{"id":"m1","name":"氨氯地平片","slots":["morning"]}}]"""
            )

            // Stream a 150 KB photo across 3 chunks + 16 KB originalBlob
            val mainBytes = ByteArray(150 * 1024) { ((it * 31) and 0xFF).toByte() }
            val origBytes = ByteArray(16 * 1024) { ((it * 17) and 0xFF).toByte() }
            val chunkSize = 64 * 1024
            var idx = 0
            var offset = 0
            while (offset < mainBytes.size) {
                val end = minOf(offset + chunkSize, mainBytes.size)
                val slice = mainBytes.copyOfRange(offset, end)
                staging.appendPhotoChunk("p1", "main", idx++, Base64.getEncoder().encodeToString(slice))
                offset = end
            }
            staging.appendPhotoChunk("p1", "original", 0, Base64.getEncoder().encodeToString(origBytes))

            val mainSha = LegacyStagingStore.sha256Hex(mainBytes)
            val origSha = LegacyStagingStore.sha256Hex(origBytes)
            staging.recordPhotoMetadata(
                MedboxJson.encodeToString(
                    StagedPhotoMetadata(
                        id = "p1",
                        medId = "m1",
                        kind = "ai_packshot",
                        mimeType = "image/jpeg",
                        at = 1_700_000_000_000L,
                        byteSize = mainBytes.size.toLong(),
                        sha256 = mainSha,
                        originalByteSize = origBytes.size.toLong(),
                        originalSha256 = origSha
                    )
                )
            )
            staging.writeLocalStorageDump("""{"medbox.theme-preference":"dark"}""")
            staging.writeManifest(
                MedboxJson.encodeToString(
                    LegacyExportManifest(
                        origin = "https://localhost",
                        mainDbVersion = 10,
                        counts = mapOf("meds" to 1, "photos" to 1)
                    )
                )
            )

            val snapshot = staging.validateAndLoad()
            assertEquals(1, snapshot.stores["meds"]?.size)
            assertEquals(1, snapshot.photos.size)
            assertEquals(mainSha, snapshot.photos[0].sha256)
            assertTrue(snapshot.expectedDigestSha256.length == 64)

            // Tamper with one staged photo byte -> validation MUST fail
            val stagedFile = staging.photoBinaryFile("p1", "main")
            val tampered = stagedFile.readBytes()
            tampered[10] = (tampered[10].toInt() xor 0xFF).toByte()
            stagedFile.writeBytes(tampered)
            assertThrowsMigration("validate_photos") { staging.validateAndLoad() }

            // Duplicate primary key -> validation MUST fail
            staging.reset()
            staging.appendStoreBatch(
                "meds",
                """[{"key":"dup","value":{"id":"dup","name":"A"}},{"key":"dup","value":{"id":"dup","name":"B"}}]"""
            )
            staging.writeManifest(
                MedboxJson.encodeToString(
                    LegacyExportManifest(origin = "https://localhost", mainDbVersion = 10, counts = mapOf("meds" to 2))
                )
            )
            assertThrowsMigration("validate_meds") { staging.validateAndLoad() }

            // Count mismatch -> validation MUST fail
            staging.reset()
            staging.appendStoreBatch("rules", """[{"key":"r1","value":{"id":"r1","medId":"m1","slot":"morning","time":"08:00"}}]""")
            staging.writeManifest(
                MedboxJson.encodeToString(
                    LegacyExportManifest(origin = "https://localhost", mainDbVersion = 10, counts = mapOf("rules" to 2))
                )
            )
            assertThrowsMigration("validate_rules") { staging.validateAndLoad() }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun legacyMedicationNormalizationPreservesUnknownFieldsAndUpgradesLegacyMealAndExpiry() {
        val raw = """
            {
              "id": "med-legacy",
              "name": "老版本药",
              "amountPerDose": "每次2片",
              "doseQuantity": 1.0,
              "doseUnit": "片",
              "doseSourceText": "每次1片",
              "slots": ["with_meal", "morning"],
              "mealRel": "after",
              "expiryDate": 1798675200000,
              "customUnknownField": "preserve-me"
            }
        """.trimIndent()
        val rec = StagedRecord("med-legacy", MedboxJson.parseToJsonElement(raw).jsonObject)
        val entity = LegacyIndexedDbMigrator.parseMedication(rec, 1_700_000_000_000L)

        // with_meal -> noon + mealRel "with", plus legacy scalar mealRel "after"
        assertEquals("""["morning","noon"]""", entity.slotsJson)
        assertTrue(entity.mealRelsJson.contains("after"))
        assertTrue(entity.mealRelsJson.contains("with"))
        // doseSourceText diverged from amountPerDose -> clear confirmed structured dose and mark review required
        assertNull(entity.doseQuantity)
        assertNull(entity.doseUnit)
        assertTrue(entity.doseReviewRequired)
        // UTC timestamp 1798675200000 -> 2026-12-31
        assertEquals("2026-12-31", entity.expiryLocalDate)
        assertEquals(1798675200000L, entity.expirySourceTimestamp)
        // Unknown fields preserved in extraJson
        assertTrue(entity.extraJson.orEmpty().contains("preserve-me"))
    }

    @Test
    fun localStoragePreferencesMappingRespectsAllLegacyKeys() {
        val mapped = LegacyIndexedDbMigrator.mapLegacyLocalStorageToPreferences(
            ls = mapOf(
                "medbox.theme-preference" to "dark",
                "medbox.care-mode.v1" to "on",
                "medbox:inventory-deduction-mode" to "intake",
                "medbox.notifications.enabled.v1" to "0",
                "medbox.alarm.ringtone.v1" to "system",
                "medbox.alarm-slide-unlock.v1" to "false",
                "medbox.sort-tts.enabled.v1" to "1",
                "medbox.sort-tts.rate.v1" to "slow",
                "medbox.assistant-permission-mode.v1" to "strict",
                "medbox_user_profile_name" to "外婆",
                "medbox.lan-sync.interval-minutes.v1" to "5",
                "medbox.sync.owner" to "usr-123"
            ),
            base = NativeUserPreferences()
        )
        assertEquals(ThemePreference.Dark, mapped.themePreference)
        assertTrue(mapped.careModeEnabled)
        assertEquals(InventoryDeductionMode.Intake, mapped.inventoryDeductionMode)
        assertFalse(mapped.notificationsEnabled)
        assertEquals(AlarmRingtonePreference.System, mapped.alarmRingtone)
        assertFalse(mapped.alarmSlideUnlockEnabled)
        assertTrue(mapped.sortTtsEnabled)
        assertEquals(SortTtsRate.Slow, mapped.sortTtsRate)
        assertEquals(AssistantPermissionMode.Strict, mapped.assistantPermissionMode)
        assertEquals("外婆", mapped.userProfileName)
        assertEquals(5, mapped.lanAutoSyncIntervalMinutes)
        assertEquals("usr-123", mapped.cloudOwnerId)
    }

    private fun assertThrowsMigration(expectedStage: String, block: () -> Unit) {
        try {
            block()
            throw AssertionError("Expected LegacyMigrationException at stage $expectedStage")
        } catch (err: LegacyMigrationException) {
            assertEquals(expectedStage, err.stage)
        }
    }
}
