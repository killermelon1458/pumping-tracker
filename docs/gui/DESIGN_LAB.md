# Settings design laboratory — candidate standard (GUI track)

Status: **prototype for owner design review** (1.6.29-gui). Nothing here is an approved standard. Production screens are unchanged.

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

## Not decided (owner review)

See the review questions in the Agent Exchange report `responses/2026-12-17-claude-gui-design-laboratory.md`.
