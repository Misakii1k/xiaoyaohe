/**
 * 药片视觉清点算法 3.0（纯前端，零依赖）
 *
 * 与旧版「全局亮度阈值 + 固定间距寻峰」相比，3.0 做了四件事：
 * 1. 用分块中值 + 网格中值估计背景色场，抵消台面渐变、阴影、暖光/冷光偏色，不再依赖整图亮度均值；
 * 2. 以「与局部背景的感知色距」作为前景分数，白药片、深色药片、彩色药片都能分开；
 *    药片内部高光/刻痕形成的小孔用 3×3 闭运算封住，细环则按一粒计；
 * 3. 连通域 + 距离变换 + 平台峰值合并 + 鞍点校验：一片药只出一个中心点，
 *    长条形药片不会被拆成两粒，相邻/轻微重叠的药片又不会被并成一粒；
 * 4. 以药片半径自适应所有阈值（面积、峰距、间距），不再写死 8.5px，
 *    因此远近、大小不同的照片都稳定。
 */

import type {
  PillAppearanceCluster,
  PillGridConfig,
  PillGridCorner,
  PillPoint,
  PillROI,
} from './pillEngine';

export type {
  PillPoint,
  PillAppearanceCluster,
  PillGridConfig,
  PillGridCorner,
  PillROI,
};

export interface PillDetectOptions {
  /** 手动敏感度偏移（-50 ~ 50，默认 0；正值更敏感，会多检出弱对比药片） */
  sensitivityOffset?: number;
  /** 兼容旧参数：最小中心间距（像素）。不传时按药片半径自适应。 */
  minSpacing?: number;
  /** 可选局部裁剪区域（整图坐标），仅统计该框内并返回整图坐标。 */
  roi?: PillROI;
}

export interface PillDetectionResult {
  points: PillPoint[];
  elapsedMs: number;
  detectedThresh: number;
  pillRadius: number;
  componentCount: number;
}

interface Component {
  id: number;
  area: number;
  minX: number;
  minY: number;
  maxX: number;
  maxY: number;
  sumX: number;
  sumY: number;
  maxDist: number;
}

interface Peak {
  x: number;
  y: number;
  d: number;
}

const SQRT2 = Math.SQRT2;
const INF = 1e6;
const SCORE_MAX = 255;

function clockNow(): number {
  return typeof performance !== 'undefined' && typeof performance.now === 'function'
    ? performance.now()
    : Date.now();
}

function clamp(value: number, min: number, max: number): number {
  return value < min ? min : value > max ? max : value;
}

function medianOf(values: number[]): number {
  if (values.length === 0) return 0;
  const sorted = [...values].sort((a, b) => a - b);
  const mid = sorted.length >> 1;
  return sorted.length % 2 === 0 ? (sorted[mid - 1]! + sorted[mid]!) / 2 : sorted[mid]!;
}

const SRGB_LINEAR_LUT = (() => {
  const lut = new Float32Array(256);
  for (let i = 0; i < 256; i += 1) {
    const s = i / 255;
    lut[i] = s <= 0.04045 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
  }
  return lut;
})();

function fLab(t: number): number {
  return t > 0.008856 ? Math.cbrt(t) : 7.787 * t + 16 / 116;
}

/** Convert sRGB [0..255] into CIE L*a*b* (D65). */
export function rgbToLab(r: number, g: number, b: number): [number, number, number] {
  const ri = SRGB_LINEAR_LUT[clamp(Math.round(r), 0, 255)]!;
  const gi = SRGB_LINEAR_LUT[clamp(Math.round(g), 0, 255)]!;
  const bi = SRGB_LINEAR_LUT[clamp(Math.round(b), 0, 255)]!;

  const x = (ri * 0.4124 + gi * 0.3576 + bi * 0.1805) / 0.95047;
  const y = ri * 0.2126 + gi * 0.7152 + bi * 0.0722;
  const z = (ri * 0.0193 + gi * 0.1192 + bi * 0.9505) / 1.08883;

  const fx = fLab(x);
  const fy = fLab(y);
  const fz = fLab(z);

  return [116 * fy - 16, 500 * (fx - fy), 200 * (fy - fz)];
}

/** Euclidean CIE76 Delta-E between two Lab vectors. */
export function labDistance(a: readonly [number, number, number], b: readonly [number, number, number]): number {
  const dl = a[0] - b[0];
  const da = a[1] - b[1];
  const db = a[2] - b[2];
  return Math.sqrt(dl * dl + da * da + db * db);
}

interface CroppedRegion {
  imgData: ImageData;
  offsetX: number;
  offsetY: number;
}

function cropImageDataRegion(imgData: ImageData, roi?: PillROI): CroppedRegion {
  if (!roi) return { imgData, offsetX: 0, offsetY: 0 };
  const x0 = clamp(Math.floor(roi.x), 0, imgData.width);
  const y0 = clamp(Math.floor(roi.y), 0, imgData.height);
  const x1 = clamp(Math.ceil(roi.x + roi.width), x0, imgData.width);
  const y1 = clamp(Math.ceil(roi.y + roi.height), y0, imgData.height);
  const cw = x1 - x0;
  const ch = y1 - y0;
  if (cw < 8 || ch < 8 || (x0 === 0 && y0 === 0 && cw === imgData.width && ch === imgData.height)) {
    return { imgData, offsetX: 0, offsetY: 0 };
  }
  const out = new Uint8ClampedArray(cw * ch * 4);
  const src = imgData.data;
  for (let y = 0; y < ch; y += 1) {
    const srcStart = ((y0 + y) * imgData.width + x0) * 4;
    out.set(src.subarray(srcStart, srcStart + cw * 4), y * cw * 4);
  }
  return {
    imgData: { width: cw, height: ch, data: out, colorSpace: imgData.colorSpace } as ImageData,
    offsetX: x0,
    offsetY: y0,
  };
}

function extractPillPointsFromMask(
  mask: Uint8Array,
  w: number,
  h: number,
  options: {
    minSpacing?: number;
    overrideRadius?: number;
    maxComponentArea?: number;
    edgeGrad?: Float32Array;
  } = {},
): { points: PillPoint[]; pillRadius: number; componentCount: number } {
  closePinholes(mask, w, h);

  const { labels, components } = labelComponents(mask, w, h);
  if (components.length === 0) {
    return { points: [], pillRadius: 0, componentCount: 0 };
  }

  const dist = chamferDistance(mask, w, h);
  for (const component of components) {
    let maxDist = 0;
    for (let y = component.minY; y <= component.maxY; y += 1) {
      const row = y * w;
      for (let x = component.minX; x <= component.maxX; x += 1) {
        const idx = row + x;
        if (labels[idx] !== component.id) continue;
        const d = dist[idx]!;
        if (d > maxDist) maxDist = d;
      }
    }
    component.maxDist = Math.min(maxDist, INF);
  }

  const holes = analyzeEnclosedHoles(mask, labels, w, h);

  const pillRadius = options.overrideRadius && options.overrideRadius > 0
    ? options.overrideRadius
    : estimatePillRadius(components, w, h);
  const minArea = Math.max(7, Math.PI * pillRadius * pillRadius * 0.18);
  const minPeakDist = Math.max(1.3, pillRadius * 0.35);
  const maxPeakSpacing = Math.max(2.6, pillRadius * 2.3);
  const minCenterSpacing = options.minSpacing && options.minSpacing > 0
    ? Math.max(2, options.minSpacing)
    : Math.max(3, pillRadius * 1.28);
  const minCatchmentArea = Math.max(4, Math.PI * pillRadius * pillRadius * 0.2);

  const rawPoints: Array<{ x: number; y: number }> = [];

  for (const component of components) {
    if (component.area < minArea) continue;
    if (options.maxComponentArea && component.area > options.maxComponentArea) continue;
    if (component.maxDist < Math.max(1.25, pillRadius * 0.42)) continue;

    // 药片内部高光/刻痕形成的「细环」：按一粒计，中心取环+孔洞的合并质心。
    const hole = holes.get(component.id);
    if (
      hole
      && hole.area > 0
      && hole.area <= (component.area + hole.area) * 0.72
      && isThinRing(dist, labels, component, w)
    ) {
      const totalArea = component.area + hole.area;
      rawPoints.push({
        x: (component.sumX + hole.sumX) / totalArea,
        y: (component.sumY + hole.sumY) / totalArea,
      });
      continue;
    }

    const singlePillArea = Math.PI * pillRadius * pillRadius;
    let peaks: Peak[];
    // 密集大药堆（多粒药片紧密挨在一起连成一大块）：先沿内部高梯度缝隙轻雕边界再做距离变换寻峰，
    // 防止大片药堆内部距离场连成平顶而坍缩为少量点；两粒相碰与单颗长胶囊不受影响。
    if (
      options.edgeGrad
      && component.area > singlePillArea * 3.0
      && component.maxDist > pillRadius * 1.55
    ) {
      peaks = findDenseClusterPeaks(
        mask,
        labels,
        dist,
        options.edgeGrad,
        w,
        component,
        pillRadius,
        maxPeakSpacing,
        minPeakDist,
      );
    } else {
      peaks = findComponentPeaks(
        labels,
        dist,
        w,
        component,
        Math.max(2, pillRadius * 1.05),
        maxPeakSpacing,
        minPeakDist,
      );
    }

    if (peaks.length === 0) {
      rawPoints.push({
        x: component.sumX / component.area,
        y: component.sumY / component.area,
      });
      continue;
    }

    // 每个峰分配其最近的前景像素，用簇质心作为药片中心（比单个峰点更稳）。
    const clusters = peaks.map(() => ({ area: 0, sumX: 0, sumY: 0 }));
    for (let y = component.minY; y <= component.maxY; y += 1) {
      const row = y * w;
      for (let x = component.minX; x <= component.maxX; x += 1) {
        const idx = row + x;
        if (labels[idx] !== component.id) continue;
        let best = 0;
        let bestDist = Infinity;
        for (let k = 0; k < peaks.length; k += 1) {
          const dx = peaks[k]!.x - x;
          const dy = peaks[k]!.y - y;
          const d2 = dx * dx + dy * dy;
          if (d2 < bestDist) {
            bestDist = d2;
            best = k;
          }
        }
        const cluster = clusters[best]!;
        cluster.area += 1;
        cluster.sumX += x;
        cluster.sumY += y;
      }
    }

    let accepted = clusters.filter((cluster) => cluster.area >= minCatchmentArea);
    if (accepted.length === 0) {
      // 细小边缘残留：退回整块连通域质心，只算一粒。
      rawPoints.push({
        x: component.sumX / component.area,
        y: component.sumY / component.area,
      });
      continue;
    }

    // 面积上限防御：任何连通域最多按「半粒面积」推算数量，杜绝噪点裂峰导致的离谱多算。
    const hardCap = Math.max(1, Math.ceil(component.area / (Math.PI * pillRadius * pillRadius * 0.45)));
    if (accepted.length > hardCap) {
      accepted = [...accepted].sort((a, b) => b.area - a.area).slice(0, hardCap);
    }

    for (const cluster of accepted) {
      rawPoints.push({
        x: cluster.sumX / cluster.area,
        y: cluster.sumY / cluster.area,
      });
    }
  }

  // 全局最小间距合并：同一次清点里不允许出现两个中心几乎重合的「药片」。
  rawPoints.sort((a, b) => a.y - b.y || a.x - b.x);
  const merged: Array<{ x: number; y: number }> = [];
  for (const point of rawPoints) {
    const duplicate = merged.some(
      (kept) => Math.hypot(kept.x - point.x, kept.y - point.y) < minCenterSpacing,
    );
    if (!duplicate) merged.push(point);
  }

  const points: PillPoint[] = merged.map((point, index) => ({
    x: Math.round(point.x),
    y: Math.round(point.y),
    id: index + 1,
    isManual: false,
  }));

  return { points, pillRadius, componentCount: components.length };
}

