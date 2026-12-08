package services

import (
	"encoding/json"
	"fmt"
	"sort"
	"strings"

	"gorm.io/gorm"

	"mycorrhizal/contactmarkdown"
	"mycorrhizal/contactmodel"
	"mycorrhizal/i18n"
	"mycorrhizal/models"
)

// ContactMarkdownExport is a rendered per-contact Markdown document plus the
// bits the transport needs (issue #3154).
type ContactMarkdownExport struct {
	Markdown    string
	DisplayName string
	Language    string
}

// BuildContactMarkdown assembles and renders the Markdown export of one
// contact for its owner.
//
// Every query is scoped by userID (CLAUDE.md trap 5), and the caller must
// already have resolved contact as owned by userID. includeSensitive follows
// the shared outward-copy rule (backend/AGENTS.md "Sensitivity"): when false,
// private/secret rows are excluded in the query itself (or, for the neutral
// Card, by the same RecordForContactFiltered gate every Card export uses), and
// only the explicit include flag re-adds them. Retired custom-field
// definitions are excluded through the shared active-definition scope (ADR
// 0046), so their values never appear.
//
// The document language is the owner's stored language, so the output depends
// only on (contact, reader, scope) and is identical across every surface.
func BuildContactMarkdown(db *gorm.DB, userID uint, contact *models.Contact, photoDir string, ceiling string) (*ContactMarkdownExport, error) {
	if err := i18n.Init(); err != nil {
		return nil, err
	}
	var user models.User
	if err := db.Select("id", "language", "self_contact_vcard_uid").Where("id = ?", userID).First(&user).Error; err != nil {
		return nil, err
	}
	lang := user.Language
	if _, ok := i18n.NormalizeSupportedLanguage(lang); !ok {
		lang = i18n.DefaultLanguage
	}

	allowed := markdownAllowedSensitivities(ceiling)
	sel := models.FieldSelectionAll()
	sel.IncludeSensitive = len(allowed) > 1
	record := models.RecordForContactFiltered(contact, photoDir, db, sel)
	if len(allowed) > 1 && !markdownAllows(allowed, models.RelationshipSensitivitySecret) {
		dropSecretFromCard(&record.Card, &record.Envelope)
	}

	doc := contactmarkdown.Document{
		DisplayName: markdownDisplayName(contact),
		Card:        record.Card,
		Envelope:    record.Envelope,
		IsFavourite: contact.IsFavorite,
		IsArchived:  contact.Archived,
		IsMe:        user.SelfContactVCardUID != nil && *user.SelfContactVCardUID != "" && *user.SelfContactVCardUID == contact.VCardUID,
	}
	b := &markdownBuilder{db: db, userID: userID, contact: contact, allowed: allowed, lang: lang, doc: &doc}
	steps := []func() error{
		b.circlesAndTags, b.customFields, b.relations, b.entities, b.notes, b.activities,
		b.lifeEvents, b.reminders, b.cadence, b.preferences, b.gifts, b.occasions, b.attachments,
	}
	for _, step := range steps {
		if err := step(); err != nil {
			return nil, err
		}
	}
	return &ContactMarkdownExport{
		Markdown:    contactmarkdown.Render(doc, lang),
		DisplayName: doc.DisplayName,
		Language:    lang,
	}, nil
}

// Sensitivity ceilings for the Markdown export. A ceiling admits every tier up
// to and including itself. An unrecognised value fails closed to normal.
const (
	MarkdownCeilingNormal  = models.RelationshipSensitivityNormal
	MarkdownCeilingPrivate = models.RelationshipSensitivityPrivate
	MarkdownCeilingSecret  = models.RelationshipSensitivitySecret
)

// MarkdownCeilingForRESTFlag maps the REST include_sensitive opt-in onto a
// ceiling, exactly as the vCard/JSContact exports do: the flag re-admits every
// above-normal tier, its absence admits only normal.
func MarkdownCeilingForRESTFlag(includeSensitive bool) string {
	if includeSensitive {
		return MarkdownCeilingSecret
	}
	return MarkdownCeilingNormal
}

