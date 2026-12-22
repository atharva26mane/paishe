# Paishe decisions

Small choices made while building, so nothing is a surprise later.

## Phase 1
- **App id** `com.paishe.app`. Never change it (a new id = a new app, data not carried over).
- **One SQLite engine.** The DB file is `filesDir/SQLite/paishe.db` (WAL), schema version in `PRAGMA user_version`, migrations run natively in `PaisheDb.kt` on first open. JS does **not** open the file with expo-sqlite: it calls `dbQuery` / `dbRun` / `dbBatch` on the native module. Reason: expo-sqlite ships its own SQLite copy; two copies inside one app process can't lock each other, so the popup saving while a screen saves could corrupt the file. Same file, same schema, one engine.
- **Money is stored in paise** (integers), never floats.
- **Manifest entries** (SMS receiver, boot receiver, etc.) live in the native module's own `AndroidManifest.xml`, which Android merges into the app automatically. A small config plugin (`plugins/withReleaseSigning.js`) only handles release signing.
- **No INTERNET**: `android.blockedPermissions` + a CI step that reads the final APK with `aapt2 dump permissions` and fails if INTERNET is there.
- **Cashback** is saved as a CREDIT with the "Cashback" source suggested.
- **ATM withdrawals** are a DEBIT, counted as spent (his answer), with the new starter category **"Cash withdrawal"** preselected.
- **"Self transfer / Card bill"** exists as a debit category *and* a credit source, and is left out of Spent / Earned / Kept (his answer). If the payee matches one of "My own names", the popup suggests it.
- **Duplicates**: same UPI ref + same type = same payment. Same type + same amount within ±3 minutes = same payment **only if one came from SMS and the other from an app notification** and they don't carry two different refs. Two SMS for the same amount a minute apart stay two payments (two teas are two teas). An identical message seen again within 24 h is ignored.
- **A refund keeps the original ref** (e.g. ICICI reversal), so the ref rule also needs the same type.
- **ICICI "…; NAME credited"** = the payee was credited, so the payment is a DEBIT. The type comes from the verb attached to *my* account first ("Acct XX497 debited"), then from "credited to your A/c" style, then from app wording, then the earliest past-tense word.
- **Amounts without Rs/INR/₹** (SBI "debited by 45.00") are read only right after debited/credited/… and must look like money (decimals, commas, or ≤ 6 digits), so phone numbers and refs are never amounts. Balance / available limit amounts are never the payment amount.
- **Unrecognized**: money-looking but unclear messages go to the Unrecognized list. For app notifications only if they talk about a payment (paid/sent/received/…), so app adverts don't fill the list.
- **Popup**: native overlay at the bottom of the screen. It doesn't take keyboard focus until you tap a text field; then it moves to the top (above the keyboard) and gets focus. Back / Save / Later give focus back. Untouched for 60 s = Later (stays Pending).
- **Save rules** (his answer): debit needs category + Need/Want; "Self transfer / Card bill" doesn't need Need/Want. Credit/refund needs a source.
- **Split** with several friends (his answer): equal share for you + each friend, amounts editable, friend amounts you type are kept when you add someone.
- **Money owed both ways** (his answer): splits create "they owe me". "Friend paid back" (credit) settles what they owe, oldest first. "Sent to friend" (debit) can settle what *you* owe. "I owe" entries are added on the Money owed screen.
- **Reminder** uses AlarmManager (fires even if the app was killed), a boot receiver puts it back after a restart. Each pending payment is reminded once, in one summary notification.
- **Signing key**: this build environment can't write GitHub Secrets, so the key is made once by you with `scripts/setup-signing-key.sh` (or `.ps1` on Windows). You keep the file and password; the script uploads them to Secrets. Until then CI signs with the shared debug key and says so in the release notes.
- **Notification "Answer"** shows the popup if "Display over other apps" is allowed, otherwise opens the app on that payment.
- **minSdk 26** (Android 8). His phone is Android 16.

## Phase 4
- The copy adds an **"OPEN MONEY I OWE"** section and the reply format accepts optional **`IOWE|friend|number`** lines, because money owed goes both ways (his answer). OWED stays "owed to me".
- The copy tells the AI to leave "Self transfer / Card bill" out of Spent and Earned (same rule as the app).
- Pasting the copy itself by mistake is caught ("This is Paishe's copy for the AI, not the AI's reply").
- A TX line whose name is a *source* for a debit (or a category for a credit) is a warning, not an "add new" offer.
- Pending transactions that get a category from the AI stay Pending only if Need/Want is still missing (debits). "Self transfer / Card bill" needs no Need/Want.
- Applying saves the report and the ticked category changes in one database transaction. The AI's totals are shown as the AI wrote them; Home always shows Paishe's own totals.

## Phase 5
- **Lock** uses the phone's fingerprint with PIN/pattern fallback (expo-local-authentication), on app open and after 1 minute in the background. Turning it on or off asks for the fingerprint first. The popup over other apps never asks (it must be fast).
- **Backup** is one JSON file (`paishe-backup-YYYY-MM-DD.json`) with every table except the "seen messages" list, plus settings and the schema version, saved in a folder you pick (Storage Access Framework). Import shows N transactions and the date range, asks twice, then replaces everything in one database transaction (if anything fails, nothing changes). Only known columns are read from the file.
- A backup from a newer Paishe (higher schema version) is refused with "update the app first".
- **Theme**: System / Dark / Light, also used by the popup.

## After v0.5.0
- **Google Play Protect block** (seen on his S23 in India): Google blocks browser/file-manager installs of apps that ask for RECEIVE_SMS or notification-listener access. Both are the core of Paishe, so no app change can avoid it without losing detection. Install steps (adb, or pausing Play Protect scanning while installing) are in the setup checklist and README.

## v0.5.2
- Need/Want moved above categories in the popup and the edit form: with 15 category chips it sat below the fold, Save failed silently (the error was at the bottom of the scroll), and payments stayed Pending.
- The popup's error now sits right above Save; the missing field's label turns red.
- The edit screen and manual add now need the same answers as the popup (his rule: category + Need/Want for debits). Pending rows say what is missing.

## Statement import (PhonePe / Google Pay)
- Own native module **PaisheStatement** (`statement/` package) so it doesn't share files with the SMS history scan.
- Two ways in: Settings → Import statement, and Android Share → Paishe (intent filter for PDF, CSV, Excel). A shared file is copied into the app's private cache at once (the share's read permission doesn't last) and deleted after Import or Cancel, or when the screen closes.
- **PDF** is read with PdfBox-Android (offline, no INTERNET). **Excel** (.xlsx) and **CSV** are read with plain Java. Old .xls and password-locked Excel files can't be read; the screen says so in plain words.
- **Passwords** are used once, in memory, to open the file. Never saved to the database, settings, logs or anywhere else; the field is cleared after every try.
- **Duplicates** (`StatementMatch`): UTR / ref first, then the app's transaction id. A match only fills details that are missing (a better name than a UPI id or "Unknown", the ref, the account, the transaction id) and never a field edited by hand. Money in matches money in (a "received" in the file can be a refund in Paishe), money out matches money out, so a refund that keeps the payment's ref never merges with the payment. Without a ref: same amount + direction within 3 minutes (same day when the file has no time) = **Possible duplicate**, which he decides. Failed payments are left out. A line repeated inside one file counts once.
- **File layouts are not guessed**: the PhonePe and Google Pay readers are written from his hidden samples. Test files in the repo are made up.
