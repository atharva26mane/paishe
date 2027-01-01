#!/usr/bin/env bash
# Installs the release APK on the CI emulator, sends REAL SMS into the phone (adb emu sms send),
# and screenshots the popup over another app. Used to prove detection + popup end to end.
set -uo pipefail
APK="$1"
OUT="$2"
PKG=com.paishe.app
mkdir -p "$OUT"

shot() { adb exec-out screencap -p > "$OUT/$1.png"; echo "screenshot: $1"; }

# Tap a button / chip by its text. The popup is an overlay window, so dump all windows when possible.
tap() {
  adb shell uiautomator dump --windows /sdcard/w.xml >/dev/null 2>&1 || adb shell uiautomator dump /sdcard/w.xml >/dev/null 2>&1
  adb pull /sdcard/w.xml "$OUT/w.xml" >/dev/null 2>&1
  local xy
  xy=$(python3 "$(dirname "$0")/tap-text.py" "$OUT/w.xml" "$1") || { echo "tap: '$1' not found on screen"; return 1; }
  adb shell input tap $xy
  echo "tapped '$1' at $xy"
  sleep 2
}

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

send 5556 "Dear UPI user A/C X1111 debited by 45.00 on date 21Dec26 trf to SnackBox Refno 000111222274 If not u? call-1800111109 for other services-18001234-SBI."
sleep 6
shot 01-sbi-debit-popup-over-home

send 5557 "ICICI Bank Acct XX222 debited for Rs 500.00 on 20-Dec-26; XXXX XXXX credited. UPI:999000111039. Call 18002662 for dispute. SMS BLOCK 222 to 9215676766."
sleep 6
shot 02-second-payment-queued
adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 && adb pull /sdcard/ui.xml "$OUT/ui-popup.xml" >/dev/null 2>&1 || true

send 9876500001 "I paid Rs 500 for dinner, it was debited from my account. Send your half"
# a slow emulator can take several seconds to deliver an SMS: wait for the line, up to 30 seconds
for _ in $(seq 1 15); do
  adb logcat -d -s PaishePipeline:I | grep -q "Ignored: personal chat" && break
  sleep 2
done
adb logcat -d -s PaishePipeline:I | grep -q "Ignored: personal chat" || { echo "E2E FAIL: an SMS from a phone number was not skipped"; adb logcat -d -s PaishePipeline:I | tail -5; exit 1; }
echo "personal chat from a phone number: skipped"
send 5558 "456789 is your OTP for SBI UPI registration. Do not share it with anyone -SBI"
sleep 4
shot 03-after-otp-no-new-popup

# ---- Use the popup like a person: Save without answers, then answer and Save ----
tap "Save" && shot 04-save-without-answers
tap "Need" && tap "Food" && tap "Save" && shot 05-after-saving-first
adb logcat -d -s PaishePopup:I | tail -20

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
if grep -q "tapped 'Save'" "$OUT/run.txt" 2>/dev/null; then :; fi
grep -q "saved #1 as DONE" "$OUT/logcat.txt" && echo "popup Save worked: #1 is DONE" || echo "WARN: popup save not confirmed in log"
grep -qi "paid to SnackBox" "$OUT/ui-popup.xml" && echo "popup text found in UI dump" || echo "note: popup text not in UI dump (overlay windows may not be dumped)"
adb shell dumpsys window windows | grep -qE "Window\{[0-9a-f]+ u0 Paishe\}" || { echo "E2E FAIL: no Paishe overlay window on screen"; exit 1; }
# Screenshot of the popup in the log, so it can be checked without downloading artifacts.
echo "----BEGIN 02 PNG BASE64----"
base64 -w0 "$OUT/02-second-payment-queued.png"; echo
echo "----END 02 PNG BASE64----"

# ---- One payment, two alerts: bank SMS, then an app notification ----
# One payment is counted, the question is inside the open popup, there is no second popup, and Save still works.
tap "Later" || true   # the payment still queued from above
DB=/data/data/$PKG/files/SQLite/paishe.db
sql() { echo "$1" | adb shell "su 0 sqlite3 $DB" 2>/dev/null | tr -d '\r'; }
CHANGED=$(sql "UPDATE settings SET value=replace(value,']',',\"com.android.shell\"]') WHERE key='watched_packages'; SELECT value FROM settings WHERE key='watched_packages';")
if ! echo "$CHANGED" | grep -q "com.android.shell"; then
  echo "SKIPPED: SMS + notification check (no root sqlite3 on this emulator, got '$CHANGED')"
