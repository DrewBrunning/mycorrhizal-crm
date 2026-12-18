package services

import (
	"testing"
	"time"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

func ip(i int) *int { return &i }

func seedPet(t *testing.T, db *gorm.DB, userID uint, name, sensitivity string, birth, death *contactmodel.PartialDate) models.Entity {
	t.Helper()
	e := models.Entity{UserID: userID, Kind: models.EntityKindPet, Name: name, Sensitivity: sensitivity}
	require.NoError(t, e.SetCore(&models.PetCore{Species: "dog", Birth: birth, Death: death}))
	require.NoError(t, db.Create(&e).Error)
	return e
}

func petItems(bs []models.Birthday) []models.Birthday {
	var out []models.Birthday
	for _, b := range bs {
		if b.Kind == "pet" {
			out = append(out, b)
		}
	}
	return out
}

func TestPetBirthdays_DerivedFromStoredPartialDate(t *testing.T) {
	db, _ := setupRouter(t)
	user := models.User{Username: "petb", Password: "password123", Email: "petb@example.com"}
	require.NoError(t, db.Create(&user).Error)
	other := models.User{Username: "petb2", Password: "password123", Email: "petb2@example.com"}
	require.NoError(t, db.Create(&other).Error)
	now := time.Date(2026, 4, 10, 9, 0, 0, 0, time.UTC)

	rex := seedPet(t, db, user.ID, "Rex", "normal", &contactmodel.PartialDate{Year: ip(2019), Month: ip(4), Day: ip(12)}, nil)
	seedPet(t, db, user.ID, "Yearless", "normal", &contactmodel.PartialDate{Month: ip(4), Day: ip(15)}, nil)
	seedPet(t, db, user.ID, "NoDay", "normal", &contactmodel.PartialDate{Year: ip(2020), Month: ip(4)}, nil)
	seedPet(t, db, user.ID, "NoBirth", "normal", nil, nil)
	seedPet(t, db, user.ID, "Departed", "normal", &contactmodel.PartialDate{Year: ip(2010), Month: ip(4), Day: ip(11)}, &contactmodel.PartialDate{Year: ip(2024)})
	gone := seedPet(t, db, user.ID, "Deleted", "normal", &contactmodel.PartialDate{Year: ip(2015), Month: ip(4), Day: ip(11)}, nil)
	require.NoError(t, db.Delete(&gone).Error)
	seedPet(t, db, other.ID, "Theirs", "normal", &contactmodel.PartialDate{Year: ip(2015), Month: ip(4), Day: ip(11)}, nil)
	seedPet(t, db, user.ID, "Hidden", "private", &contactmodel.PartialDate{Year: ip(2015), Month: ip(4), Day: ip(13)}, nil)
	seedPet(t, db, user.ID, "Vault", "secret", &contactmodel.PartialDate{Year: ip(2015), Month: ip(4), Day: ip(14)}, nil)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice", Birthday: "1990-04-20"}
	require.NoError(t, db.Create(&contact).Error)

	t.Run("pets are opt-in; default result is contacts only", func(t *testing.T) {
		got, err := GetUpcomingBirthdays(db, user.ID, now)
		require.NoError(t, err)
		require.Len(t, got, 1)
		assert.Equal(t, "contact", got[0].Type)
		assert.Empty(t, got[0].Kind)
		assert.Empty(t, got[0].EntityID)
		assert.Nil(t, got[0].Age)
	})

	t.Run("owner pets with month+day, alive, not deleted, normal sensitivity", func(t *testing.T) {
		got, err := GetUpcomingBirthdaysWithOptions(db, user.ID, now, BirthdayOptions{IncludePets: true})
		require.NoError(t, err)
		pets := petItems(got)
		require.Len(t, pets, 2)
		assert.Equal(t, "Rex", pets[0].Name)
		assert.Equal(t, rex.ID, pets[0].EntityID)
		assert.Equal(t, "pet", pets[0].Type)
		assert.Equal(t, "2026-04-12", pets[0].NextDate)
		require.NotNil(t, pets[0].Age)
		assert.Equal(t, 7, *pets[0].Age)
		assert.Equal(t, "Yearless", pets[1].Name)
		assert.Equal(t, "2026-04-15", pets[1].NextDate)
		assert.Nil(t, pets[1].Age, "no birth year, no age")
		assert.Equal(t, "--04-15", pets[1].Birthday)
		// merged and sorted with the contact (20 Apr) after the pets
		require.Len(t, got, 3)
		assert.Equal(t, "Alice", got[2].Name)
	})

	t.Run("include_sensitive re-includes private and secret", func(t *testing.T) {
		got, err := GetUpcomingBirthdaysWithOptions(db, user.ID, now, BirthdayOptions{IncludePets: true, IncludeSensitive: true})
		require.NoError(t, err)
		var names []string
		for _, p := range petItems(got) {
			names = append(names, p.Name)
		}
		assert.Equal(t, []string{"Rex", "Hidden", "Vault", "Yearless"}, names)
	})
}

func TestPetBirthdays_LeapDayMatchesContactBehaviour(t *testing.T) {
	db, _ := setupRouter(t)
	user := models.User{Username: "petleap", Password: "password123", Email: "petleap@example.com"}
	require.NoError(t, db.Create(&user).Error)
	seedPet(t, db, user.ID, "Leapy", "normal", &contactmodel.PartialDate{Year: ip(2020), Month: ip(2), Day: ip(29)}, nil)
	contact := models.Contact{UserID: user.ID, Firstname: "LeapC", Birthday: "2020-02-29"}
	require.NoError(t, db.Create(&contact).Error)

	for _, tc := range []struct {
		now      time.Time
		wantDate string
		wantAge  int
	}{
		{time.Date(2027, 3, 1, 8, 0, 0, 0, time.UTC), "2027-03-01", 7}, // non-leap: celebrated 1 March, today
		{time.Date(2027, 2, 20, 8, 0, 0, 0, time.UTC), "2027-03-01", 7},
	} {
		got, err := GetUpcomingBirthdaysWithOptions(db, user.ID, tc.now, BirthdayOptions{IncludePets: true})
		require.NoError(t, err)
		pets := petItems(got)
		require.Len(t, pets, 1, tc.now.String())
		assert.Equal(t, tc.wantDate, pets[0].NextDate)
		require.NotNil(t, pets[0].Age)
		assert.Equal(t, tc.wantAge, *pets[0].Age)
		assert.Equal(t, DaysUntilBirthday("2020-02-29", tc.now), DaysUntilBirthday(pets[0].Birthday, tc.now))
	}
}

func TestPetBirthdays_CapAppliesAcrossContactsAndPets(t *testing.T) {
	db, _ := setupRouter(t)
	user := models.User{Username: "petcap", Password: "password123", Email: "petcap@example.com"}
	require.NoError(t, db.Create(&user).Error)
	now := time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)
	for i := 0; i < 4; i++ {
		d := now.AddDate(0, 0, 20+i)
		require.NoError(t, db.Create(&models.Contact{UserID: user.ID, Firstname: "C", Birthday: d.Format("2006-01-02")}).Error)
	}
	for i := 0; i < 4; i++ {
		d := now.AddDate(0, 0, 25+i)
		seedPet(t, db, user.ID, "P", "normal", &contactmodel.PartialDate{Year: ip(2020), Month: ip(int(d.Month())), Day: ip(d.Day())}, nil)
	}
	got, err := GetUpcomingBirthdaysWithOptions(db, user.ID, now, BirthdayOptions{IncludePets: true})
	require.NoError(t, err)
	assert.Len(t, got, 5, "beyond two weeks the top-5 cap spans contacts and pets together")
	assert.Len(t, petItems(got), 1)
}

