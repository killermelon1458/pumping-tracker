# Feeding reminder behavior audit

Inspected for the 1.5.2-dev physical-acceptance correction. This describes the **existing implementation**, not a proposed redesign. Reminder production code was deliberately left unchanged. All examples use synthetic times; they are not medical recommendations.

## What it is for

A Feeding reminder is an optional local notification prompting the caregiver to consider feeding. It does not detect hunger, assess intake, prescribe a feeding schedule, run a nursing timer, or infer a feeding from pumping or Stash usage. The caregiver chooses the interval. Automatic reminders are **off** on a new installation; the initial interval is 180 minutes and the reference is Start.

There are two scheduling modes under the hood:

- **Automatic cadence:** use the latest eligible saved Feeding as the reference, then notify every chosen interval until something changes. Another Feeding is not required between notifications.
- **Chosen time:** one notification at a manually selected date/time. This replaces the currently scheduled automatic reminder, rather than adding another reminder or simply moving one occurrence of the automatic series.

These modes are not clearly distinguished in the current interface. In particular, the Automatic switch is a saved preference, not a reliable indicator that a live automatic alarm currently exists.

## Every reminder control

Feeding → **Next Feeding** and Profile → **Feeding reminders** open the same settings editor. The optional **Next Feeding** section inside Log/Edit Feeding edits the same global settings; it is not a reminder configuration attached permanently to that record.

| Control or value | Actual meaning and effect |
| --- | --- |
| Feeding interval (minutes) | A whole number from 1 to 10080 (seven days). Determines automatic cadence. Default 180 is an application default, not an age-based recommendation. |
| Start of last feeding / Start | Use the selected latest record's Start timestamp. |
| End when recorded / End | Use that same record's End if present; otherwise use Start. It does not choose the record with the latest End. |
| Automatic feeding reminders | Save the preference to schedule/recalculate automatic reminders from eligible Feeding history. Initially off. Without any eligible feeding there is no automatic deadline, even if the switch is on. |
| Set next feeding time | A temporary checkbox enabling a manual date/time override on this Save. It initially opens unchecked, even when a manual reminder is already pending. Unchecking it does not cancel a previously scheduled manual reminder. |
| Next feeding date/time | The draft time for that manual override, not a display of the actual scheduled alarm. Date and time are independent and use the global picker style and 12/24-hour preference. A manually chosen time must be in the future when saved. |
| Save | Applies interval/reference/automatic settings, then applies a checked manual override. In Log Feeding, this happens after successfully saving the feeding. Enabling automatic or saving a manual time also invokes notification permission handling. |
| Top Cancel / system Back | Discards unsaved options, with semantic discard confirmation for actual edits. It does not undo actions already performed by the cancellation button or changes made in Android settings. |
| Cancel scheduled feeding reminder | **Immediate** action on the standalone settings screen. Cancels the current normal and snooze alarms and visible feeding notification. Does not switch off the saved Automatic preference. No subsequent Save is needed; top Cancel does not undo it. |
| Precise alarms are available | Android exact-alarm access is currently available. It is not a guarantee of sound, heads-up presentation or delivery despite system restrictions. |
| Approximate timing… | Exact access is unavailable. Alarms still use Android's inexact mechanism; notifications and five-minute snoozes can be late. |
| Allow precise reminders | On Android 12+, opens the app's exact-alarm special-access settings. This capability is app-wide, including Pump reminders. |
| Enable notification permission | On Android 13+, requests POST_NOTIFICATIONS if it is not granted; the permission is app-wide. With permission already granted, or on Android 8–12, this button does nothing. It does not itself open general app-notification settings, unblock a channel, or create a reminder. Repeatedly denied permission may require Android settings. |
| Notification sound, vibration & pop-up settings | Opens Android's dedicated **Feeding reminders** channel settings. Sound/vibration/heads-up ultimately depend on the OS and user choices. |
| Notifications are blocked | Checks application-level permission/notification status. A feeding-channel-only block is checked at delivery but is not necessarily reported by this warning. |
| Clock face / Scroll wheels | Device-local presentation preference; it changes neither the reminder timestamp nor the record. |

