import { afterEach, describe, expect, test, vi } from 'vitest';
import * as safeStorage from './safeStorage';

function blockStorage() {
  const getItem = vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => {
    throw new DOMException('blocked', 'SecurityError');
  });
  const setItem = vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
    throw new DOMException('blocked', 'SecurityError');
  });
  const removeItem = vi.spyOn(Storage.prototype, 'removeItem').mockImplementation(() => {
    throw new DOMException('blocked', 'SecurityError');
  });
  return () => {
    getItem.mockRestore();
    setItem.mockRestore();
    removeItem.mockRestore();
  };
}

afterEach(() => {
  vi.restoreAllMocks();
  localStorage.clear();
});

describe('safeStorage', () => {
  test('reads, writes and removes values when localStorage works', () => {
    safeStorage.setItem('k', 'v');
    expect(localStorage.getItem('k')).toBe('v');
    expect(safeStorage.getItem('k')).toBe('v');
    safeStorage.removeItem('k');
    expect(localStorage.getItem('k')).toBeNull();
    expect(safeStorage.getItem('k')).toBeNull();
  });

  test('falls back to memory when storage methods throw', () => {
    const restore = blockStorage();
    try {
      expect(safeStorage.getItem('blocked-key')).toBeNull();
      safeStorage.setItem('blocked-key', 'value');
      expect(safeStorage.getItem('blocked-key')).toBe('value');
      safeStorage.removeItem('blocked-key');
      expect(safeStorage.getItem('blocked-key')).toBeNull();
    } finally {
      restore();
    }
  });

  test('uses memory when the window.localStorage getter itself throws', () => {
    const original = Object.getOwnPropertyDescriptor(window, 'localStorage');
    Object.defineProperty(window, 'localStorage', {
      configurable: true,
      get() {
        throw new DOMException('blocked', 'SecurityError');
      },
    });
    try {
      expect(safeStorage.getItem('getter-key')).toBeNull();
      expect(() => safeStorage.setItem('getter-key', 'value')).not.toThrow();
      expect(safeStorage.getItem('getter-key')).toBe('value');
      expect(() => safeStorage.removeItem('getter-key')).not.toThrow();
      expect(safeStorage.getItem('getter-key')).toBeNull();
    } finally {
      if (original) Object.defineProperty(window, 'localStorage', original);
    }
  });

  test('works without a window (SSR/Node harness)', () => {
    vi.stubGlobal('window', undefined);
    try {
      expect(safeStorage.getItem('ssr-key')).toBeNull();
      safeStorage.setItem('ssr-key', 'ssr-value');
      expect(safeStorage.getItem('ssr-key')).toBe('ssr-value');
      safeStorage.removeItem('ssr-key');
      expect(safeStorage.getItem('ssr-key')).toBeNull();
    } finally {
      vi.unstubAllGlobals();
    }
  });

  test('remembers a write that failed in memory even when reads later work', () => {
    const setItem = vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new DOMException('quota', 'QuotaExceededError');
    });
    try {
      safeStorage.setItem('only-write', 'memory-value');
      expect(safeStorage.getItem('only-write')).toBe('memory-value');
    } finally {
      setItem.mockRestore();
      safeStorage.removeItem('only-write');
    }
  });
});
