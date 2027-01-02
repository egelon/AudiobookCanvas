#include "npu_bench.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <mutex>
#include <unistd.h>

#include "ggml-backend.h"
#include "llama.h"

namespace npu {

namespace {

const int CONTEXT = 4096;

std::mutex               g_log_lock;
std::vector<std::string> g_log;
std::string              g_log_open;   // a line can arrive in pieces

bool worth_keeping(ggml_log_level level, const std::string & s) {
    if (s.find("control-looking") != std::string::npos || s.find("CPU_Mapped") != std::string::npos) {
        return false;   // dozens of lines, always the same
    }
    if (level == GGML_LOG_LEVEL_ERROR || level == GGML_LOG_LEVEL_WARN) {
        return true;
    }
    for (const char * k : {"ggml-hex", "buffer size", "graph splits", "offloaded", "flash_attn"}) {
        if (s.find(k) != std::string::npos) {
            return true;
        }
    }
    return false;
}

void on_log(ggml_log_level level, const char * text, void *) {
    if (text == nullptr) {
        return;
    }
    std::lock_guard<std::mutex> lock(g_log_lock);
    g_log_open += text;
    size_t at;
    while ((at = g_log_open.find('\n')) != std::string::npos) {
        std::string line = g_log_open.substr(0, at);
        g_log_open.erase(0, at + 1);
        if (!line.empty() && g_log.size() < 400 && worth_keeping(level, line)) {
            g_log.push_back(line);
        }
    }
}

void start_backend() {
    static std::once_flag once;
    std::call_once(once, [] {
        llama_log_set(on_log, nullptr);
        llama_backend_init();
    });
}

ggml_backend_dev_t chip() {
    for (size_t i = 0; i < ggml_backend_dev_count(); i++) {
        ggml_backend_dev_t dev = ggml_backend_dev_get(i);
        if (strncmp(ggml_backend_dev_name(dev), "HTP", 3) == 0) {
            return dev;
        }
    }
    return nullptr;
}

double seconds_since(std::chrono::steady_clock::time_point t0) {
    return std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count();
}

}  // namespace

std::vector<std::string> take_log() {
    std::lock_guard<std::mutex> lock(g_log_lock);
    std::vector<std::string> out;
    out.swap(g_log);
    return out;
}

bool chip_ready(std::string & why) {
    start_backend();
    if (chip() != nullptr) {
        return true;
    }
    why = "the engine found no Hexagon chip it can open";
    return false;
}

std::string passage(int tokens) {
    static const char * who[]   = {"Mira", "the ferryman", "Old Tobias", "Captain Hale", "the innkeeper", "Anselm", "Ruth"};
    static const char * did[]   = {"leaned over the railing", "counted the lanterns twice", "pulled the wet cloak tighter",
                                   "listened at the door", "set the kettle down", "folded the map along its old crease",
                                   "looked back at the road", "struck a match and let it burn"};
    static const char * where[] = {"while rain hammered the slates", "as the last cart rolled past the mill",
                                   "before the bells had finished", "where the river bent toward the quarry",
                                   "under the crooked sign", "with the dog asleep by the grate"};
    static const char * said[]  = {"We should not stay here tonight", "You promised me the truth", "Nobody has crossed since autumn",
                                   "Put that letter away", "I heard it too", "Ask me again in the morning",
                                   "That bridge will never hold", "He left without his boots"};
    static const char * tag[]   = {"said", "whispered", "answered", "called", "muttered"};
    uint32_t    r    = 20270102;   // fixed: every run, on every machine, reads the same text
    auto        pick = [&r](int n) { r = r * 1664525u + 1013904223u; return (int) ((r >> 16) % (uint32_t) n); };
    std::string out;
    // about 30 tokens a turn, and some to spare
    for (int i = 0; i < tokens / 20 + 8; i++) {
        const char * a = who[pick(7)];
        const char * b = who[pick(7)];
        out += std::string("In the year ") + std::to_string(1700 + pick(250)) + ", " + a + " " + did[pick(8)] + " "
             + where[pick(6)] + ". \u201c" + said[pick(8)] + ",\u201d " + b + " " + tag[pick(5)] + ". ";
    }
    return out;
}

bool Runner::open(Where where, const char * path, int fd, int threads) {
    close();
    start_backend();
    threads_ = threads;

    ggml_backend_dev_t   none[1] = {nullptr};
    ggml_backend_dev_t   npu[2]  = {nullptr, nullptr};
    llama_model_params   params  = llama_model_default_params();
    if (where == Where::CHIP) {
        npu[0] = chip();
        if (npu[0] == nullptr) {
            say_("The AI chip is not available.");
            return false;
        }
        params.devices      = npu;
        params.n_gpu_layers = -1;
    } else {
        params.devices      = none;   // not even the operations llama.cpp would hand to a chip on its own
        params.n_gpu_layers = 0;
    }

    const auto t0 = std::chrono::steady_clock::now();
    if (fd >= 0) {
        const int copy = dup(fd);
        FILE *    f    = copy >= 0 ? fdopen(copy, "rb") : nullptr;
        if (f == nullptr) {
            say_("The model file could not be opened.");
            if (copy >= 0) { ::close(copy); }
            return false;
        }
        rewind(f);   // a duplicate shares the position of the one before
        model_ = llama_model_load_from_file_ptr(f, params);
        fclose(f);
    } else {
        model_ = llama_model_load_from_file(path, params);
    }
    if (model_ == nullptr) {
        say_("The model could not be loaded.");
        return false;
    }
    char line[96];
    snprintf(line, sizeof line, "  loaded in %.0f s", seconds_since(t0));
    say_(line);
    return true;
}

bool Runner::context(int batch_width) {
    if (ctx_ != nullptr) {
        llama_free(ctx_);
        ctx_ = nullptr;
    }
    width_ = batch_width;
    llama_context_params params = llama_context_default_params();
    params.n_ctx           = CONTEXT;
    params.n_batch         = (uint32_t) batch_width;
    params.n_ubatch        = (uint32_t) batch_width;
    params.n_threads       = threads_;
    params.n_threads_batch = threads_;
    ctx_ = llama_init_from_model(model_, params);
    if (ctx_ == nullptr) {
        say_("  no working space for a batch width of " + std::to_string(batch_width));
        return false;
    }
    return true;
}

void Runner::close() {
    if (ctx_ != nullptr) {
        llama_free(ctx_);
        ctx_ = nullptr;
    }
    if (model_ != nullptr) {
        llama_model_free(model_);
        model_ = nullptr;
    }
}

int Runner::vocabulary() const {
    return llama_vocab_n_tokens(llama_model_get_vocab(model_));
}

std::vector<int> Runner::prompt(int tokens) const {
    const llama_vocab * vocab = llama_model_get_vocab(model_);
    auto tokenize = [vocab](const std::string & s, bool start) {
        std::vector<int> t(s.size() + 8);
        const int n = llama_tokenize(vocab, s.c_str(), (int32_t) s.size(), t.data(), (int32_t) t.size(), start, true);
        t.resize((size_t) std::max(n, 0));
        return t;
    };
    std::vector<int> head = tokenize("<|turn>user\nContinue this story in the same style.\n\n", true);
    std::vector<int> tail = tokenize("<turn|>\n<|turn>model\n", false);
    std::vector<int> body = tokenize(passage(tokens), false);
    const size_t     room = (size_t) tokens - head.size() - tail.size();
    body.resize(std::min(body.size(), room));
    head.insert(head.end(), body.begin(), body.end());
    head.insert(head.end(), tail.begin(), tail.end());
    return head;
}

bool Runner::run(const std::vector<int> & prompt, int write, Speed & out, std::string * answer) {
    const llama_vocab * vocab = llama_model_get_vocab(model_);
    std::vector<int>    in    = prompt;
    llama_memory_clear(llama_get_memory(ctx_), true);
    auto t0 = std::chrono::steady_clock::now();
    for (size_t at = 0; at < in.size(); at += (size_t) width_) {
        if (stop_()) { return false; }
        const int n = (int) std::min(in.size() - at, (size_t) width_);
        if (llama_decode(ctx_, llama_batch_get_one(in.data() + at, n)) != 0) {
            say_("  reading failed");
            return false;
        }
    }
    llama_synchronize(ctx_);
    out.read_tokens = (int) in.size();
    out.read_s      = seconds_since(t0);

    const int n_vocab = llama_vocab_n_tokens(vocab);
    t0 = std::chrono::steady_clock::now();
    out.write_tokens = 0;
    for (int i = 0; i < write; i++) {
        if (stop_()) { return false; }
        const float * l = llama_get_logits_ith(ctx_, -1);
        int token = (int) (std::max_element(l, l + n_vocab) - l);
        if (answer != nullptr) {
            char piece[128];
            const int n = llama_token_to_piece(vocab, token, piece, sizeof piece, 0, false);
            if (n > 0) { answer->append(piece, (size_t) n); }
        }
        if (llama_decode(ctx_, llama_batch_get_one(&token, 1)) != 0) {
            say_("  writing failed");
            return false;
        }
        llama_synchronize(ctx_);
        out.write_tokens++;
    }
    out.write_s = seconds_since(t0);
    return true;
}

bool Runner::preferences(const std::vector<int> & prompt, int places, std::vector<float> & out) {
    const int n_vocab = vocabulary();
    const int total   = (int) prompt.size();
    out.clear();
    out.reserve((size_t) places * (size_t) n_vocab);
    llama_memory_clear(llama_get_memory(ctx_), true);
    llama_batch batch = llama_batch_init(width_, 0, 1);
    bool        fine  = true;
    for (int at = 0; fine && at < total; at += width_) {
        const int n = std::min(total - at, width_);
        batch.n_tokens = n;
        for (int i = 0; i < n; i++) {
            batch.token[i]     = prompt[(size_t) (at + i)];
            batch.pos[i]       = at + i;
            batch.n_seq_id[i]  = 1;
            batch.seq_id[i][0] = 0;
            batch.logits[i]    = at + i >= total - places;
        }
        fine = !stop_() && llama_decode(ctx_, batch) == 0;
        for (int i = 0; fine && i < n; i++) {
            if (!batch.logits[i]) { continue; }
            const float * l   = llama_get_logits_ith(ctx_, i);
            const float   top = *std::max_element(l, l + n_vocab);
            double        sum = 0;
            for (int k = 0; k < n_vocab; k++) { sum += std::exp((double) (l[k] - top)); }
            const float norm = top + (float) std::log(sum);
            for (int k = 0; k < n_vocab; k++) { out.push_back(l[k] - norm); }
        }
    }
    llama_batch_free(batch);
    if (!fine) { say_("  reading failed"); }
    return fine;
}

Agreement compare(const std::vector<float> & a, const std::vector<float> & b, int vocabulary) {
    Agreement r;
    const size_t v = (size_t) vocabulary;
    r.places = (int) (std::min(a.size(), b.size()) / v);
    for (int p = 0; p < r.places; p++) {
        const float * x = a.data() + (size_t) p * v;
        const float * y = b.data() + (size_t) p * v;
        r.same += std::max_element(x, x + v) - x == std::max_element(y, y + v) - y;
        double d = 0;
        for (size_t k = 0; k < v; k++) { d += std::exp((double) x[k]) * (double) (x[k] - y[k]); }
        r.divergence += std::isfinite(d) ? d : 99.0;
    }
    if (r.places > 0) { r.divergence /= r.places; }
    return r;
}


namespace {

std::string text(const char * format, double a, double b = 0, double c = 0) {
    char line[200];
    snprintf(line, sizeof line, format, a, b, c);
    return line;
}

std::string speeds(const Speed & s) {
    std::string out = text("read %.0f tokens in %.1f s: %.1f a second", s.read_tokens, s.read_s, s.read());
    if (s.write_tokens > 0) { out += text("; wrote %.0f: %.1f a second", s.write_tokens, s.write()); }
    return out;
}

std::string one_line(std::string s) {
    for (char & c : s) { if (c == '\n' || c == '\r') { c = ' '; } }
    return s;
}

}  // namespace

void full_test(const Plan & plan, const Say & say, const Stop & stop, const std::function<std::string()> & health) {
    const int   WRITE = 32, PLACES = 64, SHORT = 1024;
    const Where chip_side = plan.pretend ? Where::PROCESSOR : Where::CHIP;
    auto        log       = [&] { for (const std::string & l : take_log()) { say("    | " + l); } };

    std::string why;
    if (!plan.pretend && !chip_ready(why)) {
        log();
        say("RESULT: the AI chip cannot be used by this app: " + why + ".");
        return;
    }
    log();

    Speed              cold, warm;
    std::vector<float> by_processor, by_chip;
    std::string        answer;
    {
        say("1 of 5. The processor, the way the app works now (" + health() + ")");
        Runner r(say, stop);
        if (!r.open(Where::PROCESSOR, plan.path, plan.fd, plan.threads) || !r.context(512)) { log(); return; }
        if (!r.run(r.prompt(plan.tokens), WRITE, cold, &answer)) { log(); return; }
        say("  " + speeds(cold));
        say("  it wrote: " + one_line(answer));
        if (!r.preferences(r.prompt(SHORT), PLACES, by_processor)) { log(); return; }
        log();
    }

    double    sustained = 0;
    Speed     best;
    Agreement same;
    {
        say("2 of 5. The AI chip (" + health() + ")");
        Runner r(say, stop);
        if (!r.open(chip_side, plan.path, plan.fd, plan.threads)) {
            log();
            say("RESULT: the model could not be loaded onto the AI chip.");
            return;
        }
        int width = 0;
        for (int w : {256, 512, 1024}) {
            Speed s;
            answer.clear();
            if (!r.context(w) || !r.run(r.prompt(plan.tokens), WRITE, s, &answer)) {
                log();
                if (stop()) { return; }
                continue;
            }
            say("  batch " + std::to_string(w) + ": " + speeds(s));
            if (width == 0) { say("  it wrote: " + one_line(answer)); log(); }
            if (s.read() > best.read()) { best = s; width = w; }
        }
        if (width == 0) {
            say("RESULT: the AI chip could not read the passage.");
            return;
        }

        say("3 of 5. Does the AI chip give the same answers?");
        const int vocabulary = r.vocabulary();
        if (!r.context(width) || !r.preferences(r.prompt(SHORT), PLACES, by_chip)) { log(); return; }
        same = compare(by_processor, by_chip, vocabulary);
        say(text("  same next word at %.0f of %.0f places, difference %.4f", same.same, same.places, same.divergence));

        say(text("4 of 5. The AI chip without a break for %.0f seconds", plan.seconds));
        const std::vector<int> passage_tokens = r.prompt(plan.tokens);
        const auto             t0             = std::chrono::steady_clock::now();
        std::vector<double>    minutes;
        while (seconds_since(t0) < plan.seconds) {
            const auto m0     = std::chrono::steady_clock::now();
            double     tokens = 0, took = 0;
            do {
                Speed s;
                if (!r.run(passage_tokens, 0, s, nullptr)) { log(); return; }
                tokens += s.read_tokens;
                took += s.read_s;
            } while (seconds_since(m0) < 60 && seconds_since(t0) < plan.seconds);
            minutes.push_back(tokens / took);
            say(text("  after %.0f s: %.1f tokens a second", seconds_since(t0), minutes.back()) + " (" + health() + ")");
        }
        const size_t last = std::min<size_t>(2, minutes.size());
        for (size_t i = minutes.size() - last; i < minutes.size(); i++) { sustained += minutes[i] / (double) last; }
        log();
    }

    {
        say("5 of 5. The processor again, now that the phone is warm (" + health() + ")");
        Runner r(say, stop);
        if (r.open(Where::PROCESSOR, plan.path, plan.fd, plan.threads) && r.context(512)
            && r.run(r.prompt(plan.tokens), WRITE, warm, nullptr)) {
            say("  " + speeds(warm));
        }
        log();
    }

    const bool agrees = same.same * 10 >= same.places * 9;
    say("RESULT");
    say(text("  Reading, tokens a second: processor %.0f (warm %.0f), AI chip %.0f", cold.read(), warm.read(), best.read())
        + text(" (after minutes without a break %.0f).", sustained));
    say(text("  Writing, tokens a second: processor %.1f, AI chip %.1f.", cold.write(), best.write()));
    say(agrees ? "  The AI chip gives the same answers as the processor."
               : "  The AI chip's answers differ from the processor's, so its speed does not count yet.");
    say(!agrees            ? "  Verdict: NOT USABLE YET."
        : sustained >= 100 ? "  Verdict: PASS. Worth building into the app."
        : sustained >= 60  ? "  Verdict: IN BETWEEN. Faster, but below the goal of 100."
                           : "  Verdict: TOO SLOW. Not worth building in.");
}

}  // namespace npu