The manual-time draft has two different initial defaults:

- In standalone Next Feeding settings: **the time the screen opened + the saved interval**.
- Inside a Feeding editor: **that entry's initial Start + the saved interval**, after settings initialization.

Changing the interval, reference or entry Start afterward does **not** automatically update this draft manual time. Editing an old Feeding can therefore initialize a manual target in the past; if the checkbox is enabled, Save requires a future target. Neither default is a readout of the scheduler's actual next alarm.

The Time tile's **Record end time** switch is unrelated to enabling reminders. It only exposes optional End/Duration entry. Merely enabling it invents no End or Duration.

## Which record counts as the last feeding?

The implementation selects the saved, non-deleted Feeding with the **latest Start not later than the current time**. Identical Starts are resolved deterministically by record ID. It does not select by save time, modification time, End, volume or feeding method.

All Feeding methods qualify equally: measured breast milk, direct breastfeeding (even with unknown volume), formula, combinations, and measured Not specified records. Formula profile, notes, quantity and Stash linkage do not affect selection. Old valid imported Feeding records follow the same rule. A Pump record with Breastfed before pumping = Yes and a Stash-only Use Milk transaction with reason Feeding are not Feeding records and cannot reset this reminder.

A future-start Feeding is excluded until its Start is reached. **There is no dedicated alarm to make that record eligible at its Start.** Reconciliation must happen again (for example on app resume, a relevant record/settings change, restoration or an existing alarm delivery). The visible Last feeding counter can therefore advance to that record before an automatic deadline is recalculated. This is a code-inspection limitation, not a proposed behavior.

## How the time is calculated

1. Select the last eligible Feeding as above.
2. Select its Start, or its End with Start fallback, according to the reference setting.
3. Add the interval.
4. If that result is not in the future, move forward by whole intervals until the first strictly future cadence slot.

Saving a feeding at 10:35 with Start 10:00 and a three-hour interval targets 13:00, not 13:35. Enabling automatic reminders long after the last feeding does not immediately replay every missed deadline.

Intervals are fixed elapsed minutes added to stored epoch timestamps, not repeating local wall-clock appointments. Date/time pickers preserve the existing time-zone/DST rules; changing time zone changes the displayed local time, not the stored feeding instant. Time/zone broadcasts trigger restoration. Changing the history day/filter does not change the reminder selection.

Duration is not read independently by the reminder. In the Feeding editor it can calculate Start or End through the existing authority model; the resulting **saved timestamps** are what scheduling uses. An unset End always falls back to Start. An End in the future is allowed after the existing future-time confirmation; with End reference it can place the reminder after that future End.

The same reference also controls Feeding's **Last feeding · … ago** counter and history's **… since previous feeding** text. The latter compares the current record's Start to the previous record's selected reference and can show overlap. These labels do not currently say “started” versus “ended”, even though that choice affects their values.

## What causes recalculation?

While the UI process is alive, a ViewModel observes Feeding timing and reminder settings. App resume and restore receivers also reconcile schedules. Record save/delete paths restore them explicitly. No foreground service or running activity is needed for an already armed alarm to deliver.

With Automatic enabled, changing the latest eligible record's identity, Start or End, or changing interval/reference/automatic preference, replaces the active schedule. A new latest Feeding resets the cadence to that record. Adding an older record does not reset it unless it becomes the latest. Deleting the latest falls back to the previous eligible record and finds a future cadence slot; deleting the last eligible record cancels the alarm while leaving the Automatic preference enabled.

**Both Start and End are in the change signature**, even when only one is selected as the reference. Thus changing End while Start is selected can replace the alarm and clear a snooze/visible notification even though the calculated deadline stays identical. Notes, quantities, source and formula changes do not change the timing signature.

