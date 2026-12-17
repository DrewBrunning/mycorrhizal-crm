package controllers

import (
	"errors"
	"fmt"
	"mycorrhizal/contactmodel"
	apperrors "mycorrhizal/errors"
	"mycorrhizal/internal/clock"
	"mycorrhizal/logger"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"mycorrhizal/services"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"

	"github.com/gin-gonic/gin"
	"gorm.io/gorm"
)

// contactListColumns adds updated_at to the slim projection — the cursor
// (updated_at, id) needs it to build the response's next_cursor. Fresh slice
// per var so appends can never leak into models.ContactSummaryColumns'
// backing array.
var contactListColumns = append(append([]string{}, models.ContactSummaryColumns...), "updated_at")

// contactNameSortedColumns additionally selects sort_name — the T73 name-sort
// cursor (sort_name, id) needs it to build the response's next_cursor.
var contactNameSortedColumns = append(append([]string{}, contactListColumns...), "sort_name")

// contactCreatedSortedColumns additionally selects created_at — the
// issue-#1762 "recently added" cursor (created_at, id) needs it to build the
// response's next_cursor.
var contactCreatedSortedColumns = append(append([]string{}, contactListColumns...), "created_at")

// contactFeedColumns additionally selects deleted_at so the ?since= change
// feed can mark tombstones (Unscoped rows whose deleted_at is set).
var contactFeedColumns = append(append([]string{}, contactListColumns...), "deleted_at")

// contactInfoClause is the T103 "has contact info" predicate: at least one of
// a non-empty flat email, a non-empty flat phone, or a non-empty entry in the
// emails, phones or urls JSON arrays. Reading the flat scalars AND the arrays
// is deliberate — the flat columns are derived from [0] of each array, so
// they cover the common case cheaply, but a contact whose only email arrived
// via a path that didn't populate the scalar must still count. The flat legs
// COALESCE the NULL-able scalars to ” (raw-SQL/legacy rows can store NULL
// where GORM writes ”): without it, `length(trim(NULL)) > 0` is NULL, which
// the hidden-count query's `NOT (clause)` turns into NULL too — such a row is
// excluded from the visible list but silently NOT counted as hidden, so the
// "N contacts hidden" disclosure under-reports. No args.
var contactInfoClause = `(
	length(trim(COALESCE(email, ''))) > 0
	OR length(trim(COALESCE(phone, ''))) > 0
	OR (json_valid(emails) AND EXISTS (SELECT 1 FROM json_each(contacts.emails) WHERE length(trim(json_extract(json_each.value, '$.value'))) > 0))
	OR (json_valid(phones) AND EXISTS (SELECT 1 FROM json_each(contacts.phones) WHERE length(trim(json_extract(json_each.value, '$.value'))) > 0))
	OR (json_valid(urls) AND EXISTS (SELECT 1 FROM json_each(contacts.urls) WHERE length(trim(json_extract(json_each.value, '$.value'))) > 0))
 )`

// rejectInvalidPeriods aborts with a 400 and returns true when the submitted
// CRMEnvelope carries a period that cannot be stored: both endpoints absent, a
// reversed range, or an EntryID that does not resolve to an entry of its Kind
// on the submitted Card (docs/adrs/0025-temporal-periods.md). A reference that
// cannot resolve is a caller error, never a silent drop — the degradation
// policy's drop-with-warning applies to export formats, not to user input.
func rejectInvalidPeriods(c *gin.Context, card contactmodel.Card, crm contactmodel.CRMEnvelope) bool {
	bad := crm.InvalidPeriods(card)
	if len(bad) == 0 {
		return false
	}
	apperrors.AbortWithError(c, apperrors.ErrValidation("Request validation failed").WithReason(apperrors.ReasonValidationRequestFailed, nil).
		WithDetails("crm.periods", fmt.Sprintf(
			"%d period(s) reference a missing entry, are empty, or end before they start", len(bad))))
	return true
}

func CreateContact(c *gin.Context) {
	// Save to the database
	db := c.MustGet("db").(*gorm.DB)

	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	// Get validated input from validation middleware., this
	// is the new nested Card/CRM shape (models.ContactRecordInput), not the
	// old flat models.ContactInput.
	input, err := middleware.GetValidated[models.ContactRecordInput](c)
	if err != nil {
		apperrors.AbortWithError(c, err)
		return
	}

	if rejectInvalidPeriods(c, input.Card, input.CRM) {
		return
	}
	if rejectInvalidAddressMapFields(c, input.Card) {
		return
	}

	contact := models.Contact{UserID: userID, Gender: input.Gender}
	models.ApplyRecordToContact(&contact, input.ToRecord(), currentConfig(c).ProfilePhotoDir)

	// Firstname is checked here (not via a struct tag on the nested input —
	// see ContactRecordInput's doc comment for why) because it's an
	// app-level invariant on Contact itself (existing `validate:"required"`
	// tag on models.Contact.Firstname, previously enforced indirectly by the
	// old flat ContactInput requiring it directly) that the new nested shape
	// has no simple field-level equivalent for: "at least one given-name
	// component, or a Name.Full, is present" is a derived condition, not a
	// single field.
	if contact.Firstname == "" {
		apperrors.AbortWithError(c, apperrors.ErrValidation("Request validation failed").WithReason(apperrors.ReasonValidationRequestFailed, nil).WithDetails("card.name", "at least one name component (kind=given) or name.full is required"))
		return
	}

	// services.SaveContact is shared with the CardDAV PUT (issue #2255): the
	// opt-in contact quota (issue #2261), the write, the wedding-anniversary
	// -> married LifeEvent mirror (services/wedding_sync.go) and the
	// contact.created webhook.
	if err := services.SaveContact(c.Request.Context(), db, currentConfig(c), userID, &contact, false); err != nil {
		var appErr *apperrors.AppError
		if errors.As(err, &appErr) {
			apperrors.AbortWithError(c, appErr)
			return
		}
		logger.FromContext(c).Error().Err(err).Msg("Error saving contact to database")
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to save contact").WithError(err))
		return
	}
	c.JSON(http.StatusCreated, gin.H{"message": "Contact created successfully", "contact": models.NewContactRecordResponse(&contact, currentConfig(c).ProfilePhotoDir, db)})
}

