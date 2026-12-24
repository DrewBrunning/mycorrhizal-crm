package controllers

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strconv"
	"testing"

	"mycorrhizal/config"
	"mycorrhizal/middleware"
	"mycorrhizal/models"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// Issue #3987: a self contact is created automatically at most once per
// account. Clearing it, or deleting that contact, is final until the user marks
// a contact. users.self_contact_initialized records "has had one, or has chosen
// to have none"; it is read here by SQL because it never reaches the API.

// selfContactInitialized reads users.self_contact_initialized for one user.
func selfContactInitialized(t *testing.T, db *gorm.DB, userID uint) bool {
	t.Helper()
	var flag bool
	require.NoError(t, db.Raw("SELECT self_contact_initialized FROM users WHERE id = ?", userID).Row().Scan(&flag))
	return flag
}

type selfInitEnv struct {
	db     *gorm.DB
	router *gin.Engine
	user   models.User
}

func newSelfInitUser(t *testing.T, db *gorm.DB, name string) models.User {
	t.Helper()
	user := models.User{Username: name, Password: "password123!A", Email: name + "@example.com"}
	require.NoError(t, db.Create(&user).Error)
	return user
}

// selfInitEnvFor serves the self-contact endpoints as the given user. A user
// created by newSelfInitUser has the shape of an account from before migration
// 000018: no pointer, and never initialized.
func selfInitEnvFor(t *testing.T, db *gorm.DB, user models.User) selfInitEnv {
	t.Helper()
	router := selfContactTestRouter(t, db, user.ID)
	router.GET("/users/me", GetCurrentUser)
	router.PATCH("/users/me/self-contact", middleware.ValidateJSONMiddleware(&models.SelfContactInput{}), UpdateSelfContact)
	router.DELETE("/contacts/:id", DeleteContact)
	router.POST("/contacts/merge", withValidated(func() any { return &models.ContactMergeRequest{} }), CommitContactMerge)
	router.GET("/export/account", ExportAccountBundle)
	router.GET("/admin/users", ListUsers)
	router.GET("/admin/users/:id", GetUser)
	router.POST("/admin/users", middleware.ValidateJSONMiddleware(&models.AdminUserCreateInput{}), CreateUser)
	router.POST("/register", middleware.ValidateJSONMiddleware(&models.UserRegistrationInput{}), RegisterUser(&config.Config{}))
	return selfInitEnv{db: db, router: router, user: user}
}

func newSelfInitEnv(t *testing.T) selfInitEnv {
	t.Helper()
	db := selfContactTestDB(t)
	return selfInitEnvFor(t, db, newSelfInitUser(t, db, "selfinit"))
}

func (e selfInitEnv) do(t *testing.T, method, path string, body any) *httptest.ResponseRecorder {
	t.Helper()
	raw, err := json.Marshal(body)
	require.NoError(t, err)
	req, err := http.NewRequest(method, path, bytes.NewReader(raw))
	require.NoError(t, err)
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	e.router.ServeHTTP(w, req)
	return w
}

// me calls GET /users/me and returns the self contact it names, or "" when the
// response has no self_contact_vcard_uid key at all.
func (e selfInitEnv) me(t *testing.T) string {
	t.Helper()
	w := e.do(t, http.MethodGet, "/users/me", nil)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var body map[string]any
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &body))
	require.Equal(t, e.user.Username, body["username"])
	uid, present := body["self_contact_vcard_uid"]
	if !present {
		return ""
	}
	require.NotEmpty(t, uid, "an unset self contact is omitted, never null or empty")
	return uid.(string)
}

func (e selfInitEnv) contact(t *testing.T, name string) models.Contact {
	t.Helper()
	c := models.Contact{UserID: e.user.ID, Firstname: name}
	require.NoError(t, e.db.Create(&c).Error)
	return c
}

func (e selfInitEnv) mark(t *testing.T, c models.Contact) {
	t.Helper()
	w := e.do(t, http.MethodPatch, "/users/me/self-contact", map[string]any{"vcard_uid": c.VCardUID})
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
}

func (e selfInitEnv) clear(t *testing.T) {
	t.Helper()
	w := e.do(t, http.MethodPatch, "/users/me/self-contact", map[string]any{"vcard_uid": nil})
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
}

