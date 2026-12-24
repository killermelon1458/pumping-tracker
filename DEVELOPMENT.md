> Current policy: every official APK has a reserved full version identifier, appropriate Android code, exact local source commit, SHA-256 and build metadata. [Build policy](docs/VERSIONING.md) · [Project defect tracker](docs/BUG_TRACKER.md)

# Development builds and revision counters

The milestone sections below describe historical work. Check the build-history index and [versioning policy](docs/VERSIONING.md) before allocating a new official version.
The authoritative policy is [docs/VERSIONING.md](docs/VERSIONING.md). Pumping uses **MAJOR.MINOR.REVISION** with a build-channel suffix. The third number is an intentional revision counter, not strict Semantic Versioning.

The published `1.4.0-beta.1` (code 7) remains unchanged. Stages 1–3 added breastfeeding context, pump profiles, power-pump intervals, Room 6 and native backup v4. Accepted UX baseline `1.4.7-dev` (code 14), commit `40c8e04` / tag `v1.4.7-dev`, retains independent date/time wheels, semantic discard and immediate Duration synchronization. Accepted `1.4.8-dev` (code 15), commit `70e373f` / annotated tag `v1.4.8-dev`, adds Stage 4A combined statistics filters and comparisons and is promoted unchanged to `1.4.8-beta` (code 15). Legacy-export improvements (Stage 4B) remain deferred. See [the implementation/acceptance plan](docs/NEXT_BETA_PLAN.md).

## Advance and promote

`gradle.properties` holds the single shared `pumpingVersion` and `pumpingVersionCode`.

- Advance REVISION and Android versionCode together when completing a feature or subsequent bug-fix revision.
- Promotion can retain the validated revision number. The full production identifier is distinct, and its Android code must exceed previously staged codes for that application ID.
- Keep public production version codes increasing relative to previously distributed production builds. Do not publish changed production content under an already distributed version code.
- Do not pre-create future revisions. Keep existing release tags and assets immutable.

## Build identities

| Property | Debug | Release |
| --- | --- | --- |
| App ID | `dev.killermelon1458.pumping.debug` | `dev.killermelon1458.pumping` |
| Name | Pumping Dev | Pumping |
| Version suffix | `-dev` | `-beta` for beta, none for stable |
| Signing | Standard Android debug key | Existing permanent release key |
| Debuggable | Yes | No |
| Launcher icon | Bottle with blue DEV badge | Original bottle |

Both use namespace `app.pumping` and the same data/backup schemas. Android isolates their databases, settings, persisted alarms, permissions and notification channels by package/UID. Explicit PendingIntents target the owning package. SAF backup import/export accesses only the running variant's records; a deliberately selected external backup can be exchanged between variants. Export filenames/formats remain unchanged, so choose separate external destinations if retaining both variants' exports.

No automatic copying/migration between the two apps is performed. An old debug build using the production ID is not upgraded by the new Dev app. Never uninstall or clear a real-data production installation to run development tests.

**Release and development data (owner policy, 2026-12-21).** The signed release app is the owner's daily-use app, and its records are authoritative. Development builds use separate app identities and are disposable test environments. Personal records the owner imports into one are disposable backup copies. In authorized tests, development data may be imported, edited, replaced, reset or deleted. Prefer the normal stores and workflows (Backup & restore, pairing, synchronization, conflict review) to extra isolation, mock surfaces or labs; use a lab only for conditions that ordinary paths cannot reach. Verify the target package before any destructive operation, never touch the release app's data for testing, and build fixtures from invented data only. Device, relay and network authorization still apply.

## Build and test

```bash
./gradlew :app:packageDebug :app:testDebugUnitTest :app:lintDebug
python3 -m unittest discover -s tools/tests -v
```

Use a disposable emulator for `./gradlew :app:connectedDebugAndroidTest`; instrumentation and its synthetic provider derive their IDs from the Dev package. `assembleDebug` automatically runs `stageDebugApk`; `assembleRelease` runs `stageReleaseApk` after the existing release-signing guards. Each staging task consumes AGP's completed APK artifact and the configured variant output's `versionName`, `versionCode` and application ID. It verifies the actual APK with SDK tools and stages debug artifacts in `dev-builds/<versionName>/Pumping-<versionName>.apk`, with `.apk.sha256` and `.build.json` verification reports beside them. Release artifacts remain in `test-builds/`; that workflow is unchanged. Python 3 (`python3` on PATH) is required. No version is hardcoded into the staging task.

Use the staging tasks only when creating a new official artifact from its exact committed inputs. Once staged, the full identifier belongs to those bytes and source. A later build uses a new identifier, even if the first never went to testers or was rejected. Archive or transfer the original bytes with their metadata. Moving the original does not free its identifier. Only explicit circumstance-specific owner authorization can make an exception. Record commands, results and limitations in the local versioned report.

```bash
adb install -r dev-builds/1.5.6-dev/Pumping-1.5.6-dev.apk
```

