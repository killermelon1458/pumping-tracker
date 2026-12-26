# Conflict review: design and behavior (followup 21)

**Status:** implemented on `dev/gui` 2026-12-24 (1.6.41-gui). **Accepted by the owner 2026-12-26** on 1.6.42-gui, on one phone with the followup 19 conflict files: "The new resolution GUI is fantastic." **Preserve this design; a later change needs a stated reason.** Not covered by that review: two phones, tablets. Test guide: §6. This is the reference for the Conflict
review screen. The engine ([handoff](../sync/CONFLICT_ENGINE_AND_GUI_HANDOFF.md)) decides what a review is and what each
choice does. This screen only presents it. Requirements CONF-*: [NEXT_PROTOTYPE_BACKLOG.md](NEXT_PROTOTYPE_BACKLOG.md).

## 1. Rules

1. **Name the record.** Every item shows its type and context (date and time, amount, name or bag number), then one plain
   sentence saying why it needs a decision, then any effect while it waits (a bag on hold, an earlier value shown).
2. **Summary first.** Only what differs stands above the choice. Values that are the same, the other records of the same change and
   the remaining details follow it.
   **Compare fields, differences first.** A difference is never invisible: values
   that round to the same text are shown with more precision, and a stored field without its own label is still listed.
3. **Origin only when proven.** See §3.
4. **Actions are named by their result** ("Keep 130 mL", "Delete the pump").
5. **The outcome comes from the engine.** Before confirming, the real handler runs in a database transaction that is always
   rolled back (`previewReview`). The dialog lists the difference: kept, changed, added, removed, not kept, bags released or
   still held, and reviews settled or left. Confirming applies the choice only if it still has that exact outcome
   (`resolveReview`); otherwise nothing is stored and the new outcome is shown.
