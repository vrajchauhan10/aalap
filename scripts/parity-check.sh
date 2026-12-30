#!/bin/bash
# Fails unless a change is ready to ship on BOTH platforms:
#  1. shared + spotify tests pass on JVM (Android), Apple native (Mac) and the iOS simulator;
#  2. the iOS app compiles for iPhone;
#  3. the newest CHANGELOG.md entry has an "- iOS:" (or "- Android only:") line;
#  4. docs/PARITY.md is not older than the shared code it describes (touch it when you add a feature).
set -e
cd "$(dirname "$0")/.."
export JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home -v 17)}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
fail=0

echo "1/4 tests on Android (JVM), Apple native, iOS simulator…"
./gradlew -q :app:testDebugUnitTest :shared:jvmTest :spotify:jvmTest :shared:macosArm64Test :ios-core:macosArm64Test :spotify:macosArm64Test \
  :shared:iosSimulatorArm64Test :ios-core:iosSimulatorArm64Test :spotify:iosSimulatorArm64Test || fail=1

echo "2/4 iOS app builds for iPhone…"
xcodebuild -project iosApp/Aalap.xcodeproj -scheme Aalap -configuration Debug -destination 'generic/platform=iOS' \
  -derivedDataPath build/ios-parity CODE_SIGNING_ALLOWED=NO build -quiet || fail=1

echo "3/4 CHANGELOG has an iOS line…"
top=$(awk '/^## /{n++} n==1' CHANGELOG.md)
if ! printf '%s' "$top" | grep -qiE '^- (\*\*)?(iOS|Android only)'; then
  echo "  ✗ newest CHANGELOG entry needs a line starting '- iOS:' (or '- Android only: <why>')"; fail=1
fi

echo "4/4 PARITY.md up to date…"
newest_code=$(git log -1 --format=%ct -- shared iosApp 2>/dev/null || echo 0)
parity=$(git log -1 --format=%ct -- docs/PARITY.md 2>/dev/null || echo 0)
if git diff --quiet -- shared iosApp docs/PARITY.md && [ "$parity" -lt "$newest_code" ]; then
  echo "  ✗ docs/PARITY.md hasn't been touched since the last shared/iOS change"; fail=1
fi

[ $fail = 0 ] && echo "✓ ready for Android + iOS" || { echo "✗ not ready"; exit 1; }
