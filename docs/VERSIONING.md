Pumping — Versioning and Build Artifact Policy

This document defines the authoritative versioning, build identity, APK naming, and release progression conventions for Pumping.

All development agents, tracks and build workflows must follow these rules. Historical milestones below record the practice at the time. The following rules govern every new official staging action.

Version naming

Use the format:

"MAJOR.MINOR.REVISION-CHANNEL" for dev/beta, or "MAJOR.MINOR.REVISION" for stable

Supported channels:

- "dev" — private development and testing builds.
- "beta" — validated, release-signed public beta builds.
- Stable production releases have no channel suffix (for example, `1.5.5`).

The revision number increments for each new feature, functional change, or bug-fix revision.

Do not maintain separate "dev.1", "dev.2", "beta.1", or similar counters for new releases under this convention.

Do not increment REVISION merely because an already-validated development revision is being promoted to beta.

Examples:

Version| Purpose
1.4.0-beta.1| Existing historical public release; do not rename
1.4.1-dev| Quick Log timing UX update
1.4.2-dev| Breastfeeding context and persistence foundation
1.4.3-dev| Pump profiles and breastfeeding label correction
1.4.3-beta| Public beta containing the validated 1.4.3 changes
1.4.4-dev| Power-pump tracking with optional intervals (UX rejected)
1.4.5-dev| Stage 3 timing UX correction and history indicators (Duration regression found)
1.4.6-dev| Accepted Stage 3 checkpoint, including immediate Duration synchronization
1.4.7-dev| Independent date/time controls, native time wheels and semantic discard detection
1.4.8-dev| Stage 4A filterable statistics and pump comparisons
1.4.8-beta| Promotion of the accepted 1.4.8 development milestone
1.4.9-dev| History cleanup, stash timestamp/discard parity, independent editor layouts and global picker style
1.4.10-dev| Scrollable customization footer and compact section layout rows
1.4.10-beta| Accepted public editor-customization milestone
1.5.0-dev| Independent Feeding tracker, formulas, optional stock integration, Room 7 and native backup v5
1.5.1-dev| Feeding multiselect/nursing, editor consistency, Room 8 and native backup v6
1.5.2-dev| Physical-acceptance Feeding Time tile/label corrections and reminder behavior audit
1.5.3-dev| Feeding visual parity, Stats intake summaries and single-occurrence reminders
1.5.4-dev| Shared four-field daily history headers with partial/missing totals
1.5.5-dev| Compact intrinsic-width daily history headers without separators
1.5.5| Stable release preparation of the accepted development functionality

The historical "1.4.0-beta.1" release is grandfathered into the convention.

The revision component is a project development counter, not strict Semantic Versioning.

Android version codes

Android "versionCode" is an integer and must increase as development revisions advance.

The current public baseline is 1.5.5 stable, version code 24. Historical 1.4.0-beta.1 uses code 7.

Examples:

