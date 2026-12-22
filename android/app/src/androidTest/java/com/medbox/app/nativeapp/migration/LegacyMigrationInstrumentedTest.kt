package com.medbox.app.nativeapp.migration

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medbox.app.nativeapp.data.MedboxDatabase
import com.medbox.app.nativeapp.data.preferences.InventoryDeductionMode
import com.medbox.app.nativeapp.data.preferences.NativePreferencesStore
import com.medbox.app.nativeapp.data.preferences.ThemePreference
import com.medbox.app.nativeapp.data.repository.IntakeAndInventoryRepository
import com.medbox.app.nativeapp.data.repository.PhotoStorageRepository
import com.medbox.app.nativeapp.data.security.AndroidKeystoreSecretCipher
import com.medbox.app.nativeapp.data.security.NativeSecretStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.File

/**
 * Real Android WebView (`https://localhost`) + Room + DataStore + AndroidKeyStore migration tests.
 * Verifies lossless export, chunked large photo SHA-256 integrity, twice-run idempotency,
 * crash/corruption retry recovery, empty DB handling, and backup JSON fallback.
 */
@RunWith(AndroidJUnit4::class)
class LegacyMigrationInstrumentedTest {

    private lateinit var context: Context
    private lateinit var db: MedboxDatabase
    private lateinit var tempRoot: File
    private lateinit var prefsScope: CoroutineScope
    private lateinit var prefsStore: NativePreferencesStore
    private lateinit var secretStore: NativeSecretStore
    private lateinit var stagingStore: LegacyStagingStore
    private lateinit var photoDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempRoot = File(context.cacheDir, "legacy_mig_test_${System.nanoTime()}").apply { mkdirs() }
        db = Room.inMemoryDatabaseBuilder(context, MedboxDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        prefsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val ds = PreferenceDataStoreFactory.create(
            scope = prefsScope,
            produceFile = { File(tempRoot, "prefs.preferences_pb") }
        )
        prefsStore = NativePreferencesStore(ds)
        secretStore = NativeSecretStore(
            vaultDir = File(tempRoot, "vault"),
            cipher = AndroidKeystoreSecretCipher("com.medbox.app.test_mig_key_v1")
        )
        stagingStore = LegacyStagingStore(File(tempRoot, "staging"))
        photoDir = File(tempRoot, "photos")
    }

    @After
    fun tearDown() {
        db.close()
        prefsScope.cancel()
        tempRoot.deleteRecursively()
    }

