# SPDX-License-Identifier: GPL-3.0-only
"""Build Wayondroid rootless ARM64 production components using only the Android NDK.
Requires Python 3.9+, a clean upstream checkout and Android NDK r28c or equivalent.
Run python -B build-native.py [--ndk NDKDIR] [--source path/to/wayondroid].
Builds in native-out; no writes to the upstream checkout. Dynamic C++ runtimes are not needed.
"""
from pathlib import Path
import argparse, os, hashlib, subprocess, re, sys, shutil, json
from native_sources import ROOT, REV, sources_hash
from concurrent.futures import ThreadPoolExecutor

p = argparse.ArgumentParser()
p.add_argument("--lab", type=Path, default=ROOT / "build")
p.add_argument("--ndk", type=Path, default=os.getenv("ANDROID_NDK_HOME") or "C:/Android/ndk/28.2.13676358")
p.add_argument("--source", type=Path, default=ROOT/"wayondroid")
p.add_argument("-j", "--jobs", type=int, default=5)
args = p.parse_args()
repo = args.source.resolve()
rev = REV
LAB = args.lab.resolve()
LAB.mkdir(exist_ok=True, parents=True)
inputs = sources_hash(repo)
if (repo / ".git").exists():
    if subprocess.check_output(["git", "-C", repo, "rev-parse", "HEAD"], text=True).strip() != rev:
        sys.exit("Incompatible Wayondroid revision (expected " + rev + ")")
cpp = repo/"app/src/main/cpp"
tawc = repo/"tawcroot"
out = LAB/"native-out"
dist = LAB/"dist/lib/arm64-v8a"
out.mkdir(exist_ok=True)
dist.mkdir(parents=True, exist_ok=True)
host = {"win32":"windows", "linux":"linux", "darwin":"darwin"}[sys.platform]
suffix = ".exe" if host == "windows" else ""
ndk = args.ndk.resolve()/"toolchains/llvm/prebuilt"/(host + "-x86_64")/"bin"
cc, cxx, strip, readelf = [ndk/(name+suffix) for name in ["clang","clang++","llvm-strip","llvm-readelf"]]
for file in [cc,cxx,strip,readelf]:
    if not file.exists(): sys.exit("Missing NDK file " + str(file))

def generated(name, text):
    dest = out/name
    if not dest.exists() or dest.read_text(encoding="utf-8") != text:
        dest.write_bytes(text.encode("utf-8"))
    return dest