func TestPetBirthdays_FollowTheBirthdayFilterThroughLinks(t *testing.T) {
	db, _ := setupRouter(t)
	user := models.User{Username: "petfilt", Password: "password123", Email: "petfilt@example.com"}
	require.NoError(t, db.Create(&user).Error)
	now := time.Date(2026, 6, 10, 12, 0, 0, 0, time.UTC)
	kids := models.Circle{UserID: user.ID, Name: "Kids"}
	require.NoError(t, db.Create(&kids).Error)
	kid := models.Contact{UserID: user.ID, Firstname: "Kid"}
	adult := models.Contact{UserID: user.ID, Firstname: "Adult"}
	require.NoError(t, db.Create(&kid).Error)
	require.NoError(t, db.Create(&adult).Error)
	require.NoError(t, db.Create(&models.CircleMember{CircleID: kids.ID, UserID: user.ID, MemberVCardUID: kid.VCardUID}).Error)

	b := &contactmodel.PartialDate{Year: ip(2020), Month: ip(6), Day: ip(12)}
	link := func(e models.Entity, c models.Contact) {
		require.NoError(t, db.Create(&models.ContactEntityLink{UserID: user.ID, ContactVCardUID: c.VCardUID, EntityID: e.ID, Kind: e.Kind, Role: "owner", Sensitivity: "normal"}).Error)
	}
	kidsPet := seedPet(t, db, user.ID, "KidsPet", "normal", b, nil)
	adultsPet := seedPet(t, db, user.ID, "AdultsPet", "normal", b, nil)
	seedPet(t, db, user.ID, "Stray", "normal", b, nil)
	link(kidsPet, kid)
	link(adultsPet, adult)

	names := func() []string {
		got, err := GetUpcomingBirthdaysWithOptions(db, user.ID, now, BirthdayOptions{IncludePets: true})
		require.NoError(t, err)
		var out []string
		for _, p := range petItems(got) {
			out = append(out, p.Name)
		}
		return out
	}
	set := func(mode string) {
		require.NoError(t, ReplaceBirthdayFilter(db, user.ID, BirthdayFilterSelection{Mode: mode, CircleIDs: []string{kids.ID}}))
	}
	assert.ElementsMatch(t, []string{"KidsPet", "AdultsPet", "Stray"}, names())
	set(models.BirthdayFilterModeInclude)
	assert.Equal(t, []string{"KidsPet"}, names(), "include: only pets linked to a selected contact; unlinked omitted")
	set(models.BirthdayFilterModeExclude)
	assert.ElementsMatch(t, []string{"AdultsPet", "Stray"}, names(), "exclude: unlinked kept, excluded-only pets dropped")
}

