package com.jdkshen.aijspro.model.sample;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.res.AssetManager;
import android.util.Log;

import com.jdkshen.aijspro.Pref;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;

import io.reactivex.schedulers.Schedulers;

/**
 * 内置示例同步：升级到新版本后，把 APK 里 {@code assets/sample} 的内容对齐到
 * {@code files/sample}（文件管理里那个「示例」文件夹）。
 *
 * <p>为什么需要它：示例目录是「懒拷贝」——浏览到某个目录时，只在磁盘上缺这个文件时
 * 才从 assets 落盘（见 {@code WorkspaceFileProvider#listSamples}）。因此<b>内容被改过的
 * 内置示例永远不会刷新</b>：示例在新版本里已经修好，手机升级后跑起来照样报错，
 * 必须手动点「重置所有示例」。本类在 versionCode 变化后补上这一次同步。
 *
 * <p>策略（每个版本只跑一次，后台线程，失败不影响启动）：
 * <ol>
 * <li>磁盘没有 → 从 assets 落盘；</li>
 * <li>与内置内容一致 → 跳过；</li>
 * <li>内容不同，但磁盘那份等于「上次同步写下的内容」→ 用户没动过，直接覆盖；</li>
 * <li>否则（首次同步，或磁盘那份与记录不符 = 用户改过）→ 先把磁盘那份备份到
 * {@code files/sample-backup/} 下同名相对路径，再覆盖，绝不静默丢用户改动。</li>
 * </ol>
 *
 * <p>只清理同步记录里的下架文件和明确指定的历史目录。未能完整读取内置清单时不做清理。
 * 如果备份或更新失败，保留该文件及上次同步记录，留待下次启动重试。
 */
public final class BundledSampleSync {

    private static final String TAG = "BundledSampleSync";
    private static final String SAMPLE_ASSET = "sample";
    /** 记录「上次同步写下的每个文件的内容 md5」，用来区分「用户改过」和「只是版本旧」。 */
    private static final String STATE_FILE = "sample-sync-state.txt";
    private static final String BACKUP_DIR = "sample-backup";
    /**
     * 历史版本用过、现在已经不存在的示例目录（相对 files/sample）。
     * 升级到三引擎树（dev-928）后旧的「QuickJS 新引擎」「Rhino 引擎/中文」等
     * 目录不能只靠 pruneRemoved：同步记录丢失/首次同步时它不知道该删哪些，
     * 目录就会一直留在示例页里。这里显式清理，内容与当前内置示例一致的直接删，
     * 用户改过的先备份到 sample-backup/legacy/ 再删。
     */
    private static final String[] LEGACY_DIRS = {
            "QuickJS 新引擎",
            "QuickJS新引擎",
            "QuickJS 引擎/中文",
            "Rhino 引擎/中文",
            "Rhino 引擎/English",
            "Node 引擎/中文",
            "Node 引擎/English",
            "pro-samples",
    };

    private BundledSampleSync() {
    }

    /** 同步结果，只用于日志/自证。 */
    public static final class Result {
        public int created;
        public int updated;
        public int unchanged;
        public int backedUp;
        public int removed;

        @Override
        public String toString() {
            return "新增 " + created + "，更新 " + updated + "，已是最新 " + unchanged
                    + "，备份用户改动 " + backedUp + "，清理下架示例 " + removed;
        }
    }

    /**
     * versionCode 与上次同步时不同才执行；在 IO 线程上跑，任何异常都只记日志
     * （示例同步失败不该影响 App 启动）。
     */
    public static void syncIfNeeded(final Context context) {
        final int current = versionCode(context);
        if (current <= 0) {
            return;
        }
        if (Pref.getSampleSyncedVersionCode() == current) {
            return;
        }
        final Context appContext = context.getApplicationContext();
        Schedulers.io().scheduleDirect(() -> {
            try {
                Result result = sync(appContext);
                Pref.setSampleSyncedVersionCode(current);
                Log.i(TAG, "内置示例已对齐到 versionCode " + current + "：" + result);
            } catch (Throwable e) {
                Log.w(TAG, "内置示例同步未完成，下次启动重试", e);
            }
        });
    }

    /** 立即执行一次同步（不做版本判断，供测试/手动调用）。 */
    public static Result sync(Context context) throws IOException {
        AssetManager assets = context.getAssets();
        return sync(context.getFilesDir(), assets::list, assets::open);
    }