func (e selfInitEnv) delete(t *testing.T, id uint) {
	t.Helper()
	w := e.do(t, http.MethodDelete, "/contacts/"+strconv.FormatUint(uint64(id), 10), nil)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
}

// contacts counts every contact row the user has, trashed ones included, so a
// replacement cannot hide behind a delete.
func (e selfInitEnv) contacts(t *testing.T) int64 {
	t.Helper()
	var n int64
	require.NoError(t, e.db.Unscoped().Model(&models.Contact{}).Where("user_id = ?", e.user.ID).Count(&n).Error)
	return n
}

// TC1.
func TestSelfContactInitialized_ClearLasts(t *testing.T) {
	for name, value := range map[string]any{"null": nil, "empty string": ""} {
		t.Run(name, func(t *testing.T) {
			e := newSelfInitEnv(t)
			alice := e.contact(t, "Alice")
			e.mark(t, alice)
			require.Equal(t, alice.VCardUID, e.me(t))
			require.EqualValues(t, 1, e.contacts(t))

			w := e.do(t, http.MethodPatch, "/users/me/self-contact", map[string]any{"vcard_uid": value})
			require.Equal(t, http.StatusOK, w.Code, w.Body.String())

			for range 2 {
				assert.Empty(t, e.me(t), "the clear must survive GET /users/me")
			}
			assert.EqualValues(t, 1, e.contacts(t), "no replacement contact")
			assert.True(t, selfContactInitialized(t, e.db, e.user.ID))
		})
	}
}

// TC2, beside TestGetCurrentUser_LazyBackfillsSelfContact.
func TestSelfContactInitialized_LegacyAccountGetsExactlyOne(t *testing.T) {
	e := newSelfInitEnv(t)
	bystander := newSelfInitUser(t, e.db, "bystander")

	first := e.me(t)
	require.NotEmpty(t, first)
	assert.Equal(t, first, e.me(t))
	assert.EqualValues(t, 1, e.contacts(t))
	assert.True(t, selfContactInitialized(t, e.db, e.user.ID))
	assert.False(t, selfContactInitialized(t, e.db, bystander.ID), "another account's flag is not touched")

	// The one automatic contact is used up: clearing it is final too.
	e.clear(t)
	assert.Empty(t, e.me(t))
	assert.EqualValues(t, 1, e.contacts(t))
}

// TC3.
func TestSelfContactInitialized_ClearOnAccountThatNeverHadOne(t *testing.T) {
	e := newSelfInitEnv(t)

	e.clear(t)

	assert.Empty(t, e.me(t))
	assert.Zero(t, e.contacts(t))
	assert.True(t, selfContactInitialized(t, e.db, e.user.ID), "choosing to have none counts")
}

func TestSelfContactInitialized_ClearingTwiceIsHarmless(t *testing.T) {
	e := newSelfInitEnv(t)
	e.mark(t, e.contact(t, "Alice"))

	e.clear(t)
	assert.Empty(t, e.me(t))
	e.clear(t)
	assert.Empty(t, e.me(t))

	assert.EqualValues(t, 1, e.contacts(t))
	assert.True(t, selfContactInitialized(t, e.db, e.user.ID))
}

// TC4. The pointer is seeded directly, so the delete itself must set the flag.
func TestSelfContactInitialized_DeletingSelfContactIsFinal(t *testing.T) {
	e := newSelfInitEnv(t)
	alice := e.contact(t, "Alice")
	require.NoError(t, e.db.Model(&models.User{}).Where("id = ?", e.user.ID).
		Update("self_contact_vcard_uid", alice.VCardUID).Error)
	require.Equal(t, alice.VCardUID, e.me(t))

	e.delete(t, alice.ID)

	assert.Empty(t, e.me(t))
	assert.EqualValues(t, 1, e.contacts(t), "only the trashed Alice: no replacement")
	assert.True(t, selfContactInitialized(t, e.db, e.user.ID))
}

// Guard: deleting some other contact says nothing about the self contact, so an
// account that never had one still gets its automatic one.
func TestSelfContactInitialized_DeletingAnotherContactKeepsLazyCreation(t *testing.T) {
	e := newSelfInitEnv(t)
	e.delete(t, e.contact(t, "Not Me").ID)

	assert.NotEmpty(t, e.me(t))
	assert.EqualValues(t, 2, e.contacts(t))
}

