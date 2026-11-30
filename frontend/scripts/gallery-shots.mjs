#!/usr/bin/env node
import { execFileSync } from 'node:child_process';
// Full-page PNG of the internal theme gallery for every theme x mode (#3055):
//
//   npm run theme:gallery-shots -- --out <dir> [--theme <id>] [--no-build]
//
// Writes <dir>/<id>-<light|dark>.png from the gallery build. Not committed: each
// theme PR attaches its own output. Needs no backend or login.
import { mkdirSync, readdirSync, readFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { chromium } from '@playwright/test';
import { preview } from 'vite';

const args = process.argv.slice(2);
const arg = (name) => (args.includes(name) ? args[args.indexOf(name) + 1] : undefined);
const out = resolve(arg('--out') ?? 'gallery-shots');
const only = arg('--theme');

const themesDir = resolve(process.cwd(), '../assets/themes');
const ids = readdirSync(themesDir)
  .filter((f) => f.endsWith('.json') && f !== 'theme.schema.json')
  .map((f) => JSON.parse(readFileSync(join(themesDir, f), 'utf8')).id)
  .filter((id) => !only || id === only)
  .sort();
if (ids.length === 0) {
  console.error(only ? `no theme "${only}" in assets/themes` : 'no themes found');
  process.exit(1);
}

if (!args.includes('--no-build')) {
  execFileSync('npx', ['vite', 'build', '--config', 'vite.gallery.config.ts'], {
    stdio: 'inherit',
  });
}

mkdirSync(out, { recursive: true });
const server = await preview({
  configFile: resolve('vite.gallery.config.ts'),
  preview: { port: 0, strictPort: false, host: 'localhost' },
});
const url = server.resolvedUrls?.local?.[0];
const browser = await chromium.launch();
try {
  const page = await browser.newPage({ viewport: { width: 1280, height: 900 } });
  for (const id of ids) {
    for (const mode of ['light', 'dark']) {
      await page.goto(`${url}gallery.html?theme=${id}&mode=${mode}`);
      await page.getByTestId('gallery-title').waitFor();
      await page.evaluate(() => document.fonts.ready);
      const file = join(out, `${id}-${mode}.png`);
      await page.screenshot({ path: file, fullPage: true });
      console.log(`wrote ${file}`);
    }
  }
} finally {
  await browser.close();
  await new Promise((done) => server.httpServer.close(done));
}
