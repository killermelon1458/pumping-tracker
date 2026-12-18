# Component Gallery and tracking playground (GUI track; formerly the Settings design laboratory)

> **Current state (followup 16 CP3).** The simulated Settings tree (lab root, Appearance, Tracking, Reminders,
> Synchronization, Backup, Legal, About and the Component standard page) is **removed**: the real Settings replaced it.
> What remains, in GUI development builds only, under Settings → Development:
>
> - **Component gallery** (`LabGallery.kt`): one page with every public shared component in `ui/foundation`, its
>   variants and states, the appearance controls (palette swatches, light surface rows, group style miniatures, with
>   local state), isolated side-by-side group style and icon style comparisons, dialogs (two and three actions,
>   destructive confirmation), Danger zone, the Form pattern page and an adaptive readout. It renders in the app's
>   **real** appearance (palette, mode, light surface, group and icon style). The one override is a labelled density
>   choice. `LabThemeTest.galleryRepresentsEverySharedComponent` fails when a new shared component is not shown.
> - **Tracking playground** (`DesignLab.kt` `PlaygroundPage`, `LabTrackingPages.kt`): the real Pump and Feeding screens
>   over synthetic records, demo forms, timer and reminders. It states that those screens still use legacy cards.
> - **Navigation:** each opens at its own root; Back from the root closes it and returns to Settings. The preview gear,
>   sync pill and reminder links show a "Demo only" explanation instead of opening a nested Settings.
> - **Boundary:** `src/guiLab` compiles only into the GUI debug identity. `DesignLabBoundaryTest` (every variant) checks
>   that no lab class is on the classpath elsewhere.
>
> The sections below are the historical record of the laboratory's reviews and decisions; file names in them may no
> longer exist.

Status: **owner-reviewed prototype** (1.6.29-gui / code 56, source `086e709`; review recorded 2026-12-17). The direction is provisionally accepted, as listed under "Owner review" below. That is not approval to merge the lab into main, and production screens are unchanged. Next-prototype scope: [NEXT_PROTOTYPE_BACKLOG.md](NEXT_PROTOTYPE_BACKLOG.md).

## Where it lives

| Part | Source |
|---|---|
| Entry (GUI debug identity only) | `app/src/guiLab/java/app/pumping/ui/DesignLabEntry.kt`; stub `app/src/noGuiLab/...`; gear in `ui/Root.kt` |
| Theme roles, tokens, variants, palettes | `app/src/guiLab/java/app/pumping/ui/lab/LabTheme.kt` |
| Simulated state and routes | `.../lab/LabState.kt` (process memory only) |
| Shared components | `.../lab/LabComponents.kt` |
| Pages | `.../lab/DesignLab.kt` (entry, playground root, demo outcome), `LabGallery.kt` (Component Gallery), `LabFormPattern.kt`, `LabTrackingPages.kt` / `LabLogForms.kt` / `LabTracking.kt` (playground). Shared components live in `app/src/main/java/app/pumping/ui/foundation/` |
| Tests | `app/src/test/.../DesignLabBoundaryTest.kt` (all variants), `app/src/guiLabTest/...` (Robolectric), `app/src/guiLabAndroidTest/.../DesignLabDeviceTest.kt` (device tour) |

`app/build.gradle.kts` adds `src/guiLab` to debug only with `-PpumpingGuiDevelopment=true`; every other debug build and every release build compiles `src/noGuiLab`, where `designLabAvailable = false`.

## Layout variants (same model, same components)

| | Groups | Category icons | Headings | Row dividers |
|---|---|---|---|---|
| **A · Flow** (`CONTINUOUS`) | one rounded surface per group | plain icons | neutral | inset |
| **B · Mosaic** (`SEGMENTED`) | separate rows, 2–3dp gaps, outer corners only | circular tinted | accent | none |
| **C · Harmony** (`HYBRID`, default) | continuous | circular tinted | accent | inset |

Density: comfortable (row min 64dp, outer corner 24dp) or compact (52dp, 20dp). Touch targets stay ≥48dp in both.

## Semantic roles and tokens

- Material color scheme from the palette (pink / blue / teal), light or dark.
- `LabRoles`: group, divider, heading, supporting, iconContainer, accentAlt, success / warning / info / destructive (+ containers). Status roles are **fixed across palettes**, so meaning never depends on brand color.
- `LabTokens`: row minimum, page padding, group gap, outer / inner corner, segment gap.
- Text roles pass WCAG 4.5:1 on their surfaces for every palette and mode (unit-tested).

