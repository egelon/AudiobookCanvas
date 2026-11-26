#include "onnx_decoder.h"

#include <android/log.h>
#include <dlfcn.h>

#include "onnxruntime_c_api.h"

#include <mutex>
#include <stdexcept>

#define LOG_TAG "KittenJni"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

namespace {

constexpr int64_t PAD_TOKEN = 4299;   // codec "silence" appended after the generated tokens
constexpr int64_t N_MELS = 80;

// One api pointer + OrtEnv per process. The library handle is never dlclose()d: sherpa-onnx
// uses the same library and the decoder may be loaded again.
struct Ort {
    const OrtApi * api = nullptr;
    OrtEnv * env = nullptr;
    std::string error;
};

void check(const OrtApi * api, OrtStatus * status, const char * what) {
    if (!status) return;
    std::string msg = std::string("ONNX Runtime ") + what + ": " + api->GetErrorMessage(status);
    api->ReleaseStatus(status);
    throw std::runtime_error(msg);
}

const Ort & ort() {
    static std::once_flag once;
    static Ort o;
    std::call_once(once, [] {
        // Resolves to the APK's lib dir (same linker namespace as libkittenjni.so); the Java
        // side also System.loadLibrary("onnxruntime")s first, so this normally just returns
        // the already-loaded handle.
        void * lib = dlopen("libonnxruntime.so", RTLD_NOW);
        if (!lib) { o.error = std::string("cannot load libonnxruntime.so: ") + dlerror(); return; }
        using GetApiBaseFn = const OrtApiBase * (*)();
        auto get_base = reinterpret_cast<GetApiBaseFn>(dlsym(lib, "OrtGetApiBase"));
        if (!get_base) { o.error = "libonnxruntime.so exports no OrtGetApiBase"; return; }
        const OrtApiBase * base = get_base();
        const OrtApi * api = base->GetApi(ORT_API_VERSION);
        if (!api) {
            o.error = std::string("ONNX Runtime version mismatch: the APK's libonnxruntime.so is ")
                      + base->GetVersionString() + " but the compiled-in headers need API version "
                      + std::to_string(ORT_API_VERSION);
            return;
        }
        OrtEnv * env = nullptr;
        if (OrtStatus * st = api->CreateEnv(ORT_LOGGING_LEVEL_WARNING, "kittentts", &env)) {
            o.error = std::string("ONNX Runtime CreateEnv: ") + api->GetErrorMessage(st);
            api->ReleaseStatus(st);
            return;
        }
        LOGI("ONNX Runtime %s (API %d)", base->GetVersionString(), ORT_API_VERSION);
        o.api = api;
        o.env = env;
    });
    if (!o.api) throw std::runtime_error(o.error);
    return o;
}

// RAII owners for the C API objects used per decode() call.
struct Value {
    const OrtApi * api;
    OrtValue * v = nullptr;
    explicit Value(const OrtApi * a) : api(a) {}
    ~Value() { if (v) api->ReleaseValue(v); }
};

struct MemInfo {
    const OrtApi * api;
    OrtMemoryInfo * m = nullptr;
    explicit MemInfo(const OrtApi * a) : api(a) {
        check(api, api->CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &m), "CreateCpuMemoryInfo");
    }
    ~MemInfo() { if (m) api->ReleaseMemoryInfo(m); }
};

// Wraps data (no copy) - the vector must outlive the Run() call.
template <typename T>
void tensor(const OrtApi * api, const OrtMemoryInfo * mem, std::vector<T> & data,
            const std::vector<int64_t> & shape, ONNXTensorElementDataType type, Value & out) {
    check(api, api->CreateTensorWithDataAsOrtValue(mem, data.data(), data.size() * sizeof(T),
                                                  shape.data(), shape.size(), type, &out.v),
          "CreateTensorWithDataAsOrtValue");
}

} // namespace

OnnxDecoder::OnnxDecoder(const std::string & path, int threads) {
    const Ort & o = ort();
    api_ = o.api;
    OrtSessionOptions * opts = nullptr;
    check(api_, api_->CreateSessionOptions(&opts), "CreateSessionOptions");
    try {
        check(api_, api_->SetIntraOpNumThreads(opts, threads), "SetIntraOpNumThreads");
        check(api_, api_->SetInterOpNumThreads(opts, 1), "SetInterOpNumThreads");
        check(api_, api_->SetSessionGraphOptimizationLevel(opts, ORT_ENABLE_ALL), "SetSessionGraphOptimizationLevel");
        check(api_, api_->CreateSession(o.env, path.c_str(), opts, &session_), "CreateSession");
    } catch (...) {
        api_->ReleaseSessionOptions(opts);
        throw;
    }
    api_->ReleaseSessionOptions(opts);
    LOGI("decoder loaded %s (%d threads)", path.c_str(), threads);
}

OnnxDecoder::~OnnxDecoder() {
    if (session_) api_->ReleaseSession(session_);
}

std::vector<float> OnnxDecoder::decode(const std::vector<int64_t> & codes, const nlohmann::ordered_json & voice) {
    std::vector<int64_t> tokens(codes);
    tokens.insert(tokens.end(), 3, PAD_TOKEN);
    auto prompt_token = voice.at("prompt_token").at(0).get<std::vector<int64_t>>();
    const auto & rows = voice.at("prompt_feat").at(0);
    std::vector<float> prompt_feat;
    prompt_feat.reserve(rows.size() * N_MELS);
    for (const auto & row : rows) {
        if (row.size() != size_t(N_MELS)) throw std::runtime_error("voice prompt_feat rows must be 80 wide");
        for (const auto & x : row) prompt_feat.push_back(x.get<float>());
    }
    // Fixed [1,192] in the graph; a voice of another size fails clearly inside Run().
    auto embedding = voice.at("embedding").at(0).get<std::vector<float>>();

    MemInfo mem(api_);
    Value in_tokens(api_), in_prompt(api_), in_feat(api_), in_emb(api_), out(api_);
    tensor(api_, mem.m, tokens, {1, int64_t(tokens.size())}, ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64, in_tokens);
    tensor(api_, mem.m, prompt_token, {1, int64_t(prompt_token.size())}, ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64, in_prompt);
    tensor(api_, mem.m, prompt_feat, {1, int64_t(rows.size()), N_MELS}, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, in_feat);
    tensor(api_, mem.m, embedding, {1, int64_t(embedding.size())}, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, in_emb);

    const char * in_names[] = {"tokens", "prompt_token", "prompt_feat", "embedding"};
    const OrtValue * inputs[] = {in_tokens.v, in_prompt.v, in_feat.v, in_emb.v};
    const char * out_names[] = {"audio"};
    check(api_, api_->Run(session_, nullptr, in_names, inputs, 4, out_names, 1, &out.v), "Run");

    OrtTensorTypeAndShapeInfo * info = nullptr;
    check(api_, api_->GetTensorTypeAndShape(out.v, &info), "GetTensorTypeAndShape");
    size_t count = 0;
    OrtStatus * st = api_->GetTensorShapeElementCount(info, &count);
    api_->ReleaseTensorTypeAndShapeInfo(info);
    check(api_, st, "GetTensorShapeElementCount");
    float * data = nullptr;
    check(api_, api_->GetTensorMutableData(out.v, reinterpret_cast<void **>(&data)), "GetTensorMutableData");
    return std::vector<float>(data, data + count);
}
