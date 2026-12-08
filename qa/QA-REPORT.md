# Wake LLM — rebuild and QA report

Date: 2026-12-06

Device under test: OptiPlex 5090, API 34 x86_64 Android emulator (KVM)

Build: Gradle 8.7, JDK 17; `./gradlew assembleDebug`; version 1.0.4 (code 5)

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
- Auto-wake previously ran from the foreground service on launch/network
  callbacks. Per the owner's manual-only requirement, v1.0.3 removes that
  service, its start call, and the auto-wake setting.

## APK verification

- `./gradlew assembleDebug`: **PASS**.
- `apksigner verify`: **PASS**, v2 signature, one signer. Certificate SHA-256:
  `d5e6682ef30adea43b93a0ae775b7126249179f03118f46240f794d1b90f84ec`.
- `zipalign -c -p 4`: **PASS**.
- `aapt dump badging`: package `com.tealsunltd.wakellm`, minSdk 26,
  targetSdk 34; **PASS**.
- Required permission present: INTERNET; **PASS**. Foreground-service,
  notification and Wi-Fi/network-state permissions are no longer requested.
- v1.0.4 uses the same debug signer as v1.0.0–v1.0.3. In-place updates
  preserve test Settings and the app SSH key; pre-v1.0.0 APKs signed with the
  older key still require uninstall first.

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
| Automatic wake disabled | **PASS** — no WakeService or foreground notification is started at launch; the app has no network callback that sends WoL. | Source and manifest check; network-change test on emulator. |
| Manual Wake remains available | **PASS** — reachability check and WoL send remain behind the Wake PC button; emulator test used loopback. | [Waking](screenshots/05-wake-waking.png), [timeout](screenshots/06-wake-timeout.png) |
| Rotate/background/restore | **PASS** — main screen survived rotation and background/restore without a crash or loss of app settings. | [Rotated](screenshots/12-rotated.png), [restored](screenshots/13-background-restore.png) |
| Collapsible controls | **PASS** — hamburger hides/shows controls while the app name and PC status remain visible; collapsed state survives rotation. | Verified in API 34 emulator UI. |
| Embedded WebView links | **PASS** — same-origin navigation stays in the WebView; external link taps prompt to open in the system browser or cancel. Back/Forward/Home appear away from the configured WebUI page. Both cancel and opening a local test URL in Chrome were verified; no external Internet URL was opened. | API 34 emulator with local test pages. |
| v1.0.3 → v1.0.4 update | **PASS** — same signing certificate; update install succeeded without uninstalling. | Test Settings remained persisted. |
| PC to Sleep action | **PASS** — separate button and explicit sleep-vs-shutdown confirmation; cancel path tested. It uses the same SSH/TOFU flow as Power Off and calls Windows Suspend. | API 34 emulator; no real PC sleep was triggered. |

The emulator was run headlessly from this shell, but each flow exercised the
real Android UI through emulator input events; screenshots were captured from
the emulator framebuffer.

## QA-1 through QA-13 regression check

Prior fixes remain present except for background-only behavior intentionally
removed by the manual-only requirement:

1. Stable debug signing key across Gradle rebuilds; generated key is excluded
   from the repository.
2. Check PC reachability before sending a manual wake packet.
3. Notification-denial guidance is no longer applicable; notification permission
   and the background service were removed with automatic wake.
4. Friendly WebView main-frame error page and retry behavior.
5. MAC/IP/port/URL Settings validation with specific MAC/IP errors.
6. Cancel the Activity coroutine scope on destroy.
7. Pause status polling while a wake attempt is active.
8. Add the `wake-llm` comment to the displayed SSH public key.
9. Start at “Checking…”.
10. Reload WebView when its configured URL changes.
11. Ignore repeated Wake taps while a wake job is active.
12. The service notification fix is superseded by removing the automatic-wake
    service and notification entirely, per the owner's manual-only requirement.
13. Resume status polling only while the Activity is in the foreground.

Auto-wake on app launch/network change is intentionally disabled; only the
Wake PC button sends a packet. Other defaults are unchanged: MAC
`AA:BB:CC:DD:EE:FF`, broadcast `192.168.1.255`, WoL port `9`, PC IP
`192.168.1.100`, WebUI `http://192.168.1.100:8080`, SSH `user:22`. Manual WoL
sends both broadcast and PC-directed packets.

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
