# AGENTS.md — Pumping

## Project purpose

Pumping is an independently developed, offline-first Android application for recording breast-milk pumping sessions, tracking stored milk, scheduling reminders, and viewing statistics. The primary user experience should be simple enough to use during a pumping session, including one-handed operation.

This file governs work in the repository. Specific feature requirements and UI references belong in the latest `Pumping_Reference_Spec_*.md` and associated `screenshots/` assets, if present, plus the user's current task. Read only the relevant parts for the work at hand. Later user decisions override older specifications. A screenshot demonstrates the reference application's appearance, not necessarily its exact behavior; do not invent unobserved behavior and present it as confirmed.

## Development stack and compatibility

- Native Android app written in Kotlin with Jetpack Compose and Material 3, customized to Pumping's own visual design.
- Room/SQLite for persistent records; DataStore for settings. Use ViewModels, observable state/Flow, and clear separation between UI, domain calculations, and persistence.
- **`minSdk = 26` (Android 8.0), `targetSdk = 36` (Android 16), `compileSdk = 37` (Android 17)**, subject to installed tooling and user-approved future changes. Do not raise `minSdk` or reduce supported features merely for convenience. Keep stable dependency versions compatible with API 26.
- Support current Android releases without setting `maxSdkVersion`. Handle version-specific permissions and behavior with platform checks.
- Keep the app installable and usable without Google services, an account, a subscription, or network connectivity. Do not add advertising, automatic telemetry or unnecessary permissions. Synchronization engineering analytics are bounded, local, manually exportable and excluded from ordinary public builds under the synchronization plan.
- If the repository already has a functional architecture, respect it; do not introduce unnecessary rewrites or dependencies.

## Product behavior and data integrity

- Main tabs: **Pump, Stash, Stats, Profile**. Use a dark, rounded-card interface with pink Pump/Stats/Profile accents and blue Stash accents. Use original graphics/icons, not assets extracted from the iPhone reference.
- Pump sessions: timed or manually logged, editable start/end/duration, volume, optional left/right volumes, notes, and date-grouped history. Use the configurable Start/End reference, defaulting to Start.
- Timer: survive app backgrounding, activity recreation, and process death without counting paused time or creating duplicate sessions. Persist enough state to recover correctly; calculate time from clocks rather than relying on a continuously running UI timer.
- Stash: numbered bags, quantities, fridge/freezer (and optional deep-freezer) location, expiry estimates, additions, withdrawals by reason (Feeding/Donation/Other/Discard), and an auditable inventory transaction history. Allow partial withdrawals as an explicitly chosen Pumping behavior until reference behavior is verified.
- Pump volume and stash inventory are separate quantities: a pump session contributes to pumping statistics once; only an explicit stash allocation adds inventory. Make related multi-record updates atomic. Do not silently change historical totals.
- Reminders: configurable intervals, one-time adjustments, skip actions, and Android notification permissions. Schedule according to the same selected reference.  Restore/reschedule responsibly after reboot and time changes; handle denied permissions and inexact alarms gracefully.
- Statistics must be calculated from saved records, not from cached display totals. Handle empty history, zero denominators, midnight crossings, time zones, and daylight-saving transitions.
- Units: support oz and mL with a canonical fixed-point stored quantity; switching display units must not modify the underlying quantity. Use correct US fluid-ounce conversion.
- Treat pumping and baby-related records as sensitive personal information: store locally by default; do not log user notes/volumes; do not include real user data in screenshots, fixtures, bug reports, or build artifacts.
- Provide accessible labels, reasonable text contrast, responsive layouts, and comfortably large touch targets. Respect Android system insets and font scaling.

## Working agreement and approvals

