// 药盒照片：压缩存储 + 会话级 object URL 缓存。
// 照片只存本地 IndexedDB（photos 表），不参与云同步。
// 手机拍照原图常 3–8MB；若不先压小，保存/解码时容易把 WebView 内存打爆导致闪退。
// 旧版本可能已把大图写进库：读取时懒压缩回写，列表加载限并发，避免一进页就 OOM。
import {
  deletePhotosByMed,
  getPhotosByMed,
  putPhoto,
  uid,
} from '../db/local';
import type { PhotoBlob } from '../db/schema';
import { reportSilentFailure } from '../app/diagnostics';

/** 展示图最长边；手机屏幕看图够用，再大只增加内存压力 */
const MAX_EDGE = 720;
/** 目标体积上限（约 220KB） */
const TARGET_BYTES = 220_000;
/** 超过这个体积的旧图，读取时立刻再压一次 */
const RECOMPRESS_THRESHOLD = 280_000;
/** 列表页一次最多并行解码几张，防止 WebView 内存尖峰 */
const LIST_CONCURRENCY = 2;
const JPEG_QUALITIES = [0.72, 0.6, 0.48, 0.36] as const;

/** medId -> 最新照片的 object URL；同一张照片整个会话只创建一次 URL */
const urlCache = new Map<string, { at: number; url: string }>();

/** 取某药最新药盒照片的 object URL；没有照片时返回 null */
export async function getMedPhotoUrl(medId: string): Promise<string | null> {
  try {
    const photos = await getPhotosByMed(medId);
    if (photos.length === 0) return null;
    let latest = photos.reduce((a, b) => (b.at > a.at ? b : a));

    // 旧版大图：读到就懒压缩回写，下次列表不再扛几 MB
    if (latest.blob.size > RECOMPRESS_THRESHOLD) {
      try {
        const compressed = await compressBoxPhoto(latest.blob);
        if (compressed.size > 0 && compressed.size < latest.blob.size) {
          const next: PhotoBlob = { id: uid(), medId, blob: compressed, at: Date.now() };
          await writeReplacementPhoto(medId, next);
          latest = next;
        }
      } catch (error) {
        reportSilentFailure('photo.recompress', error);
        /* 压不动就尽量用原图展示；单张失败不拖垮整页 */
      }
    }

    const cached = urlCache.get(medId);
    if (cached && cached.at === latest.at) return cached.url;
    if (cached) URL.revokeObjectURL(cached.url);
    const url = URL.createObjectURL(latest.blob);
    urlCache.set(medId, { at: latest.at, url });
    return url;
  } catch (error) {
    reportSilentFailure('photo.read', error);
    return null;
  }
}

/** 批量取多个药的照片 URL，列表页/今日页一次拿全（限并发） */
export async function getMedPhotoUrls(medIds: readonly string[]): Promise<Map<string, string>> {
  const out = new Map<string, string>();
  const ids = [...new Set(medIds.filter(Boolean))];
  for (let i = 0; i < ids.length; i += LIST_CONCURRENCY) {
    const batch = ids.slice(i, i + LIST_CONCURRENCY);
    await Promise.all(
      batch.map(async (id) => {
        try {
          const url = await getMedPhotoUrl(id);
          if (url) out.set(id, url);
        } catch {
          /* 单张失败不影响整页 */
        }
      }),
    );
  }
  return out;
}

/** 取某药最新药盒照片的 Blob（AI 精修等需要原始数据的场景）；没有照片返回 null */
export async function getLatestMedPhotoBlob(medId: string): Promise<Blob | null> {
  try {
    const photos = await getPhotosByMed(medId);
    if (photos.length === 0) return null;
    const latest = photos.reduce((a, b) => (b.at > a.at ? b : a));
    if (latest.blob.size > RECOMPRESS_THRESHOLD) {
      try {
        return await compressBoxPhoto(latest.blob);
      } catch {
        return latest.blob;
      }
    }
    return latest.blob;
  } catch {
    return null;
  }
}

export interface SaveMedPhotoOptions {
  kind?: 'original' | 'ai_packshot';
  originalBlob?: Blob;
}

