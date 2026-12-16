package controllers

import (
	"context"
	"encoding/json"
	"time"

	"mycorrhizal/config"
	apperrors "mycorrhizal/errors"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"mycorrhizal/services"
)

// MCP note and activity write tools (issue #3353, ADR 0047 sections 2-4),
// following the contact write pattern in mcp_contact_write.go: validate like
// the REST middleware, call the shared service through MCPServices, run
// creates under mcpRunCreate (idempotency_key), pass if_match through to the
// service (412 before the row is touched), and return the REST entity.
//
// Notes and activities have no sensitivity tier (ADR 0047 section 4), so there
// is nothing to withhold from the response and nothing to preserve on update.

// mcpValidateBody applies the REST validator tags to the input a tool
// received, as middleware.ValidateJSONMiddleware does for the REST handlers.
func mcpValidateBody(in any) *MCPToolError {
	problems := middleware.ValidateStruct(in)
	if len(problems) == 0 {
		return nil
	}
	appErr := apperrors.ErrValidation("Request validation failed").WithReason(apperrors.ReasonValidationRequestFailed, nil)
	for _, p := range problems {
		appErr.WithDetails(p.Field, p.Message)
	}
	return mcpToolErrorFromApp(appErr)
}

// mcpEntityResult encodes a REST entity as a generic JSON object.
func mcpEntityResult(entity any) (any, *MCPToolError) {
	raw, err := json.Marshal(entity)
	if err != nil {
		return nil, mcpErrorf("failed to encode the result")
	}
	var out mcpJSONObject
	if err := json.Unmarshal(raw, &out); err != nil {
		return nil, mcpErrorf("failed to encode the result")
	}
	return out, nil
}

// mcpNoteResult is the stable MCP note DTO (issue #3743): lower-case keys and
// the owning contact_id only. The bare gorm model would leak the capitalised
// ID/CreatedAt keys and an empty zero-valued embedded contact.
func mcpNoteResult(n *models.Note) (any, *MCPToolError) {
	var contactID any
	if n.ContactID != nil {
		contactID = *n.ContactID
	}
	return mcpEntityResult(mcpJSONObject{
		"id": n.ID, "contact_id": contactID, "content": n.Content, "date": n.Date,
		"uuid": n.UUID, "revision": n.Revision,
		"created_at": n.CreatedAt, "updated_at": n.UpdatedAt,
	})
}

func (b mcpNoteBody) noteInput() (models.NoteInput, *MCPToolError) {
	in := models.NoteInput{Content: b.Content, Date: b.Date}
	if b.ContactID != nil {
		if *b.ContactID < 1 {
			return in, mcpRefusedf(MCPReasonNotFound, "contact %d not found", *b.ContactID)
		}
		id := uint(*b.ContactID)
		in.ContactID = &id
	}
	if terr := mcpValidateBody(&in); terr != nil {
		return in, terr
	}
	return in, nil
}

func (b mcpActivityBody) activityInput() (models.ActivityInput, *MCPToolError) {
	in := models.ActivityInput{
		Title: b.Title, Date: b.Date,
		ContactIDs: b.ContactIDs, Type: b.Type,
	}
	// Description and location are optional text fields: on update, absent
	// keeps the stored value and "" clears it (issue #3408). On create the
	// Keep flags are ignored and absent is the empty string.
	if b.Description == nil {
		in.KeepDescription = true
	} else {
		in.Description = *b.Description
	}
	if b.Location == nil {
		in.KeepLocation = true
	} else {
		in.Location = *b.Location
	}
	if b.EndDate != nil {
		in.EndDate.Set = true
		if *b.EndDate != "" {
			t, err := time.Parse(time.RFC3339, *b.EndDate)
			if err != nil {
				return in, mcpInvalidf("end_date must be an RFC 3339 timestamp, or \"\" to clear it")
			}
			in.EndDate.Value = &t
		}
	}
	if terr := mcpValidateBody(&in); terr != nil {
		return in, terr
	}
	return in, nil
}