- The user operates Codex with **"Approve for me"**. Respect Codex's approval/sandbox prompts. Do **not** bypass, suppress, or auto-approve requested permissions, and do not change the approval configuration.
- Within an explicitly requested coding task, independently inspect relevant files, make scoped edits, build, and run appropriate tests. Do not demand extra approval for routine in-scope edits unless the tooling requires it.
- Request the user's decision before destructive actions, irreversible data/schema changes without a migration, changes to app identity/signing, significant dependency or SDK policy changes, publication/deployment, external network services, or major unrequested scope expansion.
- Never run destructive Git operations (`reset --hard`, `clean -fd`, force push), rewrite unrelated user work, or discard existing changes. Every officially staged development, beta, or production APK must have an exact local Git source commit; local commits are authorized without further approval or physical acceptance. Do not push, tag, publish, or upload builds without separate explicit authorization.
- Do not add secrets, signing keys, personal data, or device backups to the repository.
- Favor small, reviewable changes. When requirements are ambiguous, implement the safest reversible default when practical and document the assumption; ask before choices that risk user data or would be difficult to reverse.

## Build and testing requirements

- Prefer the project's Gradle wrapper (`./gradlew`). Use `./gradlew :app:packageDebug` for internal APKs and `./gradlew :app:assembleDebug` when intentionally staging a new official development APK.
- Run relevant unit tests after changes (typically `./gradlew :app:testDebugUnitTest`); run lint (`./gradlew :app:lintDebug`) and emulator/device UI tests when available and relevant. Do not report tests as passing unless actually run.
- Add or maintain tests for session intervals, volume conversion, daily summaries, inventory transactions, reminder calculations, date/expiry handling, and database migrations.
- When testing is possible, exercise API 26 and a recent Android version, plus intermediate versions for notification behavior. Prefer automated tests, followed by install testing on physical devices.
- Never use actual family pumping records for test fixtures. Provide an optional demo/seed mode or test fixtures clearly isolated from production data.
- Verify that APK updates preserve existing records and that the app can recover from process death and reboots. A schema change requires a migration and migration tests; do not use destructive Room fallback for real users.

## Official APK staging and retention

- Follow [docs/VERSIONING.md](docs/VERSIONING.md) on every track, including independent transports. Before staging, allocate a unique full version identifier and an Android version code appropriate to that installation line, and commit the complete build inputs locally. Verify embedded identity, version and SHA-256. Record the exact build commit, checksum and build metadata in the versioned report.
- Official staging permanently binds the full identifier to those bytes and that source checkpoint, even if the APK is never installed, distributed, audited or published. The next completed build after a source change needs a new identifier. Never rebuild, overwrite, replace or re-sign a staged identifier. An exception requires explicit owner authorization for that particular artifact and circumstance. An archived location still reserves the identifier.
- Use `dev-builds/<versionName>/Pumping-<versionName>.apk` and its `BUILD_INFO.md` for official primary development builds, and `test-builds/` for release artifacts and reports. Independently named tracks retain their established paths and indexes. Reports include version, code, exact source commit, APK SHA-256, package, build/test commands and results, and limitations. Temporary outputs may use uncommitted source if clearly labelled and kept out of official staging. Do not run a task that stages automatically for temporary tests.
- As part of staging each completed official development build, retain the three latest completed builds in Syncthing's `dev-builds/`. Archive older completed builds under `~/archives/pumping-tracker/dev-builds/` after verifying that the archive is outside the configured Syncthing roots. Preserve directory names, APKs, checksums, exact source references, reports, and verification evidence. Verify the full copy before removing its synchronized copy. Never overwrite a different archived copy or permanently delete archived builds without explicit owner approval.
- Maintain the local `dev-builds/BUILD_HISTORY.json` index of active and archived build locations, versions and codes, source commits, APK SHA-256 values, qualification, and owner acceptance. Record unknown historical provenance as unknown. Leave unfinished candidates, active work directories, and artifacts still needed by either track in place. Coordinate retention with the independent transport track, which applies the same policy to its own artifacts without mixing archives or version sequences.
- Ignore generated APKs, AABs, and other generated build artifacts in `.gitignore` (including `dev-builds/` and `test-builds/`), unless the user specifically asks to track them. Do not commit binaries by default.
- A debug APK is for sideload testing only, not a signed production release. Do not create, rotate, or publish production signing keys without explicit approval.
- If SDK/build tools are unavailable, report exactly why the build could not run and do not invent or leave behind a misleading "new" APK. The user should still receive all source changes.
- When handing off a build, provide the exact versioned APK path, install instructions (for example `adb install -r dev-builds/1.4.2-dev/Pumping-1.4.2-dev.apk`), and a concise status of tests actually performed.

