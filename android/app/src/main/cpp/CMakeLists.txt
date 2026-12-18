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
add_subdirectory(${SDCPP_DIR} sdcpp EXCLUDE_FROM_ALL)

add_library(vidzy_sd SHARED vidzy_sd.cpp)
target_include_directories(vidzy_sd PRIVATE ${SDCPP_DIR}/include)
target_link_libraries(vidzy_sd PRIVATE stable-diffusion log)
target_link_options(vidzy_sd PRIVATE -Wl,--gc-sections -Wl,-z,max-page-size=16384)

# Neodragon on the NPU: an in-process QNN runner for raw context binaries (vidzy_qnn.cpp, ported
# from neodragon-demo, Clear BSD). It needs the QNN SDK headers at build time only; Gradle runs
# native/fetch_qnn_headers.py first. Without the headers the app still builds and Neodragon shows
# a clear message instead of running. The QNN libraries are dlopen'd from the qnn-runtime AAR.
set(QNN_INCLUDE ${CMAKE_CURRENT_SOURCE_DIR}/third_party/qnn/include)
if(EXISTS ${QNN_INCLUDE}/QNN/QnnInterface.h)
    add_library(vidzy_qnn SHARED vidzy_qnn.cpp)
    # Both roots: the file includes "QNN/QnnBackend.h", the SDK's own headers include siblings unqualified.
    target_include_directories(vidzy_qnn PRIVATE ${QNN_INCLUDE} ${QNN_INCLUDE}/QNN)
    target_link_libraries(vidzy_qnn PRIVATE android log dl)
    target_compile_options(vidzy_qnn PRIVATE -O2 -fvisibility=hidden -Wall)
    target_link_options(vidzy_qnn PRIVATE -Wl,-z,max-page-size=16384)
    message(STATUS "vidzy_qnn: building the NPU runner with headers from ${QNN_INCLUDE}")
else()
    message(WARNING "vidzy_qnn: QNN headers missing (${QNN_INCLUDE}/QNN); Neodragon will not run on this build")
endif()
