# FastWan 2.2 TI2V 5B on the CPU (model "FastWan 2.2 TI2V 5B (מעבד)", id fastwan22_ti2v_5b_cpu)

Checked 2026-12-25 by the build session. Evidence for the later license review (CLAUDE.md), not a
legal opinion.

| part | source | license | evidence |
|---|---|---|---|
| FastWan weights (original) | https://huggingface.co/FastVideo/FastWan2.2-TI2V-5B-FullAttn-Diffusers, commit `3e187042a324f6f5fb68fd22110a78725253de8f`; `transformer/diffusion_pytorch_model.safetensors` 9,999,660,080 bytes, sha256 `a1cf4acd5d0242ca0cad68e115064f4ac7e748686c9cf0da050ce87decc6b9bf` (full download matched) | Apache-2.0 | README.md at that commit starts with `license: apache-2.0`. |
| FastVideo code (not used by the app; only its published sampling schedule) | https://github.com/hao-ai-lab/FastVideo, commit `59bc24d5e2b18149eb507d0e030b5468937a7a3f` | Apache-2.0 | `LICENSE` is the Apache License 2.0 text, sha256 `5c7f173199fd7fb3cc83d86d24f3541e8ae0cb8c16e912ca519ed6a1435bd8f3`. |
| GGUF the app downloads: `FastWan2.2-TI2V-5B-Q6_K.gguf` (saved as `Wan2.2-TI2V-5B-FastWan-Q6_K.gguf`) | https://huggingface.co/PatiPix/FastWan2.2-TI2V-5B-GGUF, commit `8dd948e84ba5342cf3bf1cc0fcb3ce654100a611`; 4,141,808,800 bytes, sha256 `219b7707993aab360e4b187e2a652a67831bab396f4c6e053a0dfaf40cce172f` (full download matched) | Apache-2.0 | Card metadata `license: apache-2.0`, `base_model: FastVideo/FastWan2.2-TI2V-5B-FullAttn-Diffusers`; the repo carries a `LICENSE` file: the Apache License 2.0 text, 11,358 bytes, sha256 `cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30`. Its README: made from the FastVideo file above at revision 3e187042 with `sd-cli -M convert --type q6_K`, "No training or fine-tuning", and credits Wan-AI and the FastVideo team. |
| base model Wan 2.2 TI2V 5B | Wan-AI/Wan2.2-TI2V-5B | Apache-2.0 | same as the Wan 2.2 pack already in the app |
| alternative not shipped: `Wan2.2-TI2V-5B-FastWan-Q4_K.gguf` | made here from the FastVideo file with `sd-cli -M convert --type q4_K` (25168e5); 2,848,409,856 bytes, sha256 `14944c1ce2cc282f6dd02bc8e55519b84377617db9445db0676b6c8b27c70699` | Apache-2.0 (derivative) | not hosted anywhere |
| umT5-XXL encoder, taew2_2, stable-diffusion.cpp | as for Wan 2.2 | Apache-2.0 / MIT | unchanged, see docs/THIRD_PARTY.md |

Other GGUF conversions seen on Hugging Face (2026-12-25): Green-Sky/FastWan2.2-TI2V-5B-FullAttn-GGUF
(q6_k, q8_0; `license: apache-2.0`, README has no provenance). No Q4_K conversion exists there.
