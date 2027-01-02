# Frontend — React 19, TypeScript, MUI, vitest, Playwright

Read the root `AGENTS.md` first for the dev loop, safety boundaries, and implementation workflow.
This file is the frontend contract. Android shares the trap IDs below.

## Frontend traps

1. <a id="trap-1"></a>**vitest here has no auto-cleanup and no `globals: true`.** Add
   `afterEach(cleanup)` explicitly in component test files or you get "multiple elements found".

2. <a id="trap-2"></a>**MUI appends `" *"` to a required field's accessible label.**
   `getByLabelText('Name')` fails; `getByLabelText('Name *')` works.

3. <a id="trap-3"></a>**Do not nest a `<Chip>` (renders `<div>`) inside
   `<Typography variant="body2">` (renders `<p>`).** Invalid HTML; React warns. Put both in a
   sibling flex `Box`.

4. <a id="trap-4"></a>**Frontend enum/registry lists are hardcoded mirrors of backend `oneof`
   validators.** There is no dynamic type-list endpoint, by design. Add a backend token → update the
   frontend/Android copies by hand, with a comment saying they must stay in sync.

5. <a id="trap-5"></a>**All six locale files get real translations** (`en`, `de`, `es`, `fr`, `it`, `nl`),
   not English placeholders. `src/i18n/locales.test.ts` enforces that every `en` key exists in each
   locale, no orphan keys except the CLDR-only `_many` forms (`es`/`fr`/`it`; `nl` uses `_one`/`_other` only), identical interpolation placeholders,
   and no *namespace* byte-identical to English. It cannot assert per-key difference — proper nouns
   and cognates are legitimately identical in bulk.

6. <a id="trap-6"></a>**Translate to a leaf key, never to an object node.**
   `t('contacts.personalInfo.kindOptions')` where `kindOptions` is a parent renders i18next's
   diagnostic (`key '…' returned an object instead of string`) as visible UI text.

7. <a id="trap-7"></a>**Playwright's `e2e/global-setup.ts` hardcodes `http://localhost:7300`** for
   both the app origin and its direct API calls, separately from `playwright.config.ts`'s `baseURL`.
   The e2e suite cannot run against a different port without editing shared test infra.

8. <a id="trap-8"></a>**A Go `omitempty` response field paired with a required TS field is a crash
   waiting to happen.** `db.Find` leaves a slice nil when nothing matches, `omitempty` drops the key,
   and nobody guards `.length`. Collection fields on response DTOs must not carry `omitempty`; a test
   asserting it must read the **raw JSON** (decoding into the Go struct makes absent and `[]`
   indistinguishable). `backend/internal/omitemptyguard` enforces the backend half.

## Conventions

- The contact model is nested (`Card`/`CRMEnvelope`/`Passthrough` via `ContactRecordResponse`). The
  flat `Contact` type survives **only** for the list endpoint (genuinely flat on the wire) and for
  `MultiValueField`/`AddressFields`' editing contract. Do not reintroduce a flat adapter.
- API modules live in `src/api/<entity>.ts`, hooks in `src/hooks/use<Entity>.ts`, dialogs/lists in
  `src/components/`. `relationshipEdges.ts` + `useRelationshipEdges.ts` +
  `RelationshipEdgeDialog/List` is the most complete example of the full pattern — copy that shape.
- **Dead weight is gated (issue #1907).** `cd frontend && yarn knip` (config `knip.jsonc`) fails on
  files/exports nothing imports and unused dependencies; `src/i18n/keyUsage.test.ts` fails when an
  `en.json` leaf key is referenced nowhere under `src/`. A key built with a template literal must be
  registered in that test's `DYNAMIC_KEY_SOURCES` (prefix, builder file, reason — and the closed value
  set when there is one); the test fails if the builder file stops containing the prefix.
