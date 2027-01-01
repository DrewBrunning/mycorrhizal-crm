import { existsSync } from 'node:fs';
import { dirname, join } from 'node:path';
import react from '@vitejs/plugin-react';
import { configDefaults, defineConfig } from 'vitest/config';

// The repo-root testdata/, assets/themes/, backend/ and shared/ fixtures are
// shared with the Go, Android, generator and E2E suites. Tests import them
// through `@testdata/...`, `@themes/...`, `@backend/...` and `@shared/...`
// instead of `../../../...` because Stryker runs vitest from a copy of
// frontend/ at .stryker-tmp/sandbox-*/, where the relative path points at
// nothing (10.0.0 silently dropped those test files; 10.1.0 fails the dry
// run -- #3082, #3318). Walking up from this config's directory finds the real
// repo root from both locations.
//
// MUST stay identical to findRepoRoot in vitest.browser.config.ts. It is
// duplicated rather than shared because a local import without a file
// extension makes Vite warn about its future native config loader on every
// run, and `import './x.ts'` is not type-checkable under the node tsconfig.
function findRepoRoot(): string {
  for (let dir = import.meta.dirname; ; dir = dirname(dir)) {
    if (existsSync(join(dir, 'testdata', 'contract-fixtures'))) return dir;
    if (dirname(dir) === dir) throw new Error('vitest.config.ts: repo root not found');
  }
}

const repoRoot = findRepoRoot();

// Keep date/zone/locale-sensitive unit tests deterministic across developer
// machines and CI runners. Individual timezone tests still use useTimeZone()
// to simulate another zone explicitly. The forks pool starts workers after
// this config is evaluated, so they inherit these values.
process.env.TZ = 'UTC';
process.env.LANG = 'en_US.UTF-8';

export default defineConfig({
  plugins: [react()],
  server: {
    fs: {
      // `?raw` imports of repo-root fixtures (for example @backend/... and
      // @shared/...) point outside frontend/, which Vite denies by default.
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
  test: {
    environment: 'jsdom',
    setupFiles: './src/setupTests.ts',
    // Playwright E2E tests live in e2e/ and are run separately. The
    // root-level vite.config.test.ts (build-tooling config tests, node env)
    // is included explicitly because it lives outside src/. scripts/*.test.mjs
    // covers build-tooling scripts (the bundle-size budget, issue #556) the
    // same way -- outside src/, node env via the file's own pragma.
    // *.browser.test.tsx needs a real browser (issue #2539) and is run by
    // vitest.browser.config.ts via `yarn test:browser`; vitest/browser throws
    // outside browser mode, so it must never be collected here. Uses exclude
    // (spreading configDefaults.exclude) rather than a `!` include entry: a
    // negated include silently collapses v8 coverage to zero files.
    include: [
      'src/**/*.{test,spec}.{ts,tsx}',
      'viteConfig.test.ts',
      'devProxy.test.ts',
      'scripts/*.test.mjs',
      'eslint-rules/*.test.mjs',
      'e2e/*.vitest.ts',
    ],
    exclude: [...configDefaults.exclude, 'src/**/*.browser.test.{ts,tsx}'],
    // Node >= 22 ships its own experimental localStorage global, which is
    // undefined without --localstorage-file and shadows jsdom's working one
    // Vitest 4 removed `poolOptions` (it only logged a DEPRECATED notice and
    // silently dropped this flag); `execArgv` is now a top-level option.
    pool: 'forks',
    execArgv: ['--no-experimental-webstorage'],
    // Issue #268: CI-only retry so a flaky component test is retried once
    // instead of failing the required check. The github-actions reporter
    // writes anything that only passed on retry to the job summary ("Flaky
    // Tests"), and the junit reporter emits junit.xml for the
    // dorny/test-reporter check run (test-report.yml).
    // Issue #974: retrying everywhere with no non-retried run meant a
    // 1-in-5 flake stayed green forever. GITHUB_EVENT_NAME is a default
    // Actions env var, so the nightly `schedule` run (unit-tests.yml's
    // frontend job, which runs unconditionally on schedule) gets 0 retries —
    // any flake becomes a hard failure at least once a day. PR/push keep
    // the retry-and-report-only behavior.
    retry: process.env.CI ? (process.env.GITHUB_EVENT_NAME === 'schedule' ? 0 : 1) : 0,
    // A test file that forgets to restore a spy cannot leak it into the next
    // test (issue #3468). setupTests.ts still fails the *offending* test when
    // it leaves `console.error` mocked, so the leak is visible rather than
    // silently papered over.
    restoreMocks: true,
    // Vitest's default 5s test timeout is too tight for MUI dialog tests
    // under v8 coverage instrumentation on loaded CI runners (see the
    // 13-click deselection test in ExportFieldPickerDialog.test.tsx, which
    // overrides this per-test). 10s absorbs normal CI variance while still
    // catching genuine hangs reasonably fast.
    testTimeout: 10000,
    reporters: process.env.CI
      ? ['default', ['junit', { outputFile: './junit.xml' }], 'github-actions']
      : 'default',
    // Issue #251/#267: the project-wide number stays informational; the hard
    // gate is the diff-based codecov/patch status, which reads this lcov
    // output (per-area targets in codecov.yml; frontend is 90%). `text` for
    // the CI log, `html` for a browsable artifact, `lcov` for Codecov. `json-summary` adds
    // coverage/coverage-summary.json's per-file line/branch % -- the input
    // scripts/check-coverage-ratchet.mjs (the per-file no-regression
    // ratchet, since the patch gate alone lets a PR silently zero out an
    // untouched file's existing tests) compares against the committed
    // frontend/coverage-baseline.json.
    coverage: {
      provider: 'v8',
      include: ['src/**/*.{ts,tsx}'],
      reporter: ['text', 'html', 'lcov', 'json-summary'],
      reportsDirectory: './coverage',
    },
  },
});
