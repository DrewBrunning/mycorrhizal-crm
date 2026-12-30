package services

import (
	"bytes"
	"encoding/json"
	"fmt"
	"reflect"
	"sort"
	"strings"

	"mycorrhizal/contactmodel"
	"mycorrhizal/models"

	"github.com/google/uuid"
)

// cardOnlyMergeResult is the shared Card-only merge's detailed outcome. Added
// feeds the import preview diff; NotCarried feeds merge responses, import
// issues and merge notes.
type cardOnlyMergeResult struct {
	NotCarried []models.ContactMergeNotCarried
	Added      []models.ImportAddedValue
}

// MergeCardOnlyMembers merges every Card-only member of src into dst, never
// overwriting what dst already holds, and returns the source values it could
// not carry because dst has a conflicting value. Both the contact merge and
// the import/restore merge paths call this one function so their behavior
// cannot drift (#4091, #4092, #4095).
//
// Rules:
//   - Card.PersonalInfo + CRM.PersonalInfoMeta: add entries whose kind+value
//     (case-insensitive) are absent, with their metadata; for a shared entry
//     keep dst's entry with the stricter sensitivity.
//   - Card.Notes: add notes whose trimmed text is absent.
//   - Card.Keywords: case-insensitive union.
//   - Card.Anniversaries: add kinds dst lacks; same kind with a different date
//     keeps dst's and reports src's. birth/wedding stay with flat handling.
//   - Card.SpeakToAs: copy when dst has none; otherwise keep dst's and report
//     differing pronoun/grammatical-gender values.
//   - Card.Media (non-photo): add entries whose URI is absent.
//   - Passthrough.VCard: properties may repeat. For a name dst lacks, add
//     every src instance, skipping only an exact repeat (name, params, value).
//     For a name dst has, keep dst's and report each src property that none
//     of dst's instances equals in value and params. The "group" prefix
//     (item1.) is file-local, so it is ignored here.
//   - Passthrough.JSContact: add keys dst lacks; same key with a different
//     value keeps dst's and reports src's.
//   - Other Card-only collections/scalars: additive union with conflicts kept
//     on dst and reported.
//
// An added entry receives a fresh element ID when its ID is already used, and
// its PersonalInfoMeta moves to the new ID with it.
func MergeCardOnlyMembers(dst, src *models.Contact) []models.ContactMergeNotCarried {
	return mergeCardOnlyMembers(dst, src).NotCarried
}

