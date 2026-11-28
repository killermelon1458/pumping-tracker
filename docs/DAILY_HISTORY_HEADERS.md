# Daily history headers —1.5.4-dev

Both Pump and Feeding use the same four equal-width slots: **Date · count · duration · volume**. Middle dots remain visible; volume retains its bold emphasis. Date uses the existing `EEE d MMM` format; singular/plural labels are pump/pumps and feed/feeds. Quantities use the existing Display Units preference and Volume formatter, including the application's existing `mL` casing. No tap-to-switch behavior.

## Totals and uncertainty

The header reads the same parent rows already grouped by local Start date on each screen. It does not create a new date-membership rule or count phases, bags or transactions as sessions.

- Pump duration is the sum of stored **activeSeconds**, divided by60 only after summing. It does not use elapsed Start–End spans or add power-pump phases again.
- Feeding duration uses saved End−Start in whole seconds, as in the existing FeedingTiming authority model, then sums seconds before whole-minute display. A missing End is unknown, not zero. End equal to Start is a known zero. Midnight/DST use stored instants; no new timing values are inferred or saved.
- Feeding intake uses the authoritative bottle total once, plus explicitly measured breastfeeding quantity where present. Mixed bottle components are not added again. Formula and unknown-source bottles still have known measured volume.
- Breastfeeding with unknown quantity makes intake incomplete even when bottle intake is known. Breastfeeding-only without measurement contributes no known numerical intake. Measured nursing zero is known zero.

| Contributions | Header |
| --- | --- |
| Every contribution known | Normal total, such as `85 min` or `24 oz` |
| Some known, some unknown, including within a combined bottle/nursing record | Known subtotal with `+` before unit, such as `85+ min` or `18+ oz` |
| None known | `— min`, `— oz` or `— mL` |
| Explicitly stored known zero | `0 min` / `0 oz`; known zero plus unknown is `0+ min` / `0+ oz` |

Volumes are summed as integer microliters before display conversion/rounding. Existing whole-minute rounding is retained; a known subtotal below one minute can therefore show `0+ min`, which is a rounded known subtotal, not missing timing. No statistics calculations or stored quantities change.

## Existing model limitations

Pump activeSeconds and volume are non-nullable. Valid new pumping sessions require positive active time; the model has no separate missing-duration flag. The header does not invent one or reinterpret stored zero as missing. Stored historical zero is displayed as a numerical zero. The same limitation applies to a historical non-nursing Feeding bottle total stored as zero: no field distinguishes an attempted/unknown bottle amount from recorded zero, so the stored value is retained.

Feeding has nullable End and nullable measured breastfeeding quantity, so those distinguish unknown from explicitly recorded zero. There is no separate persisted Feeding duration field: the header reads its saved timestamps, retaining the existing whole-second timing precision. It does not fabricate timing for start-only records.

## Layout and scope

`DailyHistoryHeader` is used by both tabs. Four weighted text slots keep identical horizontal positions regardless of missing data. Text wraps without ellipsis, line limits, shrinking fonts or hiding fields; unusually large totals/accessibility fonts may make the header taller. Separators have their own slots, and volume remains bold. Accessibility state descriptions identify complete, partially known and unrecorded totals.

Room8, native JSONv6, backup/import logic, reminders, navigation, editors, Stash and record data are unchanged. This revision adds only presentation helpers/tests and version/docs updates.

## Physical checks

Compare Pump/Feeding in both themes and Display Units, including singular/plural counts, missing timing, unknown/zero nursing and mixed feedings. Check narrow/landscape screens and larger fonts: all four fields and three dots must remain visible, with wrapped full values and no overlap. Confirm unit changes do not modify records. Verify a development upgrade preserves history, preferences and backups. Automated results/screenshots and the exact committed APK are retained in `dev-builds/1.5.4-dev/BUILD_INFO.md` and its verification folder.

Automated verification:474 host tests pass per variant,169 emulator/Compose cases pass,13 tooling tests pass; debug/release lint0 errors/20 existing warnings. New header tests include complete/partial/unknown/zero values, mixed/nursing combinations, integer-first conversion, DST/midnight timing, active-time semantics and equal-width wrapping at248dp with1×/1.6×/2× fonts. A real development APK upgrade preserves all synthetic rows/relationships/preferences and identical nativev6 exports; restart passes. Physical acceptance is not claimed.