# Keep the process guard instance-local. Both the allocator in rootless_server
# and the implementation must see the same extended Instance definition.
def guarded_helper():
    shadow = out / "guarded"
    for subdir in ("helper", "rootless"):
        (shadow / subdir).mkdir(parents=True, exist_ok=True)

    def patch(path, anchor, addition):
        text = (cpp / path).read_text(encoding="utf-8")
        if text.count(anchor) != 1:
            raise RuntimeError("Unexpected watchdog patch context in " + path)
        return generated(shadow / path, text.replace(anchor, anchor + addition))

    patch("rootless/rootless_instance.h", "    int64_t phase_since_ms_ = 0;",
          "\n    int64_t next_process_check_ms_ = 0;")
    instance = patch("rootless/rootless_instance.cpp",
                     "    if (exited(pulse_pid_, nullptr)) pulse_pid_ = -1; // the guest goes on without sound",
                     r"""
    // Limit only this keeper's descendants. fail() reuses the normal subreaper teardown.
    const int64_t now = monotonic_ms();
    if (keeper_pid_ > 0 && now >= next_process_check_ms_) {
        next_process_check_ms_ = now + 1000;
        const auto children = descendants_of(keeper_pid_);
        if (children.size() > 160)
            return fail("Guest process limit exceeded: " + std::to_string(children.size()) + " > 160");
        int init_count = 0;
        for (const pid_t child : children) {
            const auto comm = read_file_prefix("/proc/" + std::to_string(child) + "/comm", 32);
            if (comm && (*comm == "init\n" || *comm == "init") && ++init_count > 12)
                return fail("Guest init restart loop: more than 12 init processes");
        }
    }""")
    # Android 13 apexd must create its own mount points. Pre-existing
    # symlinks make mkdir return EEXIST and the active module list stays empty.
    prep = (cpp / "rootless/rootless_prep.cpp").read_text(encoding="utf-8")
    begin = prep.index("    // Flattened APEXes")
    end = prep.index("    if (!remove_if_exists(l.binderfs",begin)
    prep = prep[:begin] + """
    // These are ephemeral guest mount points, never user data or source images.
    for (const char* name : {"/apex", "/linkerconfig"}) {
        if (!remove_if_exists(R + name, error) || !mkdirs_or_fail(R + name,error)) return false;
    }
""" + prep[end:]
    # CPU rendering on older phones: avoid buffering the animation and
    # compiling the shader warmup workload while system_server boots.
    prep = prep.replace('"sys.use_memfd=true\\n"', '"sys.use_memfd=true\\ndebug.sf.nobootanimation=1\\nservice.sf.prime_shader_cache=0\\n"')
    marker = '"on property:sys.boot_completed=1\\n"'
    assert prep.count(marker) == 1
    prep = prep.replace(marker, '"on property:init.svc.zygote=restarting\\n"\n        "    rm /run/user/1000/boot_completed\\n"\n        ' + marker)
    # A changed image, unreadable stamp or a partial extraction must never
    # cause a wipe. Existing owner metadata belongs to the old instance.
    begin = prep.index("    unlink(stamp_path.c_str());")
    end = prep.index("    if (!mkdirs_or_fail(l.rootfs,", begin)
    prep = prep[:begin] + """
    for (const auto& path : {l.data, l.store, l.rootfs, stamp_path}) {
        struct stat st{};
        if (lstat(path.c_str(), &st) == 0 || errno != ENOENT)
            return fail(error, "Existing Android data or incomplete image. Data preserved; create another instance.");
    }
""" + prep[end:]
    # Replace the upstream's fixed public resolvers with the DNS addresses
    # discovered by Android on the host network for this launch.
    prep = '#include <arpa/inet.h>\n#include <cstdlib>\n#include <sys/socket.h>\n' + prep
    # Android 13's uevent_open_socket retries a clamped receive buffer with
    # SO_RCVBUFFORCE, which an ordinary app cannot use. Probe an unbound socket
    # of the same type tawcroot uses for its device monitor, before guest init.
    anchor = "bool prepare_rootfs(const Layout& l, const PrepOptions& o, std::string* error) {"
    assert prep.count(anchor) == 1
    prep = prep.replace(anchor, r"""
static bool lite_uevent_buffer(const std::string& root, std::string* error) {
    // The guest is stopped during preparation. Reject redirected paths, and
    // never follow a guest-provided temporary filename or edit the ROM image.
    const std::string etc = root + "/system/etc";
    const std::string path = etc + "/ueventd.rc";
    struct stat st{};
    for (const auto& dir : {root, root + "/system", etc}) {
        if (lstat(dir.c_str(), &st) != 0 || !S_ISDIR(st.st_mode))
            return fail(error, "Unexpected guest system directory: " + dir);
    }
    if (lstat(path.c_str(), &st) != 0)
        return errno == ENOENT || fail_errno(error, "stat guest ueventd.rc");
    if (!S_ISREG(st.st_mode) || st.st_size < 0 || st.st_size > 1024 * 1024)
        return fail(error, "Invalid guest ueventd.rc");
    auto text = read_file_prefix(path, static_cast<size_t>(st.st_size));
    if (!text || text->size() != static_cast<size_t>(st.st_size))
        return fail(error, "Could not read guest ueventd.rc");

    // Only tune the stock 16M line or a line previously generated here.
    // A restored instance can move between phones with different limits.
    const std::string key = "uevent_socket_rcvbuf_size ";
    const std::string marker = "# Android Lite: original uevent_socket_rcvbuf_size 16M\n";
    const size_t keyAt = text->find(key);
    if (keyAt == std::string::npos) return true;
    const size_t begin = text->rfind('\n', keyAt) + 1;
    const bool managed = text->compare(begin, marker.size(), marker) == 0;
    const size_t line = begin + (managed ? marker.size() : 0);
    if (text->compare(line, key.size(), key) != 0) return true;
    const size_t end = text->find_first_of("\r\n", line);
    const auto value = text->substr(line + key.size(), end - (line + key.size()));
    if (value != "16M" && (!managed || value.empty() ||
                           value.find_first_not_of("0123456789") != std::string::npos)) return true;

    const int wanted = 16 * 1024 * 1024;
    const int sock = socket(AF_UNIX, SOCK_DGRAM | SOCK_CLOEXEC, 0);
    if (sock < 0) return fail_errno(error, "Probe guest uevent socket");
    auto capacity = [&](int request) {
        int actual = 0;
        socklen_t len = sizeof(actual);
        if (setsockopt(sock, SOL_SOCKET, SO_RCVBUF, &request, sizeof(request)) < 0 ||
            getsockopt(sock, SOL_SOCKET, SO_RCVBUF, &actual, &len) < 0 || len != sizeof(actual))
            return 0;
        return actual / 2;  // Linux reports twice the usable SO_RCVBUF.
    };
    const int available = capacity(wanted);
    const int size = available < wanted ? available : wanted;
    const bool usable = size >= 4096 && (size == wanted || capacity(size) >= size);
    close(sock);
    if (!usable) return fail(error, "Guest uevent socket receive buffer unavailable");
    const std::string replacement = size == wanted ? key + "16M" : marker + key + std::to_string(size);
    if (text->compare(begin, end - begin, replacement) == 0) return true;
    text->replace(begin, end - begin, replacement);
    std::string tmp = path + ".lite.XXXXXX";
    const int fd = mkstemp(tmp.data());
    if (fd < 0) return fail_errno(error, "Create temporary guest ueventd.rc");
    size_t done = 0;
    while (done < text->size()) {
        ssize_t n = write(fd, text->data() + done, text->size() - done);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) break;
        done += static_cast<size_t>(n);
    }
    const bool ok = done == text->size() && fchmod(fd, st.st_mode & 0644) == 0 && fsync(fd) == 0;
    if (close(fd) != 0 || !ok || rename(tmp.c_str(), path.c_str()) != 0) {
        unlink(tmp.c_str());
        return fail(error, "Could not update guest ueventd.rc");
    }
    fprintf(stderr, "ueventd: guest receive buffer %d bytes (stock %d)\n", size, wanted);
    return true;
}

""" + anchor + "\n    if (!lite_uevent_buffer(l.rootfs, error)) return false;")
    dns = '    for (const char* dns : {"8.8.8.8", "1.1.1.1"}) {'
    assert prep.count(dns) == 1 and prep.count('ethernet_ipconfig()') == 2
    prep = prep.replace('std::string ethernet_ipconfig()', 'static std::string lite_ipconfig(const Layout& l)')
    prep = prep.replace('ethernet_ipconfig()', 'lite_ipconfig(l)')
    prep = prep.replace(dns, """    const auto list = read_file_prefix(l.instance + "/lite-dns", 512);
    for (const std::string& dns : split_lines(list.value_or(""))) {
        struct in_addr addr{};
        if (inet_pton(AF_INET, dns.c_str(), &addr) != 1) continue;""")
    generated(shadow / "rootless/rootless_prep.cpp",prep)
    # Detached utilities run outside init's emulated mount namespace.
    cfg = instance.read_text(encoding="utf-8")
    live = "    if (exited(keeper_pid_, &code)) {"
    assert cfg.count(live) == 1
    cfg = cfg.replace(live, """    if (phase_ == Phase::Up && !path_exists(layout_.run + "/boot_completed"))
        return fail("Android framework restarted; the desktop is no longer available");
""" + live)
    anchor = "    for (const auto& b : std::vector<std::string>{"
    assert cfg.count(anchor) == 1
    # Android 13 libcutils falls back to ashmem if the kernel lacks memfd seals.
    cfg = cfg.replace(anchor, r"""
    // Do not forward guest tracing into the phone's tracefs. Some kernels
    // allow opening trace_marker for write but deny fstat, aborting Zygote.
    // Provide empty private directories so tracing remains unavailable.
    const std::string empty = l.work + "/no-host-tracing";
    if (mkdirs(empty)) {
        for (const char* target : {"/sys/kernel/tracing", "/sys/kernel/debug"}) {
            out.push_back("-b");
            out.push_back(empty + ":" + target);
        }
    }
    auto add_shared_memory = [&](std::string path) {
        struct stat st{};
        if (lstat(path.c_str(), &st) == 0 && S_ISCHR(st.st_mode)) {
            out.push_back("-b"); out.push_back(path + ":" + path);
        }
    };
    add_shared_memory("/dev/ashmem");
    if (auto id = read_file_prefix("/proc/sys/kernel/random/boot_id", 36)) {
        if (id->size()==36 && id->find_first_not_of("0123456789abcdef-")==std::string::npos)
            add_shared_memory("/dev/ashmem" + *id);
    }
""" + anchor)
    bind = '    for (const char* a : {"--", "/system/bin/sh",'
    if cfg.count(bind) != 1: raise RuntimeError("Unexpected rootless bind list")
    generated(instance, cfg.replace(bind, '    out.push_back("-b"); out.push_back(layout_.rootfs + "/system/apex:/apex");\n'+bind))
    for path in ("helper/rootless_server.h", "helper/rootless_server.cpp"):
        code = (cpp / path).read_text(encoding="utf-8")
        if path.endswith(".cpp"):
            old = '        return reply(id, false, "rootless guests have no agent");'
            assert code.count(old) == 1
            code = code.replace(old, """        if (line.rfind("touch ",0) == 0 || line.rfind("key ",0) == 0) {
            int key = 0, down = 0;
            if (sscanf(line.c_str(),"key %d %d",&key,&down) == 2 && vine::wl::evdev_for_keycode(key) == 0) {
                if (!down) return reply(id, true, "");
                const auto r = in->exec({"input","keyevent",std::to_string(key)}, 2600);
                const bool ok = r.error.empty() && r.exit_code == 0;
                return reply(id,ok,ok ? "" : "guest key event failed");
            }
            const bool ok = in->send_input(line);
            return reply(id,ok,ok ? "" : "guest input not ready");
        }
""" + old)
        generated(shadow / path,code)
    return [shadow / "helper/rootless_server.cpp", instance, shadow / "rootless/rootless_prep.cpp"], [
        "-iquote", str(shadow), "-I" + str(cpp / "helper"), "-I" + str(cpp / "rootless")
    ]


