#!/usr/bin/env bash
# Shared, reproducible identity for the embedded Tailscale release.
_MANGOSSH_TSNET_LIB_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=tools/lib/toolchains.sh
source "$_MANGOSSH_TSNET_LIB_DIR/toolchains.sh"
TAILSCALE_LDFLAGS="-X tailscale.com/version.longStamp=${TAILSCALE_VERSION#v} -X tailscale.com/version.shortStamp=${TAILSCALE_VERSION#v} -X tailscale.com/version.gitCommitStamp=$TAILSCALE_COMMIT"
