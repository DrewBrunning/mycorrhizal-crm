package contactmarkdown

import (
	"fmt"
	"sort"
	"strconv"
	"strings"
	"time"

	"mycorrhizal/contactmodel"
	"mycorrhizal/i18n"
)

type renderer struct {
	lang string
	out  strings.Builder
}

func (r *renderer) t(key string, params ...map[string]string) string {
	return i18n.T(r.lang, "contactMarkdown."+key, params...)
}

// Render returns the Markdown document for d in the reader's language. The
// output is deterministic: no clock, no map-order, no internal identifiers.
func Render(d Document, lang string) string {
	_ = i18n.Init()
	r := &renderer{lang: lang}

	name := strings.TrimSpace(d.DisplayName)
	if name == "" {
		name = r.t("unnamed")
	}
	r.out.WriteString("# " + leadInline(name) + "\n")

	if status := r.status(d); status != "" {
		r.out.WriteString("\n- **" + r.t("statusLabel") + ":** " + status + "\n")
	}

	r.names(d)
	r.contactMethods(d.Card)
	r.addresses(d.Card)
	r.work(d.Card)
	r.entities(d.Entities)
	r.dates(d.Card)
	r.profile(d)
	r.interests(d.Card)
	r.customFields(d.CustomFields)
	r.relations(d)
	r.timeline(d)
	r.reminders(d.Reminders)
	r.cadence(d.Cadence)
	r.preferences(d.Preferences)
	r.gifts(d.Gifts)
	r.occasions(d.Occasions)
	r.attachments(d.Attachments)

	return r.out.String()
}

// section writes a "## title" heading followed by the bullet lines, or
// nothing when there are no lines (no empty sections).
func (r *renderer) section(titleKey string, lines []string) {
	r.sectionTitled(r.t(titleKey), lines)
}

func (r *renderer) sectionTitled(title string, lines []string) {
	if len(lines) == 0 {
		return
	}
	r.out.WriteString("\n## " + inline(title) + "\n\n")
	r.out.WriteString(strings.Join(lines, "\n") + "\n")
}

// kv renders "- **Label:** value" and skips an empty value.
func (r *renderer) kv(label, value string) string {
	if strings.TrimSpace(value) == "" {
		return ""
	}
	return "- **" + label + ":** " + value
}

func compact(lines []string) []string {
	out := lines[:0:0]
	for _, l := range lines {
		if l != "" {
			out = append(out, l)
		}
	}
	return out
}

func (r *renderer) status(d Document) string {
	var s []string
	if d.IsMe {
		s = append(s, r.t("status.me"))
	}
	if d.IsFavourite {
		s = append(s, r.t("status.favourite"))
	}
	if d.IsArchived {
		s = append(s, r.t("status.archived"))
	}
	if d.Card.IsDeceased() {
		s = append(s, r.t("status.deceased"))
	}
	return strings.Join(s, ", ")
}

func (r *renderer) names(d Document) {
	var lines []string
	if n := d.Card.Name; n != nil {
		// Given + family name alone only restate the title line, so the
		// breakdown appears when it adds something: another component, a
		// differing full name, or nicknames.
		extra := false
		for _, c := range n.Components {
			if c.Kind != "given" && c.Kind != "surname" && c.Kind != "separator" && strings.TrimSpace(c.Value) != "" {
				extra = true
			}
		}
		full := strings.TrimSpace(n.Full)
		differs := full != "" && full != strings.TrimSpace(d.DisplayName)
		if extra || differs || len(d.Card.Nicknames) > 0 {
			for _, c := range n.Components {
				if c.Kind == "separator" || strings.TrimSpace(c.Value) == "" {
					continue
				}
				label := r.t("name." + c.Kind)
				if strings.HasPrefix(label, "contactMarkdown.") {
					label = r.t("name.other")
				}
				lines = append(lines, r.kv(label, inline(c.Value)))
			}
			if differs {
				lines = append(lines, r.kv(r.t("name.full"), inline(full)))
			}
		}
	}
	for _, nn := range d.Card.Nicknames {
		lines = append(lines, r.kv(r.t("name.nickname"), withContexts(r, inline(nn.Name), nn.Contexts)))
	}
	r.section("section.names", compact(lines))
}

