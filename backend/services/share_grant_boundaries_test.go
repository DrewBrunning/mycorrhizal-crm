package services

// Behaviour at the edges of the standing-share service (ADR 0042), written to
// raise the share-grant mutation floor (issue #4596): expiry instants, the
// pending caps, concurrent transitions, block authority, owner/recipient views
// and the recipient read payload.

import (
	"context"
	"fmt"
	"strings"
	"testing"
	"time"

	apperrors "mycorrhizal/errors"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

func (w *lcWorld) create(t *testing.T, in models.ShareGrantInput) (*models.ShareGrant, *apperrors.AppError) {
	t.Helper()
	return CreateShareGrant(w.db, w.owner.ID, in, w.fake.Now())
}

func (w *lcWorld) contactInput(sections ...string) models.ShareGrantInput {
	return models.ShareGrantInput{ToUserID: w.rcpt.ID, EntityType: models.ShareGrantEntityContact,
		EntityID: w.contact.VCardUID, Sections: sections}
}

func (w *lcWorld) user(t *testing.T, name string) models.User {
	t.Helper()
	u := models.User{Username: name, Email: name + "@example.com", Password: "x"}
	require.NoError(t, w.db.Create(&u).Error)
	return u
}

func reasonCodeOf(appErr *apperrors.AppError) string {
	if appErr == nil {
		return ""
	}
	return appErr.ReasonCode
}

// flipAfterFirstLoad moves the grant to status right after the service has
// loaded it, as a concurrent request would.
func flipAfterFirstLoad(t *testing.T, db *gorm.DB, id, status string) {
	t.Helper()
	const cb = "test:flip_after_first_load"
	done := false
	require.NoError(t, db.Callback().Query().After("gorm:query").Register(cb, func(tx *gorm.DB) {
		if !done && tx.Statement.Table == "share_grants" && tx.Error == nil {
			done = true
			tx.Session(&gorm.Session{NewDB: true}).Exec("UPDATE share_grants SET status = ? WHERE id = ?", status, id)
		}
	}))
	t.Cleanup(func() { _ = db.Callback().Query().Remove(cb) })
}

func TestEffectiveStatus_ExpiryInstants(t *testing.T) {
	now := time.Date(2026, 11, 7, 12, 0, 0, 0, time.UTC)
	const ttl = 30 * 24 * time.Hour
	past, future := now.Add(-time.Minute), now.Add(time.Minute)
	cases := []struct {
		name     string
		grant    models.ShareGrant
		forOwner bool
		want     string
	}{
		{"pending at the TTL", models.ShareGrant{Status: models.ShareGrantStatusPending, CreatedAt: now.Add(-ttl)}, false, models.ShareGrantStatusExpired},
		{"pending just inside the TTL", models.ShareGrant{Status: models.ShareGrantStatusPending, CreatedAt: now.Add(-ttl + time.Second)}, false, models.ShareGrantStatusPending},
		{"active never ages out", models.ShareGrant{Status: models.ShareGrantStatusActive, CreatedAt: now.Add(-2 * ttl)}, false, models.ShareGrantStatusActive},
		{"active past expires_at", models.ShareGrant{Status: models.ShareGrantStatusActive, CreatedAt: now, ExpiresAt: &past}, false, models.ShareGrantStatusExpired},
		{"active before expires_at", models.ShareGrant{Status: models.ShareGrantStatusActive, CreatedAt: now, ExpiresAt: &future}, false, models.ShareGrantStatusActive},
		{"owner sees blocked as pending", models.ShareGrant{Status: models.ShareGrantStatusBlocked, CreatedAt: now}, true, models.ShareGrantStatusPending},
		{"owner sees an old blocked as expired", models.ShareGrant{Status: models.ShareGrantStatusBlocked, CreatedAt: now.Add(-ttl)}, true, models.ShareGrantStatusExpired},
		{"owner sees a timed-out blocked as expired", models.ShareGrant{Status: models.ShareGrantStatusBlocked, CreatedAt: now, ExpiresAt: &past}, true, models.ShareGrantStatusExpired},
	}
	for _, tc := range cases {
		assert.Equal(t, tc.want, EffectiveStatus(&tc.grant, now, tc.forOwner), tc.name)
	}
}

func TestCreateShareGrant_SectionsAreDeduplicated(t *testing.T) {
	w := newLCWorld(t)
	g, appErr := w.create(t, w.contactInput("emails", "emails"))
	require.Nil(t, appErr)
	assert.Equal(t, []string{"emails"}, g.Sections)
	assert.Equal(t, []string{"emails"}, validSections([]string{"bogus", "emails", "emails"}))
}

func TestCreateShareGrant_PendingCaps(t *testing.T) {
	t.Run("per recipient", func(t *testing.T) {
		w := newLCWorld(t)
		for range MaxPendingShareGrantsPerPair - 1 {
			w.grant(t, models.ShareGrantStatusPending, nil)
		}
		_, appErr := w.create(t, w.contactInput("emails"))
		require.Nil(t, appErr, "the tenth pending grant to one recipient is allowed")

		_, appErr = w.create(t, models.ShareGrantInput{ToUserID: w.rcpt.ID, EntityType: models.ShareGrantEntityNote,
			EntityID: w.note(t).UUID})
		assert.EqualValues(t, apperrors.ReasonShareGrantPendingLimit, reasonCodeOf(appErr), "the eleventh is not")
	})

	t.Run("a full pair does not block another recipient", func(t *testing.T) {
		w := newLCWorld(t)
		for range MaxPendingShareGrantsPerPair {
			w.grant(t, models.ShareGrantStatusPending, nil)
		}
		other := w.user(t, "lc-other")
		in := w.contactInput("emails")
		in.ToUserID = other.ID
		_, appErr := w.create(t, in)
		assert.Nil(t, appErr)
	})

	t.Run("per sender", func(t *testing.T) {
		w := newLCWorld(t)
		for i := range MaxPendingShareGrantsPerSender - 1 {
			u := w.user(t, fmt.Sprintf("lc-cap-%d", i))
			w.grant(t, models.ShareGrantStatusPending, func(g *models.ShareGrant) { g.ToUserID = u.ID })
		}
		_, appErr := w.create(t, w.contactInput("emails"))
		require.Nil(t, appErr, "the fiftieth pending grant is allowed")

		in := w.contactInput("emails")
		in.ToUserID = w.user(t, "lc-cap-last").ID
		_, appErr = w.create(t, in)
		assert.EqualValues(t, apperrors.ReasonShareGrantPendingLimit, reasonCodeOf(appErr))
	})
}

func TestRespondToShareGrant_ExpiredPendingIsNotFound(t *testing.T) {
	w := newLCWorld(t)
	g := w.grant(t, models.ShareGrantStatusPending, func(g *models.ShareGrant) {
		g.ExpiresAt = ptrTime(w.fake.Now().Add(-time.Minute))
	})
	_, appErr := AcceptShareGrant(w.db, w.rcpt.ID, g.ID, w.fake.Now())
	require.NotNil(t, appErr)
	assert.Equal(t, ErrShareGrantNotFound().Error(), appErr.Error())
	assert.Equal(t, models.ShareGrantStatusPending, w.status(t, g.ID))
}

func TestShareGrantTransitions_RefuseEndedGrants(t *testing.T) {
	w := newLCWorld(t)
	revoked := w.grant(t, models.ShareGrantStatusRevoked, nil)
	declined := w.grant(t, models.ShareGrantStatusDeclined, nil)

	_, appErr := LeaveShareGrant(w.db, w.rcpt.ID, revoked.ID, w.fake.Now())
	assert.EqualValues(t, apperrors.ReasonShareGrantStateConflict, reasonCodeOf(appErr), "leave a revoked grant")
	_, appErr = LeaveShareGrant(w.db, w.rcpt.ID, declined.ID, w.fake.Now())
	assert.EqualValues(t, apperrors.ReasonShareGrantStateConflict, reasonCodeOf(appErr), "leave a declined grant")
	_, appErr = RevokeShareGrant(w.db, w.owner.ID, declined.ID, w.fake.Now())
	assert.EqualValues(t, apperrors.ReasonShareGrantStateConflict, reasonCodeOf(appErr), "revoke a declined grant")
	_, appErr = ReconfirmShareGrant(w.db, w.owner.ID, declined.ID, w.fake.Now())
	assert.EqualValues(t, apperrors.ReasonShareGrantStateConflict, reasonCodeOf(appErr), "reconfirm a declined grant")

	pending := w.grant(t, models.ShareGrantStatusPending, nil)
	out, appErr := RevokeShareGrant(w.db, w.owner.ID, pending.ID, w.fake.Now())
	require.Nil(t, appErr, "a pending grant can be revoked")
	assert.Equal(t, models.ShareGrantStatusRevoked, out.Status)
}

// Two requests racing to the same end state: the loser succeeds without a
// second audit event; a race to a different state is a conflict.
func TestShareGrantTransitions_ConcurrentWinner(t *testing.T) {
	type call func(w *lcWorld, id string) (*models.ShareGrant, *apperrors.AppError)
	cases := []struct {
		name, start, same, other, op string
		byOwner                      bool
		do                           call
	}{
		{"accept", models.ShareGrantStatusPending, models.ShareGrantStatusActive, models.ShareGrantStatusRevoked, models.AuditOpAccept, false,
			func(w *lcWorld, id string) (*models.ShareGrant, *apperrors.AppError) {
				return AcceptShareGrant(w.db, w.rcpt.ID, id, w.fake.Now())
			}},
		{"leave", models.ShareGrantStatusActive, models.ShareGrantStatusDeclined, models.ShareGrantStatusRevoked, models.AuditOpDecline, false,
			func(w *lcWorld, id string) (*models.ShareGrant, *apperrors.AppError) {
				return LeaveShareGrant(w.db, w.rcpt.ID, id, w.fake.Now())
			}},
		{"revoke", models.ShareGrantStatusActive, models.ShareGrantStatusRevoked, models.ShareGrantStatusDeclined, models.AuditOpRevoke, true,
			func(w *lcWorld, id string) (*models.ShareGrant, *apperrors.AppError) {
				return RevokeShareGrant(w.db, w.owner.ID, id, w.fake.Now())
			}},
	}
	for _, tc := range cases {
		t.Run(tc.name+" lost to the same state", func(t *testing.T) {
			w := newLCWorld(t)
			g := w.grant(t, tc.start, nil)
			flipAfterFirstLoad(t, w.db, g.ID, tc.same)
			out, appErr := tc.do(w, g.ID)
			require.Nil(t, appErr)
			assert.Equal(t, tc.same, out.Status)
			assert.Empty(t, w.audits(t, w.owner.ID, tc.op), "the winner audited it, not this request")
		})
		t.Run(tc.name+" lost to another state", func(t *testing.T) {
			w := newLCWorld(t)
			g := w.grant(t, tc.start, nil)
			flipAfterFirstLoad(t, w.db, g.ID, tc.other)
			_, appErr := tc.do(w, g.ID)
			assert.EqualValues(t, apperrors.ReasonShareGrantStateConflict, reasonCodeOf(appErr))
		})
	}
}

func TestUpdateShareGrant_ExpiryAndSections(t *testing.T) {
	w := newLCWorld(t)
	g, appErr := w.create(t, w.contactInput("emails", "phones"))
	require.Nil(t, appErr)
	update := func(id string, in models.ShareGrantPatchInput) (*models.ShareGrant, *apperrors.AppError) {
		return UpdateShareGrant(w.db, w.owner.ID, id, in, nil, w.fake.Now())
	}
	expiry := func(v *time.Time) models.ShareGrantPatchInput {
		return models.ShareGrantPatchInput{ExpiresAt: models.NullableTime{Set: true, Value: v}}
	}
	sections := func(s ...string) models.ShareGrantPatchInput {
		list := append([]string{}, s...)
		return models.ShareGrantPatchInput{Sections: &list}
	}

	_, appErr = update(g.ID, expiry(ptrTime(w.fake.Now())))
	assert.EqualValues(t, apperrors.ReasonValidationInvalid, reasonCodeOf(appErr), "an expiry of now is not in the future")

	later := w.fake.Now().Add(time.Hour)
	out, appErr := update(g.ID, expiry(&later))
	require.Nil(t, appErr)
	require.NotNil(t, out.ExpiresAt)
	assert.True(t, out.ExpiresAt.Equal(later))

	out, appErr = update(g.ID, expiry(nil))
	require.Nil(t, appErr)
	assert.Nil(t, out.ExpiresAt, "an explicit null clears the expiry")

	_, appErr = update(g.ID, sections())
	assert.EqualValues(t, apperrors.ReasonValidationInvalid, reasonCodeOf(appErr), "no sections at all")
	_, appErr = update(g.ID, sections("bogus"))
	assert.EqualValues(t, apperrors.ReasonContactShareSectionUnknown, reasonCodeOf(appErr))
	_, appErr = update(g.ID, sections("emails", "addresses"))
	assert.EqualValues(t, apperrors.ReasonShareGrantWideningRefused, reasonCodeOf(appErr))

	require.NoError(t, w.db.Model(&models.ShareGrant{}).Where("id = ?", g.ID).
		UpdateColumn("reconfirm_sections", `["emails","phones"]`).Error)
	out, appErr = update(g.ID, sections("phones"))
	require.Nil(t, appErr)
	assert.Equal(t, []string{"phones"}, out.Sections)
	assert.Equal(t, []string{"phones"}, out.ReconfirmSections, "only markers for kept sections survive")

	noteGrant := w.grant(t, models.ShareGrantStatusActive, nil)
	_, appErr = update(noteGrant.ID, sections("emails"))
	assert.EqualValues(t, apperrors.ReasonValidationInvalid, reasonCodeOf(appErr), "sections on a note grant")
}

func TestBlockShareSender_NeedsSomethingFromTheSender(t *testing.T) {
	now := time.Date(2026, 11, 7, 12, 0, 0, 0, time.UTC)
	t.Run("a grant is enough", func(t *testing.T) {
		w := newLCWorld(t)
		g := w.grant(t, models.ShareGrantStatusActive, nil)
		view, appErr := BlockShareSender(w.db, w.rcpt.ID, w.owner.ID, now)
		require.Nil(t, appErr)
		assert.Equal(t, w.owner.ID, view.UserID)
		assert.Equal(t, "lc-owner", view.Username)
		assert.True(t, view.CreatedAt.Equal(now), "the stored block is returned, got %s", view.CreatedAt)
		assert.Equal(t, models.ShareGrantStatusDeclined, w.status(t, g.ID))
	})
	t.Run("a one-time share is enough", func(t *testing.T) {
		w := newLCWorld(t)
		share := models.ContactShare{FromUserID: w.owner.ID, ToUserID: w.rcpt.ID, Status: models.ContactShareStatusPending,
			Payload: "{}"}
		require.NoError(t, w.db.Create(&share).Error)
		_, appErr := BlockShareSender(w.db, w.rcpt.ID, w.owner.ID, now)
		require.Nil(t, appErr)
	})
	t.Run("an existing block is enough", func(t *testing.T) {
		w := newLCWorld(t)
		require.NoError(t, w.db.Create(&models.ShareBlock{BlockerUserID: w.rcpt.ID, BlockedUserID: w.owner.ID, CreatedAt: now}).Error)
		view, appErr := BlockShareSender(w.db, w.rcpt.ID, w.owner.ID, now.Add(time.Hour))
		require.Nil(t, appErr)
		assert.True(t, view.CreatedAt.Equal(now), "the first block is kept")
	})
	t.Run("nothing visible is the one 404", func(t *testing.T) {
		w := newLCWorld(t)
		w.grant(t, models.ShareGrantStatusBlocked, nil)
		_, appErr := BlockShareSender(w.db, w.rcpt.ID, w.owner.ID, now)
		require.NotNil(t, appErr)
		assert.Equal(t, ErrShareGrantNotFound().Error(), appErr.Error())
	})
	t.Run("never yourself, even with a stray self block", func(t *testing.T) {
		w := newLCWorld(t)
		require.NoError(t, w.db.Create(&models.ShareBlock{BlockerUserID: w.rcpt.ID, BlockedUserID: w.rcpt.ID, CreatedAt: now}).Error)
		_, appErr := BlockShareSender(w.db, w.rcpt.ID, w.rcpt.ID, now)
		require.NotNil(t, appErr)
		assert.Equal(t, ErrShareGrantNotFound().Error(), appErr.Error())
	})
}

func TestShareBlocks_ListAndDelete(t *testing.T) {
	w := newLCWorld(t)
	require.NoError(t, w.db.Create(&models.ShareBlock{BlockerUserID: w.rcpt.ID, BlockedUserID: w.owner.ID, CreatedAt: w.fake.Now()}).Error)

	list, appErr := ListShareBlocks(w.db, w.rcpt.ID)
	require.Nil(t, appErr)
	require.Len(t, list, 1)
	assert.Equal(t, "lc-owner", list[0].Username)

	require.Nil(t, DeleteShareBlock(w.db, w.rcpt.ID, w.owner.ID))
	list, appErr = ListShareBlocks(w.db, w.rcpt.ID)
	require.Nil(t, appErr)
	assert.Empty(t, list)
}

func TestShareGrantViews_LabelsCountsAndHiddenResponses(t *testing.T) {
	w := newLCWorld(t)
	now := w.fake.Now()
	circle := models.Circle{UserID: w.owner.ID, Name: "Climbers"}
	require.NoError(t, w.db.Create(&circle).Error)
	require.NoError(t, w.db.Create(&models.CircleMember{CircleID: circle.ID, UserID: w.owner.ID, MemberVCardUID: w.contact.VCardUID}).Error)
	note := models.Note{UserID: w.owner.ID, Content: "Secret plan\nmore", Date: now}
	require.NoError(t, w.db.Create(&note).Error)

	contactGrant := w.grant(t, models.ShareGrantStatusBlocked, func(g *models.ShareGrant) {
		g.EntityType, g.EntityID, g.RespondedAt = models.ShareGrantEntityContact, w.contact.VCardUID, &now
		g.Sections = nil
	})
	view := OwnerView(w.db, &contactGrant, now)
	assert.Equal(t, "Zebulon Quillfeather", view.Label)
	assert.Nil(t, view.RespondedAt, "a blocked grant never shows a response")
	assert.Nil(t, view.MemberCount)
	assert.Equal(t, []string{}, view.Sections)

	circleGrant := w.grant(t, models.ShareGrantStatusActive, func(g *models.ShareGrant) {
		g.EntityType, g.EntityID, g.RespondedAt = models.ShareGrantEntityCircle, circle.ID, &now
		g.Sections = []string{"emails"}
	})
	view = OwnerView(w.db, &circleGrant, now)
	assert.Equal(t, "Climbers", view.Label)
	require.NotNil(t, view.MemberCount)
	assert.Equal(t, 1, *view.MemberCount)
	assert.NotNil(t, view.RespondedAt)
	assert.Equal(t, []string{"emails"}, view.Sections)

	// One live grant per (recipient, entity), so each gets its own recipient.
	noteGrant := func(status string) models.ShareGrant {
		to := w.user(t, "lc-reader-"+status).ID
		return w.grant(t, status, func(g *models.ShareGrant) { g.EntityID, g.ToUserID = note.UUID, to })
	}
	active := noteGrant(models.ShareGrantStatusActive)
	assert.Equal(t, "Secret plan", RecipientView(w.db, &active, now).Label)
	pending := noteGrant(models.ShareGrantStatusPending)
	assert.Equal(t, "Note", RecipientView(w.db, &pending, now).Label, "no note text before accepting")
}

func TestIncomingShareGrantsQuery_HidesUnansweredPastTTL(t *testing.T) {
	w := newLCWorld(t)
	now := w.fake.Now()
	old := now.Add(-ShareGrantPendingTTL - time.Hour)
	fresh := w.grant(t, models.ShareGrantStatusPending, nil)
	w.grant(t, models.ShareGrantStatusPending, func(g *models.ShareGrant) { g.CreatedAt = old })
	oldActive := w.grant(t, models.ShareGrantStatusActive, func(g *models.ShareGrant) { g.CreatedAt = old })

	var got []models.ShareGrant
	require.NoError(t, IncomingShareGrantsQuery(w.db, w.rcpt.ID, now).Find(&got).Error)
	ids := []string{}
	for _, g := range got {
		ids = append(ids, g.ID)
	}
	assert.ElementsMatch(t, []string{fresh.ID, oldActive.ID}, ids)
}

func TestReadShareGrantContent_EveryEntityType(t *testing.T) {
	w := newLCWorld(t)
	now := w.fake.Now()
	note := models.Note{UserID: w.owner.ID, Content: "note body", Date: now}
	require.NoError(t, w.db.Create(&note).Error)
	activity := models.Activity{UserID: w.owner.ID, Title: "Hike", Date: now}
	require.NoError(t, w.db.Create(&activity).Error)
	circle := models.Circle{UserID: w.owner.ID, Name: "Climbers"}
	require.NoError(t, w.db.Create(&circle).Error)
	require.NoError(t, w.db.Create(&models.CircleMember{CircleID: circle.ID, UserID: w.owner.ID, MemberVCardUID: w.contact.VCardUID}).Error)

	read := func(entityType, entityID string) *ShareGrantContent {
		g := w.grant(t, models.ShareGrantStatusActive, func(g *models.ShareGrant) {
			g.EntityType, g.EntityID, g.Sections = entityType, entityID, []string{"emails"}
		})
		out, appErr := ReadShareGrantContent(w.db, w.rcpt.ID, g.ID, t.TempDir(), now)
		require.Nil(t, appErr, entityType)
		assert.Equal(t, "lc-owner", out.OwnerUsername)
		return out
	}

	assert.Contains(t, string(read(models.ShareGrantEntityContact, w.contact.VCardUID).Contact), "Zebulon")
	assert.Equal(t, "note body", read(models.ShareGrantEntityNote, note.UUID).Note.Content)
	assert.Equal(t, "Hike", read(models.ShareGrantEntityActivity, activity.UUID).Activity.Title)
	shared := read(models.ShareGrantEntityCircle, circle.ID).Circle
	assert.Equal(t, 1, shared.MemberCount)
	assert.Equal(t, []ShareCircleMemberView{{DisplayName: "Zebulon Quillfeather"}}, shared.Members)
	assert.False(t, shared.Truncated)

	for i := range MaxShareGrantCircleMembers {
		c := models.Contact{UserID: w.owner.ID, Firstname: fmt.Sprintf("M%03d", i)}
		require.NoError(t, w.db.Create(&c).Error)
		require.NoError(t, w.db.Create(&models.CircleMember{CircleID: circle.ID, UserID: w.owner.ID, MemberVCardUID: c.VCardUID}).Error)
	}
	require.NoError(t, w.db.Exec("DELETE FROM share_grants WHERE entity_id = ?", circle.ID).Error)
	big := read(models.ShareGrantEntityCircle, circle.ID).Circle
	assert.Equal(t, MaxShareGrantCircleMembers+1, big.MemberCount)
	assert.Len(t, big.Members, MaxShareGrantCircleMembers)
	assert.True(t, big.Truncated)
}

func TestShareGrantLifecycle_CountsBatchesAndRevisions(t *testing.T) {
	assert.Equal(t, int64(111), ShareGrantLifecycleResult{Expired: 100, Purged: 10, NoticesPurged: 1}.Total())

	w := newLCWorld(t)
	past := w.fake.Now().Add(-time.Minute)
	var first models.ShareGrant
	for i := range shareGrantLifecycleBatch + 1 {
		g := w.grant(t, models.ShareGrantStatusActive, func(g *models.ShareGrant) {
			g.ExpiresAt, g.EntityID = &past, fmt.Sprintf("batch-%d", i)
		})
		if i == 0 {
			first = g
		}
	}
	old := w.fake.Now().AddDate(0, 0, -w.cfg.ShareGrantRetentionDays-1)
	require.NoError(t, w.db.Create(&models.ShareGrantNotification{UserID: w.rcpt.ID, FromUserID: w.owner.ID,
		Kind: models.ShareGrantNoticePending, EntityType: models.ShareGrantEntityNote, CreatedAt: old, UpdatedAt: old}).Error)

	res, err := RunShareGrantLifecycle(context.Background(), w.db, w.cfg)
	require.NoError(t, err)
	assert.Equal(t, int64(shareGrantLifecycleBatch+1), res.Expired, "every batch is processed")
	assert.Equal(t, int64(1), res.NoticesPurged)

	var stored models.ShareGrant
	require.NoError(t, w.db.First(&stored, "id = ?", first.ID).Error)
	assertAuditRevision(t, w.audits(t, w.owner.ID, models.AuditOpExpire), first.ID, stored.Revision)
}

// assertAuditRevision checks the snapshot audited for grant id carries the
// revision the row ended at.
func assertAuditRevision(t *testing.T, events []models.AuditEvent, id string, revision int64) {
	t.Helper()
	for _, ev := range events {
		if strings.Contains(ev.BeforeSnapshot, `"id":"`+id+`"`) {
			assert.Contains(t, ev.BeforeSnapshot, fmt.Sprintf(`"revision":%d`, revision))
			return
		}
	}
	t.Fatalf("no audit event for grant %s", id)
}

func TestShareGrantRevocationAudits_CarryTheNewRevision(t *testing.T) {
	t.Run("entity deleted", func(t *testing.T) {
		w := newLCWorld(t)
		g := w.grant(t, models.ShareGrantStatusActive, nil)
		_, err := RevokeShareGrantsForEntity(w.db, w.owner.ID, g.EntityType, g.EntityID, w.fake.Now())
		require.NoError(t, err)
		assertAuditRevision(t, w.audits(t, w.owner.ID, models.AuditOpRevoke), g.ID, g.Revision+1)
	})
	t.Run("recipient deleted", func(t *testing.T) {
		w := newLCWorld(t)
		g := w.grant(t, models.ShareGrantStatusActive, nil)
		require.NoError(t, AuditRecipientDeletion(w.db, w.rcpt.ID, w.fake.Now()))
		assertAuditRevision(t, w.audits(t, w.owner.ID, models.AuditOpRevoke), g.ID, g.Revision+1)
	})
}

func TestShareGrantLifecycleScheduled_RecordsASuccessfulRun(t *testing.T) {
	w := newLCWorld(t)
	_, err := RunShareGrantLifecycleScheduled(w.db, w.cfg)
	require.NoError(t, err)

	var job models.JobExecution
	require.NoError(t, w.db.Where("job_name = ?", models.JobNameShareGrantLifecycle).First(&job).Error)
	assert.Equal(t, models.JobOutcomeRan, job.LastOutcome, "a clean run is not recorded as a failure")
	assert.True(t, job.LastRunAt.Equal(w.fake.Now()), "last run is stamped, got %s", job.LastRunAt)
}
