# Stage C consumer contract

The owner authorized the independent ARQS E2EE Convention V1 Draft Revision 3 development checkpoint `3130f1716e4eb760e2e707aea59177ece42897ad` (`checkpoint/rev3-dev-preview`) for synthetic integration. Read the checkpoint's `docs/PROTOCOL_V1.md`, `IMPLEMENTATION_PLAN.md`, `VALIDATION.md`, `FINDINGS.md`, and `ARQS_INTEGRATION.md`. The Revision 2 archive remains historical. The Pumping logical sync protocol remains a separate application payload.

Revision 3 keeps the wire format, derivations, identifiers and profile. It adds pre-deferral validation and relationship-ID tombstone checks, explicitly enforces the inner payload limit, and makes ARQS acknowledgements uniform at completed custody. Follow the library outcome and never treat unverified inner content as application data. The six awaiting-approval findings (SPEC-18, SPEC-06b, PY-F06b, PY-F08, K-07, KR-R8) remain open upstream. Upstream reports 40 cross-language scenarios and independent strict key validation; these are upstream results. This preview is neither an audited nor a frozen production profile.

## Independent library and Android requirements

Consume the independently developed Kotlin/JVM library and Android security adapter directly. Pin exact versions and artifact checksums or verified immutable source provenance. The app owns only its pairing UI, repository and transaction adapters, application outbox and receipts, coordination, and transports. The dependency must support Android API 26 through current devices with Pumping's API 36 target and API 37 compile configuration. Verify the actual packaged providers, behavior on API 26, interruption and Keystore invalidation on current Android, dependency licenses and lack of a Google services dependency. Give the library developer an explicit transaction adapter contract before selecting the artifact. Integration and conformance testing remain Stage C gates.

Use durable application-specific keys and the two-artifact offline invitation and response. Users authenticate both artifacts physically and explicitly approve. ARQS codes only authorize routing for already paired peers. The Android adapter protects provider keysets using Android Keystore wrapping as specified upstream. Missing or inconsistent existing identity state requires explicit recovery or re-pairing. The initial `hpke-ed25519.v1` profile protects authenticated envelope contents independently of route, but offers no forward secrecy against later recipient key compromise. Captured envelopes can be decrypted after that compromise.

## Transaction and retention boundaries

- Authentication produces an immutable verified handle. In one transaction, recheck that the relationship remains active, resolve the relationship and message ID replay key with the signed digest, insert the acceptance record and persist the complete application inbox entry or atomic business changes. Report durable success only after commit. Identical replay returns the committed result, and different content under the same ID is rejected. Temporary failures roll back both writes. Room-backed inbox and replay adapters can use the same database transaction. If storage is split, integration requires a reviewed equivalent crash-consistent protocol.
- If acceptance stages an inbox entry, apply its business group separately using the engine's durable group receipt and operation ID. A transport ACK, encrypted-message acceptance and business application are distinct. A different encrypted-message ID can still carry a previously accepted business operation. Keep application retries and cross-transport deduplication independent of carrier IDs. Recover safely from interruption before commit, after commit and before acknowledgement, and between inbox staging and business application.
- Keep replay records for the lifetime of the active relationship. Only permanent revocation with a durable terminal tombstone permits replay-record removal under the current profile. Journal checkpoints and backup restores cannot compact or roll back replay records. Exclude private keys, protected keysets, trust, invitations, clock and replay state, security inbox metadata and transport credentials from native backups and Android automatic cloud and device-transfer rules. A new installation pairs again.
- For ARQS, use the normative carrier header values, canonical standard Base64 for the binary envelope, empty data/meta, and authenticated HTTPS. Respect the actual relay packet budget including encoding overhead. Every completed E2EE custody disposition uses only `received`, including durably accepted/duplicate, permanently rejected, and durably quarantined deferral. Keep unresolved transient deliveries queued and stop on terminal identity loss. An authenticated application receipt carries business success separately from relay custody. ARQS upstream remains read-only to Pumping and production integration still requires the separately hardened, reviewed client artifact.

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

