# Handoff

## Milestones

| build | what | verified |
|---|---|---|
| apk-1 | app, Neodragon engine, benchmark, reports, NPU canary | CI build + 16 tests + screenshots; not on a phone |
| apk-2 | heat guard (battery 42/40 °C, headroom 0.95, resume <39 °C/0.85), resume after kill, memory watcher (60 MB), OOM handling, NPU check in a separate process, stoppable benchmark, Hebrew release notes | CI build + 23 tests + screenshots; not on a phone |
| (phone) | apk-2 on the S25: benchmark, NPU check, 3 runs | **on the phone**: 3/3 passed, cold 306 ms, warm 162-169 ms, load 112 ms, 20 runs 12 ms, peak 241 MB (user's screenshots, 2026-12-16) |
| apk-3 | Wan 2.1 1.3B and Wan 2.2 5B on the CPU via stable-diffusion.cpp; model cards for all four models; model picker in create/benchmark. First build in the public repo israel0548502744-blip/video1 (CI counts from 3 there) | CI build + 27 tests; JNI bridge run for real on x86 with the real model (see below); not on a phone |
| apk-21 | branch claude/vidzy-merged-4mur6e: apk-17 + model lab, editor/export, live preview, LTX-Video and image edit (hidden, "בהכנה"). Without the build session's own unpushed work (faster Neodragon, Wan noise) | CI build, 258 tests (257 passed, 1 skipped: needs real FastWan files), 29 screenshots looked at, fixed key checked in the APK (cert sha256 74ea7b0f...), versionCode 21; not on a phone |

The NPU path (ORT 1.29 + QNN 2.51 + EPContext wrapper) is proven on the S25 by the canary.
Neodragon itself has not run on a phone yet (the public binaries are wired in on agents/neodragon-npu; not built or tested).

## Wan on the CPU (stable-diffusion.cpp)

Engine: stable-diffusion.cpp, MIT, pinned at 25168e5 by `native/fetch_sdcpp.sh` (only the ggml
submodule). Built by Gradle's CMake for arm64 with `armv8.6-a+dotprod+i8mm+fp16`, ggml's own thread
pool (no libomp), Release even in debug builds. `libvidzy_sd.so` is 52 MB stripped.
`vidzy_sd.cpp` is the JNI bridge (`SdNative.kt`); `WanEngine.kt` turns its progress into report
stages and runs the heat guard between sampling steps (the native thread waits while cooling).
Context option `run_once` frees each part after use, so the 3.6 GB text encoder is not held while
the video model runs.

Files (downloaded in the app from fixed addresses, size + SHA-256 checked; hashes from the Hugging
Face API, then confirmed by a full download here):

| file | size |
|---|---|
| Wan2.1-T2V-1.3B-Q8_0.gguf (samuelchristlie) | 1.54 GB |
| umt5-xxl-encoder-Q4_K_M.gguf (city96) | 3.66 GB |
| wan_2.1_vae.safetensors (Comfy-Org) | 254 MB |
| taew2_1.safetensors (madebyollin/taehv, tiny decoder) | 23 MB |

Measured on this cloud container (Xeon 2.1 GHz, 4 cores, AVX-512), **not on the phone**:

| test | sampling | decode | total | peak RSS |
|---|---|---|---|---|
| sd-cli 256×256, 17 frames, 10 steps, cfg 6, tiny decoder | 52 s/step | 7 s | 9 min | 5.4 GB (everything resident, no run_once) |
| sd-cli 416×240, 17 frames, 20 steps, cfg 6, full VAE | 78 s/step uncontended (slower while the NDK built) | 156 s | 52 min (contended) | 5.4 GB |
| JNI bridge from Java (vidzy_sd.cpp, host build), 256×256, 17 frames, 4 steps, run_once | ~120 s/step (contended) | | 9.5 min | |

The 416×240 result is a clear fox in snow; 256×256 with 10 steps is a blurry fox. The phone's
8 Oryon cores are expected to be faster than these 4 server cores, but that is a guess until the
benchmark runs there. First phone test: Models → Wan 2.1 download (5.1 GB, Wi-Fi), then Benchmark →
Wan 2.1 → draft → 1 run.

Not verified: anything Wan on the phone (speed, memory under Android's low-memory killer, heat),
the progress stage names on the phone, cancel during sampling (sd_cancel_generation is called from
the progress callback; tested only that progress arrives), the GitHub raw URL for taew2_1 from the
phone (it is the same file as on the Hugging Face mirror ionden/taew2.1, same SHA-256).

## Wan on the NPU (Qualcomm AI Hub, not in the app yet)

`convert/wan_export.py` → `convert/aihub_compile.py` (precompiled_qnn_onnx, QAIRT 2.51) → profiled
on real S25s at AI Hub. Wan 2.1 1.3B, 320×480, 17 frames (3000 tokens), 8 parts, all compile and run:
pre 4.0 ms, 6 chunks of 5 blocks 401-410 ms each, post 4.6 ms: **2.43 s per transformer pass**
(two passes per step with CFG). 2.7 GB of compiled parts, peak 157-171 MB per part, load ~0.8 s per
chunk. ONNX vs diffusers fp32: SNR 117.5 dB. `convert/npu_check.py` compares the chain run on the S25
(fp16) with the CPU (fp32). Lessons: QNN rejects rank-8 tensors (unpatchify runs on the CPU); Wan 2.2 5B
at 480×832 (token grid 26×15) compiles but fails at run time (QNN error 1003), at 512×832 it runs
(one block 155.6 ms; 2-block chunks ~300 ms). Missing for the app: umT5 + VAE on the phone, a runner
for the parts, public hosting for the parts.

## FastWan 2.2 TI2V 5B on the NPU (in the app, NOT run on a phone yet)

Model "FastWan 2.2 TI2V 5B (NPU)" (id fastwan22_ti2v_5b_npu): image to video only, 480×480, 49 frames,
24 fps, 3 DMD steps (timesteps 1000, 757, 522). Pack from latentdivergence (see THIRD_PARTY.md), 12.7 GB,
downloaded like the other packs (resume + SHA-256); file names have folders (dit/c0/model.bin), so
Pack.kt now allows folders inside a pack (no "..", no leading "/") and keeps .ok_ markers flat.

How a clip is made (engine/FastWanEngine.kt):
1. Text on the CPU: UmT5Tokenizer reads text/umt5_vocab.bin (layout guessed: text lines or one of
   several binary layouts; it says which in the log), int8 embedding rows × per-row scale, then the
   4 int8 ONNX chunks with T5 relative-position buckets. Padded to 512 × 4096.
2. Image on the CPU: centre square crop to 480×480, taew2_2 encoder, latent frame 0 = the picture.
3. DiT on the NPU: 11 QNN parts (p0, c0..c9) per step, loaded one or two at a time (MRU, keeps
   GraphCache.MIN_FREE_MB free). Inputs are matched to earlier outputs by FastWanBind.plan (same
   name, then same name without _out/_in, then values the app makes: latent, timestep (0 for the
   first frame's tokens), text, rope cos/sin, then a single same-size output). DMD: x0 = xt − σ·v,
   then re-noise with the next σ; frame 0 is put back to the picture each step.
4. Decode on the CPU with taew2_2's decoder, last 49 frames, MP4 at 24 fps.
Heat checks between parts, cancel between parts, every long step in Run.stage.

What the app guesses and the build session should confirm with `convert/fastwan_inspect.py`
(reads the ONNX wrappers, writes fastwan_report.json + fastwan_spec.json; copy the spec into the
pack folder on the phone to override the guesses):
- tensor names, shapes and dtypes of all parts; how the 11 parts chain;
- if any DiT input is uint16: ONNX Runtime for Java has no uint16 tensor type, so the app stops
  with a Hebrew message. Fix: a wrapper ONNX that takes int32/float and casts on the CPU before the
  EPContext node, or re-export with float/int16 I/O;
- quant scale/offset of quantized I/O (qnn-context-binary-utility JSON, see the script's header);
- whether the latent needs per-channel mean/std between taew2_2 and the DiT ("latent_mean",
  "latent_std" in the spec; the app uses none by default);
- whether the text chunks take a fixed 512 length (the app pads with zeros, no mask).

Tests: FastWanTest (17 tests: rope, T5 buckets, patches, timesteps, DMD math, binding rules,
tokenizer layouts, the model entry and pack names). Run locally with kotlinc 2.1 at language 2.0
against android-all 15 + onnxruntime-android 1.29.0 classes; not yet through Gradle/Robolectric.

## Live preview (branch agents/live-preview work, NOT run on a phone)

While Wan samples, every `steps/5` steps the tiny decoder turns the current guess into a small clip
(up to 9 frames, longest side 256), shown in the create screen's progress card. `SdNative.setPreview`
sets it per handle; `LivePreview` holds the state; `NoiseCheck` scores the middle frame and, after
two bad previews in a row, the screen offers to stop (it never stops by itself). Neodragon shows its
SSD-1B first frame as soon as it exists. Off in benchmarks and in Wan's self-test; toggle in
Settings > מנוע. The normal preset now also passes the tiny decoder (`tae_preview_only`).

Checked on a server through the real JNI bridge (x86, random weights, real taew2_1): previews arrive at
the right steps, the final video is byte-identical with and without previews (tiny decoder and a
random-weight full VAE), cancel from a preview works, a throwing listener is harmless.
Not checked: a healthy real Wan run's first previews (no weights there), Wan 2.2, the GPU option,
speed, heat and memory on the phone.

## LTX-Video and image edit (written, not enabled)

See docs/NEW_NPU_MODELS.md: what is there, what must be filled in, what is unverified.

## The other two models

- Wan 2.2 TI2V 5B: stable-diffusion.cpp supports it. Files: Wan2.2-TI2V-5B-Q4_K_M.gguf (QuantStack,
  3.43 GB), the same umT5 file as Wan 2.1 (hard-linked between the two packs, not downloaded twice),
  taew2_2 (23 MB). Tested on this container with sd-cli, 4 threads, tiny decoder:
  - 480×288, 17 frames, 20 steps, cfg 5, shift 5: ran (22 s/step, 8 min, 7.2 GB peak) but the
    output was colored noise, not a video. Too small for this model.
  - 480×832, 17 frames, 20 steps, cfg 6, shift 3 (the stable-diffusion.cpp example's settings):
    a clear fox walking in snow. 75 s/step, sampling 24.4 min, decode 14 s, total 25 min,
    7.2 GB peak (everything resident; the app uses run_once, which frees the text encoder first).
  So the app offers only the tested 480×832 preset. Not run through the JNI bridge or on a phone.
- MobileWan (Qualcomm): only PyTorch code + weights are public, no phone runtime. It needs our own
  ONNX export of the pruned DiT with its ReHyAT chunked attention, a QNN compile at the fixed
  480×832×81 shape, plus the umT5 encoder and the Wan 2.2 VAE on the phone. Model card: research
  only. Listed in the app as "needs conversion".

State before this: nothing had run on a phone.

## Wan on the GPU (experimental, branch agents/gpu-opencl)

Settings > מנוע > "GPU (ניסיוני)", off by default. When on, the next app start opens the phone's
OpenCL driver and Wan's video model (diffusion) runs on the Adreno GPU through ggml's OpenCL
backend; the text encoder and the decoder stay on the CPU (`backend=s:diffusion=GPUOpenCL,te=cpu,vae=cpu`).
- `vidzy_opencl_loader.cpp` (generated by `native/gen_opencl_loader.py` from
  `native/opencl_functions.txt`) stands in for libOpenCL.so, so libvidzy_sd.so has no hard
  dependency on it; with the option off it never opens the driver and ggml sees no GPU, so the
  CPU path is unchanged. If ggml starts calling a new cl* function after an sdcpp update, the link
  fails: add the name to the list and regenerate.
- Fallbacks: no driver or no GPU device: CPU from the start. Engine fails to start or a generation
  fails on the GPU: the same run goes on on the CPU, GPU skipped until restart. App dies while the
  GPU works (driver crash, ggml abort): marker file `files/gpu_in_use` turns the option off on
  the next start.
- Not tested on a phone at all. Unknown: whether the app may open the vendor libOpenCL.so on the
  S25 (needs the manifest `uses-native-library` line and the vendor's public.libraries), speed of
  Q8_0 / Q4_K on Adreno vs the CPU, memory, and how many Wan ops fall back to the CPU.
- Build: `-DVIDZY_OPENCL=OFF` builds without it.

## What was verified

- `./gradlew assembleDebug` builds (APK ~135 MB: ORT + QNN runtime for Hexagon V79 only. 88 MB of that is
  libQnnHtpPrepare.so, which compiles graphs on the device and is probably not needed for precompiled
  context binaries; removing it is a test to do on the phone, not before).
- `./gradlew testDebugUnitTest`: 8 unit tests (quantization codec uint16/uint8/fp16/int32, secret
  redaction, benchmark CSV, run record JSON) and 8 Robolectric screenshots of every screen.
- The NPU canary (`assets/canary`, built by `convert/make_canary.py`, compiled with QAIRT 2.51 for
  htp_arch 79 / soc_model 69) ran in the x86 HTP simulator with SNR 58.4 dB against fp32 CPU. The
  app's threshold is 30 dB.

## What was NOT verified

- Anything on a device. The first thing to do on the S25: Benchmark tab, "בדיקת NPU", 3 runs. It
  proves ORT 1.29 + QNN 2.51 + the EPContext wrapper path work on the phone, and gives load and
  execute times.
- The Neodragon engine end to end: never built or run on a phone (see The pack).
- `convert/make_pack.py` was tested only with synthetic qnn-context-binary-utility JSON; the
  wrapper it writes mirrors the attributes of the one ORT generated for the canary
  (EPContext, embed_mode 0, source QNNExecutionProvider, ep_sdk_version), but was never loaded
  by ORT on a phone.
- uint16 tensors are passed as INT16 OnnxJavaType (Java has no uint16); the wrapper declares them
  INT16 too. If QNN EP rejects the type mismatch against the binary's UFIXED_16, the fix is in
  `Codec.javaType` + `make_pack.onnx_type` (try UINT16 if the Java API offers it).

## Planned for later (user asked to keep these, 2026-12-18)

- **~5x faster Wan on the CPU:** a distilled Wan (few steps, no CFG, so one model pass per step
  instead of two). The user wants this, but only after the app works end to end.
  Candidate chosen and code prepared (2026-12-18): rCM Wan 2.1 1.3B, see docs/DISTILLED_WAN.md.
  Weights not converted or run yet.
- GPU (OpenCL Adreno in sd.cpp) only after the CPU path is confirmed on the phone.
- NPU accuracy: the fp16 chain check showed error building up across blocks (blocks0 chain SNR
  29 dB). Needs a look before the NPU path goes into the app.
- Thread count: cpu-speed agent set cores-2 (6 on the S25). Benchmark 6 vs 8 on the phone.
- Spectrum step cache is on the Wan 2.1 draft preset; remove it if draft quality looks worse.

## Videos tab

Every video is `files/videos/<run id>.mp4`, with `<run id>.json` (prompt, model, bench) written
after a successful run (`engine/VideoLibrary.kt`). Videos from before apk-6 have no .json; the
list falls back to the run record (the prompt there is often only a hash, so it shows
"סרטון בלי תיאור").

## The pack

Neodragon graphs come from the community port AbrahamPaulJ/neodragon-demo (Clear BSD), which runs
on an S25 Ultra (49 frames in ~24-27 s). Its compiled binaries (`<graph>_v79.bin`, QAIRT 2.49,
SM8750 only) and the host-side assets are on Hugging Face at `AbrahamPJ/neodragon-npu-s25u`,
which is **public** (BSD-3-Clause-Clear; verified 2026-12-18: 13 bins, about 8.5 GB in all,
sizes and LFS SHA-256 match `engine/Models.kt`).

Since branch agents/neodragon-npu the app downloads that repo itself (Models tab, weights first,
resumable, size + SHA-256 checked) and runs the raw bins with a direct QNN runner
(`cpp/vidzy_qnn.cpp`, ported from neodragon-demo's ndqnn.cpp, Clear BSD; Kotlin side
`engine/QnnDirect.kt`). No conversion step. `Neodragon.kt` picks the runner: a manifest with
graphs (a pack made by convert/make_pack.py) uses ORT + QNN EP (`GraphCache`), the downloaded
model uses `QnnDirectCache`.

The runner needs the QNN SDK headers at build time only (not shipped). `native/fetch_qnn_headers.py`
copies them from `$QNN_SDK_ROOT` if set, otherwise reads only `include/QNN/**` out of the public
QAIRT 2.49 Community zip with HTTP range requests and checks each file against
`native/qnn_headers_2.49.0.260730.sha256`. Without headers the build still passes, but
libvidzy_qnn.so is missing and the Neodragon card says so in Hebrew.

The old path still works: on Linux x86 with QAIRT 2.49+,

    python3 convert/make_pack.py --bins <bins> --assets <assets> --qairt <qairt-root> --out pack/neodragon-sm8750

then copy the folder to the phone and use "ייבוא חבילה מתיקייה בטלפון".

A context binary needs a runtime at least as new as its compiler: 2.49 binaries on the app's
2.51 runtime is fine. Any recompile must pin onnxruntime==1.29.0 (IR 13; newer ORT writes IR 14,
which the phone's ORT rejects).

## Memory

QNN file-mapped weights are Windows-only, so every context binary is read into RAM. `GraphCache`
keeps graphs loaded while there is room (MIN_FREE_MB 1300 before a load, KEEP_FREE_MB 1600 to
keep a released graph) and closes the least recently used. The first-frame graphs (SSD-1B) are
always closed before the MMDiT. Peak memory per stage is in every run report.

Raw QNN runner (`QnnDirectCache`, the path apk-14 ran on the S25 Ultra), changed 2026-12-20, NOT
run on the phone yet: before every load, `GraphKeep.fits` needs free RAM minus the graph's size
(file size, or what its last load really took if more) >= 1536 MB and no `lowMemory`; otherwise
kept graphs close one at a time (other graphs first, then the MMDiT stage needed last in the
s0, s1, s2 cycle; plain LRU closed the one needed next). Every keep/free decision is logged
(`qnn` area, with avail/need/open MB). onTrimMemory (RUNNING_LOW/CRITICAL, BACKGROUND+) during
a run closes the kept graphs except the one executing. Native load drops the binary's page
cache after the context exists (posix_fadvise DONTNEED); execute dequantizes straight into the
Java arrays.

Heat (Neodragon only, `ThermalGuard.NPU`): pause at status SEVERE or headroom 1.0 (battery 45 °C,
43 °C charging, as a safety net only); resume below SEVERE, 0.95 and 42 °C. If it does not cool in
3 minutes, the run goes on at a reduced pace (30 s pause before each MMDiT unit while still hot);
only CRITICAL stops it. Wan and FastWan keep `ThermalGuard.DEFAULT` and the 5-minute stop.

## Licensing

- Neodragon weights: research license (Qualcomm). Private builds only, no store release.
- Ported code: Clear BSD, attribution in docs/THIRD_PARTY.md.
- "Vidzy" is a placeholder name.

## Build environment notes

- Maven Central rate-limits (HTTP 429) the cloud containers: settings.gradle.kts and the
  Robolectric config use Google's Maven Central mirror first.
- The Android SDK needs dl.google.com. Hugging Face (huggingface.co and its download host
  us.aws.cdn.hf.co) was allowed in the environment on 2026-12-16 for the Wan tests.
- NDK 27.2.12479018 + CMake 3.31.6 are installed by sdkmanager (here and in CI).

## Editing and export (package `post`, screen `ui/EditorScreen.kt`)

Gallery > "עריכה" opens the editor on a video. Every edit makes a new file; the source is only read.

- `VideoEncoder.bitRate`: 2.8 Mbit/s at 512×320 (was 0.6), 5 at 1024×640, 12 at 1080×1920, for every engine.
- `EditSpec` (what was asked) → `Timeline.plan` (the exact list of pictures) → `Pipeline` (in-between
  pictures, then enlargement, then shape and text) → `VideoEncoder` or `GifSink`. All of it except
  `Media.kt` (codecs, text drawing), `PostModels.kt` (NPU) and `PostJobs.kt` is plain Kotlin on `Frame`
  (ARGB ints) and runs in unit tests. No new dependency: no Media3, no FFmpeg, own GIF writer.
- Decoded frames go to `cache/post/*.raw` (deleted at the end), so order and length do not cost RAM.
- Sound: the video's own track is cut, reversed, repeated and time-stretched (pitch kept) with the
  picture, then mixed with the picked song and saved as AAC.
- Continuing a video: last frame → FastWan → `JoinedSource` (drops the repeated opening, eases the colour
  over 12 frames, at most 3 continuations, counted in the video's .json).
- Models: the pack `vidzy_post` (graph names `rife*_WxH`, `up2*`, `up4*`), or Neodragon's `quicksrm2x` for
  2x. The editor shows only what is installed. Sizes and layouts are read from the graphs.
- Not verified on a phone: everything in `Media.kt`, `PostModels.kt`, `PostJobs.kt`. No RIFE or
  Real-ESRGAN file exists yet, so those paths ran only with stand-in models in the tests.

## Long videos (package `longvideo`, screen `ui/LongScreen.kt`, tab "ארוך")

10 or 20 seconds from Neodragon, 2 seconds at a time. NOT run on a phone yet.
- Flow: idea (Hebrew) > the user copies `StoryAi.message` to any AI and pastes the answer back > check the
  story > `StoryQueue` makes the parts > `Remux` joins them > the gallery tab. The app calls no AI itself.
- Prompt of a part = the fixed SCENE + the part's own action (`StoryAi.prompt`, at most 50 words; the scene is cut first).
- Each part after the first gives `GenRequest.image` the last picture of the part before (512x320, before
  enlarging, kept as PNG), so SSD-1B is skipped; frame 0 repeats it and is left out. 5 parts = 241 frames, 10 = 481.
- Against drift (`Chain.kt`): the join is matched in colour, the part leans 25% back to the video's first
  picture, and the picture given to the model is sharpened when it lost detail. Tuned on a made-up model, not on Neodragon.
- "חיבור חלק" (off by default): also hands over the previous part's last 2 units as history (`GenRequest.prior`),
  so the motion goes on; 32 new frames per part, 7 / 15 parts.
- Files: `files/long/<id>/`: story.json, partN.mp4, partN.png, first.png, joined.mp4. Saved after every part. Critical heat: waits up to
  15 minutes and tries the part again (3 times). Memory: closes the models and tries once more.
- Touched in `Neodragon.kt`: GenRequest (text, prior, tap), `TextCond`, `FrameTap`, `encodeText` moved out of `generate`,
  `encodeTexts`, three lines in `generate` (cond, prior, tap.units), the decode loop, `decodeVideo(tap)`.
- First things to check on the phone: does the join copy work (log area `long`: "copied" or "encoded again"),
  how many graph loads a second part needs, and how the picture holds up by part 5.

## Reading a CI run without the artifact

`tools/ci/report.py` prints the test count, failures and small gray copies of the screenshots into the
job log ("Tests and screenshots in the log"). Save the log (`gh api .../actions/jobs/<id>/logs`), then
`python3 tools/ci/report.py --extract job.log outdir`. Known and harmless: the "…" of a shortened
English prompt shows on the left side of the line (`Txt.short`).
