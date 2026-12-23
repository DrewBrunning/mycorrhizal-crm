---
title: Monica v6 import mapping
parent: Source imports
grand_parent: Reference
nav_order: 2
description: How Monica v6 data maps onto Mycorrhizal.
---

# Monica v6 import mapping (issue #689)

This page covers the **v6 rewrite** (shipped as Monica 6.x; called "Monica v3" inside Monica).
The classic v1–v4 mapping is separate: [Monica import mapping](monica-mapping.html). The design
decision and its open questions are in
[ADR 0045](../adrs/0045-monica-v6-import.html).

The prototype is a **draft**: it was written against `v6.0.0-preview.1` and rechecked against
`v6.0.0-preview.2` and `v6.0.0-preview.3`, and should not be treated as a released importer until
Monica ships a non-preview v6 tag and the fixture is re-captured from a real instance.

## Path

```
Monica v6 instance
  GET /api/v1/status                 → generation detection (unauthenticated)
  POST /api/v1/exports               → background account export
  GET  /api/v1/exports/{id}          → poll until ready
  GET  /api/v1/exports/{id}/download → one JSON document (version 2.x)
        │
        ▼
monica.V6Export → MapMonicaV6Export → ImportSourcePlan
  → ExecuteSourceImport (one transaction, idempotent, per-record loss reporting)
```

The per-contact JSON resource does **not** expose field values. Preview.2 added
`GET /api/v1/vaults/{vault}/contacts/{contact}/pages`, which returns them page by page with
sensitive fields hidden unless the key holds `sensitive-fields`; the per-contact vCard export
(`vcard-export` feature flag) and the account export are the other two routes that carry them. The
prototype uses the account export because it carries every value, the stable relationship-type
keys, and the embedded avatar bytes in one request after the handshake; the pages read is one
request per contact and renders values for display. It needs an API key with the
**sensitive-fields** scope; without it, Connect fails with `monica_v6_export_scope` rather than a
generic authentication error.

Preview.2 left the export contract unchanged: document version `2.0-preview.1`, the same
create/poll/download endpoints, and the same scope rule.

Preview.3 also kept document version `2.0-preview.1`, the same create/poll/download endpoints and
the same scope rule, but added fields to the document: `is_deceased`, `deceased_on` and
`remembrance_reminder` on contacts; `calendar` and `calendar_date` on field values;
`user_was_there` and `is_in_person` on life events; and `inactive_reason` on reminders. The
prototype parses them, maps the death date to the contact's death anniversary, and names what it
cannot carry in the loss report. Because the version number was not bumped, each preview still
needs a contract recheck.

## Detection

| Probe (first match wins) | Generation | Supported |
|---|---|---|
| `GET {base}/api/v1/status` → 200, `version` starts `6.` | `v6` | yes |
| same, `version` starts `7.` or later | `v6` | no (`monica_version_newer_than_tested`) |
| `GET {base}/api/contacts?limit=1` with token → 200 | `classic` | yes (existing adapter unchanged) |
| `GET {base}/api/user` **and** `GET {base}/api/vaults` with token → 200 | `chandler` | no (`monica_version_chandler_unsupported`, no try-anyway) |
| anything else | `unknown` | no (`monica_version_unknown`) |

A 401/403 from a credentialed probe means the token is wrong, not that the generation changed.

## Mapping

| Monica v6 (export) | Lands as | Notes |
|---|---|---|
| display `name_representations` | `Card.Name` components + `Full` | exactly one is marked display; any other written/transliterated/phonetic form is named `lossy` (`name_representations`) |
| `nickname`, `maiden_name` | `Card.Nicknames`, surname2 component | |
| `is_favourite`, `is_archived` | `Contact.IsFavorite`, `Contact.Archived` | CRM-local flags |
| `is_me` | `plan.SelfContact` | merged onto the destination's own “Me” |
| `is_deceased`, `deceased_on` | death `Card.Anniversaries` entry | partial `deceased_on` parts survive; a bare marker with no date is named `transformed` |
| `remembrance_reminder` | — | named `lossy`: the pointer has no neutral home, while the referenced row in `reminders[]` imports or skips on its own |
| `is_partial` | — | reported `skipped`; relationships, life-event participation and reminders pointing at it are skipped too and named |
| values `email` / `phone` / `website` | `Card.Emails` / `Phones` / `Links` | value label becomes the entry label |
| values `address` | `Card.Addresses` | structured parts + country code; an extended line folds into the street line (named lossy) |
| value `birthday` (+ `year_is_unknown`, `calendar`) | birth `Card.Anniversaries` | partial date survives as `--MM-DD`; a non-Gregorian value is imported as its Gregorian date and named `lossy` because the yearly recurrence follows the Gregorian calendar |
| values `gender`, `categories`, `hobbies`, `passions`, `languages_*` | `CRMEnvelope.Gender`, tags, `Card.PersonalInfo`, preferred languages | categories become tags, not circles |
| values `description`, `notes`, `job_role`, `organisation`, `met_*` | `ContactInformation`, `Card.Notes`, titles, organisations, `HowWeMet` | |
| values `dietary_preferences`, `favourite_dishes`, `favourite_drinks`, `allergies` | food/drink `Preference` | repeated rows of one field keep distinct refs (the row number is part of the ref) |
| any other template field | — | `unsupported`, named per contact and field |
| `avatar_file` | embedded `Card.Media` photo | the export carries base64 bytes; the engine persists them through the existing photo path |
| `relationships[]` | `RelationshipEdge` | direction below; status/notes/period preserved in metadata |
| `life_events[]` | `Activity` | all contact participants; life-event template fields and non-contact participants are named losses; `user_was_there=false` and a set `is_in_person` are named `lossy` (the activity carries neither) |
| `reminders[]` | `Reminder` | cadence folded; `time_of_day` applied in the reminder's own `timezone`; inactive rows (with `inactive_reason` in the report) and past one-time rows skipped |
| `groups[]` | `Circle` | current members only; roles, membership and group dates, notes, files and reminders are named losses |
| `entities[]` (profiles) | — | `unsupported`, named per profile |
| unreadable/unknown export major | — | refused (`monica_v6_export_format`) |

