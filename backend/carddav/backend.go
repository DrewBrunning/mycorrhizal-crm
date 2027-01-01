package carddav

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"mycorrhizal/config"
	"mycorrhizal/contactmodel"
	apperrors "mycorrhizal/errors"
	"mycorrhizal/internal/clock"
	"mycorrhizal/logger"
	"mycorrhizal/models"
	"mycorrhizal/services"
	"mycorrhizal/vcard3"
	"mycorrhizal/vcard4"
	"net/http"
	"os"
	"path"
	"reflect"
	"strconv"
	"strings"
	"time"

	"github.com/emersion/go-vcard"
	"github.com/emersion/go-webdav"
	"github.com/emersion/go-webdav/carddav"
	"github.com/google/uuid"
	"gorm.io/gorm"
)

// contextKey is a custom type for context keys to avoid collisions
type contextKey string

const (
	userIDKey    contextKey = "userID"
	usernameKey  contextKey = "username"
	dbKey        contextKey = "db"
	photoDir     contextKey = "photoDir"
	acceptHeader contextKey = "acceptHeader"
	clockKey     contextKey = "clock"
)

// DefaultVCardVersion is the vCard version served by GetAddressObject/
// ListAddressObjects (and advertised as the export default) when a request
// doesn't otherwise indicate it needs 3.0 — see requestedVCardVersion.
//
// Per docs/adrs/0001-neutral-hub-and-spoke-contact-model.md content-
// negotiation step, "emit 4.0 by default, 3.0 for clients that require it".
// Kept as a package-level var read from CARDDAV_DEFAULT_VCARD_VERSION
// (rather than a new config.Config field) since backend/config is outside
// this WP's file scope (backend/photostore, backend/models,
// backend/controllers, backend/services, backend/carddav only) — the same
// self-contained env-var pattern as models.DefaultPhotoDir. This gives an
// operator a way to pin the whole deployment back to 3.0 (e.g. if a
// particular fleet of legacy CardDAV clients needs it) without a code change.
var DefaultVCardVersion = envOrDefault("CARDDAV_DEFAULT_VCARD_VERSION", "4.0")

func envOrDefault(key, def string) string {
	if v := os.Getenv(key); v != "" {
		return v
	}
	return def
}

// Backend implements the carddav.Backend interface
type Backend struct {
	db       *gorm.DB
	photoDir string
	// cfg is the server config webhook delivery needs (SSRF policy, timeouts);
	// set by Handler.SetConfig. The zero value is the safe default.
	cfg config.Config
}

// NewBackend creates a new CardDAV backend
func NewBackend(db *gorm.DB, photoDir string) *Backend {
	return &Backend{
		db:       db,
		photoDir: photoDir,
	}
}

// ContextWithUser adds user info to context for the backend. acceptHeaderValue
// is the incoming request's raw Accept header, used for vCard version
// negotiation (see requestedVCardVersion) — go-webdav's own Backend
// interface does not surface a requested content-type/version for
// GetAddressObject/ListAddressObjects (confirmed by reading go-webdav
// v0.7.0's server.go: decodeAddressDataReq parses but discards the RFC 6352
// <C:address-data content-type version> attributes from REPORT requests),
// so the plain HTTP Accept header on the underlying request is the only
// per-request negotiation signal available at this layer; the caller
// (Handler.GinHandler) is the only place with access to the raw
// *http.Request to read it from.
func ContextWithUser(ctx context.Context, userID uint, username string, db *gorm.DB, photoDirPath string, acceptHeaderValue string) context.Context {
	ctx = context.WithValue(ctx, userIDKey, userID)
	ctx = context.WithValue(ctx, usernameKey, username)
	ctx = context.WithValue(ctx, dbKey, db)
	ctx = context.WithValue(ctx, photoDir, photoDirPath)
	ctx = context.WithValue(ctx, acceptHeader, acceptHeaderValue)
	return ctx
}

// errUnauthenticated is the WebDAV error returned when a request reaches the
// backend without an authenticated principal in context. It carries an explicit
// 401 so the DAV layer's internal.ServeError renders it as such — a bare
// fmt.Errorf falls through to a 500 with the message as a plaintext body, which
// leaks an internal string and misreports an auth problem as a server fault
// (issue #874).
func errUnauthenticated() error {
	return webdav.NewHTTPError(http.StatusUnauthorized, fmt.Errorf("user not authenticated"))
}

func (b *Backend) getUserID(ctx context.Context) (uint, error) {
	userID, ok := ctx.Value(userIDKey).(uint)
	if !ok {
		return 0, errUnauthenticated()
	}
	return userID, nil
}

func (b *Backend) getUsername(ctx context.Context) string {
	username, _ := ctx.Value(usernameKey).(string)
	return username
}

