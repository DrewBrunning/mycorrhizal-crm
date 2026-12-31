package services

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"errors"
	"fmt"
	"mycorrhizal/config"
	"mycorrhizal/contactmodel"
	apperrors "mycorrhizal/errors"
	"mycorrhizal/internal/faults"
	"mycorrhizal/models"
	"mycorrhizal/photostore"
	"sort"
	"strings"
	"sync"
	"time"

	"github.com/rs/zerolog"
	"gorm.io/gorm"
)

// faultImportConfirm is the failure-injection seam for the import confirm
// transaction (issue #434). Armed via the faults package, it fails the whole
// confirm at the transaction boundary — every contact created or updated
// inside the transaction rolls back, the session is left unconsumed (a retry
// works), and no partial import can survive. The injection tests assert that
// failed-closed outcome; the external-fault job can arm the same seam by name.
// See docs/development/fault-injection.md.
const faultImportConfirm = "services.import.confirm"

// sessionExpiry is how long an in-progress import wizard session is kept server-side.
const sessionExpiry = 15 * time.Minute

// MaxImportSessionsPerUser bounds how many in-progress import sessions one
// user may hold at once (issue #415). Sessions are held in memory and each
// can carry up to MaxVCFContacts contacts or MaxCSVRows rows (plus embedded
// photos), so an unbounded count would let a single authenticated user push
// the server's RAM without limit. 5 is more than any legitimate multi-tab
// import needs; an upload beyond the cap is rejected with a 429 until an
// existing session expires or is confirmed.
const MaxImportSessionsPerUser = 5

// importSessionData holds the server-side state for an in-progress import wizard.
// Sessions are kept in memory only (not persisted) and are lost on restart.
type importSessionData struct {
	session     models.ImportSession
	rows        [][]string       // CSV rows (nil for VCF imports)
	importType  string           // "csv", "vcf", or "records" — what Confirm/ConfirmVCF dispatch on
	vcfContacts []VCFContactData // VCF parsed contacts (nil for CSV imports)
	csvContacts []models.Contact // CSV contacts built during preview (nil for VCF imports)

	// fileDiagnostics are the upload's file-level notices (e.g. the
	// Windows-1252 fallback warning, issue #2669), echoed on the preview
	// response of a CSV session.
	fileDiagnostics []contactmodel.Diagnostic

	// sourceFormat is the true origin of the data for the persisted
	// import_runs history (issue #651): "csv" | "vcf" | "jscontact" |
	// "records". Distinct from importType because the JSContact upload path
	// produces an importType "vcf" session (it confirms through the same
	// pipeline) yet its real source format is "jscontact". Set by each
	// Create*Session; Confirm/ConfirmVCF fall back to importType if it is
	// empty (a session mid-flight across a deploy).
	sourceFormat string

	// boundShareID, when non-empty, ties this session to the ContactShare
	// (P1, P1) whose accept step
	// created it — see CreateVCFSessionForShare/SessionBelongsToShare below.
	// Empty for ordinary CSV/VCF/JSContact import sessions.
	boundShareID string

	// dataMu guards the mutable preview/confirm payload: session.Mappings,
	// session.PreviewRows, session.PreviewCached, csvContacts, vcfContacts,
	// and boundShareID. PreviewCSV writes it while Confirm/ConfirmVCF read it,
	// so both paths must share this lock (confirmMu alone only serializes
	// confirms against each other).
	dataMu sync.RWMutex

	// confirmMu serializes concurrent confirms of this same session so a race
	// cannot apply an import twice (T57 idempotent confirm). confirmed, when
	// non-nil, means a confirm has already committed and its result is
	// authoritative — later confirms replay it instead of re-applying.
	confirmMu sync.Mutex
	confirmed *models.ImportResult
}

// confirmedImport is the tiny post-confirm tombstone kept so a client that
// lost a confirm's response can retry the same session_id idempotently (T57)
// instead of 404ing and re-uploading (which would double-import). The full
// session payload is deleted on confirm; only the result, its owner, and an
// expiry are retained until the normal session window closes.
type confirmedImport struct {
	userID    uint
	result    models.ImportResult
	expiresAt time.Time
}

// ImportSessionManager owns the lifecycle of in-progress import sessions: creation,
// retrieval/validation, preview generation, confirmation, and expiry. It is the single
// owner of import state so controllers only need to validate input and delegate.
type ImportSessionManager struct {
	mu       sync.RWMutex
	sessions map[string]*importSessionData

	// confirmedResults maps a consumed session_id to its import result for
	// the remainder of the session's 15-minute window (T57 idempotency).
	confirmedResults map[string]confirmedImport
}

// NewImportSessionManager creates an empty session manager.
func NewImportSessionManager() *ImportSessionManager {
	return &ImportSessionManager{
		sessions:         make(map[string]*importSessionData),
		confirmedResults: make(map[string]confirmedImport),
	}
}

// generateSessionID creates a random session ID.
func generateSessionID() string {
	bytes := make([]byte, 16)
	rand.Read(bytes)
	return hex.EncodeToString(bytes)
}

// CleanupExpired removes expired import sessions. Safe to call from a goroutine.
func (m *ImportSessionManager) CleanupExpired() {
	m.mu.Lock()
	defer m.mu.Unlock()

	now := Now()
	for id, data := range m.sessions {
		if now.After(data.session.ExpiresAt) {
			delete(m.sessions, id)
		}
	}
	for id, rec := range m.confirmedResults {
		if now.After(rec.expiresAt) {
			delete(m.confirmedResults, id)
		}
	}
}

