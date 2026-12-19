# Distilled Wan 2.1 1.3B (rCM): 2–4 steps, no CFG

Status (2026-12-18): code ready, weights not converted, never run. `Models.WAN21_RCM` is listed as
"needs conversion" and is not on the create screen.

## Why
Today Wan 2.1 runs 10–20 Euler steps with CFG 6, i.e. two model passes per step (draft: ~14 passes
with the Spectrum cache, normal: 40). rCM is distilled for 1–4 steps with no CFG, one pass per step.

| Preset | Passes | vs today |
|---|---|---|
| Wan 2.1 draft (256×256, 10 steps, cfg 6, cache) | ~14 | – |
| rCM fast draft (256×256, 2 steps, cfg 1) | 2 | ~7x fewer |
| Wan 2.1 normal (416×240, 20 steps, cfg 6) | 40 | – |
| rCM fast (416×240, 4 steps, cfg 1) | 4 | ~10x fewer |

Sampling only; loading, the text encoder and the decoder do not get faster.

## Weights
- Source: https://huggingface.co/worstcoder/rcm-Wan, file `rCM_Wan2.1_T2V_1.3B_480p.pt` (2.84 GB, bf16).
  Repo tagged Apache-2.0; it is the reproduction (Tsinghua) used by https://github.com/NVlabs/rcm (Apache-2.0).
  No SHA-256 is published: record the one you download.
- Bidirectional (not the `Causal_rCM_*` files, which need a KV cache that sdcpp does not have).
- Trained at 480p (832×480), 77 frames. Our presets are smaller; quality there is unknown.

## Sampler
Reference: `rcm/inference/wan2pt1_t2v_rcm_infer.py`. TrigFlow times `[atan(80), 1.5, 1.4, 1.0, 0]`
(first `steps` of the middle ones), mapped with `t = sin(a)/(cos(a)+sin(a))`, then
`x = (1 - t_next)·(x − t·v) + t_next·noise`. That is sdcpp's `lcm` sampler on a flow model with
explicit sigmas, so: `--sampling-method lcm --cfg-scale 1 --sigmas 0.98765,0.93378,0.85290,0.60898,0`
(4 steps) or `--sigmas 0.98765,0.93378,0` (2 steps). Explicit sigmas bypass the flow shift.
In the app: `FewStep.rcmSigmas()`, passed through the new `F` (float list) engine option type.

## Build-session steps
1. Download `rCM_Wan2.1_T2V_1.3B_480p.pt`; note its size and SHA-256.
2. `python3 -I tools/rcm/convert_rcm.py rCM_Wan2.1_T2V_1.3B_480p.pt wan21_rcm.safetensors --reference wan2.1_t2v_1.3B_fp16.safetensors`
   (reference = Comfy-Org/Wan_2.1_ComfyUI_repackaged split_files/diffusion_models). It must print no problems.
   It loads with `weights_only=True`; if that fails, stop and report rather than loading pickled code.
3. `sd-cli -M convert --diffusion-model wan21_rcm.safetensors --type q8_0 -o Wan2.1-T2V-1.3B-rCM-Q8_0.gguf` (~1.5 GB).
4. Server check, same prompt and seed as a normal Wan 2.1 run:
   `sd-cli -M vid_gen --diffusion-model Wan2.1-T2V-1.3B-rCM-Q8_0.gguf --vae wan_2.1_vae.safetensors --t5xxl umt5-xxl-encoder-Q4_K_M.gguf -p "a red fox running through snow" --sampling-method lcm --steps 4 --cfg-scale 1 --sigmas 0.98765,0.93378,0.85290,0.60898,0 -W 416 -H 240 --video-frames 17 --fps 16 -o rcm.avi -s 42`
   Also 832×480, 33 frames (its training size) and the 256×256 2-step draft. Look at the frames.
   If 4 steps look noisy, try `--sigmas 0.99938,0.93378,0.85290,0.60898,0` (sigma_max 1600, the README's
   "higher quality, less variety" option).
5. Host the GGUF (the user decides where), then in `Models.kt` set
   `files = listOf(RemoteFile(RCM_GGUF_NAME, url, size, sha256)) + WAN21.files.drop(1)`,
   availability `DOWNLOAD` after a real run on the phone, and add it to `creatable`.

## Fallbacks checked
- CausVid bidirect2 1.3B LoRA (Kijai/WanVideo_comfy, 91 MB): works as a LoRA, but CausVid weights are
  CC BY-NC-SA 4.0 (non-commercial). Testing only.
- Self-Forcing DMD 1.3B (gdhe17/Self-Forcing, Apache-2.0): trained causal with a KV cache; running it
  bidirectionally is unofficial.
- FastWan2.1-T2V-1.3B (FastVideo, Apache-2.0, 3 steps): trained with video sparse attention, which
  sdcpp lacks; quality with full attention unknown.
- lightx2v step/CFG distill: Wan 2.1 T2V only for 14B.
- For the Wan 2.2 5B model, sdcpp documents FastWan2.2-TI2V-5B-FullAttn (Apache-2.0): lcm, 3 steps,
  cfg 1, sigmas `1,0.757,0.522,0` (docs/models/wan.md at our pinned commit). Same code path works.
