# Pumping Sync v1 — Stage A logical protocol proposal

The current [Stage C consumer contract](STAGE_C_E2EE_INTEGRATION.md) governs library ownership, the security profile, pairing, carrier mapping and security-state integration. The Stage B logical data engine remains independent of that library.

**DRAFT / NOT IMPLEMENTED / NOT A FROZEN SECURITY PROFILE.** Governed by [the authoritative plan](../SYNCHRONIZATION_PLAN.md) and [Stage A decisions](STAGE_A_AUDIT.md). No peer may advertise production compatibility merely by implementing these illustrative JSON structures. The security suite, exact canonical serializer, binding/rotation handshake and crypto known-answer vectors still require review.

## Namespaces and representation

- Application protocol: `pumping-sync`, proposed major version1. Negotiate supported versions and capabilities after authentication; pin the agreed result to the session/envelopes. Required unknown capability → explicit incompatibility, never silent field removal. Room9 (proposed), native backup7 (likely) and ARQS packet version1 are independent of Sync v1.
- Dataset is one shared tracking history, distinct from installation identity. Two populated installations choose/confirm one dataset through bootstrap preview, without replacing either history during Merge. The approved separate Replace workflow is an authorized one-way adoption or rejoin with recovery backup protection. See [Production V1](PRODUCTION_SYNC_V1.md).
- Replica ID is random and key-bound; writer epoch is random and never reused after counter/key loss. Entity ID remains an opaque existing string, scoped by dataset and entity type; do not insist on UUID syntax for imported records. New native records and operation/message IDs use UUIDs.
- Group identity: globally unique UUID plus unique `(originReplica, writerEpoch, sequence)` dot. One committed group can have multiple members. An entity revision references group ID and typed member key; `base` contains all heads observed by the edit. Same ID/dot with changed content is a hard integrity error.
- Proposed logical encoding is UTF-8 JSON with an approved [RFC8785 JCS](https://www.rfc-editor.org/rfc/rfc8785.html) implementation for canonical hashes/signatures. Exact integers such as microliters, milliseconds, seconds, counters and indices are decimal **strings**, not IEEE754 numbers. Version/schema integers are bounded small numbers. Null is distinct from absent, empty and zero; no NaN/Infinity, duplicate keys, invalid Unicode or implicit Unicode normalization. Record notes remain exact strings. Do not use `JSONObject.toString()` as a cryptographic canonical serializer.
- Schema fields are allowlisted; unknown mandatory semantics reject the group. All required nullable fields are present explicitly. Domain entity v1 must specify complete current saved-field mappings before B freezes fixtures: Session/phase list, Feeding, PumpProfile, FormulaProfile, Bag, Movement, Withdrawal and typed tombstones. A schema needs no reminder or preference payload today; future types can be explicitly negotiated later.
- Payload carries original event timestamps and existing metadata, but causality is independent. Integer-microliter arithmetic and nullable nursing/end-time semantics match the domain validators. Views/stats/cached totals are not protocol records.

## Logical message contract

This draft defines logical payloads. The [reusable E2EE amendment](STAGE_C_REUSABLE_E2EE_ADDENDUM.md) requires a separate language-neutral secure wire specification and reusable Kotlin/JVM implementation consumed directly by Pumping.

Every authenticated logical message has:

```json
{
  "protocol": "pumping-sync",
  "version": 1,
  "messageId": "00000000-0000-4000-8000-000000000001",
  "datasetId": "synthetic-dataset",
  "senderReplica": "synthetic-a",
  "recipientReplica": "synthetic-b",
  "scopeId": "all-tracking-v1",
  "scopeEpoch": "1",
  "type": "summary",
  "body": {}
}
```

These are synthetic placeholders, not actual device identifiers. The complete logical message is encrypted/authenticated. The secure outer envelope exposes only needed pseudonymous routing/key-profile information, size and opaque ciphertext. Sender/recipient, dataset/scope/epoch, message ID, type and selected protocol/security profile are bound to authenticated context and verified for consistency. No clinical data or entity metadata is clear ARQS headers.

| Message | Required semantics |
|---|---|
| `hello` / `capabilities` | Supported protocol, security and entity schemas; peer possession/trust confirmation; requested scope. This is not an unauthenticated downgrade endpoint. |
| `scope-confirm` | Both identities, dataset, permitted scope/epoch and initial history inclusion; no record data before mutual confirmation. |
| `summary` | Per authorized stream/origin durable accepted/applied progress and holes; snapshot generation/root; unresolved count. Does not imply a peer has no offline writes. |
| `snapshot-manifest` | Consistent Room cut W, entity/schema counts, typed tombstone coverage, content hashes and bounded chunk list. Current sender attests baseline provenance; do not invent original authorship for imported records. |
| `snapshot-chunk` / `group-chunk` | Manifest ID, chunk index, exact byte length/hash and protected bytes. Stage durably; publish no partially received group. Duplicate same-index different bytes is rejected. |
| `changes` | Complete bounded atomic groups or complete-group manifest references, causal/base metadata and domain payloads. Never a generic SQL patch. |
| `need` | Specific missing ranges, manifests, dependency IDs or checkpoint request. Authenticated and scoped to avoid data enumeration/leakage. |
| `receipt` | For each group/digest: applied, already-processed, durable-pending-dependency, durable-pending-conflict, rejected-unsupported, rejected-invalid or retryable. Distinguish final acceptance from a transport send result. |
| `checkpoint` / `repair` | Verified compacted causal/deletion summary, with authenticated bootstrap/rejoin flow for history outside retention. Never silently reset peer cursors. |
| `resolve` | A new journal group naming every competing head/candidate, selected/corrected result and causal coverage. Concurrent resolutions can themselves conflict. |
| `key-update` / `unlink` | Authenticated security-context transition. Application trust revocation is separate from ARQS route revocation. Exact cryptographic lifecycle awaits D3 approval. |
| `error` | Bounded stable error code, retryability and non-sensitive context. No notes, stack traces, credentials or decoded tracking payloads. |

A group contains `id`, `originReplica`, `writerEpoch`, `sequence`, causal context, kind (`baseline`, `mutation`, `resolution`, `import`), and members. A member has `entityType`, opaque `entityId`, schema version, operation (`put`/`delete`/approved typed domain command), base heads and complete required value/tombstone. Disallow two members writing the same typed entity within one group. Session phases are the parent's ordered aggregate, retaining individual phase IDs.

An incoming origin claim is not trusted merely because it names a UUID. In the initial pair, accept newly authored operations only from the pinned authorized writer; signed baseline manifests can attest pre-existing state explicitly. Retired-origin evidence/checkpoints must preserve verified provenance. Third-party forwarding or new-writer enrollment requires a separately approved authorization model; it is not implicit in multi-origin fields.

## Receipt and recovery rules

1. Receive opaque bytes; enforce outer limits; authenticate/decrypt, pin/context/scope/version checks; parse under depth/count limits; verify group digest and causal/domain dependencies.
2. Under a Room transaction, match `(group ID,dot,digest)` against retained receipts. Exact duplicate → recorded outcome. Mismatch → integrity error. Unknown dependencies or legitimate conflicts → durably retain the full bounded group and its pending outcome. Valid applicable group → journal/projection writes, heads and applied receipt commit together.
3. Only then send an authenticated application receipt. A transport ACK is separate: ARQS can be ACKed after a complete encrypted inbox entry is persisted, even before domain application, because the receiver then owns recovery. In-memory receipt/decryption alone is insufficient.
4. Unknown/incompatible records must not be represented as applied. Rejected-unsupported stops futile hot-loop retries but remains visible as unshared/pending-upgrade work; retain source journal history for retry after capability change. Invalid packets receive bounded local rejection handling; do not send trust-bearing ACKs to unauthenticated senders.
5. Replays of a valid envelope may return the durable receipt without a second effect. Keep message replay indexes separate from operation receipts: a valid group can arrive in a fresh envelope through another transport. Lost ACK and post-ACK crash cases need disk-based tests.
6. Never derive progress from maximum received sequence. With101 and103 persisted,102 remains missing. `durably accepted` and `fully applied` frontiers differ when a conflict exists. Sender can suppress repetitive delivery after a durable-pending receipt, but reconciliation/history remains available until resolution/checkpoint policy permits compaction.
7. Only a successful authenticated exchange can establish an as-of reconciliation state. "Up to date" additionally requires no known missing operations/conflicts/dependencies; offline peer activity is unknowable. Transport-connected or relay-queued never means synchronized.

## Resource and transport framing proposal

- Start without compression. Candidate maximum plaintext message64KiB, bounded group chunk32KiB and secure-envelope frame96KiB. A conservative ARQS encrypted Base64 body then fits beneath the **default**, configurable256KiB server payload cap. Measure actual suite overhead and serialize the entire ARQS JSON before enforcing the cap; Base64/raw bytes are not the same size.
- Direct sockets use length-delimited opaque frames; reject oversized length before allocation, bound receive/read timeouts and number of outstanding chunks. Nearby and IP adapters share this byte contract; changing the route changes no identity/group/receipt.
- Logical imports/snapshots can exceed one message. Current files are limited to20MB through BackupFiles; size-test a provisional32MiB group budget and bounded staged-disk quota against the largest supported imports before fixing limits. Preserve existing valid import support with manifests/chunks and atomic publication, rather than splitting linked domain effects incorrectly. Per-peer quotas/backpressure and checkpoint retry are mandatory; no unbounded authenticated peer writes.
- ARQS packet `version` stays1, `packetId` is an explicitly persisted UUID (not generated anew per retry), `body` is Base64url secure-envelope bytes, `data`/`meta` are empty unless non-sensitive routing convention requires otherwise. A custom clear type can identify `pumping.sync.envelope.v1`; no entity IDs, notes, feeding kinds or unit settings outside ciphertext.
- Same packet ID → exactly same payload/ciphertext. A re-encryption/repair uses a new envelope/packet ID but retains original operation IDs. Server duplicate handling expires after ACK/TTL; never rely on it for once-only business effects.
- Proposed inbox polling uses a small packet limit rather than the server default100; cap the full HTTP response before string allocation. The current Kotlin client needs a reviewed bounded-response integration seam for this. Never treat a post-parse limit as a bound against hostile HTTP responses.
- Cryptographic suite IDs, ciphertext format, signature/AEAD binding and replay/key-rotation policy are deliberately unresolved. [RFC9180](https://www.rfc-editor.org/rfc/rfc9180.html) and [COSE](https://www.rfc-editor.org/rfc/rfc9052.html) are candidates, not permission to write custom crypto. TLS-only is insufficient for store-and-forward; unsigned HPKE does not authenticate a sender.

## Machine-readable core shape

[protocol-v1.schema.json](protocol-v1.schema.json) is a Draft2020-12 **logical core** schema for message context, changes and receipts. Other message bodies and full typed domain payloads intentionally remain unfinished design work. JSON shape validation does not authenticate a sender, verify a digest, enforce causality, reject every overflowing decimal string or establish domain validity. It is not a secure-wire implementation. No optional validator package is added to the application or required by the standard-library tooling suite.

## Synthetic Stage A vectors

[logical-vectors.json](logical-vectors.json) contains non-secret examples for:

- exact integer/null feeding values, including unknown versus measured-zero nursing quantity;
- receipt gaps, duplicate outcome and wrong-content identity rejection;
- two4oz removals against6oz and an explicitly unresolved inventory result;
- immutable reused record labels with different IDs;
- opaque legacy IDs that must not be rejected for lacking UUID syntax.

These are **logical expected-result vectors**, not encrypted wire fixtures, serializer conformance coverage, a production engine or cryptographic known-answer tests. The paired `tools/tests/test_sync_stage_a_audit.py` probes the current exported SQLite schema and fixture consistency. No random private keys, relay tokens or real records are included. Crypto KATs, malformed envelope tests and library interoperability vectors must follow the exact approved security profile; claiming those now would be misleading.

The Stage B gate must add persisted two-replica randomized delivery and crash tests: all operation permutations, concurrent edits/deletes, missing groups, scope revocation, stale backups, checkpoint compaction and inventory resolutions. The Stage C/E gates then exercise tamper/replay, invitation reuse, identity substitution, hostile relay and cross-transport resume with the real crypto implementation and physical devices.


## Binding owner refinements for Stage B

Structural delete/edit and concurrent resolution alternatives remain unresolved; there is no automatic deletion-wins policy for concurrency. Add versioned import-event provenance, semantic-candidate fingerprints, durable Keep Both/merge/correction decisions and stable bag origins. Resolutions name expected competing heads and update linked records atomically. Exact duplicate operation suppression differs from heuristic human-duplicate detection. All accepted approved imports enter the coherent shared dataset; destructive replacement requires explicit separation/rejoin. Initial trust is physical QR only; ARQS code-based remote trust establishment is out of scope. This logical draft/schema still does not define a finalized authenticated encrypted wire specification. See the [Stage B contract](STAGE_B_REQUIREMENTS.md).
