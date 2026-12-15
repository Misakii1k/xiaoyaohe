import { getSession, sharedKey } from './auth';
import { api } from './api';
import { listLogsByDay, listLogsByRange, listMeds, listScheduleRevisions } from '../db/local';
import {
  addLocalDays,
  findLogForOccurrence,
  getMedicationExpiryLocalDate,
  localDayBounds,
  projectScheduleDate,
  toLocalDate,
} from '../domain/medicationSchedule';
import { z } from 'zod';

export type Session = NonNullable<Awaited<ReturnType<typeof getSession>>>;
export type Member = {
  scope: string;
  family: string;
  name: string;
  owner: string;
  uid: string;
  username: string;
  publicKey: string;
  rights: number;
};
export type Post = {
  family: string;
  seq: number;
  sender: string;
  kind: 'share' | 'nudge' | 'taken' | 'reply';
  body: string;
  created: number;
};
export const cardSchema = z.object({
  meds: z.array(
    z.object({
      name: z.string(),
      dose: z.string(),
      stock: z.string(),
      low: z.boolean(),
      expiry: z.string(),
      items: z.array(
        z.object({
          id: z.string(),
          time: z.string(),
          due: z.number(),
          state: z.string(),
          slot: z.string().optional(),
          dose: z.string().optional(),
        }),
      ),
      history: z.array(z.object({ due: z.number(), state: z.enum(['taken', 'skipped']) })).optional(),
    }),
  ),
  day: z.string(),
});
export const messageSchema = z.object({ text: z.string().max(300), occurrence: z.string().optional() });
export type Card = z.infer<typeof cardSchema>;

export async function familyRequest<T>(me: Session, path: string, body: unknown = {}) {
  return api<T>('/family/' + path, body, me.token);
}

function raw(encoded: string) {
  return Uint8Array.from(atob(encoded.replaceAll('-', '+').replaceAll('_', '/')), (c) => c.charCodeAt(0));
}

async function secret(me: Session, member: Member) {
  const bytes = raw(await sharedKey(member.publicKey, me.privateKey));
  const material = await crypto.subtle.importKey('raw', bytes, 'HKDF', false, ['deriveKey']);
  const encoder = new TextEncoder();
  return crypto.subtle.deriveKey(
    {
      name: 'HKDF',
      hash: 'SHA-256',
      salt: encoder.encode(member.family),
      info: encoder.encode('medbox.family.v1'),
    },
    material,
    { name: 'AES-GCM', length: 256 },
    false,
    ['encrypt', 'decrypt'],
  );
}

function context(sender: string, recipient: string, kind: string) {
  return new TextEncoder().encode(JSON.stringify([sender, recipient, kind]));
}

export async function send(
  me: Session,
  peer: Member,
  kind: Post['kind'],
  payload: Card | z.infer<typeof messageSchema>,
) {
  const key = await secret(me, peer);
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const sealed = await crypto.subtle.encrypt(
    {
      name: 'AES-GCM',
      iv,
      additionalData: context(me.id, peer.uid, kind),
    },
    key,
    new TextEncoder().encode(JSON.stringify(payload)),
  );
  const packed = new Uint8Array(12 + sealed.byteLength);
  packed.set(iv);
  packed.set(new Uint8Array(sealed), 12);
  const body = btoa(Array.from(packed, (n) => String.fromCharCode(n)).join(''))
    .replaceAll('+', '-')
    .replaceAll('/', '_');
  await familyRequest(me, 'send', {
    family: peer.family,
    recipient: peer.uid,
    scope: peer.scope,
    kind,
    body,
  });
}

export async function decode(me: Session, peer: Member, post: Post): Promise<unknown> {
  const packed = raw(post.body);
  const plain = await crypto.subtle.decrypt(
    {
      name: 'AES-GCM',
      iv: packed.slice(0, 12),
      additionalData: context(peer.uid, me.id, post.kind),
    },
    await secret(me, peer),
    packed.slice(12),
  );
  return JSON.parse(new TextDecoder().decode(plain));
}

export async function currentDay() {
  const day = toLocalDate(new Date());
  const { start, end } = localDayBounds(day);
  const [meds, revisions, logs] = await Promise.all([
    listMeds(),
    listScheduleRevisions(),
    listLogsByDay(start, end),
  ]);
  const occurrences = projectScheduleDate(revisions, day).flatMap((p) =>
    p.occurrence ? [p.occurrence] : [],
  );
  return { meds: meds.filter((m) => !m.deleted), occurrences, logs, day };
}

export async function careReport(ids: string[], days: 1 | 7) {
  const today = toLocalDate(new Date());
  const first = addLocalDays(today, -days);
  const [logs, revisions] = await Promise.all([
    listLogsByRange(localDayBounds(first).start, localDayBounds(today).start - 1),
    listScheduleRevisions(),
  ]);
  let total = 0;
  let taken = 0;
  let skipped = 0;
  for (let index = 0; index < days; index++) {
    for (const { occurrence } of projectScheduleDate(revisions, addLocalDays(first, index))) {
      if (!occurrence || !ids.includes(occurrence.medId)) continue;
      total++;
      const status = findLogForOccurrence(occurrence, logs)?.status;
      if (status === 'taken') taken++;
      if (status === 'skipped') skipped++;
    }
  }
  const period = days === 1 ? '昨日' : '过去七天';
  return (
    period +
    '已分享药品共 ' +
    total +
    ' 次，已服 ' +
    taken +
    ' 次，跳过 ' +
    skipped +
    ' 次，未确认 ' +
    (total - taken - skipped) +
    ' 次'
  );
}

export async function snapshot(ids: string[], includeHistory = false): Promise<Card> {
  const { meds, occurrences, logs, day } = await currentDay();
  const history =
    includeHistory && ids.length
      ? await listLogsByRange(localDayBounds(addLocalDays(day, -7)).start, localDayBounds(day).start - 1)
      : undefined;
  return {
    day,
    meds: meds
      .filter((m) => ids.includes(m.id))
      .map((med) => {
        const inv = med.inventory;
        return {
          name: med.name,
          dose: med.amountPerDose,
          expiry: getMedicationExpiryLocalDate(med) ?? '',
          stock: inv ? String(inv.remaining) + inv.unit : '',
          low: Boolean(inv && inv.remaining <= (inv.lowThreshold ?? 0)),
          history: history?.flatMap((log) => {
            if (log.medId !== med.id || log.status === 'pending') return [];
            return [{ due: log.dueAt, state: log.status }];
          }),
          items: occurrences
            .filter((o) => o.medId === med.id)
            .map((o) => ({
              id: o.id,
              time: o.timeLocal,
              due: o.dueAt,
              slot: o.slot,
              dose: o.doseQuantity && o.doseUnit ? String(o.doseQuantity) + o.doseUnit : med.amountPerDose,
              state: findLogForOccurrence(o, logs)?.status ?? 'pending',
            })),
        };
      }),
  };
}

export function isQuiet(now: string, from: string, to: string) {
  if (from === to) return false;
  return from < to ? now >= from && now < to : now >= from || now < to;
}
