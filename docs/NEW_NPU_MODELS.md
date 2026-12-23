# LTX-Video and image edit on the NPU

Three models written on 2026-12-23, **not downloadable yet**: no model file was opened and nothing ran on a phone.
Each is one entry in `engine/NewModels.kt`; removing the entry removes the model and nothing else.

| id | model | what | files (rounded sizes from the model pages, read 2026-12-23) |
|---|---|---|---|
| `ltxv_2b_098_npu` | LTX-Video 2B 0.9.8 distilled | text or picture to video, 768×512, 25 frames | `v79/`: 4 chunks (608+543+543+545 MB), decoder 684 MB, picture encoder 237 MB |
| `ltxv_2b_098_npu_5s` | same | 512×320, 121 frames (5 s) | `v79/512x320x121/`: 4 chunks (679+660+660+669 MB), decoder 1.17 GB, picture encoder 467 MB |
| `instruct_pix2pix_npu` | InstructPix2Pix | picture + instruction to picture, 512×512 | whole repo 2.35 GB; the UNet is 1.74 GB |

Both LTX sizes also need the T5-XXL text encoder (`t5xxl_fp16-q4_0.gguf`, 2.9 GB, meant to be shared by `Packs.shareFrom`).

## To make them real (needs huggingface.co)

1. File lists: `python3 tools/ltx/hf_files.py ltx` (then `ltx5s`, `edit`) prints `files = listOf(...)` with exact
   sizes and SHA-256 at a pinned commit. Paste into `NewModels.kt`. A wrong name stops with the repo's real list.
2. Latent statistics: `python3 tools/ltx/latent_stats.py <url of an LTX VAE or full LTX .safetensors> >
   android/app/src/main/assets/ltx/ltx_latent_stats.json` (create the folder). It reads only a few KB by byte range.
   Without this file LTX stops with a clear message.
3. Tensor names: look at the QNN binaries with `qnn-context-binary-utility` for the points below. The app reads
   names and shapes from the files and logs `bind ...` on the first pass; anything unclear is an error that names the tensor.
4. Set `availability = Availability.DOWNLOAD`. The create screen then offers the model by itself.
5. Phone run, then the status text.

## What to check in the LTX files

`ltx_spec.json` in the pack folder overrides these guesses without a new app version:

| key | default | check |
|---|---|---|
| `bind` | matched by name and size | `{"ltxv_chunk1.x": "ltxv_chunk0.y"}` or `"role:TEXT"` |
| `final` | the last chunk's only output of N×128 | |
| `timestep_scale` | tries 1000, then 1 | the first step's answer must resemble the noise (correlation ≥ 0.35), or the run stops |
| `app_normalizes` | true | the page says the picture encoder gives latents *before* per-channel normalization. That the decoder *takes* them that way too is a guess |
| `rope_fps` | 24 | only matters if the rotary tables are an input |
| `decode_timestep`, `decode_noise` | 0.05, 0.025 | the page gives 0.05; 0.025 is the default of diffusers' long LTX pipeline |

Text length and mask come from chunk 0's own inputs. If there is no mask input, the padding is encoded too.
If the timestep is a single value for the whole video, a start picture is refused with a message.

## NPU runtime versions

The app ships QNN runtime 2.51. LTX files: QAIRT 2.50.0.260828. Image edit: 2.45. The LTX page says the runtime must match, but
also gives 8 Elite times re-measured on 2.52. `QnnVersion` reads the version inside the first file and refuses only files *newer*
than the runtime; both versions are logged. Image edit goes through ONNX Runtime without this check. If 2.51 does not load
them, the choices are a second runtime folder or recompiling. Neodragon (2.49) is not touched.

## Memory (not measured)

The 4 LTX chunks are about 2.2 GB on disk (2.7 GB for 5 s). They load as separate contexts, without the shared spill-fill buffer
the page describes, so they may take more RAM than there. `GraphKeep` closes and reloads chunks when RAM is short.

## What was tested

- JVM tests written: rope, coordinates, steps, sampler and noise levels against `tools/ltx/reference.py`; wiring rules; decoder
  windows; layouts; versions; and the LTX path with stand-in graphs (`LtxPipelineTest`). They passed on 2026-12-23 in a cloud container with
  kotlinc and stand-ins for the app's log package and Robolectric's runner, not through Gradle.
- `latent_stats.py` and `hf_files.py` ran against a small local server with made-up files, not against Hugging Face.
- T5 through its JNI bridge on x86 with a tiny made-up file, against a numpy T5 (`tools/ltx/t5_host_test`): they agree. Not with the
  real 2.9 GB file, and not on ARM.
- Not tested: any real model file, the QNN header reader (`vidzy_qnn_info.cpp`), the image-edit engine's
  ONNX Runtime part, the screens, speed, memory, picture quality.

## Licenses

- LTX-Video Open Weights License (Lightricks): commercial use is free under $10M yearly revenue; the use restrictions
  (Attachment A) must be passed on, recipients get the license, changed files are marked, and output must be said to be machine
  made. So: `terms` on the model card in the app, `LICENSE.txt` in the pack, and an "AI" label on every LTX frame (`AiMark`).
- InstructPix2Pix: CreativeML OpenRAIL-M (Stable Diffusion 1.5) with use restrictions, also shown in the app; its card says MIT upstream.
- LLM-Hub, which made the LTX files, is under a non-commercial license. None of its code was read or used.
- The Hebrew terms were written from a summary of the licenses, not from their full text. Before selling the app, compare them.