func (b *Backend) getDB(ctx context.Context) *gorm.DB {
	if db, ok := ctx.Value(dbKey).(*gorm.DB); ok {
		return db
	}
	return b.db
}

func (b *Backend) getPhotoDir(ctx context.Context) string {
	if dir, ok := ctx.Value(photoDir).(string); ok {
		return dir
	}
	return b.photoDir
}

// addressBookPrefix returns the URL prefix shared by every address-book path
// belonging to the authenticated principal.
func (b *Backend) addressBookPrefix(ctx context.Context) (string, error) {
	username := b.getUsername(ctx)
	if username == "" {
		return "", errUnauthenticated()
	}
	return "/carddav/addressbooks/" + username, nil
}

// requireOwnContactPath validates that urlPath names a resource in the
// authenticated principal's own (single) contacts collection and returns the
// cleaned path. The principal segment is an authorization boundary: before
// issue #3280 the backend resolved the target purely from the authenticated
// user and ignored the path, so a PUT/DELETE naming another principal answered
// 201/204 while writing to the caller's own address book.
//
// A path naming a different principal, or any collection other than the
// caller's contacts collection, is reported as 404 — the same answer a missing
// card gets — so a probe cannot distinguish "someone else's collection" from
// "no such collection". The collection root itself is a valid scope for a PUT
// that mints its UID from the body; callers that need an object segment check
// the extracted UID themselves.
func (b *Backend) requireOwnContactPath(ctx context.Context, urlPath string) (string, error) {
	prefix, err := b.addressBookPrefix(ctx)
	if err != nil {
		return "", err
	}
	collection := prefix + "/contacts"
	cleaned := path.Clean(urlPath)
	if cleaned == collection {
		return cleaned, nil
	}
	if !strings.HasPrefix(cleaned, collection+"/") {
		return "", webdav.NewHTTPError(http.StatusNotFound, fmt.Errorf("address book not found"))
	}
	rest := strings.TrimPrefix(cleaned, collection+"/")
	if rest == "" || strings.Contains(rest, "/") {
		return "", webdav.NewHTTPError(http.StatusBadRequest, fmt.Errorf("invalid path"))
	}
	return cleaned, nil
}

// requireOwnContactCollection is requireOwnContactPath narrowed to the
// collection itself: listing and querying only make sense on the collection
// URL, not on a card below it.
func (b *Backend) requireOwnContactCollection(ctx context.Context, urlPath string) error {
	prefix, err := b.addressBookPrefix(ctx)
	if err != nil {
		return err
	}
	if path.Clean(urlPath) != prefix+"/contacts" {
		return webdav.NewHTTPError(http.StatusNotFound, fmt.Errorf("address book not found"))
	}
	return nil
}

// requestedVCardVersion picks the vCard version to serve for this request:
// an explicit version=3(.0) in the Accept header wins (e.g.
// "text/vcard;version=3.0", the form RFC 6352 §10.4.1 examples use for
// content negotiation on a plain GET); otherwise DefaultVCardVersion. See
// ContextWithUser's doc comment for why the Accept header (rather than a
// protocol-level content-type/version request) is the negotiation signal
// available here.
func requestedVCardVersion(ctx context.Context) string {
	accept, _ := ctx.Value(acceptHeader).(string)
	accept = strings.ToLower(accept)
	if strings.Contains(accept, "version=3") {
		return "3.0"
	}
	if strings.Contains(accept, "version=4") {
		return "4.0"
	}
	return DefaultVCardVersion
}

// exporterForVersion returns the adapter that serializes a contactmodel.Record
// into the given vCard version ("3.0"/"3" -> vcard3, everything else,
// including "4.0"/"4"/"" -> vcard4).
func exporterForVersion(version string) contactmodel.Exporter {
	if strings.HasPrefix(strings.TrimSpace(version), "3") {
		return vcard3.Adapter{}
	}
	return vcard4.Adapter{}
}

// importerFor and exporterFor are the call sites' indirection over
// importerForVCard/exporterForVersion. Production never reassigns them; tests
// swap in a failing adapter to reach the defensive error branches, which the
// real adapters cannot trigger from a card the encoder just produced.
var (
	importerFor = importerForVCard
	exporterFor = exporterForVersion
)

// importerForVCard sniffs the VERSION property already decoded onto card
// (go-webdav's Put handler parses the request body into a vcard.Card before
// calling Backend.PutAddressObject) and returns the matching adapter.
func importerForVCard(card vcard.Card) contactmodel.Importer {
	if strings.HasPrefix(strings.TrimSpace(card.Value(vcard.FieldVersion)), "3") {
		return vcard3.Adapter{}
	}
	return vcard4.Adapter{}
}

