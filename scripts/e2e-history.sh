#!/usr/bin/env bash
# "Scan old messages" end to end on the CI emulator (runs after e2e-popup.sh, same phone):
#  - puts FAKE old SMS into the emulator's inbox (made-up names / refs, never real messages)
#  - taps "Scan old messages" on Home, checks the preview, taps Import
#  - checks that no popup and no notification came from the old messages
#  - scans again and checks that nothing new is found
set -uo pipefail
OUT="$1"
PKG=com.paishe.app
DIR="$(dirname "$0")"
mkdir -p "$OUT"

shot() { adb exec-out screencap -p > "$OUT/$1.png"; echo "screenshot: $1"; }
dump() {
  adb shell uiautomator dump /sdcard/h.xml >/dev/null 2>&1
  adb pull /sdcard/h.xml "$OUT/$1.xml" >/dev/null 2>&1
  grep -o 'text="[^"]*"' "$OUT/$1.xml" | sed 's/text=//' | grep -v '""' > "$OUT/$1.txt"
}
tap() {
  adb shell uiautomator dump /sdcard/h.xml >/dev/null 2>&1
  adb pull /sdcard/h.xml "$OUT/tap.xml" >/dev/null 2>&1
  local xy
  xy=$(python3 "$DIR/tap-text.py" "$OUT/tap.xml" "$1") || { echo "tap: '$1' not found on screen"; return 1; }
  adb shell input tap $xy
  echo "tapped '$1' at $xy"
  sleep 2
}
fail() { echo "E2E HISTORY FAIL: $*"; exit 1; }
notif_count() { adb shell dumpsys notification --noredact | grep -c "pkg=$PKG" || true; }

# Close whatever popup the first test left, so only this test's windows are on screen.
adb shell am force-stop $PKG
adb root >/dev/null 2>&1; adb wait-for-device; sleep 3

