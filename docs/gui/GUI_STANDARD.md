# Pumping GUI architecture and design standard

**Status:**
- Adopted 2026-12-17 on `dev/gui` (Agent Exchange followup 15).
- This is the permanent reference for GUI work. Read it before changing any screen.
- It has three kinds of content, each in its own section:
  - **adopted requirements**, which bind all GUI work;
  - **provisional visual choices**, which still need owner review;
  - **future gates**, which no agent may cross without separate authorization.

Related: [DESIGN_LAB.md](DESIGN_LAB.md) (owner reviews, lab, provenance), [EXPRESSIVE_MIGRATION.md](EXPRESSIVE_MIGRATION.md) (dependencies and the native/custom mapping), [NEXT_PROTOTYPE_BACKLOG.md](NEXT_PROTOTYPE_BACKLOG.md) (phase status).

---

## 1. Adopted requirements: the four permanent design goals

The owner approved these goals (2026-12-17). Each one has acceptance criteria and a lightweight migration strategy. **Status** says what exists now. A goal is "achieved" only when every screen meets it. Groundwork does not count.

### Goal 1: Shared application shell and component library

One shell and one component implementation per semantic role. Screens compose these pieces. They do not configure raw Material components individually.

**Acceptance criteria**
- **Shell:** the shell (`app.pumping.ui.shell`) owns:
  - top-level navigation, the Back behavior, the adaptive window decisions and Settings routing;
  - applying the appearance.
- **Product composition:** the product supplies only:
  - its destination descriptors (stable string IDs, labels, icons, accents and content);
  - its identity and palette;
  - its Settings categories.
- **One wrapper per role:**
  - buttons (primary, secondary, text, destructive, icon);
  - connected single choice, multi-select, text fields and progress;
  - groups and rows, dialogs, status chips and banners;
  - prerequisite notes and acknowledgments.
- **Wrapper location:** all wrappers live in `app.pumping.ui.foundation`.
- **Colors:**
  - Components read colors only through `MaterialTheme.colorScheme` and `LocalAppRoles`, and sizes only through `LocalAppTokens`.
  - No component names a product color (pink, blue).
- **Accessibility floor:** every wrapper keeps semantics (role, selected/checked state, labels), touch targets of at least 48 dp, and contrast of at least 4.5:1 for normal text (with headroom). Motion follows the system's animation scale.
- **Gallery:** the development gallery (GUI builds only) renders the **actual** shared wrappers. It contains no imitations.

**Migration strategy.** Migrate one screen at a time:
1. Replace its private composables with foundation wrappers.
2. Keep its live bindings.
3. Add or refresh its visual baselines (goal 4).
4. Remove the private code it replaced.

Never keep two production implementations of one role.

**Status (Phase 1/2):**
- The foundation package (Phase 1, 9462e73) and the shell (Phase 2) exist. See [APPLICATION_SHELL.md](APPLICATION_SHELL.md).
- Settings and Appearance are built entirely from foundation wrappers.
- The tracking, Stash, Stats and Profile screens still use their existing composables; they migrate in Phase 4.

### Goal 2: Adaptive layouts based on available window space

**Every production Settings route (followup 17, adopted):** all Settings pages *and their nested details* follow the adaptive navigation standard in [ADAPTIVE_SETTINGS.md](ADAPTIVE_SETTINGS.md): list/detail at expanded usable width, list → page → nested detail when compact, shell-owned selection/Back/restoration, top-left Back, no Save on read-only pages, never three panes. Non-compliance is a release blocker (PT-0040), not a development blocker.

**Two panes and font scale (followup 16):** list/detail uses two panes only when the measured width is at least 700 dp × max(1, font scale). The list pane is 38 % of the width, between 300 and 400 dp × font scale and at most 45 %. Example: tablet portrait (≈711 dp) at font 1.5 uses one pane; landscape (≈1138 dp) keeps two (`twoPaneFits`, `TwoPanePolicyTest`).

Layout decisions come from the space the window actually has. They never come from the device model.

**Acceptance criteria**
- **Window classes:** layouts read `WindowSpace` (computed from measured constraints, inside system bars and the keyboard).
  - **COMPACT:** below 600 dp wide.
  - **MEDIUM:** 600 dp to under 840 dp.
  - **EXPANDED:** 840 dp and wider.
  - **short:** a separate flag for windows below 480 dp tall.
