#!/usr/bin/env bash
# What a release carries: the signed APKs, in dist/, one for each processor and one for all. Run by the workflow
# (.github/workflows/ci.yml) with the version, before the tests are done; it is published only after them.
#
# Signed only when the four signing secrets are set. Without them the release has its notes and no APK: an unsigned one
# cannot be installed. NODE_URL, ISSUER_URL and VALHALLA_URL are the servers built into the app, https in a release.
set -euo pipefail

version=${1:?usage: release-build.sh <version>}
cd "$(dirname "$0")/.."
rm -rf dist

if [ -z "${RELEASE_KEYSTORE_BASE64:-}" ]; then
    echo "No signing key: releasing without an APK."
    exit 0
fi

# 1.2.3 is 10203: Android wants a number that only grows.
IFS=. read -r major minor patch <<< "${version%%-*}"
code=$((major * 10000 + minor * 100 + patch))

# On a developer's computer these are their own, and are removed below.
if [ -e app/keystore.properties ] || [ -e app/release.jks ]; then
    echo "app/keystore.properties or app/release.jks exists: not overwriting it." >&2
    exit 1
fi

umask 077
trap 'rm -f app/release.jks app/keystore.properties' EXIT
echo "$RELEASE_KEYSTORE_BASE64" | base64 --decode > app/release.jks
printf 'storeFile=release.jks\nstorePassword=%s\nkeyAlias=%s\nkeyPassword=%s\n' \
    "$RELEASE_STORE_PASSWORD" "$RELEASE_KEY_ALIAS" "$RELEASE_KEY_PASSWORD" > app/keystore.properties

servers=()
[ -n "${NODE_URL:-}" ] && servers+=("-PnodeUrl=$NODE_URL")
[ -n "${ISSUER_URL:-}" ] && servers+=("-PissuerUrl=$ISSUER_URL")
[ -n "${VALHALLA_URL:-}" ] && servers+=("-PvalhallaUrl=$VALHALLA_URL")

(cd app && ./gradlew -PperProcessor :androidApp:assembleRelease "-PversionName=$version" "-PversionCode=$code" "${servers[@]}")
mkdir dist
# All have the same version code, so a phone can go from one to another. The processor's name in the file's is what
# updaters choose by.
for apk in arm64-v8a x86_64 universal; do
    cp "app/androidApp/build/outputs/apk/release/androidApp-$apk-release.apk" "dist/unoMaps-$version-$apk.apk"
done
