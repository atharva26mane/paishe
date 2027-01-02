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
- **ICICI "…; NAME credited"** = the payee was credited, so the payment is a DEBIT. The type comes from the verb attached to *my* account first ("Acct XX222 debited"), then from "credited to your A/c" style, then from app wording, then the earliest past-tense word.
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

## v0.6.0: scan old messages
- **READ_SMS** is asked only when you tap "Scan old messages" (optional item 6 in the setup checklist). Live detection doesn't need it.
- **Personal chats** = messages whose sender is a phone number (10+ digits). Banks send from names like VM-SBIUPI. These are never parsed or stored, not even in Unrecognized.
- **Same SMS** = same sender + same time + same text (hashed into `scanned_sms`). A rescan skips every SMS it has seen, so it never adds twice.
- **Already in Paishe**: the live duplicate rules (same ref + type, or SMS vs app alert within 3 minutes), plus "the live receiver saved this very SMS" (same text, amount and type within 36 hours). Matched payments are never changed.
- **Two SMS for one payment inside the scan** (same ref + type) become one payment; the second text is added to its original message.
- **Failed + reversed**: a refund with the same ref and amount as a payment marks both "left out of totals" (Home, Insights, preview).
- **Self transfer**: a name in "My own names" gets the Self transfer / Card bill category on import (left out of totals).
- **Status IMPORTED**: never reminded, never in Pending. Editing an imported payment keeps it Imported until it has its answers, then it is Done.
- **Hand edits**: every save from the popup or edit screen marks the payment as edited by hand. Undo keeps those; category rules don't overwrite a category you picked (or one the AI reply set).
- **Resume**: each batch of 200 messages is saved together with the scan position in one database transaction. A background job (no notification) restarts the scan if Android stops it; opening the app, a new SMS or a phone restart also continue it.
- **Backup before import**: a copy of the database in Paishe's private folder (`files/backups`, last 3 kept). Never leaves the phone.
- **Name key** = the cleaned name in lower case. "SWIGGY" and "Swiggy" are the same name; "Swiggy Ltd" is not until you join it.
- **Unrecognized formats**: numbers and UPI IDs are blanked and unknown words become "*", so messages that differ only in amounts, names or dates share one format. A fix says which number is the amount and the type; "Not payments" ignores the format from then on.
- **Schema 2**: the transactions table is rebuilt once (SQLite can't change a CHECK) to allow IMPORTED; all rows and ids are copied as they are.

## v0.6.1
- **Personal chats, live too** (his answer, Dec 22): an SMS whose sender is a phone number (10+ digits) is skipped by live detection as well, not saved, not shown, not put in Unrecognized. Only SMS: UPI app alerts are unchanged.

## Statement import (PhonePe / Google Pay)
- Own native module **PaisheStatement** (`statement/` package) so it doesn't share files with the SMS history scan.
- Two ways in: Settings → Import statement, and Android Share → Paishe (intent filter for PDF, CSV, Excel). A shared file is copied into the app's private cache at once (the share's read permission doesn't last) and deleted after Import or Cancel, or when the screen closes.
- **PDF** is read with PdfBox-Android (offline, no INTERNET). **Excel** (.xlsx) and **CSV** are read with plain Java. Old .xls and password-locked Excel files can't be read; the screen says so in plain words.
- **Passwords** are used once, in memory, to open the file. Never saved to the database, settings, logs or anywhere else; the field is cleared after every try.
- **Duplicates** (`StatementMatch`): UTR / ref first, then the app's transaction id. A match only fills details that are missing (a better name than a UPI id or "Unknown", the ref, the account, the transaction id) and never a field edited by hand. Money in matches money in (a "received" in the file can be a refund in Paishe), money out matches money out, so a refund that keeps the payment's ref never merges with the payment. Without a ref: same amount + direction within 3 minutes (same day when the file has no time) = **Possible duplicate**, which he decides. Failed payments are left out. A line repeated inside one file counts once.
- **File layouts are not guessed**: the PhonePe and Google Pay readers are written from his samples (Dec 2026). Test files in the repo are made up. Google Pay has no DEBIT/CREDIT column, so a line that isn't "Paid to" / "Sent to" / "Received from" goes to "not understood" instead of being guessed.
- **Saved as IMPORTED** (schema 3), source `STATEMENT`, never Pending, never reminded, no popup or notification. Names use the SMS scan's cleaning, name key, joins and "category once per name" rules; "My own names" make it a Self transfer. Need/Want stays blank.
- **Bank**: Google Pay names the bank ("State Bank of India" → SBI). PhonePe only shows the account's last digits, so the bank already known for that account is used, else "PhonePe".
- **Own tables** `statement_imports` and `statement_fills` (not the SMS scan's `imports`), so the scan's one-time offer and its "Past imports" list stay about SMS. A payment added by a statement has `stmt_import_id`; details filled into a payment that was already there are written to `statement_fills`, and **Undo** removes the added payments (except ones edited by hand) and puts the filled details back unless they were changed since.
- **Possible duplicates** are added but not counted, and wait in Needs review (Jan 2; before, they were skipped unless he tapped Add).
- **Backup**: the SMS scan's local backup (`files/backups`) is made before every statement import.

## v0.8.0: "Passbook" look
- He picked design A from the design options (Dec 24). Cool paper, ink blue, ruled lines, IBM Plex Sans with Plex Mono for figures, on every screen and the popup.
- **Fonts** (SIL OFL) live once in `modules/paishe-native/android/src/main/assets/fonts`, so React Native and the Kotlin popup load the same files. In JS pick a weight by `fontFamily` (`Fonts` in `theme.tsx`), never `fontWeight`.
- **Dark theme** is a dark version of the same look; the drawn design is the Light one.
- **Popup**: all categories in a three-column grid; Need / Want stamps sit above it. Type is behind "Debit ▾", the note behind "Add note".
- **Home**: new "today" table. Insights and Transactions are ledger tables (Insights gained a Share column).


## v0.8.1: taps and typing
- **Keyboard**: Android draws it over the app without resizing anything. The app screens are wrapped in one `KeyboardAvoidingView` (root `_layout.tsx`). The popup is an overlay window, so it shrinks its scrolling part itself while typing (`PopupCard.setTyping`).
- **Popup fields** ask for the keyboard when the finger lifts, never on touch-down (the window moves when it takes focus, which lost the tap).
- **Notifications** open a screen directly, so the router keeps `(tabs)` underneath (`unstable_settings.anchor`).
- **Ledger form rows**: the whole row types into its input; keep inputs at least 48 high.
- **Tap check** (`scripts/tap-check.py`, `tap-check.yml`): push a `tap-check*` branch to tap every control on an Android 16 emulator, with keyboard, large font, dark, three-button bar and update-over-old-version passes. Read the log; it is a list to judge, not a pass / fail.

## Popup, notifications and background (Jan 2)
- **Open popup is never rebuilt from outside.** What changed elsewhere is read in (`PopupCard.refresh`): boxes he left alone follow the payment, what he entered stays, except a field that was edited later in the app. Save checks, in one database transaction, that the payment is still as the popup read it; otherwise it says so and saves nothing.
- **Popup closes only after the save is stored.** A failed save stays open with the reason.
- **Auto-hide** counts 60 s he could see it (not while the screen is off or locked).
- **A card that just appeared ignores Save / Later for 0.6 s**, so a double tap can't answer the next payment.
- **"Same payment?"** sits at the top of the open card. It ignores taps for its first 0.6 s, because it pushes the other buttons down. "Decide later" hides it there until the app restarts; it stays in Needs review. "Different payments" answered in the popup puts the second payment in the popup queue.
- **"Answer"** on a notification goes through an invisible activity (`AnswerActivity`): Android only lets a notification open the app that way. Without "Display over other apps" it opens the payment in the app.
- **Notifications carry what they are about** (kind + the payment's creation time), so `Notifier.tidy` can correct or remove them after any change, also after a restore that reuses numbers.
- **Reminder** is marked as sent only when it could be shown; with notifications blocked it is tried again every hour.
- Anything that changes payments must end with `Pipeline.afterChange` (from JS: `refresh`).

## Screens, totals and backup (Jan 2)
- **One rule for totals**: `src/lib/totals.ts`. Home, Transactions, Insights, day headings and Copy for AI all add up rows of the `payments` view with it, so they can't differ. `held=1` is never counted and is shown as "₹X under review" beside the total; a held payment that is left out anyway (self transfer, reversed) is not in that figure. A Jest test fails if a screen reads the `transactions` table directly or puts a limit on a payment list.
- **"This month"** is the whole calendar month on every screen (Insights used to end today), and is worked out again each time a screen loads.
- **Needs review** (`paishe://review`): possible repeats, flags, unclear messages, missing names, and the joins with Undo. The count on Home is the sum of the first four; "Decide later" only hides a question until the screen is opened again. It replaces the "Unclear SMS" box.
- **Undo of a join** asks what he means: "They are two payments" (remembered, never asked again) or "Ask me again". A join made by ref number only offers the first: there was no question to go back to.
- **Missing name** is worked out from the payment, not stored. "Leave blank" is remembered as a closed `NO_NAME` flag. Cash entries, reversed payments and ones still under review are not asked about.
- **Unclear messages**: amount and money in/out start empty. The likely number is offered as a button, never filled in.
- **Edit screen** follows the payment: boxes he didn't touch take what another alert filled in, what he typed stays (`src/lib/form.ts`, checked again just before saving). Date and time not touched = the exact time, seconds included.
- **A category that is left out of totals can't be deleted**, only renamed: deleting it would turn old transfers into spending.
- **Joined names keep the category rule** one of them had (the newest, if several). The chosen name's own rule wins.
- **Restore** (`history/Restore.kt`, `backup/RestoreRunner.kt`): the backup is put into an empty database in memory, of the backup's own version, and brought up to date by the same migration an app update runs. Only if that works does it replace the data, in one transaction. So an old backup gets its alerts, joins and questions natively, and a damaged file changes nothing.
- **Before every restore** the present data is copied to `files/backups/before-restore-*.db` (last 2 kept). If the copy can't be made, the restore is refused. Copy and restore are one transaction, so nothing saved meanwhile is in neither; a restore that fails leaves no copy behind, and an empty or incomplete copy is never put back. Backup screen → "Go back to before it".
- **After a restore**: numbers already used are never given to a new payment; category changes from an AI reply to an older copy are left out; an unfinished SMS scan is cancelled; the fingerprint lock stays on if it was on (a backup can switch it on, not off).
- **Backup file** is read at one moment in time, and now also holds every alert, answer and join, and the highest used numbers. It is not encrypted; the screen says so.
- **Copy for AI** marks every line that is in no total and gives Paishe's own totals. Clipboard text is marked sensitive.
- **Alert log export** is a text file saved to a folder he picks, the same way as the backup. Names, account digits and refs are hidden; amounts and times are not.
- **Lock**: hidden in the recent-apps list while on (own screenshots still work on Android 13+). If the setting can't be read it stays locked. If the phone has no screen lock left, the lock screen says so and offers to turn Paishe's lock off: whoever removed the phone's lock needed its PIN.
- **Statement files**: only files in Paishe's own statement folder are opened, whatever path a link gives; a share must be a `content://` link from another app. Copies left by a killed app are deleted at the next start. An Excel file may unpack to 50 MB at most.
- **Setup** ticks notification access only while Android has the reader connected. Home warns if it is still off 15 seconds after the app started.
- **Samples and tests** use invented accounts (1111, 222), refs and names only.

## v0.9.1 (Jan 2)
- **Whose account got the money**: after "sent / paid to X", an account called theirs (his, her, "X's", the receiver's) means money out. An account called mine means money in. One that is called neither goes to Unclear messages, unless the message says "you sent" or "from your account". The other person's account number is never kept as his.
- **Refs are compared without the zeros they start with** (`Refs.key`), everywhere: alerts, questions, joins and undo, reversals, statements, and the upgrade of old data. They are stored and shown as written. Joining still needs the same amount and type, and accounts that don't disagree. Payments 0.9.0 already saved twice for this reason are not joined afterwards.
- **A taught format keeps the bank ref** the message names. With two different refs in it none is kept, because nothing else in the message was understood.
- **Overlapping statements**: a line another import already brought in is stored once, and the later import notes in `statement_fills` (field `also_seen`, new_value = the alert's id) that it has it too. Undo hands the line and its payment to such an import instead of removing them. No schema change; a list of who saw it, not a second alert, so nothing is counted or listed twice. Imports made before 0.9.1 have no such note: importing the file again adds it.

## Paishe Updater app (Jan 2)
- **Separate app in `updater/`** (`com.paishe.updater`), plain Kotlin and Android views, no libraries. Paishe keeps no INTERNET permission; the Updater has only INTERNET, network state, install, notifications, boot and Paishe's signature-level status permission. It never reads Paishe data.
- **All rules in `updater/.../logic/`** with no Android classes, tested on the JVM by `updater/logic-test-harness` (same files, no copies), including a local HTTP server for cut, oversize, wrong hash, bad redirects, timeout and no internet.
- **The e2e feed folder lives in `src/e2e`**, a source set only the e2e build type compiles, so release APKs contain no way to change where updates come from.
- **Installs only on his tap**; the daily job only reads latest.json and notifies once per new versionCode. Errors are shown in plain words with a stable code for CI.
- **Needs Android 9+ to update** (signing certificates). With v3.1 key rotation, Android 9-12 sees the old debug key as Paishe's signer, so the Updater refuses Paishe updates there as "different key"; Android 13+ (his S23 on 16) is fine.

## Updates, Paishe side (0.10.0)
- **Paishe still never goes online.** Updates come through the separate **Paishe Updater** app (`com.paishe.updater`, same key). Settings → Updates shows the installed version ("Paishe 0.10.0 (1000)", read from Android) and **Check for update**, which starts the Updater's `CHECK_NOW` action with no extras or data. Without the Updater it opens the latest GitHub release page in the browser (`ACTION_VIEW`, needs no permission) and says so in one line.
- **Busy** (`core/Busy.kt`, in memory, this process only): the popup window on screen, an SMS scan running (the scan thread, Import, Undo, the after-update check), a statement import or its Undo, a restore or "Go back". All are native, marked with try/finally, so a failure can't leave Paishe "busy". No JS begin/end calls: nothing that writes runs in JS, and a JS reload could leave a counter stuck.
- **Check for update** refuses while busy ("Paishe is busy with an SMS scan. Try again when it finishes."), asks again right before opening the Updater, and first offers **Back up first** (opens Backup with a short note) or **Continue without backup**.
- **UpdateStatusProvider** (`com.paishe.app.updatestatus`) tells the Updater only busy + reason, behind the signature permission `com.paishe.app.permission.UPDATE_STATUS` (declared by both apps) and its own `checkCallingPermission` in `call()`. Everything else returns nothing.
- **What's new** (`src/app/whats-new.tsx`, notes in `src/lib/whatsNew.ts`) shows once on the first start after an update: the version that ran last is kept in Android's app preferences (not in the database, so a restore can't change it). Nothing stored = fresh install, unless Android says the app was updated since it was installed (0.9.1 and older stored nothing). The version is stored as soon as it is decided, so it shows once.
- **SMS missed during the update**: What's new runs the normal SMS scan + import (`HistoryStore.catchUp`) from the last SMS Paishe handled, or the update time if that is earlier, minus 30 minutes, at most 7 days back. The scan's usual rules keep out what Paishe already has (same SMS seen before, the live receiver's copy, same ref), so the overlap adds nothing twice. Found payments are saved as **Imported** (no popup) in one import with Undo in Past imports; nothing new = nothing saved and no empty import listed. It needs "Read old SMS"; without it the screen says so and offers the permission. An old-messages scan that is open is never touched: the check says so, and can be run again (Check again) once that scan is imported or cancelled. No local database copy is made first (that would rotate out an older "before-import" copy); Undo is the way back.
- What's new also lists SMS, Read old SMS, notification access and Display over other apps, live, with a button for each.

## Google backup off (0.10.0)
- He asked on Jan 2 2027 that his data stays only on his phone: `plugins/withNoBackup.js` sets allowBackup=false,
  fullBackupContent=false and data extraction rules that exclude everything from cloud backup and device transfer.
  Paishe's own Backup screen (a file he picks) is unchanged. CI checks the manifest; the Android 16 test checks the flag.