Version| Version code
1.4.0-beta.1| 7
1.4.1-dev| 8
1.4.2-dev| 9
1.4.3-dev| 10
1.4.3-beta| 10
1.4.4-dev| 11
1.4.5-dev| 12
1.4.6-dev| 13
1.4.7-dev| 14
1.4.8-dev| 15
1.4.8-beta| 15
1.4.9-dev| 16
1.4.10-dev| 17
1.4.10-beta| 17
1.5.0-dev| 18
1.5.1-dev| 19
1.5.2-dev| 20
1.5.3-dev| 21
1.5.4-dev| 22
1.5.5-dev| 23
1.5.5| 24 (stable)
1.5.6-dev| 25
1.5.7-dev| 26 (immutable Stage B engineering checkpoint)
1.6.0-dev| 27 (accepted Stage B synchronization baseline)
1.6.1-dev| 28 (synthetic physical transport qualification)
1.6.2-dev| 29 (Direct sequencing and cross-device diagnostics)
1.6.3-dev| 30 (local diagnostics and engineering connection analytics)
1.6.4-dev| 31 (synthetic two-QR pairing and secure LAN preview)
1.6.5-dev| 32 (direct QR approval, dark theme and synthetic LAN scheduling)
1.6.6-dev| 33 (unified pairing and authenticated LAN preview)
1.6.7-dev| 34 (synthetic sync timings, route reuse and Profile launch shortcuts)
1.6.8-dev| 35 (synthetic ARQS synchronization and static V1 review dependency)
1.6.9-dev| 36 (combined synthetic LAN and ARQS coordinator)
1.6.10-dev| 37 (durable synthetic scheduling and authenticated LAN freshness)
1.6.11-dev| 38 (accumulated synthetic backlog recovery, pairing, and transport corrections)
1.6.12-dev| 39 (authenticated ARQS enrollment after IP pairing and transport attribution)
1.6.13-dev| 40 (first normal synchronization interface)
1.6.14-dev| 41 (regular tracking store restored, compact headers, device names and status corrections)
1.6.15| 42 (local stable-format synchronization release preparation)
1.6.19-dev| 46 (integrated GUI track and primary synchronization corrections; 1.6.16-gui to 1.6.18-gui, codes 43 to 45, are the independent GUI line)
1.6.20-dev| 47 (GIR-01 relay rejection handling on the integrated 1.6.19 baseline)
1.6.21-dev| 48 (authenticated relay deletion and record-driven synchronization indicator)
1.6.22-dev| 49 (independent relay server migration and trusted reconnection)
1.6.23-dev| 50 (authenticated transport preferences and bounded relay resume)
1.6.24-dev| 51 (productive muted relay drain and stable synchronization pill)
1.6.25-dev| 52 (offline legal drafts and Remote authorization)
1.6.26-dev| 53 (proactive Remote authorization and upgrade choices)

Development and beta builds of the same revision may share a version code because their Android application IDs differ.

A public beta must always have a greater version code than the previously published production version.

Never decrease the version code within an existing installation channel.

Application identities

Development builds:

- Application ID: "dev.killermelon1458.pumping.debug"
- App label: "Pumping Dev"
- Version suffix: "-dev"
- Standard Android debug signing
- Debuggable
- Independent application data

Production beta builds:

- Application ID: "dev.killermelon1458.pumping"
- App label: "Pumping"
- Version suffix: "-beta"
- Permanent production release signing certificate
- Non-debuggable
- Existing user data preserved through upgrades

GUI development builds (independent GUI track, `dev/gui`):

- Built only with `-PpumpingGuiDevelopment=true`, which changes the debug build type alone. Without the property, debug and release identities are unchanged.
- Application ID: "dev.killermelon1458.pumping.gui"
- App label: "Pumping GUI"; Profile shows "GUI development build" and the package
- Version: `pumpingGuiVersion` + "-gui", code `pumpingGuiVersionCode` (gradle.properties), allocated centrally with the other tracks. First allocation: `1.6.16-gui` / code 43.
- Standard Android debug signing, debuggable, independent application data, Keystore entries, synchronization identity and relay registration
- Staged by `assembleDebug` with the property as `dev-builds/<version>-gui/Pumping-<version>-gui.apk` in the GUI worktree. The primary `archive_dev_builds.py` index covers `-dev` builds only; the GUI track retains and indexes its own builds under the same immutability and three-build rules.

Keep the Kotlin namespace independent of the application ID.

Development and production installations must coexist on one device without sharing application storage.

APK filename convention

All distributable APKs must use:

"Pumping-MAJOR.MINOR.REVISION-CHANNEL.apk" for dev/beta, or "Pumping-MAJOR.MINOR.REVISION.apk" for stable.

Examples:

- "Pumping-1.4.1-dev.apk"
- "Pumping-1.4.2-dev.apk"
- "Pumping-1.4.3-dev.apk"
- "Pumping-1.4.3-beta.apk"

The APK filename must match the actual packaged Android "versionName".

Use exactly the app name "Pumping", followed by the version name, followed by ".apk".

Do not distribute APKs using generic filenames such as:

- "pumping-debug.apk"
- "app-debug.apk"
- "app-release.apk"
- "pumping-latest.apk"

Gradle's internal output filenames may remain unchanged. The build/staging workflow must copy the completed APK into the correct versioned filename.

Artifact location

Stage development builds under:

`dev-builds/VERSION/Pumping-VERSION.apk`

