#!/usr/bin/env bash
# Installs the release APK on the CI emulator, sends REAL SMS into the phone (adb emu sms send),
# and screenshots the popup over another app. Used to prove detection + popup end to end.
set -uo pipefail
APK="$1"
OUT="$2"
PKG=com.paishe.app
mkdir -p "$OUT"

shot() { adb exec-out screencap -p > "$OUT/$1.png"; echo "screenshot: $1"; }

adb install -r -g "$APK"
adb shell pm grant $PKG android.permission.RECEIVE_SMS || true
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS || true
adb shell appops set $PKG SYSTEM_ALERT_WINDOW allow || true
adb shell cmd notification allow_listener $PKG/expo.modules.paishenative.listener.PaisheNotificationListener || true
adb shell dumpsys deviceidle whitelist +$PKG || true

# A freshly installed app gets no broadcasts until it is opened once.
adb shell monkey -p $PKG -c android.intent.category.LAUNCHER 1
sleep 12
shot 00-app-home
adb logcat -c

# Leave Paishe and go to the home screen, so the popup must appear OVER something else.
# (Not the Settings app: Android hides all app overlays on top of Settings for security.)
adb shell input keyevent KEYCODE_HOME
sleep 3
adb shell am kill $PKG   # app process killed (like Android does in the background): JS is not running
sleep 2

send() { adb emu sms send "$1" "$2"; }

send 5556 "Dear UPI user A/C X6337 debited by 45.00 on date 21Dec26 trf to HungerBox Refno 051484319274 If not u? call-1800111109 for other services-18001234-SBI."
sleep 6
shot 01-sbi-debit-popup-over-home

send 5557 "ICICI Bank Acct XX497 debited for Rs 500.00 on 20-Dec-26; XXXX XXXX credited. UPI:493299602039. Call 18002662 for dispute. SMS BLOCK 497 to 9215676766."
sleep 6
shot 02-second-payment-queued
adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 && adb pull /sdcard/ui.xml "$OUT/ui-popup.xml" >/dev/null 2>&1 || true

send 5558 "456789 is your OTP for SBI UPI registration. Do not share it with anyone -SBI"
sleep 4
shot 03-after-otp-no-new-popup

adb shell dumpsys notification --noredact | grep -A3 "pkg=$PKG" | head -60 > "$OUT/notifications.txt" || true
adb logcat -d -s PaishePipeline:I PaishePopup:I PaisheSms:E AndroidRuntime:E > "$OUT/logcat.txt" || true
echo "---- overlay window on screen ----"
adb shell appops get $PKG SYSTEM_ALERT_WINDOW || true
adb shell dumpsys window windows | grep -E "Window\{[0-9a-f]+ u0 Paishe\}" | head -3 || true
echo "---- texts visible in the popup ----"
if [ -f "$OUT/ui-popup.xml" ]; then
  grep -o 'text="[^"]*"' "$OUT/ui-popup.xml" | sed 's/text=//' | grep -v '""' | head -60
fi
echo "---- pipeline log ----"
cat "$OUT/logcat.txt"
grep -q "Saved as new payment" "$OUT/logcat.txt" || { echo "E2E FAIL: no payment saved from real SMS"; exit 1; }
grep -q "paid to HungerBox" "$OUT/ui-popup.xml" && echo "popup text found in UI dump" || echo "note: popup text not in UI dump (overlay windows may not be dumped)"
adb shell dumpsys window windows | grep -qE "Window\{[0-9a-f]+ u0 Paishe\}" || { echo "E2E FAIL: no Paishe overlay window on screen"; exit 1; }
# Screenshot of the popup in the log, so it can be checked without downloading artifacts.
echo "----BEGIN 02 PNG BASE64----"
base64 -w0 "$OUT/02-second-payment-queued.png"; echo
echo "----END 02 PNG BASE64----"
echo "E2E OK"
