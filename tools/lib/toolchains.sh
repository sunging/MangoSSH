#!/usr/bin/env bash
# Loads pinned toolchain and bridge constants from native/toolchains.json.

if [[ -z "${BASH_VERSION:-}" ]]; then
    printf 'Bash is required.\n' >&2
    return 1 2>/dev/null || exit 1
fi

_MANGOSSH_TOOLCHAINS_LIB_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
_MANGOSSH_TOOLCHAINS_ROOT="$(cd "$_MANGOSSH_TOOLCHAINS_LIB_DIR/../.." && pwd)"
_MANGOSSH_TOOLCHAINS_JSON="$_MANGOSSH_TOOLCHAINS_ROOT/native/toolchains.json"

if [[ ! -f "$_MANGOSSH_TOOLCHAINS_JSON" ]]; then
    printf 'Missing toolchain contract: %s\n' "$_MANGOSSH_TOOLCHAINS_JSON" >&2
    return 1 2>/dev/null || exit 1
fi

command -v python3 >/dev/null 2>&1 || {
    printf 'python3 is required to read %s\n' "$_MANGOSSH_TOOLCHAINS_JSON" >&2
    return 1 2>/dev/null || exit 1
}

eval "$(python3 - "$_MANGOSSH_TOOLCHAINS_JSON" <<'PY'
import json
import shlex
import sys

with open(sys.argv[1], encoding="utf-8") as stream:
    cfg = json.load(stream)

values = {
    "MANGOSSH_NDK_REVISION": str(cfg["ndk"]),
    "MANGOSSH_NDK_ARCHIVE": str(cfg["ndkArchive"]["name"]),
    "MANGOSSH_NDK_URL": str(cfg["ndkArchive"]["url"]),
    "MANGOSSH_NDK_SIZE": str(cfg["ndkArchive"]["size"]),
    "MANGOSSH_NDK_SHA1": str(cfg["ndkArchive"]["sha1"]),
    "MANGOSSH_CMAKE_VERSION": str(cfg["cmake"]),
    "MANGOSSH_ANDROID_API": str(cfg["androidApi"]),
    "MANGOSSH_JAVA_MAJOR": str(cfg["javaMajor"]),
    "MANGOSSH_SOURCE_DATE_EPOCH": str(cfg["sourceDateEpoch"]),
    "MANGOSSH_GO_VERSION": str(cfg["go"]["version"]),
    "MANGOSSH_GO_SHA256": str(cfg["go"]["linuxAmd64Sha256"]),
    "TAILSCALE_VERSION": str(cfg["tsnet"]["tailscaleVersion"]),
    "TAILSCALE_COMMIT": str(cfg["tsnet"]["tailscaleCommit"]),
    "GOMOBILE_VERSION": str(cfg["tsnet"]["gomobileVersion"]),
    "TSNET_PATCH_FILE": str(cfg["tsnet"]["patchFile"]),
    "TAILSCALE_TSNET_GO_SHA256": str(cfg["tsnet"]["hashes"]["tsnetGoUpstream"]),
    "TAILSCALE_SOCKS5_GO_SHA256": str(cfg["tsnet"]["hashes"]["socks5GoUpstream"]),
    "TAILSCALE_TSNET_PATCHED_SHA256": str(cfg["tsnet"]["hashes"]["tsnetGoPatched"]),
    "TAILSCALE_SOCKS5_PATCHED_SHA256": str(cfg["tsnet"]["hashes"]["socks5GoPatched"]),
}
for key, val in values.items():
    print(f"{key}={shlex.quote(val)}")
PY
)"
