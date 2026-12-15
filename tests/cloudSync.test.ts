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

  it('stops competing dose changes and deletion versus editing', () => {
    const left = bundle();
    left.meds[0]!.amountPerDose = '2粒';
    const right = bundle();
    right.meds[0]!.amountPerDose = '3粒';
    expect(() => mergeBundle(bundle(), left, right)).toThrow(SyncConflict);
    const doc = (value: MedicineBundle): Doc => ({ kind: 'medicine', id: 'm', value });
    expect(() => reconcile(doc(bundle()), doc(left), undefined)).toThrow(SyncConflict);
    const deleted = bundle();
    deleted.meds[0]!.deleted = true;
    const skipped = bundle();
    skipped.logs.push({ id: 'dose', medId: 'm', slot: 'noon', status: 'skipped', dueAt: 1, updatedAt: 2 });
    expect(() => reconcile(doc(bundle()), doc(skipped), doc(deleted))).toThrow(SyncConflict);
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
});
