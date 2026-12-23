package contactmarkdown

import (
	"regexp"
	"strings"
	"testing"
	"time"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"

	"mycorrhizal/contactmodel"
	"mycorrhizal/i18n"
)

func ip(i int) *int { return &i }

func fullDoc() Document {
	ts := "1815-12-10T00:00:00Z"
	at := time.Date(2024, 3, 5, 10, 0, 0, 0, time.UTC)
	end := time.Date(2024, 3, 6, 10, 0, 0, 0, time.UTC)
	return Document{
		DisplayName: "Ada Lovelace",
		IsMe:        true, IsFavourite: true, IsArchived: true,
		Card: contactmodel.Card{
			Name: &contactmodel.Name{
				Full: "Ada King-Noel",
				Components: []contactmodel.NameComponent{
					{Kind: "given", Value: "Ada"}, {Kind: "separator", Value: " "}, {Kind: "surname", Value: "Lovelace"},
				}},
			Nicknames:      []contactmodel.Nickname{{Name: "Countess", Contexts: []string{"private"}}},
			Emails:         []contactmodel.Email{{Address: "ada@example.com", Contexts: []string{"work"}}},
			Phones:         []contactmodel.Phone{{Number: "+44 20 7946 0000"}},
			SocialProfiles: []contactmodel.OnlineService{{Service: "Mastodon", User: "@ada"}},
			Addresses:      []contactmodel.Address{{Full: "1 Analytical Way, London"}},
			Organizations:  []contactmodel.Organization{{Name: "Engine Co", Units: []contactmodel.OrgUnit{{Name: "R&D"}}}},
			Titles:         []contactmodel.Title{{Name: "Mathematician"}},
			Anniversaries: []contactmodel.Anniversary{
				{Kind: "birth", Date: contactmodel.AnniversaryDate{Timestamp: &ts}},
				{Kind: "death", Date: contactmodel.AnniversaryDate{Partial: &contactmodel.PartialDate{Year: ip(1852)}}},
			},
			PersonalInfo: []contactmodel.PersonalInfo{{Kind: "hobby", Value: "Chess", Level: "high"}},
			Keywords:     []string{"vip", "math"},
			SpeakToAs:    &contactmodel.SpeakToAs{Pronouns: []contactmodel.Pronouns{{Pronouns: "she/her"}}},
		},
		Envelope: contactmodel.CRMEnvelope{HowWeMet: "At a salon", Gender: "female"},
		Circles:  []string{"Family"}, Tags: []string{"math"},
		CustomFields: []CustomField{
			{Label: "Favourite colour", Values: []string{"Green"}},
			{Group: "Travel", Label: "Passport", Values: []string{"X1"}},
		},
		Relations: []Relation{{Source: "Ada Lovelace", Target: "Byron", Type: "child_of", Directional: true,
			Start: &contactmodel.PartialDate{Year: ip(1815)}}},
		Entities: []EntityLink{
			{Kind: "organisation", Name: "Engine Co", Role: "founder", IsPrimary: true},
			{Kind: "pet", Name: "Pippin", Details: []Detail{{Key: "entity.species", Value: "Cat"}}},
		},
		Notes:       []Note{{Date: at, Content: "Met at the salon"}},
		Activities:  []Activity{{Date: at, EndDate: &end, Title: "Tea", Location: "London", With: []string{"Charles"}}},
		LifeEvents:  []LifeEvent{{Type: "moved_house", Date: &contactmodel.PartialDate{Year: ip(1840), Month: ip(6)}}},
		Reminders:   []Reminder{{At: at, Message: "Send book", Recurrence: "yearly"}},
		Cadence:     &Cadence{IntervalDays: 30},
		Preferences: []Preference{{Category: "food", Value: "Tea", Level: "low"}},
		Gifts:       []Gift{{Status: "idea", Description: "Notebook", ValueCents: 1250, Currency: "GBP"}},
		Occasions:   []Occasion{{Label: "Name day", Month: 12, Day: 10, LeadDays: 7}},
		Attachments: []Attachment{{Name: "letter.pdf", ContentType: "application/pdf", SizeBytes: 2048}},
	}
}

