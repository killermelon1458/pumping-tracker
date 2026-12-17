# Material 3 Expressive dependency migration (GUI track)

**Status:** qualified on the GUI branch only (`dev/gui`). Not merged into main and not part of any release.
**Assignment:** Agent Exchange `followups/13-expressive-migration-and-design-review.md`.
**Comparison baseline:** 1.6.29-gui / code 56.

## Toolchain and dependencies

| | Before (1.6.29-gui) | After (1.6.30-gui) |
|---|---|---|
| Compose BOM | 2025.08.01 | **2026.09.00** |
| Compose ui / foundation / runtime / animation | 1.9.0 | **1.12.1** |
| material3 | 1.3.2 (BOM) | **1.5.0** (explicit; stable) |
| material-icons-extended | 1.7.8 | 1.7.8 |
| lifecycle (transitive) | 2.9.2 | 2.10.0 |
| savedstate / core (transitive) | 1.3.1 / 1.15.0 | 1.4.0 / 1.16.0 |
| kotlin-stdlib (transitive) | 2.2.10 | 2.2.20 |
| Kotlin compiler + Compose plugin, KSP | 2.2.10, 2.2.10-2.0.2 | unchanged |
| AGP / Gradle / JDK | 9.1.1 / 9.3.1 / 21 (target 17) | unchanged |
| minSdk / targetSdk / compileSdk | 26 / 36 / 37 | unchanged |

**New artifacts** (all AndroidX):
- `material3-ripple` 1.5.0
- `runtime-retain` 1.12.1
- `graphics-shapes` 1.0.1
- `androidx.window:window` / `window-core` 1.5.0

Nothing was removed.

### Why this set

The set is selected from the artifacts' own metadata in `META-INF/com/android/build/gradle/aar-metadata.properties`, from the Gradle module files, and from Google Maven BOM POMs.

- **material3 1.5.0 (stable 2026-11-18):** requires compileSdk 37 (minor 0) and AGP ≥ 9.1.0, and declares `foundation`/`ui`/`runtime` ≥ 1.12.0, `lifecycle-runtime` ≥ 2.10.0 and `kotlin-stdlib` ≥ 2.2.20. Its library minSdk is 24.
- **Compose 1.12.1 (BOM 2026.09.00, the newest BOM on Compose 1.12):** requires compileSdk 37.0 and AGP 9.1. Its library minSdk is 23.
- **Compose 1.13.x (BOM 2026.11.01 / 2026.12.00, the first BOMs that map material3 1.5.0):** requires **compileSdk 37.1** (`minCompileMinorSdk=1`). Only platform 37.0 is installed in the shared SDK, and installing a new platform would change the primary track's tooling, so this set is not used. Adopt it later with the primary track when compileSdk 37.1 is approved.
- K Archiver's versions (BOM 2026.12.00, Kotlin 2.4.21) were deliberately not copied; this set needs no compiler or toolchain change.

### Stable versus experimental (material3 1.5.0)

These were checked by compiling a probe without opt-in:

- **Stable, no opt-in:**
  - `MaterialExpressiveTheme`, `MotionScheme.expressive()` and `MaterialTheme.motionScheme`, `expressiveLightColorScheme()`;
  - `ButtonGroup` and the `ButtonGroupDefaults.connected*ButtonShapes`, `ToggleButton`;
  - `ButtonDefaults.shapes()` (shape morph);
  - `SegmentedListItem` and `ListItemDefaults.segmentedShapes`;
  - `LinearWavyProgressIndicator`;
  - `SplitButtonLayout`.
- **Still experimental (not used):** `LoadingIndicator`. Release notes also list `MaterialShapes`/`toShape`, `AppBarWithSearch`, `carouselParallaxScrollEffect` and the standalone static sheet.

The project uses no blanket opt-in.

## Android 8 (API 26)

- **minSdk:** every new or changed library declares minSdk 23 or 24. The app's minSdk stays 26.
- **Manifest:** no new permissions. `androidx.window` adds optional `<uses-library required="false">` entries for the window extensions and sidecar, which are not required on API 26.
- **Palettes:** static product palettes only. No dynamic color is used, so API 26 renders the same palettes.
- **Device evidence:** see the exchange report (physical Galaxy S7, API 26).

## Licenses and F-Droid

- **Licenses:**
  - The 68 new or changed resolved artifacts (GUI debug and primary release runtime classpaths): 67 AndroidX artifacts declare "The Apache Software License, Version 2.0", with source at `cs.android.com/androidx/platform/frameworks/support`.
  - Kotlin stdlib is Apache-2.0 (github.com/JetBrains/kotlin).
- **Contents:** none of the new artifacts contains native libraries, Play Services, Firebase, Crashlytics or analytics references, or declares permissions.
- **Repositories:** all come from Google Maven or Maven Central, which F-Droid's Inclusion Policy lists as trusted repositories, provided the artifacts are freely licensed.
- **No new barriers:** the migration adds no F-Droid inclusion or build-from-source barrier. Acceptance is not promised.
- **Pre-existing items, unchanged by this migration:**
  - `us.voidpoint.arqs:arqs-kotlin:0.1.1` and `arqs-e2ee-android:0.2.0-dev.2` resolve from local, unpublished Maven directories. An F-Droid build needs source-build provenance for them (srclibs or publication); they are not reproducible from public repositories today.
  - `zxing-android-embedded` 4.3.0 and Tink come from Maven Central (Apache-2.0).
  - `dependenciesInfo` is not disabled in `app/build.gradle.kts`. AGP embeds a Google-encrypted dependency-info block in release APKs by default, which F-Droid asks projects to disable. GUI debug APKs carry no such block (verified: signing-block IDs `0x7109871a` and `0x42726577` only). The release build was not checked.

