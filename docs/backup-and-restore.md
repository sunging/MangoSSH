# Encrypted backups and recovery

Open **Settings › Backup & sync** to export an encrypted file, upload a
backup to WebDAV or restore a previous version. File imports, WebDAV downloads
and historical restores all prepare an import preview. Nothing in the current
vault changes until you confirm that preview.
MangoSSH merges by default. If you choose replacement, the preview shows how
many local-only records it will remove.

## What travels with a backup

- Encrypted file and WebDAV backups include host profiles and their favorite
  stars, reusable authentication entries, SSH keys, trusted host keys, saved
  snippets and forwarding rules. The backup also includes each snippet’s
  **Append a newline on startup** setting. [Manual insertion](usage.md#previewing-and-inserting-snippets)
  ignores this setting.
- Terminal appearance, keyboard shortcuts, shortcut bar layouts and per-host
  presets stay on this device. Restoring a profile with the same ID keeps
  its local preset. Removing the profile during replacement clears that
  preset. Session overrides apply only to the current session.
- [Local drafts](usage.md#local-drafts) are encrypted separately and stay on
  this device, even if a restore removes their host. **Save local copy**
  exports plaintext. Embedded Tailscale node state also stays on the device.

## Merge rules

- Profiles, authentication entries, SSH keys, snippets and forwarding rules match by ID. Different IDs
  remain different records even if their labels or endpoints are identical.
- Identical records are skipped. Conflicts keep the local record unless the
  user selects the incoming record. A difference in favorite status is a
  profile conflict. Choosing the incoming profile applies its favorite status.
  Older records without this field load as unstarred.
- Trusted hosts match by hostname, port and algorithm. Replacing an existing
  trust decision always requires its own checkbox, including in replacement
  mode. Bulk conflict selection excludes trust decisions.
- Merges retain existing profile order and local usage counters. New profiles
  append in backup order. Replacement restores backup order and counters.
- Duplicate IDs, unknown enum values, invalid ports and dangling non-null
  references reject the import. Validation runs again on the merged result.
- A preview is bound to a local vault revision. A concurrent edit or connection
  counter update requires a new preview and confirmation.

WebDAV settings and login credentials are excluded from ordinary exports and
all WebDAV uploads. Manual exports can explicitly include them. Restoring them
is a separate, default-off choice, even for legacy archives or full replacement.
Active sessions keep their existing configuration; changes affect new sessions.

## Portable format

New archives use container version 3. The 40-byte header retains the `MSSHX`
magic, version byte, 16-byte salt, 12-byte nonce and ciphertext length. AES-256-GCM
authenticates this complete header. Password derivation remains PBKDF2-HMAC-SHA256
with 310,000 iterations.

The v3 authenticated plaintext is a JSON object with `id` (UUID), `createdAt`
(epoch milliseconds), `appVersion` and `payload` (the versioned vault object).
Vault schema 8 adds unified authentication entries with optional passwords and
private-key references, plus host authentication references. Container versions
1 and 2 remain readable; v1 uses the legacy zero-length AAD convention. Vault
schemas 1 through 7 migrate directly to schema 8. Legacy key references become
stable authentication entries, shared references stay shared, and unused keys are
retained. Private-key IDs and agent allowlists keep their existing meaning.
Missing legacy creation metadata is reported as unknown.

Older app versions cannot read v3 exports. Unknown container or payload versions
are reported separately from authentication failure. Password errors and failed
GCM authentication deliberately share one message.

Portable files are bounded to 16 MiB before parsing. The final local payload must
fit the existing 5 MiB vault limit. File operations report success only after
the output stream has successfully closed.

## Local secrets and recovery

Before applying an import, the repository saves the previous complete snapshot
as a recovery point, then performs the normal AtomicFile vault write. Failure to
save recovery aborts the import. Successful imports prune recovery to 10 points.
Recovery itself follows the same import flow and creates another recovery point.

Recovery points, saved passphrases and remote receipts occupy separate directories
and separate Keystore key domains under `noBackupFilesDir/backup-state`. Saved
passphrases are never serialized into a vault, portable archive or recovery point.
Manual files and WebDAV archives have separate backup passphrases. Each WebDAV
endpoint, username and filename has its own saved backup passphrase and receipt.

When editing the WebDAV login, leave the password blank to keep it for the same
HTTPS host, port and username, including when changing the directory or filename.
Select **Remove saved password** to clear it. For a different host, port or
username, leaving the field blank saves an empty login password.

Remembering a passphrase is optional and initially off. A new export passphrase
must be confirmed twice. Changing it affects future archives only; old remote
history still needs its original passphrase. Restoring history never silently
replaces the saved current password. Local recovery needs the device key, not an
old backup passphrase. Forgetting a saved password leaves backups untouched.

When you opt in to remembering a new backup passphrase, MangoSSH keeps the
previous one until the destination file closes successfully or the WebDAV
write is confirmed. Cancelling a picker, abandoning a conflict or failing to
publish leaves the previous passphrase in place. If the backup succeeded but
the device could not store the new passphrase, keep a copy of it for recovery.

Password inputs are not saveable UI state. Mutable password buffers are cleared
after use. Leaving the backup page or locking the application invalidates pending
confirmations and releases pending plaintext. An in-flight blocking operation
finishes releasing its buffers before another operation may start.

## WebDAV publication

The configured filename remains the latest backup. Before overwriting it, its
existing ciphertext is archived unchanged in `.<filename>.history/`, using an
immutable `mssh-<time>-<uuid>.mssh` filename. Cleanup normally keeps the just-archived
version plus nine other recent versions, even after a clock change. MangoSSH
only removes recognized entries it saw before publishing. If a server has yet
to list the new archive, cleanup waits for a later backup. Concurrent uploads
can temporarily leave more than ten versions.

An unknown or changed remote ciphertext requires the user to download and merge,
or explicitly choose archive-and-overwrite. A target-scoped receipt records the
SHA-256 digest of a successfully imported or published head. Historical restores
do not acknowledge the current head.

Publication checks the remote again, probes conditional-write support using a
disposable object, archives the previous head, then writes with `If-Match` using
the strong ETag from GET. Creation uses `If-None-Match: *`. A 412 response requires
another check; there is no unconditional fallback. A lost response is verified
with a GET before deciding the result. A successful write followed by failed
history cleanup or receipt persistence is reported as partial success.

The server must support HTTPS, MKCOL, PROPFIND with Depth 1, PUT, DELETE and
conditional writes. Redirects and automatic request retries are disabled. XML
directory responses have byte and entry limits, reject DTD/entity declarations,
and cannot resolve entries outside the history directory. Failed cleanup is
retried after a later successful publication.

You start each WebDAV upload or restore manually. A merge preserves local
records that are missing from the backup.
