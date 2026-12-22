package routes

// Part of issue #2060: the six-persona matrix in authorization_matrix_test.go
// probes non-GET item routes with an empty body, so a handler that validated
// the body before enforcing ownership could hide a BOLA behind a 400. These
// probes send a body that is valid for the *intruder* (their own contact, so
// no unrelated ownership check can mask the path-id one) and assert the
// owner's row is untouched. Each probe then repeats the request as the owner
// with an owner-valid body, proving the body shape really is accepted.
//
// Issue #3479 closes the gap the probes had in the other direction: only a
// hand-picked handful of validated PUT/PATCH routes were probed. The
// completeness guard below walks the live router's handler chains and fails
// for every classItem PUT/PATCH route whose chain includes
// ValidateJSONMiddleware unless that route has a mutationProbe (or a reasoned
// entry in mutationProbeExemptions). A newly validated item route therefore
// cannot silently rejoin the eye of the empty-body matrix.

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"testing"
	"time"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm/logger"
)

type mutationProbe struct {
	// route is the "METHOD /path-template" key router.Routes() reports. The
	// completeness guard matches probes to routes through it, so path changes
	// (IDs substituted into path) cannot hide a missing probe.
	route     string
	name      string
	path      string
	intruder  any
	owner     any
	unchanged func(t *testing.T)
}

// validateJSONFuncMarker identifies ValidateJSONMiddleware in a handler chain.
// Like the markers in session_minting_route_gate_test.go this is a substring
// match: mid-stack inlining can prefix the closure with the enclosing call,
// but it always leaves "<DeclaringFunction>.func" intact.
const validateJSONFuncMarker = "ValidateJSONMiddleware.func"

// mutationProbeExemptions is the reasoned exception list for the completeness
// guard: "METHOD /path-template" -> why a valid-body intruder probe is not
// possible or would prove nothing. An exemption must carry a non-empty reason;
// the guard fails on a blank one so an empty value cannot be used to silence a
// route. It is empty today: every validated classItem PUT/PATCH route has a
// probe.
var mutationProbeExemptions = map[string]string{}

