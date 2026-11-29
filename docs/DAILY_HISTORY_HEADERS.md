# Daily history headers —1.5.5-dev

Both Pump and Feeding use the same four fields, in order: **Date, count, duration, volume**.1.5.5 removes the middle-dot separators and equal-width columns from the functionally approved1.5.4 implementation. Fields use intrinsic text widths and evenly distributed spare space, with a minimum8dp gap. At normal phone widths/scales they occupy one compact line.

All fields use the same existing Material bodyMedium typography (14sp, two points below the previous16sp), with bold volume. The date keeps its existing `EEE d MMM` format and never wraps. Quantities, singular/plural labels and Display Units formatting remain unchanged, including `mL` casing. There is no tap-to-switch mode.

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

`DailyHistoryHeader` is used by both tabs. There is no outer padding or fixed/equal column width. Normal single-line height is20dp at default font scale, followed by the unchanged original8dp gap to the record tile. No decorative elements are added.

If the fields cannot fit, a standard FlowRow moves whole fields to another line with2dp vertical spacing, retaining their order and the accessibility font scale. Very long numeric fields may wrap within the available width, without ellipsis or line limits. Date is always one line; at exceptionally narrow widths/extreme text scales, its standard horizontal scrolling retains the full date instead of clipping or shrinking it. Accessibility descriptions still identify complete, partial and unrecorded totals.

Room8, native JSONv6, backup/import logic, reminders, navigation, editors, Stash and record data are unchanged. This revision adds only presentation helpers/tests and version/docs updates.

## Physical checks

Compare Pump/Feeding in both themes and Display Units, including singular/plural counts, missing timing, unknown/zero nursing and mixed feedings. Check narrow/landscape screens and larger fonts: all four fields must remain visible with no dots. Normal-size headers should be single-line; the date must stay unbroken. Larger-font fallback must retain full values without overlap or reducing the chosen font scale. Confirm unit changes do not modify records. Verify a development upgrade preserves history, preferences and backups. Automated results/screenshots and the exact committed APK are retained in `dev-builds/1.5.5-dev/BUILD_INFO.md` and its verification folder.

1.5.4 calculations/semantics are unchanged. Current1.5.5 verification results and screenshots are recorded in its versioned BUILD_INFO report; physical acceptance remains pending.
