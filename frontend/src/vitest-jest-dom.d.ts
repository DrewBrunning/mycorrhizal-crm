// @vitest/browser 5 ships built-in DOM matcher types whose `toHaveTextContent`
// accepts only string|number, while the runtime matcher registered by
// @testing-library/jest-dom/vitest (see src/setupTests.ts) also accepts RegExp.
// Restore the jest-dom signature for the shared Vitest `Assertion` interface.
import '@testing-library/jest-dom/vitest';

declare module 'vitest' {
  interface Assertion<R, _T> {
    toHaveTextContent(text: string | RegExp, options?: { normalizeWhitespace: boolean }): R;
  }
}
