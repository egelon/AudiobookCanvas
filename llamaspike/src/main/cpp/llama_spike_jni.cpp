// JNI for the debug-only on-device LLM spike (see llamaspike/README.md).
// One chat completion per call: the model's own chat template renders the messages, an optional
// JSON schema becomes a grammar that constrains sampling, and the reply is returned whole.
#include <jni.h>
#include <sched.h>
#include <unistd.h>
#include <cerrno>
#include <android/log.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstring>
#include <stdexcept>
#include <string>
#include <vector>

#include "ggml-backend.h"
#include "llama.h"
#include "common.h"
#include "chat.h"
#include "sampling.h"
#include "json-schema-to-grammar.h"

#define TAG "LlamaSpikeJni"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {

const int N_BATCH = 512;

struct Engine {
    llama_model *             model = nullptr;
    llama_context *           ctx   = nullptr;
    common_chat_templates_ptr tmpls;
    // The model's add-ons (LoRA) in the order they were given; null where a file would not load. They are
    // freed with the model.
    std::vector<llama_adapter_lora *> add_ons;
};

std::atomic<bool> g_cancel{false};
bool              g_backend_ready = false;

void log_callback(enum ggml_log_level level, const char * text, void *) {
    // INFO is dropped except the context setup lines worth knowing on a phone (flash attention as
    // resolved from 'auto', KV cache size/type, batch sizes, CPU repacking).
    if (level == GGML_LOG_LEVEL_INFO && text != nullptr
        && (strstr(text, "flash_attn") || strstr(text, "KV") || strstr(text, "n_ubatch") || strstr(text, "n_batch")
            || strstr(text, "repack") || strstr(text, "n_ctx") || strstr(text, "ggml-hex") || strstr(text, "offloaded")
            || strstr(text, "buffer size"))) {
        __android_log_print(ANDROID_LOG_INFO, TAG, "%s", text);
    } else if (level == GGML_LOG_LEVEL_ERROR) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "%s", text);
    } else if (level == GGML_LOG_LEVEL_WARN) {
        __android_log_print(ANDROID_LOG_WARN, TAG, "%s", text);
    }
}

void throw_java(JNIEnv * env, const std::string & message) {
    if (env->ExceptionCheck()) {
        return;
    }
    env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), message.c_str());
}

// Text crosses JNI as UTF-8 byte arrays: NewStringUTF wants MODIFIED UTF-8 and a token piece can
// end in the middle of a multi-byte character (Cyrillic), which it would mangle.
std::string to_string(JNIEnv * env, jbyteArray bytes) {
    if (bytes == nullptr) {
        return "";
    }
    const jsize n = env->GetArrayLength(bytes);
    std::string out(static_cast<size_t>(n), '\0');
    if (n > 0) {
        env->GetByteArrayRegion(bytes, 0, n, reinterpret_cast<jbyte *>(&out[0]));
    }
    return out;
}

jbyteArray to_bytes(JNIEnv * env, const std::string & s) {
    jbyteArray out = env->NewByteArray(static_cast<jsize>(s.size()));
    if (out != nullptr && !s.empty()) {
        env->SetByteArrayRegion(out, 0, static_cast<jsize>(s.size()), reinterpret_cast<const jbyte *>(s.data()));
    }
    return out;
}

double ms_since(std::chrono::steady_clock::time_point t0) {
    return std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
}

bool ends_with(const std::string & s, const std::string & suffix) {
    return !suffix.empty() && s.size() >= suffix.size()
        && s.compare(s.size() - suffix.size(), suffix.size(), suffix) == 0;
}

void start_backend() {
    if (!g_backend_ready) {
        llama_log_set(log_callback, nullptr);
        llama_backend_init();
        g_backend_ready = true;
    }
}

// The phone's AI chip (Qualcomm Hexagon) as the engine sees it, or null: no such chip, a driver that would
// not open, or a build without the chip code (see llamaspike/README.md).
ggml_backend_dev_t find_chip() {
    for (size_t i = 0; i < ggml_backend_dev_count(); i++) {
        ggml_backend_dev_t dev = ggml_backend_dev_get(i);
        if (strncmp(ggml_backend_dev_name(dev), "HTP", 3) == 0) {
            return dev;
        }
    }
    return nullptr;
}

} // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_nimbusbg_llamaspike_LlamaSpike_nativeHasChip(JNIEnv *, jclass) {
    start_backend();
    return find_chip() != nullptr ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_com_nimbusbg_llamaspike_LlamaSpike_nativeSystemInfo(JNIEnv * env, jclass) {
    return env->NewStringUTF(llama_print_system_info());
}

