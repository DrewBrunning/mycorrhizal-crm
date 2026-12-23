---
title: MCP Server
parent: Integrations
nav_order: 2
---

# MCP Server

Mycorrhizal CRM exposes a [Model Context Protocol](https://modelcontextprotocol.io) server so an
external AI assistant (Claude, Cursor, and similar) can read, and with a write-scoped token update, your CRM data. The endpoint is the
streamable-HTTP URL:

```
https://<your-instance>/mcp
```

It is the same path in both the all-in-one image and the split `-frontend` image; nginx proxies it to the
backend exactly like `/api/`. The backend registers it at `POST /mcp` only — it is not part of `/api/v1`
and is not described in `backend/openapi.yaml`.

## Authentication

MCP uses the **same per-user API token** as the REST API, sent as a bearer credential:

```
Authorization: Bearer mycorrhizal_<...>
```

Create and revoke tokens under **Settings → Account → API Tokens**. The endpoint runs behind the same
`AuthMiddleware`, rate limit and CORS policy as `/api/v1`, and every tool runs as the credential's owner.

| Credential | Result |
|---|---|
| Full-scope API token as `Authorization: Bearer mycorrhizal_...` | accepted, read and write tools |
| Token with the `mcp` scope only (**MCP / AI assistant** in the web token dialog) | accepted, read tools only; a write tool is refused |
| A browser session (the `auth_token` cookie, or a session JWT as a bearer token) | accepted, exactly as on `/api/v1` — the cookie takes precedence over an `Authorization` header when both are sent |
| CardDAV-scoped API token | rejected, `403` |
| HTTP Basic credential | rejected, `401` (the header must start with `Bearer `) |
| No credential, or an expired/revoked token | rejected, `401` |

Give each MCP client its own token so it can be revoked on its own.

### Connecting an assistant

1. In **Settings → Account → App passwords & API tokens**, create a token. For a read-only assistant choose
   **MCP / AI assistant**. For an assistant that may also create and update contacts, notes and
   activities, choose **Full access (legacy)**: it is the preset that carries both `mcp` and `api:write`.
   The Android token screens label an MCP-only token **MCP (read only)** and say when a
   full-access token lets an assistant make changes.
2. Copy the token (it is shown once) into your assistant's MCP settings, with the endpoint
   `https://<your-instance>/mcp`.
3. Check what it does under **Settings → Privacy & security → Assistant activity** (see [Call history](#call-history) and
   [Settings](settings.html#assistant-activity)). Revoke the token to cut the assistant off.

## Tools

Tools are declared in one registry (`backend/controllers/mcp_registry.go`, ADR 0047 section 6) and the
server lists only the entries marked *served*. The table below is checked against the registry by
`TestMCPRegistry_DocsToolTableMatchesRegistry`, and every operation id is checked against
`backend/openapi.yaml`. A *planned* tool is registered but is neither listed nor callable yet.

| Tool | Kind | Status | REST operation id |
|---|---|---|---|
| `search_contacts` | read | served | `searchAll` |
| `get_contact` | read | served | `getContactDetail` |
| `list_timeline` | read | served | `getContactTimeline` |
| `run_cadence_report` | read | served | `listOverdueCadences` |
| `export_contact_markdown` | read | served | `exportContactMarkdown` |
| `list_contacts` | read | served | `listContacts` |
| `create_contact` | write | served | `createContact` |
| `update_contact` | write | served | `updateContact` |
| `favourite_contact` | write | served | `favoriteContact` |
| `unfavourite_contact` | write | served | `unfavoriteContact` |
| `create_note` | write | served | `createContactNote`, `createUnassignedNote` |
| `update_note` | write | served | `updateNote` |
| `create_activity` | write | served | `createActivity` |
| `update_activity` | write | served | `updateActivity` |

The six read tools match `GET /api/v1/search`, `/contacts/:id/detail`, `/contacts/:id/timeline`,
`/cadence-policies/overdue`, `/contacts/:id/export.md` and `/contacts`.

`list_contacts` enumerates your contacts cheaply ("who haven't I...", matching a list of names to
contacts). It wraps `GET /contacts` and returns only the slim `ContactSummary` (id, uid, names,
primary email and phone, organisation, archived, favourite and a few other list fields), never the full
record; use `get_contact` for one person. It is paged with `limit` (default 25, max 100, clamped) and an
opaque `cursor`: pass the `next_cursor` of a page back as `cursor` until it is empty, and each contact
appears once. Newest-changed first; archived contacts are left out unless `include_archived` is true.
It lists only your own contacts. For search by name or text use `search_contacts`.

### Write tools (contacts, notes, activities)

`create_contact`, `update_contact`, `favourite_contact`, `unfavourite_contact`, `create_note`,
`update_note`, `create_activity` and `update_activity` call the same shared write services as
`POST /contacts`, `PUT /contacts/:id`, `POST /contacts/:id/(un)favorite`, `POST /contacts/:id/notes` or
`POST /notes`, `PUT /notes/:id`, `POST /activities` and `PUT /activities/:id`, so ownership, validation,
quota and 404-not-403 behave exactly as on REST. **There is no delete, archive, merge or bulk tool** and
none is planned for this surface.

- **Authorization.** A write tool needs the `api:write` scope **in addition to** `mcp` (there is no
  `mcp:write` scope). A token with only `mcp` can read but a write call is refused (recorded as
  `refused` with reason `auth_token_scope_required`); a token without `mcp` cannot reach `/mcp` at all.
  To keep an assistant read-only, issue its token without `api:write`. A browser session is not
  scope-limited, as on REST.
- **Retries.** `create_contact`, `create_note` and `create_activity` accept `idempotency_key`. The same key with the same input replays the
  first result instead of creating a duplicate; the same key with different input is refused with
  `common_idempotency_key_reused`; a key whose first call is still running is refused with
  `common_request_in_progress` (ADR 0010).
- **Stale writes.** `update_contact`, `update_note` and `update_activity` accept `if_match` (the entity's `revision`, passed as a string such
  as `"3"`). If it changed since it was read the write is refused with
  `common_precondition_failed` and `expected_revision` in the error details; nothing is changed (ADR 0008).
- **Full replacement, with sensitive data preserved.** `update_contact` sends the whole record like
  `PUT`: ordinary fields you omit are cleared, so read the contact first. Private and secret postal
  addresses and personal-info entries that you did not send are kept. **An assistant cannot delete a
  private or secret element**; that stays a web/REST action. Relationships are separate records and are
  never touched by a contact update.
- **Notes and activities.** `create_note` takes an optional `contact_id` (attached note) or none (an
  unassigned note); `update_note` is a full replacement, so an omitted `contact_id` unlinks the note, as
  `PUT` does. `create_activity` links the contacts in `contact_ids`; on `update_activity` an omitted
  `description`, `location`, `end_date`, `type` or `contact_ids` keeps the stored value, `""` clears
  `description`/`location`/`end_date`/`type` and `[]` unlinks every contact. `create_note` and `update_note` return a flat note object (`id`, `contact_id`, `content`, `date`, `uuid`,
  `revision`, `created_at`, `updated_at`), not the embedded-contact REST model. A contact, note or
  activity id that is not yours is "not found". Notes and activities have no private/secret tier, so
  there is nothing to withhold or preserve; free text (note content, titles, descriptions) is never
  stored in the call history. Images and attachments are not available over MCP.
- **Response.** The contact tools return the REST contact record; the note and activity tools return the
  REST note or activity object. `include_sensitive` (default `false`) only
  changes what the response shows, never what is written.
- **Errors** are tool errors (`isError`) whose text is a JSON object with the REST `code`, `reason_code`,
  `reason_params` and `details`, so the assistant can correct the call.
- **When not to write.** Only create or change what the user asked for. Search before creating to avoid
  duplicates, do not record guesses or sensitive details the user did not ask to store, and do not
  rewrite a contact to "tidy" it.

Every write is recorded in the call history like a read, with the changed field names and the contact id
but never the values (note text, titles and descriptions included).

Limits are clamped server-side, never rejected. `search_contacts` returns
contacts, notes and activities only: reusable entities (organisations, places, pets), which `GET /api/v1/search`
returns as a fourth section, are not an MCP surface (ADR 0043 section 4).

## Sensitivity

Every tool accepts an optional `include_sensitive` boolean, **default `false`**. As with the REST API,
`private` and `secret` data is withheld unless the caller explicitly passes `include_sensitive: true`.

- `get_contact` and `list_timeline` withhold private/secret relationships, addresses and timeline items.
- `search_contacts` does not return a contact whose only match is a private/secret address (the search
  index covers every address, so returning it would confirm that such an address exists). A contact
  that carries a private/secret address is still found by its name, email, phone or organisation, but
  not by its normal-sensitivity address text.
- `export_contact_markdown` returns the same Markdown text as `GET /contacts/:id/export.md`. Here
  `include_sensitive: true` raises the ceiling to **private** only; **secret** data is never returned
  through MCP, whatever the input. The tool takes no input that can reach the secret tier.
- `list_contacts` returns only summary fields, none of which carries a private/secret tier (a contact
  row has no sensitivity of its own; addresses and personal info are not in the summary), so
  `include_sensitive` is accepted for uniformity and changes nothing.
- `run_cadence_report` carries no sensitivity-tiered fields (contact display fields and dates only), so
  the flag is accepted for uniformity and changes nothing.
The token already belongs to you, so this is the same opt-in the REST API offers — not a new trust
boundary.

## Call history

Every `tools/call` on `POST /mcp` leaves exactly one row in your **assistant activity** history
(`mcp_tool_calls`, ADR 0047 section 5, issue #3351): reads, refusals, invalid input, errors and
interrupted calls as well as successes, whether the call used an API token or a session. It answers
"what did my assistant do?" and is separate from the domain audit log. `tools/list` and other
protocol requests are not tool calls and are not recorded.

Each row stores who and how (your account, the token id and credential kind, the tool and the REST
operation it mirrors), the `result` (`succeeded`, `refused`, `invalid`, `error`, `interrupted`), a
machine `reason_code` for anything else (`invalid_arguments`, `unknown_tool`, `not_served`,
`not_found`, `tool_error`, `internal_error`, `cancelled`, `deadline_exceeded`), the duration and the
request id (the HTTP request-correlation id that also appears in the server logs).

**What is and is not stored.** Parameters and the response are reduced to an allow-listed summary
**before** storage, never at render time:

- stored: entity ids, counts, limits and offsets, dates, boolean flags, the **search query**, the
  names of the top-level fields a write supplied (never their values), the top-level keys a response
  returned, list lengths and paging counts;
- never stored: API tokens, auth headers, passwords, private or secret field values, note, activity
  or contact free text, attachment bytes, full response bodies or a full contact record, the text of
  an error message, or the name of an argument the tool does not declare (only a count).

The summaries are size-capped (the `params_truncated` / `response_truncated` flags say when a cap
applied) and the two columns are encrypted at rest with the same key as the other sensitive columns.
A tool author tags input fields with `audit:"id|count|date|flag|query"`; an untagged field is
recorded by name only.

**Reading it.** `GET /api/v1/mcp-calls` (filters `tool`, `result`, `since`, `until`, `limit`, `cursor`)
and `GET /api/v1/mcp-calls/{id}` return only the signed-in user's own rows. Another account's id is a
404, an admin gets no access to someone else's history, and there is no write or delete route.

**Retention.** Rows older than `MCP_CALL_RETENTION_DAYS` (default `90`; `0` keeps everything) are
purged by the daily `mcp_call_purge` job. Deleting the account deletes its history. The history is
**not** part of the account export bundle: it is an instance-local audit trail with its own
retention window, not portable user content.

## Testing

`backend/routes/mcp_e2e_sdk_client_test.go` (`TestMCPE2E_SDKClient`, issue #3404) is the end-to-end test:
the official MCP Go SDK **client** drives the real `routes.RegisterRoutes` router (rate limit,
`AuthMiddleware`, `RequireAPIScope("mcp")`) over a localhost `httptest` server with real API tokens and
the real migrated SQLite schema, under an injected clock. It pins the served tool list against the table
above, the credential and scope matrix, contact/note/activity round trips, `idempotency_key` replay and
conflict, stale `if_match`, blind-update preservation of private/secret data, sensitivity canaries
(including that `export_contact_markdown` never returns the secret tier), cross-account "not found" on
every id-taking tool, one masked call-history row per tool call, and invalid input leaving the session
usable. It runs in the ordinary backend suite:

```bash
cd backend && go test ./routes -run TestMCPE2E -count=1
```

## Availability

The MCP endpoint is a network surface, so it is **omitted in embedded mode** (the on-device, storage-only
deployment; ADR 0028). It is present whenever the server runs normally.

## Related

- [API reference](api-reference.html)
- [Architecture decision 0032 — MCP server](adrs/0032-mcp-server.md)
