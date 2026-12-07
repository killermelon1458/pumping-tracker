# Pumping Tracker — Pairing UX Design Goals

**Date:** December 2, 2026
**Status:** Product design direction for follow-on work. [Production Sync V1](PRODUCTION_SYNC_V1.md) retains the approved two-QR workflow and defers automatic role transitions.
**Audience:** Primary application development coordinator and independent transport development agent

## 1. Purpose

Pairing two devices should feel like a single coordinated interaction, not two independent applications requiring the caregiver to manage networking, cryptographic identities, or the order of technical operations.

The intended audience is ordinary caregivers, including tired parents who may have little technical experience. A caregiver should be able to pair two phones by following short, contextual instructions and scanning two QR codes. The application should handle as much of the surrounding coordination as possible.

The guiding principle is **offline-first pairing with automatic assistance whenever connectivity is available**. Automatic assistance improves the experience but must never become a prerequisite for completing the underlying identity exchange or a substitute for its security requirements.

## 2. Existing baseline

The unified two-QR pairing workflow received initial owner acceptance in Pumping 1.6.6-dev. The owner successfully paired two phones and established automatic LAN synchronization without entering IP addresses or port numbers.

Preserve that usability baseline. This design goal improves the transitions between pairing steps rather than replacing the existing E2EE pairing protocol or introducing an additional mandatory pairing method.

The independent E2EE library remains responsible for cryptographic identity establishment and authentication. Pumping Tracker is responsible for presenting the workflow, preparing authorized transports, coordinating the interface, and initiating synchronization after pairing is complete.

## 3. Ideal automatic QR workflow

For illustration, Device A is the phone that begins by displaying an invitation; Device B is the phone that scans it. Either caregiver's phone can take either role.

| Step | Device A — inviting phone | Device B — scanning phone |
| --- | --- | --- |
| 1. Start | User selects **Show pairing QR**. Display the invitation and prepare a temporary pairing session. | User selects **Scan pairing QR**. |
| 2. First scan | Continue displaying the invitation. Accept narrowly scoped pairing-control communication while the invitation is active. | Scan the invitation, validate it, and complete the existing approval step. |
| 3. Prepare response | Wait for a response-ready notification or manual continuation. | Prepare and display the response QR. Send a bounded response-ready notification through an available authorized transport. |
| 4. Automatic transition | Show that the invitation has been scanned and switch to the response scanner when safe and permitted. | Display the response QR with an explicit instruction to scan it using Device A. |
| 5. Second scan | Scan the response and complete the existing identity verification and approval requirements. | Display an appropriate waiting or completion state according to the actual pairing protocol. |
| 6. Connect and sync | Automatically establish an authenticated connection and begin initial synchronization when permitted. | Participate in the authenticated exchange and show actual synchronization progress. |

The desired result is that users choose the initial show/scan actions, scan the two QR codes, and make the required approval decisions. They should not have to manually coordinate the intervening camera and display transitions when automatic assistance works.

The response must be ready to scan before the notification is sent. A short explanatory transition should make it apparent why Device A has switched from displaying a code to opening its scanner.

## 4. Fully offline baseline and fallback

The same two-QR identity exchange must remain available when no network communication exists, including when Wi-Fi, Bluetooth and mobile data are unavailable. Offline completion establishes the relationship locally according to the existing protocol; it does not imply that the devices have exchanged tracking records or that each device has independently confirmed the other's final state.

Device A must offer a visible manual action, such as **Scan response**, while displaying its invitation. Device B must be able to display its response without successfully delivering a control notification.

Automatic communication should not cause a long blocking wait before presenting the manual alternative. If an automatic transition fails, the user can continue the same pairing session manually without starting over solely because the assistance failed.

Preserve the existing copy-and-paste pairing alternative. QR codes and textual exchange should continue using the same validated application pairing representation where appropriate. Externally exchanged pairing artifacts must retain their independent identity-verification requirements; they are not automatically equivalent to a direct physical scan.

## 5. Automatic assistance and trust boundaries

The invitation QR may carry the existing cryptographic pairing artifact and useful connection information, allowing the scanning phone to contact the inviting phone through a suitable transport before mutual pairing is complete.

The purpose of this temporary communication is narrowly limited: for example, Device B may indicate that its response QR is ready and request that Device A prepare to scan it.

A short-lived pairing-session capability or equivalent mechanism is a candidate for authorizing this limited interaction. Its possession demonstrates access to an active invitation, not permanent identity authentication. A public encryption key alone does not authenticate the sender. The exact control-message format, session authorization and use of existing cryptographic primitives are engineering decisions subject to security review.

The automatic assistance must observe the following boundaries:

- Only an active, explicitly initiated pairing session may accept relevant temporary messages.
- Temporary messages may coordinate permitted pairing UI transitions, but must not approve a peer, establish permanent trust, authorize tracking-data access, change security settings, or begin database synchronization.
- The normal QR identity exchange and existing E2EE approval requirements remain authoritative.
- Temporary authorization expires and is invalidated on cancellation or completion as appropriate. Old or duplicated notifications must not disrupt a later session.
- Attempts, message sizes, session lifetime and resource use must be bounded. Repeated or unsolicited messages must not create an indefinite connection or camera-activation loop.
- Pairing secrets and temporary authorization material must not appear in ordinary diagnostic logs or analytics.

