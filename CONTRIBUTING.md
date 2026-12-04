# Contributing to MangoSSH

[简体中文](CONTRIBUTING.zh-CN.md)

## Report a bug or suggest a feature

Search [existing issues](https://github.com/sunging/MangoSSH/issues) before
opening a new one. For a bug, include the following details when available.

- App version and distribution (GitHub or F-Droid), as shown in About
- Device model and Android version
- Steps to reproduce, expected behavior, and actual behavior
- Relevant logs or screenshots with sensitive details removed

For a feature request, describe what you are trying to do and where the current
workflow falls short. Remove SSH profiles, credentials, host fingerprints, and
other sensitive information before sharing diagnostics. To report a security
vulnerability, use **Report a vulnerability** on the repository's
[Security advisories](https://github.com/sunging/MangoSSH/security/advisories) page.

## Set up your checkout

Fork the repository and replace `YOUR-USERNAME` with your GitHub username.
Start your branch from the upstream `develop` branch.

```sh
git clone https://github.com/YOUR-USERNAME/MangoSSH.git
cd MangoSSH
git remote add upstream https://github.com/sunging/MangoSSH.git
git fetch upstream
git switch --no-track -c my-change upstream/develop
git submodule update --init --recursive
```

Install a full JDK 17 and the Android SDK, then
[prepare the pinned native inputs](docs/building.md#prepare-inputs-network-enabled)
before building or syncing in Android Studio. On Windows, use an x86_64 Linux
environment in WSL for the Mosh and tsnet build tools. See the
[Windows build instructions](docs/building.md#build) for toolchain paths.

Read [AGENTS.md](AGENTS.md) for the architecture, Kotlin and Compose conventions,
and secret-handling rules. For new platform or session text, add matching names
and placeholders to the default English and Simplified Chinese string resources.

## Verify your change

For documentation, preview the Markdown, follow the changed links, and run
`git diff --check`. For app code, run the relevant unit tests and lint. Check
both distributions when changing shared code. Run these commands from the
repository root. In Windows PowerShell, use `.\gradlew.bat` in place of `./gradlew`.

```sh
./gradlew :app:testGithubDebugUnitTest :app:testFdroidDebugUnitTest
./gradlew :app:lintGithubDebug :app:lintFdroidDebug
```

For changes to Compose or code exercised by instrumented tests, compile the
test APKs for both distributions.

```sh
./gradlew :app:assembleGithubDebugAndroidTest
./gradlew :app:assembleFdroidDebugAndroidTest
```

These tasks compile the instrumented tests and package their APKs. To exercise
runtime behavior, run the relevant tests on a disposable emulator. See the
[verification commands and device safety rules](AGENTS.md#verification) for
connected tests and module-specific checks. For native changes, also follow the
[native verification steps](docs/building.md#verification), including APK
inspection and 16 KiB ZIP and ELF alignment checks.

## Open a pull request

Keep the change focused. Use Conventional Commits, such as
`docs: add contributor guidance`. Push your branch to your fork and open a PR
against `sunging/MangoSSH:develop`.

```sh
git push -u origin my-change
```

Explain what changed and why, link the issue if there is one, and list the
checks you ran and their results. Note which relevant checks you could not run.
For visible UI changes, include a sanitized screenshot when it helps reviewers.