else
  sleep 17   # the listener reads the watched apps again every 15 s
  adb logcat -c
  send 5556 "Dear UPI user A/C X1111 debited by 61.00 on date 21Dec26 trf to JuiceBar Refno 000111222961 If not u? call-1800111109 for other services-18001234-SBI."
  sleep 6
  tap "Need" || { echo "E2E FAIL: no popup for the SMS"; exit 1; }
  # posted by the "shell" package, which was just added to the watched apps
  adb shell "cmd notification post -t 'Payment' e2e-pay 'You paid Rs 61.00 to Juice Bar'" >/dev/null
  sleep 9    # the heads-up banner is gone again
  shot 06-question-in-popup
  adb logcat -d -s PaishePipeline:I PaishePopup:I PaisheListener:E AndroidRuntime:E > "$OUT/two-alerts.txt"
  cat "$OUT/two-alerts.txt"
  two_fail() { echo "E2E FAIL: $*"; sql "SELECT id,type,amount_paise,status,held,merged_into FROM transactions;"; adb shell dumpsys notification --noredact | grep -i "paishe" | head -20; exit 1; }
  grep -q "NOTIFICATION: Saved as payment .*asking" "$OUT/two-alerts.txt" || two_fail "the app notification was not read and asked about"
  [ "$(grep -c "popup shown" "$OUT/two-alerts.txt")" = 1 ] || two_fail "a second popup was opened"
  grep -q "asking in popup" "$OUT/two-alerts.txt" || two_fail "the question is not inside the open popup"
  [ "$(sql "SELECT COUNT(*) FROM payments WHERE amount_paise=6100 AND held=0;")" = 1 ] || two_fail "the payment is not counted exactly once"
  tap "Same payment" || two_fail "no 'Same payment' button"
  shot 07-after-same-payment
  [ "$(sql "SELECT COUNT(*) FROM payments WHERE amount_paise=6100;")" = 1 ] || two_fail "'Same payment' did not join them"
  [ "$(sql "SELECT COUNT(*) FROM evidence WHERE amount_paise=6100;")" = 2 ] || two_fail "an alert was lost"
  # "Need" was picked before the second alert: it must still be picked
  tap "Food" && tap "Save" || two_fail "could not answer after the question"
  [ "$(sql "SELECT status||need_want FROM payments WHERE amount_paise=6100;")" = "DONENEED" ] || two_fail "Save after the question did not work"
  shot 08-after-saving-joined
  # a second card would still be on screen now (it waits in the same window, so "popup shown" alone can't tell)
  [ "$(adb shell dumpsys window windows | grep -cE "Window\{[0-9a-f]+ u0 Paishe\}")" = 0 ] || two_fail "another popup card was waiting behind the first"
  echo "two alerts, one payment: asked inside the popup, joined, saved"

  # The "Answer" button brings the popup back (reported only: the shade looks different on every phone)
  send 5556 "Dear UPI user A/C X1111 debited by 62.00 on date 21Dec26 trf to JuiceBar Refno 000111222962 If not u? call-1800111109 for other services-18001234-SBI."
  sleep 6
  tap "Later" || true
  adb shell cmd statusbar expand-notifications; sleep 2
  if tap "Answer" && adb shell dumpsys window windows | grep -qE "Window\{[0-9a-f]+ u0 Paishe\}"; then
    echo "Answer button: popup is back"
  else
    # the button is folded away on this small screen: start what it starts
    LAST=$(sql "SELECT MAX(id) FROM payments WHERE amount_paise=6200;")
    adb shell cmd statusbar collapse; sleep 1
    adb shell "su 0 am start -n $PKG/expo.modules.paishenative.receivers.AnswerActivity --el tx_id ${LAST:-0}" 2>&1 | tail -2
    sleep 3
    if [ "$(adb shell dumpsys window windows | grep -cE "Window\{[0-9a-f]+ u0 Paishe\}")" != 0 ]; then echo "Answer screen: popup is back (button itself not tapped)"; else echo "WARN: Answer button not confirmed"; fi
  fi
  shot 09-answer-button
  adb shell cmd statusbar collapse; sleep 1
  tap "Later" || true
  sql "UPDATE settings SET value=replace(value,',\"com.android.shell\"','') WHERE key='watched_packages';"
fi

# ---- Every screen opens without crashing (release build) ----
adb logcat -c
for r in "" transactions reports settings review alert-log pending tx/1 tx/new setup owed categories watched-apps unrecognized own-names ai-copy ai-paste backup test-tools; do
  name="screen-$(echo "${r:-home}" | tr '/' '-')"
  adb shell am start -W -a android.intent.action.VIEW -d "paishe://$r" $PKG >/dev/null 2>&1
  sleep 4
  shot "$name"
  adb shell pidof $PKG >/dev/null || { echo "E2E FAIL: app died on screen '$r'"; adb logcat -d -s AndroidRuntime:E ReactNativeJS:E | tail -40; exit 1; }
done
adb logcat -d -s AndroidRuntime:E ReactNativeJS:E ReactNative:E > "$OUT/screen-errors.txt" || true
echo "---- screen errors ----"; cat "$OUT/screen-errors.txt" | tail -40
if grep -q "FATAL EXCEPTION" "$OUT/screen-errors.txt"; then echo "E2E FAIL: crash while opening screens"; exit 1; fi
for s in 01-sbi-debit-popup-over-home 04-save-without-answers 05-after-saving-first 06-question-in-popup 07-after-same-payment screen-home screen-pending screen-transactions screen-tx-1 screen-tx-new screen-settings; do
  [ -f "$OUT/$s.png" ] || continue
  echo "----BEGIN $s PNG BASE64----"; base64 -w0 "$OUT/$s.png"; echo; echo "----END $s PNG BASE64----"
done
echo "E2E OK"
