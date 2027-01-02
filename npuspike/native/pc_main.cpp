// npu_bench_pc <model.gguf> [tokens] [seconds] [threads] : the whole test on a PC. The processor plays the chip, so this
// checks the measuring code (the two sides must agree exactly), not a speed.
#include <cstdio>
#include <cstdlib>

#include "npu_bench.h"

int main(int argc, char ** argv) {
    if (argc < 2) {
        fprintf(stderr, "usage: npu_bench_pc <model.gguf> [tokens] [seconds] [threads]\n");
        return 2;
    }
    npu::Plan plan;
    plan.path    = argv[1];
    plan.tokens  = argc > 2 ? atoi(argv[2]) : 1500;
    plan.seconds = argc > 3 ? atoi(argv[3]) : 20;
    plan.threads = argc > 4 ? atoi(argv[4]) : 4;
    plan.pretend = true;
    npu::full_test(plan, [](const std::string & s) { puts(s.c_str()); fflush(stdout); }, [] { return false; },
                   [] { return std::string("on a PC"); });
    return 0;
}
