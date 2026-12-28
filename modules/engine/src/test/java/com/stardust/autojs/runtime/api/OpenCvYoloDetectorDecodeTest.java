package com.stardust.autojs.runtime.api;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.util.Arrays;

/**
 * {@link OpenCvYoloDetector} 的端到端输出解码：纯数据逻辑，不需要 OpenCV native（可在 JVM 单测跑）。
 *
 * 覆盖 2026-09-22 新增的 Pose 支持：
 *   · 检测（cols=6）与姿态（cols=6+3K）两种行宽的打包格式 v2；
 *   · letterbox 反映射（去 pad → 除以 scale → clamp）；
 *   · detectRgba 的 region 平移（跨 stride，含关键点；v1 旧数组不误判）。
 */
public class OpenCvYoloDetectorDecodeTest {

    @Test public void ownedNetReleasesOnlyOnceEvenAfterFinalization() throws Exception {
        // Lock the single-owner factory signature to the bundled OpenCV AAR.
        assertEquals(long.class, org.opencv.dnn.Dnn.class
                .getDeclaredMethod("readNetFromONNX_0", String.class, int.class).getReturnType());
        final int[] releases = {0};
        OpenCvYoloDetector.OwnedNet net = new OpenCvYoloDetector.OwnedNet(1) {
            @Override void releaseNative() { releases[0]++; }
        };
        net.close();
        net.close();
        net.finalize();
        assertEquals(1, releases[0]);
    }

    @Test
    public void detectRowsPackWithStrideSix() {
        // rows=2：第一条过阈值、第二条 0.10 < 0.25 被过滤
        float[] raw = {
                100, 50, 200, 150, 0.90f, 0,
                10, 10, 20, 20, 0.10f, 3
        };
        float[] packed = OpenCvYoloDetector.decode(raw, 2, 6, 1000, 1000,
                1f, 0, 0, 0.25f, 1.5f, 2.5f);
        assertEquals(3 + 6, packed.length);
        assertEquals(1.5f, packed[0], 0f);
        assertEquals(2.5f, packed[1], 0f);
        assertEquals(6f, packed[2], 0f);
        assertEquals(100f, packed[3], 0f);
        assertEquals(0.90f, packed[7], 0f);
        assertEquals(0f, packed[8], 0f);
    }

    @Test
    public void poseRowsCarryKeypointsWithStrideFiftySeven() {
        // cols = 6 + 3*17 = 57（YOLO26n-pose @COCO）；只填前两个关键点，其余为零
        float[] row = new float[57];
        row[0] = 10; row[1] = 20; row[2] = 110; row[3] = 220; row[4] = 0.8f; row[5] = 0;
        row[6] = 30; row[7] = 40; row[8] = 0.7f;     // kpt1
        row[9] = 50; row[10] = 60; row[11] = 0.6f;   // kpt2
        float[] packed = OpenCvYoloDetector.decode(row, 1, 57, 1000, 1000,
                1f, 0, 0, 0.25f, 1f, 2f);
        assertEquals(3 + 57, packed.length);
        assertEquals(57f, packed[2], 0f);
        assertEquals(10f, packed[3], 0f);
        assertEquals(30f, packed[3 + 6], 0f);
        assertEquals(40f, packed[3 + 7], 0f);
        assertEquals(0.7f, packed[3 + 8], 0f);
        assertEquals(50f, packed[3 + 9], 0f);
        // 最后一个关键点的槽位（k=17 的第 3 个分量）存在且为零
        assertEquals(0f, packed[3 + 6 + 16 * 3 + 2], 0f);
    }

    @Test
    public void letterboxMappingUnpadsAndRescales() {
        // scale=0.5、pad=(40,30)：模型坐标 100 → (100-40)/0.5 = 120
        float[] raw = {100, 130, 200, 230, 0.9f, 7, 60, 130, 0.5f, 0, 0, 0};   // cols=6+3*2
        float[] packed = OpenCvYoloDetector.decode(raw, 1, 12, 500, 400,
                0.5f, 40, 30, 0.25f, 0f, 0f);
        assertEquals(3 + 12, packed.length);
        assertEquals(120f, packed[3], 0f);
        assertEquals(200f, packed[4], 0f);
        assertEquals(320f, packed[5], 0f);
        assertEquals(400f, packed[6], 0f);
        assertEquals(40f, packed[3 + 6], 0f);     // (60-40)/0.5
        assertEquals(200f, packed[3 + 7], 0f);    // (130-30)/0.5
        assertEquals(0.5f, packed[3 + 8], 0f);    // 关键点置信度原样
    }

