# YAS SOFTWARE — Exact glass shell + Alliance Shield QR (2026-12-22)

## 1) `YasShell.kt` rewritten to match the approved preview 1:1

Replaces the previous "close enough" shell with a line-for-line port of the
interactive preview (`YAS_SOFTWARE___معاينة_التصميم_قبل_التنفيذ.html`):

- Home: gradient "YAS" wordmark + live connection-mode subtitle, This device /
  Tools segmented control, device chip rail, Device Info card (chipset /
  storage / partitions pulled live from `x135gInfoText`), Format / Backup /
  Erase.
- Home → Tools panel: Read ADB Info, Reboot, Reboot to Download Mode /
  Recovery / EDL, Factory Reset — replaces the old empty "Recent" tab.
- Devices: list of the 4 families with live connected/idle state, each row
  opens a full-page detail with that model's own button set (MTK: Read GPT ·
  Erase FRP · Format · Backup · Erase; Unisoc: + Read Partitions · Flash).
- Tools: each of the 5 entries (Read GPT, XML Flasher, Samsung Odin, MTP/ADB,
  Erase FRP) expands its own two-or-three-button row in place, matching the
  preview's `deviceButtonSet` / `toolsData` tables exactly.
- Bottom nav (Home / Devices / Tools / Console) + AR/EN toggle, both
  reachable from every page.
- A floating "Task running · view log" / Stop banner stays on screen during
  any task, from any tab, instead of only inside the console dock.

## 2) Visual consistency

`Yas`, `S6`/`S8`/`S16`/`S20`/`Pill` in `EdlMainScreen.kt` were `private`
(file-local in Kotlin) and so invisible to `YasShell.kt`. Widened to
`internal` — same module-only visibility, zero behavior change — so the new
shell draws from the one shared palette instead of a second set of hex
literals.

## 3) Alliance Shield QR

The Remove-Knox provisioning sheet (`ProvisioningSheet`) and its guide text
referred to a QR named "YAS Enable ADB"; every user-facing string and the
drawable are renamed to **Alliance Shield**:

- `R.drawable.yas_provisioning_qr` → `R.drawable.alliance_shield_qr`
  (`app/src/main/res/drawable-nodpi/alliance_shield_qr.png`). The file
  currently shipped is a **placeholder copy of the old QR** — replace it with
  your real Alliance Shield QR PNG at that exact path/name; no code change
  needed on your end.
- Sheet title, subtitle, content description, the guide step text and the
  "الشرح" tab's workflow card all now say "Alliance Shield" instead of "YAS
  Enable ADB".

## 4) Cleanup

- Removed the now-dead `dockExpanded` / `dockTab` state and the `wide` /
  `inspectorWidth` / `dockHeight` calculations in `EdlMainScreen()` — the
  inline console/inspector dock they drove is superseded by the shell's own
  Console page and Device Info card.
- `BoxWithConstraints` around the root content was simplified to a plain
  `Box` (it was only there for the dock-sizing math above).
- Zero changes to USB/EDL/Odin/ADB protocol code, the ViewModel, or any of
  the 9 tab composables themselves (`X135GTab`, `T505NTab`, `ReadGptTab`,
  `OdinTab`, `AdbMtpTab`, …) — tapping any device or tool button still opens
  the real, existing tab with its live state and confirm dialogs.

### Version

`versionCode` 25 → 26, `versionName` → `4.9.6-Exact-Glass-Shell`.

## Suggested next pass (not done here — judgment calls, flagged for approval)

- Auto-detect which model is actually connected (via `connMode`) and hide
  the other three models' action sets, instead of letting the operator pick
  any chip regardless of what's plugged in.
- Replace the flat English/Arabic string literals in `YasShell.kt` with
  `strings.xml` so the rest of the app's localization tooling covers the new
  shell too.
- Give Format / Backup / Erase on the Home card a short confirm step before
  jumping into the tab (today they just open the tab, which has its own
  confirm dialog — redundant but not unsafe).
