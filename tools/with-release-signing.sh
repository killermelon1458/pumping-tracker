#!/usr/bin/env bash
# Run a release-signing command with the permanent Pumping Tracker key from the
# host's central keystore. Owner-interactive: android-signing-run prompts once
# (hidden) for the central keystore password, verifies alias "pumping" against
# the host signing inventory (certificate 017ec08d...ae77a4), and exports the
# four PUMPING_* variables read by app/build.gradle.kts for this command only.
#
#   tools/with-release-signing.sh ./gradlew --no-daemon --no-configuration-cache :app:assembleRelease
#   tools/with-release-signing.sh test-builds/<release>-qualification/OWNER_SIGN_<release>.sh
#
# Policy: ~/.local/state/android-signing/README.md. Nothing is stored.
set +x
set -euo pipefail
[[ $# -ge 1 ]] || { sed -n '2,10p' "$0" | sed 's/^# \{0,1\}//' >&2; exit 2; }
exec android-signing-run \
    --map PUMPING_KEYSTORE_FILE=keystore --map PUMPING_KEY_ALIAS=alias \
    --map PUMPING_KEYSTORE_PASSWORD=storepass --map PUMPING_KEY_PASSWORD=keypass \
    pumping -- "$@"
