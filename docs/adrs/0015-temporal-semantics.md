# ADR 0015: Temporal semantics — instants, calendar dates, partial dates, and the one wall clock

- **Status:** accepted
- **Date:** 2026-09-07
- **Implements:** issue #482 (DATE-01). The `v0.6.11` criterion covered here: every date-ish field in the
  model is classified into exactly one temporal category, and the wall-clock / leap-day / partial-date /
  zone-less rules are written down concretely enough to write a test from.
- **Feeds:** #483 (DATE-02, pathological-date tests — writes the tests for each rule stated here),
  #541 (the `v0.6.11` milestone gate). Related: #526 (scheduled-job catch-up — its de-duplication and the
  DST rules below must agree), #484 (I18N fixtures), #438 (migration semantics for date fields), #515
  (canonical-field round-tripping).
- **Depends on:** ADR 0011 (scheduled-job catch-up — the missed-occurrence recovery half of the DST rule),
  ADR 0002 (correspondence table — birthday/anniversary mapping to the neutral model).

## Context

Time in this product means several different things that all get stored as "a date", and the
distinctions were convention rather than type:

- **`Birthday` is a `string`** (`backend/models/contact.go:90,96`), not a `time.Time`, with a custom
  `birthday` validator. That is defensible — vCard BDAY permits a year-less `--MM-DD` that no timestamp
  type can represent — but the semantics lived entirely in the validator and in convention. `Anniversary`
  followed the same shape.
- **Reminders fire on one server-wide clock**: `REMINDER_TIME` (default `06:00`) in `REMINDER_TIMEZONE`
  (default `UTC`), IANA-validated (`backend/config/config.go:50-51,229-230,760-767,972-979`), scheduled
  via `gocron.NewScheduler(cfg.GetReminderLocation())` with the daily job registered against it
  (`backend/main.go:284,306-307`). There is no per-user
  timezone, and that real product decision was written nowhere an operator would find it.
- **Audit and record timestamps** are `time.Time`, generated UTC.
- **Imported timestamps** may arrive with no timezone at all.
- The two load-bearing edge behaviours — **what happens to a wall-clock reminder time at a DST
  transition**, and **what the next occurrence of 29 February is** — were not specified anywhere. The
  code did things (Go `time.Date` day-overflow and DST normalization) but differently in different
  places: birthdays/life-events/CalDAV advanced a year-less 29-Feb to 1 March, while the recurring
  reminder engine clamped a 29-Feb `yearly` reminder to 28 February.

The failure mode is quiet: a birthday reminder on the wrong day, an "on this day" that is off by one, a
29-Feb birthday that is never reported as "today". Nobody files a bug for a birthday reminder arriving a
day early; they just trust it less.

## Decision

### The five temporal categories

Every date-ish value in the product is exactly one of these:

