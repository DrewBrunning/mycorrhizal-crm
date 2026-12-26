package routes

import (
	"mycorrhizal/caldav"
	"mycorrhizal/carddav"
	"mycorrhizal/config"
	"mycorrhizal/controllers"
	"mycorrhizal/internal/clock"
	"mycorrhizal/logger"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/gin-gonic/gin"
	"gorm.io/gorm"
)

// clockMiddleware installs the production system clock on the request context
// unless a clock (a test's clock.Fake) is already there (issue #1494).
func clockMiddleware() gin.HandlerFunc {
	return func(c *gin.Context) {
		clock.InstallIfAbsent(c, clock.System{})
		c.Next()
	}
}

func RegisterRoutes(router *gin.Engine, cfg *config.Config, db *gorm.DB, oidcProvider *services.OIDCProvider) {

	// Injectable clock (issue #1494): every handler/middleware reads "now"
	// via clock.FromContext. The production default is the system clock; a
	// test that pre-installs a clock.Fake on the router (router.Use before
	// RegisterRoutes) keeps it, since InstallIfAbsent never overwrites.
	router.Use(clockMiddleware())

	// Health surface (no versioning, standard practice; all unauthenticated,
	// see health_controller.go for the live/ready/deep split — issue #421).
	router.GET("/health", controllers.HealthCheck)
	router.GET("/health/live", controllers.LivenessCheck)
	router.GET("/health/ready", controllers.ReadinessCheck)

	// Digital Asset Links for native Android passkeys (ADR 0034, issue #1293).
	// Fetched by Google, not by a logged-in user: public, root path (outside
	// /api), no auth, no cookies. 404 unless the feature is effective. The
	// embedded deployment has no domain and never registers it.
	if !cfg.IsEmbedded() {
		router.GET("/.well-known/assetlinks.json", controllers.AssetLinksHandler(cfg))
	}

	// Prometheus metrics (issue #389). Opt-in and off by default: the route
	// only exists when METRICS_TOKEN is configured, and then every scrape must
	// carry `Authorization: Bearer <METRICS_TOKEN>`. Not user-scoped and not a
	// REST/JSON operation, so it is deliberately outside the /api/v1 group,
	// the six-persona authorization matrix, and openapi.yaml — same rationale
	// as the CardDAV surface.
	if cfg.MetricsToken != "" && !cfg.IsEmbedded() {
		router.GET("/metrics", controllers.MetricsHandler(cfg, db))
	}

	// MCP server (issue #176, ADR 0032): read-only streamable-HTTP tools over
	// the REST read surface. Same AuthMiddleware as /api/v1 (session or
	// mycorrhizal_ API token), same rate limit. Not a REST/JSON operation, so
	// it is outside /api/v1 and openapi.yaml, like /metrics. Absent in
	// embedded mode (no network access surface, ADR 0028).
	// RFC 8414 Authorization Server Metadata for the RFC 8628 device flow
	// (issue #3440): public, at the app root, and absent with the device
	// endpoints in the embedded deployment. 404 unless FRONTEND_URL is an
	// https origin; nginx proxies this exact path (docker/nginx.conf).
	if !cfg.IsEmbedded() {
		router.GET(controllers.DeviceAuthMetadataPath, controllers.DeviceAuthMetadataHandler(cfg))
	}

	if !cfg.IsEmbedded() {
		mcpGroup := router.Group("/mcp")
		mcpGroup.Use(middleware.APIRateLimitMiddleware())
		mcpGroup.Use(middleware.AuthMiddleware(cfg))
		mcpGroup.Use(middleware.RequireAPIScope(models.TokenScopeMCP))
		mcpGroup.POST("", controllers.MCPHandler())
	}

	// API v1 routes
	v1 := router.Group("/api/v1")
	{
		// ADR 0028 (issue #1258): the embedded deployment registers no
		// authentication, identity, or outbound-integration surface at all —
		// those routes 404 rather than 403, so a client cannot even probe for
		// them. Everything inside this guard is gated by the same condition
		// (cfg.IsEmbedded) that omits its capability token from GET /health.
		if !cfg.IsEmbedded() {
			// OIDC routes (config always public; login/callback only when OIDC is enabled)
			v1.GET("/auth/oidc/config", controllers.OIDCConfigHandler(cfg))
			if cfg.OIDC.Enabled && oidcProvider != nil {
				v1.GET("/auth/oidc/login", middleware.AuthRateLimitMiddleware(), controllers.OIDCLoginHandler(oidcProvider, cfg))
				v1.GET("/auth/oidc/callback", middleware.AuthRateLimitMiddleware(), controllers.OIDCCallbackHandler(oidcProvider, cfg))
				// Issue #965: the Android native flow redeems the callback's
				// single-use, PKCE-bound code here for a session JWT. Public and
				// rate-limited like /login; EnforceMinClientVersion applies because
				// it mints a session (issue #692).
				v1.POST("/auth/oidc/native/exchange", middleware.AuthRateLimitMiddleware(), middleware.EnforceMinClientVersion(cfg), middleware.ValidateJSONMiddleware(&models.OIDCNativeExchangeInput{}), controllers.OIDCNativeExchangeHandler(cfg))
			}

			// Issue #692: every route that mints a session (register, login, the
			// 2FA step, the device-grant exchange) enforces the configured
			// MIN_CLIENT_VERSION floor BEFORE any user authentication work — a
			// client below the floor is refused outright (client_version.go). The
			// floor is empty by default, which makes this middleware inert.
			v1.POST("/register", middleware.AuthRateLimitMiddleware(), middleware.EnforceMinClientVersion(cfg), middleware.ValidateJSONMiddleware(&models.UserRegistrationInput{}), controllers.RegisterUser(cfg))
			v1.POST("/login", middleware.AuthRateLimitMiddleware(), middleware.EnforceMinClientVersion(cfg), func(c *gin.Context) {
				controllers.LoginUser(c, cfg)
			})
			// N8: step 2 of interactive login — exchange a pending 2FA challenge
			// (2fa_pending cookie set by /login) + a TOTP/recovery code for the
			// real session cookie.
			v1.POST("/login/2fa", middleware.AuthRateLimitMiddleware(), middleware.EnforceMinClientVersion(cfg), func(c *gin.Context) {
				controllers.Complete2FALogin(c, cfg)
			})
			// Issue #593: passkey (WebAuthn) alternative to the TOTP step above —
			// same 2fa_pending challenge cookie, same rate limit, same session
			// on success.
			v1.POST("/webauthn/login/begin", middleware.AuthRateLimitMiddleware(), func(c *gin.Context) {
				controllers.WebAuthnLoginBegin(c, cfg)
			})
			v1.POST("/webauthn/login/finish", middleware.AuthRateLimitMiddleware(), middleware.EnforceMinClientVersion(cfg), func(c *gin.Context) {
				controllers.WebAuthnLoginFinish(c, cfg)
			})
			// Passwordless passkey login: a client-side discoverable credential
			// (fingerprint/face/PIN) signs in without a username or password.
			// Public and rate-limited like /login; finish mints the session and
			// enforces the client-version floor.
			v1.POST("/webauthn/login/passwordless/begin", middleware.AuthRateLimitMiddleware(), func(c *gin.Context) {
				controllers.WebAuthnPasswordlessLoginBegin(c, cfg)
			})
			v1.POST("/webauthn/login/passwordless/finish", middleware.AuthRateLimitMiddleware(), middleware.EnforceMinClientVersion(cfg), func(c *gin.Context) {
				controllers.WebAuthnPasswordlessLoginFinish(c, cfg)
			})
			// Issue #722: fully biometric login — a device that holds an
			// unrevoked device grant (and whose owner just passed the local
			// biometric gate) exchanges it for a fresh session JWT. Rate-limited
			// exactly like /login: possession of a grant is as powerful as a
			// password and must be defended the same way.
			v1.POST("/auth/device/session", middleware.AuthRateLimitMiddleware(), middleware.EnforceMinClientVersion(cfg), middleware.ValidateJSONMiddleware(&models.DeviceGrantSessionInput{}), func(c *gin.Context) {
				controllers.ExchangeDeviceGrant(c, cfg)
			})
			// Issue #3440: RFC 8628 device authorization for native clients. A
			// client starts a flow anonymously and polls for its one API token;
			// both are public and rate-limited per IP like /login. The token
			// poll mints a credential, so it enforces the client-version floor.
			// Both bind their own form-encoded (or JSON) parameters and answer
			// RFC 6749 §5.2 errors, so neither uses ValidateJSONMiddleware.
			v1.POST("/device-auth", middleware.AuthRateLimitMiddleware(), func(c *gin.Context) {
				controllers.StartDeviceAuth(c, cfg)
			})
			v1.POST("/device-auth/token", middleware.AuthRateLimitMiddleware(), middleware.EnforceMinClientVersion(cfg), controllers.DeviceAuthToken)
			v1.POST("/password-reset/request", middleware.AuthRateLimitMiddleware(), middleware.ValidateJSONMiddleware(&models.PasswordResetRequestInput{}), func(c *gin.Context) {
				controllers.RequestPasswordReset(c, cfg)
			})
			v1.POST("/password-reset/confirm", middleware.AuthRateLimitMiddleware(), middleware.ValidateJSONMiddleware(&models.PasswordResetConfirmInput{}), func(c *gin.Context) {
				controllers.ConfirmPasswordReset(c, cfg)
			})
		}
		v1.POST("/logout", func(c *gin.Context) {
			controllers.LogoutUser(c, cfg, oidcProvider)
		})
		// Contact map bootstrap (ADR 0031 amendment, issue #694): the MapLibre
		// style URL, readable before a session exists. Public because the
		// value is not secret (clients fetch tiles from it directly); kept to
		// that single field. Registered for the embedded deployment too — the
		// Android map needs it and it touches no network integration.
		v1.GET("/config/map", controllers.MapConfigHandler(cfg))
		// Storage-only embedded server (ADR 0028 amendment, issue #1367): public password-strength check; local mode has no password surface.
		if !cfg.IsEmbedded() {
			v1.POST("/check-password-strength", middleware.AuthRateLimitMiddleware(), controllers.CheckPasswordStrength)
		}

		// Private Atom feed serving (issue #382, ADR 0030 decision 7). The
		// token in the query string is the only credential, so this is on the
		// unauthenticated v1 group — never `protected`. Absent in embedded
		// mode (no network feed surface).
		if !cfg.IsEmbedded() {
			v1.GET("/feeds/atom", middleware.FeedRateLimitMiddleware(), controllers.ServeFeed(cfg))
		}

		// Protected routes (authentication required, general rate limiting)
		protected := v1.Group("/")
		protected.Use(middleware.APIRateLimitMiddleware())
		protected.Use(middleware.AuthMiddleware(cfg))
		protected.Use(middleware.RequireAPIScopeForMethod())
		protected.Use(middleware.RequireInteractiveSessionForCredentials())
		// CON-04 (issue #459, ADR 0010): one idempotency mechanism for the
		// whole authenticated surface. Inert unless a request is a POST
		// carrying an Idempotency-Key header, so every mutation is covered by
		// default and a new keyed POST needs no wiring.
		protected.Use(middleware.IdempotencyMiddleware())
		{
			protected.POST("/users/change-password", middleware.ValidateJSONMiddleware(&models.ChangePasswordInput{}), func(c *gin.Context) {
				controllers.ChangePassword(c, cfg)
			})
			protected.PATCH("/users/language", controllers.UpdateLanguage)
			protected.PATCH("/users/date-format", controllers.UpdateDateFormat)
			protected.PATCH("/users/time-format", controllers.UpdateTimeFormat)
			if !cfg.IsEmbedded() {
				protected.PATCH("/users/dav-password-policy", middleware.ValidateJSONMiddleware(&models.DAVPasswordPolicyInput{}), controllers.UpdateDAVPasswordPolicy)
			}
			protected.GET("/users/enabled-contact-fields", controllers.GetEnabledContactFields)
			protected.PATCH("/users/enabled-contact-fields", middleware.ValidateJSONMiddleware(&models.EnabledContactFieldsInput{}), controllers.UpdateEnabledContactFields)
			// Issue #1997: account default for hide-empty display mode.
			protected.GET("/users/favorite-countries", controllers.GetFavoriteCountries)
			protected.PATCH("/users/favorite-countries", middleware.ValidateJSONMiddleware(&models.FavoriteCountriesInput{}), controllers.UpdateFavoriteCountries)
			protected.PATCH("/users/hide-empty-fields", middleware.ValidateJSONMiddleware(&models.HideEmptyFieldsInput{}), controllers.UpdateHideEmptyFields)
			protected.GET("/users/me", controllers.GetCurrentUser)
			// Issue #972: self-service erasure. The admin-only DELETE
			// /admin/users/:id refuses self-deletion, which left the common
			// single-user (necessarily sole-admin) deployment with no
			// in-product way to delete their own account, contradicting
			// docs/privacy.md. See DeleteOwnAccount for the re-proof and
			// sole-admin promote-then-delete guard.
			protected.DELETE("/account", func(c *gin.Context) {
				controllers.DeleteOwnAccount(c, cfg)
			})
			// Issue #4028: an account with no password re-authenticates at the
			// provider before DELETE /account. The callback is the sign-in one.
			if cfg.OIDC.Enabled && oidcProvider != nil {
				protected.POST("/account/reauth/oidc", middleware.AuthRateLimitMiddleware(), middleware.ValidateJSONMiddleware(&models.OIDCReauthStartInput{}), controllers.OIDCReauthStartHandler(oidcProvider, cfg))
			}
			// T90: mark a contact as "Me". Single-purpose, follows the shape of
			// the other /users mutation routes above.
			protected.PATCH("/users/me/self-contact", middleware.ValidateJSONMiddleware(&models.SelfContactInput{}), controllers.UpdateSelfContact)
			// Upcoming-birthdays filter by circle (issue #3441). A user with no
			// saved filter is "all", exactly the behaviour before it existed.
			protected.GET("/users/me/birthday-filter", controllers.GetBirthdayFilter)
			protected.PUT("/users/me/birthday-filter", middleware.ValidateJSONMiddleware(&models.BirthdayFilterInput{}), controllers.PutBirthdayFilter)
			if !cfg.IsEmbedded() {
				// CardDAV sync scope by circle (issue #1993, ADR 0041). A user
				// with no saved scope is "all", exactly today's behaviour.
				protected.GET("/users/me/carddav-sync-scope", controllers.GetCardDAVSyncScope)
				protected.PUT("/users/me/carddav-sync-scope", middleware.ValidateJSONMiddleware(&models.CardDAVSyncScopeInput{}), controllers.PutCardDAVSyncScope)
				protected.POST("/users/me/carddav-sync-scope/preview", middleware.ValidateJSONMiddleware(&models.CardDAVSyncScopeInput{}), controllers.PreviewCardDAVSyncScope)
			}
			// N8 2FA management (issue #158). Status is read-only; setup
			// mints a pending secret, confirm flips it on + mints recovery
			// codes, disable/regenerate gate on a live TOTP code.
			if !cfg.IsEmbedded() {
				protected.GET("/users/2fa/status", controllers.GetTwoFactorStatus)
				protected.POST("/users/2fa/setup", controllers.SetupTwoFactor)
				protected.POST("/users/2fa/confirm", controllers.ConfirmTwoFactor)
				protected.POST("/users/2fa/disable", controllers.DisableTwoFactor)
				protected.POST("/users/2fa/recovery-codes/regenerate", controllers.RegenerateRecoveryCodes)
				// Issue #593: passkey enrollment + management.
				protected.POST("/webauthn/register/begin", controllers.WebAuthnRegisterBegin)
				protected.POST("/webauthn/register/finish", controllers.WebAuthnRegisterFinish)
				protected.POST("/webauthn/assert/begin", controllers.WebAuthnProofBegin)
				protected.GET("/webauthn/credentials", controllers.ListWebAuthnCredentials)
				protected.PATCH("/webauthn/credentials/:id", controllers.RenameWebAuthnCredential)
				protected.DELETE("/webauthn/credentials/:id", controllers.DeleteWebAuthnCredential)
			}
			// P1 contact sharing recipient picker — the only non-admin way to discover
			// other users on the instance; deliberately thinner than
			// admin-only ListUsers (id+username only).
			// Storage-only embedded server (ADR 0028 amendment, issue #1367): cross-user directory has no purpose single-user.
			if !cfg.IsEmbedded() {
				protected.GET("/users/directory", controllers.ListUserDirectory)
			}

			// M3 dashboard composite: birthdays + random
			// contacts + upcoming reminders + overdue cadences in one call.
			protected.GET("/dashboard", controllers.GetDashboard)

			// Contact routes
			protected.GET("/contacts", controllers.GetContacts)
			// Literal path, registered before /contacts/:id (issue #3255).
			protected.GET("/contacts/counts", controllers.GetContactCounts)
			protected.GET("/contacts/circles", controllers.GetCircles)
			protected.GET("/contacts/random", controllers.GetContactsRandom)
			protected.GET("/contacts/birthdays", controllers.GetUpcomingBirthdays)
			protected.POST("/contacts/merge/preview", middleware.ValidateJSONMiddleware(&models.ContactMergeRequest{}), controllers.PreviewContactMerge)
			protected.POST("/contacts/merge", middleware.ValidateJSONMiddleware(&models.ContactMergeRequest{}), controllers.CommitContactMerge)
			protected.POST("/contacts", middleware.ValidateJSONMiddleware(&models.ContactRecordInput{}), controllers.CreateContact)
			// N5 bulk operations — registered before /contacts/:id so the
			// literal path is never captured as a contact ID.
			protected.POST("/contacts/bulk", middleware.ValidateJSONMiddleware(&models.BulkContactOperationInput{}), controllers.BulkContactOperation)
			// T93 duplicate scan — registered
			// before /contacts/:id like the other literal paths above, so
			// "duplicates" is never captured as a contact ID.
			protected.GET("/contacts/duplicates", controllers.GetDuplicatePairs)
			protected.POST("/contacts/duplicates/dismiss", middleware.ValidateJSONMiddleware(&models.DuplicateDismissalInput{}), controllers.DismissDuplicatePair)
			// Contact-address suggestions — registered before /contacts/:id so
			// the literal /address-suggestions path is never captured as a
			// contact ID.
			protected.POST("/contacts/address-suggestions", controllers.SuggestContactAddresses)
			protected.POST("/contacts/address-suggestions/apply", middleware.ValidateJSONMiddleware(&models.ApplyContactAddressSuggestionInput{}), controllers.ApplyContactAddressSuggestion)
			// Contact map (issue #1427): literal path, registered before /contacts/:id.
			protected.GET("/contacts/map", controllers.GetContactMap)
			protected.GET("/contacts/:id", controllers.GetContact)
			// N2 prep view: read-only aggregation of everything the user
			// wants to remember before seeing this contact. Registered after
			// GET /contacts/:id so the literal /briefing path is never
			// captured as a contact ID.
			protected.GET("/contacts/:id/briefing", controllers.GetContactBriefing)
			// Issue #3154: one contact as a Markdown document. Literal suffix on the
			// :id route, so it cannot collide with the literal paths above.
			protected.GET("/contacts/:id/export.md", controllers.ExportContactMarkdown)
			// M4 contact-detail composite (M4): everything the contact
			// detail screen renders, in one call. Same ordering note as
			// /briefing above — registered after GET /contacts/:id so the
			// literal /detail path is never captured as a contact ID.
			protected.GET("/contacts/:id/detail", controllers.GetContactDetail)
			// T66 contact timeline: paginated, type- and recency-filtered view
			// of the merged timeline across all six event types. Registered
			// after /contacts/:id so the literal /timeline path is never
			// captured as a contact ID (same ordering note as /briefing and
			// /detail).
			protected.GET("/contacts/:id/timeline", controllers.GetContactTimeline)
			// Relationship health score (issue #383): the explainable facet
			// breakdown behind the contact-detail-page badge. Same ordering
			// note as /briefing/detail/timeline above.
			protected.GET("/contacts/:id/score", controllers.GetContactScore)
			// Infer-and-suggest (issue #354 follow-up, ADR 0023): inferred,
			// not-yet-resolved life-event candidates for a contact. Read-only;
			// resolving one is the POST /life-event-suggestions/resolve route.
			protected.GET("/contacts/:id/life-event-suggestions", controllers.GetLifeEventSuggestions)
			protected.PUT("/contacts/:id", middleware.ValidateJSONMiddleware(&models.ContactRecordInput{}), controllers.UpdateContact)
			// ADR 0031 (issue #694): the one explicit per-address geocode
			// lookup — the only path that ever sends address text to the
			// geocoder. An outbound integration, so absent in the embedded
			// deployment like Immich/Paperless/etc.
			if !cfg.IsEmbedded() {
				geocoder, err := services.NewGeocoder(cfg)
				if err != nil {
					// Config validation already rejects a provider with a missing
					// key at boot; this is a belt for a hand-built Config.
					logger.Error().Err(err).Msg("geocoder misconfigured; geocoding disabled")
					geocoder = &services.Geocoder{}
				}
				// Draft (stateless) lookup first: the static `geocode` segment
				// must not be captured as an :addressId.
				protected.POST("/contacts/:id/addresses/geocode", middleware.ValidateJSONMiddleware(&models.GeocodeDraftInput{}), controllers.GeocodeContactAddressDraft(geocoder))
				protected.POST("/contacts/:id/addresses/:addressId/geocode", controllers.GeocodeContactAddress(geocoder))
			}
			protected.DELETE("/contacts/:id", controllers.DeleteContact)
			// Contact gallery images (ADR 0040 slice c, issue #2004).
			protected.POST("/contacts/:id/images", middleware.BodySizeLimitMiddleware(controllers.ContactImageUploadBodyLimit(cfg)), controllers.UploadContactImage)
			protected.GET("/contacts/:id/images", controllers.ListContactImages)
			protected.GET("/contacts/:id/images/:image_id/file", func(c *gin.Context) { controllers.DownloadContactImage(c, false) })
			protected.GET("/contacts/:id/images/:image_id/thumbnail", func(c *gin.Context) { controllers.DownloadContactImage(c, true) })
			protected.PATCH("/contacts/:id/images/:image_id", controllers.PatchContactImage)
			protected.DELETE("/contacts/:id/images/:image_id", controllers.DeleteContactImage)
			protected.POST("/contacts/:id/images/adopt", controllers.AdoptContactImage)
			protected.PUT("/contacts/:id/main-image", controllers.PutContactMainImage)
			protected.DELETE("/contacts/:id/main-image", controllers.DeleteContactMainImage)
			protected.GET("/contacts/:id/photos", controllers.GetContactPhotos)
			// Saved contact-list views (issue #3835): named filter+sort lenses
			// stored per user and listed above the contact list.
			protected.GET("/contact-views", controllers.ListSavedContactViews)
			protected.POST("/contact-views", middleware.ValidateJSONMiddleware(&models.SavedContactViewInput{}), controllers.CreateSavedContactView)
			protected.PATCH("/contact-views/:id", middleware.ValidateJSONMiddleware(&models.SavedContactViewRenameInput{}), controllers.RenameSavedContactView)
			protected.DELETE("/contact-views/:id", controllers.DeleteSavedContactView)
			// Contact trash (issue #2002, ADR 0037).
			protected.GET("/trash/contacts", controllers.ListTrashedContacts)
			protected.DELETE("/trash/contacts", controllers.EmptyTrash)
			protected.POST("/trash/contacts/:id/restore", controllers.RestoreTrashedContact)
			protected.DELETE("/trash/contacts/:id", controllers.PurgeTrashedContact)
			// Entity trash listing (issue #2446); restore is POST /entities/:id/restore.
			protected.GET("/trash/entities", controllers.ListTrashedEntities)
			protected.POST("/contacts/:id/archive", controllers.ArchiveContact)
			protected.POST("/contacts/:id/unarchive", controllers.UnarchiveContact)
			// Issue #173: favorite toggle, same shape as archive/unarchive —
			// a CRM-local flag toggled by its own endpoint, not through the
			// nested Card/CRM payload.
			protected.POST("/contacts/:id/favorite", controllers.FavoriteContact)
			protected.POST("/contacts/:id/unfavorite", controllers.UnfavoriteContact)
			// Issue #1796: per-contact target closeness (ADR 0023 amendment).
			protected.PUT("/contacts/:id/target-closeness", middleware.ValidateJSONMiddleware(&models.ContactTargetClosenessInput{}), controllers.SetContactTargetCloseness)
			protected.DELETE("/contacts/:id/target-closeness", controllers.ClearContactTargetCloseness)

			// Contact import routes (CSV). The upload route carries its own
			// BodySizeLimitMiddleware(services.MaxCSVSize) — DefaultBodySizeLimitMiddleware
			// (main.go, engine-wide) exempts this exact path (see
			// middleware.largeBodyRoutePaths) precisely so this one can apply
			// instead. Issue #416: without this, the 10MB global default
			// silently won regardless of MaxCSVSize, and no CSV import could
			// ever exceed 10MB despite the handler's own 20MB check.
			protected.POST("/contacts/import/upload", middleware.BodySizeLimitMiddleware(services.MaxCSVSize), controllers.UploadCSVForImport)
			protected.POST("/contacts/import/preview", middleware.ValidateJSONMiddleware(&models.ImportPreviewRequest{}), controllers.PreviewImport)
			protected.POST("/contacts/import/confirm", middleware.ValidateJSONMiddleware(&models.ImportConfirmRequest{}), controllers.ConfirmImport)
			// Discard an unconfirmed CSV/VCF/JSContact/records session (issue #2664).
			protected.POST("/contacts/import/cancel", middleware.ValidateJSONMiddleware(&models.ImportCancelRequest{}), controllers.CancelImportSession)

			// Contact import routes (VCF). Same body-size-limit override as
			// the CSV route above, sized to services.MaxVCFSize instead.
			protected.POST("/contacts/import/vcf/upload", middleware.BodySizeLimitMiddleware(services.MaxVCFSize), func(c *gin.Context) {
				controllers.UploadVCFForImport(c, cfg)
			})
			protected.POST("/contacts/import/vcf/confirm", middleware.ValidateJSONMiddleware(&models.ImportConfirmRequest{}), func(c *gin.Context) {
				controllers.ConfirmVCFImport(c, cfg)
			})

			// Contact import routes (JSContact JSON) —  extension.
			// Confirmation deliberately reuses /contacts/import/vcf/confirm
			// (see UploadJSContactForImport's doc comment): the session it
			// creates is format-agnostic once parsed into []VCFContactData.
			// Same body-size-limit override as VCF (UploadJSContactForImport
			// checks against the same services.MaxVCFSize constant).
			protected.POST("/contacts/import/jscontact/upload", middleware.BodySizeLimitMiddleware(services.MaxVCFSize), controllers.UploadJSContactForImport)

			// Contact import routes (records) — T96's Android device-contacts
			// path: a batch of neutral Card/CRM records run through the same
			// preview pipeline (duplicate detection + merge diff + within-batch),
			// confirmed via the shared /contacts/import/vcf/confirm endpoint.
			protected.POST("/contacts/import/records", middleware.ValidateJSONMiddleware(&models.ImportRecordsRequest{}), controllers.UploadImportRecords)

			// Import run history (issue #651) — one immutable row per confirmed
			// import (any format), newest first, user-scoped. Backs the history
			// table on the Data settings page.
			protected.GET("/contacts/import/history", controllers.GetImportHistory)
			protected.GET("/contacts/import/history/:id", controllers.GetImportRun)

			// Monica import assistant (issue #549) — connect to a live Monica
			// instance, pull a snapshot in the background with progress, review
			// (with the loss report) then confirm through the shared
			// source-import engine. The API token lives only in the in-memory
			// session; SSRF egress is guarded per MONICA_BLOCK_PRIVATE_URLS.
			// Storage-only embedded server (ADR 0028 amendment, issue #1367): the Monica import connects out to a live Monica instance.
			if !cfg.IsEmbedded() {
				protected.POST("/contacts/import/monica/connect", middleware.ValidateJSONMiddleware(&models.MonicaConnectRequest{}), func(c *gin.Context) {
					controllers.ConnectMonicaImport(c, cfg)
				})
				protected.POST("/contacts/import/monica/fetch", middleware.ValidateJSONMiddleware(&models.MonicaFetchRequest{}), controllers.StartMonicaFetch)
				protected.GET("/contacts/import/monica/status", controllers.GetMonicaImportStatus)
				protected.GET("/contacts/import/monica/preview", controllers.GetMonicaImportPreview)
				protected.POST("/contacts/import/monica/confirm", middleware.ValidateJSONMiddleware(&models.MonicaConfirmRequest{}), func(c *gin.Context) {
					controllers.ConfirmMonicaImport(c, cfg)
				})
				protected.POST("/contacts/import/monica/cancel", controllers.CancelMonicaImport)
			}

			// Meerkat import assistant (issue #550) — upload a Meerkat CRM
			// SQLite file, pick a source user, review (with the loss report)
			// then confirm through the shared source-import engine. The
			// uploaded file is held only as a 0600 temp file for the session's
			// lifetime. The upload route carries its own body-size limit
			// (MaxMeerkatDBSize), same override pattern as the CSV/VCF uploads.
			protected.POST("/contacts/import/meerkat/upload", middleware.BodySizeLimitMiddleware(services.MaxMeerkatDBSize), controllers.UploadMeerkatDatabase)
			// Storage-only embedded server (ADR 0028 amendment, issue #1367): the Meerkat live-fetch reaches a remote Meerkat server (upload-based import stays).
			if !cfg.IsEmbedded() {
				// Live-API connect (issue #2013): URL + token or username/password,
				// version detection, then the shared fetch/preview/confirm flow.
				protected.POST("/contacts/import/meerkat/connect", middleware.ValidateJSONMiddleware(&models.MeerkatConnectRequest{}), func(c *gin.Context) {
					controllers.ConnectMeerkatImport(c, cfg)
				})
				protected.POST("/contacts/import/meerkat/fetch", middleware.ValidateJSONMiddleware(&models.MeerkatFetchRequest{}), controllers.StartMeerkatFetch)
			}
			protected.GET("/contacts/import/meerkat/status", controllers.GetMeerkatImportStatus)
			protected.GET("/contacts/import/meerkat/preview", controllers.GetMeerkatImportPreview)
			protected.POST("/contacts/import/meerkat/confirm", middleware.ValidateJSONMiddleware(&models.SourceImportConfirmRequest{}), controllers.ConfirmMeerkatImport)
			protected.POST("/contacts/import/meerkat/cancel", controllers.CancelMeerkatImport)

			// Mycorrhizal account-bundle import source (issue #1260, ADR 0028
			// Decision 3) — upload a bundle produced by GET /export/account,
			// review (with the loss report) then confirm through the shared
			// source-import engine. The upload route carries its own body-size
			// limit (MaxMycorrhizalBundleSize).
			protected.POST("/import/mycorrhizal/upload", middleware.BodySizeLimitMiddleware(services.MycorrhizalUploadBodyLimit), controllers.UploadMycorrhizalBundle)
			protected.POST("/import/mycorrhizal/fetch", middleware.ValidateJSONMiddleware(&models.MycorrhizalFetchRequest{}), controllers.StartMycorrhizalFetch)
			protected.GET("/import/mycorrhizal/status", controllers.GetMycorrhizalImportStatus)
			protected.GET("/import/mycorrhizal/preview", controllers.GetMycorrhizalImportPreview)
			protected.POST("/import/mycorrhizal/confirm", middleware.ValidateJSONMiddleware(&models.SourceImportConfirmRequest{}), controllers.ConfirmMycorrhizalImport)
			protected.POST("/import/mycorrhizal/cancel", controllers.CancelMycorrhizalImport)

			// Entity restore from a CSV backup (issue #2300, ADR 0043 decision 7):
			// one-shot, synchronous, dedicated to the ENTITIES / ENTITY LINKS /
			// ENTITY FIELDS sections. Own body-size limit (services.MaxCSVSize),
			// listed in middleware.largeBodyRoutePaths.
			protected.POST("/import/entities/csv", middleware.BodySizeLimitMiddleware(services.MaxCSVSize), controllers.RestoreEntitiesCSV)

			// P1 contact sharing — embedded mode has a single user, so there
			// is no one to share with; the whole surface is absent (ADR 0028).
			if !cfg.IsEmbedded() {
				// one-time filtered copy between two users on the same
				// instance. Accept is preview-only (parses the stored payload
				// through the same import pipeline above); Confirm delegates to
				// ConfirmVCF (the exact method /contacts/import/vcf/confirm
				// uses) and only then flips the share to accepted.
				protected.POST("/contact-shares", middleware.ValidateJSONMiddleware(&models.ContactShareInput{}), controllers.CreateContactShare)
				protected.GET("/contact-shares/incoming", controllers.ListIncomingContactShares)
				protected.GET("/contact-shares/outgoing", controllers.ListOutgoingContactShares)
				protected.POST("/contact-shares/:id/accept", controllers.AcceptContactShare)
				protected.POST("/contact-shares/:id/confirm", middleware.ValidateJSONMiddleware(&models.ImportConfirmRequest{}), func(c *gin.Context) {
					controllers.ConfirmContactShare(c, cfg)
				})
				protected.POST("/contact-shares/:id/decline", controllers.DeclineContactShare)

				// Standing shares (ADR 0042, issue #2290): read-only live grants
				// between two users. Session or api:read/api:write only; never
				// CardDAV/CalDAV, MCP, feeds or webhooks. NoStoreMiddleware keeps
				// every response out of caches so a revoked read is never replayed.
				shareGrants := protected.Group("/share-grants", controllers.NoStoreMiddleware())
				shareGrants.POST("", middleware.ValidateJSONMiddleware(&models.ShareGrantInput{}), controllers.CreateShareGrant)
				shareGrants.GET("/outgoing", controllers.ListOutgoingShareGrants)
				shareGrants.GET("/incoming", controllers.ListIncomingShareGrants)
				shareGrants.GET("/notifications", controllers.ListShareGrantNotifications)
				shareGrants.POST("/notifications/read", controllers.MarkShareGrantNotificationsRead)
				shareGrants.GET("/blocks", controllers.ListShareBlocks)
				shareGrants.POST("/blocks", middleware.ValidateJSONMiddleware(&models.ShareBlockInput{}), controllers.CreateShareBlock)
				shareGrants.DELETE("/blocks/:user_id", controllers.DeleteShareBlock)
				shareGrants.DELETE("/:id", controllers.DeleteShareGrant)
				shareGrants.PATCH("/:id", middleware.ValidateJSONMiddleware(&models.ShareGrantPatchInput{}), controllers.UpdateShareGrant)
				shareGrants.POST("/:id/accept", controllers.AcceptShareGrant)
				shareGrants.POST("/:id/decline", controllers.DeclineShareGrant)
				shareGrants.POST("/:id/leave", controllers.LeaveShareGrant)
				shareGrants.POST("/:id/revoke", controllers.RevokeShareGrant)
				shareGrants.POST("/:id/reconfirm", controllers.ReconfirmShareGrant)
				shareGrants.GET("/:id/content", controllers.GetShareGrantContent)
			}

			// RelationshipEdge routes (graph-model relationship API; replaces the
			// legacy /contacts/:id/relationships stack, removed)
			protected.POST("/relationship-edges", middleware.ValidateJSONMiddleware(&models.RelationshipEdgeInput{}), controllers.CreateRelationshipEdge)
			protected.GET("/relationship-edges", controllers.ListRelationshipEdges)
			// T104 graph-inference trigger — registered before /relationship-edges/:id
			// so the literal /suggest path is never captured as an edge ID.
			protected.POST("/relationship-edges/suggest", controllers.SuggestRelationshipEdges)
			protected.GET("/relationship-edges/:id", controllers.GetRelationshipEdge)
			protected.PUT("/relationship-edges/:id", middleware.ValidateJSONMiddleware(&models.RelationshipEdgeInput{}), controllers.UpdateRelationshipEdge)
			protected.DELETE("/relationship-edges/:id", controllers.DeleteRelationshipEdge)
			protected.PATCH("/relationship-edges/:id/accept", controllers.AcceptRelationshipEdge)

			// Attachment routes (N7 — N7). Registered before /contacts/:id reads
			// where needed; download/delete are addressed by attachment ID.
			// The upload route carries its own body limit (25 MB file cap + 1 MB
			// multipart overhead); DefaultBodySizeLimitMiddleware exempts this
			// path via middleware.isLargeBodyRoute (issue #4099).
			protected.POST("/contacts/:id/attachments", middleware.BodySizeLimitMiddleware(controllers.AttachmentUploadBodyLimit()), func(c *gin.Context) {
				controllers.UploadAttachment(c, cfg)
			})
			protected.GET("/contacts/:id/attachments", controllers.ListContactAttachments)
			protected.GET("/attachments/:id/download", func(c *gin.Context) {
				controllers.DownloadAttachment(c, cfg)
			})
			protected.DELETE("/attachments/:id", func(c *gin.Context) {
				controllers.DeleteAttachment(c, cfg)
			})

			// Profile picture routes
			protected.POST("/contacts/:id/profile_picture", func(c *gin.Context) {
				controllers.AddPhotoToContact(c, cfg)
			})
			protected.GET("/contacts/:id/profile_picture", func(c *gin.Context) {
				controllers.GetProfilePicture(c, cfg)
			})

			// Image proxy route (for fetching images from external URLs)
			// Storage-only embedded server (ADR 0028 amendment, issue #1367): the image proxy fetches remote URLs.
			if !cfg.IsEmbedded() {
				protected.GET("/proxy/image", controllers.ProxyImage)
			}

			// Note routes
			protected.GET("/contacts/:id/notes", controllers.GetNotesForContact)
			protected.POST("/contacts/:id/notes", middleware.ValidateJSONMiddleware(&models.NoteInput{}), controllers.CreateNote)
			protected.GET("/notes/:id", controllers.GetNote)
			protected.GET("/notes", controllers.GetUnassignedNotes)
			protected.POST("/notes", middleware.ValidateJSONMiddleware(&models.NoteInput{}), controllers.CreateUnassignedNote)
			protected.PUT("/notes/:id", middleware.ValidateJSONMiddleware(&models.NoteInput{}), controllers.UpdateNote)
			protected.DELETE("/notes/:id", controllers.DeleteNote)
			// Note images (ADR 0040 slice b, issue #2004). Same owner-first
			// ownership checks and per-route body cap as activity images.
			protected.POST("/notes/:id/images", middleware.BodySizeLimitMiddleware(controllers.NoteImageUploadBodyLimit(cfg)), controllers.UploadNoteImage)
			protected.GET("/notes/:id/images", controllers.ListNoteImages)
			protected.GET("/notes/:id/images/:image_id/file", func(c *gin.Context) { controllers.DownloadNoteImage(c, false) })
			protected.GET("/notes/:id/images/:image_id/thumbnail", func(c *gin.Context) { controllers.DownloadNoteImage(c, true) })
			protected.PATCH("/notes/:id/images/:image_id", controllers.PatchNoteImage)
			protected.DELETE("/notes/:id/images/:image_id", controllers.DeleteNoteImage)

			// Activity routes
			protected.GET("/contacts/:id/activities", controllers.GetActivitiesForContact)
			protected.POST("/contacts/:id/activities", middleware.ValidateJSONMiddleware(&models.ContactActivitiesInput{}), controllers.AddContactToActivities)
			protected.POST("/activities", middleware.ValidateJSONMiddleware(&models.ActivityInput{}), controllers.CreateActivity)
			protected.GET("/activities", controllers.GetActivities)
			protected.GET("/activities/:id", controllers.GetActivity)
			protected.PUT("/activities/:id", middleware.ValidateJSONMiddleware(&models.ActivityInput{}), controllers.UpdateActivity)
			protected.DELETE("/activities/:id", controllers.DeleteActivity)
			// Activity images (ADR 0040 slice a, issue #1994). Upload carries its
			// own body cap; the other routes are JSON/metadata sized. Every route
			// resolves the activity by user_id first, then the image by owner.
			protected.POST("/activities/:id/images", middleware.BodySizeLimitMiddleware(controllers.ImageUploadBodyLimit(cfg)), controllers.UploadActivityImage)
			protected.GET("/activities/:id/images", controllers.ListActivityImages)
			protected.GET("/activities/:id/images/:image_id/file", func(c *gin.Context) { controllers.DownloadActivityImage(c, false) })
			protected.GET("/activities/:id/images/:image_id/thumbnail", func(c *gin.Context) { controllers.DownloadActivityImage(c, true) })
			protected.PATCH("/activities/:id/images/:image_id", controllers.PatchActivityImage)
			protected.DELETE("/activities/:id/images/:image_id", controllers.DeleteActivityImage)

			// Circle routes
			protected.POST("/circles", middleware.ValidateJSONMiddleware(&models.CircleInput{}), controllers.CreateCircle)
			protected.GET("/circles", controllers.ListCircles)
			protected.GET("/circles/:id", controllers.GetCircle)
			protected.PUT("/circles/:id", middleware.ValidateJSONMiddleware(&models.CircleInput{}), controllers.UpdateCircle)
			protected.DELETE("/circles/:id", controllers.DeleteCircle)
			protected.GET("/circles/:id/timeline", controllers.GetCircleTimeline)
			protected.POST("/circles/:id/members", middleware.ValidateJSONMiddleware(&models.CircleMemberInput{}), controllers.AddCircleMember)
			protected.DELETE("/circles/:id/members/:vcard_uid", controllers.RemoveCircleMember)

			// LinkFieldType routes (T34 — T34)
			protected.POST("/link-field-types", middleware.ValidateJSONMiddleware(&models.LinkFieldTypeInput{}), controllers.CreateLinkFieldType)
			protected.GET("/link-field-types", controllers.ListLinkFieldTypes)
			protected.GET("/link-field-types/:id", controllers.GetLinkFieldType)
			protected.PUT("/link-field-types/reorder", middleware.ValidateJSONMiddleware(&models.LinkFieldTypeReorderInput{}), controllers.ReorderLinkFieldTypes)
			protected.PUT("/link-field-types/:id", middleware.ValidateJSONMiddleware(&models.LinkFieldTypeInput{}), controllers.UpdateLinkFieldType)
			protected.DELETE("/link-field-types/:id", controllers.DeleteLinkFieldType)

			// Household routes (T1 — T1)
			protected.POST("/households", middleware.ValidateJSONMiddleware(&models.HouseholdInput{}), controllers.CreateHousehold)
			protected.GET("/households", controllers.ListHouseholds)
			protected.GET("/households/:id", controllers.GetHousehold)
			protected.PUT("/households/:id", middleware.ValidateJSONMiddleware(&models.HouseholdInput{}), controllers.UpdateHousehold)
			protected.DELETE("/households/:id", controllers.DeleteHousehold)
			protected.POST("/households/:id/members", middleware.ValidateJSONMiddleware(&models.HouseholdMemberInput{}), controllers.AddHouseholdMember)
			protected.DELETE("/households/:id/members/:vcard_uid", controllers.RemoveHouseholdMember)
			protected.PATCH("/households/:id/members/:vcard_uid", controllers.UpdateHouseholdMember)
			protected.POST("/households/:id/suggest-relationships", controllers.SuggestHouseholdRelationships)
			protected.POST("/households/:id/apply-address", middleware.ValidateJSONMiddleware(&models.ApplyHouseholdAddressInput{}), controllers.ApplyHouseholdAddress)

			// T40 address-based household suggestions (T40). The
			// literal /suggestions paths are registered before any /:id
			// capture would matter (there is no GET /households/:id/... below
			// that could collide), and accept/dismiss re-validate the group
			// server-side from its member VCardUIDs.
			protected.POST("/households/suggest-addresses", controllers.SuggestAddressHouseholds)
			protected.POST("/households/suggestions/accept", middleware.ValidateJSONMiddleware(&models.AcceptHouseholdSuggestionInput{}), controllers.AcceptAddressHouseholdSuggestion)
			protected.POST("/households/suggestions/dismiss", middleware.ValidateJSONMiddleware(&models.DismissHouseholdSuggestionInput{}), controllers.DismissAddressHouseholdSuggestion)

			// Tag routes
			protected.POST("/tags", middleware.ValidateJSONMiddleware(&models.TagInput{}), controllers.CreateTag)
			protected.GET("/tags", controllers.ListTags)
			protected.GET("/tags/:id", controllers.GetTag)
			protected.PUT("/tags/:id", middleware.ValidateJSONMiddleware(&models.TagInput{}), controllers.UpdateTag)
			protected.DELETE("/tags/:id", controllers.DeleteTag)
			protected.POST("/tags/:id/contacts", middleware.ValidateJSONMiddleware(&models.ContactTagInput{}), controllers.AddContactTag)
			protected.DELETE("/tags/:id/contacts/:vcard_uid", controllers.RemoveContactTag)

			// Custom field definition routes (T6 — T6). FieldValue routes are nested under
			// the contact (GET/PUT /contacts/:id/field-values) per the
			// endpoint-shape decision documented in
			// field_definition_controller.go.
			protected.POST("/field-definitions", middleware.ValidateJSONMiddleware(&models.FieldDefinitionInput{}), controllers.CreateFieldDefinition)
			protected.GET("/field-definitions", controllers.ListFieldDefinitions)
			protected.GET("/field-definitions/:id", controllers.GetFieldDefinition)
			protected.PUT("/field-definitions/reorder", middleware.ValidateJSONMiddleware(&models.FieldDefinitionReorderInput{}), controllers.ReorderFieldDefinitions)
			protected.PUT("/field-definitions/:id", middleware.ValidateJSONMiddleware(&models.FieldDefinitionInput{}), controllers.UpdateFieldDefinition)
			protected.POST("/field-definitions/:id/migrate/preview", middleware.ValidateJSONMiddleware(&models.FieldDefinitionMigrationInput{}), controllers.PreviewFieldDefinitionMigration)
			protected.POST("/field-definitions/:id/migrate", middleware.ValidateJSONMiddleware(&models.FieldDefinitionMigrationInput{}), controllers.MigrateFieldDefinitionValues)
			protected.POST("/field-definitions/:id/restore", controllers.RestoreFieldDefinition)
			protected.DELETE("/field-definitions/:id/purge", controllers.PurgeFieldDefinition)
			protected.DELETE("/field-definitions/:id", controllers.DeleteFieldDefinition)
			// Per-contact field visibility overrides (issue #1997): cosmetic
			// display state outside the neutral Card; never bumps the contact
			// revision (no If-Match, like field-values).
			protected.GET("/contacts/:id/field-visibility", controllers.GetContactFieldVisibility)
			protected.PUT("/contacts/:id/field-visibility", middleware.ValidateJSONMiddleware(&models.ContactFieldVisibilityInput{}), controllers.PutContactFieldVisibility)
			protected.DELETE("/contacts/:id/field-visibility", controllers.ResetContactFieldVisibility)
			protected.GET("/contacts/:id/field-values", controllers.ListContactFieldValues)
			protected.PUT("/contacts/:id/field-values", middleware.ValidateJSONMiddleware(&models.ContactFieldValuesInput{}), controllers.ReplaceContactFieldValues)

			// LifeEvent routes
			// Reusable entities (issue #2296, ADR 0043 decision 10).
			protected.POST("/entities", middleware.ValidateJSONMiddleware(&models.EntityInput{}), controllers.CreateEntity)
			protected.GET("/entities", controllers.ListEntities)
			protected.GET("/entities/:id", controllers.GetEntity)
			protected.PUT("/entities/:id", middleware.ValidateJSONMiddleware(&models.EntityInput{}), controllers.UpdateEntity)
			protected.DELETE("/entities/:id", controllers.DeleteEntity)
			protected.POST("/entities/:id/restore", controllers.RestoreEntity)
			// Entity merge, dedupe suggestions and the create-from-contacts helper
			// (issue #2299, ADR 0043 decisions 8, 9 and 10). All user-triggered.
			protected.POST("/entities/:id/merge", middleware.ValidateJSONMiddleware(&models.EntityMergeInput{}), controllers.MergeEntity)
			protected.GET("/entities/suggestions", controllers.ListEntitySuggestions)
			protected.POST("/entities/suggestions/dismiss", middleware.ValidateJSONMiddleware(&models.EntityDismissInput{}), controllers.DismissEntitySuggestion)
			protected.POST("/entities/from-contacts", middleware.ValidateJSONMiddleware(&models.EntityFromContactsInput{}), controllers.CreateEntitiesFromContacts)
			protected.GET("/entities/:id/contacts", controllers.ListEntityContacts)
			protected.GET("/entities/:id/field-values", controllers.ListEntityFieldValues)
			protected.PUT("/entities/:id/field-values", middleware.ValidateJSONMiddleware(&models.ContactFieldValuesInput{}), controllers.ReplaceEntityFieldValues)

			// Contact-entity links (issue #2297, ADR 0043 decisions 2, 3 and 10).
			// from-existing is a literal segment, registered beside the :linkId
			// routes (gin resolves the static segment first).
			protected.GET("/contacts/:id/entity-links", controllers.ListContactEntityLinks)
			protected.POST("/contacts/:id/entity-links", middleware.ValidateJSONMiddleware(&models.ContactEntityLinkInput{}), controllers.CreateContactEntityLink)
			protected.POST("/contacts/:id/entity-links/from-existing", middleware.ValidateJSONMiddleware(&models.ContactEntityLinkFromExistingInput{}), controllers.LinkContactEntityFromExisting)
			protected.PUT("/contacts/:id/entity-links/:linkId", middleware.ValidateJSONMiddleware(&models.ContactEntityLinkInput{}), controllers.UpdateContactEntityLink)
			protected.DELETE("/contacts/:id/entity-links/:linkId", controllers.DeleteContactEntityLink)
			protected.POST("/contacts/:id/entity-links/:linkId/adopt", controllers.AdoptContactEntityLink)

			protected.POST("/life-events", middleware.ValidateJSONMiddleware(&models.LifeEventInput{}), controllers.CreateLifeEvent)
			protected.GET("/life-events", controllers.ListLifeEvents)
			protected.GET("/life-events/:id", controllers.GetLifeEvent)
			protected.PUT("/life-events/:id", middleware.ValidateJSONMiddleware(&models.LifeEventInput{}), controllers.UpdateLifeEvent)
			protected.DELETE("/life-events/:id", controllers.DeleteLifeEvent)
			// Infer-and-suggest (issue #354 follow-up, ADR 0023): record the
			// accept/dismiss decision for one inferred candidate. Accepting the
			// event itself is the normal POST /life-events route.
			protected.POST("/life-event-suggestions/resolve", middleware.ValidateJSONMiddleware(&models.LifeEventSuggestionResolutionInput{}), controllers.ResolveLifeEventSuggestion)

			// ConversationAgenda routes (T21 — T21). /:id/discuss is registered
			// after /:id reads but the PATCH method never collides with
			// them.
			protected.POST("/conversation-agenda", middleware.ValidateJSONMiddleware(&models.ConversationAgendaInput{}), controllers.CreateConversationAgenda)
			protected.GET("/conversation-agenda", controllers.ListConversationAgenda)
			protected.GET("/conversation-agenda/:id", controllers.GetConversationAgenda)
			protected.PUT("/conversation-agenda/:id", middleware.ValidateJSONMiddleware(&models.ConversationAgendaInput{}), controllers.UpdateConversationAgenda)
			protected.PATCH("/conversation-agenda/:id/discuss", middleware.ValidateJSONMiddleware(&models.ConversationAgendaDiscussInput{}), controllers.DiscussConversationAgenda)
			protected.DELETE("/conversation-agenda/:id", controllers.DeleteConversationAgenda)

			// Gift routes (T20b — T20b)
			protected.POST("/gifts", middleware.ValidateJSONMiddleware(&models.GiftInput{}), controllers.CreateGift)
			protected.GET("/gifts", controllers.ListGifts)
			protected.GET("/gifts/:id", controllers.GetGift)
			protected.PUT("/gifts/:id", middleware.ValidateJSONMiddleware(&models.GiftInput{}), controllers.UpdateGift)
			protected.DELETE("/gifts/:id", controllers.DeleteGift)

			// Preference routes (T20a — T20a)
			protected.POST("/preferences", middleware.ValidateJSONMiddleware(&models.PreferenceInput{}), controllers.CreatePreference)
			protected.GET("/preferences", controllers.ListPreferences)
			protected.GET("/preferences/:id", controllers.GetPreference)
			protected.PUT("/preferences/:id", middleware.ValidateJSONMiddleware(&models.PreferenceInput{}), controllers.UpdatePreference)
			protected.DELETE("/preferences/:id", controllers.DeletePreference)

			// OccasionObligation routes (docs/adrs/0024-occasions.md, issue #387, ticket #1222)
			protected.POST("/occasion-obligations", middleware.ValidateJSONMiddleware(&models.OccasionObligationInput{}), controllers.CreateOccasionObligation)
			protected.GET("/occasion-obligations", controllers.ListOccasionObligations)
			protected.GET("/occasion-obligations/:id", controllers.GetOccasionObligation)
			protected.PUT("/occasion-obligations/:id", middleware.ValidateJSONMiddleware(&models.OccasionObligationInput{}), controllers.UpdateOccasionObligation)
			protected.DELETE("/occasion-obligations/:id", controllers.DeleteOccasionObligation)
			protected.GET("/occasions/upcoming", controllers.GetUpcomingOccasions)
			protected.GET("/occasion-obligations/card-list", controllers.GetOccasionCardListCSV)
			protected.GET("/occasion-obligations/card-list/summary", controllers.GetOccasionCardListSummary)
			protected.GET("/occasion-obligations/gift-shopping-list", controllers.GetGiftShoppingList)

			// OccasionEvent routes (docs/adrs/0026-occasions-events.md, issue
			// #1228). /invitee-suggestions is registered before /:id so the
			// literal path is never captured as an event ID.
			protected.POST("/occasion-events", middleware.ValidateJSONMiddleware(&models.OccasionEventInput{}), controllers.CreateOccasionEvent)
			protected.GET("/occasion-events", controllers.ListOccasionEvents)
			protected.GET("/occasion-events/invitee-suggestions", controllers.GetInviteeSuggestions)
			protected.GET("/occasion-events/:id", controllers.GetOccasionEvent)
			protected.PUT("/occasion-events/:id", middleware.ValidateJSONMiddleware(&models.OccasionEventInput{}), controllers.UpdateOccasionEvent)
			protected.DELETE("/occasion-events/:id", controllers.DeleteOccasionEvent)
			protected.POST("/occasion-events/:id/attendees", middleware.ValidateJSONMiddleware(&models.OccasionEventAttendeeInput{}), controllers.AddOccasionEventAttendee)
			protected.PUT("/occasion-events/:id/attendees/:vcard_uid", middleware.ValidateJSONMiddleware(&models.OccasionEventAttendeeUpdateInput{}), controllers.UpdateOccasionEventAttendee)
			protected.DELETE("/occasion-events/:id/attendees/:vcard_uid", controllers.RemoveOccasionEventAttendee)

			// CadencePolicy routes (T19 — T19).
			// /overdue is registered before /:id so the literal path is never
			// captured as a policy ID.
			protected.GET("/cadence-policies/overdue", controllers.GetOverdueCadences)
			protected.POST("/cadence-policies", middleware.ValidateJSONMiddleware(&models.CadencePolicyInput{}), controllers.CreateCadencePolicy)
			protected.GET("/cadence-policies", controllers.ListCadencePolicies)
			protected.GET("/cadence-policies/:id", controllers.GetCadencePolicy)
			protected.PUT("/cadence-policies/:id", middleware.ValidateJSONMiddleware(&models.CadencePolicyInput{}), controllers.UpdateCadencePolicy)
			protected.DELETE("/cadence-policies/:id", controllers.DeleteCadencePolicy)

			// ReachOutSuggestion routes (issue #177 — event-driven reach-out triggers).
			protected.GET("/reach-out-suggestions", controllers.ListReachOutSuggestions)
			protected.POST("/reach-out-suggestions/:id/dismiss", controllers.DismissReachOutSuggestion)

			// Reminder routes
			protected.GET("/reminders", controllers.GetAllReminders)
			protected.GET("/reminders/upcoming", controllers.GetUpcomingReminders)
			protected.GET("/contacts/:id/reminders", controllers.GetRemindersForContact)
			protected.POST("/contacts/:id/reminders", middleware.ValidateJSONMiddleware(&models.ReminderInput{}), controllers.CreateReminder)
			protected.GET("/reminders/:id", controllers.GetReminder)
			protected.PUT("/reminders/:id", middleware.ValidateJSONMiddleware(&models.ReminderInput{}), controllers.UpdateReminder)
			protected.POST("/reminders/:id/complete", controllers.CompleteReminder)
			protected.DELETE("/reminders/:id", controllers.DeleteReminder)

			// Reminder completion routes (for timeline)
			protected.GET("/contacts/:id/reminder-completions", controllers.GetCompletionsForContact)
			protected.DELETE("/reminder-completions/:id", controllers.DeleteCompletion)

			// Export routes
			protected.GET("/export", controllers.ExportData)
			protected.GET("/export/vcf", func(c *gin.Context) {
				controllers.ExportContactsAsVCF(c, cfg.ProfilePhotoDir)
			})
			protected.GET("/export/jscontact", controllers.ExportContactsAsJSContact)
			// Issue #442 (DATA-02): compute what an export would lose without
			// producing the file — same shared computation as the export
			// handlers, loss-report-only response.
			protected.GET("/export/preflight", controllers.ExportPreflight)
			// Issue #1259 (ADR 0028 Decision 3): the full-fidelity, re-importable
			// account bundle.
			protected.GET("/export/account", controllers.ExportAccountBundle)

			// Graph/Network visualization route
			protected.GET("/graph", controllers.GetGraph)
			// Graph traversal / multi-hop chains (T10) — GET /graph/connections
			// with ?from=<VCardUID>&depth=<n>&relation=<token|synonym>
			protected.GET("/graph/connections", controllers.GetGraphConnections)

			// Full-text search (T11) — GET /search?q=<term>&limit=<n> across
			// contacts, notes, and interactions
			protected.GET("/search", controllers.SearchAll)

			// API token routes (absent in embedded mode — ADR 0028).
			if !cfg.IsEmbedded() {
				protected.GET("/api-tokens", controllers.ListApiTokens)
				protected.POST("/api-tokens", middleware.ValidateJSONMiddleware(&models.ApiTokenInput{}), controllers.CreateApiToken)
				protected.POST("/api-tokens/revoke-all", controllers.RevokeAllApiTokens)
				protected.DELETE("/api-tokens/:id", controllers.RevokeApiToken)
				protected.POST("/api-tokens/:id/rotate", controllers.RotateApiToken)

				// Private Atom feed credentials (issue #382, ADR 0030 decision
				// 8). Management only; the serving endpoint is the
				// unauthenticated GET /feeds/atom registered below. Absent in
				// embedded mode like API tokens — a local-only profile serves
				// no network feed.
				protected.GET("/feeds", controllers.ListFeeds)
				protected.POST("/feeds", middleware.ValidateJSONMiddleware(&models.FeedInput{}), controllers.CreateFeed(cfg))
				protected.POST("/feeds/revoke-all", controllers.RevokeAllFeeds)
				protected.DELETE("/feeds/:id", controllers.DeleteFeed)
				protected.POST("/feeds/:id/rotate", controllers.RotateFeed(cfg))
			}

			// Issue #866: active-session inventory. List this account's live
			// sessions, revoke one by id (revoking the current one == logout
			// this device), or revoke every other session ("log out
			// everywhere else"). ASVS 3.3.4.
			protected.GET("/sessions", controllers.ListSessions)
			protected.DELETE("/sessions", controllers.RevokeOtherSessions)
			protected.DELETE("/sessions/:id", controllers.RevokeSession)

			// Issue #722: device grants (the server half of fully biometric
			// login) — absent in embedded mode (ADR 0028).
			if !cfg.IsEmbedded() {
				protected.GET("/auth/device/grants", controllers.ListDeviceGrants)
				protected.POST("/auth/device/grants", middleware.ValidateJSONMiddleware(&models.DeviceGrantInput{}), controllers.CreateDeviceGrant)
				protected.POST("/auth/device/grants/link", middleware.ValidateJSONMiddleware(&models.DeviceGrantLinkInput{}), controllers.LinkDeviceGrant)
				protected.POST("/auth/device/grants/revoke-all", controllers.RevokeAllDeviceGrants)
				protected.DELETE("/auth/device/grants/:id", controllers.RevokeDeviceGrant)
			}

			// Issue #3440: the signed-in side of RFC 8628 device authorization.
			// Session only (credential-management routes); the per-IP auth
			// limiter sits on top of the per-account/per-IP user-code lockout.
			if !cfg.IsEmbedded() {
				protected.POST("/device-auth/verify", middleware.AuthRateLimitMiddleware(), middleware.ValidateJSONMiddleware(&models.DeviceAuthVerifyInput{}), controllers.VerifyDeviceAuth)
				protected.POST("/device-auth/approve", middleware.AuthRateLimitMiddleware(), middleware.ValidateJSONMiddleware(&models.DeviceAuthApproveInput{}), controllers.ApproveDeviceAuth)
			}

			// Webhook routes (absent in embedded mode — no outbound surface).
			if !cfg.IsEmbedded() {
				protected.GET("/webhooks", controllers.ListWebhooks)
				protected.POST("/webhooks", middleware.ValidateJSONMiddleware(&models.WebhookInput{}), controllers.CreateWebhook)
				protected.GET("/webhooks/:id", controllers.GetWebhook)
				protected.PUT("/webhooks/:id", middleware.ValidateJSONMiddleware(&models.WebhookInput{}), controllers.UpdateWebhook)
				protected.DELETE("/webhooks/:id", controllers.DeleteWebhook)
				protected.POST("/webhooks/:id/test", controllers.TestWebhook)
				protected.GET("/webhooks/:id/deliveries", controllers.GetWebhookDeliveries)
			}

			// Audit trail routes (T18 — T18). Read-only log surface + update-only undo.
			protected.GET("/audit", controllers.ListAuditEvents)
			protected.POST("/audit/:id/undo", controllers.UndoAuditEvent)
			// Issue #416: unbounded CSV export of the caller's own audit
			// trail, alongside the /export/* routes above.
			protected.GET("/audit/export", controllers.ExportAuditLog)

			// Notification routes (N9 — N9). Per-user channel config, the
			// per-user channel toggles, per-channel test notification, and Web
			// Push device registrations.
			// Storage-only embedded server (ADR 0028 amendment, issue #1367): notification channels are outbound delivery.
			if !cfg.IsEmbedded() {
				protected.GET("/notifications/config", controllers.GetNotificationConfig)
				protected.PUT("/notifications/config", middleware.ValidateJSONMiddleware(&models.NotificationConfigInput{}), controllers.SaveNotificationConfig)
				protected.POST("/notifications/config/test", controllers.TestNotificationChannel)
				// Per-user delivery health + re-enable (issue #3157).
				// Owner-only MCP call history (issue #3351, ADR 0047 section 5).
				protected.GET("/mcp-calls", controllers.ListMCPCalls)
				protected.GET("/mcp-calls/:id", controllers.GetMCPCall)
				protected.GET("/notifications/health", controllers.GetUserNotificationHealth)
				protected.POST("/notifications/health/reenable", controllers.ReenableNotificationChannel)
			}
			// Web Push is a server-mediated delivery channel (a push service
			// the operator configures), so its subscriptions are absent in
			// embedded mode (ADR 0028).
			if !cfg.IsEmbedded() {
				protected.GET("/notifications/push-subscriptions", controllers.ListPushSubscriptions)
				protected.POST("/notifications/push-subscriptions", middleware.ValidateJSONMiddleware(&models.PushSubscriptionInput{}), controllers.CreatePushSubscription)
				protected.DELETE("/notifications/push-subscriptions/:id", controllers.DeletePushSubscription)
			}

			// Mobile push device registrations (M2 — M2). Platform-agnostic: a device registers
			// a token + client (fcm delivered via FCM; apns delivered via an
			// operator-run APNs relay, issue #3905), the backend dispatches
			// delivery by client. The web app never enrolls
			// devices; it lists and deletes them in Settings.
			if !cfg.IsEmbedded() {
				protected.GET("/notifications/devices", controllers.ListDeviceRegistrations)
				protected.POST("/notifications/devices", middleware.ValidateJSONMiddleware(&models.DeviceRegistrationInput{}), controllers.CreateDeviceRegistration)
				protected.DELETE("/notifications/devices/:id", controllers.DeleteDeviceRegistration)
			}

			// Calendar subscription routes (CalDAV/iCS activity import)
			// Storage-only embedded server (ADR 0028 amendment, issue #1367): calendar / contact subscriptions and their sync conflicts are outbound sync.
			if !cfg.IsEmbedded() {
				protected.GET("/calendars", controllers.ListCalendarSubscriptions)
				protected.POST("/calendars", middleware.ValidateJSONMiddleware(&models.CalendarSubscriptionInput{}), controllers.CreateCalendarSubscription)
				protected.PUT("/calendars/:id", middleware.ValidateJSONMiddleware(&models.CalendarSubscriptionInput{}), controllers.UpdateCalendarSubscription)
				protected.DELETE("/calendars/:id", controllers.DeleteCalendarSubscription)
				protected.POST("/calendars/:id/sync", controllers.SyncCalendarSubscription)

				// Contact subscription routes (CardDAV client: sync contacts in
				// from an external address book)
				protected.GET("/contact-subscriptions", controllers.ListContactSubscriptions)
				protected.POST("/contact-subscriptions", middleware.ValidateJSONMiddleware(&models.ContactSubscriptionInput{}), controllers.CreateContactSubscription)
				protected.PUT("/contact-subscriptions/:id", middleware.ValidateJSONMiddleware(&models.ContactSubscriptionInput{}), controllers.UpdateContactSubscription)
				protected.DELETE("/contact-subscriptions/:id", controllers.DeleteContactSubscription)
				protected.POST("/contact-subscriptions/:id/sync", controllers.SyncContactSubscription)

				// CardDAV sync conflict routes (issue #395): a sync overwrote a
				// local edit; the user can review the conflict, restore the local
				// value, or dismiss it.
				protected.GET("/contact-sync-conflicts", controllers.ListContactSyncConflicts)
				protected.POST("/contact-sync-conflicts/:id/restore", controllers.RestoreContactSyncConflict)
				protected.POST("/contact-sync-conflicts/:id/dismiss", controllers.DismissContactSyncConflict)
			}

			// ExternalIdentity routes (T14 — T14): the generic integration
			// substrate's link/enrichment CRUD. System-agnostic — no
			// integration-specific route lives here.
			protected.POST("/external-identities", middleware.ValidateJSONMiddleware(&models.ExternalIdentityInput{}), controllers.CreateExternalIdentity)
			protected.GET("/external-identities", controllers.ListExternalIdentities)
			protected.GET("/external-identities/:id", controllers.GetExternalIdentity)
			protected.PUT("/external-identities/:id", middleware.ValidateJSONMiddleware(&models.ExternalIdentityInput{}), controllers.UpdateExternalIdentity)
			protected.DELETE("/external-identities/:id", controllers.DeleteExternalIdentity)

			// ExternalActivity routes (T14): generic enrichment events,
			// linkable into a contact's timeline via ?contact_id=.
			protected.POST("/external-activities", middleware.ValidateJSONMiddleware(&models.ExternalActivityInput{}), controllers.CreateExternalActivity)
			protected.GET("/external-activities", controllers.ListExternalActivities)
			protected.GET("/external-activities/:id", controllers.GetExternalActivity)
			protected.PUT("/external-activities/:id", middleware.ValidateJSONMiddleware(&models.ExternalActivityInput{}), controllers.UpdateExternalActivity)
			protected.DELETE("/external-activities/:id", controllers.DeleteExternalActivity)

			// Immich routes (T15/T16 — T15/T16): the first concrete integration on the
			// generic substrate. Config is per-user-global; links are written
			// as ExternalIdentity (system: "immich"), enrichment as
			// ExternalActivity. /contacts/:vcard_uid/thumbnail is the hardened
			// person-thumbnail proxy (same SVG rejection + Content-Disposition
			// as /proxy/image).
			// Storage-only embedded server (ADR 0028 amendment, issue #1367): Immich, Paperless, Seafile, Nextcloud and GeoPulse are outbound integrations.
			if !cfg.IsEmbedded() {
				protected.GET("/immich/config", controllers.GetImmichConfig)
				protected.PUT("/immich/config", middleware.ValidateJSONMiddleware(&models.ImmichConfigInput{}), controllers.SaveImmichConfig)
				protected.DELETE("/immich/config", controllers.DeleteImmichConfig)
				protected.POST("/immich/test-connection", controllers.TestImmichConnection)
				protected.GET("/immich/people", controllers.ListImmichPeople)
				protected.POST("/immich/sync", controllers.SyncImmichNow)
				protected.POST("/immich/contacts/:vcard_uid/link", controllers.LinkImmichContact)
				protected.DELETE("/immich/contacts/:vcard_uid/link", controllers.UnlinkImmichContact)
				protected.GET("/immich/contacts/:vcard_uid/summary", controllers.GetImmichContactSummary)
				protected.GET("/immich/contacts/:vcard_uid/thumbnail", controllers.GetImmichThumbnail)
				protected.GET("/immich/contacts/:vcard_uid/assets", controllers.ListImmichContactAssets)
				protected.GET("/immich/contacts/:vcard_uid/assets/:asset_id/image", controllers.GetImmichAssetImage)

				// Paperless-ngx routes (issue #155): link contacts to documents in a
				// self-hosted Paperless-ngx instance. Config is per-user-global;
				// links are written as ExternalIdentity (system: "paperless"). L1 is
				// read-only linking — the document stays Paperless-owned.
				protected.GET("/paperless/config", controllers.GetPaperlessConfig)
				protected.PUT("/paperless/config", middleware.ValidateJSONMiddleware(&models.PaperlessConfigInput{}), controllers.SavePaperlessConfig)
				protected.DELETE("/paperless/config", controllers.DeletePaperlessConfig)
				protected.POST("/paperless/test-connection", controllers.TestPaperlessConnection)
				protected.GET("/paperless/documents", controllers.ListPaperlessDocuments)
				protected.POST("/paperless/contacts/:vcard_uid/link", controllers.LinkPaperlessContact)
				protected.DELETE("/paperless/contacts/:vcard_uid/links/:identity_id", controllers.UnlinkPaperlessContact)

				// GeoPulse location-history routes (issue #160, ADR 0033): an
				// on-demand, user-initiated lookup that returns an ephemeral list of
				// activity suggestions for one date. Nothing is persisted here —
				// confirming a suggestion is a normal POST /activities.
				protected.GET("/geopulse/config", controllers.GetGeoPulseConfig)
				protected.PUT("/geopulse/config", middleware.ValidateJSONMiddleware(&models.GeoPulseConfigInput{}), controllers.SaveGeoPulseConfig)
				protected.DELETE("/geopulse/config", controllers.DeleteGeoPulseConfig)
				protected.POST("/geopulse/test-connection", controllers.TestGeoPulseConnection)
				protected.GET("/geopulse/suggestions", controllers.GetGeoPulseSuggestions)

				// Seafile routes (issue #156): link contacts to files/folders in a
				// self-hosted Seafile library. Config is per-user-global; links are
				// written as ExternalIdentity (system: "seafile"). L1 is read-only
				// linking — files/folders stay Seafile-owned.
				protected.GET("/seafile/config", controllers.GetSeafileConfig)
				protected.PUT("/seafile/config", middleware.ValidateJSONMiddleware(&models.SeafileConfigInput{}), controllers.SaveSeafileConfig)
				protected.DELETE("/seafile/config", controllers.DeleteSeafileConfig)
				protected.POST("/seafile/test-connection", controllers.TestSeafileConnection)
				protected.GET("/seafile/libraries", controllers.ListSeafileLibraries)
				protected.GET("/seafile/libraries/:repo_id/dir", controllers.ListSeafileDir)
				protected.POST("/seafile/contacts/:vcard_uid/link", controllers.LinkSeafileContact)
				protected.DELETE("/seafile/contacts/:vcard_uid/links/:identity_id", controllers.UnlinkSeafileContact)

				// Nextcloud / ownCloud (WebDAV) routes (issue #157): link contacts
				// to files/folders over standard WebDAV. Config is per-user-global;
				// links are written as ExternalIdentity (system: "nextcloud"). Only
				// an app password is accepted — never the account password. L1 is
				// read-only linking — files/folders stay on the instance.
				protected.GET("/nextcloud/config", controllers.GetWebDAVConfig)
				protected.PUT("/nextcloud/config", middleware.ValidateJSONMiddleware(&models.WebDAVConfigInput{}), controllers.SaveWebDAVConfig)
				protected.DELETE("/nextcloud/config", controllers.DeleteWebDAVConfig)
				protected.POST("/nextcloud/test-connection", controllers.TestWebDAVConnection)
				protected.GET("/nextcloud/dir", controllers.ListWebDAVDir)
				protected.POST("/nextcloud/contacts/:vcard_uid/link", controllers.LinkWebDAVContact)
				protected.DELETE("/nextcloud/contacts/:vcard_uid/links/:identity_id", controllers.UnlinkWebDAVContact)
			}
		}

		// Admin routes (admin authentication required)
		// Storage-only embedded server (ADR 0028 amendment, issue #1367): no multi-user / admin surface.
		if !cfg.IsEmbedded() {
			admin := v1.Group("/admin")
			admin.Use(middleware.APIRateLimitMiddleware())
			admin.Use(middleware.AuthMiddleware(cfg))
			admin.Use(middleware.AdminMiddleware())
			{
				admin.GET("/users", controllers.ListUsers)
				admin.POST("/users", middleware.ValidateJSONMiddleware(&models.AdminUserCreateInput{}), controllers.CreateUser)
				admin.GET("/users/:id", controllers.GetUser)
				admin.PATCH("/users/:id", middleware.ValidateJSONMiddleware(&models.AdminUserUpdateInput{}), controllers.UpdateUser)
				admin.DELETE("/users/:id", controllers.DeleteUser)
				admin.POST("/users/:id/reset-2fa", controllers.ResetUserTwoFactor)
				// Issue #3301: an administrator responding to a lost/stolen
				// phone can inspect and revoke a user's standing biometric
				// device grants. Revoking removes the server-side grant; the
				// device's next exchange fails closed.
				admin.GET("/users/:id/device-grants", controllers.AdminListUserDeviceGrants)
				admin.POST("/users/:id/device-grants/revoke-all", controllers.AdminRevokeAllUserDeviceGrants)
				admin.DELETE("/users/:id/device-grants/:grant_id", controllers.AdminRevokeUserDeviceGrant)
				admin.POST("/trigger-reminders", func(c *gin.Context) {
					controllers.TriggerReminders(c, *cfg)
				})
				admin.POST("/trigger-purge", func(c *gin.Context) {
					controllers.TriggerPurge(c, *cfg)
				})
				// Rebuild the FTS search index (T11) — needed after bulk data
				// changes that bypassed the FTS triggers
				admin.POST("/search/rebuild", controllers.RebuildSearchIndexHandler)

				// Rebuild the denormalized contact columns (issue #497) — the flat
				// contacts.* projection, sort_name, addresses_flat,
				// phones_normalized — from the nested Card. Same trigger-bypass
				// situations as the search rebuild; run both after a restore.
				admin.POST("/contacts/rebuild-derived", controllers.RebuildDerivedColumnsHandler)

				// Operational-event timeline (issue #424) — instance-wide
				// diagnostics, admin-only.
				admin.GET("/system-events", controllers.ListSystemEvents)

				// Per-subsystem last-known-good state (issue #427), derived on
				// read from system_events — instance-wide diagnostics, admin-only.
				admin.GET("/subsystem-health", controllers.GetSubsystemHealth)

				// Background-job run history + folded per-job health (issue #391),
				// derived on read from job_runs — instance-wide diagnostics,
				// admin-only.
				admin.GET("/job-runs", controllers.ListJobRuns)
				admin.GET("/job-runs/health", controllers.GetJobRunHealth)

				// Operational errors bucketed by cause over a rolling window
				// (issue #426), derived on read from system_events — instance-wide
				// diagnostics, admin-only.
				admin.GET("/error-aggregation", controllers.GetErrorAggregation)

				// Per-channel notification delivery health (issue #422) — derived
				// on read from notification_deliveries + the per-user channel
				// config, with the configured/failing/no-devices/unconfigured
				// distinction the issue calls out. Instance-wide, admin-only.
				admin.GET("/notification-health", controllers.GetNotificationChannelHealth)

				// One-pass instance diagnostics (issue #423) — the admin-gated
				// "is this install healthy?" sweep: config, database + migration
				// state, filesystem writability, backup validity, notification
				// channels, integration reachability, disk usage, background-job
				// liveness, and version, folded into an ok/warning/error checklist
				// with a summary. Read-only and secret-free.
				admin.GET("/diagnostics", controllers.RunDiagnostics)

				// On-demand data-integrity sweep (DB-01, issue #460) — the two
				// SQLite structural pragmas plus the per-invariant data checks
				// (ADR 0012: relationships pointing at deleted contacts, orphaned
				// join rows, dangling external references, malformed canonical
				// records, derived-index divergence), folded into one report.
				// Read-only, secret-free, detection-only (repair is the `doctor`
				// CLI). Instance-wide, admin-only.
				admin.GET("/integrity-check", controllers.RunIntegrityCheck)

				// Aggregated build/version, migration numbers, live
				// config-validation read-back, enabled feature flags, SQLite
				// operational facts and storage sizing (issue #388) — the
				// authenticated counterpart to the unauthenticated /health
				// surface. Instance-wide, admin-only, read-only.
				admin.GET("/system-status", controllers.GetSystemStatus)
			}
		}

		// DataDecayPolicy routes (issue #352, docs/adrs/0027-data-decay.md).
		// /overdue is registered before /:id so the literal path is never
		// captured as a policy ID, mirroring the CadencePolicy routes above.
		// Appended here, after the admin block, rather than inlined next to
		// the CadencePolicy routes above, to avoid shifting any
		// docs/security/*.md path:line citations below that point
		// (CLAUDE.md's citecheck line-shift trap — see dtos.go's
		// OccasionObligationInput for the same pattern).
		protected.GET("/data-decay-policies/overdue", controllers.GetOverdueDataDecayPolicies)
		protected.POST("/data-decay-policies", middleware.ValidateJSONMiddleware(&models.DataDecayPolicyInput{}), controllers.CreateDataDecayPolicy)
		protected.GET("/data-decay-policies", controllers.ListDataDecayPolicies)
		protected.GET("/data-decay-policies/:id", controllers.GetDataDecayPolicy)
		protected.PUT("/data-decay-policies/:id", middleware.ValidateJSONMiddleware(&models.DataDecayPolicyInput{}), controllers.UpdateDataDecayPolicy)
		protected.DELETE("/data-decay-policies/:id", controllers.DeleteDataDecayPolicy)
		protected.POST("/data-decay-policies/:id/verify", controllers.VerifyDataDecayPolicy)
	}

	// CardDAV routes (optional, enabled via CARDDAV_ENABLED). Embedded mode
	// never serves DAV — there is no remote client to sync with (ADR 0028).
	if cfg.CardDAVEnabled && !cfg.IsEmbedded() {
		registerCardDAVRoutes(router, cfg, db)
	}

	// CalDAV routes (optional, enabled via CALDAV_ENABLED) — serve the CRM's
	// own Activities/LifeEvents out as an iCalendar collection (T12b).
	if cfg.CalDAVEnabled && !cfg.IsEmbedded() {
		registerCalDAVRoutes(router, db)
	}
}

