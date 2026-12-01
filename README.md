# Android Home Server

Turn an old Android phone into a 24/7 home server, with a password-protected web dashboard and a
native Kotlin companion app. No root and no Docker: everything runs in [Termux](https://termux.dev).

Built and tested on an **OPPO A3s** (CPH1803, Android 8.1 / ColorOS 5, Snapdragon 450, 3 GB RAM).
It should work on other phones running Android 7+, though some steps are specific to ColorOS.

## What you get

| Service | Port | What it is |
|---|---|---|
| Dashboard | 8080 | Live CPU / RAM / storage / battery / temperature, start-stop-restart-logs for every service |
| SSH | 8022 | Key-only remote shell (OpenSSH) |
| File server | 5000 | Browse, upload & download over the web ([dufs](https://github.com/sigoden/dufs)) |
| PostgreSQL 18 | 5432 | SQL database (password auth, LAN + Tailscale only) |
| PocketBase | 8090 | Supabase-style backend: database, auth, file storage, realtime REST API, admin UI at `/_/` |
| Scheduler | – | Weekly auto-update with backups (cron) |
| Your projects | any | `hs-add <name> <port>` turns `~/projects/<name>/run.sh` into a managed service |

**Android app:** an AMOLED-black Jetpack Compose app that shows the same stats and controls.
Download the APK from [Releases](../../releases).

## How it stays up 24/7

- **runit** (`termux-services`) supervises every service and restarts it if it crashes.
- **`hs-watchdog`** checks the supervisor every 30 s. Android's low-memory killer can kill the
  supervisor and leave orphan processes holding the ports. When that happens, the watchdog clears them and restarts
  everything cleanly. Recoveries are logged in `~/server/watchdog.log`.
- **Auto-start on boot** via Termux:Boot. As a fallback, opening the Termux app also starts the server.
- Wake lock held, Doze disabled, Termux exempt from battery optimisation.
- ColorOS-specific: the battery guard `com.coloros.oppoguardelf` force-stops Termux, so it is removed.
  Termux, Termux:Boot and Termux:API get *Allow Auto Startup* and *Allow Background Running* turned on
  (App info → Power Saver), and Termux is locked in Recents (swipe its icon down, then tap Lock).
- System OTA updates removed, so the phone doesn't reboot itself.

## Auto-updates

`hs-update` runs every **Sunday at 3:30 AM** (cron):

1. Backs up PostgreSQL (`pg_dumpall`) and PocketBase data to `~/server/backups/`, keeping the last 4 of each.
2. Upgrades all Termux packages, which covers every self-hosted app and the system tools.
   **PostgreSQL major upgrades are held back**, because they need a manual data migration. The dashboard shows a note when one is waiting.
3. Restarts the services and records the result. The dashboard header shows *"updated N ago"*.

Run it any time with `hs-update`. The log is in `~/server/update.log`.

## Setup

You need: an Android 7+ phone, a PC with [ADB](https://developer.android.com/tools/releases/platform-tools), and a USB cable.

1. **Phone:** enable Developer options → USB debugging (on ColorOS, also *Disable permission monitoring*).
2. **Debloat (optional):** remove bloat for user 0. It's reversible with `adb shell cmd package install-existing <pkg>`.
   ```sh
   while read p; do adb shell pm uninstall -k --user 0 "$p"; done < scripts/bloat.txt
   ```
   `bloat.txt` is the OPPO/ColorOS list. Review it before using it on another phone.
3. **Install Termux, Termux:Boot and Termux:API** from their GitHub releases (not the Play Store), then open Termux:Boot once.
4. **SSH in:** in Termux run `pkg install openssh && sshd`, add your public key to `~/.ssh/authorized_keys`,
   then `adb forward tcp:8022 tcp:8022 && ssh -p 8022 localhost` (see `scripts/bootstrap.sh`).
5. **Copy and run setup:**
   ```sh
   scp -P 8022 server/* <phone>:~/server/
   bash ~/server/setup.sh '<dashboard-password>'
   bash ~/server/setup-db.sh '<postgres-password>' '<pocketbase-admin-password>'   # optional
   cp ~/server/hs-update ~/bin/ && pkg install cronie   # then add the cron + crond service as in this repo
   ```
6. Reserve the phone's IP in your router (DHCP reservation).
7. **Remote access (optional):** install [Tailscale](https://tailscale.com) on the server phone and on your
   own devices. You can then reach the server from anywhere without opening any ports.

## Add your own project

```sh
mkdir -p ~/projects/myapp && cd ~/projects/myapp
# your code here, plus a run.sh that starts it in the foreground:
printf '#!/data/data/com.termux/files/usr/bin/sh\ncd "$(dirname "$0")"\nexec python -u main.py\n' > run.sh
chmod +x run.sh
hs-add myapp 8001 "My cool app"     # shows up on the dashboard and in the app
```

## Docker / Supabase?

Docker needs kernel features that a stock, unrooted Android kernel doesn't have, so neither Docker nor
Supabase (about 10 containers) can run here. PocketBase + PostgreSQL cover the same ground. For tools that
expect a full Linux system, use Debian inside Termux: `proot-distro install debian`.

Memory is the real limit on a 3 GB phone. Heavy builds such as `npm install -g n8n` can get the whole Termux
app killed, which is why n8n is not included.

## Android app

Source in [`android-app/`](android-app): Kotlin, Jetpack Compose, Material 3, no third-party libraries.

```sh
cd android-app
./gradlew assembleRelease      # needs the Android SDK (compileSdk 37) and JDK 17+
```

Sign in with the server address (e.g. `http://192.168.1.10:8080`) and the dashboard password. The app talks
plain HTTP, so use it on your home network or over Tailscale only.

## Repository layout

```
server/hub.py, index.html   dashboard + JSON API (stdlib Python, no dependencies)
server/setup.sh             base Termux setup (re-runnable)
server/setup-db.sh          PostgreSQL + PocketBase
server/hs-watchdog          24/7 watchdog
server/hs-update            weekly auto-update with backups
scripts/bloat.txt           ColorOS packages removed for user 0
scripts/bootstrap.sh        first-run SSH bootstrap
android-app/                Kotlin companion app
```

## Useful commands (on the phone)

```sh
sv status $PREFIX/var/service/*      # service states
sv restart $PREFIX/var/service/hub   # restart one service
tail -f $PREFIX/var/log/sv/hub/current
cat ~/server/watchdog.log ~/server/update.log
```
