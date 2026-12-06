# Wake LLM

An Android app for Rodolfo's phone that wakes the gaming PC (the local LLM
machine) and puts its Open WebUI in one place, plus a Power Off button.

## What it does

- **Background auto-wake.** When the phone joins the home Wi-Fi network or
  the WireGuard VPN connects, the app checks whether the PC is awake (a
  quick HTTP check of the Open WebUI URL). If the PC is asleep or off, it
  sends a Wake-on-LAN magic packet. No tapping needed. It runs as a
  foreground service with one quiet persistent notification so Android
  doesn't kill it.
- **One app for the LLM GUI.** The main screen shows the PC status
  (awake / asleep / unknown), a manual **Wake** button, and the Open WebUI
  in an in-app WebView. **Open in browser** is there as a second option.
  After a manual wake, the app polls the WebUI URL until it answers, then
  loads it.
- **Power off button.** Shuts the PC down fully over SSH
  (`shutdown /s /t 0`). The app generates an Ed25519 keypair on first
  launch, stores the private key in the Android Keystore, and shows the
  public key on the main screen with a Copy button. One-time PC setup is
  required first — see below.

## Install the release APK (sideload)

1. Download `wake-llm-debug.apk` from the
   [latest GitHub Release](https://github.com/ruddyrid/wake-llm/releases/latest).
2. **Uninstall any earlier Wake LLM build first.** This release is signed
   with a fresh debug key and cannot update-install over the previous APK.
3. Tap the downloaded APK. If Android asks, allow **Install unknown apps**
   for the browser or file manager that opened it, then return to the APK.
4. Tap **Install**, then launch **Wake LLM**.
5. Allow notifications when prompted so Android can show the background
   service's persistent status notification.

This debug-signed APK is for personal sideloading; it is not distributed
through the Play Store.

## One-time PC setup (for the Power Off button only)

On the **gaming PC**, as Administrator:

1. Copy `gaming-pc-setup-ssh.ps1` to the PC.
2. Right-click it → **Run with PowerShell** (as Administrator). Or from an
   elevated PowerShell window:
   `.\gaming-pc-setup-ssh.ps1 -PublicKey "ssh-ed25519 AAAA... wake-llm"`
3. When prompted, paste the public key shown in the app (main screen,
   "SSH public key", Copy button). The script installs OpenSSH Server,
   starts it, opens the firewall (TCP 22), and adds the key to
   `$env:USERPROFILE\.ssh\authorized_keys`. It is safe to re-run.
4. In the app, tap **Power Off** once to test. The first time, the app
   shows the PC's SSH host-key fingerprint — accept it. (To compare, run
   `ssh-keygen -lf C:\ProgramData\ssh\ssh_host_ed25519_key.pub` on the PC.)

Wake-on-LAN and the WebView do not need this setup — only Power Off does.

## Settings (in the app)

All prefilled with the defaults below and editable under Settings:

| Setting | Default |
|---|---|
| PC MAC address | AA:BB:CC:DD:EE:FF |
| WoL broadcast address | 192.168.1.255 |
| WoL port | 9 |
| PC IP address | 192.168.1.100 |
| WebUI URL | http://192.168.1.100:8080 |
| SSH user / port | user / 22 |
| Auto-wake on Wi-Fi / VPN | on |

## If the PC doesn't wake

1. **Check the phone is on the home network or the VPN.** Auto-wake only
   fires on home Wi-Fi (phone IP in 192.168.0.x) or while the WireGuard
   VPN is connected. It does not reconfigure the VPN — the WireGuard app
   on the phone must already be connected.
2. **Check the PC is actually asleep, not off at the wall.** WoL wakes
   the PC from sleep and from a full shutdown, but not if it has no power.
3. **Check the 15-minute sleep behavior.** The PC sleeps after 15 minutes
   idle (sleep, not hibernate). If it was just put to sleep it should wake
   immediately; if it has been off a long time, give it ~30–60 seconds
   after tapping Wake, then check the status line.
4. **Try the manual Wake button** in the app — the status line changes to
   "waking" and the WebUI loads once the PC answers.
5. **Check the PC's own WoL settings** if nothing works: in the Killer
   E2200 adapter properties, Wake-on-LAN must be enabled, and the PC's
   BIOS/UEFI must allow wake from the network card. (These were already
   working — a full-shutdown wake test passed — so only re-check them if
   waking stops working after a driver or BIOS change.)
6. **If the WebUI loads but shows an error**, the PC is awake but Open
   WebUI or Ollama isn't up yet — wait a minute after boot; both start
   automatically at boot on the PC.

## Building from source

Install JDK 17 and Android SDK platform/build-tools 34, then run from the
repository root:

```sh
./gradlew assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`. The
Gradle wrapper is included. `scripts/build-manual.sh` is a fallback only;
use the Gradle build when it works. Keep generated APKs and debug signing
keys out of the source tree (they are ignored by `.gitignore`).

## Source files

- `app/` — Android source (Kotlin + Gradle project).
- `gaming-pc-setup-ssh.ps1` — one-time PC setup for the Power Off button.
- `qa/QA-REPORT.md` — rebuild verification and emulator QA results.
- `scripts/build-manual.sh` — fallback build script; not the supported path.

The APK is attached to the GitHub Release, not stored in the repository.

## Not verified against the owner's real PC

The emulator tests use isolated loopback/test endpoints. These require the
owner's phone and gaming PC:

- actual WoL packet delivery and wake-up of the gaming PC,
- rendering of the real Open WebUI page,
- SSH authentication and full shutdown of the gaming PC.

The PowerShell setup script was reviewed but not executed on Windows.