helper_sources, helper_flags = guarded_helper()
runtime = (cpp/"vine_runtime.cpp").read_text(encoding="utf-8")
runtime = runtime.replace('#include "qemu_bridge/qemu_launcher.h"', '').replace('#include "diagnostics/namespace_probe.h"', '')
runtime = re.sub(r'JNIEXPORT \w+ JNICALL\nJava_\w+(?:verifyQemu|nativeProbeNamespaces)\([^\n]+\{.*?\n\}\n', '', runtime, flags=re.S)
assert not re.search("qemu|Shizuku", runtime, re.I)
jni = generated("runtime_arm64.cpp",runtime)
utils = (cpp/"utils/vine_utils.cpp").read_text(encoding="utf-8")
utils = utils.replace(", QEMU required", ", ARM64 guests only").replace(" and QEMU mode is required","")
assert "qemu" not in utils.lower()
common = generated("utils_arm64.cpp",utils)
buildsh = (tawc/"build.sh").read_text(encoding="utf-8")
def tawc_sources(name):
    group = re.search(r'^' + name + r'=\((.*?)^\)', buildsh, re.M | re.S)
    return [tawc/f for f in re.findall(r'"\$TAWCROOT_DIR/([^"]+)"',group[1])]
prod = tawc_sources("SRC_C_PROD") + tawc_sources("SRC_S_aarch64")
assert len(prod) > 50 and all(f.is_file() for f in prod)
ccflags = ["-O2","-Wall","-Wextra","-ffunction-sections","-fdata-sections","-fstack-protector-strong","-Wno-unused-parameter",
           "-I"+str(cpp),"-I"+str(cpp/"utils"),"-I"+str(tawc/"include"),"-I"+str(repo/"rom/hwc"),
           "-D_FILE_OFFSET_BITS=64","-DVINE_HOST_ARM64=1","-DNDEBUG"]
