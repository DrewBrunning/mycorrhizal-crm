package services

import (
	"fmt"
	"strings"
	"time"

	"mycorrhizal/contactmodel"
	"mycorrhizal/models"
)

// MapAccountBundle turns a parsed account bundle (issues #1259/#1260) into the
// shared ImportSourcePlan, so the `mycorrhizal` source lands through the exact
// same ExecuteSourceImportWithActions pass every other source uses. Every
// entity's stable ID is carried through so re-running is idempotent via the
// import_source_links ledger and a re-export is comparable.
//
// ExternalID namespacing is one space per entity kind ("contact/<uid>",
// "note/<uuid>", ...), so two kinds can never collide in the ledger
// (models.ImportSourceLink's own rule).
func MapAccountBundle(bundle *models.AccountBundle) *ImportSourcePlan {
	plan := &ImportSourcePlan{System: "mycorrhizal"}
	if bundle == nil {
		return plan
	}
	appendBundleLossIssues(bundle, plan)

	// Only a bundle that may hold projected copies is stripped: on a marked one
	// a matching value is the contact's own (issue #4415).
	var echoes bundleProjectedEchoIndex
	if !bundle.ContactsUnprojected {
		echoes = indexBundleProjectedEchoes(bundle)
	}
	for _, c := range bundle.Plan.Contacts {
		card := c.Card
		if card.UID == "" {
			card.UID = c.UID
		}
		passthrough := c.Passthrough
		stripBundleProjectedEchoes(echoes, c.UID, &card, &passthrough, c.CRM.PersonalInfoMeta)
		plan.Contacts = append(plan.Contacts, MappedContact{
			Ref:      bundleContactRef(c.UID),
			Record:   &contactmodel.Record{UID: c.UID, Card: card, Envelope: c.CRM, Passthrough: passthrough},
			Archived: c.Archived,
			Favorite: c.IsFavorite,

			TargetCloseness: bundleTargetCloseness(c.CRM.TargetCloseness),

			FieldOverrides:    c.FieldOverrides,
			HideEmptyOverride: c.HideEmptyOverride,
		})
	}
	plan.HideEmptyFields = bundle.HideEmptyFields
	plan.BirthdayFilterMode = bundle.BirthdayFilterMode

	// Only honour a self uid that names a contact the bundle actually carries.
	if bundle.SelfContactUID != "" {
		for _, c := range bundle.Plan.Contacts {
			if c.UID == bundle.SelfContactUID {
				plan.SelfContact = bundleContactRef(c.UID)
				break
			}
		}
	}

	// An unknown value (a newer bundle, a hand-edited file) is dropped rather
	// than written: the importer only ever persists a value it validates.
	if models.IsValidTimeFormat(bundle.TimeFormat) {
		plan.TimeFormat = bundle.TimeFormat
	}

	for _, r := range bundle.Plan.Relationships {
		plan.Relationships = append(plan.Relationships, MappedRelationship{
			Ref:         bundleRef("relationship", r.ID),
			ID:          r.ID,
			Source:      bundleContactRef(r.SourceID),
			Target:      bundleContactRef(r.TargetID),
			Type:        r.Type,
			Directional: r.Directional,
			Status:      r.Status,
			Sensitivity: r.Sensitivity,
			Provenance:  r.Source,
			Confidence:  r.Confidence,
			Metadata:    r.Metadata,
			StartDate:   r.StartDate,
			EndDate:     r.EndDate,
		})
	}

	for _, n := range bundle.Plan.Notes {
		plan.Notes = append(plan.Notes, MappedNote{
			Ref:     bundleRef("note", n.UUID),
			UUID:    n.UUID,
			Contact: bundleContactRef(n.ContactUID),
			Content: n.Content,
			Date:    formatBundleTime(n.Date),
		})
	}

	for _, r := range bundle.Plan.Reminders {
		plan.Reminders = append(plan.Reminders, MappedReminder{
			Ref:                   bundleRef("reminder", r.UUID),
			UUID:                  r.UUID,
			Contact:               bundleContactRef(r.ContactUID),
			Message:               r.Message,
			RemindAt:              formatBundleTime(r.RemindAt),
			Recurrence:            r.Recurrence,
			ByMail:                r.ByMail,
			ReoccurFromCompletion: r.ReoccurFromCompletion,
			Completed:             r.Completed,
			LastSent:              r.LastSent,
			LifeEventID:           derefString(r.LifeEventID),
			OccasionObligationID:  derefString(r.OccasionObligationID),
		})
	}

	for _, c := range bundle.Plan.ReminderCompletions {
		plan.ReminderCompletions = append(plan.ReminderCompletions, MappedReminderCompletion{
			Ref:          bundleRef("reminder_completion", c.UUID),
			UUID:         c.UUID,
			ReminderUUID: c.ReminderUUID,
			Contact:      bundleContactRef(c.ContactUID),
			Message:      c.Message,
			CompletedAt:  formatBundleTime(c.CompletedAt),
		})
	}

	for _, a := range bundle.Plan.Activities {
		ref := bundleRef("activity", a.UUID)
		contacts := make([]SourceRef, 0, len(a.AttendeeUIDs))
		for _, uid := range a.AttendeeUIDs {
			contacts = append(contacts, bundleContactRef(uid))
		}
		plan.Activities = append(plan.Activities, MappedActivity{
			Ref:         ref,
			UUID:        a.UUID,
			Contacts:    contacts,
			Title:       a.Title,
			Description: a.Description,
			Location:    a.Location,
			Date:        formatBundleTime(a.Date),
			EndDate:     formatBundleTimePtr(a.EndDate),
			Type:        a.Type,
			ExternalRef: a.ExternalRef,
		})
	}

	for _, e := range bundle.Plan.LifeEvents {
		plan.LifeEvents = append(plan.LifeEvents, MappedLifeEvent{
			Ref:              bundleRef("life_event", e.ID),
			ID:               e.ID,
			Contact:          bundleContactRef(e.EntityID),
			Type:             e.Type,
			Category:         e.Category,
			Date:             e.Date,
			EndDate:          e.EndDate,
			Description:      e.Description,
			Source:           e.Source,
			RelatedEntityIDs: e.RelatedEntityIDs,
			Remind:           e.Remind,
		})
	}

	for _, g := range bundle.Plan.Gifts {
		plan.Gifts = append(plan.Gifts, MappedGift{
			Ref:          bundleRef("gift", g.ID),
			ID:           g.ID,
			Contact:      bundleContactRef(g.EntityID),
			Status:       g.Status,
			Occasion:     g.Occasion,
			Description:  g.Description,
			URL:          g.URL,
			Notes:        g.Notes,
			Date:         formatBundleTimePtr(g.Date),
			ValueCents:   g.ValueCents,
			Currency:     g.Currency,
			LifeEventID:  g.LifeEventID,
			ActivityUUID: g.ActivityUUID,
		})
	}

	for _, p := range bundle.Plan.Preferences {
		plan.Preferences = append(plan.Preferences, MappedPreference{
			Ref:           bundleRef("preference", p.ID),
			ID:            p.ID,
			Contact:       bundleContactRef(p.EntityID),
			Category:      p.Category,
			Key:           p.Key,
			Value:         p.Value,
			Notes:         p.Notes,
			Level:         p.Level,
			Source:        p.Source,
			Confidence:    p.Confidence,
			LastConfirmed: p.LastConfirmed,
			Sensitivity:   p.Sensitivity,
		})
	}

	for _, it := range bundle.Plan.ConversationAgenda {
		plan.ConversationAgenda = append(plan.ConversationAgenda, MappedConversationAgenda{
			Ref:          bundleRef("conversation_agenda", it.ID),
			ID:           it.ID,
			Contact:      bundleContactRef(it.EntityID),
			Content:      it.Content,
			ReferenceURL: it.ReferenceURL,
			DiscussedAt:  it.DiscussedAt,
			ActivityUUID: it.ActivityUUID,
		})
	}

	for _, p := range bundle.Plan.CadencePolicies {
		plan.CadencePolicies = append(plan.CadencePolicies, MappedCadencePolicy{
			Ref:                bundleRef("cadence_policy", p.ID),
			ID:                 p.ID,
			Contact:            bundleContactRef(p.EntityID),
			TargetIntervalDays: p.TargetIntervalDays,
			QualifyingTypes:    p.QualifyingTypes,
		})
	}

	for _, p := range bundle.Plan.DataDecayPolicies {
		plan.DataDecayPolicies = append(plan.DataDecayPolicies, MappedDataDecayPolicy{
			Ref:            bundleRef("data_decay_policy", p.ID),
			ID:             p.ID,
			Contact:        bundleContactRef(p.EntityID),
			IntervalDays:   p.IntervalDays,
			LastVerifiedAt: p.LastVerifiedAt,
			Active:         p.Active,
		})
	}

	for _, h := range bundle.Plan.Households {
		members := make([]MappedHouseholdMember, 0, len(h.Members))
		for _, m := range h.Members {
			members = append(members, MappedHouseholdMember{
				Contact: bundleContactRef(m.MemberVCardUID),
				Role:    m.Role,
				Since:   m.Since,
				Until:   m.Until,
			})
		}
		plan.Households = append(plan.Households, MappedHousehold{
			Ref:     bundleRef("household", h.ID),
			ID:      h.ID,
			Name:    h.Name,
			Type:    h.Type,
			Address: h.Address,
			Members: members,
		})
	}

	for _, c := range bundle.Plan.Circles {
		members := make([]SourceRef, 0, len(c.MemberUIDs))
		for _, uid := range c.MemberUIDs {
			members = append(members, bundleContactRef(uid))
		}
		plan.Circles = append(plan.Circles, MappedCircle{Ref: bundleRef("circle", c.ID), ID: c.ID, Name: c.Name, Members: members, Description: c.Description, Color: c.Color, BirthdayFilter: c.BirthdayFilter})
	}

	for _, t := range bundle.Plan.Tags {
		contacts := make([]SourceRef, 0, len(t.ContactUIDs))
		for _, uid := range t.ContactUIDs {
			contacts = append(contacts, bundleContactRef(uid))
		}
		plan.Tags = append(plan.Tags, MappedTag{Ref: bundleRef("tag", t.ID), ID: t.ID, Name: t.Name, Contacts: contacts})
	}

	for _, d := range bundle.Plan.CustomFieldDefinitions {
		plan.FieldDefinitions = append(plan.FieldDefinitions, MappedFieldDefinition{
			Ref:         bundleRef("field_definition", d.ID),
			ID:          d.ID,
			Label:       d.Label,
			Key:         d.Key,
			Target:      d.Target,
			Type:        d.Type,
			Constraints: d.Constraints,
			Projection:  d.Projection,
			Sensitivity: d.Sensitivity,
			Position:    d.Position,
			Group:       d.Group,
			RetiredAt:   d.RetiredAt,
		})
	}

	for _, v := range bundle.Plan.CustomFieldValues {
		plan.CustomFields = append(plan.CustomFields, MappedCustomField{
			Ref:               bundleRef("field_value", v.FieldDefinitionID+"/"+v.EntityID),
			Contact:           bundleContactRef(v.EntityID),
			RawValue:          v.Value,
			FieldDefinitionID: v.FieldDefinitionID,
		})
	}

	for _, o := range bundle.Plan.Occasions {
		plan.Occasions = append(plan.Occasions, MappedOccasion{
			Ref:               bundleRef("occasion", o.ID),
			ID:                o.ID,
			Contact:           bundleContactRef(o.EntityID),
			Kind:              o.Kind,
			Label:             o.Label,
			AnchorMonth:       o.AnchorMonth,
			AnchorDay:         o.AnchorDay,
			LinkedLifeEventID: o.LinkedLifeEventID,
			LeadTimeDays:      o.LeadTimeDays,
			Active:            o.Active,
			Sensitivity:       o.Sensitivity,
			Notes:             o.Notes,
		})
	}

	for _, e := range bundle.Plan.OccasionEvents {
		attendees := make([]MappedOccasionAttendee, 0, len(e.Attendees))
		for _, a := range e.Attendees {
			attendees = append(attendees, MappedOccasionAttendee{Contact: bundleContactRef(a.EntityID), RSVP: a.RSVP})
		}
		plan.OccasionEvents = append(plan.OccasionEvents, MappedOccasionEvent{
			Ref:         bundleRef("occasion_event", e.ID),
			ID:          e.ID,
			Title:       e.Title,
			StartsAt:    formatBundleTime(e.StartsAt),
			EndsAt:      e.EndsAt,
			Location:    e.Location,
			Sensitivity: e.Sensitivity,
			Notes:       e.Notes,
			Attendees:   attendees,
		})
	}

	mapBundleEntities(bundle, plan)

	return plan
}

