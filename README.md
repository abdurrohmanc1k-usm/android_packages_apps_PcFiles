# PcFiles ("Files")

File manager for LineageOS for PCs (`lineage_pc_x86_64`). Kotlin + Jetpack Compose + Material 3 (wallpaper
colors), package `org.lineageos.pcfiles`, a privileged platform-signed app in `system_ext`. It replaces
DocumentsUI as the "Files" of the launcher and the taskbar; DocumentsUI stays the system file picker
(`OPEN_DOCUMENT`, `CREATE_DOCUMENT`, `OPEN_DOCUMENT_TREE`) and keeps its quick viewer (PcViewer).

| Part | Where | What |
|---|---|---|
| `PcFiles` | `src/`, `res/`, `etc/` | the Compose app (`android_app`, `platform_apis`, `certificate: "platform"`, `privileged`) |
| `PcFilesCore` | `core/` | the file manager's logic in plain Kotlin (no Android), tested on the host |
| `PcFilesCoreTests` | `core/tests/` | JUnit tests of the core (`java_test_host`) |

GNOME Files (Nautilus) was the reference for behavior and layout. No code, icons or other assets were taken
from it; the launcher icon is our own vector and the UI icons come from the Material icons library in the tree.

## Screenshots

Taken in QEMU/KVM at 1920x1080 from the live ISO.

![Files on the home folder.](docs/screenshots/15-files.png)

Files on the home folder, with the sidebar and the path bar.

![Tabs.](docs/screenshots/16-files-tabs.png)

Tabs: Ctrl+T opens one, the plus button too.

## What it does

- **Window**: sidebar, header bar, tabs and the folder view. Any number of windows: "New window" in the
  taskbar and the window menu opens another one (`PROPERTY_SUPPORTS_MULTI_INSTANCE_SYSTEM_UI`), Ctrl+N too
  (`NewWindowActivity`). Each window has its own tabs and history; only the first one of the process restores
  and saves the tabs of the last session. A folder another app asks for opens in the window that shows it
  (`documentLaunchMode="intoExisting"`), or in a new window. The window opens at 1100x720 dp in desktop mode.
- **Tabs**: Ctrl+T (opens Home), Ctrl+W (the last tab closes the window), Ctrl+Shift+T reopens the
  last closed tab, Ctrl+Tab / Ctrl+Shift+Tab and Ctrl+PageDown / Ctrl+PageUp, Alt+1..8 and Alt+9 (last). The tab
  strip is always on top, with a "+" after the last tab and a close button on hover; drag a tab sideways to reorder
  it, or drag it off the bar in any direction (about 56 dp), like Chrome or Windows 11 File Explorer: let go on
  the tab strip of any Files window (this one too) it goes where a line marks the spot, and a window left with
  no tabs closes; let go anywhere else (a folder view, the desktop) it opens in a window of its own at the
  pointer, with its back and forward history (the last tab of a window stays). The drag is a system drag
  (`DRAG_FLAG_GLOBAL_SAME_APPLICATION`, mime type `application/x-pcfiles-tab`, the tab as text from
  `TabSession.encodeTab`): only Files windows see it, and only their tab strips take it; middle click closes it, right click has New  tab, Reopen, Move tab to new window (the last tab of a window stays), Close other tabs, Close tab. Folders open in a new tab with Ctrl+Enter, the context menu or a middle click.
  Each tab has its own back and forward history.
- **Look**: the family look of the other PC apps (tonal icon tiles, pill rows, rounded dialogs and menus, Material You colors in light and dark); `ui/Design.kt` holds the shared pieces.
- **Sidebar**: Recent, Home, Documents, Downloads, Pictures, Music, Videos, Trash; then every mounted volume
  Android exposes (SD cards, USB drives, other partitions vold mounts), with a usage bar and an Eject button for
  removable ones, and the phones and cameras plugged in over USB (MTP and PTP), each with its name, which open in
  DocumentsUI; then the user's bookmarks (Ctrl+D or the menus; rename, remove). Right click opens, opens in a
  new tab or window, shows properties, empties the trash. The sidebar is resizable (drag its edge) and F9 hides it.
- **Path bar**: one button per folder from Home or the volume (or "Device" for paths outside storage). After going
  up, the deeper folders stay on the bar, dimmed, so you can go back down. Click the empty part or press Ctrl+L to
  type a location (`~`, `~/Music`, absolute, relative, `file://`); a file's path opens its folder with it selected.
  Crumbs take drops and have a context menu.
