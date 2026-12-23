import { cleanup, render } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { focusClearancePx, focusScrollDelta, useFocusClearance } from './useFocusClearance';

// This codebase's vitest setup has no auto-cleanup and no globals: true.
afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
  document.documentElement.style.scrollPaddingTop = '';
});

beforeEach(() => {
  // jsdom has no layout; run the focus guard's next-frame work immediately.
  vi.stubGlobal('requestAnimationFrame', (callback: FrameRequestCallback) => {
    callback(0);
    return 1;
  });
  vi.spyOn(window, 'scrollBy').mockImplementation(() => {});
});

function Harness({ outside = false }: { outside?: boolean }) {
  useFocusClearance();
  return (
    <>
      <main id="main-content">
        <button type="button">Inside</button>
      </main>
      {outside && <button type="button">Outside</button>}
    </>
  );
}

function StickyHarness() {
  useFocusClearance();
  return (
    <main id="main-content">
      <div style={{ position: 'sticky', top: 64 }}>
        <button type="button">Pinned</button>
      </div>
    </main>
  );
}

function rect(top: number, bottom: number): DOMRect {
  return {
    top,
    bottom,
    left: 0,
    right: 100,
    width: 100,
    height: bottom - top,
    x: 0,
    y: top,
    toJSON: () => ({}),
  };
}

test('a control entirely under the app bar scrolls clear', () => {
  document.documentElement.style.scrollPaddingTop = '56px';
  const { getByText } = render(<Harness />);
  const button = getByText('Inside');
  vi.spyOn(button, 'getBoundingClientRect').mockReturnValue(rect(10, 40));

  button.focus();

  expect(window.scrollBy).toHaveBeenCalledWith({ top: -46, left: 0, behavior: 'auto' });
});

test('a control partly visible below the app bar is left alone', () => {
  document.documentElement.style.scrollPaddingTop = '56px';
  const { getByText } = render(<Harness />);
  const button = getByText('Inside');
  vi.spyOn(button, 'getBoundingClientRect').mockReturnValue(rect(10, 70));

  button.focus();

  expect(window.scrollBy).not.toHaveBeenCalled();
});

test('focus inside pinned sticky chrome is left alone even within its reserved band', () => {
  // ContactsPage raises scroll-padding-top by the sticky toolbar's own height,
  // so a control near the top of that toolbar sits "inside" the band. It is
  // painted above the toolbar, not hidden behind it, so scrolling it would move
  // the page up under the pointer and lose the click (#3434).
  document.documentElement.style.scrollPaddingTop = '300px';
  const { getByText } = render(<StickyHarness />);
  const button = getByText('Pinned');
  vi.spyOn(button, 'getBoundingClientRect').mockReturnValue(rect(150, 180));

  button.focus();

  expect(window.scrollBy).not.toHaveBeenCalled();
});

test('focus outside main content (chrome, drawer, dialogs) is left alone', () => {
  document.documentElement.style.scrollPaddingTop = '56px';
  const { getByText } = render(<Harness outside />);
  const button = getByText('Outside');
  vi.spyOn(button, 'getBoundingClientRect').mockReturnValue(rect(10, 40));

  button.focus();

  expect(window.scrollBy).not.toHaveBeenCalled();
});

test('a control that lost focus before the next frame is not scrolled', () => {
  document.documentElement.style.scrollPaddingTop = '56px';
  const { getByText } = render(<Harness />);
  const button = getByText('Inside');
  vi.spyOn(button, 'getBoundingClientRect').mockReturnValue(rect(10, 40));

  vi.stubGlobal('requestAnimationFrame', (callback: FrameRequestCallback) => {
    button.blur();
    callback(0);
    return 1;
  });
  button.focus();

  expect(window.scrollBy).not.toHaveBeenCalled();
});

test('the scroll delta only covers the fully obscured band', () => {
  expect(focusScrollDelta(rect(10, 40), 56)).toBe(-46);
  expect(focusScrollDelta(rect(-100, 40), 56)).toBe(-156);
  expect(focusScrollDelta(rect(10, 70), 56)).toBe(0); // partly visible
  expect(focusScrollDelta(rect(60, 90), 56)).toBe(0); // already clear
  expect(focusScrollDelta(rect(-40, 0), 56)).toBe(0); // wholly above the viewport
});

test('the clearance reads scroll-padding-top, then the app-bar variable, then its fallback', () => {
  document.documentElement.style.scrollPaddingTop = '72px';
  expect(focusClearancePx()).toBe(72);

  document.documentElement.style.scrollPaddingTop = '';
  document.documentElement.style.setProperty('--app-bar-height', '64px');
  expect(focusClearancePx()).toBe(64);

  document.documentElement.style.removeProperty('--app-bar-height');
  expect(focusClearancePx()).toBe(56);
});