func withContexts(r *renderer, text string, contexts []string) string {
	if len(contexts) == 0 {
		return text
	}
	parts := make([]string, 0, len(contexts))
	for _, c := range contexts {
		parts = append(parts, r.context(c))
	}
	return text + " (" + strings.Join(parts, ", ") + ")"
}

func (r *renderer) context(c string) string {
	label := r.t("context." + c)
	if strings.HasPrefix(label, "contactMarkdown.") {
		return inline(c)
	}
	return label
}

func (r *renderer) contactMethods(card contactmodel.Card) {
	var lines []string
	for _, e := range card.Emails {
		lines = append(lines, r.methodLine(r.t("method.email"), e.Address, e.Label, e.Contexts))
	}
	for _, p := range card.Phones {
		lines = append(lines, r.methodLine(r.t("method.phone"), p.Number, p.Label, p.Contexts))
	}
	online := func(kind string, list []contactmodel.OnlineService) {
		for _, o := range list {
			value := o.URI
			if value == "" {
				value = o.User
			}
			label := kind
			if o.Service != "" {
				label = o.Service
			}
			lines = append(lines, r.methodLine(label, value, o.Label, o.Contexts))
		}
	}
	online(r.t("method.messaging"), card.ImppAddresses)
	online(r.t("method.social"), card.SocialProfiles)
	online(r.t("method.online"), card.OtherOnlineServices)
	for _, l := range card.Links {
		lines = append(lines, r.methodLine(r.t("method.link"), l.URI, l.Label, l.Contexts))
	}
	r.section("section.contactMethods", compact(lines))
}

func (r *renderer) methodLine(kind, value, label string, contexts []string) string {
	if strings.TrimSpace(value) == "" {
		return ""
	}
	text := inline(value)
	var extra []string
	if label != "" {
		extra = append(extra, inline(label))
	}
	for _, c := range contexts {
		extra = append(extra, r.context(c))
	}
	if len(extra) > 0 {
		text += " (" + strings.Join(extra, ", ") + ")"
	}
	return "- **" + inline(kind) + ":** " + text
}

// addressText returns the single-line form of an address: the free-form
// label when present, otherwise the components in the order stored.
func addressText(a contactmodel.Address) string {
	if full := strings.TrimSpace(a.Full); full != "" {
		return full
	}
	var parts []string
	for _, c := range a.Components {
		if c.Kind == "separator" {
			continue
		}
		if v := strings.TrimSpace(c.Value); v != "" {
			parts = append(parts, v)
		}
	}
	return strings.Join(parts, ", ")
}

func (r *renderer) addresses(card contactmodel.Card) {
	var lines []string
	for _, a := range card.Addresses {
		if strings.HasPrefix(a.ID, contactmodel.EntityProjectionIDPrefix) {
			continue // a linked place; rendered with its role under Places
		}
		text := addressText(a)
		if text == "" {
			continue
		}
		lines = append(lines, "- "+withContexts(r, leadInline(text), a.Contexts))
	}
	r.section("section.addresses", lines)
}

func (r *renderer) work(card contactmodel.Card) {
	var lines []string
	orgName := map[string]string{}
	for _, o := range card.Organizations {
		if strings.HasPrefix(o.ID, contactmodel.EntityProjectionIDPrefix) {
			continue
		}
		orgName[o.ID] = o.Name
		text := strings.TrimSpace(o.Name)
		for _, u := range o.Units {
			if v := strings.TrimSpace(u.Name); v != "" {
				text += " / " + v
			}
		}
		if strings.TrimSpace(text) != "" {
			lines = append(lines, "- "+leadInline(text))
		}
	}
	for _, t := range card.Titles {
		if strings.TrimSpace(t.Name) == "" {
			continue
		}
		label := r.t("work.title")
		if t.Kind == "role" {
			label = r.t("work.role")
		}
		lines = append(lines, r.kv(label, inline(t.Name)))
	}
	r.section("section.work", lines)
}

var entitySectionKeys = []struct{ kind, key string }{
	{"organisation", "section.organisations"},
	{"place", "section.places"},
	{"pet", "section.pets"},
}

func (r *renderer) entities(links []EntityLink) {
	for _, group := range entitySectionKeys {
		var lines []string
		for _, e := range links {
			if e.Kind != group.kind {
				continue
			}
			lines = append(lines, r.entityLines(e)...)
		}
		r.section(group.key, lines)
	}
}

