# Pumping

Pumping is an independently developed, native Android application for logging breast-milk pumping sessions and tracking stored milk. It uses Kotlin, Jetpack Compose, Room and DataStore.

**[1.5.5 Stable](https://github.com/killermelon1458/pumping-tracker/releases/tag/v1.5.5) is the published release.** The 1.6 series adds optional synchronization between paired devices. The owner accepted 1.6.14-dev and local qualification is underway for [1.6.15](docs/releases/1.6.15-qualification.md). Synchronization remains subject to production security approval.

The 1.5 cycle adds an independent Feeding tab, optional formula profiles, direct breastfeeding with nullable measured quantities, multiselect bottle/nursing sources, auditable Stash withdrawals, feeding statistics and independent single-occurrence feeding reminders. It uses additive Room schema8 and native JSON backupv6. Pumping functionality, statistics and reminders remain available. Both history tabs share [compact daily headers](docs/DAILY_HISTORY_HEADERS.md) with complete, partial, missing and explicit-zero totals.

Private builds use `dev.killermelon1458.pumping.debug` (**Pumping Dev**); production uses `dev.killermelon1458.pumping` (**Pumping**), with independent storage/settings/notifications. Kotlin namespace remains `app.pumping`. See [Feeding semantics and limitations](docs/FEEDING.md), [editor customization](docs/EDITOR_LAYOUTS.md) and [versioning](docs/VERSIONING.md).

## Features

- Standalone feeding history and known-intake summaries; multiselect bottle milk/formula and direct breastfeeding with optional measured nursing quantity, historical formula names and independent feeding reminders. Optional Stash withdrawals remain distinct from consumed amounts.
- Independent, device-local editor layouts with optional sections, drag/accessibility reordering, and global Clock face / Scroll wheels selection.
- Timed and manually logged pumping sessions, editable history, notes, optional left/right volumes, and explicit Yes/No/Not specified breastfeeding context.
- Power-pump classification with optional ordered pumping/rest intervals and separate active/elapsed timing.
- My Pumps profiles with optional details, archive support, and quick session selection.
- Milk stash bags with storage locations, expiry estimates, partial withdrawals, transaction history and confirmed deletion of linked records.
- Statistics calculated from saved sessions and inventory transactions, with combined date/pump/breastfeeding/mode filters, mean/median volumes, aggregate active/known-elapsed rates and comparisons. Stash analytics stays independent.
- Reminders with Snooze and Dismiss, reboot recovery, optional precise alarms and an inexact fallback.
- Pump reminders/history use a saved Start/End reference; Feeding automatic reminders use the latest eligible Feeding Start and do not recur after delivery.
- Independent oz/mL input and display units, with quantity-preserving editor toggles.
- Local JSON backups, compatible iOS `.pumping` import/export, and session CSV export.

## Android support and privacy

- Android **8.0 (API 26)** and newer.
- Currently targets **API 36** and compiles against **API 37**.
- Local tracking requires no account, subscription, Google services or internet connection. Synchronization builds can use local IP and, if you select remote sync, an HTTPS relay for encrypted delivery to your paired device. There are no ads or automatic telemetry. [Synchronization privacy and release checklist](docs/sync/PRODUCTION_SYNC_PRIVACY.md)
- Records are stored locally in Room; preferences and reminder state use DataStore. Android automatic cloud/device-transfer backups are disabled.

Exported backup files contain sensitive records and are not encrypted. Keep backups private. Storage-expiry dates are estimates, not medical or milk-safety advice.

## iOS backup compatibility

In **Profile → Import backup (.pumping or JSON)**, select a backup using Android's system file picker. Import previews records and warnings before confirmation. Merge handles repeated source IDs without duplication; a confirmed replacement requires a safety backup. Select the source time zone for iOS files containing local wall-clock timestamps.

The supported legacy format uses Base64/XOR obfuscation, not encryption. Pumping preserves original IDs, quantities and timestamps within the documented compatibility rules, including retained source precision. Some original fields and event types are retained without being interpreted. Compatible export refuses Android data it cannot safely represent, including explicit breastfeeding context, pump profiles, power-pump metadata/phases, unsupported withdrawals/transfers or multiple newly allocated bags. Stage 4B's optional lossy-export workflow is deferred. Native JSON v6 is the complete-fidelity saved-record backup option in 1.5.5, with older native v1–v5 imports retained. Feeding/formula/withdrawal information also blocks incompatible legacy export.

Acceptance of exported `.pumping` files by the original iOS application remains unverified. See [compatibility details and limitations](LEGACY_COMPATIBILITY.md). Only clearly synthetic records are included in tests; no original personal backups or reference screenshots are needed to build the app.

## Build

Install Android SDK Platform **37.0** and Build Tools **36.1.0**, and use **JDK 21**, the verified build runtime (app source/bytecode compatibility is Java 17). The Gradle wrapper is included; do not install a separate Gradle version. An initial build needs access to the configured dependency repositories unless dependencies are already cached.

Configure the SDK through `ANDROID_HOME` or an untracked `local.properties` file:

```properties
sdk.dir=/absolute/path/to/Android/Sdk
```

From the repository root:

```bash
./gradlew :app:assembleDebug
```

The debug build automatically verifies and stages `dev-builds/<variant-versionName>/Pumping-<variant-versionName>.apk`, checksum and build metadata. Check [versioning](docs/VERSIONING.md) for the current build version and required synchronization dependency pins. Existing different bytes are never overwritten. Python3 and configured SDK tools are required. Windows uses `gradlew.bat`. See [versioning/artifact policy](docs/VERSIONING.md).

## Install or upgrade production

Download an available signed production APK and checksum from the [GitHub releases](https://github.com/killermelon1458/pumping-tracker/releases). The 1.4.10 asset name is `Pumping-1.4.10-beta.apk`; release publication requires signature and signed-upgrade verification. Export a private JSON safety backup, then install over the production app **without uninstalling or clearing data**. Public updates retain the permanent production ID/certificate. 1.4.10 uses Room6; 1.5.5 adds tested6→7→8 migrations while retaining earlier upgrade paths. Native JSONv1–v5 and original iOS imports remain supported. Test reports distinguish disposable-emulator upgrades from actual production-phone testing.

Editor layouts and picker style are device-local and are not included in native JSON or iOS backups. Missing picker preferences default to Clock face. The development app is a separate installation. Native JSON v6 preserves saved records, feedings, formulas, withdrawal audits, profiles, phases, context, inventory and deletion history; supported preference restoration does not activate live reminders. Legacy export limitations are described above.

## Install for development

Use a disposable test device or emulator with USB debugging enabled:

```bash
adb install -r dev-builds/1.6.14-dev/Pumping-1.6.14-dev.apk
```

An update must use the same application ID and signing certificate to preserve the installation. Do not uninstall an installation containing real records without first exporting a backup. Debug APKs are for development; they are not signed beta/production releases. Generated APKs and local `dev-builds/` / `test-builds/` deliveries are intentionally not part of the source repository.

Notifications require permission on Android 13+. Precise reminders need optional special access on Android 12+; otherwise delivery may be delayed. Channel settings, Do Not Disturb and manufacturer battery restrictions apply. See [reminder behavior and device checks](REMINDERS.md).

## Signed production preparation

Release signing is separate from debug builds. Follow [RELEASE_SIGNING.md](RELEASE_SIGNING.md) to configure the permanent external keystore, build the non-debuggable release APK and verify its identity, signature and checksum. Missing credentials intentionally block release packaging while debug builds and unit tests remain available. No signing key is generated by the project.

Beta assets use `Pumping-MAJOR.MINOR.REVISION-beta.apk`; stable assets use `Pumping-MAJOR.MINOR.REVISION.apk`. The owner-selected stable target is `Pumping-1.5.5.apk`, code24. They must be verified signed **release** builds; a debug APK is never a substitute. Existing `v1.4.0-beta.1` assets remain unchanged. Generated artifacts and release notes stay local under ignored `test-builds/` until explicitly published.

## Tests and project layout

```bash
./gradlew :app:testDebugUnitTest :app:lintDebug
```

Run connected tests **only on a dedicated emulator or disposable test device**; Android test tooling may install or uninstall the target application:

```bash
./gradlew :app:connectedDebugAndroidTest
```

The test runner uses synthetic fixtures and isolated storage. Tests cover calculations, persistence, database migrations, inventory transactions, backup compatibility, reminder permissions and actions, and Compose workflows.

- `app/src/main/`: application code, manifest and original Android resources.
- `app/src/test/`: JVM/Robolectric tests and synthetic fixtures.
- `app/src/androidTest/`: device/Compose tests and synthetic fixtures.
- `app/schemas/`: exported Room schemas needed for migration review and testing.
- `gradle/wrapper/`: required Gradle wrapper files.

[Statistics definitions and filters](STATISTICS.md), [deletion and bag numbering](DELETION_BEHAVIOR.md), [backup compatibility](LEGACY_COMPATIBILITY.md), and [reminders](REMINDERS.md) describe the implemented behavior. The iOS format identifiers retained in the compatibility code are wire-format requirements, not the Android application's branding. Code and Android artwork are independently implemented.

## License

Pumping is licensed under the Apache License, Version 2.0.

See [LICENSE](LICENSE) for details.

Feeding uses the established Pump log presentation. Intake summaries are available in Stats → Feeding. Set reminder schedules one chosen notification; automatic Feeding reminders schedule one notification after the latest feeding starts, without repeating until another qualifying event. See [Feeding reminder behavior](docs/FEEDING_REMINDER_BEHAVIOR.md).