func TestAuthorizationMatrix_BOLAValidBodyMutations(t *testing.T) {
	gin.SetMode(gin.TestMode)

	db := dbtest.New(t)
	db.Logger = logger.Default.LogMode(logger.Silent)

	cfg := testConfig()
	// Every request carries its own source IP, but this test is cheap enough
	// that raising the burst just keeps the global limiter out of the verdict.
	middleware.ConfigureAPIRateLimiter(time.Microsecond, 1_000_000)

	owner := models.User{Username: "mutation-owner", Email: "mutation-owner@example.com", Password: "password123"}
	require.NoError(t, db.Create(&owner).Error)
	intruder := models.User{Username: "mutation-intruder", Email: "mutation-intruder@example.com", Password: "password123"}
	require.NoError(t, db.Create(&intruder).Error)

	ownerToken, err := services.IssueSession(db, owner, cfg, "", "")
	require.NoError(t, err)
	intruderToken, err := services.IssueSession(db, intruder, cfg, "", "")
	require.NoError(t, err)

	// The intruder's own contact makes each body valid for the caller without
	// accidentally protecting the owner's row via a second, unrelated
	// ownership check inside the handler.
	intruderContact := models.Contact{UserID: intruder.ID, Firstname: "Intruder"}
	require.NoError(t, db.Create(&intruderContact).Error)
	ownerContact := models.Contact{UserID: owner.ID, Firstname: "Owner"}
	require.NoError(t, db.Create(&ownerContact).Error)

	res := seedResources(t, db, owner.ID)

	// Issue #3479: real update targets the shared seed deliberately does not
	// carry, so the other matrix/fault-sweep tests keep their fixture shape.
	entityFieldDef := models.FieldDefinition{
		UserID: owner.ID, Label: "mutation org custom", Key: "mutation_org_custom",
		Target: "organisation", Type: "string",
	}
	require.NoError(t, db.Create(&entityFieldDef).Error)
	calendar := models.CalendarSubscription{
		UserID: owner.ID, Name: "mutation calendar", URL: "https://example.com/mutation-calendar.ics",
		Username: "mutation", PasswordEncrypted: "mutation-calendar-ciphertext", SyncEnabled: true,
	}
	require.NoError(t, db.Create(&calendar).Error)
	contactSub := models.ContactSubscription{
		UserID: owner.ID, Name: "mutation contact subscription", URL: "https://example.com/mutation-contacts/",
		Username: "mutation", PasswordEncrypted: "mutation-contacts-ciphertext", SyncEnabled: true,
	}
	require.NoError(t, db.Create(&contactSub).Error)
	attendee := models.OccasionEventAttendee{
		UserID: owner.ID, EventID: res.occasionEvent, EntityID: res.contactUID, RSVP: "pending",
	}
	require.NoError(t, db.Create(&attendee).Error)
	entityFieldDefID := entityFieldDef.ID
	calendarID := strconv.FormatUint(uint64(calendar.ID), 10)
	contactSubID := strconv.FormatUint(uint64(contactSub.ID), 10)

	router := gin.New()
	router.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Set("cfg", *cfg)
		c.Next()
	})
	RegisterRoutes(router, cfg, db, nil)

	var noteBefore models.Note
	require.NoError(t, db.First(&noteBefore, "id = ?", res.note).Error)
	var activityBefore models.Activity
	require.NoError(t, db.First(&activityBefore, "id = ?", res.activity).Error)
	var entityBefore models.Entity
	require.NoError(t, db.First(&entityBefore, "id = ?", res.entity).Error)
	primaryTrue := true
	var entityLinkBefore models.ContactEntityLink
	require.NoError(t, db.First(&entityLinkBefore, "id = ?", res.entityLink).Error)
	var lifeEventBefore models.LifeEvent
	require.NoError(t, db.First(&lifeEventBefore, "id = ?", res.lifeEvent).Error)
	var reminderBefore models.Reminder
	require.NoError(t, db.First(&reminderBefore, "id = ?", res.reminder).Error)
	var contactBefore models.Contact
	require.NoError(t, db.First(&contactBefore, "id = ?", res.contact).Error)
	var preferenceBefore models.Preference
	require.NoError(t, db.First(&preferenceBefore, "id = ?", res.preference).Error)
	var agendaBefore models.ConversationAgenda
	require.NoError(t, db.First(&agendaBefore, "id = ?", res.agenda).Error)
	var attendeeBefore models.OccasionEventAttendee
	require.NoError(t, db.First(&attendeeBefore, "event_id = ? AND entity_id = ?", res.occasionEvent, res.contactUID).Error)
	var calendarBefore models.CalendarSubscription
	require.NoError(t, db.First(&calendarBefore, "id = ?", calendarID).Error)
	var contactSubBefore models.ContactSubscription
	require.NoError(t, db.First(&contactSubBefore, "id = ?", contactSubID).Error)
	var circleBefore models.Circle
	require.NoError(t, db.First(&circleBefore, "id = ?", res.circle).Error)
	var householdBefore models.Household
	require.NoError(t, db.First(&householdBefore, "id = ?", res.household).Error)
	var tagBefore models.Tag
	require.NoError(t, db.First(&tagBefore, "id = ?", res.tag).Error)
	var linkTypeBefore models.LinkFieldType
	require.NoError(t, db.First(&linkTypeBefore, "id = ?", res.linkType).Error)
	var savedViewBefore models.SavedContactView
	require.NoError(t, db.First(&savedViewBefore, "id = ?", res.savedView).Error)
	var fieldDefBefore models.FieldDefinition
	require.NoError(t, db.First(&fieldDefBefore, "id = ?", res.fieldDef).Error)
	var giftBefore models.Gift
	require.NoError(t, db.First(&giftBefore, "id = ?", res.gift).Error)
	var obligationBefore models.OccasionObligation
	require.NoError(t, db.First(&obligationBefore, "id = ?", res.occasionObligation).Error)
	var occasionEventBefore models.OccasionEvent
	require.NoError(t, db.First(&occasionEventBefore, "id = ?", res.occasionEvent).Error)
	var cadenceBefore models.CadencePolicy
	require.NoError(t, db.First(&cadenceBefore, "id = ?", res.cadence).Error)
	var dataDecayBefore models.DataDecayPolicy
	require.NoError(t, db.First(&dataDecayBefore, "id = ?", res.dataDecay).Error)
	var webhookBefore models.Webhook
	require.NoError(t, db.First(&webhookBefore, "id = ?", res.webhook).Error)
	var extIdentityBefore models.ExternalIdentity
	require.NoError(t, db.First(&extIdentityBefore, "id = ?", res.extIdentity).Error)
	var extActivityBefore models.ExternalActivity
	require.NoError(t, db.First(&extActivityBefore, "id = ?", res.extActivity).Error)
	var edgeBefore models.RelationshipEdge
	require.NoError(t, db.First(&edgeBefore, "id = ?", res.edge).Error)
	var shareGrantBefore models.ShareGrant
	require.NoError(t, db.First(&shareGrantBefore, "id = ?", res.shareGrant).Error)

	disableSync, enableSync := false, true
	occasionStart := time.Now().Add(48 * time.Hour)
	shareExpiresAt := time.Now().Add(72 * time.Hour)
	anchorMonth, anchorDay := 12, 25

	probes := []mutationProbe{
		{
			route: "PUT /api/v1/notes/:id",
			name:  "note",
			path:  "/api/v1/notes/" + res.note,
			intruder: models.NoteInput{
				Content:   "intruder overwrite",
				Date:      time.Now(),
				ContactID: &intruderContact.ID,
			},
			owner: models.NoteInput{
				Content:   "owner edit",
				Date:      time.Now(),
				ContactID: &ownerContact.ID,
			},
			unchanged: func(t *testing.T) {
				var after models.Note
				require.NoError(t, db.Unscoped().First(&after, "id = ?", res.note).Error)
				assert.Equal(t, noteBefore.Content, after.Content)
				assert.Equal(t, noteBefore.Date.Unix(), after.Date.Unix())
				assert.Equal(t, noteBefore.ContactID, after.ContactID)
				assert.Equal(t, noteBefore.Revision, after.Revision)
			},
		},
		{
			route: "PUT /api/v1/activities/:id",
			name:  "activity",
			path:  "/api/v1/activities/" + res.activity,
			intruder: models.ActivityInput{
				Title:      "intruder overwrite",
				Date:       time.Now(),
				ContactIDs: []uint{intruderContact.ID},
			},
			owner: models.ActivityInput{
				Title:      "owner edit",
				Date:       time.Now(),
				ContactIDs: []uint{ownerContact.ID},
			},
			unchanged: func(t *testing.T) {
				var after models.Activity
				require.NoError(t, db.Unscoped().First(&after, "id = ?", res.activity).Error)
				assert.Equal(t, activityBefore.Title, after.Title)
				assert.Equal(t, activityBefore.Date.Unix(), after.Date.Unix())
				assert.Equal(t, activityBefore.Revision, after.Revision)
			},
		},
		{
			route:    "PUT /api/v1/entities/:id",
			name:     "entity",
			path:     "/api/v1/entities/" + res.entity,
			intruder: models.EntityInput{Name: "intruder rename"},
			owner:    models.EntityInput{Name: "owner rename"},
			unchanged: func(t *testing.T) {
				var after models.Entity
				require.NoError(t, db.Unscoped().First(&after, "id = ?", res.entity).Error)
				assert.Equal(t, entityBefore.Name, after.Name)
				assert.Equal(t, entityBefore.Revision, after.Revision)
			},
		},
		{
			route:    "PUT /api/v1/contacts/:id/entity-links/:linkId",
			name:     "contact-entity-link",
			path:     "/api/v1/contacts/" + res.contact + "/entity-links/" + res.entityLink,
			intruder: models.ContactEntityLinkInput{Role: "owner", IsPrimary: &primaryTrue},
			owner:    models.ContactEntityLinkInput{Role: "owner"},
			unchanged: func(t *testing.T) {
				var after models.ContactEntityLink
				require.NoError(t, db.Unscoped().First(&after, "id = ?", res.entityLink).Error)
				assert.Equal(t, entityLinkBefore.Role, after.Role)
				assert.Equal(t, entityLinkBefore.IsPrimary, after.IsPrimary)
				assert.Equal(t, entityLinkBefore.Revision, after.Revision)
			},
		},
		{
			route: "PUT /api/v1/life-events/:id",
			name:  "life-event",
			path:  "/api/v1/life-events/" + res.lifeEvent,
			intruder: models.LifeEventInput{
				EntityID: intruderContact.VCardUID,
				Type:     models.LifeEventTypeMoved,
			},
			owner: models.LifeEventInput{
				EntityID: ownerContact.VCardUID,
				Type:     models.LifeEventTypeMoved,
			},
			unchanged: func(t *testing.T) {
				var after models.LifeEvent
				require.NoError(t, db.Unscoped().First(&after, "id = ?", res.lifeEvent).Error)
				assert.Equal(t, lifeEventBefore.Type, after.Type)
				assert.Equal(t, lifeEventBefore.EntityID, after.EntityID)
				assert.Equal(t, lifeEventBefore.Revision, after.Revision)
			},
		},
		{
			route: "PUT /api/v1/reminders/:id",
			name:  "reminder",
			path:  "/api/v1/reminders/" + res.reminder,
			intruder: models.Reminder{
				Message:    "intruder overwrite",
				RemindAt:   time.Now().Add(48 * time.Hour),
				Recurrence: "once",
				ContactID:  &intruderContact.ID,
			},
			owner: models.Reminder{
				Message:    "owner edit",
				RemindAt:   time.Now().Add(72 * time.Hour),
				Recurrence: "once",
				ContactID:  &ownerContact.ID,
			},
			unchanged: func(t *testing.T) {
				var after models.Reminder
				require.NoError(t, db.Unscoped().First(&after, "id = ?", res.reminder).Error)
				assert.Equal(t, reminderBefore.Message, after.Message)
				assert.Equal(t, reminderBefore.RemindAt.Unix(), after.RemindAt.Unix())
				assert.Equal(t, reminderBefore.Recurrence, after.Recurrence)
				assert.Equal(t, reminderBefore.ContactID, after.ContactID)
				assert.Equal(t, reminderBefore.Revision, after.Revision)
			},
		},
		{
			// Issue #3479: PUT /contacts/:id validates ContactRecordInput
			// before the handler's ownership lookup, so the empty-body matrix
			// only ever sees the validation 400.
			route: "PUT /api/v1/contacts/:id",
			name:  "contact",
			path:  "/api/v1/contacts/" + res.contact,
			intruder: models.ContactRecordInput{Card: contactmodel.Card{
				Name: &contactmodel.Name{Components: []contactmodel.NameComponent{{Kind: "given", Value: "Intruder overwrite"}}},
			}},
			owner: models.ContactRecordInput{Card: contactmodel.Card{
				Name: &contactmodel.Name{Components: []contactmodel.NameComponent{{Kind: "given", Value: "Owner edit"}}},
			}},
			unchanged: func(t *testing.T) {
				var after models.Contact
				require.NoError(t, db.Unscoped().First(&after, "id = ?", res.contact).Error)
				assert.Equal(t, contactBefore.Firstname, after.Firstname)
				assert.Equal(t, contactBefore.VCardUID, after.VCardUID)
				assert.Equal(t, contactBefore.Revision, after.Revision)
			},
		},
		{
			route: "PUT /api/v1/preferences/:id",
			name:  "preference",
			path:  "/api/v1/preferences/" + res.preference,
			intruder: models.PreferenceInput{
				EntityID: intruderContact.VCardUID,
				Category: "food",
				Value:    "intruder overwrite",
			},
			owner: models.PreferenceInput{
				EntityID: ownerContact.VCardUID,
				Category: "food",
				Value:    "owner edit",
			},
			unchanged: func(t *testing.T) {
				var after models.Preference
				require.NoError(t, db.Unscoped().First(&after, "id = ?", res.preference).Error)
				assert.Equal(t, preferenceBefore.EntityID, after.EntityID)
				assert.Equal(t, preferenceBefore.Category, after.Category)
				assert.Equal(t, preferenceBefore.Value, after.Value)
				assert.Equal(t, preferenceBefore.Sensitivity, after.Sensitivity)
			},
		},
		{
			route: "PUT /api/v1/conversation-agenda/:id",
			name:  "conversation-agenda",
			path:  "/api/v1/conversation-agenda/" + res.agenda,
			intruder: models.ConversationAgendaInput{
				EntityID: intruderContact.VCardUID,
				Content:  "intruder overwrite",
			},
			owner: models.ConversationAgendaInput{
				EntityID: ownerContact.VCardUID,
				Content:  "owner edit",
			},
			unchanged: func(t *testing.T) {
				var after models.ConversationAgenda
				require.NoError(t, db.Unscoped().First(&after, "id = ?", res.agenda).Error)
				assert.Equal(t, agendaBefore.EntityID, after.EntityID)
				assert.Equal(t, agendaBefore.Content, after.Content)
				assert.Equal(t, agendaBefore.DiscussedAt, after.DiscussedAt)
			},
		},
		{
			route:    "PUT /api/v1/occasion-events/:id/attendees/:vcard_uid",
			name:     "occasion-event-attendee",
			path:     "/api/v1/occasion-events/" + res.occasionEvent + "/attendees/" + res.contactUID,
			intruder: models.OccasionEventAttendeeUpdateInput{RSVP: "declined"},
			owner:    models.OccasionEventAttendeeUpdateInput{RSVP: "accepted"},
			unchanged: func(t *testing.T) {
				var after models.OccasionEventAttendee
				require.NoError(t, db.Unscoped().First(&after, "event_id = ? AND entity_id = ?", res.occasionEvent, res.contactUID).Error)
				assert.Equal(t, attendeeBefore.RSVP, after.RSVP)
				assert.Equal(t, attendeeBefore.EventID, after.EventID)
				assert.Equal(t, attendeeBefore.EntityID, after.EntityID)
			},
		},
		{
			route: "PUT /api/v1/calendars/:id",
			name:  "calendar-subscription",
			path:  "/api/v1/calendars/" + calendarID,
			intruder: models.CalendarSubscriptionInput{
				Name:        "intruder overwrite",
				URL:         "https://intruder.example.com/matrix-calendar.ics",
				Username:    "intruder",
				SyncEnabled: &disableSync,
			},
			// Same origin as the seeded URL, so the credential-exfiltration
			// guard leaves the stored password in place.
			owner: models.CalendarSubscriptionInput{
				Name:        "owner edit",
				URL:         "https://example.com/matrix-calendar-owner.ics",
				Username:    "owner",
				SyncEnabled: &enableSync,
			},
			unchanged: func(t *testing.T) {
				var after models.CalendarSubscription
				require.NoError(t, db.Unscoped().First(&after, "id = ?", calendarID).Error)
				assert.Equal(t, calendarBefore.Name, after.Name)
				assert.Equal(t, calendarBefore.URL, after.URL)
				assert.Equal(t, calendarBefore.Username, after.Username)
				assert.Equal(t, calendarBefore.PasswordEncrypted, after.PasswordEncrypted)
				assert.Equal(t, calendarBefore.SyncEnabled, after.SyncEnabled)
			},
		},
		{
			route: "PUT /api/v1/contact-subscriptions/:id",
			name:  "contact-subscription",
			path:  "/api/v1/contact-subscriptions/" + contactSubID,
			intruder: models.ContactSubscriptionInput{
				Name:        "intruder overwrite",
				URL:         "https://intruder.example.com/matrix-contacts/",
				Username:    "intruder",
				SyncEnabled: &disableSync,
			},
			owner: models.ContactSubscriptionInput{
				Name:        "owner edit",
				URL:         "https://example.com/matrix-contacts-owner/",
				Username:    "owner",
				SyncEnabled: &enableSync,
			},
			unchanged: func(t *testing.T) {
				var after models.ContactSubscription
				require.NoError(t, db.Unscoped().First(&after, "id = ?", contactSubID).Error)
				assert.Equal(t, contactSubBefore.Name, after.Name)
				assert.Equal(t, contactSubBefore.URL, after.URL)
				assert.Equal(t, contactSubBefore.Username, after.Username)
				assert.Equal(t, contactSubBefore.PasswordEncrypted, after.PasswordEncrypted)
				assert.Equal(t, contactSubBefore.SyncEnabled, after.SyncEnabled)
			},
		},
		{
			route:    "PATCH /api/v1/conversation-agenda/:id/discuss",
			name:     "conversation-agenda-discuss",
			path:     "/api/v1/conversation-agenda/" + res.agenda + "/discuss",
			intruder: models.ConversationAgendaDiscussInput{},
			owner:    models.ConversationAgendaDiscussInput{},
			unchanged: func(t *testing.T) {
				var after models.ConversationAgenda
				require.NoError(t, db.Unscoped().First(&after, "id = ?", res.agenda).Error)
				// The discuss route only writes DiscussedAt/ActivityID; Content
				// is exercised by the PUT probe and may already be owner-edited
				// by the time this subtest runs.
				assert.Nil(t, after.DiscussedAt)
				assert.Nil(t, after.ActivityID)
			},
		},
		{
			route:    "PATCH /api/v1/share-grants/:id",
			name:     "share-grant",
			path:     "/api/v1/share-grants/" + res.shareGrant,
			intruder: models.ShareGrantPatchInput{ExpiresAt: models.NullableTime{Set: true, Value: &shareExpiresAt}},
			owner:    models.ShareGrantPatchInput{ExpiresAt: models.NullableTime{Set: true, Value: &shareExpiresAt}},
			unchanged: func(t *testing.T) {
				var after models.ShareGrant
				require.NoError(t, db.Unscoped().First(&after, "id = ?", res.shareGrant).Error)
				assert.Equal(t, shareGrantBefore.Status, after.Status)
				assert.Equal(t, shareGrantBefore.Revision, after.Revision)
				assert.Equal(t, shareGrantBefore.ExpiresAt, after.ExpiresAt)
			},
		},
		{
			route:    "PUT /api/v1/contacts/:id/target-closeness",
			name:     "contact-target-closeness",
			path:     "/api/v1/contacts/" + res.contact + "/target-closeness",
			intruder: models.ContactTargetClosenessInput{Tier: "close"},
			owner:    models.ContactTargetClosenessInput{Tier: "close"},
			unchanged: func(t *testing.T) {
				var after models.Contact
				require.NoError(t, db.Unscoped().First(&after, "id = ?", res.contact).Error)
				assert.Equal(t, contactBefore.TargetCloseness, after.TargetCloseness)
			},
		},
		{
			route: "PUT /api/v1/contacts/:id/field-values",
			name:  "contact-field-values",
			path:  "/api/v1/contacts/" + res.contact + "/field-values",
			intruder: models.ContactFieldValuesInput{FieldValues: []models.FieldValueInput{
				{FieldDefinitionID: res.fieldDef, Value: json.RawMessage(`"intruder overwrite"`)},
			}},
			owner: models.ContactFieldValuesInput{FieldValues: []models.FieldValueInput{
				{FieldDefinitionID: res.fieldDef, Value: json.RawMessage(`"owner edit"`)},
			}},
			unchanged: func(t *testing.T) {
				var count int64
				require.NoError(t, db.Unscoped().Model(&models.FieldValue{}).
					Where("entity_id = ?", res.contactUID).Count(&count).Error)
				assert.Zero(t, count)
			},
		},
		{
			route: "PUT /api/v1/contacts/:id/field-visibility",
			name:  "contact-field-visibility",
			path:  "/api/v1/contacts/" + res.contact + "/field-visibility",
			intruder: models.ContactFieldVisibilityInput{
				HideEmpty: models.FieldStateShow,
			},
			owner: models.ContactFieldVisibilityInput{
				HideEmpty: models.FieldStateShow,
			},
			unchanged: func(t *testing.T) {
				var count int64
				require.NoError(t, db.Unscoped().Model(&models.ContactFieldOverride{}).
					Where("contact_vcard_uid = ?", res.contactUID).Count(&count).Error)
				assert.Zero(t, count)
			},
		},
		{
			route: "PUT /api/v1/entities/:id/field-values",
			name:  "entity-field-values",
			path:  "/api/v1/entities/" + res.entity + "/field-values",
			intruder: models.ContactFieldValuesInput{FieldValues: []models.FieldValueInput{
				{FieldDefinitionID: entityFieldDefID, Value: json.RawMessage(`"intruder overwrite"`)},
			}},
			owner: models.ContactFieldValuesInput{FieldValues: []models.FieldValueInput{
				{FieldDefinitionID: entityFieldDefID, Value: json.RawMessage(`"owner edit"`)},
			}},
			unchanged: func(t *testing.T) {
				var count int64
				require.NoError(t, db.Unscoped().Model(&models.FieldValue{}).
					Where("entity_id = ?", res.entity).Count(&count).Error)
				assert.Zero(t, count)
			},
		},
		{
			route:    "PUT /api/v1/relationship-edges/:id",
			name:     "relationship-edge",
			path:     "/api/v1/relationship-edges/" + res.edge,
			intruder: models.RelationshipEdgeInput{SourceID: intruderContact.VCardUID, TargetID: ownerContact.VCardUID, Type: "friend_of"},
			owner:    models.RelationshipEdgeInput{SourceID: ownerContact.VCardUID, TargetID: res.contactUID, Type: "friend_of"},
			unchanged: func(t *testing.T) {
				var after models.RelationshipEdge
				require.NoError(t, db.Unscoped().First(&after, "id = ?", res.edge).Error)
				assert.Equal(t, edgeBefore.SourceID, after.SourceID)
				assert.Equal(t, edgeBefore.TargetID, after.TargetID)
				assert.Equal(t, edgeBefore.Type, after.Type)
			},
		},
		{
			route:    "PUT /api/v1/circles/:id",
			name:     "circle",
			path:     "/api/v1/circles/" + res.circle,
			intruder: models.CircleInput{Name: "intruder overwrite"},
			owner:    models.CircleInput{Name: "owner edit"},
			unchanged: func(t *testing.T) {
				var after models.Circle
				require.NoError(t, db.Unscoped().First(&after, "id = ?", res.circle).Error)
				assert.Equal(t, circleBefore.Name, after.Name)
				assert.Equal(t, circleBefore.Description, after.Description)
				assert.Equal(t, circleBefore.Color, after.Color)
			},
		},
		{
			route:    "PUT /api/v1/households/:id",
			name:     "household",
			path:     "/api/v1/households/" + res.household,
			intruder: models.HouseholdInput{Name: "intruder overwrite", Type: "other"},
			owner:    models.HouseholdInput{Name: "owner edit", Type: "other"},
			unchanged: func(t *testing.T) {
				var after models.Household
				require.NoError(t, db.Unscoped().First(&after, "id = ?", res.household).Error)
				assert.Equal(t, householdBefore.Name, after.Name)
				assert.Equal(t, householdBefore.Type, after.Type)
				assert.Equal(t, householdBefore.Address, after.Address)
			},
		},
		{
			route:    "PUT /api/v1/tags/:id",
			name:     "tag",
			path:     "/api/v1/tags/" + res.tag,
			intruder: models.TagInput{Name: "intruder overwrite"},
			owner:    models.TagInput{Name: "owner edit"},
			unchanged: func(t *testing.T) {
				var after models.Tag
				require.NoError(t, db.Unscoped().First(&after, "id = ?", res.tag).Error)
				assert.Equal(t, tagBefore.Name, after.Name)
			},
		},
		{
			route:    "PUT /api/v1/link-field-types/:id",
			name:     "link-field-type",
			path:     "/api/v1/link-field-types/" + res.linkType,
			intruder: models.LinkFieldTypeInput{Name: "intruder overwrite", Protocol: "https://wa.me/{value}", Category: "messaging"},
			owner:    models.LinkFieldTypeInput{Name: "owner edit", Protocol: "https://wa.me/{value}", Category: "messaging"},
			unchanged: func(t *testing.T) {
				var after models.LinkFieldType
				require.NoError(t, db.Unscoped().First(&after, "id = ?", res.linkType).Error)
				assert.Equal(t, linkTypeBefore.Name, after.Name)
				assert.Equal(t, linkTypeBefore.Protocol, after.Protocol)
				assert.Equal(t, linkTypeBefore.Category, after.Category)
			},
		},
		{
			route:    "PUT /api/v1/saved-views/:id",
			name:     "saved-contact-view",
			path:     "/api/v1/saved-views/" + res.savedView,
			intruder: models.SavedContactViewInput{Name: "intruder overwrite", Sort: "name", Order: "asc"},
			owner:    models.SavedContactViewInput{Name: "owner edit", Sort: "name", Order: "asc"},
			unchanged: func(t *testing.T) {
				var after models.SavedContactView
				require.NoError(t, db.First(&after, "id = ?", res.savedView).Error)
				assert.Equal(t, savedViewBefore.Name, after.Name)
				assert.Equal(t, savedViewBefore.Sort, after.Sort)
				assert.Equal(t, savedViewBefore.SortOrder, after.SortOrder)
			},
		},
		{
			route:    "PUT /api/v1/field-definitions/:id",
			name:     "field-definition",
			path:     "/api/v1/field-definitions/" + res.fieldDef,
			intruder: models.FieldDefinitionInput{Label: "intruder overwrite", Key: "matrix_custom", Type: "string"},
			owner:    models.FieldDefinitionInput{Label: "owner edit", Key: "matrix_custom", Type: "string"},
			unchanged: func(t *testing.T) {
				var after models.FieldDefinition
				require.NoError(t, db.Unscoped().First(&after, "id = ?", res.fieldDef).Error)
				assert.Equal(t, fieldDefBefore.Label, after.Label)
				assert.Equal(t, fieldDefBefore.Key, after.Key)
				assert.Equal(t, fieldDefBefore.Type, after.Type)
			},
		},
		{
			route:    "PUT /api/v1/gifts/:id",
			name:     "gift",
			path:     "/api/v1/gifts/" + res.gift,
			intruder: models.GiftInput{EntityID: intruderContact.VCardUID, Description: "intruder overwrite"},
			owner:    models.GiftInput{EntityID: ownerContact.VCardUID, Description: "owner edit"},
			unchanged: func(t *testing.T) {
				var after models.Gift
				require.NoError(t, db.Unscoped().First(&after, "id = ?", res.gift).Error)
				assert.Equal(t, giftBefore.EntityID, after.EntityID)
				assert.Equal(t, giftBefore.Description, after.Description)
				assert.Equal(t, giftBefore.Status, after.Status)
			},
		},
		{
			route: "PUT /api/v1/occasion-obligations/:id",
			name:  "occasion-obligation",
			path:  "/api/v1/occasion-obligations/" + res.occasionObligation,
			intruder: models.OccasionObligationInput{
				EntityID: intruderContact.VCardUID, Kind: "card", Label: "intruder overwrite",
				AnchorMonth: &anchorMonth, AnchorDay: &anchorDay,
			},
			owner: models.OccasionObligationInput{
				EntityID: ownerContact.VCardUID, Kind: "card", Label: "owner edit",
				AnchorMonth: &anchorMonth, AnchorDay: &anchorDay,
			},
			unchanged: func(t *testing.T) {
				var after models.OccasionObligation
				require.NoError(t, db.Unscoped().First(&after, "id = ?", res.occasionObligation).Error)
				assert.Equal(t, obligationBefore.EntityID, after.EntityID)
				assert.Equal(t, obligationBefore.Kind, after.Kind)
				assert.Equal(t, obligationBefore.Label, after.Label)
			},
		},
		{
			route:    "PUT /api/v1/occasion-events/:id",
			name:     "occasion-event",
			path:     "/api/v1/occasion-events/" + res.occasionEvent,
			intruder: models.OccasionEventInput{Title: "intruder overwrite", StartsAt: &occasionStart},
			owner:    models.OccasionEventInput{Title: "owner edit", StartsAt: &occasionStart},
			unchanged: func(t *testing.T) {
				var after models.OccasionEvent
				require.NoError(t, db.Unscoped().First(&after, "id = ?", res.occasionEvent).Error)
				assert.Equal(t, occasionEventBefore.Title, after.Title)
				assert.Equal(t, occasionEventBefore.StartsAt.Unix(), after.StartsAt.Unix())
				assert.Equal(t, occasionEventBefore.Location, after.Location)
			},
		},
		{
			route:    "PUT /api/v1/cadence-policies/:id",
			name:     "cadence-policy",
			path:     "/api/v1/cadence-policies/" + res.cadence,
			intruder: models.CadencePolicyInput{EntityID: intruderContact.VCardUID, TargetIntervalDays: 45},
			owner:    models.CadencePolicyInput{EntityID: ownerContact.VCardUID, TargetIntervalDays: 45},
			unchanged: func(t *testing.T) {
				var after models.CadencePolicy
				require.NoError(t, db.Unscoped().First(&after, "id = ?", res.cadence).Error)
				assert.Equal(t, cadenceBefore.EntityID, after.EntityID)
				assert.Equal(t, cadenceBefore.TargetIntervalDays, after.TargetIntervalDays)
			},
		},
		{
			route:    "PUT /api/v1/data-decay-policies/:id",
			name:     "data-decay-policy",
			path:     "/api/v1/data-decay-policies/" + res.dataDecay,
			intruder: models.DataDecayPolicyInput{EntityID: intruderContact.VCardUID, IntervalDays: 400},
			owner:    models.DataDecayPolicyInput{EntityID: ownerContact.VCardUID, IntervalDays: 400},
			unchanged: func(t *testing.T) {
				var after models.DataDecayPolicy
				require.NoError(t, db.Unscoped().First(&after, "id = ?", res.dataDecay).Error)
				assert.Equal(t, dataDecayBefore.EntityID, after.EntityID)
				assert.Equal(t, dataDecayBefore.IntervalDays, after.IntervalDays)
			},
		},
		{
			route: "PUT /api/v1/webhooks/:id",
			name:  "webhook",
			path:  "/api/v1/webhooks/" + res.webhook,
			intruder: models.WebhookInput{
				Name: "intruder overwrite", URL: "https://intruder.example.com/hook",
				Events: []string{"contact.created"}, IsActive: true,
			},
			owner: models.WebhookInput{
				Name: "owner edit", URL: "https://example.com/owner-hook",
				Events: []string{"contact.created"}, IsActive: true,
			},
			unchanged: func(t *testing.T) {
				var after models.Webhook
				require.NoError(t, db.Unscoped().First(&after, "id = ?", res.webhook).Error)
				assert.Equal(t, webhookBefore.Name, after.Name)
				assert.Equal(t, webhookBefore.URL, after.URL)
				assert.Equal(t, webhookBefore.Events, after.Events)
			},
		},
		{
			route: "PUT /api/v1/external-identities/:id",
			name:  "external-identity",
			path:  "/api/v1/external-identities/" + res.extIdentity,
			intruder: models.ExternalIdentityInput{
				EntityID: intruderContact.VCardUID, System: "immich", ExternalID: "matrix-person-1",
			},
			owner: models.ExternalIdentityInput{
				EntityID: ownerContact.VCardUID, System: "immich", ExternalID: "matrix-person-1",
			},
			unchanged: func(t *testing.T) {
				var after models.ExternalIdentity
				require.NoError(t, db.Unscoped().First(&after, "id = ?", res.extIdentity).Error)
				assert.Equal(t, extIdentityBefore.EntityID, after.EntityID)
				assert.Equal(t, extIdentityBefore.System, after.System)
				assert.Equal(t, extIdentityBefore.ExternalID, after.ExternalID)
			},
		},
		{
			route: "PUT /api/v1/external-activities/:id",
			name:  "external-activity",
			path:  "/api/v1/external-activities/" + res.extActivity,
			intruder: models.ExternalActivityInput{
				EntityID: intruderContact.VCardUID, SourceSystem: "immich",
				ExternalID: "matrix-asset-1", Type: "photo-appearance", OccurredAt: occasionStart,
			},
			owner: models.ExternalActivityInput{
				EntityID: ownerContact.VCardUID, SourceSystem: "immich",
				ExternalID: "matrix-asset-1", Type: "photo-appearance", OccurredAt: occasionStart,
			},
			unchanged: func(t *testing.T) {
				var after models.ExternalActivity
				require.NoError(t, db.Unscoped().First(&after, "id = ?", res.extActivity).Error)
				assert.Equal(t, extActivityBefore.EntityID, after.EntityID)
				assert.Equal(t, extActivityBefore.SourceSystem, after.SourceSystem)
				assert.Equal(t, extActivityBefore.ExternalID, after.ExternalID)
				assert.Equal(t, extActivityBefore.Type, after.Type)
			},
		},
	}

	// --- completeness guard (issue #3479) ---------------------------------
	// The empty-body matrix cannot see past ValidateJSONMiddleware, so every
	// classItem PUT/PATCH route that carries it needs a valid-body probe here.
	chains := handlerChainByRoute(t, router)
	require.NotEmpty(t, chains, "handlerChainByRoute recovered no routes — the gin routing tree was reshaped")
	markerFound := false
	for _, chain := range chains {
		if containsMarker(chain, validateJSONFuncMarker) {
			markerFound = true
			break
		}
	}
	require.Truef(t, markerFound,
		"no handler chain contains %q — the chain-name marker no longer identifies ValidateJSONMiddleware, so this guard would pass vacuously; update it for the current toolchain", validateJSONFuncMarker)
	requireValidatedMutationProbeCoverage(t, chains, buildTable(res), probes)

	for _, probe := range probes {
		t.Run(probe.name, func(t *testing.T) {
			method, _, _ := strings.Cut(probe.route, " ")
			w := sendJSON(t, router, method, probe.path, intruderToken, probe.intruder)
			// A 2xx here is the BOLA itself; a 400 means the intruder body did
			// not reach the ownership check, so the probe proved nothing.
			require.Truef(t, w.Code == http.StatusNotFound || w.Code == http.StatusForbidden,
				"intruder %s with a valid body must be 404/403, got %d: %s", probe.route, w.Code, w.Body.String())
			assertTypedAuthzError(t, w)
			probe.unchanged(t)

			// Positive control: the same route/body shape succeeds for the row
			// owner, so the intruder's rejection above cannot be a validation
			// 400 dressed up as an authorization verdict.
			w = sendJSON(t, router, method, probe.path, ownerToken, probe.owner)
			require.Equalf(t, http.StatusOK, w.Code, "owner %s: %s", probe.route, w.Body.String())
		})
	}
}

