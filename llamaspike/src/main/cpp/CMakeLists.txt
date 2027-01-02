cmake_minimum_required(VERSION 3.22.1)
project(llamaspike C CXX)

# llama.cpp at -O0 is unusably slow, and the app only ever consumes this module's DEBUG variant.
set(CMAKE_BUILD_TYPE Release CACHE STRING "" FORCE)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

include(FetchContent)
# Upstream llama.cpp (MIT). Deliberately NOT the KittenML fork that :kittentts pins: that fork
# predates the Gemma 4 / Qwen 3.5 architectures.
set(LLAMA_CPP_TAG v1.0.0)
FetchContent_Declare(llama_cpp
        URL https://github.com/ggml-org/llama.cpp/archive/refs/tags/${LLAMA_CPP_TAG}.tar.gz
        URL_HASH SHA256=3f5f750e36326aea4d65c7623e7d597a33e395d65f4d76e5e0532171f252532b)

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
foreach (opt LLAMA_BUILD_TESTS LLAMA_BUILD_TOOLS LLAMA_BUILD_EXAMPLES LLAMA_BUILD_SERVER
        LLAMA_BUILD_APP LLAMA_BUILD_UI LLAMA_OPENSSL LLAMA_SUBPROCESS GGML_OPENMP GGML_NATIVE)
    set(${opt} OFF CACHE BOOL "" FORCE)
endforeach ()
# llama-common gives us the model's own chat template (jinja) and JSON-schema -> grammar.
set(LLAMA_BUILD_COMMON ON CACHE BOOL "" FORCE)
# Same -march as :kittentts. NOT portable to pre-ARMv8.6 CPUs (SIGILL), so the Java side must
# pass KittenSupport.isDeviceSupported() before loading this library.
set(GGML_CPU_ARM_ARCH "armv8.6-a+dotprod+i8mm+fp16" CACHE STRING "" FORCE)

# The phone's AI chip (Qualcomm Hexagon NPU, "experimental" upstream): only in the build that chip/build.sh makes, because
# it needs Qualcomm's Hexagon SDK. It also builds the libraries that run ON the chip (libggml-htp-v*.so).
option(LLAMASPIKE_CHIP "build the Hexagon NPU backend" OFF)
if (LLAMASPIKE_CHIP)
    set(GGML_HEXAGON ON CACHE BOOL "" FORCE)
endif ()

FetchContent_MakeAvailable(llama_cpp)

add_library(llamaspike SHARED llama_spike_jni.cpp)
target_link_libraries(llamaspike PRIVATE llama-common llama android log)
# libkittenjni.so statically carries a DIFFERENT llama.cpp. Bind our references to our own copy
# and export nothing but the JNI entry points, so the two can never interpose each other.
target_link_options(llamaspike PRIVATE -Wl,-Bsymbolic -Wl,--exclude-libs,ALL)
