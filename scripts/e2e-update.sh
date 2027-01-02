#!/usr/bin/env bash
# Update tests on an Android 16 emulator (CI). Run by .github/workflows/android.yml, job "Update tests".
#
#   e2e-update.sh <apk folder> <output folder>
#
# APK folder (made by the build job, see scripts/ci/build-apks.sh):
#   v0.9.1.apk                       the real Paishe 0.9.1 from GitHub Releases (public debug key)
#   paishe-rotated-real.apk          new Paishe, x86_64, old key -> HIS key (only when his key is set up)
#   paishe-oldkey.apk                new Paishe signed ONLY with the old debug key (must be refused after the update)
#   paishe-rotated-test.apk          new Paishe, x86_64, old key -> throwaway TEST key
#   paishe-next-test.apk             the same with versionCode + 1 (for "update while the popup is open")
#   paishe-wrongkey.apk              new Paishe signed with yet another key (the Updater must refuse it)
#   updater-e2e.apk / updater-e2e-next.apk   Paishe Updater, e2e build (feed from a folder), TEST key, versionCode 1 / 2
#   updater-release-test.apk         Paishe Updater, release build (real network), TEST key
#
# Data checks read Paishe's database as root (google_apis emulator) and compare every row before and after.
set -uo pipefail
APKS="$1"
OUT="$2"
HERE=$(cd "$(dirname "$0")" && pwd)
PKG=com.paishe.app
UPD=com.paishe.updater
mkdir -p "$OUT"
FAILS=0
fail() { echo "E2E FAIL: $*"; FAILS=$((FAILS + 1)); }
ok() { echo "OK: $*"; }
shot() { adb exec-out screencap -p > "$OUT/$1.png" 2>/dev/null; }

dump() {
  adb shell uiautomator dump --windows /sdcard/w.xml >/dev/null 2>&1 || adb shell uiautomator dump /sdcard/w.xml >/dev/null 2>&1
  adb pull /sdcard/w.xml "$OUT/w.xml" >/dev/null 2>&1
}
# tap id:update_paishe | text:Update | desc:...
tap() {
  dump
  local xy
  xy=$(python3 "$HERE/ci/ui.py" "$OUT/w.xml" tap "$1") || { echo "tap: $1 not on screen"; return 1; }
  adb shell input tap $xy
  sleep 2
}
# tap a button that appears once the Updater has read the feed
tapw() { wait_for "id:$1" 30 && tap "id:$1"; }
read_ui() { dump; python3 "$HERE/ci/ui.py" "$OUT/w.xml" read "$1" 2>/dev/null || true; }
# Wait up to $2 seconds for something on screen (id:/text:/desc:).
wait_for() {
  for _ in $(seq 1 "$2"); do
    dump
    python3 "$HERE/ci/ui.py" "$OUT/w.xml" tap "$1" >/dev/null 2>&1 && return 0
    sleep 1
  done
  return 1
}
# The Updater's error code, from the content description "...[code]" of error_text ("" when no error).
error_code() { read_ui id:error_text | grep -o '\[[a-z_]*\]' | tr -d '[]' | tail -1; }
wait_error() {
  local want="$1" got=""
  for _ in $(seq 1 60); do
    got=$(error_code)
    [ -n "$got" ] && break
    sleep 2
  done
  if [ "$got" = "$want" ]; then ok "Updater shows error '$want'"; else fail "expected error '$want', got '${got:-none}'"; read_ui id:error_text; fi
}

version_of() { adb shell dumpsys package "$1" | grep -m1 -o 'versionCode=[0-9]*' | cut -d= -f2; }

