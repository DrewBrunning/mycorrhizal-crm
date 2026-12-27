package routes

import (
	"bytes"
	"encoding/json"
	"io"
	"mime/multipart"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strconv"
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
	"gorm.io/gorm/logger"
)

// attachmentLimitEnv wires the real registered router with the same engine-wide
// body-limit middleware production installs ahead of RegisterRoutes. It mirrors
// how the attachment routes are reached through the live HTTP chain, not a bare
// test router that mounts only the handler.
type attachmentLimitEnv struct {
	db      *gorm.DB
	router  *gin.Engine
	cfg     *config.Config
	user    models.User
	contact models.Contact
	token   string
}

func newAttachmentLimitEnv(t *testing.T) *attachmentLimitEnv {
	t.Helper()
	gin.SetMode(gin.TestMode)

	db := dbtest.New(t)
	db.Logger = logger.Default.LogMode(logger.Silent)
	t.Cleanup(func() {
		if sqlDB, err := db.DB(); err == nil {
			_ = sqlDB.Close()
		}
	})

	cfg := &config.Config{
		JWTSecretKey:     "attachment-body-limit-test-secret-key-long-enough",
		JWTExpiryHours:   96,
		ProfilePhotoDir:  t.TempDir(),
		AttachmentsDir:   filepath.Join(t.TempDir(), "attachments"),
		FrontendURL:      "http://localhost:5173",
		Port:             "7300",
		ReminderTime:     "12:00",
		ReminderTimezone: "UTC",
	}

	// The API rate limiter is process-global; keep this test well clear of it.
	middleware.ConfigureAPIRateLimiter(time.Microsecond, 1_000_000)

	user := models.User{
		Username: "attachment-limit-owner",
		Email:    "attachment-limit@example.com",
		Password: "password123!A",
	}
	require.NoError(t, db.Create(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&contact).Error)
	token, err := services.IssueSession(db, user, cfg, "", "")
	require.NoError(t, err)

	router := gin.New()
	router.MaxMultipartMemory = 10 << 20
	router.Use(middleware.DefaultBodySizeLimitMiddleware())
	router.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Set("cfg", *cfg)
		c.Next()
	})
	RegisterRoutes(router, cfg, db, nil)

	return &attachmentLimitEnv{
		db:      db,
		router:  router,
		cfg:     cfg,
		user:    user,
		contact: contact,
		token:   token,
	}
}

func attachmentMultipart(t *testing.T, filename string, data []byte) (*bytes.Buffer, string) {
	t.Helper()
	var buf bytes.Buffer
	w := multipart.NewWriter(&buf)
	part, err := w.CreateFormFile("file", filename)
	require.NoError(t, err)
	_, err = part.Write(data)
	require.NoError(t, err)
	require.NoError(t, w.Close())
	return &buf, w.FormDataContentType()
}

func (e *attachmentLimitEnv) postUpload(t *testing.T, body *bytes.Buffer, contentType string, contentLength bool) *httptest.ResponseRecorder {
	t.Helper()
	path := "/api/v1/contacts/" + strconv.FormatUint(uint64(e.contact.ID), 10) + "/attachments"
	var req *http.Request
	if contentLength {
		req = httptest.NewRequest(http.MethodPost, path, bytes.NewReader(body.Bytes()))
		req.ContentLength = int64(body.Len())
		req.Header.Set("Content-Length", strconv.Itoa(body.Len()))
	} else {
		// Unknown length: no Content-Length header, so the middleware only wraps
		// the body in MaxBytesReader and the failure happens while the form is
		// read (the chunked-transfer shape).
		req = httptest.NewRequest(http.MethodPost, path, io.NopCloser(bytes.NewReader(body.Bytes())))
		req.ContentLength = -1
		req.TransferEncoding = []string{"chunked"}
		req.Header.Del("Content-Length")
	}
	req.Header.Set("Content-Type", contentType)
	req.Header.Set("Authorization", "Bearer "+e.token)
	req.RemoteAddr = uniqueTestClientIP() + ":1234"
	rec := httptest.NewRecorder()
	e.router.ServeHTTP(rec, req)
	return rec
}

func decodeEnvelopeError(t *testing.T, rec *httptest.ResponseRecorder) (code, reason string) {
	t.Helper()
	var env struct {
		Error struct {
			Code       string `json:"code"`
			ReasonCode string `json:"reason_code"`
		} `json:"error"`
	}
	require.NoError(t, json.Unmarshal(rec.Body.Bytes(), &env), "body: %s", rec.Body.String())
	return env.Error.Code, env.Error.ReasonCode
}

func attachmentState(t *testing.T, db *gorm.DB, dir string) (rows int64, files int) {
	t.Helper()
	require.NoError(t, db.Model(&models.Attachment{}).Count(&rows).Error)
	entries, err := os.ReadDir(dir)
	if err != nil {
		if os.IsNotExist(err) {
			return rows, 0
		}
		require.NoError(t, err)
	}
	return rows, len(entries)
}

