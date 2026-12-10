# Building and verifying signed production releases

The permanent production application ID is `dev.killermelon1458.pumping`; namespace/Kotlin packages remain `app.pumping`. **1.5.5/code24** below is the historical stable example from owner-accepted **1.5.5-dev/code23**. Check the current version allocation before signing. Previous published **1.4.10-beta/code17** and older releases remain immutable. Debug and production use separate IDs/keys. The permanent production certificate must remain unchanged; no key generation or rotation is authorized.

Every production update must preserve records, preferences, Room migrations and supported backups, and use an increasing version code. Never clear/uninstall a real-data installation to make an update work. Local staging grants no authority to tag, push, publish a GitHub release or upload to Play. Each requires separate owner authorization. See [qualification](docs/releases/1.5.5-qualification.md) and [versioning](docs/VERSIONING.md).

## 1. Retain the existing permanent release key

Use the same permanent certificate that signed every published release (1.4.0-beta.1 through 1.6.15). **Do not generate or rotate a key.** The project never generates release keys; only the owner manages them.

Since 2026-12-10 the key lives in the host's central release keystore, imported unchanged from the original `pumping-release.jks`:

| | |
| --- | --- |
| Keystore | `/home/obtuse/.config/obtuse/signing/voidpoint-release.p12` (PKCS12) |
| Alias | `pumping` |
| Certificate SHA-256 | `017ec08d4f6be27763340de84449be449f3dcd3b1082d4c52498935fc3ae77a4` |

PKCS12 uses one owner-managed password for the store and the key. It is never stored on the host, in this repository, in build logs or in chat. Signing policy, the signing inventory and backup requirements: `~/.local/state/android-signing/README.md` and `INVENTORY.md`. Losing or changing the certificate prevents normal in-place updates.

## 2. Configure the build environment

`app/build.gradle.kts` reads four environment variables. No signing properties file is read from the project.

| Variable | Value |
| --- | --- |
| `PUMPING_KEYSTORE_FILE` | `/home/obtuse/.config/obtuse/signing/voidpoint-release.p12` |
| `PUMPING_KEY_ALIAS` | `pumping` |
| `PUMPING_KEYSTORE_PASSWORD` | Central keystore password |
| `PUMPING_KEY_PASSWORD` | The same password (PKCS12) |

Do not set them by hand. Run the signing command through `tools/with-release-signing.sh`. It calls the host's `android-signing-run`, which:
- prompts once, with hidden input, for the password;
- verifies that alias `pumping` carries the certificate above;
- exports the four variables for that one command only.

```bash
tools/with-release-signing.sh ./gradlew --no-daemon --no-configuration-cache :app:assembleRelease
# or wrap a release-specific owner helper, which uses preset PUMPING_* values:
tools/with-release-signing.sh test-builds/<release>-qualification/OWNER_SIGN_<release>.sh
```

Do not use shell tracing, Gradle debug logging or shared configuration caches while signing. The validation task refuses missing credentials, unreadable/in-repository keystores, unavailable private-key entries, expired certificates and known Android debug keys. It never falls back to debug signing. Ordinary debug compilation, lint and unit tests work without these variables.

## 3. Review source and run checks

Commit the reviewed application changes yourself before producing the final publication artifact, so the recorded build commit is the code actually being tagged. Do not commit signing credentials, private references or generated artifacts.

```bash
./gradlew :app:packageDebug :app:testDebugUnitTest :app:testReleaseUnitTest :app:lintDebug :app:lintRelease
python3 -m unittest discover -s tools/tests -v
```

On a dedicated, disposable emulator only:

```bash
./gradlew :app:connectedDebugAndroidTest
```

Connected debug test tooling may install/uninstall the Dev app ID. Never run it against an installation containing real records. Debug uses `dev.killermelon1458.pumping.debug` and standard debug signing; release uses the permanent production ID/key. They install side by side. Connected debug tests affect only the Dev package; still use a disposable emulator for automated tests.

## 4. Build the real release APK

```bash
./gradlew --no-daemon --no-configuration-cache :app:assembleRelease
```

