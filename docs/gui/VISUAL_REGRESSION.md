# Visual regression testing (GUI goal 4)

**Status:** working. Adopted 2026-12-17 (followup 15). The current references are **candidate** baselines. They become approved when the owner approves the build that introduced them.

## What it is

- **Rendering:** JVM screenshot tests with Robolectric native graphics (`@GraphicsMode(NATIVE)`, Robolectric 4.16.1, SDK 35). They render real text (Roboto) and real Compose drawing. No device, emulator or extra dependency is needed.
- **Code:** the cases live in `app/src/guiLabTest/java/app/pumping/ui/visual/`, and the comparison in `VisualCheck.kt`.
- **References:** reviewed PNGs in `app/src/guiLabTest/visual-baselines/<case>.png`.

## Run the check

```
dev-builds/gui-work/gradle-gui :app:testDebugUnitTest --tests 'app.pumping.ui.visual.*'
```

(`gradle-gui` is the GUI-identity Gradle wrapper; its equivalent is `./gradlew -PpumpingGuiDevelopment=true … :app:testDebugUnitTest`.) The cases also run as part of the full GUI unit test task.

**Results:**
- For every case, the run writes `<case>-actual.png` to `app/build/visual-regression/`.
- When a case fails, it also writes `<case>-reference.png` and `<case>-diff.png`. The diff shows differing pixels in red over a dimmed copy of the reference.

**Failure rules:**
- A pixel differs when any ARGB channel differs by more than **3**.
- A case fails when the image size changes, or when more than **0.01 %** of its pixels differ.

**Why these thresholds:**
- Unchanged reruns on the reference environment are pixel-identical: 0 differing pixels in every case (2026-12-17).
- A deliberate 2 dp change to the selection-check size changed 1,439 to 4,586 pixels (0.10 % to 0.32 %) in three cases and failed them.
- Changes that do not alter rendering are correctly not reported. Example: 1 dp more padding inside equal-width, centered choice cells.
- Evidence: `dev-builds/gui-work/foundation-evidence/intentional-change.txt` (local).

**Environment variation:**
- The references belong to the JVM renderer with its bundled fonts at the pinned Robolectric and SDK versions.
- After upgrading Robolectric, Compose or the JDK, an all-cases failure with uniform anti-aliasing differences is environmental.
- In that case, re-record the full set in one reviewed commit that names the upgrade. Never mix it with design changes.

## Fixtures (deterministic)

- **Time, locale and clock:**
  - time zone UTC and locale en-US are set per test and restored afterwards;
  - the lab clock is fixed (`LabClock.fixed`), so elapsed-time text is stable.
- **Appearance per case:** theme, light surface, group layout, palette, font scale (through `LocalDensity`) and window size (Robolectric qualifiers, xhdpi) are explicit.
- **Data:** synthetic lab records only. No owner data, screenshots or health records are used.
- **Rendering stability:** capture happens after the composition is idle. The cases avoid indeterminate (infinite) animations.

## Cases

Cases cover distinct layouts and states rather than every combination:

| Case | What it covers |
|---|---|
| `choice-groups-w296-font13-dark`, `choice-groups-w296-font20-light` | Connected choices at the phone width that failed in 1.6.32 (Light surface, Theme, Layout, Unit) |
| `gallery-dark`, `gallery-w360-font13-dark` | Component Gallery top (real appearance, dark Pink Harmony), and narrow at font 1.3 |
| `gallery-full-light-teal-mono-mosaic` | Whole Component Gallery (3200 dp tall) in light Linen, Teal, Mosaic, monochrome icons: every family, the isolated group/icon style comparisons and appearance controls |
| `playground-root-dark` | Tracking playground root |
| `pump-preview-dark`, `pump-log-dark` | Real Pump screen over synthetic records; demo log form |
| `dialog-discard-dark` | Standard discard dialog (custom dialog hierarchy) |
| *(removed in followup 16 CP3: `lab-root-dark`, `lab-appearance-light-linen-mosaic`, `component-standard-w360-font13-dark`; their simulated pages no longer exist)* | |
| `settings-root-dark`, `settings-appearance-light-paper-mosaic`, `settings-appearance-w320-font20-dark`, `settings-expanded-light-standard-flow` | Real Settings (shell and Pumping rows): compact root, Appearance light Paper Mosaic, narrow 320 dp at font 2.0, expanded two-pane at 1138 dp |
| `settings-profile-expanded-dark`, `settings-journey-expanded-light-linen`, `settings-storage-expanded-dark`, `settings-storage-compact-font15-dark`, `settings-savings-compact-light` | Followup 17: Profile page and nested Journey & goal beside the list (CP2); Storage durations expanded and compact at font 1.5, Savings assumptions compact light (CP4); `settings-pumps-expanded-dark`, `settings-pump-editor-expanded-light`, `settings-pumps-compact-font15-dark`, `settings-formulas-compact-light-mosaic` (CP5); `settings-backup-expanded-dark`, `settings-backup-compact-font15-light`, `settings-about-compact-light` (CP6; fixed version text); `settings-legal-expanded-dark`, `settings-legal-chooser-compact-dark`, `settings-legal-reader-compact-light` (CP7); `settings-sync-expanded-dark`, `settings-sync-compact-light`, `settings-conflicts-compact-dark` (CP8; real screen, sync off). `settings-root-*`, `settings-expanded-*` and `settings-w711-*` were re-recorded for Profile on top (CP2) and the removed Comparison section (CP3) |
| `review-*` (20) | Followup 21: Conflict review over real engine reviews of the invented scenarios: list, every main comparison, outcome dialogs, backup review, long name, two panes; saved pump from a backup (followup 23). Candidates, owner approval pending |
| `import-*` (7) | Followup 23: import page before pairing, while paired, refused, done, Replace confirmation, wide, and fonts 1.3 and 1.5. Candidates, owner approval pending |

## Updating references (explicit approval only)

The check never writes references. A missing reference fails, with instructions. To change a reference deliberately:

1. Make the intended visual change and run the check. Review every `-actual.png` and `-diff.png` in `app/build/visual-regression/`.
2. Record:
   ```
   dev-builds/gui-work/gradle-gui :app:testDebugUnitTest --tests 'app.pumping.ui.visual.*' -PvisualRecord=true
   ```
   Restrict `--tests` to the affected cases where possible.
3. Inspect the changed PNGs (`git diff --stat app/src/guiLabTest/visual-baselines`). Commit them with the code change, saying why the appearance changed.
4. References that follow an owner-reviewed design change are approved with that build. Until then they are candidates.

## Repository policy

- **Committed:** the reference PNGs are small, synthetic and sanitized test fixtures (about 1–2 MB in total), so they are committed.
- **Not committed:** generated outputs under `app/build/` are never committed.
