package services

import (
	"context"
	"errors"
	"fmt"
	"reflect"
	"strconv"

	"mycorrhizal/config"
	"mycorrhizal/contactmodel"
	apperrors "mycorrhizal/errors"
	"mycorrhizal/logger"
	"mycorrhizal/middleware"
	"mycorrhizal/models"

	"gorm.io/gorm"
)

// Shared contact-record write services (issue #3352, ADR 0047 section 3).
//
// The REST controllers (POST/PUT /contacts, POST /contacts/:id/(un)favorite)
// and the MCP write tools call these functions, so validation, ownership
// scoping, the optimistic-concurrency check, the contact quota and the
// webhook/wedding-sync side effects cannot drift between the two surfaces.
// Both build on SaveContact (issue #2255); neither writes the row directly.

// ErrContactNameRequired is the 400 for a record with no usable name.
func ErrContactNameRequired() *apperrors.AppError {
	return apperrors.ErrValidation("Request validation failed").WithReason(apperrors.ReasonValidationRequestFailed, nil).
		WithDetails("card.name", "at least one name component (kind=given) or name.full is required")
}

// ValidateContactRecordInput runs the struct-tag validation the REST route's
// ValidateJSONMiddleware applies, for callers (the MCP tools) that do not pass
// through that middleware. It returns nil when the input is acceptable.
func ValidateContactRecordInput(in *models.ContactRecordInput) *apperrors.AppError {
	problems := middleware.ValidateStruct(in)
	if len(problems) == 0 {
		return nil
	}
	appErr := apperrors.ErrValidation("Request validation failed").WithReason(apperrors.ReasonValidationRequestFailed, nil)
	for _, p := range problems {
		appErr.WithDetails(p.Field, p.Message)
	}
	return appErr
}

// ValidateContactRecordCard applies the checks that run after struct-tag
// validation on both create and update: periods that cannot be stored (issue
// #2054's sibling, docs/adrs/0025-temporal-periods.md) and address map
// fields. It returns nil when the record is storable.
func ValidateContactRecordCard(card contactmodel.Card, crm contactmodel.CRMEnvelope) *apperrors.AppError {
	if bad := crm.InvalidPeriods(card); len(bad) > 0 {
		return apperrors.ErrValidation("Request validation failed").WithReason(apperrors.ReasonValidationRequestFailed, nil).
			WithDetails("crm.periods", fmt.Sprintf(
				"%d period(s) reference a missing entry, are empty, or end before they start", len(bad)))
	}
	if problems := models.ValidateAddressMapFields(card.Addresses); len(problems) > 0 {
		appErr := apperrors.ErrValidation("Request validation failed").WithReason(apperrors.ReasonValidationRequestFailed, nil)
		for field, reason := range problems {
			appErr = appErr.WithDetails(field, reason)
		}
		return appErr
	}
	return nil
}

// CreateContactFromRecord creates a contact owned by userID from a validated
// record input. It is the body of POST /contacts.
func CreateContactFromRecord(ctx context.Context, db *gorm.DB, cfg config.Config, userID uint, in models.ContactRecordInput) (*models.Contact, *apperrors.AppError) {
	if appErr := ValidateContactRecordCard(in.Card, in.CRM); appErr != nil {
		return nil, appErr
	}
	contact := models.Contact{UserID: userID, Gender: in.Gender}
	models.ApplyRecordToContact(&contact, in.ToRecord(), cfg.ProfilePhotoDir)
	// Firstname is an app-level invariant on Contact itself that the nested
	// input shape has no field-level validator for (see ContactRecordInput).
	if contact.Firstname == "" {
		return nil, ErrContactNameRequired()
	}
	if err := SaveContact(ctx, db, cfg, userID, &contact, false); err != nil {
		var appErr *apperrors.AppError
		if errors.As(err, &appErr) {
			return nil, appErr
		}
		logger.Ctx(ctx).Error().Err(err).Msg("Error saving contact to database")
		return nil, apperrors.ErrDatabase("Failed to save contact").WithError(err)
	}
	return &contact, nil
}

// ContactUpdateOptions tunes UpdateContactFromRecord.
type ContactUpdateOptions struct {
	// PreserveSensitive restores every private/secret element the stored
	// contact has that the submitted record does not carry, and never lets the
	// update delete one (ADR 0047 section 4). The MCP tool sets it: an
	// assistant that read the contact without include_sensitive cannot have
	// seen those elements, so absence must not mean deletion. REST leaves it
	// false: the owner-facing record carries everything, so absence there is
	// a deliberate removal.
	PreserveSensitive bool
}

