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

### Mock API mode (no backend)

```sh
yarn dev:mock  # Vite dev server on :7300 with VITE_MOCK_API=1
```

Mock mode runs the browser app against Mock Service Worker (MSW) handlers instead of a Go backend.
The dev proxy is disabled, so no request can reach a real backend, and the read-only handlers replay
the shared contract fixtures from `testdata/contract-fixtures/`. `POST /login` accepts any
credentials and `GET /users/me` returns a mock user; `POST /logout` succeeds. Writes are not
simulated: every other API request (including unsupported reads and any write) answers `501` with
the standard error envelope and the message `Not available in mock mode`, so the UI shows its normal
error handling.

The mode is dev-server only. `src/index.tsx` guards the dynamic import of
`src/test/mockApi/browser.ts` behind `import.meta.env.DEV`, so production builds contain neither MSW
nor `mockServiceWorker.js`, even when `VITE_MOCK_API=1` is set at build time. In mock mode only, a
small Vite plugin serves `mockServiceWorker.js` from `node_modules/msw`; it is never placed in
`public/`.

Mocked endpoints:

| Method | Path | Response |
|---|---|---|
| GET | `/health` | `health.json` |
| GET | `/api/v1/dashboard` | `dashboard.json` |
| GET | `/api/v1/contacts` | `contacts-list.json` |
| GET | `/api/v1/contacts/counts` | `contact-counts.json` |
| GET | `/api/v1/contacts/:id` | `contact-detail.json`'s `contact` |
| GET | `/api/v1/contacts/:id/detail` | `contact-detail.json` |
| GET | `/api/v1/contacts/:id/notes` | `contact-notes.json` |
| GET | `/api/v1/contacts/:id/activities` | `activities-list.json` |
| GET | `/api/v1/contacts/:id/reminders` | `contact-reminders.json` |
| GET | `/api/v1/notes` | `notes-list.json` |
| GET | `/api/v1/activities` | `activities-list.json` |
| GET | `/api/v1/circles` | `circles-list.json` |
| GET | `/api/v1/tags` | `tags-list.json` |
| GET | `/api/v1/reminders` | `reminders-list.json` |
| GET | `/api/v1/households` | `households-list.json` |
| GET | `/api/v1/entities` | `entities-list.json` |
| GET | `/api/v1/graph` | `graph.json` |
| GET | `/api/v1/graph/connections` | `graph-connections.json` |
| GET | `/api/v1/search` | `search.json` |
| GET | `/api/v1/life-events` | `life-events-list.json` |
| POST | `/api/v1/login` | hand-written `LoginResponse` (any credentials) |
| POST | `/api/v1/logout` | hand-written `LogoutResponse` |
| GET | `/api/v1/users/me` | hand-written `CurrentUserResponse` |

The browser smoke test exercises sign-in → dashboard → contacts → contact detail with no backend:

```sh
yarn test:e2e:mock  # playwright.mock.config.ts, e2e/mock/, port 7310
```

It has no `globalSetup`, and the main Playwright config ignores `e2e/mock/`. CI runs it in the
`Frontend (Vitest)` job after `npm run test:browser`, which already installs Chromium; it is not a
separate required check.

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