- **Views**: list (Name, Size, Type, Modified; in Recent and search results Location; in the trash Original location
  and Trashed on) with sortable columns (click again to flip) and resizable columns (drag their left edge); grid
  with previews of images, videos, album art, the first page of PDFs and icons of APKs. Ctrl+1 / Ctrl+2 or the
  header button switch views; Ctrl++ / Ctrl+- / Ctrl+0 or Ctrl+wheel zoom (4 list sizes, 5 grid sizes). Folders
  come first; names sort naturally ("file2" before "file10", accents and case ignored). Sorting is also in the
  view menu (for the grid). Folders show their item count as size. Scrollbars on the right.
- **Search**: typing a letter in a folder starts a search with it (Ctrl+F toggles the search bar). It searches the
  folder, or every folder below with "Subfolders"; matching ignores case and accents and every word must match.
  Results stream in and show their folder. In Recent and Trash it filters the list.
- **Selection**: click, Ctrl+click (toggle), Shift+click (range), Ctrl+Shift+click (add a range), a selection
  rectangle dragged from empty space (Ctrl adds), Ctrl+A, arrows / Home / End / PageUp / PageDown (Shift extends),
  Escape clears. A pill at the bottom right shows the selection and its size.
- **Touch** (touchscreen and stylus, DocumentsUI's model): a tap opens. A long press on an item selects it and
  starts selection mode: items show checkboxes and a tap toggles them (unselecting the last one ends it); keep
  the finger down after the long press and drag it over other items to select the ones in between (at the top
  or bottom edge the view scrolls). A long press on a selected item followed by a drag starts the drag and drop
  of the selection, to other apps too; lifting the finger instead opens the selection's menu. A long press on
  empty space opens its menu. A finger that moves before the long press scrolls. A touchpad is a mouse here
  (its events come from `SOURCE_MOUSE`, though Android reports its fingers as `TOOL_TYPE_FINGER`).
- **Clipboard and transfers**: Ctrl+C, Ctrl+X (cut items are dimmed), Ctrl+V, "Paste into folder", between tabs
  and windows, and with the desktop: Copy and Cut also go to Android's clipboard (the files' `content://` URIs,
  copy or cut in the clip's extras, `SystemClipboard`), and a window that gets the focus takes the files the
  desktop (or another app) put there; text copied elsewhere replaces them, as on a desktop. Copies and moves run in the app (not the window) with progress (a ring in the header; the popup
  lists each operation with bytes or items and a cancel button), and a foreground service with a notification when
  they last more than a second. Conflicts ask Replace (Merge for two folders) / Skip / Keep both / Cancel, with
  "Apply to all". A move within a volume is a rename; otherwise files are copied to a hidden `.name.part` file
  that replaces the target only when complete, then the source is removed. Pasting into the same folder makes
  "name (copy).ext".
- **Trash** (the same word everywhere: "Trash" for the place and "Move to trash" for the action, "Lixeira" and "Mover para a lixeira" in Portuguese; the desktop's menus use it too): Delete moves to the trash of the item's volume (freedesktop.org layout: `.Trash/files` and
  `.Trash/info/*.trashinfo` at the volume root, so trashing is a rename). The Trash place lists every volume's
  trash with where each item came from and when; Restore (the folders on the way are made again, a taken name gets
  a number), Delete permanently, Empty trash. Items that cannot go to the trash (a read-only volume) can be
  deleted permanently instead.
- **Copy as path**: "Copy as path" in the menu of files and folders (and of a path bar folder), Ctrl+Shift+C, puts
  the paths on the clipboard as text, one per line, as the Linux containers (PcTerminal) see them, so they paste
  into a shell or a file dialog there: the user's storage is the container's home, so
  `/storage/emulated/10/Download/a.txt` is copied as `~/Download/a.txt`; a volume vold mounts (SD card, USB drive)
  as `/media/<uuid>/...`; a path the containers do not see (a partition Disks mounts) as Android names it. Paths
  are copied as they are, without quotes. It replaces the files Copy and Cut put on the clipboard (`core/LinuxPaths`).
- **More operations**: Shift+Delete deletes permanently after a confirmation; F2 renames (the name without its
  extension is selected first); Ctrl+Shift+N new folder; Compress to zip; Extract here (one top folder comes out
  as it is, several items go into a folder named after the archive; entries pointing outside are refused);
  Properties (Ctrl+I or Alt+Enter: type, size counted live with items, location, modified, accessed, free space);
  Ctrl+Z undoes rename, move, copy, new folder, compress, extract and trash.
- **Drag and drop**: dragging items (by touch: a long press on selected items, then a drag) starts a system drag of `content://` URIs, so they go to other tabs (resting
  on a tab switches to it), folders, places, crumbs, other windows of the app and other apps. Within a volume
  items move, to another volume they are copied. Items dropped from other apps are copied in, unless their URI
  names a file of the user's volumes (the desktop's and the media store's URIs tell their path): those move or
  copy like the app's own.
- **Opening**: double click, Enter or a tap on a touchscreen opens with the default app ("Open with <app>" in the menu); "Open with other
  app" lists every app for the type, and each Linux app of the containers that opens it ("GIMP (Linux, debian)",
  from PcWayland's `LinuxAppsProvider`; `ACCESS_SHORTCUTS` reads it), which PcWayland's `OpenWithActivity` opens
  with the file (a file of the storage is the same path in the container's home; others are copied in first).
  Folders open in place. Share sends files to the share sheet. APKs go to the
  package installer. Files the app opens are listed in Recent with the files that changed lately (media store).
- **Hidden files**: Ctrl+H (shared by every window). Back / forward / up: Alt+Left / Alt+Right / Alt+Up,
  Backspace goes back, Alt+Home goes Home. F5 or Ctrl+R reloads (folders also reload by themselves through
  inotify). The main menu lists the keyboard shortcuts.
- Texts in English (`res/values`) and Brazilian Portuguese (`res/values-pt`).

## Network shares

The sidebar's **Network** section lists the saved connections and "Connect to server". A connection is a **mounted
folder**: `~/mnt/<name>`, that is `/storage/emulated/<user>/mnt/<name>` for apps (backed by
`/data/media/<user>/mnt/<name>`). Every app, the file pickers (DocumentsUI lists it like any folder, so the shares
reach other apps' pickers without a DocumentsProvider of our own) and the Terminal see it as a normal folder, so
browsing, opening (the kernel streams the file as the app reads it), copy and move with progress and cancel,
rename, delete and new folders are the ordinary operations. The folder exists only while the share is connected;
dropping files into or out of a share copies (a share counts as a volume of its own); Move to Trash does not apply
there (the trash is on the local volume), so Delete asks to delete for good. A `.nomedia` file in `~/mnt` keeps the
media scanner out of the shares.

| Kind | Server side | How it is mounted |
|---|---|---|
| Windows (SMB) | Windows, Samba, NAS: SMB 2 and 3, user and password, guest, optional domain, port | kernel `cifs`, mounted by `pc-sharesd`; the share is `share` or `share/folder` (`\\server\share` and `smb://server/share` also work); `DOMAIN\user` in the user field gives the domain |
| NFS | NFS 4.2, falling back to 3 | kernel `nfs`, mounted by `pc-sharesd`; a button lists the server's exports (RPC to its mount daemon, like showmount) |
| SFTP | any SSH server | [JSch](https://github.com/mwiede/jsch) in this app, mounted as FUSE |
| FTP, FTP with TLS | explicit TLS, or implicit on port 990 | [Apache Commons Net](https://commons.apache.org/proper/commons-net/) in this app, mounted as FUSE |
| WebDAV, WebDAV secure | Basic login or none | own HTTP/1.1 client (`shares/HttpLink`), mounted as FUSE |

- **Adding**: the form takes the kind, name, server, port (empty is the default), folder, guest or user and
  password, the domain (SMB) and "Connect when I sign in". "Find servers" lists what is on the network: the
  names machines announce with mDNS (`_smb`, `_sftp-ssh`, `_ftp`, `_nfs`, `_webdav`, `_webdavs`), plus a scan of the
  local subnet (up to a /24) for the ports of SMB, NFS, SFTP and FTP; Windows machines found that way give their name
  by NetBIOS (UDP 137). WS-Discovery is not used.
- **Passwords** are encrypted with an AES-256 GCM key in the Android Keystore (`ShareVault`; the connection's id is
  the associated data) and only the encrypted text is saved in the preferences. They are handed to `pc-sharesd`
  over its socket for a mount and never written anywhere else. SFTP remembers the server's key the first time and
  refuses a different one before sending the password; editing and saving the connection trusts the new key.
- **Mounting** (`pc-sharesd`, `daemon/`): a root service like Disks' `pc-disksd`; init starts it when the boot
  completes and the app starts it with `ctl.start`. It serves only Files' own uid of any user (read from
  `packages.list`, as `pc-disksd` does) and mounts at `/data/media/<uid/100000>/mnt/<name>` with `nosuid,nodev,noexec`
  and the label `media_rw_data_file`, owned by `media_rw` (the storage service reads it; `noperm` for cifs,
  access control is the server's). It gets numeric addresses only (the app resolves names), refuses names with
  `/` and options that would add mount options (a comma in the password is doubled as cifs wants), and unmounts
  every share of a user that stopped (its emulated storage, `/mnt/user/<id>/emulated`, is no longer mounted), a
  few seconds after logout. Init unmounts the rest at shutdown. Unmount fails with "in use" while an app has a file
  open; the app reports it.
- **SFTP, FTP, WebDAV** have no kernel client, so Files serves them: `pc-sharesd` opens `/dev/fuse`, mounts it on
  the folder and passes the descriptor to the app, and `FuseServer` (`core/`, plain Kotlin) answers the kernel with
  calls on a `ShareStore` (`SftpStore`, `FtpStore`, `WebDavStore`). Files are read in 1 MiB pieces; a file opened for
  writing is kept in a temporary file in the app's cache and sent when it is closed. A foreground service
  (`ShareService`) keeps the process alive while any is mounted; if the app dies the mount is dead until Files starts
  again and unmounts it.
- **Reconnecting**: connections marked "Connect when I sign in" are mounted by `ShareBootReceiver`
  (`BOOT_COMPLETED` of the user, after the storage is unlocked).
- **Kernel**: SMB and NFS need `CONFIG_CIFS=y` and `CONFIG_NFS_FS=y` (`device/pc/pc_x86_64/kernel/config.d/netshares.config`).

## Cloud storage

Cloud accounts are connections like the network shares (same form, same Network section of the sidebar, same
`~/mnt/<name>` folder served through FUSE by a `ShareStore`), so browsing, open, copy, rename, delete and new folder
work as for any share. Their icon is a cloud.

| Kind | How it signs in | Store |
|---|---|---|
| Nextcloud or ownCloud (also "secure") | **Login flow v2**: "Sign in with the browser" opens the server's page, the person signs in there and the app collects an app password by polling; no password is typed into Files | `NextcloudStore`: WebDAV at `remote.php/dav/files/<user>` through `WebDavStore` |
| Google Drive | the system's Google account (`AccountManager`, Google Play services or microG) | `DriveStore`: Drive v3 REST, ranges for reads, resumable uploads, Delete goes to Drive's trash |
| OneDrive | OAuth 2 with PKCE in the browser (redirect `http://localhost:53682/`); the refresh token is saved like a password | `OneDriveStore`: Microsoft Graph, by path, upload sessions, recycle bin |
| Dropbox | same, with `token_access_type=offline` | `DropboxStore`: API v2, upload sessions, deleted files |
| Any WebDAV server | the existing WebDAV kinds | `WebDavStore` |

- **Credentials** go to `ShareVault` (AES-256 GCM key in the Android Keystore), like every share password. Drive has
  no password: tokens come from the account manager and are cached in memory only.
- **Subfolder installs** (https://example.org/cloud): the "Folder of the site" field holds `/cloud`.
- **Google Drive** is shown in the form only when `config_google_client_id` (`res/values/strings.xml`, empty by
  default; a product overlay of `org.lineageos.pcfiles` sets it) is not empty and the system has a Google
  authenticator. Files needs no secret: Google checks the app's package name and signing key against an OAuth client of
  type Android. The owner registers, in Google Cloud: a project with the Drive API on; an OAuth consent screen with the
  scope `https://www.googleapis.com/auth/drive` (restricted: public use needs Google's verification, before it only
  listed test users can sign in); an OAuth client of type **Android** with package name `org.lineageos.pcfiles` and the
  SHA-1 of the platform release certificate (`keytool -printcert -file platform.x509.pem`); then puts that client's ID
  in the overlay. microG ships the same Google authenticator (`AuthManager`), so the same flow applies; it is untested
  there. Google Docs, Sheets and Slides are not listed (no bytes to read).
- **Pinned folders**: Add to bookmarks (Ctrl+D) works for any folder, local or inside a share. Clicking one inside a
  share that is not connected connects it first.
- **Offline folders**: "Keep offline" on a folder (or on a connected account) copies it to `Cloud/<connection>/<folder>`
  and lists it in the sidebar's **Offline** section with its state (waiting, syncing, synced, failed) and the
  conflicts kept. A WorkManager job (`OfflineWorker`) runs every 6 hours on an unmetered network, and also on the
  charger when "Sync only while charging" is on in the entry's menu; "Sync now" runs at once on any network. The sync
  (`OfflineSyncer`, `core/`) reads the server by itself, so the share need not be mounted. A file changed on one side
  goes to the other; changed on both, the local file is renamed `name (conflict <date>).ext`, the server's file comes
  down under the name, and both are on both sides. A file deleted on the server is deleted here unless it changed here;
  a file deleted here comes back. "Stop keeping offline" leaves the local copy as an ordinary folder. Only connections
  served by the app (not SMB or NFS) can be kept offline.
- **File pickers**: `CloudDocumentsProvider` (`org.lineageos.pcfiles.cloud`, readable only by the system's picker)
  lists each cloud account as a root of DocumentsUI and other apps' pickers: browse, open (downloaded to the cache),
  save (uploaded when the app closes the file), create, rename and delete.
- **Permissions**: `GET_ACCOUNTS_PRIVILEGED` (privapp entry) lists the Google accounts; WorkManager adds its own.
  `Android.bp` gains `androidx.work_work-runtime`.
- **OneDrive and Dropbox** show in the form only when the overlay sets `config_onedrive_client_id` or
  `config_dropbox_app_key`. OneDrive: Entra app registration, platform "Mobile and desktop applications", redirect
  `http://localhost`, delegated permissions `Files.ReadWrite`, `offline_access`, `User.Read`, accounts "any
  organizational directory and personal Microsoft accounts", public client flows allowed. Dropbox: app with "Scoped
  access" and "Full Dropbox", redirect `http://localhost:53682/`, permissions `files.metadata.read/write`,
  `files.content.read/write`, `account_info.read`; production status needs Dropbox's approval above 50 users.
- **Google scope**: `config_google_drive_scope` is full Drive by default; `https://www.googleapis.com/auth/drive.file`
  needs no restricted-scope verification but shows only the files Files itself creates.
- **Later**: Nextcloud single sign on through the Nextcloud app (its AIDL service, GPL-3.0-or-later library), Box,
  pCloud, Google Docs export, an offline file-level state badge.

## Storage access

The app reads and writes the user's volumes with `java.io` under its all files access
(`MANAGE_EXTERNAL_STORAGE`, granted to platform-signed apps; if its app op is not allowed yet, the app allows it
itself with `AppOpsManager.setMode`, which `MANAGE_APP_OPS_MODES` permits, and as a last resort shows a button to
the Settings page). Paths come from `StorageManager.getStorageVolumes()` of the running user, so with HSUM the
home is `/storage/emulated/10`; nothing assumes user 0.

Partitions that Disks (`packages/apps/PcDisks`) mounts are volumes too. Its service mounts them under
`/mnt/pcdisks/<label>`, and the mounts reach this app's mount namespace by propagation, so `StorageAccess` reads
them from the app's own `/proc/self/mountinfo` (`core/DiskMounts`); a background thread waits on that file
(`POLLPRI`, which the kernel raises on every mount change) and refreshes the sidebar. A folder named after its
partition (`sda1`, `nvme0n1p3`) is shown as "<size> volume". Their eject button sends the ordered broadcast
`org.lineageos.pcdisks.action.UNMOUNT` (extra `path`) to Disks, whose result code says whether it worked.

Phones and cameras on USB (MTP and PTP) have no mounted volume. `MtpDevices` reads the roots of the system's MTP
documents provider (`DocumentsContract.buildRootsUri("com.android.mtp.documents")`, the list DocumentsUI shows)
on a background thread and watches that URI with a `ContentObserver`, as DocumentsUI's `ProvidersCache` does, so
a device appears under Devices when it is plugged in and goes away when it is unplugged. A click opens the
device's root in DocumentsUI (`ACTION_VIEW` of `vnd.android.document/root`), which browses and copies its files.

`FileShareProvider` (`org.lineageos.pcfiles.files`, not exported) serves the files other apps open, receive or get
dragged, only under the user's volumes, through URI grants.

## System integration

- `MainActivity` declares `MAIN`/`LAUNCHER`/`APP_FILES` (with `DEFAULT`, which the taskbar's
  `default_workspace_desktop.xml` resolves with `MATCH_DEFAULT_ONLY`), and handles `VIEW` of
  `vnd.android.document/root` and `/directory` (the external storage provider's roots and folders, as Settings'
  storage page sends them), `file://` folders (`inode/directory`, `resource/folder`) and `VIEW_DOWNLOADS`, at
  priority 10 (a privileged app's priority counts, so it wins over DocumentsUI). A `content://` URI whose provider
  tells the path (the desktop's folders, the media store's) opens that folder; folders of other document
  providers are passed on to DocumentsUI. `org.lineageos.pcfiles.extra.PATH` opens a folder and
  `org.lineageos.pcfiles.extra.SELECT` selects an item in it (the desktop's "Show in Files").
- `TrashActivity` is an alias of `MainActivity` named "Trash" with its own icon (`ic_trash`, a light gray symbolic trash can with no background, like the minimal folder icons), the entry the
  desktop's Trash icon starts (Launcher3 places it once, see its README): the window opens on the Trash place,
  and `org.lineageos.pcfiles.extra.EMPTY_TRASH` (boolean) also asks to empty it, with the usual confirmation.
  `org.lineageos.pcfiles.extra.PLACE` (`recent` or `trash`) opens a place that is not a folder.
  `org.lineageos.pcfiles.extra.TAB` (internal, `NewWindowActivity`) carries a tab moved to a new window with its
  history; a dragged tab's window also gets launch bounds at the drop point.
- `TrashService` (action `org.lineageos.pcfiles.action.TRASH`, protected by the signature|privileged
  permission `org.lineageos.pcfiles.permission.TRASH_ITEMS`) moves the URIs in the intent's ClipData to the Trash, like Move
  to Trash, without opening a window. It is what the desktop's Trash icon calls when files are dropped on it.
- The sidebar lists Desktop, the folder whose files the desktop (Launcher3 of LineageOS for PCs) shows.
- `etc/pcfiles-sysconfig.xml` (`system_ext/etc/sysconfig`) disables DocumentsUI's `.LauncherActivity` alias with
  `<component-override>`, so there is one "Files" in All Apps.
- `MANAGE_DOCUMENTS` (signature|role, granted by the platform signature, no privapp entry) reads the MTP
  provider's roots; `<queries>` names its authority so the provider is visible to the app.
- `etc/privapp-permissions-pcfiles.xml`: `MOUNT_UNMOUNT_FILESYSTEMS` (eject; Disks' unmount receiver also
  requires it).
- `etc/default-permissions-pcfiles.xml`: `POST_NOTIFICATIONS` (progress of long operations).

## Code

- `core/` (plain Kotlin, no Android): `Paths`, `Locations` (history, location field, up), `Places` and
  `StorageRoots`, `Breadcrumbs`, `FolderTabs` and `TabSession`, `Sorting` (natural order, columns), `Selection`
  (with keyboard, rubber band, touch selection mode and drag select), `Shortcuts` (the key table, keys allowed while typing, type to search),
  `FileTypes`, `Zoom`, `Bookmarks`, `Transfers` (clipboard, rules, drop policy, conflict names), `NameRules`,
  `Formats` (sizes, dates, search matching), `Uris` (content URI paths, external storage document ids),
  `DiskMounts` (Disks' mounts in mountinfo), and the
  file system side: `TransferEngine`, `Trash` (`TrashCan`, `TrashCans`, `TrashInfo`), `FileSystem` (lister,
  deleter, stats, search, recent), `ZipArchives`, `Undo`.
- `core/` network shares: `Shares` (connections, protocols, rules, the pc-sharesd line protocol), `FuseServer`
  and `ShareStore` (the FUSE protocol over a remote file system), `ShareDiscovery` (NetBIOS names, NFS exports).
- `src/shares/`: `ShareManager`, `ShareRepository`, `ShareVault`, `DaemonLink`, the stores, `HttpLink`,
  `ServerFinder`, `ShareService`, `ShareBootReceiver`. `daemon/`: `pc-sharesd` (C), its `.rc` and SELinux files.
- `src/`: `FilesApplication` and `FilesServices` (what every window shares), `FilesViewModel` (one window: tabs,
  listings, search, selection, the command table), `FileJobs`/`FileOperations`/`JobService` (operations),
  `StorageAccess`, `MtpDevices` (phones and cameras on USB), `FilesSettings`, `FileShareProvider`, `FileLauncher`,
  `Thumbnails`, `FolderSources` (inotify watcher, recent files), `MainActivity` (intents), and the Compose UI in
  `ui/`.

## Tests

```sh
core/run_tests.sh                        # JUnit tests of core/ with external/kotlinc and JUnit from prebuilts
python3 -m unittest discover -s tests    # UI strings: both languages, plurals, placeholders, no em dash, every id used exists
tools/typecheck.sh                       # compiles core + Compose UI against the prebuilts (needs a previous build's out/)
make -C daemon                           # host build of pc-sharesd with -Wall -Wextra -Werror (no mounts as a normal user)
```

`core/run_tests.sh` runs every `class ...Test` declared in `core/tests` (file system tests use temporary
folders). `tools/typecheck.sh` needs the framework, MediaProvider module (MediaStore, PdfRenderer) and coroutines
jars of a previous build in `out/soong/.intermediates`; it builds no APK. In Soong the core tests are
`PcFilesCoreTests` (`atest`-able).

## Build integration

- local manifest: `<project path="packages/apps/PcFiles" name="android_packages_apps_PcFiles" remote="pc" revision="lineage-24.0" />`
- `device.mk`: `PRODUCT_PACKAGES += PcFiles` (pulls `privapp-permissions-pcfiles.xml`, `pcfiles-sysconfig.xml` and
  `default-permissions-pcfiles.xml` and `pc-sharesd` through `required`)
- network shares: `BoardConfig.mk` adds `packages/apps/PcFiles/daemon/sepolicy/private` to
  `SYSTEM_EXT_PRIVATE_SEPOLICY_DIRS`; the local manifest has `external/jsch` and `external/apache-commons-net`
  (forks of mwiede/jsch and apache/commons-net with an `Android.bp`); the kernel needs `config.d/netshares.config`

## Limits

- Not built with Soong or run on a device yet: only the host tests and the host typecheck have run.
- Only zip archives are compressed and extracted (java.util.zip); other archives open with whatever app handles
  them.
- Phones and cameras on USB are browsed in DocumentsUI, not in this app's own tabs.
- Shares: SMB needs the share's name (shares are not listed from the server); NFS gets the person's uid only
  through the server's own mapping (use `all_squash` or open permissions); SFTP has password and
  keyboard-interactive login only (no key files); FTPS and WebDAV trust only the system certificates; WebDAV has
  Basic login only and does not follow redirects; Kerberos is not supported.
  The SFTP, FTP and WebDAV mounts and the mounts' visibility through MediaProvider's FUSE are not tested on a device.
- The selection rectangle (mouse) selects among the items on screen; it does not scroll the view. The touch
  drag select does.
- Ctrl and Shift do not change what a drop does (the system drag carries no keys): within a volume items move,
  across volumes they are copied. Use the clipboard for the other one.
- Recent is files changed lately (media store) plus files opened from this app, not every app's recent files.
- SELinux: the device is permissive; the app runs as `platform_app` and its access under enforcing is not checked.

## License

Apache License 2.0, see [LICENSE](LICENSE). Copyright 2026 Mateus Seiboth. Third-party code keeps its own
license (see Credits).

## Credits

This app is part of LineageOS for PCs and builds on:

- [LineageOS](https://lineageos.org) ([GitHub](https://github.com/LineageOS)): the platform and build tree.
- [The Android Open Source Project](https://source.android.com): the framework, the Kotlin compiler and the
  Jetpack Compose and AndroidX prebuilts it is built with.
- [JSch](https://github.com/mwiede/jsch) (mwiede's maintained fork of JCraft's JSch, BSD-style license): the SFTP
  client of the network shares.
- [Apache Commons Net](https://commons.apache.org/proper/commons-net/) (Apache-2.0): the FTP and FTPS client.
- [GNOME Files (Nautilus)](https://apps.gnome.org/Nautilus/): the behavior and layout reference; no code or
  assets were taken from it.
- [freedesktop.org Trash specification](https://specifications.freedesktop.org/trash-spec/latest/): the layout
  of the trash folders.

Thanks to everyone behind these projects. Files taken from them keep their original licenses and copyright notices.
