#!/bin/bash
# Publishes a new version of the app: publish.sh <apk> <what's new>
#
# The app reads latest.json to find updates. raw.githubusercontent.com keeps old copies for about
# five minutes, so the APK goes up first and latest.json follows once the new APK is being served.
set -euo pipefail

APK=$(realpath "$1")
WHATS_NEW=$2
RAW=https://raw.githubusercontent.com/Yehuda-Levy923/derech
# Phones only accept updates signed with this key.
SIGNER=0fec312f67e19cc262d3871523f8209d47b2d4c84bbd1081704c7628d71f8a7d
CACHE_SECONDS=360

cd "$(dirname "$0")/.."

fail() {
    echo "$1" >&2
    exit 1
}

checksum() {
    sha256sum | cut -d' ' -f1
}

served_checksum() {
    curl -s --max-time 30 "$RAW/$1/Derech.apk" | checksum
}

badging=$(aapt dump badging "$APK")
code=$(sed -n "s/^package:.*versionCode='\([0-9]*\)'.*/\1/p" <<<"$badging")
name=$(sed -n "s/^package:.*versionName='\([^']*\)'.*/\1/p" <<<"$badging")
sha=$(checksum <"$APK")

apksigner verify --print-certs "$APK" | grep -q "$SIGNER" || fail "Not signed with the release key"
git pull -q --ff-only
[ "$code" -gt "$(jq .code latest.json)" ] || fail "Version $name is not newer than the published one"

if [ "$(checksum <Derech.apk)" != "$sha" ]; then
    cp "$APK" Derech.apk
    git add Derech.apk
    git commit -q -m "Add the APK for $name"
    git push -q origin main
fi
commit=$(git log -1 --format=%H -- Derech.apk)
pushed_at=$(git log -1 --format=%ct -- Derech.apk)

echo "Waiting for the new APK to be served"
matches=0
for _ in $(seq 80); do
    if [ $(($(date +%s) - pushed_at)) -ge $CACHE_SECONDS ] \
        && [ "$(served_checksum main)" = "$sha" ] && [ "$(served_checksum "$commit")" = "$sha" ]; then
        matches=$((matches + 1))
        [ $matches -lt 3 ] || break
    else
        matches=0
    fi
    sleep 10
done
[ $matches -ge 3 ] || fail "The old APK is still being served. Run this again to continue."

jq -n --argjson code "$code" --arg name "$name" --arg what "$WHATS_NEW" \
    --argjson size "$(stat -c %s Derech.apk)" --arg sha256 "$sha" --arg at "$commit" \
    '{code: $code, name: $name, what: $what, size: $size, sha256: $sha256, at: $at}' >latest.json
git add latest.json
git commit -q -m "Release $name"
git push -q origin main
echo "Published $name"
