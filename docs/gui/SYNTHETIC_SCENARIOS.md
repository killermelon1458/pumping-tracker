# Synthetic owner testing scenarios (followup 18)

Status: **CP0 design and inventory** (2026-12-19). This document records the plan, the inventory it rests on and the
coverage matrices. Later checkpoints update the Status column and add the owner guide (§8).

**Goal:** reusable synthetic data that the owner can open in the **real** Pump, Feeding, Stash, Stats, equipment and
Settings screens, real conflict reviews produced by the **real** synchronization engine, and a reproducible two-peer
conflict exercise.

**Superseded in part (owner policy, 2026-12-21, followup 19):** the development app is a disposable test environment, so
owner testing no longer needs this extra isolation. Ordinary importable backups are now the default route
([OWNER_TEST_FIXTURES.md](OWNER_TEST_FIXTURES.md)). The scenarios below stay available, unchanged, as optional debug
tools. Statements here that importing into the normal development install is never offered describe the followup 18
design, not current policy.

**Not in scope:**
- Settings polish, the logging redesign, the conflict-review redesign and engine fixes.
- Reminder/notification/scheduling scenarios.
- Hosted relay contact.

## 1. Source inventory (dev/gui at 9ecdc1c; schema 9; native backup version 7)

### 1.1 Synchronized record tables (`SyncRows.tables`, parent-before-child order)

| Table | Kind | Fields (bookkeeping fields `created`/`updated`/`revision` are ignored when comparing versions) |
|---|---|---|
| `pump_profiles` | equipment | type (STATIONARY, MOBILE_OR_WEARABLE, MANUAL, OTHER), nickname (unique, case-insensitive), customType (OTHER only), brand, model, notes, archived |
| `formula_profiles` | equipment | name, brand, variant, notes, archived |
| `sessions` | pump record | start, end, activeSeconds, volume, left/right (optional split), notes, mode, breastfedBefore (YES/NO/UNKNOWN), pumpProfileId (RESTRICT), powerStatus (NORMAL/POWER/UNKNOWN), elapsedKnown |
| `session_phases` | power-pump routine | sessionId (CASCADE), position (unique per session), kind PUMP/REST, seconds; boundaries derived from the parent start |
| `bags` | stash | number, stored, initial, location Fridge/Freezer/Deep Freezer, expires, notes, sourceSession (SET NULL), originId |
| `movements` | stash ledger | bagId, time, kind ADD/TRANSFER/RETURN/CORRECTION/Feeding/Donation/Other/Discard, delta, notes, oldLocation/newLocation |
| `feedings` | feed record | start, end?, total, source UNKNOWN/BREAST_MILK/FORMULA/MIXED, breastMilk?, formula?, formulaProfileId (SET NULL), formulaName, notes, breastfeeding, breastfeedingVolume? |
| `feeding_withdrawals` | feed ↔ stash link | feeding, bag and movement IDs plus immutable snapshots (record IDs, bag number, feeding start), amount, time, reversal fields |
| `legacy_records` | iOS import remnants | kind, id, payload |
| `deletions` | tombstones | kind, id |
| `shared_journey` | Profile journey | name, start, end (goal dates) |
| `sync_*` (corrections, aliases, imports, reviews, decisions) | engine bookkeeping | written only by resolutions, imports and reviews |

**Device-local, never synchronized:** settings in DataStore. These are units, clock, appearance, storage durations
(fridge/freezer/deep days), the deep-freezer switch, reminder intervals and state, pump/feeding reference, savings
cost, time-picker style and editor layouts. Some of them shape what records look like (units, durations, savings,
deep freezer, picker style), so the fixtures set them in the scenario's own store.

### 1.2 Write paths the fixtures use (real domain, no hand-written rows)

- **Equipment:** `Repository.savePumpProfile`/`archivePumpProfile`; `saveFormula`/`archiveFormula`.
- **Pump records:** `saveSession(session, allocations, phases)`. Validation runs on every write: phases, split, volumes and linked bag allocations.
- **Stash:** `addBag`, `useBag` (Feeding/Donation/Other/Discard, partial amounts), `transfer` (location change).
- **Feeds:** `saveFeeding(feeding, withdrawalRequests)`, which creates the withdrawal, movement and snapshot together.
- **Deletions:** `deletionPlan`/`delete`, which write tombstones and handle linked records.
- **Journey:** `saveSharedJourney`. **Backup:** `Backup(repo, settings).export`/`import` (native v7) and `LegacyBackup` (`.pumping`).