// CurrentUserPrincipal returns the current user's principal URL
func (b *Backend) CurrentUserPrincipal(ctx context.Context) (string, error) {
	username := b.getUsername(ctx)
	if username == "" {
		return "", errUnauthenticated()
	}
	return "/carddav/principals/" + username + "/", nil
}

// AddressBookHomeSetPath returns the path to the address book home set
func (b *Backend) AddressBookHomeSetPath(ctx context.Context) (string, error) {
	username := b.getUsername(ctx)
	if username == "" {
		return "", errUnauthenticated()
	}
	return "/carddav/addressbooks/" + username + "/", nil
}

// ListAddressBooks returns the list of address books for the current user
func (b *Backend) ListAddressBooks(ctx context.Context) ([]carddav.AddressBook, error) {
	username := b.getUsername(ctx)
	if username == "" {
		return nil, errUnauthenticated()
	}

	return []carddav.AddressBook{
		{
			Path:        "/carddav/addressbooks/" + username + "/contacts/",
			Name:        "Contacts",
			Description: "Mycorrhizal CRM Contacts",
			// Advertise both versions (: "advertise 4.0 (and/or 3.0)")
			// rather than 4.0-only: this is a capability announcement, not the
			// version actually served (that's requestedVCardVersion's job), so
			// advertising both keeps clients that specifically negotiate for
			// 3.0 informed that it's genuinely supported.
			SupportedAddressData: []carddav.AddressDataType{
				{ContentType: "text/vcard", Version: "3.0"},
				{ContentType: "text/vcard", Version: "4.0"},
			},
		},
	}, nil
}

// GetAddressBook returns a specific address book
func (b *Backend) GetAddressBook(ctx context.Context, urlPath string) (*carddav.AddressBook, error) {
	prefix, err := b.addressBookPrefix(ctx)
	if err != nil {
		return nil, err
	}

	// A path that isn't this authenticated principal's own collection — a
	// cross-user probe or an unknown collection — is a clean 404, not a 500.
	// The DAV layer only renders a proper status when the error is a
	// *webdav.HTTPError; a bare fmt.Errorf here surfaced as HTTP 500 with the
	// message leaked as a plaintext body (issue #874), inconsistent with the
	// 404 GetAddressObject already returns for a missing card and with the REST
	// layer's structured errors. Isolation is unaffected either way — every
	// path resolves to the authenticated principal — this is purely the
	// error-handling contract.
	if err := b.requireOwnContactCollection(ctx, urlPath); err != nil {
		return nil, err
	}

	expectedPath := prefix + "/contacts/"
	return &carddav.AddressBook{
		Path:        expectedPath,
		Name:        "Contacts",
		Description: "Mycorrhizal CRM Contacts",
		SupportedAddressData: []carddav.AddressDataType{
			{ContentType: "text/vcard", Version: "3.0"},
			{ContentType: "text/vcard", Version: "4.0"},
		},
	}, nil
}

// CreateAddressBook creates a new address book (not supported - single address book per user)
func (b *Backend) CreateAddressBook(ctx context.Context, addressBook *carddav.AddressBook) error {
	return webdav.NewHTTPError(http.StatusForbidden, fmt.Errorf("creating address books is not supported"))
}

// DeleteAddressBook deletes an address book (not supported)
func (b *Backend) DeleteAddressBook(ctx context.Context, urlPath string) error {
	return webdav.NewHTTPError(http.StatusForbidden, fmt.Errorf("deleting address books is not supported"))
}

// GetAddressObject returns a single address object (contact)
func (b *Backend) GetAddressObject(ctx context.Context, urlPath string, req *carddav.AddressDataRequest) (*carddav.AddressObject, error) {
	userID, err := b.getUserID(ctx)
	if err != nil {
		return nil, err
	}

	// Validate the path principal before any lookup: a path naming another
	// principal must not resolve to the caller's own same-UID card (issue
	// #3280).
	cleanedPath, err := b.requireOwnContactPath(ctx, urlPath)
	if err != nil {
		return nil, err
	}

	// Extract UID from path (e.g., /carddav/addressbooks/user/contacts/uid.vcf)
	uid := extractUIDFromPath(cleanedPath)
	if uid == "" {
		return nil, webdav.NewHTTPError(http.StatusBadRequest, fmt.Errorf("invalid path"))
	}

	db := b.getDB(ctx)
	var contact models.Contact

	// Every lookup is restricted to the caller's CardDAV sync scope (ADR 0041
	// decision 4), including the legacy numeric-id fallback, so an
	// out-of-scope resource is indistinguishable from a missing one (404).
	// Try to find by vcard_uid first, then by ID.
	err = services.ApplyCardDAVSyncScope(db.Where("user_id = ? AND vcard_uid = ?", userID, uid)).First(&contact).Error
	if errors.Is(err, gorm.ErrRecordNotFound) {
		// Try parsing as numeric ID for backwards compatibility. The whole
		// UID must be decimal: a vCard UID like "2-out-of-scope" has a
		// numeric prefix, and Sscanf would resolve it to contact id 2 and
		// serve the wrong card. Atoi rejects trailing text; SQLite ids are
		// int64, so it loses no valid id, and the non-negative check rejects a
		// sign/negative form before the id is bound.
		if id, parseErr := strconv.Atoi(uid); parseErr == nil && id >= 0 {
			err = services.ApplyCardDAVSyncScope(db.Where("user_id = ? AND id = ?", userID, id)).First(&contact).Error
		}
	}
	if err != nil {
		// TEST-09 interop find: a plain error became a 500, which real
		// clients (vdirsyncer's delete round-trip caught it) read as "server
		// broken" instead of the interop-correct "card is gone". 404 is what
		// DAVx5/Apple/Thunderbird expect for a missing card.
		return nil, webdav.NewHTTPError(http.StatusNotFound, fmt.Errorf("contact not found"))
	}

	return b.contactToAddressObject(ctx, &contact, nil), nil
}

