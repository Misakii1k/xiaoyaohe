import 'fake-indexeddb/auto';
import { describe, expect, it, vi } from 'vitest';
import { emptyIdentity, type InventoryOperationLog } from '../src/db/schema';
import { mergeBundle, SyncConflict, type MedicineBundle } from '../src/cloud/syncMerge';
import { applyChanges, type Doc } from '../src/cloud/syncData';
import { backup, cipher, optionsFor, reconcile, restore, synchronize } from '../src/cloud/syncEngine';
import { getSession, type Session } from '../src/cloud/auth';
import { api } from '../src/cloud/api';
import { openMedboxDatabase } from '../src/db/local';
import { undoInventoryOperation } from '../src/db/repositories/inventoryRepo';

vi.mock('../src/features/reminderScheduler', () => ({ rescheduleMedicationReminders: vi.fn() }));
vi.mock('../src/cloud/auth', () => ({ getSession: vi.fn() }));
vi.mock('../src/cloud/api', () => ({ api: vi.fn() }));

function bundle(remaining = 10, op?: string): MedicineBundle {
  const delta = remaining - 10;
  const row: InventoryOperationLog = {
    id: op ?? '', medId: 'm', medName: 'example', unit: '粒', delta, timestamp: 1,
    previousRemaining: 10, newRemaining: remaining, action: delta > 0 ? 'add' : 'deduct',
    source: delta > 0 ? 'manual' : 'intake',
  };
  return {
    meds: [{ id: 'm', name: 'example', dosageText: '1 mg', amountPerDose: '1粒',
      inventory: { remaining, unit: '粒' }, slots: ['noon'], mealRels: [], mealRelsBySlot: {}, daysOfWeek: [],
      reminderMode: 'strong', identity: emptyIdentity(), updatedAt: 1 }],
    inventoryLogs: op ? [row] : [], rules: [], scheduleRevisions: [],
    logs: delta < 0 ? [{ id: 'dose', medId: 'm', status: 'taken', slot: 'noon', dueAt: 50, updatedAt: 55,
      inventoryDelta: -delta, inventoryOperationLogId: op }] : [],
  };
}