/**
 * 从 ImageData 中检测药片中心坐标。
 */
export function detectPillsFromImageData(
  imgData: ImageData,
  options: PillDetectOptions = {},
): PillDetectionResult {
  const started = clockNow();
  const cropped = cropImageDataRegion(imgData, options.roi);
  const target = cropped.imgData;
  const w = target.width;
  const h = target.height;
  const data = target.data;
  const total = w * h;
  const empty: PillDetectionResult = {
    points: [],
    elapsedMs: 0,
    detectedThresh: 0,
    pillRadius: 0,
    componentCount: 0,
  };
  if (w < 8 || h < 8 || total <= 0) return empty;

  const field = estimateBackgroundField(data, w, h);
  const { score, signedDl, shadowDark, edgeGrad } = analyzeForeground(data, w, h, field);
  const histogram = buildCappedOtsuHistogram(score, shadowDark, w, h, 85);
  const otsu = otsuThreshold(histogram, histogramTotal(histogram));
  let threshold = clamp(Math.max(otsu * 0.65, 24), 24, 120);
  const userOffset = clamp(options.sensitivityOffset ?? 0, -50, 50);
  threshold = clamp(threshold - userOffset * 0.45, 12, 150);

  // 阈值自校准：背景被误判成前景（或药片几乎全被漏掉）时，往回收一档；
  // 上限放宽至 0.72，避免 60~150 粒密集药堆铺满画面一半以上时被强行拉高阈值抹掉。
  let mask = buildMask(score, w, h, threshold);
  for (let attempt = 0; attempt < 2; attempt += 1) {
    const coverage = countForeground(mask);
    if (coverage > 0.72) {
      threshold = clamp(threshold * 1.35, 14, 170);
      mask = buildMask(score, w, h, threshold);
      continue;
    }
    if (coverage < 0.0012 && threshold > 26) {
      threshold = clamp(threshold * 0.85, 24, 170);
      mask = buildMask(score, w, h, threshold);
      continue;
    }
    break;
  }

  pruneShadowsEdgesAndGlare(mask, score, signedDl, shadowDark, edgeGrad, w, h);

  let extracted = extractPillPointsFromMask(mask, w, h, {
    minSpacing: options.minSpacing,
    edgeGrad,
  });

  // 全白/浅色药片放在白色或浅灰台面时，首轮阈值 24 可能漏掉全部药片；
  // 在首轮 0 检出时启动紧凑高亮白片专检（严格要求比台面更亮 + 紧凑圆形/椭圆 + 实体边缘，杜绝木纹与反光误检）。
  if (extracted.points.length === 0 && userOffset >= -10) {
    const whiteRecovered = recoverStandaloneLowContrastWhitePills(
      score,
      signedDl,
      shadowDark,
      edgeGrad,
      w,
      h,
      otsu,
      options.minSpacing,
    );
    if (whiteRecovered.points.length > 0) {
      extracted = whiteRecovered;
    }
  }

  const recovered = recoverLowContrastPills(
    score, signedDl, shadowDark, edgeGrad, w, h, threshold, extracted.pillRadius, extracted.points, options.minSpacing,
  );
  const points = [...extracted.points, ...recovered]
    .sort((a, b) => a.y - b.y || a.x - b.x)
    .map((point, index) => ({
      x: Math.round(point.x) + cropped.offsetX,
      y: Math.round(point.y) + cropped.offsetY,
      id: index + 1,
      isManual: false,
    }));

  return {
    points,
    elapsedMs: clockNow() - started,
    detectedThresh: threshold,
    pillRadius: extracted.pillRadius,
    componentCount: extracted.componentCount,
  };
}

/* ------------------------------------------------------------------ */
/* 背景色场：分块逐通道中值，抗药片遮挡与光照渐变                        */
/* ------------------------------------------------------------------ */

interface BackgroundField {
  cell: number;
  gw: number;
  gh: number;
  r: Float32Array;
  g: Float32Array;
  b: Float32Array;
}

function estimateBackgroundField(
  data: Uint8ClampedArray,
  w: number,
  h: number,
): BackgroundField {
  const cell = clamp(Math.round(Math.min(w, h) / 10), 12, 64);
  const gw = Math.ceil(w / cell);
  const gh = Math.ceil(h / cell);
  const count = gw * gh;
  const fieldR = new Float32Array(count);
  const fieldG = new Float32Array(count);
  const fieldB = new Float32Array(count);
  const valid = new Uint8Array(count);

  const step = cell >= 30 ? 3 : 2;
  const maxSamples = Math.ceil(cell / step + 1) * Math.ceil(cell / step + 1);
  const scratchR = new Float32Array(maxSamples);
  const scratchG = new Float32Array(maxSamples);
  const scratchB = new Float32Array(maxSamples);

  for (let gy = 0; gy < gh; gy += 1) {
    const y0 = gy * cell;
    const y1 = Math.min(h, y0 + cell);
    for (let gx = 0; gx < gw; gx += 1) {
      const x0 = gx * cell;
      const x1 = Math.min(w, x0 + cell);
      let samples = 0;
      for (let y = y0; y < y1; y += step) {
        const row = y * w;
        for (let x = x0; x < x1; x += step) {
          if (samples >= maxSamples) break;
          const idx = (row + x) * 4;
          scratchR[samples] = data[idx]!;
          scratchG[samples] = data[idx + 1]!;
          scratchB[samples] = data[idx + 2]!;
          samples += 1;
        }
      }
      const cellIndex = gy * gw + gx;
      if (samples < 5) continue;
      scratchR.subarray(0, samples).sort();
      scratchG.subarray(0, samples).sort();
      scratchB.subarray(0, samples).sort();
      const mid = samples >> 1;
      fieldR[cellIndex] = scratchR[mid]!;
      fieldG[cellIndex] = scratchG[mid]!;
      fieldB[cellIndex] = scratchB[mid]!;
      valid[cellIndex] = 1;
    }
  }

  // 无效块用最近的有效块颜色扩散补齐。
  const queue = new Int32Array(count);
  let head = 0;
  let tail = 0;
  for (let i = 0; i < count; i += 1) {
    if (valid[i]) queue[tail++] = i;
  }
  if (tail === 0) {
    let r = 0;
    let g = 0;
    let b = 0;
    let n = 0;
    for (let i = 0; i < data.length; i += 16) {
      r += data[i]!;
      g += data[i + 1]!;
      b += data[i + 2]!;
      n += 1;
    }
    r /= Math.max(1, n);
    g /= Math.max(1, n);
    b /= Math.max(1, n);
    fieldR.fill(r);
    fieldG.fill(g);
    fieldB.fill(b);
    valid.fill(1);
  } else {
    while (head < tail) {
      const index = queue[head++]!;
      const gx = index % gw;
      const gy = (index - gx) / gw;
      const neighbors = [
        gy > 0 ? index - gw : -1,
        gy < gh - 1 ? index + gw : -1,
        gx > 0 ? index - 1 : -1,
        gx < gw - 1 ? index + 1 : -1,
      ];
      for (const neighbor of neighbors) {
        if (neighbor < 0 || valid[neighbor]) continue;
        fieldR[neighbor] = fieldR[index]!;
        fieldG[neighbor] = fieldG[index]!;
        fieldB[neighbor] = fieldB[index]!;
        valid[neighbor] = 1;
        queue[tail++] = neighbor;
      }
    }
  }

  // 检测画面外圈是否属于相对均匀的台面（非强烈渐变/暗角）：
  // 当大量药片（如 50~150 粒）堆满中央区域超过 5×5 窗口一半时，排除偏离外圈台面色的中央药堆格，
  // 防止中值滤波把整堆药片当成“背景”导致药堆消失。
  const borderR: number[] = [];
  const borderG: number[] = [];
  const borderB: number[] = [];
  const borderLuma: number[] = [];
  for (let gy = 0; gy < gh; gy += 1) {
    for (let gx = 0; gx < gw; gx += 1) {
      if (gx > 0 && gx < gw - 1 && gy > 0 && gy < gh - 1) continue;
      const idx = gy * gw + gx;
      const r = fieldR[idx]!;
      const g = fieldG[idx]!;
      const b = fieldB[idx]!;
      borderR.push(r);
      borderG.push(g);
      borderB.push(b);
      borderLuma.push(0.299 * r + 0.587 * g + 0.114 * b);
    }
  }
  const borderLumaSpread = borderLuma.length >= 6
    ? percentile(borderLuma, 0.85) - percentile(borderLuma, 0.15)
    : 999;
  const uniformBorderTable = borderLumaSpread < 28;
  const tableR = medianOf(borderR);
  const tableG = medianOf(borderG);
  const tableB = medianOf(borderB);
  const cleanCell = new Uint8Array(count);
  cleanCell.fill(1);
  if (uniformBorderTable) {
    for (let gy = 1; gy < gh - 1; gy += 1) {
      for (let gx = 1; gx < gw - 1; gx += 1) {
        const idx = gy * gw + gx;
        const dr = fieldR[idx]! - tableR;
        const dg = fieldG[idx]! - tableG;
        const db = fieldB[idx]! - tableB;
        if (Math.sqrt(0.3 * dr * dr + 0.59 * dg * dg + 0.11 * db * db) > 26) {
          cleanCell[idx] = 0;
        }
      }
    }
  }

  // 5×5 网格中值：把「整块落在药片/药堆里」的块值替换成周围台面颜色，
  // 同时保留光照与阴影的缓慢变化。
  const filteredR = new Float32Array(count);
  const filteredG = new Float32Array(count);
  const filteredB = new Float32Array(count);
  const windowSize = 25;
  const windowR = new Float32Array(windowSize);
  const windowG = new Float32Array(windowSize);
  const windowB = new Float32Array(windowSize);
  for (let gy = 0; gy < gh; gy += 1) {
    for (let gx = 0; gx < gw; gx += 1) {
      let n = 0;
      for (let dy = -2; dy <= 2; dy += 1) {
        const ny = clamp(gy + dy, 0, gh - 1);
        for (let dx = -2; dx <= 2; dx += 1) {
          const nx = clamp(gx + dx, 0, gw - 1);
          const index = ny * gw + nx;
          if (!cleanCell[index]) continue;
          windowR[n] = fieldR[index]!;
          windowG[n] = fieldG[index]!;
          windowB[n] = fieldB[index]!;
          n += 1;
        }
      }
      const index = gy * gw + gx;
      if (n === 0) {
        filteredR[index] = tableR;
        filteredG[index] = tableG;
        filteredB[index] = tableB;
      } else {
        windowR.subarray(0, n).sort();
        windowG.subarray(0, n).sort();
        windowB.subarray(0, n).sort();
        const mid = n >> 1;
        filteredR[index] = windowR[mid]!;
        filteredG[index] = windowG[mid]!;
        filteredB[index] = windowB[mid]!;
      }
    }
  }

  return { cell, gw, gh, r: filteredR, g: filteredG, b: filteredB };
}

