package com.jdkshen.aijspro.ui.editor;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.jdkshen.aijspro.ui.editor.StudioDesign.obj;

/** Detached native Studio controls. No Activity launch, screen capture, script or project writes. */
final class StudioDevicePreview {
    private static final AtomicBoolean BUSY = new AtomicBoolean();
    private static final int MAX_PIXELS = 12 * 1024 * 1024;
    private static final long MAX_AGE_MS = 15 * 60 * 1000L;

    private StudioDevicePreview() {}

    static JSONObject render(Context context, JSONObject document, JSONObject request) {
        if (context == null) throw new IllegalArgumentException("真机预览需要 Android 环境");
        if (Looper.myLooper() == Looper.getMainLooper())
            throw new IllegalArgumentException("请从后台调用真机预览");
        StudioBridge.enterPreview(BUSY);
        try {
            StudioPreviewData data = StudioPreviewData.forRender(document, request);
            Draw draw = new Draw(context, data);
            Bitmap image = draw.capture();
            try {
                File file = save(context.getCacheDir(), image);
                return StudioBridge.pageDiagnostics(draw.info, data.design.doc, data.design.selected.id, true)
                        .put("path", file.getAbsolutePath()).put("bytes", file.length());
            } finally {
                image.recycle();
            }
        } catch (IOException | JSONException e) {
            throw new IllegalArgumentException("无法生成真机预览，" + e.getMessage(), e);
        } finally {
            BUSY.set(false);
        }
    }

    static void checkSize(int width, int height, long heapLimit) {
        long pixels = (long) width * height;
        if (width < 1 || height < 1 || pixels > MAX_PIXELS || pixels > heapLimit / 16L)
            throw new IllegalArgumentException("原尺寸预览过大 " + width + "×" + height + "，请减小页面尺寸");
    }

    // The preview is detached, so getGlobalVisibleRect() cannot describe the
    // PNG viewport. Intersect measured rectangles in each ancestor's coordinates.
    static final class VisibleRect {
        float left, top, right, bottom;

        VisibleRect(int width, int height) {
            right = width;
            bottom = height;
        }

        boolean clip(float l, float t, float r, float b) {
            left = Math.max(left, l);
            top = Math.max(top, t);
            right = Math.min(right, r);
            bottom = Math.min(bottom, b);
            return left < right && top < bottom;
        }

        void offset(float dx, float dy) {
            left += dx;
            right += dx;
            top += dy;
            bottom += dy;
        }

        boolean intersects(VisibleRect rect) {
            return Math.max(left, rect.left) < Math.min(right, rect.right)
                    && Math.max(top, rect.top) < Math.min(bottom, rect.bottom);
        }
    }

    private static VisibleRect visibleRect(StudioBoard board, View view) {
        VisibleRect area = new VisibleRect(view.getWidth(), view.getHeight());
        for (View v = view; ; ) {
            if (v.getVisibility() != View.VISIBLE || v.getAlpha() <= 0f) return null;
            Rect clip = v.getClipBounds();
            if (clip != null && !area.clip(clip.left, clip.top, clip.right, clip.bottom)) return null;
            if (v == board) return area.clip(0, 0, board.getWidth(), board.getHeight()) ? area : null;
            if (!(v.getParent() instanceof ViewGroup)) return null;
            ViewGroup parent = (ViewGroup)v.getParent();
            area.offset(v.getX() - parent.getScrollX(), v.getY() - parent.getScrollY());
            if ((parent.getClipChildren() || parent.getClipToOutline()) &&
                    !area.clip(0, 0, parent.getWidth(), parent.getHeight())) return null;
            if (parent.getClipToPadding() && (parent.getPaddingLeft() | parent.getPaddingTop() |
                    parent.getPaddingRight() | parent.getPaddingBottom()) != 0 &&
                    !area.clip(parent.getPaddingLeft(), parent.getPaddingTop(),
                            parent.getWidth() - parent.getPaddingRight(),
                            parent.getHeight() - parent.getPaddingBottom())) return null;
            v = parent;
        }
    }

    static JSONObject clickEvent(String id, String kind, VisibleRect source, VisibleRect receiver)
            throws JSONException {
        boolean visible = source != null && receiver != null && source.intersects(receiver);
        JSONObject event = obj("id", id, "action", kind, "mode", "performClick",
                "visibleInViewport", visible, "hitTestVerified", false, "performed", false);
        if (!visible) event.put("reason", "OUTSIDE_VIEWPORT");
        return event;
    }

    /** Main-thread work is bounded to view construction + drawing. PNG encoding stays off main. */
    private static final class Draw implements StudioBoard.Listener {
        final Context context;
        final StudioPreviewData data;
        JSONObject info;
        private Bitmap result;
        private boolean abandoned;
        private boolean navigated, closeRequested;

        Draw(Context context, StudioPreviewData data) {
            this.context = context;
            this.data = data;
        }