// applyContactSearch filters a contacts query by a free-text term. The base
// clause is LIKE-based substring matching over flat columns; T85
// (T85) ORs in an FTS5
// prefix-token match on contacts_fts, narrowing the same row set the LIKE
// clause narrows rather than replacing it — see the ticket's "FTS as a
// filter, not a ranker" decision and its "LIKE and FTS do not match the same
// rows" trap. LIKE alone finds "Joanne" for "ann" (substring); FTS alone does
// not (token-prefix). ORing keeps every match that worked before this ticket
// and adds the FTS matches on top.
func applyContactSearch(query *gorm.DB, userID uint, searchTerm string) *gorm.DB {
	like := "%" + searchTerm + "%"

	clause := "firstname LIKE ? OR lastname LIKE ? OR nickname LIKE ? " +
		"OR (firstname || ' ' || lastname) LIKE ? OR (nickname || ' ' || lastname) LIKE ? " +
		"OR email LIKE ? OR phone LIKE ? " +
		// T38: address text is searchable through the denormalized
		// addresses_flat column (populated by Contact.BeforeSave and
		// backfilled by migration 000010), the same flat-column surface
		// contacts_fts indexes.
		"OR addresses_flat LIKE ? " +
		"OR (json_valid(emails) AND EXISTS (SELECT 1 FROM json_each(contacts.emails) WHERE json_extract(json_each.value, '$.value') LIKE ?))"
	args := []interface{}{like, like, like, like, like, like, like, like, like}

	// T69: phone matching goes through the denormalized phones_normalized
	// column (populated by Contact.BeforeSave from every Phones[] entry,
	// backfilled by migration 000020). A raw substring match on the normalized
	// column already covers the flat primary scalar's digits; when the search
	// term is itself phone-shaped, it is additionally normalized to its digit
	// string + PhoneKey so punctuation/grouping/country-code differences
	// between the query and the stored value no longer hide a match.
	// The flat `phone LIKE ?` clause above is kept for rows that only ever had
	// the legacy scalar set (their phones JSON, and hence their normalized
	// column, may be empty).
	clause += " OR phones_normalized LIKE ?"
	args = append(args, like)
	if digits, key, ok := services.PhoneQueryTokens(searchTerm); ok {
		clause += " OR phones_normalized LIKE ?"
		args = append(args, "%"+digits+"%")
		if key != "" && key != digits {
			clause += " OR phones_normalized LIKE ?"
			args = append(args, "%"+key+"%")
		}
	}

	// T85: gate the FTS clause at two runes, matching services.Search's own
	// gate (search_service.go) — below that, this is LIKE-only, which is
	// exactly today's (pre-T85) behavior, so a one-character search does not
	// change at all. contacts_fts indexes archived and soft-deleted rows, so
	// this subquery is not trusted to filter them — the outer query's
	// existing `archived` Where and GORM's default soft-delete scope do that,
	// and they still apply here because this whole clause is only ever
	// ANDed onto the outer query, never a replacement for it.
	if len([]rune(strings.TrimSpace(searchTerm))) >= 2 {
		if match, ok := services.ContactFTSMatch(searchTerm); ok {
			// contacts_fts.user_id is redundant with the outer query's own
			// `user_id = ?` scope, but included anyway — defense-in-depth
			// matching the double-scoping services.Search already does, and
			// the ticket's own highest-risk-part callout.
			clause += " OR contacts.id IN (SELECT rowid FROM contacts_fts WHERE contacts_fts MATCH ? AND contacts_fts.user_id = ?)"
			args = append(args, match, userID)
		}
	}

	return query.Where(clause, args...)
}

// maxContactOffset bounds ?offset= so a hostile value can't make SQLite walk
// an unbounded skip; 100000 rows is far past any personal address book.
const maxContactOffset = 100000

// contactListFilters is the parsed, validated filter half of GET /contacts —
// everything that narrows the row set, without sort/cursor/pagination or
// response-shape include flags. GET /contacts/counts parses the exact same
// struct, so a count equals the list's include_total under the same params
// (backend trap: duplicated query logic drifts).
type contactListFilters struct {
	includeArchived bool
	archivedOnly    bool
	favorites       bool
	searchTerm      string
	circle          string
	circleLegacy    string
	entityID        string
	hasContactInfo  bool
}

