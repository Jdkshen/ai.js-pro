package com.jdkshen.aijspro.flutterpoc;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.*;

public class PreviewWebProjectTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void boundedWindowsAndMetadataConflict() throws Exception {
        File file = temp.newFile("demo.log");
        try (RandomAccessFile data = new RandomAccessFile(file, "rw")) {
            data.setLength(128L * 1024 * 1024);
            data.seek(16383);
            data.write("🙂".getBytes(StandardCharsets.UTF_8));
        }
        PreviewWindow first = PreviewWindow.read(file, 0, false, "");
        PreviewWindow second = PreviewWindow.read(file, 16384, false, first.version);
        assertEquals(16387, first.bytes.length);
        assertEquals(16388, second.bytes.length);
        assertEquals(512, PreviewWindow.read(file, 512, true, first.version).bytes.length);
        assertEquals("🙂", new String(second.bytes, 0, 4, StandardCharsets.UTF_8));
        assertThrows(IOException.class, () -> PreviewWindow.read(file, 100, true, ""));
        assertThrows(IOException.class, () -> PreviewWindow.read(file, first.size, false, ""));
        Files.write(file.toPath(), new byte[0]);
        assertThrows(IOException.class, () -> PreviewWindow.read(file, 0, false, first.version));
        assertEquals(0, PreviewWindow.read(file, 0, false, "").bytes.length);
    }

    private File prepare(String name, String file, String url) throws Exception {
        File output = new File(temp.getRoot(), name);
        WebPanelProject.prepare(temp.getRoot(), output,
                new ByteArrayInputStream("class Demo{}".getBytes(StandardCharsets.UTF_8)),
                "demo.panel", "A & B", 2, file, url);
        return output;
    }

    @Test public void offlineOnlyTakesTheNamedHtml() throws Exception {
        File page = temp.newFile("仪表盘.html");
        temp.newFile("local.properties");
        temp.newFile("secret.txt");
        byte[] text = "<b>🙂</b>".getBytes(StandardCharsets.UTF_8);
        Files.write(page.toPath(), text);
        File project = prepare("offline", page.getName(), "");
        String manifest = new String(Files.readAllBytes(new File(project, "AndroidManifest.xml").toPath()), StandardCharsets.UTF_8);
        assertTrue(manifest.contains("A &amp; B"));
        assertFalse(manifest.contains("android.permission.INTERNET"));
        assertFalse(new File(project, "local.properties").exists());
        assertArrayEquals(new String[]{"index.html"}, new File(project, "assets").list());
        assertArrayEquals(text, Files.readAllBytes(new File(project, "assets/index.html").toPath()));
        assertThrows(IOException.class, () -> prepare("copy", "../仪表盘.html", ""));
        assertThrows(IOException.class, () -> prepare("both", page.getName(), "https://example.org"));
    }

    @Test public void urlModeRequiresHttpsAndNoCredentials() throws Exception {
        for (String url : new String[]{"file:///etc/hosts", "http://example.org", "https://me:key@example.org",
                "content://test/demo", "javascript:alert(1)", "https://example.org:65536"}) {
            assertThrows(IOException.class, () -> prepare("blocked", "", url));
        }
        File project = prepare("online", "", "https://example.org:8443/page");
        String manifest = new String(Files.readAllBytes(new File(project, "AndroidManifest.xml").toPath()), StandardCharsets.UTF_8);
        assertTrue(manifest.contains("android.permission.INTERNET"));
        assertArrayEquals(new String[]{"address.txt"}, new File(project, "assets").list());
    }
}
