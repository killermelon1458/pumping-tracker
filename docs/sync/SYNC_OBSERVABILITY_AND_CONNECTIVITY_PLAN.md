# Pumping Tracker — Synchronization Observability and Connectivity Addendum

**Status:** Owner-directed feature plan for the 1.6 development series; implementation order flexible.
**Date:** 2026-11-30
**Suggested repository location:** `docs/sync/SYNC_OBSERVABILITY_AND_CONNECTIVITY_PLAN.md`

The [Production V1 plan](PRODUCTION_SYNC_V1.md) defers Google Nearby from V1. This addendum remains authoritative for diagnostics, engineering analytics and the consent and privacy gates when Google Nearby is later included.

This addendum extends `docs/SYNCHRONIZATION_PLAN.md` and the subsequent approved owner decisions and E2EE integration contract. It does not reopen accepted Stage B, alter the independent E2EE protocol, or authorize publication. Reconcile it against the latest local authoritative documents before implementation; the available historical plan is not necessarily the latest repository revision.

## 1. Objectives and boundaries

Deliver a synchronization feature that is useful during ordinary household use: either caregiver logs a feed, pumping session or other shared change on their own phone, without manually maintaining one phone as the authority. The local database remains immediately usable offline; synchronization proceeds automatically where possible and reconciles safely when connectivity returns.

The first signed synchronization-capable engineering beta intended for sustained household testing should include meaningful local connection analytics and usable application diagnostics. Plan optional Google Nearby Connections for the same initial synchronization release cycle, subject to its privacy and reliability gates. Do not delay a safe native/ARQS engineering integration build merely because Google Nearby has not yet qualified. No fixed development version, number of APKs, or rigid ordering is mandated by this addendum.

Three distinct capabilities are required:

- Permanent application diagnostics, including an opt-in debug mode and manual log export.
- Temporary, local-only connection analytics for evaluating real-world engineering/beta behavior, independent of debug mode.
- Reliable, optional transports and automatic synchronization, including investigation of infrastructure-free background wake-up mechanisms.

Keep accepted synchronization semantics, physical initial application pairing, independent authenticated E2EE, transport-specific opt-ins, and native infrastructure-free operation unchanged. ARQS remains optional. No plaintext tracking data may be exchanged through diagnostic or experimental transport paths.

## 2. Application diagnostics (permanent support feature)

Create a Diagnostics section in Profile, designed to move into Settings during the later navigation rebuild. It should expose Debug mode (default off), Save diagnostic logs, and Clear diagnostic logs. Keep connection analytics visibly separate.

Capture meaningful structured lifecycle and error events from the actual application, not just raw Logcat. Cover database and migrations, import/export, synchronization and conflicts, checkpoint recovery, E2EE/authentication outcomes, transport/coordinator events, background workers, reminders, and unexpected application errors as practical. Add bounded, privacy-safe critical error logging even when verbose debugging is disabled so prior failures can be investigated. Debug mode enables richer logging but must not alter domain decisions, security behavior or transport selection.

Use centralized redaction and allowlisted fields at the point of recording. Do not persist arbitrary exception messages, HTTP bodies, raw stack traces containing personal information, credentials, key material, pairing artifacts, packet contents (including ciphertext dumps), record identifiers, names, notes, volumes, child data, IP addresses, SSIDs or other unnecessary identifying information. Use stable error codes and sanitized technical context; stack frames may be included only if reviewed and sanitized. Never rely solely on redacting the final export. Avoid logging from the cryptographic library in ways that undermine its security contract.

Use bounded, app-private storage; choose and document sensible rotation and byte limits. Logging must tolerate disk pressure, cancellation and process restart without breaking ordinary application operation. Prefer asynchronous bounded writes and drop accounting rather than unbounded queues. Do not lose critical exceptions simply because the diagnostic export UI has not been opened. If storage is unavailable, application functions take priority. No log collection/export should cause a network request.

Save logs through the Android Storage Access Framework or an equivalent user-controlled file export; optionally provide a share action. Export a readable text or JSONL report with format version, build/version, OS/API, capture period, enabled diagnostic level and omitted/dropped-event counts. Include only the device information needed for diagnosis. Explain that event times and usage patterns may be sensitive even without record content. Export must be explicit and user initiated. Never automatically send logs to the maintainer, ARQS, Google or another service. Exclude diagnostics from native/iOS backups and synchronization.

