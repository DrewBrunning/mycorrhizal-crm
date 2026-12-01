package monica

import (
	"context"
	"errors"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"golang.org/x/time/rate"
)

// detectServer builds a fake instance whose routes are keyed by path. A path
// with no handler answers 404, which is how the probes tell generations
// apart.
func detectServer(t *testing.T, routes map[string]http.HandlerFunc) *httptest.Server {
	t.Helper()
	return httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if handler, ok := routes[r.URL.Path]; ok {
			handler(w, r)
			return
		}
		http.NotFound(w, r)
	}))
}

func TestDetectGenerations(t *testing.T) {
	t.Parallel()

	tests := []struct {
		name       string
		routes     map[string]http.HandlerFunc
		generation string
		supported  bool
		reasonCode string
		version    string
	}{
		{
			name: "v6 preview",
			routes: map[string]http.HandlerFunc{
				"/api/v1/status": func(w http.ResponseWriter, _ *http.Request) {
					_, _ = w.Write([]byte(`{"status":"ok","version":"6.0.0-preview.1","instance":"self-hosted"}`))
				},
			},
			generation: GenerationV6,
			supported:  true,
			version:    "6.0.0-preview.1",
		},
		{
			name: "v6 newer than tested",
			routes: map[string]http.HandlerFunc{
				"/api/v1/status": func(w http.ResponseWriter, _ *http.Request) {
					_, _ = w.Write([]byte(`{"status":"ok","version":"7.2.0"}`))
				},
			},
			generation: GenerationV6,
			reasonCode: ReasonNewerThanTested,
			version:    "7.2.0",
		},
		{
			name: "classic requires the token",
			routes: map[string]http.HandlerFunc{
				"/api/contacts": func(w http.ResponseWriter, r *http.Request) {
					assert.Equal(t, "Bearer test-token", r.Header.Get("Authorization"))
					assert.Equal(t, "1", r.URL.Query().Get("limit"))
					_, _ = w.Write([]byte(`{"data":[],"meta":{"total":0}}`))
				},
			},
			generation: GenerationClassic,
			supported:  true,
		},
		{
			name: "chandler is recognised so it can be refused",
			routes: map[string]http.HandlerFunc{
				"/api/user":   func(w http.ResponseWriter, _ *http.Request) { _, _ = w.Write([]byte(`{"data":{}}`)) },
				"/api/vaults": func(w http.ResponseWriter, _ *http.Request) { _, _ = w.Write([]byte(`{"data":[]}`)) },
			},
			generation: GenerationChandler,
			reasonCode: ReasonChandlerUnsupported,
		},
		{
			name:       "nothing matches",
			routes:     map[string]http.HandlerFunc{},
			generation: GenerationUnknown,
			reasonCode: ReasonUnknown,
		},
		{
			name: "a status endpoint with a non-6 version falls through",
			routes: map[string]http.HandlerFunc{
				"/api/v1/status": func(w http.ResponseWriter, _ *http.Request) {
					_, _ = w.Write([]byte(`{"status":"ok","version":"1.2.3"}`))
				},
				"/api/contacts": func(w http.ResponseWriter, _ *http.Request) { _, _ = w.Write([]byte(`{"data":[],"meta":{}}`)) },
			},
			generation: GenerationClassic,
			supported:  true,
		},
		{
			name: "a malformed status falls through",
			routes: map[string]http.HandlerFunc{
				"/api/v1/status": func(w http.ResponseWriter, _ *http.Request) { _, _ = w.Write([]byte(`not json`)) },
				"/api/contacts":  func(w http.ResponseWriter, _ *http.Request) { _, _ = w.Write([]byte(`{"data":[],"meta":{}}`)) },
			},
			generation: GenerationClassic,
			supported:  true,
		},
	}

	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			t.Parallel()
			server := detectServer(t, tt.routes)
			defer server.Close()

			c := newTestClient(t, server.URL)
			info, err := c.Detect(context.Background())
			require.NoError(t, err)
			assert.Equal(t, tt.generation, info.Generation)
			assert.Equal(t, tt.supported, info.Supported)
			assert.Equal(t, tt.reasonCode, info.ReasonCode)
			if tt.version != "" {
				assert.Equal(t, tt.version, info.Version)
			}
		})
	}
}

func TestDetectRejectedTokenIsNotUnknown(t *testing.T) {
	t.Parallel()
	server := detectServer(t, map[string]http.HandlerFunc{
		"/api/contacts": func(w http.ResponseWriter, _ *http.Request) {
			http.Error(w, "unauthorized", http.StatusUnauthorized)
		},
	})
	defer server.Close()

	_, err := newTestClient(t, server.URL).Detect(context.Background())
	assert.ErrorIs(t, err, ErrUnauthorized)
}

