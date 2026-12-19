# Settings migration: inventory, mapping and status (followup 16)

**Scope.** Agent Exchange `followups/16-comprehensive-settings-migration.md` (exchange `2c7b39b`) moves *access* to every existing Profile function into the real Settings in one assignment, with internal checkpoints. Reporting addendum: `16a` (`0c42e5d`).

**What it is.**
- A presentation and access change only. Data stores, business logic, reminder scheduling, backup code, synchronization runtime/authorization and legal text are shared, not duplicated.
- The Profile tab stayed, intact and functional, as **OG Profile**, the owner's comparison route, until followup 17 CP3 retired it (owner-authorized, after parity proof; §5).

**Not in this assignment** (each needs separate approval):
- the real Pump/Feeding/Stash/Stats screens and log editors (visual and form migration);
- removing Profile (since authorized for followup 17, §5);
- engine, protocol or authorization fixes;
- main integration and release.

## 1. Checkpoints

The last column records each checkpoint's local commit, which is also its rollback reference.

| # | Checkpoint | Status | Commit |
|---|---|---|---|
| 0 | Documentation reconciliation and this inventory | Complete | `edba1fe` |
| 1 | Orthogonal appearance architecture (mode, palette, light surface, group style, icon style) | Complete | `2eb1858` |
| 2 | Self-demonstrating Appearance page; font-aware two-pane Settings | Complete | `bbc82bf` |
| 3 | Permanent development Component Gallery and separate tracking playground | Done | `2cc612e` |
| 4 | Synchronization reachable from Settings, intact (same activity, runtime, authorization) | Done | `bf58271` |
| 5 | Synchronization presentation refinement with shared components | Done | `e66c433` |
| 6 | All remaining Profile features in Settings; "OG Profile" comparison shortcut; route parity | Done | `462353e` |
| 7 | Integrated qualification, documentation, one owner-review APK | Done: **1.6.37-gui / 64** delivered | `001984a` (build); fixes `da7d138`, `5414fdf` |

## 2. Inventory of Profile (source: `ui/ProfileScreen.kt`, `BackupControls.kt`, `ObservabilityControls.kt` at `94046ee`)

Abbreviations:
- **TS**: `BuildConfig.TRACKING_SYNC`, true in GUI and release builds that include the sync runtime.
- **DEBUG**: a debug build.
- **sheet "x"**: an existing full-screen editor in `PumpingRoot`, opened by `sheet = "x"`.

