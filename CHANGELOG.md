# Changelog

## [0.12.0](https://github.com/sunging/MangoSSH/compare/v0.11.0...v0.12.0) (2026-12-28)


### Features

* **terminal:** show the shortcut bar with the on-screen keyboard ([2cb1e7f](https://github.com/sunging/MangoSSH/commit/2cb1e7f80855594032af97852f47b7520294e3ab))
* **terminal:** show the shortcut bar with the on-screen keyboard ([5f305da](https://github.com/sunging/MangoSSH/commit/5f305da63da7448f53b16ae24c84b993483dbb78))
* **updates:** show localized release highlights in GitHub builds ([d19a804](https://github.com/sunging/MangoSSH/commit/d19a804262beaa34ec5f606edc092acdbe762c54))


### Bug Fixes

* **mosh:** pass the connected peer address to mosh-client ([2033171](https://github.com/sunging/MangoSSH/commit/20331718c471827539c0c0aa30fbc46fc7b45fa6))
* **mosh:** pass the connected peer address to mosh-client ([8a7d73f](https://github.com/sunging/MangoSSH/commit/8a7d73f2d2061fbd4fab39e1a4163d5b7c2bef4c))
* **mosh:** retain the SSH peer address across remote disconnects ([ec9c981](https://github.com/sunging/MangoSSH/commit/ec9c981f37a33a5133a54584aab14b0ca379bbcf))
* **terminal:** clear one-shot modifiers when the IME hides the shortcut bar ([20b5fe6](https://github.com/sunging/MangoSSH/commit/20b5fe66fcda986f5bc1087e7751aa4f6b0fd0a8))
* **tmux:** force UTF-8 when attaching to workspaces ([eb69e9a](https://github.com/sunging/MangoSSH/commit/eb69e9ac52ec1c2c316b63e2891f23fa3afa3c88))

## [0.11.0](https://github.com/sunging/MangoSSH/compare/v0.10.0...v0.11.0) (2026-12-14)


### Features

* **browser:** filter loaded entries and scope selection to the displayed view ([f8d2b57](https://github.com/sunging/MangoSSH/commit/f8d2b57c390fce4db967808795f0c4ab46e0f35e))
* **editor:** recover encrypted local drafts and guard delayed actions ([b1a116d](https://github.com/sunging/MangoSSH/commit/b1a116d5e5c9091706136cbd3d0e1c97ebef6d97))
* **forwarding:** own listener transitions and support confirmed restarts ([9bbd111](https://github.com/sunging/MangoSSH/commit/9bbd11169a649c140ee46c23b144a795b84bed5a))
* **hosts:** filter favorites and assign device-local shortcut presets ([6ee71bc](https://github.com/sunging/MangoSSH/commit/6ee71bcb07f242752eac9114d80e5e69475aadb2))
* **shortcuts:** separate host defaults from session presets ([5023687](https://github.com/sunging/MangoSSH/commit/5023687638ea6513bd92cd2c1e318e2daed5b9b9))
* **terminal:** add default immersive mode and shortcut bar visibility settings ([9454abf](https://github.com/sunging/MangoSSH/commit/9454abfe318e7e27c6ae7d58e2eb15ba7f1af2a2)), see [#74](https://github.com/sunging/MangoSSH/issues/74)
* **terminal:** add keyboard, mouse wheel and opt-in volume key zoom ([7bd9f9e](https://github.com/sunging/MangoSSH/commit/7bd9f9e5f830cf651f6bc531a5b079858bde18bb))
* **terminal:** polish long-press toolbar and chrome menus ([936a480](https://github.com/sunging/MangoSSH/commit/936a48021dd99472633823c09e07242c870fac59))
* **terminal:** preview and insert saved snippets in SSH and Mosh sessions ([ed609ec](https://github.com/sunging/MangoSSH/commit/ed609ec202fcc63e5120f8458e511cec236dea74)), see [#77](https://github.com/sunging/MangoSSH/issues/77) ([#78](https://github.com/sunging/MangoSSH/pull/78))
* **terminal:** search scrollback, switch sessions and batch shortcut input ([7f2d955](https://github.com/sunging/MangoSSH/commit/7f2d9558cb1842ced0a36789d81e2a11ec930cf8)) ([#76](https://github.com/sunging/MangoSSH/pull/76))
* **transfers:** report copy stages, throughput and safe restart choices ([78388bb](https://github.com/sunging/MangoSSH/commit/78388bb5db438c6468c2494b25bbc980a3eebb5a))


### Bug Fixes

* **auth:** group private key details in the credential editor ([15f0bd6](https://github.com/sunging/MangoSSH/commit/15f0bd6e857c7e21da6a7806507e45dd8ec36519))
* **backup:** acknowledge only committed writes and protect archived versions ([c1f1ba1](https://github.com/sunging/MangoSSH/commit/c1f1ba108d8aa6593273ecf6f6f203abbee718ce))
* **browser:** release pending reads after cancelled authentication ([6d1dd83](https://github.com/sunging/MangoSSH/commit/6d1dd8328fdabc7b8b7fb15e6238f5e52b7f22f8))
* **diagnostics:** format SSH packet ages as relative durations ([5257013](https://github.com/sunging/MangoSSH/commit/525701372f8e75b566255931be980d47d04ae0b8))
* **editor:** guard unread drafts and recover verified quick connections ([8c31bbe](https://github.com/sunging/MangoSSH/commit/8c31bbe321c4fe0ab0bd3a663a233350389379af))
* **files:** preflight upload limits and protect open streams at capacity ([72b28af](https://github.com/sunging/MangoSSH/commit/72b28afc89e13481af812df3b607807a00f7c1a5))
* **forwarding:** fence recovery by saved target, carrier and user intent ([afb9d17](https://github.com/sunging/MangoSSH/commit/afb9d17c33a8f42ddab277dafe31661b05b0f392))
* **forwarding:** place the copy action beside the listening address ([e8063ba](https://github.com/sunging/MangoSSH/commit/e8063bae264ef8417edc93c10fae054d5aceaed7))
* **forwarding:** wait for concurrent listener shutdown before reporting stopped ([314a810](https://github.com/sunging/MangoSSH/commit/314a810701d03fc23719f1b937c54d1034afcad2))
* **hosts:** show a compact favorite star beside the host name ([c2ab233](https://github.com/sunging/MangoSSH/commit/c2ab23364c52fa1208e778f307e0adc769e56185))
* **i18n:** use quantity-aware draft and terminal messages ([ec66bfe](https://github.com/sunging/MangoSSH/commit/ec66bfe8cc1099c7b4b579377c712e710cfa3b06))
* **import:** keep the first jump match visible with the keyboard open ([7ae2c39](https://github.com/sunging/MangoSSH/commit/7ae2c393578ab080325bdc18bf62afbd27c5c429))
* **reconnect:** direct unsaved peers to explicit device selection ([6b2fcec](https://github.com/sunging/MangoSSH/commit/6b2fcec47623ff2595199e952be99f927b92508a))
* **session:** prevent a crash during concurrent SSH shutdown ([f63d880](https://github.com/sunging/MangoSSH/commit/f63d880212de046b1f4589962fc3849a460f8d1f)) ([#75](https://github.com/sunging/MangoSSH/pull/75))
* **settings:** add missing cbssh, Bouncy Castle, and libvterm notices ([a333b46](https://github.com/sunging/MangoSSH/commit/a333b46a9ff7e427957ab8017bb609c03d2d0c67))
* **sftp:** distinguish a stopped channel from caller cancellation ([d0131e4](https://github.com/sunging/MangoSSH/commit/d0131e46e699f87ea3bfd04ebe300e15b0aa29a8))
* **terminal:** align key input, anchor scrollback and confirm links ([85d301c](https://github.com/sunging/MangoSSH/commit/85d301c546690123e1e5f680c2c663d669815ed1))
* **terminal:** clarify scroll-to-bottom icon and add find bar tooltips ([07a55f4](https://github.com/sunging/MangoSSH/commit/07a55f4df331cb99ee8f79a99ad8ba6016e53f12))
* **terminal:** focus the editor before the replacement window gains input ([9baddc2](https://github.com/sunging/MangoSSH/commit/9baddc2ad25753401e9c8d45ebec2c718c598944))
* **terminal:** handle mouse wheel scrolling without a drag ([a81bb0c](https://github.com/sunging/MangoSSH/commit/a81bb0c76623a2c0ac4e45b1da39f070be0f7ba8))
* **terminal:** recover an unconfirmed keyboard request after rotation ([f2caf94](https://github.com/sunging/MangoSSH/commit/f2caf94ee09a307e8633b2a98aef13c827576997))
* **terminal:** require a previous tap for word selection ([cd8bc67](https://github.com/sunging/MangoSSH/commit/cd8bc67d68598737c0b8268b6b59ecfd78adbf87))
* **termlib:** discard interrupted pinch zoom previews ([cb11915](https://github.com/sunging/MangoSSH/commit/cb11915ff94df8b8195386766ea07baabf7b10ab))
* **tsnet:** classify readiness timeouts and refresh foreground ownership ([308e2c5](https://github.com/sunging/MangoSSH/commit/308e2c5b8d4e051624b45594c48cbf495f6a9774))
* **updates:** require opt-in for automatic GitHub checks ([d6e1fbe](https://github.com/sunging/MangoSSH/commit/d6e1fbe89849f648588eb992ff4013f5cc137d6a))


### Performance Improvements

* **vault:** index jump validation and render OpenSSH previews lazily ([abe54a9](https://github.com/sunging/MangoSSH/commit/abe54a9c8a14a6230068f2f3d35bbb769eaad158))


### Dependencies

* **tsnet:** update embedded Tailscale to 1.106.5 ([e98e15e](https://github.com/sunging/MangoSSH/commit/e98e15e2bac0a708511a0e92cfa0997b43a48e4b))

## [0.10.0](https://github.com/sunging/MangoSSH/compare/v0.9.0...v0.10.0) (2026-12-04)


### Features

* **security,ui:** add screen protection toggle, harden PIN/WebDAV UX and background forward recovery ([bd093ae](https://github.com/sunging/MangoSSH/commit/bd093aec3121de0cd743bec1bdc857b8006eef25))
* **terminal:** make paste confirmation configurable ([dd6fbfa](https://github.com/sunging/MangoSSH/commit/dd6fbfa5d347299a31279290d354d84f0e211ccb)), closes [#64](https://github.com/sunging/MangoSSH/issues/64)


### Bug Fixes

* **browser:** retain upload selections across screen recreation ([dd3c70c](https://github.com/sunging/MangoSSH/commit/dd3c70c28562dca925286c0ba95b852e2e0f1147))
* **cbssh:** drain forwarded data after a peer channel close ([ace1531](https://github.com/sunging/MangoSSH/commit/ace15315e25dcc7366e765f8cf8c9e065320dcab))
* **cbssh:** harden packet logging, agent framing, crypto, timeouts and cleanup ([03bc413](https://github.com/sunging/MangoSSH/commit/03bc413d53554d2bb5a12e62021f51730f7982eb))
* hide terminal keyboard when returning to hosts ([#63](https://github.com/sunging/MangoSSH/issues/63)) ([7d4fe34](https://github.com/sunging/MangoSSH/commit/7d4fe3458be8c9f7d6e67b43373e87a7642c7dcc))
* **import:** isolate malformed SSH config host sections ([ece599c](https://github.com/sunging/MangoSSH/commit/ece599c7de510a3da6fbd76a56044ba96d7701e4))
* **mosh:** pass an explicit environment to the native client ([0f76ea2](https://github.com/sunging/MangoSSH/commit/0f76ea2685d53f2d328c5d84171e1eaf305a7747))
* **notification:** use a separate icon for notifications ([9221d6e](https://github.com/sunging/MangoSSH/commit/9221d6ec54913bd6c3e01c51d79b03037d7e2ce7))
* **security,native:** harden app lock, mosh pty bridge, tsnet, backup and updater ([bd4aeb4](https://github.com/sunging/MangoSSH/commit/bd4aeb45ab62e78eb518c287d16e3329e90295d8))
* **session:** resolve foreground service, forwarding, ssh and file-transfer races ([0b07a2b](https://github.com/sunging/MangoSSH/commit/0b07a2bbd524244c7522f638037c940ac1a88f61))
* **termlib:** retain the complete sixteenth CSI parameter ([919c174](https://github.com/sunging/MangoSSH/commit/919c17437272ea721f8bff68f6798875fd0defdf))
* **termlib:** update libvterm to termlib 0.3.15 and fix resize/close bugs ([86e0738](https://github.com/sunging/MangoSSH/commit/86e0738ea0bd3eeeb8492543ee34f0e7d7f3ff8d))
* **transfers:** preserve staged data and recheck SAF destinations ([90781d1](https://github.com/sunging/MangoSSH/commit/90781d179eb8139edd6538921051f917c8a4a9b5))
* **tsnet:** serialize backend lifecycle and recover cancelled retries ([9bf2414](https://github.com/sunging/MangoSSH/commit/9bf24140f423c8cc919091040d2b0346cb20df3b))
* **ui,ci:** fix UI crashes/rotation bugs, enable R8 line numbers and isolate release signing ([c148d2b](https://github.com/sunging/MangoSSH/commit/c148d2ba66732387c06c7e85e90ef903004944c7))
* **vault:** preserve conflicting legacy RSA host keys ([c39a832](https://github.com/sunging/MangoSSH/commit/c39a832adc2aff5e5687082c2ede1b95373ddca1))
* **webdav:** scope saved passwords to the approved HTTPS account ([c5e67be](https://github.com/sunging/MangoSSH/commit/c5e67be6174206882655b0104d76a56e765ad7dd))


### Performance Improvements

* **session:** zero-alloc editor sizing, SFTP channel reuse/pipelining and cache throttling ([f32208f](https://github.com/sunging/MangoSSH/commit/f32208f6e5e76c1196a171d8ce333439239cb24f))

## [0.9.0](https://github.com/sunging/MangoSSH/compare/v0.8.2...v0.9.0) (2026-11-21)


### Features

* **mosh:** configure per-host server commands ([48d779f](https://github.com/sunging/MangoSSH/commit/48d779f5fef4981ad6ca793fdf3eec81fa159c5d)), closes [#57](https://github.com/sunging/MangoSSH/issues/57)
* streamline PIN screens and auto-unlock ([e9442f9](https://github.com/sunging/MangoSSH/commit/e9442f97edf2651488cf04088e39c95e11782b06))


### Bug Fixes

* **files:** validate transfers and preserve remote editor drafts ([d800787](https://github.com/sunging/MangoSSH/commit/d800787d5833723666386a4f669676f085ec1d34))
* harden terminal, backup, and remote sessions ([de58d42](https://github.com/sunging/MangoSSH/commit/de58d42714e08602435ca85231b98d52546fc8f7))
* keep the PIN keypad reachable in short windows ([3235c5a](https://github.com/sunging/MangoSSH/commit/3235c5ad39525cf50a6ff955051f3c088e66757b))
* **security:** bind backup authorization and serialize PIN changes ([f591e5d](https://github.com/sunging/MangoSSH/commit/f591e5d7031e7d9c4be0a9c1030dcc8e221385cb))
* **ssh:** preserve Mosh companion identity and handshake time ([9570b95](https://github.com/sunging/MangoSSH/commit/9570b95ff71abfc5e050aeb6b9b8cf9d0ebef1fb))
* **terminal:** clarify shortcut key selection ([7013b6f](https://github.com/sunging/MangoSSH/commit/7013b6f36de1212a99a442a93869224ea4d72a4f)), closes [#57](https://github.com/sunging/MangoSSH/issues/57)
* **terminal:** preview and guard terminal paste ([9d0b069](https://github.com/sunging/MangoSSH/commit/9d0b0698edcfab3b3f8f4efa42aace9a3edbc25f))
* **tsnet:** settle logout and adapt status polling ([bcd7b6d](https://github.com/sunging/MangoSSH/commit/bcd7b6dda98993e51b27440163e6b98816cd6219))

## [0.8.2](https://github.com/sunging/MangoSSH/compare/v0.8.1...v0.8.2) (2026-11-04)


### Bug Fixes

* avoid repeated notification permission reminders ([d5e3f0f](https://github.com/sunging/MangoSSH/commit/d5e3f0fdc03611399d257d9d6f9224284d88bf69))
* combine connection failures with reconnect confirmation ([c30b8d4](https://github.com/sunging/MangoSSH/commit/c30b8d408f15c5dc29741bb1ae2fff034022d953))
* expose closed terminal reconnection controls ([0456225](https://github.com/sunging/MangoSSH/commit/04562254f55d0d26dc5a9a4c5cbfd0333755504d))
* request local network permission on Android 17 ([d15a6f8](https://github.com/sunging/MangoSSH/commit/d15a6f8fed7870f1284553a4c5503dddd6f45cb0))
* show terminal-themed reconnect confirmation on close ([0a17bb9](https://github.com/sunging/MangoSSH/commit/0a17bb975fb2ce3ab6ebb465ada3cdb3fb1e3ea5))

## [0.8.1](https://github.com/sunging/MangoSSH/compare/v0.8.0...v0.8.1) (2026-10-31)

### Features and improvements

- Support additional hybrid SSH key exchanges and improve authentication, SFTP, and connection cleanup.
- Update the terminal renderer, embedded Tailscale to 1.104.4, and native dependencies.

### Fixes since v0.8.0

- Preserve Windows ConPTY history when the keyboard changes the terminal size, and keep full-screen app output and colors out of the shell after resizing.
- Keep terminal shortcuts visible during rotation and keyboard transitions, with a scrollable shortcut row in landscape.
- Handle malformed terminal text safely and release native terminal resources when sessions end.
- Prevent integer overflow in native terminal resize operations.
- Return to the host list after a normal Mosh exit.
- Report SOCKS5 connection success only after the destination accepts the connection.
- Preserve document operations through rotation and app-lock confirmation, validate biometric unlock requests, and retain public-key export filenames.
- Start save dialogs in writable storage locations to improve backup and export compatibility on OEM devices.

## [0.8.0](https://github.com/sunging/MangoSSH/compare/v0.7.0...v0.8.0) (2026-10-25)

### Features and improvements

- Manage reusable authentication entries with passwords and private keys in the encrypted vault. Optionally save passwords and key passphrases; rejected keys can fall back to password and manual interactive authentication.
- Edit SSH key labels and passphrases, and export public or private keys from the authentication editor.
- Create, rename, copy, move and delete remote files and folders, select multiple items, and edit POSIX permissions. Browse with compact breadcrumbs, an adaptive toolbar and pull-to-refresh, and follow operations in the task panel.
- Preview complete folder uploads and downloads before writing, including destination, item counts, size and optional SHA-256 verification.
- View a live Linux/Windows server resource panel with CPU, memory, disks and network rates, automatic refresh while visible, and selectable text.
- Keep port forwards running after closing their terminal, and automatically recover disconnected tunnels. Forwarding setup now explains directions and suggests loopback addresses.
- Simplify About and license pages, show the source revision and distribution, localize terminal selection menus, and add a Ctrl+Enter newline option.
- Optimize release packages to reduce download size.

### Fixes since v0.7.0

- Preserve complete suggested download and export filenames, including dotfiles and extensionless files. Downloads suggest internal storage and explain how to choose another location when a destination is unwritable.
- Open completed folder downloads in the system document browser at their saved subfolder, including when the provider adjusts the folder name.
- Allow Mosh over Embedded Tailscale to recover when its client changes the local UDP port after a connection outage.
- Clean up pending connection setup when authentication is cancelled.

## [0.7.0](https://github.com/sunging/MangoSSH/compare/v0.6.2...v0.7.0) (2026-10-04)


### Features

* **tsnet:** support self-hosted control servers such as Headscale ([77a845c](https://github.com/sunging/MangoSSH/commit/77a845c6090a4e12c0635047c3e66a07a4945075))


### Bug Fixes

* **build:** drop the unused Conscrypt dependency ([524c62f](https://github.com/sunging/MangoSSH/commit/524c62f24a7db5e0e4a17ecf6f2ed901a6a9b660))
* **ssh:** prefer trusted host key types and flag new ones ([b9b88af](https://github.com/sunging/MangoSSH/commit/b9b88afd79144445a6f5e97a128455fd6ea3f90f))
* **terminal:** encode modified keys like xterm unless the app opts in ([b2d20d6](https://github.com/sunging/MangoSSH/commit/b2d20d6937e5cd450dbc221a3cfce380e943edcd))
* **terminal:** keep the chrome usable when the keyboard is open ([edd9cc7](https://github.com/sunging/MangoSSH/commit/edd9cc7298aa2fda813c0eb4a04cb22d8546858b))
* **terminal:** paste with Ctrl+Shift+V so Ctrl+V reaches the shell ([bb9d374](https://github.com/sunging/MangoSSH/commit/bb9d374a0bd40a44fae02d8e3424ee949462908a))
* **terminal:** send soft-keyboard input to the session being shown ([e4cc34a](https://github.com/sunging/MangoSSH/commit/e4cc34ab8cb109e397dc0440b9150ca150b98941))

## [0.6.2](https://github.com/sunging/MangoSSH/compare/v0.6.1...v0.6.2) (2026-10-02)


### Bug Fixes

* honor F-Droid NDK configuration across native producers ([a902f31](https://github.com/sunging/MangoSSH/commit/a902f31e2ae6644fdf7285f7061bab25e6f87ae9))

## [0.6.1](https://github.com/sunging/MangoSSH/compare/v0.6.0...v0.6.1) (2026-10-01)


### Bug Fixes

* **native:** ignore JVM banners in the javac version check ([0b9b569](https://github.com/sunging/MangoSSH/commit/0b9b569ef3d4578f716237b97ac27e1580c9a8a3))


### Code Refactoring

* **native:** build Android libraries from locked sources ([a24f382](https://github.com/sunging/MangoSSH/commit/a24f3826ff04c2612ed5386714e2bfdb377b9e78))
* **native:** address review of locked native builds ([e2b7fd6](https://github.com/sunging/MangoSSH/commit/e2b7fd69b48ed3426e9359e2143ddfba1545e2b2))


### Miscellaneous Chores

* release 0.6.1 ([c86a51d](https://github.com/sunging/MangoSSH/commit/c86a51d89e652a44e9edeff1100fc75a3aa6f1fc))

## [0.6.0](https://github.com/sunging/MangoSSH/compare/v0.5.3...v0.6.0) (2026-09-30)


### Features

* **files:** open remote files in other apps and stream them ([d06c601](https://github.com/sunging/MangoSSH/commit/d06c601a097c8168b7d7518f074fd50713bcebba))
* **tsnet:** list tailnet devices with quick connect ([a26f342](https://github.com/sunging/MangoSSH/commit/a26f342c5109c951492a4acac5641b590a5b64a9))


### Bug Fixes

* honor selected SSH authentication methods ([7ac63ff](https://github.com/sunging/MangoSSH/commit/7ac63ff5f97425ea902b122157e59a201b7f0a85))
* **keys:** generate Ed25519 keys on Android 12 and older ([2f51e75](https://github.com/sunging/MangoSSH/commit/2f51e756e6c73a224b6ff2676ced2c3c42f1581b))
* **keys:** import PKCS#8 RSA keys on Android 8 ([9d1670a](https://github.com/sunging/MangoSSH/commit/9d1670a3a85f04da88ba3774e634de8e8622c70d))
* **log:** name the cause chain and connect stage in warnings ([82adb92](https://github.com/sunging/MangoSSH/commit/82adb92116a00f7c7172b488cb750a98c72a5593))
* resolve compiler warnings ([27a7c4a](https://github.com/sunging/MangoSSH/commit/27a7c4a2edbc872c251925c7cd89eb4b544f9321))
* resolve lint warnings ([d8784df](https://github.com/sunging/MangoSSH/commit/d8784df9fefb4e9035ac624a39a57a810e95989b))
* return to the host list when the shell exits ([44fe907](https://github.com/sunging/MangoSSH/commit/44fe907b5ba35b0a09a08bc2ef98185ee223dbf2))
* **ssh:** decode EC points without the Java 9 BigInteger constructor ([2632148](https://github.com/sunging/MangoSSH/commit/26321487bdddb46c8a7548e21f70a580e87db920))
* **ssh:** skip chacha20-poly1305 when the platform lacks ChaCha20 ([de20e60](https://github.com/sunging/MangoSSH/commit/de20e60b4cb4c36797eec4bf44c1447c47c83087))
* **ssh:** stop offering ssh-ed448 when the platform cannot verify it ([8994d2a](https://github.com/sunging/MangoSSH/commit/8994d2aefea46f52ff26e28da20f9c3a53827bac))

## [0.5.3](https://github.com/sunging/MangoSSH/compare/v0.5.2...v0.5.3) (2026-09-29)


### Bug Fixes

* **build:** declare native toolchains in application configuration ([8d16f70](https://github.com/sunging/MangoSSH/commit/8d16f705e7684a61e21f7a0b9396d1feda020ec4))
* **ui:** show session messages over terminal and remote screens ([f0f1eef](https://github.com/sunging/MangoSSH/commit/f0f1eef327d4e38cd4e031c705fac211c9293886))


## [0.5.2](https://github.com/sunging/MangoSSH/compare/v0.5.1...v0.5.2) (2026-09-27)


### Bug Fixes

* **ui:** pluralize host editor jump and custom setting counts ([bc32c7a](https://github.com/sunging/MangoSSH/commit/bc32c7a3f4a0913976455388865f09f8d3c8ea3b))


### Build and Documentation

* Use a verified, pinned Go toolchain for native builds and strengthen offline toolchain validation.
* Refresh store descriptions and screenshots, and reorganize the English and Simplified Chinese documentation.

## [0.5.1](https://github.com/sunging/MangoSSH/compare/v0.5.0...v0.5.1) (2026-09-26)

### Features

* **editor:** preview changes before saving and recover encrypted local drafts ([b4e8492](https://github.com/sunging/MangoSSH/commit/b4e8492f1ccd87ee402ba9cf4f9affcdebd0691f))
* **forward:** show bound address, carrier, activity and stop outcome ([d0951c9](https://github.com/sunging/MangoSSH/commit/d0951c9f2bec6f8c007236291b31a77005fe1895))
* **session:** live connection health status ([0c44c8c](https://github.com/sunging/MangoSSH/commit/0c44c8c3df555a9ad8d8ddc243ed7cf3edfbe0bd))
* **transfer:** resume interrupted transfers after reconnecting to the same verified server ([064ab76](https://github.com/sunging/MangoSSH/commit/064ab7626876cdec2941d2ef8817b037c79a206a))

### Bug Fixes

* **forward:** stop the exact remote listener ([45d9aff](https://github.com/sunging/MangoSSH/commit/45d9affe2e57a8c68c36bfe42b66d742da197cea))
* **keepalive:** apply background multiplier changes to live sessions ([0755cbb](https://github.com/sunging/MangoSSH/commit/0755cbbe7b56f751793bd03a53785744fcd82aa1))
* **power:** hold the wake lock for active transfers only ([399f29f](https://github.com/sunging/MangoSSH/commit/399f29fd4c3fc1038bbbe95d1dceba74feac4f31))
* **sftp:** create staging files private ([c5a4724](https://github.com/sunging/MangoSSH/commit/c5a47246bfd19811c05c26209ed85af36417a313))
* **ssh:** keep shared connection when a health-check waiter cancels ([850c383](https://github.com/sunging/MangoSSH/commit/850c3835b2b0ba6a85fef2c8371f0cef7a3c493b))
* **transfer:** drop the contradictory hint on transfers awaiting reconnect ([d5fc48a](https://github.com/sunging/MangoSSH/commit/d5fc48a605307f1bc42f8248478f669f76052426))
* **transfer:** resume transfers whose I/O failed as the network dropped ([a1878b2](https://github.com/sunging/MangoSSH/commit/a1878b2f44bad8bf68c9f770f622546df3ddc4e2))
* **transfer:** settle detached pauses and serialize resumed runs ([bf0a273](https://github.com/sunging/MangoSSH/commit/bf0a2738d7409b2ae2fdce5bbe59336bd79fa407))
* **ui:** keep picker requests across activity recreation ([7df22a9](https://github.com/sunging/MangoSSH/commit/7df22a9368b5bded818eef22da4b2805650bfd2f))
* **workspace:** reattach the same workspace on reconnect ([ffa69d5](https://github.com/sunging/MangoSSH/commit/ffa69d5a892ae13260c5f8f26526630f5d0a735d))

### Performance Improvements

* **sftp:** pipeline transfer requests ([d47fa75](https://github.com/sunging/MangoSSH/commit/d47fa7521f29b5fa801819e6015ebbd37bfa2787))

## [0.5.0](https://github.com/sunging/MangoSSH/compare/v0.4.2...v0.5.0) (2026-09-23)


### Features

* **backup:** add previewed restore and recovery history ([b44c435](https://github.com/sunging/MangoSSH/commit/b44c4351a32c3cd49bb9fa18df24a3e46df6d196))
* improve session reliability and SSH workflows ([282fb4e](https://github.com/sunging/MangoSSH/commit/282fb4ec3e40ae2faca8765bd843e6a2a0cc013c))
* prepare MangoSSH 0.5.0 with cbssh ([#20](https://github.com/sunging/MangoSSH/issues/20)) ([7b1ff00](https://github.com/sunging/MangoSSH/commit/7b1ff008d0f0c86f1585794d52e7b635767cdf5e))
* rework host editor into inline multi-page flow ([2d82292](https://github.com/sunging/MangoSSH/commit/2d82292187d400db7feddc0b9788beba3af6310e))
* **session:** release the wake lock and stretch keepalives in the background ([be8e785](https://github.com/sunging/MangoSSH/commit/be8e785654ecc81f6f808ab4c579c17e7923f486))
* **ssh:** replace legacy SSH implementation with cbssh ([e806094](https://github.com/sunging/MangoSSH/commit/e806094a1dddf224b32159bbcbf02c7e42172a0f))
* **terminal:** forward swipes to full-screen programs over tmux ([252f83a](https://github.com/sunging/MangoSSH/commit/252f83afed838490aa9b87d446ed861fb984c674))
* **terminal:** improve shortcut toolbar layout ([0bd2b1b](https://github.com/sunging/MangoSSH/commit/0bd2b1bbb7dedd5c8178e897b5f9bfea0ed5efb8))
* **terminal:** persist pinch-to-zoom and add immersive chrome toggle ([ced2bf9](https://github.com/sunging/MangoSSH/commit/ced2bf91a42b47c953f59cdae9c8250bb8d88ae1))
* **terminal:** reach bar visibility toggles from the selection menu ([ee4aef2](https://github.com/sunging/MangoSSH/commit/ee4aef2594458125468e35b04d7b12597efc3b00))


### Bug Fixes

* **keys:** disable unsupported encrypted private key formats ([cf37f29](https://github.com/sunging/MangoSSH/commit/cf37f2931a045074179649b1c7ef58b895fdc33b))
* report success only after a write commits ([4e0dd00](https://github.com/sunging/MangoSSH/commit/4e0dd00c008f5439de608ae2789c7d8e36aec7d1))
* **session:** re-send terminal size to the PTY once the transport opens ([4b1d7d2](https://github.com/sunging/MangoSSH/commit/4b1d7d2fffa6efe08d8fa887c297596767ed7ff1))
* **ssh:** finish started packets when their writer is cancelled ([3ed7901](https://github.com/sunging/MangoSSH/commit/3ed79017480d2598494f6e20b8227aade17d3cb5))
* **ssh:** isolate forwarding shutdown and accept server extensions ([e175dde](https://github.com/sunging/MangoSSH/commit/e175dde92c2937014809230bbd3cba6401af256a))
* **ssh:** isolate window credit from channel closure ([77f231f](https://github.com/sunging/MangoSSH/commit/77f231f03ec47cf6556548a8c50bf40a78696392))
* **ssh:** preserve trusted RSA host identities across migration ([fc08caa](https://github.com/sunging/MangoSSH/commit/fc08caaa68c660f5a092791bc6a6f5303c07c0ef))
* **ssh:** remove weak transport and key export ciphers ([8b44413](https://github.com/sunging/MangoSSH/commit/8b4441332eb0e976c0c71f0cf0d9226e86b4e6ae))
* **ssh:** repair Android signing and forwarding regressions ([27073e7](https://github.com/sunging/MangoSSH/commit/27073e7807ac1d5c4246b1044017d574dd734744))
* stop terminal swipes from sending arrow keys ([c9760d4](https://github.com/sunging/MangoSSH/commit/c9760d451a0fe66d0a3db4b8ea44132668e62098))
* **terminal:** route Esc to the shell instead of leaving the session ([d2f5e2f](https://github.com/sunging/MangoSSH/commit/d2f5e2fb88c4ebe5b544e374ea577b49d6956ace))
* **termlib:** keep a terminal Esc from becoming a Back navigation ([ca5aa27](https://github.com/sunging/MangoSSH/commit/ca5aa27c9a0fb090f01fabd96b86c6e019b63a6b))
* **test:** keep temporary SSH credentials in memory ([bf5dbb4](https://github.com/sunging/MangoSSH/commit/bf5dbb42e9567584c30bca3c70167252df1ec2f5))
* **tsnet:** upgrade to 1.102.4 and stamp embedded builds ([9283191](https://github.com/sunging/MangoSSH/commit/9283191a6c7fe314cc494868d37b40cf7bfb0947))


### Performance Improvements

* **termlib:** coalesce background snapshots and batch foreground drawing ([d4a40d6](https://github.com/sunging/MangoSSH/commit/d4a40d68ee4d0bfd5e4c560d85ca025722433f5a))
* **tsnet:** slow the status poll once the node is running ([d36ca10](https://github.com/sunging/MangoSSH/commit/d36ca1069df5b993c10d2eef110b7defd6ad2ad3))


### Miscellaneous Chores

* **release:** prepare 0.5.0 release metadata ([c90bd02](https://github.com/sunging/MangoSSH/commit/c90bd022288deab37c95b51d04bb37b9ab447452))

## [0.4.2](https://github.com/sunging/MangoSSH/compare/v0.4.1...v0.4.2) (2026-09-05)


### Bug Fixes

* **distribution:** update Go to 1.26.7 for 0.4.2 ([e3a952b](https://github.com/sunging/MangoSSH/commit/e3a952ba6e66219a8f5ea7a2953780e65882053c))
* prepare 0.4.2 with Go 1.26.7, tsnet 1.102.3 and background sessions ([8fc9de2](https://github.com/sunging/MangoSSH/commit/8fc9de2ee19cf851dd6f8546db640e2125634422))
* prepare 0.4.2 with updated tsnet and background sessions ([#18](https://github.com/sunging/MangoSSH/issues/18)) ([8fc9de2](https://github.com/sunging/MangoSSH/commit/8fc9de2ee19cf851dd6f8546db640e2125634422))
* **session:** keep active sessions awake in background ([e580479](https://github.com/sunging/MangoSSH/commit/e58047971ff9ef2b71e186c983daed031593fb92))
* **tsnet:** update embedded Tailscale to 1.102.3 ([ec93edd](https://github.com/sunging/MangoSSH/commit/ec93eddb3e883bb72b5479e53b09fe999a275457))

## [0.4.1](https://github.com/sunging/MangoSSH/compare/v0.4.0...v0.4.1) (2026-09-03)


### Bug Fixes

* **distribution:** add official F-Droid build ([6320f73](https://github.com/sunging/MangoSSH/commit/6320f739ece3649c609374ec9587be63c53af233))
* **distribution:** add official F-Droid build ([5eaad41](https://github.com/sunging/MangoSSH/commit/5eaad419f9a674217123a6d8fe3470666a8d35db))

## [0.4.0](https://github.com/sunging/MangoSSH/compare/v0.3.0...v0.4.0) (2026-08-21)


### Features

* keep an authenticated SSH companion for Mosh sessions ([a2061f4](https://github.com/sunging/MangoSSH/commit/a2061f428917d9e933850162ab34a36cd78b81b4))
* **security:** make the app auto-lock delay configurable ([cc55d50](https://github.com/sunging/MangoSSH/commit/cc55d5044b3f9e065138a949c20842869d6dac26))
* **settings:** add an about page ([c034abf](https://github.com/sunging/MangoSSH/commit/c034abf6d11b85880dcec75a058743c0421cac5c))
* **settings:** add app theme mode and dynamic color ([1fc2e5f](https://github.com/sunging/MangoSSH/commit/1fc2e5f5fe4d41da2eb9cd7935cd7aa67565597b))
* **settings:** add connection defaults ([1d32865](https://github.com/sunging/MangoSSH/commit/1d328654e7fc9934b4c960688243d7e424d65adf))
* **settings:** add terminal behavior and keyboard input preferences ([5f662a0](https://github.com/sunging/MangoSSH/commit/5f662a06ac732cb24ac94c622cf095668c755bbe))
* **settings:** keep an off-grid persisted value in its picker ([af02890](https://github.com/sunging/MangoSSH/commit/af02890014b2b3eceea9472c23bfcf1b10d1e4aa))
* show the embedded Tailscale build version in Settings ([9a6b67c](https://github.com/sunging/MangoSSH/commit/9a6b67c45855adb4015b6a281b3209b9a4fd202d))
* **terminal:** make emulator scrollback and pinch range configurable ([fd3c73f](https://github.com/sunging/MangoSSH/commit/fd3c73fccf89d5769b39901651060497ce689b67))
* **ui:** add shared settings components and a two-pane tablet layout ([71c9f2e](https://github.com/sunging/MangoSSH/commit/71c9f2e6057e99a9ee024122797a66ed96ae2bd4))


### Bug Fixes

* address develop review findings ([dd002a0](https://github.com/sunging/MangoSSH/commit/dd002a0c8ee385743c6b8ef0286db068fed8b8be))
* harden session failure handling ([7679c13](https://github.com/sunging/MangoSSH/commit/7679c130b432bc61f716f0418166d5923ef7057d))
* **settings:** resolve duplicate preferences property in AppThemeStore ([dba5ed7](https://github.com/sunging/MangoSSH/commit/dba5ed739679bf3c4f201956df5b5b9bbf9daa0d))
* **test:** repair the instrumented test source set ([fb04964](https://github.com/sunging/MangoSSH/commit/fb049640265a3cd81bebfa3b7b7d56ded5cdbc24))

## [0.3.0](https://github.com/sunging/MangoSSH/compare/v0.2.0...v0.3.0) (2026-08-07)


### Features

* redesign host list and add connection usage stats ([bcf835e](https://github.com/sunging/MangoSSH/commit/bcf835e5ff4ff55a046086cf818a115f0be7b6a8))
* redesign host list with overflow menu, manual reorder, and search ([4a8419c](https://github.com/sunging/MangoSSH/commit/4a8419c0a5a5d265183a386974ca876bc2a5b393))
* show connection count and last-connected time on host cards ([6228fbe](https://github.com/sunging/MangoSSH/commit/6228fbe9fde4c782464f5ed6034101b7d07048b6))


### Bug Fixes

* address CodeQL findings for biometric auth, PendingIntents, and Zip Slip ([7a3b2a9](https://github.com/sunging/MangoSSH/commit/7a3b2a9fe41807f2cd0d5354d9e14c7c811e939c))

## [0.2.0](https://github.com/sunging/MangoSSH/compare/v0.1.0...v0.2.0) (2026-08-05)


### Features

* add a GitHub release client and update file store ([590ba94](https://github.com/sunging/MangoSSH/commit/590ba943b2e9ce2839f3dce8e7d03256d460a4b3))
* add a home shortcut to the remote file browser ([c4b96c2](https://github.com/sunging/MangoSSH/commit/c4b96c23c3ac5577962bc216ffb003888a3d44cd))
* add an in-app update settings card ([0824498](https://github.com/sunging/MangoSSH/commit/0824498dabc5ad7aa2c13aa2753dae1fe5ede320))
* add an SFTP remote file browser with text preview ([4134348](https://github.com/sunging/MangoSSH/commit/4134348451ee4ba19dbddd1ec7e9c5d3ff2d5381))
* add self-update version and preference models ([b8d0558](https://github.com/sunging/MangoSSH/commit/b8d05584700b7b609388ce33608278c753cb6bef))
* browse and transfer remote files without a shell session ([56e8bf1](https://github.com/sunging/MangoSSH/commit/56e8bf1604cb61595df31f60b233e877dbb5c6df))
* control file transfers from the host list and transfer folders ([1e44484](https://github.com/sunging/MangoSSH/commit/1e44484bd3e9a894dd9c5e2a568468d26364faf6))
* SFTP browsing, file transfers, port forwarding, and in-app updates ([05614e8](https://github.com/sunging/MangoSSH/commit/05614e85c67ee4deb11bf24350557bcf9464e3b8))
* start a port forward without a terminal session ([6410809](https://github.com/sunging/MangoSSH/commit/64108096cd1e092a5faa8ec3893eff8d4665e5fd))


### Bug Fixes

* drop the duplicated separator after the breadcrumb root ([55b1b60](https://github.com/sunging/MangoSSH/commit/55b1b606e753c7400bc7e1eb498d941e868fa810))
* hide ready vault banner on home screen ([ae511e8](https://github.com/sunging/MangoSSH/commit/ae511e8b3ac9ac5ba6fa26dbcc8262cc55f5f68a))
* keep terminal below status bar ([93e9600](https://github.com/sunging/MangoSSH/commit/93e96005af8b1560ef00de5ba5166e8900c34810))
* match session bars to the terminal palette ([93f5e7f](https://github.com/sunging/MangoSSH/commit/93f5e7fe969da7f9e4b2a209167647711630c7ed))

## [0.1.0](https://github.com/sunging/MangoSSH/compare/v0.0.1...v0.1.0) (2026-08-03)


### Features

* add customizable terminal shortcuts ([3395635](https://github.com/sunging/MangoSSH/commit/3395635b298bf64da0aaefd129f19accc4669fce))
* add terminal appearance settings ([9e0a046](https://github.com/sunging/MangoSSH/commit/9e0a046a9581c16b823b0c20c9bf709ecef69dfd))
* expand SSH key generation options ([eb05b5c](https://github.com/sunging/MangoSSH/commit/eb05b5cced59ad796a4a69c1bd72d80db2e0c804))
* prepare MangoSSH v0.1.0 ([07f455f](https://github.com/sunging/MangoSSH/commit/07f455fdbcacf70b69f1cccb8bc6728fa988c180))


### Bug Fixes

* hide redundant security banners ([644406c](https://github.com/sunging/MangoSSH/commit/644406c8e546cb1555c4edd4bd6564de67994dc9))
* invoke sdkmanager from Android SDK ([a06b6e2](https://github.com/sunging/MangoSSH/commit/a06b6e29b2002870f6dc15f734b27daf2da2fe7d))
* invoke sdkmanager from Android SDK ([f14233b](https://github.com/sunging/MangoSSH/commit/f14233b11dce008e8225847d4ab0655bae38f9e6))
* keep idle SSH sessions alive ([fb22a19](https://github.com/sunging/MangoSSH/commit/fb22a192bcda4aa065adc57c57a651fff76e88ea))
* keep orderly session exits silent ([97adb78](https://github.com/sunging/MangoSSH/commit/97adb783d8b24bb061db836d8878807c8a8284bb))
* keep terminal shortcuts above keyboard ([700c9de](https://github.com/sunging/MangoSSH/commit/700c9def719493de7c7ea25b6de0b5415211f4dc))
* rebuild terminal display after resize ([c1b51d0](https://github.com/sunging/MangoSSH/commit/c1b51d0bb161bce892ff0774dcafb87df0f928ae))
* reopen terminal keyboard on tap ([92f18d3](https://github.com/sunging/MangoSSH/commit/92f18d3b4796240fa145622c0fe7543da1e3d503))
* use 16 KiB-aware zipalign for releases ([c91a716](https://github.com/sunging/MangoSSH/commit/c91a7165b60d14cba054ea8c6ab80853444bdf5f))
* use 16 KiB-aware zipalign for releases ([ad065a3](https://github.com/sunging/MangoSSH/commit/ad065a3516856b77de8e586fc7382aa87368bb08))

## 0.0.1 (2026-08-01)

### Features

- Initial public release with SSH and native Mosh sessions, encrypted profiles
  and keys, WebDAV backups, port forwarding, SCP, app lock, and optional
  Tailscale routing.
