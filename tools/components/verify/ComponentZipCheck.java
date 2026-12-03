import com.stardust.autojs.components.ComponentArchive;
import com.stardust.autojs.components.ComponentManifest;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * task-149：用 **PoC 里那两个已经冻结的真类**（ComponentManifest / ComponentArchive）校验一个组件 zip。
 *
 * <p>为什么还要这一份：tools/components/verify-component.mjs 是 JS 镜像（离线、零依赖），
 * 但「镜像」和「真类」有可能漂移。本类**不重写任何规则**，直接调：
 * <ul>
 *   <li>{@code ComponentArchive.readZipEntry} + {@code ComponentManifest.parse} —— 与
 *       {@code FileComponentLoader.installFromZip} 的第 1 步逐行同形（先验清单、再落盘）；</li>
 *   <li>{@code ComponentArchive.extract} —— 与 installFromZip 第 3 步同一个函数（含 zip-slip 双保险与限额）。</li>
 * </ul>
 *
 * <p>不覆盖（JVM 上做不到，属真机边界）：DexClassLoader 类加载、System.load、librarySearchPath 命名空间、
 * /proc/self/maps。入口类是否真在 dex 里由 dexdump 那一步回答（verify-component.mjs 里做）。
 *
 * <p>退出码 0 = 全部通过；1 = 有问题（每行以 POC_ 前缀点名）。
 */
