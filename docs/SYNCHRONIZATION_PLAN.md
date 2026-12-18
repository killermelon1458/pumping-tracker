# Pumping Tracker — Synchronization Architecture and Implementation Plan

**Status:** Stage B accepted, synthetic IP and ARQS functionally accepted at 1.6.12-dev, and Production V1 design and implementation authorized. The normal application uses one architecture across Android variants, as specified in the current V1 product plan. Household use and public release require explicit approval.

**Start here:** [Production Sync V1](sync/PRODUCTION_SYNC_V1.md) governs the current product, release scope and 1.6.13-dev acceptance. This plan governs architecture and enduring invariants. The Stage B domain contract, Stage C consumer contract and observability addendum retain their respective boundaries. The original proposal and dated qualification sections preserve history.

**Baseline:** Published 1.5.5 Stable (code 24); Stage A audits completed 1.5.6-dev (code 25), source `3d48cd634cbfb8a2e9316511d039ba5e7ec7b423`, including independent input-unit preferences.

**Date:** November 29, 2026

**Audience:** Project owner and development agent

**Stage A review package:** [Source-backed audit, threat model, decisions and ordering](sync/STAGE_A_AUDIT.md), [draft protocol](sync/PROTOCOL_V1_DRAFT.md) and synthetic fixtures. Stage A is approved subject to the binding decisions below. Stage B data and engine verification is complete and owner-accepted. Stage C integration and production qualification retain separate gates. This plan remains authoritative.

