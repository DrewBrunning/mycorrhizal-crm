-- Issue #3440: RFC 8628 device authorization for native clients.
--
-- One row per device-authorization flow. A native client starts a flow
-- anonymously (POST /api/v1/device-auth), a signed-in user approves or denies
-- the short user code on the web, and the client polls with its device code
-- until it receives exactly one ordinary API token (api_tokens), which is then
-- listed in and revocable from the API-token UI like any other.
--
-- Both codes are stored only as SHA-256 hashes; the plaintext codes are
-- returned once, to the client that started the flow, and never stored or
-- logged. A flow is short-lived (expires_at, 10 minutes) and single use:
-- status moves pending -> approved|denied, and approved -> consumed when the
-- token is minted. Expiry is derived from expires_at, not stored as a status.
--
-- client_id is the public client identifier the flow was started with; the
-- token request must present the same one (RFC 8628 §3.4). There is no client
-- registry: every native client is an unregistered public client. scopes is
-- the space-delimited API-token scope set requested at start (RFC 6749 §3.3),
-- shown to the approver and given to the minted token.
--
-- user_id is NULL until a user decides the flow. api_token_id records the
-- minted token without a foreign key, so revoking or deleting the token keeps
-- the record of which flow produced it. Rows are operational, not user
-- content: they are hard-deleted once they are a day past expiry (on the next
-- flow start) and with the account (ON DELETE CASCADE plus the user-delete
-- cascade).
CREATE TABLE device_authorizations (
    id               INTEGER  PRIMARY KEY AUTOINCREMENT,
    created_at       DATETIME NOT NULL,
    updated_at       DATETIME NOT NULL,
    device_code_hash TEXT     NOT NULL UNIQUE,
    user_code_hash   TEXT     NOT NULL UNIQUE,
    client_id        TEXT     NOT NULL,
    client_name      TEXT     NOT NULL,
    scopes           TEXT     NOT NULL,
    status           TEXT     NOT NULL DEFAULT 'pending' CHECK (status IN ('pending', 'approved', 'denied', 'consumed')),
    user_id          INTEGER,
    api_token_id     INTEGER,
    expires_at       DATETIME NOT NULL,
    interval_seconds INTEGER  NOT NULL,
    last_polled_at   DATETIME,
    decided_at       DATETIME,
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
);

CREATE INDEX idx_device_authorizations_user_id ON device_authorizations(user_id);
CREATE INDEX idx_device_authorizations_expires_at ON device_authorizations(expires_at);
