# Owner test fixtures (followup 19)

> **Written for 1.6.40-gui.** Screen names and steps below describe that version. The files still import in newer versions, where
> the import page names its actions **Merge into these records** and **Replace all records**, and each review names its record.
> For realistic records from two phones, use [OWNER_BACKUP_PAIRS.md](OWNER_BACKUP_PAIRS.md). These seven files stay as
> synthetic edge cases.

Seven ordinary Pumping backups with invented records, for the **Pumping GUI** development app (built for and checked
on 1.6.40-gui). They use the app's normal native backup format (version 7). Six contain unresolved conflict reviews.

**Development app only.** Import replaces every record in the app you import into. Check that the app is named
**Pumping GUI**, never your daily Pumping app. Policy: [DEVELOPMENT.md](../../DEVELOPMENT.md), "Release and development
data".

## 1. Import a file

1. Copy the files to the phone's Downloads folder.
2. In Pumping GUI: **Settings → Backup & restore → Import backup**, then pick a file. The picker may shorten names; go by
   the number at the front.
3. Choose **Replace**. Do not use Merge between these files.
4. Turn on **Restore supported preferences** if you want the file's settings (tap the switch itself, not its label).
5. **Save safety backup**, choose where to save it, then confirm **Replace all native records?**
6. To start over, import the file again the same way.

If the app is paired, Replace is not offered. Unpair first (Settings → Synchronization), or clear the app's storage.

**Settings:** the switch restores mL units, the dark theme, storage durations (4 / 180 / 365 days), the deep freezer,
savings cost (30), the feeding reminder interval (180 min) and its Start reference. The journey name and goal always come
with the records. Backups do **not** contain 24-hour time, appearance choices, the time-picker style or editor layouts:
set those in Settings. To see ounces, change Settings → Units & time format; stored amounts do not change.

## 2. The files

Times are US Central. The last recorded day is 23 December 2026.

| File | Contents | Reviews |
|---|---|---|
| `1-full-history.json` | Six weeks: 92 pumps (10,370 mL), 129 feeds (11,363 mL), 11 bags, 5 pumps in My pumps and 3 formulas (one of each archived) | none |
| `2-conflict-records.json` | 6 pumps, 1 feed | 7 |
| `3-conflict-routine.json` | 1 power pump | 1 |
| `4-conflict-stash.json` | 1 pump, 2 feeds, 6 bags | 4 |
| `5-duplicates.json` | 2 pumps, 2 feeds, 1 bag | 2 |
| `6-resolutions.json` | 1 pump | 3 |
| `7-false-pt0032.json` | 1 power pump, hidden until you resolve its review | 1, false |

**`1-full-history.json` covers** every pump type, left/right amounts, a zero-output pump, a midnight crossing, two power
routines, every feed source, breastfeeding, feeds without an end time, bags in all three locations, partial use for each
reason, a transfer, an expired bag, four feeds-from-bag links and four empty days.
Bags left (mL): #1 95, #2 89, #3 82, #4 76, #5 0, #6 10, #7 50, #8 20, #9 30, #10 50, #11 50.

## 3. Reviews to expect

Tap the red **!** badge with a number at the top of Pump (or Settings → Conflict review), then **Review** on a
card. The cards do not say which record they mean (PT-0028), so use this list. Until you decide, a record edited on both phones may show its original values.

**File 2:** each review has two versions of the same record.

| Record | One version | Other version |
|---|---|---|
| Pump, 21 Dec 07:00 | 130 mL, Home pump, note "device A" | 125 mL, Wearable, note "device B" |
| Pump, 21 Dec 11:00 (100 mL) | edited note | deleted |
| Pump, 22 Dec 09:00 (110 mL) | 09:10–09:30 | 09:00–09:25 |
| Feed, 22 Dec 10:00 (90 mL) | all formula, Formula A | 60 mL breast milk + 30 mL formula |
| Pump in My pumps, "Wearable" | renamed "Wearable left" | archived |
| Formula A | brand "Example Nutrition Plus" | variant "Gentle" |
| Journey goal | 22 Apr 2027 | 8 Mar 2027 |

**File 3:** power pump, 22 Dec 15:00. Pump/rest/pump minutes were 15/5/10. One version is 10/5/15, the other 10/10/10.

**File 4:**
- **Bag #1** held 120 mL, but two feeds took 80 and 70 mL. Correct one amount, for example 70 to 40. Keep both is refused.
- **Two bags are numbered #3** and **two are numbered #4**. Change a number, or keep both.
- **Bag #2** has the same 30 mL donation twice, 20 seconds apart (23 Dec 11:00).
- All six bags are on hold until bag #1 is resolved (PT-0046).

