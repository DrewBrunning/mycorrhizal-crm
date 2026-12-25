package routes

// TestConditionalWriteMatrix is CON-02 (issue #457): the exhaustive proof that
// the CON-01 optimistic-concurrency check (issue #456, ADR 0008) is wired into
// every write path that carries a revision token, and that a new mutation route
// cannot be added without a deliberate decision about whether it needs one.
//
// It mirrors TestAuthorizationMatrix's #371 shape: every mutating route
// (POST/PUT/PATCH/DELETE) enumerated from the live router must appear in the
// declared table below in exactly one of two buckets —
//
//   - cwEnforced  — a conditional single-row replace/delete on one of ADR
//     0006's five revision-bearing entities (Contact, Note, Activity,
//     LifeEvent, Reminder). A stale If-Match MUST be rejected with 412 and the
//     row MUST be left byte-identical.
//   - cwExempt    — everything else, each with a short recorded reason
//     (creates have no prior revision, state toggles are out of ADR 0008's
//     scope, non-revisioned entities have no token, DAV has its own If-Match
//     path, …).
//
// A registered route missing from the table fails the completeness check; a
// table row with no registered route fails as stale. So a newly added
// `PUT /api/v1/somethings/:id` on a revision-bearing entity that forgets the
// check lands with no row and turns this test red — the "produces confidence
// without protection" failure mode the ticket calls out.
//
// Real migrated schema via dbtest (CLAUDE.md backend trap #1), never
// AutoMigrate.

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
	"gorm.io/gorm/logger"
)

type cwClass int

const (
	cwEnforced cwClass = iota
	cwExempt
)

// cwRow is one declared conditional-write classification. For cwEnforced rows,
// probe is the concrete owner-resource path and body builds a minimally-valid
// request body (nil for DELETE). For cwExempt rows, reason records why the
// route needs no conditional-write check.
type cwRow struct {
	class  cwClass
	reason string
	probe  string
	body   func() any
}

// Short, grouped exemption reasons — a route is one of these or it is enforced.
const (
	reasonCreate       = "create: mints a new row, no prior revision to be stale against (retry-safety is CON-04/#459)"
	reasonToggle       = "state toggle on a revision-bearing entity — deliberately out of ADR 0008's scope (no body to conflict over, effectively idempotent)"
	reasonNonRevision  = "entity has no revision column (ADR 0006 excludes it): edge/join rows, per-user config, bounded lists a client re-pulls wholesale"
	reasonMembership   = "membership/join sub-resource add/remove — hard-delete rows, no per-row version token (ADR 0006)"
	reasonCollectionOp = "collection-level operation (bulk / merge / import / suggestion accept-dismiss / apply) — not a single-row conditional replace"
	reasonIntegration  = "per-user integration config or contact link/unlink — no revision column, last-writer-wins on the caller's own settings"
	reasonAction       = "per-row action endpoint on a non-revisioned surface (undo / rotate / test / sync / discuss / accept / dismiss / restore)"
	reasonAuth         = "authentication / account endpoint — no domain row with a revision"
	reasonAdmin        = "admin endpoint — operates on users/system, not a revision-bearing domain row"
	reasonMCPReadOnly  = "MCP JSON-RPC endpoint (ADR 0032/0047) — the conditional write is the update tools' own if_match input (shared services.CheckIfMatch), not an If-Match header on POST /mcp; pinned by controllers/mcp_contact_write_test.go and controllers/mcp_note_activity_write_test.go"
	reasonDavProtocol  = "CardDAV/CalDAV protocol handler — keeps its own If-Match path (carddav/backend.go), covered by carddav tests"
)

