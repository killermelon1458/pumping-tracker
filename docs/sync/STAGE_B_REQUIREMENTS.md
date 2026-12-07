# Stage B implementation contract — approved owner refinements

The current [Stage C consumer contract](STAGE_C_E2EE_INTEGRATION.md) governs library ownership, the security profile, pairing, carrier mapping and security-state integration. The Stage B logical data engine remains independent of that library.

Status: implementation authorized. This contract refines the authoritative [plan](../SYNCHRONIZATION_PLAN.md), superseding historical Stage A alternatives. Production security is not authorized by a logical JSON schema.

## Persistent changes and atomicity

Use Room9 with an explicit8→9 migration. Retain all existing IDs/values/FKs; remove the bag-number unique index, retain an indexed numerical label and add a stable origin qualifier. Do not renumber physical labels. Add journal/replica state, group receipts, causal heads/decision information, import provenance and conflict/hold persistence. SQLite change-key triggers cover cascades and direct validated import/maintenance mutations; a repository transaction captures final changed row values and commits its journal before completing. No network I/O in that transaction. Nested domain operations produce one atomic group. Failed validation rolls back both records and journal. Staging/projecting a remote group never creates a new authored echo.

The transport-independent engine operates only on trusted logical operations supplied by its caller/test harness. It is not an authentication API and must not be wired to a socket until Stage C's exact reviewed cryptographic profile exists. All-data dataset/origin/operation identities, origin sequences, explicit causal context and content hashes are persisted. Duplicate identity with different content is rejected. Missing predecessors/dependencies remain durably pending; highest received sequence is not a contiguous ACK. Reconciliation and resolution recompute from the persisted operation set independently of arrival order. No clock-based winners.

Correlated row groups stay atomic. Concurrent divergent same-record writes (including delete/edit) retain both entire transaction intentions and expose a last-agreed projection until explicit resolution. Independent records still progress. A durable resolution names the exact candidate versions; stale decisions reject. Concurrent incompatible resolutions remain reviewable. Ordinary causal deletion propagates and old snapshots remain suppressed.

## Unified conflict system

Structural conflicts and semantic candidates share one central review model and an accessible unresolved count. The [Production V1 plan](PRODUCTION_SYNC_V1.md) governs the warning placement and entry points. Keep Both, merge, selected intention and manual correction are explicit journaled decisions. Fingerprints use sorted typed IDs plus semantic content (excluding created/updated/scalar revision bookkeeping). An unchanged pair with a shared Keep Both decision does not reappear. Altered relevant content can create a new candidate. Never compare Pump with Feeding solely because their timestamps coincide.

Initial heuristic thresholds (version1; configurable in code only, tested at exact boundaries):

| Candidate | Threshold |
|---|---|
| Possible duplicate Pump | Start difference≤120s, active duration difference≤60s, total volume difference≤max(1mL,5% of larger volume). Both zero supported. |
| Possible duplicate Feeding | Start difference≤120s; exact method/source flags; bottle and optional nursing quantities compatible using≤max(1mL,5%) for known values. Unknown and measured zero are different. |
| Timed overlaps | Same activity type; positive recorded overlap≥60s. Feeding requires both saved ends; start-only is not a fabricated interval. Pump basic power span is labeled nominal when elapsedKnown=false. |
| Possible duplicate withdrawal | Same stable bag, same reason, equal absolute microliters, event-time difference≤60s; different operation IDs. |
| Colliding bag labels | Equal numeric labels on different stable IDs, regardless of origin. Allowed storage, reviewable presentation. |
| Possible duplicate bag | Storage-time difference≤120s, equal location, volume difference≤max(1mL,5%). |

Duplicate and overlap for the same pair should consolidate into one review item with reasons rather than two noisy warnings. Suggestions never execute automatically. Earliest event is the default survivor/time, with an alternative choice and manual edit. Merge never sums duplicate volume, intake, active time or withdrawals. Preserve notes present only on one side; if both notes differ, combine explicitly as separately attributed text. Preserve nullable quantities, formula snapshots and complete power phases. Mixed/source/timing changes must pass existing validators. Preserve/retarget related bag, phase, movement and withdrawal IDs atomically. Keep Both inventory decisions validate the resulting ledger; an invalid union cannot be marked resolved.

## Inventory representation

