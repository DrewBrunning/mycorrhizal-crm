---
title: Android app
parent: Getting Started
nav_order: 1
---

# Android app

The Android client talks to **your own** Mycorrhizal server — it is not a standalone app and ships no
default or hosted backend. Before installing it, have a server running; the client refuses to talk to
a server below the client/server compatibility floor (see [client/server compatibility](client-compatibility-policy.html)),
which moved to **`v1.0.0`** at the 1.0 major (issue #1170). The app requires Android **8.0 (API 26)**
or later.

## Install channels

The same source tree is built into three distribution variants, one per channel (the *why* is
[ADR 0022](adrs/0022-distribution-variants.md)). **Each channel signs its build with a different
key**, and Android refuses to update an installed app with an artifact signed by another key — so
install from the channel you intend to stay on.

| Channel | Build | Reminder push | Where to get it |
|---|---|---|---|
| GitHub Releases, updated by [Obtainium](https://obtainium.imranr.dev/) | `obtainium` | FCM fast path, WorkManager polling fallback | the project's [Releases page](https://github.com/DrewBrunning/mycorrhizal-crm/releases) |
| [F-Droid](https://f-droid.org/) | `foss` — no Firebase/Google Play Services | WorkManager polling only | the official F-Droid client (submission in progress, issue #1133) |
| Google Play | `play` — no call/SMS capture | FCM fast path, WorkManager polling fallback | Play listing in progress (issue #1201) |

The `obtainium` and `play` builds include Firebase Cloud Messaging (FCM) as a *latency fast-path*; it
is optional at runtime and does nothing without a server-side Firebase configuration. Every channel
delivers reminders through the WorkManager polling workers, so the `foss` (F-Droid) build — which
carries no Firebase or Google Play Services class at all — loses only the fast path, not reminders.

The `play` build omits the opt-in call/SMS activity-logging feature entirely, because Google Play
restricts `READ_SMS`/`RECEIVE_SMS`/`READ_CALL_LOG` to an app that is the user's default dialer or SMS
handler (issue #1200). The `obtainium` and `foss` builds keep it.

## Switching channels

All three variants deliberately share `applicationId = com.mycorrhizal.crm`, but each store signs
with its own key (the project's release keystore for Obtainium, F-Droid's key for F-Droid, and Google
Play App Signing for Play). Android therefore treats them as different apps for update purposes:

**Switching channels requires uninstalling the old app and installing the new one.** This is inherent
to publishing one application through multiple stores; it is not a bug.

Your contacts and history live on your server, so a reinstall re-downloads them after you sign in.
Only the app's on-device settings, offline mirror and [unsent items](#writing-while-offline) are
local. Before uninstalling, check **Data > Unsent Items**: what is listed there is lost with the app.
With nothing listed, the app is safe to uninstall if you can sign in again.

## Signing in

The login screen has one read-only **Server** row showing the active profile. Tapping it opens the
server picker: choose a remembered server, choose **This device only** when local mode is available,
or add a server URL in the picker's Add flow. The screen then offers the methods the active server
supports:

- **Username and password**, the password-manager/autofill form, or a `mycorrhizal_` **API token**.
- **SSO** when the server has OIDC configured.
- **Sign in with a passkey** when the operator enabled native Android passkeys on this server
  (ADR 0034) and the device has Credential Manager. It is a passwordless, discoverable credential;
  the device's fingerprint/face/screen-lock/PIN is verified locally.
- **Sign in with biometrics** when this install already holds a device grant (ADR 0014 addendum).
  Reaching the login screen with an enrolled device opens the OS prompt automatically; cancelling it
  leaves the normal server/username/password form and the **Sign in with biometrics** button for a
  retry. The action appears only while the active server still matches the grant's server; it runs the
  same OS biometric/device-credential prompt as App lock, then exchanges the revocable grant for a
  session. An explicit logout keeps this credential so you can sign in with biometrics next time.
  Signing in with a different account removes the previous account's local grant and offers
  enrollment again; **Settings → Privacy & Security → Turn off biometric sign-in** or turning App
  lock off revokes it (server first). Password changes/resets and 2FA posture changes also revoke it.

The password/passkey/biometric form is never shown without an active server, and a failed or dismissed
prompt leaves the password form usable.

If calls or texts are still waiting to sync (for example after your session expired), choosing or
adding another server on the login screen says how many will be discarded and asks first. **Cancel**
changes nothing.

## Server profiles

The app keeps a list of **server profiles**, exactly one active at a time
([ADR 0028](adrs/0028-local-only-android-mode-and-server-profiles.md)
Decision 1). A profile is a named server: a **label** you choose and its URL.
Each profile's sign-in credential is stored separately, so switching between
servers — a home instance and a work instance, or re-pointing after a domain
move — does not sign you out of the other.

Manage them under **Settings → Account → Servers**:

- **Add server** — a label and a URL, then sign in for that server. A new
  profile has no saved session, so the app lands on the sign-in screen for it.
- **Switch** — tap a profile. This is a full switch: the offline mirror is a
  per-profile cache and is wiped, so one server's cached data never appears
  under another. If there are [unsent items](#writing-while-offline), calls or
  texts that have not synced, or possible losses, the app names the counts and
  asks before deleting them. This includes items kept after a session expired.
- **Rename** — change a profile's label.
- **Remove** — revoke the profile's saved sign-in and forget it on this device.

An upgrade preserves your existing server and sign-in: the first launch after
updating migrates them into a single Remote profile, with no re-login.

## Local (on-device) profiles

A **local profile** runs the real Mycorrhizal backend *inside the app* — no
server at all ([ADR 0028](adrs/0028-local-only-android-mode-and-server-profiles.md)
Decision 2). The app starts the embedded server lazily on the first request,
stores its data under its own app-private directory (`filesDir/local-server/`),
and talks to it over a private Unix socket. The CRM data product is the same
code the server runs, so a local profile has the same dashboard, cadence,
duplicates and exports a remote one does.

A local profile is **storage only** (ADR 0028 Decision 2, amended 2026-09-29):
it has no network or multi-user surface. Immich, Paperless, Seafile, Nextcloud, GeoPulse,
calendar and contact subscriptions, the Monica import and live Meerkat fetch,
notification channels, admin/user management, webhooks, API tokens, private Atom feeds and DAV are
not available on-device, and their Settings entries are hidden. Reminders are
not pushed to external channels. File-based imports and exports work as usual.

On a server profile, **Import from Monica** (Import screen, next to Import from
Meerkat) connects to a Monica account with its address and an API token, fetches
the data on the server, then walks the same review as the web wizard: per-row
add, skip or merge, a count of items that cannot be imported exactly, and an
itemized result report that can be shared as a CSV. The token is typed into a
password field, sent once and dropped from app state as soon as the server holds
it; the server keeps it in memory for that import only. The server makes the
outbound request to Monica, so a private Monica address is refused when the
server blocks them.

Constraints:

- **arm64-v8a devices only.** The embedded server is built for, and shipped on,
  arm64-v8a alone; on any other ABI the sign-in picker's "This device only" row is
  hidden. (The pure-Go SQLite stack's x86_64 syscalls are blocked by Android's
  seccomp filter, and `GOOS=android` links internally only for arm64.)
- **The local store is the only copy.** It is not backed by any server and is
  *not* included in Android's cloud backup (`allowBackup=false`). Removing the
  app, or **Settings → Account → Servers → (local) → Delete local data**, permanently
  deletes it — hence the typed confirmation.
- **Backup and attach are user-initiated.** "Export account bundle to file"
  writes a JSON backup through the system file picker, after a confirmation that
  the file is unencrypted and includes private and secret items. File attachments are not
  in it, and stay only on the device. A local
  profile can later be *attached* to a remote server by importing that bundle
  (one-time move, never a live two-way sync). See ADR 0028 Decisions 3 and 5.

### Moving a local profile to a server

**Settings → Account → Servers**, on the active local profile, offers **Move this data to
a server** (ADR 0028 Decision 3, one-time — never a live sync). File attachments
are not moved. They stay only on the device, and deleting the archive removes them
for good. The wizard:

1. asks you to add or pick a *Remote* server and sign in to it (2FA supported) —
   without switching to it, so the local profile stays active and writable;
2. saves the calls and texts still waiting on the phone to the on-device data,
   then pauses syncing until you finish or leave the wizard, or switch servers. If some cannot be
   saved, it says how many; choose **Try again** or **Continue without them**;
3. exports the account bundle from the on-device server, **in memory** (nothing
   is written to disk);
4. uploads it to the remote's `mycorrhizal` import source under an
   `Idempotency-Key`;
5. shows the remote's preview with per-contact add / merge / skip — the same
   review screen the VCF import uses — plus how many attachments, profile photos
   and images are not moved, and a list of anything that can't be carried over
   exactly;
6. on confirm, applies it (and drops the remote's finished import session, which
   would otherwise count against its per-user cap), then **switches to the remote
   profile**;
7. marks the local profile a **read-only archive**: still browsable, every write
   is refused before it leaves the app (with a "read-only archive" message), and
   a persistent **Delete archived local data** action stays on its row. Its
   confirmation says what exists only on the device. Nothing is deleted
   automatically.

Calls and texts captured during the move are not moved. Before switching, the app
says how many are waiting and asks whether to discard them. If you leave the
wizard instead, they are saved to the on-device data at the next sync.

**Running the import again** adds new items and missing images to contacts that
already arrived. It does not change those contacts. It does not add new members
to a circle, household or tag that already arrived.

**Size limit.** The bundle is one JSON document held in memory, and the import
accepts at most **64 MiB**. The export enforces the same limit: if the account
is too large (typically many contacts with photos), the **Export** step (and
"Export account bundle to file") fails immediately with a message giving the
bundle's size and the limit — before anything is uploaded — and the local
profile is untouched. Remove contacts or photos you no longer need, or use the
CSV/vCard export instead. The server also reports the limit in an
`X-Mycorrhizal-Bundle-Max-Bytes` response header on every successful export.
Streamed/chunked bundles are out of scope.

Backing out, an error, or the app being killed at any step *before* the switch
leaves the local profile active and writable; re-running is safe because the
server's import ledger keys on the bundle's stable IDs, so contacts already
moved are not created twice. Nothing ever flows from the remote back to the
local profile.

The profile's own "Me" contact is merged into the "Me" contact the destination
already has (restoring a backup into a fresh local profile, or attaching to a
server that has its own Me) rather than creating a second "Me"; the bundle
records which contact is Me (`self_contact_uid`), and a bundle without it
imports every contact as new.

The entry point ("This device only", in the sign-in screen's server picker, and
"Use on this device only" in **Settings → Account → Servers**, below the profile
list so it stays reachable however many profiles exist) is offered in every
distribution variant. A local profile holds the only copy of its data, so the
app pairs it with the user-initiated account-bundle backup described above.

## Deep links

Mycorrhizal can be opened from another app — a launcher shortcut, an automation tool, a notes app — or
from a notification, through a `mycorrhizal://` link. A link can only **navigate**: it never changes
your data, and it carries an opaque id, never a name, number, note, or token (ADR 0029, issue #384).
The worst a forged link can do is show you a screen of your own data you could have opened yourself.

**A link opens nothing until you unlock the app.** It is held until sign-in, the server-compatibility
check, and the app lock ([ADR 0014](adrs/0014-local-app-lock-and-biometric-resume.md)) have all
completed. It is then dropped — not opened later, in a different account — if you sign out, switch
[server profiles](#server-profiles) (including an active-profile switch), or the link has already
waited more than 10 minutes. Deep-link URIs are never logged.

The complete set of routes (ADR 0029 §2):

| Route | Link | Opens |
|---|---|---|
| Home / dashboard | `mycorrhizal://home` | the dashboard |
| Contact | `mycorrhizal://contacts/{id}` | that contact's page |
| Contact activity timeline | `mycorrhizal://contacts/{id}/activities` | that contact's activity timeline |
| Search | `mycorrhizal://search?q={query}` | the contact list, with `{query}` filled into search |
| Circle | `mycorrhizal://circles/{id}` | that circle |
| Tag | `mycorrhizal://tags/{id}` | that tag |
| Household | `mycorrhizal://households/{id}` | that household |

A link always opens the screen it names with the argument it carries: a search link filters the
contact list even if Contacts is already open, and a contact link opens that contact, never the
one you looked at before.

Anything else — an unknown route, a malformed or out-of-range id, an extra path segment — opens
nothing: the app shows whatever it would have shown without the link. The same routes also work as
paths on your own server (`/contacts/{id}`, `/search?q=…`, …), which is the form a Web Push
notification taps into; where the web has no matching screen it opens the route's nearest parent (a
tag opens `/circles?tab=tags`, a circle opens `/circles`).

## Log activities from location history (GeoPulse)

With a [GeoPulse connection](settings.html#geopulse) configured (**Settings → Integrations → GeoPulse**: server URL and a
write-only API token, **Test connection**, **Disconnect**; the token must be re-entered on first connect and
whenever the server's origin changes), the **Activities** screen's top bar has **Log from location history**.
Pick a date and **Look up**: each recorded stay shows its place, local start time, duration, city/country, the
file names of photos found nearby (or a "could not be checked" note), or **Already logged**. The result count is
announced to screen readers, and each stay's **Log activity** control is labelled with its place and time. Tapping
it opens the normal activity form pre-filled with the location, the stay's own local date and its `external_ref`;
you choose the contacts and save (the server dedupes a stay that was already logged). Nothing is stored until you
save. Both entry points are hidden on a local (embedded) profile, which has no outbound integrations.

## Editing the same record from two places

Edits and deletes of contacts, notes, activities, life events and reminders are checked against the
record's **revision**
([ADR 0008](adrs/0008-conditional-write-enforcement.md),
[ADR 0009](adrs/0009-rest-conflict-policy.md)). The app sends the revision the record had when you
opened it as an `If-Match` header; if the web app or another device changed the record in the
meantime, the server refuses the write (`412 PRECONDITION_FAILED`) and **nothing is saved or
deleted**. There is no automatic merge. The app shows a "Changed elsewhere" prompt:

- **Load latest version** — discard your edit and reload the server's copy (for a delete, reload the
  list so the row shows the current record; you can then delete it again).
- **Keep editing** (edit forms) / **Not now** (deletes and the life-event list) — dismiss the prompt.
  On an edit form your typed changes stay on screen so you can copy them out first; saving again
  without loading the latest version is refused again until the revision is refreshed.

These writes are online-only: the app's offline queue (call/SMS capture, replayed as new
activities) only ever *creates* records, so it never sends `If-Match` and cannot collide this way.

## Sharing, organisations and merging

These features need a server at `v1.7.0` or later; against an older server the app hides their entry
points rather than offering actions that would fail (see
[client compatibility](client-compatibility-policy.html)).

- **Standing shares.** **Contact Shares** lists what is shared with you and by you. A recipient
  accepts, declines, leaves or blocks a share; an owner revokes it, and an ended share can be removed
  from the list. Declining, leaving and blocking look the same to the sender. See
  [ADR 0042](adrs/0042-standing-shares.md).
- **Organisations, Places & Pets.** A list and detail screen, a section on each contact for linking
  and unlinking, duplicate suggestions with a **Merge** action, and restore from **Trash**. The
  network graph shows them only if you turn that on. See [ADR 0043](adrs/0043-reusable-entities.md).
- **Merging contacts.** Select several contacts in the list and merge them; the merge screen shows
  the duplicate pair, asks which value wins per conflicting field, and refuses to merge a pair again.
- **Cached screens.** A screen served from the offline copy says **Showing saved data**, and a failed
  load offers **Retry**.

## Offline use

The app is online-first, with a saved copy for reading when the server cannot be reached:

- **Contacts and circles** are kept in an encrypted offline mirror on the phone. When a load fails because there is no connection, the list and a contact's details come from that copy, marked **Showing saved data**, with **Retry** to fetch fresh data. A server error such as "not found" never falls back to the saved copy. The mirror is wiped when you log out or switch server profile.
- **Notes, occasions and gifts** keep a full saved copy in the same encrypted mirror ([ADR 0048](adrs/0048-android-offline-reads-notes-occasions-gifts.md)). Their lists and an event's attendees show **Showing saved data**, the last successful update time and **Retry** when the connection is unavailable; a not-found or permission error never falls back. Searching and date filters also work on the saved notes. Against a server older than `v1.10.0`, the attendees of an event are available offline only after you have opened that event while connected. The last update time is for the list on screen. **Settings > About** shows how many of each are saved and when they were last updated. The mirror keeps the full result set (soft budget: 10,000 notes, 2,000 events, 5,000 gifts) with no silent truncation or eviction.
- **Calls and texts you log** wait in an offline queue and sync as new activities when the server is reachable. They stay queued if your session expires and sync once the same user signs back in to the same server address. If the address has changed (or an older app version kept them without one), the app asks once per sign-in: **Same server, new address** sends them, and **Not the same** keeps them unsent; the card at the top of **Data > Unsent Items** then offers the same answer or **Discard all**. Unsent notes and activities written for another address are covered by the same question, and each can also be copied or discarded there. A different user signing in, or logging out yourself, clears them. An entry the server refuses for good, that fails 20 times, or that may already have been saved and is too old to send again safely stops blocking the queue, and **Settings → Tracking & Notifications** shows how many could not sync or may already be saved.
- **Notes and activities you write** can be saved without a connection (from `v1.10.0`); see [Writing while offline](#writing-while-offline). Edits and deletes of entries that are already saved, entries with photos, and everything else need a connection.

### Writing while offline

A new note, a new activity or a quick capture without photos that cannot reach the server is kept on the phone and sent later. The form closes and says **Saved on this phone. It will be sent when the server can be reached.** (This message can also appear for an entry that was in fact sent a moment later.) The server must be `v1.10.0` or newer: against an older one the save fails and the form stays open. A [local profile](#local-on-device-profiles) saves on the device as it always has.

**An item that is "Waiting to send" exists only on this phone. Uninstalling the app, clearing its data or losing the phone loses it.** It is kept encrypted and is not part of any backup.

The app sends what is waiting when the network returns, when you open the app, after you sign in, and every 15 minutes while there is a network. After server errors it waits longer between attempts, from 15 minutes up to 4 hours. It keeps at most 200 unsent items.

Unsent entries are listed under **Not sent yet** at the top of the contact's page, timeline, notes and activities, and of the Activities and Unassigned Notes screens. Each is in one of three states; tap it to see what you can do:

| State | Meaning | You can |
|---|---|---|
| **Waiting to send** (or **The server keeps failing. Still trying.**) | Not confirmed by the server yet | **Edit** it if it was never sent, **Try again** if it was, or **Discard** it |
| **Not saved**, with the reason | The server refused it, for example because the contact was deleted elsewhere | **Edit**, **Try again** (for some reasons) or **Discard** |
| **May already be saved. Please check.** | It was sent, no answer came, and it is too old to repeat safely. The app looks for a matching entry on the server | **Discard**, or **Send again**, which can create a duplicate |

**Data > Unsent Items** lists everything that is waiting, and **Possible losses**: what left the queue without the server being known to have it. That is entries you discarded, entries an app update could no longer read, and calls and texts that were discarded or removed because too many were waiting. From there you can copy an entry, open the contact, **Save again** (notes, activities, calls and texts that can still be read) or remove it. Typed entries stay until you remove them; at most 500 calls and texts are kept.

**Sign-out and other deletions ask first.** When logging out, switching or removing a server profile, or deleting the account would delete unsent items or possible losses, the app lists what would be lost and the button stays disabled until you tick **I understand that this cannot be undone**; **Send now** is offered when the items can be sent. A session that expires keeps them, and they are sent after the same user signs in again. Changing your password keeps them. If a different user signs in, they are deleted, and their owner is told the number the next time they sign in.

If saving an entry **with photos** fails without an answer, save it again with the same photos. Removing the photos and saving again can create a second copy, because the first may have reached the server.

## Markdown export, birthdays and assistants

With a `v1.9.0` server or later:

- A contact's **Export** menu has **Share as Markdown** and **Save as Markdown**: the same readable document as the web export, without private or secret details (see [Contacts](contacts.html#export-a-contact-as-markdown)).
- The dashboard's upcoming birthdays and the birthday notifications come from the server, so they follow the [birthday filter](settings.html#birthday-reminders-birthday-filter). Change it in **Settings → Tracking & Notifications → Birthday Reminders** (web parity; the row is hidden on a server older than `v1.9.0` and also appears on the on-device server).
- **Settings → Contacts & Fields** can retire, restore, delete permanently and migrate custom fields, as on the web (see [Settings](settings.html#custom-field-names)).
- **Settings → Privacy & Security → Assistant Activity** lists what AI assistants did over MCP (see [Settings](settings.html#assistant-activity)).
- **Settings → Tracking & Notifications** shows notification delivery health and **Re-enable** (see [Notifications](notifications.html#delivery-health)).

## Contact timeline

A contact's page shows the **5 most recent** events of its merged timeline (activities, notes,
reminders, life events, gifts and external activities such as Immich photos). **View all** opens a
full-screen timeline explorer that pages through the contact's timeline with the same type and
recency filters as the web app and a **Load more** button. The explorer needs a connection to the
server (it is not kept in the offline mirror); on a local profile it reads the on-device server.

## Contact map

**Map** in the navigation drawer (or rail) plots every contact address that has coordinates, on the tile style your
server is configured with. Tap a pin to see the contact's name and address and open the contact; the top-bar toggle
switches to a plain list of the same points (the map canvas itself cannot be traversed with TalkBack). If the server
holds more than 5000 plottable addresses the screen shows the first 5000 and a notice saying so.

In a contact's address editor, **Coordinates (latitude, longitude)** takes a pair such as `51.5007, -0.1246`, and
**Find coordinates** looks up the address text in the editor through the geocoder your server operator enabled
(`GEOCODER_PROVIDER`). It works on a new or just-edited address; the result is only stored when you save the contact,
so Discard leaves the server untouched. Each address also has a **Sensitivity** picker (Normal, Private, Secret):
private and secret addresses are withheld from sync, exports and shares and are never sent to the geocoder (Find
coordinates is disabled with a reason, and updates as soon as you change the picker). The lookup is not available in a
[local (on-device) profile](#local-on-device-profiles), where it is disabled and you enter coordinates by hand. Private
and secret addresses still appear on your own map. How sensitivity, geocoding and the operator settings work is in
[Contact map](map.html).

## About and build details

**Settings → About** lists the app's **Version**, **Version code**, **Build type** (build type and distribution
flavor, for example `release / obtainium`, plus any application-id suffix), and, when known, the **Commit** and
**Built** date. **Server version** shows the version (and commit) of the server you are signed in to, with the build date
beneath it when the server reports one; if the server lookup fails it shows a dash and the rest of Settings is
unaffected. **Saved for offline use** shows how many notes, occasions and gifts are saved on this phone and when each
was last updated, with no content. **Copy build details** puts all of this on the clipboard as plain text for a bug
report. Admin accounts also get a **System Status** row here, as on the web (hidden on the on-device server).

## Tablets and landscape phones

The permanent navigation rail starts at the **Medium** width class (600–839dp), as Material 3 recommends, and continues at
Expanded; the two-pane contacts list and detail use the same window. A phone held in landscape is wide but short, so the
rail would not leave vertical room for its items: the permanent rail and two-pane layout therefore still require at least
Medium height, and a landscape phone keeps the modal navigation drawer, which scrolls as one list so every destination
stays reachable.

The rail shows the eight **People** destinations (Dashboard, Contacts, Circles, Tags, Households, Organisations, Places & Pets, Network, Map) and a
**More** item; More opens the full grouped drawer, so Interactions, Data & admin and Settings stay one tap away without
making the rail scroll or truncate its labels. The rail is painted clear of the status bar (its top inset is filled with
the primary bar colour, matching the status icons) and the selected item uses the Material 3 indicator pill.

At Medium and Expanded a **single-pane screen** — everything except the two-pane contacts split — is capped at 840dp and
centred instead of stretching across the window. At Expanded the Dashboard additionally lays its sections out in two
columns.

## Navigation and Settings

The navigation drawer (and, at Medium/Expanded widths, the rail) is built from one destination registry,
`android/app/src/main/kotlin/com/mycorrhizal/crm/NavDestinations.kt` (issues #1758, #1759, #1757):

- **People**: Dashboard, Contacts, Circles, Tags, Households, Organisations, Places & Pets, Network, Map.
  **Interactions**: Activities, Unassigned Notes, Occasions, Contact Shares (one-time and standing).
  **Data & admin**: Data, Import Contacts, Audit Log, Trash. **Settings** is
  pinned below the scrolling list.
- The current destination is the `selected` item (announced by TalkBack); the header shows the signed-in user and
  the server host and opens **Servers**. Every destination opens with the Menu icon, and back from one returns to the
  Dashboard. A drawer label is always the destination's screen title (pinned in every locale by `NavDestinationsTest`).
  At Medium/Expanded the rail renders the People group plus **More** (issue #1776); More is selected while the current
  route lives in one of the groups behind it.
- **Unassigned Notes** lists only notes that have no contact, so it is named for that set; **New note** creates one.
- **Settings** is a short index of groups, each a sub-screen: **Account** (Your contact, session, Servers, Change Password,
  Two-Factor Authentication, Passkeys, Active Sessions, CardDAV/CalDAV password, API Tokens, Delete Account), **Appearance** (language, date format, theme), **Privacy &
  Security** (App lock, Block screenshots), **Contacts & Fields**, **Tracking & Notifications**, **Integrations**,
  **Administration** (admin accounts only), **About**, and **Log out**. **App lock** is one switch: turning it on
  also enrols biometric sign-in on servers that support it, and turning it off revokes that enrolment on the
  server first (if the revoke fails, for example offline, the lock stays on). A biometric sign-in set up from the
  post-login prompt while the lock is off has its own **Turn off biometric sign-in** button there.
- **Signed in with an API token**, the server refuses everything that manages credentials, so the app leaves it out:
  Change Password, Two-Factor Authentication, Passkeys, Active Sessions, the CardDAV/CalDAV password switch, API
  Tokens, Delete Account, Enrolled Devices, biometric sign-in (App lock still works) and Feeds. Sign in with your
  password or another interactive method to manage them.
- **Settings → Contacts & Fields** lists **Link Types** (the server's synced link types: add, edit, reorder and
  delete them, as on the web) above **Device Link Actions** (phone-only actions that do not sync). Adding and editing
  are full-screen forms; while typing, the link template shows the link an example handle would give. A template
  that is not allowed, or newly lacks `{value}`, cannot be saved, and a row whose template cannot link is marked
  **Won't link**.
- **Settings → Account** has an **Allow account password for CardDAV/CalDAV** switch on servers from `v1.5.1`
  (web parity). With an authenticator app or a passkey enrolled it stays off and disabled with a notice to create
  an app password; API-token sign-ins and the on-device server do not show it.
- **Settings → Account → API Tokens** lists what each token grants. A CardDAV/CalDAV-only token can be set to
  **Never expires** (servers from `v1.5.1`). A new or rotated token is shown once, with the username and the CardDAV
  and CalDAV addresses when it grants them; only **Done, I saved it** closes it, and copying the token hides it from
  the clipboard preview.
- **Settings → Account → Active Sessions** lists the account's signed-in sessions with a short device description,
  IP address, last-active and expiry times. Each session can be revoked after confirmation, or all other devices
  logged out at once; signing out this device follows the same path as Settings → Log out. A server from `v1.10.0`
  also turns off a revoked session's biometric sign-in when it knows which one the device holds. After a password,
  two-factor, passkey or SSO sign-in the app tells the server this in the background; if that does not get through
  (offline, or a server older than `v1.10.0`), the revoke dialog says biometric sign-in may still work, and you can
  also revoke the device under **Settings → Privacy & Security → Enrolled Devices**. The app does not send a stored
  sign-in to a server other than the one it was set up on. Revoking an older session of this same device keeps its
  biometric sign-in. **Log out all other devices** turns off biometric sign-in
  on them (and on this one too, if the server never learned which sign-in this session belongs to), and revoking an enrolled device signs it out (both from `v1.10.0`; the dialogs say so only then).
  API-token sign-ins and the on-device server do not show the Active Sessions row.
- **Settings → Account → Delete Account** permanently deletes the signed-in account and all its data on a remote
  server (ADR 0020). It re-proves the current password and, when two-factor authentication is enabled, a live code;
  an account with two-factor asks for a fresh code after the sole-admin promotion step because the server consumed
  the first one. The only admin on a server with other accounts must choose someone to promote first. Success
  clears the local session and stored biometric sign-in grant like Settings → Log out. API-token sign-ins (which
  the server refuses) and the on-device server do not show the row (local profiles are removed under Servers). Switching to another server profile closes an open confirmation.
- **Settings → Account → Your contact** shows the contact marked as you (the one with the **You** badge on its
  contact page) and opens that contact when tapped; **Clear** removes the mark. With nothing marked it shows
  **Not set** and points to the contact page's **This is me** action, which stays the place to choose a contact.
  The row appears on every server, including the on-device server, but **Clear** needs a server from
  `v1.10.0` (or the on-device server): older servers mark a new contact again after a clear.
- **Settings → Tracking & Notifications → Birthday Reminders** chooses whether birthdays come from all contacts,
  only selected circles, or all contacts except selected circles (web parity). Saving an `only` or `except` filter
  needs at least one circle; a saved circle that has since been deleted is dropped when the screen opens. The row
  appears on servers from `v1.9.0` and on the on-device server.
- **Settings → Integrations → CardDAV sync scope** chooses which contacts the single CardDAV address book serves
  (web parity, ADR 0041): all contacts, only selected circles, or all contacts except selected circles, with a
  default circle for phone-created contacts in `only` mode. Saving a narrower scope asks first and says how many
  contacts devices will delete on their next sync; **Cancel** sends nothing. The row appears on servers from
  `v1.6.0` that advertise CardDAV, and is hidden on the on-device server.
- **Settings → Integrations → Calendar Sync** manages CalDAV calendars and its **Contact sync** section manages
  CardDAV address books (web parity): add, edit, **Sync now** (showing created, updated, archived and unchanged
  counts), and delete after confirmation. A new subscription starts its first sync immediately. Passwords are
  write-only — the row says **Password set**, leaving the field empty keeps the stored password, **Clear password**
  removes it (clearing the username also clears it), and a new password and **Clear password** are never sent
  together. If the server does not answer a sync, the section says it may still be running; if it does not answer an
  add, edit or delete, the list is re-read before anything is sent again. The screen is hidden on the on-device
  server.
- **Settings → Integrations → Feeds** lists private Atom feeds and creates an aggregate feed on a full-screen form (name and
  **Headlines** or **Full** detail, with the Full warning and the reader-copy notice). Create and rotate return
  a one-time feed URL shown once in a dialog whose Back and outside tap do nothing; **Copy** marks the clipboard
  entry sensitive and **Share** sends only the URL, and the URL is never logged or kept in saved state. A create or
  rotate is sent once; if no answer arrives, or the app is closed before the URL was saved, the screen names the feed
  that may need a new one, and it cannot be left while an answer is pending. Nothing can be created until the list
  has loaded. Rotate, Revoke and Revoke all each ask first, and revoking a feed already gone counts as done; contact feeds created
  on the web are listed and can be rotated or revoked. The row appears on servers from `v1.3.0` and is hidden on
  the on-device server.
- **Settings → Administration → System Status** (admin accounts only) shows the instance's operational
  snapshot: overall status, the health checks (including data integrity, background jobs and integrations),
  version and uptime, database and migrations, storage sizes, growth and thresholds, configuration validation
  and enabled features, and the opt-in update check. Pulling or **Refresh** keeps the last snapshot visible
  while a refresh runs, a failure keeps the values and offers **Retry**, and missing optional values are left
  out rather than shown as zero. The row is hidden on the on-device server.

## Design system

The conventions every Android screen follows (issue #1760). They apply to all six locales (`en`, `de`, `es`,
`fr`, `it`, `nl`); a new screen that breaks one is a bug, and the rules marked "enforced" are pinned by a test. The web
app is held to the same written rules ([UX audit](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1717);
its empty states are tracked in issue #1779).

- **Sentence case** for every section heading, label, button and menu item: capitalise the first word and proper
  nouns only ("Overdue relationships", "Revoke all"), never "Overdue Relationships". Fixed spellings such as
  "PO Box" keep their capitals.
- **Title Case for screen titles**, and for the drawer entries and settings rows that name a screen, in English
  only: "Circle & Tag Triage", "Shared with Me", "User Management". Short words (a, and, by, from, of, or, to, with)
  stay lower case. A button keeps sentence case even when its words match a title, so it has its own string
  (`contact_skills_add` for the button, `contact_skills_add_screen_title` for the screen).
- **Other languages** use sentence case for titles as well; German keeps every noun capitalised because the language
  requires it. All of these rules are enforced for `en`, `es`, `fr`, `it` and `nl` by `SentenceCaseStringsTest`
  (`android/core/ui/src/test/kotlin/com/mycorrhizal/crm/ui/SentenceCaseStringsTest.kt`) and, on the web, by
  `frontend/src/i18n/sentenceCase.test.ts`. A new screen title is added to the test's title list, and a proper noun
  the test does not know (a new integration name) to its `properNouns` set, with the change that introduces it.
  Approved exception: the English dialog title `settings_api_tokens_create_title` is "Create API Token" (issue #2166).
- **Empty states** use the one shared `EmptyState` composable in `core/ui` (`StateComponents.kt`): an optional
  icon, a **title** of the form `No <things> yet` with no trailing period, at most one sentence of **body**
  saying what the list is for, and, wherever the screen can create the thing, the **primary create action** as a
  button (`actionLabel` + `onAction`). A filtered "no results" state and a fatal error show the title alone: a
  create button would not fix them. Do not hand-roll an empty `Text`.
- **One add affordance per list.** A screen's primary create action is the **floating action button** (`BrandFab`);
  its empty state repeats the same action. Do not also put a top-bar `+` or an inline "Add" button beside it. A
  create action that only makes sense in the empty state (a contact has at most one cadence policy) still uses the
  FAB. An in-flight upload or save is shown on the FAB itself.
- **Row actions.** A list row's secondary actions (rename, delete, …) go behind one overflow menu
  (`RowOverflowMenu`, a `⋮` button) rather than a pair of icon buttons per row. Its TalkBack label names the row
  ("More actions for Family") so no two rows announce the same thing. A row with exactly one secondary action may
  show it inline. Swipe-to-act is allowed only with an undo.
- **Disabled controls say what enables them.** A button that is disabled until some input is present shows a short
  helper line under it, and the same sentence as its TalkBack state description: "Enter a server URL to use SSO",
  "Enter your new password and confirm it to continue". A dialog's confirm button that waits for a required text
  field is the one standard exception: the field itself is already marked required.

- **Dialog or full-screen form (issue #1773).** **Any picker, including a fixed-list dropdown
  (`LabelledDropdown`), means a full-screen form.** A create/edit form that has a picker, a contact search, more
  than about four typed (text) fields, or a body that scrolls is a full-screen form built on `FormScaffold`
  (`EntityFormScreen` for the timeline entities) with the pinned Save/Create button: note, activity, reminder,
  gift, life event, preference, relationship and mark discussed. There is no recorded exception: the
  preference form (category, level and sensitivity dropdowns) and the relationship form (contact search plus
  type and sensitivity dropdowns) were dialogs before the maintainer's 2026-10-20 decision and are full screen
  now. An `AlertDialog` is only for a **short, picker-free** interaction: a confirmation (delete, discard,
  reject) or a form of a few typed fields that fits without scrolling at the default font size and has no
  picker (the conversation agenda item: content and a reference URL). Dialogs on other screens that predate this
  rule and still carry a picker are converted as those screens are next touched, not by exception.
  - A full-screen entity form keeps the list underneath where it was (the list's scroll state is hoisted above
    the form/list switch), and the open form and its typed input survive rotation and process death
    (`rememberSaveable`, or the ViewModel's `SavedStateHandle` for mark discussed). System back and the top-bar
    arrow leave the form and discard what was typed, the same as Cancel did in the dialogs; the "Discard
    changes?" guard is #1751's, and `EntityFormScreen` is the one place it plugs into for the timeline
    entities.
- **Pickers are labelled dropdowns.** A choice among a fixed list is a `LabelledDropdown` (`core/ui`): a read-only
  outlined field with a visible label and a trailing arrow, never a bare button showing only the current value.
  TalkBack hears "<label>, <value>, drop-down list". Quick-fill values for a text field (the preference "Kind")
  are a labelled row of `SuggestionChip`s under a "Suggestions" caption, not text buttons.

## Passkeys

The app can use a passkey as your second sign-in step and lets you add, list and remove passkeys
(**Settings → Account → Passkeys**), through the platform's Credential Manager. Your passkey's private key
stays in the Android credential provider (for example Google Password Manager), never in the app.
The design and its limits are recorded in [ADR 0034](adrs/0034-android-passkeys.md).

Passkeys appear in the app only when **all** of these hold:

- you are signed in to a **remote server** (the on-device local profile has no domain, so never);
- that server's operator has turned on native Android passkeys — the server then reports the
  `webauthn_android` capability on `/health` (see `WEBAUTHN_ANDROID_ENABLED` in the
  [configuration reference](configuration-reference.html)); this only works on a publicly reachable
  HTTPS instance whose domain Google can fetch `/.well-known/assetlinks.json` from;
- the device can run Credential Manager: Android 14 or newer, or — on Android 8–13 — the
  Play Store and GitHub (Obtainium) builds, which bundle the Google Password Manager provider. The
  F-Droid build has no Google Play services dependency, so below Android 14 it has no passkeys.

When any of these is missing your account is never a dead end. Sign-in falls back to your
authenticator-app code or a recovery code, and a passkey-only account is told to use a recovery
code and why: "this server isn't set up for passkeys on Android", "this device has no passkey
provider", or "passkeys aren't available on this app for this server". Cancelling the system
passkey prompt is silent. Adding a passkey needs your account password and, once the account has a
second factor, a live second-factor proof as well. Removing a passkey needs a live second-factor proof — an authenticator or
recovery code, or an assertion from a *different* passkey (offered only when you have another).
Accounts that sign in through an identity provider (OIDC) cannot add passkeys, same as the web app.
When your first passkey is your account's first second factor, the app shows your recovery codes once.
Regenerating recovery codes (Settings > Two-Factor Authentication) works with a code or, when a passkey
can answer on this device, **Verify with a passkey instead** — so a passkey-only account can rotate its set.

## TLS

The app trusts only system certificate authorities — there is no "import a self-signed certificate"
path. A self-hosted server must present a certificate that chains to an OS-trusted CA (for example a
Let's Encrypt certificate), or the app will refuse the connection. See
[client/server compatibility](client-compatibility-policy.html) and the Android network-security
posture in [MASVS-L1](security/masvs-l1.md).

## Verifying a build

An APK downloaded from the GitHub Releases page can be checked against its build provenance and
signature — see [Verifying release artifacts](security/release-verification.md). F-Droid and Google
Play verify the artifacts they distribute themselves; the [release verification page](security/release-verification.md#android-distribution-channels-and-signing-keys)
also records which key signs each channel.
