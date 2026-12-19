package controllers

import (
	"encoding/json"
	"net/http"
	"testing"
	"time"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/clock"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func petIP(i int) *int { return &i }

// Issue #3839: pet birthdays are derived at read time into GET
// /contacts/birthdays and the dashboard composite, opt-in via include_pets.
func TestPetBirthdays_EndpointAndDashboard(t *testing.T) {
	db, router := setupRouter(t)
	withClock(router, clock.NewFake(time.Date(2026, 4, 10, 9, 0, 0, 0, time.UTC)))
	router.GET("/contacts/birthdays", GetUpcomingBirthdays)
	router.GET("/dashboard", GetDashboard)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	other := models.User{Username: "pet-other", Email: "pet-other@example.com", Password: "x"}
	require.NoError(t, db.Create(&other).Error)

	mk := func(uid uint, name, sens string, birth *contactmodel.PartialDate) {
		e := models.Entity{UserID: uid, Kind: models.EntityKindPet, Name: name, Sensitivity: sens}
		require.NoError(t, e.SetCore(&models.PetCore{Birth: birth}))
		require.NoError(t, db.Create(&e).Error)
	}
	mk(user.ID, "Rex", "normal", &contactmodel.PartialDate{Year: petIP(2019), Month: petIP(4), Day: petIP(12)})
	mk(user.ID, "Secretive", "private", &contactmodel.PartialDate{Year: petIP(2019), Month: petIP(4), Day: petIP(13)})
	mk(other.ID, "Theirs", "normal", &contactmodel.PartialDate{Year: petIP(2019), Month: petIP(4), Day: petIP(12)})
	require.NoError(t, db.Create(&models.Contact{UserID: user.ID, Firstname: "Alice", Birthday: "1990-04-20"}).Error)

	names := func(path string, key string) (items []map[string]any) {
		w := doOccasionGET(router, path)
		require.Equal(t, http.StatusOK, w.Code, w.Body.String())
		var body map[string]json.RawMessage
		require.NoError(t, json.Unmarshal(w.Body.Bytes(), &body))
		require.NoError(t, json.Unmarshal(body[key], &items))
		return items
	}
	nameList := func(items []map[string]any) (out []string) {
		for _, i := range items {
			out = append(out, i["name"].(string))
		}
		return
	}

	t.Run("default response is unchanged: contacts only", func(t *testing.T) {
		items := names("/contacts/birthdays", "birthdays")
		assert.Equal(t, []string{"Alice"}, nameList(items))
		for _, k := range []string{"kind", "entity_id", "next_date", "age"} {
			assert.NotContains(t, items[0], k)
		}
		assert.Equal(t, []string{"Alice"}, nameList(names("/dashboard", "birthdays")))
	})
	t.Run("include_pets adds the owner's normal pet only", func(t *testing.T) {
		items := names("/contacts/birthdays?include_pets=true", "birthdays")
		assert.Equal(t, []string{"Rex", "Alice"}, nameList(items))
		assert.Equal(t, "pet", items[0]["kind"])
		assert.Equal(t, "2026-04-12", items[0]["next_date"])
		assert.EqualValues(t, 7, items[0]["age"])
		assert.NotEmpty(t, items[0]["entity_id"])
		assert.Equal(t, []string{"Rex", "Alice"}, nameList(names("/dashboard?include_pets=true", "birthdays")))
	})
	t.Run("include_sensitive re-includes the private pet", func(t *testing.T) {
		got := nameList(names("/contacts/birthdays?include_pets=true&include_sensitive=true", "birthdays"))
		assert.Equal(t, []string{"Rex", "Secretive", "Alice"}, got)
		got = nameList(names("/dashboard?include_pets=true&include_sensitive=true", "birthdays"))
		assert.Equal(t, []string{"Rex", "Secretive", "Alice"}, got)
	})
}
