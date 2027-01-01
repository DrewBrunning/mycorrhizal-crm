import { defineConfig, devices } from '@playwright/test';

/**
 * Playwright configuration for the internal theme gallery (#3055).
 *
 * A SEPARATE config, like playwright.sw.config.ts: the gallery is its own Vite
 * build (vite.gallery.config.ts) served statically, so it needs no backend,
 * login, docker image or data -- which is what makes its axe sweep cheap
 * enough to run on every PR. The main config ignores e2e/gallery/.
 *
 * Run:  cd frontend && npx playwright test -c playwright.gallery.config.ts
 */
const port = Number(process.env.GALLERY_PORT || 7310);
const baseURL = `http://localhost:${port}`;

export default defineConfig({
  testDir: './e2e/gallery',
  fullyParallel: true,
  forbidOnly: !!process.env.CI,
  retries: process.env.CI ? 1 : 0,
  reporter: process.env.CI ? [['list'], ['github']] : [['list']],
  outputDir: 'test-results-gallery',

  webServer: {
    command: `npx vite build --config vite.gallery.config.ts && npx vite preview --config vite.gallery.config.ts --port ${port} --strictPort`,
    url: `${baseURL}/gallery.html`,
    reuseExistingServer: !process.env.CI,
    timeout: 180_000,
  },

  use: {
    baseURL,
    locale: 'en-US',
    timezoneId: 'UTC',
    trace: 'on-first-retry',
  },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
  timeout: 60_000,
  expect: { timeout: 10_000 },
});
