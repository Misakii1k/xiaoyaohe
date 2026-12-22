package com.medbox.app.nativeapp

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.medbox.app.nativeapp.ai.AssistantToolRegistry
import com.medbox.app.nativeapp.ai.LlmChatMessage
import com.medbox.app.nativeapp.ai.LlmClientException
import com.medbox.app.nativeapp.ai.LlmStreamEvent
import com.medbox.app.nativeapp.ai.LlmStreamingClient
import com.medbox.app.nativeapp.data.entity.IntakeLogEntity
import com.medbox.app.nativeapp.data.entity.InventoryOperationEntity
import com.medbox.app.nativeapp.data.entity.MedicationEntity
import com.medbox.app.nativeapp.data.entity.MedicationInventoryData
import com.medbox.app.nativeapp.data.preferences.NativePreferencesStore
import com.medbox.app.nativeapp.data.repository.IntakeAndInventoryRepository
import com.medbox.app.nativeapp.data.repository.MedboxJson
import com.medbox.app.nativeapp.data.security.NativeSecretStore
import com.medbox.app.nativeapp.data.security.SecretCipher
import com.medbox.app.nativeapp.sync.cloud.CloudApiException
import com.medbox.app.nativeapp.sync.cloud.CloudCrypto
import com.medbox.app.nativeapp.sync.cloud.CloudMedicineBundle
import com.medbox.app.nativeapp.sync.cloud.CloudSyncClient
import com.medbox.app.nativeapp.sync.cloud.CloudSyncCoordinator
import com.medbox.app.nativeapp.sync.cloud.CloudThreeWayMerger
import com.medbox.app.nativeapp.data.entity.ReminderPeriodEntity
import com.medbox.app.nativeapp.sync.lan.LanSyncCrypto
import com.medbox.app.nativeapp.sync.lan.LanSyncManager
import com.medbox.app.nativeapp.sync.lan.LanSyncMessageMetadata
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.file.Files
import java.security.SecureRandom
import java.util.concurrent.Executors
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class Phase8SyncAndAiProtocolTest {

    @Test
    fun reminderTimesRoundTripAcrossWebAndNativeRecords() {
        val bundle = CloudSyncCoordinator.decodeWebMedicineBundle(JSONObject("""
            {
              "rules":[{"id":"r","medId":"m","timeLocal":"19:05"}],
              "scheduleRevisions":[{"id":"v","medId":"m","time":"99:00","timeLocal":"21:05"}]
            }
        """))
        assertEquals("19:05", bundle.rules.single().time)
        assertEquals("21:05", bundle.scheduleRevisions.single().time)
        val web = CloudSyncCoordinator.encodeWebMedicineBundle(bundle)
        assertEquals("19:05", web.getJSONArray("rules").getJSONObject(0).getString("timeLocal"))
        assertEquals("21:05", web.getJSONArray("scheduleRevisions").getJSONObject(0).getString("time"))

        val native = bundle.scheduleRevisions.single().copy(
            createdAt = 123L,
            snapshotJson = """{"medId":"m","time":"21:05"}"""
        )
        val encoded = CloudSyncCoordinator.encodeWebMedicineBundle(bundle.copy(scheduleRevisions = listOf(native)))
        assertEquals("21:05", encoded.getJSONArray("scheduleRevisions").getJSONObject(0).getString("timeLocal"))
        val returned = CloudSyncCoordinator.decodeWebMedicineBundle(encoded).scheduleRevisions.single()
        assertEquals(native.id, returned.id)
        assertEquals(native.createdAt, returned.createdAt)
        assertEquals(native.time, returned.time)

        val period = CloudSyncCoordinator.decodeWebReminderPeriod(
            JSONObject("""{"slot":"bedtime","time":"","timeLocal":"22:10"}""")
        )!!
        assertEquals("22:10", period.time)
        assertEquals("22:10", CloudSyncCoordinator.encodeWebReminderPeriod(period).getString("timeLocal"))
    }

    @Test
    fun all31AssistantToolsRegisteredWithExactSourceParity() {
        val expected31 = setOf(
            "get_today_plan",
            "get_day_plan",
            "list_my_medications",
            "list_deleted_medications",
            "restore_medication",
            "get_adherence_report",
            "mark_medication",
            "set_reminder_time",
            "set_reminder_period_settings",
            "web_search_exa",
            "present_card",
            "open_page",
            "get_restock_plan",
            "edit_inventory",
            "batch_restock_inventory",
            "add_medication",
            "update_medication",
            "batch_update_medications",
            "delete_medication",
            "trigger_lan_sync",
            "check_app_update",
            "download_and_install_update",
            "get_app_settings",
            "update_app_settings",
            "undo_last_assistant_action",
            "get_inventory_logs",
            "undo_inventory_operation",
            "batch_deduct_inventory",
            "check_drug_interactions",
            "batch_import_medications",
            "count_pills"
        )
        val registeredList = AssistantToolRegistry.ALL_31_TOOL_SPECS.map { it.name }
        assertEquals("Exactly 31 tools must be registered with no duplicates", 31, registeredList.size)
        assertEquals("Registered tool set must match src/ai/assistantTools.ts 100%", expected31, registeredList.toSet())
    }

    @Test
    fun cloudCryptoPbkdf2WrappingEcdhAndFamilyPayloadMatchProtocol() {
        assertEquals(600_000, CloudCrypto.PBKDF2_ITERATIONS)
        val c1 = CloudCrypto.deriveCredentials("alice", "StrongPass1234!", iterations = 1_000)
        val c2 = CloudCrypto.deriveCredentials("alice", "StrongPass1234!", iterations = 1_000)
        assertEquals(c1, c2)
        assertFalse(c1.loginProof == c1.wrappingKey)

        val secretJson = """{"key":"master-key-xyz","privateKey":"priv-abc"}"""
        val wrapped = CloudCrypto.wrapSecretsJson(c1.wrappingKey, secretJson)
        assertEquals(secretJson, CloudCrypto.unwrapSecretsJson(c1.wrappingKey, wrapped))
        val wrongCreds = CloudCrypto.deriveCredentials("bob", "AnotherPass5678!", iterations = 1_000)
        try {
            CloudCrypto.unwrapSecretsJson(wrongCreds.wrappingKey, wrapped)
            fail("Wrong wrapping key must fail GCM authentication")
        } catch (_: AEADBadTagException) {
            // Expected
        }

        val alice = CloudCrypto.generateEcdhP256KeyPair()
        val bob = CloudCrypto.generateEcdhP256KeyPair()
        assertEquals(65, CloudCrypto.base64UrlDecode(alice.publicKeyBase64Url).size)
        val sharedAB = CloudCrypto.deriveEcdhSharedKeyBase64Url(bob.publicKeyBase64Url, alice.privateKeyPkcs8Base64Url)
        val sharedBA = CloudCrypto.deriveEcdhSharedKeyBase64Url(alice.publicKeyBase64Url, bob.privateKeyPkcs8Base64Url)
        assertEquals("ECDH shared key must be symmetric", sharedAB, sharedBA)

        val sealed = CloudCrypto.sealFamilyPayload(
            sharedKeyBase64Url = sharedAB,
            familyId = "fam-001",
            senderId = "u-alice",
            recipientId = "u-bob",
            kind = "care_nudge",
            payloadJson = """{"med":"降压药","slot":"morning"}"""
        )
        val opened = CloudCrypto.openFamilyPayload(
            sharedKeyBase64Url = sharedBA,
            familyId = "fam-001",
            senderId = "u-alice",
            recipientId = "u-bob",
            kind = "care_nudge",
            packedBase64Url = sealed
        )
        assertEquals("""{"med":"降压药","slot":"morning"}""", opened)

        try {
            CloudCrypto.openFamilyPayload(
                sharedKeyBase64Url = sharedBA,
                familyId = "fam-001",
                senderId = "u-alice",
                recipientId = "u-eve",
                kind = "care_nudge",
                packedBase64Url = sealed
            )
            fail("Mismatched recipient AAD must fail GCM authentication")
        } catch (_: AEADBadTagException) {
            // Expected
        }
    }

    @Test
    fun cloudThreeWayMergerDeduplicatesOfflineCheckInsAndReplaysCommutativeInventory() {
        val baseInvJson = MedboxJson.encodeToString(MedicationInventoryData(remaining = 30.0, unit = "片", updatedAt = 1_000L))
        val baseMed = MedicationEntity(
            id = "med-1",
            name = "阿司匹林",
            inventoryJson = baseInvJson,
            createdAt = 1_000L,
            updatedAt = 1_000L
        )
        val baseBundle = CloudMedicineBundle(
            meds = listOf(baseMed),
            rules = emptyList(),
            logs = emptyList(),
            inventoryLogs = emptyList(),
            scheduleRevisions = emptyList()
        )

        val logA = IntakeLogEntity(
            id = "occurrence:rule-1:2026-12-20",
            occurrenceId = "occurrence:rule-1:2026-12-20",
            medId = "med-1",
            slot = "morning",
            dueAt = 2_000L,
            status = "taken",
            actedAt = 2_100L,
            inventoryDelta = -1.0,
            inventoryOperationLogId = "op-a-intake",
            updatedAt = 2_100L
        )
        val opAIntake = InventoryOperationEntity(
            id = "op-a-intake",
            medId = "med-1",
            action = "deduct",
            previousRemaining = 30.0,
            newRemaining = 29.0,
            delta = -1.0,
            unit = "片",
            source = "intake",
            canUndo = true,
            intakeLogId = logA.id,
            timestamp = 2_100L
        )
        val opARestock = InventoryOperationEntity(
            id = "op-a-restock",
            medId = "med-1",
            action = "add",
            previousRemaining = 29.0,
            newRemaining = 39.0,
            delta = 10.0,
            unit = "片",
            source = "manual",
            canUndo = true,
            timestamp = 2_200L
        )
        val localBundle = CloudMedicineBundle(
            meds = listOf(
                baseMed.copy(
                    inventoryJson = MedboxJson.encodeToString(MedicationInventoryData(remaining = 39.0, unit = "片", updatedAt = 2_200L)),
                    updatedAt = 2_200L
                )
            ),
            rules = emptyList(),
            logs = listOf(logA),
            inventoryLogs = listOf(opAIntake, opARestock),
            scheduleRevisions = emptyList()
        )

        val logB = logA.copy(
            actedAt = 2_150L,
            inventoryOperationLogId = "op-b-intake",
            updatedAt = 2_150L
        )
        val opBIntake = opAIntake.copy(id = "op-b-intake", timestamp = 2_150L)
        val opBRestock = InventoryOperationEntity(
            id = "op-b-restock",
            medId = "med-1",
            action = "add",
            previousRemaining = 29.0,
            newRemaining = 49.0,
            delta = 20.0,
            unit = "片",
            source = "manual",
            canUndo = true,
            timestamp = 2_300L
        )
        val remoteBundle = CloudMedicineBundle(
            meds = listOf(
                baseMed.copy(
                    inventoryJson = MedboxJson.encodeToString(MedicationInventoryData(remaining = 49.0, unit = "片", updatedAt = 2_300L)),
                    updatedAt = 2_300L
                )
            ),
            rules = emptyList(),
            logs = listOf(logB),
            inventoryLogs = listOf(opBIntake, opBRestock),
            scheduleRevisions = emptyList()
        )

        val mergedLR = CloudThreeWayMerger.mergeBundle(baseBundle, localBundle, remoteBundle)
        val mergedRL = CloudThreeWayMerger.mergeBundle(baseBundle, remoteBundle, localBundle)

        assertEquals(1, mergedLR.logs.size)
        assertEquals(3, mergedLR.inventoryLogs.size)
        assertTrue(mergedLR.inventoryLogs.none { it.id == "op-b-intake" })
        val invLR = IntakeAndInventoryRepository.decodeInventory(mergedLR.meds.single().inventoryJson)
        val invRL = IntakeAndInventoryRepository.decodeInventory(mergedRL.meds.single().inventoryJson)
        assertNotNull(invLR)
        assertEquals(59.0, invLR!!.remaining, 1e-6)
        assertEquals("Merge must be commutative", invLR.remaining, invRL!!.remaining, 1e-6)

        val idem = CloudThreeWayMerger.mergeBundle(baseBundle, mergedLR, mergedLR)
        assertEquals(59.0, IntakeAndInventoryRepository.decodeInventory(idem.meds.single().inventoryJson)!!.remaining, 1e-6)
    }

    @Test
    fun cloudThreeWayMergerReplaysWizardDeductionAndProtectsStockFromMetadataEdits() {
        val baseInvJson = MedboxJson.encodeToString(MedicationInventoryData(remaining = 30.0, unit = "片", updatedAt = 1_000L))
        val baseMed = MedicationEntity(
            id = "med-w1",
            name = "降压药",
            inventoryJson = baseInvJson,
            createdAt = 1_000L,
            updatedAt = 1_000L
        )
        val baseBundle = CloudMedicineBundle(listOf(baseMed), emptyList(), emptyList(), emptyList(), emptyList())

        // Case 1: Device A sorts 7 days (-7 via wizard) while Device B restocks (+10 via add) -> 30 - 7 + 10 = 33
        val preJson = """{"date":"2026-12-23","localDate":"2026-12-23","occurrenceIds":["occ:1"],"dosesByOccurrenceId":{"occ:1":7.0},"totalDose":7.0,"deductedAt":2000,"updatedAt":2000,"doseUnit":"片"}"""
        val opWizard = InventoryOperationEntity(
            id = "op-a-wizard",
            medId = "med-w1",
            action = "deduct",
            previousRemaining = 30.0,
            newRemaining = 23.0,
            delta = -7.0,
            unit = "片",
            source = "wizard",
            canUndo = false,
            timestamp = 2_000L
        )
        val opRestock = InventoryOperationEntity(
            id = "op-b-restock",
            medId = "med-w1",
            action = "add",
            previousRemaining = 30.0,
            newRemaining = 40.0,
            delta = 10.0,
            unit = "片",
            source = "manual",
            canUndo = true,
            timestamp = 2_500L
        )
        val localSorted = CloudMedicineBundle(
            meds = listOf(
                baseMed.copy(
                    inventoryJson = MedboxJson.encodeToString(MedicationInventoryData(remaining = 23.0, unit = "片", updatedAt = 2_000L)),
                    preDeductionJson = preJson,
                    lastPreDeductedAt = 2_000L,
                    updatedAt = 2_000L
                )
            ),
            rules = emptyList(),
            logs = emptyList(),
            inventoryLogs = listOf(opWizard),
            scheduleRevisions = emptyList()
        )
        val remoteRestocked = CloudMedicineBundle(
            meds = listOf(
                baseMed.copy(
                    inventoryJson = MedboxJson.encodeToString(MedicationInventoryData(remaining = 40.0, unit = "片", updatedAt = 2_500L)),
                    updatedAt = 2_500L
                )
            ),
            rules = emptyList(),
            logs = emptyList(),
            inventoryLogs = listOf(opRestock),
            scheduleRevisions = emptyList()
        )
        val lr = CloudThreeWayMerger.mergeBundle(baseBundle, localSorted, remoteRestocked)
        val rl = CloudThreeWayMerger.mergeBundle(baseBundle, remoteRestocked, localSorted)
        assertEquals(33.0, IntakeAndInventoryRepository.decodeInventory(lr.meds.single().inventoryJson)!!.remaining, 1e-6)
        assertEquals(33.0, IntakeAndInventoryRepository.decodeInventory(rl.meds.single().inventoryJson)!!.remaining, 1e-6)
        assertEquals(preJson, lr.meds.single().preDeductionJson)
        assertEquals(preJson, rl.meds.single().preDeductionJson)

        // Case 2: Device B only edits notes & low-stock lastReminderAt AFTER Device A sorted -> must NOT roll back stock or preDeduction!
        val remoteNotesOnly = CloudMedicineBundle(
            meds = listOf(
                baseMed.copy(
                    notes = "饭后温水服用",
                    inventoryJson = MedboxJson.encodeToString(
                        MedicationInventoryData(remaining = 30.0, unit = "片", lastReminderAt = 2_900L, updatedAt = 1_000L)
                    ),
                    updatedAt = 3_000L
                )
            ),
            rules = emptyList(),
            logs = emptyList(),
            inventoryLogs = emptyList(),
            scheduleRevisions = emptyList()
        )
        val mergedWithBase = CloudThreeWayMerger.mergeBundle(baseBundle, localSorted, remoteNotesOnly)
        val mergedNoBase = CloudThreeWayMerger.mergeBundle(null, localSorted, remoteNotesOnly)
        assertEquals("饭后温水服用", mergedWithBase.meds.single().notes)
        assertEquals(23.0, IntakeAndInventoryRepository.decodeInventory(mergedWithBase.meds.single().inventoryJson)!!.remaining, 1e-6)
        assertEquals(2_900L, IntakeAndInventoryRepository.decodeInventory(mergedWithBase.meds.single().inventoryJson)!!.lastReminderAt)
        assertEquals(preJson, mergedWithBase.meds.single().preDeductionJson)
        assertEquals(23.0, IntakeAndInventoryRepository.decodeInventory(mergedNoBase.meds.single().inventoryJson)!!.remaining, 1e-6)
        assertEquals(preJson, mergedNoBase.meds.single().preDeductionJson)
    }

    @Test
    fun cloudSyncCoordinatorDecodesWebMultiDayPreDeductionsIntoNativeLedger() {
        val webPayload = JSONObject("""
            {
              "meds": [{
                "id": "med-multi",
                "name": "二甲双胍",
                "preDeduction": {
                  "localDate": "2026-12-24",
                  "occurrenceIds": ["occurrence:r1:2026-12-24"],
                  "dosesByOccurrenceId": {"occurrence:r1:2026-12-24": 1.0},
                  "totalDose": 1.0,
                  "updatedAt": 5000,
                  "doseUnit": "片"
                },
                "preDeductionsByDate": {
                  "2026-12-23": {
                    "localDate": "2026-12-23",
                    "occurrenceIds": ["occurrence:r1:2026-12-23"],
                    "dosesByOccurrenceId": {"occurrence:r1:2026-12-23": 1.0},
                    "totalDose": 1.0,
                    "updatedAt": 5000,
                    "doseUnit": "片"
                  },
                  "2026-12-24": {
                    "localDate": "2026-12-24",
                    "occurrenceIds": ["occurrence:r1:2026-12-24"],
                    "dosesByOccurrenceId": {"occurrence:r1:2026-12-24": 1.0},
                    "totalDose": 1.0,
                    "updatedAt": 5000,
                    "doseUnit": "片"
                  }
                },
                "createdAt": 1000,
                "updatedAt": 5000
              }]
            }
        """)
        val med = CloudSyncCoordinator.decodeWebMedicineBundle(webPayload).meds.single()
        assertTrue(IntakeAndInventoryRepository.isOccurrencePreDeducted(med, "occurrence:r1:2026-12-23", "2026-12-23"))
        assertTrue(IntakeAndInventoryRepository.isOccurrencePreDeducted(med, "occurrence:r1:2026-12-24", "2026-12-24"))
        assertFalse(IntakeAndInventoryRepository.isOccurrencePreDeducted(med, "occurrence:r1:2026-12-25", "2026-12-25"))
    }

    @Test
    fun lanSyncCryptoEnvelopeAndPrivateIpv4Guard() {
        val secret = ByteArray(32) { (it + 1).toByte() }
        val sessionId = LanSyncCrypto.createSessionId()
        val key = LanSyncCrypto.deriveSessionKey(secret, sessionId)
        val meta = LanSyncMessageMetadata(sessionId, "joiner", 1L, "join")

        val env = LanSyncCrypto.encryptMessage(key, meta, """{"hello":"medbox"}""")
        assertEquals("""{"hello":"medbox"}""", LanSyncCrypto.decryptMessage(key, env, meta))

        try {
            LanSyncCrypto.decryptMessage(key, env, meta.copy(sequence = 2L))
            fail("Wrong sequence must be rejected")
        } catch (_: IllegalArgumentException) {
            // Expected
        }
        try {
            LanSyncCrypto.decryptMessage(key, env, meta.copy(sender = "host"))
            fail("Wrong sender must be rejected")
        } catch (_: IllegalArgumentException) {
            // Expected
        }

        assertTrue(LanSyncManager.isPrivateIpv4("192.168.1.24"))
        assertTrue(LanSyncManager.isPrivateIpv4("10.0.0.1"))
        assertTrue(LanSyncManager.isPrivateIpv4("172.16.5.9"))
        assertTrue(LanSyncManager.isPrivateIpv4("172.31.255.1"))
        assertFalse(LanSyncManager.isPrivateIpv4("8.8.8.8"))
        assertFalse(LanSyncManager.isPrivateIpv4("172.32.0.1"))
        assertFalse(LanSyncManager.isPrivateIpv4("192.169.1.1"))
        assertFalse(LanSyncManager.isPrivateIpv4("not-an-ip"))
    }

    @Test
    fun cloudSyncClientHandlesLoginOwnerMismatchPullPushConflictsAndHttpErrors() = runBlocking {
        val tmpDir = Files.createTempDirectory("medbox_p8_cloud").toFile()
        val prefs = NativePreferencesStore(InMemoryPreferencesDataStore())
        val secretStore = NativeSecretStore(File(tmpDir, "secrets"), InMemoryAesGcmCipher())

        val userPass = "MyCloudPass2026!"
        val creds = CloudCrypto.deriveCredentials("alice", userPass)
        val wrappedSecrets = CloudCrypto.wrapSecretsJson(
            creds.wrappingKey,
            """{"key":"k-master-123","privateKey":"p-ecdh-456"}"""
        )

        var grant: JSONObject? = null
        var lastLoginBody = ""
        val server = TinyLocalHttpServer { req ->
            when (req.path) {
                "/auth/login" -> {
                    lastLoginBody = req.body
                    val json = JSONObject(req.body)
                    if (json.optString("username") == "alice" && json.optString("proof") == creds.loginProof) {
                        val resp = JSONObject().apply {
                            put("id", "acc-alice")
                            put("username", "alice")
                            put("publicKey", "pub-alice")
                            put("wrapped", wrappedSecrets)
                        }.toString()
                        TinyHttpResponse(200, "application/json", resp)
                    } else {
                        TinyHttpResponse(401, "application/json", """{"error":"用户名或密码错误"}""")
                    }
                }
                "/auth/approve" -> {
                    grant = JSONObject(req.body)
                    TinyHttpResponse(200, "application/json", """{"ok":true}""")
                }
                "/auth/claim" -> {
                    val token = req.headers["authorization"].orEmpty().removePrefix("Bearer ")
                    val pending = grant
                    if (pending == null || pending.getString("digest") != CloudCrypto.sha256Base64Url(token)) {
                        TinyHttpResponse(200, "application/json", """{"pending":true}""")
                    } else {
                        grant = null
                        TinyHttpResponse(200, "application/json", JSONObject()
                            .put("id", "acc-alice").put("username", "alice").put("admin", 1)
                            .put("wrapped", pending.getString("wrapped")).toString())
                    }
                }
                "/auth/revoke" -> TinyHttpResponse(200, "application/json", """{"ok":true}""")
                "/sync/pull" -> {
                    if (req.headers["authorization"] != "Bearer " + JSONObject(lastLoginBody).getString("token")) {
                        TinyHttpResponse(401, "application/json", """{"error":"token expired"}""")
                    } else {
                        TinyHttpResponse(
                            200,
                            "application/json",
                            """{"cursor":42,"more":false,"items":[{"id":"med:m1","rev":3,"data":"ct-1"}]}"""
                        )
                    }
                }
                "/sync/push" -> TinyHttpResponse(200, "application/json", """{"ok":false,"cursor":43,"conflicts":["med:m1"]}""")
                "/rate-limited" -> TinyHttpResponse(429, "application/json", """{}""")
                else -> TinyHttpResponse(404, "application/json", """{"error":"not found"}""")
            }
        }

        try {
            val client = CloudSyncClient(
                preferencesStore = prefs,
                secretStore = secretStore,
                baseUrl = "http://127.0.0.1:${server.port}"
            )

            val session = client.login("Alice", userPass, "Pixel-Test")
            assertEquals("acc-alice", session.id)
            assertEquals("k-master-123", session.key)
            assertFalse("Raw password must never be sent over network", lastLoginBody.contains(userPass))
            assertNotNull(client.getStoredSession())

            assertEquals(43, JSONObject(lastLoginBody).getString("token").length)
            val other = CloudSyncClient(NativePreferencesStore(InMemoryPreferencesDataStore()),
                NativeSecretStore(File(tmpDir, "other"), InMemoryAesGcmCipher()),
                baseUrl = "http://127.0.0.1:" + server.port)
            val ticket = other.newTicket("测试:手机")
            assertFalse(ticket.qr.contains(ticket.token))
            assertEquals(null, other.claim(ticket))
            client.approve(ticket.qr, "alice")
            val received = requireNotNull(other.claim(ticket))
            assertTrue(received.admin)
            assertEquals(session.key, received.key)
            assertEquals(session.privateKey, received.privateKey)
            assertEquals(ticket.token, received.token)
            assertEquals(received, other.getStoredSession())

            val pull = client.pull(0L)
            assertEquals(42L, pull.cursor)
            assertEquals(1, pull.entries.size)
            assertEquals("med:m1", pull.entries.first().key)

            val push = client.push(listOf(Triple("med:m1", 2L, "ct-new")))
            assertFalse(push.ok)
            assertEquals(listOf("med:m1"), push.conflicts)

            try {
                client.postJson("/rate-limited", JSONObject(), session.token)
                fail("429 should throw CloudApiException")
            } catch (e: CloudApiException) {
                assertEquals(429, e.httpCode)
                assertTrue(e.message!!.contains("频繁"))
            }

            client.logout()
            assertEquals(null, client.getStoredSession())

            prefs.setCloudIdentity(ownerId = "acc-bob", ownerName = "bob", deviceId = "dev-1")
            try {
                client.login("alice", userPass, "Pixel-Test")
                fail("Owner mismatch must throw 409")
            } catch (e: CloudApiException) {
                assertEquals(409, e.httpCode)
                assertEquals(CloudSyncClient.OWNER_MISMATCH_MESSAGE, e.message)
            }
        } finally {
            server.close()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun llmStreamingClientParsesChatCompletionsAndResponsesSseStreamsAndErrors() = runBlocking {
        val server = TinyLocalHttpServer { req ->
            when (req.path) {
                "/v1/chat/completions" -> {
                    if (req.headers["authorization"] == "Bearer bad-key") {
                        TinyHttpResponse(401, "application/json", """{"error":"invalid_api_key"}""")
                    } else {
                        val sse = buildString {
                            append("data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"先查今日计划\"}}]}\n\n")
                            append("data: {\"choices\":[{\"delta\":{\"content\":\"好的，\"}}]}\n\n")
                            append("data: {\"choices\":[{\"delta\":{\"content\":\"为您查询。\",\"tool_calls\":[{\"index\":0,\"id\":\"call_1\",\"function\":{\"name\":\"get_today_plan\",\"arguments\":\"{\\\"date\\\":\"}}]}}]}\n\n")
                            append("data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"\\\"2026-12-20\\\"}\"}}]}}]}\n\n")
                            append("data: [DONE]\n\n")
                        }
                        TinyHttpResponse(200, "text/event-stream; charset=utf-8", sse)
                    }
                }
                "/v1/responses" -> {
                    val sse = buildString {
                        append("data: {\"type\":\"response.reasoning_summary_text.delta\",\"delta\":\"核对库存\"}\n\n")
                        append("data: {\"type\":\"response.output_text.delta\",\"delta\":\"库存充足。\"}\n\n")
                        append("data: {\"type\":\"response.output_item.added\",\"item\":{\"type\":\"function_call\",\"call_id\":\"fc_9\",\"name\":\"get_restock_plan\"}}\n\n")
                        append("data: {\"type\":\"response.function_call_arguments.delta\",\"item_id\":\"fc_9\",\"delta\":\"{\\\"days\\\":7}\"}\n\n")
                        append("data: [DONE]\n\n")
                    }
                    TinyHttpResponse(200, "text/event-stream; charset=utf-8", sse)
                }
                else -> TinyHttpResponse(404, "application/json", "{}")
            }
        }

        try {
            val client = LlmStreamingClient()
            val base = "http://127.0.0.1:${server.port}/v1"

            val chatDeltas = mutableListOf<String>()
            val chatRes = client.streamChat(
                baseUrl = base,
                apiKey = "sk-good",
                model = "gpt-4o-mini",
                messages = listOf(LlmChatMessage("user", "今天吃什么药")),
                tools = JSONArray(),
                useResponsesApi = false
            ) { ev ->
                if (ev is LlmStreamEvent.ContentDelta) chatDeltas.add(ev.delta)
            }
            assertEquals("好的，为您查询。", chatRes.content)
            assertEquals("先查今日计划", chatRes.reasoning)
            assertEquals(listOf("好的，", "为您查询。"), chatDeltas)
            assertEquals(1, chatRes.toolCalls.size)
            assertEquals("get_today_plan", chatRes.toolCalls[0].name)
            assertEquals("""{"date":"2026-12-20"}""", chatRes.toolCalls[0].argumentsJson)

            val respRes = client.streamChat(
                baseUrl = base,
                apiKey = "sk-good",
                model = "o4-mini",
                messages = listOf(LlmChatMessage("user", "检查补货")),
                tools = JSONArray(),
                useResponsesApi = true
            ) {}
            assertEquals("库存充足。", respRes.content)
            assertEquals("核对库存", respRes.reasoning)
            assertEquals(1, respRes.toolCalls.size)
            assertEquals("get_restock_plan", respRes.toolCalls[0].name)
            assertEquals("""{"days":7}""", respRes.toolCalls[0].argumentsJson)

            try {
                client.streamChat(base, "bad-key", "gpt-4o-mini", listOf(LlmChatMessage("user", "hi")), JSONArray()) {}
                fail("401 should throw LlmClientException")
            } catch (e: LlmClientException) {
                assertEquals(401, e.httpCode)
                assertTrue(e.message!!.contains("密钥无效"))
            }
        } finally {
            server.close()
        }
    }

    @Test
    fun cloudSyncRecordSealingSupportsGzipAndWebRoundTrip() {
        val accountId = "acc-sync-1"
        val accountKey = CloudCrypto.randomSecretBase64Url(32)
        val recordId = CloudCrypto.computeCloudRecordId("medicine", "med-42")
        assertTrue("Record ID must be 64-char lowercase hex", Regex("^[a-f0-9]{64}$").matches(recordId))

        // Small JSON (uncompressed) + large JSON (>2048 bytes, auto GZIP)
        val smallJson = """{"kind":"medicine","doc":{"id":"med-42"}}"""
        val largeJson = """{"kind":"medicine","pad":"${"A".repeat(3200)}"}"""
        val sealedSmall = CloudCrypto.sealSyncRecord(accountKey, accountId, recordId, smallJson)
        val sealedLarge = CloudCrypto.sealSyncRecord(accountKey, accountId, recordId, largeJson)

        val workerPattern = Regex("^[a-zA-Z0-9_-]+$")
        assertTrue("Ciphertext must match Worker base64url allowlist", workerPattern.matches(sealedSmall))
        assertTrue("GZIP ciphertext must match Worker base64url allowlist", workerPattern.matches(sealedLarge))
        assertTrue("Large payload should be compressed", sealedLarge.length < largeJson.length)
        assertEquals(smallJson, CloudCrypto.openSyncRecord(accountKey, accountId, recordId, sealedSmall))
        assertEquals(largeJson, CloudCrypto.openSyncRecord(accountKey, accountId, recordId, sealedLarge))

        try {
            CloudCrypto.openSyncRecord(accountKey, accountId, "0".repeat(64), sealedSmall)
            fail("Mismatched recordId AAD must fail GCM authentication")
        } catch (_: AEADBadTagException) {
            // Expected
        }

        val med = MedicationEntity(
            id = "med-42",
            name = "阿托伐他汀",
            dosageText = "20mg",
            amountPerDose = "1片",
            doseQuantity = 1.0,
            doseUnit = "片",
            slotsJson = """["bedtime"]""",
            inventoryJson = MedboxJson.encodeToString(MedicationInventoryData(remaining = 28.0, unit = "片", updatedAt = 5_000L)),
            createdAt = 1_000L,
            updatedAt = 5_000L
        )
        val bundle = CloudMedicineBundle(listOf(med), emptyList(), emptyList(), emptyList(), emptyList())
        val encoded = CloudSyncCoordinator.encodeWebMedicineBundle(bundle)
        val decoded = CloudSyncCoordinator.decodeWebMedicineBundle(encoded)
        assertEquals(1, decoded.meds.size)
        assertEquals("阿托伐他汀", decoded.meds[0].name)
        assertEquals(1.0, decoded.meds[0].doseQuantity ?: 0.0, 1e-6)
        assertEquals("片", decoded.meds[0].doseUnit)

        val period = ReminderPeriodEntity(slot = "morning", name = "早上", time = "08:30", updatedAt = 9_000L)
        val decodedPeriod = CloudSyncCoordinator.decodeWebReminderPeriod(CloudSyncCoordinator.encodeWebReminderPeriod(period))
        assertNotNull(decodedPeriod)
        assertEquals("08:30", decodedPeriod!!.time)
        assertEquals(9_000L, decodedPeriod.updatedAt)
    }

    @Test
    fun cloudSyncClientSupportsSingleRecordPushAndAuthEndpoints() = runBlocking {
        val tmpDir = Files.createTempDirectory("medbox_p8_cloud_v2").toFile()
        val prefs = NativePreferencesStore(InMemoryPreferencesDataStore())
        val secretStore = NativeSecretStore(File(tmpDir, "secrets"), InMemoryAesGcmCipher())
        var pushedId = ""
        var pushedRev = -1L

        val server = TinyLocalHttpServer { req ->
            when (req.path) {
                "/auth/policy" -> TinyHttpResponse(200, "application/json", """{"allowRegister":true,"emailVerify":true,"inviteRequired":false}""")
                "/auth/send-code" -> TinyHttpResponse(200, "application/json", """{"ok":true}""")
                "/auth/register" -> {
                    val body = JSONObject(req.body)
                    TinyHttpResponse(
                        200,
                        "application/json",
                        JSONObject()
                            .put("id", "acc-new")
                            .put("username", body.getString("username"))
                            .put("publicKey", body.getString("publicKey"))
                            .put("wrapped", body.getString("wrapped"))
                            .toString()
                    )
                }
                "/auth/devices" -> TinyHttpResponse(200, "application/json", """{"devices":[{"id":"s1","device":"Pixel","seen":12345,"current":true}]}""")
                "/sync/push" -> {
                    val body = JSONObject(req.body)
                    pushedId = body.getString("id")
                    pushedRev = body.getLong("rev")
                    TinyHttpResponse(200, "application/json", """{"conflict":false,"rev":7}""")
                }
                else -> TinyHttpResponse(404, "application/json", """{"error":"not found"}""")
            }
        }
        try {
            val client = CloudSyncClient(prefs, secretStore, baseUrl = "http://127.0.0.1:${server.port}")
            val policy = client.fetchAuthPolicy()
            assertTrue(policy.allowRegister && policy.emailVerify && !policy.inviteRequired)
            client.sendEmailCode("user@example.com")
            val session = client.register("user@example.com", "StrongPass2026!", "Pixel-9", emailCode = "123456")
            assertEquals("acc-new", session.id)
            val devices = client.listDevices()
            assertEquals(1, devices.size)
            assertEquals("Pixel", devices[0].device)

            val recId = CloudCrypto.computeCloudRecordId("medicine", "m1")
            val pushRes = client.pushRecord(recId, 0L, "abcDEF1234567890_valid_ciphertext_payload_xyz")
            assertFalse(pushRes.conflict)
            assertEquals(7L, pushRes.rev)
            assertEquals(recId, pushedId)
            assertEquals(0L, pushedRev)
        } finally {
            server.close()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun llmStreamingClientBuildsValidResponsesPayloadWithFlatToolsAndImages() {
        val client = LlmStreamingClient()
        val nestedTools = JSONArray().put(
            JSONObject()
                .put("type", "function")
                .put(
                    "function",
                    JSONObject()
                        .put("name", "get_today_plan")
                        .put("description", "查询今日计划")
                        .put("parameters", JSONObject("""{"type":"object","properties":{}}"""))
                )
        )
        val messages = listOf(
            LlmChatMessage(role = "user", content = "帮我数一下", imageDataUrls = listOf("data:image/jpeg;base64,AAAA")),
            LlmChatMessage(role = "tool", content = """{"ok":true}""", toolCallId = "call_1", toolName = "get_today_plan")
        )
        val payload = client.buildResponsesPayload("o4-mini", messages, nestedTools)

        val tools = payload.getJSONArray("tools")
        assertEquals(1, tools.length())
        val tool0 = tools.getJSONObject(0)
        assertEquals("function", tool0.getString("type"))
        assertEquals("get_today_plan", tool0.getString("name"))
        assertFalse("Responses API tools must be flattened (no nested function key)", tool0.has("function"))

        val input = payload.getJSONArray("input")
        assertEquals(2, input.length())
        val userParts = input.getJSONObject(0).getJSONArray("content")
        assertEquals("input_text", userParts.getJSONObject(0).getString("type"))
        assertEquals("input_image", userParts.getJSONObject(1).getString("type"))
        assertEquals("data:image/jpeg;base64,AAAA", userParts.getJSONObject(1).getString("image_url"))

        val toolOutput = input.getJSONObject(1)
        assertEquals("function_call_output", toolOutput.getString("type"))
        assertEquals("call_1", toolOutput.getString("call_id"))
    }

    private data class TinyHttpRequest(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: String
    )

    private data class TinyHttpResponse(
        val code: Int,
        val contentType: String,
        val body: String
    )

    private class TinyLocalHttpServer(
        private val handler: (TinyHttpRequest) -> TinyHttpResponse
    ) : AutoCloseable {
        private val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        private val pool = Executors.newCachedThreadPool()
        val port: Int = socket.localPort

        init {
            pool.submit {
                while (!socket.isClosed) {
                    val client = runCatching { socket.accept() }.getOrNull() ?: break
                    pool.submit {
                        client.use { s ->
                            val input = BufferedInputStream(s.getInputStream())
                            val headerBytes = ByteArrayOutputStream()
                            var matched = 0
                            while (matched < 4) {
                                val b = input.read()
                                if (b == -1) return@use
                                headerBytes.write(b)
                                matched = when {
                                    (matched == 0 || matched == 2) && b == '\r'.code -> matched + 1
                                    (matched == 1 || matched == 3) && b == '\n'.code -> matched + 1
                                    b == '\r'.code -> 1
                                    else -> 0
                                }
                            }
                            val lines = headerBytes.toString("ISO-8859-1").split("\r\n").filter { it.isNotEmpty() }
                            val reqParts = lines.firstOrNull()?.split(" ") ?: return@use
                            val method = reqParts.getOrNull(0) ?: "GET"
                            val path = reqParts.getOrNull(1) ?: "/"
                            val headers = LinkedHashMap<String, String>()
                            lines.drop(1).forEach { line ->
                                val idx = line.indexOf(':')
                                if (idx > 0) {
                                    headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                                }
                            }
                            val contentLen = headers["content-length"]?.toIntOrNull() ?: 0
                            val bodyBuf = ByteArray(contentLen)
                            var read = 0
                            while (read < contentLen) {
                                val n = input.read(bodyBuf, read, contentLen - read)
                                if (n <= 0) break
                                read += n
                            }
                            val resp = handler(TinyHttpRequest(method, path, headers, String(bodyBuf, 0, read, Charsets.UTF_8)))
                            val bodyBytes = resp.body.toByteArray(Charsets.UTF_8)
                            val head = "HTTP/1.1 ${resp.code} OK\r\nContent-Type: ${resp.contentType}\r\nContent-Length: ${bodyBytes.size}\r\nConnection: close\r\n\r\n"
                            val out = s.getOutputStream()
                            out.write(head.toByteArray(Charsets.ISO_8859_1))
                            out.write(bodyBytes)
                            out.flush()
                        }
                    }
                }
            }
        }

        override fun close() {
            runCatching { socket.close() }
            pool.shutdownNow()
        }
    }

    private class InMemoryPreferencesDataStore : DataStore<Preferences> {
        private val state = MutableStateFlow(emptyPreferences())
        override val data: Flow<Preferences> = state
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            val next = transform(state.value)
            state.value = next
            return next
        }
    }

    private class InMemoryAesGcmCipher : SecretCipher {
        private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        private val rng = SecureRandom()

        override fun encrypt(aad: ByteArray, plaintext: ByteArray): ByteArray {
            val iv = ByteArray(12).also(rng::nextBytes)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
            c.updateAAD(aad)
            val enc = c.doFinal(plaintext)
            return ByteBuffer.allocate(1 + iv.size + enc.size).put(iv.size.toByte()).put(iv).put(enc).array()
        }

        override fun decrypt(aad: ByteArray, ciphertext: ByteArray): ByteArray {
            val ivLen = ciphertext[0].toInt() and 0xFF
            val iv = ciphertext.copyOfRange(1, 1 + ivLen)
            val body = ciphertext.copyOfRange(1 + ivLen, ciphertext.size)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            c.updateAAD(aad)
            return c.doFinal(body)
        }
    }
}
