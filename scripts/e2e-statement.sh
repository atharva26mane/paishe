#!/usr/bin/env bash
# Statement import end to end on the CI emulator (runs after the other e2e scripts, same phone):
#  - shares a MADE-UP locked PhonePe-style PDF to Paishe (Android Share → Paishe)
#  - the import screen asks for the password; a wrong one is refused, the right one opens it
#  - the preview shows the 3 payments
#  - the password is nowhere in the app's files, and Cancel deletes the copied file
set -uo pipefail
OUT="$1"
PKG=com.paishe.app
DIR="$(dirname "$0")"
mkdir -p "$OUT"

shot() { adb exec-out screencap -p > "$OUT/$1.png"; echo "screenshot: $1"; }
dump() {
  adb shell uiautomator dump /sdcard/s.xml >/dev/null 2>&1
  adb pull /sdcard/s.xml "$OUT/$1.xml" >/dev/null 2>&1
  grep -o 'text="[^"]*"' "$OUT/$1.xml" | sed 's/text=//' | grep -v '""' > "$OUT/$1.txt"
}
tap() {
  adb shell uiautomator dump /sdcard/s.xml >/dev/null 2>&1
  adb pull /sdcard/s.xml "$OUT/tap.xml" >/dev/null 2>&1
  local xy
  xy=$(python3 "$DIR/tap-text.py" "$OUT/tap.xml" "$1") || { echo "tap: '$1' not found on screen"; return 1; }
  adb shell input tap $xy
  echo "tapped '$1' at $xy"
  sleep 2
}
# Tap a node by its resource-id (React Native testID).
tap_id() {
  adb shell uiautomator dump /sdcard/s.xml >/dev/null 2>&1
  adb pull /sdcard/s.xml "$OUT/tap.xml" >/dev/null 2>&1
  local xy
  xy=$(python3 - "$OUT/tap.xml" "$1" <<'PY'
import re, sys
xml = open(sys.argv[1], encoding="utf-8", errors="ignore").read()
for m in re.finditer(r'<node [^>]*>', xml):
    n = m.group(0)
    if re.search(r'resource-id="(?:[^"]*:id/)?%s"' % re.escape(sys.argv[2]), n):
        x1, y1, x2, y2 = map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n).groups())
        print((x1 + x2) // 2, (y1 + y2) // 2); sys.exit(0)
sys.exit(1)
PY
) || { echo "tap_id: '$1' not found on screen"; return 1; }
  adb shell input tap $xy
  echo "tapped #$1 at $xy"
  sleep 1
}
# Tap a button that may be below the fold: close the keyboard, then scroll down until it shows.
tap_scroll() {
  # BACK closes the keyboard when it is up (and only then, so we never leave the screen)
  if adb shell dumpsys input_method | grep -qE "mInputShown=true|isInputViewShown=true"; then adb shell input keyevent 4; sleep 1; fi
  for _ in 1 2 3 4 5; do
    tap "$1" && return 0
    adb shell input swipe 160 520 160 140 300
    sleep 1
  done
  return 1
}
fail() {
  echo "E2E STATEMENT FAIL: $*"
  echo "---- texts on screen ----"; ls -t "$OUT"/st-*.txt 2>/dev/null | head -1 | xargs -r cat
  adb logcat -d -s ReactNativeJS:V AndroidRuntime:E | tail -40
  exit 1
}
has() { grep -qiF "$2" "$OUT/$1.txt"; }  # section titles show in capitals
# A ledger line is two texts: the label, then its value.
pair() { grep -iFx -A1 "\"$2\"" "$OUT/$1.txt" | grep -qFx "\"$3\""; }

adb shell am force-stop $PKG
adb root >/dev/null 2>&1; adb wait-for-device; sleep 3

# A file:// link into the app's own folder must be refused: another app could use it to make Paishe read its own files.
APPDIR=/data/data/$PKG/files
adb push "$DIR/e2e-fixtures/fake-phonepe-locked.pdf" /data/local/tmp/fake-statement.pdf >/dev/null
adb shell "mkdir -p $APPDIR && cp /data/local/tmp/fake-statement.pdf $APPDIR/e2e-statement.pdf && chown \$(stat -c %u:%g /data/data/$PKG) $APPDIR/e2e-statement.pdf"
adb logcat -c
adb shell am start -a android.intent.action.SEND -t application/pdf \
  --eu android.intent.extra.STREAM "file://$APPDIR/e2e-statement.pdf" -n $PKG/.MainActivity
sleep 14
dump st-00-own-file
shot st-00-own-file-refused
has st-00-own-file "open the shared file" || fail "a file:// link to the app's own folder was not refused"
adb shell rm -f $APPDIR/e2e-statement.pdf
adb shell am force-stop $PKG; sleep 2

