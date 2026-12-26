# Backup pairs from two caregivers' phones (followup 23)

Five ordinary backups with invented records, for **Pumping GUI 1.6.42** or newer. None contains a review: every review below comes
from what you do. Times are US Central; the last day is 23 December 2026.

**Development app only.** Check that the app is called **Pumping GUI**. Never use your daily Pumping app.

| File | What it is | Pumps | Feeds | Bags | Saved pumps | Formulas |
|---|---|---|---|---|---|---|
| `pair1-phone-a.json` | Five weeks on phone A | 79 | 34 | 4 | 2 | 1 |
| `pair1-phone-b.json` | A month on phone B, never shared with A | 23 | 61 | 2 | 1 | 1 |
| `pair1-old-phone.json` | Phone A's previous phone, used one more night | 50 | 23 | 3 | 2 | 1 |
| `pair2-phone-a.json` | Phone A, four days after both phones started from one backup | 47 | 46 | 3 | 2 | 1 |
| `pair2-phone-b.json` | Phone B, the same | 47 | 45 | 3 | 2 | 1 |

**Units:** amounts below are in mL. A new installation shows ounces: choose mL in Settings → Units & time format.

**To import:** Settings → Backup & restore → Import backup, and pick the file. A page opens. Nothing is stored until you
choose **Merge into these records** or **Replace all records** on it.

## One phone (about 6 minutes)

The phone must not be paired. If it is, unpair it in Settings → Synchronization.

| Do | Expect |
|---|---|
| 1. Import `pair1-phone-a`, **Replace all records**, save the safety backup, confirm | 79 pumps, 34 feeds, 4 bags. No reviews |
| 2. Import `pair1-phone-b`. Read the page before you tap anything | 23 new pumps, 61 new feeds, 2 new bags, 1 new saved pump, 1 new formula. It announces 4 reviews |
| 3. **Merge into these records** | 102 pumps, 95 feeds, 6 bags, 3 saved pumps, 2 formulas. 4 reviews, with a button that opens them |
| 4. Open the reviews | Two bags numbered #1, two numbered #2; one feed (23 Dec 20:00) and one pump (23 Dec 19:30) that both people logged |
| 5. Settle them. Try **Keep both** and **One pump: keep 110 mL** | Each **One …** choice removes one record; Keep both removes none |
| 6. Import `pair1-old-phone` | Merge is not possible: 1 pump and 1 saved pump differ. Nothing changed. Leave the page |

Reviews about an older copy of a record need a paired phone, because only then is there a shared history to protect.

## Two phones (about 10 minutes)

**Pair 1, two separate histories**

| Do | Expect |
|---|---|
| 1. **Each phone:** Replace with its own file (`pair1-phone-a` on A, `pair1-phone-b` on B). Log one pump of your own on each, at a time of day that is free | A: 80 pumps, 34 feeds. B: 24 pumps, 61 feeds. No reviews |
| 2. **Both:** Settings → Synchronization. Turn **Remote synchronization off** and leave **Local network (IP)** on. **Enable synchronization and pair** | |
| 3. **A:** Show invitation QR. **B:** Scan pairing QR, approve. **A:** Scan response, approve. **Both:** **Merge records** | Both phones: 104 pumps, 95 feeds, 6 bags, 3 saved pumps, 2 formulas, and the 4 reviews above |
| 4. Settle the reviews on one phone. Use **Keep both** for the counts below | They disappear on the other phone too |
| 5. **A:** import `pair1-old-phone` and **Merge** | Pumps: 1 new, 47 already here, 1 to review, 1 deleted. Feeds: 2 new, 20 already here, 1 deleted |
| 6. Look at both phones | 105 pumps, 97 feeds. 2 reviews: the pump of 6 Dec 06:30 (125 mL here, 106 mL in the backup), and **Hand pump** (hidden here, in the list in the backup) |
| 7. Settle both, then import `pair1-old-phone` again | Adds nothing and asks nothing: you already decided |

**Pair 2, one history that split**

| Do | Expect |
|---|---|
| 1. **Both:** unpair. **A:** Replace with `pair2-phone-a` | 47 pumps, 46 feeds, 3 bags |
| 2. Pair as before. This time **B:** **Replace this device's records** and save the backup, then **A:** **Share this device's history** | B shows the same as A |
| 3. **A:** import `pair2-phone-b` and **Merge** | 5 new pumps, 4 new feeds, 3 to review |
| 4. Look at both phones | 52 pumps, 50 feeds, 3 bags. 4 reviews: pump 18 Dec 07:00 (130 or 115 mL), feed 18 Dec 17:00 (100 or 70 mL), **Wearable** (hidden or in your list), and a pump logged twice on 23 Dec 21:00 |
| 5. Settle them on either phone | The same result on both, and no other record changes |

**Another order, in versions after 1.6.42-gui:** import each Pair 2 file on its own phone, then pair with **Merge records**.
Expect 52 pumps and 49 feeds on both phones and 5 reviews. The missing feed was deleted on phone B and waits for its review.
**Wearable** is marked **Needs review** in My pumps, and the pumps logged with it stay in the lists. In 1.6.42-gui and older, 22
pumps are missing until you decide (PT-0053).

## How the files were made and checked

`BackupPairs.kt` logs the records on real stores and moves them between phones with export and import. `BackupPairsTest` performs
every step above, except scanning and pairing codes, on two stores and checks each number and record. To check the delivered
files: `PUMPING_DELIVERED_PAIRS=<folder>` with `--tests '*BackupPairsTest*'`. To make new ones: `PUMPING_PAIR_DIR=<folder>`. Bag
and record IDs are random, so new files have other checksums.
