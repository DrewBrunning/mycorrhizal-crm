import { type RefObject, useEffect, useRef } from 'react';

/** The `aria-keyshortcuts` value for the global search field (#3048). */
export const SEARCH_SHORTCUT_ARIA = 'Control+K Meta+K';

function isTypingTarget(target: EventTarget | null): boolean {
  if (!(target instanceof HTMLElement)) return false;
  // `closest` as well as isContentEditable: the property is inherited from an
  // editable ancestor, and jsdom does not implement it.
  if (
    target.isContentEditable ||
    target.closest('[contenteditable]:not([contenteditable="false"])')
  )
    return true;
  const tag = target.tagName;
  return tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT';
}

/**
 * #3048: Ctrl/⌘+K focuses the global search field from anywhere except while
 * the user is typing in an input, textarea or contenteditable. When no field
 * is mounted (the phone AppBar has only a search button), `onNoField` runs
 * instead -- the shell opens `/search` there.
 */
export function useSearchShortcut(
  inputRef: RefObject<HTMLInputElement | null>,
  onNoField: () => void,
  enabled = true,
): void {
  // Read the latest callback without re-binding the listener on every render.
  const fallbackRef = useRef(onNoField);
  useEffect(() => {
    fallbackRef.current = onNoField;
  });

  useEffect(() => {
    if (!enabled) return;
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.defaultPrevented || event.altKey || event.shiftKey) return;
      if (!(event.ctrlKey || event.metaKey) || event.key.toLowerCase() !== 'k') return;
      if (isTypingTarget(event.target)) return;
      // Browsers bind Ctrl+K to their own search bar.
      event.preventDefault();
      const input = inputRef.current;
      if (input) {
        input.focus();
        input.select();
      } else {
        fallbackRef.current();
      }
    };
    document.addEventListener('keydown', onKeyDown);
    return () => document.removeEventListener('keydown', onKeyDown);
  }, [inputRef, enabled]);
}
