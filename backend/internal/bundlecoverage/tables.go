// Package bundlecoverage is the shared registry of persisted tables the
// account bundle is expected to carry. It exists so the model-level
// completeness test (models/account_bundle_completeness_test.go) and the
// services round-trip breadth test can agree on one list: every model in
// models.bundleCovered must appear here exactly once, and the round-trip test
// seeds and counts every entry.
//
// This package is test support only. No production code imports it.
package bundlecoverage

// Table is one bundleCovered model and the migrated table it persists to.
type Table struct {
	// Model is the Go model name, the key used by models.bundleCovered.
	Model string
	// Table is the migrated table name, so failures name the physical table.
	Table string
	// ExportOnly marks a table whose portable content the bundle carries but
	// whose rows the import deliberately does not recreate. Every export-only
	// entry needs a Reason; everything else must round-trip row for row.
	ExportOnly bool
	// Reason explains an ExportOnly classification.
	Reason string
}

// Tables is the one entry per bundleCovered model.
var Tables = []Table{
	{Model: "Activity", Table: "activities"},
	{Model: "Attachment", Table: "attachments", ExportOnly: true,
		Reason: "v1 carries attachment metadata only; the bytes are not embedded (AccountBundleOmissions.Attachments) so the import cannot recreate a usable row"},
	{Model: "CadencePolicy", Table: "cadence_policies"},
	{Model: "Circle", Table: "circles"},
	{Model: "CircleMember", Table: "circle_members"},
	{Model: "Contact", Table: "contacts"},
	{Model: "ContactFieldOverride", Table: "contact_field_overrides"},
	{Model: "ContactTag", Table: "contact_tags"},
	{Model: "ConversationAgenda", Table: "conversation_agenda"},
	{Model: "DataDecayPolicy", Table: "data_decay_policies"},
	{Model: "Entity", Table: "entities"},
	{Model: "ContactEntityLink", Table: "contact_entity_links"},
	{Model: "FieldDefinition", Table: "field_definitions"},
	{Model: "FieldValue", Table: "field_values"},
	{Model: "Gift", Table: "gifts"},
	{Model: "Household", Table: "households"},
	{Model: "HouseholdMember", Table: "household_members"},
	{Model: "LifeEvent", Table: "life_events"},
	{Model: "Note", Table: "notes"},
	{Model: "ActivityImage", Table: "activity_images"},
	{Model: "NoteImage", Table: "note_images"},
	{Model: "ContactImage", Table: "contact_images"},
	{Model: "OccasionEvent", Table: "occasion_events"},
	{Model: "OccasionEventAttendee", Table: "occasion_event_attendees"},
	{Model: "OccasionObligation", Table: "occasion_obligations"},
	{Model: "Preference", Table: "preferences"},
	{Model: "RelationshipEdge", Table: "relationship_edges"},
	{Model: "Reminder", Table: "reminders"},
	{Model: "ReminderCompletion", Table: "reminder_completions"},
	{Model: "Tag", Table: "tags"},
}
