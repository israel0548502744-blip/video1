# Model lab (מעבדת המודלים)

One idea through several installed models, results side by side, the user's verdict on every model,
hide a model from the create screen, delete its files, and a summary to copy into the chat.
Opened from a row on the create and models screens; it covers the tab it was opened from.

## Files

| file | what |
|---|---|
| `lab/LabModels.kt` | which models the lab can run and how (reads `Models.all`), Hebrew one-liners, state from the run reports |
| `lab/LabQueue.kt` | the queue: one model at a time, failure goes on, stop/skip (pure, tested with a fake host) |
| `lab/Lab.kt` | state and the app side: start/stop, cooling between models, what came out of each run |
| `lab/LabData.kt` | comparisons, ratings, hidden models; stored in `files/lab/*.json` |
| `lab/LabIdeas.kt`, `lab/LabSummary.kt` | prompt ideas and style words; texts to copy, blind order, freed space |
| `ui/LabScreen.kt`, `ui/LabResultPage.kt`, `ui/LabModelsPage.kt` | the three pages |

## Adding a model

- A model with `presets` (any Wan through stable-diffusion.cpp, distilled ones too): nothing to do.
- A model with its own engine (LTX-Video, InstructPix2Pix, standalone SSD-1B): one entry in
  `LabModels.own` with the `Jobs.generate...` function that starts it, its `LabKind`, and whether it
  needs an image. The Jobs function must set `Jobs.lastRun`, and write `files/videos/<run id>.mp4`
  or `.png`, like the existing ones.
- Optionally a sentence in `LabModels.about`.

Until then the model shows on the lab's models page as "עוד לא מחובר למעבדה".

## Wiring in existing files (all marked `LAB`)

- `Jobs.launch`, `Jobs.deleteModel`: refuse while a comparison runs, also between two models.
- `WorkService`: `hold()`/`release()` keep one foreground service for the whole comparison, because
  Android refuses to start it again from the background; the notification's title; the 6-hour limit
  stops the whole comparison.
- `Nav.go` closes the lab; `AppRoot` shows it; `LabEntryRow()` on the create and models screens.
- `CreateScreen`: offers `Lab.visible(ctx, Models.creatable)`.

## How a comparison runs

Before each model: every engine is closed (`Jobs.trim(0, evictIdle = true)`), then the lab waits for
`ThermalGuard.DEFAULT` to say the phone is cool (up to 8 minutes; critical heat ends the comparison).
The engines' own heat and memory guards stay in charge during the run. A cancel from anywhere else
(the create screen, Android's time limit) stops the whole comparison; only the lab's "לדלג" goes on
to the next model. If the app is killed, the comparison is marked as cut off and "להריץ את מה שלא
הסתיים" runs the rest. "רץ עד הסוף" means only that a run finished: how it looks is the user's rating.

A Neodragon run clears a saved cut-off generation (as from the create screen); the lab warns first.
