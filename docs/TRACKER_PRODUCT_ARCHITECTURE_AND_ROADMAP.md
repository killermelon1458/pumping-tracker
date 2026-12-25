# Tracker Product Architecture and Development Roadmap

**Date:** December 15, 2026  
**Status:** Owner-approved product direction; implementation architecture subject to source audit.

## 1. Product direction

Pumping Tracker will evolve into a shared foundation capable of producing multiple independently distributed Android tracking applications from one maintained codebase.

The immediate objective is to deliver a separate Elimination Tracker application while preserving Pumping Tracker and its existing functionality, application identity, data and upgrade compatibility.

The architecture should also accommodate a future combined tracking application. Producing a combined product should primarily require selecting the appropriate feature modules and product configuration, rather than duplicating or substantially rewriting the shared infrastructure. Combining existing installations or datasets is not a V1 requirement.

Development remains driven by actual caregiver needs. Sleep tracking and other hypothetical tracking domains are deferred until there is a demonstrated use case. Stash functionality remains supported even if the owner's household does not currently use it. Rebranding is not a priority.

## 2. Architectural direction

Maintain a single Git repository initially. Do not fork Pumping Tracker into independently maintained codebases or introduce a separate library publishing workflow prematurely.

Prefer build-time product configuration using Android's Gradle product flavors, separate application entry modules, or an appropriate combination selected after inspecting the current source. The intended architecture separates:

- **Shared foundation:** application shell, navigation, settings, reusable UI, child profiles, storage and backup infrastructure, synchronization engine, transport coordination, pairing, encryption and relay lifecycle management.
- **Tracking modules:** domain-specific record definitions, validation, persistence integration, editing, history, statistics, synchronization behavior and backup representation.
- **Product configuration:** application ID, display name, icon, theme, supported modules, default navigation and product-specific resources.
- **Local preferences:** visible tabs, ordering and other presentation choices within the features supported by that product.

Prefer explicit, typed feature contracts and a product-level composition root. Use runtime configuration for presentation preferences, not as the sole boundary between independent products. Product-specific checks should not proliferate through the shared infrastructure.

Physical Gradle library extraction should be incremental and justified by actual coupling and reuse. An internal logical module boundary is acceptable before extraction. Do not force unrelated tracking domains into a universal record schema.

## 3. Shared synchronization and data boundaries

Both products must consume the same maintained synchronization engine, encryption implementation, transport adapters and coordinator wherever applicable. Future performance, reliability and security improvements should require one shared implementation change, not parallel product-specific fixes. Installed applications receive those improvements through their respective subsequent builds and updates.

V1 products have independent application identities, databases, settings, credentials, cryptographic identities, pairing relationships and relay registrations. Do not introduce cross-application synchronization or automatic shared storage.

Define explicit dataset/product compatibility and supported record types. Incompatible peers and backups must be rejected safely, or handled through explicitly specified compatibility rules. Unknown record types must never be silently discarded while reporting successful full reconciliation. Hiding a supported tab must not disable its record processing, synchronization or backup participation.

Design feature composition so a future combined product can reuse the same module implementations. Importing or merging data from previously independent applications, cross-product pairing and shared child profiles are separate future requirements, not prerequisites for a combined build.

Preserve existing Pumping database migrations, native and legacy backup compatibility, synchronization correctness, signing identity and upgrade behavior throughout the transition.

## 4. Development priorities

### Phase 1 — Complete privacy and release-related functionality

Complete Pumping's integration of the existing authenticated ARQS identity deletion operation. Ensure remote activity stops safely, deletion is confirmed before credentials are discarded, local tracking records and direct synchronization remain intact where applicable, and a deleted relay identity is not silently recreated.

Finalize the General Privacy Policy, Consumer Health Data Privacy Policy and Terms of Service. Make the applicable documents accessible within the application and public project documentation. Provide clear support and privacy request instructions using support@voidpoint.us.

