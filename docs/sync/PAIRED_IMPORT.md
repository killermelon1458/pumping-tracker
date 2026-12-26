# Importing a backup into shared history (followup 22)

**Rule:** a Merge import adds records. It never hides, removes or changes a record that is already here, on either device, before or
after any review is decided. Replace stays unavailable while paired. Code: `SharedImport.kt`, `SyncEngine.acceptImport`.

## What was wrong

An import was one journal group. The projection holds a group back as a whole while any record in it competes with another
version. So one edited pump hid every record of the file, and the next file hid the previous one. Deciding the review then
set the other group aside as a whole, and compaction erased it. (PT-0048)

## How an import is written now

- **One plan** (`planSharedImport`) decides for each record: new, already here, competing, or deleted here. The preview and the
  import use the same plan.
- **Each new record is a journal group of its own**, together with the rows that belong only to it. They use
  the device's ordinary origin and continue its sequence. A group is also far below the 128 KiB limit of a secure message.
- **A competing record is set aside** in a review of its own. The version that is here stays visible until someone decides.
- **Deleted records stay deleted** unless restoring them is approved separately; that then becomes a review. A new feed or bag
  that belonged to a deleted record is added without the link, as when the record is deleted in the app.
- Decisions inside a backup never set records here aside, and open reviews inside a backup about records that are here are dropped.
- Importing the same file again adds nothing. The same file imported on both devices settles by itself.

## Deciding a review

- Choosing a version no longer sets aside a pairing baseline or an import as a whole, only ordinary edits.
- A choice that the records cannot support is refused with a reason (`resolutionApplied`), before anything is stored.

## Mixed versions

**Followup 22 left the projection unchanged**, and so are the schema, the protocol and the backup format. An older app applies the new groups
as ordinary changes. Checked with the 1.6.41-gui source and this source taking turns on the same databases, in both directions.
What an older app does itself is not repaired: an import made there is still one group, and a choice made there still sets
whole groups aside.

## Records that an earlier version hid

- **Review still open:** nothing is lost. Any choice made on an updated device brings every record back.
- **Already decided on an earlier version:** import the same backup again on an updated device. This works after compaction too.
- There is no recovery tool.

## The import page (followup 23)

`ImportPage` replaced the dialogs, for native and iPhone backups. Code: `ImportEffect.kt`, `ImportFlow.kt`, `ImportWords.kt`.

- **The preview is the import.** It runs in a transaction that is rolled back, and the difference is counted. The numbers after
  the import are therefore the numbers before it. If the records change in between, nothing is stored and the page measures again.
- **It counts what a person recognizes:** pumps, feeds, bags, saved pumps and formulas; each new, already here, to review, or
  deleted here before. A pump whose intervals differ and a bag whose stock history differs count as differing.
- **Merge into these records** and **Replace all records** are separate sections. Replace needs a saved safety backup and a
  confirmation, and says why it is unavailable while paired.
- **While paired,** Merge needs approval that the paired device receives the additions. Restoring deleted records and restoring
  preferences are separate approvals, off by default.
- **Not paired:** Merge is all or nothing. If a record differs, the page names what differs, and nothing changes.
- A difference that was already decided is not announced as a review again when the same file is imported again.

## Remaining limits

- A disputed **pump or feed with stock** (bags, withdrawals) or with power-pump intervals, and a record **deleted on one device
  and kept on the other**, stay out of the lists until decided, together with the stock that belongs to them.
- A large import takes longer to reach the other device than one message did: 270 records took 34 seconds over the local
  network and 136 seconds over the relay in the two-device test. The badge says "Syncing" throughout.

## Records without a common version (followup 24, PT-0053)

Merge pairing, or two imports before the devices synchronize, can give both devices *different first versions of one record*. Until
1.6.42-gui neither was shown, nor any record that referred to it.

- **A saved pump or formula never hides what uses it.** `SyncEngine.reconcile` leaves out only the disputed row, not its group,
  and shows one of its versions (`standIns`).
- **Which one:** one that is in use before an archived one; then the latest change (formulas, pumps and feeds record it, saved pumps do not);
  then by content hash. The rule reads only the versions, so devices with the same changes show the same one in any order of arrival.
- **It is display only.** No journal change is written, the review keeps every version, and its groups stay `pending-conflict`,
  so nothing is compacted. The record cannot be edited, archived or deleted except by its review, it is not compared for
  duplicates, and a backup neither competes with it nor settles it.
- **Pumps and feeds** follow the same rule when each version was stored alone, without bags, withdrawals or intervals.
  Anything with stock is unchanged: it is out of the lists and cannot be spent until decided. Showing it would need a design for
  stock whose source is undecided.
- **Mixed versions:** 1.6.42-gui and older still hide these records; the journal is the same, so both show the same records once
  the review is decided or both are updated. Existing stores recover when the updated app starts.

## Imports used to stop confirmations (PT-0052)

An import had a journal origin of its own, `replica/epoch/import/event`, 117 characters. Progress messages accept 96. So after the
first import into shared history, each device refused the other's progress: "Last synced" stood still for good. Records still
travelled, because each device sends its own.

- New imports use `replica/epoch`, which every version accepts.
- This version also reads the longer names. A store that already contains such an import is confirmed again when **both**
  devices have this version. With an older app on one side it stays as it was.
