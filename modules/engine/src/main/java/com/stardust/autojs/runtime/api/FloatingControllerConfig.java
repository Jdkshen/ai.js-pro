package com.stardust.autojs.runtime.api;

import com.stardust.autojs.execution.ExecutionConfig;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.Iterator;

/** A controller keeps a path and plain script options, never the caller's JS context. */
public final class FloatingControllerConfig {
    private FloatingControllerConfig() {}

    static File target(File cwd, String path, ExecutionConfig parent) {
        if (path == null || path.trim().isEmpty()) throw new IllegalArgumentException("请指定脚本路径");
        File resolved = resolve(cwd, path, parent);
        if (!resolved.isFile() || !resolved.canRead()) {
            throw new IllegalArgumentException("脚本不存在或不可读：" + resolved.getPath());
        }
        if (!resolved.getName().matches("(?i).+\\.(?:js|mjs)")) {
            throw new IllegalArgumentException("请选择 .js 或 .mjs 脚本：" + resolved.getName());
        }
        return resolved;
    }

    private static File resolve(File cwd, String path, ExecutionConfig parent) {
        File file = new File(path);
        if (!file.isAbsolute()) {
            if (cwd == null || !cwd.isAbsolute()) throw new IllegalArgumentException("没有脚本工作目录，请使用绝对路径");
            file = new File(cwd, path);
        }
        if (parent == null || parent.getOriginalProjectDir() == null || parent.getStagedProjectDir() == null) {
            return file.toPath().normalize().toFile();
        }
        try {
            // Resolve ../ against the original tree, not a neighbouring private staging directory.
            File staged = new File(parent.getStagedProjectDir()).getCanonicalFile();
            String root = staged.getPath();
            if (file.getPath().equals(root) || file.getPath().startsWith(root + File.separator)) {
                String suffix = file.equals(staged) ? "" : file.getPath().substring(root.length() + 1);
                return new File(parent.getOriginalProjectDir(), suffix).getCanonicalFile();
            }
            File canonical = file.getCanonicalFile();
            if (canonical.toPath().startsWith(staged.toPath())) {
                return new File(parent.getOriginalProjectDir(),
                        staged.toPath().relativize(canonical.toPath()).toString()).getCanonicalFile();
            }
            return file.toPath().normalize().toFile();
        } catch (IOException error) {
            throw new IllegalArgumentException("无法解析脚本路径：" + path, error);
        }
    }

    static void resolveOptions(ExecutionConfig config, File cwd, ExecutionConfig parent) {
        String[] paths = config.getPath().clone();
        for (int i = 0; i < paths.length; i++) paths[i] = resolve(cwd, paths[i], parent).getPath();
        config.setPath(paths);
        if (!config.getWorkingDirectory().isEmpty()) {
            config.setWorkingDirectory(resolve(cwd, config.getWorkingDirectory(), parent).getPath());
        } else if (paths.length > 0) config.setWorkingDirectory(paths[0]);
    }

    static String encode(ExecutionConfig config) {
        try {
            JSONObject args = new JSONObject();
            for (java.util.Map.Entry<String, Object> item : config.getArguments().entrySet()) {
                Object value = item.getValue();
                args.put(item.getKey(), value == null ? JSONObject.NULL : JSONObject.wrap(value));
            }
            JSONObject data = new JSONObject().put("delay", config.getDelay()).put("interval", config.getInterval())
                    .put("loopTimes", config.getLoopTimes()).put("cwd", config.getWorkingDirectory())
                    .put("path", new JSONArray(config.getPath())).put("args", args);
            String text = data.toString();
            if (text == null || text.length() > 65536) throw new IllegalArgumentException("悬浮控制条配置过大或不可序列化");
            return text;
        } catch (JSONException error) {
            throw new IllegalArgumentException("悬浮控制条参数需要可序列化的数据", error);
        }
    }

    static void readArguments(ExecutionConfig config, String json) {
        try {
            copyArguments(config, new JSONObject(json));
        } catch (JSONException error) {
            throw new IllegalArgumentException("arguments 需要 JSON 对象", error);
        }
    }

    private static void copyArguments(ExecutionConfig config, JSONObject args) throws JSONException {
        for (Iterator<String> keys = args.keys(); keys.hasNext();) {
            String key = keys.next();
            config.setArgument(key, args.isNull(key) ? null : args.get(key));
        }
    }

    private static String toStaging(ExecutionConfig config, String path) {
        String root = config.getOriginalProjectDir();
        if (root == null || config.getStagedProjectDir() == null) return path;
        if (path.equals(root) || path.startsWith(root + File.separator)) {
            return config.getStagedProjectDir() + path.substring(root.length());
        }
        return path;
    }

    public static void apply(ExecutionConfig config, String options) throws JSONException {
        if (options == null) return;
        JSONObject data = new JSONObject(options);
        config.setDelay(data.getLong("delay"));
        config.setInterval(data.getLong("interval"));
        config.setLoopTimes(data.getInt("loopTimes"));
        copyArguments(config, data.getJSONObject("args"));
        String cwd = data.getString("cwd");
        if (!cwd.isEmpty()) config.setWorkingDirectory(toStaging(config, cwd));
        JSONArray raw = data.getJSONArray("path");
        String[] paths = new String[raw.length()];
        for (int i = 0; i < paths.length; i++) paths[i] = toStaging(config, raw.getString(i));
        config.setPath(paths.length == 0 ? new String[]{config.getWorkingDirectory()} : paths);
    }
}