// registerCalDAVRoutes sets up CalDAV endpoints for Interaction/LifeEvent
// sync (T12b, T12b). Authentication
// reuses the CardDAV BasicAuth path (password or a DAV-scoped API token), so
// both DAV surfaces share one credential story. Read-only: clients subscribe,
// they never write through this endpoint.
func registerCalDAVRoutes(router *gin.Engine, db *gorm.DB) {
	// GET is the RFC 6764 baseline, but real clients (DAVx5 confirmed by a
	// live interop pass, issue #917) issue PROPFIND directly against the
	// well-known URI instead of GET and expect the same redirect — a plain
	// GET-only route 404s for them and autodiscovery fails outright.
	router.GET("/.well-known/caldav", caldav.WellKnownRedirect)
	router.Handle("PROPFIND", "/.well-known/caldav", caldav.WellKnownRedirect)

	handler := caldav.NewHandler(db)

	calDAVGroup := router.Group("/caldav")
	calDAVGroup.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Next()
	})
	calDAVGroup.Use(middleware.CardDAVRateLimitMiddleware())
	calDAVGroup.Use(carddav.BasicAuthMiddleware())
	{
		ginHandler := handler.GinHandler()
		calDAVGroup.Any("/*path", ginHandler)
		calDAVGroup.Handle("PROPFIND", "/*path", ginHandler)
		calDAVGroup.Handle("REPORT", "/*path", ginHandler)
	}
}

