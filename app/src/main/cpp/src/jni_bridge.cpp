#include <jni.h>
#include <string>

#include "native_engine.h"

#if defined(__ANDROID__)
#include <android/log.h>
#define LOG_TAG "MasterSandboxJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#else
#define LOGI(...) ((void)0)
#endif

namespace {

std::string jstringToStdString(JNIEnv* env, jstring input) {
    if (input == nullptr) {
        return {};
    }
    const char* chars = env->GetStringUTFChars(input, nullptr);
    if (chars == nullptr) {
        return {};
    }
    std::string result(chars);
    env->ReleaseStringUTFChars(input, chars);
    return result;
}

jstring stdStringToJstring(JNIEnv* env, const std::string& value) {
    return env->NewStringUTF(value.c_str());
}

} // namespace

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* /*vm*/, void* /*reserved*/) {
    LOGI("libmaster_sandbox_native.so loaded (C++20 / ARM64 JNI bridge active)");
    return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_master_sandbox_core_jni_NativeSandboxBridge_nativeGetRuntimeInfoJson(
    JNIEnv* env,
    jobject /*thiz*/
) {
    const auto info = master::sandbox::NativeEngine::collectRuntimeInfo();
    return stdStringToJstring(env, master::sandbox::NativeEngine::serializeRuntimeInfo(info));
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_master_sandbox_core_jni_NativeSandboxBridge_nativeComputeDigestJson(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring payload
) {
    const std::string text = jstringToStdString(env, payload);
    const auto out = master::sandbox::NativeEngine::computeFnv1a64(text);
    return stdStringToJstring(env, master::sandbox::NativeEngine::serializeDigest(out));
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_master_sandbox_core_jni_NativeSandboxBridge_nativeRunBenchmarkJson(
    JNIEnv* env,
    jobject /*thiz*/,
    jint iterations
) {
    const auto out = master::sandbox::NativeEngine::runIntegerMixBenchmark(static_cast<int>(iterations));
    return stdStringToJstring(env, master::sandbox::NativeEngine::serializeBenchmark(out));
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_master_sandbox_core_jni_NativeSandboxBridge_nativeRunSelfChecksJson(
    JNIEnv* env,
    jobject /*thiz*/
) {
    const auto checks = master::sandbox::NativeEngine::runSelfChecks();
    return stdStringToJstring(env, master::sandbox::NativeEngine::serializeSelfChecks(checks));
}