/** 逐像素分析：与局部背景感知色距 + 相对亮度差 + 无色差暗阴影标记 + 空间梯度。 */
function analyzeForeground(
  data: Uint8ClampedArray,
  w: number,
  h: number,
  field: BackgroundField,
): { score: Float32Array; signedDl: Float32Array; shadowDark: Uint8Array; edgeGrad: Float32Array } {
  const total = w * h;
  const score = new Float32Array(total);
  const signedDl = new Float32Array(total);
  const shadowDark = new Uint8Array(total);
  const edgeGrad = new Float32Array(total);
  const { cell, gw, gh, r: fieldR, g: fieldG, b: fieldB } = field;

  for (let y = 0; y < h; y += 1) {
    const gy = y / cell - 0.5;
    let y0 = Math.floor(gy);
    const ty = gy - y0;
    y0 = clamp(y0, 0, gh - 1);
    const y1 = Math.min(gh - 1, y0 + 1);
    const row = y * w;
    for (let x = 0; x < w; x += 1) {
      const gx = x / cell - 0.5;
      let x0 = Math.floor(gx);
      const tx = gx - x0;
      x0 = clamp(x0, 0, gw - 1);
      const x1 = Math.min(gw - 1, x0 + 1);
      const i00 = y0 * gw + x0;
      const i10 = y0 * gw + x1;
      const i01 = y1 * gw + x0;
      const i11 = y1 * gw + x1;
      const w00 = (1 - tx) * (1 - ty);
      const w10 = tx * (1 - ty);
      const w01 = (1 - tx) * ty;
      const w11 = tx * ty;
      const bgR = fieldR[i00]! * w00 + fieldR[i10]! * w10 + fieldR[i01]! * w01 + fieldR[i11]! * w11;
      const bgG = fieldG[i00]! * w00 + fieldG[i10]! * w10 + fieldG[i01]! * w01 + fieldG[i11]! * w11;
      const bgB = fieldB[i00]! * w00 + fieldB[i10]! * w10 + fieldB[i01]! * w01 + fieldB[i11]! * w11;
      const idx = (row + x) * 4;
      const pr = data[idx]!;
      const pg = data[idx + 1]!;
      const pb = data[idx + 2]!;
      const dr = pr - bgR;
      const dg = pg - bgG;
      const db = pb - bgB;
      const rgbScore = Math.sqrt(0.3 * dr * dr + 0.59 * dg * dg + 0.11 * db * db);
      const pixLab = rgbToLab(pr, pg, pb);
      const bgLab = rgbToLab(bgR, bgG, bgB);
      const dl = pixLab[0] - bgLab[0];
      const chromaDiff = Math.hypot(pixLab[1] - bgLab[1], pixLab[2] - bgLab[2]);
      const labScore = Math.sqrt(dl * dl + chromaDiff * chromaDiff) * 2.45;
      const pIdx = row + x;
      score[pIdx] = rgbScore >= labScore ? rgbScore : labScore;
      signedDl[pIdx] = dl;
      // 真实投射阴影的物理特征：相对台面明显变暗（dl < -7），但色相/彩度几乎不变。
      if (dl < -7 && chromaDiff < 7.5 && chromaDiff <= (-dl) * 0.28) {
        shadowDark[pIdx] = 1;
      }
    }
  }

  for (let y = 2; y < h - 2; y += 1) {
    const row = y * w;
    for (let x = 2; x < w - 2; x += 1) {
      // 2-step (x+2 vs x-2) smoothed RGB gradient：抹平 JPEG 颗粒与相机噪点，只保留真实物体轮廓。
      const xl = (row + x - 2) * 4;
      const xr = (row + x + 2) * 4;
      const yu = ((y - 2) * w + x) * 4;
      const yd = ((y + 2) * w + x) * 4;
      const gx =
        Math.abs(data[xr]! - data[xl]!) +
        Math.abs(data[xr + 1]! - data[xl + 1]!) +
        Math.abs(data[xr + 2]! - data[xl + 2]!);
      const gy =
        Math.abs(data[yd]! - data[yu]!) +
        Math.abs(data[yd + 1]! - data[yu + 1]!) +
        Math.abs(data[yd + 2]! - data[yu + 2]!);
      edgeGrad[row + x] = (gx + gy) / 6;
    }
  }

  return { score, signedDl, shadowDark, edgeGrad };
}

/** 用截断上界且排除纯黑阴影/画面外框的直方图计算 Otsu，防止反光或黑角带偏浅色药片阈值。 */
function buildCappedOtsuHistogram(
  score: Float32Array,
  shadowDark: Uint8Array,
  w: number,
  h: number,
  cap: number,
): Int32Array {
  const histogram = new Int32Array(SCORE_MAX + 1);
  const maxBin = Math.min(SCORE_MAX, cap);
  const margin = Math.min(4, Math.floor(Math.min(w, h) * 0.04));
  let kept = 0;

  for (let y = margin; y < h - margin; y += 1) {
    const row = y * w;
    for (let x = margin; x < w - margin; x += 1) {
      const idx = row + x;
      if (shadowDark[idx]) continue;
      const value = score[idx]!;
      const bin = value >= maxBin ? maxBin : value | 0;
      histogram[bin]! += 1;
      kept += 1;
    }
  }

  if (kept < score.length * 0.1) {
    histogram.fill(0);
    for (let i = 0; i < score.length; i += 1) {
      const value = score[i]!;
      const bin = value >= maxBin ? maxBin : value | 0;
      histogram[bin]! += 1;
    }
  }
  return histogram;
}

function histogramTotal(histogram: Int32Array): number {
  let sum = 0;
  for (let i = 0; i < histogram.length; i += 1) sum += histogram[i]!;
  return Math.max(1, sum);
}

