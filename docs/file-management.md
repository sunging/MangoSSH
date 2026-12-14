# Remote file management

The browser uses SFTP protocol operations without opening a remote shell. Files and
folders share an action menu; long-press starts a selection. Copy and cut remain
within the current connection. The task panel shows item outcomes after a partial
failure, and started tasks continue when the browser closes.

The single-row toolbar keeps Back and More visible. As space runs out,
**Filter and sort**, **Tasks**, **Upload**, then **Home directory** move into
**More**. This menu also contains creation, selection and platform actions.
The breadcrumb shows the current path. Pull down at the top to refresh, even
in an empty folder or after a failed listing. A failed listing also offers
**Retry**.

## Filtering and sorting a directory

Open **Filter and sort**, combine any of the following criteria and tap
**Apply**. Filtering runs on the device and covers only the entries already
loaded for this directory. A partial listing can contain up to 5,000 entries.
A search with no matches in that listing can miss files on the server.

- **Name contains** ignores case and matches part of the filename.
- **Type** distinguishes files, folders, symbolic links and other entries.
- **Size** uses ranges in MiB. **Last modified** offers the last 24 hours,
  7 days, 30 days or older files. Choose **Not reported** to find entries
  missing that information.

Sort by name, type, size or modification time. Name sorting keeps folders
first. Missing sizes and dates sort last in either direction. **Select all**
selects only matching loaded entries. Changing a filter drops hidden items
from the selection. Refreshing keeps these settings for the current directory.
Changing directories resets them. Choose **Clear filters and reset sorting**
to return to the default view.

## Uploads and downloads

Uploads have a 1 GiB limit per file. When the file provider reports a size,
MangoSSH checks it before opening the file or reserving the remote target.
The folder scan checks all known file sizes before creating any destination
directories. Unknown or inaccurate sizes are checked again as the bytes arrive.

Folder uploads and downloads first preview the whole folder, including the
destination, file count, subfolder count and total size. The preview also lets
you enable SHA-256 verification for the task. Existing-file replacements still
require their own conflict decision. Cancelling the preview creates no destination
folders or files.

Folder downloads initially suggest Internal storage and request that the system
picker show device storage, including on older DocumentsUI versions that hide it
by default. Choose any writable folder the system allows, including folders outside
Download. The initial location and storage visibility are picker hints; Android's
directory access restrictions still apply.

Opening a completed folder download opens the system document browser at the actual
downloaded subfolder, including when the provider adjusts its name. Folder tasks
skip the app chooser because some OEM file managers reject directory document URIs
or open a storage root instead. The app checks the directory and asks the provider
for a concrete document reference off the UI thread, falling back to the original
directory document when canonicalization is unsupported. It uses
`ACTION_OPEN_DOCUMENT` with `DocumentsContract.EXTRA_INITIAL_URI`; locating that
directory still depends on the system picker and provider supporting the hint.
You can browse subfolders and select a file to open with an app, or press Back to
return to the task. Browsing does not change the download destination or persist a
new storage grant. File viewers receive temporary read access only. Missing
directories and revoked access show a local-access error; an unavailable system
browser shows a folder-specific error. Single-file tasks keep their app chooser.

Single-file Download and Save as dialogs initially suggest Internal storage > Download through
the system storage document provider. Some OEM Downloads providers create a document
and advertise write support but reject every write mode. If opening the target fails,
the task explains how to retry with Save as and choose a writable location. Access
always uses the picker-granted URI; the app does not infer filesystem paths or request
broad storage permission. Failed writes and readback verification remain commit failures.

Download and Save as keep the complete suggested filename, including its original
extension and capitalization. Recognized extensions supply the device's matching
MIME type. Unknown, binary and extensionless names use an unspecified type so the
picker does not append a `.bin` suffix. Folder downloads use the same rules for
their child files. The system still handles duplicate names and returns the
actual destination URI.

All document-save actions (Download, Save as, backup export and key export) prefer
the device's platform Android DocumentsUI when it is available, keeping suggested
filenames intact, including dotfiles such as `.z`. Only an enabled, exported system
picker that the app can launch is selected. An already selected platform picker
remains preferred, and the existing dialog is the fallback when no platform picker
is available. The system-wide default is not changed, and saved files are not
renamed after selection.

## Recovering an interrupted transfer

Open the transfer sheet from the Hosts page. The speed and remaining time
estimate cover copying. Verification and the final write may still be pending
at 100%. During the final write, pause and cancel are unavailable.

A dropped connection can leave a task paused. Reconnect with the original
host profile, address, port, account, route and jump chain. The verified
server key must also match. For Quick Connect, return to the same node and
account. Reconnecting alone does not restart the transfer.

| Action | What happens |
| --- | --- |
| **Resume** for a file | MangoSSH checks the source and temporary file, then continues from the confirmed offset. |
| **Resume** for a folder | MangoSSH rechecks the source, keeps completed files and restarts the unfinished file. |
| **Restart from the beginning** | A paused task starts over if the source lacked size or modification time and the saved offset cannot be trusted. |
| **Retry** | A failed or cancelled task starts a new copy. Inspect the destination first if the final write failed or was interrupted. |

