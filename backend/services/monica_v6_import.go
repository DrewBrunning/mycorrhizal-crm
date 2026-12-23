package services

import (
	"fmt"
	"sort"
	"strconv"
	"strings"
	"time"

	"mycorrhizal/contactmodel"
	"mycorrhizal/models"
	"mycorrhizal/monica"
)

// This file maps a Monica v6 account export (monica.V6Export) onto the shared
// ImportSourcePlan. It is a mapper, not a third pipeline: contacts land as
// neutral contactmodel.Record values and the existing engine applies them,
// reports losses, and keeps re-runs idempotent (ADR 0007).
//
// The v6 data model is template-shaped. A contact is a fixed identity (name,
// nickname, flags) plus a flat list of values keyed by user-defined
// section/field keys. The default templates use stable keys (email, phone,
// address, birthday, ...), but every account may rename or invent fields.
// Known keys map onto the neutral Card; anything else is named in the loss
// report rather than guessed into a note. Relationships, life events,
// reminders and groups are separate records in the export.
//
// The export is the read path because v6's per-contact JSON endpoint does not
// expose field values (see backend/monica/v6.go's package comment).

// MapMonicaV6Export maps a v6 account export onto an import plan. now is the
// "today" reference for reminder scheduling and is injectable for tests.
func MapMonicaV6Export(exp *monica.V6Export, now time.Time) *ImportSourcePlan {
	plan := &ImportSourcePlan{System: "monica"}
	if exp == nil {
		return plan
	}

	relTypes := map[string]monica.V6RelationshipType{}
	for _, rt := range exp.Account.RelationshipTypes {
		if rt.Key != "" {
			relTypes[rt.Key] = rt
		}
		if rt.UUID != "" {
			relTypes[rt.UUID] = rt
		}
	}

	imported := map[string]bool{}
	contactRefs := map[string]SourceRef{}
	contactBirthdays := map[string]string{}
	reminderDate := map[string]map[string]string{} // contact uuid -> "section\x00field\x00row" -> date
	// v6 categories are tags: aggregate them across vaults so each label
	// becomes one tag with every contact that holds it.
	categoryMembers := map[string]map[string]SourceRef{}

	for _, vault := range exp.Account.Vaults {
		files := v6FilesByUUID(vault.Files)
		fileURI := func(id string) (string, string, bool) {
			f, ok := files[id]
			if !ok || f.Data == "" {
				return "", "", false
			}
			mime := f.MimeType
			if mime == "" {
				mime = "application/octet-stream"
			}
			return "data:" + mime + ";base64," + f.Data, mime, true
		}

		for _, c := range vault.Contacts {
			ref := v6Ref("contact", c.UUID)
			contactRefs[c.UUID] = ref
			dates := map[string]string{}
			for _, v := range c.Values {
				if date, ok := v6ValueDate(v.Value); ok {
					dates[v6ReminderDateKey(v.Section, v.Field, v.Row)] = date
				}
				if v.Field == "birthday" {
					if date, ok := v6ValueDate(v.Value); ok {
						contactBirthdays[c.UUID] = v6MonthDay(date)
					}
				}
			}
			reminderDate[c.UUID] = dates

			if c.IsPartial {
				plan.Report.appendIssue(ImportIssue{
					Record:   ref.String(),
					Field:    "contact",
					Category: ImportIssueCategorySkipped,
					Message:  "Monica v6 partial contact (a name-only stub behind a relationship) — skipped, along with the relationships, life events and reminders that point at it",
				})
				continue
			}

			mc := mapMonicaV6Contact(c, ref, fileURI, categoryMembers, plan)
			if c.IsMe {
				plan.SelfContact = ref
			}
			plan.Contacts = append(plan.Contacts, mc)
			imported[c.UUID] = true
		}

		for _, rel := range vault.Relationships {
			if !imported[rel.Contact] || !imported[rel.OtherContact] {
				plan.Report.appendIssue(ImportIssue{
					Record:   v6Ref("relationship", rel.UUID).String(),
					Field:    "relationship",
					Category: ImportIssueCategorySkipped,
					Message:  "one of the two contacts is partial or was not imported",
				})
				continue
			}
			rt, ok := relTypes[v6StringPtr(rel.Type)]
			token, lossy := v6RelationshipToken(rt, ok)
			if lossy {
				plan.Report.appendIssue(ImportIssue{
					Record:   v6Ref("relationship", rel.UUID).String(),
					Field:    "relationship.type",
					Category: ImportIssueCategoryTransformed,
					Message:  "relationship type has no exact neutral token; imported as related_to",
				})
			}
			mapped := MappedRelationship{
				Ref:         v6Ref("relationship", rel.UUID),
				Source:      contactRefs[rel.Contact],
				Target:      contactRefs[rel.OtherContact],
				Type:        token,
				Directional: !models.IsSymmetricRelationType(token),
			}
			if rel.StartedOn != nil {
				mapped.StartDate = v6PartialDate(*rel.StartedOn, false, false)
			}
			if rel.EndedOn != nil {
				mapped.EndDate = v6PartialDate(*rel.EndedOn, false, false)
			}
			meta := map[string]interface{}{}
			if rel.Status != "" {
				meta["status"] = rel.Status
			}
			if rel.Notes != nil && strings.TrimSpace(*rel.Notes) != "" {
				meta["notes"] = *rel.Notes
			}
			if len(meta) > 0 {
				mapped.Metadata = meta
			}
			plan.Relationships = append(plan.Relationships, mapped)
		}

		for _, le := range vault.LifeEvents {
			var refs []SourceRef
			for _, id := range le.Participants {
				if imported[id] {
					refs = append(refs, contactRefs[id])
				} else {
					plan.Report.appendIssue(ImportIssue{
						Record:   v6Ref("life_event", le.UUID).String(),
						Field:    "participants",
						Category: ImportIssueCategorySkipped,
						Message:  "participant is a profile, a partial contact, or was not imported",
					})
				}
			}
			if len(refs) == 0 {
				plan.Report.appendIssue(ImportIssue{
					Record:   v6Ref("life_event", le.UUID).String(),
					Field:    "life_event",
					Category: ImportIssueCategorySkipped,
					Message:  "no importable contact took part",
				})
				continue
			}
			ref := v6Ref("life_event", le.UUID)
			title := strings.TrimSpace(v6StringPtr(le.Title))
			if title == "" {
				title = v6HumanizeKey(v6StringPtr(le.Type))
			}
			if title == "" {
				title = "Life event"
			}
			if le.DatePrecision != "" && le.DatePrecision != "day" {
				plan.Report.appendIssue(ImportIssue{
					Record:   ref.String(),
					Field:    "happened_on",
					Category: ImportIssueCategoryTransformed,
					Message:  "date precision was " + le.DatePrecision + "; the first day of the known period was imported",
				})
			}
			mapped := MappedActivity{
				Ref:         ref,
				Contacts:    refs,
				Title:       title,
				Description: strings.TrimSpace(v6StringPtr(le.Narrative)),
				Location:    strings.TrimSpace(v6StringPtr(le.Location)),
				Date:        le.HappenedOn,
			}
			if le.EndedOn != nil {
				mapped.EndDate = *le.EndedOn
			}
			for _, v := range le.Values {
				plan.Report.appendIssue(ImportIssue{
					Record:   ref.String(),
					Field:    "life_event.field." + v.Field,
					Category: ImportIssueCategoryUnsupported,
					Message:  "life-event template field " + v6ValueLabel(v) + " has no neutral home",
				})
			}
			if le.UserWasThere != nil && !*le.UserWasThere {
				plan.Report.appendIssue(ImportIssue{
					Record:   ref.String(),
					Field:    "user_was_there",
					Category: ImportIssueCategoryLossy,
					Message:  "the user was not recorded as present; the event was imported as a normal activity",
				})
			}
			if le.IsInPerson != nil {
				mode := "in person"
				if !*le.IsInPerson {
					mode = "remote"
				}
				plan.Report.appendIssue(ImportIssue{
					Record:   ref.String(),
					Field:    "is_in_person",
					Category: ImportIssueCategoryLossy,
					Message:  "the event was recorded as " + mode + "; the neutral activity has no in-person flag",
				})
			}
			plan.Activities = append(plan.Activities, mapped)
		}

		for _, r := range vault.Reminders {
			if !imported[r.Record] {
				plan.Report.appendIssue(ImportIssue{
					Record:   v6Ref("reminder", r.UUID).String(),
					Field:    "reminder",
					Category: ImportIssueCategorySkipped,
					Message:  "the reminder's record was not imported",
				})
				continue
			}
			if !r.IsActive {
				message := "inactive in Monica"
				if reason := v6StringPtr(r.InactiveReason); reason != "" {
					message += " (" + reason + ")"
				}
				plan.Report.appendIssue(ImportIssue{
					Record:   v6Ref("reminder", r.UUID).String(),
					Field:    "reminder",
					Category: ImportIssueCategorySkipped,
					Message:  message,
				})
				continue
			}
			date := v6StringPtr(r.StartsOn)
			if date == "" && r.Value != nil {
				date = reminderDate[r.Record][v6ReminderDateKey(r.Value.Section, r.Value.Field, r.Value.Row)]
			}
			remindAt, err := parseSourceTime(date)
			if err != nil {
				plan.Report.appendIssue(ImportIssue{
					Record:   v6Ref("reminder", r.UUID).String(),
					Field:    "reminder.date",
					Category: ImportIssueCategoryInvalid,
					Message:  "reminder has no usable date",
				})
				continue
			}
			recurrence, lossy := v6ReminderRecurrence(r.Cadence, r.Interval)
			if recurrence == "" {
				plan.Report.appendIssue(ImportIssue{
					Record:   v6Ref("reminder", r.UUID).String(),
					Field:    "reminder.cadence",
					Category: ImportIssueCategoryUnsupported,
					Message:  "unknown reminder cadence " + r.Cadence,
				})
				continue
			}
			if lossy {
				plan.Report.appendIssue(ImportIssue{
					Record:   v6Ref("reminder", r.UUID).String(),
					Field:    "reminder.interval",
					Category: ImportIssueCategoryLossy,
					Message:  fmt.Sprintf("every %d %s folded to %s", r.Interval, r.Cadence, recurrence),
				})
			}
			if recurrence == "once" && remindAt.Before(now) {
				plan.Report.appendIssue(ImportIssue{
					Record:   v6Ref("reminder", r.UUID).String(),
					Field:    "reminder.date",
					Category: ImportIssueCategorySkipped,
					Message:  "past one-time reminder",
				})
				continue
			}
			remindAt = v6ReminderClock(remindAt, r, plan)
			reoccur := recurrence != "yearly" || contactBirthdays[r.Record] == "" ||
				remindAt.Format("01-02") != contactBirthdays[r.Record]
			plan.Reminders = append(plan.Reminders, MappedReminder{
				Ref:                   v6Ref("reminder", r.UUID),
				Contact:               contactRefs[r.Record],
				Message:               strings.TrimSpace(r.Name),
				RemindAt:              nextRecurrenceOnOrAfter(remindAt, recurrence, now).Format(time.RFC3339),
				Recurrence:            recurrence,
				ReoccurFromCompletion: &reoccur,
			})
		}

		for _, g := range vault.Groups {
			var members []SourceRef
			for _, m := range g.Members {
				if !imported[m.Contact] {
					continue
				}
				if m.LeftOn != nil && strings.TrimSpace(*m.LeftOn) != "" {
					continue
				}
				members = append(members, contactRefs[m.Contact])
			}
			ref := v6Ref("group", g.UUID)
			plan.Circles = append(plan.Circles, MappedCircle{
				Ref:         ref,
				Name:        g.Name,
				Members:     members,
				Description: strings.TrimSpace(v6StringPtr(g.Description)),
			})
			if len(g.Notes) > 0 {
				plan.Report.appendIssue(ImportIssue{
					Record:   ref.String(),
					Field:    "group.notes",
					Category: ImportIssueCategoryUnsupported,
					Message:  fmt.Sprintf("%d group note(s) have no neutral circle home", len(g.Notes)),
				})
			}
			for _, m := range g.Members {
				if m.Role != nil || m.JoinedOn != nil || m.LeftOn != nil {
					plan.Report.appendIssue(ImportIssue{
						Record:   ref.String(),
						Field:    "group.membership",
						Category: ImportIssueCategoryLossy,
						Message:  "membership role and dates fold to plain circle membership",
					})
					break
				}
			}
			if v6StringPtr(g.StartedOn) != "" || v6StringPtr(g.EndedOn) != "" {
				plan.Report.appendIssue(ImportIssue{
					Record:   ref.String(),
					Field:    "group.dates",
					Category: ImportIssueCategoryUnsupported,
					Message:  "the group's start and end dates have no neutral circle home",
				})
			}
			if len(g.Files) > 0 || len(g.LifeEvents) > 0 || len(g.Reminders) > 0 {
				plan.Report.appendIssue(ImportIssue{
					Record:   ref.String(),
					Field:    "group.details",
					Category: ImportIssueCategoryUnsupported,
					Message:  "group files, life events and reminders have no neutral circle home",
				})
			}
		}

		for _, e := range vault.Entities {
			plan.Report.appendIssue(ImportIssue{
				Record:   v6Ref("profile", e.UUID).String(),
				Field:    "profile",
				Category: ImportIssueCategoryUnsupported,
				Message:  fmt.Sprintf("Monica v6 profile %q (%s) has no neutral contact home; not imported", e.Name, e.EntityType),
			})
		}
	}

	categories := make([]string, 0, len(categoryMembers))
	for name := range categoryMembers {
		categories = append(categories, name)
	}
	sort.Strings(categories)
	for _, name := range categories {
		members := make([]SourceRef, 0, len(categoryMembers[name]))
		for _, ref := range categoryMembers[name] {
			members = append(members, ref)
		}
		sort.Slice(members, func(i, j int) bool { return members[i].ExternalID < members[j].ExternalID })
		plan.Tags = append(plan.Tags, MappedTag{
			Ref:      v6Ref("tag", name),
			Name:     name,
			Contacts: members,
		})
	}

	return plan
}

