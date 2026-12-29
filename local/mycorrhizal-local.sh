#!/bin/sh
# Start Mycorrhizal CRM on this computer and open it in the browser (Linux and
# macOS). Keep it in the same folder as docker-compose.yml. Safe to run again.
# Guide: https://github.com/DrewBrunning/mycorrhizal-crm/blob/main/docs/run-locally.md
set -eu

cd -- "$(dirname -- "$0")"

fail() {
  printf '%s\n' "$@" >&2
  exit 1
}

if ! docker info >/dev/null 2>&1; then
  fail "Docker is not running, or your user is not allowed to use it." \
    "Start Docker, or install it from https://docs.docker.com/get-started/get-docker/" \
    "and then run this again."
fi

if [ ! -e .env ]; then
  # A new key cannot read what the old one protected, so never replace a lost one.
  if docker volume inspect mycorrhizal-local_data >/dev/null 2>&1; then
    fail "There is already Mycorrhizal data on this computer, but no .env file in $(pwd)." \
      "The .env file holds the key for that data. Copy .env back from your backup" \
      "into this folder, then run this again."
  fi
  key="$(openssl rand -base64 32)" || fail "Could not create a key with openssl."
  [ -n "$key" ] || fail "Could not create a key with openssl."
  (umask 077 && printf 'JWT_SECRET_KEY=%s\n' "$key" >.env)
  echo "Created .env. Keep a copy of it with your backups."
fi

docker compose up -d --wait || fail "Mycorrhizal CRM did not start. See the messages above."

address="$(docker compose port mycorrhizal 8080)" || fail "Could not find the port the app is using."
url="http://localhost:${address##*:}"

echo "Mycorrhizal CRM is running at $url"
if [ "$(uname)" = Darwin ]; then
  opener=open
else
  opener=xdg-open
fi
"$opener" "$url" >/dev/null 2>&1 || echo "Could not open a browser. Open $url yourself."
