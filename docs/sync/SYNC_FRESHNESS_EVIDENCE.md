# Synchronization freshness: available evidence and implemented semantics

Scope: owner brief "GUI-1 Revision and Validation" §2 (PT-0024). This uses only information the existing protocol already carries. It changes no protocol message, encryption, reconciliation or conflict handling. Code: `TrackingFreshnessLedger.kt` (persistence and rules) and `SecurePreview.kt` (authenticated inputs).

## What the protocol already carries

**Manifest.** `SyncProgress` = dataset, per-origin contiguous **applied** position (`through`), the digest at each position (`tips`), checkpoint identity and `complete`. It is a cut of the replica's applied history, not a counter. `SyncEngine.covers(p)` is true only when the local applied frontier contains every position in `p` with matching digests, the same checkpoint and a complete vector. Received-but-held or missing operations do not count.

**Sender state.** `senderState = {asOf, progress}`, where `asOf` is the sender's clock and `progress` its applied manifest, both read in one transaction. It is attached inside the end-to-end authenticated payload of:
- every operation group: sealed once and replayed byte-identically, so `asOf` is its first preparation time;
- IP `progress-v1` requests and replies;
- ARQS `relay-progress-request-v1` and `relay-progress-response-v1`.

**When manifests are sent.**
- **IP:** every foreground pass, every 1–20 s with backoff, runs a challenge-bound `progress-v1` exchange with the reachable peer.
- **ARQS:** when the local outbox is empty, each relay cycle deposits a `relay-progress-request-v1`. The interval is ≥30 s when progress is unchanged and ≥2 s after a change.
- **Offline changes:** they create groups that carry sender state when they are later submitted.
- **Asynchronous use:** a sleeping peer's mailbox accumulates the awake device's groups and progress requests. On waking, it drains them, applies the groups, then evaluates their sender states.

**What a receiver can conclude.**
- **Coverage (one direction):** an authenticated sender state at `asOf = T`, whose progress the local applied frontier covers, proves that this device holds everything the peer had applied at T. This works asynchronously; the peer need not be online.
- **Mutual (both directions):** a challenge-bound comparison in which the peer's current progress equals the local progress proves agreement now. The challenge is a fresh nonce over IP, or a relay probe answered within 60 s. It is stamped with the local clock.
- **What the peer knows of this device:** the peer's manifest includes this device's origin. Equality, as in mutual, proves the peer has all local changes. Coverage alone does not, so local outstanding changes remain shown as pending: the pill shows "Last synced", never "Synced", while `pending > 0`.
- **Relay acknowledgments and custody:** they establish delivery to the relay only. They are never used as freshness.

**How status is derived, persisted and published.**
- `sync_interface_status(peer, dataset, mutual, covered)` is persisted.
- `sync_interface_coverage` keeps up to eight recent staged peer cuts.
- `SecurePreview.loadTrackingStatus` fills `lastReconciliation`/`lastPeerCoverage`.
- The runtime publishes these as `TrackingSyncStatus.mutualAt`/`peerCoverageAt` and reads them before any network work at start (PT-0020).
- `lastSynced = max(mutualAt, peerCoverageAt)`.

## Defects found (PT-0024)

1. **Mutual freshness was stamped only when the local cut changed.** A table `tracking_mutual_cut` suppressed re-stamping while the data stayed the same. Two idle, communicating devices kept the time of the last record change: the owner saw 7:30 at 7:40.
2. **Coverage was pinned to the first time a peer cut was seen.** `INSERT OR IGNORE` keyed on the cut kept the original `asOf` when an unchanged peer stated the same progress again. Asynchronous ARQS updates without new records therefore never advanced freshness.
3. **A relay progress response arriving after its 60 s probe window was discarded.** Its authenticated sender state was never used.

## Implemented semantics

- Every authenticated, challenge-bound equal-progress comparison stamps mutual freshness at the local verification time, whether or not records changed.
- A peer sender state is staged with its own `asOf`. A repeated cut moves to the newest `asOf`.
- Coverage becomes the newest staged `asOf` whose progress is fully applied locally. It never decreases, unless a stored value lies in the future of the local clock.
- A late relay response contributes coverage only, never mutual.
- **Displayed time:** `max(mutual, coverage)`, persisted per relationship and dataset, and restored at start before network work.
- **Pill:** "Synced" when that time is under one minute old with no pending changes, relay custody or actionable problem; otherwise "Last synced …". "Syncing" appears only while records are transferred or applied. Progress probes and empty polls never set it. The conflict indicator is unchanged.

**Clocks, duplicates and ordering.**
- Duplicate envelopes are rejected by E2EE replay protection before staging.
- Older or out-of-order states cannot lower coverage (`max`).
- A sender `asOf` later than the local clock is ignored (not clamped). A peer whose clock runs ahead therefore cannot advance coverage until the local clock passes its value. Mutual freshness is unaffected, because it uses only the local clock.
- A local clock moved backwards withholds stored future values until the next verification or coverage, which replaces them.

**What is not claimed.**
- Connection establishment, relay authentication, polls, empty mailboxes and deposited packets never advance freshness.
- A manifest whose referenced changes are missing or held never establishes coverage.

## Verification

See `GUI_1_REVISION.md`.
