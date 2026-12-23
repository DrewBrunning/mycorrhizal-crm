# ADR 0045: Monica v6 import — account export, generation detection, and a named-loss prototype

- **Status:** proposed (prototype; do not merge until Monica ships a non-preview v6 tag)
- **Date:** 2026-11-30
- **Decides:** issue #689 (Monica v3/v6 import) — the prototype shape, not the final release plan.
- **Related:** ADR 0007 (one shared source-import framework), ADR 0043 (reusable entities),
  issue #351 (classic Monica mapping), issue #549 (classic Monica assistant), issue #2084 (Meerkat
  generation split).

## Context

Monica's rewrite replaced `main` on 2026-11-24 and ships as **v6.0.0-preview.x** ("Monica v3" in
the code, "Monica classic" for the old app; the prototype was written against preview.1 and
rechecked against preview.2 and preview.3). Its data model does not resemble classic Monica:

- an account holds **vaults**;
- a vault holds **contacts** and non-person **profiles** (entities such as pets or companies);
- a contact's page is shaped by a **template version**, so everything beyond name/flags is a flat
  list of values keyed by user-defined section/field keys;
- relationships, life events, reminders, groups, possessions and locations are separate records;
- the JSON API is documented as OpenAPI at `/docs/api`.

The issue deliberately waits for a stable tag before shipping. This ADR records what a prototype
against preview.1 found, and what preview.2 and preview.3 changed or left unchanged, so the
eventual implementation starts from evidence rather than guesses.

Preview.2 (2026-12-05) did not move the import contract. The account export is still document
version `2.0-preview.1` with the same create/poll/download endpoints and the same
`sensitive-fields` rule; `/api/v1/status` still reports `version` (it only gained an additive
`mobile` block). It did add the contact-pages read described below and OAuth sign-in for the
official mobile apps; a personal API key remains the import credential.

Preview.3 also left `WriteAccountExport::VERSION` at `2.0-preview.1`, the create/poll/download
endpoints and the sensitive-fields rule unchanged. It added fields to the document:
`is_deceased`, `deceased_on` and `remembrance_reminder` on contacts; `calendar` and `calendar_date`
on field values; `user_was_there` and `is_in_person` on life events; and `inactive_reason` on
reminders. The prototype reads the death date as the contact's death anniversary and names the new
facets it cannot carry (non-Gregorian recurrence, life-event attendance and mode, the remembrance
pointer, bare death markers) in the loss report. The unchanged version number is a warning: additive changes are not
visible to the major-version gate, so each preview or tag needs a contract recheck.

## What the prototype found

### 1. The per-contact JSON is not a usable import source

`GET /api/v1/vaults/{vault}/contacts/{contact}` returns a `ContactResource`: name representations,
nickname, categories, flags, avatar and counters. It does **not** return the contact's field
values. Three routes carry those:

- `GET /api/v1/vaults/{vault}/contacts/{contact}/pages` — every page of the contact's template
  version with its field values, shaped for the contact page (display-formatted values plus a
  writable `input` form); sensitive fields are hidden unless the key holds `sensitive-fields`. This
  arrived in preview.2;
- `GET /api/v1/vaults/{vault}/contacts/{contact}/vcard` — a vCard 4.0 card, behind the
  `vcard-export` feature flag; and
- the **account export** — `POST /api/v1/exports`, poll `GET /api/v1/exports/{id}`, download
  `GET /api/v1/exports/{id}/download`.

The pages route is the simplest contact-shaped JSON read, but it is one request per contact and its
values are rendered for display rather than the export's raw value/list-item shape. The vCard route
is the simplest path for an existing vCard parser, but it is flag-gated and also one request per
contact at 60 requests/minute. The account export is one background job and one download, carries
every value in the template's own keys and the stable relationship-type keys, and is documented as
"another instance of this application can import it". It requires an API key with the
`sensitive-fields` scope because it contains sensitive values.

### 2. Detection is cheap and worth doing before sending the token

`GET /api/v1/status` is unauthenticated and reports `version`. The classic probe is the existing
`GET /api/contacts?limit=1`. Chandler (`5.x`) answers `/api/user` and `/api/vaults` but has no
contacts API. The order matters: ask v6 status first, then send the token to the classic probe, then
recognise Chandler so it can be refused with an explanation rather than "not Monica".

### 3. The template model is the real cost, not the transport

Default template fields have stable keys (`email`, `phone`, `address`, `birthday`, `job_role`,
`organisation`, ...), which map onto the neutral `Card`. Every account may rename, delete or invent
fields; those have no neutral home and must be named in the loss report. Profiles are worse: a pet
or a possession is not a person, and this repo's reusable-entity model (ADR 0043) is bundle-only
today, so profiles are deliberately not imported in the prototype.

## Decision

### 1. Split Monica by generation, first match wins

`backend/monica/detect.go` returns `classic`, `v6`, `chandler` or `unknown`, with `supported`,
`reason` and a stable `reason_code`, modelled on `meerkatapi.Detect`. A v6 **6.x** is supported; a
**7.x** is still reported as `v6` but unsupported ("newer than tested"). Chandler is unsupported
with `monica_version_chandler_unsupported` and **no** "try anyway" path, because there is nothing to
import over its API; the message points at vCard/CardDAV.

Classic detection leaves the existing adapter, mapper, fixtures and tests untouched.

### 2. The v6 adapter reads the account export; the mapper consumes it

`monica.Client.FetchV6Export` performs the create/poll/download handshake and parses the versioned
document (`2.x`). An unknown major version is refused (`monica_v6_export_format`), because silently
reading a moved shape is the loss this importer exists to avoid. A missing sensitive-fields scope
is reported distinctly (`monica_v6_export_scope`).

