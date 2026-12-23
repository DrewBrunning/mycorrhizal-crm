// Package monica's v6 surface. The rewrite (shipped as Monica v6.x) has a
// different data model from classic: an account holds vaults, a vault holds
// contacts and non-person "profiles" (entities), contacts are shaped by
// versioned templates, and relationships, life events and reminders are
// separate records. See backend/monica/detect.go for the generation split and
// docs/import/monica-v6-mapping.md for the mapping.
//
// # Why the account export is the read path
//
// v6's JSON API exposes a contact's structured name and flags, but not its
// field values: GET /v1/vaults/{vault}/contacts/{contact} returns the
// ContactResource summary, and the values live only on the record page. The
// two API routes that do carry values are the per-contact vCard export
// (behind the vcard-export feature flag) and the account export
// (POST /v1/exports -> GET /v1/exports/{id}/download). The export is the
// documented "another instance of this application can import it" path and
// carries every value, relationship type key, life event, reminder, group and
// profile in one versioned JSON document, so the prototype reads that. It
// needs an API key holding the sensitive-fields scope, because the document
// contains sensitive values; a missing scope is reported distinctly rather
// than as a generic authentication failure.
package monica

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"
)

// V6 export/transport sentinels. services/monica_import_session.go maps them
// to user-facing apperrors; none of them carries the token.
var (
	// ErrV6SensitiveScopeRequired: the token cannot read an account export
	// because it lacks the sensitive-fields scope.
	ErrV6SensitiveScopeRequired = errors.New("monica: the API key needs the sensitive-fields scope to export a v6 account")
	// ErrV6ExportFailed: Monica reported the background export as failed.
	ErrV6ExportFailed = errors.New("monica: the v6 account export failed on the server")
	// ErrV6ExportExpired: the export is gone (expired or deleted).
	ErrV6ExportExpired = errors.New("monica: the v6 account export expired before it was downloaded")
	// ErrV6ExportTimeout: the export did not become ready inside the bound.
	ErrV6ExportTimeout = errors.New("monica: the v6 account export did not become ready in time")
	// ErrV6ExportFormat: the downloaded document is not a v6 account export
	// this adapter understands.
	ErrV6ExportFormat = errors.New("monica: the account export is not a v6 export this importer understands")
)

const (
	// v6ExportVersionPrefix is the export document version the mapper was
	// written against (WriteAccountExport::VERSION on Monica v6). A different
	// major means the shape may have moved; the importer refuses rather than
	// silently mis-read it. A newer 2.x is accepted and reported field by
	// field through the loss report.
	v6ExportVersionPrefix = "2."

	v6PageSize       = 100
	v6MaxExportBytes = 256 << 20 // whole-account JSON, including embedded files
)

// Tests shorten these; production uses ten minutes at one poll every two
// seconds.
var (
	v6ExportTimeout = 10 * time.Minute
	v6PollInterval  = 2 * time.Second
)

// V6Export is the document POST /v1/exports prepares. Only the fields the
// mapper consumes are declared; unknown fields stay ignored so a later 2.x
// export still loads (and reports what it could not map).
type V6Export struct {
	Version    string    `json:"version"`
	AppVersion string    `json:"app_version"`
	ExportedAt string    `json:"exported_at"`
	Account    V6Account `json:"account"`
}

// V6Account is the account-wide half of the export: the structures (templates)
// and type vocabularies every vault refers to, then the vaults themselves.
type V6Account struct {
	RelationshipTypes []V6RelationshipType `json:"relationship_types"`
	Vaults            []V6Vault            `json:"vaults"`
}

// V6RelationshipType is one relationship vocabulary entry. Key is stable for
// system types and nil for user-defined ones; the export uses the key when it
// has one and the UUID otherwise.
type V6RelationshipType struct {
	UUID        string `json:"uuid"`
	Key         string `json:"key"`
	Name        string `json:"name"`
	RoleA       string `json:"role_a"`
	RoleB       string `json:"role_b"`
	IsSymmetric bool   `json:"is_symmetric"`
}

// V6Vault is one compartment of the account.
type V6Vault struct {
	UUID          string           `json:"uuid"`
	Name          string           `json:"name"`
	Description   *string          `json:"description"`
	Colour        string           `json:"colour"`
	Contacts      []V6Contact      `json:"contacts"`
	Entities      []V6Entity       `json:"entities"`
	Relationships []V6Relationship `json:"relationships"`
	Groups        []V6Group        `json:"groups"`
	LifeEvents    []V6LifeEvent    `json:"life_events"`
	Reminders     []V6Reminder     `json:"reminders"`
	Files         []V6File         `json:"files"`
}

