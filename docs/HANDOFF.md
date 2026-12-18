# Handoff

## Milestones

| build | what | verified |
|---|---|---|
| apk-1 | app, Neodragon engine, benchmark, reports, NPU canary | CI build + 16 tests + screenshots; not on a phone |
| apk-2 | heat guard (battery 42/40 °C, headroom 0.95, resume <39 °C/0.85), resume after kill, memory watcher (60 MB), OOM handling, NPU check in a separate process, stoppable benchmark, Hebrew release notes | CI build + 23 tests + screenshots; not on a phone |
| (phone) | apk-2 on the S25: benchmark, NPU check, 3 runs | **on the phone**: 3/3 passed, cold 306 ms, warm 162-169 ms, load 112 ms, 20 runs 12 ms, peak 241 MB (user's screenshots, 2026-12-16) |
| apk-3 | Wan 2.1 1.3B and Wan 2.2 5B on the CPU via stable-diffusion.cpp; model cards for all four models; model picker in create/benchmark. First build in the public repo israel0548502744-blip/video1 (CI counts from 3 there) | CI build + 27 tests; JNI bridge run for real on x86 with the real model (see below); not on a phone |

The NPU path (ORT 1.29 + QNN 2.51 + EPContext wrapper) is proven on the S25 by the canary.
Neodragon itself has not run (no pack: waiting for access to the private binaries).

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
- The Neodragon engine end to end: no pack exists yet (see below).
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
~7.9 GB) are on Hugging Face at `AbrahamPJ/neodragon-npu-s25u`, which is a **private** repo:
access must be requested from the author. The host-side assets (pipeline_config.json, *.ndw,
tokenizer files) are produced by their `work/export/export_app_assets.py` and
`export_video_structure.py` from the Neodragon weights; they are not committed in their repo.

To build: a Linux x86 machine with QAIRT 2.49+ installed, then

    python3 convert/make_pack.py --bins <bins> --assets <assets> --qairt <qairt-root> --out pack/neodragon-sm8750

Host the folder (any static HTTPS server) and paste its URL in the Models tab, or copy it to the
phone and use "ייבוא מהטלפון".

A context binary needs a runtime at least as new as its compiler: 2.49 binaries on the app's
2.51 runtime is fine. Any recompile must pin onnxruntime==1.29.0 (IR 13; newer ORT writes IR 14,
which the phone's ORT rejects).

## Memory

QNN file-mapped weights are Windows-only, so every context binary is read into RAM. `GraphCache`
keeps graphs loaded while there is room (MIN_FREE_MB 1300 before a load, KEEP_FREE_MB 1600 to
keep a released graph) and closes the least recently used. The first-frame graphs (SSD-1B) are
always closed before the MMDiT. Peak memory per stage is in every run report.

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