// requireValidatedMutationProbeCoverage fails when a classItem PUT/PATCH route
// has ValidateJSONMiddleware in its chain but neither a mutationProbe nor a
// reasoned exemption. Route keys in the failure are the router's own
// "METHOD /path-template", so the message names exactly what to add.
func requireValidatedMutationProbeCoverage(t *testing.T, chains map[string][]string, table map[string]authzRow, probes []mutationProbe) {
	t.Helper()

	covered := make(map[string]bool, len(probes))
	for _, probe := range probes {
		require.NotEmptyf(t, probe.route, "mutation probe %q has no route key — the completeness guard cannot see it", probe.name)
		require.Falsef(t, covered[probe.route], "two mutation probes claim route %q", probe.route)
		covered[probe.route] = true
		_, registered := chains[probe.route]
		require.Truef(t, registered, "mutation probe %q names %q, which is not a registered route", probe.name, probe.route)
	}

	var missing []string
	for _, key := range sortedKeys(chains) {
		method, _, _ := strings.Cut(key, " ")
		if method != http.MethodPut && method != http.MethodPatch {
			continue
		}
		row, ok := table[key]
		if !ok || row.class != classItem {
			// Non-item routes either take no path id (no cross-account row to
			// mutate) or have no authorization row; the matrix owns those.
			continue
		}
		if !containsMarker(chains[key], validateJSONFuncMarker) {
			continue
		}
		if covered[key] {
			continue
		}
		if reason, exempt := mutationProbeExemptions[key]; exempt {
			require.NotEmptyf(t, strings.TrimSpace(reason),
				"mutationProbeExemptions[%q] has a blank reason — an empty value cannot silence the guard", key)
			continue
		}
		missing = append(missing, key)
	}

	require.Emptyf(t, missing,
		"classItem PUT/PATCH route(s) validate the body before the handler, so the empty-body authorization matrix never reaches their ownership check. Add a valid-body mutationProbe for each route (or a reasoned mutationProbeExemptions entry):\n  %s",
		strings.Join(missing, "\n  "))
}

