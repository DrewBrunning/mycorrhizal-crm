package routes

// TestBodyOwnershipMatrix is the third authorization surface for this API,
// beside routes/authorization_matrix_test.go (path-carried identifiers, six
// personas) and routes/authorization_matrix_credentials_test.go (the two
// non-JWT credential types). Issue #877.
//
// Those two matrices are thorough about identifiers carried in the URL. Neither
// reaches an identifier carried in the *request body*, by construction — from
// authorization_matrix_test.go's own header, "a non-GET item probe (empty
// body) must simply not 2xx". So a foreign contact UID inside a populated body
// (POST /contacts/bulk with someone else's vcard_uids[], POST
// /relationship-edges with a foreign target_id, POST /gifts with a foreign
// entity_id, …) is never exercised there.
//
// The credentialed pen test's fourth pass (issue #860) swept that surface by
// hand and found no IDOR — the strongest runtime evidence behind
// docs/security/asvs-l2.md's API1 row. It was a one-time manual result; nothing
// kept it true. This test makes it permanent.
//
// ── What it asserts ────────────────────────────────────────────────────────
//
// For every endpoint that accepts an entity UID in its request body, probing
// with three inputs and comparing the answers:
//
//	caller's own UID   → 2xx   (control — the request shape is valid)
//	another user's UID → 404   (403 would be an existence oracle; 2xx an IDOR)
//	nonexistent v4 UID → 404   (must be indistinguishable from the row above)
//
// "Indistinguishable" is checked as: identical HTTP status, identical error
// `code`, identical error `message`. The full body is deliberately NOT
// compared byte-for-byte — errors/middleware.go stamps a per-response
// `timestamp` and echoes the *supplied* UID back in `details`, neither of
// which is an existence leak. A 403-vs-404, a different code, a different
// message, or a 2xx is.
//
// Shape-specific coverage the issue calls out:
//
//   - Collection fields (vcard_uids[], member_vcard_uids[]) are probed
//     owned-then-foreign AND foreign-then-owned, and the outcome is checked
//     against the victim's rows in the database, not the response body — a
//     handler that partially applied then errored looks like a rejection on
//     the wire.
//   - Two-endpoint operations (relationship-edges' source/target,
//     duplicates/dismiss' uid_a/uid_b, contacts/merge's keep_id/merge_id) are
//     probed with the foreign UID in each position — asymmetric checking is
//     the common defect.
//   - Container-vs-member routes (POST /circles/:id/members, …) carry a
//     container :id AND a member UID; both a foreign member in your own
//     container and your own member in a foreign container are probed.
//
// ── The completeness guard is the point ───────────────────────────────────
//
// ownScanUUID4Fields parses package models with go/ast and returns every
// struct field whose `validate` tag contains "uuid4". buildBodyOwnershipTable
// declares one row per such field. The guard fails in both directions: a
// scanned field with no row is `missing` (someone added a uuid4 field and did
// not declare its route + expected outcome), a declared row with no scanned
// field is `stale`. A hand-listed set of endpoints would go stale the first
// time someone adds an entity — which is exactly how the gap in issue #860
// opened.
//
// Rows fall in two kinds. `kindRequestDTO` rows carry a live probe. `kindModel`
// rows are the persisted-model mirrors of a request DTO (the same validate tag
// is repeated on the GORM model as belt-and-braces) or server-generated rows
// whose UID never arrives in a body — they carry a written reason instead of a
// probe, so a genuinely new request DTO cannot hide among them: it fails the
// guard until a human classifies it.

import (
	"encoding/json"
	"fmt"
	"go/ast"
	"go/parser"
	"go/token"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"reflect"
	"sort"
	"strings"
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
	"gorm.io/gorm/logger"
)

// ownNonexistentUID is a well-formed v4 UUID that belongs to no row in any
// table. It must pass the `uuid4` struct-tag validator so the request reaches
// the handler's ownership check rather than 400-ing in middleware.
const ownNonexistentUID = "11111111-1111-4111-8111-111111111111"

// ── reflection surface ────────────────────────────────────────────────────

// ownScanUUID4Fields parses ../models/*.go (non-test) and returns
// "<Struct>.<Field>" → "file:line" for every struct field whose `validate`
// tag mentions uuid4.
func ownScanUUID4Fields(t *testing.T) map[string]string {
	t.Helper()
	const dir = "../models"
	entries, err := os.ReadDir(dir)
	require.NoError(t, err)

	out := map[string]string{}
	fset := token.NewFileSet()
	for _, e := range entries {
		if e.IsDir() || !strings.HasSuffix(e.Name(), ".go") || strings.HasSuffix(e.Name(), "_test.go") {
			continue
		}
		f, perr := parser.ParseFile(fset, filepath.Join(dir, e.Name()), nil, 0)
		require.NoErrorf(t, perr, "parsing %s", e.Name())

		ast.Inspect(f, func(n ast.Node) bool {
			ts, ok := n.(*ast.TypeSpec)
			if !ok {
				return true
			}
			st, ok := ts.Type.(*ast.StructType)
			if !ok {
				return true
			}
			for _, field := range st.Fields.List {
				if field.Tag == nil || len(field.Names) == 0 {
					continue
				}
				tag := reflect.StructTag(strings.Trim(field.Tag.Value, "`"))
				if !strings.Contains(tag.Get("validate"), "uuid4") {
					continue
				}
				for _, name := range field.Names {
					key := ts.Name.Name + "." + name.Name
					out[key] = fmt.Sprintf("%s:%d", e.Name(), fset.Position(field.Pos()).Line)
				}
			}
			return true
		})
	}
	require.NotEmpty(t, out, "AST scan found zero uuid4 fields — the scanner is broken")
	return out
}

// ownScanBodyIDFields parses the non-test structs in ../models and
// ../controllers and returns "<Struct>.<Field>" → "file:line" for every field
// whose JSON tag ends in _id/_ids and whose type is uint, []uint, string or
// []string, including pointers and named types. It catches the numeric
// cross-entity references and controller-local DTOs that the uuid4 scan above
// cannot see (issue #3480).
//
// Anonymous structs bound in a handler have no type name. They are keyed
// "<Handler>(anon).<Field>" so the failure still names the DTO and field; a
// collision with another anonymous struct in the same handler gets a line
// suffix.
func ownScanBodyIDFields(t *testing.T) map[string]string {
	t.Helper()
	out := map[string]string{}
	seenAt := map[string]string{} // key → location, for collision suffixes

	for _, dir := range []string{"../models", "../controllers"} {
		entries, err := os.ReadDir(dir)
		require.NoError(t, err)

		type parsedFile struct {
			name string
			file *ast.File
		}
		var files []parsedFile
		fset := token.NewFileSet()
		named := map[string]ast.Expr{}
		for _, e := range entries {
			if e.IsDir() || !strings.HasSuffix(e.Name(), ".go") || strings.HasSuffix(e.Name(), "_test.go") {
				continue
			}
			f, perr := parser.ParseFile(fset, filepath.Join(dir, e.Name()), nil, 0)
			require.NoErrorf(t, perr, "parsing %s/%s", dir, e.Name())
			files = append(files, parsedFile{e.Name(), f})
			ast.Inspect(f, func(n ast.Node) bool {
				if ts, ok := n.(*ast.TypeSpec); ok {
					named[ts.Name.Name] = ts.Type
				}
				return true
			})
		}

		add := func(key, where string) {
			if _, exists := seenAt[key]; exists {
				// Two anonymous structs in one handler share a synthetic name;
				// line-qualify the later one instead of silently overwriting.
				key = fmt.Sprintf("%s@%s", key, strings.TrimPrefix(where, dir+"/"))
			}
			seenAt[key] = where
			out[key] = where
		}

		for _, pf := range files {
			for _, decl := range pf.file.Decls {
				if fn, ok := decl.(*ast.FuncDecl); ok {
					local := map[*ast.StructType]bool{}
					ast.Inspect(fn.Body, func(n ast.Node) bool {
						ts, ok := n.(*ast.TypeSpec)
						if !ok {
							return true
						}
						if st, ok := ts.Type.(*ast.StructType); ok {
							local[st] = true
							ownScanStructFields(st, fn.Name.Name+"."+ts.Name.Name, dir, pf.name, fset, named, add)
						}
						return true
					})
					ast.Inspect(fn.Body, func(n ast.Node) bool {
						st, ok := n.(*ast.StructType)
						if !ok || local[st] {
							return true
						}
						ownScanStructFields(st, fn.Name.Name+"(anon)", dir, pf.name, fset, named, add)
						return true
					})
					continue
				}
				gd, ok := decl.(*ast.GenDecl)
				if !ok {
					continue
				}
				for _, spec := range gd.Specs {
					ts, ok := spec.(*ast.TypeSpec)
					if !ok {
						continue
					}
					if st, ok := ts.Type.(*ast.StructType); ok {
						ownScanStructFields(st, ts.Name.Name, dir, pf.name, fset, named, add)
					}
				}
			}
		}
	}

	require.NotEmpty(t, out, "AST scan found zero body _id/_ids fields — the scanner is broken")
	return out
}

// ownScanStructFields adds every _id/_ids field in st whose type (after
// unwrapping pointers/slices and resolving package-local named types) is
// uint or string.
func ownScanStructFields(st *ast.StructType, keyPrefix, dir, fileName string, fset *token.FileSet, named map[string]ast.Expr, add func(key, where string)) {
	for _, field := range st.Fields.List {
		if field.Tag == nil || len(field.Names) == 0 {
			continue
		}
		tag := reflect.StructTag(strings.Trim(field.Tag.Value, "`"))
		jsonName := strings.Split(tag.Get("json"), ",")[0]
		if jsonName == "" || jsonName == "-" {
			continue
		}
		if !strings.HasSuffix(jsonName, "_id") && !strings.HasSuffix(jsonName, "_ids") {
			continue
		}
		if !ownIsIDReferenceType(field.Type, named, map[string]bool{}) {
			continue
		}
		where := fmt.Sprintf("%s/%s:%d", dir, fileName, fset.Position(field.Pos()).Line)
		for _, name := range field.Names {
			add(keyPrefix+"."+name.Name, where)
		}
	}
}

