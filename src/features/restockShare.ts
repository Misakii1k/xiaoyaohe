import { roundStock, type RestockPlanResult, type RestockRecommendation } from './inventory';

function formatNum(value: number): string {
  return Number.isInteger(value) ? String(value) : String(roundStock(value));
}

export function formatRestockBuyHeadline(item: RestockRecommendation, targetDays: number): string {
  const pkgUnit = item.packageUnit || '盒';
  if (item.recommendedPackages != null && item.packageQuantity != null) {
    return `建议买 ${item.recommendedPackages} ${pkgUnit}`;
  }
  if (item.recommendedQuantity != null) {
    return `建议买 ${formatNum(item.recommendedQuantity)}${item.unit}`;
  }
  return item.dailyConsumption > 0 ? `按 ${targetDays} 天补购` : '按需补购';
}

export function formatRestockBuySubline(item: RestockRecommendation, targetDays: number): string {
  if (item.recommendedPackages != null && item.packageQuantity != null && item.recommendedQuantity != null) {
    const total = item.recommendedPackageTotal ?? roundStock(item.recommendedPackages * item.packageQuantity);
    return `缺口 ${formatNum(item.recommendedQuantity)}${item.unit} · 约 ${formatNum(total)}${item.unit}`;
  }
  if (item.recommendedQuantity != null && item.dailyConsumption > 0) {
    return `按备足 ${targetDays} 天核算`;
  }
  return item.dailyConsumption > 0 ? `需补足 ${targetDays} 天` : '无固定日耗';
}

export function formatRestockBadge(item: RestockRecommendation): { label: string; tone: 'danger' | 'warn' } {
  if (item.urgency === 'expired') return { label: '已过期需换', tone: 'danger' };
  if (item.urgency === 'empty') return { label: '已用完', tone: 'danger' };
  if (item.daysLeft != null && item.daysLeft <= 0) return { label: '不足 1 天', tone: 'danger' };
  if (item.daysLeft != null && item.daysLeft <= 3) return { label: `仅剩 ${item.daysLeft} 天`, tone: 'danger' };
  if (item.urgency === 'expiring') {
    return {
      label: item.daysUntilExpiry != null ? `${item.daysUntilExpiry} 天后过期` : '临期需换',
      tone: 'warn',
    };
  }
  if (item.daysLeft != null) return { label: `约剩 ${item.daysLeft} 天`, tone: 'warn' };
  return { label: '低于预警', tone: 'warn' };
}

/** 生成用于系统分享 / 微信粘贴的「需购买清单」纯文本，复用 calculateRestockPlan 核算结果。 */
export function buildRestockShareText(plan: RestockPlanResult): string {
  const header = `【小药盒·购药对账清单】${plan.today}（备药 ${plan.targetDays} 天）`;
  if (plan.needToBuy.length === 0) {
    const lines = [
      header,
      '',
      `现有常服药品余量充足，暂不需要购买（按 ${plan.targetDays} 天核算）。`,
    ];
    if (plan.uncalculated.length > 0) {
      lines.push(
        '',
        `提醒：${plan.uncalculated.map((u) => `${u.medName}（${u.reason}）`).join('、')} 暂无法自动核算。`,
      );
    }
    return lines.join('\n');
  }

  const rows = plan.needToBuy.map((item) => {
    const spec = item.dosageText ? `（${item.dosageText}）` : '';
    const pkgUnit = item.packageUnit || '盒';
    const buyMain = formatRestockBuyHeadline(item, plan.targetDays);
    const buyExtra = item.recommendedPackages != null && item.packageQuantity != null && item.recommendedQuantity != null
      ? `（约补 ${formatNum(item.recommendedQuantity)}${item.unit}，每${pkgUnit} ${formatNum(item.packageQuantity)}${item.unit}）`
      : '';
    const remainText = item.remaining != null ? `${formatNum(item.remaining)}${item.unit}` : '未录入库存';
    const dailyText = item.dailyConsumption > 0 ? `${formatNum(item.dailyConsumption)}${item.unit}/天` : '按需/无日耗';
    const reasonText = item.reasons.join('、');
    return `□ ${item.medName}${spec}：${buyMain}${buyExtra}\n  现余 ${remainText}｜日耗 ${dailyText}｜${reasonText}`;
  });

  const sections = [
    header,
    `共需购买 ${plan.needToBuy.length} 种药品：`,
    '',
    rows.join('\n'),
  ];

  if (plan.uncalculated.length > 0) {
    sections.push(
      '',
      `注：${plan.uncalculated.map((u) => `${u.medName}（${u.reason}）`).join('、')} 缺少库存或排程，未计入本次核算。`,
    );
  }
  return sections.join('\n');
}