Acceptance: default-off verbose mode; functional local save/export/clear; tested redaction with seeded synthetic secrets and health data; bounded storage and crash/restart behavior; no impact on normal data entry; usable in signed beta and eventual distribution builds. Do not expose the debug-only Transport Lab in production builds.

## 3. Connection analytics (engineering instrumentation)

### 3.1 Collection policy

The purpose is to compare real behavior under the coordinator, including failures that are invisible to a user because another transport succeeds. The owner is not expected to monitor networking manually while caring for a child.

Connection analytics is a separate setting, default **on** in development and signed household engineering/beta builds explicitly designated for measurement, including release-mode builds installed under the production application identity. Do not use `BuildConfig.DEBUG` as the sole feature gate. Disclose local collection clearly in these builds. It can be disabled at any time without changing normal sync behavior. Provide View connection statistics (concise summary if justified), Save connection analytics, and Reset connection analytics. Analytics should not require debug mode to be on.

Use explicit build configuration to distinguish engineering betas from ordinary public distribution. For broad public distribution (including Google Play or F-Droid), experimental analytics must be disabled or excluded; the recommended default is to compile the temporary instrumentation out when no longer needed. A prior engineering default-on state must not silently carry collection into a public build. Do not introduce a hosted analytics endpoint, third-party analytics SDK, background upload, advertising identifier or device fingerprint. This requirement is unrelated to Google's own Nearby SDK telemetry.

Analytics preferences and collected data are device-local, never synchronized, never included in ordinary backup files. Disable halts new collection, including scheduled aggregation from new events; existing retained reports may be explicitly exported or cleared. Reset removes collected information and rotates any diagnostic-only identifier. Define and test behavior on upgrades, downgrades where supported, restores, and process restarts.

### 3.2 Measurements that answer concrete questions

| Area | Measurements / questions answered |
|---|---|
| Availability | Enabled/disabled, supported, permission/radio/network unavailable, reachable candidates; distinguish unknown state from observed unavailable state. |
| Discovery | Attempts, results, latency, timeout, failure category, candidate count; no peer addresses or names. |
| Connection | Attempts, success, failure, cancellation, timeout, establishment latency, reuse vs new connection, role and route family where known. |
| Coordinator | Eligible methods, selected method, skip/fallback reason, already-connected preference, policy exclusion, retry/backoff, no usable route. |
| Transfer | Attempted and transferred opaque bytes/envelopes, duration, interruption, retry, duplicate suppression; separate retransmitted from newly delivered work. |
| Durable delivery | Relay queued, transport accepted, authenticated durable peer acceptance, applied/reconciled outcome, outstanding dependencies/conflicts; never call relay acceptance a completed sync. |
| Failover | Source/destination transport, trigger, recovery result and elapsed time; distinguish successful fallback from the initial route failure. |
| End-to-end sync | Trigger category (save, foreground, manual, scheduled, discovery), pending queue age, first attempt latency, completion latency, unapplied/pending counts. Do not expose record types or individual user actions beyond coarse trigger categories. |
| ARQS | Poll counts, empty polls, poll latency, queued sends, acknowledged packets, rate limit/expiry errors; approximate client request load, not a claim of server capacity. |
| Background | Scheduled vs executed work, delay, foreground/background state, execution duration, cancellation, observed power/permission constraints where available. |
| Resource proxies | Time spent discovering, active connection/worker durations and attempt rates; these are not direct battery-power measurements. |

Use the actual transport selected by the coordinator, not the enabled setting, for attribution. For IP transport distinguish IPv4/IPv6 and VPN/routed vs ordinary network only when known from reliable OS information or explicit configuration. Do not infer Tailscale from address ranges alone. Unknown is valid.

Distinguish no attempt, skipped, canceled, unavailable, failed, timed out, and succeeded. Connection success rate must define its denominator and report the underlying counts. An unused transport may be perfectly reliable; report selection opportunity and skip reasons rather than treating zero uses as failure. Record attempt-level results and logical exchange-level results separately. For a multi-route synchronization exchange, attribute individual transmission attempts to their transports and count completed logical work once. Do not inflate successful synchronization totals through retransmission or failover.

### 3.3 Data format, retention and usefulness

