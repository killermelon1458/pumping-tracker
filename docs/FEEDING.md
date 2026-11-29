# Feeding tracker — 1.5.5 release candidate

An offline Feeding tab, independent of Pump and Stash. The owner accepted1.5.5-dev/code23; stable1.5.5/code24 is undergoing release qualification. Previous APKs/reports remain immutable. No synchronization, nursing timer, age-based schedule, medical inference or Stage4B export is implemented.

## Sources and quantities

The Consumed tile has multiselect **Breast milk**, **Breastfeeding** and **Formula**. **Not specified** is exclusive and clears the selections. Selecting a specific source clears Not specified. Source changes preserve draft text and carry the active measured bottle amount when switching to Not specified; returning to a mixed bottle reconciles the existing manual authorities without inventing a new edit; removing meaningful Formula data requires confirmation. Restoring Formula restores its draft. Formula profiles remain optional. The Formula tile appears only for a formula source, in layout customization, or to expose saved historical formula information.

The existing `source` enum remains the measured **bottle** classification: UNKNOWN, BREAST_MILK, FORMULA or MIXED. `total` remains bottle microliters; `breastMilk`/`formula` are bottle components. New `breastfeeding` means direct breastfeeding was recorded; false does not infer that no nursing happened before a historical bottle. Nullable `breastfeedingVolume` independently stores an optional measured nursing amount. NULL is unknown, while an explicitly entered zero remains zero. No amount is inferred from duration.

A breastfeeding-only record uses source UNKNOWN, bottle total0, no bottle components and `breastfeeding=true`; this zero represents **no recorded bottle**, not zero nursing intake. It needs only its initialized Start and source selection. A nursing/bottle combination uses the existing appropriate bottle classification plus the independent nursing flag/quantity. Unknown-source bottle intake remains separate from both known milk sources. New measured-source entries require positive amounts; mixed bottles require both positive and an exact sum. Existing1.5.0 zero-volume attempted feeds remain importable and editable without silent reinterpretation; adding nursing to a measured bottle source still requires a positive bottle amount.

Mixed arithmetic uses a text-draft model with the last two distinct valid manually edited fields among Total, Breast milk and Formula. The third is calculated using integer microliters. Total30 + breast milk15 derives formula15; editing both components derives Total. Editing Total preserves the most recently authoritative component. Negative remainders preserve the two manual values and report an error; incomplete text remains a draft and cannot silently save stale quantities. Five-decimal input conversion reuses the existing canonical volume logic. Nursing quantity is outside this three-field arithmetic.

Daily summaries use the feeding's local start date. **Known consumed** sums bottle intake and explicitly measured nursing only; unknown nursing is shown as an additional count, never zero intake. History says “known” or “Amount not measured” when appropriate. Mean known amount uses records containing a known measured amount and displays its sample count; unknown-only nursing is excluded. Bottle breast milk, formula, unspecified-source intake and measured nursing remain distinct. These figures do not estimate total infant intake when nursing amount is unknown.

## Time and editor state

Time is separate from Consumed. Start is initialized automatically. **Record end time** is remembered in device-local DataStore (`feedingRecordEnd`); new drafts use it, existing records use their actual end state. Merely enabling it leaves End unrecorded and Duration blank. End's time control says Choose time until confirmed. An End date-only draft stays unrecorded until its time or a completing Duration is entered; incomplete date drafts prompt completion rather than inventing elapsed time. Start-only feeding saves without an end or duration; no fixed period is invented.

A confirmed End can derive Duration from two timestamps. A first Duration derives End from initialized Start; an earlier first End may be followed by Duration to calculate Start. Once timing is complete, the same last-two-distinct-field relationship as Quick Log applies (initial complete history End, Duration). Confirmed picker changes count once; opening/canceling does not. Valid duration input updates promptly; invalid text is retained and prevents stale saves. Duration remains optional; saved elapsed time is represented by Start/End, not a new duration column. Original millisecond timestamps and spans survive opening/unchanged saves and timestamp edit/revert cycles; explicit duration edits use the existing whole-second control precision.

The existing footer, both picker styles, 12/24-hour handling, units, semantic Cancel/Back and saved-state drafts are reused. Feeding section IDs remain `details` (now Time), `source` (now Consumed), `formula`, `stash`, `notes`, `reminder`; unchanged IDs preserve1.5.0 layout order/visibility. Required Time/Consumed stay accessible. Conditional sections remain discoverable in Edit Layout, while meaningful saved/draft content surfaces hidden sections. Pump/Bag/Usage layouts are unchanged.

## Formula identity

Formula profiles have UUID/name/optional brand/variant/notes/archive and creation/update/revision metadata. Archive preserves associations. Deletion clears the live FK but keeps historical name snapshots. Renaming never rewrites recorded names. Duplicate names require a distinguishing label. Last active selection is a convenience; old records are not auto-assigned. Manage Formulas remains in the editor. Pump now has equivalent Manage Pumps access using its existing manager, without leaving the pumping draft.

## Stash operations