    @Test
    fun realHttpsLocalhostIndexedDbMigratesLosslesslyAndIsStrictlyIdempotentAcrossTwoRuns() = runBlocking {
        // 1. Seed a genuine v1.4.3 IndexedDB `medbox` (v10) + `medbox-sync-v1` + localStorage on https://localhost
        seedRealWebViewLegacyDatabases(populateRecords = true)

        val fakeSecrets = object : LegacySecretSource {
            override fun readLegacySecrets(): Map<String, String> = mapOf(
                NativeSecretStore.Keys.AI_LLM_CONFIG to """{"providers":[{"id":"p1","apiKey":"sk-migrated-1"}]}""",
                NativeSecretStore.Keys.CLOUD_ACCOUNT to """{"userId":"u-cloud-1","token":"tok-cloud-1"}"""
            )
        }

        val migrator = LegacyIndexedDbMigrator(
            db = db,
            preferencesStore = prefsStore,
            secretStore = secretStore,
            stagingStore = stagingStore,
            exporter = LegacyExportBridge(context),
            legacySecretSource = fakeSecrets,
            photoDir = photoDir
        )

        // 2. First migration run (offline, headless same-origin https://localhost)
        val summary1 = migrator.migrateIfNeeded(forceReRun = false)
        assertEquals("https://localhost", summary1.sourceOrigin)
        assertEquals(10, summary1.sourceDbVersion)
        assertEquals(2, summary1.tableCounts["meds"])
        assertEquals(1, summary1.tableCounts["rules"])
        assertEquals(1, summary1.tableCounts["logs"])
        assertEquals(1, summary1.tableCounts["scheduleRevisions"])
        assertEquals(1, summary1.tableCounts["inventoryLogs"])
        assertEquals(4, summary1.tableCounts["reminderPeriods"])
        assertEquals(1, summary1.tableCounts["assistantMessages"])
        assertEquals(1, summary1.tableCounts["photos"])
        assertEquals(1, summary1.tableCounts["pushStates"])
        assertEquals(1, summary1.tableCounts["syncLanMetadata"])
        assertEquals(1, summary1.tableCounts["cloudSyncAccounts"])
        assertEquals(4, summary1.migratedSecretsCount) // 2 SecureStorage + 2 LAN pairing secrets

        // Verify active & soft-deleted medications, inventory balance, and unknown extra field
        val medActive = db.medicationDao().getById("med-v143-1")!!
        assertEquals("氨氯地平片", medActive.name)
        assertFalse(medActive.deleted)
        assertEquals(27.0, IntakeAndInventoryRepository.decodeInventory(medActive.inventoryJson)!!.remaining, 1e-6)
        assertTrue(medActive.extraJson.orEmpty().contains("legacyMeta"))

        val medDeleted = db.medicationDao().getById("med-v143-deleted")!!
        assertTrue(medDeleted.deleted)

        // Verify 150KB chunked photo + 20KB originalBlob were persisted cleanly with matching SHA-256
        val photo = db.photoDao().getById("photo-v143-1")!!
        assertEquals(150 * 1024L, photo.byteSize)
        val mainFile = File(photo.filePath)
        assertTrue(mainFile.isFile)
        assertEquals(150 * 1024L, mainFile.length())
        assertEquals(photo.sha256, PhotoStorageRepository.sha256Hex(mainFile.readBytes()))
        assertNotNull(photo.originalFilePath)
        assertTrue(File(photo.originalFilePath!!).isFile)
        assertEquals(20 * 1024L, File(photo.originalFilePath!!).length())

        // Verify non-sensitive preferences -> DataStore & sensitive secrets -> Android Keystore
        val prefs = prefsStore.snapshot()
        assertEquals(ThemePreference.Dark, prefs.themePreference)
        assertTrue(prefs.careModeEnabled)
        assertEquals(InventoryDeductionMode.Intake, prefs.inventoryDeductionMode)
        assertEquals("张阿姨", prefs.userProfileName)
        assertTrue(prefs.legacyMigrationCompleted)
        assertTrue(secretStore.get(NativeSecretStore.Keys.CLOUD_ACCOUNT).orEmpty().contains("tok-cloud-1"))
        assertTrue(secretStore.get(NativeSecretStore.Keys.LAN_KNOWN_PEERS).orEmpty().contains("peer-secret-xyz"))

        // 3. Repeat full migration a SECOND time (forceReRun = true): counts, stock, and digest MUST remain identical
        val summary2 = migrator.migrateIfNeeded(forceReRun = true)
        assertEquals(summary1.digestSha256, summary2.digestSha256)
        assertEquals(2, db.medicationDao().countAll())
        assertEquals(1, db.reminderRuleDao().countAll())
        assertEquals(1, db.intakeLogDao().countAll())
        assertEquals(1, db.inventoryOperationDao().countAll())
        assertEquals(1, db.photoDao().countAll())
        assertEquals(
            27.0,
            IntakeAndInventoryRepository.decodeInventory(db.medicationDao().getById("med-v143-1")!!.inventoryJson)!!.remaining,
            1e-6
        )
    }

    @Test
    fun emptyLegacyDatabaseMigratesCleanlyWithoutFabricatingSampleMedications() = runBlocking {
        seedRealWebViewLegacyDatabases(populateRecords = false)

        val migrator = LegacyIndexedDbMigrator(
            db = db,
            preferencesStore = prefsStore,
            secretStore = secretStore,
            stagingStore = stagingStore,
            exporter = LegacyExportBridge(context),
            legacySecretSource = object : LegacySecretSource {
                override fun readLegacySecrets(): Map<String, String> = emptyMap()
            },
            photoDir = photoDir
        )

        val summary = migrator.migrateIfNeeded()
        assertEquals(0, db.medicationDao().countAll())
        assertEquals(0, db.intakeLogDao().countAll())
        assertEquals(4, db.reminderPeriodDao().countAll()) // 4 built-in periods seeded
        assertEquals(0, summary.tableCounts["meds"])
        assertTrue(prefsStore.snapshot().legacyMigrationCompleted)
    }

