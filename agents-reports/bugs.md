# Vidzy bug hunt: report for the build session

Patch: `0001-Robustness-downloads-memory-encoder-hang-service-rac.patch` (one commit on video1 main @ 2184023, apk-5 state; `git am` or `git apply`; checked to apply cleanly). Nothing was pushed.
Line numbers below are in the apk-5 files. None of the apk-6 fixes you already made were touched (battery format, models overlap, coroutine message, stage progress, reversed counter, elapsed time, cooling text).

## Bugs fixed

| # | Where (apk-5) | Bug | Fix | Test |
|---|---|---|---|---|
| 1 | engine/Pack.kt:150-152 | A file at full size whose SHA-256 fails is kept (`> size` check), so the retry sends `Range: bytes=size-` and gets HTTP 416 on every try: the model can never finish downloading. | `Dl.resumeFrom`: a full-size/oversize file restarts from 0; a 416 response deletes the file so the next try starts clean. | RobustnessTest.resumesOnlyAPartialFile, retryRules |
| 2 | engine/Pack.kt:159-168 | Only 4 tries per file in total (2/4/6 s), counter never reset, `Thread.sleep` ignores cancel. A multi-GB download over a shaky phone connection fails for good after 4 drops. | Count resets after any try that brought bytes; 6 tries without progress; backoff 2,4,8,16,30 s; sleep checks cancel every 250 ms. | backoffGrowsAndCaps |
| 3 | engine/Pack.kt:163-166 | Disk full (ENOSPC) retried 4 times, then the raw English IOException shown. | `Dl.isNoSpace` (walks causes) stops at once with a Hebrew message saying what was downloaded is kept. | detectsFullDiskThroughCauses |
| 4 | engine/Pack.kt:246, 257 | Raw "HTTP 404" etc. shown to the user, and 403/404 retried pointlessly. | `HttpError` + `Dl.httpMessage` (Hebrew, names the file); 4xx except 408/416/429 are final. | httpMessagesAreHebrewAndNameTheFile, retryRules |
| 5 | engine/Pack.kt:146,151,159-160,268 | Progress wrong: double count after `shareFrom` with a partial file, negative when the server answers 200 instead of 206, undercount after a failed partial try. | Progress = other files' counted bytes + this file's bytes on disk (`Dl.counted`); fetchTo reports absolute bytes. | countsAtMostTheFileSize |
| 6 | engine/Pack.kt:237 | Redirect without `Location` → NPE inside URL(). | Clear Hebrew `HttpError`. | none (needs network) |
| 7 | engine/Pack.kt:279-306 | Import: no free-space check, `openInputStream(...)!!`, cannot be cancelled, old manifest kept so a half-copied pack can look installed, partial file left on failure. | Space check, Hebrew error for an unreadable file, cancel lambda (Jobs passes `cancelFlag`), old manifest deleted before copying, partial file deleted on failure, ENOSPC message. | none (needs SAF) |
| 8 | Jobs.kt:273, 290, 301; Jobs.kt:109 | `p.done.toFloat() / p.total` is NaN/Infinity when total is 0; NaN reaches ProgressRing/GlowBar and the notification. | `Dl.fraction` for downloads; `update()` clamps any NaN/out-of-range fraction. | fractionIsAlwaysValid |
| 9 | Jobs.kt:145 | `Quality.valueOf(cp.quality)` on the main thread, outside any try: a checkpoint from another version crashes the app when the user taps "continue". | Lookup by name; unknown value drops the checkpoint with a Hebrew message. | none (Android Context) |
| 10 | WorkService.kt:27-33, Jobs.kt:98 | A job that fails instantly calls `stopService` before `onStartCommand` ran `startForeground` → Android kills the app (ForegroundServiceDidNotStart). Also `active = null` ran before `stop`, so a new job started in between could have its service stopped by the old job. | Token per job; `stop(token)` ignores stale tokens; if the service isn't up yet it stops itself right after `startForeground`; Jobs stops the service before clearing `active`. | none (service) |
| 11 | WorkService.kt:35-38, 42 | `lastNotify` declared but unused: a notification per progress callback (Android rate-limits and drops them). | Throttled to 1 per second. | none |
| 12 | engine/WanEngine.kt:100-114 | Native frames used as width·height·3 without a size check (IndexOutOfBounds crash if sd.cpp returns another size) and `poster!!` NPE when 0 frames. | Hebrew errors for 0 frames / short frames; no `!!`. | none (JNI) |
| 13 | engine/VideoEncoder.kt:72-79 | `drain(end = true)` loops forever on INFO_TRY_AGAIN_LATER if the driver never sends EOS: run hangs on "saving MP4" with no way out. | Bounded: 10 s without output at the end → Hebrew error. | none (MediaCodec) |
| 14 | engine/VideoEncoder.kt:43-47 | Codec/surface leaked when configure or MediaMuxer throws (bad size, no space). | Released before rethrow. | none |
| 15 | engine/VideoEncoder.kt (Gallery.save) | A failed copy leaves a hidden IS_PENDING entry in the gallery; `os!!`. | Entry deleted on failure; Hebrew errors. | none |
| 16 | log/L.kt:119-124 | `readAll()` parses all log files (up to 50 MB) into memory, then trims: OOM risk on the reports screen and copy-all. | Bounded deque while reading. Same logic as `Tail.last`. | tailKeepsTheLastItemsInOrder |
| 17 | log/Runs.kt:194 | `running.json` written in place; a kill mid-write loses the "app died during stage X" record. | Write tmp + rename. | none |
| 18 | log/Runs.kt:198 | `runs.jsonl` grows forever and is read whole by two screens. | Compacted to the last 3000 runs past 8 MB. | uses Tail (tested) |
| 19 | log/Export.kt:17-36; ui/ReportsScreen.kt:49,272; ui/BenchScreen.kt:105 | Report zip (up to 50 MB, `readBytes` per file) and CSV built on the main thread in onClick → freeze/ANR. `cache/share` never cleaned. | `Export.shareLater` builds on a background thread, shares on main; files streamed into the zip; exports older than 1 h removed. | none (UI) |
| 20 | ui/CreateScreen.kt:69 | Picked image decoded at full size on the main thread (a 50-200 MP photo = hundreds of MB). | Downscaled while decoding to 1280 px longest side. | none |
| 21 | ui/CreateScreen.kt:155 | `aspectRatio(w / h)` throws if height is 0 (aspectRatio requires > 0). | Falls back to 1f. | none |
| 22 | ui/CreateScreen.kt:201 | VideoView without an error listener: Android's own "Can't play this video" dialog if the file is gone. | Error listener logs and returns true. | none |

