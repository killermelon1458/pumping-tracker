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
- **Each new record is a journal group of its own**, together with the rows that belong only to it. All of them share one origin
  for the import event. A group is also far below the 128 KiB limit of a secure message.
- **A competing record is set aside** in a review of its own. The version that is here stays visible until someone decides.
- **Deleted records stay deleted** unless restoring them is approved separately; that then becomes a review. A new feed or bag
  that belonged to a deleted record is added without the link, as when the record is deleted in the app.
- Decisions inside a backup never set records here aside, and open reviews inside a backup about records that are here are dropped.
- Importing the same file again adds nothing. The same file imported on both devices settles by itself.

## Deciding a review

- Choosing a version no longer sets aside a pairing baseline or an import as a whole, only ordinary edits.
- A choice that the records cannot support is refused with a reason (`resolutionApplied`), before anything is stored.

## Mixed versions

**The projection is unchanged**, and so are the schema, the protocol and the backup format. An older app applies the new groups
as ordinary changes. Checked with the 1.6.41-gui source and this source taking turns on the same databases, in both directions.
What an older app does itself is not repaired: an import made there is still one group, and a choice made there still sets
whole groups aside.

## Records that an earlier version hid

- **Review still open:** nothing is lost. Any choice made on an updated device brings every record back.
- **Already decided on an earlier version:** import the same backup again on an updated device. This works after compaction too.
- There is no recovery tool.

## Remaining limits

- When both devices add *different versions of one record* before they synchronize, or Merge pairing finds such a record, that
  record and the rows linked to it are not shown until it is decided. Unrelated records are. Showing one version meanwhile
  needs a change of the projection, and devices with different app versions would then show different records.
- An authenticated progress message allows 32 journal origins, and each import adds one for good (PT-0052).
