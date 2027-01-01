# Android — Kotlin, Compose, Gradle

Read the root `AGENTS.md` first. Android shares the frontend trap IDs (`frontend/AGENTS.md`) for
anything mirrored across clients; the Kotlin-specific rules are here.

## Modules and build

- `android/app` is the application module; `android/core/*` (`data`, `domain`, `model`, `network`,
  `testing`, `ui`) are shared libraries; `android/feature/*` holds screen-level features
  (`contacts`, `settings`, `tracking`, `timeline`, `circles`, …); `android/macrobenchmark` is a
  separate `com.android.test` module; `android/build-logic` holds convention plugins.
- Distribution flavors are `obtainium` (the self-hosted GitHub-release build), `foss` (F-Droid; no
  Firebase/GMS), and `play` under the `distribution` dimension. Proprietary push code lives in the
  `obtainium`/`play` source sets and the shared `fcm` directory; the base code stays flavor-free.
  Flavor-qualified tasks are the norm — `./gradlew :app:connectedObtainiumDebugAndroidTest` for
  instrumented tests.
- `detekt` is the Kotlin lint **and formatting** gate: `cd android && ./gradlew detekt` on any
  Kotlin change. The `ktlint` wrapper rule set enforces code style `android_studio` (mirrored in
  `android/.editorconfig`; the wrapper reads `config/detekt/detekt.yml`, not the editorconfig).
  The same task also runs the Compose rule set (`io.nlopez.compose.rules:detekt`) for composable
  correctness; disabled rules and the one intentional anchor-modifier suppression carry reasons in
  `config/detekt/detekt.yml`/`LabelledDropdown.kt`. Auto-correct formatting with
  `./gradlew detekt --auto-correct`; there is no detekt baseline, so findings are fixed rather than
  grandfathered. detekt 2.x supports the JDK 25 build JVM, so no JDK downgrade is needed; CI runs
  the same task in `android-tests.yml`'s `android-analysis` job (one of four parallel legs behind the required `Android (Gradle)` aggregator). There is no Gradle step in the local
  pre-commit hook (too slow to launch a build per commit).
- Dependency hygiene uses the `dependency-analysis` Gradle plugin: `cd android && ./gradlew
  buildHealth` reports unused, misdeclared and transitively-used dependencies per module. It is a
  **hard gate** in the `android-analysis` leg of `Android (Gradle)` (the report is appended to the job summary): any advice
  fails the build unless it is an accepted exception in the root `build.gradle.kts`, where each carries
  its reason (transitive advice is ignored because the Compose BOM/AndroidX constraints supply those
  deliberately; annotation-processor and convention-plugin dependencies are invisible to the analyzer).
  A dependency change that alters a `release` classpath needs `resolveAndLockAll --write-locks` and
  the new `gradle.lockfile`s; CI rewrites them and fails on a diff (`verifyDependencyLocks` cannot see an undeclared pin).