**Product palette, single source:** Gradle property `pumpingGuiPalette` (`pink` default; `blue`, `teal`) → `BuildConfig.LAB_PRODUCT_PALETTE` → `LabProductTheme.DEFAULT`. In this prototype it sets only the lab's default palette; the production theme is untouched.

## Component rules demonstrated

- **Buttons.** Filled = the one main action. Outlined = an independent alternative. Text = low emphasis or Cancel. Destructive = outlined error color, then a filled error button only inside its confirmation.
- **Rows.** The whole row is the target. Navigation rows have a chevron. Switch rows toggle from anywhere on the row.
- **Prerequisites.** A disabled switch explains why and offers one-tap resolution ("Turn on ›").
- **Links vs actions.** Inline underlined links open documents. Actions are buttons.
- **Dialogs.**
  - The body scrolls and the actions stay visible; on short windows the whole dialog scrolls.
  - A divider shows when the body continues below.
  - Two short actions sit side by side. Three actions, or long labels, stack full width with 8dp gaps.
- **Remote disclosure.** Three actions (Accept and continue / Continue with local only / Cancel). Two independent, initially unchecked acknowledgments. Document links return to the dialog with choices kept.
- **Destructive flows.** Separate confirmation naming the consequence. Backup deletion is two steps.
- **Large text.** At font scale ≥1.3, badges and header actions move to their own line instead of breaking words.

## Material 3 Expressive

The GUI branch uses Compose 1.12.1 with stable material3 1.5.0 (from 1.6.30-gui). The dependency record, licence/F-Droid audit and the **native-versus-custom component mapping** are in [EXPRESSIVE_MIGRATION.md](EXPRESSIVE_MIGRATION.md). The lab page *Material 3 Expressive* compares native components with the lab components; the lab's own components and A/B/C variants are unchanged.

## Owner review of 1.6.29-gui (2026-12-17)

Source: Agent Exchange `followups/13-expressive-migration-and-design-review.md`. The owner reviewed the installed 1.6.29-gui (code 56).

### Accepted direction (provisional; not approval to merge into main)

- **Overall:** the Settings laboratory is liked. Keep a unified, reusable GUI standard: one component system, semantic theme roles, a build-time product palette, and later optional runtime appearance choices. Reuse the approved components across tracking, logging and Settings.
- **Layouts:** keep all three layouts as selectable options. They share one component system, and palette, density and mode stay independent choices.
- **Dark mode:** liked; it is the baseline.
- **Synchronization page:** liked almost wholesale and the leading candidate for the later Settings migration. Before migrating, verify complete real control and state coverage, labels, data, progress, authorization and destructive-action semantics. The mock metrics are not engine capabilities. The approved actionable-prerequisite and minimal explicit health-probe requirements (PT-0034, `docs/sync/`) still apply. The diagnostic exception is not yet implemented in production.
- **Remote disclosure:** the lab's action hierarchy, compact button spacing and document navigation are the preferred candidate over the current live dialog. Everything the real flow requires stays:
  - separate affirmative choices where required;
  - the Local + Remote recommended proposal;
  - local-only and Cancel;
  - upgrade Pause with retained-data disclosure;
  - a separate deletion confirmation (`docs/sync/REMOTE_AUTHORIZATION_AND_LEGAL_ACCESS.md`).

  The lab's placeholder copy and its two acknowledgments do not replace legal, contract, collection or sharing requirements. This is not final legal approval and changes no live authorization.
- **Danger Zone pattern:** keep it for legitimate consequential actions.
- **Migration path:** Profile → Settings migration is incremental and happens after review. Profile stays while unmigrated functionality exists.

### Corrections and decisions recorded

- **User-facing layout names:** use neutral, creative product names, not Samsung, K Archiver, Hybrid or other reference-source labels.
  - Provisional examples: **Flow** (continuous), **Mosaic** (segmented), **Harmony** (hybrid). These are not mandated.
  - Stable internal IDs stay as they are (`LabLayout.CONTINUOUS` / `SEGMENTED` / `HYBRID`, short IDs `A` / `B` / `C`), so a future saved selection maps by ID, never by display name.
  - Inspiration provenance stays in internal documents only (see "Provenance" below).
  - The rename is next-prototype scope; 1.6.29-gui/1.6.30-gui still show the old labels.