/* ------------------------------------------------------------------ *
 * 图片卡片：药房小票（方案一）
 * 冷灰石台面上放一张暖白小票，撕口、印章、勾选框与条形码共同构成
 * 「拿着这张单子去药店」的实物感。纯 Canvas 2D 绘制，离线可用。
 * ------------------------------------------------------------------ */

const SANS = '"Noto Sans SC", "Noto Sans CJK SC", "PingFang SC", "Microsoft YaHei", system-ui, sans-serif';
const MONO = '"Cascadia Mono", "Consolas", "SFMono-Regular", "Roboto Mono", ui-monospace, monospace';

const C = {
  paper: '#FFFBF2',
  ink: '#241F1A',
  softInk: '#3A322A',
  muted: '#7C6F5F',
  line: '#D8CCB8',
  red: '#A83A2B',
  check: '#B9A98F',
  caption: '#5F6B62',
  barcode: '#2B241C',
};

const F = {
  mark: `800 26px ${SANS}`,
  latin: `700 14px ${MONO}`,
  no: `600 15px ${MONO}`,
  title: `900 58px ${SANS}`,
  latinSub: `600 13px ${MONO}`,
  metaLabel: `500 13px ${SANS}`,
  metaValue: `600 19px ${MONO}`,
  big: `700 118px ${MONO}`,
  bigLabel: `600 24px ${SANS}`,
  colhead: `500 13px ${SANS}`,
  name: `700 33px ${SANS}`,
  spec: `400 16px ${MONO}`,
  badge: `700 16px ${SANS}`,
  remain: `600 20px ${MONO}`,
  remainSub: `400 14px ${SANS}`,
  buy: `700 31px ${MONO}`,
  buySub: `400 14px ${SANS}`,
  totalLabel: `600 20px ${SANS}`,
  totalValue: `700 46px ${MONO}`,
  totalSub: `400 14px ${SANS}`,
  note: `400 14px ${SANS}`,
  footer: `400 13px ${SANS}`,
  caption: `500 19px ${SANS}`,
  emptyTitle: `700 24px ${SANS}`,
  emptySub: `400 16px ${SANS}`,
};

const CANVAS_W = 1080;
const PAPER_W = 880;
const PAPER_X = (CANVAS_W - PAPER_W) / 2;
const PAD_X = 54;
const PAD_TOP = 48;
const PAD_BOTTOM = 42;
const CONTENT_W = PAPER_W - PAD_X * 2;
const CHECK_W = 40;
const COL_GAP = 12;
const NAME_W = CONTENT_W - CHECK_W - COL_GAP * 3 - 150 - 176;
const REMAIN_X = CHECK_W + COL_GAP + NAME_W + COL_GAP + 150;
const BUY_X = CONTENT_W;
const NAME_LINE_H = 39.6;
const ROW_PAD_Y = 19;
const CARD_SCALE = 1.5;
const MIN_HEIGHT = 1350;

interface DrawTextOptions {
  font: string;
  color: string;
  align?: CanvasTextAlign;
  baseline?: CanvasTextBaseline;
  tracking?: number;
}

function drawText(
  ctx: CanvasRenderingContext2D,
  text: string,
  x: number,
  y: number,
  opts: DrawTextOptions,
): void {
  ctx.font = opts.font;
  ctx.fillStyle = opts.color;
  ctx.textAlign = opts.align ?? 'left';
  ctx.textBaseline = opts.baseline ?? 'alphabetic';
  const tracking = opts.tracking ?? 0;
  if (!tracking) {
    ctx.fillText(text, x, y);
    return;
  }
  const chars = Array.from(text);
  const widths = chars.map((ch) => ctx.measureText(ch).width);
  const total = widths.reduce((sum, w) => sum + w, 0) + tracking * Math.max(0, chars.length - 1);
  let cursor = opts.align === 'right' ? x - total : opts.align === 'center' ? x - total / 2 : x;
  ctx.textAlign = 'left';
  chars.forEach((ch, index) => {
    ctx.fillText(ch, cursor, y);
    cursor += (widths[index] ?? 0) + tracking;
  });
}