// ownIsIDReferenceType reports whether expr is uint, string, []uint, []string,
// a pointer to one of those, or a package-local named type resolving to one.
func ownIsIDReferenceType(expr ast.Expr, named map[string]ast.Expr, seen map[string]bool) bool {
	switch t := expr.(type) {
	case *ast.Ident:
		if t.Name == "uint" || t.Name == "string" {
			return true
		}
		def, ok := named[t.Name]
		if !ok || seen[t.Name] {
			return false
		}
		seen[t.Name] = true
		return ownIsIDReferenceType(def, named, seen)
	case *ast.StarExpr:
		return ownIsIDReferenceType(t.X, named, seen)
	case *ast.ArrayType:
		return ownIsIDReferenceType(t.Elt, named, seen)
	case *ast.ParenExpr:
		return ownIsIDReferenceType(t.X, named, seen)
	}
	return false
}

// ── declared rows ─────────────────────────────────────────────────────────

type ownRowKind int

const (
	kindRequestDTO ownRowKind = iota // carries a live probe
	kindModel                        // persisted-model mirror / server-generated; carries a reason
	kindExempt                       // body/response field with no probe; carries a reasoned exemption
)

type ownRow struct {
	kind   ownRowKind
	reason string                            // required (and only used) for kindModel
	probe  func(t *testing.T, h *ownHarness) // required (and only used) for kindRequestDTO
}

// ── fixtures ──────────────────────────────────────────────────────────────

type ownFixtures struct {
	ownerID, victimID, recipientID uint

	ownerC1UID, ownerC2UID, victimC1UID string
	ownerC1Num, ownerC2Num, victimC1Num uint

	ownerCircleID, victimCircleID       string
	ownerHouseholdID, victimHouseholdID string
	ownerTagID, victimTagID             string
	ownerLifeEventID, victimLifeEventID string
	ownerLinkTypeID, victimLinkTypeID   string
	ownerFieldDefID, victimFieldDefID   string
	ownerEventID, victimEventID         string
	// Two organisations for the owner (entity merge/dismiss probes, issue #2299)
	// and one for the victim.
	ownerEntityID, ownerEntity2ID, victimEntityID string

	// Numeric soft references (issue #3480): an activity and an agenda item.
	ownerActivityID, victimActivityID uint
	ownerAgendaID                     string
}

type ownHarness struct {
	t      *testing.T
	router http.Handler
	db     *gorm.DB
	token  string // the owner's session
	fx     ownFixtures
}

func ownSeed(t *testing.T, db *gorm.DB) ownFixtures {
	t.Helper()

	owner := models.User{Username: "own-owner", Email: "own-owner@example.com", Password: "password123"}
	require.NoError(t, db.Create(&owner).Error)
	victim := models.User{Username: "own-victim", Email: "own-victim@example.com", Password: "password123"}
	require.NoError(t, db.Create(&victim).Error)
	recipient := models.User{Username: "own-recipient", Email: "own-recipient@example.com", Password: "password123"}
	require.NoError(t, db.Create(&recipient).Error)

	mkContact := func(uid uint, name string) models.Contact {
		c := models.Contact{UserID: uid, Firstname: name}
		require.NoError(t, db.Create(&c).Error)
		return c
	}
	oc1 := mkContact(owner.ID, "Owner One")
	oc2 := mkContact(owner.ID, "Owner Two")
	vc1 := mkContact(victim.ID, "Victim One")

	mkCircle := func(uid uint) string {
		c := models.Circle{UserID: uid, Name: "circle"}
		require.NoError(t, db.Create(&c).Error)
		return c.ID
	}
	mkHousehold := func(uid uint) string {
		h := models.Household{UserID: uid, Name: "household", Type: models.HouseholdTypeOther}
		require.NoError(t, db.Create(&h).Error)
		return h.ID
	}
	mkTag := func(uid uint) string {
		tg := models.Tag{UserID: uid, Name: "tag"}
		require.NoError(t, db.Create(&tg).Error)
		return tg.ID
	}
	mkLifeEvent := func(uid uint, entityUID string) string {
		le := models.LifeEvent{UserID: uid, EntityID: entityUID, Type: models.LifeEventTypeMoved}
		require.NoError(t, db.Create(&le).Error)
		return le.ID
	}
	mkLinkType := func(uid uint) string {
		lt := models.LinkFieldType{UserID: uid, Name: "signal", Protocol: "https://signal.me/#p/{value}", Category: models.LinkFieldTypeCategoryMessaging}
		require.NoError(t, db.Create(&lt).Error)
		return lt.ID
	}
	mkFieldDef := func(uid uint, key string) string {
		fd := models.FieldDefinition{
			UserID:      uid,
			Label:       "field",
			Key:         key,
			Target:      models.FieldDefinitionTargetContact,
			Type:        models.FieldTypeString,
			Projection:  "internal-only",
			Sensitivity: models.RelationshipSensitivityNormal,
		}
		require.NoError(t, db.Create(&fd).Error)
		return fd.ID
	}
	mkEvent := func(uid uint, title string) string {
		e := models.OccasionEvent{UserID: uid, Title: title, StartsAt: time.Now()}
		require.NoError(t, db.Create(&e).Error)
		return e.ID
	}

	mkEntity := func(uid uint, name string) string {
		e := models.Entity{UserID: uid, Kind: models.EntityKindOrganisation, Name: name}
		require.NoError(t, db.Create(&e).Error)
		return e.ID
	}

	// Numeric soft references (issue #3480): an activity and an agenda item to
	// point a body's activity_id at, one of each per side.
	mkActivity := func(uid uint, title string) models.Activity {
		a := models.Activity{UserID: uid, Title: title, Date: time.Now()}
		require.NoError(t, db.Create(&a).Error)
		return a
	}
	ownerActivity := mkActivity(owner.ID, "owner activity")
	victimActivity := mkActivity(victim.ID, "victim activity")
	agenda := models.ConversationAgenda{UserID: owner.ID, EntityID: oc1.VCardUID, Content: "own matrix agenda"}
	require.NoError(t, db.Create(&agenda).Error)

	return ownFixtures{
		ownerEntityID: mkEntity(owner.ID, "Owner Org A"), ownerEntity2ID: mkEntity(owner.ID, "Owner Org B"), victimEntityID: mkEntity(victim.ID, "Victim Org"),
		ownerID: owner.ID, victimID: victim.ID, recipientID: recipient.ID,
		ownerC1UID: oc1.VCardUID, ownerC2UID: oc2.VCardUID, victimC1UID: vc1.VCardUID,
		ownerC1Num: oc1.ID, ownerC2Num: oc2.ID, victimC1Num: vc1.ID,
		ownerCircleID: mkCircle(owner.ID), victimCircleID: mkCircle(victim.ID),
		ownerHouseholdID: mkHousehold(owner.ID), victimHouseholdID: mkHousehold(victim.ID),
		ownerTagID: mkTag(owner.ID), victimTagID: mkTag(victim.ID),
		ownerLifeEventID: mkLifeEvent(owner.ID, oc1.VCardUID), victimLifeEventID: mkLifeEvent(victim.ID, vc1.VCardUID),
		ownerLinkTypeID: mkLinkType(owner.ID), victimLinkTypeID: mkLinkType(victim.ID),
		ownerFieldDefID: mkFieldDef(owner.ID, "owner_field"), victimFieldDefID: mkFieldDef(victim.ID, "victim_field"),
		ownerEventID: mkEvent(owner.ID, "owner event"), victimEventID: mkEvent(victim.ID, "victim event"),
		ownerActivityID: ownerActivity.ID, victimActivityID: victimActivity.ID, ownerAgendaID: agenda.ID,
	}
}

// ── request helper + shared assertions ────────────────────────────────────

func (h *ownHarness) req(method, path, body string) (int, string) {
	h.t.Helper()
	req := httptest.NewRequest(method, path, strings.NewReader(body))
	req.RemoteAddr = uniqueTestClientIP() + ":1234"
	req.Header.Set("Content-Type", "application/json")
	if h.token != "" {
		req.Header.Set("Authorization", "Bearer "+h.token)
	}
	w := httptest.NewRecorder()
	h.router.ServeHTTP(w, req)
	return w.Code, w.Body.String()
}

func ownParseErr(body string) (code, message string) {
	var r struct {
		Error struct {
			Code    string `json:"code"`
			Message string `json:"message"`
		} `json:"error"`
	}
	_ = json.Unmarshal([]byte(body), &r)
	return r.Error.Code, r.Error.Message
}

func jstr(s string) string { b, _ := json.Marshal(s); return string(b) }

// assertMasked is the three-input probe for a single body UID field.
func (h *ownHarness) assertMasked(method, path string, body func(uid string) string, controlUID, foreignUID, missingUID string, wantForeign int, skipControl bool) {
	h.t.Helper()
	if !skipControl {
		st, rb := h.req(method, path, body(controlUID))
		require.Truef(h.t, st >= 200 && st < 300,
			"control probe %s %s with an owned UID -> %d (%s); want 2xx (the request shape must be valid)", method, path, st, rb)
	}
	fSt, fBody := h.req(method, path, body(foreignUID))
	mSt, mBody := h.req(method, path, body(missingUID))

	require.Equalf(h.t, wantForeign, fSt, "%s %s: foreign UID -> %d; want %d", method, path, fSt, wantForeign)
	require.Equalf(h.t, mSt, fSt, "%s %s: foreign UID -> %d but nonexistent UID -> %d (status is an existence oracle)", method, path, fSt, mSt)

	fc, fm := ownParseErr(fBody)
	mc, mm := ownParseErr(mBody)
	require.Equalf(h.t, mc, fc, "%s %s: error code differs (foreign=%q nonexistent=%q) — existence oracle", method, path, fc, mc)
	require.Equalf(h.t, mm, fm, "%s %s: error message differs (foreign=%q nonexistent=%q) — existence oracle", method, path, fm, mm)
}

// assertPairMasked probes a two-UID body field with the foreign / nonexistent
// UID in each position.
func (h *ownHarness) assertPairMasked(method, path string, body func(a, b string) string, ownedA, ownedB, foreignUID, missingUID string, wantStatus int) {
	h.t.Helper()
	st, rb := h.req(method, path, body(ownedA, ownedB))
	require.Truef(h.t, st >= 200 && st < 300, "control probe %s %s (both owned) -> %d (%s); want 2xx", method, path, st, rb)

	type pos struct{ name, a, b string }
	cases := []pos{
		{"foreign-in-first", foreignUID, ownedB},
		{"nonexistent-in-first", missingUID, ownedB},
		{"foreign-in-second", ownedA, foreignUID},
		{"nonexistent-in-second", ownedA, missingUID},
	}
	codes := map[string]string{}
	msgs := map[string]string{}
	for _, c := range cases {
		gs, gb := h.req(method, path, body(c.a, c.b))
		require.Equalf(h.t, wantStatus, gs, "%s %s [%s] -> %d; want %d", method, path, c.name, gs, wantStatus)
		codes[c.name], msgs[c.name] = ownParseErr(gb)
	}
	require.Equalf(h.t, codes["nonexistent-in-first"], codes["foreign-in-first"],
		"%s %s: first position — foreign vs nonexistent error code differ (existence oracle)", method, path)
	require.Equalf(h.t, codes["nonexistent-in-second"], codes["foreign-in-second"],
		"%s %s: second position — foreign vs nonexistent error code differ (existence oracle)", method, path)
	require.Equal(h.t, msgs["nonexistent-in-first"], msgs["foreign-in-first"])
	require.Equal(h.t, msgs["nonexistent-in-second"], msgs["foreign-in-second"])
}