- **Font scale:** fallbacks consider the font scale through measured text. Fixed thresholds alone are not enough.
- **Content width:** readable content is capped (`AdaptivePane`, 640 dp by default). Small controls are never stretched edge to edge on wide windows.
- **List/detail:** wide windows use list/detail where it helps (`ListDetail`; Settings is the first user). Selection, Back and focus stay coherent when the window resizes, rotates or enters split screen.
- **Narrow fallbacks:** narrow and short windows always have a working fallback:
  - two-row headers;
  - grid or list choice groups;
  - compact preview bars.
  - Reading order stays logical.
- **Tracking header:** at ordinary phone widths, "Last pump"/"Last feed", the sync pill and the Settings gear share one row. There is never a row holding only the gear.

**Migration strategy.** New and migrated screens use `WindowSpace`, `AdaptivePane` and `ListDetail`. Legacy screens keep their layouts until they migrate.

**Status:**
- The containers exist (`ui/foundation/Adaptive.kt`).
- The real Settings uses list/detail at a measured width of 700 dp or more (tested at 1138 dp) and one pane below that.
- The choice groups adapt to measured text.
- The tracking screens keep their existing responsive behavior.

### Goal 3: Standardized form behavior and interruption-safe drafts

Every form follows one contract.

**Acceptance criteria**
- **Draft separate from committed values:** `FormDraft<T>` holds the initial value and the draft. `dirty` means draft ≠ initial.
- **Validation:** `validate(draft)` returns field-keyed messages.
  - Required and invalid messages appear on the field, after a save attempt or once the field has been edited.
  - Save stays reachable and explains what is missing. It is never silently disabled without a reason.
- **Input:**
  - numeric fields use a decimal keyboard with IME Next/Done;
  - dates and times use the shared pickers;
  - units come from the user's setting.
- **Cancel and Back:**
  - on a dirty form, they ask "Discard changes?";
  - on a clean form, they close immediately.
- **Single save:** a save runs once. `SaveGuard` ignores repeated taps until the save finishes.
- **Interruptions:**
  - The draft survives rotation, resizing, visits to auxiliary pickers and temporary backgrounding, through `rememberSaveable` with an explicit `Saver`.
  - **Process death:** the draft is restored from saved instance state when the system recreates the task (the same Bundle Android uses for rotation). No new durable store is written.
  - Unfinished health data is never written to disk by the form layer.
  - The existing real editors keep their own ViewModel drafts until they migrate.

**Migration strategy.**
1. New forms use `FormDraft` + `FormScaffold` from the start.
2. Existing editors (`SessionEditor`, `FeedingEditor`, Stash editors) adopt them one at a time in Phase 4, keeping their current behavior and tests.

**Status:**
- The contract and helpers (`ui/foundation/Forms.kt`) exist and are tested (`FormContractTest`): draft rules, Cancel/Discard, single save under repeated taps, and restoration after recreation.
- The gallery's **Form pattern** page is the representative synthetic form.
- Not yet on the contract:
  - the lab's demo log forms keep their own model-level duplicate guard and discard dialog;
  - the real log editors are unchanged.
  Both migrate in Phase 4.
- Appearance settings apply immediately and reversibly, so they need no draft (by design).

**Settings commit convention (owner direction 2026-12-19; not yet implemented, NEXT_PROTOTYPE_BACKLOG SET-AUTOCOMMIT):**
- **Simple independent settings auto-commit valid completed edits:**
  - the commit point is an explicit date confirmation or a focus/commit/debounce boundary;
  - empty or invalid intermediate input is never persisted;
  - a valid edit is never silently discarded.
- **Multi-field transactional forms keep explicit Save and Cancel:**
  - record create/edit, equipment, reminder schedules and dependent or consequential operations;
  - their inline controls change only the draft.
- **Time pickers:**
  - an inline scroll-wheel picker updates the draft as it moves, and Done is optional;
  - the clock face stays a modal with explicit confirm and cancel (LOG-WHEEL-INLINE, LOG-CLOCK-MODAL).

### Goal 4: Automated visual regression testing