/** 剔除相框黑边、依附药片的单侧投射阴影以及柔边虚影/桌面大面积反光误检。 */
function pruneShadowsEdgesAndGlare(
  mask: Uint8Array,
  score: Float32Array,
  signedDl: Float32Array,
  shadowDark: Uint8Array,
  edgeGrad: Float32Array,
  w: number,
  h: number,
): void {
  const { labels, components } = labelComponents(mask, w, h);
  if (components.length === 0) return;

  const anchors: Array<{ cx: number; cy: number }> = [];
  const stats = components.map((comp) => {
    let shadowCount = 0;
    let nonShadowCount = 0;
    let borderCount = 0;
    let gradSum = 0;
    let boundaryCount = 0;
    let peakScore = 0;
    let dlSum = 0;

    for (let y = comp.minY; y <= comp.maxY; y += 1) {
      const row = y * w;
      for (let x = comp.minX; x <= comp.maxX; x += 1) {
        const idx = row + x;
        if (labels[idx] !== comp.id) continue;
        if (score[idx]! > peakScore) peakScore = score[idx]!;
        dlSum += signedDl[idx]!;
        if (shadowDark[idx]) shadowCount += 1;
        else nonShadowCount += 1;
        if (x <= 1 || y <= 1 || x >= w - 2 || y >= h - 2) borderCount += 1;

        const onBoundary =
          x === 0 || x === w - 1 || y === 0 || y === h - 1 ||
          !mask[idx - 1] || !mask[idx + 1] || !mask[idx - w] || !mask[idx + w];
        if (onBoundary) {
          gradSum += edgeGrad[idx]!;
          boundaryCount += 1;
        }
      }
    }

    const bw = comp.maxX - comp.minX + 1;
    const bh = comp.maxY - comp.minY + 1;
    const touchesTop = comp.minY <= 1;
    const touchesBottom = comp.maxY >= h - 2;
    const touchesLeft = comp.minX <= 1;
    const touchesRight = comp.maxX >= w - 2;
    const touchesCorner = (touchesTop || touchesBottom) && (touchesLeft || touchesRight);
    const elongatedEdgeStrip =
      ((touchesTop || touchesBottom) && bw >= bh * 2.6) ||
      ((touchesLeft || touchesRight) && bh >= bw * 2.6);
    const thinBezel = borderCount >= comp.area * 0.3 && (bw >= 24 || bh >= 24);
    const isEdgeArtifact = touchesCorner || elongatedEdgeStrip || thinBezel;

    const meanGrad = boundaryCount > 0 ? gradSum / boundaryCount : 0;
    const meanDl = dlSum / Math.max(1, comp.area);
    if (!isEdgeArtifact && nonShadowCount >= 6) {
      anchors.push({ cx: comp.sumX / comp.area, cy: comp.sumY / comp.area });
    }

    return {
      comp,
      shadowCount,
      nonShadowCount,
      isEdgeArtifact,
      bw,
      bh,
      meanGrad,
      meanDl,
      peakScore,
    };
  });

  const nearAnchorDist = Math.max(24, Math.min(w, h) * 0.16);
  const maxCompactWhiteDim = Math.min(w, h) * 0.22;
  const rejectIds = new Set<number>();
  const stripShadowIds = new Set<number>();

  for (const s of stats) {
    if (s.isEdgeArtifact) {
      rejectIds.add(s.comp.id);
      continue;
    }

    const shadowRatio = s.shadowCount / Math.max(1, s.comp.area);
    if (shadowRatio >= 0.72) {
      const cx = s.comp.sumX / s.comp.area;
      const cy = s.comp.sumY / s.comp.area;
      const aspectRatio = Math.max(s.bw, s.bh) / Math.max(1, Math.min(s.bw, s.bh));
      const nearRealPill = anchors.some((a) => Math.hypot(a.cx - cx, a.cy - cy) <= nearAnchorDist);
      if (nearRealPill || aspectRatio >= 2.2 || s.meanGrad < 4.5) {
        rejectIds.add(s.comp.id);
        continue;
      }
    }

    // 柔边虚斑（例如台面闪光灯反光亮斑）：边缘过渡平缓、无清晰实体轮廓；
    // 豁免紧凑高亮白色药片（浅色台面上的白药片边缘梯度常在 3.2~7.0 且呈紧凑圆形/椭圆）。
    const fillRatio = s.comp.area / Math.max(1, s.bw * s.bh);
    const aspectRatio = Math.max(s.bw, s.bh) / Math.max(1, Math.min(s.bw, s.bh));
    const looksLikeCompactWhitePill =
      s.meanDl >= 2.0
      && s.meanGrad >= 3.2
      && s.peakScore >= 14
      && fillRatio >= 0.58
      && aspectRatio <= 1.85
      && s.bw <= maxCompactWhiteDim
      && s.bh <= maxCompactWhiteDim
      && shadowRatio <= 0.25;
    if (s.meanGrad < 7.2 && s.peakScore < 68 && !looksLikeCompactWhitePill) {
      rejectIds.add(s.comp.id);
      continue;
    }

    // 剥离依附在真实药片旁的单侧黑色投影，防止药片+阴影形成双峰误算两粒。
    if (s.nonShadowCount >= 6 && s.shadowCount >= 4) {
      stripShadowIds.add(s.comp.id);
    }
  }

  if (rejectIds.size === 0 && stripShadowIds.size === 0) return;

  for (let i = 0; i < mask.length; i += 1) {
    const id = labels[i]!;
    if (!id) continue;
    if (rejectIds.has(id)) {
      mask[i] = 0;
    } else if (stripShadowIds.has(id) && shadowDark[i]) {
      mask[i] = 0;
    }
  }
}

/**
 * 全白/浅色药片置于白色或浅灰桌面导致首轮主阈值 0 检出时的低对比度专检。
 * 仅保留显著亮于局部台面、形状紧凑且具有清晰边缘的实体圆/椭圆，过滤木纹与大面积柔边反光。
 */
function recoverStandaloneLowContrastWhitePills(
  score: Float32Array,
  signedDl: Float32Array,
  shadowDark: Uint8Array,
  edgeGrad: Float32Array,
  width: number,
  height: number,
  otsu: number,
  minSpacing?: number,
): { points: PillPoint[]; pillRadius: number; componentCount: number } {
  const empty = { points: [] as PillPoint[], pillRadius: 0, componentCount: 0 };
  // 检测画面整体是否充斥高频纹理（如粗糙木纹桌）：若大面积背景本身梯度偏高，不强行低阈值捞点。
  let texturedPixels = 0;
  const sampleStep = 4;
  let sampled = 0;
  for (let i = 0; i < edgeGrad.length; i += sampleStep) {
    sampled += 1;
    if (edgeGrad[i]! > 6.5) texturedPixels += 1;
  }
  if (sampled > 0 && texturedPixels / sampled > 0.22) {
    return empty;
  }

  const lowThresh = clamp(Math.max(otsu * 0.55, 10), 10, 20);
  const mask = new Uint8Array(width * height);
  for (let i = 0; i < score.length; i += 1) {
    if (!shadowDark[i] && signedDl[i]! > 1.8 && score[i]! > lowThresh) {
      mask[i] = 1;
    }
  }
  const coverage = countForeground(mask);
  if (coverage < 0.0008 || coverage > 0.52) return empty;

  const { labels, components } = labelComponents(mask, width, height);
  const maxDim = Math.min(width, height) * 0.22;
  const keepIds = new Set<number>();

  for (const comp of components) {
    if (comp.area < 24) continue;
    if (comp.minX <= 1 || comp.minY <= 1 || comp.maxX >= width - 2 || comp.maxY >= height - 2) continue;
    const bw = comp.maxX - comp.minX + 1;
    const bh = comp.maxY - comp.minY + 1;
    const aspect = Math.max(bw, bh) / Math.max(1, Math.min(bw, bh));
    const fill = comp.area / Math.max(1, bw * bh);
    // 允许单粒白片或紧凑相连的几粒白片；排除细长划痕和巨大散射反光
    const isSingleLike = bw <= maxDim && bh <= maxDim && aspect <= 1.85 && fill >= 0.58;
    const isClusterLike = bw <= width * 0.85 && bh <= height * 0.85 && fill >= 0.42 && comp.area >= 120;
    if (!isSingleLike && !isClusterLike) continue;

    let boundaryGrad = 0;
    let boundaryLen = 0;
    let peakScore = 0;
    let dlSum = 0;
    for (let y = comp.minY; y <= comp.maxY; y += 1) {
      const row = y * width;
      for (let x = comp.minX; x <= comp.maxX; x += 1) {
        const idx = row + x;
        if (labels[idx] !== comp.id) continue;
        if (score[idx]! > peakScore) peakScore = score[idx]!;
        dlSum += signedDl[idx]!;
        if (!mask[idx - 1] || !mask[idx + 1] || !mask[idx - width] || !mask[idx + width]) {
          boundaryGrad += edgeGrad[idx]!;
          boundaryLen += 1;
        }
      }
    }
    const meanGrad = boundaryLen > 0 ? boundaryGrad / boundaryLen : 0;
    const meanDl = dlSum / comp.area;
    if (meanDl >= 2.2 && meanGrad >= 3.0 && peakScore >= 12) {
      keepIds.add(comp.id);
    }
  }

  if (keepIds.size === 0) return empty;
  for (let i = 0; i < mask.length; i += 1) {
    if (mask[i] && !keepIds.has(labels[i]!)) mask[i] = 0;
  }
  return extractPillPointsFromMask(mask, width, height, { minSpacing, edgeGrad });
}

function recoverLowContrastPills(
  score: Float32Array,
  signedDl: Float32Array,
  shadowDark: Uint8Array,
  edgeGrad: Float32Array,
  width: number,
  height: number,
  threshold: number,
  pillRadius: number,
  detected: readonly PillPoint[],
  minSpacing?: number,
): Array<{ x: number; y: number }> {
  if (detected.length === 0 || threshold <= 14) return [];

  // 只有已有药片提供尺寸参照时，才用较低的阈值复核浅色药片。
  const mask = buildMask(score, width, height, Math.max(10, threshold * 0.5));
  const { labels, components } = labelComponents(mask, width, height);
  const pillArea = Math.PI * pillRadius ** 2;
  const spacing = minSpacing && minSpacing > 0 ? Math.max(2, minSpacing) : Math.max(3, pillRadius * 1.28);
  const recovered: Array<{ x: number; y: number }> = [];

  for (const component of components) {
    const { minX, maxX, minY, maxY, area, sumX, sumY, id } = component;
    if (area < Math.max(12, pillArea * 0.2) || area > pillArea * 1.7) continue;
    if (minX <= 1 || minY <= 1 || maxX >= width - 2 || maxY >= height - 2) continue;
    const boxWidth = maxX - minX + 1;
    const boxHeight = maxY - minY + 1;
    if (Math.max(boxWidth, boxHeight) > Math.min(boxWidth, boxHeight) * 1.75) continue;
    const fillRatio = area / Math.max(1, boxWidth * boxHeight);
    if (fillRatio < 0.55) continue;
    if (detected.some(({ x, y }) => x >= minX && x <= maxX && y >= minY && y <= maxY)) continue;

    let shadowCount = 0;
    let boundaryGradient = 0;
    let boundaryLength = 0;
    let dlSum = 0;
    for (let y = minY; y <= maxY; y += 1) {
      for (let x = minX; x <= maxX; x += 1) {
        const index = y * width + x;
        if (labels[index] !== id) continue;
        dlSum += signedDl[index]!;
        if (shadowDark[index]) shadowCount += 1;
        if (!mask[index - 1] || !mask[index + 1] || !mask[index - width] || !mask[index + width]) {
          boundaryGradient += edgeGrad[index]!;
          boundaryLength += 1;
        }
      }
    }
    const meanDl = dlSum / Math.max(1, area);
    const minGrad = meanDl >= 2.0 && fillRatio >= 0.6 ? 3.5 : 7.2;
    if (shadowCount > area * 0.25 || boundaryGradient < minGrad * boundaryLength) continue;

    const x = sumX / area;
    const y = sumY / area;
    const isNearby = (point: { x: number; y: number }) => Math.hypot(point.x - x, point.y - y) < spacing;
    if (!detected.some(isNearby) && !recovered.some(isNearby)) recovered.push({ x, y });
  }
  return recovered;
}

