# Synchronization Stage A — Source audit and design review

The later [Revision 2 consumer contract](STAGE_C_E2EE_INTEGRATION.md) governs library ownership, the security profile, pairing, carrier mapping and security-state integration. The Stage B logical data engine remains independent of that library.

Date: 2026-11-29. **Approved audit; original proposals below are superseded where noted by the owner decisions in Section14 of the authoritative plan. No production transport/security implemented.**

The authoritative requirements are [SYNCHRONIZATION_PLAN.md](../SYNCHRONIZATION_PLAN.md), read in full for this audit. This report refines implementation choices without superseding that contract. Approval of this report is a design gate, not approval to publish, change signing, deploy infrastructure, or rebuild reminders/navigation.

## 1. Baseline, evidence and conclusion

Pumping source audited: `3d48cd634cbfb8a2e9316511d039ba5e7ec7b423`, **1.5.6-dev/code25**, incorporating independent input units. Published **1.5.5/code24** remains the production baseline. Room is **8**, native backup **6**, min/target/compile SDK **26/36/37**. There were no tracked local changes at audit start; the owner's synchronization plan was untracked. All application findings below refer to that source state, not a reconstruction of an older APK.

ARQS source audited read-only: `killermelon1458/arqs`, commit `6b10e4355fa5eedca667f8e36e1fd07839a1a5f3`. Existing unrelated adapter/test modifications and untracked client work were present; none was changed or used as the interoperability contract. Server handlers/schemas, the authoritative Python API and the committed Kotlin client were inspected. No deployment, credentials or real tracking backup was accessed. ARQS source was not built in place because that would write into the read-only reference repository.

**Conclusion:** reuse the existing repositories, validators, IDs, Room transactions, backup parsers and Kotlin ARQS client. The app is reasonably prepared for synchronization at the domain level, but it does **not** yet have a sync engine, causal journal, secure identity, peer trust, transport adapters or durable application receipts. Existing scalar revisions and backup merge checks cannot substitute for those. The largest product gate is inventory reconciliation, followed by bag-number collisions and the security/pairing tradeoff.

The next implementation should start with the data foundation and fake-transport engine (B), then the secure local vertical slice (C), followed by the remaining direct transport/coordinator (D) and optional ARQS (E). Nearby hardware and crypto-library feasibility should be established early; they need not become separate builds. There is no reason to rewrite the app or create an APK for this audit.

## 2. What exists, and what is missing