// assertContainerMasked probes POST /<container>/:id/<members> style routes:
// the member UID and the container id are two independent ownership questions.
func (h *ownHarness) assertContainerMasked(method, ownContainerPath, foreignContainerPath string, body func(uid string) string) {
	h.t.Helper()
	// control: the caller's own member into their own container. A sibling
	// probe (e.g. the bulk add_circle/add_tag control) may already have added
	// this exact (container, member) pair, so 409 ALREADY_EXISTS is an
	// acceptable control outcome too — it still proves the request shape is
	// valid and that both the container id and the member UID resolved.
	st, rb := h.req(method, ownContainerPath, body(h.fx.ownerC1UID))
	require.Truef(h.t, (st >= 200 && st < 300) || st == http.StatusConflict,
		"control probe %s %s with an owned member -> %d (%s); want 2xx or 409", method, ownContainerPath, st, rb)
	// foreign / nonexistent member into the caller's own container
	h.assertMasked(method, ownContainerPath, body, "", h.fx.victimC1UID, ownNonexistentUID, http.StatusNotFound, true)
	// the caller's own member into a container owned by someone else: the
	// container id must be masked too (404, never a 2xx that would let a
	// caller write into a foreign collection).
	cSt, cBody := h.req(method, foreignContainerPath, body(h.fx.ownerC1UID))
	require.Equalf(h.t, http.StatusNotFound, cSt,
		"%s %s: own member into a foreign container -> %d (%s); want 404", method, foreignContainerPath, cSt, cBody)
}

func jsonArray(uids []string) string {
	parts := make([]string, len(uids))
	for i, u := range uids {
		parts[i] = jstr(u)
	}
	return "[" + strings.Join(parts, ",") + "]"
}

// ── the table ─────────────────────────────────────────────────────────────

