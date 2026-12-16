# SPDX-License-Identifier: GPL-3.0-only
"""Rebuild the Android Lite AHB backend from the pinned upstream sources, without changing them."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parent
REV = "7f77a8faf1d67311deec9d9a1e5301223c06a039"
ARCHIVE = "0ffb0424ca4f6c3f0c6459828a874256b185dbeaa32507d50c8c2047950ced80"
SRC = "host/vulkan/vk_common_operations.cpp"


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def adapt(text):
    old = """AHardwareBuffer* exportHandle =
                static_cast<AHardwareBuffer*>(reinterpret_cast<void*>(info->handleInfo->handle));"""
    if text.count(old) != 1:
        raise ValueError("Unexpected AHB export block")
    text = text.replace(old, "AHardwareBuffer* exportHandle = nullptr;")
    start = text.index("    if (!useDedicated && vk->vkGetImageMemoryRequirements2KHR)")
    bind = text.index("    VkResult bindImageMemoryRes = vk->vkBindImageMemory(", start)
    sampler = text.index("    VkSamplerYcbcrConversionInfo ycbcrInfo = {", bind)
    inc = (ROOT / "gfxstream-ahb.inc").read_text(encoding="utf-8")
    return (text[:start] + "#if defined(__ANDROID__)\n" + inc +
            "\n#endif\n    {\n" + text[start:bind] +
            "    }\n    const VkFormat imageVkFormat = infoPtr->imageCreateInfoShallow.format;\n" +
            text[bind:sampler] +
            """    if (getExternalMemoryMode() == ExternalMemory::Mode::AndroidAHB) {
        vk->vkGetImageMemoryRequirements(mDevice, infoPtr->image, &infoPtr->imageMemReqs);
    }
""" + text[sampler:])


def propagate_format_errors(tree):
    # Gralloc probes optional formats (R8 on Adreno 630). Report a failed allocation back
    # through VirtioGpuFrontend::createResource -> -EINVAL instead of killing all clients.
    def change(file, changes):
        path = tree / "host" / file
        text = path.read_text(encoding="utf-8")
        for before, after in changes:
            if text.count(before) != 1:
                raise ValueError("Unexpected gfxstream API in " + file + ": " + before)
            text = text.replace(before, after)
        path.write_bytes(text.encode("utf-8"))
    # Android's crash reporter must receive synchronous native faults on worker threads.
    # Mask asynchronous requests as upstream does, leaving the system signal handlers intact.
    for unit in ("../common/base/Thread_pthread.cpp", "render_window.cpp"):
        change(unit, [("sigfillset(&set);", """sigfillset(&set);
#if defined(__ANDROID__)
        sigdelset(&set, SIGILL);
        sigdelset(&set, SIGFPE);
        sigdelset(&set, SIGSEGV);
        sigdelset(&set, SIGBUS);
        sigdelset(&set, SIGABRT);
