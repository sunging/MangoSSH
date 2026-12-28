# Using MangoSSH

Details of behavior that the [README](../README.md) only summarizes.

## Organizing and importing hosts

Open the host card’s **⋮** menu and choose **Add to favorites**. A star
appears beside the host name. Choose **Remove from favorites** in the
same menu to remove it. To see just your favorites, open **Sort hosts › Favorites only**.
Search narrows the current list further. Clear the filter with the chip
above the list. Manual reordering is available when you show all hosts
in manual order. [Encrypted backups](backup-and-restore.md) include each host’s
favorite status. The favorites filter leaves the host pickers for jump
connections and port forwarding unchanged.

Use **Import** from the Hosts page or its overflow menu to review up to
500 OpenSSH aliases. Expand a row to edit its username or authentication.
Search for a jump host if there are several candidates. Collapsing a row or
scrolling away keeps the choices in memory. Review every unresolved mapping
before saving the batch. A cancelled or failed save leaves the review open.

## Local network access on Android 17

Before connecting to a LAN server on Android 17 or later, MangoSSH requests
Android's **Nearby devices** permission for local network access. This also
applies to a local jump host, Mosh bootstrap, file-only connections and phone-side
forwarding listeners or destinations. DNS names are checked off the main thread;
`.local` names request permission before mDNS resolution. Public and loopback
connections do not require this grant, and embedded Tailscale destinations are
handled by its own transport.

