#include "compat.hpp"
#include <jni.h>
#include <opencv2/core/version.hpp>
#include <utility>

static_assert(CV_VERSION_MAJOR == 5 && CV_VERSION_MINOR == 0, "Expected the host OpenCV 5.0 ABI");
#include <mutex>
#include <unordered_map>

namespace {
struct State {
    std::mutex lock;
    std::any value;
};
std::mutex registry;
std::unordered_map<jlong,std::shared_ptr<State>> handles;
jlong lastId = 0;

std::string text(JNIEnv* env, jstring s) {
    if (!s) throw std::invalid_argument("null string");
    const char* p = env->GetStringUTFChars(s,nullptr);
    if (!p) throw std::bad_alloc();
    try {
        std::string r(p);
        env->ReleaseStringUTFChars(s,p);
        return r;
    } catch (...) {
        env->ReleaseStringUTFChars(s,p);
        throw;
    }
}

void error(JNIEnv* env,const char* s) {
    if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"),s);
}

std::string invoke(aijs::Call& c) {
    if (c.op.rfind("feature.",0)==0) return aijs::features(c);
    if (c.op.rfind("face.",0)==0) return aijs::faces(c);
    if (c.op.rfind("ocr.",0)==0) return aijs::ocr(c);
    if (c.op.rfind("caffe.",0)==0) return aijs::caffe(c);
    if (c.op.rfind("svm.",0)==0) return aijs::svm(c);
    if (c.op.rfind("cascade.",0)==0) return aijs::detect(c);
    if (c.op.rfind("tracker.",0)==0) return aijs::trackers(c);
    if (c.op.rfind("superpixel.",0)==0) return aijs::superpixels(c);
    throw std::invalid_argument("Unknown OpenCV operation");
}
}

#define METHOD(name) Java_com_stardust_autojs_runtime_api_OpenCvLegacyJs_##name
extern "C" JNIEXPORT jlong JNICALL METHOD(nativeOpen)(JNIEnv* env,jclass) {
    try {
        if (cv::getVersionString() != CV_VERSION) throw std::runtime_error("OpenCV runtime mismatch");
        std::lock_guard<std::mutex> lock(registry);
        handles.emplace(++lastId,std::make_shared<State>());
        return lastId;
    } catch (const std::exception& e) {error(env,e.what());return 0;}
      catch (...) {error(env,"Cannot create OpenCV object");return 0;}
}
extern "C" JNIEXPORT void JNICALL METHOD(nativeClose)(JNIEnv*,jclass,jlong id) {
    std::shared_ptr<State> old;
    std::lock_guard<std::mutex> lock(registry);
    auto it=handles.find(id);
    if (it!=handles.end()) {
        old=std::move(it->second);
        handles.erase(it);
    }
}

template<class Run>
static jstring withState(JNIEnv* env, jlong id, jstring operation, jstring args, Run run) {
    try {
        std::shared_ptr<State> state;
        {
            std::lock_guard<std::mutex> lock(registry);
            state=handles.at(id);
        }
        std::lock_guard<std::mutex> lock(state->lock);
        std::string json=text(env,args);
        if (json.empty() || json.front()!='{' || json.size()>(8u<<20))
            throw std::invalid_argument("Invalid OpenCV parameters");
        cv::FileStorage fs(json,cv::FileStorage::READ|cv::FileStorage::MEMORY|cv::FileStorage::FORMAT_JSON);
        if (!fs.isOpened()) throw std::invalid_argument("Invalid OpenCV options");
        aijs::Call c{text(env,operation),fs.root(),state->value,{},{}};
        return run(c);
    } catch (const std::exception& e) {error(env,e.what());}
      catch (...) {error(env,"OpenCV operation failed");}
    return nullptr;
}

