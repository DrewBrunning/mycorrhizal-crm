#!/bin/sh
set -e

# Remap the backend user to the host-provided PUID/PGID so files written to the
# mounted volumes (/app/data, /app/static/photos) get sane ownership, then hand
# off to supervisord (which keeps running as root and drops the backend process
# to appuser via `user=appuser`).

PUID="${PUID:-1001}"
PGID="${PGID:-1001}"

NEEDS_CHOWN=0

if [ "$(id -g appuser)" != "$PGID" ]; then
    groupmod -o -g "$PGID" appgroup
    NEEDS_CHOWN=1
fi

if [ "$(id -u appuser)" != "$PUID" ]; then
    usermod -o -u "$PUID" appuser
    NEEDS_CHOWN=1
fi

DATA_DIR="$(dirname "$SQLITE_DB_PATH")"
PROFILE_PHOTO_DIR="${PROFILE_PHOTO_DIR:-/app/static/photos}"
ATTACHMENTS_DIR="${ATTACHMENTS_DIR:-$(dirname "$PROFILE_PHOTO_DIR")/attachments}"
IMAGES_DIR="${IMAGES_DIR:-$(dirname "$PROFILE_PHOTO_DIR")/images}"

# The bind-mounted storage directories may not exist (or be root-owned) on
# first startup. Derive the same defaults as backend/config so every one of
# them is created and belongs to the runtime user before the backend starts
# (gallery images included, issue #3956).
mkdir -p "$DATA_DIR" "$PROFILE_PHOTO_DIR" "$ATTACHMENTS_DIR" "$IMAGES_DIR"
for storage_dir in "$DATA_DIR" "$PROFILE_PHOTO_DIR" "$ATTACHMENTS_DIR" "$IMAGES_DIR"; do
    if [ "$(stat -c '%u:%g' "$storage_dir")" != "$PUID:$PGID" ]; then
        NEEDS_CHOWN=1
    fi
done

if [ "$NEEDS_CHOWN" = "1" ]; then
    chown -R appuser:appgroup "$DATA_DIR" "$PROFILE_PHOTO_DIR" "$ATTACHMENTS_DIR" "$IMAGES_DIR"
fi

# Render the nginx-edge HSTS header (issue #364). nginx.conf includes
# /etc/nginx/hsts.conf in every add_header block, so this file must always
# exist; it is empty unless HSTS is enabled. HSTS is gated on the same
# COOKIE_SECURE signal the backend uses (backend/main.go -> SecurityHeadersMiddleware)
# so the two never disagree about whether TLS sits in front. The default
# docker-compose deployment is plain HTTP (7300:8080), where a blanket HSTS
# would make browsers refuse the app for the max-age duration.
: > /etc/nginx/hsts.conf
case "${COOKIE_SECURE:-false}" in
    1|t|T|true|TRUE|True)
        echo 'add_header Strict-Transport-Security "max-age=31536000; includeSubDomains" always;' > /etc/nginx/hsts.conf
        ;;
esac

# Render the SPA Content-Security-Policy's map-tile origin (issue #1286
# follow-up) from MAP_TILE_STYLE_URL into /etc/nginx/csp_tile.conf, which
# docker/nginx.conf includes to define $csp_tile_origin, exactly like hsts.conf
# above. Parsing/validation lives in the script shared with the split frontend
# image; an unusable URL aborts startup (set -e) rather than shipping a CSP
# that silently blocks the basemap.
/app/render-csp-tile.sh /etc/nginx/csp_tile.conf

exec "$@"