function otsuThreshold(histogram: Int32Array, total: number): number {
  let sum = 0;
  for (let i = 0; i <= SCORE_MAX; i += 1) sum += i * histogram[i]!;
  let sumBackground = 0;
  let weightBackground = 0;
  let best = 0;
  let threshold = 0;
  for (let t = 0; t <= SCORE_MAX; t += 1) {
    weightBackground += histogram[t]!;
    if (weightBackground === 0) continue;
    const weightForeground = total - weightBackground;
    if (weightForeground <= 0) break;
    sumBackground += t * histogram[t]!;
    const meanBackground = sumBackground / weightBackground;
    const meanForeground = (sum - sumBackground) / weightForeground;
    const between = weightBackground * weightForeground * (meanBackground - meanForeground) ** 2;
    if (between > best) {
      best = between;
      threshold = t;
    }
  }
  return threshold;
}

function buildMask(score: Float32Array, w: number, h: number, threshold: number): Uint8Array {
  const mask = new Uint8Array(w * h);
  for (let i = 0; i < score.length; i += 1) {
    if (score[i]! > threshold) mask[i] = 1;
  }
  return mask;
}

function countForeground(mask: Uint8Array): number {
  let count = 0;
  for (let i = 0; i < mask.length; i += 1) {
    if (mask[i]) count += 1;
  }
  return count / mask.length;
}

/**
 * 3×3 闭运算：只封住药片高光/刻痕造成的 1~2px 针孔，
 * 不会像整幅孔洞填充那样把药片之间的缝隙抹平（那会让成堆药片被数成一粒）。
 */
function closePinholes(mask: Uint8Array, w: number, h: number): void {
  const dilated = new Uint8Array(mask.length);
  for (let y = 0; y < h; y += 1) {
    const row = y * w;
    for (let x = 0; x < w; x += 1) {
      const index = row + x;
      if (mask[index]) {
        dilated[index] = 1;
        continue;
      }
      let hit = 0;
      for (let dy = -1; dy <= 1 && !hit; dy += 1) {
        const ny = y + dy;
        if (ny < 0 || ny >= h) continue;
        for (let dx = -1; dx <= 1; dx += 1) {
          const nx = x + dx;
          if (nx < 0 || nx >= w) continue;
          if (mask[ny * w + nx]) {
            hit = 1;
            break;
          }
        }
      }
      if (hit) dilated[index] = 1;
    }
  }
  for (let y = 0; y < h; y += 1) {
    const row = y * w;
    for (let x = 0; x < w; x += 1) {
      const index = row + x;
      if (!dilated[index]) continue;
      let keep = 1;
      for (let dy = -1; dy <= 1 && keep; dy += 1) {
        const ny = y + dy;
        if (ny < 0 || ny >= h) continue;
        for (let dx = -1; dx <= 1; dx += 1) {
          const nx = x + dx;
          if (nx < 0 || nx >= w) continue;
          if (!dilated[ny * w + nx]) {
            keep = 0;
            break;
          }
        }
      }
      if (keep) mask[index] = 1;
    }
  }
}

interface HoleInfo {
  area: number;
  sumX: number;
  sumY: number;
}

/**
 * 找出被前景完全包围的背景孔洞，并归属到包住它的连通域。
 * 只用于识别「药片内部高光/刻痕」这类细环，不会改动前景掩膜本身。
 */
function analyzeEnclosedHoles(
  mask: Uint8Array,
  labels: Int32Array,
  w: number,
  h: number,
): Map<number, HoleInfo> {
  const visited = new Uint8Array(w * h);
  const queue = new Int32Array(w * h);
  let head = 0;
  let tail = 0;
  const push = (index: number) => {
    if (visited[index] || mask[index]) return;
    visited[index] = 1;
    queue[tail++] = index;
  };
  for (let x = 0; x < w; x += 1) {
    push(x);
    push((h - 1) * w + x);
  }
  for (let y = 0; y < h; y += 1) {
    push(y * w);
    push(y * w + w - 1);
  }
  while (head < tail) {
    const index = queue[head++]!;
    const x = index % w;
    if (x > 0) push(index - 1);
    if (x < w - 1) push(index + 1);
    if (index >= w) push(index - w);
    if (index + w < w * h) push(index + w);
  }

  const holes = new Map<number, HoleInfo>();
  const tally = new Map<number, number>();
  for (let start = 0; start < mask.length; start += 1) {
    if (mask[start] || visited[start]) continue;
    head = 0;
    tail = 0;
    queue[tail++] = start;
    visited[start] = 1;
    tally.clear();
    let area = 0;
    let sumX = 0;
    let sumY = 0;
    while (head < tail) {
      const index = queue[head++]!;
      const x = index % w;
      const y = (index - x) / w;
      area += 1;
      sumX += x;
      sumY += y;
      const neighbors = [
        x > 0 ? index - 1 : -1,
        x < w - 1 ? index + 1 : -1,
        y > 0 ? index - w : -1,
        y < h - 1 ? index + w : -1,
      ];
      for (const neighbor of neighbors) {
        if (neighbor < 0) continue;
        if (mask[neighbor]) {
          const label = labels[neighbor]!;
          if (label > 0) tally.set(label, (tally.get(label) ?? 0) + 1);
          continue;
        }
        if (visited[neighbor]) continue;
        visited[neighbor] = 1;
        queue[tail++] = neighbor;
      }
    }
    let owner = 0;
    let ownerCount = 0;
    for (const [label, count] of tally) {
      if (count > ownerCount) {
        owner = label;
        ownerCount = count;
      }
    }
    if (owner === 0) continue;
    const existing = holes.get(owner);
    if (existing) {
      existing.area += area;
      existing.sumX += sumX;
      existing.sumY += sumY;
    } else {
      holes.set(owner, { area, sumX, sumY });
    }
  }
  return holes;
}

/** 细环判定：连通域的距离变换分布很窄（环状），而不是实心药片/药堆。 */
function isThinRing(
  dist: Float32Array,
  labels: Int32Array,
  component: Component,
  w: number,
): boolean {
  const values: number[] = [];
  for (let y = component.minY; y <= component.maxY; y += 1) {
    const row = y * w;
    for (let x = component.minX; x <= component.maxX; x += 1) {
      const index = row + x;
      if (labels[index] === component.id) values.push(dist[index]!);
    }
  }
  if (values.length < 24) return false;
  values.sort((a, b) => a - b);
  const p50 = values[values.length >> 1]!;
  const p90 = values[Math.min(values.length - 1, Math.floor(values.length * 0.9))]!;
  return p90 > 0.8 && p90 / Math.max(0.6, p50) < 1.9;
}

function labelComponents(
  mask: Uint8Array,
  w: number,
  h: number,
): { labels: Int32Array; components: Component[] } {
  const labels = new Int32Array(w * h);
  const stack = new Int32Array(w * h);
  const components: Component[] = [];
  for (let start = 0; start < mask.length; start += 1) {
    if (!mask[start] || labels[start]) continue;
    const id = components.length + 1;
    let top = 0;
    stack[top++] = start;
    labels[start] = id;
    let area = 0;
    let minX = w;
    let minY = h;
    let maxX = 0;
    let maxY = 0;
    let sumX = 0;
    let sumY = 0;
    while (top > 0) {
      const index = stack[--top]!;
      const x = index % w;
      const y = (index - x) / w;
      area += 1;
      sumX += x;
      sumY += y;
      if (x < minX) minX = x;
      if (x > maxX) maxX = x;
      if (y < minY) minY = y;
      if (y > maxY) maxY = y;
      const left = x > 0;
      const right = x < w - 1;
      const up = y > 0;
      const down = y < h - 1;
      for (let dy = -1; dy <= 1; dy += 1) {
        if ((dy < 0 && !up) || (dy > 0 && !down)) continue;
        const row = index + dy * w;
        for (let dx = -1; dx <= 1; dx += 1) {
          if (dx === 0 && dy === 0) continue;
          if ((dx < 0 && !left) || (dx > 0 && !right)) continue;
          const neighbor = row + dx;
          if (labels[neighbor] || !mask[neighbor]) continue;
          labels[neighbor] = id;
          stack[top++] = neighbor;
        }
      }
    }
    components.push({ id, area, minX, minY, maxX, maxY, sumX, sumY, maxDist: 0 });
  }
  return { labels, components };
}

