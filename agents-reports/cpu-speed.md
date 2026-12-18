# Wan 2.1 on the CPU: speed and heat (cpu-speed agent)

Patch: `0001-Wan-CPU-engine-options-channel-milder-thread-count-s.patch`
Base: video1 `claude/loving-gates-skffk9` at 2184023 (apk-5). Apply with `git am`.
It touches `vidzy_sd.cpp`, `SdNative.kt`, `WanEngine.kt`, `Models.kt`, `ModelsTest.kt` only.
Your unpushed apk-6 work also edits `WanEngine.kt` (progress text), so expect a small
conflict in the `val text = when {` block; keep your text and the `stepSec >= 0.5f` check.

## What changed and why

1. **Engine options channel (JNI).** `create(..., extras)` and `generate(..., extras)` take
   `"key=t:value;..."` (t = b/i/f/s) and pass it to sdcpp's `sd_opt_set_*`. Any sdcpp option
   (cache mode, VAE tiling, attention, scheduler) can now be set from Kotlin without touching
   C++ again. An unknown key or bad value returns 0/null with a clear `lastError()`
   ("no_such_key: unknown parameter", "cache.mode: invalid parameter value"); number parsing is
   wrapped so no C++ exception reaches Java.
2. **Threads: cores − 2, clamped to 2..6** (6 on the S25) instead of all 8. All-core runs keep
   every core busy, and ggml's thread pool spins between ops, which heats the phone and starves
   the UI. `WanPreset.threads` (0 = auto) lets a preset override it. Not measured on the phone:
   on the 4-core server 2 threads was 2.0x slower than 4, so scaling is near linear there; on
   the S25 I expect 6 vs 8 to cost roughly 10–25% per step but run cooler and pause less.
   Please run the benchmark with 6 and 8 and keep the better one.
3. **Spectrum step cache on the Wan 2.1 draft preset** (`extras = "cache.mode=s:spectrum"`):
   predicts 3 of 10 steps instead of running the model. Draft only, because quality was not
   checkable here (random weights). Remove the one line if the draft video looks worse.
4. Progress text no longer shows "0 seconds per step" for steps the cache skips.
5. Tests: preset option format, `threadsFor()` cases. I could not run Gradle here (no Android
   SDK); the native file passed a host compile, and the real JNI path was run from Java (below).

`CONTEXT_EXTRAS` is empty on purpose: sdcpp's defaults already enable flash attention on the
CPU (`attn_type auto` → on) and keep 4 cached prompt encodings per context.

## Measurements (4-core x86 Xeon, AVX2, sdcpp 25168e5; phone numbers will differ)

Real Wan 2.1 1.3B shapes with random weights (Q8_0 file is 1.52 GB, same as the app's), T5
cut to 1 layer, tiny decoder, 17 frames, seconds per sampling step:

| Setting | s/step | vs base |
|---|---|---|
| Q8_0, 256×256, cfg 6, 4 threads, flash on (base) | 41 | – |
| flash attention off | 45.6 | +11% |
| Q4_0 | 47.0 | +13% (slower on x86) |
| F16 | 51.5 | +24% |
| cfg 1 (no negative pass) | 21.1 | −49% |
| 2 threads | 84.6 | +106% |
| 416×240 | 65.7 | +60% |
| long prompt | 41.5 | 0 (text encoder cost is tiny) |

10 steps at 128×128, through the app's own JNI code (`tools/JniHarness.java`): no cache
114 s, Spectrum cache 80 s (−30%, "reused 3/10"). First run after a cold start took 53 s on
step 1 (vs 11 s warm): the mmap'd weights are read from storage on first use.

## What the phone report means

- "141 / 825" during the sampling label was the **diffusion model loading its 825 tensors**,
  not diffusion steps; 242/242 was the text encoder. The pause between stages is this load plus
  freeing the text encoder (run_once). On the phone it is storage speed; it cannot be removed
  without keeping both models in RAM (T5 Q4_K_M ~3.6 GB + DiT 1.5 GB), which `run_once=false`
  would do at the cost of memory. Not changed.
- The text encoder is not the problem: ~10 s on the phone, and repeated prompts hit the cache.

## Bigger wins that need new weights (not done, need the build session's HF access)

- **CFG is half the cost.** A distilled Wan 2.1 1.3B (CausVid / self-forcing style LoRA,
  cfg 1, 4–8 steps) would make a draft ~5x faster than now. Needs a real-model check.
- **FastWan2.2-TI2V-5B** for the 5B model: 3 steps, no CFG, `lcm` sampler
  (sdcpp supports `sample.sigmas` and `sample.method` via the new extras channel).
- Q4_0 / Q4_K on ARM: sdcpp at this commit does not use ggml's ARM repacked kernels
  (q4_0_4x8 with i8mm), so Q4 is unlikely to beat Q8_0 on the phone either. Keep Q8_0.
- KleidiAI (`GGML_CPU_KLEIDIAI`) would download a library at build time; left off.

## How to try settings on the phone

Set a preset's `extras`, for example:
- `cache.mode=s:spectrum;cache.spectrum_warmup_steps=i:3` (more skipping)
- `vae_tiling.enabled=b:1` (less RAM in the full VAE decode)
and a context option through `CONTEXT_EXTRAS`.
