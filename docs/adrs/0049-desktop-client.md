# ADR 0049: Desktop client — do not build one now; document the PWA and CardDAV paths

- **Status:** accepted
- **Date:** 2026-12-18
- **Decides:** issue #3049 (spike: desktop client — options, effort, maintenance cost and trade-offs).
  This ADR is the written recommendation the spike asked for. It is not a desktop client and merges
  no production code.
- **Related:** ADR 0028 (local-only Android mode and the embedded Go backend), ADR 0034 and ADR 0044
  (passkeys and the single-origin relying-party model), ADR 0036 (app-password scopes for
  CardDAV/CalDAV), ADR 0041 (CardDAV sync scope), ADR 0022 (distribution variants), CLAUDE.md
  (no `os/exec` on a server or request path; no paid services).

## Context

Mycorrhizal has three client surfaces today: the React web app (an installable PWA), the Android app
(which can embed the Go backend, ADR 0028), and CardDAV/CalDAV sync for third-party clients. The
question is whether a fourth surface, a desktop application, earns its keep.

What exists, measured on this branch:

- **The web app is already an installable PWA.** `frontend/public/manifest.json` declares
  `display: standalone`, themed icons and a `share_target`; `frontend/src/service-worker.ts`
  precaches the app shell (about 2.1 MB gzip across all chunks, per `frontend/bundle-budget.json`),
  handles Web Push and the share target. Desktop Chromium browsers install it as a window with its
  own icon, notifications and share-target registration.
- **The frontend is built around one origin.** It authenticates with an httpOnly cookie
  (`credentials: 'include'` in `frontend/src/api/client.ts`), the backend allows exactly one CORS
  origin (`FRONTEND_URL`), and `FRONTEND_URL`'s hostname is the passkey relying-party ID and the
  only accepted WebAuthn origin (`backend/config/config.go`, ADR 0034/0044).
- **The backend already runs as an embeddable child process.** `main.go` has an `--embedded-host`
  entry point that reads a framed `HostConfig` from stdin and serves a single-user, storage-only
  deployment on a Unix domain socket (`backend/embedded/host.go`, ADR 0028). The route set is pinned
  by `embedded_route_census_test.go`. Stripped, pure-Go (`CGO_ENABLED=0`) binary sizes measured for
  this ADR: 43.4 MB linux/amd64 (16.5 MB gzip), 40.2 MB linux/arm64, 41.0 MB darwin/arm64.
- **The backend does not build for Windows.** `GOOS=windows` fails on `syscall.Statfs` in
  `internal/diskspace/diskspace.go` and `metrics/metrics.go` (two files; `services/alerting_conditions.go`
  and `internal/fsguard` also touch Unix-only calls and would need checking). Small, but real, and
  it is the only cross-compile of the four tried that fails.
- **The Android app is large and Android-specific.** About 640 main-source Kotlin files across six
  `core` modules and eighteen `feature` modules, on Hilt, Room/SQLCipher, WorkManager and Android
  Keystore. The web UI is about 245 non-test components.
- **Every client carries gates.** Localization in five locales, WCAG 2.2 conformance claims
  (`docs/accessibility-vpat-wcag-2.2.md`), ASVS/MASVS rows, release-gate composition (64 workflows
  already), and a coverage ratchet per area.