// V6Contact is one person (or the account's own "Me" record).
type V6Contact struct {
	UUID                string         `json:"uuid"`
	CreatedAt           string         `json:"created_at"`
	IsMe                bool           `json:"is_me"`
	IsPartial           bool           `json:"is_partial"`
	IsFavourite         bool           `json:"is_favourite"`
	IsArchived          bool           `json:"is_archived"`
	IsDeceased          bool           `json:"is_deceased"`
	DeceasedOn          *V6DeathDate   `json:"deceased_on"`
	RemembranceReminder *string        `json:"remembrance_reminder"`
	Nickname            *string        `json:"nickname"`
	MaidenName          *string        `json:"maiden_name"`
	NameRepresentations []V6Name       `json:"name_representations"`
	AvatarFile          *string        `json:"avatar_file"`
	Values              []V6FieldValue `json:"values"`
}

// V6DeathDate is a contact's death date as far as it is known; any part may
// be missing (and the whole object is null on a living contact). Monica added
// it in v6.0.0-preview.3.
type V6DeathDate struct {
	Day   *int `json:"day"`
	Month *int `json:"month"`
	Year  *int `json:"year"`
}

// V6Name is one way of writing a contact's name (written, transliterated or
// phonetic). The export marks exactly one as the display representation.
type V6Name struct {
	IsDisplay      bool    `json:"is_display"`
	Kind           string  `json:"kind"`
	LanguageTag    *string `json:"language_tag"`
	ScriptCode     *string `json:"script_code"`
	PhoneticSystem *string `json:"phonetic_system"`
	FormattedName  *string `json:"formatted_name"`
	Prefix         *string `json:"prefix"`
	GivenName      *string `json:"given_name"`
	AdditionalName *string `json:"additional_name"`
	FamilyName     *string `json:"family_name"`
	Suffix         *string `json:"suffix"`
	NameOrder      *string `json:"name_order"`
}

// V6FieldValue is one template-shaped value on a contact, entity or life
// event. Section and Field are stable machine keys; Label/LabelWording are the
// value's own label (email "Work", for example) and ListItems carries a
// select/multiselect choice's text.
type V6FieldValue struct {
	Section       string          `json:"section"`
	Field         string          `json:"field"`
	Row           *int            `json:"row"`
	ParentField   *string         `json:"parent_field"`
	Value         any             `json:"value"`
	Label         *string         `json:"label"`
	LabelWording  *string         `json:"label_wording"`
	YearUnknown   bool            `json:"year_is_unknown"`
	MonthUnknown  bool            `json:"month_is_unknown"`
	Calendar      string          `json:"calendar"`
	CalendarDate  *V6CalendarDate `json:"calendar_date"`
	File          *string         `json:"file"`
	Related       *string         `json:"related_contact"`
	RelatedEntity *string         `json:"related_entity"`
	ListItems     []string        `json:"list_items"`
}

// V6CalendarDate is a recurring date's parts in its own calendar. It is null
// for Gregorian values; the value_date in Value is always Gregorian.
type V6CalendarDate struct {
	Year        *int `json:"year"`
	Month       *int `json:"month"`
	Day         *int `json:"day"`
	IsLeapMonth bool `json:"is_leap_month"`
}

// V6Relationship is one relationship record. Contact is contact_a (the person
// holding role_a for the type) and OtherContact is contact_b; the pair is
// stored once and reads the same from either person.
type V6Relationship struct {
	UUID         string  `json:"uuid"`
	CreatedAt    string  `json:"created_at"`
	Type         *string `json:"type"`
	Contact      string  `json:"contact"`
	OtherContact string  `json:"other_contact"`
	Status       string  `json:"status"`
	StartedOn    *string `json:"started_on"`
	EndedOn      *string `json:"ended_on"`
	Notes        *string `json:"notes"`
}

// V6LifeEvent is one event on one or more people's timelines.
type V6LifeEvent struct {
	UUID            string         `json:"uuid"`
	CreatedAt       string         `json:"created_at"`
	Type            *string        `json:"type"`
	HappenedOn      string         `json:"happened_on"`
	EndedOn         *string        `json:"ended_on"`
	DatePrecision   string         `json:"date_precision"`
	HappenedAtTime  *string        `json:"happened_at_time"`
	DurationMinutes *int           `json:"duration_in_minutes"`
	Timezone        *string        `json:"timezone"`
	Title           *string        `json:"title"`
	Narrative       *string        `json:"narrative"`
	Location        *string        `json:"location"`
	UserWasThere    *bool          `json:"user_was_there"`
	IsInPerson      *bool          `json:"is_in_person"`
	Participants    []string       `json:"participants"`
	Values          []V6FieldValue `json:"values"`
	IsShareable     bool           `json:"is_shareable"`
	NarrativeShared bool           `json:"narrative_is_shareable"`
}