The internal signed APK is at `app/build/outputs/apk/release/app-release.apk`. `assembleRelease` automatically runs `stageReleaseApk` to verify/stage `test-builds/Pumping-<variant versionName>.apk` with checksum and build metadata. The filename comes from AGP's configured variant output, not a duplicated version constant. Python 3 (`python3` on PATH) is required. Run automatic staging only for a new official version. A staged identifier stays bound to its original bytes and exact source even after archival. On collision use a new identifier. Rebuilding, re-signing or replacement requires explicit owner authorization for that particular circumstance. See [docs/VERSIONING.md](docs/VERSIONING.md). Release mode is explicitly non-debuggable; R8/code shrinking and resource shrinking remain disabled. Test fixtures, instrumentation providers/runners and the debug Compose host activity are not production dependencies.

If signing credentials are unavailable, this command must fail with the missing variable names. This is expected. Do not rename a debug or unsigned APK to the release asset name.

## 5. Verify, then stage the local asset

Use the independently recorded permanent certificate fingerprint, not a fingerprint copied from an untrusted APK:

```bash
python3 tools/prepare_beta_release.py \
  --apk app/build/outputs/apk/release/app-release.apk \
  --certificate-sha256 YOUR_PERMANENT_CERTIFICATE_SHA256
```

The script runs SDK Build Tools 36.1.0 `apksigner verify --verbose --print-certs` and `aapt2`, checks the ID/version/SDK levels, verifies non-debuggable/non-test-only status and manifest components, and rejects packaged fixtures/test code and known debug certificates. It never signs or publishes. The script requires Python 3 and SDK tools via `ANDROID_HOME`, `ANDROID_SDK_ROOT`, `local.properties`, or `--sdk`.

After automatic Gradle staging, independently verify the permanent fingerprint with the command above. Only after this verification succeeds does the helper retain/stage the same APK and write its release-verification files:

- `test-builds/Pumping-1.5.5.apk`
- `test-builds/Pumping-1.5.5.apk.sha256`
- `test-builds/Pumping-1.5.5-verification.json`
- `test-builds/Pumping-1.5.5-verification.md`