base = ["--target=aarch64-linux-android29","-ffile-prefix-map="+str(repo)+"=wayondroid","-ffile-prefix-map="+str(LAB)+"=lab"]
link = ["-Wl,--no-undefined","-Wl,--gc-sections","-Wl,-z,relro,-z,now,-z,noexecstack,-z,max-page-size=16384","-Wl,--build-id=none"]
tawc_flags = ["-O2","-fno-strict-aliasing","-fno-stack-protector","-fvisibility=hidden","-fno-exceptions",
              "-fno-asynchronous-unwind-tables","-ffreestanding","-Wall","-Wextra","-Werror","-Wframe-larger-than=1024",
              "-I"+str(tawc/"include"),"-mno-outline-atomics"]
def sources(names): return [cpp/path for path in names.split()]
shared = [common]+sources("diagnostics/host_probe.cpp diagnostics/namespace_probe.cpp")
# The guest volume control socket sends one INIT and carries no file data.
# Negotiate 7.13 so libfuse uses read rather than enabling SPLICE_READ on
# a socket (not consistently supported on Android kernels). File I/O goes
# through the guest's normal /data/media mapping.
vold = (cpp/"rootless/vold_fuse_shim.c").read_text(encoding="utf-8")
assert vold.count("SOCK_SEQPACKET") == 1
assert vold.count("msg.init.minor = 31;") == 1
vold = generated("vold_stream.c",vold.replace("SOCK_SEQPACKET","SOCK_STREAM")
                 .replace("msg.init.minor = 31;", "msg.init.minor = 13;"))