// parseContactListFilters reads and validates the list's filter parameters.
// Both list endpoints call it; adding a filter here is the only way to add one
// to either surface.
func parseContactListFilters(c *gin.Context) (contactListFilters, *apperrors.AppError) {
	var f contactListFilters
	f.includeArchived = c.Query("include_archived") == "true"
	f.archivedOnly = c.Query("archived") == "true"
	f.favorites = c.Query("favorites") == "true"
	f.circle = c.Query("circle")
	f.circleLegacy = c.Query("circle_legacy")
	f.entityID = c.Query("entity_id")

	// `q` is the counts endpoint's documented alias for the list's `search`
	// term (issue #3255). search wins when both are present, so existing list
	// callers keep their exact semantics.
	searchTerm := c.Query("search")
	if searchTerm == "" {
		searchTerm = c.Query("q")
	}
	if searchTerm != "" {
		// I18N-02: fold to NFC (the storage form) before the rune-length gate
		// and applyContactSearch, so the LIKE arms — byte comparisons — see a
		// term comparable with every stored name regardless of the encoding
		// the client sent. Folding cannot lengthen a term (NFC composes
		// combining sequences), so the length check stays conservative.
		searchTerm = services.NormalizeSearchTerm(searchTerm)
		if len([]rune(searchTerm)) > services.MaxSearchTermLen {
			return f, apperrors.ErrInvalidInput("search", fmt.Sprintf("search must be at most %d characters", services.MaxSearchTermLen)).WithReason(apperrors.ReasonContactSearchTooLong, map[string]any{"max": services.MaxSearchTermLen})
		}
		f.searchTerm = searchTerm
	}

	switch c.Query("has_contact_info") {
	case "", "false":
	case "true":
		f.hasContactInfo = true
	default:
		return f, apperrors.ErrInvalidInput("has_contact_info", "must be one of: true, false").WithReason(apperrors.ReasonContactHasContactInfoInvalid, nil)
	}
	return f, nil
}

// applyContactBaseFilters applies the archive/search/circle/entity predicates
// shared by both list surfaces. Favorites and the contact-info predicate are
// separate because counts needs to count those two variants independently.
func applyContactBaseFilters(query *gorm.DB, userID uint, f contactListFilters) *gorm.DB {
	if !f.includeArchived {
		if f.archivedOnly {
			query = query.Where("archived = ?", true)
		} else {
			query = query.Where("archived = ?", false)
		}
	}
	if f.searchTerm != "" {
		query = applyContactSearch(query, userID, f.searchTerm)
	}
	if f.circle != "" {
		query = query.Where(`EXISTS (
			SELECT 1 FROM circle_members cm
			JOIN circles c ON cm.circle_id = c.id AND c.user_id = ?
			WHERE cm.member_vcard_uid = contacts.vcard_uid AND c.name = ?
		)`, userID, f.circle)
	}
	// ?entity_id= (issue #2297, ADR 0043 decision 10): contacts holding a live
	// link to this entity. Both the link and the entity are matched by the
	// caller's user_id inside the query, so a foreign or trashed entity id
	// matches nothing.
	if f.entityID != "" {
		query = query.Where(`EXISTS (
			SELECT 1 FROM contact_entity_links cel
			JOIN entities en ON en.id = cel.entity_id AND en.user_id = ? AND en.deleted_at IS NULL
			WHERE cel.contact_vcard_uid = contacts.vcard_uid AND cel.user_id = ?
			  AND cel.entity_id = ? AND cel.deleted_at IS NULL
		)`, userID, userID, f.entityID)
	}
	// Temporary legacy filter for T2 triage migration — reads from the
	// old flat contacts.circles JSON column. Remove once migration is complete.
	if f.circleLegacy != "" {
		query = query.Where("EXISTS (SELECT 1 FROM json_each(contacts.circles) WHERE json_each.value = ?)", f.circleLegacy)
	}
	return query
}

// applyContactFavoritesFilter narrows to the caller's favorite contacts
// (issue #173), composing with every base predicate.
func applyContactFavoritesFilter(query *gorm.DB, f contactListFilters) *gorm.DB {
	if f.favorites {
		return query.Where("is_favorite = ?", true)
	}
	return query
}

