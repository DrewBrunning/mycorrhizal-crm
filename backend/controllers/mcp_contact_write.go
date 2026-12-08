package controllers

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"time"

	"mycorrhizal/config"
	apperrors "mycorrhizal/errors"
	"mycorrhizal/internal/idempotency"
	"mycorrhizal/models"
	"mycorrhizal/services"
)

// MCP contact write tools (issue #3352, ADR 0047 sections 2-4).
//
// This file is the pattern the other write tools (notes and activities, issue
// #3353) follow:
//
//   - the input struct embeds the REST body plus mcpCreateOptions /
//     mcpUpdateOptions / mcpWriteOptions; id and flag fields carry an `audit`
//     tag, free-text body fields carry none, so the call history records their
//     NAMES only;
//   - the tool calls the shared write service through MCPServices (never a
//     *gorm.DB, never HTTP loopback);
//   - a create runs under mcpRunCreate, which claims the idempotency key
//     through the shared ADR 0010 service when one is supplied;
//   - every failure is returned through mcpToolErrorFromApp, which keeps the
//     REST reason code, params and details in the message the assistant reads
//     and classifies the call-history row without storing the message;
//   - the result is the REST entity shape, projected by include_sensitive.

// MCPReasonScope is the call-history reason when a token lacks a scope the
// tool requires; it is the REST reason code for the same refusal.
var MCPReasonScope = string(apperrors.ReasonAuthTokenScopeRequired)

// mcpToolErrorFromApp converts a domain error into a tool error that carries
// the REST code, reason_code, reason_params and details as JSON, so an
// assistant can correct the call. The call-history classification is derived
// from the HTTP status: 400 is invalid input, 5xx an error, everything else
// (404, 409, 412, 422, quota) a refusal. Only the reason code is stored.
func mcpToolErrorFromApp(appErr *apperrors.AppError) *MCPToolError {
	body := map[string]any{
		"code":    appErr.Code,
		"message": appErr.Message,
	}
	if appErr.ReasonCode != "" {
		body["reason_code"] = appErr.ReasonCode
	}
	if len(appErr.ReasonParams) > 0 {
		body["reason_params"] = appErr.ReasonParams
	}
	if len(appErr.Details) > 0 {
		body["details"] = appErr.Details
	}
	if len(appErr.FieldReasons) > 0 {
		body["field_reasons"] = appErr.FieldReasons
	}
	raw, _ := json.Marshal(map[string]any{"error": body})

	terr := &MCPToolError{Message: string(raw), Reason: appErr.ReasonCode}
	switch {
	case appErr.HTTPStatus >= http.StatusInternalServerError:
		terr.Result = models.MCPCallError
		terr.Message = `{"error":{"code":"INTERNAL_ERROR","message":"the write failed; nothing was changed or the outcome is unknown, so re-read before retrying"}}`
		terr.Reason = MCPReasonInternal
	case appErr.HTTPStatus == http.StatusBadRequest:
		terr.Result = models.MCPCallInvalid
	default:
		terr.Result = models.MCPCallRefused
	}
	if appErr.HTTPStatus == http.StatusNotFound {
		terr.Reason = MCPReasonNotFound
	}
	if terr.Reason == "" {
		terr.Reason = MCPReasonToolError
	}
	return terr
}

// mcpAppErrorFrom unwraps an error returned by the idempotency service (an
// *AppError for every claim outcome) or by a stored-result decode.
func mcpAppErrorFrom(err error) *MCPToolError {
	var appErr *apperrors.AppError
	if errors.As(err, &appErr) {
		return mcpToolErrorFromApp(appErr)
	}
	return mcpErrorf("the write failed")
}

// mcpRunCreate runs a create under the shared idempotency service when the
// caller supplied a key (ADR 0010): the same key and input replays the stored
// result, a different input is IDEMPOTENCY_KEY_REUSED, a pending claim is
// IDEMPOTENCY_IN_PROGRESS. Without a key the write runs once, unguarded, like
// REST without the header. build performs the write and returns the result.
func mcpRunCreate(env MCPToolEnv, tool, key string, input any, build func() (any, *MCPToolError)) (any, *MCPToolError) {
	if key == "" {
		return build()
	}
	raw, err := json.Marshal(input)
	if err != nil {
		return nil, mcpInvalidf("input could not be encoded")
	}
	var terr *MCPToolError
	body, _, err := env.Services.RunIdempotent(env.Now, env.UserID, key, tool, raw, func() (string, error) {
		out, e := build()
		if e != nil {
			terr = e
			return "", e
		}
		enc, mErr := json.Marshal(out)
		if mErr != nil {
			return "", mErr
		}
		return string(enc), nil
	})
	if terr != nil {
		return nil, terr
	}
	if err != nil {
		return nil, mcpAppErrorFrom(err)
	}
	var out mcpJSONObject
	if err := json.Unmarshal([]byte(body), &out); err != nil {
		return nil, mcpToolErrorFromApp(apperrors.ErrIdempotencyResultUnavailable())
	}
	return out, nil
}

