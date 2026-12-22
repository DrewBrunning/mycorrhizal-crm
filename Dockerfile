# Mycorrhizal CRM - All-in-one image
#
# Bundles React frontend and the Go backend into a single container, served by nginx
#
# Build context is the repository root:
#   docker build -t mycorrhizal-crm .

# =============================================================================
# Stage 1: Build Go backend (cross-compiled, CGO disabled - pure-Go SQLite)
# =============================================================================
FROM --platform=$BUILDPLATFORM golang:1.27.5-alpine@sha256:373193bcdbf03ded14f4fce730caddd5fd877bebf719d7829c50a75589e45c8d AS backend-builder

ARG TARGETOS
ARG TARGETARCH

WORKDIR /app

# Copy go mod files first for better caching
COPY backend/go.mod backend/go.sum ./
# Retry the module download: proxy.golang.org intermittently drops the
# connection mid-stream and `go mod download` fails hard on it (a nightly
# Docker-build flake, issue #1461). One transient stream error must not fail
# the whole image build; the retries reuse whatever was already fetched.
RUN go mod download || (sleep 5 && go mod download) || (sleep 15 && go mod download)

# Copy backend source code
COPY backend/ .

# Version stamping. Passed as build args so the image records which source it
# was built from -- /health serves these, and they are what ties a user's bug
# report to a specific binary. Without them the binary reports "dev".
ARG APP_VERSION=dev
ARG APP_COMMIT=""
ARG APP_BUILD_DATE=""

# Build the application (glebarez/sqlite is pure Go (no CGO, i.e. without QEMU).
# -trimpath drops the builder's absolute paths (/app/...) and -buildvcs=false
# keeps VCS state out of the binary, so two builds on different machines produce
# a byte-identical result -- the commit is carried by the -X ldflag, not the
# embedded VCS stamp (REL-04, issue #448; docs/security/reproducible-builds.md).
# SOURCE_DATE_EPOCH, passed by the release build, is honoured for any embedded
# timestamp.
RUN CGO_ENABLED=0 GOOS=${TARGETOS} GOARCH=${TARGETARCH} go build \
    -trimpath -buildvcs=false \
    -ldflags "-X mycorrhizal/buildinfo.Version=${APP_VERSION} \
              -X mycorrhizal/buildinfo.Commit=${APP_COMMIT} \
              -X mycorrhizal/buildinfo.BuildDate=${APP_BUILD_DATE}" \
    -o mycorrhizal .

# =============================================================================
# Stage 2: Build React frontend (same-origin API, served by nginx)
# =============================================================================
# frontend/package.json's engines.node is >=24.15.0 (jsdom@30 and
# license-checker-rseidelsohn@5). Pinned explicitly, not floating on
# node:lts-alpine the way frontend/Dockerfile (the split image) does -- this
# repo prefers an explicit, reproducible pin over a floating tag (see the Go
# toolchain note in backend/AGENTS.md). frontend/Dockerfile didn't need this change:
# lts-alpine already resolves to a Node 24 at or past the floor.
FROM --platform=$BUILDPLATFORM node:26-alpine@sha256:6bd9ab43c0ec0190ca7b2d193906cb8b7edf6e7f4afa43ddeccd6452710bffb5 AS frontend-builder

WORKDIR /app

# Node no longer bundles Corepack (and therefore the `yarn` shim) as of v26 --
# confirmed empirically: present on node:25-alpine, gone on node:26-alpine.
# Install yarn explicitly so a future Node bump doesn't silently break this
# build the way #297 (node:22-alpine -> node:26-alpine) did (exit 127, "yarn:
# not found").
#
# A plain `npm install -g yarn@<version>` is a semver pin, not a hash pin --
# OSSF Scorecard's Pinned-Dependencies check only credits `npm ci` or a
# git+https URL pinned to a 40-char commit SHA, and yarnpkg/yarn's git tags
# don't include the built lib/ directory (it's produced by `gulp build`,
# gitignored, only shipped in the published npm tarball), so a git-SHA
# install doesn't actually work. Download the exact release tarball instead
# and verify it against its published sha512 (cross-checked against the
# registry's `dist.integrity` for yarn@1.22.22) before installing.
RUN wget -q https://registry.npmjs.org/yarn/-/yarn-1.22.22.tgz -O /tmp/yarn.tgz && \
    printf '%s  /tmp/yarn.tgz\n' "a6b2f7906b721bba3d67d4aff083df04dad64c399707841b7acf00f6b133b7ac24255f2652fa22ae3534329dc6180534e98d17432037ff6fd140556e2bb3137e" > /tmp/yarn.sha512 && \
    sha512sum -c /tmp/yarn.sha512 && \
    npm install -g /tmp/yarn.tgz && \
    rm /tmp/yarn.tgz /tmp/yarn.sha512

