package com.mycorrhizal.crm.domain.compat

import com.mycorrhizal.crm.model.AppVersion

/**
 * The v1.0.0 baseline floor shared by every baseline [ServerFeature] and by the
 * "server too old" gate ([ServerCapabilities.isServerSupported]). Matches the
 * backend's migration floor: the oldest server this app will talk to. Raised
 * from v0.6.0 at the 1.0.0 major release (issue #1170).
 */
private val SERVER_BASELINE: AppVersion = AppVersion(1, 0, 0)

/**
 * The exhaustive registry of server-backed capabilities this app can present
 * to a user, each with the oldest server release that provides it (issue #692).
 *
 * This is the "feature → minServerVersion" map the issue calls for. It is the
 * single place a floor lives for a UI surface: a screen that offers a
 * capability checks [ServerCapabilities.isSupported] against the server version
 * the session fetched from /health (once per session, issue #528) and hides or
 * disables the entry point when the connected server predates [minServerVersion].
 *
 * ## How a floor is chosen
 *
 * A floor is the FIRST server release whose route table shipped the endpoints a
 * capability needs — derived from the git tags rather than invented. The whole
 * authenticated surface shares one baseline,
 * [ServerCapabilities.MIN_SUPPORTED_SERVER_VERSION] (v1.0.0): a server below the
 * baseline is refused outright (the "server too old" gate), and every
 * capability that exists at all ships by the baseline, so a supported server
 * provides everything.
 *
 * The per-capability floors from v0.6.x to v0.6.10 below are historical: each names the v0.x
 * release whose route table first shipped the endpoints (e.g. /admin/system-events* in v0.6.2,
 * /audit/export in v0.6.1, device grants in v0.6.10). Every one of them is below the v1.0.0
 * baseline, so the baseline gate dominates and none of them hides anything on a supported
 * server. A capability added after v1.0.0 gets a floor above the baseline, which is the only
 * case [ServerCapabilities.isSupported] can act on: CARDDAV_SYNC_SCOPE (v1.6.0, issue #3900)
 * first, then SHARE_GRANTS, ENTITIES and IMPORT_RUN_REPORT (v1.7.0, issue #2527),
 * IMPORT_ROW_EDITS (v1.7.0, issue #2551) and CARD_LIST_SUMMARY (v1.7.0, issue #2786), then
 * IMPORT_ROW_DATE_EDITS (v1.8.0, issue #2720), then MCP_CALLS, CUSTOM_FIELD_LIFECYCLE,
 * BIRTHDAY_FILTER and MARKDOWN_EXPORT (v1.9.0), then HOUSEHOLD_ADDRESS_APPLY,
 * OCCASION_EVENT_LIST_ATTENDEES and SELF_CONTACT_CLEAR (v1.10.0). FEEDS (v1.3.0, issue
 * #3902) and TIME_FORMAT (v1.5.0, issue #4442) predate the later floors but were added to the
 * client afterwards.
 *
 * ## Adding an endpoint (issue #3714)
 *
 * A new endpoint in `ApiClient.kt` needs a floor here, or a written reason it needs none.
 * `ServerFeatureEndpointFloorTest` (`:core:domain`) fails until the endpoint is classified in
 * `src/test/resources/endpoint-floors/classified-since-v1.8.0.txt` as `FEATURE <this enum's name>`
 * or `ALLOW <reason>`; its failure message prints the line to add. It cannot see a new query
 * parameter or changed semantics on a route the app already called (`DELETE /field-definitions/{id}`
 * retiring instead of deleting is the example), so gate those by hand and pin them in
 * `OldServerCompatibilityTest` (`:app`), which resolves a v1.8.2 `/health` through the real
 * client and view model into the real screens.
 *
 * Raising a floor (moving a capability onto a newer server) is a MAINT-02
 * breaking-change event and needs a recorded rationale, exactly like the
 * server-side MIN_CLIENT_VERSION floor (docs/client-compatibility-policy.md).
 *
 * Entry points whose capability is baseline-floored are NOT individually
 * gated in their screens: the "server too old" gate above the whole tree makes
 * those checks tautological, and gating them would be dead code. This registry
 * still lists them so the map is complete and a future floor raise on any of
 * them is a data-only change.
 */
enum class ServerFeature(val minServerVersion: AppVersion) {
    // --- The v1.0.0 baseline (the oldest server this app will talk to) ---

