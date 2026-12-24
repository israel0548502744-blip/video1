# New NPU models: files and graph I/O

Gathered 2026-12-24 from the Hugging Face API and the files themselves (headers of the QNN context
binaries, the EPContext ONNX wrappers, the READMEs). Nothing here has run on a phone yet.
Only model files are used; no code from LLM-Hub (its code license is non-commercial).

## 1. LTX-Video 2B 0.9.8 distilled, QNN (`timmyboy26/LTX-Video-2B-0.9.8-distilled-QNN`)

- License: LTX-Video Open Weights License 0.X (use restrictions in par. 4 / Attachment A; entities with
  revenue >= $10M need a commercial license from Lightricks). Qualcomm notices in QNN_NOTICE.txt.
- Built with **QAIRT 2.50.0.260828** (v79 = Snapdragon 8 Elite / S25). The runtime libs must be 2.50
  (the app ships 2.51 for FastWan and 2.49 is Neodragon's build) -> a third runtime folder, or test
  whether 2.51 loads 2.50 binaries.
- Raw QNN context binaries (like Neodragon's), so the app's own QNN runner (libvidzy_qnn.so) can load
  them and read the I/O tensors (names, dtypes, shapes) from the binary at load time.
- Text encoder T5-XXL runs on the CPU: `calcuis/ltxv-gguf` -> `t5xxl_fp16-q4_0.gguf`
  (image to video can use the NPU encoder below instead of the CPU VAE `ltxv_0.9.5_vae_fp16.safetensors`).
- Sampling: 8 steps, CFG 1, sigmas `1.0, 0.9937, 0.9875, 0.9812, 0.975, 0.9094, 0.725, 0.4219, 0.0`.
- Developer timings on an S25 Ultra: 768x512x25 in 25.9 s (T5 6.1 s, 8 steps 15.2 s, decode 4.4 s);
  re-measured with the 2.52 runtime: 46 s. 512x320x25: 12.2 s. Not measured by us.
- Memory: the 4 chunks load as one group sharing one spill-fill buffer; free them for the decoder if
  it does not fit, reload for the next clip.

### Files for the S25 (v79), 768x512x25

| File | Bytes | SHA-256 (LFS) |
|---|---:|---|
| `ltxv_qnn_stub.safetensors` | 26911008 | 455776e3873fe4415059b490a9a78d8cfbe448106ba5649d8c73fcdffa88f5dd |
| `v79/ltxv_chunk0.bin` | 608211808 | cd1bb9b813ba207becf2213992c279a8943765fbc15452169d3caa7be2ba5e2c |
| `v79/ltxv_chunk1.bin` | 542859168 | 154966de20a10adba303c559a21173c4e6177e92ca438562df289a98b03272d3 |
| `v79/ltxv_chunk2.bin` | 542863264 | fd6c1a303fb20581f75e6601c8580f93cc1845d7726bb3f65866899b4421f427 |
| `v79/ltxv_chunk3.bin` | 545222984 | d2e8efcccb12613c52af641ba51989f7ce42483494304eeb94b056efd7b737c4 |
| `v79/ltxv_vae_768x512x25.bin` | 683989048 | a2e214749471df8babba4fee92ca89a541308ce0e1837535de6274addfdb1076 |
| `v79/ltxv_vae_enc_768x512.bin` | 236819320 | 883135ebc6d2cb268bdc60d520cd46f44f2c4c3bbaa3da5f23e1b20570cce2c0 |

(`v79/512x320x121/` holds a 5 s 512x320 variant: same names, listed in the HF tree.)

### Graph I/O names (from the binary headers; shapes are read at load time)

| Graph | Tensor names seen in the header |
|---|---|
| `ltxv_chunk0` | latent, caption, t_freq, sin, cos, mask -> context, tmod, emb (chunk 0 also holds patchify, caption and timestep projections) |
| `ltxv_chunk1`, `ltxv_chunk2` | x (in), mask, context, sin, cos, tmod -> x_out |
| `ltxv_chunk3` | x, mask, context, sin, cos, tmod, emb -> out (also holds the output head) |
| `ltxv_vae_768x512x25` | latent, temb -> video (0.9.5 decoder, decode timestep 0.05) |
| `ltxv_vae_enc_768x512` | image [1,3,512,768] in [-1,1] -> latent [1,128,16,24] (mean, before per-channel normalization; per the README) |

Input/output direction for chunks 0-3 is inferred from the name order in the header and must be
confirmed from the binary's graph info at load (QnnSystemContext_getBinaryInfo), which the runner does.

## 2. InstructPix2Pix, Snapdragon 8 Elite (`latentdivergence/instruct-pix2pix-npu-8elite`)

- License: CreativeML OpenRAIL-M (+ MIT upstream); commercial use allowed with the use restrictions.
- ORT + QNN EPContext (AI Hub, **QAIRT 2.45**), fp32 I/O, 512x512. The ONNX wrappers name `./model.bin`.
- Defaults (`edit_defaults.txt`): steps=10, sampler=dpmpp_2m_karras, text_guidance=7.5, image_guidance=1.5, negative empty.
- AI Hub time per edit on a Galaxy S25: about 8.1 s (UNet + VAE). Not measured by us.

| File | Bytes | SHA-256 (LFS) |
|---|---:|---|
| `.gitattributes` | 1519 | (small, git) |
| `LICENSE.txt` | 2104 | (small, git) |
| `README.md` | 4270 | (small, git) |
| `edit_defaults.txt` | 80 | (small, git) |
| `kind.txt` | 4 | (small, git) |
| `sampler.txt` | 15 | (small, git) |
| `text_encoder/model.onnx` | 246498019 | f01cdf2a33794a86f54020c28aaab941d9010caf882ce3ea9cbdfcb3d1ae52a2 |
| `tokenizer/merges.txt` | 524619 | (small, git) |
| `tokenizer/vocab.json` | 1059962 | (small, git) |
| `unet/model.bin` | 1743392768 | fe997627ce975cb26d4a0bfe8e46812743e690cdd593c071e65abcec49ca2c12 |
| `unet/model.onnx` | 523 | e252669c5dc14f01a11bbc2753a1ce0297c83e69c3f216919f9e6bd0669fd84a |
| `vae_decoder/model.onnx` | 99169992 | 6fc038f07bc309bc721af3e94e79ed9982568b9e6ab0ff0923d7a534ebf81cc4 |
| `vae_decoder_npu/model.bin` | 111468544 | 601201b87d23e37ed2d409eb9f522cd0043820bd0549b2baf89eb6bbf089c367 |
| `vae_decoder_npu/model.onnx` | 363 | 7b6ba3e777baf7e7d56d63745bff5dea681dc9c0fb0355c8990c7ca6df37ee05 |
| `vae_encoder/model.onnx` | 68491902 | ac2d7d4df97071d688218cb370ddc2b1068e3d7ee87ef896bfcfe4675dbd9773 |
| `vae_encoder_npu/model.bin` | 76353536 | 18042b109416f08e40cb924163527a5a10c38ac69ff9a7f61e85d397a4995463 |
| `vae_encoder_npu/model.onnx` | 341 | f58ec0c693f60876cc9b4cf366e5210435b028423af145511ec3be1b97f1296c |

### Graph I/O (README + the EPContext wrappers)

| Graph | Runs on | Inputs | Outputs |
|---|---|---|---|
| `unet` | NPU | `sample` f32 [1,8,64,64] (scaled noisy latent 4 + image latent 4), `timestep` f32 [1], `encoder_hidden_states` f32 [1,77,768] | `out_sample` f32 [1,4,64,64] (eps) |
| `vae_encoder_npu` | NPU | `sample` f32 [1,3,512,512] in [-1,1] | `latent` f32 [1,4,64,64] (posterior mean, unscaled) |
| `vae_decoder_npu` | NPU | `latent_sample` f32 [1,4,64,64] (= latent / 0.18215) | `sample` f32 [1,3,512,512] in [-1,1] |
| `text_encoder` | CPU (ORT) | `input_ids` int64 [1,77] | `last_hidden_state` [1,77,768], `pooler_output` |
| `vae_encoder`, `vae_decoder` | CPU fallback | same as the NPU halves | |

One edit: 3 UNet passes per step (full, image-only, unconditional):
`eps = e_unc + s_img*(e_img - e_unc) + s_txt*(e_full - e_img)`, x starts at N(0,1)*sigma_0 with Karras sigmas
(SD 1.x scaled-linear schedule), xs = x / sqrt(sigma^2+1); decode `x / 0.18215`.
