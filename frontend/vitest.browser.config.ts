import { existsSync } from 'node:fs';
import { dirname, join } from 'node:path';
import react from '@vitejs/plugin-react';
import { playwright } from '@vitest/browser-playwright';
import { defineConfig } from 'vitest/config';

// Real-browser component tier (issue #2539). Same project as the jsdom suite
// but with a real Chromium layout engine: media queries, ResizeObserver /
// IntersectionObserver, scrolling and image measurement behave for real. Use it
// only for behaviour jsdom cannot prove (see docs/development/testing.md); the
// jsdom suite stays the default for everything else.
//
// MUST stay identical to findRepoRoot in vitest.config.ts (and to its
// setupFiles below). Duplicated deliberately: a local import without a file
// extension trips Vite's future-native-config-loader warning on every run.
function findRepoRoot(): string {
  for (let dir = import.meta.dirname; ; dir = dirname(dir)) {
    if (existsSync(join(dir, 'testdata', 'contract-fixtures'))) return dir;
    if (dirname(dir) === dir) throw new Error('vitest.browser.config.ts: repo root not found');
  }
}

const repoRoot = findRepoRoot();

export default defineConfig({
  plugins: [react()],
  server: {
    fs: {
      // Keep parity with vitest.config.ts: `?raw` imports of repo-root
      // fixtures point outside frontend/, which Vite denies by default.
      allow: [repoRoot],
    },
  },
  resolve: {
    alias: {
      '@testdata': join(repoRoot, 'testdata'),
      '@themes': join(repoRoot, 'assets', 'themes'),
      '@backend': join(repoRoot, 'backend'),
      '@shared': join(repoRoot, 'shared'),
    },
  },
  // Only src/index.tsx imports these, so Vite discovers them after the tests
  // have started and, on a cold cache (every CI run), reloads the page mid-test.
  // Pre-bundling them up front avoids that reload.
  optimizeDeps: {
    include: ['react-dom/client', 'web-vitals'],
  },
  test: {
    include: ['src/**/*.browser.test.tsx'],
    setupFiles: './src/setupTests.ts',
    browser: {
      enabled: true,
      provider: playwright(),
      instances: [{ browser: 'chromium' }],
      headless: true,
    },
    // A real scroll/measure pass is slower than a jsdom render but still an
    // order of magnitude below a Playwright e2e spec.
    testTimeout: 20000,
  },
});