`services.MapMonicaV6Export` is a **mapper on the shared framework** (ADR 0007), not a third
pipeline: it produces `ImportSourcePlan` contacts as neutral `contactmodel.Record` values plus
relationships, activities, reminders, tags and circles, and the existing engine applies them
transactionally and idempotently.

### 3. Mapping and the loss report

| v6 export | Lands as | Loss reported |
|---|---|---|
| display name representation (`prefix`, given, additional, family, suffix) | `Card.Name` components + `Full` | non-display transliterations/phonetics are not carried |
| nickname, maiden name | `Card.Nicknames`, surname2 component | |
| `is_deceased`, `deceased_on` | death anniversary, partial date | bare marker without a date is `transformed` |
| `remembrance_reminder` | — | named `lossy`; the referenced reminder imports/skips through `reminders[]` |
| `email`, `phone`, `website`, `address` values | `Card.Emails`, `Phones`, `Links`, `Addresses` | extended address line folds into the street line |
| `birthday` (`year_is_unknown`, `calendar`) | birth anniversary, partial date | non-Gregorian value imports its Gregorian date and is named `lossy`; recurrence follows Gregorian |
| `gender`, categories, hobbies/passions, languages | `CRMEnvelope.Gender`, tags, `Card.PersonalInfo`, preferred languages | |
| `description`, notes, job role, organisation, how-we-met | `CRMEnvelope.ContactInformation`, `Card.Notes`, titles, organisations, `HowWeMet` | |
| dietary preferences / favourite food and drink | food/drink `Preference` | |
| every other template field | — | `unsupported`, named per contact and field |
| avatar file | embedded `Card.Media` photo (export carries the bytes) | missing file is named |
| relationships | directed edge, `contact_a` → `contact_b` | user-defined/no-key types fall back to `related_to`; status/notes/period kept in metadata |
| life events | `Activity` with all contact participants | life-event template fields and non-contact participants named; `user_was_there=false` and a set `is_in_person` named `lossy` |
| reminders | `Reminder`, cadence folded to the local vocabulary | interval multiples that cannot fold are named; inactive rows (with `inactive_reason`) and past one-time rows skipped |
| groups | `Circle` with current members | roles, dates, notes, files, reminders named |
| profiles (entities) | — | `unsupported`, named per profile |
| partial contacts | — | `skipped` (as the classic mapper does) |

The self contact (`is_me`) becomes `plan.SelfContact`, so the engine merges it onto the
destination's own "Me" instead of creating a second one.

### 4. The prototype stays behind the existing assistant's contract

`MonicaImportManager.Connect` detects the generation and stores it on the session; `runFetch`
branches to the v6 export fetch. The connect response shape does not change, so the web and Android
wizards keep working. The classic relationship/extras checkboxes are only partly generation-aware in
the prototype: the relationship checkbox filters the plan, but life events, reminders and groups are
imported unconditionally because a v6 export always carries them. That is a follow-up, not a reason
to fork the UI now.

## Consequences

- **A v6 import needs an API key with the sensitive-fields scope.** This is a real UX requirement,
  not an implementation detail; the import cannot run with a default key. The alternatives avoid it
  only partly: the preview.2 contact-pages read still needs the scope for sensitive values, and the
  vCard-per-contact route is flag-gated and 60× slower.
- **The export format is a moving target.** `WriteAccountExport::VERSION` is still
  `2.0-preview.1`, even after preview.3 added fields; the importer accepts `2.x` and refuses other
  majors. Every preview needs a contract recheck, and a stable tag must re-capture fixtures and
  re-run the hand-verify pins.
- **The prototype fixture is hand-built from the exporter's source, not captured from a real
  instance.** It exercises the shape and the pipeline; the issue's "fixtures captured from a real v6
  instance" step remains open.
- **Profiles are not imported.** ADR 0043's reusable entities are bundle-only; mapping Monica
  profiles onto them is a separate decision, as is mapping them onto animal contacts.
- **Groups are lossy circles.** A Monica group has roles, periods, notes, files, life events and
  reminders; a local circle has name, description and members. The report names every dropped
  facet.
- **Chandler is refused, not imported.** Its only API surface is users and vaults; the message
  points at vCard/CardDAV.

## Open questions for the stable-tag implementation

1. Does the stable release keep the account export version and the sensitive-fields scope rule?
2. Should profiles become reusable entities (ADR 0043) or animal-kind contacts, or stay unsupported?
3. Should user-defined template fields become local custom-field definitions (with a stable
   key/label mapping), or remain named losses?
4. Is vCard-per-contact, or the preview.2 contact-pages read, a useful fallback when the export
   key/scope is unavailable, or does the answer stay "mint a key with the scope"?
5. How should a live v6 preview show the export's background job (creation, queue wait, size) in the
   wizard's progress phases?
6. Does the export mark individual values as sensitive? Preview.2's contact-pages read marks
   sensitivity per field, but the export still carries no per-value flag (preview.3 did not add one)
   and the hand-built fixture has none, so every value imports as `normal`. A real capture must
   answer this before shipping: a sensitive value imported as `normal` leaves the instance through
   CardDAV sync and shares, so it needs to map to `private`/`secret`.
7. Should the importer delete the server-side export once it has downloaded it? The document holds
   every sensitive value of the account and otherwise stays on the Monica instance until it
   expires. The prototype does not call a delete route because none is confirmed in the export
   API (preview.3 still exposes no delete route); the capture should check for one.