func mergeCardOnlyMembers(dst, src *models.Contact) cardOnlyMergeResult {
	var res cardOnlyMergeResult
	if dst == nil || src == nil {
		return res
	}
	// Clone the mutable pieces so a preview can run this on a shallow copy of
	// the keeper without aliasing its slices or maps.
	dst.Card.PersonalInfo = append([]contactmodel.PersonalInfo(nil), dst.Card.PersonalInfo...)
	dst.Card.Notes = append([]contactmodel.Note(nil), dst.Card.Notes...)
	dst.Card.Keywords = append([]string(nil), dst.Card.Keywords...)
	dst.Card.Anniversaries = append([]contactmodel.Anniversary(nil), dst.Card.Anniversaries...)
	dst.Card.Media = append([]contactmodel.Resource(nil), dst.Card.Media...)
	dst.Card.Calendars = append([]contactmodel.Resource(nil), dst.Card.Calendars...)
	dst.Card.FreeBusyURLs = append([]contactmodel.Resource(nil), dst.Card.FreeBusyURLs...)
	dst.Card.SchedulingAddresses = append([]contactmodel.Resource(nil), dst.Card.SchedulingAddresses...)
	dst.Card.CryptoKeys = append([]contactmodel.Resource(nil), dst.Card.CryptoKeys...)
	dst.Card.Directories = append([]contactmodel.Resource(nil), dst.Card.Directories...)
	dst.Card.ContactURIs = append([]contactmodel.Resource(nil), dst.Card.ContactURIs...)
	dst.Card.PreferredLanguages = append([]contactmodel.LanguagePref(nil), dst.Card.PreferredLanguages...)
	dst.Card.RelatedTo = append([]contactmodel.Relation(nil), dst.Card.RelatedTo...)
	dst.Card.Members = append([]string(nil), dst.Card.Members...)
	if dst.Card.Localizations != nil {
		m := make(map[string]json.RawMessage, len(dst.Card.Localizations))
		for k, v := range dst.Card.Localizations {
			m[k] = v
		}
		dst.Card.Localizations = m
	}
	var dstMeta map[string]contactmodel.PersonalInfoMeta
	if dst.CRM.PersonalInfoMeta != nil {
		dstMeta = make(map[string]contactmodel.PersonalInfoMeta, len(dst.CRM.PersonalInfoMeta))
		for k, v := range dst.CRM.PersonalInfoMeta {
			dstMeta[k] = v
		}
	}
	dst.Passthrough.VCard = append([]contactmodel.JCardProp(nil), dst.Passthrough.VCard...)
	if dst.Passthrough.JSContact != nil {
		m := make(map[string]json.RawMessage, len(dst.Passthrough.JSContact))
		for k, v := range dst.Passthrough.JSContact {
			m[k] = v
		}
		dst.Passthrough.JSContact = m
	}

	// PersonalInfo is the only collection whose IDs key CRM metadata, so its
	// collision handling also moves the metadata entry.
	usedPI := map[string]bool{}
	for _, pi := range dst.Card.PersonalInfo {
		if pi.ID != "" {
			usedPI[pi.ID] = true
		}
	}
	var addedPI []contactmodel.PersonalInfo
	for _, srcPI := range src.Card.PersonalInfo {
		if srcPI.Kind == "" && srcPI.Value == "" {
			continue
		}
		if idx := findPersonalInfoIndex(dst.Card.PersonalInfo, srcPI); idx >= 0 {
			dstPI := dst.Card.PersonalInfo[idx]
			srcMeta, hasSrc := src.CRM.PersonalInfoMeta[srcPI.ID]
			if hasSrc {
				keeperMeta := dstMeta[dstPI.ID]
				if sensitivityRank(srcMeta.NormalizedSensitivity()) > sensitivityRank(keeperMeta.NormalizedSensitivity()) {
					if dstPI.ID == "" {
						// Metadata is keyed by ID; the keeper entry needs a stable
						// key before it can carry the stricter tier.
						dstPI.ID = newElementID()
						dst.Card.PersonalInfo[idx].ID = dstPI.ID
						usedPI[dstPI.ID] = true
					}
					keeperMeta.Sensitivity = strings.ToLower(strings.TrimSpace(srcMeta.Sensitivity))
					if dstMeta == nil {
						dstMeta = map[string]contactmodel.PersonalInfoMeta{}
					}
					dstMeta[dstPI.ID] = keeperMeta
				}
			}
			continue
		}
		entry := srcPI
		oldID := entry.ID
		if entry.ID == "" || usedPI[entry.ID] {
			entry.ID = newElementID()
		}
		usedPI[entry.ID] = true
		dst.Card.PersonalInfo = append(dst.Card.PersonalInfo, entry)
		if meta, ok := src.CRM.PersonalInfoMeta[oldID]; ok {
			if dstMeta == nil {
				dstMeta = map[string]contactmodel.PersonalInfoMeta{}
			}
			dstMeta[entry.ID] = meta
		}
		addedPI = append(addedPI, entry)
	}
	// Recorded after the loop: a later source duplicate can raise the tier of
	// an entry added above.
	for _, entry := range addedPI {
		res.addWithSensitivity(models.ImportAddedKindPersonalInfo, formatPersonalInfo(entry), dstMeta[entry.ID].Sensitivity)
	}

	// Notes: trimmed-text identity.
	seenNotes := map[string]bool{}
	for _, n := range dst.Card.Notes {
		seenNotes[strings.TrimSpace(n.Note)] = true
	}
	usedNoteIDs := map[string]bool{}
	for _, n := range dst.Card.Notes {
		if n.ID != "" {
			usedNoteIDs[n.ID] = true
		}
	}
	for _, srcNote := range src.Card.Notes {
		text := strings.TrimSpace(srcNote.Note)
		if text == "" || seenNotes[text] {
			continue
		}
		entry := srcNote
		if entry.ID != "" && usedNoteIDs[entry.ID] {
			entry.ID = newElementID()
		}
		if entry.ID != "" {
			usedNoteIDs[entry.ID] = true
		}
		seenNotes[text] = true
		dst.Card.Notes = append(dst.Card.Notes, entry)
		res.add(models.ImportAddedKindNote, formatNote(entry))
	}

	// Keywords: case-insensitive union; keeper casing wins.
	seenKeywords := map[string]bool{}
	for _, kw := range dst.Card.Keywords {
		seenKeywords[strings.ToLower(strings.TrimSpace(kw))] = true
	}
	for _, kw := range src.Card.Keywords {
		trimmed := strings.TrimSpace(kw)
		if trimmed == "" {
			continue
		}
		key := strings.ToLower(trimmed)
		if seenKeywords[key] {
			continue
		}
		seenKeywords[key] = true
		dst.Card.Keywords = append(dst.Card.Keywords, trimmed)
		res.add(models.ImportAddedKindKeyword, trimmed)
	}

	// Anniversaries other than birth/wedding (flat-field handled).
	annIndex := map[string]int{}
	for i, a := range dst.Card.Anniversaries {
		annIndex[strings.ToLower(strings.TrimSpace(a.Kind))] = i
	}
	usedAnnIDs := map[string]bool{}
	for _, a := range dst.Card.Anniversaries {
		if a.ID != "" {
			usedAnnIDs[a.ID] = true
		}
	}
	for _, srcAnn := range src.Card.Anniversaries {
		kind := strings.ToLower(strings.TrimSpace(srcAnn.Kind))
		if kind == "birth" || kind == "wedding" {
			continue
		}
		if idx, ok := annIndex[kind]; ok {
			if !anniversaryDatesEqual(dst.Card.Anniversaries[idx].Date, srcAnn.Date) {
				res.notCarried("anniversary", formatAnniversary(srcAnn))
			}
			continue
		}
		entry := srcAnn
		if entry.ID != "" && usedAnnIDs[entry.ID] {
			entry.ID = newElementID()
		}
		if entry.ID != "" {
			usedAnnIDs[entry.ID] = true
		}
		annIndex[kind] = len(dst.Card.Anniversaries)
		dst.Card.Anniversaries = append(dst.Card.Anniversaries, entry)
		res.add(models.ImportAddedKindAnniversary, formatAnniversary(entry))
	}

	// SpeakToAs: all-or-nothing when dst has none; otherwise keep dst and
	// report the differing pieces from src.
	if speakToAsEmpty(dst.Card.SpeakToAs) {
		if !speakToAsEmpty(src.Card.SpeakToAs) {
			copied := cloneSpeakToAs(src.Card.SpeakToAs)
			dst.Card.SpeakToAs = copied
			res.add(models.ImportAddedKindSpeakToAs, formatSpeakToAs(copied))
		}
	} else if !speakToAsEmpty(src.Card.SpeakToAs) {
		if !pronounsEqual(dst.Card.SpeakToAs.Pronouns, src.Card.SpeakToAs.Pronouns) && len(src.Card.SpeakToAs.Pronouns) > 0 {
			res.notCarried("pronouns", formatPronouns(src.Card.SpeakToAs.Pronouns))
		}
		if !grammaticalGendersEqual(dst.Card.SpeakToAs.GrammaticalGenders, src.Card.SpeakToAs.GrammaticalGenders) && len(src.Card.SpeakToAs.GrammaticalGenders) > 0 {
			res.notCarried("grammatical_gender", formatGrammaticalGenders(src.Card.SpeakToAs.GrammaticalGenders))
		}
	}

	// Media: non-photo entries with a new URI.
	seenMediaURI := map[string]bool{}
	usedMediaIDs := map[string]bool{}
	for _, m := range dst.Card.Media {
		seenMediaURI[m.URI] = true
		if m.ID != "" {
			usedMediaIDs[m.ID] = true
		}
	}
	for _, m := range src.Card.Media {
		if strings.EqualFold(strings.TrimSpace(m.Kind), "photo") {
			continue
		}
		if strings.TrimSpace(m.URI) == "" || seenMediaURI[m.URI] {
			continue
		}
		entry := m
		if entry.ID != "" && usedMediaIDs[entry.ID] {
			entry.ID = newElementID()
		}
		if entry.ID != "" {
			usedMediaIDs[entry.ID] = true
		}
		seenMediaURI[m.URI] = true
		dst.Card.Media = append(dst.Card.Media, entry)
		res.add(models.ImportAddedKindMedia, formatMedia(entry))
	}

	// Passthrough VCard: properties may repeat, so names are matched against
	// dst's original instances only, never the ones appended here (#4374).
	originalVCard := dst.Passthrough.VCard
	for _, srcProp := range src.Passthrough.VCard {
		name := strings.TrimSpace(srcProp.Name)
		if name == "" {
			continue
		}
		if had, equal := matchVCardProp(originalVCard, name, srcProp); had {
			if !equal {
				value := displayRawJSON(srcProp.Value)
				if len(comparableParams(srcProp.Params, false)) > 0 {
					// The params may be the only difference.
					value = formatJCardProp(srcProp)
				}
				res.notCarried("passthrough.vcard."+strings.ToUpper(name), value)
			}
			continue
		}
		if hasExactVCardProp(dst.Passthrough.VCard, name, srcProp) {
			continue
		}
		dst.Passthrough.VCard = append(dst.Passthrough.VCard, cloneJCardProp(srcProp))
		res.add(models.ImportAddedKindVCardProperty, formatJCardProp(srcProp))
	}

	// Passthrough JSContact: keyed by JSON pointer.
	srcKeys := make([]string, 0, len(src.Passthrough.JSContact))
	for k := range src.Passthrough.JSContact {
		srcKeys = append(srcKeys, k)
	}
	sort.Strings(srcKeys)
	for _, key := range srcKeys {
		raw := src.Passthrough.JSContact[key]
		if existing, ok := dst.Passthrough.JSContact[key]; ok {
			if !jsonRawEqual(existing, raw) {
				res.notCarried("passthrough.jscontact."+strings.TrimPrefix(key, "/"), displayRawJSON(raw))
			}
			continue
		}
		if dst.Passthrough.JSContact == nil {
			dst.Passthrough.JSContact = map[string]json.RawMessage{}
		}
		dst.Passthrough.JSContact[key] = cloneRawMessage(raw)
		res.add(models.ImportAddedKindJSContactProperty, key+": "+displayRawJSON(raw))
	}

	// Remaining Card-only collections and scalar metadata.
	dst.Card.Calendars = mergeResourceCollection(dst.Card.Calendars, src.Card.Calendars, models.ImportAddedKindCalendars, &res)
	dst.Card.FreeBusyURLs = mergeResourceCollection(dst.Card.FreeBusyURLs, src.Card.FreeBusyURLs, models.ImportAddedKindFreeBusyURLs, &res)
	dst.Card.SchedulingAddresses = mergeResourceCollection(dst.Card.SchedulingAddresses, src.Card.SchedulingAddresses, models.ImportAddedKindSchedulingAddresses, &res)
	dst.Card.CryptoKeys = mergeResourceCollection(dst.Card.CryptoKeys, src.Card.CryptoKeys, models.ImportAddedKindCryptoKeys, &res)
	dst.Card.Directories = mergeResourceCollection(dst.Card.Directories, src.Card.Directories, models.ImportAddedKindDirectories, &res)
	dst.Card.ContactURIs = mergeResourceCollection(dst.Card.ContactURIs, src.Card.ContactURIs, models.ImportAddedKindContactURIs, &res)
	dst.Card.PreferredLanguages = mergePreferredLanguages(dst.Card.PreferredLanguages, src.Card.PreferredLanguages, &res)
	dst.Card.RelatedTo = mergeCardRelations(dst.Card.RelatedTo, src.Card.RelatedTo, &res)
	dst.Card.Members = mergeCardMembers(dst.Card.Members, src.Card.Members, &res)
	dst.Card.Localizations = mergeLocalizations(dst.Card.Localizations, src.Card.Localizations, &res)

	if dst.Card.Kind == "" {
		dst.Card.Kind = src.Card.Kind
		if src.Card.Kind != "" {
			res.add(models.ImportAddedKindCardMetadata, "kind: "+src.Card.Kind)
		}
	} else if src.Card.Kind != "" && !strings.EqualFold(dst.Card.Kind, src.Card.Kind) {
		res.notCarried("card.kind", src.Card.Kind)
	}
	if dst.Card.Language == "" {
		dst.Card.Language = src.Card.Language
		if src.Card.Language != "" {
			res.add(models.ImportAddedKindCardMetadata, "language: "+src.Card.Language)
		}
	} else if src.Card.Language != "" && !strings.EqualFold(dst.Card.Language, src.Card.Language) {
		res.notCarried("card.language", src.Card.Language)
	}
	if dst.Card.ProdID == "" {
		dst.Card.ProdID = src.Card.ProdID
		if src.Card.ProdID != "" {
			res.add(models.ImportAddedKindCardMetadata, "prodid: "+src.Card.ProdID)
		}
	} else if src.Card.ProdID != "" && dst.Card.ProdID != src.Card.ProdID {
		res.notCarried("card.prod_id", src.Card.ProdID)
	}
	if dst.Card.Created == nil && src.Card.Created != nil {
		ts := *src.Card.Created
		dst.Card.Created = &ts
	}
	if dst.Card.Updated == nil && src.Card.Updated != nil {
		ts := *src.Card.Updated
		dst.Card.Updated = &ts
	}
	// Assign the whole envelope rather than mutating dst.CRM.PersonalInfoMeta
	// directly: the semgrep trap rule guards nested CRM field mutation (trap
	// #2), and a whole-envelope write is the documented safe shape.
	envelope := dst.CRM
	envelope.PersonalInfoMeta = dstMeta
	dst.CRM = envelope
	return res
}