| Foundation | Source-backed finding | Reuse / necessary change |
|---|---|---|
| Local data ownership | [PumpingApp](../../app/src/main/java/app/pumping/PumpingApp.kt#L9) owns Room and DataStore; all features work offline. | Retain. Sync failures must not block local saves. |
| Native record identities | [Database](../../app/src/main/java/app/pumping/data/Database.kt#L7), [Feeding](../../app/src/main/java/app/pumping/data/Feeding.kt#L14), [phases](../../app/src/main/java/app/pumping/data/PowerPumping.kt#L9) default to UUIDv4 strings. | Retain IDs and typed references. Do not use bag numbers, profile nicknames or event times as identity. |
| Imported identities | [LegacyBackup](../../app/src/main/java/app/pumping/data/LegacyBackup.kt#L59) preserves source IDs; imported bags use `legacy:bag:<source ID>`, movements retain event IDs. [LegacyFormat.id](../../app/src/main/java/app/pumping/data/LegacyFormat.kt#L184) accepts opaque nonempty strings, not only UUIDs. | Do not require every existing ID to be a UUID. Use `(dataset, entity type, opaque record ID)`; detect genuine collisions during bootstrap. |
| Relationships | Foreign keys use stable IDs; phase cascade, nullable historical links and audit snapshots already exist. | Preserve. Capture cascades and derived link changes in the same journal group; do not depend on an ORM observer noticing them later. |
| Mutations | [Repository](../../app/src/main/java/app/pumping/data/Repository.kt#L28) and [FeedingRepository](../../app/src/main/java/app/pumping/data/FeedingRepository.kt#L35) use Room transactions. | Add transactional journaling at these boundaries and every import/maintenance path. Do not duplicate domain validation in transports. |
| Version metadata | Feeding, formula and withdrawal have `created/updated/revision`. Sessions have wall-clock created/updated only; bags, movements, pumps and phases lack comparable causal metadata. | Keep metadata for compatibility; add causal metadata separately. Neither timestamps nor scalar revision counts detect concurrent writers. |
| Retry-safe stock requests | Feeding withdrawal request IDs and movement/reversal IDs are durable; retries check identity/content; intake edits do not redo stock removal. | Reuse this distinction. Standalone `useBag` currently generates a new movement ID on each call: add a caller-supplied command ID at the domain boundary. |
| Deletion suppression | [Deletions](../../app/src/main/java/app/pumping/data/Deletions.kt#L7) stores typed IDs; merges suppress deleted records and revoked allocations. | Preserve all markers. Add causal tombstone/provenance metadata, without retaining deleted personal contents indefinitely. |
| Backups | [Backup](../../app/src/main/java/app/pumping/data/Backup.kt#L10) exports a Room transaction snapshot; v1–v6 import and iOS compatibility are implemented. Conflicting records reject the whole merge. | Reuse parsing/validation and safety UI. Do not run repeated full backups as a sync protocol or treat rejection as conflict resolution. |
| Crypto/networking | [Manifest](../../app/src/main/AndroidManifest.xml) has notification/boot/alarm permissions, no INTERNET or nearby permissions; [dependencies](../../app/build.gradle.kts#L109) include no sync, crypto messaging or WorkManager library. | Future gated additions only; nothing added in Stage A. |
| ARQS Kotlin | Existing `us.voidpoint.arqs:arqs-kotlin:0.1.0` provides the actual protocol client. | Reuse; do not build another HTTP client from scratch. Security/bounds and packaging review remain before production use. |

### Entity and relationship map

- Session → optional pump profile (**RESTRICT** deletion); session → ordered phases (**CASCADE**); bag → optional originating session (**SET NULL**). Active seconds, elapsedKnown and phases are independent domain information and must round-trip exactly.
- Bag → movements (**RESTRICT**); balances are `SUM(delta)`, not independently stored totals. Bag number currently has a global unique index.
- Feeding → optional formula (**SET NULL**) plus immutable historical formula name. Breastfeeding occurrence and nullable measured quantity are distinct from bottle total/components.
- FeedingWithdrawal has nullable live feeding/bag/movement/reversal references (**SET NULL**) and persistent `feedingRecordId`, `bagRecordId`, movement identities, amount/time and label snapshots. These survive linked record deletion. Preserve the distinction between withdrawn and consumed volumes.
- Pump nickname is uniquely indexed with NOCASE. Formula names are checked case-insensitively in repository/import code, although there is no equivalent unique name index. Two offline profile creates can therefore conflict on names independently of their IDs.
- Legacy records are keyed by `(kind,id)` and preserve raw JSON, projection and import zone. Legacy metadata includes export-root snapshots and bag-number reservations; it is not all shareable tracking data.

These facts follow from [Room entities/DAO](../../app/src/main/java/app/pumping/data/Database.kt), [Feeding entities](../../app/src/main/java/app/pumping/data/Feeding.kt#L27), [pump profiles](../../app/src/main/java/app/pumping/data/PumpProfiles.kt#L13) and the exported [schema8](../../app/schemas/app.pumping.data.PumpDatabase/8.json). The current schema has twelve business/compatibility tables, no journal or peer tables.

### Mutation coverage that Stage B must close

| Current entry point | Atomic effects / required journal coverage |
|---|---|
| `saveSession` | Session insert/edit, optional complete phase-list replacement, new bags and ADD movements. Journal the final aggregate and precise new IDs. |
| `savePumpProfile`, `archivePumpProfile` | Profile content/status. Existing name uniqueness needs a distributed collision policy. |
| `addBag`, private `addBagInternal` | Bag identity/number, expiry and exactly one ADD movement. Keep as one domain action. |
| `useBag`, `transfer` | Withdrawal or bag location/expiry + zero-delta transfer movement. Actual event time is not edit causality. |
| `deletionPlan`/`delete` | Confirmed exact affected set, bag/movement and legacy suppression markers, optional session deletion, FK cascades/nulling, legacy link repair/reservations. Current stale-plan check is useful. A remote delete must carry its reviewed ID set, not rerun a broader cascade against newly discovered unrelated bags. |
| `saveFeeding` | Intake and optional multiple withdrawals/movements/audit links; one transaction. Existing repeated request IDs are idempotent. |
| `saveFormula`, archive/delete formula | Metadata/status; deletion preserves snapshots but nulls live references. `archiveFormula` reads before `saveFormula`'s transaction: introduce a base-version precondition rather than allowing a stale full-row edit to overwrite a simultaneous rename. |
| Delete feeding; unlink/reverse withdrawal | Feeding tombstone without a refund; unlink retains movement; explicit reversal adds RETURN and revision/audit references. Preserve exact semantics. |
| Native/iOS import, Merge/Replace | Parsers perform direct DAO writes inside transactions. Hook the accepted changes, not just editor calls. Replace clears deletion records, so it needs special linked-dataset handling. |
| `reconcileDeletedLinks`, `synchronizeLegacyReservations` | Called by imports, deletion and even **export**. [Backup.export](../../app/src/main/java/app/pumping/data/Backup.kt#L29) and [legacy export](../../app/src/main/java/app/pumping/data/LegacyBackup.kt#L460) can write compatibility state. Separate derived housekeeping from actual record/link changes; the latter must be journaled. Do not let exporting silently create untracked domain mutations. |
| DataStore writes | Journey child label/goal dates, storage defaults, cost estimate, parts schedule, local preferences, timers and alarms have no Room transaction/journal. Classify first; migrate only genuinely shared domain data. |

The production write-site search found DAO mutations in Repository, FeedingRepository, Backup, FeedingBackup and LegacyBackup; the deletion helpers invoked there also mutate DAO state. DAO access is public, so future write code can bypass a repository unless constrained. Introduce a transaction-scoped mutation API and code/tests preventing direct production mutations outside approved repository/import adapters. Room invalidation flows observe final state, not atomic intent, old values or origin; they are not a journal.

### Data that must not be confused with a shared domain

[Profile editors](../../app/src/main/java/app/pumping/ui/ProfileScreen.kt#L125) store `child`, `goalStart`, `goalEnd` in DataStore through separate writes. There is no child entity/multi-child identity. A shared journey/profile aggregate would need a Room row and atomic update; preserve current values during migration and review populated-to-populated differences. Stats should still be recomputed.

“Pump Parts” currently stores only `partsDays` and `partsAt`, a notification deadline—not an equipment-parts/service-history entity. Do not call that timestamp a replacement event or replicate a live alarm while claiming to share parts. Keep it device-local now; owner review must define any future shared parts domain. Stored bag expiry/location are shared record facts; default storage durations and savings-rate preferences can remain local unless explicitly chosen otherwise.

All three input preferences, Display Units, theme, clock format, editor layouts/picker style, end-time-entry preference, drafts, active/paused timers, alarm execution and transport credentials stay local. Device-local backup preferences are not automatically shared merely because a native export contains them. [INPUT_UNITS.md](../INPUT_UNITS.md) remains applicable.

## 3. Proposed data, causality and reconciliation design

### Design records (proposed, not implemented)

**ADR-A1 — Retain domain tables and opaque IDs.** Introduce auxiliary synchronization state; no app-wide model replacement. Signed operations use stable origin identities and unique operation IDs. Existing `revision` fields remain compatibility/UI metadata, not the reconciliation clock.

**ADR-A2 — Causal changes, not timestamp LWW.** One locally authored atomic change group receives a random operation UUID plus `(replica ID, writer epoch, monotonic sequence)` in the same Room transaction as its effects. A writer epoch is never reused after identity/counter loss. Record/aggregate heads reference the group and member identity; base heads and causal context identify concurrency. Signed 64-bit counters are exact integers (decimal strings on the draft wire). Wall-clock dates remain event/display metadata only. Gaps, identical payloads and concurrent heads are explicit; no "larger revision wins" shortcut.

An operation group can modify several aggregates. Prefer session+phases as one aggregate; feeding intake/source/timing as one; a formula or pump as one; linked bag/movement/withdrawal actions as transaction groups. This keeps correlated timing/volume fields out of unsafe automatic field merges. Merge concurrent disjoint **independent** field groups only after joint domain validation; otherwise retain alternatives. Concurrent edits to notes are not concatenated automatically. Same final values may coalesce without losing the causal heads needed for a later edit.

**ADR-A3 — Durable receipts and inbox staging.** Within one transaction, persist a received group's deduplication identity, full validated outcome and all domain writes OR its dependency/conflict staging state. On duplicate delivery return the recorded outcome. A same identity with different content is a protocol violation, not a new edit. Applied, already applied, pending dependency/conflict, permanent unsupported/invalid, and retryable outcomes differ. Pending is not "up to date". A durable pending receipt transfers responsibility only if the complete payload is safely retained and repair can retrieve it; sender retains its journal/checkpoint history.

**ADR-A4 — Scope is authorization.** Start with two mutually confirmed peers and one coherent all-tracking-data scope. No automatic onward trust or third-peer membership. Keep scope ID/epoch and dataset ID in authenticated messages from day one. Arbitrary per-field/category sharing is not safe without dependency/projection design. If owner chooses a Feeding-only interim slice, exclude feedings that have any withdrawal audit, even detached/historical, and disclose the excluded count; do not silently strip their Stash links. Include necessary formulas with explicit disclosure. This is an alternative gate, not an assumption that Stash can be omitted from final scope.

**ADR-A5 — Restore is a domain operation/rejoin.** Ordinary unlinked native/iOS backup behavior stays available. Linked Merge passes through a journal-aware import preview with existing tombstones and current causal heads; unknown histories create reviewable alternatives, not overwritten winners. Linked Replace must not erase journal/cursors/trust or clear shared deletion evidence. Recommend requiring an explicit separate dataset/fork for destructive historical replacement, or a reviewed restore-and-rejoin flow. An intentional restoration of a deleted entity should normally create a new ID with `restoresRecordId` provenance and remapped dependent IDs, not silently resurrect the tombstoned ID. Owner decision required before changing linked backup UX.

### Proposed persistence additions (next migration, not created here)

A **Room8→9 migration is likely necessary** for durable atomic journaling; final DDL waits for approved inventory policy. Logical tables may be consolidated where appropriate:

| Logical store | Purpose / principal constraints |
|---|---|
| Local replica/dataset state | Dataset ID, writer epoch, next sequence, enrollment/bootstrap generation. Unique origin sequence; initialize with keys carefully. Never backed up as identity. |
| Atomic journal groups and members | Immutable operation identity, origin dot, causal/base references, payload version/hash, retained payload or manifest. Changes and sequence allocation commit with the domain transaction. |
| Entity causal heads/tombstones | Typed opaque ID, known live/deleted/conflicting heads, content hashes, deletion coverage. Wrap all existing deletion markers; do not replace IDs or invent historical edit times. |
| Durable incoming groups/chunks and outcomes | Quarantine, dependency resolution, bounded complete-payload receipt, exact duplicate handling; unique operation IDs. |
| Peer progress and scoped stream state | Contiguous received/applied positions and explicit gaps, receipts, bootstrap cut and checkpoint generation. Global max(sequence) is not a valid acknowledgement. |
| Conflict alternatives/resolutions | Recoverable payloads, causal provenance, affected group/aggregate IDs, explicit resolution operations. Include inventory discrepancy state when approved. |
| Secure outbox/envelope references | Immutable encrypted bytes per envelope ID/peer/key epoch, retry budget and route-independent delivery state. Do not re-encrypt changed content under a reused nonce or packet ID. |
| Peer authorization metadata | Pinned key/public material, confirmed scope, revoked/paused state, device label; private keys/token storage separated and excluded from ordinary backup. |
| Shared profile/journey, if approved | Migrate only shared semantic fields from DataStore, retaining unrelated local preferences. Pump parts requires separate semantic approval, not a speculative entity. |

Use FK/indexes on typed entities, group/member identity, peer/scope/origin progress and unresolved dependencies. Remote intake is validated before DAO application; transport code never writes a bag directly. Add expected-base revision checks to local editing so a received change cannot overwrite an unsaved editor draft; preserve the draft and present Save conflict/reload/duplicate choices. Invalidation-driven recomposition alone is insufficient.

Identity/key provisioning cannot be one transaction with Keystore. Use a recoverable pending/active provisioning state, verify that the key alias and public fingerprint match before activating a writer, and allocate no operations under an incomplete identity. Lost key/counter mismatch pauses synchronization and requires re-pairing with a new replica epoch; records remain usable.

### Bootstrap, incremental exchange and repair

1. Pair/authenticate and mutually confirm scope before exchanging tracking summaries. Preview both populated histories. Preserve distinct IDs even when times/quantities look identical; no fuzzy deduplication.
2. At enrollment, seed causal state for existing live records, deletion markers and retained compatibility data in a Room transaction; this creates a current baseline, not fabricated historical authorship. Equal-ID equal-value baselines can coalesce while retaining provenance. Equal-ID differing-value rows become conflicts; a genuine imported ID collision may require explicit duplicate-as-new-ID repair of a complete related subgraph.
3. Take a consistent Room snapshot at journal high-water mark W. Stream a manifest and bounded chunks without holding a database transaction across networking. Keep writes after W in the journal and catch up after snapshot validation. A restore/bootstrap never resets an existing peer's accepted progress.
4. Exchange summaries and missing ranges. A scope has its own delivery stream/manifest; never treat deliberately withheld global operations as missing. Initial all-data scope avoids arbitrary selective gaps; any later projection must be explicitly versioned and prevent excluded-field leakage through causal metadata or legacy raw JSON.
5. Persist complete group/chunk receipt, verify hashes and limits, resolve dependencies, validate whole-domain constraints, and atomically publish. Large imports need a bounded group manifest and staged commit; do not arbitrarily split a coupled feeding/withdrawal group merely to fit a packet.
6. If an application ACK is lost, resend the same operation/envelope over any enabled route. Duplicate execution is suppressed by Room receipts, not by sockets/ARQS. ACKs are authenticated application messages, separate from ARQS ACK.
7. Periodically compare revision/tombstone roots (sorted manifests initially; a Merkle tree only if measured scale requires it). Compact payloads after accepted responsibility/checkpoint policy, retaining causal heads, conflict evidence and deletion coverage. An old peer outside retained history uses a fresh checkpoint/repair, never a blind reimport.
8. Unlink/revoke defines the retention quorum. For two peers, compaction normally needs both durable checkpoint acknowledgements; a deliberately retired peer is forced through authenticated rejoin. No time-only tombstone expiry: a year-old backup can still exist.

Deletion privacy is part of compaction. Current permanent deletion removes contents and retains IDs. A new journal must not quietly retain deleted notes forever. Retain hashes, IDs and causal tombstones, purge superseded sensitive payload/outbox blobs when safe, and use a tombstone/checkpoint repair response instead of requiring deleted creation payloads. Unresolved inventory evidence may need narrowly scoped retention with explicit disclosure. Already delivered or relay-cached ciphertext cannot be recalled reliably; TTL is not remote erasure.

## 4. Conflict policies and the Stash decision gate

| Domain / situation | Recommended policy |
|---|---|
| Independent creates | Union by stable typed ID; duplicate-looking distinct records remain distinct. |
| Causally later edit | Apply against matching heads after domain validation; remote replay does not increment a fresh local revision endlessly. |
| Same-field concurrent edits | Retain a conflict; resolution names all competing heads and becomes a new causally later operation. Whole-correlated-group choice for milk quantities/source/timing. No clock LWW. |
| Disjoint valid edits | Merge independent field groups only, with validator and provenance. If the combination violates a relationship, conflict instead. |
| Delete vs edit | **Superseded:** concurrent delete/edit remains unresolved with both intentions; user confirms deletion or retains/corrects the edited record. Causally valid deletion still propagates. Keep minimum recoverable evidence consistent with the approved deletion-privacy policy. Never drop an unrelated feeding or refund stock because a bag was deleted. |
| Concurrent resolutions | Preserve both if incompatible; a later explicit resolution includes both. No second "last timestamp wins" layer. |
| Profile rename/archive | Stable references persist. Name collisions need disambiguation, not implicit merging of physically different pumps/formulas. Preserve formula snapshots. |
| Phase edits | Atomic ordered parent routine. Never union two lists by position or double-count phases as sessions. |
| Imported source changes | Preserve retained raw fields/precision and projection provenance; do not infer unknown metadata or reinterpret original time zones. Unsupported ambiguous source data remains quarantined, not coerced. |

### Inventory proposal requiring approval (D1)

The current [InventoryLedger](../../app/src/main/java/app/pumping/domain/InventoryLedger.kt#L6) requires exactly one ADD and a valid running balance in `[0, initial]`, grouping equal event timestamps together. [Repository.useBag](../../app/src/main/java/app/pumping/data/Repository.kt#L172) checks the local remaining quantity. Database foreign keys do not enforce the aggregate balance. Existing native merge rejects a combined invalid ledger. All of this is correct for one replica; none resolves offline overspending.

Recommended direction: **offline capture plus an explicit bag hold/discrepancy**, not a silent winning withdrawal or an automatic credit. Retain every authenticated withdrawal candidate, feeding intake and stable operation identity. Maintain a deterministic last-agreed valid ledger projection; store disputed candidates outside that accepted projection and mark affected bags unavailable for further allocation. Show last-agreed balance, each pending request and the combined discrepancy. Exclude held bags from spendable totals and show the held amount separately, not as milk magically restored. The discrepancy is visible even if the arithmetic proposal is negative; never clamp it to zero.

Example: both devices last agreed on6oz; each logs4oz removal offline. Both local events initially succeed. After reconciliation, both show the same conflict set:8oz claimed against6oz, **2oz discrepancy**, last-agreed6oz on hold, zero spendable from that bag until review. Both feeding intake records remain intact and are counted by consumed amount. The6oz is a historical agreed balance, not a claim of current physical stock.

Resolution explicitly corrects an erroneous allocation/amount, identifies another real source, or records a verified stock correction with provenance. It does not change consumption automatically. Do not fabricate an additional bag or choose a phone's withdrawal by arrival order. Resolution references all relevant candidate IDs and propagates atomically. If another concurrent candidate arrives, reopen the conflict unless the resolution causally covers it.

This needs approved projection/query and backup changes; simply inserting negative deltas into today's movements table is unsafe. Candidate retention, accepted movement projection, nullable live withdrawal references and historical snapshots must be designed together. A multi-bag atomic group cannot publish a partly accepted stock operation: hold the dependency-connected inventory group and expose its allocation as pending, while preserving the independently meaningful feeding intake with an explicit conflict relationship. Removing an already projected candidate into a hold must not make its milk appear spendable. Reconcile the full candidate set against a deterministic causal base, not whichever device received a packet first.

Transfers also conflict: concurrent locations/expiry updates cannot be resolved using untrusted wall time. Keep conservative recorded expiry until resolution; preserve both location claims. Bag deletion removes active inventory but retains necessary withdrawal snapshots; no refund or feeding deletion. A deleted pump with retained bags only detaches the confirmed relationship. A remote cascade applies the explicit reviewed IDs, never all bags that happen to be linked at receipt time.

Alternative: an online single-writer bag or allocated withdrawal rights can enforce strict global prevention, but restrict offline use and add household friction. It is not equivalent to the preferred offline UX. Owner must choose before Stash replication is enabled. Engine-only Feeding tests may proceed without enabling unsafe dependent replication.

### Bag numbers are a second independent gate (D2)

Both offline phones can create a new bag numbered1; the existing unique index and backup import correctly reject that merge. Stable IDs alone do not solve this. Also, a device cannot know that **all shared bags** were deleted while its peer is offline. Its local empty inventory cannot safely authorize a global reset to1.

Preferred review option: retain existing numerical labels and add a stable origin-qualified disambiguator when sharing (e.g. `#7 · Kitchen` / `#7 · Travel`); UUID remains identity. This requires removing/reworking number uniqueness and related import/withdrawal snapshot validation, plus a native backup evolution. It changes the prior globally unique visible-number policy and therefore requires explicit owner approval; **not authorized by this audit**.

Alternative: preallocate disjoint numerical ranges/slots after pairing, with explicit user resolution of pre-existing duplicates. Global reuse/reset then requires coordinated proof or unused assigned rights, and cannot always behave like today's unpaired local allocator. Do not automatically renumber existing bags or use bag number as a relationship to avoid the decision. Until resolved, Stash replication remains blocked or uses the explicitly approved coherent exclusion scope.

## 5. Threat model and security design

The later [reusable E2EE amendment](STAGE_C_REUSABLE_E2EE_ADDENDUM.md) governs production security. Stage C delivers the reusable JVM library and independent specification alongside direct application integration. Earlier remote-first pairing alternatives are historical.

### Assets, attackers and trust boundaries

Assets: tracking notes/quantities/times and retained legacy source data; integrity of intake/inventory; deletion intent; peer trust/private keys and relay tokens; synchronization availability and truthful progress. Protect drafts/preferences locally and do not log tracking data.

| Threat | Required mitigation / remaining limit |
|---|---|
| Hostile LAN discovery, spoofed IP/MAC/hostname | Treat locators as untrusted. Authenticate pinned application keys before domain data; identity survives address/transport changes. |
| Malicious/compromised ARQS or TLS endpoint | Application E2EE and authenticated control/ACKs; independent pairing confirmation. Relay still sees routing, timing, sizes and may suppress delivery. |
| Link-code guessing/substitution; replaced QR | Expiring one-use invitations, explicit roles/scope/key binding and confirmation. QR scanned from the intended device is an out-of-band trust assumption, not magic MITM immunity. |
| Replay, duplicate or reordered envelopes | Context-bound authenticated envelopes, durable message and operation dedupe, gap-aware receipts; duplicate valid requests can recover lost ACKs. |
| Cross-dataset, recipient or scope confusion | Authenticated dataset/peer IDs, protocol/context, scope epoch, key epoch and message ID. Revoke locally before parsing business data. |
| Authorized but compromised caregiver | Domain validation/resource limits help integrity, but an authorized device can disclose data or submit plausible false records. E2EE cannot prevent this. |
| Lost/stolen device, key restore/counter rollback | Non-exportable or Keystore-wrapped keys, no identity backup, explicit re-pair after loss; don't promise hardware support everywhere. Signing certificate is unrelated. |
| Oversized/decompression/chunk flood | Bound HTTP reads, ciphertext/plaintext/group sizes, parsing depth, per-peer staged bytes and retries; no compression initially. Reject before allocating large buffers. |
| Stale backup/checkpoint and downgrade | Causal tombstones, authenticated repair and pinned minimum negotiated protocol/security profile; unsupported data cannot be silently ACKed as applied. |
| Permanent deletion vs cached history | Data-minimizing journal/outbox retention and clear disclosure that another authorized phone/relay may retain prior ciphertext/data. |

E2EE is not database or backup encryption. Current native files are plaintext and iOS Base64/XOR is obfuscation. No new claim of encrypted-at-rest tracking data is justified.

### Durable identity and secure messages (D3)

Propose a random installation replica ID, pinned identity signing key and authenticated recipient-encryption key set with explicit epochs. Registry binds replica ID to the verified keys; neither ARQS node/endpoint IDs nor Bluetooth/network addresses are application identities. Keep dataset ID separate from replica identity. Store secrets under `noBackupFilesDir` with a Keystore wrapping key as needed; journal counters are Room-transactional and excluded from ordinary backup. Current [allowBackup=false/extraction exclusions](../../app/src/main/AndroidManifest.xml#L5) already help, but explicit native exports must also omit all identity/trust/transport/progress state.

[Android Keystore](https://developer.android.com/privacy-and-security/keystore) supports protected key use, with hardware properties dependent on device/algorithm. A hardware-backed P-256 identity signature is a feasibility candidate; portable library-managed encryption keys may need Keystore wrapping. Do not assume API26 has every modern key-agreement algorithm in Keystore. Require API26 and Samsung runtime probes before selecting a provider. Never reuse the production APK key, ANDROID_ID or relay API key.

Security profile is **not frozen**. Shortlist a maintained reviewed asynchronous pairwise messaging implementation versus a standards-based independently encrypted envelope using HPKE plus explicit sender signatures (e.g. COSE). [Tink hybrid encryption](https://developers.google.com/tink/hybrid) is a candidate primitive, not a complete authenticated messaging protocol. [Tink Android](https://developers.google.com/tink/setup/java) has a compatible documented platform baseline, but dependency/provider/license validation and an integration spike remain. Avoid a home-grown KDF/nonce/handshake. The exact library/version, envelope construction and published crypto test vectors must be approved before C.

Critical tradeoff: [RFC9180 §9.7](https://www.rfc-editor.org/rfc/rfc9180.html#section-9.7) does not give recipient-compromise forward secrecy or general replay protection. Static-recipient HPKE plus signatures can support independent offline envelopes and authenticate them, but does not become a ratchet merely by rotating keys occasionally. If retrospective confidentiality after device-key compromise is required, select an established ratcheting protocol with bounded out-of-order/skipped-key support and compatible licensing. Do not implement an improvised ratchet. A non-ratcheting profile requires explicit owner acceptance of its limitation.

Never reuse ARQS credentials across server origins. Custom endpoint URLs and QR locator hints need parsing/length/address checks and explicit transport consent; scanning a QR must not silently enable Remote or contact an arbitrary relay. Reject redirects rather than forwarding tokens to a second origin. Invitations use creator-controlled bounded lifetime and atomic one-use consumption; after clock discontinuity/reboot an uncertain pending invitation should expire, not become a permanent credential. None of these rules makes record-edit ordering depend on a wall clock.

Persist encrypted envelope bytes before sending; resend them unchanged across transports. If a new envelope is needed, allocate a fresh ID and library-managed encryption randomness. Receipts bind to operation IDs and hashes, not an address. Valid duplicate envelopes return a previously recorded authenticated receipt without reapplying data. Key rotation must be authenticated by the old trust chain and prove possession of the new key; retain bounded old receive epochs for queued ciphertext until acknowledged/expired, with a clearly specified policy. Key loss requires a new replica/pairing. Unlink stops new sends and rejects revoked envelopes; it cannot erase previously received records. No automatic third-party enrollment.

### Secure QR and remote link code

**QR recommendation:** versioned invitation containing presenter identity/public encryption material, random256-bit invitation secret, one-use invitation ID, expiry, intended protocol/context and minimal optional locators. Avoid persistent discovery names containing the child's/device owner's name. Prefer a two-way QR confirmation: the responder QR binds both identities, roles, invitation IDs and proposed scope; the authenticated exchange proves both private keys and confirms both users' intent. No tracking data is released before mutual confirmation. An invitation secret must not be sent in plaintext over an unauthenticated socket. Expired/reused invitations and aborted partially paired state are removed. Direct camera support needs an optional camera permission/library reviewed in C, not mandatory for ordinary logging.

**ARQS code finding:** server [generate_link_code](https://github.com/killermelon1458/arqs/blob/6b10e4355fa5eedca667f8e36e1fd07839a1a5f3/arqs-server/app/services.py#L29) chooses six characters from uppercase letters+digits:36^6 possibilities, approximately31.02bits. It stores the code in a server row; [request/redeem](https://github.com/killermelon1458/arqs/blob/6b10e4355fa5eedca667f8e36e1fd07839a1a5f3/arqs-server/app/main.py#L517) has a configured lifetime and atomic single-use claim that immediately creates route(s), not application trust. No separate presenter confirmation or cryptographic identity binding is present in that handler.

Keep Generate/Enter code for route setup, then require a separately authenticated application step: a high-entropy invitation transferred by an independent channel, an established SAS verification protocol with both users comparing through an independent channel, or a reviewed PAKE using an additional secret **unknown to the relay**. Using the same server-visible code as the PAKE password does not solve the malicious-server threat. **Owner refinement:** remote-only initial pairing is not approved at all; physical QR trust must pre-exist ARQS route enrollment. Do not invent a six-digit comparison hash protocol here. Preferred initial remote UX is routing code followed by verification; the specific established library and confirmation presentation remain D3. Already QR-paired devices can sign/encrypt ARQS enrollment using pinned keys, without a new identity/pairing ceremony. Do not register/contact any relay until the user enables Remote.

## 6. Versioned protocol and ARQS integration

The companion [protocol draft](PROTOCOL_V1_DRAFT.md) defines logical messages, identities, outcomes, limits and synthetic vectors. It is a proposed contract, not a cryptographic implementation or a frozen interoperable v1. Backup version6, Room version8 and ARQS HTTP packet version1 are independent numbers; a future Pumping Sync v1 does not change ARQS packet version.

### Existing ARQS client to reuse

The committed [Kotlin client](https://github.com/killermelon1458/arqs/blob/6b10e4355fa5eedca667f8e36e1fd07839a1a5f3/apis/kotlin/src/main/kotlin/us/voidpoint/arqs/ARQSClient.kt#L24) already offers registration, key rotation/deletion, endpoint management, all link modes, send, node-scoped inbox polling and both ACK forms; [PARITY](https://github.com/killermelon1458/arqs/blob/6b10e4355fa5eedca667f8e36e1fd07839a1a5f3/apis/kotlin/PARITY.md) maps the Python API. It has coroutines/cancellation, redirect refusal, no automatic retries, metadata-only tracing, redacted credential representations and HTTPS policy. It deliberately has no outbox, application receipts, E2EE, persistent sync or automatic ACK. The optional conventions module is not an engine or security layer; no need to depend on it merely to send a custom opaque envelope.

Library build targets Java8 and uses Kotlin2.2.10, coroutines1.10.2, serialization1.9.0 and OkHttp4.12.0. Pumping also uses Kotlin2.2.10 and API26+, so there is no obvious language/minSdk incompatibility; actual dependency resolution/D8/Android26 runtime must still be checked in E. Reuse a pinned, reproducible artifact with POM/module metadata/checksums or a separately approved source module strategy; do not make the build depend on `~/git/arqs`. No upstream license file was found in the audited tracked source tree: confirm intended distribution/license before vendoring or publishing a dependency. This is a packaging decision, not grounds to rewrite the client.

The upstream [VALIDATION](https://github.com/killermelon1458/arqs/blob/6b10e4355fa5eedca667f8e36e1fd07839a1a5f3/apis/kotlin/VALIDATION.md) documents12 mock tests,2 isolated interoperability tests and API36 Android runtime coverage. These are **upstream historical results**, not tests rerun by this audit; it explicitly lacks API26 physical/runtime validation.

A concrete hardening gap: [execute](https://github.com/killermelon1458/arqs/blob/6b10e4355fa5eedca667f8e36e1fd07839a1a5f3/apis/kotlin/src/main/kotlin/us/voidpoint/arqs/ARQSClient.kt#L221) reads `response.body.string()` without a byte cap and the constructor does not expose a custom HTTP client. Limiting decoded packets in a Pumping adapter is too late to bound that allocation against a malicious relay. Before E production use, obtain approval for a small upstream bounded-response/configuration enhancement or an equivalently reviewed integration seam. Do not modify the read-only repository or copy an unbounded implementation into a new app client in Stage A.

### HTTP contract and adapter obligations

| ARQS implementation fact | Pumping adapter requirement |
|---|---|
| `POST /register`, API-key auth and endpoint ownership; [`auth.py`](https://github.com/killermelon1458/arqs/blob/6b10e4355fa5eedca667f8e36e1fd07839a1a5f3/arqs-server/app/auth.py) | Secure app-owned token storage; no plaintext `NodeIdentity.save` helper in production. Endpoint/node IDs are routes, not peer credentials. |
| Link modes create directed route(s). | Bidirectional route for sync and authenticated receipts; still verify application keys/scope independently. |
| `/packets` supports only HTTP packet `version=1`, UUID packet IDs and JSON body/data. | Serialize encrypted envelope into Base64url body/custom type, empty metadata. Never put notes, quantities, record IDs or scope details in clear headers. |
| Duplicate same packet ID/content returns duplicate while packet retained; changed content409. [send handler](https://github.com/killermelon1458/arqs/blob/6b10e4355fa5eedca667f8e36e1fd07839a1a5f3/arqs-server/app/main.py#L675). | Persist same packet ID and exact serialized ciphertext across uncertain retries. Deduplicate business operations beyond server retention. |
| `/inbox` is node-scoped, does not consume, caps wait/limit; all owned endpoints may be returned. | One bounded node poller demultiplexes endpoints and checks expected local endpoint. Avoid one competing poll loop per peer. |
| `/packet_ack` checks ownership, deletes delivery and packet for every accepted ACK status. [ACK handler](https://github.com/killermelon1458/arqs/blob/6b10e4355fa5eedca667f8e36e1fd07839a1a5f3/arqs-server/app/main.py#L837). | ACK transport only after a durable encrypted inbox or durable result. `handled` is not peer application success. Invalid poison packets get bounded rejection handling and transport cleanup; do not keep fetching them forever. |
| Defaults in [`config.py`](https://github.com/killermelon1458/arqs/blob/6b10e4355fa5eedca667f8e36e1fd07839a1a5f3/arqs-server/app/config.py#L25):256KiB serialized payload,200 inbox limit,30s poll cap,30-day packet TTL,10-minute code TTL; all are server policy, not a capability promise. | Conservative batches/chunks, bounded polling response, explicit TTL/retry policy. Respect lower configured limits;413/400/409 require meaningful classification. No automatic infinite resend or assumptions about a public server's configuration. |
| ACK/expiry removes server dedup evidence; queue caps, authorization failures and outages are possible. | Application receipts/journal remain authoritative; periodically reconcile missing ranges or checkpoint after expiry. Server acceptance only means queued. |
| Kotlin default prefers HTTPS but permits certain local HTTP auth. | Use explicit REQUIRE_HTTPS for remote/custom relay; no redirects or HTTP fallback. Local sync need not use ARQS at all. |

No server extension is required for opaque encrypted transport or independent application ACKs. Initial remote pairing needs an app-layer authentication addition, not a claim that today's routing code already provides E2EE trust. No remote server/client tests, live registrations or deployment changes were performed here.

## 7. Nearby/IP feasibility and Android lifecycle

| Candidate | Assessment and unresolved physical evidence |
|---|---|
| **Wi-Fi Direct** | Recommended first infrastructure-free candidate. Native APIs and sockets can work without router/internet/Google services. Discovery/group ownership, connection prompts, hardware support and simultaneous LAN/VPN behavior require two Samsung tests. Reuse the same opaque framing over its socket; it is a distinct coordinator method even though data uses IP internally. [Android P2P guide](https://developer.android.com/develop/connectivity/wifi/wifip2p). |
| Wi-Fi Aware | Optional later candidate; API26 baseline exists, but feature availability/concurrency is hardware-dependent. Do not make it the only Nearby path without checking target phones. [Aware guide](https://developer.android.com/develop/connectivity/wifi/wifi-aware). |
| Bluetooth | Native RFCOMM/BLE can be evaluated if Wi-Fi Direct fails actual usability/reliability. BLE needs fragmentation, reassembly, flow control and advertising capability tests; it is not automatically the smallest reliable bulk-history transport. Android12+ scan/connect permissions and older location rules differ. No need to implement every radio. |
| Google Nearby Connections | Not selected for the baseline because compulsory Play Services would violate the established independence requirement. It could only be an explicitly approved optional adapter. |
| **IP network** | Recommended simplest first development socket adapter: IPv4/IPv6 plus direct host/address fallback, NSD/mDNS discovery where supported, authenticated cached hints, bounded listener/framing. Discovery is not trust. Do not require `NET_CAPABILITY_VALIDATED` or same-subnet assumptions. NSD may fail across routed VPNs; direct IP/MagicDNS must still work. |
| Tailscale/routed networks | Same IP transport with OS VPN/routing, not a Tailscale SDK/account inside Pumping. [MagicDNS](https://tailscale.com/docs/features/magicdns) supplies locators, not application credentials. Split-tunnel policy, VPN lockdown and inbound reachability need measurement; do not force every socket onto Wi-Fi and bypass the VPN. |

Only request permissions after a user enables the relevant method. Future sockets need INTERNET (which also permits local sockets), network observation needs appropriate state permissions, native Wi-Fi APIs need Wi-Fi state permissions, and modern discovery/connection requires runtime nearby-device authorization. Older API ranges may need location permission/system location enabled. Declare only APIs actually selected and use capability checks; do not raise minSdk or mark optional radios as mandatory installation features.

Important current distinction: compiling against37 is not targeting37. [Android's current local-network guidance](https://developer.android.com/privacy-and-security/local-network-permission) says target36-or-lower uses INTERNET's implicit access and should not request ACCESS_LOCAL_NETWORK yet; target37+ introduces explicit runtime local-network protection or system-mediated discovery paths. Keep today's target36 unchanged. Recheck rules against the actual target when implementing/upgrading; handle denied/revoked permissions as unavailable method state, not as database failure.

No physical radio latency, battery, Doze, VPN or no-router test was performed in Stage A. Source/platform feasibility is not phone interoperability acceptance. Suggested contained next spike: two owner-approved test phones, foreground only, unauthenticated **synthetic opaque bytes only**, Wi-Fi Direct group/socket and IP hostname tests; then repeat using the selected authenticated envelopes. No production tracking or identity decisions should rely on an unauthenticated spike.

### Scheduling and coordinator

Start foreground/manual Sync now and immediate post-commit signals. One coordinator lock per peer handles enabled-method policy, bounded discovery attempts, authenticated hints, retries/jitter and transport failover. Prefer a healthy existing allowed direct route; measure IP/Nearby priority rather than opening competing discovery forever. ARQS may make progress while direct discovery times out; a disabled method performs no discovery, endpoint contact or queued send. Disable cancels that method's work without changing operation identity. Previously queued remote packets may remain until expiry/cleanup.

[Periodic WorkManager](https://developer.android.com/reference/androidx/work/PeriodicWorkRequest) has a15-minute minimum and can be delayed by Doze/constraints; it cannot promise instant background delivery. Use appropriate work constraints that do not accidentally exclude unvalidated local networks, and avoid assuming CONNECTED means a particular peer is reachable. A long-poll callback cannot keep an Android process alive indefinitely. OS restrictions and Samsung battery management need measurement. Force-stop differs from ordinary process death and generally prevents normal scheduled recovery until the user launches again.

Do not add a permanent service or repurpose exact Pump/Feeding alarms for synchronization. If a user-initiated transfer later needs an FGS, review its type/permissions/notification and [platform timeouts](https://developer.android.com/develop/background-work/services/fgs/timeout). In particular, dataSync is time-limited on current targets and cannot simply be restarted from BOOT_COMPLETED as an unlimited listener. Reboot restores eligible work/cursors after unlock; no credential-encrypted tracking access before unlock. Queued ARQS data allows asynchronous phones, but retrieval is still scheduled work, not push delivery.

### Reminder boundary (future extension retained)

Current [PumpViewModel](../../app/src/main/java/app/pumping/PumpViewModel.kt#L45) invokes reminder restore when record flows change; [FeedingReminders](../../app/src/main/java/app/pumping/reminders/FeedingReminders.kt#L23) tracks consumed feeding IDs/occurrences; [RestoreReceiver](../../app/src/main/java/app/pumping/reminders/Reminders.kt#L509) restores alarms. Remote committed records will also trigger observers. Stage C must test that duplicate remote events do not rearm consumed notifications, create loops or steal an unrelated manual reminder.

Expose post-commit domain events with provenance (`local`, `remote`, `import`, operation/group ID) to existing observers without transporting Android intents, notification IDs, alarm tokens or local defaults. Initial reminder configuration/live state remain local; a shared feeding's timestamp can affect local calculations only under a documented tested rule. Do not silently enable alarms on the other phone. Future reminder synchronization should version shared rule **intent** separately from per-device execution/snooze/dismissal policy after the approved reminder refactor. No reminder or navigation implementation changes belong in Stage A.

## 8. Migration and backup acceptance plan

1. Keep schema8 and nativev6 unchanged in this audit. Stage B's explicit8→9 migration adds only approved foundation/shared-domain fields and indexes; preserve12 existing tables/IDs/quantities/metadata and all prior migration chains. Export schema and test real SQLite upgrade paths from published1.5.5 and current1.5.6, not only fresh creation.
2. Seed causal metadata at a transaction boundary, record "legacy/bootstrap origin unknown" honestly, and preserve original scalar revisions/timestamps. All existing typed deletion markers become suppression evidence; their historical time is not invented. New key/counter storage is excluded from ordinary backup/transfer.
3. Nativev6 already exports no replica keys, peer registry or sync cursors. Existing Android extraction rules exclude app domains; verify OEM device-transfer behavior rather than relying only on allowBackup=false. Add explicit no-backup secret-store handling and export allowlists.
4. A complete native backup will likely need **v7** when it must preserve new shared journey or inventory/conflict alternatives and deletion provenance. Do not hide them in v6 optional fields: older strict readers must reject unsupported data, not silently lose it. Retain v1–v6 imports and original iOS import. Backup record/domain versions remain distinct from protocol/security versions. Final version allocation occurs only with implemented persistence requirements.
5. Journal counters, peer receipts, transport tokens, private keys, trusted-peer credentials and encrypted outbox are never cloned through backup. Back up business records plus minimum semantic conflict/deletion information; restore with a fresh installation identity and rejoin/repair. A linked restore is not a rollback of the synchronization engine.
6. Keep retained raw legacy data/precision where required for compatible export, but do not leak arbitrary legacy root/settings across selective scopes. Document which compatibility artifacts belong to a shared record, which are local importer state, and which are derived. Do not change the iOS wire format or implement Stage4B. Existing unsupported-data refusal remains; native is the fidelity path.
7. Regression gates reuse [DatabaseMigrationTest](../../app/src/test/java/app/pumping/DatabaseMigrationTest.kt), [FeedingMigrationTest](../../app/src/test/java/app/pumping/FeedingMigrationTest.kt), [LegacyCompatibilityTest](../../app/src/test/java/app/pumping/LegacyCompatibilityTest.kt), [LinkedDeletionTest](../../app/src/test/java/app/pumping/LinkedDeletionTest.kt), [FeedingStockIntegrityTest](../../app/src/test/java/app/pumping/FeedingStockIntegrityTest.kt) and [UnitSettingsTest](../../app/src/test/java/app/pumping/UnitSettingsTest.kt). Add two persisted replicas, restart/crash injection, randomized delivery permutations and denied-scope/hostile-envelope tests. The existing single-device suite alone cannot prove convergence.

## 9. Owner decisions and implementation order

| Decision | Recommendation / gate |
|---|---|
| **D1 — Inventory conflict UX** | Approve explicit hold/discrepancy with retained candidates and feeding intake, or choose coordination/withdrawal rights. Required before enabling Stash replication; prove deterministic projection and atomic linked groups in B. |
| **D2 — Bag numbering** | Approve origin-qualified labels or coordinated numeric allocation, including pre-existing collisions and reset/reuse semantics. Existing globally unique-number/no-autorenumber policy cannot simply coexist with independent offline allocation. |
| **D3 — Security and pairing** | Require sender-authenticated asynchronous envelopes. Choose reviewed library/profile and required forward secrecy. Accept a second independent remote verification step; relay code alone is insufficient. No C/E production crypto before exact algorithm/library/test-vector review. |
| **D4 — Deletion and restore** | Approve linked Replace as fork/rejoin, explicit resurrection/new IDs and deleted-payload retention limits. Keep causal deletion coverage, but do not quietly turn permanent deletion into indefinite journal retention. |
| **D5 — Scope/profile collisions** | Start all coherent tracking data with two peers. Confirm Journey fields; keep existing parts alarms local because no parts entity exists. Approve visible name disambiguation without merging different equipment. No automatic onward sharing. |
| **D6 — Platform/provisioning** | Authorize two-phone Nearby/IP spike and identify supported Samsung/API range. Confirm custom relay-only versus optional hosted default, with explicit opt-in/privacy disclosure. Verify upstream Kotlin licensing and response-bound enhancement path before dependency integration. |

Recommended engineering defaults not needing a product ceremony: auxiliary causal heads, transactional group journal/receipts, opaque existing IDs, strict domain validation, foreground-first coordinator, no plaintext metadata in relay, local preferences/timers, and no schema/version/build change for planning alone. They remain proposed until this Stage A review is accepted.

| Boundary | Work and evidence required |
|---|---|
| **A — this review** | Audit, threat model, protocol draft/vectors and exported-schema feasibility tests. Owner decisions/security review outstanding; no production sync enabled. |
| **B — foundation + engine** | Migration/journal/import coverage and persisted fake-transport convergence; approved inventory/number/restore policy; crash/receipt/gap/scope/compaction tests. Develop single-record and coupled cases together; do not ship an empty architecture skeleton. |
| **C — secure local slice** | Exact audited crypto/provider/library and secure QR, minimal Profile sync UI, bootstrap/manual/foreground sync over the easiest proven direct adapter. IP may be easiest first, but no claim that local-sync acceptance is complete until no-router Nearby succeeds on real phones. |
| **D — local resilience** | Add remaining Nearby/IP path, NSD/direct host and VPN routing, cross-route interrupted transfer/restart, policy disable and physical battery/latency characterization. Combine C/D if a socket adapter naturally covers Wi-Fi Direct and LAN with separate policy controls. |
| **E — remote** | Reuse hardened Kotlin client, secure code verification, custom endpoint opt-in, node inbox demux, durable ACK/outbox/TTL failure and asynchronous delivery tests. ARQS client evaluation can run earlier without coupling the core engine to it. |
| **F — acceptance** | Two-caregiver physical trial; stress, security, migrations/backups, accessibility, offline/non-enrolled regression, unlink/key-loss/rejoin and documented latency limitations. One verified integrated dev build may span adjacent gates; no artificial version releases. |

After F, reminder intent synchronization and the navigation/refactor plan remain explicit follow-ons. This audit neither implements nor permanently excludes them.

## 10. Validation performed and limits

Stage A adds only documentation, synthetic logical protocol fixtures and read-only exported-schema feasibility tests. See [protocol draft](PROTOCOL_V1_DRAFT.md) for what those tests establish and what they do **not** establish. No application, database schema, native backup version, dependency, permission, signing configuration or version allocation changed. No APK generated; the verified1.5.6-dev artifact remains tied to source3d48cd6.

The audit checks reproduce current unique-label constraints, nullable audit-reference behavior, SQL transaction rollback, the absence of cross-row inventory enforcement in SQLite, and the offline-overdraft counterexample. They are not a production engine, radio, encryption or Samsung benchmark. Protocol vectors are logical non-secret examples, not cryptographic KATs. No full Android regression rerun is justified by documentation/test-only changes; prior1.5.6 results are historical baseline evidence, not rerun claims.

Validation actually run: `python3 -m unittest discover -s tools/tests` — **25 tests pass**, zero failures/skips, including10 new Stage A exported-schema/logical-vector probes and15 existing tooling tests. The installed JSON Schema Draft2020-12 validator also validates the draft schema, accepts2 synthetic logical message examples and rejects6 invalid shape/version/status variants. This optional one-time schema check does not add a dependency to Pumping or its tooling tests. No Gradle, Android instrumentation, physical-radio, ARQS live/server or cryptographic interoperability suite was run for Stage A.

**Review status:** Stage A source audit/design package prepared. Inventory/numbering/security/restore decisions remain open; no approval to proceed with invasive B/C implementation is inferred. Confirm the choices above before freezing the wire/security profile and enabling shared Stash. Read-only ARQS policy and existing uncommitted ARQS work are preserved. No pushes, tags, publication or uploads.

## Approved Stage B refinement

Owner decisions D1–D6 in the authoritative plan are binding. Inventory holds, duplicate origin-qualified bag labels, unified structural/semantic review, durable Keep Both, concurrent delete/edit review, shared approved import events and coherent scope are approved. Exact production cryptography remains gated. Refer to [STAGE_B_REQUIREMENTS.md](STAGE_B_REQUIREMENTS.md) for the revised implementation contract; old decision-pending/exclusion/deletion-wins/remote-pairing proposals above are historical audit alternatives, not current instructions.
