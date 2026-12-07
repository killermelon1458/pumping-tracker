# Pumping Tracker — Stage C reusable E2EE architecture addendum

The current [Stage C consumer contract](STAGE_C_E2EE_INTEGRATION.md) governs library ownership, the security profile, pairing, carrier mapping and security-state integration. The Stage B logical data engine remains independent of that library.

**Date:** 2026-11-29
**Status:** Historical architecture amendment. The Stage C consumer contract records the selected development profile and exact pin. Production approval remains separate.
**Suggested repository location:** `docs/sync/STAGE_C_REUSABLE_E2EE_ADDENDUM.md` (adapt to the actual existing documentation layout).

## 1. Authority and scope

This addendum supplements `SYNCHRONIZATION_PLAN.md`, the Stage A audit, logical Pumping Sync protocol draft, and the subsequent owner-approved decisions governing Stage B and later stages. It refines the security boundary and adds a specific reusable module requirement. It does not replace the synchronization engine, reopen approved domain decisions, or authorize changes to ARQS.

The latest owner decisions remain authoritative over earlier draft proposals. In particular, initial trust in Pumping Tracker requires physical out-of-band pairing; ARQS codes establish routes only. The original plan's allowance for remote-only initial pairing is superseded for this application. A single physical QR scan with secure mutual verification is preferred; two-way scanning is acceptable if required by the reviewed construction. Forward secrecy is preferred; a reviewed non-ratcheting first profile is acceptable if its limitations are explicit. Reminder synchronization and the navigation rebuild remain deferred.

At the time of this amendment, Codex reports 510 passing debug unit tests, passing debug lint and 25 tooling tests, with Stage B acceptance still open. These are reported results, not independently rerun evidence. Outstanding Stage B dependency, repair/replay, stale import approval and Android integration verification must continue under the existing contract. No Stage C implementation or new APK is authorized merely by adding this document.

## 2. Objective

Use Pumping Tracker as the first production consumer of a reusable, transport-independent E2EE protocol and its first Kotlin/JVM implementation. A future chat application or another program should be able to use the same implementation, or independently implement its documented wire contract in another language, without importing Pumping Tracker or ARQS-specific code.

Design for eventual independent extraction and publication, not for a separate library release now. No second encryption implementation, speculative framework, new remote service, or additional transport is required.

## 3. Module and responsibility boundaries

Suggested names are illustrative; inspect the actual Gradle layout before choosing final names.

| Component | Responsibility | Exclusions |
|---|---|---|
| `e2ee-core` (Kotlin/JVM Gradle library) | Versioned secure envelope encoding/decoding, cryptographic identity and public-key binding, reviewed pairing state machine, key possession and mutual authentication, encryption/decryption, key epoch and replay semantics, narrowly scoped storage/crypto interfaces | Android APIs, Room, Compose, Pumping domain types, synchronization protocol types, ARQS, sockets, HTTP, BLE, platform schedulers |
| `e2ee-android` (Android library, where necessary) | Android Keystore-backed or Keystore-wrapped key handling, secure persistence, Android provider/platform compatibility | Business record authorization, application UI, sync engine, transport selection |
| Pumping security integration (app-owned) | Map installation/replica and dataset identity to authenticated cryptographic identity, user consent, peer labels, sharing scope and revocation policy, QR UI, persist application state, enforce authorization, map authenticated receipts to engine | Independent encryption or pairing implementation, transport-based trust |
| Sync protocol/engine | Canonical logical messages, domain operation IDs, causal reconciliation, durable business receipts, conflicts, import/backup, convergence | Cryptographic primitives, transport-specific trust |
| Coordinator and transport adapters | Scheduling, discovery, routing, retry, durable envelope transport and delivery feedback | Decrypting tracking records, authenticating peer identity from locators, changing ciphertext or domain data |

