import { readFileSync } from 'node:fs';
import jsxA11y from 'eslint-plugin-jsx-a11y';
import react from 'eslint-plugin-react';
import reactHooks from 'eslint-plugin-react-hooks';
import security from 'eslint-plugin-security';
import tseslint from 'typescript-eslint';
import noRawErrorMessage from './eslint-rules/no-raw-error-message.js';
import noRawFetchStub from './eslint-rules/no-raw-fetch-stub.js';

// Repo-local rules (issue #2920, #3511). Tested by eslint-rules/*.test.mjs.
const localRules = {
  rules: {
    'no-raw-error-message': noRawErrorMessage,
    'no-raw-fetch-stub': noRawFetchStub,
  },
};

// Issue #2920 item 3: existing hand-assembled month/day sites, counted and
// reasoned. The list is the same committed file `scripts/check-month-day-format.mjs`
// ratchets down (a new site in an allowlisted file still fails that script).
const monthDayAllowlist = JSON.parse(
  readFileSync(new URL('./month-day-allowlist.json', import.meta.url), 'utf8'),
);
const monthDayAllowlistedFiles = Object.keys(monthDayAllowlist.files);
const monthDayExemptFiles = ['src/DateFormatProvider.tsx', ...monthDayAllowlistedFiles];

// Issue #3511 (parent #3466 item 4): every src/api test has to exercise the
// real fetch via msw (src/test/mswServer.ts), so the handler asserts the
// method/URL/body. Files that still hand-stub the global are a per-file ratchet
// listed in eslint-rules/raw-fetch-stub-allowlist.json; it only shrinks.
const rawFetchStubAllowlist = JSON.parse(
  readFileSync(new URL('./eslint-rules/raw-fetch-stub-allowlist.json', import.meta.url), 'utf8'),
);

// #3041: colours come from the theme (palette keys, theme.palette, or the
// generated --color-* variables), never from a literal in a component. The
// theme tokens (src/themes/**), tests and the user-selectable circle label
// palette (persisted data, not theme) are exempt.
const colorLiteralMessage =
  'Colour literals live in assets/themes/*.json. Use a theme palette key, theme.palette.*, or var(--color-*).';
export const colorLiteralSelectors = [
  {
    selector: `Literal[value=/^(?:[^#]*[^\\w&#/])?(?:#[0-9a-fA-F]{3,8}\\b|(?:rgb|hsl)a?\\()/]`,
    message: colorLiteralMessage,
  },
  {
    selector: `TemplateElement[value.raw=/(?:#[0-9a-fA-F]{3,8}\\b|(?:rgb|hsl)a?\\()/]`,
    message: colorLiteralMessage,
  },
];
// #3047: one radius scale. In sx, `borderRadius` is a multiple of
// theme.shape.borderRadius: 1 (controls) and 2 (cards/dialogs) are the scale,
// 0 removes a radius; any other number is an ad-hoc radius.
const radiusScaleMessage =
  'Use the radius scale: borderRadius 1 (controls) or 2 (cards/dialogs), set in buildTheme -- no ad-hoc radius numbers.';
export const radiusScaleSelectors = [
  {
    selector: "Property[key.name='borderRadius'] > Literal[raw=/^(?!0$|1$|2$)\\d+(\\.\\d+)?$/]",
    message: radiusScaleMessage,
  },
];
const colorLiteralExemptFiles = [
  'src/themes/**',
  'src/utils/circleColors.ts',
  'src/**/*.test.*',
  'src/**/*.spec.*',
  'src/setupTests.ts',
];

export const monthDaySelector = {
  // Display text only: a template whose literal parts are just ISO glue
  // ('-', 'T', ':') builds an <input type="date"> value or an API parameter,
  // which scripts/check-month-day-format.mjs exempts the same way.
  selector:
    'TemplateLiteral:has(Identifier[name=/month/i]):has(Identifier[name=/day|^get(UTC)?Date$/i]):has(TemplateElement[value.raw=/[^-T:]/])',
  message:
    'Do not assemble a month and day by hand. Use formatMonthDay(month, day, locale) from DateFormatProvider (#2920).',
};

// Issue #3510 (parent #3466 item 3): an `as never` in a mock's resolved/returned
// value silences exactly the API drift the typed factories exist to expose (the
// useSearch `ID` vs `id` typo compiled only because of it). Migrated files are
// absent from the allowlist below, so a new cast there fails; the remaining
// legacy files are a per-file ratchet tracked by the parent issue.
export const asNeverMockSelector = {
  selector:
    'CallExpression[callee.property.name=/^mock(ResolvedValue|ReturnValue)(Once)?$/] TSAsExpression[typeAnnotation.type="TSNeverKeyword"]',
  message:
    'Do not mock with `as never`: use a typed factory (src/testSupport/factories.ts) or a fully typed object (#3510).',
};
const asNeverMockAllowlist = JSON.parse(
  readFileSync(new URL('./eslint-rules/as-never-mock-allowlist.json', import.meta.url), 'utf8'),
);

