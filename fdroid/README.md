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

For new build entries from this revision, provision the SDK platforms
`android-37.1` for Gradle and `android-26` for the native Go bridge, and
prepare Go 1.27.4. External srclibs must match `tools/fdroid-sources.lock`.
Use the existing `ncurses` srclib from `mirror/ncurses` at the locked 6.4 commit.
Set `MANGOSSH_MOSH_DEPS_DIR` to that directory before the offline Gradle
build.

Because `native/tsnetbridge/vendor/` is no longer committed in the repository,
new `fdroiddata` build entries no longer need `scanignore` entries for
`native/tsnetbridge/vendor/**/*.gz` and instead populate `.tools/go-mod-cache`
during `build:` before `verify-sources`:

```yaml
    scanignore:
      - third_party/mosh4android/src/fuzz/terminal_corpus
      - third_party/mosh4android/src/fuzz/terminal_parser_corpus
    build:
      # ... after preparing $$go$$ in .tools/go/<version> ...
      - bash tools/fetch-tsnet-deps.sh
      - python3 tools/native/build.py verify-sources
```

The ignored `.fdroid/` directory (with a leading dot) is a local workspace for
source downloads, fdroiddata checkouts, validation environments, and release
artifacts. It is separate from this documentation directory and is not a
second authoritative recipe. Check for uncommitted or unpushed work in any
nested checkout before cleaning it; removing cached sources also means they
must be fetched again for a local source build.
