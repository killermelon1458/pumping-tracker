# Workflow input units

From 1.5.6-dev/code25, Profile provides Pumping Input Units, Feeding Input Units and Stash Input Units. Each accepts oz or mL. The existing circular editor toggle updates only its workflow. New and existing records use that same workflow preference; units are not record attributes. Display Units remains global and independent.

Quick Log/Edit Pump uses Pumping Input Units, including any embedded stash allocations. Log Feeding/Edit Feeding uses Feeding Input Units, including measured nursing amounts, mixed-bottle components and embedded bag withdrawals. Standalone New Bag and Use Milk use Stash Input Units. Use Milk now exposes the shared circular header toggle as well. An embedded allocation/withdrawal is part of its parent editor, not a separate unit preference. Input conversion does not change stored integer microliters, timing, milk source or inventory movement identity.

## Upgrade and restoration

DataStore atomically fills missing workflow keys from the effective previous `inputUnit` (or older `unit`) preference, retaining imported-setting acknowledgement markers. Existing independent keys are retained. This is a one-time fill: later launches never reseed established workflow choices. Clean installations retain oz for all three.

Room remains schema8 and complete-fidelity native JSON remains v6. Native preference snapshots add `pumpingInputUnit`, `feedingInputUnit` and `stashInputUnit`; the old `inputUnit` key is retained as a pumping-unit projection. Explicit independent values take precedence. An older snapshot with a single input unit restores that value to all three only when Restore supported preferences is selected. Imports without preference restoration preserve local choices. Partial preference snapshots preserve other workflow and display choices.

Older Android builds validate preference keys strictly and can reject the new snapshot keys, rather than silently discard them. Upgrade the receiving Android app before restoring a backup exported by this revision. All previously supported native versions remain readable. No new native format version is required for these validated optional preference keys.

Original iOS `.pumping` has one unit setting. Its documented encoding and record representation remain unchanged. Export continues to use Display Units for that setting; explicitly restoring its settings initializes all three inputs and Display Units from its single unit. Independent Android input choices cannot round-trip through this older format. Native JSON is the complete-fidelity choice; existing restrictions on unsupported Android records in legacy exports remain.

A preference change converts valid open drafts using the existing fixed-point conversion functions. Incomplete quantities must be finished or cleared before conversion; they are not reinterpreted as a different physical quantity. Unit preferences are application-local and persist across restart. Development and production applications retain separate storage and signing identities; a debug APK cannot directly upgrade the production installation.

This milestone changes no reminder behavior, navigation, database tables or backup record fields. Physical acceptance should exercise the three workflows in differing units, both create/edit paths, linked stash quantities and Profile, followed by an application restart.

## Verification for 1.5.6-dev

Debug and release unit suites each pass488 cases (including API26/35 preference, backup and conversion coverage); tooling passes15. The full177-case emulator run passed176 cases and exposed one missing navigation step in a new test, not an application defect. After adding the required Show all bag records action, all six new workflow tests pass; all177 distinct cases have passing coverage. Debug/release lint have0 errors and20 unchanged baseline warnings each. Detailed initial and rerun results are retained in the local build report.

Actual synthetic1.5.5-dev→1.5.6-dev install-r preserves every record table and all user preferences, followed by restart verification. A separate fresh debug install retains differing units through process restart alongside unchanged production1.5.5. Actual SAF import/export and repeated merge of synthetic nativev6 data from signed1.5.5 preserve records, inventory and local independent choices. Physical-device acceptance of this revision remains pending.