describe('cloud medication sync', () => {
  it('adds independent restocks once, including equal amounts', () => {
    const result = mergeBundle(bundle(), bundle(20, 'a'), bundle(20, 'b'));
    expect(result.meds[0]?.inventory?.remaining).toBe(30);
    expect(result.inventoryLogs).toHaveLength(2);
    expect(result.inventoryLogs[1]).toMatchObject({ previousRemaining: 20, newRemaining: 30 });
    expect(mergeBundle(bundle(), bundle(20, 'a'), result)).toEqual(result);
    const second = bundle(20, 'b');
    expect(mergeBundle(bundle(), second, result)).toEqual(result);
    expect(second.inventoryLogs[0]?.newRemaining).toBe(20);
  });

  it('lets the user undo the latest merged restock without losing the earlier one', async () => {
    const second = bundle(20, 'b');
    second.inventoryLogs[0]!.canUndo = true;
    const value = mergeBundle(bundle(), bundle(20, 'a'), second);
    const db = await openMedboxDatabase();
    await db.clear('meds');
    await db.clear('rules');
    await db.clear('logs');
    await db.clear('inventoryLogs');
    await db.clear('scheduleRevisions');
    try {
      await applyChanges([{ after: { kind: 'medicine', id: 'm', value } }]);
      expect(await undoInventoryOperation('b')).toMatchObject({ ok: true });
      expect((await db.get('meds', 'm'))?.inventory?.remaining).toBe(20);
    } finally {
      await db.delete('meds', 'm');
      await db.clear('inventoryLogs');
    }
  });

  it('keeps a continuous ledger when a restock and a dose meet', () => {
    const dose = bundle(9, 'dose');
    dose.inventoryLogs[0]!.timestamp = 2;
    const result = mergeBundle(bundle(), dose, bundle(20, 'restock'));
    expect(result.meds[0]?.inventory?.remaining).toBe(19);
    expect(result.inventoryLogs.find(op => op.id === 'dose')).toMatchObject({
      previousRemaining: 20, newRemaining: 19,
    });
    expect(mergeBundle(bundle(), bundle(20, 'restock'), dose)).toEqual(result);
  });

  it('deduplicates the same intake and its stock ledger', () => {
    const result = mergeBundle(bundle(), bundle(9, 'a'), bundle(9, 'b'));
    expect(result.meds[0]?.inventory?.remaining).toBe(9);
    expect(result.inventoryLogs).toHaveLength(1);
    expect(result.logs[0]?.inventoryOperationLogId).toBe(result.inventoryLogs[0]?.id);
  });

  it('智能自动合并双端并发改动、删除与编辑以及无基准数据（无需手动确认）', () => {
    // 1. 同药不同字段分别修改 -> 两项改动同时保留
    const editNote = bundle();
    editNote.meds[0]!.notes = '饭后温水送服';
    editNote.meds[0]!.updatedAt = 100;
    const editDose = bundle();
    editDose.meds[0]!.amountPerDose = '2粒';
    editDose.meds[0]!.updatedAt = 200;
    const combinedFields = mergeBundle(bundle(), editNote, editDose);
    expect(combinedFields.meds[0]?.notes).toBe('饭后温水送服');
    expect(combinedFields.meds[0]?.amountPerDose).toBe('2粒');
    expect(mergeBundle(bundle(), editDose, editNote)).toEqual(combinedFields);

    // 2. 同字段竞争 -> 最新 updatedAt 自动胜出（且满足交换律）
    const olderDose = bundle();
    olderDose.meds[0]!.amountPerDose = '2粒';
    olderDose.meds[0]!.updatedAt = 150;
    const newerDose = bundle();
    newerDose.meds[0]!.amountPerDose = '3粒';
    newerDose.meds[0]!.updatedAt = 300;
    const latestWins = mergeBundle(bundle(), olderDose, newerDose);
    expect(latestWins.meds[0]?.amountPerDose).toBe('3粒');
    expect(mergeBundle(bundle(), newerDose, olderDose)).toEqual(latestWins);

    // 3. 无基准（如新设备首次同步已有数据）-> 自动按最新时间收敛不抛冲突
    const unbased = mergeBundle(undefined, olderDose, newerDose);
    expect(unbased.meds[0]?.amountPerDose).toBe('3粒');

    // 4. 删除 vs 修改 -> 最新操作胜出；彻底清除 vs 活跃修改 -> 优先保留活跃修改
    const doc = (value: MedicineBundle): Doc => ({ kind: 'medicine', id: 'm', value });
    expect(reconcile(doc(bundle()), doc(newerDose), undefined)).toEqual(doc(newerDose));

    const olderDeleted = bundle();
    olderDeleted.meds[0]!.deleted = true;
    olderDeleted.meds[0]!.updatedAt = 10;
    const newerSkipped = bundle();
    newerSkipped.logs.push({ id: 'dose', medId: 'm', slot: 'noon', status: 'skipped', dueAt: 1, updatedAt: 50 });
    const keptActive = reconcile(doc(bundle()), doc(newerSkipped), doc(olderDeleted));
    expect(keptActive?.kind === 'medicine' && keptActive.value.meds[0]?.deleted).toBeFalsy();
    expect(keptActive?.kind === 'medicine' && keptActive.value.logs).toHaveLength(1);

    const newerDeleted = bundle();
    newerDeleted.meds[0]!.deleted = true;
    newerDeleted.meds[0]!.updatedAt = 999;
    const keptDeleted = reconcile(doc(bundle()), doc(newerSkipped), doc(newerDeleted));
    expect(keptDeleted?.kind === 'medicine' && keptDeleted.value.meds[0]?.deleted).toBe(true);
  });

  it('智能合并库存非增量修改、负库存钳位及非药品类配置（时段/照片/外观/服务商）', () => {
    // 1. 双端库存调整（含 set 操作）按最新操作时间收敛，不抛冲突
    const leftSet = bundle(15, 'op-set');
    leftSet.inventoryLogs[0]!.action = 'set';
    leftSet.inventoryLogs[0]!.timestamp = 500;
    leftSet.meds[0]!.updatedAt = 500;
    const rightAdd = bundle(20, 'op-add');
    rightAdd.inventoryLogs[0]!.timestamp = 200;
    rightAdd.meds[0]!.updatedAt = 200;
    const stockMerged = mergeBundle(bundle(), leftSet, rightAdd);
    expect(stockMerged.meds[0]?.inventory?.remaining).toBe(15);

    // 2. 双端分别扣减导致重放小于 0 时安全钳位为 0
    const leftDeduct = bundle(4, 'd1');
    leftDeduct.logs[0]!.id = 'dose-1';
    leftDeduct.inventoryLogs[0]!.delta = -6;
    leftDeduct.inventoryLogs[0]!.timestamp = 10;
    const rightDeduct = bundle(3, 'd2');
    rightDeduct.logs[0]!.id = 'dose-2';
    rightDeduct.inventoryLogs[0]!.delta = -7;
    rightDeduct.inventoryLogs[0]!.timestamp = 20;
    const clamped = mergeBundle(bundle(), leftDeduct, rightDeduct);
    expect(clamped.meds[0]?.inventory?.remaining).toBe(0);

    // 3. 提醒时段、外观、个人资料与服务商列表均自动智能合并
    const baseProviders: Doc = {
      kind: 'providers',
      id: 'ai',
      value: {
        activeId: 'p1',
        failover: true,
        providers: [{ id: 'p1', label: 'A', baseUrl: 'https://a.test/v1', model: 'm1', apiKey: '' }],
      },
    };
    const localProviders: Doc = {
      kind: 'providers',
      id: 'ai',
      value: {
        activeId: 'p1',
        failover: true,
        providers: [
          { id: 'p1', label: 'A', baseUrl: 'https://a.test/v1', model: 'm1', apiKey: '' },
          { id: 'p2', label: 'B', baseUrl: 'https://b.test/v1', model: 'm2', apiKey: '' },
        ],
      },
    };
    const remoteProviders: Doc = {
      kind: 'providers',
      id: 'ai',
      value: {
        activeId: 'p3',
        failover: false,
        providers: [
          { id: 'p1', label: 'A', baseUrl: 'https://a.test/v1', model: 'm1', apiKey: '' },
          { id: 'p3', label: 'C', baseUrl: 'https://c.test/v1', model: 'm3', apiKey: '' },
        ],
      },
    };
    const mergedProviders = reconcile(baseProviders, localProviders, remoteProviders, {
      localUpdatedAt: 100,
      remoteUpdatedAt: 200,
    });
    expect(mergedProviders?.kind).toBe('providers');
    if (mergedProviders?.kind === 'providers') {
      expect(mergedProviders.value.providers.map(p => p.id).sort()).toEqual(['p1', 'p2', 'p3']);
      expect(mergedProviders.value.activeId).toBe('p3');
      expect(mergedProviders.value.failover).toBe(false);
    }

    const mergedProfile = reconcile(
      { kind: 'profile', id: 'me', value: { name: '旧名', avatar: 'a1' } },
      { kind: 'profile', id: 'me', value: { name: '新名', avatar: 'a1' } },
      { kind: 'profile', id: 'me', value: { name: '旧名', avatar: 'a2' } },
      { localUpdatedAt: 100, remoteUpdatedAt: 200 },
    );
    expect(mergedProfile).toEqual({ kind: 'profile', id: 'me', value: { name: '新名', avatar: 'a2' } });
  });

  it('applies atomically and rejects stale writes after local edits', async () => {
    const doc: Doc = { kind: 'medicine', id: 'm', value: bundle() };
    await applyChanges([{ after: doc }]);
    const db = await openMedboxDatabase();
    await db.put('meds', { ...doc.value.meds[0]!, name: 'edited' });
    await expect(applyChanges([{ before: doc, after: { ...doc, value: bundle(9, 'a') } }])).rejects.toThrow('本机有新操作');
    expect(await db.count('inventoryLogs')).toBe(0);
    expect((await db.get('meds', 'm'))?.name).toBe('edited');
  });

  it('binds ciphertext to the account and object with unique nonces', async () => {
    const key = btoa('x'.repeat(32));
    const secret = await cipher({ key, id: 'alice' });
    const data = await secret.seal('med', bundle());
    expect(await secret.open('med', data)).toEqual(bundle());
    expect(await secret.seal('med', bundle())).not.toEqual(data);
    await expect(secret.open('backup', data)).rejects.toThrow();
    await expect((await cipher({ key, id: 'bob' })).open('med', data)).rejects.toThrow();
    const archive = Array.from({ length: 30 }, () => bundle());
    expect(await secret.open('backup', await secret.seal('backup', archive))).toEqual(archive);
  });

  it('requires a successful safety backup before restoring enabled categories', async () => {
    const data = new Map<string, string>();
    vi.stubGlobal('localStorage', { getItem: (k: string) => data.get(k) ?? null,
      setItem: (k: string, v: string) => data.set(k, v) });
    try {
      const user: Session = { id: 'restore', key: btoa('x'.repeat(32)), token: 'session', admin: false,
        username: 'alice', publicKey: '', privateKey: '' };
      vi.mocked(getSession).mockResolvedValue(user);
      const db = await openMedboxDatabase();
      await db.put('meds', { ...bundle().meds[0]!, name: 'new' });
      const options = optionsFor(user);
      const secret = await cipher(user);
      const archive = await secret.seal('backup', [
        { kind: 'medicine', id: 'm', value: bundle() },
        { kind: 'chats', id: 'chat', value: { id: 'chat' } },
      ]);
      let accept = false;
      vi.mocked(api).mockImplementation(async (path, body) => {
        if (path === '/sync/restore') return { data: archive };
        if (path !== '/sync/backup') throw new Error('unexpected request');
        if (!accept) throw new Error('full');
        const saved = await secret.open<Doc[]>('backup', (body as { data: string }).data);
        expect(saved.find(doc => doc.id === 'm')?.value).toMatchObject({ meds: [{ name: 'new' }] });
        return { id: 'safety' };
      });
      await expect(restore(user, options, 'old')).rejects.toThrow('full');
      expect((await db.get('meds', 'm'))?.name).toBe('new');
      accept = true;
      await restore(user, options, 'old');
      expect((await db.get('meds', 'm'))?.name).toBe('example');
      expect(await db.get('assistantMessages', 'chat')).toBeUndefined();
    } finally {
      vi.unstubAllGlobals();
    }
  });

  it('retries a lost acknowledgement, skips unchanged uploads, and isolates owners', async () => {
    const data = new Map<string, string>();
    vi.stubGlobal('localStorage', { getItem: (k: string) => data.get(k) ?? null,
      setItem: (k: string, v: string) => data.set(k, v) });
    try {
      const user: Session = { id: 'a', key: btoa('x'.repeat(32)), token: 'session', admin: false,
        username: 'alice', publicKey: '', privateKey: '' };
      vi.mocked(getSession).mockResolvedValue(user);
      const db = await openMedboxDatabase();
      await db.put('meds', bundle().meds[0]!);
      const options = optionsFor(user);
      let written: { id: string; data: string; rev: number } | undefined;
      let pushes = 0;
      let backups = 0;
      vi.mocked(api).mockImplementation(async (path, body) => {
        if (path === '/sync/pull') {
          const cursor = (body as { cursor: number }).cursor;
          return { items: written && !cursor ? [written] : [], cursor: written?.rev ?? 0, more: false };
        }
        if (path === '/sync/backup') return { id: String(++backups) };
        if (path === '/sync/list') return { items: [{ id: '1', time: Date.now() }] };
        if (path !== '/sync/push') throw new Error('unexpected request');
        written = { ...body as { id: string; data: string }, rev: ++pushes };
        throw new Error('lost response');
      });
      await expect(synchronize(user, options)).rejects.toThrow('lost response');
      expect(await synchronize(user, options)).toEqual([]);
      expect(await synchronize(user, options)).toEqual([]);
      expect(pushes).toBe(1);
      expect(written?.data).not.toContain('example');
      expect(await backup(user, options)).toBe(true);
      expect(await backup(user, options)).toBe(false);
      expect(backups).toBe(1);
      await expect(synchronize({ ...user, id: 'b' }, options)).rejects.toThrow('其他账号');
    } finally {
      vi.unstubAllGlobals();
    }
  });

  it('服务端返回并发冲突时自动拉取并智能重合并，无需用户手动重试', async () => {
    const data = new Map<string, string>();
    vi.stubGlobal('localStorage', {
      getItem: (k: string) => data.get(k) ?? null,
      setItem: (k: string, v: string) => data.set(k, v),
      removeItem: (k: string) => data.delete(k),
    });
    const db = await openMedboxDatabase();
    await db.clear('meds');
    await db.clear('rules');
    await db.clear('logs');
    await db.clear('inventoryLogs');
    await db.clear('scheduleRevisions');
    try {
      const user: Session = {
        id: 'retry-user',
        key: btoa('y'.repeat(32)),
        token: 'session-retry',
        admin: false,
        username: 'retry@example.test',
        publicKey: '',
        privateKey: '',
      };
      vi.mocked(getSession).mockResolvedValue(user);
      const localMed = bundle().meds[0]!;
      localMed.id = 'med-auto-retry';
      localMed.notes = '手机端补充备注';
      localMed.updatedAt = 200;
      await db.put('meds', localMed);

      const remoteBundle = bundle();
      remoteBundle.meds[0]!.id = 'med-auto-retry';
      remoteBundle.meds[0]!.amountPerDose = '2粒';
      remoteBundle.meds[0]!.updatedAt = 300;
      const secret = await cipher(user);

      let serverRecord: { id: string; data: string; rev: number } | undefined;
      let pushCalls = 0;
      let autoMergedTotal = 0;

      vi.mocked(api).mockImplementation(async (path, body) => {
        if (path === '/sync/pull') {
          const { cursor } = body as { cursor: number };
          const items = serverRecord && serverRecord.rev > cursor ? [serverRecord] : [];
          return { items, cursor: serverRecord?.rev ?? cursor, more: false };
        }
        if (path === '/sync/push') {
          pushCalls += 1;
          const payload = body as { id: string; rev: number; data: string };
          if (pushCalls === 1) {
            // 模拟另一台设备恰巧先一步推送成功，触发首次 push conflict
            serverRecord = {
              id: payload.id,
              rev: 1,
              data: await secret.seal(payload.id, {
                kind: 'medicine',
                doc: { kind: 'medicine', id: 'med-auto-retry', value: remoteBundle },
                updatedAt: 300,
              }),
            };
            return { conflict: true, rev: 0 };
          }
          expect(payload.rev).toBe(1);
          serverRecord = { id: payload.id, rev: 2, data: payload.data };
          return { conflict: false, rev: 2 };
        }
        throw new Error('unexpected path ' + path);
      });

      const conflicts = await synchronize(user, optionsFor(user), {
        onAutoMerged(count) {
          autoMergedTotal = count;
        },
      });
      expect(conflicts).toEqual([]);
      expect(pushCalls).toBe(2);
      expect(autoMergedTotal).toBe(1);

      const finalMed = await db.get('meds', 'med-auto-retry');
      expect(finalMed?.amountPerDose).toBe('2粒');
      expect(finalMed?.notes).toBe('手机端补充备注');
    } finally {
      await db.delete('meds', 'med-auto-retry');
      vi.unstubAllGlobals();
    }
  });

  it('拉取远端新版本时会正确物化 @remote 共同基准，防止双端不同字段改动相互覆盖', async () => {
    const data = new Map<string, string>();
    vi.stubGlobal('localStorage', {
      getItem: (k: string) => data.get(k) ?? null,
      setItem: (k: string, v: string) => data.set(k, v),
      removeItem: (k: string) => data.delete(k),
    });
    const db = await openMedboxDatabase();
    await db.clear('meds');
    try {
      const user: Session = {
        id: 'base-materialize-user',
        key: btoa('z'.repeat(32)),
        token: 'session-base',
        admin: false,
        username: 'base@example.test',
        publicKey: '',
        privateKey: '',
      };
      vi.mocked(getSession).mockResolvedValue(user);
      const secret = await cipher(user);
      const serverRecords = new Map<string, { id: string; data: string; rev: number }>();
      let revSeq = 0;

      vi.mocked(api).mockImplementation(async (path, body) => {
        if (path === '/sync/pull') {
          const { cursor } = body as { cursor: number };
          const items = [...serverRecords.values()].filter(r => r.rev > cursor).sort((a, b) => a.rev - b.rev);
          return { items, cursor: items.at(-1)?.rev ?? cursor, more: false };
        }
        if (path === '/sync/push') {
          const { id, rev, data: cipherData } = body as { id: string; rev: number; data: string };
          const current = serverRecords.get(id);
          if ((current?.rev ?? 0) !== rev) return { conflict: true, rev };
          const next = { id, data: cipherData, rev: ++revSeq };
          serverRecords.set(id, next);
          return { conflict: false, rev: next.rev };
        }
        throw new Error('unexpected path ' + path);
      });

      // 1. 首次同步建立共同基线（state.base 会存为 @remote）
      data.set('medbox_user_profile_name', '初始昵称');
      data.set('medbox_user_avatar_id', 'a1');
      await synchronize(user, optionsFor(user));
      const [profileRecord] = [...serverRecords.values()];
      expect(profileRecord).toBeDefined();

      // 2. 另一台设备把昵称改成了「远端新昵称」，写上 rev=2
      serverRecords.set(profileRecord!.id, {
        id: profileRecord!.id,
        rev: ++revSeq,
        data: await secret.seal(profileRecord!.id, {
          kind: 'profile',
          doc: { kind: 'profile', id: 'me', value: { name: '远端新昵称', avatar: 'a1' } },
          updatedAt: Date.now() + 1000,
        }),
      });

      // 3. 本机把头像改成了 'a2'（未动昵称）
      data.set('medbox_user_avatar_id', 'a2');

      // 4. 本机再次同步：必须保留远端新昵称 + 本机新头像，不能把远端昵称覆盖回初始昵称
      await synchronize(user, optionsFor(user));
      expect(data.get('medbox_user_profile_name')).toBe('远端新昵称');
      expect(data.get('medbox_user_avatar_id')).toBe('a2');
    } finally {
      vi.unstubAllGlobals();
    }
  });
});
