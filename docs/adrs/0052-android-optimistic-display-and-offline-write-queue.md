# ADR 0052: Android optimistic display and an offline write queue

- **Status:** accepted for phase 1; phase 1 shipped in `v1.10.0` (tracker
  [#4332](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4332)). Phases 2 and 3 are
  directions, not accepted decisions: each needs its own approval, recorded here, before
  implementation.
- **Date:** 2026-12-27
- **Related:** ADR 0008 (conditional writes), ADR 0009 (REST conflict policy), ADR 0010
  (idempotency keys), ADR 0014 (app lock), ADR 0019 (SMS capture and its outbox), ADR 0028
  (server profiles), ADR 0038 (error reason codes), ADR 0048 (read-only offline caches), ADR 0050
  (what belongs in Settings).
- **Amends:** ADR 0048's "read-only" rule, for creating notes and activities only; ADR 0010's advice
  on `IDEMPOTENCY_RESULT_UNAVAILABLE`, for this queue. ADR 0048's rule that the cache is served only
  after a failed load stays in force unless phase 2 is approved.

## Context

Android is online-first. ADR 0048 made the offline caches read-only and left offline writes
undesigned. The maintainer has asked whether the app should show saved data optimistically from the
local cache and retry writes after network failures.

What exists today:

- A note or activity create is a plain `POST` with no `Idempotency-Key`
  (`ApiClient.createNote`, `createUnassignedNote`, and `createActivity` as called from
  `ActivityRepositoryImpl`). A failure returns to the form. If the server committed and the response
  was lost, pressing Save again creates a duplicate.
- `pending_interactions` is the only write queue. It holds detected calls and texts, sends each as
  an activity with a per-row key (`PendingInteractionRepositoryImpl`, `PendingInteractionFlusher`),
  evicts the oldest rows past a cap, drops a contact link that returns 404, and survives a session
  expiry tagged with its owner (`LocalDataCleaner.clearKeepingOutbox`).
- The server stores idempotency keys for `IDEMPOTENCY_KEY_RETENTION_HOURS` (default 24, set by the
  operator, `<= 0` keeps them forever), counted from the first claim. ADR 0010 chose that window for
  retries measured in minutes. After the purge, a repeated key is a new operation.
- Neither create has any other duplicate guard. Activity `external_ref` is de-duplicated only for
  GeoPulse stays.
- Notes and activities carry no sensitivity tier.

The dangerous case for a queue is therefore not "offline for a week". An item that never left the
device can be sent at any age. It is the item that **was sent, got no answer, and is retried after
the server has forgotten the key**. An item that was never sent cannot have been saved, and must
not be treated as doubtful however long it waited.

## Decision

Build the queue in phases, each shippable alone. Phase 1 is accepted for implementation. Phases 2
and 3 are directions that need separate approval first.

### Phase 1: queued creates for notes and activities

**Scope.** Creating a text note (assigned or unassigned) and creating an activity, on a `Remote`
profile. A create that carries photos stays online-only, because the upload needs a server ID and a
note with `awaiting_images` would be empty until it ran. Updates, deletes, contacts, reminders and
every other entity fail offline as they do today.

**One path, queue first.** Save writes a row to a new `pending_writes` table, then attempts it at
once if the device has a network. With no network, no send is attempted and `first_sent_at` stays
empty. Online, the row is gone before the user notices. There is no separate "online" path, so the
first attempt and every retry carry the same key and the same bytes, and process death cannot lose
the write.

**What the form does.** With no network, the form closes as soon as the row is committed and the
item shows as Pending. With a network, the form waits up to 5 seconds for the attempt:

- Sent, or stays pending: the form closes.
- Refused: the form stays open with its text and the error, as today, and the row is removed.
- No answer in 5 seconds: the form closes and the item shows as Pending. The attempt is not
  cancelled; it belongs to the queue, not the screen. A refusal that arrives later makes the item
  Failed.

**Storage.** `pending_writes` and `recovery_entries` (below) live in their own SQLCipher database,
not in `AppDatabase`. That database is a rebuildable cache and is treated as one: it has
`fallbackToDestructiveMigration`, `RoomDatabaseRecovery` deletes it when it cannot be opened, and a
session expiry clears every table and re-inserts the outbox from memory, so a crash in between loses
the rows. None of that is acceptable for the only copy of typed text. The new database:

- has hand-written migrations only and no destructive fallback;
- is never deleted because it failed to open. The file is kept, the user is told, and creates behave
  as they do today (online only, no queue) until it opens or the user chooses to delete it;
- is left alone by a session expiry, and is wiped with the cache on every full wipe, including a
  wipe that failed and is still owed;
- uses the existing passphrase store and is excluded from backup, like the cache.

ADR 0048 rejected a second *cache* database. This is not a cache.

Each row holds:

| Field | Purpose |
|---|---|
| `local_id` | Random UUID. The item's only identity until the server answers. |
| `owner_key` | `<profileId>:<userId>`, set when the row is created. |
| `server_url` | The server address the item was written for. |
| `contact_name` | The contact's name as last known, for display when the contact cannot be loaded. |
| `kind`, `path`, `body` | The request exactly as first serialized. |
| `idempotency_key` | Random UUID, set once. |
| `created_at`, `first_sent_at`, `attempts` | `first_sent_at` marks a request that may have reached the server. It is committed **before** transmission and cleared only as described below. |
| `key_window` | The key retention the server advertised when the item was first sent. |
| `state`, `failure_reason` | `pending`, `sending`, `failed` or `needs_review`. The reason is stored as a code (ADR 0038), not as text. |

The body is stored serialized because the server fingerprints method, path and bytes; rebuilding it
after an app update could turn a safe retry into `422 IDEMPOTENCY_KEY_REUSED`. The entry's date is
the one chosen when it was written, not when it was sent.

A row is claimed for sending, or opened for editing, with an atomic state change, so an item cannot
be edited while it is being sent. A row found in `sending` with no live attempt (the process died)
goes back to `pending` and keeps its `first_sent_at`.

**Temporary IDs.** `local_id` is never sent as an entity ID and never stored in `cached_notes` or
`cached_activities`, which are keyed by server IDs. Lists merge `pending_writes` for the current
owner and contact into what they show. On success, the returned entity is mirrored first and the
pending row deleted second. The two are in different databases, so a crash in between leaves the
row, and the retry replays the same entity. A pending item cannot be linked to, shared, given
photos, or opened as a server record, so nothing ever holds a reference that would need rewriting.

**Visible states.** A queued item appears in its list and contact timeline, marked:

- **Pending** — "Waiting to send". The default after any failure that can be retried.
- **Failed** — the server refused it; the reason is shown, with Try again, Edit and Discard. Try
  again sends the same body and key, for a cause that has since been fixed (a restored contact, for
  example). It is not offered for `422 IDEMPOTENCY_KEY_REUSED`.
- **Needs review** — the app cannot tell whether it was saved; the user is told so, with "Send
  again" (new key, may duplicate) and Discard, after checking the refreshed list.

The state is text and icon, not colour alone, and is announced by TalkBack. A count of unsent items
is shown on the Data destination, so an item on a contact nobody reopens is still found. A pending
item that has never been sent (empty `first_sent_at`) may be edited in place. Once sent, it can only
be retried or discarded, and editing a failed item creates a new body with a new key. Discard always
asks first and moves the item to the recovery list below; discarding a sent item does not undo a
write the server may already have made.

**Retry rules.** A WorkManager job with a network constraint drains the queue oldest first, under
the same session-transition lock the interaction flusher uses. One parked item does not block the
rest.

| Outcome | Result |
|---|---|
| 2xx whose body contains the created entity, including a replay | Sent: mirror the entity, remove the row. |
| 2xx without it, or a redirect | Stays pending and counts as sent; retry later. A Wi-Fi sign-in page or a proxy may have answered. |
| No network | Not attempted; stays pending and never sent. |
| Nothing transmitted (DNS failure, connection refused, TLS failure, server unreachable) | Stays pending; does not count as sent. |
| No response or timeout after transmission began, 5xx | Stays pending and counts as sent; retry with backoff, same key and body. |
| `409 IDEMPOTENCY_IN_PROGRESS` | Stays pending and counts as sent; retry later. |
| 429 | Stays pending; retry later. The refusal does not count as sent. |
| 401 | Stays pending; the normal refresh or expiry flow runs. The refusal does not count as sent. |
| `409 IDEMPOTENCY_RESULT_UNAVAILABLE` | Needs review. The server's claim may be for a write that committed or one that died first, so the app does not guess. ADR 0010 advises treating it as applied; for typed text that could be a silent loss. |
| Any other 4xx without the API's error envelope | Stays pending and counts as sent; retry later. A proxy may have answered, not the server. |
| Any other 4xx with the envelope, including a 404 contact and `422 IDEMPOTENCY_KEY_REUSED` | Failed. Except for the reused key, the refusal does not count as sent. |

**Repeated server errors.** After 20 attempts answered with a 5xx (the interaction outbox's limit,
`OUTBOX_MAX_ATTEMPTS`), the item stays Pending and queued but says that the server keeps failing, and
offers Try again and Discard. Unlike the interaction outbox it is not parked: background retries
continue at the longest backoff until it is sent or becomes Needs review. Without this, a server that
never purges its keys would leave the item on "Waiting to send" forever with no sign of a problem.
`attempts` counts only 5xx answers, so time spent offline never triggers the message.

A 404 for the contact does **not** silently unlink a note or activity the user wrote for that
person, unlike a detected call.

**What counts as sent.** `first_sent_at` is set when a request may have reached the server, so
that an item the server has certainly never processed stays safe to send at any age.

- It is committed before the call starts. A crash during the call therefore leaves the row marked
  sent, which is the safe direction.
- It is cleared afterwards only if this attempt certainly did not save anything **and** it was empty
  before the attempt. An earlier doubtful attempt is never erased by a later clean failure.
- "Certainly did not save" means either nothing was transmitted or the server itself refused the
  request: a 4xx with the API's error envelope, other than the two idempotency `409`s and
  `422 IDEMPOTENCY_KEY_REUSED`.
- "Nothing was transmitted" is read from an OkHttp `EventListener`: `requestHeadersStart` never
  fired during the whole call. The exception type is not enough, because OkHttp retries inside one
  call (other routes, a stale pooled connection), and the last error can be a connection failure
  after an earlier try had already written the request. If the listener cannot say, the row is sent.

**Key retention against long offline periods.**

- The server advertises its retention in `/health` (an additive field, for example
  `idempotency_retention_hours`; 0 means no purge). A server that does not advertise it gets no
  queueing: the app sends a key but fails back to the form as today.
- The app saves the last advertised value with the server profile and refreshes it on every
  successful `/health`. The capability store is in memory only, so without this an app restarted
  offline could not queue anything. The saved value is cleared when the profile's address changes.
- A row whose `first_sent_at` is empty may be sent at any age.
- The window for a row is the shorter of its `key_window` and the latest advertised value, so an
  operator lowering the retention cannot cause a duplicate. "No purge" counts as the longest.
- A row that has been sent is retried automatically only while `now - first_sent_at` is inside that
  window less a safety margin of one hour, or an eighth of the window if that is smaller.
  Past that it becomes **Needs review**: resending stops, and the row is kept until the user
  decides. It is never discarded or invalidated for its age, because it may be the only copy of
  what they typed.

For a Needs review item the app refreshes the contact's list (or unassigned notes) first. If an
entry with the same contact, text and date is there, the item says so and offers Discard beside
"Send again". **The app does not remove the row by itself.** A match does not prove it is the same
write: two "Call" activities on one day are ordinary, and an identical earlier entry would make the
app drop one that was never saved. No match proves nothing either, since the entry may have been
edited or deleted elsewhere, so the app still asks.

Device clock changes can move the window boundary; the margin absorbs ordinary drift, and a clock
that reads earlier than `first_sent_at` is treated as past the window.

**Bounds.** No silent eviction: these rows are the only copy of something the user typed. At a cap
(proposed: 200 unsent rows), a further offline save is refused with a message and the form keeps its
text. Rows are never expired by age.

**Possible losses are recorded and recoverable.** Whenever something the user captured leaves a
queue without the app knowing the server has it, a copy goes into a second table,
`recovery_entries`. For `pending_writes` this is the same transaction as the removal. The
interaction outbox stays in the cache database, so its copy is committed first and the row removed
second; a unique source ID on the entry stops a crash in between from recording it twice. Nothing
else writes to this table.

| Event | Recorded |
|---|---|
| The user discards a pending, failed or needs-review item | The full request. |
| A queued item cannot be read or decoded after an app update | What can be read, and the reason. |
| The interaction outbox evicts an unsent row past its cap | The call or text metadata it held. |
| The user discards unsent interactions, or a permanently failed one is removed | The same. |
| Phase 3: "Discard mine" on a conflict | The user's version. |

Each entry holds the owner, the reason, the time, the contact and its name as last known, the
content, and whether it may already have reached the server. One screen under **Data** lists the
unsent items and, below them, **Possible losses**. It is opened from the unsent count, and a
count-only indicator appears when the app adds an entry without the user acting. It is not in
Settings, which holds configuration only (ADR 0050 §6), and it adds no top-level destination. From
there the user can read it, copy the text, open the contact, **Save again** (the normal create form,
prefilled, with a new key and a duplicate warning if it may have been sent), and remove one entry or
all of them. Saving again does not remove the entry. Entries do not expire, and typed entries are
never evicted; interaction entries are capped (proposed: 500), and the screen says how many older
ones were dropped.

The list has the same owner check, encryption and logging rules as the queue. It is a record for the
user, not an application log: no content goes to logcat, crash reports or diagnostics.

Privacy wipes still win:

- **Sign out, profile switch, forgetting a server and account deletion** erase the list with
  everything else. When the user starts it in the app, the confirmation below comes first.
- **A different user signing in after an expiry** erases the previous owner's content. The app keeps
  only an owner key, a count and a date, outside the wiped database, and tells that owner on their
  next sign-in that items were removed. The content cannot be recovered. If the queue cannot be
  opened at that moment, the removal is still owed: it is retried at the next start and sign-in, and
  until it has run the queue is neither shown nor sent.

**Accepted gap: losing the app's data.** Uninstalling, "clear data", a lost Keystore key or a lost
phone removes unsent items and the recovery list with no copy elsewhere. This is not planned to be
fixed. The implementation says so in the user help and the retention document: an item that is
"Waiting to send" exists only on this phone.

**Sign out asks before it destroys anything.** There is one manual action, Sign out. It behaves as
today: it wipes the app's data and keeps biometric sign-in (ADR 0014). There is no separate "Lock"
action; the automatic app lock is unchanged.

If there are unsent items, unsent interactions or recovery entries, Sign out shows how many of each
and says they will be permanently deleted from this phone. It offers "Send now" (when online and
something can be sent) and Cancel. The destructive button works only after the user ticks that they
accept the loss. With nothing at risk, a plain confirmation is enough. The read cache is not counted: the server can
rebuild it. Every user-initiated path that wipes this data uses the same confirmation, including
signing out this device from the Sessions screen or the lock screen, switching profile, forgetting a
server, and choosing or adding another server on the login screen after a session expired. The
counts include rows kept for the expired session's owner. It shows counts and no content.

**Session, profile and sign-out.**

- Only rows whose `owner_key` matches the live session are shown or sent. Ownership is checked in
  the query, not in the UI.
- **Session expiry** keeps unsent rows, as for the interaction outbox. They return when the same
  user signs in to the same profile; a different user's sign-in to that profile deletes them. This
  is accepted as the cost of expiry.
- **A changed server address.** After an expiry the login screen can edit a profile's address in
  place; the profile ID stays the same, and the user ID can match on an unrelated server, where the
  queued contact ID may be someone else. An item whose `server_url` differs from the live address is
  therefore not sent and not shown on any contact. The unsent screen names both addresses and asks
  once for all such items: "Same server, new address" releases them and stores the new address.
  Otherwise the user can copy the text or discard them.
- **Sign out, profile switch, forgetting a server and account deletion** wipe them. Where the user
  initiates it, the confirmation above applies (ADR 0028's rule for the outbox, extended).
- A response that arrives after the session changed is dropped, not mirrored
  (`CacheSessionGuard`).
- Unsent rows must survive an app upgrade, which is why they have their own database (see Storage).

**Sensitivity and storage.** Note and activity text has no tier, so it is treated as private: it
lives only in the SQLCipher database described under Storage, never in WorkManager input data, logs,
crash breadcrumbs, analytics or notification text. Any notification about unsent items gives a count
only. The app lock (ADR 0014) still gates viewing; the background job may send while the app is
locked, as the interaction sync does now. A queued create for a contact does not change that
contact's own tier or what leaves the instance, because the server applies its rules when it
receives the write.

The implementation updates `docs/security/data-retention-lifecycle.md` for both new on-device
copies.

### Phase 2: cache-first display (direction, not accepted)

For surfaces whose mirror is complete (contacts, circles, and the ADR 0048 lists), show cached rows
immediately with a "Refreshing" indicator, then replace them with the live result. On a
connectivity-class failure the existing `SavedDataBanner` appears. On 401, 403 or 404 the cached
content is removed from the screen and from the mirror, and the error is shown.

This trades ADR 0048's guarantee that a deleted or revoked record is never shown after the server
says so for a brief flash of it before the answer arrives. It is separate from phase 1 so it can be
judged separately, and it does not gate the queue.

### Phase 3: queued updates and deletes (direction, not accepted)

Deferred until phase 1 has been used. The shape, to be confirmed then:

- Every queued `PUT` or `DELETE` sends `If-Match` with the revision the user was looking at. It is
  optional in the API (ADR 0008); it is mandatory for this queue.
- A `412` becomes a conflict state showing the server's version beside the user's, with "Keep mine"
  (resend against the new revision) and "Discard mine". No automatic merge and no silent overwrite
  (ADR 0009).
- A retry of an update that had in fact succeeded also returns `412`. If the server's row already
  equals the queued content, the item counts as sent.
- A `DELETE` that returns 404 is done.
- `Idempotency-Key` does not apply: it covers `POST` only (ADR 0010).
- Ordering between several queued changes to one record, and editing a record whose create is still
  pending, need their own rules.

## Consequences

- A note or activity written on a bad connection is no longer lost or retyped, and a double-tap or
  lost response no longer duplicates it while the key is retained.
- The user sees a new kind of item that is on this phone only. Other devices and the web do not have
  it until it is sent.
- Some ambiguous items need a human decision. This is preferred to a silent duplicate or loss.
- A small additive server change (the advertised retention) is required, with OpenAPI coverage.
  Older servers keep today's behaviour.
- Sign-out gains an explicit confirmation when work is unsent or the recovery list is not empty.
- Discarded text stays on the device until the user removes it from Possible losses.
- A device whose session is revoked remotely takes the expiry path, so unsent text stays on it,
  encrypted and hidden, until another user signs in or the app's data is cleared. The interaction
  outbox already behaves this way.
- The existing interaction outbox has the same retention exposure: an ambiguous send retried more
  than 24 hours later can create a second activity. It also has the changed-address exposure,
  through its matched contact ID. This ADR changes only one thing about that outbox: what it evicts
  or removes is recorded in Possible losses. The rest is follow-up work, which should use the same
  never-sent rule: an interaction that was never transmitted syncs at any age, and only one that may
  have reached the server is held back after the window.
- The app opens and migrates a second encrypted database, and every full wipe must cover both.
- Moving a server to a new address needs one confirmation if items were unsent at the time.
- Dashboard, search and other server-computed views do not include unsent items.

## Rejected options

- **Extend `pending_interactions` to hold notes and activities.** Its eviction of the oldest rows,
  its unlinking on 404 and its call-shaped columns are all wrong for text the user typed.
- **Keep the unsent rows in the cache database.** Saves a file and allows one transaction with the
  mirror, but every reset, recovery and expiry path of a rebuildable cache would then need an
  exception for them, and one missed path loses typed text.
- **Queue only after a network failure.** The first attempt then has to be keyed and persisted
  anyway to make the retry safe, and process death in between loses the write.
- **Write the pending item into the cache tables with a negative ID.** Every reader of those tables
  would have to know about fake IDs, and a mirror refresh would delete it.
- **Raise the server's default key retention to weeks.** It is operator-configurable, so the client
  cannot rely on it, and each row can hold a copy of the created entity (ADR 0010).
- **Client-assigned entity UUIDs with a server unique constraint.** This removes the retention
  problem for good and is the better answer if Needs review turns out to be common. It changes the
  create contract and ownership checks for both entities, so it is not worth it before phase 1
  shows the need.
- **Count every failed request as sent.** Simpler, but an ordinary offline spell or an unreachable
  server longer than the window would turn safe items into Needs review.
- **Clear a Needs review item automatically when a matching entry exists.** See the retention
  section: a false match loses a record.
- **A content-free loss log.** It says that something was lost but not what, so the user cannot
  check for it or restore it.
- **Keep the recovery list across sign-out.** It would leave one user's text on a handed-over
  device.
- **Keep each user's cache per server across another user's sign-in.** The device would hold several
  people's data, separated only by the app's own owner checks: they share one database key, and
  Android biometrics identify the phone's enrolled fingers, not which person. Data would also stay
  after a remote session revocation or a server-side account deletion until that user returned. The
  read cache is rebuildable, so retaining it prevents no loss. If erasing unsent items on another
  user's sign-in proves to be a real problem, the narrower option is to retain only unsent and
  recovery rows, encrypted under a per-owner key, after its own security review.
- **A separate "Lock" action that keeps the data and biometric sign-in.** A second choice beside
  Sign out adds a concept to explain; the explicit confirmation is what prevents accidental loss,
  and the automatic app lock already covers protecting an unattended phone.
- **Retry old ambiguous items anyway.** A silent duplicate is the thing ADR 0010 exists to prevent.
- **A general sync engine or local-first store.** A second source of truth, already rejected for
  remote profiles by ADR 0028.
- **Queue updates and deletes in the first release.** Conflict resolution is most of the work and
  most of the risk.

## Implementation notes

Tests for phase 1 must cover: same key and bytes across retries and process death; each row of the
outcome table; no send without a network; DNS, refused-connection, TLS and unreachable failures
leaving `first_sent_at` empty; a failure after `requestHeadersStart`, including one followed by
OkHttp's own retry ending in a connection error, leaving it set; a clean failure not clearing an
earlier doubtful attempt; process death mid-call leaving it set; a never-sent row sent after the
window; both sides of the retention window with an injected clock; a matching server entry not
removing a Needs review row; a 2xx without the entity, a redirect and a 4xx without the envelope not
removing or failing the row; the 20th 5xx answer showing the message while
retries continue, and offline time not counting towards it; Try again; the form's three results around the 5-second limit; a row
left in `sending`; queueing after an offline restart, and a retention lowered after the first send;
an item written for another server address not being sent until confirmed; a crash between mirroring
and deleting; the queue database surviving a session expiry, a cache rebuild and a failed open;
every recording event writing its recovery entry with the
removal (before it, and only once, for the interaction outbox); Save again; removing
one and all entries; owner isolation and wipes of the recovery list; the confirmation on each wiping
entry point, including the login screen after an expiry, with and without data at risk, including
that the destructive button is disabled until the loss is accepted; owner isolation across expiry, a
different user and a profile switch; wipe on sign-out; no queued text in logs or worker data; the
migrations of the queue database; and the three visible states in all locales with TalkBack labels.