## Completion report

At the end of each task, summarize: **(1)** changes made, **(2)** tests/builds run and their outcomes, **(3)** location of the newest verified APK or reason none was generated, and **(4)** remaining limitations or user decisions. Keep reports concise and factual; never claim a feature or build was verified without evidence.

Data Preservation and Update Compatibility Policy

Pumping is expected to store real user records. Preserving existing data across application updates is mandatory, including during beta development.

- All future application updates must preserve existing pumping sessions, stash records, inventory transactions, settings, reminders, and record relationships.
- Database schema changes must include appropriate Room migrations and automated migration tests.
- Never use destructive database migration fallbacks for existing user installations.
- Do not delete, reset, or silently modify real user data to accommodate architectural changes.
- Internal APIs, database schemas, and application architecture may be refactored freely, provided existing user data is migrated correctly.
- Do not preserve obsolete internal implementation details unnecessarily; implement migrations instead.
- Maintain compatibility with supported original iOS ".pumping" backups and Pumping's native backup format.
- Changes to backup formats must preserve the ability to restore previously supported backups or provide an explicit, tested migration path.
- Maintain stable application identity and release signing across distributed versions.
- Increment "versionCode" for every publicly distributed update.
- Test upgrades from previously distributed versions, verifying records, settings, quantities, relationships, and backup functionality.
- Do not uninstall the application, clear its storage, or perform destructive database operations on a device containing real records without explicit user authorization and a verified backup.
- When a data migration cannot be implemented safely, stop and report the blocker rather than silently discarding data.

Data preservation takes priority over convenience, compatibility shortcuts, and architectural simplicity.

## Defect tracking

- [docs/BUG_TRACKER.md](docs/BUG_TRACKER.md) is the single project-wide defect register. Every agent updates it during ordinary work when a defect is reported, confirmed, investigated, assigned, deferred, corrected, tested, independently verified, or reopened. Keep resolved entries and their permanent identifiers. Store requirements and feature requests in their existing plans.
- Before recording or updating a finding, search the tracker and the shared coordination directory for an existing ID or active claim. Preserve identifiers already assigned by an audit or investigation. For parallel worktrees use the tracker’s ID and handoff procedure, maintain the owning track and latest evidence, and coordinate shared or overlapping changes before integration. The primary track reconciles pending updates onto main. Handoffs reference the authoritative entry instead of maintaining a second tracker.
- Keep household data, credentials, private diagnostics, and sensitive unresolved security details out of tracked documents. Put enough sanitized information in the tracker to assign and follow the work and keep restricted evidence local.

For the next beta feature cycle, `docs/NEXT_BETA_PLAN.md` is the authoritative implementation and acceptance plan. Implement only the stage explicitly requested, then stop for owner device feedback.

Local commit policy (owner amendment,2026-11-28): establish trustworthy baselines before new work; never invent historical rollback commits or rewrite history. Preserve generated APKs/reports locally and exclude them, personal records and signing secrets from commits. Physical-device acceptance is not required for local development commits.

Synchronization development: `docs/SYNCHRONIZATION_PLAN.md` is the authoritative architecture, product requirements and logical validation plan. Read `docs/sync/PRODUCTION_SYNC_V1.md` for approved scope, decisions and current acceptance criteria. Use the same ordinary tracking architecture across application variants. Only the development laboratories may select their separate stores. Keep tests isolated from household records until independent security review, remediation and explicit production approval. Preserve reminder synchronization as a future extension; reminder/navigation refactors remain deferred.

Local synchronization continuity: read `dev-builds/sync-stage-b-work/WORK_STATE.md` before resuming Stage B. This ignored task-specific path is used because the workspace .codex directory is read-only.

Primary synchronization continuity: read `dev-builds/sync-stage-cd-work/WORK_STATE.md` and the local coordination handoff under `~/.local/state/pumping-tracker/coordination/`. For any operation on Android devices or the emulator, follow the global policy in `~/.local/state/android-hardware/README.md`: per-device locks through `android-lock`, and mandatory display-off. The legacy `../locks/android-hardware.lock` is now only the migration bridge; do not take it directly in new work. Keep experiment worktrees and package identities separate.