    @Test
    public void regionShiftMovesBoxesAndKeypointsV2() {
        float[] row = new float[12];
        row[0] = 1; row[1] = 2; row[2] = 3; row[3] = 4; row[4] = 0.9f; row[5] = 0;
        row[6] = 5; row[7] = 6; row[8] = 0.5f;
        row[9] = 7; row[10] = 8; row[11] = 0.4f;
        float[] packed = OpenCvYoloDetector.decode(row, 1, 12, 100, 100, 1f, 0, 0, 0.25f, 0f, 0f);
        OpenCvYoloDetector.shiftToRegion(packed, 1000, 2000);
        assertEquals(1001f, packed[3], 0f);
        assertEquals(2002f, packed[4], 0f);
        assertEquals(1003f, packed[5], 0f);
        assertEquals(2004f, packed[6], 0f);
        assertEquals(1005f, packed[3 + 6], 0f);    // 关键点 x 也要平移
        assertEquals(2006f, packed[3 + 7], 0f);
        assertEquals(1007f, packed[3 + 9], 0f);
        assertEquals(2008f, packed[3 + 10], 0f);
        assertEquals(0.5f, packed[3 + 8], 0f);     // 置信度不动
    }

    @Test
    public void regionShiftSupportsLegacyStrideSix() {
        // v1：头只有两个字段；packed[2] 是首个 x1（=10，也可能落在 6..306），不能被当成行宽
        float[] packed = {1f, 2f, 10, 20, 30, 40, 0.9f, 0};
        OpenCvYoloDetector.shiftToRegion(packed, 5, 7);
        assertEquals(15f, packed[2], 0f);
        assertEquals(27f, packed[3], 0f);
        assertEquals(35f, packed[4], 0f);
        assertEquals(47f, packed[5], 0f);
    }

    // ---- FW-03：从原始输出形状和数据进入生产解码路径，覆盖行优先/转置两种布局 ----

    @Test
    public void outputShapeKeepsRowsColsAndSourceLayout() {
        assertLayout(new int[]{1, 300, 6}, 300, 6, false);
        assertLayout(new int[]{1, 6, 300}, 300, 6, true);
        assertLayout(new int[]{1, 300, 57}, 300, 57, false);
        assertLayout(new int[]{1, 57, 300}, 300, 57, true);
        assertLayout(new int[]{300, 6}, 300, 6, false);
        assertLayout(new int[]{6, 300}, 300, 6, true);
        assertLayout(new int[]{300, 57}, 300, 57, false);
        assertLayout(new int[]{57, 300}, 300, 57, true);
        // 两侧都不是 300 且都像列宽：沿用「小的一侧是列宽」；等维时按常规行优先。
        assertLayout(new int[]{1, 6, 57}, 57, 6, true);
        assertLayout(new int[]{1, 57, 6}, 57, 6, false);
        assertLayout(new int[]{300, 300}, 300, 300, false);
        assertLayout(new int[]{1, 300, 300}, 300, 300, false);
    }

    private static void assertLayout(int[] dims, int rows, int cols, boolean channelsFirst) {
        long total = product(dims);
        OpenCvYoloDetector.OutputLayout layout = OpenCvYoloDetector.resolveOutputShape(dims, total);
        String label = Arrays.toString(dims);
        assertEquals(label + " rows", rows, layout.rows);
        assertEquals(label + " cols", cols, layout.cols);
        assertEquals(label + " channelsFirst", channelsFirst, layout.channelsFirst);
    }