### 1.3 What already exists, and what each is

| Existing asset | What it is | Use here |
|---|---|---|
| **Tracking playground** (`src/guiLab`, Settings → Development) | The **real** Pump and Feeding composables over **process-local demo state** with simulated actions. No Room, engine, reminders or backup. | Not a scenario host. It stays a design preview, and the scenarios never call it "real data". |
| **Component gallery** | Components only | Unchanged |
| **Pumping Synthetic Sync** (`src/securePreview`, `SecurePreviewActivity`) | A **real** `SyncEngine` and E2EE transport over its own Room file (`noBackupFiles/secure-preview/<slot>.db`), its own identity alias and dataset. LAN, plus an optional ARQS relay. Its own lab UI, not the tracking screens. | CP3 transport path (LAN only; the relay must stay off) |
| `SecurePreviewDeviceTest.twoDeviceFixture` | Instrumented two-device harness over USB pairing cards and real TCP, using the preview slots | CP3 executed two-device path |
| `SyncEngineTest` helpers (`pair`, `exchange`, `routine`, `mergeAfterSeparation`) | Two real `Repository` replicas in one process, groups delivered with `receive` | CP2 and CP3 generation pattern |
| `SyntheticTestApplication` (androidTest) | In-memory database and temporary preferences, but it runs inside the installed package | Automated tests only |
| `HistoricalBackupFixture`, `synthetic_fixture.pumping` | Legacy/iOS compatibility fixtures | Backup round-trip reference |

### 1.4 Real conflicts (`SyncEngine.reconcile`, `SemanticConflicts.detect`, imports)

| Kind / summary | Produced when | Resolution handlers (real) |
|---|---|---|
| `STRUCTURAL` "Competing changes need review" | Two concurrent heads for the same row with different semantic values (any synchronized table) | `selectVersion(group)` writes the **whole** chosen group; `manual` (edit record) for sessions and feedings |
| `DELETE_EDIT` | One concurrent head deletes the row, the other edits it | `selectVersion` |
| `RESOLUTION` | Two peers record different decisions for the same conflict | `selectVersion` |
| `STRUCTURAL` "Competing power-pump routines" | Concurrent phase groups for one parent session. Also fires for **identical** fresh baselines after separation and Merge: **PT-0032 false conflict** | `selectVersion` (full group) |
| `STRUCTURAL` "Backup versions need review" / `DELETE_EDIT` "Backup restoration needs review" | Importing a backup whose rows compete with shared history, or restoring deleted rows | `selectVersion` (retain-current or accept-backup) |
| `SEMANTIC` pump: "Possible duplicate pumps", "Pump times overlap" (nominal variant) | Two **distinct** session IDs starting within 2 min with similar duration/volume, or overlapping by ≥1 min | `keepBoth`, `mergeDuplicateSessions(survivor)`, edit |
| `SEMANTIC` feeds: "Possible duplicate feeds", "Feeding times overlap" | Same rule for feedings | `keepBoth`, `mergeDuplicateFeedings`, edit |
| `SEMANTIC` stash: "Possible duplicate Stash withdrawals", "Bags share a numerical label", "Possible duplicate bags" | Equal withdrawals within 1 min; same bag number; similar bags | `keepBoth`, `correctWithdrawal` (amount, source bag, duplicate), bag correction, `mergeDuplicateBags` |
| `ALLOCATION` "Linked bags exceed measured pump output" | Concurrent allocations from one session exceed its volume | Edit the pump or bags (keep-both refused) |
| `INVENTORY` "Bag #n inventory needs reconciliation" | A bag's merged ledger is invalid (for example, concurrent withdrawals overdraw it); bags held | `correctWithdrawal`; `keepBoth` only if the ledger validates |

**What the matrices assume:**
- **Semantic candidates need no network.** They are recomputed on every audit from the local projection, so
  overlapping records entered on one device also raise them.