func (r *cardOnlyMergeResult) add(kind, value string) {
	r.addWithSensitivity(kind, value, "")
}

func (r *cardOnlyMergeResult) addWithSensitivity(kind, value, sensitivity string) {
	if value == "" {
		return
	}
	r.Added = append(r.Added, models.ImportAddedValue{Kind: kind, Value: value, Sensitivity: sensitivity})
}

func (r *cardOnlyMergeResult) notCarried(field, value string) {
	r.NotCarried = append(r.NotCarried, models.ContactMergeNotCarried{Field: field, Value: value})
}

func newElementID() string { return uuid.NewString() }

func sensitivityRank(s string) int {
	switch strings.ToLower(strings.TrimSpace(s)) {
	case "secret":
		return 2
	case "private":
		return 1
	default:
		return 0
	}
}

func findPersonalInfoIndex(entries []contactmodel.PersonalInfo, needle contactmodel.PersonalInfo) int {
	for i, entry := range entries {
		if strings.EqualFold(strings.TrimSpace(entry.Kind), strings.TrimSpace(needle.Kind)) &&
			strings.EqualFold(strings.TrimSpace(entry.Value), strings.TrimSpace(needle.Value)) {
			return i
		}
	}
	return -1
}

func anniversaryDatesEqual(a, b contactmodel.AnniversaryDate) bool {
	if a.Timestamp != nil || b.Timestamp != nil {
		if a.Timestamp == nil || b.Timestamp == nil {
			return false
		}
		return *a.Timestamp == *b.Timestamp
	}
	if a.Partial == nil || b.Partial == nil {
		return a.Partial == nil && b.Partial == nil
	}
	return intPtrEqual(a.Partial.Year, b.Partial.Year) &&
		intPtrEqual(a.Partial.Month, b.Partial.Month) &&
		intPtrEqual(a.Partial.Day, b.Partial.Day) &&
		a.Partial.CalendarScale == b.Partial.CalendarScale
}

