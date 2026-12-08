package services

import (
	"fmt"
	"strings"

	"gorm.io/gorm"
)

// FTS index consistency validation (SEARCH-02, issue #462; ADR 0012 INV-D9).
// This is the *detection* half of the derived-index story — it reports whether
// the trigger-maintained FTS5 index currently matches canonical data. The
// *repair* is RebuildSearchIndex (SEARCH-01, issue #461); this function never
// writes.
//
// # The index contract (what a divergence is, and is not)
//
// The FTS index is derived data maintained by SQL triggers (migrations
// 000007/000010/000020; migration 000059 gave the AFTER INSERT triggers the
// same `deleted_at IS NULL` guard the AFTER UPDATE triggers already had). Its
// contract is deliberately narrower than "mirrors the base table", so a naive
// base-vs-index diff would produce constant false positives:
//
//   - The index is NOT authoritative on deletion or archive state. A
//     soft-deleted or archived base row may or may not sit in the index
//     depending on which write path touched it — the triggers now skip
//     soft-deleted rows on both insert and update, but a row archived after it
//     was indexed, or any index state left by a historical write, is still
//     tolerated. Both are acceptable: search correctness for those rows is
//     guaranteed by the outer query's own `archived` filter and GORM's
//     soft-delete scope, never by index contents
//     (controllers/contact_controller.go, the applyContactSearch subquery).
//     So this check only ever compares the index against **live**
//     (deleted_at IS NULL) base rows, and never reports a soft-deleted or
//     archived row that is present in the index.
//
// The real divergence classes, all of which a trigger-bypassing write can
// produce and none of which the contract tolerates:
//
//   - FTSDivergenceMissingFromIndex — a live base row with no index row. The
//     class that actually breaks search.
//   - FTSDivergenceOrphanInIndex — an index row whose base row does not exist
//     at all (hard-deleted). A soft-deleted base row is NOT an orphan.
//   - FTSDivergenceContentMismatch — a row present in both whose indexed
//     column values differ from the current base values. The class a
//     migration that updates a base table directly produces.
//   - FTSDivergenceScopeMismatch — a row present in both whose indexed
//     user_id differs from the base user_id. A scoping problem as well as a
//     correctness one.
const (
	FTSDivergenceMissingFromIndex = "missing_from_index"
	FTSDivergenceOrphanInIndex    = "orphan_in_index"
	FTSDivergenceContentMismatch  = "content_mismatch"
	FTSDivergenceScopeMismatch    = "scope_mismatch"
)

// FTSDivergence is one specific disagreement between an FTS index and
// canonical data: which index, which row, which direction, and (for a content
// mismatch) which columns. It never carries a field *value* — only column
// names — so it is safe to log and to surface on an admin diagnostics
// response.
type FTSDivergence struct {
	Index string `json:"index"`
	RowID int64  `json:"rowid"`
	// EntityID is set instead of RowID for entities_fts, which is keyed by the
	// entity's UUID (a rowid is not stable on a TEXT-keyed table; migration 000094).
	EntityID string   `json:"entity_id,omitempty"`
	Class    string   `json:"class"`
	Columns  []string `json:"columns,omitempty"`
}

// FTSConsistencyResult is the outcome of CheckSearchIndexConsistency.
type FTSConsistencyResult struct {
	// Divergences is the (possibly capped) list of specific disagreements,
	// ordered by index then class then rowid.
	Divergences []FTSDivergence `json:"divergences"`
	// Truncated is true when at least one (index, class) pair had more
	// divergences than the per-pair cap and Divergences holds only a sample.
	Truncated bool `json:"truncated"`
}

// Clean reports whether the index matches canonical data under the contract.
func (r FTSConsistencyResult) Clean() bool { return len(r.Divergences) == 0 }

// Summary is a short, low-cardinality description for a log line or an
// operational-check-result detail string — counts per (index, class), never a
// row id list of unbounded length.
func (r FTSConsistencyResult) Summary() string {
	if r.Clean() {
		return "search index consistent with canonical data"
	}
	counts := map[string]int{}
	order := []string{}
	for _, d := range r.Divergences {
		k := d.Index + "/" + d.Class
		if counts[k] == 0 {
			order = append(order, k)
		}
		counts[k]++
	}
	parts := make([]string, 0, len(order))
	for _, k := range order {
		parts = append(parts, fmt.Sprintf("%s=%d", k, counts[k]))
	}
	s := strings.Join(parts, " ")
	if r.Truncated {
		s += " (sampled)"
	}
	return s
}