public final class ComponentZipCheck {

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.out.println("POC_USAGE ComponentZipCheck <component.zip> [expectedId]");
            System.exit(2);
        }
        File zip = new File(args[0]);
        String expectedId = args.length > 1 ? args[1] : null;
        List<String> problems = new ArrayList<String>();
        List<String> warnings = new ArrayList<String>();

        // 1) 先验清单、再落盘（installFromZip 的第 1 步）
        byte[] manifestBytes;
        ComponentManifest manifest;
        try {
            manifestBytes = ComponentArchive.readZipEntry(zip, ComponentManifest.FILE_NAME, 64 * 1024);
            manifest = ComponentManifest.parse(new String(manifestBytes, Charset.forName("UTF-8")));
        } catch (ComponentManifest.InvalidManifestException error) {
            System.out.println("POC_MANIFEST_FAIL code=" + error.code + " field=" + error.field + " msg=" + error.getMessage());
            System.exit(1);
            return;
        } catch (Throwable error) {
            System.out.println("POC_MANIFEST_FAIL " + error);
            System.exit(1);
            return;
        }
        System.out.println("POC_MANIFEST_OK id=" + manifest.id + " version=" + manifest.version
                + " entryClass=" + manifest.entryClass + " entryMethod=" + manifest.entryMethod
                + " ping=" + manifest.pingMethod + " nativePing=" + manifest.nativePingMethod
                + " nativeLoad=" + manifest.nativeLoad + " abi=" + manifest.nativeAbi
                + " libraries=" + manifest.nativeLibraries + " hasNative=" + manifest.hasNative()
                + " manifestBytes=" + manifestBytes.length);
        if (expectedId != null && !expectedId.equals(manifest.id)) {
            problems.add("清单 id=" + manifest.id + " 与期望 " + expectedId + " 不一致");
        }
        JSONObject root = new JSONObject(new String(manifestBytes, Charset.forName("UTF-8")));

        // 2) 解压（installFromZip 的第 3 步同一个函数：zip-slip 双保险 + 限额都在这条路上）
        File dir = Files.createTempDirectory("component-zipcheck-").toFile();
        int files = ComponentArchive.extract(zip, dir);
        System.out.println("POC_EXTRACT_OK files=" + files + " dir=" + dir.getAbsolutePath());

        // 3) 清单点到的东西必须在（entry.dex / native.libraries）
        File dex = new File(dir, manifest.dexName);
        if (!dex.isFile()) {
            problems.add("DEX_MISSING " + manifest.dexName);
        } else {
            byte[] head = new byte[8];
            FileInputStream in = new FileInputStream(dex);
            try {
                int read = in.read(head);
                if (read < 8 || head[0] != 'd' || head[1] != 'e' || head[2] != 'x' || head[3] != '\n' || head[7] != 0) {
                    problems.add("DEX_BAD_MAGIC " + manifest.dexName);
                }
            } finally {
                in.close();
            }
        }
        for (String library : manifest.nativeLibraries) {
            String rel = manifest.libraryRelativePath(library);
            if (!new File(dir, rel).isFile()) {
                problems.add("LIB_MISSING " + rel + "（清单声明了但包里没有）");
            }
        }

        // 4) files 逐文件 sha256（有就双向对账：不漏、不多、哈希一致）
        JSONObject declared = root.optJSONObject("files");
        int checked = 0;
        if (declared == null) {
            warnings.add("WARN_NO_FILES 清单没有 files 字段（可选扩展）⇒ 未做逐文件 sha256");
        } else {
            Iterator<String> keys = declared.keys();
            while (keys.hasNext()) {
                String name = keys.next();
                if (ComponentManifest.FILE_NAME.equals(name)) {
                    problems.add("FILES_SELF_REFERENCE files 里不该有 component.json 自身");
                    continue;
                }
                File file = new File(dir, name);
                if (!file.isFile()) {
                    problems.add("FILES_MISSING 清单列了 " + name + "，解压后不存在");
                    continue;
                }
                String actual = sha256(file);
                String expected = String.valueOf(declared.optString(name, "")).toLowerCase();
                if (!actual.equals(expected)) {
                    problems.add("FILES_SHA_MISMATCH " + name + " 实际=" + actual + " 清单=" + expected);
                }
                checked++;
            }
            for (String name : listRelative(dir, dir, new ArrayList<String>())) {
                if (ComponentManifest.FILE_NAME.equals(name)) continue;
                if (!declared.has(name)) problems.add("FILES_EXTRA 解压出未列入 files 的文件：" + name);
            }
        }

        // 5) 契约外的条目（loader 会照单解压，但打包方不该带）：只告警
        for (String name : listRelative(dir, dir, new ArrayList<String>())) {
            if (name.equals(ComponentManifest.FILE_NAME)) continue;
            if (name.startsWith("META-INF/") || name.equals("AndroidManifest.xml") || name.equals("resources.arsc")) {
                warnings.add("WARN_ANDROID_ENTRY 包里有 Android 专属条目（文件形态用不到）：" + name);
            }
            if (name.equals("READY") || name.equals("active")) {
                problems.add("PACKAGE_HAS_MARKER " + name + " 是 loader 安装时写的标记，不该随包发");
            }
        }

        for (String warning : warnings) System.out.println("POC_" + warning);
        if (problems.isEmpty()) {
            System.out.println("POC_RESULT: OK checkedFiles=" + checked + " extracted=" + files
                    + "；JVM 侧已用真 ComponentManifest/ComponentArchive 验过（DexClassLoader/System.load 不在本类范围）");
            System.exit(0);
        }
        for (String problem : problems) System.out.println("POC_FAIL " + problem);
        System.out.println("POC_RESULT: FAILED problems=" + problems.size());
        System.exit(1);
    }

    private static List<String> listRelative(File root, File dirOrFile, List<String> out) {
        File[] children = dirOrFile.listFiles();
        if (children == null) {
            return out;
        }
        for (File child : children) {
            if (child.isDirectory()) {
                listRelative(root, child, out);
            } else {
                out.add(root.toURI().relativize(child.toURI()).getPath());
            }
        }
        return out;
    }

    private static String sha256(File file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            FileInputStream in = new FileInputStream(file);
            try {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = in.read(buffer)) > 0) {
                    digest.update(buffer, 0, read);
                }
            } finally {
                in.close();
            }
            byte[] hash = digest.digest();
            StringBuilder text = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                text.append(Character.forDigit((b >> 4) & 0xf, 16));
                text.append(Character.forDigit(b & 0xf, 16));
            }
            return text.toString();
        } catch (java.security.NoSuchAlgorithmException error) {
            throw new IOException("SHA-256 不可用：" + error, error);
        }
    }
}