// V6Reminder is a reminder on a contact. Value names the date field it reads
// when Source is field_value; a manual reminder has StartsOn instead.
type V6Reminder struct {
	UUID           string          `json:"uuid"`
	CreatedAt      string          `json:"created_at"`
	Record         string          `json:"record"`
	Name           string          `json:"name"`
	Source         string          `json:"source"`
	Value          *V6ReminderDate `json:"value"`
	StartsOn       *string         `json:"starts_on"`
	Cadence        string          `json:"cadence"`
	Interval       int             `json:"frequency_interval"`
	TimeOfDay      *string         `json:"time_of_day"`
	Timezone       *string         `json:"timezone"`
	IsActive       bool            `json:"is_active"`
	InactiveReason *string         `json:"inactive_reason"`
}

// V6ReminderDate points at the date value a field-sourced reminder reads.
type V6ReminderDate struct {
	Section string `json:"section"`
	Field   string `json:"field"`
	Row     *int   `json:"row"`
}

// V6Group is a named set of people with their own dates and notes. It is not
// a circle: membership has a role and a period, and the group has notes,
// files, life events and reminders of its own.
type V6Group struct {
	UUID        string            `json:"uuid"`
	CreatedAt   string            `json:"created_at"`
	Name        string            `json:"name"`
	Description *string           `json:"description"`
	StartedOn   *string           `json:"started_on"`
	EndedOn     *string           `json:"ended_on"`
	Members     []V6Member        `json:"members"`
	Notes       []V6GroupNote     `json:"notes"`
	Files       []string          `json:"files"`
	LifeEvents  []string          `json:"life_events"`
	Reminders   []V6GroupReminder `json:"reminders"`
}

// V6Member is one person's membership of a group.
type V6Member struct {
	Contact  string  `json:"contact"`
	Role     *string `json:"role"`
	JoinedOn *string `json:"joined_on"`
	LeftOn   *string `json:"left_on"`
}

// V6GroupNote is one note on a group.
type V6GroupNote struct {
	CreatedAt string `json:"created_at"`
	Body      string `json:"body"`
}

// V6GroupReminder is a reminder attached to a group.
type V6GroupReminder struct {
	Name     string  `json:"name"`
	StartsOn *string `json:"starts_on"`
	Cadence  string  `json:"cadence"`
	Interval int     `json:"frequency_interval"`
	IsActive bool    `json:"is_active"`
}

// V6Entity is a non-person record shaped by a user-defined template: a pet, a
// company, a possession. It has no neutral contact home in this importer, so
// the mapper names it in the loss report.
type V6Entity struct {
	UUID       string         `json:"uuid"`
	CreatedAt  string         `json:"created_at"`
	EntityType string         `json:"entity_type"`
	Name       string         `json:"name"`
	IsArchived bool           `json:"is_archived"`
	AvatarFile *string        `json:"avatar_file"`
	Values     []V6FieldValue `json:"values"`
}

// V6File is one embedded file (base64) the export carries.
type V6File struct {
	UUID         string `json:"uuid"`
	CreatedAt    string `json:"created_at"`
	OriginalName string `json:"original_name"`
	MimeType     string `json:"mime_type"`
	SizeInBytes  int64  `json:"size_in_bytes"`
	Checksum     string `json:"checksum"`
	Data         string `json:"data"`
}

// LoadV6Export parses an account export document. An unknown major version is
// refused: a silent best-effort read of a moved shape is exactly the kind of
// loss this importer exists to avoid.
func LoadV6Export(r io.Reader) (*V6Export, error) {
	var exp V6Export
	if err := json.NewDecoder(r).Decode(&exp); err != nil {
		return nil, fmt.Errorf("%w: %v", ErrV6ExportFormat, err)
	}
	if !strings.HasPrefix(exp.Version, v6ExportVersionPrefix) {
		return nil, fmt.Errorf("%w: document version %q", ErrV6ExportFormat, exp.Version)
	}
	return &exp, nil
}

// ContactCount is the number of contact rows across every vault, including
// partial and archived ones. Used for the pre-fetch summary.
func (e *V6Export) ContactCount() int {
	n := 0
	for _, v := range e.Account.Vaults {
		n += len(v.Contacts)
	}
	return n
}

