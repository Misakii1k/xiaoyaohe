import { roundStock, type RestockPlanResult, type RestockRecommendation } from './inventory';

function formatNum(value: number): string {
  return Number.isInteger(value) ? String(value) : String(roundStock(value));
}

export function formatRestockBuyHeadline(item: RestockRecommendation, targetDays: number): string {
  if (item.recommendedPackages != null && item.packageQuantity != null) {
    return `建议买 ${item.recommendedPackages} 盒`;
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
    const buyMain = formatRestockBuyHeadline(item, plan.targetDays);
    const buyExtra = item.recommendedPackages != null && item.packageQuantity != null && item.recommendedQuantity != null
      ? `（约补 ${formatNum(item.recommendedQuantity)}${item.unit}，每盒 ${formatNum(item.packageQuantity)}${item.unit}）`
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

const FONT_STACK = '"PingFang SC", "Hiragino Sans GB", "Microsoft YaHei", "Noto Sans SC", system-ui, -apple-system, sans-serif';

interface MeasuredRow {
  item: RestockRecommendation;
  height: number;
  detailLine: string;
  expiryLine?: string;
}

/** 用纯 Canvas 2D 绘制高清购药对账卡片，不依赖外部截屏库，离线可用且排版稳定。 */
export function renderRestockCardCanvas(plan: RestockPlanResult): HTMLCanvasElement {
  const logicalWidth = 760;
  const scale = 2;
  const outerPad = 24;
  const cardX = outerPad;
  const cardW = logicalWidth - outerPad * 2;
  const innerPad = 28;
  const contentW = cardW - innerPad * 2;

  const canvas = document.createElement('canvas');
  const measureCtx = canvas.getContext('2d');
  if (!measureCtx) {
    canvas.width = logicalWidth;
    canvas.height = 400;
    return canvas;
  }

  // 1. 预先测算每一行卡片高度与底部提醒行数，避免截断或溢出
  const measuredRows: MeasuredRow[] = plan.needToBuy.map((item) => {
    const remainText = item.remaining != null ? `${formatNum(item.remaining)}${item.unit}` : '未录库存';
    const dailyText = item.dailyConsumption > 0
      ? `日耗 ${formatNum(item.dailyConsumption)}${item.unit}/天`
      : '无固定日耗';
    const daysText = item.daysLeft != null ? ` · 约剩 ${item.daysLeft} 天` : '';
    const detailLine = `现余 ${remainText} · ${dailyText}${daysText}`;
    const expiryLine = item.expiryDate && (item.urgency === 'expired' || item.urgency === 'expiring')
      ? `${item.urgency === 'expired' ? '已过期' : '有效期至'} ${item.expiryDate}`
      : undefined;
    const height = expiryLine ? 108 : 88;
    return { item, height, detailLine, expiryLine };
  });

  measureCtx.font = `500 13px ${FONT_STACK}`;
  const uncalcText = plan.uncalculated.length > 0
    ? `未自动核算（缺少库存或排程）：${plan.uncalculated.map((u) => u.medName).join('、')}`
    : '';
  const uncalcLines = uncalcText ? wrapChineseText(measureCtx, uncalcText, contentW - 28) : [];

  const headerHeight = 148;
  const kpiHeight = 72;
  const sectionGap = 18;
  const rowsTotalHeight = measuredRows.length > 0
    ? measuredRows.reduce((sum, r) => sum + r.height, 0) + Math.max(0, measuredRows.length - 1) * 12
    : 120;
  const uncalcBoxHeight = uncalcLines.length > 0 ? 24 + uncalcLines.length * 20 : 0;
  const footerHeight = 46;

  const cardHeight = innerPad
    + headerHeight
    + kpiHeight
    + sectionGap
    + rowsTotalHeight
    + (uncalcBoxHeight > 0 ? sectionGap + uncalcBoxHeight : 0)
    + sectionGap
    + footerHeight;
  const logicalHeight = cardHeight + outerPad * 2;

  canvas.width = logicalWidth * scale;
  canvas.height = logicalHeight * scale;
  const ctx = canvas.getContext('2d')!;
  ctx.scale(scale, scale);

  // 背景底色（纯净实色微质感，无模糊）
  ctx.fillStyle = '#F3F6FA';
  ctx.fillRect(0, 0, logicalWidth, logicalHeight);

  // 主卡片容器
  drawRoundedRect(ctx, cardX, outerPad, cardW, cardHeight, 24);
  ctx.fillStyle = '#FFFFFF';
  ctx.fill();
  ctx.lineWidth = 1;
  ctx.strokeStyle = '#E2E8F0';
  ctx.stroke();

  // 顶部品牌色细条
  ctx.save();
  drawRoundedRect(ctx, cardX, outerPad, cardW, cardHeight, 24);
  ctx.clip();
  ctx.fillStyle = '#0D9488';
  ctx.fillRect(cardX, outerPad, cardW, 6);
  ctx.restore();

  const contentX = cardX + innerPad;
  let y = outerPad + innerPad + 4;

  // Eyebrow 标签 + 右侧备药周期胶囊
  const eyebrowText = '小药盒 · 购药对账单';
  ctx.font = `700 13px ${FONT_STACK}`;
  const eyebrowW = ctx.measureText(eyebrowText).width + 22;
  drawRoundedRect(ctx, contentX, y, eyebrowW, 28, 14);
  ctx.fillStyle = '#CCFBF1';
  ctx.fill();
  ctx.fillStyle = '#0F766E';
  ctx.textBaseline = 'middle';
  ctx.fillText(eyebrowText, contentX + 11, y + 14.5);

  const horizonText = `按备足 ${plan.targetDays} 天核算`;
  ctx.font = `700 13px ${FONT_STACK}`;
  const horizonW = ctx.measureText(horizonText).width + 24;
  drawRoundedRect(ctx, contentX + contentW - horizonW, y, horizonW, 28, 14);
  ctx.fillStyle = '#EEF2FF';
  ctx.fill();
  ctx.fillStyle = '#4338CA';
  ctx.fillText(horizonText, contentX + contentW - horizonW + 12, y + 14.5);

  y += 46;

  // 主标题
  ctx.font = `800 30px ${FONT_STACK}`;
  ctx.fillStyle = '#0F172A';
  ctx.textBaseline = 'top';
  const mainTitle = plan.needToBuy.length > 0
    ? `本次需购买 ${plan.needToBuy.length} 种药品`
    : '当前库存充足，暂无需购买';
  ctx.fillText(mainTitle, contentX, y);

  y += 42;
  ctx.font = `500 14px ${FONT_STACK}`;
  ctx.fillStyle = '#64748B';
  ctx.fillText(`对账日期 ${plan.today} · 依据当前余量、每日消耗与有效期自动计算`, contentX, y);

  y = outerPad + innerPad + headerHeight;

  // 三列摘要指标条
  drawRoundedRect(ctx, contentX, y, contentW, kpiHeight, 16);
  ctx.fillStyle = '#F8FAFC';
  ctx.fill();
  ctx.lineWidth = 1;
  ctx.strokeStyle = '#E2E8F0';
  ctx.stroke();

  const kpis = [
    { label: '需购买', value: `${plan.needToBuy.length} 种`, color: plan.needToBuy.length > 0 ? '#DC2626' : '#0F766E' },
    { label: '目标备药', value: `${plan.targetDays} 天`, color: '#4338CA' },
    { label: '库存充足', value: `${plan.sufficient.length} 种`, color: '#0F172A' },
  ];
  const colW = contentW / 3;
  kpis.forEach((kpi, idx) => {
    const cx = contentX + colW * idx + colW / 2;
    if (idx > 0) {
      ctx.beginPath();
      ctx.moveTo(contentX + colW * idx, y + 14);
      ctx.lineTo(contentX + colW * idx, y + kpiHeight - 14);
      ctx.strokeStyle = '#E2E8F0';
      ctx.lineWidth = 1;
      ctx.stroke();
    }
    ctx.textAlign = 'center';
    ctx.textBaseline = 'top';
    ctx.font = `500 12px ${FONT_STACK}`;
    ctx.fillStyle = '#64748B';
    ctx.fillText(kpi.label, cx, y + 14);
    ctx.font = `800 22px ${FONT_STACK}`;
    ctx.fillStyle = kpi.color;
    ctx.fillText(kpi.value, cx, y + 34);
  });
  ctx.textAlign = 'left';

  y += kpiHeight + sectionGap;

  // 需购药品对账行
  if (measuredRows.length === 0) {
    drawRoundedRect(ctx, contentX, y, contentW, 120, 16);
    ctx.fillStyle = '#F0FDFA';
    ctx.fill();
    ctx.strokeStyle = '#99F6E4';
    ctx.lineWidth = 1;
    ctx.stroke();

    ctx.textAlign = 'center';
    ctx.textBaseline = 'middle';
    ctx.font = `700 18px ${FONT_STACK}`;
    ctx.fillStyle = '#0F766E';
    ctx.fillText('所有常服药品余量充足', contentX + contentW / 2, y + 48);
    ctx.font = `500 14px ${FONT_STACK}`;
    ctx.fillStyle = '#475569';
    ctx.fillText(`按备足 ${plan.targetDays} 天核算，暂没有需要补购或更换的药品`, contentX + contentW / 2, y + 78);
    ctx.textAlign = 'left';
    y += 120;
  } else {
    for (const row of measuredRows) {
      const { item, height, detailLine, expiryLine } = row;
      const badge = formatRestockBadge(item);
      const isDanger = badge.tone === 'danger';

      drawRoundedRect(ctx, contentX, y, contentW, height, 16);
      ctx.fillStyle = '#FFFFFF';
      ctx.fill();
      ctx.lineWidth = 1;
      ctx.strokeStyle = isDanger ? '#FECACA' : '#E2E8F0';
      ctx.stroke();

      // 左侧对账勾选框（方便打印或手机截图标注）
      const checkX = contentX + 18;
      const checkY = y + Math.round((height - 22) / 2);
      drawRoundedRect(ctx, checkX, checkY, 22, 22, 6);
      ctx.fillStyle = '#FFFFFF';
      ctx.fill();
      ctx.lineWidth = 1.75;
      ctx.strokeStyle = '#94A3B8';
      ctx.stroke();

      // 右侧购买建议区宽度预留
      const rightColW = 176;
      const midX = checkX + 36;
      const midMaxW = contentW - (midX - contentX) - rightColW - 18;

      // 状态胶囊
      ctx.font = `700 12px ${FONT_STACK}`;
      const pillW = ctx.measureText(badge.label).width + 16;

      // 第一行：药名 + 规格 + 状态胶囊
      ctx.font = `700 19px ${FONT_STACK}`;
      const nameMaxW = Math.max(80, midMaxW - pillW - 10);
      const titleText = truncateText(
        ctx,
        item.dosageText ? `${item.medName} · ${item.dosageText}` : item.medName,
        nameMaxW,
      );
      ctx.fillStyle = '#0F172A';
      ctx.textBaseline = 'middle';
      ctx.fillText(titleText, midX, y + 29);

      const titleW = ctx.measureText(titleText).width;
      const pillX = midX + titleW + 10;
      drawRoundedRect(ctx, pillX, y + 17, pillW, 24, 12);
      ctx.fillStyle = isDanger ? '#FEF2F2' : '#FFFBEB';
      ctx.fill();
      ctx.font = `700 12px ${FONT_STACK}`;
      ctx.fillStyle = isDanger ? '#DC2626' : '#B45309';
      ctx.fillText(badge.label, pillX + 8, y + 29.5);

      // 第二行：剩余与日耗
      ctx.font = `500 14px ${FONT_STACK}`;
      ctx.fillStyle = '#475569';
      ctx.fillText(truncateText(ctx, detailLine, midMaxW), midX, y + 58);

      // 可选第三行：有效期提醒
      if (expiryLine) {
        ctx.font = `600 13px ${FONT_STACK}`;
        ctx.fillStyle = isDanger ? '#DC2626' : '#B45309';
        ctx.fillText(expiryLine, midX, y + 83);
      }

      // 右侧竖向分割线
      const rightDividerX = contentX + contentW - rightColW - 8;
      ctx.beginPath();
      ctx.moveTo(rightDividerX, y + 16);
      ctx.lineTo(rightDividerX, y + height - 16);
      ctx.strokeStyle = '#F1F5F9';
      ctx.lineWidth = 1;
      ctx.stroke();

      // 右侧核心动作结论：建议买多少
      const rightEdge = contentX + contentW - 18;
      ctx.textAlign = 'right';
      const buyHeadline = formatRestockBuyHeadline(item, plan.targetDays);
      const buySubline = formatRestockBuySubline(item, plan.targetDays);
      ctx.font = `800 19px ${FONT_STACK}`;
      ctx.fillStyle = '#0F766E';
      ctx.fillText(truncateText(ctx, buyHeadline, rightColW - 14), rightEdge, y + Math.round(height / 2) - 10);
      ctx.font = `500 12px ${FONT_STACK}`;
      ctx.fillStyle = '#64748B';
      ctx.fillText(truncateText(ctx, buySubline, rightColW - 14), rightEdge, y + Math.round(height / 2) + 14);
      ctx.textAlign = 'left';

      y += height + 12;
    }
    y -= 12;
  }

  // 底部无法自动核算提醒
  if (uncalcLines.length > 0) {
    y += sectionGap;
    drawRoundedRect(ctx, contentX, y, contentW, uncalcBoxHeight, 12);
    ctx.fillStyle = '#F8FAFC';
    ctx.fill();
    ctx.strokeStyle = '#E2E8F0';
    ctx.lineWidth = 1;
    ctx.stroke();

    ctx.font = `500 13px ${FONT_STACK}`;
    ctx.fillStyle = '#64748B';
    ctx.textBaseline = 'top';
    uncalcLines.forEach((line, idx) => {
      ctx.fillText(line, contentX + 14, y + 12 + idx * 20);
    });
    y += uncalcBoxHeight;
  }

  // 底部页脚
  y += sectionGap;
  ctx.font = `500 12px ${FONT_STACK}`;
  ctx.fillStyle = '#94A3B8';
  ctx.textAlign = 'center';
  ctx.textBaseline = 'middle';
  ctx.fillText('由「小药盒」生成 · 购药前请核对处方与实际包装规格', contentX + contentW / 2, y + 18);
  ctx.textAlign = 'left';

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