- **Tracking shell header (defect in 1.6.29-gui):** the gear sits alone on a mostly empty row above Last pump and the sync pill.
  - Required: Last pump / Last feed, the sync status pill and the Settings gear form **one horizontal header** on Pump and Feeding in normal phone layouts, with no standalone gear row.
  - Keep reading order, ≥48dp targets and font scaling. At constrained width or large font, use a deliberate responsive fallback; no clipping or overlap.
  - Keep the elapsed-time summary underneath.
  - Correct it in the next design prototype, not in the dependency-only migration.
- **No general "Delete records" / "Delete all tracking records" action:** remove it from the lab's Backup & data page in the next prototype, and never introduce it in the production Settings migration. The following remain distinct and must not be removed or weakened:
  - individual record editing and deletion;
  - backup import/restore semantics, including the existing "Replace all records" import (safety backup first);
  - required privacy and relay deletion rights, including the exact **Delete relay data** action.

  Android app-data clearing serves as a local reset; it is not a promise of remote deletion.
  - Audit 2026-12-17: production has no standalone bulk-delete control. The only bulk removal is backup import replacement (`ui/BackupControls.kt`, `data/Backup.kt` `clearAllRecordsForReplacement`), which saves a safety backup first.

### Outstanding owner decisions (do not decide without review)

- Default layout; whether compact density is user-exposed; whether palette is user-selectable at runtime.
- Final user-facing layout names.
- A softer light theme: chosen from several distinct options shown on identical content (backlog L1).
- Whether Pump/Feeding move to the new component system: decided after complete faithful previews (backlog P1–P3); the cohesion preview is too incomplete to approve.
- Production Settings entry placement, and how long Profile coexists.

### Still mocked only (no real capability implied)

- **Synchronization:** sync status, counts, progress, diagnostics, relay test, conflict preview, unpair and identity reset.
- **Remote disclosure:** copy and acknowledgments; legal documents (placeholder text); Remote authorization state.
- **Other Settings pages:** backup actions, reminders and tracking preferences.
- **Data:** none of it persists across process death.

## Owner review of 1.6.30-gui (2026-12-17)

Source: Agent Exchange `followups/14-interactive-tracking-and-component-comparison.md` §2.

- **Native Expressive samples:** generally preferred the native buttons, connected selections and progress examples.
- **Grouped rows:** preferred the existing lab grouped-row appearance over the native `SegmentedListItem` example. Keep all three group styles.
- **Theme switch:** the sample page's Expressive theme switch had no obvious visible effect and did not persist across navigation. (It changed only a scoped theme wrapper — mostly motion — not component implementations; the dependency is in use either way.)
- **Approved next step:** a lab-wide **Current / Native Expressive** component comparison with one shared selection — not a blanket replacement and not a final choice.
- **Still in force:** the three grouping styles, the dark-theme baseline, the synchronization demo, the compact dialog actions, and the rejection of a general Delete records action.

## Owner review of 1.6.32-gui (2026-12-17)

Source: Agent Exchange `followups/15-gui-foundation-and-application-shell.md` §2. The owner installed and reviewed 1.6.32-gui/59.

**Decisions**
- **Native Expressive:** provisionally approved wherever practical. The owner liked the visible native differences and has no objection to native implementation for most components.
- **Keep custom:**
  - the grouped rows (Flow, Mosaic, Harmony);
  - the dialog hierarchy;
  - the synchronization demo design.
- **Liked:** the Pump and Feeding previews, including the test logging workflows.
- **Not yet decided:**
  - no new default layout, light treatment or density was chosen;
  - which appearance options will finally ship is still open.
- **Keep for now:**
  - all three group styles and all four light surfaces (Standard, Linen, Mist, Paper);
  - the dark baseline and the pink build-time default.
- **Comparison switch:** the Current/Native switch is temporary tooling. Do not make it a user preference, and do not duplicate every component.
- **Mock vs real:** real and mock functionality must stay clearly distinct.

**Defects reported**
- **Light surface selector:** it is broken at phone width in both component styles, and the owner judged this unacceptable.
  - "Standard" wraps in the middle of the word.
  - In Current, the selected or unselected segment can grow taller, distorting the group's shape and alignment.
  - Native is less visibly broken but still wraps mid-word.
  - This is a systemic component defect, not a string problem. Claude had seen it at 360 dp / font 1.3.