If the local document is unavailable, select the file or folder again to
start a new transfer. For unsaved changes in the text editor, see
[Local drafts](usage.md#local-drafts).

## Platform and access policy

The browser's platform choice lasts for the live connection. Auto recognizes
Windows drive paths; a POSIX-looking path alone does not establish the server OS.
Choose POSIX before editing permissions. Windows mode attributes are not an NTFS
ACL editor. Windows names are validated separately, and case-only renames require
an intermediate name chosen by the user.

POSIX copies to new names preserve ordinary mode bits and modification times.
Ownership and special bits are not copied. Windows copies inherit destination
directory ACLs. Existing-file copy replacement retains the target access policy;
direct overwrite requires a separate confirmation and may leave partial content
after interruption. A POSIX atomic move replacement retains the source policy.

Permissions support separate file and folder modes. Recursive changes exclude
links and special files, apply to files first, and finish with directories from
deepest to shallowest. Special bits are preserved per item unless explicitly
changed. No ownership changes are offered.

## Failure and traversal behavior

Recursive copy, delete and permission changes scan at most 2,000 items and 32
levels. An incomplete scan does not authorize writes. Confirmations belong to a
single task and metadata snapshot. The engine revalidates before executing and
stops on the first failure. It does not automatically retry destructive actions
after disconnect. Cancellation is disabled during a final commit.

Links are copied as links, including their original relative targets, and are
never traversed. Unsupported link creation stops the task. Directories are not
merged on conflict. Moves use rename only: a cross-filesystem failure does not
trigger copy-and-delete. The protocol and drive roots cannot be mutation targets.

SFTP v3 does not offer a transaction for a directory tree or a universal
compare-and-swap primitive. Revalidation detects observable changes but cannot
exclude every remote race. Completed effects remain visible after cancellation
or failure; a lost reply can leave the final remote outcome uncertain. Refresh
and inspect both locations before retrying.

## Validation isolation

`RemoteOperationManagerTest` uses an in-memory filesystem. Compose tests use
synthetic state and callbacks. `RemoteOperationsInstrumentedTest` requires the
disposable loopback fixture and creates random test directories. Linux POSIX
fixtures and Windows-stat projection fixtures exercise different semantics;
projection coverage is not a claim of testing a real Windows SSH server.

Existing device installations must retain their data: verify installed and
candidate certificates and versions, replace with `adb install -r -t`, invoke
instrumentation explicitly, and compare persistent-data summaries afterward.

### Verified on 2026-10-13

- JDK 17: both distributions passed unit tests, lint, debug APK builds and
  AndroidTest compilation, along with the required terminal/SSH module checks.
  The JUnit audit covered 199 suites and 966 tests, with no failures, errors or
  skips. Each app lint report had zero errors and eight unrelated warnings.
- No physical ADB device was connected. The existing API 37, x86_64, 16 KiB
  emulator passed 16 targeted tests per distribution. Nine UI tests also passed
  at each of 320 dp phone width and 1280 dp landscape tablet width; those tests
  include double-font permission and deletion dialogs.
- Both certificate-checked replacements preserved all 72 non-ProfileInstaller
  persistent files. The only changed file was Android's ProfileInstaller marker.
  The installed final F-Droid APK matched the built APK byte-for-byte.
- SFTP integration used disposable Linux Paramiko and Windows-stat projection
  fixtures. A separate fixture check passed parent-escape rejection, link
  preservation, rename and empty-directory removal. Physical-device and real
  Windows/OpenSSH coverage were subsequently added in the follow-ups below.
- Emulator display overrides were restored; task-owned fixtures and ADB reverse
  mappings were removed.

### Physical-device follow-up

- The connected Meizu 16th (API 27 / Android 8.1) passed all 16 targeted tests
  on each distribution, for 32 physical-device tests without failures or skips.
  These exercise management menus, multiselection, the editing entry point,
  large-font dialogs, and live SFTP rename/delete/copy/permission/link operations.
- Installed, candidate and local Studio debug certificates matched, and no
  version downgrade was required. Both installs used `adb install -r -t`.
  All 12 original persistent files were identical before and after both runs,
  including the full original-to-final comparison.
- Wireless ADB reverse failed on this connection. A temporary LAN relay admitted
  only this phone's IP and connected it to the same disposable Linux and
  Windows-stat projection fixtures. Real Windows server coverage was subsequently
  added below.
- The phone retains the verified F-Droid debug APK, whose installed bytes match
  the build output. The temporary relay and fixture processes were stopped;
  no app data was cleared.

### Real Windows/OpenSSH follow-up (2026-10-14)

- The physical Meizu phone passed five real-Windows tests on each distribution,
  for ten targeted tests without failures or skips. The test APKs compiled and
  both distribution lint tasks passed. Two earlier upload/replacement probes
  also passed before the expanded test runs.
- The server's native Windows OpenSSH SFTP executable operated on NTFS inside
  one freshly created UUID test directory under the authorized temporary path.
  Local OpenSSH handled existing authentication and strict host-key verification;
  production credentials and keys were never copied into test fixtures or APKs.
  The device-only bridge forwarded real SFTP responses and attributes unchanged,
  with only the initial home lookup redirected to the owned test root.
- Coverage included exclusive creation, rename, deletion, resumed upload and
  SHA-256 verification, safe direct replacement, preservation of existing target
  permission attributes, UTF-8 BOM/CRLF editing, concurrent edit rejection, and
  refusal to apply POSIX permissions in Windows mode.
- All 12 phone persistent files were identical across both runs. The phone
  retains the verified F-Droid debug APK. Test-only bridge processes were stopped,
  the remote UUID directory was removed after exact path/reparse-point checks,
  and the temporary parent directory's entry baseline was restored.
- No production implementation change was required. The new editing tests remain
  in the AndroidTest source set.