// Guard: a refused mark is not a choice.
func TestSelfContactInitialized_RejectedMarkKeepsLazyCreation(t *testing.T) {
	e := newSelfInitEnv(t)
	other := newSelfInitUser(t, e.db, "stranger")
	theirs := models.Contact{UserID: other.ID, Firstname: "Theirs"}
	require.NoError(t, e.db.Create(&theirs).Error)

	w := e.do(t, http.MethodPatch, "/users/me/self-contact", map[string]any{"vcard_uid": theirs.VCardUID})
	require.Equal(t, http.StatusNotFound, w.Code, w.Body.String())

	got := e.me(t)
	assert.NotEmpty(t, got)
	assert.NotEqual(t, theirs.VCardUID, got)
	assert.EqualValues(t, 1, e.contacts(t))
}

// TC6, after a clear and after a delete.
func TestSelfContactInitialized_MarkingAfterwardsWorks(t *testing.T) {
	for name, drop := range map[string]func(*testing.T, selfInitEnv, models.Contact){
		"after a clear":  func(t *testing.T, e selfInitEnv, _ models.Contact) { e.clear(t) },
		"after a delete": func(t *testing.T, e selfInitEnv, a models.Contact) { e.delete(t, a.ID) },
	} {
		t.Run(name, func(t *testing.T) {
			e := newSelfInitEnv(t)
			alice, bob := e.contact(t, "Alice"), e.contact(t, "Bob")
			e.mark(t, alice)
			drop(t, e, alice)
			require.Empty(t, e.me(t))

			e.mark(t, bob)

			assert.Equal(t, bob.VCardUID, e.me(t))
			assert.EqualValues(t, 2, e.contacts(t), "Alice and Bob only")
			assert.True(t, selfContactInitialized(t, e.db, e.user.ID))
		})
	}
}

// Merging the self contact away moves the pointer; clearing it afterwards is as
// final as any other clear.
func TestSelfContactInitialized_MergeThenClear(t *testing.T) {
	e := newSelfInitEnv(t)
	keeper, loser := e.contact(t, "Keeper"), e.contact(t, "Loser")
	e.mark(t, loser)

	w := e.do(t, http.MethodPost, "/contacts/merge", models.ContactMergeRequest{
		KeepID: keeper.ID, MergeID: loser.ID, Resolutions: map[string]string{"firstname": "Keeper"},
	})
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	require.Equal(t, keeper.VCardUID, e.me(t))

	e.clear(t)

	assert.Empty(t, e.me(t))
	assert.EqualValues(t, 2, e.contacts(t))
}

// TC7: registration and admin-created users. OIDC is in services, the embedded
// server in embedded.
func TestSelfContactInitialized_NewAccounts(t *testing.T) {
	paths := map[string]struct {
		path string
		body map[string]any
	}{
		"registration": {"/register", map[string]any{"username": "newcomer", "email": "newcomer@example.com", "password": strongPassword}},
		"admin":        {"/admin/users", map[string]any{"username": "newcomer", "email": "newcomer@example.com", "password": strongPassword}},
	}
	for name, tc := range paths {
		t.Run(name, func(t *testing.T) {
			admin := newSelfInitEnv(t)
			w := admin.do(t, http.MethodPost, tc.path, tc.body)
			require.Equal(t, http.StatusCreated, w.Code, w.Body.String())
			var created models.User
			require.NoError(t, admin.db.Where("username = ?", "newcomer").First(&created).Error)
			e := selfInitEnvFor(t, admin.db, created)

			require.NotNil(t, created.SelfContactVCardUID)
			assert.EqualValues(t, 1, e.contacts(t))
			assert.True(t, selfContactInitialized(t, e.db, created.ID), "the flag is set at creation, not at the first read")
			assert.False(t, selfContactInitialized(t, e.db, admin.user.ID), "the existing account is not touched")

			assert.Equal(t, *created.SelfContactVCardUID, e.me(t))
			e.clear(t)
			assert.Empty(t, e.me(t))
			assert.EqualValues(t, 1, e.contacts(t))
		})
	}
}

