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
| GUI-TAB-SWIPE | **Swipe between the main tabs** (owner request, 2026-12-24, followup 23). Swipe left for the next tab and right for the previous one, in the order of the navigation. Tapping the navigation stays. It must not take gestures from vertical scrolling, horizontally scrolling content (charts, chips, date strips), gestures on records, sliders, or the system back gesture at the screen edges. Future enhancement; not started. |
| GUI-BENCH-SCROLL | **The GUI scroll benchmark does not measure list scrolling on the S7** (found in followup 17 CP9). `GuiBenchmarkTest` swipes on the last Compose root. On the S7 (API 26) those swipes leave the Pump list offset unchanged in both 1.6.37 and 1.6.38, yet the reported frames fell from about 150 to 16 between CP2 and CP3 (retiring the Profile tab). The cause of that change is not explained. Real `input swipe` gestures with the same seeded data scroll the list in both builds with comparable results: p90 31–73 ms (1.6.38) against 31–61 ms (1.6.37), interleaved, n = 4 each. On the S21 and Tab S6 the metric reports only 8–9 frames for every build. Fix: swipe on the list node (or inject real input) and assert that the offset changes before trusting the figures; then remeasure 1.6.38 against 1.6.37, and on the S7 in particular look at the first scroll after seeding. |

## Owner review of 1.6.38-gui (2026-12-19; Agent Exchange attachment d5fdf10)

**Recorded decisions:**
- The owner reviewed 1.6.38-gui/65 on phone and tablet landscape and **provisionally accepts** the production Settings migration, including adaptive landscape behaviour and the retirement of OG Profile. Share works.
- This is **not release approval**. Real synchronization, the open defects, the legal/F-Droid gates and the reminder, conflict and Stash gates remain.
- **No separate polish APK or review cycle.** The items below accumulate for a later authorized batch, before or alongside the logging refactor.
- This record does not authorize implementation. **Next priority:** synthetic testing data and fixtures (followup 18, `SYNTHETIC_SCENARIOS.md`).

| ID | Item | Status |
|---|---|---|
| SET-PROFILE-PAGE | **Profile becomes one simple page:**<br>• This device (the existing shared synchronization device name) first;<br>• Journey and goal inline as a grouped section, not another nested destination;<br>• all fields and semantics kept, with no duplicate device-name preference. | Adopted direction; deferred |
| SET-AUTOCOMMIT | **Save convention.** Simple independent settings auto-commit valid completed edits:<br>• the commit point is an explicit date confirmation or a suitable focus/commit/debounce boundary;<br>• empty or intermediate invalid input is never persisted, and a valid edit is never silently discarded;<br>• intended examples: Profile/journey, storage durations, savings assumptions, appearance, units, device name;<br>• audit dependencies, cross-field validation and side effects first.<br>Multi-field transactional forms keep explicit Save/Cancel:<br>• record create/edit, equipment add/edit, reminder schedules, dependent or consequential operations;<br>• their inline controls update the draft, not durable records.<br>Never force autosave where atomicity or irreversible/remote effects need deliberate confirmation. Standardize in GUI_STANDARD Goal 3, including behaviour under navigation and rotation. | Adopted direction; deferred (GUI_STANDARD Goal 3 note) |
| SET-ADD-PLACEMENT | My pumps / My formulas: **Add new above the list** is accepted as is. | Accepted; no rework |
| SET-BACKUP | Backup & restore looks good. The legacy import dialog styling gate (ADAPTIVE_SETTINGS §4.8) remains until reviewed. | Accepted; gate unchanged |
| SET-LEGAL-REFLOW | **Terms & Privacy:** the Authorization label wraps severely on phone, and to almost one letter per line on tablet, when a grant is present. **PT-0042.**<br>• Fix with responsive layout: stacked status, separate hostname.<br>• Not smaller fonts or mid-word wrapping.<br>• General rule (GUI_STANDARD §2): layout reflows under width or font pressure, and no label is squeezed to letters.<br>• Verify granted and ungranted, on phone and tablet. | Defect; deferred to the polish batch |
| SET-CONSENT-MGMT | **Consent UX.** "View authorization" currently opens the unchecked initial-grant dialog even when consent is current. Separate the read-only management of the current authorization from the first-grant flow:<br>• reuse the stored origin, version, purpose and acknowledgments;<br>• state-aware status, scope and documents, with no blank checkboxes implying a valid grant is absent;<br>• a fresh grant only when needed, by explicit affirmative action.<br>Consider an accepted-state read-only summary with **Withdraw authorization**, separate from Pause and Delete relay data:<br>• withdrawal stops future remote sync and cancels active ordinary remote work;<br>• it requires fresh consent to resume;<br>• it preserves local sync and data, and (provisionally) the relay identity and data, with an honest retention explanation;<br>• it deletes nothing implicitly, and deletion stays reachable without accepting again.<br>Explicit confirmation for destructive actions. Review in-flight work, persisted grant versus preference, restart, relink and origin changes. Washington RCW 19.373.030/.040 distinguish withdrawal from deletion: verify the applicable obligations at implementation, with no claim of legal readiness, no second consent store and no silent network effects.<br>**Owner request, 2026-12-24 (followup 23):** a way to revoke the consent that was given. Covered by **Withdraw authorization** above; no separate item. | Requirements recorded; implementation **not authorized** |
| DEV-BACK | **Synthetic Sync and Transport Lab:** add the universal top-left Back. The development screens (Component Gallery, Tracking Playground, Synthetic Sync, Transport Lab) are not two-pane; the owner accepts this for now because they are dev-only. A full adaptive redesign waits for each screen's next substantial redesign. | Deferred; **not a release gate** |
| SET-EARLIER | All earlier non-superseded Settings feedback and gates remain:<br>• reminder redesign deferred;<br>• Stash workshop and the Deep freezer relocation deferred;<br>• conflict review design separate;<br>• no extra APK solely for polish. | Unchanged |

