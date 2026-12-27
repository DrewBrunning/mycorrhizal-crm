# Architecture Decision Records

Decisions that materially shaped the codebase and would be costly to reverse, recorded as they were
made. The original planning documents they superseded lived in `docs/fork-plan/`; the working
ticket backlog moved to GitHub Issues.

| ADR | Title | Status |
|---|---|---|
| [0001](0001-neutral-hub-and-spoke-contact-model.md) | Neutral hub-and-spoke contact model | accepted |
| [0002](0002-correspondence-table-locked-oracle.md) | Correspondence table as the locked mapping oracle | accepted |
| [0003](0003-golden-fixtures-external-test-oracle.md) | Golden fixtures as the external test oracle | accepted |
| [0004](0004-soft-vs-hard-delete-semantics.md) | Soft vs hard delete semantics | accepted |
| [0005](0005-operational-event-model.md) | Operational-event model, separate from the audit trail | accepted |
| [0006](0006-revision-token-schema.md) | Monotonic per-row revision tokens | accepted |
| [0007](0007-source-import-mapping.md) | Source imports: Meerkat direct-DB + Monica snapshot over one shared mapping framework | accepted |
| [0008](0008-conditional-write-enforcement.md) | REST conditional-write enforcement (If-Match / optimistic concurrency) | accepted |
| [0009](0009-rest-conflict-policy.md) | REST write-conflict policy (reject-and-return, per entity shape) | accepted |
| [0010](0010-idempotency-keys.md) | One idempotency mechanism — a client-supplied `Idempotency-Key` | accepted |
| [0011](0011-scheduled-job-catchup.md) | Scheduled-job catch-up semantics — fire missed occurrences once, de-duplicated | accepted |
| [0012](0012-canonical-database-invariants.md) | Canonical database invariants | accepted |
| [0013](0013-outbound-retry-safety-and-terminal-failures.md) | Outbound retry safety and permanent-failure terminal state | accepted |
| [0014](0014-local-app-lock-and-biometric-resume.md) | Local app lock and biometric resume (Android) | accepted |
| [0015](0015-temporal-semantics.md) | Temporal semantics — instants, calendar dates, partial dates, and the one wall clock | accepted |
| [0016](0016-unicode-normalization-and-search-semantics.md) | Unicode normalization and search semantics | accepted |
| [0017](0017-server-side-session-store.md) | Server-side session records — per-device revocation and idle timeout | accepted |
| [0018](0018-atomic-revision-compare-and-swap.md) | Atomic revision compare-and-swap for concurrent writes | accepted |
| [0019](0019-android-sms-capture-reconciliation.md) | Android SMS capture reconciliation — accept the broadcast-only gap, target an `_id` cursor | accepted |
| [0020](0020-self-service-account-deletion.md) | Self-service account deletion | accepted |
| [0021](0021-release-validation-composition.md) | Release validation by composition, not cross-run polling | proposed |
| [0022](0022-distribution-variants.md) | Distribution variants — obtainium, foss, and play | accepted |
| [0023](0023-relationship-health-score.md) | Relationship health score (facets, weights, thresholds) | accepted |
| [0024](0024-occasions.md) | Occasions — recurring card/gift/invite obligations | accepted |
| [0025](0025-temporal-periods.md) | Temporal periods — start/end ranges for addresses and employment | accepted |
| [0026](0026-occasions-events.md) | Occasions — event planning & RSVP tracking | accepted |
| [0027](0027-data-decay.md) | Data decay — periodic reminders to verify contact info is still current | accepted |
| [0028](0028-local-only-android-mode-and-server-profiles.md) | Local-only Android mode and server profiles | accepted |
| [0029](0029-deep-links.md) | Deep links — a custom `mycorrhizal://` scheme with a closed, navigation-only route set | accepted |
| [0030](0030-feeds-atom-emission.md) | Feeds — private Atom emission; consumption deferred; no ActivityPub | accepted |
| [0031](0031-contact-map-provider-and-geocoding.md) | Contact Map — provider-agnostic engine, tile-source configuration, and in-scope geocoding | accepted |
| [0032](0032-mcp-server.md) | MCP server — streamable-HTTP, read-only high-level tools, opt-in sensitivity | accepted |
| [0033](0033-geopulse-location-correlation.md) | GeoPulse location-history correlation — on-demand lookup, no schema change to Activity | accepted |
| [0034](0034-android-passkeys.md) | Android passkeys — native Credential Manager, an operator opt-in gated on Digital Asset Links | accepted |
| [0035](0035-service-boundary-and-delete-cascade-registry.md) | Controller-to-service boundary and a declarative delete-cascade registry | accepted |
| [0036](0036-app-password-scopes.md) | App-password scopes and the CardDAV/CalDAV account-password policy | accepted |
| [0037](0037-contact-trash-and-restore.md) | Contact trash — restore from a deletion snapshot | accepted |
| [0038](0038-error-reason-codes.md) | Error reason codes — `reason_code` / `reason_params` | accepted |
| [0039](0039-circle-metadata-and-aggregate-timeline.md) | Circle description/colour and the aggregate circle timeline | accepted |
| [0040](0040-images-for-contacts-notes-and-activities.md) | Images for contacts, notes and activities — per-owner tables by composition, pure-Go re-encode | accepted |
| [0041](0041-carddav-sync-scope.md) | CardDAV sync scope by circle — one filtered address book | accepted |
| [0042](0042-standing-shares.md) | Standing shares — read-only live grants (`ShareGrant`) | accepted |
| [0043](0043-reusable-entities.md) | Reusable entities — organisations, places, pets | accepted |
| [0044](0044-passwordless-passkeys.md) | Passwordless passkeys — a discoverable credential is a first factor | accepted |
| [0045](0045-public-share-links.md) | Public read-only share links — reject the general capability | accepted (decision: reject) |
| [0046](0046-custom-field-schema-lifecycle.md) | Custom-field schema lifecycle — retire, guarded edits, and no silent data loss | accepted |
| [0047](0047-mcp-write-surface-and-agent-audit.md) | MCP write surface and agent audit | accepted |
| [0048](0048-android-offline-reads-notes-occasions-gifts.md) | Android offline reads for notes, occasions and gifts | accepted |
| [0049](0049-desktop-client.md) | Desktop client — do not build one now; document the PWA and CardDAV paths | accepted |
| [0050](0050-information-architecture.md) | Information architecture — a Contacts view switcher, one Groups destination, no new task surfaces | accepted |
| [0051](0051-households-stay-separate-and-address-write-through.md) | Households stay separate from Circles; household address applied to members only by an explicit, previewed action | accepted |
| [0052](0052-android-optimistic-display-and-offline-write-queue.md) | Android optimistic display and an offline write queue — phase 1 (queued creates for notes and activities); phases 2 and 3 are directions only | accepted (phase 1) |
| [0053](0053-moving-an-account-between-servers.md) | Moving an account between servers — one bundle, carried by the client | accepted |
