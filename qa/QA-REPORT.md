# Wake LLM — rebuild and QA report

Date: 2026-12-06

Device under test: OptiPlex 5090, API 34 x86_64 Android emulator (KVM)

Build: Gradle 8.7, JDK 17; `./gradlew assembleDebug`; version 1.0.2 (code 3)

APK: `app/build/outputs/apk/debug/app-debug.apk` (local build output, not a repo asset)

## Previous APK diagnosis

The linked APK installed successfully on the API 34 emulator, but crashed as
soon as `MainActivity` launched. Logcat reported:

```text
java.lang.NoClassDefFoundError: Failed resolution of:
Lkotlin/jvm/internal/Intrinsics;
Caused by: java.lang.ClassNotFoundException: kotlin.jvm.internal.Intrinsics
```

Its signing-certificate fingerprint matches the one in the previous QA
report. The APK artifact was incomplete: it did not package the Kotlin
runtime. Rebuilding with the Gradle Android/Kotlin plugins includes the
runtime and fixes this launch crash.

## Additional build/runtime issues fixed

- Gradle initially could not compile `SshKeyManager`: the app directly uses
  EdDSA while SSHJ declares it runtime-only. Added EdDSA as an explicit app
  dependency. Added Bouncy Castle explicitly for the Android provider fallback.
- The first live SSH handshake failed with `no such algorithm: X25519 for
  provider BC`. Android's built-in BC provider lacks X25519 on this device.
  The app now uses the bundled BC provider only when the platform BC provider
  lacks that algorithm. A live local SSH handshake then reached the host-key
  fingerprint confirmation screen.
- Network callbacks could run the auto-wake check concurrently and bypass the
  cooldown. Serialized the check with a coroutine mutex and made the first
  wake eligible even when device uptime is under two minutes.

## APK verification

- `./gradlew assembleDebug`: **PASS**.
- `apksigner verify`: **PASS**, v2 signature, one signer. Certificate SHA-256:
  `d5e6682ef30adea43b93a0ae775b7126249179f03118f46240f794d1b90f84ec`.
- `zipalign -c -p 4`: **PASS**.
- `aapt dump badging`: package `com.tealsunltd.wakellm`, minSdk 26,
  targetSdk 34; **PASS**.
- Required permissions present: INTERNET, ACCESS_NETWORK_STATE,
  ACCESS_WIFI_STATE, WAKE_LOCK, FOREGROUND_SERVICE,
  FOREGROUND_SERVICE_DATA_SYNC, POST_NOTIFICATIONS; **PASS**.
- The v1.0.1 APK uses the same debug signer as v1.0.0. An in-place
  `adb install -r` update from v1.0.0 succeeded and retained test Settings;
  pre-v1.0.0 APKs signed with the older key still require uninstall first.
- v1.0.2 retains the same signing configuration so it can update-install over
  v1.0.1 without resetting the app's SSH key or settings.

## Emulator flows

After the first launch, emulator settings for the remaining flows were changed
to loopback or the OptiPlex's local test SSH endpoint. The initial launch
reached the configured WebUI URL and displayed its unauthenticated sign-in
screen; no credentials were entered. No WoL packet was sent to the owner's
gaming PC; no SSH fingerprint was accepted and no shutdown command was sent.
Screenshots are from the rendered Android emulator UI, with the test public
key and host fingerprint redacted where they appeared.