// ftsDivergenceCapPerClass bounds how many rows of any one (index, class) pair
// CheckSearchIndexConsistency returns. A catastrophically desynchronised index
// (e.g. every row) should send the operator to a rebuild, not stream millions
// of ids through a diagnostics response.
const ftsDivergenceCapPerClass = 100

// ftsConsistencySpec describes one FTS virtual table and the base table it is
// derived from. contentCols are the columns present in BOTH that a rebuild /
// the triggers copy verbatim — compared NULL-safely with SQLite `IS NOT`.
type ftsConsistencySpec struct {
	index       string
	base        string
	contentCols []string
}

// ftsConsistencySpecs is the full set. The column lists mirror
// RebuildSearchIndex's INSERT ... SELECT and the post-000020 trigger bodies —
// if a future migration indexes a new column, add it here too.
var ftsConsistencySpecs = []ftsConsistencySpec{
	{"contacts_fts", "contacts", []string{
		"firstname", "lastname", "nickname", "email", "phone", "org",
		"addresses_flat", "phones_normalized",
	}},
	{"notes_fts", "notes", []string{"content"}},
	{"activities_fts", "activities", []string{"title", "description", "location"}},
}

// CheckSearchIndexConsistency validates all four FTS indexes against
// canonical data under the contract documented above, read-only. It is cheap —
// every query is an indexed join on the rowid/PK — so it is safe to run from
// the scheduled integrity job and from the on-demand diagnostics sweep.
func CheckSearchIndexConsistency(db *gorm.DB) (FTSConsistencyResult, error) {
	var res FTSConsistencyResult

	for _, spec := range ftsConsistencySpecs {
		// The three rowid-only classes share one shape: run a bounded query,
		// tag each returned rowid with the class.
		rowidChecks := []struct {
			class string
			query string
		}{
			{FTSDivergenceMissingFromIndex, fmt.Sprintf(
				`SELECT b.id FROM %[2]s b LEFT JOIN %[1]s f ON f.rowid = b.id
				 WHERE b.deleted_at IS NULL AND f.rowid IS NULL
				 ORDER BY b.id LIMIT ?`, spec.index, spec.base)},
			// A soft-deleted base row still exists, so it is deliberately not
			// an orphan (the contract).
			{FTSDivergenceOrphanInIndex, fmt.Sprintf(
				`SELECT f.rowid FROM %[1]s f LEFT JOIN %[2]s b ON b.id = f.rowid
				 WHERE b.id IS NULL
				 ORDER BY f.rowid LIMIT ?`, spec.index, spec.base)},
			{FTSDivergenceScopeMismatch, fmt.Sprintf(
				`SELECT f.rowid FROM %[1]s f JOIN %[2]s b ON b.id = f.rowid
				 WHERE b.deleted_at IS NULL AND f.user_id IS NOT b.user_id
				 ORDER BY f.rowid LIMIT ?`, spec.index, spec.base)},
		}
		for _, rc := range rowidChecks {
			var ids []int64
			if err := db.Raw(rc.query, ftsDivergenceCapPerClass+1).Scan(&ids).Error; err != nil {
				return res, fmt.Errorf("fts consistency (%s %s): %w", spec.index, rc.class, err)
			}
			if len(ids) > ftsDivergenceCapPerClass {
				ids, res.Truncated = ids[:ftsDivergenceCapPerClass], true
			}
			for _, id := range ids {
				res.Divergences = append(res.Divergences, FTSDivergence{Index: spec.index, RowID: id, Class: rc.class})
			}
		}

		// Content mismatch: rows present in both (with a live base row) whose
		// indexed columns differ. The query selects rowid plus one boolean
		// per column so the report can name which columns drifted, never a
		// value.
		content, capped, err := ftsContentMismatches(db, spec)
		if err != nil {
			return res, fmt.Errorf("fts consistency (%s %s): %w", spec.index, FTSDivergenceContentMismatch, err)
		}
		res.Truncated = res.Truncated || capped
		res.Divergences = append(res.Divergences, content...)
	}

	ents, capped, err := checkEntitiesFTSConsistency(db)
	if err != nil {
		return res, err
	}
	res.Truncated = res.Truncated || capped
	res.Divergences = append(res.Divergences, ents...)

	fvs, capped, err := checkFieldValuesFTSConsistency(db)
	if err != nil {
		return res, err
	}
	res.Truncated = res.Truncated || capped
	res.Divergences = append(res.Divergences, fvs...)

	return res, nil
}

