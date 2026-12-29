# ADR 0050: Information architecture — one "People" hub for views of Contacts, one "Groups" destination, no new task surfaces

- **Status:** accepted
- **Date:** 2026-12-18
- **Decides:** issue #3146 (evaluate the information architecture from the content we actually
  capture). This ADR is the written evaluation and recommendation. It changes no code, route, API or
  locale string. The follow-up tickets it implies are listed under [Follow-ups](#follow-ups).
- **Revised 2026-12-18:** §6 and the Settings/Manage rows elsewhere were rewritten (Settings holds only configuration, in Android's eight groups; Sharing, Audit log, Data and Entities leave Settings). The earlier text kept them under Settings. Follow-ups: #3877 (web), #3878 (Android).
- **Related:** #3149 (Households vs Circles; its data-model call is ADR 0051, see §4), #3355 / #3356 (the
  provisional Daily / Explore / Plan & groups / Manage labels), #3835 (saved contact-list views),
  #3048 (shell chrome and the `ContactsPage` header, out of scope here), ADR 0029 (deep links and
  route stability), ADR 0039 (circle metadata and timeline), ADR 0041 (CardDAV scope by circle),
  ADR 0042 (standing shares), ADR 0043 (entities), `docs/breaking-change-policy.md` (MAINT-02).

## Context

The web drawer grew by accretion. Today `frontend/src/App.tsx` (`navTree`) has **11 top-level
destinations**, grouped by the provisional labels from #3355:

| Provisional section | Destinations (route) |
|---|---|
| Daily | Dashboard (`/`), Contacts (`/contacts`), Activities (`/activities`), Notes (`/notes`) |
| Explore | Network (`/network`), Map (`/map`) |
| Plan & groups | Occasions (`/occasions`), Households (`/households`), Circles & tags (`/circles`, tags at `/circles?tab=tags`) |
| Manage | Trash (`/trash`), Settings (`/settings`) |

Settings is a collapsible group whose children are Shares (`/shares`), Shared with me
(`/shared-with-me`), Shared by me (`/shared-by-me`), **Organisations, places & pets** (`/entities`),
Audit log (`/audit`), Data (`/settings/data`) and, for admins, Users, System events and System status.
Primary phone icons are Contacts and Notes (`PRIMARY_NAV_PATHS`).

The Android drawer (`android/app/src/main/kotlin/com/mycorrhizal/crm/NavDestinations.kt`) is a
separate registry with a **different grouping**:

| Android group | Destinations |
|---|---|
| People | Dashboard, Contacts, Circles, Tags, Households, Entities, Network, Map |
| Interactions | Activities, Notes, Occasions, Shares |
| Data & admin | Data, Import, Audit, Trash |
| Footer | Settings |

