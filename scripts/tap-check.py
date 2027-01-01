#!/usr/bin/env python3
"""Tap every control on every screen (and the popup) on a CI emulator and list the ones that do nothing.

usage: tap-check.py APK OUTDIR [--font 1.3] [--night] [--nav3] [--old OLD_APK]

A tap is "dead" when the screen looks the same before and after it. Some dead taps are expected
(tapping the chip or tab that is already chosen), so the list is for reading, not a pass / fail.
"""
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

APK, OUT = sys.argv[1], sys.argv[2]
FONT = sys.argv[sys.argv.index('--font') + 1] if '--font' in sys.argv else '1.0'
NIGHT = '--night' in sys.argv
NAV3 = '--nav3' in sys.argv  # three-button navigation bar, common on Samsung phones
OLD = sys.argv[sys.argv.index('--old') + 1] if '--old' in sys.argv else None  # install this first, then APK over it
PKG = 'com.paishe.app'
W, H = 720, 1560  # 360 x 780 dp at density 320: the same dp size as his S23
ROUTES = ['', 'transactions', 'reports', 'settings', 'pending', 'tx/1', 'tx/new', 'insights', 'owed',
          'categories', 'own-names', 'watched-apps', 'unrecognized', 'ai-copy', 'ai-paste', 'backup',
          'setup', 'history-scan', 'statement-import', 'name-categories', 'review', 'alert-log']
os.makedirs(OUT, exist_ok=True)


def adb(*args, check=False, binary=False, timeout=90):
    r = subprocess.run(['adb', *args], capture_output=True, timeout=timeout)
    if check and r.returncode:
        raise RuntimeError(f'adb {args}: {r.stderr.decode(errors="ignore")}')
    return r.stdout if binary else r.stdout.decode(errors='ignore')


def sh(cmd, **kw):
    return adb('shell', cmd, **kw)


def raw():
    return adb('exec-out', 'screencap', binary=True)


def changed(a, b):
    """Differs below the status bar in more than a sliver of rows."""
    head = len(a) - W * H * 4
    if head < 0 or len(a) != len(b):
        return a != b
    row = W * 4
    diff = 0
    for y in range(70, H, 2):
        s = head + y * row
        if a[s:s + row] != b[s:s + row]:
            diff += 1
    return diff > 3


def png(name):
    data = adb('exec-out', 'screencap', '-p', binary=True)
    with open(f'{OUT}/{name}.png', 'wb') as f:
        f.write(data)


def dump():
    """All nodes on screen, all windows (the popup is its own window)."""
    for _ in range(4):
        sh('rm -f /sdcard/t.xml')
        sh('uiautomator dump --windows /sdcard/t.xml')
        text = adb('exec-out', 'cat', '/sdcard/t.xml')
        if '<node' in text:
            return ET.fromstring(text)
        time.sleep(1)
    return ET.fromstring('<hierarchy/>')


def bounds(n):
    m = re.match(r'\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]', n.get('bounds', ''))
    return tuple(map(int, m.groups())) if m else (0, 0, 0, 0)


def label(n):
    own = n.get('text') or n.get('content-desc')
    if own:
        return own.strip()[:50]
    parts = [c.get('text') or c.get('content-desc') for c in n.iter('node')]
    parts = [p.strip() for p in parts if p and p.strip()]
    if parts:
        return ' | '.join(parts[:3])[:50]
    return n.get('class', '?').split('.')[-1]


def controls(tree):
    out, seen = [], {}
    for n in tree.iter('node'):
        if n.get('package') != PKG:
            continue
        edit = n.get('class', '').endswith('EditText')
        if n.get('clickable') != 'true' and not edit:
            continue
        x1, y1, x2, y2 = bounds(n)
        if x2 - x1 < 8 or y2 - y1 < 8 or (x2 - x1) * (y2 - y1) > 0.5 * W * H:
            continue
        name = label(n)
        seen[name] = seen.get(name, 0) + 1
        out.append({'key': f'{name} #{seen[name]}', 'label': name, 'x': (x1 + x2) // 2, 'y': (y1 + y2) // 2,
                    'w': x2 - x1, 'h': y2 - y1, 'enabled': n.get('enabled') == 'true', 'edit': edit,
                    'chosen': n.get('selected') == 'true' or n.get('checked') == 'true'})
    return out


