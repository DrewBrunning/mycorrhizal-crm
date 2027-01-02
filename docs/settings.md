---
title: User Settings
parent: Using Mycorrhizal
nav_order: 6
---

# User Settings

Settings on the web and on Android are grouped the same way: **Account**, **Appearance**, **Privacy & security**, **Contacts & fields**, **Tracking & notifications**, **Integrations**, **Administration** (administrators only) and **About**. On the web, Sharing, Organisations, places & pets, the Audit log and Data are sidebar entries of their own rather than Settings pages.

## Language

The interface is available in **English**, **Deutsch** (German), **Italiano** (Italian), **Español** (Spanish), **Français** (French) and **Nederlands** (Dutch). The language change takes effect immediately.

Your language preference is also used by the backend for notifications — reminder emails, and the messages sent to ntfy, Gotify and browser push. Backend messages (especially errors) always stay in English.


## Date format

Choose how dates are written: European (DD.MM.YYYY or DD-MM-YYYY), US (MM/DD/YYYY), ISO (YYYY-MM-DD), Canadian (DD/MM/YYYY), or with the month spelled out (for example "Oct 22, 2026" or "22 October, 2026"). This affects all date displays, including the date half of timestamps such as the audit log, and the expected input format when entering dates like birthdays.


## Time format

Choose whether times of day are shown in **12-hour** (3:30 PM) or **24-hour** (15:30) form. **Automatic** follows the usual style for your language in the browser; on Android it follows the device's 12/24-hour setting. The choice is saved to your account, so it follows you to other browsers and the Android app.


## Appearance

Choose between **Use system default**, **Light mode** and **Dark mode**. System default follows your device's light/dark setting. On the web, this setting is stored locally in your browser and is not synced across devices.

## Color theme

Under **Appearance**, below the light/dark **Theme** choice, the **Color theme** picker changes the palette: everyday themes plus accessibility themes such as Gentian (high contrast) and ones for different kinds of colour vision. Each theme shows a one-line description of how it looks or who it is for.

Mode (light, dark or system default) and colour theme are separate choices that work together. On the web, both are stored locally in your browser and are not synced across devices. On Android, your colour choice is stored on that device in the app's own storage, is not sent to the server and is not synced to other devices. Until you choose one, Android may use Gentian automatically when the system contrast is high (see [Accessibility](accessibility.html)).

What each colour theme is for, and which system settings the app follows: [Accessibility](accessibility.html).

## Custom Field Names

Define custom fields that appear on all your contacts for tracking information that doesn't fit into the standard contact fields. You can change the order of the custom fields, though they will always be displayed after the standard fields.

### Retire, restore and delete permanently

A custom field is never deleted in one step, so a slip cannot erase its values.

- **Retire** hides the field from forms, contact cards, search and exports, including vCard, JSContact, CardDAV, shares and contact CSV. Its values are kept. The field moves to the **Retired fields** list.
- **Restore** (in **Retired fields**) brings the field back with all its values.
- **Delete permanently** (only for a retired field) erases the field and every value stored in it, on all records. It cannot be undone. Export your account data first if you might need the values. To confirm, type the field's **key** (shown in the dialog).

The Android app has the same Retire, Retired fields and Delete permanently actions under **Settings → Contacts & Fields**.

### Changing a field's type: migrate to a new field

A field's type and rules cannot change in place when that would break values already saved. Examples are changing the type, switching between single and multiple values, or narrowing its allowed values. Such an edit is refused, and the refusal offers **Migrate to a new field**:

1. Define the new field that the values will move into. Nothing changes yet.
2. **Review migration** shows a preview: how many values would be migrated and how many dropped, why each dropped value does not fit (for example, not valid for the new type), and example record IDs. It never shows the values themselves. You can add an optional **value mapping** to turn an old value into a different new one. If you change the mapping, choose **Update preview** before applying.
3. Tick the confirmation and choose **Migrate values**. The new field is created and the values are copied in one step. If anything fails, nothing is changed. The old field and its values are left as they were, so dropped values are not lost. The migration is recorded in the audit log.
4. You are then offered **Retire old field** or **Keep old field**.

The Android app offers the same **Migrate to a new field** flow from a refused edit.

