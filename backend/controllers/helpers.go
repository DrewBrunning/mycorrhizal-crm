package controllers

import (
	"encoding/base64"
	"errors"
	"fmt"
	"mycorrhizal/config"
	apperrors "mycorrhizal/errors"
	"mycorrhizal/internal/clock"
	"mycorrhizal/services"
	"strconv"
	"strings"
	"time"

	"github.com/gin-gonic/gin"
	"gorm.io/gorm"
)

const (
	defaultPage  = 1
	defaultLimit = 25
	maxLimit     = 100
)

// PaginationParams represents sanitized pagination query values.
type PaginationParams struct {
	Page   int
	Limit  int
	Offset int
}

// requirePathUintID validates that a numeric-PK path parameter (:id,
// :repo_id, ...) is a well-formed non-negative integer before it reaches a
// GORM lookup. Handlers pass c.Param(...) straight into db.First(&x, id); a
// non-integer or out-of-range value (Schemathesis fuzzes things like
// "null,null", huge integers, and negative numbers) makes the SQLite driver
// return a non-ErrRecordNotFound error, which the existing
// ErrRecordNotFound-vs-else branch turns into a 500 instead of the correct
// 400 (issue #524). On a malformed value this aborts the request with 400
// and returns ok=false; callers must check ok and return immediately. On
// success it returns the raw path value unchanged, so existing
// `db.First(&x, id)` call sites keep working exactly as before.
func requirePathUintID(c *gin.Context, param string) (string, bool) {
	raw := c.Param(param)
	if _, err := strconv.ParseUint(raw, 10, 64); err != nil {
		apperrors.AbortWithError(c, apperrors.ErrInvalidInput(param, "must be a positive integer").WithReason(apperrors.ReasonIntegrationIdInvalid, nil).WithDetails(param, raw))
		return "", false
	}
	return raw, true
}

func currentUserID(c *gin.Context) (uint, bool) {
	value, exists := c.Get("userID")
	if !exists {
		apperrors.AbortWithError(c, apperrors.ErrUnauthorized("Authentication required").WithReason(apperrors.ReasonAuthRequired, nil))
		return 0, false
	}

	userID, ok := value.(uint)
	if !ok {
		apperrors.AbortWithError(c, apperrors.ErrUnauthorized("Authentication required").WithReason(apperrors.ReasonAuthRequired, nil))
		return 0, false
	}

	return userID, true
}

func currentConfig(c *gin.Context) config.Config {
	if val, exists := c.Get("cfg"); exists {
		if cfg, ok := val.(config.Config); ok {
			return cfg
		}
	}
	return config.Config{}
}

// checkIfMatch enforces an optional RFC 9110 If-Match precondition for the
// REST conditional-write scheme (CON-01, issue #456, ADR 0008).
//
// Enforcement is opt-in: a request with no If-Match header writes
// unconditionally, exactly as before this ticket (last-writer-wins) — so
// existing clients and MAINT-02 (#491) are unaffected. When If-Match IS
// present it is matched against the row's current monotonic revision token
// (issue #591, ADR 0006), which the caller must have just loaded:
//
//   - `If-Match: *`            matches any existing row (the caller already
//     proved the row exists by loading it, so this always passes here)
//   - `If-Match: "42"`         matches only revision 42 — quotes optional,
//     an optional weak `W/` prefix is tolerated, and a comma-separated list
//     matches if ANY member matches
//
// On a mismatch (including a malformed or unparseable value) the request is
// aborted with 412 Precondition Failed and the caller MUST return without
// touching the row. Returns true when the caller may proceed.
//
// CardDAV keeps its own separate If-Match path (carddav/backend.go), which
// compares against the `etag` string column — this helper is REST-only.
func checkIfMatch(c *gin.Context, currentRevision int64) bool {
	if err := services.CheckIfMatch(c.GetHeader("If-Match"), currentRevision); err != nil {
		apperrors.AbortWithError(c, err)
		return false
	}
	return true
}

// ifMatchSatisfied delegates to the shared predicate (issue #3349): the REST
// header and the MCP if_match input use one implementation.
func ifMatchSatisfied(header string, currentRevision int64) bool {
	return services.IfMatchSatisfied(header, currentRevision)
}