### Relationship direction

The export stores one record per relationship: `contact` is contact A (holding `role_a` of the
type) and `other_contact` is contact B (`role_b`). The local edge stores the source's role relative
to the target, so the edge is **contact → other_contact** with the matched token:

| v6 type key | Local token |
|---|---|
| `parent_child` | `parent_of` |
| `sibling` | `sibling_of` |
| `spouse` | `spouse_of` |
| `partner`, `fiance` | `partner_of` (`fiance` named as transformed) |
| `friend` | `friend_of` |
| `colleague` | `coworker_of` |
| `grandparent_grandchild`, `aunt_uncle_niece_nephew`, `cousin` | `related_to` (named transformed) |
| user-defined / missing key | `related_to` (named transformed) |

`TestMonicaV6Import_RelationshipDirectionPinned` fails if the edge is inverted.

### Reminder folding

`cadence` + `frequency_interval` fold onto the local vocabulary: `once` → `once`, `weekly` →
`weekly`, `monthly`+1/3/6 → `monthly`/`quarterly`/`six-months`, `yearly` → `yearly`. Other
multiples fold to the base cadence and are named as lossy. A field-sourced reminder (a birthday,
for example) resolves its date from the contact value the export points at. A yearly reminder that
falls on the contact's birthday keeps `reoccur_from_completion = false`, so completing it does not
walk the birthday forward a week each year (the classic mapper's pinned behaviour).

`time_of_day` (`HH:MM:SS` or `HH:MM`) is read in the reminder's own `timezone`, so 09:00
`America/New_York` lands as 13:00Z in summer. An unknown zone falls back to UTC and an unreadable
time keeps the start of the day; each is named `lossy` rather than applied silently.

## Fixture and tests

`backend/testdata/monica-v6-fixture/export.json` is a **hand-built** export document modelled on
`WriteAccountExport` in Monica's source at preview.3: five contacts (including the self contact, a
partial and a deceased contact), known and unknown template fields, a non-Gregorian birthday, an
embedded avatar, three relationships (including a user-defined type), a life event with attendance
flags, manual, birthday and remembrance reminders, a group and a profile. It is not captured from a
running instance; that remains an open item on #689.

- `backend/monica/detect_test.go` — every generation probe, the rejected-token path, and that the
  unauthenticated status probe never carries the token.
- `backend/monica/v6_test.go` — export create/poll/download, the scope refusal, version refusal,
  multi-page and server-capped pagination, retry exhaustion and cancellation during a retry wait.
- `backend/services/monica_v6_import_test.go` — the fixture through the real engine: contacts,
  tags, preferences, relationships, activities, reminders, circles, avatar, loss report, idempotent
  re-run, and the direction pin. `monica_v6_import_helpers_test.go` pins every mapped value of a
  kitchen-sink contact plus the timezone, name-representation, group-date, preference-row and
  partial-contact cases. The mapper is in the `services-import` gremlins scope.
- `backend/services/monica_v6_import_session_test.go` — Connect → fetch → preview for v6, and the
  Chandler/unknown refusals.

## Known limitations

- **Sensitive-fields scope required.** The account export contains every value; a key without the
  scope is refused by Monica and reported as `monica_v6_export_scope`.
- **Profiles are not imported.** Pets, possessions and other non-person records have no neutral
  contact home in this importer; ADR 0043's reusable entities are bundle-only today.
- **User-defined template fields are not imported.** Known default keys map; everything else is
  named in the loss report. Mapping them to local custom-field definitions is an open question.
- **Groups lose their structure.** Roles, membership dates, notes, files and group reminders fold
  to plain circle membership and are reported.
- **Life-event fields and entity participants are lost** and reported.
- **Life-event attendance and mode are not carried.** `user_was_there=false` and any set
  `is_in_person` are named `lossy`; the neutral `Activity` has neither.
- **Non-Gregorian recurring dates lose their calendar.** A `birthday` written in another calendar
  imports as its Gregorian date and is named `lossy`; the neutral model stores Gregorian partial
  dates only, so the yearly recurrence follows the Gregorian calendar.
- **The remembrance reminder link is not preserved.** The referenced reminder row imports or skips
  through `reminders[]`; the pointer itself has no neutral home and is named `lossy`.
- **Translations/phonetic name representations are not carried** (named per contact).
- **Sensitivity is not mapped.** Every imported value lands as `normal`. If Monica's export marks
  values as sensitive, they would leave the instance through sync and shares until mapped; see the
  ADR's open questions.
- **The server-side export is not deleted after download.** It stays on the Monica instance until
  Monica expires it.
- **The export format is a preview.** A different major is refused; preview.3 added fields while
  keeping version `2.0-preview.1`, so each preview needs a contract recheck and a stable tag must
  re-capture the fixture.
- **The wizard's classic options are only partly generation-aware.** The relationship checkbox
  filters relationships; life events, reminders and groups are always imported because a v6 export
  always carries them.
