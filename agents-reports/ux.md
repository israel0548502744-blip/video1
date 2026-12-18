# Vidzy UX + Hebrew polish — report for the build session

Patch: `0001-UX-and-Hebrew-polish-bidi-empty-states-waiting-resul.patch` (one commit, `git am` on top of video1 main at apk-5; 12 files, +412/−43).

## Verification status (read first)
- **Not compiled.** No Android SDK reachable here (dl.google.com blocked), so the Compose/Android code was reviewed by hand only. Please build + run unit and screenshot tests before shipping.
- `Txt.kt` (pure Kotlin) was tested in a JVM-only Gradle project: `TxtTest` 5/5 pass.
- **Screenshot baselines will change**: `C.Faint` color changed, and `CircleIcon` now reserves a 48dp touch area (layouts around 36–42dp circles grow slightly). Re-record Roborazzi baselines.
- Deliberately not touched (your apk-6 areas): `Jobs.kt`, `StepRow`, `ElapsedText`, `Fmt.ms`, `MessageBanner`, models-screen overlap. Possible small context conflict in `AppRoot.kt` JobCard: I added one line after `ElapsedText(s.startedAt)`.

## Changes by file
- **ui/Txt.kt (new)**: `hasHebrew`, `bidi()` (wraps number runs like `480×832`, `16 fps`, `80% / 79%`, `825 / 141 MB` in `Fmt.ltr` isolates so RTL lines don't reverse them), `etaMs()` (remaining time from progress rate), `whyFailed()` (Hebrew reason for no space / no app to open / out of memory / no permission / generic).
- **ui/Polish.kt (new)**: `KeepScreenOn`, `EtaText`, `modelName` (shows "בדיקת NPU" / model short name instead of ids), `onMeteredNetwork`, `DownloadHints` (low free space warning, mobile-data hint), `openVideo` / `shareVideo` / `saveToGallery` via FileProvider, `VideoShelf` ("סרטונים קודמים" list from filesDir/videos with thumbnail, play, share, save, delete + confirm dialog).
- **ui/AppRoot.kt**: keeps the screen on while a BENCHMARK or GENERATE job is active. Real bug: `MainActivity.onStop` cancels benchmarks, so the screen timing out killed long benchmarks. (Trade-off: during generation the screen stays on = a bit more heat; drop GENERATE from the condition if you prefer.) Bottom tabs get `Role.Tab` + selected. JobCard shows ETA for DOWNLOAD/IMPORT.
- **ui/CreateScreen.kt**: prompt field reads LTR (ContentOrLtr); warning in bold if the prompt contains Hebrew; better hint. Preset/quality details bidi-safe. Seed titled "Seed (מספר התחלה)", LTR field, explanation line. Text under the disabled create button saying why (other job / model not downloaded / prompt empty). Result: spec line with LTR size/fps, tap video opens external player, save button turns into "נשמר בגלריה" ✓ after success, share via FileProvider helper, VideoShelf below. Charging warning uses `Math.round` (no locale formatting).
- **ui/ModelsScreen.kt**: bidi on subtitle/status; download hint text + `DownloadHints`; URL field LTR; SoC / ORT / QNN versions wrapped LTR.
- **ui/BenchScreen.kt**: bidi on details; fixed-prompt line LTR; "model not installed" row uses Download icon and clearer text; line under the start button (why disabled, or "the screen stays on; leaving or touching stops it"); CSV export error in Hebrew; RunLine shows model name not id.
- **ui/ReportsScreen.kt**: export/copy errors in Hebrew; empty state "עוד אין ריצות…"; model chip shows name; battery row LTR.
- **ui/Theme.kt**: `C.Faint` 0xFF808080 (dark) / 0xFF707070 (light) for ≥4.5:1 contrast; `CircleIcon` min 48dp touch target + Role.Button; `Segmented` uses `selectable(role = Tab)`; `ChoiceChips` selected + RadioButton role; `ToggleRow` whole row toggles (Switch `onCheckedChange = null`).
- **WorkService.kt**: when a GENERATE or DOWNLOAD/IMPORT job ends while the app is in the background, posts a "done" notification on a new channel "done" (id 2): "הסרטון מוכן" / "היצירה לא הסתיימה" / "המודל מוכן" / "ההורדה לא הסתיימה". Not for benchmarks. Cleared when the app comes back.
- **MainActivity.kt**: sets `WorkService.appVisible` in onStart/onStop and clears the done notification.
- **AndroidManifest.xml**: `ACCESS_NETWORK_STATE` (normal permission, for the mobile-data hint).
- **test/TxtTest.kt (new)**: hebrewInPrompt, bidiWrapsNumberRuns, bidiLeavesPlainTextAlone, eta, failuresInHebrew.

## Suggestions not done (your areas)
- `MessageBanner`: add `liveRegion = LiveRegionMode.Polite` so TalkBack reads messages.
- Download-done message relies on `Jobs.message` starting with "המודל הותקן" for the notification; if you change that text, update `WorkService.notifyDone`.
