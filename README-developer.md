**Project Overview**
- Mycorrhizal CRM is a split Go backend and React frontend; the API sits under /api/v1 and serves a single-page app that manages contacts, activities, notes, reminders, and photos.
- The backend boots in [backend/main.go](backend/main.go) where config, database migrations, cron-style reminders, and the Gin router are wired together.
- The frontend lives in [frontend/src](frontend/src) with React 19, TypeScript, and MUI components backed by a typed API layer and custom hooks.

**Backend**
- Route definitions in [backend/routes/routes.go](backend/routes/routes.go) apply layered middleware: request IDs, structured logging, rate limiting, JWT auth, and JSON validation.
- Controllers (see [backend/controllers/contact_controller.go](backend/controllers/contact_controller.go)) expect `validated` payloads injected by [backend/middleware/validation.go](backend/middleware/validation.go); pull inputs from the context instead of decoding again.
- Custom errors from [backend/errors/errors.go](backend/errors/errors.go) plus [backend/errors/middleware.go](backend/errors/middleware.go) map failures to consistent JSON envelopes; prefer returning `*apperrors.AppError`.
- Database access is via GORM models in [backend/models](backend/models) with JSON arrays (contacts.circles) and manual cascade cleanup in delete flows; wrap multi-entity writes in transactions.
- Scheduled reminders are registered through gocron in [backend/embedded/scheduled_jobs.go](backend/embedded/scheduled_jobs.go); [backend/services/reminder_service.go](backend/services/reminder_service.go) owns the send logic. Honor `REMINDER_TIME` and Resend email toggles from [backend/config/config.go](backend/config/config.go).

**Frontend**
- All network calls go through [frontend/src/api/client.ts](frontend/src/api/client.ts) which enforces auth headers, request timeouts, and auto-logout on 401; reuse it for new endpoints.
- Resource-specific modules in [frontend/src/api](frontend/src/api) pair with hooks in [frontend/src/hooks](frontend/src/hooks); pages like [frontend/src/ContactsPage.tsx](frontend/src/ContactsPage.tsx) consume `{ data, loading, error, refetch }` contracts.
- Auth helpers in [frontend/src/auth.ts](frontend/src/auth.ts) persist JWTs in localStorage; frontend assumes `VITE_API_URL` when constructing base URLs.
- Styling blends global CSS (App.css/index.css) with MUI theming; photo uploads land in backend static storage under `static/photos`.

