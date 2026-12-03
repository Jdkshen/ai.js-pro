import com.stardust.autojs.components.ComponentArchive;
import com.stardust.autojs.components.ComponentEntryProbe;
import com.stardust.autojs.components.ComponentManifest;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * task-148 PoC：文件形态组件「非 Android 部分」的离线校验（不需要设备、不需要 gradle、不需要 adb）。
 *
 * <p>被校验的三门类（ComponentManifest / ComponentArchive / ComponentEntryProbe）刻意<b>不引用任何
 * Android API</b>，所以可以在普通 JVM 上把整条逻辑跑穿：清单校验、zip 解压与防穿越、类加载与反射调用。
 *
 * <p>剩下的 Android 专属部分（DexClassLoader / System.load / librarySearchPath / /proc/self/maps）
 * 只能在真机上验 —— 见 ../../../tools/fixtures/file-component/README.md 的「真机验证」一节。
 *
 * <p>用法（由 verify-jvm.ps1 调用）：
 * <pre>
 * java -cp "&lt;pure-classes&gt;;&lt;json.jar&gt;;&lt;verify-classes&gt;" VerifyJvm &lt;fixture-classes-dir&gt; &lt;component.json&gt; [&lt;poc-component.zip&gt;]
 * </pre>
 */
public final class VerifyJvm {

