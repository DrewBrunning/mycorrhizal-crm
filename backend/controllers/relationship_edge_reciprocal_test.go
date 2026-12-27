package controllers

import (
	"bytes"
	"encoding/json"
	"mycorrhizal/contactmodel"
	"mycorrhizal/models"
	"net/http"
	"net/http/httptest"
	"sync"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Issue #4087 (INV-D2): a relationship fact stored in the reverse storage
// direction is the same fact — symmetric types have themselves as inverse,
// asymmetric types have a distinct inverse token. The duplicate gate must
// reject it with 409 ALREADY_EXISTS instead of storing a second edge.

func reciprocalCreateErrorCode(t *testing.T, w *httptest.ResponseRecorder) string {
	t.Helper()
	var resp struct {
		Error struct {
			Code string `json:"code"`
		} `json:"error"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp), w.Body.String())
	return resp.Error.Code
}

func TestCreateRelationshipEdge_RejectsReciprocalDuplicate(t *testing.T) {
	cases := []struct {
		name             string
		firstSourceAlice bool
		firstType        string
		secondType       string
	}{
		{"symmetric A->B then B->A", true, "spouse_of", "spouse_of"},
		{"symmetric B->A then A->B", false, "spouse_of", "spouse_of"},
		{"asymmetric parent_of then child_of", true, "parent_of", "child_of"},
		{"asymmetric child_of then parent_of", false, "child_of", "parent_of"},
	}

	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			db, router := setupRouter(t)
			router.POST("/relationship-edges", withValidated(func() any { return &models.RelationshipEdgeInput{} }), CreateRelationshipEdge)

			var user models.User
			require.NoError(t, db.First(&user).Error)
			alice := models.Contact{UserID: user.ID, Firstname: "Alice"}
			bob := models.Contact{UserID: user.ID, Firstname: "Bob"}
			require.NoError(t, db.Create(&alice).Error)
			require.NoError(t, db.Create(&bob).Error)

			firstSource, firstTarget := alice.VCardUID, bob.VCardUID
			if !tc.firstSourceAlice {
				firstSource, firstTarget = bob.VCardUID, alice.VCardUID
			}
			first := models.RelationshipEdgeInput{SourceID: firstSource, TargetID: firstTarget, Type: tc.firstType}
			require.Equal(t, http.StatusCreated, relationshipPost(router, t, first).Code)

			second := models.RelationshipEdgeInput{SourceID: firstTarget, TargetID: firstSource, Type: tc.secondType}
			secondResp := relationshipPost(router, t, second)
			require.Equal(t, http.StatusConflict, secondResp.Code, "the reciprocal direction is the same fact")
			assert.Equal(t, "ALREADY_EXISTS", reciprocalCreateErrorCode(t, secondResp))

			var count int64
			require.NoError(t, db.Model(&models.RelationshipEdge{}).Where("user_id = ?", user.ID).Count(&count).Error)
			assert.Equal(t, int64(1), count, "exactly one edge must exist")
		})
	}
}

func TestUpdateRelationshipEdge_RepointOntoReciprocalConflict(t *testing.T) {
	cases := []struct {
		name             string
		firstSourceAlice bool
		firstType        string
		secondType       string
	}{
		{"symmetric A->B then B->A", true, "spouse_of", "spouse_of"},
		{"symmetric B->A then A->B", false, "spouse_of", "spouse_of"},
		{"asymmetric parent_of then child_of", true, "parent_of", "child_of"},
		{"asymmetric child_of then parent_of", false, "child_of", "parent_of"},
	}

	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			db, router := setupRouter(t)
			router.PUT("/relationship-edges/:id", withValidated(func() any { return &models.RelationshipEdgeInput{} }), UpdateRelationshipEdge)

			var user models.User
			require.NoError(t, db.First(&user).Error)
			alice := models.Contact{UserID: user.ID, Firstname: "Alice"}
			bob := models.Contact{UserID: user.ID, Firstname: "Bob"}
			carol := models.Contact{UserID: user.ID, Firstname: "Carol"}
			require.NoError(t, db.Create(&alice).Error)
			require.NoError(t, db.Create(&bob).Error)
			require.NoError(t, db.Create(&carol).Error)

			firstSource, firstTarget := alice.VCardUID, bob.VCardUID
			if !tc.firstSourceAlice {
				firstSource, firstTarget = bob.VCardUID, alice.VCardUID
			}
			existing := models.RelationshipEdge{
				UserID: user.ID, SourceID: firstSource, TargetID: firstTarget, Type: tc.firstType,
				Source: models.RelationshipSourceUserConfirmed, Confidence: 1.0, Status: models.RelationshipStatusConfirmed,
			}
			moving := models.RelationshipEdge{
				UserID: user.ID, SourceID: alice.VCardUID, TargetID: carol.VCardUID, Type: "friend_of",
				Source: models.RelationshipSourceUserConfirmed, Confidence: 1.0, Status: models.RelationshipStatusConfirmed,
			}
			require.NoError(t, db.Create(&existing).Error)
			require.NoError(t, db.Create(&moving).Error)

			payload := models.RelationshipEdgeInput{SourceID: firstTarget, TargetID: firstSource, Type: tc.secondType}
			body, err := json.Marshal(payload)
			require.NoError(t, err)
			req, err := http.NewRequest("PUT", "/relationship-edges/"+moving.ID, bytes.NewBuffer(body))
			require.NoError(t, err)
			req.Header.Set("Content-Type", "application/json")
			w := httptest.NewRecorder()
			router.ServeHTTP(w, req)

			require.Equal(t, http.StatusConflict, w.Code, "repointing onto the reciprocal storage direction must conflict")
			assert.Equal(t, "ALREADY_EXISTS", reciprocalCreateErrorCode(t, w))

			var reloaded models.RelationshipEdge
			require.NoError(t, db.First(&reloaded, "id = ?", moving.ID).Error)
			assert.Equal(t, carol.VCardUID, reloaded.TargetID, "the rejected update must leave the edge unchanged")
			assert.Equal(t, "friend_of", reloaded.Type)

			var count int64
			require.NoError(t, db.Model(&models.RelationshipEdge{}).Where("user_id = ?", user.ID).Count(&count).Error)
			assert.Equal(t, int64(2), count, "the rejected update must not insert or duplicate an edge")
		})
	}
}

func TestCreateRelationshipEdge_ConcurrentReciprocalCreatesConflict(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/relationship-edges", withValidated(func() any { return &models.RelationshipEdgeInput{} }), CreateRelationshipEdge)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	alice := models.Contact{UserID: user.ID, Firstname: "Alice"}
	bob := models.Contact{UserID: user.ID, Firstname: "Bob"}
	require.NoError(t, db.Create(&alice).Error)
	require.NoError(t, db.Create(&bob).Error)

	payloads := []models.RelationshipEdgeInput{
		{SourceID: alice.VCardUID, TargetID: bob.VCardUID, Type: "parent_of"},
		{SourceID: bob.VCardUID, TargetID: alice.VCardUID, Type: "child_of"},
	}
	bodies := make([][]byte, len(payloads))
	for i := range payloads {
		var err error
		bodies[i], err = json.Marshal(payloads[i])
		require.NoError(t, err)
	}

	start := make(chan struct{})
	codes := make(chan int, len(payloads))
	var wg sync.WaitGroup
	for i := range payloads {
		wg.Add(1)
		go func(body []byte) {
			defer wg.Done()
			<-start
			req, err := http.NewRequest("POST", "/relationship-edges", bytes.NewBuffer(body))
			if err != nil {
				codes <- 0
				return
			}
			req.Header.Set("Content-Type", "application/json")
			w := httptest.NewRecorder()
			router.ServeHTTP(w, req)
			codes <- w.Code
		}(bodies[i])
	}
	close(start)
	wg.Wait()
	close(codes)

	var got []int
	for code := range codes {
		got = append(got, code)
	}
	assert.ElementsMatch(t, []int{http.StatusCreated, http.StatusConflict}, got,
		"concurrent reciprocal creates must serialize: exactly one 201 and one 409")

	var count int64
	require.NoError(t, db.Model(&models.RelationshipEdge{}).Where("user_id = ?", user.ID).Count(&count).Error)
	assert.Equal(t, int64(1), count, "the losing concurrent create must not persist a second edge")
}

func TestCreateRelationshipEdge_ReciprocalEdgeOfAnotherUserDoesNotConflict(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/relationship-edges", withValidated(func() any { return &models.RelationshipEdgeInput{} }), CreateRelationshipEdge)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	otherUser := models.User{Username: "other-reciprocal", Password: "x", Email: "other-reciprocal@example.com"}
	require.NoError(t, db.Create(&otherUser).Error)

	alice := models.Contact{UserID: user.ID, Firstname: "Alice"}
	bob := models.Contact{UserID: user.ID, Firstname: "Bob"}
	require.NoError(t, db.Create(&alice).Error)
	require.NoError(t, db.Create(&bob).Error)

	// Same endpoint UIDs, reversed direction, but owned by another user.
	othersReversed := models.RelationshipEdge{
		UserID: otherUser.ID, SourceID: bob.VCardUID, TargetID: alice.VCardUID, Type: "spouse_of",
		Source: models.RelationshipSourceUserConfirmed, Confidence: 1.0, Status: models.RelationshipStatusConfirmed,
	}
	require.NoError(t, db.Create(&othersReversed).Error)

	resp := relationshipPost(router, t, models.RelationshipEdgeInput{
		SourceID: alice.VCardUID, TargetID: bob.VCardUID, Type: "spouse_of",
	})
	assert.Equal(t, http.StatusCreated, resp.Code, "another user's reversed edge must not block this user's edge")

	var count int64
	require.NoError(t, db.Model(&models.RelationshipEdge{}).Where("user_id = ?", user.ID).Count(&count).Error)
	assert.Equal(t, int64(1), count)
}

func TestCreateRelationshipEdge_AfterEndedReciprocalPeriodAllowed(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/relationship-edges", withValidated(func() any { return &models.RelationshipEdgeInput{} }), CreateRelationshipEdge)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	alice := models.Contact{UserID: user.ID, Firstname: "Alice"}
	bob := models.Contact{UserID: user.ID, Firstname: "Bob"}
	require.NoError(t, db.Create(&alice).Error)
	require.NoError(t, db.Create(&bob).Error)

	ended := models.RelationshipEdgeInput{
		SourceID: alice.VCardUID, TargetID: bob.VCardUID, Type: "spouse_of",
		EndDate: relationshipYear(2000),
	}
	require.Equal(t, http.StatusCreated, relationshipPost(router, t, ended).Code)

	current := models.RelationshipEdgeInput{
		SourceID: bob.VCardUID, TargetID: alice.VCardUID, Type: "spouse_of",
	}
	require.Equal(t, http.StatusCreated, relationshipPost(router, t, current).Code,
		"an ended reciprocal edge must not block a new current one")

	// The reverse order too: an ended reciprocal edge being written while a
	// current one exists is itself not blocked (it cannot make the pair newly
	// current).
	endedReverse := models.RelationshipEdgeInput{
		SourceID: bob.VCardUID, TargetID: alice.VCardUID, Type: "spouse_of",
		EndDate: relationshipYear(2001),
	}
	require.Equal(t, http.StatusCreated, relationshipPost(router, t, endedReverse).Code,
		"an ended edge is not itself blocked by a current reciprocal edge")

	var count int64
	require.NoError(t, db.Model(&models.RelationshipEdge{}).Where("user_id = ?", user.ID).Count(&count).Error)
	assert.Equal(t, int64(3), count, "all three periods must be stored")
}

func TestUpdateRelationshipEdge_ExistingDuplicatePairStaysEditable(t *testing.T) {
	db, router := setupRouter(t)
	router.PUT("/relationship-edges/:id", withValidated(func() any { return &models.RelationshipEdgeInput{} }), UpdateRelationshipEdge)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	alice := models.Contact{UserID: user.ID, Firstname: "Alice"}
	bob := models.Contact{UserID: user.ID, Firstname: "Bob"}
	require.NoError(t, db.Create(&alice).Error)
	require.NoError(t, db.Create(&bob).Error)

	// Pre-existing duplicate pair (legacy data; no migration repairs it).
	forward := models.RelationshipEdge{
		UserID: user.ID, SourceID: alice.VCardUID, TargetID: bob.VCardUID, Type: "spouse_of",
		Source: models.RelationshipSourceUserConfirmed, Confidence: 1.0, Status: models.RelationshipStatusConfirmed,
	}
	reverse := models.RelationshipEdge{
		UserID: user.ID, SourceID: bob.VCardUID, TargetID: alice.VCardUID, Type: "spouse_of",
		Source: models.RelationshipSourceUserConfirmed, Confidence: 1.0, Status: models.RelationshipStatusConfirmed,
	}
	require.NoError(t, db.Create(&forward).Error)
	require.NoError(t, db.Create(&reverse).Error)

	payload := models.RelationshipEdgeInput{
		SourceID: alice.VCardUID, TargetID: bob.VCardUID, Type: "spouse_of",
		Sensitivity: models.RelationshipSensitivityPrivate,
	}
	body, err := json.Marshal(payload)
	require.NoError(t, err)
	req, err := http.NewRequest("PUT", "/relationship-edges/"+forward.ID, bytes.NewBuffer(body))
	require.NoError(t, err)
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	require.Equal(t, http.StatusOK, w.Code, "sensitivity-only edit of an existing duplicate pair must stay editable")

	var reloaded models.RelationshipEdge
	require.NoError(t, db.First(&reloaded, "id = ?", forward.ID).Error)
	assert.Equal(t, models.RelationshipSensitivityPrivate, reloaded.Sensitivity)

	var count int64
	require.NoError(t, db.Model(&models.RelationshipEdge{}).Where("user_id = ?", user.ID).Count(&count).Error)
	assert.Equal(t, int64(2), count, "the untouched duplicate leg must remain")

	// Changing the period is not a period-preserving edit, so the reversed
	// check runs and refuses while the reciprocal leg is still current.
	endYear := 2999 // still current, so the reciprocal leg blocks the period edit
	periodChange := models.RelationshipEdgeInput{
		SourceID: alice.VCardUID, TargetID: bob.VCardUID, Type: "spouse_of",
		EndDate: &contactmodel.PartialDate{Year: &endYear},
	}
	body, err = json.Marshal(periodChange)
	require.NoError(t, err)
	req, err = http.NewRequest("PUT", "/relationship-edges/"+forward.ID, bytes.NewBuffer(body))
	require.NoError(t, err)
	req.Header.Set("Content-Type", "application/json")
	w = httptest.NewRecorder()
	router.ServeHTTP(w, req)
	assert.Equal(t, http.StatusConflict, w.Code,
		"changing source, target, type or period must run the reversed-tuple check")
}