// registerCardDAVRoutes sets up CardDAV endpoints for contact synchronization
func registerCardDAVRoutes(router *gin.Engine, cfg *config.Config, db *gorm.DB) {
	// Well-known discovery endpoint (no auth required for discovery). See the
	// PROPFIND comment on the CalDAV well-known route above — same reason.
	router.GET("/.well-known/carddav", carddav.WellKnownRedirect)
	router.Handle("PROPFIND", "/.well-known/carddav", carddav.WellKnownRedirect)

	handler := carddav.NewHandler(db, cfg.ProfilePhotoDir)
	handler.SetConfig(*cfg)

	cardDAVGroup := router.Group("/carddav")
	cardDAVGroup.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Next()
	})
	cardDAVGroup.Use(middleware.CardDAVRateLimitMiddleware())
	cardDAVGroup.Use(carddav.BasicAuthMiddleware())
	{
		ginHandler := handler.GinHandler()
		cardDAVGroup.Any("/*path", ginHandler)
		// WebDAV methods required for CardDAV
		cardDAVGroup.Handle("PROPFIND", "/*path", ginHandler)
		cardDAVGroup.Handle("REPORT", "/*path", ginHandler)
		cardDAVGroup.Handle("MKCOL", "/*path", ginHandler)
		cardDAVGroup.Handle("COPY", "/*path", ginHandler)
		cardDAVGroup.Handle("MOVE", "/*path", ginHandler)
	}
}
