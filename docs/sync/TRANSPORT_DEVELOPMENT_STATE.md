# Independent transport development — work state

Owner of this file: the independent transport agent. The primary agent's work-state records are not modified. Evidence lives in [ADDITIONAL_TRANSPORT_QUALIFICATION.md](ADDITIONAL_TRANSPORT_QUALIFICATION.md).

## Context
- Worktree `/home/obtuse/git-worktrees/pumping-transports`, branch `dev/independent-transports`, baseline `db75d62` (1.6.8-dev / code 35). `main` had no later commits at bootstrap. The primary agent's staged 1.6.9-dev work in its own checkout was not used.
- Coordination: `~/.local/state/pumping-tracker/coordination/` holds `TRANSPORT_INTERFACE_CONTRACT.md` (provisional), `PRIMARY_AGENT_HANDOFF.md` and `DEVICE_RESERVATIONS.md` (append-only). Lock: `~/.local/state/pumping-tracker/locks/android-hardware.lock`. The harness takes it with `flock` for every device session.
- Scope limits: synthetic only; no push, merge, publication or official version codes; no changes to the ARQS or E2EE repositories; the coordinator, outbox, receipts, engine and pairing are not redesigned.

## Decisions
1. **Isolated experiment identity.** `-PpumpingTransportExperiment=<tag>` sets `applicationIdSuffix .debug.xport` and versionName `<base>-dev+xport.<tag>`, keeps versionCode 35, and skips official staging. It requires `-PpumpingSecurePreviewRepository`. *Why:* the primary agent's 1.6.9-dev/code 36 and its synthetic state are installed on the shared devices and must not be overwritten. No competing official code is allocated.
2. **Experiment sources** are in `app/src/transportExperiment/` (code plus a manifest overlay through `variant.sources.manifests.addStaticManifestFile`), `transportExperimentAndroidTest/` and `transportExperimentTest/`. *Why:* the secure-preview manifest is already the debug manifest, so an overlay avoids touching it.
3. **Bluetooth reuses `OpaqueFrame`** over a `BluetoothSocket` session with sequential request/reply exchanges. It is not mislabelled as an existing `RouteKind`; the enum extension is proposed in the contract.
4. **Insecure (unbonded) L2CAP**, with authentication by E2EE `probe` only. *Why:* it avoids system pairing prompts and bonds on personal devices, and identity stays in the E2EE layer.
5. **Rendezvous advertises a protocol UUID plus PSM plus a per-session random token**, with no persistent identifier. A wake beacon is PSM 0 and is never connectable.
6. **Wi-Fi Direct investigation stopped at its bound**; BLE is prioritised (see the qualification document).

## Completed (commits)
- `d99c199`: experiment identity, BLE L2CAP transport, rendezvous, link tuner, Bluetooth Lab, fixtures (raw, E2EE, envelope sizes, P2P probes), Wi-Fi Direct diagnostics, lock-holding harness.
- `1a30322`: BLE PendingIntent wake and wake-then-sync, harness commands for wake/wakesync/p2p with restored device-state changes, summary script.
- `b0eb569`: logic unit tests and these docs. The next commit adds the Wi-Fi Aware adapter and fixture, and updates the docs.

## Verification performed
- Default configuration (no experiment properties), after the `AndroidWifiDirect` change: 558 debug unit tests passed, 0 failed; `lintDebug` 0 errors / 14 warnings (`dev-builds/transport-work/default-verify.log`).
- Experiment configuration: 7/7 Bluetooth logic unit tests pass. Debug and androidTest APKs package.
- Physical: see the qualification document. Every device session is listed in `DEVICE_RESERVATIONS.md`.

## Device-state changes (all restored)
The temporary changes were Wi-Fi disable (coexistence), `stay_on_while_plugged_in` on the tablet, and `deviceidle force-idle` on the tablet; each was restored and verified. The xport package and its test package remain installed on both phones with runtime Bluetooth/Nearby permissions granted. Its BLE wake scan is unregistered at the end of every trial. No bonds were created, no device names changed, and no official package was touched.

## Known defects and limits
- BLE goodput is about 26 KiB/s (30 KiB/s with Wi-Fi off); there is no BLE data path below API 29.
- S21 wake→serving takes about 6 s against about 1.3 s on the tablet; not diagnosed.
- The Tab S6 Wi-Fi Direct `ERROR` is unresolved. Testing it unlocked needs the owner.
- The Wi-Fi Aware data path is unmeasured (blocked; see Blockers). Bluetooth Lab light/dark was verified on the emulator; the light status-bar icons have low contrast (inherited from the shared theme).
- All evidence is USB-powered; there is no battery or reboot qualification.

## Abandoned approaches
- Wi-Fi Direct on-demand-enable wait/retry as a fix: disproved (the retry also fails while the state reads enabled). The code is kept for diagnostics only.
- Screen-on as the Wi-Fi Direct fix: disproved (12/12 tablet failures across screen states).
- A uid-level location AppOps override as a stand-in for a foreground Aware app: ineffective, so it was removed. A show-when-locked activity: kept for unlocked devices, but it cannot pass a secure keyguard.

## Blockers (owner action)
- **An unlocked Tab S6 for a supervised session.** It is needed for Wi-Fi Aware (API 32 location is while-in-use, and the secure keyguard blocks a foreground stand-in) and for the last Wi-Fi Direct variable.
- **Google Nearby:** approve fetching and adding `play-services-nearby` under the proposed isolated source set, or keep it excluded.

## Next steps
1. Primary-agent review of the contract and the BLE integration requirements (`RouteKind.BLUETOOTH`, coordinator use of `BluetoothRoute`).
2. After the owner unlocks the tablet: Aware data-path throughput and E2EE delivery (fixture `aware` with `aware-foreground=true`), then the Wi-Fi Direct unlocked retest.
3. Longer BLE soak, distance and obstruction trials, and battery-powered wake trials with the owner.
4. Nearby implementation only after approval.
