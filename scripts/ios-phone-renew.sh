#!/bin/bash
# Keeps Aalap opening on the developer's own iPhone.
#
# Builds installed from Xcode with a free Apple account are signed with a permit that runs out
# after 7 days; after that iOS refuses to open the app (no crash, it just won't start). This
# script rebuilds the same version with a fresh permit and installs it over the old one (library
# and settings stay) before that happens. It runs every hour from a launchd job (a check that takes a fraction of a second) and does
# nothing unless the permit has under 2 days left. Users who install through SideStore don't
# need this: SideStore renews their copy.
#
#   scripts/ios-phone-renew.sh               renew if due (what the launchd job runs)
#   scripts/ios-phone-renew.sh --now         renew now
#   scripts/ios-phone-renew.sh --ref <git>   build that commit/tag, install it, and keep renewing it
#   scripts/ios-phone-renew.sh --install-job / --remove-job   set up / take away the launchd job
set -u
STATE="$HOME/.aalap-phone"             # no spaces: Gradle and Xcode scripts dislike them
# macOS doesn't let background jobs read ~/Documents (where the project lives), so the job runs a
# copy of this script from $STATE and builds from its own copy of the code, fetched from GitHub.
GIT="$STATE/repo.git"
DEVICE="${AALAP_PHONE_UDID:-00008030-000858403E78C02E}"
BUNDLE=com.music.aalap.ios
PROFILES="$HOME/Library/Developer/Xcode/UserData/Provisioning Profiles"
LABEL=com.music.aalap.phone-renew
PLIST="$HOME/Library/LaunchAgents/$LABEL.plist"
RENEW_BEFORE=$((2 * 24 * 3600))        # renew with 2 days left: a missed day or two still leaves time
mkdir -p "$STATE"
LOG="$STATE/renew.log"
export ANDROID_HOME="$HOME/Library/Android/sdk"
export JAVA_HOME="$(/usr/libexec/java_home -v 17 2>/dev/null)"
export PATH="/usr/bin:/bin:/usr/sbin:/sbin:/opt/homebrew/bin:/usr/local/bin:$PATH"

log() { echo "$(date '+%F %T') $*" >> "$LOG"; }
notify() { osascript -e "display notification \"$1\" with title \"Aalap iPhone\"" >/dev/null 2>&1; }
expiry_of() {   # seconds since 1970 when the app's permit runs out, empty if unknown
  local p
  p=$(security cms -D -i "$1/embedded.mobileprovision" 2>/dev/null | plutil -extract ExpirationDate raw - 2>/dev/null) || return
  date -j -u -f "%Y-%m-%dT%H:%M:%SZ" "$p" +%s 2>/dev/null
}
phone_reachable() { xcrun devicectl list devices 2>/dev/null | grep "$DEVICE" | grep -q "available"; }

case "${1:-}" in
  --install-job)
    mkdir -p "$HOME/Library/LaunchAgents"
    cp "$0" "$STATE/renew.sh"; chmod +x "$STATE/renew.sh"
    [ -d "$GIT" ] || git clone -q --bare "$(git -C "$(dirname "$0")" remote get-url origin)" "$GIT" || { echo "clone failed"; exit 1; }
    cat > "$PLIST" <<PL
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
  <key>Label</key><string>$LABEL</string>
  <key>ProgramArguments</key><array><string>/bin/bash</string><string>$STATE/renew.sh</string></array>
  <key>StartInterval</key><integer>3600</integer>
  <key>RunAtLoad</key><true/>
  <key>LowPriorityIO</key><true/>
  <key>Nice</key><integer>10</integer>
  <key>StandardOutPath</key><string>$STATE/launchd.log</string>
  <key>StandardErrorPath</key><string>$STATE/launchd.log</string>
</dict></plist>
PL
    launchctl bootout "gui/$(id -u)/$LABEL" 2>/dev/null
    launchctl bootstrap "gui/$(id -u)" "$PLIST" && echo "Job installed: checks every hour. Log: $LOG"
    exit ;;
  --remove-job)
    launchctl bootout "gui/$(id -u)/$LABEL" 2>/dev/null; rm -f "$PLIST"; echo "Job removed"; exit ;;
esac

# Only one run at a time (a build takes a few minutes and the job may fire again).
exec 9>"$STATE/lock"; /usr/bin/lockf -t 0 9 2>/dev/null || { log "already running"; exit 0; }

fetch() { git -C "$GIT" fetch -q origin '+refs/heads/*:refs/heads/*' '+refs/tags/*:refs/tags/*' >> "$LOG" 2>&1; }
[ -d "$GIT" ] || { log "no code copy: run --install-job first"; exit 1; }
FORCE=0
if [ "${1:-}" = "--now" ]; then FORCE=1; fi
if [ "${1:-}" = "--ref" ]; then   # the commit must be pushed to GitHub
  fetch; git -C "$GIT" rev-parse --verify -q "${2:-}^{commit}" > "$STATE/ref" || { echo "unknown ref (pushed?): ${2:-}"; exit 1; }
  FORCE=1