func TestRender_FullDocumentEnglish(t *testing.T) {
	got := Render(fullDoc(), "en")
	for _, want := range []string{
		"# Ada Lovelace",
		"- **Status:** This is me, Favourite, Archived, Deceased",
		"## Names", "- **Given name:** Ada", "- **Family name:** Lovelace", "- **Full name:** Ada King-Noel",
		"- **Nickname:** Countess (Home)",
		"## Contact methods", "- **Email:** ada@example.com (Work)", "- **Phone:** +44",
		"- **Mastodon:** @ada",
		"## Addresses", "- 1 Analytical Way, London",
		"## Work", "- Engine Co / R\\&D", "- **Job title:** Mathematician",
		"## Organisations", "- **Engine Co** — founder, primary",
		"## Pets", "- **Pippin**", "  - Species: Cat",
		"## Important dates", "- **Birthday:** 1815-12-10", "- **Date of death:** 1852",
		"## Profile", "- **Pronouns:** she/her", "- **How we met:** At a salon", "- **Circles:** Family", "- **Tags:** math", "- **Keywords:** vip",
		"## Interests and expertise", "- **Hobby:** Chess (high)",
		"## Custom fields", "- **Favourite colour:** Green", "### Travel", "- **Passport:** X1",
		"## Relationships", "- Ada Lovelace → child of → Byron (1815 –)",
		"## Timeline", "- **2024-03-05 – 2024-03-06** · Activity: Tea", "  - Location: London", "  - With: Charles",
		"- **2024-03-05** · Note: Met at the salon", "- **1840-06** · Life event: moved house",
		"## Reminders", "- **2024-03-05** · Send book (yearly)",
		"## Contact cadence", "- Every 30 days",
		"## Preferences", "- **food:** Tea (low)",
		"## Gifts", "- **Idea:** Notebook (12.50 GBP)",
		"## Occasions", "- **Name day** — every year on --12-10, reminder 7 days ahead",
		"## Attachments", "- letter.pdf (application/pdf, 2.0 KB)",
	} {
		assert.Contains(t, got, want)
	}
	assert.NotContains(t, got, "contactMarkdown.", "an i18n key leaked into the output")
	assert.True(t, strings.HasSuffix(got, "\n"))
}

func TestRender_LocalisedHeadings(t *testing.T) {
	d := Document{DisplayName: "Ada", Notes: []Note{{Date: time.Date(2024, 1, 2, 0, 0, 0, 0, time.UTC), Content: "Hallo"}}, Cadence: &Cadence{IntervalDays: 7}}
	for lang, heading := range map[string]string{
		"en": "## Timeline", "de": "## Zeitleiste", "it": "## Cronologia", "es": "## Cronología", "fr": "## Chronologie",
		"de-AT": "## Zeitleiste", "xx": "## Timeline", "": "## Timeline",
	} {
		assert.Contains(t, Render(d, lang), heading, lang)
	}
	assert.Contains(t, Render(d, "de"), "Alle 7 Tage")
	assert.Contains(t, Render(d, "de"), "Hallo", "user content stays as written")
}

func TestRender_SingularDayCounts(t *testing.T) {
	d := Document{
		DisplayName: "Ada",
		Cadence:     &Cadence{IntervalDays: 1},
		Occasions:   []Occasion{{Label: "Card", Month: 12, Day: 25, LeadDays: 1}},
	}
	en := Render(d, "en")
	assert.Contains(t, en, "- Every day")
	assert.Contains(t, en, "reminder 1 day ahead")
	nl := Render(d, "nl")
	assert.Contains(t, nl, "- Elke dag")
	assert.Contains(t, nl, "herinnering 1 dag vooraf")
}

func TestRender_EveryLocaleHasEveryKey(t *testing.T) {
	require.NoError(t, i18n.Init())
	for _, lang := range i18n.SupportedLanguages {
		out := Render(fullDoc(), lang)
		assert.NotContains(t, out, "contactMarkdown.", lang)
	}
}

var emptyHeading = regexp.MustCompile(`(?m)^#{2,3} .*\n(\n#{1,3} |\n*\z)`)

