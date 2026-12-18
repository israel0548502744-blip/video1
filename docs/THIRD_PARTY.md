# Third-party components

## Neodragon pipeline port (engine/ClipTokenizer.kt, T5Tokenizer.kt, Scheduler.kt, LatentOps.kt, AppAssets.kt, VideoStructure.kt, and the pipeline order in Neodragon.kt)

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

## Rubik font (app/src/main/res/font/rubik.ttf)

Copyright 2015 The Rubik Project Authors. SIL Open Font License 1.1 (https://openfontlicense.org).

## Libraries

- ONNX Runtime (onnxruntime-android-qnn 1.29.0): MIT License, Microsoft.
- Qualcomm AI Engine Direct / QNN runtime (com.qualcomm.qti:qnn-runtime 2.51.0): Qualcomm's QNN license (redistribution of the runtime libraries in apps is allowed under its terms; check before any public release).
- AndroidX, Jetpack Compose, Kotlin coroutines: Apache License 2.0.