        Bitmap capture() {
            Handler handler = new Handler(Looper.getMainLooper());
            FutureTask<Void> work = new FutureTask<>(() -> {
                Bitmap image = draw();
                synchronized (this) {
                    if (abandoned) image.recycle();
                    else result = image;
                }
                return null;
            });
            if (!handler.post(work)) throw new IllegalArgumentException("预览线程不可用");
            try {
                work.get(6, TimeUnit.SECONDS);
                synchronized (this) {
                    Bitmap image = result;
                    result = null;
                    return image;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalArgumentException("真机预览已中断", e);
            } catch (TimeoutException e) {
                throw new IllegalArgumentException("真机预览绘制超时", e);
            } catch (ExecutionException e) {
                throw new IllegalArgumentException("真机预览失败，" + e.getCause().getMessage(), e.getCause());
            } finally {
                handler.removeCallbacks(work);
                synchronized (this) {
                    abandoned = true;
                    if (result != null) result.recycle();
                }
            }
        }

        private StudioBoard board() {
            StudioDesign.Layer page = data.design.selected;
            float density = context.getResources().getDisplayMetrics().density;
            int width = Math.round(page.w() * density), height = Math.round(page.h() * density);
            checkSize(width, height, Runtime.getRuntime().maxMemory());
            StudioBoard board = new StudioBoard(context, data.design, true, false, this, true);
            board.restoreValues(data.inputs);
            layout(board, width, height);
            return board;
        }

        private static void layout(StudioBoard board, int width, int height) {
            board.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
            board.layout(0, 0, width, height);
        }

        private Bitmap draw() throws JSONException {
            StudioBoard board = board();
            JSONObject event = null;
            JSONArray results = new JSONArray();
            if (data.hasSteps()) {
                board = runSteps(board, results);
            } else if (data.click != null) {
                event = click(board, data.click, data.requestedClickId, false);
                if (navigated) board = board();
                else layout(board, board.getWidth(), board.getHeight());
            }
            StudioDesign.Layer page = data.design.selected;
            int w = board.getWidth(), h = board.getHeight();
            info = obj("renderer", "android-offscreen", "pageId", page.id, "mimeType", "image/png",
                    "width", w, "height", h, "density", context.getResources().getDisplayMetrics().density,
                    "widthDp", page.w(), "heightDp", page.h(), "placeholderIds", board.placeholderIds);
            if (data.dataErrors.length() != 0) info.put("dataErrors", data.dataErrors);
            if (event != null) info.put("click", event);
            if (data.hasSteps()) {
                info.put("steps", results);
                if (closeRequested) info.put("closeRequested", true).put("skippedSteps", data.skippedSteps);
            }
            Bitmap image = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            try {
                image.setDensity(context.getResources().getDisplayMetrics().densityDpi);
                // A detached tree does not receive a later animation tick. Paint
                // the final state for initial controls as well as stepped ones.
                board.jumpDrawablesToCurrentState();
                board.draw(new Canvas(image));
                return image;
            } catch (RuntimeException | Error e) {
                image.recycle();
                throw e;
            }
        }

        // One detached board per visited page. Returning to a page restores its
        // native input, toggle, slider, label and scroll state. Only the final
        // board is drawn into a bitmap; no user code or window is launched.
        private StudioBoard runSteps(StudioBoard first, JSONArray results) throws JSONException {
            Map<String,StudioBoard> visited = new HashMap<>();
            visited.put(data.design.selected.id, first);
            data.walk(step -> {
                if (step.target.page != data.design.selected)
                    throw new IllegalArgumentException("当前页面与步骤目标不一致");
                StudioBoard current = visited.get(data.design.selected.id);
                JSONObject event = "click".equals(step.op)
                        ? click(current, step.target, step.requestedId, true)
                        : change(current, step);
                results.put(event.put("op", step.op));
                String page = data.design.selected.id;
                if (!visited.containsKey(page)) visited.put(page, board());
                return event.optBoolean("performed", true);
            });
            StudioBoard board = visited.get(data.design.selected.id);
            layout(board, board.getWidth(), board.getHeight());
            return board;
        }

        private static View reveal(StudioBoard board, String id) {
            View view = board.view(id);
            if (view == null || !view.isEnabled()) throw new IllegalArgumentException("控件不可用 " + id);
            for (ViewParent p = view.getParent(); p instanceof View; p = p.getParent()) {
                if (!(p instanceof ScrollView)) continue;
                ScrollView scroll = (ScrollView) p;
                Rect rect = new Rect();
                view.getDrawingRect(rect);
                scroll.offsetDescendantRectToMyCoords(view, rect);
                if (rect.top < scroll.getScrollY() || rect.bottom > scroll.getScrollY() + scroll.getHeight())
                    scroll.scrollTo(0, Math.max(0, rect.centerY() - scroll.getHeight() / 2));
            }
            return view;
        }

        private JSONObject change(StudioBoard board, StudioPreviewData.Step step) throws JSONException {
            View view = reveal(board, step.target.id);
            JSONObject event = obj("id", step.target.id);
            switch (step.op) {
                case "input":
                    EditText input = (EditText)view;
                    input.setText((String)step.value);
                    if (step.target.node.optBoolean("password")) event.put("masked", true);
                    else event.put("value", input.getText().toString());
                    break;
                case "slide":
                    SeekBar slider = (SeekBar)view;
                    slider.setProgress((Integer)step.value);
                    event.put("value", slider.getProgress());
                    break;
                case "check":
                    CompoundButton toggle = (CompoundButton)view;
                    toggle.setChecked((Boolean)step.value);
                    event.put("checked", toggle.isChecked());
                    break;
                default: throw new IllegalArgumentException("未知操作");
            }
            view.jumpDrawablesToCurrentState();
            return event;
        }

        private JSONObject click(StudioBoard board, StudioDesign.Layer target, String requestedId,
                                 boolean compact) throws JSONException {
            navigated = false;
            // A previous step can have changed a label or a scroll offset. Never
            // scroll a requested click into view before deciding whether to run it.
            if (board.isLayoutRequested()) layout(board, board.getWidth(), board.getHeight());
            View view = board.view(target.id);
            View requested = board.view(requestedId);
            if (view == null || requested == null || !view.isEnabled() || !requested.isEnabled())
                throw new IllegalArgumentException("控件不可用 " + requestedId);
            JSONObject action = target.node.optJSONObject("action");
            boolean toggle = view instanceof CompoundButton;
            String kind = action == null ? (toggle ? "toggle" : "callback") : action.getString("type");
            VisibleRect source = visibleRect(board, requested);
            VisibleRect receiver = requested == view ? source : visibleRect(board, view);
            JSONObject event = clickEvent(target.id, kind, source, receiver);
            if (!compact) event.put("pageId", target.page.id);
            if (!target.id.equals(requestedId)) event.put("requestedId", requestedId);
            if (!event.getBoolean("visibleInViewport")) return event;
            // Bind a local receiver for project callbacks. Only StudioBoard's built-in actions run.
            if (action == null) {
                view.setOnClickListener(v -> {
                    try {
                        event.put("callbackId", target.id);
                    } catch (JSONException e) {
                        throw new IllegalStateException(e);
                    }
                });
            }
            view.setSoundEffectsEnabled(false);
            if (!view.performClick()) throw new IllegalArgumentException("控件未响应 " + target.id);
            view.jumpDrawablesToCurrentState();
            if (toggle) event.put("checked", ((CompoundButton)view).isChecked());
            if ("setText".equals(kind)) {
                String id = action.getString("target");
                View label = board.view(id);
                if (!(label instanceof TextView)) throw new IllegalArgumentException("无法更新隐藏文本 " + id);
                String value = ((TextView)label).getText().toString();
                if (data.textChanged(id, value)) {
                    board.reflowPreview(data.design);
                    layout(board, board.getWidth(), board.getHeight());
                }
                event.put("target", id).put("value", value);
            }
            if (navigated) event.put("target", data.design.selected.id)
                    .put("fromPageId", target.page.id).put("toPageId", data.design.selected.id);
            if (closeRequested) event.put("closeRequested", true);
            return event.put("performed", true);
        }

        @Override public void select(StudioDesign.Layer layer) {}
        @Override public void commit(StudioDesign.Layer layer, JSONObject props) {}
        @Override public void navigate(String page) {
            if (page == null) closeRequested = true;
            else {
                data.design.selected = data.design.find(page);
                navigated = true;
            }
        }
    }

    static void cleanup(File directory, long now) {
        File[] files = directory.listFiles(f -> f.getName().matches(
                "[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}\\.(?:png|part)"));
        if (files == null) return;
        Arrays.sort(files, (a,b) -> Long.compare(b.lastModified(), a.lastModified()));
        for (int i = 0; i < files.length; i++) {
            if (i >= 11 || now - files[i].lastModified() > MAX_AGE_MS) files[i].delete();
        }
    }

    static File save(File cache, Bitmap image) throws IOException {
        if (cache == null) throw new IOException("找不到应用缓存目录");
        File dir = new File(cache, "studio-preview");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("无法创建预览缓存");
        cleanup(dir, System.currentTimeMillis());
        String id = UUID.randomUUID().toString();
        File temp = new File(dir, id + ".part"), file = new File(dir, id + ".png");
        try {
            try (FileOutputStream out = new FileOutputStream(temp)) {
                if (!image.compress(Bitmap.CompressFormat.PNG, 100, out))
                    throw new IOException("PNG 编码失败");
            }
            if (!temp.renameTo(file)) throw new IOException("预览图片保存失败");
            return file;
        } finally {
            if (temp.exists()) temp.delete();
        }
    }
}