// BuildContactMarkdownForMCP is the entry point for the MCP tool (issue
// #3154, not yet wired). Its signature cannot express "secret": private is
// admitted only when the caller's token/scope grants it, and secret rows never
// reach the renderer through this path.
func BuildContactMarkdownForMCP(db *gorm.DB, userID uint, contact *models.Contact, photoDir string, includePrivate bool) (*ContactMarkdownExport, error) {
	ceiling := MarkdownCeilingNormal
	if includePrivate {
		ceiling = MarkdownCeilingPrivate
	}
	return BuildContactMarkdown(db, userID, contact, photoDir, ceiling)
}

func markdownAllowedSensitivities(ceiling string) []string {
	switch ceiling {
	case MarkdownCeilingSecret:
		return []string{MarkdownCeilingNormal, MarkdownCeilingPrivate, MarkdownCeilingSecret}
	case MarkdownCeilingPrivate:
		return []string{MarkdownCeilingNormal, MarkdownCeilingPrivate}
	}
	return []string{MarkdownCeilingNormal}
}

func markdownAllows(allowed []string, tier string) bool {
	for _, a := range allowed {
		if a == tier {
			return true
		}
	}
	return false
}

// dropSecretFromCard removes the secret-tier entries that the Card projection
// carries (addresses, and personalInfo with its metadata). The projection can
// only admit "all above normal" or "none", so a private ceiling trims the
// secret tier here.
func dropSecretFromCard(card *contactmodel.Card, env *contactmodel.CRMEnvelope) {
	addrs := card.Addresses[:0:0]
	for _, a := range card.Addresses {
		if a.Sensitivity != models.RelationshipSensitivitySecret {
			addrs = append(addrs, a)
		}
	}
	card.Addresses = addrs
	info := card.PersonalInfo[:0:0]
	for _, p := range card.PersonalInfo {
		if env.PersonalInfoMeta[p.ID].NormalizedSensitivity() != models.RelationshipSensitivitySecret {
			info = append(info, p)
		}
	}
	card.PersonalInfo = info
}

func markdownDisplayName(c *models.Contact) string {
	return strings.TrimSpace(strings.TrimSpace(c.Prefix+" "+c.Firstname) + " " + strings.TrimSpace(c.MiddleName+" "+c.Lastname+" "+c.Suffix))
}

type markdownBuilder struct {
	db      *gorm.DB
	userID  uint
	contact *models.Contact
	allowed []string
	lang    string
	doc     *contactmarkdown.Document
}

// sensitivityScope narrows a query to the sensitivities the ceiling allows.
func (b *markdownBuilder) sensitivityScope(q *gorm.DB) *gorm.DB {
	return q.Where("sensitivity IN ?", b.allowed)
}

func (b *markdownBuilder) circlesAndTags() error {
	var circles []models.Circle
	if err := b.db.Model(&models.Circle{}).
		Joins("JOIN circle_members ON circle_members.circle_id = circles.id").
		Where("circles.user_id = ? AND circle_members.user_id = ? AND circle_members.member_vcard_uid = ?", b.userID, b.userID, b.contact.VCardUID).
		Order("circles.name").Find(&circles).Error; err != nil {
		return err
	}
	for _, c := range circles {
		b.doc.Circles = append(b.doc.Circles, c.Name)
	}
	var tags []models.Tag
	if err := b.db.Model(&models.Tag{}).
		Joins("JOIN contact_tags ON contact_tags.tag_id = tags.id").
		Where("tags.user_id = ? AND contact_tags.user_id = ? AND contact_tags.contact_vcard_uid = ?", b.userID, b.userID, b.contact.VCardUID).
		Order("tags.name").Find(&tags).Error; err != nil {
		return err
	}
	for _, t := range tags {
		b.doc.Tags = append(b.doc.Tags, t.Name)
	}
	return nil
}