/** 两遍 Chamfer 距离变换（1 / √2 近似欧氏距离）。 */
function chamferDistance(mask: Uint8Array, w: number, h: number): Float32Array {
  const dist = new Float32Array(w * h);
  for (let i = 0; i < dist.length; i += 1) {
    dist[i] = mask[i] ? INF : 0;
  }
  for (let y = 0; y < h; y += 1) {
    const row = y * w;
    for (let x = 0; x < w; x += 1) {
      const index = row + x;
      if (!mask[index]) continue;
      let d = dist[index]!;
      if (x > 0) d = Math.min(d, dist[index - 1]! + 1);
      if (y > 0) {
        d = Math.min(d, dist[index - w]! + 1);
        if (x > 0) d = Math.min(d, dist[index - w - 1]! + SQRT2);
        if (x < w - 1) d = Math.min(d, dist[index - w + 1]! + SQRT2);
      }
      dist[index] = d;
    }
  }
  for (let y = h - 1; y >= 0; y -= 1) {
    const row = y * w;
    for (let x = w - 1; x >= 0; x -= 1) {
      const index = row + x;
      if (!mask[index]) continue;
      let d = dist[index]!;
      if (x < w - 1) d = Math.min(d, dist[index + 1]! + 1);
      if (y < h - 1) {
        d = Math.min(d, dist[index + w]! + 1);
        if (x < w - 1) d = Math.min(d, dist[index + w + 1]! + SQRT2);
        if (x > 0) d = Math.min(d, dist[index + w - 1]! + SQRT2);
      }
      dist[index] = d;
    }
  }
  for (let i = 0; i < dist.length; i += 1) {
    if (dist[i]! > INF) dist[i] = INF;
  }
  return dist;
}

function estimatePillRadius(components: Component[], w: number, h: number): number {
  const singleCandidates: Array<{ area: number; radius: number }> = [];
  const thicknessCandidates: number[] = [];
  const minDim = Math.min(w, h);
  let maxSingleArea = 0;
  for (const component of components) {
    if (component.area < 10 || component.maxDist < 1.8) continue;
    const radiusFromArea = Math.sqrt(component.area / Math.PI);
    const compactness = component.area / (Math.PI * component.maxDist * component.maxDist);
    if (compactness >= 0.5 && compactness <= 1.7 && radiusFromArea <= minDim / 7) {
      singleCandidates.push({ area: component.area, radius: radiusFromArea });
      if (component.area > maxSingleArea) maxSingleArea = component.area;
    }
    // 排除整堆大药团的外包厚度，避免 50+ 粒紧挨药堆的 maxDist 拉爆药片半径估计。
    if (component.maxDist <= minDim / 10) {
      thicknessCandidates.push(component.maxDist);
    }
  }
  const substantialSingles = singleCandidates
    .filter((item) => item.area >= Math.max(20, maxSingleArea * 0.42))
    .map((item) => item.radius);
  const upper = minDim / 6;
  if (substantialSingles.length >= 2) {
    return clamp(medianOf(substantialSingles), 2.5, upper);
  }
  if (substantialSingles.length === 1) {
    const fallback = thicknessCandidates.length > 0 ? percentile(thicknessCandidates, 0.9) : substantialSingles[0]!;
    return clamp(medianOf([substantialSingles[0]!, fallback]), 2.5, upper);
  }
  if (thicknessCandidates.length > 0) {
    const guess = percentile(thicknessCandidates, 0.9);
    // 全是划痕/木纹这类细长纹理时，p90 也会很小；此时按画面尺寸兜底，
    // 避免把纹理当成「小药片」从而放大出成百上千个假点。
    if (guess >= minDim * 0.015) return clamp(guess, 2.5, upper);
  }
  return clamp(minDim * 0.025, 2.5, upper);
}

/**
 * 密集大药堆内部缝隙轻雕：当 4+ 粒药片紧挨成一整块时，提取连通域内部的强梯度接触缝，
 * 在局部子掩膜上轻雕后再做距离变换寻峰，若能拆出更多有效药片则采纳，否则回退标准寻峰。
 */
function findDenseClusterPeaks(
  mask: Uint8Array,
  labels: Int32Array,
  baseDist: Float32Array,
  edgeGrad: Float32Array,
  w: number,
  component: Component,
  pillRadius: number,
  maxSpacing: number,
  minPeakDist: number,
): Peak[] {
  const basePeaks = findComponentPeaks(
    labels,
    baseDist,
    w,
    component,
    Math.max(2, pillRadius * 1.05),
    maxSpacing,
    minPeakDist,
  );
  const cw = component.maxX - component.minX + 1;
  const ch = component.maxY - component.minY + 1;
  if (cw < 8 || ch < 8) return basePeaks;

  const interiorGrads: number[] = [];
  for (let y = component.minY + 1; y < component.maxY; y += 1) {
    const row = y * w;
    for (let x = component.minX + 1; x < component.maxX; x += 1) {
      const idx = row + x;
      if (labels[idx] !== component.id || baseDist[idx]! < 2.2) continue;
      interiorGrads.push(edgeGrad[idx]!);
    }
  }
  if (interiorGrads.length < 16) return basePeaks;
  const creaseThresh = Math.max(6.5, percentile(interiorGrads, 0.78));

  const subMask = new Uint8Array(cw * ch);
  const subLabels = new Int32Array(cw * ch);
  let carvedCount = 0;
  for (let y = 0; y < ch; y += 1) {
    const srcRow = (component.minY + y) * w + component.minX;
    const dstRow = y * cw;
    for (let x = 0; x < cw; x += 1) {
      const srcIdx = srcRow + x;
      if (labels[srcIdx] !== component.id || !mask[srcIdx]) continue;
      if (baseDist[srcIdx]! >= 2.2 && edgeGrad[srcIdx]! >= creaseThresh) {
        carvedCount += 1;
        continue;
      }
      subMask[dstRow + x] = 1;
      subLabels[dstRow + x] = 1;
    }
  }
  if (carvedCount < 4) return basePeaks;

  const subDist = chamferDistance(subMask, cw, ch);
  const subComp: Component = {
    id: 1,
    area: component.area - carvedCount,
    minX: 0,
    minY: 0,
    maxX: cw - 1,
    maxY: ch - 1,
    sumX: 0,
    sumY: 0,
    maxDist: pillRadius,
  };
  const carvedPeaks = findComponentPeaks(
    subLabels,
    subDist,
    cw,
    subComp,
    Math.max(2, pillRadius * 1.05),
    maxSpacing,
    Math.max(1.2, pillRadius * 0.28),
  ).map((p) => ({ x: p.x + component.minX, y: p.y + component.minY, d: p.d }));

  return carvedPeaks.length > basePeaks.length ? carvedPeaks : basePeaks;
}

function percentile(values: number[], ratio: number): number {
  if (values.length === 0) return 0;
  const sorted = [...values].sort((a, b) => a - b);
  const index = clamp(Math.round((sorted.length - 1) * ratio), 0, sorted.length - 1);
  return sorted[index]!;
}

function findComponentPeaks(
  labels: Int32Array,
  dist: Float32Array,
  w: number,
  component: Component,
  mergeRadius: number,
  maxSpacing: number,
  minPeakDist: number,
): Peak[] {
  const candidates: Peak[] = [];
  const height = labels.length / w;
  for (let y = component.minY; y <= component.maxY; y += 1) {
    const row = y * w;
    for (let x = component.minX; x <= component.maxX; x += 1) {
      const index = row + x;
      if (labels[index] !== component.id) continue;
      const d = dist[index]!;
      if (d < minPeakDist) continue;
      let isPeak = true;
      for (let dy = -1; dy <= 1 && isPeak; dy += 1) {
        const ny = y + dy;
        if (ny < 0 || ny >= height) continue;
        for (let dx = -1; dx <= 1; dx += 1) {
          if (dx === 0 && dy === 0) continue;
          const nx = x + dx;
          if (nx < 0 || nx >= w) continue;
          if (dist[ny * w + nx]! > d + 0.01) {
            isPeak = false;
            break;
          }
        }
      }
      if (isPeak) candidates.push({ x, y, d });
    }
  }

  candidates.sort((a, b) => b.d - a.d);
  const kept: Peak[] = [];
  for (const candidate of candidates) {
    let duplicate = false;
    for (const peak of kept) {
      const separation = Math.hypot(peak.x - candidate.x, peak.y - candidate.y);
      if (separation < mergeRadius) {
        duplicate = true;
        break;
      }
      if (separation <= maxSpacing) {
        const saddle = lineSaddle(dist, w, candidate, peak);
        // 两个峰之间若没有明显「腰部」，说明是同一片长条药，而不是两粒相碰。
        if (saddle >= 0.82 * Math.min(peak.d, candidate.d)) {
          duplicate = true;
          break;
        }
      }
    }
    if (!duplicate) kept.push(candidate);
  }
  return kept;
}

function lineSaddle(dist: Float32Array, w: number, a: Peak, b: Peak): number {
  const dx = b.x - a.x;
  const dy = b.y - a.y;
  const steps = Math.max(1, Math.ceil(Math.hypot(dx, dy)));
  let saddle = Infinity;
  for (let step = 1; step < steps; step += 1) {
    const t = step / steps;
    const x = Math.round(a.x + dx * t);
    const y = Math.round(a.y + dy * t);
    const value = dist[y * w + x]!;
    if (value < saddle) saddle = value;
  }
  return saddle === Infinity ? 0 : saddle;
}

/* ------------------------------------------------------------------ */
/* 4.0 本地交互式增强：样本区域生长、整板透视网格、混装外观聚类                */
/* ------------------------------------------------------------------ */

export interface PillSampleDetectOptions extends PillDetectOptions {
  /** 允许用户微调样本色彩宽容度（正值宽松，负值收敛）。 */
  colorToleranceOffset?: number;
}

interface SampleColorModel {
  meanRgb: [number, number, number];
  meanLab: [number, number, number];
  rgbTol: number;
  labTol: number;
  radius: number;
  area: number;
}