Resolve remaining privacy request, consent, retention and incident-response requirements as applicable. Verify actual behavior against published statements. Document unresolved legal or operational release blockers; this roadmap does not itself establish legal compliance or authorize publication.

Exportable deletion recovery credentials, future ARQS administrative deletion enhancements and private-server access controls remain separate ARQS development work. Do not make those particular implementations dependencies of the second tracking application.

### Phase 2 — UI refresh and architectural preparation

Audit the existing application architecture before choosing concrete module boundaries. Identify coupling to pumping-specific records in the application shell, navigation, settings, Room database, synchronization journal, record codecs, backup formats and statistics.

Complete the planned UI refresh. Move Settings to an upper-right entry point, remove Profile as a permanent bottom navigation tab, and place profile management within Settings or another appropriate shared destination.

Introduce configurable tab visibility and ordering as local presentation preferences. Preserve underlying functionality and data when a tab is hidden. Do not impose an arbitrary tab count limit before testing smaller displays and accessibility font sizes.

Establish reusable navigation, history, settings and feature-registration conventions. Introduce the product configuration and shared composition boundaries needed by the second application without undertaking an unnecessary comprehensive rewrite.

Qualify the refreshed Pumping application against its existing features and supported upgrade paths before proceeding to the second product.

### Phase 3 — Elimination Tracker V1

Create an independently installable Elimination Tracker product using the shared codebase and foundation.

Treat elimination as the domain boundary, with elimination communication as the initial feature. Determine the detailed logging workflow with the intended caregiver before implementing it. Prioritize quick recording of successful urination and bowel movement catches and meaningful daily history and counts.

Allow future expansion to ordinary elimination and diaper tracking without requiring it in V1. If pee and poop are recorded together, their outcomes should be capable of differing. Do not present a success rate unless sufficient information about attempts and misses is recorded.

Integrate the new record types with persistence, editing, deletion, statistics, backup and synchronization. Provide accurate product-specific privacy disclosures. Verify independent installation alongside Pumping, storage and credential isolation, pairing compatibility and shared infrastructure behavior.

### Phase 4 — Deferred synchronization improvements

Large-dataset synchronization optimization is deferred until after the initial Elimination Tracker product is available. The current engine is sufficiently useful for everyday synchronization; occasional slow but correct and resumable transfers do not justify delaying the second product.

**Status confirmed from source, 2026-12-24 (followup 23): still deferred.** What exists serves correctness and bounded work, not large datasets:

- only changes the peer has not confirmed are selected, by a database query, and sent again after an interruption;
- a pass sends at most four changes over the local network. Each change is a message of its own;
- the relay inbox is read in up to six slices of two per pass (followup 22);
- pairing with Replace sends one checkpoint in resumable 24 KiB parts;
- duplicate detection compares only records that are close in time.

Not present: several changes in one message, compression, compaction of the journal in the running app, or projecting only what changed. Every received change projects the whole history again. Measured: 270 imported records took 34 seconds over the local network and 136 seconds over the relay.

Future performance work should investigate useful-record latency, overall convergence time, batching, transport overhead and recovery behavior without sacrificing correctness. Implement improvements in the shared foundation so both products inherit them in future releases.

Bluetooth and independent transport development are lower priority for the primary development track. They may continue in parallel when agent capacity, hardware availability and coordination permit. Do not allow experimental transports to destabilize the existing production synchronization path or delay the second application.

Deferral is not abandonment. Data-loss, security, privacy or correctness defects still take precedence when discovered.

## 5. Acceptance and maintenance principles

- Preserve the established Pumping application ID and signing/upgrade compatibility.
- Both products can be installed simultaneously and operate independently.
- Product feature selection is centralized; no duplicated synchronization engines or permanent product forks.
- Shared infrastructure changes are tested against both product configurations once both exist.
- Feature-specific tests cover record semantics, migrations, backups, synchronization and deletion.
- A future combined configuration can compose existing modules without rewriting their domain implementations. A lightweight combined-build smoke test may be useful once the second product exists, but a public combined product is not required.
- Follow established development versioning, build provenance, hardware coordination and release authorization procedures.