#endif""")])
    declaration = ("void createColorBufferWithResourceHandle(", "bool createColorBufferWithResourceHandle(")
    change("frame_buffer.h", [declaration])
    change("frame_buffer.cpp", [
        declaration,
        ("void FrameBuffer::Impl::createColorBufferWithResourceHandle(",
         "bool FrameBuffer::Impl::createColorBufferWithResourceHandle("),
        ("void FrameBuffer::createColorBufferWithResourceHandle(",
         "bool FrameBuffer::createColorBufferWithResourceHandle("),
        ("    mImpl->createColorBufferWithResourceHandle(width, height, format, handle);",
         "    return mImpl->createColorBufferWithResourceHandle(width, height, format, handle);"),
        ("    return createColorBufferWithResourceHandle(width, height, format, handle);",
         "    createColorBufferWithResourceHandle(width, height, format, handle);"),
        ("        createColorBufferWithResourceHandleLocked(p_width, p_height, format, handle);",
         "        return createColorBufferWithResourceHandleLocked(p_width, p_height, format, handle) != 0;"),
        ('GFXSTREAM_FATAL("Failed to create ColorBuffer:%d format:%d with:%d height:%d",',
         'GFXSTREAM_ERROR("Failed to create ColorBuffer:%d format:%d width:%d height:%d",'),
        ("handle, format, p_width, p_height);\n    }\n\n    assert(m_colorbuffers.count(handle) == 0);",
         "handle, format, p_width, p_height);\n        return 0;\n    }\n\n    assert(m_colorbuffers.count(handle) == 0);")
    ])
    call = "FrameBuffer::getFB()->createColorBufferWithResourceHandle(args->width, args->height, format, args->handle)"
    change("virtio_gpu_resource.cpp", [(call + ";", "if (!" + call + ") return std::nullopt;")])
    # Some guest drivers marshal legacy submits as VkSubmitInfo2 even on a 1.1 device.
    # Use the core or KHR dispatch if available. Otherwise preserve waits, signals and
    # the application fence on a single-device queue using the Vulkan 1.0 submission API.
    queue_helper = r"""
    static VkResult liteQueueSubmit2(VulkanDispatch* vk, VkQueue queue, uint32_t count,
                                     const VkSubmitInfo2* submits, VkFence fence) {
        if (vk->vkQueueSubmit2)
            return vk->vkQueueSubmit2(queue, count, submits, fence);
        if (vk->vkQueueSubmit2KHR)
            return vk->vkQueueSubmit2KHR(queue, count, submits, fence);
        if (!vk->vkQueueSubmit) return VK_ERROR_FEATURE_NOT_PRESENT;
        struct SubmitStorage {
            std::vector<VkCommandBuffer> commands;
            std::vector<VkSemaphore> waits, signals;
            std::vector<VkPipelineStageFlags> stages;
            std::vector<uint64_t> waitValues, signalValues;
            VkTimelineSemaphoreSubmitInfo timeline{VK_STRUCTURE_TYPE_TIMELINE_SEMAPHORE_SUBMIT_INFO};
            VkProtectedSubmitInfo protection{VK_STRUCTURE_TYPE_PROTECTED_SUBMIT_INFO};
        };
        std::vector<SubmitStorage> store(count);
        std::vector<VkSubmitInfo> legacy(count);
        for (uint32_t i = 0; i < count; i++) {
            const auto& src = submits[i];
            auto& dst = legacy[i];
            auto& data = store[i];
            dst.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO;
            dst.pNext = src.pNext;
            if (src.flags & ~VK_SUBMIT_PROTECTED_BIT) return VK_ERROR_FEATURE_NOT_PRESENT;
            if (src.flags & VK_SUBMIT_PROTECTED_BIT) {
                data.protection.pNext = dst.pNext;
                data.protection.protectedSubmit = VK_TRUE;
                dst.pNext = &data.protection;
            }
            for (uint32_t j = 0; j < src.commandBufferInfoCount; ++j) {
                const auto& item = src.pCommandBufferInfos[j];
                if (item.deviceMask > 1 || item.pNext) return VK_ERROR_FEATURE_NOT_PRESENT;
                data.commands.push_back(item.commandBuffer);
            }
            for (uint32_t j = 0; j < src.waitSemaphoreInfoCount; ++j) {
                const auto& item = src.pWaitSemaphoreInfos[j];
                if (item.deviceIndex || item.pNext) return VK_ERROR_FEATURE_NOT_PRESENT;
                data.waits.push_back(item.semaphore);
                data.waitValues.push_back(item.value);
                // Legacy stages cannot express all synchronization2 masks. Widen the wait.
                data.stages.push_back(VK_PIPELINE_STAGE_ALL_COMMANDS_BIT);
            }
            for (uint32_t j = 0; j < src.signalSemaphoreInfoCount; ++j) {
                const auto& item = src.pSignalSemaphoreInfos[j];
                if (item.deviceIndex || item.pNext) return VK_ERROR_FEATURE_NOT_PRESENT;
                data.signals.push_back(item.semaphore);
                data.signalValues.push_back(item.value);
            }
            dst.commandBufferCount = src.commandBufferInfoCount;
            dst.pCommandBuffers = data.commands.data();
            dst.waitSemaphoreCount = src.waitSemaphoreInfoCount;
            dst.pWaitSemaphores = data.waits.data();
            dst.pWaitDstStageMask = data.stages.data();
            dst.signalSemaphoreCount = src.signalSemaphoreInfoCount;
            dst.pSignalSemaphores = data.signals.data();
            if ((dst.waitSemaphoreCount || dst.signalSemaphoreCount) &&
                vk->vkGetSemaphoreCounterValue) {
                data.timeline.pNext = dst.pNext;
                data.timeline.waitSemaphoreValueCount = dst.waitSemaphoreCount;
                data.timeline.pWaitSemaphoreValues = data.waitValues.data();
                data.timeline.signalSemaphoreValueCount = dst.signalSemaphoreCount;
                data.timeline.pSignalSemaphoreValues = data.signalValues.data();
                dst.pNext = &data.timeline;
            }
        }
        return vk->vkQueueSubmit(queue, count, legacy.data(), fence);
    }
"""
    legacy = "    VkResult dispatchVkQueueSubmit(VulkanDispatch* vk, VkQueue unboxed_queue, uint32_t submitCount,\n                                   const VkSubmitInfo* pSubmits, VkFence fence) {"
    change("vulkan/vk_decoder_global_state.cpp", [
        (legacy, queue_helper + legacy),
        ("res = deviceDispatch->vkQueueSubmit2(", "res = liteQueueSubmit2(deviceDispatch, "),
        ("VkResult res = vk->vkQueueSubmit2(unboxed_queue,", "VkResult res = liteQueueSubmit2(vk, unboxed_queue,"),
    ])


