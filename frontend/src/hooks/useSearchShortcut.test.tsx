import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { useRef } from 'react';
import { afterEach, expect, test, vi } from 'vitest';
import { useSearchShortcut } from './useSearchShortcut';

afterEach(cleanup);

// #3048: Ctrl/⌘+K focuses the global search field from anywhere except while
// the user is typing; with no field mounted (below `sm`) it runs the fallback.
function Harness({ withField, onFallback }: { withField: boolean; onFallback: () => void }) {
  const ref = useRef<HTMLInputElement>(null);
  useSearchShortcut(ref, onFallback);
  return (
    <div>
      {withField && <input aria-label="global search" ref={ref} />}
      <input aria-label="other input" />
      <textarea aria-label="other textarea" />
      {/* biome-ignore lint/a11y/useSemanticElements: the case under test is a contenteditable (rich-text editor), not a native field */}
      <div
        aria-label="editor"
        role="textbox"
        contentEditable
        suppressContentEditableWarning
        tabIndex={0}
      >
        text
      </div>
      <button type="button">plain button</button>
    </div>
  );
}

test('Ctrl+K focuses the search field from a non-editable element', () => {
  const fallback = vi.fn();
  render(<Harness withField onFallback={fallback} />);
  const button = screen.getByRole('button', { name: 'plain button' });
  button.focus();
  const event = fireEvent.keyDown(button, { key: 'k', ctrlKey: true });
  expect(screen.getByLabelText('global search')).toHaveFocus();
  // The browser's own Ctrl+K (address-bar search) must not also fire.
  expect(event).toBe(false);
  expect(fallback).not.toHaveBeenCalled();
});

test('⌘+K focuses the search field', () => {
  render(<Harness withField onFallback={vi.fn()} />);
  fireEvent.keyDown(document.body, { key: 'K', metaKey: true });
  expect(screen.getByLabelText('global search')).toHaveFocus();
});

test.each([
  ['an input', 'other input'],
  ['a textarea', 'other textarea'],
  ['a contenteditable', 'editor'],
])('does not steal focus from %s', (_kind, label) => {
  const fallback = vi.fn();
  render(<Harness withField onFallback={fallback} />);
  const field = screen.getByLabelText(label);
  field.focus();
  const event = fireEvent.keyDown(field, { key: 'k', ctrlKey: true });
  expect(field).toHaveFocus();
  expect(event).toBe(true);
  expect(fallback).not.toHaveBeenCalled();
});

test('plain K, Alt+Ctrl+K and Ctrl+other keys are ignored', () => {
  const fallback = vi.fn();
  render(<Harness withField onFallback={fallback} />);
  const field = screen.getByLabelText('global search');
  fireEvent.keyDown(document.body, { key: 'k' });
  fireEvent.keyDown(document.body, { key: 'k', ctrlKey: true, altKey: true });
  fireEvent.keyDown(document.body, { key: 'j', ctrlKey: true });
  expect(field).not.toHaveFocus();
  expect(fallback).not.toHaveBeenCalled();
});

test('with no search field mounted, Ctrl+K runs the fallback', () => {
  const fallback = vi.fn();
  render(<Harness withField={false} onFallback={fallback} />);
  const event = fireEvent.keyDown(document.body, { key: 'k', ctrlKey: true });
  expect(fallback).toHaveBeenCalledTimes(1);
  expect(event).toBe(false);
});

test('the listener is removed on unmount', () => {
  const fallback = vi.fn();
  const { unmount } = render(<Harness withField={false} onFallback={fallback} />);
  unmount();
  fireEvent.keyDown(document.body, { key: 'k', ctrlKey: true });
  expect(fallback).not.toHaveBeenCalled();
});