// rememberConfirmed stores the result of a just-consumed session so a retried
// confirm can replay it (T57). The caller must already hold the session's
// confirmMu; the tombstone itself is guarded by the manager mutex.
func (m *ImportSessionManager) rememberConfirmed(sessionID string, userID uint, result models.ImportResult) {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.confirmedResults[sessionID] = confirmedImport{
		userID:    userID,
		result:    result,
		expiresAt: Now().Add(sessionExpiry),
	}
}

// persistImportRun writes one immutable import_runs history row (issue #651)
// for a just-committed import. Best-effort by construction (models.RecordImportRun
// logs and swallows any write error) — the import has already succeeded and its
// history must not be able to un-succeed it. Called only on the first-commit
// path of Confirm/ConfirmVCF, never on the idempotent replay (which returns
// before reaching here), so it cannot double-count.
func (m *ImportSessionManager) persistImportRun(db *gorm.DB, userID uint, sd *importSessionData, result models.ImportResult) {
	format := sd.sourceFormat
	if format == "" {
		format = sd.importType // a session created before this field existed, mid-flight across a deploy
	}
	models.RecordImportRun(context.Background(), db, models.ImportRun{
		UserID:         userID,
		Format:         format,
		TotalProcessed: result.TotalProcessed,
		Created:        result.Created,
		Updated:        result.Updated,
		Skipped:        result.Skipped,
		ErrorCount:     len(result.Errors),
		Issues:         result.Issues,
	})
}

// replayConfirmed returns the stored result of an already-consumed session if
// it belongs to userID and has not expired yet. It is the idempotent-confirm
// path (T57): a client that lost the first confirm's response retries the same
// session_id and gets the original result instead of a 404 and a duplicate
// re-upload.
func (m *ImportSessionManager) replayConfirmed(sessionID string, userID uint) (models.ImportResult, bool) {
	m.mu.RLock()
	rec, exists := m.confirmedResults[sessionID]
	m.mu.RUnlock()

	if !exists || rec.userID != userID {
		return models.ImportResult{}, false
	}
	if Now().After(rec.expiresAt) {
		m.mu.Lock()
		delete(m.confirmedResults, sessionID)
		m.mu.Unlock()
		return models.ImportResult{}, false
	}
	return rec.result, true
}

// get retrieves and validates an import session, enforcing ownership and expiry.
func (m *ImportSessionManager) get(sessionID string, userID uint) (*importSessionData, *apperrors.AppError) {
	m.mu.RLock()
	sessionData, exists := m.sessions[sessionID]
	m.mu.RUnlock()

	if !exists {
		return nil, apperrors.ErrNotFoundMessage("Import session expired or not found").WithReason(apperrors.ReasonImportSessionNotFound, nil)
	}

	if sessionData.session.UserID != userID {
		return nil, apperrors.ErrNotFoundMessage("Import session expired or not found").WithReason(apperrors.ReasonImportSessionNotFound, nil)
	}

	if Now().After(sessionData.session.ExpiresAt) {
		m.mu.Lock()
		delete(m.sessions, sessionID)
		m.mu.Unlock()
		return nil, apperrors.ErrNotFoundMessage("Import session expired").WithReason(apperrors.ReasonImportSessionExpired, nil)
	}

	return sessionData, nil
}

// Delete removes a session, typically after a completed import.
func (m *ImportSessionManager) Delete(sessionID string) {
	m.mu.Lock()
	delete(m.sessions, sessionID)
	m.mu.Unlock()
}

// CountActive returns the number of live (non-expired) sessions owned by
// userID. Upload handlers call this before creating a new session to enforce
// MaxImportSessionsPerUser (issue #415). Expired sessions are counted as
// gone rather than as consuming quota — a user whose sessions aged out can
// upload again without deleting anything. The check is not atomic with the
// subsequent create (a burst of concurrent uploads can briefly exceed the
// cap by the concurrency of that burst); this is a memory bound, not a
// transaction — each session is capped in size and expires in 15 minutes, so
// overshoot is bounded and self-healing.
func (m *ImportSessionManager) CountActive(userID uint) int {
	m.mu.RLock()
	defer m.mu.RUnlock()
	now := Now()
	count := 0
	for _, data := range m.sessions {
		if data.session.UserID == userID && now.Before(data.session.ExpiresAt) {
			count++
		}
	}
	return count
}

// CreateCSVSession stores a freshly parsed CSV upload and returns its session ID.
func (m *ImportSessionManager) CreateCSVSession(userID uint, headers []string, rows [][]string) string {
	return m.CreateCSVSessionWithDiagnostics(userID, headers, rows, nil)
}

// CreateCSVSessionWithDiagnostics is CreateCSVSession carrying the upload's
// file-level diagnostics so the later preview response can repeat them.
func (m *ImportSessionManager) CreateCSVSessionWithDiagnostics(userID uint, headers []string, rows [][]string, fileDiags []contactmodel.Diagnostic) string {
	sessionID := generateSessionID()
	now := Now()

	m.mu.Lock()
	m.sessions[sessionID] = &importSessionData{
		session: models.ImportSession{
			ID:        sessionID,
			UserID:    userID,
			Headers:   headers,
			Rows:      rows,
			CreatedAt: now,
			ExpiresAt: now.Add(sessionExpiry),
		},
		rows:            rows,
		importType:      "csv",
		sourceFormat:    models.ImportFormatCSV,
		fileDiagnostics: fileDiags,
	}
	m.mu.Unlock()

	return sessionID
}

