# Distilled Wan on the CPU: rCM Wan 2.1 1.3B and FastWan 2.2 TI2V 5B

Status (2026-12-25): both converted/downloaded and run for real on the x86 server (sd-cli and the
app's JNI bridge). **Neither has run on a phone.**

| model | in the app | why |
|---|---|---|
| FastWan 2.2 TI2V 5B (CPU), `Models.FASTWAN_CPU` | downloadable, on the create screen ("Wan 2.2 מהיר") | uses an existing public GGUF (PatiPix, pinned commit); no upload needed |
| rCM Wan 2.1 1.3B, `Models.WAN21_RCM` | listed with the chip "ממתין להעלאה", not on the create screen | the converted GGUF exists only on the build server; someone has to upload it (below) |

## Server results (Xeon 2.1 GHz, 4 threads, AVX-512; sd-cli at the pin 25168e5, tiny decoder, seed 42, "a red fox running through snow")

Peak RSS is with everything resident (sd-cli loads the text encoder and the video model together; the
app's run_once frees the 3.66 GB text encoder before sampling, so the phone should need less).

| run | s/step | sampling | decode | total | peak RSS | frames |
|---|---|---|---|---|---|---|
| rCM 256×256×17, 2 steps (preset "טיוטה מהירה") | 37 | 74 s | 8 s | 100 s | 5.35 GB | clear fox in snow, a little soft |
| rCM 416×240×17, 4 steps (preset "מהיר") | 51 | 204 s | 14 s | 254 s | 5.35 GB | clear fox running in snow, sharp |
| rCM 320×576×17, 4 steps (preset "לאורך") | 101 | 404 s | 26 s | 450 s | 6.27 GB | clear fox running towards the camera |
| FastWan Q6_K (PatiPix) 480×832×13, 3 steps (preset "רגיל") | 37 | 111 s | 11 s | 140 s | 7.15 GB | clear fox walking in snow, sharp |
| FastWan Q4_K (ours) 480×832×13, 3 steps | 29 | 89 s | 10 s | 116 s | 6.58 GB | clear fox in snow, same quality to the eye |
| FastWan Q4_K 320×576×13, 3 steps | 15 | 46 s | 5 s | 70 s | 6.62 GB | a fox, but blotchy with stray artifacts: not offered |

For comparison, today's Wan 2.1 draft (256×256, 10 steps, cfg 6) took 9 min here and Wan 2.2 5B
(480×832×17, 20 steps, cfg 6) 25 min. Frame strips: `/home/user/wanhf/rcm/frames/`,
`/home/user/wanhf/fastwan22/frames/` (build server only).

JNI bridge check (host build of `vidzy_sd.cpp` + a Java harness, as WanEngine calls it: run_once +
mmap, the presets' own `sample.sigmas=F:` option, live preview on, 4 threads):

| run | s/step | total | peak RSS | frames |
|---|---|---|---|---|
| rCM 256×256×17, 2 steps, `sample.sigmas=F:0.98765,0.93378,0.00000` | 28.6 | 81 s | 3.14 GB | the same fox as sd-cli, 2 previews |
| FastWan Q6_K 480×832×13, 3 steps, `sample.sigmas=F:1.00000,0.75700,0.52200,0.00000` | 35 | 128 s | 4.38 GB | the same fox as sd-cli, 3 previews (30×52) |

run_once frees the text encoder before sampling, so the app's peak is far below sd-cli's.

## rCM Wan 2.1 T2V 1.3B

- Source: https://huggingface.co/worstcoder/rcm-Wan @`142d77a3`, `rCM_Wan2.1_T2V_1.3B_480p.pt`,
  2,838,262,729 bytes, sha256 `3baa20e8e64c7f1ee6e4a377f5a04b8e4d193e0a1a1241814879a004fd77370a`.
  Bidirectional (not the `Causal_rCM_*` files, which need a KV cache sd.cpp lacks).
- Convert (no torch needed; numpy, plus `gguf` for the reference check):

      python3 -I tools/rcm/convert_rcm.py rCM_Wan2.1_T2V_1.3B_480p.pt wan21_rcm_1.3b.safetensors \
          --reference Wan2.1-T2V-1.3B-Q8_0.gguf
      sd-cli -M convert --diffusion-model wan21_rcm_1.3b.safetensors --type q8_0 -t 4 \
          -o Wan2.1-T2V-1.3B-rCM-Q8_0.gguf

  The checkpoint holds `net.*` weights (bf16) plus 4 training counters (`net.accum_*`, dropped); the
  patch embedding is a Linear `[1536, 64]`, reshaped to Wan's Conv3d `[1536, 16, 1, 2, 2]`. Result: 825
  tensors with exactly the names and shapes of samuelchristlie's Wan2.1-T2V-1.3B-Q8_0.gguf (the
  converter writes them with a `model.diffusion_model.` prefix, which sd.cpp strips).
  Output: 1,519,451,808 bytes, sha256 `4e5ab165dd0e0006be92115da8f135d1f3a1d6a7407da1f1656439b97489b5ab`
  (kept at `/home/user/wanhf/rcm/Wan2.1-T2V-1.3B-rCM-Q8_0.gguf`). The conversion is reproducible: a
  second run from the .pt gave the same bytes (same SHA-256).
- Sampler: the reference script (`rcm/inference/wan2pt1_t2v_rcm_infer.py`) uses TrigFlow times
  `[atan(80), 1.5, 1.4, 1.0, 0]` (first `steps` middle values) mapped with `t = sin/(cos+sin)` and the
  step `x = (1 - t_next)(x - t v) + t_next·noise`: sd.cpp's `lcm` sampler with explicit sigmas, cfg 1:
  4 steps `--sigmas 0.98765,0.93378,0.85290,0.60898,0`, 2 steps `--sigmas 0.98765,0.93378,0`.
  In the app: `FewStep.rcmSigmas()` through the native `F` option type.

### Upload (the one manual step left)

1. Create a Hugging Face model repo you control (e.g. `<you>/vidzy-wan21-rcm-gguf`), license Apache-2.0.
2. Upload `Wan2.1-T2V-1.3B-rCM-Q8_0.gguf` from `/home/user/wanhf/rcm/` with a README saying: converted
   from worstcoder/rcm-Wan `rCM_Wan2.1_T2V_1.3B_480p.pt` (commit 142d77a3) with tools/rcm/convert_rcm.py
   and sd-cli 25168e5 `--type q8_0`, no retraining; Apache-2.0 text attached (license section 4).
3. Check the hash Hugging Face shows equals `4e5ab165…b5ab` and the size 1,519,451,808.
4. In `engine/Models.kt` set `RCM_GGUF_URL = "https://huggingface.co/<repo>/resolve/<commit>/Wan2.1-T2V-1.3B-rCM-Q8_0.gguf"`
   (pin the commit). The model then becomes downloadable and shows on the create screen; the test
   `rcmWaitsForItsUpload` switches to checking that. Size and SHA-256 are already in Models.kt.

If the file is ever rebuilt, check its hash: if it differs, update size and SHA-256 too.

## FastWan 2.2 TI2V 5B on the CPU

- Weights the app downloads: https://huggingface.co/PatiPix/FastWan2.2-TI2V-5B-GGUF @`8dd948e8`,
  `FastWan2.2-TI2V-5B-Q6_K.gguf`, 4,141,808,800 bytes, sha256 `219b7707…172f` (full download matched),
  saved in the pack as `Wan2.2-TI2V-5B-FastWan-Q6_K.gguf` (WanEngine picks the file whose name starts
  with "Wan"; sd.cpp itself detects the model from the weights). Made from
  FastVideo/FastWan2.2-TI2V-5B-FullAttn-Diffusers @`3e187042` (Apache-2.0).
- Sampler: sd.cpp's documented preset (docs/models/wan.md at the pin): lcm, 3 steps, cfg 1, sigmas
  `1,0.757,0.522,0` (`FewStep.FASTWAN_SIGMAS`). Text to video only in the app (the engine call has no
  start picture).
- Not shipped, smaller alternative: our own Q4_K (`sd-cli -M convert --diffusion-model
  transformer/diffusion_pytorch_model.safetensors --type q4_K`, diffusers names kept, sd.cpp maps them):
  2,848,409,856 bytes, sha256 `14944c1ce2cc282f6dd02bc8e55519b84377617db9445db0676b6c8b27c70699`, at
  `/home/user/wanhf/fastwan22/Wan2.2-TI2V-5B-FastWan-Q4_K.gguf`. 1.3 GB smaller download, ~0.6 GB lower
  peak and ~20% faster per step on the server, same look. Nobody hosts a Q4_K, so using it needs the
  same upload as rCM; then swap the first file of `FASTWAN_CPU` (name `Wan2.2-TI2V-5B-FastWan-Q4_K.gguf`,
  size, sha256, URL) and fix the test `fastWanOnTheCpuUsesTheDocumentedPreset`.

## Fallbacks checked earlier (2026-12-18)
- CausVid bidirect2 1.3B LoRA (Kijai/WanVideo_comfy): CC BY-NC-SA 4.0 (non-commercial). Testing only.
- Self-Forcing DMD 1.3B (gdhe17/Self-Forcing, Apache-2.0): causal with a KV cache; bidirectional use is unofficial.
- FastWan2.1-T2V-1.3B (FastVideo, Apache-2.0, 3 steps): trained with video sparse attention, which sd.cpp lacks.
- lightx2v step/CFG distill: Wan 2.1 T2V only for 14B.
