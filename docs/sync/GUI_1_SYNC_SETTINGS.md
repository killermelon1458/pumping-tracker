# GUI-0 and GUI-1: GUI development identity, startup pairing state and synchronization settings

The baseline and qualification below are historical. The current GUI handoff and the app-wide rule for actionable prerequisites are in [the consolidated handoff](CONFLICT_ENGINE_AND_GUI_HANDOFF.md#claude-entry-and-acceptance-sequence) and its [current settings matrix](REMOTE_AUTHORIZATION_AND_LEGAL_ACCESS.md#owner-feedback-and-actionable-prerequisites-follow-up-10).

Track: GUI (`dev/gui`, worktree `~/git-worktrees/pumping-gui`), baseline `df8166b`. Not integrated into main.
Owner-testable build: `1.6.16-gui` (code 43, `dev.killermelon1458.pumping.gui`, launcher "Pumping GUI"); its exact source commit, SHA-256 and test record are in `dev-builds/1.6.16-gui/BUILD_INFO.md` in the GUI worktree.

The handoff referenced `OWNER_LIVE_REVIEW_1_6_15.md` and `SYNC_SETUP_UX_PLAN.md`; neither exists in the repository or on this machine. This work follows the handoff text, `PAIRING_UX_DESIGN_GOALS.md`, `PRODUCTION_SYNC_V1.md` and the PT-0020 audit (`cc214ca`).

## GUI-0 (`392b21f`)

- `-PpumpingGuiDevelopment=true` switches only the debug build type to `.gui`, `<pumpingGuiVersion>-gui`, `pumpingGuiVersionCode` and the label "Pumping GUI". Without it, debug (`.debug`, "Pumping Dev") and release are unchanged. Production ID and signing are not touched.
- The GUI identity has its own data, Keystore aliases, synchronization identity and relay registration, because they are all scoped to the package. Merged-manifest authorities are package-relative.
- Profile footer shows `GUI development build · <application id>`. Staging accepts `-gui` only for the debug channel bound to `.gui` (`tools/stage_apk.py`, tested).

## GUI-1 (`acdaf31`, `8a9a5bd`)

**Startup pairing state (PT-0020).**
- `TrackingSyncStatus.pairing` is `UNKNOWN | ABSENT | LINKING | PAIRED | UNAVAILABLE | RESET_REQUIRED` and starts `UNKNOWN`.
- The runtime reads the persisted relationship from local storage before any transport work, without the pass lock, on foreground start, in settings and in background jobs. A never-enabled install is classified as absent without creating an identity.
- A local read only fills an undetermined state, so it never overwrites a pass or an explicit action.
- Failures become "Sync unavailable" (retry) or "Sync needs reset". "Pair device" appears only when absence is established.
- There are no delays, optimistic defaults or extra caches.

**Settings.** One state-driven screen covering checking, disabled (intro, connection choice, "Enable synchronization and pair"), disabled-but-paired, unpaired, pairing in progress, awaiting review, operational, offline, paused, unavailable and reset required. It is organized into these sections:
- This device: editable name.
- Connections: Local network (IP) and Remote relay, with the cellular option. Separate checks for the IP peer, the relay server and the relay peer; each is shown only when its method is on, and each is disabled with a reason when its prerequisite is missing.
- Manage: pause/resume, turn off with confirmation, and unpair or cancel linking.
- Advanced (collapsed): ARQS relay address (default `https://arqs.voidpoint.us`) with "Use default", this device's IP addresses, fingerprint, report export and identity reset.

**Guided QR.** Full-screen "Step 1 of 2 · Invitation" / "Step 2 of 2 · Response" screens with numbered steps, plus copy and manual entry.
- Approval dialogs, peer fingerprint and dataset review (merge, keep, replace) are unchanged and still required. Nothing is approved or combined without the existing confirmations.
- Back or Close leaves the exchange open (re-showable). Cancel pairing ends it.
- An invalid or expired code reports that nothing changed.

**Connection checks.**
- The relay server check uses the unauthenticated ARQS `health()` call: it works without pairing, sends no credentials and does not register the device. Its messages state that it does not test the paired device.
- Peer checks report only an answer from the paired device.
- VPN wording says Pumping uses the VPN address shared at pairing and does not discover new VPN addresses.

**Lifecycle.**
- Turn off keeps records, trust, relay registration and routes. Pause and resume are separate.
- Unpair, relay deletion and identity reset are separate destructive actions, each confirmed.
- There is no automatic disable. "Cancel setup and turn sync off" ends an abandoned setup.

**Pill.** The layout and conflict indicator are kept.
- The pill is withheld while the pairing is unknown.
- It shows "Syncing" with a spinner, "Synced" for 60 seconds after a confirmation, and "Last synced <time or date>" otherwise ([settled rules](../gui/GUI_STANDARD.md)).
- During the dataset review it shows "Review history". Relay custody alone is never shown as peer synchronization.

**Profile.** The footer reads "Pumping <version> · Local-first · Free · No ads".

## Verification

Automated, JVM:
- 611/611 debug and 605/605 release unit tests, including 9 startup-state, 5 settings-model, pill-label and an HTTPS relay-health test (GET `/health`, no `Authorization` header, no registration).
- Lint: 0 errors.
- Staging tools: 36/36.

Emulator, API 36.1, GUI package, synthetic data:
- Settings walkthrough (`SyncSettingsWorkflowTest`) passed: disabled intro, enable, unpaired actions, invalid manual data, invitation QR, Close/Back keeping the exchange, pause/resume, advanced, cancel setup.
- Paired cold start (`SyncColdStartTest`), online and in airplane mode: the status went from withheld/`UNKNOWN` to "Last synced" in about 1 s, and "Pair device" never appeared.
- Regular instrumented suite: 207 run. All synchronization, identity and pill cases pass. Two remaining failure groups are outside GUI-1:
  - Ten text-entry/unit workflow cases fail identically on the GUI-0 commit `392b21f`.
  - `BetaIdentityWorkflowTest.permanentIdUsesExistingNamespaceAndRegisteredComponents` asserts the stale hardcoded version `1.6.7-dev`.

Emulator plus physical S21, IP only, no relay, synthetic GUI installs:
- Guided QR pairing in both role orders reached approval and dataset review on both devices.
- In each order the emulator reached Paired. The S21, which cannot initiate connections to the NATed emulator, kept "Merge approved. Waiting for the other device." That is the same pattern as PT-0021 (evidence added there). No pass, route or approval code changed in GUI-1.
- The S21 then cold-started to "Review history", not "Pair device".

Not performed:
- Physical two-way pairing to the operational state. The Tab S6 is owner-reserved, and the emulator is not reachable from the phone.
- API 26.
- Hosted relay tests: deliberately avoided, to prevent relay registration.
- Owner physical acceptance.

## Owner test sequence (1.6.16-gui)

1. Install with `adb install -r Pumping-1.6.16-gui.apk`. It appears beside the existing apps as "Pumping GUI" with empty data; Profile shows the GUI identity line.
2. Profile › Synchronization: check the intro, the connection choices and "Enable synchronization and pair".
3. On two devices with the GUI build on the same Wi-Fi:
   - On device A, choose Show invitation QR. On device B, choose Scan pairing QR, approve, and show the response.
   - On device A, choose Scan response and approve. Review the shared history on both devices, then merge.
4. Check the pill, Sync now, "Test local connection to paired device", and (with remote relay on) "Test relay server" and the relay peer test.
5. Force-stop and reopen while paired, online and in airplane mode: the pill must never read "Pair device".
6. Pause/resume, then turn sync off and on again: the records and pairing remain.
7. Try back, close and cancel during pairing, plus an invalid or expired code.