// mapMonicaV6Contact turns one v6 contact into a plan contact. fileURI
// resolves an embedded export file to a data: URI (used for avatars).
func mapMonicaV6Contact(c monica.V6Contact, ref SourceRef, fileURI func(string) (string, string, bool), categoryMembers map[string]map[string]SourceRef, plan *ImportSourcePlan) MappedContact {
	record := &contactmodel.Record{}
	card := contactmodel.Card{}

	name := v6DisplayName(c.NameRepresentations)
	if len(c.NameRepresentations) > 1 {
		plan.Report.appendIssue(ImportIssue{
			Record:   ref.String(),
			Field:    "name_representations",
			Category: ImportIssueCategoryLossy,
			Message:  fmt.Sprintf("only the display name was imported; %d other written, transliterated or phonetic form(s) were not", len(c.NameRepresentations)-1),
		})
	}
	if name != nil {
		nm := &contactmodel.Name{Full: strings.TrimSpace(v6StringPtr(name.FormattedName))}
		add := func(kind, value string) {
			if value = strings.TrimSpace(value); value != "" {
				nm.Components = append(nm.Components, contactmodel.NameComponent{Kind: kind, Value: value})
			}
		}
		add("title", v6StringPtr(name.Prefix))
		add("given", v6StringPtr(name.GivenName))
		add("given2", v6StringPtr(name.AdditionalName))
		add("surname", v6StringPtr(name.FamilyName))
		add("generation", v6StringPtr(name.Suffix))
		add("surname2", v6StringPtr(c.MaidenName))
		if nm.Full != "" || len(nm.Components) > 0 {
			card.Name = nm
		}
	}
	if nick := strings.TrimSpace(v6StringPtr(c.Nickname)); nick != "" {
		card.Nicknames = append(card.Nicknames, contactmodel.Nickname{Name: nick})
	}

	var howWeMet []string
	for _, v := range c.Values {
		label := v6ValueLabel(v)
		switch v.Field {
		case "email":
			if value := v6ScalarString(v.Value); value != "" {
				card.Emails = append(card.Emails, contactmodel.Email{Address: value, Label: label})
			}
		case "phone":
			if value := v6ScalarString(v.Value); value != "" {
				card.Phones = append(card.Phones, contactmodel.Phone{Number: value, Label: label})
			}
		case "website":
			if value := v6ScalarString(v.Value); value != "" {
				card.Links = append(card.Links, contactmodel.Resource{URI: value, Label: label})
			}
		case "address":
			if addr := v6Address(v, plan, ref); addr != nil {
				card.Addresses = append(card.Addresses, *addr)
			}
		case "birthday":
			if date := v6PartialDate(v6ScalarString(v.Value), v.YearUnknown, v.MonthUnknown); date != nil {
				if v6NonGregorianCalendar(v.Calendar) {
					plan.Report.appendIssue(ImportIssue{
						Record:   ref.String(),
						Field:    "value.birthday.calendar",
						Category: ImportIssueCategoryLossy,
						Message:  "the birthday is written in the " + v.Calendar + " calendar; its Gregorian date was imported, so the yearly recurrence will follow the Gregorian calendar",
					})
				}
				card.Anniversaries = append(card.Anniversaries, contactmodel.Anniversary{Kind: "birth", Date: contactmodel.AnniversaryDate{Partial: date}})
			}
		case "description":
			if value := v6ScalarString(v.Value); value != "" {
				if record.Envelope.ContactInformation == "" {
					record.Envelope.ContactInformation = value
				} else {
					record.Envelope.ContactInformation += "\n" + value
				}
			}
		case "job_role":
			if value := v6ScalarString(v.Value); value != "" {
				card.Titles = append(card.Titles, contactmodel.Title{Name: value, Kind: "title"})
			}
		case "organisation":
			if value := v6ScalarString(v.Value); value != "" {
				card.Organizations = append(card.Organizations, contactmodel.Organization{Name: value})
			}
		case "notes", "note":
			if value := v6ScalarString(v.Value); value != "" {
				card.Notes = append(card.Notes, contactmodel.Note{Note: value})
			}
		case "gender":
			if value := v6FirstListItem(v); value != "" {
				record.Envelope.Gender = v6Gender(value)
			}
		case "category", "categories":
			for _, item := range v.ListItems {
				if item = strings.TrimSpace(item); item == "" {
					continue
				}
				if categoryMembers[item] == nil {
					categoryMembers[item] = map[string]SourceRef{}
				}
				categoryMembers[item][ref.ExternalID] = ref
			}
		case "met_on":
			if value := v6ScalarString(v.Value); value != "" {
				howWeMet = append(howWeMet, "Met on "+value)
			}
		case "met_where":
			if value := v6ScalarString(v.Value); value != "" {
				howWeMet = append(howWeMet, value)
			}
		case "met_context":
			if value := v6ScalarString(v.Value); value != "" {
				howWeMet = append(howWeMet, value)
			}
		case "languages_spoken", "languages_to_use":
			for _, lang := range v.ListItems {
				card.PreferredLanguages = append(card.PreferredLanguages, contactmodel.LanguagePref{Language: lang})
			}
		case "hobbies":
			for _, item := range v.ListItems {
				card.PersonalInfo = append(card.PersonalInfo, contactmodel.PersonalInfo{Kind: "hobby", Value: item})
			}
		case "passions", "shared_interests":
			if value := v6ScalarString(v.Value); value != "" {
				card.PersonalInfo = append(card.PersonalInfo, contactmodel.PersonalInfo{Kind: "interest", Value: value})
			}
		case "dietary_preferences", "favourite_dishes", "favourite_drinks", "allergies":
			value := v6PreferenceValue(v)
			if value == "" {
				continue
			}
			category := models.PreferenceCategoryFood
			if v.Field == "favourite_drinks" {
				category = models.PreferenceCategoryDrink
			}
			plan.Preferences = append(plan.Preferences, MappedPreference{
				Ref:      SourceRef{System: "monica", ExternalID: v6ValueRef(ref, v)},
				Contact:  ref,
				Category: category,
				Key:      v.Field,
				Value:    value,
			})
		default:
			plan.Report.appendIssue(ImportIssue{
				Record:   ref.String(),
				Field:    "value." + v.Field,
				Category: ImportIssueCategoryUnsupported,
				Message:  "template field " + label + " has no neutral mapping",
			})
		}
	}
	if c.IsDeceased {
		if death := v6DeathDate(c.DeceasedOn); death != nil {
			card.Anniversaries = append(card.Anniversaries, contactmodel.Anniversary{Kind: contactmodel.AnniversaryKindDeath, Date: contactmodel.AnniversaryDate{Partial: death}})
		} else {
			plan.Report.appendIssue(ImportIssue{
				Record:   ref.String(),
				Field:    "is_deceased",
				Category: ImportIssueCategoryTransformed,
				Message:  "deceased marker without a date is not represented (no neutral home for a bare death flag)",
			})
		}
	}
	if v6StringPtr(c.RemembranceReminder) != "" {
		plan.Report.appendIssue(ImportIssue{
			Record:   ref.String(),
			Field:    "remembrance_reminder",
			Category: ImportIssueCategoryLossy,
			Message:  "the contact's remembrance reminder link has no neutral home; the reminder row itself imports or skips through the reminders list",
		})
	}
	if len(howWeMet) > 0 {
		record.Envelope.HowWeMet = strings.Join(howWeMet, " — ")
	}

	if c.AvatarFile != nil {
		if uri, mime, ok := fileURI(*c.AvatarFile); ok {
			card.Media = append(card.Media, contactmodel.Resource{Kind: "photo", URI: uri, MediaType: mime})
		} else {
			plan.Report.appendIssue(ImportIssue{
				Record:   ref.String(),
				Field:    "photo",
				Category: ImportIssueCategoryTransformed,
				Message:  "avatar file was not present in the export",
			})
		}
	}

	record.Card = card
	mc := MappedContact{Ref: ref, Record: record}
	mc.Archived = c.IsArchived
	mc.Favorite = c.IsFavourite
	return mc
}

