# Independent Stage C/D transport checkpoint

The Stage B engine stays separate from this transport work. Socket, discovery and carrier code has no repository, backup, credential persistence or tracking-record entry point. Android discovery, optional relay code and network permissions are on development source sets. The instrumentation runner exercises four fixed synthetic bytes with no application identity or pairing.

## Local transport

The TCP adapter exchanges a bounded request and reply. Each frame starts with the big-endian 32-bit transport marker `0x50544B01`, followed by a 32-bit byte length and exactly that many opaque bytes. It rejects empty or oversized frames before allocation. The maximum is 1 MiB plus 1,024 bytes, matching the default Revision 2 envelope budget. One request and reply per connection keeps cancellation and timeouts independent of message framing. Sockets use ordinary system routing, with IPv4, IPv6 or hostname inputs. On a multi-address NSD result the caller can try the returned addresses. An IP address, hostname, advertised service name or Wi-Fi Direct MAC establishes no identity or authorization.

IP uses DNS-SD service discovery and route hints or a manual port and hostname/address. Direct mode uses native Wi-Fi P2P peer discovery and group negotiation, then binds the same TCP listener to the group-owner interface. The sender uses the owner address returned by Android. Android callbacks and radio work are scoped to a foreground experiment. The fixture holds no long-running service and schedules no background work. Wi-Fi Direct requires Wi-Fi and the relevant runtime permission. Android 12 and earlier may require Location enabled for discovery. Android 17 target-network permission changes remain an integration gate for a future target SDK increase. See the Android [Wi-Fi P2P and permissions guide](https://developer.android.com/develop/connectivity/wifi/wifi-direct) and [NSD reference](https://developer.android.com/reference/android/net/nsd/NsdManager).

An exchange has an overall deadline that covers queueing, connection and both read and write. Socket closure unblocks cancellation and listener shutdown. Counts of listeners, sockets, workers and the work queue are bounded. DNS work is isolated to bounded workers, since Android or JVM name resolution can outlive a cancelled call. The route selector tries enabled, available IP and Wi-Fi Direct routes in that order, with a finite retry count and delay. The caller can cancel an active exchange when disabling a route. A failed attempt sends the same opaque bytes on the next eligible route. A reply is transport data only. Durable outbox scheduling and the criteria for authenticated acknowledgements remain integration work.

## Optional ARQS transport

Configure `-PpumpingArqsRepository=/path/to/local/maven/repository` to include the independently built hardened Kotlin artifact `us.voidpoint.arqs:arqs-kotlin:0.1.1` from upstream commit `4128f68`. The build checks immutable JAR, POM and module hashes and limits the repository to that coordinate. The default build has no ARQS dependency. The client requires authenticated HTTPS, bounds both wire and decoded HTTP responses, uses the Revision 2 carrier headers and canonical padded Base64 with a conservative 180 KiB envelope budget. There is explicit send, poll and ACK. Server queue acceptance does not satisfy a request/reply exchange or represent a durable application receipt. Relay retries and acknowledgement policy belong to the authenticated coordinator. The ARQS checkout is read-only.

## Two-device synthetic verification

Use two disposable development devices with ADB enabled and no personal development data. Build only the internal debug and instrumentation packages. The normal versioned Stage B artifact remains immutable.

```sh
./gradlew :app:packageDebug :app:packageDebugAndroidTest
adb -s DEVICE install -r app/build/outputs/apk/debug/app-debug.apk
adb -s DEVICE install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
```

Repeat installation on both devices. Invoke the fixture in separate terminals using the corresponding serial and arguments.

```sh
adb -s DEVICE shell am instrument -w \
  -e class app.pumping.TransportPlatformTest \
  -e transport-mode MODE \
  dev.killermelon1458.pumping.debug.test/app.pumping.SyntheticTestRunner
```

- Start `ip-server` on one device and `nsd-client` on the other on the same LAN. Repeat with `ip-client` and `-e transport-host HOST`. Try an IPv4 address, IPv6 address, routed address and a Tailscale IP or MagicDNS name as available. Both modes use port 38491 or the same explicitly supplied `-e transport-port PORT`.
- For router-free testing, disconnect both devices from infrastructure while leaving their Wi-Fi radios on. Grant the test app Nearby Wi-Fi Devices on API 33+ or precise location on API 26–32 (and enable Location if required by the platform). Start `direct-server` on one phone, then `direct-client` with `-e transport-peer-name 'VISIBLE DEVICE NAME'` on the other. Accept Android's connection prompt if shown. Record results on both phones and confirm group and listener cleanup after cancellation.
- Repeat relevant interruption, screen lock, radio loss, permission denial and fallback cases. Report platform limits and distinguish them from application errors. Repeat cross-route interruption with authenticated envelopes once the independent library is integrated.

These experiments must never send tracking records. Real-device LAN/IPv6/Tailscale and router-free Wi-Fi Direct remain separate from loopback evidence. The production trust, replay, storage and transport acceptance gates are in [the Revision 2 consumer contract](STAGE_C_E2EE_INTEGRATION.md).

## Verified evidence

| Configuration | Result |
|---|---|
| Default build | 553 debug and 553 release unit tests passed. Debug/release lint passed with 22/12 warnings and no errors. The release merged manifest excludes the experimental network permissions. |
| Opt-in hardened ARQS | Five socket and failover cases plus two ARQS cases passed. The local HTTPS fixture verified the carrier request, polling and explicit acknowledgement. Debug lint passed with 22 warnings and no errors. |
| Android API 36.1 | Socket loopback and NSD registration passed in both build configurations. An independent host fixture also passed a routed IPv4 exchange from the emulator via its host gateway. |
| Tooling | 25 tests passed. |

The socket suite exercises IPv4 and IPv6 loopback, malformed/truncated frames, timeout and cancellation, and loss of a reply followed by retransmission of unchanged bytes on a second socket route. The second route in that test models selection, not an Android radio transition. No peer-to-peer discovery or connection over physical Wi-Fi Direct, real LAN/IPv6, Tailscale, locked Android or Doze has been verified. The static two-device fixture above isolates those remaining experiments from actual pumping data.

## Transport Lab APK

Use the **Pumping Transport Lab** launcher icon installed alongside **Pumping Dev** by the debug APK. Both use the existing debug application ID. Use test devices or an Android profile dedicated to synthetic data. The launcher has no tracking-data access. It does not send anything until you start a test. The release build excludes the diagnostic activity and its permissions.

1. **LAN and NSD.** Connect both phones to the same Wi-Fi. On A tap **Host IP and advertise with NSD**. On B tap **Discover, resolve and test NSD**. Expect B to report discovery, resolution and a verified reply. For manual tests enter A's IPv4 address, reachable IPv6 address or DNS hostname on B and tap **Test manual address** after each entry. Use the addresses shown on A or known network settings.
2. **Tailscale.** Leave A hosting IP. With both phones connected to the same tailnet, enter A's Tailscale IP or MagicDNS name on B and tap **Test manual address**. The tailnet ACL must permit the connection. NSD is unnecessary here.
3. **Router-free Direct and permissions.** Stop all tests on both phones. Disconnect infrastructure Wi-Fi while leaving Wi-Fi radios on. On B, deny the first Wi-Fi Direct permission prompt and try **Find nearby devices**. Expect a permission error where the radio is supported. Grant permission from the same button or Android app settings. On A tap **Host Wi-Fi Direct**. On B tap **Find nearby devices**, select A, and accept Android's connection prompt if shown. Expect a verified synthetic reply. Use **Retry Direct TCP** to reconnect a socket within the existing group. On older Android versions enable Location if required.
4. **Interruption and failover.** If the phones can keep both routes available, start IP hosting on A and confirm both manual IP and Direct work on B. Leave A's IP address in B's text field. On A tap **Drop next host reply**. On B tap **Test IP → Direct failover**. Expect IP disconnect followed by a verified Direct reply. If concurrent routes are unavailable, run the dropped-reply test over one route and tap its test button again to verify reconnection.
5. **Lifecycle.** While A hosts, send A to the background or lock it. Verify B's probe fails. Return to the launcher activity. A's report should record its stop and foreground transition. Restart the host manually and verify B reconnects. The Lab intentionally stops at Android's foreground lifecycle boundary.
6. **Report.** On each phone tap **Copy diagnostic report** and share both reports with the model and network scenario. Reports contain observed test outcomes and Android/API version, without hostnames, IP addresses, MAC addresses, or tracking data.

A physical pass still needs both phones. The automated checks isolate the launcher flow and do not represent radio or VPN qualification.

The 1.6.1-dev candidate passed 553 debug unit tests and six focused Android 16 cases. Android verification includes the Transport Lab's synthetic exchange, dropped reply, reconnection, foreground cleanup and report copying, plus transport registration and app identity checks. Both lint variants passed without errors. See the versioned build report for the corresponding APK and source commit.

## Samsung follow-up for 1.6.2-dev

The 1.6.1-dev APK contains the full Pumping Dev app and two launcher entries. **Pumping Dev** opens the normal tracking activity. **Pumping Transport Lab** opens the debug-only diagnostics activity. They share the existing debug package and the reusable TCP and Android transport implementations. The release manifest excludes the Lab.

The Ultra and FE API 37 logs show local Direct hosting before each BUSY join attempt, with no intervening stop. The old existing-group preflight returned BUSY and the UI allowed a group owner to attempt the client workflow. Android group formation was required before the host bound its TCP socket. The old report lacked client membership or remote traffic evidence. The FE also logged its own listener receiving probes during its outgoing NSD tests, so those results alone could not prove cross-device traffic or IP family.

Install the corrective APK on both devices. On both use **Stop all** and wait for the final **All tests stopped** event. On A tap **Host Wi-Fi Direct** only. The report should show Android group formation, local ownership, and the selected listener family. On B tap **Find nearby devices**, select A, and accept any system prompt. Switch roles only after stopping both sides. A joined client can use **Retry Direct TCP** without negotiating another group. Setup and cleanup name the Android callbacks in the report. An unrelated existing group is kept. Background cleanup remains best effort. [Android Wi-Fi Direct API reference](https://developer.android.com/reference/android/net/wifi/p2p/WifiP2pManager)

For LAN, host IP on A and run **Discover and test NSD IPv4** and **Discover and test NSD IPv6** separately on B. A successful reply must match the different Lab ID advertised by A. The report includes the family of the connected socket. IPv6 requires a reachable address offered by NSD. Manual self probes are labeled explicitly. Share both reports if a check fails.

## 1.6.3-dev physical report and follow-up

The owner's API 32 tablet and API 37 Ultra report summary confirms cross-device NSD discovery, IPv4 in both directions, Ultra-to-tablet IPv6, Wi-Fi Direct group creation and removal, and permission denial/recovery. The Ultra returned generic Android error 0 during client connection. That code does not identify the cause. The tablet report was truncated. Dedicated USB-controlled devices available for verification are the Galaxy Tab S6 LTE (API 32), Galaxy S21 (API 34), and Android 16 emulator. Use explicit serials, synthetic data and USB for commands and public fixture data only. USB charging limits power-management conclusions.

The Direct client now checks whether the selected address still appears in the current framework peer cache after discovery stops. The Lab shows ordinal, status and advertised owner role to distinguish similarly named choices. Exported messages omit raw addresses and peer display names. The cache can still be stale, and the advertised group-owner bit is presentation evidence only. Recheck the radio on both physical roles before declaring compatibility.

The dedicated API 32/34 fixture verified an authenticated synthetic operation plus business receipt over WLAN IPv4 (tablet → S21) and WLAN IPv6 (S21 → tablet). The fixture checked WLAN route and USB configuration. Both peers reopened their data. Foreground Wi-Fi Direct testing in both roles narrowed the failure:

- API 32 tablet as host: framework returned error 0 from `createGroup` before client selection. The same result occurred with Transport Lab foregrounded.
- API 34 S21 as host: group formed with S21 as owner, and the listener selected a local IPv4 P2P bind address. API 32 tablet as client then returned error 0 from `discoverPeers`, before cache validation or connect. Stopping discovery succeeded.
- The tablet framework trace showed a supplicant SSID-postfix failure while setting the configured device name. This is a lead. The observed code does not prove that it caused either failed action. No device name, address or P2P credentials were added to project logs or documentation.

Native Direct data transfer, an infrastructure-free run, real-radio failover, Tailscale and the enrolled operator QR flow remain open. Next radio experiment should isolate the API 32 tablet's naming/configuration and P2P service behavior, then repeat group/discovery/connect with a known working host. Avoid bypassing the ordinary Android acceptance path. No generic framework error is treated as a confirmed root cause.

### Owner acceptance of 1.6.6-dev

The owner paired an S24 Ultra with an S24 FE using the unified QR flow and synchronized generated Pumping, Feeding and Stash records without network setup. This establishes the normal onboarding usability baseline. The Ultra initiated. Reported visible latency was about one second or less Ultra → FE and about five seconds FE → Ultra across repeated, interleaved writes. Test devices in the harness are the dedicated API 32 and API 34 Samsungs. Measurements on those devices are independent of the owner's S24 experience.

### 1.6.7-dev latency instrumentation and development access

The previous foreground coordinator re-probed the serialized candidate list on every mutation. The socket deadline is 5 seconds, so one unavailable candidate before a working route can add a delay similar to the report. This is a code-backed hypothesis. The owner's specific failing phase was not captured. The coordinator now keeps the last authenticated route within the current foreground transport and relationship. It reuses that route for new data, clears it on failure, on explicit retry or on pairing change, and resumes bounded candidate discovery. Receipt verification still authenticates the peer and durable retry keeps the same operation ciphertext.

Analytics records monotonic durations for the local repository transaction, outbox preparation, foreground scheduling after a mutation, authenticated candidate resolution, envelope exchange round trip, inbound open/verification, domain apply, UI state refresh and authenticated receipt acceptance. Socket metrics also record transport and address-family outcomes. Exchange timing includes the peer's work and is not one-way transit time. UI timing measures updating displayed state after reading committed data and does not prove screen presentation or visibility to a user. The two-phone fixture records sender-local commit-to-receipt and send-to-receipt intervals, with USB as the control plane. It does not measure camera pairing or the receiver's displayed update latency.

Debug Profile includes Development tools shortcuts to activities present in that APK. The distinct launcher entries remain. This provides a stable in-app route even when a manufacturer's launcher groups or hides secondary entries. The exact reason for the owner's launcher behavior is unconfirmed. The shortcut opens existing persisted preview storage without reinstalling.

Advanced Connection options show LAN/IP and disabled modes, pending work, receipts for the current screen, route interruptions and last successful exchange. Other routes are marked unavailable until connected to the actual coordinator. No artificial fallback options were added. Wi-Fi Direct, relay enrollment, Nearby, broader conflict scenarios and battery-powered background tests remain independent qualification work.

## Owner acceptance of 1.6.10-dev — failed

The owner tested the S24 Ultra and Galaxy Tab S6 under ordinary conditions and rejected the overall synchronization workflow. The owner reported approximately one visible incoming record per manual retry from a pre-existing backlog of about 12–13 records, remote freshness remaining unverified, difficult QR focus and orientation, approval disappearing on rotation, and automatic LAN connection succeeding on a third phone’s hotspot but failing on the participating Ultra’s hotspot. The owner also reported confusing launcher entries and technical ARQS setup. These observations do not independently identify the underlying failure or invalidate the recorded automated passes for their fixture conditions. The existing APK and test evidence are preserved. A corrective APK requires accumulated-record convergence after one initial trigger.