// checkEntitiesFTSConsistency is the entities_fts leg of INV-D9 (issue #2472).
// Same contract as the rowid-keyed indexes, joined on entity_id: a live entity
// missing from the index, an index row whose entity does not exist at all (a
// soft-deleted entity is not an orphan), a user_id mismatch, and a name/kind
// mismatch. Read-only; never carries a value, only column names.
func checkEntitiesFTSConsistency(db *gorm.DB) ([]FTSDivergence, bool, error) {
	const index = "entities_fts"
	var out []FTSDivergence
	truncated := false
	idChecks := []struct {
		class string
		query string
	}{
		{FTSDivergenceMissingFromIndex, `SELECT b.id FROM entities b LEFT JOIN entities_fts f ON f.entity_id = b.id
			WHERE b.deleted_at IS NULL AND f.entity_id IS NULL ORDER BY b.id LIMIT ?`},
		{FTSDivergenceOrphanInIndex, `SELECT f.entity_id FROM entities_fts f LEFT JOIN entities b ON b.id = f.entity_id
			WHERE b.id IS NULL ORDER BY f.entity_id LIMIT ?`},
		{FTSDivergenceScopeMismatch, `SELECT f.entity_id FROM entities_fts f JOIN entities b ON b.id = f.entity_id
			WHERE b.deleted_at IS NULL AND f.user_id IS NOT b.user_id ORDER BY f.entity_id LIMIT ?`},
	}
	for _, c := range idChecks {
		var ids []string
		if err := db.Raw(c.query, ftsDivergenceCapPerClass+1).Scan(&ids).Error; err != nil {
			return nil, false, fmt.Errorf("fts consistency (%s %s): %w", index, c.class, err)
		}
		if len(ids) > ftsDivergenceCapPerClass {
			ids, truncated = ids[:ftsDivergenceCapPerClass], true
		}
		for _, id := range ids {
			out = append(out, FTSDivergence{Index: index, EntityID: id, Class: c.class})
		}
	}

	var rows []struct {
		EntityID string
		MName    bool
		MKind    bool
	}
	if err := db.Raw(`SELECT f.entity_id AS entity_id, (f.name IS NOT b.name) AS m_name, (f.kind IS NOT b.kind) AS m_kind
		FROM entities_fts f JOIN entities b ON b.id = f.entity_id
		WHERE b.deleted_at IS NULL AND (f.name IS NOT b.name OR f.kind IS NOT b.kind)
		ORDER BY f.entity_id LIMIT ?`, ftsDivergenceCapPerClass+1).Scan(&rows).Error; err != nil {
		return nil, false, fmt.Errorf("fts consistency (%s %s): %w", index, FTSDivergenceContentMismatch, err)
	}
	if len(rows) > ftsDivergenceCapPerClass {
		rows, truncated = rows[:ftsDivergenceCapPerClass], true
	}
	for _, r := range rows {
		var cols []string
		if r.MName {
			cols = append(cols, "name")
		}
		if r.MKind {
			cols = append(cols, "kind")
		}
		out = append(out, FTSDivergence{Index: index, EntityID: r.EntityID, Class: FTSDivergenceContentMismatch, Columns: cols})
	}
	return out, truncated, nil
}

