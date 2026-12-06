# Pumping Transport build history

Owner-testable builds of the independent transport qualification app (application ID
`dev.killermelon1458.pumping.debug.xport`, shown as **Pumping Transport**). Each numbered build is one exact,
validated APK built from one local commit. Numbers are never reused. `dev-builds/Transport-Latest.apk` is always
byte-identical to the newest numbered build below. The transport build number is independent of the primary
application's official version codes.

Install path for the owner: `/home/obtuse/git-worktrees/pumping-transports/dev-builds/Transport-Latest.apk`.
Staging: `tools/experiments/stage_transport.py`, which refuses an APK whose embedded build number, commit, label or
launcher count does not match.

## Before numbering (superseded; kept for traceability)
Engineering artifacts in `dev-builds/transport-work/artifacts/`. They are not for owner installation. They show
several launcher icons, the in-app name "Pumping Dev", and no Profile entries for the qualification tools.
- `pumping-xport-qualification-dfc8176.apk` (SHA-256 `85b48341…`): first TOFU pairing build.
- `pumping-xport-qualification-05ae5b5.apk` (SHA-256 `be77b10d…`).
- `pumping-xport-qualification-ca164cb.apk` (SHA-256 `705fdc2e3db1631765006ff60022bf1812079e19490afb6801a5575f6b6e8375`):
  the build offered on 2026-12-02. The owner could not find the qualification tools: they were behind a separate
  "Pumping Qualification" launcher icon, next to a "Pumping Bluetooth Lab" icon.

## Transport build 001
- File: `dev-builds/Transport-001.apk` (also `dev-builds/Transport-Latest.apk` when staged)
- Application: Pumping Transport · `dev.killermelon1458.pumping.debug.xport` · 1.6.8-dev+xport.bt1 · versionCode 35 (not an official code)
- Source commit: `faa857437adbce8a40f9ef93fbfe22d75af8bf11`
- SHA-256: `9cc692e253c62a310c71156f436666548f352aeecc465c40d62b2f3901389aeb`
- Built and staged: 2026-12-06 17:20 CST
- Validation: Owner-workflow UI runs 1fd1cd3c and 0f958241 on Galaxy S21 (Android 14/One UI, owner Battery Saver on) and Galaxy Tab S6 (Android 12), this exact APK installed and opened from the app (no direct tool launches): one launcher entry opening the normal app; Profile -> Development tools lists Transport Qualification, Bluetooth Lab, Transport Lab, Synthetic Sync; every tool returns by its button and by Back; build number on Profile and Qualification; coexists with Pumping Dev 1.6.11-dev; TOFU pairing; Bluetooth endurance single-role and automatic both-directions with role reversal; cancel; process-death recovery; sleeping-phone sync (tablet asleep, S21 asleep under Battery Saver, home Wi-Fi first, 5 repeats 5/5); battery sampler start/stop; copy and export; light and dark themes; denied permissions.
- Changes: First numbered build. App renamed Pumping Transport; one launcher icon; all tools under Profile -> Development tools with a visible return path; step-by-step guide per test; automatic both-directions endurance; sleeping-phone results recorded on the woken phone; home-Wi-Fi-first wake; build number shown in the app and exports.
- Known limitations: On the Tab S6 the icon tap and Android's app-settings label could not be exercised by automation because of its PIN lock screen (verified on the S21 with the same APK; tablet opened with the icon's launch request, then normal taps). Bluetooth endurance sometimes reaches only 18-19 of 20 connections (reported as FAIL, which is a genuine transport result). Android 8-9 unsupported-capability path and first-time permission prompts were not exercised. The home-Wi-Fi route is learned at pairing; re-pair if the network changes.
