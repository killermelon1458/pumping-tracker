# Settings design laboratory — candidate standard (GUI track)

Status: **owner-reviewed prototype** (1.6.29-gui / code 56, source `086e709`; review recorded 2026-12-17). The direction is provisionally accepted, as listed under "Owner review" below. That is not approval to merge the lab into main, and production screens are unchanged. Next-prototype scope: [NEXT_PROTOTYPE_BACKLOG.md](NEXT_PROTOTYPE_BACKLOG.md).

## Where it lives

| Part | Source |
|---|---|
| Entry (GUI debug identity only) | `app/src/guiLab/java/app/pumping/ui/DesignLabEntry.kt`; stub `app/src/noGuiLab/...`; gear in `ui/Root.kt` |
| Theme roles, tokens, variants, palettes | `app/src/guiLab/java/app/pumping/ui/lab/LabTheme.kt` |
| Simulated state and routes | `.../lab/LabState.kt` (process memory only) |
| Shared components | `.../lab/LabComponents.kt` |
| Pages | `.../lab/DesignLab.kt` (root, appearance, tracking, reminders, backup, legal, about), `LabSync.kt` (synchronization, Remote disclosure), `LabGallery.kt` (gallery, cohesion preview) |
| Tests | `app/src/test/.../DesignLabBoundaryTest.kt` (all variants), `app/src/guiLabTest/...` (Robolectric), `app/src/guiLabAndroidTest/.../DesignLabDeviceTest.kt` (device tour) |

`app/build.gradle.kts` adds `src/guiLab` to debug only with `-PpumpingGuiDevelopment=true`; every other debug build and every release build compiles `src/noGuiLab`, where `designLabAvailable = false`.

## Layout variants (same model, same components)

| | Groups | Category icons | Headings | Row dividers |
|---|---|---|---|---|
| **A · Continuous** (Samsung / current Pumping) | one rounded surface per group | plain icons | neutral | inset |
| **B · Segmented** (K Archiver-inspired, no copied code or assets) | separate rows, 2–3dp gaps, outer corners only | circular tinted | accent | none |
| **C · Hybrid** (default) | continuous | circular tinted | accent | inset |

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

## Provenance (internal; keep)

- **Layout B (segmented groups):** visually inspired by K Archiver (`/home/obtuse/git/karchiver/upstream` @ 49e69a4, GPL-3.0-only). Implemented independently; no code, resources, icons or brand assets were copied.
- **Layout A (continuous groups):** follows the existing Pumping and Samsung One UI settings convention.
- **Where provenance belongs:** keep it in internal docs and reports, out of user-facing labels.
