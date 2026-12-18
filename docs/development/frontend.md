---
title: Frontend Development
parent: Development
nav_order: 3
---

# Frontend Development

## Setup

Requires Node.js and Yarn — see `frontend/package.json`'s `engines` field (enforced by
`.yarnrc`'s `engine-strict`) and the [supported runtime matrix](supported-runtime-matrix.md) for
the minimum and why. The app is built with [Vite](https://vite.dev) (dev server, bundler) and
tested with Vitest + Playwright.

```sh
cd frontend
cp .env.example .env  # leave VITE_API_URL empty; set VITE_DEV_PROXY_TARGET if backend isn't on localhost:8080
yarn install
```

## Running Locally

```sh
yarn start  # Vite dev server on port 7300
```

Hot reload is enabled. The dev server proxies `/api`, `/health` and `/.well-known` to the backend
(`http://localhost:8080` by default; `VITE_DEV_PROXY_TARGET` overrides, see `devProxy.ts`), keeping the
app and API same-origin as nginx does in production. Leave `VITE_API_URL` empty: image responses send
`Cross-Origin-Resource-Policy: same-origin` (ADR 0040), which the browser enforces for a split-origin
setup (#2364). `backend-dev` serves on :8080, matching the default.

## Adding a New Page

1. Create `src/FooPage.tsx`.
2. Add a route in the router (typically in `App.tsx`).
3. Add a custom hook in `src/hooks/useFoo.ts` for data fetching (see pattern below).
4. Add an API module in `src/api/foo.ts` if needed.

## API Client

All requests go through `src/api/client.ts`. It handles:
- httpOnly cookie auth (`credentials: 'include'`, no Authorization header)
- Configurable timeout via `VITE_REQUEST_TIMEOUT` (default 30s)
- Automatic redirect to `/login` on 401
- Structured `ApiError` with `code` and `details` fields

Call the client from API modules, not directly from components.

## Custom Hooks

Hooks in `src/hooks/` encapsulate data fetching.
Hooks own their loading/error state. Components call `refetch()` after mutations.

## Components

Reusable components live in `src/components/`. They are MUI-based and receive data via props and do not fetch data themselves. Dialog components manage their own open/close state when passed an `open` prop and `onClose` callback.

## Translations

All user-facing strings must be translated. Add keys to every locale file under `src/i18n/locales/` (`en.json`, `de.json`, `es.json`, `fr.json`, `it.json`, `nl.json`). Do not hardcode English strings in components.

## Testing

The frontend has two test layers: vitest unit/component tests co-located in
`src/` (mocked network, no browser) and Playwright E2E tests against a running
application in `e2e/`. Which layer a test belongs to is decided in
[Testing](testing.html) — the explicit test pyramid.

### Performance budgets

Client performance budgets (bundle size, network-graph render ceiling, list at
scale, search debounce) are defined in
[Web performance budgets](web-perf-budgets.md) (issue #556). Deterministic
metrics are hard CI gates; wall-clock is a trend. The bundle-size budget runs
per-PR (`yarn build && yarn budget`); the seeded/large Playwright specs are
tagged `@perf-heavy` and run in the nightly `e2e-tests.yml` schedule only
(`RUN_PERF_HEAVY=1`).

## Theme gallery (internal)

`frontend/gallery.html` is a separate Vite entry (`vite.gallery.config.ts`, output `build-gallery/`) that
shows every kind of UI element under one theme and mode, with a roles panel (every semantic role and the
live contrast of each pair the standard checks, with the tier's verdict). It needs no backend, login or
data, is never linked from the app, and is not part of the production build
(`scripts/check-gallery-excluded.mjs` fails CI if a gallery file or gallery-only code appears there).

- **Look at it:** the `frontend-gallery` entry in `.claude/launch.json` (port 7310), then
  `http://localhost:7310/gallery.html?theme=<id>&mode=light|dark`. The query pins the theme for that page
  load only (no `localStorage` reads or writes); an unknown id falls back to `mycorrhizal`. Secondary is a
  fill/non-text role, so the buttons section shows it only as a contained sample; the roles panel lists
  its non-text contrast on every ground.
- **Screenshots:** `cd frontend && npm run theme:gallery-shots -- --out <dir>` writes `<id>-<mode>.png`
  per theme and mode. Not committed; each theme PR attaches its own.
- **Axe sweep:** `npm run test:gallery` (`playwright.gallery.config.ts`, specs in `e2e/gallery/`) scans the
  page for every `assets/themes/*.json` x light/dark and runs on every PR inside the `Frontend (Vitest)`
  job. `color-contrast` is skipped only for the `low-contrast` tier. The full route matrix runs at
  release/dry-run and on any PR that changes `assets/themes/**` (`A11Y_ALL_THEMES=1`).
- **Android:** the debug-only `ThemeGalleryActivity` in `android/core/ui/src/debug` shows the Material 3
  equivalents; see `android/AGENTS.md`.
