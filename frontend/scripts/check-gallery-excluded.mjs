#!/usr/bin/env node
// #3055: the internal theme gallery must never ship. Fails when a production build
// output contains a gallery file or any code that only the gallery has.
//
//   node scripts/check-gallery-excluded.mjs [buildDir]   (default: build)
import { readdirSync, readFileSync, statSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { pathToFileURL } from 'node:url';

// Strings that exist only in src/gallery/ (page title, test ids, roles panel).
const GALLERY_MARKERS = [
  'Theme gallery (internal)',
  'gallery-roles-verdict',
  'data-testid":"gallery-',
  'ThemeGalleryPage',
];
const TEXT_EXT = /\.(js|mjs|css|html|json|map)$/;

function walk(dir) {
  return readdirSync(dir).flatMap((name) => {
    const p = join(dir, name);
    return statSync(p).isDirectory() ? walk(p) : [p];
  });
}

/** -> list of human-readable problems (empty when the build is clean). */
export function findGalleryLeaks(buildDir) {
  const problems = [];
  for (const file of walk(buildDir)) {
    if (/gallery/i.test(file.slice(buildDir.length)))
      problems.push(`gallery file in build: ${file}`);
    if (!TEXT_EXT.test(file)) continue;
    const text = readFileSync(file, 'utf8');
    for (const marker of GALLERY_MARKERS) {
      if (text.includes(marker)) problems.push(`${file} contains gallery code (${marker})`);
    }
  }
  return problems;
}

function main(argv) {
  const dir = resolve(argv[0] ?? 'build');
  const problems = findGalleryLeaks(dir);
  if (problems.length) {
    for (const p of problems) console.error(`FAIL ${p}`);
    return 1;
  }
  console.log(`ok: no gallery asset or code in ${dir}`);
  return 0;
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  process.exit(main(process.argv.slice(2)));
}
