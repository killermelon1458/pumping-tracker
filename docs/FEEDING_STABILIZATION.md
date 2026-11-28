# Feeding release stabilization —1.5.3-dev / code21

## Presentation decisions

Pump is the design reference. `LogComponents.kt` extracts its existing Last Pump typography and action-card geometry without changing their colors, paddings, radius, icon sizing or text hierarchy. Pump and Feeding now call those same components. Feeding uses the same16dp page spacing,8dp date/card gap, rounded CardBlock, grouped date header format, bold titleLarge time, bold quantity,5dp record spacing,8dp record padding, bodySmall metadata and dividers. Data-specific differences remain: two Feeding actions, no pump timer, optional End, formula snapshot, direct-nursing/known-amount labels and feeding counts rather than pumping minutes. Unknown metadata is omitted rather than adding noise. Existing feed tap-to-edit and confirmed deletion remain in the shared editor.

Feeding is a chronological log with Set reminder and Log feed. My Formulas remains in Profile and the Feeding editor. Daily intake/count/mean/source breakdown moved to Stats → Feeding, using the existing analytics selector and cards. Pump and Stash analytics, goals and charts retain their behavior. Daily membership remains local Start date. Known intake adds measured bottle and measured nursing; unmeasured nursing is an additional count, not zero or an inferred amount. Zero measured nursing remains distinct from unknown. Pump quantities and Stash withdrawals never become additional intake.

## Reminder boundaries

See [Feeding reminder behavior](FEEDING_REMINDER_BEHAVIOR.md) for the authoritative interim rules. One pending Feeding occurrence, no repeating cadence. Automatic uses latest eligible Feeding Start plus interval. Defaults remain off/180min. Standalone manual scheduling explicitly replaces the pending occurrence; Automatic stays available for later eligible events. Cancellation, consumed-event identities, snooze and old-state migration are device-local DataStore state. No generalized reminder manager or new navigation system is introduced. Pump scheduler source remains unchanged; its only presentation change is extracting identical shared styling.

## Data and build identity

Room8, native JSONv6 and existing native/iOS imports are unchanged. No new record schema, recalculation of historical volumes/timestamps or automatic Pump↔Feeding links. All source/quantity/timing/formula/Stash semantics of1.5.2 remain. The old reference preference remains stored for backup compatibility but is ignored by interim Feeding reminder/counter/history behavior, which uses Start. UI layouts and input/display preferences remain independent.

The exact recorded1.5.2 staged patch was committed locally as the cumulative baseline. Earlier1.5.0/1.5.1 source/artifact correspondence has not been independently verified; no historical commits are invented. Under the owner's amended policy, completed verified builds require a local versioned commit and BUILD_INFO commit/hash provenance. Tags, pushes and publication are separate approvals. AGENTS.md is updated locally and remains locally excluded; VERSIONING/DEVELOPMENT persist the public workflow policy.

## Verification artifacts

`dev-builds/1.5.3-dev/` retains the APK, checksum, build metadata, BUILD_INFO, test reports, synthetic upgrade evidence and visual comparisons. The comparison gallery contains Pump and Feeding side by side for light/dark and populated/empty states. All capture data is synthetic; no screenshot or APK is tracked by Git. Final actual results and source commit are in BUILD_INFO. Emulator acceptance does not establish physical Samsung acceptance.

## Physical-device acceptance checklist

- Compare Pump/Feeding typography, action cards, grouping, record spacing and scrolling in both themes; repeat with larger fonts and narrow/landscape display.
- Confirm only Set reminder and Log feed are main Feeding actions. Open a record, edit/cancel/delete; ensure optional data and notes remain accessible.
- Log measured milk, formula, unknown-source, mixed bottle, unknown-volume nursing and measured-zero nursing. Verify integer quantities, unit switching, draft persistence and optional End/Duration behavior.
- Find daily intake in Stats → Feeding; inspect previous/today/next-day navigation and source/unknown breakdowns. Check Pump/Stash analytics and goal/chart navigation remain intact.
- Manage formulas from Profile and Feeding editor; manage pumps from Pump editor. Return without losing drafts.
- Set a manual reminder without creating a record; inspect its displayed pending date/time, change it, cancel it. Check both picker styles and Cancel/Back/recreation.
- Enable Automatic with your chosen interval; confirm its one deadline equals latest Start plus interval. End-only edits must not move it. A newer eligible feeding replaces it; an older entry must not.
- Let the notification fire, dismiss it and verify no new interval appears. Log another feeding and verify one new occurrence. Snooze must postpone only the displayed occurrence by five minutes.
- Exercise manual/automatic replacement as described in the reminder document. Confirm Feed actions never cancel Pump alarms.
- Check restart and reboot restoration, locked/background delivery, notification permission denial, exact-access unavailable, channel sound/vibration/headsup, DND and Samsung sleeping/battery restrictions.
- Inspect retained records, formula snapshots, inventory balances and links after the development upgrade; export/import a native backup. Native JSON remains the complete-fidelity option; legacy Feeding export remains unsupported.

No public release, production signing, Stage4B or synchronization is included.

Verification summary:460 host tests pass per variant;13 tooling tests pass; final lint0 errors/20 existing warnings per variant. All165 distinct emulator UI cases have passing latest results across the full run and focused corrections;48 affected cases were rerun after the final stable-ID reminder fix. Actual old/new APK upgrade preserves every database row, unrelated preferences/layouts/Pump reminder settings, the Automatic preference and identical nativev6 exports; restart passes. Final reboot evidence and immutable APK/commit provenance are in BUILD_INFO.
