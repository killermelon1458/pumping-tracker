# Production synchronization privacy and release checklist

**Status:** Draft privacy-policy text and technical release requirements under [Production Sync V1](PRODUCTION_SYNC_V1.md). Confirm the deployed behavior before publishing this text or representing it as the policy of a shipped build. Current household-data synchronization remains prohibited.

## Setup and app privacy policy

Suggested setup explanation:

> Keep tracking records in sync on your two devices. Only your paired devices can read encrypted updates. When a device is offline, remote sync can hold encrypted updates until it reconnects. Choose local-only sync if you prefer updates to stay off the remote service.

Show the explanation and transport choices in the main Sync setup flow before activating the selected methods. The user's affirmative setup confirmation authorizes the selected processing, including automatic registration for built-in remote sync. Do not introduce a separate ARQS dialog. Explain where users can change connection methods, pause, unpair, or read the full privacy policy. The separate Google Nearby consent and disabled-state checks remain applicable if that feature is added later.

Draft policy language for the qualified release:

- Tracking stays on your device unless you choose to share, export or turn on synchronization. If you turn on synchronization, the devices you approve share your tracking records, related profiles and inventory history. Device preferences, active timers, reminders and credentials are not shared between devices.
- Remote sync sends encrypted updates through a relay so your paired device can retrieve them later. A relay can see network and delivery information such as the connecting IP address, routing identifiers, traffic timing and size. It is not designed to read the tracking contents. The relay temporarily queues encrypted updates for delivery. Local-only sync does not contact the relay. If you configure a different relay, that operator controls its handling of delivery metadata and stored ciphertext.
- Approved devices can read records they receive. Unpairing stops future authorization on this device and does not erase copies already received elsewhere. Keep your devices secure and approve only a device you intend to share with. Older encrypted updates retained elsewhere could be exposed if a recipient's long-term private key is later compromised.
- Troubleshooting logs and engineering measurements stay on the device unless you deliberately export them. The app does not automatically upload them. Ordinary public builds exclude engineering analytics.

## Technical data flow and retention

- Protect application tracking, progress and receipts with the independent end-to-end encryption library. The relay receives ciphertext over authenticated HTTPS under the ARQS carrier mapping, plus the routing, packet and protocol metadata needed for delivery. It may observe source IP, request timing, registered routing endpoints, packet identifiers, approximate payload size and queue/acknowledgement activity. E2EE is not network anonymity or protection against a compromised endpoint. Do not include tracking contents, identifying record labels or private keys in clear carrier fields, node labels, diagnostics or analytics.
- The current carrier leaves TTL to the server. The server can use a configured default TTL and distinct link-code lifetime. Acknowledged or expired packets are subject to server retention and cleanup. Client acknowledgement, unpairing and expiry do not prove immediate erasure from all server stores. Before household use, verify the default hosted relay's effective message, link-code, registration and operational-log retention, cleanup and backup behavior with deployment evidence. Document actual periods, operator/contact, removal requests and custom-relay differences. Do not infer a deployed retention period from a retry interval, upstream example or test node. [Carrier send implementation](../../app/src/arqsTransport/java/app/pumping/sync/transport/ArqsCarrier.kt) · [ARQS consumer contract](STAGE_C_E2EE_INTEGRATION.md#operational-arqs-preview-and-static-v1-review-pin)
- Relay custody is separate from authenticated application acceptance. Retain pending local work until the authenticated application receipt. Keep key material, peer trust, replay and transport state outside ordinary backups and Android cloud/device transfer, and keep replay retention separate from business journal compaction. The current profile has no forward secrecy against later recipient key compromise. Report independent review scope and results accurately. [E2EE retention and acceptance contract](STAGE_C_E2EE_INTEGRATION.md#transaction-and-retention-boundaries)

## Google Play check before distribution

Verify the final artifact and deployed relay against the current policies when preparing a Play release.

1. Publish an app-specific, publicly accessible privacy policy and link it in the app and Play Console. Include the app/developer identification, contact, data purposes and parties, protections, retention and deletion practices. Use a non-editable webpage without login, geographic restriction or PDF. [Play User Data policy](https://support.google.com/googleplay/android-developer/answer/10144311) · [Play app review requirements](https://support.google.com/googleplay/android-developer/answer/9859455)
2. Complete Data Safety from the actual artifact and service inventory, including libraries, relay metadata and any other off-device flows. Classify optionality, purpose, collection/sharing, encryption and deletion as applicable. Evaluate the E2EE exception for ciphertext only where exclusively the sender and intended recipient can decrypt. Separately classify exposed metadata. Disk-backed queueing does not qualify as ephemeral processing merely because messages expire. [Play Data Safety requirements](https://support.google.com/googleplay/android-developer/answer/10787469)
3. Review prominent disclosure and affirmative consent for any access or transmission users would not reasonably expect, particularly background processing. Use the ordinary setup screen for the required disclosure and affirmative confirmation when it meets the applicable rules. Add further UI only where the final implementation and policy require it. If app account creation is introduced, or automatic relay registration qualifies as app account creation under the applicable rules, verify the account-deletion requirements. [Play User Data policy](https://support.google.com/googleplay/android-developer/answer/10144311)
4. Complete the Health apps declaration and verify the classification and any applicable health-content disclosures for pumping and feeding tracking. Check the real permissions, claims and flows in the candidate. [Play Health apps declaration](https://support.google.com/googleplay/android-developer/answer/14738291) · [Health Content and Services policy](https://support.google.com/googleplay/android-developer/answer/16679511)

No submission or publication is authorized by this checklist.

## Replacement and checkpoint handling in 1.6.15

A device requesting Replace must first save and verify a native JSON recovery backup at the location the user selects. That file contains readable tracking data. Treat it like any manual backup and secure or delete it when appropriate. Backup destinations are separate from synchronization and may include providers selected by the user.

The pair confirms the direction and approved state of both histories before the source sends its baseline. Checkpoint pieces travel as end-to-end encrypted messages over the same IP or ARQS route and are temporarily staged in the app’s protected database. They use the same relay retention and metadata rules as ordinary updates. If authorization expires or the histories change before replacement, the old tracking history remains usable. Checkpoint staging, pairing state and security credentials do not go into manual backups.
