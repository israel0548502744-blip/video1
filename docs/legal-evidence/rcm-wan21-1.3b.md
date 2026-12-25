# rCM Wan 2.1 T2V 1.3B (model "Wan 2.1 1.3B מהיר (rCM)", id wan21_1_3b_rcm)

Checked 2026-12-25 by the build session. This is evidence collected for the later license review
(CLAUDE.md), not a legal opinion.

| part | source | license | evidence |
|---|---|---|---|
| rCM weights `rCM_Wan2.1_T2V_1.3B_480p.pt` | https://huggingface.co/worstcoder/rcm-Wan, commit `142d77a331f1516fea772607c1bf25a2785a2505`; file 2,838,262,729 bytes, sha256 `3baa20e8e64c7f1ee6e4a377f5a04b8e4d193e0a1a1241814879a004fd77370a` (matches the LFS hash, full download) | Apache-2.0 (model card metadata) | README.md at that commit starts with `license: apache-2.0`, `base_model: Wan-AI/Wan2.1-T2V-1.3B, ...`, and says: "This repo holds unofficial rCM and Causal-rCM models for Wan, reproduced by Tsinghua University." The repo has no LICENSE file of its own; the license is the card's metadata only. |
| rCM code and method (sampler schedule only; no code copied into the app) | https://github.com/NVlabs/rcm, commit `ed3cb14dd936f92cdc9f9381af7369991509b41f` (2026-06-26) | Apache-2.0 | `LICENSE.txt` is the Apache License 2.0 text, sha256 `7382b1cf711e7a7c7af9816e0e07b49b91e7149b7c6d347225f98800fcb1f1c2`. Its README downloads this exact checkpoint name (`--dit_path assets/checkpoints/rCM_Wan2.1_T2V_1.3B_480p.pt`). The app re-implements the schedule from `rcm/inference/wan2pt1_t2v_rcm_infer.py` (`mid_t = [1.5, 1.4, 1.0]`, `sigma_max` 80) in `engine/FewStep.kt`. |
| base model Wan 2.1 T2V 1.3B | Wan-AI/Wan2.1-T2V-1.3B | Apache-2.0 | same as the Wan 2.1 pack already in the app |
| converted file `Wan2.1-T2V-1.3B-rCM-Q8_0.gguf` | made here: `tools/rcm/convert_rcm.py` (renames nothing but the `net.` prefix and reshapes the patch embedding) + `sd-cli -M convert --type q8_0` at stable-diffusion.cpp 25168e5; 1,519,451,808 bytes, sha256 `4e5ab165dd0e0006be92115da8f135d1f3a1d6a7407da1f1656439b97489b5ab` | Apache-2.0 (derivative of the above) | Redistribution under Apache-2.0 needs the license text and a notice that the file was converted (section 4): put both in the README of wherever it is uploaded. |
| umT5-XXL encoder, Wan 2.1 VAE, taew2_1, stable-diffusion.cpp | as for Wan 2.1 | Apache-2.0 / MIT | unchanged, see docs/THIRD_PARTY.md |

Open questions for the review: the weights are an unofficial reproduction; the card's metadata is the
only license statement (no LICENSE file, no statement about the training data, which the NVlabs README
says is synthesized with Wan 2.1 14B from VidProM-derived prompts).
