# v4.3 — Knox/ADB removal fix + console Stop + correct provisioning QR (2026-11-25)

## 1. Remove Knox now actually waits for "Allow USB debugging" (the A7/T505N bug)

Symptom reported on an SM-T505N (Tab A7): pressing Remove Knox never showed the
"Allow USB debugging?" prompt on the tablet, the tool gave up, and the script only
worked after running Read Info (ADB) first — and even then Knox reconnected afterwards.

Root causes, both fixed:

- `AdbClient.connect()` (protocol/AdbClient.kt) delivered the RSA public key (what makes
  the tablet show its Allow prompt) but then gave the user a single 10-second USB read
  window before returning failure. The prompt sat unanswered on the tablet while the tool
  had already quit. Now: the authorization window stays open for **60 seconds**, polls
  with 3-second reads, re-sends the public key every 5 seconds (re-triggers the prompt if
  it was missed/dismissed), prints bilingual guidance the whole time, and closes the USB
  transport on every failure path so the next attempt starts clean.
- `runAdbScriptImpl` (ui/EdlViewModel.kt) made a single connect attempt for the plain
  Remove Knox dialogs. Now EVERY Remove Knox path (plain confirms on X216B / T505N / T509
  AND the QR sheet's "Enable ADB") goes through `runAdbScriptWait`: up to 60 s of device
  discovery retries + the 60 s authorization window above, with a visible bilingual
  status line while waiting.

## 2. Stronger Knox script (operator's .bat checklist)

T505N / T509 scripts now match the operator-provided .bat exactly where they differed:

- `settings put secure setup_wizard_has_run 1` (was global-only before).
- `pm disable-user --user 0 com.android.managedprovisioning` added (was missing).
- Before reboot: `am force-stop com.google.android.setupwizard`,
  `am force-stop com.sec.android.app.SecSetupWizard`,
  `am start -a android.intent.action.MAIN -c android.intent.category.HOME`
  (closes the setup wizard and lands on the home screen). X216B gets the same
  setup-wizard block (its package list is unchanged).
- New preflight: after connecting, the tool logs `Device model: ...` and warns when it
  is not the expected model (SM-T505N / SM-T509). The anti-tamper guard (never disable
  kgclient / active device admins, skip + log) is unchanged.

## 3. Console Stop button

- New red **⏹ Stop** button in the console header (enabled while a task runs).
- `EdlViewModel.stopCurrentTask()` cancels the running task's coroutine, closes every
  USB transport (ADB, EDL, MTK) so a blocking bulkTransfer fails immediately, cancels a
  pending mid-task prompt, and the console then logs:
  `⛔ [task] العملية اتوقفت بواسطة المستخدم -- Operation stopped by the user.`
- `AdbClient` connect/shell loops are cancellation-aware (`coroutineContext.ensureActive()`),
  so a Stop during the 60 s wait ends instantly instead of spinning to the deadline.

## 4. Correct provisioning QR + fixed sheet layout

- `drawable-nodpi/yas_provisioning_qr.png` replaced with the operator's current QR
  (2500×2750). Payload difference vs the old asset: the old QR carried
  `PROVISIONING_DEVICE_ADMIN_PACKAGE_CHECKSUM` (APK-file checksum — breaks provisioning
  whenever the hosted YAS Enable ADB APK is updated); the new one carries
  `PROVISIONING_DEVICE_ADMIN_SIGNATURE_CHECKSUM` (signing-certificate checksum — stays
  valid across app updates). Same device admin component:
  `com.yas.amdm.knox/com.yas.amdm.knox.Hubris`.
- ProvisioningSheet / GuideSheet / ConnectionOverlay are now centered cards capped at
  560 dp (no more edge-to-edge stretching on tablets). The QR is flexible and
  proportional: fills the sheet up to 320 dp, locked 10:11, white scanning card.

## 5. Arabic button hints removed

All 29 `Hint(...)` subtitles under the buttons across every tab were removed, and the
unused `Hint` composable was deleted. The شرح (Explain) tab is untouched except for the
"30 seconds" wait wording, which was corrected to 60 seconds to match the new behavior.

## 6. Two-button press animation

In the connection diagram, Volume Up and Volume Down now press on the SAME phase (they
used to alternate): both buttons light up, dip and glow on one beat, a glowing link joins
them, and a "مع بعض في نفس الوقت" chip appears while pressed — matching the actual
instructions ("اضغط Volume Up + Volume Down مع بعض").

## 7. Build

- versionCode 14, versionName `4.3-YAS-Knox-ADB-Fix`.
- settings.gradle.kts / build.gradle.kts: Aliyun Maven mirrors added ahead of
  google()/mavenCentral()/gradlePluginPortal() (same artifacts) after Maven Central
  started answering HTTP 429 (Too Many Requests) to this network; originals kept as
  fallback.
