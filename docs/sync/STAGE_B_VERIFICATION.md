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