export default tseslint.config(
  {
    ignores: [
      'build/**',
      'build-gallery/**',
      'dist/**',
      'node_modules/**',
      'playwright-report/**',
      'test-results/**',
      'coverage/**',
      // Issue #476 (WEB-02): the sw-upgrade suite generates real production
      // builds under e2e/sw-upgrade/fixtures and its own Playwright artifacts.
      'e2e/sw-upgrade/fixtures/**',
      'playwright-report-sw/**',
      'test-results-sw/**',
      // Generated from backend/openapi.yaml by `go run ./cmd/gentsapi`; never hand-edited.
      'src/generated/**',
      'src/themes/generated/**',
    ],
  },
  tseslint.configs.recommended,
  {
    // Type-aware linting (typescript-eslint's projectService) needs a real
    // tsconfig program per file. `tsconfig.json` covers `src/**`;
    // `tsconfig.node.json` covers `e2e/**` plus the root-level config files
    // (vite/vitest/playwright configs). projectService discovers both
    // automatically via directory walk, but `eslint.config.js` itself and
    // other files outside both tsconfigs' `include` need `allowDefaultProject`
    // or they'd hard-error — listed explicitly below.
    //
    // Deliberately NOT `tseslint.configs.recommendedTypeChecked`: that pulls
    // in the whole `no-unsafe-*`/`require-await`/`no-unnecessary-type-assertion`
    // family, which surfaced ~2200 more findings across this codebase (mostly
    // `no-unsafe-member-access`/`no-unsafe-assignment` from the api/ layer's
    // deliberate `Record<string, any>` parsing, already covered by the
    // existing `no-explicit-any: warn` policy above) — a separate, much
    // larger cleanup than the promise-safety gap this change targets. Only
    // the specific type-aware rules below are turned on.
    files: ['**/*.{ts,tsx}'],
    languageOptions: {
      parserOptions: {
        projectService: {
          allowDefaultProject: [
            'eslint.config.js',
            'playwright.sw.config.ts',
            'playwright.docs.config.ts',
            'playwright.gallery.config.ts',
            'vite.gallery.config.ts',
          ],
        },
        tsconfigRootDir: import.meta.dirname,
      },
    },
  },
  {
    files: ['**/*.{ts,tsx}'],
    plugins: {
      'react-hooks': reactHooks,
      react,
      security,
      'jsx-a11y': jsxA11y,
    },
    rules: {
      // WCAG audit (#148) gate: jsx-a11y catches the authoring-time class of
      // findings (unnamed icon buttons, unlabeled controls) the same way
      // TypeScript catches types. Recommended config, minus the rules
      // downgraded below — never disable the plugin outright.
      ...jsxA11y.configs.recommended.rules,
      // The recommended config only checks controls whose role is alert or
      // dialog, and only raw DOM elements — neither of which covers MUI's
      // <IconButton>/<Button> components, so it would NOT have caught the
      // audit's unnamed AppBar buttons / dialog close / info-popover triggers.
      // Extend includeRoles to button/link (their implicit roles) and list the
      // MUI control components as controlComponents. `*Icon` must be listed
      // too: mayHaveAccessibleLabel assumes any React-component child could be
      // a label, so without it a bare <EditIcon/> child makes the rule treat
      // the button as labeled. The 36 findings this surfaced were all genuine.
      'jsx-a11y/control-has-associated-label': [
        'error',
        {
          includeRoles: ['alert', 'dialog', 'button', 'link'],
          controlComponents: ['IconButton', 'Button', '*Icon', '*IconButton'],
        },
      ],
      // Deliberately `warn`, not `error`: all 20 existing hits are
      // interaction-triggered focus (the first field of a just-opened dialog,
      // or a just-activated inline edit), which is correct keyboard a11y —
      // the WCAG concern is *page-load* autofocus, and none of these are
      // that. Kept visible so new page-load autofocus is reviewed, matching
      // the repo's pattern for exhaustive-deps / no-explicit-any.
      //
      // "Visible" is enforced, not hoped for: `yarn lint` runs with
      // --max-warnings at the current warn-level count (package.json), so a
      // NEW warning fails CI and the pre-commit hook. A PR that removes
      // warnings lowers that number in the same change; raising it is a
      // reviewed diff with a reason (v1.5.0 review: these used to pass
      // silently).
      'jsx-a11y/no-autofocus': 'warn',
      'react-hooks/rules-of-hooks': 'error',
      'react-hooks/exhaustive-deps': 'warn',
      // Browser XSS / tabnabbing guards.
      'react/no-danger': 'error',
      'react/jsx-no-target-blank': 'error',
      'security/detect-eval-with-expression': 'error',
      'security/detect-non-literal-regexp': 'error',
      'security/detect-unsafe-regex': 'error',
      // The api/ layer parses responses as Record<string, any>; tightening it
      // is a separate refactor. Keep `any` visible (warning) but non-blocking.
      '@typescript-eslint/no-explicit-any': 'warn',
      // `_`-prefixed bindings are deliberately ignored (destructure-and-ignore).
      '@typescript-eslint/no-unused-vars': [
        'error',
        { argsIgnorePattern: '^_', varsIgnorePattern: '^_' },
      ],
      // Type-aware promise-safety rules (already 'error' in
      // recommendedTypeChecked; restated explicitly since they're the point
      // of enabling projectService). checksVoidReturn stays fully on
      // (default): MUI/DOM event handlers (onClick etc.) are typed to expect
      // a void return, and an async handler that silently swallows its own
      // rejection is exactly the flake/lost-error class this rule exists to
      // catch — `attributes: false` was considered and rejected here because
      // this repo's handlers are the common offender, not an edge case.
      '@typescript-eslint/no-floating-promises': 'error',
      '@typescript-eslint/no-misused-promises': 'error',
      '@typescript-eslint/await-thenable': 'error',
    },
  },
  {
    // Issue #2920 item 3: a year-less month/day is display text, so Intl must
    // own its order and punctuation ("March 3" vs "3. März"). Ban the
    // hand-assembled template literal in .ts and .tsx; DateFormatProvider.tsx
    // owns the formatters (its numeric/MONTHS_* builders are exempt). Any
    // existing sites live in month-day-allowlist.json, whose exact counts
    // scripts/check-month-day-format.mjs enforces.
    files: ['src/**/*.{ts,tsx}'],
    ignores: [...monthDayExemptFiles, ...colorLiteralExemptFiles],
    rules: {
      'no-restricted-syntax': [
        'error',
        monthDaySelector,
        ...colorLiteralSelectors,
        ...radiusScaleSelectors,
      ],
    },
  },
  {
    // Month/day-exempt files still may not carry colour literals.
    files: monthDayExemptFiles,
    ignores: colorLiteralExemptFiles,
    rules: {
      'no-restricted-syntax': ['error', ...colorLiteralSelectors, ...radiusScaleSelectors],
    },
  },
  {
    // Colour-exempt files keep the month/day rule.
    files: colorLiteralExemptFiles,
    ignores: monthDayExemptFiles,
    rules: {
      'no-restricted-syntax': ['error', monthDaySelector],
    },
  },
  {
    // Issue #2920 item 1 / #1915: a raw Error.message in UI text ("Failed to
    // fetch", a WebAuthn DOMException, an ApiError's server sentence) is
    // untranslated English. getErrorMessage() (src/utils/errorHandler.ts) maps
    // it to translated, user-safe text. Type-aware, so every spelling is caught
    // (ternary, `&&` guard, if-block, typed callback); see
    // eslint-rules/no-raw-error-message.js. errorHandler.ts is the one place
    // that may read the raw message; test files render no UI text.
    files: ['src/**/*.{ts,tsx}'],
    ignores: [
      'src/**/*.test.*',
      'src/**/*.spec.*',
      'src/setupTests.ts',
      'src/utils/errorHandler.ts',
    ],
    plugins: { local: localRules },
    rules: {
      'local/no-raw-error-message': 'error',
    },
  },
  {
    // Issue #3511: a raw fetch stub in an api test proves only the mock's
    // shape. Migrated files are absent from the allowlist, so a new
    // `vi.stubGlobal('fetch')` / `vi.spyOn(globalThis, 'fetch')` fails here.
    files: ['src/api/*.test.ts'],
    ignores: rawFetchStubAllowlist.files,
    plugins: { local: localRules },
    rules: {
      'local/no-raw-fetch-stub': 'error',
    },
  },
  {
    // Playwright specs legitimately build RegExps from variables in assertions.
    files: ['e2e/**'],
    rules: {
      'security/detect-non-literal-regexp': 'off',
    },
  },
  {
    // fixtures.ts's `page` fixture override (issue #259's automatic a11y
    // scan) has a `(fixtures, use, testInfo) => {...}` signature per
    // Playwright's own fixture convention. eslint-plugin-react-hooks
    // pattern-matches any function param literally named `use` as a React
    // Hook call and misfires rules-of-hooks on it — this file has no JSX and
    // no actual React hooks, so the rule has nothing real to protect here.
    files: ['e2e/fixtures.ts'],
    rules: {
      'react-hooks/rules-of-hooks': 'off',
    },
  },
  {
    // Issue #3510: typed factories replace `as never` mocks. This block runs
    // after the month/day/colour blocks, so it restates the month/day selector
    // (tests are colour-exempt but not month/day-exempt).
    files: ['src/**/*.test.{ts,tsx}'],
    ignores: asNeverMockAllowlist.files,
    rules: {
      'no-restricted-syntax': ['error', monthDaySelector, asNeverMockSelector],
    },
  },
);
