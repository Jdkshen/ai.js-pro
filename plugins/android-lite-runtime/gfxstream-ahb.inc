// SPDX-License-Identifier: Apache-2.0
// AI.js Pro, 2026-12-15. Inside createVkColorBufferLocked, after vkCreateImage.
// Android AHB images must be bound before querying their image memory requirements.
// Allocate with Android's allocator, then import with the driver's actual size and type.
if (getExternalMemoryMode() == ExternalMemory::Mode::AndroidAHB) {
    auto releaseUnbound = [&]() {
        vk->vkDestroyImage(mDevice, infoPtr->image, nullptr);
        mColorBuffers.erase(colorBufferHandle);
        return false;
    };
    AHardwareBuffer_Desc desc{};
    switch (imageCi->format) {
        case VK_FORMAT_R8G8B8A8_UNORM: desc.format = AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM; break;
        case VK_FORMAT_B8G8R8A8_UNORM: desc.format = 5; break; // HAL_PIXEL_FORMAT_BGRA_8888
        case VK_FORMAT_R5G6B5_UNORM_PACK16: desc.format = AHARDWAREBUFFER_FORMAT_R5G6B5_UNORM; break;
        case VK_FORMAT_A2B10G10R10_UNORM_PACK32: desc.format = AHARDWAREBUFFER_FORMAT_R10G10B10A2_UNORM; break;
        case VK_FORMAT_R16G16B16A16_SFLOAT: desc.format = AHARDWAREBUFFER_FORMAT_R16G16B16A16_FLOAT; break;
        case VK_FORMAT_R8_UNORM: desc.format = 0x38; break; // HAL_PIXEL_FORMAT_R_8
        default:
            GFXSTREAM_ERROR("Lite AHB unsupported VkFormat %d", imageCi->format);
            return releaseUnbound();
    }
    desc.width = width;
    desc.height = height;
    desc.layers = 1;
    desc.usage = AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE;
    if (imageCi->usage & VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT)
        desc.usage |= AHARDWAREBUFFER_USAGE_GPU_COLOR_OUTPUT;
    if (mipLevels != 1 || !vk->vkGetAndroidHardwareBufferPropertiesANDROID) {
        GFXSTREAM_ERROR("Lite AHB import unavailable, levels=%u", mipLevels);
        return releaseUnbound();
    }
    AHardwareBuffer* buffer = nullptr;
    if (AHardwareBuffer_allocate(&desc, &buffer) || !buffer) {
        GFXSTREAM_ERROR("Lite AHB allocation failed for %ux%u format %u", width, height, desc.format);
        return releaseUnbound();
    }
    VkAndroidHardwareBufferFormatPropertiesANDROID fmt{
        VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_FORMAT_PROPERTIES_ANDROID};
    VkAndroidHardwareBufferPropertiesANDROID props{
        VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_PROPERTIES_ANDROID, &fmt};
    VkResult result = vk->vkGetAndroidHardwareBufferPropertiesANDROID(mDevice, buffer, &props);
    if (result != VK_SUCCESS || !props.allocationSize || !props.memoryTypeBits ||
            fmt.format != imageCi->format) {
        GFXSTREAM_ERROR("Lite AHB property mismatch: status %d, expected %d, received %d",
                        result, imageCi->format, fmt.format);
        AHardwareBuffer_release(buffer);
        return releaseUnbound();
    }
    auto& memory = infoPtr->memory;
    memory.size = props.allocationSize;
    memory.typeIndex = getValidMemoryTypeIndex(props.memoryTypeBits, 0);
    if (memory.typeIndex >= mDeviceInfo.memProps.memoryTypeCount ||
            !(props.memoryTypeBits & (1u << memory.typeIndex))) {
        AHardwareBuffer_release(buffer);
        return releaseUnbound();
    }
    memory.handleInfo = ExternalHandleInfo{
        .handle = reinterpret_cast<ExternalHandleType>(buffer),
        .streamHandleType = STREAM_HANDLE_TYPE_PLATFORM_AHB,
    };
    VkMemoryDedicatedAllocateInfo dedicated{
        VK_STRUCTURE_TYPE_MEMORY_DEDICATED_ALLOCATE_INFO, nullptr, infoPtr->image, VK_NULL_HANDLE};
    if (!importExternalMemory(vk, mDevice, &memory, &dedicated, &memory.memory)) {
        AHardwareBuffer_release(buffer);
        return releaseUnbound();
    }
    memory.dedicatedAllocation = true;
    memory.pageOffset = memory.bindOffset = 0;
    infoPtr->externalMemoryCompatible = true;
} else
