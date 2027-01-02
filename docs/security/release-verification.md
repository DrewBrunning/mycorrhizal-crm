# Verifying Release Artifacts

Every tagged release (`docker-publish.yml`) publishes three Docker images, a signed Android APK, and
a signed Play AAB. This page is the operator-facing "how do I check this is genuine" guide: exact
commands to verify a downloaded binary/container actually came from this repository's CI,
unmodified. No supply-chain background is assumed.

It documents what's already in place (issues #272, #328) — it introduces no new signing. See
`docs/security/asvs-l2.md` (rows 1.14.2, 10.3.1, 14.2.5) for how this fits the ASVS checklist.
OpenSSF Scorecard's `Signed-Releases` check (issue #355) is satisfied because the release carries
the APK's cosign bundle as an asset (`mycorrhizal-apk.sigstore.json`). That check is purely
filename-based: it scans release assets for signature extensions (`.asc`, `.sig`, `.minisig`,
`.sigstore`, `.sigstore.json`, ...) and ignores everything else — the attestations API, the OCI
registry, and workflow artifacts.

## How a release is cut

`release.yml` (REL-06, `workflow_dispatch`) is the whole release process. Inputs: the version
(e.g. `v0.6.6`, or `v1.0.0-rc.1` for a release candidate); `ref` (`main` for a normal final release,
a `release/vX.Y.Z` maintenance branch for a patch release, or `release/vX.Y.0` for an RC); `dry_run` (run every gate + regenerate the fixture, make no
commit/push/tag — this is how the workflow is exercised without cutting a release, including
against the last shipped version); `ack_asvs_current` (a reason to proceed when the ASVS/MASVS
re-verification row is absent — recorded, not silent); `attest_manual_gates` (**required**: how the
release addresses each human-only gate in `.github/manual-gates.json` — today the real-device
`LocalOnlyModeE2eTest` run — either `<id>`, verified against the ledger's attestation for freshness,
ancestry and unchanged watched paths, or `<id>=skip:<reason>`, a recorded skip; the decisions land in
`release-readiness.json` as `manual_gates`; see
[release-gates.md](../development/release-gates.md#manual-gates-issue-1486), issue #1486); `rerun_gates` / `rerun_from_run` (re-run only
the named — or, with `failed`, only the not-green — composed gates against the same commit and carry
every other gate's recorded success from the prior battery's ledger; see "Re-running a flaked gate"
below, issue #1487). `release-dry-run.yml` dispatches it with
`dry_run: true` against the last shipped version weekly and on demand, so this rehearsal is
actually run by CI rather than only documented (issue #929).

It, in three jobs (ADR 0021, [composition](../adrs/0021-release-validation-composition.md)):

1. **`preflight`** — validates the version string, that no such tag exists (a registered-but-untagged
   version is *resumed*, issue #1142), that the checkout is the true tip of `ref`, and runs
   `go run ./cmd/citecheck` and `go run ./cmd/releasegatecheck`, then enforces the manual-gate
   attestations (`go run ./cmd/manualgatecheck check`, issue #1486) — a missing, stale or
   unverifiable attestation fails here, naming the gate, before any expensive gate runs.
2. **`validate`** — calls the reusable
   [`release-validate.yml`](https://github.com/DrewBrunning/mycorrhizal-crm/blob/main/.github/workflows/release-validate.yml),
   which **composes every gate** — the `release_gate: true` per-PR checks and the release-tier suites —
   as the same workflow files the per-PR/`push: main`/schedule paths run, with real `needs:`
   dependencies. There is no polling. It also enforces the ASVS/MASVS re-verification row (issue #608)
   and the per-release adversarial delta (issue #953) for a final release, each with a recorded
   `ack_*` dispatch escape.
3. **`release`** — regenerates and commits the schema fixture (final only; an RC skips it, see below),
   runs the schemafixture/genschema/releaselist test gates, and pushes the tag with a GitHub App
   token. `dry_run: true` runs all of the above except the commit/push/tag.

`create-release` in `docker-publish.yml` then owns the GitHub Release and **every asset on it** —
including `release-metadata.json` (ADR 0021, issue #1163), which is regenerated from the tagged tree
there. No workflow waits for a Release another workflow creates.

The tag push triggers `docker-publish.yml`, which builds and signs everything listed below and
creates the GitHub Release. That hand-off works only because the push uses a **GitHub App token**
(repo variable `RELEASE_APP_ID` + secret `RELEASE_APP_PRIVATE_KEY`, App on `main`'s
branch-protection bypass list) — a tag pushed with the default `GITHUB_TOKEN` cannot trigger
another workflow. The App token is scoped to `contents: write` and is used by this one
`workflow_dispatch`-only workflow; there is no PR-triggered path to it.

Because the tag points at a real commit on the selected release ref (the one carrying the dump),
the `schema-fixture-gate` in `docker-publish.yml` passes and source↔release correspondence (below)
is exact — there is no post-review "move the tag" step.

**Re-running a flaked gate (issue #1487).** A red release battery used to mean re-dispatching all of
it. Every `validate` run now records a per-gate **ledger** (`release-gate-ledger.json`, in the
`release-gate-results` artifact, kept 5 days): one `{sha, release_tag, gate, conclusion, run_id}` row
per composed gate. Re-dispatch `release.yml` with `rerun_gates=<id,id>` (gate ids are the job ids in
`release-validate.yml`, e.g. `e2e-tests,zap-dast`) or `rerun_gates=failed`, and `preflight` plans the
rerun with `go run ./cmd/releaseplan rerun`: only a **recorded `success` for exactly this commit and
this version** is carried forward; a gate with no such row is re-run even if not named, an unknown
gate id or a request with nothing left to run fails in `preflight`, and a ledger for a different commit
(for example after a fix landed on `main`) carries nothing, so the whole battery re-runs. Carried
gates are re-recorded as `success` with `carried_from_run` pointing at the run that earned them, and
`release-readiness.json` records `gate_rerun` and the full `gate_ledger`. The build-once candidate
image is always rebuilt (cache-warm), so image-running gates that do re-run test the digest the
readiness record names.

**The workflow is re-entrant before the tag exists (issue #1142).** If a run fails after the
schema fixture is committed but before the tag is pushed — the common case being a composed gate that
fails — fix the cause on `main` and re-dispatch `release.yml` with the same version. `preflight`
consults the durable **release-readiness artifact** the previous attempt uploaded (issue #1164) and,
when one exists with no tag, *resumes* instead of refusing; the release commit becomes the checked-out
tip of `main` (so the fix is in the release) and the full composed battery re-runs before the tag. If
the artifact has aged out (90-day retention), the permanent git registration is the backstop, and the
two are cross-checked fail-closed: an artifact that records the fixture as registered while
`SupportedReleases` disagrees refuses the cut. Once a tag exists, `release.yml` still refuses it (a
released tag is never moved): if `docker-publish.yml` fails after the tag is pushed, re-run it from
its own **Run workflow** button with the `tag` input.

### Release candidates and promotion (RC-02)

An `-rc.N` version is a **release candidate** (full policy:
[`docs/release-candidate-process.md`](../release-candidate-process.md)). `release.yml` composes the
same gate battery for it, but skips the schema-fixture registration (registered at promotion, not
per-RC) and the ASVS §10-row gate (a final-release obligation). `docker-publish.yml` marks the RC's
GitHub Release a **pre-release** and never `make_latest`, keeping it off the in-app update check
(`/releases/latest` excludes pre-releases) and Obtainium.

**Promotion** (`promote-rc.yml`, `workflow_dispatch`, input `rc_tag`) ships the *tested* artifact,
not a rebuild: it re-tags the RC's container images **by digest**, copies every Release asset
byte-for-byte (verified against the RC's `SHA256SUMS`), registers the final schema fixture against
the RC's tree, merges `release/vX.Y.0` back into `main`, and pushes the final `vX.Y.Z` tag with
`GITHUB_TOKEN` so `docker-publish.yml` does **not** run. `promotion-metadata.json` on the final
Release records `digest_rc == digest_final` for every image — the check that promotion copied
rather than rebuilt (`promote-rc.yml` fails if any digest differs). A promoted image therefore
carries the RC pipeline's original `cosign` signature and GH build-provenance attestation (both
digest-scoped, still valid) **plus** an additional `cosign` signature with the `promote-rc.yml`
identity.

**One pinning exception.** Every other Action in `.github/workflows/` is pinned to a commit SHA.
The `apk-provenance` job's `slsa-framework/slsa-github-generator/.github/workflows/generator_generic_slsa3.yml@v2.1.0`
is referenced by **semver tag** because the trusted-builder model requires the reusable workflow
resolve its own ref to establish the builder identity — a commit pin is unsupported and breaks
the provenance this job produces. This is a permanent, accepted exception:
`zizmor`'s `unpinned-uses` finding is suppressed inline with `# zizmor: ignore[unpinned-uses]`,
and OSSF Scorecard's Pinned-Dependencies check (which has no suppression mechanism) flags it at
sub-score 9 by design — the reasoning is recorded in
[`docs/dependency-upgrade-policy.md`](../dependency-upgrade-policy.md). Generator version bumps
are a deliberate, reviewed tag change.

## What's attached to a release, and what it proves

| Artifact | Signal | Proves | Expires? |
|---|---|---|---|
| Docker images (all-in-one, `-backend`, `-frontend`) | cosign keyless signature (pushed to the registry alongside the image) | The image was signed by this repo's `docker-publish.yml` via GitHub's OIDC identity | No — lives in the registry as long as the image does |
| Docker images | SLSA build provenance, two forms: GitHub-native attestation + buildkit in-toto attestation | Which commit/workflow run produced this exact digest | No — GitHub attestation is permanent; buildkit provenance lives in the registry |
| Docker images | SBOM (SPDX, buildkit-embedded referrer) | Full dependency list for the exact image you pulled | No — lives in the registry |
| Docker images | Standalone signed SBOM (SPDX + CycloneDX, cosign-signed) | Same dependency list, as a portable file + signature | **Yes — 30-day GitHub Actions artifact retention** |
| Android release APK | Keystore signature (`SIGNING_*` secrets) | The APK is installable and matches every other release signed with the same key (Android's own trust mechanism) | No |
| Android release APK | GitHub-native SLSA build provenance | Which commit/workflow run built this exact APK; shows a "Verified" badge on the Release page | No — permanent |
| Android release APK | cosign keyless co-signature (additive, does not replace keystore signing) | Independent Sigstore-backed verifier on top of the GitHub attestation; what Scorecard's `Signed-Releases` check counts for the 8/10 tier | No — attached to the Release as `mycorrhizal-apk.sigstore.json` (a copy is also kept as a 30-day workflow artifact) |
| Android release APK | SLSA build provenance from the `slsa-github-generator` reusable workflow (`apk-provenance` job) | A verifiable in-toto SLSA statement over the APK's sha256, signed keyless; what Scorecard's `Signed-Releases` check counts for the **10/10** tier | No — attached to the Release as `mycorrhizal-apk.intoto.jsonl` |
| Android Play AAB | Upload-key JAR signature (`SIGNING_*` secrets) | The AAB was signed by this project's Play upload key; Play re-signs the delivered APK with its app signing key | No — attached to the Release as `app-play-release.aab` |
| Android Play AAB | GitHub-native SLSA build provenance | Which commit/workflow run built this exact AAB; shows a "Verified" badge on the Release page | No — permanent |
| All release assets | `SHA256SUMS` — a plain `sha256sum` manifest over every asset on the Release, generated last by `verify-release-assets` | One file to check the integrity of everything you downloaded from the Release | No — attached to the Release as `SHA256SUMS` |
| The release run itself | `release-metadata.json` — version, versionCode, migration version, source revision, dry-run/resumed flags, gate results, and the residual-risk statement (open accept items, dependency-exception expiry, ASVS/MASVS exception counts) | Which commit `release.yml` cut the release from, which gates it verified, and what was accepted on the way (issue #953); `version_code` is the same value stamped into the APK/AAB | No — attached to the Release (also a 90-day workflow artifact) |
| The candidate decision | `release-readiness.json` — version, source commit/ref, migration version, per-gate results, `gate_ledger` (the per-gate `{sha, gate, conclusion, run_id}` record the tag-time battery reuses, issue #1487), `validated_candidate` (the digest of the one candidate image the pre-tag battery's image-running gates tested, issue #1484), `fixture_registered`, the two ASVS/adversarial acknowledgement reasons, and the residual-risk statement (issue #1164) | What `release.yml`'s composed `validate` battery recorded before it tagged; the durable state a re-dispatch resumes from. `docker-publish.yml` adds `tag_time_battery` when it attaches it: whether the tag-time battery was reused from this record or re-run in full, and why | No — attached to the Release by `docker-publish.yml` (also a 90-day workflow artifact) |

The one "expires" row is a workflow *run* artifact (`actions/upload-artifact`), not a GitHub
Release asset — it is only downloadable from the specific `docker-publish.yml` run's Actions
page, and only for 30 days after that run. For a release older than that, skip that check and
rely on the permanent ones (cosign image signature, both provenance forms, the APK's cosign
bundle on the Release, source↔release correspondence below) — they cover the same ground.

## Prerequisites

Install two CLIs:

```sh
# cosign — signature and SBOM verification. **v3 or newer**: the release
# pipeline signs images with cosign v3 (sigstore-go / OCI 1.1 referrers), and
# cosign v2 does not discover those signatures — `cosign verify` reports
# "no signatures found" against a correctly-signed release (issue #1160).
brew install cosign            # macOS
# or: go install github.com/sigstore/cosign/v3/cmd/cosign@latest
# or download a release binary: https://github.com/sigstore/cosign/releases

# GitHub CLI — attestation verification
brew install gh                # macOS
# or: https://github.com/cli/cli#installation
```

`gh attestation verify` works unauthenticated against this public repo, but `gh auth login` first
avoids GitHub's unauthenticated API rate limit if you're verifying more than a couple of times in
a row.

## Verifying a Docker image

Replace `<TAG>` with the release you're deploying, e.g. `0.6.1`. The published
image tag drops the leading `v` from the git tag (`v0.6.1` → `0.6.1`), so
`docker pull …:v0.6.1` would 404.

**1. Pull the image and pin the digest** (a tag is mutable; the digest is what's actually signed):

```sh
docker pull ghcr.io/drewbrunning/mycorrhizal-crm:<TAG>
DIGEST=$(docker inspect --format='{{index .RepoDigests 0}}' ghcr.io/drewbrunning/mycorrhizal-crm:<TAG>)
echo "$DIGEST"   # ghcr.io/drewbrunning/mycorrhizal-crm@sha256:...
```

(For the split images, use `ghcr.io/drewbrunning/mycorrhizal-crm-backend:<TAG>` or
`...-frontend:<TAG>` instead.)

To make the deployed compose stack run exactly the image you verified, set
`IMAGE_TAG=<TAG>` in `.env`, or pin the digest with
`IMAGE_TAG=<TAG>@sha256:...` and run `docker compose pull && docker compose up -d`.

**2. Verify the cosign signature:**

```sh
cosign verify "$DIGEST" \
  --certificate-identity-regexp '^https://github\.com/DrewBrunning/mycorrhizal-crm/\.github/workflows/(docker-publish|promote-rc)\.yml@refs/tags/v' \
  --certificate-oidc-issuer https://token.actions.githubusercontent.com
```

A successful verification prints the signed payload and exits `0`. A tampered or unsigned image
fails with `Error: no matching signatures`.

The `--certificate-identity-regexp` pins the signature to **a release workflow on a tag ref**
(#513): only `docker-publish.yml` (a normal release) or `promote-rc.yml` (a promoted RC), running
on a `refs/tags/v*` ref, can produce a Sigstore certificate whose identity matches. An identity
mismatch means the signature was produced by some other workflow — treat it as a red flag, not a
version-skew nuisance. (Releases signed
before this pin landed carry the older repo-wide identity; for those, loosen the regexp to
`https://github\.com/DrewBrunning/mycorrhizal-crm/` and check the run manually.)

**3. Verify SLSA build provenance** (GitHub-native attestation — shows which commit and workflow
run produced this digest):

```sh
gh attestation verify "oci://$DIGEST" -R DrewBrunning/mycorrhizal-crm
```

**4. Inspect the buildkit-embedded provenance and SBOM directly** (a second, independent source
for the same facts, stored as OCI referrers in the registry rather than GitHub's attestation
store):

```sh
docker buildx imagetools inspect ghcr.io/drewbrunning/mycorrhizal-crm:<TAG> --format '{{ json .Provenance }}'
docker buildx imagetools inspect ghcr.io/drewbrunning/mycorrhizal-crm:<TAG> --format '{{ json .SBOM }}'
```

The provenance JSON's `predicate.invocation` / `predicate.materials` fields name the exact source
commit — cross-check it against the tag as described below.

## Verifying the Android release APK

Download `app-obtainium-release.apk` from the release's GitHub Release page
(`https://github.com/DrewBrunning/mycorrhizal-crm/releases/tag/<TAG>`).

**1. SLSA build provenance** (works for every release, indefinitely):

```sh
gh attestation verify app-obtainium-release.apk -R DrewBrunning/mycorrhizal-crm
```

The Release page itself also shows a "Verified" badge next to the asset when this attestation is
present.

**2. cosign co-signature** (additional Sigstore-backed signal): download
`mycorrhizal-apk.sigstore.json` from the release's GitHub Release page (attached as a release
asset; a copy is also kept as a 30-day `apk-cosign-signature` workflow artifact on the
`docker-publish.yml` run). It is cosign v3's standardized bundle — cert, signature, and
transparency log entry in one file — then:

```sh
cosign verify-blob \
  --bundle mycorrhizal-apk.sigstore.json \
  --certificate-identity-regexp '^https://github\.com/DrewBrunning/mycorrhizal-crm/\.github/workflows/(docker-publish|promote-rc)\.yml@refs/tags/v' \
  --certificate-oidc-issuer https://token.actions.githubusercontent.com \
  app-obtainium-release.apk
```

**3. SLSA in-toto provenance** (`mycorrhizal-apk.intoto.jsonl`, attached to the Release): a real
SLSA statement produced by the `slsa-framework/slsa-github-generator` reusable workflow, not a
renamed attestation. Verify the APK against it with [`slsa-verifier`](https://github.com/slsa-framework/slsa-verifier):

```sh
slsa-verifier verify-artifact app-obtainium-release.apk \
  --provenance-path mycorrhizal-apk.intoto.jsonl \
  --source-uri github.com/DrewBrunning/mycorrhizal-crm
```

**4. Installability** — the keystore signature that actually lets Android install/upgrade the
APK is separate from all of the above and is checked automatically by the OS (or by `apksigner
verify app-obtainium-release.apk` if you want to confirm it yourself); it's what proves this release was
built with the same signing key as every prior release, so an update can't be substituted by
someone without that key.

## Verifying the Play AAB

`app-play-release.aab` is the Play Console upload artifact, not a directly installable APK. It is
built and signed in the same release job as the APK, with the same `-PMYCORRHIZAL_VERSION_*` values,
so its versionCode matches the release. It is signed with the project **upload key** (the `SIGNING_*`
keystore); Play App Signing re-signs the delivered APK with Google's app signing key, so this
signature proves upload authenticity, not the certificate a Play-installed APK carries.

**1. GitHub-native build provenance** (works for every release, indefinitely):

```sh
gh attestation verify app-play-release.aab -R DrewBrunning/mycorrhizal-crm
```

**2. JAR signature** — an AAB is a JAR, so `jarsigner`, not `apksigner`:

```sh
jarsigner -verify app-play-release.aab
```

The output must contain `jar verified.`. (A bare `jarsigner -verify` also exits 0 for an unsigned
bundle, so do not rely on the exit code alone.)

**3. Integrity manifest** — `SHA256SUMS` covers the AAB like every other release asset:

```sh
sha256sum --check --ignore-missing SHA256SUMS
```

## Android distribution channels and signing keys

The GitHub Release carries **two** Android artifacts: the `obtainium` APK (the gold-standard
self-hosted build, directly installable) and the `play` AAB (the Play Console upload, not directly
installable). The same source tree also builds the `foss` variant for F-Droid (ADR 0022), and
**each channel signs with a different key**:

| Channel | Artifact | Who signs it | Update path |
|---|---|---|---|
| GitHub Releases / [Obtainium](https://obtainium.imranr.dev/) | `app-obtainium-release.apk` | the project's release keystore (the `SIGNING_*` secrets) | Obtainium, in place |
| [F-Droid](https://f-droid.org/) | the `foss` APK, built on F-Droid's own build server | F-Droid's key | the official F-Droid client |
| Google Play | `app-play-release.aab` (from `:app:bundlePlayRelease`) | the project upload key, then **Google Play App Signing** | the Play client |

Android refuses to update an installed app with an artifact signed by a different key, so **switching
channels requires an uninstall/reinstall** — all three variants deliberately keep `applicationId =
com.mycorrhizal.crm`. This is covered for users on the [Android app page](../android-app.md).

The Play AAB is built by the same `build-android-apk` release job (issue #1206), with the same
release version and `SIGNING_*` upload key as the APK, and is attached to the GitHub Release as
`app-play-release.aab` with a GitHub-native build provenance attestation. `android-aab-build.yml`
(manual dispatch) still exists for an arbitrary ref or a pre-release Play upload; it deliberately
stamps a tester version below a real release. Because Play App Signing re-signs the published APK
with Google's own app-signing key, the upload key's fingerprint is *not* the one a user's install
carries — verify Play installs through the Play client, not against
`ANDROID_SIGNING_CERT_SHA256`.

### Signing-certificate fingerprints (native passkeys)

The server publishes these in `/.well-known/assetlinks.json` (ADR
[0034](../adrs/0034-android-passkeys.md)); the one reviewed list is `channels` in
[`backend/androidpasskey/androidpasskey.go`](../../backend/androidpasskey/androidpasskey.go). A
channel missing from it cannot use native passkeys. The procedure for adding, rotating or
verifying an entry is the [passkey fingerprint runbook](../development/android-passkey-fingerprints.md).

| Channel | SHA-256 of the signing certificate | Read from | Verified |
|---|---|---|---|
| `obtainium` | `24:CF:16:6F:59:36:A6:AD:05:B4:4B:6B:56:9D:71:17:7A:03:8D:4A:06:0F:A4:85:E1:50:2E:73:29:EF:06:5E` | `apksigner verify --print-certs` on the `v1.2.0` `app-obtainium-release.apk`, cross-checked with `keytool -list -v` on the release keystore | 2026-09-29 (issue #1334) |
| `play` | pending (issue #1201) | the **App signing key certificate** in Play Console | — |
| `foss` | pending (issue #1199) | the signer of the APK published on f-droid.org | — |

**Play has two different certificates; register only one.** The *upload key* (the project's
`SIGNING_*` keystore, which signs the AAB sent to Play) is **not** what a user's installed APK
carries. Play re-signs with the *app signing key*, and that is the fingerprint that goes in the
registry. Record both here once known, clearly labelled, so the two are never confused.

To re-derive the `obtainium` value from any release:

```sh
apksigner verify --print-certs app-obtainium-release.apk | grep 'Signer #1 certificate SHA-256'
```

(`apksigner` prints lowercase hex without colons; the registry parser accepts either form.)

## Verifying the SHA256SUMS manifest

Every Release carries a `SHA256SUMS` file listing the sha256 of every other asset. After
downloading the assets you want plus `SHA256SUMS` into one directory:

```sh
sha256sum --check --ignore-missing SHA256SUMS
```

`SHA256SUMS` is not itself signed; it is a convenience over the per-artifact signatures above,
which are the real integrity roots. Cross-check at least one asset's line against its cosign /
SLSA verification, then trust the manifest for the rest.

## Verifying source↔release correspondence

The three checks above establish "this artifact was produced by this repo's CI." A separate,
useful question is "which commit, exactly" — and whether the thing you're *running* matches the
tag you think you deployed.

Every image is stamped at build time with the commit it was built from
(`backend/buildinfo/buildinfo.go`), exposed on the running instance:

```sh
curl -s https://your-instance.example.com/health | jq '{version, commit, build_date}'
```

Compare the `commit` field (a 12-character prefix) against the tag's actual commit on GitHub:

```sh
git ls-remote https://github.com/DrewBrunning/mycorrhizal-crm.git refs/tags/<TAG>
```

(Release tags are lightweight and point directly at a commit on `main` — the one `release.yml`
pushed, carrying that release's schema dump. `refs/tags/<TAG>^{}` still works and resolves to the
same commit.) The two should share the same prefix. This same commit also appears in the
provenance JSON pulled in step 4 above, so all three — the running binary, the git tag, and the
signed provenance — should agree.

## Verifying a standalone SBOM

Both the per-release SBOMs (`docker-publish.yml`, one per image) and the continuous main-branch
SBOM (`syft-sbom.yml`, one per merge to `main`) are uploaded as cosign-signed workflow artifacts —
**30-day retention**, unlike the APK cosign bundle above, which is attached to the Release
permanently. From the relevant workflow run's Actions page, download the SBOM artifact bundle
(`sbom-signatures[-backend|-frontend]` for a release, `sbom-signatures` for a main-branch SBOM)
and verify:

```sh
cosign verify-blob \
  --bundle sbom.spdx.json.sigstore.json \
  --certificate-identity-regexp '^https://github\.com/DrewBrunning/mycorrhizal-crm/\.github/workflows/(docker-publish|syft-sbom)\.yml@refs/' \
  --certificate-oidc-issuer https://token.actions.githubusercontent.com \
  sbom.spdx.json
```

Past the 30-day window, use the registry-embedded SBOM instead (step 4 under "Verifying a Docker
image" above) — it's the same document, just without a portable standalone signature.

## Reproducibility

The checks above prove an artifact came from this repo's CI. A related question — *can I rebuild
the source and get the same bytes?* — has its own page:
[Reproducible builds](reproducible-builds.md) (REL-04, issue #448). In short: the Go server
binary is byte-reproducible. `.github/workflows/reproducibility.yml`'s `go-binary` job proves
this is path-independent (double-built from two different paths on the same runner) — gated
on every PR touching the backend/build inputs (`backend/**`, the Dockerfiles, `docker/**`; it is
path-filtered, not every PR). A separate `go-binary-independent-rebuild` job goes further with a
true independent rebuild across three different runners, substantiating the end-to-end claim, but
only weekly (and on manual dispatch) — see issue #947. The `linux/amd64` image's config + layer digests are
double-build-compared every run (not yet a hard gate); the multi-arch manifest digest and the
signed Android APK are not bit-reproducible by design, and provenance is the mitigation. That
page carries the exact rebuild-and-compare commands and the full per-artifact table.