| # | Profile item (exact label) | Kind | Handler / store (shared, unchanged) | Condition | Settings destination |
|---|---|---|---|---|---|
| 1 | Diagnostics → **Debug mode** | Switch | `observability.setVerbose` | always | Diagnostics page |
| 2 | **Save diagnostic logs** | SAF export | `observability.export(DIAGNOSTICS)` | always | Diagnostics page |
| 3 | **Clear diagnostic logs** | Confirmed action | `observability.clear(DIAGNOSTICS)` | always | Diagnostics page (same confirmation) |
| 4 | Connection analytics: **Collect**, **View/Hide statistics**, **Save**, **Reset** | Switch, actions | `observability.setAnalytics/connectionSummary/export/clear(CONNECTIONS)` | `engineeringBuild` | Diagnostics page |
| 5 | Development tools: **Pumping Synthetic Sync**, **Pumping Transport Lab** | Activity launch | explicit component intents | DEBUG and the activity resolves | Settings → Development |
| 6 | **Synchronization** | Activity | `TrackingSynchronizationActivity` (one runtime, `TrackingSyncRuntime.get`) | TS | Settings → Synchronization |
| 7 | **Conflict review** | sheet `sync` | `SyncReviewScreen` | TS | Settings → Synchronization |
| 7b | **Synchronization · conflict review** | sheet `sync` | `SyncReviewScreen` | not TS | Settings → Synchronization (same single row) |
| 8 | Journey card (**name or "Your pumping journey"**, goal) → **Edit journey** | sheet `goal` | `GoalEditor` → `repo.saveSharedJourney` (a synchronized record); since followup 17 `JourneyForm` | always | Settings → Profile → Journey & goal |
| 9 | **Pumping / Feeding / Stash Input Units** (oz · mL) | Inline choice | `store.string(pumpingInputUnit / feedingInputUnit / stashInputUnit)` | always | Units & time format page |
| 10 | **Display Units** (oz · mL) | Inline choice | `store.string("displayUnit")` | always | Units & time format page |
| 11 | **Time Format** (12h · 24h) | Inline choice | `store.bool("24h")` | always | Units & time format page |
| 12 | **Reminders · every N min** | sheet `reminderSettings` | `SettingsDetail` → `reminders.changeOptions/enableAutomatic`, delivery settings | always | Tracking → Pumping reminders |
| 13 | **Feeding reminders** | sheet `feedingReminder` | `FeedingAutomaticSettingsScreen` | always | Tracking → Feeding reminders |
| 14 | **Storage Duration Settings** | sheet `storage` | `SettingsDetail` → fridge/freezer/deepDays/expiryAlerts, `reminders.restore` | always | Stash → Storage durations |
| 15 | **Deep Freezer** | Switch | `store.bool("deep")` | always | Stash → Deep freezer (inline switch) |
| 16 | **Time between pumps** | Switch | `store.bool("intervals")` | always | Units & time format page (history display) |
| 17 | **Appearance · …** | Route | Settings → Appearance (since 1.6.34) | always | Display → Appearance |
| 18 | **My Pumps** | sheet `pumps` | `PumpManager` | always | Equipment |
| 19 | **My Formulas** | sheet `formulas` | `FormulaManager` | always | Equipment |
| 20 | **Pump Parts Reminder** | sheet `parts` | `SettingsDetail` → `partsDays/partsAt`, `reminders.schedule("parts")`, cancel | always | Equipment |
| 21 | Your data: **Import backup (.pumping or JSON)** | SAF import, preview dialogs | `BackupControls` (legacy/native import, time zone, Merge/Replace with safety semantics, shared-import approval) | always | Data → Backup & restore |
| 22 | **Export complete records (JSON)**, **Export compatible .pumping**, **Export session history (CSV)** | SAF exports | `BackupControls` | always | Data → Backup & restore |
| 23 | **Savings assumptions** | sheet `savings` | `SettingsDetail` → `store.string("savings")` | always | Statistics → Savings assumptions |
| 24 | **Privacy & About** | sheet `privacy` | `SettingsDetail` (text varies with TS) | always | About |
| 25 | **Share with Friends** | Share chooser | `ACTION_SEND` text | always | About → Share Pumping |
| 26 | **Terms & Privacy** | Activity | `LegalDocumentsActivity` | always | About → Terms & Privacy |
| 27 | Footer: version, "Local-first · Free · No ads", build track and application ID | Text | `BuildConfig` | track line only when `BUILD_TRACK` is set | About (footer) |
| 28 | Sync conflict banner above Profile | Status | `CompactSyncControls` (conflicts only) | conflicts exist | unchanged (it belongs to the tab, and the Synchronization section shows the same conflict count) |
| 29 | Settings gear in the Profile header | Route | shell `SettingsAction` | always | unchanged |

**Other surfaces checked:**
- **Reminder sheet** (Pump tab → reminder → "settings"): reaches the same `reminderSettings` sheet. Unchanged.
- **Stats:** "goal" opens the same `GoalEditor`. Unchanged.
- **Not on Profile, unchanged:** the required-remote-update dialog (`TrackingSynchronizationActivity` with `requiredRemoteUpdate`) and the legal activity.

**Absent by design:** no general "Delete records/all records" setting. The legitimate destructive actions keep their existing confirmations:
- backup Replace;
- relay deletion;
- unpair and identity reset;
- clearing diagnostics.

## 3. Target Settings structure (owner delegated grouping and labels; disclosed as agent choices)

| Section | Rows |
|---|---|
| Profile (followup 17, first) | Profile page: Journey & goal (nested), device name (sync builds) |
| Display | Appearance |
| Tracking | Units & time format (page) · Pumping reminders · Feeding reminders |
| Stash | Storage durations · Deep freezer (switch) |
| Equipment | My pumps · My formulas · Pump parts reminder |
| Statistics | Savings assumptions |
| Synchronization | Synchronization · Conflict review (one combined row when the build has no sync runtime) |
| Data | Backup & restore (page) |
| Diagnostics | Diagnostics (page) |
| About | Privacy & About · Terms & Privacy · Share Pumping · version footer |
| Development | Component gallery · Tracking playground (GUI development builds); Synthetic Sync and Transport Lab (debug builds where the activity exists) |

**Rules:**
- **Inline preferences** (units, time format, time between pumps, deep freezer) write the same DataStore keys through the same calls as Profile, so both routes show the same state immediately.
- **Sheets** are the existing implementations, shown above Settings; closing one returns to Settings.
- **Pages** (Units, Backup & restore, Diagnostics) render shared handlers in shared components. Their logic is extracted once and called by both Profile and Settings.