function measureTracked(ctx: CanvasRenderingContext2D, text: string, font: string, tracking: number): number {
  ctx.font = font;
  return Array.from(text).reduce((sum, ch) => sum + ctx.measureText(ch).width, 0)
    + tracking * Math.max(0, Array.from(text).length - 1);
}

function line(ctx: CanvasRenderingContext2D, x1: number, y1: number, x2: number, y2: number): void {
  ctx.beginPath();
  ctx.moveTo(x1, y1);
  ctx.lineTo(x2, y2);
  ctx.stroke();
}

function wrapChineseText(
  ctx: CanvasRenderingContext2D,
  text: string,
  maxWidth: number,
): string[] {
  if (!text) return [];
  const lines: string[] = [];
  let current = '';
  for (const ch of Array.from(text)) {
    const candidate = current + ch;
    if (ctx.measureText(candidate).width > maxWidth && current.length > 0) {
      lines.push(current);
      current = ch;
    } else {
      current = candidate;
    }
  }
  if (current) lines.push(current);
  return lines;
}

function truncateText(ctx: CanvasRenderingContext2D, text: string, maxWidth: number): string {
  if (ctx.measureText(text).width <= maxWidth) return text;
  let out = '';
  for (const ch of Array.from(text)) {
    if (ctx.measureText(`${out}${ch}…`).width > maxWidth) break;
    out += ch;
  }
  return `${out}…`;
}

function balanceWrappedLines(lines: string[]): string[] {
  if (lines.length < 2) return lines;
  const result = [...lines];
  const lastIndex = result.length - 1;
  const lastChars = Array.from(result[lastIndex] ?? '');
  if (lastChars.length > 3) return result;
  const prevChars = Array.from(result[lastIndex - 1] ?? '');
  const move = Math.ceil((prevChars.length - lastChars.length) / 2);
  if (move <= 0 || prevChars.length - move < 4) return result;
  const moved = prevChars.splice(prevChars.length - move);
  result[lastIndex - 1] = prevChars.join('');
  result[lastIndex] = moved.join('') + lastChars.join('');
  return result;
}

function drawRoundedRect(
  ctx: CanvasRenderingContext2D,
  x: number,
  y: number,
  w: number,
  h: number,
  r: number,
): void {
  const radius = Math.min(r, w / 2, h / 2);
  ctx.beginPath();
  ctx.moveTo(x + radius, y);
  ctx.arcTo(x + w, y, x + w, y + h, radius);
  ctx.arcTo(x + w, y + h, x, y + h, radius);
  ctx.arcTo(x, y + h, x, y, radius);
  ctx.arcTo(x, y, x + w, y, radius);
  ctx.closePath();
}

interface ReceiptRow {
  item: RestockRecommendation;
  nameLines: string[];
  spec: string;
  badge: string;
  remainMain: string;
  remainSub: string;
  buyMain: string;
  buySub: string;
  height: number;
}