This document does not authorize application-specific cryptography, changes to the independent E2EE protocol, or a general-purpose pre-authentication command system.

## 6. Transport independence

Automatic pairing assistance should reuse suitable enabled communication methods and existing pairing routing hints wherever practical. Candidates include LAN, native Bluetooth, Wi-Fi Direct, Wi-Fi Aware, ARQS, and Google Nearby if independently implemented, qualified and authorized.

Not every transport needs to support communication before mutual pairing. For example, an ARQS route may not be available until a later step. If no compatible route exists, the manual offline workflow remains sufficient for identity exchange.

Do not silently enable disabled transports, bypass Google Nearby consent, require an internet connection, or require a hosted relay solely to coordinate QR scanning. Delivery through multiple transports must not result in repeated UI transitions.

Temporary pairing communication is separate from authenticated synchronization, even if both reuse some of the same discovery or transport infrastructure.

## 7. Interface behavior and clarity

The interface should explain what the caregiver should do next in ordinary language. It should not expose networking details as part of the normal pairing experience.

Illustrative status and instruction text:

- **Show this code to your other phone.**
- **Invitation scanned. Preparing to scan the response.**
- **Scan this code with your other phone.**
- **Confirm pairing.**
- **Paired. Connecting to your other phone…**
- **Synchronizing…**
- **Up to date** — only when the applicable reconciliation requirements have been satisfied.
- **Paired. Waiting for a connection.**

These are examples, not fixed copy or a required visual layout. Status must reflect the actual local protocol and synchronization state. A response-ready notification is not proof of completed pairing, and successful identity pairing is not proof of completed synchronization.

Automatic camera activation is appropriate only while the user is visibly engaged in the relevant pairing workflow and camera access is permitted. Never unexpectedly launch the camera while the application is backgrounded, the phone is locked, or the user has navigated elsewhere. If permission or lifecycle restrictions prevent automatic scanning, explain the next manual action.

Support cancellation, retry, and recovery from an interrupted interaction without leaving misleading completion messages. Preserve readable light and dark themes, reliable QR contrast and accessible manual controls.

## 8. UX acceptance goals

The following outcomes should guide implementation and owner acceptance:

| Scenario | Expected experience |
| --- | --- |
| Both phones have an available compatible transport | Two QR scans and required approvals; the interface automatically coordinates the display-to-scanner transition. |
| No transport is available | The same identity exchange completes using clearly visible manual controls. |
| Notification is delayed, duplicated or arrives after manual advancement | The interface remains in the appropriate state and does not reopen the scanner unexpectedly. |
| Pairing is cancelled or expires | Old notifications have no effect; a new pairing session can be started clearly. |
| Camera permission is unavailable | Clear recovery guidance and the existing textual alternative remain available. |
| Application is backgrounded during pairing | No unexpected camera activation; returning to the workflow presents a truthful state and appropriate continuation or restart. |
| Identity exchange completes but connectivity fails | Explain that the device is paired but awaiting a connection; do not require unnecessary re-pairing. |
| Authenticated connectivity becomes available | Initial synchronization begins automatically, subject to the existing authorization and data-safety requirements. |
| Unverified device sends pairing-control messages | No tracking data, permanent trust or security-setting changes are authorized. |

Physical owner acceptance should evaluate whether the workflow is understandable without prior networking or cryptographic knowledge, not merely whether the individual technical components pass tests.

## 9. Engineering handoff and scope

This document supplements `docs/SYNCHRONIZATION_PLAN.md` and `docs/sync/SYNCHRONIZATION_GOALS_AND_RATIONALE.md`. It is a UX design goal, not a fixed wire protocol, a new security specification, or a claim that the automatic transition is already implemented.

The primary development agent owns the application-level pairing state machine, user interface, temporary control-message handling and coordinator integration. The independent transport agent should be consulted through the established shared coordination resources if a transport needs to expose a new pre-pairing capability. Avoid independently redesigning shared transport contracts.

Review the actual E2EE library and existing pairing implementation before selecting an implementation mechanism. Prefer reuse of existing capabilities and the smallest necessary extension. Exact session timeouts, message encoding, transport selection, and UI presentation remain open engineering decisions.

Implement this enhancement when appropriate within the existing synchronization development cycle. It should not unnecessarily interrupt current coordinator reliability work or block the already approved manual two-QR workflow. Existing security, synthetic-data isolation, physical-device reservation, build provenance and publication requirements remain in effect.

## Summary

Pairing should be a coordinated, understandable interaction between two phones. Use the QR exchange to establish identity and share useful connection information. Use temporary communication to automate the next step when possible, while retaining a complete offline path and all existing identity-verification requirements. Once pairing is complete, the application—not the caregiver—should handle connecting and synchronizing.
