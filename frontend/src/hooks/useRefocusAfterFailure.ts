import { useCallback, useEffect, useRef } from 'react';

/**
 * Returns focus to the button whose action failed (#4511). A button disabled
 * while its request runs cannot hold focus, so the browser drops it to
 * <body>. Call the returned function with that button when the action fails;
 * once `busy` is false (the button is enabled again) it takes focus back,
 * unless the user has moved focus somewhere else meanwhile.
 */
export function useRefocusAfterFailure(busy: boolean) {
  const pending = useRef<HTMLElement | null>(null);

  useEffect(() => {
    const target = pending.current;
    if (busy || !target) return;
    pending.current = null;
    if (document.activeElement === document.body) target.focus();
  }, [busy]);

  return useCallback((target: HTMLElement) => {
    pending.current = target;
  }, []);
}