function buildRow(ctx: CanvasRenderingContext2D, item: RestockRecommendation, targetDays: number): ReceiptRow {
  ctx.font = F.name;
  const nameLines = balanceWrappedLines(wrapChineseText(ctx, item.medName, NAME_W));
  const badge = formatRestockBadge(item).label;

  const pkgUnit = item.packageUnit || '盒';
  const specParts: string[] = [];
  if (item.dosageText) specParts.push(item.dosageText);
  if (item.packageQuantity != null) specParts.push(`${formatNum(item.packageQuantity)}${item.unit}/${pkgUnit}`);
  const spec = specParts.join(' · ');

  const remainMain = item.remaining != null ? `${formatNum(item.remaining)}${item.unit}` : '未录库存';
  const remainSub = item.dailyConsumption > 0
    ? `日耗 ${formatNum(item.dailyConsumption)}${item.unit}`
    : item.remaining != null && item.remaining > 0
      ? '备用药'
      : '无固定日耗';

  const buyMain = item.recommendedPackages != null
    ? `${formatNum(item.recommendedPackages)} ${pkgUnit}`
    : item.recommendedQuantity != null
      ? `${formatNum(item.recommendedQuantity)}${item.unit}`
      : '按需补购';
  let buySub = '';
  if (item.urgency === 'expired') {
    buySub = '过期更换';
  } else if (item.urgency === 'expiring') {
    buySub = '临期更换';
  } else if (item.recommendedPackages != null && item.recommendedQuantity != null) {
    buySub = `缺口 ${formatNum(item.recommendedQuantity)}${item.unit}`;
  } else if (item.dailyConsumption > 0) {
    buySub = `按 ${targetDays} 天补购`;
  } else {
    buySub = '按需补购';
  }

  const nameBlockH = nameLines.length * NAME_LINE_H + 8 + 19.2;
  const contentH = Math.max(nameBlockH, 55.8, 45.8);
  return {
    item,
    nameLines: nameLines.length > 0 ? nameLines : [item.medName],
    spec,
    badge,
    remainMain,
    remainSub,
    buyMain,
    buySub,
    height: contentH + ROW_PAD_Y * 2 + 1,
  };
}

function drawBackground(ctx: CanvasRenderingContext2D, width: number, height: number): void {
  const base = ctx.createLinearGradient(width * 0.16, 0, width * 0.84, height);
  base.addColorStop(0, '#EDEFEB');
  base.addColorStop(1, '#D7DBD5');
  ctx.fillStyle = base;
  ctx.fillRect(0, 0, width, height);

  const halo = ctx.createRadialGradient(width / 2, height * 0.08, 0, width / 2, height * 0.08, 900);
  halo.addColorStop(0, 'rgba(241,243,239,0.95)');
  halo.addColorStop(0.62, 'rgba(241,243,239,0)');
  ctx.fillStyle = halo;
  ctx.fillRect(0, 0, width, height);

  const glow = ctx.createRadialGradient(width / 2, height * 0.42, 0, width / 2, height * 0.42, 620);
  glow.addColorStop(0, 'rgba(255,255,255,0.22)');
  glow.addColorStop(1, 'rgba(255,255,255,0)');
  ctx.fillStyle = glow;
  ctx.fillRect(0, 0, width, height);
}

function drawPaperTexture(ctx: CanvasRenderingContext2D, paperY: number, paperH: number): void {
  ctx.strokeStyle = 'rgba(160,140,110,0.035)';
  ctx.lineWidth = 0.5;
  for (let y = paperY + 12; y < paperY + paperH; y += 5) {
    line(ctx, PAPER_X + 1, y, PAPER_X + PAPER_W - 1, y);
  }
}

function drawTornEdge(
  ctx: CanvasRenderingContext2D,
  paperY: number,
  teeth: string[],
): void {
  ctx.save();
  for (let i = 0; i < teeth.length; i += 1) {
    ctx.fillStyle = teeth[i] ?? '#E9ECE7';
    ctx.fillRect(PAPER_X + i * 20, paperY, 10, 10);
  }
  ctx.restore();
}

function drawBarcode(ctx: CanvasRenderingContext2D, x: number, y: number, w: number, h: number): void {
  const pattern = [2, 1, 1, 2, 1, 3, 1, 1, 2, 2, 1, 1, 3, 1, 2, 1, 1, 3, 2, 1, 1, 2, 3, 1, 1, 2, 1, 1, 3, 2, 1, 2, 1, 1, 2, 1, 3, 1, 1, 2];
  ctx.save();
  ctx.globalAlpha = 0.85;
  ctx.fillStyle = C.barcode;
  let cursor = x;
  let index = 0;
  while (cursor < x + w) {
    const bar = pattern[index % pattern.length] ?? 1;
    if (index % 2 === 0) ctx.fillRect(cursor, y, Math.min(bar, x + w - cursor), h);
    cursor += bar + 1;
    index += 1;
  }
  ctx.restore();
}

