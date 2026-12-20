package com.medbox.app.nativeapp.data

import com.medbox.app.nativeapp.data.entity.InventoryOperationEntity
import com.medbox.app.nativeapp.data.entity.MedicationEntity
import com.medbox.app.nativeapp.data.entity.PreDeductionSnapshotData
import com.medbox.app.nativeapp.data.entity.ReminderRuleEntity
import com.medbox.app.nativeapp.data.preferences.InventoryDeductionMode
import com.medbox.app.nativeapp.data.preferences.ThemePreference
import com.medbox.app.nativeapp.data.repository.IntakeAndInventoryRepository
import com.medbox.app.nativeapp.data.repository.InventoryUnitRules
import com.medbox.app.nativeapp.data.repository.MedboxJson
import com.medbox.app.nativeapp.data.repository.MedicationRepository
import com.medbox.app.nativeapp.data.security.NativeSecretStore
import com.medbox.app.nativeapp.data.security.SecretCipher
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class DataLayerUnitTest {

    @Test
    fun unitCompatibilityAndExpiryRulesMatchTypeScriptContract() {
        // Countable family mutually compatible
        assertTrue(InventoryUnitRules.areDoseUnitsCompatible("片", "粒"))
        assertTrue(InventoryUnitRules.areDoseUnitsCompatible("颗", "丸"))
        // Volume / mass synonyms normalized
        assertTrue(InventoryUnitRules.areDoseUnitsCompatible("毫升", "ml"))
        assertTrue(InventoryUnitRules.areDoseUnitsCompatible("毫克", "mg"))
        assertTrue(InventoryUnitRules.areDoseUnitsCompatible("微克", "μg"))
        assertTrue(InventoryUnitRules.areDoseUnitsCompatible("ug", "mcg"))
        // Container units must never cross-convert
        assertFalse(InventoryUnitRules.areDoseUnitsCompatible("盒", "片"))
        assertFalse(InventoryUnitRules.areDoseUnitsCompatible("瓶", "粒"))
        assertFalse(InventoryUnitRules.areDoseUnitsCompatible("盒", "瓶"))
        assertTrue(InventoryUnitRules.areDoseUnitsCompatible("盒", "盒"))

        // Expiry: valid on expiry date, expired next day
        assertFalse(InventoryUnitRules.isExpiredOn("2026-12-20", "2026-12-20"))
        assertTrue(InventoryUnitRules.isExpiredOn("2026-12-19", "2026-12-20"))
        assertFalse(InventoryUnitRules.isExpiredOn(null, "2026-12-20"))
    }

    @Test
    fun scheduleRevisionIdIsDeterministicAndFlagsReviewConditions() {
        val med = MedicationEntity(
            id = "med-1",
            name = "氨氯地平片",
            amountPerDose = "每次半片到一片",
            doseQuantity = null,
            doseUnit = null,
            doseReviewRequired = true,
            createdAt = 1_700_000_000_000L,
            updatedAt = 1_700_000_000_000L
        )
        val rule = ReminderRuleEntity(
            id = "rule-1",
            medId = "med-1",
            slot = "morning",
            time = "08:00",
            cycleActiveDays = 21,
            cycleRestDays = 7,
            cycleStartDate = null,
            cycleStartNeedsReview = true,
            createdAt = 1_700_000_000_000L,
            updatedAt = 1_700_000_000_000L
        )
        val revA = MedicationRepository.buildScheduleRevision(med, rule, "2026-12-20", 1_700_000_000_000L, true)
        val revB = MedicationRepository.buildScheduleRevision(med, rule, "2026-12-20", 1_700_000_000_000L, true)
        assertEquals(revA.id, revB.id)
        assertTrue(revA.reviewFlagsJson.contains("cycle-start-missing"))
        assertTrue(revA.reviewFlagsJson.contains("dose-unstructured"))
    }

    @Test
    fun latestEffectiveOperationSkipsUndonePairsAndPreDeductionMatchesSnapshot() {
        val op1 = InventoryOperationEntity(
            id = "op-1", medId = "m1", action = "deduct", previousRemaining = 10.0, newRemaining = 9.0,
            delta = -1.0, unit = "片", source = "intake", canUndo = false, timestamp = 1000L
        )
        val op2 = InventoryOperationEntity(
            id = "op-2", medId = "m1", action = "deduct", previousRemaining = 9.0, newRemaining = 8.0,
            delta = -1.0, unit = "片", source = "intake", canUndo = false, timestamp = 2000L
        )
        val undo2 = InventoryOperationEntity(
            id = "op-3", medId = "m1", action = "undo", previousRemaining = 8.0, newRemaining = 9.0,
            delta = 1.0, unit = "片", source = "undo", canUndo = false, undoneLogId = "op-2", timestamp = 3000L
        )
        val latest = IntakeAndInventoryRepository.findLatestEffectiveOperation(listOf(op1, op2, undo2))
        assertEquals("op-1", latest?.id)

        val snapshot = PreDeductionSnapshotData(
            date = "2026-12-20",
            occurrenceIds = listOf("occurrence:r1:2026-12-20"),
            dosesByOccurrenceId = mapOf("occurrence:r1:2026-12-20" to 1.0),
            totalDose = 1.0,
            deductedAt = 1000L
        )
        val med = MedicationEntity(
            id = "m1", name = "测试药",
            preDeductionJson = MedboxJson.encodeToString(snapshot),
            createdAt = 1L, updatedAt = 1L
        )
        assertTrue(IntakeAndInventoryRepository.isOccurrencePreDeducted(med, "occurrence:r1:2026-12-20", "2026-12-20"))
        assertFalse(IntakeAndInventoryRepository.isOccurrencePreDeducted(med, "occurrence:r2:2026-12-20", "2026-12-20"))
        assertFalse(IntakeAndInventoryRepository.isOccurrencePreDeducted(med, "occurrence:r1:2026-12-21", "2026-12-21"))
    }

    @Test
    fun secretStoreEncryptsAtRestAndRejectsCrossKeyTampering() {
        val tempDir = Files.createTempDirectory("medbox-secret-test").toFile()
        try {
            val cipher = JvmAesGcmCipher()
            val store = NativeSecretStore(tempDir, cipher)

            val secretJson = """{"apiKey":"sk-secret-value-999","token":"tok-abc"}"""
            store.put(NativeSecretStore.Keys.AI_LLM_CONFIG, secretJson)
            assertTrue(store.contains(NativeSecretStore.Keys.AI_LLM_CONFIG))
            assertEquals(secretJson, store.get(NativeSecretStore.Keys.AI_LLM_CONFIG))

            // On-disk file must never contain plaintext secret or raw key name
            val files = tempDir.listFiles().orEmpty()
            assertEquals(1, files.size)
            val rawText = String(files[0].readBytes(), Charsets.ISO_8859_1)
            assertFalse(rawText.contains("sk-secret-value-999"))
            assertFalse(files[0].name.contains("ai-llm-config"))

            // Swapping encrypted blob under another key must fail AAD verification
            store.put(NativeSecretStore.Keys.CLOUD_ACCOUNT, """{"session":"s1"}""")
            val allFiles = tempDir.listFiles().orEmpty()
            assertEquals(2, allFiles.size)
            val bytes0 = allFiles[0].readBytes()
            val bytes1 = allFiles[1].readBytes()
            allFiles[0].writeBytes(bytes1)
            allFiles[1].writeBytes(bytes0)

            var tamperedRejected = false
            try {
                store.get(NativeSecretStore.Keys.CLOUD_ACCOUNT)
            } catch (_: AEADBadTagException) {
                tamperedRejected = true
            }
            assertTrue("Cross-key ciphertext swap must fail GCM AAD authentication", tamperedRejected)

            assertTrue(store.remove(NativeSecretStore.Keys.CLOUD_ACCOUNT))
            assertNull(store.get(NativeSecretStore.Keys.CLOUD_ACCOUNT))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun preferenceEnumsFallbackSafelyOnUnknownValues() {
        assertEquals(ThemePreference.System, ThemePreference.fromRaw("invalid"))
        assertEquals(ThemePreference.Dark, ThemePreference.fromRaw("dark"))
        assertEquals(InventoryDeductionMode.Sort, InventoryDeductionMode.fromRaw(null))
        assertEquals(InventoryDeductionMode.Intake, InventoryDeductionMode.fromRaw("intake"))
    }

    @Test
    fun exportedRoomSchemasExistAndDestructiveFallbackIsAbsent() {
        val dbSource = File("src/main/java/com/medbox/app/nativeapp/data/MedboxDatabase.kt")
        assertTrue(dbSource.isFile)
        val nonCommentCode = dbSource.readLines()
            .filterNot { line ->
                val trimmed = line.trim()
                trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("/*")
            }
            .joinToString("\n")
        assertFalse(
            "MedboxDatabase must never invoke fallbackToDestructiveMigration",
            nonCommentCode.contains("fallbackToDestructiveMigration(")
        )
        val schemaDir = File("schemas/com.medbox.app.nativeapp.data.MedboxDatabase")
        assertTrue("Schema v1 must be exported", File(schemaDir, "1.json").isFile)
        assertTrue("Schema v2 must be exported", File(schemaDir, "2.json").isFile)
        assertNotNull(MedboxDatabase.MIGRATION_1_2)
    }

    private class JvmAesGcmCipher : SecretCipher {
        private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        private val random = SecureRandom()

        override fun encrypt(aad: ByteArray, plaintext: ByteArray): ByteArray {
            val iv = ByteArray(12).also { random.nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
            cipher.updateAAD(aad)
            val body = cipher.doFinal(plaintext)
            return ByteBuffer.allocate(1 + iv.size + body.size).put(iv.size.toByte()).put(iv).put(body).array()
        }

        override fun decrypt(aad: ByteArray, ciphertext: ByteArray): ByteArray {
            val ivLen = ciphertext[0].toInt() and 0xFF
            val iv = ciphertext.copyOfRange(1, 1 + ivLen)
            val body = ciphertext.copyOfRange(1 + ivLen, ciphertext.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            cipher.updateAAD(aad)
            return cipher.doFinal(body)
        }
    }
}