// CreateVCFSession stores a freshly parsed VCF upload (whose preview is computed at
// upload time) and returns its session ID.
func (m *ImportSessionManager) CreateVCFSession(userID uint, vcfContacts []VCFContactData, previews []models.ImportRowPreview) string {
	return m.createVCFLikeSession(userID, vcfContacts, previews, "vcf", models.ImportFormatVCF)
}

// CreateJSContactSession stores a freshly parsed JSContact upload. The session
// is shape-identical to a VCF session and confirms through the same
// /contacts/import/vcf/confirm pipeline (importType "vcf"), so only the
// persisted sourceFormat distinguishes it — "jscontact" for the import_runs
// history (issue #651).
func (m *ImportSessionManager) CreateJSContactSession(userID uint, vcfContacts []VCFContactData, previews []models.ImportRowPreview) string {
	return m.createVCFLikeSession(userID, vcfContacts, previews, "vcf", models.ImportFormatJSContact)
}

// CreateRecordsSession is CreateVCFSession for a batch of neutral Card/CRM
// records (T96's Android device-contacts import): the records are converted
// to flat []VCFContactData by the caller, so the session is shape-identical
// to a VCF session and the existing ConfirmVCF pipeline — including photo
// handling, which device contacts simply never trigger — confirms it. The
// importType is "records" so ConfirmVCF can label merge notes accurately and
// log the real source.
func (m *ImportSessionManager) CreateRecordsSession(userID uint, vcfContacts []VCFContactData, previews []models.ImportRowPreview) string {
	return m.createVCFLikeSession(userID, vcfContacts, previews, "records", models.ImportFormatRecords)
}

// createVCFLikeSession is the shared implementation behind CreateVCFSession/
// CreateJSContactSession/CreateRecordsSession; importType is what ConfirmVCF
// dispatches and labels on, sourceFormat is what the import_runs history
// records (issue #651).
func (m *ImportSessionManager) createVCFLikeSession(userID uint, vcfContacts []VCFContactData, previews []models.ImportRowPreview, importType, sourceFormat string) string {
	sessionID := generateSessionID()
	now := Now()

	m.mu.Lock()
	m.sessions[sessionID] = &importSessionData{
		session: models.ImportSession{
			ID:            sessionID,
			UserID:        userID,
			CreatedAt:     now,
			ExpiresAt:     now.Add(sessionExpiry),
			PreviewRows:   previews,
			PreviewCached: true,
		},
		importType:   importType,
		sourceFormat: sourceFormat,
		vcfContacts:  vcfContacts,
	}
	m.mu.Unlock()

	return sessionID
}

// CreateVCFSessionForShare is CreateVCFSession plus binding the resulting
// session to shareID (P1's ContactShare.ID). This closes a real gap:
// without the binding, ConfirmContactShare would accept *any* session ID
// the client sends as long as it belongs to the same user — including the
// preview session for a *different* pending share, or an unrelated ordinary
// CSV/VCF/JSContact import — and still flip the requested share to
// accepted, decoupling its status/RespondedAt from the data that actually
// landed. Not a cross-user hole (SessionBelongsToShare still requires the
// session to belong to userID first), but a real integrity gap within one
// account. See SessionBelongsToShare, called by ConfirmContactShare before
// ConfirmVCF ever touches the session.
func (m *ImportSessionManager) CreateVCFSessionForShare(userID uint, shareID string, vcfContacts []VCFContactData, previews []models.ImportRowPreview) string {
	sessionID := m.CreateVCFSession(userID, vcfContacts, previews)
	m.mu.RLock()
	sd, exists := m.sessions[sessionID]
	m.mu.RUnlock()
	if exists {
		sd.dataMu.Lock()
		sd.boundShareID = shareID
		sd.dataMu.Unlock()
	}
	return sessionID
}

// SessionBelongsToShare reports whether sessionID (already required to
// belong to userID) was minted for shareID's own accept step via
// CreateVCFSessionForShare — false for an expired/foreign/nonexistent
// session, an ordinary (unbound) import session, or one bound to a
// different share.
func (m *ImportSessionManager) SessionBelongsToShare(sessionID string, userID uint, shareID string) bool {
	sessionData, err := m.get(sessionID, userID)
	if err != nil {
		return false
	}
	sessionData.dataMu.RLock()
	boundShareID := sessionData.boundShareID
	sessionData.dataMu.RUnlock()
	return shareID != "" && boundShareID == shareID
}

