package com.medbox.app.migration

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import com.medbox.app.data.LegacyMigrationStats
import com.medbox.app.data.MedboxLocalStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

sealed interface LegacyMigrationState {
    data object Idle : LegacyMigrationState
    data object Checking : LegacyMigrationState
    data class Migrating(val stageText: String = "正在读取旧版小药盒数据...") : LegacyMigrationState
    data class Completed(
        val stats: LegacyMigrationStats,
        val importedAtMs: Long,
        val newlyImported: Boolean,
    ) : LegacyMigrationState
    data object NoLegacyData : LegacyMigrationState
    data class Failed(val message: String) : LegacyMigrationState
}

/**
 * 旧版架构（Capacitor WebView + IndexedDB / localStorage）一次性自动数据导入器。
 *
 * 工作原理：
 * 1. 新版 1.5.0+ 同包名（com.medbox.app）覆盖安装首次启动时，自动检测旧版 WebView 数据目录。
 * 2. 若检测到旧版数据且尚未迁移，在后台主线程创建不可见的离屏 WebView，以旧版同源
 *    `https://localhost/` 加载内联只读提取脚本，打开名为 `medbox` 的旧版 IndexedDB 与 localStorage。
 * 3. 分批通过 `@JavascriptInterface` 将所有表（药品、提醒规则、打卡日志、计划快照、库存流水、
 *    时段设置、AI 聊天记录、药盒照片 Blob、localStorage 偏好）回传并幂等写入原生 SQLite。
 * 4. 全程只读不删除旧版 IndexedDB，保留随时回退与手动重试能力；完成后即刻销毁离屏 WebView。
 */
