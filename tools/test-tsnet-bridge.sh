#!/usr/bin/env bash
# Materializes and tests the pinned tsnet bridge offline from GOMODCACHE.
set -euo pipefail
PROJECT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
# shellcheck source=tools/lib/linux-host.sh
source "$PROJECT_DIR/tools/lib/linux-host.sh"
mangossh_require_linux_x86_64
mangossh_require_commands chmod cp mktemp patch rm sha256sum
# shellcheck source=tools/lib/go-toolchain.sh
source "$PROJECT_DIR/tools/lib/go-toolchain.sh"
# shellcheck source=tools/lib/tsnet-version.sh
source "$PROJECT_DIR/tools/lib/tsnet-version.sh"

BRIDGE_DIR="$PROJECT_DIR/native/tsnetbridge"
GO_ROOT="${MANGOSSH_GO_ROOT:-$PROJECT_DIR/.tools/go/$MANGOSSH_GO_VERSION}"
GOMODCACHE="${MANGOSSH_GO_MOD_CACHE:-$PROJECT_DIR/.tools/go-mod-cache}"
PATCH_FILE="$PROJECT_DIR/$TSNET_PATCH_FILE"

mangossh_require_go "$GO_ROOT"
[[ -d "$GOMODCACHE" ]] || {
    printf 'Prepared Go module cache is required at %s (run tools/fetch-tsnet-deps.sh).\n' "$GOMODCACHE" >&2
    exit 1
}

export PATH="$GO_ROOT/bin:$PATH"
export GOTOOLCHAIN=local GOWORK=off GOPROXY=off GOSUMDB=off GOMODCACHE

work_dir="$(mktemp -d)"
trap 'rm -rf -- "$work_dir"' EXIT
cp "$BRIDGE_DIR"/*.go "$BRIDGE_DIR/go.mod" "$BRIDGE_DIR/go.sum" "$work_dir/"

cd "$work_dir"
go mod verify
go mod vendor
tailscale_dir="$work_dir/vendor/tailscale.com"
printf '%s  %s\n%s  %s\n' \
    "$TAILSCALE_TSNET_GO_SHA256" "$tailscale_dir/tsnet/tsnet.go" \
    "$TAILSCALE_SOCKS5_GO_SHA256" "$tailscale_dir/net/socks5/socks5.go" |
    sha256sum --check --status -
chmod -R u+w "$tailscale_dir"
patch --batch --fuzz=0 --forward -p1 -d "$tailscale_dir" -i "$PATCH_FILE"
printf '%s  %s\n%s  %s\n' \
    "$TAILSCALE_TSNET_PATCHED_SHA256" "$tailscale_dir/tsnet/tsnet.go" \
    "$TAILSCALE_SOCKS5_PATCHED_SHA256" "$tailscale_dir/net/socks5/socks5.go" |
    sha256sum --check --status -

go test -mod=vendor ./...
go test -mod=vendor -tags mangossh_versioncheck -ldflags "$TAILSCALE_LDFLAGS" ./...