// PreviewCSV applies mappings to a CSV session, caches the built contacts and preview
// rows for the confirm step, and returns the preview response.
func (m *ImportSessionManager) PreviewCSV(db *gorm.DB, userID uint, req models.ImportPreviewRequest) (*models.ImportPreviewResponse, *apperrors.AppError) {
	sessionData, err := m.get(req.SessionID, userID)
	if err != nil {
		return nil, err
	}

	fixed, fixedErr := ResolveImportFixedAssignment(db, userID, req.AssignCircleIDs, req.AssignTagIDs)
	if fixedErr != nil {
		return nil, fixedErr
	}

	contacts, previews, stats := GenerateCSVPreview(db, userID, sessionData.rows, sessionData.session.Headers, req.Mappings)

	// Cache preview data and built contacts in the session for the confirm step.
	m.mu.RLock()
	sd, exists := m.sessions[req.SessionID]
	m.mu.RUnlock()
	if exists {
		sd.dataMu.Lock()
		sd.session.Mappings = req.Mappings
		sd.session.PreviewRows = previews
		sd.session.PreviewCached = true
		sd.csvContacts = contacts
		sd.dataMu.Unlock()
	}

	return &models.ImportPreviewResponse{
		SessionID:      req.SessionID,
		Rows:           previews,
		TotalRows:      len(previews),
		ValidRows:      stats.ValidCount,
		DuplicateCount: stats.DuplicateCount,
		ErrorCount:     stats.ErrorCount,

		FileDiagnostics: models.DiagnosticsOrEmpty(sessionData.fileDiagnostics),
		FixedAssignment: BuildImportFixedAssignmentPreview(fixed, previews),
	}, nil
}

