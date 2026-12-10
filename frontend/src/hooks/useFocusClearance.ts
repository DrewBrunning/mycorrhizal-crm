import { useEffect } from 'react';
import { APP_BAR_HEIGHT, APP_BAR_HEIGHT_VAR } from '../appBarHeight';

// Issue #3333: a Shift+Tab can land focus on a control that is already inside
// the viewport but sitting entirely behind the fixed app bar. The browser only
// scrolls a control into view when it considers it off-screen, so the global
// `scroll-padding-top` (WCAG 2.2 SC 2.4.11, #3210) never gets a chance to
// apply -- and on a slow runner the E2E backwards walk catches the control
// obscured. This guard notices that exact case and scrolls it clear.
//
// Only content inside `#main-content` participates: the app bar, drawer and
// dialogs deliberately overlay the page (and are already kept clear by their
// own `scroll-padding`), so moving the document under them would be wrong.

/** Fallback clearance when the computed value is unavailable (e.g. jsdom). */
const FALLBACK_CLEARANCE_PX = APP_BAR_HEIGHT.xs;

/**
 * How far to scroll so a focused control clears the reserved top padding.
 *
 * Zero unless the control is *entirely* inside the obscured band at the top
 * of the viewport: WCAG 2.2 SC 2.4.11 at AA allows a control to be partly
 * covered, and a control that is wholly above the viewport will be scrolled
 * into view by the browser itself.
 */
export function focusScrollDelta(
  rect: Pick<DOMRect, 'top' | 'bottom'>,
  clearancePx: number,
): number {
  if (rect.bottom <= 0) return 0;
  if (rect.top >= clearancePx) return 0;
  if (rect.bottom > clearancePx) return 0;
  return rect.top - clearancePx;
}

/**
 * The page's reserved top clearance, read from the same generated custom
 * property that `scroll-padding-top` uses. Pages with extra sticky chrome
 * (contacts, contact detail) raise `scroll-padding-top` at runtime, so reading
 * the computed padding keeps this guard in step with them.
 */
export function focusClearancePx(): number {
  if (typeof window === 'undefined') return FALLBACK_CLEARANCE_PX;
  const root = getComputedStyle(document.documentElement);
  const padding = Number.parseFloat(root.scrollPaddingTop);
  if (Number.isFinite(padding)) return padding;
  const barHeight = Number.parseFloat(root.getPropertyValue(APP_BAR_HEIGHT_VAR));
  return Number.isFinite(barHeight) ? barHeight : FALLBACK_CLEARANCE_PX;
}

/**
 * True when the control is part of pinned page chrome (the sticky contacts
 * toolbar, the contact page's jump nav) rather than the content behind it.
 *
 * Such a control is painted above the chrome, so it is never obscured by it.
 * It must be exempt from this guard because the same pages raise
 * `scroll-padding-top` by that chrome's own height: a control near the top of
 * a sticky toolbar then looks like it is "entirely inside the obscured band",
 * and scrolling it clear moves the page *up* under the pointer. Issue #3434:
 * the mousedown that focused the bulk bar's Merge button moved it before
 * mouseup, so the click landed on the toolbar instead and the dialog never
 * opened.
 */
function isInsidePinnedChrome(target: HTMLElement): boolean {
  for (let element: HTMLElement | null = target; element; element = element.parentElement) {
    const position = getComputedStyle(element).position;
    if (position === 'sticky' || position === 'fixed') return true;
  }
  return false;
}

/**
 * Keeps keyboard focus visible: a control that lands entirely behind the fixed
 * app bar is scrolled clear on the next frame (after the browser's own
 * scroll-into-view has settled).
 */
export function useFocusClearance(): void {
  useEffect(() => {
    const handleFocusIn = (event: FocusEvent) => {
      const target = event.target;
      if (!(target instanceof HTMLElement)) return;
      if (!target.closest('#main-content')) return;
      if (isInsidePinnedChrome(target)) return;
      requestAnimationFrame(() => {
        if (document.activeElement !== target) return;
        const delta = focusScrollDelta(target.getBoundingClientRect(), focusClearancePx());
        if (delta === 0) return;
        window.scrollBy({ top: delta, left: 0, behavior: 'auto' });
      });
    };

    document.addEventListener('focusin', handleFocusIn);
    return () => document.removeEventListener('focusin', handleFocusIn);
  }, []);
}