class LegacyWebDataMigrator(
    private val appContext: Context,
    private val store: MedboxLocalStore = MedboxLocalStore.getInstance(appContext),
) {
    companion object {
        private const val PREFS_NAME = "medbox_legacy_migration"
        private const val KEY_STATUS = "migration_v1_status"
        private const val KEY_IMPORTED_AT = "migration_v1_imported_at"
        private const val KEY_LAST_SUMMARY = "migration_v1_summary"

        private const val STATUS_DONE = "DONE"
        private const val STATUS_NO_LEGACY = "NO_LEGACY"

        private const val LEGACY_ORIGIN = "https://localhost/"
        private const val MIGRATION_TIMEOUT_MS = 25_000L
        private const val BRIDGE_NAME = "MedboxLegacyBridge"

        private val LEGACY_WEBVIEW_DIRS = listOf(
            "app_webview/Default/IndexedDB",
            "app_webview/Default/Local Storage",
            "app_webview/IndexedDB",
            "app_webview/Local Storage",
        )
    }

    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val mutex = Mutex()
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _state = MutableStateFlow(loadPersistedState())
    val state: StateFlow<LegacyMigrationState> = _state.asStateFlow()

    private fun loadPersistedState(): LegacyMigrationState {
        return when (prefs.getString(KEY_STATUS, null)) {
            STATUS_DONE -> LegacyMigrationState.Completed(
                stats = store.getStats(),
                importedAtMs = prefs.getLong(KEY_IMPORTED_AT, 0L),
                newlyImported = false,
            )
            STATUS_NO_LEGACY -> LegacyMigrationState.NoLegacyData
            else -> LegacyMigrationState.Idle
        }
    }

    fun hasLegacyWebStorageDir(): Boolean {
        val dataRoot = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            appContext.dataDir
        } else {
            appContext.filesDir.parentFile ?: appContext.filesDir
        }
        return LEGACY_WEBVIEW_DIRS.any { rel ->
            val dir = File(dataRoot, rel)
            dir.exists() && (dir.listFiles()?.isNotEmpty() == true)
        }
    }

    /**
     * 安装升级后首次启动自动调用：若已迁移或无旧版数据则直接跳过，不拉起 WebView。
     */
    suspend fun runAutoMigrationIfNeeded(): LegacyMigrationState = mutex.withLock {
        val savedStatus = prefs.getString(KEY_STATUS, null)
        if (savedStatus == STATUS_DONE) {
            val state = LegacyMigrationState.Completed(
                stats = store.getStats(),
                importedAtMs = prefs.getLong(KEY_IMPORTED_AT, 0L),
                newlyImported = false,
            )
            _state.value = state
            return@withLock state
        }
        if (savedStatus == STATUS_NO_LEGACY && !hasLegacyWebStorageDir()) {
            _state.value = LegacyMigrationState.NoLegacyData
            return@withLock LegacyMigrationState.NoLegacyData
        }
        return@withLock executeMigrationInternal(force = false)
    }

    /**
     * 设置页手动触发：强制重新扫描旧版 IndexedDB 并幂等覆盖导入。
     */
    suspend fun runManualMigration(): LegacyMigrationState = mutex.withLock {
        return@withLock executeMigrationInternal(force = true)
    }

    private suspend fun executeMigrationInternal(force: Boolean): LegacyMigrationState {
        _state.value = LegacyMigrationState.Checking
        val hasLegacyDir = withContext(Dispatchers.IO) { hasLegacyWebStorageDir() }
        if (!hasLegacyDir && !force) {
            prefs.edit().putString(KEY_STATUS, STATUS_NO_LEGACY).apply()
            _state.value = LegacyMigrationState.NoLegacyData
            return LegacyMigrationState.NoLegacyData
        }

        _state.value = LegacyMigrationState.Migrating("正在从旧版小药盒读取数据...")

        val completion = CompletableDeferred<Result<LegacyMigrationStats>>()
        val finished = AtomicBoolean(false)
        val writeExecutor = Executors.newSingleThreadExecutor()
        val importedMeds = AtomicInteger(0)
        val importedRules = AtomicInteger(0)
        val importedLogs = AtomicInteger(0)
        val importedRevisions = AtomicInteger(0)
        val importedInvLogs = AtomicInteger(0)
        val importedPeriods = AtomicInteger(0)
        val importedAssistant = AtomicInteger(0)
        val importedPhotos = AtomicInteger(0)
        val importedKv = AtomicInteger(0)

        var webViewRef: WebView? = null

        fun cleanupWebView() {
            mainHandler.post {
                try {
                    webViewRef?.apply {
                        stopLoading()
                        removeJavascriptInterface(BRIDGE_NAME)
                        loadUrl("about:blank")
                        destroy()
                    }
                } catch (_: Throwable) {
                    // 忽略清理异常
                } finally {
                    webViewRef = null
                }
            }
        }

        val bridge = object {
            @JavascriptInterface
            fun onProgress(message: String) {
                if (!finished.get()) {
                    _state.value = LegacyMigrationState.Migrating(message)
                }
            }

            @JavascriptInterface
            fun onLocalStorage(jsonStr: String) {
                writeExecutor.execute {
                    try {
                        val obj = JSONObject(jsonStr)
                        val count = store.upsertLocalStorage(obj)
                        importedKv.addAndGet(count)
                    } catch (_: Throwable) {
                        // 单项失败不中断主流程
                    }
                }
            }

            @JavascriptInterface
            fun onStoreBatch(storeName: String, jsonArrayStr: String) {
                writeExecutor.execute {
                    try {
                        val arr = JSONArray(jsonArrayStr)
                        val count = store.upsertStoreBatch(storeName, arr)
                        when (storeName) {
                            "meds" -> importedMeds.addAndGet(count)
                            "rules" -> importedRules.addAndGet(count)
                            "logs" -> importedLogs.addAndGet(count)
                            "scheduleRevisions" -> importedRevisions.addAndGet(count)
                            "inventoryLogs" -> importedInvLogs.addAndGet(count)
                            "reminderPeriods" -> importedPeriods.addAndGet(count)
                            "assistantMessages" -> importedAssistant.addAndGet(count)
                        }
                    } catch (_: Throwable) {
                        // 单批解析失败继续处理其余批次
                    }
                }
            }

            @JavascriptInterface
            fun onPhotoRecord(
                id: String,
                medId: String,
                kind: String,
                capturedAt: Long,
                dataUrl: String,
                originalDataUrl: String,
            ) {
                writeExecutor.execute {
                    try {
                        val ok = store.savePhotoFromDataUrl(
                            id = id,
                            medId = medId,
                            kind = kind,
                            capturedAt = capturedAt,
                            dataUrl = dataUrl.takeIf { it.isNotBlank() },
                            originalDataUrl = originalDataUrl.takeIf { it.isNotBlank() },
                        )
                        if (ok) importedPhotos.incrementAndGet()
                    } catch (_: Throwable) {
                        // 单张照片失败不阻断其余数据
                    }
                }
            }

            @JavascriptInterface
            fun onComplete(hasDb: Boolean) {
                // 排在单线程写入队列尾部，确保所有批次均已落盘
                writeExecutor.execute {
                    if (finished.compareAndSet(false, true)) {
                        val stats = LegacyMigrationStats(
                            meds = importedMeds.get(),
                            rules = importedRules.get(),
                            logs = importedLogs.get(),
                            scheduleRevisions = importedRevisions.get(),
                            inventoryLogs = importedInvLogs.get(),
                            reminderPeriods = importedPeriods.get(),
                            assistantMessages = importedAssistant.get(),
                            photos = importedPhotos.get(),
                            localStorageKeys = importedKv.get(),
                        )
                        if (!hasDb && stats.totalRecords == 0 && stats.localStorageKeys == 0) {
                            completion.complete(Result.success(LegacyMigrationStats()))
                        } else {
                            completion.complete(Result.success(stats))
                        }
                    }
                }
            }

            @JavascriptInterface
            fun onError(errorMessage: String) {
                writeExecutor.execute {
                    if (finished.compareAndSet(false, true)) {
                        completion.complete(Result.failure(IllegalStateException(errorMessage.ifBlank { "读取旧版数据失败" })))
                    }
                }
            }
        }

        // 在主线程启动离屏 WebView 执行只读提取脚本
        val launchError = withContext(Dispatchers.Main) {
            try {
                webViewRef = createHeadlessWebView(bridge)
                webViewRef?.loadDataWithBaseURL(
                    LEGACY_ORIGIN,
                    MIGRATION_HTML,
                    "text/html",
                    "UTF-8",
                    null,
                )
                null
            } catch (t: Throwable) {
                t
            }
        }

        if (launchError != null) {
            writeExecutor.shutdown()
            cleanupWebView()
            val errState = LegacyMigrationState.Failed("启动旧版数据读取器失败：${launchError.message ?: "系统 WebView 不可用"}")
            _state.value = errState
            return errState
        }

        val outcome = withTimeoutOrNull(MIGRATION_TIMEOUT_MS) {
            completion.await()
        }

        finished.set(true)
        cleanupWebView()
        writeExecutor.shutdown()

        if (outcome == null) {
            val errState = LegacyMigrationState.Failed("读取旧版数据超时，可在设置页点击重试")
            _state.value = errState
            return errState
        }

        return outcome.fold(
            onSuccess = { imported ->
                val dbStats = withContext(Dispatchers.IO) { store.getStats() }
                if (imported.totalRecords == 0 && imported.localStorageKeys == 0 && dbStats.totalRecords == 0) {
                    prefs.edit().putString(KEY_STATUS, STATUS_NO_LEGACY).apply()
                    _state.value = LegacyMigrationState.NoLegacyData
                    LegacyMigrationState.NoLegacyData
                } else {
                    val now = System.currentTimeMillis()
                    prefs.edit()
                        .putString(KEY_STATUS, STATUS_DONE)
                        .putLong(KEY_IMPORTED_AT, now)
                        .putString(KEY_LAST_SUMMARY, dbStats.summaryText())
                        .apply()
                    val done = LegacyMigrationState.Completed(
                        stats = dbStats,
                        importedAtMs = now,
                        newlyImported = true,
                    )
                    _state.value = done
                    done
                }
            },
            onFailure = { err ->
                val errState = LegacyMigrationState.Failed(err.message ?: "导入旧版数据失败")
                _state.value = errState
                errState
            },
        )
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createHeadlessWebView(bridge: Any): WebView {
        return WebView(appContext).apply {
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                @Suppress("DEPRECATION")
                databaseEnabled = true
                cacheMode = WebSettings.LOAD_NO_CACHE
                blockNetworkImage = true
                blockNetworkLoads = true
            }
            addJavascriptInterface(bridge, BRIDGE_NAME)
        }
    }
}