**File 5:** pumps on 22 Dec at 08:00 (110 mL, with a 50 mL bag) and 08:01 (112 mL); feeds at 12:00, both 90 mL. Try
Merge duplicates and Keep both.

**File 6:** pump, 22 Dec 10:00. Each device resolved the same conflict differently, which leaves three linked reviews.
Resolving one or two can clear the rest.

**File 7:** power pump, 22 Dec 16:00. Known defect PT-0032: both versions are identical, so this review should not
exist. The import dialog says 0 sessions because the pump is hidden; it appears once you pick a version.

A restored review stays until you resolve it **in Conflict review**. Editing the record elsewhere does not clear it.

## 4. Two-phone conflicts

This makes new conflicts through real pairing and sync. It uses two phones with Pumping GUI, on the same Wi-Fi.

**Import on phone A only.** Two separate imports of one file have no shared history: after pairing with Merge, an edit
made on one phone only is reported as a conflict, and the two power routines raise false PT-0032 reviews.

1. **Phone A:** import `1-full-history.json`. **Phone B:** any Pumping GUI data; it will be replaced.
2. **Both:** Settings → Synchronization. **Turn Remote synchronization off (it starts on)** and keep
   **Local network (IP)** on. Then **Enable synchronization and pair**.
3. **A:** Show invitation QR. **B:** Scan pairing QR and approve. **A:** Scan response and approve.
4. **B:** Replace this device's records, and save the backup. **A:** Share this device's history. Wait until B shows
   A's records. B keeps its own units and other settings.
5. **Both:** Pause synchronization, then make these edits:

| Record | Phone A | Phone B | Expected |
|---|---|---|---|
| Pump, 23 Dec 06:00 (80 mL) | 85 mL | 90 mL | Competing changes |
| Pump, 23 Dec 09:30 (91 mL) | add a note | delete it | Competing changes, with a deletion |
| Feed, 23 Dec 14:00 (111 mL) | 100 mL | 120 mL | Competing changes |
| Bag #10 (50 mL) | use 40 mL, Donation | use 40 mL, Other | Bag #10 needs reconciliation |
| New pump, 23 Dec 22:00, 20 min, 100 mL | log it | log it | Possible duplicate pumps |
| Pump, 22 Dec 09:30 (150 mL, 140 stored) | add a 10 mL bag | add a 10 mL bag | Linked bags exceed output, and bags share a number |
| Pump, 23 Dec 13:00 | add a note | leave it | no review (control) |

6. **Both:** Resume synchronization, and **Sync now** if nothing happens within a minute. Expect
   **7** reviews on both phones. Resolve on one phone; the other follows.

**In 1.6.40-gui, a backup exported while the "Linked bags exceed" review is open cannot be imported** (PT-0045). That is
why no file contains that case. It is fixed for the next GUI build, which can also import backups already made that way.

## 5. What was checked

On 1.6.40-gui (code 67), 2026-12-24, with the delivered files and the ordinary screens:

| Check | Result |
|---|---|
| Galaxy S21: import all seven files with Replace | Expected record and review counts for each |
| Galaxy S7 (Android 8.0): import files 1 and 4 | Same counts; Pump, Feeding, Stash (552 mL in 10 bags) and Stats opened with the records |
| File 7: resolve in Conflict review, then restart the app | Review gone and stayed gone; the hidden pump appeared |
| §4 on the S7 (A) and S21 (B), local network only | Paired; B received all of A's records. Three of the seven rows were edited (06:00, 09:30, and 13:00 as the control): the two expected reviews on both phones, none for the control. One was resolved on A and B followed |
| `ImportableFixturesTest` (API 26 and 35) | 12 of 12 passed. Includes every restored review resolved both ways, and all seven rows of §4 on two in-memory copies |

Two limits: only file 7's review was resolved by hand from an imported file, and the other four rows of §4 were not tried
on phones. Pairing used typed codes, not the cameras: the inviting phone had to close and reopen the app to reach manual
entry for the response (PT-0047).

## 6. Regenerate

`PUMPING_FIXTURE_DIR=<folder> PUMPING_FIXTURE_ANCHOR=2026-12-23` with
`:app:testDebugUnitTest --tests '*ImportableFixturesTest*'` in the GUI identity. The records come from the followup 18
generators and the app's own exporter. Bag and stock-movement IDs are random, so a new file has the same records but a
different checksum. The delivered files are named copies of `pumping-fixture-*.json`.