    /** 和浏览目录不同，同步必须区分读取失败与目录为空。 */
    interface AssetLister {
        String[] list(String path) throws IOException;
    }

    static synchronized Result sync(File filesDir, AssetLister lister,
                                    SampleRepository.AssetOpener opener) throws IOException {
        File root = new File(filesDir.getCanonicalFile(), SAMPLE_ASSET);
        checkSamplePath(root);
        File backups = new File(filesDir, BACKUP_DIR);
        String[] children = lister.list(SAMPLE_ASSET);
        if (children == null || children.length == 0) {
            throw new IOException("内置示例清单为空，已跳过清理");
        }
        File stateFile = new File(filesDir, STATE_FILE);
        Map<String, String> state = readState(stateFile);
        Map<String, String> next = new HashMap<>();
        Result result = new Result();
        syncDir(backups, lister, opener, children, root, "", state, next, result);
        pruneRemoved(backups, root, state, next, result);
        removeLegacyDirs(backups, root, next, result);
        writeState(stateFile, next);
        return result;
    }

    /**
     * 清理「新版 APK 里已下架/改名」的示例：上次同步记录里有、这次内置清单里没有的文件，
     * 磁盘上没被用户改过就直接删；用户改过的先备份到 {@code files/sample-backup/} 再删。
     *
     * <p>这是示例集从「两棵自定义树」重排成「Rhino/QuickJS/Node 三引擎树」时必须的一步 ——
     * 只做新增/覆盖的话旧目录会一直留在手机上。
     */
    private static void pruneRemoved(File backups, File root, Map<String, String> previous,
                                     Map<String, String> next, Result result) throws IOException {
        for (Map.Entry<String, String> entry : previous.entrySet()) {
            if (next.containsKey(entry.getKey())) {
                continue;
            }
            File file = new File(root, entry.getKey());
            checkSamplePath(file);
            if (!file.isFile()) {
                continue;
            }
            if (!entry.getValue().equals(md5(file))) {
                backup(backups, file, entry.getKey(), result);
            }
            removeFile(file, result);
            // 仅收起已移除示例留下的空目录，保留用户创建的空文件夹。
            File parent = file.getParentFile();
            while (parent != null && !root.equals(parent) && parent.isDirectory()) {
                String[] children = parent.list();
                if (children == null || children.length != 0 || !parent.delete()) break;
                parent = parent.getParentFile();
            }
        }
    }

    /** 清理历史版本遗留的示例目录（见 {@link #LEGACY_DIRS}）。 */
    private static void removeLegacyDirs(File backups, File root, Map<String, String> next,
                                         Result result) throws IOException {
        java.util.Set<String> bundled = new java.util.HashSet<>(next.values());
        for (String relative : LEGACY_DIRS) {
            File legacy = new File(root, relative);
            checkSamplePath(legacy);
            if (legacy.isDirectory()) {
                deleteLegacyTree(backups, legacy, relative, bundled, result);
            } else if (legacy.isFile()) {
                removeLegacyFile(backups, legacy, relative, bundled, result);
            }
        }
    }

    private static void deleteLegacyTree(File backups, File dir, String relative,
                                         java.util.Set<String> bundled, Result result) throws IOException {
        File[] children = dir.listFiles();
        if (children != null) {
            for (File child : children) {
                checkSamplePath(child);
                String childRelative = relative + "/" + child.getName();
                if (child.isDirectory()) {
                    deleteLegacyTree(backups, child, childRelative, bundled, result);
                } else {
                    removeLegacyFile(backups, child, childRelative, bundled, result);
                }
            }
        }
        dir.delete();
    }

    private static void removeLegacyFile(File backups, File file, String relative,
                                         java.util.Set<String> bundled, Result result) throws IOException {
        if (!bundled.contains(md5(file))) {
            backup(backups, file, "legacy/" + relative, result);
        }
        removeFile(file, result);
    }

    private static void removeFile(File file, Result result) throws IOException {
        if (!file.delete()) {
            throw new IOException("无法清理旧示例：" + file);
        }
        result.removed++;
    }

    private static void checkSamplePath(File file) throws IOException {
        if (!file.equals(file.getCanonicalFile())) {
            throw new IOException("示例路径无效，未继续同步：" + file);
        }
    }

