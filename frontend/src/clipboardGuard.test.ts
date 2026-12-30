import { readdirSync, readFileSync, statSync } from 'node:fs';
import { join, relative } from 'node:path';
import { expect, test } from 'vitest';

// Issue #4436: navigator.clipboard is missing on plain-HTTP origins and can be
// denied, so every copy action goes through copyToClipboard(), which falls back
// and reports failure. A direct call would silently lose a one-time secret.
const SRC_ROOT = join(process.cwd(), 'src');
const HELPER = join('utils', 'clipboard.ts');
const DIRECT_CLIPBOARD = /\bnavigator\s*\??\.\s*clipboard\b/;

function collectSourceFiles(dir: string, acc: string[] = []): string[] {
  for (const entry of readdirSync(dir)) {
    const full = join(dir, entry);
    if (statSync(full).isDirectory()) {
      // Test helpers fake the clipboard; they never ship.
      if (entry === 'testSupport') continue;
      collectSourceFiles(full, acc);
    } else if (/\.(ts|tsx)$/.test(entry) && !/\.test\.tsx?$/.test(entry)) {
      acc.push(full);
    }
  }
  return acc;
}

test('only utils/clipboard.ts touches navigator.clipboard', () => {
  const users = collectSourceFiles(SRC_ROOT)
    .filter((file) => DIRECT_CLIPBOARD.test(readFileSync(file, 'utf8')))
    .map((file) => relative(SRC_ROOT, file))
    .sort();
  expect(users).toEqual([HELPER]);
});