Visual regressions are caught automatically against reviewed reference images.

**Acceptance criteria**
- **Rendering:** JVM rendering with Robolectric native graphics (`@GraphicsMode(NATIVE)`, Robolectric 4.16.1, SDK 35), with no device or emulator needed.
- **Deterministic fixtures:**
  - fixed clock and time zone (`LabClock.fixed`, UTC);
  - fixed locale (en-US);
  - explicit theme, light surface, group layout, font scale and window size per case;
  - synthetic records only.
- **The check:** `./gradlew :app:testDebugUnitTest --tests 'app.pumping.ui.visual.*'` (GUI wrapper) compares each capture with its reference under `app/src/guiLabTest/visual-baselines/`.
  - It fails on meaningful differences: per-pixel channel delta above a tolerance over more than a small pixel fraction, or any size change.
  - It writes `actual`, `reference` and highlighted `diff` PNGs to `app/build/visual-regression/`.
- **No auto-refresh:** references are never refreshed by the check. Recording requires the explicit Gradle property `-PvisualRecord=true`, and the resulting PNG changes must be reviewed and committed deliberately.
- **Baselines:** the initial references are *candidate* baselines. They become approved when the owner approves the corresponding build.

**Migration strategy.** Every migrated screen adds a small set of cases: default, narrow at large font, light and dark, and wide where relevant. Avoid combinatorial explosion; cover distinct layouts and states.

**Status:** the infrastructure, the cases and the candidate references exist and are working. An unchanged rerun differs by 0 pixels, and a deliberate 2 dp change fails with diff images. See [VISUAL_REGRESSION.md](VISUAL_REGRESSION.md).

---

## 2. Component standard (adopted)

Every public component below is shown in the development **Component Gallery** (Settings → Development, GUI debug builds),
in the app's real appearance. Adding a shared component includes adding its gallery sample; a unit test enforces it.

| Role | Wrapper (`app.pumping.ui.foundation`) | Implementation |
|---|---|---|
| Primary / secondary / text / destructive buttons | `PrimaryButton`, `SecondaryButton`, `AppTextButton`, `DestructiveButton` | Native M3 buttons with Expressive `ButtonDefaults.shapes()` |
| Icon button | `AppIconButton` | Native `IconButton` with `IconButtonDefaults.shapes()` |
| Single choice (2–6 options) | `ChoiceGroup` | Native connected `ToggleButton`s; adaptive measured layout (§3) |
| Multi-select | `MultiChoice` | Native `ToggleButton`s in a flow |
| Text input | `AppTextField` | Native filled `TextField` |
| Progress | `AppProgress` | Native `LinearWavyProgressIndicator` |
| Switch / radio rows / checkbox | `SwitchRow`, `RadioRows`, `AckRow` | Native controls inside custom rows |
| Read-only fact | `FactRow` | A value with its explanation, spoken as one item. Not tappable |
| Groups and rows | `AppGroup`, `NavRow`, `ChoiceRow`, `InfoRow`, `ContentRow` | **Custom** (owner preference): Flow / Mosaic / Harmony |
| Managed item lists | `AddRow` (whole-row "Add new …"), `ItemRow` + `RowAction` (name with Edit/Archive on the right when there is room, beneath otherwise) | Custom (followup 17 CP5); state an action's consequence in the group footer or action description |
| Dialogs | `AppDialog` + `DialogAction` | **Custom** hierarchy (owner preference): stacked full-width actions |
| Status | `StatusChip`, `StatusBanner`, `PrerequisiteNote` | Custom, using fixed semantic status roles |
| Page scaffold | `AppPage` | Custom top bar, inside an `AdaptivePane` |
| Forms | `FormDraft`, `rememberFormDraft`, `FormScaffold`, `DiscardDialog`, `SaveGuard` | Shared contract (goal 3) |
| Adaptive containers | `WindowSpace`, `rememberWindowSpace`, `AdaptivePane`, `ListDetail` | Plain Compose constraints (no new dependency) |

**Native versus custom.**
- Use native Material 3 Expressive wherever practical.
- Custom is limited to the owner-preferred grouped rows, the dialog hierarchy, the status/prerequisite/acknowledgment patterns and the synchronization design.
- Do not force native `SegmentedListItem` for groups.
- Do not add a second implementation for comparison. Old exact APKs serve as the visual history.