JNIEXPORT jlong JNICALL
Java_com_nimbusbg_llamaspike_LlamaSpike_nativeLoad(JNIEnv * env, jclass, jstring jpath, jint n_ctx, jint n_threads,
                                                    jint n_threads_batch, jobjectArray jadd_ons, jboolean on_chip) {
    start_backend();
    const char * path = env->GetStringUTFChars(jpath, nullptr);
    std::string  model_path(path);
    env->ReleaseStringUTFChars(jpath, path);

    try {
        auto engine = new Engine();

        llama_model_params mparams = llama_model_default_params();
        ggml_backend_dev_t devices[2] = {nullptr, nullptr};
        if (on_chip == JNI_TRUE) {
            devices[0] = find_chip();
            if (devices[0] == nullptr) {
                delete engine;
                throw_java(env, "no AI chip the engine can open");
                return 0;
            }
            mparams.n_gpu_layers = -1; // all layers
        } else {
            mparams.n_gpu_layers = 0;  // CPU only...
        }
        mparams.devices = devices;     // ...and with an empty list not even single operations go to a chip
        engine->model = llama_model_load_from_file(model_path.c_str(), mparams);
        if (engine->model == nullptr) {
            delete engine;
            throw_java(env, "llama_model_load_from_file failed for " + model_path);
            return 0;
        }
        // Before the context, which sizes its graphs for them. Loading one does not switch it on.
        for (jsize i = 0; i < env->GetArrayLength(jadd_ons); i++) {
            auto         jadd_on = static_cast<jstring>(env->GetObjectArrayElement(jadd_ons, i));
            const char * chars   = env->GetStringUTFChars(jadd_on, nullptr);
            engine->add_ons.push_back(llama_adapter_lora_init(engine->model, chars));
            if (engine->add_ons.back() == nullptr) {
                LOGE("the add-on %s would not load", chars);
            }
            env->ReleaseStringUTFChars(jadd_on, chars);
            env->DeleteLocalRef(jadd_on);
        }

        llama_context_params cparams = llama_context_default_params();
        cparams.n_ctx           = static_cast<uint32_t>(n_ctx);
        cparams.n_batch         = N_BATCH;
        cparams.n_ubatch        = N_BATCH;
        // Generation (one token at a time) is memory-bound; prompt reading (batches) is compute-bound
        // and scales with more cores - so the two thread counts are set separately.
        cparams.n_threads       = n_threads;
        cparams.n_threads_batch = n_threads_batch > 0 ? n_threads_batch : n_threads;
        if (on_chip == JNI_TRUE) {
            // The chip can address about 3.2 GB at once. The full cache of the sliding-window layers would take
            // 600 MB of that at 16K tokens and is only needed to rewind a conversation; every generation here
            // starts from an empty context.
            cparams.swa_full = false;
        }
        engine->ctx = llama_init_from_model(engine->model, cparams);
        if (engine->ctx == nullptr) {
            llama_model_free(engine->model);
            delete engine;
            throw_java(env, "llama_init_from_model failed (context " + std::to_string(n_ctx) + ")");
            return 0;
        }

        engine->tmpls = common_chat_templates_init(engine->model, "");
        LOGI("loaded %s, n_ctx=%u, threads=%d, threads_batch=%d, %s", model_path.c_str(), llama_n_ctx(engine->ctx),
             cparams.n_threads, cparams.n_threads_batch, on_chip == JNI_TRUE ? "AI chip" : "processor");
        return reinterpret_cast<jlong>(engine);
    } catch (const std::exception & e) {
        throw_java(env, std::string("load failed: ") + e.what());
        return 0;
    }
}

JNIEXPORT jstring JNICALL
Java_com_nimbusbg_llamaspike_LlamaSpike_nativeModelInfo(JNIEnv * env, jclass, jlong handle) {
    auto engine = reinterpret_cast<Engine *>(handle);
    char desc[256] = {0};
    llama_model_desc(engine->model, desc, sizeof(desc));
    const std::string info = std::string(desc)
        + ", file " + std::to_string(llama_model_size(engine->model) / (1024 * 1024)) + " MB"
        + ", trained ctx " + std::to_string(llama_model_n_ctx_train(engine->model))
        + ", ctx " + std::to_string(llama_n_ctx(engine->ctx));
    return env->NewStringUTF(info.c_str());
}