targets = {
"tawcroot": (prod, tawc_flags, ["-static","-nostdlib","-nostartfiles","-Wl,--image-base=0x2000000000","-Wl,-soname,libtawcroot.so"]),
"binderd": ([tawc/"binderd/binderd.c"],["-std=gnu11","-O2","-Wall","-Wextra","-Werror","-fPIE","-I"+str(tawc/"include")],["-pie"]),
"vine_runtime": ([jni]+shared+sources("display/display_bridge.cpp display/gpu_presenter.cpp display/pixel_convert.cpp display/vinefb_reader.cpp"),["-fPIC"],["-shared","-landroid","-lnativewindow","-llog","-ldl","-lz"]),
"vine_helper": ([ROOT/"rootless-main.cpp"]+shared+helper_sources+sources("helper/line_server.cpp rootless/ext4_extract.c display/wayland/input_lines.cpp"), ["-fPIE", *helper_flags],["-pie","-llog","-lz"]),
"vine_lmkd": (sources("rootless/vine_lmkd.c"),["-fPIE"],["-static"]),
"vine_wl": (sources("display/wayland/vine_wl_main.cpp display/wayland/wl_server.cpp display/wayland/vinefb_sink.cpp display/wayland/input_lines.cpp"), ["-fPIE"],["-pie"]),
"vine_pulse": (sources("audio/pulse/vine_pulse_main.cpp audio/pulse/pa_server.cpp audio/pulse/pa_wire.cpp audio/pulse/aaudio_backend.cpp"),["-fPIE"],["-pie","-laaudio"]),
"vine_hal_service": (sources("rootless/hal_service.cpp"), ["-fPIE"], ["-pie","-ldl"]),
"vine_vold_shim": ([vold],["-fPIC","-fvisibility=hidden"],["-shared","-ldl"]),
"vine_gralloc": (sources("rootless/gralloc_shim.c rootless/gralloc_gpu.c"),["-fPIC","-fvisibility=hidden"],["-shared","-ldl"])
}
def run(cmd):
    proc = subprocess.run(cmd,stdout=subprocess.PIPE,stderr=subprocess.STDOUT)
    if proc.stdout: print(proc.stdout.decode("utf8","replace").encode("ascii","replace").decode(),flush=True)
    if proc.returncode: raise RuntimeError("failed: " + " ".join(map(str,cmd[:12])))
# Older Android kernels do not implement MADV_WIPEONFORK. Keep the same
# ownership semantics by clearing private state at the runtime's real fork
# callback. vfork / CLONE_VM / threads never enter this callback.
def legacy_fork_support(f):
    if f.name not in ("namespace.c", "mounts.c", "binder.c"): return f
    src = f.read_text(encoding="utf-8")
    if f.name == "namespace.c":
        anchor = "        tawcroot_cgroup_fork_child(parent);"
        assert src.count(anchor) == 1
        src = src.replace(anchor, """        extern void lite_mounts_child(void);
        extern void lite_binder_child(void);
        lite_mounts_child();
        lite_binder_child();
""" + anchor)
    else:
        anchor = "TAWC_RAW(TAWC_SYS_madvise, m, 4096, MADV_WIPEONFORK_, 0, 0, 0) < 0"
        assert src.count(anchor) == 1
        src = src.replace(anchor,"(advice = TAWC_RAW(TAWC_SYS_madvise, m, 4096, MADV_WIPEONFORK_, 0, 0, 0)) < 0 && advice != -22")
        anchor = "if (" + "(advice = "
        src = src.replace(anchor,"long advice;\n        "+anchor)
        fn = "lite_mounts_child" if f.name == "mounts.c" else "lite_binder_child"
        src += "\nvoid "+fn+"(void) { if (g_owner) *g_owner = 0;"
        if f.name == "mounts.c": src += " g_syncing = g_mounting = 0;"
        src += " }\n"
    return generated(out / f.name, src)

