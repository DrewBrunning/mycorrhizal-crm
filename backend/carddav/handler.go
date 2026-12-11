package carddav

import (
	"context"
	"mycorrhizal/config"
	"mycorrhizal/internal/clock"
	"net/http"
	"path"
	"strings"

	"github.com/emersion/go-webdav"
	"github.com/emersion/go-webdav/carddav"
	"github.com/gin-gonic/gin"
	"gorm.io/gorm"
)

// Handler wraps the go-webdav CardDAV handler for use with Gin
type Handler struct {
	backend  *Backend
	handler  *carddav.Handler
	db       *gorm.DB
	photoDir string
}

// NewHandler creates a new CardDAV handler
func NewHandler(db *gorm.DB, photoDir string) *Handler {
	backend := NewBackend(db, photoDir)
	handler := &carddav.Handler{
		Backend: backend,
		Prefix:  "/carddav",
	}

	return &Handler{
		backend:  backend,
		handler:  handler,
		db:       db,
		photoDir: photoDir,
	}
}

// SetConfig supplies the server config the backend needs to deliver webhooks
// (contact.deleted on a DAV DELETE, issue #2249).
func (h *Handler) SetConfig(cfg config.Config) { h.backend.cfg = cfg }

// GinHandler returns a Gin handler function that wraps the CardDAV handler
func (h *Handler) GinHandler() gin.HandlerFunc {
	return func(c *gin.Context) {
		// Get user info from Gin context (set by BasicAuthMiddleware)
		userID, _ := c.Get("userID")
		username, _ := c.Get("username")

		// Set in request context for the backend. The Accept header is
		// forwarded for vCard version content negotiation — see
		// ContextWithUser's doc comment for why this is the only per-request
		// negotiation signal available (go-webdav's Backend interface
		// doesn't surface the RFC 6352 address-data content-type/version
		// request attributes to GetAddressObject/ListAddressObjects).
		ctx := ContextWithUser(c.Request.Context(), userID.(uint), username.(string), h.db, h.photoDir, c.Request.Header.Get("Accept"))
		ctx = context.WithValue(ctx, clockKey, clock.FromContext(c))
		c.Request = c.Request.WithContext(ctx)

		// Handle principals endpoint specially for proper discovery
		if strings.HasPrefix(c.Request.URL.Path, "/carddav/principals/") {
			h.servePrincipal(c.Writer, c.Request, username.(string))
			return
		}

		// Handle root CardDAV path for discovery
		if c.Request.URL.Path == "/carddav/" || c.Request.URL.Path == "/carddav" {
			h.servePrincipal(c.Writer, c.Request, username.(string))
			return
		}

		// go-webdav omits per-card privileges and always answers a PUT with 201
		// (issue #3438); post-process both for the caller's own address book.
		ownCollection := "/carddav/addressbooks/" + username.(string) + "/contacts/"
		w, req := wrapDAVResponse(c.Writer, c.Request, ownCollection)
		h.handler.ServeHTTP(w, req)
		w.finish(ownCollection)
	}
}

// servePrincipal handles PROPFIND requests for principal discovery
func (h *Handler) servePrincipal(w http.ResponseWriter, r *http.Request, username string) {
	// A principal URL naming anyone else is not a discovery surface for the
	// authenticated user: answer 404 rather than a multistatus that echoes the
	// request path while advertising the caller's own principal (issue #3280).
	if strings.HasPrefix(r.URL.Path, "/carddav/principals/") &&
		path.Clean(r.URL.Path) != "/carddav/principals/"+username {
		http.Error(w, "principal not found", http.StatusNotFound)
		return
	}

	principalPath := "/carddav/principals/" + username + "/"
	homeSetPath := "/carddav/addressbooks/" + username + "/"

	webdav.ServePrincipal(w, r, &webdav.ServePrincipalOptions{
		CurrentUserPrincipalPath: principalPath,
		HomeSets: []webdav.BackendSuppliedHomeSet{
			carddav.NewAddressBookHomeSet(homeSetPath),
		},
		Capabilities: []webdav.Capability{
			carddav.CapabilityAddressBook,
		},
	})
}

// WellKnownRedirect handles the /.well-known/carddav discovery redirect
func WellKnownRedirect(c *gin.Context) {
	// Redirect to the CardDAV root
	c.Redirect(http.StatusMovedPermanently, "/carddav/")
}
