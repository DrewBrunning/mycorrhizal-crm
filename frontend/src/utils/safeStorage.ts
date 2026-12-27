// localStorage access with an in-memory fallback (issue #4135).
//
// Safari private mode and sandboxed frames can make `window.localStorage`
// itself throw on access, and `getItem`/`setItem`/`removeItem` can throw a
// SecurityError or QuotaExceededError. App start-up must not crash in those
// environments: values written while storage is unavailable live in a
// module-level map for the life of the page.

const memory = new Map<string, string>();
// Keys whose last write failed: they stay authoritative in memory even if a
// later read succeeds (e.g. only setItem is blocked, quota exceeded).
const memoryOnlyKeys = new Set<string>();
// Set once a read has failed; subsequent successful writes are mirrored too so
// a session whose reads are blocked but writes work still sees its choice.
let readUnavailable = false;
let lastReadFailed = false;

/** Whether the most recent getItem call had to fall back to memory. */
export function didLastReadFail(): boolean {
  return lastReadFailed;
}

function getStorage(): Storage | null {
  if (typeof window === 'undefined') return null;
  return window.localStorage;
}

export function getItem(key: string): string | null {
  if (memoryOnlyKeys.has(key)) {
    lastReadFailed = false;
    return memory.get(key) ?? null;
  }
  try {
    const storage = getStorage();
    if (!storage) {
      readUnavailable = true;
      lastReadFailed = true;
      return memory.get(key) ?? null;
    }
    const value = storage.getItem(key);
    readUnavailable = false;
    lastReadFailed = false;
    return value;
  } catch {
    readUnavailable = true;
    lastReadFailed = true;
    return memory.get(key) ?? null;
  }
}

export function setItem(key: string, value: string): void {
  const mirrorInMemory = readUnavailable;
  if (mirrorInMemory) {
    memory.set(key, value);
  }
  try {
    const storage = getStorage();
    if (!storage) {
      memory.set(key, value);
      memoryOnlyKeys.add(key);
      return;
    }
    storage.setItem(key, value);
    memoryOnlyKeys.delete(key);
    if (!mirrorInMemory) {
      memory.delete(key);
    }
  } catch {
    memory.set(key, value);
    memoryOnlyKeys.add(key);
  }
}

export function removeItem(key: string): void {
  memory.delete(key);
  memoryOnlyKeys.delete(key);
  try {
    getStorage()?.removeItem(key);
  } catch {
    // Storage unavailable: the memory map is already cleared.
  }
}
