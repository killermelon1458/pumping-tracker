# Adaptive Settings: standard, route inventory and acceptance matrix (followup 17)

**Status:** adopted 2026-12-18 (Agent Exchange followup 17, owner-approved). This is the permanent rule for every
production Settings route. [GUI_STANDARD.md](GUI_STANDARD.md) §1 goal 2 points here. The checkpoint status of the
followup 17 work is in [SETTINGS_MIGRATION.md](SETTINGS_MIGRATION.md) §5.

**Release classification.** Adaptive compliance of every production Settings route is a **release blocker** (PT-0040 in
[../BUG_TRACKER.md](../BUG_TRACKER.md)). It is **not** a blocker for continued development: development builds may ship
for owner review with explicitly listed non-compliant routes. A route is marked *Pass* below only with device or
Robolectric evidence at expanded and compact widths. Root-list screenshots alone are not evidence.

## 1. Standard (adopted)

### 1.1 Adaptive navigation
- **Every production Settings route and its nested details** adapt to the *usable* width and font scale
  (`twoPaneFits`: measured width ≥ 700 dp × max(1, font scale)), never to orientation or device model.
  - **Expanded:** the Settings list stays on the left; the chosen route renders in the detail pane on the right.
  - **Compact** (or large font where two panes would be cramped): list → page → nested detail, one at a time.
- **One implementation.** The same content composable, store and callbacks render in both layouts. No second copy
  of a page for tablets.
- **Shell-owned navigation.** The shell (`ui/shell`) owns the selected page, the nested route inside it, Back and
  restoration after rotation, resizing and process recreation. Pages do not open their own full-screen windows to
  navigate. Allowed overlays: transient confirmations, permission requests, system pickers (SAF, share chooser,
  QR scanner) and genuinely separate experiences (development tools).
- **Never three panes.** A nested detail (for example a pump editor inside My pumps) replaces its parent page in the
  detail pane, with a top-left Back to the parent. The Settings list stays.
- **A page that is itself a list** (Terms & Privacy: document chooser and reader) may **own both panes** on wide
  windows (`SettingsEntry.ownsPanes`, owner tablet review 2026-12-18): its chooser on the left, the selected item on
  the right, Back (button and system) to the Settings list. Compact: chooser → item with top-left Back.
- **Readable widths.** Content in a detail pane stays inside `AdaptivePane` (640 dp cap) and scrolls vertically.

### 1.2 Back and Save
- **Top-left Back/up** on every page and nested detail that can go back (`AppPage` arrow). Never a top-right Back.
  In two panes the list carries the Back that closes Settings; the detail page shows Back only for a nested detail.
- **System Back follows the same order:** nested detail → page (compact: → list) → close Settings → destination.
- **Read-only pages** (About, document readers) have no Save.
- **Real forms keep an explicit Save.** A dirty form asks "Discard changes?" before Back, selecting another row, or
  closing Settings (shell leave guard). A clean form leaves immediately.

### 1.3 Safety
- No accidental or destructive one-tap actions. Consequential actions keep explicit confirmation stating what is kept
  and what is lost. No general Delete-all.
- No unexplained disabled control: a blocked action states its prerequisite and, where possible, links to it
  (`PrerequisiteNote`).
- Keyboard, focus order, font scale, 48 dp touch targets and 4.5:1 text contrast follow GUI_STANDARD §1.

### 1.4 Source of truth
Shared rules live in the shell and foundation, not in per-page one-offs: `ShellState` (page, nested route, leave
guard), `SettingsHost`, `SettingsPageScope`, `AppPage`, `ListDetail`. A new page is a `SettingsEntry` with a `page`.

## 1.5 Implementation (followup 17 CP1)

