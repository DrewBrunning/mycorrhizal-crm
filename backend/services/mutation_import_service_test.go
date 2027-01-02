package services

import (
	"strings"
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/jscontact"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// The issue #4650 survivors in import_service.go: file-size/row limits, phone
// and control-character boundaries, and the flat merge field set.

func TestMutationImportService_SizeConstantsAndRowBoundary(t *testing.T) {
	assert.Equal(t, 20*1024*1024, MaxCSVSize)
	assert.Equal(t, 50*1024*1024, MaxVCFSize)

	// Exactly MaxCSVRows is accepted; the guard rejects only *more* than the cap.
	var b strings.Builder
	b.WriteString("First Name\n")
	for i := 0; i < MaxCSVRows; i++ {
		b.WriteString("Ada\n")
	}
	headers, rows, _, err := ParseCSVWithDiagnostics(strings.NewReader(b.String()))
	require.NoError(t, err)
	assert.Equal(t, []string{"First Name"}, headers)
	assert.Len(t, rows, MaxCSVRows)

	b.WriteString("Over\n")
	_, _, _, err = ParseCSVWithDiagnostics(strings.NewReader(b.String()))
	require.Error(t, err)
	assert.Contains(t, err.Error(), "too many rows")
}

func TestMutationImportService_ParseJSContactUIDHandling(t *testing.T) {
	db := setupSourceImportTestDB(t)
	user := createSourceImportUser(t, db)

	t.Run("preserves the card's own UID", func(t *testing.T) {
		rec := &contactmodel.Record{Card: contactmodel.Card{
			UID:  "11111111-1111-4111-8111-111111111111",
			Name: &contactmodel.Name{Components: []contactmodel.NameComponent{{Kind: "given", Value: "Ada"}}},
		}}
		raw, _, err := jscontact.Adapter{}.Export(rec)
		require.NoError(t, err)
		contacts, _, _, err := ParseJSContact(strings.NewReader(string(raw)), db, user.ID)
		require.NoError(t, err)
		require.Len(t, contacts, 1)
		assert.Equal(t, rec.Card.UID, contacts[0].Contact.VCardUID)
	})

	t.Run("mints a UID when the card has none", func(t *testing.T) {
		rec := &contactmodel.Record{Card: contactmodel.Card{
			Name: &contactmodel.Name{Components: []contactmodel.NameComponent{{Kind: "given", Value: "Ben"}}},
		}}
		raw, _, err := jscontact.Adapter{}.Export(rec)
		require.NoError(t, err)
		contacts, _, _, err := ParseJSContact(strings.NewReader(string(raw)), db, user.ID)
		require.NoError(t, err)
		require.Len(t, contacts, 1)
		assert.NotEmpty(t, contacts[0].Contact.VCardUID)
	})
}

func TestMutationImportService_SuggestGroupedMappingGroupZeroRejected(t *testing.T) {
	// "Email 0 - Value" parses but group indexes are 1-based; idx-1 would be -1.
	_, _, ok := suggestGroupedMapping("Email 0 - Value")
	assert.False(t, ok)
}

func TestMutationImportService_ContactToPreviewMapGroupingKeys(t *testing.T) {
	empty := ContactToPreviewMap(&models.Contact{Firstname: "Ada"})
	_, hasCircles := empty["circles"]
	_, hasTags := empty["tags"]
	assert.False(t, hasCircles, "empty circles must omit the key")
	assert.False(t, hasTags, "empty tags must omit the key")

	populated := ContactToPreviewMap(&models.Contact{
		Circles:      []string{"Family", "Work"},
		ImportedTags: []string{"vegan"},
	})
	assert.Equal(t, "Family, Work", populated["circles"])
	assert.Equal(t, "vegan", populated["tags"])
}

func TestMutationImportService_SanitizeControlCharacterBoundaries(t *testing.T) {
	cases := []string{"\u001f", "\u007f", "\u009f", "a\u001fb\u007fc\u009fd"}
	want := []string{"", "", "", "abcd"}
	for i, in := range cases {
		got, changed := sanitizeImportedText(in)
		assert.Equal(t, want[i], got, "input %q", in)
		assert.True(t, changed, "input %q", in)
	}
	// Tab/LF/CR remain untouched at the excluded edges.
	got, changed := sanitizeImportedText("a\tb\nc\r")
	assert.Equal(t, "a\tb\nc\r", got)
	assert.False(t, changed)
}

func TestMutationImportService_ValidateImportedContactSkipsBlankPhone(t *testing.T) {
	errs := ValidateImportedContact(&models.Contact{
		Firstname: "Ada",
		Phones:    []models.ContactPhone{{Type: "cell", Value: ""}},
	})
	assert.Empty(t, errs, "a blank phone entry must not be rejected as an invalid phone")
}

func TestMutationImportService_IsValidPhoneBoundaries(t *testing.T) {
	cases := []struct {
		phone string
		want  bool
	}{
		{"+1234", true},                  // '+' supplies the fifth char
		{"01234", true},                  // leading zero counted
		{"56789", true},                  // trailing nine counted
		{"12345", true},                  // exactly 5
		{"12345678901234567890", true},   // exactly 20
		{"1234", false},                  // too short
		{"123456789012345678901", false}, // too long
		{"abcde", false},                 // letters are not digits
		{"1234-", false},                 // punctuation must not be retained
	}
	for _, tc := range cases {
		assert.Equal(t, tc.want, IsValidPhone(tc.phone), "phone %q", tc.phone)
	}
}

func TestMutationImportService_DetectDuplicateRequiresBothNameParts(t *testing.T) {
	db := setupSourceImportTestDB(t)
	user := createSourceImportUser(t, db)
	existing := models.Contact{UserID: user.ID, Firstname: "Alice", Lastname: ""}
	require.NoError(t, db.Create(&existing).Error)

	// Only firstname is supplied: a name match needs both parts, so this is not
	// a duplicate of the seeded Alice-with-empty-lastname.
	match := DetectDuplicate(db, user.ID, "Alice", "", "", "")
	assert.Nil(t, match)
}

func TestMutationImportService_BuildContactFromRowMissingAndOutOfRangeColumns(t *testing.T) {
	headers := []string{"First Name", "Email"}
	mappings := []models.ColumnMapping{
		{CSVColumn: "First Name", ContactField: "firstname"},
		// Neither column is present on the header row: must yield empty values,
		// not index 0 or an out-of-range panic.
		{CSVColumn: "Missing", ContactField: "email"},
	}

	c := BuildContactFromRow(1, headers, []string{"Ada"}, mappings)
	assert.Equal(t, "Ada", c.Firstname)
	assert.Empty(t, c.Emails)

	// Header exists at index 1 but the row has only one cell: index == len(row).
	c = BuildContactFromRow(1, headers, []string{"Ada"}, []models.ColumnMapping{
		{CSVColumn: "First Name", ContactField: "firstname"},
		{CSVColumn: "Email", ContactField: "email"},
	})
	assert.Empty(t, c.Emails)
}

func TestMutationImportService_BuildContactFromRowDuplicateGroupBumpUsesNextLabel(t *testing.T) {
	// Two value columns manually mapped to the same group: the second must bump
	// to group 1 so the group-1 label applies, rather than decrementing to -1.
	headers := []string{"Phone A", "Phone B", "Phone Label 1"}
	row := []string{"1111111", "2222222", "work"}
	mappings := []models.ColumnMapping{
		{CSVColumn: "Phone A", ContactField: "phone", Group: 0},
		{CSVColumn: "Phone B", ContactField: "phone", Group: 0},
		{CSVColumn: "Phone Label 1", ContactField: "phone_label", Group: 1},
	}

	c := BuildContactFromRow(1, headers, row, mappings)
	require.Len(t, c.Phones, 2)
	assert.Equal(t, "cell", c.Phones[0].Type)
	assert.Equal(t, "work", c.Phones[1].Type)
}

func TestMutationImportService_MergeImportedFlatFieldsEveryScalar(t *testing.T) {
	t.Run("non-empty incoming fields overwrite", func(t *testing.T) {
		existing := &models.Contact{
			Address:            "old address",
			WorkInformation:    "old work",
			Gender:             "old gender",
			ContactInformation: "old contact",
			ImportedTags:       []string{"old-tag"},
			MiddleName:         "old middle",
			Prefix:             "old prefix",
			Suffix:             "old suffix",
			Department:         "old dept",
			Role:               "old role",
			Anniversary:        "old anniversary",
			VCardExtra:         "old vcard-extra",
		}
		incoming := &models.Contact{
			Address:            "new address",
			WorkInformation:    "new work",
			Gender:             "new gender",
			ContactInformation: "new contact",
			ImportedTags:       []string{"new-tag"},
			MiddleName:         "new middle",
			Prefix:             "new prefix",
			Suffix:             "new suffix",
			Department:         "new dept",
			Role:               "new role",
			Anniversary:        "new anniversary",
			VCardExtra:         "new vcard-extra",
		}
		mergeImportedFlatFields(existing, incoming)
		assert.Equal(t, incoming.Address, existing.Address)
		assert.Equal(t, incoming.WorkInformation, existing.WorkInformation)
		assert.Equal(t, incoming.Gender, existing.Gender)
		assert.Equal(t, incoming.ContactInformation, existing.ContactInformation)
		assert.Equal(t, incoming.ImportedTags, existing.ImportedTags)
		assert.Equal(t, incoming.MiddleName, existing.MiddleName)
		assert.Equal(t, incoming.Prefix, existing.Prefix)
		assert.Equal(t, incoming.Suffix, existing.Suffix)
		assert.Equal(t, incoming.Department, existing.Department)
		assert.Equal(t, incoming.Role, existing.Role)
		assert.Equal(t, incoming.Anniversary, existing.Anniversary)
		assert.Equal(t, incoming.VCardExtra, existing.VCardExtra)
	})

	t.Run("empty incoming tags preserve existing", func(t *testing.T) {
		existing := &models.Contact{ImportedTags: []string{"keep"}}
		mergeImportedFlatFields(existing, &models.Contact{})
		assert.Equal(t, []string{"keep"}, existing.ImportedTags)
	})
}

func TestMutationImportService_ContactsMatchWithinBatchBoundaries(t *testing.T) {
	// Same firstname but blank lastname on both sides: needs both non-empty.
	a := &models.Contact{Firstname: "Same"}
	b := &models.Contact{Firstname: "Same"}
	assert.False(t, contactsMatchWithinBatch(a, b))

	// Same valid phone with different names matches via PhoneKey.
	c := &models.Contact{Firstname: "One", Phones: []models.ContactPhone{{Value: "+1 (800) 555-1234"}}}
	d := &models.Contact{Firstname: "Two", Phones: []models.ContactPhone{{Value: "8005551234"}}}
	assert.True(t, contactsMatchWithinBatch(c, d))
}