# Copy package files first for better caching
COPY frontend/package.json frontend/yarn.lock ./

# Install dependencies. The repo is yarn-only (yarn.lock is committed, no
# package-lock.json), so both the install and the build below are
# unconditional yarn. The previous `if [ -f yarn.lock ] ... else npm ...`
# fallbacks were dead code (yarn.lock is always in context), and OSSF
# Scorecard flagged the `npm install` branch as an unpinned npm command (#331).
RUN yarn install --frozen-lockfile

# Copy frontend source code
COPY frontend/ .

# API is served from the same origin; nginx proxies /api to the backend.
# Must stay empty so the bundle uses relative URLs
ENV VITE_API_URL=""

# Stale-client identity (issue #475): stamp the web bundle with the same
# release this image is (APP_VERSION is passed to the build for the backend
# ldflags; ARG scope is per-stage so it is redeclared here), so a tab left
# open across a deploy can compare its own version against the server's
# /health contract. Defaults to "dev" like the backend buildinfo, which keeps
# an unstamped build inert in practice (dev vs dev never compares).
ARG APP_VERSION=dev
ARG VITE_APP_VERSION=${APP_VERSION}
ENV VITE_APP_VERSION=${VITE_APP_VERSION}

RUN yarn build

# =============================================================================
# Stage 3: Runtime - nginx + Go backend under supervisord
# =============================================================================
FROM alpine:3.24@sha256:f59abe656b692d901e184be3445e084786602108599d2a51d229c0f5a48c71bf