def compile_backend(lab, ndk, repo, jobs, download):
    out = lab.resolve() / "gpu-out"
    out.mkdir(parents=True, exist_ok=True)
    archive = out / "gfxstream-source.zip"
    if not archive.is_file():
        if (ROOT / "gfxstream-source.zip").is_file():
            archive = ROOT / "gfxstream-source.zip"
        elif download:
            with TemporaryDirectory(dir=out) as tmp:
                part = Path(tmp) / archive.name
                subprocess.run(["curl", "-fSL", "--proto", "=https", "--proto-redir", "=https",
                                "--max-filesize", "120000000", "--max-time", "300",
                                "-o", part, "https://codeload.github.com/google/gfxstream/zip/" + REV],
                               check=True)
                if sha(part) != ARCHIVE:
                    raise ValueError("gfxstream source archive hash mismatch")
                os.link(part, archive)
    if not archive.is_file() or sha(archive) != ARCHIVE:
        raise ValueError("Missing or modified gfxstream-source.zip. Use --download for a missing archive.")
    patches = sorted((repo / "deps/gfxstream-patches/gfxstream").glob("*.patch"))
    if len(patches) != 3:
        raise ValueError("Need all three pinned Wayondroid gfxstream patches")
    src = out / "native-src" / ("gfxstream-" + REV)
    # Reapply the pinned changes from a clean temporary copy, never to the user's checkout.
    with TemporaryDirectory(dir=out) as tmp:
        with ZipFile(archive) as z:
            z.extractall(tmp)
        tree = Path(tmp) / src.name
        for patch in patches:
            subprocess.run(["git", "-C", tree, "apply", "--ignore-space-change", "--whitespace=nowarn",
                            patch.resolve()], check=True)
        (tree / SRC).write_bytes(adapt((tree / SRC).read_text(encoding="utf-8")).encode("utf-8"))
        propagate_format_errors(tree)
        for f in tree.rglob("*"):
            if f.is_file():
                dest = src / f.relative_to(tree)
                if not dest.is_file() or sha(dest) != sha(f):
                    dest.parent.mkdir(parents=True, exist_ok=True)
                    shutil.copyfile(f, dest)
    shims = out / "shim"
    (shims / "cutils").mkdir(exist_ok=True, parents=True)
    shim = src / "third_party/android/include/cutils/native_handle.h"
    local = shims / "cutils/native_handle.h"
    if not local.exists() or sha(local) != sha(shim):
        shutil.copyfile(shim, local)
    host = {"win32": "windows", "linux": "linux", "darwin": "darwin"}[sys.platform]
    ext = ".exe" if sys.platform == "win32" else ""
    t = (ndk.resolve() / "toolchains/llvm/prebuilt" / (host + "-x86_64") / "bin").as_posix()
    config = f"""
[binaries]
c = ['{t}/clang{ext}','--target=aarch64-linux-android28','-I{shims.as_posix()}']
cpp = ['{t}/clang++{ext}','--target=aarch64-linux-android28','-I{shims.as_posix()}']
ar = '{t}/llvm-ar{ext}'
strip = '{t}/llvm-strip{ext}'
pkg-config = 'pkg-config'
[built-in options]
cpp_link_args = ['-Wl,-rpath,$ORIGIN', '-Wl,-z,max-page-size=16384']
[host_machine]
system = 'android'
cpu_family = 'aarch64'
cpu = 'aarch64'
endian = 'little'
"""
    cross = out / "cross.ini"
    build = out / "ahb-build"
    changed = not cross.is_file() or cross.read_text() != config
    if changed:
        cross.write_text(config)
    if changed or not (build / "build.ninja").is_file():
        subprocess.run([sys.executable, "-B", "-m", "mesonbuild.mesonmain", "setup", build, src,
                        "--cross-file", cross, "-Dgfxstream-build=host", "-Ddecoders=auto",
                        "--buildtype", "release", "-Ddefault_library=shared",
                        *(["--reconfigure"] if (build / "build.ninja").is_file() else [])], check=True)
    subprocess.run(["ninja", "-C", build, "-j", str(jobs), "host/libgfxstream_backend.so"], check=True)
    dest = out / "libgfxstream_ahb.so"
    subprocess.run([t + "/llvm-strip" + ext, "--strip-unneeded",
                    build / "host/libgfxstream_backend.so", "-o", dest], check=True)
    info = {"commit": REV, "archive": ARCHIVE, "script": sha(Path(__file__)),
            "patch": sha(ROOT / "gfxstream-ahb.inc"), "sha256": sha(dest)}
    (out / "ahb.json").write_text(json.dumps(info, indent=2) + "\n", encoding="utf-8")
    print("Built", dest, info["sha256"])


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--lab", type=Path, default=ROOT / "build")
    p.add_argument("--ndk", type=Path, default=os.getenv("ANDROID_NDK_HOME") or "C:/Android/ndk/28.2.13676358")
    p.add_argument("--source", type=Path)
    p.add_argument("--download", action="store_true")
    p.add_argument("-j", type=int, default=6)
    args = p.parse_args()
    repo = args.source or (ROOT / "wayondroid" if (ROOT / "wayondroid").is_dir() else args.lab / "wayondroid")
    compile_backend(args.lab, args.ndk, repo, args.j, args.download)