// buildCWTable declares one row per mutating route. Keyed by "METHOD /path".
func buildCWTable(s seeded) map[string]cwRow {
	contact := s.contact
	uid := s.contactUID
	contactIDNum, _ := strconv.ParseUint(contact, 10, 64)
	contactID := uint(contactIDNum)

	enforced := func(probe string, body func() any) cwRow {
		return cwRow{class: cwEnforced, probe: probe, body: body}
	}
	exempt := func(reason string) cwRow { return cwRow{class: cwExempt, reason: reason} }

	contactBody := func() any {
		return models.ContactRecordInput{Card: contactmodel.Card{
			Name: &contactmodel.Name{Components: []contactmodel.NameComponent{{Kind: "given", Value: "Stale Probe"}}},
		}}
	}
	noteBody := func() any {
		return models.NoteInput{Content: "stale probe", Date: time.Now()}
	}
	activityBody := func() any {
		return models.ActivityInput{Title: "stale probe", Date: time.Now()}
	}
	lifeEventBody := func() any {
		return models.LifeEventInput{EntityID: uid, Type: models.LifeEventTypeMoved, Source: models.LifeEventSourceUser}
	}
	entityBody := func() any { return models.EntityInput{Name: "stale probe"} }
	entityLinkBody := func() any { return models.ContactEntityLinkInput{Role: "owner"} }
	mainImageBody := func() any { return map[string]any{"image_id": 1} }
	reminderBody := func() any {
		return models.Reminder{Message: "stale probe", RemindAt: time.Now().Add(24 * time.Hour), Recurrence: "once", ContactID: &contactID}
	}

	return map[string]cwRow{
		// === CON-01 enforced: PUT/DELETE on the five revision-bearing entities ===
		"PUT /api/v1/contacts/:id":                         enforced("/api/v1/contacts/"+contact, contactBody),
		"DELETE /api/v1/contacts/:id":                      enforced("/api/v1/contacts/"+contact, nil),
		"PUT /api/v1/notes/:id":                            enforced("/api/v1/notes/"+s.note, noteBody),
		"DELETE /api/v1/notes/:id":                         enforced("/api/v1/notes/"+s.note, nil),
		"PUT /api/v1/activities/:id":                       enforced("/api/v1/activities/"+s.activity, activityBody),
		"DELETE /api/v1/activities/:id":                    enforced("/api/v1/activities/"+s.activity, nil),
		"PUT /api/v1/life-events/:id":                      enforced("/api/v1/life-events/"+s.lifeEvent, lifeEventBody),
		"DELETE /api/v1/life-events/:id":                   enforced("/api/v1/life-events/"+s.lifeEvent, nil),
		"PUT /api/v1/entities/:id":                         enforced("/api/v1/entities/"+s.entity, entityBody),
		"PUT /api/v1/contacts/:id/entity-links/:linkId":    enforced("/api/v1/contacts/"+contact+"/entity-links/"+s.entityLink, entityLinkBody),
		"DELETE /api/v1/contacts/:id/entity-links/:linkId": enforced("/api/v1/contacts/"+contact+"/entity-links/"+s.entityLink, nil),
		"DELETE /api/v1/entities/:id":                      enforced("/api/v1/entities/"+s.entity, nil),
		// The main image is a single-row write to the revision-bearing contact
		// (it saves the contact and bumps its ETag), so it is conditional too.
		"PUT /api/v1/contacts/:id/main-image":    enforced("/api/v1/contacts/"+contact+"/main-image", mainImageBody),
		"DELETE /api/v1/contacts/:id/main-image": enforced("/api/v1/contacts/"+contact+"/main-image", nil),
		"PUT /api/v1/reminders/:id":              enforced("/api/v1/reminders/"+s.reminder, reminderBody),
		"DELETE /api/v1/reminders/:id":           enforced("/api/v1/reminders/"+s.reminder, nil),

		// Standing share (ADR 0042 decision 12, ADR 0008): narrowing/expiry edits
		// compare the grant's revision.
		"PATCH /api/v1/share-grants/:id": enforced("/api/v1/share-grants/"+s.shareGrant, func() any {
			return map[string]any{"expires_at": time.Now().Add(72 * time.Hour)}
		}),

		// === Toggles on revision-bearing entities (ADR 0008 exclusion) ===
		"POST /api/v1/contacts/:id/archive":   exempt(reasonToggle),
		"POST /api/v1/contacts/:id/unarchive": exempt(reasonToggle),
		"POST /api/v1/contacts/:id/favorite":  exempt(reasonToggle),
		// Issue #1796: a toggle-shaped action like favorite (ADR 0023 amendment).
		"PUT /api/v1/contacts/:id/target-closeness":    exempt(reasonToggle),
		"DELETE /api/v1/contacts/:id/target-closeness": exempt(reasonToggle),
		// ADR 0031: an explicit lookup action with no request body to conflict
		// over; it persists through the contact's own revision CAS, so a
		// concurrent edit surfaces as a 412 rather than a lost write.
		"POST /api/v1/contacts/:id/addresses/:addressId/geocode": exempt(reasonAction),
		// ADR 0031 amendment: the stateless draft lookup writes nothing at
		// all, so there is no revision to CAS over.
		"POST /api/v1/contacts/:id/addresses/geocode": exempt(reasonAction),
		"POST /api/v1/contacts/:id/unfavorite":        exempt(reasonToggle),
		"POST /api/v1/reminders/:id/complete":         exempt(reasonToggle),
		// Issue #352: "confirm still current" is the same shape as completing
		// a reminder — a toggle-like action on a non-revision-bearing entity.
		"POST /api/v1/data-decay-policies/:id/verify": exempt(reasonToggle),

		// === Creates (no prior revision) ===
		"POST /api/v1/contacts":                                exempt(reasonCreate),
		"POST /api/v1/contacts/:id/notes":                      exempt(reasonCreate),
		"POST /api/v1/contacts/:id/reminders":                  exempt(reasonCreate),
		"POST /api/v1/notes":                                   exempt(reasonCreate),
		"POST /api/v1/activities":                              exempt(reasonCreate),
		"POST /api/v1/life-events":                             exempt(reasonCreate),
		"POST /api/v1/entities":                                exempt(reasonCreate),
		"POST /api/v1/contacts/:id/entity-links":               exempt(reasonCreate),
		"POST /api/v1/contacts/:id/entity-links/from-existing": exempt(reasonCreate),
		// ADR 0043 decision 3: adopt is value-idempotent (a repeat writes nothing).
		"POST /api/v1/contacts/:id/entity-links/:linkId/adopt": exempt(reasonAction),
		// ADR 0043 decision 6: restore consumes the deletion snapshot, so a repeat is a checked 404.
		"POST /api/v1/entities/:id/restore": exempt(reasonAction),
		// Issue #2299: merge is a per-row action (the loser is consumed; the survivor's revision advances inside it),
		// the dismissal is a non-revisioned row, and the helper only creates.
		"POST /api/v1/entities/:id/merge":               exempt(reasonAction),
		"POST /api/v1/entities/suggestions/dismiss":     exempt(reasonAction),
		"POST /api/v1/entities/from-contacts":           exempt(reasonCreate),
		"PUT /api/v1/entities/:id/field-values":         exempt(reasonNonRevision),
		"POST /api/v1/circles":                          exempt(reasonCreate),
		"POST /api/v1/households":                       exempt(reasonCreate),
		"POST /api/v1/tags":                             exempt(reasonCreate),
		"POST /api/v1/gifts":                            exempt(reasonCreate),
		"POST /api/v1/preferences":                      exempt(reasonCreate),
		"POST /api/v1/occasion-obligations":             exempt(reasonCreate),
		"POST /api/v1/cadence-policies":                 exempt(reasonCreate),
		"POST /api/v1/data-decay-policies":              exempt(reasonCreate),
		"POST /api/v1/conversation-agenda":              exempt(reasonCreate),
		"POST /api/v1/field-definitions":                exempt(reasonCreate),
		"POST /api/v1/link-field-types":                 exempt(reasonCreate),
		"POST /api/v1/contact-views":                    exempt(reasonCreate),
		"POST /api/v1/relationship-edges":               exempt(reasonCreate),
		"POST /api/v1/external-identities":              exempt(reasonCreate),
		"POST /api/v1/external-activities":              exempt(reasonCreate),
		"POST /api/v1/webhooks":                         exempt(reasonCreate),
		"POST /api/v1/calendars":                        exempt(reasonCreate),
		"POST /api/v1/contact-subscriptions":            exempt(reasonCreate),
		"POST /api/v1/contact-shares":                   exempt(reasonCreate),
		"POST /api/v1/share-grants":                     exempt(reasonCreate),
		"POST /api/v1/api-tokens":                       exempt(reasonCreate),
		"POST /api/v1/feeds":                            exempt(reasonCreate),
		"POST /api/v1/notifications/devices":            exempt(reasonCreate),
		"POST /api/v1/notifications/push-subscriptions": exempt(reasonCreate),
		// Issue #722: a device grant is a fresh, revision-free row like an API
		// token.
		"POST /api/v1/auth/device/grants": exempt(reasonCreate),

		// === PUT/DELETE on entities with no revision column (ADR 0006) ===
		"PUT /api/v1/circles/:id":                 exempt(reasonNonRevision),
		"DELETE /api/v1/circles/:id":              exempt(reasonNonRevision),
		"PUT /api/v1/households/:id":              exempt(reasonNonRevision),
		"DELETE /api/v1/households/:id":           exempt(reasonNonRevision),
		"PUT /api/v1/tags/:id":                    exempt(reasonNonRevision),
		"DELETE /api/v1/tags/:id":                 exempt(reasonNonRevision),
		"PUT /api/v1/gifts/:id":                   exempt(reasonNonRevision),
		"DELETE /api/v1/gifts/:id":                exempt(reasonNonRevision),
		"PUT /api/v1/preferences/:id":             exempt(reasonNonRevision),
		"DELETE /api/v1/preferences/:id":          exempt(reasonNonRevision),
		"PUT /api/v1/occasion-obligations/:id":    exempt(reasonNonRevision),
		"DELETE /api/v1/occasion-obligations/:id": exempt(reasonNonRevision),
		// Occasion events (docs/adrs/0026-occasions-events.md, issue #1228): no
		// revision column; attendees are join rows.
		"POST /api/v1/occasion-events":                            exempt(reasonCreate),
		"PUT /api/v1/occasion-events/:id":                         exempt(reasonNonRevision),
		"DELETE /api/v1/occasion-events/:id":                      exempt(reasonNonRevision),
		"POST /api/v1/occasion-events/:id/attendees":              exempt(reasonMembership),
		"PUT /api/v1/occasion-events/:id/attendees/:vcard_uid":    exempt(reasonMembership),
		"DELETE /api/v1/occasion-events/:id/attendees/:vcard_uid": exempt(reasonMembership),
		"PUT /api/v1/cadence-policies/:id":                        exempt(reasonNonRevision),
		"DELETE /api/v1/cadence-policies/:id":                     exempt(reasonNonRevision),
		"PUT /api/v1/data-decay-policies/:id":                     exempt(reasonNonRevision),
		"DELETE /api/v1/data-decay-policies/:id":                  exempt(reasonNonRevision),
		"PUT /api/v1/conversation-agenda/:id":                     exempt(reasonNonRevision),
		"DELETE /api/v1/conversation-agenda/:id":                  exempt(reasonNonRevision),
		"PUT /api/v1/field-definitions/:id":                       exempt(reasonNonRevision),
		"PUT /api/v1/field-definitions/reorder":                   exempt(reasonNonRevision),
		"POST /api/v1/field-definitions/:id/restore":              exempt(reasonNonRevision),
		"POST /api/v1/field-definitions/:id/migrate/preview":      exempt(reasonNonRevision),
		"POST /api/v1/field-definitions/:id/migrate":              exempt(reasonNonRevision),
		"DELETE /api/v1/field-definitions/:id/purge":              exempt(reasonNonRevision),
		"DELETE /api/v1/field-definitions/:id":                    exempt(reasonNonRevision),
		"PUT /api/v1/link-field-types/:id":                        exempt(reasonNonRevision),
		"DELETE /api/v1/link-field-types/:id":                     exempt(reasonNonRevision),
		"PATCH /api/v1/contact-views/:id":                         exempt(reasonNonRevision),
		"DELETE /api/v1/contact-views/:id":                        exempt(reasonNonRevision),
		"PUT /api/v1/link-field-types/reorder":                    exempt(reasonNonRevision),
		"PUT /api/v1/relationship-edges/:id":                      exempt(reasonNonRevision),
		"DELETE /api/v1/relationship-edges/:id":                   exempt(reasonNonRevision),
		"PUT /api/v1/external-identities/:id":                     exempt(reasonNonRevision),
		"DELETE /api/v1/external-identities/:id":                  exempt(reasonNonRevision),
		"PUT /api/v1/external-activities/:id":                     exempt(reasonNonRevision),
		"DELETE /api/v1/external-activities/:id":                  exempt(reasonNonRevision),
		"PUT /api/v1/webhooks/:id":                                exempt(reasonNonRevision),
		"DELETE /api/v1/webhooks/:id":                             exempt(reasonNonRevision),
		"PUT /api/v1/calendars/:id":                               exempt(reasonNonRevision),
		"DELETE /api/v1/calendars/:id":                            exempt(reasonNonRevision),
		"PUT /api/v1/contact-subscriptions/:id":                   exempt(reasonNonRevision),
		"DELETE /api/v1/contact-subscriptions/:id":                exempt(reasonNonRevision),
		"PUT /api/v1/contacts/:id/field-values":                   exempt(reasonNonRevision),
		"PUT /api/v1/contacts/:id/field-visibility":               exempt(reasonNonRevision),
		"DELETE /api/v1/contacts/:id/field-visibility":            exempt(reasonNonRevision),
		"PUT /api/v1/notifications/config":                        exempt(reasonNonRevision),
		"DELETE /api/v1/api-tokens/:id":                           exempt(reasonNonRevision),
		"DELETE /api/v1/feeds/:id":                                exempt(reasonNonRevision),
		"POST /api/v1/api-tokens/revoke-all":                      exempt(reasonNonRevision),
		"POST /api/v1/feeds/revoke-all":                           exempt(reasonNonRevision),
		"DELETE /api/v1/sessions/:id":                             exempt(reasonNonRevision),
		"DELETE /api/v1/sessions":                                 exempt(reasonNonRevision),
		"DELETE /api/v1/attachments/:id":                          exempt(reasonNonRevision),
		"DELETE /api/v1/reminder-completions/:id":                 exempt(reasonNonRevision),
		"DELETE /api/v1/notifications/devices/:id":                exempt(reasonNonRevision),
		"DELETE /api/v1/notifications/push-subscriptions/:id":     exempt(reasonNonRevision),
		"DELETE /api/v1/auth/device/grants/:id":                   exempt(reasonNonRevision),
		"POST /api/v1/auth/device/grants/revoke-all":              exempt(reasonNonRevision),
		"POST /api/v1/auth/device/grants/link":                    exempt(reasonNonRevision),

		// === Membership / join sub-resources ===
		"POST /api/v1/circles/:id/members":                 exempt(reasonMembership),
		"POST /api/v1/contacts/:id/activities":             exempt(reasonMembership),
		"DELETE /api/v1/circles/:id/members/:vcard_uid":    exempt(reasonMembership),
		"POST /api/v1/households/:id/members":              exempt(reasonMembership),
		"DELETE /api/v1/households/:id/members/:vcard_uid": exempt(reasonMembership),
		"PATCH /api/v1/households/:id/members/:vcard_uid":  exempt(reasonMembership),
		"POST /api/v1/tags/:id/contacts":                   exempt(reasonMembership),
		"DELETE /api/v1/tags/:id/contacts/:vcard_uid":      exempt(reasonMembership),

		// === Collection-level operations ===
		"POST /api/v1/contacts/bulk":                        exempt(reasonCollectionOp),
		"DELETE /api/v1/trash/contacts":                     exempt(reasonCollectionOp),
		"DELETE /api/v1/trash/contacts/:id":                 exempt(reasonAction),
		"POST /api/v1/trash/contacts/:id/restore":           exempt(reasonAction),
		"POST /api/v1/contacts/merge":                       exempt(reasonCollectionOp),
		"POST /api/v1/contacts/merge/preview":               exempt(reasonCollectionOp),
		"POST /api/v1/contacts/duplicates/dismiss":          exempt(reasonCollectionOp),
		"POST /api/v1/contacts/address-suggestions":         exempt(reasonCollectionOp),
		"POST /api/v1/contacts/address-suggestions/apply":   exempt(reasonCollectionOp),
		"POST /api/v1/households/suggest-addresses":         exempt(reasonCollectionOp),
		"POST /api/v1/households/suggestions/accept":        exempt(reasonCollectionOp),
		"POST /api/v1/households/suggestions/dismiss":       exempt(reasonCollectionOp),
		"POST /api/v1/life-event-suggestions/resolve":       exempt(reasonCollectionOp),
		"POST /api/v1/households/:id/suggest-relationships": exempt(reasonCollectionOp),
		"POST /api/v1/households/:id/apply-address":         exempt(reasonCollectionOp),
		"POST /api/v1/relationship-edges/suggest":           exempt(reasonCollectionOp),
		"POST /api/v1/contacts/import/upload":               exempt(reasonCollectionOp),
		"POST /api/v1/contacts/import/preview":              exempt(reasonCollectionOp),
		"POST /api/v1/contacts/import/confirm":              exempt(reasonCollectionOp),
		"POST /api/v1/contacts/import/cancel":               exempt(reasonCollectionOp),
		"POST /api/v1/contacts/import/records":              exempt(reasonCollectionOp),
		"POST /api/v1/contacts/import/vcf/upload":           exempt(reasonCollectionOp),
		"POST /api/v1/contacts/import/vcf/confirm":          exempt(reasonCollectionOp),
		"POST /api/v1/contacts/import/jscontact/upload":     exempt(reasonCollectionOp),
		"POST /api/v1/contacts/import/monica/connect":       exempt(reasonCollectionOp),
		"POST /api/v1/contacts/import/monica/fetch":         exempt(reasonCollectionOp),
		"POST /api/v1/contacts/import/monica/confirm":       exempt(reasonCollectionOp),
		"POST /api/v1/contacts/import/monica/cancel":        exempt(reasonCollectionOp),
		"POST /api/v1/contacts/import/meerkat/connect":      exempt(reasonCollectionOp),
		"POST /api/v1/contacts/import/meerkat/upload":       exempt(reasonCollectionOp),
		"POST /api/v1/contacts/import/meerkat/fetch":        exempt(reasonCollectionOp),
		"POST /api/v1/contacts/import/meerkat/confirm":      exempt(reasonCollectionOp),
		"POST /api/v1/contacts/import/meerkat/cancel":       exempt(reasonCollectionOp),
		"POST /api/v1/import/mycorrhizal/upload":            exempt(reasonCollectionOp),
		"POST /api/v1/import/entities/csv":                  exempt(reasonCollectionOp),
		"POST /api/v1/import/mycorrhizal/fetch":             exempt(reasonCollectionOp),
		"POST /api/v1/import/mycorrhizal/confirm":           exempt(reasonCollectionOp),
		"POST /api/v1/import/mycorrhizal/cancel":            exempt(reasonCollectionOp),

		// === Per-row actions on non-revisioned surfaces ===
		"POST /api/v1/audit/:id/undo":                     exempt(reasonAction),
		"POST /api/v1/api-tokens/:id/rotate":              exempt(reasonAction),
		"POST /api/v1/feeds/:id/rotate":                   exempt(reasonAction),
		"POST /api/v1/webhooks/:id/test":                  exempt(reasonAction),
		"POST /api/v1/calendars/:id/sync":                 exempt(reasonAction),
		"POST /api/v1/contact-subscriptions/:id/sync":     exempt(reasonAction),
		"POST /api/v1/contact-sync-conflicts/:id/restore": exempt(reasonAction),
		"POST /api/v1/contact-sync-conflicts/:id/dismiss": exempt(reasonAction),
		"POST /api/v1/contact-shares/:id/accept":          exempt(reasonAction),
		"POST /api/v1/contact-shares/:id/confirm":         exempt(reasonAction),
		"POST /api/v1/contact-shares/:id/decline":         exempt(reasonAction),
		"POST /api/v1/share-grants/:id/accept":            exempt(reasonAction),
		"POST /api/v1/share-grants/notifications/read":    exempt(reasonAction),
		"POST /api/v1/share-grants/blocks":                exempt("upserts an edge row scoped by blocker (no revision) and ends the sender's grants through the same CAS transitions as a declining block; a repeat is a no-op"),
		"POST /api/v1/share-grants/:id/decline":           exempt(reasonAction),
		"POST /api/v1/share-grants/:id/leave":             exempt(reasonAction),
		"POST /api/v1/share-grants/:id/revoke":            exempt(reasonAction),
		"POST /api/v1/share-grants/:id/reconfirm":         exempt(reasonAction),
		"DELETE /api/v1/share-grants/:id":                 exempt("hard-deletes an ended grant (declined/expired/revoked) scoped by sender; terminal rows never change again, so there is no revision to be stale against, and a repeat is a 404"),
		"DELETE /api/v1/share-grants/blocks/:user_id":     exempt("deletes an edge row scoped by blocker; absent is a no-op, there is no revision to be stale against"),
		"POST /api/v1/reach-out-suggestions/:id/dismiss":  exempt(reasonAction),
		"PATCH /api/v1/relationship-edges/:id/accept":     exempt(reasonAction),
		"PATCH /api/v1/conversation-agenda/:id/discuss":   exempt(reasonAction),
		"POST /api/v1/notifications/config/test":          exempt(reasonAction),
		"POST /api/v1/notifications/health/reenable":      exempt(reasonAction),

		// === Integrations (per-user config + contact links) ===
		"PUT /api/v1/immich/config":                                       exempt(reasonIntegration),
		"DELETE /api/v1/immich/config":                                    exempt(reasonIntegration),
		"POST /api/v1/immich/test-connection":                             exempt(reasonIntegration),
		"POST /api/v1/immich/sync":                                        exempt(reasonIntegration),
		"POST /api/v1/immich/contacts/:vcard_uid/link":                    exempt(reasonIntegration),
		"DELETE /api/v1/immich/contacts/:vcard_uid/link":                  exempt(reasonIntegration),
		"PUT /api/v1/paperless/config":                                    exempt(reasonIntegration),
		"DELETE /api/v1/paperless/config":                                 exempt(reasonIntegration),
		"POST /api/v1/paperless/test-connection":                          exempt(reasonIntegration),
		"PUT /api/v1/geopulse/config":                                     exempt(reasonIntegration),
		"DELETE /api/v1/geopulse/config":                                  exempt(reasonIntegration),
		"POST /api/v1/geopulse/test-connection":                           exempt(reasonIntegration),
		"POST /api/v1/paperless/contacts/:vcard_uid/link":                 exempt(reasonIntegration),
		"DELETE /api/v1/paperless/contacts/:vcard_uid/links/:identity_id": exempt(reasonIntegration),
		"PUT /api/v1/seafile/config":                                      exempt(reasonIntegration),
		"DELETE /api/v1/seafile/config":                                   exempt(reasonIntegration),
		"POST /api/v1/seafile/test-connection":                            exempt(reasonIntegration),
		"POST /api/v1/seafile/contacts/:vcard_uid/link":                   exempt(reasonIntegration),
		"DELETE /api/v1/seafile/contacts/:vcard_uid/links/:identity_id":   exempt(reasonIntegration),
		"PUT /api/v1/nextcloud/config":                                    exempt(reasonIntegration),
		"DELETE /api/v1/nextcloud/config":                                 exempt(reasonIntegration),
		"POST /api/v1/nextcloud/test-connection":                          exempt(reasonIntegration),
		"POST /api/v1/nextcloud/contacts/:vcard_uid/link":                 exempt(reasonIntegration),
		"DELETE /api/v1/nextcloud/contacts/:vcard_uid/links/:identity_id": exempt(reasonIntegration),

		// === Auth / account ===
		"POST /api/v1/register":                            exempt(reasonAuth),
		"POST /api/v1/login":                               exempt(reasonAuth),
		"POST /api/v1/login/2fa":                           exempt(reasonAuth),
		"POST /api/v1/webauthn/login/begin":                exempt(reasonAuth),
		"POST /api/v1/webauthn/login/finish":               exempt(reasonAuth),
		"POST /api/v1/webauthn/login/passwordless/begin":   exempt(reasonAuth),
		"POST /api/v1/webauthn/login/passwordless/finish":  exempt(reasonAuth),
		"POST /api/v1/auth/device/session":                 exempt(reasonAuth),
		"POST /api/v1/device-auth":                         exempt(reasonAuth),
		"POST /api/v1/device-auth/token":                   exempt(reasonAuth),
		"POST /api/v1/device-auth/verify":                  exempt(reasonAuth),
		"POST /api/v1/device-auth/approve":                 exempt(reasonAuth),
		"POST /api/v1/logout":                              exempt(reasonAuth),
		"POST /api/v1/check-password-strength":             exempt(reasonAuth),
		"POST /api/v1/password-reset/request":              exempt(reasonAuth),
		"POST /api/v1/password-reset/confirm":              exempt(reasonAuth),
		"POST /api/v1/users/change-password":               exempt(reasonAuth),
		"DELETE /api/v1/account":                           exempt(reasonAuth),
		"PATCH /api/v1/users/language":                     exempt(reasonAuth),
		"PATCH /api/v1/users/date-format":                  exempt(reasonAuth),
		"PATCH /api/v1/users/time-format":                  exempt(reasonAuth),
		"PATCH /api/v1/users/dav-password-policy":          exempt(reasonAuth),
		"PATCH /api/v1/users/enabled-contact-fields":       exempt(reasonAuth),
		"PATCH /api/v1/users/favorite-countries":           exempt(reasonAuth),
		"PATCH /api/v1/users/hide-empty-fields":            exempt(reasonAuth),
		"PATCH /api/v1/users/me/self-contact":              exempt(reasonAuth),
		"PUT /api/v1/users/me/birthday-filter":             exempt(reasonNonRevision),
		"PUT /api/v1/users/me/carddav-sync-scope":          exempt(reasonIntegration),
		"POST /api/v1/users/me/carddav-sync-scope/preview": exempt(reasonIntegration),
		"POST /api/v1/users/2fa/setup":                     exempt(reasonAuth),
		"POST /api/v1/users/2fa/confirm":                   exempt(reasonAuth),
		"POST /api/v1/users/2fa/disable":                   exempt(reasonAuth),
		"POST /api/v1/users/2fa/recovery-codes/regenerate": exempt(reasonAuth),
		"POST /api/v1/webauthn/register/begin":             exempt(reasonAuth),
		"POST /api/v1/webauthn/register/finish":            exempt(reasonAuth),
		"POST /api/v1/webauthn/assert/begin":               exempt(reasonAuth),
		"PATCH /api/v1/webauthn/credentials/:id":           exempt(reasonAuth),
		"DELETE /api/v1/webauthn/credentials/:id":          exempt(reasonAuth),

		// === Admin ===
		"POST /api/v1/admin/users":                               exempt(reasonAdmin),
		"PATCH /api/v1/admin/users/:id":                          exempt(reasonAdmin),
		"DELETE /api/v1/admin/users/:id":                         exempt(reasonAdmin),
		"POST /api/v1/admin/users/:id/reset-2fa":                 exempt(reasonAdmin),
		"POST /api/v1/admin/users/:id/device-grants/revoke-all":  exempt(reasonAdmin),
		"DELETE /api/v1/admin/users/:id/device-grants/:grant_id": exempt(reasonAdmin),
		"POST /api/v1/admin/trigger-reminders":                   exempt(reasonAdmin),
		"POST /api/v1/admin/trigger-purge":                       exempt(reasonAdmin),
		"POST /api/v1/admin/search/rebuild":                      exempt(reasonAdmin),
		"POST /api/v1/admin/contacts/rebuild-derived":            exempt(reasonAdmin),

		// === Uploads (multipart, not a JSON row replace) ===
		"POST /api/v1/contacts/:id/attachments":        exempt(reasonCollectionOp),
		"POST /api/v1/contacts/:id/profile_picture":    exempt(reasonCollectionOp),
		"POST /api/v1/activities/:id/images":           exempt(reasonCollectionOp),
		"POST /api/v1/notes/:id/images":                exempt(reasonCollectionOp),
		"POST /api/v1/contacts/:id/images":             exempt(reasonCollectionOp),
		"DELETE /api/v1/notes/:id/images/:image_id":    exempt(reasonNonRevision),
		"PATCH /api/v1/notes/:id/images/:image_id":     exempt(reasonNonRevision),
		"DELETE /api/v1/contacts/:id/images/:image_id": exempt(reasonNonRevision),
		"PATCH /api/v1/contacts/:id/images/:image_id":  exempt(reasonNonRevision),
		"POST /api/v1/contacts/:id/images/adopt":       exempt(reasonCollectionOp),
		// Image rows have no revision column (ADR 0006 excludes them): a delete
		// is a last-writer-wins tombstone, not a conditional replace.
		"DELETE /api/v1/activities/:id/images/:image_id": exempt(reasonNonRevision),
		"PATCH /api/v1/activities/:id/images/:image_id":  exempt(reasonNonRevision),

		// === MCP (issue #176): read-only tools, no row writes ===
		"POST /mcp": exempt(reasonMCPReadOnly),

		// === DAV protocol ===
		"PUT /carddav/*path":    exempt(reasonDavProtocol),
		"POST /carddav/*path":   exempt(reasonDavProtocol),
		"DELETE /carddav/*path": exempt(reasonDavProtocol),
		"PATCH /carddav/*path":  exempt(reasonDavProtocol),
		"PUT /caldav/*path":     exempt(reasonDavProtocol),
		"POST /caldav/*path":    exempt(reasonDavProtocol),
		"DELETE /caldav/*path":  exempt(reasonDavProtocol),
		"PATCH /caldav/*path":   exempt(reasonDavProtocol),
	}
}

