import { afterEach, expect, test } from 'vitest';
import { page } from 'vitest/browser';
import { isJsdomEnvironment } from './setupTests';

// Issue #4137: setupTests.ts runs in both the jsdom and real-browser tiers, but
// its jsdom-only fetch and scroll shims must not leak into Chromium.
const tallPage = document.createElement('div');

afterEach(() => {
  tallPage.remove();
});

test('runs in a real browser, not the jsdom environment', () => {
  expect(isJsdomEnvironment()).toBe(false);
});

test('aborting fetch with an AbortController signal rejects with AbortError', async () => {
  const controller = new AbortController();
  const request = fetch('/__abort_signal_probe__', { signal: controller.signal });
  controller.abort();

  const error = await request.then(
    () => null,
    (cause: unknown) => cause,
  );

  expect(error).toBeInstanceOf(DOMException);
  expect((error as DOMException).name).toBe('AbortError');
  expect(controller.signal.aborted).toBe(true);
});

test('native window.scrollTo moves a tall page', async () => {
  await page.viewport(600, 400);
  tallPage.style.height = '3000px';
  document.body.append(tallPage);
  window.scrollTo(0, 0);
  expect(window.scrollY).toBe(0);

  window.scrollTo(0, 500);
  await new Promise((resolve) => requestAnimationFrame(resolve));

  expect(window.scrollY).toBeGreaterThan(0);
});
