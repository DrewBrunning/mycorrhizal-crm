package models

// DashboardReminder is one upcoming reminder enriched with its contact's
// display name (M3, M3
// design decision 2) so the dashboard composite's consumer never has to
// issue a second per-reminder contact fetch. Display name is
// nickname-preferred, falling back to firstname+lastname — the same rule
// DashboardPage.tsx's getContactName used client-side.
type DashboardReminder struct {
	Reminder
	ContactName string `json:"contact_name"`
}

// DashboardContactRelationship is the compact "why is this person here"
// read-model carried by every random_contacts entry (issue #1761). It is
// derived from the same cadence computation the cadence view uses, but ships
// day counts rather than timestamps so every client renders the identical
// "due in N days" / "last talked N days ago" line without re-implementing
// the reminder-zone calendar-day rule (ADR 0015).
//
// DaysSinceLastInteraction/DaysUntilDue are pointers so "unknown" (no
// interaction ever / no cadence policy) is distinct from a genuine 0 (today).
// DaysUntilDue is negative when overdue; HasCadence says whether a policy
// exists at all, so a no-policy contact can still show its last interaction.
type DashboardContactRelationship struct {
	HasCadence               bool `json:"has_cadence"`
	DaysSinceLastInteraction *int `json:"days_since_last_interaction,omitempty"`
	DaysUntilDue             *int `json:"days_until_due,omitempty"`
}

// DashboardRandomContact is one random_contacts entry: the contact plus the
// relationship signal the "Stay in Touch" card uses as its reason subtitle
// (issue #1761). Relationship is always present (a zero value means "no
// cadence policy and no interactions yet"), so the block never needs a
// null-check for the object itself.
type DashboardRandomContact struct {
	ContactResponse
	Relationship DashboardContactRelationship `json:"relationship"`
}

// DashboardOverdueCadence mirrors services.OverdueCadence field-for-field
// (same JSON shape, so the frontend's existing OverdueCadence type needs no
// change) — kept as a models-local type rather than importing
// "mycorrhizal/services" here, the same import-cleanliness reasoning
// BriefingCadenceHealth documents in briefing.go. Health reuses
// BriefingCadenceHealth, itself already an exact mirror of
// services.CadenceHealth.
type DashboardOverdueCadence struct {
	Policy         CadencePolicy         `json:"policy"`
	Health         BriefingCadenceHealth `json:"health"`
	ContactID      uint                  `json:"contact_id"`
	ContactName    string                `json:"contact_name"`
	PhotoThumbnail string                `json:"photo_thumbnail,omitempty"`
}

// DashboardOverdueDataDecay mirrors services.OverdueDataDecayPolicy
// field-for-field (same JSON shape), kept as a models-local type rather than
// importing "mycorrhizal/services" here — same import-cleanliness reasoning
// DashboardOverdueCadence documents. Health reuses DataDecayPolicy's own
// DataDecayHealth mirror (data_decay_policy.go), itself already an exact
// mirror of services.DataDecayHealth.
type DashboardOverdueDataDecay struct {
	Policy         DataDecayPolicy `json:"policy"`
	Health         DataDecayHealth `json:"health"`
	ContactID      uint            `json:"contact_id"`
	ContactName    string          `json:"contact_name"`
	PhotoThumbnail string          `json:"photo_thumbnail,omitempty"`
}

// DashboardResponse is the M3 read-only composite of the four data blocks
// the dashboard ("today/overview") screen needs: upcoming birthdays, a
// handful of random contacts (the "stay in touch" nudge), upcoming
// reminders, and overdue cadences. Pure aggregation of existing per-user
// queries, no writes, no cache — the same shape of endpoint as the N2
// briefing composite (briefing_controller.go), just scoped to "what's due
// today" rather than one contact.
//
// No omitempty on any block: an empty dashboard must serialize every field
// as `[]`, never `null`/absent (CLAUDE.md frontend trap 8 — this exact bug
// broke the prep view once already).
type DashboardResponse struct {
	Birthdays         []Birthday                `json:"birthdays"`
	RandomContacts    []DashboardRandomContact  `json:"random_contacts"`
	UpcomingReminders []DashboardReminder       `json:"upcoming_reminders"`
	Overdue           []DashboardOverdueCadence `json:"overdue"`
	// Favorites (issue #173): the user's favorite, non-archived contacts,
	// sorted by name — a quick-access block alongside the "stay in touch"
	// nudge. Same no-omitempty discipline as every other block.
	Favorites []ContactResponse `json:"favorites"`
	// ReachOutSuggestions (issue #177): pending event-driven reach-out
	// suggestions (org/title/address change detected). Same no-omitempty
	// discipline as every other block.
	ReachOutSuggestions []ReachOutSuggestionResponse `json:"reach_out_suggestions"`
	// ContactSyncConflicts (issue #395): pending CardDAV sync conflicts — a
	// remote change overwrote a local edit and the notice is the only record
	// of it. Same no-omitempty discipline as every other block.
	ContactSyncConflicts []ContactSyncConflictResponse `json:"contact_sync_conflicts"`
	// DataDecayOverdue (issue #352): contacts whose info is due for
	// re-verification. Same no-omitempty discipline as every other block.
	DataDecayOverdue []DashboardOverdueDataDecay `json:"data_decay_overdue"`

	// Issue #1791: every list block above is capped server-side (see
	// controllers.DashboardSectionLimit); these are each block's size BEFORE
	// the cap, so a client can render "showing N of total". When the block
	// is not truncated the total equals its length.
	BirthdaysTotal            int `json:"birthdays_total"`
	UpcomingRemindersTotal    int `json:"upcoming_reminders_total"`
	OverdueTotal              int `json:"overdue_total"`
	ReachOutSuggestionsTotal  int `json:"reach_out_suggestions_total"`
	ContactSyncConflictsTotal int `json:"contact_sync_conflicts_total"`
	DataDecayOverdueTotal     int `json:"data_decay_overdue_total"`

	// Issue #3254: one-line summary strip counts. ContactsTotal is the
	// caller's non-archived contacts (the contacts list's default total);
	// FavoritesTotal is the true count behind the capped Favorites block;
	// RemindersDueWeekTotal counts open reminders due from the start of the
	// viewer's today through the end of day 7 (not UpcomingRemindersTotal,
	// which includes overdue ones). Always present, 0 when empty.
	ContactsTotal         int `json:"contacts_total"`
	FavoritesTotal        int `json:"favorites_total"`
	RemindersDueWeekTotal int `json:"reminders_due_week_total"`
}
