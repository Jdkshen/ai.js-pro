// This translation unit links ONLY to the host OpenCV 5 shared library.
#include <opencv2/core.hpp>
#include <jni.h>
#include <cstdint>
#include <map>
#include <mutex>

namespace {
struct Block {
    size_t bytes;
    bool seen;
};

// Mat instances may outlive an engine, a toggle or a GC cycle. The delegate
// stays valid for the lifetime of the process even after the last owner exits.
struct CountingAllocator final : cv::MatAllocator {
    cv::MatAllocator* const standard = cv::Mat::getStdAllocator();
    mutable std::mutex guard;
    mutable std::map<uintptr_t,Block> live;
    mutable jlong total=0,known=0,allocated=0,freed=0;
    int owners=0;

    cv::UMatData* allocate(int dims,const int* sizes,int type,void* data,size_t* step,
                            cv::AccessFlag flags,cv::UMatUsageFlags usage) const override {
        auto* u=standard->allocate(dims,sizes,type,data,step,flags,usage);
        if (data || !u || !u->origdata) return u;
        try {
            std::lock_guard<std::mutex> lock(guard);
            if (owners && live.emplace(reinterpret_cast<uintptr_t>(u->origdata),Block{u->size,false}).second) {
                u->currAllocator=this;
                total+=u->size;
                ++allocated;
            }
        } catch (...) {
            standard->deallocate(u);
            throw;
        }
        return u;
    }

    bool allocate(cv::UMatData* u,cv::AccessFlag flags,cv::UMatUsageFlags usage) const override {
        return standard->allocate(u,flags,usage);
    }

    void deallocate(cv::UMatData* u) const override {
        if (!u) return;
        {
            std::lock_guard<std::mutex> lock(guard);
            auto it=live.find(reinterpret_cast<uintptr_t>(u->origdata));
            if (it!=live.end()) {
                total-=it->second.bytes;
                if (it->second.seen) known-=it->second.bytes;
                live.erase(it);
                ++freed;
            }
            u->currAllocator=standard;
        }
        standard->deallocate(u);
    }

    void mark(uintptr_t address) {
        std::lock_guard<std::mutex> lock(guard);
        auto it=live.upper_bound(address);
        if (it==live.begin()) return;
        --it;
        if (!it->second.seen && address-it->first < it->second.bytes) {
            known+=it->second.bytes;
            it->second.seen=true;
        }
    }
};

CountingAllocator& allocator() {
    static auto* instance=new CountingAllocator();
    return *instance;
}
}

#define METRIC(f) Java_com_stardust_autojs_runtime_api_OpenCvMatMetricsJs_##f
extern "C" JNIEXPORT jboolean JNICALL METRIC(nativeChange)(JNIEnv* env,jclass,jboolean enable) {
    auto& a=allocator();
    std::lock_guard<std::mutex> lock(a.guard);
    auto* current=cv::Mat::getDefaultAllocator();
    if (enable) {
        if (current!=(a.owners ? &a : a.standard)) {
            env->ThrowNew(env->FindClass("java/lang/IllegalStateException"),"Another Mat allocator is installed");
            return JNI_FALSE;
        }
        if (++a.owners==1) cv::Mat::setDefaultAllocator(&a);
    } else if (a.owners>0 && --a.owners==0 && current==&a) {
        cv::Mat::setDefaultAllocator(a.standard);
    }
    return cv::Mat::getDefaultAllocator()==&a;
}
extern "C" JNIEXPORT jboolean JNICALL METRIC(nativeActive)(JNIEnv*,jclass) {
    auto& a=allocator();
    std::lock_guard<std::mutex> lock(a.guard);
    return cv::Mat::getDefaultAllocator()==&a;
}
extern "C" JNIEXPORT void JNICALL METRIC(nativeKnown)(JNIEnv*,jclass,jlong address) {
    allocator().mark(static_cast<uintptr_t>(address));
}
extern "C" JNIEXPORT void JNICALL METRIC(nativeRead)(JNIEnv* env,jclass,jlongArray result) {
    if (!result || env->GetArrayLength(result)!=4) return;
    auto& a=allocator();
    std::lock_guard<std::mutex> lock(a.guard);
    jlong values[]={a.total,a.known,a.allocated,a.freed};
    env->SetLongArrayRegion(result,0,4,values);
}