func (b *markdownBuilder) customFields() error {
	var defs []models.FieldDefinition
	q := models.ActiveFieldDefinitionsForUser(b.db, b.userID).
		Where("target = ?", models.FieldDefinitionTargetContact)
	if err := b.sensitivityScope(q).Order("position, id").Find(&defs).Error; err != nil {
		return err
	}
	if len(defs) == 0 {
		return nil
	}
	ids := make([]string, len(defs))
	for i, d := range defs {
		ids[i] = d.ID
	}
	var values []models.FieldValue
	if err := b.db.Where("user_id = ? AND entity_id = ? AND field_definition_id IN ?", b.userID, b.contact.VCardUID, ids).
		Find(&values).Error; err != nil {
		return err
	}
	byDef := make(map[string]json.RawMessage, len(values))
	for _, v := range values {
		byDef[v.FieldDefinitionID] = v.Value
	}
	for _, d := range defs {
		raw, ok := byDef[d.ID]
		if !ok {
			continue
		}
		vals := b.fieldValueStrings(raw)
		if len(vals) == 0 {
			continue
		}
		b.doc.CustomFields = append(b.doc.CustomFields, contactmarkdown.CustomField{Group: d.Group, Label: d.Label, Values: vals})
	}
	return nil
}

// fieldValueStrings flattens a stored custom-field JSON value (scalar or
// multi-valued list) into display strings.
func (b *markdownBuilder) fieldValueStrings(raw json.RawMessage) []string {
	var v any
	if err := json.Unmarshal(raw, &v); err != nil {
		return nil
	}
	var out []string
	var add func(any)
	add = func(x any) {
		switch t := x.(type) {
		case nil:
		case string:
			if strings.TrimSpace(t) != "" {
				out = append(out, t)
			}
		case bool:
			key := "contactMarkdown.value.no"
			if t {
				key = "contactMarkdown.value.yes"
			}
			out = append(out, i18n.T(b.lang, key))
		case float64:
			out = append(out, strings.TrimRight(strings.TrimRight(fmt.Sprintf("%f", t), "0"), "."))
		case []any:
			for _, e := range t {
				add(e)
			}
		default:
			if j, err := json.Marshal(t); err == nil {
				out = append(out, string(j))
			}
		}
	}
	add(v)
	return out
}

func (b *markdownBuilder) contactNames(uids []string) (map[string]string, error) {
	names := map[string]string{}
	if len(uids) == 0 {
		return names, nil
	}
	var contacts []models.Contact
	if err := b.db.Where("user_id = ? AND vcard_uid IN ?", b.userID, uids).Find(&contacts).Error; err != nil {
		return nil, err
	}
	for i := range contacts {
		names[contacts[i].VCardUID] = markdownDisplayName(&contacts[i])
	}
	return names, nil
}

func (b *markdownBuilder) relations() error {
	var edges []models.RelationshipEdge
	q := b.db.Where("user_id = ? AND status = ? AND (source_id = ? OR target_id = ?)",
		b.userID, models.RelationshipStatusConfirmed, b.contact.VCardUID, b.contact.VCardUID)
	if err := b.sensitivityScope(q).Order("created_at, id").Find(&edges).Error; err != nil {
		return err
	}
	uids := make([]string, 0, len(edges)*2)
	for _, e := range edges {
		uids = append(uids, e.SourceID, e.TargetID)
	}
	names, err := b.contactNames(uids)
	if err != nil {
		return err
	}
	for _, e := range edges {
		src, tgt := names[e.SourceID], names[e.TargetID]
		if src == "" || tgt == "" {
			continue // an endpoint that is not one of the owner's live contacts
		}
		b.doc.Relations = append(b.doc.Relations, contactmarkdown.Relation{
			Source: src, Target: tgt, Type: e.Type, Directional: e.Directional, Start: e.StartDate, End: e.EndDate,
		})
	}
	return nil
}

