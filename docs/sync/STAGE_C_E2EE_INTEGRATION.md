# Stage C consumer contract

The owner selected ARQS E2EE Convention V1 Revision 2 for Pumping. The supplied baseline archive is `ARQS_E2EE_V1_Revision_2.zip` (SHA-256 `aee0c7f76108ef677ac99e2e269f3e3de9ba759834529331274a1f6c11e9e445`). Its `PROTOCOL_V1.md` governs security and wire behavior, `IMPLEMENTATION_PLAN.md` defines library validation, and `ARQS_INTEGRATION.md` governs the optional ARQS carrier. This supersedes the provisional profile, pairing and ownership recommendations in the Stage A and reusable E2EE drafts. The Pumping logical sync protocol remains a separate application payload design.

## Independent library and Android requirements

Consume the independently developed Kotlin/JVM library and Android security adapter directly. Pin exact versions and artifact checksums or verified immutable source provenance. The app owns only its pairing UI, repository and transaction adapters, application outbox and receipts, coordination, and transports. The dependency must support Android API 26 through current devices with Pumping's API 36 target and API 37 compile configuration. Verify the actual packaged providers, behavior on API 26, interruption and Keystore invalidation on current Android, dependency licenses and lack of a Google services dependency. Give the library developer an explicit transaction adapter contract before selecting the artifact. Integration and conformance testing remain Stage C gates.

Use durable application-specific keys and the two-artifact offline invitation and response. Users authenticate both artifacts physically and explicitly approve. ARQS codes only authorize routing for already paired peers. The Android adapter protects provider keysets using Android Keystore wrapping as specified upstream. Missing or inconsistent existing identity state requires explicit recovery or re-pairing. The initial `hpke-ed25519.v1` profile protects authenticated envelope contents independently of route, but offers no forward secrecy against later recipient key compromise. Captured envelopes can be decrypted after that compromise.

## Transaction and retention boundaries

- Authentication produces an immutable verified handle. In one transaction, recheck that the relationship remains active, resolve the relationship and message ID replay key with the signed digest, insert the acceptance record and persist the complete application inbox entry or atomic business changes. Report durable success only after commit. Identical replay returns the committed result, and different content under the same ID is rejected. Temporary failures roll back both writes. Room-backed inbox and replay adapters can use the same database transaction. If storage is split, integration requires a reviewed equivalent crash-consistent protocol.
- If acceptance stages an inbox entry, apply its business group separately using the engine's durable group receipt and operation ID. A transport ACK, encrypted-message acceptance and business application are distinct. A different encrypted-message ID can still carry a previously accepted business operation. Keep application retries and cross-transport deduplication independent of carrier IDs. Recover safely from interruption before commit, after commit and before acknowledgement, and between inbox staging and business application.
- Keep replay records for the lifetime of the active relationship. Only permanent revocation with a durable terminal tombstone permits replay-record removal under Revision 2. Journal checkpoints and backup restores cannot compact or roll back replay records. Exclude private keys, protected keysets, trust, invitations, clock and replay state, security inbox metadata and transport credentials from native backups and Android automatic cloud and device-transfer rules. A new installation pairs again.
- For ARQS, use the normative carrier header values, canonical standard Base64 for the binary envelope, empty data/meta, and authenticated HTTPS. Respect the actual relay packet budget including encoding overhead. ACK `handled` only after durable acceptance or verified duplicate. Deferred inputs require bounded durable ciphertext quarantine before ACK `received`. Temporary storage failures retain custody or leave the delivery queued. ARQS upstream remains read-only to Pumping and production integration still requires the separately hardened, reviewed client artifact.

## Integration entry and verification

A versioned experimental JVM core and Android adapter can be pinned for development integration before production qualification. Record the exact artifact coordinates, digest or immutable source revision, and API 26 build compatibility. Select the transaction adapter after inspecting the actual API. Production readiness requires separate security acceptance.

Exercise these behaviors through the integrated library and application:

- **Checkpoint authorization.** Bind acknowledgement to the authorized relationship, dataset, causal cut and exact checkpoint digest. Exercise a missing peer acknowledgement, a revoked or wrong-dataset peer, a changed cut, and a valid retry after interruption. Only the valid current quorum may authorize compaction.
- **Recovery and delivery.** Rejoin a stale replica with an authenticated checkpoint and compatible buffered tail. Preserve incompatible unsent work. Drop the receipt, retry across available routes, and verify that deleted records stay deleted and inventory effects happen once.
- **Independent retention.** Replay a previously accepted envelope after application compaction and ordinary backup restoration. The security replay result must survive, with no new inbox entry. Also use a fresh authenticated message ID carrying the same operation to verify business-level deduplication. Exercise rollback before replay and inbox commit, and a crash after commit before acknowledgement.

## Experimental public API check

The upstream JVM API exposes caller-approved invitation and response inspection, `seal`, side-effect-free `open`, and `acceptVerified` with an `AcceptanceHandler` that receives the same blocking `StoreTransaction` used for replay. A handler failure returns transient application failure and rolls back both writes. An ordinary duplicate bypasses the handler. Android must provide a shared durable transaction at this seam before reporting acceptance. Avoid a coroutine bridge that opens a second independent Room transaction from inside the blocking handler. An inbox committed together with replay state can be drained later by the existing suspend-based sync engine.

The host-only `tools/experiments/E2eeConsumerSmoke.java` runs against the independent 0.1.0-dev JVM binaries and its test fixtures. Reuse an upstream CLI distribution and provide a fresh temporary fixture location.

```sh
java --class-path "$HOME/git/arqs-e2ee/kotlin/e2ee-cli/build/install/e2ee-cli/lib/*" \
  tools/experiments/E2eeConsumerSmoke.java "$(mktemp -d)"
```

The smoke covers interrupted inbox rollback, retry after reopening durable storage, and duplicate suppression after a second reopen. It has no Android dependencies and its test store/protector are fixture-only. Android artifacts, key storage, a durable shared transaction, and secure transport integration remain gated. This host experiment does not qualify the independent library for production.
