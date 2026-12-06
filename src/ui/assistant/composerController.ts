import { el, icon, toast } from '../components';
import { createButton } from '../primitives/Button';
import { openBottomSheet, type BottomSheetHandle } from '../primitives/BottomSheet';
import { compressBoxPhoto } from '../../features/medPhotos';
import { MAX_ASSISTANT_IMAGES, type AssistantAttachment } from '../../ai/assistant';

const MAX_TEXT_EXCERPT = 12_000;
const MAX_FILE_BYTES = 8 * 1024 * 1024;

function blobToDataUrl(blob: Blob): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(String(reader.result));
    reader.onerror = () => reject(reader.error ?? new Error('读文件失败'));
    reader.readAsDataURL(blob);
  });
}

export async function fileToAttachment(file: File, expectedImageCount = 1): Promise<AssistantAttachment> {
  if (file.size > MAX_FILE_BYTES) {
    throw new Error('文件大小超过 8MB 限制，请重新选择');
  }
  if (file.type.startsWith('image/') || /\.(jpe?g|png|webp|gif|heic|bmp)$/i.test(file.name)) {
    const compression = expectedImageCount > 3
      ? { maxEdge: 880, targetBytes: 150_000 }
      : { maxEdge: 1080, targetBytes: 240_000 };
    const compressed = await compressBoxPhoto(file, compression);
    const dataUrl = await blobToDataUrl(compressed);
    return { kind: 'image', name: file.name || '照片.jpg', mime: compressed.type || 'image/jpeg', dataUrl };
  }
  if (/\.(csv|tsv|tab)$/i.test(file.name) || file.type.includes('csv')) {
    const raw = await file.text();
    const lines = raw.split(/\r?\n/).filter((l) => l.trim());
    let formatted = raw;
    if (lines.length > 0) {
      const delimiter = file.name.endsWith('.tsv') || file.name.endsWith('.tab') ? '\t' : ',';
      const tableRows = lines.slice(0, 120).map((l) => l.split(delimiter).map((c) => c.trim().replace(/^"|"$/g, '')));
      if (tableRows.length > 0 && tableRows[0]) {
        const header = '| ' + tableRows[0].join(' | ') + ' |';
        const divider = '| ' + tableRows[0].map(() => '---').join(' | ') + ' |';
        const rows = tableRows.slice(1).map((r) => '| ' + r.join(' | ') + ' |').join('\n');
        formatted = `${header}\n${divider}\n${rows}`;
      }
    }
    const textExcerpt = formatted.slice(0, MAX_TEXT_EXCERPT);
    return {
      kind: 'file',
      name: file.name || '药品清单.csv',
      mime: 'text/csv',
      textExcerpt: formatted.length > MAX_TEXT_EXCERPT ? `${textExcerpt}\n…（表格已截断）` : textExcerpt,
    };
  }
  if (file.type === 'application/pdf' || /\.pdf$/i.test(file.name)) {
    const buffer = await file.arrayBuffer();
    const bytes = new Uint8Array(buffer);
    const textDecoder = new TextDecoder('utf-8', { fatal: false });
    const decoded = textDecoder.decode(bytes);
    const matches = decoded.match(/\(([^)]+)\)\s*(?:Tj|'|")/g) || [];
    const textChunks: string[] = [];
    for (const m of matches) {
      const clean = m.replace(/[()Tj'"]/g, '').trim();
      if (clean.length > 0) textChunks.push(clean);
    }
    let extracted = textChunks.join(' ');
    if (!extracted.trim() || extracted.length < 20) {
      extracted = `[电子文档: ${file.name}，文件大小: ${Math.round(file.size / 1024)} KB。若包含扫描图片处方，建议拍照或发截图供视觉模型识别]`;
    }
    const textExcerpt = extracted.slice(0, MAX_TEXT_EXCERPT);
    return {
      kind: 'file',
      name: file.name || '电子处方病历.pdf',
      mime: 'application/pdf',
      textExcerpt: extracted.length > MAX_TEXT_EXCERPT ? `${textExcerpt}\n…（已截断）` : textExcerpt,
    };
  }
  if (
    file.type.startsWith('text/')
    || /json|xml|markdown|javascript|typescript|html/.test(file.type)
    || /\.(txt|md|json|log|xml|html?|js|ts|css)$/i.test(file.name)
  ) {
    const raw = await file.text();
    const textExcerpt = raw.slice(0, MAX_TEXT_EXCERPT);
    return {
      kind: 'file',
      name: file.name || '文件.txt',
      mime: file.type || 'text/plain',
      textExcerpt: raw.length > MAX_TEXT_EXCERPT ? `${textExcerpt}\n…（已截断）` : textExcerpt,
    };
  }
  return {
    kind: 'file',
    name: file.name || '附件',
    mime: file.type || 'application/octet-stream',
  };
}

export interface ComposerControllerOptions {
  isBusy: () => boolean;
  onSubmit: (text: string, attachments?: AssistantAttachment[]) => void;
  onStop: () => void;
  onPreviewImage: (src: string, alt: string) => void;
}

export interface ComposerController {
  form: HTMLFormElement;
  input: HTMLTextAreaElement;
  syncInput: () => void;
  setBusy: (busy: boolean) => void;
  openAttachSheet: () => void;
  closeAttachSheet: () => void;
  clearAttachments: () => void;
  focus: () => void;
  blur: () => void;
}

export function createComposerController(options: ComposerControllerOptions): ComposerController {
  let pendingAttachments: AssistantAttachment[] = [];
  let activeAttachSheet: BottomSheetHandle | null = null;

  const attachPreview = el('div', { class: 'ai-attach-preview', hidden: true } as any);
  const input = el('textarea', {
    class: 'ai-input',
    placeholder: '问问用药计划、库存，或发张药盒图…',
  }) as HTMLTextAreaElement;
  input.rows = 1;
  input.enterKeyHint = 'send';
  input.setAttribute('aria-label', '想对小助手说的话');

  const attachBtn = el('button', { class: 'ai-tool-btn', type: 'button' }, [icon('plus')]) as HTMLButtonElement;
  attachBtn.setAttribute('aria-label', '添加图片或文件');
  attachBtn.setAttribute('aria-haspopup', 'dialog');

  const sendBtn = el('button', { class: 'ai-send', type: 'submit' }, [icon('send')]) as HTMLButtonElement;
  sendBtn.setAttribute('aria-label', '发送');

  const inputBox = el('div', { class: 'ai-input-row' }, [attachBtn, input, sendBtn]);
  const form = el('form', { class: 'ai-composer' }, [attachPreview, inputBox]) as HTMLFormElement;

  // 三路隐藏 file input（兼容 Android WebView 拍照/多选相册/任意文件权限分离）
  const cameraInput = el('input', { type: 'file', accept: 'image/*', hidden: true } as any) as HTMLInputElement;
  cameraInput.setAttribute('capture', 'environment');
  const albumInput = el('input', { type: 'file', accept: 'image/*', multiple: true, hidden: true } as any) as HTMLInputElement;
  const fileInput = el('input', { type: 'file', accept: '*/*', hidden: true } as any) as HTMLInputElement;
  form.append(cameraInput, albumInput, fileInput);

  function syncInput(): void {
    input.style.blockSize = 'auto';
    const next = Math.min(Math.round(input.scrollHeight), 132);
    const height = Math.max(next, 40);
    input.style.blockSize = `${height}px`;
    input.style.overflowY = input.scrollHeight > 132 ? 'auto' : 'hidden';
    inputBox.classList.toggle('is-multiline', height > 44);
    const empty = !input.value.trim() && pendingAttachments.length === 0;
    sendBtn.classList.toggle('is-empty', !options.isBusy() && empty);
  }

  function clearAttachments(): void {
    pendingAttachments = [];
    attachPreview.hidden = true;
    attachPreview.replaceChildren();
    syncInput();
  }

  function renderAttachments(): void {
    if (pendingAttachments.length === 0) {
      attachPreview.hidden = true;
      attachPreview.replaceChildren();
      syncInput();
      return;
    }
    attachPreview.hidden = false;
    attachPreview.replaceChildren();

    const images = pendingAttachments.filter((att) => att.kind === 'image');
    const files = pendingAttachments.filter((att) => att.kind === 'file');

    if (images.length > 0) {
      const strip = el('div', { class: 'ai-attach-strip' });
      images.forEach((att, imgIdx) => {
        const idx = pendingAttachments.indexOf(att);
        const tile = el('div', { class: 'ai-attach-img-tile' });
        if (att.dataUrl) {
          const thumb = el('img', {
            class: 'ai-attach-img-thumb',
            alt: att.name || `图片 ${imgIdx + 1}`,
          } as any) as HTMLImageElement;
          thumb.src = att.dataUrl;
          thumb.onclick = () => options.onPreviewImage(att.dataUrl!, att.name || `图片 ${imgIdx + 1}`);
          tile.append(thumb);
        }
        const remove = el('button', {
          class: 'ai-attach-img-remove',
          type: 'button',
          'aria-label': `移除第 ${imgIdx + 1} 张图片`,
        }, [icon('close')]);
        remove.onclick = () => {
          if (idx >= 0) pendingAttachments.splice(idx, 1);
          renderAttachments();
        };
        tile.append(remove);
        strip.append(tile);
      });
      if (images.length < MAX_ASSISTANT_IMAGES) {
        const addMore = el('button', {
          class: 'ai-attach-add-tile',
          type: 'button',
          'aria-label': '继续添加图片',
          title: '继续添加图片',
        }, [icon('plus'), el('span', { text: `${images.length}/${MAX_ASSISTANT_IMAGES}` })]);
        addMore.onclick = () => openAttachSheet();
        strip.append(addMore);
      } else {
        strip.append(el('span', { class: 'ai-attach-counter', text: `${images.length}/${MAX_ASSISTANT_IMAGES}` }));
      }
      attachPreview.append(strip);
    }

    for (const att of files) {
      const idx = pendingAttachments.indexOf(att);
      const chip = el('div', { class: 'ai-attach-chip' });
      chip.append(icon('box'), el('span', { class: 'ai-attach-name', text: att.name }));
      const remove = el('button', { class: 'ai-attach-remove', type: 'button', text: '去掉' });
      remove.onclick = () => {
        if (idx >= 0) pendingAttachments.splice(idx, 1);
        renderAttachments();
      };
      chip.append(remove);
      attachPreview.append(chip);
    }
    syncInput();
  }

  async function ingestFiles(pickedFiles: File[]): Promise<void> {
    if (pickedFiles.length === 0) return;

    const currentImageCount = pendingAttachments.filter((a) => a.kind === 'image').length;
    const incomingImages = pickedFiles.filter(
      (f) => f.type.startsWith('image/') || /\.(jpe?g|png|webp|gif|heic|bmp)$/i.test(f.name),
    );
    const incomingNonImages = pickedFiles.filter((f) => !incomingImages.includes(f));

    const remainingImageSlots = Math.max(0, MAX_ASSISTANT_IMAGES - currentImageCount);
    if (incomingImages.length > 0 && remainingImageSlots === 0) {
      toast(`单次最多上传 ${MAX_ASSISTANT_IMAGES} 张图片`);
    }
    const imagesToAdd = incomingImages.slice(0, remainingImageSlots);
    if (incomingImages.length > remainingImageSlots && remainingImageSlots > 0) {
      toast(`单次最多上传 ${MAX_ASSISTANT_IMAGES} 张图片，已保留前 ${MAX_ASSISTANT_IMAGES} 张`);
    }

    const expectedTotalImages = currentImageCount + imagesToAdd.length;
    let addedAny = false;
    for (const file of imagesToAdd) {
      try {
        const att = await fileToAttachment(file, expectedTotalImages);
        pendingAttachments.push(att);
        addedAny = true;
      } catch (error) {
        toast(error instanceof Error ? error.message : `图片「${file.name}」无法使用`);
      }
    }
    for (const file of incomingNonImages.slice(0, 1)) {
      try {
        const att = await fileToAttachment(file, expectedTotalImages);
        pendingAttachments = pendingAttachments.filter((a) => a.kind === 'image');
        pendingAttachments.push(att);
        addedAny = true;
      } catch (error) {
        toast(error instanceof Error ? error.message : '这个文件用不了');
      }
    }

    if (addedAny) {
      renderAttachments();
      const imgCount = pendingAttachments.filter((a) => a.kind === 'image').length;
      if (!input.value.trim()) {
        input.placeholder = imgCount > 1
          ? `说说想让我怎么处理这 ${imgCount} 张图…`
          : imgCount === 1
            ? '说说想让我看这张图的什么…'
            : '说说想让我看这个文件的什么…';
      }
      input.focus();
    }
  }

  function pickFile(source: 'camera' | 'album' | 'file'): void {
    const target = source === 'camera' ? cameraInput : source === 'album' ? albumInput : fileInput;
    target.value = '';
    target.onchange = async () => {
      const files = Array.from(target.files ?? []);
      target.value = '';
      await ingestFiles(files);
    };
    target.click();
  }

  function closeAttachSheet(): void {
    activeAttachSheet?.close();
    activeAttachSheet = null;
  }

  function openAttachSheet(): void {
    if (options.isBusy()) return;
    if (activeAttachSheet) {
      closeAttachSheet();
      return;
    }
    const currentImgCount = pendingAttachments.filter((a) => a.kind === 'image').length;
    const camera = createButton({
      label: '拍照',
      icon: 'camera',
      onClick: () => { closeAttachSheet(); pickFile('camera'); },
    });
    const album = createButton({
      label: `从相册选图（已选 ${currentImgCount}/${MAX_ASSISTANT_IMAGES}）`,
      variant: 'secondary',
      icon: 'image',
      onClick: () => { closeAttachSheet(); pickFile('album'); },
    });
    const file = createButton({
      label: '上传清单或文档',
      variant: 'secondary',
      icon: 'box',
      onClick: () => { closeAttachSheet(); pickFile('file'); },
    });
    const cancel = createButton({
      label: '取消',
      variant: 'text',
      onClick: () => closeAttachSheet(),
    });

    const sheet = openBottomSheet({
      label: '添加附件',
      className: 'ai-attach-sheet',
      content: [
        el('h2', { class: 'ai-pref-sheet-title', text: '添加图片或文件' }),
        el('p', {
          class: 'ai-attach-sheet-hint',
          text: `可一次发最多 ${MAX_ASSISTANT_IMAGES} 张药盒/处方照片，或表格、文本文件。`,
        }),
        el('div', { class: 'ai-attach-sheet-actions' }, [camera, album, file, cancel]),
      ],
      onClose: () => {
        activeAttachSheet = null;
        attachBtn.classList.remove('is-open');
      },
    });
    activeAttachSheet = sheet;
    attachBtn.classList.add('is-open');
  }

  attachBtn.onclick = openAttachSheet;
  input.addEventListener('input', syncInput);

  // 支持剪贴板直接粘贴图片（桌面端/平板截图发图极顺手）
  input.addEventListener('paste', (e) => {
    if (options.isBusy()) return;
    const items = Array.from(e.clipboardData?.items ?? []);
    const imageFiles = items
      .filter((item) => item.kind === 'file' && item.type.startsWith('image/'))
      .map((item) => item.getAsFile())
      .filter((f): f is File => Boolean(f));
    if (imageFiles.length > 0) {
      e.preventDefault();
      void ingestFiles(imageFiles);
    }
  });

  // 修复：生成期间按回车不再误清空草稿，用户可安心先打下一句
  input.addEventListener('keydown', (e) => {
    if (e.key !== 'Enter' || e.shiftKey || e.isComposing || e.keyCode === 229) return;
    e.preventDefault();
    if (options.isBusy()) return;
    form.requestSubmit();
  });

  form.onsubmit = (e) => {
    e.preventDefault();
    if (options.isBusy()) return;
    const text = input.value.trim();
    if (!text && pendingAttachments.length === 0) return;
    closeAttachSheet();
    input.value = '';
    input.placeholder = '问问用药计划、库存，或发张药盒图…';
    const atts = [...pendingAttachments];
    clearAttachments();
    syncInput();
    options.onSubmit(text, atts.length > 0 ? atts : undefined);
  };

  function setBusy(on: boolean): void {
    sendBtn.replaceChildren(icon(on ? 'close' : 'send'));
    sendBtn.setAttribute('aria-label', on ? '停止生成' : '发送');
    sendBtn.type = on ? 'button' : 'submit';
    sendBtn.onclick = on ? () => options.onStop() : null;
    attachBtn.disabled = on;
    syncInput();
  }

  return {
    form,
    input,
    syncInput,
    setBusy,
    openAttachSheet,
    closeAttachSheet,
    clearAttachments,
    focus: () => input.focus({ preventScroll: true }),
    blur: () => input.blur(),
  };
}
