import { fireEvent } from '@testing-library/react';
import { vi } from 'vitest';

/**
 * How the browser's copy mechanisms behave (issue #4436):
 * - `working`: secure context, `navigator.clipboard.writeText` resolves
 * - `unavailable`: plain-HTTP origin, no `navigator.clipboard`; the legacy copy works
 * - `denied`: secure context, `writeText` rejects; the legacy copy works
 * - `broken`: no `navigator.clipboard` and the legacy copy fails too
 */
export type ClipboardMode = 'working' | 'unavailable' | 'denied' | 'broken';

let restores: (() => void)[] = [];

function override(target: object, key: string, value: unknown) {
  const original = Object.getOwnPropertyDescriptor(target, key);
  Object.defineProperty(target, key, { configurable: true, writable: true, value });
  restores.push(() => {
    if (original) Object.defineProperty(target, key, original);
    else Reflect.deleteProperty(target, key);
  });
}

/** What `execCommand('copy')` would take: the selection of the *focused* field. */
function focusedSelection(): string {
  const active = document.activeElement;
  if (!(active instanceof HTMLTextAreaElement || active instanceof HTMLInputElement)) return '';
  return active.value.slice(active.selectionStart ?? 0, active.selectionEnd ?? 0);
}

/**
 * Installs a fake clipboard and returns the texts that reached it. The legacy
 * path copies only what is focused and selected, as browsers do, so a textarea
 * that lost focus to a dialog's focus trap copies nothing.
 * Undo it with `restoreClipboard()` in `afterEach`.
 */
export function installClipboard(mode: ClipboardMode): string[] {
  const copied: string[] = [];
  const writeText = vi.fn(async (text: string) => {
    if (mode === 'denied') throw new Error('denied');
    copied.push(text);
  });
  const hasAsyncClipboard = mode === 'working' || mode === 'denied';
  override(window, 'isSecureContext', hasAsyncClipboard);
  override(navigator, 'clipboard', hasAsyncClipboard ? { writeText } : undefined);
  override(
    document,
    'execCommand',
    vi.fn((command: string) => {
      const text = focusedSelection();
      if (command !== 'copy' || mode === 'broken' || text === '') return false;
      copied.push(text);
      return true;
    }),
  );
  return copied;
}

export function restoreClipboard() {
  for (const restore of restores.reverse()) restore();
  restores = [];
}

/** `fireEvent.click` alone does not move focus to the button; a real click does. */
export function focusAndClick(element: HTMLElement) {
  element.focus();
  fireEvent.click(element);
}