Retain authenticated operation facts even if competing withdrawals overdraw a bag. Record an explicit hold and show the actual discrepancy; held milk is excluded from available/spendable totals and blocked in standalone and Feeding withdrawals. Never clamp a negative proposal into a supposedly valid ledger or fabricate a credit. Feeding intake survives a disputed allocation. Stock correction, merge of duplicate claims, adjustment to the actual remaining amount and source-bag correction require explicit decisions and auditable atomic changes. Deleting a feeding does not refund stock. Deleting a bag preserves historical withdrawal identities/snapshots.

Duplicate numerical labels are allowed and disambiguated by stable origin; old records with unknown device provenance receive a deterministic historical qualifier based on stable identity, not a fabricated device claim. Same physical bag merging retargets dependent facts and historical references. Same physical withdrawal merging deduplicates the stock effect once; it does not sum withdrawals or consumption. Distinct bags/claims can be retained only when domain invariants hold.

## Imports, backups and local/shared boundary

Accepted imports have a durable import-event UUID, source format/version/digest, approval metadata and associated accepted changes. Repeated delivery of one import event is idempotent; repeating the same file cannot duplicate record/movement effects. No backup bytes/file paths/credentials in provenance. Linked import preview must distinguish new/identical/conflicting/deleted/restoration items and explain shared effects; explicit linked approval is required. Suppressed deletions are not implicitly restored. Confirmed restoration becomes reviewable against current shared intentions. Merge imports propagate normally; there are no secret per-record nonsharing flags.

Native7 is required to retain bag origins, durable decisions/import provenance and unresolved business alternatives. Continue native1–6/iOS import. Never export writer credentials, local next-sequence counters, trusted peers, transport tokens/cursors or secure envelopes. Native business-conflict snapshots must be self-contained; they are not packets or a way to clone a writer identity. Linked Replace is rejected unless the user explicitly separates the dataset; the separated dataset does not mutate the previous shared history. Local unlinked Replace remains available with existing confirmation/safety backup.

Applicable child/Journey values are a shared Room aggregate; initialize existing DataStore values once without changing local units/layouts/preferences. Pump Parts currently represents a local reminder deadline and remains local. Reminder rules, execution state, active timers/drafts and credentials are not shared. No reminder or navigation rebuild.

## Verification and milestones

The [reusable E2EE amendment](STAGE_C_REUSABLE_E2EE_ADDENDUM.md) adds mandatory Stage C deliverables. Stage B continues with trusted logical inputs and durable business receipts. Stage C must recover replay handling across authentication and Room commit without claiming atomicity across separate stores.

Use independent on-disk Room databases, reopen them between exchanges, and inject transaction failures. Test permutations, missing ranges, lost receipts, duplicate/different-content IDs, causal edits/deletes, concurrent resolutions, semantic threshold boundaries, Keep Both convergence, profile/bag identity, linked merges, inventory holds/corrections, native restoration and migration from8 plus supported earlier chains. Preserve old artifacts. Allocate a new development version only for the integrated migration/conflict-review build, then commit exact verified source and record its checksum. No production transport, ARQS dependency, public publication or signed-release key access.

Exact crypto library/profile/key lifecycle and validation remain Stage C gates. Initial trust is physical QR only; ARQS routing enrollment requires that trust. The separately hardened ARQS client artifact is a Stage E dependency, not an engine/local-work blocker.

## Checkpoint retention and repair

Stage B checkpoints are trusted logical inputs scoped to one dataset and causal cut. The caller may compact only after every active peer durably acknowledges the exact candidate digest. Compare the digest again in the same Room transaction that installs the checkpoint. Incomplete groups or unresolved reviews block compaction. Keep the complete current domain projection, deletion markers, durable decisions, import event summaries and coupled inventory edges. Drop superseded operation payloads and resolved review alternatives from the compacted dataset. Retain known operation receipts and content digests for deduplication. Journals and receipt hashes remain local; ordinary native exports contain neither.

Senders must identify receivers below the retained cut and offer checkpoint recovery before sending the tail. A checkpoint replaces a covered projection atomically and serves as the causal baseline for later operations. Replays across the cut either match a known durable receipt or are rejected without applying an effect. A receiver can retain already-staged tail operations whose causal contexts cover the full cut. If any local or staged work beyond the cut does not cover it, recovery leaves the journal intact and requires reconciliation. Recovery must not reset that writer or discard unpublished intentions. Revoked peers need an approved rejoin. Stage C implements authenticated acknowledgement collection, transport-sized checkpoint transfer and peer authorization. Cryptographic replay records have the separate retention policy specified by Revision 2.

Use gap intervals for sparse history and bounded operation batches for replay. Active payloads and checkpoint material remain subject to input/transport budgets. Measure large populated histories; there is no assumption that all valid histories fit one network message.
