package controllers

import (
	"bytes"
	"encoding/binary"
	"encoding/json"
	"image"
	"image/color"
	"image/jpeg"
	"mime/multipart"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strconv"
	"testing"

	"mycorrhizal/config"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// setupAttachmentRouter builds a real-schema router over a temp attachments
// directory. It wires the real DefaultBodySizeLimitMiddleware (issue #375:
// hostile-input E2E must exercise the actual request pipeline, not call
// controller functions directly bypassing the limits main.go puts in front
// of them) exactly as main.go does, ahead of the route handlers.
func setupAttachmentRouter(t *testing.T) (*gorm.DB, *gin.Engine, models.User, string) {
	t.Helper()
	db := dbtest.New(t)
	user := models.User{Username: "attachments", Password: "password123!A", Email: "attachments@example.com"}
	require.NoError(t, db.Create(&user).Error)

	attachmentsDir := filepath.Join(t.TempDir(), "attachments")
	cfg := config.Config{ProfilePhotoDir: t.TempDir(), AttachmentsDir: attachmentsDir}

	gin.SetMode(gin.ReleaseMode)
	router := gin.Default()
	router.MaxMultipartMemory = 10 << 20
	router.Use(middleware.DefaultBodySizeLimitMiddleware())
	router.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Set("userID", user.ID)
		c.Set("cfg", cfg)
		c.Next()
	})
	router.POST("/contacts/:id/attachments", func(c *gin.Context) { UploadAttachment(c, &cfg) })
	router.GET("/contacts/:id/attachments", ListContactAttachments)
	router.GET("/attachments/:id/download", func(c *gin.Context) { DownloadAttachment(c, &cfg) })
	router.DELETE("/attachments/:id", func(c *gin.Context) { DeleteAttachment(c, &cfg) })
	router.DELETE("/contacts/:id", DeleteContact)
	return db, router, user, attachmentsDir
}

// uploadFile posts a multipart attachment and returns the recorder + attachment.
func uploadFile(t *testing.T, router *gin.Engine, contactID string, filename string, contentType string, data []byte) *httptest.ResponseRecorder {
	t.Helper()
	var buf bytes.Buffer
	w := multipart.NewWriter(&buf)
	part, err := w.CreateFormFile("file", filename)
	require.NoError(t, err)
	_, err = part.Write(data)
	require.NoError(t, err)
	require.NoError(t, w.Close())

	req, _ := http.NewRequest("POST", "/contacts/"+contactID+"/attachments", &buf)
	req.Header.Set("Content-Type", w.FormDataContentType())
	rec := httptest.NewRecorder()
	router.ServeHTTP(rec, req)
	return rec
}

func decodeAttachment(t *testing.T, rec *httptest.ResponseRecorder) models.Attachment {
	t.Helper()
	var body struct {
		Attachment models.Attachment `json:"attachment"`
	}
	require.NoError(t, json.Unmarshal(rec.Body.Bytes(), &body))
	return body.Attachment
}

// reloadAttachment fetches the full row from the DB — StoredName is
// deliberately json:"-" on the wire, so tests read it from the database.
func reloadAttachment(t *testing.T, db *gorm.DB, id uint) models.Attachment {
	t.Helper()
	var att models.Attachment
	require.NoError(t, db.First(&att, id).Error)
	return att
}

func TestAttachmentUploadBodyLimit(t *testing.T) {
	assert.Equal(t, int64(maxAttachmentSize+(1<<20)), AttachmentUploadBodyLimit(),
		"the route cap adds 1 MB of multipart overhead to the 25 MB file cap")
}

