# MangoSSH

**English** | [简体中文](README.zh-CN.md)

A free and open-source SSH and Mosh client for Android phones and tablets. Your
profiles and keys stay in an encrypted vault, with encrypted backups you can
keep on your own WebDAV server.

<p>
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1-hosts.png" width="200" alt="Host list with starred favorites">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2-terminal.png" width="200" alt="Search matches in terminal output">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3-host-editor.png" width="200" alt="Host editor with an interactive shell shortcut preset">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4-files.png" width="200" alt="Filtered SFTP directory sorted by modification time">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/5-forwarding.png" width="200" alt="Port forwarding rules and listener addresses">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/6-snippets.png" width="200" alt="Saved snippet preview and terminal shortcut bar">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/7-drafts.png" width="200" alt="Local drafts for remote text files">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/8-resources.png" width="200" alt="Live server resource usage">
</p>

## Features

**Hosts and sessions**
- Star hosts from the host menu. Search your favorites without changing
  the manual order of the host list.
- Open SSH or native Mosh terminals. Mosh keeps an authenticated SSH connection
  for files, port forwards and server resource reports.
- Connect through jump hosts, forward an SSH agent or reattach to a tmux
  workspace on reconnect.
- Use **Terminal actions → Insert snippet** to preview and insert a saved
  command in SSH or Mosh. MangoSSH inserts the text without pressing
  Enter. **Line breaks in the snippet can run commands immediately.** You
  can also choose a startup snippet in the host editor.
- Monitor connection health and keep sessions running in the background.

**Authentication and security**
- Password, private-key, and keyboard-interactive authentication, with
  one-time password prompts. Reusable authentication entries can combine
  a private key and password. SSH tries the key first, then the password,
  then prompts for interactive answers.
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
- Review changes before saving remote text files. In **Local drafts**, preview
  encrypted drafts and reopen them in a matching session. You can save a
  plaintext copy even after removing the host.

**Port forwarding**
- Run local, remote and SOCKS5 rules over an existing connection or a
  dedicated one, even with the terminal closed.
- Compare saved and running settings, copy a local listener address, cancel
  a scheduled retry or save and restart a rule.

**Networking**
- Per-profile route: direct, the system Tailscale VPN, or an embedded,
  outbound-only Tailscale node (tsnet) that needs no VPN permission.

**Terminal**
- Bundled Cascadia Mono PL, JetBrains Mono NL, and Fira Code fonts.
- Mango Dark, Dracula, Nord, and Solarized themes, or custom colors.
- Search the screen and scrollback locally. Switch between recent sessions.
- Choose a shortcut bar preset for a host or just the current session.
  Let the bar fold to one row when space is tight.
- Zoom with a pinch, keyboard shortcuts, Ctrl+mouse wheel or optional volume
  keys. Start in immersive mode or hide the title and shortcut bars separately.

**Backup and more**
- Preview and merge encrypted file or WebDAV backups, including favorites
  and snippets. Restore from local recovery points or remote history.
  Shortcut presets and drafts stay on this device.
- Import hosts from an OpenSSH `config` file.
- English and Simplified Chinese; two-pane layout on tablets.

See [Using MangoSSH](docs/usage.md) and [Remote file management](docs/file-management.md)
for step-by-step instructions.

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

- [Using MangoSSH](docs/usage.md) covers hosts, terminal controls, forwarding,
  authentication, network routes and updates.
- [Remote file management](docs/file-management.md) covers SFTP filters,
  transfer recovery and file operations.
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
