# Recorded Monica v4 responses (issue #3473)

These files are a **sanitized, synthesized recording** of the slice of the
Monica v4 REST API the client reads. No credentials, tokens, email addresses
or names from a real instance are present: identifiers and people are
invented, while the JSON envelope (`data` + `meta.current_page/last_page/total`,
denormalized `contactFields[].contact_field_type`, `information.dates`, ...)
follows Monica's documented v4 response shape.

**Provenance:** synthesized from the documented v4 shape. No live Monica v4
server was available in this environment, so this is explicitly not a capture
from a running instance. `client_recorded_test.go` serves these bytes through
an `httptest` server and asserts the client's parsed entity counts and paging
behaviour, so the committed shapes stay load-bearing.

Files:

- `contacts-page-1.json`, `contacts-page-2.json` — a two-page contact walk
  (`meta.last_page: 2`, `meta.total: 3`).
- `activities.json`, `notes.json`, `reminders.json`, `calls.json`,
  `tasks.json`, `gifts.json`, `debts.json` — one row each, used by
  `CountEntities`.