    private static void syncDir(File backups, AssetLister lister, SampleRepository.AssetOpener opener,
                                String[] children, File dir, String relative, Map<String, String> state,
                                Map<String, String> next, Result result) throws IOException {
        ensureDirectory(dir);
        for (String child : children) {
            String childRelative = relative.isEmpty() ? child : relative + "/" + child;
            String childAsset = SAMPLE_ASSET + "/" + childRelative;
            String[] grandChildren = lister.list(childAsset);
            if (grandChildren == null) {
                throw new IOException("列不出内置示例目录：" + childAsset);
            }
            File target = new File(dir, child);
            checkSamplePath(target);
            if (grandChildren.length > 0) {
                syncDir(backups, lister, opener, grandChildren, target, childRelative, state, next, result);
            } else {
                byte[] data = SampleRepository.readBytes(opener, childAsset);
                String digest = md5(new ByteArrayInputStream(data));
                syncFile(backups, target, childRelative, data, digest, state.get(childRelative), result);
                next.put(childRelative, digest);
            }
        }
    }

    private static void syncFile(File backups, File target, String relative, byte[] bundled,
                                 String bundledMd5, String recorded, Result result) throws IOException {
        if (!target.isFile()) {
            write(target, bundled);
            result.created++;
            return;
        }
        String diskMd5 = md5(target);
        if (bundledMd5.equals(diskMd5)) {
            result.unchanged++;
            return;
        }
        if (!diskMd5.equals(recorded)) {
            // 首次同步，或磁盘那份和上次写下的内容不一样（用户改过）→ 先备份再覆盖
            backup(backups, target, relative, result);
        }
        write(target, bundled);
        result.updated++;
    }

    private static void ensureDirectory(File dir) throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) {
            throw new IOException("无法创建目录：" + dir);
        }
    }

    /** 只有新备份完整写入并关闭后才能替换或移除原件。同名旧备份保留。 */
    private static void backup(File backups, File file, String relative, Result result) throws IOException {
        File dest = new File(backups, relative);
        ensureDirectory(dest.getParentFile());
        for (int index = 1; !dest.createNewFile(); index++) {
            dest = new File(backups, relative + "." + index + ".bak");
        }
        try (InputStream in = new FileInputStream(file);
             FileOutputStream out = new FileOutputStream(dest)) {
            SampleFileWriter.copy(in, out);
            out.getFD().sync();
        } catch (IOException e) {
            dest.delete();
            throw new IOException("示例备份失败，保留原件：" + file, e);
        }
        result.backedUp++;
    }

    private static Map<String, String> readState(File file) throws IOException {
        Map<String, String> state = new HashMap<>();
        if (!file.isFile()) {
            return state;
        }
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                int tab = line.indexOf('\t');
                if (tab > 0) {
                    state.put(line.substring(0, tab), line.substring(tab + 1));
                }
            }
        }
        return state;
    }

    private static void writeState(File file, Map<String, String> state) throws IOException {
        StringBuilder builder = new StringBuilder();
        for (Map.Entry<String, String> entry : state.entrySet()) {
            builder.append(entry.getKey()).append('\t').append(entry.getValue()).append('\n');
        }
        write(file, builder.toString().getBytes(StandardCharsets.UTF_8));
    }

    @SuppressWarnings("deprecation")
    private static int versionCode(Context context) {
        try {
            PackageInfo info = context.getPackageManager()
                    .getPackageInfo(context.getPackageName(), 0);
            return info.versionCode;
        } catch (Exception e) {
            Log.w(TAG, "读不到 versionCode，跳过示例同步", e);
            return -1;
        }
    }

    private static String md5(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            return md5(in);
        }
    }

    private static String md5(InputStream in) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("MD5");
            byte[] buffer = new byte[32 * 1024];
            int count;
            while ((count = in.read(buffer)) != -1) {
                digest.update(buffer, 0, count);
            }
            byte[] hash = digest.digest();
            StringBuilder builder = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                builder.append(Character.forDigit((b >> 4) & 0xF, 16));
                builder.append(Character.forDigit(b & 0xF, 16));
            }
            return builder.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("无法计算示例摘要", e);
        }
    }

    private static void write(File file, byte[] data) throws IOException {
        SampleFileWriter.write(file, new ByteArrayInputStream(data), true);
    }
}
