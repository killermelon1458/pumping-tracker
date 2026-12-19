# Application shell and real Settings (Phase 2)

**Status:** implemented on `dev/gui` (followup 15, Phase 2). Owner review pending.

**Scope:**
- **Code:** `app/src/main/java/app/pumping/ui/shell/` (production-intended, main source set) and its Pumping wiring in `ui/Root.kt`.
- **Unchanged:** data, backup, synchronization and reminder behavior.

## Shell responsibilities

The shell (`AppShell`) contains nothing specific to pumping.

**The product supplies:**
- `ShellIdentity`: name and palette (Pumping: pink). The palette is fixed per product and is not a user preference.
- `ShellDestination` list: stable `id`, label, icon, accent, and content. Order is list order.
- `SettingsSection` / `SettingsEntry` rows. Each row either opens a page the shell hosts or runs an action that opens an existing feature. No placeholders.
- `AppearanceController`: reads and writes appearance through the product's one authoritative store.
- Overlays (the product's sheets and dialogs), composed above destinations and Settings.

**The shell owns:**
- **Destination selection** and per-destination saved state (keyed by stable ID).
- **Settings routing** (`ShellState`: open/closed and the current page), which survives rotation and process death.
- **Back:**
  - Page → Settings list → the destination Settings was opened from.
  - On two panes, Back closes Settings.
  - On a destination, Back is left to the system, as before.
- **Adaptive Settings** (every route and nested detail must comply: [ADAPTIVE_SETTINGS.md](ADAPTIVE_SETTINGS.md), followup 17):
  - One pane below 700 dp measured width.
  - List and page side by side at 700 dp or more (Tab S6 portrait ≈ 711 dp, landscape ≈ 1138 dp), opening on Appearance.
  - The tracking destinations keep their existing single-column layouts and header behavior.
- **Appearance application:**
  - Material color scheme, shared roles and tokens, and group treatment.
  - Status- and navigation-bar icon contrast.
  - `isSystemInDarkTheme()` for Follow system.
- **The Settings entry** (`ShellScope.SettingsAction`). Destinations place it in their existing header row:
  - Pump and Feeding: the "Last …" row.
  - Stash: next to − / +.
  - Stats: the streak heading.
  - Profile: the Profile heading.

  No row is added to any screen.

**Screens not yet migrated:**
- Pump, Feeding, Stash, Stats, Profile and their editors keep their 1.6.32 colors through `currentScreensColorScheme`. Dark and Standard light are identical to 1.6.32, which is tested.
- Linen, Mist and Paper replace only their surface family.
- Shared components (Settings) use the full foundation theme.

**Deliberately absent:**
- No plug-in framework, Gradle module split or reflection.
- No navigation rail for the tracking tabs yet. The bottom bar is unchanged; a rail for expanded windows is a Phase 4 candidate.

## Settings content (Pumping)

Since followup 16 CP6 Settings holds every Profile feature. The authoritative structure, the Profile inventory and
the route-parity matrix are in [SETTINGS_MIGRATION.md](SETTINGS_MIGRATION.md) §2–§3. Summary:

| Section | Rows |
|---|---|
| Profile (followup 17; `leadSettings`, above Display) | Profile page: Journey & goal (nested detail), synchronization device name |
| Display | Appearance (shell page) |
| Tracking | Units & time format (page) · Pumping reminders · Feeding reminders |
| Stash | Storage durations · Deep freezer (inline switch) |
| Equipment | My pumps · My formulas · Pump parts reminder |
| Statistics | Savings assumptions |
| Synchronization | Synchronization (activity) · Conflict review |
| Data | Backup & restore (page hosting the existing `BackupControls`) |
| Diagnostics | Diagnostics (page hosting the existing `ObservabilityControls`) |
| About | Privacy & About · Terms & Privacy · Share Pumping · version footer |
| Comparison | OG Profile (selects the original Profile tab, which stays intact) |
| Development | Component gallery · Tracking playground (GUI debug); Synthetic Sync · Transport Lab (debug, when present) |

`SettingsEntry` rows are a page, an action or an inline switch (exactly one).

**Synchronization (followup 16 CP4):** Settings → Synchronization opens the same `TrackingSynchronizationActivity`
(via `trackingSyncIntent`, the function Profile uses) and Conflict review opens the same `sync` sheet. The row summary is
the header pill's real status label. Profile keeps its buttons. `SettingsRouteParityTest` and the opt-in phone-only
`SettingsSyncRouteDeviceTest` check the route.
- No general "Delete records" action.

**Profile:**
- Profile remains a tab with all of its existing controls.
- Its "Dark Mode" switch became **Appearance · Dark/Light/Follow system**, which opens Settings → Appearance. There is one authoritative control, and no duplicate live setting.

## Appearance preferences

**Storage:** all keys are in the existing `pumping_settings` DataStore.

| Key | Values | Notes |
|---|---|---|
| `dark` (existing) | Boolean, default true | Light and Dark write it exactly as the Profile switch did. It remains in backups and is what older versions read |
| `themeMode` (new) | `"system"` only | Present only while following the system. Choosing Light or Dark removes it |
| `groupLayout` (new) | `CONTINUOUS` / `SEGMENTED` / `HYBRID` | Stable enum names (Flow / Mosaic / Harmony). Absent → Harmony |
| `lightSurface` (new) | `STANDARD` / `LINEN` / `MIST` / `PAPER` | Absent → Standard, which is the existing light theme. No new light default is selected. Shown in Appearance only while the app is effectively light; the stored choice is kept while dark |
| `palette` (followup 16) | `PINK` / `BLUE` / `TEAL` | Absent or unknown → the product's build-time default (`ShellIdentity.defaultPalette`; Pumping: Pink). Applies to Settings and, through `currentScreensColorScheme`, to unmigrated screens and the Legal/sync activities |
| `iconStyle` (followup 16) | `COLORFUL` / `MONOCHROME` | Absent → Colorful. Tints shared-component icons only; warning and destructive icons keep their color |

**Orthogonality (followup 16):**
- Display mode, palette, light surface, group style and icon style are independent.
- **Group style** sets geometry only:
  - Flow: plain rows on the page, with dividers;
  - Mosaic: separate tiles with gaps;
  - Harmony: one rounded card, with dividers.
  It no longer changes icon containers, icon tint or heading color.
- Every shared row's icon sits in the same circular container; only its tint follows the icon style.
- Tested in `AppearanceIndependenceTest` and `AppearancePreferencesTest` (including the upgrade from 1.6.34).
- **Coverage:** shared components (Settings) use all five properties. Unmigrated screens (tracking tabs, Profile, editors) and the Legal and sync activities use mode, palette and light surface; group and icon style reach them only as they migrate.

**Reads and writes:**
- Opening Settings or Appearance writes nothing (tested); only an explicit choice writes.
- Unknown stored names (for example from a newer version) read as the defaults.

**Backups and sync:**
- The new keys are **not exported** to native backups (tested) or legacy backups, and are **not synchronized**.
- `dark` is still exported and restored as before.
- **Restore while following the system:** the restored `dark` value is stored, but the app keeps following the system until the user picks Light or Dark.

**Upgrade from 1.6.32:**
- The new keys are absent, so the app keeps the user's `dark` value, Standard light and Harmony groups.

**Downgrade to 1.6.32:**
- The new keys are ignored.
- The theme is the last explicit Light or Dark choice, because Follow system never changes `dark`.
- Group style and light surface have no effect in 1.6.32 (it has no such settings).

**Other screens:**
- The Legal documents and tracking-sync activities resolve the same preferences (Follow system and light surface) through `PumpingTheme(settings)`.
- This is a theme-only change; their content and behavior are untouched.

## Planned: destination visibility and order (no UI yet)

**Storage:** a future app-local preference holds a list of `{id, visible}` in display order, keyed by the stable IDs `pump`, `feeding`, `stash`, `stats`, `profile`.

**Rules:**
- Unknown IDs are ignored, and new destinations are appended visible.
- At least one destination stays visible.
- Settings remains reachable from every visible destination's header.

**Hiding is presentation only:**
- It never stops synchronization, reminders or notifications.
- It never deletes or hides data from backups and statistics.
- Deep links and notifications that target a hidden destination still open it.
- Data removal remains a separate, explicit, confirmed action.

## Sketch: a future product on the same shell (not implemented)

A future "Elimination Tracker" would:
- supply `ShellIdentity("Elimination Tracker", ProductPalette.TEAL)`;
- supply its own destinations (for example `log`, `history`, `stats`, `profile`), each with its own stable IDs, and its Settings sections;
- implement an `AppearanceController` over its own DataStore.

**What it reuses:** the shell, `ui/foundation` (theme, components, choice groups, forms, adaptive containers) and the visual-regression harness.

**What it does not share:** Pumping data, sync or reminders.

**Packaging:** no module split is needed until a second product actually exists. Splitting `ui/shell` + `ui/foundation` into a library module is then a mechanical move, because neither imports Pumping code (the one exception is `Accent`-coded Settings rows, which are foundation types).

## Phase 3 handoff (now part of followup 16; see SETTINGS_MIGRATION.md)

1. Move Synchronization from Profile into a Settings section (a "Synchronization" entry whose action opens the existing `TrackingSynchronizationActivity`, and the conflict review sheet). Keep its behavior, protocol and transport **byte-for-byte unchanged**. Keep it visible on Profile until the owner approves the new location.
2. Then refine its presentation, using the 1.6.32 sync demo design the owner approved, with shared components only.
3. Tests:
   - existing sync UI and synthetic sync tests;
   - visual cases for the Synchronization page;
   - no live relay traffic from UI tests.