**Reflow rule (owner direction 2026-12-19, PT-0042):**
- Under width or font pressure, layouts reflow: stacked status lines, separate hostnames, wrapping at word
  boundaries.
- Labels are never squeezed to single letters, and text is never shrunk to fit.
- Touch targets stay at least 48 dp.

## 3. Choice group rules (adopted)

Connected choices must never break a word in the middle, clip, truncate, hyphenate, shrink text, hide options or give one segment a different height from the others. `ChoiceGroup` measures the labels with the current style and font scale, then uses the first layout that fits:
1. **One row, single-line labels:** equal segment widths. Space for the selection check is reserved in every segment, so selecting never resizes anything.
2. **One row, labels wrapped only at word boundaries:** at most two lines, equal widths and equal heights. Used when every whole word fits.
3. **Equal grid:** when n is divisible by a column count of 2 or more that fits, for example 2×2. Rows have equal heights and each row is connected.
4. **Vertical list:** one option per full-width row, with connected outer corners.

Each arrangement is tried first with the selection check reserved in every cell, then without it, before falling back to the next arrangement. Selection is shown by the filled container (plus the check where reserved) and by radio semantics, never by text color alone. Semantics: `selectableGroup` with `Role.RadioButton` on each option.

### Appearance choice controls (followup 16)

- **Mode and icon style** (2–3 short options): a connected `ChoiceGroup`.
- **Palette:** `PaletteSwatches`, swatches in the palette's accent with names.
- **Light surface:** `LightSurfaceRows`, selectable rows, each with a sample of the surface.
- **Group style:** `GroupStyleChoice`, a miniature of each geometry.
- **Fallback:** when measured labels do not fit, swatches and miniatures fall back to full rows. A 2×2 connected grid is not used as a normal presentation.

## 4. Theme and contrast (adopted)

- **Palette:** a product palette is chosen at composition time. Pumping uses pink.
- **Status colors:** the status roles (success, warning, info, destructive) are fixed across palettes.
- **Accent text:** small accent text on group and page surfaces uses the role `accentText`, not `primary`. `accentText` is at least 4.5:1 on every supported surface; target ≥4.7:1 for headroom.
- **Large text and icons:** they may use `primary` at 3:1 or more.
- **Verification:** contrast is tested for every palette × {dark, light × 4 surfaces}.

## 5. Provisional visual choices (owner review pending)

Every option stays available, and none is a final default:
- **Group styles:** Flow, Mosaic and Harmony. Geometry only (followup 16); they never change colors.
- **Icon style:** Colorful (default) or Monochrome.
- **Light surfaces:** Standard, Linen, Mist and Paper.
- **Theme:** dark remains the baseline. The theme mode defaults to the user's existing setting, and is Dark for new installations, as before.
- **Palette:** pink is the build-time product default. Followup 16 makes the palette a real user choice (CP1); density stays development-only.
- **Settings gear on Stash, Stats and Profile:** see `DESIGN_LAB.md` for the current placement.

## 6. Gates

- **Followup 17 (authorized 2026-12-18, in progress):** Settings completion and the adaptive standard: shared adaptive
  Settings navigation, Profile/Journey in Settings, retirement of the Profile tab and OG Profile, Storage, Savings,
  pumps and formulas, Backup/About/Share polish, Terms & Privacy reader and consent entry, Synchronization adaptive
  integration. Status: [SETTINGS_MIGRATION.md](SETTINGS_MIGRATION.md) §5; matrix: [ADAPTIVE_SETTINGS.md](ADAPTIVE_SETTINGS.md).
- **Owner approvals recorded 2026-12-18** (phone and tablet reviews of 1.6.37-gui): Settings parity provisionally
  approved; Appearance and Units & time format approved; native Material 3 Expressive default with the custom grouped
  rows; group styles, palettes, light surfaces and icon style kept as options; expanded landscape list/detail liked;
  removal of the Profile tab and OG Profile authorized with all real functions preserved. No release approval.
- **Next roadmap phase after followup 17 (not started):** real Pump/Feeding/log components under Harmony with the
  familiar layout. Then the Stash workshop, the reminder refresh and the conflict-review workshop, each separately.