# MI 8 ext4 supports user xattrs, but not kernel POSIX ACLs.
# Keep the guest's media ACL metadata on the directory inode itself.
# No kernel ACL enforcement or isolation between untrusted guest apps.
def media_acl(f):
    if f.name != "syscalls_fs.c": return f
    src = f.read_text(encoding="utf-8")
    anchor = "#define DECLARE_PATH_XATTR("
    assert src.count(anchor) == 1
    src = src.replace(anchor, r"""
static long lite_media_xattr(long result, long nr, const char *path,
                             const char *host, const tawcroot_syscall_args *args)
{
    if (result != TAWC_EOPNOTSUPP || !path ||
        (!tawc_starts_with(path, "/data/media/") && !tawc_starts_with(path, "/mnt/user/0/emulated/") &&
         !tawc_starts_with(path, "/mnt/pass_through/0/emulated/") && !tawc_starts_with(path, "/storage/emulated/")))
        return result;
    if (nr == TAWC_SYS_listxattr || nr == TAWC_SYS_llistxattr) return result;
    char key[32];
    if (tawc_copy_string_from_guest(key, sizeof key, (void *)args->b) < 0)
        return result;
    const char *mapped;
    if (tawc_streq(key, "system.posix_acl_default")) mapped = "user.aijs.guest_acl_default";
    else if (tawc_streq(key, "system.posix_acl_access")) mapped = "user.aijs.guest_acl_access";
    else return result;
    return TAWC_RAW(nr, (long)host, (long)mapped, args->c, args->d, args->e, 0);
}

""" + anchor)
    ret = "return ((sysnr) == TAWC_SYS_setxattr"
    assert src.count(ret) == 1
    src = src.replace(ret, "result = lite_media_xattr(result, sysnr, scratch->buf[0], host_path, args); \\\n\t" + ret)
    return generated(out / f.name,src)

def compile_task(task):
    name, f, obj, fl = task
    if name == "tawcroot": f = media_acl(legacy_fork_support(f))
    compiler = cxx if f.suffix == ".cpp" else cc
    if name not in ("tawcroot","binderd"):
        fl = ccflags+fl+(["-std=c++17"] if compiler==cxx else ["-std=gnu11"])
    run([compiler,*base,*fl,"-c",f,"-o",obj])
queue, targets_out = [], {}
for name, (files, fl, libs) in targets.items():
    objs = [out/(name+"_"+f.name+".o") for f in files]
    assert len(set(objs)) == len(objs)
    queue.extend((name,f,obj,fl) for f,obj in zip(files,objs))
    targets_out[name] = objs,libs,cxx if any(f.suffix==".cpp" for f in files) else cc
with ThreadPoolExecutor(max_workers=args.jobs) as pool:
    print("Compiling",len(queue),"objects with",ndk, flush=True)
    list(pool.map(compile_task,queue))
def assemble(name):
    objs,libs,compiler = targets_out[name]
    dest = out/("lib"+name+".so")
    opts = ["-Wl,-soname,"+dest.name] if "-shared" in libs else []
    if compiler==cxx: opts.append("-static-libstdc++")
    run([compiler,*base,*objs,*link,*opts,*libs,"-o",dest])
    run([strip,"--strip-unneeded",dest])
    data=dest.read_bytes()
    if b"qemu" in data.lower(): raise RuntimeError("Unexpected QEMU reference "+name)
    info = subprocess.check_output([readelf,"-W","-h","-l","-d",dest],text=True)
    assert "AArch64" in info
    assert all(int(x.split()[-1],16) >= 16384 for x in info.splitlines() if re.match(r"^\s+LOAD\s",x))
    if name=="tawcroot":
        assert "EXEC" in info and "INTERP" not in info
        assert 0x2000000000 <= int(re.search(r"Entry point address:\s*(\S+)",info)[1],16) <= 0x2000100000
    if "-shared" not in libs and "-static" not in libs:
        assert "INTERP" in info and "/system/bin/linker64" in info
    deps = re.findall(r"Shared library: \[(.+?)\]", info)
    assert set(deps).issubset({"libc.so","libm.so","libdl.so","libaaudio.so","liblog.so","libz.so","libandroid.so","libnativewindow.so"}),deps
    print(dest.name,len(data),deps,flush=True)
    return {"name":dest.name,"size":len(data),"sha256":hashlib.sha256(data).hexdigest(),"needed":deps}
with ThreadPoolExecutor(max_workers=args.jobs) as pool:
    results = list(pool.map(assemble,targets))
for row in results: shutil.copyfile(out/row["name"],dist/row["name"])
(LAB/"native-manifest.json").write_text(json.dumps({"commit":rev,"sourcesSha256":inputs,"abi":"arm64-v8a","minSdk":29,"files":results},indent=2)+"\n",encoding="utf-8")
print("Complete:",dist,flush=True)

