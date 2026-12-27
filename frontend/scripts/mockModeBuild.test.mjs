// @vitest-environment node
//
// Issue #4138: mock mode is DEV-only. `src/index.tsx` guards its dynamic import
// of the browser Mock Service Worker with `import.meta.env.DEV`, so neither a
// normal production build nor a build that happens to carry VITE_MOCK_API=1
// may emit the MSW worker script or bundle any msw/mockServiceWorker code.
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { afterAll, describe, expect, test } from 'vitest';

const FRONTEND_DIR = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const VITE_BIN = path.join(FRONTEND_DIR, 'node_modules', '.bin', 'vite');
const CACHE_DIR = path.join(FRONTEND_DIR, 'node_modules', '.cache');
fs.mkdirSync(CACHE_DIR, { recursive: true });
const TMP_ROOT = fs.mkdtempSync(path.join(CACHE_DIR, 'mock-mode-build-'));

afterAll(() => {
  fs.rmSync(TMP_ROOT, { recursive: true, force: true });
});

function listFiles(dir) {
  const out = [];
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) out.push(...listFiles(full));
    else out.push(full);
  }
  return out;
}

function buildWith(mockEnv) {
  const outDir = path.join(TMP_ROOT, mockEnv ? 'with-mock' : 'without-mock');
  const env = { ...process.env, NODE_ENV: 'production' };
  delete env.VITE_MOCK_API;
  if (mockEnv) env.VITE_MOCK_API = '1';
  const result = spawnSync(VITE_BIN, ['build', '--outDir', outDir, '--emptyOutDir'], {
    cwd: FRONTEND_DIR,
    env,
    encoding: 'utf8',
    timeout: 180_000,
  });
  if (result.status !== 0) {
    throw new Error(
      `vite build (VITE_MOCK_API=${mockEnv ? '1' : 'unset'}) failed:\n${result.stdout}\n${result.stderr}`,
    );
  }
  return outDir;
}

function findMockLeaks(outDir) {
  const files = listFiles(outDir);
  const workerFiles = files
    .map((file) => path.relative(outDir, file))
    .filter((file) => /mockServiceWorker/i.test(file));
  const textFiles = files.filter((file) =>
    /\.(?:js|mjs|css|html|json|webmanifest|svg|txt)$/i.test(file),
  );
  const contentLeaks = textFiles
    .map((file) => path.relative(outDir, file))
    .filter((file) =>
      /msw|mockServiceWorker/i.test(fs.readFileSync(path.join(outDir, file), 'utf8')),
    );
  return { workerFiles, contentLeaks };
}

describe('production builds exclude mock API code (#4138)', () => {
  test('a production build without VITE_MOCK_API contains no msw or mock worker', () => {
    const outDir = buildWith(false);
    expect(fs.existsSync(path.join(outDir, 'index.html'))).toBe(true);
    expect(findMockLeaks(outDir)).toEqual({ workerFiles: [], contentLeaks: [] });
  }, 240_000);

  test('a production build with VITE_MOCK_API=1 still contains no msw or mock worker', () => {
    const outDir = buildWith(true);
    expect(fs.existsSync(path.join(outDir, 'index.html'))).toBe(true);
    expect(findMockLeaks(outDir)).toEqual({ workerFiles: [], contentLeaks: [] });
  }, 240_000);
});