- `lint` is the Android resource/manifest/framework gate and treats **warnings** as errors (issue
  #1902): `./gradlew --warning-mode=fail lintDebug :app:lintObtainiumDebug :app:lintFossDebug`.
  The shared config is `android/lint.xml`, where every `ignore` carries a reason (dependency
  freshness is Dependabot's).
  There is deliberately no `lint-baseline.xml`: a new exemption needs a reasoned per-check `ignore`
  and, when it is deferred work, a linked follow-up issue.

## Screenshot goldens

Issue #2534: Compose visual regression runs on the same Robolectric stack via
Roborazzi, in `:feature:contacts`, `:feature:auth` and `:feature:settings`
(`src/test/kotlin/.../screenshot/`, goldens in `src/test/screenshots/`). Each
test renders a stateless `*Content` composable from a hand-built state across
light/dark x font scale 1.0/2.0 on a Pixel 7, plus one
`RobolectricDeviceQualifiers.MediumTablet` run where the screen has a layout
branch worth pinning; never feed a golden a ViewModel, Hilt, network, clock or
generated ID. Verify with
`./gradlew :core:ui:verifyRoborazziDebug :feature:contacts:verifyRoborazziDebug
:feature:auth:verifyRoborazziDebug :feature:settings:verifyRoborazziDebug
:app:verifyRoborazziObtainiumDebug`
locally; CI does not run a separate screenshot step — the `android-unit` job's
unit-test step passes `-Proborazzi.test.verify=true`, so the goldens verify
inside the test pass that already happens (~0.2 s for the whole matrix, not a
second module run). After an intentional visual change regenerate with
`./gradlew :feature:contacts:recordRoborazziDebug` (or the module that changed)
and commit the PNG diff (the diff is the review). Diffs land in
`build/outputs/roborazzi/`. Record on Linux, CI's platform — never hand-edit or
delete a golden to turn a build green.

Issue #3112: `:core:ui` records one golden per `GeneratedThemes` key x light/dark of the debug
`ThemeGalleryScreen` (`ThemeGalleryScreenshotTest`, `src/testDebug`, goldens
`src/test/screenshots/theme_gallery_<id>_<mode>.png`). They use Pixel 7's width and density at font
scale 1.0 in a 2100dp-tall window (`GALLERY_HEIGHT_DP`), so the whole gallery is in each golden; the
test fails when the gallery outgrows that height, which then has to be raised and the goldens
re-recorded. A new `assets/themes/*.json` fails it, and `ThemeGalleryGoldensMatchThemesTest` fails on a
missing or orphaned golden, until you run `./gradlew :core:ui:recordRoborazziDebug` and commit the
PNGs. Look at a recorded golden before committing it: the point is rendered contrast, not a diff.

UI code never shows a raw exception message or an English literal fallback:
`RawErrorTextGuardTest` (`core/ui`, issue #2920) fails on it; render a translated string, or list a
non-UI finding in its `ALLOWED` set with a reason.

Issue #2535: the **pseudo-locale (en-XA)** pass is the one exception to the
module-local rule. It lives in `:app` — tests in
`src/testObtainiumDebug/kotlin/.../screenshot/`, goldens in
`src/test/screenshots/*_pseudo.png` — because aapt2 generates `values-en-rXA`
only at the app's link step; a library module's test resource APK carries zero
`(en-rXA)` entries, so the same test there would render plain English and pass
silently. The variant source set is deliberate: obtainium is the superset flavor
(foss/play only strip features), so its coverage extends to them, and the pseudo
resources are debug-only. Running the suite per flavor would execute identical
captures and race on one golden path, so do not widen it to `src/test/` or
`src/testObtainium/`, and never copy the goldens per flavor. The same pass runs
`PseudoLocaleHardcodedStringTest`, which fails on unbracketed UI text that is
not explicitly listed fixture user content.

## Instrumented E2E

The suite in `android/app/src/androidTest` drives the real app against the real
`docker-compose.test.yml` backend — login → list → detail → edit, favorites, archive/delete + audit
undo, deep links, local mode, and the rest. Emulator:
`cd android && ./gradlew :app:connectedObtainiumDebugAndroidTest`. Physical device (Pixel 8a):
`adb reverse tcp:7300 tcp:7300` first, then the same task with
`-Pandroid.testInstrumentationRunnerArguments.serverUrl=http://127.0.0.1:7300`. Full runbook in
`README-developer.md`; CI runs it via the `android-e2e` job in `android-tests.yml`. An Android
ticket with an E2E gate should point here, not at a manual on-device checklist.

## Macrobenchmark

`android/macrobenchmark` measures cold/warm/hot startup (`StartupBenchmark`) and dashboard
render/scroll frame timing (`DashboardRenderBenchmark`, logged into the same
`docker-compose.test.yml` backend the E2E suite uses). It runs against the app's `benchmark` build
type (release R8 config, debug-signed, profileable). **Not a gate** — the `android-macrobenchmark`
job is `continue-on-error` and asserts no timing threshold (emulator variance); it is a trend signal
and a local tool (`./gradlew :macrobenchmark:connectedCheck`; the emulator-guard `suppressErrors`
list is baked into `macrobenchmark/build.gradle.kts`). No Baseline Profile is shipped yet.

## Mutation testing (pitest)

Issue #3505: `:core:network` and `:core:data` apply the Android
`pl.droidsonroids.pitest` plugin (0.3.0 — the first release that supports AGP 9's
new DSL and Gradle 9) with a **bounded** target set in each module's
`build.gradle.kts`, not the whole module:

- `:core:network` — `RetryInterceptor`, `ClientVersionInterceptor`,
  `BaseUrlInterceptor`, `ContentDisposition` and their four test classes.
- `:core:data` — `PhoneKey`, `LocalServerHost`, `Converters`, `ShareDraft` and
  their four test classes.

Run either locally with:

```bash
cd android
./gradlew :core:network:pitestDebug
./gradlew :core:data:pitestDebug
```

Reports are HTML + `mutations.xml` at
`core/<module>/build/reports/pitest/debug/`. This is a **trend signal, not a
gate**: the nightly `android-mutation` job in `android-tests.yml` runs it on
`schedule`/`workflow_dispatch` only, is not in the `Android (Gradle)` aggregator,
and no threshold is enforced (`mutationThreshold = 0`). Keep it out of PRs — a
bounded run still forks PIT JVMs and is far too slow for the required path.

Baseline measured locally on 2026-12-10 (JDK 25, targeted classes as above):

| Module | Mutations | Killed | Survived | No coverage | Timed out | Score |
|---|---:|---:|---:|---:|---:|---:|
| `core:network` | 31 | 14 | 9 | 1 | 7 | **68%** (21 detected) |
| `core:data` | 49 | 45 | 4 | 0 | 0 | **92%** |

The score is PIT's own formula: a TIMED_OUT mutant counts as detected (killed)
and stays in the denominator, so `core:network`'s 14 KILLED + 7 TIMED_OUT is
21/31. Those timeouts are retry-loop mutants (the increment mutant can make the
loop non-terminating), not missing tests; the HTML report names every one. The
network XML is `partial="true"` for the same reason. Record the nightly score
with the run date after two weeks of data, then decide whether to ratchet
`mutationThreshold` or keep the leg advisory. A target/module change must update
this table and the bounded sets together.

## Client mirrors

Enums and registries on the wire are hardcoded mirrors of the backend `oneof` validators (frontend
trap #4) — there is no dynamic type-list endpoint. Adding a token backend-side means updating the
Kotlin copy (`core/model/.../registry/`, `ContactFieldKey`, etc.) by hand, with a comment noting the
mirror. The network models in `core/model/network` are pinned against the shared contract fixtures;
the generated TS types do not cover Kotlin, so contract changes need a deliberate Android review.

## Generated artifacts

`core/ui/.../icons/MdiLinkIconPaths.kt` comes from `assets/link-field-type-icons.json` via
`node scripts/link-icons/generate.mjs --target android`; drift test `scripts/link-icons/generate.test.mjs`.
`core/ui/.../theme/GeneratedThemes.kt` is generated from `assets/themes/*.json` by
`node scripts/themes/generate.mjs --target android` — never hand-edited; drift test
`scripts/themes/generate.test.mjs`. Standard: `docs/design/theme-standards.md`.
`ThemeContrastTest` checks every generated palette against the text, non-text (3:1),
hover-label and border floors without rendering; `ThemeTest` pins the M3 mapping.
Theme names/descriptions are resolved by name in `ThemeCatalog`, so the resource shrinker must keep
them through `android/app/src/main/res/raw/keep.xml`; a keep.xml in a library module is replaced by
the app's file of the same name and does nothing.

## Theme gallery (debug only)

`core/ui/src/debug/` holds `ThemeGalleryScreen`/`ThemeGalleryActivity` and a debug manifest (#3055), so release
builds contain neither. View a theme: `adb shell am start -n <appId>/com.mycorrhizal.crm.ui.gallery.ThemeGalleryActivity
--es theme cornflower --ez dark true`. `ThemeGalleryScreenTest` (`src/testDebug`, because the screen is debug-only and
`testReleaseUnitTest` also compiles `src/test`) renders it under every `GeneratedThemes` key x light/dark and fails on an
unlabelled interactive element; `ThemeGalleryDebugOnlyTest` pins that nothing in `src/main` references it.
The rendered per-theme goldens are in "Screenshot goldens". Snackbars use the theme's `inverseSurface`,
`inverseOnSurface` and `inversePrimary` (mapped in `colorSchemeFor`; the action is the other mode's primary, adjusted toward the message colour by `readableAccent` only as far as
`accentTarget` needs: 80% of the best contrast that pair reaches, capped at 7:1), pinned by `ThemeTest` and `ThemeContrastTest`.

`ComposeA11yChecksTest` (on-demand, API 34+) runs once each
for `mycorrhizal`, `high-contrast` and `inkcap` (greyscale), writing `theme_id` to the DataStore first, and scans the
dashboard, a contact's detail and Settings with ATF's hierarchy checks over `UiAutomation`'s accessibility tree (ATF 4.1.1),
which includes the Compose nodes. A missing label fails the run and names the node. It requires the app's own window to be
in front (`awaitAppRoot` first answers a framework "… isn't responding" ANR dialog that a cold emulator raises over the app
— closing another process, waiting on our own — then fails naming the package that has focus if something else is still
there) and a Compose-sized tree (30+ elements;
the screens measure 43-67), so it cannot pass blind. ATF's own `TextContrastCheck`, `ImageContrastCheck` and `TextSizeCheck`
are `NOT_RUN` for node-info trees, so `RenderedTextContrast` (#3169) measures text contrast itself. In the screenshot taken after
`awaitAppRoot`, it crops every visible, enabled text node with ATF's `ContrastSwatch` estimate. It fails below the theme tier's text
floor from `ThemeContrastFloors` (`:core:ui`, shared with `ThemeContrastTest`), naming screen, theme, text, bounds and ratio. Icon
(non-text) contrast stays with the goldens and `ThemeContrastTest`. The theme standard refuses a palette whose text fails, so the
probe's mutation check has to inject the failing colour after `prepareThemes` (see #3169's PR).
The Espresso `AccessibilityValidator` and `enableAccessibilityChecks()` paths see only the `DecorView`; do not use them.
