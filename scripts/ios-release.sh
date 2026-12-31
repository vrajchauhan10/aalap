#!/bin/bash
# Builds the iPhone app for SideStore/AltStore and writes, into dist/:
#   Aalap-<version>.ipa      unsigned: SideStore signs it with your own (free) Apple ID
#   sidestore.json           the SideStore/AltStore "source": add
#                            https://github.com/vrajchauhan10/aalap/releases/latest/download/sidestore.json
#                            once in SideStore, and new versions show up there.
# Attach both to the GitHub release (same tag as the Android APK). The iOS app checks
# GitHub for Aalap-<version>.ipa and offers the update, like Android does.
# The iOS version follows Android's versionName/versionCode (app/build.gradle.kts).
set -e
cd "$(dirname "$0")/.."
export JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home -v 17)}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"

VERSION=$(sed -n 's/.*versionName = "\(.*\)".*/\1/p' app/build.gradle.kts | head -1)
BUILD=$(sed -n 's/.*versionCode = \([0-9]*\).*/\1/p' app/build.gradle.kts | head -1)
REPO=vrajchauhan10/aalap
echo "Aalap iOS $VERSION ($BUILD)"

echo "Running shared tests (JVM + Apple native)…"
./gradlew -q :shared:jvmTest :shared:macosArm64Test :ios-core:macosArm64Test :spotify:jvmTest :spotify:macosArm64Test

WORK=$(mktemp -d)
xcodebuild -project iosApp/Aalap.xcodeproj -scheme Aalap -configuration Release \
  -destination 'generic/platform=iOS' -derivedDataPath "$WORK/dd" \
  MARKETING_VERSION="$VERSION" CURRENT_PROJECT_VERSION="$BUILD" \
  CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY="" build -quiet

APP="$WORK/dd/Build/Products/Release-iphoneos/Aalap.app"
mkdir -p "$WORK/Payload" dist
cp -R "$APP" "$WORK/Payload/"
IPA="dist/Aalap-$VERSION.ipa"
rm -f "$IPA"
(cd "$WORK" && zip -qry "$OLDPWD/$IPA" Payload)
SIZE=$(stat -f%z "$IPA")
shasum -a 256 "$IPA" > "$IPA.sha256"

# Release notes: this version's section of CHANGELOG.md.
# Cut to 900 letters, then escaped for JSON (cutting after escaping could split a \" or a letter
# like "—" in half and break the file, as 9.14.0's notes did).
NOTES=$(awk -v v="## $VERSION " 'index($0,v)==1{f=1;next} /^## /{if(f)exit} f' CHANGELOG.md | sed 's/^- //' | tr '\n' ' ' |
  python3 -c 'import json,sys; print(json.dumps(sys.stdin.read()[:900])[1:-1])')
DATE=$(date +%Y-%m-%d)
cat > dist/sidestore.json <<JSON
{
  "name": "Aalap",
  "identifier": "com.music.aalap.source",
  "sourceURL": "https://github.com/$REPO/releases/latest/download/sidestore.json",
  "iconURL": "https://raw.githubusercontent.com/$REPO/main/iosApp/AalapIOS/Assets.xcassets/Logo.imageset/Logo.png",
  "apps": [
    {
      "name": "Aalap",
      "bundleIdentifier": "com.music.aalap.ios",
      "developerName": "Aalap",
      "subtitle": "Your music, every song.",
      "localizedDescription": "Aalap for iPhone: your Spotify library and playlists, search, lyrics, downloads and endless play.",
      "iconURL": "https://raw.githubusercontent.com/$REPO/main/iosApp/AalapIOS/Assets.xcassets/Logo.imageset/Logo.png",
      "tintColor": "FF8A3D",
      "category": "entertainment",
      "versions": [
        {
          "version": "$VERSION",
          "buildVersion": "$BUILD",
          "date": "$DATE",
          "localizedDescription": "$NOTES",
          "downloadURL": "https://github.com/$REPO/releases/download/v$VERSION/Aalap-$VERSION.ipa",
          "size": $SIZE,
          "minOSVersion": "16.0"
        }
      ]
    }
  ],
  "news": []
}
JSON
python3 -c "import json;json.load(open('dist/sidestore.json'))"
rm -rf "$WORK"
echo "Wrote $IPA ($((SIZE / 1024 / 1024)) MB) and dist/sidestore.json"
