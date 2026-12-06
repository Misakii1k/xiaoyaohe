import { el, icon, toast, confirmDialog, promptDialog } from './components';
import { enhanceSelect, createSelectControl } from './primitives/Pickers';
import {
  getImageGenConfig,
  setImageGenConfig,
  getEffectiveImageGenConfig,
  getSavedImageGenProfiles,
  saveImageGenProfile,
  deleteImageGenProfile,
  pingImageGenService,
  getActiveLlmProvider,
  getLlmProviderSet,
  setLlmProviderSet,
  buildAssistantProviderFromImageChat,
  MAX_LLM_PROVIDERS,
  type ImageGenEndpointMode,
  type ImageAspectRatio,
  type ImageQuality,
} from '../ai/llmConfig';

export interface ImageGenPanelResult {
  element: HTMLElement;
  cleanup: () => void;
}

export function getImageGenStatusChip(): { text: string; tone: 'ok' | 'warn' | 'muted' } {
  const eff = getEffectiveImageGenConfig();
  if (!eff.enabled) return { text: '未开启', tone: 'muted' };
  if (!eff.isConfigured) return { text: '未配置', tone: 'muted' };
  if (eff.isDerivedFromMain) return { text: '复用主服务商', tone: 'ok' };
  return { text: '已启用', tone: 'ok' };
}

