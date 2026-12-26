# GUI track documents (`dev/gui`)

| Document | Purpose |
|---|---|
| [../TRACKER_PRODUCT_ARCHITECTURE_AND_ROADMAP.md](../TRACKER_PRODUCT_ARCHITECTURE_AND_ROADMAP.md) | Product architecture and roadmap (owner-approved 2026-12-15), with the GUI reconciliation status |
| [SETTINGS_MIGRATION.md](SETTINGS_MIGRATION.md) | **Current work:** Profile-to-Settings inventory and mapping, checkpoint status, and the GUI decision/status register (adopted, provisional, deferred) |
| [ADAPTIVE_SETTINGS.md](ADAPTIVE_SETTINGS.md) | **Adaptive Settings standard** (every route and nested detail), route inventory and per-route acceptance matrix; release gate PT-0040 |
| [GUI_STANDARD.md](GUI_STANDARD.md) | **Permanent GUI architecture and design standard**: the four adopted goals, component roles, choice-group and contrast rules, provisional choices and phase gates. Read first. |
| [APPLICATION_SHELL.md](APPLICATION_SHELL.md) | Application shell, real Settings, appearance preferences (keys, backup, upgrade and downgrade), the tab-visibility plan and the Phase 3 handoff |
| [CONFLICT_REVIEW.md](CONFLICT_REVIEW.md) | Followup 21, awaiting owner review: conflict review design, per-kind inventory of data, actions, effects and gaps |
| [SYNTHETIC_SCENARIOS.md](SYNTHETIC_SCENARIOS.md) | Optional debug tool (followup 18): synthetic owner testing scenarios: inventory, isolation design (scenario host), coverage matrices and the owner guide |
| [OWNER_BACKUP_PAIRS.md](OWNER_BACKUP_PAIRS.md) | Followup 23, awaiting owner review: realistic backups of two caregivers' phones, with exact steps for one and two phones |
| [OWNER_TEST_FIXTURES.md](OWNER_TEST_FIXTURES.md) | Followup 19, awaiting owner review: ordinary importable backups with invented records and conflict reviews |
| [VISUAL_REGRESSION.md](VISUAL_REGRESSION.md) | Visual regression check, fixtures, baselines and the explicit approval workflow |
| [DESIGN_LAB.md](DESIGN_LAB.md) | Candidate design standard, the recorded owner review, provenance and the native-versus-custom component mapping |
| [EXPRESSIVE_MIGRATION.md](EXPRESSIVE_MIGRATION.md) | Compose / Material 3 Expressive dependency migration, licences, F-Droid notes, native-vs-custom mapping |
| [NEXT_PROTOTYPE_BACKLOG.md](NEXT_PROTOTYPE_BACKLOG.md) | Historical prototype backlog (followups 13–15) and phase status |
| [../VERSIONING.md](../VERSIONING.md) | GUI identity, `-gui` versions, staging and retention |

**Latest owner-reviewed build:** 1.6.32-gui / code 59 (source `8406c95`, SHA-256 `9129169c…7108d`). Recorded in DESIGN_LAB.md.

**Latest delivered (owner reviewed on phone and tablet, 2026-12-18; provisional Settings parity approval):** 1.6.37-gui / code 64 (source `001984a`, SHA-256 `cfe30b57…8f96`). Earlier: 1.6.34-gui / 61.

**Latest delivered and owner reviewed (2026-12-19; Settings migration provisionally accepted):** 1.6.38-gui / code 65 (source `ac216ee`, SHA-256 `06b192d8…c76d`).

**Delivered 2026-12-19:** 1.6.40-gui / code 67 (source `fde7d24`, SHA-256 `6088be5e…5583`): synthetic scenarios (followup 18). The owner reviewed its conflict cards (2026-12-21; NEXT_PROTOTYPE_BACKLOG.md).

**Awaiting owner review:** followup 19, importable owner test fixtures (OWNER_TEST_FIXTURES.md). No new APK.

**Latest delivered, partly owner reviewed (2026-12-26: conflict review accepted; import page, backup pairs, two phones and tablet not reported on):** 1.6.42-gui / code 69 (source `415d8a4`, SHA-256 `7e38bf04…a794`; no physical device checks): import page and clearer reviews (followup 23), paired import and sync-time fixes (followups 22, 22a). Guide: [OWNER_BACKUP_PAIRS.md](OWNER_BACKUP_PAIRS.md).

**Before that:** 1.6.41-gui / code 68 (source `43bfd58`, SHA-256 `651a3600…a5e5`; physical phone checks outstanding): conflict review redesign (followup 21) and the PT-0045 import fix (followup 20). Guide: CONFLICT_REVIEW.md §6.

**Integration:** carry `docs/gui/` forward with the GUI branch; do not merge the lab into main without owner approval.