| Piece | Where | What it does |
|---|---|---|
| `ShellState.settingsSub` | `ui/shell/Shell.kt` | The nested detail inside the current page; saved with the page (rotation, process recreation) |
| `ShellState.leave` + `SettingsLeaveGuard(dirty)` | `Shell.kt` | Back, choosing another row and closing Settings wait for "Discard changes?" while a form is dirty |
| `SettingsPageScope` (`LocalSettingsPage`) | `Shell.kt` | Given to every page: `twoPane`, `sub`, `openSub`, `closeSub`, `finishSub`, `done` |
| `SettingsHost` | `ui/shell/SettingsHost.kt` | Renders every page in the detail pane (or alone on one pane); re-choosing the shown page keeps it |
| `SettingsEntry.ownsPanes` | `Shell.kt`, `SettingsHost.kt` | (CP7) On wide windows the page takes the whole Settings area (`settings-whole-page`) and renders its own two panes; Back returns to the Settings list |
| `HostedSheetPage` | `SettingsHost.kt` | Hosts an existing full-screen sheet as a page, width-capped (720 dp), so it no longer covers the list |
| `SettingsSheet` + `PumpingSettingsHooks.sheet` | `ui/Root.kt` | One implementation of the Settings sheets for both the Settings pages and the remaining overlay entry points |

**Back order:** nested detail → page (one pane: → list) → close Settings → destination. **A hosted legacy sheet
that closes itself** (Save or Cancel) returns to the list on one pane and to the default page (Appearance) on two panes.
**Known limit (legacy-hosted only):** legacy sheets do not report unsaved changes to the shell, so choosing another row
beside a dirty legacy form drops its draft. It applies only to routes still hosted as legacy sheets (reminders until
their redesign); rebuilt pages use `SettingsLeaveGuard`.
Tests: `AdaptiveSettingsNavigationTest` (expanded detail host, nested detail, compact order, large-font fallback, leave
guard, recreation, saver) and `SettingsRouteParityTest.hostedSheetsRenderBesideTheListOnWideWindows`.

## 2. Architecture at 1.6.37-gui (CP0 discovery, `bb667a4`)

| Mechanism | Routes | Expanded behavior | Why |
|---|---|---|---|
| Shell page (`SettingsEntry.page`) | Appearance, Units & time format, Backup & restore, Diagnostics | Detail pane | Hosted by `SettingsHost` |
| Sheet (`sheet = "x"` in `PumpingRoot`, full-screen `Dialog`) | Journey & goal, Pumping reminders, Feeding reminders, Storage durations, My pumps, My formulas, Pump parts reminder, Savings assumptions, Privacy & About, Conflict review | **Covers the whole window**, list included | The overlay `Dialog` is composed above `AppShell` |
| Separate activity | Synchronization (`TrackingSynchronizationActivity`, syncRuntime source set), Terms & Privacy (`LegalDocumentsActivity`) | **Full-screen activity** | Started with `startActivity` |
| Inline switch | Deep freezer | In the list | — |
| Chooser / dev tools | Share, Synthetic Sync, Transport Lab, Component gallery, Tracking playground | Overlay or activity | Allowed (system chooser; development-only) |
| Tab selection | OG Profile | Leaves Settings | Comparison only |

**Legacy page chrome.** Sheets use `EditorLayout` (Cancel · title · Save), so Privacy & About has a Save that saves
nothing. Conflict review (`SyncReviewScreen`) and Terms & Privacy put Back at the top **right**. My pumps and My
formulas have a top bar of "Back" and "Add …" text buttons.

## 3. Profile and Settings route inventory (CP0)

The 30-item Profile inventory of followup 16 (SETTINGS_MIGRATION.md §2, taken at `94046ee`) is **unchanged at
`bb667a4`**: `ProfileScreen.kt`, `BackupControls.kt` and `ObservabilityControls.kt` have no commits since `462353e`,
and `Root.kt` changed only in `5414fdf` (the derived Sync label). Every item remains reachable from Settings with the same
handler. Conditional entries: **TS** (`BuildConfig.TRACKING_SYNC`), **DEBUG**, **engineeringBuild** (connection analytics),
**designLabAvailable** (GUI debug only).

Other entry points to the same sheets (not Settings, kept): Pump tab reminder → `reminderSettings`; Stats → `goal`;
tab conflict banners → `sync`; feeding editor → formula manager (`choose`); required-remote-update broadcast →
`TrackingSynchronizationActivity(requiredRemoteUpdate)`; the sync disclosure → `LegalDocumentsActivity(document)`.

**Real state dependencies:** settings DataStore (`pumping_settings`: units, time format, durations, savings, deep,
intervals, appearance keys); Room (`saveSharedJourney`, pump and formula profiles); reminder scheduler
(`reminders.changeOptions/enableAutomatic/schedule/restore`, `feedingReminders.options`); sync runtime options file
(`deviceName`, enabled, IP, Remote, relay) and `RemoteAuthorizationStore` (`remote-service-authorization` preferences);
observability store; SAF launchers.