func v6DisplayName(names []monica.V6Name) *monica.V6Name {
	for i := range names {
		if names[i].IsDisplay {
			return &names[i]
		}
	}
	if len(names) > 0 {
		return &names[0]
	}
	return nil
}

func v6Address(v monica.V6FieldValue, plan *ImportSourcePlan, ref SourceRef) *contactmodel.Address {
	parts, ok := v.Value.(map[string]any)
	if !ok {
		return nil
	}
	addr := &contactmodel.Address{Contexts: v6Contexts(v.Label, v.LabelWording)}
	add := func(kind, key string) {
		if value := strings.TrimSpace(v6ScalarString(parts[key])); value != "" {
			addr.Components = append(addr.Components, contactmodel.AddressComponent{Kind: kind, Value: value})
		}
	}
	add("name", "street")
	add("postOfficeBox", "po_box")
	add("locality", "city")
	add("region", "region")
	add("postcode", "postal_code")
	add("country", "country")
	if extended := strings.TrimSpace(v6ScalarString(parts["extended"])); extended != "" {
		plan.Report.appendIssue(ImportIssue{
			Record:   ref.String(),
			Field:    "value.address.extended",
			Category: ImportIssueCategoryLossy,
			Message:  "extended street line has no neutral address component; appended to the street line",
		})
		for i := range addr.Components {
			if addr.Components[i].Kind == "name" {
				addr.Components[i].Value += ", " + extended
				break
			}
		}
		if len(addr.Components) == 0 {
			addr.Components = append(addr.Components, contactmodel.AddressComponent{Kind: "name", Value: extended})
		}
	}
	if code := strings.TrimSpace(v6ScalarString(parts["country_code"])); code != "" {
		addr.CountryCode = strings.ToUpper(code)
	}
	return addr
}

