package services

import (
	"context"
	"errors"
	"strconv"
	"strings"

	"mycorrhizal/config"
	apperrors "mycorrhizal/errors"
	"mycorrhizal/logger"
	"mycorrhizal/models"

	"gorm.io/gorm"
)

// Shared note write service (issue #3349, ADR 0047 §3). The REST controllers
// (controllers/note_controller.go) and the MCP write tools both call these
// functions; neither is a second write path. Every function scopes by userID
// at the data-access boundary, returns typed API errors, and fires the same
// webhook the REST write did. Notes carry no sensitivity tier (ADR 0047 §4).

// ErrNoteRequiresContentOrImage is the typed refusal for a note that would be
// left with neither text nor an image. conflict selects the 409 flavour used
// by the image-removal path; the write paths use the 422 flavour.
func ErrNoteRequiresContentOrImage(conflict bool) *apperrors.AppError {
	const msg = "a note needs text or at least one image"
	if conflict {
		return apperrors.ErrConflict(msg).WithReason(apperrors.ReasonNoteRequiresContentOrImage, nil)
	}
	return apperrors.ErrBusinessLogic(msg).WithReason(apperrors.ReasonNoteRequiresContentOrImage, nil)
}

// NoteCreateOptions tunes CreateNote for the two REST shapes.
type NoteCreateOptions struct {
	// ContactFromPath marks in.ContactID as the contact named by the URL
	// (POST /contacts/:id/notes): it is required, looked up before the content
	// check, and a miss is a 404 carrying details.id. Otherwise ContactID is
	// the optional body field (POST /notes): checked after the content check,
	// a miss is a 404 without details.
	ContactFromPath bool
}

// noteContactOwned verifies the contact exists and belongs to userID.
func noteContactOwned(db *gorm.DB, userID, contactID uint, withID bool) *apperrors.AppError {
	var contact models.Contact
	if err := db.Where("user_id = ?", userID).First(&contact, contactID).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			nf := apperrors.ErrNotFound("Contact")
			if withID {
				nf = nf.WithDetails("id", strconv.FormatUint(uint64(contactID), 10))
			}
			return nf
		}
		return apperrors.ErrDatabase("Failed to retrieve contact").WithError(err)
	}
	return nil
}

// CreateNote validates and creates a note for userID. Order of refusals is the
// REST contract: quota (507), then (path form) contact 404, then empty
// content 422, then (body form) contact 404.
func CreateNote(ctx context.Context, db *gorm.DB, cfg config.Config, userID uint, in models.NoteInput, opts NoteCreateOptions) (*models.Note, *apperrors.AppError) {
	if err := UserQuotaFromConfig(cfg).CheckNoteCreate(db, userID); err != nil {
		return nil, err
	}
	if opts.ContactFromPath && in.ContactID != nil {
		if err := noteContactOwned(db, userID, *in.ContactID, true); err != nil {
			return nil, err
		}
	}
	if strings.TrimSpace(in.Content) == "" && !in.AwaitingImages {
		return nil, ErrNoteRequiresContentOrImage(false)
	}
	if !opts.ContactFromPath && in.ContactID != nil {
		if err := noteContactOwned(db, userID, *in.ContactID, false); err != nil {
			return nil, err
		}
	}
	note := models.Note{
		UserID:    userID,
		Content:   in.Content,
		Date:      in.Date,
		ContactID: in.ContactID,
	}
	if err := db.Create(&note).Error; err != nil {
		logger.Error().Err(err).Msg("Error saving note to database")
		return nil, apperrors.ErrDatabase("Failed to save note").WithError(err)
	}
	TriggerWebhooksAsync(ctx, db, cfg, userID, "note.created", note)
	return &note, nil
}

// UpdateNote replaces a note's content, date and contact link. ifMatch is the
// raw conditional-write value (REST If-Match header or MCP if_match, "" for
// none); a stale value is a 412 returned before the row is touched.
func UpdateNote(ctx context.Context, db *gorm.DB, cfg config.Config, userID, noteID uint, ifMatch string, in models.NoteInput) (*models.Note, *apperrors.AppError) {
	var note models.Note
	if err := db.Where("user_id = ?", userID).First(&note, noteID).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			return nil, apperrors.ErrNotFound("Note").WithDetails("id", strconv.FormatUint(uint64(noteID), 10))
		}
		return nil, apperrors.ErrDatabase("Failed to retrieve note").WithError(err)
	}
	if err := CheckIfMatch(ifMatch, note.Revision); err != nil {
		return nil, err
	}
	if strings.TrimSpace(in.Content) == "" {
		var live int64
		if err := db.Model(&models.NoteImage{}).Where("note_id = ? AND user_id = ?", note.ID, userID).Count(&live).Error; err != nil {
			return nil, apperrors.ErrDatabase("Failed to count note images").WithError(err)
		}
		if live == 0 {
			return nil, ErrNoteRequiresContentOrImage(false)
		}
	}
	note.Content = in.Content
	note.Date = in.Date
	note.ContactID = in.ContactID
	if note.ContactID != nil {
		if err := noteContactOwned(db, userID, *note.ContactID, false); err != nil {
			return nil, err
		}
	}
	if err := db.Save(&note).Error; err != nil {
		if conflict := ClassifyRevisionConflict("Note", err); conflict != nil {
			return nil, conflict
		}
		return nil, apperrors.ErrDatabase("Failed to update note").WithError(err)
	}
	TriggerWebhooksAsync(ctx, db, cfg, userID, "note.updated", note)
	return &note, nil
}
