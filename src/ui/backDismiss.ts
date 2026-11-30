type BackDismiss = () => void | boolean;

const dismissals: BackDismiss[] = [];

/** Register a dismissal for as long as a surface owns the back action. */
export function registerBackDismiss(dismiss: BackDismiss): () => void {
  dismissals.push(dismiss);
  return () => {
    const index = dismissals.lastIndexOf(dismiss);
    if (index >= 0) dismissals.splice(index, 1);
  };
}

export function dismissTopBackLayer(): boolean {
  return [...dismissals].reverse().some((dismiss) => dismiss() !== false);
}