Use a small versioned typed event schema, documented metric definitions and stable categorical reason codes. Suggested fields: diagnostic session/attempt/exchange IDs, transport enum, event type, monotonic duration, coarse time bucket or relative timestamp, outcome/reason, optional bounded counts, application build, and foreground/background state. Correlation IDs must be independently generated for diagnostics, not derived from real record IDs, cryptographic keys or ARQS credentials. Cross-phone diagnostic correlation can use an explicitly scoped non-secret test identifier if needed; avoid persistent cross-device tracking IDs and do not change the normative secure wire protocol for analytics.

Maintain complementary bounded detailed history and compact aggregates. Suggested starting retention: 30 days of recent detailed events, 90 days of daily aggregates, subject to a conservative byte cap, workload measurement and privacy review. These are adjustable engineering defaults, not owner-mandated durations. Preserve long-term counts and latency histograms (sample counts, median and tail percentiles where statistically meaningful); do not average percentiles or fabricate a distribution from insufficient samples. Record truncation, sampling and dropped-event counts. Prefer retaining failure/failover detail and aggregating high-volume success/empty-poll events when space is constrained.

Export a human-readable summary plus machine-readable JSON/JSONL or CSV with schema version, coverage interval, sample counts, metric definitions, collection gaps, and build/API context. A single zip or compact structured report is acceptable if easy to save and inspect. Include transport share of actual completed work, attempt success rates, common failure reasons, latency distributions, failover matrix, background scheduling delays and ARQS request/empty-poll totals. Include denominators and distinguish missing data from zero. Provide enough detail to combine reports from the two test phones without requiring manual Logcat review. A small offline analysis script is optional if useful; no dashboard server is needed.

Do not include exact tracking timestamps, payloads, names, volumes, record identities, location, network identifiers, credentials or secrets. Coarse event times and usage patterns remain potentially sensitive; disclose this before sharing. Ensure all exports stay user initiated and local unless the user chooses a destination/share target.

Acceptance: actual coordinator/transport instrumentation (not artificial UI counters); deterministic tests for attempts, skip reasons, fallback, queued vs applied, duplicate delivery, process restart and bounded retention; test disabled mode and signed engineering beta configuration; export/clear and public-build suppression verified. Produce example synthetic reports proving that a failing Wi-Fi Direct route masked by successful ARQS fallback is identifiable. Collect baseline foreground/background measurements on physical devices before tuning priority based on analytics.

## 4. Google Nearby Connections (optional alternative)

### 4.1 Product decision and consent

Plan Google Nearby as a post-V1 option, conditional on the privacy gate below. It is an additional transport, not a replacement for Wi-Fi Direct, IP networking (LAN/Tailscale) or ARQS. Native local/offline synchronization must work without Google Play Services, an internet connection or maintainer infrastructure. The owner provisionally approves testing Google's SDK on their own devices and understands its documented telemetry.

Use one normal APK per version for the initial GitHub engineering/beta phase. Do not create a separate normal Google-free APK now solely for this feature. Isolate the adapter and its dependencies sufficiently that an SDK-free distribution configuration can be built later without a fork or duplicate business logic. Keep the existing complete Pumping Dev app and separate debug-only Transport Lab launcher. A Lab test uses the real reusable adapter and synthetic probes only.

From the first candidate app build that contains the Google adapter, it must be default off on clean installs and on upgrades from builds without the feature. Provide a separately labeled toggle under synchronization settings. Enabling requires a second explicit confirmation, before SDK initialization, permission prompts specific to Google Nearby, advertising, discovery, binding or connection work. Cancel/dismiss leaves it off. No backup, paired device, analytics preference, automatic fallback, or Lab action may enable production Nearby. Consent is local and persisted. Material telemetry-policy changes should trigger review and, where needed, renewed consent.

Suggested consent text (verify against the pinned SDK and current documentation):

> Google Nearby Connections uses Google Play Services to connect nearby devices. Google documents collection of connection and discovery performance, device model, country, software build and app package information when the SDK is used. Your Pumping Tracker records remain end-to-end encrypted. You can disable this connection method at any time. Google also provides a device-level Usage & diagnostics setting. Enabling is optional.