func (r *renderer) entityLines(e EntityLink) []string {
	head := "- **" + inline(e.Name) + "**"
	var meta []string
	if e.Role != "" {
		meta = append(meta, inline(e.Role))
	}
	if e.IsPrimary {
		meta = append(meta, r.t("entity.primary"))
	}
	if p := r.period(e.Period); p != "" {
		meta = append(meta, p)
	}
	if len(meta) > 0 {
		head += " — " + strings.Join(meta, ", ")
	}
	lines := []string{head}
	for _, d := range e.Details {
		if strings.TrimSpace(d.Value) == "" {
			continue
		}
		lines = append(lines, "  - "+r.t(d.Key)+": "+inline(d.Value))
	}
	if strings.TrimSpace(e.Notes) != "" {
		lines = append(lines, "  - "+r.t("notes")+": "+block(e.Notes))
	}
	return lines
}

func (r *renderer) period(p *contactmodel.TemporalRange) string {
	if p == nil {
		return ""
	}
	return rangeText(p.Start, p.End)
}

func rangeText(start, end *contactmodel.PartialDate) string {
	s, e := partialText(start), partialText(end)
	switch {
	case s == "" && e == "":
		return ""
	case e == "":
		return s + " –"
	case s == "":
		return "– " + e
	}
	return s + " – " + e
}

// partialText keeps the precision the date is known to: YYYY-MM-DD,
// YYYY-MM, YYYY, or the year-less truncated forms --MM-DD, --MM, ---DD. It
// never invents a missing component.
func partialText(p *contactmodel.PartialDate) string {
	if p == nil {
		return ""
	}
	has := func(v *int) bool { return v != nil && *v > 0 }
	switch {
	case has(p.Year) && has(p.Month) && has(p.Day):
		return fmt.Sprintf("%04d-%02d-%02d", *p.Year, *p.Month, *p.Day)
	case has(p.Year) && has(p.Month):
		return fmt.Sprintf("%04d-%02d", *p.Year, *p.Month)
	case has(p.Year) && has(p.Day):
		return fmt.Sprintf("%04d-??-%02d", *p.Year, *p.Day)
	case has(p.Year):
		return fmt.Sprintf("%04d", *p.Year)
	case has(p.Month) && has(p.Day):
		return fmt.Sprintf("--%02d-%02d", *p.Month, *p.Day)
	case has(p.Month):
		return fmt.Sprintf("--%02d", *p.Month)
	case has(p.Day):
		return fmt.Sprintf("---%02d", *p.Day)
	}
	return ""
}

func dateText(t time.Time) string { return t.UTC().Format("2006-01-02") }

func (r *renderer) dates(card contactmodel.Card) {
	var lines []string
	for _, a := range card.Anniversaries {
		var text string
		switch {
		case a.Date.Partial != nil:
			text = partialText(a.Date.Partial)
		case a.Date.Timestamp != nil:
			if ts, err := time.Parse(time.RFC3339, *a.Date.Timestamp); err == nil {
				text = dateText(ts)
			}
		}
		if text == "" {
			continue
		}
		label := r.t("anniversary." + a.Kind)
		if strings.HasPrefix(label, "contactMarkdown.") {
			label = r.t("anniversary.other")
		}
		lines = append(lines, r.kv(label, text))
	}
	r.section("section.dates", lines)
}