- **Constraints.** One maintainer, on Linux (GNOME). No paid services (issue #2538 was closed on this rule): an Apple
  Developer Program membership and a Windows code-signing certificate are paid services.

### What a desktop client could add over the PWA

Honest list, because the case rests on it:

1. A tray icon, background notifications when no browser window is open, and a global quick-capture
   shortcut.
2. Credentials in the OS keyring instead of a browser cookie jar.
3. An offline-capable local mode (ADR 0028 on a laptop).
4. Presence where there is no PWA install: Firefox on desktop has no install, Safari on macOS only
   "Add to Dock".

Items 1 and 2 are marginal for a CRM people open a few times a day. Item 4 is a distribution gap, not
a capability gap. Item 3 is the only one the PWA genuinely cannot do, and it serves a user who has no
server, which is a small slice of a self-hosted product whose target user runs one.

## Options

Effort figures are the author's estimates in person-weeks for one engineer already familiar with the
repo, for an MVP (login, contact list/detail, search, offline read) and for parity with the web app.
They are planning ranges, not measurements.

| Option | Reuse | MVP | Parity | Platforms | Distribution | Verdict |
|---|---|---|---|---|---|---|
| **A. PWA only** (document install) | All of `frontend/` | 0.5 (docs) | 0 | Any Chromium; Safari "Add to Dock"; none on Firefox desktop | None needed | **Do** |
| **D. CardDAV/CalDAV only** (GNOME Contacts, Evolution, KDE PIM, Thunderbird) | All of the server | 0.5 (docs) | n/a: contacts and calendar only, no notes, activities, cadence or relationships | Linux, macOS, Windows via their native apps | None needed | **Do** (docs) |
| **B1. Tauri shell, remote-URL mode** (window loading the user's server) | `frontend/` unchanged | 1–2 | 2–4 | Linux (WebKitGTK), macOS, Windows | Flatpak/AppImage/deb free; macOS notarisation and Windows signing paid | Marginal over A |
| **B2. Tauri or Wails shell, bundled frontend + embedded backend sidecar** | `frontend/` plus `--embedded-host` | 4–7 | 8–14 | Same | Same | Only real new capability; revisit |
| **B3. Electron** | `frontend/` | 2–3 | 4–6 | Linux, macOS, Windows | ~100+ MB installer, Chromium CVE tracking; same signing costs | Worse than B1/B2 for this project |
| **C1. GTK4/libadwaita** | Backend only | 10–16 | 30–50 | Linux only | Flathub, free | Rewrite of 245 components |
| **C2. Qt/QML** | Backend only | 10–16 | 30–50 | Linux, macOS, Windows | Same paid-signing issue off Linux | Same rewrite, more platforms |
| **C3. Kotlin Multiplatform / Compose Desktop** | Android `core`/`feature` after a KMP migration | 12–20 | 35–60 | Linux, macOS, Windows | Same paid-signing issue off Linux | Hilt, Room/SQLCipher, WorkManager and Keystore all need KMP-safe replacements first |

### The shell-mode problem (B1 versus B2)

The single-origin model decides what a wrapper can be:

- **Remote-URL mode (B1)** navigates the webview to the user's server, so the origin, cookie and
  passkey relying party all stay correct. It also adds almost nothing over option A: it is a browser
  window to the same page. Tray and notifications are the only gain, and the service worker and Web
  Push behaviour inside WebKitGTK (Tauri, Wails) is unverified here.
- **Bundled-frontend mode** serves `frontend/` from `tauri://localhost` or similar and calls a remote
  server cross-origin. That breaks the `FRONTEND_URL` CORS allowlist, `SameSite` cookies and passkeys,
  all of which key on one origin. Making it work means a bearer-token auth path in the web client,
  CORS for a custom scheme, and giving up web passkeys. That is a client-side auth redesign, not a
  wrapper.
- **Bundled frontend plus embedded backend (B2)** sidesteps cross-origin by talking to a local backend
  over a Unix socket, exactly the Android local profile. It is the only option with a distinct
  capability. It inherits ADR 0028's trade-offs: no passkeys (no public RP ID), no CardDAV serving, a
  sidecar whose lifecycle the shell owns, one local copy of the data needing backup, and an
  attach-to-server import path.

### Costs that apply to every shell option

- **Signing is where the no-paid-services rule bites.** Linux via Flathub/AppImage costs nothing.
  macOS distribution that avoids Gatekeeper warnings needs a paid Apple Developer membership; Windows
  SmartScreen reputation needs a certificate or a paid signing service. A free-tier route may exist for
  open-source projects but was not verified. Without signing, the macOS and Windows builds are
  "right-click, open anyway", which is a support burden, not a product.
- **Auto-update** needs a signed update channel; Flatpak provides it on Linux, other platforms need the
  shell's updater plus a signing key to protect (new key-custody row in the security docs).
- **Security surface.** A shell that hosts a webview with an embedded backend adds a local IPC
  boundary, a webview hardening checklist (CSP, no remote navigation, no Node integration for
  Electron) and an ASVS/MASVS mapping. The `os/exec` rule in CLAUDE.md targets server and request
  paths, so a desktop host spawning a sidecar is outside it, but it should say so explicitly in
  `docs/security/asvs-l2.md`, as build tooling does today. Wails can instead call `embedded.Start`
  in-process and avoid spawning anything.
- **CI and release.** New build matrix per OS (three runners), signing steps, an update-manifest
  publisher, a smoke test per platform, and entries in `.github/AGENTS.md` gates, `release-readiness`
  and `manual-gates.json`. Dependency load grows by a Rust or Electron toolchain on top of Go, Yarn and
  Gradle. Windows additionally needs the `syscall.Statfs` portability fix.
- **Obligations.** Five locales, WCAG claims and an accessibility statement for a webview-hosted UI
  (screen-reader behaviour in WebKitGTK differs from Chromium), a coverage ratchet for the shell's own
  code, and the lowest-layer test strategy from `docs/development/testing.md` applied to code that is
  mostly glue.

## What was not measured

The spike's method asked for two throwaway prototypes. They were not built:

- WebKitGTK 4.1 development files are not installed on the maintainer's machine
  (`pkg-config webkit2gtk-4.1` fails), so a Tauri or Wails build would first require installing system
  packages. That is a cost of the option, recorded here, not a reason to claim a result.
- Therefore **bundle size, startup time and "what breaks" for a shell are unmeasured.** Backend size and
  the Windows build failure above are measured. Service-worker and Web Push support inside WebKitGTK
  and WebView2, and the current maturity of Wails 3, are unverified assumptions.

Any decision to build must start with those prototypes; they are the gating work of the revisit
conditions below.

## Decision

**Do not build a desktop client now.** Instead:

1. **Document the PWA install path** per platform, including the Firefox gap and Safari "Add to
   Dock", and what the installed PWA gives (standalone window, Web Push, share target) and does not
   (offline writes, tray, keyring).
2. **Document CardDAV/CalDAV as the desktop integration**: GNOME Contacts/Evolution, KDE PIM and
   Thunderbird, using an app password scoped to DAV (ADR 0036) and the circle-filtered address book
   (ADR 0041), stating plainly that notes, activities and relationships stay in the web app.
3. **Record revisit conditions.** Reopen this ADR if any of these becomes true:
   - A concrete group of users asks for a *local-only desktop* mode (the one capability the PWA
     cannot give), supported by issues or discussion, not by a hunch.
   - The maintainer gains a no-cost way to sign and notarise for macOS and Windows, or decides the
     project will only ship Linux.
   - A second maintainer or contributor can own the shell, its CI and its release steps.

If revisited, the least-bad path is **B2, Linux-first**: a Tauri or Wails shell around the existing
`frontend/` and the existing `--embedded-host` backend, shipped as a Flatpak (free, and the
maintainer's own platform), with macOS and Windows deferred until signing is solved. The reasons are
that it reuses the most existing, tested code, adds the only capability the PWA lacks, and avoids the
cross-origin auth redesign that a bundled-frontend-plus-remote-server shell would force. The
prototype gate above must pass first. Native toolkits (C) and Electron (B3) are rejected on cost: a
full rewrite or a large runtime for what is a viewer of an existing web UI.

## Consequences

- No new code, CI, release, security, or i18n obligations. Maintainer time stays on the existing three
  surfaces.
- Firefox desktop users have no installable app and keep using the web app in a tab. Accepted.
- Users who want a local, serverless desktop copy have no answer in this release line.
- Two small docs tasks follow (PWA install guide; desktop CardDAV guide). Nothing else is implied.
- The Windows build break is a latent finding independent of this decision. It does not matter until
  someone ships the backend on Windows; the existing Docker, Linux and Android targets are
  unaffected.