# The real way in: a file in Downloads, shared as a content:// link with permission to read it, like the Files app does.
# The shell user adds it to the media store itself, so it owns the file and may hand it on.
adb shell chmod 644 /data/local/tmp/fake-statement.pdf
DL=content://media/external/downloads
adb shell su 2000 content insert --uri $DL --bind _display_name:s:fake-statement.pdf --bind mime_type:s:application/pdf
ROWS=$(adb shell su 2000 content query --uri $DL --projection _id:_display_name | tr -d '\r')
MEDIA_ID=$(echo "$ROWS" | grep -F "fake-statement" | grep -oE "_id=[0-9]+" | tail -1 | cut -d= -f2)
[ -n "$MEDIA_ID" ] || fail "the test file is not in the phone's media list: $ROWS"
adb shell "cat /data/local/tmp/fake-statement.pdf | su 2000 content write --uri $DL/$MEDIA_ID"
SHARE_URI=$DL/$MEDIA_ID
share() { # as the shell user: Android lets nobody, root included, hand on a file they can't share
  adb shell su 2000 am start -a android.intent.action.SEND -t application/pdf -d "$SHARE_URI" \
    --eu android.intent.extra.STREAM "$SHARE_URI" --grant-read-uri-permission -n $PKG/.MainActivity
  sleep "$1"
}
share 14
dump st-01-shared
shot st-01-asks-password
has st-01-shared "This file has a password" || fail "the shared locked PDF did not ask for its password"

tap_id statement-password || fail "no password box"
adb shell input text nope1234
adb shell input keyevent 66
sleep 3
dump st-02-wrong
shot st-02-wrong-password
has st-02-wrong "That password did not open the file. Try again." || fail "a wrong password was not refused"

tap_id statement-password || fail "no password box after a wrong try"
adb shell input text test1234
adb shell input keyevent 66
sleep 4
dump st-03-open
shot st-03-preview
has st-03-open "PhonePe statement" || fail "the right password did not open the statement"
pair st-03-open "Payments found" 3 || fail "the preview did not find the 3 made-up payments"

# The password must not be saved anywhere in the app's data.
if adb shell "grep -rl test1234 /data/data/$PKG/ 2>/dev/null" | grep -q .; then fail "the password was found in the app's files"; fi
echo "OK: password not stored"
notif_count() { adb shell dumpsys notification --noredact | grep -c "pkg=$PKG" || true; }
N0=$(notif_count)

# ---- Import, then the same file again adds nothing, then Undo ----
tap_scroll "Import 3 payments" || fail "no Import button"
sleep 3
dump st-04-imported
shot st-04-imported
has st-04-imported "Imported" || fail "import did not finish"
grep -q "Added 3 payments" "$OUT/st-04-imported.txt" || fail "import did not add the 3 payments"
LEFT=$(adb shell "ls /data/data/$PKG/cache/statements/ 2>/dev/null" | grep -c . || true)
[ "$LEFT" -eq 0 ] || fail "import left $LEFT copied statement file(s) behind"
N1=$(notif_count)
[ "$N1" -le "$N0" ] || fail "importing made a notification ($N0 -> $N1)"
echo "OK: no notifications from the import"

share 6
tap_id statement-password || fail "no password box on the second share"
adb shell input text test1234
adb shell input keyevent 66
sleep 4
dump st-05-again
shot st-05-same-file-again
pair st-05-again "New, will be added" 0 || fail "the same file again would add payments"
pair st-05-again "Already in Paishe" 3 || fail "the same file again did not find the 3 payments"
echo "OK: same file again adds nothing"

# The password must not be saved anywhere in the app's data.
if adb shell "grep -rl test1234 /data/data/$PKG/ 2>/dev/null" | grep -q .; then fail "the password was found in the app's files"; fi
echo "OK: password not stored"

tap_scroll "Cancel"
sleep 2
LEFT=$(adb shell "ls /data/data/$PKG/cache/statements/ 2>/dev/null" | grep -c . || true)
[ "$LEFT" -eq 0 ] || fail "Cancel left $LEFT copied statement file(s) behind"
echo "OK: Cancel deleted the copied file"

adb shell am start -W -a android.intent.action.VIEW -d "paishe://statement-import" $PKG >/dev/null
sleep 5
tap_scroll "Undo this import" || fail "no Undo button for the import"
# Android shows dialog buttons in capitals
{ tap "UNDO" || tap "Undo"; } || fail "no Undo confirm"
sleep 2
dump st-06-undone
shot st-06-undone
grep -q "Removed 3 payments" "$OUT/st-06-undone.txt" || fail "undo did not remove the 3 payments"
adb shell su 2000 content delete --uri "$SHARE_URI" || true
echo "E2E STATEMENT PASS"