The smoke covers interrupted inbox rollback, retry after reopening durable storage, and duplicate suppression after a second reopen. It has no Android dependencies and its test store/protector are fixture-only. The host smoke is historical. Android and secure transport qualification are tracked separately below. This host experiment does not qualify the independent library for production.

## Frozen local artifact and experimental application boundary

The opt-in debug dependency is `-PpumpingSecurePreviewRepository=/path/to/repository`. Build the upstream Android publication from an archive of the exact commit above. The toolchain for this local preview used the installed compile SDK 37 through an init-script `androidComponents.finalizeDsl` override because the upstream build defaults to base API 36 and the host has API 36.1 and 37. This changes no checked-in upstream source. The matching SDK 37 and build-tools 36.1.0 are required to recreate the pinned local artifacts. The build checks AAR, JAR, POM and Gradle module SHA-256 before resolving the two `0.1.0-dev` coordinates. The debug-only dependency avoids packaging the preview into release code. The app uses upstream Android Tink and adapter consumer rules. Minified execution is a later validation gate.

To recreate an opt-in fixture build from the same host toolchain:

```sh
root="$PWD"
upstream=/home/obtuse/git/arqs-e2ee
revision=3130f1716e4eb760e2e707aea59177ece42897ad
source="$root/dev-builds/sync-stage-cd-work/e2ee-$revision"
mkdir -p "$source"
git -C "$upstream" archive "$revision" | tar -x -C "$source"
ANDROID_HOME="$root/.android-sdk" "$source/kotlin/gradlew" -p "$source/kotlin/android" \
  --offline -I "$root/tools/experiments/e2ee_preview_sdk37.init.gradle" \
  publishAllPublicationsToArqsLocalRepository
repo="$source/kotlin/android/build/local-maven"
./gradlew --offline "-PpumpingSecurePreviewRepository=$repo" :app:packageDebug :app:packageDebugAndroidTest
```

Use individual serial-targeted development installs for the two Android test APKs. Run `python3 tools/experiments/secure_preview_lan.py <sender> <receiver>` over existing Wi-Fi for IPv4, with `--ipv6` for IPv6 or `--direct` for native P2P. The harness checks for ADB tunnels and USB tethering and validates a Wi-Fi route for LAN. USB carries the test commands and public test pairing artifacts. The actual application operation and encrypted application receipt go through Android TCP. The USB-controlled fixture is not validation of a user-facing physical QR flow. The preview instrumentation never opens existing household records.

The experimental Room file lives under the no-backup directory, uses real Room schema, triggers, Repository and SyncEngine, and is isolated from the normal Pumping file. It can seed synthetic rows only. No backup, import, or production repository supplies payloads. Keystore wraps the durable identity using a distinct preview namespace. The preview requires SQLite FULL synchronization and checks security-state backup exclusions at open. Room owns the blocking transaction shared by the adapter replay record and the bounded inbox insert. Application replay/receipt and protected replay storage have separate lifetimes. The coordinator stores exact ciphertext before exchange and clears it only when an authenticated business receipt commits. Recoverable application apply follows security acceptance and uses the existing idempotent engine. The fixed synthetic dataset is a preview fixture; physical QR pairing and secure application dataset admission are required before real dataset linking.

The preview's missing gates include user-facing physical QR flow, external route enrollment, checkpoint authorization/replay checks, fault injection across process death, power-loss durability and end-to-end backup/restore testing, and the normative Revision 3 ARQS custody integration. No public E2EE or real tracking data transfer is authorized.

### Isolated integration checkpoint

