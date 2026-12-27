# ADR 0048: Android offline reads for notes, occasions and gifts

- **Status:** accepted as a design only — implementation is tracked in #3361 (target v1.10.0) and is not shipped in v1.9.0.
- **Date:** 2026-12-07
- **Decides:** issue #2802. This ADR is the design pass; implementation is a v1.10.0 target, not
  v1.9.0 code.
- **Related:** ADR 0004 (soft vs hard delete), ADR 0014 (local app lock and biometric resume),
  ADR 0026 (occasions events), ADR 0028 (local-only Android mode and server profiles),
  ADR 0042 (standing shares), ADR 0043 (reusable entities), `android/core/data` Room mirror,
  `SavedDataBanner` (issue #2629), contact/circle offline reads (#2748, #2800).
- **Amended:** 2026-12-27 by ADR 0052: creating a text note or an activity may be queued offline. The
  caches themselves stay read-only, every other write stays online-only, and the fallback rule in §3
  is unchanged.

## Context

Android is online-first. Contacts and circles already have a real offline read path: the repository
writes the server response into the Room mirror on success and, on a connectivity-class failure only,
serves the cached row/list with a `servedFromCache` flag. The screen shows the shared
`SavedDataBanner` ("Showing saved data" + Retry) when the refresh failed and the rows came from the
mirror. A 404/403/validation error never falls back: stale data for a deleted record would be worse
than the error.

The remaining lists are not there yet:

- **Notes.** `cached_notes` stores only `id`, `content` and `date`. It has no `contact_id`, so a
  contact timeline cannot filter it, and no `uuid`, `revision` or `updated_at`, so it cannot be kept
  in sync or used for a conditional write. The mirror is written but never read back as a real list.
- **Occasions.** `cached_occasion_events` stores the event row but deliberately not attendees. The
  event detail fetches attendees on demand. An offline event list can render titles/dates, but an
  offline event detail cannot show who is invited, which is the part users need.
- **Gifts.** `cached_gifts` stores status, occasion and description, but not `url`, `notes`, `date`,
  `value_cents`, `currency`, `life_event_id` or `activity_id`. It is a lossy mirror, not the gift
  list.
- **Entities and shares.** Entities are online-only by ADR 0043; shares are online-only by ADR 0042.
  A "saved data" banner on either surface would be false, and this ADR does not add one.

The storage and privacy foundations are already in place:

- the whole Room mirror is SQLCipher-encrypted (issue #385), with the passphrase held in the existing
  passphrase store;
- `allowBackup=false`; the mirror is wiped on logout and on a server-profile switch
  (`LocalDataCleaner`/`clearAllTables`);
- the app lock (ADR 0014) gates access to a resumable session, including a local profile;
- the Room schema is exported and migrated by hand; `fallbackToDestructiveMigration` is not the
  contract for data a user can see offline.

The design goal is narrow: **the list/detail screens for notes, occasions (with attendees) and gifts
should show the last successfully fetched data when the network is unavailable, with an honest
saved-data banner and a Retry that replaces it with fresh data.** It is not offline-first editing and
not a second source of truth.

## Decision

### 1. Scope: three surfaces, read-only

| Surface | Cached | Not cached |
|---|---|---|
| Notes | the notes the app has fetched: unassigned notes from `GET /notes` and contact-scoped notes from the contact note list | note image bytes; note attachments |
| Occasions | occasion events plus their attendees (entity id, contact id, display name, RSVP) | invitee suggestions; obligation rules; calendar-sync links |
| Gifts | the gift list rows (`GET /gifts`), all fields the API returns | gift images/attachments (none today); shopping-list computations that need other live data |

Contacts and circles keep their existing cache. Entities and shares remain online-only; their screens
must not show `SavedDataBanner` unless a real cache is added in a later ADR.

The cached surfaces are **read-only**. There is no offline write queue, no optimistic local edit and
no conflict merge for notes, occasions or gifts in this design. A write while offline fails with the
normal error; the existing `pending_interactions` outbox is not extended to these entities.

### 2. What is mirrored

**Notes** (`cached_notes`) gain:

- `uuid` (stable bundle/share identity), `contact_id` (nullable), `revision`, `updated_at`;
- the existing `content`, `date`, `deleted` stay.

`contact_id` lets the contact timeline filter cached notes; the Notes screen can show unassigned notes
(`contact_id IS NULL`) and a contact can show its cached notes. A note fetched through one path is
available to the other.

**Occasion events** (`cached_occasion_events`) already have `title`, `starts_at`, `ends_at`,
`location`, `sensitivity`, `notes`, `updated_at` and `deleted`. Add a child table
`cached_occasion_event_attendees`:

- `id` (attendee row id), `event_id`, `entity_id`, `contact_id` (nullable), `contact_name` (snapshot
  for offline display), `rsvp`;
- unique `(event_id, entity_id)`;
- cascade delete when the event row is removed by a full-resync. Attendees are part of the event
  aggregate, not a separate cached list.

Because the event list endpoint does not include attendees today, the server adds an **additive
expansion**: `GET /api/v1/occasion-events?include=attendees` returns the same event rows with an
`attendees` array per event. The Android cache uses it during a list refresh. The default response is
unchanged; the OpenAPI change is additive and the authorization matrix row is unchanged. An older
server that does not know the parameter returns the list without attendees; the client keeps each
event's roster marked unknown (the detail screen says attendees need a connection) until that event
is opened online, because event detail always includes attendees. The server capability gate
(`ServerCapabilities`) decides whether the parameter is sent; whether a roster is known is decided
from the response itself, since an unknown server version is assumed to support it.

Why not fetch each event's detail to get attendees? That is N+1 requests for a list refresh and makes
the offline cache dependent on opening every event. The expansion is one request for the page the
client already downloads.

**Gifts** (`cached_gifts`) gain the full server shape: `url`, `notes`, `date`, `value_cents`,
`currency`, `life_event_id`, `activity_id`, in addition to the existing `id`, `entity_id`, `status`,
`occasion`, `description`, `updated_at`, `deleted`. The fields are encrypted at rest on the server;
on the client they live only in the SQLCipher Room file.

### 3. Refresh and fallback are explicit

For each surface, the repository follows the contact/circle pattern:

1. Fetch the live list/detail.
2. On success, mirror the rows. Rows that are gone are removed only after `next_cursor` has been
   followed to the end; if a later page fails or a cursor repeats, nothing is removed. The notes
   screens page as the user scrolls, so their removal happens when the last page is reached.
   Occasion events are updated in place (never replaced, which would cascade their attendees), and
   an event's roster is replaced only when the response carries it. A successful refresh clears the
   saved-data flag.
3. On failure, only a connectivity-class error may serve the cache. The existing
   `canServeSavedData()` classification is the gate, one rule for every cached screen: network,
   timeout, unknown and server (5xx) errors may serve saved data. A 401, 403, 404 or validation
   error never does.
4. When cached rows are served, return a `servedFromCache` flag (or a small result wrapper). The
   ViewModel exposes `showingSavedData` and `lastSyncedAt`; the screen shows the shared
   `SavedDataBanner`.
5. Retry re-runs the live load. If it succeeds, the cache and banner update; if it fails, the banner
   stays and the cached content remains.

An empty cache plus a failed live load is the normal `ErrorState` with Retry, never a false "no
notes/events/gifts" empty state.

Full-resync replacement is deliberate: it makes server-side deletes disappear offline without a
separate tombstone merge, and it keeps the list ordering identical to the server. The `?since=`
change facility can optimize later; it is not required for the first read path.

### 4. Staleness is visible, not guessed

Add a small `cache_sync_state` Room table keyed by surface and scope, so that loading one
contact's rows never marks a whole surface as just synced:

- `surface` (notes, occasion_events, gifts), `scope` (all, unfiled, one contact or entity),
  `last_synced_at`, `last_attempt_at`, `last_result`, `row_count`, `approx_bytes`;
- stamped only for the scope whose list completed; a wider scope may count for a narrower one,
  never the reverse;
- an event's roster carries its own time (`rosterSyncedAt` on the event row); no time means the
  roster is unknown, which is not the same as an empty one;
- read by the repository when it serves from cache.

Extend `SavedDataBanner` with an optional `lastSyncedAt` (or a subtitle) so the same component can
say "Showing saved data" and, where a timestamp exists, "Last updated 2 days ago". Existing callers
keep the current single-line banner; the new surfaces opt in. The banner remains polite-live for
screen readers. The timestamp is informational; the app does not silently claim freshness.

There is no background prefetch in this design. The cache is refreshed when the user loads the screen
or taps Retry. A future WorkManager prefetch can reuse the same repository path without changing the
cache contract.

### 5. Sensitivity and local storage

- The Room mirror is SQLCipher-encrypted. All three surfaces may cache `normal`, `private` and
  `secret` fields **only** in that encrypted database. No plaintext sidecar, log line, analytics
  event, notification body or crash-report breadcrumb may contain them.
- Occasion-event `notes` are encrypted at rest on the server; the client receives them over TLS and
  stores them only in SQLCipher. Gift `occasion`, `description` and `notes` are in the same category.
- The saved-data banner and any empty/error copy never include a sensitive value. A cached private or
  secret event/gift is listed with the same row content the user sees when online; the screen does
  not add a "cached secret" badge that could leak the tier.
- Sign-out and profile switch wipe the new tables through the existing `clearAllTables` path. The
  cache is not restored from Android backup (`allowBackup=false`). App lock (ADR 0014) remains the
  gate before any cached screen is shown.
- If a future export/share path reads the cache, it must apply the same sensitivity filtering as the
  online surface. The cache is not an export source.

### 6. Size and eviction

The first implementation mirrors the full result set for each surface. Personal CRM data is small
(thousands of rows, not millions), and a partial mirror is worse than a slightly larger encrypted
file: a user who sees "Showing saved data" assumes the list is the list, not a truncated window.

- Record row counts/approximate bytes in `cache_sync_state` and expose them in diagnostics.
- Set a documented soft budget per surface (for example, notes 10,000 rows, occasion events 2,000,
  gifts 5,000). Reaching it is a signal to revisit eviction, not a reason to silently drop rows.
- Do **not** add time-window or LRU eviction in the first implementation. If a real account exceeds
  the budget, the follow-up must add a partial-cache state ("some older items are not available
  offline") and a user-visible explanation; until then, keep the full mirror.
- The Room file is already encrypted; size growth is bounded by the account's own data. A future
  eviction design belongs in its own ADR because it changes what "offline" promises.

### 7. Migration and schema

- Bump the Room schema version once for all three surfaces.
- Hand-written migrations (not destructive fallback) for:
  - `cached_notes`: add `uuid`, `contact_id`, `revision`, `updated_at` (nullable/defaulted where an
    old row has no value);
  - `cached_occasion_event_attendees`: new table + unique index + event FK/cascade;
  - `cached_gifts`: add `url`, `notes`, `date`, `value_cents`, `currency`, `life_event_id`,
    `activity_id`;
  - `cache_sync_state`: new table.
- A migration test opens the previous schema version with representative rows, migrates, and asserts
  the rows survive and the new columns/tables exist.
- `AppDatabase` exports the new schema; the schema-version ratchet and the Room migration test suite
  stay green.
- `LocalDataCleaner.clearAllTables` covers the new tables automatically (it clears the database), but
  add a test that the new surfaces are empty after sign-out/profile switch.

### 8. Repository, ViewModel and UI contract

- Extend the existing repository seams (`NoteRepository`, the occasion/event repository, the gift
  repository) rather than adding a parallel data layer.
- Each cached read returns enough for the ViewModel to distinguish live, cached and error states.
  Avoid a nullable "maybe stale" flag inferred from timestamps.
- Screens show `SavedDataBanner` above the list/detail when `showingSavedData`, with Retry wired to
  the same load. The occasion detail shows cached attendees; if the server capability is absent,
  show the event with an attendees-unavailable note instead of an empty attendee list.
- Android strings for "Saved data", "Last updated", "Attendees unavailable offline" and Retry are
  added in all five locales; TalkBack reads the banner and the attendee state.
- The Notes screen filters by `contact_id`; contact timelines can use the same cached notes when the
  contact detail is cached, but a contact never opened on this device may still have an online-only
  timeline. The screen must not claim the timeline is cached when it is not.

### 9. Tests

- Repository: success writes/updates the mirror; connectivity failure serves cached rows with
  `servedFromCache`; 404/403/validation never serves cache; Retry success replaces the cache and
  clears the flag; an empty cache plus failure shows the error, not an empty state.
- Notes: a contact-scoped note and an unassigned note both round-trip; a note moved between contacts
  updates `contact_id`; deleted notes disappear on full-resync.
- Occasions: event + attendees cache together; attendee RSVP update is reflected on refresh; deleted
  event removes attendees; older server without `include=attendees` caches events and marks
  attendees unavailable.
- Gifts: every cached field round-trips (especially encrypted `occasion`/`description`/`notes`,
  `url`, `date`, `value_cents`, `currency`, links).
- Room: previous-version migration test per surface; sign-out/profile-switch wipe; SQLCipher open
  remains enforced.
- UI: `SavedDataBanner` with Retry and last-synced label; no banner on a live load; no banner on a
  404; TalkBack semantics; five locales; 44px tap targets.
- No cached value appears in logs; a planted secret in a note/gift/event is not in any plaintext
  file when the mirror is inspected.

## Consequences

- **The offline promise becomes honest for three more surfaces.** Users can read notes, occasions and
  gifts on a flaky connection, with a visible "saved data" state and a timestamp.
- **Occasions need an additive server expansion.** `?include=attendees` is a small backend change,
  but it is real work and needs OpenAPI/authorization/docs coverage. Older servers degrade to
  events-only cache; the client must negotiate rather than assume.
- **The Room schema grows.** More columns/tables, a migration per surface, and a larger encrypted
  file. The migration tests and sign-out wipe are mandatory.
- **No offline writes.** An offline edit still fails. That is deliberate: the write/conflict story
  for notes/occasions/gifts is not designed here, and the existing interaction outbox is not a
  general queue.
- **No eviction in v1.** A very large account could grow the mirror. The soft budget and diagnostics
  make that visible; a future partial-cache design is the honest fix, not silent truncation.
- **Sensitivity depends on SQLCipher and app lock.** The cache is only as safe as the device's
  SQLCipher passphrase and the lock gate. A rooted/unlocked device is outside the app's threat model,
  as it already is for contacts/circles.
- **Entities and shares stay online-only.** A user who expects them offline will still see the
  network error; the app must not imply otherwise.

## Rejected options

- **Reuse the existing lossy caches.** Showing a saved-data banner over notes without `contact_id`,
  events without attendees, or gifts without their fields would be false. Complete the mirrors first.
- **Cache entities and shares too.** ADR 0043 and ADR 0042 make them online-only; adding caches is a
  separate decision with its own sharing/sensitivity questions.
- **Offline write queue for these surfaces.** A queue needs conflict resolution, idempotency and a
  user-visible pending state. That is a different feature and not needed for read continuity.
- **LRU/time-window eviction now.** It silently makes "Showing saved data" partial. If eviction is
  needed, it must come with a partial-cache UI and its own ADR.
- **Per-event detail fetches to collect attendees.** N+1 on every list refresh; the additive
  `include=attendees` expansion is cheaper and keeps the cache complete.
- **Background prefetch in this design.** It adds scheduling/battery questions before the read path
  exists. Reuse the repository path later if prefetch is wanted.
- **A second cache database.** The existing SQLCipher Room mirror already has the encryption,
  migration and wipe machinery; a parallel store would duplicate all of it.

## Follow-ups

Implementation issues after this ADR is accepted, targeting v1.10.0:

1. **Schema/migration:** notes columns, attendee table, gift columns, `cache_sync_state`, Room version
   bump, migration tests, sign-out wipe test.
2. **Notes read path:** repository cache/fallback, `contact_id` filtering, Notes screen banner/Retry.
3. **Occasions read path:** `?include=attendees` backend expansion + capability, event/attendee cache,
   detail banner/Retry, attendees-unavailable state.
4. **Gifts read path:** full-field cache, gift list banner/Retry.
5. **Shared UI:** optional `lastSyncedAt` on `SavedDataBanner`; five-locale strings; TalkBack tests.
6. **Diagnostics:** row counts/bytes per surface; soft budget documentation.
7. **Docs/changelog:** data model/help centre, Android offline-read notes, changelog fragment.

Out of scope for this ADR: offline writes, entity/share caches, background prefetch, attachment bytes,
and a general sync engine.