// ListAddressObjects returns all address objects in an address book
func (b *Backend) ListAddressObjects(ctx context.Context, urlPath string, req *carddav.AddressDataRequest) ([]carddav.AddressObject, error) {
	userID, err := b.getUserID(ctx)
	if err != nil {
		return nil, err
	}

	// A REPORT/PROPFIND naming another principal (or an unknown collection)
	// is a 404, never a listing of the caller's own contacts under a foreign
	// path (issue #3280).
	if err := b.requireOwnContactCollection(ctx, urlPath); err != nil {
		return nil, err
	}

	db := b.getDB(ctx)
	var contacts []models.Contact
	// The scope is applied in the query, never by post-filtering, so
	// PROPFIND/REPORT listings never materialize an out-of-scope contact
	// (ADR 0041 decision 4).
	if err := services.ApplyCardDAVSyncScope(db.Where("user_id = ?", userID)).Find(&contacts).Error; err != nil {
		return nil, err
	}

	objects := make([]carddav.AddressObject, 0, len(contacts))
	records := models.RecordsForContactsForSync(contacts, b.getPhotoDir(ctx), db)
	// One registry query per address-book listing; Apply clones each record's
	// online-service slices before resolving handle-only rows (#3904).
	linkTypes := models.LoadLinkFieldTypesForExport(db, userID)
	for i := range records {
		models.ApplyLinkTypesToVCardRecord(records[i], linkTypes)
	}
	for i := range contacts {
		objects = append(objects, *b.contactToAddressObject(ctx, &contacts[i], records[i]))
	}

	return objects, nil
}

// QueryAddressObjects handles REPORT queries
func (b *Backend) QueryAddressObjects(ctx context.Context, urlPath string, query *carddav.AddressBookQuery) ([]carddav.AddressObject, error) {
	// A filter-less addressbook-query (no <card:filter> element, RFC 6352
	// §8.6) means "return the whole collection" — that is how real clients
	// (Thunderbird, Apple Contacts, DAVx5, vdirsyncer) enumerate an address
	// book. go-webdav's Match() treats an empty FilterAnyOf as "match
	// nothing", so routing a filter-less query through Filter returns an
	// empty multistatus and the client sees an empty address book — the
	// TEST-09 interop find (our own client's full-refetch fallback is a
	// filter-less query too, so our server used to answer our client with
	// "no contacts"). Only a real Filter (which needs to match a subset)
	// goes through the library.
	if query == nil || (query.FilterTest == "" && len(query.PropFilters) == 0) {
		return b.ListAddressObjects(ctx, urlPath, &carddav.AddressDataRequest{AllProp: true})
	}

	// Get all objects and filter using the library's Filter function
	objects, err := b.ListAddressObjects(ctx, urlPath, &query.DataRequest)
	if err != nil {
		return nil, err
	}

	return carddav.Filter(query, objects)
}

