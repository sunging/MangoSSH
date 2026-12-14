#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Fetches the pinned Linux-host Android NDK. The toolchain remains in .tools
# (which is ignored), so it neither modifies the Android SDK nor becomes part
# of a source commit.

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
PROJECT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
# shellcheck source=tools/lib/linux-host.sh
source "$PROJECT_DIR/tools/lib/linux-host.sh"
# shellcheck source=tools/lib/toolchains.sh
source "$PROJECT_DIR/tools/lib/toolchains.sh"
mangossh_require_linux_x86_64
mangossh_require_commands curl cut head mkdir mv rm sha1sum stat unzip
NDK_REVISION="$MANGOSSH_NDK_REVISION"
NDK_ARCHIVE="$MANGOSSH_NDK_ARCHIVE"
NDK_URL="$MANGOSSH_NDK_URL"
NDK_SIZE="$MANGOSSH_NDK_SIZE"
NDK_SHA1="$MANGOSSH_NDK_SHA1"
TOOLS_DIR="${TOOLS_DIR:-$PROJECT_DIR/.tools}"
# A caller can retain the large archive separately from the extracted
# toolchain by overriding NDK_ARCHIVE_PATH and TOOLS_DIR.
ARCHIVE_PATH="${NDK_ARCHIVE_PATH:-$TOOLS_DIR/$NDK_ARCHIVE}"
TARGET_DIR="$TOOLS_DIR/android-ndk-linux/$NDK_REVISION"
EXTRACTED_DIR="$(dirname "$TARGET_DIR")/android-ndk-r27d"

if [[ -x "$TARGET_DIR/toolchains/llvm/prebuilt/linux-x86_64/bin/clang" ]]; then
    printf '%s\n' "$TARGET_DIR"
    exit 0
fi

mkdir -p "$TOOLS_DIR" "$(dirname "$TARGET_DIR")" "$(dirname "$ARCHIVE_PATH")"

archive_is_valid() {
    [[ -f "$1" ]] &&
        [[ "$(stat -c '%s' "$1")" == "$NDK_SIZE" ]] &&
        [[ "$(sha1sum "$1" | cut -d ' ' -f 1)" == "$NDK_SHA1" ]]
}

PARTIAL_PATH="$ARCHIVE_PATH.partial"
if ! archive_is_valid "$ARCHIVE_PATH"; then
    if [[ -f "$ARCHIVE_PATH" && ! -f "$PARTIAL_PATH" ]]; then
        mv "$ARCHIVE_PATH" "$PARTIAL_PATH"
    fi
    # Some HTTP retries can append a repeated final range. Preserve the valid
    # prefix when that happens, but accept it only after the pinned checksum
    # succeeds.
    if [[ -f "$PARTIAL_PATH" ]] &&
        (( "$(stat -c '%s' "$PARTIAL_PATH")" > NDK_SIZE )); then
        head -c "$NDK_SIZE" "$PARTIAL_PATH" > "$PARTIAL_PATH.trimmed"
        mv "$PARTIAL_PATH.trimmed" "$PARTIAL_PATH"
    fi
    if ! archive_is_valid "$PARTIAL_PATH"; then
        curl --continue-at - --fail --location --retry 3 \
            --output "$PARTIAL_PATH" "$NDK_URL"
    fi
    archive_is_valid "$PARTIAL_PATH" || {
        printf 'NDK archive checksum or size mismatch.\n' >&2
        exit 1
    }
    mv "$PARTIAL_PATH" "$ARCHIVE_PATH"
fi
rm -rf "$TARGET_DIR" "$EXTRACTED_DIR"
unzip -q "$ARCHIVE_PATH" -d "$(dirname "$TARGET_DIR")"
mv "$EXTRACTED_DIR" "$TARGET_DIR"
printf '%s\n' "$TARGET_DIR"