    private static int checks;
    private static int failures;
    private static File tempRoot;

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("usage: VerifyJvm <fixture-classes-dir> <component.json> [poc-component.zip]");
            System.exit(2);
        }
        File fixtureClasses = new File(args[0]);
        File manifestFile = new File(args[1]);
        File componentZip = args.length > 2 ? new File(args[2]) : null;
        tempRoot = Files.createTempDirectory("file-comp-verify").toFile();

        String manifestJson = new String(Files.readAllBytes(manifestFile.toPath()), Charset.forName("UTF-8"));

        section("1. component.json 解析（正常路径）");
        ComponentManifest manifest = ComponentManifest.parse(manifestJson);
        check("id", "poc", manifest.id);
        check("version", "1.0.0", manifest.version);
        check("entry.dex", "dex/classes.dex", manifest.dexName);
        check("entry.class", "com.aijspro.poc.ComponentEntry", manifest.entryClass);
        check("entry.ping", "ping", manifest.pingMethod);
        check("entry.nativePing", "nativePing", manifest.nativePingMethod);
        check("entry.method（生产装配入口名）", "loadDefault", manifest.entryMethod);
        check("native.load", "component", manifest.nativeLoad);
        check("native.abi", "arm64-v8a", manifest.nativeAbi);
        check("native.libraries", "[libpoc.so]", manifest.nativeLibraries.toString());
        check("hasNative", true, manifest.hasNative());
        check("libraryRelativePath", "lib/arm64-v8a/libpoc.so", manifest.libraryRelativePath("libpoc.so"));
        check("toJson 可再解析", manifest.id, ComponentManifest.parse(manifest.toJsonString()).id);
        check("toJson 保留 entry.method", "loadDefault",
                ComponentManifest.parse(manifest.toJsonString()).entryMethod);

        section("2. component.json 拒绝非法输入（点名 code）");
        expectManifestCode("缺 schema", "{\"id\":\"poc\",\"version\":\"1\"}", "MANIFEST_MISSING_SCHEMA");
        expectManifestCode("schema 版本不支持",
                "{\"schema\":9,\"id\":\"poc\",\"version\":\"1\",\"entry\":{\"class\":\"A\"}}",
                "MANIFEST_UNSUPPORTED_SCHEMA");
        expectManifestCode("id 带 ..（路径穿越）",
                "{\"schema\":1,\"id\":\"../evil\",\"version\":\"1\",\"entry\":{\"class\":\"A\"}}",
                "MANIFEST_BAD_ID");
        expectManifestCode("库名带目录",
                "{\"schema\":1,\"id\":\"poc\",\"version\":\"1\",\"entry\":{\"class\":\"A\"},"
                        + "\"native\":{\"load\":\"component\",\"libraries\":[\"../../libpoc.so\"]}}",
                "MANIFEST_BAD_LIBRARY_NAME");
        expectManifestCode("native.load 取值非法",
                "{\"schema\":1,\"id\":\"poc\",\"version\":\"1\",\"entry\":{\"class\":\"A\"},"
                        + "\"native\":{\"load\":\"sometimes\",\"libraries\":[\"libpoc.so\"]}}",
                "MANIFEST_BAD_NATIVE_LOAD");
        expectManifestCode("入口类名非法",
                "{\"schema\":1,\"id\":\"poc\",\"version\":\"1\",\"entry\":{\"class\":\"com aijspro.Entry\"}}",
                "MANIFEST_BAD_ENTRY_CLASS");
        expectManifestCode("dex 绝对路径",
                "{\"schema\":1,\"id\":\"poc\",\"version\":\"1\",\"entry\":{\"class\":\"A\",\"dex\":\"/sdcard/x.dex\"}}",
                "MANIFEST_BAD_ENTRY_DEX");

        section("3. zip 解压（正常路径）");
        File goodZip = buildZip("good.zip", new String[][]{
                {"component.json", manifestJson},
                {"dex/classes.dex", "dex-bytes"},
                {"lib/arm64-v8a/libpoc.so", "elf-bytes"},
                {"assets/probe.txt", "asset"},
        });
        File target = new File(tempRoot, "extracted");
        int extracted = ComponentArchive.extract(goodZip, target);
        check("解压条目数", 4, extracted);
        check("component.json 落地", true, new File(target, "component.json").isFile());
        check("dex 落地", true, new File(target, "dex/classes.dex").isFile());
        check("so 落地", true, new File(target, "lib/arm64-v8a/libpoc.so").isFile());
        check("assets 落地", true, new File(target, "assets/probe.txt").isFile());
        check("内容逐字一致", "elf-bytes", readText(new File(target, "lib/arm64-v8a/libpoc.so")));
        check("readZipEntry 可读清单", manifest.id, ComponentManifest.parse(new String(
                ComponentArchive.readZipEntry(goodZip, "component.json", 65536), Charset.forName("UTF-8"))).id);
        expectArchiveCode("readZipEntry 缺条目", new Runnable() {
            public void run() { ComponentArchive.readZipEntry(goodZip, "nope.json", 1024); }
        }, "ARCHIVE_ENTRY_MISSING");

        section("4. zip 解压拒绝路径穿越（zip-slip）");
        File evilZip = buildZip("evil.zip", new String[][]{
                {"component.json", manifestJson},
                {"../evil.txt", "pwned"},
        });
        File evilTarget = new File(tempRoot, "evil-target");
        expectArchiveCode(".. 条目被拒", new Runnable() {
            public void run() { ComponentArchive.extract(evilZip, evilTarget); }
        }, "ARCHIVE_UNSAFE_ENTRY");
        check("越界文件没有被写出", false, new File(tempRoot, "evil.txt").exists());

        section("5. 类加载 + 反射调 ping（URLClassLoader 代替 DexClassLoader）");
        ClassLoader loader = new URLClassLoader(new URL[]{fixtureClasses.toURI().toURL()},
                VerifyJvm.class.getClassLoader());
        check("ping()", "ok", ComponentEntryProbe.invokeStaticString(loader, "com.aijspro.poc.ComponentEntry", "ping"));
        // 生产装配入口的形状必须还在：loadDefault(Object,Object,Object,Object)，只验形状不调用
        Class<?> productionEntry = loader.loadClass("com.aijspro.poc.ComponentEntry");
        java.lang.reflect.Method loadDefault = productionEntry.getMethod("loadDefault",
                Object.class, Object.class, Object.class, Object.class);
        check("loadDefault 形状（4 参数 static）", true,
                java.lang.reflect.Modifier.isStatic(loadDefault.getModifiers()));
        expectProbeCode("loadDefault 不能当无参 ping 调", new Runnable() {
            public void run() { ComponentEntryProbe.invokeStaticString(loader, "com.aijspro.poc.ComponentEntry", "loadDefault"); }
        }, "ENTRY_METHOD_HAS_PARAMETERS");
        expectProbeCode("入口类不存在", new Runnable() {
            public void run() { ComponentEntryProbe.invokeStaticString(loader, "com.aijspro.poc.NoSuchEntry", "ping"); }
        }, "ENTRY_CLASS_NOT_FOUND");
        expectProbeCode("入口方法不存在", new Runnable() {
            public void run() { ComponentEntryProbe.invokeStaticString(loader, "com.aijspro.poc.ComponentEntry", "nope"); }
        }, "ENTRY_METHOD_NOT_FOUND");
        expectProbeCode("入口方法非 static", new Runnable() {
            public void run() { ComponentEntryProbe.invokeStaticString(loader, "VerifyJvm$InstanceOnly", "info"); }
        }, "ENTRY_METHOD_NOT_STATIC");

        section("6. nativePing 在 JVM 上必须「点名失败」而不是静默");
        try {
            String value = ComponentEntryProbe.invokeStaticString(loader, "com.aijspro.poc.ComponentEntry", "nativePing");
            check("nativePing 应当失败", "ProbeException", "returned=" + value);
        } catch (ComponentEntryProbe.ProbeException error) {
            check("nativePing 失败 code", "ENTRY_INVOCATION_FAILED", error.code);
            check("nativePing 失败消息点名 loadLibrary", true, error.getMessage().contains("loadLibrary"));
            check("nativePing 失败消息点名 UnsatisfiedLinkError", true,
                    error.getMessage().contains("UnsatisfiedLinkError"));
            note("message: " + error.getMessage());
        }

        if (componentZip != null && componentZip.isFile()) {
            section("7. 真实组件包（build.py 产物）布局与清单一致");
            ZipFile zip = new ZipFile(componentZip);
            try {
                List<String> names = new ArrayList<String>();
                java.util.Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    names.add(entries.nextElement().getName());
                }
                List<String> expected = Arrays.asList("component.json", "dex/classes.dex", "classes.jar",
                        "lib/arm64-v8a/libpoc.so", "assets/probe.txt");
                check("zip 条目集合", expected.toString(), names.toString());
                byte[] manifestBytes = ComponentArchive.readZipEntry(componentZip, "component.json", 65536);
                ComponentManifest zipped = ComponentManifest.parse(new String(manifestBytes, Charset.forName("UTF-8")));
                check("包内清单 id", "poc", zipped.id);
                check("包内 entry.dex 在包里", true, names.contains(zipped.dexName));
                check("包内库在包里", true,
                        names.contains(zipped.libraryRelativePath(zipped.nativeLibraries.get(0))));
                byte[] dex = ComponentArchive.readZipEntry(componentZip, zipped.dexName, 64 * 1024 * 1024);
                check("dex magic", "dex\\n035", new String(dex, 0, 7, Charset.forName("US-ASCII"))
                        .replace("\n", "\\n"));
                byte[] so = ComponentArchive.readZipEntry(componentZip,
                        zipped.libraryRelativePath(zipped.nativeLibraries.get(0)), 64 * 1024 * 1024);
                check("so ELF magic", 0x7f, so[0] & 0xff);
                check("so 是 aarch64", 183, so[18] & 0xff);
            } finally {
                zip.close();
            }
        }

        System.out.println();
        System.out.println("RESULT: checks=" + checks + " failures=" + failures);
        if (failures > 0) {
            System.exit(1);
        }
    }

    /** 供「非 static 方法」用例：public 实例方法。 */
    public static final class InstanceOnly {
        public String info() {
            return "instance";
        }
    }

    // ------------------------------------------------------------------ helpers

    private static void section(String title) {
        System.out.println();
        System.out.println("== " + title);
    }

    private static void note(String text) {
        System.out.println("   note  " + text);
    }

    private static void check(String name, Object expected, Object actual) {
        checks++;
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        if (!ok) {
            failures++;
            System.out.println("   FAIL  " + name + " expected=" + expected + " actual=" + actual);
        } else {
            System.out.println("   ok    " + name + " = " + actual);
        }
    }

    private static void expectManifestCode(String name, String json, final String code) {
        checks++;
        try {
            ComponentManifest.parse(json);
            failures++;
            System.out.println("   FAIL  " + name + " 未抛异常（期望 code=" + code + "）");
        } catch (ComponentManifest.InvalidManifestException error) {
            boolean ok = code.equals(error.code);
            if (!ok) { failures++; }
            System.out.println((ok ? "   ok    " : "   FAIL  ") + name + " code=" + error.code
                    + " field=" + error.field);
        }
    }

    private static void expectArchiveCode(String name, Runnable action, String code) {
        checks++;
        try {
            action.run();
            failures++;
            System.out.println("   FAIL  " + name + " 未抛异常（期望 code=" + code + "）");
        } catch (ComponentArchive.ArchiveException error) {
            boolean ok = code.equals(error.code) || error.code.contains(code);
            if (!ok) { failures++; }
            System.out.println((ok ? "   ok    " : "   FAIL  ") + name + " code=" + error.code
                    + " entry=" + error.entry);
        }
    }

    private static void expectProbeCode(String name, Runnable action, String code) {
        checks++;
        try {
            action.run();
            failures++;
            System.out.println("   FAIL  " + name + " 未抛异常（期望 code=" + code + "）");
        } catch (ComponentEntryProbe.ProbeException error) {
            boolean ok = code.equals(error.code);
            if (!ok) { failures++; }
            System.out.println((ok ? "   ok    " : "   FAIL  ") + name + " code=" + error.code);
        }
    }

    private static File buildZip(String name, String[][] entries) throws IOException {
        File file = new File(tempRoot, name);
        ZipOutputStream out = new ZipOutputStream(new FileOutputStream(file));
        try {
            for (String[] entry : entries) {
                out.putNextEntry(new ZipEntry(entry[0]));
                out.write(entry[1].getBytes(Charset.forName("UTF-8")));
                out.closeEntry();
            }
        } finally {
            out.close();
        }
        return file;
    }

    private static String readText(File file) throws IOException {
        return new String(Files.readAllBytes(file.toPath()), Charset.forName("UTF-8"));
    }

    static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) > 0) {
            out.write(buffer, 0, read);
        }
        return new String(out.toByteArray(), Charset.forName("UTF-8"));
    }
}