func GetContacts(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)

	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	// ?vcard_uid= (repeatable) is a batch by-VCardUID lookup, short-circuiting
	// the rest of this handler's search/sort/pagination/includes logic
	// entirely -- it exists for callers (e.g. the RelationshipEdge frontend)
	// that already know exactly which contacts they need to resolve
	// a Contact.VCardUID reference back into a displayable name, and have no
	// use for the list-view machinery below. Bounded by how many UIDs were
	// requested, not paginated. Respects include_archived like the rest of
	// this handler (an edge can point at an archived contact). Deliberately
	// NOT migrated to cursor pagination (T17) — it is not a list view.
	if vcardUIDs := c.QueryArray("vcard_uid"); len(vcardUIDs) > 0 {
		query := db.Model(&models.Contact{}).Where("user_id = ? AND vcard_uid IN ?", userID, vcardUIDs).
			Select(models.ContactSummaryColumns)
		if c.Query("include_archived") != "true" {
			query = query.Where("archived = ?", false)
		}
		var contacts []models.Contact
		if err := query.Find(&contacts).Error; err != nil {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve contacts").WithError(err))
			return
		}
		items := make([]models.ContactSummary, len(contacts))
		for i := range contacts {
			items[i] = models.NewContactSummary(&contacts[i])
		}
		c.JSON(http.StatusOK, gin.H{
			"contacts": items,
			"total":    int64(len(items)),
			"page":     1,
			"limit":    len(items),
		})
		return
	}

	// NOTE: the fields= partial-projection param is gone (docs/adrs/0001-neutral-hub-and-spoke-contact-model.md) — deliberately, not
	// an oversight. It is simply no longer read; a request that still sends
	// it is not rejected, it just has no effect. The fixed ContactSummary
	// shape (below) now serves the reason fields= existed (avoiding
	// over-fetch on a list view) — see models.ContactSummaryColumns.

	// T17: cursor pagination. The list endpoint pages by (updated_at, id) and
	// the ?since= query turns it into a change feed: everything the user's
	// data changed after the cursor, including soft-deleted rows (tombstones),
	// ordered forward so a replica can replay history. An exact `total` count
	// is deliberately gone from this endpoint — it is expensive on the
	// unboundedly-growing contacts table, and that is the usual thing cursor
	// pagination gives up.
	//
	// T73: an optional ?sort= adds a second cursor shape — "name" orders by
	// the denormalized sort_name key (a second cursor shape, not a generalized
	// one). Default stays "updated_at"; changing the web default is T77's
	// call, and only for new sessions.
	sort, err := parseContactSort(c)
	if err != nil {
		apperrors.AbortWithError(c, err)
		return
	}
	nameSorted := sort == "name"
	createdSorted := sort == "created_at"

	// Parse/validate every list filter through the same builder the counts
	// endpoint uses, so the two surfaces cannot drift. The ?since= change feed
	// ignores the filters' row narrowing, but a malformed value is still a 400
	// (the same shared parse the list has always used).
	filters, err := parseContactListFilters(c)
	if err != nil {
		apperrors.AbortWithError(c, err)
		return
	}

	params, err := GetCursorParamsForSort(c, sort)
	if err != nil {
		apperrors.AbortWithError(c, err)
		return
	}

	// #2188: ?offset= and ?include_total=true are additive, opt-in params that
	// let the web Contacts page render page numbers and a total count over the
	// cursor-ordered list. Absent, the response is byte-identical to before.
	// offset is an alternative to ?cursor= / ?since= (a position can't be both
	// "after this row" and "N rows in"), so combining them is a 400.
	offset := 0
	if raw := c.Query("offset"); raw != "" {
		n, convErr := strconv.Atoi(raw)
		if convErr != nil || n < 0 || n > maxContactOffset {
			apperrors.AbortWithError(c, apperrors.ErrInvalidInput("offset", fmt.Sprintf("offset must be an integer between 0 and %d", maxContactOffset)).WithReason(apperrors.ReasonValidationInvalid, nil))
			return
		}
		if n > 0 && (c.Query("cursor") != "" || params.Since) {
			apperrors.AbortWithError(c, apperrors.ErrInvalidInput("offset", "offset cannot be combined with cursor or since").WithReason(apperrors.ReasonValidationInvalid, nil))
			return
		}
		offset = n
	}
	includeTotal := false
	switch c.Query("include_total") {
	case "", "false":
	case "true":
		includeTotal = true
	default:
		apperrors.AbortWithError(c, apperrors.ErrInvalidInput("include_total", "must be one of: true, false").WithReason(apperrors.ReasonValidationInvalid, nil))
		return
	}

	// T73: the ?since= change feed is sync state, not browsing — it has no
	// name-ordered cursor to resume from and no UpdatedAt for the purge
	// retention window to age-check against (CheckFeedCursorAge below).
	// Decided: sort=name combined with ?since= is a 400, NOT a silent
	// fallback to (updated_at, id) — a sync client would believe it held a
	// name-ordered feed and quietly diverge.
	if params.Since && (nameSorted || createdSorted) {
		apperrors.AbortWithError(c, apperrors.ErrInvalidInput("sort", "sort=name and sort=created_at cannot be combined with since=").WithReason(apperrors.ReasonContactSortSinceConflict, nil))
		return
	}
	if err := CheckFeedCursorAge(c, params); err != nil {
		apperrors.AbortWithError(c, err)
		return
	}

	// Change feed (?since=): return every row changed after the cursor —
	// created, updated, AND soft-deleted (read via Unscoped, marked
	// deleted:true) — regardless of archive state or search/circle filters.
	// A replica needs the complete picture, not a filtered view.
	if params.Since {
		query := db.Unscoped().Model(&models.Contact{}).
			Where("user_id = ?", userID).
			Select(contactFeedColumns)
		if params.Cursor != nil {
			id, ok := parseCursorID(params.Cursor)
			if !ok {
				apperrors.AbortWithError(c, apperrors.ErrInvalidInput("since", "cursor id is malformed").WithReason(apperrors.ReasonValidationCursorMalformed, nil))
				return
			}
			pred, t, idv := cursorPredicate("contacts", params.Cursor, id, false)
			query = query.Where(pred, t, idv)
		}
		query = cursorOrderBy(query, "contacts", false).Limit(params.Limit + 1)

		var contacts []models.Contact
		if err := query.Find(&contacts).Error; err != nil {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve contacts").WithError(err))
			return
		}
		nextCursor := ""
		if len(contacts) > params.Limit {
			contacts = contacts[:params.Limit]
			nextCursor = EncodeCursor(contacts[len(contacts)-1].UpdatedAt, contacts[len(contacts)-1].ID)
		}
		items := make([]models.ContactSummary, len(contacts))
		for i := range contacts {
			items[i] = models.NewContactSummary(&contacts[i])
			items[i].Deleted = contacts[i].DeletedAt.Valid
		}
		c.JSON(http.StatusOK, gin.H{
			"contacts":    items,
			"next_cursor": nextCursor,
			"limit":       params.Limit,
			"sync":        buildSyncMeta(SyncModeIncremental),
		})
		return
	}

	// Parse relationships to include with validation. This
	// mechanic is preserved exactly as-is; only the per-item shape changes
	// (ContactSummary, extended to ContactSummaryWithRelations when any
	// includes= relation is requested).
	//
	// "relationships" was removed from this map: the legacy
	// models.Relationship include had zero remaining frontend callers (the
	// RelationshipEdge UI fetches via its own /relationship-edges endpoint,
	// never by requesting this field). Matches this file's own fields=
	// precedent above -- a client still sending includes=relationships just
	// gets no match for that token, not an error.
	var relationshipMap = map[string]bool{
		"notes":      false,
		"activities": false,
		"reminders":  false,
	}
	includes := c.Query("includes")
	includesRequested := false
	for _, rel := range strings.Split(includes, ",") {
		if _, exists := relationshipMap[rel]; exists {
			relationshipMap[rel] = true
			includesRequested = true
		}
	}

	// T73: name sort needs sort_name in the projection (to build the
	// next_cursor) and in the ORDER BY.
	columns := contactListColumns
	if nameSorted {
		columns = contactNameSortedColumns
	} else if createdSorted {
		columns = contactCreatedSortedColumns
	}
	var contacts []models.Contact
	query := applyContactBaseFilters(
		db.Model(&models.Contact{}).Where("user_id = ?", userID).Select(columns),
		userID,
		filters,
	)
	query = applyContactFavoritesFilter(query, filters)

	// T103: ?has_contact_info=true narrows the list to contacts you can
	// actually contact (contactInfoClause). The hidden count is computed over
	// the same filter scope (archive/search/circle) WITHOUT the predicate and
	// WITHOUT the resume cursor, so it reflects the whole set the user is
	// looking at, not the page they are on — the web client renders it as
	// "N contacts without contact info are hidden" so a default-on filter
	// never reads as silently lost data. Session() clones the builder so the
	// count does not pollute the Find below; hidden_count is only present in
	// the response while the filter is active.
	hiddenCount := int64(0)
	if filters.hasContactInfo {
		countQuery := query.Session(&gorm.Session{})
		countQuery = countQuery.Where("NOT " + contactInfoClause)
		if err := countQuery.Count(&hiddenCount).Error; err != nil {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to count hidden contacts").WithError(err))
			return
		}
		query = query.Where(contactInfoClause)
	}

	// #2188: exact total of the filtered set (after every filter, before the
	// cursor/offset), opt-in because COUNT(*) is the cost cursor paging avoids.
	total := int64(0)
	if includeTotal {
		if err := query.Session(&gorm.Session{}).Count(&total).Error; err != nil {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to count contacts").WithError(err))
			return
		}
	}

	// T17: resume-after cursor. Default order is (updated_at, id), so the
	// cursor position maps directly onto the ordering. T73: sort=name uses
	// the (sort_name, id) key and its own cursor shape — never mixed. Applied
	// after the filters (and the T103 count) so the hidden count can be
	// computed over the whole filtered set; WHERE clauses are ANDed, so the
	// ordering between filters and cursor is semantically irrelevant.
	desc := params.Order == "desc"
	if params.NameCursor != nil {
		id, ok := parseUintID(params.NameCursor.ID)
		if !ok {
			apperrors.AbortWithError(c, apperrors.ErrInvalidInput("cursor", "cursor id is malformed").WithReason(apperrors.ReasonValidationCursorMalformed, nil))
			return
		}
		pred, t, idv := nameCursorPredicate("contacts", params.NameCursor, id, desc)
		query = query.Where(pred, t, idv)
	} else if params.CreatedCursor != nil {
		id, ok := parseCursorID(params.CreatedCursor)
		if !ok {
			apperrors.AbortWithError(c, apperrors.ErrInvalidInput("cursor", "cursor id is malformed").WithReason(apperrors.ReasonValidationCursorMalformed, nil))
			return
		}
		pred, t, idv := createdAtCursorPredicate("contacts", params.CreatedCursor, id, desc)
		query = query.Where(pred, t, idv)
	} else if params.Cursor != nil {
		id, ok := parseCursorID(params.Cursor)
		if !ok {
			apperrors.AbortWithError(c, apperrors.ErrInvalidInput("cursor", "cursor id is malformed").WithReason(apperrors.ReasonValidationCursorMalformed, nil))
			return
		}
		pred, t, idv := cursorPredicate("contacts", params.Cursor, id, desc)
		query = query.Where(pred, t, idv)
	}

	// Preload requested relationships
	for rel, include := range relationshipMap {
		if include {
			switch rel {
			case "notes":
				query = query.Preload("Notes", "notes.user_id = ?", userID)
			case "activities":
				query = query.Preload("Activities", "activities.user_id = ?", userID)
			case "reminders":
				query = query.Preload("Reminders", preloadUserReminders(userID))
			}
		}
	}

	// Execute query. Fetch one extra row so next_cursor presence is exact:
	// a full page may still be the last page, and a partial page never has
	// more.
	if nameSorted {
		query = nameCursorOrderBy(query, "contacts", desc)
	} else if createdSorted {
		query = createdAtCursorOrderBy(query, "contacts", desc)
	} else {
		query = cursorOrderBy(query, "contacts", desc)
	}
	query = query.Limit(params.Limit + 1)
	if offset > 0 {
		query = query.Offset(offset)
	}
	if err := query.Find(&contacts).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve contacts").WithError(err))
		return
	}
	nextCursor := ""
	if len(contacts) > params.Limit {
		contacts = contacts[:params.Limit]
		last := contacts[len(contacts)-1]
		if nameSorted {
			nextCursor = EncodeNameCursor(last.SortName, last.ID)
		} else if createdSorted {
			nextCursor = EncodeCreatedCursor(last.CreatedAt, last.ID)
		} else {
			nextCursor = EncodeCursor(last.UpdatedAt, last.ID)
		}
	}

	// Map contacts to the slim ContactSummary shape: plain
	// ContactSummary normally, or ContactSummaryWithRelations when includes=
	// requested at least one relation — never the full Card,
	// binding "list returns []ContactSummary, not the full Card" rule.
	if includesRequested {
		items := make([]models.ContactSummaryWithRelations, len(contacts))
		for i := range contacts {
			items[i] = models.NewContactSummaryWithRelations(&contacts[i])
		}
		resp := gin.H{
			"contacts":    items,
			"next_cursor": nextCursor,
			"limit":       params.Limit,
			"sync":        buildSyncMeta(SyncModeIncremental),
		}
		if filters.hasContactInfo {
			resp["hidden_count"] = hiddenCount
		}
		if includeTotal {
			resp["total"] = total
		}
		c.JSON(http.StatusOK, resp)
		return
	}

	items := make([]models.ContactSummary, len(contacts))
	for i := range contacts {
		items[i] = models.NewContactSummary(&contacts[i])
	}
	resp := gin.H{
		"contacts":    items,
		"next_cursor": nextCursor,
		"limit":       params.Limit,
		"sync":        buildSyncMeta(SyncModeIncremental),
	}
	if filters.hasContactInfo {
		resp["hidden_count"] = hiddenCount
	}
	if includeTotal {
		resp["total"] = total
	}
	c.JSON(http.StatusOK, resp)
}