// abortDeleteTransactionError maps an error returned from a delete
// transaction onto the response: a typed *apperrors.AppError (the 404/412
// precondition outcomes from services.CheckDeletePrecondition) is surfaced
// verbatim, and any other error becomes the handler's database-error message.
func abortDeleteTransactionError(c *gin.Context, err error, message string) {
	var appErr *apperrors.AppError
	if errors.As(err, &appErr) {
		apperrors.AbortWithError(c, appErr)
		return
	}
	apperrors.AbortWithError(c, apperrors.ErrDatabase(message).WithError(err))
}

// handleRevisionConflict classifies an error from a revision-bearing
// entity's db.Save()/db.Updates() call (CON-01 follow-up, issues #920,
// #924; ADR 0018). A *models.ErrRevisionConflict means the atomic
// compare-and-swap in the model's AfterSave hook (models/revision_cas.go)
// found the row gone/soft-deleted (404) or still live but moved past the
// revision this request loaded (412) — a genuine concurrent-write outcome,
// not a database failure, so it must not fall through to the generic
// ErrDatabase(500) handling at each call site. Returns true once it has
// aborted the request; a false return means err is some other failure and
// the caller should handle it as before.
func handleRevisionConflict(c *gin.Context, entityName string, err error) bool {
	appErr := services.ClassifyRevisionConflict(entityName, err)
	if appErr == nil {
		return false
	}
	apperrors.AbortWithError(c, appErr)
	return true
}

// GetPaginationParams extracts pagination query params using shared defaults and bounds.
func GetPaginationParams(c *gin.Context) PaginationParams {
	page := parsePositiveOrDefault(c.DefaultQuery("page", "1"), defaultPage)
	limit := parsePositiveOrDefault(c.DefaultQuery("limit", "25"), defaultLimit)
	if limit > maxLimit {
		limit = maxLimit
	}

	return PaginationParams{
		Page:   page,
		Limit:  limit,
		Offset: (page - 1) * limit,
	}
}

func parsePositiveOrDefault(raw string, fallback int) int {
	value, err := strconv.Atoi(raw)
	if err != nil || value < 1 {
		return fallback
	}
	return value
}

// parseContactSort normalizes GET /contacts' ?sort= query param (T73):
// "updated_at" (default — today's (updated_at, id) cursor order), "name"
// (the denormalized sort_name key), or "created_at" (issue #1762's "recently
// added" order). Anything else is a 400, not a silent fallback — an
// explicitly-set parameter that is ignored is the worse failure (the same
// policy the handler applies to sort=name/created_at combined with ?since=).
func parseContactSort(c *gin.Context) (string, *apperrors.AppError) {
	sort := c.DefaultQuery("sort", "updated_at")
	switch sort {
	case "updated_at", "name", "created_at":
		return sort, nil
	default:
		return "", apperrors.ErrInvalidInput("sort", "must be one of: updated_at, name, created_at").WithReason(apperrors.ReasonValidationSortInvalid, map[string]any{"supported": "updated_at, name, created_at"})
	}
}

// parseActivitySort normalizes GET /activities' ?sort= query param (issue
// #2360): "updated_at" (default) is the sync order every existing client
// relies on; "date" is the human list order, by the activity's own date. An
// unrecognized value is a 400 rather than a silent fallback, the same policy
// as parseContactSort.
func parseActivitySort(c *gin.Context) (string, *apperrors.AppError) {
	sort := c.DefaultQuery("sort", "updated_at")
	switch sort {
	case "updated_at", "date":
		return sort, nil
	default:
		return "", apperrors.ErrInvalidInput("sort", "must be one of: updated_at, date").WithReason(apperrors.ReasonValidationSortInvalid, map[string]any{"supported": "updated_at, date"})
	}
}

// parseEntitySort normalizes GET /entities' ?sort= query param (issue #2744):
// "updated_at" (default) is the last-modified order existing clients rely on;
// "name" is the human list order over the derived, case-folded name key. An
// unrecognized value is a 400 rather than a silent fallback, the same policy
// as parseContactSort and parseActivitySort.
func parseEntitySort(c *gin.Context) (string, *apperrors.AppError) {
	sort := c.DefaultQuery("sort", "updated_at")
	switch sort {
	case "updated_at", "name":
		return sort, nil
	default:
		return "", apperrors.ErrInvalidInput("sort", "must be one of: updated_at, name").WithReason(apperrors.ReasonValidationSortInvalid, map[string]any{"supported": "updated_at, name"})
	}
}