// TestAttachmentUploadBodyLimitsThroughRegisteredRouter is the #4099
// regression table: the documented 25 MB attachment cap must be reachable
// through the real engine-wide 10 MB body-limit middleware and the attachment
// route's own larger limit. A file up to 25 MB succeeds; 25 MB + 1 byte is the
// handler's existing 400 attachment_file_too_large (status unchanged); a
// request over the route's 26 MB request cap gets the generic 413.
func TestAttachmentUploadBodyLimitsThroughRegisteredRouter(t *testing.T) {
	tests := []struct {
		name       string
		size       int
		wantStatus int
		wantReason string
	}{
		{name: "9MB succeeds", size: 9 << 20, wantStatus: http.StatusCreated},
		{name: "11MB succeeds past the global 10MB cap", size: 11 << 20, wantStatus: http.StatusCreated},
		{name: "exactly 25MB succeeds", size: 25 << 20, wantStatus: http.StatusCreated},
		{name: "25MB plus one byte is rejected by the handler", size: 25<<20 + 1, wantStatus: http.StatusBadRequest, wantReason: "attachment_file_too_large"},
		{name: "27MB request exceeds the route cap", size: 27 << 20, wantStatus: http.StatusRequestEntityTooLarge, wantReason: "common_request_body_too_large"},
	}

	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			env := newAttachmentLimitEnv(t)
			rowsBefore, filesBefore := attachmentState(t, env.db, env.cfg.AttachmentsDir)

			data := bytes.Repeat([]byte("a"), tc.size)
			body, contentType := attachmentMultipart(t, "file.bin", data)
			rec := env.postUpload(t, body, contentType, true)

			require.Equal(t, tc.wantStatus, rec.Code, rec.Body.String())
			rowsAfter, filesAfter := attachmentState(t, env.db, env.cfg.AttachmentsDir)
			if tc.wantStatus == http.StatusCreated {
				assert.Equal(t, rowsBefore+1, rowsAfter, "a successful upload stores one attachment row")
				assert.Equal(t, filesBefore+1, filesAfter, "a successful upload stores one file")
				return
			}

			code, reason := decodeEnvelopeError(t, rec)
			assert.Equal(t, tc.wantReason, reason)
			if tc.wantStatus == http.StatusRequestEntityTooLarge {
				assert.Equal(t, "PAYLOAD_TOO_LARGE", code)
			}
			assert.Equal(t, rowsBefore, rowsAfter, "a rejected upload must not store a row")
			assert.Equal(t, filesBefore, filesAfter, "a rejected upload must not store a file")
		})
	}
}

// TestAttachmentUploadChunkedOverRouteLimitRejected pins the no-Content-Length
// case from #4099: without the header there is no fast-reject 413, so the
// MaxBytesReader fails while the multipart form is read (handler 400) and
// nothing is stored.
func TestAttachmentUploadChunkedOverRouteLimitRejected(t *testing.T) {
	env := newAttachmentLimitEnv(t)
	rowsBefore, filesBefore := attachmentState(t, env.db, env.cfg.AttachmentsDir)

	data := bytes.Repeat([]byte("a"), 27<<20)
	body, contentType := attachmentMultipart(t, "file.bin", data)
	rec := env.postUpload(t, body, contentType, false)

	require.Equal(t, http.StatusBadRequest, rec.Code, rec.Body.String())
	rowsAfter, filesAfter := attachmentState(t, env.db, env.cfg.AttachmentsDir)
	assert.Equal(t, rowsBefore, rowsAfter, "a chunked over-limit upload must not store a row")
	assert.Equal(t, filesBefore, filesAfter, "a chunked over-limit upload must not store a file")
}

// TestOtherContactsRouteKeepsDefaultBodyLimit pins that only the attachment
// upload path is exempted from the engine-wide 10 MB cap; another contacts
// route still rejects an 11 MB request with 413.
func TestOtherContactsRouteKeepsDefaultBodyLimit(t *testing.T) {
	env := newAttachmentLimitEnv(t)

	payload := bytes.Repeat([]byte("x"), 11<<20)
	path := "/api/v1/contacts/" + strconv.FormatUint(uint64(env.contact.ID), 10) + "/notes"
	req := httptest.NewRequest(http.MethodPost, path, bytes.NewReader(payload))
	req.ContentLength = int64(len(payload))
	req.Header.Set("Content-Length", strconv.Itoa(len(payload)))
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Authorization", "Bearer "+env.token)
	req.RemoteAddr = uniqueTestClientIP() + ":1234"
	rec := httptest.NewRecorder()
	env.router.ServeHTTP(rec, req)

	require.Equal(t, http.StatusRequestEntityTooLarge, rec.Code, rec.Body.String())
	code, reason := decodeEnvelopeError(t, rec)
	assert.Equal(t, "PAYLOAD_TOO_LARGE", code)
	assert.Equal(t, "common_request_body_too_large", reason)
}