function samplePatchMeanRgb(
  data: Uint8ClampedArray,
  w: number,
  h: number,
  cx: number,
  cy: number,
  halfSize = 1,
): [number, number, number] {
  let sumR = 0;
  let sumG = 0;
  let sumB = 0;
  let count = 0;
  const x0 = clamp(Math.round(cx) - halfSize, 0, w - 1);
  const x1 = clamp(Math.round(cx) + halfSize, 0, w - 1);
  const y0 = clamp(Math.round(cy) - halfSize, 0, h - 1);
  const y1 = clamp(Math.round(cy) + halfSize, 0, h - 1);
  for (let y = y0; y <= y1; y += 1) {
    for (let x = x0; x <= x1; x += 1) {
      const idx = (y * w + x) * 4;
      sumR += data[idx]!;
      sumG += data[idx + 1]!;
      sumB += data[idx + 2]!;
      count += 1;
    }
  }
  if (count === 0) return [0, 0, 0];
  return [sumR / count, sumG / count, sumB / count];
}

function buildSampleModel(
  data: Uint8ClampedArray,
  w: number,
  h: number,
  field: BackgroundField,
  sx: number,
  sy: number,
  colorOffset: number,
): SampleColorModel {
  const seedX = clamp(Math.round(sx), 0, w - 1);
  const seedY = clamp(Math.round(sy), 0, h - 1);
  const seedRgb = samplePatchMeanRgb(data, w, h, seedX, seedY, 1);
  const seedLab = rgbToLab(seedRgb[0], seedRgb[1], seedRgb[2]);

  // Estimate local background color at seed using bilinear interpolation on field
  const gx = clamp(seedX / field.cell - 0.5, 0, field.gw - 1);
  const gy = clamp(seedY / field.cell - 0.5, 0, field.gh - 1);
  const bgIdx = Math.round(gy) * field.gw + Math.round(gx);
  const bgRgb: [number, number, number] = [
    field.r[bgIdx] ?? seedRgb[0],
    field.g[bgIdx] ?? seedRgb[1],
    field.b[bgIdx] ?? seedRgb[2],
  ];
  const bgLab = rgbToLab(bgRgb[0], bgRgb[1], bgRgb[2]);
  const bgDeltaRgb = Math.hypot(
    seedRgb[0] - bgRgb[0],
    seedRgb[1] - bgRgb[1],
    seedRgb[2] - bgRgb[2],
  );
  const bgDeltaLab = labDistance(seedLab, bgLab);

  const growRgbCap = bgDeltaRgb > 14 ? Math.min(26, bgDeltaRgb * 0.45) : 18;
  const growLabCap = bgDeltaLab > 7 ? Math.min(13, bgDeltaLab * 0.55) : 9;

  const maxRadius = Math.max(24, Math.round(Math.min(w, h) * 0.18));
  const maxPixels = Math.min(8000, Math.round(w * h * 0.12));
  const visited = new Uint8Array(w * h);
  const queueX = new Int32Array(maxPixels);
  const queueY = new Int32Array(maxPixels);
  const grownIndices: number[] = [];

  let head = 0;
  let tail = 0;
  const startIdx = seedY * w + seedX;
  visited[startIdx] = 1;
  queueX[tail] = seedX;
  queueY[tail] = seedY;
  tail += 1;

  while (head < tail && grownIndices.length < maxPixels) {
    const cx = queueX[head]!;
    const cy = queueY[head]!;
    head += 1;
    const pIdx = cy * w + cx;
    grownIndices.push(pIdx);

    const neighbors = [
      [cx + 1, cy],
      [cx - 1, cy],
      [cx, cy + 1],
      [cx, cy - 1],
    ];
    for (const pair of neighbors) {
      const nx = pair[0]!;
      const ny = pair[1]!;
      if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue;
      if (Math.hypot(nx - seedX, ny - seedY) > maxRadius) continue;
      const nIdx = ny * w + nx;
      if (visited[nIdx]) continue;
      const off = nIdx * 4;
      const r = data[off]!;
      const g = data[off + 1]!;
      const b = data[off + 2]!;
      const rgbDist = Math.hypot(r - seedRgb[0], g - seedRgb[1], b - seedRgb[2]);
      if (rgbDist > growRgbCap && labDistance(rgbToLab(r, g, b), seedLab) > growLabCap) {
        continue;
      }
      visited[nIdx] = 1;
      if (tail < maxPixels) {
        queueX[tail] = nx;
        queueY[tail] = ny;
        tail += 1;
      }
    }
  }

  let sumR = 0;
  let sumG = 0;
  let sumB = 0;
  const count = Math.max(1, grownIndices.length);
  for (const pIdx of grownIndices) {
    const off = pIdx * 4;
    sumR += data[off]!;
    sumG += data[off + 1]!;
    sumB += data[off + 2]!;
  }
  const meanRgb: [number, number, number] = [sumR / count, sumG / count, sumB / count];
  const meanLab = rgbToLab(meanRgb[0], meanRgb[1], meanRgb[2]);

  const rgbSpreads: number[] = [];
  const labSpreads: number[] = [];
  for (const pIdx of grownIndices) {
    const off = pIdx * 4;
    const r = data[off]!;
    const g = data[off + 1]!;
    const b = data[off + 2]!;
    rgbSpreads.push(Math.hypot(r - meanRgb[0], g - meanRgb[1], b - meanRgb[2]));
    labSpreads.push(labDistance(rgbToLab(r, g, b), meanLab));
  }

  const p90Rgb = rgbSpreads.length > 0 ? percentile(rgbSpreads, 0.9) : 12;
  const p90Lab = labSpreads.length > 0 ? percentile(labSpreads, 0.9) : 6;
  const adj = clamp(colorOffset, -40, 40) * 0.35;

  let rgbTol = clamp(Math.max(18, p90Rgb * 2.1 + adj), 14, 52);
  let labTol = clamp(Math.max(8, p90Lab * 2.1 + adj * 0.45), 6, 26);

  if (bgDeltaRgb > 16) {
    rgbTol = Math.min(rgbTol, bgDeltaRgb * 0.62);
  }
  if (bgDeltaLab > 6.5) {
    labTol = Math.min(labTol, bgDeltaLab * 0.65);
  }

  const area = grownIndices.length > 16 && grownIndices.length < maxPixels * 0.85
    ? grownIndices.length
    : Math.PI * 100;
  const radius = clamp(Math.sqrt(area / Math.PI), 4, Math.min(w, h) * 0.16);

  return { meanRgb, meanLab, rgbTol, labTol, radius, area };
}

/**
 * Sample-calibrated local pill detector: users tap one or more sample pills and
 * all matching pills across the scene (or ROI) are isolated even in high clutter.
 */
export function detectPillsFromSample(
  imgData: ImageData,
  samplePoints: readonly { x: number; y: number }[],
  options: PillSampleDetectOptions = {},
): PillDetectionResult {
  const started = clockNow();
  if (!samplePoints || samplePoints.length === 0) {
    return detectPillsFromImageData(imgData, options);
  }

  const cropped = cropImageDataRegion(imgData, options.roi);
  const target = cropped.imgData;
  const w = target.width;
  const h = target.height;
  const data = target.data;
  const total = w * h;
  if (w < 8 || h < 8 || total <= 0) {
    return { points: [], elapsedMs: 0, detectedThresh: 0, pillRadius: 0, componentCount: 0 };
  }

  const localSamples = samplePoints
    .map((p) => ({ x: p.x - cropped.offsetX, y: p.y - cropped.offsetY }))
    .filter((p) => p.x >= 0 && p.y >= 0 && p.x < w && p.y < h);
  if (localSamples.length === 0) {
    return detectPillsFromImageData(imgData, options);
  }

  const field = estimateBackgroundField(data, w, h);
  const colorOffset = options.colorToleranceOffset ?? options.sensitivityOffset ?? 0;
  const models = localSamples.map((s) =>
    buildSampleModel(data, w, h, field, s.x, s.y, colorOffset),
  );

  const mask = new Uint8Array(total);
  for (let i = 0; i < total; i += 1) {
    const off = i * 4;
    const r = data[off]!;
    const g = data[off + 1]!;
    const b = data[off + 2]!;
    const lab = rgbToLab(r, g, b);
    for (const model of models) {
      const rgbDist = Math.hypot(
        r - model.meanRgb[0],
        g - model.meanRgb[1],
        b - model.meanRgb[2],
      );
      if (rgbDist <= model.rgbTol || labDistance(lab, model.meanLab) <= model.labTol) {
        mask[i] = 1;
        break;
      }
    }
  }

  const medianRadius = medianOf(models.map((m) => m.radius));
  const maxSampleArea = Math.max(...models.map((m) => m.area));
  const extracted = extractPillPointsFromMask(mask, w, h, {
    minSpacing: options.minSpacing,
    overrideRadius: medianRadius,
    maxComponentArea: Math.max(maxSampleArea * 12, total * 0.28),
  });

  const points = (cropped.offsetX !== 0 || cropped.offsetY !== 0)
    ? extracted.points.map((pt) => ({ ...pt, x: pt.x + cropped.offsetX, y: pt.y + cropped.offsetY }))
    : extracted.points;

  return {
    points,
    elapsedMs: clockNow() - started,
    detectedThresh: Math.round(models[0]?.labTol ?? 0),
    pillRadius: extracted.pillRadius,
    componentCount: extracted.componentCount,
  };
}

export interface EvaluateBlisterGridOptions {
  rows: number;
  cols: number;
  corners?: [PillGridCorner, PillGridCorner, PillGridCorner, PillGridCorner];
  sensitivityOffset?: number;
}

function interpolateQuad(
  corners: [PillGridCorner, PillGridCorner, PillGridCorner, PillGridCorner],
  u: number,
  v: number,
): PillGridCorner {
  const [tl, tr, br, bl] = corners;
  const wTL = (1 - u) * (1 - v);
  const wTR = u * (1 - v);
  const wBR = u * v;
  const wBL = (1 - u) * v;
  return {
    x: tl.x * wTL + tr.x * wTR + br.x * wBR + bl.x * wBL,
    y: tl.y * wTL + tr.y * wTR + br.y * wBR + bl.y * wBL,
  };
}

/**
 * Evaluate each pocket of an M x N blister grid mapped across arbitrary four corners,
 * distinguishing filled pills/capsules from empty crushed cavities.
 */