Dependency direction: the application depends on the reusable core (and Android adapter); the Android adapter implements core abstractions. The core depends only on reviewed cryptographic and necessary serialization libraries and JVM APIs. ARQS is a separate reusable transport client consumed through the Pumping ARQS adapter. Neither library depends on the other. Keep the reusable module tests runnable without an Android SDK, emulator, network access or Pumping Room database where practical; platform tests are separate.

Use small byte-oriented interfaces rather than domain-specific objects: input payload bytes, authenticated application/protocol context, expected peer/key identity, and an immutable protected envelope. Return authenticated identity/context and verified bytes, or typed failure. Generic context identifiers and version fields are acceptable; do not put Pumping entity or dataset rules into the library. The app supplies and verifies expected context and enforces authorization before applying records. Cryptographic validity is not authorization to access a dataset.

The library should supply secure defaults, not require consumers to design nonce generation, handshakes, key schedules, signature bindings or verification order. Do not expose a confusing array of low-level algorithm choices. A minimal secure public API can provide invitation creation/consumption, pairing confirmation, protect/open, and key lifecycle operations as dictated by the chosen protocol. Names and precise interface shape are design decisions, not frozen here.

## 4. Independent, language-neutral protocol specification

Create a dedicated E2EE protocol document (suggested `e2ee-core/docs/PROTOCOL_V1_DRAFT.md`, with a distinct title/namespace from the Pumping Sync draft). It must be sufficient for an independent implementation without referring to Kotlin class layouts, Java object serialization, Gradle, Android storage or ARQS behavior. Avoid inventing a new cryptographic primitive or claiming an independently reviewed protocol before such review exists.

Before production encryption or pairing is enabled, specify and review:

- Protocol identifier, wire version, suite/profile identifiers, mandatory capabilities and compatibility/downgrade behavior. Independent of Room, backup, Pumping Sync and ARQS versions.
- Exact byte encoding, framing at the envelope level (not a socket or ARQS frame), lengths/limits, binary/text encodings, canonicalization where used, field ordering if relevant, validation and unknown-field rules. Define the exact authenticated bytes, not just example JSON.
- Supported cryptographic suite, normative standards/library versions, key types/encoding, fingerprint derivation, randomness requirements, KDF/nonce handling as defined by the reviewed construction, AEAD and sender authentication, and testable failure behavior.
- Identity creation, proof of key possession, mutual trust establishment, invitation representation and lifecycle, explicit confirmation, role/transcript/context binding, cancellation, expiry, single-use and recovery. Specify what assumptions make a QR scan trustworthy. QR camera/rendering and application-specific locator hints stay outside core cryptographic processing except where explicitly bound as authenticated opaque context. No tracking payload may be sent before trust and authorization are confirmed.
- Independent asynchronous envelope delivery: sender/recipient binding, security/application context, key epochs, message identity, version negotiation, replay/deduplication semantics, reordering, offline delivery, key rotation, queued old-key handling, revocation and key loss. Document state required to enforce each guarantee after restart.
- Metadata visible in outer envelopes and to relays; no domain data in clear routing headers. Define authenticated control messages and receipts without giving the core knowledge of application receipt meaning.
- Threat model and non-goals: network/relay adversary, wrong identity, tampering, replay, downgrade, malformed input, resource exhaustion, invitation substitution; explicitly document endpoint compromise, metadata exposure, denial of delivery, local database/export confidentiality, and any lack of retrospective confidentiality/forward secrecy. No guarantee of protection against compromised authorized peers.
- Security state format and migration compatibility, including key alias/wrapping format or adapter storage contract, versioned persisted state, stable namespaces and compatibility rules. Separate local storage representation from the interoperable wire format.
- Normative interoperability fixtures with synthetic test keys/randomness and expected encoded/authenticated bytes, positive and negative cases, and reproducible instructions. Production randomness must never be controllable through a public unsafe test hook.

