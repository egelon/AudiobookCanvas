// JNI bridge for KittenTTS 2: text -> (speech language model) -> S3 codec tokens ->
// (ONNX waveform decoder, onnx_decoder.cpp) -> 24 kHz mono float audio, in one call.
//
// The generation loop is adapted from KittenML/kitten-tts-2-cpp tools/kitten-tts/main.cpp
// (MIT, Copyright KittenML / Stellon Labs): speaker-embedding prefill, reference + emotion
// prompt, repetition/run-penalised sampling until speech-end.
// Not included: the CLI, asset download, the English text normalizer and long-text chunking.

#include <jni.h>
#include <android/log.h>

#include "llama.h"
#include "ggml-backend.h"
#include "sampling.h"
#include "onnx_decoder.h"

#define GGML_COMMON_DECL_CPP
#include "ggml-common.h"

#include <algorithm>
#include <cmath>
#include <memory>
#include <random>
#include <stdexcept>
#include <string>
#include <vector>

#define LOG_TAG "KittenJni"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

using kitten::json;

// ggml-cpu internals (static lib): the patched-in NEON TQ2_1 kernel and upstream's scalar
// reference, compared by the self-test below.
extern "C" {
void ggml_vec_dot_tq2_1_q8_K(int n, float * s, size_t bs, const void * vx, size_t bx,
                             const void * vy, size_t by, int nrc);
void ggml_vec_dot_tq2_1_q8_K_generic(int n, float * s, size_t bs, const void * vx, size_t bx,
                                     const void * vy, size_t by, int nrc);
}

namespace {

// Random TQ2_1 x Q8_K blocks through both kernels. Integer dots are exact and the float
// steps happen in the same order, so the results must match bit for bit.
std::string kernel_self_test() {
    const int nb = 16;
    std::vector<block_tq2_1> x(nb);
    std::vector<block_q8_K> y(nb);
    std::mt19937 rng(7);
    std::uniform_int_distribution<int> q3(0, 2), q8(-127, 127);
    std::uniform_real_distribution<float> scale(0.001f, 0.1f);
    for (int i = 0; i < nb; ++i) {
        for (auto & byte : x[i].qs) {
            byte = uint8_t(q3(rng) | q3(rng) << 2 | q3(rng) << 4 | q3(rng) << 6);
        }
        x[i].d[0] = ggml_fp32_to_fp16(scale(rng));
        x[i].d[1] = ggml_fp32_to_fp16(scale(rng));
        y[i].d = scale(rng);
        for (auto & v : y[i].qs) v = int8_t(q8(rng));
        for (int k = 0; k < QK_K / 16; ++k) {
            int sum = 0;
            for (int m = 0; m < 16; ++m) sum += y[i].qs[k * 16 + m];
            y[i].bsums[k] = int16_t(sum);
        }
    }
    float fast = 0, ref = 0;
    ggml_vec_dot_tq2_1_q8_K(nb * QK_K, &fast, 0, x.data(), 0, y.data(), 0, 1);
    ggml_vec_dot_tq2_1_q8_K_generic(nb * QK_K, &ref, 0, x.data(), 0, y.data(), 0, 1);
    char buf[160];
    snprintf(buf, sizeof buf, "TQ2_1 NEON kernel self-test %s (neon=%.6f ref=%.6f)",
             fast == ref ? "PASSED" : "FAILED", fast, ref);
    return buf;
}

struct Engine {
    llama_model * model = nullptr;
    const llama_vocab * vocab = nullptr;
    json config;
    std::unique_ptr<kitten::token_map> tm;
    std::unique_ptr<OnnxDecoder> decoder;
    int threads = 4;

