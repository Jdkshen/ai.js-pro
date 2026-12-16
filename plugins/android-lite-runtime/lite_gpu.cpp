// SPDX-License-Identifier: GPL-3.0-only
// Android Lite: interrogate the host driver; read the guest's actual gfxstream ColorBuffer.
#include <android/hardware_buffer.h>
#include <android/hardware_buffer_jni.h>
#include <jni.h>
#include <vulkan/vulkan.h>
#include <cerrno>
#include <cstddef>
#include <cstdio>
#include <cstring>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/un.h>
#include <unistd.h>
#include <vector>

namespace {
void error(JNIEnv* env, const char* why) {
    if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass("java/io/IOException"), why);
}

struct VulkanInstance {
    VkInstance instance = VK_NULL_HANDLE;
    ~VulkanInstance() { if (instance) vkDestroyInstance(instance, nullptr); }
};

bool canImportBuffer(VkPhysicalDevice gpu) {
    uint32_t count = 0;
    if (vkEnumerateDeviceExtensionProperties(gpu, nullptr, &count, nullptr) || count > 8192) return false;
    std::vector<VkExtensionProperties> props(count);
    if (vkEnumerateDeviceExtensionProperties(gpu, nullptr, &count, props.data())) return false;
    for (const auto& ext : props)
        if (!strcmp(ext.extensionName, "VK_ANDROID_external_memory_android_hardware_buffer")) return true;
    return false;
}

bool canCreateDevice(VkPhysicalDevice gpu) {
    uint32_t count = 0;
    vkGetPhysicalDeviceQueueFamilyProperties(gpu, &count, nullptr);
    if (!count || count > 1024) return false;
    std::vector<VkQueueFamilyProperties> queues(count);
    vkGetPhysicalDeviceQueueFamilyProperties(gpu, &count, queues.data());
    for (uint32_t i = 0; i < count; ++i) {
        if (!queues[i].queueCount || !(queues[i].queueFlags & VK_QUEUE_GRAPHICS_BIT)) continue;
        float priority = 1.f;
        VkDeviceQueueCreateInfo q{};
        q.sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO;
        q.queueFamilyIndex = i;
        q.queueCount = 1;
        q.pQueuePriorities = &priority;
        VkDeviceCreateInfo info{};
        info.sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO;
        info.queueCreateInfoCount = 1;
        info.pQueueCreateInfos = &q;
        VkDevice device = VK_NULL_HANDLE;
        if (vkCreateDevice(gpu, &info, nullptr, &device) != VK_SUCCESS) return false;
        vkDestroyDevice(device, nullptr);
        return true;
    }
    return false;
}

struct Socket {
    int fd = socket(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC, 0);
    ~Socket() { if (fd >= 0) close(fd); }
};

// Same abstract socket naming and wire format as Wayondroid gpu/kumquat and display/vinefb.h.
bool connectBufferServer(int fd, const char* directory) {
    struct stat st{};
    if (fd < 0 || stat(directory, &st) || !S_ISDIR(st.st_mode) || st.st_uid != getuid()) return false;
    sockaddr_un addr{};
    addr.sun_family = AF_UNIX;
    const int n = snprintf(addr.sun_path + 1, sizeof(addr.sun_path) - 1, "vine-ahb-%llx-%llx",
                           (unsigned long long)st.st_dev, (unsigned long long)st.st_ino);
    if (n <= 0 || n >= int(sizeof(addr.sun_path) - 1)) return false;
    const timeval timeout{0, 500000};
    if (setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &timeout, sizeof(timeout)) ||
        setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &timeout, sizeof(timeout))) return false;
    if (connect(fd, reinterpret_cast<sockaddr*>(&addr), offsetof(sockaddr_un, sun_path) + 1 + n)) return false;
    ucred peer{};
    socklen_t size = sizeof(peer);
    return !getsockopt(fd, SOL_SOCKET, SO_PEERCRED, &peer, &size) && size == sizeof(peer) && peer.uid == getuid();
}
} // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_com_jdkshen_aijspro_lite_LiteGpu_driver(JNIEnv* env, jclass) {
    VkApplicationInfo app{};
    app.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO;
    app.pApplicationName = "AndroidLite";
    app.apiVersion = VK_API_VERSION_1_1;
    VkInstanceCreateInfo ci{};
    ci.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
    ci.pApplicationInfo = &app;
    VulkanInstance vk;
    if (vkCreateInstance(&ci, nullptr, &vk.instance) != VK_SUCCESS) {
        error(env, "VULKAN_INSTANCE_UNAVAILABLE");
        return nullptr;
    }
    uint32_t count = 0;
    if (vkEnumeratePhysicalDevices(vk.instance, &count, nullptr) || !count || count > 128) {
        error(env, "VULKAN_NO_DEVICE");
        return nullptr;
    }
    std::vector<VkPhysicalDevice> devices(count);
    if (vkEnumeratePhysicalDevices(vk.instance, &count, devices.data()) != VK_SUCCESS) {
        error(env, "VULKAN_ENUMERATION_FAILED");
        return nullptr;
    }
    const char* reason = "VULKAN_NO_HARDWARE_GPU";
    for (VkPhysicalDevice gpu : devices) {
        VkPhysicalDeviceProperties p{};
        vkGetPhysicalDeviceProperties(gpu, &p);
        if (p.deviceType != VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU &&
            p.deviceType != VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU) continue;
        reason = "VULKAN_1_1_REQUIRED";
        if (p.apiVersion < VK_API_VERSION_1_1) continue;
        reason = "VULKAN_AHB_UNSUPPORTED";
        if (!canImportBuffer(gpu)) continue;
        AHardwareBuffer_Desc ahb{};
        ahb.width = ahb.height = 32;
        ahb.layers = 1;
        ahb.format = AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM;
        ahb.usage = AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE | AHARDWAREBUFFER_USAGE_GPU_COLOR_OUTPUT;
        if (!AHardwareBuffer_isSupported(&ahb)) continue;
        reason = "VULKAN_DEVICE_CREATION_FAILED";
        if (!canCreateDevice(gpu)) continue;
        char name[VK_MAX_PHYSICAL_DEVICE_NAME_SIZE + 80];
        snprintf(name, sizeof name, "%s (Vulkan %u.%u.%u)", p.deviceName,
                 VK_API_VERSION_MAJOR(p.apiVersion), VK_API_VERSION_MINOR(p.apiVersion), VK_API_VERSION_PATCH(p.apiVersion));
        return env->NewStringUTF(name);
    }
    error(env, reason);
    return nullptr;
}