// Confirm executes a CSV or VCF import using the per-row actions in req, then
// consumes the session. Consumed sessions are NOT simply dropped: the result is
// kept as a short-lived tombstone so a client that lost the response can retry
// the same session_id and get the same result back (idempotent replay, T57)
// rather than 404ing and re-uploading. Photo processing is handled by ConfirmVCF.
func (m *ImportSessionManager) Confirm(db *gorm.DB, userID uint, req models.ImportConfirmRequest, log *zerolog.Logger) (*models.ImportResult, *apperrors.AppError) {
	sessionData, sessErr := m.get(req.SessionID, userID)
	if sessErr != nil {
		// The session may already have been consumed by an earlier successful
		// confirm whose response the client lost. Replay instead of failing.
		if res, ok := m.replayConfirmed(req.SessionID, userID); ok {
			log.Info().Str("session_id", req.SessionID).Msg("Import confirm replayed from a consumed session")
			return &res, nil
		}
		return nil, sessErr
	}

	// Serialize concurrent confirms of this session: the second one waits,
	// then sees confirmed set and replays instead of applying again.
	sessionData.confirmMu.Lock()
	defer sessionData.confirmMu.Unlock()
	if sessionData.confirmed != nil {
		return sessionData.confirmed, nil
	}

	// Only CSV (and, by symmetry with the web flow, VCF) sessions belong on
	// this endpoint. A records session has nil csvContacts, so reading one
	// here would panic; it must go through ConfirmVCF like every VCF-like
	// session. Mirrors ConfirmVCF's importType guard.
	if sessionData.importType != "csv" && sessionData.importType != "vcf" {
		return nil, apperrors.ErrInvalidInput("session", "This endpoint is only for CSV or VCF imports").WithReason(apperrors.ReasonImportEndpointCSVVCFOnly, nil)
	}

	sessionData.dataMu.RLock()
	previewCached := sessionData.session.PreviewCached
	previews := append([]models.ImportRowPreview(nil), sessionData.session.PreviewRows...)
	csvContacts := append([]models.Contact(nil), sessionData.csvContacts...)
	vcfContacts := append([]VCFContactData(nil), sessionData.vcfContacts...)
	sessionData.dataMu.RUnlock()

	if !previewCached {
		return nil, apperrors.ErrInvalidInput("session", "Please generate a preview first").WithReason(apperrors.ReasonImportPreviewRequired, nil)
	}

	// Issue #2000: validate the fixed circle/tag ids before anything is
	// written; a bad id leaves the session unconsumed.
	fixed, fixedErr := ResolveImportFixedAssignment(db, userID, req.AssignCircleIDs, req.AssignTagIDs)
	if fixedErr != nil {
		return nil, fixedErr
	}

	// Issue #498: refuse now with a 507 if the disk plainly cannot hold this
	// import, rather than filling it and failing mid-transaction. The session
	// is left unconsumed, so a retry after space is freed applies cleanly.
	if spaceErr := preflightImportDiskSpace(db, len(previews)); spaceErr != nil {
		return nil, spaceErr
	}

	// Issue #2720: a bad date edit is a 400 before anything is written.
	if dateErr := validateImportRowDateEdits(req.RowEdits); dateErr != nil {
		return nil, dateErr
	}

	actionMap := buildActionMap(req.Actions)
	editMap := importRowEditMap(req.RowEdits)
	result := models.ImportResult{Errors: []string{}, Issues: []models.ImportRowIssue{}}
	isVCFImport := sessionData.importType == "vcf"

	txErr := db.Transaction(func(tx *gorm.DB) error {
		// Issue #434 failure-injection seam: an armed fault here fails the
		// entire confirm, so the transaction rolls back and no partial import
		// can survive. Unarmed, faults.Hook returns nil immediately.
		if err := faults.Hook(faultImportConfirm); err != nil {
			return err
		}

		for _, preview := range previews {
			action := actionMap[preview.RowIndex]
			if action == "" {
				action = "skip"
			}

			result.TotalProcessed++

			// Issue #2186: a row that failed validation is imported only with
			// a valid edit; otherwise it is skipped and reported.
			var edited *models.Contact
			if action != "skip" && len(preview.ValidationErrors) > 0 {
				var base models.Contact
				if isVCFImport {
					base = *vcfContacts[preview.RowIndex].Contact
				} else {
					base = csvContacts[preview.RowIndex]
				}
				fixed, reason := resolveErrorRow(preview, base, editMap, isVCFImport)
				if reason != "" {
					result.Skipped++
					result.Issues = append(result.Issues, importIssueFor(preview, importIssueSkipped, reason))
					continue
				}
				edited = &fixed
				action = "add"
			} else if action != "skip" {
				// Issue #2720: a birthday/anniversary repair applies to any row
				// the user imports, not only to rows that failed validation.
				if e, ok := editMap[preview.RowIndex]; ok && (e.Birthday != nil || e.Anniversary != nil) {
					var base models.Contact
					if isVCFImport {
						base = *vcfContacts[preview.RowIndex].Contact
					} else {
						base = csvContacts[preview.RowIndex]
					}
					withDates := applyImportDateEdit(base, e, isVCFImport)
					edited = &withDates
				}
			}

			switch action {
			case "skip":
				result.Skipped++
				result.Issues = append(result.Issues, importIssueFor(preview, importIssueSkipped, importSkipReason(preview)))

			case "add":
				var contact models.Contact
				switch {
				case edited != nil:
					contact = *edited
				case isVCFImport:
					contact = *vcfContacts[preview.RowIndex].Contact
				default:
					contact = csvContacts[preview.RowIndex]
				}
				contact.UserID = userID

				if err := tx.Create(&contact).Error; err != nil {
					reportRowFailure(log, &result, preview, "create contact", err)
					result.Skipped++
				} else {
					// Turn the staged circle/tag names into real Circle/Tag +
					// membership rows (T3). Without this the values sit in the
					// flat Contact.Circles column that no UI surface reads any
					// more, so imported groupings were invisible in the app.
					if err := MaterializeImportedGroupings(tx, userID, &contact); err != nil {
						reportRowFailure(log, &result, preview, "apply circles/tags", err)
					}
					if err := ApplyImportFixedAssignment(tx, userID, &contact, fixed); err != nil {
						reportRowFailure(log, &result, preview, "apply fixed circles/tags", err)
					}
					result.Created++
					reportImportWarnings(&result, preview, editMap)
					if isVCFImport {
						vcfContacts[preview.RowIndex].Contact.ID = contact.ID
					}
				}

			case "update":
				if preview.DuplicateMatch == nil {
					result.Errors = append(result.Errors, fmt.Sprintf("Row %d: Cannot update - no existing contact found", preview.RowIndex+1))
					result.Issues = append(result.Issues, importIssueFor(preview, importIssueFailed, "Cannot update - no existing contact found"))
					result.Skipped++
					continue
				}

				var existing models.Contact
				if err := tx.First(&existing, preview.DuplicateMatch.ExistingContactID).Error; err != nil {
					reportRowFailure(log, &result, preview, "fetch existing contact", err)
					result.Skipped++
					continue
				}

				importType := "CSV"
				var incoming *models.Contact
				if isVCFImport {
					importType = "VCF"
					incoming = vcfContacts[preview.RowIndex].Contact
				} else {
					csvContact := csvContacts[preview.RowIndex]
					incoming = &csvContact
				}
				if edited != nil {
					incoming = edited
				}

				if err := CreateMergeNote(tx, userID, existing.ID, &existing, incoming, importType); err != nil {
					log.Warn().Err(err).Uint("contact_id", existing.ID).Msg("Failed to create merge note")
				}

				MergeImportedContact(&existing, incoming)

				if err := tx.Save(&existing).Error; err != nil {
					reportRowFailure(log, &result, preview, "update contact", err)
					result.Skipped++
				} else {
					if err := MaterializeImportedGroupings(tx, userID, &existing); err != nil {
						reportRowFailure(log, &result, preview, "apply circles/tags", err)
					}
					if err := ApplyImportFixedAssignment(tx, userID, &existing, fixed); err != nil {
						reportRowFailure(log, &result, preview, "apply fixed circles/tags", err)
					}
					result.Updated++
					reportImportWarnings(&result, preview, editMap)
					if isVCFImport {
						vcfContacts[preview.RowIndex].Contact.ID = existing.ID
					}
				}
			}
		}

		return nil
	})

	if txErr != nil {
		return nil, apperrors.ErrDatabase("Import failed").WithError(txErr)
	}

	sessionData.confirmed = &result
	m.rememberConfirmed(req.SessionID, userID, result)
	m.Delete(req.SessionID)
	m.persistImportRun(db, userID, sessionData, result)

	log.Info().
		Str("session_id", req.SessionID).
		Str("import_type", sessionData.importType).
		Int("created", result.Created).
		Int("updated", result.Updated).
		Int("skipped", result.Skipped).
		Int("errors", len(result.Errors)).
		Msg("Import completed")

	return &result, nil
}

// photoTask queues photo processing for a contact, deferred until after the import
// transaction commits since it involves file I/O and network requests.
type photoTask struct {
	contactID      uint
	photoData      []byte
	photoMediaType string
	photoURL       string // URL to fetch photo from (if not embedded)
}

