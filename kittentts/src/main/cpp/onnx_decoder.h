// KittenTTS 2 waveform decoder (S3 codec tokens -> 24 kHz mono float audio) on ONNX Runtime.
//
// No ORT library is linked: the first decoder dlopen()s the libonnxruntime.so that
// sherpa-onnx already ships in the APK and binds the C API through OrtGetApiBase(). Only the
// C API headers are compiled in (see CMakeLists.txt), so the header version must not be newer
// than the APK's library, or GetApi() returns NULL ("ONNX Runtime version mismatch").
#pragma once

#include "json.hpp"

#include <cstdint>
#include <string>
#include <vector>

struct OrtApi;
struct OrtSession;

class OnnxDecoder {
public:
    // Loads the decoder graph (tokens, prompt_token, prompt_feat, embedding -> audio):
    // intra-op threads = threads, graph optimisation ALL. Throws std::runtime_error.
    OnnxDecoder(const std::string & path, int threads);
    ~OnnxDecoder();
    OnnxDecoder(const OnnxDecoder &) = delete;
    OnnxDecoder & operator=(const OnnxDecoder &) = delete;

    // tokens: zero-based codec tokens from the language model (3 x pad 4299 are appended
    // here, as upstream does). voice: one voices/<Name>.json entry (prompt_token,
    // prompt_feat, embedding). Returns float audio at 24 kHz.
    std::vector<float> decode(const std::vector<int64_t> & tokens, const nlohmann::ordered_json & voice);

private:
    const OrtApi * api_ = nullptr;
    OrtSession * session_ = nullptr;
};