func (b *markdownBuilder) entities() error {
	var links []models.ContactEntityLink
	q := b.db.Where("user_id = ? AND contact_vcard_uid = ?", b.userID, b.contact.VCardUID)
	if err := b.sensitivityScope(q).Order("kind, is_primary DESC, created_at, id").Find(&links).Error; err != nil {
		return err
	}
	if len(links) == 0 {
		return nil
	}
	ids := make([]string, len(links))
	for i, l := range links {
		ids[i] = l.EntityID
	}
	var ents []models.Entity
	eq := b.db.Where("user_id = ? AND id IN ?", b.userID, ids)
	if err := b.sensitivityScope(eq).Find(&ents).Error; err != nil {
		return err
	}
	byID := make(map[string]models.Entity, len(ents))
	for _, e := range ents {
		byID[e.ID] = e
	}
	for _, l := range links {
		e, ok := byID[l.EntityID]
		if !ok {
			continue // soft-deleted, foreign, or filtered by sensitivity
		}
		role := strings.TrimSpace(l.RoleLabel)
		if role == "" {
			role = strings.ReplaceAll(l.Role, "_", " ")
		}
		out := contactmarkdown.EntityLink{Kind: l.Kind, Name: e.Name, Role: role, IsPrimary: l.IsPrimary, Period: l.Period}
		core, err := e.DecodeCore()
		if err != nil {
			return err
		}
		switch c := core.(type) {
		case *models.OrganisationCore:
			out.Details = []contactmarkdown.Detail{{Key: "entity.website", Value: c.URL}}
			out.Notes = c.Notes
		case *models.PlaceCore:
			out.Details = []contactmarkdown.Detail{{Key: "entity.address", Value: contactmarkdown.AddressText(c.Address)}}
			out.Notes = c.Notes
		case *models.PetCore:
			out.Details = []contactmarkdown.Detail{
				{Key: "entity.species", Value: c.Species},
				{Key: "entity.breed", Value: c.Breed},
				{Key: "entity.born", Value: contactmarkdown.PartialText(c.Birth)},
				{Key: "entity.died", Value: contactmarkdown.PartialText(c.Death)},
			}
			out.Notes = c.Notes
		}
		b.doc.Entities = append(b.doc.Entities, out)
	}
	return nil
}

func (b *markdownBuilder) notes() error {
	var notes []models.Note
	if err := b.db.Where("user_id = ? AND contact_id = ?", b.userID, b.contact.ID).
		Order("date DESC, id DESC").Find(&notes).Error; err != nil {
		return err
	}
	for _, n := range notes {
		b.doc.Notes = append(b.doc.Notes, contactmarkdown.Note{Date: n.Date, Content: n.Content})
	}
	return nil
}

func (b *markdownBuilder) activities() error {
	var acts []models.Activity
	if err := b.db.Model(&models.Activity{}).
		Preload("Contacts", func(db *gorm.DB) *gorm.DB {
			return db.Select("ID", "Firstname", "Lastname").Where("user_id = ?", b.userID)
		}).
		Joins("JOIN activity_contacts ON activities.id = activity_contacts.activity_id").
		Where("activities.user_id = ? AND activity_contacts.contact_id = ?", b.userID, b.contact.ID).
		Order("activities.date DESC, activities.id DESC").Find(&acts).Error; err != nil {
		return err
	}
	for _, a := range acts {
		var with []string
		for _, c := range a.Contacts {
			if c.ID != b.contact.ID {
				with = append(with, markdownDisplayName(&c))
			}
		}
		sort.Strings(with)
		b.doc.Activities = append(b.doc.Activities, contactmarkdown.Activity{
			Date: a.Date, EndDate: a.EndDate, Title: a.Title, Type: a.Type, Location: a.Location, Description: a.Description, With: with,
		})
	}
	return nil
}

func (b *markdownBuilder) lifeEvents() error {
	var events []models.LifeEvent
	if err := b.db.Where("user_id = ? AND entity_id = ?", b.userID, b.contact.VCardUID).
		Order("created_at, id").Find(&events).Error; err != nil {
		return err
	}
	var uids []string
	for _, e := range events {
		uids = append(uids, e.RelatedEntityIDs...)
	}
	names, err := b.contactNames(uids)
	if err != nil {
		return err
	}
	for _, e := range events {
		var related []string
		for _, id := range e.RelatedEntityIDs {
			if n := names[id]; n != "" {
				related = append(related, n)
			}
		}
		b.doc.LifeEvents = append(b.doc.LifeEvents, contactmarkdown.LifeEvent{
			Type: e.Type, Category: e.Category, Date: e.Date, EndDate: e.EndDate, Description: e.Description, Related: related,
		})
	}
	return nil
}

