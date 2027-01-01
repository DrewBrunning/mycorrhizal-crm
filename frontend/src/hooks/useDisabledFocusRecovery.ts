import { useEffect } from 'react';

/**
 * App-wide: gives keyboard focus back to a control that lost it because it was
 * disabled while its request ran (#4579). A disabled control cannot hold focus,
 * so the browser drops it, and it stays dropped when the control comes back.
 *
 * It watches the `disabled` attribute on the whole document, so dialog footers,
 * settings saves and page buttons are covered without each one asking. The
 * focus is returned only if nothing else has taken it: moving focus or pressing
 * the pointer elsewhere meanwhile cancels it. A control that is removed rather
 * than disabled is not covered (see `useFocusAfterRemoval`).
 */
export function useDisabledFocusRecovery() {
  useEffect(() => {
    let focused: Element | null = null;
    let pending: HTMLElement | null = null;

    // A dialog catches dropped focus on a container around the control, which
    // is not the user moving elsewhere.
    const movedAway = (target: EventTarget | null) =>
      pending !== null &&
      target instanceof Node &&
      !target.contains(pending) &&
      !pending.contains(target);

    const onFocusIn = (event: FocusEvent) => {
      focused = event.target as Element;
      if (movedAway(event.target)) pending = null;
    };
    const onPointerDown = (event: Event) => {
      if (pending && !pending.contains(event.target as Node)) pending = null;
    };

    const restore = (target: HTMLElement) => {
      const active = document.activeElement;
      const lost =
        active === null ||
        active === document.body ||
        (active.closest('.MuiDialog-root') !== null && active.contains(target));
      if (lost && target.isConnected && !target.matches(':disabled')) {
        target.focus({ preventScroll: true });
      }
    };

    const observer = new MutationObserver((records) => {
      for (const { target } of records) {
        const element = target as HTMLElement;
        if (element.matches(':disabled')) {
          if (element === focused) pending = element;
        } else if (element === pending) {
          pending = null;
          // Deferred so a closing dialog can hand focus to its opener first.
          setTimeout(() => restore(element));
        }
      }
    });

    observer.observe(document.body, {
      subtree: true,
      attributes: true,
      attributeFilter: ['disabled'],
    });
    document.addEventListener('focusin', onFocusIn);
    document.addEventListener('pointerdown', onPointerDown, true);
    return () => {
      observer.disconnect();
      document.removeEventListener('focusin', onFocusIn);
      document.removeEventListener('pointerdown', onPointerDown, true);
    };
  }, []);
}