func TestAttachmentRoundTrip(t *testing.T) {
	db, router, user, dir := setupAttachmentRouter(t)
	contact := models.Contact{UserID: user.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&contact).Error)

	rec := uploadFile(t, router, itoa2(contact.ID), "cv.pdf", "application/pdf", []byte("%PDF-1.4 fake pdf"))
	require.Equal(t, http.StatusCreated, rec.Code, rec.Body.String())
	att := decodeAttachment(t, rec)
	att = reloadAttachment(t, db, att.ID)
	assert.Equal(t, "cv.pdf", att.OriginalName)
	assert.Equal(t, "application/pdf", att.ContentType)
	assert.Equal(t, int64(len("%PDF-1.4 fake pdf")), att.SizeBytes)

	// The file exists on disk under the stored UUID name.
	_, err := os.Stat(filepath.Join(dir, att.StoredName))
	require.NoError(t, err)

	// Download returns the bytes.
	dl := httptest.NewRecorder()
	req, _ := http.NewRequest("GET", "/attachments/"+itoa2(att.ID)+"/download", nil)
	router.ServeHTTP(dl, req)
	require.Equal(t, http.StatusOK, dl.Code)
	assert.Equal(t, "%PDF-1.4 fake pdf", dl.Body.String())
	assert.Contains(t, dl.Header().Get("Content-Disposition"), "inline", "pdf is on the inline allow-list")
	assert.Equal(t, "nosniff", dl.Header().Get("X-Content-Type-Options"))

	// Delete removes the record and the file.
	del := httptest.NewRecorder()
	req, _ = http.NewRequest("DELETE", "/attachments/"+itoa2(att.ID), nil)
	router.ServeHTTP(del, req)
	require.Equal(t, http.StatusOK, del.Code)
	_, err = os.Stat(filepath.Join(dir, att.StoredName))
	assert.True(t, os.IsNotExist(err), "deleting an attachment must remove its file")
}

// jpegWithFakeExif builds a small valid JPEG with a synthetic APP1 segment
// signed "Exif\x00\x00" spliced in right after the SOI marker — a stand-in
// for a camera's GPS/serial metadata block.
func jpegWithFakeExif(t *testing.T) []byte {
	t.Helper()
	img := image.NewRGBA(image.Rect(0, 0, 4, 4))
	for y := 0; y < 4; y++ {
		for x := 0; x < 4; x++ {
			img.Set(x, y, color.RGBA{R: uint8(x * 60), G: uint8(y * 60), B: 128, A: 255})
		}
	}
	var buf bytes.Buffer
	require.NoError(t, jpeg.Encode(&buf, img, &jpeg.Options{Quality: 90}))
	plain := buf.Bytes()

	payload := append([]byte("Exif\x00\x00"), bytes.Repeat([]byte{0xAB}, 40)...) // stand-in GPS IFD bytes
	lenBytes := make([]byte, 2)
	binary.BigEndian.PutUint16(lenBytes, uint16(len(payload)+2))

	out := make([]byte, 0, len(plain)+len(payload)+4)
	out = append(out, plain[:2]...) // SOI
	out = append(out, 0xFF, 0xE1)   // APP1 marker
	out = append(out, lenBytes...)
	out = append(out, payload...)
	out = append(out, plain[2:]...)
	return out
}

// TestAttachmentUploadStripsJPEGExif is the end-to-end proof for issue #945:
// a JPEG carrying EXIF/GPS metadata has it stripped by the time it reaches
// disk, exercised through the real upload handler (not the stripper unit
// tests in package attachments).
func TestAttachmentUploadStripsJPEGExif(t *testing.T) {
	db, router, user, _ := setupAttachmentRouter(t)
	contact := models.Contact{UserID: user.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&contact).Error)

	withExif := jpegWithFakeExif(t)
	require.Contains(t, string(withExif), "Exif", "fixture sanity check: the pre-upload bytes do carry an Exif segment")

	rec := uploadFile(t, router, itoa2(contact.ID), "photo.jpg", "image/jpeg", withExif)
	require.Equal(t, http.StatusCreated, rec.Code, rec.Body.String())
	att := reloadAttachment(t, db, decodeAttachment(t, rec).ID)

	dl := httptest.NewRecorder()
	req, _ := http.NewRequest("GET", "/attachments/"+itoa2(att.ID)+"/download", nil)
	router.ServeHTTP(dl, req)
	require.Equal(t, http.StatusOK, dl.Code)

	assert.NotContains(t, dl.Body.String(), "Exif", "EXIF must be stripped before the file reaches disk")
	assert.Less(t, int64(dl.Body.Len()), int64(len(withExif)), "stripped file must be smaller than the upload")
	assert.Equal(t, int64(dl.Body.Len()), att.SizeBytes, "the recorded size must match the stored (stripped) bytes, not the upload size")
}

