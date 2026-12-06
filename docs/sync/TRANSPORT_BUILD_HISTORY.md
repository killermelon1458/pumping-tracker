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