So the two clients already disagree on three placements: Entities (top level on Android, a Settings
child on web, #2649), Shares (top level on Android, a Settings child on web), and Circles/Tags
(one tabbed destination on web, two on Android). Neither is wrong, but nothing records why.

### What we capture, and which destination answers which question

| Content | Kind | Where it lives | Question it answers |
|---|---|---|---|
| Contacts (favourites, sensitivity, custom fields) | record collection | `/contacts`, `/contacts/:id` | Who do I know? |
| Households (co-residence, roles, address) | record collection | `/households` | Who lives together? |
| Circles and tags | record collection | `/circles` | How do I know them? |
| Entities (organisation, place, pet) | record collection | `/entities`, `/entities/:id` | What else is attached to them? |
| Relationship edges | **view over contacts** | `/network` | How are people connected? |
| Addresses | **view over contacts** | `/map` | Where are they? |
| Activities | record collection | `/activities`, contact timeline | What happened? |
| Life events | contact-scoped | contact detail only | What changed in their life? |
| Occasions and obligations | record collection | `/occasions`, dashboard | What is coming? |
| Reminders and cadence | contact-scoped | dashboard, contact detail | Who should I reach out to? |
| Notes | record collection | `/notes` | What did I write down? |
| Attachments | contact-scoped | contact detail | What do I have? |
| Search | **view over everything** | `/search`, top bar | Where is it? |
| Shares, audit, data, trash, users, system | administration | Settings group, `/trash` | Who can see it, what happened, can I undo it? |

Only Network, Map and Search are *views*; the rest are collections or contact-scoped. Dashboard is
the one place where Occasions and Reminders surface together.

## Evaluation

Criteria are the ones the issue lists. "Churn" is the user-visible cost of moving something.

| Option | Findability | Scan cost (top level) | Churn / break | Verdict |
|---|---|---|---|---|
| **A. Labels only** (shipped provisionally) | Unchanged; labels help scanning | 11 | None | Keep until v2.0.0. Cannot fix the objects-vs-views mix, and "Plan & groups" mixes a time surface (Occasions) with membership collections. |
| **B. Object-first hub** (everything under Contacts tabs) | Hides Households and Circles, which are collections with their own CRUD, standing shares (ADR 0042), CardDAV scope (ADR 0041) and cadence | ~6 | Moves 4 destinations | **Reject the full form.** Contacts already carries filters, bulk actions and (#3835) saved views; five heterogeneous tabs would overload it. |
| **B′. Views-only hub** (Network and Map become views of Contacts; Groups stay a peer) | Network and Map become reachable from where the contacts are, with the list's identity kept | 9 | Moves 2 drawer entries; **no route changes** | **Adopt** (v2.0.0 for the drawer move, v1.10.0 for the additive switcher). |
| **C. Task-first surfaces** (new Coming up / History) | Matches how people use a CRM, but both already exist | n/a | New product semantics | **Reject for now** (§3). |
| **D. Vault/workspace** | Different product model; needs workspace-scoped data and sharing | n/a | Data-model change | **Reject**, as the issue says. |

## Decision

### 1. Group by the question answered, but keep object-named destinations

Section labels stay (they cost nothing and the 1.9 review showed they scan well) but are regrouped
in v2.0.0 so each section answers one question. Destinations keep their object names. The target
(web and Android share this vocabulary; the Android registry adopts it in the same release):

| Section | Destinations | Notes |
|---|---|---|
| **Daily** | Dashboard, Contacts, Activities, Notes, Occasions | Occasions moves here from "Plan & groups": it is a time surface, not a grouping. |
| **Groups & places** | Groups, Organisations, places & pets | "Groups" is the one destination for Circles, Tags and Households (§4). |
| **Manage** | Sharing, Audit log, Data, Trash, Settings | Sharing, Audit log and Data move out of Settings (§6). |

That is **12 top-level destinations, against 11 today**: Network, Map, Households and Circles & tags
collapse into Contacts views and one Groups entry, while Entities, Sharing, Audit log and Data become
top-level (§5, §6). The scan-cost win moves into Settings, which drops from up to 12 children to 8
configuration groups. Network and Map are reachable from Contacts. The phone drawer uses the same sections and order (#3356 already
unified the lists); the primary phone pair stays Contacts and Notes (§7).

### 2. Network and Map are views of Contacts

Contacts gains a view switcher with three views: **List**, **Network**, **Map**. The switcher is a
control rendered on `/contacts`, `/network` and `/map`; **the three routes stay exactly as they are**
(ADR 0029; deep links, bookmarks and notification links keep working). The drawer's "Contacts" item
is current on all three. In v2.0.0 the separate Network and Map drawer entries are removed.

Rationale: the three pages answer different questions about the *same set of contacts*. A tab or
route per view keeps each page's own filters, heavy bundle chunk and render ceiling (#556) and avoids
making `/contacts` one giant page. The switcher also settles #3835's sequencing: saved views live in
the **List** view only, below the switcher, so the final list UI is "switcher, then saved-views bar,
then filters and list". #3835 does not need to wait for the drawer move.

Saved views are web-only for now: #3835 shipped them in the web app, and Android has none. The
List / Network / Map switcher (#3844) and the Groups tabs (#3845, §4) are also web-only so far.

Search stays in the top bar (#3048), not a destination.

### 3. No new top-level "Coming up" or "History" surfaces

Both already exist and neither needs a new destination:

- **Coming up** is the Dashboard (reminders, upcoming occasions, cadence-due contacts) plus
  Occasions for planning. Making it a separate destination would duplicate the Dashboard.
- **History** is Activities (and the contact timeline). Life events are contact-scoped facts about
  a person, not interactions; merging them into the Activities list would blur the type distinction
  the model keeps on purpose. If users ask for a cross-contact life-event feed, that is a new
  feature with its own ticket, not an IA change.

Option C is therefore rejected as a restructure; its useful half (Dashboard as the "Coming up" home)
is already true.

### 4. Households and Circles: one destination, two data models (IA scope only)

**IA decision:** present Circles, Tags and Households under **one "Groups" destination** with three
tabs. The web already does this for Circles and Tags (`/circles?tab=tags`); Households joins it.

**Data decision (settled by [ADR 0051](0051-households-stay-separate-and-address-write-through.md),
issue #3149): keep two models.** Households and Circles stay separate tables and API resources; the
tabs are the whole IA change, not a step towards a merged list. The deciding evidence:

- The two concepts carry different semantics that one label would hide: circles have standing
  shares (ADR 0042), CardDAV sync scope (ADR 0041) and an aggregate timeline (ADR 0039); households
  have co-residence roles with `since`/`until`, a typed shared address, ambient cadence and a gift
  list, and never leave the instance by themselves.
- Unifying the *navigation* removes the confusion recorded in #2181 (two near-synonymous
  destinations) without touching either model.
- A model merge would be a MAINT-02 break (v2.0.0) across four API resources, the account bundle,
  import, MCP, deep links and both clients, for a benefit the tabs already deliver. Nothing in this
  ADR depends on a merge, so no v2.0.0 ticket is filed for one.

Routes `/circles`, `/tags` (a redirect to `/circles?tab=tags`) and `/households` are kept (ADR 0029 deep links name
`circles/{id}`, `tags/{id}`, `households/{id}`).

### 5. Entities are a top-level People-adjacent collection, not part of Contacts and not Settings

Organisations, places and pets (ADR 0043) are their own record collection with their own detail
pages, links to contacts and merge. Pets are people-adjacent but organisations and places are not, so
folding Entities into Contacts would reintroduce the problem it solves. Settings is the wrong home:
Entities are daily content, not configuration. Android already made this call (#2649). Web follows:
Entities becomes a top-level destination in "Groups & places".

### 6. Settings holds configuration only, in Android's eight groups

Settings is for configuring the app. Sharing, entities, audit, data and trash are content or
operations, not configuration, so they are not under it. Android's Settings hub
(`android/feature/settings/.../SettingsScreen.kt`) already has the right shape, so **web adopts
Android's eight groups: names, icons and order**.

| # | Group | Icon | Web route | Android route · screen |
|---|---|---|---|---|
| 1 | **Account** | Person | `/settings/account` | `settings/account` · `AccountSettingsScreen` |
| 2 | **Appearance** | Palette | `/settings/appearance` | `settings/appearance` · `AppearanceSettingsScreen` |
| 3 | **Privacy & security** | Lock | `/settings/privacy` | `settings/privacy` · `PrivacySettingsScreen` |
| 4 | **Contacts & fields** | Contacts | `/settings/contacts-fields` | `settings/contacts-fields` · `ContactsFieldsSettingsScreen` |
| 5 | **Tracking & notifications** | Notifications | `/settings/tracking` | `settings/tracking` · `TrackingSettingsScreen` |
| 6 | **Integrations** | Extension | `/settings/integrations` | `settings/integrations` · `IntegrationsSettingsScreen` |
| 7 | **Administration** (admins only) | AdminPanelSettings | `/settings/administration` | `settings/administration` · `AdministrationSettingsScreen` |
| 8 | **About** | Info | `/settings/about` | `settings/about` · `AboutSettingsScreen` |

`/settings` is the hub: a list of these groups (Administration only for admins). A non-admin who
opens an Administration page directly is sent to the dashboard. On web the drawer
shows Settings as a group with the same children; tapping the *label* navigates to `/settings` and
opens the group, the chevron only expands or collapses. A group with nothing to show on a platform is
hidden there (call/SMS logging on web).

**Contents.** Features on one platform only are the gap list the implementation tickets close.

| Group | Contents | Android gap (web has it) |
|---|---|---|
| Account | Server/session info and servers (Android only), your contact, change password, two-factor, passkeys, DAV password policy, active sessions, API tokens, delete account | DAV password, sessions, your contact, delete account |
| Appearance | Language, date format, time format, colour theme | — |
| Privacy & security | Biometric device grants, assistant (MCP) activity; app lock and screenshot privacy (Android only) | — |
| Contacts & fields | Field visibility, custom field definitions, **link types (name, URL template, icon)**; link actions and circle/tag triage (Android only; triage is a one-time legacy cleanup, on web only the unlisted `/circle-tag-triage` page) | **link-types screen (new)**; remove the "shared entities" row (Entities are not Settings, §5) |
| Tracking & notifications | Notifications, birthday filter; call and SMS logging (Android only) | birthday filter |
| Integrations | CardDAV scope, calendar sync, contact sync, feeds, webhooks, Immich, Paperless, Seafile, Nextcloud, GeoPulse | CardDAV scope, contact sync, feeds |
| Administration | Users, system events (with its diagnostics action), system status | system status |
| About | Version and build details, system-status link for admins; feedback, glossary, licences (Android only) | — |

**Not Settings** (top-level drawer destinations on web, drawer entries on Android):

| Destination | Web route(s) | Android |
|---|---|---|
| Sharing (Shares, with Shared with me and Shared by me as children; the pending-share badge, #2690, sits on the collapsed parent) | `/shares`, `/shared-with-me`, `/shared-by-me` | Shares |
| Organisations, places & pets (§5) | `/entities` | Entities |
| Audit log | `/audit` | Audit |
| Data: file import (CSV/vCard, Monica, Meerkat, Mycorrhizal bundle) and import history; CSV export with field picker; vCard/JSContact export; account bundle export (the backup; its restore is the bundle import); relationship and address suggestions; entities-from-contacts helper | `/settings/data` | Data (export, relationship and address suggestions, `data/restore-bundle`), Import |
| Trash | `/trash` | Trash |

Trash stays its own item beside Data, not a child of it: it is an undo button users reach for in a
hurry. Data keeps the URL `/settings/data` (ADR 0029). Administration is a Settings group (as on
Android) and keeps its three pages' URLs; the drawer keeps Administration current on them.

The web/Android difference ADR 0050 originally accepted for Shares, Data and Audit goes away: both
clients now list them outside Settings.

### 7. The phone drawer uses the same grouping; the primary set stays Contacts and Notes

No shorter primary set. The phone AppBar keeps its two icons (Contacts, Notes); the temporary drawer
is the same list component as the permanent one (#3356). The view switcher (§2) and Groups tabs (§4)
must fit at 375px without horizontal page scroll.

## Route-to-section map (every current route maps to exactly one section)

| Route | Target section / destination | Moves in |
|---|---|---|
| `/` | Daily / Dashboard | — |
| `/contacts`, `/contacts/:id`, `/contacts/:id/prep`, `/search`, `/share` | Daily / Contacts | — |
| `/network`, `/map` | Daily / Contacts (views) | drawer entry removed v2.0.0 |
| `/activities` | Daily / Activities | — |
| `/notes` | Daily / Notes | — |
| `/occasions` | Daily / Occasions | reorder v2.0.0 |
| `/circles`, `/tags` (redirect), `/circle-tag-triage`, `/households` | Groups & places / Groups | drawer entries merged v2.0.0 |
| `/entities`, `/entities/:id` | Groups & places / Organisations, places & pets | promoted v1.10.0 (additive), Settings child removed v2.0.0 |
| `/trash` | Manage / Trash | — |
| `/settings` (hub), `/settings/{account,appearance,privacy,contacts-fields,tracking,integrations,administration,about}`, `/users`, `/system-events`, `/system-status` | Manage / Settings (Administration only for the last three) | v1.10.0 or v2.0.0, see below |
| `/shares`, `/shared-with-me`, `/shared-by-me` | Manage / Sharing | out of Settings |
| `/audit` | Manage / Audit log | out of Settings |
| `/settings/data` | Manage / Data | out of Settings; URL unchanged |
| `/device` | outside the drawer (device sign-in) | — |
| `/login`, `/register`, `/api-tokens` (redirect) | outside the drawer | — |

No route is removed or renamed. `/settings` stops being one long page and becomes the hub (the cards it held move to the sub-pages above), and `/api-tokens` redirects to `/settings/account`.

## What is breaking and what is not

MAINT-02 covers the API, config, CLI, exports and documented behaviour; it does not list drawer
placement. The maintainer's triage of #3146 nevertheless sets the working rule: **anything that
moves or removes a destination ships in v2.0.0; anything purely additive ships in v1.10.0.** Applying
it:

| Change | Release | Why |
|---|---|---|
| View switcher (List / Network / Map) on the three pages, drawer unchanged | v1.10.0 | Additive entry points; no destination moved. |
| Groups tab strip (Circles / Tags / Households) on `/circles` and `/households`, drawer unchanged | v1.10.0 | Additive; both drawer entries stay. |
| Settings hub with eight sub-pages; Sharing, Audit log, Data and Entities move out of Settings on web; Android link-types screen and gap list (§6) | v1.10.0 | The one exception to the moves-ship-in-v2.0.0 rule, decided 2026-12-18: it fixes a Settings grouping that is wrong today, every page keeps its URL and stays reachable, and the old long `/settings` page is replaced by a hub that links to everything it held. Release note: "Settings is now organised into the same groups as Android." |
| Remove Network, Map and Households drawer entries; merge Circles & tags into Groups; move Occasions; regroup sections (web and Android) | v2.0.0 | Moves and removes destinations. Needs a release note and a documented migration path ("same pages, new entry points"). |

## Consequences

- Top-level scan cost on web goes from 11 to 12, but Settings shrinks from up to 12 children to 8 configuration groups, and the drawer groups answer one question each. Android has 17 drawer entries today (Circles, Tags, Households, Network, Map, Shares, Import and others); its v2.0.0 ticket applies the same sections and merges Circles, Tags and Households into Groups and Network and Map into Contacts, leaving 11.
- Network and Map lose a drawer entry, so daily users of those pages need one extra click (via
  Contacts) after v2.0.0; the v1.10.0 switcher gives a full release of overlap to learn it. Mitigation
  if telemetry-free feedback shows pain: keep Network or Map as a drawer shortcut (reversible, not a
  data change).
- Each new control sits inside the single `navigation` landmark constraint: **no second `nav`
  landmark** (`App.test.tsx` and the e2e landmark tests count one).
- Locale cost: new strings are needed in every file under `frontend/src/i18n/locales` (`de`, `en`,
  `es`, `fr`, `it`, `nl`) and the Android string resources; each ticket lists the keys.
- Households and Circles stay separate models (ADR 0051), so the Groups tabs are permanent and the Groups label is final.

## Rejected alternatives

- **Keeping Shares, Audit log, Data and the admin pages under Settings (this ADR's first version).**
  They are not configuration, which made Settings a catch-all and let web and Android disagree about
  where they live.

- **Full Contacts hub (Option B).** Hides collections with their own sharing and sync semantics.
- **New Coming up / History destinations (Option C).** Duplicates the Dashboard and Activities.
- **Vault/workspace (Option D).** A data-model change for a problem we do not have.
- **Moving routes.** Unnecessary: every benefit comes from entry points and switchers, and ADR 0029
  keeps deep links stable.

## Follow-ups

- [#3844](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3844) — Contacts view switcher (v1.10.0)
- [#3845](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3845) — Groups tab strip (v1.10.0)
- [#3846](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3846) — Entities drawer entry (v1.10.0; now delivered by #3877, which also removes the Settings child)
- [#3847](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3847) — web drawer restructure (v2.0.0)
- [#3877](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3877) — web Settings hub, sub-pages and drawer regrouping (§6; supersedes #3867 and #3868)
- [#3878](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3878) — Android link-types screen and Settings gap list (§6)
- [#3848](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3848) — Android drawer restructure (v2.0.0)

The household data-model decision and the apply-address write-through rule are ADR 0051; its
implementation tickets are all additive (v1.10.0) and none changes a destination or route.

#3835 proceeds after the switcher's header slot is fixed and needs no other change.