func (r *renderer) profile(d Document) {
	var lines []string
	env := d.Envelope
	lines = append(lines, r.kv(r.t("profile.gender"), inline(env.Gender)))
	if s := d.Card.SpeakToAs; s != nil {
		var pronouns []string
		for _, p := range s.Pronouns {
			if strings.TrimSpace(p.Pronouns) != "" {
				pronouns = append(pronouns, inline(p.Pronouns))
			}
		}
		lines = append(lines, r.kv(r.t("profile.pronouns"), strings.Join(pronouns, ", ")))
	}
	var langs []string
	for _, l := range d.Card.PreferredLanguages {
		if strings.TrimSpace(l.Language) != "" {
			langs = append(langs, inline(l.Language))
		}
	}
	lines = append(lines, r.kv(r.t("profile.languages"), strings.Join(langs, ", ")))
	if strings.TrimSpace(env.HowWeMet) != "" {
		lines = append(lines, r.kv(r.t("profile.howWeMet"), block(env.HowWeMet)))
	}
	if strings.TrimSpace(env.WorkInformation) != "" {
		lines = append(lines, r.kv(r.t("profile.workInformation"), block(env.WorkInformation)))
	}
	if strings.TrimSpace(env.ContactInformation) != "" {
		lines = append(lines, r.kv(r.t("profile.contactInformation"), block(env.ContactInformation)))
	}
	lines = append(lines, r.kv(r.t("profile.circles"), joinInline(d.Circles)))
	lines = append(lines, r.kv(r.t("profile.tags"), joinInline(d.Tags)))
	// Tags are projected into Card.Keywords; list only the keywords that
	// are not already shown as tags.
	var keywords []string
	for _, k := range d.Card.Keywords {
		if !containsString(d.Tags, k) {
			keywords = append(keywords, k)
		}
	}
	lines = append(lines, r.kv(r.t("profile.keywords"), joinInline(keywords)))
	for _, n := range d.Card.Notes {
		if strings.TrimSpace(n.Note) != "" {
			lines = append(lines, r.kv(r.t("notes"), block(n.Note)))
		}
	}
	r.section("section.profile", compact(lines))
}

func joinInline(items []string) string {
	parts := make([]string, 0, len(items))
	for _, i := range items {
		if strings.TrimSpace(i) != "" {
			parts = append(parts, inline(i))
		}
	}
	return strings.Join(parts, ", ")
}

func (r *renderer) interests(card contactmodel.Card) {
	var lines []string
	for _, p := range card.PersonalInfo {
		if strings.TrimSpace(p.Value) == "" {
			continue
		}
		label := r.t("interest." + p.Kind)
		if strings.HasPrefix(label, "contactMarkdown.") {
			label = r.t("interest.other")
		}
		text := inline(p.Value)
		if p.Level != "" {
			text += " (" + r.level(p.Level) + ")"
		}
		lines = append(lines, r.kv(label, text))
	}
	r.section("section.interests", lines)
}

func (r *renderer) level(l string) string {
	label := r.t("level." + l)
	if strings.HasPrefix(label, "contactMarkdown.") {
		return inline(l)
	}
	return label
}

func (r *renderer) customFields(fields []CustomField) {
	if len(fields) == 0 {
		return
	}
	var ungrouped []string
	var groupOrder []string
	groups := map[string][]string{}
	for _, f := range fields {
		var vals []string
		for _, v := range f.Values {
			if strings.TrimSpace(v) != "" {
				vals = append(vals, block(v))
			}
		}
		if len(vals) == 0 {
			continue
		}
		line := "- **" + inline(f.Label) + ":** " + strings.Join(vals, ", ")
		if f.Group == "" {
			ungrouped = append(ungrouped, line)
			continue
		}
		if _, ok := groups[f.Group]; !ok {
			groupOrder = append(groupOrder, f.Group)
		}
		groups[f.Group] = append(groups[f.Group], line)
	}
	if len(ungrouped) == 0 && len(groupOrder) == 0 {
		return
	}
	r.out.WriteString("\n## " + r.t("section.customFields") + "\n")
	if len(ungrouped) > 0 {
		r.out.WriteString("\n" + strings.Join(ungrouped, "\n") + "\n")
	}
	for _, g := range groupOrder {
		r.out.WriteString("\n### " + leadInline(g) + "\n\n" + strings.Join(groups[g], "\n") + "\n")
	}
}

func (r *renderer) relations(d Document) {
	var lines []string
	for _, rel := range d.Relations {
		arrow := "→"
		if !rel.Directional {
			arrow = "↔"
		}
		token := strings.ReplaceAll(rel.Type, "_", " ")
		line := fmt.Sprintf("- %s %s %s %s %s", leadInline(rel.Source), arrow, inline(token), arrow, inline(rel.Target))
		if p := rangeText(rel.Start, rel.End); p != "" {
			line += " (" + p + ")"
		}
		lines = append(lines, line)
	}
	r.section("section.relationships", lines)
}

type timelineEntry struct {
	sortKey time.Time
	dated   bool
	text    string
}

