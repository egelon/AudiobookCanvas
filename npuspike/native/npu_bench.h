// The measuring code of :npuspike (see ../README.md). Plain C++ over llama.cpp's public interface, so the
// same file runs on a PC (pc_main.cpp) and in the app (npu_jni.cpp).
#pragma once

#include <functional>
#include <string>
#include <vector>

struct llama_context;
struct llama_model;

namespace npu {

// One line of the report, as soon as it is known. The app writes it to disk at once: if the chip's driver
// takes the process down, everything measured so far is still there.
using Say = std::function<void(const std::string &)>;
// Asked between two batches; true = stop.
using Stop = std::function<bool()>;

enum class Where { PROCESSOR, CHIP };

struct Speed {
    int    read_tokens  = 0;
    double read_s       = 0;
    int    write_tokens = 0;
    double write_s      = 0;
    double read() const { return read_s > 0 ? read_tokens / read_s : 0; }
    double write() const { return write_s > 0 ? write_tokens / write_s : 0; }
};

// How close two runs of the same passage are: at the last `places` positions, how often both prefer the same
// next token, and the mean divergence (0 = the same).
struct Agreement {
    int    places = 0;
    int    same   = 0;
    double divergence = 0;
};

// True when the chip answers. `why` says what is wrong otherwise.
bool chip_ready(std::string & why);

// The made-up passage all runs read: always the same text, no book in it. At least `tokens` tokens long.
std::string passage(int tokens);

class Runner {
public:
    Runner(Say say, Stop stop) : say_(std::move(say)), stop_(std::move(stop)) {}
    ~Runner() { close(); }
    Runner(const Runner &) = delete;
    Runner & operator=(const Runner &) = delete;

    // Loads the model for one place. `fd` is an open file (the app's) or -1 to use `path`.
    bool open(Where where, const char * path, int fd, int threads);
    // A context with this batch width; replaces the one before.
    bool context(int batch_width);
    void close();

    // The passage cut to exactly `tokens` tokens, in the model's chat form.
    std::vector<int> prompt(int tokens) const;
    // Reads the prompt from an empty context, then writes `write` tokens (greedy). `answer` may be null.
    bool run(const std::vector<int> & prompt, int write, Speed & out, std::string * answer);
    // The preferences at the last `places` positions, as log-probabilities.
    bool preferences(const std::vector<int> & prompt, int places, std::vector<float> & out);
    int vocabulary() const;

private:
    Say             say_;
    Stop            stop_;
    llama_model *   model_   = nullptr;
    llama_context * ctx_     = nullptr;
    int             threads_ = 4;
    int             width_   = 512;
};

Agreement compare(const std::vector<float> & a, const std::vector<float> & b, int vocabulary);

struct Plan {
    const char * path    = nullptr;
    int          fd      = -1;
    int          threads = 4;
    int          tokens  = 3000;   // one reading; the app's own prompts are 3,000 to 5,000 tokens
    int          seconds = 300;    // the chip without a break
    bool         pretend = false;  // on a PC: the processor plays the chip, to test this code
};

// The whole test, about 9 minutes on a phone. `health` gives battery and heat in words.
void full_test(const Plan & plan, const Say & say, const Stop & stop, const std::function<std::string()> & health);

// What the engine and the chip's driver said, for the technical part of the report.
std::vector<std::string> take_log();

}  // namespace npu
