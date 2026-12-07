cmake_minimum_required(VERSION 3.22.1)
project(bgttsjni CXX)

set(CMAKE_BUILD_TYPE Release CACHE STRING "" FORCE)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# ONNX Runtime C API headers ONLY (MIT), the SAME vendored v1.28.2 copies :kittentts compiles
# against (one pin for the whole repo; bump them there, together with their SHA-256 pins). They
# match the libonnxruntime.so 1.28.2 that the sherpa-onnx AAR puts in the APK; nothing links
# against ORT: bgtts_jni.cpp dlopen()s that library at runtime. Keep this version <= the APK's
# ORT version, or OrtGetApiBase()->GetApi(ORT_API_VERSION) returns NULL.
set(ORT_INCLUDE_DIR ${CMAKE_CURRENT_SOURCE_DIR}/../../../../kittentts/src/main/cpp/third_party/onnxruntime/include)
foreach (hdr_hash
        "onnxruntime_c_api.h=b69a133143c0da61782b2b02cc8a620d21ac139231fd211719776d10385135c1"
        "onnxruntime_error_code.h=5ce3b054e798eced8d14f5b86e98692fd33470463f96194ce0700a2d53dd8721"
        "onnxruntime_ep_c_api.h=db86df0f846b8d3bdbf429a5c76c5805293196575ca3c475878612591cd18e51")
    string(REPLACE "=" ";" pair "${hdr_hash}")
    list(GET pair 0 hdr)
    list(GET pair 1 sha)
    file(SHA256 ${ORT_INCLUDE_DIR}/${hdr} actual)
    if (NOT actual STREQUAL sha)
        message(FATAL_ERROR "${ORT_INCLUDE_DIR}/${hdr}: SHA-256 ${actual}, expected ${sha}")
    endif ()
endforeach ()

# Plain arm64-v8a / x86_64: no CPU-feature flags, so it loads on every phone the app supports.
add_library(bgttsjni SHARED bgtts_jni.cpp)
target_include_directories(bgttsjni PRIVATE ${ORT_INCLUDE_DIR})
target_link_libraries(bgttsjni PRIVATE android log dl)