The helper derives the stable or beta identity from the configured variant. The 1.5.5 example uses code24 above development code23. Before staging any release, ensure the source is committed and the new identifier is unused across active, archived and public artifacts. Preserve the actual build receipt (signing fingerprint, APK SHA-256 and source commit). When verifying an existing official APK from a later documentation checkout, keep the original receipt and record the verification separately. Use the preserved signed bytes for qualification and publication. Record actual results under `test-builds/`. See the [immutable artifact policy](docs/VERSIONING.md#immutable-official-artifacts).

The signing variables exist only in the wrapped command's environment and vanish when it exits.

## 6. Install-test the signed release

On an empty disposable emulator first, verify clean installation, session editing/deletion, linked stash creation/usage/deletion, bag-number reuse, both unit settings, Start/End reference, reminders/actions, native JSON export/reimport, and synthetic iOS import/reimport. Restart the app and verify persisted records/settings. Check actual release file-picker and alarm behavior. Do not include private backups in any test artifact.

```bash
adb install test-builds/Pumping-1.5.5.apk
```

For subsequent public releases, test `adb install -r` over the previously distributed release using the same permanent certificate and a higher version code. Verify quantities, notes, relationships, reminder state and backups remain intact. Keep the first beta APK/certificate metadata for future upgrade tests. No migration from development installations is attempted; imports between variants require an explicit user-selected backup.

## 7. Stop at local release readiness

Unless the owner explicitly authorizes further release actions, stop at local release readiness. Retain the final source commit, APK/certificate SHA-256, complete test/upgrade evidence, known limits and readiness status under ignored `test-builds/`. Missing signature or mandatory upgrade checks mean **not ready**. Do not tag, push, upload or publish.

After separate owner approval, publication can use the final verified source commit, an annotated version tag, the verified signed APK/checksum and reviewed release notes. Do not rebuild from a dirty tree or claim old APK bytes were built from a newer application commit. Never modify previously published releases. The helper verifies/stages locally and never signs or publishes.

Android references: [release signing](https://developer.android.com/studio/publish/app-signing), [Gradle signing configuration](https://developer.android.com/build/gradle-tips), [build variants](https://developer.android.com/build/build-variants).


## Historical stable preparation — 1.5.5/code24

This historical section records the approved 1.5.5 qualification workflow. Use the current versioning policy for subsequent builds. The owner approved1.5.5-dev/code23 and authorized local preparation of stable **1.5.5/code24**, without changing the production ID/key. `pumpingReleaseChannel=stable` omits `-beta`; beta remains supported. No publication/tag/push is authorized. Source is frozen except release metadata/tooling/docs and narrowly justified qualification fixes.

Use the permanent key and `tools/with-release-signing.sh` described above. Never paste signing secrets into chat. If they are absent, complete unsigned compilation, host/Compose/tooling/lint checks and dev-channel synthetic upgrades, then mark signed artifacts and production upgrades **BLOCKED**. Do not bypass `validateReleaseCredentials`. No temporary key or debug-signed production APK is acceptable.

After the final reviewed source commit, the owner can run:

```bash
./gradlew --no-daemon --no-configuration-cache :app:assembleRelease
python3 tools/prepare_beta_release.py --apk app/build/outputs/apk/release/app-release.apk --certificate-sha256 017ec08d4f6be27763340de84449be449f3dcd3b1082d4c52498935fc3ae77a4
```

The historically named verification helper now supports stable and beta channels. Intended asset: `test-builds/Pumping-1.5.5.apk`, checksum, build receipt and verification JSON/Markdown. No AAB is required by the existing GitHub APK distribution workflow; no Play upload is configured. Do not add a distribution/signing workflow to produce one unnecessarily.

Before readiness: verify actual permanent-certificate equality with published1.4.10-beta, production ID/label, version1.5.5/code24, non-debuggable/non-test-only flags, SDK26/36/37, absence of test code/fixtures, actual signed `adb install -r` from published1.4.10-beta and a separate clean signed installation. Debug1.5.5-dev has a different ID/certificate and cannot directly upgrade to production; use explicit native JSON transfer, tested separately. Dev1.5.0→qualification tests exercise Room7→8, but are not substitutes for a signed production upgrade. Keep all record/backup/pref/restart/reboot evidence and source commit in versioned qualification reports. Do not overwrite older reports/assets.

Physical acceptance applies to the approved code23 development artifact only; do not claim owner-phone testing of the signed stable candidate. See [qualification checklist](docs/releases/1.5.5-qualification.md).


## CDPATH-safe owner-local helper scripts

The ignored1.5.5 owner helper originally captured both Bash's CDPATH-induced `cd` output and `pwd` output, producing a duplicated repository path. `env -u CDPATH bash test-builds/1.5.5-qualification/OWNER_SIGN_1.5.5.sh` allowed the owner build to complete. The helper now scopes CDPATH to empty during path resolution:

```bash
repo_root="$(CDPATH= cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.." && pwd -P)"
```

The `../..` is appropriate for a helper inside `test-builds/1.5.5-qualification/`; adjust depth for another script location. Prefer this pattern when generating future owner-local helpers; do not modify the owner's global CDPATH. A focused regression checked empty, repository-only and multi-entry CDPATH values, and `bash -n` passed. No credentials, signing identity, application source or build settings changed. The already signed1.5.5 APK was not rebuilt.

## Existing build warnings during1.5.5 signing

- `android.disallowKotlinSourceSets=false` is the existing opt-out required by this project's AGP9.1.1/KSP2.2.10 source-set integration. Gradle marks the option experimental; it does not enable an experimental application feature. Compilation, generated Room code, accepted full tests and signed production startup/migration are the relevant validation. Retain the frozen setting; re-evaluate compatibility when deliberately upgrading build tools.
- The local SDK contains both `platforms/android-37.0` and `platforms/android-37.0-2`, while both package manifests declare `platforms;android-37.0`. This causes the inconsistent-directory warning. Both report API37.0/revision2 and have identical `android.jar` SHA-256 `bf1b4387cc7ca94fc6ef684f040d9d16fbf16248e181819f020736ea2053f177`. The APK declares compile37/target36/min26. No evidence of a different compile platform or release blocker was found; defer SDK directory cleanup to a separate build-environment maintenance task. Do not rename/delete SDK installations during final qualification.

Neither warning calls for rebuilding these verified signed bytes or changing application behavior. Actual production qualification evidence belongs in the local release report; emulator results do not establish Samsung-specific behavior.

## 1.6.15 local synchronization candidate

Use the permanent certificate verified against the retained published 1.5.5 APK. Run the signing command through `tools/with-release-signing.sh`, and use both pinned local dependency repositories as specified in [the authoritative synchronization integration contract](docs/sync/STAGE_C_E2EE_INTEGRATION.md). Select `-PpumpingReleaseChannel=stable` and leave engineering analytics disabled. The production application ID is unchanged. See [1.6.15 qualification](docs/releases/1.6.15-qualification.md) for the exact signed-artifact and upgrade requirements. Signing and local staging are independent of security approval and confer no publication authorization.