func v6Contexts(label, wording *string) []string {
	text := strings.ToLower(strings.TrimSpace(v6StringPtr(label) + " " + v6StringPtr(wording)))
	switch {
	case strings.Contains(text, "work"):
		return []string{"work"}
	case strings.Contains(text, "home"), strings.Contains(text, "personal"):
		return []string{"private"}
	default:
		return nil
	}
}

func v6PartialDate(value string, yearUnknown, monthUnknown bool) *contactmodel.PartialDate {
	value = strings.TrimSpace(value)
	if value == "" {
		return nil
	}
	var year, month, day int
	if _, err := fmt.Sscanf(value, "%d-%d-%d", &year, &month, &day); err != nil {
		if _, err := fmt.Sscanf(value, "--%d-%d", &month, &day); err != nil {
			return nil
		}
	}
	switch {
	case yearUnknown:
		return &contactmodel.PartialDate{Month: &month, Day: &day}
	case monthUnknown:
		return &contactmodel.PartialDate{Year: &year}
	default:
		return &contactmodel.PartialDate{Year: &year, Month: &month, Day: &day}
	}
}

// v6DeathDate converts the export's deceased_on parts to the neutral partial
// date. The export omits unknown parts (year unknown, or only the year); all
// parts missing means there is no date to record.
func v6DeathDate(d *monica.V6DeathDate) *contactmodel.PartialDate {
	if d == nil || (d.Day == nil && d.Month == nil && d.Year == nil) {
		return nil
	}
	partial := &contactmodel.PartialDate{}
	if d.Year != nil {
		year := *d.Year
		partial.Year = &year
	}
	if d.Month != nil {
		month := *d.Month
		partial.Month = &month
	}
	if d.Day != nil {
		day := *d.Day
		partial.Day = &day
	}
	return partial
}