For the current checkpoint: `dev-builds/1.5.6-dev/Pumping-1.5.6-dev.apk`.

Each development version directory retains its APK, checksum, automatic `.build.json` verification report, and `BUILD_INFO.md` with actual test results and limitations. `dev-builds/` is ignored by Git but remains available locally for Syncthing; ignoring a directory does not remove it or disable synchronization.

Release APKs and independent release-verification metadata continue using `test-builds/`. Do not change that workflow merely to move development artifacts. Existing historical files in `test-builds/` may remain available locally.

Development APKs, reports and all generated build artifacts are not tracked by Git. Both artifact directories must be ignored.

Keep the three most recent completed official builds under `dev-builds/` for Syncthing. At each completed build handoff, archive older completed directories at `~/archives/pumping-tracker/dev-builds/` after confirming that destination is outside Syncthing. Verify the original APK against its recorded checksum and the entire directory against the archive copy before removing the synchronized copy. Keep active work, incomplete candidates, and testing dependencies in place. Never replace a different archived copy or delete archived builds without owner approval.

Maintain `dev-builds/BUILD_HISTORY.json` with versions, codes, APK hashes, source commits, qualification, owner acceptance and current paths. Historical builds whose exact source cannot be established remain indexed with unknown provenance. The independent transport track manages its own three-build rotation under a separate archive and index.

After writing the completed build's report, run `python3 tools/archive_dev_builds.py` to refresh the index and review candidates. Once both tracks have identified any older dependencies, use `python3 tools/archive_dev_builds.py --apply` with repeatable `--keep VERSION` options for those dependencies. Keep this step out of Gradle's ordinary APK task, which can also produce unfinished candidates.

## Immutable official artifacts

- Before first official staging, choose a unique full version identifier, check the active and archived indexes and released versions, and commit the exact build inputs on the local track. Use an appropriate Android version code, increasing it within the same application ID for the next finished artifact. Different package identities can use independent code sequences. An unchanged revision promoted to a new channel has a distinct full identifier, and must satisfy that channel's code and verification rules.
- Official staging permanently associates the identifier with its exact byte sequence, source commit and checksum. Installation, distribution, audit and publication are later events and do not change the binding. A subsequent source change requires a new identifier for the next completed build. An abandoned, failed, rejected or archived official APK still reserves its identifier.
- Never rebuild, replace, overwrite, or re-sign an officially staged version to refresh that version. For a collision, preserve the original and allocate a new identifier. Only the owner may authorize an exception for the specific artifact and circumstances. Preserve the original and document the scope, approvals and both provenances when an exception is authorized.
- Verification, copying for installation or publication, and archival may use the original verified bytes and metadata. Recheck the checksum after copying. Keep release-only documentation follow-ups separate from the original APK build commit.
- Intermediate compilation and temporary test APKs are exempt. Keep them in Gradle output or clearly labelled ignored work directories. Do not put them in official staging paths or index them as official. For debug tests, use `:app:packageDebug` rather than the automatic staging triggered by `:app:assembleDebug`.

## Official build workflow

1. Confirm channel, available version identifier and appropriate code for the application ID. Independent tracks reserve their own version sequence and follow the same provenance and retention rules.
2. Freeze and commit the exact reviewed inputs before building. Record the local source commit and avoid uncommitted build-input changes.
3. Build the intended Android variant. Resolve the name and code from actual variant metadata and verify packaged identity, version and SHA-256 before handoff. Stage only the intended official artifact.
4. Preserve the APK, checksum and build metadata together. Record application ID, full identifier and code, source commit, SHA-256, build command/time, actual verification, and any limits in the versioned build report. Update the build-history index for the relevant track, including release artifacts and archived locations.
5. Report the exact artifact path and provenance. Qualification, owner acceptance and authorization to publish are separate fields. Any subsequent documentation commit must keep the true APK build commit in the report.

Do not report a build as complete if the expected versioned APK was not created and verified.

Update any existing scripts, tests, documentation, and artifact references that assume a fixed "pumping-debug.apk" filename.

Maintain one authoritative source for the base version where practical. Avoid manually duplicating version strings throughout build scripts.

Promoting development builds to beta

