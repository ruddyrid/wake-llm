# Wake LLM v1.0.6 — rebuild brief (Lead spec)

Source of truth: this file. Dispatches point at files. Repo: /home/ruddyrid/wake-llm-app (git origin ruddyrid/wake-llm, branch main). Owner: not a courier; installs on phone and signing commands are owner-run only.

## Goal
Rebuild Wake LLM as v1.0.6 that:
1. Launches without crashing (real Gradle build only — no manual packaging).
2. Wakes the PC reliably on home Wi-Fi.
3. Installs OVER the existing phone install, preserving app data/keys/settings.

## Recon findings (Gate 0)
- Package: com.tealsunltd.wakellm. minSdk 26, targetSdk 34, compileSdk 34.
- Current: versionCode = 6, versionName = "1.0.5" (app/build.gradle.kts defaultConfig). v1.0.5 code = 6.
- v1.0.6 target: versionCode = 7, versionName = "1.0.6".
- Gradle wrapper 8.7 present + downloaded; JDK 17 (Temurin) at ~/.local/opt/jdk-17.0.21.1+2; Android SDK at ~/Android/Sdk (platforms 34/35/36, build-tools 34/36); emulator AVD "WakeLLM_QA".
- No local.properties; sdk.dir supplied via ANDROID_HOME env at build time.
- SIGNING: No release keystore or signingConfig anywhere in repo (security-cleaned; old debug.keystore commit purged from main). The only signing key on the OptiPlex is ~/.android/debug.keystore (alias androiddebugkey).
  - Its SHA-256 = D5:E6:68:2E:F3:0A:DE:A4:3B:93:A0:AE:77:5B:71:26:24:91:79:F0:31:18:F4:62:40:F7:94:D1:B9:0F:84:EC — EXACT match to the QA-report (qa/QA-REPORT.md) documented debug signer for v1.0.0–v1.0.4 ("same signing certificate; update install succeeded without uninstalling").
  - Conclusion: v1.0.5 is almost certainly signed with ~/.android/debug.keystore (debug builds are auto-signed by Gradle; the manual debug v1.0.6 build installed over v1.0.5, i.e. crashed on launch rather than signature-mismatch).
  - Path: assembleDebug (auto debug-signed). assembleRelease is NOT viable (no signingConfig, no release keystore; creating one = hard stop).
- Hard stops respected: no new key generated; no secret handling in this pane; owner runs any signing command.

## Required change — WakeOnLan.kt (the wake fix)
- Bind DatagramSocket to Wi-Fi explicitly: ConnectivityManager + TRANSPORT_WIFI + Network.bindSocket so packets cannot leave via VPN/cellular.
- Hold WifiManager.MulticastLock during send; add <uses-permission android:name="android.permission.CHANGE_WIFI_MULTICAST_STATE"/> to AndroidManifest.xml.
- Send 3 bursts ~100ms apart to: subnet broadcast (setting), 255.255.255.255, directed unicast to PC IP; ports: configured port (9) AND port 7.
- Log targets/ports/interface bound; surface send errors in UI, never silent.
- Keep settings fields/defaults/keys unchanged (mac, broadcast, wol_port, pc_ip, webui_url, ssh_user, ssh_port in PREFS "wake_llm_settings").

## Confirmation loop + error reporting (owner-added 2026-12-26)
After send: poll PC (existing status/WebUI check) every 2s up to 120s, show elapsed seconds + state (Sending / Waiting / PC up in Ns / No answer). If no answer at 30s, auto re-send burst once (noted in UI/log). On timeout: plain-English error screen — packet sent (targets/ports/interface), PC did not answer, checklist (BIOS WoL on, ErP/deep sleep off, Windows Fast Startup off, NIC Wake on Magic Packet on, phone same Wi-Fi, VPN off for local wake). "Copy diagnostics" button: app version, settings (MAC/IP/broadcast/port), last send log, last error, Android version — clipboard only, nothing transmitted. Sleep/power-off: report SSH result explicitly (sent/acknowledged/failed + reason), no silent spinner; timeout values shown to user.

## Gates
1. Implement wake fix + version bump (this file = spec). Build: ./gradlew assembleDebug.
2. Build proof: aapt version check, apksigner verify, launch test (emulator) logcat clean of FATAL. Install-over-existing signature match verified via cert fingerprint vs ~/.android/debug.keystore.
3. Independent Reviewer diff review + settings-key preservation + permission audit.
4. UX reviewer click matrix on built APK (wake button, status states, settings, WebUI, sleep/power-off, error toasts).
5. Handoff: APK path + SHA-256, owner install-over steps, settings to verify, Wi-Fi wake test steps.
6. AUTOPUSH/PUBLISH AUTHORIZED: commit, push, GitHub Release v1.0.6 with APK attached.

## Crew
Lead: nemotron-3.5-super-vl-120b-a12b. Builder: GLM-5.3-Flash. Reviewer: independent NVIDIA model. UX reviewer: fresh pane. Docs: Builder. PowerPC OUT of run (no Ollama, no waking, no SSH, no 192.168.0.33 calls from crew).

## Context budget
Report context size/usage per gate; >150K = /new + re-brief from files.
