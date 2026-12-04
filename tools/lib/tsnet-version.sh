#!/usr/bin/env bash
# Shared, reproducible identity for the embedded Tailscale release.
TAILSCALE_VERSION="v1.106.3"
TAILSCALE_COMMIT="7e9999a533f50c39f18919e1879bc48cd963036c"
TAILSCALE_LDFLAGS="-X tailscale.com/version.longStamp=${TAILSCALE_VERSION#v} -X tailscale.com/version.shortStamp=${TAILSCALE_VERSION#v} -X tailscale.com/version.gitCommitStamp=$TAILSCALE_COMMIT"