// v6Resource/v6Page are the JSON:API-ish envelope every v6 list endpoint
// returns.
type v6Resource[T any] struct {
	Type       string `json:"type"`
	ID         string `json:"id"`
	Attributes T      `json:"attributes"`
}

type v6Page[T any] struct {
	Data []v6Resource[T] `json:"data"`
	Meta struct {
		Page    int `json:"page"`
		PerPage int `json:"per_page"`
		Total   int `json:"total"`
	} `json:"meta"`
}

type v6VaultSummary struct {
	ContactCount int `json:"contact_count"`
}

type v6ExportAttributes struct {
	Status      string   `json:"status"`
	Vaults      []string `json:"vaults"`
	SizeInBytes *int64   `json:"size_in_bytes"`
	ReadyAt     *int64   `json:"ready_at"`
	ExpiresAt   *int64   `json:"expires_at"`
}

type v6ExportResource struct {
	Type       string             `json:"type"`
	ID         string             `json:"id"`
	Attributes v6ExportAttributes `json:"attributes"`
}

// CountV6 reads the account's vault list and sums the running contact counts.
// v6 lists have no account-wide contacts endpoint, so this is the cheap
// pre-fetch total the wizard shows before an export is requested.
func (c *Client) CountV6(ctx context.Context) (EntityCounts, error) {
	var counts EntityCounts
	vaults, err := v6ListAll[v6VaultSummary](ctx, c, "/v1/vaults")
	if err != nil {
		return counts, err
	}
	for _, v := range vaults {
		counts.Contacts += v.Attributes.ContactCount
	}
	return counts, nil
}

// FetchV6Export asks the server to build an account export, waits for it to
// become ready, and downloads and parses it. The whole account is one request
// after the creation handshake, which is why the v6 adapter prefers it over
// one vCard request per contact.
func (c *Client) FetchV6Export(ctx context.Context) (*V6Export, error) {
	id, err := c.createV6Export(ctx)
	if err != nil {
		return nil, err
	}
	if err := c.waitV6Export(ctx, id); err != nil {
		return nil, err
	}
	return c.downloadV6Export(ctx, id)
}

func (c *Client) createV6Export(ctx context.Context) (string, error) {
	status, body, err := c.v6Request(ctx, http.MethodPost, "/v1/exports", nil, []byte("{}"))
	if err != nil {
		return "", err
	}
	switch status {
	case http.StatusAccepted, http.StatusOK:
	case http.StatusUnauthorized:
		return "", ErrUnauthorized
	case http.StatusForbidden:
		return "", ErrV6SensitiveScopeRequired
	default:
		return "", fmt.Errorf("%w: export create status %d", ErrInvalidData, status)
	}
	var env struct {
		Data v6ExportResource `json:"data"`
	}
	if err := json.Unmarshal(body, &env); err != nil || env.Data.ID == "" {
		return "", fmt.Errorf("%w: export create response", ErrInvalidData)
	}
	return env.Data.ID, nil
}

func (c *Client) waitV6Export(ctx context.Context, id string) error {
	deadline := time.Now().Add(v6ExportTimeout)
	for {
		status, body, err := c.v6Request(ctx, http.MethodGet, "/v1/exports/"+url.PathEscape(id), nil, nil)
		if err != nil {
			return err
		}
		switch status {
		case http.StatusOK:
		case http.StatusUnauthorized:
			return ErrUnauthorized
		case http.StatusForbidden:
			return ErrV6SensitiveScopeRequired
		case http.StatusNotFound:
			return ErrV6ExportExpired
		default:
			return fmt.Errorf("%w: export status %d", ErrInvalidData, status)
		}
		var env struct {
			Data v6ExportResource `json:"data"`
		}
		if err := json.Unmarshal(body, &env); err != nil {
			return fmt.Errorf("%w: export status response", ErrInvalidData)
		}
		switch env.Data.Attributes.Status {
		case "ready":
			return nil
		case "failed":
			return ErrV6ExportFailed
		case "expired":
			return ErrV6ExportExpired
		}

		if time.Now().After(deadline) {
			return ErrV6ExportTimeout
		}
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-time.After(v6PollInterval):
		}
	}
}