func TestConditionalWriteMatrix(t *testing.T) {
	gin.SetMode(gin.TestMode)

	db := dbtest.New(t)
	db.Logger = logger.Default.LogMode(logger.Silent)
	t.Cleanup(func() {
		if sqlDB, err := db.DB(); err == nil {
			_ = sqlDB.Close()
		}
	})

	cfg := &config.Config{
		JWTSecretKey:     "con02-matrix-test-secret-key-that-is-long-enough",
		JWTExpiryHours:   96,
		ProfilePhotoDir:  t.TempDir(),
		FrontendURL:      "http://localhost:5173",
		Port:             "7300",
		ReminderTime:     "12:00",
		ReminderTimezone: "UTC",
		CardDAVEnabled:   true,
		CalDAVEnabled:    true,
	}
	middleware.ConfigureAPIRateLimiter(time.Microsecond, 1_000_000)

	owner := models.User{Username: "con02-owner", Email: "con02-owner@example.com", Password: "password123"}
	require.NoError(t, db.Create(&owner).Error)
	token, err := services.IssueSession(db, owner, cfg, "", "")
	require.NoError(t, err)

	res := seedResources(t, db, owner.ID)
	table := buildCWTable(res)

	router := gin.New()
	router.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Set("cfg", *cfg)
		c.Next()
	})
	RegisterRoutes(router, cfg, db, nil)

	// --- completeness: every mutating route classified, every row still live ---
	registered := map[string]struct{}{}
	var missing []string
	for _, r := range router.Routes() {
		if !isMutating(r.Method) {
			continue
		}
		key := routeKey(r.Method, r.Path)
		registered[key] = struct{}{}
		if _, ok := table[key]; !ok {
			missing = append(missing, key)
		}
	}
	var stale []string
	for key := range table {
		if _, ok := registered[key]; !ok {
			stale = append(stale, key)
		}
	}
	require.Empty(t, missing,
		"mutating routes with no conditional-write classification — add a row to buildCWTable "+
			"(cwEnforced if it is a PUT/DELETE on a revision-bearing entity, cwExempt with a reason otherwise):\n  %s",
		strings.Join(missing, "\n  "))
	require.Empty(t, stale,
		"conditional-write rows with no matching registered route (stale):\n  %s", strings.Join(stale, "\n  "))

	// --- live probe: every cwEnforced route rejects a stale If-Match with 412
	// and leaves the row byte-identical ------------------------------------
	for key, row := range table {
		if row.class != cwEnforced {
			continue
		}
		t.Run(key, func(t *testing.T) {
			method, _, _ := strings.Cut(key, " ")
			rowID := row.probe[strings.LastIndex(row.probe, "/")+1:]
			if trimmed, ok := strings.CutSuffix(row.probe, "/main-image"); ok {
				rowID = trimmed[strings.LastIndex(trimmed, "/")+1:]
			}

			before := snapshotRow(t, db, key, rowID)

			var bodyReader *bytes.Reader
			if row.body != nil {
				raw, err := json.Marshal(row.body())
				require.NoError(t, err)
				bodyReader = bytes.NewReader(raw)
			} else {
				bodyReader = bytes.NewReader(nil)
			}
			req, err := http.NewRequest(method, row.probe, bodyReader)
			require.NoError(t, err)
			req.RemoteAddr = uniqueTestClientIP() + ":1234"
			req.Header.Set("Content-Type", "application/json")
			req.Header.Set("Authorization", "Bearer "+token)
			// A revision guaranteed never to be current.
			req.Header.Set("If-Match", `"999999999"`)
			w := httptest.NewRecorder()
			router.ServeHTTP(w, req)

			require.Equal(t, http.StatusPreconditionFailed, w.Code,
				"%s with a stale If-Match must be rejected with 412; body: %s", key, w.Body.String())

			var env struct {
				Error struct {
					Code string `json:"code"`
				} `json:"error"`
			}
			require.NoError(t, json.Unmarshal(w.Body.Bytes(), &env))
			require.Equal(t, "PRECONDITION_FAILED", env.Error.Code)

			after := snapshotRow(t, db, key, rowID)
			require.Equal(t, before, after,
				"%s: a rejected conditional write must leave the stored row byte-identical", key)
		})
	}
}

