# Recorded Meerkat v1.7 responses (issue #3473)

These files are a **sanitized, synthesized recording** of the slice of the
Meerkat v1.7 REST API the snapshot client reads. People, identifiers and
addresses are invented; the JSON shape follows Meerkat's documented v1.7
responses (`{contacts:[...], total:N}`, capitalised `ID`/`CreatedAt`, the
`includes` preloaded `relationships`/`notes`/`activities`/`reminders`).

**Provenance:** synthesized from the documented v1.7 shape. No live Meerkat
server was available in this environment, so this is explicitly not a capture
from a running instance. `snapshot_recorded_test.go` serves these bytes through
an `httptest` server and asserts the client's parsed entity counts, the
pagination query it sends, and the end-of-walk behaviour.

Files:

- `me.json` — `GET /api/v1/users/me`.
- `contacts-page-1.json` — one page of three contacts (`total: 3`) with the
  relationship/note/activity/reminder includes the importer consumes.
