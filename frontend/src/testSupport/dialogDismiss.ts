import { act, fireEvent, screen, within } from '@testing-library/react';
import { vi } from 'vitest';

/** The ways a user can ask an open dialog to close. */
export const DISMISSALS = ['Cancel', 'Escape', 'backdrop'] as const;
export type Dismissal = (typeof DISMISSALS)[number];

/**
 * Ask the open dialog to close, then run out its exit transition. A closing
 * MUI dialog stays in the DOM until that transition ends, so asserting "still
 * open" right after the event would pass even when the dialog is closing.
 */
export function attemptDismiss(how: Dismissal) {
  const dialog = screen.getByRole('dialog');
  vi.useFakeTimers();
  try {
    if (how === 'Cancel') {
      fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));
    } else if (how === 'Escape') {
      fireEvent.keyDown(dialog, { key: 'Escape' });
    } else {
      const container = dialog.closest('.MuiDialog-container');
      if (!container) throw new Error('dialog container not found');
      fireEvent.mouseDown(container);
      fireEvent.click(container);
    }
    act(() => {
      vi.advanceTimersByTime(2000);
    });
  } finally {
    vi.useRealTimers();
  }
}

/** A promise the test settles itself, to hold a request in flight. */
export function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (reason: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}