A manual override with Automatic **off** survives new Feeding records and interval/reference changes. With Automatic **on**, a later relevant signature change replaces the manual override with an automatic schedule.

### Important existing inconsistencies

- A manual override while Automatic is on replaces the effective scheduler with a **one-shot** mode. Once delivered, it does not automatically resume the recurring series. The Automatic switch can remain on with no future alarm until a relevant change causes recalculation.
- **Cancel scheduled feeding reminder** also leaves Automatic on. A normal restore with the same signature keeps the cancellation; a later latest-feeding/timing/options change can reactivate automatic reminders.
- The interface shows neither actual scheduled due time nor effective mode nor snooze status. “Next Feeding” and the temporary checkbox can therefore be misleading.

These are actual implementation behaviors, confirmed by characterization tests. They have not been corrected in this task.

## Delivery, overdue reminders, Dismiss and Snooze

The notification title is **It's time to feed**. Its body uses the latest eligible Feeding and selected reference **at notification delivery**, for example **Last feeding 3h 20m ago**. Whole hours omit zero minutes; under an hour uses minutes; seconds are omitted. Without a record it says **No previous feeding recorded.** A future selected End produces **Last feeding has a future recorded end.**

Automatic delivery schedules the next future cadence slot even if no new Feeding was logged. Only one feeding notification is shown at a time; a later one replaces it in the shade. It has no timeout and remains until dismissed, opened or superseded.

- **Dismiss** (including swiping away) removes the current notification, not records or future reminders.
- Tapping the notification opens Feeding and handles dismissal of that notification.
- **Snooze 5 min** removes the current notification and adds a separate deadline five minutes after the action. It changes no Feeding timestamp/reference and leaves the normal recurring deadline unchanged.
- Consequently, with intervals shorter than five minutes, a regular notification may arrive **before** the snooze. A new latest feeding or changed automatic settings can clear a pending snooze.
- Duplicate primary/fallback alarm deliveries and stale notification actions are ignored using persisted generation tokens and due times. A stale Dismiss cannot cancel a newer notification.

Overdue automatic reminders have two recovery cases:

- Up to one full interval late: the current generation may deliver once, showing the real elapsed time, then advances to a future cadence slot.
- More than one full interval late: reconciliation skips that stale generation and advances to a future slot, without replaying missed alerts. Exactly one interval late is not covered by this skip rule.

An overdue **manual** reminder is not subject to that automatic stale-deadline rule. Restoration can arm it for prompt late delivery once, unless another change supersedes it. Actual OS delivery is still subject to permissions and restrictions.

## Concrete chronological examples

Assume exact access and notification permission, normal OS delivery, and no unrelated edits unless stated. These are behavior illustrations, not feeding recommendations.

