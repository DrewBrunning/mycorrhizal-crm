# Build stage
FROM --platform=$BUILDPLATFORM node:26-alpine@sha256:6bd9ab43c0ec0190ca7b2d193906cb8b7edf6e7f4afa43ddeccd6452710bffb5 AS builder

WORKDIR /app

# node:26-alpine no longer bundles Corepack/Yarn (Corepack was dropped from the
# default Node.js distribution), so the classic Yarn CLI has to be installed
# explicitly to honor yarn.lock (lockfile v1).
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
COPY package.json yarn.lock ./

# Install dependencies. The repo is yarn-only (yarn.lock is committed, no
# package-lock.json), so both the install and the build below are
# unconditional yarn. The previous `if [ -f yarn.lock ] ... else npm ...`
# fallbacks were dead code (yarn.lock is always in context), and OSSF
# Scorecard flagged the `npm install` branch as an unpinned npm command (#331).
RUN yarn install --frozen-lockfile

# Copy source code
COPY . .

# Build the app with the API URL injected at build time
ARG VITE_API_URL
ENV VITE_API_URL=${VITE_API_URL}

# Stale-client identity (issue #475): the web bundle is stamped with the
# release it was built from so a tab left open across a deploy can compare its
# own version against the server's /health contract and force a reload when it
# falls below the declared floor. docker-publish.yml passes APP_VERSION to
# every build context (the same arg the backend ldflags consume); it defaults
# to "dev" exactly like the backend buildinfo, which keeps an unstamped
# mechanism inert in practice (dev vs dev never compares). Unset leaves the
# mechanism disabled.
ARG APP_VERSION=dev
ARG VITE_APP_VERSION=${APP_VERSION}
ENV VITE_APP_VERSION=${VITE_APP_VERSION}

RUN yarn build

# Production stage - serve with unprivileged nginx
FROM nginxinc/nginx-unprivileged:1.31-alpine@sha256:b5047b9b76845eac124358373c6852377c52e4b05834a47647e955dd91cb8f1e

# The base image's own alpine 3.24.1 layer ships libssl3/libcrypto3 3.5.7-r0,
# which CVE-2026-14456 fixes in 3.5.8-r0 -- already present in this same
# pinned index (`apk policy libssl3` against this digest lists it from
# alpine/v3.24/main), so no base-image digest bump is needed. Caught by Trivy
# gating v0.6.1's release scan (exit-code: 1 on fixed CRITICAL/HIGH).
#
# `apk add` needs root; the base image's own final layer sets USER 101
# (nginx), which every RUN here would otherwise inherit. Switch to root only
# for the upgrade and back to 101 immediately after -- CMD must not run as
# root, which is the entire point of the "-unprivileged" base image. Numeric
# UIDs (not `root`/`nginx`) per hadolint DL3066 -- a named user may not
# resolve the same way on every host.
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
USER 0
# 2026-11-06 (alpine-pin-bump, automated): zlib 1.3.2-r1 -> 1.4-r0. Alpine pruned the old version from the index.
# 2026-11-19 (alpine-pin-bump, automated): libssl3 3.5.9-r0 -> 3.5.9-r1, libcrypto3 3.5.9-r0 -> 3.5.9-r1. Alpine pruned the old version from the index.
# 2026-12-01 (alpine-pin-bump, automated): libssl3 3.5.9-r1 -> 3.5.9-r2, libcrypto3 3.5.9-r1 -> 3.5.9-r2. Alpine pruned the old version from the index.
# 2026-12-01 (second bump): libssl3 3.5.9-r2 -> 3.5.10-r0, libcrypto3 3.5.9-r2 -> 3.5.10-r0. Alpine pruned 3.5.9-r2 within hours of the first bump (#3128, #3129).
# 2026-12-06 (issue #3328): busybox pinned explicitly, above the 1.37.0-r31 this
# Alpine base ships, for CVE-2026-140044 -- caught by the v1.8.1 publish scan on
# the all-in-one image, which ships the same package. r32 is in the same
# alpine/v3.24/main index and upgrades busybox, busybox-binsh and ssl_client.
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
RUN apk add --no-cache libssl3=3.5.10-r0 libcrypto3=3.5.10-r0 zlib=1.4-r0 \
    && case "$(apk --print-arch)" in x86_64) BUSYBOX_PIN=1.37.0-r35 ;; aarch64) BUSYBOX_PIN=1.37.0-r32 ;; *) echo "no busybox pin for $(apk --print-arch)" >&2; exit 1 ;; esac \
    && apk add --no-cache "busybox=${BUSYBOX_PIN}"
USER 101

# Copy custom nginx config
COPY nginx.conf /etc/nginx/conf.d/default.conf

# Map-tile origin for the CSP (issue #1286 follow-up). nginx's stock
# entrypoint runs /docker-entrypoint.d/*.sh before nginx starts; this one
# renders conf/csp_tile.inc from MAP_TILE_STYLE_URL (the same script as the
# all-in-one image). conf.d is the directory nginx-unprivileged leaves writable
# for the non-root user. Seeded with the default so a config parsed without
# the entrypoint still carries a real CSP.
ENV CSP_TILE_CONF_PATH=/etc/nginx/conf.d/csp_tile.inc
COPY --chmod=0755 --chown=101:0 docker/render-csp-tile.sh /docker-entrypoint.d/40-render-csp-tile.sh
COPY --chmod=0664 --chown=101:0 docker/csp_tile.inc.default /etc/nginx/conf.d/csp_tile.inc

# Copy built assets from builder
COPY --from=builder /app/build /usr/share/nginx/html

# nginx-unprivileged runs on port 8080 by default
EXPOSE 8080

# Issue #578: the split frontend image is a published artifact (docker-publish
# matrix) and must carry a HEALTHCHECK like the all-in-one does — trivy's
# DS-0026 flagged its absence once the misconfig gate hard-gated. Probes the
# SPA root (/) rather than /health, which proxies to the backend host and
# would 502 when the frontend runs standalone.
HEALTHCHECK --interval=30s --timeout=10s --start-period=10s --retries=3 \
    CMD ["wget", "--no-verbose", "--tries=1", "--spider", "http://127.0.0.1:8080/"]

# Start nginx
CMD ["nginx", "-g", "daemon off;"]