export function renderImageGenSettingsContent(
  body: HTMLElement,
  onChipChange?: (chip: { text: string; tone: 'ok' | 'warn' | 'muted' }) => void,
): ImageGenPanelResult {
  function refreshChip(): void {
    onChipChange?.(getImageGenStatusChip());
  }

  function renderContent(): void {
    body.replaceChildren();
    const current = getImageGenConfig();
    const effective = getEffectiveImageGenConfig();

    const desc = el('div', {
      class: 'settings-subcard-desc',
      text: '拍药盒照片后，自动生成干净的白底图。',
    });

    // 1. 开关行
    const toggleRow = el('label', { class: 'settings-toggle-row' });
    const toggleCopy = el('div', { class: 'settings-toggle-copy' });
    toggleCopy.append(
      el('div', { class: 'settings-toggle-title', text: '启用药盒照片增强' }),
      el('div', {
        class: 'settings-toggle-desc',
        text: '可随时切回原照片',
      }),
    );
    const toggleSwitch = el('input', {
      type: 'checkbox',
      role: 'switch',
      'aria-label': '启用药盒照片增强',
    }) as HTMLInputElement;
    toggleSwitch.checked = current.enabled;
    toggleRow.append(toggleCopy, toggleSwitch);

    // 2. 表单输入区
    const formWrap = el('div', { class: 'image-gen-form' });
    if (!current.enabled) {
      formWrap.style.opacity = '0.5';
      formWrap.style.pointerEvents = 'none';
    }

    const card = el('div', { class: 'settings-subcard' });
    const cardHead = el('div', { class: 'settings-subcard-header' });
    const titleWrap = el('div', { class: 'settings-subcard-title-wrap' });
    titleWrap.append(el('div', { class: 'settings-subcard-title', text: '药盒照片增强' }));
    const cardBadge = el('span', {
      class: `settings-subcard-badge ${current.enabled ? 'is-primary' : ''}`,
      text: current.enabled ? '已启用' : '未开启',
    });
    cardHead.append(titleWrap, cardBadge);
    card.append(cardHead, desc, toggleRow, formWrap);
    body.append(card);

    toggleSwitch.onchange = async () => {
      const next = { ...getImageGenConfig(), enabled: toggleSwitch.checked };
      await setImageGenConfig(next);
      refreshChip();
      renderContent();
      toast(next.enabled ? '已开启 AI 药盒照片增强' : '已关闭 AI 照片增强功能');
    };

    // BaseURL
    const urlField = el('div', { class: 'field' });
    const urlLabel = el('label', { text: '接口地址' });
    const urlInput = el('input', {
      type: 'url',
      class: 'input',
      placeholder: effective.baseUrl ? `留空自动复用：${effective.baseUrl}` : 'https://api.openai.com/v1',
      value: current.baseUrl,
    }) as HTMLInputElement;
    const urlHint = el('div', {
      class: 'muted text-xs mt-1',
      text: '留空则复用「对话模型」地址',
    });
    urlField.append(urlLabel, urlInput, urlHint);

    // API Key
    const keyField = el('div', { class: 'field mt-2' });
    const keyLabel = el('label', { text: '密钥' });
    const keyInput = el('input', {
      type: 'text',
      class: 'input secret-input',
      autocomplete: 'off',
      autocapitalize: 'none',
      spellcheck: false,
      placeholder: effective.apiKey ? '留空自动复用当前对话模型密钥' : 'sk-...',
      value: current.apiKey,
    }) as HTMLInputElement;
    const keyHint = el('div', {
      class: 'muted text-xs mt-1',
      text: '留空则复用「对话模型」密钥',
    });
    keyField.append(keyLabel, keyInput, keyHint);

    // 生图模型名
    const modelField = el('div', { class: 'field mt-2' });
    const modelLabel = el('label', { text: '模型' });
    const modelInput = el('input', {
      type: 'text',
      class: 'input',
      placeholder: '例如：agnes-image-2.1-flash、gpt-image-1、dall-e-3',
      value: current.model || 'gpt-image-1',
    }) as HTMLInputElement;
    modelField.append(modelLabel, modelInput);

    // 参考图理解模型（独立 chat 模型，可选）
    const chatField = el('div', { class: 'field mt-2' });
    const chatLabel = el('label', { text: '看图模型（可选）' });
    const chatInput = el('input', {
      type: 'text',
      class: 'input',
      placeholder: effective.chatModel ? `留空复用：${effective.chatModel}` : '例如：gpt-4o-mini、agnes-chat',
      value: current.chatModel ?? '',
    }) as HTMLInputElement;
    const chatHint = el('div', {
      class: 'muted text-xs mt-1',
      text: '填了就用生图服务商的地址和密钥看参考图；留空则用「对话模型」。',
    });
    chatField.append(chatLabel, chatInput, chatHint);

    // 画面比例与清晰度
    const specRow = el('div', { class: 'image-gen-spec-row mt-2' });
    const aspectField = el('div', { class: 'field' });
    aspectField.append(el('label', { text: '画面比例' }));
    const aspectControl = createSelectControl({
      ariaLabel: '画面比例',
      options: [
        { value: '1:1', label: '方形（推荐）' },
        { value: '4:3', label: '横版 4:3' },
        { value: '3:4', label: '竖版 3:4' },
        { value: '16:9', label: '宽屏 16:9' },
      ],
      value: effective.aspectRatio,
    });
    aspectField.append(aspectControl.root);

    const qualityField = el('div', { class: 'field' });
    qualityField.append(el('label', { text: '清晰度' }));
    const qualityControl = createSelectControl({
      ariaLabel: '清晰度',
      options: [
        { value: 'standard', label: '标准' },
        { value: 'high', label: '高清' },
      ],
      value: effective.quality,
    });
    qualityField.append(qualityControl.root);
    specRow.append(aspectField, qualityField);
    const specHint = el('div', {
      class: 'muted text-xs mt-1',
      text: '高清出图更大更清晰，等待也更久；原图修图始终跟随照片本身的比例。',
    });

    // 接口模式选项：auto / edits / generations
    const modeField = el('div', { class: 'field mt-2' });
    const modeLabel = el('label', { text: '生成方式' });
    const modeSelect = el('select', { class: 'input' }) as HTMLSelectElement;

    const modes: Array<{ value: ImageGenEndpointMode; label: string; desc: string }> = [
      {
        value: 'auto',
        label: '自动（推荐）',
        desc: '优先在原照片上修图，不支持时改为重新生成。',
      },
      {
        value: 'edits',
        label: '只在原照片上修图',
        desc: '保留药盒上的原文字。',
      },
      {
        value: 'generations',
        label: '重新生成图片',
        desc: '兼容的服务商更多。',
      },
    ];

    modes.forEach((m) => {
      const opt = el('option', { value: m.value, text: m.label }) as HTMLOptionElement;
      opt.selected = (current.endpointMode || 'auto') === m.value;
      modeSelect.append(opt);
    });

    const modeHint = el('div', { class: 'muted text-xs mt-1' });
    function updateModeHint(val: string): void {
      const found = modes.find((m) => m.value === val);
      modeHint.textContent = found ? found.desc : '';
    }
    updateModeHint(current.endpointMode || 'auto');

    modeSelect.onchange = () => {
      updateModeHint(modeSelect.value);
    };

    modeField.append(modeLabel, modeSelect, modeHint);
    const modeControl = enhanceSelect(modeSelect, { ariaLabel: '生成方式' });

    // 已保存自定义配置列表区
    const profilesField = el('div', { class: 'field mt-2' });
    const profilesLabel = el('div', {
      class: 'muted text-xs mb-1 font-medium',
      text: '已保存的配置（点击载入）',
    });
    const profilesChips = el('div', { class: 'chips', style: 'flex-wrap: wrap; gap: 6px;' });
    profilesField.append(profilesLabel, profilesChips);

    function refreshProfilesList(): void {
      profilesChips.replaceChildren();
      const list = getSavedImageGenProfiles();
      if (list.length === 0) {
        profilesChips.append(
          el('span', {
            class: 'muted text-xs',
            text: '暂无，填好后点「存为新配置」',
          }),
        );
        return;
      }

      list.forEach((p) => {
        const pill = el('div', {
          class: 'chip sm',
          style: 'display: inline-flex; align-items: center; gap: 6px; padding: 2px 8px;',
        });
        const nameBtn = el('button', {
          type: 'button',
          style: 'background: none; border: none; padding: 0; color: inherit; font: inherit; cursor: pointer;',
          text: `${p.name} (${p.model})`,
          title: `点击载入「${p.name}」配置`,
        });
        nameBtn.onclick = () => {
          if (p.baseUrl) urlInput.value = p.baseUrl;
          if (p.apiKey) keyInput.value = p.apiKey;
          modelInput.value = p.model;
          chatInput.value = p.chatModel ?? '';
          modeSelect.value = p.endpointMode;
          modeControl.refresh();
          aspectControl.input.value = p.aspectRatio ?? '1:1';
          aspectControl.refresh();
          qualityControl.input.value = p.quality ?? 'standard';
          qualityControl.refresh();
          updateModeHint(p.endpointMode);
          toast(`已载入配置「${p.name}」`);
        };

        const delBtn = el('button', {
          type: 'button',
          style: 'background: none; border: none; padding: 0 2px; color: inherit; opacity: 0.55; cursor: pointer; font-size: 13px; line-height: 1;',
          title: `删除「${p.name}」`,
          text: '×',
        });
        delBtn.onclick = async (e) => {
          e.stopPropagation();
          const confirmed = await confirmDialog(`确定删除生图配置「${p.name}」吗？`, '删除', true);
          if (confirmed) {
            await deleteImageGenProfile(p.id);
            refreshProfilesList();
            toast(`已删除配置「${p.name}」`);
          }
        };

        pill.append(nameBtn, delBtn);
        profilesChips.append(pill);
      });
    }

    refreshProfilesList();

    // 操作按钮（2列响应式网格，杜绝按钮文案折行挤压）
    const btnRow = el('div', {
      class: 'image-gen-actions mt-3',
    });
    const saveBtn = el('button', { class: 'btn', type: 'button', text: '保存当前配置' });
    const saveProfileBtn = el('button', { class: 'btn tonal', type: 'button', text: '存为新配置' });
    const testBtn = el('button', { class: 'btn tonal', type: 'button', text: '测试生图连接' });
    const copyMainBtn = el('button', { class: 'btn tonal', type: 'button', text: '复用对话模型' });
    const syncChatBtn = el('button', { class: 'btn tonal', type: 'button', text: '同步为助手对话模型' });

    saveProfileBtn.onclick = async () => {
      const defaultName = modelInput.value.trim() || '自定义配置';
      const name = await promptDialog({
        title: '存为新配置',
        message: '请输入该生图配置的名称（如：Agnes 2.1、中转生图等）：',
        defaultValue: defaultName,
        placeholder: '配置名称',
        okText: '保存',
      });
      if (!name || !name.trim()) return;

      try {
        await saveImageGenProfile({
          name: name.trim(),
          baseUrl: urlInput.value.trim(),
          apiKey: keyInput.value.trim(),
          model: modelInput.value.trim() || 'gpt-image-1',
          endpointMode: (modeSelect.value as ImageGenEndpointMode) || 'auto',
          chatModel: chatInput.value.trim(),
          aspectRatio: (aspectControl.input.value as ImageAspectRatio) || '1:1',
          quality: (qualityControl.input.value as ImageQuality) || 'standard',
        });
        refreshProfilesList();
        toast(`配置「${name.trim()}」已保存`);
      } catch (err) {
        toast('保存配置失败：' + String(err instanceof Error ? err.message : err));
      }
    };

    copyMainBtn.onclick = () => {
      const main = getActiveLlmProvider();
      if (!main.baseUrl && !main.apiKey) {
        toast('主服务商尚未配置');
        return;
      }
      urlInput.value = main.baseUrl;
      keyInput.value = main.apiKey;
      toast('已填入当前主 AI 服务商的地址与密钥');
    };

    // 把生图面板这套服务同时接进「对话模型」，让助手聊天也能直接用。
    syncChatBtn.onclick = async () => {
      syncChatBtn.disabled = true;
      try {
        await setImageGenConfig({
          enabled: toggleSwitch.checked,
          baseUrl: urlInput.value.trim(),
          apiKey: keyInput.value.trim(),
          model: modelInput.value.trim() || 'gpt-image-1',
          endpointMode: (modeSelect.value as ImageGenEndpointMode) || 'auto',
          chatModel: chatInput.value.trim(),
          aspectRatio: (aspectControl.input.value as ImageAspectRatio) || '1:1',
          quality: (qualityControl.input.value as ImageQuality) || 'standard',
        });
        refreshChip();
        const provider = buildAssistantProviderFromImageChat('image-gen-chat');
        if (!provider) {
          toast('先填「看图模型」，并配好生图地址和密钥');
          return;
        }
        const set = getLlmProviderSet();
        const others = set.providers.filter((item) => item.id !== provider.id);
        await setLlmProviderSet({
          providers: [provider, ...others].slice(0, MAX_LLM_PROVIDERS),
          activeId: provider.id,
          failover: set.failover,
        });
        toast('已设为小助手当前对话模型');
      } catch (e) {
        toast('同步失败：' + (e instanceof Error ? e.message : String(e)));
      } finally {
        syncChatBtn.disabled = false;
      }
    };

    testBtn.onclick = async () => {
      testBtn.disabled = true;
      testBtn.textContent = '测试中…';
      try {
        const testCfg = {
          enabled: true,
          baseUrl: urlInput.value.trim(),
          apiKey: keyInput.value.trim(),
          model: modelInput.value.trim() || 'gpt-image-1',
          endpointMode: (modeSelect.value as ImageGenEndpointMode) || 'auto',
        };
        const res = await pingImageGenService(testCfg);
        if (res.state === 'ok') {
          toast(`连接成功：${res.message}`);
          onChipChange?.({ text: '已连接', tone: 'ok' });
        } else {
          toast(`连接失败：${res.message}`);
          onChipChange?.({ text: '不通', tone: 'warn' });
        }
      } catch (e) {
        toast('测试出错：' + String(e instanceof Error ? e.message : e));
      } finally {
        testBtn.disabled = false;
        testBtn.textContent = '测试生图连接';
      }
    };

    saveBtn.onclick = async () => {
      saveBtn.disabled = true;
      try {
        const next = {
          enabled: toggleSwitch.checked,
          baseUrl: urlInput.value.trim(),
          apiKey: keyInput.value.trim(),
          model: modelInput.value.trim() || 'gpt-image-1',
          endpointMode: (modeSelect.value as ImageGenEndpointMode) || 'auto',
          chatModel: chatInput.value.trim(),
          aspectRatio: (aspectControl.input.value as ImageAspectRatio) || '1:1',
          quality: (qualityControl.input.value as ImageQuality) || 'standard',
        };
        await setImageGenConfig(next);
        refreshChip();
        toast('AI 生图配置已保存');
      } catch (e) {
        toast('保存失败：' + String(e instanceof Error ? e.message : e));
      } finally {
        saveBtn.disabled = false;
      }
    };

    btnRow.append(saveBtn, saveProfileBtn, testBtn, copyMainBtn, syncChatBtn);
    formWrap.append(profilesField, urlField, keyField, modelField, chatField, specRow, specHint, modeField, btnRow);
  }

  refreshChip();
  renderContent();

  return {
    element: body,
    cleanup: () => {
      // no background listeners needed
    },
  };
}