A validated development revision may be promoted to beta without incrementing its revision number.

Example:

"1.4.3-dev" → "1.4.3-beta"

Promotion must:

- Build from the validated source state.
- Switch to the permanent production application ID.
- Use the permanent release signing certificate.
- Produce a non-debuggable release APK.
- Preserve all existing database and backup compatibility guarantees.
- Verify installation over a previous signed production beta.
- Produce a versioned release APK and checksum.
- Pass release verification before publication.

The development and production APKs are separate binaries. Matching revision numbers do not imply byte-identical APKs.

Completed verified development builds require local commits under the owner amendment below. Routine source pushes at qualified development deliveries follow [Source publication and backup](#source-publication-and-backup) below. Tags, releases, APK publication and any other push still require separate explicit authorization.

Never modify previously published release tags or replace published APKs silently.

Data safety

Do not uninstall the production app, clear production storage, or replace the production signing certificate as part of normal development.

Production upgrades must preserve pumping sessions, stash inventory, transaction history, settings, reminders, and associated records.

Development builds may contain disposable test data but must never affect production installation data.

Development Git milestones

1. Each completed, tested development milestone should have a Git commit identifying its exact version. A new feature milestone advances REVISION and versionCode according to this document.
2. An accepted development milestone may receive an annotated version tag only with separate explicit authorization. The standing local-commit authorization does not authorize tags, releases or APK publication. Source pushes are limited to the routine procedure in [Source publication and backup](#source-publication-and-backup).
3. The first checkpoint is the complete tested **1.4.2-dev / code 9** state since the published 1.4.0-beta.1 baseline: Quick Log authority/future-time UX, breastfeeding context, schema 4/native backup v2, Dev identity, versioned staging and related tests/docs/tooling. Do not artificially split that checkpoint into earlier feature commits.
4. Commit reproducible source, resources, schemas/migrations, tests/fixtures that are synthetic, Gradle wrapper/configuration, build tooling and public documentation. Never commit signing credentials/keys, personal records, real backups, private notes, APKs or other generated build artifacts. Do not assume previously tracked files are safe without review.
5. Commit exact source and build inputs locally before building any official APK. Use a descriptive versioned message and record that commit alongside the SHA-256 in BUILD_INFO.md.
6. Temporary builds may record an uncommitted snapshot in their clearly labelled local reports. Never attribute those bytes to a different source commit or promote these reports to official provenance without following the official workflow.
7. Retain build history and verify original bytes before copying or moving an artifact. See the immutable artifact rules above.

## Source publication and backup

Owner policy, 2026-12-18. It supersedes the earlier requirement for separate authorization of each source push, **for routine qualified-delivery source pushes only**.

**Remote roles.**
- The public repository is the primary, official source repository. Ordinary development branches are public by default once they pass the checks below.
- A private backup remote preserves the complete history, including internal audit and recovery refs. It is a safety net, not a parallel development repository.
- Each checkout's local agent instructions name the approved remotes. Check them with `git remote -v`, and check visibility with the hosting provider before every push.
- Classification:
  - **New ordinary development branches** may get a first-time public upstream after the checks.
  - **New audit, internal or recovery refs** go to the private backup only.
  - **If the classification is uncertain,** push to the private backup only and report it.
- Neither repository may contain credentials, private keys, signing stores, real personal or household records, raw sensitive logs, or undisclosed vulnerability material.

**At every official staged, qualified development APK delivery:**
1. **Receipt.** The APK has a unique version and code, an immutable receipt (`BUILD_INFO.md`, `.build.json`, `.sha256`), and an exact committed source commit on a named branch. Intermediate commits need not be pushed individually.
2. **Review the newly reachable history.** List it with `git rev-list <remote-tip>..<local-tip>`, including deleted files, and check:
   - **Scan:** run an offline secret scanner (e.g. Gitleaks, redacted output) over exactly that range.
   - **Manual review:** check new non-source files, binaries, logs, fixtures, licences and private planning or operational text.
3. **Verify the destinations.** Confirm the remote URL and visibility, and that the push is a fast-forward (`git ls-remote` tip is an ancestor of the local tip).
4. **Push to the private backup**, then, if safe, to the public origin. Push only that branch, with an explicit refspec (`git push <remote> refs/heads/<b>:refs/heads/<b>`). Never use `--force`, `--mirror`, `--all` or `--tags`, and never delete a ref.
5. **Verify.**
   - Each remote tip equals the local tip (`git ls-remote`).
   - The receipt's source commit is an ancestor of each pushed tip (`git merge-base --is-ancestor`, or the hosting compare API).
   - Record the remote, branch, tip and date in the delivery report or build history, beside the immutable receipt (never inside it).
6. **Deliver** the APK through the existing delivery process.

**Exceptions.**
- **Public push inappropriate:** if a public push is inappropriate or uncertain, deliver only after a verified private backup, and report the exception.
- **Neither push safe:** stop, keep the local work protected, and report it. There is no unbacked official delivery.
- **Later documentation commits:** a pushed tip may include docs commits made after the receipt commit, provided the receipt commit remains reachable.
- **Private audit branches** are never published because related development was published.

**Never part of this procedure:**
- merges, rebases or history rewrites;
- tags or releases;
- production signing;
- uploading APKs to the repository host.

Secrets and signing, new remotes or repositories, visibility changes, releases and merges remain owner-controlled.

**Not covered by Git.** Git remotes do not back up ignored or untracked files. Protect those separately with the local unique-file backup procedure:
- local instructions, work state, receipts and archives;
- local dependency artifacts;
- reference material and device backups, which are encrypted and offline only.

**Recovering source.**
1. Clone the private backup (all branches, plus `refs/backup/*` fetched explicitly), or clone the public origin for public branches.
2. Verify the receipt commits with `git cat-file -t`.
3. Restore unique non-Git files from the verified local backup set.

The accepted Stage 4A checkpoint is committed/tagged as `v1.4.8-dev` (`70e373f`). The owner authorized promotion to `1.4.8-beta` / code 15 with the permanent production identity/certificate, local annotated beta tag, push and prerelease publication only after verification. Stage 4B remains deferred. Release-only documentation may be committed separately without rebuilding an unchanged application, provided provenance records the actual APK build commit and verifies every distributable/build input is identical; never relabel an old binary as built at a newer documentation commit.

The accepted preceding private milestone is **1.4.9-dev / code 16**, above the immutable published 1.4.8-beta baseline. It changes editor presentation and device-local DataStore layout/picker preferences only; Room 6/native JSON v4 and permanent production identity/signing remain unchanged. This historical milestone was staged for review under the instructions then in force. See [editor UX notes](EDITOR_LAYOUTS.md).

The owner’s picker-style amendment remains part of 1.4.9-dev/code 16 because no 1.4.9 APK was finalized or distributed beforehand. Repeat verification for the complete amended source before staging the single deliverable; earlier internal candidate checks are not the final amended-build results.

The owner physically accepted 1.4.9-dev/code 16. The cumulative uncommitted checkpoint now advances to **1.4.10-dev/code 17** for focused editor organization corrections: the unchanged customization buttons scroll at the bottom; section editing uses one row with the drag handle on the right. Retain the accepted 1.4.9 APK and reports unchanged. No persistence/backup/signing changes and no Stage 4B work are authorized. This historical milestone was staged for review under the instructions then in force.

## 1.4.10 beta promotion

The owner physically accepted 1.4.10-dev/code 17 and explicitly authorized promotion to **1.4.10-beta/code 17** without a revision/code increment. Phase A audits and commits the cumulative accepted 33-file source checkpoint plus release documentation, verifies a clean tree, and stops for owner-local signing. No keystore/password access or production build is performed by the agent in Phase A. Phase B reuses the owner's signed artifact and requires independent permanent-certificate verification, an in-place signed upgrade from published 1.4.8-beta on a disposable emulator, and focused fresh-install smoke checks before annotated tag `v1.4.10-beta`, push and GitHub prerelease publication. Development results are reused; full-suite repetition requires a specific reason. Preserve previous releases. Stage 4B and 1.5.0 features remain deferred.

## Current policy amendment —2026-11-28

The local-development-commit requirement supersedes earlier historical no-commit instructions in these documents. Do not create tags automatically.1.5.2-dev/code20 was verified against its recorded staged patch and committed as cumulative baseline `25ec24d4c5129d53df7390d1777e59c3a19bf087`; exact earlier1.5.0/1.5.1 source/artifact correspondence has not been independently verified, so no fabricated rollback points were created.1.5.3-dev/code21 stabilizes Feeding visuals, moves intake summaries to Stats and uses one-occurrence Start-based Feeding reminders. Preserve Room8/nativev6, previous artifacts and production identity. Build from the final local commit and record provenance; do not push/tag/publish.


## 1.5.5 stable qualification

The owner physically accepted `1.5.5-dev`/code23 at `62e93798ea940cc6b33928c88fdf44d24c6a181b`, APK SHA-256 `92fa18910b70bb10a75cb10e99ff0ead6a3f9f22ef4376a019477c95650e0cb0`. Stable preparation uses **1.5.5/code24**, above all previously allocated codes. The owner's explicit stable-release instruction authorizes this code increase without a revision change.

`pumpingReleaseChannel=stable` selects no release suffix; `beta` selects `-beta` and remains the fallback for older configurations. Unknown channels fail configuration. Production ID, label, permanent certificate, non-debuggable release build and signing protections do not change. Debug still uses `-dev` and the separate debug ID/key. Artifact verification accepts stable names only for release, never debug. Release staging remains `test-builds/Pumping-1.5.5.apk`.

Do not overwrite the accepted code23 development artifact. During stable qualification use `:app:packageDebug` for the internal code24 debug test APK, retained under ignored `test-builds/1.5.5-qualification/`; `assembleDebug` would correctly reject a different APK at the immutable existing1.5.5-dev path. This is a test binary, not a newly distributed development milestone. Future development advances the revision and versionCode before normal `assembleDebug` staging.

A stable release requires complete suites, permanent signature verification, clean/fresh signed-install checks and supported production upgrade verification. Missing signing credentials are a release blocker, never grounds to substitute debug signing. Local preparation commits are authorized; no release tag, push or publication is authorized here. Room8/nativev6 and all approved application behavior remain frozen. See [release checklist](releases/1.5.5-qualification.md).


## 1.5.5 signed production qualification outcome

Owner-local permanent signing produced **1.5.5/code24**, APK SHA-256 `abedcb6f6400f1feb60ba88d20bbefde8c0033c73c2da4e08921bbb15f0efc0e`, from frozen clean source `cdeff87c2f45877e7ab0c3581b25306ad344e57c`. Certificate matches published1.4.10-beta. Actual signed production upgrade, separate fresh installation, native transfer, synthetic iOS merge and focused reminder/process/reboot verification pass. Later documentation-only commits must retain the actual build commit and prove unchanged distributable inputs; no rebuild solely to attach new documentation. Detailed [qualification](releases/1.5.5-qualification.md) and local reports distinguish the commits. No publication/tag/push is authorized by qualification. Prior historical blocked-status paragraphs describe preparation before signing, superseded by this result.

## 1.5.6 development

Published 1.5.5/code24 remains immutable. The next private milestone is **1.5.6-dev/code25**, independent workflow input units; see [unit preferences](INPUT_UNITS.md). Room8/nativev6, production identity and signing protections remain unchanged. Build verification and upgrade evidence are retained under ignored `dev-builds/1.5.6-dev/`. Record the exact local source commit and APK SHA-256 in BUILD_INFO.md. No push, tag or publication is authorized.

## 1.5.7 development

The Stage B integration checkpoint uses **1.5.7-dev/code26** with Room 9 and native backup v7. Published 1.5.5 and prior development artifacts retain their existing identities and bytes. See [Stage B verification](sync/STAGE_B_VERIFICATION.md).

Synchronization development and its eventual stable release stay in the 1.6 series. The first production-interface milestone is 1.6.13-dev, code 40. The corrective 1.6.14-dev milestone uses the regular store and normal production-intended workflows in the separate development package. Reserve 1.7.x for a subsequent substantial milestone, potentially including Bluetooth. Preserve the 1.5.7-dev artifact and all completed checkpoints. Stage the next version only for a completed, verified milestone.
