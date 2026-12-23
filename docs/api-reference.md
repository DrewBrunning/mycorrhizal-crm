---
title: API Reference
parent: Integrations
nav_order: 3
---

# API Reference

This page is a guide to the main endpoints, not the full list. [`backend/openapi.yaml`](https://github.com/DrewBrunning/mycorrhizal-crm/blob/main/backend/openapi.yaml) is the complete, tested contract (every route, parameter, response and reason code), including the groups not tabulated here: circles, occasions, standing shares (`/share-grants`, `/share-grants/blocks`), reusable entities (`/entities`, with links, merge and suggestions), `GET /search`, and the import history and report routes.

## Base URL

```
/api/v1
```

## Authentication

Auth endpoints (`/login`, `/register`, `/logout`, `/password-reset/*`) are public. All other endpoints require authentication.

Admin endpoints (`/admin/*`) additionally require the user to have the admin flag set.

Login sets an httpOnly JWT cookie. Subsequent requests must include it (i.e. send with `credentials: 'include'`). The cookie name and domain are configured via `COOKIE_DOMAIN` and `COOKIE_SECURE`.

Alternatively, API tokens can be used in the `Authorization` header:

```
Authorization: Bearer mycorrhizal_<token>
```

App passwords / API tokens are created and managed by each user under **Settings → Account → API tokens** (`/api/v1/api-tokens`); a token is limited to its explicit scopes (`carddav`, `caldav`, `api:read`, `api:write`, `mcp`), never has admin rights, and cannot manage credentials or enroll a second factor. Credential and identity management require an interactive session. The plaintext token is only returned once at creation time.

## Error Responses

All errors follow the same structure:

```json
{
  "error": {
    "code": "NOT_FOUND",
    "message": "Contact not found",
    "details": {}
  },
  "request_id": "…",
  "timestamp": "2026-01-01T00:00:00Z"
}
```

Common error codes:

| Code | HTTP status |
|---|---|
| `UNAUTHORIZED` | 401 |
| `INVALID_CREDENTIALS` | 401 |
| `TOKEN_EXPIRED` | 401 |
| `FORBIDDEN` | 403 |
| `NOT_FOUND` | 404 |
| `VALIDATION_ERROR` | 400 |
| `INVALID_INPUT` | 400 |
| `ALREADY_EXISTS` | 409 |
| `PAYLOAD_TOO_LARGE` | 413 |
| `RATE_LIMIT_EXCEEDED` | 429 |
| `INTERNAL_ERROR` | 500 |

## Request IDs

Every request and response carries an `X-Request-ID` header created by the middleware.

---

## Endpoints

### Auth

Building a native or third-party client (including iOS)? See [Third-party clients](development/third-party-clients.html). The OIDC login accepts `client=android` or the generic `client=native`: the app supplies its own `state` and an S256 `code_challenge`, the browser returns to the fixed `mycorrhizal://oidc/callback` deep link with a PKCE-bound exchange code, and the app redeems it at `POST /auth/oidc/native/exchange`.

| Method | Path | Description |
|---|---|---|
| `POST` | `/register` | Create a new user account |
| `POST` | `/login` | Authenticate and set session cookie |
| `POST` | `/logout` | Clear session cookie |
| `POST` | `/check-password-strength` | Validate a password without registering |
| `POST` | `/password-reset/request` | Send a password reset email |
| `POST` | `/password-reset/confirm` | Apply a password reset token |
| `POST` | `/login/2fa` | Complete a two-step login with a TOTP or recovery code |
| `POST` | `/webauthn/login/begin` | Start a passkey assertion for a pending two-step login (public, rate-limited) |
| `POST` | `/webauthn/login/finish` | Complete a two-step login with a passkey assertion and set the session cookie |
| `POST` | `/webauthn/login/passwordless/begin` | Start a passwordless, discoverable-passkey sign-in (public, rate-limited) |
| `POST` | `/webauthn/login/passwordless/finish` | Complete a passwordless passkey sign-in and set the session cookie |
| `POST` | `/webauthn/register/begin`, `/webauthn/register/finish` | Enroll a passkey (needs a live second-factor proof once one is already enrolled) |
| `POST` | `/webauthn/assert/begin` | Start a passkey assertion used as the proof for removing a passkey or adding a factor |
| `GET` | `/webauthn/credentials` | List the caller's passkeys |
| `PATCH` | `/webauthn/credentials/:id` | Rename one of the caller's passkeys (`{"name": "…"}`, 1–100 characters; no second-factor proof — a label is not a security change). An unnamed passkey is labelled after the enrolling browser and platform, e.g. "Chrome 153 on Linux" |
| `DELETE` | `/webauthn/credentials/:id` | Remove a passkey (needs a live second-factor proof) |

These routes, and everything else under `/webauthn/*`, are absent from an embedded (Android local-profile) deployment.

### Users

| Method | Path | Description |
|---|---|---|
| `GET` | `/users/me` | Get the current user |
| `POST` | `/users/change-password` | Change password |
| `PATCH` | `/users/language` | Update UI language preference |
| `PATCH` | `/users/date-format` | Update date format preference |
| `PATCH` | `/users/time-format` | Update time format (auto/12h/24h) preference |
| `GET` | `/users/favorite-countries` | Get the account's ordered favourite countries (ISO 3166-1 alpha-2 codes; empty until chosen) |
| `PATCH` | `/users/favorite-countries` | Replace the account's favourite countries (up to 20 upper-case ISO codes, no duplicates; order preserved). Display-only: it changes no stored address |
| `GET` | `/field-definitions` | List custom field definitions; retired definitions are excluded unless `?include_retired=true` |
| `POST` | `/field-definitions` | Create a custom field definition |
| `GET` | `/field-definitions/:id` | Get one custom field definition (including a retired one) |
| `PUT` | `/field-definitions/:id` | Update a custom field definition (guarded while values exist) |
| `PUT` | `/field-definitions/reorder` | Reorder the active custom field definitions |
| `DELETE` | `/field-definitions/:id` | Retire a custom field definition; its values are kept |
| `POST` | `/field-definitions/:id/restore` | Restore a retired definition and its values |
| `DELETE` | `/field-definitions/:id/purge?confirm=<key>` | Permanently delete a retired definition and its values |
| `POST` | `/field-definitions/:id/migrate/preview` | Preview a breaking-change value migration (counts/drops, writes nothing) |
| `POST` | `/field-definitions/:id/migrate` | Apply a breaking-change value migration atomically |

### Contacts

| Method | Path | Description |
|---|---|---|
| `GET` | `/contacts` | List contacts (supports search and circle filter). Pages by `offset` + `limit` with an exact `total` when `include_total=true` (the web list's page controls); an opaque `cursor` is still accepted |
| `GET` | `/contacts/counts` | Count contacts for the list's quick filters (All / Favorites / Has contact info), using the same `q`/`search`, `circle` and archive parameters as `GET /contacts` |
| `POST` | `/contacts` | Create a contact |
| `GET` | `/contacts/:id` | Get a contact (supports filtering the returned fields) |
| `PUT` | `/contacts/:id` | Update a contact |
| `DELETE` | `/contacts/:id` | Delete a contact |
| `POST` | `/contacts/:id/archive` | Archive a contact |
| `POST` | `/contacts/:id/unarchive` | Unarchive a contact |
| `GET` | `/contacts/:id/score` | Relationship health score breakdown. Each facet (and `target`) carries an English `reason` plus a stable `reason_code` and `reason_params` for clients to render it in the user's language |
| `PUT` | `/contacts/:id/target-closeness` | Set the contact's target closeness (`{"tier": "immediate"\|"close"\|"casual"\|"distant"}`). The response includes a `cadence_policy_offer` when the contact has no cadence policy |
| `DELETE` | `/contacts/:id/target-closeness` | Clear the target and dismiss its pending "behind target" suggestions |
| `GET` | `/contacts/circles` | List all circles in use |
| `GET` | `/contacts/random` | Get five random contacts |
| `GET` | `/contacts/birthdays` | Get upcoming birthdays. `?include_pets=true` also lists pets (`type`/`kind` `pet`, `entity_id`, `next_date`, `age` when the birth year is known); `?include_sensitive=true` adds private and secret pets |
| `POST` | `/contacts/:id/profile_picture` | Upload a profile picture (multipart) |
| `GET` | `/contacts/:id/profile_picture` | Get a contact's profile picture |
| `GET` | `/proxy/image` | Proxy an external image URL for upload preview |

### Relationships

| Method | Path | Description |
|---|---|---|
| `GET` | `/relationship-edges` | List relationship edges, filtered by contact, status or type |
| `POST` | `/relationship-edges` | Create a relationship edge |
| `POST` | `/relationship-edges/suggest` | Suggest relationship edges from graph inference |
| `GET` | `/relationship-edges/:id` | Get one relationship edge |
| `PUT` | `/relationship-edges/:id` | Update a relationship edge |
| `DELETE` | `/relationship-edges/:id` | Delete a relationship edge |
| `PATCH` | `/relationship-edges/:id/accept` | Accept a suggested relationship edge |

### Notes

| Method | Path | Description |
|---|---|---|
| `GET` | `/contacts/:id/notes` | List notes for a contact (`?sort=date` orders by note date) |
| `POST` | `/contacts/:id/notes` | Create a note for a contact |
| `GET` | `/notes` | List unassigned notes |
| `POST` | `/notes` | Create an unassigned note |
| `GET` | `/notes/:id` | Get a note |
| `PUT` | `/notes/:id` | Update a note |
| `DELETE` | `/notes/:id` | Delete a note |

### Activities

| Method | Path | Description |
|---|---|---|
| `GET` | `/activities` | List all activities (`?sort=date` orders by activity date) |
| `POST` | `/activities` | Create an activity |
| `GET` | `/activities/:id` | Get an activity |
| `PUT` | `/activities/:id` | Update an activity |
| `DELETE` | `/activities/:id` | Delete an activity |
| `GET` | `/contacts/:id/activities` | List activities for a contact |

### Reminders

| Method | Path | Description |
|---|---|---|
| `GET` | `/reminders` | List all reminders |
| `GET` | `/reminders/upcoming` | List upcoming reminders (used by dashboard) |
| `GET` | `/reminders/:id` | Get a reminder |
| `PUT` | `/reminders/:id` | Update a reminder |
| `DELETE` | `/reminders/:id` | Delete a reminder |
| `POST` | `/reminders/:id/complete` | Mark a reminder complete (creates timeline entry) |
| `GET` | `/contacts/:id/reminders` | List reminders for a contact |
| `POST` | `/contacts/:id/reminders` | Create a reminder for a contact |
| `GET` | `/contacts/:id/reminder-completions` | List completion history for a contact (timeline entries) |
| `DELETE` | `/reminder-completions/:id` | Delete a completion entry |

### Import

| Method | Path | Description |
|---|---|---|
| `POST` | `/contacts/import/upload` | Upload a CSV file, returns parsed preview data |
| `POST` | `/contacts/import/preview` | Apply column mapping, returns contacts with duplicate detection |
| `POST` | `/contacts/import/confirm` | Execute the import with per-row decisions |
| `POST` | `/contacts/import/vcf/upload` | Upload a VCF file, returns contacts with duplicate detection |
| `POST` | `/contacts/import/vcf/confirm` | Execute the VCF import |
| `POST` | `/contacts/import/jscontact/upload` | Upload a JSContact (RFC 9553) JSON file, returns contacts with duplicate detection |
| `POST` | `/contacts/import/records` | Start an import from a JSON batch of neutral Card/CRM records (bulk-import API for external clients) |

#### Bulk import contract (external clients)

The records endpoint is the repeatable bulk-import contract for external clients (e.g. the Android
app): it serves both a first-run "import your contacts" prompt and a standing "Import from contacts"
entry point with the same flow.

**Session lifecycle.** An import is a three-step, server-side-session flow:

1. `POST /contacts/import/records` (JSON batch, 1–500 records) — or an upload endpoint for a file —
   returns an `ImportPreviewResponse` with a `session_id`, per-row duplicate detection
   (`duplicate_match` + `merge_diff`), and within-batch detection (`batch_duplicate_of`).
2. (CSV only) `POST /contacts/import/preview` applies column mappings to the session.
3. `POST /contacts/import/vcf/confirm` (VCF/JSContact/records) or `/contacts/import/confirm` (CSV)
   executes the import with one action per row: `add`, `update` (merge into the matched existing
   contact), or `skip`. The response is an `ImportResult` summary.

**Idempotent confirm.** Confirming a session consumes it. A retry of the same `session_id` within
the 15-minute session window returns the **original result** as a no-op — it does not re-apply the
import. This makes a dropped confirm response safe to retry: a client that times out mid-request can
simply re-send the same confirm instead of re-uploading (which would create duplicates). To change a
decision, start a new upload (new `session_id`).

**Retry guidance.** If a confirm is retried and the session has aged out (>15 min, or the server
restarted), it returns `404 NOT_FOUND`; the client must re-upload. The confirm endpoints are
type-scoped: `/contacts/import/confirm` rejects records-sourced sessions and
`/contacts/import/vcf/confirm` rejects CSV-sourced ones — a retried confirm must target the same
endpoint the preview came from.

**Guarantees.** Sessions are scoped to the owning user; a foreign or expired `session_id` is `404`.
Sessions are held in memory only and lost on server restart. Batch limit is 500 records; the import
commits per-row, so one failing row does not abort the rest. Ownership scoping, per-row decisions,
and the 15-minute expiry are enforced server-side.


### Export

| Method | Path | Description |
|---|---|---|
| `GET` | `/export` | Download all data as CSV |
| `GET` | `/export/vcf` | Download all contacts as VCF (includes photos) |
| `GET` | `/contacts/:id/export.md` | Download one contact as a Markdown document (`text/markdown`, `Content-Disposition: attachment; filename="<name>.md"`). See [Contact Markdown export](#contact-markdown-export) |
| `GET` | `/export/account` | Download the full-fidelity, re-importable account bundle (JSON; every sensitivity level and suggested rows included; size limit in the `X-Mycorrhizal-Bundle-Max-Bytes` header) |
| `POST` | `/import/mycorrhizal/upload` | Upload an account bundle; also `/import/mycorrhizal/fetch`, `/status`, `/preview`, `/confirm`, `/cancel` for the source-import flow |

#### Contact Markdown export

`GET /api/v1/contacts/:id/export.md` renders one contact you own as a self-contained Markdown
document ([#3154](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3154)) for printing,
pasting into a note, or handing to an assistant.

- **Query:** `include_sensitive=true` (or `1`) adds private/secret rows. It is the same opt-in as
  every other outward-copy surface; any other value, or none, excludes them. Exclusion happens in
  the queries (custom fields, relationships, preferences, occasions, linked organisations/places/
  pets) and in the Card projection (addresses, hobby interests). The web app's download and copy
  and the Android share/save never send it, so they leave private and secret rows out; the MCP
  tool has its own private-only ceiling (see [MCP](mcp.html#sensitivity)).
- **Response:** `200`, `Content-Type: text/markdown; charset=utf-8`, `Content-Disposition:
  attachment; filename="<ascii>.md"; filename*=UTF-8''<utf8>.md`, `Content-Language` (the language of
  the headings), `Cache-Control: no-store`. The filename is made safe for common filesystems
  (separators and `\/:*?"<>|` become `-`, control characters dropped, dots/spaces trimmed, Windows
  device names prefixed `contact-`, 80-byte cap, `contact` when nothing is left).
- **Errors:** `400` for a non-integer id; `404` for another account's contact, an unknown id or a
  deleted contact, with no document and no `Content-Disposition`. Share links never offer it.
- **Language:** headings and labels follow the signed-in user's stored language (`en`, `de`, `it`,
  `es`, `fr`; anything else falls back to English) via the server `i18n` bundle
  (`backend/i18n/locales`, keys under `contactMarkdown.`). User content is never translated.
  Relationship type names are the stored role token with underscores replaced by spaces
  (for example `parent of`); they are not localised.
- **Content rules:** a section with nothing to say is omitted; partial dates keep their precision
  (`2001-02`, `--02-29`, `2001`), never an invented day or year; no internal ids, stored file names
  or UIDs appear; retired custom-field definitions are excluded; attachments are listed by name,
  type and size and never embedded; every user value is escaped so Markdown syntax renders as
  literal text. The timeline is complete (not the 5-item preview of the detail composite).
- **Sensitivity ceiling (for other surfaces):** the renderer takes a ceiling (`normal`, `private`,
  `secret`) that admits every tier up to itself, applied in each query and to the Card projection.
  This route follows the vCard/JSContact pattern: `include_sensitive` maps to `secret` (every
  above-normal tier), its absence to `normal`. The future MCP tool must use
  `services.BuildContactMarkdownForMCP`, whose only input is "include private" (the token/scope
  grant); it cannot express `secret`, so secret rows never reach MCP output
  (`TestBuildContactMarkdownForMCP_NeverIncludesSecret`). An unknown ceiling fails closed to `normal`.
- **Same bytes everywhere:** the renderer is one shared package (`backend/contactmarkdown`), so the
  same contact, reader language and `include_sensitive` value produce the same text for every
  surface that returns it.
- **Audit:** a successful export is logged for operators (contact id and scope only). Recording it
  in the user-visible audit journal is tracked separately because it needs an `audit_events`
  operation migration.

### Feeds

Private Atom feeds ([ADR 0030](adrs/0030-feeds-atom-emission.md)). Feed management requires authentication; the feed itself is served to a feed reader by an unguessable token, not a session.

| Method | Path | Description |
|---|---|---|
| `GET` | `/feeds` | List the caller's active feeds (never returns a token) |
| `POST` | `/feeds` | Create a per-contact or aggregate feed; the feed URL, which carries the token, is returned once |
| `POST` | `/feeds/:id/rotate` | Replace a feed's token and revoke the old URL |
| `DELETE` | `/feeds/:id` | Revoke a feed |
| `POST` | `/feeds/revoke-all` | Revoke every feed the caller owns |
| `GET` | `/feeds/atom?token=…` | Public, rate-limited Atom document; every miss is an identical empty 404. Sensitivity-filtered |

### Network

| Method | Path | Description |
|---|---|---|
| `GET` | `/graph` | Contact network graph. By default the ego network (`depth` 2) of your self contact; `?from=<vCard UID>` re-centres it on another (non-archived) contact, `?depth=1..5` sets the radius, and `?full=true` returns the whole account. Accounts without a self contact get the full graph. The response's `scoped`, `from_vcard_uid` and `depth` say which view it is |
| `GET` | `/graph/connections` | Multi-hop relationship chains from `?from=<vCard UID>` (`?depth` up to 5, optional `?relation`) |

### Dashboard

| Method | Path | Description |
|---|---|---|
| `GET` | `/dashboard` | The dashboard composite. Each list block (`birthdays`, `upcoming_reminders`, `overdue`, `reach_out_suggestions`, `contact_sync_conflicts`, `data_decay_overdue`) holds at most 25 rows, most urgent first; the matching `*_total` field carries the uncapped count. `contacts_total`, `favorites_total` and `reminders_due_week_total` supply the one-line summary. `?include_pets=true` (and `include_sensitive=true`) add pet birthdays to `birthdays`, as on `/contacts/birthdays` |

### App passwords / API tokens

| Method | Path | Description |
|---|---|---|
| `GET` | `/api-tokens` | List all tokens for the current user |
| `POST` | `/api-tokens` | Create a token — returns the plaintext token once |
| `POST` | `/api-tokens/:id/rotate` | Revoke and reissue with the same scopes |
| `POST` | `/api-tokens/revoke-all` | Revoke every active token for the caller |
| `DELETE` | `/api-tokens/:id` | Revoke one token |

`POST /api-tokens` body:

```json
{ "name": "Thunderbird CardDAV", "expires_in_days": 90, "scopes": ["carddav"] }
```

`scopes` is an explicit set of `carddav`, `caldav`, `api:read`, `api:write`, `mcp`. The legacy
`scope: "full" | "carddav"` field is still accepted when `scopes` is absent, and every token response
still carries a derived `scope` view — both are **deprecated since v1.7.0** and removed in v2.0.0
([#2887](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2887),
[#2023](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2023)). Create tokens with `scopes`,
read `scopes`, and ignore `scope`. The field keeps working unchanged for the whole window (at least
one later minor release and 90 days, not before 2027-02-25); list, create and rotate responses carry
the RFC 8594 `Deprecation` and `Sunset` headers while it does. The register row is
`api-token-legacy-scope` in [the deprecation register](deprecations.html). A DAV-only scope set may
send `never_expires: true` instead of `expires_in_days`; API/MCP tokens must expire. Response includes
`token` (the `mycorrhizal_…` plaintext value) only on creation. Subsequent list responses omit it.

### Assistant activity (MCP call history)

| Method | Path | Description |
|---|---|---|
| `GET` | `/mcp-calls` | The caller's MCP tool-call history, newest first. Filters `tool`, `result` (`succeeded`\|`refused`\|`invalid`\|`error`\|`interrupted`), `since`/`until` (RFC 3339 or `YYYY-MM-DD`), `limit` (default 25, max 100), `cursor`. Returns `{items, next_cursor, limit}`; `next_cursor` is empty on the last page |
| `GET` | `/mcp-calls/:id` | One call with its masked `params` and `response` summaries; another account's id is a 404 |

Owner-only and read-only (no write or delete route, no admin view of another user's history). Rows are
allow-list-masked before storage and removed after `MCP_CALL_RETENTION_DAYS`; see
[MCP](mcp.html#call-history).

### Webhooks

| Method | Path | Description |
|---|---|---|
| `GET` | `/webhooks` | List the caller's webhooks, with delivery health |
| `POST` | `/webhooks` | Create a webhook; the signing secret is returned once |
| `GET` | `/webhooks/:id` | One webhook |
| `PUT` | `/webhooks/:id` | Replace a webhook (name, URL, events, active, `include_sensitive`) |
| `DELETE` | `/webhooks/:id` | Delete a webhook |
| `POST` | `/webhooks/:id/test` | Deliver a test payload |
| `GET` | `/webhooks/:id/deliveries` | Recent delivery attempts |

Each delivery is a JSON envelope `{id, event, timestamp, data}` with an
`X-Webhook-Signature` HMAC-SHA256 header over the raw body and an
`Idempotency-Key` equal to `id`. `contact.created`, `contact.updated` and
`contact.restored` carry the `Contact` shape; `note.*`, `activity.*`,
`reminder.triggered`, `birthday.occurred`, `reach_out_suggested` and the
operator events carry their own entities. Only contact payloads currently
carry sensitivity-classified data (the address list).

`include_sensitive` is a nullable per-webhook choice:

- `true` — send private and secret addresses, including their coordinates.
- `false` — omit them from contact payloads. A filtered payload's flat
  `address` scalar is recomputed from the first remaining address.
- `null` / omitted — follow the server default. In v1.x that is **full
  fidelity**, the same as `true`; from v2.0.0 the default omits them ([#2071](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2071)).
  The default is deprecated in v1.7.0 ([#2888](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2888)): list/create/update/get
  responses for a webhook that still uses it carry the RFC 8594
  `Deprecation` and `Sunset` headers. Set the field explicitly to pin the
  behaviour. The register row is `webhook-payload-full-fidelity` in
  [the deprecation register](deprecations.html).

### CardDAV/CalDAV account password

`PATCH /users/dav-password-policy` with `{ "allow": true | false }` controls whether the account
password may authenticate DAV clients when no second factor is enrolled. It is always rejected once
TOTP or a passkey is enrolled; use an app password with the `carddav` and/or `caldav` scope.

### Admin

| Method | Path | Description |
|---|---|---|
| `GET` | `/admin/users` | List all users |
| `GET` | `/admin/users/:id` | Get a user |
| `PATCH` | `/admin/users/:id` | Update a user (e.g. set admin flag) |
| `DELETE` | `/admin/users/:id` | Delete a user |

### Health

All three are unauth, unversioned, and accessible directly (without prepending the base URL). See
[deployment.md](deployment.html#health-liveness--readiness-endpoints) for which probe each consumer
should use.

| Method | Path | Description |
|---|---|---|
| `GET` | `/health/live` | Liveness — is the process running? Returns immediately, no I/O. For restart policies. |
| `GET` | `/health/ready` | Readiness — can this instance serve? DB + migrations + filesystem. `503` when not. For traffic gating. |
| `GET` | `/health` | Deep health — the `healthy`/`degraded`/`unhealthy` roll-up, plus the build version and client-compat fields. Only `503`s on a DB read failure. The per-facet breakdown (job names, integrity/restore-drill state, integration reachability) is admin-only at `/admin/system-status` (issue #864). |