func (c *Client) downloadV6Export(ctx context.Context, id string) (*V6Export, error) {
	status, body, err := c.v6Request(ctx, http.MethodGet, "/v1/exports/"+url.PathEscape(id)+"/download", nil, nil)
	if err != nil {
		return nil, err
	}
	switch status {
	case http.StatusOK:
	case http.StatusUnauthorized:
		return nil, ErrUnauthorized
	case http.StatusForbidden:
		return nil, ErrV6SensitiveScopeRequired
	case http.StatusNotFound:
		return nil, ErrV6ExportExpired
	default:
		return nil, fmt.Errorf("%w: export download status %d", ErrInvalidData, status)
	}
	return LoadV6Export(bytes.NewReader(body))
}

// v6ListAll walks every page of a v6 list endpoint.
func v6ListAll[T any](ctx context.Context, c *Client, path string) ([]v6Resource[T], error) {
	var all []v6Resource[T]
	for page := 1; page <= maxPages; page++ {
		q := url.Values{
			"page":     {strconv.Itoa(page)},
			"per_page": {strconv.Itoa(v6PageSize)},
		}
		status, body, err := c.v6Request(ctx, http.MethodGet, path, q, nil)
		if err != nil {
			return nil, err
		}
		switch status {
		case http.StatusOK:
		case http.StatusUnauthorized:
			return nil, ErrUnauthorized
		case http.StatusForbidden:
			return nil, ErrUnauthorized
		case http.StatusNotFound:
			return nil, fmt.Errorf("%w: list %s not found", ErrInvalidData, path)
		default:
			return nil, fmt.Errorf("%w: list %s status %d", ErrInvalidData, path, status)
		}
		var resp v6Page[T]
		if err := json.Unmarshal(body, &resp); err != nil {
			return nil, fmt.Errorf("%w: %v", ErrInvalidData, err)
		}
		all = append(all, resp.Data...)
		if len(resp.Data) == 0 {
			return all, nil
		}
		// Trust the meta total only when it comes with the page size the
		// server actually used (it may cap per_page below ours); without
		// per_page, page*0 never reaches the total, so fall back to the
		// short-page rule instead of walking to maxPages.
		if resp.Meta.Total > 0 && resp.Meta.PerPage > 0 {
			if page*resp.Meta.PerPage >= resp.Meta.Total {
				return all, nil
			}
		} else if len(resp.Data) < v6PageSize {
			return all, nil
		}
	}
	return all, nil
}

// v6Request performs one rate-limited request against the v6 API, retrying
// 429/5xx the same way the classic client does and returning ErrUnreachable
// once the retries are spent. The caller classifies any other status.
func (c *Client) v6Request(ctx context.Context, method, path string, query url.Values, body []byte) (int, []byte, error) {
	u := *c.baseURL
	u.Path = c.baseURL.Path + path
	if query != nil {
		u.RawQuery = query.Encode()
	}

	for attempt := 0; ; attempt++ {
		if err := c.limiter.Wait(ctx); err != nil {
			return 0, nil, err
		}
		var reader io.Reader
		if body != nil {
			reader = bytes.NewReader(body)
		}
		req, err := http.NewRequestWithContext(ctx, method, u.String(), reader)
		if err != nil {
			return 0, nil, fmt.Errorf("%w: %v", ErrInvalidURL, err)
		}
		req.Header.Set("Authorization", "Bearer "+c.token)
		req.Header.Set("Accept", "application/json")
		if body != nil {
			req.Header.Set("Content-Type", "application/json")
		}

		resp, err := c.http.Do(req)
		if err != nil {
			if ctx.Err() != nil {
				return 0, nil, ctx.Err()
			}
			if errors.Is(err, ErrPrivateAddress) {
				return 0, nil, ErrPrivateAddress
			}
			return 0, nil, fmt.Errorf("%w: %v", ErrUnreachable, err)
		}

		if resp.StatusCode == http.StatusTooManyRequests || resp.StatusCode >= 500 {
			retry := attempt < maxRetries
			delay := retryDelay(resp)
			resp.Body.Close()
			if !retry {
				// Same classification as the classic client: a server that
				// stays rate-limited or broken is unreachable, not "not Monica".
				return 0, nil, fmt.Errorf("%w: status %d after %d attempts", ErrUnreachable, resp.StatusCode, attempt+1)
			}
			select {
			case <-ctx.Done():
				return 0, nil, ctx.Err()
			case <-time.After(delay):
				continue
			}
		}

		data, readErr := io.ReadAll(io.LimitReader(resp.Body, v6MaxExportBytes))
		resp.Body.Close()
		if readErr != nil {
			return 0, nil, fmt.Errorf("%w: %v", ErrUnreachable, readErr)
		}
		return resp.StatusCode, data, nil
	}
}
