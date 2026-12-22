#!/bin/sh
set -e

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

# In case of first startup directories will be owned by root. Create/derive
# every storage directory the backend writes (including gallery images and
# attachments, issue #3956) and chown them all to the runtime user.
mkdir -p "$DATA_DIR" "$PROFILE_PHOTO_DIR" "$ATTACHMENTS_DIR" "$IMAGES_DIR"
for storage_dir in "$DATA_DIR" "$PROFILE_PHOTO_DIR" "$ATTACHMENTS_DIR" "$IMAGES_DIR"; do
    if [ "$(stat -c '%u:%g' "$storage_dir")" != "$PUID:$PGID" ]; then
        NEEDS_CHOWN=1
    fi
done

if [ "$NEEDS_CHOWN" = "1" ]; then
    chown -R appuser:appgroup "$DATA_DIR" "$PROFILE_PHOTO_DIR" "$ATTACHMENTS_DIR" "$IMAGES_DIR"
fi

exec su-exec appuser:appgroup "$@"
