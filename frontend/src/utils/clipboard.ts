// Copy-to-clipboard helper (T34). navigator.clipboard.writeText requires a
// secure context (HTTPS or localhost) and user-gesture; falls back to the
// classic hidden-textarea + document.execCommand('copy') trick for
// non-secure contexts / older browsers, matching the copy affordance's
// universal-fallback intent.
//
// This is the only module allowed to touch the async clipboard API
// (src/clipboardGuard.test.ts, issue #4436).

// A modal dialog's focus trap takes focus back from anything outside it, which
// would leave the fallback with no selection to copy. Focus can sit inside the
// dialog, or on the trap's container that wraps it (Safari does not focus a
// clicked button).
function fallbackHost(focused: Element | null): Element {
  if (!focused || focused === document.body) return document.body;
  const selector = '[role="dialog"], [role="alertdialog"]';
  return focused.closest(selector) ?? focused.querySelector(selector) ?? document.body;
}
export async function copyToClipboard(text: string): Promise<boolean> {
  if (navigator.clipboard && window.isSecureContext) {
    try {
      await navigator.clipboard.writeText(text);
      return true;
    } catch {
      // Fall through to the legacy fallback below.
    }
  }

  const previouslyFocused = document.activeElement;
  const textarea = document.createElement('textarea');
  try {
    textarea.value = text;
    // Keep it off-screen and non-interactive so it never flashes visibly.
    textarea.style.position = 'fixed';
    textarea.style.top = '-1000px';
    textarea.style.left = '-1000px';
    textarea.style.opacity = '0';
    fallbackHost(previouslyFocused).appendChild(textarea);
    textarea.focus({ preventScroll: true });
    textarea.select();
    return document.execCommand('copy');
  } catch {
    return false;
  } finally {
    textarea.remove();
    if (previouslyFocused instanceof HTMLElement && document.contains(previouslyFocused)) {
      previouslyFocused.focus({ preventScroll: true });
    }
  }
}
