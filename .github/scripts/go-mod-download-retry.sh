#!/usr/bin/env bash
# Warm the Go module cache through the proxy with a bounded retry.
#
# Issue #3334/#3336: a nightly run can land on a cold setup-go cache and, at
# the same time, hit a transient proxy.golang.org stream error ("stream ID 53;
# INTERNAL_ERROR; received from peer"). The build/test step then fails before
# any code under test runs. This is the same network-only step unit-tests.yml
# retries (issue #1551); centralising it here keeps the nightly workflows from
# each spelling out the loop.
#
# Only module download is retried. A build or test failure is deterministic
# and must still fail on the first attempt (zero-retry nightly tier).
set -euo pipefail

attempts="${GO_MOD_DOWNLOAD_ATTEMPTS:-3}"
delay="${GO_MOD_DOWNLOAD_DELAY_SECONDS:-10}"

if ! [[ "$attempts" =~ ^[1-9][0-9]*$ ]]; then
  echo "::error::GO_MOD_DOWNLOAD_ATTEMPTS must be a positive integer, got '${attempts}'."
  exit 2
fi
if ! [[ "$delay" =~ ^[0-9]+$ ]]; then
  echo "::error::GO_MOD_DOWNLOAD_DELAY_SECONDS must be a non-negative integer, got '${delay}'."
  exit 2
fi

for ((attempt = 1; attempt <= attempts; attempt++)); do
  if go mod download; then
    exit 0
  fi
  if ((attempt == attempts)); then
    echo "::error::go mod download failed after ${attempts} attempt(s)."
    exit 1
  fi
  echo "::warning::go mod download attempt ${attempt} failed; retrying in ${delay}s."
  sleep "$delay"
done
