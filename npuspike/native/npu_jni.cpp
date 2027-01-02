// JNI of :npuspike: one call runs the whole test and reports line by line.
#include <jni.h>
#include <sched.h>

#include <exception>
#include <string>

#include "npu_bench.h"

namespace {

// Text crosses as UTF-8 bytes: NewStringUTF wants modified UTF-8 and aborts on a character cut in half.
jbyteArray to_bytes(JNIEnv * env, const std::string & s) {
    jbyteArray out = env->NewByteArray((jsize) s.size());
    env->SetByteArrayRegion(out, 0, (jsize) s.size(), reinterpret_cast<const jbyte *>(s.data()));
    return out;
}

std::string to_string(JNIEnv * env, jbyteArray bytes) {
    std::string out((size_t) env->GetArrayLength(bytes), '\0');
    env->GetByteArrayRegion(bytes, 0, (jsize) out.size(), reinterpret_cast<jbyte *>(&out[0]));
    return out;
}

}  // namespace

extern "C" JNIEXPORT void JNICALL
Java_com_nimbusbg_npuspike_NpuBench_nativeRun(JNIEnv * env, jclass, jint fd, jint threads, jlong cpus, jobject listener) {
    // The engine's worker threads are started from this one and stay on its cores, as in the app.
    cpu_set_t set;
    CPU_ZERO(&set);
    for (int i = 0; i < 64; i++) {
        if (cpus & (1LL << i)) { CPU_SET(i, &set); }
    }
    if (cpus != 0) { sched_setaffinity(0, sizeof set, &set); }

    const jclass    type   = env->GetObjectClass(listener);
    const jmethodID say    = env->GetMethodID(type, "say", "([B)V");
    const jmethodID stop   = env->GetMethodID(type, "stop", "()Z");
    const jmethodID health = env->GetMethodID(type, "health", "()[B");
    auto tell = [&](const std::string & s) {
        jbyteArray b = to_bytes(env, s);
        env->CallVoidMethod(listener, say, b);
        env->DeleteLocalRef(b);
    };
    npu::Plan plan;
    plan.fd      = fd;
    plan.threads = threads;
    try {
        npu::full_test(plan, tell, [&] { return env->CallBooleanMethod(listener, stop) == JNI_TRUE; }, [&] {
            auto        b = static_cast<jbyteArray>(env->CallObjectMethod(listener, health));
            std::string s = to_string(env, b);
            env->DeleteLocalRef(b);
            return s;
        });
    } catch (const std::exception & e) {
        for (const std::string & l : npu::take_log()) { tell("    | " + l); }
        tell(std::string("RESULT: the test stopped with an error: ") + e.what());
    }
}