func buildBodyOwnershipTable(fx ownFixtures) map[string]ownRow {
	model := func(reason string) ownRow { return ownRow{kind: kindModel, reason: reason} }
	dto := func(p func(t *testing.T, h *ownHarness)) ownRow { return ownRow{kind: kindRequestDTO, probe: p} }

	// relationship-edges and duplicates/dismiss each expose their body UID
	// through two struct fields that share one endpoint; the pair probe
	// already covers both positions, so it runs once, guarded by a flag both
	// rows close over.
	relEdgeRan := false
	relEdgeProbe := func(t *testing.T, h *ownHarness) {
		if relEdgeRan {
			return
		}
		relEdgeRan = true
		h.assertPairMasked(http.MethodPost, "/api/v1/relationship-edges",
			func(a, b string) string {
				return fmt.Sprintf(`{"source_id":%s,"target_id":%s,"type":"friend_of"}`, jstr(a), jstr(b))
			},
			h.fx.ownerC1UID, h.fx.ownerC2UID, h.fx.victimC1UID, ownNonexistentUID, http.StatusNotFound)
	}
	dupRan := false
	dupProbe := func(t *testing.T, h *ownHarness) {
		if dupRan {
			return
		}
		dupRan = true
		h.assertPairMasked(http.MethodPost, "/api/v1/contacts/duplicates/dismiss",
			func(a, b string) string {
				return fmt.Sprintf(`{"uid_a":%s,"uid_b":%s}`, jstr(a), jstr(b))
			},
			h.fx.ownerC1UID, h.fx.ownerC2UID, h.fx.victimC1UID, ownNonexistentUID, http.StatusNotFound)
	}

	// contacts/merge carries numeric keep_id/merge_id (issue #3480); both rows
	// share one probe that exercises the foreign id in each position.
	mergeRan := false
	mergeProbe := func(t *testing.T, h *ownHarness) {
		if mergeRan {
			return
		}
		mergeRan = true
		body := func(keep, merge uint) string {
			return fmt.Sprintf(`{"keep_id":%d,"merge_id":%d}`, keep, merge)
		}
		// The preview endpoint is the shape control: two owned contacts -> 2xx
		// (it merely reports any scalar conflicts). The commit endpoint needs a
		// `resolutions` map for conflicting contacts, but its ownership check
		// (loadMergeContacts) runs before conflict resolution, so a foreign
		// keep_id/merge_id 404s regardless — no commit control is needed.
		st, rb := h.req(http.MethodPost, "/api/v1/contacts/merge/preview", body(h.fx.ownerC1Num, h.fx.ownerC2Num))
		require.Truef(t, st >= 200 && st < 300, "merge/preview control (both owned) -> %d (%s); want 2xx", st, rb)

		for _, path := range []string{"/api/v1/contacts/merge/preview", "/api/v1/contacts/merge"} {
			for _, c := range []struct {
				name        string
				keep, merge uint
			}{
				{"foreign-keep", h.fx.victimC1Num, h.fx.ownerC2Num},
				{"foreign-merge", h.fx.ownerC1Num, h.fx.victimC1Num},
			} {
				gs, gb := h.req(http.MethodPost, path, body(c.keep, c.merge))
				require.Equalf(t, http.StatusNotFound, gs, "%s [%s] -> %d; want 404", path, c.name, gs)
				code, _ := ownParseErr(gb)
				require.Equalf(t, "NOT_FOUND", code, "%s [%s]: want NOT_FOUND, got %q", path, c.name, code)
			}
		}
	}

	// entity_a/entity_b of a suggestion dismissal share one endpoint; the pair
	// probe covers both positions, so it runs once (issue #2299).
	dismissRan := false
	dismissProbe := func(t *testing.T, h *ownHarness) {
		if dismissRan {
			return
		}
		dismissRan = true
		h.assertPairMasked(http.MethodPost, "/api/v1/entities/suggestions/dismiss",
			func(a, b string) string {
				return fmt.Sprintf(`{"entity_a":%s,"entity_b":%s}`, jstr(a), jstr(b))
			},
			h.fx.ownerEntityID, h.fx.ownerEntity2ID, h.fx.victimEntityID, ownNonexistentUID, http.StatusNotFound)
	}

	table := map[string]ownRow{
		"EntityDismissInput.EntityA": dto(dismissProbe),
		"EntityDismissInput.EntityB": dto(dismissProbe),
		// The merge consumes the loser, so the control probe is skipped; the
		// foreign and nonexistent survivor must be indistinguishable 404s.
		"EntityMergeInput.Into": dto(func(t *testing.T, h *ownHarness) {
			h.assertMasked(http.MethodPost, "/api/v1/entities/"+h.fx.ownerEntityID+"/merge",
				func(uid string) string { return fmt.Sprintf(`{"into":%s}`, jstr(uid)) },
				h.fx.ownerEntity2ID, h.fx.victimEntityID, ownNonexistentUID, http.StatusNotFound, true)
		}),
		// POST /entities/from-contacts never 404s a foreign or unknown
		// existing_entity_id: the group is reported as skipped with the same
		// entity_not_found reason either way, so the wire answer is not an
		// existence oracle. Control first (an owned entity whose value key
		// matches the group's), then another user's id and an unknown one,
		// checking the database rather than trusting the response alone.
		"EntityFromContactsGroup.ExistingEntityID": dto(func(t *testing.T, h *ownHarness) {
			const orgName = "Own Matrix Existing Org"
			existing := models.Entity{UserID: h.fx.ownerID, Kind: models.EntityKindOrganisation, Name: orgName}
			require.NoError(t, h.db.Create(&existing).Error)
			key := "org:" + services.OrganisationComparisonKey(orgName)

			mkContact := func(first string) models.Contact {
				c := models.Contact{UserID: h.fx.ownerID, Firstname: first}
				c.Card.Organizations = []contactmodel.Organization{{ID: "o-" + first, Name: orgName}}
				// A Card set by direct field mutation is dropped by BeforeSave;
				// ApplyRecordToContact marks it authoritative for this save.
				models.ApplyRecordToContact(&c, &contactmodel.Record{Card: c.Card}, "")
				c.Firstname = first
				require.NoError(t, h.db.Create(&c).Error)
				return c
			}
			post := func(contactID uint, entityID string) (int, models.EntityFromContactsResponse) {
				st, body := h.req(http.MethodPost, "/api/v1/entities/from-contacts",
					fmt.Sprintf(`{"kind":"organisation","groups":[{"key":%s,"role":"employee","existing_entity_id":%s,"contact_ids":[%d]}]}`,
						jstr(key), jstr(entityID), contactID))
				var out models.EntityFromContactsResponse
				_ = json.Unmarshal([]byte(body), &out)
				return st, out
			}

			control := mkContact("OwnMatrixControl")
			st, out := post(control.ID, existing.ID)
			require.Equalf(t, http.StatusCreated, st, "control probe with an owned same-key entity -> %d", st)
			require.Emptyf(t, out.Skipped, "control probe skipped a group with an owned same-key entity")
			require.Lenf(t, out.Created, 1, "control probe created %d results; want 1", len(out.Created))
			require.Equalf(t, existing.ID, out.Created[0].Entity.ID, "an owned same-key entity is reused, not duplicated")
			require.Lenf(t, out.Created[0].Links, 1, "control probe wrote %d links; want 1", len(out.Created[0].Links))

			var entsBefore int64
			require.NoError(t, h.db.Model(&models.Entity{}).Where("user_id = ?", h.fx.ownerID).Count(&entsBefore).Error)

			foreign := mkContact("OwnMatrixForeign")
			missing := mkContact("OwnMatrixMissing")
			fSt, fOut := post(foreign.ID, h.fx.victimEntityID)
			mSt, mOut := post(missing.ID, ownNonexistentUID)
			require.Equalf(t, http.StatusCreated, fSt, "a foreign existing_entity_id -> %d; want a 201 per-group skip", fSt)
			require.Equalf(t, fSt, mSt, "foreign existing_entity_id -> %d but nonexistent -> %d (status is an existence oracle)", fSt, mSt)
			require.Emptyf(t, fOut.Created, "a foreign existing_entity_id created an entity")
			require.Emptyf(t, mOut.Created, "an unknown existing_entity_id created an entity")
			require.Lenf(t, fOut.Skipped, 1, "foreign existing_entity_id skipped %d groups; want 1", len(fOut.Skipped))
			require.Lenf(t, mOut.Skipped, 1, "unknown existing_entity_id skipped %d groups; want 1", len(mOut.Skipped))
			require.Equalf(t, "entity_not_found", fOut.Skipped[0].Reason, "foreign existing_entity_id reason = %q", fOut.Skipped[0].Reason)
			require.Equalf(t, fOut.Skipped[0].Reason, mOut.Skipped[0].Reason,
				"foreign vs unknown existing_entity_id reasons differ (%q vs %q) — existence oracle", fOut.Skipped[0].Reason, mOut.Skipped[0].Reason)

			var entsAfter int64
			require.NoError(t, h.db.Model(&models.Entity{}).Where("user_id = ?", h.fx.ownerID).Count(&entsAfter).Error)
			require.Equalf(t, entsBefore, entsAfter, "a skipped group created an entity")
			var victimLinks int64
			require.NoError(t, h.db.Model(&models.ContactEntityLink{}).Where("entity_id = ?", h.fx.victimEntityID).Count(&victimLinks).Error)
			require.Zerof(t, victimLinks, "a foreign existing_entity_id wrote %d links", victimLinks)
		}),
		// ── single contact-UID body fields (foreign → 404, masked) ──────────
		"ContactShareInput.VCardUID": dto(func(t *testing.T, h *ownHarness) {
			h.assertMasked(http.MethodPost, "/api/v1/contact-shares",
				func(uid string) string {
					return fmt.Sprintf(`{"to_user_id":%d,"vcard_uid":%s,"sections":["emails"]}`, h.fx.recipientID, jstr(uid))
				},
				h.fx.ownerC1UID, h.fx.victimC1UID, ownNonexistentUID, http.StatusNotFound, false)
		}),
		"GiftInput.EntityID": dto(func(t *testing.T, h *ownHarness) {
			h.assertMasked(http.MethodPost, "/api/v1/gifts",
				func(uid string) string {
					return fmt.Sprintf(`{"entity_id":%s,"description":"x"}`, jstr(uid))
				},
				h.fx.ownerC1UID, h.fx.victimC1UID, ownNonexistentUID, http.StatusNotFound, false)
		}),
		"GiftInput.LifeEventID": dto(func(t *testing.T, h *ownHarness) {
			// entity_id is a valid owned contact; life_event_id is the probed
			// UID (a LifeEvent id, not a contact — same 404-mask rule).
			h.assertMasked(http.MethodPost, "/api/v1/gifts",
				func(uid string) string {
					return fmt.Sprintf(`{"entity_id":%s,"description":"x","life_event_id":%s}`, jstr(h.fx.ownerC1UID), jstr(uid))
				},
				h.fx.ownerLifeEventID, h.fx.victimLifeEventID, ownNonexistentUID, http.StatusNotFound, false)
		}),
		"PreferenceInput.EntityID": dto(func(t *testing.T, h *ownHarness) {
			h.assertMasked(http.MethodPost, "/api/v1/preferences",
				func(uid string) string {
					return fmt.Sprintf(`{"entity_id":%s,"category":"food","value":"pizza"}`, jstr(uid))
				},
				h.fx.ownerC1UID, h.fx.victimC1UID, ownNonexistentUID, http.StatusNotFound, false)
		}),
		"OccasionObligationInput.EntityID": dto(func(t *testing.T, h *ownHarness) {
			h.assertMasked(http.MethodPost, "/api/v1/occasion-obligations",
				func(uid string) string {
					return fmt.Sprintf(`{"entity_id":%s,"kind":"card","label":"x","anchor_month":12,"anchor_day":25}`, jstr(uid))
				},
				h.fx.ownerC1UID, h.fx.victimC1UID, ownNonexistentUID, http.StatusNotFound, false)
		}),
		"OccasionObligationInput.LinkedLifeEventID": dto(func(t *testing.T, h *ownHarness) {
			// entity_id is a valid owned contact; linked_life_event_id is the
			// probed UID (a LifeEvent id, not a contact — same 404-mask rule
			// as GiftInput.LifeEventID).
			h.assertMasked(http.MethodPost, "/api/v1/occasion-obligations",
				func(uid string) string {
					return fmt.Sprintf(`{"entity_id":%s,"kind":"card","label":"x","anchor_month":12,"anchor_day":25,"linked_life_event_id":%s}`, jstr(h.fx.ownerC1UID), jstr(uid))
				},
				h.fx.ownerLifeEventID, h.fx.victimLifeEventID, ownNonexistentUID, http.StatusNotFound, false)
		}),
		"CadencePolicyInput.EntityID": dto(func(t *testing.T, h *ownHarness) {
			h.assertMasked(http.MethodPost, "/api/v1/cadence-policies",
				func(uid string) string {
					return fmt.Sprintf(`{"entity_id":%s,"target_interval_days":30}`, jstr(uid))
				},
				h.fx.ownerC1UID, h.fx.victimC1UID, ownNonexistentUID, http.StatusNotFound, false)
		}),
		"DataDecayPolicyInput.EntityID": dto(func(t *testing.T, h *ownHarness) {
			h.assertMasked(http.MethodPost, "/api/v1/data-decay-policies",
				func(uid string) string {
					return fmt.Sprintf(`{"entity_id":%s,"interval_days":365}`, jstr(uid))
				},
				h.fx.ownerC1UID, h.fx.victimC1UID, ownNonexistentUID, http.StatusNotFound, false)
		}),
		"LifeEventInput.EntityID": dto(func(t *testing.T, h *ownHarness) {
			h.assertMasked(http.MethodPost, "/api/v1/life-events",
				func(uid string) string {
					return fmt.Sprintf(`{"entity_id":%s,"type":"moved"}`, jstr(uid))
				},
				h.fx.ownerC1UID, h.fx.victimC1UID, ownNonexistentUID, http.StatusNotFound, false)
		}),
		"LifeEventSuggestionResolutionInput.EntityID": dto(func(t *testing.T, h *ownHarness) {
			h.assertMasked(http.MethodPost, "/api/v1/life-event-suggestions/resolve",
				func(uid string) string {
					return fmt.Sprintf(`{"entity_id":%s,"source_kind":"address","source_entry_id":"a1","event_type":"moved","resolution":"dismissed"}`, jstr(uid))
				},
				h.fx.ownerC1UID, h.fx.victimC1UID, ownNonexistentUID, http.StatusNotFound, false)
		}),
		"ConversationAgendaInput.EntityID": dto(func(t *testing.T, h *ownHarness) {
			h.assertMasked(http.MethodPost, "/api/v1/conversation-agenda",
				func(uid string) string {
					return fmt.Sprintf(`{"entity_id":%s,"content":"x"}`, jstr(uid))
				},
				h.fx.ownerC1UID, h.fx.victimC1UID, ownNonexistentUID, http.StatusNotFound, false)
		}),
		"ExternalIdentityInput.EntityID": dto(func(t *testing.T, h *ownHarness) {
			h.assertMasked(http.MethodPost, "/api/v1/external-identities",
				func(uid string) string {
					return fmt.Sprintf(`{"entity_id":%s,"system":"immich","external_id":"x1"}`, jstr(uid))
				},
				h.fx.ownerC1UID, h.fx.victimC1UID, ownNonexistentUID, http.StatusNotFound, false)
		}),
		"ExternalActivityInput.EntityID": dto(func(t *testing.T, h *ownHarness) {
			h.assertMasked(http.MethodPost, "/api/v1/external-activities",
				func(uid string) string {
					return fmt.Sprintf(`{"entity_id":%s,"source_system":"immich","external_id":"a1","type":"photo","occurred_at":"2024-01-01T00:00:00Z"}`, jstr(uid))
				},
				h.fx.ownerC1UID, h.fx.victimC1UID, ownNonexistentUID, http.StatusNotFound, false)
		}),
		"FeedInput.EntityID": dto(func(t *testing.T, h *ownHarness) {
			// A contact feed's entity_id must name a live contact the caller
			// owns; a foreign or nonexistent UID is the same 404 (issue #382).
			h.assertMasked(http.MethodPost, "/api/v1/feeds",
				func(uid string) string {
					return fmt.Sprintf(`{"name":"probe feed","kind":"contact","entity_id":%s}`, jstr(uid))
				},
				h.fx.ownerC1UID, h.fx.victimC1UID, ownNonexistentUID, http.StatusNotFound, false)
		}),
		"BirthdayFilterInput.CircleIDs": dto(func(t *testing.T, h *ownHarness) {
			h.assertMasked(http.MethodPut, "/api/v1/users/me/birthday-filter",
				func(uid string) string {
					return fmt.Sprintf(`{"mode":"include","circle_ids":[%s]}`, jstr(uid))
				},
				h.fx.ownerCircleID, h.fx.victimCircleID, ownNonexistentUID, http.StatusBadRequest, false)
		}),
		"CardDAVSyncScopeInput.CircleIDs": dto(func(t *testing.T, h *ownHarness) {
			h.assertMasked(http.MethodPut, "/api/v1/users/me/carddav-sync-scope",
				func(uid string) string {
					return fmt.Sprintf(`{"mode":"include","circle_ids":[%s],"default_circle_id":%s}`, jstr(uid), jstr(uid))
				},
				h.fx.ownerCircleID, h.fx.victimCircleID, ownNonexistentUID, http.StatusBadRequest, false)
		}),
		"CardDAVSyncScopeInput.DefaultCircleID": dto(func(t *testing.T, h *ownHarness) {
			h.assertMasked(http.MethodPut, "/api/v1/users/me/carddav-sync-scope",
				func(uid string) string {
					return fmt.Sprintf(`{"mode":"include","circle_ids":[%s],"default_circle_id":%s}`, jstr(h.fx.ownerCircleID), jstr(uid))
				},
				h.fx.ownerCircleID, h.fx.victimCircleID, ownNonexistentUID, http.StatusBadRequest, false)
		}),
		"SavedContactViewInput.CircleID": dto(func(t *testing.T, h *ownHarness) {
			// A foreign circle and a nonexistent one are the same 400.
			h.assertMasked(http.MethodPost, "/api/v1/contact-views",
				func(cid string) string {
					return fmt.Sprintf(`{"name":%s,"sort":"name","order":"asc","circle_id":%s}`, jstr("probe "+cid), jstr(cid))
				},
				h.fx.ownerCircleID, h.fx.victimCircleID, ownNonexistentUID, http.StatusBadRequest, false)
		}),
		"SelfContactInput.VCardUID": dto(func(t *testing.T, h *ownHarness) {
			h.assertMasked(http.MethodPatch, "/api/v1/users/me/self-contact",
				func(uid string) string { return fmt.Sprintf(`{"vcard_uid":%s}`, jstr(uid)) },
				h.fx.ownerC1UID, h.fx.victimC1UID, ownNonexistentUID, http.StatusNotFound, false)
		}),
		"ApplyContactAddressSuggestionInput.ContactVCardUID": dto(func(t *testing.T, h *ownHarness) {
			// No real address suggestion exists to accept, so an owned UID
			// cannot 2xx here — but the contact-ownership check runs first, so
			// a foreign vs a nonexistent UID must still be indistinguishable.
			h.assertMasked(http.MethodPost, "/api/v1/contacts/address-suggestions/apply",
				func(uid string) string {
					return fmt.Sprintf(`{"contact_vcard_uid":%s,"source_kind":"household","source_id":%s,"address_key":"x"}`, jstr(uid), jstr(h.fx.ownerHouseholdID))
				},
				"", h.fx.victimC1UID, ownNonexistentUID, http.StatusNotFound, true)
		}),

		// ── two-UID body operations (foreign in each position → 404) ────────
		"RelationshipEdgeInput.SourceID": dto(relEdgeProbe),
		"RelationshipEdgeInput.TargetID": dto(relEdgeProbe),
		"DuplicateDismissalInput.UIDA":   dto(dupProbe),
		"DuplicateDismissalInput.UIDB":   dto(dupProbe),

		// ── container + member routes ──────────────────────────────────────
		"CircleMemberInput.MemberVCardUID": dto(func(t *testing.T, h *ownHarness) {
			h.assertContainerMasked(http.MethodPost,
				"/api/v1/circles/"+h.fx.ownerCircleID+"/members",
				"/api/v1/circles/"+h.fx.victimCircleID+"/members",
				func(uid string) string { return fmt.Sprintf(`{"member_vcard_uid":%s}`, jstr(uid)) })
		}),
		"HouseholdMemberInput.MemberVCardUID": dto(func(t *testing.T, h *ownHarness) {
			h.assertContainerMasked(http.MethodPost,
				"/api/v1/households/"+h.fx.ownerHouseholdID+"/members",
				"/api/v1/households/"+h.fx.victimHouseholdID+"/members",
				func(uid string) string { return fmt.Sprintf(`{"member_vcard_uid":%s}`, jstr(uid)) })
		}),
		"ContactTagInput.ContactVCardUID": dto(func(t *testing.T, h *ownHarness) {
			h.assertContainerMasked(http.MethodPost,
				"/api/v1/tags/"+h.fx.ownerTagID+"/contacts",
				"/api/v1/tags/"+h.fx.victimTagID+"/contacts",
				func(uid string) string { return fmt.Sprintf(`{"contact_vcard_uid":%s}`, jstr(uid)) })
		}),
		"OccasionEventAttendeeInput.EntityID": dto(func(t *testing.T, h *ownHarness) {
			h.assertContainerMasked(http.MethodPost,
				"/api/v1/occasion-events/"+h.fx.ownerEventID+"/attendees",
				"/api/v1/occasion-events/"+h.fx.victimEventID+"/attendees",
				func(uid string) string { return fmt.Sprintf(`{"entity_id":%s}`, jstr(uid)) })
		}),

		// ── collection fields — assert the victim's DB rows, not the wire ───
		"BulkContactOperationInput.VCardUIDs": dto(func(t *testing.T, h *ownHarness) {
			mk := func(uids []string) string {
				return fmt.Sprintf(`{"action":"add_tag","tag_id":%s,"vcard_uids":%s}`, jstr(h.fx.ownerTagID), jsonArray(uids))
			}
			st, rb := h.req(http.MethodPost, "/api/v1/contacts/bulk", mk([]string{h.fx.ownerC1UID}))
			require.Truef(t, st >= 200 && st < 300, "bulk control -> %d (%s); want 2xx", st, rb)

			// POST /contacts/bulk is partial-success by design (a foreign uid
			// is a per-row failure, not a request-level 404), so probe both
			// list orders and then check the victim was untouched.
			for _, uids := range [][]string{
				{h.fx.ownerC1UID, h.fx.victimC1UID},
				{h.fx.victimC1UID, h.fx.ownerC1UID},
			} {
				gs, gb := h.req(http.MethodPost, "/api/v1/contacts/bulk", mk(uids))
				require.Equalf(t, http.StatusOK, gs, "bulk mixed list -> %d; want 200 partial-success", gs)
				require.Containsf(t, gb, h.fx.victimC1UID, "bulk response should report the foreign uid as a failure")
				require.Containsf(t, gb, "not found or not owned", "bulk response should report the foreign uid as a failure")
			}
			var n int64
			require.NoError(t, h.db.Model(&models.ContactTag{}).Where("contact_vcard_uid = ?", h.fx.victimC1UID).Count(&n).Error)
			require.Zerof(t, n, "bulk op created a tag membership for the victim's contact (%d rows)", n)
		}),
		"BulkContactOperationInput.CircleID": dto(func(t *testing.T, h *ownHarness) {
			// circle_id is a Circle id, not a contact UID: a foreign one is a
			// request-level 404 (a malformed action, not a per-row outcome).
			h.assertMasked(http.MethodPost, "/api/v1/contacts/bulk",
				func(cid string) string {
					return fmt.Sprintf(`{"action":"add_circle","circle_id":%s,"vcard_uids":%s}`, jstr(cid), jsonArray([]string{h.fx.ownerC1UID}))
				},
				h.fx.ownerCircleID, h.fx.victimCircleID, ownNonexistentUID, http.StatusNotFound, false)
		}),
		"BulkContactOperationInput.TagID": dto(func(t *testing.T, h *ownHarness) {
			h.assertMasked(http.MethodPost, "/api/v1/contacts/bulk",
				func(tid string) string {
					return fmt.Sprintf(`{"action":"add_tag","tag_id":%s,"vcard_uids":%s}`, jstr(tid), jsonArray([]string{h.fx.ownerC1UID}))
				},
				h.fx.ownerTagID, h.fx.victimTagID, ownNonexistentUID, http.StatusNotFound, false)
		}),
		"BulkContactOperationInput.CustomClear": dto(func(t *testing.T, h *ownHarness) {
			// custom_clear[] holds FieldDefinition ids; a foreign or
			// nonexistent one is a request-level 400 (nothing is written), the
			// same response either way.
			h.assertMasked(http.MethodPost, "/api/v1/contacts/bulk",
				func(id string) string {
					return fmt.Sprintf(`{"action":"update_fields","custom_clear":[%s],"vcard_uids":%s}`, jstr(id), jsonArray([]string{h.fx.ownerC1UID}))
				},
				h.fx.ownerFieldDefID, h.fx.victimFieldDefID, ownNonexistentUID, http.StatusBadRequest, false)
		}),
		"AcceptHouseholdSuggestionInput.MemberVCardUIDs":  dto(ownHouseholdSuggestionProbe("/api/v1/households/suggestions/accept")),
		"DismissHouseholdSuggestionInput.MemberVCardUIDs": dto(ownHouseholdSuggestionProbe("/api/v1/households/suggestions/dismiss")),
		"ApplyHouseholdAddressInput.MemberVCardUIDs": dto(func(t *testing.T, h *ownHarness) {
			// member_vcard_uids only narrows the owned household's membership; a
			// foreign or nonexistent UID is ignored, so both requests have the
			// same 200/empty-members answer and neither touches the victim.
			addr := models.AddressFromContactAddress(models.ContactAddress{Type: "home", Street: "1 Apply Way", City: "Springfield", Country: "USA"})
			var hh models.Household
			require.NoError(t, h.db.First(&hh, "id = ?", h.fx.ownerHouseholdID).Error)
			hh.Address = &addr
			require.NoError(t, h.db.Save(&hh).Error)
			require.NoError(t, h.db.Create(&models.HouseholdMember{
				HouseholdID: hh.ID, UserID: h.fx.ownerID, MemberVCardUID: h.fx.ownerC1UID, Role: models.HouseholdRoleAdult,
			}).Error)
			path := "/api/v1/households/" + h.fx.ownerHouseholdID + "/apply-address"
			previewSt, previewBody := h.req(http.MethodPost, path,
				fmt.Sprintf(`{"member_vcard_uids":%s,"dry_run":true}`, jsonArray([]string{h.fx.ownerC1UID})))
			require.Equalf(t, http.StatusOK, previewSt, "preview probe -> %d (%s); want 200", previewSt, previewBody)
			var preview models.ApplyHouseholdAddressResponse
			require.NoError(t, json.Unmarshal([]byte(previewBody), &preview))
			require.Len(t, preview.Members, 1)
			body := func(uid string) string {
				return fmt.Sprintf(
					`{"member_vcard_uids":%s,"member_revisions":{%s:%s}}`,
					jsonArray([]string{uid}),
					jstr(h.fx.ownerC1UID),
					jstr(preview.Members[0].Revision),
				)
			}
			st, rb := h.req(http.MethodPost, path, body(h.fx.ownerC1UID))
			require.Equalf(t, http.StatusOK, st, "control probe -> %d (%s); want 200", st, rb)
			require.Contains(t, rb, `"outcome":"added"`)

			var victimBefore models.Contact
			require.NoError(t, h.db.First(&victimBefore, "vcard_uid = ? AND user_id = ?", h.fx.victimC1UID, h.fx.victimID).Error)
			fSt, fBody := h.req(http.MethodPost, path, body(h.fx.victimC1UID))
			mSt, mBody := h.req(http.MethodPost, path, body(ownNonexistentUID))
			require.Equalf(t, http.StatusOK, fSt, "foreign member UID -> %d (%s); want 200 ignored", fSt, fBody)
			require.Equalf(t, fSt, mSt, "foreign vs nonexistent member UID status differs")
			require.JSONEq(t, fBody, mBody, "foreign vs nonexistent member UID bodies differ")
			var victimAfter models.Contact
			require.NoError(t, h.db.First(&victimAfter, "id = ?", victimBefore.ID).Error)
			require.Equal(t, victimBefore.Addresses, victimAfter.Addresses, "a foreign member UID must not write the victim contact")
			require.Equal(t, victimBefore.ETag, victimAfter.ETag)
		}),

		// ── numeric _id / _ids body references (issue #3480) ────────────────
		"ActivityInput.ContactIDs": dto(func(t *testing.T, h *ownHarness) {
			// contact_ids[] is a list of numeric Contact ids; the shared write
			// service resolves every one against user_id and 404s the whole
			// request if any is foreign, exactly like a nonexistent one.
			h.assertMasked(http.MethodPost, "/api/v1/activities",
				func(uid string) string {
					return fmt.Sprintf(`{"title":"ownership probe","date":%s,"contact_ids":[%s]}`,
						jstr(time.Now().UTC().Format(time.RFC3339)), uid)
				},
				fmt.Sprint(h.fx.ownerC1Num), fmt.Sprint(h.fx.victimC1Num), "999999999", http.StatusNotFound, false)
		}),
		"ConversationAgendaDiscussInput.ActivityID": dto(func(t *testing.T, h *ownHarness) {
			h.assertMasked(http.MethodPatch, "/api/v1/conversation-agenda/"+h.fx.ownerAgendaID+"/discuss",
				func(uid string) string { return fmt.Sprintf(`{"activity_id":%s}`, uid) },
				fmt.Sprint(h.fx.ownerActivityID), fmt.Sprint(h.fx.victimActivityID), "999999999", http.StatusNotFound, false)
		}),
		"GiftInput.ActivityID": dto(func(t *testing.T, h *ownHarness) {
			h.assertMasked(http.MethodPost, "/api/v1/gifts",
				func(uid string) string {
					return fmt.Sprintf(`{"entity_id":%s,"description":"probe","activity_id":%s}`, jstr(h.fx.ownerC1UID), uid)
				},
				fmt.Sprint(h.fx.ownerActivityID), fmt.Sprint(h.fx.victimActivityID), "999999999", http.StatusNotFound, false)
		}),
		"ContactActivitiesInput.ActivityIDs": dto(func(t *testing.T, h *ownHarness) {
			// This route is per-activity partial-success: a foreign activity is
			// reported "not_found" in the results array, not a request 404. The
			// foreign and nonexistent ids must produce the same status, and the
			// victim's activity must gain no membership for the caller's contact.
			post := func(id string) (int, string) {
				return h.req(http.MethodPost, fmt.Sprintf("/api/v1/contacts/%d/activities", h.fx.ownerC1Num),
					fmt.Sprintf(`{"activity_ids":[%s]}`, id))
			}
			st, rb := post(fmt.Sprint(h.fx.ownerActivityID))
			require.Equalf(t, http.StatusOK, st, "control probe -> %d (%s); want 200", st, rb)
			require.Contains(t, rb, `"status":"added"`, "control probe did not add the owned activity")

			foreignSt, foreignBody := post(fmt.Sprint(h.fx.victimActivityID))
			missingSt, missingBody := post("999999999")
			require.Equalf(t, http.StatusOK, foreignSt, "foreign activity_id -> %d; want 200 partial-success", foreignSt)
			require.Equalf(t, foreignSt, missingSt, "foreign activity_id -> %d but nonexistent -> %d (status is an existence oracle)", foreignSt, missingSt)
			require.Contains(t, foreignBody, `"status":"not_found"`, "foreign activity_id was not reported not_found")
			require.Contains(t, missingBody, `"status":"not_found"`, "nonexistent activity_id was not reported not_found")
			var n int64
			require.NoError(t, h.db.Table("activity_contacts").
				Where("activity_id = ? AND contact_id = ?", h.fx.victimActivityID, h.fx.ownerC1Num).Count(&n).Error)
			require.Zerof(t, n, "foreign activity_id created %d activity_contacts rows", n)
		}),
		"EntityFromContactsGroup.ContactIDs": dto(func(t *testing.T, h *ownHarness) {
			// contact_ids[] is re-derived server-side from the caller's own
			// persisted org values. Another user's numeric contact id is skipped
			// as contact_not_in_group, the same as a nonexistent id, and writes
			// nothing.
			mkOrgContact := func(first, orgName string) models.Contact {
				c := models.Contact{UserID: h.fx.ownerID, Firstname: first}
				c.Card.Organizations = []contactmodel.Organization{{ID: "org-" + first, Name: orgName}}
				models.ApplyRecordToContact(&c, &contactmodel.Record{Card: c.Card}, "")
				c.Firstname = first
				require.NoError(t, h.db.Create(&c).Error)
				return c
			}
			post := func(orgName string, ids ...uint) (int, models.EntityFromContactsResponse) {
				parts := make([]string, len(ids))
				for i, id := range ids {
					parts[i] = fmt.Sprint(id)
				}
				st, body := h.req(http.MethodPost, "/api/v1/entities/from-contacts",
					fmt.Sprintf(`{"kind":"organisation","groups":[{"key":%s,"role":"employee","contact_ids":[%s]}]}`,
						jstr("org:"+services.OrganisationComparisonKey(orgName)), strings.Join(parts, ",")))
				var out models.EntityFromContactsResponse
				_ = json.Unmarshal([]byte(body), &out)
				return st, out
			}

			controlOrg := "Own Matrix Scanner Control Org"
			owned := mkOrgContact("OwnMatrixScannerOwned", controlOrg)
			st, out := post(controlOrg, owned.ID)
			require.Equalf(t, http.StatusCreated, st, "control probe -> %d", st)
			require.Lenf(t, out.Created, 1, "control probe created %d entities; want 1", len(out.Created))

			// Separate groups for the two negative cases: the control group has
			// already been consumed into a link, so reusing its key would report
			// group_not_found before contact ids are ever considered.
			foreignOrg := "Own Matrix Scanner Foreign Org"
			mkOrgContact("OwnMatrixScannerForeign", foreignOrg)
			missingOrg := "Own Matrix Scanner Missing Org"
			mkOrgContact("OwnMatrixScannerMissing", missingOrg)

			fSt, fOut := post(foreignOrg, h.fx.victimC1Num)
			mSt, mOut := post(missingOrg, 999999999)
			require.Equalf(t, http.StatusCreated, fSt, "foreign contact_id -> %d; want a 201 per-group skip", fSt)
			require.Equalf(t, fSt, mSt, "foreign contact_id -> %d but nonexistent -> %d (status is an existence oracle)", fSt, mSt)
			require.Emptyf(t, fOut.Created, "a foreign contact_id created an entity")
			require.Emptyf(t, mOut.Created, "a nonexistent contact_id created an entity")
			require.Lenf(t, fOut.Skipped, 1, "foreign contact_id skipped %d groups; want 1", len(fOut.Skipped))
			require.Lenf(t, mOut.Skipped, 1, "nonexistent contact_id skipped %d groups; want 1", len(mOut.Skipped))
			require.Equalf(t, "contact_not_in_group", fOut.Skipped[0].Reason, "foreign contact_id reason = %q", fOut.Skipped[0].Reason)
			require.Equalf(t, fOut.Skipped[0].Reason, mOut.Skipped[0].Reason,
				"foreign vs nonexistent contact_id reasons differ (%q vs %q) — existence oracle", fOut.Skipped[0].Reason, mOut.Skipped[0].Reason)
			var victimLinks int64
			require.NoError(t, h.db.Model(&models.ContactEntityLink{}).Where("contact_vcard_uid = ?", h.fx.victimC1UID).Count(&victimLinks).Error)
			require.Zerof(t, victimLinks, "a foreign contact_id wrote %d links", victimLinks)
		}),
		"NoteInput.ContactID": dto(func(t *testing.T, h *ownHarness) {
			h.assertMasked(http.MethodPost, "/api/v1/notes",
				func(uid string) string {
					return fmt.Sprintf(`{"content":"probe","date":%s,"contact_id":%s}`,
						jstr(time.Now().UTC().Format(time.RFC3339)), uid)
				},
				fmt.Sprint(h.fx.ownerC1Num), fmt.Sprint(h.fx.victimC1Num), "999999999", http.StatusNotFound, false)
		}),
		"ShareGrantInput.EntityID": dto(func(t *testing.T, h *ownHarness) {
			h.assertMasked(http.MethodPost, "/api/v1/share-grants",
				func(uid string) string {
					return fmt.Sprintf(`{"to_user_id":%d,"entity_type":"contact","entity_id":%s,"sections":["emails"]}`,
						h.fx.recipientID, jstr(uid))
				},
				h.fx.ownerC1UID, h.fx.victimC1UID, ownNonexistentUID, http.StatusNotFound, false)
		}),
		"ContactMergeRequest.KeepID":  dto(mergeProbe),
		"ContactMergeRequest.MergeID": dto(mergeProbe),

		"LinkFieldTypeReorderInput.Order": dto(func(t *testing.T, h *ownHarness) {
			// order[] is a set of the caller's own LinkFieldType ids; a
			// foreign or nonexistent id fails validation identically (400,
			// same message), never reordering a foreign row.
			h.assertMasked(http.MethodPut, "/api/v1/link-field-types/reorder",
				func(id string) string { return fmt.Sprintf(`{"order":%s}`, jsonArray([]string{id})) },
				h.fx.ownerLinkTypeID, h.fx.victimLinkTypeID, ownNonexistentUID, http.StatusBadRequest, false)
		}),

		"FieldDefinitionReorderInput.Order": dto(func(t *testing.T, h *ownHarness) {
			// order[] is a set of the caller's own FieldDefinition ids; a
			// foreign or nonexistent id fails the same 400, never reordering a
			// foreign row.
			h.assertMasked(http.MethodPut, "/api/v1/field-definitions/reorder",
				func(id string) string { return fmt.Sprintf(`{"order":%s}`, jsonArray([]string{id})) },
				h.fx.ownerFieldDefID, h.fx.victimFieldDefID, ownNonexistentUID, http.StatusBadRequest, false)
		}),

		// ── persisted-model mirrors / server-generated (no body probe) ──────
		"CadencePolicy.EntityID":               model("persisted-model mirror of CadencePolicyInput.EntityID; the write path validates the DTO — covered above."),
		"DataDecayPolicy.EntityID":             model("persisted-model mirror of DataDecayPolicyInput.EntityID; the write path validates the DTO — covered above."),
		"CircleMember.MemberVCardUID":          model("persisted join-row mirror of CircleMemberInput.MemberVCardUID — covered above."),
		"ExternalIdentity.EntityID":            model("persisted-model mirror of ExternalIdentityInput.EntityID — covered above."),
		"HouseholdMember.MemberVCardUID":       model("persisted join-row mirror of HouseholdMemberInput.MemberVCardUID — covered above."),
		"FieldValue.EntityID":                  model("set from the :id contact on PUT /contacts/:id/field-values (path-carried, covered by authorization_matrix_test.go); the body carries FieldDefinition ids, not a contact UID."),
		"ContactTag.ContactVCardUID":           model("persisted join-row mirror of ContactTagInput.ContactVCardUID — covered above."),
		"Gift.EntityID":                        model("persisted-model mirror of GiftInput.EntityID — covered above."),
		"Gift.LifeEventID":                     model("persisted-model mirror of GiftInput.LifeEventID — covered above."),
		"LifeEvent.EntityID":                   model("persisted-model mirror of LifeEventInput.EntityID — covered above."),
		"Preference.EntityID":                  model("persisted-model mirror of PreferenceInput.EntityID — covered above."),
		"OccasionObligation.EntityID":          model("persisted-model mirror of OccasionObligationInput.EntityID — covered above."),
		"OccasionObligation.LinkedLifeEventID": model("persisted-model mirror of OccasionObligationInput.LinkedLifeEventID — covered above."),
		"OccasionEventAttendee.EntityID":       model("persisted join-row mirror of OccasionEventAttendeeInput.EntityID — covered above."),
		"ExternalActivity.EntityID":            model("persisted-model mirror of ExternalActivityInput.EntityID — covered above."),
		"ConversationAgenda.EntityID":          model("persisted-model mirror of ConversationAgendaInput.EntityID — covered above."),
		"RelationshipEdge.SourceID":            model("persisted-model mirror of RelationshipEdgeInput.SourceID — covered above."),
		"RelationshipEdge.TargetID":            model("persisted-model mirror of RelationshipEdgeInput.TargetID — covered above."),
		"Birthday.EntityID":                    model("response-only: the id of a pet derived at read time from the caller's own user_id-scoped entities (#3839); never a request field."),
		"ReachOutSuggestion.ContactVCardUID":   model("server-generated row; the only endpoint (POST /reach-out-suggestions/:id/dismiss) carries the id in the path — covered by authorization_matrix_test.go."),
	}

	for key, reason := range ownBodyFieldExemptions {
		if _, exists := table[key]; exists {
			panic("ownership matrix: field " + key + " has both a probe and a reasoned exemption")
		}
		table[key] = ownRow{kind: kindExempt, reason: reason}
	}
	return table
}