// GetContactCounts returns the three quick-filter totals for exactly the row
// set GET /contacts is browsing (issue #3255). It deliberately reuses
// parseContactListFilters/applyContactBaseFilters rather than copying the
// WHERE clauses: the list's include_total and these counts must agree for the
// same q/search, circle and archived params.
//
// include_sensitive is accepted for query-surface parity. Contact rows carry
// no sensitivity tier — sensitivity belongs to addresses and linked records —
// so it cannot change a contact count; the owner-view list does not filter on
// it either. The parameter is read here so a future sensitivity-tiered
// predicate has one shared place to land.
func GetContactCounts(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)

	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	filters, err := parseContactListFilters(c)
	if err != nil {
		apperrors.AbortWithError(c, err)
		return
	}
	_ = includeSensitiveRequested(c)

	base := applyContactBaseFilters(
		db.Model(&models.Contact{}).Where("user_id = ?", userID),
		userID,
		filters,
	)

	var all, favorites, hasContactInfo int64
	if err := base.Session(&gorm.Session{}).Count(&all).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to count contacts").WithError(err))
		return
	}
	if err := base.Session(&gorm.Session{}).Where("is_favorite = ?", true).Count(&favorites).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to count favorite contacts").WithError(err))
		return
	}
	if err := base.Session(&gorm.Session{}).Where(contactInfoClause).Count(&hasContactInfo).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to count contacts with contact info").WithError(err))
		return
	}

	c.JSON(http.StatusOK, gin.H{
		"all":              all,
		"favorites":        favorites,
		"has_contact_info": hasContactInfo,
	})
}