1. **Instant** — a point on the UTC timeline. Carries an offset or `Z` on the wire, is never
   zone-converted for storage, and is rendered in whatever zone the client prefers. Stored as Go
   `time.Time`. Server-generated instants are UTC by construction; a client-supplied RFC3339 instant is
   unambiguous because an offset is present. SQLite stores the driver's offset-bearing text serialization,
   so **write UTC** (`Z` or `+00:00`) at every instant boundary — the recurring-reminder arithmetic does
   this deliberately (`CalculateNextReminderTime`, `backend/services/reminder_service.go`): it chooses the
   completion-anchored "today" in the reminder zone (Rule 4) and stores the resulting calendar day at
   00:00 UTC — and a value written with a non-UTC offset is a latent SQL-comparison hazard, not a feature.
  A reminder created or edited through the API is stored the same way: the calendar date in the offset the
  client sent, at 00:00 UTC (issue #4454).
2. **Date-only** — a whole calendar date with no time of day and no zone. `2026-03-14` is the 14th
   everywhere; it is never converted across zones. A birthday or anniversary is this.
3. **Partial date** — a calendar date with one or more components deliberately unknown: month/day with no
   year (`--MM-DD`, a leap-day birthday), year with no month/day (a life event known only to `1995`),
   year-month, month-only, or day-only. Explicitly supported for RFC 6350/9553 compatibility. Partial
   dates have **no total order** and no annual recurrence unless they carry a month *and* a day (see the
   rules below).
4. **Local wall time** — an `HH:MM` label with no date, meaningful only inside a named IANA zone.
   Exactly one such value exists in the whole product: the operator's reminder run time
   (`REMINDER_TIME` + `REMINDER_TIMEZONE`).
5. **Zone-less imported timestamp** — a timestamp that arrived without an offset or zone suffix. Handled
   by stated assumption, never silently.

Categories 2 and 3 are the same *kind* of value — a calendar date with no time and no zone — differing
only in precision. They are split here because their behavioural rules (sorting, next occurrence,
age) differ.

### Classification of the model's date-ish fields

Every field below belongs to exactly one category. "May hold a partial value" marks a date-only surface
whose storage also accepts a reduced-precision shape.

#### Category 1 — instant (`time.Time`, UTC)

**Row bookkeeping on every table**: `created_at` / `updated_at` (and `deleted_at` for soft-deleting
entities) are instants on every entity that carries them. `gorm.Model` supplies them to `Contact`,
`Note`, `Activity`, `Reminder`, `ReminderCompletion`, `User`, `ApiToken`, `DeviceGrant`, `Webhook`,
`WebhookDelivery`, `NotificationConfig`, `Attachment`, `ContactSubscription`, `CalendarSubscription`,
`ImmichConfig`, `WebdavConfig`, `PaperlessConfig`, `SeafileConfig`, and the UUID-PK entities
(`Circle`, `CircleMember`, `Tag`, `ContactTag`, `Household`, `HouseholdMember`,
`DismissedHouseholdSuggestion`, `LifeEvent`, `Gift`, `ConversationAgenda`, `Preference`, `CadencePolicy`,
`RelationshipEdge`, `Duplicate`, `FieldDefinition`, `FieldValue`, `LinkFieldType`,
`ContactSyncConflict`, `ContactShare`, `ContactSyncLink`, `CalendarEventLink`, `ExternalIdentity`,
`ExternalActivity`, `ReachOutSuggestion`, `ReachOutCursor`, `AlertState`) declare them explicitly. The
audit trail (`AuditEvent.CreatedAt`, `backend/models/audit.go`) and the operational timeline
(`SystemEvent.CreatedAt`, `JobRun.CreatedAt`, `ImportRun.CreatedAt`) are instants too; `AuditEvent`
truncates to microseconds for deterministic chain hashing (`audit.go`).

**Domain-meaningful instants** (the ones whose time-of-day means something):

| Field | Where | Notes |
|---|---|---|
| `Reminder.RemindAt`, `.LastSent`; `ReminderCompletion.CompletedAt` | `backend/models/reminder.go` | Day-granular in intent: the write path stores the sent calendar date at 00:00 UTC (`reminderDay`, `reminder_controller.go`) and the daily job compares against a day boundary. Exception: life-event and occasion reminders are 09:00 instants in the reminder zone |
| `ExternalActivity.OccurredAt` | `backend/models/external_activity.go` | Timeline sort key for an external system's event |
| `ConversationAgenda.DiscussedAt` | `backend/models/conversation_agenda.go` | Nil = open item |
| `SystemEvent.OccurredAt` | `backend/models/system_event.go` | Can be backdated vs `CreatedAt` |
| `JobRun.StartedAt/FinishedAt`, `JobExecution.LastRunAt/LockedAt` | `backend/models/job_run.go`, `job_execution.go` | The catch-up / de-dup clocks ADR 0011 keys on |
| `StorageSample.TakenAt`, `OperationalCheckResult.CheckedAt` | `backend/models/storage_sample.go`, `operational_check_result.go` | Measurement / self-check time |
| Sync-health clocks `LastAttemptAt/LastSuccessAt/LastFailureAt/IncidentFirstFailureAt/TerminalFailureAt` | `backend/models/sync_health.go` | Per-subscription sync state (ADR 0005 / INT-02) |
| `NotificationDelivery.SentAt`, `WebhookDelivery.NextRetryAt`, `ContactShare.RespondedAt`, `CardDAVSync.LastModified` | `backend/models/notification.go`, `webhook.go`, `contact_share.go`, `carddav.go` | Delivery / retry / share / sync-token clocks |
| `User` password-reset and TOTP clocks; `ApiToken`/`DeviceGrant` `LastUsedAt/RevokedAt/ExpiresAt` | `backend/models/user.go`, `api_token.go`, `device_grant.go` | Lifecycle instants |

`ImmichConfig.LastSyncedAt` / `ExternalIdentity.LastSyncedAt` and the legacy subscription `LastSyncedAt`
fields are instants of the same kind (pre-`SyncHealthFields` pass/fail clocks).

#### Category 2/3 — calendar dates (date-only, no time, no zone; some surfaces may hold partial values)

| Field | Where | Precision |
|---|---|---|
| `Activity.Date`, `Note.Date` | `backend/models/activity.go`, `note.go` | `YYYY-MM-DD`, transported as RFC 3339 midnight UTC (`YYYY-MM-DDT00:00:00Z`) for wire compatibility. Only the UTC date is meaningful; calendar-day derivations never convert it into another zone. Reclassified from Category 1 by the 2026-10-21 amendment (issue #1823) |
| `Gift.Date` | `backend/models/gift.go` | Nullable (an idea has no date). `YYYY-MM-DD`, transported as RFC 3339 midnight UTC like `Activity.Date`. Reclassified from Category 1 by the 2026-10-23 amendment below |
| `Contact.Birthday`, `Contact.Anniversary` | `backend/models/contact.go:90-96,137-139` | `YYYY-MM-DD` **or** year-less `--MM-DD` (partial). String by design (vCard BDAY grammar); validated by the `birthday` validator |
| `ContactSummary.Birthday`, `Birthday` DTO, `BriefingUpcomingDate.Date` | `backend/models/contact_summary.go`, `dtos.go`, `briefing.go` | Mirrors of the flat columns; same forms |
| `LifeEvent.Date` | `backend/models/life_event.go:141` | `contactmodel.PartialDate` (any of year/month/day). The neutral model's calendar-date type; no zone, only `calendarScale` |
| `HouseholdMember.Since/Until` | `backend/models/household.go:105-106` | `PartialDate`-compatible string, unvalidated |
| Neutral `Card.Anniversaries[].Date` (JSContact) | `backend/contactmodel/model.go` | `AnniversaryDate{PartialDate | Timestamp}` — the discriminated union that keeps partial and timestamp distinct through the neutral model (ADR 0002) |
| `OccasionObligation.AnchorMonth`/`AnchorDay` | `backend/models/occasion_obligation.go` | Two `*int` (month 1-12, day 1-31), both-or-neither — not a `PartialDate`, since a month/day-only recurring obligation never carries a year to be partial about. Reuses Rule 3's annual month/day occurrence and Rule 6's 29-Feb-advances-to-1-March exactly (ADR 0024) |

**The one REST/relational format set** for date-only/partial values is exactly two shapes — full
`YYYY-MM-DD` and year-less `--MM-DD` — enforced by the `birthday` validator
(`backend/middleware/validation.go:74,196-221`), mirrored by hand in `birthdayFormatRE` /
`parsePartialDateString` (`backend/models/contact_record.go:734-790`) and `IsValidBirthdayFormat`
(`backend/services/import_service.go`), and matching the richer partial grammar only at the vCard /
JSContact boundary, where RFC 6350 forms such as `YYYY`, `YYYY-MM`, `--MM`, `---DD`, compact
`YYYYMMDD`/`--MMDD`, and timestamped BDAY values are parsed into the neutral `PartialDate`/`Timestamp`
shapes (`backend/vcard3/adapter.go`, `backend/vcard4/adapter.go`, `backend/jscontact/`). The validator is
**lexical**: it does not range-check months or days, by design (a reduced-precision miss like `1990-99-99`
is not a valid partial date either, and DATE-02 owns pathological values). Legacy flat rows that do not
match the two canonical shapes are left untouched on the scalar rather than corrupted on round-trip
(`contact_record.go:734-750`).

#### Category 4 — local wall time

`Config.ReminderTime` + `Config.ReminderTimezone` (`backend/config/config.go:44-53,229-230,760-767`,
`GetReminderLocation` at `855-868`). The only wall-clock value in the product, and it is operator
configuration, not a stored field. The scheduled digest and the life-event reminder hour (fixed at 09:00,
`backend/controllers/life_event_controller.go:19-22`) both interpret it in the reminder zone.

#### Category 5 — zone-less imported timestamps

The import plane's `parseSourceTime` (`backend/services/import_source.go:699-721`) accepts RFC3339 plus
two naive layouts (`2006-01-02 15:04:05`, `2006-01-02`); the two naive layouts are parsed with
`time.Parse`, i.e. **assumed UTC**. That assumption is a stated assumption about each source system's
writer, not a verified fact (see Rule 5). Raw vCard DATE-AND-OR-TIME strings without a zone are preserved
verbatim on the neutral plane rather than coerced (see the `sem-timestamp-no-tz` adversarial fixture,
`docs/adversarial-fixtures/MANIFEST.md`).

### Rule 1 — instants are UTC and unambiguous

Server-generated instants are `time.Now().UTC()`; audit/hash and system-event writers pin this explicitly
(`backend/models/audit.go`, `system_event.go`). Wire format is RFC3339; a client may send an offset and
the instant is still unambiguous. **Store UTC** — a `time.Time` carrying a fixed non-UTC offset is the
one DB-level hazard (SQLite compares the offset-bearing text), so writers that normalize to UTC
(`CalculateNextReminderTime`) are the pattern, not an optimization.

### Rule 2 — date-only / partial values are never zone-converted

A stored `YYYY-MM-DD` or `--MM-DD` (or a `PartialDate`) has no time and no zone and is never shifted for
display, sort, or comparison. The *only* zone-aware step is deciding which calendar day is "today" (Rule
4's clock), and that step operates on the wall calendar, not on the stored value. vCard/JSContact export
preserves the calendar date verbatim. (The one deliberate zone nuance: iCalendar all-day VEVENTs are
served as `VALUE=DATE` so clients never timezone-shift them — `backend/caldav/backend.go:204-214`.)

### Rule 3 — partial dates: sorting, next occurrence, and age

- **No total order.** A partial date is not comparable to an instant or to another partial date of
  different precision. Surfaces that must sort or window them resolve each partial to a concrete UTC
  instant with an explicit, documented fallback ladder — the timeline's `timelineLifeEventDate`
  (`backend/controllers/timeline_controller.go:453-473`), mirrored by the web client: full date → UTC
  midnight of that date; month/day only → the *current* year's UTC midnight; year-only → 1 January UTC;
  nothing usable → `CreatedAt`. CalDAV windowing uses the same per-year re-resolution
  (`eventInWindow`, `backend/caldav/backend.go:375-396`).
- **Next occurrence** is defined only for a partial date carrying a **month and a day**: it recurs
  annually. The next occurrence is the first such date not before "today" (Rule 4's calendar day); a
  month/day in the past wraps forward a year — the Dec 31 → Jan 1 wrap is pinned by
  `DaysUntilBirthday` (`backend/services/birthday_service.go:131`). A **year-only** partial (a life
  event known only to a year) has no annual occurrence: it is not a calendar event and cannot generate a
  reminder (`lifeEventHasCalendarDate`, `backend/controllers/life_event_controller.go:57-71`;
  `backend/caldav/backend.go:232-237`).
- **Age** is computable only from a full `YYYY-MM-DD` value; a year-less partial never enters an age
  calculation (there is no age computation anywhere in the product today — this is the convention a
  future one must use). Under Rule 6 a 29-Feb birthdate ages up on its occurrence date.

### Rule 4 — the single clock: reminders and "today" use the operator's zone, server-wide

`REMINDER_TIME`/`REMINDER_TIMEZONE` are **one server-wide clock**: every channel, every user, every
reminder on the deployment is scheduled against them. There is no per-user timezone today; a multi-zone
deployment should expect all of its users to share the operator's chosen zone, and per-user zones are a
future feature, not current behaviour. Concretely:

- The daily digest job runs once per day at `REMINDER_TIME` in the reminder zone
  (`backend/main.go:306-307`), and its "today" day boundary — which reminders are due, and which
  birthdays fall *today* — is `23:59:59` of the current local day **in the reminder zone**
  (`backend/services/reminder_service.go:100-101`, birthday fetch at `479-485`). Birthdays reach the digest
  only when `DaysUntilBirthday(...) == 0` against that zone's "now" (`reminder_service.go:151-156`).
- Life-event reminders fire at a fixed 09:00 in the **same** zone (`nextRemindAt`,
  `backend/controllers/life_event_controller.go:73-81`).
- Completing a recurring reminder reschedules it through `CalculateNextReminderTime`
  (`backend/services/reminder_service.go`), whose completion-anchored "today" is the calendar
  day of `Now()` in the reminder zone; the next day is still stored as its **00:00 UTC**
  calendar date (Category 1), never local midnight, so clients read the same date everywhere.
  The same holds when the stored `remind_at` is the base (still in the future, or schedule-anchored):
  its UTC calendar date is used, never its time of day (issue #4454). `once` is unchanged.
  Life-event and occasion reminders (`life_event_id` / `occasion_obligation_id` set) are the exception:
  counted from `remind_at`, they keep the instant and are written in the reminder zone, as `nextRemindAt`
  writes them, because the digest compares `remind_at` as offset-bearing text.
- **Resolved in DATE-02 (issue #483), no longer a divergence:** every interactive endpoint that decides
  "today" now goes through the same zone-aware helper the digest uses — `reminderNow(c)`
  (`backend/controllers/reminder_clock.go`), a single clock-injectable seam — so `GET /contacts/birthdays`
  (`backend/controllers/contact_controller.go`), the dashboard composite
  (`backend/controllers/dashboard_controller.go`), `GET /reminders/upcoming`
  (`backend/controllers/reminder_controller.go`), the briefing (`briefing_controller.go`), and the timeline
  (`timeline_controller.go`) all compute the day boundary in `REMINDER_TIMEZONE`, never the server's own
  local zone. The endpoint-vs-digest disagreement this paragraph warned about is pinned closed by
  `controllers/date_02_reminder_zone_test.go` (fixed injected instant, several server `Local` zones).
- **Amended (issue #2762): a viewer-relative "today" for display, an operator zone for everything
  scheduled.** A user's browser or device can sit in a different zone from `REMINDER_TIMEZONE`, so a
  birthday that is today for the viewer could fall outside the server's day and never be returned.
  The display endpoints that decide "today" therefore accept an optional `tz` query parameter (an IANA
  zone name, additive under MAINT-02): `GET /dashboard`, `GET /occasions/upcoming`,
  `GET /occasion-obligations/gift-shopping-list`, `GET /contacts/birthdays` and
  `GET /reminders/upcoming`. When `tz` is present they answer "which calendar day is today" and count
  `days_until` in that zone via `viewerNow(c)` (`backend/controllers/reminder_clock.go`); without it
  (or with an empty value) they use `reminderNow(c)` exactly as before. A whitespace-only, over-long,
  unknown or `Local` value is rejected with 400 `INVALID_INPUT`, field `tz`, reason
  `validation_timezone_invalid`; the name passes a character/length allowlist before
  `time.LoadLocation`. The parameter changes only the day boundary of a read, never a stored value, and
  nothing that leaves the instance or runs unattended consults it: the digest job, life-event reminder
  times, emails, and ICS/CalDAV generation stay on `REMINDER_TIMEZONE`, and the briefing, timeline,
  score, cadence and data-decay endpoints keep `reminderNow(c)` (no `tz`) until a client needs them.
  There is still no stored per-user zone; clients pass the device or browser zone per request.

### Rule 5 — DST and the wall clock: one run per local label, never skipped, never doubled

The daily occurrence is defined by a **wall-clock label** (`HH:MM`) in the reminder zone, not by a UTC
instant. gocron v1.37.0 (pinned in `backend/go.mod`) reconstructs each day's fire time in the scheduler
location via Go `time.Date` (`roundToMidnightAndAddDSTAware`), so:

- **Spring forward (gap)** — a label that does not exist that day (e.g. `02:30` in `America/New_York`)
  fires **once**, normalized to the first valid instant that carries the label after the transition —
  Go resolves the non-existent wall time to the post-transition offset, so the fire instant is the same
  as every subsequent day's under the new offset. The run still happens; it is not skipped and not
  doubled.
- **Fall back (fold)** — an ambiguous label fires **once**, at the **earlier** of the two passes through
  the hour (Go resolves the ambiguity to the pre-fall-back offset). It never fires twice.
- **A wholly missed fire day** (process down at the fire instant) is not replayed by gocron; the paired
  boot-time `Initial` trigger beside every job plus `acquireJobLock` implement ADR 0011's
  catch-up-with-de-duplication (one logical occurrence per period — `backend/main.go:306-307`,
  `backend/services/reminder_service.go:44`, `backend/services/job_lock.go`). This ADR's
  "never skipped, never doubled" statement and ADR 0011's de-duplication are the same policy seen from
  two sides; issue #526's ticket text and this rule agree.
- These gap/fold behaviours are inherited from the pinned gocron + Go `time.Date`; they are stated here
  so DATE-02 can pin them with tests. The **never-doubled** half is pinned at the delivery layer by
  DATE-02 (`sendRemindersAt` driving two same-day digest passes to one email — `services/
  reminder_service_test.go`), and Go's fire-time normalization that gocron inherits is pinned by the DST
  spring-forward/fold cases in `services/birthday_service_test.go`. The days-until arithmetic used to
  truncate absolute hours (`DaysUntilBirthday`), which was *not* DST-safe across a spring-forward (two
  local midnights are 23 absolute hours apart); DATE-02 hardened it to count whole calendar days via
  `calendarDaysBetween`'s rounding (`backend/services/birthday_service.go`) — the cadence engine had
  already rounded for exactly that reason (`backend/services/cadence_service.go:37-52`).

### Rule 6 — 29 February advances to 1 March in a non-leap year

There is no answer for 29 February that is right for everyone, so this ADR picks one and pins it: **a
29-Feb calendar date occurs on 1 March in a non-leap year** (the "advance to the next real calendar
day" rule — Go `time.Date` day-overflow implements it natively, which is why the code converges on it).
Consequences:

- **Birthdays**: a stored 29-Feb birthday is celebrated on 1 March in non-leap years. `DaysUntilBirthday`
  reports 0 ("today") on 1 March of a non-leap year (`backend/services/birthday_service.go:131`), and
  `GetUpcomingBirthdays` fetches the row on that one date so the digest and the birthdays list can report
  it — its stored month (02) is not in the query window in March, so the preselect has an explicit
  leap-day branch for `1 March of a non-leap year` (`birthday_service.go:30-42`).
- **Life events and reminders**: `nextRemindAt` and yearly reminder recurrence land on 1 March too
  (`addYears` is a plain `AddDate`, which day-overflows 29 Feb → 1 Mar; `backend/services/
  reminder_service.go:557-566`). The single consumer that used to *clamp* to 28 February — yearly
  recurring reminders — was aligned to this rule in DATE-01 (see Consequences).
- **Monthly cadence is deliberately different.** A monthly recurrence clamps to the last real day of the
  target month (`addMonths`, Jan 31 → Feb 28/29) — that is the "monthly on the Nth" reading, not an
  annual date, and is unchanged (`reminder_service.go:535-555`).
- **Schedule-anchored recurrence keeps its anchor (issue #3458).** When a reminder recurs on its schedule
  rather than from completion (`reoccur_from_completion = false`), every occurrence is computed from the
  ORIGINAL anchor, not from the previous clamped one: `NextScheduledOccurrence` (`backend/services/
  reminder_service.go`) returns the first `anchor + n steps` after the current date. Monthly from 31 Jan
  runs 28/29 Feb, 31 Mar, 30 Apr, 31 May, ...; yearly from 29 Feb 2024 runs 1 Mar 2025, 1 Mar 2026,
  1 Mar 2027, 29 Feb 2028 (Rule 6 per step, the leap day returns). Stepping the already-clamped value
  would drift to the 28th and to 1 March permanently. The anchor is the reminder's first `remind_at`; no
  stored anchor column exists because no production path reschedules a `reoccur_from_completion = false`
  reminder yet (the completion handler only reschedules from completion, and the one-step
  `CalculateNextReminderTime` is unchanged). Whoever wires schedule-anchored rescheduling must persist or
  derive the original `remind_at` (a migration) and call `NextScheduledOccurrence` with it.
- **CalDAV caveat, stated rather than hidden:** a year-known 29-Feb life event is served as a
  `FREQ=YEARLY` VEVENT anchored on its real date. Per RFC 5545 a yearly recurrence of 29 Feb simply has
  no instance in a non-leap year, so spec-conformant calendar clients show it only in leap years —
  regardless of this product rule. The app's own surfaces (digest, briefing, birthdays list) use Rule 6;
  materializing per-year overridden instances for CalDAV is out of scope here.

### Rule 7 — zone-less imported timestamps are UTC, by stated assumption

A timestamp without an offset or zone on the import plane is read as **UTC** (`parseSourceTime`,
`backend/services/import_source.go:699-721`). This is an assumption about the source, applied and
written down here; if a source system ever turns out to have written wall time in its own zone, the fix
is per-source metadata, not a global reinterpretation.

## Amendment, 2026-10-21 (activity/note date is a calendar day, issue #1823)

The original classification listed `Activity.Date` and `Note.Date` as instants. In practice every
client writes the user's picked day as `00:00:00Z`, so treating it as an instant made the backend's
calendar-day derivations depend on `REMINDER_TIMEZONE`: an activity dated the 22nd became
`2026-10-21 19:00` in `America/Chicago`, pulling `next_due` and `overdue_by` a day early. The same
day-shift reached the score's recency facet and the reach-out target reminder's displayed date.

**Decision (option 1 from the issue): `Activity.Date` and `Note.Date` are Category 2 calendar
days.** The wire format is unchanged — an RFC 3339 timestamp, still written at midnight UTC — but a
calendar-day derivation takes the **UTC date of the stored value with no zone conversion**. Rule 4
still decides which calendar day is "today"; it never reinterprets an interaction's stored day.
Option 2 (clients send a real local-midnight instant) was rejected: it changes every client's write
path, leaves existing rows ambiguous, and would need a migration. This decision needs none.

Concretely, `interactionCalendarDay` (`backend/services/cadence_service.go`) is the one helper for
the "which day does this interaction denote" question. It applies to:

- cadence `next_due` / `overdue_by` (`deriveHealth`, both the single and batch paths, and therefore
  `ListOverdueCadences` and the dashboard);
- the score's recency facet (`DaysSinceLastInteraction`, `interactionDaysSince` in
  `backend/services/contact_score_service.go`);
- reach-out target suggestions (the same recency input, plus the companion reminder's displayed
  "last interaction" date in `backend/services/reach_out_target_service.go`);
- the `cadence.overdue` webhook payload, which carries `deriveHealth`'s `next_due` / `overdue_by`.

**Data decay is deliberately not part of this rule.** Its baseline is `LastVerifiedAt` (the verify
action's click time) or `CreatedAt` — real instants, not an interaction's date-only value — so it
keeps the reminder-zone calendar day: verifying at 20:00 in Chicago is the 22nd even when UTC has
already rolled over to the 23rd. The issue's decision text named data decay alongside the
interaction-derived surfaces; this amendment records the correction. Pinned by
`TestComputeDataDecayHealth_InstantBaselineUsesReminderZoneDay`.

## Amendment, 2026-10-23 (gift date is a calendar day, v1.5.0 review)

The original classification listed `Gift.Date` as a domain-meaningful instant. Since issue #1736 a
given gift is a qualifying interaction, and the 2026-10-21 amendment made every interaction-derived
calendar day the **UTC date of the stored value**. Gifts were still written as instants, though: the
web client and Android stored the picked day's **local midnight**, Android's "mark given" stored the
current time, and the server's own given-date default stamped the current instant. East of UTC a gift
given on the 22nd was stored as `…21T22:00:00Z` and counted as the 21st (Recency, cadence `next_due` /
`overdue_by`, the target-gap key and reminder text); west of UTC an evening "mark given" counted as
tomorrow.

**Decision: `Gift.Date` is a Category 2 calendar day, stored and transported exactly like
`Activity.Date`: the picked day at `00:00:00Z`.** It answers "on which day was the gift given or
received"; no surface uses its time of day. Concretely:

- **Clients** write `YYYY-MM-DDT00:00:00Z` for the picked day and read the stored value's UTC date back
  (never converting it into the device zone). Android's "mark given" writes the device's local today at
  UTC midnight.
- **The server normalizes every write** through one helper, `models.GiftCalendarDay`: a value already at
  exactly UTC midnight is kept; any other instant (an older client's local midnight, a time-of-day) is
  read in the reminder zone (Rule 4) and that day is stored. The given-date default stamps the reminder
  zone's today. Imports read an RFC 3339 value in its own offset.
- **Existing rows** are rewritten once at startup (`services.NormalizeGiftDatesToCalendarDays`, the
  `gifts.date_calendar_day` row in the `data_backfills` ledger). The writer's zone was never stored, so
  each instant is read in `REMINDER_TIMEZONE`, which is exactly how the server interpreted gift dates
  before #1823. Rounding to the nearest UTC midnight was rejected: it is wrong for UTC+13/+14 and for
  time-of-day values. Soft-deleted rows are included, and `updated_at` is bumped so the incremental feed
  re-delivers the corrected row to the Android mirror.
- The score's frequency window is counted in calendar days on the same basis (interaction rows are
  filtered by their calendar day in Go, after a widened SQL prefilter), so a gift or activity on the
  window's first day is counted in every reminder zone.

Residual ambiguity: a pre-amendment row written from a device whose zone differs from
`REMINDER_TIMEZONE` can still land a day off. Single-tenant deployments run both in the same zone; the
user can correct the date, which is now stable.

## Code ↔ document citations

The validators and the document cite each other so there is no second, parallel truth about what a
birthday may be:

- `validateBirthday`'s doc comment names this ADR and its exact accepted set (`backend/middleware/
  validation.go:196-221`); `birthdayFormatRE`'s mirror comment names it too (`backend/models/
  contact_record.go:734`); `Contact.Birthday`/`Anniversary`, `LifeEvent.Date`, and
  `HouseholdMember.Since/Until` doc comments classify themselves (`backend/models/contact.go:90-96,
  137-139`, `life_event.go:141`, `household.go:105-106`).
- The config struct, `GetReminderLocation`, and the scheduler carry the "one server-wide clock" and DST
  statements (`backend/config/config.go:44-53,972-979`, `backend/main.go:284,306-307`); the import parser
  carries the zone-less assumption (`backend/services/import_source.go:699-724`).
- DATE-02 (#483) writes the pathological-date tests against the rules above.

## Consequences

- **One behavioural change shipped with this decision:** yearly recurring reminders from a 29-Feb base
  date now advance to **1 March** in a non-leap year instead of clamping to 28 February
  (`addYears`, `reminder_service.go:557-566`; tests updated in `reminder_service_test.go`). The digest
  "Feb-29 birthday is never today in a non-leap year" gap is closed (`GetUpcomingBirthdays` leap branch,
  pinned by `birthday_service_test.go`).
- Operators now have the single-timezone statement where they configure it: `docs/notifications.md`,
  `docs/getting-started.md`'s environment table, and the two `.env.example` files point at this ADR.
- DATE-02 (#483) shipped the pathological-date suite against the rules above: the leap-day matrix,
  absent/garbage partial values (never "1 January year zero"), far-past/far-future stored dates, the
  cross-zone "today" decision, DST spring-forward/fold cases, and the half-hour-offset (Asia/Kolkata)
  digest day boundary — all at a fixed injected clock (`services/birthday_service_test.go`,
  `services/reminder_service_test.go`, `controllers/date_02_reminder_zone_test.go`). Two DATE-02
  hardening changes landed with it: `DaysUntilBirthday` now counts whole calendar days (DST-safe), and
  every interactive endpoint routes "today" through the reminder zone (see Rule 4).
- No schema change; no migration. Category classification is documentation plus comment-level citations.
