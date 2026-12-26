# ADR 0051: Households stay a separate model from Circles; the household address is applied to members only by an explicit, previewed action

- **Status:** accepted
- **Date:** 2026-12-18
- **Decides:** issue #3149 — Part 2 (evaluate collapsing Households and Circles) and the concrete
  write-through rule that Part 1 items 2 and 4 (apply the address to members) were missing. Part 1
  items 1 and 3 (show/edit the address, "Lives at" on the contact) are #3163 and are not decided here.
  This ADR changes no code, route or API shape; the implementation tickets are in
  [Follow-ups](#follow-ups).
- **Related:** ADR 0050 (information architecture; §4 is settled by this ADR), ADR 0039 (circle
  metadata and timeline), ADR 0041 (CardDAV scope by circle), ADR 0042 (standing shares), ADR 0008 /
  0018 (revision preconditions), ADR 0035 (delete-cascade registry), ADR 0037 (contact trash),
  ADR 0029 (deep links), `backend/AGENTS.md` traps 5–7 and the sensitivity rule,
  `docs/breaking-change-policy.md` (MAINT-02).

## Amendment, 2026-12-26 (contact-level sensitivity removed from the wording)

This ADR originally referred to a contact-level `Sensitivity` field. `models.Contact` has no such
field (ADR 0042 states that `Contact` has no contact-level sensitivity); sensitivity lives on the
address (`models.ContactAddress.Sensitivity`). The contact-level wording has been removed from the
Context, §2.3, §2.5 and §2.6 below because the field does not exist. The decision and the
implementation are unchanged: the derivation gate and the apply gate use only the address's own
sensitivity.

## Context

What exists, read from code on `main` (39709b4b2):

| | Household | Circle |
|---|---|---|
| Model | `models.Household`: `Name`, `Type` (`family_unit`/`roommates`/`other`, validated, drives the suggestion rules), `Address *contactmodel.Address` | `models.Circle`: `Name`, `Description`, `Color`, `BirthdayFilter` |
| Membership | `HouseholdMember`: `Role` (adult/child/pet/roommate, open string), `Since`, `Until` (partial dates) | `CircleMember`: bare join, no properties |
| Delete | hard; `DeleteHousehold` is `db.Delete`; members are join rows (trap 7) | hard; `circle_members.circle_id` is `ON DELETE CASCADE` |
| Contact delete | `household_members` is a `CascadeHard` step in `ContactCascadeRegistry` ("the household container survives") | `circle_members`, same |
| Leaves the instance | **Never** by itself: no `ShareGrant` entity type, no CardDAV projection | Standing shares (`ShareGrantEntityCircle`, ADR 0042 §9 live membership) and CardDAV scope (ADR 0041) |
| Reads | ambient cadence derived at read time from *current* shared membership (`services/ambient_contacts.go`, tenure via `since`/`until`), shared-address suggestions, combined card/gift list | aggregate timeline (ADR 0039), birthday filter, sync scope |
| Writes to contacts | none today | none |

The household address is copied onto the household once, by `AcceptAddressHouseholdSuggestion`, from
whichever member address normalizes to a key every member shares (`sharedAddressKey`). That function
and `GenerateAddressHouseholdSuggestions` consider **every** contact of the user and **every** address
on it, including addresses whose own `sensitivity` is above normal
(`models.ContactAddress.Sensitivity`). Today that is harmless because a household never
leaves the instance. It stops being harmless the moment the household address is written onto member
contacts, which do leave it (CardDAV, shares, exports).

## Decision

### 1. Part 2: keep two models. One Groups destination in the UI (ADR 0050 §4 confirmed)

Households and Circles stay **separate tables, separate API resources and separate routes**. The UI
presents them under one Groups destination as tabs, as ADR 0050 decides. No `kind` column, no merged
table.

Answers to the questions #3149 posed:

- **Does merging reduce the #2181 confusion, or hide two different relationships?** The confusion is
  navigational (two near-synonymous menu entries) and is removed by the shared Groups tabs. A merged
  model would hide a real difference: a circle is something *I* assert about how I know people and is
  shareable and sync-scopable; a household is a co-residence fact with per-person tenure that nothing
  outside the instance consumes. Flattening them would force one of two bad outcomes: either circle
  semantics (live-membership grants, sync scope) apply to households, so "share the people I live with"
  silently becomes possible, or every circle/household code path branches on `kind`.
- **Is `Household.Type` still meaningful?** Yes, and it is the reason a merge would lose information:
  it selects relationship-suggestion rules (`GenerateHouseholdSuggestions`). A group subtype would
  have to carry the same switch.
- **Do tags stay separate?** Yes. Tags are attributes of the person (`ContactTag`), not memberships;
  they keep their tab and their route (`/tags` redirects to `/circles?tab=tags`).
- **Migration cost if merged:** `households` + `household_members` + `circles` + `circle_members` +
  four API resources, the account bundle, import mappings, MCP tools, webhooks
  (`household.deleted`), the ambient-contacts query, the ADR 0029 deep links
  (`circles|tags|households/{id}`), Android and web. That is a MAINT-02 breaking change (v2.0.0)
  whose only user-visible benefit the tabs already deliver.
- **Is the shared address a group property, or derived from addresses alone?** It stays a
  **household** property, stored on `Household.Address`. Co-residence is **explicit membership**;
  addresses only *suggest* it (T40). Deriving membership from addresses alone would make a move
  silently change who lives together and would lose roles and tenure.

Revisit only if a concrete feature needs circle-style sharing or sync scope for households (ADR 0042
lists "group/household grants" as a later phase); that would be its own ADR.

### 2. The write-through rule: the household address reaches a member only through one explicit, previewed action

**2.1 When the address is copied.** Only when the user invokes **Apply address to members** on a
household (the new `POST /api/v1/households/{id}/apply-address`, §3). Nothing else copies it, in
either direction:

- Editing `Household.Address`, renaming, changing `Type` or `Role`/`Since`/`Until` never touches a
  contact.
- Adding or removing a member, or deleting the household, never touches a contact's addresses.
- Editing a member's address never touches the household.
- There is **no** automatic or background propagation and no sync job.

**2.2 Source.** `Household.Address` exactly as stored. If it is nil or has no street/city/postal
content (`AddressNormalizedKey` returns `""`), the action fails `409` with `reason_code`
`household_address_missing`.

**2.3 Who is a target.** Every `HouseholdMember` of the household whose contact is live (not in the
trash) **and** whose membership is current (`ambientTenureCurrent` in `services/ambient_contacts.go`:
`until` empty or not in the past, `since` empty or not in the future; an unparseable bound is **not** current, so the member is `skipped_not_current`; the function is unexported today, so export it or move it to a shared helper rather than re-implementing it) **and** whose `Role` is not
`pet`. The request may narrow the set with `member_vcard_uids` (a subset of those); it can never widen
it. Archived contacts are targets.

**2.4 What happens to a member's own addresses.** A contact's "home address" means an entry in
`Contact.Addresses` whose `Type` equals `home` case-insensitively. The match key is
`services.AddressNormalizedKey`.

| Mode (`mode`) | Member state | Outcome code | Change |
|---|---|---|---|
| `fill_empty` (default) | has an address whose key equals the household key | `unchanged` | none |
| `fill_empty` | has no `home` address | `added` | append one address copied from the household, `Type: "home"`, `Sensitivity: ""` (normal), new `ID` (minted by `deriveDenormalized`), `Coordinates: ""` |
| `fill_empty` | has a `home` address with a different key | `skipped_has_home` | none |
| `replace_home` | has an address whose key equals the household key | `unchanged` | none |
| `replace_home` | has no `home` address | `added` | as above |
| `replace_home` | has one or more `home` addresses, none equal | `replaced` | overwrite the **first** `home` address in `Addresses` order with the household's fields (keep its `ID`, set `Coordinates: ""` so the map re-geocodes, set `Sensitivity: ""`); every other address is untouched |

Never a second `home` address, never a deleted address, non-home addresses are never read or written.
Fields the household `Address` lacks are written empty on `replaced`/`added` (the household address is
the whole new value).

**2.5 Which sensitivity wins.** The copied address is always written as **normal** (`Sensitivity: ""`)
because `Household` has no sensitivity of its own. To make that safe the household address must never
be derived from something above normal:

- **Derivation gate (applies at `AcceptAddressHouseholdSuggestion`).** `Household.Address` is stored
  only if the matched address on **every** member that contributed a match has `Sensitivity` empty or
  `normal`. Otherwise the household is created with `Address` nil (members and roles are still
  created, the suggestion is still accepted). Detection and the owner-facing suggestion list are
  unchanged; the gate only decides whether the address is persisted.
- **Apply gate (legacy households and manually typed addresses).** Before writing, compute, for every
  member (targets or not): does any address on them have the household's key **and** that address has
  `Sensitivity` other than empty/`normal`? If so, refuse the whole action `409` with `reason_code`
  `household_address_sensitive_source` and `details.member_vcard_uids` listing the triggering members,
  unless the request carries `acknowledge_sensitive: true`. The preview (§3) always reports the
  trigger so the client can show it; acknowledging is a user decision in the UI, never defaulted.

**2.6 What leaves the instance.** `Household.Address` itself never does (no share entity type, no
CardDAV projection; it is in the account bundle, a documented full-fidelity export). Once copied, the
address is an ordinary normal-sensitivity entry on the member's contact, so it appears wherever that
contact's addresses appear: that contact's CardDAV card (its ETag changes, so syncing clients receive
a changed card), contact shares and standing shares whose field selection includes addresses, and the
CSV/vCard exports. The copied address is written as normal sensitivity and therefore appears on those
surfaces. This is the intended meaning of "apply".

**2.7 How it is written.** One contact at a time through the normal path (`services.UpdateContactFromRecord`,
`backend/services/contact_record_write.go`), not raw SQL: the handler loads each target's record, edits
`Addresses` per §2.4, and submits with `ifMatch` equal to the revision the **preview** returned for that
contact (ADR 0008/0018). That gives validation, encryption at rest, normalisation, the revision/ETag
bump and CardDAV consistency for free, and one audit event per changed contact (the contact-update
audit action; the event detail records `via: household_apply_address` and the household id). Each
contact commits in its own transaction: a stale revision, validation failure or write error on one
contact yields that contact's outcome `skipped_stale` / `failed` (with `reason_code`) and does not
roll back the others; the response lists every member's outcome. `unchanged`, `skipped_*` and
`dry_run` write nothing and bump no revision.

**2.8 Membership change and household deletion.**

- Removing a member (or deleting the household) leaves any copied address on the contact. It is the
  contact's own data from the moment it is written; there is no back-reference and no "uncopy".
- Deleting a contact follows the existing trap-6 registry (`household_members` is already a
  `CascadeHard` step); the copied address lives in the contact's own record, so it is soft-deleted and
  restored with the contact (ADR 0037) with no new registry step.
- `Household` and `HouseholdMember` stay **hard-delete** (trap 7: container with no authored content
  beyond name/type/address, edge rows). **No new table, column or cascade-registry entry is needed**
  by this ADR, and no migration.
- Adding a member later does not copy anything; the next preview simply shows that member as `added`.

**2.9 Undo.** There is no bulk undo. Each change is an ordinary contact revision, visible in the audit
log and reversible per contact through the existing audit undo. The preview-then-confirm step is the
safety net; `replace_home` states the old value per member in the preview.

### 3. API shape (additive, non-breaking)

`POST /api/v1/households/{id}/apply-address`, scoped by `user_id` like every household route
(another user's household is `404`). Request:

```json
{ "mode": "fill_empty | replace_home", "member_vcard_uids": ["…"], "dry_run": true, "acknowledge_sensitive": false, "member_revisions": { "<vcard_uid>": "<preview revision>" } }
```

`mode` defaults to `fill_empty`; `member_vcard_uids` defaults to all targets; `dry_run` defaults to
`false`. Response `200`:

```json
{ "dry_run": true, "mode": "fill_empty",
  "sensitive_source": { "triggered": false, "member_vcard_uids": [] },
  "members": [ { "member_vcard_uid": "…", "outcome": "added|replaced|unchanged|skipped_has_home|skipped_stale|skipped_not_current|skipped_pet|failed", "revision": "…", "previous_address": { }, "reason_code": "…" } ] }
```

`revision` is the contact's current ETag, to be echoed back on the confirming call (the real call
re-reads and compares; a mismatch — including a missing `member_revisions` entry — is
`skipped_stale`, so a confirming call without it writes nothing). Document in `backend/openapi.yaml`,
follow `.agents/skills/api-contract-change/SKILL.md`, add reason codes per ADR 0038 and the
five-locale strings. Adding an endpoint is additive under MAINT-02.

## Consequences

- **IA.** ADR 0050 §4 is final: tabs, not a merged list. Nothing in the filed drawer tickets
  (#3844–#3848) changes except that the Groups label no longer waits on #3149.
- **No migration, no cascade change, no MAINT-02 break.** Every item is additive (v1.10.0).
- **A latent leak is closed first.** Today's derivation could persist an above-normal address in
  `Household.Address`; the derivation gate fixes it before any write-through exists, and the apply gate
  covers households created earlier.
- **Cost.** Per-contact commits mean a partial result is possible; the per-member outcome list makes
  that explicit rather than hiding it. Replacing the first home address discards its previous value
  from the contact (kept in the audit trail).

## Rejected alternatives

- **Merge into one group model.** See §1.
- **Automatic propagation** (write on household edit, or inherit on read). Hidden side effects on
  every member's card and CardDAV ETag; fails the "one audit-visible change per contact" requirement.
- **Derive "who lives here" from addresses alone, no membership.** Loses roles and tenure; a contact
  address edit would silently regroup people.
- **One transaction for the whole household.** One stale contact would block the other members;
  rejected in favour of per-member outcomes.
- **A `sensitivity` column on `Household`.** Needs a migration and a semantics decision no user asked
  for; the derivation and apply gates cover the one real leak path.

## Follow-ups

All additive (v1.10.0); none changes a destination, route or model shape.

- [#3850](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3850) — derivation gate at `AcceptAddressHouseholdSuggestion` (§2.5)
- [#3851](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3851) — backend `POST /households/{id}/apply-address` (§2–§3)
- [#3852](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3852) — web "Apply address to members" dialog
- [#3853](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3853) — Android parity