func TestRender_NameOnlyHasNoEmptySections(t *testing.T) {
	got := Render(Document{DisplayName: "Solo"}, "en")
	assert.Equal(t, "# Solo\n", got)
	assert.False(t, emptyHeading.MatchString(got))
}

func TestRender_EmptyCollectionsRenderNoSection(t *testing.T) {
	d := fullDoc()
	d.CustomFields = []CustomField{{Label: "Empty", Values: []string{"", "  "}}}
	d.Preferences = []Preference{{Category: "x"}}
	d.Cadence = &Cadence{}
	d.Attachments = []Attachment{{}}
	got := Render(d, "en")
	for _, h := range []string{"## Custom fields", "## Preferences", "## Contact cadence", "## Attachments"} {
		assert.NotContains(t, got, h)
	}
	assert.False(t, emptyHeading.MatchString(got), got)
}

func TestRender_UnnamedFallback(t *testing.T) {
	assert.Equal(t, "# Unbenannter Kontakt\n", Render(Document{}, "de"))
}

func TestRender_PartialDatesKeepPrecision(t *testing.T) {
	cases := map[string]contactmodel.PartialDate{
		"2001-02-03": {Year: ip(2001), Month: ip(2), Day: ip(3)},
		"2001-02":    {Year: ip(2001), Month: ip(2)},
		"2001":       {Year: ip(2001)},
		"--02-03":    {Month: ip(2), Day: ip(3)},
		"--02":       {Month: ip(2)},
		"---03":      {Day: ip(3)},
		"2001-??-03": {Year: ip(2001), Day: ip(3)},
	}
	for want, p := range cases {
		assert.Equal(t, want, partialText(&p))
	}
	assert.Equal(t, "", partialText(nil))
	assert.Equal(t, "", partialText(&contactmodel.PartialDate{}))

	d := Document{DisplayName: "X", Card: contactmodel.Card{Anniversaries: []contactmodel.Anniversary{
		{Kind: "birth", Date: contactmodel.AnniversaryDate{Partial: &contactmodel.PartialDate{Month: ip(2), Day: ip(29)}}},
	}}}
	out := Render(d, "en")
	assert.Contains(t, out, "- **Birthday:** --02-29")
	assert.NotRegexp(t, `\d{4}-02-29`, out, "a year must never be invented")
}

func TestRender_RangeText(t *testing.T) {
	y := func(v int) *contactmodel.PartialDate { return &contactmodel.PartialDate{Year: ip(v)} }
	assert.Equal(t, "2019 – 2024", rangeText(y(2019), y(2024)))
	assert.Equal(t, "2019 –", rangeText(y(2019), nil))
	assert.Equal(t, "– 2024", rangeText(nil, y(2024)))
	assert.Equal(t, "", rangeText(nil, nil))
}

func TestRender_MarkdownInValuesIsEscaped(t *testing.T) {
	hostile := []string{
		"# Heading", "**bold**", "_it_", "[click](javascript:alert(1))", "![img](http://x/y.png)",
		"<script>alert(1)</script>", "a | b", "`code`", "~~strike~~", "&amp; &lt;", "- list", "1. num", "> quote", "=====",
	}
	for _, h := range hostile {
		d := Document{
			DisplayName:  h,
			Card:         contactmodel.Card{Emails: []contactmodel.Email{{Address: h}}},
			Envelope:     contactmodel.CRMEnvelope{HowWeMet: "line one\n" + h + "\n\n## Fake heading"},
			Notes:        []Note{{Date: time.Date(2024, 1, 2, 0, 0, 0, 0, time.UTC), Content: "x\n" + h}},
			CustomFields: []CustomField{{Group: h, Label: h, Values: []string{h}}},
		}
		out := Render(d, "en")
		// Only the renderer's own headings may exist.
		for _, line := range strings.Split(out, "\n") {
			if strings.HasPrefix(line, "#") {
				assert.True(t, line == "# "+leadInline(h) || strings.HasPrefix(line, "## ") && !strings.Contains(line, "Fake") || line == "### "+leadInline(h), "unexpected heading %q for %q", line, h)
			}
			assert.False(t, strings.HasPrefix(strings.TrimLeft(line, " "), "> "), "blockquote injected by %q: %q", h, line)
		}
		assert.NotContains(t, out, "<script>")
		assert.NotRegexp(t, `(^|[^\\\\])\]\(`, out)
		assert.NotRegexp(t, `(?m)^\s*(- list|1\. num|=====)`, strings.ReplaceAll(out, "\\", "§"))
	}
}