func TestDetectTransportFailure(t *testing.T) {
	t.Parallel()
	server := httptest.NewServer(http.HandlerFunc(func(http.ResponseWriter, *http.Request) {}))
	url := server.URL
	server.Close() // nothing is listening now

	_, err := newTestClient(t, url).Detect(context.Background())
	assert.Error(t, err)
	assert.False(t, errors.Is(err, ErrUnauthorized))
}

func TestLeadingMajor(t *testing.T) {
	t.Parallel()
	cases := map[string]int{
		"6.0.0-preview.1": 6,
		"v6.1.0":          6,
		"V7":              7,
		"12.3":            12,
		"preview":         -1,
		"":                -1,
		"6":               6,
		" 6.0 ":           6,
	}
	for input, want := range cases {
		assert.Equal(t, want, leadingMajor(input), input)
	}
}

type roundTripFunc func(*http.Request) (*http.Response, error)

func (f roundTripFunc) RoundTrip(r *http.Request) (*http.Response, error) { return f(r) }

type failingReader struct{}

func (failingReader) Read([]byte) (int, error) { return 0, errors.New("read failed") }

func response(status int, body string) *http.Response {
	return &http.Response{
		StatusCode: status,
		Header:     make(http.Header),
		Body:       io.NopCloser(strings.NewReader(body)),
	}
}

func TestDetectServerFailuresAndProbeErrors(t *testing.T) {
	t.Parallel()
	t.Run("status probe 500", func(t *testing.T) {
		server := detectServer(t, map[string]http.HandlerFunc{
			"/api/v1/status": func(w http.ResponseWriter, _ *http.Request) { w.WriteHeader(http.StatusInternalServerError) },
		})
		defer server.Close()
		_, err := newTestClient(t, server.URL).Detect(context.Background())
		assert.ErrorIs(t, err, ErrUnreachable)
	})

	t.Run("classic probe 500", func(t *testing.T) {
		server := detectServer(t, map[string]http.HandlerFunc{
			"/api/contacts": func(w http.ResponseWriter, _ *http.Request) { w.WriteHeader(http.StatusInternalServerError) },
		})
		defer server.Close()
		_, err := newTestClient(t, server.URL).Detect(context.Background())
		assert.ErrorIs(t, err, ErrUnreachable)
	})

	t.Run("chandler probes 401", func(t *testing.T) {
		server := detectServer(t, map[string]http.HandlerFunc{
			"/api/user": func(w http.ResponseWriter, _ *http.Request) { w.WriteHeader(http.StatusUnauthorized) },
		})
		defer server.Close()
		_, err := newTestClient(t, server.URL).Detect(context.Background())
		assert.ErrorIs(t, err, ErrUnauthorized)
	})

	t.Run("chandler probes 500", func(t *testing.T) {
		server := detectServer(t, map[string]http.HandlerFunc{
			"/api/user": func(w http.ResponseWriter, _ *http.Request) { w.WriteHeader(http.StatusInternalServerError) },
		})
		defer server.Close()
		_, err := newTestClient(t, server.URL).Detect(context.Background())
		assert.ErrorIs(t, err, ErrUnreachable)
	})

	t.Run("transport failure on the classic probe", func(t *testing.T) {
		client := newTestClient(t, "http://monica.example.test")
		client.http.Transport = roundTripFunc(func(r *http.Request) (*http.Response, error) {
			if r.URL.Path == "/api/v1/status" {
				return response(http.StatusNotFound, ""), nil
			}
			return nil, errors.New("network is down")
		})
		_, err := client.Detect(context.Background())
		assert.ErrorIs(t, err, ErrUnreachable)
	})

	t.Run("read failure", func(t *testing.T) {
		client := newTestClient(t, "http://monica.example.test")
		client.http.Transport = roundTripFunc(func(*http.Request) (*http.Response, error) {
			return &http.Response{StatusCode: http.StatusOK, Header: make(http.Header), Body: io.NopCloser(failingReader{})}, nil
		})
		_, err := client.Detect(context.Background())
		assert.ErrorIs(t, err, ErrUnreachable)
	})

	t.Run("limiter refuses before the request", func(t *testing.T) {
		client := newTestClient(t, "http://monica.example.test")
		client.limiter = rate.NewLimiter(rate.Every(time.Hour), 0)
		client.http.Transport = roundTripFunc(func(*http.Request) (*http.Response, error) {
			t.Error("no request may be sent when the limiter refuses")
			return nil, errors.New("unreachable")
		})
		_, err := client.Detect(context.Background())
		assert.Error(t, err)
	})

	t.Run("cancelled context before the request", func(t *testing.T) {
		client := newTestClient(t, "http://monica.example.test")
		client.http.Transport = roundTripFunc(func(*http.Request) (*http.Response, error) {
			t.Error("no request may be sent on a cancelled context")
			return nil, errors.New("unreachable")
		})
		ctx, cancel := context.WithCancel(context.Background())
		cancel()
		_, err := client.Detect(ctx)
		assert.ErrorIs(t, err, context.Canceled)
	})

	t.Run("cancelled during the request", func(t *testing.T) {
		client := newTestClient(t, "http://monica.example.test")
		ctx, cancel := context.WithCancel(context.Background())
		client.http.Transport = roundTripFunc(func(*http.Request) (*http.Response, error) {
			cancel()
			return nil, errors.New("connection reset")
		})
		_, err := client.Detect(ctx)
		assert.ErrorIs(t, err, context.Canceled, "a cancelled probe reports the cancellation, not ErrUnreachable")
	})
}