- **The CP1 baseline must avoid them deliberately** (gaps over 2 min, no shared bag numbers, no near-duplicates).
  Its tests assert zero conflicts.
- **Settings tables never conflict** (not synchronized).
- **Shared journey and equipment** conflict only as STRUCTURAL same-row edits.
- **Phase rows** conflict as routines (whole group), never as single fields.

## 2. Isolation design: the scenario host (decision)

**Constraint:** production screens read application singletons. `PumpViewModel` uses `app.repository`,
`app.settings`, `app.reminders` and `app.feedingReminders`. `Root` reaches the synchronization runtime through
reflection bridges, and reminders schedule package-wide alarms. Pointing the normal process at other files would risk
the real records.

**Decision: a developer-only scenario host in a separate Android process.**
- **Process and activity:**
  - `ScenarioActivity` is declared with `android:process=":scenario"`, in the GUI debug identity only, from a
    `src/guiScenario` manifest.
  - Separate process means separate `PumpingApp` singletons: database, settings, reminders, observability and the sync
    status store.
- **Store selection:**
  - `PumpingApp` asks a scenario hook (real in `src/guiScenario`, a stub returning null in `src/noGuiScenario`, the
    same pattern as `designLabAvailable`). The scenario code is deliberately **not** in `src/guiLab`: the design lab's
    sources must reach nothing real (`LabThemeTest`), while scenarios use real stores.
  - In the scenario process it selects stores under `noBackupFiles/scenarios/<scenario>/`:
    - Room file(s);
    - an isolated preferences DataStore (the store already accepts one);
    - an observability context redirected to that folder.
  - The scenario process never opens `pumping.db`, `pumping_settings`, the sync runtime stores, identity or keys.
- **Release and other builds:** they compile the stub, so the scenario path cannot run in a normal or release APK.
  Tests check this (§6).
- **Reminders:** inert in that process. They compute state in the scenario store, but never set an alarm, post or
  cancel a notification, or create channels.
- **Synchronization runtime:** in scenario mode the bridges that would start it (synchronization page, consent,
  device name) return "unavailable". The Settings sync row shows only Conflict review, which uses the scenario
  database's real engine and handlers. Development-tool rows (other activities in the main process) are hidden.
- **What the owner sees:**
  - The activity hosts the **real `PumpingRoot`** under a persistent "Synthetic scenario · <name>" banner with
    **Reset** and **Exit**.
  - **Exit** finishes and ends the scenario process, so every entry starts clean and nothing stays bound.
  - **Reset** deletes the scenario folder and regenerates it, before any store is opened.
- **Entry:** Settings → Development → **Synthetic scenarios** (main process) lists the scenarios. No launcher icon.
- **Generation:**
  - Inside the scenario process, deterministic, through the real repository APIs (§1.2).
  - Conflict scenarios use a second replica database in the same folder, paired and exchanged with the real engine
    (`adoptDataset`, `groups`, `receive`). Conflicts are therefore real engine output in the hosted database.
- **Not used, and why:**
  - **Importing into the normal install:** it would replace or merge real records. It is never offered.
  - **A separate app identity:** not needed, given process isolation; no owner decision is required.
  - **Instrumentation hosting:** it is not owner-friendly, and it runs inside the package's main stores.
  - **The tracking playground:** it is a mock.

**Residual risks, each with a test or a check:**
- Package-wide resources (alarms, notification channels, shared preferences) are reached only through guarded paths.
- A device check compares the real files' checksums and modification times before and after a scenario session.

### 2.1 Implementation (CP1)