**Device name (CP2 input).** The only device name is the synchronization name: `TrackingSyncOptions.deviceName` in the
runtime options file, written by `TrackingSyncRuntime.nameDevice` (trim, 48 chars, no control characters; then
`setLocalDeviceName` and a wake request) and only in builds with the sync runtime (TS). Builds without it have no device
name. It never touches the synchronization identity.

## 4. Per-route acceptance matrix

Columns: **Owner** = owner tablet observation of 1.6.37-gui (2026-12-18). **Target** = the checkpoint that addresses it.
**Gate** = release-gate state, updated by each checkpoint (Open / Pass / Deferred gate).

| Route | 1.6.37 host | Owner (landscape) | Target | Gate |
|---|---|---|---|---|
| Settings root | shell list | Good | — | Pass (1.6.37 evidence) |
| Appearance | shell page | Good (approved) | keep | Pass |
| Units & time format | shell page | Good (approved) | keep | Pass |
| Diagnostics | shell page | **Works** | keep | Pass |
| Profile (new, top of Settings) → Journey & goal (nested), device name | sheet `goal` | Fails split pane | CP2: shell page + nested form, shared components, leave guard | Pass (Robolectric expanded/compact; device check at CP9) |
| Storage durations (+ Deep freezer switch) | sheet `storage` | Fails | CP4: shared page `StoragePage` (switch stays inline in the list) | Pass (Robolectric expanded/compact/font 1.5; device check at CP9) |
| Savings assumptions | sheet `savings` | Fails | CP4: shared page `SavingsPage` | Pass (Robolectric; device check at CP9) |
| My pumps (+ nested editor) | sheet `pumps` | Fails | CP1 host; CP5: shared rows, nested editor (`sub = add / edit:<id>`) | Pass (Robolectric; device check at CP9) |
| My formulas (+ nested editor) | sheet `formulas` | Fails | CP1 host; CP5: shared rows, nested editor | Pass (Robolectric; device check at CP9) |
| Pumping reminders | sheet `reminderSettings` | Fails | CP1: hosted in the detail pane (legacy chrome kept); redesign deferred | Open: deferred redesign; hosting done, verify on device |
| Feeding reminders | sheet `feedingReminder` | Fails | CP1: hosted in the detail pane; redesign deferred | Open: deferred redesign; hosting done, verify on device |
| Pump parts reminder | sheet `parts` | Fails | CP1: hosted in the detail pane; redesign deferred | Open: deferred redesign; hosting done, verify on device |
| Backup & restore | shell page | Works (Robolectric expanded/compact font 1.5) | CP6: primary Import/Export, secondary formats | Pass (device check at CP9) |
| Privacy & About | sheet `privacy` (needless Save) | Not reported; check | CP6: read-only shell page `AboutPage`, no Save | Pass (device check at CP9) |
| Share Pumping | chooser | n/a (system overlay) | CP6: public latest-release URL, verified | Pass |
| Terms & Privacy (+ reader, consent entry) | activity, Back top-right | Fails; Back top-right | CP7: Settings page owning both panes when wide; shared `LegalReader` | Pass (Robolectric; device check at CP9) |
| Synchronization (+ nested: pairing, advanced) | activity | Fails | CP8: the runtime's own screen hosted as a Settings page (`SyncSettingsBridge`); Advanced stays inline; pairing QR and approval stay focused dialogs | Pass (Robolectric; device check at CP9) |
| Conflict review | sheet `sync`, Back top-right | Fails; Back top-right | CP8: Settings page with top-left Back (tab banners keep the review sheet, same header); redesign deferred | Pass for hosting and Back; **release gate:** redesign and per-field fixture |
| Component gallery, Tracking playground, Synthetic Sync, Transport Lab | dev overlays/activities | n/a | keep (development-only) | Not a release route |
| OG Profile / Profile tab | tab | n/a | CP3: removed after parity proof (`formerProfileInventoryRemainsInSettingsWithTheSameHandlers`) | Done |

**Compact behavior to verify for every row:** list → page → nested detail and Back in the same order; font 1.0, 1.3, 1.5
and 2.0 fallbacks; rotation restoring the same page and nested route.

