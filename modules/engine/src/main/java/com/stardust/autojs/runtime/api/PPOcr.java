package com.stardust.autojs.runtime.api;

import android.content.Context;
import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.util.Log;

import com.stardust.autojs.core.image.ImageWrapper;
import com.stardust.autojs.runtime.ScriptRuntime;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * PDF §2.22（第 182~185 页）：{@code $ocr.create({backend:'ppocr'})} 返回的 OCR 对象。
 *
 * <p>和 {@link Ocr}（ML Kit 后端）**接口完全同形**：{@code detect(image, max, detectRotation, region)}
 * 返回 {@link OCRResult}[]，因此脚本层可以按 {@code options.backend} 无缝切换。
 *
 * <p>引擎是 ncnn 版 **PP-OCRv6 tiny**（det + rec）。模型（两个 {@code .param} + 字典 + 两个
 * {@code .ncnn.bin}，共约 15.6 MB）**随包**在 {@code assets/models/ppocrv6/}：首次使用时直接从
 * APK assets 释放到 {@code files/models/ppocrv6/}，**不联网、不下载**（用户要求彻底禁用下载）。
 * 安装包没有内置模型（assets 不完整）时直接抛中文错误并提示更新安装包，绝不发起网络请求。
 * 识别产物与 PaddleOCR 同为「行」粒度。
 *
 * <p>⚠️ 与 ML Kit 的差异：
 * <ul>
 *   <li>只随包 **arm64-v8a**（{@link PPOcrBridge#isAvailable()} 为 false 时 {@link #detect} 会明确报错）。</li>
 *   <li>原生侧引擎是**进程内单例**：多个会话共用一份模型，{@code release()} 在最后一个会话释放时才真正卸载。</li>
 *   <li>识别框数量上限会被钳到 {@link #MAX_ITEMS}（PP-OCR 的识别是按框串行/并行的，框太多会明显变慢）。</li>
 * </ul>
 */
public class PPOcr implements AutoCloseable, OcrSession {

    private static final String TAG = "PPOcr";

    /** 随包模型所在 assets 子目录。 */
    private static final String ASSET_DIR = "models/ppocrv6";
    /** 必须成套存在的模型文件（字典文件名是原生侧写死的，不能改）。 */
    public static final String[] MODEL_FILES = {
            "PP_OCRv6_tiny_det.ncnn.param",
            "PP_OCRv6_tiny_det.ncnn.bin",
            "PP_OCRv6_tiny_rec.ncnn.param",
            "PP_OCRv6_tiny_rec.ncnn.bin",
            "ppocr_keys_v6_tiny.txt",
    };
    /** 与 MODEL_FILES 一一对应的大小（assets 完整性校验 / 释放后校验用）。 */
    private static final long[] MODEL_SIZES = {
            19_306L,
            4_929_604L,
            13_853L,
            10_562_152L,
            74_949L,
    };
    private static final String DET_PARAM = "PP_OCRv6_tiny_det.ncnn.param";
    private static final String DET_MODEL = "PP_OCRv6_tiny_det.ncnn.bin";
    private static final String REC_PARAM = "PP_OCRv6_tiny_rec.ncnn.param";
    private static final String REC_MODEL = "PP_OCRv6_tiny_rec.ncnn.bin";

    /** 一次识别最多认多少个框（超出直接丢弃，避免脚本传 max=1000 时卡住）。 */
    private static final int MAX_ITEMS = 120;
    /**
     * 默认检测长边。K40（1080×2400）实测 512 是甜点：比 768 快 1.5–1.7×，而且准确率**更高**
     * （0.978 vs 0.944）—— 480 相当，640 居中，960 明显更慢更差。脚本可用 targetSize 覆盖。
     */
    private static final int DEFAULT_TARGET_SIZE = 512;
    /** 默认识别线程数（实测 4 路最优：长文本图 928→432ms）。 */
    private static final int DEFAULT_THREADS = 4;
    /** 默认最低置信度（原生侧默认 0.2）。 */
    private static final float DEFAULT_MIN_SCORE = 0.2f;
    /** 默认是否开 fp16（保守 false；实测开着反而 2.2–2.4× 慢，保持关闭）。 */
    private static final boolean DEFAULT_USE_FP16 = false;
    /**
     * 默认 rec 裁剪宽度上限。实测 cap 1024 → 640：长文本屏 329 → 270 ms（-18%），
     * 平均置信度只从 0.953 掉到 0.950；cap 320 就开始掉精度了（0.922）。
     */
    private static final int DEFAULT_REC_MAX_WIDTH = 640;

    private static final AtomicInteger sLiveCount = new AtomicInteger();
    /** 原生引擎是单例，用它串行化所有 native 调用。 */
    private static final Object sNativeLock = new Object();
    /** 仍在用原生引擎的会话数；归零才真正 release。 */
    private static int sNativeUsers = 0;
    /** 当前原生引擎已加载的配置（变了就重新 init）。 */
    private static String sLoadedConfig = null;
    /** 当前进程内已准备好的模型目录（assets 释放或下载兜底），避免每次 detect 重复复制/校验。 */
    private static volatile String sModelsDirCache = null;

    public static int liveCount() {
        return sLiveCount.get();
    }

    private final ScriptRuntime mRuntime;
    private final String mModelsDir;
    private final int mCpuPowerMode;
    private final int mThreads;
    private final float mMinScore;
    private final int mTargetSize;
    /** ncnn fp16 存储/打包（需设备支持 ARMv8.2 fp16 才有收益）。 */
    private final boolean mUseFp16;
    /** rec 裁剪宽度上限（0 = 内置默认 1024）。 */
    private final int mRecMaxWidth;
    private volatile boolean mReleased;
    // Guarded by sNativeLock. The cached snapshot is owned by this session.
    // Keep the native JSON so script changes to Rect or raw() cannot poison a hit.
    private Bitmap mLastInput;
    private int mLastMax;
    private String mLastJson;
    private int mLastPadding;

    public PPOcr(ScriptRuntime runtime) {
        this(runtime, null, 0, DEFAULT_THREADS, DEFAULT_MIN_SCORE, DEFAULT_TARGET_SIZE, DEFAULT_USE_FP16, 0);
    }

    /**
     * @param modelsDir   模型目录（null = 用随包 assets 复制出来的那份；传目录时需自带那 5 个文件）
     * @param cpuPowerMode 0=不绑核（推荐） 1=绑小核 2=绑大核簇
     * @param useFp16     ncnn fp16（默认 false，脚本可开）
     * @param recMaxWidth rec 裁剪宽度上限（0=默认 1024）
     */
    public PPOcr(ScriptRuntime runtime, String modelsDir, int cpuPowerMode, int threads,
                 float minScore, int targetSize, boolean useFp16, int recMaxWidth) {
        mRuntime = runtime;
        mModelsDir = modelsDir;
        mCpuPowerMode = Math.max(0, Math.min(2, cpuPowerMode));
        mThreads = threads <= 0 ? DEFAULT_THREADS : Math.max(1, Math.min(8, threads));
        mMinScore = minScore <= 0 ? DEFAULT_MIN_SCORE : Math.min(1f, minScore);
        mTargetSize = targetSize <= 0 ? DEFAULT_TARGET_SIZE : Math.max(320, Math.min(1280, targetSize));
        mUseFp16 = useFp16;
        mRecMaxWidth = recMaxWidth <= 0 ? DEFAULT_REC_MAX_WIDTH
                : Math.max(64, Math.min(2048, recMaxWidth));
        sLiveCount.incrementAndGet();
        synchronized (sNativeLock) {
            // 原生引擎是单例：这里只登记引用，真正的模型加载在第一次 detect() 时按配置惰性完成。
            sNativeUsers++;
        }
        if (runtime != null) {
            runtime.addCleanable(this);
        }
    }

    /** 当前 ABI 是否支持 PP-OCR。 */
    public static boolean isAvailable() {
        return PPOcrBridge.isAvailable();
    }

    /**
     * PDF：{@code OCR.detect(image[, options])}（与 ML Kit 后端同形）。
     *
     * @param max          识别文本数量上限（会被钳到 {@link #MAX_ITEMS}）
     * @param detectRotation 忽略：PP-OCR 这里不做旋转检测，rotation 恒为 0
     * @param region       识别区域 [left, top, width, height] 或 [left, top]（null=整图）
     */
    /** 与 {@link Ocr#detect(Object, int, boolean, int[])} 同理：插件式调用允许直接传 Bitmap。 */
    public OCRResult[] detect(Object image, int max, boolean detectRotation, int[] region) {
        return detect(Ocr.coerceToImageWrapper(image), max, detectRotation, region);
    }

    @Override
    public OCRResult[] detect(ImageWrapper image, int max, boolean detectRotation, int[] region) {
        if (mReleased) {
            throw new IllegalStateException("OCR 已经 release()，需要重新 $ocr.create()");
        }
        if (image == null) {
            throw new IllegalArgumentException("image 不能为空");
        }
        if (!PPOcrBridge.isAvailable()) {
            throw new IllegalStateException("PP-OCR 在当前 ABI 不可用（只随包 arm64-v8a）；" +
                    "请去掉 backend:'ppocr' 用内置的 ML Kit 后端");
        }
        Bitmap bitmap = image.getBitmap();
        if (bitmap == null) {
            throw new IllegalArgumentException("image 不能为空");
        }
        OcrRegion roi = new OcrRegion(bitmap.getWidth(), bitmap.getHeight(), region);
        int maxItems = max <= 0 ? MAX_ITEMS : Math.min(max, MAX_ITEMS);
        synchronized (sNativeLock) {
            if (mReleased) throw new IllegalStateException("OCR 已经 release()，需要重新 $ocr.create()");
            ensureEngineLoaded();
            // Only small crops (<= 1 MiB ARGB) incur a snapshot. Full screens go
            // directly to JNI; never assume stable content from a bitmap identity.
            boolean small = (long) roi.width * roi.height <= 262144L
                    && bitmap.getConfig() == Bitmap.Config.ARGB_8888;
            Bitmap copy = small ? roi.copy(bitmap) : null;
            try {
                if (copy != null && mLastInput != null && maxItems == mLastMax && copy.sameAs(mLastInput)) {
                    return parseResults(decode(mLastJson), detectRotation, roi, mLastPadding);
                }
                clearSnapshot();
                String json = copy != null
                        ? recognize(copy, 0, 0, roi.width, roi.height, maxItems)
                        : recognize(bitmap, roi.x, roi.y, roi.x + roi.width, roi.y + roi.height, maxItems);
                JSONObject data = decode(json);
                int padding = 0;
                // 1.0 compares a rotated box's long side against the image height.
                // Retry only if detection succeeded but no candidate reached recognition.
                if (roi.legacyMinSide() > 0 && data.optInt("rawCount") > 0
                        && data.optInt("recThreads", -1) == 0 && data.optInt("filteredCount", -1) == 0
                        && "PPOCR ncnn 1.0 (ppocrv5/v6)".equals(PPOcrBridge.nativeGetVersion())) {
                    padding = roi.legacyMinSide();
                    OcrRegion selection = copy == null ? roi : new OcrRegion(roi.width, roi.height, null);
                    Bitmap padded = selection.padded(copy == null ? bitmap : copy, padding);
                    try {
                        json = recognize(padded, 0, 0, padded.getWidth(), padded.getHeight(), maxItems);
                        data = decode(json);
                    } finally {
                        padded.recycle();
                    }
                }
                OCRResult[] results = parseResults(data, detectRotation, copy != null || padding != 0 ? roi : null, padding);
                if (copy != null && results.length != 0) {
                    mLastInput = copy;
                    mLastMax = maxItems;
                    mLastJson = json;
                    mLastPadding = padding;
                    copy = null;
                }
                return results;
            } finally {
                if (copy != null) copy.recycle();
            }
        }
    }

    private void clearSnapshot() {
        if (mLastInput != null) mLastInput.recycle();
        mLastInput = null;
        mLastJson = null;
    }

    private String recognize(Bitmap bitmap, int left, int top, int right, int bottom, int maxItems) {
        return PPOcrBridge.nativeRecognizeBitmap(bitmap, left, top, right, bottom,
                maxItems, mMinScore, mThreads, false);
    }

    private static JSONObject decode(String json) {
        if (json == null || json.isEmpty()) {
            throw new IllegalStateException("文字识别失败：原生侧没有返回结果");
        }
        try {
            JSONObject root = new JSONObject(json);
            if (!root.optBoolean("ok", false)) {
                throw new IllegalStateException("文字识别失败：" + root.optString("error", "未知错误"));
            }
            return root;
        } catch (JSONException e) {
            throw new IllegalStateException("文字识别失败：结果解析错误 " + e.getMessage(), e);
        }
    }

    private OCRResult[] parseResults(JSONObject root, boolean detectRotation, OcrRegion offset, int padding) {
        JSONArray items = root.optJSONArray("items");
        List<OCRResult> results = new ArrayList<>();
        if (items != null) {
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                String text = item.optString("text", "");
                if (text.isEmpty()) {
                    continue;
                }
                float confidence = (float) item.optDouble("confidence", 0);
                int x = item.optInt("x", 0);
                int y = item.optInt("y", 0);
                int w = item.optInt("w", 0);
                int h = item.optInt("h", 0);
                Rect bounds = new Rect(x, y, x + w, y + h);
                if (offset != null && !offset.translateAndClip(bounds, padding)) continue;
                results.add(new OCRResult(mRuntime, text, confidence, bounds, detectRotation,
                        new PPOcrResult(text, confidence, bounds)));
            }
        }
        return results.toArray(new OCRResult[0]);
    }

    /** 需要时准备模型目录（随包 assets 释放，缺权重才下载兜底），并（配置变了就）让原生侧加载。 */
    private void ensureEngineLoaded() {
        String dir = mModelsDir;
        if (dir == null) {
            dir = preparedModelsDir();
        }
        String config = dir + "|" + mTargetSize + "|" + mCpuPowerMode + "|" + (mUseFp16 ? 1 : 0)
                + "|" + mRecMaxWidth;
        if (config.equals(sLoadedConfig)) {
            return;
        }
        File base = new File(dir);
        boolean ok = PPOcrBridge.nativeInit(
                new File(base, DET_PARAM).getAbsolutePath(),
                new File(base, DET_MODEL).getAbsolutePath(),
                new File(base, REC_PARAM).getAbsolutePath(),
                new File(base, REC_MODEL).getAbsolutePath(),
                mTargetSize, mUseFp16, false, mCpuPowerMode, mRecMaxWidth);
        if (!ok) {
            sLoadedConfig = null;
            StringBuilder missing = new StringBuilder();
            for (String name : MODEL_FILES) {
                if (!new File(base, name).isFile()) {
                    missing.append(name).append(' ');
                }
            }
            throw new IllegalStateException("PP-OCR 模型加载失败，模型目录：" + dir
                    + (missing.length() > 0 ? "（缺少：" + missing.toString().trim() + "）" : ""));
        }
        sLoadedConfig = config;
    }

    /**
     * 准备 {@code filesDir/models/ppocrv6/} 并返回目录。
     *
     * <p>用户决定（2026-10-18）：**权重随包、彻底禁用下载**。assets 里 5 个文件齐全时直接从
     * APK assets 释放到私有目录——不联网、不发任何网络请求；assets 不完整（安装包被裁剪 /
     * 模板包没带权重）时**直接抛中文错误**提示更新安装包，不会尝试下载。
     */
    private static String ensureModels(Context context) {
        if (bundledAssetsComplete(context)) {
            String dir = materializeBundledModels(context);
            Log.i(TAG, "PP-OCR models source=assets dir=" + dir);
            return dir;
        }
        StringBuilder missing = new StringBuilder();
        for (String name : MODEL_FILES) {
            try (InputStream in = context.getAssets().open(ASSET_DIR + "/" + name)) {
                if (in.available() <= 0) {
                    missing.append(name).append(' ');
                }
            } catch (Exception error) {
                missing.append(name).append(' ');
            }
        }
        String detail = missing.length() == 0 ? "" : "（缺少：" + missing.toString().trim() + "）";
        Log.e(TAG, "PP-OCR bundled assets incomplete, no built-in models" + detail);
        throw new IllegalStateException("此版本未内置 OCR 模型，请更新安装包后重试" + detail);
    }

    /** 进程内复用模型目录：第一次从 assets 释放后，后续 detect 只做低成本存在性检查。 */
    private static String preparedModelsDir() {
        String cached = sModelsDirCache;
        if (cached != null && modelFilesPresent(cached)) {
            return cached;
        }
        Context context = ScriptRuntime.getApplicationContext();
        if (context == null) {
            throw new IllegalStateException("PP-OCR 无法取得 Context，无法准备模型");
        }
        String dir = ensureModels(context);
        sModelsDirCache = dir;
        return dir;
    }

    private static boolean modelFilesPresent(String dir) {
        File base = new File(dir);
        for (String name : MODEL_FILES) {
            File file = new File(base, name);
            if (!file.isFile() || file.length() <= 0) {
                return false;
            }
        }
        return true;
    }

    /** assets 里 5 个模型文件是否齐全且大小正确（只读 APK 内资源，不联网）。 */
    private static boolean bundledAssetsComplete(Context context) {
        AssetManager assets = context.getAssets();
        byte[] buffer = new byte[16384];
        for (int i = 0; i < MODEL_FILES.length; i++) {
            try (InputStream in = assets.open(ASSET_DIR + "/" + MODEL_FILES[i])) {
                int available = in.available();
                if (available > 0) {
                    if (available != (int) MODEL_SIZES[i]) {
                        return false;
                    }
                    continue;
                }
                // 少数实现下压缩 assets 的 available() 不可靠：读一遍计数（只在首次准备时发生）。
                long total = 0L;
                int read;
                while ((read = in.read(buffer)) > 0) {
                    total += read;
                }
                if (total != MODEL_SIZES[i]) {
                    return false;
                }
            } catch (Exception error) {
                return false;
            }
        }
        return true;
    }

    /** 把随包 assets 的 5 个模型文件释放到 {@code filesDir/models/ppocrv6/}（大小一致就跳过）。 */
    private static String materializeBundledModels(Context context) {
        File dir = new File(context.getFilesDir(), ASSET_DIR);
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IllegalStateException("无法创建模型目录：" + dir);
        }
        AssetManager assets = context.getAssets();
        byte[] buffer = new byte[65536];
        for (int i = 0; i < MODEL_FILES.length; i++) {
            String name = MODEL_FILES[i];
            File out = new File(dir, name);
            if (out.isFile() && out.length() == MODEL_SIZES[i]) {
                continue;
            }
            try (InputStream in = assets.open(ASSET_DIR + "/" + name);
                 FileOutputStream fos = new FileOutputStream(out)) {
                int read;
                while ((read = in.read(buffer)) > 0) {
                    fos.write(buffer, 0, read);
                }
            } catch (Exception error) {
                String message = error.getMessage();
                throw new IllegalStateException("释放随包模型失败（" + name + "）："
                        + (message == null || message.isEmpty() ? error.getClass().getSimpleName() : message),
                        error);
            }
            if (out.length() != MODEL_SIZES[i]) {
                throw new IllegalStateException("释放随包模型失败（" + name + "）：大小不符");
            }
        }
        return dir.getAbsolutePath();
    }

    /** PDF：{@code OCR.release()} —— 释放资源（程序退出时会自动释放）。 */
    @Override
    public synchronized void release() {
        if (mReleased) {
            return;
        }
        mReleased = true;
        sLiveCount.decrementAndGet();
        if (mRuntime != null) {
            mRuntime.removeCleanable(this);
        }
        synchronized (sNativeLock) {
            clearSnapshot();
            if (sNativeUsers > 0) {
                sNativeUsers--;
            }
            if (sNativeUsers == 0 && sLoadedConfig != null) {
                PPOcrBridge.nativeRelease();
                sLoadedConfig = null;
            }
        }
    }

    /** 脚本退出时的兜底释放（等同 {@link #release()}）。 */
    @Override
    public void close() {
        release();
    }

    @Override
    public boolean isReleased() {
        return mReleased;
    }
}
