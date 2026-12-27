// @vitest-environment node
import { describe, expect, test } from 'vitest';
import mainConfig from '../playwright.config';
import mockConfig from '../playwright.mock.config';

function patternsOf(value: unknown): Array<string | RegExp> {
  if (Array.isArray(value)) return value as Array<string | RegExp>;
  if (value === undefined) return [];
  return [value as string | RegExp];
}

function matchesAny(patterns: Array<string | RegExp>, value: string): boolean {
  return patterns.some((pattern) =>
    typeof pattern === 'string' ? value.includes(pattern) : pattern.test(value),
  );
}

const MOCK_SPEC = 'e2e/mock/smoke.spec.ts';

describe('mock E2E Playwright configuration (#4138)', () => {
  test('the normal E2E config ignores e2e/mock at the top level and on browser projects', () => {
    expect(matchesAny(patternsOf(mainConfig.testIgnore), MOCK_SPEC)).toBe(true);
    const chromium = mainConfig.projects?.find((project) => project.name === 'chromium');
    const firefox = mainConfig.projects?.find((project) => project.name === 'firefox');
    expect(matchesAny(patternsOf(chromium?.testIgnore), MOCK_SPEC)).toBe(true);
    expect(matchesAny(patternsOf(firefox?.testIgnore), MOCK_SPEC)).toBe(true);
  });

  test('the mock config runs e2e/mock on port 7310 via dev:mock with no global setup', () => {
    expect(mockConfig.testDir).toBe('./e2e/mock');
    expect(mockConfig.globalSetup).toBeUndefined();
    expect(mockConfig.use?.baseURL).toBe('http://localhost:7310');
    expect(mockConfig.webServer).toMatchObject({ url: 'http://localhost:7310' });
    expect(JSON.stringify(mockConfig.webServer)).toContain('dev:mock');
  });
});