    ~Engine() {
        if (model) llama_model_free(model);
    }
};

struct Batch {
    llama_batch b;
    explicit Batch(int n, int embd = 0) : b(llama_batch_init(n, embd, 1)) {}
    ~Batch() { llama_batch_free(b); }
    void position(int i, int pos, bool logits) {
        b.pos[i] = pos; b.n_seq_id[i] = 1; b.seq_id[i][0] = 0; b.logits[i] = logits;
    }
};

std::string utf8(JNIEnv * env, jbyteArray bytes) {
    jsize n = env->GetArrayLength(bytes);
    std::string s(static_cast<size_t>(n), '\0');
    env->GetByteArrayRegion(bytes, 0, n, reinterpret_cast<jbyte *>(s.data()));
    return s;
}

std::vector<int> tokenize(const llama_vocab * vocab, const std::string & text) {
    int n = llama_tokenize(vocab, text.data(), text.size(), nullptr, 0, false, true);
    if (n == 0) return {};
    std::vector<int> ids(-n);
    n = llama_tokenize(vocab, text.data(), text.size(), ids.data(), ids.size(), false, true);
    if (n < 0) throw std::runtime_error("tokenization failed");
    ids.resize(n);
    return ids;
}

void throwJava(JNIEnv * env, const char * msg) {
    LOGE("%s", msg);
    jclass cls = env->FindClass("java/lang/IllegalStateException");
    if (cls) env->ThrowNew(cls, msg);
}

std::vector<int> generate(Engine & e, const std::string & text, const json & ref,
                          int seed, bool expressive, int max_tokens) {
    const json & gen_cfg = e.config.contains("generation") ? e.config.at("generation") : json::object();

    auto speaker = ref.at("speaker").get<std::vector<float>>();
    if (speaker.size() != size_t(llama_model_n_embd(e.model)))
        throw std::runtime_error("speaker projection dimension mismatch");
    auto ref_text = tokenize(e.vocab, ref.at("transcript").get<std::string>());
    auto ref_audio = ref.at("reference_tokens").get<std::vector<int>>();
    std::vector<int> emotion;
    if (expressive && gen_cfg.contains("emotion_control"))
        emotion = tokenize(e.vocab, gen_cfg.at("emotion_control").get<std::string>());

    const kitten::token_map & tm = *e.tm;
    auto ids = kitten::prompt(tm, tokenize(e.vocab, text), ref_text, ref_audio, emotion,
                              gen_cfg.value("use_reference_prompt", true));

    const auto & preset = e.config.at("decode_presets").at(expressive ? "expressive" : "stable");
    kitten::sampling s;
    s.temperature = preset.at("temperature").get<float>();
    s.top_k = preset.at("top_k").get<int>();
    s.top_p = preset.at("top_p").get<float>();
    s.min_p = preset.value("min_p", 0.f);
    s.repetition = 1.1f;
    s.window = gen_cfg.value("repetition_window", 0);
    s.run_penalty = 1.3f;
    s.grace = 10;

    auto cp = llama_context_default_params();
    cp.n_ctx = ids.size() + max_tokens;
    cp.n_batch = 512;
    cp.n_ubatch = 512;
    cp.n_threads = e.threads;
    cp.n_threads_batch = e.threads;
    // Flash attention OFF: the CPU kernel accumulates V in fp16 for an fp16 KV cache, which
    // overflows to inf on long lines (~750+ positions) and turns every logit NaN. The non-FA
    // path accumulates in f32 and decodes at the same speed on the phone.
    cp.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_DISABLED;
    std::unique_ptr<llama_context, decltype(&llama_free)> ctx(llama_init_from_model(e.model, cp), llama_free);
    if (!ctx) throw std::runtime_error("cannot initialize context");

    {   // The voice's speaker projection is fed as one embedding "token" at position 0.
        Batch b(1, speaker.size());
        b.b.n_tokens = 1;
        std::copy(speaker.begin(), speaker.end(), b.b.embd);
        b.position(0, 0, false);
        if (llama_decode(ctx.get(), b.b)) throw std::runtime_error("speaker prefill failed");
    }
    for (size_t offset = 1; offset < ids.size();) {
        int n = int(std::min(size_t(512), ids.size() - offset));
        Batch b(n);
        b.b.n_tokens = n;
        for (int i = 0; i < n; ++i) {
            b.b.token[i] = ids[offset + i];
            b.position(i, int(offset + i), offset + i + 1 == ids.size());
        }
        if (llama_decode(ctx.get(), b.b)) throw std::runtime_error("prompt prefill failed");
        offset += n;
    }

    const int n_vocab = llama_vocab_n_tokens(e.vocab);
    std::mt19937 rng(seed);
    std::vector<int> history = ids, audio_ids;
    for (int step = 0; step < max_tokens; ++step) {
        const float * raw = llama_get_logits_ith(ctx.get(), -1);
        std::vector<float> scores(raw, raw + n_vocab);
        // Upstream's top-p reads order.back() on an empty candidate list when no logit is
        // finite — a SIGSEGV that kills the whole app. Fail this line cleanly instead.
        if (std::none_of(scores.begin(), scores.end(), [](float v) { return std::isfinite(v); })) {
            char msg[128];
            snprintf(msg, sizeof msg, "all logits non-finite at step %d (position %zu)",
                     step, history.size());
            throw std::runtime_error(msg);
        }
        kitten::process(scores, history, ids.size(), tm, s);
        int token = kitten::sample(scores, rng, false);
        history.push_back(token);
        if (token == tm.speech_end || token == tm.stop) break;
        if (token >= tm.base && token < tm.base + tm.count) audio_ids.push_back(token - tm.base);
        if (step + 1 < max_tokens) {
            Batch b(1);
            b.b.n_tokens = 1;
            b.b.token[0] = token;
            b.position(0, int(history.size() - 1), true);
            if (llama_decode(ctx.get(), b.b)) throw std::runtime_error("generation failed");
        }
    }
    return audio_ids;
}

} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_nimbusbg_kittentts_KittenNative_nativeLoad(JNIEnv * env, jclass, jbyteArray model_path,
                                                   jbyteArray decoder_path, jbyteArray config_json,
                                                   jint threads) {
    try {
        static bool backend_ready = false;
        if (!backend_ready) {
            ggml_backend_load_all();
            llama_backend_init();
            backend_ready = true;
        }
        auto e = std::make_unique<Engine>();
        e->config = json::parse(utf8(env, config_json));
        e->tm = std::make_unique<kitten::token_map>(e->config.at("token_map"));
        e->threads = threads;

        auto mp = llama_model_default_params();
        mp.n_gpu_layers = 0;   // CPU only
        std::string path = utf8(env, model_path);
        e->model = llama_model_load_from_file(path.c_str(), mp);
        if (!e->model) throw std::runtime_error("cannot load language model " + path);
        e->vocab = llama_model_get_vocab(e->model);
        if (e->tm->base + e->tm->count > llama_vocab_n_tokens(e->vocab))
            throw std::runtime_error("token map exceeds vocabulary");
        LOGI("loaded %s (%d threads, %s)", path.c_str(), threads, llama_print_system_info());

        e->decoder = std::make_unique<OnnxDecoder>(utf8(env, decoder_path), threads);
        return reinterpret_cast<jlong>(e.release());
    } catch (const std::exception & ex) {
        throwJava(env, ex.what());
        return 0;
    }
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_nimbusbg_kittentts_KittenNative_nativeSynthesize(JNIEnv * env, jclass, jlong handle,
                                                         jbyteArray text, jbyteArray voice_json,
                                                         jint seed, jboolean expressive, jint max_tokens) {
    try {
        auto * e = reinterpret_cast<Engine *>(handle);
        if (!e) throw std::runtime_error("engine not loaded");
        const json voice = json::parse(utf8(env, voice_json));
        auto ids = generate(*e, utf8(env, text), voice, seed, expressive, max_tokens);
        if (ids.empty()) throw std::runtime_error("language model produced no speech tokens");
        std::vector<int64_t> tokens(ids.begin(), ids.end());
        std::vector<float> audio = e->decoder->decode(tokens, voice);
        jfloatArray out = env->NewFloatArray(jsize(audio.size()));
        if (!out) return nullptr;   // OutOfMemoryError already pending
        env->SetFloatArrayRegion(out, 0, jsize(audio.size()), audio.data());
        return out;
    } catch (const std::exception & ex) {
        throwJava(env, ex.what());
        return nullptr;
    }
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nimbusbg_kittentts_KittenNative_nativeKernelSelfTest(JNIEnv * env, jclass) {
    std::string result = kernel_self_test();
    LOGI("%s", result.c_str());
    return env->NewStringUTF(result.c_str());
}

extern "C" JNIEXPORT void JNICALL
Java_com_nimbusbg_kittentts_KittenNative_nativeFree(JNIEnv *, jclass, jlong handle) {
    delete reinterpret_cast<Engine *>(handle);
}