    @Test
    public void transposedDetectionDecodesBothLayouts() {
        float[] logical = detectionRows();
        float[] expected = OpenCvYoloDetector.decode(logical, ROWS, DETECT_COLS, 320, 320,
                1f, 0, 0, CONFIDENCE, 1.25f, 2.75f);
        float[] transposed = channelsFirstRaw(logical, ROWS, DETECT_COLS);

        for (int[] dims : new int[][]{{1, 300, 6}, {300, 6}}) {
            assertPackedBodyEquals("常规布局 " + Arrays.toString(dims), expected,
                    OpenCvYoloDetector.decodeOutput(logical, dims, 320, 320, 1f, 0, 0,
                            CONFIDENCE, 1.25f, 2.75f));
        }
        for (int[] dims : new int[][]{{1, 6, 300}, {6, 300}}) {
            assertPackedBodyEquals("转置布局 " + Arrays.toString(dims), expected,
                    OpenCvYoloDetector.decodeOutput(transposed, dims, 320, 320, 1f, 0, 0,
                            CONFIDENCE, 1.25f, 2.75f));
        }

        float[] packed = OpenCvYoloDetector.decodeOutput(transposed, new int[]{1, 6, 300},
                320, 320, 1f, 0, 0, CONFIDENCE, 1.25f, 2.75f);
        assertEquals(3 + 2 * 6, packed.length);
        assertEquals(1.25f, packed[0], 0f);
        assertEquals(2.75f, packed[1], 0f);
        assertEquals(6f, packed[2], 0f);
        assertArrayEquals(new float[]{10, 15, 28, 40, 0.96f, 1},
                Arrays.copyOfRange(packed, 3, 9), 0f);
        assertArrayEquals(new float[]{50, 44, 99, 100, 0.97f, 2},
                Arrays.copyOfRange(packed, 9, 15), 0f);
    }

    @Test
    public void transposedPoseDecodesKeypointsInBothLayouts() {
        float[] logical = poseRows();
        float[] expected = OpenCvYoloDetector.decode(logical, ROWS, POSE_COLS, 320, 320,
                1f, 0, 0, CONFIDENCE, 1.25f, 2.75f);
        float[] transposed = channelsFirstRaw(logical, ROWS, POSE_COLS);

        for (int[] dims : new int[][]{{1, 300, 57}, {300, 57}}) {
            assertPackedBodyEquals("常规姿态布局 " + Arrays.toString(dims), expected,
                    OpenCvYoloDetector.decodeOutput(logical, dims, 320, 320, 1f, 0, 0,
                            CONFIDENCE, 1.25f, 2.75f));
        }
        for (int[] dims : new int[][]{{1, 57, 300}, {57, 300}}) {
            assertPackedBodyEquals("转置姿态布局 " + Arrays.toString(dims), expected,
                    OpenCvYoloDetector.decodeOutput(transposed, dims, 320, 320, 1f, 0, 0,
                            CONFIDENCE, 1.25f, 2.75f));
        }

        float[] packed = OpenCvYoloDetector.decodeOutput(transposed, new int[]{1, 57, 300},
                320, 320, 1f, 0, 0, CONFIDENCE, 1.25f, 2.75f);
        assertEquals(3 + 2 * 57, packed.length);
        assertEquals(57f, packed[2], 0f);
        int row0 = 3;
        int row1 = 3 + POSE_COLS;
        assertArrayEquals(new float[]{10, 15, 28, 40, 0.96f, 1},
                Arrays.copyOfRange(packed, row0, row0 + 6), 0f);
        assertArrayEquals(new float[]{50, 44, 99, 100, 0.97f, 2},
                Arrays.copyOfRange(packed, row1, row1 + 6), 0f);
        assertArrayEquals(new float[]{29, 31, 0.91f},
                Arrays.copyOfRange(packed, row0 + 6, row0 + 9), 0f);
        assertArrayEquals(new float[]{33, 37, 0.88f},
                Arrays.copyOfRange(packed, row0 + 9, row0 + 12), 0f);
        assertArrayEquals(new float[]{250, 260, 0.61f},
                Arrays.copyOfRange(packed, row0 + 6 + 16 * 3, row0 + 9 + 16 * 3), 0f);
        assertArrayEquals(new float[]{55, 66, 0.77f},
                Arrays.copyOfRange(packed, row1 + 6, row1 + 9), 0f);
        assertArrayEquals(new float[]{270, 280, 0.55f},
                Arrays.copyOfRange(packed, row1 + 6 + 16 * 3, row1 + 9 + 16 * 3), 0f);
        // 两个非零且位置不同的关键点，避免全零样本掩盖顺序错误。
        assertTrue(packed[row0 + 6] > 0f && packed[row0 + 9] > 0f);
        assertTrue(packed[row0 + 6] != packed[row0 + 9]);
        assertTrue(packed[row0 + 7] != packed[row0 + 10]);
        assertTrue(packed[row1 + 6] != packed[row0 + 6]);
    }