1. **Start versus End:** save 08:00–08:20; interval 180 minutes. Start reference → 11:00. End reference → 11:20. With Start only and End reference → 11:00. Duration does not need to be entered.
2. **Repeated cadence:** Start 08:00, three hours, Automatic on → 11:00. No later Feeding: next 14:00, then 17:00. At 11:00 the body is “Last feeding 3h ago”; at 14:00 it is “Last feeding 6h ago”. Log a new 10:30 Feeding at 10:35 instead → 13:30. Log an older 07:30 entry at 10:35 → the latest 10:30 basis and 13:30 deadline remain.
3. **Latest Start wins:** records 08:00–10:00 and 09:00–09:15; End reference, three hours → 12:15 based on the 09:00 record, not 13:00 based on the latest End.
4. **Manual override:** automatic deadline 11:00. At 10:00, choose manual 12:00 and Save → 11:00 is replaced by 12:00. After 12:00 delivers there is no automatic 14:00 alert, although Automatic still displays on. Save a new Feeding starting 12:30 → automatic recalculation gives 15:30.
5. **Dismiss and Snooze:** Start 08:00, interval three hours; alert 11:00, next cadence 14:00. Snooze immediately → 11:05, normal 14:00 unchanged. Dismiss at 11:05 → 14:00 remains. With a deliberately short two-minute interval and Start 08:00, snoozing the 08:02 alert targets 08:07 but regular 08:04 and 08:06 deadlines still exist.
6. **Late delivery:** Start 08:00, three hours, pending 11:00. Delivery at 11:30 may show “Last feeding 3h 30m ago”, then schedules 14:00. Recovery at 15:00 with the old 11:00 deadline skips it and targets 17:00. A manual 11:00 deadline restored at 15:00 can instead deliver late once. Enabling Automatic for the first time at 15:00 with Start 08:00 also chooses 17:00.
7. **Edit and delete:** End reference, 08:00–08:20, three hours → 11:20. Change End to 08:40 → 11:40. Add latest Start 10:30 → its selected reference becomes the new basis. Delete that latest record at 11:15, leaving the 08:00–08:40 record → next future End-based slot is 11:40. With Start reference instead, the next future slot would be 14:00. Delete all eligible Feedings → no automatic deadline.
8. **Cancellation is not disabling:** Start 08:00, three hours, Automatic on; at 10:00 tap Cancel scheduled feeding reminder → 11:00 is canceled. Merely reopening the app does not recreate it. Save a new Feeding starting 10:15 → 13:15 is scheduled because Automatic remained on.
9. **Manual draft is not the next alarm:** at 09:00 open standalone settings with interval 180; manual draft is 12:00. Change interval to 120 and check Set next feeding time: the draft stays 12:00, not 11:00. Save chooses manual 12:00. The draft inside an old 07:00 Feeding would initially be 10:00 instead; changing that entry's Start does not automatically move the draft.

## Background operation, restart and Android restrictions

AlarmManager owns explicit immutable broadcast PendingIntents for feeding and feeding-snooze. With exact access it uses exact-while-idle scheduling plus an inexact safety path; without access it uses the inexact path. Both carry the same logical token, so the safety path should not produce a second notification. DataStore stores mode, due time, tokens, basis, snooze and currently actionable notification.

Ordinary backgrounding, locking, swiping away the app or process death do not require an activity to remain running. Boot (after credential-protected data is accessible), time/time-zone changes, application update and exact-access grant restore schedules. Opening/resuming the app also restores them. No mechanism can notify while powered off; an Android Settings force-stop suppresses normal alarms until the app is opened again. Samsung battery restrictions, idle quotas, sound, DND, lock-screen visibility and heads-up presentation need physical-device verification.

If notification permission is denied, app alerts are blocked, or the Feeding channel is disabled, delivery consumes that generation **without displaying a notification**. Automatic future cadence is retained; a one-shot is consumed. Granting permission later does not replay that particular missed notification. A process failure between persisting delivery and posting can also miss that alert rather than duplicate it. Existing tests exercise permission and channel suppression, not a guarantee of delivery on every vendor device.

## Independence from Pump reminders

Feeding has separate enabled/effective-mode state, interval/reference, alarm identities, generation tokens, snooze, notification ID, actions and **Feeding reminders** channel. Snooze/Dismiss/cancel for Feeding do not alter a Pump record or Pump reminder. Both may notify at the same time. Android notification permission, exact-alarm access and app-wide battery restrictions are shared capabilities; changing those can affect both. The Pump “Breastfed before pumping” flag remains independent and creates no Feeding record.

## Persistence and backups

| Item | Where it lives / restoration behavior |
| --- | --- |
| Feeding Start/End, methods, measured quantities, notes and relationships | Room; preserved by complete native JSON v6. Older native formats remain importable as documented. |
| Feeding interval and Start/End reference | DataStore with supported preference-restore overlay; included in native backup preferences snapshot. Applied only when supported preference restoration is explicitly selected. |
| Automatic preference | Device-local DataStore; not exported/restored as an enabled alert. |
| Effective mode, due time, cancel state, generation IDs, snooze, visible token | Device-local DataStore; survives restart/reboot on this installation, excluded from native JSON. |
| Record end time preference, picker style and editor layouts | Device-local DataStore, excluded from native JSON. Existing records still use their own actual saved End state. |
| Android permission, precise access and channel choices | Android-managed per installation; not native-backup settings. |