// parseNoteSort normalizes GET /notes' ?sort= query param (issue #2744):
// "updated_at" (default) is the sync order every existing client relies on;
// "date" is the human list order, by the note's own date. The accepted set,
// the 400 policy and the reason params are exactly the activities list's
// (#2360), so it shares that parser.
func parseNoteSort(c *gin.Context) (string, *apperrors.AppError) {
	return parseActivitySort(c)
}

// ---------------------------------------------------------------------------
// Cursor pagination + change feeds (T17 — T17).
//
// Every list endpoint paginates with an opaque cursor instead of
// page/offset. The cursor is base64url("<RFC3339Nano UTC updated_at>|<id>")
// — a position in the total order (updated_at, id), which is stable under
// concurrent writes because `id` breaks ties that a bare `updated_at` would
// drop or duplicate at page boundaries. The shape is opaque to clients so it
// can change without another API-contract break.
// ---------------------------------------------------------------------------

// SyncMode describes how a collection is synced (T17's decided split).
const (
	// SyncModeIncremental collections are soft-deleted, support ?since= change
	// feeds, and normally drop `total` from their list response (exact counts are
	// expensive on the large, unboundedly-growing tables — contacts, notes,
	// activities, life_events). Preferences is a deliberate exception: it
	// soft-deletes and supports ?since= but is small enough that `total` stays
	// in browse mode.
	SyncModeIncremental = "incremental"
	// SyncModeFullResync collections are hard-deleted and bounded-small; a
	// client re-pulls them wholesale. `total` is cheap here and kept.
	SyncModeFullResync = "full_resync"
)

// IncrementalSyncCollections and FullResyncSyncCollections are the static
// sync-mode contract every list response carries, so a client can plan a
// sync without hardcoding which endpoints feed and which resync. Keep this
// in step with each entity's soft/hard-delete decision (see T17 and T26).
var (
	IncrementalSyncCollections = []string{
		"contacts", "notes", "activities", "life_events", "preferences",
		"cadence_policies", "conversation_agenda", "gifts",
	}
	FullResyncSyncCollections = []string{
		"circles", "households", "tags", "relationship_edges", "field_definitions",
		"external_identities", "external_activities",
	}
)

// buildSyncMeta returns the `sync` object every list response embeds: which
// sync mode THIS collection uses, plus the full static map of incremental vs
// full-resync collections so a client can plan a complete sync.
func buildSyncMeta(mode string) gin.H {
	return gin.H{
		"mode":        mode,
		"incremental": IncrementalSyncCollections,
		"full_resync": FullResyncSyncCollections,
	}
}

// Cursor is one position in the (updated_at, id) total order. ID is kept as
// its wire string and re-typed at each call site, since PK types differ
// (uint for gorm.Model entities, UUID strings for the others).
type Cursor struct {
	UpdatedAt time.Time
	ID        string
}

// NameCursor is one position in the (sort_name, id) total order used by
// GET /contacts?sort=name (T73) — the same opaque "resume after this row"
// idea as Cursor, but the leading component is the denormalized name-sort key
// (models.DeriveSortName) rather than a timestamp. Kept as a separate shape
// rather than a generalized Cursor because the two have different wire
// encodings and the name sort is deliberately local to the contacts list
// (T73 — never a feed, never any other list endpoint).
type NameCursor struct {
	SortName string
	ID       string
}

// PositionCursor is one position in the (position, id) total order used by a
// list sorted by an explicit integer `position` column (field definitions,
// issue #1210). Position is per-user display state, so unlike NameCursor this
// shape is not tied to one entity kind; it is deliberately a third small
// shape rather than a generalized cursor because the leading component is an
// integer with its own wire encoding.
type PositionCursor struct {
	Position int
	ID       string
}

// EncodeCursor renders a cursor as an opaque base64url string. id may be any
// of the PK types (uint, uint64, string); it is rendered with fmt.Sprint.
//
// The timestamp is encoded in its OWN location, not normalized to UTC:
// SQLite stores DATETIME values as TEXT in the driver's format WITH the
// timezone offset (e.g. "2006-01-02 15:04:05.999999999-07:00"), and the
// cursor predicate compares that TEXT lexicographically. A cursor converted
// to UTC would bind as "+00:00" and sort on the wrong side of every stored
// local-time string — the exact bug this comment exists to prevent. Keeping
// the wall-clock + offset lets the round-tripped bound value match the
// stored text byte-for-byte.
func EncodeCursor(updatedAt time.Time, id any) string {
	return base64.RawURLEncoding.EncodeToString(
		[]byte(updatedAt.Format(time.RFC3339Nano) + "|" + fmt.Sprint(id)),
	)
}

