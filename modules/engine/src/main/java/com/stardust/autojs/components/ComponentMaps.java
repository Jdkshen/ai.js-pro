package com.stardust.autojs.components;

import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * {@code /proc/self/maps} 的**只读**取证：判断「某个组件版本的 .so 是否已被本进程映射」。
 *
 * <p>为什么需要它：已 {@code System.load} 的 .so 不能卸载（Android 无 dlclose 公开 API），
 * 且同一个 .so 不能被两个 classloader 各开一份（真机原文
 * {@code libpoc.so already opened by ClassLoader …can't open in …}）。所以升级之后本进程里
 * 旧版本的库仍在映射 ⇒ 必须<b>点名要求重启</b>，绝不能静默用旧库。
 *
 * <p>先例：{@code Node24Libraries.java:95-97}（读 maps）、{@code :19-24}（「旧库已加载」直接抛）。
 * 这里把判据做成可注入的纯函数（{@link Source}），于是「重启判定」可以在 JVM 上用假 maps 文本跑用例
 * （Android 上才有真 {@code /proc/self/maps}）。
 *
 * <p><b>边界（照实）</b>：maps 只能看**本进程**；App 内没有可靠 API 读别的进程的 maps ⇒
 * 跨进程「还有别人映射着旧库」判不出来（方案 §8-8 同口径）。
 */
public final class ComponentMaps {

    /** maps 文本来源；默认是 {@code /proc/self/maps}，用例里可换成假文本。 */
    public interface Source {
        String read();
    }

    private ComponentMaps() { }

    /** 真实来源：读 {@code /proc/self/maps}；读不到返回空串（不抛，调用方按「查不到」处理）。 */
    public static Source procSelf() {
        return new Source() {
            @Override
            public String read() {
                return readProcSelfMaps();
            }
        };
    }

    /** 读 {@code /proc/self/maps} 全文；失败返回空串（并把原因记在日志里，由调用方决定）。 */
    public static String readProcSelfMaps() {
        InputStream input = null;
        try {
            input = new FileInputStream("/proc/self/maps");
            ByteArrayOutputStream output = new ByteArrayOutputStream(64 * 1024);
            byte[] buffer = new byte[16 * 1024];
            int read;
            while ((read = input.read(buffer)) > 0) {
                output.write(buffer, 0, read);
            }
            return new String(output.toByteArray(), "UTF-8");
        } catch (IOException error) {
            return "";
        } catch (RuntimeException error) {
            return "";
        } finally {
            if (input != null) {
                try {
                    input.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    /** 取一段 maps 文本（null → 空串），供纯函数使用。 */
    public static String text(Source source) {
        if (source == null) {
            return "";
        }
        try {
            String value = source.read();
            return value == null ? "" : value;
        } catch (RuntimeException error) {
            return "";
        }
    }

    /** 按行切（去掉空行）。 */
    public static List<String> lines(String mapsText) {
        List<String> lines = new ArrayList<String>();
        if (mapsText == null || mapsText.isEmpty()) {
            return lines;
        }
        String[] raw = mapsText.split("\n");
        for (String line : raw) {
            if (!line.isEmpty()) {
                lines.add(line);
            }
        }
        return lines;
    }

    /**
     * maps 里落在这个目录（含子目录）下的映射路径。
     *
     * <p>用 {@code dirAbs + "/"} 做包含判定：{@code …/1.0.0/lib} 不会误命中 {@code …/1.0.01/lib}
     * （前者后面必须紧跟 '/'）。
     */
    public static List<String> pathsUnder(String mapsText, String dirAbs) {
        List<String> hits = new ArrayList<String>();
        if (mapsText == null || mapsText.isEmpty() || dirAbs == null || dirAbs.isEmpty()) {
            return hits;
        }
        String dir = normalize(dirAbs);
        String needle = dir.endsWith("/") ? dir : dir + "/";
        for (String line : lines(mapsText)) {
            if (normalize(line).indexOf(needle) < 0) {
                continue;
            }
            String path = mappedPath(line);
            hits.add(path == null ? line.trim() : path);
        }
        return hits;
    }

    /**
     * 路径分隔符统一成 {@code /}。
     *
     * <p>Android 上 maps 永远是 {@code /}，所以这一步对真机是零行为变化；它的作用是让本包能在
     * Windows 上的离线用例里用同一套判定（Windows 的 {@code File.getAbsolutePath()} 是 {@code \}）。
     */
    static String normalize(String path) {
        return path == null ? "" : path.replace('\\', '/');
    }

    public static boolean anyPathUnder(String mapsText, String dirAbs) {
        return !pathsUnder(mapsText, dirAbs).isEmpty();
    }

    public static int countUnder(String mapsText, String dirAbs) {
        return pathsUnder(mapsText, dirAbs).size();
    }

    /**
     * 「另一个版本目录仍被映射」的路径列表：落在 {@code idDirAbs} 下、但<b>不在</b>
     * {@code keepVersionDirAbs} 下。
     *
     * <p>语义 = 本进程已经加载过该组件的别的版本（或垃圾桶目录里的库）⇒ 换版本必须重启。
     * 同版本仍然映射是正常现象（说明这个版本已经在用），不算 foreign。
     */
    public static List<String> foreignVersionPaths(String mapsText, String idDirAbs, String keepVersionDirAbs) {
        List<String> paths = pathsUnder(mapsText, idDirAbs);
        if (paths.isEmpty()) {
            return paths;
        }
        List<String> foreign = new ArrayList<String>();
        String keep = normalize(keepVersionDirAbs);
        if (!keep.isEmpty() && !keep.endsWith("/")) {
            keep = keep + "/";
        }
        for (String path : paths) {
            if (!keep.isEmpty() && normalize(path).startsWith(keep)) {
                continue;
            }
            foreign.add(path);
        }
        return foreign;
    }

    /** maps 行尾的映射路径（形如 {@code … 7f00-7f10 r-xp 00000000 fd:00 123 /data/…/libx.so}）。 */
    public static String mappedPath(String line) {
        if (line == null) {
            return null;
        }
        String last = null;
        int index = line.length() - 1;
        while (index >= 0) {
            while (index >= 0 && Character.isWhitespace(line.charAt(index))) {
                index--;
            }
            int end = index + 1;
            while (index >= 0 && !Character.isWhitespace(line.charAt(index))) {
                index--;
            }
            int start = index + 1;
            if (end > start) {
                String token = line.substring(start, end);
                if (token.charAt(0) == '/') {
                    last = token;
                    break;
                }
            }
            if (start == 0) {
                break;
            }
        }
        return last;
    }

    /** 只读快照（一次读、多次判定；避免同一路径读多遍 maps）。 */
    public static final class Snapshot {
        private final String text;

        public Snapshot(String text) {
            this.text = text == null ? "" : text;
        }

        public static Snapshot capture() {
            return new Snapshot(readProcSelfMaps());
        }

        public String text() {
            return text;
        }

        public boolean available() {
            return !text.isEmpty();
        }

        public List<String> pathsUnder(String dirAbs) {
            return ComponentMaps.pathsUnder(text, dirAbs);
        }

        public List<String> foreignVersionPaths(String idDirAbs, String keepVersionDirAbs) {
            return ComponentMaps.foreignVersionPaths(text, idDirAbs, keepVersionDirAbs);
        }

        public List<String> allPaths() {
            List<String> paths = new ArrayList<String>();
            for (String line : lines(text)) {
                String path = mappedPath(line);
                if (path != null) {
                    paths.add(path);
                }
            }
            return Collections.unmodifiableList(paths);
        }
    }
}