Importing a backup does not newly enable Automatic or restore live alarm generations. However, if Automatic is already on **locally**, imported latest Feeding records or explicitly restored interval/reference can change its schedule. Legacy iPhone files do not contain Feeding records/settings. Native JSON is the complete-fidelity record backup; unsupported legacy export remains blocked. Synchronization is not implemented.

## Documented intent versus verified implementation

The original 1.5.0 milestone and REMINDERS.md describe optional independent Feeding reminders, Start/End fallback, manual scheduling, Snooze/Dismiss, persistence and reuse of OS scheduling. Those foundations are present. They do not explicitly specify whether automatic reminders repeat forever without a new feeding, how a manual override resumes, or how cancel interacts with a still-on preference. The current code resolves those ambiguities as described above; this audit does **not** imply owner approval of those choices.

Behavior tests cover interval/reference replacement, missing End, deletion, source-neutral selection, independent Pump state, delivery-time text, durable generations, duplicate rejection, Snooze/Dismiss, notification denial, exact fallback, existing channel restrictions and backup preference scope. Added characterization tests explicitly preserve evidence of recurring cadence, non-resuming manual override, cancellation/reactivation, short-interval snooze overlap and overdue behavior. Emulator tests verify editor workflows; they do not establish Samsung background reliability or physical acceptance.

## Decisions worth reviewing before any redesign

1. Should Automatic mean one reminder after each feeding or a repeating cadence until a new feeding? The current wording does not make recurrence clear.
2. Should Set next feeding time adjust one occurrence and resume automatic scheduling, or remain a one-shot override? Currently it is the latter, with a potentially misleading on switch afterward.
3. Should Cancel scheduled feeding reminder also disable Automatic, cancel only one occurrence, or explicitly describe later reactivation? Currently none is explained.
4. Should actual next due time/effective mode/snooze be visible? Currently none is shown reliably.
5. Should Snooze suppress regular reminders during those five minutes? Currently it does not.
6. Should manual-time defaults track changed interval/reference/Start, and should future-start feedings schedule an eligibility refresh? Currently they do not.
7. Should elapsed text explicitly identify Start versus End, and should channel-only notification blocks be shown in-app? Currently these distinctions are obscured.

No reminder redesign was implemented. These questions await owner review; the UI-only physical-acceptance changes do not alter any of the behavior in this audit.

## Source map

- `app/src/main/java/app/pumping/reminders/FeedingReminders.kt`: reconciliation, effective mode, manual override, delivery/actions.
- `app/src/main/java/app/pumping/reminders/Reminders.kt`: AlarmManager, shared capabilities, channels, notification rendering, restore receiver.
- `app/src/main/java/app/pumping/domain/FeedingCalculations.kt`: latest-record selection, reference fallback and delivery text.
- `app/src/main/java/app/pumping/domain/PumpTiming.kt`: cadence arithmetic and elapsed formatting.
- `app/src/main/java/app/pumping/ui/FeedingReminderScreen.kt`, `FeedingEditor.kt`, `FeedingScreen.kt`, `ReminderDeliverySettings.kt`: settings, editor defaults, counters and Android settings links.
- `app/src/main/java/app/pumping/PumpViewModel.kt`, `MainActivity.kt`: live observation, resume restoration and notification opening.
- `app/src/main/java/app/pumping/data/Settings.kt`, `FeedingAlarmState.kt`, `Backup.kt`: persistence and backup scope.
- `app/src/test/java/app/pumping/FeedingRemindersTest.kt`, `FeedingReminderBehaviorAuditTest.kt`: existing coverage and current-behavior characterization.
