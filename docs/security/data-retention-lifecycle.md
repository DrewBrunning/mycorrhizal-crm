# Data retention & deletion lifecycle

The answer to "where does every copy of this piece of data live, and when does the last one go away?"
for every data type this app produces. `docs/security/asvs-l2.md` V8.3.8/V8.3.2 cite into this doc rather
than re-deriving the same evidence; `docs/security/threat-model.md` covers what "compromised" means for
each asset, not how long it survives.

| | |
|---|---|
| **Last updated** | 2026-10-02 (issues [#414](https://github.com/DrewBrunning/mycorrhizal-crm/issues/414), [#420](https://github.com/DrewBrunning/mycorrhizal-crm/issues/420), [#424](https://github.com/DrewBrunning/mycorrhizal-crm/issues/424), [#622](https://github.com/DrewBrunning/mycorrhizal-crm/issues/622), [#391](https://github.com/DrewBrunning/mycorrhizal-crm/issues/391), [#389](https://github.com/DrewBrunning/mycorrhizal-crm/issues/389), [#651](https://github.com/DrewBrunning/mycorrhizal-crm/issues/651), [#351](https://github.com/DrewBrunning/mycorrhizal-crm/issues/351), [#353](https://github.com/DrewBrunning/mycorrhizal-crm/issues/353), [#549](https://github.com/DrewBrunning/mycorrhizal-crm/issues/549), [#505](https://github.com/DrewBrunning/mycorrhizal-crm/issues/505), [#721](https://github.com/DrewBrunning/mycorrhizal-crm/issues/721), [#722](https://github.com/DrewBrunning/mycorrhizal-crm/issues/722), [#723](https://github.com/DrewBrunning/mycorrhizal-crm/issues/723), [#978](https://github.com/DrewBrunning/mycorrhizal-crm/issues/978), [#694](https://github.com/DrewBrunning/mycorrhizal-crm/issues/694)) |
| **Scope** | Backend (Go/Gin + SQLite), CardDAV/CalDAV (server role), Android client, browser/frontend, operator backups. |
| **Companion docs** | `docs/security/pii-inventory.md` (the *minimization* lens — should each store exist, and is it more/kept-longer than needed), `docs/security/asvs-l2.md` V8 (Data Protection), `docs/deployment.md` (Backups section — the authoritative backup/restore runbook), `docs/security/masvs-l1.md` (Android storage controls). |

Every row below answers the same four questions from the issue: **where** it's stored and who can reach
it, **how long** it's retained, **how** deletion happens and whether it propagates to other copies, and
**whether it survives in backups**.

## The pattern this doc mostly confirms, not invents

[backend/AGENTS.md](../../backend/AGENTS.md#trap-7) trap #7 already fixes the *policy* per model (soft-delete for
user-authored content, hard-delete for edge/join rows), and the T26 purge job
(`backend/services/purge_service.go`) already hard-deletes soft-deleted rows past a retention window.
What follows enumerates every *copy* of the data — not just the primary table row — and checks each one
against the same four questions. Most rows below turn out to already be correct, wired years before this
doc; a handful of genuine gaps are called out explicitly in [Known gaps](#known-gaps).

## 1. Primary application data (user-authored content)

`Contact`, `Note`, `Activity`, `Reminder`, `LifeEvent`, `Preference`, `CadencePolicy`,
`DataDecayPolicy` (issue #352 — same opt-in, per-contact, soft-deleting shape as `CadencePolicy`),
`ConversationAgenda`, `Gift`, `OccasionObligation`, `OccasionEvent`, `LinkFieldType`, `SavedContactView`,
`CalendarSubscription`/`ContactSubscription`,
`ImmichConfig`/`PaperlessConfig`/`GeoPulseConfig`/`SeafileConfig`/`WebDAVConfig`, `Webhook`, `ReminderCompletion`,
`Attachment` (metadata row only), `ActivityImage`, `NoteImage` and `ContactImage` (metadata rows; bytes in §5) — see [§5](#5-attachments--profile-photos-files-on-disk).

- **Where / who**: `mycorrhizal.db`, scoped by `user_id` in every query (backend/AGENTS.md trap #5). Reachable
  only via the authenticated owner's API session.
- **Retention**: live until the user deletes it; soft-deleted (`deleted_at` set) for
  `DELETED_RETENTION_DAYS` (default 30, `config.Config.DeleteRetentionDays`) as an undo window (audit `Undo`,
  `audit_controller.go`) and a sync tombstone (T17 `?since=` feed). A non-positive value disables the
  purge (`DELETED_RETENTION_DAYS=0` is the documented "keep soft-deleted rows forever" value); a
  negative value is rejected at startup (`config.Validate`).
- **Deletion / propagation**: `DeleteContact` (`backend/controllers/contact_controller.go:829-886`)
  cascades every dependent row via `services.DeleteContactAssociations`
  (`backend/controllers/contact_controller.go:686+`) inside one transaction; `DeleteUser`
  (`backend/controllers/admin_user_controller.go`) does the account-wide equivalent. After the retention
  window, `PurgeSoftDeletedRows` (`backend/services/purge_service.go:119-243`) hard-deletes the row and
  its remaining edge references, run daily by cron and on-demand via the admin `TriggerPurge` endpoint
  (`admin_user_controller.go:37-42`). The list covers every soft-deletable user-authored entity —
  including the integration configs and the token-bearing `LinkFieldType`/subscription rows that issue
  [#978](https://github.com/DrewBrunning/mycorrhizal-crm/issues/978) found omitted, and the occasion
  obligations/events, webhooks and reminder completions that
  [#1310](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1310) found omitted (a deleted
  contact's obligations previously outlived it as orphans). It is no longer a hand-kept promise:
  `backend/services/purge_completeness_test.go` derives every table with a `deleted_at` column from the
  migrated schema and fails unless it is purged or excluded with a written reason (`users`,
  `api_tokens`, `device_grants`, `notification_configs`, `job_executions`, `webhook_deliveries`). A `?since=` cursor
  older than the window gets `410 Gone`
  (`controllers/helpers.go:360-370`) — deliberately the *same* `DeleteRetentionDays` config the purge job
  reads, so a client can never observe a tombstone gap; propagation to CardDAV/CalDAV and the Android
  mirror is covered in §7/§8, both of which key off this same soft-delete state.
- **Purge is owner-scoped (issue [#1351](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1351))**:
  `vcard_uid` is unique only per user and only among live contacts, so the purge's VCardUID-keyed
  edge/config cleanups (`purgeContactUIDCleanups` in `backend/services/purge_service.go`) delete a row
  only when *that row's own user* has a purge-eligible contact with the UID **and** no live or
  still-in-retention contact with it. Another user's same-UID contact (two accounts importing the same
  card, an account bundle imported into a second account) and the same user's re-created same-UID
  contact therefore keep their data; before the fix a purge silently hard-deleted both. Data already lost
  to that bug cannot be recovered. Pinned per table by
  `backend/services/purge_user_scope_test.go`, which iterates the same slice the purge executes and
  fails on any VCardUID-columned table that is neither cleaned up nor excluded with a reason.
  `services.DeleteContactAssociations` needs no equivalent change: it is `user_id`-scoped and only ever runs on
  a live contact, and a same-user dead contact's join rows were already removed when it was deleted.
- **Contact merge (issue #1309)**: a merge is not a delete. `RepointContactAssociations`
  (`backend/services/contact_merge_service.go`) moves every contact-keyed row from the merged-away contact
  onto the survivor *before* the `services.DeleteContactAssociations` sweep runs, so the sweep only ever removes
  what is deliberately dropped (CardDAV sync links/conflicts and duplicate-pair dismissals). Unique-key
  collisions (event attendance, suggestion resolutions) keep the survivor's row. Contact feeds and import
  provenance links follow the survivor; `audit_events` keep naming the merged-away contact. Pinned by
  `controllers/contact_merge_repoint_coverage_test.go`, whose schema-driven guard fails when a new
  contact-keyed table has no declared merge disposition.
- **Hobbies (issue #1738)**: hobbies are canonical on `Contact.Card.PersonalInfo` (what CardDAV
  round-trips); their CRM-only sensitivity/favorite/notes/provenance lives in
  `Contact.CRM.PersonalInfoMeta`. Existing `Preference` rows with `category = "hobby"` are moved by a
  one-shot Go startup backfill (`services.MigrateHobbyPreferencesToPersonalInfo`, gated by a
  `data_backfills` ledger row) into the Card or, for a dislike, recategorized in place to
  `dislike_activity`. Moved preference rows are soft-deleted and therefore follow the normal undo/purge
  window above; the Card is part of the same contact row and follows that row's lifecycle. A
  private/secret hobby is part of the same `contacts` row, so it survives exactly as long as the contact
  (and its backups) and is withheld only from outward copies (§11).
- **Backups**: yes, full row (including still-in-window soft-deleted rows) — see [§10](#10-backups).
- **Verification**: `backend/services/purge_service_test.go` (`TestPurgeSoftDeletedRows_*`, including
  idempotency, "never touches live rows", and the non-positive-retention guard of issue #971);
  `backend/config/config_test.go` `TestValidate_DeleteRetentionDays`; `admin_user_controller_test.go`
  M1/M1b/M5 (window-pinned purge, live rows untouched, `TriggerPurge` executes).

### ContactShare snapshots (issue #574)

`ContactShare` (`backend/models/contact_share.go`) is a **frozen, independent copy** of a filtered
JSContact export of a contact, serialized once at share-creation time — no `deleted_at`, no FK back to
the original `Contact` (by design: the snapshot must survive the original being edited or deleted).
It sits outside the soft-delete model above precisely because it is a copy, not the live row.

- **Where / who**: `contact_shares` table, scoped to `from_user_id`/`to_user_id`. Reachable only via the
  authenticated sender's or recipient's API session.
- **Retention**: `CONTACT_SHARE_RETENTION_DAYS` (default 30, `config/config.go:72,153`) for **every
  status**, anchored on the moment the share stopped being actionable: `pending` ages from `created_at`
  (an abandoned invite cannot materialize years later; the internal `blocked` status of a share created by a sender the recipient blocked, #2294, ages the same way and holds an empty snapshot); `accepted`/`declined` age from `responded_at`
  (the recipient has already imported or rejected the snapshot).
- **Deletion / propagation**: `PurgeExpiredContactShares`
  (`backend/services/contact_share_purge_service.go`) hard-deletes rows past the window, run under the
  same daily cron + job lock as the T26 purge (`PurgeDeletedRows`, `backend/services/purge_service.go`)
  and via the admin `TriggerPurge` endpoint. Deleting the snapshot destroys no one's real data: the
  sender's original `Contact` is untouched (no FK, by design), and an accepted share's payload was
  already imported into the recipient's account. `CONTACT_SHARE_RETENTION_DAYS<=0` is treated as
  "disabled", never "delete everything".
- **Backups**: yes — a share sits in every backup taken before the purge removes it; restoring such a
  backup resurrects a share whose purpose (and both parties' copy of it) is long since served.
- **Verification**: `backend/services/contact_share_purge_service_test.go`
  (`TestPurgeExpiredContactShares_*` — window-pinned per status, ages-responded-from-responded-at,
  `NULL responded_at` never purged, disabled-when-zero, idempotent). The frozen-snapshot design itself
  (as opposed to its retention window) is pinned separately by issue #555's
  `backend/controllers/contact_share_matrix_test.go` (`TestCreateContactShare_PayloadFrozenAtCreation`,
  `TestContactShare_PayloadUnchangedAcrossLifecycleTransitions`) and surfaced to the sender by
  `frontend/src/components/ShareContactDialog.tsx`'s `frozenNotice`.

### Standing-share grants and blocks (`ShareGrant`, `ShareBlock`, issue #2289, ADR 0042)

`ShareGrant` (`backend/models/share_grant.go`) is the authorization record for a live, read-only share of
one entity (contact, note, activity or circle) to another user. It is **not a copy**: it stores who may
read what (`from_user_id`, `to_user_id`, `entity_type`, `entity_id`, `sections`, status and instants),
never content, so deleting a row destroys no one's data. It has no `deleted_at` (ADR 0004, ADR 0042
decision 13): `status` is its lifecycle and tombstone. `ShareBlock` is an edge row (hard delete).

- **Where / who**: `share_grants` scoped to `from_user_id`/`to_user_id`; `share_blocks` scoped to
  `blocker_user_id`/`blocked_user_id`. Both foreign keys cascade from `users`.
- **Retention**: pending and active rows are never purged by retention. Terminal rows (`declined`,
  `revoked`, `expired`) are kept for `SHARE_GRANT_RETENTION_DAYS` (default 30, same semantics as
  `CONTACT_SHARE_RETENTION_DAYS`) so the owner can see the outcome, then hard-deleted by a scheduled
  hourly `share_grant_lifecycle` job (issue #2291; it also moves grants past `expires_at`, and pending
  grants unanswered for 30 days, to `expired`, writing the audit event). The window anchors on the
  row's last update, i.e. the moment it became terminal. `SHARE_GRANT_RETENTION_DAYS=0` disables the
  purge. The owner can also dismiss an ended grant early with `DELETE /share-grants/{id}` (issue #2742, ADR 0042
  amendment), a hard delete of the same row the purge would remove. Read-path expiry never depends on the job. The job also purges `share_grant_notifications`
  rows older than the same window.
- **Deletion / propagation**: deleting a contact, note, activity or circle revokes the owner's live
  grants on it with reason `entity_deleted` (`services.RevokeShareGrantsForEntity`; for contacts a
  `CascadeMutate` step in `ContactCascadeRegistry`). `DeleteUser` and `DeleteOwnAccount` hard-delete
  every grant where the user is either party and every block naming them on either side
  (`controllers/user_delete_cascade.go`); before the delete, each live incoming grant writes a `revoke`
  audit event with reason `recipient_deleted` on the owner's trail. Restoring a trashed contact does
  not re-arm a grant; the restore response lists the grants the delete revoked
  (`revoked_grants`) so the person can issue them again.
- **Audit and notices (ADR 0042 decision 11)**: every transition writes a `share_grant` audit event
  (`create`, `update`, `revoke`, `accept`, `decline`, `expire`, `reconfirm`) on the trail of each party
  entitled to know it; snapshots carry grant fields only, never entity content, ids or labels, and a
  blocked grant never reaches the recipient's trail. `share_grant_notifications` holds the recipient's
  in-app notices (new pending grant, revoke): sender id, entity type and kind only; it is hard-deleted
  by the job after the retention window, by `DeleteUser`/`DeleteOwnAccount` for either party, and is
  excluded from the account bundle.
- **Backups**: yes. A backup carries grant and block rows; restoring one resurrects grants whose source
  entity or user may be gone, which the read path fails closed on (it requires a live owner-scoped
  source row). The account bundle excludes both tables because user ids do not transfer between
  instances.
- **Verification**: `backend/database/migrate_share_grants_test.go`, `backend/models/share_grant_test.go`,
  `backend/services/share_grant_revoke_test.go`, `backend/controllers/share_grant_entity_delete_test.go`
  and the `share_grants`/`share_blocks` rows of `backend/controllers/delete_cascade_coverage_test.go`.

## 2. Edge- and join-shaped rows

`RelationshipEdge`, `CircleMember`, `ContactTag`, `HouseholdMember`, `ContactSyncLink`,
`CalendarEventLink`, `OccasionEventAttendee`, `LifeEventSuggestionResolution` (issue #1233 — the
permanent memory of a user's decision about one inferred candidate, keyed by its natural tuple and
hard-deleted per T26; ADR 0025), `FieldValue`, `activity_contacts`, `NotificationDelivery`,
`ContactSyncConflict`, `CardDAVSyncScopeCircle`.

**CardDAV sync scope (issue #1993, ADR 0041).** `carddav_sync_scopes` is the per-user mode
(`all`/`include`/`exclude`) and optional default circle; `carddav_sync_scope_circles` is the selected
circle set. Both are hard-delete edge rows holding only ids and a mode. Deleting a circle removes its
scope row (FK cascade) and nulls a default circle reference (FK `SET NULL`); it never deletes contact
data and never widens a scope. The scope is deliberately not in the account bundle (device
configuration; circle ids may be remapped on restore), so a bundle import leaves the scope at `all`.

**Contact trash (issue #2002, ADR 0037).** Most of these rows are hard-deleted by the contact-delete
cascade, so a restore could not otherwise bring them back. `DeleteContact` therefore also writes one
`contact_deletion_snapshots` row **in the same transaction**: an encrypted JSON copy of the restorable
hard-deleted rows plus the ids of the children the cascade soft-deleted (so restore never resurrects
content the user deleted earlier). The snapshot lives exactly as long as the contact is in the trash and
is removed on restore, on purge and with the account. Derived/system rows (reach-out suggestions,
duplicate dismissals, notification deliveries, sync conflicts, life-event suggestion resolutions) and
revoked contact feeds are deliberately not restored. `ContactSyncLink` is no longer deleted by the
cascade: it is retained as the CardDAV tombstone, so a pull cannot re-import a deleted or purged
contact, and a restored contact resumes syncing as the same object. `DELETED_RETENTION_DAYS=0` keeps
trashed contacts forever.

- **Where / who**: same DB, same `user_id` scoping.
- **Retention**: none — backend/AGENTS.md trap #7 hard-deletes these immediately (a natural-key unique index
  would otherwise block re-creating the same edge after a soft-delete ghost).
- **Deletion / propagation**: removed synchronously in the same transaction as the owning entity's delete
  (`services.DeleteContactAssociations`, `PurgeSoftDeletedRows`'s `cleanups` slice for anything that outlives a
  purged contact as defense-in-depth).
- **Backups**: no — gone before any subsequent backup is taken (unless a backup predates the delete, in
  which case restoring it resurrects the edge along with its endpoints — see §10).

### Saved contact-list views (`saved_contact_views`, issue #3835)

`saved_contact_views` stores a user's named contact-list filter+sort lenses
(`name`, optional `search` term, `circle_id`, favorites/contact-info/archived
flags and sort/order). It is per-user UI configuration: no contact fields are
copied, though the search term can contain what the user typed.

- **Delete**: soft delete; the purge job hard-deletes it after
  `DELETED_RETENTION_DAYS`. `DeleteUser`/`DeleteOwnAccount` hard-delete every row at once.
- **Export**: excluded from the account bundle; export, share, sync and MCP surfaces never read it.
- **Backups**: yes, until purged.

### Reusable entities (ADR 0043, issue #2295)

`entities` and `contact_entity_links` soft-delete (the link is a deliberate ADR 0004 exception: it carries authored
role/date data that restore must bring back) and are purged past `DELETED_RETENTION_DAYS` by
`PurgeSoftDeletedRows`, which also removes the orphaned `entity_deletion_snapshots`, `dismissed_entity_pairs` and
entity-target `field_values`. A contact delete soft-deletes its links with the deletion batch id
(`services.ContactCascadeRegistry`, step `contact_entity_links`); an entity delete soft-deletes its links with one
new batch id, hard-deletes its custom field values into an encrypted `entity_deletion_snapshots` row and the
dismissed pairs naming it (`services.EntityCascadeRegistry`), and restore reverses both. The account delete removes
all four tables.

## 3. Audit trail (`AuditEvent`)

- **Where / who**: `audit_events` table, append-only, tamper-evident hash chain (issue #381,
  `models/audit_chain.go`). Deny-listed fields never enter it (`models/audit.go`).
- **Retention**: `AUDIT_RETENTION_DAYS` (default 90, `config/config.go:71,151`) — independent from the
  30-day content-deletion window, since audit's job is post-hoc investigation, not undo.
- **Deletion / propagation**: `PurgeExpiredAuditEvents` (`backend/services/audit_purge_service.go:26-45`)
  hard-deletes rows older than the window and re-links the surviving hash chain
  (`models.RecomputeAuditChain`) so tamper-evidence isn't broken by the purge itself. Runs daily via cron
  (`backend/main.go:194-200`); `AUDIT_RETENTION_DAYS<=0` is treated as "disabled", never "delete
  everything". No external mirror — audit never syncs to CardDAV/CalDAV/Android.
- **Backups**: yes, and a restored backup's audit trail is only as fresh as the snapshot.
- **Verification**: `backend/services/audit_purge_service_test.go` (`TestPurgeExpiredAuditEvents*`, 3
  cases including the re-link and a swallowed-recompute-failure case).

### Reach-out suggestions (`ReachOutSuggestion`) — derived from the audit trail

`reach_out_suggestions` holds one row per detected org/title/address change, derived from an
`AuditEvent`'s before/after diff (`services/reach_out_trigger_service.go`). It is system-generated and
hard-deletes (no `deleted_at`), but its PII (`old_value`/`new_value`, plus the `audit_event_id`
back-reference) has its own age: `pii-inventory.md` ties it to `AUDIT_RETENTION_DAYS` ("derived from the
audit trail, ages with it").

Since issue #1796 (ADR 0023 amendment 2026-10-16) the table also holds **`target_behind`** rows. These are
not audit-derived: the daily `reach_out_detection` job creates one per contact that is behind its target
closeness, with `old_value` = the tier token, `new_value` = the last qualifying interaction's RFC3339 UTC
timestamp and `audit_event_id = 0`. They share the table's lifecycle below (same purge, same contact
cascade). Consequence: the "one nudge per gap" dedup only remembers a dismissed gap for the retention
window, so a contact still behind on the **same** last interaction after `AUDIT_RETENTION_DAYS` gets one
fresh nudge (and companion Reminder) once the old row is purged. Rolling migration `000076` back deletes
the `target_behind` rows (they are re-derived by the job).

- **Where / who**: `reach_out_suggestions` table in `mycorrhizal.db`, `user_id`-scoped. Surfaced only on
  the owner's dashboard; the companion `Reminder` rides the normal delivery pipeline.
- **Retention**: `AUDIT_RETENTION_DAYS` (default 90) — the same window as the audit events it is derived
  from. `AUDIT_RETENTION_DAYS<=0` disables the purge, like audit itself.
- **Deletion / propagation**: `PurgeExpiredReachOutSuggestions`
  (`backend/services/audit_purge_service.go`) hard-deletes rows whose `created_at` is older than the
  window, both `pending` and `dismissed`; it runs inside the `audit_purge` job under that same job lock,
  so a suggestion can never outlive the audit window it is documented against (issue
  [#978](https://github.com/DrewBrunning/mycorrhizal-crm/issues/978)). Deleting the contact also removes
  its suggestions synchronously (`services.DeleteContactAssociations`). No external mirror.
- **Backups**: yes until purged — the row is in the SQLite file, so a snapshot taken inside the window
  carries it.
- **Verification**: `backend/services/audit_purge_service_test.go`
  (`TestPurgeExpiredReachOutSuggestions`, `TestPurgeExpiredAuditEventsScheduled_PurgesAuditAndReachOutSuggestions`).

### System events (`SystemEvent`, issue #424)

`system_events` is the persisted operational-event timeline — application start/stop, scheduled job
runs, sync runs, notification dispatch, backup/restore drills. System-generated diagnostics, **not
user data**: no `user_id` scoping on the query (it records what happened to the *instance*), no
external mirror, admin-only over the API (`GET /admin/system-events`).

- **Where / who**: `system_events` table in `mycorrhizal.db`. Read only via an admin API session; no
  CardDAV/CalDAV projection, not in the Android offline mirror.
- **Retention**: `SYSTEM_EVENT_RETENTION_DAYS` (default 30, `config/config.go`) — short by design:
  long enough to investigate a recent incident, short enough to bound growth on a single-file
  database. Deliberately shorter than the 90-day audit window — operational noise is not an
  investigation record.
- **Deletion / propagation**: `PurgeExpiredSystemEvents`
  (`backend/services/system_event_purge_service.go`) hard-deletes rows whose `occurred_at` is older
  than the window, daily via cron (`backend/main.go`) under the `system_event_purge` job lock.
  `SYSTEM_EVENT_RETENTION_DAYS<=0` is treated as "disabled", never "delete everything". No hash chain
  (unlike audit) — this is diagnostics, not a tamper-evident record. The free-text `error`/`detail`
  fields are sanitized + length-capped by `models.RecordSystemEvent`, and the model carries no
  high-cardinality fields (no contact IDs, no raw URLs) by construction.
- **Backups**: yes, and a restored backup's timeline is only as fresh as the snapshot.
- **Verification**: `backend/models/system_event_test.go`,
  `backend/services/system_event_purge_service_test.go`,
  `backend/database/migrate_system_events_test.go`.

### Webhook deliveries (`WebhookDelivery`, issue #622)

`webhook_deliveries` is the per-attempt receipt log for outbound webhooks: event type, status code,
error, retry state, and — before this ticket — a **full plaintext copy of the serialized entity that
triggered the event**. A `contact.created` delivery carried the whole contact record (names, emails,
phones, addresses). Surfaced by the #510 privacy/data-minimization review as the one high-volume table
#414's per-table window pattern missed.

- **Where / who**: `webhook_deliveries` table, reachable only via the owning webhook's owner session
  and admin (`webhook_controller.go`'s delivery-list endpoint is scoped to the webhook the
  authenticated user owns). The `payload` column is **never exposed by the API** — it exists only for
  retry replay, so trimming it is invisible to the UI.
- **Retention**: `WEBHOOK_DELIVERY_RETENTION_DAYS` (default 30, `config/config.go`), anchored on
  `created_at` — the moment of the delivery attempt. A row older than the window is far past every
  retry a webhook can take (max 3 attempts across a ~20-minute backoff), so the purge being the last
  word is a retention decision, not a lost delivery.
- **Payload minimization (the deliberate trim)**: a successful (2xx) delivery stores only the event
  envelope (`id`/`event`/`timestamp`) — `trimSuccessfulDeliveryPayload`
  (`backend/services/webhook_service.go`) drops the entity body because a 2xx row is never re-sent and
  the full body would serve no purpose. Failed/retrying rows keep the full body because
  `ProcessWebhookRetries` replays it verbatim. So the PII copy is now bounded *and* minimized: fresh
  failures may hold the body for re-send, successful receipts never do.
- **Payload minimization (the per-webhook choice, issue #2888)**: a webhook with
  `include_sensitive: false` receives contact events without private/secret addresses (and their
  coordinates), and the filtered body is what a failed delivery stores for retry, so the retention
  window never re-exposes data the receiver opted out of. `NULL` (the default) is full fidelity in
  v1.x; the default is deprecated and flips to filtered in v2.0.0 (#2071). The redaction lives in
  `backend/services/webhook_payload.go`.
- **Deletion / propagation**: `PurgeExpiredWebhookDeliveries`
  (`backend/services/webhook_delivery_purge_service.go`) hard-deletes rows past the window, daily via
  cron (`backend/main.go`) under the `webhook_delivery_purge` job lock, and via the admin `TriggerPurge`
  endpoint. `WEBHOOK_DELIVERY_RETENTION_DAYS<=0` is treated as "disabled", never "delete everything".
  Account deletion and webhook deletion still cascade as before.
- **Backups**: yes — a delivery (including any still-untrimmed failed row) sits in every snapshot
  taken before the purge; restoring such a backup resurrects it.
- **Notification delivery history (issue #3157)**: `notification_deliveries` rows carry a status and a
  bounded error string — never a message body, token or address — and are purged by
  `PurgeExpiredNotificationDeliveries` (`backend/services/notification_delivery_purge_service.go`,
  job `notification_delivery_purge`, daily) after `NOTIFICATION_DELIVERY_RETENTION_DAYS` (default 90;
  `<=0` disables). A `sent` row of a still-open reminder is never purged: it is what keeps
  `SendReminders` from re-delivering. The per-user health counters (`notification_channel_health`)
  are replaced in place, not accumulated, and are removed with their device and with the account.
- **MCP call history (issue #3351, ADR 0047 section 5)**: `mcp_tool_calls` holds one row per MCP tool
  call with an allow-list-masked, size-capped, encrypted-at-rest summary (ids, counts, dates, flags,
  the search query and changed field names — never a token, header, private/secret value, free text
  or response body). It is owner-only (`GET /mcp-calls`), purged by `PurgeExpiredMCPCalls`
  (`backend/services/mcp_call_purge_service.go`, job `mcp_call_purge`, daily) after
  `MCP_CALL_RETENTION_DAYS` (default 90; `0` disables), hard-deleted with the account (`DeleteUser`, FK
  `ON DELETE CASCADE`), and deliberately **not** in the account bundle (an instance-local audit trail,
  `models/account_bundle_completeness_test.go`). It carries no contact foreign key: a deleted contact
  leaves only its numeric id in historic rows.
- **Verification**: `backend/services/webhook_delivery_purge_service_test.go`
  (`TestPurgeExpiredWebhookDeliveries_*` — window-pinned, failed-row policy, disabled-when-zero,
  idempotent, scheduled-lock) plus the trim pins in `backend/services/webhook_delivery_test.go`.

## 4. Sessions & short-lived secrets

Session/JWT cookies, TOTP recovery codes, WebAuthn passkey credentials, password-reset tokens, API tokens.

- **Where / who**: the session JWT in an httpOnly cookie, plus (issue #866) a server-side `sessions`
  row per login that the cookie's `sid` claim points at — see §23 for that row's own lifecycle. API
  tokens are hashed DB rows. Never in `localStorage` (pinned by the #419 Playwright regression,
  `frontend/e2e/`).
- **Retention**: token expiry per type (session absolute TTL = `JWT_EXPIRY_HOURS`, plus the
  `SESSION_IDLE_TIMEOUT_HOURS` idle cutoff; reset-token TTL; recovery-code single-use — deleted
  in the same `WHERE` that consumes them, `services/twofactor.go:171-175`). API tokens live until
  revoked/rotated (issue #413). A single scalar of auth state also persists on the `users` row for
  TOTP anti-replay: `users.totp_last_used_step` (issue #873, migration `000054`) holds the RFC 6238
  counter step of the last accepted TOTP code so a replay inside its ±1 step window is rejected
  (`services.BurnTOTPStep`); it is a derived monotonic marker, not a secret, and is cleared to NULL
  on 2FA disable / admin 2FA reset. **WebAuthn passkeys** (issue #593, migration `000070`) persist as
  `webauthn_credentials` rows — one per enrolled authenticator: the **public** key (never a
  secret), raw credential id, AAGUID, signature counter, transports, user-supplied label and
  `created_at`/`last_used_at`. Hard delete (no `deleted_at`; natural key `(user_id, credential_id)`):
  gone when the user removes the passkey (gated on a live second-factor proof), on an admin 2FA reset
  (`ResetUserTwoFactor`), and on account deletion (`DeleteUser`'s explicit cascade list). Revocation
  history is the `webauthn_register`/`webauthn_revoke` `audit_events` rows, not a tombstone. Recovery
  codes now outlive TOTP: they are deleted on TOTP disable only when no passkey remains, and on
  removal of the last passkey when TOTP is off. In-flight ceremony state (the challenge) lives only in
  process memory for ≤5 minutes and is consumed on use — never persisted, never in a backup.
  **RFC 8628 device-authorization flows** (issue #3440, migration `000103`) persist as
  `device_authorizations` rows: SHA-256 hashes of the device and user codes, the client's
  self-chosen name, status, the deciding user and the minted token's id. A flow lives ten minutes and
  is single use; rows are hard-deleted (no `deleted_at`) a day after expiry by the scheduled
  `device_auth_purge` job (`PurgeExpiredDeviceAuthorizations`,
  `backend/services/device_auth_purge_service.go`, daily; `POST /device-auth` deletes nothing), and
  with the account (`DeleteUser`'s cascade list, plus the `user_id` FK). The token a flow mints
  is an ordinary `api_tokens` row with the API-token lifecycle above.
- **Deletion / propagation**: logout revokes this device's `sessions` row server-side (`RevokeSession`)
  and clears the cookie + `USER_INFO_KEY` client-side (`frontend/src/auth.ts:224`); a password / 2FA
  change revokes every row (`RevokeAllSessions`) beside the `TokenVersion` bump; revoke-all/rotate
  invalidate API-token rows immediately.
- **Backups**: API token hashes yes; `sessions` rows yes (they are DB rows now), but they carry no
  secret — the id is an opaque lookup key useless without the separately-signed JWT.

## 5. Attachments & profile photos (files on disk)

- **Where / who**: `PROFILE_PHOTO_DIR` / `ATTACHMENTS_DIR` / `IMAGES_DIR` on the host filesystem, one
  file per attachment/photo/image, filenames server-generated (never user-controlled — path-traversal-safe).
- **Contact gallery images (ADR 0040, issue #2004)**: `contact_images` soft-delete with the contact and are removed with their files at purge; deleting one image removes both variants after commit.
- **Note images (ADR 0040, issue #2004)**: `note_images` follow the same lifecycle as activity images;
  deleting the note image row removes both variants, and purge removes the rows and files.
- **Activity images (ADR 0040, issue #1994)**: `activity_images` metadata rows soft-delete with the
  activity; deleting an image row removes both variants (full + thumbnail) immediately after the
  transaction commits. Files belonging to a soft-deleted activity stay until that activity is purged,
  so the trash/undo window remains restorable. The scheduled purge hard-deletes the rows and then the
  files. Stored bytes are a metadata-free JPEG/PNG re-encode (no GPS, serial number or camera
  thumbnail), not the camera original.
- **Image sweep (ADR 0040 decision 5, issue #2004)**: the daily `image_sweep` job removes files under
  `IMAGES_DIR` that no image row (live or soft-deleted) names once they are an hour old, stale `*.tmp`
  files, and soft-deletes empty image-less notes whose one-hour `awaiting_images` window has lapsed.
  It never touches `PROFILE_PHOTO_DIR` or `ATTACHMENTS_DIR` and records only file, byte and note
  counts (no file names) on the operational timeline.
- **Account bundle**: gallery images travel in the account bundle as base64 full variants
  (sensitivity and crop included; main images first, then newest first, within the size budget). What
  does not fit is counted in `omitted.images_omitted` / `image_bytes_omitted` and the
  `X-Mycorrhizal-Bundle-Images-Omitted` header. Import re-validates every image through the upload
  pipeline; a main-image pointer naming a `private` or `secret` image is not restored (the gallery
  image still lands with its sensitivity, the contact's own photo is kept, and the import report
  names the skipped main-image choice — issue #4086); the flat CSV export carries no image data.
- **Retention**: the metadata row (`Attachment`) follows §1's soft-delete/purge window. An attachment
  deleted on its own (`DeleteAttachment`) has its file removed immediately (N7: "an attachment's
  content IS the file; a tombstone that outlives a vanished file is acceptable for the change feed, an
  orphaned file is a leak"). Files of a **deleted contact** are different (issue #2002, ADR 0037): the
  contact is restorable from the trash, so its photo and attachment files stay on disk for the
  retention window and are removed when the contact is purged.
- **Deletion / propagation**: `DeleteAttachment` removes the file right after its DB transaction commits.
  A contact purge — `DELETE /api/v1/trash/contacts[/:id]` or the scheduled `PurgeSoftDeletedRows` —
  collects the contact's photo, legacy thumbnail and attachment file names before deleting the rows and
  removes the files only after the purge committed (file deletion can't be rolled back, so it happens
  after, not inside, the transaction). Both account-deletion paths (`DeleteOwnAccount` and `DeleteUser`)
  likewise collect every owned contact's `photo`/`photo_thumbnail` (trashed contacts included, `data:`
  thumbnails skipped) before the transaction and remove them after commit through the shared purge
  remover (issue #4084). A failed file removal is logged as a leak but never fails the request.
- **Import-written photos (#1341)**: the source-import engine (account bundle, Meerkat, Monica rows
  carrying an embedded photo) writes the photo file inside the import transaction, which a rollback
  cannot unwrite, so it tracks each file it writes and removes them all when the transaction does not
  commit (and the single file when that contact's `Create` fails). The VCF-confirm and Monica-avatar
  paths write after commit and remove the file if attaching it to the row fails. Net: a photo file
  never outlives a failed import without an owning row.
- **Backups**: yes, if the operator's backup includes the photo/attachment directories — `docs/
  deployment.md`'s Backups section is explicit that a DB-only backup is *not* a complete backup for
  exactly this reason, and ships `rsync` commands for both directories alongside `make backup`.
- **Metadata scrubbing**: JPEG/PNG attachments have EXIF/GPS metadata stripped at upload, before the
  bytes reach disk (`attachments.StripImageMetadata`, wired in `UploadAttachment`) — a camera's GPS
  coordinates or serial number would otherwise ride along into every download and every backup that
  includes this directory. HEIC attachments are a known, documented gap (see `docs/security/
  asvs-l2.md` P10); non-image attachments carry no such metadata to strip.

## 6. Full-text search index (SQLite FTS5)

`contacts_fts`, `notes_fts`, `activities_fts`, `entities_fts` (entity names only; migration `000094`) — derived, rebuildable indexes
(`services.RebuildSearchIndex`), not a second source of truth.

- **Where / who**: same SQLite file, `user_id UNINDEXED` column scopes every query to one user without a
  join.
- **Retention**: zero lag past the base table — `AFTER UPDATE`/`AFTER DELETE` triggers on `contacts`/
  `notes`/`activities` remove the FTS row the instant `deleted_at` is set (soft delete) or the row is hard
  deleted (`backend/database/migrations/000007_search_fts5.up.sql`,
  `000020_search_phones.up.sql`). A soft-deleted row is therefore unsearchable immediately, not merely
  after the purge window.
- **Backups**: yes, but irrelevant — a restore always includes the matching FTS state for that snapshot
  (same file), and a corrupted/missing index is always rebuildable from the base tables.

## 7. CardDAV / CalDAV (this app as the *server*)

External DAV clients (phones, desktop DAV apps) sync against `backend/carddav`, `backend/caldav`.

- **Where / who**: served straight from the live `contacts`/`activities`/`life_events` tables — no
  separate DAV-side copy exists.
- **Sensitivity (issue #1433)**: the DAV projection applies the same default-deny as the
  neutral-`Card` exports. An address above `normal`, and with it its `geo:` coordinate, is withheld
  from the served card (`backend/models/contact_record.go#RecordForContactForSync`). Because a
  WebDAV PUT replaces the whole resource and the client was never shown the address, the write path
  re-attaches every above-normal address the server already holds
  (`backend/models/contact_card_merge.go#PreserveSensitiveAddresses`) so a client edit cannot
  silently delete it; deleting such an address is only possible where it is visible to the owner
  (the REST/Android editor).
- **Sync scope (issue #1993, ADR 0041)**: the single address book is filtered in the query by the
  caller's `all`/`include`/`exclude` scope. A narrowed scope removes contacts from the next listing;
  clients delete their local copies, but the server deletes no row and writes no tombstone. Widening
  re-downloads them with unchanged ETags. Sensitivity filtering is independent and still applies to
  every served in-scope contact.
- **Retention**: matches §1 exactly — a DAV client sees whatever the primary table currently shows.
- **Deletion / propagation**: `go-webdav` v0.7.0 (this project's DAV library) has **no RFC 6578
  sync-collection REPORT support** — there is no incremental delta protocol to push a tombstone through.
  Instead, `ListAddressObjects`/`ListCalendarObjects` query with GORM's default scope
  (`backend/carddav/backend.go:267-285`, no `.Unscoped()`), which — like every other query in this
  codebase — silently excludes soft-deleted rows. A deleted contact/event simply stops appearing in the
  *next* full listing a client requests (PROPFIND/REPORT), which is how these clients already detect
  removal without a native delta protocol. `DeleteAddressObject` (`backend/carddav/backend.go:386-414`)
  performs the same soft delete a REST client would, so a delete initiated *from* a DAV client propagates
  back into §1's normal lifecycle (undo window, purge, etc.) identically.
  - **Practical implication**: propagation isn't "instant" in the push sense (there is no push) — it is
    "as fresh as the client's next poll", which is the existing, already-shipped design (see the ETag
    comment at `backend/caldav/backend.go:314`), not a gap this ticket introduces or needs to close.
- **Backups**: not a separate store — see §1.

### 7a. Private Atom feeds (issue #382, ADR 0030)

A feed is a **copy out of the instance**: a reader (Feedly, Inoreader, a local reader) polls
`GET /api/v1/feeds/atom?token=…` and stores whatever it receives in its own database.

- **Where / who**: the `feeds` table holds the credential only — `token_hash` (SHA-256 hex), owner,
  `kind`, `entity_id`, `detail`, `last_accessed_at`, `revoked_at`. The **plaintext** token exists once,
  in the create/rotate response URL; it is never persisted. The feed *content* is composed on demand from
  the live `contacts`/`notes`/`activities`/`reminders`/`life_events`/`external_activities`/`gifts` tables
  (sensitivity-filtered), so there is no server-side feed-content copy to retain.
- **Retention**: `feeds` rows persist until revoked or the account is deleted. Nothing expires
  automatically — feed tokens deliberately have **no expiry** (ADR 0030 decision 6), so a subscription
  stays live until `DELETE /feeds/:id`, a rotate, `POST /feeds/revoke-all`, a contact deletion (that
  contact's feeds), or an account-takeover response (recovery-path/admin password reset).
- **Deletion / propagation**: revocation sets `revoked_at`; the row is retained for the audit trail and
  the next poll 404s. `DeleteContact` revokes that contact's `kind=contact` feeds; `DeleteUser`
  hard-deletes every feed row. **The reader's copy is not recallable**: an entry a reader already fetched
  — at `headlines` or `full` detail — stays in that reader after revocation, after contact deletion and
  after account deletion. This is the main reason `headlines` (no user-authored free text) is the default,
  and why the web UI warns before `full` is chosen. It mirrors §11's export copies with a stronger caveat:
  an export lands on the user's own device, whereas a feed can land in a third-party reader with no
  deletion channel this instance controls.
- **Backups**: the `feeds` credential rows sit in the DB and travel in a snapshot like any other table —
  but they are hashes, not usable tokens, and the plaintext no longer exists. See §10.

## 8. Android offline mirror (Room)

- **Where / who**: `AppDatabase`, SQLCipher-encrypted end to end (issue #385,
  `android/core/data/src/main/kotlin/.../local/RoomCacheEncryption.kt`), keyed via Android Keystore
  (`RoomPassphraseStore.kt`). Local to the device; unreadable without the app's key even with root file
  access.
- **Retention**: a rebuildable cache, not a second source of truth — rows persist only until the next
  sync disagrees with them.
- **Deletion / propagation**: `ContactRepositoryImpl.syncContacts` (`android/core/data/src/main/kotlin/.../
  repository/ContactRepositoryImpl.kt`) drains the T17 `?since=` change feed and applies both the live rows
  (upsert) and the server's soft-delete tombstones (a `ContactSummary` with `deleted:true`), calling
  `dao.deleteByIds`. It bootstraps its feed watermark on the first sync from one page of the live list
  (reconciling the mirror against that page when the list fits in a single page, which removes a row the
  server deleted before this install held a cursor); a `?since=` cursor older than the retention window
  gets `410 Gone` and re-bootstraps automatically. (The `sync` object on a list response — `mode` plus the
  `incremental`/`full_resync` collection *names* — is the static sync-mode map, not a tombstone id list; an
  earlier implementation misread those collection names as ids, so no delete ever propagated — issue #959.)
  A direct on-device delete (`deleteContact`) also removes the cached row immediately on success. On logout
  or an invalidated session, `LocalDataCleaner.clear()` (`android/core/data/src/main/kotlin/.../
  LocalDataCleaner.kt`) calls `AppDatabase.clearAllTables()` **and** deletes `context.cacheDir` recursively
  — wiping the FTS4 index, Coil's photo disk cache, and the vCard-share `FileProvider` staging area
  together, so a "stolen device after logout" story leaves nothing recoverable outside the (encrypted) DB
  the OS itself controls.
- **Backups**: none — this is a device-local cache with no server-visible backup; Android's own
  Auto Backup is out of scope for app-internal DB files of this kind and isn't configured for it.

### Android local-only store (embedded backend, issue #1262)

The exception to §8's "the device holds only a rebuildable cache" claim. In local-only mode (ADR 0028
Decision 2) the app runs the real Go backend on-device, so a `Local` profile's store **is a source of
truth** — there is no server to rebuild it from.

- **Where / who**: the embedded server's data directory `filesDir/local-server/`
  (`android/core/data/src/main/kotlin/com/mycorrhizal/crm/data/local/LocalServerHost.kt`): the SQLite
  database, profile photos, attachments and the Unix socket. The JWT signing secret and the at-rest
  master key are Keystore-wrapped into `filesDir/local-server/keys.bin`
  (`android/core/data/src/main/kotlin/com/mycorrhizal/crm/data/local/LocalServerSecrets.kt`). It is
  app-private and FBE-protected, and the Room-mirror cleaner deliberately does not touch it
  (`LocalDataCleaner.kt` only clears `AppDatabase` and `cacheDir`).
- **Retention**: indefinite — it is the user's only copy. There is no server-side replica and no cloud
  backup (`allowBackup=false` stays, ADR 0028 Decision 5).
- **Deletion / propagation**: the explicit **"Delete local data"** action on a `Local` profile stops the
  embedded server, deletes `filesDir/local-server/` recursively and removes the Keystore keys, behind a
  typed confirmation (ADR 0028 Decision 1); uninstalling the app removes it with the rest of app storage.
  Nothing propagates to a server, because none holds a copy. Attaching a `Local` profile to a remote
  server is a one-time **export** (the account bundle, ADR 0028 Decision 3), never a live sync, and leaves
  the local profile a read-only archive until the user deletes it explicitly (issue #1265). The archive
  therefore **outlives the move**: the same data now lives on the server *and* in the archived local
  store, with no retention limit on the latter, and deleting it on either side does not delete the other.
  The wizard holds the exported bundle only in memory for the duration of the flow — it is never written to
  app storage — and the archived profile's writes are refused client-side (`ArchivedProfileWriteInterceptor`).
- **Backups**: none automatic. The user-controlled copy is the **account-bundle export** (ADR 0028
  Decision 5, issue #1264): a versioned JSON document written through the Storage Access Framework to a
  location the user chooses, outside app storage. That exported file's lifecycle is the user's, and is a
  copy this app can neither track nor delete once written. It is full-fidelity (every sensitivity level,
  see §11), so it is as sensitive as the store itself; the app never keeps a copy (the bytes go straight
  from the response to the SAF output stream, not through `cacheDir`). The only thing the app retains is
  **non-secret bookkeeping** — per-profile `last_export:<profileId>` / `dismissed:<profileId>` epoch-millis
  keys in the `bundle_backup` DataStore (`BundleBackupRepositoryImpl.kt`), which drive the dashboard
  "back up your data" banner (never exported, or last export over 30 days ago; dismissal snoozes it 7
  days). They are dropped by `forget(profileId)` when the profile is removed or its local data deleted.
  **Restore** (Settings → Data → "Restore from bundle", offered only on an empty `Local` profile) reads
  the chosen file once and uploads it to the embedded server's `mycorrhizal` import session (§11:
  memory-only, 60-minute idle expiry); the app keeps no copy of the file.

**Occasion-event cache (issue #1228).** The Android events surface mirrors the server's event list into
`cached_occasion_events` (`android/core/data/src/main/kotlin/.../local/CachedOccasionEvent.kt`, added by
Room migration 18→19) via `OccasionEventRepositoryImpl`, which full-resyncs the table on every list and
drops server soft-delete tombstones — the same rebuildable-cache pattern as the cadence/timeline entries,
and wiped with everything else by `LocalDataCleaner.clear()` on logout. Attendees/RSVPs are **not** cached:
the event detail is fetched live, so no invitee roster survives on-device. Backups: none, same as the rest
of the Room mirror.

**Android app-lock preference (issue #722).** The opt-in "require biometric / device PIN to open the
app" flag and its grace-timeout live in a small `local_auth_prefs` DataStore file
(`android/core/data/src/main/kotlin/.../repository/LocalAuthSettingsRepositoryImpl.kt`). That file holds
no contact data and no credential — the session JWT copy is unchanged (still `EncryptedTokenStorage`),
and the app-lock is a gate in front of it, not a second copy of it. The OS biometric prompt stores
nothing in the app (templates live in the device's own secure hardware); the last-background timestamp
that drives the relock grace period is held in memory only and dies with the process. Clearing the
app's data (or a logout, which wipes the Room mirror per §8) leaves nothing extra behind.

**Device grant for fully biometric login (issue #722).** An enrolled install also holds a plaintext
**device grant** on-device (EncryptedSharedPreferences `secure_device_grant`, Keystore master key —
same envelope as the session JWT) and the matching hashed row server-side in `device_grants`
(SHA-256 only; migration 000051). The grant's only job is to exchange for a fresh session JWT when
the stored one expires (`POST /auth/device/session`). On-device: removed by "Turn off biometric
sign-in" in Settings; survives logout by design (the user signed this device in). Server-side: revoked
individually (`DELETE /auth/device/grants/:id`) or all at once (`/auth/device/grants/revoke-all`), by
password change/reset and 2FA
enable/disable/reset, and swept by account deletion (`DeleteUser`) — a soft-deleted grant row is
revoked, not reused. Backups: the DB snapshot carries only the hash; the plaintext exists solely in
the device's encrypted store and is not part of any server backup.

**Android OIDC pending request (issue #965).** While a native OIDC login is in flight, the app holds a
short-lived `state` nonce and PKCE code verifier in EncryptedSharedPreferences
(`secure_oidc_pending`, Keystore master key — the same envelope as the session JWT and device grant;
`android/core/data/src/main/kotlin/com/mycorrhizal/crm/data/session/OidcPendingRequestStore.kt`). It is
not user content: it exists only to bind the callback and redeem the callback's short-lived exchange code,
and it is deleted the moment the deep link returns — success or failure. An abandoned request is refused
after `OIDC_PENDING_REQUEST_TTL_MILLIS` (10 min) and overwritten by the next login attempt. There is no
server-side copy and nothing here reaches a backup.

### Android session store (bearer token + server URL) (issues #385, #723)

The device-side auth material and the non-credential server config that outlives it. Distinct from the
mirror above: this is session state, not user data, but its lifecycle on the device is part of the
logout story.

- **Where / who**: the bearer JWT in EncryptedSharedPreferences
  (`android/core/data/src/main/kotlin/com/mycorrhizal/crm/data/session/EncryptedTokenStorage.kt`,
  AES-256-GCM, key in Android Keystore); the server URL in the plain DataStore file `session_prefs`
  (`android/core/data/src/main/kotlin/com/mycorrhizal/crm/data/session/DataStoreSessionPrefsStorage.kt`).
  Both are local to the device. The URL is deliberately in the plain store, not the encrypted one —
  it is **not** a credential (the storage class's own doc comment says so), so its on-device retention
  is a config decision, not a secret-handling one.
- **Retention**: the JWT lives until the session ends. The server URL lives until the user switches
  servers or clears the app's data — logout does not reset it.
- **Deletion / propagation**: `DefaultSessionManager.clearSession()`
  (`android/core/data/src/main/kotlin/com/mycorrhizal/crm/data/session/DefaultSessionManager.kt`) runs
  on explicit logout, on account removal, and on the 401 / session-expiry path
  (`SessionExpiryWiring`). It drops the JWT and — via `SessionDataCleaner`/`LocalDataCleaner` — the Room
  mirror + image cache, but **keeps the server URL** by default (issue #723): the login screen reads it
  back to pre-fill the field, so a self-hoster never re-types an origin that effectively never changes.
  `clearSession(keepServerUrl = false)` remains available for an explicit forget-server action.
- **Backups**: none — both are device-local (Android Auto Backup does not cover them); nothing here
  reaches any server backup (§10).

### Unsent notes and activities queue (ADR 0052, issues #4319, #4321 and #4328): `pending_writes`

- **Contents**: a new note or activity (no photos) that the server has not confirmed: the request body as typed, the linked contacts' ids and names, the request path, the idempotency key, the server address, the send history and the stored refusal reason. Each row is owned by `<profileId>:<userId>`.
- **Where / encryption**: a second SQLCipher database, `mycorrhizal-queue.db`, under the same Keystore-held passphrase as §8 (`android/core/data/src/main/kotlin/com/mycorrhizal/crm/data/queue/QueueDatabase.kt`). Nothing typed is put in WorkManager's database, a notification or a log; `OfflineQueueE2eTest` searches logcat and the app's files for planted text.
- **Retention**: rows are never expired by age. A row is removed when the server confirms it, or moves to `recovery_entries` (below). At most 200 rows per owner.
- **Another server address** (#4327): a row whose `serverUrl` differs from the live one is held: not sent, not shown on any contact. "Same server, new address" rewrites the address of one owner's rows for one old address; discarding records them as possible losses. Addresses are shown on screen and never logged.
- **Deletion paths**: confirmation by the server; the user's **Discard** (the row moves to `recovery_entries`); a refusal shown in the still-open form, which keeps the text itself; a row an app update cannot read (moved to `recovery_entries`); every full wipe (`LocalDataCleaner.clear()`: sign-out, account removal, profile switch, forgetting a server), where a wipe that fails stays owed and blocks the next sign-in until it succeeds; a different user's sign-in; **Delete unsent items** when the database cannot be opened; uninstalling or clearing app data. Actions that would delete rows ask first (#4326). A session *expiry* leaves them in place.
- **Backups**: none (`allowBackup=false`).

### Possible losses (ADR 0052, issues #4324 and #4329): `recovery_entries`

- **Contents**: a copy of what left a queue without the server being known to have it: a note or activity body with linked contacts, or a call or text's metadata (phone number, direction, time, contact name, never an SMS body). The same owner and server address as the source row. `recovery_dropped` holds only an owner key and a count.
- **Where / encryption**: the same encrypted `mycorrhizal-queue.db`.
- **Retention**: typed entries stay until the user removes them. Entries from the call and text outbox are capped at 500 per owner, and only the number dropped is kept. **Save again** does not remove an entry.
- **Deletion paths**: **Remove** and **Remove all** (both confirmed); every full wipe listed above; a different user's sign-in; **Delete unsent items** when the database cannot be opened; uninstalling or clearing app data. A session expiry leaves them.
- **Clipboard**: **Copy text** marks the clip sensitive, so Android hides it in previews.
- **Backups**: none.

### Removed-items notice (ADR 0052, issue #4321): `queue_removed_notices`

- **Contents**: an owner key, a count and a date. No names and no content.
- **Where / encryption**: the `queue_removed_notices` DataStore, app-private and not encrypted by the app. It is written when a different user's sign-in deletes the previous owner's unsent items and possible losses.
- **Retention and deletion paths**: deleted once shown to its owner, when its server profile is removed, or on uninstall or clearing app data. Wipes leave it, so the owner can still be told.
- **Backups**: none.

### Device-detected call/SMS staging (`pending_interactions`) (issue #721)

The on-device staging rows for automatic call/SMS tracking. Distinct from the mirror above: the mirror
is a rebuildable cache of server contacts, while `pending_interactions` is the **only copy** of a
device-detected call/text until it syncs (each row becomes a server `Activity`; the idempotency-key
design is ADR-0010 / CON-04, issue #479).

- **Where / who**: the same SQLCipher-encrypted Room DB as §8 (`pending_interactions` table,
  `android/core/data/.../local/PendingInteractionDao.kt`), keyed via Android Keystore. Local to the
  device; unreadable without the app's key even with root file access. Each row holds only the
  interaction kind (`call`/`message`), direction, phone number, timestamp and an optional link to a
  cached contact id — **never an SMS body** (the §6.2 privacy boundary: the body is used only for
  on-device contact matching at capture time and is not persisted).
- **Capture policy (issues #963/#1029)**: all three capture paths (incoming SMS, sent-SMS backfill,
  call log) route through `InteractionCapture.capture`, which stages a row only when its number
  resolves to a cached contact (matched via the shared `PhoneKey`, so formatting/country-code
  differences don't hide a match). An unmappable number — a 2FA short code, service sender,
  robocall, withheld number, or a number not in the address book — is **dropped and counted**
  locally, never sent to the server. The `settings_include_unknown_numbers` opt-in restores the old
  behavior of staging unknown numbers as unassociated Activities (and re-enables the quick-capture
  overlay for unknown callers). The count is a bounded local-only integer
  (`filtered_unknown_count` in the tracking DataStore, not the Room DB); it is diagnostics only and
  is never synced or included in any backup.
- **Retention**: rows persist until they sync, then are deleted. `InteractionSyncWorker` marks a row
  synced once the server Activity create succeeds and `deleteSynced()` removes synced rows every run,
  so a healthy row lives roughly one sync cadence (15-min periodic). A row the server refuses for
  good, that fails 20 times, or that may already be saved and is older than the server's idempotency
  retention (issue #4330) is parked: it is not sent again and is never deleted for its age. Offline
  rows are bounded at 500
  newest (`OUTBOX_UNSYNCED_CAP`, `record()`/`recordIfNew()` evict the oldest past the cap). Each
  evicted row is first copied to Possible losses (`recovery_entries` above, issue #4329) with its kind, direction, number,
  time and contact name. If that copy cannot be written the row stays, up to 1000 rows, past which
  the oldest is dropped unrecorded, so an outbox can never grow without limit while the device is
  offline. A row with no owner (Local profile or signed out) is dropped without a copy.
- **Deletion / propagation**: capture stops (and the stored opt-in flag is reconciled to off) when the
  user turns a tracking toggle off or revokes the matching runtime permission in system settings
  (`SettingsViewModel.refreshPermissionState`, issue #721) — a revoked permission also makes the
  capture workers no-op rather than crash. On an explicit logout or profile switch, `LocalDataCleaner`
  wipes the whole Room DB (`clearAllTables()`), the outbox included. A session that *expires*
  (failed 401 refresh, issue #3453) wipes everything except the unsynced outbox rows, which are
  tagged with `<profileId>:<userId>` and the server address (`ownerServerUrl`, issue #4316), hidden
  from the sync path, and released only when that same user signs back in at that address; a
  different user's login deletes them. At another address, or with no recorded address (kept by an
  older app), they stay held until the user answers: confirming sends them, **Discard all** on the
  Unsent Items screen moves them to Possible losses (issue #4329; if it cannot be written they stay
  held), and **Not the same** keeps them (issue #4327). Held rows are also deleted by logout, a profile switch or removal, and
  the 500-row cap. Moving to another server from the login screen asks before discarding them. The
  retained rows never leave the encrypted DB unconfirmed and are never logged. Deleting the matching server
  contact does not cascade to the outbox; instead the queued interaction syncs unassociated per
  ADR-0009 (its stale link is dropped on the next sync).
- **Backups**: none — device-local, deleted with the DB; nothing here is in any server backup (§10).
  The *synced* counterpart (the server Activity) follows §1's lifecycle once created.
## 9. Browser-side storage (frontend SPA)

- **`localStorage`**: holds only `user_info` (id/username/admin flag/self-contact UID) and UI
  preferences — no auth token, no contact PII (`frontend/src/auth.ts#logoutUser`; pinned as a
  regression by the #419 Playwright spec asserting no long-lived credential ever lands in
  `localStorage`/`sessionStorage`/`IndexedDB`/URL). Cleared on logout (`auth.ts#logoutUser`).
- **`sessionStorage`**: the add-note/add-activity dialogs persist an in-progress draft under
  `mycorrhizal:draft:*` so a 401, crash, or killed tab does not lose typed work (`#557`). The value
  is that dialog's form fields — note content, or activity title/description/location — plus the
  selected calendar day; it is tab-scoped, best-effort, never read by the service worker, and removed
  on save, explicit discard, and logout (`frontend/src/utils/sessionDraftStorage.ts#clearAllSessionDrafts`,
  `frontend/src/auth.ts#logoutUser`). It is not a credential.
- **Auth token**: httpOnly session cookie — never readable by JS or the service worker, so there is
  nothing for either to leak or need to clear.
- **Service worker cache**: `frontend/src/service-worker.ts` precaches only the static build (app shell)
  and runtime-caches same-origin `.png` requests (CRA's default scaffold route, `StaleWhileRevalidate`,
  LRU-capped at 50 entries). It never intercepts API calls — contact photos ship as base64 data URIs
  *inside* JSON API responses (`models/contact_record.go`'s `buildMedia`/`photostore`), not as separate
  image requests, so no contact PII ever passes through this cache. **No IndexedDB usage anywhere in the
  frontend.**
- **Backups**: not applicable — device-local, ephemeral, not part of any server backup.

## 10. Backups

- **Where / who**: operator-controlled, off-instance storage the operator chooses (`docs/deployment.md`
  Backups section). `make backup` (`backend/cmd/backup/main.go` → `database.BackupSnapshot`,
  `backend/database/backup.go`) takes a live `VACUUM INTO` snapshot — safe under WAL, verified with
  `PRAGMA integrity_check` before it's considered valid — of the SQLite file; photos/attachments are
  backed up separately (`rsync`, since they're plain files, not DB rows). Access is operator access:
  whoever can read the filesystem/backup store the snapshot lands in can read it, and the app itself
  never re-reads a backup file (the restore drill only ever creates its own fresh snapshot, in a
  scratch directory it deletes afterwards).
- **Automatic pre-migration snapshots (issue #530)**: separately from operator-run `make backup`,
  `database.InitDB` (server startup) and `make migrate-up` take a `VACUUM INTO` snapshot of the
  SQLite file *before* every schema migration and refuse to migrate if they cannot write one
  (`backend/database/premigration_backup.go`). They land in a `pre-migration/` directory beside
  `SQLITE_DB_PATH` (`MYCORRHIZAL_PRE_MIGRATION_BACKUP_DIR` moves it), named
  `<db-stem>-pre-migration-<from>-to-<to>-<timestamp>.db`. Same content, sensitivity, and at-rest
  encryption inheritance as an operator backup (below) — but **database only**, no photos or
  attachments, since migrations don't touch those. Retention is operator-owned exactly like the
  rest of §10: the app writes these and never deletes them, so a rotation cron must exclude the
  `pre-migration/` directory (it holds the rollback points a bad-release recovery depends on —
  `docs/operations/migration-recovery.md`).
- **Confidentiality / encryption**: a snapshot is a **complete copy of sensitive data at full
  sensitivity** (issue #420) — `private`/`secret` fields, email addresses, password/API-token
  hashes, TOTP recovery-code hashes, WebAuthn passkey public keys, the audit trail, and still-in-window soft-deleted rows. It
  inherits the DB's field-level at-rest encryption: encrypted columns travel as `encv1:` ciphertext
  and the wrapped DEK (`data_encryption_keys`) travels with them, but it carries the same
  FTS-plaintext exception as the live DB, and the photos/attachments directories are plaintext
  files. The master key (`DATA_ENCRYPTION_KEY`, else HKDF-derived from `JWT_SECRET_KEY`) is **never
  in the backup** — a stolen backup alone yields ciphertext + hashes + the FTS-plaintext set, and a
  restore under a different key fails closed at boot. A JWT-derived master key means rotating
  `JWT_SECRET_KEY` makes old snapshots undecryptable; a dedicated `DATA_ENCRYPTION_KEY` decouples
  them. Full operator statement: `docs/deployment.md`'s "Backup confidentiality & retention".
- **Retention**: **entirely operator-owned** — this app has no built-in backup rotation, expiry, or
  auto-deletion of old backup files, and deliberately won't (an app that can expire backups gives an
  attacker running as the app the same power — issue #505). A cron-scheduled `make backup` will
  accumulate snapshots forever unless the operator adds their own retention (e.g. a
  `find -maxdepth 1 -mtime +N -delete` outside this app — non-recursive so it never reaches the
  `pre-migration/` rollback points).
- **Immutability** (issue #505): the app's backup-write surface (`database.BackupSnapshot`, behind
  `make backup` and the automatic pre-migration snapshot) is **write-new-only** — it refuses to
  overwrite, removes only the temp it reserved, and no code path anywhere deletes, truncates,
  re-encrypts, or rotates an existing backup or pre-migration snapshot. On-host that is a barrier
  against the app's *own bugs* only; the app's uid can still `rm` its own files. Immutability against
  a **compromised host** (ransomware, code-exec as the app) is achieved by the operator putting
  backups where the app holds no credential to reach them — a pull-based off-host copy (the
  documented default) or object-locked remote storage — so a compromise of the app host cannot reach
  what is already off it. Runbook + verify-by-trying: `docs/deployment.md` → "Backup immutability &
  ransomware resistance".
- **Authenticity** (issue #943): a snapshot is signed. `make backup` writes a detached
  HMAC-SHA256 manifest (`<snapshot>.manifest.json`, `backend/database/backup_signature.go`) keyed by
  the at-rest master key derived with HKDF domain separation (`atrest.BackupSigningKey`), and
  `make backup-verify` authenticates the database piece against it, failing closed on a missing or
  invalid signature (a legacy unsigned set requires the explicit `BACKUP_ALLOW_UNSIGNED=1` opt-out).
  The key is never in the backup, so an attacker with write access to the backup store cannot forge a
  manifest for a substituted file or silently strip one. Scope: the **database** piece only — the
  operator-copied photo/attachment directories stay unsigned — and it does not stop replay of an older
  validly-signed snapshot; the restore drill's freshness signal and off-host storage are the controls
  there.
- **Deletion / propagation**: **does not happen automatically, ever** — deleting/purging live data has no
  effect on already-taken backup files. This is the one place in the whole lifecycle where "deletion
  propagates" is false by design, and `docs/deployment.md`'s Restore section already documents the
  direct consequence: restoring a backup **resurrects** anything that was soft-deleted (but not yet purged) as
  of that snapshot, since a file-level restore has no concept of "these rows were mid-undo-window".
  Soft-deleted data ages out of backups in two steps: it stops appearing in *new* snapshots once the
  purge window (default 30 days, `DELETED_RETENTION_DAYS`) passes, but it survives in every snapshot
  that predates that purge until the operator deletes the snapshot. There is no partial/selective
  restore.
- **Restore-environment security**: a restore is a point-in-time rollback; the automated restore
  drill (`backend/services/restore_drill_service.go`, issue #275) proves a snapshot restores into a
  scratch DB with matching row counts — and, since issue #420, that the snapshot's wrapped DEK
  unwraps under the current master key (`atrest.VerifyBackupDecryptable`), so a rotated/lost key is
  caught weekly in a throwaway DB rather than during a real disaster. The audit trail in a restored
  database is only as fresh as the snapshot.
- **Backups of backups**: N/A — recursion stops here by definition.
- **Verification**: `frontend/e2e/backupRestore.spec.ts` (full backup → destroy → restore round trip);
  `backend/services/restore_drill_service.go` + issue #275 (scheduled restore-drill job that proves a
  backup actually restores, not just that the file exists); `atrest.VerifyBackupDecryptable` +
  `restore_drill_service_test.go` (`TestRestoreDrillFailsWhenSnapshotNotDecryptable`,
  `TestRestoreDrillPassesWithEncryptedDatabase`, issue #420); `backend/database/backup_immutability_test.go`
  (issue #505 — write-new-only proven by trying overwrite/in-place-modify/neighbour-delete through the
  app's own primitive; a source walk fails on any in-app backup expiry/rotation function; the #530
  pre-migration rollback point survives a non-recursive routine rotation sweep); snapshot signing
  (issue #943) by `backend/database/backup_signature_test.go`
  (`TestVerifyBackupSignatureRejectsTamperedSnapshot`, `TestVerifyBackupSignatureRejectsSwappedManifest`,
  `TestVerifyBackupSignatureRejectsWrongKey`) and the CLI fail-closed behavior in
  `backend/cmd/backupverify/main_test.go` (`TestRunUnsignedSetFailsUnlessExplicitlyAllowed`,
  `TestRunTamperedManifestFailsClosed`); the operator-backup freshness heartbeat by
  `backend/services/alerting_conditions_test.go`
  (`TestBackupStaleConditionMeasuresOperatorBackups`).

## 11. Exports (CSV / vCard3 / vCard4 / jSContact / audit log / account bundle)

- **Where / who**: generated per-request and streamed directly to the HTTP response
  (`backend/controllers/export_controller.go`, `backend/controllers/account_bundle_controller.go`) —
  never written to disk server-side (no `os.WriteFile` anywhere in the export path). Once downloaded,
  the file is the requesting user's own device/browser — outside this app's retention control by
  definition (same boundary as any file a user saves from any web app). Issue #416 added a fifth export
  in this same category: `GET /audit/export` (`ExportAuditLog`), an unbounded CSV of the caller's own
  audit trail — same generation/no-server-copy shape as the other four. Issue #1259 added the sixth,
  `GET /export/account` (the account bundle), and #1260 the `mycorrhizal` import source that consumes it.
- **Retention**: nothing server-side to retain. An uploaded bundle is held only in the import session's
  memory for the wizard's lifetime (60-minute idle expiry, 6-hour hard cap; `services/mycorrhizal_import_session.go`)
  and is never written to disk. Import never reuses the bundle's UUID primary keys (issue #1355): each created
  row gets a fresh ID in the destination account, so importing never references or collides with another
  account's rows.
- **Deletion / propagation**: nothing to delete — there is no export artifact that outlives the request.
  CSV-formula-injection payloads are neutralized on every CSV path *before* the export leaves the server.
  Sensitivity filtering, however, is **not** uniform across the six exports, and the split is deliberate
  (issue #861):
  - **vCard 3 / vCard 4 / JSContact** — sensitive-above-`normal` fields are filtered in the projection
    query (`sensitivity` classification, ASVS 8.3.4), re-includable only via the explicit
    `?include_sensitive=true` opt-in. These are the copies that can reach another person or another
    system, so they default-deny.
  - **The flat CSV (`GET /export`, `ExportData`)** — carries **every** sensitivity and **every** status,
    including `private`/`secret` rows and unconfirmed `status: suggested` relationship edges, each
    labelled by its own `Sensitivity`/`Status` column. Since the hobby backfill (issue #1738) moved
    hobbies out of `Preference` into `Card.PersonalInfo`, its `PERSONAL_INFO` section carries every such
    entry with its `CRMEnvelope.PersonalInfoMeta` (sensitivity, favorite, notes, provenance) in their own
    columns; withholding them would lose the only full-fidelity copy of that data. It takes no `sections`/`include_sensitive`
    params at all (stated in `openapi.yaml`'s `/export` description). Rationale: this is the user's own
    full personal-data backup landing on their own device — not a share to another party — and it is the
    only full-fidelity export the app offers, so filtering it would be silent data loss in the one file a
    user relies on to hold everything. Its CONTACTS section carries every canonical contact field —
    structured name parts, organisation/title, anniversary, `Archived`/`Favorite` flags and compact-JSON
    `Emails`/`Phones`/`URLs`/`IMPPs` columns after `Target Closeness` and before custom fields (issue
    #4090). The CSV import wizard maps ordinary contact columns only: periods, ambient, target closeness,
    archived, favorite and those JSON arrays stay unmapped and are named losses (issue #4097); the account
    bundle is the full restore path. Sensitivity is a rule about copies that leave the instance, not an
    access-control tier against the owning user. Pinned by
    `backend/controllers/export_csv_full_fidelity_test.go`
    (`TestExportCSV_IsFullFidelityBackup_UnlikeVCard`), which asserts both halves — CSV withholds
    nothing, vCard withholds exactly the sensitive rows — over one seeded dataset, with a
    normal-sensitivity control paired to every absence check. Making the CSV filter is a policy change,
    not a bug fix.
  - **The account bundle (`GET /export/account`, `ExportAccountBundle`, issue #1259)** — the second
    full-fidelity exception, for the same reason as the CSV: it carries every sensitivity and every
    `status: suggested` row with no `include_sensitive` parameter at all. It is the versioned,
    re-importable document that moves a user's own data between their own instances (server-to-server,
    or a local-only profile attaching to a remote server), so withholding there would be silent data
    loss on the user's own migration. Photos are embedded as base64 data URIs (size-capped), and
    attachments are listed by metadata only with the omission recorded in the document. The bundle is
    capped at `services.MaxMycorrhizalBundleSize` (64 MiB, the import's limit): a larger export is
    refused up front with a structured 507 rather than producing a bundle no destination would accept
    (issue #1313). The bundle also records the account's "Me" self-contact uid (`self_contact_uid`,
    issue #1375) — an identifier of a contact already in the bundle, not new data — so an import can
    merge it onto the destination's own Me instead of duplicating it. Pinned by
    `backend/services/account_bundle_test.go` (scoping + full-fidelity + round-trip) and
    `backend/services/account_bundle_self_contact_test.go`.
  - **Entities in the exports (issue #2300, ADR 0043 decision 7)**: the account bundle and the CSV backup
    carry reusable entities, their links and entity custom-field values with every sensitivity (the same
    full-fidelity exception as above); vCard/JSContact/CardDAV carry only the projected primary ORG/ADR.
    Shape, restore rules and the named loss: [`docs/import/entity-backup.md`](../import/entity-backup.md).
  - **The audit-log export's** `before_snapshot` column is omitted unless the caller explicitly passes
    `?include_snapshots=true`: it is already credential-redacted at write time (`auditDenyList`,
    `models/audit.go`) but is **not** filtered by contact-field sensitivity the way the three
    neutral-`Card` exports are, so it is gated behind its own explicit opt-in rather than reusing
    `include_sensitive`.
- **Auditability (issue #444)**: a *sensitive* export (`?include_sensitive=true`) is **not**
  individually recorded in the audit log — a documented decision, not an oversight. The export handlers
  are strictly read-only: they never write to any audited entity, so an export leaves no audit row today,
  and the `include_sensitive` opt-in is not logged anywhere. Rationale, deliberately narrow: the audit
  log exists for entity-CRUD and auth-lifecycle events, exports are the caller's own data leaving to the
  caller's own device, and every export (sensitive or not) is already visible to the operator via the
  structured request log. The day an export is made to *move data to another party* (contact shares do
  exactly this via the same `IncludeSensitive` flag), the cross-user path is treated as the higher bar —
  see `pii-inventory.md` and ASVS 1.5.1's share coverage — and a future re-evaluation would add an
  audit op token (requiring a migration, the audit `CHECK` constraint, `openapi.yaml`, the API baseline,
  and the frontend mirror) rather than an unconstrained row.
- **Backups**: not applicable.

## 12. Import wizard staging

- **Where / who**: `ImportSessionManager` (`backend/services/import_session.go`) — **in-memory only**,
  never persisted to disk or DB.
- **Retention**: `sessionExpiry = 15 * time.Minute` (`import_session.go:18`). A tiny post-confirm
  tombstone (`confirmedImport`) survives a little longer so a client that lost the confirm response can
  retry idempotently, but it holds only the result/owner/expiry, not the original uploaded rows.
- **Deletion / propagation**: expires on its own timer; also fully lost on process restart (in-memory,
  by design — an import mid-flight during a restart must be redone, which is an acceptable trade for
  never writing uploaded-but-unconfirmed contact data to disk).
- **Backups**: never — can't be backed up if it was never persisted.

### 12a. Monica import assistant session (issue #549)

- **Where / who**: `MonicaImportManager` (`backend/services/monica_import_session.go`) — **in-memory
  only**, one session per active Monica import wizard. Unlike §12 it holds a *third-party credential*:
  the user's Monica **API token**, kept on the `*monica.Client` for the session's lifetime so the
  background fetch can page the Monica API. Also holds the fetched account snapshot and the mapped
  review plan.
- **Retention**: sliding `monicaSessionExpiry = 60m` (longer than §12 because the rate-limited fetch
  alone can take minutes), hard-capped at `monicaSessionMaxLifetime = 6h`. Expiry slides on every
  status/preview poll; a forgotten browser tab still ages the session — and the token — out.
- **Deletion / propagation**: dropped on `cancel`, on expiry, and on process restart. The token is
  **never logged** (a test asserts it never appears in the structured log) and **never persisted** —
  there is no config row, no DB column, no file. Avatars fetched with it during `processAvatars`
  become ordinary contact photos (covered by the contact-photo lifecycle, §1) once the import commits;
  the token itself is not stored alongside them.
- **Backups**: never — nothing is persisted.

### 12b. Meerkat import assistant session (issue #550)

- **Where / who**: `MeerkatImportManager` (`backend/services/meerkat_import_session.go`) — an
  in-memory session **plus the uploaded Meerkat SQLite file on disk**: `os.MkdirTemp` +
  `meerkat.sqlite` written `0600` under the OS temp dir, one directory per session. The file is a
  copy of the user's own Meerkat CRM database; the reader (`backend/meerkat/reader.go`) opens it
  `mode=ro`, validates the SQLite magic header first, and never writes/migrates/executes anything
  from it (hostile-input handling; coordinates with #432/#415). The parsed snapshot and mapped
  review plan are held in memory.
- **Retention**: sliding `meerkatSessionExpiry = 60m`, hard-capped at
  `meerkatSessionMaxLifetime = 6h`; the expiry slides on every status/preview poll.
- **Deletion / propagation**: the temp directory is `os.RemoveAll`'d on `cancel`, on expiry
  (`CleanupExpired`), and whenever the session is dropped; a process restart loses the in-memory
  session and the OS reclaims the temp dir. Nothing about the upload is written to the application
  database. Imported contacts follow §1's lifecycle once the import commits.
- **Backups**: never — the temp file lives outside any backed-up path and is deleted with the
  session.

### 12c. Meerkat live-API import session (issue #2013)

- **Where / who**: the same `MeerkatImportManager`, for sessions opened by `POST
  /contacts/import/meerkat/connect`. The session holds a `meerkatapi.Client` — and so the user's
  Meerkat **API token or password-login session token, in memory only** — plus the fetched snapshot
  and mapped plan. The password itself is used once at login and not retained. No file is written
  except the contact photos the import saves after commit.
- **Retention**: as §12b (sliding 60 min, 6 h hard cap).
- **Deletion / propagation**: on finish, `cancel` or expiry the credential is wiped (`Client.Close`);
  a password-login session is also logged out on the Meerkat side (best effort). A process restart
  runs neither: the in-memory credential is simply lost, no Meerkat-side logout happens, and a
  password-login session token stays valid on Meerkat until it expires there. API tokens are the
  user's own and are never revoked. Credentials are never logged or echoed in a
  response (`TestMeerkatAPI_NoCredentialInAnyResponse`). Imported contacts and photos follow §1 once
  committed.
- **Backups**: never — nothing about the connection is persisted.

## 13. External integration configs & credentials (WebDAV / Paperless / GeoPulse / Immich / Seafile, CardDAV/CalDAV subscriptions, link field types)

- **Where / who**: one config row per user per integration, app-password/API-key encrypted at rest
  (`services/credential_crypto.go`); the plaintext credential is never returned by the read endpoint.
  The saved subscriptions (`contact_subscriptions`, `calendar_subscriptions`) carry a remote URL — which
  commonly embeds a per-user sync token — plus an optional encrypted password; `link_field_types` is
  user-authored display config with no credential.
- **Retention**: soft-delete with the T26 partial-unique-index pattern (a user may remove and
  re-add a connection without a soft-deleted ghost blocking it). After `DELETED_RETENTION_DAYS`,
  `PurgeSoftDeletedRows` (`backend/services/purge_service.go`) hard-deletes the row — before issue
  [#978](https://github.com/DrewBrunning/mycorrhizal-crm/issues/978) only `ImmichConfig` was in the T26
  purge list, so the other encrypted credentials, the token-bearing subscription URLs, and
  `LinkFieldType` lived forever and travelled into every backup.
- **Deletion / propagation**: hard-deleted on account removal (`admin_user_controller.go`), and by the
  T26 purge once the undo window closes. **Deleting the connection here never deletes anything in the
  external service** — Immich/Paperless/Seafile/WebDAV content lives entirely under the user's own
  account on their own external service; this app only ever stores a reference/credential, never a
  durable mirror of that content. That boundary is deliberate, not a gap: this app has no authority to
  delete data the user manages in a separate product.
- **GeoPulse location data is never stored (issue #160, ADR 0033).** The "log activity from location
  history" flow reads one day of stays and nearby photo metadata live, returns them as an ephemeral
  suggestion list, and persists nothing — coordinates, durations and photos are not written anywhere
  and are not logged: the client logs only the request path, and every transport failure is
  URL-redacted before it is wrapped, returned or logged, so the coordinate-bearing query string
  cannot reach a log line or an API response (`backend/services/geopulse_client_test.go`,
  `TestGeoPulseClient_CoordinateBearingURLNeverAppearsInErrors`). Only a suggestion the user confirms
  becomes data: an ordinary `Activity` (place label, time, user-chosen contacts, opaque
  `geopulse:stay:<id>` `external_ref`), which follows the Activity lifecycle in §1. Removing the
  `GeoPulseConfig` keeps those activities.
- **Backups**: only the encrypted credential row (until purged); the external content is that service's
  own backup story.
- **Verification**: `backend/services/purge_service_test.go`
  (`TestPurgeSoftDeletedRows_PurgesSoftDeletedConfigsAndSubscriptions`, one sub-case per config/
  subscription model).

## 14. Operational self-check results (`operational_check_results`) — not user data

- **Where / who**: one row per named self-check (`db_integrity_check`, `restore_drill`, and an
  internal `_db_write_probe`), written by the scheduled jobs and read by the deep `GET /health`
  endpoint (issue #421). No `user_id` — it is server-global operational bookkeeping, like
  `job_executions`.
- **What it contains**: a check name, an `ok`/`failed`/`error` status, a timestamp, and a short
  detail string (an `integrity_check` problem line, or a restore-drill row-count mismatch such as
  `contacts: live=10 restored=9`). **No contact data, no credentials, no PII.**
- **Retention / deletion**: hard state, upserted in place — at most one row per check name, each
  overwritten on the next run. Not tied to any user, so account deletion neither touches nor needs
  to touch it. Dropped wholesale by migration `000038`'s `down.sql`.
- **Backups**: included in the DB snapshot like any other table; carries nothing sensitive, so it
  needs no special handling in the backup-confidentiality boundary (§10).

## 15. Alert state (`alert_states`) — not user data

- **Where / who**: one row per alert condition (`backup`, `disk_space`, `sync:contact_sync`, …),
  written by the scheduled alert evaluator (`alert_eval`, issue #428) and read only by that same
  job. No `user_id` — server-global operational bookkeeping, like `operational_check_results` and
  `job_executions`.
- **What it contains**: a condition key, an `ok`/`alerting` state, the timestamp it entered that
  state, a consecutive-failure count, and a short sanitized detail string (e.g.
  `disk usage 92% of /var/lib/mycorrhizal`, or a subsystem's last error as already sanitized into
  `system_events`). **No contact data, no credentials, no PII.**
- **Retention / deletion**: hard state, upserted in place — at most one row per condition, each
  overwritten on the next evaluation. Not tied to any user, so account deletion neither touches nor
  needs to touch it. Dropped wholesale by migration `000040`'s `down.sql`; the next evaluator run
  rebuilds every row from current subsystem health.
- **Backups**: included in the DB snapshot like any other table; carries nothing sensitive, so it
  needs no special handling in the backup-confidentiality boundary (§10). Excluded from the
  restore-drill row-count comparison for the same reason as `system_events` /
  `operational_check_results` — the evaluator writes it in the snapshot-vs-live window.

## 16. Background job runs (`job_runs`) — not user data

- **Where / who**: one row per scheduled-job invocation (`daily_reminders`, `calendar_sync`,
  `reach_out_detection`, the purge jobs, …), written by `main.go`'s job wrapper and read only via
  an admin API session (`GET /admin/job-runs`, `GET /admin/job-runs/health`, issue #391). No
  `user_id` — server-global operational bookkeeping, like `job_executions` /
  `operational_check_results` / `alert_states`. Not in any CardDAV/CalDAV projection, not in the
  Android offline mirror.
- **What it contains**: job name, trigger (`scheduled`/`initial`/`manual`), start/finish timestamps,
  duration, result (`success`/`failure`/`skipped`), an optional items-processed count, a short
  `detail` string, and the `correlation_id`. The free-text `error`/`detail` fields are sanitized +
  length-capped by `models.RecordJobRun`; the model carries no high-cardinality fields (no contact
  IDs, no raw URLs) by construction — same posture as `system_events`.
- **Retention**: `JOB_RUN_RETENTION_DAYS` (default 30, `config/config.go`) — short by design, same
  reasoning as `SYSTEM_EVENT_RETENTION_DAYS`: long enough to see a slow-creep duration trend, short
  enough to bound growth on a single-file database.
- **Deletion / propagation**: `PurgeExpiredJobRuns`
  (`backend/services/job_run_purge_service.go`) hard-deletes rows whose `started_at` is older than
  the window, daily via cron (`backend/main.go`) under the `job_run_purge` job lock.
  `JOB_RUN_RETENTION_DAYS<=0` is treated as "disabled", never "delete everything". Not tied to any
  user, so account deletion neither touches nor needs to touch it. Dropped wholesale by migration
  `000041`'s `down.sql`.
- **Backups**: included in the DB snapshot like any other table; carries nothing sensitive, so it
  needs no special handling in the backup-confidentiality boundary (§10).
- **Verification**: `backend/models/job_run_test.go`, `backend/services/job_run_health_test.go`,
  `backend/services/job_run_purge_service_test.go`,
  `backend/embedded/jobs_test.go` (`TestRunJob_RecordsOutcome`).

## 17. Import run history (`import_runs`) — user-scoped operational bookkeeping

- **Where / who**: one row per **confirmed** contact import (issue #651), written by
  `models.RecordImportRun` from `ImportSessionManager.Confirm` / `.ConfirmVCF` after the import
  transaction commits, and read only by its owner via `GET /api/v1/contacts/import/history`
  (newest 50; the per-run issues through `GET /api/v1/contacts/import/history/{id}`). Unlike §14–§16, it **is** user-scoped: `import_runs.user_id` is the user who ran the
  import. Distinct from §12 (the in-memory wizard staging that holds the *uploaded rows*) — this is
  the durable *outcome summary* only.
- **What it contains**: the source format token (`csv` / `vcf` / `jscontact` / `records` / `monica` /
  `meerkat` / `mycorrhizal`), the ImportResult counts (total processed / created / updated / skipped),
  an error **count**, and (issue #2463) the **per-row issues** of the rows that were skipped or
  failed: the 1-based row number, a display name (for Monica/Meerkat/bundle imports the engine's
  record label, e.g. `contact 7 (Jane Doe)`), the status (`skipped` / `failed`) and the reason.
  **Email, phone and every other field value are never stored** (blanked before the insert); at most
  `models.MaxImportRunIssues` (1000) issues per run are kept, in the `issues` JSON column with
  `issue_count` alongside. It can answer "which row was skipped and why", not "what did the row
  contain". Runs recorded before migration `000093` have `issues = '[]'` and are not backfilled. A
  display name is personal data about the user's contacts, so the issues are owner-only (every query
  is `user_id`-scoped; `GET /contacts/import/history/{id}` is a 404 for anyone else's run), are not
  returned by the list endpoint, and never leave the instance: not in sync, shares, the CSV export or
  the account bundle. Import rows are pre-contact data with no `normal|private|secret` class, so the
  sensitivity query filter does not apply.
- **Retention**: no dedicated purge job. An import is a rare, human-initiated action, so the table's
  growth is self-bounding (a handful of rows per user per year); the read endpoint caps its own
  output at 50. Rows are immutable once written — no update path.
- **Deletion / propagation**: hard-deleted with the rest of the account by `DeleteUser`
  (`admin_user_controller.go`, `Unscoped().Where("user_id = ?", …).Delete(&models.ImportRun{})`) —
  it is in the manual-cascade checklist and pinned by `controllers/delete_cascade_coverage_test.go`
  (bucket `go-cascade-user`). Not in any CardDAV/CalDAV projection, not in the Android offline
  mirror. Dropped wholesale by migration `000042`'s `down.sql`.
- **Backups**: included in the DB snapshot like any other table; carries imported-row names and reasons but
  no field values, so it needs no special handling in the backup-confidentiality boundary (§10).
- **Verification**: `backend/database/migrate_import_runs_test.go`,
  `backend/database/migrate_import_run_issues_test.go`,
  `backend/services/import_session_history_test.go`,
  `backend/controllers/import_history_controller_test.go`,
  `backend/controllers/delete_cascade_coverage_test.go` (`import_runs` seeded + swept in the
  DeleteUser sweep).

## 18. Prometheus metrics (`GET /metrics`, in-process) — not user data, not persisted

- **Where / who**: process memory only. A hand-rolled registry (`backend/metrics/`) holds counters
  and gauges that the middleware, the scheduled-job wrapper, and `models.RecordSystemEvent` update
  on the hot path; the values are rendered on demand at `GET /metrics` (issue #389). The endpoint
  is registered only when `METRICS_TOKEN` is set and every scrape is bearer-authenticated.
- **What it contains**: aggregate operational numbers with **bounded-cardinality labels only** —
  HTTP method / matched route *template* / status code, background-job name + result,
  `system_events` type/component/result, DB connection-pool counts, Go-runtime stats, and storage
  byte totals (SQLite file size, filesystem free/total). No `user_id`, no contact IDs, no raw
  request paths, no free text, no credentials. The route label is `c.FullPath()` (the registered
  template, never the concrete path), so an unbounded ID space cannot leak in.
- **Retention / deletion**: none — the counters live only in RAM, start at zero on every process
  start, and are never written to the database or any file. Account deletion neither touches nor
  needs to touch them. Restarting the container is a full reset.
- **Backups**: not applicable — nothing is persisted, so nothing is in a snapshot.

## 19. Update-availability check (`UPDATE_CHECK_ENABLED`) — outbound call, sends nothing

- **Where / who**: an opt-in, admin-triggered outbound `GET` to the GitHub releases API
  (`https://api.github.com/repos/DrewBrunning/mycorrhizal-crm/releases/latest`, issue #650), made at
  most once per 6h (memoized in process memory, `backend/services/update_check.go`) when the admin
  system-status endpoint is read and `UPDATE_CHECK_ENABLED` is set. Off by default — see
  `docs/security/asvs-l2.md`'s P6 for the position.
- **What it contains**: nothing sent. The request carries no user data, no PII, no config — the body
  is empty and only an `Accept`/`User-Agent` header goes out. The response's `tag_name` is compared
  against the running build's version; the tag string is the only thing held in memory (cached 6h).
- **Retention / deletion**: nothing to delete — the fetched tag lives in a process-memory cache and
  vanishes on restart. No database rows, no files.
- **Backups**: not applicable — nothing is persisted, so nothing is in a snapshot.

## 20. Storage-growth history (`storage_samples`) — not user data

- **Where / who**: one row per daily sampling of the on-disk footprint (issue #652), written by the
  `storage_sample` scheduled job (`services/storage_sample_service.go`) and read only via the admin
  `/admin/system-status` surface. No `user_id` — instance-wide operational bookkeeping, the same
  shape as `job_runs` / `system_events`. The `alert_states` row keyed `storage_threshold` (the
  hysteresis state behind the tiered threshold) is §15's table, not this one.
- **What it contains**: `taken_at` plus five byte counts — database (main file + `-wal` + `-shm`),
  filesystem used/total, profile-photo directory, attachment directory. **No contact data, no
  credentials, no PII.**
- **Retention / deletion**: `STORAGE_SAMPLE_RETENTION_DAYS` (default 180, `config/config.go`) — the
  sampler deletes rows older than the window in the same scheduled run that writes, so the table is
  bounded by construction. `<= 0` is treated as "use the default", never "delete everything". Hard
  delete (no `deleted_at`, backend/AGENTS.md trap #7). Not tied to any user, so account deletion
  neither touches nor needs to touch it. Dropped wholesale by migration `000043`'s `down.sql`.
- **Backups**: included in the DB snapshot like any other table; carries nothing sensitive, so it
  needs no special handling in the backup-confidentiality boundary (§10). Excluded from the
  restore-drill row-count comparison for the same reason as `system_events` / `job_runs` — the
  sampler writes it in the snapshot-vs-live window.
- **Verification**: `backend/database/migrate_storage_samples_test.go`,
  `backend/services/storage_sample_service_test.go`,
  `backend/controllers/system_status_controller_test.go` (`TestGetSystemStatus_StorageTrendBlock`).

## 21. Import source links (`import_source_links`) — user-scoped source-import ledger

- **Where / who**: one row per entity produced by a *source* import — a Meerkat database or a Monica
  snapshot (ADR 0007, issues #351/#353) — written by `services.ExecuteSourceImport`
  (`backend/services/import_source.go`) inside the same transaction that creates the mapped rows, and
  read back on the next run of the same import. Keyed by `(system, external_id, user_id)`, it is the
  idempotency ledger for source imports (CON-04, issue #459): a row already present means "already
  imported" and is skipped. `user_id` is the importing user; every read/write is owner-scoped
  (backend/AGENTS.md trap #5). Distinct from §12 (the in-memory wizard staging that holds *uploaded rows*) and
  §17 (`import_runs`, the durable *outcome summary* of file imports) — this is the per-entity *source
  identity* ledger that makes re-runs non-duplicating.
- **What it contains**: the source system token (`system`), the source row's own identity namespaced
  per entity kind (`external_id`, e.g. `contact/7`), the local entity kind and identity (`entity_kind`
  ∈ contact|relationship|household|circle|tag|gift|preference|activity|note|reminder; `entity_uid` — a
  VCardUID for contacts, the UUID PK for UUID-PK entities, `id:<n>` for uint-PK rows), and the
  importing `user_id`. **No contact field values, no free-text content** — it records *which* source
  rows were mapped to *which* local rows, not what they said.
- **Retention**: no dedicated purge job. A source import is a rare, human-initiated action, so the
  table's growth is self-bounding (a handful of rows per imported source row, written once). Rows are
  immutable once written — no update path; a re-run only *reads* them to skip. No CardDAV/CalDAV
  projection and no Android offline mirror.
- **Deletion / propagation**: hard-delete (no `deleted_at`, per ADR 0004's edge/join-row class and the
  migration's own doc comment) — a link is a ledger fact, not user-authored content with an undo
  button. Removed with the account by `DeleteUser` via the `ON DELETE CASCADE` FK to `users` (the
  `fk-cascade-user` bucket in `controllers/delete_cascade_coverage_test.go`). Dropped wholesale by
  migration `000045`'s `down.sql` (documented there as destroying re-import idempotency, not user data).
- **Backups**: included in the DB snapshot like any other table; carries source identifiers and no
  sensitive content, so it needs no special handling in the backup-confidentiality boundary (§10).
- **Verification**: `backend/services/import_source_test.go`
  (`TestExecuteSourceImport_IsIdempotent`, `TestExecuteSourceImport_ScopesByUser`,
  `TestExecuteSourceImport_DuplicateSourceRefSkipsSecond`,
  `TestExecuteSourceImport_AlreadyImportedGraphSkipped`), `backend/services/monica_import_test.go`
  (`TestMonicaImport_ReRunIsIdempotent`), `backend/services/meerkat_import_test.go`
  (`TestMeerkatImport_ReRunIsIdempotent`), `backend/controllers/delete_cascade_coverage_test.go`
  (`import_source_links` seeded + swept in the DeleteUser sweep, bucket `fk-cascade-user`).

## 22. Idempotency keys (`idempotency_keys`) — user-scoped retry-replay bookkeeping

- **Where / who**: one row per `(user_id, idempotency_key)`, claimed by
  `middleware.IdempotencyMiddleware` on the first authenticated `POST` that carries an
  `Idempotency-Key` header (CON-04, issue #459, ADR 0010). `user_id` is the calling user; the middleware
  reads/writes only that user's own rows. Distinct from §21 (`import_source_links`, the per-source-entity
  import ledger) — this is the general inbound-mutation retry guard for the REST API.
- **What it contains**: the opaque client key, the request `method` + concrete request path, a
  SHA-256 `request_fingerprint` over method+request target+body (to reject a key reused for a *different*
  request), a `state` (`pending` → `completed`), and — on a 2xx — the stored `response_status` and
  `response_body` that later retries replay verbatim. A `completed` row with `response_status = 0` is
  the terminal-but-unreplayable marker: the handler's write committed but the response could not be
  stored, so a retry is refused rather than re-run (issue #995). `response_body` is a copy of the
  handler's response, so for a create it holds the serialized new entity (the same class of copy as a
  `webhook_deliveries` payload, §18). No credentials; nothing the caller did not already send or
  receive.
- **Retention**: `IDEMPOTENCY_KEY_RETENTION_HOURS` (default **24**, `config/config.go`), anchored on
  `created_at` (when the key was claimed). `PurgeExpiredIdempotencyKeys` hard-deletes older rows on a
  6-hour job-locked cron (`services/idempotency_purge_service.go`), the same shape as the
  webhook-delivery purge (§18). The window is short by design: a key protects one client operation
  across its retries, which happen within seconds to minutes. `IDEMPOTENCY_KEY_RETENTION_HOURS <= 0`
  is treated as "disabled", never "delete everything". No CardDAV/CalDAV projection, no Android
  offline mirror.
- **Deletion / propagation**: hard-delete (no `deleted_at` — transient bookkeeping, ADR 0004's
  operational-row class). Removed with the account by `DeleteUser`'s explicit enumeration
  (`go-cascade-user` bucket in `controllers/delete_cascade_coverage_test.go`). Dropped wholesale by
  migration `000047`'s `down.sql` (documented there as losing only the dedup window, not user data).
- **Backups**: included in the DB snapshot like any other table; the `response_body` copy inherits the
  field-level at-rest encryption applied to the entities it echoes and is bounded by the 24h window,
  so it needs no special handling in the backup-confidentiality boundary (§10).
- **Verification**: `backend/services/idempotency_purge_service_test.go`
  (`TestPurgeExpiredIdempotencyKeys_RemovesOnlyExpired`,
  `TestPurgeExpiredIdempotencyKeys_NonPositiveRetentionDisables`,
  `TestPurgeExpiredIdempotencyKeysScheduled_JobLockGuards`),
  `backend/middleware/idempotency_test.go` (claim/replay/422/concurrent, plus
  `TestIdempotency_ResponseStoreFailure_RetryIsTerminalNotRerun`, `TestIdempotency_StalePendingRow_Terminal`,
  `TestIdempotency_CompletedWithoutStoredResponse_Terminal`, `TestIdempotency_TooLarge2xx_TerminalNotRerun` —
  issue #995's terminal-but-unreplayable cases),
  `backend/controllers/delete_cascade_coverage_test.go` (`idempotency_keys` seeded + swept in the
  DeleteUser sweep, bucket `go-cascade-user`).

## 23. Server-side sessions (`sessions`) — one row per interactive login

- **Where / who**: one row per login (password, 2FA completion, OIDC callback, device-grant exchange,
  and the post-password-change re-issue), written by `services.IssueSession` (issue #866, ADR 0017).
  `user_id` is the logging-in user; the `id` is a 256-bit `crypto/rand` value also carried in the
  JWT's `sid` claim. `AuthMiddleware` reads the row on every authenticated request.
- **What it contains**: `created_at`, `last_seen_at` (advanced, throttled to ~1/min, on each
  authenticated request), `expires_at` (absolute = `created_at + JWT_EXPIRY_HOURS`), a nullable
  `revoked_at`, and `user_agent` / `ip` captured at login for the management list. No secret — the id
  is an opaque key, useless without the separately-signed JWT — and no user content.
- **Retention**: a row is live until `revoked_at` is set (logout, password/2FA change, or an explicit
  `DELETE /sessions*`), until `expires_at` passes, or until it sits unused past
  `SESSION_IDLE_TIMEOUT_HOURS` (default 12; `0` disables idle enforcement, not the row). The
  job-locked `PurgeExpiredSessions` cron (6-hourly, `services/session_service.go`) hard-deletes rows
  past `expires_at` and rows revoked more than 24 h ago. Not disablable — an expired session row has
  no recovery value. No CardDAV/CalDAV projection; the Android offline mirror stores its own bearer
  token (§8), not these rows.
- **Deletion / propagation**: hard-delete (no `deleted_at` — operational-row class, ADR 0004).
  Removed with the account by `DeleteUser`'s explicit enumeration (`go-cascade-user` bucket in
  `controllers/delete_cascade_coverage_test.go`) and by the `ON DELETE CASCADE` FK to `users`.
  Dropped wholesale by migration `000053`'s `down.sql` (documented there as losing only the
  server-side revocation layer, not user data).
- **Backups**: included in the DB snapshot like any other table; carries no secret and is bounded by
  the absolute-expiry window, so it needs no special handling in the backup-confidentiality boundary
  (§10).
- **Embedded (Android local-only) shape**: the single local user's session is minted once per server
  start, travels only over the host's private pipe to an app-private Unix socket, and the host config
  disables idle enforcement (`SessionIdleTimeoutHours = 0`) and sets the absolute expiry to the range
  maximum, `JWT_EXPIRY_HOURS = 8760` (issue #1312, `embedded/host.go`) — a Local profile has no login
  surface to recover from a 401. Each start revokes the previous starts' sessions before minting
  its own (issue #1340), so exactly one live session row exists; revoked rows are then purged by the
  normal `PurgeExpiredSessions` grace window. The server-mode defaults above are unchanged.
- **Verification**: `backend/middleware/auth_lifecycle_test.go`
  (`TestAuthMiddleware_JWTRejectedAfterSessionRevoked`, `TestAuthMiddleware_JWTRejectedAfterIdleTimeout`,
  `TestAuthMiddleware_JWTWithoutSidClaimRejected`),
  `backend/services/session_service_test.go` (purge + revoke-all + job-lock),
  `backend/controllers/session_controller_test.go` (list/revoke scoping),
  `backend/routes/session_lifecycle_test.go` (password/2FA change revokes prior sessions end-to-end),
  `backend/controllers/delete_cascade_coverage_test.go` (`sessions` seeded + swept in the DeleteUser
  sweep, bucket `go-cascade-user`).

## 24. Request / access logs (structured stdout) — operator-owned retention

- **Where / who**: the app writes one structured JSON stream (pretty-printed when `LOG_PRETTY` is set)
  to **stdout** (`backend/logger/logger.go`), which the shipped Docker image leaves to the container
  runtime / Docker logging driver to capture (`docker compose logs -f mycorrhizal`). Nothing is written
  to a file inside the app or to the database, so there is no in-app log file that a rotation job could
  manage.
- **What it contains**: `user_id` (an integer, not a name/email), `request_id`, HTTP method, path (the
  query string is redacted to an allow-list — never search terms or ids), status, duration, client IP,
  and User-Agent. The redaction policy and the four leaks fixed in the #510 review are in
  `pii-inventory.md` §3.3. No contact PII and no credential is written.
- **Retention — operator-owned and unbounded by the application.** The app has **no built-in log
  rotation, log-file lifecycle, or log TTL**: stdout belongs to the operator's log driver, and bounding
  it is the operator's call. A Docker deployment should set the driver's rotation —
  `docker run --log-opt max-size=10m --log-opt max-file=5`, or the equivalent `log-opts` in
  `daemon.json`/Compose (`logging.options.max-size` / `max-file`); a systemd deployment inherits
  `journald`'s `SystemMaxUse` / `MaxRetentionSec`. Pick a window that matches the instance's
  abuse-investigation need — `user_id` + IP is only useful while recent, so this is a data-retention
  decision, not just a disk-space knob.
- **Deletion / propagation**: bounded only by the operator's rotation policy. Logs are never synced to
  CardDAV/CalDAV or the Android mirror, and are not the database, so the app's backups (§10) never
  contain them.
- **Backups**: never, by the app — the log stream lives outside `SQLITE_DB_PATH` and outside the
  photo/attachment directories.

## 25. Push subscriptions & device registrations (`push_subscriptions`, `device_registrations`) — delivery addresses

- **Where / who**: one row per browser Web Push subscription (`push_subscriptions`: the push-service
  `endpoint`, the `p256dh` / `auth` keys, a `device_label`) and per native device registration
  (`device_registrations`: the FCM/APNs `token`, the `client`, a `device_label`), both `user_id`-scoped
  (backend/AGENTS.md trap #5) and both listed only to their owner (`GET /notifications/push-subscriptions`,
  `GET /notifications/devices`). They are the delivery addresses the reminder-push channel sends to;
  the endpoint and token identify a browser/app installation. Stored in plaintext. Neither is in any
  export, CardDAV/CalDAV projection or the Android offline mirror. Push is not registered at all in the
  embedded (local-only) shape.
- **Retention**: until removed — there is no TTL. A row also goes when the push service says the address
  is dead: a 404/410 from Web Push, or a permanent rejection for an FCM/APNs token, deletes it on the
  next send (`services/notification_service.go`). When the operator configures `APNS_RELAY_URL`
  (issue #3905), an APNs delivery POSTs the device token plus reminder title/body/data (the same
  minimal shape as FCM, no contact record) to that operator-configured HTTPS relay; the relay
  receives no persisted copy of contacts, and `APNS_RELAY_TOKEN` stays in operator env, never DB.
- **Deletion / propagation**: hard-delete (no `deleted_at` — edge/operational rows, trap #7). The user
  removes one from Settings (`DELETE /notifications/push-subscriptions/:id`,
  `DELETE /notifications/devices/:id`); `DeleteUser` removes every row for the account
  (`controllers/user_delete_cascade.go`, buckets `go-cascade-user` in
  `controllers/delete_cascade_coverage_test.go`). Removing a row does not unsubscribe the browser at the
  push service; a dead endpoint simply stops receiving.
- **Backups**: included in the DB snapshot like any other table. A restored backup can hold a
  subscription the user already removed elsewhere; the next send to it self-heals per the retention
  rule above.

## 26. Contact map: tile requests & address geocoding (`MAP_TILE_STYLE_URL`, `GEOCODER_PROVIDER`) — outbound, nothing persisted

ADR 0031, issue #694. Two distinct outbound flows with opposite sensitivity; neither adds a persisted
copy of anything.

- **Where / who**:
  - **Tiles** — the web/Android *client* (not this server) fetches vector tiles straight from the host
    in the MapLibre style served by the unauthenticated `GET /api/v1/config/map`
    (`MAP_TILE_STYLE_URL`, default OpenFreeMap). A tile request is inherently a viewport bounding box:
    it carries no marker, contact or address data. That host sees the client's IP and the areas viewed.
    The web SPA's Content-Security-Policy allows that one origin (interpolated from `MAP_TILE_STYLE_URL`
    by `docker/entrypoint.sh` into `$csp_tile_origin`) plus `worker-src 'self' blob:`; no other third-party
    origin is reachable from the page (`docker/nginx.conf`).
  - **Geocoding** — default **off** (`GEOCODER_PROVIDER=none`). When an operator enables `nominatim`
    (public OpenStreetMap instance) or `maptiler` (needs `GEOCODER_API_KEY`), one explicit user action
    sends **the address text of that one address** — street, city, region, postcode, country; never the
    PO Box/apartment/floor, the contact's name, or any other field — to the configured provider from
    this server (`backend/services/geocoder_client.go`), through the SSRF-guarded dialer. Both routes
    live in `backend/controllers/contact_address_controller.go`: the persisted
    `POST /contacts/:id/addresses/:addressId/geocode` (`GeocodeContactAddress`) and the stateless draft
    `POST /contacts/:id/addresses/geocode` (`GeocodeContactAddressDraft`, ADR 0031 amendment), which
    resolves a not-yet-saved or edited address and returns the coordinate **without storing it**.
    Neither is automatic or bulk, and an address with `sensitivity` above `normal` is refused (400)
    unless the request carries `include_sensitive=true`. The provider sees this server's egress IP, the
    address text, and (for `maptiler`) the API key.
  - **The resulting coordinate** is ordinary contact data: a `geo:` URI stored on the address (flat
    `contacts.addresses` JSON and the Card entry) and covered by §1. (The persisted route writes it
    immediately; the draft route returns it to the editor, which stores it through the ordinary
    contact save — discarding the edit therefore reverts it.) It follows its address's
    sensitivity: a coordinate on an address above `normal` is excluded from the neutral-Card
    exports/shares (vCard/JSContact, via `backend/models/field_selection.go#ApplyFieldSelection`)
    and from the CardDAV served card (§7, via `backend/models/contact_record.go#RecordForContactForSync`)
    unless the request carries `include_sensitive=true` — the same default-deny the rest of the
    sensitivity model uses (ASVS 1.5.1, issue #1433). It is still shown on the owner's own map
    (§3 of ADR 0031), in the REST detail, and in the full-fidelity CSV/account-bundle backups
    (§11), which are not copies that leave the instance.
- **Retention**:
  - Tiles — no server-side state.
  - Tiles on Android — MapLibre Native keeps its own on-device *ambient tile cache* (the SDK's
    default SQLite file in the app's private storage) of the tiles it fetched. It holds tile bytes
    keyed by tile URL — map imagery for the areas viewed, never a contact, address or marker — and is
    bounded by the SDK's default size limit. It is **not** part of the Room mirror (§8), so
    `LocalDataCleaner.clear()` does not touch it; it disappears with the app's data (uninstall / "clear
    storage"). Contact pins are drawn client-side from `GET /api/v1/contacts/map` and are not cached.
  - Geocode lookups — an **in-memory** cache (`backend/services/geocoder.go` `geocodeCache`) keyed by a
    SHA-256 digest of provider + normalized address text (the cache holds no readable address, only the
    returned coordinate), bounded to 512 entries with a 24h TTL. It is **lost on restart**; there is no
    table, no file, no migration. Failed and no-match lookups are not cached. The provider's own
    retention of the text it received is outside this app's control — see the provider's policy
    (Nominatim's usage policy; MapTiler's terms).
- **Deletion / propagation**: nothing to delete server-side beyond §1 for the stored coordinate. Clearing
  the coordinate (editing the address) is an ordinary contact edit; the cache entry is unreachable once
  the address text changes and expires on its own. **Deleting a contact does not recall address text
  already sent to a geocoder** — same boundary as §13: this app has no authority over a third party's
  copy.
- **Backups**: the stored coordinate rides every backup like any address field; the in-memory cache and
  the tile traffic are not in any snapshot.
- **Verification**: `backend/services/geocoder_test.go` (`TestGeocodeCache_KeysAreProviderScopedAndOpaque`,
  `TestGeocodeCache_LRUEviction`, `TestGeocodeCache_TTLExpiry`, `TestGeocoder_FailuresAreNotCached`,
  `TestGeocodeQueryText`), `backend/services/geocoder_client_test.go`
  (`TestGeocoderClient_ProductionTransportIsSSRFGuarded`), `backend/controllers/contact_address_controller_test.go`
  (`TestGeocodeContactAddress_SensitivityGate`, `TestMapConfigHandler`).

## Known gaps

One item surfaced by walking every data type through the four questions above. It does not block this
ticket's "at minimum" bullets (T26 purge + CardDAV/CalDAV + Android propagation are all already correct,
per §1/§7/§8), but it is a genuine, named gap rather than a silently-accepted one.

1. **API responses carry no `Cache-Control: no-store`.** Already tracked and accepted as `partial` at
   ASVS 8.1.1/8.2.1 (`docs/security/asvs-l2.md`) — noted here only because it's the one place a stale
   *cached* copy of contact PII could theoretically outlive a delete, on a shared/proxied browser. Not
   re-litigated here; that row already owns the gap and its own fix.

## Verification summary

| Data type | Retention pinned by test? |
|---|---|
| Soft-deleted rows / purge window | `backend/services/purge_service_test.go` (9 cases, incl. the #978 config/subscription models) |
| ContactShare snapshot purge window | `backend/services/contact_share_purge_service_test.go` (9 cases) |
| Audit retention + re-link | `backend/services/audit_purge_service_test.go` (3 cases) |
| Reach-out suggestion retention (ages with audit) | `backend/services/audit_purge_service_test.go` (`TestPurgeExpiredReachOutSuggestions`, `..._Scheduled_PurgesAuditAndReachOutSuggestions`) |
| System-event retention window | `backend/services/system_event_purge_service_test.go` |
| Webhook delivery purge window + payload trim | `backend/services/webhook_delivery_purge_service_test.go` (9 cases), `webhook_delivery_test.go` trim pins |
| Job-run retention window | `backend/services/job_run_purge_service_test.go` |
| Idempotency-key TTL window + job lock; swept on account delete | `backend/services/idempotency_purge_service_test.go` (3 cases), `backend/controllers/delete_cascade_coverage_test.go` |
| Import-run history: one row per confirmed import, swept on account delete | `backend/services/import_session_history_test.go`, `backend/controllers/import_history_controller_test.go`, `backend/controllers/delete_cascade_coverage_test.go` |
| Import source links: one row per imported source entity, idempotency ledger, swept on account delete | `backend/services/import_source_test.go`, `backend/services/monica_import_test.go`, `backend/services/meerkat_import_test.go`, `backend/controllers/delete_cascade_coverage_test.go` |
| Storage-growth history: one sample per run, pruned past retention | `backend/services/storage_sample_service_test.go`, `backend/database/migrate_storage_samples_test.go` |
| Geocode cache is in-memory only, hashed keys, bounded + TTL, failures uncached | `backend/services/geocoder_test.go` |
| Admin purge trigger + window | `backend/controllers/admin_user_controller_test.go` M1/M1b/M5 |
| Sync-horizon 410 Gone matches purge window | `backend/controllers/cursor_feed_test.go` |
| FTS index follows soft/hard delete | `backend/database/migrate_test.go`, FTS trigger coverage |
| Android mirror wiped on logout | `LocalDataCleaner` — see Android test suite |
| Android mirror applies `?since=` tombstones | `ContactRepositoryImpl` sync tests (`core/data/src/test/.../repository/`) |
| Android server URL survives logout (non-credential config) | `DefaultSessionManagerTest` (`clearSession` cases incl. process restart), `SessionExpiryWiringTest` (`core/data/src/test/.../session/`), `LoginViewModelTest`/`LoginScreenTest` (`feature/auth`) |
| No PII/credential in browser storage | `frontend/e2e/` (#419 Playwright regression) |
| Backup restore actually restores | `frontend/e2e/backupRestore.spec.ts`, restore-drill job (#275) |
| Metrics counters are RAM-only, bounded labels, token-gated | `backend/metrics/` (`registry_test.go`, `metrics_test.go`), `backend/controllers/metrics_controller_test.go`, `backend/routes/metrics_route_test.go` |
| Push subscription / device registration deleted with the account | `backend/controllers/delete_cascade_coverage_test.go` (`push_subscriptions`, `device_registrations` seeded + swept, bucket `go-cascade-user`) |
| Request/access log retention (operator-owned rotation) | No app code to test — stdout stream, no in-app file or TTL; documented in §24 and `pii-inventory.md` §3.3 |