// ownReason* are shared per-category exemption texts. A field still gets its
// own table row (and therefore its own stale detection); the shared text keeps
// the many persisted-model and response-DTO rows readable. A reason must say
// why the value cannot be a foreign-row ownership reference, not merely that
// no probe was written.
const (
	ownReasonAccountBundle = "account-bundle export/import mirror (models/account_bundle.go): serialized only from the caller's own scoped rows; the bundle importer re-creates rows under the importing user. Never bound from a REST request body."
	ownReasonModel         = "persisted GORM column: written server-side from the authenticated caller's scope (user_id or the owning contact/entity); reads and writes are scoped at the data-access boundary. Not a request-body field."
	ownReasonResponse      = "response DTO: populated server-side from rows already scoped to the caller; never read from a request body, so it cannot carry a foreign id into a write."
	ownReasonSessionID     = "server-issued opaque import-session handle. The import session store resolves it for the current user only; a foreign or unknown handle is the same not-found/validation failure and grants no access."
	ownReasonExternalID    = "external-system identifier (source system or credential), not a local rows.id reference; stored and looked up only under the caller's user_id."
	ownReasonRecipientID   = "user id naming the other party (share recipient or blocked sender): intentionally not an owned row, set server-side or validated to exist, and never used to scope the caller's own data."
)