// TestDetectStatusProbeCarriesNoToken pins the reason the status probe runs
// first: a mistyped URL must not receive the API token before the server has
// identified itself as Monica v6.
func TestDetectStatusProbeCarriesNoToken(t *testing.T) {
	t.Parallel()
	for _, version := range []string{"6.0.0-preview.1", "7.0.0", "1.2.3"} {
		t.Run(version, func(t *testing.T) {
			t.Parallel()
			var statusCalls int
			server := detectServer(t, map[string]http.HandlerFunc{
				"/api/v1/status": func(w http.ResponseWriter, r *http.Request) {
					statusCalls++
					assert.Empty(t, r.Header.Get("Authorization"), "the status probe must not carry the API token")
					_, _ = w.Write([]byte(`{"status":"ok","version":"` + version + `"}`))
				},
			})
			defer server.Close()
			_, _ = newTestClient(t, server.URL).Detect(context.Background())
			assert.Equal(t, 1, statusCalls)
		})
	}
}

func TestDetectEdgeStatuses(t *testing.T) {
	t.Parallel()
	cases := []struct {
		name   string
		routes map[string]http.HandlerFunc
		want   error
	}{
		{"status probe rate limited", map[string]http.HandlerFunc{
			"/api/v1/status": func(w http.ResponseWriter, _ *http.Request) { w.WriteHeader(http.StatusTooManyRequests) },
		}, ErrUnreachable},
		{"classic probe forbidden", map[string]http.HandlerFunc{
			"/api/contacts": func(w http.ResponseWriter, _ *http.Request) { w.WriteHeader(http.StatusForbidden) },
		}, ErrUnauthorized},
		{"classic probe rate limited", map[string]http.HandlerFunc{
			"/api/contacts": func(w http.ResponseWriter, _ *http.Request) { w.WriteHeader(http.StatusTooManyRequests) },
		}, ErrUnreachable},
		{"vault probe forbidden", map[string]http.HandlerFunc{
			"/api/user":   func(w http.ResponseWriter, _ *http.Request) { _, _ = w.Write([]byte(`{}`)) },
			"/api/vaults": func(w http.ResponseWriter, _ *http.Request) { w.WriteHeader(http.StatusForbidden) },
		}, ErrUnauthorized},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			t.Parallel()
			server := detectServer(t, tc.routes)
			defer server.Close()
			_, err := newTestClient(t, server.URL).Detect(context.Background())
			assert.ErrorIs(t, err, tc.want)
		})
	}

	t.Run("a status without a version string falls through", func(t *testing.T) {
		t.Parallel()
		server := detectServer(t, map[string]http.HandlerFunc{
			"/api/v1/status": func(w http.ResponseWriter, _ *http.Request) { _, _ = w.Write([]byte(`{"status":"ok"}`)) },
		})
		defer server.Close()
		info, err := newTestClient(t, server.URL).Detect(context.Background())
		require.NoError(t, err)
		assert.Equal(t, GenerationUnknown, info.Generation)
	})
}

func TestLeadingMajorOverflow(t *testing.T) {
	t.Parallel()
	assert.Equal(t, -1, leadingMajor("999999999999999999999999"))
}

func TestDetectChandlerProbeTransportErrors(t *testing.T) {
	t.Parallel()
	t.Run("user probe fails", func(t *testing.T) {
		client := newTestClient(t, "http://monica.example.test")
		client.http.Transport = roundTripFunc(func(r *http.Request) (*http.Response, error) {
			if r.URL.Path == "/api/user" {
				return nil, errors.New("boom")
			}
			return response(http.StatusNotFound, ""), nil
		})
		_, err := client.Detect(context.Background())
		assert.ErrorIs(t, err, ErrUnreachable)
	})

	t.Run("vault probe fails", func(t *testing.T) {
		client := newTestClient(t, "http://monica.example.test")
		client.http.Transport = roundTripFunc(func(r *http.Request) (*http.Response, error) {
			if r.URL.Path == "/api/vaults" {
				return nil, errors.New("boom")
			}
			return response(http.StatusNotFound, ""), nil
		})
		_, err := client.Detect(context.Background())
		assert.ErrorIs(t, err, ErrUnreachable)
	})
}
