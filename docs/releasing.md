# Versioning and releases

## Version numbers

`version.txt` sets the application version. It contains stable SemVer
without a leading `v`, while Git tags and GitHub Releases use `v<version>`.
Gradle derives both Android values from that file:

```text
versionName = MAJOR.MINOR.PATCH
versionCode = MAJOR * 1,000,000 + MINOR * 1,000 + PATCH
```

Gradle checks that `version-code.txt` contains the derived decimal code.
For example, `0.0.1` maps to version code `1`, `0.1.0` to `1000`, and
`1.2.3` to `1002003`. Minor and patch components are limited to `0..999`, and
the resulting code must fit Android's `2,100,000,000` limit. This deterministic
mapping ensures that GitHub and network-isolated F-Droid builds of the same tag
carry identical version metadata.

## Build identity

About displays a separate build identity, for example
`339054b293f5-github` or `339054b293f5-fdroid`. Its first component is the
first twelve lowercase characters of the source repository's HEAD; its second
component is the Gradle `distribution` flavor. Debug and release builds use the
same format. Local uncommitted changes do not change this identity.

Gradle reads HEAD through a configuration-cache-aware provider, including in
shallow clones and Git worktrees. Each Android variant has its own generated
source directory, so building both distributions together cannot mix channels.
This display identity does not change `versionName`, `versionCode`, or update
eligibility.

For a source archive without Git metadata, pass the original full commit SHA:

```text
gradlew.bat :app:assembleFdroidRelease -PmangosshBuildRevision=FULL_COMMIT_SHA
```

Replace `FULL_COMMIT_SHA` with the actual source commit. The property takes
precedence over Git and must contain a full 40-character SHA-1 or 64-character
SHA-256 commit ID. Use the same SHA when reproducing a build from an archive.
Without the property and usable Git metadata, About displays `Unknown-github`
or `Unknown-fdroid`, localized in Simplified Chinese as appropriate. Build
identities contain no timestamps, CI run counters, or machine-specific paths.

## Release flow

Release Please owns version changes, `CHANGELOG.md`, `v*` tags, and GitHub
Releases. Commits merged into `main` must use Conventional Commit subjects;
`fix:` requests a patch release, `feat:` a minor release, and `feat!:` or a
`BREAKING CHANGE` footer a major release. Build, documentation, and CI-only
commits do not request an application release by themselves.

The release flow is:

1. Release Please creates or updates a release PR against `main`.
2. Review the proposed version and changelog. Update `version-code.txt` to
   match the derived code and check the localized metadata below.
3. Approve the automated PR's Actions run when GitHub requests it and merge
   only after Android CI passes.
4. The merge creates the version tag and a draft GitHub Release. The same
   workflow rebuilds native components, runs tests and lint, and checks the
   unsigned packages and 16 KiB alignment. A separate job signs and verifies
   both APKs and the GitHub AAB, uploads them with `SHA256SUMS` and publishes
   the draft.

The repository must allow GitHub Actions to create pull requests and grant the
release workflow its declared `contents`, `issues` and `pull-requests` write
permissions. The workflow uses the built-in `GITHUB_TOKEN`.

### Store metadata and screenshots

- Check both `en-US` and `zh-CN` under `fastlane/metadata/android/`. Each
  locale needs non-empty `changelogs/<versionCode>.txt` notes. For example,
  version `0.11.0` uses `changelogs/11000.txt`. Keep `full_description.txt`
  accurate for features shared by both distributions.
- Write one highlight per paragraph, separated by a blank line. Preview the
  generated Markdown from the repository root with `python tools/release_highlights.py`.
  The workflow uses the tagged notes to prepend `## What's new` and `## 更新要点`
  bullet lists, then `---` and the original Release Please body. Keep both
  lists and the separator within the updater's first 8,000 UTF-16 code units.
  Retrying a draft replaces the generated header.
- Review each locale’s `images/phoneScreenshots/` in order. The eight images
  are `1-hosts.png`, `2-terminal.png`, `3-host-editor.png`, `4-files.png`,
  `5-forwarding.png`, `6-snippets.png`, `7-drafts.png` and `8-resources.png`.
- Use synthetic data throughout. Check the language, legibility, cropping
  and status bar in every image. Exclude real accounts, host details,
  credentials, fingerprints, notifications and private file or terminal text.
- Preview the [English](../README.md) and [Simplified Chinese](../README.zh-CN.md)
  READMEs. Check that image paths, ordering and alt text match each locale.

Validate the current version and localized notes in PowerShell. To validate
a proposed tag as well, append `"-PreleaseTag=v0.11.0"` when `version.txt`
contains `0.11.0`.

```powershell
.\gradlew.bat :app:verifyReleaseVersion
```

### Manual release runs

Run [Android signed release](../.github/workflows/android-release.yml) on
`main` using `workflow_dispatch`. A manual run skips Release Please and
creates no tag. The optional `release_tag` determines whether it publishes.

- **Leave the field empty** to build from `main` and validate production
  signing. The signed files use `manual-<first 12 characters of the commit SHA>`
  and stay in the `MangoSSH-signed-<full workflow SHA>` Actions artifact.
  No GitHub Release is published.
- **Enter an existing draft’s tag** only to rebuild and publish that release.
  Verify the tag, commit and draft status before starting. The workflow
  checks out the tagged app source and validates its version. After signing,
  it checks that the release is still a draft before **overwriting same-named
  assets** with `gh release upload --clobber`. It rechecks the draft and
  **publishes the release** with the bilingual highlights.

## Continuous integration

Android CI runs on `main` and `develop`, for both pushes and pull requests.
Validation builds both unsigned release packages without signing secrets. On
`develop` pushes and protected `main` pushes, a separate `ci-signing` environment
job signs those same-run artifacts using SDK tools, without checkout or Gradle
execution.
Configure that environment to admit only the named `main`/`develop` branches and
hold the four Android signing secrets. PRs and manual runs of Android CI skip
this signing job. The GitHub and F-Droid signed release APKs remain
`MangoSSH-ci-<commit>.apk` and `MangoSSH-ci-<commit>-fdroid.apk` in the
`MangoSSH-release-test-<full commit SHA>` Actions artifact, retained for 14 days;
missing signing secrets fail the job. See [CI isolation](ci-signing.md).

## In-app update contract

The `github` distribution's updater depends on the asset names the release
workflow produces: `MangoSSH-<tag>.apk` and `SHA256SUMS`. A release without
`SHA256SUMS` cannot be installed in-app; MangoSSH links to the release page
instead. Renaming either asset breaks in-app updates for existing installs.