function drawStamp(ctx: CanvasRenderingContext2D, cx: number, cy: number, count: number): void {
  ctx.save();
  ctx.translate(cx, cy);
  ctx.rotate((-11 * Math.PI) / 180);
  ctx.strokeStyle = 'rgba(168,58,43,0.78)';
  ctx.lineWidth = 4;
  ctx.beginPath();
  ctx.arc(0, 0, 69, 0, Math.PI * 2);
  ctx.stroke();
  ctx.lineWidth = 1.5;
  ctx.beginPath();
  ctx.arc(0, 0, 60, 0, Math.PI * 2);
  ctx.stroke();

  drawText(ctx, count === 0 ? '库存' : '待购', 0, count === 0 ? -14 : -22, {
    font: `700 20px ${SANS}`,
    color: 'rgba(168,58,43,0.88)',
    align: 'center',
    baseline: 'middle',
    tracking: count === 0 ? 4 : 6,
  });
  drawText(ctx, count === 0 ? '充足' : `${count} 种`, 0, 18, {
    font: count === 0 ? `700 24px ${SANS}` : `700 30px ${MONO}`,
    color: 'rgba(168,58,43,0.88)',
    align: 'center',
    baseline: 'middle',
    tracking: count === 0 ? 3 : 1,
  });
  ctx.restore();
}

