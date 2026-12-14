#!/usr/bin/env bash
# Signs My Digital Well Being's release APK with its separate BETA key (not the suite key), for the download on the
# marketing page (https://wellbeing.onelifestack.com/about). Modelled on Pocketful's scripts/sign-beta.sh.
#   ./gradlew :wellbeing:assembleBeta && scripts/sign-wellbeing-beta.sh <beta-number>
# Key: ~/keys/wellbeing-beta.jks with its passphrase in ~/keys/wellbeing-beta.pass (both mode 600, outside the repo).
# Since beta 4 the release build signs in and syncs at https://accounts.onelifestack.com / wellbeing.onelifestack.com.
# A beta install can't update to the Play build (different key): uninstall it first.
set -euo pipefail
cd "$(dirname "$0")/.."
beta="${1:?usage: sign-wellbeing-beta.sh <beta-number>}"
sdk="${ANDROID_HOME:-$HOME/Android/Sdk}"; tools="$(ls -d "$sdk"/build-tools/* | sort -V | tail -1)"
ks="$HOME/keys/wellbeing-beta.jks"; pass="$HOME/keys/wellbeing-beta.pass"
[ -f "$ks" ] && [ -f "$pass" ] || { echo "Missing $ks or $pass" >&2; exit 1; }
src=wellbeing/build/outputs/apk/beta/wellbeing-beta-unsigned.apk
version="$("$tools/aapt2" dump badging "$src" | sed -n "s/.*versionName='\([^']*\)'.*/\1/p" | head -1)-beta.$beta"
out="wellbeing/build/outputs/apk/beta/my-digital-well-being-$version.apk"
export BETA_PASS="$(cat "$pass")"
aligned="$(mktemp --suffix=.apk)"; trap 'rm -f "$aligned"' EXIT
"$tools/zipalign" -f -p 4 "$src" "$aligned"
"$tools/apksigner" sign --v4-signing-enabled false --ks "$ks" --ks-key-alias wellbeing-beta --ks-pass env:BETA_PASS --key-pass env:BETA_PASS --out "$out" "$aligned"
"$tools/apksigner" verify --print-certs "$out" | grep -E "SHA-256|DN" | head -2
if "$tools/aapt2" dump badging "$out" | grep -q "application-debuggable"; then echo "Refusing: APK is debuggable" >&2; exit 1; fi
"$tools/aapt2" dump permissions "$out" | sed "s/^/  /"
if "$tools/aapt2" dump permissions "$out" | grep -q "^permission: com.onelifestack.permission.ACCOUNT"; then echo "Refusing: the beta defines the suite's ACCOUNT permission" >&2; exit 1; fi
( cd "$(dirname "$out")" && sha256sum "$(basename "$out")" > "$(basename "$out").sha256" )
sha="$(sha256sum "$out" | cut -d' ' -f1)"; mb="$(python3 -c "import os,sys;print(round(os.path.getsize(sys.argv[1])/1048576,1))" "$out")"
echo "Signed $out ($mb MB), sha256 $sha"
echo "Next: gh release create wellbeing-v$version -R onelifestack/onelifestack-android --prerelease $out $out.sha256"