## 6. Decisions intentionally deferred

Exact Gradle module layout, feature-registration interfaces, database composition strategy, dataset compatibility identifiers, Elimination Tracker branding, Android application ID, detailed EC interaction design, future combined-product migration and public release timing remain to be resolved through the source audit and caregiver feedback.

This document records the agreed product direction and priority order. It does not authorize immediate implementation of every phase, changes to the deployed ARQS service, publication or release.

## 7. Reconciliation status (GUI track, 2026-12-17; updated 2026-12-18, followup 17)

*Added on `dev/gui`. §1–6 above are the owner-approved text of 2026-12-15, copied unchanged from the primary worktree's untracked copy. That copy itself is untouched.*

This roadmap remains the product-level authority. The GUI work refines **Phase 2 ("UI refresh and architectural preparation")**. The detailed GUI decisions are in:
- [gui/GUI_STANDARD.md](gui/GUI_STANDARD.md): the four permanent design goals, component standard and gates;
- [gui/SETTINGS_MIGRATION.md](gui/SETTINGS_MIGRATION.md): the Settings inventory, mapping and the decision/status register;
- [gui/APPLICATION_SHELL.md](gui/APPLICATION_SHELL.md): shell, Settings, appearance preferences, tab visibility plan.

**Phase 2 status.** Statuses are Implemented, Partly implemented or Not started. Implemented on dev/gui means delivered to the owner for review, not merged into main or released.

| Phase 2 item | Status |
|---|---|
| Upper-right Settings entry | **Implemented**: a gear on every tab's header row; 1.6.34-gui |
| Profile management within Settings | **Partly implemented**. Followup 16 moved access to every Profile function into Settings (owner provisionally approved, 2026-12-18). Followup 17 added a Profile category at the top of Settings (CP2) and retired the Profile tab and OG Profile (CP3, authorized) |
| Adaptive Settings (every route and nested detail) | **Implemented** in 1.6.38-gui (followup 17). Owner **provisionally accepted**, 2026-12-19. Release gates remain in gui/ADAPTIVE_SETTINGS.md §4.8; polish is in gui/NEXT_PROTOTYPE_BACKLOG.md |
| Configurable tab visibility and order | **Not started**. Planned design in APPLICATION_SHELL.md; separate approval |
| Shared navigation/settings/feature-registration conventions; product configuration | **Partly implemented**: `ui.shell` and `ui.foundation`, product identity and palette default. No module split yet, by design |
| Qualify the refreshed app before the second product | Ongoing per build |

**Sequencing changes since 2026-12-15:**
- **GUI ahead of the second product.** The GUI work was split into prototypes (1.6.29–1.6.32-gui), then the foundation and shell (1.6.34-gui), then the comprehensive Settings migration (followup 16).
- **Next (followup 18, authorized 2026-12-19):** reusable synthetic owner testing scenarios (gui/SYNTHETIC_SCENARIOS.md).
- **Still to come:** after followup 17, the next phase is the real Pump/Feeding/log components (shared components, Harmony, familiar layout). Then, each separately: the Stash workshop (including Deep freezer discovery), the reminder refresh, the conflict-review workshop and synthetic conflict fixture, and the savings cost helper. Each needs separate approval.
- **Phase 1 (privacy/release functionality)** is tracked by the primary track. Its legal and relay-deletion items are unchanged by GUI work.
- **Phases 3 and 4 are unchanged.** Elimination Tracker V1 has its own identity, data, synchronization and a build-time default palette. Synchronization performance and transports are deferred.
- **Still deferred:**
  - reminder synchronization and the reminder refactor;
  - PT-0032;
  - legal finalization, F-Droid reproducibility, main integration and release authorization.