- The encrypted outbox/Room acceptance case passed on API 32, 34 and 36. The receiver commits replay and an application inbox, then the test interrupts before applying. Reopen retains both identities, recover the inbox, and resend the byte-identical ciphertext over TCP. Receiver reports duplicate and the application history still contains exactly one synthetic session. SQLite FULL and the adapter backup-rule check ran at each open. This exercises close/reopen and a lost reply. It leaves actual power interruption, forced process-kill injection and backup/restore qualification open.
- The separate two-device fixture established test relationships through the two library artifacts, using USB as the test control plane. Encrypted operation and business receipt succeeded over physical IPv4 from API 32 to 34 and IPv6 from API 34 to 32. Both devices reopened and verified a single synthetic record in separate instrumentation invocations. No ADB forwarding, reverse tunnel or USB tethering provided the data path. Pairing UX and household data remain unavailable.
- The preview package and instrumentation APK built; 558 debug unit and 25 Python tooling tests passed. Debug/release lint passed with zero errors and 16/14 warnings. This is an internal test checkpoint. The historical 1.6.3-dev APK is preserved. A versioned owner-testing build still requires the physical two-QR UI and a complete synthetic sync workflow.

### 1.6.4-dev synthetic operator preview

When built with the pinned preview property, a separate **Pumping Synthetic Sync** launcher provides the isolated workflow. JourneyApps ZXing Android Embedded 4.3.0 handles camera scanning and QR bitmap generation locally. It is a debug-preview-only dependency. The two QR codes carry the original library invitation and response texts. The operator checks the other handset's full fingerprint before approving each artifact. Modern Android requests camera access when the scanner opens. The preview supports one active peer for sending.

To exercise it manually on the two dedicated phones:

1. Launch **Pumping Synthetic Sync** on both devices. On the inviter, select **Show invitation QR**. On the responder, select **Scan pairing QR**, scan the inviter's screen, and enter the fingerprint displayed on the inviter.
2. Scan the response QR with the inviter and enter the responder's displayed fingerprint. Both approvals must happen with the devices physically present. Choose Cancel if the fingerprint differs.
3. On the receiving device, select **Listen for a paired device** and keep it in the foreground. On the sender, create generated pumping or feeding/Stash data and enter the receiver's WLAN address. Select **Send synthetic history** and check receipt status and receiver counts.
4. Stop the listener or leave the screen to close its transport. Unacknowledged encrypted sends retain their exact outbox bytes for explicit retry. The app recovers accepted inbox entries on the next preview launch.

The app never reads regular Pumping data from this entry. Camera focus and real-screen scan usability are owner acceptance items. The automated bitmap decode tests exercise the same actual payload text and both approval transitions. The current preview limits transfer to authenticated foreground LAN. Secure asynchronous ARQS custody, automatic triggers, and radio recovery are separate remaining gates.

### Internal custody and scheduling checkpoint after 1.6.4-dev

The security preview and pinned hardened ARQS client can now compile together. `SecureRelay` accepts a dedicated synthetic route provisioned after QR trust. A poll checks the expected route and carrier mapping, then independently authenticates the relationship. A failed or ambiguous submission keeps the carrier packet ID and exact bytes in the isolated database. A known queued submission can free its carrier attempt while the underlying operation remains pending. Only a matching authenticated business receipt clears that operation. Unaccepted transient operations stay queued. An accepted operation's server custody is released with uniform `received` after application and successful submission of the encrypted receipt. A receipt never generates another receipt. The receiver can reapply through the existing idempotent journal after interruption. No relay credential UI, route negotiation, production activation or external relay was configured. Eligible pre-pair deferral is not admitted in this preview. A dedicated route is required because unknown traffic is deliberately left alone.

The synthetic screen offers explicit opt-in automatic LAN sending to the entered destination. Local generated writes and preview launch/resume schedule an event job. The periodic job uses the OS minimum interval, and jobs require an unmetered network. Each attempt is limited to three pending operations and 20 seconds. Interrupted work remains pending. The receiver remains foreground-only, and OS scheduling, doze or a closed receiver can delay delivery. Job choices and ciphertext persist on-device under the existing app backup exclusions. Relay cycles and background LAN outcomes produce typed local metrics.

Qualification still requires a complete client-to-relay-to-client run, confirmed custody and retransmission against HTTPS, queue pagination/deferral and invalid application payload handling, relay route enrollment, scheduled-job delivery on physical devices, and deeper offline conflict plus actual cross-radio coverage. The internal checkpoint does not replace the verified 1.6.4-dev owner artifact.

