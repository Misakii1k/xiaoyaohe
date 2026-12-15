import { el } from '../../../ui/components';
import { stopSortSpeech } from '../../../features/sortTts';
import { buildAppearanceBody } from '../panels/AppearancePanel';
import { buildVoiceBody } from '../panels/VoicePanel';
import {
  createSubpageSection,
  renderSettingsSubpage,
} from '../components/subpagePrimitives';

export function renderAppearanceSubpage(
  root: HTMLElement,
  signal?: AbortSignal,
): () => void {
  if (signal?.aborted) return () => {};

  const content = el('div', { class: 'settings-subpage-split settings-paired-layout' });

  const appearanceStack = el('div', { class: 'settings-subpage-stack' });
  buildAppearanceBody(appearanceStack);
  const appearanceSection = createSubpageSection('界面外观', [appearanceStack], {
    iconName: 'moon',
  });

  const voiceStack = el('div', { class: 'settings-subpage-stack' });
  buildVoiceBody(voiceStack);
  const voiceSection = createSubpageSection('分药语音播报', [voiceStack], {
    iconName: 'volume',
  });

  content.append(appearanceSection, voiceSection);

  renderSettingsSubpage({
    root,
    title: '外观与播报',
    backFallback: '/settings',
    content,
  });

  return () => {
    stopSortSpeech();
  };
}
