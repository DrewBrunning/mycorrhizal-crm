// @vitest-environment node
//
// Tests for local/no-raw-fetch-stub (issue #3511). The rule is parse-only, so
// each case is linted through a real flat config rather than a RuleTester.
import { ESLint } from 'eslint';
import tseslint from 'typescript-eslint';
import { describe, expect, test } from 'vitest';
import rule from './no-raw-fetch-stub.js';

const eslint = new ESLint({
  cwd: import.meta.dirname,
  overrideConfigFile: true,
  overrideConfig: [
    {
      files: ['**/*.ts'],
      languageOptions: { parser: tseslint.parser },
      plugins: { local: { rules: { 'no-raw-fetch-stub': rule } } },
      rules: { 'local/no-raw-fetch-stub': 'error' },
    },
  ],
});

async function lint(source) {
  const [result] = await eslint.lintText(source, { filePath: 'src/api/example.test.ts' });
  return result.messages;
}

describe('local/no-raw-fetch-stub', () => {
  test('reports vi.stubGlobal("fetch") in single or double quotes', async () => {
    const messages = await lint(
      'vi.stubGlobal(\'fetch\', vi.fn());\nvi.stubGlobal("fetch", vi.fn());\n',
    );
    expect(messages.map((m) => [m.ruleId, m.line])).toEqual([
      ['local/no-raw-fetch-stub', 1],
      ['local/no-raw-fetch-stub', 2],
    ]);
  });

  test('reports vi.spyOn(globalThis, "fetch") and globalThis.fetch assignment', async () => {
    const messages = await lint("vi.spyOn(globalThis, 'fetch');\nglobalThis.fetch = vi.fn();\n");
    expect(messages.map((m) => [m.ruleId, m.line])).toEqual([
      ['local/no-raw-fetch-stub', 1],
      ['local/no-raw-fetch-stub', 2],
    ]);
  });

  test('ignores other globals, lookalike names and real fetch calls', async () => {
    const messages = await lint(`
      vi.stubGlobal('ResizeObserver', vi.fn());
      vi.stubGlobal('fetchMock', vi.fn());
      vi.spyOn(navigator, 'clipboard');
      await fetch('/api/v1/health');
      const fetched = { fetch: 1 };
    `);
    expect(messages).toEqual([]);
  });
});
