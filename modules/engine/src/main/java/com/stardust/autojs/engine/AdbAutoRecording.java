package com.stardust.autojs.engine;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Preflight the complete recording before dispatching even the first ADB tap. */
public final class AdbAutoRecording {
    // InputEventToAutoFileRecorder v1 writes big-endian fields and dedicated
    // tags for the two touch axes and SYN_REPORT.
    private static final int MAGIC = 0x00B87B6D, VERSION = 1, HEADER_SIZE = 256;
    private static final int SLEEP = 0, EVENT = 1, SYNC = 2, X = 3, Y = 4;
    private static final int EV_KEY = 1, BTN_TOUCH = 0x14a;
    private static final int EV_ABS = 3, ABS_MT_SLOT = 0x2f, ABS_MT_TRACKING_ID = 0x39;
    private static final int MAX_BYTES = 64 * 1024, MAX_TAPS = 8, MAX_DURATION_MS = 10_000;
    private static final int MAX_HOLD_MS = 150, MIN_GAP_MS = 500;

    private AdbAutoRecording() {}

    public static final class Tap implements Serializable {
        private static final long serialVersionUID = 1L;
        public final int x, y;
        /** Wait before this tap, measured from the preceding release or file start. */
        public final int delayMs;

        private Tap(int x, int y, int delayMs) {
            this.x = x;
            this.y = y;
            this.delayMs = delayMs;
        }
    }

    public static List<Tap> read(File file, int width, int height) throws IOException {
        if (file == null || !file.isFile()) throw invalid("需要普通文件");
        long size = file.length();
        if (size < HEADER_SIZE || size > MAX_BYTES) throw invalid("文件缺少完整头部或超过 64 KiB");
        // Snapshot once. Neither a delayed start nor a repeated run should read
        // the path again after validation.
        byte[] data = new byte[(int) size];
        try (DataInputStream source = new DataInputStream(new FileInputStream(file))) {
            source.readFully(data);
            if (source.read() != -1) throw invalid("读取时文件大小发生变化");
        } catch (EOFException e) {
            throw invalid("读取时文件被截断");
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data))) {
            if (in.readInt() != MAGIC || in.readInt() != VERSION) throw invalid("仅支持 v1 录制文件");
            if (width <= 0 || height <= 0 || in.readInt() != width || in.readInt() != height)
                throw invalid("录制尺寸必须与当前屏幕完全一致");
            for (int i = 16; i < HEADER_SIZE; i++) {
                if (in.readUnsignedByte() != 0) throw invalid("头部包含未知扩展");
            }
            List<Tap> taps = new ArrayList<>();
            int elapsed = 0;
            // available() is exact for this in-memory stream. A frame ending
            // mid-payload or before its final SYNC is always a hard failure.
            while (in.available() > 0) {
                if (taps.size() == MAX_TAPS) throw invalid("最多支持 8 次短点");
                int tag = in.readUnsignedByte();
                int delay = 0;
                if (tag == SLEEP) {
                    delay = readDelay(in);
                    tag = in.readUnsignedByte();
                }
                if (!taps.isEmpty() && delay < MIN_GAP_MS) throw invalid("连续短点间隔必须至少 500 毫秒");
                Frame down = frame(in, tag, true);
                if (down.x < 0 || down.x >= width || down.y < 0 || down.y >= height)
                    throw invalid("缺少完整坐标或坐标超出屏幕");
                if (in.readUnsignedByte() != SLEEP) throw invalid("缺少按压时长或存在移动");
                int hold = readDelay(in);
                if (hold > MAX_HOLD_MS) throw invalid("仅支持 1 至 150 毫秒的短点");
                elapsed += delay + hold;
                if (elapsed > MAX_DURATION_MS) throw invalid("录制时长超过 10 秒");
                Frame up = frame(in, in.readUnsignedByte(), false);
                if (down.tracking != up.tracking || down.button != up.button)
                    throw invalid("按下与抬起标记不对应");
                taps.add(new Tap(down.x, down.y, delay));
            }
            if (taps.isEmpty()) throw invalid("录制文件没有短点");
            return Collections.unmodifiableList(taps);
        } catch (EOFException e) {
            throw invalid("录制数据不完整");
        }
    }

    private static int readDelay(DataInputStream in) throws IOException {
        int millis = in.readInt();
        if (millis <= 0 || millis > MAX_DURATION_MS) throw invalid("等待时长无效或超过 10 秒");
        return millis;
    }

    private static final class Frame {
        int x = -1, y = -1;
        boolean tracking, button, slot;
    }

    // Exactly one down and one up frame per tap. Never infer a missing contact,
    // interpolate a path or silently discard an unrecognized kernel event.
    private static Frame frame(DataInputStream in, int tag, boolean down) throws IOException {
        Frame f = new Frame();
        while (tag != SYNC) {
            if (tag == X || tag == Y) {
                int value = in.readInt();
                if (!down || value < 0 || (tag == X ? f.x : f.y) != -1)
                    throw invalid("坐标无效、重复或发生移动");
                if (tag == X) f.x = value;
                else f.y = value;
            } else if (tag == EVENT) {
                int type = in.readUnsignedShort();
                int code = in.readUnsignedShort();
                int value = in.readInt();
                if (type == EV_ABS && code == ABS_MT_SLOT && value == 0 && !f.slot) {
                    f.slot = true;
                } else if (type == EV_ABS && code == ABS_MT_TRACKING_ID && !f.tracking
                        && (down ? value >= 0 && value <= 65535 : value == -1)) {
                    f.tracking = true;
                } else if (type == EV_KEY && code == BTN_TOUCH && !f.button && value == (down ? 1 : 0)) {
                    f.button = true;
                } else {
                    throw invalid("多指、非触摸或未知输入事件");
                }
            } else {
                throw invalid("未知记录类型或帧内等待");
            }
            tag = in.readUnsignedByte();
        }
        if (!f.tracking && !f.button) throw invalid("缺少明确的触摸标记");
        return f;
    }

    private static IOException invalid(String reason) {
        return new IOException(".auto ADB 单指回放拒绝：" + reason);
    }
}