// ownBodyFieldExemptions classifies every scanned _id/_ids field that carries
// no live body probe. Fields that ARE ownership-sensitive request references
// get a kindRequestDTO row in buildBodyOwnershipTable above instead.
var ownBodyFieldExemptions = func() map[string]string {
	m := map[string]string{}
	add := func(reason string, keys ...string) {
		for _, key := range keys {
			if _, exists := m[key]; exists {
				panic("ownership matrix: duplicate reasoned exemption for " + key)
			}
			m[key] = reason
		}
	}

	add(ownReasonAccountBundle,
		"AccountBundleAgendaItem.EntityID",
		"AccountBundleAttendee.EntityID",
		"AccountBundleCadencePolicy.EntityID",
		"AccountBundleDataDecayPolicy.EntityID",
		"AccountBundleEntityFieldValue.EntityID",
		"AccountBundleEntityFieldValue.FieldDefinitionID",
		"AccountBundleEntityLink.EntityID",
		"AccountBundleFieldValue.EntityID",
		"AccountBundleFieldValue.FieldDefinitionID",
		"AccountBundleGift.EntityID",
		"AccountBundleGift.LifeEventID",
		"AccountBundleLifeEvent.EntityID",
		"AccountBundleLifeEvent.RelatedEntityIDs",
		"AccountBundleOccasion.EntityID",
		"AccountBundleOccasion.LinkedLifeEventID",
		"AccountBundlePreference.EntityID",
		"AccountBundleRelationship.SourceID",
		"AccountBundleRelationship.TargetID",
		"AccountBundleReminder.LifeEventID",
		"AccountBundleReminder.OccasionObligationID",
	)

	add("RFC 8628 public-client label (a printascii string, not a row id): the device-authorization endpoints are unauthenticated, never resolve it to a stored row, and only echo or equality-compare it against the flow it belongs to. Possession of the device_code authorizes the poll (models/dtos.go DeviceAuth*).",
		"DeviceAuthStartInput.ClientID",
		"DeviceAuthTokenInput.ClientID",
		"DeviceAuthVerifyResponse.ClientID",
	)

	add("response-only: the id of the API token the approved device flow just minted for its approver, returned once to the holder of the device_code. Never read from a request body.",
		"DeviceAuthTokenResponse.TokenID",
	)

	add(ownReasonModel,
		"ActivityImage.ActivityID",
		"AuditEvent.EntityID",
		"CalendarEventLink.ActivityID",
		"CalendarEventLink.SubscriptionID",
		"CardDAVSyncScope.DefaultCircleID",
		"CardDAVSyncScopeCircle.CircleID",
		"CircleMember.CircleID",
		"SavedContactView.CircleID",
		"Contact.MainImageID",
		"ContactDeletionSnapshot.ContactID",
		"ContactEntityLink.EntityID",
		"ContactShare.FromUserID",
		"ContactSyncConflict.ContactID",
		"ContactSyncConflict.SubscriptionID",
		"ContactSyncLink.ContactID",
		"ContactSyncLink.SubscriptionID",
		"ContactTag.TagID",
		"ConversationAgenda.ActivityID",
		"EntityDeletionSnapshot.DeletionBatchID",
		"EntityDeletionSnapshot.EntityID",
		"ExternalActivity.ExternalID",
		"ExternalIdentity.ExternalID",
		"Feed.EntityID",
		"FieldValue.FieldDefinitionID",
		"Gift.ActivityID",
		"HouseholdMember.HouseholdID",
		"IdempotencyKey.UserID",
		"ImportRun.UserID",
		"LifeEvent.RelatedEntityIDs",
		"LifeEventSuggestion.EntityID",
		"LifeEventSuggestion.SourceEntryID",
		"LifeEventSuggestionResolution.EntityID",
		"LifeEventSuggestionResolution.SourceEntryID",
		"MCPToolCall.APITokenID",
		"MCPToolCall.RequestID",
		"Note.ContactID",
		"NoteImage.NoteID",
		"NotificationDelivery.ReminderID",
		"OccasionEventAttendee.EventID",
		"ReachOutSuggestion.AuditEventID",
		"ReachOutSuggestion.ReminderID",
		"ReminderCompletion.ContactID",
		"ReminderCompletion.ReminderID",
		"ShareGrant.EntityID",
		"ShareGrant.FromUserID",
		"SystemEvent.CorrelationID",
		"SystemEvent.UserID",
	)

	add(ownReasonResponse,
		"ActivityImageDTO.ActivityID",
		"AddContactToActivities.result.ActivityID",
		"AuditChainGap.EventID",
		"Birthday.ContactID",
		"BriefingRelationship.OtherPartyContactID",
		"BirthdayFilterResponse.CircleIDs",
		"CardDAVSyncScopePreviewResponse.CircleIDs",
		"CardDAVSyncScopeResponse.CircleIDs",
		"CardDAVSyncScopeResponse.DefaultCircleID",
		"ContactBriefing.ContactID",
		"ContactEntityLinkAdoptResponse.ElementID",
		"ContactEntityLinkResponse.EntityID",
		"ContactImageDTO.ContactID",
		"ContactMapPoint.AddressID",
		"ContactMapPoint.ContactID",
		"ContactMergePreviewResponse.KeepID",
		"ContactMergePreviewResponse.MergeID",
		"ContactRecordResponse.MainImageID",
		"ContactScoreResponse.ContactID",
		"ContactSyncConflictResponse.ContactID",
		"ContactTargetClosenessResponse.ContactID",
		"DashboardOverdueCadence.ContactID",
		"DashboardOverdueDataDecay.ContactID",
		"DiscoveredProperty.MatchedDefinitionID",
		"DuplicateMatch.ExistingContactID",
		"EntityContactLink.ContactID",
		"EntityContactLink.LinkID",
		"EntityFromContactsSkip.ContactID",
		"EntityMergeDemotion.LinkID",
		"EntityMergeResponse.LoserID",
		"EntityValueGroup.ExistingEntityID",
		"EntityValueGroupContact.ContactID",
		"FieldDefinitionMigrationPreview.SampleDroppedEntityIDs",
		"FieldDefinitionMigrationPreview.SampleMigratedEntityIDs",
		"GiftShoppingItem.ContactID",
		"GiftShoppingItem.LinkedGiftID",
		"GiftShoppingItem.ObligationID",
		"GraphChain.TargetID",
		"GraphChainStep.ContactID",
		"ImmichPersonSummary.LatestAssetID",
		"ImportPreviewResponse.SessionID",
		"ImportUploadResponse.SessionID",
		"InviteeSuggestion.ContactID",
		"InviteeSuggestion.EntityID",
		"LossReport.ContactID",
		"MCPToolCallItem.APITokenID",
		"MCPToolCallItem.RequestID",
		"NoteImageDTO.NoteID",
		"OccasionEventAttendeeView.ContactID",
		"OccasionEventAttendeeView.EntityID",
		"OccasionEventAttendeeView.EventID",
		"ReachOutSuggestionResponse.ContactID",
		"TrashRevokedShareGrant.ToUserID",
		"UpcomingOccasion.ContactID",
		"WebhookDeliveryResponse.WebhookID",
	)

	add(ownReasonSessionID,
		"ImportCancelRequest.SessionID",
		"ImportConfirmRequest.SessionID",
		"ImportPreviewRequest.SessionID",
		"MeerkatConnectResponse.SessionID",
		"MeerkatFetchRequest.SessionID",
		"MeerkatUploadResponse.SessionID",
		"MonicaConnectResponse.SessionID",
		"MonicaFetchRequest.SessionID",
		"MycorrhizalFetchRequest.SessionID",
		"MycorrhizalUploadResponse.SessionID",
		"SourceImportConfirmRequest.SessionID",
		"SourceImportPreviewResponse.SessionID",
		"SourceImportStatus.SessionID",
	)

	add(ownReasonExternalID,
		"ExternalActivityInput.ExternalID",
		"ExternalIdentityInput.ExternalID",
		"ImportSourceLink.ExternalID",
		"LifeEventSuggestionResolutionInput.SourceEntryID",
		"LinkImmichContact(anon).PersonID",
		"LinkPaperlessContact(anon).DocumentID",
		"LinkSeafileContact(anon).RepoID",
		"LinkWebDAVContact(anon).FileID",
		"WebAuthnProofBegin(anon).ExcludeID",
	)

	add(ownReasonRecipientID,
		"ContactShare.ToUserID",
		"ContactShareInput.ToUserID",
		"ShareBlock.BlockedUserID",
		"ShareBlock.BlockerUserID",
		"ShareBlockInput.UserID",
		"ShareGrant.ToUserID",
		"ShareGrantInput.ToUserID",
	)

	add("optional soft reference on the reminder/life-event row; it grants no access and is not resolved as an authorization boundary (the row is still scoped by its own user_id).",
		"Reminder.LifeEventID",
		"Reminder.OccasionObligationID",
		"LifeEventInput.RelatedEntityIDs",
	)
	add("reminder contact link: on create the handler overwrites it from the owned contact in the path; on update it loads the contact with user_id scoping before saving (controllers/reminder_controller.go). Derived/validated, so no separate probe.",
		"Reminder.ContactID",
		"ReminderInput.ContactID",
	)
	add("import service resolves every id against the caller's own circles/tags/field definitions; an unknown or foreign id is a 400 and no foreign row is written.",
		"ImportConfirmRequest.AssignCircleIDs",
		"ImportConfirmRequest.AssignTagIDs",
		"ImportFieldMapping.FieldDefinitionID",
		"ImportPreviewRequest.AssignCircleIDs",
		"ImportPreviewRequest.AssignTagIDs",
	)
	add("CustomFieldService.ReplaceFieldValues loads definitions with WHERE user_id = ?; a foreign id is the same 400 as an unknown one before any write (services/custom_field_lifecycle_service.go).",
		"FieldValueInput.FieldDefinitionID",
	)
	add("handler loads the entity with WHERE id = ? AND user_id = ? (loadOwnedEntity) before using it; a foreign id is the same 404 as an unknown one.",
		"ContactEntityLinkInput.EntityID",
		"ContactEntityLinkFromExistingInput.EntityID",
	)
	add("suggestion source is recomputed server-side for the owned contact and source kind; SourceID is matched against the caller's own relationship/household data, never used to load a foreign row (services/contact_address_suggestion.go).",
		"ApplyContactAddressSuggestionInput.SourceID",
	)
	add("contact-image routes always run loadOwnedContact first, then the image service scopes the numeric id by userID and the owned contact/owner ref (services/image_service.go Get; contact_image_service.go AdoptImageIntoContact). A foreign image/source id is the same 404 as an unknown one.",
		"PutContactMainImage(anon).ImageID",
		"AdoptContactImage(anon).ImageID",
		"AdoptContactImage(anon).SourceID",
	)
	add("MCP activity body shares services.CreateActivity/UpdateActivity with the REST DTO, including the user_id-scoped contact_ids check covered by ActivityInput.ContactIDs above.",
		"mcpActivityBody.ContactIDs",
	)
	add("sole-admin promotion target on self-delete: the handler restricts it to the instance's other user rows (soleAdminPromotionCandidates), not to any row the caller owns.",
		"deleteOwnAccountInput.PromoteUserID",
	)
	add("notification channel/device id belonging to the authenticated user; the service looks the target up under the current user's notification registrations, so a foreign id is the same 404 as an unknown one.",
		"ReenableNotificationChannelRequest.TargetID",
	)
	add("audit-chain hash canonicalization: internal server-serialized content used only to verify the chain, never a request body.",
		"auditChainContent.EntityID",
		"auditChainContent.UserID",
	)
	add("log/job correlation token generated server-side; opaque, not a row reference.",
		"JobRun.CorrelationID",
	)
	return m
}()

