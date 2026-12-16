package com.stardust.autojs.engine.node24;

import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.text.InputType;
import android.util.Log;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

/** One AlertDialog, shared by the ordinary dialog Activity and a hosted Node slot.
 * All UI, event registration and cleanup run on the Android main thread. */
public final class NodeDialogSurface {
    private static final String TAG = "NodeUiDialog";
    public interface Reply { void accept(String json); }

    private final Context mContext;
    private final Reply mReply;
    private final Runnable mFinish;
    private final android.content.DialogInterface.OnKeyListener mKeys;
    private boolean mFinished;
    private String mToken = "";
    private boolean mAsync;
    private boolean mManual;
    private String mDialogType = "alert";
    private AlertDialog mDialog;
    private NodeHostedDialogLayer mLayer;
    private BroadcastReceiver mControlReceiver;
    private ProgressBar mProgressBar;
    private TextView mProgressText;
    private int mProgressMax = 100;
    private int mProgressValue;
    private boolean mShowMinMax;

    public NodeDialogSurface(Context context, Reply reply, Runnable finish,
                             android.content.DialogInterface.OnKeyListener keys) {
        mContext = context;
        mReply = reply;
        mFinish = finish;
        mKeys = keys;
    }

    public void open(JSONObject request) throws Exception {
        open(request, false, null);
    }

    void openHosted(JSONObject request, android.widget.FrameLayout plane) throws Exception {
        open(request, true, plane);
    }

    void attachTo(android.widget.FrameLayout plane) {
        if (mLayer != null) mLayer.attachTo(plane);
    }

    private void open(JSONObject request, boolean hosted, android.widget.FrameLayout plane) throws Exception {
        mToken = request.optString("token", "");
        mAsync = request.optBoolean("async", false);
        mManual = mAsync && !request.optBoolean("autoDismiss", true);
        if (mAsync && mToken.isEmpty()) throw new IllegalArgumentException("异步对话框缺少 token");
        show(request, hosted, plane);
    }

    android.view.View root() {
        if (mLayer != null) return mLayer.card;
        if (mDialog == null || mDialog.getWindow() == null) return null;
        return mDialog.getWindow().peekDecorView();
    }

    private void show(JSONObject request, boolean hosted, android.widget.FrameLayout plane) throws Exception {
        mDialogType = resolveDialogType(request);
        String title = request.optString("title", "");
        String message = request.optString("content", request.optString("message", ""));
        boolean cancelable = request.optBoolean("cancelable", true);
        String positive = request.optString("positive", "");
        String negative = request.optString("negative", "");
        String neutral = request.optString("neutral", "");

        AlertDialog.Builder builder = new AlertDialog.Builder(mContext);
        if (!title.isEmpty()) {
            builder.setTitle(title);
        }
        if (!message.isEmpty()) {
            builder.setMessage(message);
        }
        builder.setCancelable(cancelable);

        // task-161：XML 布局描述协议的自定义内容区（复用浮窗 inflateInlineLayout 管线）。
        String customViewXml = request.optString("customView",
                request.optString("customViewXml", "")).trim();
        final boolean hasCustomView = !customViewXml.isEmpty();
        if (hasCustomView) {
            try {
                android.view.ContextThemeWrapper themed = new android.view.ContextThemeWrapper(
                        mContext, android.R.style.Theme_Material_Light_NoActionBar);
                android.view.View content =
                        com.stardust.autojs.engine.node24.NodeUiHost.inflateInlineLayout(
                                themed, customViewXml);
                if (content == null) {
                    throw new IllegalStateException("inflateInlineLayout 返回空 View");
                }
                android.widget.ScrollView scroll = new android.widget.ScrollView(mContext);
                scroll.addView(content, new android.widget.FrameLayout.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                        android.view.ViewGroup.LayoutParams.WRAP_CONTENT));
                builder.setView(scroll);
                bindCustomViewEvents(content, customViewXml);
            } catch (Throwable error) {
                throw new IllegalArgumentException("dialogs.customView 布局失败："
                        + (error.getMessage() == null ? error.toString() : error.getMessage()), error);
            }
        }

        final EditText input;
        if ("input".equals(mDialogType) || "prompt".equals(mDialogType)) {
            input = buildInputView(request);
            builder.setView(input);
        } else {
            input = null;
        }