| Part | Where | Notes |
|---|---|---|
| Store contract | `app/pumping/ScenarioStores.kt` (main) | `PumpingApp.scenario` is decided first in `onCreate`. When non-null, `db`, `settings` and observability use the scenario's files, and reminders and feeding reminders are built with `systemEffects = false`. |
| Hook | `src/guiScenario/.../scenario/ScenarioHook.kt`; stub in `src/noGuiScenario` | Returns stores only when the process name ends in `:scenario`. Folder: `noBackupFiles/scenarios/<id>/` (`tracking.db`, `settings.preferences_pb`, `ready.json`, and `nobackup/` for journals). Shared preferences are prefixed `scenario-<id>-`. |
| Inert reminders | `Reminders(context, systemEffects)`, `FeedingReminders(context, systemEffects)` | With effects off, state is still computed in the scenario's own settings. Channels, alarms (including cancelling) and notifications are never touched. |
| Bridges | `syncSettingsPageSource`, `syncDeviceNameSource`, `syncConsentSource`, `developmentLaunchers`; Root | Each returns "unavailable" in the scenario process. Root hides the sync runtime rows and the playground and gallery; Conflict review remains. |
| Chooser | `ScenarioChooserActivity` (normal process) | Settings → Development → **Pumping Synthetic Scenarios**. Lists the scenarios with Open and Reset. Before selecting a scenario or deleting its folder, it stops the package's own `:scenario` process. |
| Host | `ScenarioActivity` (`android:process=":scenario"`) | The real `PumpingRoot` under the scenario banner. The scenario is prepared once (marker `ready.json`). **Reset** returns to the chooser, which deletes and reopens it. **Exit** (or Back at the top level) finishes and ends the process. |
| Manifest | `src/guiScenario/AndroidManifest.xml` | Added only to the GUI debug variant (`addStaticManifestFile`) |

**Anchor:** day 0 is **yesterday** at preparation time, so every record is in the past. The anchor is recorded in
`ready.json` and shown in the chooser. Reset regenerates against the current date.

**Known cosmetic limitation:** inside a scenario, the shell still applies its own status-bar inset below the
banner, so a gap about the height of the status bar separates the banner from the header (seen on the S21).

**Interrupted preparation:** a scenario stopped while being prepared shows "Preparing this scenario failed" the next
time it opens. Reset starts it again.

## 3. CP1 full tracking dataset (baseline): coverage matrix

**Determinism:**
- fixed seed and fixed IDs (`fixture-v1-…`);
- an anchor date, by default "relative to today" (day 0 = local today), with an optional fixed anchor for tests;
- fixed local times per day.

**Contents:**
- about 6 weeks of history: dense days (5–6 pumps, 8 feeds) and sparse days (0–1 records);
- no thousands of records.

| Feature | Fixture content |
|---|---|
| Units and goals | Scenario settings: entry/display units (mL on one preset, oz on another), 12/24 h, a journey name and goal dates spanning the history |
| Equipment | 4 pump types (one Other/Custom with a custom type), one **archived** pump still referenced by old sessions; 3 formulas, one archived but referenced |
| Pump sessions | timed and manual; left/right split; total only; zero-volume; notes; breastfedBefore yes/no/unknown; nominal timing (`elapsedKnown=false`); spans across midnight; profile-linked and unlinked |
| Power pumping | Routines with PUMP/REST phases (2 and 3 rounds), one with `powerStatus=POWER` and no phases (summary only) |
| Stash | bags in Fridge, Freezer and Deep Freezer; allocations from a session (linked) and standalone; transfers (fridge→freezer); partial withdrawals of each reason (Feeding/Donation/Other/Discard); an emptied bag; expired and near-expiry bags |
| Feeds | every source (unknown, breast milk, formula, mixed); with and without end; breastfeeding only; breastfeeding plus bottle with a measured volume; formula by profile and by name; feeds drawing from a bag (withdrawal link), including a two-bag feed |
| Deletion | one deleted session and one deleted feed (tombstones present; nothing visible) |
| Statistics and savings | savings cost set; enough daily totals for day/week charts; empty and zero days |
| Backup | Export from the scenario and re-import into a fresh scenario: identical counts, totals and links |

**Expected values** (counts, per-day totals in mL, bag balances, links) are computed by the generator and asserted by
tests and in the guide.

## 4. CP2 conflict scenarios: coverage matrix

Each scenario starts from a small baseline subset. Replica A (hosted) and replica B (side file) are paired with the
real engine and exchange the baseline. Both then make offline edits, and the groups are exchanged. Conflicts are
whatever the engine produces; each scenario asserts the expected kind, summary and affected IDs.

