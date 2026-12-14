#!/usr/bin/env bash
# Installs the app on the running emulator, grants what a person would grant in
# the setup screen, and runs the on-device test. Run from the repository root.
set -uo pipefail
OUT=e2e/out
mkdir -p "$OUT"
APP=dev.familiar.app

adb shell locksettings set-disabled true || true
adb shell wm dismiss-keyguard || true
adb shell input keyevent KEYCODE_WAKEUP || true
adb install -r app/build/outputs/apk/debug/app-debug.apk

# Saves a picture of the screen for review.
shot() { adb exec-out screencap -p > "$OUT/$1.png" || true; }
# Opens one screen by name without tapping (debug builds only, see MainActivity), then pictures it.
show() { adb shell am start -W -n $APP/.MainActivity "${@:2}" > /dev/null; sleep 3; shot "$1"; }

# First open: the Welcome page.
adb shell am start -W -n $APP/.MainActivity
sleep 5
shot app-first-open

# "Wake it up" sits at the foot of the page whatever the screen size: its centre is
# about an eighth of the way up from the bottom edge. If the tap misses, the pictures
# below simply show Welcome again; nothing later depends on it.
SIZE=$(adb shell wm size | tr -d '\r' | sed -n 's/.*: *\([0-9]*\)x\([0-9]*\).*/\1 \2/p' | tail -1)
W=${SIZE% *}; H=${SIZE#* }
if [ -n "$W" ] && [ -n "$H" ]; then
  adb shell input tap $((W / 2)) $((H * 873 / 1000))
  sleep 3
fi
shot setup-1-touch

# What a person would allow during setup. The app notices by itself and moves on.
adb shell settings put secure enabled_accessibility_services $APP/$APP.ControlService
adb shell settings put secure accessibility_enabled 1
adb shell cmd notification allow_listener $APP/$APP.NotifListener
adb shell appops set $APP MANAGE_EXTERNAL_STORAGE allow || true
adb shell pm grant $APP android.permission.POST_NOTIFICATIONS || true
adb shell pm grant $APP android.permission.WRITE_EXTERNAL_STORAGE || true
adb shell pm grant $APP android.permission.READ_EXTERNAL_STORAGE || true
adb shell dumpsys deviceidle whitelist +$APP || true
sleep 2
shot setup-2-touch-on
sleep 4
shot setup-3-next-step

# Reopened with the abilities on, setup picks up where it left off.
adb shell am start -W -n $APP/.MainActivity
sleep 3
shot app-abilities-on

# Every screen by name, in the light theme.
adb shell cmd uimode night no > /dev/null 2>&1 || true
show screen-welcome --es screen welcome
show screen-connect --es screen connect
adb shell input swipe $((${W:-1080} / 2)) $((${H:-2400} * 3 / 4)) $((${W:-1080} / 2)) $((${H:-2400} / 4)) 300; sleep 2
shot screen-connect-lower
show screen-home --ez skip_setup true --es screen home
adb shell input swipe $((${W:-1080} / 2)) $((${H:-2400} * 3 / 4)) $((${W:-1080} / 2)) $((${H:-2400} / 4)) 300; sleep 2
shot screen-home-lower
show screen-abilities --es screen abilities
show screen-connection --es screen connection
show screen-activity --es screen activity

# Home and Welcome in the dark theme (Android 10 and later; older versions ignore it).
adb shell cmd uimode night yes > /dev/null 2>&1 || true
sleep 3
show dark-welcome --es screen welcome
show dark-home --es screen home
adb shell cmd uimode night no > /dev/null 2>&1 || true
sleep 3
shot screen-home-again

TOKEN=$(adb shell run-as $APP cat shared_prefs/familiar.xml | sed -n 's/.*name="token">\([^<]*\)<.*/\1/p' | tr -d '\r')
echo "token length: ${#TOKEN}"
adb forward tcp:8765 tcp:8765

FAMILIAR_TOKEN="$TOKEN" OUT="$OUT" node e2e/run.mjs
STATUS=$?

# The same test again, this time reaching the phone the way claude.ai does: through the relay.
if [ -n "${FAMILIAR_RELAY:-}" ] && grep -q DEFAULT_RELAY app/build.gradle.kts; then
  echo "=== through the relay: $FAMILIAR_RELAY"
  FAMILIAR_URL="$FAMILIAR_RELAY/mcp" FAMILIAR_TOKEN="$TOKEN" OUT="$OUT/relay" node e2e/run.mjs || STATUS=1
fi

adb logcat -d -t 4000 > "$OUT/logcat.txt" || true
grep -E "FATAL EXCEPTION|AndroidRuntime" -A 25 "$OUT/logcat.txt" > "$OUT/crashes.txt" || true
exit $STATUS