        final String[] labels;
        final int[] singleSelected;
        final boolean[] multiChecked;
        if (isChoiceType(mDialogType)) {
            labels = requireItems(request);
            singleSelected = new int[]{readSingleSelectedIndex(request, labels.length)};
            multiChecked = readMultiSelectedIndices(request, labels.length);
        } else {
            labels = new String[0];
            singleSelected = new int[]{-1};
            multiChecked = new boolean[0];
        }

        if ("select".equals(mDialogType)) {
            builder.setItems(labels, (dialog, which) -> handleItemSelected(which, labels));
        } else if ("single_choice".equals(mDialogType)) {
            builder.setSingleChoiceItems(labels, singleSelected[0],
                    (dialog, which) -> singleSelected[0] = which);
        } else if ("multi_choice".equals(mDialogType)) {
            builder.setMultiChoiceItems(labels, multiChecked,
                    (dialog, which, isChecked) -> multiChecked[which] = isChecked);
        } else if ("progress".equals(mDialogType)) {
            builder.setView(buildProgressView(request));
        }

        boolean showPositive = !"select".equals(mDialogType) || request.has("positive");
        if ("progress".equals(mDialogType)) {
            showPositive = request.has("positive");
        }
        if (hasCustomView && !request.has("positive")) {
            showPositive = false;
        }
        if (showPositive) {
            builder.setPositiveButton(positive.isEmpty() ? "确定" : positive,
                    (dialog, which) -> handlePositive(input, labels, singleSelected, multiChecked));
        }

        boolean showNegative = request.has("negative")
                || "confirm".equals(mDialogType)
                || "single_choice".equals(mDialogType)
                || "multi_choice".equals(mDialogType)
                || "select".equals(mDialogType)
                || "input".equals(mDialogType)
                || "prompt".equals(mDialogType);
        if ("progress".equals(mDialogType)) {
            showNegative = request.has("negative");
        }
        if (showNegative) {
            builder.setNegativeButton(negative.isEmpty() ? "取消" : negative,
                    (dialog, which) -> handleNegative());
        }
        if (!neutral.isEmpty()) {
            builder.setNeutralButton(neutral, (dialog, which) -> handleNeutral());
        }
        builder.setOnCancelListener(dialog -> handleCancel());