func intPtrEqual(a, b *int) bool {
	if a == nil || b == nil {
		return a == nil && b == nil
	}
	return *a == *b
}

func speakToAsEmpty(s *contactmodel.SpeakToAs) bool {
	return s == nil || (len(s.GrammaticalGenders) == 0 && len(s.Pronouns) == 0)
}

func cloneSpeakToAs(s *contactmodel.SpeakToAs) *contactmodel.SpeakToAs {
	if s == nil {
		return nil
	}
	out := *s
	out.GrammaticalGenders = append([]contactmodel.GrammaticalGender(nil), s.GrammaticalGenders...)
	out.Pronouns = append([]contactmodel.Pronouns(nil), s.Pronouns...)
	for i := range out.Pronouns {
		out.Pronouns[i].Contexts = append([]string(nil), s.Pronouns[i].Contexts...)
	}
	for i := range out.GrammaticalGenders {
		out.GrammaticalGenders[i] = s.GrammaticalGenders[i]
	}
	return &out
}

func pronounsEqual(a, b []contactmodel.Pronouns) bool {
	if len(a) != len(b) {
		return false
	}
	for i := range a {
		if a[i].Pronouns != b[i].Pronouns || !intPtrEqual(a[i].Pref, b[i].Pref) || !stringSlicesEqual(a[i].Contexts, b[i].Contexts) {
			return false
		}
	}
	return true
}

