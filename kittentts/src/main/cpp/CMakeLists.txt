cmake_minimum_required(VERSION 3.22.1)
project(kittenjni C CXX)

# llama.cpp at -O0 is unusably slow, and the app consumes this module's DEBUG variant too.
set(CMAKE_BUILD_TYPE Release CACHE STRING "" FORCE)
set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

include(FetchContent)
# KittenML's llama.cpp fork (MIT): adds the lossless TQ2_1 ternary format the GGUF uses.
set(KITTEN_CPP_COMMIT 2b9912e72245f5597c664d2be44a6e7ba0a3f293)
FetchContent_Declare(kitten_cpp
        URL https://github.com/KittenML/kitten-tts-2-cpp/archive/${KITTEN_CPP_COMMIT}.tar.gz
        URL_HASH SHA256=b889358e5ef674ea799b43076af77bdd1ac597247b5c0ab76925df012159164c
        # Upstream has no ARM kernel for its TQ2_1 weights (scalar fallback, ~10x slower).
        PATCH_COMMAND ${CMAKE_COMMAND} -DSRC=<SOURCE_DIR> -P ${CMAKE_CURRENT_SOURCE_DIR}/patch_tq2_1_arm.cmake)

# ONNX Runtime C API headers ONLY (MIT), matching the libonnxruntime.so 1.28.2 that the
# sherpa-onnx AAR already puts in the APK. Nothing links against ORT: onnx_decoder.cpp
# dlopen()s that library at runtime. Keep this version <= the APK's ORT version, or
# OrtGetApiBase()->GetApi(ORT_API_VERSION) returns NULL.
# The three v1.28.2 headers are VENDORED in third_party/onnxruntime/ (MIT, LICENSE alongside):
# the microsoft/onnxruntime GitHub repo stopped serving them (404, 2026-11-26), so the old
# configure-time download broke every clean build. The SHA-256 pins still guard the copies.
set(ORT_VERSION 1.28.2)
set(ORT_INCLUDE_DIR ${CMAKE_CURRENT_SOURCE_DIR}/third_party/onnxruntime/include)
foreach (hdr_hash
        "onnxruntime_c_api.h=b69a133143c0da61782b2b02cc8a620d21ac139231fd211719776d10385135c1"
        "onnxruntime_error_code.h=5ce3b054e798eced8d14f5b86e98692fd33470463f96194ce0700a2d53dd8721"
        "onnxruntime_ep_c_api.h=db86df0f846b8d3bdbf429a5c76c5805293196575ca3c475878612591cd18e51")
    string(REPLACE "=" ";" pair "${hdr_hash}")
    list(GET pair 0 hdr)
    list(GET pair 1 sha)
    file(SHA256 ${ORT_INCLUDE_DIR}/${hdr} actual)
    if (NOT actual STREQUAL sha)
        message(FATAL_ERROR "${ORT_INCLUDE_DIR}/${hdr}: SHA-256 ${actual}, expected ${sha} (ORT ${ORT_VERSION})")
    endif ()
endforeach ()

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
foreach (opt LLAMA_BUILD_COMMON LLAMA_BUILD_TESTS LLAMA_BUILD_TOOLS LLAMA_BUILD_EXAMPLES
        LLAMA_BUILD_SERVER LLAMA_BUILD_APP LLAMA_BUILD_UI LLAMA_OPENSSL LLAMA_SUBPROCESS
        GGML_OPENMP GGML_NATIVE)
    set(${opt} OFF CACHE BOOL "" FORCE)
endforeach ()
# dotprod for the ternary kernels plus i8mm for GGML's other int8 matmuls. NOT portable to
# pre-ARMv8.6 CPUs (SIGILL on load/first use) - which is why the Java side refuses to load
# this library unless /proc/cpuinfo reports both asimddp and i8mm (KittenSupport).
set(GGML_CPU_ARM_ARCH "armv8.6-a+dotprod+i8mm+fp16" CACHE STRING "" FORCE)

FetchContent_MakeAvailable(kitten_cpp)

add_library(kittenjni SHARED kitten_jni.cpp onnx_decoder.cpp)
target_include_directories(kittenjni PRIVATE
        ${kitten_cpp_SOURCE_DIR}/tools/kitten-tts    # sampling.h (prompt layout + sampler)
        ${kitten_cpp_SOURCE_DIR}/vendor/nlohmann     # json.hpp
        ${kitten_cpp_SOURCE_DIR}/ggml/src            # ggml-common.h (kernel self-test)
        ${ORT_INCLUDE_DIR})                          # onnxruntime_c_api.h (headers only)
target_link_libraries(kittenjni PRIVATE llama ggml ggml-cpu ggml-base android log dl)