- **Dark Pink accent text on group cards:** it measures 4.48:1, below the 4.5:1 minimum for normal text. It must be fixed with headroom, and palette roles must stay separate.

**Owner-approved permanent goals:** see [GUI_STANDARD.md](GUI_STANDARD.md):
1. a shared shell and component library;
2. adaptive layouts based on window space;
3. standardized forms with interruption-safe drafts;
4. automated visual regression.

## Phase 1 foundation (followup 15)

**Promoted to shared code:**
- The lab's theme, tokens and component wrappers moved to the shared production-intended package `app.pumping.ui.foundation` (main source set).
- The lab now renders the **actual** shared wrappers.
- The Current/Native Expressive comparison mode is removed. The "Component comparison" page became a read-only **Component standard** page.

**Selector defect:**
- It was reproduced in both 1.6.32 renderers before the change (evidence: `dev-builds/gui-work/foundation-evidence/selector-reproduction-fd81a56.txt`, local):
  - **Current:** "Stand|ard" and "Standar|d" breaks; the selected segment was 70 dp tall against 48 dp neighbors, and misaligned.
  - **Native:** "Sta|ndard" plus a selection-dependent "Line|n" break, caused by the check icon taking width from the label; segments 54 dp against 48 dp.
- The root cause is that neither renderer measured its labels: both squeezed the text into equal weights.
- Fixed in the measured `ChoiceGroup` (GUI_STANDARD.md §3).

**Dark Pink accent text** on group cards: 4.48:1, corrected with the role `accentText` (F07AB4, 5.34:1). The primary fill is unchanged.

**New lab pages:**
- **Form pattern**: the shared form contract.
- **Component standard**: includes four-option, long translated and six-option choice samples.

## Prototype 1.6.32-gui: interactive tracking and component comparison

Source: Agent Exchange `followups/14-interactive-tracking-and-component-comparison.md`. Design tooling only; production GUI migration has not started.

**Builds:**
- **1.6.32-gui/59** (source 8406c95) is the delivered candidate.
- 1.6.31-gui/58 (99bc561) was superseded during device qualification: in landscape at large font, the preview's three-line top bar left no room for the action cards.
- 1.6.32 replaces that bar with a single line on short windows (below 420dp of height per font scale) and is otherwise identical.

**Qualified** on the S21 (API 34) and S7 (API 26) with synthetic data:
- portrait and landscape, font 1.0 and 1.3;
- S21 tablet-width density simulation;
- launcher smoke.

Details: `dev-builds/1.6.32-gui/BUILD_INFO.md` (local).

**Known cosmetic issue:** at font 1.3 on 360dp-wide phones, "Standard" breaks mid-word in the four-option Light surface selector.

### Where to find it

Gear (on the Pump or Feeding header row) → Settings:
- **Compare styles:** Component style, Layout, then palette/theme/light surface/density, and Reset demo.
- **Design lab group:**
  - Component gallery;
  - **Pump preview** and **Feeding preview**;
  - **Component comparison** (replaces the "Material 3 Expressive" page);
  - each preview opens the demo forms, timer and reminder pages.
- **Appearance:** Light surface and Component style groups.

### Component style (Current / Native Expressive)

- **One shared value:** `LabState.components`. A compact selector sits at the top of every preview and timer/reminder page and in every form footer, and Settings and Appearance show it too. On short windows (landscape phone, large font) the preview collapses its bar to one line with a small style toggle.
- **Lifetime:** the app process. It survives navigation, dialogs, document return, other style changes, rotation, and closing and reopening the lab. Process death returns it to Current. Nothing is written to storage, real or isolated.
- **State is preserved across switches:** demo records, drafts, consent choices, tile order, layout, palette and density. Tested in `DesignLabTest` and `DesignLabTrackingTest`.
- **Mapping:** what is native, customized-native, shared or custom is listed in `EXPRESSIVE_MIGRATION.md`.

### Light surfaces

Light surfaces are independent of palette, layout, density and component style. Dark mode is unchanged.