func grammaticalGendersEqual(a, b []contactmodel.GrammaticalGender) bool {
	if len(a) != len(b) {
		return false
	}
	for i := range a {
		if !strings.EqualFold(a[i].Value, b[i].Value) || !strings.EqualFold(a[i].Language, b[i].Language) {
			return false
		}
	}
	return true
}

func stringSlicesEqual(a, b []string) bool {
	if len(a) != len(b) {
		return false
	}
	for i := range a {
		if a[i] != b[i] {
			return false
		}
	}
	return true
}

// matchVCardProp reports whether props has any instance of name, and whether
// one of those instances equals needle in value and params, group aside.
func matchVCardProp(props []contactmodel.JCardProp, name string, needle contactmodel.JCardProp) (had, equal bool) {
	params := comparableParams(needle.Params, false)
	for _, prop := range props {
		if !strings.EqualFold(strings.TrimSpace(prop.Name), name) {
			continue
		}
		had = true
		if jsonRawEqual(prop.Value, needle.Value) && reflect.DeepEqual(comparableParams(prop.Params, false), params) {
			return had, true
		}
	}
	return had, false
}

// hasExactVCardProp reports whether props already holds needle: same name,
// params (nil and empty alike) and value.
func hasExactVCardProp(props []contactmodel.JCardProp, name string, needle contactmodel.JCardProp) bool {
	for _, prop := range props {
		if strings.EqualFold(strings.TrimSpace(prop.Name), name) &&
			reflect.DeepEqual(comparableParams(prop.Params, true), comparableParams(needle.Params, true)) &&
			jsonRawEqual(prop.Value, needle.Value) {
			return true
		}
	}
	return false
}