**Workflows**
- Source backend/my_environment.env to `.env` before running the server
- Start the backend with `go run main.go` (or `make dev`) from backend/ after `go mod tidy`; migrations are embedded in the binary and auto-run on boot. Use `make migrate-up` or cmd/migrate for manual control during development.
- Frontend uses Yarn: `yarn install` then `yarn start` from frontend/; the Vite dev server proxies `/api`, `/health` and `/.well-known` to the backend (`http://localhost:8080`, override with `VITE_DEV_PROXY_TARGET`), so leave `VITE_API_URL` empty in `frontend/.env` (the `.env.example` default). Do not point `VITE_API_URL` at another origin: image responses send `Cross-Origin-Resource-Policy: same-origin` (ADR 0040, never relaxed) and the browser blocks them cross-origin, so gallery/note/activity images would not load (#2364).
- Logs use zerolog via [backend/logger/logger.go](backend/logger/logger.go); set LOG_LEVEL and LOG_PRETTY for debugging, and rely on request IDs threaded through middleware.
- Rate limiting is IP-based via [backend/middleware/rate_limiter.go](backend/middleware/rate_limiter.go); respect separate auth/general buckets when adding endpoints.

**Docker (All-in-one Image)**
- The whole app ships as a single container built from the root [Dockerfile](Dockerfile): the React bundle and the Go backend served together by nginx (which proxies `/api` same-origin), managed by supervisord.
- Copy `.env.example` to `.env` and configure `JWT_SECRET_KEY`, `FRONTEND_URL`, and optionally `DATA_PATH`/`PHOTOS_PATH` for volume locations.
- [docker-compose.yml](docker-compose.yml) is the operator file: it pulls the published, signed image from GHCR (`ghcr.io/drewbrunning/mycorrhizal-crm:${IMAGE_TAG:-latest}`) and must not contain `build:`, since Compose builds whenever a build section is present. A fresh install is `docker compose up -d`; upgrade with `docker compose pull && docker compose up -d`.
- [docker-compose.build.yml](docker-compose.build.yml) is the source-build override for the canonical stack (other compose files, such as the test, interop, and pentest stacks, also build their own images). Use it for local development and CI: `docker compose -f docker-compose.yml -f docker-compose.build.yml up -d --build`. Its `image:` is a local tag (`mycorrhizal-crm-local:latest`), deliberately not the published tag, so a build cannot overwrite the cached release image.
- CI keeps testing the checked-out tree through that build override on every PR, `push: main`, and nightly. Release composition instead swaps in [docker-compose.candidate.yml](docker-compose.candidate.yml), which boots the one candidate image by digest ([docs/development/release-gates.md](docs/development/release-gates.md)); the post-publish smoke pulls the published digest. See [docs/security/release-verification.md](docs/security/release-verification.md).
- The frontend build stage is **yarn-only**: `frontend/yarn.lock` must be present in the build context (it is committed and not `.dockerignore`d). There is no `npm` fallback — `yarn install --frozen-lockfile` and `yarn build` run unconditionally — so a trimmed build context that omits the lockfile will fail at the install step. Same for the split [frontend/Dockerfile](frontend/Dockerfile).
- Container defaults (`PORT`, `SQLITE_DB_PATH`, `PROFILE_PHOTO_DIR`) are set in the root [Dockerfile](Dockerfile); override via `.env` if needed. `PORT` is the backend's internal bind port (8081) — nginx listens on 8080, which is what's actually exposed from the container.
- The frontend bundle is built with an empty `VITE_API_URL` so it calls the API on relative paths; nginx (see [docker/nginx.conf](docker/nginx.conf)) proxies `/api`, `/health`, and `/carddav` to the backend on `127.0.0.1:8081`.

**Metrics (Prometheus, issue #389)**
- `GET /metrics` exposes a Prometheus text exposition (0.0.4). It is **opt-in**: the route is registered only when `METRICS_TOKEN` is set (16+ chars), and every scrape must send `Authorization: Bearer <METRICS_TOKEN>`. No token → no route.
- Implemented without a new dependency — a small hand-rolled registry in [backend/metrics](backend/metrics); the endpoint handler is [backend/controllers/metrics_controller.go](backend/controllers/metrics_controller.go).
- Families: `http_requests_total` / `http_request_duration_seconds` / `http_requests_in_flight` (labelled by method + matched route *template* + status), `job_runs_total` / `job_duration_seconds`, `system_events_total` (sync / notification / backup / webhook / job outcomes, via `models.RecordSystemEvent`), `db_connections_*`, `go_*` / `process_*`, `mycorrhizal_build_info`, `mycorrhizal_storage_bytes{kind="database"|"wal"}` + `filesystem_{free,size}_bytes`, `process_resident_memory_bytes`, `process_open_fds` (Linux), `mycorrhizal_ratelimiter_entries{limiter}`. Labels are deliberately bounded — never a contact ID or a raw path.
- Quick check: `curl -s -H "Authorization: Bearer $METRICS_TOKEN" localhost:8080/metrics`.
- Example Prometheus scrape config:
  ```yaml
  scrape_configs:
    - job_name: mycorrhizal
      metrics_path: /metrics
      authorization:
        credentials: <METRICS_TOKEN>
      static_configs:
        - targets: ["mycorrhizal.example.com"]
  ```

**Testing**
- Backend Go tests (`go test ./...` or `make test`) use `dbtest.New(t)`, which copies the real migrated on-disk schema template (backend trap #1), as in [backend/controllers/activity_controller_test.go](backend/controllers/activity_controller_test.go); mirror that pattern for new suites.
- Validation and middleware behavior has dedicated coverage in [backend/middleware/validation_test.go](backend/middleware/validation_test.go) and related files—extend these before touching shared validators.
- Reminder scheduling is covered in [backend/services/reminder_service_test.go](backend/services/reminder_service_test.go) with clock control helpers; keep cron changes tested there.
- Frontend unit tests run with `yarn test` and rely on React Testing Library setup in [frontend/src/setupTests.ts](frontend/src/setupTests.ts), which already registers jest-dom.

**E2E Testing (Playwright)**
- End-to-end tests use Playwright against a real backend running in Docker; test files live in [frontend/e2e](frontend/e2e).
- Start the test stack: `docker compose -f docker-compose.test.yml up -d --build`
- Run tests: `cd frontend && npm run test:e2e` (or `test:e2e:ui` for interactive mode)
- Stop and clean up: `docker compose -f docker-compose.test.yml down -v`
- Tests run automatically in CI on push/PR to main via [.github/workflows/e2e-tests.yml](.github/workflows/e2e-tests.yml).
- **Production-default pass (issue #274):** `docker-compose.test.yml` deliberately raises the API rate limit and enables CalDAV so the full suite can finish — which means the shipped defaults are never exercised unless asked for. A second CI job (`e2e-prod-defaults`) boots the same image with [docker-compose.prod-defaults.yml](docker-compose.prod-defaults.yml) layered on top (restores the real rate limit, CardDAV off) and runs only the specs tagged `@prod-defaults` (auth, contacts, dashboard) single-worker, so the run stays under the production limit. Run it locally with:
  ```bash
  docker compose -f docker-compose.test.yml -f docker-compose.prod-defaults.yml up -d --build --wait
  cd frontend && npx playwright test --grep @prod-defaults --workers=1
  docker compose -f docker-compose.test.yml -f docker-compose.prod-defaults.yml down -v
  ```
- **Visual regression (issue #258):** `frontend/e2e/visual.spec.ts` snapshots the dashboard, contacts list, contact detail and the add-reminder dialog at desktop + phone widths and fails CI on any pixel diff. Baselines are committed under `frontend/e2e/visual.spec.ts-snapshots/`. Regenerate after an intentional visual change with `cd frontend && npx playwright test visual.spec.ts --update-snapshots`, then review the diff in the HTML report before committing. See the spec's header comment for why the shots are made deterministic (frozen clock, committed webfont, intercepted list/dashboard payloads).

**Android static analysis and formatting (detekt + ktlint + Compose rules)**

- Run the Kotlin correctness/smell analyzer and formatter locally with `cd android && ./gradlew detekt` (shared config: [android/config/detekt/detekt.yml](android/config/detekt/detekt.yml)). The `ktlint` wrapper rule set enforces the `android_studio` code style, mirrored in [android/.editorconfig](android/.editorconfig); the Compose rule set (`io.nlopez.compose.rules`) runs in the same task. There is no detekt baseline, so findings are fixed or the rule is disabled with a reason. detekt 2.x supports the JDK 25 build JVM the rest of the Android build uses, so no JDK downgrade is needed. Run it on any Android change before pushing — CI runs the same task in the `Android (Gradle)` job.
- Review per-module dependency hygiene with `cd android && ./gradlew buildHealth` (the report lands in `android/build/reports/dependency-analysis/`). It is a hard gate in CI; fix its advice, or add a reasoned exception in `android/build.gradle.kts`, when touching a module's dependencies.
- Fix formatting findings with `cd android && ./gradlew detekt --auto-correct`. Keep that in a commit containing only formatting, then list its SHA in the root [.git-blame-ignore-revs](.git-blame-ignore-revs) so `git blame` skips it. Enable it for your clone with `git config blame.ignoreRevsFile .git-blame-ignore-revs` (GitHub applies the file automatically).
- It is not part of `.githooks/pre-commit` because launching a Gradle build on every commit is too slow; that makes running it locally a deliberate step, not something the hook will catch for you.

**Android E2E (instrumented, issue #238)**
- The instrumented suite in [android/app/src/androidTest](android/app/src/androidTest) drives the *real* app (MainActivity + Hilt graph) against the *real* `docker-compose.test.yml` backend, on an emulator or a physical device — the Android counterpart to the web Playwright suite. It covers login → list → detail → edit → list refresh, the favorites flow (issue #212), archive/delete + the audit-undo round-trip, the FCM device-registration lifecycle (issue #481), and — `OfflineSyncE2eTest` (issue #479) — the offline outbox lifecycle: queue-while-offline → reconnect → exactly-one-server-record-per-entry, ambiguous-failure retry not duplicating (via the per-row `Idempotency-Key`), a stale contact link being dropped on reconnect (ADR-0009), cold-reopen durability of the encrypted mirror, a long offline period draining cleanly, and server-side deletions not leaving cache ghosts.
- Start the test stack: `docker compose -f docker-compose.test.yml up -d --build`
- **Emulator (one command):**
  ```bash
  cd android
  ./gradlew :app:connectedObtainiumDebugAndroidTest
  ```
  The suite defaults to `http://10.0.2.2:7300` (the emulator's host-loopback alias), which the debug build's cleartext allowlist permits.
- **Physical device (Pixel 8a):** the device cannot reach `10.0.2.2`, so tunnel the host backend onto the device's own loopback and point the suite at it:
  ```bash
  adb reverse tcp:7300 tcp:7300
  cd android
  ./gradlew :app:connectedObtainiumDebugAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.serverUrl=http://127.0.0.1:7300
  ```
  This is exactly what the CI job does. Any `serverUrl` instrumentation arg overrides the default.
- Notes:
  - The suite registers its own seed account (`e2euser`) and creates/cleans up its own `E2E *` contacts; it never touches user data. It needs registration enabled, which `docker-compose.test.yml` already sets.
  - The seed backend data is persistent — `docker compose -f docker-compose.test.yml down -v` resets it between runs if you want a clean slate.
  - CI runs the full suite on push to `main`, nightly, and manual/release dispatch via the `android-e2e` job in [.github/workflows/android-tests.yml](.github/workflows/android-tests.yml); it is deliberately not a full pull-request check. A non-draft PR touching `android/**` does run `android-e2e-smoke` — `LoginListDetailEditTest`, `OfflineSyncE2eTest#queueWhileOfflineThenReconnect…`, and `DeepLinkE2eTest` — and a nightly `android-e2e-foss` leg runs login/list/detail/edit plus the device lifecycle against the FOSS (GMS-free) flavor. Failing instrumented tests are named (`Class#method: <first line>`) in the log and job summary.
  - Screenshots and screen recording are allowed by default in every build type (issue #1741): `FLAG_SECURE` is set only while the opt-in, device-local Settings -> App lock switch "Block screenshots and screen recording" is on (`shouldSetFlagSecure`), so `adb exec-out screencap -p` returns a real frame unless you turn it on. On API 33+ the recents thumbnail is always blanked via `setRecentsScreenshotEnabled(false)`. `ScreenResilienceTest` covers default/cold-start/live toggle; `FlagSecurePolicyTest` (JVM) pins the policy.

**Android call/SMS tracking runbook (issue #721)**
- The "Log calls as activities" / "Log messages as activities" toggles in Settings (Tracking & notifications) are **opt-in and runtime-permission-gated**: flipping a toggle on requests the matching dangerous permissions (`READ_CALL_LOG` + `READ_PHONE_STATE` for calls; `READ_SMS` + `RECEIVE_SMS` for messages) through the system dialog. The opt-in flag is only stored once the grant lands.
  - Denied once → the toggle stays off and a rationale dialog offers "Try again".
  - Denied permanently ("don't ask again") → the dialog offers "Open settings", a deep link to the app's page in system settings.
  - The permissions were being **requested nowhere** before this issue — the bug report was literally true: nothing captured anything, because no runtime grant ever happened. The capture machinery itself (`CallLogSyncWorker`, `SmsReceiver`, etc.) was already in place; it was starved of permissions.
- What each toggle captures once granted:
  - **Calls**: every call is staged from the call log by `CallLogSyncWorker`, triggered live by `PhoneStateReceiver` on a phone-state change, periodically (30-min catch-up for missed broadcasts), and once immediately after the grant (recent history). Gated on `READ_CALL_LOG`.
  - **Messages**: *incoming* texts are captured live by `SmsReceiver` (`RECEIVE_SMS`); *outgoing* texts — which no broadcast can observe — are captured by `SmsBackfillWorker` reading the Sent folder (`READ_SMS`), every 15 min plus once immediately after the grant. Only the peer number + timestamp are ever stored or synced; the message body is never persisted (§6.2 privacy boundary).
- Staged rows land in the encrypted on-device outbox (`pending_interactions`) and are synced by `InteractionSyncWorker` as contact Activities (see the OfflineSyncE2eTest section above).
- Verify on a physical device (Pixel 8a) running a debug build, against the `docker-compose.test.yml` backend:
  ```bash
  docker compose -f docker-compose.test.yml up -d --build
  adb reverse tcp:7300 tcp:7300
  cd android && ./gradlew :app:installObtainiumDebug
  ```
  Then in the app: log in → Settings → flip "Log calls as activities" on → grant → make/receive a call to a known contact → it appears on that contact's activity feed. Repeat for "Log messages as activities" with a text. Deny the dialog → the toggle snaps back off with a rationale; revoke the permission in system settings and re-enter Settings → the toggle renders off, not "on".
- The unit/Robolectric suite covers the permission state machine (`SettingsViewModelTest`), the grant-gated workers (`CallLogSyncWorkerTest`, `SmsBackfillWorkerTest`), the readers' missing-grant no-op (`CallLogReaderTest`, `SmsHistoryReaderTest`), and the scheduler additions (`TrackingWorkerSchedulerTest`). `TrackingPermissionsE2eTest` exercises the real toggle → flag → catch-up wiring on the harness.
- Distribution note (issues #1133, #1200): the app builds three distribution flavors from one source tree — `obtainium` (the gold-standard GitHub Release/Obtainium build), `foss` (F-Droid; no Firebase/GMS), and `play` (Google Play). The `play` flavor omits the call/SMS capture feature entirely (`app/src/play/AndroidManifest.xml` removes the `READ_SMS`/`RECEIVE_SMS`/`READ_CALL_LOG` permissions and the capture components; its `call_sms_tracking_available` resource is false, hiding the Settings toggles and skipping the capture workers), because Google Play restricts those permissions to default dialer/SMS apps. The `obtainium`/`foss` builds keep the full feature. See [docs/adrs/0022-distribution-variants.md](docs/adrs/0022-distribution-variants.md) and the [F-Droid submission runbook](docs/development/fdroid.md). The Play App Bundle can be produced on demand by the manual [`android-aab-build.yml`](.github/workflows/android-aab-build.yml) workflow; wiring it into the release is tracked as issue #1206.

**Android embedded local server (arm64 only, issue #1262)**
- Local-only mode runs the *real* Go backend inside the app process, talking to it over an app-private Unix socket (ADR 0028 Decision 2). The server is shipped as an executable in `jniLibs/arm64-v8a`, so it is **built, not committed**:
  ```bash
  cd android
  ./gradlew :app:buildEmbeddedServer
  ```
  This cross-compiles `backend/` (`CGO_ENABLED=0 GOOS=android GOARCH=arm64 -tags nodynamic`) into `app/build/generated/embeddedServer/jniLibs/arm64-v8a/libmycorrhizal.so`, which the packaging step merges into the APK. Without the property the task is skipped when the Go toolchain is absent, so an ordinary build without Go still succeeds — it just ships no local mode. Set `-PMYCORRHIZAL_BUILD_EMBEDDED_SERVER=true` to make `preBuild` build it automatically; with the property set a missing `go` **fails the build** (issue #1390) rather than silently producing a binary-less APK. Every release/distribution workflow (`docker-publish.yml`, `android-apk-build.yml`, `android-aab-build.yml`) sets it, installs Go via `actions/setup-go`, and asserts the binary is inside the finished APK/AAB. Manual check of the guard: `PATH=<no go> ./gradlew --no-daemon -PMYCORRHIZAL_BUILD_EMBEDDED_SERVER=true :app:assembleObtainiumRelease` must fail with "no `go` toolchain is on PATH". CI runs this on every PR (`android-tests.yml`, "Build the embedded server binary and assert it is packaged").
- **arm64-v8a devices only.** The CI emulator is x86_64 and cannot run the embedded server (the pure-Go SQLite stack's x86_64 syscalls are blocked by Android's seccomp filter); use the Pixel 8a. On any other ABI `LocalServerAvailability` hides the "Use on this device only" entry.
- **Release gate (issue #1339, enforced by #1486):** `LocalOnlyModeE2eTest` *skips* (it does not run) on the x86_64 CI emulator, so the green `Android E2E (emulator)` check proves nothing about local mode. Before every release candidate, from the repo root with a real arm64 device attached (and a clean tracked tree), run:
  ```bash
  scripts/android-local-mode-device-test.sh --record
  ```
  It runs `LocalOnlyModeE2eTest` through Gradle with the embedded server built, refuses to count a *skip*, a failure, a different test class or a non-arm64 device as a pass, and with `--record` appends a verifiable attestation to `.github/manual-gates.json` (commit, device, JUnit counts, sha256) and retains the JUnit XML under `.github/manual-gates-evidence/`. Commit both (`git commit -s`). `release.yml` then **requires** its `attest_manual_gates` input to name the gate (`android-local-mode-device`, verified: at most 14 days old, no watched path changed since) or skip it with a recorded reason (`android-local-mode-device=skip:<reason>`) — see [release-gates.md](docs/development/release-gates.md#manual-gates-issue-1486). The per-PR `backend/main_test.go` covers only the binary's `--embedded-host` contract.
  The script handles the two traps for you: (1) it passes `-PMYCORRHIZAL_BUILD_EMBEDDED_SERVER=true`, without which no `libmycorrhizal.so` is packaged and the test *skips*; (2) it installs under a suffixed applicationId (`-PMYCORRHIZAL_APP_ID_SUFFIX=.devicetest`, default; the `debug` build type in `app/build.gradle.kts` reads the property), because `connectedAndroidTest` uninstalls the package it installed and would otherwise wipe a real `com.mycorrhizal.crm` install and its local data. To run the Gradle command by hand, pass the same two properties plus `-Pandroid.testInstrumentationRunnerArguments.class=com.mycorrhizal.crm.e2e.LocalOnlyModeE2eTest`. Hilt `@EntryPoint`/`@InstallIn` declarations must live in the app's sources, never `src/androidTest` (`AndroidTestHiltDeclarationsTest`, issue #1374).
- The entry is also behind the `LOCAL_MODE_ENABLED` build flag (`app/build.gradle.kts`), on since the account-bundle backup (#1264) shipped alongside the host (#1108) — set it `false` to hide the entry. To test locally:
  ```bash
  cd android && ./gradlew :app:installObtainiumDebug
  ```
  No backend is needed: sign-in shows "Use on this device only"; the app starts the server, mints a local session, and lands on the dashboard. To verify durability, create a contact, force-stop the app, relaunch, and the data is still there.
- **Where the data lives:** `filesDir/local-server/` (database, photos, attachments, Unix socket, Keystore-wrapped `keys.bin`). The JWT signing secret and at-rest master key are generated on-device, wrapped by a dedicated Android Keystore key per purpose, and handed to the child process over its private stdin — never an environment variable or a plaintext file. Settings → Servers → (local) → **Delete local data** stops the server and deletes the directory behind a typed confirmation. See [docs/android-app.md](docs/android-app.md) and [docs/security/data-retention-lifecycle.md](docs/security/data-retention-lifecycle.md) §8.
- The server's own `/health` reports `deployment: "embedded"` with a reduced capability list; the client hides the network-only surfaces from that list (shares, webhooks, API tokens, DAV, users admin, system events, 2FA, device grants, notification channels) — no Android feature code branches on "is local" (issue #1263). The transport routes the sentinel host `embedded.invalid` over the socket; the release network security config carries the one cleartext carve-out for it.

**Android exported-surface allowlist (issue #1357, ADR 0029)**
- `ExportedSurfaceTest` (`android/app/src/test`) scans the *merged* manifest of every flavor x {debug, release} (obtainium/foss/play; app code plus every library's contributed manifest) and compares each effectively-exported component and every `<intent-filter>` (actions, categories, data scheme/host/path/mimeType) with the committed [`android/app/exported-surface-allowlist.txt`](android/app/exported-surface-allowlist.txt), which carries a reason per row. A new exported component/filter fails as `UNLISTED`; a row that no longer matches fails as `STALE`. It runs inside the existing PR steps `:app:testObtainiumDebugUnitTest` / `:app:testFossDebugUnitTest` (the unit-test tasks depend on the `process<Variant>MainManifest` tasks via `app/build.gradle.kts`); `cd android && ./gradlew :app:testFossDebugUnitTest --tests '*ExportedSurfaceTest*'` runs it alone. To update: prefer removing the surface (`exported=false`, `tools:node="remove"`); if it is genuinely needed, paste the row from the failure message into the allowlist and write the reason (who can invoke it, what guards it).

**Android Room migration tests (issue #480)**
- `android/core/data`'s `AppDatabase` (`version = CURRENT_VERSION`, `Migrations.kt`) now exports its schema JSON to `android/core/data/schemas/` on every compile (`exportSchema = true`, wired via `room.schemaLocation` in `core/data/build.gradle.kts`); commit the JSON diff alongside any migration you add. There's no schema JSON below version 16 — `AppDatabase`'s doc comment explains why and what that means for testing.
- `REGISTERED_MIGRATIONS` in `Migrations.kt` is the single source of truth for which version bump has a hand-written `Migration`; `DataModule.provideDatabase` builds its `.addMigrations(...)` call from that list. Run `cd android && ./gradlew :core:data:testDebugUnitTest` to run the whole Robolectric suite, including:
  - `Migration13To14Test` / `Migration14To15Test` / `Migration15To16Test` / `Migration16To17Test` — one class per registered migration, each building a realistic hand-written "before" database (`LocalDatabaseSchemaFixtures.kt`) and asserting it migrates cleanly through the real `AppDatabase` builder. `Migration16To17Test` (issue #479) also asserts every migrated outbox row is backfilled with its per-row `idempotencyKey` (the CON-04/ADR-0010 retry key that makes an ambiguous-failure re-sync replay rather than duplicate).
  - `Migration19To20Test` (issue #2629, `cached_circles` + `description`/`color`) — the upgrade-from-the-latest-release hop (v1.6.0 shipped Room v19): a *populated* v19 database (several circles, memberships, a contact, an outbox row) must keep every row and old column, with the new columns at their `''` defaults. `SchemaFixtureMatchesDumpTest` pins the hand-built v19 "before" fixture to the committed `19.json` column-for-column, so that proof starts from the shipped schema.
  - `PendingInteractionsSurviveMigrationTest` — the dedicated, thorough check that `pending_interactions` (the not-yet-synced outbox, the whole reason these migrations are hand-written instead of relying on `fallbackToDestructiveMigration`) survives the full v13→current chain in every field combination the entity supports.
  - `MigrationVersionCoverageTest` — the regression guard: fails if any version pair from `EARLIEST_KNOWN_VERSION` to `CURRENT_VERSION` has neither a registered migration nor an explicit entry in `ACCEPTED_DESTRUCTIVE_GAPS`. Hand-verify it by commenting out an entry in `REGISTERED_MIGRATIONS` and confirming this test fails, then restore it.
  - `DestructiveFallbackTest` — proves the destructive fallback fires (and the app recovers cleanly) for a version gap outside that covered range, and does *not* fire across the real registered chain.
- `app/src/androidTest/.../storage/RoomMigrationEncryptedTest` is the real-device counterpart: the JVM suite above runs against the plain framework SQLite factory (SQLCipher's native lib can't load on the JVM — same carve-out as `RoomCacheEncryptionTest`), so this instrumented test drives the same v13→current migration chain against a real SQLCipher-encrypted file. Runs as part of `./gradlew :app:connectedObtainiumDebugAndroidTest` (see the Android E2E section above for emulator/device setup) — no separate command.

**Android macrobenchmark (issue #263)**
- The `:macrobenchmark` module ([android/macrobenchmark](android/macrobenchmark)) measures app **cold / warm / hot startup** (`StartupBenchmark`, time-to-first-frame) and **dashboard render** (`DashboardRenderBenchmark`, `FrameTimingMetric` while scrolling the feed that one `/dashboard` call populates). It is a trend signal + local dev tool — **CI never gates on the numbers** (emulator timing variance); turning them into budgets is a separate follow-up.
- It runs against the app's `benchmark` build type (release R8/shrinker config, debug-signed, non-debuggable + profileable — see [android/app/build.gradle.kts](android/app/build.gradle.kts)).
- Startup scenarios need only an emulator/device. The dashboard scenario also needs the `docker-compose.test.yml` backend (it registers the same `e2euser` seed account as the E2E suite, then drives the real login UI).
- The app's `benchmark` build type inherits the release network security config, which forbids cleartext. Because the benchmark backend is plain HTTP, [android/app/src/benchmark/res/xml/network_security_config.xml](android/app/src/benchmark/res/xml/network_security_config.xml) overrides it with the same loopback (`10.0.2.2` / `127.0.0.1` / `localhost`) cleartext carve-out the debug source set has. Without it the app's login is blocked by `CleartextNotPermittedException` and the dashboard scenario fails with "dashboard did not load". `BenchmarkNetworkSecurityConfigTest` pins it; the `benchmark` variant is never distributed (release APKs still use the system-CA-only, cleartext-forbidden config).
- Run everything:
  ```bash
  docker compose -f docker-compose.test.yml up -d --build
  cd android
  ./gradlew :macrobenchmark:connectedCheck
  ```
  The `suppressErrors` list that lets this run on an emulator is baked into `macrobenchmark/build.gradle.kts` (`defaultConfig.testInstrumentationRunnerArguments`) — no `-P` flag needed. On a physical device, `adb reverse tcp:7300 tcp:7300` first and add `-Pandroid.testInstrumentationRunnerArguments.serverUrl=http://127.0.0.1:7300` (same as the E2E suite). Startup-only: `./gradlew :macrobenchmark:connectedCheck --tests '*StartupBenchmark'`.
- Results (`*-benchmarkData.json` + Perfetto traces) land under `android/macrobenchmark/build/outputs/`.
- CI runs it via the `android-macrobenchmark` job in [.github/workflows/android-tests.yml](.github/workflows/android-tests.yml) — same emulator + backend as `android-e2e`, same triggers (nightly / manual dispatch / path-gated push to `main`, never on a PR), `continue-on-error` so a red run never blocks. The trace/JSON is kept as a run artifact.

**Pen-test / demo environment (issue #849)**
- A one-command, reproducible instance of the shipped image pre-populated with realistic multi-user data (contacts, relationships, notes, activities, mixed sensitivities, soft-deletes, duplicates) — every seeded user a working login, one an admin, credentials written to the data volume. For hands-on penetration testing and for documentation screenshots.
  ```bash
  docker compose -f docker-compose.pentest.yml up -d --build --wait
  docker compose -f docker-compose.pentest.yml exec mycorrhizal cat /app/data/credentials.json
  docker compose -f docker-compose.pentest.yml down -v   # wipe
  ```
- `PENTEST_PROFILE=demo|smoke|typical|large` selects dataset size (default `demo`: one user, 35 contacts, screenshot-ready). Data is generated fresh from the drift-gated canonical manifest, so it stays current with the schema. Full runbook: [docs/development/pentest-environment.md](docs/development/pentest-environment.md).

**DAST (OWASP ZAP, issue #368)**
- Dynamic application security testing: boots the real all-in-one image (`docker-compose.test.yml`), then runs OWASP ZAP against it — an authenticated API scan seeded from [backend/openapi.yaml](backend/openapi.yaml) (via a minted `full`-scope API token handed to ZAP as a bearer header) plus an active scan of the SPA and the CardDAV/CalDAV discovery surface.
- The scan definition lives in [zap/zap-dast.yaml](zap/zap-dast.yaml); the pass/fail policy lives in [backend/cmd/zapgate](backend/cmd/zapgate) plus the ignore-list [zap/dast.ignore](zap/dast.ignore) (same "ignore-list with justification" shape as `android/.mobsf` and `docker/cis-hardening.ignore`).
- A deliberately-vulnerable **canary** server ([backend/cmd/dastcanary](backend/cmd/dastcanary)) runs alongside the app on `:7301`; its planted reflected-XSS must appear in the ZAP report or the gate fails as "blind". It never ships and is never part of the app.
- CI runs it nightly (not per-PR — DAST is slow/flaky) via [.github/workflows/zap-dast.yml](.github/workflows/zap-dast.yml). The verdict is `zapgate`; the full ZAP `report.json` is kept as a 30-day run artifact. Results are not uploaded to code scanning — a DAST finding has no source line to anchor a SARIF result to (issue #615). To run it locally:
  ```bash
  docker compose -f docker-compose.test.yml up -d --build
  # canary
  (cd backend && go build -o /tmp/dastcanary ./cmd/dastcanary && DAST_CANARY_ADDR=:7301 /tmp/dastcanary &)
  # authenticated session -> bearer token (throwaway user; fresh test DB only)
  BASE=http://localhost:7300/api/v1; U="dast_$RANDOM"; P='DastPassword123!'
  curl -s -c /tmp/c.txt -H 'Content-Type: application/json' -d "{\"username\":\"$U\",\"email\":\"$U@example.com\",\"password\":\"$P\"}" $BASE/register >/dev/null
  curl -s -b /tmp/c.txt -c /tmp/c.txt -H 'Content-Type: application/json' -d "{\"identifier\":\"$U\",\"password\":\"$P\"}" $BASE/login >/dev/null
  TOKEN=$(curl -s -b /tmp/c.txt -H 'Content-Type: application/json' -d '{"name":"dast","scope":"full"}' $BASE/api-tokens | python3 -c 'import sys,json; print(json.load(sys.stdin)["token"])')
  # scan (Linux: --network host; on Docker Desktop use host.docker.internal instead)
  docker run --rm --network host \
    -e ZAP_AUTH_HEADER=Authorization -e "ZAP_AUTH_HEADER_VALUE=Bearer $TOKEN" -e ZAP_AUTH_HEADER_SITE=localhost:7300 \
    -v "$PWD/zap:/zap/wrk:rw" -v "$PWD/backend/openapi.yaml:/zap/openapi.yaml:ro" \
    ghcr.io/zaproxy/zaproxy:stable zap.sh -Xmx6g -cmd -autorun /zap/wrk/zap-dast.yaml
  # gate (policy: ignore-list + canary self-test)
  (cd backend && ZAPGATE_REPORT=../zap/report.json ZAPGATE_IGNORE=../zap/dast.ignore go run ./cmd/zapgate)
  docker compose -f docker-compose.test.yml down -v
  ```
- Notes:
  - The scan is scoped to the throwaway test DB and must never point at real data.
  - The SPA serves unauthenticated static HTML; auth is enforced at the API layer, which the openapi-seeded scan exercises. ZAP's `ZAP_AUTH_HEADER_*` env vars are used because the app's login only sets an httpOnly cookie (no token in the body), which ZAP's JSON-auth method can't extract.
  - CardDAV/CalDAV use Basic auth + WebDAV verbs, which ZAP doesn't spider/fuzz well; the plan seeds the discovery surface by hand. Deep WebDAV fuzzing is issue #512.

**CI: path-gated checks (issue #264)**
- Every suite is **path-gated**: a PR runs only the suites relevant to the files it changes. The mapping from paths to checks lives in one place, [.github/filters.yaml](.github/filters.yaml) — change it there, not per-workflow. Each gated workflow has a `Detect Changes` job (`dorny/paths-filter`) whose boolean outputs the suite jobs `if:` on.
  - `backend/**` → Go fmt/vet/test, govulncheck, gosec, CodeQL(go), backend image build.
  - `frontend/**` (plus the shared `testdata/contract-fixtures`, `testdata/deep-links` and `testdata/geo-uri-fixtures.json` it reads) → vitest, tsc, eslint, Playwright e2e, CodeQL(js/ts), frontend image build.
  - `android/**` (plus the shared `testdata/contract-fixtures`, `deep-links`, `geo-uri-fixtures.json` and `phonekey-vectors` it reads) → Android unit/lint/assemble, instrumented e2e, CodeQL(java).
  - `backend/openapi.yaml` → backend + frontend + Android (the API contract).
  - `Dockerfile`, `docker-compose*.yml`, `docker/**` (nginx.conf etc.) → the e2e suites, which build and run the deployed artifact.
  - `.github/**` → everything (a workflow change can affect any check; this includes `filters.yaml` itself).
  - any `*.sh` script, the extension-less `.githooks/*`, or `android/gradlew` → the `shell` filter runs
    actionlint's shellcheck discovery over every tracked shell script (issue #1904).
  - `docs/**` → nothing here; the docs deploy job is already path-filtered to `docs/**`.
- **Why a skipped job is safe to require.** A job skipped by its `if:` conditional reports **Success** (GitHub's current behavior) and satisfies a required status check — unlike a whole workflow skipped by `on: paths:`, which leaves its checks pending and blocks merges. So we gate at the job level, never at the workflow `paths:` level, and every suite check below can be marked required without unrelated pre-existing failures blocking a PR.
- **Required checks on `main`:** the live `main-protection` ruleset is the exact list; do not restate it here. See [docs/development/repo-governance.md](docs/development/repo-governance.md) and `.github/rulesets/main-protection.json`. `enforce_admins` is on, so the checks apply to admins too.
- **Verifying the mapping** after touching `filters.yaml`: open small PRs that touch only one area (`android/`, `backend/`, `docs/`, `backend/openapi.yaml`) and confirm each runs exactly the intended suites and reports the rest as skipped.

**CI: flake detection and test-health signal (issue #268)**
- All three suites retry a failed test once in CI and surface the flake instead of silently (or loudly) failing the required check:
  - **Go** runs through `gotestsum --rerun-fails=1` ([unit-tests.yml](.github/workflows/unit-tests.yml)); tests that failed then passed on retry are written to `rerun-fails.txt` (uploaded as an artifact) and printed as "Flaky tests" in the job log.
  - **vitest** sets `retry: 1` and the `junit` + `github-actions` reporters in CI ([vitest.config.ts](frontend/vitest.config.ts)); anything that only passed on retry lands in the job summary's "Flaky Tests" section.
  - **Android** applies `org.gradle.test-retry` to every module's `Test` tasks via the build-logic convention config ([AndroidConfig.kt](android/build-logic/src/main/kotlin/com/mycorrhizal/crm/buildlogic/AndroidConfig.kt)); the `Detect flaky unit tests` step in [android-tests.yml](.github/workflows/android-tests.yml) greps the test-results XML for retained failures after a green run. The instrumented E2E suite is retried once at the step level (the retry plugin only covers JVM `Test` tasks); a retried attempt's failing XML is preserved under `app/build/flaky-attempt-*/`, and the `Name failing instrumented tests` step prints each `Class#method: <first failure line>` to the log and job summary (issue #3472).
- **PR annotations**: [test-report.yml](.github/workflows/test-report.yml) runs on `workflow_run` after the Unit Tests / Android Tests workflows, downloads each suite's JUnit XML artifact, and creates Check Runs with code annotations via `dorny/test-reporter`. It runs in the default-branch context so fork PRs (read-only token) still get annotated; the suite jobs remain the required checks and these reports are informational. A flaky test shows up as a failure in a report while its required check is green — that green-check-plus-failed-report combination *is* the flake-vs-regression distinction.
- **Keep the Scorecard check green on changed workflow lines**: GitHub's Advanced Security Scorecard flags lines added by a PR with a top-level `checks: write` and with unpinned action versions. New/changed workflow steps therefore pin actions by commit SHA with a `# <tag>` comment (the one exception: `test-report.yml`'s job-scoped `checks: write`, which `dorny/test-reporter` genuinely needs to create Check Runs). Older, untouched workflow lines still use plain `@vN` tags; pin them when you touch them.

**Client-side secret scanning (gitleaks, issue #376)**
- GitHub's own secret scanning only sees a secret after it's pushed. To catch one before it ever leaves your machine, [.githooks/pre-commit](.githooks/pre-commit) runs `gitleaks protect --staged` against exactly what's staged, using the rule config in [.gitleaks.toml](.gitleaks.toml) (extends gitleaks' default rule pack, plus the `mycorrhizal-app-token` rule for this app's `mycorrhizal_` / `mycorrhizal_feed_` bearer formats — issue #1877). The extended default pack's `generic-api-key` rule also catches this app's unprefixed webhook signing secret and device-grant token when they are labelled/assigned (`WEBHOOK_SECRET=…`, `"device_token":"…"`, `Secret: "…"`), but a bare 43-character base64url value is indistinguishable from other random data; prefixing those two formats would make them detectable but is a deferred credential-format change (issue #1938). Requires the `gitleaks` binary on `PATH` (`brew install gitleaks`, or a release binary from [github.com/gitleaks/gitleaks](https://github.com/gitleaks/gitleaks#installing)); fail-closed, so a missing binary blocks the commit rather than silently skipping the scan.
  - CI closes the `--no-verify`/web-UI hole in the always-on `Docs & security-doc citations` job ([unit-tests.yml](.github/workflows/unit-tests.yml)): [.github/scripts/secret-scan-app-tokens.sh](.github/scripts/secret-scan-app-tokens.sh) walks the full git history with gitleaks (pinned in [backend/tools.mod](backend/tools.mod)), using the **base branch's** `.gitleaks.toml` fetched from `origin/<default>`. It extracts only the `mycorrhizal-app-token` rule, so the base config's top-level/default-pack allowlists cannot hide a finding; it scans the git directory with no `.gitleaksignore` and `--ignore-gitleaks-allow`, so a PR cannot suppress its own finding. It fails closed on a shallow checkout, a missing/unreadable base config, an unextractable rule, a missing binary, or any finding.
  - If a rule ever false-positives on deliberately-fake test material, add a scoped allowlist entry to `.gitleaks.toml` rather than disabling the rule globally. The history scan extracts the app-token rule together with any `[[rules.allowlists]]` beneath it, so a rule-scoped entry is what also applies there; a top-level `[[allowlists]]` entry belongs to the default pack and is deliberately not inherited by that scan.
- The pre-commit and CI scans do not replace server-side scanning. GitHub secret scanning and **push protection** are enabled, but only for provider-known formats: non-provider/generic patterns, validity checks and custom patterns are unavailable on this user-owned public repository (verified 2026-10-24, recorded in [`docs/security/asvs-l2.md` V1.1.1](docs/security/asvs-l2.md)), so GitHub does not know the `mycorrhizal_…` format (or the unprefixed webhook/device-grant formats). The `.gitleaks.toml` rules/default pack are the layer that does, within the limits above.
- **Same hook, more checks:** `.githooks/pre-commit` also runs local mirrors of CI's linters and a
  few governance/drift checks (path-scoped to what's staged), and `.githooks/commit-msg` enforces
  DCO sign-off. Staged shell scripts are shellchecked (issue #1904), which requires the
  `shellcheck` binary on `PATH` (`apt install shellcheck`, `brew install shellcheck`; fail-closed,
  like gitleaks). **One-time setup per clone** (and once more in every linked worktree — see the
  script's own comments for why):
  ```bash
  bash scripts/install-git-hooks.sh
  ```
  Bypass a single commit with `git commit --no-verify` (e.g. a deliberate false positive you've
  already reviewed) — full list of what runs, and what's deliberately excluded, in `.github/AGENTS.md`'s
  "Local pre-commit checks" section.

**Spelling (typos, issue #1910)**
- The same pre-commit hook runs [`typos`](https://github.com/crate-ci/typos) over the whole tree, using the committed [`_typos.toml`](_typos.toml) excludes/allowlist. CI runs the same pinned version in the `Docs & security-doc citations` job, so a typo in a doc, comment, or English UI string fails before review. Requires the pinned `typos` binary on `PATH` (`cargo install typos-cli --version 1.51.1 --locked`, or a release binary); fail-closed on a missing or mismatched version.

**Commit sign-off (DCO, OSPS-LE-01.01)**
- Every commit must carry a `Signed-off-by:` trailer matching its author (`git commit -s`) — the [Developer Certificate of Origin](DCO) 1.1. [.github/workflows/dco.yml](.github/workflows/dco.yml) checks every non-merge commit in a PR and fails on a missing or non-matching sign-off; fix a branch with `git rebase --signoff origin/main` then `git push --force-with-lease`. It is not path-gated (it runs on every PR). Add it to the `main` ruleset's required checks alongside the suites listed above. Contributor-facing copy: [docs/development/contributing.md](docs/development/contributing.md#sign-your-commits-dco); project roles and sensitive-resource access: [GOVERNANCE.md](GOVERNANCE.md). [.githooks/commit-msg](.githooks/commit-msg) (installed by the same `scripts/install-git-hooks.sh` above) catches a missing/non-matching sign-off locally, before the commit exists.

**Data & Integrations**
- SQLite lives at `SQLITE_DB_PATH` (default mycorrhizal.db); migrations in [backend/database/migrations](backend/database/migrations) are embedded into the binary and auto-run on startup.
- JWT expiry, HTTP timeouts, trusted proxies, and Resend email settings are declared in [backend/config/config.go](backend/config/config.go) and loaded based on environment variables; use Config.Validate to catch misconfigurations.
- File uploads stream through [backend/controllers/photo_controller.go](backend/controllers/photo_controller.go) and land in `static/photos`; served through protected routes to enforce auth.
- API consumers expect consistent field casing (e.g., `Firstname` in responses vs. lower-case in queries); follow existing JSON tags in [backend/models/contact.go](backend/models/contact.go).
- Deletions often clean up dependent entities manually (contacts remove reminders, notes, relationships, and activity links); mirror transaction patterns from [backend/controllers/contact_controller.go](backend/controllers/contact_controller.go).

**Dependencies & Updates**

- **Backend (Go modules)**
	1. `cd backend && go mod tidy && go mod verify` to pull new indirect deps, drop unused modules, and confirm checksums.
	2. Use `go get -u ./...` (or target a module) when you intentionally bump versions; commit both go.mod and go.sum together.
	3. Re-run `go test ./...` (or `make test`) plus `make migrate-status` if schema changes shipped with the upgrade.

- **Frontend (Yarn)**
	1. `cd frontend && yarn install --check-files` to sync lockfiles and ensure native binaries rebuild.
	2. For minor bumps run `yarn upgrade` (or `yarn up <pkg>@latest` for a specific lib); keep `yarn.lock` in the PR.
	3. After upgrades, run `yarn build` for production bundles

**Releases (only relevant for maintainers)**

Cutting a release is **one action**: the *Release* workflow
([.github/workflows/release.yml](.github/workflows/release.yml)) → *Run workflow* → enter the
version (e.g. `v0.6.6`). It registers the release's schema fixture
(`internal/schemafixture.SupportedReleases` + a `cmd/genschema` dump) on `main`, commits it, and
pushes a lightweight tag at that commit. The tag push triggers
[docker-publish.yml](.github/workflows/docker-publish.yml), which builds and signs the three
Docker images and the release APK, mints SBOMs + SLSA provenance, and creates the GitHub Release
from the version's `CHANGELOG.md` section. First assemble the fragments:
`cd backend && go run ./cmd/changelogassemble -write` folds `changelog.d/` into
`[Unreleased]` — commit `CHANGELOG.md` with the deleted fragment files — then
rename `[Unreleased]` to `[X.Y.Z] - YYYY-MM-DD`. The workflow refuses to tag with
an unassembled fragment or without the renamed section. See
`docs/security/release-verification.md` → "How a release is cut".

- **Version**: `vMAJOR.MINOR.PATCH`, and a tag that does not exist yet. A patch release that ships
  no new migration is fine — it shares its predecessor's schema (the fixture dump is byte-identical
  under a new name); `Version:` in `releases.go` is the *migration* version, not a release counter.
- **After dispatch**: watch `docker-publish.yml`. If it fails *after* the tag was pushed, re-run
  **it** from its own *Run workflow* button with the `tag` input (its recovery path) — do **not**
  re-dispatch *Release*, which refuses an existing tag.
- **Do not `git tag` / `git push` a release tag by hand.** A tag pushed with the default
  `GITHUB_TOKEN` (or a plain local push that never runs CI's App-token path) can leave
  `docker-publish.yml` untriggered.

One-time setup (already done for this repo; re-do only if the App is rotated):

- A GitHub App with **Contents: write**, installed on the repo.
- Repo variable `RELEASE_APP_ID` + repo secret `RELEASE_APP_PRIVATE_KEY` (the App's private-key PEM).
- The App added to `main`'s ruleset **bypass list** (`main-protection`) so `release.yml` can push
  the fixture commit and the tag directly. A tag pushed by the App is a real `push` event, which is
  what lets it trigger `docker-publish.yml` — `GITHUB_TOKEN` pushes cannot.

Downstream:

- Operators deploy a new version with `docker compose pull && docker compose up -d`, pinning
  `IMAGE_TAG` to the release (or `1.5.0@sha256:…` for an exact image) when they need reproducibility.
  Source builds use the `docker-compose.build.yml` override; see the Docker section above.
- Each published GHCR image (still built and signed here, for direct-pull/verification use) carries
  an SBOM and SLSA provenance attestation and is keylessly signed with `cosign`; the release APK
  carries GitHub-native SLSA build provenance plus an additive cosign co-signature. Full
  operator-facing verification steps (exact commands, what expires and when):
  `docs/security/release-verification.md`.