| Surface | Page | Card / group | Card variant | Divider | Text | Supporting text |
|---|---|---|---|---|---|---|
| Standard | palette light background | `#FFFFFF` | palette variant | `#E3D7DD` | `#1F1A1D` | `#4F4449` |
| Linen (warm ivory) | `#F3EEE5` | `#FBF8F2` | `#E9E2D5` | `#DCD3C3` | `#2B2620` | `#5A5145` |
| Mist (soft neutral gray) | `#E9EBEE` | `#F6F7F8` | `#DFE2E6` | `#D2D6DB` | `#1E2124` | `#4A4F55` |
| Paper (muted, accent-tinted) | warm paper + 22% accent container | paper + 10% | paper + 25% | paper + 20% | `#29242A` | `#544B52` |

Minimum measured WCAG contrast across the Pink, Blue and Teal palettes (`LabThemeTest`; full table in `dev-builds/gui-work/contrast-1.6.31.txt`, local):

| Surface | Text on card | Supporting on card | Supporting on page | Text on card variant | Accent on card | Accent on page | Destructive on card |
|---|---|---|---|---|---|---|---|
| Standard | 17.16 | 9.31 | 8.86 | 7.53 | 6.44 | 6.13 | 6.46 |
| Linen | 14.14 | 7.34 | 6.74 | 6.04 | 6.07 | 5.57 | 6.09 |
| Mist | 15.08 | 7.71 | 6.92 | 6.36 | 6.00 | 5.39 | 6.02 |
| Paper | 13.82 | 7.61 | 6.90 | 6.38 | 5.86 | 5.30 | 5.87 |
| Dark (unchanged) | 10.48 | 7.58 | 9.57 | 7.58 | **4.48** | 5.66 | 8.11 |

**Finding (pre-existing, not changed):** dark Pink accent text on a dark card measures 4.48:1, just under 4.5:1. It passes for large text (3:1). Dark was kept as is by direction; owner decision below.

### Header (real GUI shell)

- **Pump and Feeding:** the gear sits at the end of the **Last pump / Last feed** row, with the sync pill between them. The elapsed summary stays underneath, and there is no separate gear row.
- **Narrow or large-font fallback:** the label and gear stay together, and the sync controls move to a centered line below. The threshold is 320dp of width per font scale (280dp without a gear).
- **Other tabs:** Stash, Stats and Profile keep the gear in its own row, as before.
- **Non-GUI builds:** unchanged. `designLabAvailable` is false, the trailing slot is null, and rendering is identical (`CompactTrackingHeaderTest` compiles unchanged).
- **Scrolling:** the gear now scrolls with the Pump/Feeding list header, as the Last pump text always has.

### Tracking previews and demo logging: coverage against source

The previews render the app's **real** `PumpScreen` and `FeedingScreen`. Row content, markers, day summaries, last-event text, action cards and the empty state are therefore the production code, fed by the lab's synthetic records (`LabTracking`). The forms are lab ports of `SessionEditor` / `FeedingEditor`. They use the real record classes, pure domain helpers and validators (`validateSession`, `validateSessionPhases`, `validateFeeding`, `QuickLogTiming`, `FeedingTiming`, `BottleAmounts`, `FeedingSelection`, `phaseTotals`, `Volume`), the real `SessionTimestamp` time/date controls and the real `EditorSections` layout editor.

| Source feature | Status in the lab |
|---|---|
| Pump/Feeding header, elapsed summary, sync pill, gear | real screen; demo sync pill opens the lab Sync page; gear opens lab Settings (Back returns) |
| Action cards (Set Reminder, Timer Start/Resume, Quick Log, Log feed) | real cards; open the lab timer, reminder and form pages |
| Day summaries, rows, markers (breastfed, power, stashed), interval text, notes, conflict marker | real screen. The conflict marker appears on one record while demo sync has conflicts, and opens the lab Sync page |
| Empty state | real screen; lab toggle shows it without deleting records |
| Quick Log / Edit Pump: duration, Start/End with real pickers, power pump, intervals (preset, add, reorder, remove), breastfed, pump selector, no milk / volume / per-breast, Stash It with bags and expiry, Next Pump reminder (+15/30/60), notes, unit switch, validation, discard, future-time, delete | implemented (demo) |
| Timer: start, pause, resume, target, bottle fill, reset (confirm), Done → editor | implemented in the foreground; no service, notification or persistence |
| Log/Edit Feeding: time and end, consumed source chips, mixed amounts reconciliation, measured breastfeeding, formula selector and recorded label, stash withdrawals, automatic reminder, notes, unit switch, validation, discard, future, delete, remove-formula confirm | implemented (demo) |
| Layout editor: reorder (drag or Up/Down), hide/unhide, Reset to default, Cancel/Done, hidden summary, time-picker style | real `EditorSections` over an in-memory layout per form (Pump and Feeding independent) |
| Pump/Feeding reminder pages (Skip This Time, Skip Tonight, automatic feeding reminder) | configured only. No alarm, job, notification or permission request |
| **Simulated:** Manage Pumps, Manage formulas | outcome message. The demo has two synthetic pumps and two formulas |
| **Omitted:** Unlink / Reverse withdrawal on existing links | noted in the form; withdrawals made in the demo stay recorded after feeding deletion, as in the app |
| **Omitted:** exact-alarm notices, notification permission prompts, timer recovery after process death, sync resolution in forms | outside a lab with no real capabilities |

