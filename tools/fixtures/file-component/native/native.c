/* task-148 PoC: 最小 JNI 库（一个符号 + JNI_OnLoad）。
 *
 * 符号名必须与 com.aijspro.poc.ComponentEntry#nativePingImpl 的 mangled 名逐字一致 ——
 * .so 与 dex 是两个独立文件，唯一把它们绑在一起的名字就是它（宿主与组件之间没有编译期依赖）。
 *
 * -DPOC_LIB_VERSION=1  => 返回 "native-ok|v=1"（v1 组件包用）
 * -DPOC_LIB_VERSION=2  => 返回 "native-ok|v=2"（v2 组件包用；用来验「新旧版本同名库谁生效」）
 */
#include <jni.h>

#ifndef POC_LIB_VERSION
#define POC_LIB_VERSION 1
#endif

JNIEXPORT jstring JNICALL
Java_com_aijspro_poc_ComponentEntry_nativePingImpl(JNIEnv *env, jclass clazz) {
    (void) clazz;
    return (*env)->NewStringUTF(env, POC_LIB_VERSION == 2 ? "native-ok|v=2" : "native-ok|v=1");
}

/* 显式声明 JNI 版本：证明 .so 真的被 ART 加载/初始化过（版本不认识会在 load 时就失败）。 */
JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void) vm;
    (void) reserved;
    return JNI_VERSION_1_6;
}