Also: download/import cancel messages are now Hebrew ("ההורדה בוטלה" / "הייבוא בוטל"); if your apk-6 cancel handling already maps CancellationException to its own text, that wins.

## Checked, not a bug
- `run_once=true` with a cached Wan context: in sd.cpp @25168e5 it only means `keep_resources=false` (dgl::Context), so a second generation reloads the parts from the mmapped files. It works, it just doesn't keep anything warm.
- ThermalGuard hysteresis, NaN headroom and a -1 °C battery reading behave correctly; HeatGate's "minutes" text is only wrong under 1 minute and both engines use 5 minutes.

## Tests
- New: `app/src/test/java/com/vidzy/app/RobustnessTest.kt`, 8 plain-JVM JUnit tests (no Robolectric).
- Ran here: the 8 tests pass (kotlinc 2.0.21 + JUnit 4.13.2).
- `./gradlew test` could NOT be run: this container can't reach dl.google.com, so there is no Android SDK and no androidx artifacts. Instead, every changed non-UI file (engine/, log/, Jobs, WorkService, Prefs, VidzyApp) was compiled with kotlinc against android-all 15 (Robolectric's jar) plus small androidx stubs: no new errors (the only errors left are 2 pre-existing nullability lines in WorkService that come from android-all's annotations, not from the SDK). The three Compose screen edits were not compiled; please run `./gradlew test assembleDebug` before the next APK.