# Runtime dependencies. shadow provides usermod/groupmod for PUID/PGID remap.
# No sqlite package needed - the backend uses a pure-Go SQLite driver.
# Versions pinned (hadolint DL3018) against the alpine:3.24 index.
#
# The trailing `find ... chmod a-s` strips setuid/setgid bits (CIS 4.8,
# enforced by docker/cis-hardening.sh). `shadow` is installed only for
# usermod/groupmod (the PUID/PGID remap in docker/entrypoint.sh), but it drags
# in setuid-root helpers — passwd, chsh, chfn, chage, expiry, gpasswd, and
# setgid unix_chkpwd — that this image never calls. They are
# privilege-escalation surface for no benefit, so disarm them in place with the
# CIS-recommended remediation rather than hand-listing the seven names (which
# would silently miss any setuid binary a future apk bump adds).
#
# libssl3/libcrypto3 pinned explicitly, above what the base image ships
# (3.5.7-r0), to pull in the CVE-2026-14456 fix (3.5.8-r0) already present in
# this same pinned index -- caught by Trivy gating v0.6.1's release scan
# (exit-code: 1 on fixed CRITICAL/HIGH). No base-image digest bump needed;
# `apk policy libssl3` against this exact digest already lists 3.5.8-r0 from
# alpine/v3.24/main.
#
# `rm -f /var/log/apk.log` is a reproducibility fix (REL-04, issue #448): apk
# stamps the wall-clock time it ran into the first line of that log
# ("Running `apk add ...` at 2026-09-10 19:17:50"), and BuildKit's
# rewrite-timestamp only normalises file mtimes, not file *contents* -- so the
# log body alone made this layer's digest differ between two otherwise
# byte-identical builds. The log has no value in an immutable image; drop it.
#
# 2026-09-30: bumped 3.5.8-r0 -> 3.5.9-r0. Alpine published 3.5.9-r0 to
# alpine/v3.24/main and pruned 3.5.8-r0 from the index, so the old pin became
# unsatisfiable (`apk add` exit 3) -- the same pruned-pin class as #1062/#1131.
# 2026-10-14 (issue #1703): zlib pinned explicitly, above the 1.3.2-r0 the
# base image ships, for CVE-2026-85091 (heap overflow, fixed 1.3.2-r1) -- caught
# by the v1.4.2 publish scan. The pinned alpine:3.24 digest is still the
# current one and still carries r0, so no digest bump helps; r1 is in the same
# alpine/v3.24/main index. Exact pin, like the rest of this list (DL3018); if
# Alpine prunes 1.3.2-r1 the build fails loudly and the pin is bumped, as with
# libssl3 above (#1062/#1131).
# 2026-10-20: bumped ca-certificates 20260909-r0 -> 20261020-r0. Alpine
# published 20261020-r0 and pruned the old one from alpine/v3.24/main, so the
# old pin became unsatisfiable (`apk add`: "breaks: world[...]") -- the same
# pruned-pin class as libssl3 above.
# 2026-10-22: bumped nginx 1.30.4-r1 -> 1.30.6-r0 for the same reason. Alpine
# published 1.30.6-r0 and pruned 1.30.4-r1 from alpine/v3.24/{main,community}
# on both x86_64 and aarch64, so every image build failed with
# "nginx-1.30.6-r0: breaks: world[nginx=1.30.4-r1]".
# 2026-11-04: bumped tzdata 2026e-r0 -> 2026f-r0. Alpine published 2026f-r0 and
# pruned 2026e-r0 from alpine/v3.24/main, so the old pin became unsatisfiable
# ("tzdata-2026f-r0: breaks: world[tzdata=2026e-r0]") -- the same pruned-pin
# class as libssl3 above.
# 2026-11-06 (alpine-pin-bump, automated): zlib 1.3.2-r1 -> 1.4-r0. Alpine pruned the old version from the index.
# 2026-11-18 (alpine-pin-bump, automated): nginx 1.30.6-r0 -> 1.30.7-r0. Alpine pruned the old version from the index.
# 2026-11-19 (alpine-pin-bump, automated): libssl3 3.5.9-r0 -> 3.5.9-r1, libcrypto3 3.5.9-r0 -> 3.5.9-r1. Alpine pruned the old version from the index.
# 2026-11-23 (alpine-pin-bump, automated): shadow 4.18.0-r1 -> 4.20.4-r0. Alpine pruned the old version from the index.
# 2026-11-25: nginx 1.30.7-r0 -> 1.30.8-r0. Alpine pruned the old version from the index ("nginx-1.30.8-r0: breaks: world[nginx=1.30.7-r0]").
# 2026-12-01 (alpine-pin-bump, automated): nginx 1.30.8-r0 -> 1.30.8-r1, libssl3 3.5.9-r1 -> 3.5.9-r2, libcrypto3 3.5.9-r1 -> 3.5.9-r2. Alpine pruned the old version from the index.
# 2026-12-01 (second bump): libssl3 3.5.9-r2 -> 3.5.10-r0, libcrypto3 3.5.9-r2 -> 3.5.10-r0. Alpine pruned 3.5.9-r2 within hours of the first bump (#3128, #3129).
# 2026-12-06 (alpine-pin-bump, automated): nginx 1.30.8-r1 -> 1.30.8-r2. Alpine pruned the old version from the index.
# 2026-12-06 (issue #3328): busybox pinned explicitly, above the 1.37.0-r31 the
# base image ships, for CVE-2026-140044 -- caught by the v1.8.1 publish scan
# (exit-code: 1 on fixed CRITICAL/HIGH). r32 is in the same alpine/v3.24/main
# index and upgrades busybox, busybox-binsh and ssl_client together. Exact pin,
# like the rest of this list (DL3018); if Alpine prunes r32 the build fails
# loudly and the pin is bumped, as with libssl3 above (#1062/#1131).
# 2026-12-10 (alpine-pin-bump, automated): nginx 1.30.8-r2 -> 1.30.9-r0. Alpine pruned the old version from the index.
# 2026-12-16 (alpine-pin-bump, automated): busybox 1.37.0-r32 -> 1.37.0-r34. Alpine pruned the old version from the index.
# 2026-12-17: x86_64 pin r34 -> r35 (Alpine pruned r34).
# 2026-12-16 (v1.9.0 cut): busybox pinned per architecture. Alpine's aarch64
# v3.24 builder stalled on 2026-12-15 (its index last changed 12:50 UTC), so
# x86_64 has only 1.37.0-r35 (was r34) and aarch64 only 1.37.0-r32 and no single pin
# installs on both ("busybox-1.37.0-r31: breaks: world[busybox=1.37.0-r34]" on
# linux/arm64). Both revisions carry the CVE-2026-140044 fix. `apk --print-arch`
# works under any builder and QEMU; an unknown arch fails the build. Collapse
# back to one pin in the main list once aarch64 publishes r34. The variable is
# upper-case so alpine-pin-bump.sh does not read it as a package pin.
# 2026-12-17: x86_64 busybox 1.37.0-r34 -> 1.37.0-r35 (Alpine pruned r34); aarch64
# still has only 1.37.0-r32. alpine-pin-bump.sh cannot see this pin, so bump it by hand.
RUN apk add --no-cache \
    ca-certificates=20261020-r0 \
    tzdata=2026f-r0 \
    nginx=1.30.9-r0 \
    supervisor=4.3.0-r1 \
    shadow=4.20.4-r0 \
    libc6-compat=1.1.0-r4 \
    libssl3=3.5.10-r0 \
    libcrypto3=3.5.10-r0 \
    zlib=1.4-r0 \
    && case "$(apk --print-arch)" in x86_64) BUSYBOX_PIN=1.37.0-r35 ;; aarch64) BUSYBOX_PIN=1.37.0-r32 ;; *) echo "no busybox pin for $(apk --print-arch)" >&2; exit 1 ;; esac \
    && apk add --no-cache "busybox=${BUSYBOX_PIN}" \
    && rm -f /var/log/apk.log \
    && find / -xdev -type f \( -perm -4000 -o -perm -2000 \) -exec chmod a-s {} +