// ftsContentMismatches runs the per-column comparison for one index and
// returns a content_mismatch divergence per drifted row, with the drifted
// column names.
func ftsContentMismatches(db *gorm.DB, spec ftsConsistencySpec) ([]FTSDivergence, bool, error) {
	selects := make([]string, len(spec.contentCols))
	predicates := make([]string, len(spec.contentCols))
	for i, col := range spec.contentCols {
		selects[i] = fmt.Sprintf("(f.%[1]s IS NOT b.%[1]s) AS m_%[1]s", col)
		predicates[i] = fmt.Sprintf("f.%[1]s IS NOT b.%[1]s", col)
	}
	query := fmt.Sprintf(
		`SELECT f.rowid AS rowid, %s
		 FROM %s f JOIN %s b ON b.id = f.rowid
		 WHERE b.deleted_at IS NULL AND (%s)
		 ORDER BY f.rowid LIMIT ?`,
		strings.Join(selects, ", "), spec.index, spec.base, strings.Join(predicates, " OR "))

	var rows []map[string]any
	if err := db.Raw(query, ftsDivergenceCapPerClass+1).Scan(&rows).Error; err != nil {
		return nil, false, err
	}

	capped := false
	if len(rows) > ftsDivergenceCapPerClass {
		rows, capped = rows[:ftsDivergenceCapPerClass], true
	}

	out := make([]FTSDivergence, 0, len(rows))
	for _, row := range rows {
		var cols []string
		for _, col := range spec.contentCols {
			// A GORM map-scan surfaces every SQLite integer (the rowid, and
			// each `x IS NOT y` 0/1 flag) as int64; a missing key or other
			// type reads as the zero value, i.e. "no mismatch".
			if flag, _ := row["m_"+col].(int64); flag != 0 {
				cols = append(cols, col)
			}
		}
		rowid, _ := row["rowid"].(int64)
		out = append(out, FTSDivergence{
			Index: spec.index, RowID: rowid, Class: FTSDivergenceContentMismatch, Columns: cols,
		})
	}
	return out, capped, nil
}

// checkFieldValuesFTSConsistency is the field_values_fts leg of INV-D9 (issue
// #3158). The canonical side is the field_values_search_source view (migration
// 000100): active definitions, non-secret, valid JSON. It reports a value the
// view yields that the index lacks (missing), an index row the view does NOT
// yield (orphan - this is the class a secret, retired or deleted value present
// in the index falls into, so it doubles as a leakage check), a user/entity/
// definition mismatch (scope), and differing indexed text (content). Read-only;
// never carries a value, only the field_values id.
func checkFieldValuesFTSConsistency(db *gorm.DB) ([]FTSDivergence, bool, error) {
	const index = "field_values_fts"
	var out []FTSDivergence
	truncated := false
	checks := []struct {
		class string
		query string
	}{
		{FTSDivergenceMissingFromIndex, `SELECT s.field_value_id FROM field_values_search_source s
			LEFT JOIN field_values_fts f ON f.rowid = s.field_value_id
			WHERE s.text IS NOT NULL AND f.rowid IS NULL ORDER BY s.field_value_id LIMIT ?`},
		{FTSDivergenceOrphanInIndex, `SELECT f.rowid FROM field_values_fts f
			LEFT JOIN field_values_search_source s ON s.field_value_id = f.rowid AND s.text IS NOT NULL
			WHERE s.field_value_id IS NULL ORDER BY f.rowid LIMIT ?`},
		{FTSDivergenceScopeMismatch, `SELECT f.rowid FROM field_values_fts f
			JOIN field_values_search_source s ON s.field_value_id = f.rowid
			WHERE f.user_id IS NOT s.user_id OR f.entity_id IS NOT s.entity_id OR f.field_definition_id IS NOT s.field_definition_id
			ORDER BY f.rowid LIMIT ?`},
		{FTSDivergenceContentMismatch, `SELECT f.rowid FROM field_values_fts f
			JOIN field_values_search_source s ON s.field_value_id = f.rowid
			WHERE f.text IS NOT s.text ORDER BY f.rowid LIMIT ?`},
	}
	for _, c := range checks {
		var ids []int64
		if err := db.Raw(c.query, ftsDivergenceCapPerClass+1).Scan(&ids).Error; err != nil {
			return nil, false, fmt.Errorf("fts consistency (%s %s): %w", index, c.class, err)
		}
		if len(ids) > ftsDivergenceCapPerClass {
			ids, truncated = ids[:ftsDivergenceCapPerClass], true
		}
		for _, id := range ids {
			d := FTSDivergence{Index: index, RowID: id, Class: c.class}
			if c.class == FTSDivergenceContentMismatch {
				d.Columns = []string{"text"}
			}
			out = append(out, d)
		}
	}
	return out, truncated, nil
}
