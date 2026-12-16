// SPDX-License-Identifier: GPL-3.0-only
package com.jdkshen.aijspro.lite;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;

/** Single serial control channel. No network listener or shell command string. */
final class Helper implements Closeable {
    private final Process child;
    private final BufferedWriter input;
    private final BlockingQueue<String> replies = new ArrayBlockingQueue<>(8);
    private int serial;

    Helper(File root, String libDir) throws IOException { this(root, libDir, "helper.log"); }

    Helper(File root, String libDir, String logName) throws IOException {
        child = new ProcessBuilder(libDir + "/libvine_helper.so", "--rootless", "--base", root.getAbsolutePath())
                .directory(root).redirectError(new File(root, logName)).start();
        input = new BufferedWriter(new OutputStreamWriter(child.getOutputStream(), StandardCharsets.UTF_8));
        new Thread(() -> {
            try (BufferedReader out = new BufferedReader(new InputStreamReader(child.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = out.readLine()) != null) {
                    if (!line.startsWith("*\t") && !replies.offer(line)) break;
                }
            } catch (IOException ignored) {
            } finally { replies.offer(""); }
        }, "lite-replies").start();
        try {
            if (!call("hello").contains("engine=rootless\n")) throw new IOException("运行组件协议不匹配");
        } catch (IOException e) { close(); throw e; }
    }

    private void send(String id, String... args) throws IOException {
        for (String a : args) if (a.matches("(?s).*[\\r\\n\\t\\\\].*")) throw new IOException("非法控制参数");
        input.write(id);
        for (String a : args) { input.write('\t'); input.write(a); }
        input.write('\n');
        input.flush();
    }

    synchronized String call(String... args) throws IOException {
        String id = Integer.toString(++serial);
        send(id, args);
        String result;
        int timeout = "rmtree".equals(args[0]) ? 120000 : "stop".equals(args[0]) ? 16000 : "status".equals(args[0]) ? 14000 : 5000;
        // Give guest exec time to reap its child and return an explicit exit status.
        if ("exec".equals(args[0]) && args.length > 2)
            timeout = Math.max(timeout, Math.min(60000, Integer.parseInt(args[2])) + 2000);
        try { result = replies.poll(timeout, TimeUnit.MILLISECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new InterruptedIOException(); }
        if (result == null || !result.startsWith(id + "\t")) {
            close();
            throw new IOException(result == null ? "运行组件响应超时" : "运行组件连接中断");
        }
        String[] fields = result.split("\t", 3);
        String data = fields.length == 3 ? fields[2].replace("\\n", "\n").replace("\\t", "\t") : "";
        if (!"ok".equals(fields[1])) throw new IOException(data);
        return data;
    }

    synchronized void event(String id, String line) throws IOException { call("agent", id, "400", line); }

    @Override public synchronized void close() {
        try { input.close(); if (!child.waitFor(2, TimeUnit.SECONDS)) child.destroy(); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); child.destroy(); }
        catch (IOException e) { child.destroy(); }
    }
}
