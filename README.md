# intellij-remote-keep-awake

> **Note:** This plugin is **vibe-coded** (written collaboratively with AI). Review before relying on it in critical setups.

IntelliJ Remote Development **Host (Backend)** plugin that prevents your remote PC from going to sleep while one or more remote client sessions (Remote Development or Code With Me) are connected. As soon as the last remote connection closes — or if the IDE shuts down or crashes — the sleep inhibitor is released and the PC can sleep again.

## How it works

1. Monitors `ClientSessionsManager.getAppSessions(ClientKind.REMOTE)` (excluding disposed sessions) every 2 seconds.
   - Normal local sessions (`LOCAL`) and thin clients (`FRONTEND`) are ignored.
   - Remote Development controllers (`CONTROLLER`) and Code With Me guests (`GUEST`) keep the inhibitor active.
2. When at least one remote session is connected, acquires an OS sleep inhibitor and verifies it stays alive for 300ms (with stderr logging and a 30s retry backoff on failure):
   - **Linux** (tried in order):
     1. `systemd-inhibit --what=sleep:idle --who="IntelliJ Remote Dev" --why="Active remote development connection" --mode=block cat`
     2. `systemd-run --user --scope --quiet systemd-inhibit --what=sleep:idle --who="IntelliJ Remote Dev" --why="Active remote development connection" --mode=block cat` (fallback for non-`seat0` SSH sessions where polkit denies `inhibit-block-sleep` with `implicit any: auth_admin_keep` while `user@<uid>.service` has `implicit active: yes`)
     3. `systemd-inhibit --what=idle --who="IntelliJ Remote Dev" --why="Active remote development connection" --mode=block cat` (fallback allowed everywhere via `implicit any: yes`)

     Closing stdin cleanly terminates `cat` and releases the `systemd-logind` lock immediately (no root required). If the IDE crashes or is killed, the kernel closes the pipe and the lock is released automatically.
   - **macOS:** `caffeinate -i -s -w <pid>`
3. When all remote sessions disconnect (or the IDE exits), closes the pipe / stops the inhibitor process immediately.

You can check the active inhibitor lock on Linux with:

```bash
systemd-inhibit --list
```

## Build

```bash
./gradlew buildPlugin
```

Output: `build/distributions/intellij-remote-keep-awake-<version>.zip`

To build quickly against an already installed IntelliJ IDEA:

```bash
./gradlew buildPlugin -PlocalIdePath=/path/to/intellij-idea
```

### CI / Releases

GitHub Actions (`.github/workflows/build.yml`) builds the plugin with JDK 25 on every push/PR and uploads the `.zip` artifact. Pushing a tag matching `v*` (e.g. `v1.0.1`) automatically publishes a GitHub Release with the built `.zip`.

## Install

1. Download the `.zip` from GitHub Releases or build it locally (`build/distributions/`).
2. In your Remote Development session, open **Settings → Plugins** on the **Host** tab (not Client).
3. Click the gear icon → **Install Plugin from Disk...**
4. Select `intellij-remote-keep-awake-<version>.zip`.
5. Restart the remote host IDE if prompted.

## Compatibility

- Built against **IntelliJ IDEA 2026.3.2 (`IU-263.9005.84`)** using only public platform APIs (`ClientSessionsManager`, `ClientKind`, `ClientAppSession`).
- Requires JDK 25 to build (matching IntelliJ `2026.3.2`'s classfile version `69.0`).
- No `until-build` restriction is set so it continues to load across newer releases.
