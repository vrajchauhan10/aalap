#!/bin/bash
# One release for both phones: parity gate → Android APK (existing release script) →
# iPhone IPA + SideStore source. Upload everything in dist/ to the GitHub release v<version>.
set -e
cd "$(dirname "$0")/.."
scripts/parity-check.sh
scripts/release.sh "$@"
scripts/ios-release.sh
echo
echo "Upload to the GitHub release v$(sed -n 's/.*versionName = "\(.*\)".*/\1/p' app/build.gradle.kts | head -1):"
ls -1 dist | grep -E "\.(apk|ipa|json|sha256)$" | sed 's/^/  dist\//'