## 4.1 Profile (CP2)

- **Settings → Profile** is the first row of Settings, above Display (shell `leadSettings`). Its page has two groups:
  - **Journey:** a row summarizing name, start and goal; it opens **Journey & goal** as a nested detail (`sub = "journey"`)
    with top-left Back to Profile. The form uses `FormDraft`, `SaveGuard` and the leave guard. Same fields, the same
    default (start: saved, else today), the same accepted values (ISO dates, goal strictly after start; the name is not
    trimmed) and the same save (`saveSharedJourney`, a synchronized record). Invalid dates now show a field message
    instead of the former error dialog. The Stats goal entry opens the same `JourneyForm` (the Profile tab was retired in CP3);
    `GoalEditor` was removed (one implementation).
  - **This device:** the **synchronization device name**, the same setting as Settings → Synchronization → This device:
    read from the runtime's options and written by `TrackingSyncRuntime.nameDevice` through `SyncDeviceNameBridge`
    (loaded by name; the main source set cannot reference the runtime). Same validation (`cleanDeviceName`), the same
    700 ms autosave, and a pending name is saved when leaving. No second preference, no inheritance, no identity,
    pairing, registration or network change beyond the existing `nameDevice` behavior (which wakes an already running
    synchronization loop, exactly as the Synchronization screen does). Builds without the runtime show "Only in builds
    with synchronization".
- Tests: `ProfilePageTest` (order, nested editor beside the list, validation, exact save, default start, discard, device
  name autosave through the runtime validation, no-runtime explanation); visual `settings-profile-expanded-dark`,
  `settings-journey-expanded-light-linen` (candidates).

## 4.2 Profile tab retirement (CP3)

- The bottom bar is **Pump, Feeding, Stash, Stats**. `ProfileScreen` and the Settings → Comparison → OG Profile row are
  removed; the remaining shared editor lives in `SettingsDetail.kt`. Nothing the tab offered was lost: the frozen
  inventory (SETTINGS_MIGRATION.md §2) is reachable from Settings with the same handlers, and the parity test asserts
  every former handler and sheet against the source.
- **Upgrades and restored state:** the tab selection is instance state only (no stored preference). A saved selection of
  the retired ID `profile` (`RETIRED_DESTINATION_PROFILE`, never reused) renders and selects the first destination,
  Pump (`RetiredDestinationTest`). A fresh launch after an upgrade starts on Pump as before.
- Both build identities: the primary and GUI instrumentation suites navigate through Settings
  (`androidTest/.../SettingsNavigation.kt`: `openSettings`, `openSettingsRow`, `closeSettings`); the tests were
  rewritten to the new route rather than deleted. Synchronization has one route (Settings → Synchronization).

## 4.3 Storage durations and Savings assumptions (CP4)

- Both are shared pages (`StoragePage`, `SavingsPage`) on the form contract: `AppPage` with top-left Back, grouped
  fields, `FormDraft`, `SaveGuard`, leave guard, field errors instead of the former error dialog.
- **Same values and writes** as the former sheets (`storageActions`, `savingsActions`): fridge, freezer and deep-freezer
  days are whole numbers 1–3650 (keys `fridge`, `freezer`, `deepDays`); expiry alerts (`expiryAlerts`; turning them on
  asks for notification permission as before) then `reminders.restore`; the savings rate is a decimal 0–1,000,000
  stored as plain text under `savings`. No calculation changed: durations still apply to new bags only, and the
  savings formula is untouched. The savings helper (owner backlog) is deferred.
- **Deep freezer stays:** the inline switch in Settings → Stash is unchanged; the deep-freezer duration is always
  editable, with a note when the location is off. The storage row summary adds "Deep N d" when it is on.
- **Leave guard fix (shared):** inside Settings, `guardedLeave` now routes the page's own Back through the shell's
  guard, so a dirty page asks even when its close callback is the unguarded `done()` (found by
  `StorageSavingsPageTest.dirtyStorageAsksBeforeLeaving`). Journey was already guarded through `closeSub`.
- Tests: `StorageSavingsPageTest` (accepted values, exact saved values beside the list, dirty Back and dirty row
  switch, plain rate); the parity source check of the writes; visual `settings-storage-expanded-dark`,
  `settings-storage-compact-font15-dark`, `settings-savings-compact-light` (candidates).

