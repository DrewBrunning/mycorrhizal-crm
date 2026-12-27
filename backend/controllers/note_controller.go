package controllers

import (
	"errors"
	apperrors "mycorrhizal/errors"
	"mycorrhizal/internal/clock"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"mycorrhizal/services"
	"net/http"
	"strings"
	"time"

	"github.com/gin-gonic/gin"
	"gorm.io/gorm"
)

func CreateNote(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)

	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	// Contact ID comes from the request URL.
	contactID, ok := requirePathUint(c, "id")
	if !ok {
		return
	}

	noteInput, err := middleware.GetValidated[models.NoteInput](c)
	if err != nil {
		apperrors.AbortWithError(c, err)
		return
	}
	noteInput.ContactID = &contactID

	// Shared write service (issue #3349): REST and MCP call the same function.
	note, appErr := services.CreateNote(c.Request.Context(), db, currentConfig(c), userID, *noteInput, services.NoteCreateOptions{ContactFromPath: true})
	if appErr != nil {
		apperrors.AbortWithError(c, appErr)
		return
	}
	c.JSON(http.StatusOK, gin.H{"message": "Note created successfully", "note": note})
}

func CreateUnassignedNote(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)

	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	noteInput, err := middleware.GetValidated[models.NoteInput](c)
	if err != nil {
		apperrors.AbortWithError(c, err)
		return
	}

	note, appErr := services.CreateNote(c.Request.Context(), db, currentConfig(c), userID, *noteInput, services.NoteCreateOptions{})
	if appErr != nil {
		apperrors.AbortWithError(c, appErr)
		return
	}
	c.JSON(http.StatusOK, gin.H{"message": "Note created successfully", "note": note})
}

func GetNote(c *gin.Context) {
	id, ok := requirePathUintID(c, "id")
	if !ok {
		return
	}
	var note models.Note
	db := c.MustGet("db").(*gorm.DB)

	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	if err := db.Where("user_id = ?", userID).First(&note, id).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(c, apperrors.ErrNotFound("Note").WithDetails("id", id))
		} else {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve note").WithError(err))
		}
		return
	}

	c.JSON(http.StatusOK, note)
}