    @Test
    public void transposedOutputAppliesConfidenceFilterAndCanBeEmpty() {
        float[] logical = detectionRows();
        logical[6 + 4] = 0.10f;      // 第二行低于阈值
        float[] transposed = channelsFirstRaw(logical, ROWS, DETECT_COLS);

        float[] filtered = OpenCvYoloDetector.decodeOutput(transposed, new int[]{1, 6, 300},
                320, 320, 1f, 0, 0, CONFIDENCE, 0f, 0f);
        assertEquals(3 + 6, filtered.length);
        assertArrayEquals(new float[]{10, 15, 28, 40, 0.96f, 1},
                Arrays.copyOfRange(filtered, 3, 9), 0f);

        float[] none = OpenCvYoloDetector.decodeOutput(transposed, new int[]{1, 6, 300},
                320, 320, 1f, 0, 0, 0.99f, 3f, 4f);
        assertEquals(3, none.length);
        assertEquals(3f, none[0], 0f);
        assertEquals(4f, none[1], 0f);
        assertEquals(6f, none[2], 0f);

        float[] zeros = OpenCvYoloDetector.decodeOutput(new float[ROWS * DETECT_COLS],
                new int[]{1, 6, 300}, 320, 320, 1f, 0, 0, CONFIDENCE, 0f, 0f);
        assertEquals(3, zeros.length);
        assertEquals(6f, zeros[2], 0f);
    }

    @Test
    public void transposedOutputUnpadsAndRescales() {
        float[] logical = new float[ROWS * 12];
        logical[0] = 100; logical[1] = 130; logical[2] = 200; logical[3] = 230;
        logical[4] = 0.9f; logical[5] = 7;
        logical[6] = 60; logical[7] = 130; logical[8] = 0.5f;
        logical[9] = 120; logical[10] = 180; logical[11] = 0.4f;
        float[] transposed = channelsFirstRaw(logical, ROWS, 12);
        float[] packed = OpenCvYoloDetector.decodeOutput(transposed, new int[]{1, 12, 300},
                500, 400, 0.5f, 40, 30, 0.25f, 1f, 2f);
        assertEquals(3 + 12, packed.length);
        assertArrayEquals(new float[]{120, 200, 320, 400, 0.9f, 7,
                        40, 200, 0.5f, 160, 300, 0.4f},
                Arrays.copyOfRange(packed, 3, 15), 0f);
        assertPackedBodyEquals("letterbox 还原同常规布局",
                OpenCvYoloDetector.decode(logical, ROWS, 12, 500, 400, 0.5f, 40, 30,
                        0.25f, 1f, 2f), packed);
    }

    @Test
    public void transposedRegionShiftAppliesOffsetOnce() {
        float[] logical = poseRows();
        float[] canonical = OpenCvYoloDetector.decode(logical, ROWS, POSE_COLS, 320, 320,
                1f, 0, 0, CONFIDENCE, 0f, 0f);
        float[] transposed = OpenCvYoloDetector.decodeOutput(
                channelsFirstRaw(logical, ROWS, POSE_COLS), new int[]{1, 57, 300},
                320, 320, 1f, 0, 0, CONFIDENCE, 0f, 0f);
        OpenCvYoloDetector.shiftToRegion(canonical, 1000, 2000);
        OpenCvYoloDetector.shiftToRegion(transposed, 1000, 2000);
        assertPackedBodyEquals("区域平移应作用于框与关键点", canonical, transposed);
        assertEquals(1010f, transposed[3], 0f);            // 10 + 1000，只加一次
        assertEquals(2015f, transposed[4], 0f);            // 15 + 2000
        assertEquals(1029f, transposed[3 + 6], 0f);        // 关键点 x
        assertEquals(2031f, transposed[3 + 7], 0f);        // 关键点 y
        assertEquals(0.91f, transposed[3 + 8], 0f);        // 置信度不动
        assertEquals(1250f, transposed[3 + 6 + 16 * 3], 0f);
        assertEquals(2260f, transposed[3 + 7 + 16 * 3], 0f);
    }

