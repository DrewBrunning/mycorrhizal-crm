import { useCallback, useEffect, useRef } from 'react';

// Focus counts as lost when it sits on <body>, or on a container around the
// button: a MUI dialog catches the dropped focus itself.
function focusIfLost(target: HTMLElement) {
  const active = document.activeElement as Element;
  if (target.matches(':disabled')) return;
  const lost =
    active === document.body ||
    (active.closest('.MuiDialog-root') !== null && active.contains(target));
  if (lost) target.focus();
}

/**
 * For a confirmation dialog's `onExited`: gives focus back to the button that
 * opened it. MUI cannot when that button was disabled while the dialog opened
 * or closed. Deferred: the exited dialog still holds focus until it unmounts.
 */
export function refocusAfterDialog(target: HTMLElement | null) {
  if (target) setTimeout(() => focusIfLost(target));
}

/**
 * Returns focus to the button that started a request (#4511, #4567). A button
 * disabled while its request runs cannot hold focus, so the browser drops it.
 * Call the returned function with that button when the action fails, or as it
 * starts if the button stays on screen either way. Each time `busy` changes the
 * hook checks the button; once it is enabled again it takes focus back, unless
 * the user has moved focus somewhere else meanwhile. Pass whatever disables the
 * button: a flag, or a per-row map.
 */
export function useRefocusAfterFailure(busy: unknown) {
  const pending = useRef<HTMLElement | null>(null);

  useEffect(() => {
    const target = pending.current;
    if (!target || target.matches(':disabled')) return;
    pending.current = null;
    focusIfLost(target);
  }, [busy]);

  return useCallback((target: HTMLElement | null) => {
    pending.current = target;
  }, []);
}