### 1.6.5-dev pairing correction

Owner acceptance of 1.6.4-dev pairing failed at the manual fingerprint gate. Its earlier automated QR decoding and physical IPv4/IPv6 transport results remain valid. The app previously compared trimmed input against the exact fingerprint string and silently disabled approval on any mismatch. The device input from that attempt was not retained, so the specific mismatch is unknown. Interior separators or whitespace, missing characters, or typing mistakes would all disable the button before library approval could run.

Revision 3 §§6.1–6.2 requires externally authenticated direct transfer and explicit approval of each peer identity. It recommends access to the full fingerprint. The library's `PairingApproval.of` takes the full identity ID, which the application already has in the inspected artifact. It does not require the operator to transcribe it. The corrected workflow asks the operator to approve only after scanning directly from the intended physical device. It supplies the entire validated identity to the same library approval APIs. The return QR still requires independent provenance and explicit approval. A signed response binding the invitation is insufficient on its own. Both full fingerprints remain available for independent checks. No QR is accepted automatically or through a file, clipboard, transport or message import path.

On the initiating phone, show the invitation. On the other phone, scan directly and approve. The responding phone then shows the response and explains which phone scans it next. On the initiating phone, scan that response directly and approve. Re-scanning the original invitation can recover the responder's exact prior response after interruption, subject to the library's trust and expiry checks. Dismissing an approval leaves the underlying pairing state intact.

Synthetic Sync and Transport Lab use the shared Pumping colors on a themed surface. Future debug interfaces should use the same theme-aware foregrounds, control and surface colors. QR artwork remains black on white to retain scanning contrast.

### Unified pairing container, development revision 1.6.6

Owner rejected 1.6.5-dev's complete pairing workflow. Both camera scans worked. That observation did not establish cryptographic completion, and the required manual IP step prevented a meaningful data test. The prior automated results remain valid.

The compact UTF-8 JSON card uses `p` (integer 1), `e` (unchanged upstream artifact text), `n` (opaque preview service label), `a` (up to four numeric, non-link-local Wi-Fi addresses) and `t` (TCP port). Empty name/address list and port zero express disabled LAN. The signed artifact supplies the pairing session, identity and compatibility context. The library enforces invitation expiry. Raw old codes must be regenerated. The preview omits human device names, MACs, credentials, relay links and unsupported radio capabilities. Link-local IPv6 can be rediscovered as a scoped system-provided address. The outer card is untrusted and intentionally unsigned. Its hints never authenticate a peer or substitute for a library-verified identity.

Each foreground preview prepares the LAN listener and opaque NSD service while LAN is enabled. Local approval records the peer's routing hints against the library relationship. The sender first tries an explicitly entered fallback host if present, then QR candidates, then bounded NSD refresh by service label. Every candidate must answer a fresh encrypted challenge as the approved peer before any tracking payload is sent. Both foreground peers retry, automatically send pending generated changes, and show whether the peer is unavailable, discovery is underway, or local changes are acknowledged. Receipt of local changes does not attest to the peer's entire history. Pairing remains durable when LAN is unavailable. Reopening restores the relationship and route hints. The old manual host-only option and separately opted-in background sender are available under Connection options. Disabling LAN cancels its automatic job and removes LAN hints from newly issued cards.

QR still requires direct physical scan and explicit approval on each device. Copy/paste uses the same card. Externally shared cards require the complete fingerprint independently obtained over an already authenticated channel, such as in person or an authenticated call. Exchanging a card externally does not establish trust, and a fingerprint sent with that card is insufficient. No independent protocol changes or temporary trust mechanisms are introduced. A same-peer re-pair expressly authorizes replacement of the prior relationship; retrying the exact artifact remains idempotent.

ARQS credentials, automatic relay enrollment, Wi-Fi Direct and optional Nearby are absent from version 1 cards because those transports have not qualified for this preview path. The transport adapters remain independent. Authorize routes independently and add versioned capability fields only once the integration and consent gates pass.
