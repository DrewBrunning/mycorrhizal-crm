# Building a third-party client (iOS and other native apps)

This project does not ship a native iOS app. Apple's background-execution, push and
distribution limits do not fit a self-hosted, no-infrastructure project. The backend is meant to be
complete enough that someone else can build a fully supported iOS (or any native) client **without
server changes**. This guide records what a client implementer needs and where the server draws its
lines. Origin: issue #3840 (from #3310).

The contract is [`backend/openapi.yaml`](../../backend/openapi.yaml) (drift-tested) and
[`docs/api-reference.md`](../api-reference.md). Everything below cites the code or ADR it relies on.

## 1. Obtaining a credential

Every protected route accepts `Authorization: Bearer <token>`
(`backend/middleware/auth.go`, which falls back to the header when no `auth_token` cookie is sent).
A native client has no cookie jar to rely on, so prefer one of these:

| Method | Endpoint | Notes |
|---|---|---|
| **Device authorization (RFC 8628)** | `POST /device-auth`, then poll `POST /device-auth/token` | The user approves at `/device` in a browser; the client receives a revocable API token with the scopes it asked for. Public and rate-limited (`routes.go`, issue #3440; user flow in [settings.md](../settings.md#sign-in-a-device)). |
| **OIDC native exchange** | `GET /auth/oidc/login?client=native`, then `POST /auth/oidc/native/exchange` | See section 2. |
| **Password (+ TOTP)** | `POST /login`, then `POST /login/2fa` when the response is `{"two_factor_required": true, "methods": [...]}` | The session JWT is set as the `auth_token` httpOnly cookie, not returned in the body (`controllers/user_controller.go`), so a client must read it from `Set-Cookie`. Prefer the two flows above. |
| **Passkey** | `/webauthn/login/*` | Needs a relying-party association for the app; see "Passkeys on iOS" below. |
| **Device grant (re-login)** | `POST /auth/device/session` | After one interactive sign-in, mint a grant (`POST /auth/device/grants`, needs re-authentication), keep its token behind the Keychain/biometric gate, and exchange it for a fresh session without a password (`models.DeviceGrantSessionInput`, issue #722). |
| **App password / API token** | `/api-tokens` | User-created, limited to explicit scopes. |

**Scopes.** An API token carries `carddav`, `caldav`, `api:read`, `api:write` and/or `mcp`, never
has admin rights, and cannot manage credentials or enroll a second factor
([api-reference.md](../api-reference.md#authentication)).

**Session lifetime.** A session JWT expires after `JWT_EXPIRY_HOURS` (default 96) and is rejected
after `SESSION_IDLE_TIMEOUT_HOURS` (default 12) of disuse (`backend/config/config.go`). There is no
refresh endpoint: on `401` with code `TOKEN_EXPIRED` re-authenticate, silently via the device
grant or device-auth token where you hold one.

**`X-Client-Version`.** Send your own `major.minor.patch` on every session-minting request
(`/login`, `/auth/device/session`, `/device-auth/token`, the OIDC exchange). When the operator sets
`MIN_CLIENT_VERSION`, an absent, malformed or below-floor value is refused before any credential
check (`backend/middleware/client_version.go`; policy in
[client-compatibility-policy.md](../client-compatibility-policy.md)). With no floor configured it is
inert but still logged.

## 2. Native OIDC (`client=native`)

`GET /auth/oidc/login` accepts `client=android` (the original value, unchanged) or the generic
`client=native` for any other native client, including an iOS `ASWebAuthenticationSession` app
(`controllers/oidc_controller.go`, `isNativeOIDCClient`; issue #3840). Any other value keeps the web
cookie flow.

1. Generate a random `state` and a PKCE `code_verifier`; compute `code_challenge = BASE64URL(SHA256(code_verifier))`.
2. Open `/api/v1/auth/oidc/login?client=native&state=<state>&code_challenge=<challenge>&code_challenge_method=S256` in `ASWebAuthenticationSession` with `callbackURLScheme: "mycorrhizal"`. `state` and an S256 `code_challenge` are mandatory; a start without them is refused and redirected to the error target (issue #965).
3. After the IdP round-trip the server redirects to the **fixed** URL `mycorrhizal://oidc/callback?code=…&state=…&language=…&date_format=…`, or `…?error=<code>` on failure. Verify `state` equals yours.
4. `POST /auth/oidc/native/exchange` with `{"code": "…", "code_verifier": "…"}`. The code is short-lived, single-purpose and bound to your challenge, and is never a session credential. Possession of the redirect alone is useless without the verifier, which is why the interceptable custom scheme is acceptable (`oidc_controller.go`, issue #965).

The redirect scheme is `mycorrhizal` and is not configurable per client. Accounts with TOTP
enabled finish with `error=oidc_second_factor_required` and must sign in another way.

### Confirming account deletion without a password

`GET /users/me` returns `has_password: false` for an account created by OIDC sign-in. Such an account
deletes itself with a fresh re-authentication instead of `current_password` (issue #4028):

1. `POST /api/v1/account/reauth/oidc` with your session and
   `{"client": "native", "state": "<state>", "code_challenge": "<S256>", "code_challenge_method": "S256"}`.
2. Open the returned `authorization_url` in the system browser (`ASWebAuthenticationSession`, Custom Tab).
3. The redirect is `mycorrhizal://oidc/callback?state=…&reauth_code=…`, or `…&reauth_error=oidc_reauth_failed`.
   These names differ from the sign-in ones; handle them separately and verify `state`.
4. `DELETE /api/v1/account` from the **same session** with
   `{"oidc_reauth_proof": "<reauth_code>", "oidc_reauth_code_verifier": "<verifier>"}`, plus `totp_code` and
   `promote_user_id` as for any account. The proof lasts 5 minutes and authorises one deletion; a `400`
   with `details.field` `oidc_reauth_proof` means start again.

## 3. Errors, conflicts and offline writes

- **Errors** use the envelope in [api-reference.md](../api-reference.md#error-responses); branch on
  the machine-readable `reason` code plus `reason_params`, never on `message`
  ([ADR 0038](../adrs/0038-error-reason-codes.md)).
- **`If-Match` / `412`.** `PUT` and `DELETE` on contacts, notes, activities, life events and
  reminders honour `If-Match: <etag>` and answer `412` when stale; omitting the header writes
  unconditionally ([ADR 0008](../adrs/0008-conditional-write-enforcement.md), policy in
  [ADR 0009](../adrs/0009-rest-conflict-policy.md): reject, do not merge). Reload and let the user
  re-apply.
- **`Idempotency-Key`.** Send a client-generated key on any `POST` that creates a row so a retry
  after an ambiguous failure (lost response, backgrounded app) replays the stored response instead
  of duplicating it. Keys are scoped per user; a reused key with a different body is refused
  ([ADR 0010](../adrs/0010-idempotency-keys.md)).
- **How long a key lasts.** `GET /health` reports `idempotency_retention_hours`: how long a used key
  is kept (`IDEMPOTENCY_KEY_RETENTION_HOURS`), with `0` meaning it is never purged. A retry after
  that can create a second row. A server without the field gives no window to rely on.
- **Offline queues.** Tell "certainly never sent" (no connection was made) from "may have been saved"
  (the request left and no answer came; a `5xx`; a crash mid-send), and treat any doubt as the
  second. The first may be edited, and sent whenever you like. The second is retried only with the
  same key and the same bytes, and only inside the window above, counted from the first send with
  some margin; past it, ask the user before sending again
  ([ADR 0052](../adrs/0052-android-optimistic-display-and-offline-write-queue.md)).
- **Sync.** Use ETags/revisions from list and detail responses as the change signal; CardDAV/CalDAV
  writes are full-overwrite by design (`backend/AGENTS.md`).

## 4. Push and reminders on iOS

The server does not host an APNs relay, and the project does not own an Apple
developer account, but it can deliver to `client: "apns"` registrations through
an **operator-configured relay** (`APNS_RELAY_URL`, optional `APNS_RELAY_TOKEN`;
issue #3905). Server channels are email, ntfy, Gotify, Web Push, FCM and the
APNs relay ([notifications.md](../notifications.md)).

**To receive native iOS push:** register the device token via
`POST /notifications/devices` with `{"token":"…","client":"apns","device_label":"…"}`,
and have the operator set `APNS_RELAY_URL` to an HTTPS endpoint you control.
The server `POST`s `{"token","title","body","data"}` there with
`Content-Type: application/json` (and `Authorization: Bearer <APNS_RELAY_TOKEN>`
when a token is configured). `data` matches the FCM reminder payload:
`type: "reminder"`, `reminder_id`, canonical UTC `due_at`, and `deep_link`
(`mycorrhizal://contacts/<id>`) when the reminder is linked to a contact. A test
notification sends no `data`. Your relay holds the Apple key and forwards to
APNs; the CRM server never holds Apple credentials. A `410 Gone` from the
relay means the token is stale, so the server deletes the registration; the
relay must answer `410` when Apple reports the token as unregistered. Any other
non-2xx response, including `404`, is a failed delivery that keeps the
registration. Test send and per-device re-enable both cover `apns` devices, and
the admin notification health reports `apns_configured` and counts unrelayed
tokens in `undeliverable_device_count`.

Without a relay, `apns` registrations are accepted and stored but not
delivered. An iOS client can use one of:

- **Web Push as an installed PWA** (iOS 16.4+): a home-screen web app can
  subscribe through `POST /notifications/push-subscriptions` and receives Web
  Push with no Apple developer account.
- **Local notifications on the device**: schedule reminders from the synced
  reminder list with `UNUserNotificationCenter`. iOS caps pending local
  notifications at 64, so reschedule on background refresh; this does not cover
  server-originated, non-time-based events.
- **ntfy or Gotify** (recommended for server-originated delivery without a
  relay). Configured per user through `PUT /notifications/config` (`routes.go`);
  the server posts to the user's own ntfy/Gotify server and the user subscribes
  with that app.
- **Polling** `GET /reminders/upcoming` on app foreground or a
  `BGAppRefreshTask`. iOS decides when background refresh runs, so treat it as
  best-effort.

## 5. Deep links and universal links

Universal links are **out of scope** for the same reason as [ADR 0029](../adrs/0029-deep-links.md): a
self-hosted deployment has no single host, so the project cannot publish one
`apple-app-site-association`. Use the custom `mycorrhizal://` scheme (the OIDC return above is the
only server-issued link) or in-app navigation.

**Passkeys on iOS.** Passkeys bind to the relying-party domain, which the server derives from
`FRONTEND_URL`, and accept a single origin plus Android opaque origins
(`backend/services/webauthn.go`, [ADR 0034](../adrs/0034-android-passkeys.md)). There is no iOS
association support, so an iOS client should use device-auth, OIDC or the device grant rather than
native passkeys unless a deployment adds that itself.

## 6. Apple Contacts and Calendar: manual checklist

Apple Contacts has no headless runner, so it stays out of automated CI scope
([reference-client-matrix.md](reference-client-matrix.md)). Run this by hand against a test account
when changing CardDAV/CalDAV code, and record the date and iOS version in the matrix.

1. **Add account.** Settings → Contacts → Accounts → Add Account → Other → Add CardDAV Account; server = host only, user = username, password = an app password with scope `carddav` (use `caldav` for Calendar). Expect the account to verify without a prompt loop.
2. **Initial sync.** The server's contacts appear, with names, phones, emails, addresses and photos intact.
3. **Edit on device.** Change a phone number and notes; confirm the web app shows it after sync.
4. **Edit on server.** Change a name in the web app; confirm it arrives on the device.
5. **Create and delete** a contact on each side; confirm the other side follows.
6. **Birthday without a year.** Create a yearless birthday on the server; it must show as day/month only (`X-APPLE-OMIT-YEAR`, #3439), and a yearless birthday created on iOS must round-trip without gaining a year.
7. **Reminder/Calendar** (CalDAV): create an event on device, confirm it appears server-side.
8. **Revoke** the app password; the next sync must fail with an auth error, not silently succeed.

Known quirks: iOS contacts discovery uses `/.well-known/carddav` and requires HTTPS for most
setups; iOS may retry a failed PROPFIND several times before surfacing an error; photo changes
sync slower than field changes. Add new quirks here with the iOS version and a reproduction.
