---
title: Getting Started
nav_order: 2
has_children: true
---

# Getting Started

## Installation

These steps are for a server. If you only want to use Mycorrhizal CRM on your own computer, see
[Run it on your own computer](run-locally.html).

### System requirements

Mycorrhizal CRM runs on Linux (`x86_64` or `arm64`) under Docker (Engine
`>= 23.0` with Compose V2). Browsers: a current Chrome/Edge/Firefox, or
Safari/iOS `16.4+`. The Android app requires Android 8.0+ (`minSdk 26`) and a
server at or above the client-compatibility floor ([the Android app](android-app.html)
covers the install channels). The
database directory **must be on local disk** — never a network filesystem.
See [Supported versions](supported-versions.html) for the full statement,
including what "supported" means and what happens on an unsupported version.

### Docker compose

Mycorrhizal CRM ships as a single all-in-one image that bundles the frontend and backend into one container. The default compose file pulls the published, signed image from GHCR, so a fresh install needs only the compose file and the env template — no checkout or build.

Download the [sample docker compose file](https://github.com/DrewBrunning/mycorrhizal-crm/blob/main/docker-compose.yml) as well as [sample env file](https://github.com/DrewBrunning/mycorrhizal-crm/blob/main/.env.example) and rename the env file to `.env`.

After adjusting the environment variables as needed you can run:

```sh
docker compose up -d
```

To upgrade later, run `docker compose pull` first and then `docker compose up -d`. To build the checked-out tree from source instead, clone the repository and use the source-build override:

```sh
docker compose -f docker-compose.yml -f docker-compose.build.yml up -d --build
```

These steps are exercised on every infra change (and nightly) by the
`deploy-smoke` CI job, which starts from the same empty-state `.env` but uses the
source-build override so it tests the checked-out tree. It then runs a full
register → create contact → attach → search → export workflow against the fresh
instance (issue #450). The published-image path is exercised against the release
candidate and post-publish digests.

### Environment variables

| Variable | Description |
|---|---|
| `JWT_SECRET_KEY` | Random string used for JWT signing (minimum 32 bytes; the server refuses to start with a placeholder or weak secret — generate with `openssl rand -base64 32`) |
| `FRONTEND_URL` | Used for CORS headers and as the passkey (WebAuthn) relying party: passkeys need an exact origin, are refused when this is `*`, and changing the hostname later invalidates enrolled passkeys (see [Deployment](deployment.html#moving-to-a-new-hostname-passkeys)). Wildcard (`*`) is allowed but not recommended for production use |
| `RESEND_API_KEY` | API key for [Resend](https://resend.com), used to send e-mail notifications. The generous free tier is more than enough for any personal setup |
| `RESEND_FROM_EMAIL` | Sender e-mail address for Resend, needs to be configured in Resend |
| `SMTP_HOST` | SMTP server hostname, used to send e-mail notifications via your own mail server (alternative or in addition to Resend) |
| `SMTP_PORT` | SMTP server port (default `587`; use `465` with `SMTP_USE_TLS=true`) |
| `SMTP_USERNAME` | SMTP auth username (leave empty for unauthenticated relays) |
| `SMTP_PASSWORD` | SMTP auth password |
| `SMTP_FROM_EMAIL` | Sender e-mail address for SMTP |
| `SMTP_USE_TLS` | Set to `true` for implicit TLS (port 465); otherwise STARTTLS is used |
| `CARDDAV_ENABLED` | When set to `true` the application acts as a CardDAV server which allows contacts to be synced with your phone |
| `SHARE_DIRECTORY_MODE` | `all` (default) lists every other account when choosing a share recipient; `search` returns only username-prefix matches for a query of at least 3 characters (max 10), so users cannot enumerate each other. `search` becomes the default in v2.0.0. **Recommended for multi-user instances** |
| `DISABLE_REGISTRATION` | When set to `true`, new user registration is disabled (existing users can still log in). Default is `false`. **Recommended for any multi-user instance** — see [Supported versions → The deployment shape](supported-versions.html#the-deployment-shape) |
| `DATA_PATH` | Host directory where the database file should be stored |
| `PHOTOS_PATH` | Host directory where the contact photos should be stored |
| `ATTACHMENTS_PATH` | Host directory where contact attachments should be stored |
| `IMAGES_PATH` | Host directory where gallery images and thumbnails should be stored |
| `IMAGE_TAG` | Published image tag to run (default `latest`). Pin a release such as `1.5.0`, or `1.5.0@sha256:<digest>` for an exact image, for reproducible upgrades |
| `JWT_EXPIRY_HOURS` | Token expiry, i.e. after how many hours you will need to sign into the application again. Default is 96 hours (4 days) |
| `OIDC_PROVIDER_URL` | Issuer URL of your OIDC provider (i.e. endpoint URI for your provider). Required to enable SSO |
| `OIDC_PROVIDER_NAME` | Optional display name for the SSO button (e.g. `Pocket ID`, `Keycloak`). Trimmed and limited to 80 characters; blank falls back to the provider host. Display-only — never affects discovery, login, or validation. Default is empty |
| `OIDC_CLIENT_ID` | OAuth2 client ID registered with your OIDC provider |
| `OIDC_CLIENT_SECRET` | OAuth2 client secret registered with your OIDC provider |
| `OIDC_AUTO_PROVISION` | When `true`, a new account is automatically created on first SSO login. Default is `false` |
| `OIDC_TRUST_PROVIDER_MFA` | When `true`, a sign-in through your provider counts as the second factor for accounts already linked to it, so they skip the local authenticator or passkey step. Default is `false`: since v1.9.0 such accounts must pass their own second factor unless the provider reports multi-factor sign-in (`amr`). Email linking onto an account with a second factor is refused either way |
| `OIDC_TRUST_EMAIL` | When `true`, skips the `email_verified`  requirement when linking an OIDC identity to an existing account by email. Safe to enable for self-hosted providers (e.g. Authentik) where you control all user accounts. Default is `false` |
| `OIDC_SCOPES` | Comma-separated list of OAuth2/OIDC scopes to request. Default is `openid,email,profile` |
| `REMINDER_TIME` | Time of day at which reminder notifications are sent, in `HH:MM` format (24-hour). Default is `06:00`. **Server-wide, not per user** — every user on the deployment shares this one clock. See [Temporal semantics (ADR 0015)](adrs/0015-temporal-semantics.md) for the DST and timezone rules |
| `REMINDER_TIMEZONE` | Timezone used for scheduling reminder emails. Must be a valid [IANA timezone name](https://en.wikipedia.org/wiki/List_of_tz_database_time_zones) (e.g. `Europe/Berlin`). Default is `UTC`. Applied to every user (one clock per deployment); a multi-timezone deployment should expect all users on this zone |

SSO is disabled unless all three of `OIDC_PROVIDER_URL`, `OIDC_CLIENT_ID`, and `OIDC_CLIENT_SECRET` are set.

Other variables are found in the [sample env file](https://github.com/DrewBrunning/mycorrhizal-crm/blob/main/.env.example).

The backend process runs as a non-root user (default UID/GID 1001), and a startup script chowns the
data, photo, attachment and gallery-image directories to that user. Run `id` on your host to find
your UID and GID and set them as `PUID`/`PGID` in your `.env` file if you prefer folders to be owned
by your host user (optional).

## Post-Installation Setup

When running Mycorrhizal CRM you can access the application under the specified port (default is `7300`). 
To get started you need to register a user. The first user will automatically receive administrator rights and therefore be able to access the admin panel in the settings menu.

If you plan to host other people on this instance, read [Supported versions → The deployment shape](supported-versions.html#the-deployment-shape) first: it states the cross-user isolation guarantee, what an admin can and cannot see, and why a multi-user instance should run with `DISABLE_REGISTRATION=true`.

### Android app

The Android client ships through GitHub Releases (updated by Obtainium), F-Droid, and — in progress —
Google Play. See [the Android app page](android-app.html) for the channels, which key signs each one,
and the uninstall/reinstall constraint when switching between them.

## Backup

Make regular backups of your data: the SQLite database **and** the photo, attachment and
gallery-image directories (they live outside the database file). See
[Deployment → Backups](deployment.html#backups) for the tested online and offline procedures — in
particular, do not copy the `.db` file while the server is running, since the database uses WAL
mode.

`make backup` signs each snapshot (a detached `.manifest.json`, issue #943) using a key derived from
your at-rest master key, so it must run with the same `DATA_ENCRYPTION_KEY` (or `JWT_SECRET_KEY`) the
server uses; `make backup-verify` checks that signature before a restore. Keep the manifest next to
the snapshot.