func invokeCreateNote(ctx context.Context, env MCPToolEnv, in mcpCreateNoteInput) (any, *MCPToolError) {
	body, terr := in.noteInput()
	if terr != nil {
		return nil, terr
	}
	return mcpRunCreate(env, "create_note", in.IdempotencyKey, in, func() (any, *MCPToolError) {
		note, appErr := env.Services.CreateNote(ctx, env.UserID, env.Cfg, body)
		if appErr != nil {
			return nil, mcpToolErrorFromApp(appErr)
		}
		return mcpNoteResult(note)
	})
}

func invokeUpdateNote(ctx context.Context, env MCPToolEnv, in mcpUpdateNoteInput) (any, *MCPToolError) {
	if in.ID < 1 {
		return nil, mcpRefusedf(MCPReasonNotFound, "note %d not found", in.ID)
	}
	body, terr := in.noteInput()
	if terr != nil {
		return nil, terr
	}
	note, appErr := env.Services.UpdateNote(ctx, env.UserID, env.Cfg, uint(in.ID), in.IfMatch, body)
	if appErr != nil {
		return nil, mcpToolErrorFromApp(appErr)
	}
	return mcpNoteResult(note)
}

func invokeCreateActivity(ctx context.Context, env MCPToolEnv, in mcpCreateActivityInput) (any, *MCPToolError) {
	body, terr := in.activityInput()
	if terr != nil {
		return nil, terr
	}
	return mcpRunCreate(env, "create_activity", in.IdempotencyKey, in, func() (any, *MCPToolError) {
		activity, appErr := env.Services.CreateActivity(ctx, env.UserID, env.Cfg, body)
		if appErr != nil {
			return nil, mcpToolErrorFromApp(appErr)
		}
		return mcpEntityResult(activity)
	})
}

func invokeUpdateActivity(ctx context.Context, env MCPToolEnv, in mcpUpdateActivityInput) (any, *MCPToolError) {
	if in.ID < 1 {
		return nil, mcpRefusedf(MCPReasonNotFound, "activity %d not found", in.ID)
	}
	body, terr := in.activityInput()
	if terr != nil {
		return nil, terr
	}
	activity, appErr := env.Services.UpdateActivity(ctx, env.UserID, env.Cfg, uint(in.ID), in.IfMatch, body)
	if appErr != nil {
		return nil, mcpToolErrorFromApp(appErr)
	}
	return mcpEntityResult(activity)
}

// Production MCPServices for the note and activity write tools.

func (s dbMCPServices) CreateNote(ctx context.Context, userID uint, cfg config.Config, in models.NoteInput) (*models.Note, *apperrors.AppError) {
	// A body contact_id is the optional POST /notes form; absent is the
	// unassigned note. Both are the same shared service.
	return services.CreateNote(ctx, s.db, cfg, userID, in, services.NoteCreateOptions{})
}

func (s dbMCPServices) UpdateNote(ctx context.Context, userID uint, cfg config.Config, id uint, ifMatch string, in models.NoteInput) (*models.Note, *apperrors.AppError) {
	return services.UpdateNote(ctx, s.db, cfg, userID, id, ifMatch, in)
}

func (s dbMCPServices) CreateActivity(ctx context.Context, userID uint, cfg config.Config, in models.ActivityInput) (*models.Activity, *apperrors.AppError) {
	activity, _, appErr := services.CreateActivity(ctx, s.db, cfg, userID, in)
	return activity, appErr
}

func (s dbMCPServices) UpdateActivity(ctx context.Context, userID uint, cfg config.Config, id uint, ifMatch string, in models.ActivityInput) (*models.Activity, *apperrors.AppError) {
	return services.UpdateActivity(ctx, s.db, cfg, userID, id, ifMatch, in)
}