Consumed and removed quantities remain independent: remove3oz/consume2.5oz reduces stock3oz and records2.5oz intake. Existing Use Milk/Feeding transactions never create intake records. Nursing-only records cannot create new stock withdrawals; existing links remain historical when a source is edited.

Each optional bag withdrawal has a stable operation ID, ledger Movement and audit link, saved atomically with intake. Repeated operation IDs do not deduct twice. Editing consumed amounts/source/times never rewrites committed withdrawals. Invalid stock or failed writes roll back the save. New withdrawals use the feeding start timestamp; use Stash-only logging for removals at another time.

Nullable live FKs and immutable ID/number/time/amount snapshots retain meaningful audit history after bag/feeding deletion. Deleting intake keeps the actual stock deduction. Deleting a bag removes its ledger under existing confirmed rules but retains intake and withdrawal snapshots. Pump deletion cannot erase Feeding. Explicit **Unlink** removes only the active association. Explicit confirmed **Reverse withdrawal** records an auditable positive RETURN correction, never an automatic leftover credit. Corrections are immediate saved operations and survive canceling other draft edits. Deleted bags cannot be restored this way. To correct a withdrawal amount, explicitly reverse/correct and add a new operation. Stock summaries distinguish additions, gross debits and corrections.

## Persistence and backups

Room **7→8** adds only `breastfeeding NOT NULL DEFAULT0` and nullable `breastfeedingVolume` to Feeding. No existing source, quantity, timestamp, ID, formula, movement or deletion metadata is rewritten. Existing3→4→5→6→7→8 migrations remain registered; no destructive fallback.

Native **v6** adds the two fields and preserves all prior records, formulas, archives, snapshots, withdrawal/reversal identities and deletion markers. Nativev1–v5 and iOS imports remain supported; v5 sources map exactly to bottle classifications with no direct nursing inferred. Older apps reject v6 rather than silently discard metadata. Atomic Merge is idempotent and rejects conflicting IDs/revisions; confirmed Replace requires a safety backup and warns when older formats cannot restore newer records. Nativev6 is the complete saved-record format. Original iOS files cannot represent Feeding/nursing/formulas/audits, so incompatible export remains blocked. No new legacy encoding or lossy-export workflow is added.

Editor layouts, picker style, Record end time preference and live reminder schedules remain device-local and outside native backups. Supported interval/reference preferences can be explicitly restored without activating automatic alarms. Backups are sensitive unencrypted files.

## Reminders and future relationships

Feeding reminders retain separate state/generations/channel/PendingIntents/actions from Pump. Automatic reminders default off with a180-minute user-configurable interval, not a recommendation. One occurrence uses the latest eligible Feeding Start plus interval; End is not a selectable scheduling reference. Delivery/Dismiss do not recur; Snooze postpones only that occurrence. A standalone manual time explicitly replaces the single pending occurrence without disabling Automatic for subsequent feeding events. Existing exact/inexact AlarmManager and reboot/time-change recovery remain. See [authoritative reminder behavior](FEEDING_REMINDER_BEHAVIOR.md) for eligibility, consumed events, overdue handling and manual/automatic replacement. Samsung background/battery/channel restrictions require device testing.

Pump's Yes/No/Not specified “Breastfed before pumping” remains independent. Neither flag creates or changes the other record, and no proximity inference is made. A future explicit Pump↔Breastfeeding relationship may be designed separately. UUIDs, revisions, tombstones and operation IDs are groundwork only; no network, device pairing or conflict protocol is implemented here.

Actual verification and APK identity/checksum are in the local versioned BUILD_INFO.md. Emulator results do not imply physical-device acceptance.


## Historical1.5.2 physical-acceptance follow-up

Time tile order is Start → Record end time when off, and Duration → Start → End → Record end time when on. Duration, Stash removal and Feeding notes use concise labels without changing validation. Room8/nativev6, nullable timing and quantities are unchanged. [The Feeding reminder audit](FEEDING_REMINDER_BEHAVIOR.md) explains actual existing scheduling and pending design questions; no reminder redesign is included.


## 1.5.3 stabilization

The main Feeding log now follows Pump's established typography/action cards/date grouping/history cards, in both themes. Its only primary actions are Set reminder and Log feed. Formula management remains in Profile and the editor. Daily intake analytics moved to Stats → Feeding without changing known/unknown quantities or arithmetic. Editor timing/quantity/customization, formula identity and Stash semantics are unchanged. [Feeding reminders](FEEDING_REMINDER_BEHAVIOR.md) now use a Start-based single occurrence, not the prior repeating cadence or End reference. Older reminder paragraphs above are historical and superseded by that document. Room8/nativev6 and supported older imports remain unchanged.


## Current release qualification

1.5.5 preserves these semantics, Room8/nativev6, reminders and editor state without application changes. [Stable release qualification](releases/1.5.5-qualification.md) separates accepted development-device results from mandatory signed production install/upgrade checks. The shared compact daily headers preserve all [known/partial/missing/zero totals](DAILY_HISTORY_HEADERS.md).
