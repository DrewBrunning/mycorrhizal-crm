package services

import (
	"context"
	"net/http"
	"net/http/httptest"
	"sync/atomic"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// TestIntegrationClients_PrivateAddressGuardOnlyWhenEnabled pins issue #4104:
// the Immich, Paperless, Seafile and WebDAV clients are guarded-when-enabled,
// not guarded-always. With the flag on, a loopback server is refused at dial
// time and never receives a request; with it off (the default), a LAN/loopback
// self-hosted server works.
func TestIntegrationClients_PrivateAddressGuardOnlyWhenEnabled(t *testing.T) {
	type clientCase struct {
		name          string
		unreachable   error
		privateErr    error
		build         func(baseURL string, blockPrivate bool) (func() error, error)
		serverHandler func(w http.ResponseWriter, r *http.Request) bool
	}

	jsonOK := func(w http.ResponseWriter, r *http.Request) bool {
		if r.URL.Path == "/api2/ping/" {
			w.WriteHeader(http.StatusOK)
			_, _ = w.Write([]byte(`"pong"`))
			return true
		}
		return false
	}
	propfindOK := func(w http.ResponseWriter, r *http.Request) bool {
		if r.Method != "PROPFIND" {
			return false
		}
		w.Header().Set("Content-Type", "application/xml")
		w.WriteHeader(http.StatusMultiStatus)
		_, _ = w.Write([]byte(`<?xml version="1.0" encoding="utf-8"?><d:multistatus xmlns:d="DAV:"></d:multistatus>`))
		return true
	}

	cases := []clientCase{
		{
			name:        "immich",
			unreachable: ErrImmichUnreachable,
			privateErr:  ErrImmichPrivateAddress,
			build: func(baseURL string, blockPrivate bool) (func() error, error) {
				c, err := NewImmichClient(baseURL, "test-key", blockPrivate)
				if err != nil {
					return nil, err
				}
				return func() error { return c.Ping(context.Background()) }, nil
			},
			serverHandler: jsonOK,
		},
		{
			name:        "paperless",
			unreachable: ErrPaperlessUnreachable,
			privateErr:  ErrPaperlessPrivateAddress,
			build: func(baseURL string, blockPrivate bool) (func() error, error) {
				c, err := NewPaperlessClient(baseURL, "test-token", blockPrivate)
				if err != nil {
					return nil, err
				}
				return func() error { return c.Ping(context.Background()) }, nil
			},
			serverHandler: jsonOK,
		},
		{
			name:        "seafile",
			unreachable: ErrSeafileUnreachable,
			privateErr:  ErrSeafilePrivateAddress,
			build: func(baseURL string, blockPrivate bool) (func() error, error) {
				c, err := NewSeafileClient(baseURL, "test-token", blockPrivate)
				if err != nil {
					return nil, err
				}
				return func() error { return c.Ping(context.Background()) }, nil
			},
			serverHandler: jsonOK,
		},
		{
			name:        "webdav",
			unreachable: ErrWebDAVUnreachable,
			privateErr:  ErrWebDAVPrivateAddress,
			build: func(baseURL string, blockPrivate bool) (func() error, error) {
				c, err := NewWebDAVClient(baseURL, "alice", "app-password", blockPrivate)
				if err != nil {
					return nil, err
				}
				return func() error { return c.Ping(context.Background()) }, nil
			},
			serverHandler: propfindOK,
		},
	}

	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			for _, guard := range []struct {
				name    string
				enabled bool
			}{
				{name: "flag on blocks loopback", enabled: true},
				{name: "flag off allows loopback", enabled: false},
			} {
				t.Run(guard.name, func(t *testing.T) {
					var hits atomic.Int32
					srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
						hits.Add(1)
						if !tc.serverHandler(w, r) {
							w.WriteHeader(http.StatusOK)
							_, _ = w.Write([]byte(`{}`))
						}
					}))
					t.Cleanup(srv.Close)

					call, err := tc.build(srv.URL, guard.enabled)
					require.NoError(t, err)

					err = call()
					if guard.enabled {
						require.Error(t, err, "the loopback server must be refused when the guard is on")
						assert.ErrorIs(t, err, tc.unreachable)
						assert.ErrorContains(t, err, tc.privateErr.Error())
						assert.Zero(t, hits.Load(), "the guarded dial must never reach the loopback listener")
						return
					}
					require.NoError(t, err, "a LAN/loopback server must work with the guard off (the default)")
					assert.Positive(t, hits.Load())
				})
			}
		})
	}
}