WORKDIR /app

# Non-root user the backend process runs as
RUN addgroup -g 1001 -S appgroup && adduser -u 1001 -S appuser -G appgroup

# Runtime directories. /app/static itself is owned by appuser because the
# backend creates its default IMAGES_DIR (/app/static/images) beside the photo
# directory on first upload (ADR 0040, issue #3956).
RUN mkdir -p /app/data /app/static/photos /app/static/attachments /app/static/images /var/log/supervisor /run/nginx && \
    chown -R appuser:appgroup /app/data /app/static

# Copy Go binary and static assets from the backend builder
COPY --from=backend-builder /app/mycorrhizal /app/mycorrhizal
COPY --from=backend-builder /app/static/styles.css /app/static/

# Copy frontend build to nginx html directory
COPY --from=frontend-builder /app/build /usr/share/nginx/html

# Issue #1880: attribution owed by the permissively licensed Go and npm
# dependencies this image distributes, including the Go standard library.
# THIRD_PARTY_SOURCES.md carries the bundled icon/font notices and the full SIL
# OFL texts. Both are kept in the image (and served over HTTP) so an operator
# can retrieve them without the source tree. The notices file is generated by
# backend/cmd/gennotices and drift-gated in CI.
COPY THIRD_PARTY_NOTICES.md /app/THIRD_PARTY_NOTICES.md
COPY THIRD_PARTY_NOTICES.md /usr/share/nginx/html/third-party-notices.txt
COPY THIRD_PARTY_SOURCES.md /app/THIRD_PARTY_SOURCES.md
COPY THIRD_PARTY_SOURCES.md /usr/share/nginx/html/third-party-sources.txt

# Configuration files
COPY docker/nginx.conf /etc/nginx/http.d/default.conf
COPY docker/supervisord.conf /etc/supervisor/conf.d/supervisord.conf
COPY docker/entrypoint.sh /app/entrypoint.sh
# Shared with the split frontend image (frontend/Dockerfile): renders the
# map-tile origin into the SPA CSP from MAP_TILE_STYLE_URL.
COPY frontend/docker/render-csp-tile.sh /app/render-csp-tile.sh

# docker/nginx.conf includes /etc/nginx/hsts.conf in every add_header block; it
# is (re)written by docker/entrypoint.sh at startup based on COOKIE_SECURE, but
# it must exist here too so the shipped nginx config is valid standalone.
#
# /etc/nginx/csp_tile.conf (the map-tile origin interpolated into the SPA CSP)
# is likewise (re)written by the entrypoint from MAP_TILE_STYLE_URL. Seeded
# here with the OpenFreeMap default so a config parsed without the entrypoint
# still carries a real CSP rather than an empty (no-CSP) include.
# The dollar is escaped so the rendered line carries a literal
# $csp_tile_origin for nginx to interpolate per request, not the (empty)
# build-time shell value.
RUN chmod +x /app/entrypoint.sh /app/render-csp-tile.sh && \
    : > /etc/nginx/hsts.conf && \
    printf "set \$csp_tile_origin \"https://tiles.openfreemap.org\";\n" > /etc/nginx/csp_tile.conf

# Default environment
# PORT is the backend's internal bind port - nginx listens on 8080 (below) and
# proxies to it, so it must not collide with nginx's own port.
ENV PORT=8081
ENV SQLITE_DB_PATH=/app/data/mycorrhizal.db
ENV PROFILE_PHOTO_DIR=/app/static/photos
ENV ATTACHMENTS_DIR=/app/static/attachments
ENV GIN_MODE=release

# nginx listens on 8080 (no root needed to bind)
EXPOSE 8080

# Health check hits nginx, which proxies to the backend. It probes
# /health/live (liveness, issue #421) — is the process up — NOT /health (deep
# check) or /health/ready: a restart policy must not cycle the container just
# because an optional integration is unreachable or migrations are mid-run.
# JSON-array form (hadolint DL3025): wget --spider already exits non-zero on
# failure, so the shell form's `|| exit 1` was redundant.
HEALTHCHECK --interval=30s --timeout=10s --start-period=10s --retries=3 \
    CMD ["wget", "--no-verbose", "--tries=1", "--spider", "http://127.0.0.1:8080/health/live"]

# Entrypoint remaps PUID/PGID + chowns data dirs, then launches supervisord
ENTRYPOINT ["/app/entrypoint.sh"]
CMD ["supervisord", "-c", "/etc/supervisor/conf.d/supervisord.conf"]