Before the privacy gate has passed, experimental builds must not imply that disabled-state telemetry isolation has already been proven. Explain that verification is ongoing and testing is provisional. The Lab is exempt from the normal production default-off and second-confirmation flow for deliberate synthetic tests; visibly label its use of Google services and do not automatically start it in the ordinary app. Lab activity can itself generate SDK telemetry and is not evidence of the production toggle's disabled behavior.

### 4.2 Disabled-state privacy gate

The owner wants Google Nearby in normal builds only if the disabled state can credibly guarantee that Pumping Tracker does not cause Nearby analytics collection. A simple boolean check at the coordinator is not sufficient. The application must make no SDK calls while disabled, including availability probes that bind or initialize the SDK; use inert adapter registration, lazy initialization after consent, strict cancellation and generation fencing against late callbacks. Disable stops advertising/discovery, closes connections, cancels workers/retries, excludes it from all automatic selection, and prevents future SDK work. Inspect any automatic initialization through manifests, providers, receivers, services and transitive dependencies, including startup, reboot, upgrades and background execution.

Verify using source/dependency review, merged manifest inspection, automated call-count and lifecycle tests, physical device instrumentation and controlled network observation. Test clean install never enabled; upgrade with off state; enable/use/disable; app restart and reboot; denial/revocation of consent or permissions; automatic fallback; device without Play Services; system diagnostics on/off. Compare with a baseline without the SDK or with no app activity in a controlled test setup where practical. Capture the SDK/Play Services versions, OS, methodology, observable evidence and limitations; encrypted/shared Play Services traffic cannot always be attributed. Do not use the owner's device-wide diagnostics opt-out as the only evidence; a test with diagnostics enabled is necessary to assess the feature's own disabled gate.

Distinguish **no newly initiated Nearby SDK work or telemetry attributable to Pumping Tracker while off** from an impossible promise about all Google Play Services traffic. Previously generated or queued diagnostics may upload after disabling; an app cannot necessarily purge Google-owned queues. Document this separately. No observed traffic in finite tests is not proof of universal absence, particularly across future SDK or Play Services updates. Review and repeat relevant qualification when dependencies change.

If the required isolation cannot be supported by credible evidence, keep the adapter experimental or excluded from qualified normal releases and bring the evidence and options to the owner. Do not silently weaken the privacy requirement. The owner can then decide whether a narrower guarantee is acceptable or whether an SDK-free artifact is necessary. Production qualification and experimental household testing are different gates.

### 4.3 Transport correctness and comparative testing

Use the same opaque protected envelope format, application-level pairing and durable authenticated receipt rules as other methods. Google endpoint IDs and SDK connection security are not application identity. Review SDK authentication/connection consent requirements, bounded resource use, cancellation, byte/file/stream payload limits and any needed fragmentation with the independent envelope limits. No temporary cryptography or plaintext tracking data. Add independent availability and policy tests, including no Google Play Services. Support no-router/no-internet testing where supported by the SDK. Compare setup latency, success rate, disconnect recovery, interoperability across Android models and OS versions, and resource usage with Wi-Fi Direct and IP. Household Samsung testing is important but not a representative Android sample. Seek broader device coverage when feasible; record untested combinations rather than claim universal reliability.

### 4.4 Future distribution

Google Play and GitHub distribution do not inherently require a second user-facing APK for this runtime option, subject to applicable privacy/disclosure and distribution policies. F-Droid's main repository restricts proprietary dependencies including Google Play Services even if disabled at runtime; a Google-free flavor or removal of the SDK would be needed for that target under current policy. No F-Droid release or extra distribution artifact is authorized now. Recheck policy before distribution. Keep the source dependency boundary clean now so future packaging does not require changing records, pairing identities, secure protocol or sync behavior.

## 5. Automatic synchronization and background feasibility

Prioritize making the ordinary user experience automatic: trigger bounded synchronization after committed local saves/edits/deletes/imports, immediately on application launch/resume, on eligible network/discovery changes, and through supported background retry scheduling. Show local history immediately, update reactively as remote changes are committed, and never block saving records on network access. Provide truthful pending/last-successful status and manual Sync now without demanding routine user action. ARQS store-and-forward supports non-overlapping app usage; sender enqueue is not remote application, and receiver polling is not instantaneous push. Coalesce redundant work and measure latency, empty polls and retry loads.

