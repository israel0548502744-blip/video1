# Wan on the GPU (OpenCL, experimental): gpu-opencl agent

Branch: `agents/gpu-opencl`, off `claude/loving-gates-skffk9` at 074fbbb. Not merged, no PR.

## Choice: OpenCL, not Vulkan
- The pinned sd.cpp (25168e5) already has `SD_OPENCL` and ggml's OpenCL backend, written by
  Qualcomm for Adreno (Adreno-specific kernels, embedded at build time). It knows the Adreno 830
  (A8X generation). Its matrix multiply has F16, Q8_0, Q4_0, Q4_K, Q5_K, Q6_K paths, so both
  Wan 2.1 Q8_0 and Wan 2.2 Q4_K_M can use it. Ops it lacks run on the CPU (ggml scheduler).
- ggml's Vulkan backend is known to be slow or broken on Adreno drivers; not tried.

## What changed
- `native/fetch_sdcpp.sh`: also fetches KhronosGroup/OpenCL-Headers (Apache-2.0) at a pinned commit.
- `CMakeLists.txt`: `VIDZY_OPENCL` (ON by default) builds ggml with OpenCL and links a loader
  shim instead of libOpenCL.so.
- `vidzy_opencl_loader.cpp` (generated, `native/gen_opencl_loader.py` + `native/opencl_functions.txt`):
  the 35 cl* functions ggml calls. It opens the phone's libOpenCL.so with dlopen only when the app
  allowed it; otherwise clGetPlatformIDs reports no platform and ggml has no GPU device. So a
  phone without OpenCL still loads the library, and the CPU path is the same as before with the
  option off.
- JNI (`vidzy_sd.cpp`): `setGpuAllowed`, `hasGpuBackend`, `gpuStatus`, `devices`.
- Kotlin: `engine/Gpu.kt` (device pick, backend option, crash marker), `Prefs.gpuExperimental`
  (off by default), Settings > מנוע > "GPU (ניסיוני)", `WanEngine` picks the GPU when the option is
  on and falls back to the CPU; `SdNative` drops ggml_opencl "no platform" error lines to debug
  when the option is off; manifest `uses-native-library libOpenCL.so` (required=false).
- Only the video model goes to the GPU (`diffusion=GPUOpenCL,te=cpu,vae=cpu`).
- Tests: `GpuTest` (backend option string, option join, device list parsing, crash marker).

## Fallbacks
1. No driver / no GPU device / option turned on after the engine loaded: CPU, reason shown in Settings.
2. Engine create fails on the GPU: CPU context, GPU skipped until the app restarts.
3. Generation fails on the GPU (not a cancel): the same run restarts on the CPU.
4. Native crash while the GPU works (ggml-opencl aborts on many CL errors): `files/gpu_in_use`
   is left behind, and the next start turns the option off and says why.

## Verified
- Host (x86 Linux) configure + build of the app's CMakeLists with VIDZY_OPENCL=ON: see the commit
  message for the result. No Android build here (the NDK download is blocked in this sandbox), so
  the first Android compile is the CI run of this branch.
- Kotlin was not compiled here (no Android SDK); the CI run of this branch compiles it and runs tests.

## Not verified (nothing ran on a phone)
- Whether the app may open /vendor/lib64/libOpenCL.so on the S25 (Android namespaces; the
  manifest line asks for it).
- Speed vs the CPU, memory use, heat, image quality on the GPU, how many ops fall back.
- Size of libvidzy_sd.so with the embedded kernels.

## Risks
- A false "crash" mark if the app is killed (swiped away, out of memory) during a GPU run: the
  option turns off and must be turned on again.
- Pushing this branch makes CI publish an apk-N release marked latest; it is a branch build and
  should not be handed to the user as the next version.