// ownHouseholdSuggestionProbe builds the probe for the accept/dismiss
// address-household-suggestion endpoints: both take member_vcard_uids[] (min
// 2) and re-derive the group server-side, so a list that mixes an owned and a
// foreign UID resolves to fewer contacts than asked and 404s — in either
// order — and creates nothing for the victim.
func ownHouseholdSuggestionProbe(path string) func(t *testing.T, h *ownHarness) {
	return func(t *testing.T, h *ownHarness) {
		for _, uids := range [][]string{
			{h.fx.ownerC1UID, h.fx.victimC1UID},
			{h.fx.victimC1UID, h.fx.ownerC1UID},
			{h.fx.ownerC1UID, ownNonexistentUID},
		} {
			st, body := h.req(http.MethodPost, path, fmt.Sprintf(`{"member_vcard_uids":%s}`, jsonArray(uids)))
			require.Equalf(t, http.StatusNotFound, st, "%s %v -> %d; want 404", path, uids, st)
			code, _ := ownParseErr(body)
			require.Equalf(t, "NOT_FOUND", code, "%s: want a NOT_FOUND (existence-masked) error, got %q", path, code)
		}
		// Nothing was created for the victim.
		var households int64
		require.NoError(t, h.db.Model(&models.Household{}).Where("user_id = ?", h.fx.ownerID).
			Where("id NOT IN (?)", []string{h.fx.ownerHouseholdID}).Count(&households).Error)
		require.Zerof(t, households, "%s created a household off a mixed owned/foreign member list", path)
		var members int64
		require.NoError(t, h.db.Model(&models.HouseholdMember{}).Where("member_vcard_uid = ?", h.fx.victimC1UID).Count(&members).Error)
		require.Zerof(t, members, "%s created a household membership referencing the victim's contact", path)
	}
}

