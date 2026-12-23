package models_test

import (
	"testing"

	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/require"
)

// Issue #3447: repointing a projected edge changes the cards of the old and the
// new endpoint; an edit that stays unprojected moves nothing.
func TestRelationshipEdgeBump_RepointAndUnprojected(t *testing.T) {
	db := dbtest.New(t)
	user := models.User{Username: "u", Password: "password123!A", Email: "u@example.com"}
	require.NoError(t, db.Create(&user).Error)
	mk := func(n string) models.Contact {
		c := models.Contact{UserID: user.ID, Firstname: n}
		require.NoError(t, db.Create(&c).Error)
		return c
	}
	a, b, c := mk("A"), mk("B"), mk("C")
	rev := func(id uint) int64 {
		var r int64
		require.NoError(t, db.Model(&models.Contact{}).Where("id = ?", id).Select("revision").Scan(&r).Error)
		return r
	}

	edge := models.RelationshipEdge{UserID: user.ID, SourceID: a.VCardUID, TargetID: b.VCardUID,
		Type: "parent_of", Status: models.RelationshipStatusConfirmed, Sensitivity: models.RelationshipSensitivityNormal}
	require.NoError(t, db.Create(&edge).Error)
	ra, rb, rc := rev(a.ID), rev(b.ID), rev(c.ID)

	edge.TargetID = c.VCardUID
	require.NoError(t, db.Save(&edge).Error)
	require.Greater(t, rev(a.ID), ra, "source card changed")
	require.Greater(t, rev(b.ID), rb, "the previous target lost the edge")
	require.Greater(t, rev(c.ID), rc, "the new target gained the edge")

	// A suggested edge is never projected: creating, editing, deleting it moves nothing.
	sugg := models.RelationshipEdge{UserID: user.ID, SourceID: a.VCardUID, TargetID: b.VCardUID,
		Type: "friend_of", Status: models.RelationshipStatusSuggested, Sensitivity: models.RelationshipSensitivityNormal}
	ra, rb = rev(a.ID), rev(b.ID)
	require.NoError(t, db.Create(&sugg).Error)
	sugg.Type = "colleague_of"
	require.NoError(t, db.Save(&sugg).Error)
	require.NoError(t, db.Delete(&sugg).Error)
	require.Equal(t, ra, rev(a.ID))
	require.Equal(t, rb, rev(b.ID))
}