/** 纯 Canvas 2D 绘制药房小票风格的高清购药对账单，不依赖外部截屏库。 */
export function renderRestockCardCanvas(plan: RestockPlanResult): HTMLCanvasElement {
  const measureCanvas = document.createElement('canvas');
  const measureCtx = measureCanvas.getContext('2d');
  const canvas = document.createElement('canvas');
  if (!measureCtx) {
    canvas.width = CANVAS_W;
    canvas.height = MIN_HEIGHT;
    return canvas;
  }

  const rows = plan.needToBuy.map((item) => buildRow(measureCtx, item, plan.targetDays));

  measureCtx.font = F.note;
  const uncalcText = plan.uncalculated.length > 0
    ? `${plan.uncalculated.map((u) => {
      const reason = u.reason.trim();
      const joiner = /^(缺少|无|未)/.test(reason) ? '' : '：';
      return `${u.medName}${joiner}${reason}`;
    }).join('、')}，未计入本次核算。`
    : '';
  const noteLines = uncalcText ? wrapChineseText(measureCtx, uncalcText, CONTENT_W) : [];

  const allPackages = plan.needToBuy.length > 0 && plan.needToBuy.every((item) => item.recommendedPackages != null);
  const packageTotal = allPackages
    ? plan.needToBuy.reduce((sum, item) => sum + (item.recommendedPackages ?? 0), 0)
    : null;

  // 逐段累加纸面高度，保证多药时整张小票自然变长，不裁切。
  let contentH = PAD_TOP;
  contentH += 30; // 品牌行
  contentH += 22 + 64; // 标题
  contentH += 19 + 2 + 19; // 虚线
  contentH += 50; // 四列 meta
  contentH += 18 + 138; // 大数字与印章
  contentH += 19 + 2 + 19; // 虚线
  contentH += 29; // 列头
  const rowsHeight = rows.length > 0
    ? rows.reduce((sum, row) => sum + row.height, 0)
    : 150;
  contentH += rowsHeight;
  contentH += 6 + 3 + 16 + 66; // 合计
  if (noteLines.length > 0) contentH += 12 + noteLines.length * 22.4;
  contentH += 16 + 14 + 42; // 页脚
  const paperH = contentH + PAD_BOTTOM;

  const captionH = 27;
  const frameH = Math.max(MIN_HEIGHT, Math.ceil(paperH + 34 + captionH + 96));
  const paperY = Math.round((frameH - (paperH + 34 + captionH)) / 2);

  canvas.width = Math.round(CANVAS_W * CARD_SCALE);
  canvas.height = Math.round(frameH * CARD_SCALE);
  const ctx = canvas.getContext('2d')!;
  ctx.scale(CARD_SCALE, CARD_SCALE);

  drawBackground(ctx, CANVAS_W, frameH);

  // 在纸面上方采样台面颜色，作为撕口缺口的填充色，避免出现生硬的色块。
  const teeth: string[] = [];
  try {
    const strip = ctx.getImageData(
      Math.round(PAPER_X * CARD_SCALE),
      Math.round(paperY * CARD_SCALE),
      Math.round(PAPER_W * CARD_SCALE),
      1,
    ).data;
    for (let x = 0; x < PAPER_W; x += 20) {
      const offset = Math.round(x * CARD_SCALE) * 4;
      teeth.push(`rgb(${strip[offset]},${strip[offset + 1]},${strip[offset + 2]})`);
    }
  } catch {
    for (let x = 0; x < PAPER_W; x += 20) teeth.push('#E9ECE7');
  }

  // 双层投影：远处一层大而淡，近处一层小而实。
  ctx.save();
  ctx.shadowColor = 'rgba(43,52,46,0.18)';
  ctx.shadowBlur = 60;
  ctx.shadowOffsetY = 26;
  ctx.fillStyle = C.paper;
  ctx.fillRect(PAPER_X, paperY, PAPER_W, paperH);
  ctx.restore();
  ctx.save();
  ctx.shadowColor = 'rgba(43,52,46,0.09)';
  ctx.shadowBlur = 14;
  ctx.shadowOffsetY = 4;
  ctx.fillStyle = C.paper;
  ctx.fillRect(PAPER_X, paperY, PAPER_W, paperH);
  ctx.restore();

  drawPaperTexture(ctx, paperY, paperH);
  drawTornEdge(ctx, paperY, teeth);

  const x = PAPER_X + PAD_X;
  const right = x + CONTENT_W;
  let y = paperY + PAD_TOP;

  // 品牌行
  const markBaseline = y + 23;
  drawText(ctx, '小药盒', x, markBaseline, {
    font: F.mark,
    color: C.ink,
    tracking: 4.2,
  });
  const markW = measureTracked(ctx, '小药盒', F.mark, 4.2);
  drawText(ctx, 'XIAOYAOHE', x + markW + 14, markBaseline - 1, {
    font: F.latin,
    color: C.muted,
    tracking: 4.8,
  });
  drawText(ctx, `NO. ${plan.today.replace(/-/g, '')}`, right, markBaseline - 1, {
    font: F.no,
    color: C.muted,
    align: 'right',
    tracking: 1.8,
  });
  y += 30;

  // 标题
  y += 22;
  drawText(ctx, '购药对账单', x, y, {
    font: F.title,
    color: C.ink,
    baseline: 'top',
    tracking: 3.5,
  });
  drawText(ctx, 'RESTOCK LIST', right, y + 55, {
    font: F.latinSub,
    color: C.muted,
    align: 'right',
    tracking: 5.4,
  });
  y += 64;

  // 虚线
  y += 19;
  ctx.strokeStyle = C.line;
  ctx.lineWidth = 2;
  ctx.setLineDash([8, 7]);
  line(ctx, x, y, right, y);
  ctx.setLineDash([]);
  y += 2 + 19;

  // 四列 meta
  const metaY = y;
  const metaW = CONTENT_W / 4;
  const metaValues = [
    { label: '对账日期', value: plan.today, red: false },
    { label: '备药周期', value: `${plan.targetDays} 天`, red: false },
    { label: '需购药品', value: `${plan.needToBuy.length} 种`, red: plan.needToBuy.length > 0 },
    { label: '库存充足', value: `${plan.sufficient.length} 种`, red: false },
  ];
  metaValues.forEach((meta, index) => {
    const colX = x + metaW * index + (index === 0 ? 0 : 18);
    if (index > 0) {
      ctx.strokeStyle = C.line;
      ctx.lineWidth = 1;
      line(ctx, x + metaW * index, metaY, x + metaW * index, metaY + 50);
    }
    drawText(ctx, meta.label, colX, metaY + 13, {
      font: F.metaLabel,
      color: C.muted,
      tracking: 1.6,
    });
    drawText(ctx, meta.value, colX, metaY + 45, {
      font: F.metaValue,
      color: meta.red ? C.red : C.ink,
    });
  });
  y += 50;

  // 大数字与印章
  y += 18;
  const countText = String(plan.needToBuy.length).padStart(2, '0');
  const bigW = measureTracked(ctx, countText, F.big, -8);
  drawText(ctx, countText, x, y + 111, {
    font: F.big,
    color: C.ink,
    tracking: -8,
  });
  const labelLines = plan.needToBuy.length > 0 ? ['种药品', '需要补购'] : ['种药品', '暂不用买'];
  labelLines.forEach((label, index) => {
    drawText(ctx, label, x + bigW + 18, y + 40 + index * 36, {
      font: F.bigLabel,
      color: C.softInk,
      baseline: 'top',
      tracking: 1.4,
    });
  });
  drawStamp(ctx, right - 75, y + 69, plan.needToBuy.length);
  y += 138;

  // 第二条虚线
  y += 19;
  ctx.strokeStyle = C.line;
  ctx.lineWidth = 2;
  ctx.setLineDash([8, 7]);
  line(ctx, x, y, right, y);
  ctx.setLineDash([]);
  y += 2 + 19;

  // 列头
  const colY = y;
  drawText(ctx, '品名 / 规格', x + CHECK_W + COL_GAP + NAME_W, colY + 13, {
    font: F.colhead,
    color: C.muted,
    align: 'right',
    tracking: 2.6,
  });
  drawText(ctx, '余量', x + REMAIN_X, colY + 13, {
    font: F.colhead,
    color: C.muted,
    align: 'right',
    tracking: 2.6,
  });
  drawText(ctx, '购买建议', x + BUY_X, colY + 13, {
    font: F.colhead,
    color: C.muted,
    align: 'right',
    tracking: 2.6,
  });
  y += 18;
  ctx.strokeStyle = C.line;
  ctx.lineWidth = 1;
  line(ctx, x, y + 10, right, y + 10);
  y += 11;

  // 账目行
  if (rows.length === 0) {
    const emptyH = 150;
    drawText(ctx, '所有常服药品余量充足', x + CONTENT_W / 2, y + 58, {
      font: F.emptyTitle,
      color: C.ink,
      align: 'center',
      baseline: 'top',
    });
    drawText(ctx, `按备足 ${plan.targetDays} 天核算，暂不需要补购`, x + CONTENT_W / 2, y + 98, {
      font: F.emptySub,
      color: C.muted,
      align: 'center',
      baseline: 'top',
    });
    y += emptyH;
  } else {
    for (const row of rows) {
      const rowTop = y;
      const nameTop = rowTop + ROW_PAD_Y;
      const nameBlockH = row.nameLines.length * NAME_LINE_H + 8 + 19.2;

      // 勾选框
      drawRoundedRect(ctx, x, rowTop + (row.height - 1) / 2 - 12, 24, 24, 4);
      ctx.fillStyle = 'rgba(255,255,255,0.6)';
      ctx.fill();
      ctx.lineWidth = 2;
      ctx.strokeStyle = C.check;
      ctx.stroke();

      // 品名与规格
      ctx.font = F.name;
      row.nameLines.forEach((text, index) => {
        drawText(ctx, text, x + CHECK_W + COL_GAP, nameTop + index * NAME_LINE_H, {
          font: F.name,
          color: C.ink,
          baseline: 'top',
        });
      });
      const specY = nameTop + nameBlockH - 19.2;
      ctx.font = F.badge;
      const badgeW = ctx.measureText(row.badge).width;
      const nameX = x + CHECK_W + COL_GAP;
      if (row.spec) {
        ctx.font = F.spec;
        const specText = truncateText(ctx, row.spec, Math.max(0, NAME_W - badgeW - 12));
        drawText(ctx, specText, nameX, specY, {
          font: F.spec,
          color: C.muted,
          baseline: 'top',
        });
        const specW = ctx.measureText(specText).width;
        drawText(ctx, row.badge, nameX + specW + 12, specY - 1, {
          font: F.badge,
          color: C.red,
          baseline: 'top',
        });
      } else {
        drawText(ctx, row.badge, nameX, specY - 1, {
          font: F.badge,
          color: C.red,
          baseline: 'top',
        });
      }

      // 余量
      const remainTop = rowTop + (row.height - 1 - 45.8) / 2;
      drawText(ctx, row.remainMain, x + REMAIN_X, remainTop, {
        font: F.remain,
        color: C.ink,
        align: 'right',
        baseline: 'top',
      });
      drawText(ctx, row.remainSub, x + REMAIN_X, remainTop + 29, {
        font: F.remainSub,
        color: C.muted,
        align: 'right',
        baseline: 'top',
      });

      // 购买建议
      const buyTop = rowTop + (row.height - 1 - 55.8) / 2;
      drawText(ctx, row.buyMain, x + BUY_X, buyTop, {
        font: F.buy,
        color: C.red,
        align: 'right',
        baseline: 'top',
      });
      drawText(ctx, row.buySub, x + BUY_X, buyTop + 39, {
        font: F.buySub,
        color: C.muted,
        align: 'right',
        baseline: 'top',
      });

      // 点状分隔线
      y += row.height - 1;
      ctx.strokeStyle = '#CDBFA9';
      ctx.lineWidth = 1;
      ctx.setLineDash([2, 3]);
      line(ctx, x, y, right, y);
      ctx.setLineDash([]);
      y += 1;
    }
  }

  // 合计
  y += 6;
  ctx.strokeStyle = C.line;
  ctx.lineWidth = 1;
  line(ctx, x, y, right, y);
  line(ctx, x, y + 2, right, y + 2);
  y += 3 + 16;
  const totalTop = y;
  drawText(ctx, '合计需购', x, totalTop + 24, {
    font: F.totalLabel,
    color: C.softInk,
    tracking: 3.6,
  });
  const totalValue = packageTotal != null ? `${formatNum(packageTotal)} 盒` : `${plan.needToBuy.length} 种`;
  drawText(ctx, totalValue, right, totalTop + 40, {
    font: F.totalValue,
    color: C.ink,
    align: 'right',
  });
  const totalSub = plan.needToBuy.length > 0
    ? `${plan.needToBuy.length} 种药品 · 库存充足 ${plan.sufficient.length} 种`
    : `按备足 ${plan.targetDays} 天核算 · 库存充足 ${plan.sufficient.length} 种`;
  drawText(ctx, totalSub, right, totalTop + 62, {
    font: F.totalSub,
    color: C.muted,
    align: 'right',
    tracking: 0.8,
  });
  y = totalTop + 66;

  // 未核算提醒
  if (noteLines.length > 0) {
    y += 12;
    noteLines.forEach((text, index) => {
      drawText(ctx, text, x, y + index * 22.4, {
        font: F.note,
        color: C.muted,
        baseline: 'top',
      });
    });
    y += noteLines.length * 22.4;
  }

  // 页脚
  y += 16 + 14;
  drawBarcode(ctx, x, y, 270, 42);
  drawText(ctx, '由「小药盒」生成 · 购药前请核对处方', right, y + 1, {
    font: F.footer,
    color: C.muted,
    align: 'right',
    baseline: 'top',
  });
  drawText(ctx, `与实际包装规格 · ${plan.today.replace(/-/g, '.')}`, right, y + 22, {
    font: F.footer,
    color: C.muted,
    align: 'right',
    baseline: 'top',
  });

  // 台面下方说明
  drawText(ctx, '截图或打印 · 拿着这张单子去药店照着买', CANVAS_W / 2, paperY + paperH + 34, {
    font: F.caption,
    color: C.caption,
    align: 'center',
    baseline: 'top',
    tracking: 2.6,
  });

  return canvas;
}

export async function renderRestockCardPng(
  plan: RestockPlanResult,
): Promise<{ blob: Blob; dataUrl: string; filename: string }> {
  const canvas = renderRestockCardCanvas(plan);
  const dataUrl = canvas.toDataURL('image/png');
  const blob = await new Promise<Blob>((resolve, reject) => {
    canvas.toBlob((result) => {
      if (result) resolve(result);
      else reject(new Error('生成对账图片失败'));
    }, 'image/png');
  });
  return {
    blob,
    dataUrl,
    filename: `小药盒-购药对账单-${plan.today}-${plan.targetDays}天.png`,
  };
}