// No Java byte[] intermediate. Keep one private native input snapshot for algorithms
// that retain or modify their arguments. Mat::clone also handles strided ROIs.
extern "C" JNIEXPORT jstring JNICALL METHOD(nativeMatCall)(
    JNIEnv* env, jclass, jlong id, jstring operation, jstring args, jobjectArray matrices) {
    return withState(env,id,operation,args,[&](aijs::Call& c) -> jstring {
        if (!matrices || env->GetArrayLength(matrices)!=12)
            throw std::invalid_argument("Invalid OpenCV call arity");
        jclass cls = env->FindClass("org/opencv/core/Mat");
        if (!cls) return nullptr;
        jfieldID addr = env->GetFieldID(cls,"nativeObj","J");
        if (!addr) return nullptr;
        size_t budget = 64u << 20;
        std::array<cv::Mat*,4> output{};
        for (int i=0;i<12;i++) {
            auto ref=env->GetObjectArrayElement(matrices,i);
            if (env->ExceptionCheck()) return nullptr;
            if (!ref) continue;
            if (!env->IsInstanceOf(ref,cls)) throw std::invalid_argument("Expected OpenCV Mat");
            auto* mat=reinterpret_cast<cv::Mat*>(env->GetLongField(ref,addr));
            if (!mat) throw std::invalid_argument("Invalid native Mat");
            if (i>=8) {
                output[i-8]=mat;
                continue;
            }
            if (mat->empty()) continue;
            if (mat->dims!=2 || mat->depth()>CV_64F || mat->channels()>4)
                throw std::invalid_argument("Expected a 2D matrix with 1-4 channels");
            if (mat->total()>budget/mat->elemSize())
                throw std::invalid_argument("Inputs exceed 64 MiB");
            budget-=mat->total()*mat->elemSize();
            c.input[i]=mat->clone();
        }
        auto result=invoke(c);
        for (size_t i=0;i<output.size();i++)
            if (output[i]) *output[i]=std::move(c.output[i]);
        return env->NewStringUTF(result.c_str());
    });
}

// Older slim templates call the original byte-array ABI. Keep it on the same
// OpenCV 5 implementation when packaging such a template with a newer host.
extern "C" JNIEXPORT jstring JNICALL METHOD(nativeCall)(
    JNIEnv* env,jclass,jlong id,jstring operation,jstring args,
    jintArray metadata,jobjectArray inputs,jobjectArray outputs) {
    return withState(env,id,operation,args,[&](aijs::Call& c) -> jstring {
        if (!metadata || !inputs || !outputs || env->GetArrayLength(metadata)!=48 ||
            env->GetArrayLength(inputs)!=8 || env->GetArrayLength(outputs)!=4)
            throw std::invalid_argument("Invalid OpenCV call arity");
        jint dims[48];
        env->GetIntArrayRegion(metadata,0,48,dims);
        if (env->ExceptionCheck()) return nullptr;
        for (int i=0;i<8;i++) {
            auto data=static_cast<jbyteArray>(env->GetObjectArrayElement(inputs,i));
            if (!data) continue;
            auto d=dims+4*i;
            if (d[0]<=0 || d[1]<=0 || d[2]<0 || d[2]>CV_64F || d[3]<1 || d[3]>4)
                throw std::invalid_argument("Invalid input matrix");
            int type=CV_MAKETYPE(d[2],d[3]);
            int size=env->GetArrayLength(data);
            if (size>(64<<20) || size%CV_ELEM_SIZE(type) ||
                int64_t(d[0])*d[1] != size/CV_ELEM_SIZE(type))
                throw std::invalid_argument("Invalid input matrix bytes");
            c.input[i].create(d[0],d[1],type);
            env->GetByteArrayRegion(data,0,size,reinterpret_cast<jbyte*>(c.input[i].data));
            if (env->ExceptionCheck()) return nullptr;
        }
        std::string result=invoke(c);
        for (int i=0;i<4;i++) {
            const auto& m=c.output[i];
            if (m.empty()) continue;
            int pos=32+4*i;
            dims[pos]=m.rows;
            dims[pos+1]=m.cols;
            dims[pos+2]=m.depth();
            dims[pos+3]=m.channels();
            int size=int(m.total()*m.elemSize());
            auto bytes=env->NewByteArray(size);
            if (!bytes) return nullptr;
            env->SetByteArrayRegion(bytes,0,size,reinterpret_cast<const jbyte*>(m.data));
            if (env->ExceptionCheck()) return nullptr;
            env->SetObjectArrayElement(outputs,i,bytes);
            if (env->ExceptionCheck()) return nullptr;
        }
        env->SetIntArrayRegion(metadata,32,16,dims+32);
        if (env->ExceptionCheck()) return nullptr;
        return env->NewStringUTF(result.c_str());
    });
}
