#!/bin/bash
# Redraws Android's Aaj ka Aalap posters on the Mac and puts them in the iPhone app
# (iosApp/AalapIOS/Assets.xcassets/PosterNNN + Posters.dataset). Run after adding or changing a poster.
set -euo pipefail
cd "$(dirname "$0")/.."
OUT=$(mktemp -d)
export JAVA_HOME=${JAVA_HOME:-$(/usr/libexec/java_home -v 17)}
./gradlew -q -p tools/poster-export run --args="$OUT"
A=iosApp/AalapIOS/Assets.xcassets
rm -rf "$A"/Poster[0-9]*.imageset
for f in "$OUT"/poster_*.jpg; do
  n=$(basename "$f" .jpg); i=${n#poster_}; name="Poster$i"
  mkdir -p "$A/$name.imageset"; cp "$f" "$A/$name.imageset/$name.jpg"
  printf '{\n  "images" : [ { "idiom" : "universal", "filename" : "%s.jpg", "scale" : "2x" } ],\n  "info" : { "author" : "xcode", "version" : 1 }\n}\n' "$name" > "$A/$name.imageset/Contents.json"
done
mkdir -p "$A/Posters.dataset"; cp "$OUT/posters.json" "$A/Posters.dataset/posters.json"
printf '{\n  "data" : [ { "idiom" : "universal", "filename" : "posters.json", "universal-type-identifier" : "public.json" } ],\n  "info" : { "author" : "xcode", "version" : 1 }\n}\n' > "$A/Posters.dataset/Contents.json"
echo "Exported $(ls "$OUT"/poster_*.jpg | wc -l | tr -d ' ') posters"
