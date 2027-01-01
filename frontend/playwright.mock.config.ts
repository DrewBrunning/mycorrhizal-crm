import { defineConfig, devices } from '@playwright/test';

/**
 * Playwright configuration for the mock-API smoke (issue #4138).
 *
 * A SEPARATE config from playwright.config.ts, like the gallery and
 * service-worker suites: it runs the Vite dev server in mock-API mode
 * (`yarn dev:mock`) on :7310, needs no Go backend or globalSetup, and the main
 * suite ignores e2e/mock/.
 *
 * Run:  cd frontend && yarn test:e2e:mock
 */
const port = 7310;
const baseURL = `http://localhost:${port}`;

export default defineConfig({
  testDir: './e2e/mock',
  fullyParallel: true,
  forbidOnly: !!process.env.CI,
  retries: process.env.CI ? 1 : 0,
  reporter: process.env.CI ? [['list'], ['github']] : [['list']],

  webServer: {
    command: `yarn dev:mock --port ${port} --strictPort`,
    url: baseURL,
    reuseExistingServer: !process.env.CI,
    timeout: 120_000,
  },

  use: {
    baseURL,
    locale: 'en-US',
    timezoneId: 'UTC',
    trace: 'on-first-retry',
    screenshot: 'only-on-failure',
    video: 'on-first-retry',
  },

  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
  timeout: 30_000,
  expect: { timeout: 5_000 },
});