- **Followup 16 (authorized, in progress):** the comprehensive Settings migration. It is one assignment with checkpoints:
  - appearance decoupling;
  - the self-demonstrating Appearance page;
  - the component gallery;
  - synchronization relocated intact, then refined;
  - the remaining Profile functions.
  Profile stayed as "OG Profile" until followup 17 CP3 retired it. Status: [SETTINGS_MIGRATION.md](SETTINGS_MIGRATION.md).
  - No silent engine fixes.
- **Later, each separately authorized:** the real tracking/log screens and forms; tab visibility/order. (Profile removal: followup 17.)
- **Separate release blockers:** PT-0032, F-Droid source-build provenance, legal finalization and release qualification.
- **Out of scope here:**
  - merging into `main`;
  - public releases and production signing;
  - the Elimination Tracker product, and cross-product synchronization.

### Testing data (owner policy, 2026-12-21)

- **The GUI development app is disposable.** Test with its normal screens, stores, Backup & restore, pairing, synchronization and conflict review. Do not add isolation, mock surfaces or labs merely to preserve its data.
- **Labs and the synthetic scenarios are optional debug tools** for conditions that ordinary paths cannot reach.
- **Never use the release app or its data** for testing, and build fixtures from invented data only. Verify the package before any destructive step.
- **Conflict review redesign:** requirements are in [NEXT_PROTOTYPE_BACKLOG.md](NEXT_PROTOTYPE_BACKLOG.md), "Owner review of 1.6.40-gui". Design (followup 21): [CONFLICT_REVIEW.md](CONFLICT_REVIEW.md).

Full policy: [DEVELOPMENT.md](../../DEVELOPMENT.md), "Release and development data".

## 7. Future products (design sketch)

A second product, for example Elimination Tracker, reuses `ui.foundation` and `ui.shell` unchanged. It supplies:
- its own `ProductShell`: name, palette, destination descriptors with its own stable IDs, and Settings categories;
- its own application ID, signing identity, storage (Room/DataStore) and synchronization domain.

Pumping-specific entities never enter the foundation or shell packages. Configurable tab visibility and order will be a local setting keyed by destination ID. **Hiding a destination never stops synchronization and never deletes data.**

## Sync badge (owner decision, followup 22a, 2026-12-24)

**Settled. Changing any of this needs an explicit owner decision**, also when a change looks like a flicker fix. The states were
built in 1.6.14-dev, removed by `83f98ff` while fixing PT-0025, and restored in followup 22.

While sync is on and paired:

| Badge | When |
| --- | --- |
| **Syncing** (spinner) | Only while records are sent, received or applied. Between batches of incomplete work it holds for a gap of up to 45 seconds. A confirmed completion ends it at once |
| **Synced** (check mark) | The last confirmation is under 60 seconds old. **Elapsed time is the only condition** |
| **Last synced** and the time | The last confirmation is 60 seconds old or more |
| **Not yet synced** | There has never been a confirmation |

- Checks, empty polls, control messages, receipts, duplicates, custody and pending counts never start or extend "Syncing".
- Pending changes, custody, notices, open reviews and checks never remove "Synced".
- Off, paused, unpaired, approval and error labels come first.
- A transfer that is confirmed within a second is still drawn as "Syncing" for one second, so that it can be seen.
- What counts as a confirmation: [SYNC_FRESHNESS_EVIDENCE.md](../sync/SYNC_FRESHNESS_EVIDENCE.md).
- Tests: the `SyncBadge…Test` classes in `SyncBadgeBehaviorTest.kt`, one named test for each rule. They run ten minutes of two open devices on a virtual
  clock, over both routes.

## Hosting and recomposition rules (followup 16)

- A page that paints its own background also supplies the matching content color. `AppPage` does so (PT-0037, PT-0038), so it renders correctly in any host, including standalone activities without a Surface.
- Do not read frequently changing state (the once-a-second clock, live sync status) in the root or shell scope. Read it inside the screen that shows it, or through `derivedStateOf` when a root-level summary needs it (PT-0039).
- GUI qualification includes device screenshots in dark and light, and a same-session alternating benchmark against the previous delivered build.