## Native versus custom component mapping

Updated for 1.6.31-gui and delivered in 1.6.32-gui. **Superseded by followup 15 (Phase 1):** the Current/Native comparison mode is removed. Each role now has one native-where-practical implementation in `app.pumping.ui.foundation`; see [GUI_STANDARD.md](GUI_STANDARD.md) §2. The table below is kept as history. The lab now has one **Component style: Current / Native Expressive** selection (Settings → Compare styles, Appearance, the Component comparison page, every preview and every demo form). Both modes use material3 1.5.0; **Current** keeps the 1.6.30-gui lab components.

| Role | Current | Native Expressive | Class |
|---|---|---|---|
| Filled / outlined / text buttons (`LabPrimaryButton`, `LabSecondaryButton`, `LabTextButton`, `LabDestructiveButton`) | Material buttons, fixed pill shape | Same buttons with `ButtonDefaults.shapes()` (press shape morph) | customized-native, shared wrapper |
| Icon buttons (`LabIconButton`) | `IconButton` | `IconButton` with `IconButtonDefaults.shapes()` | customized-native |
| Connected single choice (`SegmentedChoice`) | `SingleChoiceSegmentedButtonRow` | connected `ToggleButton`s (`ButtonGroupDefaults.connected*ButtonShapes`), check on short selected labels, labels wrap to two lines, radio semantics | native |
| Several selections (`LabChoiceChips`) | `FilterChip`s | separate `ToggleButton`s | native |
| Text fields (`LabTextField`) | `OutlinedTextField`, 16dp corners | `TextField` (filled), default shape | native |
| Progress (`LabProgress`) | `LinearProgressIndicator` | `LinearWavyProgressIndicator` | native |
| Theme | `MaterialTheme`, standard motion | `MaterialTheme` with `MotionScheme.expressive()` (same colors, type, shapes) | native |
| Switches, radio rows, checkboxes | Material controls | **identical** | shared |
| Grouped rows (`LabGroup`, `NavRow`, `SwitchRow`, …) | lab groups (Flow / Mosaic / Harmony) | **identical** (owner prefers the lab groups) | custom |
| Dialogs (`LabDialog`), `AckRow`, status chips and banners | lab wrappers | **identical**; buttons inside follow the selection | custom, shared |
| Tracking history (Pump / Feeding previews) | the app's real `PumpScreen` / `FeedingScreen` | **identical** (they contain no style-dependent component) | shared (production composables) |
| Date/time controls in forms (`SessionTimestamp`, picker) | the app's real composables | **identical** | shared (production composables) |

**Why one `MaterialTheme` call:** swapping to `MaterialExpressiveTheme` changes the composition structure, which discarded local state such as a selected option or a half-entered field. The motion scheme is now switched inside the one theme call, so changing style never rebuilds the tree. `MaterialExpressiveTheme` with the same arguments differs only by the motion scheme; nothing visible is lost.

**Native `SegmentedListItem` for grouped rows:** shown on the comparison page twice (default, and configured with lab colors, icons and gaps) beside the lab group. Not adopted in Native mode. It fixes its own corner radii, minimum height and padding, supports only the segmented arrangement, and has no continuous variant with inset dividers (Flow, Harmony). Matching the preferred look would mean overriding most of it.

**Removed:** the old per-page "Expressive theme" switch. It had no visible effect on components and did not persist, and has been replaced by the lab-wide selection.

## Qualification of 1.6.30-gui (code 57, source 6c5b297)

Exact staged APK SHA-256 `54488d991adccc8739a18c40264bcbccdb891ee29673f8dcfb6656ed8e1a15d1`, compared with 1.6.29-gui (code 56, `9dd06d75…7512`). Debug builds, same synthetic dataset (60 pump + 60 feeding records, in-memory store) and `GuiBenchmarkTest` workload, 3 runs per build and device; relative comparison only.

| Device | Result |
|---|---|
| Galaxy S7, API 26 | Upgrade from 56, lab tours (portrait at font 1.3 and landscape), launcher smoke pass. Start times interleaved 56/57 (n=12 each): cold 4076 → 4748 ms median uncompiled; one AOT-compiled pair reversed it (4385 → 3740 ms), so within device drift. Frame p90 unchanged (13–15 ms scroll); lab CPU +19 %; PSS +5 MB. |
| Galaxy S21, API 34 | Upgrade from 56 preserved a synthetic session; edit, delete and empty state pass; tours at font 1.0, 1.3 and landscape pass. Cold 990 → 1075 ms (+8.5 %), warm 79 → 85 ms; PSS +12 MB. |
| Galaxy Tab S6, API 32 | Owner-authorized; upgraded in place (owner GUI state preserved, never cleared). Tours portrait and landscape at font 1.5 pass; lab frame timing equivalent; PSS +10 MB. |

APK +2.63 MB (+11.7 %). Merged manifest unchanged except optional `androidx.window` `uses-library required=false` entries. No crash, clipping or navigation regression found. Remaining: TalkBack walkthrough, release (R8) performance, narrow widths.

## Owner review of the native samples (1.6.30-gui)

Preferred native: buttons, connected selections, progress. Preferred the lab's own grouped rows over native `SegmentedListItem`. The per-page theme switch was not obviously visible and did not persist; it is replaced in 1.6.31-gui by a lab-wide **Component style: Current / Native Expressive** selection (see `DESIGN_LAB.md`). The mapping below is updated when that prototype is delivered.