// PutAddressObject creates or updates an address object
func (b *Backend) PutAddressObject(ctx context.Context, urlPath string, card vcard.Card, opts *carddav.PutAddressObjectOptions) (*carddav.AddressObject, error) {
	userID, err := b.getUserID(ctx)
	if err != nil {
		return nil, err
	}

	// A PUT whose URL names another principal must not write to the caller's
	// own address book (issue #3280): validate the path before the UID lookup.
	cleanedPath, err := b.requireOwnContactPath(ctx, urlPath)
	if err != nil {
		return nil, err
	}

	db := b.getDB(ctx)
	uid := extractUIDFromPath(cleanedPath)

	// Check for UID from card if not in path
	if uid == "" {
		uid = card.Value(vcard.FieldUID)
	}

	var contact models.Contact
	isNew := false

	// Try to find existing contact
	if uid != "" {
		err = db.Where("user_id = ? AND vcard_uid = ?", userID, uid).First(&contact).Error
		if errors.Is(err, gorm.ErrRecordNotFound) {
			isNew = true
		} else if err != nil {
			return nil, err
		}
	} else {
		isNew = true
	}

	// Scope is checked before If-Match so a 412 can never be used to probe an
	// out-of-scope resource (ADR 0041 decision 5). An existing contact outside
	// the scope is an explicit 403: a silent 404 on PUT would make the client
	// retry the create and produce a duplicate. The contact exists and is the
	// caller's own, so this reveals nothing about another account.
	if !isNew {
		inScope, scopeErr := services.ContactInCardDAVSyncScope(db, userID, contact)
		if scopeErr != nil {
			return nil, scopeErr
		}
		if !inScope {
			return nil, webdav.NewHTTPError(http.StatusForbidden,
				apperrors.ErrForbidden("Contact is outside this device's CardDAV sync scope").
					WithReason(apperrors.ReasonCircleSyncScopeOutOfScope, nil))
		}
	}

	// The handler answers 204 instead of go-webdav's fixed 201 for a replace
	// (issue #3438); tell it this PUT targets an existing, in-scope contact.
	if !isNew {
		markPutReplaced(ctx)
	}

	// RFC 7232 §3.1/§3.2 preconditions on existence (issue #3446). The lookup
	// above is live-only, so a trashed contact counts as absent here: an
	// If-Match write must not resurrect it as a fresh live row, and
	// If-None-Match: * (what DAVx5 and vdirsyncer send on create) must not
	// overwrite an existing card. Runs after the scope check so a 412 can never
	// probe an out-of-scope resource.
	if opts != nil {
		if !isNew && opts.IfNoneMatch.IsSet() && opts.IfNoneMatch.IsWildcard() {
			return nil, webdav.NewHTTPError(http.StatusPreconditionFailed, fmt.Errorf("resource already exists"))
		}
		if isNew && opts.IfMatch.IsSet() {
			return nil, webdav.NewHTTPError(http.StatusPreconditionFailed, fmt.Errorf("resource does not exist"))
		}
	}

	// Check ETag for conflict detection on updates (If-Match header)
	if !isNew && opts != nil && opts.IfMatch.IsSet() {
		matched, err := opts.IfMatch.MatchETag(contact.ETag)
		if err != nil || !matched {
			return nil, webdav.NewHTTPError(http.StatusPreconditionFailed, fmt.Errorf("ETag mismatch: resource has been modified"))
		}
	}

	// Echo detection (issue #3465): a client's normal sync loop is GET → PUT
	// the same card back. Re-applying that card is lossy for anything the wire
	// format cannot carry (vCard 4.0 has no free-text EMAIL/TEL label, for
	// one) and would bump revision/ETag on every sync, making every client
	// re-fetch forever. If the incoming card is exactly what this contact
	// would be served right now at the card's own version, it is a no-op:
	// return the current resource without writing. This check runs after the
	// If-Match guard, so a stale conditional write still gets its 412.
	if !isNew {
		version := "4.0"
		if strings.HasPrefix(strings.TrimSpace(card.Value(vcard.FieldVersion)), "3") {
			version = "3.0"
		}
		echoCtx := context.WithValue(ctx, acceptHeader, "text/vcard;version="+version)
		// Compare against the raw stored-card export (without vCard link-type
		// synthesis): if a handle-only row was served with a synthesized URL,
		// the client's echo of that URL is a real persistable change, not a
		// byte-identical no-op. Once stored, the raw export carries the URL and
		// later echoes match again.
		if expected := b.contactToAddressObjectWithLinkResolution(echoCtx, &contact, nil, false); reflect.DeepEqual(expected.Card, card) {
			return b.contactToAddressObject(echoCtx, &contact, nil), nil
		}
	}

	// A vCard 4.0 coordinate arrives as a standalone GEO property or an ADR
	// GEO parameter (see vcard_geo.go). Neither can survive the adapter import:
	// the adapter does not read a standalone GEO property, and go-vcard mangles
	// the parameter's comma/colon value. Pull the coordinates off the wire
	// before the re-encode, and re-apply them after Import.
	var coordsByAdr map[int]string
	var coordsByID map[string]string
	var coordsOrdered []string
	if isVCard4(card) {
		coordsByAdr, coordsByID, coordsOrdered = takeGeoCoordinates(card)
	}

	// Route the incoming vCard through the vcard4/vcard3 adapters instead of
	// the legacy carddav.VCardToContact mapper (docs/adrs/0001-neutral-hub-and-spoke-contact-model.md ). go-webdav's Put handler has
	// already decoded the request body into `card` (a vcard.Card) before
	// calling us, so we re-encode it back to bytes for the adapter's Import
	// (which does its own go-vcard parsing) — this keeps a single
	// vCard-interpretation path (the P0 adapters + correspondence table)
	// rather than also reading go-webdav's own parsed vcard.Card fields
	// directly,  own note on this exact pattern.
	var buf bytes.Buffer
	if err := vcard.NewEncoder(&buf).Encode(card); err != nil {
		return nil, webdav.NewHTTPError(http.StatusBadRequest, fmt.Errorf("carddav: failed to re-encode vCard: %w", err))
	}
	record, diags, err := importerFor(card).Import(buf.Bytes())
	if err != nil {
		return nil, webdav.NewHTTPError(http.StatusBadRequest, fmt.Errorf("carddav: failed to parse vCard: %w", err))
	}
	for _, d := range diags {
		logger.Debug().Str("severity", d.Severity).Str("concept", d.Concept).Msg("CardDAV PUT: " + logger.SanitizeLogField(d.Message))
	}
	applyGeoCoordinates(record, coordsByAdr, coordsByID, coordsOrdered)

	// Contact.VCardUID is immutable: UID-keyed graph rows reference it, so a
	// PUT whose card body changes the UID must not overwrite it and orphan that
	// data (issue #4088). RFC 6352 §6.3.2.1 defines no-uid-conflict for exactly
	// this case; a card with no UID is accepted and keeps the stored UID.
	if !isNew && record.Card.UID != "" && record.Card.UID != contact.VCardUID {
		return nil, carddav.NewPreconditionError(carddav.PreconditionNoUIDConflict)
	}

	// A WebDAV PUT replaces the whole resource, but contactToAddressObject
	// withholds above-normal addresses (RecordForContactForSync), so the
	// client never received them. Re-attach every such address the server
	// already holds before the full-overwrite apply, or this PUT would
	// silently delete it. Normal addresses are left entirely to the client.
	record.Card.Addresses = models.PreserveSensitiveAddresses(contact.Card.Addresses, record.Card.Addresses)

	// A client that strips element IDs (vCard 3.0, native address books) echoes
	// the projected primary-entity ORG/ADR back without its ent- ID; drop an
	// entry that is only that echo so an unchanged PUT is a no-op on the stored
	// Card (issue #2298). Entries carrying ent- IDs are dropped inside
	// ApplyRecordToContact. Runs on the stored contact, before the apply.
	if err := models.SuppressEntityProjectionEcho(b.getDB(ctx), &contact, record); err != nil {
		return nil, webdav.NewHTTPError(http.StatusInternalServerError, fmt.Errorf("carddav: failed to check entity projection: %w", err))
	}
	// Same for RELATED: the graph's projected edges are never stored passthrough
	// (GHSA-vc54-fx27-hrjw).
	if err := models.SuppressRelationshipProjectionEcho(b.getDB(ctx), &contact, record); err != nil {
		return nil, webdav.NewHTTPError(http.StatusInternalServerError, fmt.Errorf("carddav: failed to check relationship projection: %w", err))
	}
	// And for the projected hobby preferences and X- custom fields.
	if err := models.SuppressPreferenceAndFieldProjectionEcho(b.getDB(ctx), &contact, record); err != nil {
		return nil, webdav.NewHTTPError(http.StatusInternalServerError, fmt.Errorf("carddav: failed to check preference and field projection: %w", err))
	}
	if err := models.SuppressTagProjectionEcho(b.getDB(ctx), &contact, record); err != nil {
		return nil, webdav.NewHTTPError(http.StatusInternalServerError, fmt.Errorf("carddav: failed to check tag projection: %w", err))
	}

	// The same full-overwrite rule applies to personalInfo (issue #1738): an
	// above-normal hobby is withheld by RecordForContactForSync, so this PUT
	// cannot have seen it. Re-attach those entries (with their CRM metadata)
	// before the apply; normal entries stay entirely client-controlled.
	record.Card.PersonalInfo, record.Envelope.PersonalInfoMeta = models.MergePersonalInfoFromRemote(
		contact.Card.PersonalInfo, contact.CRM.PersonalInfoMeta, record.Card.PersonalInfo,
	)

	// A vCard also cannot carry the CRM-only fields (circles, how-we-met,
	// work/contact information, CRM.Kind, CRM.Periods), so their absence from
	// this full-overwrite PUT is not a delete (issue #2055). Re-attach the
	// stored values before the apply; ordinary client-editable fields stay
	// entirely client-controlled.
	models.PreserveLocalOnlyCRMFields(&contact, record)

	// ApplyRecordToContact populates the flat legacy fields (for every other
	// reader that isn't adapter-aware yet) and the neutral Card/CRM/
	// Passthrough columns, and — given a real photoDir — persists an
	// embedded or remote Card.Media{Kind:"photo"} entry to disk and mirrors
	// it onto Contact.Photo/PhotoThumbnail (photo-bridging
	// prerequisite), replacing the photoData/photoURL handling the legacy
	// mapper's return values used to require here.
	ambientBefore := contact.Ambient
	models.ApplyRecordToContact(&contact, record, b.getPhotoDir(ctx))
	contact.UserID = userID

	// Ensure VCardUID is set (RFC 6352 requires every contact to have a UID)
	if contact.VCardUID == "" {
		contact.VCardUID = uid
		if contact.VCardUID == "" {
			contact.VCardUID = card.Value(vcard.FieldUID)
		}
		if contact.VCardUID == "" {
			// Generate a new UUID if none provided
			contact.VCardUID = uuid.New().String()
		}
	}

	// The same write path as the REST create/update (issue #2255): the opt-in
	// contact quota (issue #2261), one transaction, then the
	// wedding-anniversary sync and the contact.created / contact.updated
	// webhook, both only after the commit.
	var saveErr error
	if isNew {
		// A phone-created contact joins the default circle in the same
		// transaction as the insert (ADR 0041 decision 5), so it cannot be
		// committed outside the scope and vanish on the next sync.
		saveErr = services.SaveContactWithCreateHook(ctx, db, b.cfg, userID, &contact, ambientBefore,
			func(tx *gorm.DB) error {
				return services.ApplyCardDAVSyncScopeOnCreate(tx, userID, contact)
			})
	} else {
		saveErr = services.SaveContact(ctx, db, b.cfg, userID, &contact, ambientBefore)
	}
	if saveErr != nil {
		// A quota or scope refusal is an AppError carrying the status the REST
		// create returns. go-webdav renders only its own HTTPError type with
		// the intended status (anything else becomes a 500), so translate it
		// at the protocol boundary rather than leaking an internal error.
		var appErr *apperrors.AppError
		if errors.As(saveErr, &appErr) {
			return nil, webdav.NewHTTPError(appErr.HTTPStatus, appErr)
		}
		return nil, saveErr
	}

	return b.contactToAddressObject(ctx, &contact, nil), nil
}

