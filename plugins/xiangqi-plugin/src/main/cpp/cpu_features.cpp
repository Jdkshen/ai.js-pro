#include <jni.h>
#include <sys/auxv.h>
#include <asm/hwcap.h>

// This entire library is compiled for baseline ARMv8, with no dotprod code.
extern "C" JNIEXPORT jboolean JNICALL
Java_com_jdkshen_xiangqi_plugin_NativeCpuFeatures_supportsDotprod(JNIEnv*, jclass) {
    return (getauxval(AT_HWCAP) & HWCAP_ASIMDDP) != 0 ? JNI_TRUE : JNI_FALSE;
}
