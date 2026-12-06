#!/usr/bin/env bash
# Downloads and cryptographically verifies Go module dependencies for tsnetbridge.
set -euo pipefail

PROJECT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=tools/lib/linux-host.sh
source "$PROJECT_DIR/tools/lib/linux-host.sh"
mangossh_require_linux_x86_64
mangossh_require_commands bash grep mkdir
# shellcheck source=tools/lib/go-toolchain.sh
source "$PROJECT_DIR/tools/lib/go-toolchain.sh"
# shellcheck source=tools/lib/tsnet-version.sh
source "$PROJECT_DIR/tools/lib/tsnet-version.sh"

BRIDGE_DIR="$PROJECT_DIR/native/tsnetbridge"
TOOLS_DIR="$PROJECT_DIR/.tools"
GO_ROOT="${MANGOSSH_GO_ROOT:-${GOROOT:-$TOOLS_DIR/go/$MANGOSSH_GO_VERSION}}"
GOMODCACHE="${MANGOSSH_GO_MOD_CACHE:-$TOOLS_DIR/go-mod-cache}"

mangossh_require_go "$GO_ROOT"

grep -Eq "^[[:space:]]*(require[[:space:]]+)?tailscale\.com[[:space:]]+${TAILSCALE_VERSION}([[:space:]]|$)" \
    "$BRIDGE_DIR/go.mod" || {
    printf 'native/tsnetbridge/go.mod does not pin tailscale.com %s.\n' "$TAILSCALE_VERSION" >&2
    exit 1
}
grep -Eq "^[[:space:]]*golang\.org/x/mobile[[:space:]]+${GOMOBILE_VERSION}([[:space:]]|$)" \
    "$BRIDGE_DIR/go.mod" || {
    printf 'native/tsnetbridge/go.mod does not pin golang.org/x/mobile %s.\n' "$GOMOBILE_VERSION" >&2
    exit 1
}

export PATH="$GO_ROOT/bin:$PATH"
export GOWORK=off
export GOTOOLCHAIN=local
export GOMODCACHE

mkdir -p "$GOMODCACHE"
pushd "$BRIDGE_DIR" >/dev/null
if [[ "${MANGOSSH_OFFLINE_BUILD:-0}" != "1" ]]; then
    downloaded=0
    for attempt in 1 2 3; do
        if go mod download; then
            downloaded=1
            break
        fi
        if ((attempt < 3)); then
            printf 'Retrying go mod download (%d/3)\n' "$((attempt + 1))" >&2
            sleep "$((attempt * 2))"
        fi
    done
    [[ "$downloaded" == 1 ]] || {
        printf 'Failed to download Go module dependencies after 3 attempts.\n' >&2
        exit 1
    }
fi
export GOPROXY=off GOSUMDB=off
go mod verify
go list -deps ./... >/dev/null
go tool -n gomobile >/dev/null
go tool -n gobind >/dev/null
popd >/dev/null
printf 'Verified Go module cache for tsnetbridge at %s\n' "$GOMODCACHE"