The Pumping Sync draft continues to govern plaintext payload semantics. The E2EE specification governs their protection. Pin the chosen E2EE protocol/profile to the trusted peer relationship; negotiation and authenticated upgrades must not permit silent fallback. Do not freeze illustrative Stage A JSON envelopes as production wire merely to complete documentation.

## 5. Security profile and implementation constraints

Evaluate maintained, reviewed asynchronous messaging protocols or a standards-based authenticated envelope construction using established implementations. HPKE by itself does not provide general replay protection or recipient-compromise forward secrecy; an unauthenticated hybrid primitive is insufficient. TLS or a connection-bound session alone is insufficient for queued store-and-forward messages. Do not combine primitives ad hoc or implement a custom ratchet. Document license, dependency footprint, maintenance status, JVM and Android API 26 compatibility, provider/Keystore behavior, and actual verification evidence. Select one reviewed initial profile; later suites are extension possibilities, not a requirement to implement negotiation for hypothetical algorithms now.

Use separate identities/keys and domain-separated security contexts per consuming application by default. Reusing the library must not cause cross-application trust, key reuse, or acceptance of ciphertext intended for another application/protocol. Pairing UI, sharing permissions, dataset lifecycle, transport enrollment and authorization are consumer policy. For Pumping, physical initial pairing is mandatory; a malicious ARQS relay cannot establish trust or replace pinned keys by changing its own routing records. Do not add remote-only pairing for hypothetical consumers in this stage.

Private keys must be non-exportable when supported or securely wrapped using a reviewed platform strategy. Never use APK signing keys. Android backup/extraction and native exports must exclude identity, trust credentials, replay state and transport secrets. A reinstall/restore that loses security state must not silently reuse a prior identity/key/counter epoch; use the approved re-pair/rejoin policy.

Do not confuse secure-message replay handling with application operation deduplication. Persist sufficient cryptographic replay/epoch state, with bounded retention and an explicit policy for old envelopes. Design a recoverable interface between authentication, replay bookkeeping and application durable processing. A crash after cryptographic authentication but before the Room commit must not cause permanent loss; a replay after durable processing must not repeat business effects and must permit recovery of the recorded authenticated receipt. Do not claim atomicity across independent storage systems without demonstrating a recoverable transaction/state machine. The application owns durable business receipts, scope authorization and the decision to acknowledge transport delivery.

Persist protected outgoing envelopes and resend unchanged where required by the selected suite. Route changes must not create new application identities or require re-pairing. An approved fresh envelope for a repair/retry retains original application operation IDs. A transport cannot make a peer trusted merely by returning a successful delivery status.

## 6. Extraction and compatibility

Keep core source, tests, specification, fixtures, dependency declarations, license notices and public API documentation together. No build-time dependency on a developer's home directory or on Pumping source. A separate repository or published Maven artifact is not required now. Ensure a standalone JVM consumer can instantiate the library using non-Android test adapters.

Choose stable protocol identifiers, identity encodings, key namespace/alias rules and persisted security state format before production enrollment. Future moving of Gradle modules, changing a Maven coordinate or replacing a source dependency with a binary must not alter on-wire behavior, peer fingerprints, Android key aliases or persisted state. Keep package/artifact naming pragmatic; do not create a second repository or publish externally without authorization. Future profile upgrades may require an authenticated transition; extracting the unchanged implementation should not require one.

Design for potential future chat and other consumers by keeping payloads opaque and security contexts explicit. Do not implement chat sessions, groups, multi-device membership, general secure file transfer, messaging history, arbitrary cipher plugins, or future ratchets simply for reuse. Initial requirements are two mutually trusted peers, secure asynchronous messages, reliable retry and physical pairing.

## 7. Stage integration and validation gates

**Stage B:** Continue current implementation and verification. Record this addendum and link it from authoritative planning and work-state documents. No new module, crypto dependency, production key migration, schema change or expansion of the Stage B acceptance boundary solely to satisfy this addendum. If existing Stage B interfaces would force transport or domain coupling into the future security layer, document the mismatch for Stage C; make only already-necessary Stage B corrections.