| # | Scenario | Engine result | Owner actions to try |
|---|---|---|---|
| C1 | Same pump session, different volume/notes/profile | STRUCTURAL | choose A or B; edit manually; leave undecided |
| C2 | Same session: A edits, B deletes | DELETE_EDIT | keep the edit or keep the deletion |
| C3 | Same feed: different source/amount/formula | STRUCTURAL | choose version; edit |
| C4 | Pump profile renamed and archived differently | STRUCTURAL | choose version |
| C5 | Formula profile edited on both peers | STRUCTURAL | choose version |
| C6 | Session time/end/duration changed on both | STRUCTURAL | choose version; check the daily totals afterwards |
| C7 | Power routine: different phase durations or order on each peer | STRUCTURAL "Competing power-pump routines" | choose a full routine (affects the parent session) |
| C8 | Bag withdrawn concurrently beyond its balance | INVENTORY (bag held) | correct an allocation; keep both refused |
| C9 | Concurrent allocations from one session exceed its volume | ALLOCATION | edit the pump or bags |
| C10 | Distinct pumps entered on both peers at the same time | SEMANTIC duplicate/overlap | keep both; merge (survivor chosen); linked bags move |
| C11 | Distinct feeds overlapping | SEMANTIC | keep both; merge |
| C12 | Same bag number on both peers | SEMANTIC bag label | correct the label; merge |
| C13 | Shared journey goal changed on both | STRUCTURAL | choose version |
| C14 | Each peer resolves C1 differently | RESOLUTION | choose the final resolution |
| R1 | **Control:** identical edits on both peers | no conflict | none (shows equal values merge silently) |
| R2 | **Control:** independent records (distinct IDs, different times) | no conflict | none |
| R3 | **Regression, not a legitimate conflict:** PT-0032 identical routine baselines after separation and Merge | STRUCTURAL "Competing power-pump routines" (false) | labelled known defect; choosing either restores the same routine |

**Plan constraints:**
- Exact handler coverage, stale-choice checks and restart persistence are verified in CP2.
- Fields not listed are covered by C1/C3-style same-row conflicts (one field difference is enough; the engine
  compares whole rows).
- Any review that renders poorly is reported against the existing defects (PT-0028 routine detail) and is **not**
  fixed here.

### 4.1 Implementation and results (CP2)

**Implementation:**
- `ConflictScenarios` (src/guiScenario) has six sets, each a separate scenario in the chooser:

  | Set | Codes |
  |---|---|
  | `conflicts-records` | C1–C6, C13, controls R1 and R2 |
  | `conflicts-routine` | C7 |
  | `conflicts-stash` | C8, C9, C12, and C15: a duplicate withdrawal, same bag and amount, 20 s apart |
  | `conflicts-duplicates` | C10, C11 |
  | `conflicts-resolution` | C14 |
  | `control-pt0032` | R3 |

- **Replicas:**
  - Replica B is `peer.db` in the scenario folder, opened like the application database (sync triggers on creation).
  - Pairing uses `adoptDataset`; exchange delivers every group both ways, twice, through `SyncEngine.receive`.
- **Truthfulness:** nothing writes a conflict row; every review is engine output. Neither replica has a network identity.
- **Order effect in the Stash set:** offline bag creation on both devices also gives the C9 allocation bags equal
  numbers, so additional "Bags share a numerical label" reviews appear beside C12. That is genuine engine behaviour.

**Tests:** `ConflictScenariosTest`, API 26 and 35.
- Every set yields its expected kind, summary and record on **both** replicas.
- The controls raise nothing.
- Select version converges and persists after reopening replica B.
- Delete/edit keeps the chosen edit.
- INVENTORY and ALLOCATION hold bags and refuse Keep both.
- `correctWithdrawal` releases the overdrawn bag without changing intake.
- Merging duplicate pumps moves the linked bag; Keep both resolves the feeds.
- The routine set and PT-0032 produce routine reviews; PT-0032's competing baselines are byte-identical.
- Preparation is repeatable.

**Device (S21):**
- `conflicts-records` showed "7 unresolved conflicts".
- The edit/delete review was resolved in the real review UI ("Use recorded version 1" → Confirm), leaving 6.
- After Exit and reopening (a new process), 6 remained.
- `control-pt0032` showed one "Competing power-pump routines" review.