export function evaluateBlisterGrid(
  imgData: ImageData,
  options: EvaluateBlisterGridOptions,
): { grid: PillGridConfig; points: PillPoint[] } {
  const rows = clamp(Math.round(options.rows), 1, 20);
  const cols = clamp(Math.round(options.cols), 1, 20);
  const w = imgData.width;
  const h = imgData.height;
  const data = imgData.data;

  const corners: [PillGridCorner, PillGridCorner, PillGridCorner, PillGridCorner] =
    options.corners ?? [
      { x: Math.round(w * 0.08), y: Math.round(h * 0.08) },
      { x: Math.round(w * 0.92), y: Math.round(h * 0.08) },
      { x: Math.round(w * 0.92), y: Math.round(h * 0.92) },
      { x: Math.round(w * 0.08), y: Math.round(h * 0.92) },
    ];

  if (w < 8 || h < 8) {
    const emptyCells = new Array(rows * cols).fill(false) as boolean[];
    return { grid: { rows, cols, corners, cells: emptyCells }, points: [] };
  }

  interface CellStat {
    r: number;
    c: number;
    cx: number;
    cy: number;
    signal: number;
    foilDelta: number;
  }

  // Estimate blister foil baseline from grid border dividers
  const borderL: number[] = [];
  const borderA: number[] = [];
  const borderB: number[] = [];
  const sampleAtUv = (u: number, v: number): [number, number, number] => {
    const pt = interpolateQuad(corners, u, v);
    const px = clamp(Math.round(pt.x), 0, w - 1);
    const py = clamp(Math.round(pt.y), 0, h - 1);
    const idx = (py * w + px) * 4;
    return [data[idx]!, data[idx + 1]!, data[idx + 2]!];
  };

  for (let rr = 0; rr <= rows; rr += 1) {
    const v = rr / rows;
    for (let s = 1; s < cols * 2; s += 2) {
      const u = s / (cols * 2);
      const [lr, la, lb] = rgbToLab(...sampleAtUv(u, v));
      borderL.push(lr);
      borderA.push(la);
      borderB.push(lb);
    }
  }
  const foilLab: [number, number, number] = [
    medianOf(borderL),
    medianOf(borderA),
    medianOf(borderB),
  ];

  const stats: CellStat[] = [];
  for (let r = 0; r < rows; r += 1) {
    for (let c = 0; c < cols; c += 1) {
      const cu = (c + 0.5) / cols;
      const cv = (r + 0.5) / rows;
      const center = interpolateQuad(corners, cu, cv);

      let sumR = 0;
      let sumG = 0;
      let sumB = 0;
      let samples = 0;
      for (let dv = -2; dv <= 2; dv += 1) {
        for (let du = -2; du <= 2; du += 1) {
          const u = cu + (du * 0.08) / cols;
          const v = cv + (dv * 0.08) / rows;
          const [sr, sg, sb] = sampleAtUv(u, v);
          sumR += sr;
          sumG += sg;
          sumB += sb;
          samples += 1;
        }
      }
      const meanLab = rgbToLab(sumR / samples, sumG / samples, sumB / samples);
      const chroma = Math.hypot(meanLab[1], meanLab[2]);
      const foilDelta = labDistance(meanLab, foilLab);
      const isDarkNeutralHole = meanLab[0] < foilLab[0] - 8 && chroma < 10;
      // Filled capsules/tablets score high on luminance or chroma contrast without falling into dark gray cavity shadow
      const signal = isDarkNeutralHole
        ? meanLab[0] - 24
        : meanLab[0] + chroma * 1.45 + Math.max(0, foilDelta - 14) * 0.4;

      stats.push({ r, c, cx: center.x, cy: center.y, signal, foilDelta });
    }
  }

  const signals = stats.map((s) => s.signal);
  const minSig = Math.min(...signals);
  const maxSig = Math.max(...signals);
  const spread = maxSig - minSig;
  const sensAdj = clamp(options.sensitivityOffset ?? 0, -50, 50) * 0.25;

  let cells: boolean[];
  if (spread > 14) {
    // 1D 2-means cluster split between empty cavities (low signal) and filled pockets (high signal)
    let low = minSig;
    let high = maxSig;
    for (let iter = 0; iter < 8; iter += 1) {
      const mid = (low + high) / 2;
      let sumLow = 0;
      let countLow = 0;
      let sumHigh = 0;
      let countHigh = 0;
      for (const s of signals) {
        if (s < mid) {
          sumLow += s;
          countLow += 1;
        } else {
          sumHigh += s;
          countHigh += 1;
        }
      }
      if (countLow > 0) low = sumLow / countLow;
      if (countHigh > 0) high = sumHigh / countHigh;
    }
    const splitThresh = (low + high) / 2 - sensAdj;
    cells = stats.map((s) => s.signal >= splitThresh);
  } else {
    const medianDelta = medianOf(stats.map((s) => s.foilDelta));
    const allFilled = medianDelta > 7 - sensAdj * 0.2;
    cells = stats.map(() => allFilled);
  }

  const points: PillPoint[] = [];
  let idCounter = 1;
  for (let i = 0; i < stats.length; i += 1) {
    if (!cells[i]) continue;
    const st = stats[i]!;
    points.push({
      id: idCounter++,
      x: Math.round(st.cx),
      y: Math.round(st.cy),
      isManual: false,
    });
  }

  return {
    grid: { rows, cols, corners, cells },
    points,
  };
}

function rgbToHex(r: number, g: number, b: number): string {
  const hex = (n: number) => clamp(Math.round(n), 0, 255).toString(16).padStart(2, '0');
  return `#${hex(r)}${hex(g)}${hex(b)}`;
}

function labelForAppearanceCluster(lab: readonly [number, number, number]): string {
  const [l, a, b] = lab;
  const chroma = Math.hypot(a, b);
  if (chroma < 14) {
    if (l >= 82) return '浅白药粒';
    if (l <= 45) return '深色药粒';
    return '灰褐药粒';
  }
  const hue = (Math.atan2(b, a) * 180) / Math.PI;
  const normHue = hue < 0 ? hue + 360 : hue;
  if (normHue >= 330 || normHue < 25) return '红色药粒';
  if (normHue >= 25 && normHue < 62) return l < 60 ? '棕橙药粒' : '橙色药粒';
  if (normHue >= 62 && normHue < 110) return '黄色药粒';
  if (normHue >= 110 && normHue < 180) return '绿色药粒';
  if (normHue >= 180 && normHue < 265) return '蓝色药粒';
  return '紫粉药粒';
}

/**
 * Group detected pills by 5x5 local Lab median color so mixed regimens surface a lightweight
 * appearance summary when 2+ visually distinct types are present. Returns [] if uniform.
 */
export function clusterPillAppearances(
  imgData: ImageData,
  points: readonly PillPoint[],
): PillAppearanceCluster[] {
  if (!points || points.length < 2 || imgData.width <= 0 || imgData.height <= 0) {
    return [];
  }

  const w = imgData.width;
  const h = imgData.height;
  const data = imgData.data;

  interface ClusterAccum {
    sumL: number;
    sumA: number;
    sumB: number;
    sumR: number;
    sumG: number;
    sumBlue: number;
    pointIds: number[];
    meanLab: [number, number, number];
  }

  const clusters: ClusterAccum[] = [];
  const MERGE_DELTA_E = 22;

  for (const pt of points) {
    const cx = clamp(Math.round(pt.x), 0, w - 1);
    const cy = clamp(Math.round(pt.y), 0, h - 1);
    const rs: number[] = [];
    const gs: number[] = [];
    const bs: number[] = [];
    for (let dy = -2; dy <= 2; dy += 1) {
      const y = clamp(cy + dy, 0, h - 1);
      for (let dx = -2; dx <= 2; dx += 1) {
        const x = clamp(cx + dx, 0, w - 1);
        const off = (y * w + x) * 4;
        rs.push(data[off]!);
        gs.push(data[off + 1]!);
        bs.push(data[off + 2]!);
      }
    }
    const mr = medianOf(rs);
    const mg = medianOf(gs);
    const mb = medianOf(bs);
    const lab = rgbToLab(mr, mg, mb);

    let bestCluster: ClusterAccum | null = null;
    let bestDist = Infinity;
    for (const c of clusters) {
      const d = labDistance(lab, c.meanLab);
      if (d <= MERGE_DELTA_E && d < bestDist) {
        bestDist = d;
        bestCluster = c;
      }
    }

    if (bestCluster) {
      bestCluster.pointIds.push(pt.id);
      bestCluster.sumL += lab[0];
      bestCluster.sumA += lab[1];
      bestCluster.sumB += lab[2];
      bestCluster.sumR += mr;
      bestCluster.sumG += mg;
      bestCluster.sumBlue += mb;
      const n = bestCluster.pointIds.length;
      bestCluster.meanLab = [
        bestCluster.sumL / n,
        bestCluster.sumA / n,
        bestCluster.sumB / n,
      ];
    } else {
      clusters.push({
        sumL: lab[0],
        sumA: lab[1],
        sumB: lab[2],
        sumR: mr,
        sumG: mg,
        sumBlue: mb,
        pointIds: [pt.id],
        meanLab: lab,
      });
    }
  }

  if (clusters.length < 2) {
    return [];
  }

  const sorted = [...clusters].sort((a, b) => b.pointIds.length - a.pointIds.length);
  const labelCounts = new Map<string, number>();

  return sorted.map((c) => {
    const n = c.pointIds.length;
    const baseLabel = labelForAppearanceCluster(c.meanLab);
    const seen = (labelCounts.get(baseLabel) ?? 0) + 1;
    labelCounts.set(baseLabel, seen);
    const label = seen > 1 ? `${baseLabel}${seen}` : baseLabel;
    return {
      label,
      count: n,
      swatch: rgbToHex(c.sumR / n, c.sumG / n, c.sumBlue / n),
      pointIds: c.pointIds,
    };
  });
}