// ── the test ──────────────────────────────────────────────────────────────

func TestBodyOwnershipMatrix(t *testing.T) {
	gin.SetMode(gin.TestMode)

	db := dbtest.New(t)
	db.Logger = logger.Default.LogMode(logger.Silent)
	t.Cleanup(func() {
		if sqlDB, err := db.DB(); err == nil {
			_ = sqlDB.Close()
		}
	})

	cfg := &config.Config{
		JWTSecretKey:     "ownership-matrix-test-secret-key-that-is-long-enough",
		JWTExpiryHours:   96,
		ProfilePhotoDir:  t.TempDir(),
		FrontendURL:      "http://localhost:5173",
		Port:             "7300",
		ReminderTime:     "12:00",
		ReminderTimezone: "UTC",
	}

	// Same shared IP-keyed bucket concern as the sibling matrices: each request
	// carries its own source IP (uniqueTestClientIP), but raise the burst
	// anyway so a 429 never masquerades as an authorization verdict.
	middleware.ConfigureAPIRateLimiter(time.Microsecond, 1_000_000)

	fx := ownSeed(t, db)

	var owner models.User
	require.NoError(t, db.First(&owner, fx.ownerID).Error)
	ownerJWT, err := services.IssueSession(db, owner, cfg, "", "")
	require.NoError(t, err)

	router := gin.New()
	router.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Set("cfg", *cfg)
		c.Next()
	})
	RegisterRoutes(router, cfg, db, nil)

	table := buildBodyOwnershipTable(fx)

	// ── completeness guard (bidirectional) ────────────────────────────────
	// Union the two scanners: uuid4 validation tags cover string UIDs whose
	// JSON key is not *_id (vcard_uid, uid_a, order, …), and the body scanner
	// covers numeric/string *_id/_ids fields in models AND controllers,
	// including controller-local anonymous DTOs.
	scanned := ownScanUUID4Fields(t)
	for key, where := range ownScanBodyIDFields(t) {
		if _, ok := scanned[key]; !ok {
			scanned[key] = where
		}
	}

	var missing, stale []string
	for key, where := range scanned {
		if _, ok := table[key]; !ok {
			missing = append(missing, key+"  ("+where+")")
		}
	}
	for key := range table {
		if _, ok := scanned[key]; !ok {
			stale = append(stale, key)
		}
	}
	sort.Strings(missing)
	sort.Strings(stale)
	require.Emptyf(t, missing,
		"struct fields in models or controllers carry a uuid4 tag or a body-carried _id/_ids reference but have no ownership row — declare each in buildBodyOwnershipTable "+
			"(a kindRequestDTO row with a probe, or a kindModel/kindExempt row with a written reason):\n  %s", strings.Join(missing, "\n  "))
	require.Emptyf(t, stale,
		"ownership rows with no matching uuid4 or _id/_ids field in packages models/controllers (renamed or removed?):\n  %s", strings.Join(stale, "\n  "))

	// ── per-row shape ────────────────────────────────────────────────────
	for key, row := range table {
		switch row.kind {
		case kindRequestDTO:
			require.NotNilf(t, row.probe, "request-DTO row %q has no probe", key)
		case kindModel, kindExempt:
			require.Nilf(t, row.probe, "reasoned row %q must not carry a probe", key)
			require.NotEmptyf(t, row.reason, "reasoned row %q needs a reason explaining why no body probe applies", key)
		}
	}

	// ── run the probes ──────────────────────────────────────────────────
	keys := make([]string, 0, len(table))
	for k := range table {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	for _, k := range keys {
		row := table[k]
		if row.kind != kindRequestDTO {
			continue
		}
		t.Run(k, func(t *testing.T) {
			row.probe(t, &ownHarness{t: t, router: router, db: db, token: ownerJWT, fx: fx})
		})
	}

}
