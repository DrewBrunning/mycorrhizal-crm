package services

// Per-subscription sync serialization (issue #3465 item 3). SyncSubscription
// holds a per-subscription mutex; without it two overlapping runs (a manual
// "sync now" racing the scheduled job) both start from the same sync-token and
// reconcile the same cards, duplicating links (or failing on a unique index).
//
// The fake's reportHook lets one sync-collection REPORT block while the second
// goroutine starts, so an absent lock produces two genuinely in-flight REPORTs
// rather than a race the scheduler usually serializes by accident.

import (
	"context"
	"fmt"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func TestSyncSubscription_ConcurrentRunsSerialize(t *testing.T) {
	db := dbtest.New(t)
	cfg := contactSyncTestConfig()
	user := createContactSyncTestUser(t, db)

	fake := newFakeCardDAVServer(t, "/addressbooks/test/contacts/")
	defer fake.Close()

	const cardCount = 12
	for i := 0; i < cardCount; i++ {
		uid := fmt.Sprintf("concurrent-uid-%02d", i)
		fake.seedCard("/addressbooks/test/contacts/"+uid+".vcf",
			lifecycleCard(t, uid, "Concurrent", fmt.Sprintf("Person%02d", i), uid+"@example.com"))
	}

	var inFlight, maxInFlight atomic.Int32
	entered := make(chan struct{})
	secondEntered := make(chan struct{})
	release := make(chan struct{})
	var enteredOnce, secondOnce sync.Once
	fake.reportHook = func() {
		n := inFlight.Add(1)
		defer inFlight.Add(-1)
		for {
			max := maxInFlight.Load()
			if n <= max || maxInFlight.CompareAndSwap(max, n) {
				break
			}
		}
		if n > 1 {
			secondOnce.Do(func() { close(secondEntered) })
		}
		enteredOnce.Do(func() {
			close(entered)
			<-release
		})
	}

	sub := newFakeSubscription(t, db, cfg, user.ID, fake.bookURL())
	service := NewContactSyncService(false)

	type result struct {
		stats ContactSyncStats
		err   error
	}
	results := make(chan result, 2)
	run := func() {
		stats, err := service.SyncSubscription(context.Background(), db, cfg, sub)
		results <- result{stats: stats, err: err}
	}

	go run()
	select {
	case <-entered:
	case <-time.After(10 * time.Second):
		t.Fatal("the first REPORT never entered the fake")
	}
	go run()

	select {
	case <-secondEntered:
		t.Error("a second sync-collection REPORT entered while the first was still in flight — the per-subscription lock did not serialize the runs")
	case <-time.After(200 * time.Millisecond):
		// Expected: the second run is waiting for the subscription lock.
	}
	close(release)

	first, second := <-results, <-results
	require.NoError(t, first.err, "first concurrent run")
	require.NoError(t, second.err, "second concurrent run")

	assert.EqualValues(t, 1, maxInFlight.Load(), "at most one sync-collection REPORT may be in flight for a subscription")
	assert.Equal(t, cardCount, first.stats.Created+second.stats.Created, "the two runs together must create each card exactly once")

	require.Equal(t, int64(cardCount), countContactRows(t, db, user.ID), "no duplicate contacts")
	var links, distinctHrefs int64
	require.NoError(t, db.Model(&models.ContactSyncLink{}).Where("subscription_id = ?", sub.ID).Count(&links).Error)
	require.NoError(t, db.Model(&models.ContactSyncLink{}).Where("subscription_id = ?", sub.ID).
		Distinct("href").Count(&distinctHrefs).Error)
	assert.Equal(t, int64(cardCount), links, "each card must have exactly one contact_sync_link")
	assert.Equal(t, links, distinctHrefs, "there must be no duplicate contact_sync_links")

	require.NoError(t, db.First(sub, sub.ID).Error)
	assert.Equal(t, fake.currentToken(), sub.SyncToken, "the latest sync token must be the one stored")
}