# ---- Paishe data: make some, copy it out as root, compare ----
DB=/data/data/$PKG/files/SQLite
pull_db() {
  local dir="$OUT/db-$1"
  mkdir -p "$dir"
  adb shell am force-stop $PKG
  sleep 1
  for f in paishe.db paishe.db-wal paishe.db-shm; do
    adb exec-out "su 0 sh -c 'cat $DB/$f 2>/dev/null'" > "$dir/$f"
  done
  [ -s "$dir/paishe.db" ] || { fail "could not read Paishe's database as root"; return 1; }
  python3 "$HERE/ci/dbsnap.py" snap "$dir/paishe.db" "$OUT/data-$1.json"
}
prepare_paishe() {
  adb shell pm grant $PKG android.permission.RECEIVE_SMS || true
  adb shell pm grant $PKG android.permission.READ_SMS || true
  adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS || true
  adb shell appops set $PKG SYSTEM_ALERT_WINDOW allow || true
  adb shell dumpsys deviceidle whitelist +$PKG >/dev/null || true
}
open_paishe() { adb shell monkey -p $PKG -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep "${1:-10}"; }
# Real bank SMS into the phone; each one must be saved.
add_payments() {
  adb logcat -c
  local n=0
  for amt in "$@"; do
    n=$((n + 1))
    adb emu sms send 5556 "Dear UPI user A/C X1111 debited by ${amt}.00 on date 21Dec26 trf to Shop${n} Refno 0001112223${RANDOM: -2}${n} If not u? call-1800111109 for other services-18001234-SBI." >/dev/null
    sleep 7
    tap text:Later >/dev/null 2>&1 || true
  done
  local saved
  saved=$(adb logcat -d -s PaishePipeline:I | grep -c "Saved as new payment")
  [ "$saved" -ge "$#" ] && ok "$saved payments saved from real SMS" || fail "only $saved of $# SMS saved as payments"
}
install_v091_with_data() {
  adb uninstall $PKG >/dev/null 2>&1
  adb install "$APKS/v0.9.1.apk" | tail -1
  [ "$(version_of $PKG)" = 901 ] && ok "real Paishe 0.9.1 installed" || fail "0.9.1 did not install"
  prepare_paishe
  open_paishe 12
  adb shell input keyevent KEYCODE_HOME
  add_payments "$@"
  pull_db "$1-before"
}

# =====================================================================================================================
# Part 1: key rotation with adb (his key when it is set up, else the test key): 0.9.1 -> new, data kept, old key refused
# =====================================================================================================================
if [ -f "$APKS/paishe-rotated-real.apk" ]; then KEY=real; else KEY=test; echo "NOTE: his key is not set up: key rotation tested with the test key"; fi
echo "===== Part 1: key move ($KEY key) ====="
install_v091_with_data 45 120 399
R=$(adb install -r "$APKS/paishe-rotated-$KEY.apk" 2>&1)
echo "install new over 0.9.1: $R"
if echo "$R" | grep -q Success; then ok "new Paishe ($KEY key) installed over 0.9.1"; else fail "new Paishe did not install over 0.9.1: $R"; fi
[ "$(version_of $PKG)" = 1000 ] || fail "installed version is $(version_of $PKG), not 1000"
adb shell dumpsys package $PKG | grep -iE "signatures|pastSignatures|signingInfo" | head -5
adb shell dumpsys package $PKG | grep -m3 -E "^ *(flags|pkgFlags)=" | tee "$OUT/flags.txt"
if grep -q ALLOW_BACKUP "$OUT/flags.txt"; then fail "Android may still back up Paishe's data"; else ok "Google backup is off for Paishe"; fi
open_paishe 15
shot p1-after-update
pull_db 45-after && python3 "$HERE/ci/dbsnap.py" compare "$OUT/data-45-before.json" "$OUT/data-45-after.json" || fail "data lost in the key move"
R=$(adb install -r "$APKS/paishe-oldkey.apk" 2>&1)
echo "install old-key-only APK: $R"
if echo "$R" | grep -qE "INSTALL_FAILED_UPDATE_INCOMPATIBLE|signatures do not match|INSTALL_PARSE_FAILED"; then
  ok "an APK signed only with the old key is refused after the update"
else
  fail "the old-key-only APK was NOT refused: $R"
fi
[ "$(version_of $PKG)" = 1000 ] || fail "Paishe changed after the refused install"
pull_db 45-after-refused && python3 "$HERE/ci/dbsnap.py" compare "$OUT/data-45-before.json" "$OUT/data-45-after-refused.json" || fail "data lost after the refused install"