**Findings (existing defects, not fixed):**
- **PT-0028:** the cards identify neither record nor difference until expanded, and routine versions show no phase
  detail.
- **PT-0032:** reproduced as intended.

## 5. CP3 two-peer synchronization

### 5.1 What ran (2026-12-19)

| Exercise | Real engine | Real transport | Result |
|---|---|---|---|
| **In-process two-peer qualification** (`TwoPeerExerciseTest`, API 26 and 35) | yes, two persisted replicas with distinct replica identities | **no**: groups delivered in process | **Passed** (details below) |
| **Synthetic Sync lab, LAN harness** (`tools/experiments/secure_preview_lan.py`, retargeted to the GUI package in a scratch copy), S7 → S21 | yes, the lab's own stores, keystore alias and fixed dataset | **yes**: real E2EE pairing (artifacts moved over USB), then an encrypted operation over WLAN IPv4 TCP. **No relay.** | **Passed**: "encrypted operation, receipt and process-restart persistence" |
| Same harness, S21 → S7 | yes | attempted | **Failed**: the sender found no route from the S7's route card. Not diagnosed. |
| Same harness, `--backlog` (multi-batch Pumping, Feeding and Stash changes), S7 → S21 | yes | attempted twice | **Failed both times**: "Expected completed authenticated reconciliation" within 90 s. WLAN pings were 180–325 ms at the time. Whether this predates this work is unknown: there was no baseline run, and this work does not touch the lab or transport. |

**In-process qualification, step by step:**
1. Two persisted replicas with distinct replica identities share the full CP1 history.
2. They diverge offline: a pump edit on both, an edit against a deletion, different power routines, a bag overdrawn by
   two feeds, and a duplicate pump.
3. They exchange through `SyncEngine.receive`, producing exactly **5** reviews, identical on both replicas.
4. All five are resolved on device A only, with select version (×3), correct withdrawal and merge duplicates.
5. Three further exchanges follow. Both replicas then have **no** reviews and identical records; the outcomes are
   exact, intake is preserved and the bag is balanced.
6. Device B is reopened from its file and exchanged again. It is still identical, and no review returns.

**The scenario host itself has no transport by design:** its stores are not the synchronization runtime's. Conflict
scenarios therefore pair two replicas in one process, and their reviews are real engine output (§4.1). Exchanging
scenario records between physical devices would need a disposable synchronization identity per device, which was not
built (out of scope).

### 5.2 Owner steps for a real two-device check (test phones only)

Use two **test** phones with the GUI build, never a household install.
1. On both: Settings → Development → **Pumping Synthetic Sync**. It is a separate lab with its own invented records,
   identity and store.
2. Open **Connection options** on both. The mode must read **LAN/IP only** and "ARQS HTTPS relay · disabled". Do not
   enter a relay origin.
3. Phone A: **Show invitation QR**. Phone B: **Scan pairing QR**. Show B's response to A and scan it. Compare the
   fingerprints.
4. On one phone, **Add synthetic session** (or **Add synthetic feed and stash**). On the other, **Sync now**. The record
   arrives over Wi-Fi.
5. Optional: restart the receiving phone's app; the record remains.

Conflict review itself is practised in **Settings → Development → Pumping Synthetic Scenarios** (§4.1), on one device.

## 6. Safety checks (planned tests)

- **Boundary:**
  - no scenario classes in primary debug or any release variant;
  - the scenario manifest entry is absent there.
- **Isolation:**
  - in scenario mode the database, settings and observability paths are under `scenarios/`;
  - the bridges return unavailable;
  - reminders are inert.
- **Device:** checksums and modification times of the real database, preferences and sync files are unchanged after
  entering a scenario, editing, resolving and exiting.
- **Determinism:** generating twice gives the same IDs and values; reset restores them.
- **Network:** no socket is opened in the scenario process (no runtime, no transport).

## 7. Status

