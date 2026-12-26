#!/usr/bin/env bash
# Before a release is published: the APKs built for it are there, and are of this version. Run by semantic-release
# (.releaserc.json) with the version. APKS is what the job that built them said of them: "signed", or "none" without a key.
set -euo pipefail

version=${1:?usage: release-check.sh <version>}
cd "$(dirname "$0")/.."

if [ "${APKS:-}" = none ]; then
    echo "No signing key: releasing without an APK."
    exit 0
fi
for apk in arm64-v8a x86_64 universal; do
    if [ ! -s "dist/unoMaps-$version-$apk.apk" ]; then
        # Another release came between the two: this one's number has changed since. Running the workflow again helps.
        echo "dist/unoMaps-$version-$apk.apk is missing. There is: $(ls dist 2>/dev/null | tr '\n' ' ')" >&2
        exit 1
    fi
done