// TestAttachmentUploadNonImagePassesThroughUnchanged proves the EXIF-strip
// dispatch (issue #945) only touches JPEG/PNG — a non-image attachment (and,
// by the same dispatch, an unstripped format like HEIC) round-trips
// byte-identical. TestAttachmentRoundTrip already pins this for PDF; this
// makes the "only images are touched" scope boundary explicit.
func TestAttachmentUploadNonImagePassesThroughUnchanged(t *testing.T) {
	db, router, user, _ := setupAttachmentRouter(t)
	contact := models.Contact{UserID: user.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&contact).Error)

	data := []byte("just some plain text content, not an image at all")
	rec := uploadFile(t, router, itoa2(contact.ID), "notes.txt", "text/plain", data)
	require.Equal(t, http.StatusCreated, rec.Code, rec.Body.String())
	att := reloadAttachment(t, db, decodeAttachment(t, rec).ID)
	assert.Equal(t, int64(len(data)), att.SizeBytes)

	dl := httptest.NewRecorder()
	req, _ := http.NewRequest("GET", "/attachments/"+itoa2(att.ID)+"/download", nil)
	router.ServeHTTP(dl, req)
	require.Equal(t, http.StatusOK, dl.Code)
	assert.Equal(t, string(data), dl.Body.String())
}

func TestAttachmentCrossUserDenied(t *testing.T) {
	db, router, user, _ := setupAttachmentRouter(t)
	other := models.User{Username: "attachments-other", Password: "password123!A", Email: "attachments-other@example.com"}
	require.NoError(t, db.Create(&other).Error)
	otherContact := models.Contact{UserID: other.ID, Firstname: "Theirs"}
	require.NoError(t, db.Create(&otherContact).Error)

	// The calling user cannot upload to another user's contact.
	rec := uploadFile(t, router, itoa2(otherContact.ID), "x.txt", "text/plain", []byte("x"))
	assert.Equal(t, http.StatusNotFound, rec.Code, "uploading to another user's contact must 404")

	// Upload to our own contact, then confirm the other user's ID is not
	// reachable via the API (the router is bound to the first user).
	mine := models.Contact{UserID: user.ID, Firstname: "Mine"}
	require.NoError(t, db.Create(&mine).Error)
	rec = uploadFile(t, router, itoa2(mine.ID), "x.txt", "text/plain", []byte("x"))
	require.Equal(t, http.StatusCreated, rec.Code, rec.Body.String())
	att := decodeAttachment(t, rec)
	// A second router bound to the other user must not see it (loadOwnedAttachment
	// scopes by user_id).
	gin.SetMode(gin.ReleaseMode)
	otherCfg := config.Config{AttachmentsDir: filepath.Join(t.TempDir(), "other-attachments")}
	router2 := gin.Default()
	router2.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Set("userID", other.ID)
		c.Set("cfg", otherCfg)
		c.Next()
	})
	router2.GET("/attachments/:id/download", func(c *gin.Context) { DownloadAttachment(c, &otherCfg) })
	dl := httptest.NewRecorder()
	req, _ := http.NewRequest("GET", "/attachments/"+itoa2(att.ID)+"/download", nil)
	router2.ServeHTTP(dl, req)
	assert.Equal(t, http.StatusNotFound, dl.Code, "another user's attachment must not be downloadable")
}

