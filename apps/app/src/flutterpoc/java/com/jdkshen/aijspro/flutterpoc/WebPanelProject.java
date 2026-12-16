package com.jdkshen.aijspro.flutterpoc;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;

/** Build an isolated Android Java project. Never compile source, libraries,
 * local.properties, Gradle files or sibling assets from the caller's directory. */
final class WebPanelProject {
    static void prepare(File source, File destination, InputStream template, String packageName,
                        String label, int version, String file, String url) throws IOException {
        if (!packageName.matches("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+")
                || packageName.length() > 180 || version < 1 || version > 2100000000) {
            throw new IOException("请检查网页应用的包名和版本号");
        }
        if (label.trim().isEmpty() || label.length() > 64 || label.matches(".*[\\p{Cntrl}@?\\\\].*")
                || label.indexOf('\n') >= 0 || label.indexOf('\r') >= 0) {
            throw new IOException("应用名称须为 1–64 个字符，不含控制符、@、? 或反斜线");
        }
        if (file.isEmpty() == url.isEmpty()) throw new IOException("请选择单个 HTML 文件或 HTTPS 地址");
        boolean online = file.isEmpty();
        if (online) {
            URI address;
            try {
                address = URI.create(url);
            } catch (IllegalArgumentException invalid) {
                throw new IOException("网页地址格式有误");
            }
            if (!"https".equalsIgnoreCase(address.getScheme()) || address.getHost() == null
                    || address.getUserInfo() != null || address.getPort() > 65535
                    || address.getPort() == 0 || url.length() > 4096) {
                throw new IOException("请使用不含用户名和密码的 HTTPS 地址");
            }
        }

        File src = new File(destination, "src");
        File assets = new File(destination, "assets");
        if (destination.exists() || !src.mkdirs() || !assets.mkdir()) {
            throw new IOException("无法创建独立网页编译目录");
        }
        if (online) {
            write(new File(assets, "address.txt"), url);
        } else {
            File input = new File(source, file).getCanonicalFile();
            if (!file.matches("(?i)[^/\\\\]+\\.html?") || !source.getCanonicalFile().equals(input.getParentFile())
                    || !input.getName().equals(file) || !input.isFile()) {
                throw new IOException("请选择当前文件夹中的 HTML 文件");
            }
            try (InputStream bytes = new FileInputStream(input)) {
                copy(bytes, new File(assets, "index.html"));
            }
        }
        copy(template, new File(src, "WebPanelActivity.java"));
        String xmlLabel = label.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
        write(new File(destination, "AndroidManifest.xml"),
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\" package=\"" + packageName
                + "\" android:versionCode=\"" + version + "\" android:versionName=\"1.0." + version + "\">"
                + "<uses-sdk android:minSdkVersion=\"26\" android:targetSdkVersion=\"35\"/>"
                + (online ? "<uses-permission android:name=\"android.permission.INTERNET\"/>" : "")
                + "<application android:label=\"" + xmlLabel + "\" android:allowBackup=\"false\""
                + " android:usesCleartextTraffic=\"false\" android:theme=\"@android:style/Theme.Material.Light.NoActionBar\">"
                + "<activity android:name=\"app.webpanel.WebPanelActivity\" android:exported=\"true\">"
                + "<intent-filter><action android:name=\"android.intent.action.MAIN\"/>"
                + "<category android:name=\"android.intent.category.LAUNCHER\"/></intent-filter>"
                + "</activity></application></manifest>");
    }

    private static void write(File file, String text) throws IOException {
        try (FileOutputStream output = new FileOutputStream(file)) {
            output.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static void copy(InputStream input, File file) throws IOException {
        try (FileOutputStream output = new FileOutputStream(file)) {
            byte[] buffer = new byte[16384];
            int count, size = 0;
            while ((count = input.read(buffer)) >= 0) {
                size += count;
                if (size > 4 * 1024 * 1024) throw new IOException("单个 HTML 文件不能超过 4 MiB");
                output.write(buffer, 0, count);
            }
            if (size == 0) throw new IOException("网页打包所需文件为空");
        }
    }
}