func isMutating(method string) bool {
	switch method {
	case http.MethodPost, http.MethodPut, http.MethodPatch, http.MethodDelete:
		return true
	}
	return false
}

// snapshotRow returns a stable JSON snapshot of the row identified by id on the
// entity the enforced route targets, for the byte-identical before/after
// comparison around a rejected conditional write.
func snapshotRow(t *testing.T, db *gorm.DB, key, id string) string {
	t.Helper()
	marshal := func(v any) string {
		b, err := json.Marshal(v)
		require.NoError(t, err)
		return string(b)
	}
	switch {
	case strings.Contains(key, "/entity-links/:linkId"):
		var l models.ContactEntityLink
		require.NoError(t, db.Where("id = ?", id).First(&l).Error)
		return marshal(l)
	case strings.Contains(key, "/contacts/:id"):
		var c models.Contact
		require.NoError(t, db.First(&c, id).Error)
		return marshal(c)
	case strings.Contains(key, "/notes/:id"):
		var n models.Note
		require.NoError(t, db.First(&n, id).Error)
		return marshal(n)
	case strings.Contains(key, "/activities/:id"):
		var a models.Activity
		require.NoError(t, db.First(&a, id).Error)
		return marshal(a)
	case strings.Contains(key, "/life-events/:id"):
		var l models.LifeEvent
		require.NoError(t, db.Where("id = ?", id).First(&l).Error)
		return marshal(l)
	case strings.Contains(key, "/entities/:id"):
		var e models.Entity
		require.NoError(t, db.Where("id = ?", id).First(&e).Error)
		return marshal(e)
	case strings.Contains(key, "/reminders/:id"):
		var r models.Reminder
		require.NoError(t, db.First(&r, id).Error)
		return marshal(r)
	case strings.Contains(key, "/share-grants/:id"):
		var g models.ShareGrant
		require.NoError(t, db.Where("id = ?", id).First(&g).Error)
		return marshal(g)
	}
	t.Fatalf("snapshotRow: unhandled enforced key %q", key)
	return ""
}