fi
[ -s "$STATE/ref" ] || git -C "$GIT" rev-parse "$(git -C "$GIT" tag -l 'v*' --sort=-v:refname | head -1)^{commit}" > "$STATE/ref"
REF=$(cat "$STATE/ref")
APP="$STATE/Aalap.app"                 # the last build, kept so a missed install can be retried

# 1. A build made earlier that never reached the phone (it was away): install it now.
if [ -f "$STATE/pending" ] && [ -d "$APP" ]; then
  if phone_reachable && xcrun devicectl device install app --device "$DEVICE" "$APP" >> "$LOG" 2>&1; then
    rm -f "$STATE/pending"; log "installed the waiting build"; notify "Renewed: Aalap keeps opening for 7 more days."
  else
    log "phone not reachable, build still waiting"
  fi
  [ "$FORCE" = 1 ] || exit 0
fi

# 2. Due?
NOW=$(date +%s)
EXP=$( [ -d "$APP" ] && expiry_of "$APP" )
if [ "$FORCE" = 0 ] && [ -n "$EXP" ] && [ $((EXP - NOW)) -gt $RENEW_BEFORE ]; then
  exit 0   # plenty of time left: the usual quick exit
fi
log "renewing (ref ${REF:0:7}, permit ends ${EXP:+$(date -r "$EXP" '+%F %R')})"

# 3. Fresh source of exactly that version, so the user's working copy is never touched.
SRC="$STATE/src"
rm -rf "$SRC"; mkdir -p "$SRC"
fetch; git -C "$GIT" archive "$REF" | tar -x -C "$SRC" || { log "could not export source"; notify "Renewal failed (source). Log: $LOG"; exit 1; }
VERSION=$(grep -m1 -E '^ *versionName = ' "$SRC/app/build.gradle.kts" | sed -E 's/.*"(.*)".*/\1/')
CODE=$(grep -m1 -E '^ *versionCode = ' "$SRC/app/build.gradle.kts" | sed -E 's/[^0-9]*([0-9]+).*/\1/')

# 4. Xcode keeps using a permit until it has run out; moving the current ones aside makes it fetch
#    new 7-day ones. They're put back if the build fails.
ASIDE="$STATE/old-profiles"; rm -rf "$ASIDE"; mkdir -p "$ASIDE"
for f in "$PROFILES"/*.mobileprovision; do
  [ -f "$f" ] || continue
  security cms -D -i "$f" 2>/dev/null | plutil -extract Name raw - 2>/dev/null | grep -q "$BUNDLE" && mv "$f" "$ASIDE/"
done

# A clean build every time: an incremental one once left the widget's signature broken after a
# permit change, and iOS then refused the whole app.
DD="$STATE/derived"; rm -rf "$DD/Build/Products"
if ! xcodebuild -project "$SRC/iosApp/Aalap.xcodeproj" -scheme Aalap -configuration Release \
      -destination "generic/platform=iOS" -derivedDataPath "$DD" -allowProvisioningUpdates \
      MARKETING_VERSION="$VERSION" CURRENT_PROJECT_VERSION="$CODE" build > "$STATE/build.log" 2>&1; then
  mv "$ASIDE"/*.mobileprovision "$PROFILES/" 2>/dev/null
  log "build failed, see $STATE/build.log"; notify "Renewal build failed. Log: $STATE/build.log"; exit 1
fi
BUILT="$DD/Build/Products/Release-iphoneos/Aalap.app"
if ! codesign -v --strict --deep "$BUILT" >> "$LOG" 2>&1; then
  log "built app's signature is broken"; notify "Renewal failed (signature). Log: $LOG"; exit 1
fi
rm -rf "$APP"; cp -R "$BUILT" "$APP"; rm -rf "$ASIDE" "$SRC"
NEWEXP=$(expiry_of "$APP")
log "built $VERSION ($CODE), new permit until $(date -r "$NEWEXP" '+%F %R')"

# 5. Install over the current app (same id, so data stays). If the phone is away, try again on
#    the next runs; the old permit still has up to 2 days.
touch "$STATE/pending"
if phone_reachable && xcrun devicectl device install app --device "$DEVICE" "$APP" >> "$LOG" 2>&1; then
  rm -f "$STATE/pending"; log "installed"
  notify "Renewed: Aalap keeps opening until $(date -r "$NEWEXP" '+%d %b')."
else
  log "phone not reachable; will install when it is"
  notify "Aalap renewal is ready: connect the iPhone (cable or same Wi-Fi) within 2 days."
fi