func TestRender_FakeHeadingInMultilineValueStaysInsideItem(t *testing.T) {
	d := Document{DisplayName: "X", Envelope: contactmodel.CRMEnvelope{HowWeMet: "a\n## Evil\n# Worse"}}
	out := Render(d, "en")
	assert.NotRegexp(t, `(?m)^\s*#{1,2} (Evil|Worse)`, out)
	assert.Contains(t, out, `\## Evil`)
	assert.Contains(t, out, `\# Worse`)
}

func TestRender_StripsControlAndBidiCharacters(t *testing.T) {
	out := Render(Document{DisplayName: "A\x00B\u202eC\u2066D\x07"}, "en")
	assert.Equal(t, "# ABCD\n", out)
}

func TestRender_NewlineInInlineValueCollapses(t *testing.T) {
	out := Render(Document{DisplayName: "Line1\r\n## Evil"}, "en")
	assert.Equal(t, 1, strings.Count(out, "\n"), out)
}

func TestRender_NoInternalIdentifiers(t *testing.T) {
	d := fullDoc()
	d.Card.UID = "11111111-2222-3333-4444-555555555555"
	d.Card.Emails[0].ID = "e1"
	d.Card.Organizations = append(d.Card.Organizations, contactmodel.Organization{ID: "ent-abc", Name: "Linked Org"})
	d.Card.Addresses = append(d.Card.Addresses, contactmodel.Address{ID: "ent-def", Full: "Linked Place St"})
	out := Render(d, "en")
	assert.NotContains(t, out, "11111111")
	assert.NotRegexp(t, `[0-9a-f]{8}-[0-9a-f]{4}-`, out)
	assert.NotContains(t, out, "ent-")
	assert.NotContains(t, out, "Linked Org", "primary-entity projections render once, under their section")
	assert.NotContains(t, out, "Linked Place St")
}

func TestRender_TimelineOrderNewestFirstUndatedLast(t *testing.T) {
	d := Document{DisplayName: "X",
		Notes: []Note{
			{Date: time.Date(2020, 1, 1, 0, 0, 0, 0, time.UTC), Content: "old"},
			{Date: time.Date(2024, 1, 1, 0, 0, 0, 0, time.UTC), Content: "new"},
		},
		LifeEvents: []LifeEvent{{Type: "undated"}, {Type: "partial", Date: &contactmodel.PartialDate{Month: ip(3), Day: ip(4)}}},
	}
	out := Render(d, "en")
	assert.Less(t, strings.Index(out, "new"), strings.Index(out, "old"))
	assert.Less(t, strings.Index(out, "old"), strings.Index(out, "undated"))
	assert.Contains(t, out, "- **--03-04** · Life event: partial")
	assert.Contains(t, out, "- Life event: undated")
}

func TestRender_Deterministic(t *testing.T) {
	assert.Equal(t, Render(fullDoc(), "fr"), Render(fullDoc(), "fr"))
}

func TestRender_HelpersEdgeCases(t *testing.T) {
	assert.Equal(t, "0 B", humanSize(0))
	assert.Equal(t, "1023 B", humanSize(1023))
	assert.Equal(t, "1.5 MB", humanSize(1536*1024))
	assert.Equal(t, "1.0 GB", humanSize(1<<30))
	assert.Equal(t, "5.00", strings.TrimSpace(money(500, "")))
	assert.Equal(t, "", escapeLineStart(""))
	assert.Equal(t, `1\. x`, escapeLineStart("1. x"))
	assert.Equal(t, `12\) x`, escapeLineStart("12) x"))
	assert.Equal(t, "12 x", escapeLineStart("12 x"))
	assert.Equal(t, `\+ x`, escapeLineStart("+ x"))
}