func v6NonGregorianCalendar(calendar string) bool {
	calendar = strings.ToLower(strings.TrimSpace(calendar))
	return calendar != "" && calendar != "gregorian"
}

func v6ValueDate(value any) (string, bool) {
	text := v6ScalarString(value)
	if text == "" {
		return "", false
	}
	if _, err := time.Parse("2006-01-02", text[:min(len(text), 10)]); err != nil {
		return "", false
	}
	return text[:min(len(text), 10)], true
}

func v6MonthDay(date string) string {
	if len(date) < 10 {
		return ""
	}
	return date[5:10]
}

func v6ReminderDateKey(section, field string, row *int) string {
	rowText := ""
	if row != nil {
		rowText = strconv.Itoa(*row)
	}
	return section + "\x00" + field + "\x00" + rowText
}

// v6ValueRef is the stable source ref of one template value. Repeated rows
// of the same field get their row number so each lands as its own record;
// a single (row-less) value keeps the plain section/field ref.
func v6ValueRef(contact SourceRef, v monica.V6FieldValue) string {
	id := contact.ExternalID + "/value/" + v.Section + "/" + v.Field
	if v.Row != nil {
		id += "/" + strconv.Itoa(*v.Row)
	}
	return id
}

// v6ReminderClock applies a reminder's time of day in the reminder's own
// time zone (Monica stores both on the reminder). An unknown zone falls back
// to UTC and an unreadable time keeps midnight; each is named in the loss
// report rather than applied silently.
func v6ReminderClock(day time.Time, r monica.V6Reminder, plan *ImportSourcePlan) time.Time {
	clock := v6StringPtr(r.TimeOfDay)
	if clock == "" {
		return day
	}
	record := v6Ref("reminder", r.UUID).String()
	loc := time.UTC
	if zone := v6StringPtr(r.Timezone); zone != "" {
		if l, err := time.LoadLocation(zone); err == nil {
			loc = l
		} else {
			plan.Report.appendIssue(ImportIssue{
				Record:   record,
				Field:    "reminder.timezone",
				Category: ImportIssueCategoryLossy,
				Message:  "unknown time zone " + zone + "; the time of day was read as UTC",
			})
		}
	}
	date := day.Format("2006-01-02")
	for _, layout := range []string{"2006-01-02 15:04:05", "2006-01-02 15:04"} {
		if t, err := time.ParseInLocation(layout, date+" "+clock, loc); err == nil {
			return t
		}
	}
	plan.Report.appendIssue(ImportIssue{
		Record:   record,
		Field:    "reminder.time_of_day",
		Category: ImportIssueCategoryLossy,
		Message:  "unreadable time of day " + clock + "; the reminder was set for the start of the day",
	})
	return day
}