Give related fields the same optional **Group** (for example "Travel profile") and the contact page shows them together under that heading; on Android each group is its own drill-down. A group is only a shared label: renaming or clearing it moves no data, and fields with no group appear under "Custom fields".


## Contact fields and Hide empty fields

**Contact fields** (web) chooses which extended fields the contact form and contact page offer by default. **Hide empty fields** is an account-wide switch beside it: on a contact's page, fields that have no value yet are not shown, and an **Add a field** menu lists them so you can still fill one in.

Both can be overridden for a single contact with **Customize fields** on that contact's page. For each field you pick **Default**, **Show** or **Hide**, and you can force empty fields hidden or shown on that contact. The most specific choice wins: this contact's override, then your account setting, then the built-in default set. **Reset to default** removes the contact's overrides.

These are display preferences only. They never change a contact's data, are not part of the contact card, and are not synced over CardDAV/CalDAV, shared, exported as vCard or JSContact, or served to MCP clients; they do not hide anything from access (sensitivity is enforced separately). They are kept with the contact in your account export (the account bundle) and move to the trash with the contact, so restoring it brings them back.


## Relationship goals on a contact

These live on each contact's page rather than in Settings, next to the relationship health badge.

- **Target closeness** says how close you want to be: Immediate, Close, Casual or Distant. The badge then shows how you are doing against it ("Target: close · drifting"). If the contact has no cadence yet, you are offered one at the target's usual interval; you can decline and keep just the target. A contact who falls behind their target appears in the dashboard's reach-out suggestions, once per gap.
- **Ambient contact** ("I see them all the time") marks someone you are in regular contact with without logging it. Their health score counts as fully up to date and they are never overdue. People who live with you (current members of a household with your own contact) count as ambient automatically. Choosing **This is me** on a contact marks it ambient too, since tracking contact with yourself makes no sense; **This isn't me** switches ambient off again only if choosing "This is me" was what switched it on (an ambient flag you set yourself, before or after, is left alone).
- **Skills & interests, work and anniversaries** have their own sections on the contact page (drill-downs on Android) instead of fields in the edit form. Hobbies now live only under Skills & interests, which is what syncs over CardDAV. Activities a person dislikes have their own **Dislikes** section under Preferences.


## Notifications