JNIEXPORT void JNICALL
Java_com_nimbusbg_llamaspike_LlamaSpike_nativeCancel(JNIEnv *, jclass) {
    g_cancel.store(true);
}

// Restricts the CALLING thread to the CPUs in `mask` (bit n = cpu n; 0 = every CPU). ggml's worker
// threads are created from the thread that loads / generates and inherit its affinity, so pinning the
// model's thread before load + generate keeps all of its work on those cores (e.g. the slower, cooler
// cluster). Returns 0, or the errno.
JNIEXPORT jint JNICALL
Java_com_nimbusbg_llamaspike_LlamaSpike_nativePinCurrentThread(JNIEnv *, jclass, jlong mask) {
    cpu_set_t set;
    CPU_ZERO(&set);
    const long n_cpu = sysconf(_SC_NPROCESSORS_CONF);
    for (int c = 0; c < n_cpu && c < 64; c++) {
        if (mask == 0 || (static_cast<unsigned long long>(mask) >> c) & 1ULL) {
            CPU_SET(c, &set);
        }
    }
    if (sched_setaffinity(0, sizeof(set), &set) != 0) {
        const int err = errno;
        LOGE("sched_setaffinity(0x%llx) failed: %d", static_cast<unsigned long long>(mask), err);
        return err;
    }
    LOGI("thread pinned to cpu mask 0x%llx", static_cast<unsigned long long>(mask));
    return 0;
}

JNIEXPORT void JNICALL
Java_com_nimbusbg_llamaspike_LlamaSpike_nativeFree(JNIEnv *, jclass, jlong handle) {
    auto engine = reinterpret_cast<Engine *>(handle);
    if (engine == nullptr) {
        return;
    }
    engine->tmpls.reset();
    llama_free(engine->ctx);
    llama_model_free(engine->model);
    delete engine;
}

// Switches the add-on `index` on for the next generations and every other one off; -1 = the model alone.
// False (and the model alone) when that add-on did not load.
JNIEXPORT jboolean JNICALL
Java_com_nimbusbg_llamaspike_LlamaSpike_nativeUseAddOn(JNIEnv *, jclass, jlong handle, jint index) {
    auto engine = reinterpret_cast<Engine *>(handle);
    llama_adapter_lora * add_on =
        index >= 0 && index < static_cast<jint>(engine->add_ons.size()) ? engine->add_ons[index] : nullptr;
    float scale = 1.0f;
    llama_set_adapters_lora(engine->ctx, &add_on, add_on == nullptr ? 0 : 1, &scale);
    return index < 0 || add_on != nullptr ? JNI_TRUE : JNI_FALSE;
}