// Guard: a new account whose self contact could not be written still gets it on
// a later read, so the flag must not be set up front.
func TestSelfContactInitialized_FailedCreationAtSignUpIsRetried(t *testing.T) {
	admin := newSelfInitEnv(t)
	require.NoError(t, admin.db.Exec(`CREATE TRIGGER block_contacts BEFORE INSERT ON contacts
		BEGIN SELECT RAISE(ABORT, 'blocked'); END`).Error)
	w := admin.do(t, http.MethodPost, "/register", map[string]any{
		"username": "unlucky", "email": "unlucky@example.com", "password": strongPassword,
	})
	require.Equal(t, http.StatusCreated, w.Code, w.Body.String())
	var created models.User
	require.NoError(t, admin.db.Where("username = ?", "unlucky").First(&created).Error)
	require.Nil(t, created.SelfContactVCardUID)
	require.NoError(t, admin.db.Exec("DROP TRIGGER block_contacts").Error)

	e := selfInitEnvFor(t, admin.db, created)
	assert.NotEmpty(t, e.me(t))
	assert.EqualValues(t, 1, e.contacts(t))
}

// TC8, the endpoint half: the failure is not the user's problem, and the next
// read repairs it.
func TestSelfContactInitialized_FlagWriteFailureStillServesUser(t *testing.T) {
	e := newSelfInitEnv(t)
	require.NoError(t, e.db.Exec(`CREATE TRIGGER block_flag BEFORE UPDATE OF self_contact_initialized ON users
		BEGIN SELECT RAISE(ABORT, 'blocked'); END`).Error)

	assert.Empty(t, e.me(t), "the response must not claim a self contact the database does not hold")
	assert.Zero(t, e.contacts(t), "no orphan contact")
	assert.False(t, selfContactInitialized(t, e.db, e.user.ID))

	require.NoError(t, e.db.Exec("DROP TRIGGER block_flag").Error)
	assert.NotEmpty(t, e.me(t))
	assert.EqualValues(t, 1, e.contacts(t))
	assert.True(t, selfContactInitialized(t, e.db, e.user.ID))
}

// TC10.
func TestSelfContactInitialized_OtherAccountsAreUntouched(t *testing.T) {
	first := newSelfInitEnv(t)
	second := selfInitEnvFor(t, first.db, newSelfInitUser(t, first.db, "second"))
	legacy := newSelfInitUser(t, first.db, "legacy")
	first.mark(t, first.contact(t, "Alice"))
	bob := second.contact(t, "Bob")
	second.mark(t, bob)

	first.clear(t)

	assert.Empty(t, first.me(t))
	assert.True(t, selfContactInitialized(t, first.db, second.user.ID))
	assert.Equal(t, bob.VCardUID, second.me(t))
	assert.EqualValues(t, 1, second.contacts(t))
	assert.False(t, selfContactInitialized(t, first.db, legacy.ID), "an account that never chose keeps its one automatic contact")
}

// Guard: the flag is CRM-only bookkeeping and appears in no response.
func TestSelfContactInitialized_StaysOutOfEveryResponse(t *testing.T) {
	e := newSelfInitEnv(t)
	alice := e.contact(t, "Alice")
	id := strconv.FormatUint(uint64(e.user.ID), 10)
	steps := []struct {
		method, path string
		body         any
		want         int
	}{
		{http.MethodPatch, "/users/me/self-contact", map[string]any{"vcard_uid": alice.VCardUID}, http.StatusOK},
		{http.MethodGet, "/users/me", nil, http.StatusOK},
		{http.MethodGet, "/export/account", nil, http.StatusOK},
		{http.MethodPatch, "/users/me/self-contact", map[string]any{"vcard_uid": nil}, http.StatusOK},
		{http.MethodGet, "/users/me", nil, http.StatusOK},
		{http.MethodGet, "/export/account", nil, http.StatusOK},
		{http.MethodPost, "/admin/users", map[string]any{"username": "made", "email": "made@example.com", "password": strongPassword}, http.StatusCreated},
		{http.MethodGet, "/admin/users", nil, http.StatusOK},
		{http.MethodGet, "/admin/users/" + id, nil, http.StatusOK},
	}
	for _, s := range steps {
		w := e.do(t, s.method, s.path, s.body)
		require.Equal(t, s.want, w.Code, "%s %s: %s", s.method, s.path, w.Body.String())
		assert.NotRegexp(t, `(?i)self_?contact_?initialized`, w.Body.String(), "%s %s", s.method, s.path)
	}
}