**Owner acceptance checkpoint:** 1.6.6-dev unified QR and automatic LAN workflow passed on the owner’s S24 pair. [Latency follow-up and transport verification](sync/TRANSPORT_VERIFICATION.md#owner-acceptance-of-166-dev).

**Historical qualification:** [1.6.10-dev failed overall owner acceptance](sync/TRANSPORT_VERIFICATION.md#owner-acceptance-of-1610-dev--failed). Earlier automated passes remain fixture evidence. Correct accumulated reconciliation, QR reliability and state restoration, participant-hosted hotspot routing, ARQS setup, reporting and launcher navigation before broadening functionality.
**Unified pairing amendment:** [Pairing container and verification](sync/STAGE_C_E2EE_INTEGRATION.md#unified-pairing-container-development-revision-166). Normal QR pairing includes authorized routing hints and starts authenticated connectivity automatically. Production data exchange requires separate initial dataset authorization. Manual artifact exchange requires independent peer verification.
**Operational ARQS checkpoint:** 1.6.8-dev (code 35, source `db75d621ce451ef80e7030348ebc55af957af309`) first verified ARQS-only operation on a Galaxy Tab S6 and Galaxy S21. The actual HTTPS relay accepted encrypted synthetic operations while the receiver was closed. Launching the receiver restored pending delivery, application acceptance survived restart, and only authenticated application receipts cleared the sender's outbox. Relay custody, duplicate submit and cleanup were verified separately. [Integration, test methodology and retained artifacts](sync/STAGE_C_E2EE_INTEGRATION.md#operational-arqs-preview-and-static-v1-review-pin). Production and real tracking data remain excluded.
**Combined transport policy:** [Synthetic LAN/ARQS coordination and qualification](sync/STAGE_C_E2EE_INTEGRATION.md#combined-lan-and-arqs-coordination). One application outbox and one authenticated relationship span both routes. Physical qualification exercised fallback in both directions, cross-route replay, concurrent edits, and Android-scheduled relay custody.

**Approved 1.6 observability and connectivity amendment:** [Owner requirements and acceptance evidence](sync/SYNC_OBSERVABILITY_AND_CONNECTIVITY_PLAN.md). This addendum sets product and privacy gates for diagnostics, engineering analytics, optional Google Nearby Connections and automatic/background connectivity. The stage mapping below is dependency-driven. The accepted Stage B baseline and independent E2EE contract continue to govern their respective boundaries.

**Updated product direction:** [Synchronization goals and rationale](sync/SYNCHRONIZATION_GOALS_AND_RATIONALE.md) prioritizes prompt app-open retrieval, immediate commit-triggered delivery, automatic recovery and honest freshness. Background activity should be useful and bounded. Two sleeping devices need not synchronize continuously. [Primary integration reconciliation and inter-track contract](sync/PRIMARY_INTEGRATION_RECONCILIATION.md) records source-backed implementation choices, independent transport evidence and remaining qualification.

## 1. Objective and scope

Enable caregivers to maintain a common, accurate tracking history on multiple Android devices without requiring an account, internet access, or project-operated infrastructure. The immediate household use case is two caregivers independently logging feedings and seeing each other's records. Pumping, Stash, and related data must also be designed for synchronization, not treated as unrelated future systems.

Synchronization is the next major development priority. The existing stable local tracking experience must remain usable throughout development. The reminder architecture and primary navigation rebuild are deferred; neither is a prerequisite for synchronization. Reminder synchronization is intentionally deferred until after the reminder refactor, not rejected as a permanent feature.

This plan is a development contract and design roadmap, not a claim that synchronization is implemented. The current source, schema, ARQS protocol, and pending development state must be audited before finalizing implementation choices. Requirements expressed as MUST are acceptance requirements; recommended mechanisms may be replaced by demonstrably equivalent approaches with documented rationale.

## 2. Agreed architectural requirements

- **Reusable E2EE:** The independent ARQS E2EE project develops the Kotlin/JVM core, Android security adapter and language-neutral wire specification. Pumping is its first production consumer and directly integrates a pinned artifact. See the [Stage C consumer contract](sync/STAGE_C_E2EE_INTEGRATION.md).

- **Local-first:** Every installation owns a usable local database. Logging, editing, statistics, backup, and ordinary use cannot depend on network connectivity or synchronization enrollment.
- **Infrastructure-independent follow-on:** Preserve support in the architecture for a future device-to-device Nearby method without an existing Wi-Fi network, router, internet connection, ARQS, or compulsory cloud account. Native Nearby and Google Nearby are deferred from V1 release qualification. Also support IP-network synchronization and optional ARQS remote transport.
- **Transport-neutral synchronization:** The engine owns data reconciliation and never depends on transport addresses, APIs, delivery semantics, or link state. The coordinator manages connectivity and transport selection; transports move opaque messages.
- **Durable application identity:** A trusted device remains the same peer when its IP, subnet, physical network, or enabled transport changes. Transport identifiers and routes are not identity credentials.
- **Transport-independent end-to-end encryption (E2EE):** Encrypt and authenticate synchronization messages at the application protocol boundary before handing them to any transport. A compromised relay, network, or transport endpoint must not gain plaintext or authority to create valid changes merely by controlling delivery.
- **User choice:** Allow any supported transport individually or any combination. Never fall back to an explicitly disabled method. Remote infrastructure must be opt-in; local-only use must not contact ARQS.
- **Durability and recovery:** Persist changes, reconciliation progress and peer acknowledgements across interruptions, application termination and reboots. Resume through a different transport without repeating data effects or discarding outstanding changes.
- **Simple normal-user experience:** Establish initial trust physically through QR and mutual cryptographic verification; subsequently enroll authorized routes, confirm the intended device and sharing scope, and let the coordinator handle routine transport choices. Do not expose cryptographic or infrastructure details unless needed for advanced configuration or troubleshooting.
- **Safety and compatibility:** Preserve existing data semantics, offline usage, backup/import compatibility, and release upgrade paths. No silent record loss, inventory corruption, or false claims of synchronization completion.

## 3. Component boundaries

The reusable JVM core operates on opaque bytes and authenticated context, with no Android, Pumping, synchronization or ARQS dependency. An Android adapter supplies platform key handling where needed. Pumping owns dataset authorization and consent.

```text
             UI / logging / stats / future reminders
                             |
               Domain repositories and Room
           (records + transactional change journal)
                             |
                    Synchronization engine
          (diff, reconciliation, conflicts, progress)
                             |
               Versioned synchronization protocol
                             |
                Secure message / identity layer <--- Peer trust registry
          (pairing, authentication, E2EE, authorization)
                             |
                  Synchronization coordinator
            (availability, scheduling, retries, routing)
                       /         |         \
                  Nearby      IP network     ARQS
                              LAN / VPN     Kotlin client
```

These are logical boundaries, not a requirement to create a separate Gradle module for every box. Prefer testable Kotlin interfaces and pure domain code where practical. Android-specific networking, Keystore, Room and background scheduling belong behind adapters. The coordinator may query engine progress and peer capabilities, but must not implement conflict policy. The engine can be tested with simulated replicas and transports without Android networking.

| Component | Owns | Must not own |
|---|---|---|
| Domain repositories | Valid mutations, domain invariants, atomic local writes | Transport selection |
| Sync engine | Change discovery, merge, revisions, acknowledgements, repair | IPs, ARQS APIs, Bluetooth or permissions |
| Protocol | Versioned message semantics and compatibility | Network-specific framing |
| Identity/security | Peer keys, invitation verification, authorization, authenticated envelopes | Business conflict policy |
| Coordinator | Enabled methods, reachability, retries, batching and failover | Record merge decisions |
| Transport adapters | Discovery, connection, send/receive and transport delivery feedback | Plaintext tracking data or authority to trust peers |

A reusable Kotlin ARQS client is a separate protocol client, not a Pumping Tracker synchronization engine. The app-specific transport adapter integrates that client. No ARQS dependency is needed in the core engine.

## 4. Identity, pairing, encryption and trust

The [Stage C reusable E2EE addendum](sync/STAGE_C_REUSABLE_E2EE_ADDENDUM.md) governs this boundary. Physical QR trust and mutual authentication are mandatory. The reviewed storage seam must recover both replay state and durable application receipts after interruption.

### 4.1 Identity lifecycle

Generate a unique persistent application replica identity and cryptographic credentials on each installation. Bind the identity to a verified public key or authenticated identity-key set. Use Android Keystore for non-exportable keys where the chosen algorithm and device capabilities permit; otherwise use an audited, Keystore-protected storage strategy. Do not assume hardware-backed key support on every phone. The production APK signing key is unrelated and must never be used for synchronization.

Persist an independent peer trust registry: identity, pinned key material, user-facing label, sharing scope, revocation state, supported protocol versions, and transport locator hints. Locator hints can change freely following authentication. A peer claiming a known identity with a different key must be rejected unless an explicit authenticated key-rotation procedure or new pairing has been completed.

Do not clone identity keys, trusted-peer credentials, transport tokens, sequence counters or sync cursors through normal backups or Android automatic restoration. A reinstalled device or phone restored from a backup ordinarily receives a new replica identity and pairs again. Preserve record identities across backups independently of replica identity. Define key-loss, revocation, reinstall and device-replacement behavior.

### 4.2 Pairing is separate from transport enrollment

Pair once at the application level; enable individual connection methods as needed. Adding a transport to an already trusted peer must not create a second copy of its records or a second independent sync relationship.

**Nearby/IP pairing:** The user selects Link device, then Show QR or Scan QR. The QR contains a versioned, expiring, high-entropy invitation, identity public material, and only the discovery/connection hints needed to establish contact. Authenticate the complete pairing exchange, prove possession of private keys, bind both identities and roles to the invitation, and require explicit acceptance. A two-way QR exchange or authenticated invitation-secret exchange with key confirmation can establish mutual trust. Show the intended device and sharing scope before activating data synchronization.

A QR containing one public key authenticates that key to the scanner if scanned from the intended device; it does not automatically authenticate the scanner to the presenter. A correctly implemented mutual exchange prevents network-only key substitution under the assumed trust model, but does not make all MITM scenarios impossible (e.g., replaced QR, compromised device, leaked invitation, or maliciously approved peer). Treat the QR as security-sensitive and expire or consume it after use.

**ARQS enrollment:** Initial application trust requires physical out-of-band QR pairing with mutual cryptographic authentication. The approved static V1 review checkpoint keeps the two-artifact offline exchange with physical authentication of both artifacts. Remote-only initial pairing is out of scope. ARQS Generate/Enter link codes establish routing only. Enrollment of that route must authenticate using the already pinned durable application identity. The selected initial profile is `hpke-ed25519.v1`, with no forward secrecy against later recipient key compromise. Verify the independently developed library, lifecycle and transaction integration before deploying it.

### 4.3 Secure message contract

Select an established protocol/library after evaluating Android compatibility, maintained implementations, asynchronous store-and-forward support and key lifecycle. An authenticated public-key envelope (e.g., an appropriate HPKE construction) or reviewed pairwise messaging protocol may be suitable; HPKE alone is not a complete messaging, replay-protection or forward-secrecy design. A connection-only TLS/Noise session is not sufficient for messages that must survive offline relay delivery unless the application also defines independently protected durable envelopes.

The secure layer MUST:

- Provide authenticated encryption and verify the expected sender, recipient, protocol version, message context and authorized sharing scope before processing data.
- Bind application-level ACKs, control messages, invitation results and identity updates to the authenticated peer; reject wrong-recipient, wrong-context, altered, unauthenticated and replayed inputs.
- Use safe nonce/key management across retries, crashes and reinstalls. Prefer library-managed constructions; do not reuse nonces with changed plaintext. Distinguish cryptographic replay handling from business-operation deduplication; a legitimate duplicate must not cause a duplicate effect and should be able to recover a lost acknowledgement.
- Support independent message delivery, reordering and transport changes. Queued encrypted messages must remain usable when the two phones are not simultaneously connected. Define key rotation, old queued-message handling, downgrade resistance and the required forward-secrecy properties explicitly.
- Bound packet size, decompression, parsing, retry rate, invitation attempts and queues. Never log secrets or raw tracking payloads. Keep metadata exposure minimal and document what a relay can still see (routing, timing, message sizes and traffic patterns).

Encryption does not prevent a malicious transport from delaying, dropping, replaying or withholding messages, nor does it protect against an authorized compromised device. A revoked peer cannot be made to forget data it already received. E2EE in transit does not imply encrypted local databases or encrypted exported backups; treat those as separate concerns.

## 5. Synchronization engine and protocol

### 5.1 Source audit and record model

Inspect the actual schema and all mutation paths before selecting identifiers and migration strategy: Pump, Feeding, Stash bags, inventory transactions, Pump/Formula profiles, parts, child/profile/Journey data, imports, bulk edits, permanent deletion and linked deletion. Audit current backup merge identities, duplicate detection, bag-number reuse, deletion behavior, and quantity/timing authority. Determine whether globally unique stable IDs already exist; reuse them if suitable. Do not treat mutable bag numbers or local auto-increment keys as cross-device identity. Preserve existing IDs and references through migrations wherever possible.

Separate entity identity, origin replica identity, operation identity, revision/causal information and human timestamps. Historical feeding/pump timestamps describe events; do not use them as authoritative edit ordering. Clock skew must not cause lost concurrent edits.

### 5.2 Durable mutation journal

Every sync-relevant domain mutation and its journal entry MUST commit atomically in one database transaction, including linked changes. Capture imports, deletions, related inventory mutations and profile edits, not merely changes made through the primary UI. Remote application must not create endless new local changes; retain original operation identity or record explicit reconciliation operations with causal provenance. Use durable per-origin sequence numbers or equivalent tracking; restore must not reuse a previously issued operation identity.

A conceptual operation contains an immutable operation ID, origin replica, origin sequence or causal marker, entity ID/type, mutation kind, base revision/dependencies, versioned payload and sharing scope. This is not the final wire format. Use canonical serialization where required for cryptography and stable hashes; enforce integer-microliter precision and existing nullable field semantics.

Represent logical operations spanning multiple records (e.g., Feeding plus Stash withdrawal) as atomic change groups or an equivalent dependency-aware mechanism. A receiver must never publish half a coupled inventory mutation because a transport was interrupted.

### 5.3 Initial and incremental synchronization

Define protocol messages for capabilities/versions, scope agreement, inventory or revision summaries, snapshot/bootstrap, change batches, missing ranges, application ACKs, reconciliation/repair and errors. Establish explicit supported-version behavior; incompatible peers cannot silently discard data or acknowledge an operation they cannot interpret.

Initial linking between two populated databases must support safe merge rather than assuming one device is blank or overwriting either phone. Reuse identity-aware backup merge behavior where valid. For independently entered duplicate-looking records, do not infer identity solely from timestamps/quantity; preserve both or offer explicit review. Initial sync must have a consistent snapshot boundary and catch up with concurrent edits. Define how users preview or confirm importing pre-existing histories.

Incremental exchange should send only necessary changes, use bounded batches, handle missing ranges and periodically reconcile summaries to detect gaps. Choose journal retention/compaction and checkpoint/snapshot recovery policies so offline peers can reconnect after long absences. Keep deletion evidence until safe to compact; a stale peer or backup must not resurrect deleted records merely because the journal was pruned.

### 5.4 Delivery and acknowledgement semantics

Transport success is not remote database success. An ARQS queue acknowledgement, successful socket write, or nearby send callback does not prove that a peer applied anything.

Define a durable application receipt as the receiver atomically recording that a change was processed, including its outcome. Distinguish applied, already processed, durably accepted but awaiting dependencies/conflict resolution, rejected and retryable outcomes. Do not report a pending conflict as fully synchronized. The sender may stop retransmitting only once the receiver has durably accepted responsibility or the final outcome is known, per the formal protocol. Retain sufficient reconciliation information for repairs.

The receiver must tolerate duplicate and out-of-order changes. For example, receipt of sequences 101 and 103 does not acknowledge 102. Track contiguous progress plus gaps or equivalent causal state per peer and authorized scope. Selective replication must not create permanent phantom gaps for intentionally withheld operations. Persist deduplication/receipt state in the same transaction as application or durable acceptance. For ARQS, acknowledge transport delivery only after the incoming envelope or resulting outcome is safely persisted, with a bounded policy for invalid packets.

If LAN disconnects after 101–103 commit and 104's acknowledgement is lost, the coordinator can retry 104 and 105 through Nearby or ARQS. The receiver recognizes an already processed 104 and returns its recorded outcome. Transport changes must not reset application progress. The same change may arrive through multiple transports without duplicate effects.

## 6. Conflict policies and data integrity

The engine should converge when all authorized replicas receive equivalent changes, independent of arrival order and transport, with conflicts represented explicitly until resolved. A timestamp-only last-write-wins rule is not sufficient. Select revision/causal metadata and deterministic policies during the engine design; document them per entity and test them against reorderings. Avoid complexity without a demonstrable need.

| Situation | Required outcome / proposed policy |
|---|---|
| Independent new sessions | Preserve both; use stable unique IDs. |
| Duplicate operation | Apply once; return a consistent receipt. |
| Concurrent disjoint edits | Merge only where independent fields and domain rules allow. |
| Concurrent edits to same field | Deterministic policy or explicit conflict; retain recoverable information and do not silently overwrite significant quantities. |
| Concurrent edit versus deletion | Preserve both intentions as unresolved candidates; user confirms deletion, retains edited record or corrects manually. Causally valid deletion still propagates; stale imports do not silently resurrect records. |
| Linked delete or linked record creation | Keep the operation atomic or safely dependency-staged. |
| Invalid or incompatible operation | Do not corrupt the database; report a meaningful durable outcome. |
| Stale backup or stale peer | Reconcile against current revisions/deletion evidence; do not reset history or duplicate transactions. |
| Conflicting profile edits | Preserve valid references; resolve edits and profile deletions explicitly. |

### Approved inventory and conflict policy

If two offline devices each see a 6 oz bag and independently withdraw 4 oz, both actions are locally possible but the combined withdrawals exceed inventory. Offline availability and strict global prevention of overdraft cannot both be guaranteed without coordination or previously allocated withdrawal rights.

Preferred direction: retain offline logging and explicit inventory reconciliation. Preserve feeding records and the user's recorded consumption even when their inventory allocation conflicts. Keep conflicting inventory operations and show an unresolved discrepancy; do not silently discard milk withdrawals, duplicate bags, create fictitious milk, or hide negative inventory by clamping the balance. Define a stable authoritative balance, pending/unallocated quantities or another explicit representation consistent with the existing model before implementation. Resolution must itself synchronize and converge on all peers. Consider how bag-number reuse, linked pump deletion, transfer, thawing, expiration and editing interact. The owner approves explicit inventory holds and coherent all-tracking-data replication. Invalid competing claims must block further withdrawals while preserving legitimate feeding intake and reviewable allocation evidence.

## 7. Shared data and local preferences

Start with one logical shared tracking dataset and two-way caregiver editing. Keep the protocol capable of additional peers, but do not build group membership, arbitrary roles or transitive multi-device sharing prematurely. Explicitly define the authorization model before expanding beyond a pair: a peer must not automatically grant other peers access to data.

| Category | Initial synchronization policy |
|---|---|
| Pumping and Feeding records | Shared; preserve full timing, method, nullable quantity, notes and relationships. |
| Stash bags and inventory changes | Shared with approved explicit holds and reviewable allocation conflicts. |
| Pump/Formula profiles | Shared as needed for records and profile management. |
| Pump parts, child/profile, Journey | Shared where domain semantics require; derived stats/Journey metrics should be recomputed, not replicated as redundant totals. Audit actual stored fields. |
| Input Units (per workflow), Display Units, theme, layout | Device-local. |
| Reminder configurations and live alarm state | Device-local for this phase; design future sync after the reminder refactor. |
| Credentials, identity private keys, peer routes and transport enablement | Device-local; never included in ordinary shared records. |
| Drafts, transient editor state, active timers | Device-local initially; define completed-record behavior and avoid remote edits overwriting an unsaved draft. |

V1 authorizes one coherent all-tracking-data scope with the dependencies in D5. Show that scope in setup. Granular sharing is deferred and would require dependency and authorization policy that prevents leakage and silent scope expansion.

Normal native/iOS backups remain usable offline. Audit native backup schema evolution and Android backup rules. Do not use repeated backup exports/imports as the ongoing synchronization protocol. Backup restoration while linked must be reconciled through normal domain mutations or an explicit rejoin/repair workflow; it must not roll back peer progress, recreate deleted data, or clone device identity.

## 8. Transport implementations and coordinator

### Nearby — deferred infrastructure-free mode

Evaluate native Wi-Fi Direct, Bluetooth (including BLE if appropriate), and Wi-Fi Aware; select the smallest reliable implementation based on physical-device testing. The follow-on requirement is a working direct path, not implementing every radio API. Wi-Fi Direct can discover nearby services without an existing network; Wi-Fi Aware support is device-dependent. When the deferred infrastructure-free feature is qualified, require a native path independent of Play Services, internet, a server, router or cloud registration. Google Nearby may later provide an optional additional path under its own privacy gate. Do not rely on Bluetooth MAC addresses as identity. Handle permissions, disabled radios, discovery timeouts and connection cleanup without disrupting ordinary logging.

### IP network — LAN, Tailscale and routed networks

Use Android NSD/mDNS where appropriate for local discovery, plus direct address/hostname configuration and cached authenticated endpoint hints. Treat discovery information as untrusted until the application handshake verifies a pinned peer. Do not assume same subnet, IPv4-only addresses, Wi-Fi interface, internet validation, multicast forwarding or static LAN addresses. DNS and addresses are locators only. Support routed connections, Tailscale IPs and MagicDNS hostnames through the same transport, subject to routing, VPN policy and listener reachability. Do not require a Tailscale SDK or a separate Tailscale identity. Test IP changes, network changes and discovery failures. Respect Android runtime local-network permission requirements, including API 37 targeting rules as applicable.

### ARQS — optional remote/store-and-forward mode

Audit the real ARQS protocol, server and existing client conventions. Implement or reuse a reusable Kotlin ARQS client exposing authentication, endpoint linking, queue send/receive, ACK and error handling. Keep application message encryption above the adapter. Respect ARQS limits, expiration, queue semantics and at-least-once delivery. Server acceptance is not peer application acceptance. ARQS may provide asynchronous delivery even when phones are not awake simultaneously, but polling/retrieval is still subject to Android scheduling. Test owner-hosted and user-configured compatible endpoints where feasible. A hosted default may be offered only as an explicit opt-in with clear privacy and availability disclosures; no server availability, account or billing assumption is part of the local-first contract.

### Coordinator behavior

Keep enabled/disabled methods separate from current availability, permissions, and reachability. Start with a simple policy: reuse a healthy allowed direct connection; prefer a reachable IP connection or Nearby path over relay where practical; use ARQS when allowed and direct delivery is unavailable or asynchronous delivery is useful; otherwise retain pending work locally. The exact relative Nearby/IP priority is an implementation decision informed by measurements. Do not stall remote progress indefinitely waiting for discovery. Use bounded timeouts, backoff/jitter, per-peer concurrency control and network-change triggers. A failed transport can be replaced without changing peer identity, trust, operation identity or sync cursor. Disable a method immediately for future work, cancel active work where appropriate, and do not attempt its discovery or endpoints afterward. Explain that messages previously queued on a relay may remain there until expiry/cleanup; disabling a method cannot recall delivered data.

Allow manual Sync now and immediate attempts after local saves, app foreground/resume, eligible connectivity changes and peer discovery. Use WorkManager or other supported persistent Android scheduling for background retries where appropriate. Periodic WorkManager is not real-time; its minimum repeat interval is 15 minutes and execution can be delayed. Long-lived foreground services require careful platform/permission review and user-visible behavior; do not assume unrestricted background listeners. Measure two real Samsung devices with screens locked, app backgrounded, Doze/battery restrictions, process death, reboot and permission changes. Distinguish force-stop restrictions from ordinary process death. Document actual observed latency and limitations instead of promising instant closed-app sync. A pending local change must never block a user's ability to save records.

## 9. User experience

Add a Synchronization entry to the existing Profile (future Settings) without changing bottom navigation in this phase. Keep tracking as the default experience; no onboarding or permission prompts are needed for users who never enable sync.

Proposed primary screen:

- Overall status: not linked, up to date, syncing, waiting for device, queued, permission needed, conflict requires attention, or paused. Report peer-specific state if it differs. "Up to date" means known changes are reconciled as of a successful exchange, not a guarantee that a currently offline peer has no new data.
- Last successful synchronization time and last used connection method; show pending/conflict counts where useful. Sync now action and clear feedback.
- Linked devices: friendly labels, sharing scope, connection/last-seen state, management, and unlink confirmation.
- V1 connection methods: Local/IP and built-in Remote synchronization (ARQS), both selected by default in explicitly confirmed sync setup. Keep independent switches and local-only operation. Advanced network address and custom ARQS configuration hidden from ordinary workflows. Explain permissions only when needed.
- Link device: use the approved two-QR flow and approve the intended peer, then separately authorize the initial dataset exchange. ARQS enrollment runs automatically in setup or over an existing authenticated IP relationship. Link codes are internal routing information.

Use the existing Pumping Tracker Material/Compose styling and accessibility patterns. Conflicts should be actionable and understandable, especially inventory conflicts. Never expose raw keys, operation IDs or protocol errors in normal screens. Provide privacy-safe troubleshooting details with explicit redaction. A disabled or unavailable method must not prevent another authorized method from working. Do not conflate transport link success with completed data synchronization.

## 10. Logical implementation stages and exit gates

Stages are technical validation boundaries, not forced separate releases. Combine adjacent implementation work when dependencies make it sensible. Split a stage only when it reduces risk or produces an independently meaningful, testable baseline. Do not create empty architecture layers, unnecessary APKs or artificial version milestones. Every completed development APK must map to a local source commit and checksum; meaningful engineering checkpoints can also be committed without creating an APK.

### Stage A — Audit, threat model and protocol/domain design

**Work:** Inspect the latest local source and tests, actual migration/backup paths, ARQS contract/client and current Android configuration. Map mutation paths and data dependencies. Decide record IDs, revision/causal model, journal and compaction, bootstrap and restore strategy, conflict policies, sharing scopes, identity/key lifecycle, secure envelope and pairing protocol. Perform small feasibility probes for direct radios and background execution early if hardware/SDK uncertainties could change design. Document architecture decisions and versioned protocol schemas/test vectors.

**Exit gate:** Source-backed audit with file references, compatibility impact, explicit unresolved decisions, approved Stash policy or a coherent exclusion plan, and security design that does not trust ARQS for application identity. No production sync feature enabled before review. Audit and design may be combined with contained test prototypes, not speculative production changes.

### Stage B — Data foundation and transport-independent engine

**Accepted baseline:** 1.6.0-dev (code 27), source commit `d1ca4c4596a191a11f00301111f46459bcbade23`. The owner accepted the [verification results](sync/STAGE_B_VERIFICATION.md) without further physical-device testing for Stage B.

**Work:** Implement only necessary schema/preferences migrations, stable IDs and atomic domain journal. Implement bootstrap, incremental exchange, deduplication, conflict/deletion handling and repair with in-memory/fake transport or test harness. Preserve domain invariants and existing backup behavior. A real transport is not required to validate the engine.

**Exit gate:** Two independent databases converge under duplicate, reordered, delayed, dropped, concurrent and interrupted operations; crashes between write/receipt boundaries recover; old restores do not resurrect deleted records; quantities and relationships remain correct; migrations preserve existing data. Test linked operations and approved Stash policies with randomized delivery schedules. If Stash is excluded pending approval, dependent operations must be safely excluded or explicitly represented without breaking relationships. Existing regression suite passes. Create a dev build only if there is meaningful integrated app behavior/migration to review.

### Stage C — Secure pairing and first usable local vertical slice

**Mandatory deliverables:** direct deployment of a pinned independent JVM core and Android adapter, reference to the approved upstream specification and evidence, and [consumer integration verification](sync/STAGE_C_E2EE_INTEGRATION.md).

**Work:** Integrate the library for durable identities and authenticated message protection. Implement app-specific offline QR pairing UI, transactional security-state adapters, scoped peer authorization, a minimal coordinator and a real local transport. Use IP for Production V1. The infrastructure-free Nearby gate applies when that transport is qualified later. Implement the minimum usable synchronization screen, pairing, status and manual/foreground sync. Integrate with the tested engine rather than creating a second data path.

**Exit gate:** Two real phones securely pair, bootstrap and exchange new records; untrusted peers, altered envelopes, wrong recipient, replay and expired invitations are rejected. No ARQS dependency. Verify independent input/display preferences stay local, offline tracking continues, data persists after restart, and the peer can reconnect without re-pairing. Test permission denial and network/radio loss. Demonstrate actual offline/no-router operation as soon as Nearby is integrated.

### Stage D — Complete V1 IP and resilient coordination

**Work:** Qualify LAN discovery and address fallback, Tailscale compatibility, availability selection, durable retries and failover with enabled V1 routes. Extend the UI for independent method enablement and testing. Infrastructure-free transports retain separate later qualification.

**Exit gate:** IP works on LAN, participant hotspots and a tested VPN/routed setup. Reconnect after DHCP/subnet changes without replacing identity. Intentionally interrupt a real transfer, switch methods mid-operation, lose an ACK, restart either phone and verify completion without duplication or inventory damage. Disabled methods never carry traffic. Local-only mode emits no ARQS traffic. Complete physical foreground/background behavior characterization.

### Stage E — ARQS transport and remote linking

ARQS enrolls routes for previously physically paired peers. Reuse the same security implementation and require the reviewed hardened ARQS client.

**Work:** Build or integrate the reusable Kotlin ARQS client, adapter and optional remote configuration. Authenticate ARQS route enrollment against already pinned keys. Initial trust requires physical pairing. Extend coordinator to store-and-forward delivery and handle queue expiry/reconciliation. The reusable client may be developed earlier or in parallel if useful; do not couple its release or architecture to app-domain sync.

**Exit gate:** Two phones exchange encrypted changes while not online simultaneously. Verify at-least-once duplicates, expired messages, server outages, token/permission failures, delayed ACKs, ARQS-to-local and local-to-ARQS failover, and malicious relay/key-substitution scenarios. Inspect test server/network traffic to confirm no tracking plaintext or private key material is sent. User can disable ARQS and continue local sync. Keep relay registration and link codes internal to the authorized setup. A relay route cannot authorize a peer or dataset.

### Stage F — Integrated hardening and acceptance

**Work:** Complete supported scope UI, conflict resolution, backup/rejoin/unlink workflows and privacy-safe diagnostics. Resolve observed Android lifecycle/battery limitations or document them accurately. Run full regression, stress, migration, accessibility and physical tests. Review threat model and protocol fixtures against implementation. Keep release preparation separate from development acceptance.

**Exit gate:** All mandatory transports and selected supported tracking domains pass end-to-end validation; real two-caregiver usage is accepted by owner; no material unexplained divergence or data-loss risk; limitations and recovery instructions documented. Produce an accepted dev APK, local commit, build report and user checklist. Publication remains separately authorized.

### Observability, optional Google Nearby and automatic connectivity

The [approved addendum](sync/SYNC_OBSERVABILITY_AND_CONNECTIVITY_PLAN.md) defines the detailed requirements. The following are implementation opportunities and acceptance gates.

| Work | Dependency and acceptance boundary |
|---|---|
| Permanent application diagnostics | Can start independently during C/D. Establish typed, allowlisted events and bounded app-private storage first. Provide default-off verbose mode, bounded critical errors, and explicit export and clear in Profile. Connect migration, import, reminder, sync and worker events as their paths become available. Verify privacy, restart, storage-pressure behavior and manual export before sustained household testing. The Transport Lab remains debug-only. |
| Temporary connection analytics | Instrument actual C/D/E attempts, coordinator selection, durable security acceptance and business outcomes as those paths become available. Keep local collection, controls and exports separate from debug mode. Use an explicit engineering build configuration that also covers signed release-mode household builds. Verify disable, reset, bounded retention, truthful denominators, and suppression on transition to ordinary distribution. Diagnostics and analytics both gate the first signed synchronization-capable engineering beta intended for sustained household testing. |
| Optional Google Nearby Connections | Deferred from Production V1. Continue independent adapter qualification when useful. Keep an isolated, replaceable adapter and dependency boundary for a future Google-free distribution. Ship one normal APK per version during initial development and beta testing. From first inclusion, normal app use must default off and require a separate informed confirmation. Before consent the adapter stays inert, including availability probes. On disable, cancel work and fence late callbacks. Qualify disabled-state privacy through dependency/manifest review, lifecycle and call-count tests, and controlled physical network observation with evidence limits disclosed. If evidence is insufficient, keep it experimental or excluded from qualified normal builds and bring the evidence to the owner. Secure native/ARQS integration can proceed independently. |
| Automatic sync and background feasibility | Add coalesced, bounded triggers after durable local commits, on launch/resume, and on eligible connectivity changes once secure coordinator paths exist in C/D/E. Use platform-supported background retries and measure scheduling delay, time to durable reconciliation, and relay load. Investigate native wake hints independently when practical. Advanced infrastructure-free background wake-up is a feasibility question rather than a first-beta gate. A wake hint never grants trust. |
| F qualification and distribution | Keep the signed household trial gate separate from broad public distribution. Verify real two-phone outcomes, no silent data loss and informed consent. Disable or exclude experimental analytics for broad distribution, including after upgrades from engineering builds. Publication and any additional distribution artifact still require approval. |

The [observability implementation notes](sync/OBSERVABILITY_IMPLEMENTATION.md) record the available event sources, export format, detection limits and outstanding engineering beta gates.

Diagnostics and analytics remain device-local and excluded from synchronization and ordinary backups. Exports require deliberate user action. No automatic uploads, compulsory Google services, replacement cryptography, or new hosted infrastructure. Foreground and background performance claims require measurements.

### Follow-on — Reminder refactor and navigation

After synchronization is usable, rebuild reminders around shared record changes and the previously agreed event-based, fixed-schedule and one-time concepts. Then define whether rule configuration, manual reminders, snoozes and dismissals synchronize; distinguish shared intent from per-device Android alarm execution and notification preferences. Avoid duplicate/conflicting notifications when a feeding arrives from another device. The present synchronization engine must expose committed domain changes without knowing their origin transport. Verify that existing interim reminders do not enter loops or schedule repeatedly on remote duplicate events. Do not implement reminder configuration replication or the new Reminders/Settings/Stats navigation in the synchronization stages unless separately approved.

## 11. Cross-stage verification matrix

Stage C additionally requires standalone offline JVM tests, exact-byte and known-answer fixtures, adversarial tests, Android key and recovery tests, and dependency isolation. Report independent interoperability only when exercised.

| Area | Minimum acceptance scenarios |
|---|---|
| Existing app | Pump/Feeding/Stash CRUD, arithmetic, nullable quantities/timing, stats, reminders, drafts and local preferences with sync disabled. |
| Upgrade and backups | Stable 1.5.5 and latest approved dev upgrade; schema migration; native and iOS compatibility; restore while linked; old/stale backup; no identity cloning. |
| Reconciliation | Populated-to-populated bootstrap, simultaneous changes, delete/edit, linked records, mixed feeding, missing dependencies, duplicates, reordered operations, journal compaction, long offline gaps. |
| Inventory | Same-bag concurrent withdrawals, linked deletion, bag-number reuse, profile edits, resolution convergence, no silent milk creation or lost consumption. |
| Reliability | Loss before/after commit, lost ACK, process death, reboot, queue expiry, partial batches, concurrent routes, cross-transport resume in both directions. |
| Security | Wrong device/key, QR substitution model, expired/reused invitation, server-visible code, malicious relay, spoofed locator, tampered ciphertext, replay, wrong scope, unlink/revocation, key loss, malformed or oversized packet. |
| Privacy | No raw data in relay, logs or unauthorized sharing; no ARQS communication in local-only mode; no secret material in backups/artifacts. |
| Android | Physical Samsung devices, direct offline connection, LAN/Tailscale, IP changes, permission denial, background and locked device, Doze, force-stop and reboot behavior; battery/latency characterization. |
| UX | Nontechnical two-phone pairing, link cancellation, clear pending/last-sync states, permission recovery, conflict UI, light/dark themes and accessibility fonts. |

Use synthetic or explicitly approved non-private test data. Prefer deterministic tests and randomized/property-based delivery permutations for engine invariants; add integration tests with fake and real transports. Use actual persisted databases rather than only mock objects for transaction, restart and migration tests. Do not weaken tests to hide failures. Document skipped tests, flaky tests, physical limitations and unverified cases. Measurements should establish practical latency/battery targets; do not promise a specific background interval until verified.

## 12. Development and release policy

The [conflict engine and GUI handoff](sync/CONFLICT_ENGINE_AND_GUI_HANDOFF.md) records the current engine behavior, owner presentation requirements, shell and product-modularity direction, plus compatibility and release gates.

- Inspect the latest local commit and working tree; preserve the published 1.5.5 artifact/tag and all prior dev builds. Do not assume that the pending input-unit work has finished.
- Work in logical, reviewable increments; use existing version conventions and allocate the next unused dev version/code when generating an APK. No fixed release version is mandated by this plan.
- Every completed verified dev APK MUST have a corresponding local commit, SHA-256 and BUILD_INFO.md recording source commit, schema/protocol versions, test results, changes, known limitations and physical acceptance checklist. Local commits are authorized; no rewriting history. Local source checkpoints without builds are permitted where meaningful.
- Keep private keys, passwords, server tokens, real exports, test-device identifiers, and generated APKs outside tracked source. Audit logs, fixtures, commits and backups for privacy.
- No pushes, tags, GitHub releases, Google Play uploads, or public infrastructure deployment without explicit owner approval. Keep signing credentials owner-local. Full release qualification is a separate task after development acceptance.

## 13. Historical Stage A questions

The Stage C review verifies the pinned library and current profile conformance evidence and validates persistence, key lifecycle and the recoverable replay-to-application-commit seam.

These were the original Stage A review questions. The accepted Stage B contract and Production V1 decisions resolve the scope and policy questions. Remaining engineering and deployment checks are listed in the current V1 plan.

1. Current schema suitability, globally stable record IDs, atomic mutation coverage and backup compatibility strategy.
2. Causal/revision model, protocol encoding, operation retention, snapshot repair, and delete/restore conflict policy.
3. Stash reconciliation and visible representation of disputed inventory; safe selective sharing and dependencies.
4. Supported identity keys, secure asynchronous message protocol/library, remote link-code security and key rotation/revocation.
5. Native Nearby technology and actual Android device compatibility; network discovery/listener/background scheduling design and measured behavior.
6. ARQS client compatibility, queue limits/expiry, hosted versus custom server provisioning and privacy disclosures.
7. Multi-peer expansion, authority to share onward, and eventually reminder-sync semantics; keep these out of initial implementation unless required for the two-device case.

**Historical Stage A action (completed):** Perform Stage A. Produce a source-backed audit, architecture decision record(s), protocol proposal, migration plan and recommended implementation ordering. Identify which choices need owner approval, especially inventory conflict policy and security tradeoffs. Do not begin invasive schema changes, production networking, reminder refactors or remote publication solely on the basis of this plan. Once the design gate is approved, proceed in the logical implementation increments above.

## Reference material for the design audit

These public references establish candidate platform/protocol capabilities, not evidence that they are already integrated in Pumping Tracker. Recheck against the actual target SDK and selected libraries at implementation time.

- Android Developers — [Wi-Fi Direct service discovery](https://developer.android.com/develop/connectivity/wifi/nsd-wifi-direct), [Wi-Fi Aware](https://developer.android.com/develop/connectivity/wifi/wifi-aware), [Network Service Discovery](https://developer.android.com/develop/connectivity/wifi/use-nsd).
- Android Developers — [Local network permission](https://developer.android.com/privacy-and-security/local-network-permission), [Android Keystore](https://developer.android.com/privacy-and-security/keystore), [PeriodicWorkRequest](https://developer.android.com/reference/androidx/work/PeriodicWorkRequest).
- Tailscale — [IP and DNS addresses](https://tailscale.com/docs/concepts/ip-and-dns-addresses), [MagicDNS](https://tailscale.com/docs/features/magicdns).
- IETF — [RFC 9180: Hybrid Public Key Encryption](https://www.rfc-editor.org/rfc/rfc9180.html), [RFC 9382: SPAKE2 Password-Authenticated Key Exchange](https://www.rfc-editor.org/rfc/rfc9382.html). Candidates for security evaluation, not mandated algorithms or turnkey messaging protocols.


## 14. Binding owner decisions and Stage B requirements

These decisions supersede conflicting proposals in the Stage A audit/draft.

- **D1:** Offline writes with explicit inventory holds; preserve intake independently. Unified structural and semantic conflict review detects same-type possible duplicate Pump/Feeding records, timed overlaps, duplicate withdrawals, colliding bag labels and possible duplicate bags. Heuristics only nominate; never merge/sum silently. Document/test thresholds. A compact conflict warning and accessible count lead to centralized Profile → Synchronization review, including while paused. Offer appropriate suggestions and manual correction. Duplicate merges default to earliest event, allow alternatives and preserve nonconflicting notes. Keep Both is durable, shared and keyed to unchanged record content. Inventory Keep Both completes only with a valid resulting ledger. Linked changes/resolutions are atomic; concurrent resolutions are conflicts too.
- **D2:** Duplicate numeric physical bag labels are allowed, with stable origin-qualified disambiguation. No silent renumbering. Merge same physical bag, keep distinct bags or correct details explicitly; reconcile all dependent movements/withdrawal snapshots by stable IDs.
- **D3:** Physical QR establishes initial application trust. ARQS codes only enroll routing for an already trusted identity; no remote-only initial trust. Authenticated transport-independent E2EE, replay protection and durable identity verification are mandatory. The later independent E2EE amendment selects `hpke-ed25519.v1` and the independent library. Artifact and integration verification remain gated. Draft logical JSON is not a secure wire protocol.
- **D4:** No automatic deletion-wins for concurrent delete/edit. Ordinary causal deletes propagate and deletion suppression persists. Accepted imports enter shared history with durable import-event identity/provenance. Preview new/duplicate/conflicting/deletion-restoration records and shared effects; require explicit linked-dataset import approval. Do not create permanently unsynchronized records inside shared history. Replace requires explicit dataset separation or an approved restore/rejoin path.
- **D5:** Initial scope is coherent all tracking data: Pumping, Feeding, Stash, dependent profiles and applicable child/Journey data. Units, layouts, device preferences, credentials, drafts/timers and execution state remain local. Reminder synchronization remains a future extension after its refactor.
- **D6:** Native infrastructure-free Nearby and IP/LAN/Tailscale are approved; no ARQS or Play Services requirement for local sync. The official ARQS checkout remains read-only. Its response hardening is a separate task; production integration waits for a reviewed bounded client artifact, without blocking engine/local work. No duplicate HTTP client or ineffective post-response workaround.

**Current implementation authority:** Preserve the accepted Stage B artifact. Stage C may integrate a pinned, versioned experimental artifact from the independent E2EE project for development testing. Production security acceptance remains mandatory. Verify authenticated checkpoint coordination in integration and keep cryptographic replay retention separate from application journal retention. Commit completed checkpoints locally. Build only meaningful milestones. Pushes, tags, publication and uploads require explicit approval. Reminder and navigation redesign remain deferred.

Detailed persistence and validation requirements: [Stage B implementation contract](sync/STAGE_B_REQUIREMENTS.md).

### Independent transport implementation

The owner authorized local and optional hardened ARQS transport work in parallel with the independent E2EE project. Only synthetic payloads may be used before integration. See [transport verification and physical test procedure](sync/TRANSPORT_VERIFICATION.md). The V1 qualification gates include authenticated checkpoint coordination. The infrastructure-free physical gate is deferred with those transports. There is no production synchronization entry point in this checkpoint.

The debug-only Transport Lab is the consolidated device qualification fixture. It exercises fixed synthetic probes and foreground teardown. Real-device results are still required before closing the transport gates. See [the physical test procedure](sync/TRANSPORT_VERIFICATION.md#transport-lab-apk).

Physical transport findings live in the transport qualification reports and the independent worktree evidence. They do not reopen accepted Stage B or qualify experimental radios for production. Primary integration and independent transport work retain separate source and device-qualification boundaries.

The 1.6.11-dev owner test confirmed Tailscale connectivity over the existing IP transport under controlled cellular conditions. The owner accepted the 1.6.12-dev functional ARQS correction. Normal-app integration and production security qualification remain household-use gates. Existing paired identities can bootstrap an ARQS route through authenticated IP when both sides enable the same relay. After enrollment the relay carries encrypted envelopes asynchronously while the recipient is offline. This does not relax any production E2EE or real-data gates. See [owner findings and retest](sync/OWNER_RETEST_RECONCILIATION.md).

## GUI relocation note (2026-12-17)

The GUI track's Settings migration ([gui/SETTINGS_MIGRATION.md](gui/SETTINGS_MIGRATION.md)) makes the existing synchronization screen reachable from Settings, and then restyles it. The screen keeps the same activity, runtime, authorization, legal text and protocol. It changes no engine, transport or authorization behavior, and none of the requirements above.

Status (followup 16 CP4): Settings → Synchronization launches the existing activity by the same intent as Profile;
Settings → Conflict review opens the existing review sheet. No second controller, runtime or store exists.