func GetContactsRandom(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)

	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	var selectedFields = []string{"ID", "firstname", "lastname", "nickname", "circles", "photo_thumbnail"}

	var contacts []models.Contact
	query := services.ExcludeSelfContact(
		db.Model(&models.Contact{}).Where("user_id = ?", userID).Where("archived = ?", false),
		userID,
	)

	if len(selectedFields) > 0 {
		query = query.Select(selectedFields)
	}

	// Get 5 random contacts
	query = query.Order("RANDOM()").Limit(5)

	// Execute query
	if err := query.Find(&contacts).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve contacts").WithError(err))
		return
	}

	// Map to response with photo thumbnail
	contactResponses := make([]models.ContactResponse, len(contacts))
	for i, contact := range contacts {
		contactResponses[i] = models.ContactResponse{
			Contact:        contact,
			PhotoThumbnail: contact.PhotoThumbnail,
		}
	}

	// Respond with random contacts
	c.JSON(http.StatusOK, gin.H{
		"contacts": contactResponses,
	})
}

func GetUpcomingBirthdays(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)

	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	now, ok := viewerNow(c)
	if !ok {
		return
	}
	birthdays, err := services.GetUpcomingBirthdays(db, userID, now)
	if err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve upcoming birthdays").WithError(err))
		return
	}

	c.JSON(http.StatusOK, gin.H{
		"birthdays": birthdays,
	})
}

func GetContact(c *gin.Context) {
	id, ok := requirePathUintID(c, "id")
	if !ok {
		return
	}

	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	db := c.MustGet("db").(*gorm.DB)

	// NOTE: fields= is gone here too — the detail endpoint now always
	// returns the full neutral Record/Card (ContactRecordResponse), which is
	// what fields= partial-fetching existed to approximate a slice of.
	//
	// Preload behavior: kept exactly as the  "no fields=" branch
	// (always preload all associations) — dedicated endpoints like
	// GET /contacts/:id/notes already exist and may make this redundant for
	// some callers, but changing that is a separate, larger decision this WP
	// doesn't need to make; preserving existing behavior here is the safer
	// default for backward compat.
	//
	// Relationships is no longer preloaded here — the legacy
	// models.Relationship association had zero remaining readers once the
	// RelationshipEdge frontend UI shipped  (it fetches relationships
	// via its own /relationship-edges endpoint, not off this response).
	var contact models.Contact
	query := db.Where("user_id = ?", userID).
		Preload("Notes", "notes.user_id = ?", userID).
		Preload("Activities", "activities.user_id = ?", userID).
		Preload("Reminders", preloadUserReminders(userID))

	if err := query.First(&contact, id).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(c, apperrors.ErrNotFound("Contact").WithDetails("id", id))
		} else {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve contact").WithError(err))
		}
		return
	}
	c.JSON(http.StatusOK, models.NewContactRecordResponse(&contact, currentConfig(c).ProfilePhotoDir, db))
}

// preloadUserReminders loads a contact's reminders in a total order. The
// real-release upgrade harness compares the pre- and post-upgrade read-back
// positionally, and two reminders created milliseconds apart used to come back
// in different orders when the query planner picked a different index. Order by
// remind_at with id as the tiebreak, matching GetContactDetail.
func preloadUserReminders(userID uint) func(*gorm.DB) *gorm.DB {
	return func(db *gorm.DB) *gorm.DB {
		return db.Where("reminders.user_id = ?", userID).Order("remind_at ASC, id ASC")
	}
}