// comparableParams renders each param as its list of values. A single value is
// a string from one parser, a []string from another and a []any once it has
// been stored and read back.
func comparableParams(params map[string]any, withGroup bool) map[string][]string {
	out := make(map[string][]string, len(params))
	for k, v := range params {
		if k == "group" && !withGroup {
			continue
		}
		switch t := v.(type) {
		case []string:
			out[k] = append([]string(nil), t...)
		case []any:
			for _, item := range t {
				out[k] = append(out[k], fmt.Sprint(item))
			}
		default:
			out[k] = []string{fmt.Sprint(t)}
		}
	}
	return out
}

func cloneJCardProp(p contactmodel.JCardProp) contactmodel.JCardProp {
	out := p
	out.Value = cloneRawMessage(p.Value)
	if p.Params != nil {
		out.Params = make(map[string]any, len(p.Params))
		for k, v := range p.Params {
			out.Params[k] = v
		}
	}
	return out
}

func cloneRawMessage(raw json.RawMessage) json.RawMessage {
	if raw == nil {
		return nil
	}
	return append(json.RawMessage(nil), raw...)
}

func jsonRawEqual(a, b json.RawMessage) bool {
	if len(a) == 0 || len(b) == 0 {
		return len(a) == len(b)
	}
	var av, bv any
	if json.Unmarshal(a, &av) == nil && json.Unmarshal(b, &bv) == nil {
		return reflect.DeepEqual(av, bv)
	}
	var ca, cb bytes.Buffer
	if json.Compact(&ca, a) == nil && json.Compact(&cb, b) == nil {
		return bytes.Equal(ca.Bytes(), cb.Bytes())
	}
	return bytes.Equal(a, b)
}

func displayRawJSON(raw json.RawMessage) string {
	if len(raw) == 0 {
		return ""
	}
	var s string
	if json.Unmarshal(raw, &s) == nil {
		return s
	}
	var buf bytes.Buffer
	if json.Compact(&buf, raw) == nil {
		return buf.String()
	}
	return string(raw)
}