// UpdateContactFromRecord replaces contact id (owned by userID) with the
// submitted record. ifMatch is the optional ADR 0008 precondition. It is the
// body of PUT /contacts/:id, with the REST order of checks: not found (404),
// stale precondition (412), then record validation (400).
func UpdateContactFromRecord(ctx context.Context, db *gorm.DB, cfg config.Config, userID, id uint, ifMatch string, in models.ContactRecordInput, opts ContactUpdateOptions) (*models.Contact, *apperrors.AppError) {
	var contact models.Contact
	if err := db.Where("user_id = ?", userID).First(&contact, id).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			return nil, apperrors.ErrNotFound("Contact").WithDetails("id", strconv.FormatUint(uint64(id), 10))
		}
		return nil, apperrors.ErrDatabase("Failed to retrieve contact").WithError(err)
	}
	if appErr := CheckIfMatch(ifMatch, contact.Revision); appErr != nil {
		return nil, appErr
	}
	if appErr := ValidateContactRecordCard(in.Card, in.CRM); appErr != nil {
		return nil, appErr
	}

	record := in.ToRecord()
	// Contact.VCardUID is the permanent RFC 6350 UID every UID-keyed graph row
	// references; a changed card.uid would orphan them (issue #2054).
	if record.Card.UID != "" && record.Card.UID != contact.VCardUID {
		return nil, apperrors.ErrConflict("Contact UID cannot be changed").WithReason(apperrors.ReasonContactUIDImmutable, nil).
			WithDetails("field", "card.uid")
	}

	contact.Gender = in.Gender
	ambientBefore := contact.Ambient
	// Echo suppression for a client that stripped the projected ORG/ADR's
	// element ID (issue #2298).
	if err := models.SuppressEntityProjectionEcho(db, &contact, record); err != nil {
		return nil, apperrors.ErrDatabase("Failed to check entity links").WithError(err)
	}
	// Same for RELATED: the graph's projected edges are never stored passthrough
	// (GHSA-vc54-fx27-hrjw).
	if err := models.SuppressRelationshipProjectionEcho(db, &contact, record); err != nil {
		return nil, apperrors.ErrDatabase("Failed to check relationship edges").WithError(err)
	}
	// And for the projected hobby preferences and X- custom fields.
	if err := models.SuppressPreferenceAndFieldProjectionEcho(db, &contact, record); err != nil {
		return nil, apperrors.ErrDatabase("Failed to check preferences and custom fields").WithError(err)
	}
	if err := models.SuppressTagProjectionEcho(db, &contact, record); err != nil {
		return nil, apperrors.ErrDatabase("Failed to check tags").WithError(err)
	}
	if opts.PreserveSensitive {
		PreserveHiddenSensitiveElements(&contact, record)
	}
	models.ApplyRecordToContact(&contact, record, cfg.ProfilePhotoDir)
	if contact.Firstname == "" {
		return nil, ErrContactNameRequired()
	}

	if err := SaveContact(ctx, db, cfg, userID, &contact, ambientBefore); err != nil {
		if appErr := ClassifyRevisionConflict("Contact", err); appErr != nil {
			return nil, appErr
		}
		return nil, apperrors.ErrDatabase("Failed to update contact").WithError(err)
	}
	return &contact, nil
}