# =====================================================================================================================
# Part 2: the Paishe Updater (e2e build: feed from a folder; everything else as in release), all with the test key
# =====================================================================================================================
echo "===== Part 2: Paishe Updater ====="
install_v091_with_data 61 75
adb uninstall $UPD >/dev/null 2>&1
adb install -g "$APKS/updater-e2e.apk" | tail -1
adb shell appops set $UPD REQUEST_INSTALL_PACKAGES allow || true
adb shell cmd appops set $UPD REQUEST_INSTALL_PACKAGES allow || true
FEED=files/e2e-feed
as_upd() { adb shell "run-as $UPD sh -c '$1'"; }
as_upd "mkdir -p $FEED && rm -f $FEED/*"
put() { # put <local file> <name in the feed folder>
  adb push "$1" /data/local/tmp/e2e-file >/dev/null
  adb shell "cat /data/local/tmp/e2e-file | run-as $UPD sh -c 'cat > $FEED/$2'"
  adb shell rm -f /data/local/tmp/e2e-file
}
for f in paishe-rotated-test paishe-next-test paishe-wrongkey updater-e2e-next v0.9.1; do put "$APKS/$f.apk" "$f.apk"; done
U_NOTES=$(mktemp); printf -- '- Test notes\n' > "$U_NOTES"
feed() { # feed <paishe apk name> [extra latest_json.py options...]
  local name="$1"; shift
  python3 "$HERE/ci/latest_json.py" --tag v0.10.0 \
    --app "com.paishe.app:$APKS/$name.apk:$name.apk:1000:0.10.0:$U_NOTES" \
    --app "com.paishe.updater:$APKS/updater-e2e-next.apk:updater-e2e-next.apk:2:1.0.1:$U_NOTES" "$@" > "$OUT/latest.json" || fail "latest.json not made"
  put "$OUT/latest.json" latest.json
}
open_updater() {
  adb shell am force-stop $UPD
  adb shell am start -a com.paishe.updater.action.CHECK_NOW -p $UPD >/dev/null
  sleep 5
}

# a) no internet
feed paishe-rotated-test
as_upd "touch $FEED/offline"
open_updater; shot u-a-offline; wait_error no_internet
as_upd "rm -f $FEED/offline"

# b) a file with the wrong SHA-256
feed paishe-rotated-test --sha-override com.paishe.app=0000000000000000000000000000000000000000000000000000000000000000
open_updater; tapw update_paishe || fail "no Update button for Paishe"
wait_error bad_file; shot u-b-bad-sha

# c) download cut midway
feed paishe-rotated-test
as_upd "touch $FEED/cut"
open_updater; tapw update_paishe; wait_error download_cut; shot u-c-cut
as_upd "rm -f $FEED/cut"

# d) signed with another key (right size and SHA-256, so only the key check can stop it)
feed paishe-wrongkey
open_updater; tapw update_paishe; wait_error wrong_key; shot u-d-wrong-key

# e) older version: an APK that is really 0.9.1 while the feed says 1000 -> refused; and a feed that is not newer -> no button
feed v0.9.1
open_updater; tapw update_paishe; wait_error bad_file; shot u-e-older-file
feed paishe-rotated-test --code-override com.paishe.app=901
open_updater; shot u-e-not-newer
dump
if python3 "$HERE/ci/ui.py" "$OUT/w.xml" tap id:update_paishe >/dev/null 2>&1; then
  tapw update_paishe; wait_error not_newer
else
  ok "a version that is not newer is not offered"
fi
[ "$(version_of $PKG)" = 901 ] || fail "Paishe changed during the refusal tests"

# f) cancelled install: Android's own question, answered with Cancel
feed paishe-rotated-test
open_updater; tapw update_paishe
if wait_for text:Cancel 90; then shot u-f-android-asks; tap text:Cancel; wait_error cancelled; else fail "Android's install question did not appear"; read_ui id:error_text; fi
[ "$(version_of $PKG)" = 901 ] || fail "Paishe changed after Cancel"

# g) the real update through the Updater: 0.9.1 -> new, data kept
open_updater; tapw update_paishe
if wait_for text:Update 90; then shot u-g-android-asks; tap text:Update; else fail "Android's install question did not appear"; fi
for _ in $(seq 1 60); do [ "$(version_of $PKG)" = 1000 ] && break; sleep 2; done
if [ "$(version_of $PKG)" = 1000 ]; then ok "Paishe updated to 0.10.0 through the Updater"; else fail "Paishe was not updated by the Updater"; fi
shot u-g-after
pull_db 61-after && python3 "$HERE/ci/dbsnap.py" compare "$OUT/data-61-before.json" "$OUT/data-61-after.json" || fail "data lost in the update through the Updater"

