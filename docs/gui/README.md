# GUI track documents (`dev/gui`)

| Document | Purpose |
|---|---|
| [../TRACKER_PRODUCT_ARCHITECTURE_AND_ROADMAP.md](../TRACKER_PRODUCT_ARCHITECTURE_AND_ROADMAP.md) | Product architecture and roadmap (owner-approved 2026-12-15), with the GUI reconciliation status |
| [SETTINGS_MIGRATION.md](SETTINGS_MIGRATION.md) | **Current work:** Profile-to-Settings inventory and mapping, checkpoint status, and the GUI decision/status register (adopted, provisional, deferred) |
| [GUI_STANDARD.md](GUI_STANDARD.md) | **Permanent GUI architecture and design standard**: the four adopted goals, component roles, choice-group and contrast rules, provisional choices and phase gates. Read first. |
| [APPLICATION_SHELL.md](APPLICATION_SHELL.md) | Application shell, real Settings, appearance preferences (keys, backup, upgrade and downgrade), the tab-visibility plan and the Phase 3 handoff |
| [VISUAL_REGRESSION.md](VISUAL_REGRESSION.md) | Visual regression check, fixtures, baselines and the explicit approval workflow |
| [DESIGN_LAB.md](DESIGN_LAB.md) | Candidate design standard, the recorded owner review, provenance and the native-versus-custom component mapping |
| [EXPRESSIVE_MIGRATION.md](EXPRESSIVE_MIGRATION.md) | Compose / Material 3 Expressive dependency migration, licences, F-Droid notes, native-vs-custom mapping |
| [NEXT_PROTOTYPE_BACKLOG.md](NEXT_PROTOTYPE_BACKLOG.md) | Historical prototype backlog (followups 13–15) and phase status |
| [../VERSIONING.md](../VERSIONING.md) | GUI identity, `-gui` versions, staging and retention |

**Latest owner-reviewed build:** 1.6.32-gui / code 59 (source `8406c95`, SHA-256 `9129169c…7108d`). Recorded in DESIGN_LAB.md.

**Latest candidate (owner review pending):** 1.6.34-gui / code 61 (source `1b828a7`, SHA-256 `65acd2ed…1d2`): Phases 1–2, the shared foundation and the application shell with real Settings. 1.6.33-gui / 60 was superseded in device qualification (the dark Settings title had no contrast).

**In progress:** followup 16, the comprehensive Settings migration. Status is in SETTINGS_MIGRATION.md §1.

**Integration:** carry `docs/gui/` forward with the GUI branch; do not merge the lab into main without owner approval.