Profile displays the variant's generated `BuildConfig.VERSION_NAME`, e.g. `1.4.10-dev`. Production updates retain their permanent ID/certificate and preserve all user data through tested migrations. See [RELEASE_SIGNING.md](RELEASE_SIGNING.md) for owner-configured external credentials, signing guards, verification and manual publication. The verifier reads the shared revision and stages the versioned beta or stable APK only after verifying a genuine release. A version convention alone does not authorize a release, tag, upload or publication. Each action still requires explicit owner authorization.


## Commit and tag checkpoints

Commit exact official build inputs locally before staging. Tags, pushes and publication require separate explicit owner approval. Keep generated APKs, private reports, records and signing material out of Git. The first historical checkpoint is the accumulated 1.4.2-dev state. Do not reconstruct earlier provenance from assumptions.

## Defects across development tracks

Use [docs/BUG_TRACKER.md](docs/BUG_TRACKER.md) for intake, investigation, assignment, deferral, corrections, testing, independent review and regressions. Maintain it from first report through resolution. Coordinate worktree claims and handoffs there and in the shared coordination directory. Keep raw private reports and sensitive security reproductions in restricted evidence locations.

## 1.4.8 beta provenance

The signed 1.4.8-beta application was built from clean accepted commit `70e373f7027cd97843475554f9b1904a4aa2c306`. Release preparation changes documentation only; application, resources, manifests and Gradle/build-tool inputs are identical to that build commit. Preserve the original build receipt rather than claiming the APK was rebuilt at the documentation commit. The annotated beta tag identifies the final reviewed release tree; local release provenance records both commits and the input-equivalence check. No application rebuild or key access is needed for documentation-only changes.

## 1.4.9 development milestone

The accepted preceding private build is **1.4.9-dev / code 16**: history context cleanup, stash date/time and semantic-discard parity, reusable customizable editor sections, and an app-wide Clock face / Scroll wheels preference (default Clock face). [Editor layout notes](docs/EDITOR_LAYOUTS.md) describe persistence, visibility safeguards and the device-local backup limitation. Published 1.4.8-beta, its tags/APKs and release workflow remain unchanged. No Stage 4B work is included. Source is prepared for review without a commit or tag; physical-device acceptance is still required.

## 1.4.10 editor organization correction

Owner-tested 1.4.9 remains an immutable artifact. Current development is **1.4.10-dev/code 17**, retaining the cumulative uncommitted 1.4.9 implementation. Time picker and Edit Layout use the same compact text controls in a scrollable footer outside reorderable sections. Layout rows place Show, name, Up, Down and handle in one line; required checkboxes are locked on. Saved layouts and form state are unchanged. Physical acceptance is pending; no Stage 4B or release publication.

## 1.4.10 beta promotion checkpoint

The owner physically accepted 1.4.10-dev and authorized a two-phase production promotion. Phase A commits accepted source and release documentation, then stops for owner-local signing using `./gradlew --no-daemon --no-configuration-cache :app:assembleRelease`. Release suffix/identity produce 1.4.10-beta/code 17 without changing the accepted application source. Phase B requires certificate/identity validation, signed 1.4.8-beta upgrade and focused fresh-install checks before authorized publication. Reuse the existing development test reports. See [release notes](docs/releases/1.4.10-beta.md); no Stage 4B/1.5.0 work.


## 1.5.0 Feeding development milestone

Current development is **1.5.0-dev / code 18**, above published 1.4.10-beta/code 17. The five tabs are Pump, Feeding, Stash, Stats and Profile. Feeding is independent of pumping and stock; optional stock withdrawals and consumed milk have distinct quantities and durable audit identities. Room 6→7 is additive; native JSON v5 retains v1–v4 and legacy iOS import compatibility. See [Feeding decisions](docs/FEEDING.md). No networking, synchronization framework or Stage 4B is included. New feeding layouts and live reminder schedules remain device-local; supported interval/reference preferences can be backed up without activating alarms on import.

Use the existing version-derived staging workflow. This milestone is for owner physical-device review, with standard debug signing and separate development storage. Do not commit, tag, publish or use production signing without further authorization.


## 1.5.1 Feeding UX and direct breastfeeding

The 1.5.1-dev/code19 milestone preserved the1.5.0 APK and cumulative staged work. Room7→8 adds an independent direct-nursing flag/nullable measurement without reinterpreting old bottle sources; nativev6 retains v1–v5/iOS imports. [Feeding semantics](docs/FEEDING.md) define source combinations, mixed authority, optional timing, local end-toggle preference, stock invariants and independent Pump context. Profile groups equipment/supplies and separates parts; Pump's existing manager is accessible in the editor. No synchronization, auto associations, nursing timer or Stage4B. Stage for review only: no commit/tag/push/publication until separately authorized.

## 1.5.2 physical-acceptance UI correction