**Isolation:** no database, repository, real preferences, sync journal, relay, network, pairing, authorization, backups, alarms, jobs or notifications. `LabThemeTest.labSourcesStayIsolatedFromRealFunctionality` enforces this. It allows only pure record classes from `app.pumping.data` and bans the VM-bound editors and store-bound layout persistence.

**Record lifetime:** process. Reset demo restores the seed and clears drafts, timer and reminders; style choices and form layouts are kept.

### Backup & data

The general **Delete all records** action and its dialogs are gone. The Danger Zone now holds only **Restore and replace all records** (Replace-all import semantics, safety backup first), with two-step confirmation (demo). Relay-data deletion rights remain in Synchronization.

### Unresolved owner choices

1. Component style per role: which native substitutions to keep (buttons, connected choice, toggle-button multi-select, filled fields, wavy progress, expressive motion).
2. Light surface: Standard, Linen, Mist or Paper (names provisional), and whether more than one ships.
3. Layout names: Flow / Mosaic / Harmony, or others.
4. Dark Pink accent text on dark cards at 4.48:1: accept, or lighten the dark accent slightly.
5. Header fallback threshold, and whether Stash/Stats/Profile should also take the gear into their own headers.
6. Light surface selector at large font on narrow phones: shorter names, two rows, or a list.

### Owner evaluation sequence (1.6.32-gui)

1. On the **Pump** tab, check the gear sits on the "Last pump" row (repeat on Feeding). Repeat at the largest font size and in landscape.
2. Open the gear → Settings, then switch **Component style** Current ↔ Native several times. Visit Synchronization, the Component gallery and Component comparison; the choice should hold everywhere.
3. **Pump preview:** Quick Log a session with volume, Stash It and a reminder, then Save. Check the new row, the day total and "Last pump".
4. Open that row, change the time and volume, and Save; the order and totals should update. Open it again, edit, press Cancel → Discard; nothing should change.
5. Open it once more → **Delete session** → Cancel, then Delete.
6. In a form footer, use **Edit layout**: hide Notes, move Milk output up, Done, then Reset to default. Check that Feeding keeps its own layout.
7. Switch component style inside a half-filled form; the entries should stay.
8. Run the **Timer**: Start, Pause, Done → the form opens prefilled.
9. **Feeding preview:** Log feed → Save with nothing (validation shows). Then try Breast milk 3.5, a Mixed feeding, and a breastfeeding-only entry. Edit one, then delete it.
10. **Appearance → Light surface:** compare Standard, Linen, Mist and Paper with each palette in both component styles, then check a preview in light mode.
11. **Backup & data:** confirm there is no Delete all records, and walk through Restore and replace.
12. **Reset demo:** records return; your styles and layouts stay.

## Provenance (internal; keep)

- **Names (1.6.31-gui):** user-facing labels are the provisional neutral names Flow / Mosaic / Harmony. Stable IDs are unchanged: `CONTINUOUS` = A = Flow, `SEGMENTED` = B = Mosaic, `HYBRID` = C = Harmony. Test keys still use A/B/C.

- **Layout B (segmented groups):** visually inspired by K Archiver (`/home/obtuse/git/karchiver/upstream` @ 49e69a4, GPL-3.0-only). Implemented independently; no code, resources, icons or brand assets were copied.
- **Layout A (continuous groups):** follows the existing Pumping and Samsung One UI settings convention.
- **Where provenance belongs:** keep it in internal docs and reports, out of user-facing labels.
