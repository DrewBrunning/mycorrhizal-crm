// Package contactmarkdown renders one contact as a self-contained Markdown
// document (issue #3154). It is the single shared renderer: the REST export
// (GET /api/v1/contacts/:id/export.md) calls it, and the MCP tool and every
// client download return its output verbatim, so the same contact, reader
// language and sensitivity scope always produce the same bytes.
//
// The package is pure: it takes an already-assembled, already-filtered
// Document and a language, and touches no database. Ownership scoping and
// sensitivity filtering happen in the assembling query
// (services.BuildContactMarkdownDocument), never here.
package contactmarkdown

import (
	"mycorrhizal/contactmodel"
	"time"
)

// Document is everything the renderer needs. Empty collections render no
// section at all.
type Document struct {
	DisplayName string
	Card        contactmodel.Card
	Envelope    contactmodel.CRMEnvelope

	IsMe        bool
	IsFavourite bool
	IsArchived  bool

	Circles []string
	Tags    []string

	CustomFields []CustomField
	Relations    []Relation
	Entities     []EntityLink
	Notes        []Note
	Activities   []Activity
	LifeEvents   []LifeEvent
	Reminders    []Reminder
	Cadence      *Cadence
	Preferences  []Preference
	Gifts        []Gift
	Occasions    []Occasion
	Attachments  []Attachment
}

// CustomField is one value of an active custom-field definition. Group is the
// definition's display group ("" means ungrouped). Values is already
// formatted for the reader; a multi-valued field has several.
type CustomField struct {
	Group  string
	Label  string
	Values []string
}

// Relation is one confirmed relationship. Type is the stored role token of
// Source relative to Target.
type Relation struct {
	Source      string
	Target      string
	Type        string
	Directional bool
	Start, End  *contactmodel.PartialDate
}

// EntityLink is an organisation, place or pet linked to the contact.
type EntityLink struct {
	Kind      string // organisation|place|pet
	Name      string
	Role      string
	IsPrimary bool
	Period    *contactmodel.TemporalRange
	Details   []Detail
	Notes     string
}

// Detail is one labelled line of an entity. Key is an i18n key under
// contactMarkdown.; Value is user content.
type Detail struct {
	Key   string
	Value string
}

type Note struct {
	Date    time.Time
	Content string
}

type Activity struct {
	Date        time.Time
	EndDate     *time.Time
	Title       string
	Type        string
	Location    string
	Description string
	With        []string
}

type LifeEvent struct {
	Type        string
	Category    string
	Date        *contactmodel.PartialDate
	EndDate     *contactmodel.PartialDate
	Description string
	Related     []string
}

type Reminder struct {
	At         time.Time
	Message    string
	Recurrence string
	Completed  bool
}

type Cadence struct {
	IntervalDays    int
	QualifyingTypes []string
}

type Preference struct {
	Category string
	Key      string
	Value    string
	Level    string
	Notes    string
}

type Gift struct {
	Status      string
	Occasion    string
	Description string
	URL         string
	Notes       string
	Date        *time.Time
	ValueCents  int64
	Currency    string
}

type Occasion struct {
	Label      string
	Kind       string
	Month, Day int
	LeadDays   int
	Inactive   bool
	Notes      string
}

// Attachment is a file the contact has; only its name and size appear.
type Attachment struct {
	Name        string
	ContentType string
	SizeBytes   int64
}