// DeleteAddressObject deletes an address object (soft delete)
func (b *Backend) DeleteAddressObject(ctx context.Context, urlPath string) error {
	userID, err := b.getUserID(ctx)
	if err != nil {
		return err
	}

	// A DELETE naming another principal must not resolve to the caller's own
	// same-UID card (issue #3280); reject the path before the lookup.
	cleanedPath, err := b.requireOwnContactPath(ctx, urlPath)
	if err != nil {
		return err
	}

	uid := extractUIDFromPath(cleanedPath)
	if uid == "" {
		return webdav.NewHTTPError(http.StatusBadRequest, fmt.Errorf("invalid path"))
	}

	db := b.getDB(ctx)

	// Find contact by vcard_uid or ID. An out-of-scope contact is a 404 for
	// DELETE just like a missing one: as far as this collection is concerned
	// the resource does not exist. That is also the answer a phone needs after
	// narrowing, when it deletes a stale local copy before syncing; a 403
	// would put the client in a retry loop (ADR 0041 decision 5).
	var contact models.Contact
	err = services.ApplyCardDAVSyncScope(db.Where("user_id = ? AND vcard_uid = ?", userID, uid)).First(&contact).Error
	if errors.Is(err, gorm.ErrRecordNotFound) {
		if id, parseErr := strconv.Atoi(uid); parseErr == nil && id >= 0 {
			err = services.ApplyCardDAVSyncScope(db.Where("user_id = ? AND id = ?", userID, id)).First(&contact).Error
		}
	}
	if err != nil {
		// 404 for a missing card, mirroring GetAddressObject (see its comment).
		return webdav.NewHTTPError(http.StatusNotFound, fmt.Errorf("contact not found"))
	}

	// The same service the REST delete uses (issue #2249): registry cascade,
	// ADR 0037 trash snapshot (so Trash can restore it), and the contact row's
	// soft delete in one transaction; the audit events come from the model
	// hooks inside it. Photo/attachment files stay on disk until purge.
	if err := services.DeleteContact(db, contact, userID, b.now(ctx)); err != nil {
		return err
	}
	services.TriggerWebhooksAsync(ctx, db, b.cfg, userID, "contact.deleted", map[string]any{"id": contact.ID})
	return nil
}