func formatPersonalInfo(pi contactmodel.PersonalInfo) string {
	kind := strings.TrimSpace(pi.Kind)
	value := strings.TrimSpace(pi.Value)
	if kind == "" {
		return value
	}
	return kind + ": " + value
}

func formatNote(n contactmodel.Note) string {
	return strings.TrimSpace(n.Note)
}

func formatPartialDate(p *contactmodel.PartialDate) string {
	if p == nil {
		return ""
	}
	year := "----"
	if p.Year != nil {
		year = fmt.Sprintf("%04d", *p.Year)
	}
	month := "--"
	if p.Month != nil {
		month = fmt.Sprintf("%02d", *p.Month)
	}
	day := "--"
	if p.Day != nil {
		day = fmt.Sprintf("%02d", *p.Day)
	}
	return year + "-" + month + "-" + day
}

func formatAnniversary(a contactmodel.Anniversary) string {
	date := ""
	if a.Date.Timestamp != nil {
		date = *a.Date.Timestamp
	} else if a.Date.Partial != nil {
		date = formatPartialDate(a.Date.Partial)
	}
	if date == "" {
		return strings.TrimSpace(a.Kind)
	}
	return strings.TrimSpace(a.Kind) + " " + date
}

func formatPronouns(ps []contactmodel.Pronouns) string {
	parts := make([]string, 0, len(ps))
	for _, p := range ps {
		if v := strings.TrimSpace(p.Pronouns); v != "" {
			parts = append(parts, v)
		}
	}
	return strings.Join(parts, ", ")
}

func formatGrammaticalGenders(gs []contactmodel.GrammaticalGender) string {
	parts := make([]string, 0, len(gs))
	for _, g := range gs {
		v := strings.TrimSpace(g.Value)
		if l := strings.TrimSpace(g.Language); l != "" {
			v += " (" + l + ")"
		}
		parts = append(parts, v)
	}
	return strings.Join(parts, ", ")
}

func formatSpeakToAs(s *contactmodel.SpeakToAs) string {
	if s == nil {
		return ""
	}
	var parts []string
	if p := formatPronouns(s.Pronouns); p != "" {
		parts = append(parts, "pronouns: "+p)
	}
	if g := formatGrammaticalGenders(s.GrammaticalGenders); g != "" {
		parts = append(parts, "grammatical gender: "+g)
	}
	return strings.Join(parts, "; ")
}

func formatMedia(m contactmodel.Resource) string {
	if strings.TrimSpace(m.Kind) == "" {
		return m.URI
	}
	return strings.TrimSpace(m.Kind) + ": " + m.URI
}