func TestRender_EntityNotesAndTemporal(t *testing.T) {
	d := Document{DisplayName: "X", Entities: []EntityLink{{Kind: "place", Name: "Home", Notes: "line\n# x",
		Period: &contactmodel.TemporalRange{Start: &contactmodel.PartialDate{Year: ip(2010)}, End: &contactmodel.PartialDate{Year: ip(2015)}}}}}
	out := Render(d, "en")
	assert.Contains(t, out, "## Places")
	assert.Contains(t, out, "- **Home** — 2010 – 2015")
	assert.Contains(t, out, `  - Notes: line  `+"\n"+`  \# x`)
}

func TestRender_RelationSymmetricUsesDoubleArrow(t *testing.T) {
	out := Render(Document{DisplayName: "X", Relations: []Relation{{Source: "A", Target: "B", Type: "spouse_of"}}}, "en")
	assert.Contains(t, out, "- A ↔ spouse of ↔ B")
}

func TestRender_NamesSectionOnlyWhenItAddsInformation(t *testing.T) {
	plain := Document{DisplayName: "Ada Lovelace", Card: contactmodel.Card{Name: &contactmodel.Name{
		Full: "Ada Lovelace", Components: []contactmodel.NameComponent{{Kind: "given", Value: "Ada"}, {Kind: "surname", Value: "Lovelace"}}}}}
	assert.NotContains(t, Render(plain, "en"), "## Names")

	plain.Card.Name.Components = append(plain.Card.Name.Components, contactmodel.NameComponent{Kind: "credential", Value: "FRS"}, contactmodel.NameComponent{Kind: "weird", Value: "?"})
	out := Render(plain, "en")
	assert.Contains(t, out, "## Names")
	assert.Contains(t, out, "- **Given name:** Ada")
	assert.Contains(t, out, "- **Credentials:** FRS")
	assert.Contains(t, out, "- **Name:** ?", "an unknown component kind falls back to a generic label")

	nick := Document{DisplayName: "Ada", Card: contactmodel.Card{Nicknames: []contactmodel.Nickname{{Name: "A"}}}}
	assert.Contains(t, Render(nick, "en"), "- **Nickname:** A")
}