    @Test
    public void invalidOutputShapesAreRejected() {
        int[][] invalidDims = {
                {2, 300, 6}, {1, 4, 8400}, {1, 8400, 6}, {1, 5, 7},
                {300}, {1, 1, 300, 6}, {1, 0, 6}, {1, 300, 0}, {0, 0}
        };
        for (int[] dims : invalidDims) {
            try {
                OpenCvYoloDetector.resolveOutputShape(dims, product(dims));
                fail("应拒绝非法形状 " + Arrays.toString(dims));
            } catch (IllegalStateException expected) {
                // expected
            }
        }
        try {
            OpenCvYoloDetector.resolveOutputShape(new int[]{1, 300, 6}, 1799);
            fail("总元素数与形状不符应被拒绝");
        } catch (IllegalStateException expected) {
            // expected
        }
        try {
            OpenCvYoloDetector.decodeOutput(new float[1799], new int[]{1, 300, 6},
                    320, 320, 1f, 0, 0, CONFIDENCE, 0f, 0f);
            fail("raw 长度与形状不符应被拒绝");
        } catch (IllegalStateException expected) {
            // expected
        }
        try {
            OpenCvYoloDetector.decodeOutput(null, new int[]{1, 300, 6},
                    320, 320, 1f, 0, 0, CONFIDENCE, 0f, 0f);
            fail("raw == null 应被拒绝");
        } catch (IllegalStateException expected) {
            // expected
        }
    }

    // ---- ARCH-03：NaN/Inf 阈值必须被拒绝；越界仍拒、0/1 边界收 ----

    @Test
    public void nanThresholdIsRejected() {
        assertThresholdRejected("NaN confidence", Float.NaN, 0.45f, "confidence");
        assertThresholdRejected("NaN nms", 0.25f, Float.NaN, "nms");
        assertThresholdRejected("+Inf confidence", Float.POSITIVE_INFINITY, 0.45f, "confidence");
        assertThresholdRejected("-Inf confidence", Float.NEGATIVE_INFINITY, 0.45f, "confidence");
        assertThresholdRejected("+Inf nms", 0.25f, Float.POSITIVE_INFINITY, "nms");
        assertThresholdRejected("-Inf nms", 0.25f, Float.NEGATIVE_INFINITY, "nms");
    }

    @Test
    public void thresholdBoundariesZeroAndOneAreAccepted() {
        OpenCvYoloDetector.validateThresholds(0f, 0f);
        OpenCvYoloDetector.validateThresholds(1f, 1f);
        OpenCvYoloDetector.validateThresholds(0.25f, 0.45f);
    }

    @Test
    public void outOfRangeThresholdsAreRejected() {
        assertThresholdRejected("negative confidence", -0.01f, 0.45f, "confidence");
        assertThresholdRejected("confidence above 1", 1.01f, 0.45f, "confidence");
        assertThresholdRejected("negative nms", 0.25f, -0.01f, "nms");
        assertThresholdRejected("nms above 1", 0.25f, 1.01f, "nms");
    }

    private static void assertThresholdRejected(String label, float confidence, float nmsThreshold,
                                                String expectedMessagePart) {
        try {
            OpenCvYoloDetector.validateThresholds(confidence, nmsThreshold);
            fail("应拒绝 " + label + "（confidence=" + confidence + ", nms=" + nmsThreshold + "）");
        } catch (IllegalArgumentException expected) {
            assertTrue(label + " 的消息应包含 " + expectedMessagePart + "，实际：" + expected.getMessage(),
                    expected.getMessage().contains(expectedMessagePart));
        }
    }

    // ---- ARCH-03 可选：输入尺寸错配的可诊断提示（只改消息，不改变解码语义） ----

    @Test
    public void inputShapeMismatchHintMentionsCurrentInputDimensions() {
        String hint = OpenCvYoloDetector.explainInferenceFailure(
                new RuntimeException("reshape2_layer.cpp:179: error: (-215:Assertion failed) outTotal == inpTotal"),
                160, 320);
        assertTrue("应提示输入尺寸: " + hint, hint.contains("输入尺寸"));
        assertTrue("应带上当前输入尺寸 160×320: " + hint, hint.contains("160×320"));
        assertTrue("应保留原始异常文本: " + hint, hint.contains("reshape2_layer.cpp:179")
                && hint.contains("outTotal == inpTotal"));
        assertTrue("应是推理失败消息: " + hint, hint.startsWith("OpenCV 5.0 DNN 推理失败："));
    }