    /** Contact list/detail/create/edit/delete and the flat list contract. */
    CONTACTS(SERVER_BASELINE),

    /** Per-contact activity timeline (list/create/edit/delete). */
    CONTACT_ACTIVITIES(SERVER_BASELINE),

    /** Per-contact notes timeline (list/create/edit/delete). */
    CONTACT_NOTES(SERVER_BASELINE),

    /** Per-contact reminders (list/create/edit/delete/complete). */
    CONTACT_REMINDERS(SERVER_BASELINE),

    /** Relationship edges between contacts. */
    CONTACT_RELATIONSHIPS(SERVER_BASELINE),

    /** Cadence policies / overdue reach-outs. */
    CONTACT_CADENCE(SERVER_BASELINE),

    /** Occasion events + attendee/RSVP tracking (ADR 0026, issue #1228). */
    OCCASIONS(SERVER_BASELINE),

    /** Life events on a contact. */
    CONTACT_LIFE_EVENTS(SERVER_BASELINE),

    /** Gift ideas on a contact. */
    CONTACT_GIFTS(SERVER_BASELINE),

    /** Contact preferences. */
    CONTACT_PREFERENCES(SERVER_BASELINE),

    /** Conversation agenda. */
    CONTACT_CONVERSATION_AGENDA(SERVER_BASELINE),

    /** The prep-view briefing (GET /contacts/:id/briefing). */
    CONTACT_PREP(SERVER_BASELINE),

    /** Contact attachments (list/download/upload). */
    CONTACT_ATTACHMENTS(SERVER_BASELINE),

    /** Contact merge (preview + commit). */
    CONTACT_MERGE(SERVER_BASELINE),

    /** Contact shares inbox/outbox + recipient directory. */
    CONTACT_SHARES(SERVER_BASELINE),

    /** Contact network graph from a contact. */
    CONTACT_NETWORK(SERVER_BASELINE),

    /** The top-level network graph. */
    NETWORK(SERVER_BASELINE),

    /** Dashboard composite (birthdays, reminders, cadence, reach-out). */
    DASHBOARD(SERVER_BASELINE),

    /** Activities inbox (drawer "activities"). */
    ACTIVITIES_INBOX(SERVER_BASELINE),

    /** Notes inbox (drawer "notes"). */
    NOTES_INBOX(SERVER_BASELINE),

    /** Circles + members. */
    CIRCLES(SERVER_BASELINE),

    /** Tags. */
    TAGS(SERVER_BASELINE),

    /** Households + members + address suggestions. */
    HOUSEHOLDS(SERVER_BASELINE),

    /** Audit log view + undo. */
    AUDIT_LOG(SERVER_BASELINE),

    /** Data review: relationship/address suggestions + scan/apply. */
    DATA_REVIEW(SERVER_BASELINE),

    /** Dataset export (CSV / vCard 3+4 / JSContact). */
    DATASET_EXPORT(SERVER_BASELINE),

    /** Import (device contacts, vCard file, records). */
    IMPORT(SERVER_BASELINE),

    /** Two-factor status/setup/confirm/disable/recovery + the 2FA login step. */
    TWO_FACTOR(SERVER_BASELINE),

    /** Webhooks + deliveries + test. */
    WEBHOOKS(SERVER_BASELINE),

    /** Notification channel (ntfy/Gotify) configuration + test. */
    NOTIFICATION_CHANNELS(SERVER_BASELINE),

    /** API token create/list/revoke. */
    API_TOKENS(SERVER_BASELINE),

    /** Immich configuration + people. */
    IMMICH(SERVER_BASELINE),

    /** Admin user management. */
    ADMIN_USERS(SERVER_BASELINE),

    // --- Capabilities whose endpoints shipped after v0.6.0 ---

    /** Admin system events / subsystem health / error aggregation (v0.6.2+). */
    SYSTEM_EVENTS(AppVersion(0, 6, 2)),

    /** Audit-log CSV export (v0.6.1+). */
    AUDIT_EXPORT(AppVersion(0, 6, 1)),

    /** API-token rotation + revoke-all (v0.6.1+). */
    API_TOKENS_ADVANCED(AppVersion(0, 6, 1)),

    /**
     * Explicit app-password scopes: `scopes` on POST /api-tokens (issue #2010; first shipped in
     * v1.5.1). Below this floor the app must send the legacy `scope` field instead — a pre-1.5.1
     * server ignores unknown JSON, so sending only `scopes` would silently mint a full-access
     * token (issue #2887).
     */
    API_TOKEN_SCOPES(AppVersion(1, 5, 1)),