    @Test
    fun failedMidMigrationDoesNotMarkCompleteAndSucceedsOnRetry() = runBlocking {
        var attempt = 0
        val flakyExporter = object : LegacyDataExporter {
            override suspend fun exportToStaging(
                stagingStore: LegacyStagingStore,
                onProgress: (String, Float) -> Unit
            ): LegacyExportManifest {
                attempt += 1
                stagingStore.reset()
                if (attempt == 1) {
                    throw LegacyMigrationException("export_meds", "模拟中途崩溃中断", true)
                }
                stagingStore.appendStoreBatch(
                    "meds",
                    """[{"key":"m-retry","value":{"id":"m-retry","name":"重试恢复药","slots":["morning"]}}]"""
                )
                stagingStore.writeLocalStorageDump("""{"medbox.theme-preference":"light"}""")
                return stagingStore.writeManifest("""{"origin":"https://localhost","mainDbVersion":10,"counts":{"meds":1}}""")
            }
        }

        val migrator = LegacyIndexedDbMigrator(
            db = db,
            preferencesStore = prefsStore,
            secretStore = secretStore,
            stagingStore = stagingStore,
            exporter = flakyExporter,
            legacySecretSource = object : LegacySecretSource {
                override fun readLegacySecrets(): Map<String, String> = emptyMap()
            },
            photoDir = photoDir
        )

        var failedFirst = false
        try {
            migrator.migrateIfNeeded()
        } catch (_: LegacyMigrationException) {
            failedFirst = true
        }
        assertTrue(failedFirst)
        assertFalse(prefsStore.snapshot().legacyMigrationCompleted)
        assertEquals(0, db.medicationDao().countAll())

        // Retry succeeds cleanly and marks migration_complete
        val summary = migrator.migrateIfNeeded()
        assertEquals(1, summary.tableCounts["meds"])
        assertEquals(1, db.medicationDao().countAll())
        assertTrue(prefsStore.snapshot().legacyMigrationCompleted)
    }