// now is the request's injected clock (installed by Handler.GinHandler) or the
// system clock when the backend is driven directly.
func (b *Backend) now(ctx context.Context) time.Time {
	if c, ok := ctx.Value(clockKey).(clock.Clock); ok {
		return c.Now()
	}
	return time.Now()
}

// contactToAddressObject converts a Contact to a CardDAV AddressObject.
//
// Per docs/adrs/0001-neutral-hub-and-spoke-contact-model.md, this builds the
// card via RecordForContactForSync + the vcard4/vcard3 adapters (chosen by
// requestedVCardVersion's content negotiation) instead of the legacy
// carddav.ContactToVCard mapper. The adapter's Export returns serialized
// vCard bytes; since carddav.AddressObject.Card is a parsed vcard.Card (the
// go-webdav library itself always does the final wire-encoding — see
// server.go's vcard.NewEncoder(w).Encode(ao.Card) — it never accepts raw
// bytes from the Backend), the bytes are decoded back into a vcard.Card here
// to satisfy that interface.
func (b *Backend) contactToAddressObject(ctx context.Context, contact *models.Contact, record *contactmodel.Record) *carddav.AddressObject {
	return b.contactToAddressObjectWithLinkResolution(ctx, contact, record, true)
}

// contactToAddressObjectWithLinkResolution is contactToAddressObject with the
// optional vCard link-type synthesis step. resolveLinks=false is used only by
// PutAddressObject's echo check, which must compare the client's card against
// the raw stored export so a synthesized link is written back once (#3904).
func (b *Backend) contactToAddressObjectWithLinkResolution(ctx context.Context, contact *models.Contact, record *contactmodel.Record, resolveLinks bool) *carddav.AddressObject {
	username := b.getUsername(ctx)

	if record == nil {
		// RecordForContactForSync (not RecordForContact): CardDAV is an outward
		// copy, so an above-normal address and its geo: coordinate must not be
		// served. PutAddressObject pairs this with PreserveSensitiveAddresses so
		// a later client PUT cannot delete what it was never shown. The listing
		// path passes a record built by RecordsForContactsForSync instead, the
		// same filtered view with the projections loaded once per address book.
		record = models.RecordForContactForSync(contact, b.getPhotoDir(ctx), b.db)
		if resolveLinks {
			userID := contact.UserID
			if userID == 0 {
				if id, err := b.getUserID(ctx); err == nil {
					userID = id
				}
			}
			linkTypes := models.LoadLinkFieldTypesForExport(b.db, userID)
			models.ApplyLinkTypesToVCardRecord(record, linkTypes)
		}
	}

	// Determine UID for path
	uid := contact.VCardUID
	if uid == "" {
		uid = fmt.Sprintf("%d", contact.ID)
	}

	version := requestedVCardVersion(ctx)
	data, diags, err := exporterFor(version).Export(record)

	card := make(vcard.Card)
	if err != nil {
		logger.Warn().Err(err).Str("vcard_uid", contact.VCardUID).Str("version", version).Msg("CardDAV: failed to export contact as vCard")
	} else {
		for _, d := range diags {
			logger.Debug().Str("severity", d.Severity).Str("concept", d.Concept).Msg("CardDAV export: " + logger.SanitizeLogField(d.Message))
		}
		decoded, decodeErr := vcard.NewDecoder(bytes.NewReader(data)).Decode()
		if decodeErr != nil {
			logger.Warn().Err(decodeErr).Str("vcard_uid", contact.VCardUID).Msg("CardDAV: failed to decode exported vCard")
		} else {
			card = decoded
			// CardDAV cannot carry the RFC 9554 ADR GEO parameter — go-webdav
			// re-encodes this card and go-vcard mangles a comma/colon-bearing
			// parameter value (issue #1434). Move any coordinate onto a
			// standalone GEO property, which go-webdav can encode. See
			// vcard_geo.go.
			adrGeoParamsToProperties(card)
		}
	}

	return &carddav.AddressObject{
		Path:    "/carddav/addressbooks/" + username + "/contacts/" + uid + ".vcf",
		ModTime: contact.UpdatedAt,
		ETag:    contact.ETag,
		Card:    card,
	}
}

// extractUIDFromPath extracts the UID from a CardDAV path
// e.g., /carddav/addressbooks/user/contacts/uid.vcf -> uid
func extractUIDFromPath(urlPath string) string {
	// Get the last path component
	base := path.Base(urlPath)

	// Remove .vcf extension if present
	base = strings.TrimSuffix(base, ".vcf")

	// Reserved path components that are not UIDs
	reserved := map[string]bool{
		"":             true,
		".":            true,
		"carddav":      true,
		"addressbooks": true,
		"principals":   true,
		"contacts":     true,
	}

	if reserved[base] {
		return ""
	}

	return base
}