func GetUnassignedNotes(c *gin.Context) {
	var notes []models.Note
	db := c.MustGet("db").(*gorm.DB)

	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	// Issue #2744: ?sort=date is the human list order — by the note's own
	// date, newest first, with its own (date, id) cursor — so editing an old
	// note does not move it. Default stays the sync order (MAINT-02); the
	// shape mirrors GET /activities?sort=date (#2360).
	sort, err := parseNoteSort(c)
	if err != nil {
		apperrors.AbortWithError(c, err)
		return
	}
	dateSorted := sort == "date"
	params, err := GetCursorParamsForActivitySort(c, sort)
	if err != nil {
		apperrors.AbortWithError(c, err)
		return
	}
	// A date-ordered change feed would quietly diverge from sync state, so
	// with since= updated_at is the only valid sort.
	if params.Since && dateSorted {
		apperrors.AbortWithError(c, apperrors.ErrInvalidInput("sort", "must be one of: updated_at").WithReason(apperrors.ReasonValidationSortInvalid, map[string]any{"supported": "updated_at"}))
		return
	}
	if err := CheckFeedCursorAge(c, params); err != nil {
		apperrors.AbortWithError(c, err)
		return
	}

	// Change feed (?since=): every unassigned note changed after the cursor —
	// including soft-deleted ones (Unscoped, marked deleted:true) so a replica
	// can apply deletions. Search/date filters are deliberately ignored here:
	// a feed is a mirror, not a filtered view.
	if params.Since {
		query := db.Unscoped().Model(&models.Note{}).
			Where("notes.user_id = ? AND contact_id IS NULL", userID)
		if params.Cursor != nil {
			id, ok := parseCursorID(params.Cursor)
			if !ok {
				apperrors.AbortWithError(c, apperrors.ErrInvalidInput("since", "cursor id is malformed").WithReason(apperrors.ReasonValidationCursorMalformed, nil))
				return
			}
			pred, t, idv := cursorPredicate("notes", params.Cursor, id, false)
			query = query.Where(pred, t, idv)
		}
		query = cursorOrderBy(query, "notes", false).Limit(params.Limit + 1)
		if err := query.Find(&notes).Error; err != nil {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve notes").WithError(err))
			return
		}
		nextCursor := ""
		if len(notes) > params.Limit {
			notes = notes[:params.Limit]
			nextCursor = EncodeCursor(notes[len(notes)-1].UpdatedAt, notes[len(notes)-1].ID)
		}
		for i := range notes {
			notes[i].Deleted = notes[i].DeletedAt.Valid
		}
		c.JSON(http.StatusOK, gin.H{
			"notes":       notes,
			"next_cursor": nextCursor,
			"limit":       params.Limit,
			"sync":        buildSyncMeta(SyncModeIncremental),
		})
		return
	}

	search := services.NormalizeSearchTerm(strings.ToLower(strings.TrimSpace(c.Query("search"))))
	fromDateStr := c.Query("fromDate")
	toDateStr := c.Query("toDate")

	// Issue #2180: ?scope=all lists every note of the caller, filed or not.
	// The default (and any unrecognised value) stays unfiled-only so existing
	// clients keep their response; ?since= above always mirrors unassigned
	// notes only. Ownership is the notes.user_id predicate in both cases.
	allScope := c.Query("scope") == "all"
	includeContacts := c.Query("include") == "contacts"

	baseQuery := db.Model(&models.Note{}).
		Where("notes.user_id = ?", userID)
	if !allScope {
		baseQuery = baseQuery.Where("notes.contact_id IS NULL")
	}

	// Apply date filters
	if fromDateStr != "" {
		if fromDate, err := time.Parse("2006-01-02", fromDateStr); err == nil {
			baseQuery = baseQuery.Where("notes.date >= ?", fromDate)
		}
	}
	if toDateStr != "" {
		if toDate, err := time.Parse("2006-01-02", toDateStr); err == nil {
			// Add one day to include the entire end date
			toDate = toDate.AddDate(0, 0, 1)
			baseQuery = baseQuery.Where("notes.date < ?", toDate)
		}
	}

	if search != "" {
		like := "%" + search + "%"
		baseQuery = baseQuery.Where("LOWER(content) LIKE ?", like)
	}

	// N4: the inbox needs a real queue depth, so this endpoint DOES return a
	// total — unlike the contact-scoped note list above, where T17 removed the
	// count because a contact's note history accumulates without bound.
	//
	// The two cases differ in kind. This query is already constrained to
	// `contact_id IS NULL`: the unfiled set is a queue the user drains, not a
	// history that grows forever, so counting it is bounded work on an indexed
	// predicate. And the count is the point of an inbox — the frontend chip
	// previously rendered `notes.length`, i.e. the number of rows on the
	// loaded page, so a user with more than one page of unfiled notes saw an
	// under-count that then grew as they clicked "Load more".
	//
	// Counted on the filtered query (search/date) but BEFORE the cursor
	// predicate is applied, so it reflects the whole result set the user is
	// paging through rather than the page they are on. Session() clones the
	// builder so the count does not pollute the Find below.
	var total int64
	if err := baseQuery.Session(&gorm.Session{}).Count(&total).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to count unassigned notes").WithError(err))
		return
	}

	// T17: cursor pagination on (updated_at, id).
	desc := params.Order == "desc"
	if params.DateCursor != nil {
		id, ok := parseCursorID(params.DateCursor)
		if !ok {
			apperrors.AbortWithError(c, apperrors.ErrInvalidInput("cursor", "cursor id is malformed").WithReason(apperrors.ReasonValidationCursorMalformed, nil))
			return
		}
		pred, t, idv := dateCursorPredicate("notes", params.DateCursor, id, desc)
		baseQuery = baseQuery.Where(pred, t, idv)
	} else if params.Cursor != nil {
		id, ok := parseCursorID(params.Cursor)
		if !ok {
			apperrors.AbortWithError(c, apperrors.ErrInvalidInput("cursor", "cursor id is malformed").WithReason(apperrors.ReasonValidationCursorMalformed, nil))
			return
		}
		pred, t, idv := cursorPredicate("notes", params.Cursor, id, desc)
		baseQuery = baseQuery.Where(pred, t, idv)
	}

	var listQuery *gorm.DB
	if dateSorted {
		listQuery = dateCursorOrderBy(baseQuery, "notes", desc)
	} else {
		listQuery = cursorOrderBy(baseQuery, "notes", desc)
	}
	listQuery = listQuery.Limit(params.Limit + 1)
	if includeContacts {
		// Display fields only, and only the caller's own contacts: a note row
		// pointing at a foreign contact id must not leak that contact's name.
		listQuery = listQuery.Preload("Contact", func(db *gorm.DB) *gorm.DB {
			return db.Select("ID", "Firstname", "Lastname", "PhotoThumbnail").Where("user_id = ?", userID)
		})
	}
	if err := listQuery.Find(&notes).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve unassigned notes").WithError(err))
		return
	}
	nextCursor := ""
	if len(notes) > params.Limit {
		notes = notes[:params.Limit]
		last := notes[len(notes)-1]
		if dateSorted {
			nextCursor = EncodeDateCursor(last.Date, last.ID)
		} else {
			nextCursor = EncodeCursor(last.UpdatedAt, last.ID)
		}
	}

	c.JSON(http.StatusOK, gin.H{
		"notes":       notes,
		"next_cursor": nextCursor,
		"limit":       params.Limit,
		"total":       total,
		"sync":        buildSyncMeta(SyncModeIncremental),
	})
}