## 4. Decisions and status register (GUI)

| Item | Status |
|---|---|
| Four permanent goals (shared shell and components, adaptive layouts, standardized forms, automated visual regression) | **Adopted**; see GUI_STANDARD.md §1 |
| Material 3 Expressive foundation; custom grouped rows and dialog hierarchy kept | **Adopted** (owner, 1.6.32 review) |
| Group styles Flow / Mosaic / Harmony as real choices; light surfaces Standard / Linen / Mist / Paper | **Adopted as options**. Defaults (Harmony, Standard) are **provisional** |
| Palette user-selectable (Pink, Blue, Teal); product build-time default (Pumping: Pink) | **Adopted** (followup 16); implemented in CP1 |
| Icon style Colorful (default) / Monochrome; group style is geometry only | **Adopted** (followup 16); implemented in CP1 |
| Full Settings migration in one assignment with checkpoints | **Adopted** (followup 16); supersedes the separate Phase 3/4 approval for Settings only |
| Profile tab and OG Profile removal | **Authorized** (owner, 2026-12-18): followup 17 CP3, after parity proof; every real function stays in Settings |
| Real tracking/log visual and form migration; tab visibility/order UI | **Deferred**, needs separate approval (next roadmap phase: Pump/Feeding/log components) |
| Settings migration parity; Appearance; Units & time format | **Provisionally approved** (phone review of 1.6.37-gui); Appearance and Units **approved** |
| Adaptive compliance of every Settings route | **Release blocker** PT-0040, not a development blocker; see ADAPTIVE_SETTINGS.md |
| Device name in Profile | **Accepted proposal:** the existing synchronization device name, the same setting and handler, shown in Profile and Synchronization. No second name, inheritance or identity change |
| Terms & Privacy consent entry | **Accepted:** an action beside the document list that invokes the existing remote-authorization workflow; no new store or checkbox |
| Deep freezer switch | Stays in Settings (Storage) for now; discovery revisited in the Stash workshop |
| Reminders, Stash, conflict review redesign, savings helper | **Deferred** to dedicated work; hosting fixes only |
| Reminder synchronization and reminder refactor | **Deferred** (unchanged) |
| Bulk-transfer performance, transport work, Bluetooth | **Deferred**, separate backlog |
| PT-0032 structural false conflict, PT-0030, PT-0034, health-only HTTPS test | **Open engine/authorization items**; not changed by GUI work (see BUG_TRACKER.md and docs/sync) |
| Legal finalization, F-Droid reproducibility, release, main integration | **Separate gates** |
| Elimination Tracker | **Direction only**: separate identity, data, sync and build-time default palette; not implemented |

## Synchronization presentation (CP5)

The real `TrackingSynchronizationActivity` now renders with the shared foundation in the app's real appearance
(`PumpingFoundationTheme`): `AppPage`, `AppGroup` sections (This device, status, Connections, Manage, Advanced),
`SwitchRow`, shared buttons and `AppDialog`. Behavior is unchanged: the same states, handlers and runtime calls (verified
by comparing every string literal and `runtime.*` call before and after), the legal disclosure text and its three
independent, initially-off choices, and every existing test tag and accessibility label.

| Action | Where | What it keeps or ends (stated beside the action) |
|---|---|---|
| Pause / Resume | Manage | Stops syncing until resumed; nothing removed |
| Turn synchronization off | Manage | Keeps pairing, records and relay registration |
| Withdraw Remote authorization | Advanced | Stops Remote; does not delete relay data |
| Unpair device / Cancel linking | Danger zone (Manage) | Ends trust; records stay; pair again to sync |
| Delete relay data | Danger zone (Advanced) | Deletes this device's relay registration and live data; records and pairing stay |
| Reset synchronization identity | Danger zone (Advanced) | New keys, pairing ends; records stay; relay data not deleted |
| Replace this device's records | Shared-history review | Always saves a verified recovery backup first; the other device must approve |

Each consequential action still opens its own confirmation; Cancel changes nothing. No metric was added: the screen
shows only what the runtime reports. Not changed (documented, not fixed): PT-0034 actionable prerequisite / minimal
health probe, PT-0032 and PT-0030 pill semantics. The pairing QR screen and pairing approval dialog keep their earlier
styling (separate files; a later step). Tests: `SyncPresentationTest` (Robolectric, sandboxed storage, sync off) and the
opt-in phone-only `SettingsSyncRouteDeviceTest` (Danger zone confirmation, disclosure Cancel, screenshots).

