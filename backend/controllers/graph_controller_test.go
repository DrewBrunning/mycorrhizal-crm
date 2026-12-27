package controllers

import (
	"encoding/json"
	"mycorrhizal/internal/clock"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/internal/logtest"
	"net/http"
	"net/http/httptest"
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/models"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// TestGetGraph_DatabaseFailureUsesErrorEnvelope pins that each of the graph's
// three reads fails with the standard DATABASE_ERROR envelope (not a bare
// {"error": "..."} string), naming which read failed.
func TestGetGraph_DatabaseFailureUsesErrorEnvelope(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test logs: Request error")
	for _, tc := range []struct{ table, noun string }{
		{"contacts", "contacts"},
		{"relationship_edges", "relationship edges"},
		{"activities", "activities"},
	} {
		t.Run(tc.table, func(t *testing.T) {
			db, router := setupRouter(t)
			router.GET("/graph", GetGraph)
			dbtest.HideTable(t, db, tc.table)

			w := httptest.NewRecorder()
			req, _ := http.NewRequest("GET", "/graph", nil)
			router.ServeHTTP(w, req)

			assert.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())
			var env struct {
				Error struct {
					Code    string `json:"code"`
					Message string `json:"message"`
					Details struct {
						Operation string `json:"operation"`
					} `json:"details"`
				} `json:"error"`
			}
			require.NoError(t, json.Unmarshal(w.Body.Bytes(), &env), w.Body.String())
			assert.Equal(t, "DATABASE_ERROR", env.Error.Code)
			// The message is a translatable default (issue #2099); the failing read
			// is named in details.operation.
			assert.Contains(t, env.Error.Details.Operation, tc.noun)
			assert.NotContains(t, w.Body.String(), "no such table")
		})
	}
}

func findGraphNode(nodes []models.GraphNode, id string) *models.GraphNode {
	for i := range nodes {
		if nodes[i].ID == id {
			return &nodes[i]
		}
	}
	return nil
}

func findGraphEdge(edges []models.GraphEdge, id string) *models.GraphEdge {
	for i := range edges {
		if edges[i].ID == id {
			return &edges[i]
		}
	}
	return nil
}