Use platform-supported scheduling (e.g., WorkManager) subject to Doze, permissions and OEM restrictions. Avoid aggressive continuous polling, exact-alarm abuse or an indefinite dataSync foreground service. WorkManager periodic execution is not an immediate wake guarantee; Android background limits and force-stop behavior must be documented and measured. Evaluate an optional foreground connectivity mode only if justified by evidence and user-visible costs, with separate approval where appropriate.

Investigate infrastructure-free wake-up as a feasibility task, not a promise or mandatory first-beta blocker. Native BLE filtered scanning with PendingIntent and suitable privacy-preserving advertisements, and companion-device APIs if applicable to phone-to-phone association, are candidates. A wake hint is not a trust signal; authenticate the pinned peer using the existing E2EE implementation before any business exchange. Avoid stable broadcast identifiers, clinical data, record-level information or unbounded wake-up amplification; rate limit and debounce untrusted triggers. Test screen off, Doze, process death, reboot, battery restrictions, permission changes, force-stop, radio/network changes and both sender/receiver roles. Do not add Google push or a new hosted service solely to satisfy a speculative background latency target without owner review.

Measure how fast a newly opened app receives pending changes, time to durable reconciliation, synchronization without both UIs open, and actual local-vs-ARQS share. Document what cannot reliably be achieved on Android. Prefer successful automatic sync with low maintenance over theoretical real-time guarantees. Do not redesign ARQS for hypothetical scale yet; use measured request rates, active households, queue behavior and infrastructure cost to decide whether scaling or another transport is necessary.

## 6. Integration and acceptance boundaries (not a rigid sequence)

| Feature | Required dependency / acceptance boundary |
|---|---|
| Diagnostic foundation | Can proceed independently; available before integrated household testing, permanent feature. |
| Connection analytics | Instrument actual transport/coordinator and secure sync outcomes as those exist; useful exports and signed-beta behavior before sustained household trial. |
| Native transport qualification | Retest current Lab and qualify cross-device LAN, router-free Wi-Fi Direct, IPv6/VPN and recovery; synthetic tests do not constitute secure synchronization acceptance. |
| E2EE integration | Independent pinned library and Android adapter; no replacement implementation; actual encrypted tracking tests only after required security gates. |
| Google Nearby | Independent adapter experimentation can overlap other work; consent from first inclusion; disabled-state privacy evidence before qualified normal release. Deferred from V1. |
| Background behavior | Integrate supported baseline triggers as secure synchronization becomes usable; advanced wake-up investigation may follow. |
| Signed household beta | Secure synchronization across intended supported transports; truthful status, local diagnostics and analytics; no silent data loss or consent bypass. |
| Broad public distribution | Separate owner approval, production security/physical verification, remove or disable engineering analytics, privacy disclosure and distribution-specific dependency review. |

These features can be combined into appropriate existing stages (C/D/E/F) or handled as separate scoped tasks. Do not make an APK just to mark a planning milestone. Maintain authoritative documents, task-specific persistent work state, exact source/artifact correspondence, local commits, preserved baselines, and explicit review/publication gates. Do not modify the independent E2EE or ARQS repositories from Pumping Tracker without authorization. Reminder and navigation redesign remain deferred except for placing the new settings in current Profile/Synchronization UI.

## 7. Reference material and unresolved decisions

Official documentation consulted 2026-11-30 (recheck against pinned versions):

- Google Nearby Connections overview / data collection: https://developers.google.com/nearby/connections/overview#data_collection
- Android BLE background communication: https://developer.android.com/develop/connectivity/bluetooth/ble/background
- Android work scheduling: https://developer.android.com/develop/background-work/background-tasks/persistent/getting-started/define-work
- Android foreground service restrictions: https://developer.android.com/about/versions/15/behavior-changes-15
- F-Droid inclusion policy: https://f-droid.org/docs/Inclusion_Policy/

Outstanding engineering choices include exact diagnostic storage limits, event schema and metrics, background scheduling policy, viable wake-up mechanism, pinned Google SDK version and disabled-state evidence, broader device coverage, and eventual distribution packaging. Suggested retention defaults and metric implementation details are proposals, not decisions to override existing constraints. The owner has not authorized automatic telemetry uploads, mandatory Google services, additional public releases, or infrastructure scaling. This addendum is a plan, not evidence that these capabilities are already implemented or verified.