// Reads `jtext` from an empty context with the add-on in use and says what the model expects at its last `places`
// positions: { most likely next token, probability of the token that really follows } per position. Two places that
// compute the same model (processor, chip) must give the same numbers, up to rounding.
JNIEXPORT jfloatArray JNICALL
Java_com_nimbusbg_llamaspike_LlamaSpike_nativeExpectations(JNIEnv * env, jclass, jlong handle, jbyteArray jtext, jint places) {
    auto engine = reinterpret_cast<Engine *>(handle);
    try {
        const llama_vocab *      vocab   = llama_model_get_vocab(engine->model);
        const int                n_vocab = llama_vocab_n_tokens(vocab);
        std::vector<llama_token> tokens  = common_tokenize(vocab, to_string(env, jtext), true, true);
        const int                total   = static_cast<int>(tokens.size()) - 1;   // the last one is only looked up
        if (total < places || total >= static_cast<int>(llama_n_ctx(engine->ctx))) {
            throw std::runtime_error("a text of " + std::to_string(total + 1) + " tokens does not fit");
        }
        std::vector<jfloat> out;
        llama_memory_clear(llama_get_memory(engine->ctx), true);
        common_batch batch(engine->ctx);
        for (int i = 0; i < total; i += N_BATCH) {
            const int n = std::min(N_BATCH, total - i);
            batch.clear();
            for (int j = 0; j < n; j++) {
                batch.add(tokens[i + j], i + j, 0, i + j >= total - places);
            }
            if (llama_process(engine->ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0) {
                throw std::runtime_error("decode failed");
            }
            for (int j = std::max(0, total - places - i); j < n; j++) {
                const float * l   = llama_get_logits_ith(engine->ctx, j);
                const int     top = static_cast<int>(std::max_element(l, l + n_vocab) - l);
                double        sum = 0;
                for (int k = 0; k < n_vocab; k++) {
                    sum += std::exp(static_cast<double>(l[k] - l[top]));
                }
                out.push_back(static_cast<jfloat>(top));
                out.push_back(static_cast<jfloat>(std::exp(static_cast<double>(l[tokens[i + j + 1]] - l[top])) / sum));
            }
        }
        llama_memory_clear(llama_get_memory(engine->ctx), true);
        jfloatArray result = env->NewFloatArray(static_cast<jsize>(out.size()));
        env->SetFloatArrayRegion(result, 0, static_cast<jsize>(out.size()), out.data());
        return result;
    } catch (const std::exception & e) {
        LOGE("reading failed: %s", e.what());
        throw_java(env, std::string("reading failed: ") + e.what());
        return nullptr;
    }
}

// Returns { content, reasoning, raw, stats, prompt } as UTF-8 byte arrays. `stats` is
// "key=value;key=value". `progress` is LlamaSpike.Progress (returning false cancels).
JNIEXPORT jobjectArray JNICALL
Java_com_nimbusbg_llamaspike_LlamaSpike_nativeGenerate(
        JNIEnv * env, jclass, jlong handle, jobjectArray jroles, jobjectArray jcontents, jbyteArray jschema,
        jboolean thinking, jint max_tokens, jfloat temp, jint seed, jobject progress) {
    auto engine = reinterpret_cast<Engine *>(handle);
    g_cancel.store(false);

    jmethodID on_progress = nullptr;
    if (progress != nullptr) {
        on_progress = env->GetMethodID(env->GetObjectClass(progress), "onProgress", "(III[B)Z");
    }

    try {
        const llama_vocab * vocab = llama_model_get_vocab(engine->model);
        const int           n_ctx = static_cast<int>(llama_n_ctx(engine->ctx));

        common_chat_templates_inputs inputs;
        const jsize n_msgs = env->GetArrayLength(jroles);
        for (jsize i = 0; i < n_msgs; i++) {
            auto jrole    = static_cast<jbyteArray>(env->GetObjectArrayElement(jroles, i));
            auto jcontent = static_cast<jbyteArray>(env->GetObjectArrayElement(jcontents, i));
            common_chat_msg msg;
            msg.role    = to_string(env, jrole);
            msg.content = to_string(env, jcontent);
            inputs.messages.push_back(msg);
            env->DeleteLocalRef(jrole);
            env->DeleteLocalRef(jcontent);
        }
        inputs.json_schema           = to_string(env, jschema);
        inputs.enable_thinking       = thinking == JNI_TRUE;
        inputs.reasoning_format      = thinking == JNI_TRUE ? COMMON_REASONING_FORMAT_DEEPSEEK : COMMON_REASONING_FORMAT_NONE;
        inputs.add_generation_prompt = true;
        inputs.use_jinja             = true;

        common_chat_session session(engine->tmpls.get(), vocab, inputs);
        const std::string   prompt = session.prompt().str();

        std::vector<llama_token> tokens = common_tokenize(vocab, prompt, true, true);
        // The template usually renders BOS itself; drop the duplicate the tokenizer may prepend.
        const llama_token bos = llama_vocab_bos(vocab);
        if (tokens.size() >= 2 && tokens[0] == bos && tokens[1] == bos) {
            tokens.erase(tokens.begin());
        }
        const int n_prompt = static_cast<int>(tokens.size());
        if (n_prompt + 64 >= n_ctx) {
            throw std::runtime_error("prompt is " + std::to_string(n_prompt) + " tokens, context is only "
                                     + std::to_string(n_ctx));
        }

        common_params_sampling sparams;
        sparams.seed  = static_cast<uint32_t>(seed);
        sparams.temp  = temp;
        sparams.top_k = 40;
        sparams.top_p = 0.95f;
        sparams.min_p = 0.05f;
        session.apply_sampling(sparams);
        if (thinking != JNI_TRUE && !inputs.json_schema.empty()) {
            // Thinking OFF = the schema grammar from the FIRST token (like the PC lab's raw mode). The
            // chat handler's grammar for Gemma 4 is lazy: it lets the model open a thought channel
            // first and only constrains once the JSON starts, so a reply that never starts the JSON
            // ran unconstrained (seen: '<|channel>thought...' then 'L1: Child' lines until the context
            // was full). USER type = no prefill of the generation prompt through the grammar.
            sparams.grammar          = {COMMON_GRAMMAR_TYPE_USER,
                                        json_schema_to_grammar(common_json::parse(inputs.json_schema))};
            sparams.grammar_lazy      = false;
            sparams.grammar_triggers.clear();
            sparams.generation_prompt.clear();
        }
        common_sampler_ptr sampler(common_sampler_init(engine->model, sparams));
        if (!sampler) {
            throw std::runtime_error("sampler init failed (grammar rejected?)");
        }

        llama_memory_clear(llama_get_memory(engine->ctx), true);
        common_batch batch(engine->ctx);

        // ---- prompt ----
        const auto t_prompt = std::chrono::steady_clock::now();
        std::string stop    = "max_tokens";
        bool        aborted = false;
        for (int i = 0; i < n_prompt && !aborted; i += N_BATCH) {
            const int n = std::min(N_BATCH, n_prompt - i);
            batch.clear();
            for (int j = 0; j < n; j++) {
                batch.add(tokens[i + j], i + j, 0, i + j == n_prompt - 1);
            }
            if (llama_process(engine->ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0) {
                throw std::runtime_error("decode failed while reading the prompt");
            }
            if (on_progress != nullptr
                && env->CallBooleanMethod(progress, on_progress, i + n, n_prompt, 0, nullptr) == JNI_FALSE) {
                aborted = true;
            }
            if (env->ExceptionCheck()) {
                return nullptr;
            }
            if (g_cancel.load()) {
                aborted = true;
            }
        }
        const double prompt_ms = ms_since(t_prompt);

        // ---- generation ----
        const auto        t_gen = std::chrono::steady_clock::now();
        common_chat_input generated;
        std::string       raw;
        int               n_gen = 0;
        int               pos   = n_prompt;
        if (aborted) {
            stop = "cancelled";
        }
        while (!aborted && n_gen < max_tokens) {
            const llama_token token = common_sampler_sample(sampler.get(), engine->ctx, -1);
            common_sampler_accept(sampler.get(), token, true);
            if (llama_vocab_is_eog(vocab, token)) {
                stop = "eos";
                break;
            }
            const std::string piece = common_token_to_piece(vocab, token, true);
            raw += piece;
            generated.append(piece, token);
            n_gen++;

            bool hit_stop = false;
            for (const auto & s : session.additional_stops()) {
                if (ends_with(raw, s)) {
                    hit_stop = true;
                }
            }
            if (hit_stop) {
                stop = "stop_string";
                break;
            }
            if (pos + 1 >= n_ctx) {
                stop = "context_full";
                break;
            }
            batch.clear();
            batch.add(token, pos++, 0, true);
            if (llama_process(engine->ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0) {
                throw std::runtime_error("decode failed after " + std::to_string(n_gen) + " generated tokens");
            }

            if (on_progress != nullptr) {
                jbyteArray jpiece = to_bytes(env, piece);
                const bool go_on  = env->CallBooleanMethod(progress, on_progress, n_prompt, n_prompt, n_gen, jpiece) == JNI_TRUE;
                env->DeleteLocalRef(jpiece);
                if (env->ExceptionCheck()) {
                    return nullptr;
                }
                if (!go_on) {
                    stop = "cancelled";
                    break;
                }
            }
            if (g_cancel.load()) {
                stop = "cancelled";
                break;
            }
        }
        const double gen_ms = ms_since(t_gen);

        std::string content   = raw;
        std::string reasoning;
        try {
            const common_chat_msg & msg = session.finish(generated);
            content   = msg.content;
            reasoning = msg.reasoning_content;
        } catch (const std::exception & e) {
            LOGE("reply parse failed, returning raw text: %s", e.what());
        }

        const std::string stats =
            "prompt_tokens=" + std::to_string(n_prompt) + ";gen_tokens=" + std::to_string(n_gen)
            + ";prompt_ms=" + std::to_string(static_cast<long long>(prompt_ms))
            + ";gen_ms=" + std::to_string(static_cast<long long>(gen_ms))
            + ";stop=" + stop
            + ";grammar=" + (session.grammar().empty() ? "none" : "yes")
            + ";format=" + common_chat_format_name(session.format());

        jobjectArray out = env->NewObjectArray(5, env->FindClass("[B"), nullptr);
        const std::string * parts[5] = {&content, &reasoning, &raw, &stats, &prompt};
        for (int i = 0; i < 5; i++) {
            jbyteArray b = to_bytes(env, *parts[i]);
            env->SetObjectArrayElement(out, i, b);
            env->DeleteLocalRef(b);
        }
        return out;
    } catch (const std::exception & e) {
        LOGE("generate failed: %s", e.what());
        throw_java(env, std::string("generate failed: ") + e.what());
        return nullptr;
    }
}

} // extern "C"