// formatJCardProp renders "NAME;PARAM=a,b: value". The file-local group is
// left out.
func formatJCardProp(p contactmodel.JCardProp) string {
	params := comparableParams(p.Params, false)
	keys := make([]string, 0, len(params))
	for k := range params {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	name := strings.ToUpper(strings.TrimSpace(p.Name))
	for _, k := range keys {
		name += ";" + strings.ToUpper(k) + "=" + strings.Join(params[k], ",")
	}
	return name + ": " + displayRawJSON(p.Value)
}

func mergeResourceCollection(dst, src []contactmodel.Resource, field string, res *cardOnlyMergeResult) []contactmodel.Resource {
	usedIDs := map[string]bool{}
	byKey := map[string]int{}
	keyOf := func(r contactmodel.Resource) string {
		return strings.ToLower(strings.TrimSpace(r.Kind)) + "|" + strings.TrimSpace(r.URI)
	}
	for i, r := range dst {
		byKey[keyOf(r)] = i
		if r.ID != "" {
			usedIDs[r.ID] = true
		}
	}
	for _, r := range src {
		key := keyOf(r)
		if idx, ok := byKey[key]; ok {
			if !resourceEqual(dst[idx], r) {
				res.notCarried(field, formatMedia(r))
			}
			continue
		}
		entry := r
		if entry.ID != "" && usedIDs[entry.ID] {
			entry.ID = newElementID()
		}
		if entry.ID != "" {
			usedIDs[entry.ID] = true
		}
		byKey[key] = len(dst)
		dst = append(dst, entry)
		res.add(field, formatMedia(entry))
	}
	return dst
}

func resourceEqual(a, b contactmodel.Resource) bool {
	a.ID, b.ID = "", ""
	return reflect.DeepEqual(a, b)
}

func mergePreferredLanguages(dst, src []contactmodel.LanguagePref, res *cardOnlyMergeResult) []contactmodel.LanguagePref {
	usedIDs := map[string]bool{}
	byLang := map[string]int{}
	for i, l := range dst {
		byLang[strings.ToLower(strings.TrimSpace(l.Language))] = i
		if l.ID != "" {
			usedIDs[l.ID] = true
		}
	}
	for _, l := range src {
		key := strings.ToLower(strings.TrimSpace(l.Language))
		if key == "" {
			continue
		}
		if idx, ok := byLang[key]; ok {
			if !languagePrefEqual(dst[idx], l) {
				res.notCarried("preferred_languages", l.Language)
			}
			continue
		}
		entry := l
		if entry.ID != "" && usedIDs[entry.ID] {
			entry.ID = newElementID()
		}
		if entry.ID != "" {
			usedIDs[entry.ID] = true
		}
		byLang[key] = len(dst)
		dst = append(dst, entry)
		res.add(models.ImportAddedKindPreferredLanguages, entry.Language)
	}
	return dst
}

func languagePrefEqual(a, b contactmodel.LanguagePref) bool {
	a.ID, b.ID = "", ""
	return reflect.DeepEqual(a, b)
}

func mergeCardRelations(dst, src []contactmodel.Relation, res *cardOnlyMergeResult) []contactmodel.Relation {
	indexByTarget := map[string]int{}
	for i, rel := range dst {
		indexByTarget[strings.ToLower(strings.TrimSpace(rel.Target))] = i
	}
	for _, srcRel := range src {
		target := strings.TrimSpace(srcRel.Target)
		if target == "" {
			continue
		}
		targetKey := strings.ToLower(target)
		idx, ok := indexByTarget[targetKey]
		if !ok {
			entry := srcRel
			entry.Relations = append([]string(nil), srcRel.Relations...)
			indexByTarget[targetKey] = len(dst)
			dst = append(dst, entry)
			res.add(models.ImportAddedKindRelatedTo, target)
			continue
		}
		existing := dst[idx]
		seen := map[string]bool{}
		for _, tag := range existing.Relations {
			seen[strings.ToLower(strings.TrimSpace(tag))] = true
		}
		merged := append([]string(nil), existing.Relations...)
		added := false
		for _, tag := range srcRel.Relations {
			key := strings.ToLower(strings.TrimSpace(tag))
			if key == "" || seen[key] {
				continue
			}
			seen[key] = true
			merged = append(merged, tag)
			added = true
		}
		if added {
			existing.Relations = merged
			dst[idx] = existing
			res.add(models.ImportAddedKindRelatedTo, target)
		}
	}
	return dst
}

func mergeCardMembers(dst, src []string, res *cardOnlyMergeResult) []string {
	seen := map[string]bool{}
	for _, m := range dst {
		seen[strings.ToLower(strings.TrimSpace(m))] = true
	}
	for _, m := range src {
		trimmed := strings.TrimSpace(m)
		if trimmed == "" {
			continue
		}
		key := strings.ToLower(trimmed)
		if seen[key] {
			continue
		}
		seen[key] = true
		dst = append(dst, trimmed)
		res.add(models.ImportAddedKindMembers, trimmed)
	}
	return dst
}

func mergeLocalizations(dst, src map[string]json.RawMessage, res *cardOnlyMergeResult) map[string]json.RawMessage {
	keys := make([]string, 0, len(src))
	for k := range src {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	for _, key := range keys {
		raw := src[key]
		if existing, ok := dst[key]; ok {
			if !jsonRawEqual(existing, raw) {
				res.notCarried("localizations"+key, displayRawJSON(raw))
			}
			continue
		}
		if dst == nil {
			dst = map[string]json.RawMessage{}
		}
		dst[key] = cloneRawMessage(raw)
		res.add(models.ImportAddedKindLocalizations, key+": "+displayRawJSON(raw))
	}
	return dst
}
