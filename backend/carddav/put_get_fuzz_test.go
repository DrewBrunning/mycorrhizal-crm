package carddav

// FuzzCardDAVPutGet (issue #3465 item 6) is the hostile-input counterpart to
// the echo suite: it drives the real CardDAV PUT and GET backends with
// arbitrary vCard bytes seeded from the RFC golden fixtures. The server must
// never panic on a decoded card, and the client's standard GET-then-PUT-echo
// loop must converge: putting the card GET returned must not advance the
// contact revision. The one exception is a served card carrying a synthesized
// online-service link (issue #3904): the first echo writes that URL back, and
// every later echo must then be a no-op.

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"reflect"
	"testing"

	"mycorrhizal/internal/dbtest"
	"mycorrhizal/internal/rfctest"
	"mycorrhizal/models"

	"github.com/emersion/go-vcard"
	"github.com/emersion/go-webdav"
	webdavcarddav "github.com/emersion/go-webdav/carddav"
)

var carddavPutGetSeeds = []string{
	"rfc6350-baseline.v4.vcf",
	"rfc2426-baseline.v3.vcf",
	"n-expanded.v4.vcf",
	"adr-expanded.v4.vcf",
	"adr-tz.v4.vcf",
	"created.v4.vcf",
	"gramgender.v4.vcf",
	"pronouns.v4.vcf",
	"socialprofile.v4.vcf",
	"title-role.v4.vcf",
}

const maxCardDAVPutInput = 1 << 20 // 1 MiB, matching the other import fuzzers

func FuzzCardDAVPutGet(f *testing.F) {
	for _, name := range carddavPutGetSeeds {
		f.Add(rfctest.LoadFixture(name))
	}

	db := dbtest.New(f)
	photoDir := f.TempDir()
	user := models.User{Username: "fuzzuser", Password: "password123!A", Email: "fuzz@example.com"}
	if err := db.Create(&user).Error; err != nil {
		f.Fatalf("seed fuzz user: %v", err)
	}

	f.Fuzz(func(t *testing.T, data []byte) {
		if len(data) > maxCardDAVPutInput {
			return
		}
		card, err := vcard.NewDecoder(bytes.NewReader(data)).Decode()
		if err != nil || card.Value(vcard.FieldVersion) == "" {
			return
		}

		// Keep each input's contact inside a rolled-back transaction so the
		// fuzzer can run indefinitely without growing the database.
		tx := db.Begin()
		if tx.Error != nil {
			t.Fatalf("begin: %v", tx.Error)
		}
		defer func() { _ = tx.Rollback().Error }()

		sum := sha256.Sum256(data)
		uid := "fuzz-" + hex.EncodeToString(sum[:12])
		card.SetValue(vcard.FieldUID, uid)
		path := "/carddav/addressbooks/fuzzuser/contacts/" + uid + ".vcf"

		backend := NewBackend(tx, photoDir)
		ctx := ContextWithUser(context.Background(), user.ID, "fuzzuser", tx, photoDir, "text/vcard;version=4.0")

		if _, err := backend.PutAddressObject(ctx, path, card, nil); err != nil {
			return // a server-side validation refusal is a defined outcome
		}
		got, err := backend.GetAddressObject(ctx, path, nil)
		if err != nil {
			t.Fatalf("GET after a successful PUT: %v", err)
		}

		var before models.Contact
		if err := tx.Where("user_id = ? AND vcard_uid = ?", user.ID, uid).First(&before).Error; err != nil {
			t.Fatalf("stored contact after PUT: %v", err)
		}

		// A served card that differs from the raw stored export carries a
		// synthesized link, which the first echo is specified to persist.
		raw := backend.contactToAddressObjectWithLinkResolution(ctx, &before, nil, false)
		synthesized := !reflect.DeepEqual(raw.Card, got.Card)

		echo := func(obj *webdavcarddav.AddressObject) models.Contact {
			if _, err := backend.PutAddressObject(ctx, path, obj.Card, &webdavcarddav.PutAddressObjectOptions{
				IfMatch: webdav.ConditionalMatch(`"` + obj.ETag + `"`),
			}); err != nil {
				t.Fatalf("echo PUT of the card GET returned: %v", err)
			}
			var stored models.Contact
			if err := tx.Where("user_id = ? AND vcard_uid = ?", user.ID, uid).First(&stored).Error; err != nil {
				t.Fatalf("stored contact after echo PUT: %v", err)
			}
			return stored
		}

		after := echo(got)
		if synthesized {
			before = after
			next, err := backend.GetAddressObject(ctx, path, nil)
			if err != nil {
				t.Fatalf("GET after the link write-back: %v", err)
			}
			after = echo(next)
		}
		if after.Revision != before.Revision {
			t.Fatalf("echo PUT advanced revision %d -> %d for UID %s", before.Revision, after.Revision, uid)
		}
	})
}
