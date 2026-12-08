---
title: MCP Server
parent: Integrations
nav_order: 2
---

# MCP Server

Mycorrhizal CRM exposes a read-only [Model Context Protocol](https://modelcontextprotocol.io) server so an
external AI assistant (Claude, Cursor, and similar) can read your CRM data. The endpoint is the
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

Create and revoke tokens under **Settings → API Tokens**. The endpoint runs behind the same
`AuthMiddleware`, rate limit and CORS policy as `/api/v1`, and every tool runs as the credential's owner.

| Credential | Result |
|---|---|
| Full-scope API token as `Authorization: Bearer mycorrhizal_...` | accepted |
| A browser session (the `auth_token` cookie, or a session JWT as a bearer token) | accepted, exactly as on `/api/v1` — the cookie takes precedence over an `Authorization` header when both are sent |
| CardDAV-scoped API token | rejected, `403` |
| HTTP Basic credential | rejected, `401` (the header must start with `Bearer `) |
| No credential, or an expired/revoked token | rejected, `401` |

An MCP client should use a dedicated full-scope API token so it can be revoked on its own.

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
| `create_contact` | write | planned | `createContact` |
| `update_contact` | write | planned | `updateContact` |
| `favourite_contact` | write | planned | `favoriteContact` |
| `unfavourite_contact` | write | planned | `unfavoriteContact` |
| `create_note` | write | planned | `createContactNote`, `createUnassignedNote` |
| `update_note` | write | planned | `updateNote` |
| `create_activity` | write | planned | `createActivity` |
| `update_activity` | write | planned | `updateActivity` |

The five served tools are read-only and match `GET /api/v1/search`, `/contacts/:id/detail`,
`/contacts/:id/timeline`, `/cadence-policies/overdue` and `/contacts/:id/export.md`. Write tools will require the `api:write` scope
as well as `mcp` when they ship.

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

## Availability

The MCP endpoint is a network surface, so it is **omitted in embedded mode** (the on-device, storage-only
deployment; ADR 0028). It is present whenever the server runs normally.

## Related

- [API reference](api-reference.html)
- [Architecture decision 0032 — MCP server](adrs/0032-mcp-server.md)
