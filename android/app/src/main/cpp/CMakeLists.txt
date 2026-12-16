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