// mcpContactResult is the REST ContactRecordResponse projected by
// include_sensitive, as a generic JSON object.
func mcpContactResult(env MCPToolEnv, contact *models.Contact, includeSensitive bool) (any, *MCPToolError) {
	resp := env.Services.ContactRecord(contact, env.Cfg, includeSensitive)
	raw, err := json.Marshal(resp)
	if err != nil {
		return nil, mcpErrorf("failed to encode the contact")
	}
	var out mcpJSONObject
	if err := json.Unmarshal(raw, &out); err != nil {
		return nil, mcpErrorf("failed to encode the contact")
	}
	return out, nil
}

// mcpWithholdSensitive applies the default include_sensitive=false copy-out
// rule to an owner-facing contact record: above-normal postal addresses (and
// their geo coordinate) and personalInfo entries are withheld (issues #1433,
// #2053). get_contact and the write tools share it.
func mcpWithholdSensitive(resp *models.ContactRecordResponse) {
	resp.Card.Addresses = models.FilterSensitiveAddresses(resp.Card.Addresses)
	resp.Card.PersonalInfo, resp.CRM.PersonalInfoMeta =
		models.FilterSensitivePersonalInfo(resp.Card.PersonalInfo, resp.CRM.PersonalInfoMeta)
}

func validateMCPContactBody(b mcpContactRecordBody) *apperrors.AppError {
	rec := b.record()
	return services.ValidateContactRecordInput(&rec)
}

func invokeCreateContact(ctx context.Context, env MCPToolEnv, in mcpCreateContactInput) (any, *MCPToolError) {
	if appErr := validateMCPContactBody(in.mcpContactRecordBody); appErr != nil {
		return nil, mcpToolErrorFromApp(appErr)
	}
	return mcpRunCreate(env, "create_contact", in.IdempotencyKey, in, func() (any, *MCPToolError) {
		contact, appErr := env.Services.CreateContact(ctx, env.UserID, env.Cfg, in.record())
		if appErr != nil {
			return nil, mcpToolErrorFromApp(appErr)
		}
		return mcpContactResult(env, contact, in.IncludeSensitive)
	})
}

func invokeUpdateContact(ctx context.Context, env MCPToolEnv, in mcpUpdateContactInput) (any, *MCPToolError) {
	if in.ID < 1 {
		return nil, mcpRefusedf(MCPReasonNotFound, "contact %d not found", in.ID)
	}
	if appErr := validateMCPContactBody(in.mcpContactRecordBody); appErr != nil {
		return nil, mcpToolErrorFromApp(appErr)
	}
	contact, appErr := env.Services.UpdateContact(ctx, env.UserID, env.Cfg, uint(in.ID), in.IfMatch, in.record())
	if appErr != nil {
		return nil, mcpToolErrorFromApp(appErr)
	}
	return mcpContactResult(env, contact, in.IncludeSensitive)
}

func invokeSetFavourite(favourite bool) func(context.Context, MCPToolEnv, mcpContactStateInput) (any, *MCPToolError) {
	return func(_ context.Context, env MCPToolEnv, in mcpContactStateInput) (any, *MCPToolError) {
		if in.ID < 1 {
			return nil, mcpRefusedf(MCPReasonNotFound, "contact %d not found", in.ID)
		}
		contact, appErr := env.Services.SetContactFavorite(env.UserID, uint(in.ID), favourite)
		if appErr != nil {
			return nil, mcpToolErrorFromApp(appErr)
		}
		return mcpContactResult(env, contact, in.IncludeSensitive)
	}
}

// Production MCPServices for the contact write tools.

func (s dbMCPServices) CreateContact(ctx context.Context, userID uint, cfg config.Config, in models.ContactRecordInput) (*models.Contact, *apperrors.AppError) {
	return services.CreateContactFromRecord(ctx, s.db, cfg, userID, in)
}

func (s dbMCPServices) UpdateContact(ctx context.Context, userID uint, cfg config.Config, id uint, ifMatch string, in models.ContactRecordInput) (*models.Contact, *apperrors.AppError) {
	// PreserveSensitive: MCP never deletes a private/secret element (ADR 0047
	// section 4), so a blind update cannot erase what the caller did not see.
	return services.UpdateContactFromRecord(ctx, s.db, cfg, userID, id, ifMatch, in, services.ContactUpdateOptions{PreserveSensitive: true})
}

func (s dbMCPServices) SetContactFavorite(userID, id uint, favourite bool) (*models.Contact, *apperrors.AppError) {
	return services.SetContactFavorite(s.db, userID, id, favourite)
}

func (s dbMCPServices) ContactRecord(contact *models.Contact, cfg config.Config, includeSensitive bool) models.ContactRecordResponse {
	resp := models.NewContactRecordResponseFiltered(contact, cfg.ProfilePhotoDir, s.db, includeSensitive)
	if !includeSensitive {
		mcpWithholdSensitive(&resp)
	}
	return resp
}

func (s dbMCPServices) RunIdempotent(now func() time.Time, userID uint, key, tool string, input []byte, fn func() (string, error)) (string, bool, error) {
	return idempotency.RunToolCall(s.db, now, userID, key, tool, input, fn)
}