func TestAttachmentTraversalFilenameNeutralized(t *testing.T) {
	db, router, user, dir := setupAttachmentRouter(t)
	contact := models.Contact{UserID: user.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&contact).Error)

	rec := uploadFile(t, router, itoa2(contact.ID), "../../../etc/passwd", "text/plain", []byte("root:x:0:0"))
	require.Equal(t, http.StatusCreated, rec.Code, rec.Body.String())
	att := reloadAttachment(t, db, decodeAttachment(t, rec).ID)

	// The stored name is a UUID — the traversal never reached the filesystem.
	assert.Equal(t, filepath.Base(att.StoredName), att.StoredName)
	_, err := os.Stat(filepath.Join(dir, att.StoredName))
	require.NoError(t, err)

	// Download still works; the display name is sanitized into a single segment.
	dl := httptest.NewRecorder()
	req, _ := http.NewRequest("GET", "/attachments/"+itoa2(att.ID)+"/download", nil)
	router.ServeHTTP(dl, req)
	require.Equal(t, http.StatusOK, dl.Code)
	assert.Contains(t, dl.Header().Get("Content-Disposition"), "attachment", "text/plain is not inline")
	assert.NotContains(t, dl.Header().Get("Content-Disposition"), "..", "the display name must not carry the traversal")
}

func TestAttachmentRejectsSVGAndHTML(t *testing.T) {
	db, router, user, _ := setupAttachmentRouter(t)
	contact := models.Contact{UserID: user.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&contact).Error)

	svg := []byte(`<svg xmlns="http://www.w3.org/2000/svg"><script>alert(1)</script></svg>`)
	rec := uploadFile(t, router, itoa2(contact.ID), "evil.svg", "image/svg+xml", svg)
	assert.Equal(t, http.StatusBadRequest, rec.Code, "SVG upload must be rejected")

	html := []byte(`<html><script>alert(1)</script></html>`)
	rec = uploadFile(t, router, itoa2(contact.ID), "evil.html", "text/html", html)
	assert.Equal(t, http.StatusBadRequest, rec.Code, "HTML upload must be rejected")

	var count int64
	require.NoError(t, db.Model(&models.Attachment{}).Count(&count).Error)
	assert.Zero(t, count, "rejected uploads must not leave records")
}

// TestAttachmentPolyglotMislabeledContentSniffed is issue #375's E2E case:
// TestAttachmentRejectsSVGAndHTML above proves SVG/HTML is rejected when
// honestly labeled. This proves the rejection is driven by sniffing the
// actual bytes (http.DetectContentType + hasMarkupSignature), not by
// trusting the filename or the client-declared multipart Content-Type — an
// attacker controls both of those, so a defense that trusted either would be
// trivially bypassed by relabeling an SVG/HTML payload as an image.
func TestAttachmentPolyglotMislabeledContentSniffed(t *testing.T) {
	db, router, user, dir := setupAttachmentRouter(t)
	contact := models.Contact{UserID: user.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&contact).Error)

	// SVG content, labeled as an ordinary PNG image (extension + declared
	// Content-Type both lie). Must still be rejected.
	svg := []byte(`<svg xmlns="http://www.w3.org/2000/svg"><script>alert(document.cookie)</script></svg>`)
	rec := uploadFile(t, router, itoa2(contact.ID), "vacation-photo.png", "image/png", svg)
	assert.Equal(t, http.StatusBadRequest, rec.Code, "SVG mislabeled as PNG must still be rejected")

	// HTML content, labeled as a PDF. Must still be rejected.
	html := []byte(`<!doctype html><html><body><script>alert(document.cookie)</script></body></html>`)
	rec = uploadFile(t, router, itoa2(contact.ID), "invoice.pdf", "application/pdf", html)
	assert.Equal(t, http.StatusBadRequest, rec.Code, "HTML mislabeled as PDF must still be rejected")

	var count int64
	require.NoError(t, db.Model(&models.Attachment{}).Count(&count).Error)
	assert.Zero(t, count, "rejected mislabeled uploads must not leave records")

	// The converse also holds: a genuine image mislabeled with the WRONG
	// extension/content-type is still accepted (sniffing isn't fooled the
	// other direction either) and, once stored, downloads with the sniffed
	// (correct) type plus nosniff — the header a browser actually obeys.
	png := realTinyPNG(t)
	rec = uploadFile(t, router, itoa2(contact.ID), "notes.txt", "text/plain", png)
	require.Equal(t, http.StatusCreated, rec.Code, rec.Body.String())
	att := decodeAttachment(t, rec)
	att = reloadAttachment(t, db, att.ID)
	assert.Equal(t, "image/png", att.ContentType, "content type is sniffed from bytes, not trusted from the mislabeled extension")

	dl := httptest.NewRecorder()
	req, _ := http.NewRequest("GET", "/attachments/"+itoa2(att.ID)+"/download", nil)
	router.ServeHTTP(dl, req)
	require.Equal(t, http.StatusOK, dl.Code)
	assert.Equal(t, "nosniff", dl.Header().Get("X-Content-Type-Options"))
	assert.Contains(t, dl.Header().Get("Content-Disposition"), "inline", "png is on the inline allow-list")

	_, err := os.Stat(filepath.Join(dir, att.StoredName))
	require.NoError(t, err)
}