// maxBundleAttachmentIssues bounds the files named one by one, so the review
// stays readable for an account with thousands of them.
const maxBundleAttachmentIssues = 200

// appendBundleLossIssues names what the exporting server left out of the bundle
// (ADR 0053 decision 2). It appends directly: appendIssue would merge two files
// of the same name into one loss. Omitted.Attachments is set on every bundle,
// so only the listed attachments count.
func appendBundleLossIssues(bundle *models.AccountBundle, plan *ImportSourcePlan) {
	lost := func(record, field, message string) {
		plan.Report.Issues = append(plan.Report.Issues, ImportIssue{
			Record: record, Field: field, Category: ImportIssueCategoryUnsupported, Message: message,
		})
	}

	names := map[string]string{}
	for _, c := range bundle.Plan.Contacts {
		if c.Card.Name != nil {
			names[c.UID] = c.Card.Name.Full
		}
	}
	contactName := func(uid string) string {
		if name := names[uid]; name != "" {
			return name
		}
		return bundleContactRef(uid).String()
	}

	for i, a := range bundle.Attachments {
		if i == maxBundleAttachmentIssues {
			lost("attachment", "attachment", fmt.Sprintf("%d more files were not moved", len(bundle.Attachments)-i))
			break
		}
		lost(contactName(a.ContactVCardUID), "attachment",
			"the file \""+a.OriginalName+"\" is not part of the bundle and was not moved")
	}
	for _, c := range bundle.Plan.Contacts {
		if c.PhotoOmitted {
			lost(contactName(c.UID), "photo", "the profile photo is too large for the bundle and was not moved")
		}
	}
	if n := bundle.Omitted.ImagesOmitted; n > 0 {
		lost("images", "images", fmt.Sprintf("%d gallery images did not fit in the bundle and were not moved", n))
	}
}