| Flow | Result | Screenshot |
|---|---|---|
| Launch; initial status | **PASS** — main screen rendered with “Checking…”; later status reflected the test endpoint. | [Launch](screenshots/01-launch-checking.png) |
| Wake with unreachable test endpoint | **PASS** — “Waking…”/packet-sent feedback, then “Asleep / off” after the 2-minute poll; no app crash. WoL destinations were loopback only. | [Waking](screenshots/05-wake-waking.png), [timeout](screenshots/06-wake-timeout.png) |
| WebUI offline handling | **PASS** — one-shot local HTTP test produced the custom friendly WebView page; Android's stock network-error page was absent. | [Offline page](screenshots/14-webview-offline.png), [asleep placeholder](screenshots/03-offline-placeholder.png) |
| Open in browser | **PASS** — system Chrome opened the configured test URL. | [Browser](screenshots/07-browser.png) |
| Settings edit/save/restart | **PASS** — test MAC/IP/URL and SSH values persisted after force-stop/relaunch. Invalid MAC was rejected with the specific validation toast. | [Settings](screenshots/02-settings-test.png), [invalid MAC](screenshots/04-invalid-mac.png) |
| Power Off UI / SSH TOFU | **PASS** — confirm dialog, public-key Copy action, and first-host fingerprint prompt were reachable. The prompt was canceled. Real PC authentication/shutdown was not attempted. | [Confirm](screenshots/08-poweroff-confirm.png), [fingerprint prompt (redacted)](screenshots/09-host-key-dialog-redacted.png), [Copy (redacted)](screenshots/10-copy-key-redacted.png) |
| Background service/network change | **PASS** — foreground service and persistent idle notification present; Wi-Fi disable/enable did not crash the app or service. | [Notification](screenshots/11-notification.png) |
| Rotate/background/restore | **PASS** — main screen survived rotation and background/restore without a crash or loss of app settings. | [Rotated](screenshots/12-rotated.png), [restored](screenshots/13-background-restore.png) |
| Collapsible controls | **PASS** — hamburger hides/shows controls while the app name and PC status remain visible; collapsed state survives rotation. | Verified in API 34 emulator UI. |
| v1.0.0 → v1.0.1 update | **PASS** — same signing certificate; update install succeeded without uninstalling. | Settings remained persisted. |
| PC to Sleep action | **PASS** — separate button and explicit sleep-vs-shutdown confirmation; cancel path tested. The remote sleep command is sent over the same SSH/TOFU flow as Power Off. | API 34 emulator; no real PC sleep was triggered. |

The emulator was run headlessly from this shell, but each flow exercised the
real Android UI through emulator input events; screenshots were captured from
the emulator framebuffer.

## QA-1 through QA-13 regression check

All 13 fixes documented in the earlier report remain present in source:

1. Stable debug signing key across Gradle rebuilds; generated key is excluded
   from the repository.
2. Check PC reachability before sending a manual wake packet.
3. Explain denied notification permission.
4. Friendly WebView main-frame error page and retry behavior.
5. MAC/IP/port/URL Settings validation with specific MAC/IP errors.
6. Cancel the Activity coroutine scope on destroy.
7. Pause status polling while a wake attempt is active.
8. Add the `wake-llm` comment to the displayed SSH public key.
9. Start at “Checking…”.
10. Reload WebView when its configured URL changes.
11. Ignore repeated Wake taps while a wake job is active.
12. Return the service notification to idle text when the PC is seen awake.
13. Resume status polling only while the Activity is in the foreground.

The app defaults are unchanged: MAC `AA:BB:CC:DD:EE:FF`, broadcast
`192.168.1.255`, WoL port `9`, PC IP `192.168.1.100`, WebUI
`http://192.168.1.100:8080`, SSH `user:22`. WoL sends both broadcast and
PC-directed packets; Wi-Fi detection uses a `192.168.0.x` address and VPN
detection uses `TRANSPORT_VPN`. Any active VPN is treated as home, matching
the stated WireGuard-only use.

## Still requires the owner's phone/PC

- Actual magic-packet delivery and wake-up of the gaming PC.
- An authenticated Open WebUI session and its user content. The unauthenticated
  sign-in screen appeared on the emulator, but no credentials were entered.
- Running `gaming-pc-setup-ssh.ps1` on Windows PowerShell.

The owner later confirmed that Power Off successfully shut down the gaming
PC; the earlier report was caused by network issues, not an app failure.

## Repository security cleanup

The original public commit included a `.gz` bundle with `debug.keystore` and
APK entries. Neither was extracted. With the owner's approval, `main` was
rewritten to a source-only root commit and force-pushed. The old commit is no
longer on a branch, but GitHub's API still resolves its old commit SHA, so the
unreachable archive may remain accessible directly. Treat the old signer as
exposed and request GitHub Support to purge the old commit/blob and cached
views. The current `main` tree and v1.0.0 release asset do not contain the old
archive or key.
