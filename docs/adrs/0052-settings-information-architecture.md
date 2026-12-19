# ADR 0052: Settings information architecture — one set of groups on web and Android, and only configuration lives under Settings

- **Status:** proposed
- **Date:** 2026-12-18
- **Decides:** the grouping, names, icons and contents of Settings on every client, and which
  destinations are *not* Settings. This ADR changes no code; web and Android implementation are the
  tickets under [Implementation](#implementation).
- **Amends:** [ADR 0050](0050-information-architecture.md) §6 and its route-to-section map for the
  Settings group (web). Everything else in ADR 0050 stands.
- **Related:** ADR 0029 (route stability), `docs/breaking-change-policy.md` (MAINT-02).

## Context

Android's Settings hub (`android/feature/settings/.../SettingsScreen.kt`) already has a clear shape:
eight groups, each with a name, an icon and a one-line summary, opening a sub-screen. Web had one long
`/settings` page, a second long page at `/settings/data`, and a drawer group called Settings whose
children were Shares, Shared with me, Shared by me, Organisations/places/pets, Audit log, Data and the
admin pages — none of which is a setting. Configuration was split across the two pages (field
visibility, custom fields and sync on Data; link types on Settings), tapping the Settings label did not
read as "open Settings", and Android had no link-types screen at all.

## Decision

Everything below is the target state; "today" means before the implementation tickets land.

### 1. Android's eight groups are the Settings IA on both platforms

Names, order and icons are Android's (Material Outlined set). Web uses the same names and icons.

| # | Group (title) | Icon | Web route | Android route / screen |
|---|---|---|---|---|
| 1 | **Account** | Person | `/settings/account` | `settings/account` · `AccountSettingsScreen` |
| 2 | **Appearance** | Palette | `/settings/appearance` | `settings/appearance` · `AppearanceSettingsScreen` |
| 3 | **Privacy & security** | Lock | `/settings/privacy` | `settings/privacy` · `PrivacySettingsScreen` |
| 4 | **Contacts & fields** | Contacts | `/settings/contacts-fields` | `settings/contacts-fields` · `ContactsFieldsSettingsScreen` |
| 5 | **Tracking & notifications** | Notifications | `/settings/tracking` | `settings/tracking` · `TrackingSettingsScreen` |
| 6 | **Integrations** | Extension | `/settings/integrations` | `settings/integrations` · `IntegrationsSettingsScreen` |
| 7 | **Administration** (admins only) | AdminPanelSettings | `/settings/administration` | `settings/administration` · `AdministrationSettingsScreen` |
| 8 | **About** | Info | `/settings/about` | `settings/about` · `AboutSettingsScreen` |

`/settings` is the hub (a list of these groups, Administration only for admins). On web the drawer
shows **Settings** as a group whose children are the same entries; tapping the *label* navigates to
`/settings` and opens the group, the chevron only expands or collapses it. Groups with no content on a
platform are hidden on that platform (for example call/SMS logging on web).

### 2. What each group contains

Features present on only one platform today are marked; the other platform adds them (or documents why
not) — this is the gap list.

| Group | Contents | Web has it | Android gap |
|---|---|---|---|
| Account | Server/session info (Android), servers & attach-to-remote (Android), your contact ("me"), change password, two-factor, passkeys, CardDAV/CalDAV password policy, active sessions, API tokens, delete account | all but servers | DAV password, active sessions, your contact, delete account |
| Appearance | Language, date format, time format, colour theme | all | — |
| Privacy & security | Biometric device grants, assistant (MCP) activity; Android also app lock and screenshot privacy | grants, activity | app lock/screenshots are Android-only |
| Contacts & fields | Contact-field visibility, custom field definitions, **link types (name, URL template, icon)**, link actions (Android), entities shared (Android), circle/tag triage (Android) | field visibility, custom fields, link types | **link-types screen (new)** |
| Tracking & notifications | Notifications, birthday filter (by circle); Android also call and SMS logging | notifications, birthday filter | birthday filter |
| Integrations | CardDAV scope, calendar sync, contact sync, feeds, webhooks, Immich, Paperless, Seafile, Nextcloud, GeoPulse | all | CardDAV scope, contact sync, feeds |
| Administration | Users, system events, system status | links to the three pages | system status |
| About | Version/build details, feedback, glossary and licences (Android), link to system status (admins) | build card | feedback/glossary/licences are Android-only |

### 3. What is not Settings

These are top-level drawer destinations (web) or drawer entries (Android), never under Settings:

| Destination | Web route(s) | Android |
|---|---|---|
| Sharing (group: Shares, Shared with me, Shared by me; pending-share badge) | `/shares`, `/shared-with-me`, `/shared-by-me` | Shares |
| Organisations, places & pets (Entities) | `/entities` | Entities |
| Audit log | `/audit` | Audit |
| Data (import, export, backup/restore, merge suggestions, entities-from-contacts helper) | `/settings/data` | Data, Import |
| Trash | `/trash` | Trash |

Deliberate differences, with reasons: **Trash stays its own drawer item** next to Data instead of a
child of Data (ADR 0050 §6: it is an undo button users reach for in a hurry). **Data keeps its URL**
`/settings/data` (ADR 0029, no route changes) although it is no longer a Settings group. Administration
is a Settings group (as on Android) rather than a separate drawer group; its three pages keep their
URLs and the drawer keeps the Administration entry current on them.

### 4. Routes

No route is removed. New: `/settings/{account,appearance,privacy,contacts-fields,tracking,integrations,administration,about}`.
Changed: `/settings` is today one long page and becomes the hub, so deep links to a card on the old page land
on the hub; `/api-tokens` (already a redirect) redirects to `/settings/account`. `/settings/data`,
`/shares`, `/shared-with-me`, `/shared-by-me`, `/entities`, `/audit`, `/users`, `/system-events`,
`/system-status` are unchanged. Cards that move (web): field visibility, custom fields and calendar/contact
sync leave `/settings/data`; link types and the integrations list leave `/settings`;
entities-from-contacts moves to Data.

### 5. Relationship to ADR 0050's release rule

ADR 0050 scheduled drawer moves for v2.0.0 and only additive changes for v1.10.0. Drawer placement is
not a MAINT-02 surface (no API, config, CLI, export or route changes) and every moved page keeps its
URL, so the migration path is "same pages, new entry points". The maintainer decides whether the
Settings regrouping ships with v1.10.0 or waits for v2.0.0 alongside ADR 0050's restructure; the
tickets below do not assume either. ADR 0050 §6's "Entities leave Settings" and "Shares, Audit and
Data stay under Settings" are replaced by §3 above.

## Implementation

Two tickets, web first because Android's hub already matches (see the issues linked from the PR):

1. **Web** ([#3877](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3877)): hub + eight sub-pages, drawer regrouping (Sharing, Audit log, Data, Trash, Entities out of
   Settings; Administration inside), label tap navigates and opens the group, chevron only toggles,
   `/api-tokens` redirect, locale keys in all six files, e2e route lists.
2. **Android** ([#3878](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3878)): link-types screen under Contacts & fields and the gap list in §2; the eight groups,
   names, icons and order stay as they are.

## Consequences

- One mental model across clients; adding a setting means picking one of eight groups.
- The web Settings area becomes eight small pages instead of two very long ones (a smaller tab order and
  load per page).
- Locale cost (web): group titles/descriptions in all six locale files and a Sharing drawer label;
  Android strings already exist for the titles.