/**
 * 内联只读提取脚本：以旧版 Capacitor 同源 `https://localhost/` 打开 IndexedDB('medbox') 与 localStorage。
 * 注意：调用 `indexedDB.open('medbox')` 时不传版本号，保证绝不触发旧库结构变更；
 * 若检测到旧库尚未建任何对象仓库（全新安装时 open 可能触发空库创建），立即关闭并删除该空库。
 */
private val MIGRATION_HTML = """
<!doctype html>
<html>
<head><meta charset="utf-8"></head>
<body>
<script>
(async function () {
  var B = window.MedboxLegacyBridge;
  if (!B) return;

  function readAllFromStore(db, storeName) {
    return new Promise(function (resolve, reject) {
      try {
        var tx = db.transaction(storeName, 'readonly');
        var store = tx.objectStore(storeName);
        var req = store.getAll();
        req.onsuccess = function () { resolve(req.result || []); };
        req.onerror = function () { reject(req.error || new Error('read failed: ' + storeName)); };
      } catch (e) {
        reject(e);
      }
    });
  }

  function blobToDataUrl(blob) {
    return new Promise(function (resolve) {
      if (!blob || !(blob instanceof Blob)) {
        resolve('');
        return;
      }
      try {
        var reader = new FileReader();
        reader.onloadend = function () {
          resolve(typeof reader.result === 'string' ? reader.result : '');
        };
        reader.onerror = function () { resolve(''); };
        reader.readAsDataURL(blob);
      } catch (e) {
        resolve('');
      }
    });
  }

  try {
    // 1. 提取 localStorage 全部偏好设置
    B.onProgress('正在读取旧版偏好设置...');
    var kv = {};
    try {
      for (var i = 0; i < window.localStorage.length; i++) {
        var k = window.localStorage.key(i);
        if (k != null) {
          kv[k] = String(window.localStorage.getItem(k) || '');
        }
      }
    } catch (e) {}
    if (Object.keys(kv).length > 0) {
      B.onLocalStorage(JSON.stringify(kv));
    }

    // 2. 检测并打开旧版 IndexedDB('medbox')
    if (typeof window.indexedDB === 'undefined') {
      B.onComplete(false);
      return;
    }

    var createdEmpty = false;
    var db = await new Promise(function (resolve, reject) {
      var req = window.indexedDB.open('medbox');
      req.onupgradeneeded = function (ev) {
        if (ev.oldVersion === 0) {
          createdEmpty = true;
        }
      };
      req.onsuccess = function () { resolve(req.result); };
      req.onerror = function () { reject(req.error || new Error('open medbox db failed')); };
      req.onblocked = function () { reject(new Error('旧版数据库被占用，请重试')); };
    });

    if (createdEmpty || db.objectStoreNames.length === 0) {
      db.close();
      try { window.indexedDB.deleteDatabase('medbox'); } catch (e) {}
      B.onComplete(false);
      return;
    }

    var jsonStores = [
      { name: 'meds', label: '药品清单' },
      { name: 'rules', label: '用药提醒规则' },
      { name: 'logs', label: '服药打卡记录' },
      { name: 'scheduleRevisions', label: '服药计划历史' },
      { name: 'inventoryLogs', label: '库存变动流水' },
      { name: 'reminderPeriods', label: '时段提醒配置' },
      { name: 'assistantMessages', label: 'AI 助手记录' },
      { name: 'pushStates', label: '提醒推送状态' },
      { name: 'syncLanMetadata', label: '同步元数据' }
    ];

    var BATCH_SIZE = 80;
    for (var s = 0; s < jsonStores.length; s++) {
      var entry = jsonStores[s];
      if (!db.objectStoreNames.contains(entry.name)) continue;
      B.onProgress('正在导入' + entry.label + '...');
      var rows = await readAllFromStore(db, entry.name);
      for (var offset = 0; offset < rows.length; offset += BATCH_SIZE) {
        var chunk = rows.slice(offset, offset + BATCH_SIZE);
        B.onStoreBatch(entry.name, JSON.stringify(chunk));
      }
    }

    // 3. 逐条导出药盒照片 Blob
    if (db.objectStoreNames.contains('photos')) {
      B.onProgress('正在导入药盒照片...');
      var photos = await readAllFromStore(db, 'photos');
      for (var p = 0; p < photos.length; p++) {
        var photo = photos[p];
        if (!photo || !photo.id || !photo.medId) continue;
        var dataUrl = await blobToDataUrl(photo.blob);
        var origUrl = await blobToDataUrl(photo.originalBlob);
        if (dataUrl) {
          B.onPhotoRecord(
            String(photo.id),
            String(photo.medId),
            String(photo.kind || 'original'),
            Number(photo.at || 0),
            dataUrl,
            origUrl || ''
          );
        }
      }
    }

    db.close();
    B.onComplete(true);
  } catch (err) {
    B.onError(String((err && err.message) || err || 'unknown error'));
  }
})();
</script>
</body>
</html>
""".trimIndent()