func UpdateContact(c *gin.Context) {
	id, ok := requirePathUintID(c, "id")
	if !ok {
		return
	}
	db := c.MustGet("db").(*gorm.DB)

	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	var contact models.Contact
	if err := db.Where("user_id = ?", userID).First(&contact, id).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(c, apperrors.ErrNotFound("Contact").WithDetails("id", id))
		} else {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve contact").WithError(err))
		}
		return
	}

	// CON-01 (issue #456, ADR 0008): reject a stale conditional write before
	// touching the row. No-op when the client sent no If-Match header.
	if !checkIfMatch(c, contact.Revision) {
		return
	}

	// Get validated input from validation middleware (new nested shape, see
	// CreateContact's comment).
	input, err := middleware.GetValidated[models.ContactRecordInput](c)
	if err != nil {
		apperrors.AbortWithError(c, err)
		return
	}

	if rejectInvalidPeriods(c, input.Card, input.CRM) {
		return
	}
	if rejectInvalidAddressMapFields(c, input.Card) {
		return
	}

	record := input.ToRecord()
	// Contact.VCardUID is the permanent RFC 6350 UID every UID-keyed graph row
	// (relationship edges, memberships, tags, field values, ...) references.
	// ApplyRecordToContact would copy a client-supplied card.uid straight over
	// it without remapping those rows, silently orphaning the contact's
	// relationships (issue #2054). An omitted UID preserves the stored one; an
	// echoed UID is a no-op; anything else is rejected before any save. CardDAV
	// and import have their own UID semantics and do not use this guard.
	if record.Card.UID != "" && record.Card.UID != contact.VCardUID {
		apperrors.AbortWithError(c, apperrors.ErrConflict("Contact UID cannot be changed").WithReason(apperrors.ReasonContactUIDImmutable, nil).
			WithDetails("field", "card.uid"))
		return
	}

	contact.Gender = input.Gender
	ambientBefore := contact.Ambient
	// Echo suppression for a client that stripped the projected ORG/ADR's
	// element ID (issue #2298); ent- IDs are dropped in ApplyRecordToContact.
	if err := models.SuppressEntityProjectionEcho(db, &contact, record); err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to check entity links").WithError(err))
		return
	}
	// Same for RELATED: the graph's projected edges are never stored passthrough
	// (GHSA-vc54-fx27-hrjw).
	if err := models.SuppressRelationshipProjectionEcho(db, &contact, record); err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to check relationship edges").WithError(err))
		return
	}
	// And for the projected hobby preferences and X- custom fields.
	if err := models.SuppressPreferenceAndFieldProjectionEcho(db, &contact, record); err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to check preferences and custom fields").WithError(err))
		return
	}
	models.ApplyRecordToContact(&contact, record, currentConfig(c).ProfilePhotoDir)

	if contact.Firstname == "" {
		apperrors.AbortWithError(c, apperrors.ErrValidation("Request validation failed").WithReason(apperrors.ReasonValidationRequestFailed, nil).WithDetails("card.name", "at least one name component (kind=given) or name.full is required"))
		return
	}

	// services.SaveContact is shared with the CardDAV PUT (issue #2255): the
	// write (with the Me-contact ambient provenance reset, issues
	// #2192/#2193), the wedding-anniversary -> married LifeEvent mirror
	// (services/wedding_sync.go; the reverse direction is the life-event
	// controller's) and the contact.updated webhook.
	if err := services.SaveContact(c.Request.Context(), db, currentConfig(c), userID, &contact, ambientBefore); err != nil {
		if handleRevisionConflict(c, "Contact", err) {
			return
		}
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to update contact").WithError(err))
		return
	}
	c.JSON(http.StatusOK, models.NewContactRecordResponse(&contact, currentConfig(c).ProfilePhotoDir, db))
}

func DeleteContact(c *gin.Context) {
	id, ok := requirePathUintID(c, "id")
	if !ok {
		return
	}
	db := c.MustGet("db").(*gorm.DB)

	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	// Check if contact exists first
	var contact models.Contact
	if err := db.Where("user_id = ?", userID).First(&contact, id).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(c, apperrors.ErrNotFound("Contact").WithDetails("id", id))
		} else {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve contact").WithError(err))
		}
		return
	}

	// CON-01 (issue #456, ADR 0008): a conditional DELETE with a stale
	// If-Match revision is rejected before the cascade runs.
	if !checkIfMatch(c, contact.Revision) {
		return
	}

	// The cascade checklist is services.ContactCascadeRegistry (ADR 0035); the
	// deletion snapshot that makes the contact restorable is written in the same
	// transaction (ADR 0037). Photo and attachment files are deliberately NOT
	// removed here: they stay on disk until the contact is purged (from the
	// trash, or by the scheduled purge), so a restore finds them.
	if err := services.DeleteContact(db, contact, userID, clock.FromContext(c).Now()); err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to delete contact and associated data").WithError(err))
		return
	}

	services.TriggerWebhooksAsync(c.Request.Context(), db, currentConfig(c), userID, "contact.deleted", gin.H{"id": contact.ID})
	c.JSON(http.StatusOK, gin.H{"message": "Contact deleted"})
}