6. **Refusals are explained.** If the engine refuses a choice, the dialog says why and offers no confirm button.
7. **Deciding later is always there** and stores nothing. So does Back.
8. **Destructive outcomes** (a record removed, or a version's records dropped) use the destructive button and name the loss.

9. **Every displayed time says what it is:** started, stored, taken, moved, returned, or a labelled field.
10. **Archiving is explained where it is chosen.** A saved pump or formula is "in your list" or "hidden from your list", never
    active or archived alone, and the choice carries its name: "Keep Wearable in your list".
11. **A review from a backup says so,** that the backup's copy differs from yours (or that you deleted the record), and that your copy
    stays in use until you choose. Its choices are "Keep 140 mL" and "Use 130 mL from the backup".

Rules 9 to 11 come from the owner's test of 1.6.41 (followup 23). `ReviewWordsTest` checks them for every review kind.

## 2. Layout

- **One implementation** (`ConflictReviewPage`) for Settings, the header count, the record badges and the return from an editor.
- List and detail: side by side when `twoPaneFits`, otherwise one at a time with a top-left Back. In Settings the page owns
  both panes (never three). A record badge opens its review directly; Back then returns to the tab.
- Comparison columns sit side by side when each has at least 150 dp at the current font scale; otherwise each field stacks
  its values under the field name.
- Reviews about the same record that come from one disagreement (a competing resolution and its versions) form **one item**. It
  says how many reviews it covers. If a choice leaves one of them open, that one is listed on its own.

## 3. Origin labels

| Label | Shown when |
|---|---|
| This device | The change group was written by this installation's replica |
| The paired device's name, else **Other device** | The group was written by another replica in the current paired history |
| On this device now / Backup | Reviews created by importing a backup |
| Version A, Version B | Anything else: restored reviews whose groups are not in the history, checkpoints, imports |

For possible duplicates, a record is labelled only if one device wrote every change to it. After Merge or Replace, histories are
combined and cannot prove this, so the records are "Record A" and "Record B".

## 4. Inventory of review kinds

Codes C1–C15 are the scenarios in [SYNTHETIC_SCENARIOS.md](SYNTHETIC_SCENARIOS.md) §4. "Select" applies a **whole change
group**: every record that device changed together. The other group is dropped whole.

| Kind (engine) | Stored data | Engine actions | Refused, and the working route |
|---|---|---|---|
| **Edits** (STRUCTURAL; C1, C3–C6, C13) | Each group's full rows | Select; correct by hand (pump, feed) | Keep both: one record cannot have two values |
| **Edit or delete** (DELETE_EDIT; C2) | Edited rows; an empty row for the deletion | Select; correct by hand while the record exists | Keep both |
| **Routine** (STRUCTURAL, intervals; C7) | Changed intervals, plus the pump if it changed. Unchanged intervals come from the current record | Select; correct by hand while the pump is shown | Keep both |
| **Competing choices** (RESOLUTION; C14) | Each decision and the rows it wrote. The group it selected supplies the rest | Select (settles the linked reviews too) | Keep both |
| **Possible duplicate pumps or feeds, or overlapping times** (SEMANTIC; C10, C11) | Both records | Keep both; merge into either; correct either | Pump merge is refused if the linked bags exceed the kept amount: correct the pump first |
| **Possible duplicate withdrawals** (SEMANTIC; C15) | Both withdrawals | Keep both; count once; correct one | — |
| **Shared bag number, possible duplicate bags** (SEMANTIC; C12) | Both bags | Keep both; renumber one; merge into either | Merge is refused if the bags come from different pumps |
| **Overdrawn bag** (INVENTORY; C8) | The bag's whole ledger, balance | Correct one withdrawal's amount or its bag | Keep both: the bag never held that much. If no single correction fits, correct or delete a feed or withdrawal in its own tab |
| **Bags exceed a pump** (ALLOCATION; C9) | The pump; linked bags by ID | Correct the pump's amount | Keep both, and saving the pump unchanged. If one bag was recorded twice, delete that bag in Stash |
| **Backup versions** (STRUCTURAL, `reviewReason` IMPORT) | Current and backup rows, possibly many records | Select (all records together); by hand for a single pump or feed | "Use the backup" is refused if the records changed since the import: import again. Since followup 22 each record of a backup has its own review ([PAIRED_IMPORT.md](../sync/PAIRED_IMPORT.md)) |
| **Restore deleted records** (DELETE_EDIT, RESTORE) | Backup rows and deletion markers | Select | Same |

**Effects while waiting:** edits show the earlier value both devices agreed on. If there is none, one of the versions is shown
(followup 24, PT-0053), for a saved pump, a formula, and a pump or feed that nothing in the stash depends on. The review names
that version and says that nothing is chosen yet. My pumps and My formulas mark it **Needs review** with a Review button in
place of Edit and Archive. A pump or feed whose stock is involved, an undecided interval list and a deleted record are still not
shown. Rule: [PAIRED_IMPORT.md](../sync/PAIRED_IMPORT.md). INVENTORY and
ALLOCATION put their bags on hold. The engine extends a hold to bags it treats as one stock operation (PT-0046).

## 5. Known gaps

- **PT-0032** is an engine defect. When all versions are the same, the screen says so and still offers the choices.
- **Origin after Merge, Replace or a restored backup** is often unprovable. Proving it would need the engine to store it.
- **An overdrawn bag can need more than one correction.** The engine accepts one correction per review and refuses it if the
  bag is still overdrawn. The screen names the other route.
- **Correcting by hand** opens the existing editor. Its result is whatever is saved there, so only the effect of dropping the
  versions can be shown beforehand.

## 6. Owner test guide (about 10 minutes, one phone, nothing to import)

All records are invented. Open **Settings → Development → Pumping Synthetic Scenarios**, choose a scenario, then tap the
conflict banner. The first opening prepares the data (a few seconds to a minute). **Reset** brings every item back.

| Minutes | Scenario | Do | Check |
|---|---|---|---|
| 3 | Conflicts · records and equipment | Read the list without opening anything | You can tell what each item is about |
| | | Open the pump with two amounts | Differences come first; each version says which device it is from |
| | | Tap a **Keep** button, read the dialog, then **Not now** | It says what is kept and not kept; nothing changed |
| | | Open the pump that one device deleted, tap **Delete the pump** | The dialog names the pump and its amount. Confirm or leave |
| 1 | Conflicts · power-pump routine | Open the item | The bars and intervals show how the routines differ |
| 3 | Conflicts · Stash | Open **Bag #1** | It says how much too much was taken, and why Keep both is missing |
| | | **See what this changes**, then save the correction | The bag can be used again |
| | | Open the pump whose bags hold too much | It names the working route: correct the amount, or delete a bag in Stash |
| 2 | Conflicts · duplicates | Open the two similar pumps, choose one of the **One pump** buttons | The dialog says which record is removed and what happens to its bag |
| 1 | Known defect PT-0032 | Open the item | It says plainly that no difference was found |

**Questions for you:** Is the wording clear when tired? Is anything important still missing before you confirm? Is there too
much text? On the tablet, is the list beside the details useful?

## 7. Tests

- `ReviewOutcomeTest`: for every scenario, restored backups of three of them, and both backup reviews, each offered choice is
  applied to a fresh copy and the stored records and open reviews are compared with the stated outcome.
- `ConflictReviewPageTest`: deciding later, confirming, deletion, focus, stale outcomes, a review settled elsewhere, touch
  targets and spoken comparisons.
- `ConflictReviewVisualTest`: candidate references `review-*` (dark and light, phone and wide, fonts 1.0 to 1.5, both unit
  and time settings, a long device name).