Feeding Time controls now keep Record end time last, with Duration first when enabled. Stash removal and Feeding notes use concise labels. Optional validation, timing state, Room8/nativev6 and reminder implementation are unchanged. [Reminder audit](docs/FEEDING_REMINDER_BEHAVIOR.md) explains actual behavior and pending owner design decisions. Test results, hash and physical-device checklist live in `dev-builds/1.5.2-dev/BUILD_INFO.md`. Preserve all earlier artifacts. No commit, tag, publication or Stage4B is authorized.

## 1.5.3 Feeding release stabilization

Feeding reuses Pump last-record/action styling and its grouped-card presentation. Only Set reminder and Log feed appear at the top. Formula management remains in Profile and Log Feeding; daily intake summaries are in Stats → Feeding. Start-based automatic Feeding alerts are single occurrences, with durable consumed-event identities and explicit migration from the earlier cadence. One pending feeding occurrence is supported; manual selection replaces it without disabling Automatic for a later feeding event. No Pump scheduler, Room8/nativev6, navigation architecture or Stage4B changes. The source baseline1.5.2 was matched to its recorded patch and locally committed; earlier exact1.5.0/1.5.1 rollback trees were not reconstructed.

## 1.5.4 daily history headers

Pump and Feeding use one four-column daily header: date, parent-record count, duration, volume, with middle-dot separators. Known subtotals carry + before the unit; entirely unknown totals use an em dash. Volume uses Display Units and the existing canonical formatter. See [header semantics](docs/DAILY_HISTORY_HEADERS.md). This is presentation only; Room8/nativev6, reminders, editors and navigation remain unchanged. Preserve previous artifacts; commit the tested source locally and record its hash with the versioned APK. No tag/push/publication.

## 1.5.5 compact daily history headers

Presentation only: intrinsic-width fields, distributed spare space, no middle dots, shared14sp bodyMedium with bold volume. Normal widths/scales use one20dp line with the original8dp tile gap. A FlowRow fallback retains the chosen font scale and full values; date stays atomic and can scroll only if exceptionally wider than the viewport.1.5.4 totals/uncertainty/zero/unit/date semantics remain untouched. See [current header behavior](docs/DAILY_HISTORY_HEADERS.md). Preserve previous APKs; local verified commit required, no tags/push/publication.


## 1.5.5 stable qualification (owner-approved code23 baseline)

Stable preparation uses version1.5.5/code24 and `pumpingReleaseChannel=stable`, no `-beta` suffix. No application functionality changes are authorized. Preserve accepted development APK/code23 unchanged. Use `:app:packageDebug` for the internal code24 qualification APK rather than attempting immutable dev1.5.5 staging. Full host/emulator/tooling/lint qualification is required; signed production packaging and actual signed upgrades remain mandatory gates. Current GitHub distribution requires an APK, not a new AAB/Play workflow. Local preparation commit only; no tags/push/publication. See [qualification](docs/releases/1.5.5-qualification.md) and [signing](RELEASE_SIGNING.md).


1.5.5 final production qualification is complete with the owner's permanent-signed APK fromcdeff87, without application changes/rebuild. The full accepted campaign is reused; focused actual signed upgrade/fresh/native/notification/reboot checks pass. Documentation-only finalization records a separate commit. See [final checklist](docs/releases/1.5.5-qualification.md); no tags/push/publication without new authorization.

### 1.5.6 workflow units

The three independent input preferences and native preference compatibility are documented in [INPUT_UNITS.md](docs/INPUT_UNITS.md). Use `./gradlew :app:assembleDebug` to stage `dev-builds/1.5.6-dev/Pumping-1.5.6-dev.apk`. Preserve all prior artifacts. Room8/nativev6 remain unchanged.

### Synchronization planning

[docs/SYNCHRONIZATION_PLAN.md](docs/SYNCHRONIZATION_PLAN.md) governs synchronization architecture. [Production Sync V1](docs/sync/PRODUCTION_SYNC_V1.md) governs the approved product, implementation and acceptance. Pass both pinned secure-preview and ARQS repository arguments to build normal synchronization in either Android variant. Both variants open the same ordinary database path and preferences within their separate Android application IDs. Only the dedicated debug laboratories use other stores. Test normal workflows with fixtures in the development package. Household data requires explicit production security approval before synchronization. Use `:app:packageDebug` for an unstaged candidate and `:app:assembleDebug` to stage the verified version. [Stage A](docs/sync/STAGE_A_AUDIT.md) audits 1.5.6-dev and the read-only ARQS contract/client. Protocol/security proposals and inventory/numbering/restore decisions require owner review before invasive implementation. Reminder and navigation refactors remain deferred; reminder synchronization is a future extension.

Persisted normal-app physical fixtures require an explicit instrumentation build with `-PpumpingTrackingQualification=true`. That runner uses the installed development app’s database. Limit it to named fixture classes on dedicated test installations under the hardware flock. Keep the standard in-memory instrumentation runner for general test runs.