// DecodeCursor parses an opaque cursor back into its (updated_at, id)
// position. Returns an error for anything that is not a well-formed cursor.
func DecodeCursor(raw string) (*Cursor, error) {
	decoded, err := base64.RawURLEncoding.DecodeString(raw)
	if err != nil {
		return nil, errors.New("cursor is not valid base64url")
	}
	parts := strings.SplitN(string(decoded), "|", 2)
	if len(parts) != 2 || parts[0] == "" || parts[1] == "" {
		return nil, errors.New("cursor is malformed")
	}
	t, err := time.Parse(time.RFC3339Nano, parts[0])
	if err != nil {
		return nil, errors.New("cursor timestamp is malformed")
	}
	return &Cursor{UpdatedAt: t, ID: parts[1]}, nil
}

// createdCursorPrefix distinguishes the issue-#1762 created_at cursor from
// the updated_at cursor. Both are time-shaped, so unlike the name cursor a
// bare timestamp cannot tell them apart; the prefix is what lets a cursor
// minted under one time sort fail loudly under the other.
const createdCursorPrefix = "created:"

// EncodeCreatedCursor renders a created_at-sorted cursor as an opaque
// base64url string: base64url("created:<RFC3339Nano>|<id>").
func EncodeCreatedCursor(createdAt time.Time, id any) string {
	return base64.RawURLEncoding.EncodeToString(
		[]byte(createdCursorPrefix + createdAt.Format(time.RFC3339Nano) + "|" + fmt.Sprint(id)),
	)
}

// DecodeCreatedCursor parses a created_at-sorted cursor back into its
// (created_at, id) position, rejecting the updated_at shape so a cursor from
// another sort is never silently misapplied.
func DecodeCreatedCursor(raw string) (*Cursor, error) {
	decoded, err := base64.RawURLEncoding.DecodeString(raw)
	if err != nil {
		return nil, errors.New("cursor is not valid base64url")
	}
	s := string(decoded)
	if !strings.HasPrefix(s, createdCursorPrefix) {
		return nil, errors.New("cursor is a time-based cursor; expected a created_at-sorted cursor")
	}
	rest := strings.TrimPrefix(s, createdCursorPrefix)
	parts := strings.SplitN(rest, "|", 2)
	if len(parts) != 2 || parts[0] == "" || parts[1] == "" {
		return nil, errors.New("cursor is malformed")
	}
	t, err := time.Parse(time.RFC3339Nano, parts[0])
	if err != nil {
		return nil, errors.New("cursor timestamp is malformed")
	}
	return &Cursor{UpdatedAt: t, ID: parts[1]}, nil
}

// dateCursorPrefix distinguishes the issue-#2360 activity-date cursor from
// the other time-shaped cursors, so a cursor minted under one sort fails
// loudly under another.
const dateCursorPrefix = "date:"

// EncodeDateCursor renders an activity-date-sorted cursor as an opaque
// base64url string: base64url("date:<RFC3339Nano>|<id>"). The date keeps its
// own offset for the same byte-for-byte TEXT comparison reason as
// EncodeCursor.
func EncodeDateCursor(date time.Time, id any) string {
	return base64.RawURLEncoding.EncodeToString(
		[]byte(dateCursorPrefix + date.Format(time.RFC3339Nano) + "|" + fmt.Sprint(id)),
	)
}

// DecodeDateCursor parses an activity-date-sorted cursor back into its
// (date, id) position, rejecting every other cursor shape. The date rides in
// Cursor.UpdatedAt, the shared time component of the Cursor struct.
func DecodeDateCursor(raw string) (*Cursor, error) {
	decoded, err := base64.RawURLEncoding.DecodeString(raw)
	if err != nil {
		return nil, errors.New("cursor is not valid base64url")
	}
	s := string(decoded)
	if !strings.HasPrefix(s, dateCursorPrefix) {
		return nil, errors.New("cursor is not a date-sorted cursor")
	}
	parts := strings.SplitN(strings.TrimPrefix(s, dateCursorPrefix), "|", 2)
	if len(parts) != 2 || parts[0] == "" || parts[1] == "" {
		return nil, errors.New("cursor is malformed")
	}
	t, err := time.Parse(time.RFC3339Nano, parts[0])
	if err != nil {
		return nil, errors.New("cursor timestamp is malformed")
	}
	return &Cursor{UpdatedAt: t, ID: parts[1]}, nil
}