/**
 * 保存药盒照片（压缩后入库，并只保留最新一张）。
 * 覆盖旧图时清掉同药历史记录和会话 URL 缓存，避免库和内存无限涨。
 * 支持传入 kind 标明是否为 AI 展台大图，并附带 originalBlob 保留原图底片。
 */
export async function saveMedPhoto(
  medId: string,
  blob: Blob,
  options?: SaveMedPhotoOptions,
): Promise<void> {
  const compressed = await compressBoxPhoto(blob);
  let originalCompressed: Blob | undefined = undefined;
  if (options?.originalBlob) {
    try {
      originalCompressed = await compressBoxPhoto(options.originalBlob);
    } catch {
      originalCompressed = options.originalBlob;
    }
  }

  await writeReplacementPhoto(medId, {
    id: uid(),
    medId,
    blob: compressed,
    at: Date.now(),
    kind: options?.kind,
    originalBlob: originalCompressed,
  });
}

/** 获取某药的照片完整记录（包含 kind 和 originalBlob） */
export async function getMedPhotoRecord(medId: string): Promise<PhotoBlob | null> {
  try {
    const photos = await getPhotosByMed(medId);
    if (photos.length === 0) return null;
    return photos.reduce((a, b) => (b.at > a.at ? b : a));
  } catch {
    return null;
  }
}

/** 取某药保留的原图底片 Blob（若存在） */
export async function getMedOriginalPhotoBlob(medId: string): Promise<Blob | null> {
  const record = await getMedPhotoRecord(medId);
  return record?.originalBlob ?? null;
}

/** 将当前展示的 AI 展台大图回退恢复为原始拍摄照片 */
export async function restoreOriginalMedPhoto(medId: string): Promise<boolean> {
  const record = await getMedPhotoRecord(medId);
  if (!record || !record.originalBlob) return false;
  await writeReplacementPhoto(medId, {
    id: uid(),
    medId,
    blob: record.originalBlob,
    at: Date.now(),
    kind: 'original',
    // 恢复为原图后，若用户想再次切回大图可重新生成，或保留 current blob
  });
  return true;
}

/** 拍照/选图后立刻压一版再挂到页面上，避免会话里一直挂着几 MB 原图 */
export async function prepareBoxPhoto(blob: Blob): Promise<Blob> {
  return compressBoxPhoto(blob);
}

/**
 * 启动或进入药品相关页时调用：把库里偏大的药盒照批量压小。
 * 失败静默，绝不抛到 UI。
 */
export async function migrateOversizedMedPhotos(limit = 12): Promise<number> {
  try {
    const { listMeds } = await import('../db/local');
    const meds = await listMeds();
    let fixed = 0;
    for (const med of meds.slice(0, 80)) {
      if (fixed >= limit) break;
      try {
        const photos = await getPhotosByMed(med.id);
        if (photos.length === 0) continue;
        const latest = photos.reduce((a, b) => (b.at > a.at ? b : a));
        if (latest.blob.size <= RECOMPRESS_THRESHOLD) continue;
        const compressed = await compressBoxPhoto(latest.blob);
        if (compressed.size > 0 && compressed.size < latest.blob.size) {
          await writeReplacementPhoto(med.id, {
            id: uid(),
            medId: med.id,
            blob: compressed,
            at: Date.now(),
          });
          fixed += 1;
        }
      } catch (error) {
        reportSilentFailure('photo.migration-item', error);
        /* 单药失败继续 */
      }
    }
    return fixed;
  } catch (error) {
    reportSilentFailure('photo.migration', error);
    return 0;
  }
}

/**
 * 压缩到指定最长边（默认 720px）的 JPEG；多档质量；解码失败时尽量别把超大原图再交回去。
 * AI 高清出图可以传更大的 maxEdge，让药盒文字保留更多细节。
 */