    /**
     * Allow or disallow CardDAV/CalDAV sign-in with the account password:
     * `PATCH /users/dav-password-policy` (issue #2010; first shipped in v1.5.1).
     * Gates Settings > Account's DAV password switch; the embedded (on-device)
     * server serves no CardDAV, so that screen hides the row there too.
     */
    DAV_PASSWORD_POLICY(AppVersion(1, 5, 1)),

    /** Biometric device-grant sign-in: enroll/exchange/revoke (v0.6.10+). */
    DEVICE_GRANT_SIGNIN(AppVersion(0, 6, 10)),

    /**
     * The user's CardDAV sync scope: `GET` / `PUT /users/me/carddav-sync-scope` and
     * `POST /users/me/carddav-sync-scope/preview` (ADR 0041, #1993; first shipped in the v1.6.0
     * release). Gates Settings > Integrations' CardDAV sync scope row; CardDAV is only served
     * when the operator enabled it, so the row also checks the `carddav` capability.
     */
    CARDDAV_SYNC_SCOPE(AppVersion(1, 6, 0)),

    // --- Capabilities whose endpoints shipped AFTER the v1.6.0 release (issue #2527) ---
    // None of these routes is in the v1.6.0 route table (`git show v1.6.0:backend/routes/routes.go`);
    // each landed on main on 2026-11-07..10, so the first release carrying them is v1.7.0.

    /**
     * Standing share grants: `/share-grants*` (ADR 0042, #2290; first in main 2026-11-07, after
     * v1.6.0). Gates the Shared with me / by me links on the Shares screen and the pending
     * badge's request, the Keep sharing mode on Share contact, and the Share action on notes,
     * activities and circles. The Shares drawer entry itself is the one-time contact-share
     * inbox (a baseline capability) and stays.
     */
    SHARE_GRANTS(AppVersion(1, 7, 0)),

    /**
     * Reusable entities (organisations, places, pets): `/entities*`, `/entities/from-contacts`,
     * `/entities/suggestions*` and the entity trash listing `GET /trash/entities` (ADR 0043,
     * #2296/#2446; first in main 2026-11-07..10, after v1.6.0). Gates the Entities screens and
     * every entry point to them, the entity overlay on the network graph, the entity Trash
     * section and the non-contact custom-field targets.
     */
    ENTITIES(AppVersion(1, 7, 0)),

    /**
     * The persisted per-row import-run report: `GET /contacts/import/history/:id` and the
     * `issue_count` on history rows (#2463; first in main 2026-11-10, after v1.6.0). Gates the
     * "View report" link on Import history.
     */
    IMPORT_RUN_REPORT(AppVersion(1, 7, 0)),

    /**
     * Per-row fixes on the import confirm endpoints: the `row_edits` request field (#2186; first
     * in main 2026-11-10, after v1.6.0). A v1.6.x server ignores the unknown field, and its
     * confirm step creates the ORIGINAL row whenever the action is `add`, so a user's fix would
     * be silently dropped and the invalid contact imported. Gates the "Fix this row" form in
     * the shared import review step (CSV, VCF and device contacts); against an older server
     * errored rows stay skip-only.
     */
    IMPORT_ROW_EDITS(AppVersion(1, 7, 0)),

    /**
     * The card-list summary: `GET /occasion-obligations/card-list/summary` (#2786; first in main
     * 2026-11-19, after v1.6.0). Gates the "N recipients; M skipped" line above the card-list
     * share on the Occasions screen; the CSV share itself is older and stays on a v1.6.x server.
     */
    CARD_LIST_SUMMARY(AppVersion(1, 7, 0)),

    /**
     * Birthday/anniversary repairs in the import review: the `birthday` and `anniversary` fields of
     * a `row_edits` entry (#2720; first in the v1.8.0 release, after v1.7.0). A v1.7.x server
     * ignores the unknown fields, so a repaired date would be silently dropped while the row still
     * imports without it. Gates the date rows in the shared import review's fix form (CSV, VCF and
     * device contacts); against an older server a dropped date stays a warning only.
     */
    IMPORT_ROW_DATE_EDITS(AppVersion(1, 8, 0)),