func TestRender_OptionalBranches(t *testing.T) {
	at := time.Date(2024, 3, 5, 0, 0, 0, 0, time.UTC)
	gd := time.Date(2023, 12, 25, 0, 0, 0, 0, time.UTC)
	bad := "not-a-timestamp"
	d := Document{
		DisplayName: "X",
		Card: contactmodel.Card{
			Links:               []contactmodel.Resource{{URI: "https://example.com", Label: "Site", Contexts: []string{"weird"}}},
			Emails:              []contactmodel.Email{{Address: "  "}},
			ImppAddresses:       []contactmodel.OnlineService{{URI: "xmpp:a@b"}},
			OtherOnlineServices: []contactmodel.OnlineService{{Service: "Matrix", URI: "@a:b"}},
			Addresses: []contactmodel.Address{
				{Components: []contactmodel.AddressComponent{{Kind: "number", Value: "1"}, {Kind: "separator", Value: " "}, {Kind: "locality", Value: "London"}, {Kind: "region", Value: " "}}},
				{ID: "blank"},
			},
			Organizations: []contactmodel.Organization{{Name: " "}},
			Titles:        []contactmodel.Title{{Name: "Chair", Kind: "role"}, {Name: " "}},
			Anniversaries: []contactmodel.Anniversary{
				{Kind: "other-kind", Date: contactmodel.AnniversaryDate{Partial: &contactmodel.PartialDate{Year: ip(2000)}}},
				{Kind: "birth", Date: contactmodel.AnniversaryDate{Timestamp: &bad}},
				{Kind: "birth"},
			},
			PreferredLanguages: []contactmodel.LanguagePref{{Language: "fr"}, {Language: " "}},
			Notes:              []contactmodel.Note{{Note: "card note"}, {Note: " "}},
			PersonalInfo:       []contactmodel.PersonalInfo{{Kind: "mystery", Value: "Origami", Level: "extreme"}, {Kind: "hobby", Value: " "}},
			SpeakToAs:          &contactmodel.SpeakToAs{Pronouns: []contactmodel.Pronouns{{Pronouns: " "}}},
		},
		Envelope: contactmodel.CRMEnvelope{WorkInformation: "Works at X", ContactInformation: "Call after 5"},
		Activities: []Activity{
			{Date: at, Title: "Walk", Type: "outdoor", Description: "# fine day"},
			{Date: at, EndDate: &at, Title: "Same day"},
		},
		LifeEvents: []LifeEvent{
			{Category: "career", Description: "- promoted", Date: &contactmodel.PartialDate{Day: ip(9)}},
			{Date: &contactmodel.PartialDate{Year: ip(2001), Day: ip(7)}, EndDate: &contactmodel.PartialDate{Year: ip(2002)}},
		},
		Reminders: []Reminder{{At: at, Message: "Ping", Recurrence: "fortnightly", Completed: true}},
		Cadence:   &Cadence{IntervalDays: 14, QualifyingTypes: []string{"call", "visit"}},
		Preferences: []Preference{
			{Category: "diet", Key: "allergy", Value: "Nuts", Level: "weird", Notes: "serious"},
			{Category: "x", Value: " "},
		},
		Gifts: []Gift{
			{Status: "mystery", Description: "Scarf", Occasion: "Christmas", Date: &gd, URL: "https://shop.example/x", Notes: "red", ValueCents: 5},
			{Status: "idea", Description: " "},
		},
		Occasions: []Occasion{{Label: "Card", Inactive: true, Notes: "post early"}, {Label: " "}},
	}
	out := Render(d, "en")
	for _, want := range []string{
		"- **Link:** https://example.com (Site, weird)",
		"- **Messaging:** xmpp:a@b",
		"- **Matrix:** @a:b",
		"- 1, London",
		"- **Role:** Chair",
		"- **Date:** 2000",
		"- **Languages:** fr",
		"- **Work information:** Works at X",
		"- **Contact information:** Call after 5",
		"- **Notes:** card note",
		"- **Interest:** Origami (extreme)",
		"· Activity: Walk (outdoor)",
		`  - \# fine day`,
		"**---09** · Life event: career",
		`  - \- promoted`,
		"**2001-??-07 – 2002** · Life event\n",
		"· Ping (fortnightly, completed)",
		"- **Counts toward the cadence:** call, visit",
		"- **diet / allergy:** Nuts (weird) — serious",
		"- **mystery:** Scarf (Christmas, 2023-12-25, 0.05, https://shop.example/x) — red",
		"- **Card** — inactive — post early",
	} {
		assert.Contains(t, out, want)
	}
	assert.NotContains(t, out, "## Contact methods\n\n- **Email")
	assert.NotRegexp(t, `(?m)^#{2,3} .*\n\n#`, out)
	assert.Equal(t, "London", AddressText(contactmodel.Address{Components: []contactmodel.AddressComponent{{Kind: "locality", Value: "London"}}}))
	assert.Equal(t, "2001", PartialText(&contactmodel.PartialDate{Year: ip(2001)}))
	assert.Equal(t, "other", (&renderer{lang: "en"}).context("other"))
	assert.Equal(t, "x", (&renderer{lang: "en"}).level("x"))
	_, dated := partialSortKey(&contactmodel.PartialDate{Year: ip(0)})
	assert.False(t, dated)
}

func TestRender_EmptyOptionalEntries(t *testing.T) {
	d := Document{DisplayName: "X", Card: contactmodel.Card{
		Phones:    []contactmodel.Phone{{Number: "1"}},
		Addresses: []contactmodel.Address{{ID: "blank"}},
	}, Entities: []EntityLink{{Kind: "place", Name: "Home", Details: []Detail{{Key: "entity.address", Value: " "}}, Notes: " "}},
		Reminders: []Reminder{{At: time.Now(), Message: "once", Recurrence: "once"}}}
	out := Render(d, "en")
	assert.NotContains(t, out, "## Addresses")
	assert.Contains(t, out, "- **Home**\n")
	assert.NotContains(t, out, "Address:")
	assert.NotContains(t, out, "(once)")
}
