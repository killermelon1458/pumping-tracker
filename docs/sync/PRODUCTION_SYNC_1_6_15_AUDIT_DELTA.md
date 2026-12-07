# 1.6.15 independent synchronization audit handoff

Use the accepted baseline `dc5ceef575f4a1584ea6c57878b98cee781aa91c` and the final 1.6.15 source commit named in the local qualification reports. The independent review remains open. This document identifies implementation changes for review and does not assert an audit result.

## Unchanged dependency pins

- ARQS E2EE independent V1 checkpoint `cf002c5ec75ead9e04171f56d322c63f89dcb953`, Kotlin core and Android adapter version `0.2.0-dev.2`.
- Hardened ARQS Kotlin client `0.1.1`. Gradle verifies the exact binary artifacts and dependency metadata against the existing SHA-256 pins.
- No changes to the cryptographic primitives, protected wire format, trust roots, key lifecycle or ARQS network endpoints. The existing threat model, key-compromise limitations and explicit approval gates remain in force.

## Application-layer changes to review

- `TrackingMergeReview` binds a directional action, relationship and both reviewed histories to replacement approval. The target must complete a native recovery backup. Source activation creates a new authorized database lineage, and the target checks the source manifest and its current reviewed state again before one transactional installation. Peers cannot turn a Merge approval into Replace consent.
- `TrackingCheckpointTransfer` stages one bounded transfer per relationship in small pieces. Pages are carried in the usual E2EE messages. The E2EE adapter commits replay protection and accepted staging together. Local recovery checks the full logical checkpoint digest and scope before touching live records. Pending local work blocks linked recovery. Checkpoint staging stays separate from the immutable replay retention policy.
- `SyncEngine` reuses existing projection validation and checkpoint installation for directional adoption. The discarded dataset is not translated into a set of deletions. The local completion marker for the 1.6.13-dev store migration survives normal history replacement.
- Larger joins authenticate compact projection digests, counts and deletion-marker counts when the individual list will not fit into a bounded review. Counts are informational. They do not authorize a different history.
- The existing backup/device-transfer rules exclude synchronization tables and credentials. Manual recovery exports use native JSON and contain tracking data, so the receiving device explicitly chooses the destination.
- Combined mode adds capped direct-connection retries while an enrolled ARQS route is available. Network change and explicit Sync now can retry immediately. Authentication and durability checks are unchanged.

## Remediation of the independent findings at 7d3dc1e

- **PSA-01.** Join refuses the local replica, even with a different epoch. Activation pins the approved manifest. Later offers cannot switch the peer’s origin or undo established activation. The engine independently refuses newly received operations under its own replica. An exact known replay remains idempotent.
- **PSA-02.** Permanently unusable entries from the authenticated local inbox receive the uniform received acknowledgement and leave the queue. This includes foreign senders, wrong destination/header, invalid carrier frames, and groups outside the active authorization. A retryable transport or identity failure keeps custody.
- **PSA-03.** Unpair persists the endpoint revocation before attempting network cleanup. An enabled relay retries outstanding revocations and prunes unexpected links when a peer endpoint is pinned. Disabled remote sync makes no cleanup calls. A captured live link code can still cause a temporary routing disruption before the legitimate route is established.
- **PSA-04.** Ambiguous submissions retain the packet ID. After confirmed custody the sender waits six hours before another submission without an application receipt. Re-deposit remains possible after lost receipts or expired packets. Relay custody does not confirm application acceptance.
- **PSA-05.** A durably journaled hold earns an authenticated acceptance receipt and releases relay custody. Outgoing work can continue past it. A hold does not advance the applied frontier or assert freshness. The conflict and inventory restrictions remain active until normal resolution.
- **PSA-06.** Inbound and outbound IP sockets and workers use separate budgets. Inbound frame headers have an absolute one-second deadline, subject to the shorter configured connection deadline. A sender can still occupy the inbound budget with valid frames. Per-source scheduling and interface restriction remain future hardening.
- **PSA-07.** Normal invitations expire after ten minutes and cancel when replaced, hidden or the pairing screen is left. Rotation retains the step. A killed process can leave an undisplayed pending invitation until its short expiry. The QR and instructions scroll into view once per displayed step.
- **PSA-08.** Explicit identity reset fences application authorization durably before the adapter resets cryptographic identity. Local tracking data and review history remain. Disconnect falls back to a local fence if the identity cannot load. The user must pair again before exchanging records.


## Final re-review findings at 10d2e1e

- **PSA-09.** A pending Merge or Replace persists the local manifest that the peer can pin during activation. Merge still requires the matching approvals and the same local writer, then uses the current local records for its baseline, including records made while waiting. Replace still requires the live history to match a verified recovery backup. If tracking changes before installation, the recipient reviews the current history and saves a fresh backup. The accepted source manifest, source digest, and new dataset ID stay unchanged. Unpair cancels an unfinished authorization before changing its action. Stale checkpoint requests are acknowledged and may receive an authenticated unavailable response. Deterministic rejection of malformed or disallowed review offers and checkpoint pages releases queue custody. Storage and reply submission failures remain retryable.
- **PSA-10.** Linked recovery defers while local conflicts or unconfirmed writes exist. A failed install rolls back fully. Deterministically unusable complete transfers are cleared and their digest is suppressed across restart, with normal synchronization passes continuing. A different checkpoint can be transferred automatically. Explicit Sync now permits another linked recovery attempt, while an initial Replace retry requires review and a verified recovery backup. Storage failures retain staging for a later attempt. Checkpoint staging and rejection records are independent of cryptographic replay history.
- **PSA-08 residual.** Unreadable relay credentials still require separate recovery work. Dropping the vault would abandon the existing relay node and invalidate the other device's pinned endpoint. Safe recovery needs explicit relay identity replacement, peer route re-enrollment and a policy for an encrypted queue the old credentials can no longer access. IP remains available, and no app-data reset is recommended. The E2EE identity reset remains separately supported.
- **PSA-06 residual.** Valid-header peers can still exhaust the bounded inbound allowance. Outbound traffic is separately budgeted. Per-source fairness is deferred.