## 4.4 My pumps and My formulas (CP5)

- **List:** `AppPage` with top-left Back; group "Active …" starting with a whole-row **Add new pump / formula**
  (`AddRow`), then compact `ItemRow`s: name and summary (type, brand, model / brand, variant) open the editor; **Edit**
  and **Archive** (Restore when archived; **Use** when a feeding editor is choosing a formula) sit on the right when the
  row has room at the current text size (≥ 300 dp × font scale), otherwise beneath the name. No card per item.
- **Archive consequence in context:** each group footer states it ("Archive hides a pump from new sessions; past
  sessions keep it, and you can restore it"; formulas: feedings keep their recorded names), and each archive action's
  spoken description repeats it. Archiving stays a reversible one-tap action, as before.
- **Editor:** a nested page. Inside Settings it is the page's nested detail (`sub = "add"` or `"edit:<id>"`), so Back
  goes editor → list → Settings, survives rotation, and sits beside the list on wide windows. Opened from a log
  editor ("Manage pumps / formulas") it is local saved state with its own Back handling (`ManagerNav`). Fields:
  pump type (connected choice), nickname (suggested until typed, as before), then **Optional details** shown directly
  under that header (brand, model, notes; formula brand, variant, notes); no show/hide toggle. Save is a full-width
  button; the leave guard asks only when something changed (the pump editor used to ask even when unchanged).
- **Same records and calls:** `savePumpProfile`, `archivePumpProfile`, `saveFormula`, `archiveFormula`,
  `deleteFormula` with the same field trimming; the formula delete keeps its confirmation text (now an `AppDialog`
  in a Danger zone). Test tags of rows and archive actions are unchanged.
- Tests: `ManagedItemsTest` (actions beside the name and the consequence, archive call, nested add with optional
  details and the exact saved record, dirty Back to the list not out of Settings, Use/validation/delete outside
  Settings, stacked actions at font 1.5); instrumentation tests updated to the new tags; visual
  `settings-pumps-expanded-dark`, `settings-pump-editor-expanded-light`, `settings-pumps-compact-font15-dark`,
  `settings-formulas-compact-light-mosaic`; gallery shows `AddRow` and `ItemRow` (`gallery-dark` and
  `gallery-full-light-teal-mono-mosaic` re-recorded after review).

## 4.5 Backup & restore, Privacy & About, Share (CP6)

- **Backup & restore:** group "Back up and restore" with two emphasized filled buttons, **Import backup** and
  **Export backup** (side by side when the window is ≥ 600 dp, stacked otherwise), and a footer saying what each does;
  group "Other formats" with outlined **Export compatible .pumping (legacy, unencrypted)** and **Export session
  history (CSV)**. Busy and status use `AppProgress` and `StatusBanner`. The entry points are `BackupActions`; the
  launchers, file names, import previews, Merge/Replace choice, safety backup before Replace, confirmations,
  legacy-export warning and status texts are unchanged (`BackupControls`). No delete-all action.
- **Privacy & About:** the read-only shell page `AboutPage` (no Save; top-left Back on one pane), with the same
  privacy and file statements, plus the version. The sentence "Independent implementation with original artwork.
  No affiliation with the screenshot reference application." was removed: it is not a license, attribution or legal
  notice (no third-party artwork or assets; the legal documents do not reference it; the legal documents stay in
  Terms & Privacy). Developer/story section remains a future option.
- **Share:** the shared text ends with `https://github.com/killermelon1458/pumping-tracker/releases/latest`, the stable
  latest-release page of the official public repository. Verified 2026-12-19: the repository is public and the URL
  redirects to the latest public, non-prerelease release (v1.5.5). No development or GUI build is advertised.
- **Unchanged and checked:** Diagnostics (shell page, `ObservabilityControls`), Component gallery, Tracking playground,
  Synthetic Sync and Transport Lab keep their development-only placement (Settings → Development) and isolation
  (`LabThemeTest`, route parity).
- Tests: `AboutBackupShareTest` (action order and grouping, callbacks, busy disables all, status shown, unchanged
  confirmation and safety-backup source, About read-only with top-left Back and no affiliation text, share URL);
  parity (About as a page); instrumentation labels updated ("Import backup"); visual
  `settings-backup-expanded-dark`, `settings-backup-compact-font15-light`, `settings-about-compact-light`.

## 4.6 Terms & Privacy reader and consent entry (CP7)

- **Reader:** one implementation, `LegalReader` (`legal/LegalReader.kt`), used by Settings → Terms & Privacy
  (`LegalPage`) and by `LegalDocumentsActivity` (documents opened from the remote authorization dialog). Wide: the
  page owns both Settings panes, the document chooser (Terms of Service, Privacy Policy, Consumer Health Data Privacy
  Policy) on the left with the shown document marked, the document on the right; one tap switches documents; Back
  (top-left button or system) returns to the Settings list. Compact: chooser → reader with top-left Back. The selected
  document is the page's nested route (restored after rotation). Document text is the unchanged asset, selectable.
- **Download:** the save-a-copy action is labelled **Download** (top bar of the reader). Same export: a
  `text/markdown` document with the asset's file name and exact bytes; "Copy saved." / "Could not save the copy."
  shown as a status banner.
- **Consent entry** (synchronization builds only): group "Remote synchronization" shows the existing grant for the
  selected relay origin ("Accepted for …", "Not accepted", or "Not available in this build" in builds that cannot
  grant) and a **Review and accept…** button. The button opens `TrackingSynchronizationActivity` in a new
  authorize-only mode that shows **only** the existing `RemoteAuthorizationDialog` (same disclosures, document links,
  three explicit switches, development-only gating) and calls the existing `runtime.authorizeRemote` grant. No new
  store, checkbox or grant mechanism; no legal text change. In this mode the activity does not take the foreground
  synchronization pass. Accepting records the grant only; it does not turn on Remote, register, pair or contact the
  relay. If Remote was already turned on and waiting for authorization, accepting resumes it exactly as the existing
  updated-terms prompt does, and both the page and the dialog say so first. "Not now" and dismissing change nothing.
  Reading and downloading never authorize anything. The startup/upgrade prompt, Remote toggle onboarding, pause,
  delete and migration flows are unchanged.
- Tests: `LegalReaderTest` (wide two panes and exact contents of all three documents, quick switch, Download label,
  top-left Back to the Settings list, system Back, compact chooser → reader → chooser → list, browsing never opens
  the authorization, the entry opens only the review intent, unavailable and waiting states, a source check that
  authorize-only reuses the dialog and grant and calls nothing else); `RemoteAuthorizationDeviceTest` updated
  (Download, top-left Back, layout-independent); visual `settings-legal-expanded-dark`,
  `settings-legal-chooser-compact-dark`, `settings-legal-reader-compact-light`.

## 4.7 Synchronization and Conflict review (CP8)

- **Synchronization** is a Settings page. The screen is the runtime's own composable, `SyncSettingsScreen`,
  extracted unchanged from `TrackingSynchronizationActivity`. It is the refreshed hierarchy the owner provisionally
  liked, kept as it is. Settings hosts it through `SyncSettingsBridge` (the main source set cannot reference the
  runtime). Every button, status, disclosure, authorization request, confirmation and destructive dialog is the same
  code, calling the same runtime functions:
  - **Wide windows:** the page sits beside the Settings list.
  - **Compact:** the page has a top-left Back.
  - **Nested parts:** Advanced stays an inline expansion. The pairing QR screen, the scanner, pairing approval, the
    authorization dialog and the confirmations stay focused full-screen dialogs or activities, as before.
  - **Entry points:** the tab sync controls also open Settings → Synchronization, the one destination.
  - **What the activity keeps:** the startup/upgrade prompt (`requiredRemoteUpdate`), the Terms & Privacy
    authorize-only mode (CP7) and direct launches (tests).
- **Lifecycle duties kept from the activity.** Each is done by the bridge or the shared screen:
  - The screen takes its foreground synchronization pass while started (its own owner, as the activity did).
  - A typed device name is saved when the user leaves the page, as on activity stop.
  - When the user leaves the page (another row, Back, closing Settings, or the activity finishing; not rotation or a
    layout change), a displayed pairing invitation is cancelled and the next visit starts with fresh pairing state, as
    a new activity would.
  - No engine, transport, pairing, pause, grant or consent behavior changed.
- **Progress (truthful only):** while the runtime reports a transfer (`status.transferring`), the status card shows an
  **indeterminate** bar ("Syncing, progress not known") above the existing text: "Syncing changes now…", and the counts
  of changes not yet confirmed or held by the relay. The runtime reports no transfer size or share done, so no
  percentage is shown. Determinate progress needs engine/protocol work and is deferred as **GUI-SYNC-PROGRESS**
  (`NEXT_PROTOTYPE_BACKLOG.md`).
- **Superseded by followup 21:** Conflict review is now a list and detail that owns both panes, as Legal does ([CONFLICT_REVIEW.md](CONFLICT_REVIEW.md)). The notes below describe 1.6.38-gui.
- **Conflict review** is a Settings page with a top-left Back. The two-pane page has no Back; system Back follows the
  shell. The tab conflict banners still open the review sheet with its record focus, now with the same top-left
  header. A correction started from the Settings page opens the existing record editor and returns to the page.
  - The review content is unchanged. Its substantive redesign and the per-field synthetic conflict fixture are deferred:
    **release gate**.
- Tests:
  - `SyncSettingsHostingTest` (6). It renders the real screen in the Robolectric sandbox with synchronization off and
    no network, and covers:
    - the real screen beside the list on wide windows, and opening it enables nothing;
    - compact top-left Back;
    - leaving the page resets the pairing state, while re-choosing the page keeps it;
    - Conflict review beside the list, and Back closes Settings;
    - compact Conflict review top-left Back, with no top-right "Back";
    - a source check: one screen implementation, the activity modes unchanged, no consent/configure call in the
      bridge, and an indeterminate-only bar.
  - `SyncPresentationTest` still passes on the activity.
  - `TrackingInterfaceUiTest` was updated for the page.
  - Visual references: `settings-sync-expanded-dark`, `settings-sync-compact-light`, `settings-conflicts-compact-dark`.

## 4.8 Remaining adaptive defects: release gates (PT-0040 verified on devices in 1.6.38-gui)

| Route | Remaining | Classification |
|---|---|---|
| Pumping reminders, Feeding reminders, Pump parts reminder | Hosted in the detail pane (CP1) but keep their legacy chrome (Cancel · title · Save at the top, no top-left Back); redesign deferred to the dedicated reminder refresh | **Release gate** |
| Conflict review | Content and visual design unchanged; per-field synthetic conflict fixture/workshop pending | **Release gate** |
| Backup import/replace dialogs | Earlier dialog styling (behavior intentionally unchanged) | **Release gate** (visual consistency) |
| Two-pane page titles without a Back icon | Title row sits slightly higher than the Settings list title | **Release gate** (polish) |
| All CP1–CP8 routes | Qualified on devices in 1.6.38-gui (CP9): Tab S6 portrait and landscape at 1.0/1.3/1.5; S21 portrait 1.0–2.0 and landscape 1.0; S7 (API 26) portrait 1.0/1.3 and landscape 1.0. Synchronization page not exercised on the owner tablet. | Owner acceptance on the tablet |
| Phone landscape at font 1.3 or larger | Not exercised on a phone (the S21 kept portrait under automation); exercised on the tablet | Verify when convenient |

**Owner review of 1.6.38-gui (2026-12-19, d5fdf10):**
- **Provisionally accepted:** the production Settings migration, including adaptive landscape behaviour and the
  retirement of OG Profile. Owner acceptance of PT-0040 is provisional; the release gates above remain.
- **New defect:** PT-0042, Terms & Privacy Authorization label wrapping when a grant is present.
- **Development screens:** they are not two-pane, which is accepted for now and is not a release gate (DEV-BACK).
- **Polish items:** recorded in NEXT_PROTOTYPE_BACKLOG.md ("Owner review of 1.6.38-gui").

## 5. Deferred, with owner approval to defer (not release-cleared by deferral)

- **Reminders** (pumping, feeding, pump parts): substantive redesign deferred to a dedicated reminder refresh; only
  hosting fixes now; no scheduling or notification change.
- **Stash workshop**, including the Deep freezer discovery question (the switch stays in Settings → Storage).
- **Conflict review redesign** and the comprehensive per-field synthetic conflict fixture.
- **Savings cost-derivation helper.**
- **Real synchronization qualification** (live relay, paired devices) and **PT-0032**, PT-0030, PT-0031, PT-0033, PT-0034.
- **Technical, legal and F-Droid release gates**, main integration and release.