    /**
     * The caller's MCP call history: `GET /mcp-calls[/{id}]` (#3351, ADR 0047; first in the v1.9.0
     * release, after v1.8.0). Gates Settings > Account > Assistant activity; the embedded
     * (on-device) server does not serve it either, so that screen is also hidden there.
     */
    MCP_CALLS(AppVersion(1, 9, 0)),

    /**
     * The custom-field lifecycle (ADR 0046; first in the v1.9.0 release, after v1.8.0):
     * `DELETE /field-definitions/{id}` RETIRES the definition and keeps its values. A v1.8.x
     * server answers the same call with a hard delete that cascades to every saved value, so the
     * edit form's Retire button and dialog (which promise the values are kept and restorable) fall
     * back to the v1.8 "Delete custom field" wording that warns the values go. Restore, purge and
     * migrate are reachable only from a v1.9.0 server's own responses (the retired list and the
     * guarded-edit refusal), so they need no separate gate.
     */
    CUSTOM_FIELD_LIFECYCLE(AppVersion(1, 9, 0)),

    /**
     * Private Atom feed management: `/feeds*` (ADR 0030; first shipped in the v1.3.0 release).
     * Gates Settings > Integrations' Feeds row and screen; the embedded on-device server
     * serves no outbound feeds, so that row is hidden there too.
     */
    FEEDS(AppVersion(1, 3, 0)),

    /**
     * The account's 12/24-hour preference: `PATCH /users/time-format` and `time_format` on the
     * profile (#1830; first shipped in the v1.5.0 release). Gates Settings > Appearance's Time
     * format choice; without it times follow the device.
     */
    TIME_FORMAT(AppVersion(1, 5, 0)),

    /**
     * The user's birthday circle filter (#3441; first in the v1.9.0 release, after v1.8.0):
     * `GET` / `PUT /users/me/birthday-filter`. Gates Settings > Tracking & notifications'
     * Birthday reminders row; a v1.8.x server has no such route. The on-device server serves
     * both routes too, so it shows the row.
     */
    BIRTHDAY_FILTER(AppVersion(1, 9, 0)),

    /**
     * One contact as a Markdown document: `GET /contacts/{id}/export.md` (#3154, #3358; first in
     * the v1.9.0 release, after v1.8.0). Gates the "Share as Markdown" / "Save as Markdown" items
     * in the contact's Export submenu; a v1.8.x server would answer 404.
     *
     * Notification delivery health (`GET /notifications/health`, #3157) needs no entry: the
     * section loads lazily and stays hidden when the call fails, so a v1.8.x server degrades on
     * its own.
     */
    MARKDOWN_EXPORT(AppVersion(1, 9, 0)),

    /**
     * Copy a household's stored address onto its current members:
     * `POST /households/{id}/apply-address` (ADR 0051, #3851/#3853; first in the v1.10.0 release,
     * after v1.9.0). Gates the household detail screen's "Apply address to members" action; a
     * v1.9.x server has no such route.
     */
    HOUSEHOLD_ADDRESS_APPLY(AppVersion(1, 10, 0)),

    /**
     * Occasion-event list attendee expansion: `GET /occasion-events?include=attendees` (ADR 0048;
     * first in the v1.10.0 release, after v1.9.x). Gates the Android list refresh asking for
     * attendee rosters to mirror offline; a v1.9.x server ignores the parameter and returns
     * events without attendees, so the client records attendee offline support as unavailable
     * and the detail screen says attendees need a connection.
     */
    OCCASION_EVENT_LIST_ATTENDEES(AppVersion(1, 10, 0)),

    /**
     * A cleared self contact stays cleared (#3987; first in the v1.10.0 release, after v1.9.x).
     * The route is older, but up to v1.9.2 the next `GET /users/me` creates a new contact and
     * marks it, so Settings > Account offers Clear only from this floor, and does not add a
     * profile read below it. The embedded (on-device) server ships with the app and has the fix.
     */
    SELF_CONTACT_CLEAR(AppVersion(1, 10, 0)),

    /**
     * A session knows its device grant, so revoking sessions also turns off biometric sign-in,
     * and revoking a grant signs out its sessions (#4021, #4049; first in the v1.10.0 release,
     * after v1.9.x). Gates the Active sessions and Enrolled devices dialogs that say so: a v1.9.x
     * server does neither. Unlike a hidden entry point, this wording must not fail open on an
     * unknown server version. The link call itself needs no gate: a 404 is ignored.
     */
    SESSION_DEVICE_GRANT_REVOKE(AppVersion(1, 10, 0))
}