func (r *renderer) timeline(d Document) {
	var items []timelineEntry
	for _, n := range d.Notes {
		items = append(items, timelineEntry{n.Date, true,
			fmt.Sprintf("- **%s** · %s: %s", dateText(n.Date), r.t("timeline.note"), block(n.Content))})
	}
	for _, a := range d.Activities {
		head := fmt.Sprintf("- **%s", dateText(a.Date))
		if a.EndDate != nil && dateText(*a.EndDate) != dateText(a.Date) {
			head += " – " + dateText(*a.EndDate)
		}
		head += "** · " + r.t("timeline.activity") + ": " + inline(a.Title)
		if a.Type != "" {
			head += " (" + inline(a.Type) + ")"
		}
		lines := []string{head}
		if a.Location != "" {
			lines = append(lines, "  - "+r.t("timeline.location")+": "+inline(a.Location))
		}
		if len(a.With) > 0 {
			lines = append(lines, "  - "+r.t("timeline.with")+": "+joinInline(a.With))
		}
		if strings.TrimSpace(a.Description) != "" {
			lines = append(lines, "  - "+blockLead(a.Description))
		}
		items = append(items, timelineEntry{a.Date, true, strings.Join(lines, "\n")})
	}
	for _, e := range d.LifeEvents {
		when := rangeText(e.Date, e.EndDate)
		if e.Date != nil && e.EndDate == nil {
			when = partialText(e.Date)
		}
		title := e.Type
		if title == "" {
			title = e.Category
		}
		head := "- "
		if when != "" {
			head += "**" + when + "** · "
		}
		head += r.t("timeline.lifeEvent")
		if strings.TrimSpace(title) != "" {
			head += ": " + inline(strings.ReplaceAll(title, "_", " "))
		}
		lines := []string{head}
		if len(e.Related) > 0 {
			lines = append(lines, "  - "+r.t("timeline.with")+": "+joinInline(e.Related))
		}
		if strings.TrimSpace(e.Description) != "" {
			lines = append(lines, "  - "+blockLead(e.Description))
		}
		key, dated := partialSortKey(e.Date)
		items = append(items, timelineEntry{key, dated, strings.Join(lines, "\n")})
	}
	sort.SliceStable(items, func(i, j int) bool {
		a, b := items[i], items[j]
		if a.dated != b.dated {
			return a.dated
		}
		return a.sortKey.After(b.sortKey)
	})
	lines := make([]string, 0, len(items))
	for _, it := range items {
		lines = append(lines, it.text)
	}
	r.section("section.timeline", lines)
}

func partialSortKey(p *contactmodel.PartialDate) (time.Time, bool) {
	if p == nil || p.Year == nil || *p.Year <= 0 {
		return time.Time{}, false
	}
	m, d := 1, 1
	if p.Month != nil && *p.Month > 0 {
		m = *p.Month
	}
	if p.Day != nil && *p.Day > 0 {
		d = *p.Day
	}
	return time.Date(*p.Year, time.Month(m), d, 0, 0, 0, 0, time.UTC), true
}

func (r *renderer) reminders(list []Reminder) {
	var lines []string
	for _, rm := range list {
		line := fmt.Sprintf("- **%s** · %s", dateText(rm.At), inline(rm.Message))
		var extra []string
		if rm.Recurrence != "" && rm.Recurrence != "once" {
			label := r.t("recurrence." + rm.Recurrence)
			if strings.HasPrefix(label, "contactMarkdown.") {
				label = inline(rm.Recurrence)
			}
			extra = append(extra, label)
		}
		if rm.Completed {
			extra = append(extra, r.t("reminder.completed"))
		}
		if len(extra) > 0 {
			line += " (" + strings.Join(extra, ", ") + ")"
		}
		lines = append(lines, line)
	}
	r.section("section.reminders", lines)
}

func (r *renderer) cadence(c *Cadence) {
	if c == nil || c.IntervalDays <= 0 {
		return
	}
	key := "cadence.every_other"
	if c.IntervalDays == 1 {
		key = "cadence.every_one"
	}
	lines := []string{"- " + r.t(key, map[string]string{"days": strconv.Itoa(c.IntervalDays)})}
	if len(c.QualifyingTypes) > 0 {
		lines = append(lines, r.kv(r.t("cadence.qualifying"), joinInline(c.QualifyingTypes)))
	}
	r.section("section.cadence", lines)
}