func UpdateNote(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)

	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	id, ok := requirePathUint(c, "id")
	if !ok {
		return
	}

	updatedNote, err := middleware.GetValidated[models.NoteInput](c)
	if err != nil {
		apperrors.AbortWithError(c, err)
		return
	}

	// CON-01 (ADR 0008): the shared service enforces If-Match before touching
	// the row (issue #3349).
	note, appErr := services.UpdateNote(c.Request.Context(), db, currentConfig(c), userID, id, c.GetHeader("If-Match"), *updatedNote)
	if appErr != nil {
		apperrors.AbortWithError(c, appErr)
		return
	}
	c.JSON(http.StatusOK, gin.H{"message": "Note updated successfully", "note": note})
}

func DeleteNote(c *gin.Context) {
	id, ok := requirePathUintID(c, "id")
	if !ok {
		return
	}
	db := c.MustGet("db").(*gorm.DB)

	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	// Check if note exists first
	var note models.Note
	if err := db.Where("user_id = ?", userID).First(&note, id).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(c, apperrors.ErrNotFound("Note").WithDetails("id", id))
		} else {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve note").WithError(err))
		}
		return
	}

	// CON-01 (issue #456, ADR 0008): a conditional DELETE with a stale
	// If-Match revision is rejected before the row is touched.
	if !checkIfMatch(c, note.Revision) {
		return
	}

	// ADR 0042 decision 10: deleting the note ends its standing-share grants,
	// in the same transaction so the two cannot diverge. Issue #4073: re-check
	// the revision as the transaction's first statement, closing the window
	// between the fast-path load/checkIfMatch above and this write.
	if err := db.Transaction(func(tx *gorm.DB) error {
		if err := services.CheckDeletePrecondition(tx, c.GetHeader("If-Match"), "Note", "notes", note.ID, userID); err != nil {
			return err
		}
		if err := tx.Delete(&note).Error; err != nil {
			return err
		}
		_, err := services.RevokeShareGrantsForEntity(tx, userID, models.ShareGrantEntityNote, note.UUID, clock.FromContext(c).Now())
		return err
	}); err != nil {
		abortDeleteTransactionError(c, err, "Failed to delete note")
		return
	}

	services.TriggerWebhooksAsync(c.Request.Context(), db, currentConfig(c), userID, "note.deleted", gin.H{"id": note.ID})
	c.JSON(http.StatusOK, gin.H{"message": "Note deleted"})
}

