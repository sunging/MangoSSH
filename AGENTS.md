# MangoSSH contributor guide

## Project contract

- The Android application ID and Kotlin namespace are `website.sung.mangossh`.
  Keep the Compose UI usable on phones and tablets.
- Treat SSH profiles, private keys, WebDAV credentials, passphrases, OTP answers,
  host fingerprints, Mosh session keys and tsnet identities as secrets. Keep
  real data out of logs, diagnostics, screenshots, commits and test fixtures.
- Trace a bug to the layer that owns the behavior. Add a regression test
  where practical. For session changes, cover failure, cancellation and
  reconnect as well as the successful path.

## Architecture

App packages below are relative to `app/src/main/java/website/sung/mangossh/`.
Check `app/src/github` and `app/src/fdroid` for distribution-specific behavior.

- **Storage and trust** — `domain` holds protocol-neutral models, `data/vault`
  owns encrypted storage and portable codecs, `data/keys` manages keys, and
  `security` handles app lock. `data/sync` sends already-encrypted archives
  over HTTPS. Preserve [backup compatibility](docs/backup-and-restore.md)
  and require separate confirmation to replace trusted hosts on restore.
- **Sessions** — `session` owns SSH/Mosh connections, terminal I/O, forwarding,
  file transfers and foreground lifetime. Trace SSH protocol behavior into
  `third_party/cbssh`. For [embedded Tailscale](docs/embedded-tsnet.md), follow
  `session/tsnet` through `native/tsnetbridge-api` to `native/tsnetbridge`.
  Keep node state out of backups and WebDAV.
- **Terminal** — `presentation` owns Compose screens and view models.
  Trace gestures, IME and shortcuts from `TerminalSessionScreen.kt` into
  `third_party/termlib` for input encoding, emulation and rendering.

## Kotlin and Compose

- Prefer immutable UI state and suspend functions. Keep blocking I/O off the
  main dispatcher. Never run network, disk, cryptography or subprocess work
  in a composable.
- Add KDoc for public classes and functions, security boundaries, protocol
  parsers and non-obvious lifecycle code. Explain intent and invariants.
- Use `android.util.Log` only through `core/MangoLog.kt` with fixed events
  and sanitized error categories. Omit exception messages, credentials,
  commands, remote banners, user-selected paths and cryptographic material.
- Put new platform and session text in Android resources. Match translatable
  names and placeholders in `values` (English) and `values-zh-rCN`. Run
  `StringResourcesContractTest`, which also checks for Chinese literals in
  main Kotlin sources. Preserve user-provided text verbatim.

## Native code and dependencies

- Use the pinned Mosh submodule and Gradle native graph. PTY and termlib use
  `externalNativeBuild`. Mosh and tsnet use offline adapters in `build-logic`
  and `tools/native`. Keep generated binaries in build directories.
- Preserve Mosh source, commit identity, GPL-3.0-or-later license, build
  instructions and notices. Package terminfo and the GPL text. Releases
  require locked sources and all four ABIs.
- A Mosh profile must run the bundled native client through the PTY bridge
  or report a clear error. Never fall back to SSH. Pass arguments and
  environment directly. Never interpolate profile data into shell commands
  or log `MOSH_KEY`. The bridge owns child cleanup, resize signals and file
  descriptors. Close descriptors on every failure path.
- For termlib and cbssh, keep `upstream.json` and any patch queue in sync
  with local edits. Follow the [source policy](docs/building.md#source-policy-and-local-edits)
  and run `python3 tools/native/vendor_audit.py verify`.

## Verification

Start with the smallest relevant test, then cover all affected modules and
distributions. Report results and gaps, distinguishing compilation, emulator
runs and physical-device checks. For Markdown-only edits, preview the document,
check changed links and commands, and run `git diff --check`. Skip builds.

### Gradle

Run from the repository root with a full JDK 17 and the
[pinned inputs](docs/building.md#prepare-inputs-network-enabled). Prefix each
task group with `./gradlew` (`.\gradlew.bat` in PowerShell). On Windows,
Mosh and tsnet builds use [Linux x86_64 in WSL](docs/building.md#build).

| Change | Tasks |
| --- | --- |
| Shared app code | `:app:testGithubDebugUnitTest :app:testFdroidDebugUnitTest` and `:app:lintGithubDebug :app:lintFdroidDebug` |
| App packaging | `:app:assembleGithubDebug` and `:app:assembleFdroidDebug` |
| Compose or APIs used by instrumented tests | `:app:assembleGithubDebugAndroidTest` and `:app:assembleFdroidDebugAndroidTest` |
| Terminal library | `:third_party:termlib:testDebugUnitTest :third_party:termlib:lintDebug :third_party:termlib:assembleDebugAndroidTest` |
| SSH library | `:third_party:cbssh:test :third_party:cbssh:protocol:test` |
| Gradle build logic | `-p build-logic test` |
| Version or store notes | `:app:verifyReleaseVersion` |

For flavor-specific code, run unit tests and lint for that distribution.
Test APK assembly needs no device and does not execute the tests.

### Device tests

- Use a disposable emulator for `:app:connectedGithubDebugAndroidTest` and
  `:app:connectedFdroidDebugAndroidTest`. [Android CI](.github/workflows/android-ci.yml)
  runs emulator suites on PRs and manual runs with `run_device_tests` enabled.
- On an existing developer emulator, first audit test isolation for files,
  preferences and Keystore aliases. Compare installed, APK and Studio debug
  certificates. Install with data-preserving replacement and invoke
  instrumentation explicitly. Never clear target data, uninstall the target,
  bypass certificate or version checks, or run an unaudited connected-test
  installer on user data. Reserve [biometric tests](docs/building.md#optional-biometric-sensor-regressions)
  for their dedicated AVD.
- When a device is available, exercise affected paths such as SSH host key
  confirmation, OTP, Mosh bootstrap, reconnect, resize, process cleanup,
  tsnet routing and background/foreground transitions.

### Native changes and APKs

Follow [native verification](docs/building.md#verification) on Linux x86_64.
Run the offline dependency checks, native tests and Mosh, Go toolchain and
tsnet bridge scripts listed there. For tsnet API changes, check the built
AAR with `python3 tools/native/verify-tsnet-api.py`.

Inspect each affected APK for ABI coverage, ELF interpreter and dependencies,
16 KiB `PT_LOAD` alignment and ZIP alignment. For a debug ABI subset, pass
the same list to `verify-apk.py --abis`. Keep both NDK r27 linker options
`-Wl,-z,max-page-size=16384` and `-Wl,-z,common-page-size=16384`.

```sh
apk=app/build/outputs/apk/github/debug/app-github-debug.apk
python3 tools/native/verify-apk.py "$apk"
bash tools/check-16kb-elf.sh "$apk"
zipalign -c -P 16 -v 4 "$apk"
```

## Git and releases

- Keep commits focused. Never commit keystores, private keys, encrypted
  backups, local SDK paths, downloaded toolchains or generated build output.
- Use Conventional Commits. Use `ci:` or `test:` for workflow or test-only
  changes. `fix(ci):` triggers a patch release. Title `develop` to `main` PRs
  `chore: merge develop into main` to avoid duplicate changelog entries.
- Keep validation and PRs free of signing secrets. On `develop` and protected
  `main` pushes, the isolated [CI signing job](docs/ci-signing.md) signs
  verified unsigned APKs with SDK tools, without checkout or Gradle.
  Missing signing secrets must fail that job.
- Only the [release workflow](.github/workflows/android-release.yml) on
  `main` publishes releases. A manual run with `release_tag` can overwrite
  assets and publish an existing draft.
