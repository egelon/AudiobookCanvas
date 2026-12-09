// Generic ONNX Runtime session runner for the bgmtts2 graphs (text, decoder, stress).
//
// No ORT library is linked: the first session dlopen()s the libonnxruntime.so that sherpa-onnx
// already ships in the APK and binds the C API through OrtGetApiBase(). Only the C API headers
// are compiled in (shared with :kittentts, see CMakeLists.txt), so the header version must not
// be newer than the APK's library, or GetApi() returns NULL ("ONNX Runtime version mismatch").
#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>

#include "onnxruntime_c_api.h"

#include <cstdint>
#include <memory>
#include <mutex>
#include <stdexcept>
#include <string>
#include <vector>

#define LOG_TAG "BgTtsJni"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

namespace {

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

// One api pointer + OrtEnv per process; the library handle is never dlclose()d (sherpa-onnx and
// the Kitten decoder use the same library).
const Ort & ort() {
    static std::once_flag once;
    static Ort o;
    std::call_once(once, [] {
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
        if (OrtStatus * st = api->CreateEnv(ORT_LOGGING_LEVEL_WARNING, "bgtts", &env)) {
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

struct Session {
    const OrtApi * api;
    OrtSession * session = nullptr;
    ~Session() { if (session) api->ReleaseSession(session); }
};

struct Value {
    const OrtApi * api;
    OrtValue * v = nullptr;
    explicit Value(const OrtApi * a) : api(a) {}
    Value(Value && o) noexcept : api(o.api), v(o.v) { o.v = nullptr; }
    Value(const Value &) = delete;
    ~Value() { if (v) api->ReleaseValue(v); }
};

void throwJava(JNIEnv * env, const char * msg) {
    jclass cls = env->FindClass("java/lang/RuntimeException");
    if (cls) env->ThrowNew(cls, msg);
}

std::string jstr(JNIEnv * env, jstring s) {
    const char * c = env->GetStringUTFChars(s, nullptr);
    std::string out(c);
    env->ReleaseStringUTFChars(s, c);
    return out;
}

// Element types as OnnxModel.Tensor numbers them (= ONNXTensorElementDataType).
constexpr jint T_FLOAT = 1;
constexpr jint T_INT64 = 7;
constexpr jint T_BOOL = 9;

} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_nimbusbg_bgtts_NativeOnnxModel_nativeOpen(JNIEnv * env, jclass, jstring jpath, jint threads) {
    try {
        const Ort & o = ort();
        std::string path = jstr(env, jpath);
        auto s = std::make_unique<Session>();
        s->api = o.api;
        OrtSessionOptions * opts = nullptr;
        check(o.api, o.api->CreateSessionOptions(&opts), "CreateSessionOptions");
        try {
            check(o.api, o.api->SetIntraOpNumThreads(opts, threads), "SetIntraOpNumThreads");
            check(o.api, o.api->SetInterOpNumThreads(opts, 1), "SetInterOpNumThreads");
            check(o.api, o.api->SetSessionGraphOptimizationLevel(opts, ORT_ENABLE_ALL), "SetSessionGraphOptimizationLevel");
            check(o.api, o.api->CreateSession(o.env, path.c_str(), opts, &s->session), "CreateSession");
        } catch (...) {
            o.api->ReleaseSessionOptions(opts);
            throw;
        }
        o.api->ReleaseSessionOptions(opts);
        LOGI("loaded %s (%d threads)", path.c_str(), threads);
        return reinterpret_cast<jlong>(s.release());
    } catch (const std::exception & e) {
        throwJava(env, e.what());
        return 0;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_nimbusbg_bgtts_NativeOnnxModel_nativeClose(JNIEnv *, jclass, jlong handle) {
    delete reinterpret_cast<Session *>(handle);
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_nimbusbg_bgtts_NativeOnnxModel_nativeRun(JNIEnv * env, jclass, jlong handle, jobjectArray jinNames,
                                                  jintArray jtypes, jobjectArray jshapes, jobjectArray jdata,
                                                  jobjectArray joutNames, jobjectArray joutShapes) {
    try {
        auto * s = reinterpret_cast<Session *>(handle);
        const OrtApi * api = s->api;
        const jsize n_in = env->GetArrayLength(jinNames);
        const jsize n_out = env->GetArrayLength(joutNames);
        std::vector<jint> types(n_in);
        env->GetIntArrayRegion(jtypes, 0, n_in, types.data());

        OrtMemoryInfo * mem = nullptr;
        check(api, api->CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &mem), "CreateCpuMemoryInfo");
        struct MemRelease {
            const OrtApi * api; OrtMemoryInfo * m;
            ~MemRelease() { api->ReleaseMemoryInfo(m); }
        } mem_release{api, mem};

        // Input buffers stay alive until Run() returns (tensors wrap them without copying).
        std::vector<std::vector<int64_t>> longs(n_in);
        std::vector<std::vector<float>> floats(n_in);
        std::vector<std::vector<uint8_t>> bools(n_in);
        std::vector<std::vector<int64_t>> shapes(n_in);
        std::vector<std::string> names(n_in);
        std::vector<Value> values;
        values.reserve(n_in);
        for (jsize i = 0; i < n_in; i++) {
            names[i] = jstr(env, static_cast<jstring>(env->GetObjectArrayElement(jinNames, i)));
            auto jshape = static_cast<jlongArray>(env->GetObjectArrayElement(jshapes, i));
            jsize rank = env->GetArrayLength(jshape);
            shapes[i].resize(rank);
            env->GetLongArrayRegion(jshape, 0, rank, reinterpret_cast<jlong *>(shapes[i].data()));
            jobject arr = env->GetObjectArrayElement(jdata, i);
            jsize len = env->GetArrayLength(static_cast<jarray>(arr));
            Value v(api);
            if (types[i] == T_INT64) {
                longs[i].resize(len);
                env->GetLongArrayRegion(static_cast<jlongArray>(arr), 0, len, reinterpret_cast<jlong *>(longs[i].data()));
                check(api, api->CreateTensorWithDataAsOrtValue(mem, longs[i].data(), len * sizeof(int64_t),
                        shapes[i].data(), rank, ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64, &v.v), "CreateTensor(int64)");
            } else if (types[i] == T_FLOAT) {
                floats[i].resize(len);
                env->GetFloatArrayRegion(static_cast<jfloatArray>(arr), 0, len, floats[i].data());
                check(api, api->CreateTensorWithDataAsOrtValue(mem, floats[i].data(), len * sizeof(float),
                        shapes[i].data(), rank, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &v.v), "CreateTensor(float)");
            } else if (types[i] == T_BOOL) {
                bools[i].resize(len);
                static_assert(sizeof(jboolean) == 1, "jboolean must be one byte");
                env->GetBooleanArrayRegion(static_cast<jbooleanArray>(arr), 0, len, reinterpret_cast<jboolean *>(bools[i].data()));
                check(api, api->CreateTensorWithDataAsOrtValue(mem, bools[i].data(), len,
                        shapes[i].data(), rank, ONNX_TENSOR_ELEMENT_DATA_TYPE_BOOL, &v.v), "CreateTensor(bool)");
            } else {
                throw std::runtime_error("unsupported input type " + std::to_string(types[i]));
            }
            values.push_back(std::move(v));
            env->DeleteLocalRef(arr);
            env->DeleteLocalRef(jshape);
        }
        std::vector<const char *> in_names;
        std::vector<const OrtValue *> inputs;
        for (jsize i = 0; i < n_in; i++) {
            in_names.push_back(names[i].c_str());
            inputs.push_back(values[i].v);
        }
        std::vector<std::string> out_name_str(n_out);
        std::vector<const char *> out_names;
        for (jsize i = 0; i < n_out; i++) {
            out_name_str[i] = jstr(env, static_cast<jstring>(env->GetObjectArrayElement(joutNames, i)));
        }
        for (jsize i = 0; i < n_out; i++) out_names.push_back(out_name_str[i].c_str());
        std::vector<OrtValue *> outputs(n_out, nullptr);
        check(api, api->Run(s->session, nullptr, in_names.data(), inputs.data(), n_in,
                            out_names.data(), n_out, outputs.data()), "Run");
        std::vector<Value> out_owner;
        for (jsize i = 0; i < n_out; i++) {
            Value v(api);
            v.v = outputs[i];
            out_owner.push_back(std::move(v));
        }

        jclass float_arr = env->FindClass("[F");
        jobjectArray result = env->NewObjectArray(n_out, float_arr, nullptr);
        for (jsize i = 0; i < n_out; i++) {
            OrtTensorTypeAndShapeInfo * info = nullptr;
            check(api, api->GetTensorTypeAndShape(outputs[i], &info), "GetTensorTypeAndShape");
            ONNXTensorElementDataType et;
            size_t rank = 0;
            size_t count = 0;
            OrtStatus * st = api->GetTensorElementType(info, &et);
            if (!st) st = api->GetDimensionsCount(info, &rank);
            std::vector<int64_t> dims(rank);
            if (!st) st = api->GetDimensions(info, dims.data(), rank);
            if (!st) st = api->GetTensorShapeElementCount(info, &count);
            api->ReleaseTensorTypeAndShapeInfo(info);
            check(api, st, "output shape");
            if (et != ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT) throw std::runtime_error("output " + out_name_str[i] + " is not float");
            float * data = nullptr;
            check(api, api->GetTensorMutableData(outputs[i], reinterpret_cast<void **>(&data)), "GetTensorMutableData");
            jfloatArray arr = env->NewFloatArray(static_cast<jsize>(count));
            if (!arr) return nullptr;   // OutOfMemoryError pending
            env->SetFloatArrayRegion(arr, 0, static_cast<jsize>(count), data);
            env->SetObjectArrayElement(result, i, arr);
            env->DeleteLocalRef(arr);
            jlongArray jdims = env->NewLongArray(static_cast<jsize>(rank));
            env->SetLongArrayRegion(jdims, 0, static_cast<jsize>(rank), reinterpret_cast<const jlong *>(dims.data()));
            env->SetObjectArrayElement(joutShapes, i, jdims);
            env->DeleteLocalRef(jdims);
        }
        return result;
    } catch (const std::exception & e) {
        throwJava(env, e.what());
        return nullptr;
    }
}