Choose how reminders reach you — email, [ntfy](https://ntfy.sh), [Gotify](https://gotify.net), or browser push — and register the browsers that should receive push notifications. Each channel has a test button that reports the actual failure reason rather than failing quietly.

See [Notifications](notifications.html) for what each channel needs, how they differ, and what to check when one stops arriving.


## Birthday reminders (birthday filter)

**Settings → Tracking & Notifications → Birthday reminders** chooses whose birthdays are listed and reminded:

- **All contacts** (the default);
- **Only selected circles**: pick the **Included circles**;
- **All contacts except selected circles**: pick the **Excluded circles**, for example to leave out a large work circle.

Choose **Save birthday filter**. The filter applies to the dashboard's **Upcoming birthdays**, the daily reminder email and the `birthday.occurred` webhook. It also applies to the Android app's dashboard and birthday notifications, which come from the server; on servers from `v1.9.0` (and on the on-device server) change it in **Settings → Tracking & Notifications → Birthday reminders**. Contacts that are left out keep their birthday and age on their card; they are only not listed or reminded about.

## CardDAV sync scope

**Settings → Integrations → CardDAV sync scope** chooses which contacts the single CardDAV address book serves:

- **All contacts** (the default);
- **Only selected circles**: pick the **Included circles** and a **Default circle for contacts created on a phone**, which is required in this mode;
- **All contacts except selected circles**: pick the **Excluded circles** and, optionally, a default circle.

The screen previews how many contacts will sync. Saving a narrower scope asks first with the number of contacts that will be removed from devices on their next sync; **Continue** saves and **Cancel** sends nothing. The address book keeps one URL, and contacts removed from it are deleted on each device by its own sync; Mycorrhizal keeps every record. Narrowing does not affect the web app, REST API or Android app's own contact list. The row appears on servers from `v1.6.0` that advertise CardDAV, and is hidden on the on-device server.

## Contact subscriptions

**Settings → Integrations → Contact sync** (on Android, the **Contact sync** section of **Settings → Integrations → Calendar Sync**) adds and manages remote CardDAV address books: name, direct collection URL, optional username and password, and whether future automatic syncs include the address book. A new subscription starts its first sync immediately, and **Sync now** reports how many contacts were created, updated, archived and unchanged.

The stored password is write-only. The row says **Password set** when one is stored; leaving the password field empty keeps it, **Clear password** removes it, and clearing the username on a protected address book also clears it. A new password is never sent together with **Clear password**, and moving the address book to a different server asks for the password again. Deleting a subscription keeps contacts already imported. On the on-device server the row is hidden because outbound integrations are unavailable.

## API tokens

**Settings → Account → App passwords & API tokens** creates tokens for apps, scripts and AI assistants. When you create one, pick its **Access**:

| Access | What the token can do |
|---|---|
| **Full access (legacy)** | Everything a token can do: CardDAV, CalDAV, the REST API, and MCP with write tools. |
| **Contacts sync (CardDAV)**, **Calendar (CalDAV)**, **Contacts + calendar** | Only the sync protocols named. |
| **API / automation** | Read and write the REST API; no CardDAV, CalDAV or MCP. |
| **MCP / AI assistant** | The read-only MCP tools only. An assistant with this token can look things up but cannot change anything. |

To let an assistant create and update contacts, notes and activities, it needs a token with both the MCP and API-write access, which today means **Full access (legacy)**. See [MCP Server](mcp.html#write-tools-contacts-notes-activities) for what the write tools can and cannot do. Credential and identity management always need a signed-in session, whatever the token.

A token's value is shown once, when it is created or rotated. **Revoke** stops it working at once.

## Assistant activity

**Settings → Privacy & Security → Assistant activity** (web and Android) lists what AI assistants connected through [MCP](mcp.html) did with your account, newest first. That includes reads, writes, refusals and errors. Filter by tool, result and date, and open **Details** for one call.

Only masked summaries are kept: ids, counts, limits, dates, the search text and the names of the fields a write changed. Values, note and activity text, and private or secret details are never stored. A note says when a summary was truncated. History is kept for a retention window the server operator sets (90 days by default). It is deleted with your account and is not part of the account bundle.

## Sign in a device

Some apps and command-line tools sign in with a short code instead of your password. They use the standard OAuth device flow, [RFC 8628](https://www.rfc-editor.org/rfc/rfc8628). The app shows a code and asks you to visit `/device` on your Mycorrhizal web address (for example `https://crm.example.com/device`).

1. Open `/device` in a browser and sign in if asked. If the app gave you a link with the code already in it, the code is filled in for you; otherwise enter the code and choose **Continue**.
2. Check that the code on the screen matches the one on the device, and read which app is asking and what **access** it will get.
3. Enter your **Current password** (and your **Authenticator code** if 2FA is on), then choose **Approve**. Accounts that sign in only through single sign-on leave the password empty. **Deny** refuses the request.

Only approve a device you are holding and that you just started signing in on. A code is valid for 10 minutes and works once. The app receives a revocable API token with the access it asked for. It appears under **Settings → Account → App passwords & API tokens**, where **Revoke** signs the app out. Operators: see [Deployment](deployment.html#device-sign-in-discovery-https-only) for the discovery endpoint.

## GeoPulse connection

<a id="geopulse"></a>

**Settings → Integrations → GeoPulse** connects a self-hosted [GeoPulse](https://github.com/tess1o/geopulse) instance so you
can turn a day of location history into activity suggestions
([ADR 0033](adrs/0033-geopulse-location-correlation.md)). It is optional and does nothing until configured.

1. In GeoPulse, create an API token (**Profile → Security**).
2. In **Settings → Integrations → GeoPulse**, enter the **Base URL** of your GeoPulse server (an `http://` or `https://` URL,
   for example `http://geopulse:8080`) and paste the **API token**, then **Save connection**. The token is stored
   encrypted and never shown again; leave the field empty on later saves to keep the stored one.
3. **Test connection** (shown once a token is stored) checks that the server is reachable and the token is
   accepted. **Remove connection** deletes the stored URL and token; activities you already logged are kept.

To use it, open **Activities** and choose **Log from location history**. Pick a date and **Look up**. The dialog
lists the places GeoPulse recorded as stays that day (time, duration, city) and, for each, the file names of any
photos GeoPulse found nearby. Choose **Log activity** on a stay you want to record: it opens the normal
new-activity dialog pre-filled with the place and date, you choose who you were with, and save.

- **Nothing is stored until you confirm.** The list is a live lookup for one date; there is no background sync.
- **You choose the contacts.** Nothing is inferred from location.
- **Photos are display-only.** They are shown as file names and never copied into the activity.
- **No duplicates.** A stay you already logged is marked "Already logged".
- **If the lookup fails** (server down, token revoked) the dialog shows the error with a link to Settings, and you
  can still log the activity by hand. If only the photo check fails, the stays are still listed, marked
  "Photos could not be checked."
- **Operators:** set `GEOPULSE_BLOCK_PRIVATE_URLS=true` on any instance reachable from the internet, so a user cannot
  point the connection at a loopback or LAN address (see [Deployment](deployment.html#production-environment)).
  Ownership and failure behaviour are in [Integrations](integration-ownership.html#geopulse).
- The Android app has the same flow (Settings → GeoPulse, and **Log from location history** on the Activities screen); see [Android app](android-app.html#log-activities-from-location-history-geopulse). Both are hidden on a local (embedded) profile.


## Two-factor authentication

**Settings → Account → Two-factor authentication** adds a second step to signing in with your password. The
second step is either a 6-digit code from an authenticator app (TOTP) or a [passkey](#passkeys) —
whichever you have enrolled, and either one is enough. CardDAV sync and API tokens are not affected.

### Turning on an authenticator app

1. Choose **Enable two-factor authentication**.
2. Scan the QR code with your authenticator app (or type the manual setup key), then enter the
   6-digit code it shows and choose **Enable and continue**.
3. Save your **recovery codes** (below).

Enabling your first second factor signs out every other session and device you have. Your current
browser stays signed in.

### Recovery codes

When your account gets its first second factor, the app shows **10 recovery codes** once. Each code
works a single time and takes the place of the second step — use one if you lose your authenticator
app or device. They are not shown again, so copy them (**Copy all codes**) and store them somewhere
safe, such as a password manager.

To replace them, choose **Regenerate recovery codes** (offered whenever any second factor is set
up, including a passkey-only account) and confirm with a current authenticator code, an unused
recovery code, or — if you have a passkey — **Verify with a passkey instead**. The old set stops
working immediately and the new set is shown once. Adding a passkey to an account that already has
recovery codes keeps the existing set; it does not mint new ones.

Every proof asked for while you are signed in (regenerating, removing a factor, adding another,
deleting your account) shares one attempt limit: after 5 wrong codes or passkeys in a row those
actions are refused for a while, even with the right code, with "Too many failed verification
attempts". It never blocks signing in.

### Turning it off

**Disable** asks for a current code and signs out every other session. If you still have a passkey
enrolled, the recovery codes and the passkeys stay; if not, the recovery codes are deleted too.

### If you lose every factor

A user with no working authenticator, passkey or recovery code cannot sign in on their own. An
instance admin can clear the account's second factors from **User Management** using the
**Reset 2FA** action: it disables the authenticator app, removes every registered passkey, deletes
the recovery codes and ends the user's sessions. The user can then sign in with just their password
and enroll again. Use it only for a genuinely locked-out user; it is a no-op for an account with no
2FA. Only admins see it.

### Accounts that sign in through an identity provider

Accounts provisioned through OIDC single sign-on cannot enroll an authenticator app or a passkey —
the app refuses with "Two-factor authentication is not available for accounts that sign in through
an identity provider". Second-factor policy for those accounts belongs to the identity provider.


## Passkeys

**Settings → Account → Passkeys** lets you use your device's fingerprint, face or screen lock (or a hardware
security key) to sign in. On the web, a passkey can be your **only** sign-in method: choose
**Sign in with a passkey** on the sign-in page and confirm with your device, with no username or
password to type. A passkey also works alongside an authenticator app: after a password login, either
one satisfies the second step (the sign-in page offers **Use a passkey instead**). An account with an
authenticator app can still use its passkey alone for the passwordless sign-in.

Passwordless sign-in needs a **discoverable** (resident) passkey and a device check — your browser or
operating system prompts for the same fingerprint, face, screen lock or security-key PIN it uses for
the passkey. Passkeys created by this app normally support it. A non-discoverable hardware security
key can still be used as the second step after your password, but not as the only sign-in method.

- **Add a passkey:** optionally give it a name (for example "Laptop" or "YubiKey"), choose **Add a
  passkey** and follow your browser's prompt. If you cancel or the prompt times out, nothing is
  saved. If this passkey is your account's first second factor, you are shown recovery codes once —
  see [Recovery codes](#recovery-codes) — and your other sessions are signed out.
- **Sign in with a passkey:** on the sign-in page choose **Sign in with a passkey**. There is no
  username or password step; the browser offers the passkeys for this instance, and you confirm with
  your device. If you dismiss the prompt, the normal username and password form is still there. If
  the browser says no passkey is available, use the password form; the passkey may belong to a
  different browser profile or may not be a discoverable credential.
- **The list** shows each passkey's name, when it was added and when it was last used. A passkey
  added without a name is labelled after the browser and device that created it (for example
  "Chrome 153 on Linux"). **Rename** changes the label at any time; it needs no extra proof, since a
  name changes nothing about your account's security.
- **Remove a passkey:** removing is deliberately harder than adding, because it weakens the
  account. **Remove** asks for a proof: a current authenticator code, a recovery code, or — via
  **Verify with another passkey instead** — an assertion from a *different* passkey (that button only
  appears when you have another one; the passkey being removed can never vouch for itself).
- **Removing your last factor:** if the passkey you remove is the only second factor left (no
  authenticator app either), two-factor authentication is effectively off. Your recovery codes are
  deleted and your other sessions are signed out. Add a factor again to turn it back on.

### Passkeys and `FRONTEND_URL`

A passkey is bound to the address you load the app from. The instance uses the hostname of its
`FRONTEND_URL` setting as the passkey's relying-party ID and accepts passkeys only from that origin.
Two consequences:

- **Changing the hostname of `FRONTEND_URL` invalidates every enrolled passkey** for every user.
  Authenticator apps and recovery codes are unaffected, so keep those set up before a move. Operators:
  see [`FRONTEND_URL`](configuration-reference.html) and [Deployment](deployment.html).
- **Passkeys are unavailable** when `FRONTEND_URL` is `*` (the development default), because that
  names no concrete origin. Adding one then fails with "passkeys require FRONTEND_URL to be set to the
  concrete origin users load the app from". A browser without WebAuthn support shows "This browser
  doesn't support passkeys." instead of the add form.

### Passkeys on Android

Passkeys you create in the Android app are the **same credentials** as the ones you create on the
web, because both are bound to the same instance host: the same list, the same removal rules. Native
Android passkeys are an operator opt-in and only work on publicly reachable HTTPS instances. See
[Android app → Passkeys](android-app.html#passkeys) and [ADR 0034](adrs/0034-android-passkeys.md).


## Feeds

**Settings → Integrations → Feeds** creates private [Atom](https://www.rfc-editor.org/rfc/rfc4287)
feeds so a feed reader can follow the timelines of your contacts. Design details are in
[ADR 0030](adrs/0030-feeds-atom-emission.md).

- **Create feed:** give it a name, then choose **Feed of** — **One contact** (that contact's merged
  timeline) or **All contacts** (the aggregate across your non-archived contacts) — and a **Detail**
  level. **Headlines** carries entry titles and dates only; **Full** also copies note text, activity
  details and gift descriptions into the feed. By design, items above normal sensitivity are never
  included in a feed at either detail level.
- **From a contact:** on a contact's page, open the actions menu and choose **Subscribe via feed**
  to open the same dialog already set to that contact.
- **The feed list** shows each feed's name, what it follows, its detail level, when it was created
  and when it was last accessed.

### The feed URL is a password

A feed's URL contains a secret token, and **anyone who has the URL can read the feed** — no sign-in is
involved, which is how feed readers work. Treat it like a password:

- The URL is shown **once**, when you create (or rotate) the feed. If you lose it, rotate the feed.
- Do not paste it into chats or public trackers. A feed reader keeps its own copy of everything it
  fetches, and this app cannot delete that copy later, so prefer a self-hosted or local reader.
- If a URL leaks, **revoke** it.

### Rotate, revoke, and revoke all

- **Rotate** revokes the feed's URL immediately and issues a new one with the same settings; the new
  URL is shown once.
- **Revoke** stops one feed's URL working immediately. It cannot be undone; create a new feed instead.
- **Revoke all** revokes every active feed you have.

Each account can have at most **50 active feeds**. Creating a 51st fails with "feed limit reached
(maximum 50 active feeds)"; revoke one you no longer use. Rotating does not count against the cap.

On Android, **Settings → Integrations → Feeds** lists the account's feeds and can create an
aggregate feed, rotate one, revoke one or **Revoke all**. Per-contact creation stays on the web,
but contact feeds created there are listed and can be rotated or revoked on Android. The row
appears on servers from `v1.3.0` and is hidden on the on-device server. The one-time URL dialog
closes only with **Done, I saved it** (Back and a tap outside do nothing); **Copy** marks the
clipboard entry as sensitive, and **Share** sends only the URL. The URL is never logged or kept
in saved state, and the list reloads after a create or rotate whose answer is lost so the feed
can still be revoked or rotated; revoking a feed already revoked elsewhere counts as done.


## Account bundle export

The **account bundle** is a single JSON file holding a complete, re-importable copy of your data. It
is served by `GET /api/v1/export/account` (see the [API reference](api-reference.html)) and is what the
[Android app](android-app.html) writes with **Export account bundle to file** and uses to move a
local-only profile to a server. In the web app, **Data → Export account bundle** (in the
**Export data** card) downloads one after a confirmation that it includes everything you marked
private or secret. The Android app asks the same before **Account bundle** opens the file picker, and
shows a notice above its export buttons that the CSV backup and the bundle include private and secret
items. **Data → Import account bundle** takes a bundle exported from another
Mycorrhizal instance or from a local-only Android profile. File attachments are not part of the
bundle.

### What it includes

The bundle is **full fidelity**, like the CSV export: it includes every item regardless of its
sensitivity (normal, private and secret), relationships still awaiting confirmation (`suggested`
rows), and embedded profile photos. There is no opt-in for sensitive data, because the bundle is your
own backup landing on your own device.

| Export | Sensitive (private/secret) items | Suggested rows | Purpose |
|---|---|---|---|
| **Account bundle** | Included | Included | Full backup; move between your own instances. Re-importable. |
| **CSV** (**Download CSV**) | Included, labelled per column | Included | Full backup you can read in a spreadsheet; profile photos not included. |
| **vCard** (**Download VCF**), JSContact | Left out unless you opt in | Left out | Handing contacts to another app or person. |

Because the bundle carries everything, keep the file as private as a password-manager export.

### Size limit

The bundle is built in memory as one document, and the import accepts at most **64 MiB**. If your
account would produce a larger bundle, the export refuses instead of handing you a file that could not
be imported: the response is HTTP 507 with a message giving the bundle's size and the 64 MiB limit, which the web app shows as the error under the button.
Remove contacts or profile photos you no longer need and try again, or use the CSV or vCard export.
Successful exports also report the limit in an `X-Mycorrhizal-Bundle-Max-Bytes` response header.

### Moving data between instances

Export the bundle from the source, then import it on the destination with **Data → Import
account bundle**. You get the same review step as other imports, with per-contact add, merge or skip.
The review step also lists what the bundle left behind, such as file attachments, and any data this
server does not know.
The import is a one-time move, never a live sync, and re-running it does not duplicate contacts that
already arrived. Running the import again adds new items and missing images to those contacts. It does
not change the contacts themselves. It does not add new members to a circle, household or tag that
already arrived. For moving an Android local-only profile to a server, see
[Android app](android-app.html).

Your own "Me" contact is not duplicated: the bundle records which contact is you, and the import merges
it into the "Me" contact the destination account already has (it appears in the review step as a merge
into that contact). If the destination has no "Me" yet, the bundle's one becomes it.

