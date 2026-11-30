# Stage B engineering checkpoint

Pumping 1.5.7-dev (code 26) is an integration checkpoint for the Stage B data foundation. Room 9 adds replica state, transaction groups, receipts, imports, reviews and holds. Native backup v7 preserves business conflict alternatives and historical records. See [the approved contract](STAGE_B_REQUIREMENTS.md) for the scope and [the authoritative plan](../SYNCHRONIZATION_PLAN.md) for the stage gates.

The logical engine journals repository mutations, replays groups by causal dependency, and offers bounded batches and missing sequence discovery. Duplicate deliveries return the durable outcome. Shared import previews bind approval to the parsed content and dataset revision. Conflict review covers concurrent edits and deletions, possible duplicate records, time overlaps, duplicate bag labels and inventory discrepancies. Holds preserve reported intake and prevent disputed inventory from being withdrawn. Competing stock corrections require review, including independent corrections that credit the same shortage.

The development checkpoint retains the full operation history for deterministic replay and repair. Checkpoint compaction and long-history scale testing remain open. The engine has no approved production security profile or transport. Linked Replace requires dataset separation at the repository boundary. The UI blocks linked Replace and explains separation. A production enrollment or separation workflow is outside this checkpoint.

Verification evidence is kept under the ignored local build directories. The schema 8→9 upgrade on a disposable Android 16 emulator preserved all original columns and rows in 12 domain and compatibility tables. SQLite integrity and foreign keys passed. Persisted replica tests cover lost receipts, reordered and shuffled groups, missing transitive and entirely absent writer dependencies, local saves while a remote operation waits, reopen and replay, stale approval, stale backups, inventory holds and correction, and concurrent conflict resolution.

Stage C production cryptography and pairing remain subject to design review under the [reusable E2EE addendum](STAGE_C_REUSABLE_E2EE_ADDENDUM.md).

## Results for 1.5.7-dev

| Check | Result |
|---|---|
| Debug unit regression suite | 530 passed, with zero failures or skips. The version configuration and Android-only synchronization wait were finalized after this run. |
| Debug lint | Passed on the final application logic before the version configuration change. |
| Python tooling | 25 passed. |
| Focused Android instrumentation | 9 passed on disposable Android 16. Covers conflict review, SAF backups, editor units and installed package identity. The first 1.5.7 run timed out finding a bag menu item. The rerun waits for the exact item and checks the same quantities and balances. |
| In-place Android upgrade | Passed from published development artifact 1.5.6-dev to the 1.5.7-dev candidate, using a synthetic schema 8 database. All 12 tables checked, including existing preferences stored in the legacy overlay. |

The focused suite does not cover every Android workflow. The shared review and held inventory paths passed the cases listed above. Physical testing, larger histories, checkpoint compaction and recovery beyond the retained journal remain unverified. This is a Stage B engineering checkpoint for review. Stage C has its own authorization and reviewed-security gate.

## Accepted Stage B baseline `1.6.0-dev`

The follow-up keeps Room 9 and native backup v7. Business data remains in its original tables. Checkpoints retain the settled projection, causal cut, deletion markers, decisions, import summaries and active coupled inventory links. Compaction drops superseded journal payloads and resolved backup alternatives. Exact acknowledged digests and atomic installation prevent replacing a meanwhile-changed history. Durable operation receipts and the retained cut prevent duplicate inventory effects or replay resurrection. A compatible tail already received before the checkpoint is retained and replayed. Incompatible unsent work prevents replacement and stays available for reconciliation.

Linked imports preserve current data on ordinary backup merge even after the older version is compacted. An explicitly requested restoration stages a shared review and leaves the deletion in effect pending confirmation. Restoration resolves dependent records together with their original IDs and removes only the corresponding deletion markers. The UI exposes both retaining and restoring the deleted records. Existing independent native and legacy import paths remain available.

Replay uses indexed dependency prerequisites and compressed gap intervals. Semantic review limits time-based comparisons to eligible pairs and groups bag numbers separately. Large SQLite payloads use bounded cursor rows, including when a single retained checkpoint exceeds the standard cursor window. The populated 2,500-operation workload is a regression fixture, with data-size and history-distribution limits beyond the tested workload still to be measured against a real transport.

The engine accepts trusted logical inputs. Active peer authorization, quorum collection, bounded network segmentation and asynchronous delivery are coordinator and carrier responsibilities. A replica with work outside the cut and an incompatible causal context still requires reconciliation before checkpoint recovery. The app preserves those writes. Secure pairing and cross-route delivery remain Stage C work under the [Revision 2 consumer contract](STAGE_C_E2EE_INTEGRATION.md).

### Final regression run

| Check | Result |
|---|---|
| Debug unit/integration tests | 548 passed, including 60 synchronization cases across Robolectric API 26 and 35. |
| Release unit/integration tests | 548 passed, including the same 60 synchronization cases. |
| Android UI and instrumentation | 180 passed on Android 16/API 36.1, including legacy SAF, linked restoration confirmation, and a multi-megabyte Unicode journal read. |
| Tooling | 25 Python tests passed. |
| Debug and release lint | Both passed with zero errors. Debug reported 21 warnings and release reported 12. |

The final suites had zero skipped tests. The work-in-progress legacy SAF test initially inherited a linked synthetic store from another test. The final suite gives the independent workflow its own explicit setup and retains its original assertions. The local versioned BUILD_INFO report records the staged APK's identity, exact source commit, checksum and installation evidence.

The owner accepted 1.6.0-dev, version code 27, at source commit `d1ca4c4596a191a11f00301111f46459bcbade23`. The immutable APK SHA-256 is `19c06aeef748f4d46e7a95854a2042e3b7307ededbbc96f926759f43976c9c33`. No additional physical-device testing is required for Stage B. Authenticated checkpoint coordination remains an integration gate.
