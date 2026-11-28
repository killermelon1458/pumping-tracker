# Feeding reminders — 1.5.3 stabilization

This document supersedes the 1.5.2 behavior audit. The earlier implementation is preserved in the local1.5.2 source baseline and its immutable APK; its audit also remains beside that APK. This is the approved interim implementation, not the future generalized reminder system.

## One pending occurrence

Feeding has one pending notification occurrence, with automatic and manually chosen modes. It is independent of Pump reminders. The existing defaults are unchanged: Automatic off, interval180 minutes. There is no age-based recommendation.

**Set reminder** on the main Feeding tab opens a standalone editor. It shows the currently pending time (including snooze) and mode, or says none is scheduled. Independent date/time controls use the global Clock face/Scroll wheels and12/24-hour preferences. Save schedules one notification and explicitly replaces the pending Feeding occurrence. It never creates a Feeding record or repeating series. Reopening loads the pending time for editing. Cancel scheduled feeding reminder immediately cancels that occurrence and closes; top Cancel/Back only discard unsaved time edits. Manual scheduling does not change the Automatic preference.

**Automatic feeding reminders** is configured in Log/Edit Feeding's Next Feeding section or Profile → Feeding reminders. The controls are an enable switch, Minutes after feeding starts, and a calculated timestamp when useful. The preview describes the latest Start calculation, not a guarantee that a canceled/consumed occurrence is active. The main Set reminder editor is the authoritative readout of the actual pending deadline. There is no End-reference selector. The previous reference preference remains stored/backed up for compatibility but does not control interim Feeding scheduling, elapsed text or history intervals. Pump's Start/End setting and scheduler are unchanged.

## Qualifying events and calculation

Select the saved non-deleted Feeding with the greatest Start not later than now (stable ID breaks ties). All sources qualify equally, including breastfeeding without a measured amount, breast milk, formula, combinations and Not specified. Stash-only usage and Pump's breastfeeding-before flag are not Feeding records.

A pending calculation is identified by stable Feeding ID plus Start timestamp. Consumption/cancellation is remembered by stable Feeding ID, so correcting Start after delivery does not resurrect that same record. Its automatic target is exactly Start + configured interval. End, Duration, notes, source, formula and quantity do not independently reset reminders. An End or Duration edit can indirectly change Start through the existing editor's timing authority; if Start changes, an unconsumed pending calculation changes; a consumed record stays handled. Merely recording the first optional End with no competing Duration preserves Start. Future-start records remain ineligible until restoration/reconciliation sees their Start reached; this revision does not add an eligibility alarm or background polling.

A newly qualifying event replaces the pending automatic reminder. Logging an older feeding does not change the selected event. Editing Start can replace an unconsumed pending occurrence. Deleting the latest reconciles with the previous eligible event; a consumed, canceled, superseded-by-manual or already-expired historical event is not resurrected. With no eligible record there is no automatic occurrence; the Automatic preference can stay on waiting for another record.

Consumed Feeding identities are persisted in device-local DataStore. Changing interval or toggling Automatic does not rearm an event already consumed. An unconsumed pending automatic occurrence can be recalculated when the interval changes. Turning Automatic off cancels automatic occurrences/snoozes but leaves a chosen manual time alone. Turning it on can schedule an eligible unconsumed event whose target is still in the future.

## Delivery, snooze and dismissal

At delivery the occurrence is consumed and its normal deadline removed before notification posting. There is **no next interval**. Dismiss, swipe-away or opening the notification do not schedule another occurrence. A new qualifying Feeding is required for another automatic notification.

Snooze5 min postpones the displayed occurrence by five minutes from the action. No concurrent recurring deadline remains. Snooze can itself be snoozed again, but does not modify records or the interval. Restoration preserves the same snooze token/deadline. Stale actions and duplicate exact/inexact deliveries are rejected using tokens and due times.

The title is **It's time to feed**. Body uses the latest eligible Feeding's Start at actual delivery, such as **Last feeding3h20m ago**, with normal spacing/formatting in the app. Without a record it says **No previous feeding recorded.** Manual reminders need no Feeding record. Saving a newer feeding may change the eventual elapsed context of a manual alert when Automatic is off.

## Manual/automatic interaction and cancellation

This intentionally is not a multiple-reminder manager. Only one occurrence is pending:

