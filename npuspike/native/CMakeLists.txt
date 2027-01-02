cmake_minimum_required(VERSION 3.22.1)
project(npuspike C CXX)

set(CMAKE_BUILD_TYPE Release CACHE STRING "" FORCE)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

include(FetchContent)
# The same upstream llama.cpp as :llamaspike (tag and hash move together there and here), so that the
# processor's figures are the app's own.
set(LLAMA_CPP_TAG v1.0.0)
FetchContent_Declare(llama_cpp
        URL https://github.com/ggml-org/llama.cpp/archive/refs/tags/${LLAMA_CPP_TAG}.tar.gz
        URL_HASH SHA256=3f5f750e36326aea4d65c7623e7d597a33e395d65f4d76e5e0532171f252532b)

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
foreach (opt LLAMA_BUILD_COMMON LLAMA_BUILD_TESTS LLAMA_BUILD_TOOLS LLAMA_BUILD_EXAMPLES LLAMA_BUILD_SERVER
        LLAMA_BUILD_APP LLAMA_BUILD_UI LLAMA_OPENSSL LLAMA_SUBPROCESS GGML_OPENMP GGML_NATIVE)
    set(${opt} OFF CACHE BOOL "" FORCE)
endforeach ()

if (ANDROID)
    set(GGML_CPU_ARM_ARCH "armv8.6-a+dotprod+i8mm+fp16" CACHE STRING "" FORCE)   # as in :llamaspike
    # The Hexagon NPU backend ("experimental" upstream). Needs Qualcomm's Hexagon SDK: build.sh passes
    # HEXAGON_SDK_ROOT. It also builds the libraries that run ON the chip (libggml-htp-v*.so).
    set(GGML_HEXAGON ON CACHE BOOL "" FORCE)
endif ()

FetchContent_MakeAvailable(llama_cpp)

if (ANDROID)
    add_library(npuspike SHARED npu_bench.cpp npu_jni.cpp)
    target_link_libraries(npuspike PRIVATE llama android log)
    target_link_options(npuspike PRIVATE -Wl,-Bsymbolic -Wl,--exclude-libs,ALL -Wl,--no-undefined
            -Wl,-z,max-page-size=16384)
else ()
    # The measuring code on a PC, without the chip (the "chip" runs use the processor too).
    add_executable(npu_bench_pc npu_bench.cpp pc_main.cpp)
    target_link_libraries(npu_bench_pc PRIVATE llama)
endif ()