export function renderImageGenSettingsPanel(): ImageGenPanelResult {
  let panelSeq = 0;
  const wrap = el('div', { class: 'panel' });
  const head = el('button', { class: 'panel-head', type: 'button' });
  const bodyId = `settings-panel-image-gen-${++panelSeq}`;
  head.setAttribute('aria-expanded', 'false');
  head.setAttribute('aria-controls', bodyId);

  const lead = el('span', { class: 'panel-lead' });
  const iconWrap = el('span', { class: 'panel-icon panel-icon-rose' });
  iconWrap.append(icon('image'));
  lead.append(iconWrap, el('span', { class: 'panel-title', text: '生图模型' }));
  head.append(lead);

  const right = el('span', { class: 'panel-right' });
  const chip = el('span', { class: 'panel-chip tone-muted', text: '检测中' });
  chip.hidden = true;
  chip.setAttribute('aria-hidden', 'true');
  const chevron = el('span', { class: 'panel-chevron' });
  chevron.append(icon('chevron-right'));
  right.append(chip, chevron);
  head.append(right);

  const body = el('div', { class: 'panel-body', id: bodyId });
  body.hidden = true;

  head.onclick = () => {
    const open = wrap.classList.toggle('open');
    head.setAttribute('aria-expanded', String(open));
    body.hidden = !open;
  };

  wrap.append(head, body);

  const inner = renderImageGenSettingsContent(body, (next) => {
    chip.className = `panel-chip tone-${next.tone}`;
    chip.textContent = next.text;
  });

  return {
    element: wrap,
    cleanup: inner.cleanup,
  };
}