// PreserveHiddenSensitiveElements puts back, on the incoming record, every
// private/secret element the stored contact holds that the record does not
// carry (ADR 0047 section 4). Matching is by the stable element id. A
// supplied element with a matching id is the caller's edit and is left
// alone; an omitted one is restored verbatim, so a blind update cannot erase
// it. It covers the Card elements that carry a sensitivity tier: postal
// addresses (Address.Sensitivity) and personalInfo entries (CRM
// personalInfoMeta). Relationship edges, custom-field values and the other
// graph entities are separate rows a contact PUT never touches.
//
// Matching policy (deliberately NOT shared with the CardDAV helpers):
//   - ID match: the CALLER's copy wins. The assistant may have read the
//     contact with include_sensitive, so a supplied element is a deliberate
//     edit. (CardDAV PUT and the subscription sync do the opposite: the server
//     copy wins, because those clients never saw the hidden element.)
//   - ID-less addresses (pre-#1433 data): an incoming address with the same
//     full component list counts as the caller's copy; the normalized line is
//     not consulted.
//   - personalInfo: ID match only, no kind+value fallback and no ID
//     inheritance. If the caller sent no metadata map, the stored one is the
//     starting point; a supplied map is extended, never replaced.
//
// models.PreserveSensitiveAddresses and models.MergePersonalInfoFromRemote are
// the CardDAV PUT counterparts (MergePersonalInfoFromRemote also serves
// services/contact_sync_service.go). They are kept separate because merging
// would change one surface's behaviour; the shared outcomes are guarded by
// controllers/sensitive_preservation_equivalence_test.go (#3715).
func PreserveHiddenSensitiveElements(existing *models.Contact, incoming *contactmodel.Record) {
	if existing == nil || incoming == nil {
		return
	}

	// Addresses.
	have := make(map[string]bool, len(incoming.Card.Addresses))
	for _, a := range incoming.Card.Addresses {
		if a.ID != "" {
			have[a.ID] = true
		}
	}
	var addrs []contactmodel.Address
	for _, a := range existing.Card.Addresses {
		if !models.IsSensitiveSensitivity(a.Sensitivity) || (a.ID != "" && have[a.ID]) {
			continue
		}
		// A pre-#1433 address has no element id, so there is nothing stable to
		// match on. If the caller sent an entry with the same full component
		// list, that is their copy of this address (perhaps with a
		// non-identifying field edited): leave it alone instead of appending a
		// second copy.
		if a.ID == "" && addressComponentsPresent(incoming.Card.Addresses, a) {
			continue
		}
		if addrs == nil {
			addrs = append([]contactmodel.Address(nil), incoming.Card.Addresses...)
		}
		addrs = append(addrs, a)
	}
	if addrs != nil {
		incoming.Card.Addresses = addrs
	}

	// PersonalInfo: sensitivity lives in the CRM envelope metadata.
	storedMeta := existing.CRM.PersonalInfoMeta
	if len(storedMeta) == 0 {
		return
	}
	present := make(map[string]bool, len(incoming.Card.PersonalInfo))
	for _, e := range incoming.Card.PersonalInfo {
		if e.ID != "" {
			present[e.ID] = true
		}
	}
	var entries []contactmodel.PersonalInfo
	var restored []string
	for _, e := range existing.Card.PersonalInfo {
		meta, ok := storedMeta[e.ID]
		if !ok || e.ID == "" || present[e.ID] || !models.IsSensitiveSensitivity(meta.Sensitivity) {
			continue
		}
		if entries == nil {
			entries = append([]contactmodel.PersonalInfo(nil), incoming.Card.PersonalInfo...)
		}
		entries = append(entries, e)
		restored = append(restored, e.ID)
	}
	if entries == nil {
		return
	}
	incoming.Card.PersonalInfo = entries
	// An absent meta map means "keep the stored one" on write; once restored
	// entries need their metadata, start from the stored map so the normal
	// entries' metadata is not lost, otherwise extend the supplied map.
	meta := make(map[string]contactmodel.PersonalInfoMeta, len(incoming.Envelope.PersonalInfoMeta)+len(restored))
	if incoming.Envelope.PersonalInfoMeta == nil {
		for id, m := range storedMeta {
			meta[id] = m
		}
	} else {
		for id, m := range incoming.Envelope.PersonalInfoMeta {
			meta[id] = m
		}
	}
	for _, id := range restored {
		meta[id] = storedMeta[id]
	}
	incoming.Envelope.PersonalInfoMeta = meta
}

// SetContactFavorite sets contact id's favourite flag (owned by userID). It
// uses Update, not UpdateColumn, so the model hooks fire (ETag bump, audit,
// change feed, CardDAV), exactly as the REST handlers always did.
func SetContactFavorite(db *gorm.DB, userID, id uint, favorite bool) (*models.Contact, *apperrors.AppError) {
	var contact models.Contact
	if err := db.Where("user_id = ?", userID).First(&contact, id).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			return nil, apperrors.ErrNotFound("Contact").WithDetails("id", strconv.FormatUint(uint64(id), 10))
		}
		return nil, apperrors.ErrDatabase("Failed to retrieve contact").WithError(err)
	}
	if err := db.Model(&contact).Update("is_favorite", favorite).Error; err != nil {
		if favorite {
			return nil, apperrors.ErrDatabase("Failed to favorite contact").WithError(err)
		}
		return nil, apperrors.ErrDatabase("Failed to unfavorite contact").WithError(err)
	}
	contact.IsFavorite = favorite
	return &contact, nil
}

// addressComponentsPresent reports whether any candidate carries exactly the
// stored address's component list. It is the id-less legacy-address fallback:
// components are the stable content of a postal address, so an edited label or
// context still matches while a genuinely different address does not.
func addressComponentsPresent(candidates []contactmodel.Address, stored contactmodel.Address) bool {
	for _, c := range candidates {
		if reflect.DeepEqual(c.Components, stored.Components) {
			return true
		}
	}
	return false
}