export async function compressBoxPhoto(
  blob: Blob,
  options: { maxEdge?: number; targetBytes?: number } = {},
): Promise<Blob> {
  const maxEdge = options.maxEdge && options.maxEdge > 0 ? options.maxEdge : MAX_EDGE;
  const targetBytes = options.targetBytes && options.targetBytes > 0 ? options.targetBytes : TARGET_BYTES;
  if (blob.size > 0 && blob.size <= targetBytes && blob.type === 'image/jpeg') {
    try {
      // 这里要判断的是「原图长边是否已经够小」，所以必须按原始尺寸解码，
      // 不能用会缩边的 decodeImage（那样 width 恒为 maxEdge，判断失去意义）。
      // 本分支已限定体积不超过 targetBytes，全尺寸解码的内存开销可控。
      const probe = await createImageBitmap(blob);
      const longEdge = Math.max(probe.width, probe.height);
      probe.close();
      if (longEdge <= maxEdge) return blob;
    } catch {
      /* 下面走完整压缩 */
    }
  }

  try {
    const bitmap = await decodeImage(blob, maxEdge);
    try {
      const scale = Math.min(1, maxEdge / Math.max(bitmap.width, bitmap.height));
      const width = Math.max(1, Math.round(bitmap.width * scale));
      const height = Math.max(1, Math.round(bitmap.height * scale));
      const canvas = document.createElement('canvas');
      canvas.width = width;
      canvas.height = height;
      const ctx = canvas.getContext('2d', { alpha: false });
      if (!ctx) return preferSmaller(blob, null);
      ctx.drawImage(bitmap, 0, 0, width, height);

      let best: Blob | null = null;
      for (const quality of JPEG_QUALITIES) {
        const out = await canvasToJpeg(canvas, quality);
        if (!out || out.size === 0) continue;
        best = out;
        if (out.size <= targetBytes) break;
      }
      // 画布结果必须明显更小，或原图已经过大
      if (best && best.size > 0 && (best.size < blob.size || blob.size > targetBytes)) {
        return best;
      }
      return preferSmaller(blob, best);
    } finally {
      bitmap.close();
    }
  } catch {
    // 解码失败时：超大原图再交出去会在下一页 OOM，宁可丢图
    if (blob.size > RECOMPRESS_THRESHOLD) {
      throw new Error('照片太大且无法压缩，请重拍一张近一点的');
    }
    return blob;
  }
}

function preferSmaller(original: Blob, candidate: Blob | null): Blob {
  if (candidate && candidate.size > 0 && candidate.size < original.size) return candidate;
  if (original.size > RECOMPRESS_THRESHOLD && candidate && candidate.size > 0) return candidate;
  return original;
}

/**
 * 用一张新图整体替换某药的照片记录（本应用只保留最新一张）。
 * 顺序固定为「先删旧 → 再失效缓存 → 最后写新」，避免中途失败时
 * 缓存里还挂着已被删掉的 Blob 的 object URL。
 */
async function writeReplacementPhoto(medId: string, next: PhotoBlob): Promise<void> {
  await deletePhotosByMed(medId);
  invalidateMedPhotoCache(medId);
  await putPhoto(next);
}

function invalidateMedPhotoCache(medId: string): void {
  const cached = urlCache.get(medId);
  if (cached) {
    URL.revokeObjectURL(cached.url);
    urlCache.delete(medId);
  }
}

async function decodeImage(blob: Blob, maxEdge = MAX_EDGE): Promise<ImageBitmap> {
  // 优先让浏览器在解码时就缩边，显著降低峰值内存。
  //
  // 只能给出 resizeWidth 一个维度：规范规定另一个维度会按原图宽高比自动推导。
  // 若两个维度都写死 maxEdge，任何非正方形照片都会被拉伸成正方形。
  // 竖图这里会得到「宽 maxEdge、高 > maxEdge」的中间结果，长边由下游 compressBoxPhoto
  // 的等比缩放收敛到 maxEdge，比例始终保持正确。
  try {
    return await createImageBitmap(blob, {
      resizeWidth: maxEdge,
      resizeQuality: 'low',
    } as ImageBitmapOptions);
  } catch {
    return createImageBitmap(blob);
  }
}

function canvasToJpeg(canvas: HTMLCanvasElement, quality: number): Promise<Blob | null> {
  return new Promise((resolve) => {
    try {
      canvas.toBlob((blob) => resolve(blob), 'image/jpeg', quality);
    } catch {
      resolve(null);
    }
  });
}
