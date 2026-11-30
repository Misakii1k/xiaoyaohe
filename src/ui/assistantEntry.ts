let openMountedAssistant: ((trigger?: HTMLElement) => void) | undefined;

export function registerAssistantOpener(open: (trigger?: HTMLElement) => void): void {
  openMountedAssistant = open;
}

export function openAssistantPanel(trigger?: HTMLElement): void {
  if (openMountedAssistant) {
    openMountedAssistant(trigger);
    return;
  }
  void import('./AiAssistant').then(({ mountGlobalAssistant }) => {
    mountGlobalAssistant();
    openMountedAssistant?.(trigger);
  });
}