func TestDeleteContactRemovesAttachmentFiles(t *testing.T) {
	db, router, user, dir := setupAttachmentRouter(t)
	contact := models.Contact{UserID: user.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&contact).Error)

	rec := uploadFile(t, router, itoa2(contact.ID), "doc.pdf", "application/pdf", []byte("%PDF"))
	require.Equal(t, http.StatusCreated, rec.Code, rec.Body.String())
	att := reloadAttachment(t, db, decodeAttachment(t, rec).ID)
	filePath := filepath.Join(dir, att.StoredName)
	_, err := os.Stat(filePath)
	require.NoError(t, err)

	// Deleting the contact keeps the attachment file on disk (the contact is
	// restorable from the trash, ADR 0037); only a purge removes it.
	del := httptest.NewRecorder()
	req, _ := http.NewRequest("DELETE", "/contacts/"+itoa2(contact.ID), nil)
	router.ServeHTTP(del, req)
	require.Equal(t, http.StatusOK, del.Code)
	_, err = os.Stat(filePath)
	assert.NoError(t, err, "deleting a contact keeps its attachment files until the contact is purged")

	files, perr := services.PurgeContact(db, contact.UserID, contact.ID)
	require.NoError(t, perr)
	services.RemovePurgedFiles(config.Config{AttachmentsDir: dir}, files)
	_, err = os.Stat(filePath)
	assert.True(t, os.IsNotExist(err), "purging the contact removes its attachment files")
}

func itoa2(id uint) string {
	return strconv.FormatUint(uint64(id), 10)
}

// TestAttachmentUploadRejectsMalformedJPEGWithExif is the issue #3458 proof:
// a JPEG whose Exif APP1 cannot be stripped because the file is malformed is
// refused with a typed 400 reason, and nothing is stored (it used to be saved
// with the GPS bytes intact).
func TestAttachmentUploadRejectsMalformedJPEGWithExif(t *testing.T) {
	db, router, user, dir := setupAttachmentRouter(t)
	contact := models.Contact{UserID: user.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&contact).Error)

	malformed := jpegWithFakeExif(t)[:60] // cut mid-structure, Exif APP1 intact
	require.Contains(t, string(malformed), "Exif")

	rec := uploadFile(t, router, itoa2(contact.ID), "photo.jpg", "image/jpeg", malformed)
	require.Equal(t, http.StatusBadRequest, rec.Code, rec.Body.String())
	var env struct {
		Error struct {
			ReasonCode string `json:"reason_code"`
		} `json:"error"`
	}
	require.NoError(t, json.Unmarshal(rec.Body.Bytes(), &env), rec.Body.String())
	assert.Equal(t, "attachment_metadata_strip_failed", env.Error.ReasonCode)

	var count int64
	require.NoError(t, db.Model(&models.Attachment{}).Where("user_id = ?", user.ID).Count(&count).Error)
	assert.Zero(t, count, "a rejected upload leaves no attachment row")
	entries, err := os.ReadDir(dir)
	if err != nil {
		require.True(t, os.IsNotExist(err), "unexpected error reading the attachments dir: %v", err)
	}
	assert.Empty(t, entries, "a rejected upload leaves nothing on disk")
}
