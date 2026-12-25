# Third-party components

## Neodragon pipeline port (engine/ClipTokenizer.kt, T5Tokenizer.kt, Scheduler.kt, LatentOps.kt, AppAssets.kt, VideoStructure.kt, the pipeline order in Neodragon.kt, and cpp/vidzy_qnn.cpp, a renamed copy of ndqnn.cpp)

From https://github.com/AbrahamPaulJ/neodragon-demo, used under the Clear BSD License:

```
The Clear BSD License

Copyright (c) 2026, the neodragon-demo contributors
All rights reserved.

Redistribution and use in source and binary forms, with or without
modification, are permitted (subject to the limitations in the disclaimer
below) provided that the following conditions are met:

     * Redistributions of source code must retain the above copyright notice,
     this list of conditions and the following disclaimer.

     * Redistributions in binary form must reproduce the above copyright
     notice, this list of conditions and the following disclaimer in the
     documentation and/or other materials provided with the distribution.

     * Neither the name of the copyright holder nor the names of its
     contributors may be used to endorse or promote products derived from this
     software without specific prior written permission.

NO EXPRESS OR IMPLIED LICENSES TO ANY PARTY'S PATENT RIGHTS ARE GRANTED BY
THIS LICENSE. THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND
CONTRIBUTORS "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT
LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A
PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR
CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL,
EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO,
PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR
BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER
IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE)
ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE
POSSIBILITY OF SUCH DAMAGE.

--------------------------------------------------------------------------------
Third-party material

Neodragon (model code and weights) is Copyright (c) Qualcomm Technologies, Inc.
and/or its subsidiaries, and is licensed under BSD-3-Clause-Clear. It is not
included in this repository; see SETUP.md. Scripts here that import or adapt it
remain subject to its terms.

The Qualcomm AI Runtime (QAIRT / QNN) SDK is not redistributed here and is
governed by Qualcomm's own license.

gradlew, gradlew.bat and gradle/wrapper/gradle-wrapper.jar are from Gradle and
are licensed under the Apache License 2.0.
```

## Neodragon NPU binaries (downloaded by the app, not in the APK)

https://huggingface.co/AbrahamPJ/neodragon-npu-s25u by Abraham Paul J: QNN context binaries
(`<graph>_v79.bin`, QAIRT 2.49, SM8750) and host assets (`assets/`), compiled from the Neodragon
weights of Qualcomm AI Research. The model card states BSD-3-Clause-Clear. Copy the model card and
license into docs/legal-evidence/ before any public release, and check the Qualcomm weights'
own terms too.

## QNN SDK headers (build time only, not committed, not shipped)

`include/QNN/**` from Qualcomm AI Runtime (QAIRT) Community 2.49.0.260730, fetched by
native/fetch_qnn_headers.py into android/app/src/main/cpp/third_party/qnn (gitignored) and used
only to compile libvidzy_qnn.so. Covered by Qualcomm's SDK license; check it before any public
release.

## Neodragon model (Qualcomm AI Research)

https://github.com/qualcomm-ai-research/neodragon. The model weights are not in this repository or the APK: they come in a model pack the user installs. License of the code:

```
Copyright (c) Qualcomm Technologies, Inc. and/or its subsidiaries. 
 
Redistribution and use in source and binary forms, with or without
modification, are permitted (subject to the limitations in the
disclaimer below) provided that the following conditions are met:
 
    * Redistributions of source code must retain the above copyright
      notice, this list of conditions and the following disclaimer.
 
    * Redistributions in binary form must reproduce the above
      copyright notice, this list of conditions and the following
      disclaimer in the documentation and/or other materials provided
      with the distribution.
 
    * Neither the name of Qualcomm Technologies, Inc. nor the names of its
      contributors may be used to endorse or promote products derived
      from this software without specific prior written permission.
 
NO EXPRESS OR IMPLIED LICENSES TO ANY PARTY'S PATENT RIGHTS ARE
GRANTED BY THIS LICENSE. THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT
HOLDERS AND CONTRIBUTORS "AS IS" AND ANY EXPRESS OR IMPLIED
WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED WARRANTIES OF
MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE DISCLAIMED.
IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE FOR
ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL
DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE
GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER
IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR
OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN
IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.```

## stable-diffusion.cpp and ggml (native, built from source into libvidzy_sd.so)

stable-diffusion.cpp by leejet, commit 25168e5e7ed004ebe3de90a877b0b1bd98217a91, MIT License,
Copyright (c) 2023 leejet. It includes ggml (leejet/ggml fork), MIT License, Copyright (c) 2023-2026
The ggml authors. The sources are fetched by native/fetch_sdcpp.sh and are not in this repository;
the full MIT text ships with them (LICENSE, ggml/LICENSE) and must be shown in the app before a
public release.

## OpenCL headers (build only, for the experimental GPU option)