    @Test
    public void inputShapeMismatchHintFollowsWrappedCause() {
        RuntimeException cause = new RuntimeException("outTotal == inpTotal assertion failed");
        String hint = OpenCvYoloDetector.explainInferenceFailure(
                new RuntimeException("DNN forward failed", cause), 640, 640);
        assertTrue("包在 cause 里的断言也应识别: " + hint, hint.contains("输入尺寸"));
        assertTrue("应带上当前输入尺寸 640×640: " + hint, hint.contains("640×640"));
    }

    @Test
    public void unrelatedInferenceFailureGetsNoInputShapeHint() {
        String hint = OpenCvYoloDetector.explainInferenceFailure(
                new OutOfMemoryError("Java heap space"), 160, 320);
        assertTrue(hint, hint.startsWith("OpenCV 5.0 DNN 推理失败："));
        assertTrue(hint, hint.contains("Java heap space"));
        assertFalse("普通异常不应被猜成输入尺寸错配: " + hint, hint.contains("输入尺寸"));
    }

    private static final int ROWS = 300;
    private static final int DETECT_COLS = 6;
    private static final int POSE_COLS = 57;
    private static final float CONFIDENCE = 0.3f;

    private static float[] detectionRows() {
        float[] rows = new float[ROWS * DETECT_COLS];
        System.arraycopy(new float[]{10, 15, 28, 40, 0.96f, 1}, 0, rows, 0, 6);
        System.arraycopy(new float[]{50, 44, 99, 100, 0.97f, 2}, 0, rows, 6, 6);
        return rows;
    }

    private static float[] poseRows() {
        float[] rows = new float[ROWS * POSE_COLS];
        putPoseRow(rows, 0, 10, 15, 28, 40, 0.96f, 1, 29, 31, 0.91f, 33, 37, 0.88f);
        putPoseRow(rows, 1, 50, 44, 99, 100, 0.97f, 2, 55, 66, 0.77f, 77, 88, 0.66f);
        putKeypoint(rows, 0, 16, 250, 260, 0.61f);
        putKeypoint(rows, 1, 16, 270, 280, 0.55f);
        return rows;
    }

    private static void putPoseRow(float[] rows, int row, float x1, float y1, float x2, float y2,
                                   float score, float cls,
                                   float k0x, float k0y, float k0c,
                                   float k1x, float k1y, float k1c) {
        int base = row * POSE_COLS;
        rows[base] = x1;
        rows[base + 1] = y1;
        rows[base + 2] = x2;
        rows[base + 3] = y2;
        rows[base + 4] = score;
        rows[base + 5] = cls;
        putKeypoint(rows, row, 0, k0x, k0y, k0c);
        putKeypoint(rows, row, 1, k1x, k1y, k1c);
    }

    private static void putKeypoint(float[] rows, int row, int index, float x, float y, float conf) {
        int base = row * POSE_COLS + 6 + index * 3;
        rows[base] = x;
        rows[base + 1] = y;
        rows[base + 2] = conf;
    }

    /** 把逻辑行优先 [rows, cols] 写成 channels-first 的原始连续数组（index = c*rows+r）。 */
    private static float[] channelsFirstRaw(float[] logical, int rows, int cols) {
        float[] raw = new float[rows * cols];
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                raw[c * rows + r] = logical[r * cols + c];
            }
        }
        return raw;
    }

    private static void assertPackedBodyEquals(String label, float[] expected, float[] actual) {
        assertEquals(label + " length", expected.length, actual.length);
        assertEquals(label + " cols header", expected[2], actual[2], 0f);
        assertArrayEquals(label, Arrays.copyOfRange(expected, 3, expected.length),
                Arrays.copyOfRange(actual, 3, actual.length), 0f);
    }

    private static long product(int[] dims) {
        long total = 1;
        for (int d : dims) total *= d;
        return total;
    }
}