// bundleContactRef namespaces a contact reference by its stable vcard_uid.
func bundleContactRef(uid string) SourceRef {
	if uid == "" {
		return SourceRef{System: "mycorrhizal", ExternalID: "contact/"}
	}
	return SourceRef{System: "mycorrhizal", ExternalID: "contact/" + uid}
}

func bundleRef(kind, id string) SourceRef {
	return SourceRef{System: "mycorrhizal", ExternalID: kind + "/" + id}
}

func formatBundleTime(t time.Time) string {
	if t.IsZero() {
		return ""
	}
	return t.UTC().Format(time.RFC3339)
}

func formatBundleTimePtr(t *time.Time) string {
	if t == nil {
		return ""
	}
	return formatBundleTime(*t)
}

func derefString(s *string) string {
	if s == nil {
		return ""
	}
	return *s
}

// bundleTargetCloseness returns the bundle's target tier only when it is in the
// vocabulary; anything else is dropped (stored as NULL) rather than tripping the
// DB CHECK (issue #1796).
func bundleTargetCloseness(v *string) *string {
	if v == nil {
		return nil
	}
	for _, tier := range models.TargetClosenessTiers() {
		if *v == tier {
			t := tier
			return &t
		}
	}
	return nil
}

// bundleProjectedEchoIndex holds, per contact vCard UID, the exact values a
// read-time projection would have baked into the contact's stored Card or
// Passthrough in bundles exported before #4089. MapAccountBundle strips those
// copies from a bundle without contacts_unprojected; the restored dedicated
// section projects them again, while a contact's own differing value is left
// alone.
type bundleProjectedEchoIndex struct {
	confirmedEdges []models.RelationshipEdge
	tagNames       map[string]map[string]bool
	hobbyValues    map[string]map[string]bool
	customFields   map[string]map[[2]string]bool
}

