package com.jdkshen.aijspro.flutterpoc;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

/** Text windows include one preceding byte and up to three trailing bytes for UTF-8/CRLF. */
final class PreviewWindow {
    final long size;
    final String version;
    final byte[] bytes;

    private PreviewWindow(long size, String version, byte[] bytes) {
        this.size = size;
        this.version = version;
        this.bytes = bytes;
    }

    static PreviewWindow read(File file, long offset, boolean hex, String expected) throws IOException {
        if (!file.isFile()) throw new IOException("文件不存在或无法读取");
        long size = file.length();
        long modified = file.lastModified();
        String version = size + ":" + modified;
        if (!expected.isEmpty() && !expected.equals(version)) throw new IOException("文件已变化，请重新预览");
        int step = hex ? 512 : 16384;
        if (offset < 0 || offset % step != 0 || (offset > 0 && offset >= size)) {
            throw new IOException("页码超出文件范围");
        }
        int prefix = !hex && offset > 0 ? 1 : 0;
        int count = (int) Math.min(step + (hex ? 0 : 3), size - offset) + prefix;
        byte[] buffer = new byte[count];
        try (RandomAccessFile input = new RandomAccessFile(file, "r")) {
            input.seek(offset - prefix);
            input.readFully(buffer);
        }
        if (file.length() != size || file.lastModified() != modified) {
            throw new IOException("读取时文件已变化，请重新预览");
        }
        return new PreviewWindow(size, version, buffer);
    }
}