## Profile migration (CP6)

Every row of the §2 inventory is reachable from Settings with Profile's own handler:
- `PreferenceActions` (`ui/ProfileActions.kt`) is the single implementation of the unit, time-format, deep-freezer and
  time-between-pumps writes; Profile and the Settings Units page and Deep freezer switch both call it.
- `shareIntent`, `legalDocumentsIntent` and `developmentLaunchers` are shared by both routes.
- Backup & restore and Diagnostics pages host the existing `BackupControls` and `ObservabilityControls` unchanged
  (same import preview, Merge/Replace safety, exports and confirmations). Their inner presentation is still the earlier
  cards: restyling data flows is a separate, later step (no wholesale form migration in this followup).
- Every sheet Profile opens (`open("…")`) is opened by a Settings row; no general Delete-all exists anywhere.
- (Followup 16) The Profile tab was unchanged in content and handlers; Settings → Comparison → **OG Profile** selected it. Both were retired in followup 17 CP3.

Tests (`SettingsRouteParityTest`): the matrix of rows to sheets and actions, inline preferences writing the same keys
to a real isolated store, and a source check that Profile and Settings use the same functions and that Settings opens
every sheet Profile opens. Visual: `settings-root-full-dark` (whole list), `settings-units-light-mosaic`.

## Integrated qualification (CP7)

- **Delivered for owner review:** 1.6.37-gui / code 64, built from `001984a`. Its BUILD_INFO records the checks run.
- **Superseded during qualification:** both stay staged and immutable; neither was delivered.

  | Build | Found | Fix |
  |---|---|---|
  | 1.6.35-gui / 62 | PT-0038: the Synchronization title and Back arrow were black in dark mode | `AppPage` now supplies its content color, so every host gets the right color (`da7d138`) |
  | 1.6.36-gui / 63 | PT-0039: a same-session benchmark against 1.6.34 showed slower Pump/Feeding scrolling. Bisected to CP4, where a once-a-second clock read in `PumpingRoot` recomposed the root every second | The read is now `derivedStateOf` (`5414fdf`) |

- **Device-test corrections (test-only commits):**

  | Commit | Correction |
  |---|---|
  | `273acfe` | The sync route test runs only with synchronization off and Remote unauthorized |
  | `e40677f` | The tours match the migrated Settings |
  | `fb26b72`, `d86bb64` | The Settings tour waits for stored display modes and for dialog dismissal |

- **Lesson:** device screenshots and a same-session A/B benchmark found what unit tests and Robolectric visual references could not: the window content color, and recomposition cost. Keep both in every GUI qualification.

## 5. Followup 17: Settings completion and the adaptive standard

**Scope.** Agent Exchange `followups/17-settings-completion-and-adaptive-standard.md` (exchange `e688895`). Baseline
1.6.37-gui / 64 (`001984a`). Standard and per-route matrix: [ADAPTIVE_SETTINGS.md](ADAPTIVE_SETTINGS.md).

| CP | Checkpoint | Status | Commit |
|---|---|---|---|
| 0 | Canonical docs, adaptive standard, route inventory and matrix (docs only) | Done | `7cd9979` |
| 1 | Shared adaptive Settings navigation, nested routes, leave guard, top-left Back; legacy sheets hosted in the detail pane | Done | `2d39ad8` |
| 2 | Profile category (top of Settings): Journey & goal rebuilt; synchronization device name shared with Synchronization | Done | `88b7030` |
| 3 | Retire the Profile tab and OG Profile after parity proof | Done | `533f688` |
| 4 | Storage durations and Savings assumptions on shared adaptive pages | Done | `1ed5ba4` |
| 5 | My pumps and My formulas: compact rows, Add tile, direct optional details | Done | `2a3f6d8` |
| 6 | Backup & restore emphasis, About without Save, Share link, polish | Done | `da4bbfc` |
| 7 | Terms & Privacy reader (list/reader), Download, consent entry via the existing workflow | Done | `9883144` |
| 8 | Synchronization and Conflict review in the shared adaptive host | Done | (CP8 commit) |
| 9 | Qualification, one GUI APK, delivery, final reconciliation | Planned | |

**Order rationale.** CP1 comes first because every later page relies on the shell's page, nested-route and leave-guard
support. CP2 creates Profile before CP3 removes the tab, so no function is ever unreachable between commits.
