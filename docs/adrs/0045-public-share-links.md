# ADR 0045: Public read-only share links — reject the general capability; keep account-to-account shares and file export

- **Status:** accepted (decision: **reject** the public-link proposal)
- **Date:** 2026-12-06
- **Decides:** issue #3155 ("ADR (exploration): public read-only share links — accept or reject").
- **Related:** ADR 0030 (feeds — the one deliberate token-bearing export), ADR 0042 (standing shares —
  decision 3 keeps sharing account-to-account), ADR 0029 (no secret in a navigation link), ADR 0037
  (trash and restore — restore never re-arms an export), ADR 0043 (reusable entities),
  `docs/security/threat-model.md`, `docs/security/standing-shares-review.md`, `docs/privacy.md`,
  `docs/data-model.md`.

## Context

Mycorrhizal has two sharing mechanisms, both of which require the recipient to have an account on the
same instance:

| Mechanism | Shape | Requires recipient account | Live | Revocable | Content |
|---|---|---|---|---|---|
| One-time share (`ContactShare`) | a frozen, field-filtered JSContact copy offered to another user | yes | no | no owner revoke; the recipient can decline before accepting, and the copy is already made | contact only |
| Standing share (`ShareGrant`) | a live, read-only grant to another user; the recipient accepts, can leave or block | yes | yes | yes | contact, note, activity or circle |

Neither is anonymous. The only unauthenticated, token-bearing read surface today is the private Atom
feed (`Feed`, ADR 0030): a `mycorrhizal_feed_…` URL in a query string, hashed at rest, with its own rate
limiter, `X-Robots-Tag: noindex`, `Cache-Control: no-store`, and no expiry. ADR 0042 decision 3 records
the boundary explicitly: *"There are no public, anonymous or token links. (Contact feeds, ADR 0030,
remain the only token-bearing export.)"*

Issue #3155 asks whether to add a third thing: an **unauthenticated, tokenised public read-only link**,
in the shape Monica v6 offers. In the issue's summary, a Monica share link is scoped to one record or
one vault, protected by an unguessable token, optionally given an expiry and a password, and journalled.
Sensitive fields, journal narratives, modification history and technical data are excluded by default;
the default is closed; sharing is read-only, never collaboration. Vaults do not exist here, so the
equivalent scope would be one record (most plausibly one contact).

The issue is deliberately an exploration, not a commitment. It asks for an explicit accept/reject
decision so the question is closed rather than reopened every year, and it states that "reject" is a
successful outcome.

The important framing is this: **a public link is not "sharing with one more person".** A standing share
names a recipient, so the owner knows who can read the data and can revoke one person's access. A public
link is a **bearer capability**: whoever holds the URL can read, forward, index, cache, screenshot,
scrape or archive it. The recipient is not the only person who can use it, and the owner cannot learn
who did. The asset is not only the owner's account: it is personal data about a **third party** — the
contact — who did not consent to being in the CRM and cannot revoke anything.

## Decision

### 1. Reject the general public read-only link

Mycorrhizal will not add an unauthenticated, tokenised link that serves contact (or note, activity or
circle) data to an anonymous holder. There is no new public route, no new bearer credential, no new
public share table, and no password-protected link. ADR 0042 decision 3 stands.

### 2. Keep the existing surfaces and make the anonymous path explicit

The needs a public link would serve are already served by two mechanisms:

- **A single contact sent to someone with no account:** a single-contact vCard or JSContact export.
  `GET /api/v1/export/vcf?vcard_uid=…` and `GET /api/v1/export/jscontact?vcard_uid=…` produce a file the
  owner can send through any channel. The export is field-selected (`?sections=…`, identity always
  included) and sensitivity-filtered to `normal` unless the owner makes an explicit `include_sensitive`
  opt-in. A file has no live endpoint, no token to leak, no cache or index to poison, and no server
  component to revoke.
- **A live, revocable view for someone with an account:** a standing share (`ShareGrant`), which already
  gives read-through freshness, per-recipient revocation, expiry, acceptance, blocking and
  re-confirmation.
- **A screenshot or the phone's own contact store:** the lowest-tech fallback. It is a copy with no server
  component and no token. There is no PDF export today; a printable single-contact PDF would be a
  smaller, safer feature than a public link if operators ask for one.

The documentation should say this plainly where users look for sharing (`docs/data-model.md`), so a
"public link" is not inferred from a feature gap.

