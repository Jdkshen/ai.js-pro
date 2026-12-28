package com.jdkshen.aijspro.ffmpeg;

import android.content.Context;
import android.os.Looper;

import com.arthenica.ffmpegkit.FFmpegKit;
import com.arthenica.ffmpegkit.FFmpegKitConfig;
import com.arthenica.ffmpegkit.FFmpegSession;
import com.arthenica.ffmpegkit.LogRedirectionStrategy;
import com.arthenica.ffmpegkit.ReturnCode;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;

/** Loaded by the file component loader. The host does not link against FFmpeg. */
public final class Registry {
    private Registry() {}

    public static Object loadDefault(Context host, Context plugin, Object runtime, Object scope) {
        return new Registry();
    }

    public static String ping() { return "ffmpeg"; }
    public static String nativePing() { return FFmpegKitConfig.getFFmpegVersion(); }
    public String getAssetsScriptDir() { return "scripts"; }
    public String getVersion() { return "1.0.0"; }

    private static String[] arguments(String input) throws Exception {
        Object raw = new JSONTokener(input).nextValue();
        ArrayList<String> args = new ArrayList<>();
        if (raw instanceof String) {
            args.addAll(Arrays.asList(FFmpegKitConfig.parseArguments((String) raw)));
        } else if (raw instanceof JSONArray) {
            JSONArray values = (JSONArray) raw;
            for (int i = 0; i < values.length(); i++) {
                Object value = values.get(i);
                if (!(value instanceof String)) throw new IllegalArgumentException("需要字符串参数");
                args.add((String) value);
            }
        } else {
            throw new IllegalArgumentException("需要命令字符串或参数数组");
        }
        if (!args.isEmpty() && "ffmpeg".equals(args.get(0))) args.remove(0);
        if (args.isEmpty() || args.get(0).trim().isEmpty()) throw new IllegalArgumentException("FFmpeg 参数为空");
        if (!args.contains("-nostdin")) args.add(0, "-nostdin");
        if (!args.contains("-n") && !args.contains("-y")) args.add(0, "-n");
        return args.toArray(new String[0]);
    }

    public String execJson(String input) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw new IllegalStateException("请在脚本工作线程运行 FFmpeg，避免阻塞界面");
        }
        String[] args = arguments(input);
        CountDownLatch done = new CountDownLatch(1);
        FFmpegSession job = FFmpegSession.create(args, ignored -> done.countDown(), null, null,
                LogRedirectionStrategy.NEVER_PRINT_LOGS);
        FFmpegKitConfig.asyncFFmpegExecute(job);
        try {
            done.await();
        } catch (InterruptedException interrupted) {
            FFmpegKit.cancel(job.getSessionId());
            Thread.currentThread().interrupt();
            throw interrupted;
        }
        ReturnCode rc = job.getReturnCode();
        String out = job.getAllLogsAsString(1000);
        if (rc == null) throw new IllegalStateException("FFmpeg 执行失败 " + job.getFailStackTrace());
        int limit = 16384;
        return new JSONObject().put("code", rc.getValue())
                .put("cancelled", ReturnCode.isCancel(rc))
                .put("durationMs", job.getDuration())
                .put("truncated", out.length() > limit)
                .put("output", out.substring(Math.max(0, out.length() - limit))).toString();
    }
}
