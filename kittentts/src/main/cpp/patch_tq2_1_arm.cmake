# FetchContent PATCH_COMMAND for kitten-tts-2-cpp: adds an ARM NEON kernel for TQ2_1.
#
# Upstream only has an x86 SIMD kernel for its TQ2_1 ternary format; on ARM it falls back
# to the scalar reference loop (ggml_vec_dot_tq2_1_q8_K_generic), which made the language
# model ~10x slower than real time on a 2025 flagship. TQ2_1 is TQ2_0's exact bit layout
# with one fp16 scale per 128 weights instead of one per 256, so the kernel below is stock
# llama.cpp's NEON TQ2_0 kernel with per-half accumulation.
#
# Run with: cmake -DSRC=<kitten-tts-2-cpp source dir> -P patch_tq2_1_arm.cmake  (idempotent)

set(fallback "${SRC}/ggml/src/ggml-cpu/arch-fallback.h")
set(armq "${SRC}/ggml/src/ggml-cpu/arch/arm/quants.c")
set(marker "kittentts: NEON TQ2_1")

file(READ "${armq}" arm_src)
string(FIND "${arm_src}" "${marker}" found)
if (NOT found EQUAL -1)
    message(STATUS "TQ2_1 ARM kernel already patched in")
    return()
endif ()

# 1) Stop aliasing the generic loop as THE kernel on ARM NEON builds.
file(READ "${fallback}" fb_src)
set(old_cond "#if defined(GGML_CPU_GENERIC) || !(defined(__x86_64__) || defined(__i386__) || defined(_M_IX86) || defined(_M_X64))")
set(new_cond "#if defined(GGML_CPU_GENERIC) || !(defined(__x86_64__) || defined(__i386__) || defined(_M_IX86) || defined(_M_X64) || (defined(__aarch64__) && defined(__ARM_NEON))) /* ${marker} */")
string(FIND "${fb_src}" "${old_cond}" cond_at)
if (cond_at EQUAL -1)
    message(FATAL_ERROR "patch_tq2_1_arm: TQ2_1 fallback condition not found in ${fallback} - upstream changed, update the patch")
endif ()
string(REPLACE "${old_cond}" "${new_cond}" fb_src "${fb_src}")
file(WRITE "${fallback}" "${fb_src}")

# 2) The NEON kernel itself.
file(APPEND "${armq}" "
// ${marker} kernel (patched in by AudiobookCanvas :kittentts; see patch_tq2_1_arm.cmake).
// Weights are stored as q+1 in 2 bits (0..2); subtracting each half's activation sum
// (bsums) restores the -1 offset, exactly like the TQ2_0 kernel above.
void ggml_vec_dot_tq2_1_q8_K(int n, float * GGML_RESTRICT s, size_t bs, const void * GGML_RESTRICT vx, size_t bx, const void * GGML_RESTRICT vy, size_t by, int nrc) {
    assert(nrc == 1);
    assert(n % QK_K == 0);
    UNUSED(nrc);
    UNUSED(bx);
    UNUSED(by);
    UNUSED(bs);

    const block_tq2_1 * GGML_RESTRICT x = vx;
    const block_q8_K  * GGML_RESTRICT y = vy;
    const int nb = n / QK_K;

#if defined(__aarch64__) && defined(__ARM_NEON) && defined(__ARM_FEATURE_DOTPROD)
    float sumf = 0.0f;
    const uint8x16_t m3 = vdupq_n_u8(3);

    for (int i = 0; i < nb; ++i) {
        for (int g = 0; g < 2; ++g) {
            const uint8_t * GGML_RESTRICT qs = x[i].qs + g*32;
            const int8_t  * GGML_RESTRICT qy = y[i].qs + g*128;
            const uint8x16_t qx0 = vld1q_u8(qs);
            const uint8x16_t qx1 = vld1q_u8(qs + 16);

            int32x4_t acc0 = vdupq_n_s32(0);
            int32x4_t acc1 = vdupq_n_s32(0);
            acc0 = vdotq_s32(acc0, vreinterpretq_s8_u8(vandq_u8(qx0, m3)),                vld1q_s8(qy +   0));
            acc1 = vdotq_s32(acc1, vreinterpretq_s8_u8(vandq_u8(qx1, m3)),                vld1q_s8(qy +  16));
            acc0 = vdotq_s32(acc0, vreinterpretq_s8_u8(vandq_u8(vshrq_n_u8(qx0, 2), m3)), vld1q_s8(qy +  32));
            acc1 = vdotq_s32(acc1, vreinterpretq_s8_u8(vandq_u8(vshrq_n_u8(qx1, 2), m3)), vld1q_s8(qy +  48));
            acc0 = vdotq_s32(acc0, vreinterpretq_s8_u8(vandq_u8(vshrq_n_u8(qx0, 4), m3)), vld1q_s8(qy +  64));
            acc1 = vdotq_s32(acc1, vreinterpretq_s8_u8(vandq_u8(vshrq_n_u8(qx1, 4), m3)), vld1q_s8(qy +  80));
            acc0 = vdotq_s32(acc0, vreinterpretq_s8_u8(vshrq_n_u8(qx0, 6)),               vld1q_s8(qy +  96));
            acc1 = vdotq_s32(acc1, vreinterpretq_s8_u8(vshrq_n_u8(qx1, 6)),               vld1q_s8(qy + 112));

            const int32_t ysum = vaddlvq_s16(vld1q_s16(y[i].bsums + g*8));
            const int32_t dot  = vaddvq_s32(vaddq_s32(acc0, acc1)) - ysum;
            sumf += (float) dot * (GGML_CPU_FP16_TO_FP32(x[i].d[g]) * y[i].d);
        }
    }
    *s = sumf;
#else
    UNUSED(x);
    UNUSED(y);
    UNUSED(nb);
    ggml_vec_dot_tq2_1_q8_K_generic(n, s, bs, vx, bx, vy, by, nrc);
#endif
}
")
message(STATUS "Patched in the NEON TQ2_1 kernel")
