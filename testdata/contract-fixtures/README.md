# Contract fixtures (issues #257 + #266)

Shared fixtures the web and Android contract suites parse against, generated
from `backend/openapi.yaml` — the OpenAPI spec is the single source of truth,
not hand-captured responses. Each pinned response's `example:` in the spec IS
the fixture, pretty-printed verbatim. See `/frontend/AGENTS.md` trap #8 for the
bug class (null-vs-absent, required-field crashes) this pins.

- `contacts-list.json` — `GET /api/v1/contacts` (the `200` response example)
- `contact-counts.json` — `GET /api/v1/contacts/counts`
- `contact-detail.json` — `GET /api/v1/contacts/:id/detail` (web-only fixture;
  Android's `ApiClient` has no method for this composite endpoint yet)
- `contact-merge-preview.json` — `POST /api/v1/contacts/merge/preview`, with a
  non-empty `not_carried` (issue #4446)
- `dashboard.json` — `GET /api/v1/dashboard`
- `contact-notes.json` — `GET /api/v1/contacts/:id/notes`
- `activities-list.json` — `GET /api/v1/activities`
- `contact-reminders.json` — `GET /api/v1/contacts/:id/reminders`
- `relationship-edges-list.json` — `GET /api/v1/relationship-edges`
- `life-events-list.json` — `GET /api/v1/life-events`
- `circles-list.json` — `GET /api/v1/circles`
- `tags-list.json` — `GET /api/v1/tags`
- `occasion-events-list.json` — `GET /api/v1/occasion-events`
- `health.json` / `health-embedded.json` — the two `GET /api/v1/health`
  capability examples (full server vs embedded deployment)
- `error-validation.json` — the `400` validation-error envelope
  (`PUT /api/v1/contacts/:id`)
- `error-lockout-429.json` — the account-lockout `429` body (`POST /api/v1/login`)
- `error-412.json` — the stale-`If-Match` `412` envelope
  (`PUT /api/v1/contacts/:id`)
- Search, graph, households and entities (issue #3508): `search.json`
  (`GET /search`), `graph.json` (`GET /graph`), `graph-connections.json`
  (`GET /graph/connections`), `households-list.json` (`GET /households`),
  `entities-list.json` (`GET /entities`)
- Reminders, notes, occasions, shares, system events, notification health and
  MCP calls (issue #3509), each pinned in both its populated and empty shape:
  `reminders-list.json`/`reminders-list-empty.json` (`GET /reminders`),
  `notes-list.json`/`notes-list-empty.json` (`GET /notes`),
  `occasions-upcoming.json`/`occasions-upcoming-empty.json`
  (`GET /occasions/upcoming`), `contact-shares-incoming.json`
  and `contact-shares-outgoing.json` (plus their `-empty` variants,
  `GET /contact-shares/incoming` and `GET /contact-shares/outgoing`),
  `system-events-list.json`/`system-events-list-empty.json`
  (`GET /admin/system-events`), `notification-health.json`
  and `notification-health-empty.json` (`GET /notifications/health`),
  `mcp-calls-list.json`/`mcp-calls-list-empty.json` (`GET /mcp-calls`)
- `carddav-sync-scope-preview.json` —
  `POST /api/v1/users/me/carddav-sync-scope/preview` (issue #4411)
- System status, contact subscriptions and household apply-address (issue
  #4460): `system-status.json` (`GET /admin/system-status`, with
  `storage.images`), `contact-subscriptions-list.json`
  (`GET /contact-subscriptions`), `household-apply-address-preview.json` and
  `household-apply-address-applied.json`
  (`POST /households/:id/apply-address`, dry run and confirming call), and
  `error-household-address-sensitive-source-409.json` (its `409`
  `household_address_sensitive_source` envelope)
- `manifest.json` — the generated index of every pinned fixture filename. It
  is not a response example; the web contract suite reads it to fail a
  generated fixture that has no consumer.

The field-level shape (required vs optional, nullability, enums) of these and
every other schema is also checked at compile time: `backend/cmd/gentsapi`
generates `frontend/src/generated/openapi.ts` from the same spec, and
`frontend/src/api/contractConformance.ts` pins the hand-written TS types to it.

Consumed directly by:
- `frontend/src/api/contractFixtures.test.ts` (via TS `import`, no copying)
- `android/core/network/src/test/kotlin/.../ContractFixtureTest.kt` (via a
  `resources.srcDirs` entry in `android/core/network/build.gradle.kts` pointing
  at this directory — one canonical copy, not a duplicate per client)

## Regenerating

When the backend response contract changes, edit the example in
`backend/openapi.yaml` (and the schema if the shape changed), then:

```bash
cd backend && go run ./cmd/gencontract
```

or `make gen-contract-fixtures` from the repo root. Review the fixture diff
before committing — these files are meant to change deliberately, not silently.

The drift test `backend/contract_fixtures_test.go` (`TestContractFixturesMatchSpec`)
enforces this workflow in CI: it regenerates from the spec in memory and fails
if the checked-in files are stale, so a spec example change without a
regeneration breaks the build with the exact command to re-run.

## Guarantees

- **Spec-derived, not captured:** the fixtures come from the spec's examples,
  so a backend change is one edit (the spec) plus one regeneration, and both
  client suites react to the same regenerated files.
- **Example↔schema consistency:** the spec's own validator
  (`backend/openapi_test.go`) and the generator both reject an example that
  does not fit its schema, so a fixture cannot silently drift from the
  documented contract.