        AlertDialog dialog = builder.create();
        if (!hosted && "overlay".equals(request.optString("windowType"))) {
            if (android.os.Build.VERSION.SDK_INT >= 23 && !android.provider.Settings.canDrawOverlays(mContext)) {
                throw new SecurityException("悬浮对话框需要悬浮窗权限");
            }
            android.view.Window window = dialog.getWindow();
            if (window == null) throw new IllegalStateException("对话框没有窗口");
            window.setType(android.os.Build.VERSION.SDK_INT >= 26
                    ? android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : android.view.WindowManager.LayoutParams.TYPE_PHONE);
        }
        mDialog = dialog;
        boolean outside = cancelable && request.optBoolean("canceledOnTouchOutside", true);
        if (hosted) {
            // Create the real AlertController views without ever registering
            // another WindowManager window (including a transient overlay).
            dialog.create();
            mLayer = new NodeHostedDialogLayer(dialog, cancelable, outside, mKeys, this::handleCancel);
            if (plane != null) attachTo(plane);
        } else {
            dialog.setOnKeyListener(mKeys);
            dialog.setOnDismissListener(ignored -> handleCancel());
            dialog.show();
            dialog.setCanceledOnTouchOutside(outside);
        }
        if (mManual || hosted) {
            // A hosted dialog has no separate window to dismiss. Drive the same
            // handlers directly, including script-controlled autoDismiss=false.
            if (showPositive) dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(
                    ignored -> handlePositive(input, labels, singleSelected, multiChecked));
            if (showNegative) dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
                    .setOnClickListener(ignored -> handleNegative());
            if (!neutral.isEmpty()) dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
                    .setOnClickListener(ignored -> handleNeutral());
            if ("select".equals(mDialogType)) dialog.getListView().setOnItemClickListener(
                    (parent, view, position, id) -> handleItemSelected(position, labels));
        }
        if (mAsync) {
            registerControlReceiver();
            reportAck();
        }
    }

    private String resolveDialogType(JSONObject request) {
        if (request.has("customView") || request.has("customViewXml")) {
            return "custom";
        }
        String type = request.optString("dialogType", "");
        if (type.isEmpty()) {
            type = request.optString("type", "");
        }
        if ("alert".equals(type) || "confirm".equals(type) || "prompt".equals(type)
                || "select".equals(type) || "single_choice".equals(type)
                || "singleChoice".equals(type) || "multi_choice".equals(type)
                || "multiChoice".equals(type) || "input".equals(type)
                || "progress".equals(type)) {
            if ("singleChoice".equals(type)) {
                return "single_choice";
            }
            if ("multiChoice".equals(type)) {
                return "multi_choice";
            }
            return type;
        }
        if (request.has("progress")) {
            return "progress";
        }
        if (request.has("items")) {
            String mode = request.optString("itemsSelectMode", "");
            if ("multi".equals(mode) || "multiChoice".equals(mode)) {
                return "multi_choice";
            }
            if ("single".equals(mode) || "singleChoice".equals(mode)) {
                return "single_choice";
            }
            return "select";
        }
        if (request.has("inputPrefill") || request.has("inputHint")) {
            return "input";
        }
        if (request.has("positive") && request.has("negative")) {
            return "confirm";
        }
        return "alert";
    }

    private static boolean isChoiceType(String type) {
        return "select".equals(type) || "single_choice".equals(type)
                || "multi_choice".equals(type);
    }

    private String[] requireItems(JSONObject request) {
        JSONArray array = request.optJSONArray("items");
        if (array == null || array.length() == 0) {
            throw new IllegalArgumentException(mDialogType + " 对话框缺少 items");
        }
        String[] labels = new String[array.length()];
        for (int i = 0; i < array.length(); i++) {
            labels[i] = array.optString(i, "");
        }
        return labels;
    }

    private int readSingleSelectedIndex(JSONObject request, int count) {
        Object raw = request.opt("itemsSelectedIndex");
        int index = -1;
        if (raw instanceof Number) {
            index = ((Number) raw).intValue();
        } else if (raw instanceof JSONArray) {
            JSONArray array = (JSONArray) raw;
            if (array.length() > 0) {
                index = array.optInt(0, -1);
            }
        }
        return index >= 0 && index < count ? index : -1;
    }

    private boolean[] readMultiSelectedIndices(JSONObject request, int count) {
        boolean[] checked = new boolean[count];
        Object raw = request.opt("itemsSelectedIndex");
        if (raw instanceof JSONArray) {
            JSONArray array = (JSONArray) raw;
            for (int i = 0; i < array.length(); i++) {
                int index = array.optInt(i, -1);
                if (index >= 0 && index < count) {
                    checked[index] = true;
                }
            }
        } else if (raw instanceof Number) {
            int index = ((Number) raw).intValue();
            if (index >= 0 && index < count) {
                checked[index] = true;
            }
        }
        return checked;
    }

    private EditText buildInputView(JSONObject request) {
        EditText input = new EditText(mContext);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        String prefill = request.optString("inputPrefill",
                request.optString("defaultValue", ""));
        input.setText(prefill);
        input.setSelection(input.getText().length());
        String hint = request.optString("inputHint", request.optString("hint", ""));
        if (!hint.isEmpty()) {
            input.setHint(hint);
        }
        return input;
    }

    private ViewGroup buildProgressView(JSONObject request) {
        JSONObject progress = request.optJSONObject("progress");
        int max = progress == null ? 100 : progress.optInt("max", 100);
        boolean horizontal = progress != null && progress.optBoolean("horizontal", false);
        mShowMinMax = progress != null && progress.optBoolean("showMinMax", false);
        mProgressMax = max;
        mProgressValue = progress == null ? 0 : progress.optInt("value", 0);

        LinearLayout layout = new LinearLayout(mContext);
        layout.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(12 * mContext.getResources().getDisplayMetrics().density);
        layout.setPadding(padding, padding, padding, padding);

        if (max < 0) {
            mProgressBar = new ProgressBar(mContext, null,
                    horizontal ? android.R.attr.progressBarStyleHorizontal
                            : android.R.attr.progressBarStyle);
            mProgressBar.setIndeterminate(true);
        } else {
            mProgressBar = new ProgressBar(mContext, null,
                    android.R.attr.progressBarStyleHorizontal);
            mProgressBar.setIndeterminate(false);
            mProgressBar.setMax(Math.max(1, max));
            mProgressBar.setProgress(clampProgress(mProgressValue));
        }
        layout.addView(mProgressBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        mProgressText = new TextView(mContext);
        LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        textParams.topMargin = Math.max(1, padding / 2);
        layout.addView(mProgressText, textParams);
        updateProgressText();
        return layout;
    }

    private int clampProgress(int value) {
        if (mProgressMax <= 0) {
            return Math.max(0, value);
        }
        return Math.max(0, Math.min(mProgressMax, value));
    }

    private void updateProgressText() {
        if (mProgressText == null) {
            return;
        }
        if (mProgressMax <= 0) {
            mProgressText.setText("处理中…");
        } else if (mShowMinMax) {
            mProgressText.setText(mProgressValue + " / " + mProgressMax);
        } else {
            int percent = Math.round(mProgressValue * 100f / mProgressMax);
            mProgressText.setText(percent + "%");
        }
    }

    private void applyProgress(int value) {
        if (mProgressBar == null || mProgressMax <= 0) {
            return;
        }
        mProgressValue = clampProgress(value);
        mProgressBar.setProgress(mProgressValue);
        updateProgressText();
    }

    private void handlePositive(EditText input, String[] labels, int[] singleSelected,
                                boolean[] multiChecked) {
        if (mFinished) {
            return;
        }
        if ("input".equals(mDialogType) || "prompt".equals(mDialogType)) {
            String text = input == null ? "" : input.getText().toString();
            if (mAsync) {
                dispatchAndFinish("input", payload("value", text));
            } else {
                reportFinal(result("input", false, text));
            }
            return;
        }
        if ("multi_choice".equals(mDialogType)) {
            JSONArray indices = new JSONArray();
            JSONArray texts = new JSONArray();
            for (int i = 0; i < multiChecked.length; i++) {
                if (multiChecked[i]) {
                    indices.put(i);
                    texts.put(labels[i]);
                }
            }
            if (mAsync) {
                dispatchAndFinish("multi_choice", multiPayload(indices, texts));
            } else {
                reportFinal(multiResult(indices, texts, false));
            }
            return;
        }
        if ("single_choice".equals(mDialogType)) {
            int index = singleSelected[0];
            if (mAsync) {
                dispatchAndFinish("single_choice", choicePayload(index,
                        index >= 0 && index < labels.length ? labels[index] : null));
            } else {
                reportFinal(result("single_choice", false, index));
            }
            return;
        }
        if (mAsync) {
            dispatchAndFinish("positive", new JSONObject());
        } else {
            reportFinal(result("positive", false, true));
        }
    }

    private void handleNegative() {
        if (mFinished) {
            return;
        }
        if (mAsync) {
            dispatchAndFinish("negative", new JSONObject());
            return;
        }
        if ("multi_choice".equals(mDialogType)) {
            reportFinal(multiResult(new JSONArray(), new JSONArray(), true));
        } else if ("single_choice".equals(mDialogType)) {
            reportFinal(result("single_choice", true, -1));
        } else if ("select".equals(mDialogType)) {
            reportFinal(result("item_select", true, -1));
        } else if ("input".equals(mDialogType) || "prompt".equals(mDialogType)) {
            reportFinal(result("input", true, JSONObject.NULL));
        } else if ("confirm".equals(mDialogType)) {
            reportFinal(result("negative", true, false));
        } else {
            reportFinal(result("negative", true, true));
        }
    }

    private void handleNeutral() {
        if (mFinished) {
            return;
        }
        if (mAsync) {
            dispatchAndFinish("neutral", new JSONObject());
        } else {
            reportFinal(result("neutral", false, JSONObject.NULL));
        }
    }

    private void handleCancel() {
        if (mFinished) {
            return;
        }
        if (mAsync) {
            dispatchAndFinish("cancel", new JSONObject());
            return;
        }
        if ("multi_choice".equals(mDialogType)) {
            reportFinal(multiResult(new JSONArray(), new JSONArray(), true));
        } else if ("single_choice".equals(mDialogType)) {
            reportFinal(result("single_choice", true, -1));
        } else if ("select".equals(mDialogType)) {
            reportFinal(result("item_select", true, -1));
        } else if ("input".equals(mDialogType) || "prompt".equals(mDialogType)) {
            reportFinal(result("input", true, JSONObject.NULL));
        } else if ("confirm".equals(mDialogType)) {
            reportFinal(result("negative", true, false));
        } else {
            reportFinal(result("cancel", true, JSONObject.NULL));
        }
    }

    private void handleItemSelected(int index, String[] labels) {
        if (mFinished) {
            return;
        }
        if (mAsync) {
            dispatchAndFinish("item_select",
                    choicePayload(index, index >= 0 && index < labels.length ? labels[index] : null));
        } else {
            reportFinal(result("item_select", false, index));
        }
    }

    private void reportAck() {
        try {
            JSONObject value = new JSONObject();
            value.put("shown", true);
            value.put("async", true);
            value.put("token", mToken);
            if (mProgressMax > 0) {
                value.put("max", mProgressMax);
            }
            JSONObject result = new JSONObject();
            result.put("ok", true);
            result.put("value", value);
            mReply.accept(result.toString());
        } catch (Throwable error) {
            Log.w(TAG, "report dialog shown ack failed", error);
            fail(error);
        }
    }

    private void registerControlReceiver() {
        if (mControlReceiver != null) {
            return;
        }
        IntentFilter filter = new IntentFilter(NodeUiBridgeFacade.ACTION_DIALOG_CONTROL);
        mControlReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                if (intent == null
                        || !NodeUiBridgeFacade.ACTION_DIALOG_CONTROL.equals(intent.getAction())) {
                    return;
                }
                if (!mToken.equals(intent.getStringExtra(NodeUiBridgeFacade.EXTRA_TOKEN))) {
                    return;
                }
                String op = intent.getStringExtra(NodeUiBridgeFacade.EXTRA_OP);
                if ("progress".equals(op)) {
                    try {
                        applyProgress(Integer.parseInt(intent.getStringExtra(
                                NodeUiBridgeFacade.EXTRA_VALUE)));
                    } catch (Throwable error) {
                        Log.w(TAG, "忽略非法进度值", error);
                    }
                } else if ("dismiss".equals(op)) {
                    dispatchAndFinish("dismiss", new JSONObject());
                }
            }
        };
        if (Build.VERSION.SDK_INT >= 33) {
            mContext.registerReceiver(mControlReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            mContext.registerReceiver(mControlReceiver, filter);
        }
    }

    /**
     * task-161：把 XML 自定义内容区里带 id 的控件事件回传给 Node。
     * 点击事件 -> custom_view_click {id, text}；输入框文字变化 -> custom_view_text {id, text}。
     * 两者都是非终止事件，不会关闭对话框。
     */
    private void bindCustomViewEvents(android.view.View content, String xml) {
        try {
            JSONObject views = com.stardust.autojs.engine.node24.NodeUiHost.buildInlineViews(content, xml);
            java.util.Iterator<String> keys = views.keys();
            while (keys.hasNext()) {
                String name = keys.next();
                if (name == null || name.isEmpty()) {
                    continue;
                }
                int id = views.optInt(name, 0);
                if (id == 0) {
                    continue;
                }
                final android.view.View target = content.findViewById(id);
                if (target == null) {
                    continue;
                }
                final String viewName = name;
                target.setOnClickListener(v -> {
                    if (mFinished) {
                        return;
                    }
                    try {
                        JSONObject eventPayload = new JSONObject().put("id", viewName);
                        if (v instanceof TextView) {
                            eventPayload.put("text", String.valueOf(((TextView) v).getText()));
                        }
                        sendEvent("custom_view_click", eventPayload);
                    } catch (Throwable ignored) {
                    }
                });
                if (target instanceof EditText) {
                    ((EditText) target).addTextChangedListener(new android.text.TextWatcher() {
                        @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
                        @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
                        @Override public void afterTextChanged(android.text.Editable editable) {
                            if (mFinished) {
                                return;
                            }
                            try {
                                sendEvent("custom_view_text", new JSONObject()
                                        .put("id", viewName)
                                        .put("text", editable == null ? "" : editable.toString()));
                            } catch (Throwable ignored) {
                            }
                        }
                    });
                }
            }
            Log.i(TAG, "customView bound ids=" + views);
        } catch (Throwable error) {
            Log.w(TAG, "bind customView events failed", error);
        }
    }

    private void sendEvent(String type, JSONObject payload) {
        try {
            Intent intent = new Intent(NodeUiBridgeFacade.ACTION_DIALOG_EVENT);
            intent.setPackage(mContext.getPackageName());
            intent.putExtra(NodeUiBridgeFacade.EXTRA_TOKEN, mToken);
            intent.putExtra(NodeUiBridgeFacade.EXTRA_EVENT, type);
            intent.putExtra(NodeUiBridgeFacade.EXTRA_PAYLOAD,
                    payload == null ? "{}" : payload.toString());
            mContext.sendBroadcast(intent);
        } catch (Throwable error) {
            Log.w(TAG, "发送对话框事件失败 type=" + type, error);
        }
    }

    private void dispatchAndFinish(String type, JSONObject payload) {
        if (mFinished) {
            return;
        }
        if (mManual && !"cancel".equals(type) && !"dismiss".equals(type)) {
            try { payload.put("keepOpen", true); }
            catch (org.json.JSONException impossible) { throw new IllegalStateException(impossible); }
            sendEvent(type, payload);
            return;
        }
        mFinished = true;
        sendEvent(type, payload);
        mFinish.run();
    }

    private void reportFinal(JSONObject result) {
        if (mFinished) {
            return;
        }
        mFinished = true;
        mReply.accept(result.toString());
        mFinish.run();
    }

    public void fail(Throwable error) {
        if (mDialog != null) {
            try {
                mDialog.dismiss();
            } catch (Throwable ignored) {
            }
        }
        if (!mFinished) {
            mFinished = true;
            mReply.accept(
                    errorResult(String.valueOf(error == null ? "未知错误" : error.getMessage())));
        }
        mFinish.run();
    }

    private static JSONObject result(String which, boolean canceled, Object value) {
        try {
            JSONObject result = new JSONObject();
            result.put("ok", true);
            result.put("canceled", canceled);
            if (which != null && !which.isEmpty()) {
                result.put("which", which);
            }
            result.put("value", value == null ? JSONObject.NULL : value);
            return result;
        } catch (Throwable error) {
            return new JSONObject();
        }
    }

    private static JSONObject multiResult(JSONArray indices, JSONArray texts, boolean canceled) {
        JSONObject result = result("multi_choice", canceled, indices);
        try {
            result.put("indices", indices);
            result.put("texts", texts);
        } catch (Throwable ignored) {
        }
        return result;
    }

    private static JSONObject payload(String key, Object value) {
        try {
            return new JSONObject().put(key, value == null ? JSONObject.NULL : value);
        } catch (Throwable error) {
            return new JSONObject();
        }
    }

    private static JSONObject choicePayload(int index, String text) {
        try {
            return new JSONObject().put("index", index)
                    .put("text", text == null ? JSONObject.NULL : text);
        } catch (Throwable error) {
            return new JSONObject();
        }
    }

    private static JSONObject multiPayload(JSONArray indices, JSONArray texts) {
        try {
            return new JSONObject().put("indices", indices).put("texts", texts);
        } catch (Throwable error) {
            return new JSONObject();
        }
    }

    private static String errorResult(String message) {
        return "{\"ok\":false,\"error\":" + JSONObject.quote(String.valueOf(message)) + "}";
    }

    public void close() {
        if (mLayer != null) {
            mLayer.detach();
            mLayer = null;
        }
        if (mControlReceiver != null) {
            try {
                mContext.unregisterReceiver(mControlReceiver);
            } catch (Throwable error) {
                Log.w(TAG, "unregister dialog control receiver failed", error);
            }
            mControlReceiver = null;
        }
        if (!mFinished) {
            mFinished = true;
            if (mAsync) {
                sendEvent("dismiss", new JSONObject());
            } else {
                mReply.accept(
                        errorResult("对话框已关闭"));
            }
        }
        if (mDialog != null) {
            mDialog.setOnDismissListener(null);
            mDialog.dismiss();
            mDialog = null;
        }
    }
}