func v6FilesByUUID(files []monica.V6File) map[string]monica.V6File {
	out := make(map[string]monica.V6File, len(files))
	for _, f := range files {
		out[f.UUID] = f
	}
	return out
}

func v6RelationshipToken(rt monica.V6RelationshipType, found bool) (string, bool) {
	if !found {
		return "related_to", true
	}
	switch strings.ToLower(rt.Key) {
	case "parent_child":
		return "parent_of", false
	case "sibling":
		return "sibling_of", false
	case "spouse":
		return "spouse_of", false
	case "partner", "fiance":
		return "partner_of", rt.Key != "partner"
	case "friend":
		return "friend_of", false
	case "colleague":
		return "coworker_of", false
	case "grandparent_grandchild", "aunt_uncle_niece_nephew", "cousin":
		return "related_to", true
	}
	// A user-defined type often has no key; the export uses its UUID. The
	// roles still describe the two people, so keep the edge and say the type
	// was genericised rather than drop it.
	return "related_to", true
}

func v6ReminderRecurrence(cadence string, interval int) (string, bool) {
	if interval <= 0 {
		interval = 1
	}
	switch strings.ToLower(strings.TrimSpace(cadence)) {
	case "once":
		return "once", false
	case "weekly":
		return "weekly", interval != 1
	case "monthly":
		switch interval {
		case 1:
			return "monthly", false
		case 3:
			return "quarterly", false
		case 6:
			return "six-months", false
		default:
			return "monthly", true
		}
	case "yearly":
		return "yearly", interval != 1
	default:
		return "", false
	}
}

