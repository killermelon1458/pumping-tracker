# Next GUI design prototype — backlog (owner review 2026-12-17)

Source: Agent Exchange `followups/13-expressive-migration-and-design-review.md` §2. **Delivered in 1.6.32-gui (pending owner review; 1.6.31-gui was superseded during qualification):** P1, P2, P3, G1, G2, G3, G4, L1, L2, N1, S1 and C1 (as a lab-wide Current/Native comparison). S3 was carried forward unchanged. S2 is waiting for the real disclosure copy. Details and coverage: `DESIGN_LAB.md` → "Prototype 1.6.31-gui".

**Status (2026-12-17):** P1–P3, G1–G4, L1–L2, N1, S1–S3 and C1 are **authorized** for the interactive prototype by Agent Exchange `followups/14-interactive-tracking-and-component-comparison.md`, within that assignment's scope (lab only; GUI-only header placement in the real shell). Production migration is still not authorized. Implementation status is tracked in `DESIGN_LAB.md` ("Prototype 1.6.31-gui"). Every item stays inside the isolated lab (`src/guiLab`): process-local synthetic data, and no Room, sync, identity, reminders, notifications, backup, authorization or network effects. Where a live operation is unsafe, simulate it faithfully and document the boundary.

**Phase status (followup 15, 2026-12-17):**
- **Phases 1 and 2 authorized:**
  - **Phase 1:** the component foundation, the selector and contrast fixes, the adaptive containers, the form contract and visual regression.
  - **Phase 2:** the shared shell and real Settings with functional Appearance.
- **Implementation:** Phases 1 and 2 are implemented and delivered in 1.6.34-gui/61. Tracked in [GUI_STANDARD.md](GUI_STANDARD.md) (Status lines), [APPLICATION_SHELL.md](APPLICATION_SHELL.md) and the build report.
- **Found in qualification (for owner review):**
  - On tablet portrait at font 1.5, the two-pane Settings list (300 dp) wraps rows heavily. Candidate: make the two-pane threshold account for font scale.
  - A targeted TalkBack pass is still outstanding.
- **Superseded for Settings (followup 16, 2026-12-17):** Phase 3 (synchronization relocation, then refinement) and the Settings part of Phase 4 are now one assignment with internal checkpoints. See [SETTINGS_MIGRATION.md](SETTINGS_MIGRATION.md).
- **Still needs separate authorization:** the real tracking/log screens, Profile removal and tab visibility/order.
- **Lab items:** the items below were delivered in the lab. Their production adoption follows the Phase 4 migration strategy in GUI_STANDARD.md.

## Pump and Feeding previews

| ID | Item |
|---|---|
| P1 | Inventory the real Pump and Feeding tabs from current source; that inventory is the checklist, not the abbreviated cohesion demo. Cover: header, freshness/elapsed summary, action cards, grouped daily count/duration/volume totals, all record content and markers, list and edit interactions, empty states, responsive behavior and the relevant features. |
| P2 | Complete, faithful, interactive previews of Pump and Feeding built on the new component system, without changing the basic information hierarchy. The real tabs stay reachable for side-by-side comparison. |
| P3 | **Header correction:** Last pump / Last feed + sync status pill + Settings gear in one horizontal header (no standalone gear row), with the elapsed summary underneath. Deliberate responsive fallback at narrow width or large font. |

## Working logging inside the lab

| ID | Item |
|---|---|
| G1 | Inventory the real Quick Log, Log Feeding, timer and editing workflows so no feature is dropped. |
| G2 | **Working pump and feeding logging:**<br>• forms with times, amounts, units, choices and notes;<br>• feed type and formula;<br>• stash-related fields;<br>• power-pump routines and phases;<br>• timing and reminder options as actually supported;<br>• validation;<br>• save, edit and remove individual demo entries;<br>• results shown immediately in the demo tabs (entries, day summaries, last-event calculations). |
| G3 | Use the real pure domain calculations and validation behind an isolated in-memory demo model. No static fake success messages. |
| G4 | **Logging-layout customization:**<br>• move/reorder, hide/unhide and reset configurable tiles;<br>• follow the real layout semantics (required fields and actions can't be hidden into an unusable state);<br>• separate pump and feed preferences;<br>• customizations persist for the session only, with no live preference mutation. |

## Appearance

| ID | Item |
|---|---|
| L1 | **Softer light themes:** several genuinely distinct options, for example warm ivory/linen, soft neutral gray, and muted tinted paper.<br>• Balanced surface hierarchy, readable text, restrained accents and WCAG contrast; don't just lower text contrast or dim everything.<br>• Compare them on identical content, independent of palette, layout and density.<br>• Keep System/Light/Dark semantics.<br>• Names and colors are not fixed; the owner chooses after seeing them. |
| L2 | Keep the dark theme as the baseline. |
| N1 | **Layout names:** neutral, creative user-facing names (provisional: Flow / Mosaic / Harmony). Keep the stable internal IDs (`CONTINUOUS`/`SEGMENTED`/`HYBRID`, `A`/`B`/`C`). Remove the reference-source wording from labels and summaries; provenance stays in internal docs. |

## Settings pages

| ID | Item |
|---|---|
| S1 | Remove the general "Delete records" action and its two-step confirmation from the lab's Backup & data page. Keep the Danger Zone pattern for legitimate actions only (see DESIGN_LAB.md). |
| S2 | **Remote disclosure:** keep the preferred action hierarchy. When real copy and requirements arrive, map in all real states: the Local + Remote proposal, upgrade Pause, and Decline and delete relay data with its separate confirmation. No live authorization changes. |
| S3 | **Synchronization page:** check coverage against the real controls and states before any migration proposal, and mark mock-only metrics as such. |

## Component system

| ID | Item |
|---|---|
| C1 | Adopt native Material 3 (Expressive-capable) components where they match approved behavior, following the native-versus-custom mapping recorded in DESIGN_LAB.md ("Material 3 Expressive"). Keep custom components where native ones would change approved behavior. |

## Synchronization (followup 17 CP8)

| ID | Item |
|---|---|
| GUI-SYNC-PROGRESS | **Determinate synchronization progress** (owner request). The runtime currently reports only that a transfer is running (`TrackingSyncStatus.transferring`) plus counts of changes not yet confirmed or held by the relay. It does not report a transfer total or the share done. The Settings page therefore shows an indeterminate bar only. A determinate bar needs engine/protocol work: a per-pass item total and completed count from the engine, exposed through the status store. Never estimate or invent a percentage. Deferred; requires a separate engine assignment. |
| GUI-BENCH-SCROLL | **The GUI scroll benchmark does not measure list scrolling on the S7** (found in followup 17 CP9). `GuiBenchmarkTest` swipes on the last Compose root. On the S7 (API 26) those swipes leave the Pump list offset unchanged in both 1.6.37 and 1.6.38, yet the reported frames fell from about 150 to 16 between CP2 and CP3 (retiring the Profile tab). The cause of that change is not explained. Real `input swipe` gestures with the same seeded data scroll the list in both builds with comparable results: p90 31–73 ms (1.6.38) against 31–61 ms (1.6.37), interleaved, n = 4 each. On the S21 and Tab S6 the metric reports only 8–9 frames for every build. Fix: swipe on the list node (or inject real input) and assert that the offset changes before trusting the figures; then remeasure 1.6.38 against 1.6.37, and on the S7 in particular look at the first scroll after seeding. |

## Outside this backlog (separate assignments)

- Production Settings and Profile migration.
- Live authorization and diagnostics.
- PT-0032.
- Final legal approval.
- Release qualification.