# Fake old SMS go in through the emulator's modem, so the phone's Messages app stores them in the inbox.
# Paishe's SMS receiver is switched off meanwhile (root on the emulator), so these never reach the live
# detection: exactly like messages that came before Paishe was installed.
RECEIVER=$PKG/expo.modules.paishenative.receivers.SmsReceiver
adb shell pm disable "$RECEIVER" || fail "could not switch off the SMS receiver for the test"
adb logcat -c
ins() { # sender (emulator only takes digits), body
  adb emu sms send "$1" "$2" >/dev/null
  sleep 1
}
BEFORE=$(adb shell content query --uri content://sms/inbox --projection _id 2>/dev/null | grep -c "Row:" || true)
ins 5560 "Dear UPI user A/C X6337 debited by 120.00 on date 01Oct26 trf to SWIGGY Refno 700000000001 If not u? call-1800111109 for other services-18001234-SBI."
ins 5560 "Dear UPI user A/C X6337 debited by 89.00 on date 02Oct26 trf to Swiggy Ltd Refno 700000000002 If not u? call-1800111109 for other services-18001234-SBI."
ins 5560 "Dear UPI user A/C X6337 debited by 300.00 on date 05Oct26 trf to RAHUL SHARMA Refno 700000000003 If not u? call-1800111109 for other services-18001234-SBI."
ins 5561 "ICICI Bank Acct XX497 debited for Rs 250.00 on 06-Oct-26; ZOMATO credited. UPI:700000000004. Call 18002662 for dispute. SMS BLOCK 497 to 9215676766."
ins 5561 "Dear Customer, Acct XX497 is credited with Rs 250.00 on 06-Oct-26 as reversal of transaction with UPI:700000000004.-ICICI Bank."
ins 5562 "Update! INR 35,000.00 deposited in HDFC Bank A/c XX1234 on 01-OCT-26 for NEFT Cr-CITI0000001-ACME CORP-XXXX XXXX-CITIN52026100100001.Avl bal INR 52,340.20. Cheque deposits in A/C are subject to clearing"
ins 5563 "482913 is your OTP for SBI UPI registration. Do not share it with anyone -SBI"
ins 5561 "XXXX XXXX has requested money of Rs 300.00 from you via UPI. Pay in iMobile."
ins 9876500000 "I paid Rs 500 for dinner, it was debited from my account"
ins 5564 "XYZ Wallet XX88: INR 123.00 at SWIGGY on 21Oct. Bal INR 3000.00"
ins 5564 "XYZ Wallet XX88: INR 45.50 at DMART on 22Oct. Bal INR 2954.50"
sleep 5
adb shell pm enable "$RECEIVER" || fail "could not switch the SMS receiver back on"
adb logcat -d -s PaishePipeline:I > "$OUT/history-send-log.txt" || true
if grep -q "SMS:" "$OUT/history-send-log.txt"; then cat "$OUT/history-send-log.txt"; fail "the fake old SMS reached live detection"; fi
adb shell am force-stop $PKG
AFTER=$(adb shell content query --uri content://sms/inbox --projection _id 2>/dev/null | grep -c "Row:" || true)
echo "inbox: $BEFORE -> $AFTER messages"
INSERTED=$(( AFTER - BEFORE ))
[ "$INSERTED" -eq 11 ] || fail "only $INSERTED of the 11 fake old SMS reached the inbox"

adb shell pm grant $PKG android.permission.READ_SMS || true
N0=$(notif_count)
adb logcat -c
adb shell monkey -p $PKG -c android.intent.category.LAUNCHER 1 >/dev/null
sleep 10
shot h00-home-offer
tap "Scan old messages" || fail "no 'Scan old messages' offer on Home"
# wait for the preview
for i in $(seq 1 30); do
  dump h01; grep -q "Check before saving" "$OUT/h01.txt" && grep -q "New payments to add" "$OUT/h01.txt" && break
  sleep 2
done
shot h01-preview
echo "---- preview ----"; cat "$OUT/h01.txt"
grep -q "Check before saving" "$OUT/h01.txt" || fail "preview did not appear"
NEW1=$(grep -o "New payments to add: [0-9,]*" "$OUT/h01.txt" | grep -o "[0-9,]*$" | tr -d ',')
echo "new payments in first scan: $NEW1"
if [ "$INSERTED" -eq 11 ]; then
  [ "$NEW1" = "6" ] || fail "expected 6 new payments from the fake old SMS, got $NEW1"
  grep -q '^"2"$' "$OUT/h01.txt" || echo "note: 'Not understood 2' not found as a separate text"
fi
tap "Import" || fail "no Import button"
sleep 4
dump h02; shot h02-imported
grep -q "Imported .* payments" "$OUT/h02.txt" || fail "import did not finish"

# Old messages: no popup, no notification
adb logcat -d -s PaishePopup:I PaishePipeline:I PaisheScan:E AndroidRuntime:E > "$OUT/history-logcat.txt" || true
cat "$OUT/history-logcat.txt"
grep -q "popup shown" "$OUT/history-logcat.txt" && fail "a popup was shown during the scan/import"
grep -q "FATAL EXCEPTION" "$OUT/history-logcat.txt" && fail "crash during the scan"
N1=$(notif_count)
echo "Paishe notifications before: $N0, after: $N1"
[ "$N1" -le "$N0" ] || fail "a notification was posted for old messages"

# Scan again: nothing new
tap "Scan old messages again" || fail "no 'Scan old messages again' button"
for i in $(seq 1 30); do
  dump h03; grep -q "New payments to add" "$OUT/h03.txt" && break
  sleep 2
done
shot h03-second-scan
echo "---- second preview ----"; cat "$OUT/h03.txt"
NEW2=$(grep -o "New payments to add: [0-9,]*" "$OUT/h03.txt" | grep -o "[0-9,]*$" | tr -d ',')
[ "$NEW2" = "0" ] || fail "second scan found $NEW2 new payments (should be 0)"
tap "Cancel" || true

# New screens open without crashing
adb logcat -c
for r in history-scan insights name-categories name-joins unrecognized "insights-list?view=name&key=swiggy&all=1"; do
  name="screen-$(echo "$r" | tr '/?&=' '----')"
  adb shell am start -W -a android.intent.action.VIEW -d "'paishe://$r'" $PKG >/dev/null 2>&1
  sleep 4
  shot "$name"
  adb shell pidof $PKG >/dev/null || { adb logcat -d -s AndroidRuntime:E ReactNativeJS:E | tail -40; fail "app died on screen '$r'"; }
done
adb logcat -d -s AndroidRuntime:E ReactNativeJS:E > "$OUT/history-screen-errors.txt" || true
grep -q "FATAL EXCEPTION" "$OUT/history-screen-errors.txt" && { cat "$OUT/history-screen-errors.txt" | tail -40; fail "crash on a new screen"; }

for s in h01-preview h02-imported screen-insights screen-unrecognized screen-name-categories; do
  echo "----BEGIN $s PNG BASE64----"; base64 -w0 "$OUT/$s.png"; echo; echo "----END $s PNG BASE64----"
done
echo "E2E HISTORY OK"