// deleteContactPhotos removes the profile photo file for a contact
// Note: thumbnails are stored as base64 in the database, not as files
func deleteContactPhotos(c *gin.Context, contact models.Contact) {
	uploadDir := currentConfig(c).ProfilePhotoDir
	if uploadDir == "" {
		return
	}

	log := logger.FromContext(c)

	// Delete main photo if it exists
	if contact.Photo != "" {
		photoPath := filepath.Join(uploadDir, contact.Photo)
		if err := os.Remove(photoPath); err != nil && !os.IsNotExist(err) {
			log.Warn().Err(err).Str("path", photoPath).Msg("Failed to delete contact photo")
		} else if err == nil {
			log.Debug().Str("path", photoPath).Msg("Deleted contact photo")
		}
	}

	// Delete legacy file-based thumbnail if it exists (not base64 data URL)
	if contact.PhotoThumbnail != "" && !strings.HasPrefix(contact.PhotoThumbnail, "data:") {
		thumbnailPath := filepath.Join(uploadDir, contact.PhotoThumbnail)
		if err := os.Remove(thumbnailPath); err != nil && !os.IsNotExist(err) {
			log.Warn().Err(err).Str("path", thumbnailPath).Msg("Failed to delete contact thumbnail")
		} else if err == nil {
			log.Debug().Str("path", thumbnailPath).Msg("Deleted contact thumbnail")
		}
	}
}

// GetCircles returns all unique circles associated with contacts.
// GetCircles returns the authenticated user's Circles. After T4, this
// reads from the real `circles` table. When ?legacy=true, it reads from
// the legacy flat Contact.Circles JSON column instead — used by the
// T2 triage page during migration.
func GetCircles(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	if c.Query("legacy") == "true" {
		// Non-nil so no rows serialises as [] not null (issue #2936).
		circleNames := []string{}
		err := db.Raw(`SELECT DISTINCT json_each.value AS circle
			FROM contacts, json_each(contacts.circles)
			WHERE contacts.user_id = ?`, userID).Scan(&circleNames).Error
		if err != nil {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve legacy circles").WithError(err))
			return
		}
		c.JSON(http.StatusOK, circleNames)
		return
	}

	var circles []models.Circle
	if err := db.Where("user_id = ?", userID).Order("name").Find(&circles).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve circles").WithError(err))
		return
	}

	names := make([]string, len(circles))
	for i, circle := range circles {
		names[i] = circle.Name
	}
	c.JSON(http.StatusOK, names)
}

// ArchiveContact archives a contact and deletes all its reminders
func ArchiveContact(c *gin.Context) {
	id, ok := requirePathUintID(c, "id")
	if !ok {
		return
	}
	db := c.MustGet("db").(*gorm.DB)

	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	var contact models.Contact
	if err := db.Where("user_id = ?", userID).First(&contact, id).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(c, apperrors.ErrNotFound("Contact").WithDetails("id", id))
		} else {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve contact").WithError(err))
		}
		return
	}

	// Archive contact and delete reminders in a transaction
	err := db.Transaction(func(tx *gorm.DB) error {
		// N9: clear notification delivery state for this contact's reminders
		// before the (soft) reminder delete leaves the rows dangling.
		if err := tx.Where("reminder_id IN (SELECT id FROM reminders WHERE contact_id = ? AND user_id = ?)", id, userID).Delete(&models.NotificationDelivery{}).Error; err != nil {
			return err
		}
		// Delete all reminders for this contact
		if err := tx.Where("contact_id = ? AND user_id = ?", id, userID).Delete(&models.Reminder{}).Error; err != nil {
			return err
		}

		// Set archived to true
		if err := tx.Model(&contact).Update("archived", true).Error; err != nil {
			return err
		}

		return nil
	})

	if err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to archive contact").WithError(err))
		return
	}

	contact.Archived = true
	c.JSON(http.StatusOK, contact)
}

// UnarchiveContact restores an archived contact
func UnarchiveContact(c *gin.Context) {
	id, ok := requirePathUintID(c, "id")
	if !ok {
		return
	}
	db := c.MustGet("db").(*gorm.DB)

	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	var contact models.Contact
	if err := db.Where("user_id = ?", userID).First(&contact, id).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(c, apperrors.ErrNotFound("Contact").WithDetails("id", id))
		} else {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve contact").WithError(err))
		}
		return
	}

	if err := db.Model(&contact).Update("archived", false).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to unarchive contact").WithError(err))
		return
	}

	contact.Archived = false
	c.JSON(http.StatusOK, contact)
}

// FavoriteContact marks a contact as a favorite (issue #173). Uses `Update`,
// not `UpdateColumn`, deliberately: `Update` fires BeforeSave/AfterSave,
// which bumps the ETag and records an audit event, so a favorite flip
// propagates through the T17 ?since= change feed and CardDAV sync — exactly
// what ArchiveContact already relies on.
func FavoriteContact(c *gin.Context) {
	id, ok := requirePathUintID(c, "id")
	if !ok {
		return
	}
	db := c.MustGet("db").(*gorm.DB)

	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	var contact models.Contact
	if err := db.Where("user_id = ?", userID).First(&contact, id).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(c, apperrors.ErrNotFound("Contact").WithDetails("id", id))
		} else {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve contact").WithError(err))
		}
		return
	}

	if err := db.Model(&contact).Update("is_favorite", true).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to favorite contact").WithError(err))
		return
	}

	contact.IsFavorite = true
	c.JSON(http.StatusOK, contact)
}

// UnfavoriteContact clears the favorite flag (issue #173). Same `Update`
// (hooks firing) discipline as FavoriteContact.
func UnfavoriteContact(c *gin.Context) {
	id, ok := requirePathUintID(c, "id")
	if !ok {
		return
	}
	db := c.MustGet("db").(*gorm.DB)

	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	var contact models.Contact
	if err := db.Where("user_id = ?", userID).First(&contact, id).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(c, apperrors.ErrNotFound("Contact").WithDetails("id", id))
		} else {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve contact").WithError(err))
		}
		return
	}

	if err := db.Model(&contact).Update("is_favorite", false).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to unfavorite contact").WithError(err))
		return
	}

	contact.IsFavorite = false
	c.JSON(http.StatusOK, contact)
}