func (b *markdownBuilder) reminders() error {
	var rs []models.Reminder
	if err := b.db.Where("user_id = ? AND contact_id = ?", b.userID, b.contact.ID).
		Order("remind_at, id").Find(&rs).Error; err != nil {
		return err
	}
	for _, r := range rs {
		b.doc.Reminders = append(b.doc.Reminders, contactmarkdown.Reminder{At: r.RemindAt, Message: r.Message, Recurrence: r.Recurrence, Completed: r.Completed})
	}
	return nil
}

func (b *markdownBuilder) cadence() error {
	var p models.CadencePolicy
	err := b.db.Where("user_id = ? AND entity_id = ?", b.userID, b.contact.VCardUID).Order("created_at, id").Limit(1).Find(&p).Error
	if err != nil {
		return err
	}
	if p.ID == "" {
		return nil
	}
	b.doc.Cadence = &contactmarkdown.Cadence{IntervalDays: p.TargetIntervalDays, QualifyingTypes: p.QualifyingTypes}
	return nil
}

func (b *markdownBuilder) preferences() error {
	var prefs []models.Preference
	q := b.db.Where("user_id = ? AND entity_id = ?", b.userID, b.contact.VCardUID)
	if err := b.sensitivityScope(q).Order("category, \"key\", created_at, id").Find(&prefs).Error; err != nil {
		return err
	}
	for _, p := range prefs {
		// Hobbies already render under Interests (Card.PersonalInfo projection).
		if p.Category == models.PreferenceCategoryHobby && p.Key != models.PreferenceKeyDislike {
			continue
		}
		level := ""
		if p.Level != nil {
			level = *p.Level
		}
		b.doc.Preferences = append(b.doc.Preferences, contactmarkdown.Preference{Category: p.Category, Key: p.Key, Value: p.Value, Level: level, Notes: p.Notes})
	}
	return nil
}

func (b *markdownBuilder) gifts() error {
	var gifts []models.Gift
	if err := b.db.Where("user_id = ? AND entity_id = ?", b.userID, b.contact.VCardUID).
		Order("date DESC, created_at DESC, id").Find(&gifts).Error; err != nil {
		return err
	}
	for _, g := range gifts {
		b.doc.Gifts = append(b.doc.Gifts, contactmarkdown.Gift{
			Status: g.Status, Occasion: g.Occasion, Description: g.Description, URL: g.URL, Notes: g.Notes,
			Date: g.Date, ValueCents: g.ValueCents, Currency: g.Currency,
		})
	}
	return nil
}

func (b *markdownBuilder) occasions() error {
	var obs []models.OccasionObligation
	q := b.db.Where("user_id = ? AND entity_id = ?", b.userID, b.contact.VCardUID)
	if err := b.sensitivityScope(q).Order("label, id").Find(&obs).Error; err != nil {
		return err
	}
	for _, o := range obs {
		occ := contactmarkdown.Occasion{Label: o.Label, Kind: o.Kind, LeadDays: o.LeadTimeDays, Inactive: !o.Active, Notes: o.Notes}
		if o.AnchorMonth != nil && o.AnchorDay != nil {
			occ.Month, occ.Day = *o.AnchorMonth, *o.AnchorDay
		}
		b.doc.Occasions = append(b.doc.Occasions, occ)
	}
	return nil
}

func (b *markdownBuilder) attachments() error {
	var as []models.Attachment
	if err := b.db.Where("user_id = ? AND contact_vcard_uid = ?", b.userID, b.contact.VCardUID).
		Order("original_name, id").Find(&as).Error; err != nil {
		return err
	}
	for _, a := range as {
		b.doc.Attachments = append(b.doc.Attachments, contactmarkdown.Attachment{Name: a.OriginalName, ContentType: a.ContentType, SizeBytes: a.SizeBytes})
	}
	return nil
}