func indexBundleProjectedEchoes(bundle *models.AccountBundle) bundleProjectedEchoIndex {
	idx := bundleProjectedEchoIndex{
		tagNames:     map[string]map[string]bool{},
		hobbyValues:  map[string]map[string]bool{},
		customFields: map[string]map[[2]string]bool{},
	}
	if bundle == nil {
		return idx
	}
	for _, r := range bundle.Plan.Relationships {
		status := r.Status
		if status == "" {
			status = models.RelationshipStatusConfirmed
		}
		if status != models.RelationshipStatusConfirmed {
			continue // only confirmed edges ever project
		}
		idx.confirmedEdges = append(idx.confirmedEdges, models.RelationshipEdge{
			SourceID: r.SourceID,
			TargetID: r.TargetID,
			Type:     r.Type,
		})
	}
	for _, t := range bundle.Plan.Tags {
		if t.Name == "" {
			continue
		}
		for _, uid := range t.ContactUIDs {
			if idx.tagNames[uid] == nil {
				idx.tagNames[uid] = map[string]bool{}
			}
			idx.tagNames[uid][t.Name] = true
		}
	}
	for _, p := range bundle.Plan.Preferences {
		if p.Category != models.PreferenceCategoryHobby || p.Key == models.PreferenceKeyDislike || p.Value == "" {
			continue
		}
		if idx.hobbyValues[p.EntityID] == nil {
			idx.hobbyValues[p.EntityID] = map[string]bool{}
		}
		idx.hobbyValues[p.EntityID][p.Value] = true
	}
	defNames := map[string]string{}
	for _, d := range bundle.Plan.CustomFieldDefinitions {
		if !strings.HasPrefix(d.Projection, "vcard:") {
			continue
		}
		if name := strings.TrimPrefix(d.Projection, "vcard:"); name != "" {
			defNames[d.ID] = name
		}
	}
	for _, v := range bundle.Plan.CustomFieldValues {
		name, ok := defNames[v.FieldDefinitionID]
		if !ok {
			continue
		}
		if idx.customFields[v.EntityID] == nil {
			idx.customFields[v.EntityID] = map[[2]string]bool{}
		}
		idx.customFields[v.EntityID][models.CustomFieldKey(name, v.Value)] = true
	}
	return idx
}

func stripBundleProjectedEchoes(idx bundleProjectedEchoIndex, uid string, card *contactmodel.Card, passthrough *contactmodel.Passthrough, meta map[string]contactmodel.PersonalInfoMeta) {
	if card == nil || passthrough == nil {
		return
	}
	if names := idx.tagNames[uid]; len(names) > 0 {
		kept := make([]string, 0, len(card.Keywords))
		for _, kw := range card.Keywords {
			if !names[kw] {
				kept = append(kept, kw)
			}
		}
		card.Keywords = kept
	}
	if projected := models.ProjectedRelationKeys(idx.confirmedEdges, uid); len(projected) > 0 {
		card.RelatedTo, _ = models.DropProjectedRelations(card.RelatedTo, projected)
	}
	if hobbies := idx.hobbyValues[uid]; len(hobbies) > 0 {
		card.PersonalInfo, _ = models.DropProjectedHobbies(card.PersonalInfo, hobbies, meta)
	}
	if fields := idx.customFields[uid]; len(fields) > 0 {
		passthrough.VCard, _ = models.DropProjectedCustomFields(passthrough.VCard, fields)
	}
}