### 3. If the decision is ever reversed, only Option 4 is on the table

The only option that can be implemented to an acceptable residual risk is **token + mandatory expiry +
optional password**, scoped to **one contact**, with the controls in Appendix A. Token-only and
token-plus-expiry are not enough; one-time view is a poor fit for a contact card (see "Options" and
"Why would anyone want this?"). Appendix A is the design brief and the bar, not an approval.

### 4. The decision is revisited only on the conditions in "When this decision would be revisited"

Those conditions are deliberately concrete so the question is not reopened by preference alone.

### 5. Housekeeping

Issue #3147 (the Monica v6 pattern catalogue) should record that this pattern was evaluated and rejected
for the reasons here, so it is not proposed again as a parity item. This ADR changes no code, schema,
route or configuration.

## Why reject

1. **The disclosure is permanent even when the link is revoked.** Revocation stops future requests. It
   does not recall a copy, a screenshot, a browser cache, a chat preview, a clipboard or a backup. ADR
   0042 decision 10 already states this for standing shares; a public link makes it worse because the
   owner cannot even name the people who might hold a copy.

2. **The data is about a third party who did not consent.** The owner consents by clicking "create link";
   the contact does not. A standing share at least keeps the audience to a known account on the same
   instance. A public link is a disclosure to an unknown audience, and the software cannot obtain or
   evidence the data subject's consent. The most defensible case is when the contact is the recipient
   (sending someone their own details), but that is not the typical case, and even then the record often
   carries more than the recipient's own data. This is a privacy decision, not only a security one.

3. **The unique combination is narrow.** The existing paths cover the two common needs: a one-time
   handoff (vCard/JSContact) and a live view for a known person (standing share). The only gap is
   **live + revocable + no account**. That is real for a caregiver, an elderly relative, a long-running
   professional relationship or a group of relatives, but it is a narrow slice, and the cost is a
   permanent unauthenticated surface.

4. **The controls the app can enforce are only part of the chain.** The app can hash the token, set
   `no-store` and `noindex`, rate-limit, filter fields and revoke. It cannot control chat previews,
   browser history, screenshots, clipboard managers, the recipient's device, a forwarded message, a
   proxy access log or an operator's backup. A public link's confidentiality is therefore bounded by
   the weakest link outside the app.

5. **It breaks a useful product expectation.** "Read-only" describes the effect on the CRM, not the
   confidentiality of the data. Users hear "read-only" as "safe". A public link would make
   "read-only" mean "anyone with the URL can read it", which is a different promise and needs
   prominent, repeated copy that the rest of the sharing model does not need.

6. **The engineering is not one route.** A credible implementation needs token minting, hashing,
   rotation, revocation, mandatory expiry with read-time enforcement, a cleanup job, password hashing
   and a separate rate-limit/throttle story, a content allowlist and a field census, new response
   headers, a service-worker exclusion, an audit trail, a deletion cascade, retention and PII-inventory
   entries, legal/privacy copy, web UI and tests. That is a permanent maintenance and review burden for
   a feature that duplicates existing paths.

7. **It adds a second capability-URL surface.** ADR 0030 deliberately made feeds the one token-bearing
   export, bounded by `kind` and `detail` and separate from the API credential space. A second surface
   multiplies the ways a URL can be confused with another credential, logged, pasted or indexed. The
   argument is not "never have a capability URL"; it is "the bar is high, and this use case does not
   clear it".

### Why the feed precedent does not settle this

A reviewer will reasonably ask why feeds are acceptable if a public link is not. ADR 0030 accepted a
capability URL because a feed reader cannot send an `Authorization` header and there is no other way to
deliver a live subscription. The feed's default is `headlines` (type labels and contact names, no free
text), it is a one-way export rather than an interactive browser page, and its credential is a separate
table with its own rate limiter and credential space. A public share link has alternatives (a vCard for
a one-time handoff, a standing share for an account holder), its purpose is the contact record itself
rather than a headline stream, and it adds a browser surface with previews, referrers and UI. The feed
shows that a capability URL can be built carefully; it does not show that every capability URL is
justified. The question is whether an alternative exists, and here it does.

## Why would anyone want this? (the strongest case, stated fairly)

The decision should not rest on a strawman. A public link is genuinely better than the alternatives in
one specific situation, and the ADR should name it.