// GetNotesForContact retrieves a contact's notes. M19: the plain
// "everything at once" preload grew cursor pagination plus search and
// from/to-date filters, mirroring the global GetUnassignedNotes handler — the
// per-contact list pages by (updated_at, id) exactly like its sibling. Unlike
// the change-feed variants there is deliberately no ?since= handling here: a
// contact-scoped feed has no consumer, and keeping the endpoint to
// filterable-paged browsing keeps it small. The 404-on-missing-contact
// contract is preserved (checked before any note query).
func GetNotesForContact(c *gin.Context) {
	// Get contact ID from the request URL
	contactID, ok := requirePathUintID(c, "id")
	if !ok {
		return
	}

	// Get the database instance from the context
	db := c.MustGet("db").(*gorm.DB)

	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	// Fetch the contact first to preserve the 404 contract and to scope the
	// note query to this user's contact (never trust the URL id alone).
	var contact models.Contact
	if err := db.Where("user_id = ?", userID).First(&contact, contactID).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(c, apperrors.ErrNotFound("Contact").WithDetails("id", contactID))
		} else {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve contact").WithError(err))
		}
		return
	}

	// Issue #2797: ?sort=date mirrors GET /notes?sort=date (#2753) — the
	// note's own date then id, with its own (date, id) cursor. ?since= is not
	// part of this endpoint, so there is no feed to conflict with.
	sort, err := parseNoteSort(c)
	if err != nil {
		apperrors.AbortWithError(c, err)
		return
	}
	dateSorted := sort == "date"
	params, err := GetCursorParamsForActivitySort(c, sort)
	if err != nil {
		apperrors.AbortWithError(c, err)
		return
	}

	search := services.NormalizeSearchTerm(strings.ToLower(strings.TrimSpace(c.Query("search"))))
	fromDateStr := c.Query("fromDate")
	toDateStr := c.Query("toDate")

	baseQuery := db.Model(&models.Note{}).
		Where("notes.user_id = ? AND notes.contact_id = ?", userID, contact.ID)

	// Apply date filters
	if fromDateStr != "" {
		if fromDate, err := time.Parse("2006-01-02", fromDateStr); err == nil {
			baseQuery = baseQuery.Where("notes.date >= ?", fromDate)
		}
	}
	if toDateStr != "" {
		if toDate, err := time.Parse("2006-01-02", toDateStr); err == nil {
			// Add one day to include the entire end date
			toDate = toDate.AddDate(0, 0, 1)
			baseQuery = baseQuery.Where("notes.date < ?", toDate)
		}
	}

	if search != "" {
		like := "%" + search + "%"
		baseQuery = baseQuery.Where("LOWER(notes.content) LIKE ?", like)
	}

	// T17: cursor pagination on (updated_at, id).
	var notes []models.Note
	desc := params.Order == "desc"
	if params.DateCursor != nil {
		id, ok := parseCursorID(params.DateCursor)
		if !ok {
			apperrors.AbortWithError(c, apperrors.ErrInvalidInput("cursor", "cursor id is malformed").WithReason(apperrors.ReasonValidationCursorMalformed, nil))
			return
		}
		pred, t, idv := dateCursorPredicate("notes", params.DateCursor, id, desc)
		baseQuery = baseQuery.Where(pred, t, idv)
	} else if params.Cursor != nil {
		id, ok := parseCursorID(params.Cursor)
		if !ok {
			apperrors.AbortWithError(c, apperrors.ErrInvalidInput("cursor", "cursor id is malformed").WithReason(apperrors.ReasonValidationCursorMalformed, nil))
			return
		}
		pred, t, idv := cursorPredicate("notes", params.Cursor, id, desc)
		baseQuery = baseQuery.Where(pred, t, idv)
	}

	var listQuery *gorm.DB
	if dateSorted {
		listQuery = dateCursorOrderBy(baseQuery, "notes", desc)
	} else {
		listQuery = cursorOrderBy(baseQuery, "notes", desc)
	}
	if err := listQuery.Limit(params.Limit + 1).Find(&notes).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve notes").WithError(err))
		return
	}
	nextCursor := ""
	if len(notes) > params.Limit {
		notes = notes[:params.Limit]
		last := notes[len(notes)-1]
		if dateSorted {
			nextCursor = EncodeDateCursor(last.Date, last.ID)
		} else {
			nextCursor = EncodeCursor(last.UpdatedAt, last.ID)
		}
	}

	c.JSON(http.StatusOK, gin.H{
		"notes":       notes,
		"next_cursor": nextCursor,
		"limit":       params.Limit,
	})
}