// EncodeNameCursor renders a T73 name-sort cursor as an opaque base64url
// string: base64url("sort_name|id"). Same wire idiom as EncodeCursor; only
// the leading component differs (a sort name instead of a timestamp).
func EncodeNameCursor(sortName string, id any) string {
	return base64.RawURLEncoding.EncodeToString(
		[]byte(sortName + "|" + fmt.Sprint(id)),
	)
}

// DecodeNameCursor parses a T73 name-sort cursor back into its
// (sort_name, id) position. Returns an error for anything that is not a
// well-formed name cursor. The timestamp-shape rejection exists so a cursor
// minted by an updated_at-sorted request fails loudly here instead of being
// silently treated as a sort name and matching nothing — the same explicit
// failure DecodeCursor gives a name-shaped cursor in the other direction.
//
// The separator is the LAST "|", not the first: the id is always the trailing
// numeric component, so a (pathological but legal) sort name that itself
// contains the delimiter still round-trips instead of being mis-split.
func DecodeNameCursor(raw string) (*NameCursor, error) {
	decoded, err := base64.RawURLEncoding.DecodeString(raw)
	if err != nil {
		return nil, errors.New("cursor is not valid base64url")
	}
	s := string(decoded)
	sep := strings.LastIndex(s, "|")
	if sep <= 0 || sep == len(s)-1 {
		return nil, errors.New("cursor is malformed")
	}
	sortName := s[:sep]
	if strings.HasPrefix(s, createdCursorPrefix) {
		return nil, errors.New("cursor is a created_at-sorted cursor; expected a name-sorted cursor")
	}
	if _, err := time.Parse(time.RFC3339Nano, sortName); err == nil {
		return nil, errors.New("cursor is a time-based cursor; expected a name-sorted cursor")
	}
	return &NameCursor{SortName: sortName, ID: s[sep+1:]}, nil
}

// EncodePositionCursor renders a position-sorted cursor as an opaque base64url
// string: base64url("<position>|<id>"). Same wire idiom as EncodeCursor/
// EncodeNameCursor, with an integer leading component.
func EncodePositionCursor(position int, id any) string {
	return base64.RawURLEncoding.EncodeToString(
		[]byte(strconv.Itoa(position) + "|" + fmt.Sprint(id)),
	)
}

// DecodePositionCursor parses a position-sorted cursor back into its
// (position, id) pair. A non-integer leading component (e.g. a timestamp from
// the time-based shape) fails here, so a cursor minted by another endpoint is
// rejected rather than silently matching nothing.
func DecodePositionCursor(raw string) (*PositionCursor, error) {
	decoded, err := base64.RawURLEncoding.DecodeString(raw)
	if err != nil {
		return nil, errors.New("cursor is not valid base64url")
	}
	parts := strings.SplitN(string(decoded), "|", 2)
	if len(parts) != 2 || parts[0] == "" || parts[1] == "" {
		return nil, errors.New("cursor is malformed")
	}
	position, err := strconv.Atoi(parts[0])
	if err != nil {
		return nil, errors.New("cursor position is malformed")
	}
	return &PositionCursor{Position: position, ID: parts[1]}, nil
}

// CursorParams is the sanitized set of pagination controls shared by every
// list handler.
type CursorParams struct {
	// Limit bounds the page size (default 25, max 100).
	Limit int
	// Order is "asc" or "desc" (default "desc"). The change feed (?since=)
	// always resolves to "asc" so a replica replays history forward.
	Order string
	// Cursor is the resume-after position supplied via ?cursor= or ?since=,
	// in the (updated_at, id) shape. Only one of Cursor/NameCursor is ever
	// set.
	Cursor *Cursor
	// NameCursor is the T73 resume-after position supplied via ?cursor= when
	// the request is GET /contacts?sort=name — the (sort_name, id) shape.
	// Every other list endpoint leaves it nil.
	NameCursor *NameCursor
	// CreatedCursor is the issue-#1762 resume-after position supplied via
	// ?cursor= when the request is GET /contacts?sort=created_at — the
	// (created_at, id) shape.
	CreatedCursor *Cursor
	// DateCursor is the issue-#2360 resume-after position supplied via
	// ?cursor= when the request is GET /activities?sort=date — the (date, id)
	// shape, with the date in Cursor.UpdatedAt.
	DateCursor *Cursor
	// PositionCursor is the resume-after position supplied via ?cursor= when
	// the request is a list ordered by an explicit integer `position` column
	// (field definitions, issue #1210) — the (position, id) shape. Every
	// other list endpoint leaves it nil.
	PositionCursor *PositionCursor
	// Since is true when the request was a ?since= change-feed request.
	Since bool
}

