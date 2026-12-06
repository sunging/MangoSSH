#!/usr/bin/env bash
# Shared contract for the preinstalled, pinned Linux Go toolchain.
_MANGOSSH_GO_LIB_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=tools/lib/toolchains.sh
source "$_MANGOSSH_GO_LIB_DIR/toolchains.sh"

## Validates without downloading or allowing Go's automatic toolchain selection.
mangossh_require_go() {
    local go_root="$1"
    local actual
    actual="$(GOTOOLCHAIN=local "$go_root/bin/go" version 2>/dev/null)" || actual=""
    if [[ "$actual" != "go version go${MANGOSSH_GO_VERSION} linux/amd64" ]]; then
        printf 'Go %s for linux/amd64 must be preinstalled at %s.\n' \
            "$MANGOSSH_GO_VERSION" "$go_root" >&2
        return 1
    fi
}
