import { mkdirSync, mkdtempSync, readFileSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { expect, test } from 'vitest';
import { findGalleryLeaks } from './check-gallery-excluded.mjs';

function build(files) {
  const dir = mkdtempSync(join(tmpdir(), 'build-'));
  for (const [name, text] of Object.entries(files)) {
    const p = join(dir, name);
    mkdirSync(join(p, '..'), { recursive: true });
    writeFileSync(p, text);
  }
  return dir;
}

test('a clean production build passes', () => {
  const dir = build({
    'index.html': '<div id=root></div>',
    'assets/index-abc.js': 'console.log("app")',
  });
  expect(findGalleryLeaks(dir)).toEqual([]);
});

test('a gallery file name is flagged', () => {
  const dir = build({ 'gallery.html': '<html></html>', 'assets/gallery-1.js': '1' });
  expect(findGalleryLeaks(dir).join('\n')).toMatch(/gallery file in build/);
});

test('gallery-only code in a bundle is flagged even when the file name is innocent', () => {
  const dir = build({ 'assets/index-abc.js': 'x="gallery-roles-verdict"' });
  expect(findGalleryLeaks(dir).join('\n')).toMatch(/contains gallery code/);
});

test('the production vite config builds only index.html (no gallery input)', () => {
  const config = readFileSync(join(process.cwd(), 'vite.config.ts'), 'utf8');
  expect(config).not.toMatch(/gallery/i);
});

test('the gallery has its own build config and entry', () => {
  const gallery = readFileSync(join(process.cwd(), 'vite.gallery.config.ts'), 'utf8');
  expect(gallery).toMatch(/input: 'gallery\.html'/);
  expect(gallery).toMatch(/outDir: 'build-gallery'/);
});