### Future Pump/Feeding/logging refactor (owner requirements, 2026-12-19)

| ID | Item | Status |
|---|---|---|
| LOG-FAMILIAR | **Keep the familiar real Pump and Feeding layouts,** built from shared components (Harmony match) and the real appearance choices:<br>• real log operations;<br>• the ability to move and hide log tiles;<br>• no domain or engine change merely for the visual overhaul. | Requirement; next logging assignment |
| LOG-WHEEL-INLINE | **Inline scroll-wheel time picker:**<br>• It updates the active form draft as the wheels change (to a valid selected value).<br>• **Done** is optional; it collapses the wheels.<br>• Main record Save keeps validation and the transaction; no durable partial updates.<br>• The user can scroll away or change other fields without pressing Done, and Save is not disabled just because Done wasn't pressed.<br>• Start, end and duration stay authoritative under the **existing** rules: live coherent updates across all three, no feedback loops or stale values.<br>• Determine and test the current rules before changing anything: midnight and date changes, invalid intermediate combinations, rapid scrolling, authority switches, modes and units, save/cancel and restoration, both picker types. | Requirement; next logging assignment |
| LOG-CLOCK-MODAL | **Clock face keeps its existing modal** with explicit confirm and cancel:<br>• no automatic dismissal on minute tap and no forced inline redesign (current users prefer it as it is);<br>• the modal draft stays isolated until confirmed. | Requirement |
| LOG-PICKER-SETTING | **Units & time format gains the picker choice** (Clock face / Scroll wheels):<br>• one shared persistent preference with the existing logging choice; the stored selection and default are preserved;<br>• a functional compact preview from the same real components, with one temporary editable example time:<br>&nbsp;&nbsp;– the wheel version shows the inline selector;<br>&nbsp;&nbsp;– the clock version is a normal field that opens the real modal;<br>&nbsp;&nbsp;– switching keeps the example time and makes the difference apparent;<br>• the preview writes only the preference, never records;<br>• no giant always-visible clock and no static mock;<br>• validate compact and expanded layouts, the real logging forms and change propagation. | Requirement |
| LOG-BATCHING | Group the future Settings polish and tracking work into independent checkpoint commits with Exchange progress reports. No standalone review build for small Settings changes. | Process rule |

## Owner review of 1.6.40-gui: conflict review (2026-12-21; Exchange followup 19)

The owner reviewed screenshots of the conflict cards. These are requirements for the conflict-review redesign, authorized as Exchange followup 21 (2026-12-24): [CONFLICT_REVIEW.md](CONFLICT_REVIEW.md). Defect: **PT-0028**.

**Observed:**
- Cards give no record type or identity.
- Some expanded Version 1 / Version 2 rows show no useful details.
- The deletion wording is ambiguous.

| ID | Requirement |
|---|---|
| CONF-IDENTITY | Show a meaningful record type and identifying context (such as time, name or bag number), both collapsed and expanded. |
| CONF-COMPARE | Readable per-field comparison with units, including the unchanged fields that give useful context. |
| CONF-ORIGIN | Show the actual origin or device label when it is reliably available. Never guess one. |
| CONF-DELETE | Explain the choice as keeping or editing the record versus deleting it. Do not describe a record as "a deletion". |
| CONF-CONSEQUENCES | Show linked consequences (bags, feeds, withdrawals, phases) and require explicit confirmation for destructive choices. |
| CONF-NO-EMPTY | Never present an empty alternative. |
| CONF-SEMANTICS | Preserve the real engine semantics: full-group selection, holds and refused actions. |

**Keep separate:** PT-0032 is an engine defect, a review raised for identical routines. It is not a visual defect, and presentation must not hide it.

## Outside this backlog (separate assignments)

- Production Settings and Profile migration.
- Live authorization and diagnostics.
- PT-0032.
- Final legal approval.
- Release qualification.

## Owner review of 1.6.42-gui (2026-12-26; Exchange followup 24)

One phone, with the older conflict files (`importable-fixtures-2026-12-24`).

- **The conflict review is accepted:** "The new resolution GUI is fantastic." Preserve its design; later changes need a stated reason.
- **The older conflict files are the preferred owner test set** ("alot more useful" than expected). Keep them, keep them working with new
  builds, and keep their README current. Do not retire them in favor of the backup pairs.
- **Not reported on, so not accepted:** the import page, the backup pairs, two-phone use. Tablet layout is untested.