    @Test
    fun backupJsonFallbackImportsIdempotently() = runBlocking {
        val migrator = LegacyIndexedDbMigrator(
            db = db,
            preferencesStore = prefsStore,
            secretStore = secretStore,
            stagingStore = stagingStore,
            exporter = LegacyExportBridge(context),
            legacySecretSource = object : LegacySecretSource {
                override fun readLegacySecrets(): Map<String, String> = emptyMap()
            },
            photoDir = photoDir
        )
        val backupJson = """
            {
              "version": 10,
              "meds": [{"id":"b-med-1","name":"备份导入药","slots":["evening"]}],
              "rules": [{"id":"b-rule-1","medId":"b-med-1","slot":"evening","time":"18:30"}],
              "logs": [{"id":"occurrence:b-rule-1:2026-12-20","medId":"b-med-1","slot":"evening","dueAt":1797762600000,"status":"taken"}]
            }
        """.trimIndent()
        val s1 = migrator.importFromBackupJson(backupJson)
        val s2 = migrator.importFromBackupJson(backupJson)
        assertEquals(s1.digestSha256, s2.digestSha256)
        assertEquals(1, db.medicationDao().countAll())
        assertEquals(1, db.reminderRuleDao().countAll())
        assertEquals(1, db.intakeLogDao().countAll())
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun seedRealWebViewLegacyDatabases(populateRecords: Boolean) {
        val done = CompletableDeferred<Unit>()
        var webView: WebView? = null
        val script = """
            (async function() {
              try {
                localStorage.clear();
                await new Promise((res) => { const r = indexedDB.deleteDatabase('medbox'); r.onsuccess = r.onerror = r.onblocked = () => res(); });
                await new Promise((res) => { const r = indexedDB.deleteDatabase('medbox-sync-v1'); r.onsuccess = r.onerror = r.onblocked = () => res(); });
                if (!${populateRecords}) {
                  window.SeedBridge.onDone('ok');
                  return;
                }
                localStorage.setItem('medbox.theme-preference', 'dark');
                localStorage.setItem('medbox.care-mode.v1', 'on');
                localStorage.setItem('medbox:inventory-deduction-mode', 'intake');
                localStorage.setItem('medbox_user_profile_name', '张阿姨');
                localStorage.setItem('medbox.lan-sync.peers.v1', JSON.stringify([{id:'p1',secret:'peer-secret-xyz'}]));
                localStorage.setItem('medbox.lan-sync.local-auto.v1', JSON.stringify({deviceId:'d1',secret:'auto-secret'}));

                const db = await new Promise((resolve, reject) => {
                  const req = indexedDB.open('medbox', 10);
                  req.onupgradeneeded = () => {
                    const d = req.result;
                    d.createObjectStore('meds', { keyPath: 'id' });
                    d.createObjectStore('rules', { keyPath: 'id' }).createIndex('byMed', 'medId');
                    d.createObjectStore('logs', { keyPath: 'id' }).createIndex('byDue', 'dueAt');
                    d.createObjectStore('photos', { keyPath: 'id' }).createIndex('byMed', 'medId');
                    d.createObjectStore('pushStates', { keyPath: 'id' });
                    const sr = d.createObjectStore('scheduleRevisions', { keyPath: 'id' });
                    sr.createIndex('byMed', 'medId');
                    sr.createIndex('bySourceRule', 'sourceRuleId');
                    d.createObjectStore('syncLanMetadata', { keyPath: 'key' });
                    const il = d.createObjectStore('inventoryLogs', { keyPath: 'id' });
                    il.createIndex('byMed', 'medId');
                    il.createIndex('byTimestamp', 'timestamp');
                    d.createObjectStore('reminderPeriods', { keyPath: 'slot' });
                    d.createObjectStore('assistantMessages', { keyPath: 'id' }).createIndex('byCreatedAt', 'createdAt');
                  };
                  req.onsuccess = () => resolve(req.result);
                  req.onerror = () => reject(req.error);
                });

                const mainPhotoBytes = new Uint8Array(150 * 1024);
                for (let i = 0; i < mainPhotoBytes.length; i++) mainPhotoBytes[i] = (i * 13) & 255;
                const origPhotoBytes = new Uint8Array(20 * 1024);
                for (let i = 0; i < origPhotoBytes.length; i++) origPhotoBytes[i] = (i * 7) & 255;

                await new Promise((resolve, reject) => {
                  const tx = db.transaction([
                    'meds','rules','logs','photos','pushStates','scheduleRevisions',
                    'syncLanMetadata','inventoryLogs','reminderPeriods','assistantMessages'
                  ], 'readwrite');
                  tx.objectStore('meds').put({
                    id: 'med-v143-1', name: '氨氯地平片', dosageText: '5mg', amountPerDose: '1片',
                    doseQuantity: 1, doseUnit: '片', doseSourceText: '1片',
                    slots: ['morning'], mealRels: ['after'], daysOfWeek: [],
                    inventory: { remaining: 27, unit: '片', packageQuantity: 14, packageUnit: '盒', updatedAt: 1700000000000 },
                    expiryLocalDate: '2027-08-31', createdAt: 1700000000000, updatedAt: 1700000000000,
                    legacyMeta: 'keep-this'
                  });
                  tx.objectStore('meds').put({
                    id: 'med-v143-deleted', name: '已停用药', slots: ['bedtime'], deleted: true,
                    createdAt: 1690000000000, updatedAt: 1695000000000
                  });
                  tx.objectStore('rules').put({
                    id: 'rule-v143-1', medId: 'med-v143-1', slot: 'morning', time: '08:00',
                    daysOfWeek: [], enabled: true, createdAt: 1700000000000, updatedAt: 1700000000000
                  });
                  tx.objectStore('logs').put({
                    id: 'occurrence:rule-v143-1:2026-12-20', occurrenceId: 'occurrence:rule-v143-1:2026-12-20',
                    medId: 'med-v143-1', slot: 'morning', dueAt: 1797724800000, status: 'taken',
                    actedAt: 1797724900000, inventoryDelta: 1, inventoryOperationLogId: 'inv-v143-1',
                    updatedAt: 1797724900000
                  });
                  tx.objectStore('scheduleRevisions').put({
                    id: 'schedule:rule-v143-1:1700000000000:abc', medId: 'med-v143-1',
                    sourceRuleId: 'rule-v143-1', effectiveDate: '2026-12-01', createdAt: 1700000000000,
                    enabled: true, slot: 'morning', time: '08:00', daysOfWeek: []
                  });
                  tx.objectStore('inventoryLogs').put({
                    id: 'inv-v143-1', medId: 'med-v143-1', action: 'deduct',
                    previousRemaining: 28, newRemaining: 27, delta: -1, unit: '片',
                    source: 'intake', canUndo: true, intakeLogId: 'occurrence:rule-v143-1:2026-12-20',
                    timestamp: 1797724900000
                  });
                  tx.objectStore('reminderPeriods').put({ slot: 'morning', time: '08:00', mode: 'strong', enabled: true, updatedAt: 1700000000000 });
                  tx.objectStore('reminderPeriods').put({ slot: 'noon', time: '12:00', mode: 'strong', enabled: true, updatedAt: 1700000000000 });
                  tx.objectStore('reminderPeriods').put({ slot: 'evening', time: '18:00', mode: 'strong', enabled: true, updatedAt: 1700000000000 });
                  tx.objectStore('reminderPeriods').put({ slot: 'bedtime', time: '21:30', mode: 'strong', enabled: true, updatedAt: 1700000000000 });
                  tx.objectStore('assistantMessages').put({
                    id: 'am-1', sessionId: 'sess-1', role: 'assistant', content: '今天早间已服', createdAt: 1797725000000
                  });
                  tx.objectStore('pushStates').put({ id: 'ps-1', updatedAt: 1797725000000 });
                  tx.objectStore('syncLanMetadata').put({ key: 'counter', clock: 12, updatedAt: 1797725000000 });
                  tx.objectStore('photos').put({
                    id: 'photo-v143-1', medId: 'med-v143-1', kind: 'ai_packshot', at: 1797725000000,
                    blob: new Blob([mainPhotoBytes], { type: 'image/jpeg' }),
                    originalBlob: new Blob([origPhotoBytes], { type: 'image/jpeg' })
                  });
                  tx.oncomplete = () => resolve();
                  tx.onerror = () => reject(tx.error);
                });
                db.close();

                const cloudDb = await new Promise((resolve, reject) => {
                  const req = indexedDB.open('medbox-sync-v1', 1);
                  req.onupgradeneeded = () => { req.result.createObjectStore('accounts'); };
                  req.onsuccess = () => resolve(req.result);
                  req.onerror = () => reject(req.error);
                });
                await new Promise((resolve, reject) => {
                  const tx = cloudDb.transaction(['accounts'], 'readwrite');
                  tx.objectStore('accounts').put({ cursor: 'cur-99', remote: {}, base: {}, updatedAt: 1797725000000 }, 'u-cloud-1');
                  tx.oncomplete = () => resolve();
                  tx.onerror = () => reject(tx.error);
                });
                cloudDb.close();

                window.SeedBridge.onDone('ok');
              } catch (e) {
                window.SeedBridge.onError(String(e));
              }
            })();
        """.trimIndent()

        val html = "<!doctype html><html><body><script>$script</script></body></html>"

        try {
            withContext(Dispatchers.Main) {
                val wv = WebView(context)
                webView = wv
                wv.settings.javaScriptEnabled = true
                wv.settings.domStorageEnabled = true
                wv.settings.databaseEnabled = true
                wv.addJavascriptInterface(
                    object {
                        @JavascriptInterface
                        fun onDone(status: String) { done.complete(Unit) }

                        @JavascriptInterface
                        fun onError(msg: String) { done.completeExceptionally(IllegalStateException(msg)) }
                    },
                    "SeedBridge"
                )
                wv.webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse {
                        val uri: Uri? = request?.url
                        return if (uri?.scheme == "https" && uri.host == "localhost") {
                            WebResourceResponse("text/html", "UTF-8", 200, "OK", emptyMap(), ByteArrayInputStream(html.toByteArray()))
                        } else {
                            WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                        }
                    }
                }
                wv.loadUrl("https://localhost/__seed_legacy_test__")
            }
            withTimeout(30_000L) { done.await() }
        } finally {
            Handler(Looper.getMainLooper()).post {
                runCatching { webView?.destroy() }
            }
        }
    }
}