// cursorKind selects which ?cursor= shape GetCursorParams decodes: the
// time-based (updated_at, id) Cursor (every list endpoint, and the ?since=
// feed) or the T73 name-based (sort_name, id) NameCursor. The name shape is
// deliberately opt-in per caller — see GetCursorParamsForSort.
type cursorKind int

const (
	cursorUpdatedAt cursorKind = iota
	cursorName
	cursorPosition
	cursorCreatedAt
	cursorDate
)

// GetCursorParams extracts cursor pagination controls from the request,
// sharing defaults/bounds with the legacy offset parser above. A malformed
// ?cursor= or ?since= is an error (caller aborts with 400); both are
// exclusive-of-the-position "resume after this row" predicates. The ?cursor=
// value is decoded as a time-based cursor — the shape every endpoint except
// GET /contacts?sort=name uses. Since only GetContacts (via
// GetCursorParamsForSort) needs the name shape, the switch never leaks it
// anywhere else.
func GetCursorParams(c *gin.Context) (CursorParams, *apperrors.AppError) {
	return cursorParams(c, cursorUpdatedAt)
}

// GetCursorParamsForSort is the T73 variant of GetCursorParams for the
// contacts list: when sort is "name", a ?cursor= value is decoded as a
// (sort_name, id) NameCursor instead of a time-based Cursor. ?since= is
// ALWAYS decoded as time-based — the change feed is sync state ordered by
// (updated_at, id), never by name — and GetContacts rejects sort=name+since
// before this matters. Any other sort value falls through to the time-based
// shape.
func GetCursorParamsForSort(c *gin.Context, sort string) (CursorParams, *apperrors.AppError) {
	kind := cursorUpdatedAt
	switch sort {
	case "name":
		kind = cursorName
	case "created_at":
		kind = cursorCreatedAt
	}
	return cursorParams(c, kind)
}

// GetCursorParamsForActivitySort is the issue-#2360 variant of
// GetCursorParams for the activities list: when sort is "date", a ?cursor=
// value is decoded as a (date, id) cursor. ?since= stays time-based.
func GetCursorParamsForActivitySort(c *gin.Context, sort string) (CursorParams, *apperrors.AppError) {
	kind := cursorUpdatedAt
	if sort == "date" {
		kind = cursorDate
	}
	return cursorParams(c, kind)
}

// GetCursorParamsForPosition is the field-definitions (issue #1210) variant:
// a ?cursor= value is decoded as a (position, id) PositionCursor and the
// default ?order= is ASC, because `position` is the user's own display order
// (ascending) rather than a newest-first creation order. An explicit
// ?order=asc|desc is still honoured.
func GetCursorParamsForPosition(c *gin.Context) (CursorParams, *apperrors.AppError) {
	params, err := cursorParams(c, cursorPosition)
	if err != nil {
		return params, err
	}
	if c.Query("order") == "" {
		params.Order = "asc"
	}
	return params, nil
}

