#!/usr/bin/env bash
# Signs My Digital Wellbeing's Play bundle with the UPLOAD key and checks it. Google signs what people install.
#   ./gradlew :wellbeing:bundleRelease && scripts/sign-wellbeing-bundle.sh
# The key (UPLOAD_KEY, default ~/keys/wellbeing-upload.jks, alias "upload") stays outside the repository; jarsigner asks
# for its password here, and nothing stores it. The mapping for crash reports is kept beside the key.
set -euo pipefail
cd "$(dirname "$0")/.."
key="${UPLOAD_KEY:-$HOME/keys/wellbeing-upload.jks}"
aab=wellbeing/build/outputs/bundle/release/wellbeing-release.aab
code=$(sed -nE 's/^\s*versionCode = ([0-9]+).*/\1/p' wellbeing/build.gradle.kts)
name=$(sed -nE 's/^\s*versionName = "([^"]+)".*/\1/p' wellbeing/build.gradle.kts)
branch=$(git rev-parse --abbrev-ref HEAD)
case "$branch" in main|release/*) ;; *) echo "Release from main or a release/ branch only (now on $branch)." >&2; exit 1 ;; esac
[ -z "$(git status --porcelain)" ] || { echo "Commit your changes first: a release must match a commit." >&2; exit 1; }
[ -f "$key" ] || { echo "Upload key not found: $key" >&2; exit 1; }
[ -f "$aab" ] || { echo "Build it first: ./gradlew :wellbeing:bundleRelease" >&2; exit 1; }
[ -f "docs/store/release-notes/$code.txt" ] || { echo "Write docs/store/release-notes/$code.txt first." >&2; exit 1; }
out="$(dirname "$aab")/my-digital-wellbeing-$name-$code-signed.aab"
cp "$aab" "$out"
jarsigner -sigalg SHA256withRSA -digestalg SHA-256 -keystore "$key" "$out" upload
jarsigner -verify -verbose:summary -certs "$out" | tail -8
install -m 600 wellbeing/build/outputs/mapping/release/mapping.txt "$(dirname "$key")/wellbeing-mapping-$code.txt"
sha256sum "$out"
echo "Upload this file in Play Console: $out"