// ConfirmVCF executes a VCF/JSContact/records import with photo processing,
// then consumes the session — keeping a tombstone so a retried confirm of the
// same session_id replays the original result instead of double-importing
// (T57 idempotency; see Confirm's doc comment).
func (m *ImportSessionManager) ConfirmVCF(ctx context.Context, db *gorm.DB, userID uint, req models.ImportConfirmRequest, cfg *config.Config, log *zerolog.Logger) (*models.ImportResult, *apperrors.AppError) {
	sessionData, sessErr := m.get(req.SessionID, userID)
	if sessErr != nil {
		if res, ok := m.replayConfirmed(req.SessionID, userID); ok {
			log.Info().Str("session_id", req.SessionID).Msg("Import confirm replayed from a consumed session")
			return &res, nil
		}
		return nil, sessErr
	}

	sessionData.confirmMu.Lock()
	defer sessionData.confirmMu.Unlock()
	if sessionData.confirmed != nil {
		return sessionData.confirmed, nil
	}

	if sessionData.importType != "vcf" && sessionData.importType != "records" {
		return nil, apperrors.ErrInvalidInput("session", "This endpoint is only for VCF or records imports").WithReason(apperrors.ReasonImportEndpointVCFRecordsOnly, nil)
	}

	// The import-type label used in the per-contact merge note ("VCF Import
	// updated this contact." vs the device-contacts "records" path).
	importTypeLabel := "VCF"
	if sessionData.importType == "records" {
		importTypeLabel = "Device"
	}

	sessionData.dataMu.RLock()
	previewCached := sessionData.session.PreviewCached
	previews := append([]models.ImportRowPreview(nil), sessionData.session.PreviewRows...)
	vcfContacts := append([]VCFContactData(nil), sessionData.vcfContacts...)
	sessionData.dataMu.RUnlock()

	if !previewCached {
		return nil, apperrors.ErrInvalidInput("session", "Please generate a preview first").WithReason(apperrors.ReasonImportPreviewRequired, nil)
	}

	// Issue #2000: validate the fixed circle/tag ids before anything is
	// written; a bad id leaves the session unconsumed.
	fixed, fixedErr := ResolveImportFixedAssignment(db, userID, req.AssignCircleIDs, req.AssignTagIDs)
	if fixedErr != nil {
		return nil, fixedErr
	}

	// Issue #498: disk preflight before the transaction (see Confirm).
	if spaceErr := preflightImportDiskSpace(db, len(previews)); spaceErr != nil {
		return nil, spaceErr
	}

	if dateErr := validateImportRowDateEdits(req.RowEdits); dateErr != nil {
		return nil, dateErr
	}

	actionMap := buildActionMap(req.Actions)
	editMap := importRowEditMap(req.RowEdits)
	result := models.ImportResult{Errors: []string{}, Issues: []models.ImportRowIssue{}}
	var photoTasks []photoTask

	txErr := db.Transaction(func(tx *gorm.DB) error {
		// Issue #434 failure-injection seam: same contract as Confirm's — an
		// armed fault fails the whole confirm closed, contact rows roll back,
		// the session stays consumable for a retry.
		if err := faults.Hook(faultImportConfirm); err != nil {
			return err
		}

		// Issue #514: resolve the wizard's custom-field promotion decisions
		// (and auto-match projected definitions) once, inside the transaction
		// so any created FieldDefinitions roll back with the import. An
		// invalid decision (e.g. "map" to a definition the user doesn't own)
		// fails the whole confirm closed with a 400 rather than half-applying.
		fieldPlan, planErr := buildImportFieldPlan(tx, userID, req.FieldMappings)
		if planErr != nil {
			return planErr
		}

		for _, preview := range previews {
			action := actionMap[preview.RowIndex]
			if action == "" {
				action = "skip"
			}

			result.TotalProcessed++
			vcfData := vcfContacts[preview.RowIndex]

			// Issue #2186: see Confirm — error rows need a valid edit.
			var edited *models.Contact
			if action != "skip" && len(preview.ValidationErrors) > 0 {
				fixed, reason := resolveErrorRow(preview, *vcfData.Contact, editMap, true)
				if reason != "" {
					result.Skipped++
					result.Issues = append(result.Issues, importIssueFor(preview, importIssueSkipped, reason))
					continue
				}
				edited = &fixed
				action = "add"
			} else if e, ok := editMap[preview.RowIndex]; ok && action != "skip" && (e.Birthday != nil || e.Anniversary != nil) {
				// Issue #2720: see Confirm.
				withDates := applyImportDateEdit(*vcfData.Contact, e, true)
				edited = &withDates
			}

			switch action {
			case "skip":
				result.Skipped++
				result.Issues = append(result.Issues, importIssueFor(preview, importIssueSkipped, importSkipReason(preview)))

			case "add":
				contact := *vcfData.Contact
				if edited != nil {
					contact = *edited
				}
				contact.UserID = userID

				// Issue #514: promote the X-* passthrough properties this
				// contact carries into FieldValues, and strip the promoted
				// entries from the contact's own passthrough so the value is
				// not double-emitted on export.
				promoted, notes := promoteImportedCustomFields(tx, userID, &contact, contact.Passthrough.VCard, fieldPlan)
				stripPromotedProps(&contact, promoted)
				logImportedFieldPromotionNotes(log, notes)

				if err := tx.Create(&contact).Error; err != nil {
					reportRowFailure(log, &result, preview, "create contact", err)
					result.Skipped++
				} else {
					// T3: materialize circles/tags into real entities. Also
					// covers P1 contact sharing, which accepts a share through
					// this exact method.
					if err := MaterializeImportedGroupings(tx, userID, &contact); err != nil {
						reportRowFailure(log, &result, preview, "apply circles/tags", err)
					}
					if err := ApplyImportFixedAssignment(tx, userID, &contact, fixed); err != nil {
						reportRowFailure(log, &result, preview, "apply fixed circles/tags", err)
					}
					result.Created++
					reportImportWarnings(&result, preview, editMap)
					// Queue photo processing (either embedded data or URL)
					if len(vcfData.PhotoData) > 0 || vcfData.PhotoURL != "" {
						photoTasks = append(photoTasks, photoTask{
							contactID:      contact.ID,
							photoData:      vcfData.PhotoData,
							photoMediaType: vcfData.PhotoMediaType,
							photoURL:       vcfData.PhotoURL,
						})
					}
				}

			case "update":
				if preview.DuplicateMatch == nil {
					result.Errors = append(result.Errors, fmt.Sprintf("Row %d: Cannot update - no existing contact found", preview.RowIndex+1))
					result.Issues = append(result.Issues, importIssueFor(preview, importIssueFailed, "Cannot update - no existing contact found"))
					result.Skipped++
					continue
				}

				var existing models.Contact
				if err := tx.First(&existing, preview.DuplicateMatch.ExistingContactID).Error; err != nil {
					reportRowFailure(log, &result, preview, "fetch existing contact", err)
					result.Skipped++
					continue
				}

				incoming := vcfData.Contact
				if edited != nil {
					incoming = edited
				}
				if err := CreateMergeNote(tx, userID, existing.ID, &existing, incoming, importTypeLabel, fieldPlan); err != nil {
					log.Warn().Err(err).Uint("contact_id", existing.ID).Msg("Failed to create merge note")
				}

				notCarried := MergeImportedContact(&existing, incoming)

				// Issue #514: promote the incoming row's X-* passthrough
				// properties into FieldValues on the matched existing contact.
				// The merge above copied them into existing.Passthrough, which
				// exports ignore sensitivity for, so a promoted one is stripped
				// (#4409). That also drops an older copy, which would shadow
				// the new value on read.
				promoted, notes := promoteImportedCustomFields(tx, userID, &existing, vcfData.Contact.Passthrough.VCard, fieldPlan)
				stripPromotedProps(&existing, promoted)
				notCarried = withoutPromotedProps(notCarried, promoted)
				logImportedFieldPromotionNotes(log, notes)

				if err := tx.Save(&existing).Error; err != nil {
					reportRowFailure(log, &result, preview, "update contact", err)
					result.Skipped++
				} else {
					if err := MaterializeImportedGroupings(tx, userID, &existing); err != nil {
						reportRowFailure(log, &result, preview, "apply circles/tags", err)
					}
					if err := ApplyImportFixedAssignment(tx, userID, &existing, fixed); err != nil {
						reportRowFailure(log, &result, preview, "apply fixed circles/tags", err)
					}
					result.Updated++
					reportNotCarriedWarnings(&result, preview, notCarried)
					reportImportWarnings(&result, preview, editMap)
					// Queue photo processing only if contact doesn't already have a photo
					if existing.Photo == "" && (len(vcfData.PhotoData) > 0 || vcfData.PhotoURL != "") {
						photoTasks = append(photoTasks, photoTask{
							contactID:      existing.ID,
							photoData:      vcfData.PhotoData,
							photoMediaType: vcfData.PhotoMediaType,
							photoURL:       vcfData.PhotoURL,
						})
					}
				}
			}
		}

		return nil
	})

	if txErr != nil {
		var unknownField *importFieldMappingUnknownFieldError
		if errors.As(txErr, &unknownField) {
			return nil, apperrors.ErrInvalidInput("field_mappings", "choose an existing field, or pick another action").WithReason(apperrors.ReasonImportFieldMappingUnknownField, map[string]any{"property": unknownField.property})
		}
		if errors.Is(txErr, errImportFieldMappingTargetInvalid) {
			return nil, apperrors.ErrInvalidInput("field_mappings", "the field does not apply to contacts").WithReason(apperrors.ReasonImportFieldMappingTargetInvalid, nil)
		}
		if errors.Is(txErr, errInvalidImportFieldMapping) {
			return nil, apperrors.ErrInvalidInput("field_mappings", strings.TrimPrefix(txErr.Error(), errInvalidImportFieldMapping.Error()+": ")).WithReason(apperrors.ReasonImportFieldMappingsInvalid, map[string]any{"reason": strings.TrimPrefix(txErr.Error(), errInvalidImportFieldMapping.Error()+": ")})
		}
		return nil, apperrors.ErrDatabase("Import failed").WithError(txErr)
	}

	// Process photos outside the transaction (file I/O and network requests).
	for _, task := range photoTasks {
		var photoData []byte
		var mediaType string

		if len(task.photoData) > 0 {
			// Use embedded photo data
			photoData = task.photoData
			mediaType = task.photoMediaType
		} else if task.photoURL != "" {
			// Fetch photo from URL
			var err error
			photoData, mediaType, err = photostore.FetchPhotoFromURL(ctx, task.photoURL)
			if err != nil {
				log.Warn().Err(err).Uint("contact_id", task.contactID).Str("photo_url", task.photoURL).Msg("Failed to fetch photo from URL")
				continue
			}
		}

		if len(photoData) == 0 {
			continue
		}

		photoPath, thumbnailData, err := photostore.SaveContactPhoto(photoData, mediaType, cfg.ProfilePhotoDir)
		if err != nil {
			log.Warn().Err(err).Uint("contact_id", task.contactID).Msg("Failed to save imported photo")
			continue
		}

		// Load the row first, then update through the loaded struct rather
		// than a bare Model(&models.Contact{}).Where(...).Updates(map) bulk
		// call. Contact.AfterSave (models/contact.go) recomputes ETag via
		// tx.Model(c).UpdateColumn using the receiver's own ID/UpdatedAt; a
		// bulk update's zero-value receiver has ID 0, so AfterSave's own
		// sub-update has no WHERE clause and GORM rejects it
		// (ErrMissingWhereClause) — and since GORM wraps this single
		// Updates call (plus its hooks) in an implicit transaction, that
		// hook failure rolls back the photo/thumbnail write too, silently
		// discarding it. Same fix shape as contact_sync_service.go's
		// reconcileContactSync and controllers/contact_controller.go's
		// ArchiveContact.
		var contact models.Contact
		if err := db.First(&contact, task.contactID).Error; err != nil {
			log.Warn().Err(err).Uint("contact_id", task.contactID).Msg("Failed to load contact for photo update")
			removeOrphanedPhoto(cfg.ProfilePhotoDir, photoPath)
			continue
		}
		if err := db.Model(&contact).Updates(map[string]interface{}{
			"photo":           photoPath,
			"photo_thumbnail": thumbnailData,
		}).Error; err != nil {
			log.Warn().Err(err).Uint("contact_id", task.contactID).Msg("Failed to update contact with photo")
			removeOrphanedPhoto(cfg.ProfilePhotoDir, photoPath)
		}
	}

	sessionData.confirmed = &result
	m.rememberConfirmed(req.SessionID, userID, result)
	m.Delete(req.SessionID)
	m.persistImportRun(db, userID, sessionData, result)

	log.Info().
		Str("session_id", req.SessionID).
		Str("import_type", sessionData.importType).
		Int("created", result.Created).
		Int("updated", result.Updated).
		Int("skipped", result.Skipped).
		Int("photos_processed", len(photoTasks)).
		Int("errors", len(result.Errors)).
		Msg("VCF/records import completed")

	return &result, nil
}