func (r *renderer) preferences(list []Preference) {
	var lines []string
	for _, p := range list {
		if strings.TrimSpace(p.Value) == "" {
			continue
		}
		label := p.Category
		if p.Key != "" {
			label += " / " + p.Key
		}
		text := inline(p.Value)
		if p.Level != "" {
			text += " (" + r.level(p.Level) + ")"
		}
		line := "- **" + inline(strings.ReplaceAll(label, "_", " ")) + ":** " + text
		if strings.TrimSpace(p.Notes) != "" {
			line += " — " + block(p.Notes)
		}
		lines = append(lines, line)
	}
	r.section("section.preferences", lines)
}

func (r *renderer) gifts(list []Gift) {
	var lines []string
	for _, g := range list {
		if strings.TrimSpace(g.Description) == "" {
			continue
		}
		status := r.t("gift." + g.Status)
		if strings.HasPrefix(status, "contactMarkdown.") {
			status = inline(g.Status)
		}
		line := "- **" + status + ":** " + inline(g.Description)
		var extra []string
		if g.Occasion != "" {
			extra = append(extra, inline(g.Occasion))
		}
		if g.Date != nil {
			extra = append(extra, dateText(*g.Date))
		}
		if g.ValueCents > 0 {
			extra = append(extra, money(g.ValueCents, g.Currency))
		}
		if g.URL != "" {
			extra = append(extra, inline(g.URL))
		}
		if len(extra) > 0 {
			line += " (" + strings.Join(extra, ", ") + ")"
		}
		if strings.TrimSpace(g.Notes) != "" {
			line += " — " + block(g.Notes)
		}
		lines = append(lines, line)
	}
	r.section("section.gifts", lines)
}

func money(cents int64, currency string) string {
	s := fmt.Sprintf("%d.%02d", cents/100, cents%100)
	if currency != "" {
		s += " " + currency
	}
	return inline(s)
}

func (r *renderer) occasions(list []Occasion) {
	var lines []string
	for _, o := range list {
		if strings.TrimSpace(o.Label) == "" {
			continue
		}
		line := "- **" + inline(o.Label) + "**"
		var extra []string
		if o.Month > 0 && o.Day > 0 {
			extra = append(extra, r.t("occasion.anchor", map[string]string{"date": fmt.Sprintf("--%02d-%02d", o.Month, o.Day)}))
		}
		if o.LeadDays > 0 {
			leadKey := "occasion.lead_other"
			if o.LeadDays == 1 {
				leadKey = "occasion.lead_one"
			}
			extra = append(extra, r.t(leadKey, map[string]string{"days": strconv.Itoa(o.LeadDays)}))
		}
		if o.Inactive {
			extra = append(extra, r.t("occasion.inactive"))
		}
		if len(extra) > 0 {
			line += " — " + strings.Join(extra, ", ")
		}
		if strings.TrimSpace(o.Notes) != "" {
			line += " — " + block(o.Notes)
		}
		lines = append(lines, line)
	}
	r.section("section.occasions", lines)
}

func (r *renderer) attachments(list []Attachment) {
	var lines []string
	for _, a := range list {
		if strings.TrimSpace(a.Name) == "" {
			continue
		}
		line := "- " + leadInline(a.Name)
		var extra []string
		if a.ContentType != "" {
			extra = append(extra, inline(a.ContentType))
		}
		if a.SizeBytes > 0 {
			extra = append(extra, humanSize(a.SizeBytes))
		}
		if len(extra) > 0 {
			line += " (" + strings.Join(extra, ", ") + ")"
		}
		lines = append(lines, line)
	}
	r.section("section.attachments", lines)
}

func humanSize(n int64) string {
	const unit = 1024
	if n < unit {
		return fmt.Sprintf("%d B", n)
	}
	v, exp := float64(n)/unit, 0
	for v >= unit && exp < 3 {
		v /= unit
		exp++
	}
	return fmt.Sprintf("%.1f %cB", v, "KMG"[exp])
}

// AddressText is the single-line form of an address, for callers that
// describe a place entity.
func AddressText(a contactmodel.Address) string { return addressText(a) }

// PartialText formats a partial date at the precision it is known to.
func PartialText(p *contactmodel.PartialDate) string { return partialText(p) }

func containsString(list []string, s string) bool {
	for _, v := range list {
		if v == s {
			return true
		}
	}
	return false
}