func cursorParams(c *gin.Context, kind cursorKind) (CursorParams, *apperrors.AppError) {
	limit := parsePositiveOrDefault(c.DefaultQuery("limit", "25"), defaultLimit)
	if limit > maxLimit {
		limit = maxLimit
	}

	params := CursorParams{
		Limit: limit,
		Order: c.DefaultQuery("order", "desc"),
	}
	if params.Order != "asc" {
		params.Order = "desc"
	}

	if raw := c.Query("cursor"); raw != "" {
		switch kind {
		case cursorName:
			cur, err := DecodeNameCursor(raw)
			if err != nil {
				return params, apperrors.ErrInvalidInput("cursor", err.Error()).WithReason(apperrors.ReasonValidationCursorInvalid, map[string]any{"reason": err.Error()})
			}
			params.NameCursor = cur
		case cursorPosition:
			cur, err := DecodePositionCursor(raw)
			if err != nil {
				return params, apperrors.ErrInvalidInput("cursor", err.Error()).WithReason(apperrors.ReasonValidationCursorInvalid, map[string]any{"reason": err.Error()})
			}
			params.PositionCursor = cur
		case cursorCreatedAt:
			cur, err := DecodeCreatedCursor(raw)
			if err != nil {
				return params, apperrors.ErrInvalidInput("cursor", err.Error()).WithReason(apperrors.ReasonValidationCursorInvalid, map[string]any{"reason": err.Error()})
			}
			params.CreatedCursor = cur
		case cursorDate:
			cur, err := DecodeDateCursor(raw)
			if err != nil {
				return params, apperrors.ErrInvalidInput("cursor", err.Error()).WithReason(apperrors.ReasonValidationCursorInvalid, map[string]any{"reason": err.Error()})
			}
			params.DateCursor = cur
		case cursorUpdatedAt:
			cur, err := DecodeCursor(raw)
			if err != nil {
				return params, apperrors.ErrInvalidInput("cursor", err.Error()).WithReason(apperrors.ReasonValidationCursorInvalid, map[string]any{"reason": err.Error()})
			}
			params.Cursor = cur
		}
	}
	if raw := c.Query("since"); raw != "" {
		cur, err := DecodeCursor(raw)
		if err != nil {
			return params, apperrors.ErrInvalidInput("since", err.Error()).WithReason(apperrors.ReasonValidationSinceInvalid, map[string]any{"reason": err.Error()})
		}
		params.Cursor = cur
		params.Since = true
	}
	// The change feed must always move forward: newest-page-first browsing is
	// only meaningful for a live list, not for replaying history.
	if params.Since {
		params.Order = "asc"
	}
	return params, nil
}

// CheckFeedCursorAge returns a 410 Gone error when a ?since= cursor predates
// the purge retention window (T26) — the sync horizon. Soft-deleted rows
// older than the window have been hard-deleted by the purge job, so a client
// resuming from such a cursor has permanently missed tombstones and can only
// converge via a full resync. The retention number here is deliberately the
// SAME config the purge job reads (config.Config.DeleteRetentionDays) so the
// two can never drift apart. Only ?since= (feed) cursors are checked: a
// plain ?cursor= is transient UI navigation, not long-lived sync state.
func CheckFeedCursorAge(c *gin.Context, params CursorParams) *apperrors.AppError {
	if !params.Since || params.Cursor == nil {
		return nil
	}
	cutoff := clock.FromContext(c).Now().AddDate(0, 0, -currentConfig(c).DeleteRetentionDays)
	if params.Cursor.UpdatedAt.Before(cutoff) {
		return apperrors.ErrGone(
			"cursor is older than the retention window (DELETED_RETENTION_DAYS); "+
				"deleted rows have been purged — full resync required",
		).WithReason(apperrors.ReasonValidationCursorExpired, nil)
	}
	return nil
}

// cursorPredicate returns the SQL row-value predicate that selects rows
// strictly after (asc) or strictly before (desc) the cursor position, using
// the (updated_at, id) feed key. id is passed already re-typed to the
// table's PK column type so SQLite's type ordering cannot miscompare (a TEXT
// "5" compares less than INTEGER 5).
func cursorPredicate(table string, cursor *Cursor, id any, desc bool) (string, any, any) {
	op := ">"
	if desc {
		op = "<"
	}
	return fmt.Sprintf("(%s.updated_at, %s.id) %s (?, ?)", table, table, op), cursor.UpdatedAt, id
}

// nameCursorPredicate is the T73 name-sort analog of cursorPredicate: the
// row-value predicate over the (sort_name, id) key. Same "strictly after
// (asc) / strictly before (desc)" semantics and same explicit-id rule.
func nameCursorPredicate(table string, cursor *NameCursor, id any, desc bool) (string, any, any) {
	op := ">"
	if desc {
		op = "<"
	}
	return fmt.Sprintf("(%s.sort_name, %s.id) %s (?, ?)", table, table, op), cursor.SortName, id
}

// positionCursorPredicate is the issue-#1210 analog of cursorPredicate over
// the (position, id) display-order key. Same "strictly after (asc) /
// strictly before (desc)" semantics and same explicit-id rule.
func positionCursorPredicate(table string, cursor *PositionCursor, id any, desc bool) (string, any, any) {
	op := ">"
	if desc {
		op = "<"
	}
	return fmt.Sprintf("(%s.position, %s.id) %s (?, ?)", table, table, op), cursor.Position, id
}

