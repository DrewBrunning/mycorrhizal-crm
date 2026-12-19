# ADR 0050: Information architecture — one "People" hub for views of Contacts, one "Groups" destination, no new task surfaces

- **Status:** accepted
- **Date:** 2026-12-18
- **Decides:** issue #3146 (evaluate the information architecture from the content we actually
  capture). This ADR is the written evaluation and recommendation. It changes no code, route, API or
  locale string. The follow-up tickets it implies are listed under [Follow-ups](#follow-ups).
- **Amended by:** [ADR 0052](0052-settings-information-architecture.md) — §6 and the Settings rows of the route map (Shares, Audit, Data and Entities are no longer Settings children on web; Settings holds eight configuration groups).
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
| **Manage** | Trash, Settings | Unchanged. |

That is **9 top-level destinations, down from 11**, with Network and Map reachable from Contacts and
Entities promoted out of Settings. The phone drawer uses the same sections and order (#3356 already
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

### 6. Settings versus top level

- **Stays top level:** Trash (it is an undo button users reach for in a hurry), Settings.
- **Stays under Settings on web:** Shares (with the pending-share badge on the collapsed parent,
  #2690), Audit log, Data, and the admin pages. Android continues to list Shares, Data, Import and
  Audit at top level because its drawer is a flat scroll list with no collapsible Settings group;
  that is an accepted client difference, not a bug.
- **Leaves Settings:** Entities (§5), after v2.0.0; a duplicate Settings child may exist during
  v1.10.0.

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
| `/settings`, `/settings/data`, `/shares`, `/shared-with-me`, `/shared-by-me`, `/device`, `/audit`, `/users`, `/system-events`, `/system-status` | Manage / Settings | — |
| `/login`, `/register`, `/api-tokens` (redirect) | outside the drawer | — |

No route is removed, renamed or redirected by this ADR.

## What is breaking and what is not

MAINT-02 covers the API, config, CLI, exports and documented behaviour; it does not list drawer
placement. The maintainer's triage of #3146 nevertheless sets the working rule: **anything that
moves or removes a destination ships in v2.0.0; anything purely additive ships in v1.10.0.** Applying
it:

| Change | Release | Why |
|---|---|---|
| View switcher (List / Network / Map) on the three pages, drawer unchanged | v1.10.0 | Additive entry points; no destination moved. |
| Groups tab strip (Circles / Tags / Households) on `/circles` and `/households`, drawer unchanged | v1.10.0 | Additive; both drawer entries stay. |
| Entities added to the web drawer top level, Settings child kept | v1.10.0 | Additive duplicate, matching Android (#2649). |
| Remove Network, Map and Households drawer entries; merge Circles & tags into Groups; move Occasions; regroup sections; remove the Settings Entities child (web and Android) | v2.0.0 | Moves and removes destinations. Needs a release note and a documented migration path ("same pages, new entry points"). |

## Consequences

- Top-level scan cost drops from 11 to 9 on web. Android has 17 drawer entries today (Circles, Tags, Households, Network, Map, Shares, Import and others); its v2.0.0 ticket applies the same sections and merges Circles, Tags and Households into Groups and Network and Map into Contacts, leaving 11.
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

- **Full Contacts hub (Option B).** Hides collections with their own sharing and sync semantics.
- **New Coming up / History destinations (Option C).** Duplicates the Dashboard and Activities.
- **Vault/workspace (Option D).** A data-model change for a problem we do not have.
- **Moving routes.** Unnecessary: every benefit comes from entry points and switchers, and ADR 0029
  keeps deep links stable.

## Follow-ups

- [#3844](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3844) — Contacts view switcher (v1.10.0)
- [#3845](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3845) — Groups tab strip (v1.10.0)
- [#3846](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3846) — Entities drawer entry (v1.10.0)
- [#3847](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3847) — web drawer restructure (v2.0.0)
- [#3848](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3848) — Android drawer restructure (v2.0.0)

The household data-model decision and the apply-address write-through rule are ADR 0051; its
implementation tickets are all additive (v1.10.0) and none changes a destination or route.

#3835 proceeds after the switcher's header slot is fixed and needs no other change.
