package services

// Edges of search, the timeline and the score helpers, written to raise the
// sensitivity-filter mutation floor (issue #4596).

import (
	"fmt"
	"testing"
	"time"

	"mycorrhizal/contactmodel"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func TestPhoneQueryTokens_NineIsADigit(t *testing.T) {
	digits, _, ok := PhoneQueryTokens("999 009")
	assert.True(t, ok)
	assert.Equal(t, "999009", digits)
}

func TestSearchIndexRebuildStats_Total(t *testing.T) {
	assert.EqualValues(t, 11111, SearchIndexRebuildStats{Contacts: 10000, Notes: 1000, Activities: 100, Entities: 10, FieldValues: 1}.Total())
}

func TestSearch_TwoRunesIsEnough(t *testing.T) {
	w := newSessionWorld(t)
	require.NoError(t, w.db.Create(&models.Contact{UserID: w.user.ID, Firstname: "Bo"}).Error)
	require.NoError(t, w.db.Create(&models.Entity{UserID: w.user.ID, Kind: models.EntityKindOrganisation, Name: "Bo Ltd"}).Error)

	res, err := SearchPage(w.db, w.user.ID, "Bo", 10, 0, nil)
	require.NoError(t, err)
	assert.Len(t, res.Contacts, 1)
	assert.Len(t, res.Entities, 1)
}

func TestTimeline_ExactPageHasNoCursor(t *testing.T) {
	w := newSessionWorld(t)
	contact := models.Contact{UserID: w.user.ID, Firstname: "T"}
	require.NoError(t, w.db.Create(&contact).Error)
	for i := range 3 {
		require.NoError(t, w.db.Create(&models.Note{UserID: w.user.ID, ContactID: &contact.ID,
			Content: fmt.Sprint(i), Date: time.Date(2026, 1, i+1, 0, 0, 0, 0, time.UTC)}).Error)
	}
	q := TimelineQuery{ContactID: &contact.ID, Limit: 3, Now: time.Date(2026, 11, 7, 12, 0, 0, 0, time.UTC)}
	items, cursor, err := ComposeTimeline(w.db, w.user.ID, q)
	require.NoError(t, err)
	assert.Len(t, items, 3)
	assert.Empty(t, cursor)
}

// A circle timeline restricts every source to the circle's members.
func TestTimeline_CircleRestrictsEveryType(t *testing.T) {
	w := newSessionWorld(t)
	now := time.Date(2026, 11, 7, 12, 0, 0, 0, time.UTC)
	member, outsider := models.Contact{UserID: w.user.ID, Firstname: "In"}, models.Contact{UserID: w.user.ID, Firstname: "Out"}
	require.NoError(t, w.db.Create(&member).Error)
	require.NoError(t, w.db.Create(&outsider).Error)
	circle := models.Circle{UserID: w.user.ID, Name: "c"}
	require.NoError(t, w.db.Create(&circle).Error)
	require.NoError(t, w.db.Create(&models.CircleMember{CircleID: circle.ID, UserID: w.user.ID, MemberVCardUID: member.VCardUID}).Error)
	for _, c := range []models.Contact{member, outsider} {
		require.NoError(t, w.db.Create(&models.Note{UserID: w.user.ID, ContactID: &c.ID, Content: c.Firstname, Date: now}).Error)
		require.NoError(t, w.db.Create(&models.LifeEvent{UserID: w.user.ID, EntityID: c.VCardUID, Type: "move"}).Error)
		require.NoError(t, w.db.Create(&models.Gift{UserID: w.user.ID, EntityID: c.VCardUID, Description: c.Firstname, Status: "given", Date: &now}).Error)
		activity := models.Activity{UserID: w.user.ID, Title: c.Firstname, Date: now}
		require.NoError(t, w.db.Create(&activity).Error)
		require.NoError(t, w.db.Model(&activity).Association("Contacts").Append(&c))
	}

	all, _, err := ComposeTimeline(w.db, w.user.ID, TimelineQuery{Now: now, Limit: 50})
	require.NoError(t, err)
	scoped, _, err := ComposeTimeline(w.db, w.user.ID, TimelineQuery{Now: now, Limit: 50, CircleID: circle.ID})
	require.NoError(t, err)
	require.NotEmpty(t, scoped)
	assert.Equal(t, len(all), 2*len(scoped), "half of everything belongs to the member")
}

func TestTimelineLifeEventDate_PartialDates(t *testing.T) {
	now := time.Date(2026, 11, 7, 12, 0, 0, 0, time.UTC)
	year, month, day := 2020, 3, 4
	date := func(d contactmodel.PartialDate) time.Time {
		return timelineLifeEventDate(&models.LifeEvent{Date: &d}, now)
	}
	require.NotPanics(t, func() {
		assert.Equal(t, time.Date(2020, 1, 1, 0, 0, 0, 0, time.UTC), date(contactmodel.PartialDate{Year: &year, Month: &month}))
		assert.Equal(t, time.Date(2020, 1, 1, 0, 0, 0, 0, time.UTC), date(contactmodel.PartialDate{Year: &year, Day: &day}))
	})
	assert.Equal(t, time.Date(2026, 3, 4, 0, 0, 0, 0, time.UTC), date(contactmodel.PartialDate{Month: &month, Day: &day}))
}

func TestScoreWindowSlack(t *testing.T) {
	assert.Equal(t, 48*time.Hour, frequencyWindowSlack)
}