# After the update Paishe shows What's new once
prepare_paishe
open_paishe 15
shot p-whats-new
if wait_for "text:What's new" 20; then ok "Paishe shows What's new after the update"; else echo "WARN: What's new not seen on screen"; fi
adb shell input keyevent KEYCODE_HOME

# h) update while Paishe's popup is open -> refused as busy
adb shell content call --uri content://com.paishe.app.updatestatus --method status > "$OUT/status-shell.txt" 2>&1
if grep -qi "security\|permission" "$OUT/status-shell.txt"; then ok "the busy status is closed to other apps"; else fail "another app could read the busy status: $(cat "$OUT/status-shell.txt")"; fi
feed paishe-next-test --code-override com.paishe.app=1001
adb emu sms send 5556 "Dear UPI user A/C X1111 debited by 88.00 on date 21Dec26 trf to Busytest Refno 000111222888 If not u? call-1800111109 for other services-18001234-SBI." >/dev/null
sleep 8
adb shell "su 0 content call --uri content://com.paishe.app.updatestatus --method status" > "$OUT/status-root.txt" 2>&1
cat "$OUT/status-root.txt"
grep -q "busy=true" "$OUT/status-root.txt" && ok "Paishe reports busy while its popup is open" || fail "Paishe did not report busy during the popup"
shot u-h-popup
tap text:Later >/dev/null 2>&1 || true
sleep 2
adb shell "su 0 content call --uri content://com.paishe.app.updatestatus --method status" | grep -q "busy=false" && ok "not busy once the popup is closed" || fail "Paishe still reports busy after the popup closed"
# He taps Update while Paishe is idle; a payment SMS comes in during the (slow) download and opens the popup.
# The Updater asks Paishe again right before installing and must refuse.
as_upd "touch $FEED/slow"
open_updater; tapw update_paishe || fail "no Update button for Paishe 0.10.1"
sleep 3
adb emu sms send 5556 "Dear UPI user A/C X1111 debited by 89.00 on date 21Dec26 trf to Busytest2 Refno 000111222889 If not u? call-1800111109 for other services-18001234-SBI." >/dev/null
sleep 30
shot u-h-popup-during-download
adb shell "su 0 content call --uri content://com.paishe.app.updatestatus --method status" | tee -a "$OUT/status-root.txt"
tap text:Later >/dev/null 2>&1 || true
sleep 2
wait_error busy
as_upd "rm -f $FEED/slow"
[ "$(version_of $PKG)" = 1000 ] || fail "Paishe was changed while its popup was open"

# i) the Updater updates itself
open_updater; tapw update_updater || fail "no Update button for the Updater itself"
if wait_for text:Update 90; then tap text:Update; fi
for _ in $(seq 1 60); do [ "$(version_of $UPD)" = 2 ] && break; sleep 2; done
[ "$(version_of $UPD)" = 2 ] && ok "the Updater updated itself" || fail "the Updater did not update itself"

# j) the release build (real network): no internet, then GitHub reachable
adb uninstall $UPD >/dev/null 2>&1
adb install -g "$APKS/updater-release-test.apk" | tail -1
adb shell svc wifi disable; adb shell svc data disable; sleep 5
open_updater; wait_error no_internet; shot u-j-no-internet
adb shell svc wifi enable; adb shell svc data enable; sleep 10
open_updater; sleep 10; shot u-j-online
echo "release build online: status=$(read_ui id:status_paishe) error=$(error_code)"

adb logcat -d -s PaisheUpdater:* AndroidRuntime:E > "$OUT/logcat.txt" || true
grep -q "FATAL EXCEPTION" "$OUT/logcat.txt" && fail "a crash in the log"
for s in p1-after-update u-f-android-asks u-g-after p-whats-new u-h-popup-during-download u-j-no-internet; do
  [ -f "$OUT/$s.png" ] || continue
  echo "----BEGIN $s PNG BASE64----"; base64 -w0 "$OUT/$s.png"; echo; echo "----END $s PNG BASE64----"
done
if [ "$FAILS" -gt 0 ]; then echo "E2E UPDATE: $FAILS failure(s)"; exit 1; fi
echo "E2E UPDATE OK"