KhronosGroup/OpenCL-Headers at 2e30669d48718fd460f085b4b35b160dad51ce9d (v2025.06.13), fetched
by `native/fetch_sdcpp.sh` into `app/src/main/cpp/third_party/opencl-headers`, Apache License 2.0
(https://github.com/KhronosGroup/OpenCL-Headers/blob/main/LICENSE). Only used to compile; nothing
from it is shipped except what the compiler takes from the headers. The OpenCL driver itself
is the phone's own (`libOpenCL.so`), opened at run time only when the GPU option is on.
ggml's OpenCL backend (`ggml/src/ggml-opencl`, MIT, part of ggml above) is compiled in with its
kernels embedded.

## Wan model files (downloaded by the app, not in the APK)

| file | source | license (per the Hugging Face / GitHub page, to be confirmed with evidence) |
|---|---|---|
| Wan2.1-T2V-1.3B-Q8_0.gguf | samuelchristlie/Wan2.1-T2V-1.3B-GGUF (a GGUF of Wan-AI/Wan2.1-T2V-1.3B) | Apache-2.0 |
| umt5-xxl-encoder-Q4_K_M.gguf | city96/umt5-xxl-encoder-gguf (google/umt5-xxl encoder) | Apache-2.0 |
| wan_2.1_vae.safetensors | Comfy-Org/Wan_2.1_ComfyUI_repackaged (Wan-AI VAE) | Apache-2.0 (Wan) |
| taew2_1.safetensors | madebyollin/taehv | MIT, Copyright (c) 2025 Ollin Boer Bohan |

Before any public release, copy each license page into docs/legal-evidence/.

## FastWan 2.2 TI2V 5B on the NPU (downloaded by the app, not in the APK)

Pack: latentdivergence/fastwan22-ti2v-5b-i2v-npu-8elite-49f on Hugging Face, pinned to commit
2f7ca459320ba4a694377ff446a56902d7ff9d4a (35 files, 12,709,466,478 bytes, SHA-256 of each file in
engine/Models.kt). Its NOTICE file lists (to be confirmed with evidence before any release):

| part | source | license |
|---|---|---|
| DiT (dit/p0, c0..c9: QNN HTP context binaries, w8a16, QAIRT 2.51) | FastWan2.2-TI2V-5B (FastVideo / Hao AI Lab), based on Wan2.2-TI2V-5B (Wan-AI / Alibaba) | Apache-2.0 |
| text encoder (text/: int8 ONNX chunks, int8 embedding, vocabulary) | google/umt5-xxl | Apache-2.0 |
| tiny autoencoder (tae/tae_enc.onnx, tae_dec.onnx) | madebyollin/taehv (taew2_2) | MIT, Copyright (c) 2025 Ollin Boer Bohan |
| conversion (static ONNX export, AI Hub compile, int8 text chunks, ONNX taew2_2) | Latent Divergence, 2026 | Apache-2.0 (per the pack's LICENSE) |

The app's own code for it (engine/FastWanEngine.kt, FastWanMath.kt, FastWanBind.kt, UmT5Tokenizer.kt)
is written from the model card, diffusers' Wan code and the T5 paper's bucket formula; no code was
copied from the pack. Apache-2.0 asks to keep the NOTICE text: show it in the app's about/licenses
screen before release, and copy LICENSE, LICENSE-taehv and NOTICE into docs/legal-evidence/.

## Rubik font (app/src/main/res/font/rubik.ttf)

Copyright 2015 The Rubik Project Authors. SIL Open Font License 1.1 (https://openfontlicense.org).

## Libraries

- ONNX Runtime (onnxruntime-android-qnn 1.29.0): MIT License, Microsoft.
- Qualcomm AI Engine Direct / QNN runtime (com.qualcomm.qti:qnn-runtime 2.51.0): Qualcomm's QNN license (redistribution of the runtime libraries in apps is allowed under its terms; check before any public release).
- AndroidX, Jetpack Compose, Kotlin coroutines: Apache License 2.0.

## LTX-Video 2B 0.9.8 distilled, NPU files (to be downloaded by the app, not in the APK; not enabled yet)

https://huggingface.co/timmyboy26/LTX-Video-2B-0.9.8-distilled-QNN: Lightricks' LTX-Video converted, quantized and
compiled for Qualcomm NPUs by its author. LTX-Video Open Weights License: use restrictions are passed on to users
(`terms` in engine/NewModels.kt, `LICENSE.txt` in the pack); entities with $10M or more yearly revenue need a paid license
from Lightricks. The app's engine is written from the published model and the Apache-2.0 implementation in Hugging Face
diffusers; no code of LLM-Hub (non-commercial license) is used. Text encoder: T5-XXL as GGUF from calcuis/ltxv-gguf,
whose page says only "license: other": check it before any public release.

## InstructPix2Pix, NPU files (to be downloaded by the app, not in the APK; not enabled yet)

https://huggingface.co/latentdivergence/instruct-pix2pix-npu-8elite, listed as CreativeML OpenRAIL-M (use restrictions passed
on as above); its card says the upstream InstructPix2Pix weights are MIT.

## Distilled Wan models on the CPU (downloaded by the app, not in the APK)

- rCM Wan 2.1 T2V 1.3B: weights from https://huggingface.co/worstcoder/rcm-Wan (Apache-2.0 per the
  model card; unofficial reproduction of NVlabs/rcm, Apache-2.0), converted to GGUF here
  (`tools/rcm/convert_rcm.py`, own code). Not hosted yet. Evidence: docs/legal-evidence/rcm-wan21-1.3b.md.
- FastWan 2.2 TI2V 5B: FastVideo's weights (Apache-2.0) as the Q6_K GGUF of
  https://huggingface.co/PatiPix/FastWan2.2-TI2V-5B-GGUF (Apache-2.0). Evidence:
  docs/legal-evidence/fastwan22-ti2v-5b-cpu.md.