// buildActionMap indexes per-row import actions by row index.
func buildActionMap(actions []models.RowImportAction) map[int]string {
	actionMap := make(map[int]string, len(actions))
	for _, action := range actions {
		actionMap[action.RowIndex] = action.Action
	}
	return actionMap
}

// logImportedFieldPromotionNotes surfaces the issue #514 promotion warnings
// (a value that failed validation against the chosen definition) at warn
// level. They are deliberately NOT pushed into result.Errors: that array
// means "row skipped", and a skipped custom-field value must not look like a
// skipped contact.
func logImportedFieldPromotionNotes(log *zerolog.Logger, notes []string) {
	for _, n := range notes {
		log.Warn().Msgf("Import custom-field promotion: %s", n)
	}
}

// Cancel discards the caller's own CSV/VCF/JSContact/records session without
// importing anything (issue #2664). Idempotent: it reports whether a live
// session was removed, and an unknown, expired, already-confirmed or foreign
// session is simply "nothing to do" (false), never an error, so a client can
// call it on every dialog close without caring about the session's state and
// cannot probe another user's session ids. A confirmed session's replay
// tombstone is deliberately left alone.
func (m *ImportSessionManager) Cancel(userID uint, sessionID string) bool {
	m.mu.Lock()
	defer m.mu.Unlock()
	sd, ok := m.sessions[sessionID]
	if !ok || sd.session.UserID != userID {
		return false
	}
	delete(m.sessions, sessionID)
	return true
}