// assertTypedAuthzError checks the response is the structured error envelope
// (not an HTML error page or an empty body) and that its error.code matches the
// status: NOT_FOUND for a scoped 404, FORBIDDEN for a 403.
func assertTypedAuthzError(t *testing.T, w *httptest.ResponseRecorder) {
	t.Helper()

	wantCode := "NOT_FOUND"
	if w.Code == http.StatusForbidden {
		wantCode = "FORBIDDEN"
	}

	var body struct {
		Error struct {
			Code    string `json:"code"`
			Message string `json:"message"`
		} `json:"error"`
	}
	require.NoErrorf(t, json.Unmarshal(w.Body.Bytes(), &body),
		"404/403 response is not the typed error envelope: %s", w.Body.String())
	assert.Equalf(t, wantCode, body.Error.Code,
		"404/403 response carries error.code %q, want %q: %s", body.Error.Code, wantCode, w.Body.String())
	assert.NotEmpty(t, body.Error.Message, "typed error envelope has an empty message: %s", w.Body.String())
}

func sendJSON(t *testing.T, router http.Handler, method, path, token string, body any) *httptest.ResponseRecorder {
	t.Helper()
	b, err := json.Marshal(body)
	require.NoError(t, err)
	req := httptest.NewRequest(method, path, bytes.NewReader(b))
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Authorization", "Bearer "+token)
	req.RemoteAddr = uniqueTestClientIP() + ":1234"
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	return w
}