- Saving a manual time explicitly replaces the automatic deadline or snooze. Its selected event is marked handled so the old automatic occurrence does not return afterward. Automatic remains enabled if it was enabled.
- With Automatic on, reconciliation to a different eligible event replaces the pending occurrence using that event's Start. This includes a new latest feeding, Start edit or deletion/fallback; past or handled fallback events leave no automatic deadline. With Automatic off, record changes do not replace a manual time.
- Cancel scheduled feeding reminder removes the pending normal/snooze occurrence and visible notification. It leaves the Automatic preference intact and marks the current event handled. It cannot return on restart, End edits or interval changes; a different qualifying event can schedule another.
- Automatic and manual alerts are not queued simultaneously. Their replacement is explained on the manual editor. Pump alerts are separate and may coexist.

## Overdue and restoration policy

When first enabling/reconciling a different historical event, an already-past target is marked handled and skipped rather than issuing an obsolete alert or advancing to a future cadence slot. An occurrence that was **already armed** before downtime is restored with its original deadline and may deliver once late. No missed sequence is replayed. Its body uses actual delivery time. Manual overdue occurrences likewise may deliver once late. A newer event, cancellation or changed options may supersede an overdue occurrence before it delivers.

App resume, boot after unlock, package update, time/time-zone changes and exact-alarm grants restore persisted state. AlarmManager owns explicit broadcast PendingIntents; the activity/process need not stay alive. Exact access uses the existing precise path plus duplicate-safe inexact safety alarm. Without access, timing can be delayed. Permissions, blocked channels, DND, idle quotas, power-off, force-stop and Samsung battery management retain their usual limitations. Denied/blocked delivery consumes the occurrence without replaying it on later permission grant. No foreground service or networking is added.

## Migration from1.5.2

Alarm-state version2 is a DataStore migration, not a Room or backup schema change. Preserve all records, quantities, settings and the previous Automatic preference:

- Preserve a pending manually selected deadline and generation.
- A still-pending first automatic deadline is realigned to Start, not End.
- Retire old recurring slots beyond the first occurrence, and events already shown/canceled. Keep an explicit saved snooze actionable, but remove the recurring normal deadline.
- Preserve previously disabled reminders. Migration never turns Automatic on.
- Persist the new version, selected event and handled identities atomically. Repeated restoration is idempotent.

Older state cannot always distinguish a dismissed first occurrence from a canceled schedule. The migration conservatively treats an old disabled state with Automatic on as handled, avoiding an unexpected alert. A later feeding can schedule normally.

## Examples

- Interval170min, Start08:00, End08:20 →10:50. End entry/edit does not move it. Delivery10:50 leaves no future alarm. New Start11:05 →13:55.
- Latest Start11:05; log a retroactive09:00 entry →13:55 remains.
- Alert10:50, Snooze immediately →10:55 only. Dismiss10:55 →none; no13:40 recurrence.
- Automatic pending10:50; choose manual12:00 →12:00 replaces it. A new eligible feeding at11:05 with Automatic on replaces the manual time with13:55. With Automatic off, manual12:00 stays.
- First enable at14:00 for a Start08:00 record and170min interval →historical10:50 is skipped. If10:50 had already been armed before the phone was unavailable, restoration may deliver it once late.
- Consume recordA's reminder, logB, then deleteB →A's consumed event stays handled; no resurrected alert.

## Persistence and remaining limits

Room remains8, native JSON remainsv6. Native backups preserve Feeding records and optionally restore interval/reference, never enable Automatic or restore live alarms/handled-event bookkeeping. Automatic preference, occurrence state, handled identities, layouts, picker style and Record end time preference are device-local. Imports can reconcile an already enabled local automatic preference. No synchronization is implemented.

Handled identities grow with delivered/canceled events in lightweight local settings. This is deliberately simple bookkeeping, not a sync ledger or multiple-rule system. A fresh device does not restore that history, but Automatic remains off unless the user enables it. Future-start eligibility does not have a dedicated wake-up; another restore/event is needed. Phone-specific background delivery, sound/vibration, lock-screen and heads-up behavior still require physical testing.

Current implementation: `reminders/FeedingReminders.kt`, `data/FeedingAlarmState.kt`, `data/Settings.kt`; UI: `FeedingReminderScreen.kt` and `FeedingEditor.kt`. Unit and emulator coverage plus actual upgrade evidence are recorded in the versioned BUILD_INFO report. The generalized reminder/navigation redesign remains out of scope.