// MakeRoomForSession frees capacity for one new session for userID (issue
// #2664): the user's expired sessions are dropped, then, if they still hold
// MaxImportSessionsPerUser or more, the OLDEST are evicted until one slot is
// free. The per-user memory bound of issue #415 is kept (a user never holds
// more than the cap), but abandoned sessions -- a closed dialog, a rejected
// file -- no longer lock the user out until they expire. A session whose
// confirm is running is never evicted. Returns how many live sessions were
// evicted. Upload handlers call this immediately before creating a session.
func (m *ImportSessionManager) MakeRoomForSession(userID uint) int {
	m.mu.Lock()
	defer m.mu.Unlock()

	now := Now()
	var live []*importSessionData
	for id, sd := range m.sessions {
		if sd.session.UserID != userID {
			continue
		}
		if now.After(sd.session.ExpiresAt) {
			delete(m.sessions, id)
			continue
		}
		live = append(live, sd)
	}
	sort.Slice(live, func(i, j int) bool {
		if !live[i].session.CreatedAt.Equal(live[j].session.CreatedAt) {
			return live[i].session.CreatedAt.Before(live[j].session.CreatedAt)
		}
		return live[i].session.ID < live[j].session.ID
	})

	evicted := 0
	remaining := len(live)
	for _, sd := range live {
		if remaining < MaxImportSessionsPerUser {
			break
		}
		if !sd.confirmMu.TryLock() {
			continue // a confirm is committing this session right now
		}
		sd.confirmMu.Unlock()
		delete(m.sessions, sd.session.ID)
		remaining--
		evicted++
	}
	return evicted
}
