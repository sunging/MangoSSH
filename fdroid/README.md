# F-Droid distribution

MangoSSH is published on
[F-Droid](https://f-droid.org/packages/website.sung.mangossh/). The
authoritative build recipe
([`metadata/website.sung.mangossh.yml`](https://gitlab.com/fdroid/fdroiddata/-/blob/master/metadata/website.sung.mangossh.yml))
and srclib definitions are maintained in
[fdroiddata](https://gitlab.com/fdroid/fdroiddata), not duplicated in this
application repository. The old submission bundle was removed to avoid stale
copies.

This repository still owns the inputs used by that recipe:

- `app/src/fdroid/`: the distribution-specific source and manifest.
- `tools/*fdroid*`: source fetching, verification, native build, and APK audit
  scripts, including the pinned `tools/fdroid-sources.lock`.
- `fastlane/metadata/android/`: localized descriptions and release notes.

## Build entries from 0.11.0

Keep the published recipes unchanged. Use JDK 17, NDK r27d, SDK CMake
3.22.1, Build Tools 36.0.0, and SDK platforms `android-37.1` (Gradle) and
`android-26` (Go bridge). Link the locked zlib, protobuf (with recursive
submodules), ncurses (`mirror/ncurses` 6.4) and nettle srclibs under
`.fdroid/sources/`. Gradle and the Mosh verifier use this directory by default.

The tsnet bridge now generates its vendor tree in a build directory. Drop
the two `native/tsnetbridge/vendor/` scan exceptions for new entries. In
`build`, after returning to the repository root and building Go from the
`go@go1.27.4` srclib, populate the module cache while network access is
available. The following excerpt shows the remaining scan exceptions and
the last steps before F-Droid runs Gradle.

```yaml
    scanignore:
      - third_party/mosh4android/src/fuzz/terminal_corpus
      - third_party/mosh4android/src/fuzz/terminal_parser_corpus
    build:
      # ... keep the pkgconf and Go builds and Mosh source links ...
      - mkdir -p .tools/go
      - ln -s $$go$$ .tools/go/1.27.4
      - bash tools/fetch-tsnet-deps.sh
      - python3 tools/native/build.py verify-sources
    ndk: r27d
    gradleprops:
      - mangosshOfflineBuild=true
```

`fetch-tsnet-deps.sh` uses `native/tsnetbridge/go.mod` and `go.sum` to
populate `.tools/go-mod-cache`, then verifies the cache with Go network
access disabled. `verify-sources` checks Mosh and its dependencies separately.

## Local offline build

On Linux x86_64, follow [Prepare inputs](../docs/building.md#prepare-inputs-network-enabled)
and cache the Gradle distribution and Maven dependencies before disconnecting.
Keep the prepared Go cache and set `MANGOSSH_MOSH_DEPS_DIR` for the local
wrapper. Leave release signing variables unset. From the repository root,
recheck the Go cache without downloading modules and build the unsigned APK.

```sh
export MANGOSSH_MOSH_DEPS_DIR="$PWD/.fdroid/sources"
MANGOSSH_OFFLINE_BUILD=1 bash tools/fetch-tsnet-deps.sh
bash tools/build-fdroid-release.sh
```

The ignored `.fdroid/` directory (with a leading dot) is a local workspace for
source downloads, fdroiddata checkouts, validation environments, and release
artifacts. It is separate from this documentation directory and is not a
second authoritative recipe. Check for uncommitted or unpushed work in any
nested checkout before cleaning it; removing cached sources also means they
must be fetched again for a local source build.