If access is denied, the operation stops with an explanation instead of waiting
for a socket timeout. Allow **Nearby devices** in Android Settings → Apps →
MangoSSH → Permissions, then retry. Earlier Android versions keep their existing
behavior. See the [Android local network permission guidance](https://developer.android.com/privacy-and-security/local-network-permission).

## Previewing and inserting snippets

Save a command or script in **Settings › Snippets**. In an open SSH or Mosh
terminal, choose **Terminal actions (⋮) › Insert snippet**. If the title bar is
hidden, select terminal text and use the selection menu instead.

1. Select a snippet and check the destination and preview. If the preview is
   shortened, review the full text in **Settings › Snippets** before proceeding.
2. Tap **Insert** or **Insert multiple lines** to send the entire snippet.
   MangoSSH does not press Enter for you. **Existing line breaks, including
   a trailing newline, can run commands immediately.**

For automatic use, select a startup snippet in the host editor. **Append a
newline on startup** applies only when sending that snippet at startup.
Choose either a startup snippet or a tmux workspace for a host. You can
still insert snippets manually inside tmux.

## Reconnecting a closed terminal

Whenever a retained terminal is displayed in the closed state, a **Reconnect**
confirmation opens automatically. The dialog follows the
terminal palette, including with hidden controls or immersive mode. Connection
failures are explained in this dialog instead of a separate alert. Confirming
creates a new connection and never replays unsent input. Only a configured startup
snippet is offered, off by default. A tmux session reconnects to the same workspace
instead of running a snippet. Cancelling leaves the scrollback available and does
not connect or repeatedly reopen the dialog. Reopen the terminal or use its menu
to ask again. If the host profile has been deleted, add a host first.

Cancelling a server fingerprint prompt does not trust that key. Reconnecting asks
for confirmation again unless the key is already trusted. Closing or failing a
connection never starts an automatic reconnect of the terminal.

## Notifications and background sessions

On Android 13 and later, notification permission is optional. Declining it still
allows SSH/Mosh sessions and port forwards to start and continue in the background
under the foreground service. Notification-drawer shortcuts are unavailable;
Android still lists the foreground service in its active-apps Task Manager.
MangoSSH explains this once when notification access is denied. Later connections,
including after an app restart, do not repeat the request or explanation. You can
enable notifications in Android settings at any time.
Closing a terminal while keeping its forwards running does not require notification
permission either. Process death, force-stop, network loss, and device power
management can still interrupt connections; the permission is not a guarantee of
unlimited background lifetime. See the [Android notification permission guidance](https://developer.android.com/develop/ui/compose/notifications/notification-permission).

## Authentication

The **Authentication** page manages named, reusable entries. Each entry can contain
an optional password and an optional private key, including both or neither. Choose
one entry in the host editor or Embedded Tailscale quick connect; the default is
**Ask at connection**. Tailscale SSH remains a separate identity-based mode.

Credentials stay in the encrypted vault and are included in encrypted backups,
WebDAV sync and recovery points. Leaving the password edit field empty retains its
current value; use **Remove saved password** to clear it. Private-key generation,
import and passphrase changes are staged until the authentication editor is saved.
Cancelling the editor discards those changes. Renaming keeps references; editing a
shared entry affects its users. Removal lists affected hosts before unlinking them.
A private key used by another authentication is retained; otherwise it and its
agent allowlist references are removed. Key export remains available for public
and private halves, subject to the normal access checks.

On one SSH transport, MangoSSH tries the configured private key first, then ordinary
`password`, then `keyboard-interactive`, using the server's latest method offers.
Rejected keys fall back to the entry's saved password, or a cancellable password
prompt if none is saved. A rejected password proceeds directly to interactive
prompts without another ordinary password attempt. Interactive answers and OTPs
are always entered manually and are never filled from a saved password or saved.
Local key loading, decryption or signing errors, protocol errors, and cancelled
prompts end the entire attempt. Terminal SSH, Mosh bootstrap, jump hosts, files
and forwarding use this same process.

Ordinary password prompts offer **Save password in the vault**, unchecked by
default. Only acceptance of that ordinary password creates a new authentication
named after the host, preserving the original private-key reference and linking
only to the current saved host. A later interactive success never saves a rejected
password. Existing shared entries are never overwritten by a connection prompt.
Quick connect adds an entry without creating a host. Saving checks that the host,
original authentication and private key have not been changed or deleted during
the attempt. If saving fails, a notice is shown and the successful connection
continues.

## App lock and document activities

App-initiated document pickers temporarily pause auto-lock until their result or cancellation
returns. This covers backups, key import/export, uploads, downloads, Save as, and folder browsing.
Ordinary backgrounding resumes the configured lock policy. Explicit locking, screen-off during
a picker, and process restart revoke pending grants; unlock and start the operation again.
Public-key file export preserves the suggested `ssh_key.pub` filename.
Save dialogs initially show the storage provider's Download folder and expose internal storage
so another folder or available document provider can be selected. This also avoids OEM Downloads
providers that advertise newly created documents but refuse writing their contents.

PIN drafts are not saved in Activity state. Biometric unlock requires the original per-request
Keystore cipher and a current authorization generation, and does not replace any additional
PIN confirmation required by the sensitive-action policy. Existing sessions and forwards keep
running while the UI is locked; recovery still obeys unlock and reauthentication checks.

## Port forwarding

Local, remote, and SOCKS5 rules live on the **Forwarding** page. Starting a rule
reuses an open SSH terminal or a Mosh terminal's authenticated companion SSH
connection for the same profile. Multiple rules share that connection; otherwise
MangoSSH opens a dedicated SSH connection. Closing an SSH or Mosh terminal with
running forwards retains the carrier as a forwarding-only connection, including
existing forwarded TCP streams. Its last forward releases the connection when
no file transfer or stream still uses it.

- **Local:** phone listener → SSH → a destination reached from the server.
- **Remote:** server listener → SSH → a destination reached from the phone.
- **SOCKS5:** phone proxy listener → SSH → a client-selected destination reached
  from the server.

New address fields start at `127.0.0.1`; ports must be entered. Destination names
resolve on the destination side described above. Editing or switching types
preserves addresses, and existing rules and backup files are unchanged.

When you edit a running rule, compare its live listener, target and SSH
connection with the saved settings. For a local or SOCKS5 rule, tap **Copy
local address** beside the running listener to use that address in another app.

- Choose **Save** to keep current clients connected. The running listener
  keeps its original settings.
- Choose **Save and restart** to apply the change now. After you confirm and
  the save succeeds, restarting disconnects current clients. The new settings
  stay saved even if the listener cannot start. If the listener or authorization
  changed during editing, check whether the rule restarted.

The page shows the next scheduled attempt during backoff. **Cancel retry**
ends recovery. A lost connection cannot restart a superseded target.
Cancelling authentication ends the attempt. When a listener is still
opening, a replacement waits for cleanup. A remote stop that the server
has not confirmed can remain visible after rule deletion until the SSH
connection closes.

Unexpected disconnects automatically recreate SSH carriers and listeners, with
bounded exponential backoff and jitter up to 60 seconds. Network loss or system
blocking pauses attempts; internet validation is not required for LAN hosts.
Recovery never reopens a terminal or reruns its startup command. Losing a Mosh
SSH companion leaves its UDP terminal running. Clients must reconnect TCP streams
lost with a real transport failure. Password, OTP, unlock and host confirmation
still require the normal security checks; authentication, host-key and bind
failures stop retries. Waiting, recovery and prompt states can all be stopped.
Stopping or deleting a rule, deleting its profile, or closing all connections
cancels recovery first. Process death and reboot do not restore running intent.

Connecting/recovering and connected clients request a renewable, timed CPU wake
lease. Idle background listeners, network waits and prompt waits release it.
Idle forwarding normally sends a keepalive about every 60 seconds, with normal
intervals while clients are connected. A longer configured base interval or
disabled keepalives remain respected. Background alarms are shared across idle
connections. Android's [Doze restrictions](https://developer.android.com/training/monitoring-device-state/doze-standby)
can delay alarms and block networking, so deep sleep does not guarantee continuous
reachability.

## File transfers

Browse a host over SFTP from the **Files** button inside an open SSH or Mosh
terminal, which reuses that session's authenticated SSH connection, or from a
host's overflow-menu **Files** action, which opens a connection dedicated to
transfers. Single files and whole folders can be downloaded and uploaded. Mosh
terminals use the same SSH companion for the server-resource panel in their
terminal toolbar.

**Filter and sort** in the browser toolbar or overflow menu uses only the
entries already loaded. Choose a name fragment, type, size band or modification
period and a sort direction. The browser flags partial directories at its
5,000-entry limit. **Select all** selects only the matching loaded entries.
Changing the filter removes hidden items from the selection. Refresh keeps
your filters for this directory. Navigating elsewhere resets them.

### Transfer progress and recovery

The transfer icon on the host list opens the task sheet. It shows scanning,
confirmation, copying, verification and the final write. Speed and estimated
time remaining cover the copy phase. Even at 100%, verification or writing
can still be pending. You cannot pause or cancel during the final write.

After a disconnect, reconnect to the same verified host and choose **Resume**
for an eligible paused task. Use **Restart from the beginning** if the source
lacks the metadata needed to resume. After a failed write, inspect the
destination before choosing **Retry**. See [transfer recovery](file-management.md#recovering-an-interrupted-transfer)
for how files and folders resume.

### Opening and streaming remote files

A file's **⋮** menu, or the open button in its preview, can also hand it to
another app. **Open with…** downloads the whole file into private app storage
first, which suits documents and images. Downloads older than an hour are
removed. **Stream with…** gives a video player or viewer a seekable read-only
file whose bytes are fetched over SFTP only as that app reads them. Tapping an
audio or video file streams it directly. Streamed data is cached in memory only.
**Settings › Connection › Stream cache size** sets how much (64 MB by default),
capped at a quarter of the device's RAM. Open readers retain their streams
until the connection closes. Recently closed files can be reopened for up
to 30 seconds. If all 16 slots have open readers, close one in the player
before opening another file.

## Server resources

The terminal toolbar's **Server resources** button opens a responsive overview of
the operating system, uptime, logical processors, CPU utilization, physical
memory, swap (Linux) or paging files (Windows), local disks, and active network
interfaces. Capacities and network rates use binary units. Linux memory usage is
total minus `MemAvailable`; filesystem available space may exclude reservations.
System and CPU share a compact card, and wide screens use two independent card
columns. Refresh feedback overlays the panel without moving its content.
Long-press the resource information to select and copy text using the system menu.
Virtual interfaces are hidden by default; **Show virtual interfaces** reveals
them with their original names. Linux uses kernel device metadata and Windows
uses adapter CIM metadata to classify interfaces. If classification is unavailable,
the interface remains visible. This display choice lasts while the panel is open.

The panel queries only while visible in the foreground, every five seconds,
without overlapping queries. CPU and network rates need two valid samples;
the first reading shows **Sampling**. Manual refresh is also available. Failed
refreshes retain the last successful reading with its timestamp and a stale-data
notice. Unavailable individual metrics do not remove the rest of the overview.

Linux queries use `/proc`, `/sys`, and the portable `df -P -k` options supported by
both GNU coreutils and BusyBox (including Alpine Linux). Mounts are selected from
kernel filesystem metadata before capacity queries, excluding temporary and
network filesystems. Windows 10/11 and
Windows Server 2019 or later use Windows PowerShell 5.1, CIM, and system network
counters through OpenSSH. Both cmd and PowerShell default shells are supported.
Queries require SSH command access, but do not install software or alter remote
configuration. Restricted accounts can have unavailable metrics. Windows disks
are fixed local logical drives; Linux excludes remote and temporary filesystems.

Closing the panel or leaving the foreground cancels its exec channel without
closing the shared SSH connection. A lost Mosh SSH companion pauses automatic
queries; **Refresh** can invoke the normal reconnect/authentication flow. The
Mosh terminal remains independent. Resource snapshots are not persisted.

## Local drafts

Small UTF-8 text files (up to 128 KiB) can be edited in place. The editor
shows a diff before saving. Open **Local drafts** on the Hosts page or in
its overflow menu after unlocking. Select a draft by host, file and time
to preview it. Deleting a draft leaves the remote file unchanged.
Drafts are encrypted on this device and excluded from backups. Removing a
host keeps its drafts. A warning appears at 18 of the 20 available slots.
Once full, adding a new file removes the oldest stored draft.

Open a session with the original host and account. The verified host key,
route and jump chain must match. In **Local drafts**, choose **Open in editor**
and compare the current file with the draft. Restoring the draft to the editor
leaves the server unchanged until you save.

For an older draft without a verified host identity,
reopen the original path from the saved host. Recovery requires matching
base content and explicit confirmation of the current destination.

**Save local copy** writes the full draft as unencrypted UTF-8 even when
the preview is shortened. Choose a location you trust. The encrypted
original remains until you remove it. A removed host or an old Quick
Connect session can leave a draft that is available only for local recovery.

If the editor cannot check for a previous draft it stays read-only. Retry
before editing. When a specific damaged draft can be identified after
retrying, you can confirm removal of that draft without clearing the others.

## Finding output and switching sessions

Open **Terminal actions (⋮)** on the title bar or long-press the fullscreen
button. With the title bar hidden, use the text-selection overflow menu.
Choose **Find in terminal** to search the current screen and retained history
for literal, case-sensitive text. Matches can cross a soft wrap. A hard line
break ends a match. A full-screen program using the alternate screen can
only search that screen. Use **Previous match**, **Next match** or
**Scroll to bottom**. The query stays in memory and is never sent to the host.

Choose **Recent sessions** to switch to another live terminal. The most
recently visited terminal appears first. File-only and forwarding-only
connections stay out of the list.

In **Settings › Keys & shortcuts › Local keyboard shortcuts**, assign a
Ctrl+Shift+letter combination to **Find in terminal**, **Scroll to bottom**
or **Switch to last session**. The last action switches directly to the
previous terminal. All three start disabled. Ctrl+Shift+V stays available
for paste, and unassigned combinations retain their usual behavior.

## Shortcut bar presets and layout

Choose **Edit** on a host card, then **Shortcut bar preset**. Select **Follow
global settings** to use your custom keys, or choose **Standard terminal**,
**Text editor** or **Interactive shell**. Save the host to set its default on
this device. Removing the host, including by restoring a replacement backup
that omits it, clears its preset.

For a temporary change, choose **Terminal actions › Shortcut bar preset**
and tap **Apply**. **Follow host settings** resumes the host default.
**Follow global settings** bypasses it and is the default for quick
connections. The override survives switching sessions, rotating the screen
and reconnecting a dropped terminal. Explicitly closing the session clears
its override. Other sessions on the same host keep their own settings.

Presets change only the keys. Under **Settings › Keys & shortcuts**, set
**Toolbar rows** to **Auto** to fold the bar to one row when two rows would
leave fewer than 12 terminal lines. In **Terminal actions**, choose **Keep
two rows for this session** to override that choice or **Resume automatic
layout** to undo it.

## Immersive mode and bar visibility

Tap the fullscreen button to hide the system bars, title bar and shortcut
bar. Tap the floating button at the top right to exit, even after it fades.
To open terminals this way by default, enable **Settings › Terminal › Start
in immersive mode**. This option starts off.

**Settings › Keys & shortcuts › Shortcut bar visibility** offers **Always
show** (the default), **Hide with physical keyboard**, **Show with on-screen
keyboard** and **Always hide**. **Hide with physical keyboard** hides the bar
when you attach a keyboard and shows it when you disconnect it. **Show with
on-screen keyboard** shows and hides the bar together with that keyboard.
When the keyboard closes, the bar clears any pending Ctrl, Alt or Shift
selection. If you toggle the bar manually, it follows the keyboard again
the next time the keyboard opens or closes.

Use **Terminal actions** to hide or show either terminal bar independently. To
bring back a hidden title bar, select terminal text and choose **Show title
bar** from the selection menu. Showing either bar this way also exits
immersive mode.

## Terminal links and selection

Tap a detected link to check its actual destination before copying or opening
it. Only unambiguous HTTP and HTTPS links offer **Open**. Inside a program
using the alternate screen, **Select all** includes only that screen. Return
to the main screen to select older output.

## Terminal appearance

**Settings › Terminal › Terminal appearance** controls the shared font, base size, and
color theme used by every SSH and Mosh terminal. The default is Cascadia Mono PL
at 12sp with Mango Dark. JetBrains Mono NL and Fira Code are also bundled; each
font is an open-source static Regular TTF.

Choose Mango Dark, Dracula, Nord, Solarized Dark, or Solarized Light. The
chosen theme is fixed and does not follow the Android system light/dark mode.
Custom mode starts from one of those presets, preserving its ANSI palette and
selection colors while letting you choose opaque `#RRGGBB` foreground,
background, and cursor colors that meet a 3:1 contrast ratio.

Appearance settings stay on this device, outside the encrypted vault and
portable backup. Font and palette licenses, versions and SHA-256 values are
in [THIRD_PARTY_NOTICES.md](../THIRD_PARTY_NOTICES.md).

### Zoom in one terminal

- Pinch on the terminal or hold Ctrl while scrolling the mouse wheel.
- On a physical keyboard, press `Ctrl+Alt+=` or `Ctrl+Alt++` to enlarge the
  text and `Ctrl+Alt+-` to shrink it. Use `Ctrl+Alt+0` or **Terminal actions
  › Reset zoom** to return to the configured base size.
- To use Volume Up and Volume Down, enable **Settings › Keys & shortcuts
  › Volume keys adjust text size**. This is off by default.

These controls change only the current session. Set the shared base size
under **Settings › Terminal**.

## Language

MangoSSH includes English and Simplified Chinese. In **Settings › Appearance**,
follow the system language (the default) or choose **English** or **简体中文**.
Changing the language recreates the UI while SSH and Mosh sessions and
transfers keep running.

## Network routes

Each profile picks one route:

- **Direct** uses the Android network selected by the system.
- **Tailnet** uses the device's system Tailscale VPN.
- **tsnet** uses an embedded, process-scoped userspace Tailscale node. It does
  not request Android VPN access or depend on the Tailscale app, and supports
  browser enrollment and one-time Auth Key enrollment. It signs in to
  Tailscale by default; enter a self-hosted control server such as Headscale
  (`https://` only) before signing in to use that instead. The server is fixed
  for the enrolled node, so log out to switch. Exit nodes and device-wide VPN
  routing are intentionally out of scope. See [embedded-tsnet.md](embedded-tsnet.md).

Once enrolled, **Settings → Embedded Tailscale** shows this device's Tailnet
name and addresses and lists the other devices on the Tailnet, with their
platform, online state, and whether Tailscale SSH is on. **Connect** on a
device reuses the saved tsnet host that already targets it; otherwise, or
when you tap the row, a quick-connect dialog asks for a username, protocol,
and authentication (Tailscale SSH by default where the device offers it).
Quick connect does not save a host; **Save as host** opens the host editor
prefilled with the same settings. For a quick connection, use the same node
and account again. After the server identity is verified, reopen the same
path to recover edits or explicitly resume a paused transfer. A different
node, account or host key cannot take over that temporary connection's drafts
or transfers. An approval timeout offers a link back to the node settings.

## In-app updates

A sideloaded install of the `github` distribution can check **Settings** for a
newer signed release from
`https://github.com/sunging/MangoSSH/releases/latest`, download its APK to
app-private cache storage, verify the download's SHA-256 against the release's
published `SHA256SUMS` asset, and hand the verified file to the system package
installer. A release with no `SHA256SUMS` cannot be installed in-app; MangoSSH
links to the release page instead. Checking is manual ("Check now") plus an
opt-in, throttled automatic check (normally at most once every 24 hours) on app start.
Automatic checks default to off. An existing stored choice is retained on upgrade.
A manual check does not enable future checks.

No request is made to GitHub until you open the update check or an automatic
check is due, and no GitHub token is ever sent. The feature is hidden at runtime
when `PackageManager` reports that a store already owns updates. The `fdroid`
distribution excludes the GitHub client, download and archive-verification
code, installer handoff, `REQUEST_INSTALL_PACKAGES` permission, and update
`FileProvider` at compile time.
