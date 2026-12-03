#include <jni.h>
#include <sys/auxv.h>
#include <asm/hwcap.h>
#include <cstdlib>

extern "C" JNIEXPORT jboolean JNICALL
Java_com_jdkshen_xiangqi_plugin_NativeEngine_nativeSupportsDotprod(JNIEnv*, jclass) {
    // The kernel HWCAP is safe for the process across all cores.
    return (getauxval(AT_HWCAP) & HWCAP_ASIMDDP) != 0 ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_jdkshen_xiangqi_plugin_NativeEngine_nativeThermalRevision(JNIEnv*, jclass) {
    return 4;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_jdkshen_xiangqi_plugin_NativeEngine_nativeCompiledVariant(JNIEnv* env, jclass) {
#ifdef USE_NEON_DOTPROD
    return env->NewStringUTF("armv8-dotprod");
#else
    return env->NewStringUTF("armv8-neon");
#endif
}

extern "C" JNIEXPORT void JNICALL
Java_com_jdkshen_xiangqi_plugin_NativeEngine_nativeSetThermalSource(JNIEnv* env, jclass, jstring path) {
    if (!path) return;
    const char* value = env->GetStringUTFChars(path, nullptr);
    if (!value) return;
    setenv("XIANGQI_THERMAL_SOURCE", value, 1);
    env->ReleaseStringUTFChars(path, value);
}
