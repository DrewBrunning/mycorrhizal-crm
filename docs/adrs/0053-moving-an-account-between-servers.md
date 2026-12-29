# ADR 0053: Moving an account between servers — one bundle, carried by the client

- **Status:** accepted
- **Date:** 2026-12-27
- **Decides:** how a user moves their data from a local-only Android profile to a remote server, and
  how the same mechanism moves it from one remote server to another.
- **Implementation (checked 2026-12-28, [tracker #4335](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4335)):**
  phase 1 is partly on `main`, for `v1.10.0`; phases 2 and 3 are not started. The sections below
  describe the flow as it was on 2026-12-27.
  - Done: Decision 2 item 1 (omissions reported and listed, #4336 and #4339), item 2 (the archive
    names what only it holds, #4339), item 3 (a re-run adds what is missing, #4337), item 4
    (unknown sections reported, #4336), and item 6 for the call and SMS outbox only (#4340).
  - Open: item 5 (older-destination warning, #4342), item 6 for the ADR 0052 queue of notes and
    activities (#4343), item 7 (signed-in destination, #4341) and item 8 (moving-back warning,
    #4338).
  - Open: phase 2 (#4344, #4345) and phase 3 (#4346 to #4352).
- **Extends:** ADR 0028 Decision 3 (attaching is a one-time migration, not a sync). That decision
  stands and is shipped; this ADR closes the gaps found in it and widens it to remote → remote.
- **Related:** ADR 0007 (source-import ledger), ADR 0010 (idempotency keys), ADR 0020 (self-service
  account deletion), ADR 0040 (images, decision 3), ADR 0049 (single-origin web client), ADR 0052
  (Android offline write queue, whose unsent items a profile switch wipes).

## Context

### What already works

| From → to | Today |
|---|---|
| Local → remote | **Settings → Account → Servers → Move this data to a server** (issue #1265). The app exports the account bundle from the embedded server, uploads it to the remote, shows a per-contact review, imports, switches profile, and marks the local copy a read-only archive. |
| Remote → remote | By hand on the web: **Data → Export account bundle** on one server, **Import account bundle** on the other. |
| Remote → remote on Android | Not possible. The move wizard refuses any source that is not `Local`, and **Restore from bundle** is offered only on an empty local profile. The app can export a bundle but not import it into a server. |

All of them use one document (`GET /api/v1/export/account`) and one importer (the `mycorrhizal`
source under `/api/v1/import/mycorrhizal/*`), run by `ExecuteSourceImportWithActions`. The parts are
sound: contacts and graph rows land in one transaction, the `import_source_links` ledger prevents
duplicates, and `models/account_bundle_completeness_test.go` fails the build if a new user-scoped
model is neither carried nor explicitly excluded.

### What is wrong with it

G1–G4 were reproduced against the real importer with a throwaway test on 2026-12-27 (for G2, the note
case). The gallery-image case of G2 and all of G5–G8 come from reading the code.

| # | Gap | Effect |
|---|---|---|
| G1 | **Omissions are never shown.** The bundle records `omitted` (attachment bytes always; photos and gallery images over budget), but neither the importer nor any client reads it. A bundle with one attachment and ten omitted images imports with zero issues. | The wizard says it "copies everything on this device", then offers **Delete archived local data**. A local profile can hold attachments, so following the flow destroys the only copy. |
| G2 | **A re-run cannot add to a contact that already moved.** The skip branch does not resolve the contact, so a new note on it fails with "references a contact that was not imported". | Contact gallery images import after the transaction commits. If the server stops in between, a re-run skips them. "An interrupted attach is simply re-run" (ADR 0028) is only true before the commit. |
| G3 | **An older destination drops what it does not know.** Sections are added to bundle version 1 additively, and the importer ignores unknown keys. | A self-updating phone in front of an older server is the *normal* case (`docs/client-compatibility-policy.md`), and the loss is silent. |
| G4 | **Moving back duplicates.** UUID-keyed rows get fresh IDs on import (issue #1355), so A → B → A matches the contact but creates its life events, gifts and similar rows a second time. | Someone trying a server and returning gets duplicates with no warning. |
| G5 | **Late captures are stranded.** `finish()` calls `switchProfile`, which drains unsent calls and texts to the *local* server after the export was taken. | They exist only in the archive. |
| G6 | **Password sign-in only.** The wizard always calls `POST /login`, even for a remote profile that already has a session. | Accounts without a password (SSO, passwordless passkeys) cannot be a destination. |
| G7 | **64 MiB in one JSON document**, held in memory by the exporter, the phone and the importer. | A photo-heavy account loses gallery images to the budget, or cannot move at all. |
| G8 | **The local backup has the same hole.** "Account bundle (full backup)" is the only backup a local profile has (ADR 0028 Decision 5), and it has no attachment bytes. | Losing the phone loses the attachments even for a user who backed up. |

## Options

### Who carries the data?

| Option | Shape | For | Against | Verdict |
|---|---|---|---|---|
| A. File | Export to a file; import it on the destination | Works offline, across networks and from the web; doubles as a backup | Manual; leaves an unencrypted full-fidelity file behind | **Keep** as the universal fallback |
| B. Client relay | The Android app reads from the source and writes to the destination | The phone already holds both sessions and can usually reach both servers, including a LAN one; no new trust between servers; is what local → remote does today | Uses phone data and battery; web cannot do it | **Chosen** for Android |
| C. Server pull | The destination logs in to the source and fetches (the Monica pattern) | Fast; no phone in the path | The user hands one server a credential for the other; a cloud server cannot reach a LAN one; can never serve a local profile (a Unix socket); adds an outbound integration with its own SSRF guard | **Not now.** Decision 4's endpoints would support it |
| D. Live sync | Keep both in step | No cut-over | A further conflict policy; already rejected by ADR 0028 Decision 3 | **Rejected** |
| E. Database copy | Ship the SQLite file | Exact | Whole-instance and multi-user; needs operator access; ties both ends to one schema and `atrest` key | **Rejected**; it is what operator backup/restore is for |

The web app cannot relay: it authenticates with a cookie on one origin and each server allows exactly
one CORS origin (ADR 0049). Web users keep option A.

### How do large files travel?

| Option | Verdict |
|---|---|
| Raise the 64 MiB limit | **Rejected.** Memory use grows on all three parties, and the shipped nginx refuses bodies over 101 MB. |
| One archive, streamed through the phone | **Rejected** for the live move. One dropped connection restarts everything, and the same proxy limit applies. |
| Chunked, resumable upload of one archive | **Rejected.** Needs a server-side staging protocol, and the server must unpack a hostile archive. |
| Document first, then one request per file | **Chosen.** Each request is small, memory is bounded by one file, and progress survives an interruption. |

## Decision

### 1. One mechanism for every move

A move is: **export the bundle, import it through the `mycorrhizal` source, bring the files across,
switch.** Every source and destination pair uses it. There is no second format and no sync. The
source is never modified by the transfer and nothing is deleted automatically.

### 2. Nothing is lost silently (phase 1)

This applies to the shipped flow and comes before any new capability.

1. **Omissions become loss-report entries (G1).** `MapAccountBundle` adds one issue per bundled
   attachment (contact and file name) and a counted issue for omitted photos and images. Clients
   already receive the loss report, but the move wizard shows only how many entries it has; it must
   list them, as **Restore from bundle** does.
2. **The archive says what only it holds.** When a move finishes with omissions, the app stores the
   counts with the archived profile, and the delete confirmation names them: "12 attachments exist
   only on this device". The wizard's "copies everything" and the "full backup" label are corrected
   until Decision 4 makes them true.
3. **A re-run fills in what is missing and never overwrites (G2).** For a contact already in the
   ledger, the importer resolves the ledger's `entity_uid` to the local contact, so new child rows and
   missing images attach to it. The contact's own fields are left alone: the destination may have been
   edited since. If the contact is gone from the destination, its children are reported, not revived.
4. **Unknown content is reported (G3).** The importer compares the document's keys with the ones it
   knows and reports each unknown, non-empty section. It does not refuse the file.
5. **The client warns before moving to an older server (G3).** Item 4 cannot help a server released
   before it. The app compares `version` from both `/health` responses and, if the destination is
   older, says that newer kinds of data may not move and recommends upgrading it first. The user may
   continue. An unparseable version also warns.
6. **Unsent items go to the source before the export (G5).** Both the call/SMS outbox and the ADR 0052
   queue of notes and activities drain first, and their workers are held until the wizard ends. If
   some cannot be sent, the wizard says how many before it exports. `finish()` no longer drains to
   the source: whatever is still unsent is counted in the existing discard confirmation.
7. **A signed-in profile can be the destination (G6).** The wizard uses the stored session, so an
   account that signs in with SSO or a passkey works. Without a session, the wizard offers the
   password form and explains the other route: sign in to that server from **Servers** first, then
   start the move. SSO is not started inside the wizard, because its browser flow returns to the
   active profile.
8. **Moving back warns (G4).** If the review finds bundle contacts whose UID already exists in the
   destination but which are not in its ledger, it says that this account seems to have held the data
   before and that related items may be duplicated. Real round-trip matching is deferred (below).

### 3. Android can move remote → remote (phase 2)

`AttachToRemoteCoordinator` becomes a source/destination coordinator. Today it takes the
active-profile client as its source; instead it takes a **source profile** and a **destination
profile** and builds a fixed client for each. The factory and the state machine stay.

- **Entry point:** the same row action on **Servers**, on any active profile that is not archived,
  labelled "Move this data to another server". A `Local` profile cannot be a destination in this
  phase; moving *onto* the phone stays with **Restore from bundle**.
- **Same account on both ends is refused**, compared by server URL and user ID. Another account on
  the same server is allowed (issue #1355).
- **Tokens stay apart.** Each client can only send its own profile's token, and never to the other
  origin. This is the class of bug issue #2050 fixed for profile switching, and is pinned the same way.
- **A session that expires** pauses the step and asks for sign-in to that server only.

After the import, the source is treated according to what it is:

| Source | Afterwards |
|---|---|
| Local | Read-only archive, as today |
| Remote | **Left untouched and fully writable.** The app cannot make a server read-only: the web app, CardDAV clients and other devices still write to it. Marking it an archive in one app would claim something untrue. |

For a remote source the last screen is therefore a **checklist** of what a bundle deliberately does
not carry (`bundleExcluded`) and the user must do:

- turn off notifications on the old server, or reminders will arrive twice, because both servers now
  hold them;
- point CardDAV/CalDAV clients at the new server and remove the old account, or the phone's address
  book will show everyone twice;
- set up integrations, webhooks, API tokens, feeds and notification channels again;
- share contacts again, since shares name users of the old server;
- expect the audit log, trash and saved contact views to stay behind;
- when satisfied, delete the old account through its own flow (ADR 0020). The wizard links to it and
  never does it. That flow deletes the **active** profile's account, and after a move the active
  profile is the new server, so the link switches back to the old server first and the screen names
  the account and server.

**If anything was left behind, the checklist does not offer the deletion link.** It names what exists
only on the old server ("12 attachments were not moved") and advises keeping that account. This
matters most until Decision 4 ships, because every attachment is left behind until then.

### 4. Files travel one at a time (phase 3)

This removes the 64 MiB ceiling in practice and carries attachments (G7, G8).

**Identity.** `attachments` gains a `uuid` column, filled for existing rows by a data-preserving
migration, exactly as notes and reminders did for ADR 0028. Today's bundle identifies an attachment
by a row number, which would collide in the ledger between two source servers. Gallery images already
have a UUID; a profile photo is identified by its contact's UID.

**Contract.** All additive to `/api/v1` and to bundle version 1:

| Endpoint | Purpose |
|---|---|
| `GET /export/account?files=external` | The document with no file bytes. A `files` list names each one: `kind`, `id`, `owner`, `size`, `sha256` and its metadata. Without the parameter the response is what it is today. |
| `GET /export/account/files/{kind}/{id}` | One file's bytes, scoped by `user_id`. |
| `POST /import/mycorrhizal/files/missing` | Given a list of `{kind, id}`, returns the ones this account has not received. |
| `PUT /import/mycorrhizal/files/{kind}/{id}` | Stores one file. |

`kind` is `attachment`, `contact_image`, `note_image`, `activity_image` or `photo`.

**Rules.**

- The PUT finds the owning contact, note or activity through the caller's own ledger, so files can
  only follow a document that was imported, and only into the same account.
- It goes through the existing upload path for its kind: size limit, content sniffing, image re-encode,
  per-user quota and disk check. A bundle is hostile input and gets no shortcut. The bytes must match
  the declared `sha256`.
- It is idempotent on `(user, kind, id)`, so a retry is a no-op. It does not use the in-memory import
  session, so a transfer survives a restart of the app or of either server.
- The phone streams each file from source to destination and never writes one to disk.
- A file that is refused (quota, type) is listed by name at the end. It does not fail the move.
- **An older destination** lacks these endpoints. The app detects that by capability, falls back to
  today's inline document, and reports the omissions through Decision 2.

**Order.** The document is imported first, then files. The profile switch waits for the files, with
"Finish later" available. Until every file is across or explicitly given up, a local source is **not**
archived, so its data cannot be deleted as "already moved".

**The file version of the same thing.** `GET /export/account?format=archive` streams a zip of the
external-files document plus `files/<kind>/<id>`. **Clients unpack it, not the server:** the app or
browser (with a small zip library, loaded on demand) reads the document, uploads it, then sends the files through the PUT above. The server never
parses an uploaded archive, and an entry is only ever looked up by a name taken from the document, so
a crafted path has nowhere to go. This becomes the default for **Export account bundle to file**,
which makes a local profile's backup complete (G8). Plain JSON bundles stay importable.

### 5. Deferred, with the reason

- **Matching on a round trip (G4).** It would need each exported row to list the IDs it had on earlier
  servers, and the importer to match on them. Worth doing if people really move back and forth; the
  warning in Decision 2 covers it until then.
- **Server pull (option C).** Reconsider for accounts too big for a phone to relay. Decision 4's
  endpoints are what a pulling server would call, so nothing here has to be undone.
- **Encrypting the exported file.** A real concern, but it applies to today's bundle too and deserves
  its own decision about passphrases and recovery.

## Consequences

- **Security.** Remote → remote adds a flow in which one device holds two live sessions and full
  plaintext passes between them; `docs/security/threat-model.md` gains it. The file endpoints are new
  access paths and need ownership tests in both directions. No server gains an outbound request.
- **Retention.** `docs/security/data-retention-lifecycle.md` §11 records the archive format, and the
  attachment UUID goes in `docs/security/pii-inventory.md`. Two full copies exist after a remote move
  until the user deletes one; the checklist says so.
- **Compatibility.** No existing response changes, so this is not a MAINT-02 event. New Android
  actions need `ServerFeature` floors.
- **Completeness stays enforced.** `attachments` moves from export-only to round-trip in
  `internal/bundlecoverage` when phase 3 lands, so its row count is then asserted.
- **Cost.** Phase 3 relays every byte through the phone. The wizard shows the total size first and
  warns on a metered connection.

## Delivery

The work is tracked in [issue 4335](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4335).
Each phase is useful alone and ships in order. Phase 1 is a correctness fix for a shipped flow and
should not wait for the other two.

| Phase | Work | Main proof |
|---|---|---|
| 1 | Backend: items 1, 3, 4. Android: listing the losses (item 1) and items 2, 5, 6, 7. Item 8 on the backend, shown by both clients. User docs corrected. | Service tests: every omission is reported; a re-run adds a new note and a missing image and leaves an edited contact alone; an unknown section is reported. Coordinator tests: drain precedes export; a session-only destination works. |
| 2 | Android: source/destination coordinator, checklist | Token-isolation test with two servers; an E2E move between two accounts on the test backend; same-account refusal; no deletion link when items were left behind |
| 3 | Backend: migration, four endpoints, archive export. Then Android and web clients. | Round trip including attachment bytes; kill and resume mid-transfer; cross-user access refused; checksum mismatch, quota and hostile archive names; fallback against a server without the endpoints |

## Settled in review

Maintainer decisions, 2026-12-27:

1. **Remote → remote (phase 2) comes before files (phase 3).** It reuses finished code. Until phase 3,
   attachments are listed as not moved, and Decision 3 guards the old account that still holds them.
2. **An older destination is a warning, not a refusal** (Decision 2, item 5). The user may not control
   the server's version. Refusing outright, and refusing only when the account holds data the server
   cannot store, were both considered; the second needs a record of which version added each section.
3. **The web app may add a small zip-reading dependency** for archive import (Decision 4). It goes
   through the normal dependency review and counts against the web bundle budget, so it should load
   only when an archive is opened. Android-only archives and a hand-written reader were rejected.