func TestGetGraph_EmptyData(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/graph", GetGraph)

	req, _ := http.NewRequest("GET", "/graph", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var resp models.GraphResponse
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	assert.Empty(t, resp.Nodes)
	assert.Empty(t, resp.Edges)

	// db is returned so future tests in this file can reuse the seeded user via db.First.
	_ = db
}

func TestGetGraph_ContactsRelationshipsAndActivities(t *testing.T) {
	db, router := setupRouter(t)
	// Pin the request clock and every fixture timestamp so the health scores
	// asserted below are a pure function of the fixture (issue #2314).
	withClock(router, clock.NewFake(ctrlT0))
	router.GET("/graph", GetGraph)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	contactA := models.Contact{UserID: user.ID, Firstname: "Alice", Lastname: "Anderson", Circles: []string{"Family"}, Model: gorm.Model{CreatedAt: ctrlT0, UpdatedAt: ctrlT0}}
	contactB := models.Contact{UserID: user.ID, Firstname: "Bob", Lastname: "Brown", Model: gorm.Model{CreatedAt: ctrlT0, UpdatedAt: ctrlT0}}
	// Archived contact must be excluded entirely.
	contactC := models.Contact{UserID: user.ID, Firstname: "Carol", Lastname: "Carter", Archived: true, Model: gorm.Model{CreatedAt: ctrlT0, UpdatedAt: ctrlT0}}
	require.NoError(t, db.Create(&contactA).Error)
	require.NoError(t, db.Create(&contactB).Error)
	require.NoError(t, db.Create(&contactC).Error)

	// A "friend_of" relationship edge linking B -> A.
	edge := models.RelationshipEdge{
		UserID:      user.ID,
		SourceID:    contactB.VCardUID,
		TargetID:    contactA.VCardUID,
		Type:        "friend_of",
		Source:      models.RelationshipSourceUserConfirmed,
		Confidence:  1.0,
		Status:      models.RelationshipStatusConfirmed,
		Sensitivity: models.RelationshipSensitivityNormal,
	}
	require.NoError(t, db.Create(&edge).Error)
	// A confirmed edge bumps both endpoints' revision/updated_at (#3447, a CardDAV
	// ETag concern). The score reads updated_at, so pin it back to the fixture
	// clock to keep the expected values below deterministic.
	require.NoError(t, db.Model(&models.Contact{}).Where("user_id = ?", user.ID).
		UpdateColumn("updated_at", ctrlT0).Error)

	// An activity with 2+ contacts must produce an activity node + star edges.
	multiActivity := models.Activity{UserID: user.ID, Title: "Team Meeting", Date: ctrlT0}
	require.NoError(t, db.Create(&multiActivity).Error)
	require.NoError(t, db.Model(&multiActivity).Association("Contacts").Append(&contactA, &contactB))

	// An activity with only 1 contact must NOT produce a node or edges.
	soloActivity := models.Activity{UserID: user.ID, Title: "Solo Errand", Date: ctrlT0}
	require.NoError(t, db.Create(&soloActivity).Error)
	require.NoError(t, db.Model(&soloActivity).Association("Contacts").Append(&contactA))

	req, _ := http.NewRequest("GET", "/graph", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var resp models.GraphResponse
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))

	// Issue #4142: contact nodes carry the contact's VCardUID so the web app
	// can join graph nodes to Circle memberships (keyed by member_vcard_uid);
	// activity nodes have no uid key at all.
	var raw struct {
		Nodes []map[string]any `json:"nodes"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &raw))
	rawByID := make(map[string]map[string]any, len(raw.Nodes))
	for _, node := range raw.Nodes {
		rawByID[node["id"].(string)] = node
	}
	require.Equal(t, contactA.VCardUID, rawByID["c-1"]["uid"])
	require.Equal(t, contactB.VCardUID, rawByID["c-2"]["uid"])
	require.NotContains(t, rawByID["a-1"], "uid", "activity nodes must not carry a uid")

	// Nodes: contactA, contactB, and the multi-contact activity. contactC
	// (archived) and soloActivity (only 1 contact) must be absent.
	assert.Len(t, resp.Nodes, 3)

	nodeA := findGraphNode(resp.Nodes, "c-1")
	require.NotNil(t, nodeA)
	assert.Equal(t, "contact", nodeA.Type)
	assert.Equal(t, "Alice Anderson", nodeA.Label)
	assert.Equal(t, contactA.VCardUID, nodeA.UID)
	// GraphNode no longer carries a Circles field: it served the legacy flat
	// Contact.Circles column, while NetworkGraph.tsx groups nodes from the real
	// Circle entities and the frontend's GraphNode type never declared
	// `circles` at all. It was dead payload carrying stale legacy strings.

	nodeB := findGraphNode(resp.Nodes, "c-2")
	require.NotNil(t, nodeB)
	assert.Equal(t, "Bob Brown", nodeB.Label)
	assert.Equal(t, contactB.VCardUID, nodeB.UID)

	// Issue #383: every contact node gets a health score/band.
	require.NotNil(t, nodeA.HealthScore)
	require.NotNil(t, nodeB.HealthScore)
	// Exact values for this fixture on the pinned clock (ctrlT0); the 0..100
	// clamp and band edges are covered in internal/scoring.
	assert.Equal(t, 90, *nodeA.HealthScore)
	assert.Equal(t, "moss", nodeA.HealthBand)
	assert.Equal(t, 80, *nodeB.HealthScore)
	assert.Equal(t, "moss", nodeB.HealthBand)

	assert.Nil(t, findGraphNode(resp.Nodes, "c-3"), "archived contact must be excluded")

	activityNodeID := "a-1"
	activityNode := findGraphNode(resp.Nodes, activityNodeID)
	require.NotNil(t, activityNode, "multi-contact activity must produce a node")
	assert.Equal(t, "activity", activityNode.Type)
	assert.Equal(t, "Team Meeting", activityNode.Label)
	assert.Empty(t, activityNode.UID, "activity nodes must not carry a uid")
	// Issue #383: only contact nodes carry a health score.
	assert.Nil(t, activityNode.HealthScore, "activity nodes must never carry a health score")
	assert.Empty(t, activityNode.HealthBand)

	assert.Nil(t, findGraphNode(resp.Nodes, "a-2"), "single-contact activity must not produce a node")

	// Edges: 1 relationship edge + 2 activity-star edges.
	assert.Len(t, resp.Edges, 3)

	relEdge := findGraphEdge(resp.Edges, edge.ID)
	require.NotNil(t, relEdge)
	assert.Equal(t, "c-2", relEdge.Source)
	assert.Equal(t, "c-1", relEdge.Target)
	assert.Equal(t, "relationship", relEdge.Type)
	assert.Equal(t, "friend_of", relEdge.Label)

	edgeToA := findGraphEdge(resp.Edges, "ae-1-1")
	require.NotNil(t, edgeToA)
	assert.Equal(t, activityNodeID, edgeToA.Source)
	assert.Equal(t, "c-1", edgeToA.Target)
	assert.Equal(t, "activity", edgeToA.Type)

	edgeToB := findGraphEdge(resp.Edges, "ae-1-2")
	require.NotNil(t, edgeToB)
	assert.Equal(t, activityNodeID, edgeToB.Source)
	assert.Equal(t, "c-2", edgeToB.Target)
}

// TestGetGraph_ExcludesSuggestedRelationshipEdges pins down the behavior
// change: a "suggested" RelationshipEdge (e.g. household-inferred, awaiting
// user review) must never appear in the graph -- only "confirmed" edges are
// graphed, per RelationshipEdge.Status's own doc comment.
func TestGetGraph_ExcludesSuggestedRelationshipEdges(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/graph", GetGraph)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	contactA := models.Contact{UserID: user.ID, Firstname: "Alice"}
	contactB := models.Contact{UserID: user.ID, Firstname: "Bob"}
	require.NoError(t, db.Create(&contactA).Error)
	require.NoError(t, db.Create(&contactB).Error)

	suggested := models.RelationshipEdge{
		UserID:      user.ID,
		SourceID:    contactA.VCardUID,
		TargetID:    contactB.VCardUID,
		Type:        "roommate_of",
		Source:      models.RelationshipSourceHouseholdInferred,
		Confidence:  0.7,
		Status:      models.RelationshipStatusSuggested,
		Sensitivity: models.RelationshipSensitivityNormal,
	}
	require.NoError(t, db.Create(&suggested).Error)

	req, _ := http.NewRequest("GET", "/graph", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var resp models.GraphResponse
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	assert.Len(t, resp.Nodes, 2, "both contacts still appear as nodes")
	assert.Empty(t, resp.Edges, "a suggested edge must not appear in the graph")
}

func TestGetGraph_BlankNameFallsBackToUnknown(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/graph", GetGraph)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	contact := models.Contact{UserID: user.ID, Firstname: "", Lastname: ""}
	require.NoError(t, db.Create(&contact).Error)

	req, _ := http.NewRequest("GET", "/graph", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var resp models.GraphResponse
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	require.Len(t, resp.Nodes, 1)
	assert.Equal(t, "Unknown", resp.Nodes[0].Label)
}

func TestGetGraph_OnlyReturnsCallingUsersData(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/graph", GetGraph)

	// A contact belonging to a different user must never appear.
	otherUser := models.User{Username: "other", Password: "password123", Email: "other@example.com"}
	require.NoError(t, db.Create(&otherUser).Error)
	otherContact := models.Contact{UserID: otherUser.ID, Firstname: "Not", Lastname: "Mine"}
	require.NoError(t, db.Create(&otherContact).Error)

	req, _ := http.NewRequest("GET", "/graph", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var resp models.GraphResponse
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	assert.Empty(t, resp.Nodes)
}

func TestGetGraph_Unauthorized(t *testing.T) {
	gin.SetMode(gin.ReleaseMode)
	db := dbtest.New(t)

	router := gin.Default()
	router.Use(func(c *gin.Context) {
		c.Set("db", db)
		// Deliberately no "userID" set, simulating a request that reached
		// this handler without passing through auth middleware.
		c.Next()
	})
	router.GET("/graph", GetGraph)

	req, _ := http.NewRequest("GET", "/graph", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	alAssertError(t, w, http.StatusUnauthorized, "UNAUTHORIZED", "")
}

// TestGetGraph_ScoringFailureDegradesGracefully proves issue #383's
// documented degradation: a scoring failure must not 500 the whole graph,
// only omit the health_score/health_band decoration. Simulated by migrating
// a schema that has every table GetGraph itself queries directly (contacts,
// relationship_edges, activities) but is missing cadence_policies, the first
// table services.ComputeAllContactScores queries internally.
func TestGetGraph_ScoringFailureDegradesGracefully(t *testing.T) {
	gin.SetMode(gin.ReleaseMode)
	db := dbtest.New(t)

	user := models.User{Username: "scorefail", Password: "x", Email: "scorefail@example.com"}
	require.NoError(t, db.Create(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	// Scoring's cadence-policy query is the one that fails: hide the table
	// on the real migrated schema.
	dbtest.HideTable(t, db, "cadence_policies")

	router := gin.Default()
	router.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Set("userID", user.ID)
		c.Next()
	})
	router.GET("/graph", GetGraph)

	req, _ := http.NewRequest("GET", "/graph", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var resp models.GraphResponse
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	require.Len(t, resp.Nodes, 1)
	assert.Nil(t, resp.Nodes[0].HealthScore)
	assert.Empty(t, resp.Nodes[0].HealthBand)
}

// TestGetGraph_MarksDeceasedContactNode is the regression test for issue
// #1193: a contact with a recorded death anniversary
// (Card.Anniversaries[kind=death]) must have Deceased=true on its graph
// node, so the frontend can render it with a dedicated neutral color instead
// of a health-band one; a living contact must not carry the flag.
func TestGetGraph_MarksDeceasedContactNode(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/graph", GetGraph)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	alive := models.Contact{UserID: user.ID, Firstname: "Alive"}
	require.NoError(t, db.Create(&alive).Error)

	deceased := models.Contact{UserID: user.ID}
	models.ApplyRecordToContact(&deceased, &contactmodel.Record{
		Card: contactmodel.Card{
			Name: &contactmodel.Name{Components: []contactmodel.NameComponent{{Kind: "given", Value: "Departed"}}},
			Anniversaries: []contactmodel.Anniversary{
				{Kind: "death", Date: contactmodel.AnniversaryDate{Partial: &contactmodel.PartialDate{
					Year: intPtr(2020), Month: intPtr(5), Day: intPtr(1),
				}}},
			},
		},
	}, "")
	require.NoError(t, db.Create(&deceased).Error)

	req, _ := http.NewRequest("GET", "/graph", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	var resp models.GraphResponse
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	require.Len(t, resp.Nodes, 2)

	aliveNode := findGraphNode(resp.Nodes, "c-"+idString(alive.ID))
	require.NotNil(t, aliveNode)
	assert.False(t, aliveNode.Deceased, "a living contact's node must not be marked deceased")

	deceasedNode := findGraphNode(resp.Nodes, "c-"+idString(deceased.ID))
	require.NotNil(t, deceasedNode)
	assert.True(t, deceasedNode.Deceased, "a contact with a death anniversary must be marked deceased")
}