**Over creating an account.** Account creation is not free for either side. The recipient must choose a
username and password, verify an email, and trust the operator of someone else's server; they become a
user of an instance whose directory they may appear in. The owner may be running with
`DISABLE_REGISTRATION=true`, may not be the operator, or may not want to create an account for a
one-off recipient. A link is zero-friction and leaves no account behind. For a recipient who will never
log in again, an account is a worse outcome for privacy and operations, not a better one.

**Over a well-scoped vCard.** A vCard is a frozen file. If the owner fixes a typo, changes a phone
number or moves house, the recipient keeps the old copy, and the owner has no way to correct or revoke
it. A link can be live, can be revoked, and presents the same fields consistently on a phone without the
recipient knowing what a `.vcf` is. It can also be password-protected and expiring, which a file cannot.
For a standing relationship where the contact details change, that is a real advantage.

**The case where it wins:** a non-technical recipient, with no account and no appetite for one, needs a
*current* view of one person's contact details for a bounded period, and the owner wants to be able to
kill it. Examples: a caregiver who needs the current emergency contact and address; a relative who
keeps losing the paper card; a professional relationship where the owner wants the other side to see an
updated business card without publishing it. Even then, the data is about the contact, not the owner,
unless the owner is sharing their own card.

**Why that is still not enough here.** The win is real but narrow, and the failure mode is
disproportionate: a forwarded link or a chat preview can disclose a third party's home address, phone
number and relationships to an unknown audience, and the owner may never know. The existing vCard path
is adequate for a one-time handoff, and a standing share is adequate when the recipient can have an
account. If the maintainer later decides the narrow win is worth the boundary, Appendix A is the only
shape to build.

### Use cases, and what covers them today

| Use case | What the owner wants | Today | Does a public link add enough? |
|---|---|---|---|
| Send a contact to a family member with no account | a one-time copy | single-contact vCard/JSContact export | No. The vCard is offline, field-selected, sensitivity-filtered, has no live endpoint and no token. |
| A relative needs the current phone number, and it changes | a current view | standing share if they have an account; otherwise re-send a vCard | Marginal. The live update is nice, but re-sending a one-contact file is cheap. |
| Emergency contact card for a caregiver | fast access, possibly offline | vCard, printed card, phone's own contact store | No. A link needs a device, a network and a secret; a file or a printed card is better in an emergency. |
| Event or vendor needs one person's details | a one-off handoff | vCard, or a one-time share to an account | No. A vendor should not hold a live link to a contact record. |
| A group of relatives wants the same card | one link for many people | vCard to each, or standing shares to accounts | Convenience, not safety. A group link is a bearer capability the owner cannot track; the owner also cannot tell who forwarded it. |
| Publish the owner's own business card | a public, durable card | a vCard, or a dedicated public-profile page | This is the strongest case, but it is a **different feature**: a public profile of the owner's own data with an explicit allowlist. A token link to a CRM contact is scoped to a record that may also carry private notes and data about other people; a public profile is the safer design. |
| Referral or introduction | pass details along | vCard | No. The recipient imports the file and owns their copy, which is what an introduction means. |

## Options and trade-offs

| Option | Shape | Security impact | Trade-offs | Verdict |
|---|---|---|---|---|
| **1. Reject** | no new surface; account-to-account only | none added; keeps the ADR 0042 boundary | no anonymous live sharing; the narrow case is unsolved | **Recommended.** The existing vCard and standing-share paths cover the common cases. |
| **2. Token only** | unguessable URL, revocable, no expiry or password | high: a permanent bearer capability; forwarded links live forever; indexed/cached copies persist | simplest to build; worst to live with; revocation is the only control and the owner may not know a leak happened | Reject. No expiry means the link is a permanent disclosure unless someone remembers to revoke it. |
| **3. Token + expiry** | link dies at a date/time | medium: bounded exposure; forwarded/previewed copies still escape; expiry must be enforced at read time | needs a cleanup job and a default/max TTL; a short TTL undercuts the "live" benefit | Not sufficient on its own. Acceptable only with the Appendix A controls, and still weaker than Option 4. |
| **4. Token + expiry + password** | optional password, hashed, never in the URL | strongest implementable shape; password defends against accidental link exposure (search, preview, a forwarded link without the password) but not against a recipient who forwards both | password UX for exactly the non-technical recipient the feature targets; hashing is a DoS surface; needs a failure budget and a separate unlock step | **The only option that could be accepted**, and only for one contact, short TTL, default-closed content, under Appendix A. |
| **5. One-time view** | link dies after the first view | strong against a single handoff, but fragile: a chat preview may consume it before the human taps; a reload or a failed page load loses it; a family group cannot use it | best for a secret handoff (a reset code), not for a contact card someone may want to keep or show to a spouse | Reject for this use case. A vCard attachment is a better one-time handoff. |

