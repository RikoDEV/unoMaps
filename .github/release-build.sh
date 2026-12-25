#!/usr/bin/env bash
# What a release carries: the signed APK, in dist/. Run by semantic-release (.releaserc.json) with the version.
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

(cd app && ./gradlew :androidApp:assembleRelease "-PversionName=$version" "-PversionCode=$code" "${servers[@]}")
mkdir dist
cp app/androidApp/build/outputs/apk/release/androidApp-release.apk "dist/unoMaps-$version.apk"
