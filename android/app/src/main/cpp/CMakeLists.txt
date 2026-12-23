# Native part of Vidzy: stable-diffusion.cpp (MIT) for Wan video on the CPU, plus a small JNI bridge.
# The sources are fetched at a pinned commit by native/fetch_sdcpp.sh (Gradle runs it before the build).
cmake_minimum_required(VERSION 3.22)
project(vidzy_native C CXX)

set(SDCPP_DIR ${CMAKE_CURRENT_SOURCE_DIR}/third_party/sdcpp)
if(NOT EXISTS ${SDCPP_DIR}/CMakeLists.txt)
    message(FATAL_ERROR "stable-diffusion.cpp is missing: run native/fetch_sdcpp.sh")
endif()

# The app runs on the Galaxy S25 (Snapdragon 8 Elite, Oryon cores): dot-product, int8 matmul and fp16.
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_CPU_ARM_ARCH "armv8.6-a+dotprod+i8mm+fp16" CACHE STRING "" FORCE)
# ggml's own thread pool: no libomp.so to ship.
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(SD_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(SD_OPENSSL OFF CACHE BOOL "" FORCE)
set(SD_WEBP OFF CACHE BOOL "" FORCE)
set(SD_WEBM OFF CACHE BOOL "" FORCE)
set(SD_BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)

# Experimental GPU option: ggml's OpenCL backend, the one Qualcomm tunes for Adreno GPUs (the S25 has
# an Adreno 830). It is compiled in, but stays idle unless the app turns the GPU option on: the OpenCL
# calls go through vidzy_opencl_loader.cpp, which opens the phone's own libOpenCL.so at run time only
# then. libvidzy_sd.so does not depend on libOpenCL.so, so the CPU path loads on every phone.
# Turn off with -DVIDZY_OPENCL=OFF to build the CPU-only engine as before.
option(VIDZY_OPENCL "Build ggml's OpenCL backend (Adreno GPU, experimental)" ON)
if(VIDZY_OPENCL)
    set(VIDZY_CL_HEADERS ${CMAKE_CURRENT_SOURCE_DIR}/third_party/opencl-headers)
    if(NOT EXISTS ${VIDZY_CL_HEADERS}/CL/cl.h)
        message(FATAL_ERROR "OpenCL headers are missing: run native/fetch_sdcpp.sh")
    endif()
    add_library(vidzy_opencl_loader STATIC vidzy_opencl_loader.cpp)
    target_include_directories(vidzy_opencl_loader PUBLIC ${VIDZY_CL_HEADERS})
    target_link_libraries(vidzy_opencl_loader PRIVATE ${CMAKE_DL_LIBS})
    set_target_properties(vidzy_opencl_loader PROPERTIES POSITION_INDEPENDENT_CODE ON)
    set(SD_OPENCL ON CACHE BOOL "" FORCE)
    set(GGML_OPENCL_EMBED_KERNELS ON CACHE BOOL "" FORCE)      # kernels inside the .so, no files to ship
    set(GGML_OPENCL_USE_ADRENO_KERNELS ON CACHE BOOL "" FORCE)  # Qualcomm's Adreno matmul kernels
    # ggml-opencl calls find_package(OpenCL): hand it the headers and the loader above instead of a
    # libOpenCL.so to link against (the Android NDK has neither).
    set(OpenCL_INCLUDE_DIR ${VIDZY_CL_HEADERS} CACHE PATH "" FORCE)
    set(OpenCL_LIBRARY vidzy_opencl_loader CACHE STRING "" FORCE)
endif()

add_subdirectory(${SDCPP_DIR} sdcpp EXCLUDE_FROM_ALL)

# vidzy_t5.cpp (LTX-Video's text encoder) uses stable-diffusion.cpp's internal T5, hence src/.
add_library(vidzy_sd SHARED vidzy_sd.cpp vidzy_t5.cpp)
target_include_directories(vidzy_sd PRIVATE ${SDCPP_DIR}/include)
# GGML_MAX_NAME is part of ggml_tensor's layout: the same value stable-diffusion.cpp is built with.
set_source_files_properties(vidzy_t5.cpp PROPERTIES
    INCLUDE_DIRECTORIES "${SDCPP_DIR}/src;${SDCPP_DIR}/src/core" COMPILE_DEFINITIONS "GGML_MAX_NAME=160")
target_link_libraries(vidzy_sd PRIVATE stable-diffusion log)
if(VIDZY_OPENCL)
    target_compile_definitions(vidzy_sd PRIVATE VIDZY_OPENCL=1)
    target_link_libraries(vidzy_sd PRIVATE vidzy_opencl_loader)
endif()
target_link_options(vidzy_sd PRIVATE -Wl,--gc-sections -Wl,-z,max-page-size=16384)

# Neodragon on the NPU: an in-process QNN runner for raw context binaries (vidzy_qnn.cpp, ported
# from neodragon-demo, Clear BSD). It needs the QNN SDK headers at build time only; Gradle runs
# native/fetch_qnn_headers.py first. Without the headers the app still builds and Neodragon shows
# a clear message instead of running. The QNN libraries are dlopen'd from the qnn-runtime AAR.
set(QNN_INCLUDE ${CMAKE_CURRENT_SOURCE_DIR}/third_party/qnn/include)
if(EXISTS ${QNN_INCLUDE}/QNN/QnnInterface.h)
    add_library(vidzy_qnn SHARED vidzy_qnn.cpp vidzy_qnn_info.cpp)
    # Both roots: the file includes "QNN/QnnBackend.h", the SDK's own headers include siblings unqualified.
    target_include_directories(vidzy_qnn PRIVATE ${QNN_INCLUDE} ${QNN_INCLUDE}/QNN)
    target_link_libraries(vidzy_qnn PRIVATE android log dl)
    target_compile_options(vidzy_qnn PRIVATE -O2 -fvisibility=hidden -Wall)
    target_link_options(vidzy_qnn PRIVATE -Wl,-z,max-page-size=16384)
    message(STATUS "vidzy_qnn: building the NPU runner with headers from ${QNN_INCLUDE}")
else()
    message(WARNING "vidzy_qnn: QNN headers missing (${QNN_INCLUDE}/QNN); Neodragon will not run on this build")
endif()