// cursorOrderBy orders a query by the (updated_at, id) feed key in the given
// direction — the order that makes cursor pagination total and stable.
func cursorOrderBy(q *gorm.DB, table string, desc bool) *gorm.DB {
	dir := "ASC"
	if desc {
		dir = "DESC"
	}
	return q.Order(table + ".updated_at " + dir).Order(table + ".id " + dir)
}

// nameCursorOrderBy is the T73 name-sort analog of cursorOrderBy: order by
// the (sort_name, id) key in the given direction, the tiebreak-by-id making
// the order total for contacts sharing a sort_name.
func nameCursorOrderBy(q *gorm.DB, table string, desc bool) *gorm.DB {
	dir := "ASC"
	if desc {
		dir = "DESC"
	}
	return q.Order(table + ".sort_name " + dir).Order(table + ".id " + dir)
}

// createdAtCursorPredicate is the issue-#1762 analog of cursorPredicate over
// the (created_at, id) key — the "recently added" order. Same
// strictly-after/before semantics.
func createdAtCursorPredicate(table string, cursor *Cursor, id any, desc bool) (string, any, any) {
	op := ">"
	if desc {
		op = "<"
	}
	return fmt.Sprintf("(%s.created_at, %s.id) %s (?, ?)", table, table, op), cursor.UpdatedAt, id
}

// createdAtCursorOrderBy orders a query by the (created_at, id) key in the
// given direction — the issue-#1762 "recently added" cursor order.
func createdAtCursorOrderBy(q *gorm.DB, table string, desc bool) *gorm.DB {
	dir := "ASC"
	if desc {
		dir = "DESC"
	}
	return q.Order(table + ".created_at " + dir).Order(table + ".id " + dir)
}

// dateCursorPredicate is the issue-#2360 analog of cursorPredicate over the
// (date, id) key — the activities list order. Same strictly-after/before
// semantics and explicit-id rule.
func dateCursorPredicate(table string, cursor *Cursor, id any, desc bool) (string, any, any) {
	op := ">"
	if desc {
		op = "<"
	}
	return fmt.Sprintf("(%s.date, %s.id) %s (?, ?)", table, table, op), cursor.UpdatedAt, id
}

// dateCursorOrderBy orders a query by the (date, id) key in the given
// direction; the id tiebreak makes the order total for same-day activities.
func dateCursorOrderBy(q *gorm.DB, table string, desc bool) *gorm.DB {
	dir := "ASC"
	if desc {
		dir = "DESC"
	}
	return q.Order(table + ".date " + dir).Order(table + ".id " + dir)
}

// positionCursorOrderBy is the issue-#1210 analog of cursorOrderBy: order by
// the (position, id) display-order key in the given direction, the
// tiebreak-by-id making the order total for rows sharing a position.
func positionCursorOrderBy(q *gorm.DB, table string, desc bool) *gorm.DB {
	dir := "ASC"
	if desc {
		dir = "DESC"
	}
	return q.Order(table + ".position " + dir).Order(table + ".id " + dir)
}

// parseCursorID re-types a cursor's string ID to a uint PK column value.
func parseCursorID(cursor *Cursor) (uint, bool) {
	return parseUintID(cursor.ID)
}

// parseUintID re-types a cursor's string ID to a uint PK column value,
// shared by the time-based and name-based cursor shapes.
func parseUintID(raw string) (uint, bool) {
	// Parse at the platform's uint width so the conversion below cannot
	// truncate (CodeQL go/incorrect-integer-conversion); an id too large for
	// uint is rejected as malformed.
	id, err := strconv.ParseUint(raw, 10, strconv.IntSize)
	if err != nil {
		return 0, false
	}
	return uint(id), true
}

// requirePathUint is requirePathUintID for callers that hand the id to a
// shared write service (issue #3349), which takes a numeric id.
func requirePathUint(c *gin.Context, param string) (uint, bool) {
	raw, ok := requirePathUintID(c, param)
	if !ok {
		return 0, false
	}
	n, err := strconv.ParseUint(raw, 10, strconv.IntSize)
	if err != nil {
		apperrors.AbortWithError(c, apperrors.ErrInvalidInput(param, "must be a positive integer").WithReason(apperrors.ReasonIntegrationIdInvalid, nil).WithDetails(param, raw))
		return 0, false
	}
	return uint(n), true
}