- **Shared repo-root fixtures go through their alias — `@testdata/...` for `testdata/`, `@themes/...`
  for `assets/themes/`, `@backend/...` for `backend/`, `@shared/...` for `shared/` — never
  `../../../...`.** Stryker runs vitest from a sandbox copy of `frontend/`, where the relative path
  resolves to nothing; `vitest.config.ts` resolves the aliases by walking up, and
  `src/testdataAlias.test.ts` rejects a relative path to any of those directories.
- **Real-browser component tests are a separate tier (issue #2539).** `src/**/*.browser.test.tsx`
  runs under Chromium via vitest browser mode (`cd frontend && npm run test:browser`, config
  `vitest.browser.config.ts`) for behaviour jsdom cannot prove: real media queries, observers,
  scrolling/anchor jumps, image measurement. They are excluded from the jsdom run
  (`vitest.config.ts`'s `exclude`); keep that config's repo-root aliases
  (`@testdata`, `@themes`, `@backend`, `@shared`) and `setupFiles` identical to
  `vitest.config.ts`. Do not
  use this tier for anything jsdom can already prove (mock `matchMedia`/`scrollIntoView` there
  instead of moving the test here) or for multi-page flows (that is E2E). Stryker mutates the jsdom
  config only. Layer policy: `docs/development/testing.md`.
- **User-facing text never comes from `err.message` or hand-assembled dates (issue #2920).** UI
  catch blocks render `getErrorMessage(err)` / `getErrorMessageOr(err, fallback)`
  (`src/utils/errorHandler.ts`), which translates network failures and `ApiError` reason codes;
  the type-aware ESLint rule `local/no-raw-error-message` (`eslint-rules/`) fails any other read of
  an Error's `.message` used as a value. A month and day are formatted with `formatMonthDay`
  (`DateFormatProvider.tsx`), never concatenated; the `no-restricted-syntax` selector in
  `eslint.config.js` plus `yarn month-day:check` (`month-day-allowlist.json`, counts only go down)
  enforce it. A list row removed by an action hands focus on with `useFocusAfterRemoval`
  (`src/hooks/`); the e2e suite asserts focus survives. A control disabled while its request
  runs needs nothing: `useDisabledFocusRecovery`, installed once in `App`, returns focus to it
  (#4579). It does not cover a control that is unmounted instead. `e2e/pseudoLocale.spec.ts` (`qps`) and
  the nightly populated axe sweep catch untranslated text and a11y regressions the unit tests
  cannot (`docs/development/testing.md`).
- **Theme tokens are generated** (#3041): `src/themes/generated/tokens.ts` and `src/colors.css` come from
  `assets/themes/*.json` via `node scripts/themes/generate.mjs --target web` — never hand-edited;
  drift test `scripts/themes/generate.test.mjs` (CI: `Frontend (Vitest)`). The contrast rules are
  `docs/design/theme-standards.md`; a new theme is a data-only file.
- **Link-field-type icons are generated** (#3885): `src/linkFieldTypeIcons.generated.ts` comes from
  `assets/link-field-type-icons.json` via `node scripts/link-icons/generate.mjs --target web` —
  never hand-edited; drift test `scripts/link-icons/generate.test.mjs` (CI: `Frontend (Vitest)`).
  The same JSON generates Android's `MdiLinkIconPaths.kt` (`--target android`); the web
  resolver (`src/linkFieldTypeIcons.ts`) reads `src/linkFieldTypeIcons.generated.ts`.
- **Bounded containers use `components/Surface.tsx`** (#3047): `<Surface variant="panel|inset">` reads the
  theme's `border.subtle`/`surface.*` roles and the control radius. `MuiPaper`/`MuiCard` default to the
  outlined look in `buildTheme`; only floating layers (menus, popovers, dialogs, toasts) keep a shadow. In
  `sx`, `borderRadius` is `1` (controls) or `2` (cards/dialogs) — ESLint rejects other numbers.
- Generated TS types: `src/generated/openapi.ts` is generated from `openapi.yaml` by
  `cd backend && go run ./cmd/gentsapi` — never hand-edited. The hand-written types in `src/api/*.ts`
  are pinned to it by `src/api/contractConformance.ts` (types only; imported by nothing): `tsc` fails
  if a hand-written response type invents a required field, mistypes one, or drifts an enum.
  Deliberate differences go in that file's commented `DeliberateException` register.
- **TypeScript is intentionally capped at 6.x** (`typescript ^6.0.3`). TypeScript 7 is the Go-native
  rewrite (`tsgo`): no classic JS compiler API (`lib/typescript.js` gone, only `./unstable/*`) and no
  `tsserver`, so `typescript-eslint`'s typed linting — which `eslint.config.js`'s `projectService`
  promise-safety rules depend on — cannot load it. The installed `typescript-eslint@8.72.2` declares
  peer `typescript >=4.8.4 <6.1.0`. The cap is load-bearing; revisit when the toolchain supports TS 7.
- **`nanoid` is locked to `^3.3.20` in `resolutions`** (security pin for GHSA-2v37-7h3g-55p8 /
  CVE-2026-67213, which hit 3.3.17 and the whole 4.x–5.1.5 line). It cannot move to 4/5/6: vite →
  postcss loads it via CommonJS `require('nanoid/non-secure')`, while nanoid 4+ is ESM-only. The
  lock resolves 3.3.20, which matches postcss 8.5.33's `nanoid ^3.3.20` request and still ships
  CommonJS (`main: index.cjs`). Re-verify the compatibility and patched-line claims before moving the pin.
- **`glob` is pinned to `15.0.14` and each minimatch-10 consumer to `^11.0.31` in `resolutions`**
  (GHSA-c2rc-mfgr-7g6v, GHSA-hp5p-9wvv-f553, GHSA-ph72-6qx5-m2gq, GHSA-w4g8-mp59-hhc3; 15.0.14 is
  the first release fixing all four, chosen over newer releases still inside the 7-day cooldown).
  glob stays CommonJS-loadable and is build/dev tooling only (workbox-build,
  license-checker-rseidelsohn). minimatch is scoped per consumer, never global:
  `eslint-plugin-react`/`jsx-a11y` call `require('minimatch')` as a function and v11 has no default
  export. Their 3.1.5 and `filelist`'s 5.1.9 lack the vulnerable `firstPhasePreProcess`, so those
  alerts are dismissed as not affected. Drop each entry once its parent requires the fixed major.

## Web performance budgets

`docs/development/web-perf-budgets.md` governs. `frontend/bundle-budget.json` is the committed
per-chunk **gzip** baseline, generated from a clean `yarn build` by
`frontend/scripts/check-bundle-budget.mjs` — never hand-edited; regenerate with
`cd frontend && yarn build && yarn budget:update` and commit the diff (the diff is the review). The
`Frontend bundle-size budget` job in `unit-tests.yml` fails on growth past tolerance. The
network-graph render ceiling lives in `frontend/src/utils/graphBudget.ts`
(`GRAPH_RENDER_NODE_CEILING` / `GRAPH_RENDER_EDGE_CEILING`); above it `NetworkGraph` replaces the
force-graph canvas with a notice, while `NetworkPage` always renders `NetworkListView` below it.
Keep the constants in
sync with the doc table and `networkGraphScale.spec.ts`. Two tiers: bundle budget + unit tests +
`@perf`-tagged route-stubbed Playwright specs per-PR; `@perf-heavy` seeded specs (`listPerf`,
`networkGraphScale`) nightly only via `e2e-tests.yml` with `RUN_PERF_HEAVY=1`.

## Dev server and service workers

`frontend-dev` (`yarn start`) never compiles `service-worker.ts` into a real `/service-worker.js` —
requests fall through to the SPA's `index.html` fallback. Registering a service worker against that
wrong-MIME-type response fails (Firefox: "The operation is insecure"), blocking push notifications
and every other service-worker feature. Use the `frontend-prod` launch config (`yarn build` +
`serve -s build`, same port) for those. Playwright and E2E are covered by trap 7 and
`docs/development/testing.md`.