**Stage C design checkpoint (part of C, not a new release or artificial stage):** Before production crypto implementation, present an exact library/profile recommendation, threat model, pairing flow, wire and persisted-state drafts, security/application storage seam, Android feasibility results and known limitations for owner review. If no sufficiently reviewed construction fits, stop and raise the blocker rather than inventing one. Contained synthetic feasibility experiments may proceed within previously authorized boundaries.

**Stage C implementation:** Implement reusable core and necessary platform adapter, then directly integrate them with the existing engine and first local transport. Preserve physical pairing and usable sync UI. One implementation is used by both tests and actual application; no parallel app-specific security path. Retain original physical-phone and no-ARQS Stage C acceptance conditions. Nearby no-router completion remains mandatory by the applicable local-connectivity gate. Do not weaken existing Stage B verification.

**Independent verification:**

1. Standalone JVM tests for identity, pairing, message protection, context binding, restart and state transitions; no app dependencies.
2. Published-standard known-answer vectors for selected primitives/construction and protocol-level fixed fixtures with exact bytes; distinguish synthetic expected-output vectors from independent interoperability proof. Where practical verify fixtures with an independent maintained implementation or small cross-language reference harness, not a second production library. If independent cross-language execution is not feasible, document that limitation and do not claim it occurred.
3. Adversarial tests: malformed/truncated/oversized frames, altered fields/ciphertext/tag/signature, unknown versions/suites, wrong sender/recipient/context, identity substitution, expired/reused/cancelled invitations, failed mutual confirmation, replay and reordering, revoked peer/key epoch, and crash/retry behavior. Include input limits before large allocation.
4. Android adapter tests: API/provider feasibility, protected key persistence, process/reboot recovery, missing/invalidated key, backup exclusion, fresh identity after restore, and real supported devices; report unverified device/API cases.
5. Pumping integration: use real library and actual persisted databases; authenticate before domain parsing/application, enforce dataset/scope consent, encrypted application ACKs, crash between decrypt and commit, lost ACKs, duplicate and reordered envelopes, no double application, existing local functionality, safe unlink/rejoin. Verify no record plaintext reaches a transport or logs.
6. Dependency boundary review and a standalone sample/harness consuming the same core artifact; prove no Pumping/ARQS/Android dependency in the JVM module. Check stable identity and storage assumptions needed for eventual extraction.

**Stages D/E:** Extend transport coverage using unchanged security semantics, with cross-route recovery and asynchronous delivery tests. ARQS enrollment for already paired devices authenticates route binding against pinned keys. No remote-only initial trust. Use the hardened Kotlin ARQS client artifact when available; keep `~/git/arqs` read-only from Pumping.

**Stage F:** Integrated security, migration, stress, accessibility and physical acceptance; document guarantees and limitations accurately. No release, tag, push, public protocol claim or independent library publication without explicit approval.

## 8. Required documentation updates

When incorporating this amendment into the repository, add links and brief normative references in:

- `SYNCHRONIZATION_PLAN.md` sections 2–4 (mandatory reusable boundary, trust and protocol), Stage C and E in section 10, verification matrix in section 11, and unresolved security decisions in section 13.
- Stage A audit security and implementation-order sections, and the Pumping logical protocol draft's secure-envelope references. Preserve historical audit evidence; mark superseded recommendations rather than changing historical claims.
- Current task-specific work-state file and Stage B/Stage C handoff contract. Keep work-state concise and local/ignored. Do not commit it or secrets.

If the local plan already incorporates later owner decisions, preserve them. This amendment is not permission to replace newer repository documents with older conversation copies. Keep existing source checkpoints, development builds and stable release intact. Local documentation/source commits follow existing project policy; no publication or remote modifications.
