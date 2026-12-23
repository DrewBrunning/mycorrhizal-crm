import { vi } from 'vitest';

/**
 * Console messages that mean a framework bug (React/MUI), not application
 * logging. Kept here rather than in `setupTests.ts` so both the global wrapper
 * and `silenceAppConsoleErrors()` share one list (issue #3468).
 */
export const FRAMEWORK_WARNING_PATTERNS: RegExp[] = [
  /^Warning: /, // React development warnings (keys, act(), DOM nesting, controlled inputs, …)
  /^MUI: /, // MUI runtime warnings (out-of-range select values, invalid props, …)
  /not wrapped in act\(/,
  /validateDOMNesting/,
];

export function consoleMessageText(args: unknown[]): string {
  return args.map((a) => (typeof a === 'string' ? a : String(a))).join(' ');
}

export function isFrameworkWarning(args: unknown[]): boolean {
  const text = consoleMessageText(args);
  return FRAMEWORK_WARNING_PATTERNS.some((p) => p.test(text));
}

/**
 * The test-side replacement for `vi.spyOn(console, 'error').mockImplementation(() => {})`.
 *
 * Many hook/component tests deliberately make the app log a handled API error
 * and then silence that log. Blanket-silencing `console.error` also swallowed
 * React/MUI warnings, defeating `setupTests.ts`'s framework-warning guard
 * (issue #3468). This spy drops ordinary application errors but forwards
 * anything matching `FRAMEWORK_WARNING_PATTERNS` to the wrapper already
 * installed by `setupTests.ts`, so the warning is recorded and fails the test.
 *
 * The returned spy still records every call, so tests can assert on the
 * application error they expected to see.
 */
export function silenceAppConsoleErrors() {
  const forwardTo = console.error;
  return vi.spyOn(console, 'error').mockImplementation((...args: unknown[]) => {
    if (isFrameworkWarning(args)) forwardTo(...args);
  });
}