def texts(tree):
    return [n.get('text') for n in tree.iter('node') if n.get('text')]


def find(tree, text, pkg=PKG):
    want = text.lower()
    for n in tree.iter('node'):
        if pkg and n.get('package') != pkg:
            continue
        for v in (n.get('text'), n.get('content-desc')):
            if v and v.strip().lower() == want:
                return n
    return None


def tap(x, y):
    sh(f'input tap {x} {y}')


def tap_text(text, wait=1.5):
    n = find(dump(), text)
    if n is None:
        return False
    x1, y1, x2, y2 = bounds(n)
    tap((x1 + x2) // 2, (y1 + y2) // 2)
    time.sleep(wait)
    return True


def alive():
    return bool(sh(f'pidof {PKG}').strip())


def quit_all():
    sh('input keyevent KEYCODE_HOME')
    sh(f'am force-stop {PKG}')
    for other in ('com.android.documentsui', 'com.google.android.documentsui', 'com.google.android.providers.media.module', 'com.android.settings'):
        sh(f'am force-stop {other}')


def goto(route, scrolls=0):
    quit_all()
    sh(f"am start -W -a android.intent.action.VIEW -d 'paishe://{route}' {PKG}")
    time.sleep(3.5)
    for _ in range(scrolls):
        sh(f'input swipe {W // 2} {int(H * 0.72)} {W // 2} {int(H * 0.3)} 400')
        time.sleep(1)


def sms(sender, body):
    adb('emu', 'sms', 'send', sender, body)
    time.sleep(3)


RESULTS = []  # (where, control, outcome)


def note(where, what, outcome):
    RESULTS.append((where, what, outcome))
    print(f'RESULT | {where} | {what} | {outcome}', flush=True)


def crash_report():
    print(adb('logcat', '-d', '-b', 'crash')[-4000:])
    lines = [l for l in adb('logcat', '-d', '-b', 'main,system,events').splitlines()
             if re.search(r'am_crash|am_proc_died|am_kill|Fatal signal|has died|ANR in|lowmemorykiller|FATAL', l)
             and ('paishe' in l.lower() or 'Fatal' in l or 'FATAL' in l)]
    print('\n'.join(lines[-20:]), flush=True)


def try_tap(where, ctl):
    now = next((c for c in controls(dump()) if c['key'] == ctl['key']), None)
    if now is None:
        note(where, ctl['key'], 'ok (not on screen any more, the screen changed)')
        return True
    ctl = now
    if not alive():
        note(where, ctl['key'], 'APP NOT RUNNING before the tap')
        crash_report()
        return True
    adb('logcat', '-b', 'all', '-c')
    before = raw()
    tap(ctl['x'], ctl['y'])
    time.sleep(1.2)
    ok = changed(before, raw())
    if not ok:
        time.sleep(2)
        ok = changed(before, raw())
    if not alive():
        time.sleep(2)
    if not alive():
        note(where, ctl['key'], 'CRASH')
        crash_report()
        return True
    if ok:
        note(where, ctl['key'], 'ok')
    elif ctl['chosen'] or not ctl['enabled']:
        note(where, ctl['key'], 'ok (already chosen or switched off)')
    else:
        note(where, ctl['key'], f'DEAD at {ctl["x"]},{ctl["y"]} size {ctl["w"]}x{ctl["h"]}')
    return ok


def crawl(where, reset, max_scrolls=3):
    done = set()
    dead_shot = False
    for page in range(max_scrolls + 1):
        reset(page)
        first = raw()
        todo = [c for c in controls(dump()) if c['key'] not in done]
        if page == 0:
            png(f'screen-{where}')
        dirty = False
        for c in todo:
            done.add(c['key'])
            if dirty:
                reset(page)
            if try_tap(where, c):
                dirty = True
            else:
                dirty = c['edit']
                if not dead_shot:
                    png(f'dead-{where}')
                    dead_shot = True
        reset(page)
        here = raw()
        if page > 0 and not changed(first, here):
            break
        sh(f'input swipe {W // 2} {int(H * 0.72)} {W // 2} {int(H * 0.3)} 400')
        time.sleep(1)
        if not changed(here, raw()):
            break
    print(f'INFO | {where}: {len(done)} controls tapped', flush=True)


# ---------------- keyboard ----------------
def edits(tree):
    return [n for n in tree.iter('node') if n.get('package') == PKG and n.get('class', '').endswith('EditText')]


def scroll_up():
    sh(f'input swipe {W // 2} {int(H * 0.45)} {W // 2} {int(H * 0.15)} 300')
    time.sleep(1)


def keyboard_checks(route, opener=None, buttons=()):
    """Every text box: does the keyboard open, can you see what you type, can you still reach the button."""
    where = f'keyboard {route}'
    seen = set()
    for page in range(3):
        def reset():
            goto(route, page)
            if opener:
                tap_text(opener)
        reset()
        found = [(label(n), bounds(n)) for n in edits(dump())]
        for i, (name, (x1, y1, x2, y2)) in enumerate(found):
            key = f'{name}#{i}'
            if key in seen or y2 - y1 < 16:
                continue
            seen.add(key)
            reset()
            tap((x1 + x2) // 2, (y1 + y2) // 2)
            time.sleep(2)
            top, shown = keyboard_top()
            if not shown or top is None:
                note(where, name, 'NO KEYBOARD')
                continue
            focused = next((n for n in edits(dump()) if n.get('focused') == 'true'), None)
            if focused is None:
                note(where, name, 'FIELD HIDDEN once the keyboard opened')
                png(f'kb-{route.replace("/", "-")}-{len(seen)}')
            else:
                fy1, fy2 = bounds(focused)[1], bounds(focused)[3]
                if fy2 > top + 4 or fy2 - fy1 < 16:
                    note(where, name, f'FIELD UNDER KEYBOARD (field bottom {fy2}, keyboard top {top})')
                    png(f'kb-{route.replace("/", "-")}-{len(seen)}')
                else:
                    note(where, name, 'ok')
    if buttons:
        goto(route)
        if opener:
            tap_text(opener)
        first = next(iter(edits(dump())), None)
        if first is None:
            return
        x1, y1, x2, y2 = bounds(first)
        tap((x1 + x2) // 2, (y1 + y2) // 2)
        time.sleep(2)
        top = keyboard_top()[0]
        for _ in range(6):
            scroll_up()
        tree = dump()
        for b in buttons:
            n = find(tree, b)
            if n is None or (top is not None and bounds(n)[3] > top + 4):
                note(where, f'button {b}', 'CANNOT REACH while typing')
                png(f'kb-{route.replace("/", "-")}-button')
            else:
                note(where, f'button {b}', 'ok')


KEYBOARD_SCREENS = [
    ('tx/new', None, ()), ('tx/1', None, ('Save changes',)), ('ai-paste', None, ('Read reply',)),
    ('own-names', None, ('Add name',)), ('categories', None, ()), ('transactions', 'Filters', ()),
    ('insights', 'Dates…', ()), ('backup', None, ()), ('name-categories', None, ()),
]


# ---------------- popup ----------------
def open_popup(tx_id=2):
    quit_all()
    sh(f"am start -W -a android.intent.action.VIEW -d 'paishe://' {PKG}")
    time.sleep(2.5)
    sh('input keyevent KEYCODE_HOME')
    time.sleep(1)
    sh(f'am broadcast -a expo.modules.paishenative.ANSWER -n {PKG}/expo.modules.paishenative.receivers.ActionReceiver --el tx_id {tx_id}')
    time.sleep(2.5)


def keyboard_top():
    # the keyboard's window covers the whole screen: its top is the top of its highest key or button
    ys = [bounds(n)[1] for n in dump().iter('node')
          if 'inputmethod' in n.get('package', '') and (n.get('text') or n.get('content-desc'))
          and 0 < bounds(n)[3] - bounds(n)[1] < H * 0.2 and bounds(n)[1] > H * 0.3]
    shown = 'mInputShown=true' in sh('dumpsys input_method')
    return (min(ys) if ys else None), shown


def popup_fits(step):
    """Are Save and Later on screen, and above the keyboard?"""
    tree = dump()
    top, shown = keyboard_top()
    for name in ('Save', 'Later'):
        n = find(tree, name)
        if n is None:
            note('popup-fit', f'{step}: {name}', 'NOT ON SCREEN')
            continue
        x1, y1, x2, y2 = bounds(n)
        covered = shown and top is not None and y2 > top
        note('popup-fit', f'{step}: {name}', f'COVERED BY KEYBOARD (button bottom {y2}, keyboard top {top})' if covered or y2 - y1 < 60 else 'ok')


def popup_checks():
    open_popup()
    png('popup')
    if find(dump(), 'Save') is None:
        note('popup', 'open', 'DID NOT SHOW')
        return
    popup_fits('just opened')
    crawl('popup', lambda page: open_popup(), max_scrolls=0)

    # the popup scrolls inside: tap what is below the fold too
    open_popup()
    sh(f'input swipe {W // 2} {int(H * 0.75)} {W // 2} {int(H * 0.45)} 400')
    time.sleep(1)
    png('popup-scrolled')

    open_popup()
    n = find(dump(), 'Amount') or next((x for x in dump().iter('node') if x.get('class', '').endswith('EditText') and x.get('package') == PKG), None)
    if n is None:
        note('popup', 'amount field', 'MISSING')
    else:
        x1, y1, x2, y2 = bounds(n)
        tap((x1 + x2) // 2, (y1 + y2) // 2)
        time.sleep(2.5)
        note('popup', 'amount opens keyboard', 'ok' if keyboard_top()[1] else 'NO KEYBOARD')
        png('popup-keyboard')
        popup_fits('typing amount')

    open_popup()
    if tap_text('Edit amount', 2.5):
        note('popup', 'pencil opens keyboard', 'ok' if keyboard_top()[1] else 'NO KEYBOARD')
        popup_fits('typing amount with the pencil')

    # typing in the popup: the box being typed in must be visible above the keyboard
    for link, hint in (('Add note', 'Note (optional)'), ('Split with friends', 'Friend name')):
        open_popup()
        if not tap_text(link):
            continue
        time.sleep(2)
        if link != 'Add note':
            n = find(dump(), hint)
            if n is None:
                note('popup', f'{hint} box', 'NOT ON SCREEN after ' + link)
                continue
            x1, y1, x2, y2 = bounds(n)
            tap((x1 + x2) // 2, (y1 + y2) // 2)
            time.sleep(2.5)
        top, shown = keyboard_top()
        sh('input text Bus')
        time.sleep(1)
        box = next((n for n in edits(dump()) if 'Bus' in (n.get('text') or '')), None)
        if not shown:
            note('popup', f'{hint} box', 'NO KEYBOARD')
        elif box is None or (top is not None and bounds(box)[3] > top + 4) or bounds(box)[3] - bounds(box)[1] < 16:
            note('popup', f'{hint} box', 'TYPING WHERE YOU CANNOT SEE IT')
        else:
            note('popup', f'{hint} box', 'ok')
        png(f'popup-typing-{link.split()[0].lower()}')
        popup_fits(f'typing after {link}')

    for link, shot in (('Split with friends', 'popup-split'), ('Add note', 'popup-note')):
        open_popup()
        if not tap_text(link):
            sh(f'input swipe {W // 2} {int(H * 0.75)} {W // 2} {int(H * 0.45)} 400')
            time.sleep(1)
            if not tap_text(link):
                note('popup', link, 'NOT FOUND')
                continue
        time.sleep(1.5)
        png(shot)
        popup_fits(link)


def saved_as_done(tx_id):
    return f'saved #{tx_id} as DONE' in adb('logcat', '-d', '-s', 'PaishePopup:I')


def flows():
    """The things he does every day, end to end."""
    # a notification opens the payment straight away: there must be a way back, and Save must leave it
    goto('tx/1')
    for name in ('Need', 'Food'):
        tap_text(name) or tap_text(name.upper())
    for _ in range(4):
        if tap_text('Save changes', 3):
            break
        sh(f'input swipe {W // 2} {int(H * 0.72)} {W // 2} {int(H * 0.3)} 400')
        time.sleep(1)
    note('flow', 'Save changes from a notification returns Home', 'ok' if find(dump(), 'Copy for AI') is not None else f'STAYED: {texts(dump())[:8]}')
    goto('tx/1')
    sh('input keyevent 4')
    time.sleep(2)
    note('flow', 'back from a notification screen returns Home', 'ok' if find(dump(), 'Copy for AI') is not None else 'LEFT THE APP')

    open_popup()
    adb('logcat', '-c')
    a, b, c = tap_text('Need'), tap_text('Food'), tap_text('Save', 3)
    note('flow', 'popup Need + Food + Save', 'ok' if a and b and c and saved_as_done(2) else f'FAILED (found need={a} food={b} save={c})')

    goto('tx/new')
    edits = [n for n in dump().iter('node') if n.get('class', '').endswith('EditText')]
    if not edits:
        note('flow', 'cash add', 'no inputs found')
        return
    x1, y1, x2, y2 = bounds(edits[0])
    tap((x1 + x2) // 2, (y1 + y2) // 2)
    time.sleep(1)
    sh('input text 77')
    if keyboard_top()[1]:
        sh('input keyevent 4')
    time.sleep(1)
    a = tap_text('Need') or tap_text('NEED')
    b = tap_text('Food')
    for _ in range(4):
        if tap_text('Add to passbook', 3) or tap_text('Add payment', 3):
            break
        sh(f'input swipe {W // 2} {int(H * 0.72)} {W // 2} {int(H * 0.3)} 400')
        time.sleep(1)
    goto('transactions')
    png('after-cash-add')
    listed = any('77' in t for t in texts(dump()))
    note('flow', 'cash add shows in Transactions', 'ok' if listed else f'FAILED (need={a} food={b})')

    goto('')
    for tab, expect in (('Transactions', 'payments'), ('AI Reports', 'Paste AI reply'), ('Settings', 'Setup checklist'), ('Home', 'Copy for AI')):
        n = find(dump(), tab)
        if n is None:
            # the tab label is drawn by us: fall back to its spot in the bar
            note('flow', f'tab {tab}', 'label not in dump')
            continue
        x1, y1, x2, y2 = bounds(n)
        tap((x1 + x2) // 2, (y1 + y2) // 2)
        time.sleep(2)
        note('flow', f'tab {tab}', 'ok' if any(expect.lower() in t.lower() for t in texts(dump())) else 'DID NOT OPEN')

    goto('')
    tap_text('Insights', 2.5)
    note('flow', 'Home > Insights', 'ok' if find(dump(), 'By category') is not None else 'DID NOT OPEN')
    sh('input keyevent 4')
    time.sleep(2)
    note('flow', 'back from Insights', 'ok' if find(dump(), 'Copy for AI') is not None else 'DID NOT RETURN')


# ---------------- run ----------------
adb('root')
adb('wait-for-device')
time.sleep(3)
sh(f'wm size {W}x{H}')
sh('wm density 320')
sh(f'settings put system font_scale {FONT}')
sh(f'cmd uimode night {"yes" if NIGHT else "no"}')
sh('settings put secure show_ime_with_hard_keyboard 1')
if NAV3:
    sh('cmd overlay enable com.android.internal.systemui.navbar.threebutton')
    time.sleep(3)


def set_up(apk):
    adb('install', '-r', '-g', apk, check=True, timeout=300)
    for p in ('RECEIVE_SMS', 'POST_NOTIFICATIONS'):
        sh(f'pm grant {PKG} android.permission.{p}')
    sh(f'appops set {PKG} SYSTEM_ALERT_WINDOW allow')
    sh(f'dumpsys deviceidle whitelist +{PKG}')
    sh(f'monkey -p {PKG} -c android.intent.category.LAUNCHER 1')
    time.sleep(12)


set_up(OLD or APK)

# nothing saved yet: every screen must still open
for r in ROUTES:
    if r == 'tx/1':
        continue
    goto(r)
    png(f'empty-{(r or "home").replace("/", "-")}')
    note('empty', r or 'home', 'ok' if alive() and texts(dump()) else 'BLANK OR CRASHED')

sh('input keyevent KEYCODE_HOME')
sms('5556', 'Dear UPI user A/C X1111 debited by 45.00 on date 21Dec26 trf to SnackBox Refno 000111222274 If not u? call-1800111109 for other services-18001234-SBI.')
sms('5557', 'ICICI Bank Acct XX222 debited for Rs 1,25,000.50 on 20-Dec-26; SHRI MAHALAXMI SUPER MARKET AND GENERAL STORES PRIVATE LIMITED credited. UPI:999000111039. Call 18002662 for dispute. SMS BLOCK 222 to 9215676766.')
time.sleep(3)

if OLD:
    # answer one payment in the old app, then install the new one over it
    open_popup(1)
    tap_text('Need'), tap_text('Food'), tap_text('Save', 3)
    quit_all()
    set_up(APK)
    goto('transactions')
    png('after-upgrade')
    seen = texts(dump())
    kept = any('SnackBox' in t for t in seen) and any('Food' in t for t in seen) and any('MAHALAXMI' in t for t in seen)
    note('upgrade', 'old payments and answers still there', 'ok' if alive() and kept else f'LOST: {seen[:30]}')
    sms('5556', 'Dear UPI user A/C X1111 debited by 12.00 on date 22Dec26 trf to ChaiPoint Refno 000111222999 If not u? call-1800111109 for other services-18001234-SBI.')
    goto('transactions')
    note('upgrade', 'new SMS is still caught after the update', 'ok' if any('ChaiPoint' in t for t in texts(dump())) else 'NOT CAUGHT')

# popup over another app: it must close and leave that app in front
quit_all()  # empties the popup queue, so only the one asked for shows
sh(f"am start -W -a android.intent.action.VIEW -d 'paishe://' {PKG}")
time.sleep(2.5)
sh('input keyevent KEYCODE_HOME')
sh('am start -W -a android.intent.action.DIAL')  # not Settings: Android hides overlays there
time.sleep(3)
sh(f'am broadcast -a expo.modules.paishenative.ANSWER -n {PKG}/expo.modules.paishenative.receivers.ActionReceiver --el tx_id 2')
time.sleep(2.5)
png('popup-over-settings')
shown = find(dump(), 'Save') is not None
tap_text('Later', 2)
front = sh('dumpsys activity activities | grep -m1 ResumedActivity')
note('popup-over-app', 'Later closes it and the app below stays', 'ok' if shown and find(dump(), 'Later') is None and 'dialer' in front.lower() else f'FAILED (shown={shown}, front={front.strip()})')

steps = [('popup', popup_checks)] + [(f'keyboard {r}', lambda r=r, o=o, b=b: keyboard_checks(r, o, b)) for r, o, b in KEYBOARD_SCREENS] + [(r or 'home', lambda r=r: crawl((r or 'home').replace('/', '-'), lambda page, r=r: goto(r, page))) for r in ROUTES] + [('flows', flows)]
start = time.time()
for name, step in steps:
    try:
        print(f'INFO | --- {name} ({int(time.time() - start)}s)', flush=True)
        step()
    except Exception as e:  # keep going: one broken screen must not hide the rest
        note(name, 'step', f'ERROR {e!r}')

print('======== SUMMARY ========')
bad = [r for r in RESULTS if not r[2].startswith('ok')]
print(f'{len(RESULTS)} checks, {len(bad)} not ok')
for where, what, outcome in bad:
    print(f'SUMMARY | {where} | {what} | {outcome}')
log = adb('logcat', '-d', '-s', 'AndroidRuntime:E', 'ReactNativeJS:E', 'ReactNativeJS:W', 'PaishePopup:E')
print('---- errors in log ----')
print(log[-4000:])
