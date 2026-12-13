# MangoSSH

**English** | [简体中文](README.zh-CN.md)

A free and open-source SSH and Mosh client for Android phones and tablets. Your
profiles and keys stay in an encrypted vault, with encrypted backups you can
keep on your own WebDAV server.

<p>
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1-hosts.png" width="200" alt="Host list">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2-terminal.png" width="200" alt="Terminal session">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3-host-editor.png" width="200" alt="Host editor">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4-files.png" width="200" alt="SFTP file browser">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/5-forwarding.png" width="200" alt="Port forwarding">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/6-settings.png" width="200" alt="Settings">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/7-authentication.png" width="200" alt="Reusable authentication entries">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/8-resources.png" width="200" alt="Live server resources">
</p>

## Features

**Sessions**
- SSH and native Mosh terminals. Mosh keeps an authenticated SSH companion
  connection for files, port forwards and server resource reports.
- Jump hosts, SSH agent forwarding, and optional tmux workspaces that reattach
  on reconnect.
- Preview and insert saved snippets from **Terminal actions → Insert snippet**
  in SSH and Mosh sessions, or configure a host to send one when the shell opens.
  Manual insertion preserves existing line breaks without adding a newline.
- Star favorite hosts and filter them without changing the manual order.
- Live connection health, and sessions that stay up in the background.

**Authentication and security**
- Password, private-key, and keyboard-interactive authentication, with
  one-time password prompts. Reusable authentications can combine a private key and password;
  SSH tries private key, password, then manual interactive authentication.
- Explicit host-key confirmation and a clear warning when a saved key changes.
- Generate, import, and export RSA, ECDSA, and Ed25519 keys.
- Profiles, reusable authentication entries, keys, and host fingerprints are kept in an encrypted local vault.
- App lock with PIN or biometrics and a configurable auto-lock delay.

**Files**
- Browse SFTP directories, filter and sort loaded entries, and transfer files or folders.
- Open remote files in other apps, or stream video and audio to a player
  with seeking and no full download.
- Follow transfer speed, estimated time, verification and the final write.
  Resume eligible transfers after reconnecting to the same verified host.
- Review edits before saving. Local drafts lets you recover encrypted drafts,
  including those left by a removed host, or export a plaintext copy.

**Port forwarding**
- Local, remote, and SOCKS5 rules. A rule reuses an open session for the same
  host, or opens its own connection so no terminal needs to stay open.
- Compare saved and running endpoints, cancel retries or restart after saving.

**Networking**
- Per-profile route: direct, the system Tailscale VPN, or an embedded,
  outbound-only Tailscale node (tsnet) that needs no VPN permission.

**Terminal**
- Bundled Cascadia Mono PL, JetBrains Mono NL, and Fira Code fonts.
- Mango Dark, Dracula, Nord, and Solarized themes, or custom colors.
- Search scrollback locally and switch between recent sessions.
- Choose per-host shortcut presets, optional automatic row sizing, pinch-to-zoom and immersive mode.

**Backup and more**
- Encrypted file and WebDAV backups with a preview before merging, local
  recovery points, and remote history.
- Import hosts from an OpenSSH `config` file.
- English and Simplified Chinese; two-pane layout on tablets.

See [Using MangoSSH](docs/usage.md) for details of forwarding, transfers,
terminal appearance and network routes.

## Install

Requires Android 8.0 (API 26) or later.

<p>
  <a href="https://f-droid.org/packages/website.sung.mangossh/">
    <img src="https://f-droid.org/badge/get-it-on.png" alt="Get it on F-Droid" height="80">
  </a>
</p>

- **F-Droid**: install from
  [F-Droid](https://f-droid.org/packages/website.sung.mangossh/).
- **GitHub Releases**: download `MangoSSH-v<version>.apk` from the
  [latest release](https://github.com/sunging/MangoSSH/releases/latest). Each
  release publishes a `SHA256SUMS` file for verifying the download.

### Distributions

MangoSSH is built in two flavors from the same source:

| | `github` | `fdroid` |
| --- | --- | --- |
| Where | [GitHub Releases](https://github.com/sunging/MangoSSH/releases/latest) | [F-Droid](https://f-droid.org/packages/website.sung.mangossh/) |
| In-app updates | Checks GitHub Releases, verifies SHA-256, hands off to the system installer | Not included, and no install-packages permission |

## Privacy

- No advertisements, analytics, or trackers.
- Passwords, private keys, passphrases, OTP answers, host fingerprints, and Mosh
  session keys are never logged or shown in diagnostics.
- The `github` flavor contacts the GitHub API only when you check for updates,
  or when you turn on the automatic check (at most once every 24 hours). It
  never sends a GitHub token.
- Embedded Tailscale stays off until you enable it and sign in to your own
  tailnet, on Tailscale or on a self-hosted control server such as Headscale.

## Building from source

```sh
git clone --recurse-submodules https://github.com/sunging/MangoSSH.git
cd MangoSSH
```

Install a full JDK 17 and the Android SDK, then
[prepare the native dependencies](docs/building.md#prepare-inputs-network-enabled).
The Mosh and tsnet build tools need Linux x86_64, which can run under WSL on
Windows. After setup, build the GitHub debug APK with
`./gradlew :app:assembleGithubDebug` on Linux or
`.\gradlew.bat :app:assembleGithubDebug` in Windows PowerShell.

## Documentation

- [Using MangoSSH](docs/usage.md): forwarding, transfers, terminal appearance,
  language, network routes, and in-app updates
- [Backup and restore](docs/backup-and-restore.md): merge rules, recovery
  points, version compatibility, WebDAV requirements
- [Embedded tsnet](docs/embedded-tsnet.md): scope, pinned toolchain, security
  boundaries, verification
- [Building MangoSSH](docs/building.md): native Mosh, 16 KiB alignment, F-Droid
  source build
- [Versioning and releases](docs/releasing.md): version codes, Release Please,
  CI
- [CI signing isolation](docs/ci-signing.md)
- [Changelog](CHANGELOG.md)

## Contributing

The [contribution guide](CONTRIBUTING.md) covers reporting issues, setting up a
development checkout, verifying changes, and opening a pull request.

## License

MangoSSH is licensed under [GPL-3.0-or-later](LICENSE). It bundles a native Mosh
client built from [mosh4android](https://github.com/connectbot/mosh4android);
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) lists the Mosh source and build
provenance and the licenses of the bundled fonts and color themes.
