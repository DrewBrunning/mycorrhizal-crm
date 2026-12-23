# ADR 0047: MCP write surface and agent audit

- **Status:** accepted — shipped in v1.9.0 (#3152; the MCP write surface and agent audit).
- **Date:** 2026-12-07
- **Decides:** issue #3152 Phase 0 (the MCP contract). Phase 1 is the correspondence test; Phase 2 is the
  call history; Phase 3 is the write surface below. Phase 4 (`QUERY`) is deferred to #3161; Phase 5
  (OAuth) is out of scope for v1.9.0.
- **Supersedes:** ADR 0032 decision 3 (the read-only tool set). ADR 0032 decisions 1, 2, 4 and 5
  (streamable HTTP, same-token auth, opt-in sensitivity, Go SDK) remain in force.
- **Related:** ADR 0006 (revision tokens), ADR 0008 (conditional writes), ADR 0010 (idempotency),
  ADR 0018 (atomic revision compare-and-swap), ADR 0035 (service boundary), ADR 0038 (reason codes),
  ADR 0046 (custom-field lifecycle), `docs/mcp.md`, `backend/openapi.yaml`,
  `backend/controllers/mcp_controller.go`, `backend/routes/routes.go`.

## Context

ADR 0032 shipped a deliberately small, read-only MCP surface: four tools, streamable HTTP at
`POST /mcp`, the same per-user API token as REST, opt-in `include_sensitive`, and no write tools. It
was the right first cut, and it produced two useful properties we should keep:

- every tool is a thin adapter over the same service/builder as its REST endpoint, so ownership and
  sensitivity filtering cannot drift;
- MCP has no separate authorization model. It runs as the token's owner, under the same scopes.

The gaps are now explicit. There is no record of what an assistant read, no write surface, and the
API/MCP correspondence is a convention rather than a test. A token with `include_sensitive: true` can
read sensitive data and leave no trace. This ADR accepts a read/write surface, but only with the audit
and symmetry work that make it safe.

The existing mechanics we must reuse rather than reinvent:

- **Scopes.** `mcp` gates the MCP route; `api:read` and `api:write` gate REST by HTTP method.
  `ApiToken.EffectiveScopes` and `RequireAPIScope` are the source of truth. There is no `mcp:write`
  scope today and this ADR does not add one.
- **Conditional writes.** `If-Match: <revision>` on `PUT`/`DELETE` for the five revision-bearing
  entities (Contact, Note, Activity, LifeEvent, Reminder), 412 with `expected_revision` on mismatch.
  The header is optional; no header preserves last-writer-wins (ADR 0008).
- **Idempotency.** `Idempotency-Key` on `POST`, claimed and replayed by middleware, keyed by
  `(user_id, key)` with a request fingerprint, stored response and terminal-unreplayable state
  (ADR 0010).
- **Write paths.** Contact writes already go through `services.SaveContact`; note and activity writes
  currently carry their logic in the controller and need a service boundary before MCP can share them.
- **Audit.** The audit trail is append-only and tamper-evident; domain writes record an entity event.
  It is not a substitute for MCP call history, which records reads and failures too.

## Decision

### 1. The 1.9.0 tool set

Read tools are unchanged:

| Tool | REST operation |
|---|---|
| `search_contacts` | `GET /api/v1/search` |
| `get_contact` | `GET /api/v1/contacts/:id/detail` |
| `list_timeline` | `GET /api/v1/contacts/:id/timeline` |
| `run_cadence_report` | `GET /api/v1/cadence-policies/overdue` |

Write tools:

| Tool | REST operation | Creates/replaces |
|---|---|---|
| `create_contact` | `createContact` | a contact |
| `update_contact` | `updateContact` | a contact (full replacement, with the sensitive-field preservation in §4) |
| `favourite_contact` | `favoriteContact` | a state toggle |
| `unfavourite_contact` | `unfavoriteContact` | a state toggle |
| `create_note` | `createContactNote` when `contact_id` is set, `createUnassignedNote` otherwise | a note |
| `update_note` | `updateNote` | a note |
| `create_activity` | `createActivity` | an activity |
| `update_activity` | `updateActivity` | an activity |

No delete, archive, merge, bulk, import, share, settings, reminder, entity, tag, image, field-definition
or attachment tool ships in 1.9.0. The write surface is deliberately additive/corrective: an assistant
can create and update records, not destroy them. Deletion remains a web/REST action.

`create_note` intentionally maps to two REST operations, selected by whether `contact_id` is present.
That is a single capability ("create a note, optionally attached to a contact"), not two tool
spellings. The correspondence registry in §6 allows a tool to name more than one operation as long as
each is documented and tested.

### 2. Authorization: `mcp` + `api:write`

- Every MCP request still requires the `mcp` scope. A CardDAV/CalDAV-only token is rejected exactly as
  today.
- A write tool additionally requires `api:write`. A token with only `mcp` can read but cannot write.
- No `mcp:write` scope. A separate MCP-only write grant would create a second write-authority model
  alongside `api:write`; the project's rule is that MCP has no separate authorization. The token UI
  should describe the combination clearly ("MCP access + write" or a preset) so an operator does not
  grant `api:write` by accident.
- The same ownership scoping, validation, 404-not-403 behaviour and sensitivity rules as REST. The MCP
  server never introduces a "forbidden" answer for another account's record.
- No global enablement flag. Token issuance is the switch: an instance that wants read-only assistants
  issues `mcp` tokens without `api:write`.

### 3. Write tools call the shared write services

The MCP handler is an adapter, not a second write path. Before the write tools ship:

- **Extract note and activity create/update into services** (or extend the existing service layer)
  so the REST controller and the MCP handler call the same function. Contact writes already use
  `services.SaveContact`; the MCP handler calls that, not a hand-rolled `db.Save`.
- **Extract the conditional-write check** into a shared helper that accepts the expected revision and
  the loaded row and returns the same `412 PRECONDITION_FAILED` shape as REST. The controller and the
  MCP wrapper both use it.
- **Extract idempotency claim/replay** into a reusable service used by the HTTP middleware and the
  MCP wrapper. The stored result is the tool result JSON, keyed by `(user_id, key)` with a fingerprint
  of `tool + canonical input`. A retry with the same key and input replays the result; a different
  input returns the same `422 IDEMPOTENCY_KEY_REUSED`; a pending claim returns the same
  `409 IDEMPOTENCY_IN_PROGRESS`; a terminal-unreplayable result returns
  `409 IDEMPOTENCY_RESULT_UNAVAILABLE`. Only a successful write is stored; a refusal, validation
  error or domain error deletes the pending claim so a corrected retry is allowed.
- **Do not use HTTP loopback.** Calling `/api/v1/...` from inside the MCP handler would re-enter auth,
  rate limiting and middleware for no benefit and would make the audit chain harder to reason about.
  Share the services.

The write tool input includes:

- the same JSON body as the REST operation (for contacts, `ContactRecordInput`);
- `idempotency_key` (string, optional) on creates;
- `if_match` (string or integer, optional) on updates, mapped to ADR 0008;
- `include_sensitive` (boolean, optional, default false) on all tools, controlling the **response
  projection** only. It does not grant a different write rule; the input is validated like REST.

The tool returns the same entity shape as its REST operation, projected with the caller's sensitivity
choice. Domain errors are MCP tool errors (`IsError: true`) carrying the REST `reason_code`,
`reason_params` and details, so an assistant can correct the call rather than guess.

### 4. Sensitive-field preservation on contact update

A full replacement is dangerous for an assistant that read the contact with
`include_sensitive: false`: the private/secret addresses, relationships or fields it did not see are
absent from the replacement, and a naive `PUT` would erase them. The project's no-silent-data-loss
rule applies here as much as it does to #3150.

`update_contact` therefore preserves hidden sensitive data server-side:

- Load the existing contact with **all** fields, regardless of the caller's read projection.
- Apply the submitted record through the normal contact update path.
- For every private/secret element that exists in the stored contact and has no counterpart in the
  submitted record, restore the stored element. Counterpart matching uses the stable element id for
  array elements (addresses, relationships, and other Card elements that carry one) and the field
  name for scalar sensitive values.
- A supplied sensitive element is applied normally. An omitted sensitive element is preserved.
- **MCP cannot delete a private/secret element in 1.9.0.** Deletion of a sensitive element requires
  the web/REST surface with explicit sensitive access. This is a deliberate limitation: it removes
  the "blind assistant erased a secret" failure without requiring the assistant to see every secret
  just to update a phone number.

This preservation is intentionally **separate** from CardDAV PUT's
(`models.PreserveSensitiveAddresses` and `models.MergePersonalInfoFromRemote`), which also serves the
subscription sync. The policies differ because the callers differ: a DAV client never saw a hidden
element, so on an id match the server copy wins; an MCP caller may have read with `include_sensitive`,
so on an id match the caller's copy wins. ID-less matching also differs (CardDAV: normalized address
line, and kind+value for personalInfo; MCP: full component list for addresses, no personalInfo
fallback). Merging the helpers would change one surface's behaviour, so they stay apart.
`controllers/sensitive_preservation_equivalence_test.go` (#3715) drives both surfaces end to end and
guards the outcomes they must share; each helper's doc comment states its own policy.

Notes and activities have no sensitivity tiers today. If they gain one, the same rule applies: an
update must preserve hidden elements rather than treat absence as deletion.

The call history (§5) records the write's field names and ids, never the values, so this protection is
not undermined by the audit.

### 5. MCP call history is a first-class audit surface

Add a `mcp_tool_calls` table. One row per tool invocation, including reads, writes, refusals, invalid
parameters, domain errors and interrupted calls.

| Column | Meaning |
|---|---|
| `id` | auto-increment primary key |
| `user_id` | owner; every read is scoped by it |
| `api_token_id` | the token used, nullable when the caller used a session credential |
| `credential_kind` | `api_token` or `session` |
| `tool` | tool name, indexed |
| `operation` | REST operation id(s) or the service operation name |
| `result` | `succeeded` \| `refused` \| `invalid` \| `error` \| `interrupted` |
| `reason_code` | the `apperrors` reason code when the result is not `succeeded` |
| `duration_ms` | wall-clock duration |
| `request_id` | the MCP JSON-RPC request id, nullable |
| `params` | encrypted, capped, **masked** parameter summary |
| `response` | encrypted, capped, **masked** response summary |
| `params_truncated`, `response_truncated` | whether the stored summary was capped |
| `created_at` | indexed for the retention purge |

**Masking is by allow-list, before storage, not at render time.** Store:

- ids, counts, limits/offsets, date ranges, tool name, operation, result, reason code, duration and
  credential kind;
- the search query, encrypted, because "what did the assistant search for" is the central audit
  question;
- for writes, the entity id, contact ids and the names of changed fields — never the values.

Never store tokens, auth headers, passwords, private or secret field values, note/activity/contact
free text, attachment bytes, full response bodies or a full `ContactRecord`. A `get_contact` call
records "contact 42, fields returned: name/email/phones, sensitive: false", not the record.

Retention: `MCP_CALL_RETENTION_DAYS`, default 90, `0` disables the purge. The existing retention job
pattern removes old rows. The table is user-scoped, but the history view is owner-only; an admin does
not get another user's assistant history through it.

Surfaces:

- **Web:** Settings → Security → Assistant activity. List (time, tool, result, duration), filters by
  tool/result/date, detail view of the masked summary. Five locales, keyboard and screen-reader
  labels, no sensitive values in the DOM.
- **API:** `GET /api/v1/mcp-calls` (cursor-paginated) and `GET /api/v1/mcp-calls/:id`, owner-scoped,
  read-only, documented in OpenAPI and covered by the authorization matrix. No write/delete route;
  retention is the only deletion path.
- **Android:** the token scope labels should describe `api:write` accurately; a call-history screen is
  a follow-up if the Android Settings surface exposes assistant activity. It is not a v1.9.0 blocker.

The call history is separate from the domain changelog. A successful write records both: the call
history row (what the assistant did) and the normal domain audit event (what changed), with the source
recorded as MCP and the token name attached where the changelog supports it.

### 6. A capability registry and a correspondence test (Phase 1)

Define one in-code registry of `ToolSpec` entries:

```
ToolSpec {
  Name          string
  Kind          read | write
  OperationIDs  []string      // OpenAPI operationId(s) this capability mirrors
  RequiredScope []string      // mcp; mcp + api:write for writes
  Input         reflect.Type  // schema source
  Output        reflect.Type
  Invoke        func(ctx, userID, token, input) (output, *apperrors.AppError)
}
```

The MCP server registers tools from this registry only. The test suite then enforces:

1. every `OperationID` exists in `backend/openapi.yaml` and resolves to the expected method/path;
2. every write spec requires `api:write` and every read spec does not;
3. every spec has an invocation test that injects a fake service and asserts the service was called
   with the owner and input (a handler that reaches for `*gorm.DB` instead cannot pass);
4. the tool input/output schema is the REST type or a documented mapping of it;
5. `docs/mcp.md`'s tool table matches the registry (generated or checked);
6. a deliberately mismatched spec fails the suite.

Phase 1 lands before any write tool is served. The registry can carry the write specs from the start,
with the server exposing them only once Phase 2 and Phase 3 are complete.

### 7. Sequencing and scope

1. **Phase 1:** registry + correspondence test; extract the shared service seams the test needs.
2. **Phase 2:** `mcp_tool_calls`, retention, Settings → Security, read API.
3. **Phase 3:** contact writes, then notes, then activities. Each write tool ships with idempotency,
   conditional-write, hidden-field-preservation and cross-account tests.
4. **Phase 4:** HTTP `QUERY` is deferred to #3161. Reasons: no client demand yet, caching/proxy
   semantics, and the read surface is already safe with GET.
5. **Phase 5:** OAuth is out of scope. Bearer tokens with scopes are sufficient for a self-hosted
   instance; revisit only if a hosted/consent flow is actually needed.

`POST /mcp` is currently classified in `conditional_write_matrix_test.go` as read-only. That
exemption must be replaced with a write-aware classification and tool-level tests; a stale `if_match`
must leave the row byte-identical. The authorization, ownership and sensitivity matrices need a row
or a tool-level equivalent for every new write capability.

## Consequences

- **The MCP server is no longer read-only.** The route, docs, token UI and conditional-write/audit tests
  must all reflect writes. A leaked `api:write` token now has a second write surface; the call history
  is the compensating control.
- **Note and activity controllers need a service boundary.** This is work, but it is the same boundary
  ADR 0035 already requires and it prevents REST/MCP drift. Contact writes already have it.
- **Idempotency and conditional writes become shared services.** The middleware keeps its HTTP
  behaviour; MCP stores tool results under the same claim. This is the only way to keep ADR 0010/0008
  semantics without a loopback request.
- **Hidden sensitive values are preserved but cannot be deleted through MCP.** That is a deliberate
  limitation, documented in the tool description. It is better than silent erasure.
- **Call history is intentionally lossy.** It records what was called, by which credential, with which
  ids/counts and with what result — not full prompts or responses. That is the privacy trade-off that
  makes it safe to keep for 90 days.
- **No delete tools means an assistant cannot clean up its own mistakes.** The user can delete in the
  web/REST surface. This is the conservative first step; deletes can be added later with a separate
  audit/confirmation design.
- **No new scope.** A token with `api:write` already has REST write authority; MCP does not widen it.
  Operators who want MCP-only writes cannot have them without also granting REST writes. That is
  acceptable for 1.9.0 and preserves one authorization model.
- **`QUERY` and OAuth remain open questions, recorded rather than half-built.** The next iteration can
  revisit them with real usage data.

## Rejected options

- **Stay read-only.** Safe, but leaves the audit gap and the product gap in #3152. The call history is
  worth shipping even if writes did not.
- **Separate `mcp:write` scope.** Least privilege on paper, but it creates a second write authority
  beside `api:write` and contradicts ADR 0032's "no separate authorization" principle.
- **Global write enable/disable flag.** A second configuration surface for no security gain over token
  scopes; operators already control which tokens carry `api:write`.
- **HTTP loopback to the REST API.** Re-enters auth/middleware, doubles the request path and makes
  audit/test behaviour harder to reason about. Share services instead.
- **Full request/response logging.** A privacy liability for a CRM. Masked summaries are enough to
  answer "what did the assistant do" without becoming a second copy of the data.
- **Require `include_sensitive: true` to update a contact.** The user's choice is to preserve hidden
  fields server-side, so an assistant can update a name without seeing secrets. Requiring sensitive
  read would expose more data than necessary.
- **Ship deletes in the first write surface.** Deletion is the highest-blast-radius operation and needs
  its own confirmation/audit design. Add it later if the use case is real.
- **OAuth now.** Adds an authorization-server surface, consent UI and token lifecycle for no current
  self-hosted need.
- **HTTP `QUERY` now.** No client demand; proxy/cache semantics need their own evaluation.

## Follow-ups

1. **Service extraction:** note/activity create/update services; shared conditional-write helper;
   shared idempotency claim/replay service; tests that REST and MCP call the same function.
2. **Registry + correspondence test:** `ToolSpec`, OpenAPI lookup, fake-service invocation tests,
   docs table check, deliberate mismatch test.
3. **Call history:** migration, model, retention config/job, masking/encryption, Settings → Security,
   `GET /api/v1/mcp-calls` and `:id`, authorization matrix, OpenAPI.
4. **Contact write tools:** create/update/favourite/unfavourite; sensitive-field preservation;
   idempotency; `if_match`; tool descriptions.
5. **Note/activity write tools:** create/update; optional contact association; idempotency; `if_match`.
6. **Documentation:** `docs/mcp.md` (read/write, scopes, safe-use rules), OpenAPI, token UI scope
   labels, help centre, changelog fragment.
7. **Android:** token scope labels; call-history screen if the Settings surface is extended.

Tests that must exist before the first write tool is served:

- every tool maps to a real OpenAPI operation and calls the shared service;
- a token with `mcp` but not `api:write` is refused on every write tool; a token with `api:write` but
  not `mcp` cannot reach `/mcp`;
- a successful create with an idempotency key replays the same result on retry; a different input
  returns 422; a pending claim returns 409; an ambiguous failure never duplicates;
- a stale `if_match` returns 412 and leaves the row byte-identical;
- a contact update that omits private/secret elements preserves them; supplying a changed sensitive
  element applies it; deletion of a sensitive element is refused/limited as documented;
- call history records success, refusal, invalid, error and interrupted calls; masks every planted
  secret; caps oversized payloads; is owner-scoped; purges after retention;
- cross-account ids return not found, never forbidden;
- tool descriptions and the docs table match the registry.
