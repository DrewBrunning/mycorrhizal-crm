# Google Play submission runbook (issue #1201)

Google Play requires a signed **Android App Bundle (AAB)** for new apps and re-signs the delivered
APK with **Play App Signing**. The `play` flavor is built for this channel; the `obtainium` and
`foss` flavors are not submitted to Play. The *why* behind the three variants is ADR
[0022](../adrs/0022-distribution-variants.md).

## The Play variant

The `play` flavor omits the call/SMS capture feature (issue #1200) and the unused location
permissions that MapLibre's manifest declares (issue #1201). CI asserts both removals in
`android-tests.yml`. It keeps the FCM code path (the Play/Obtainium split), but F-Droid's `foss`
build is the only one that must be Firebase-free.

## Account and app record

1. Create the Play Console account, pay the one-time **$25** fee, complete identity verification,
   and enable 2FA on the Google account. Use a long-lived account/email: the developer name and
   contact email become public.
2. Pick **personal vs organization** deliberately:
   - A **personal** account created after 13 Nov 2023 must run a closed test with at least **12
     testers opted in continuously for 14 days** before applying for production access.
   - An **organization** account is generally exempt from that rule but needs a legal entity and
     usually a D-U-N-S number, which takes time.
3. Create the app with package **`com.mycorrhizal.crm`** — the package cannot be changed later.

## App signing

Enroll in **Play App Signing**. The recommended shape:

- Let Google generate the **app signing key**.
- Use the project's existing release keystore (the `SIGNING_*` secrets) as the **upload key**.

This keeps the key that signs GitHub/Obtainium releases separate from the key that signs Play
installs, and lets Google reset a lost upload key. The trade-off is that Play installs carry a
different certificate from Obtainium/F-Droid, so channel switching still requires
uninstall/reinstall, and the Play fingerprint must be registered for passkeys separately.

If the project key is uploaded as the app signing key instead, all channels share one fingerprint,
but Google then holds the key used for GitHub releases. Do not make that trade without a deliberate
decision.

## Build and upload

`docker-publish.yml` builds `:app:bundlePlayRelease` on every tagged release with the real
`-PMYCORRHIZAL_VERSION_*` values, verifies it with `jarsigner`, asserts the embedded
`libmycorrhizal.so`, attaches `app-play-release.aab` to the GitHub Release, and records build
provenance (issue #1206). Because it runs in the same job as the APK, the Play versionCode cannot
drift from the GitHub release.

For an arbitrary branch/tag/commit, the manual `android-aab-build.yml` workflow still builds a
signed AAB with a **tester** version below a real release. Use it for an early internal-testing
upload, not for production.

Upload the AAB to **Internal testing** first, install through the Play client, and confirm the app
launches, connects to a test server, and asks for no restricted/unused permissions.

## App content

- **Privacy policy:** a public URL, no login. The docs page
  `https://drewbrunning.github.io/mycorrhizal-crm/privacy.html` covers the app and the self-hosted
  server.
- **App access:** Play reviewers must be able to use the app. Deploy a public-HTTPS demo instance
  with the seeded `demo` profile (`docs/development/pentest-environment.md`), set
  `DISABLE_REGISTRATION=true` and `DEMO_MODE=true`, and create a dedicated reviewer account with no
  2FA. Put the server URL, username, and password in Play Console. Do not expose the default
  pen-test credentials.
- **Ads:** no.
- **Content rating:** complete the questionnaire; the app is not child-directed. Disclose the
  user-to-user sharing features if asked.
- **Target audience:** 13+ is reasonable; do not opt into Designed for Families.
- **Data safety:** the app transmits contacts/personal information/photos/files to the server the
  user configures, over HTTPS (the release network config forbids cleartext). The developer never
  receives it. Declare the data types the app handles, not shared with third parties, encrypted in
  transit, deletion available. FCM is inactive in the CI-built AAB without a
  `google-services.json`; revisit this if a Firebase-configured build is ever shipped.
- **Permissions:** `READ_CONTACTS` is used for user-initiated import and link resolution. The play
  flavor omits SMS/call-log and location permissions. There is no foreground service in the Play
  build.
- **Data deletion:** the app supports in-app account deletion on the user's server; point to the
  privacy page and explain that the developer holds no account data.

## Store listing

Reuse `fastlane/metadata/android/en-US/` for the title, short description, icon, feature graphic,
and full description. `full_description.txt` is deliberately channel-neutral: it names the feature
the Play build omits (call/SMS logging) and the Firebase/GMS-free F-Droid build, so one source is
accurate for every listing. Update it if a channel's feature set changes.

Play requires at least two phone screenshots (16:9 or 9:16, 320–3840 px). Capture them from the demo
on a real device or emulator into
`fastlane/metadata/android/en-US/images/phoneScreenshots/`. The directory currently contains only a
`.gitkeep`.

## Testing and rollout

1. **Internal testing:** upload the AAB, add trusted testers, install through the Play client.
2. **Closed testing:** complete app setup, then run the 12-tester/14-day closed test (personal
   accounts). Testers must be opted in continuously; opting out resets the clock.
3. **Production access:** apply from the Dashboard, summarizing feedback and changes.
4. **Production:** start with a staged rollout (for example 20%), watch Android vitals, then
   increase.

The pre-launch report runs automatically on the testing tracks; review it before promotion.

## After Play ships

Copy the **App signing key certificate SHA-256** from Play Console → Test and release → App
integrity → App signing (not the upload key) and register it for native passkeys:

- `backend/androidpasskey/androidpasskey.go` (`channels`)
- `docs/security/release-verification.md`
- the fixtures named in `docs/development/android-passkey-fingerprints.md`

Ship a **server** release; the fingerprint is served by the backend, so no app release is needed for
it to start working. Verify on a Play-installed build against a public-HTTPS instance with
`WEBAUTHN_ANDROID_ENABLED=true`: `assetlinks.json` headers, Google's Digital Asset Links API, then
enroll and sign in with a passkey.

## Channel switching

Play, GitHub/Obtainium, and F-Droid each sign with a different key. Android refuses to update across
keys, so switching channels requires uninstall/reinstall. This is documented for users on the
[Android app page](../android-app.md) and is not a bug.

## References

- ADR [0022](../adrs/0022-distribution-variants.md) — distribution variants and signing
- [F-Droid submission runbook](fdroid.md) — the sibling channel
- [Release verification](../security/release-verification.md) — what the Release carries and how to
  verify it
- [Passkey fingerprint runbook](android-passkey-fingerprints.md)
- Issue #1201 (Play submission), #1206 (AAB release wiring), #1334 (fingerprints)