All five share a property worth stating: **none of them makes the data recallable.** The choice is only
how narrow the window and how high the friction, not whether a copy can escape.

## Threat model for the rejected design

This is the threat model the issue asks for. It is written against the most permissive shape (Option 4,
one contact) so the analysis also covers the weaker options, which fail at least as badly on every row.

| Area | Threat | What a credible design must do | Residual risk |
|---|---|---|---|
| **Token generation, length, storage, revocation** | Guess or brute-force the token; find it in a database dump; replay a revoked link | 32 bytes from `crypto/rand`, base64url; a distinct prefix (for example `mycorrhizal_share_`) so `AuthMiddleware` and the share endpoint cannot accept each other's credentials; SHA-256 hex at rest (high-entropy tokens do not need a slow hash); plaintext returned once; lookup by hash (the token is high-entropy, so a timing side channel is not a practical oracle); `revoked_at` checked on every read; rotate and revoke; a per-user cap on active links; a separate table, not a new `ApiToken` scope (ADR 0030 decision 6's reason: a forgotten rejection at one surface silently grants access) | A leaked link is a bearer credential until revoked. Hashing at rest protects a database dump, not a link pasted into a chat. |
| **Expiry and optional password** | Use a link indefinitely; brute-force the password; use the password as an oracle | `expires_at` mandatory, not nullable; a short default (for example 7 days) and a hard maximum (for example 30); evaluated in the read query with the injected clock, not only by a job; the job reconciles status, audit and notification; password optional, Argon2id (or bcrypt at a cost at least as strong as the user-password policy), per-link salt, never in the URL, submitted in a POST body, constant-time verify; a per-link and per-IP failure budget with backoff; the same response for a wrong password, an unknown token, an expired link and a revoked link | A password sent in the same message as the link adds little. It defends against accidental link exposure, not a recipient who forwards both. Password verification is CPU/memory work on an unauthenticated endpoint: a distributed attacker can burn it. |
| **Content included by default; new content types stay excluded** | A later column, section or entity type is exposed by default | An explicit allowlist view per entity type, never a model struct; a reflection-based field census that fails until every field is classed `exposed` or `withheld` with a reason; no "all sections" default; explicit, non-empty `sections`; unknown or removed tokens narrow, never widen; a new `FieldSections` token is off until a person adds it | The allowlist is only as good as its census. The census must be a real test, not a review note. |
| **`private`/`secret` fields, files, notes, relationships, custom fields** | Sensitive items and third-party data leak | `IncludeSensitive=false` forced, with no request field or query parameter that can turn it on; filter to `normal` in the query for every sensitivity-bearing item (addresses, relationship edges, preferences, custom fields, projected organisations); reclassification removes the item on the next read; notes, relationships, custom fields and media off by default; attachments and files out entirely; a profile photo only if re-encoded and stripped, and even then it is optional | The contact's name, email and phone are the point of the link. Even a "minimal" card discloses a third party. A note or relationship section can disclose other people who never agreed to anything. |
| **Search-engine indexing, referrer leakage, Open Graph previews** | The link is indexed, unfurled or leaked in a `Referer` header | `X-Robots-Tag: noindex, nofollow, noarchive` on the API response and the HTML page; `robots.txt` disallow as an advisory; no Open Graph or Twitter card tags carrying content; no server-side rendering of contact data into the HTML shell; `Referrer-Policy: no-referrer` on the public page (stronger than the app's `strict-origin-when-cross-origin`); a CSP of `default-src 'self'` with no third-party embeds | Link unfurlers and preview bots fetch the URL and may store the result. `noindex` does not stop them. The only robust mitigation is not to have a public link, or to require an explicit user action before revealing content — and even then the bot has already seen that the link exists. |
| **Caching and proxy behaviour** | A browser, service worker, reverse proxy or CDN serves a revoked or expired view | `Cache-Control: no-store`, `Pragma: no-cache`, no `ETag`, no `If-None-Match`; the service worker must not cache the public API; nginx must not cache it; operator docs must say the reverse proxy must not cache it | `no-store` is a request to caches, not an enforcement. A misconfigured proxy or a client-side cache can still retain a copy. |
| **Abuse, enumeration, scraping, denial of service** | Scrape a valid link repeatedly; enumerate tokens; exhaust CPU with password checks; one link starves the API | 256-bit tokens make enumeration infeasible; the same 404/401 for unknown, expired, revoked and wrong-password; a separate rate-limit bucket (as feeds have) so a link cannot starve the web UI on a shared egress IP; per-link and per-IP limits; a bounded password-verification concurrency or semaphore; a response-size cap; no list/search/pagination on the anonymous surface; monitor and cap active links per user | A valid link can be fetched until revoked; rate limiting slows a scraper but does not identify it. An unauthenticated endpoint with password hashing is a new DoS surface by construction. |
| **Audit: who created it, who visited, from where, and retention** | The owner cannot tell who viewed; the operator logs become a PII store | Owner-only audit for create, rotate, revoke and expire; no token, password hash or content in the snapshot; `last_accessed_at` and an access count are defensible; per-visitor identity is not: anonymous means anonymous, and IP logging is unreliable (NAT, VPN) and a privacy liability; if IPs are logged at all, retention and access controls must be explicit; document that the owner cannot see who viewed | "Who visited" cannot be answered honestly. The owner gets a count and a last-seen time, not an identity. That is a product limitation, not a bug. |
| **Deletion and restore of the shared record** | A deleted or trashed contact still answers; a restore silently re-arms the link | Contact delete (single, bulk, merge loser) and trash revoke the link in the same transaction; the read path also requires the live source row, so a missed call fails closed; restore does not re-arm (ADR 0030 decision 6, ADR 0037 decision 3); a recreated contact with the same `vcard_uid` starts with no links; account deletion hard-deletes the link; a scheduled purge removes terminal rows after the retention window | A copy already viewed survives deletion. The read path fails closed, but the disclosure does not undo. |
| **Multi-user instance** | A user creates a link for someone else's data; a share recipient re-shares publicly; an admin reads through a link | Create is scoped by `user_id` at the data-access boundary; the entity is resolved with `user_id = session user` (contact: `vcard_uid` and `user_id`), so a foreign entity is the same 404 as a nonexistent one; there is no recipient and no re-share route; a standing-share recipient cannot mint a public link; `is_admin` grants nothing; the anonymous read route is in the route census and has no authenticated variant | The owner is the only principal, but the data subject is not the owner. Multi-user isolation protects users from each other; it does not protect the contact from the owner's decision. |
| **Legal and privacy copy; the meaning of "read-only"** | The owner thinks "read-only" means "private"; the contact's data is disclosed without a lawful basis; the operator's logs retain the token | Privacy page states that public links exist, that anyone with the link can view until expiry/revocation, that the owner cannot see who viewed, that revoking stops future views but not copies, and that the contact is a third party who did not consent; the create dialog shows the exact projection, the expiry, the password state, and the same warnings; the link is not included in notifications; the owner is told to send the password over a different channel if one is used; a PII-inventory and data-retention-lifecycle entry for the link row | The software cannot supply the data subject's consent or enforce the owner's lawful basis. The copy reduces misunderstanding; it does not remove the disclosure. |

## Security impact

| Property | Impact | Why |
|---|---|---|
| Confidentiality | **High, negative** | A new anonymous read path for third-party PII; a leaked link is a lasting capability; copies cannot be recalled. |
| Integrity | None | The surface is read-only; there is no write, no state change on `GET`, no collaboration. |
| Availability | **Low to medium, negative** | A new unauthenticated endpoint; password verification adds CPU/memory work; a separate rate-limit bucket contains the blast radius but does not remove the surface. |
| Accountability | **Weaker** | Standing shares name a recipient; a public link names no one. The owner gets a last-access time and a count, not an identity. |
| Privacy | **High, negative** | The data subject did not consent and cannot revoke. The owner is the controller; the operator may be a controller or processor on a multi-user instance. |
| Attack surface | **Permanent, negative** | One new unauthenticated route, one new credential type, one new table, one new cleanup job, one new set of headers and tests. |
| Existing guarantees | Mixed | The sensitivity filter still applies, but the "no public links" boundary in ADR 0042 decision 3 is broken; the threat model gains a trust-boundary row; ASVS rows for token storage, URL secrets, caching, anti-automation and data lifecycle need updating. |

The net position: a correctly implemented Option 4 is **securely implementable** in the sense that each
control can be built and tested, but it is not **safe by design**. The residual risks are inherent to a
bearer capability, and they fall on people who are not party to the owner's decision.

## Which option, if any, can be handled securely?

- **Reject (Option 1)** is the only option with no new residual risk. It is secure by construction
  because it adds nothing. Its cost is the narrow use case.
- **Token only (Option 2)** cannot be handled securely enough. A permanent bearer URL for PII, with no
  expiry, is a disclosure waiting for a forward, a backup or a log.
- **Token + expiry (Option 3)** is implementable, but expiry alone does not address previews, forwarding
  or the owner's inability to know who holds the link. It is a necessary control, not a sufficient one.
- **Token + expiry + password (Option 4)** is the only shape that can be handled to an acceptable
  residual risk, and only when it is one contact, short-lived, default-closed, owner-only,
  normal-sensitivity-only, with the Appendix A controls and a completed security review. The password is
  meaningful against accidental exposure, not against a recipient who forwards both. Even then, the
  owner's "read-only" link is a disclosure to an unknown audience, and the data subject has no say.
- **One-time view (Option 5)** is strong for a secret handoff but a poor fit for a contact card: a chat
  preview can consume it, a reload can lose it, and a family group cannot share it. It does not prevent
  the first viewer from copying, so it is a narrower UX rather than a stronger guarantee.

**Conclusion:** no option makes public sharing of a contact record safe for the data subject. Option 4
can be made *defensible* for a narrow, owner-initiated, short-lived, contact-only case. The product need
does not justify the permanent boundary, so this ADR rejects the feature. If the maintainer overrules
that judgment, Option 4 under Appendix A is the only acceptable implementation.

## When this decision would be revisited

A future proposal reopens this ADR only if it brings all of the following:

1. **Evidence of a recurring need** that the existing paths do not serve: not a preference or a parity
   request, but repeated cases where the recipient genuinely cannot have an account (for example an
   operator running `DISABLE_REGISTRATION=true`) and a one-time vCard is insufficient because the data
   must stay current or be revocable.
2. **A scope limited to one contact.** No notes, activities, circles, vaults, account-wide links or
   attachments. Circles are especially out: they disclose other people's names without their consent.
3. **The Appendix A design**, including a mandatory short expiry, an operator-level feature flag that
   defaults to off, a completed security review with the standing-shares review's rigour, and a
   test plan that includes the break-the-code checks.
4. **A named owner for the operational burden:** the cleanup job, retention, PII inventory, audit,
   privacy copy and the re-review gate for any later widening.
5. **A different feature for the "publish my own card" case.** If the real need is the owner's own
   public profile, build a public-profile page with an explicit allowlist of the owner's own data. Do
   not tunnel it through a token that also exposes a CRM contact's private fields.

If those conditions are not met, the answer stays no, and this ADR is the record of why.

## Consequences

- No schema, migration, route, config variable, audit entity, retention variable, UI or test is added by
  this ADR. It is a decision record only.
- The sharing boundary in ADR 0042 decision 3 is unchanged, and the threat model does not gain a new
  trust boundary.
- Users who need to send a contact to someone without an account use the single-contact vCard/JSContact
  export; users who need a live view use a standing share. The documentation should say so where the
  sharing model is described.
- Issue #3147 should be updated so the Monica pattern is recorded as evaluated and rejected, with a
  pointer to this ADR.
- If the decision is reversed, the follow-ups are: a design PR for the Appendix A data model and
  credential; a backend PR for the token, content, headers and rate limits; a web PR for the public page
  and the owner management UI; a security review before any of it ships; and one issue per slice, with
  the security review scheduled first.

## Settled by the maintainer

On 2026-12-06 the maintainer approved the rejection. The decision is final for v1.9.0. Reopening it
requires the conditions in "When this decision would be revisited", not a preference or a parity
request. If it is ever reopened, Appendix A is the design brief and the bar.

## Appendix A — the only acceptable design if the decision is reversed

This appendix exists so a future proposal starts from a bar, not from a blank page. It is a design
brief for Option 4 (token + mandatory expiry + optional password), one contact only.

### A1. Data model

A new `public_share_links` table, one hand-written migration pair, no `AutoMigrate`:

| Column | Notes |
|---|---|
| `id` | UUID primary key, generated in `BeforeCreate` |
| `user_id` | owner; `NOT NULL`; indexed; the only principal |
| `entity_type` | `CHECK (entity_type = 'contact')` in v1; widening is a new ADR |
| `entity_id` | the contact's `vcard_uid` (the stable portable identity, not the integer PK) |
| `sections` | JSON text, `NOT NULL`; explicit, non-empty, validated against `models.FieldSections` |
| `token_hash` | SHA-256 hex of the plaintext token; `NOT NULL`; `UNIQUE`; never serialized |
| `password_hash` | nullable; Argon2id (or the user-password policy's bcrypt cost); never serialized |
| `expires_at` | `NOT NULL`; mandatory; a short default and a hard maximum |
| `revoked_at` | nullable |
| `revoked_reason` | a closed set; nullable |
| `last_accessed_at` | nullable; updated at most once per interval, as feeds do |
| `access_count` | bounded integer; optional; for the owner's list only |
| `created_at`, `updated_at`, `revision` | ADR 0006/0018 |

No `deleted_at`: the row is a credential with a lifecycle, like `Feed`/`ApiToken`. Terminal rows are
purged after a new `PUBLIC_SHARE_LINK_RETENTION_DAYS` (default 30, `0` disables the purge). The table
goes in the PII inventory and the retention lifecycle doc.

### A2. Credential

- `mycorrhizal_share_` + 32 bytes from `crypto/rand`, base64url-encoded, minted like `generateFeedToken`.
- The plaintext appears once in the create/rotate response, as the full URL. Only the SHA-256 hex is
  stored.
- The prefix reserves a separate credential space: `AuthMiddleware` rejects it on every authenticated
  route, and the public route accepts only this prefix and only its own table. Do **not** add a new
  `ApiToken.Scope`; a scope forgotten at one surface is a silent grant, which is why feeds use a
  separate table (ADR 0030 decision 6).
- The link is `FRONTEND_URL` + a public route (when `FRONTEND_URL` is `*`, return the path and query
  only and let the client prefix its own origin, as feeds do). Prefer a token in the **query string**
  over a path segment, because `LoggingMiddleware` redacts query values (`logger.RedactQueryValues`) and
  logs the path verbatim; a path token needs a new redaction rule and a test. The proxy access log is
  outside the app's control either way; the operator docs must say so.
- Preferred flow: the page reads the token once, exchanges it at `POST /api/v1/public-shares/session`
  for a short-lived `Secure; HttpOnly; SameSite=Strict` cookie scoped to the public route, then drops
  the token from the visible URL. The token is used only for the exchange, never for the content
  request. The exchange is rate-limited and returns the same 404/401 shape as every other miss.
- Revoke, rotate, and revoke-all; a per-user cap (for example 20 active links); account-takeover
  responses revoke public links too, next to feeds and API tokens.

### A3. Content

- One contact. The projection is the neutral `Card` through the same exporter the one-time share and
  vCard export use, with an explicit allowlist view and a field census.
- `IncludeSensitive` forced to `false`; no request field or query parameter can change it. Filter to
  `normal` in the query for every sensitivity-bearing item. A reclassification removes the item on the
  next read.
- Default sections: identity (name, nickname) + `emails` + `phones`. Everything else off. Explicit
  opt-in for `addresses`, `organizations`, `anniversaries`, `online_services`, `links`, `keywords`,
  `languages`, `speak_to_as`. **Off and not offerable in v1:** `notes`, `related_to`, `custom_fields`,
  `personal_info`, `media`, `members`. Notes and relationships can disclose other people; custom fields
  can hold anything; `personal_info` is where the most sensitive free text lives.
- No attachments, no files, no gallery, no note/activity timeline. A profile photo only if re-encoded
  and stripped (the existing image pipeline), and even then it is optional.
- The create dialog previews the exact projection, not a generic contact card.
- A test adds a new `FieldSections` token and asserts it is absent from the public projection until a
  person adds it; a test flips every sensitivity-bearing item to `private`/`secret` and asserts absence
  in the body and in every serialization.

### A4. Expiry, password and revocation

- `expires_at` is mandatory. Default 7 days; maximum 30. The read query evaluates
  `revoked_at IS NULL AND expires_at > now` with the injected clock, so a stalled job cannot extend
  access. The job reconciles status, audit and notification, and purges terminal rows after retention.
- Password optional. Argon2id with per-link salt and parameters tuned to the deployment; never in the
  URL; submitted in a `POST` body; constant-time verify; a per-link and per-IP failure budget with
  exponential backoff; the same response for a wrong password, an unknown token, an expired link and a
  revoked link. The UI recommends sending the password through a different channel and says plainly
  that a password sent in the same message as the link adds little.
- Revocation is immediate on the next request. It stops future reads; it does not recall copies. The
  owner UI says so.

### A5. Headers and caching

- `Cache-Control: no-store`, `Pragma: no-cache`, no `ETag`, no `If-None-Match`.
- `X-Robots-Tag: noindex, nofollow, noarchive` on the API response and the HTML page; `robots.txt`
  disallow as an advisory.
- `Referrer-Policy: no-referrer` on the public page; the app's default `strict-origin-when-cross-origin`
  is not enough for a URL that carries a secret.
- `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `frame-ancestors 'none'`, a
  `default-src 'self'` CSP with no third-party embeds, and `Permissions-Policy` as the app already sets.
- No Open Graph or Twitter card content. No server-side rendering of contact data into `index.html`.
- The service worker must not cache the public API or the public page's data. The public route must be
  outside the authenticated app shell's data fetches; the shell itself is static and safe to cache.

### A6. Rate limits and anti-automation

- A dedicated `PublicShareRateLimitMiddleware` on its own `IPRateLimiter` bucket, separate from the API,
  auth and feed buckets, so a link cannot starve the web UI on a shared egress IP.
- Per-IP (for example 10/minute, burst 20) and per-link (for example 60/hour) limits.
- Password verification guarded by a semaphore or a bounded worker so a distributed attacker cannot
  exhaust CPU/memory; a per-link failure budget with backoff; a global alert on a spike.
- A per-user cap on active links; a maximum link lifetime; a response-size cap; no list, search or
  pagination on the anonymous surface.

### A7. Audit, deletion and multi-user

- Owner-only audit for create, rotate, revoke and expire. Snapshots carry the link id and metadata, never
  the token, password hash or contact content.
- `last_accessed_at` and `access_count` only. No per-visitor identity; no IP by default. If an operator
  wants IP-level access logs, that is a documented deployment choice with its own retention, not an app
  feature.
- Contact delete (single, bulk, merge loser) and trash revoke in the same transaction; the read path
  requires the live source row; restore does not re-arm; a recreated contact with the same `vcard_uid`
  starts with no links; account deletion hard-deletes links.
- Create is scoped by `user_id`; a foreign entity is the same 404 as a nonexistent one. No re-share: a
  standing-share recipient cannot mint a public link. `is_admin` grants nothing.
- The anonymous route joins the route census, the authorization matrix (anonymous class), the
  credentials matrix (a public-share token is 401/404 everywhere else; a JWT/API token/feed token is 404
  on it), and the outward census. A source-level test fails if any other code reads
  `public_share_links`.

### A8. Operator control and copy

- `PUBLIC_SHARE_LINKS_ENABLED` (default **false**). When false, the route is a bare 404 (not a 403) and
  the UI is hidden, so an operator who does not want the surface cannot have it. The setting is
  documented in `docs/configuration-reference.md`.
- Privacy page: public links exist; anyone with the link can view until expiry/revocation; the owner
  cannot see who viewed; revoking stops future views, not copies; the contact is a third party who did
  not consent; the owner is responsible for having a lawful basis and for sending a password out of
  band.
- Create dialog: the exact projection, the expiry, the password state, "anyone with this link can
  view", "you cannot see who viewed it", and a "revoke" action. The link is never put in a notification.
- A security review at the standard of `docs/security/standing-shares-review.md`, re-run as a code
  review when the backend lands, and re-run before any widening (another entity type, another section,
  a longer expiry, attachments, `include_sensitive`, or re-sharing).

### A9. Test plan (the contract)

At minimum: anonymous/owner/other-user/admin matrix; the identical-404 matrix for unknown, expired,
revoked, wrong-password and deleted-entity; token hashing and credential-space separation; expiry
effective without the job; revoke on delete/trash and no re-arm on restore; recreated contact does not
inherit; sensitivity absence for every item type; the field census and the new-section test; the
headers (`no-store`, `noindex`, `no-referrer`); the rate limits and the password failure budget; the
service-worker exclusion; the audit rows and the absence of content/token in them; the purge and
retention; the route and credential matrices; and the break-the-code checks (drop `expires_at`, drop
`revoked_at`, drop `user_id`, force `IncludeSensitive=true`, skip a revoke on delete, return `403`
instead of `404`).
