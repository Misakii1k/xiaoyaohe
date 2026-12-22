(function () {
  'use strict';

  const MAIN_DB_NAME = 'medbox';
  const CLOUD_SYNC_DB_NAME = 'medbox-sync-v1';
  const BATCH_SIZE = 25;
  const PHOTO_CHUNK_BYTES = 64 * 1024;

  const MAIN_STORES = [
    'meds',
    'rules',
    'logs',
    'scheduleRevisions',
    'inventoryLogs',
    'reminderPeriods',
    'assistantMessages',
    'pushStates',
    'syncLanMetadata',
    'outbox',
    'syncV2Metadata'
  ];

  function bridge() {
    if (!window.MedboxLegacyBridge) {
      throw new Error('Legacy export bridge is unavailable');
    }
    return window.MedboxLegacyBridge;
  }

  function bytesToBase64(uint8) {
    let binary = '';
    const step = 0x8000;
    for (let i = 0; i < uint8.length; i += step) {
      const slice = uint8.subarray(i, Math.min(i + step, uint8.length));
      binary += String.fromCharCode.apply(null, slice);
    }
    return btoa(binary);
  }

  async function sha256Hex(arrayBuffer) {
    const digest = await crypto.subtle.digest('SHA-256', arrayBuffer);
    const bytes = new Uint8Array(digest);
    let hex = '';
    for (let i = 0; i < bytes.length; i++) {
      hex += bytes[i].toString(16).padStart(2, '0');
    }
    return hex;
  }

  async function databaseExists(name) {
    if (typeof indexedDB.databases === 'function') {
      try {
        const list = await indexedDB.databases();
        return list.some(function (info) { return info && info.name === name; });
      } catch (_) {
        // Fallback below if WebView restricts indexedDB.databases()
      }
    }
    return true;
  }

  function openExistingReadOnly(name) {
    return new Promise(function (resolve, reject) {
      let createdFresh = false;
      const req = indexedDB.open(name);
      req.onupgradeneeded = function (event) {
        if (event.oldVersion === 0) {
          createdFresh = true;
          try {
            req.transaction.abort();
          } catch (_) {
            // Abort ensures we never materialize an empty legacy DB on fresh installs.
          }
        }
      };
      req.onsuccess = function () {
        if (createdFresh) {
          try { req.result.close(); } catch (_) {}
          resolve(null);
          return;
        }
        resolve(req.result);
      };
      req.onerror = function () {
        if (createdFresh || (req.error && req.error.name === 'AbortError')) {
          resolve(null);
        } else {
          reject(req.error || new Error('Failed to open IndexedDB: ' + name));
        }
      };
    });
  }

  function exportStoreInBatches(db, storeName, reportStoreName) {
    const outName = reportStoreName || storeName;
    return new Promise(function (resolve, reject) {
      if (!db.objectStoreNames.contains(storeName)) {
        resolve(0);
        return;
      }
      const tx = db.transaction([storeName], 'readonly');
      const store = tx.objectStore(storeName);
      const req = store.openCursor();
      let batch = [];
      let total = 0;

      req.onsuccess = function (event) {
        const cursor = event.target.result;
        if (cursor) {
          batch.push({
            key: cursor.key,
            value: cursor.value
          });
          total += 1;
          if (batch.length >= BATCH_SIZE) {
            try {
              bridge().onRecordsBatch(outName, JSON.stringify(batch));
            } catch (err) {
              reject(err);
              return;
            }
            batch = [];
          }
          cursor.continue();
        } else {
          if (batch.length > 0) {
            try {
              bridge().onRecordsBatch(outName, JSON.stringify(batch));
            } catch (err) {
              reject(err);
              return;
            }
          }
          resolve(total);
        }
      };
      req.onerror = function () {
        reject(req.error || new Error('Cursor failed on store ' + storeName));
      };
    });
  }

  function listPhotoKeys(db) {
    return new Promise(function (resolve, reject) {
      if (!db.objectStoreNames.contains('photos')) {
        resolve([]);
        return;
      }
      const tx = db.transaction(['photos'], 'readonly');
      const store = tx.objectStore('photos');
      const req = store.getAllKeys();
      req.onsuccess = function () { resolve(req.result || []); };
      req.onerror = function () { reject(req.error || new Error('Failed to list photo keys')); };
    });
  }

  function readPhotoRecord(db, key) {
    return new Promise(function (resolve, reject) {
      const tx = db.transaction(['photos'], 'readonly');
      const store = tx.objectStore('photos');
      const req = store.get(key);
      req.onsuccess = function () { resolve(req.result || null); };
      req.onerror = function () { reject(req.error || new Error('Failed to read photo ' + key)); };
    });
  }

  async function streamBlobChunks(photoId, role, blob) {
    if (!blob || typeof blob.arrayBuffer !== 'function') {
      return { size: 0, sha256: '' };
    }
    const buf = await blob.arrayBuffer();
    const sha256 = await sha256Hex(buf);
    const total = buf.byteLength;
    let chunkIndex = 0;
    for (let offset = 0; offset < total; offset += PHOTO_CHUNK_BYTES) {
      const end = Math.min(offset + PHOTO_CHUNK_BYTES, total);
      const slice = new Uint8Array(buf, offset, end - offset);
      bridge().onPhotoChunk(photoId, role, chunkIndex, bytesToBase64(slice));
      chunkIndex += 1;
    }
    return { size: total, sha256: sha256, mimeType: blob.type || 'image/jpeg' };
  }

  async function exportPhotos(db) {
    const keys = await listPhotoKeys(db);
    let count = 0;
    for (let i = 0; i < keys.length; i++) {
      const record = await readPhotoRecord(db, keys[i]);
      if (!record) continue;
      const photoId = String(record.id || keys[i]);
      const mainInfo = await streamBlobChunks(photoId, 'main', record.blob);
      const origInfo = record.originalBlob
        ? await streamBlobChunks(photoId, 'original', record.originalBlob)
        : { size: 0, sha256: '' };

      const extra = {};
      Object.keys(record).forEach(function (k) {
        if (['id', 'medId', 'blob', 'originalBlob', 'at', 'kind'].indexOf(k) === -1) {
          extra[k] = record[k];
        }
      });

      bridge().onPhotoComplete(
        JSON.stringify({
          id: photoId,
          medId: String(record.medId || ''),
          kind: String(record.kind || 'original'),
          mimeType: mainInfo.mimeType || 'image/jpeg',
          at: Number(record.at || 0),
          byteSize: mainInfo.size,
          sha256: mainInfo.sha256,
          originalByteSize: origInfo.size,
          originalSha256: origInfo.sha256,
          extraJson: Object.keys(extra).length > 0 ? JSON.stringify(extra) : null
        })
      );
      count += 1;
    }
    return count;
  }

  function dumpLocalStorage() {
    const data = {};
    try {
      for (let i = 0; i < localStorage.length; i++) {
        const key = localStorage.key(i);
        if (key && (key.startsWith('medbox.') || key.startsWith('medbox_') || key.startsWith('medbox:'))) {
          data[key] = localStorage.getItem(key);
        }
      }
    } catch (_) {
      // Ignore inaccessible storage gracefully
    }
    bridge().onLocalStorageDump(JSON.stringify(data));
    return Object.keys(data).length;
  }

  async function runExport() {
    let stage = 'init';
    const counts = {};
    let mainDbVersion = 0;
    let mainDb = null;
    let cloudDb = null;

    try {
      stage = 'open_main_db';
      if (await databaseExists(MAIN_DB_NAME)) {
        mainDb = await openExistingReadOnly(MAIN_DB_NAME);
      }

      if (mainDb) {
        mainDbVersion = mainDb.version || 0;
        for (let i = 0; i < MAIN_STORES.length; i++) {
          const storeName = MAIN_STORES[i];
          stage = 'export_' + storeName;
          counts[storeName] = await exportStoreInBatches(mainDb, storeName);
        }
        stage = 'export_photos';
        counts.photos = await exportPhotos(mainDb);
      } else {
        for (let i = 0; i < MAIN_STORES.length; i++) {
          counts[MAIN_STORES[i]] = 0;
        }
        counts.photos = 0;
      }

      stage = 'open_cloud_sync_db';
      if (await databaseExists(CLOUD_SYNC_DB_NAME)) {
        cloudDb = await openExistingReadOnly(CLOUD_SYNC_DB_NAME);
      }
      if (cloudDb) {
        stage = 'export_cloud_sync_accounts';
        counts.cloudSyncAccounts = await exportStoreInBatches(cloudDb, 'accounts', 'cloudSyncAccounts');
      } else {
        counts.cloudSyncAccounts = 0;
      }

      stage = 'dump_local_storage';
      counts.localStorageKeys = dumpLocalStorage();

      stage = 'finish';
      bridge().onExportFinished(
        JSON.stringify({
          origin: String(window.location.origin || ''),
          mainDbVersion: mainDbVersion,
          counts: counts
        })
      );
    } catch (err) {
      const msg = err && err.message ? err.message : String(err);
      try {
        bridge().onExportError(stage, msg);
      } catch (_) {}
    } finally {
      try { if (mainDb) mainDb.close(); } catch (_) {}
      try { if (cloudDb) cloudDb.close(); } catch (_) {}
    }
  }

  window.__medboxRunLegacyExport = runExport;
  runExport();
})();