extern "C" JNIEXPORT jobject JNICALL
Java_com_jdkshen_aijspro_lite_LiteGpu_colorBuffer(JNIEnv* env, jclass, jstring directory, jint id,
                                                 jint width, jint height) {
    Socket s;
    const char* dir = env->GetStringUTFChars(directory, nullptr);
    if (!dir) return nullptr;
    bool connected = connectBufferServer(s.fd, dir);
    env->ReleaseStringUTFChars(directory, dir);
    if (!connected) {
        error(env, "GPU_SERVER_UNAVAILABLE");
        return nullptr;
    }
    uint32_t status = 1;
    if (send(s.fd, &id, sizeof(id), MSG_NOSIGNAL) != sizeof(id) ||
        recv(s.fd, &status, sizeof(status), MSG_TRUNC) != sizeof(status) || status) {
        error(env, "GPU_RESOURCE_UNAVAILABLE");
        return nullptr;
    }
    AHardwareBuffer* ahb = nullptr;
    if (AHardwareBuffer_recvHandleFromUnixSocket(s.fd, &ahb) || !ahb) {
        error(env, "GPU_BUFFER_RECEIVE_FAILED");
        return nullptr;
    }
    AHardwareBuffer_Desc desc{};
    AHardwareBuffer_describe(ahb, &desc);
    jobject result = nullptr;
    if (desc.width != uint32_t(width) || desc.height != uint32_t(height) || desc.layers != 1 ||
        (desc.usage & AHARDWAREBUFFER_USAGE_PROTECTED_CONTENT) ||
        !(desc.usage & AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE)) {
        error(env, "GPU_BUFFER_INCOMPATIBLE");
    } else {
        result = AHardwareBuffer_toHardwareBuffer(env, ahb);
    }
    AHardwareBuffer_release(ahb);
    return result;
}

// Android app domains may disallow hard links even for their own files.
// Both paths are single UTF-8 basenames relative to a pinned directory.
extern "C" JNIEXPORT jint JNICALL
Java_com_jdkshen_aijspro_lite_GuestFiles_renameNoReplace(
        JNIEnv* env, jclass, jint dir, jbyteArray source, jbyteArray destination) {
    auto leaf = [env](jbyteArray bytes, char* name) {
        if (!bytes) return false;
        const auto n = env->GetArrayLength(bytes);
        if (n < 1 || n > 255) return false;
        env->GetByteArrayRegion(bytes, 0, n, reinterpret_cast<jbyte*>(name));
        if (env->ExceptionCheck()) return false;
        name[n] = 0;
        return !memchr(name, 0, n) && !strchr(name, '/') && strcmp(name, ".") && strcmp(name, "..");
    };
    char from[256], to[256];
    if (dir < 0 || !leaf(source, from) || !leaf(destination, to) ||
        strncmp(from, ".aijs-", 6) != 0 || to[0] == '.') return EINVAL;
    constexpr unsigned noReplace = 1;  // Linux RENAME_NOREPLACE
    return syscall(__NR_renameat2, dir, from, dir, to, noReplace) == 0 ? 0 : errno;
}