func v6Gender(value string) string {
	switch strings.ToLower(strings.TrimSpace(value)) {
	case "man", "male":
		return "male"
	case "woman", "female":
		return "female"
	case "non-binary", "nonbinary", "non binary":
		return "non_binary"
	}
	return NormalizeGender(value)
}

func v6PreferenceValue(v monica.V6FieldValue) string {
	if value := v6ScalarString(v.Value); value != "" {
		return value
	}
	if len(v.ListItems) > 0 {
		return strings.Join(v.ListItems, ", ")
	}
	return ""
}

func v6FirstListItem(v monica.V6FieldValue) string {
	if len(v.ListItems) > 0 {
		return v.ListItems[0]
	}
	return v6ScalarString(v.Value)
}

func v6ValueLabel(v monica.V6FieldValue) string {
	if label := strings.TrimSpace(v6StringPtr(v.LabelWording)); label != "" {
		return label
	}
	if label := strings.TrimSpace(v6StringPtr(v.Label)); label != "" {
		return label
	}
	if v.Field != "" {
		return v.Field
	}
	return v.Section
}

func v6ScalarString(value any) string {
	switch typed := value.(type) {
	case string:
		return strings.TrimSpace(typed)
	case float64:
		return strconv.FormatFloat(typed, 'f', -1, 64)
	case bool:
		return strconv.FormatBool(typed)
	default:
		return ""
	}
}

func v6StringPtr(p *string) string {
	if p == nil {
		return ""
	}
	return strings.TrimSpace(*p)
}

func v6HumanizeKey(key string) string {
	key = strings.TrimSpace(key)
	if key == "" {
		return ""
	}
	key = strings.ReplaceAll(key, "_", " ")
	return strings.ToUpper(key[:1]) + key[1:]
}

func v6Ref(kind, id string) SourceRef {
	return SourceRef{System: "monica", ExternalID: kind + "/" + id}
}
