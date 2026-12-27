import { afterEach, expect, test, vi } from 'vitest';
import { copyToClipboard } from './clipboard';

afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

test('uses navigator.clipboard.writeText in a secure context', async () => {
  const writeText = vi.fn().mockResolvedValue(undefined);
  vi.stubGlobal('navigator', { clipboard: { writeText } });
  vi.stubGlobal('window', { ...window, isSecureContext: true });

  const ok = await copyToClipboard('hello');

  expect(writeText).toHaveBeenCalledWith('hello');
  expect(ok).toBe(true);
});

test('falls back to document.execCommand when clipboard.writeText throws', async () => {
  const writeText = vi.fn().mockRejectedValue(new Error('denied'));
  vi.stubGlobal('navigator', { clipboard: { writeText } });
  vi.stubGlobal('window', { ...window, isSecureContext: true });
  const execCommand = vi.fn().mockReturnValue(true);
  document.execCommand = execCommand;

  const ok = await copyToClipboard('hello');

  expect(execCommand).toHaveBeenCalledWith('copy');
  expect(ok).toBe(true);
});

test('falls back to document.execCommand in a non-secure context', async () => {
  vi.stubGlobal('navigator', { clipboard: undefined });
  const execCommand = vi.fn().mockReturnValue(true);
  document.execCommand = execCommand;

  const ok = await copyToClipboard('hello');

  expect(execCommand).toHaveBeenCalledWith('copy');
  expect(ok).toBe(true);
});

test('returns false when every copy mechanism fails', async () => {
  vi.stubGlobal('navigator', { clipboard: undefined });
  document.execCommand = vi.fn().mockReturnValue(false);

  const ok = await copyToClipboard('hello');

  expect(ok).toBe(false);
});

function createFocusedTrigger(): HTMLButtonElement {
  const button = document.createElement('button');
  button.textContent = 'Copy';
  document.body.appendChild(button);
  button.focus();
  expect(document.activeElement).toBe(button);
  return button;
}

afterEach(() => {
  document.body.replaceChildren();
});

test('removes the temporary textarea and restores focus after a successful fallback copy', async () => {
  vi.stubGlobal('navigator', { clipboard: undefined });
  document.execCommand = vi.fn().mockReturnValue(true);
  const trigger = createFocusedTrigger();

  const ok = await copyToClipboard('hello');

  expect(ok).toBe(true);
  expect(document.querySelector('textarea')).toBeNull();
  expect(document.activeElement).toBe(trigger);
});

test('removes the textarea, restores focus and returns false when execCommand throws', async () => {
  vi.stubGlobal('navigator', { clipboard: undefined });
  document.execCommand = vi.fn(() => {
    throw new Error('copy not supported');
  });
  const trigger = createFocusedTrigger();

  const ok = await copyToClipboard('hello');

  expect(ok).toBe(false);
  expect(document.querySelector('textarea')).toBeNull();
  expect(document.activeElement).toBe(trigger);
});

test('removes the textarea, restores focus and returns false when execCommand returns false', async () => {
  vi.stubGlobal('navigator', { clipboard: undefined });
  document.execCommand = vi.fn().mockReturnValue(false);
  const trigger = createFocusedTrigger();

  const ok = await copyToClipboard('hello');

  expect(ok).toBe(false);
  expect(document.querySelector('textarea')).toBeNull();
  expect(document.activeElement).toBe(trigger);
});

test('does not throw when the trigger is removed during the fallback copy', async () => {
  vi.stubGlobal('navigator', { clipboard: undefined });
  const trigger = createFocusedTrigger();
  document.execCommand = vi.fn(() => {
    trigger.remove();
    return true;
  });

  const ok = await copyToClipboard('hello');

  expect(ok).toBe(true);
  expect(document.querySelector('textarea')).toBeNull();
  expect(document.activeElement).toBe(document.body);
});