func TestPetBirthdays_WindowAndUndecodableCore(t *testing.T) {
	db, _ := setupRouter(t)
	user := models.User{Username: "petwin", Password: "password123", Email: "petwin@example.com"}
	require.NoError(t, db.Create(&user).Error)
	now := time.Date(2026, 4, 10, 9, 0, 0, 0, time.UTC)

	seedPet(t, db, user.ID, "NextMonth", "normal", &contactmodel.PartialDate{Year: ip(2020), Month: ip(5), Day: ip(2)}, nil)
	seedPet(t, db, user.ID, "Earlier", "normal", &contactmodel.PartialDate{Year: ip(2020), Month: ip(4), Day: ip(2)}, nil)
	seedPet(t, db, user.ID, "Far", "normal", &contactmodel.PartialDate{Year: ip(2020), Month: ip(9), Day: ip(2)}, nil)
	seedPet(t, db, user.ID, "BadDay", "normal", &contactmodel.PartialDate{Year: ip(2020), Month: ip(4), Day: ip(40)}, nil)
	seedPet(t, db, user.ID, "BadMonth", "normal", &contactmodel.PartialDate{Year: ip(2020), Month: ip(13), Day: ip(2)}, nil)
	broken := seedPet(t, db, user.ID, "Broken", "normal", &contactmodel.PartialDate{Month: ip(4), Day: ip(12)}, nil)
	require.NoError(t, db.Model(&models.Entity{}).Where("id = ?", broken.ID).UpdateColumn("core", "not json").Error)

	got, err := GetUpcomingBirthdaysWithOptions(db, user.ID, now, BirthdayOptions{IncludePets: true})
	require.NoError(t, err)
	var names []string
	for _, p := range petItems(got) {
		names = append(names, p.Name)
	}
	assert.Equal(t, []string{"NextMonth"}, names, "only the current-month-from-today and next-month window, like contacts; an undecodable core is skipped")
}

// Calls upcomingPetBirthdays directly: the contact query shares the circle
// tables, so going through the public entry would fail there first.
func TestPetBirthdays_StorageFailuresAreReturned(t *testing.T) {
	now := time.Date(2026, 6, 10, 12, 0, 0, 0, time.UTC)
	setup := func(t *testing.T) (*gorm.DB, models.User) {
		db, _ := setupRouter(t)
		user := models.User{Username: "petfail", Password: "password123", Email: "petfail@example.com"}
		require.NoError(t, db.Create(&user).Error)
		seedPet(t, db, user.ID, "Rex", "normal", &contactmodel.PartialDate{Month: ip(6), Day: ip(12)}, nil)
		return db, user
	}
	t.Run("entities", func(t *testing.T) {
		db, user := setup(t)
		dbtest.HideTable(t, db, "entities")
		_, err := upcomingPetBirthdays(db, user.ID, now, false)
		assert.Error(t, err)
	})
	t.Run("filter load", func(t *testing.T) {
		db, user := setup(t)
		dbtest.HideTable(t, db, "circles")
		_, err := upcomingPetBirthdays(db, user.ID, now, false)
		assert.Error(t, err)
	})
	for _, table := range []string{"contact_entity_links", "circle_members"} {
		t.Run(table, func(t *testing.T) {
			db, user := setup(t)
			c := models.Circle{UserID: user.ID, Name: "C"}
			require.NoError(t, db.Create(&c).Error)
			require.NoError(t, ReplaceBirthdayFilter(db, user.ID, BirthdayFilterSelection{Mode: models.BirthdayFilterModeExclude, CircleIDs: []string{c.ID}}))
			dbtest.HideTable(t, db, table)
			_, err := upcomingPetBirthdays(db, user.ID, now, false)
			assert.Error(t, err)
		})
	}
}

func TestPetBirthdays_NoCandidatesIsEmpty(t *testing.T) {
	db, _ := setupRouter(t)
	user := models.User{Username: "petnone", Password: "password123", Email: "petnone@example.com"}
	require.NoError(t, db.Create(&user).Error)
	seedPet(t, db, user.ID, "Far", "normal", &contactmodel.PartialDate{Month: ip(9), Day: ip(2)}, nil)
	got, err := upcomingPetBirthdays(db, user.ID, time.Date(2026, 4, 10, 0, 0, 0, 0, time.UTC), false)
	require.NoError(t, err)
	assert.Empty(t, got)
}