| CP | Status |
|---|---|
| 0 | This document; owner 1.6.38 review recorded in the backlog and standards |
| 1 | Scenario host, chooser, inert reminders and the full dataset (`full-ml`, `full-oz`); tests `FullTrackingDatasetTest`, `ScenarioIsolationTest`, `ScenarioBoundaryTest` |
| 2 | Six conflict sets on real engine output (§4.1); `ConflictScenariosTest` |
| 3 | `TwoPeerExerciseTest` passed. LAN harness: S7 → S21 passed; the reverse direction and backlog mode failed (§5.1) |
| 4 | Qualified 1.6.40-gui (67) on the S21 (API 34) and S7 (API 26): upgrade byte-identical; chooser through Settings; full history prepared from scratch; conflict sets as expected; ordinary store bytes and alarms unchanged after four scenarios. Release boundary: only the stub in release and primary builds. 1.6.39-gui (66) superseded by PT-0044 (interrupted preparation), fixed |

## 8. Owner guide

Synthetic scenarios let you try every page with realistic invented records, including real conflict reviews,
without touching your own records. They exist only in the **Pumping GUI** development build (from 1.6.39-gui). The
ordinary development build and every release build contain none of them.

### 8.1 Opening and leaving

1. **Open the chooser:** Settings → **Development** → **Pumping Synthetic Scenarios**.
2. **Choose a scenario and tap Open.** The app starts in a separate store.
   - **The first open prepares the records.** "Preparing synthetic records…" takes about a minute on a recent phone
     and about 3 minutes for the full history on an Android 8 phone.
   - Leaving during preparation is safe: the next Open starts it again.
   - A banner at the top reads **"Synthetic scenario · <name>"** while you are in it.
   - **Your records are not shown or changed.** Reminders and notifications stay off. Synchronization is off.
   - The Development section is hidden.
3. **Use the app normally.** Your changes stay in that scenario, also after you leave.
4. **Tap Exit in the banner** to return to the chooser. The scenario process ends.
5. **Tap Reset** (in the banner, or on a scenario's card) to prepare that scenario afresh and open it.

### 8.2 The scenarios

| Scenario | What to look at |
|---|---|
| **Full tracking history · mL, 24-hour** | Six weeks of pumps (every pump type, split left/right, power sessions with phases, a midnight crossing), feeds of every source, Stash bags in fridge, freezer and deep freezer, partial withdrawals, transfers, expired and archived items, and a few empty days. Good for Pump history, Feeding, Stash and every Stats period. |
| **Full tracking history · oz, 12-hour** | The same history shown in oz and 12-hour time. The stored amounts are identical. |
| **Conflicts · records and equipment** | Seven reviews: competing edits to a pump record, a feed, pump times, a saved pump, a formula and the journey goal, and an edit against a deletion. Two edits that agree raise no review. |
| **Conflicts · power-pump routine** | Two devices changed the same power session's phases. |
| **Conflicts · Stash** | A bag overdrawn by two devices. A bag both devices allocated. Bags sharing a number. A withdrawal recorded twice. The held bags show why they are held, and Keep both is refused where it would be wrong. |
| **Possible duplicates · pumps and feeds** | The same pump (one with a linked bag) and the same feed logged on two devices. Try Merge and Keep both. |
| **Conflicts · competing resolutions** | Each device resolved the same review differently. |
| **Known defect PT-0032 (false conflict)** | A routine review that should **not** appear: both versions are identical. It is kept so the defect can be seen and later verified. |

### 8.3 Practising conflict review

1. Open a conflict scenario. The Pump header shows **"N unresolved conflicts"**. Tap it, then **Review**.
2. Open a review, choose a version (or Merge, Keep both, or Correct), and confirm.
3. Exit and reopen the scenario: the count stays reduced. Reset brings every review back.

**Expect these known issues:**
- **PT-0028:** review cards say only "Competing changes need review" until opened. Routine versions show no phase
  details.
- **PT-0032:** the false routine conflict above.
- **Cosmetic:** a small gap below the scenario banner.

None of these is fixed in this build.

### 8.4 Two-device synchronization

Scenarios do not synchronize: each scenario is local to one device.

For a real two-phone check over Wi-Fi with invented records and the relay disabled, use **Pumping Synthetic Sync**
(§5.2). Use test phones only.

### 8.5 Removing scenario data

Reset clears a scenario. Uninstalling the Pumping GUI test build removes all scenarios. Neither affects the ordinary
Pumping app.
