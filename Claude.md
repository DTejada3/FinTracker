# Finance Tracker

Finance Tracker runs on [GitHub Pages](https://dtejada3.github.io/FinTracker/home/). Its Google Drive mode stores each person's ledger and receipt files in their own Drive. The Apps Script instructions below apply to the legacy connection and to exporting existing receipt images for migration.

## Enable Google Drive sign-in

1. In the same Google Cloud project, enable the **Google Drive API** and the **Google Sheets API**. Configure the Google Auth Platform consent screen and add the accounts that will test the app to its test audience.
2. Create a **Web application** OAuth client. Add `https://dtejada3.github.io` under **Authorized JavaScript origins**. Copy its public client ID into `webClientId` in [finance-google.json](finance-google.json). The browser requests `https://www.googleapis.com/auth/drive.file` and keeps its short-lived access token in memory. [Google's client setup guide](https://developers.google.com/workspace/guides/create-credentials)
3. For the Android APK, create an **Android** OAuth client in that project for `com.example.financetracker` using the SHA-1 of the certificate that signs the APK. A debug signing certificate and a release signing certificate typically require separate Android clients. Build and install the updated wrapper for native authorization.
4. If the legacy ledger has uploaded photos, deploy the updated [Code.gs](apps-script/Code.gs) to the existing Apps Script deployment first. Its export endpoint reads images from the tracker’s original Drive folder so the migration can copy them into the user's Drive.
5. Set `enabled` to `true` in `finance-google.json` and publish to GitHub Pages. Test with the same Google account in a browser and the APK before using the migration with live records.

### Move an existing ledger

Open the app on a device that still has the legacy connection. Choose **Sign in and migrate** and select the Google account that should own the ledger. The app copies the Sheet and pending device edits, checks the copy, then clears the old connection on that device. Repeat on the other devices using the same account. Keep your original Sheet as a reference while you verify the import.

The app looks for **Financial Tracker Account** and **Finance Tracker Ledger** among the files its Google Drive permission can access. The spreadsheet's `Ledger` tab stores individual changes so simultaneous device writes can be read back without replacing the entire Sheet.

## Set up the legacy Apps Script web app

1. Open the target spreadsheet and choose **Extensions → Apps Script**. Paste [Code.gs](apps-script/Code.gs) into the script file. Create an HTML file named `index` and paste [index.html](apps-script/index.html) into it. If the project already has an HTML file that serves the tracker, update that file.
2. In **Project Settings → Script Properties**, add `API_KEY` with a new, long random value. Set the project time zone to match your spreadsheet. The bundled [manifest](apps-script/appsscript.json) uses `Asia/Manila`.
3. Select `setup` in the Apps Script editor, click **Run**, and authorize the requested Google permissions. Setup registers the bound spreadsheet and creates the tracker tabs. Use a dedicated spreadsheet for a new installation.
4. Choose **Deploy → New deployment → Web app**. Set **Execute as** to **Me** and select **Only myself** for personal use. For an existing deployment, edit it under **Deploy → Manage deployments** and select **New version** to keep its URL.
5. Open the deployed URL ending in `/exec` and enter the access key. Create a test transaction and reload to confirm it syncs.

Receipt images uploaded by the app are stored on Drive and shared with anyone who has the individual image link.

## Reminder emails

Reminders set to **Email** are sent by the `sendReminderEmails` function in [Code.gs](apps-script/Code.gs), which runs every 15 minutes. After you deploy the updated Code.gs, select `installReminderTrigger` in the Apps Script editor and click **Run** once. Running `setup` also installs the trigger. Emails go to the signed-in user's address in managed mode, or to the Sheet owner for a legacy connection. They are sent from the deploying account and count toward its daily MailApp quota. Google Drive mode has no server, so it cannot send email.

Reminders set to **App notification** are shown by the browser while the app is open or running in the background. In the Android app they are phone alarms instead, so they show even when the app is closed (see Android app below). If notifications are blocked or unavailable, the app switches the reminder to email.

## App structure notes

The app is one file, [index.html](apps-script/index.html). GitHub Pages serves it at `/home/`, and the Apps Script web app serves it as well. [sw.js](sw.js) caches it for offline use.

- **Bottom menu:** Home, Records, Reminders, Planned, Debts, Stats, Settings. The tiles share the full width evenly however many there are (`grid-auto-flow:column`), so adding or removing a tab never leaves a gap. The Reminders tab has three sub-tabs: Reminders, Receipts and Notes (the views `reminders`, `receipts` and `notes`).
- **Reminders and notes** are stored as rows in the `Settings` tab, so they sync without a Sheet schema change. Each row's value is JSON.
  - `rem:<id>`: `{ title, note, due, time, repeat, every, before, onDay, channel, active, doneThrough, createdAt, updatedAt }`. `doneThrough` is the last due date marked done: alerts for it and earlier dates are skipped in the app, by the phone alarms and in reminder emails (Code.gs).
  - `note:<id>`: `{ title, type: text | list | table, text, items: [{ t, d }], bullets, table, pinned, createdAt, updatedAt }`.
  - A table note's `table` is flat text: cells are separated by a tab and rows by a line break. Tabs and line breaks typed inside a cell become spaces.
- **Mark as done and Due now:** every reminder that isn't finished has a Mark as done button (`ACT.remdone`), which always asks first (`confirmDlg`). It marks the due date that has come, or else the next one: a one-time reminder moves to Finished, and a repeating one moves on to its next due date. A reminder whose due date has come and isn't marked done (`remPendingDue()`) stays under **Due now** at the top until it is. Due dates before `REM_DONE_BEFORE` (2026-12-19, when this shipped) count as done. Editing keeps `doneThrough` only while the due date and repeat stay the same.
- **Reminders badge:** the Reminders tile in the bottom menu and the Reminders sub-tab show a red count of reminders that are due and not marked done (`remDueCount()`). The bell at the top still opens Planned payments and counts payments that are due.
- **Collapsed cards:** Note and reminder cards start collapsed. The ones a person opens are remembered per device in local storage under the `openCards` key.
- **Note fields:** every note field is a multi-line `textarea.note-ta`. Full views keep line breaks; list rows show notes on one line.
- **Links:** web addresses in text that people type become links through `linkify()`. Only `http://`, `https://` and `www.` addresses count; a `www.` address gets `https://` added, and punctuation at the end stays outside the link. Links open in a new browser tab (`target="_blank" rel="noopener noreferrer"`). They appear in full views only: note bodies, list items, table cells, reminder notes, record and receipt details, and debt payment notes. One-line list rows stay plain text, because tapping the row opens the item.
- **No auto-focus:** screens, sheets, prompts (including the PIN prompts) and forms never focus a text field on their own, so the phone keypad opens only when someone taps a field. The one exception is pressing Enter in a checklist item, which moves to the new item below while the keypad is already open. Focusing buttons or dropdowns is fine, since they don't open the keypad.
- **Clear filters:** Records, Receipts and Stats → Breakdown show a "N filters on · Clear filters" bar (`clearBar()`) only while something narrows the list. Records clears search, Type, Account, Category, Payee and sets the period to All time; Receipts clears search and the period; Breakdown clears Category, Sub category, Payee, Account and goes back to Expenses but keeps the Stats period, which every Stats view shares. Each filter dropdown also keeps its own "Clear (show all)".
- **Transfers and balance adjustments** (`type: adjust`) never count in stats or reports (`excludedFromReport`), and their report switch is locked on. Sync writes `excludeFromReport: true` on older ones. The Balance chart counts adjustments toward the starting balance, so it shows no jump and still ends at the real balance.
- **Credit card income** (an income record whose account has `type: credit`) is a card payment, so it never counts in stats or reports either. `isCardIncome()` decides this from the record's current account each time, so no flag is stored; the report switch is locked while a card is selected. Card balances and the Credit stats "Paid" figure still include it.
- **Duplicate:** every record's details (except balance adjustments) have a Duplicate button (`duplicateRecord()`). It opens a new form filled in from the record, dated today: item, category, sub category, quantity, amount, payee, note, accounts, split shares and the report exclusion switch. The receipt photo, expiry date and debt or planned-payment links are not copied, so a copied debt payment never counts toward the debt twice. Duplicating a card payment opens a new Make a payment sheet (`cardPaySheet(card, null, copy)`). Nothing is saved until the form is saved. (The earlier Copy to income button was removed; Make a payment covers card payments.)
- **Card payments:** selecting a credit card on Home shows a "Make a payment" button inside that card's tile (also in the card's Account Detail). The button (`.tpay`) sits over the bottom of the tile in an `.atile` wrapper, not inside the tile's own button, so tapping it never toggles the selection; on tiles narrower than 160px it reads "Pay" (a container query). `cardPaySheet(cardId, group)` asks for the amount (at most the amount owed, with a Full balance shortcut), the account to pay from (non-card accounts, highest balance first), date, expense category and note. Saving writes two linked records that share an id pattern, so no Sheet column is needed: `cp_<group>_x`, an expense on the funding account that counts in stats, and `cp_<group>_c`, an income on the card that `isCardIncome()` leaves out of reports. Opening either one shows a "Card payment" badge; Edit reopens the payment sheet and updates both; Delete removes both, so both balances go back. The sheet is behind the amount PIN when amounts are hidden. An optional **Receipt** picture (1600 px, `compressImage(file, 1600, 0.8)`) is stored in the `image` field of the `_x` expense record only and uploads to Drive on sync like item pictures; Code.gs keeps `cp_` record pictures at 1600 px instead of 1000. Both records' details show it (`recDetail` reads it from the `_x` part), Edit can keep, replace or remove it, and Duplicate leaves it out.
- **Floating + button:** shown only on Home and Records (`renderHeader()` sets `#fab` hidden on every other view, and closes its menu). Other screens use their own add buttons.
- **Text size:** every font size is multiplied by the CSS variable `--fz`, set from the Settings → Text size choice (8–15 pt; 12 pt is 1).

## Android app

The source is in [android/](android/) (Kotlin, package `com.example.financetracker`). It is a WebView wrapper that always loads the live site, `https://dtejada3.github.io/FinTracker/home/?webview=1&driveAuth=1`, so web changes reach the phone without a new APK. Only changes under `android/` need a rebuild.

- **Build:** open `android/` in Android Studio, or run `gradlew assembleDebug` with `JAVA_HOME` set to Android Studio's `jbr` folder. The APK is `app/build/outputs/apk/debug/app-debug.apk`. Raise `versionCode` in `app/build.gradle.kts` for each release (now 4, version 3.1). Sign with the same certificate as before, or the Android OAuth client stops matching and the phone refuses to install over the old app. `local.properties` and `build/` stay out of git.
- **Bridge:** the page sees `window.FinanceTrackerAndroid` (`NotifyBridge.kt`). It works only for https pages on `dtejada3.github.io` under `/FinTracker/`. Methods: `notificationPermission()` returns granted, denied or default; `requestNotifications()` opens Android's prompt (or the app's notification settings when Android won't ask again) and answers through `window.financeTrackerNotifyPermission(state)`; `scheduleReminders(json)` replaces the list of phone alarms; `deliveryStatus()` returns JSON for the checklist (`notifications`, `channel` ok/low/off, `battery`, `restricted`, `exact`, `brand`, `alarms`, `syncAt`, `syncStatus`); `fixDelivery(kind)` opens the Android screen for notifications, channel, battery, exact or app; `backgroundSyncDone(status)` ends a background sync. After the person comes back from Android's settings, the app calls `window.financeTrackerDeliveryChanged()`.
- **Reminder alarms:** in index.html, `syncNativeReminders()` sends every alert of active app-notification reminders for the next 180 days (at most 500) as `[{ id, at, title, body }]`, where `id` is `<reminder id>|<due>|<kind>`. It runs when a reminder is saved or deleted and with the 30-second reminder check, and sends only when the list changed. `ReminderAlarms.kt` stores the list and sets an exact alarm for each. An alarm that goes off shows the notification and drops that alert from the stored list. After a restart, an update, or a clock or time-zone change, the alarms are set again, and an alert missed while the phone was off shows then, if it is under 2 days late. In the app, `deliverReminder` shows no web notification, so nothing shows twice.
- **Reminder delivery checklist:** on the Reminders tab in app 3.0 and later (`remDeliveryCard()`), shown while an app-notification reminder is upcoming. It lists only what needs fixing (notifications, the Reminders alert type, battery limits, exact alarms) with a Fix button each, plus a tip for phone brands that stop apps in the background (Samsung, Xiaomi, Oppo/Realme/OnePlus, Vivo, Huawei/Honor) and when the last background check ran. When nothing needs fixing it is one line. Older APKs keep the plain notifications banner.
- **Battery prompt:** right after notifications are allowed, the app asks once (`askedBattery` in the `notify` prefs) for Android's "Let app always run in background?" permission (`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`). An app set to Restricted gets its settings page instead, because the prompt can't lift that.
- **Upkeep job and background sync:** `ReminderUpkeep` (WorkManager) runs about every 6 hours, also with the app closed. It sets missing alarms again, then, if the app has handed over reminders and isn't on screen, `BackgroundSync` opens `/home/?webview=1&driveAuth=1&bgsync=1` in a WebView that is never shown. That page (`BG_SYNC`) restores the saved sign-in, syncs, sends the reminders and calls `backgroundSyncDone` once with ok, offline, local, signin, failed or timeout (90-second limit on the Android side, 75 seconds on the page). It never touches the away timer that hides amounts. A sign-in that needs the person just records "signin" for the checklist. Hand back to the main thread with a `Handler`, not `View.post`: a view that is never shown never runs posted work. When the alerts are 173 days old and some are still waiting, the job shows one quiet "Open Finance Tracker" notice.
- **Testing the job:** `adb shell am broadcast -a com.example.financetracker.RUN_UPKEEP -n com.example.financetracker/.ReminderUpkeepTrigger` runs it once. Only senders with `android.permission.DUMP` (the adb shell) can reach that receiver. The result is in the app's `reminder_health` prefs.
- **Limits:** if the phone or the person fully stops the app (Force stop, or swiping it away on some brands), Android cancels its alarms and the job until the app is opened again; the brand tips cover this. In a browser, closed-app reminders would need Web Push from a server that knows the reminders, and Google Drive mode has none, so Email covers them.
- **Picture fields:** a WebView opens no file picker by itself, so `PictureChooser.kt` answers `onShowFileChooser` (app 3.1 and later; before that, every picture field did nothing in the app). It opens Android's chooser with the camera plus the photo and file pickers. No storage or camera permission: pickers hand over only the chosen picture, and camera photos go to `cache/camera/` through the FileProvider `com.example.financetracker.files` (`res/xml/file_paths.xml`). Declaring CAMERA would make Android require it before asking the camera app, so leave it out. One-picture fields keep only the first picture, because Android's photo picker can let people tick several. The callback is always answered (null on cancel), or the page can't open a picker again.
- **Opening Reminders:** tapping a notification opens the app and calls `window.financeTrackerOpen('reminders')`.
- Browsers never see the bridge, so the web version is unchanged.

## Release workflow

Each change is previewed and confirmed first, then tested. It is released in two places:

1. Commit and push to `main` on GitHub. GitHub Pages updates in about a minute.
2. Run `clasp push`, then update the **existing** web-app deployment to a new version (`clasp deploy -i <deploymentId>`), so the `/exec` URL that the app calls stays the same. Never create a new deployment.

## Update with clasp

Enable the Apps Script API in your [Apps Script settings](https://script.google.com/home/usersettings). Copy `.clasp.example.json` to `.clasp.json` and set `scriptId` to the **Script ID** shown under **Project Settings** in the bound project. Adjust the local manifest to match the target project’s time zone and settings.

```sh
npm install -g @google/clasp
clasp login
clasp show-file-status
clasp push
```

`clasp push` replaces the project’s source files. Back up any existing files and reconcile the manifest before using it on an existing project. Then finish the Script Properties, setup, and deployment steps above. [Google’s clasp documentation](https://github.com/google/clasp)
