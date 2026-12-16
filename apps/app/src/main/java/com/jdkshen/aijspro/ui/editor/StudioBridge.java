package com.jdkshen.aijspro.ui.editor;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/** The two Studio formats share a transport and inbox. No script paths or execution requests. */
public final class StudioBridge {
    private StudioBridge() {}

    /** A busy renderer can be retried unchanged. Keep it distinct from invalid designs. */
    public static final class PreviewBusyException extends IllegalStateException {
        public PreviewBusyException() { super("正在生成其他预览，请稍后重试"); }
    }

    static void enterPreview(AtomicBoolean slot) {
        if (!slot.compareAndSet(false, true)) throw new PreviewBusyException();
    }

    static final String RULES = "只生成一个严格 JSON 对象，无 Markdown、脚本、表达式或其他字段。"
            + "version=1，root.type=vertical，padding 为 0..48 的整数，可选 background 为 #RRGGBB。"
            + "children 包含 1..24 个 text 或 button，id 唯一，匹配 [A-Za-z][A-Za-z0-9_]{0,31}，"
            + "text 为字符串，按钮文字非空，可选 color 为 #RRGGBB、size 为整数 12..32。按钮可选 background 为 #RRGGBB，未指定 color 时按背景自动取深色或白色。"
            + "actions 必填，每个按钮恰有一个 click 动作，source 为按钮 id，type 为 close 或 setText，"
            + "仅 setText 必须另有 target 指向 text 控件 id 和 value 字符串。每个字符串最多 512 个 UTF-16 单元，整稿最多 32 KiB。";

    private static final String RULES_V2 = "只传严格的 JSON 数据，version=2，pages 为 1..8 页。每页必填 "
            + "id、name、width(240..800)、height(240..2400)、background、children 数组。"
            + "页面与控件 ID 全稿唯一，匹配 [A-Za-z][A-Za-z0-9_]{0,31}。最多 128 个控件、6 层、128 KiB。"
            + "节点必填 id、type、x、y、width、height。相对父内容区自由定位，x/y 非负，宽高 8..2400，单位整数 dp。"
            + "类型 text/button/input/switch/checkbox/slider/progress/image/card/group/divider/materialButton/fab。"
            + "页面与控件背景可写 background=linear-gradient(180deg,#7C5CFF,#22D3A6)，或 gradient 对象含 angle 和 colors 数组，2..8 个等距颜色可含 $变量名。"
            + "只有 card/group 含 children 数组。可选 text、size(10..48)、color/background(#RRGGBB)、"
            + "radius(0..200)、padding(0..96)、alpha(0..100)、align(start/center/end)、布尔 bold/hidden/locked/checked，"
            + "页面和所有节点内边距按单侧 paddingLeft/Top/Right/Bottom、轴向 paddingX/Y、padding、inset 依次取值(0..96dp)。"
            + "页级 fitMode=auto 默认，固定坐标且无 autoHeight 时 proportional 等比缩放，其他页面 width 宽度重排，也可手选。"
            + "text 支持 maxLines(1..64)、ellipsize(end 默认或 none)，两行省略可设 autoHeight=true、maxLines=2。"
            + "slider/progress 的 value 为整数 0..100。input 的 text 为提示，value 为初始字符串，data 可覆盖或传空字符串清空。请勿在设计稿中存真实密码。image 的 text 指定本地资源。"
            + "input 可设 password=true。每个控件（包括 card、group、text）均可带 action 对象，type 可选 close、page(带页面 target)、setText(带本页文本 target 和 value)。"
            + "子控件优先，点击无动作的普通文字或图片可触发外层动作。隐藏控件及其子项不可点。"
            + "页面和容器可设 layout=absolute/row/column、gap、padding、scroll、autoHeight。子项 weight 主轴分份、fillWidth 拉伸、autoHeight 内容高度，allowOverlap 标明有意叠放。仍需整数坐标与尺寸作为基础值。"
            + "顶层 theme 例如 {\"brand\":\"#2959AA\"}，颜色可写 $brand。validate 报告 errors 和 warnings，valid 仅表示结构有效。";

    private static final String EDIT_RULES = "edit 需传完整 v2 document 和一个 operation 对象。"
            + "op=update 传 id、props；add 传 parent、node；move 传 id、parent、index(从 0 开始的最终位置，保留 x/y)；"
            + "delete 或 duplicate 传 id；addPage 传 page；movePage 传 id 和从 0 开始的 index；deletePage 传 id。setTheme 用 props 修改主题。锁定时先单独解锁。"
            + "setSymbol 传 id 和 node 定义复用组件；deleteSymbol 传 id；makeSymbol 传节点 id 和 symbol 名。"
            + "detach 传实例或列表源 id。纵向自动行高列表默认拆成 column 分组，保留行距和原展开 ID；fixed:true 可固定为设计宽度下的坐标。update 的 props.repeat 可替换数据。"
            + "下一次操作传回上一次返回的 document。只有 submit 会存入收件箱。";

    public static JSONObject call(Context context, JSONObject args) {
        try {
            return perform(context, args);
        } catch (StudioV2.ValidationException e) {
            if (!"validate".equals(args.optString("action"))) throw e;
            try {
                return new JSONObject().put("valid", false).put("errors", e.errors());
            } catch (JSONException impossible) { throw new IllegalStateException(impossible); }
        } catch (IllegalArgumentException | PreviewBusyException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("工作室处理失败，" + e.getMessage(), e);
        }
    }

    private static JSONObject perform(Context context, JSONObject args) throws Exception {
        String action = args.optString("action", "schema");
        if ("schema".equals(action)) {
            int version = args.has("version") ? args.optInt("version", -1) : 1;
            if (version != 1 && version != 2) throw new IllegalArgumentException("version 只支持 1 和 2");
            JSONArray actions = new JSONArray();
            for (String name : new String[]{"schema","validate","preview","export","import_script","import_stitch","submit","upgrade","edit","rewrite_script"})
                actions.put(name);
            JSONObject schema = new JSONObject().put("version", version).put("versions", new JSONArray().put(1).put(2))
                    .put("rules", version == 2 ? RULES_V2 : RULES)
                    .put("sample", version != 2 ? StudioDocument.sample()
                            : "patterns".equals(args.optString("example")) ? StudioPatternSample.create() : StudioV2.sample())
                    .put("actions", actions);
            if (version == 2) schema.put("editRules", EDIT_RULES)
                    .put("imageRules","背景可用 background=image:ic_launcher 或 backgroundImage 加 backgroundScale=cover/contain/stretch。MCP 只加载内置资源，脚本文件路径在预览中用占位符。运行时可用本地路径。")
                    .put("patternRules","schema(version=2,example=patterns) 获取示例。顶层 symbols 按名称定义节点，实例含 id、symbol、x、y 与可选 props。节点 repeat 可传 count 或 data，均传时数量须一致。绝对布局可用 direction=column/row、gap。纵向重复开启 autoHeight 后按各行实际高度加 gap 排列，固定高度沿用原稿。文本、输入初值和 setText.value 可写 {{item}}、{{index}}、{{字段名}}。列表行 id_0、子项 id_0_label，普通实例子项 id_label，展开后仍限 128 个控件。")
                    .put("stepRules","原图 steps 为 1..32 步，不能与 clickId 同传。每步传 op 和 id，click 点击，input 的 value 为文字，slide 为整数 0..100，check 为布尔。返回步骤回读和最终页面原图，close 生效后提前结束。click 和 clickId 不自动滚动，视口外返回 performed:false、reason:OUTSIDE_VIEWPORT。visibleInViewport 仅检查几何裁剪，hitTestVerified:false 表示离屏模拟。")
                    .put("componentRules","export 传 mode=component、pageId、engine。按 nextOffset 拼接 CommonJS 模块。每段含 layoutOk、widthDp、widthMode（scale 缩放或 reflow 重排），offset=0 返回 warnings，告警不阻断导出。"
                            + "默认只绑定业务回调。includeActions=true 时仍由 on[id] 优先处理，未绑定时 setText 在组件内执行，page/close 交给可选 onAction(event)，event.action 为原动作对象。"
                            + "在 UI 线程 require('./mine').mount(container,{data:{count:'42'},on:{history:openHistory}})。宽度依次取实测父内容宽、mount.widthDp、export.widthDp、设计稿宽。使用 update、get、dispose。不会接管 Activity。"
                            + "slider 和 input 可传 onChange:{id:fn}、onCommit:{id:fn}。事件含 id、type、value、phase、source、fromUser、view。拖动或键入时通知变化，松手、离散调节、输入完成或失焦时提交。初始化和 update 不触发，dispose 后不再发送。")
                    .put("previewRules","preview 默认每段返回至多 32 个控件及绝对位置。output=image 返回原始 PNG，可传 data、clickId。dataMode 默认 strict，partial 保留有效样本并返回 dataErrors。独立渲染，不执行脚本，不读写用户设置。validate、preview 和 component 可传 widthDp=240..800。validate 默认覆盖全稿，传 pageId 仅查该页布局。预览只报告展示页告警。");
            schema.put("upgradeRules","upgrade 只接收 v1 的 root 和 actions。可在 document 内写 version=1，缺省时请求顶层传 version=1。v1 原图可直接 preview(output=image)，临时按升级布局渲染，原稿不变。");
            schema.put("rewriteRules","用 import_script(version=2) 导入原脚本，edit 后传完整 source 和 document 给 rewrite_script。按 nextOffset 读取副本。旧 XML 中保留原监听，主题色写为色值。首段看 appliedFields、designOnlyFields（含模拟动作）、unsupportedFields 和 skippedReasons。不可安全映射的布局修改整次拒绝。preserved 表示保留业务，不写入或运行文件。");
            return schema;
        }
        String summary = null;
        JSONObject changes = null;
        JSONObject doc;
        if ("rewrite_script".equals(action)) {
            String source=args.getString("source");
            if (source.isEmpty() || source.getBytes(StandardCharsets.UTF_8).length>262144)
                throw new IllegalArgumentException("需要 1..262144 字节的原脚本");
            JSONObject edited=document(args);
            String engine=StudioSession.inferEngine("script.js",source);
            String copy;
            StudioRewrite.Changes rewriteChanges=null;
            if (StudioFiles.sourceData("script.js",source)!=null) {
                copy=StudioGeneratedCopy.rewrite(context,source,edited,engine);
            } else {
                StudioLegacy legacy=StudioLegacy.parse(source);
                if (legacy==null) throw new IllegalArgumentException("原脚本没有可安全修改的静态布局");
                if (edited.optInt("version")==2) {
                    rewriteChanges=new StudioRewrite.Changes();
                    copy=StudioRewrite.apply(legacy,edited,rewriteChanges);
                } else copy=legacy.rewrite(edited);
            }
            JSONObject result=slice(copy,engine,args.optInt("offset",0),args.optInt("limit",4096))
                    .put("preserved",true).put("written",false);
            if (rewriteChanges!=null && args.optInt("offset",0)==0) rewriteChanges.report(result);
            return result;
        }
        if ("import_stitch".equals(action) || "import_script".equals(action)) {
            String source = args.optString("source","");
            byte[] bytes = source.getBytes(StandardCharsets.UTF_8);
            if (bytes.length < 1 || bytes.length > 262144)
                throw new IllegalArgumentException("需要 1..262144 字节的 source 文本");
            if ("import_stitch".equals(action)) {
                JSONObject base = args.has("document") ? document(args) : StudioDocument.sample();
                StudioStitch.Page page = StudioStitch.read(new ByteArrayInputStream(bytes), base).get(0);
                doc = base.getInt("version")==2 && page.document.getInt("version")==1
                        ? StudioV2.upgrade(page.document) : page.document;
                summary = page.summary;
            } else {
                if (source.startsWith("\uFEFF")) source = source.substring(1);
                String data = StudioFiles.sourceData(source.trim().startsWith("{") ? "input.ui.json" : "input.js", source);
                if (data != null) {
                    doc = StudioDocument.parseAny(data);
                    if (args.optInt("version",1)==2 && doc.getInt("version")==1) doc=StudioV2.upgrade(doc);
                    summary = "已读取工作室 v" + doc.getInt("version") + " 源稿";
                } else {
                    StudioLegacy legacy = StudioLegacy.parse(source);
                    if (legacy == null) throw new IllegalArgumentException("未找到可编辑的静态 UI 布局");
                    doc = legacy.document();
                    if (args.optInt("version",StudioLegacyTree.supports(legacy)?2:1)==2) doc=legacy.canvas(doc);
                    summary = doc.optInt("version")==2 && StudioLegacyTree.supports(legacy)
                            ? StudioLegacyTree.SUMMARY : legacy.summary();
                }
            }
        } else {
            if ("upgrade".equals(action)) {
                doc = StudioV2.upgrade(StudioDocument.parseForUpgrade(rawDocument(args), args.opt("version")));
                summary = "已转换为 v2 自由布局，请核对布局和按钮动作";
            } else {
                doc = document(args);
            }
            if ("edit".equals(action)) {
                if (doc.getInt("version") != 2) throw new IllegalArgumentException("edit 需要 v2，请先调用 upgrade");
                JSONObject op = args.optJSONObject("operation");
                if (op == null) throw new IllegalArgumentException("edit 需要 operation 对象");
                JSONObject previous = doc;
                doc = StudioV2.edit(previous, op);
                changes = changeSummary(previous, doc, op);
                summary = "已修改返回的设计稿，尚未交稿";
            }
        }
        String engine = args.optString("engine", "");
        boolean imagePreview = "preview".equals(action) && "image".equals(args.optString("output"));
        boolean legacyImage = imagePreview && doc.getInt("version") == 1;
        if (legacyImage) doc = StudioV2.upgrade(doc);
        int widthDp = args.optInt("widthDp",0);
        if (args.has("widthDp") && (widthDp < 240 || widthDp > 800 || doc.getInt("version") != 2))
            throw new IllegalArgumentException("widthDp 仅支持 v2，范围 240..800");
        if ("export".equals(action)) {
            String mode = args.optString("mode","standalone");
            if (args.has("includeActions") && (!"component".equals(mode) || !(args.opt("includeActions") instanceof Boolean)))
                throw new IllegalArgumentException("includeActions 仅用于组件导出，需布尔值");
            if ("component".equals(mode)) {
                if (doc.getInt("version") != 2) throw new IllegalArgumentException("组件需要 v2，旧稿请先 upgrade");
                String id = args.getString("pageId");
                boolean actions = args.optBoolean("includeActions", false);
                String code = StudioComponent.export(context,doc,engine,id,widthDp,actions);
                return componentSlice(code,engine,args.optInt("offset",0),args.optInt("limit",4096),doc,id,widthDp)
                        .put("includeActions", actions);
            }
            if (!"standalone".equals(mode) || args.has("pageId") || args.has("widthDp"))
                throw new IllegalArgumentException("单页导出请使用 mode=component");
            return slice(StudioExporter.generate(context, doc, engine), engine, args.optInt("offset",0), args.optInt("limit",4096));
        }
        boolean v2 = doc.getInt("version") == 2;
        boolean inspect = "validate".equals(action) || "preview".equals(action);
        if (!v2 && inspect && args.has("pageId")) throw new IllegalArgumentException("pageId 仅支持 v2");
        if (imagePreview) {
            if (args.has("offset") || args.has("limit")) throw new IllegalArgumentException("原图预览不分页，请去掉 offset 和 limit");
            JSONObject image = StudioDevicePreview.render(context, StudioPatterns.expand(doc), args).put("output","image");
            if (legacyImage) image.put("sourceVersion",1).put("renderVersion",2).put("upgradedForPreview",true);
            return image;
        }
        JSONObject layout = !v2 ? doc : inspect ? StudioLayout.resolve(doc,widthDp) : StudioPatterns.expand(doc);
        if ("submit".equals(action)) {
            String title = args.optString("title","").trim();
            if (title.isEmpty()) title = "MCP 设计稿";
            if (title.length() > 50 || title.matches("(?s).*\\p{Cntrl}.*"))
                throw new IllegalArgumentException("标题最多 50 字，不能包含控制字符");
            String id = UUID.randomUUID().toString();
            JSONObject entry = new JSONObject().put("id",id).put("title",title).put("engine",engine).put("document",doc);
            update(context, entry, null);
            return new JSONObject().put("status","queued").put("id",id).put("title",title);
        }
        JSONObject result = v2 ? describePages(layout, "preview".equals(action) ? args : null)
                : new JSONObject().put("version",1).put("valid",true)
                    .put("controls",StudioSession.children(doc).length()).put("buttons",doc.getJSONArray("actions").length());
        if (v2 && inspect) {
            if ("preview".equals(action) || args.has("pageId")) {
                String id = "preview".equals(action) ? result.getString("pageId") : args.getString("pageId");
                pageDiagnostics(result,layout,id,true);
            } else {
                JSONArray warnings = StudioLayout.warnings(layout);
                result.put("layoutScope","document").put("warnings",warnings).put("layoutOk",warnings.length()==0);
            }
        }
        if (changes != null) result.put("changes",changes);
        if (summary != null) {
            result.put("summary",summary);
            if (args.optBoolean("includeDocument",true)) result.put("document",doc);
        } else if ("preview".equals(action)) {
            if (v2) return result;
            if (args.has("pageId") || args.has("offset") || args.has("limit"))
                throw new IllegalArgumentException("只有 v2 预览支持 pageId、offset 和 limit");
            JSONArray items = new JSONArray();
            JSONArray children = StudioSession.children(doc);
            for (int i = 0; i < children.length(); i++) {
                JSONObject child = children.getJSONObject(i);
                String id = child.getString("id");
                String label = brief(child.getString("text"));
                JSONObject item = new JSONObject().put("id",id).put("type",child.getString("type")).put("text",label);
                if ("button".equals(child.optString("type"))) {
                    JSONObject wire = StudioSession.action(doc,id);
                    item.put("action",wire.getString("type")).put("target",wire.opt("target"));
                }
                items.put(item);
            }
            JSONObject root = doc.getJSONObject("root");
            result.put("preview",items).put("padding",root.getInt("padding")).put("background",root.opt("background"));
        } else if (!"validate".equals(action)) throw new IllegalArgumentException("未知的工作室操作");
        return result;
    }

    static JSONObject componentSlice(String code, String engine, int offset, int limit, JSONObject doc,
                                     String id, int widthDp) throws JSONException {
        JSONObject result = slice(code, engine, offset, limit).put("mode", "component").put("written", false);
        return pageDiagnostics(result, StudioLayout.resolve(doc, widthDp), id, offset == 0);
    }

    static JSONObject pageDiagnostics(JSONObject result, JSONObject layout, String id, boolean details)
            throws JSONException {
        JSONObject page = StudioV2.find(layout, id);
        if (page == null || page.has("type")) throw new IllegalArgumentException("找不到指定 pageId");
        JSONArray warnings = StudioLayout.pageWarnings(layout, page);
        String fitMode = StudioLayout.fitMode(page);
        result.put("pageId", id).put("layoutScope", "page").put("widthDp", page.getInt("width"))
                .put("fitMode", fitMode)
                .put("widthMode", "proportional".equals(fitMode) ? "scale" : "reflow")
                .put("layoutOk", warnings.length() == 0);
        // A continuation can be read independently. Signal its risk without repeating up to 64 entries.
        if (details) result.put("warnings", warnings);
        else result.put("warningsOffset", 0);
        return result;
    }

    private static String rawDocument(JSONObject args) {
        if (!args.has("document")) throw new IllegalArgumentException("需要 document，可先取 schema");
        return args.opt("document").toString();
    }

    private static JSONObject document(JSONObject args) {
        return StudioDocument.parseAny(rawDocument(args));
    }

    private static void imageInfo(JSONObject target, JSONObject source) throws JSONException {
        if (source.has("backgroundImage"))
            target.put("backgroundImage", brief(source.optString("backgroundImage")))
                    .put("backgroundScale", source.optString("backgroundScale", "cover"));
    }

    private static String brief(String text) {
        if (text.length() <= 80) return text;
        return text.substring(0, Character.isHighSurrogate(text.charAt(79)) ? 79 : 80) + "…";
    }

    // Count all pages, but only materialize the requested slice of one page.
    private static JSONObject describePages(JSONObject doc, JSONObject preview) throws JSONException {
        JSONArray pages = doc.getJSONArray("pages");
        JSONObject result = new JSONObject().put("version", 2).put("valid", true).put("pages", pages.length());
        String pageId = preview == null ? null : preview.optString("pageId", pages.getJSONObject(0).getString("id"));
        int offset = preview == null ? 0 : preview.optInt("offset", 0);
        int limit = preview == null ? 32 : preview.optInt("limit", 32);
        if (offset < 0 || limit < 1 || limit > 32) throw new IllegalArgumentException("预览 offset 必须非负，limit 需在 1..32");
        int controls = 0, buttons = 0;
        JSONArray pageIds = new JSONArray();
        for (int i = 0; i < pages.length(); i++) {
            JSONObject page = pages.getJSONObject(i);
            String id = page.getString("id");
            pageIds.put(id);
            JSONArray items = id.equals(pageId) ? new JSONArray() : null;
            PageStats stats = new PageStats(items, offset, limit);
            stats.visit(page,0,0,false);
            controls += stats.count;
            buttons += stats.buttons;
            if (items != null) {
                if (offset > stats.count) throw new IllegalArgumentException("offset 超过所选页的控件数量");
                int end = offset + items.length();
                imageInfo(result, page);
                result.put("pageId",id).put("name",brief(page.getString("name")))
                        .put("width",page.getInt("width")).put("height",page.getInt("height"))
                        .put("background",page.getString("background")).put("preview",items)
                        .put("offset",offset).put("total",stats.count).put("nextOffset",end < stats.count ? end : JSONObject.NULL);
            }
        }
        if (preview != null) {
            if (!result.has("preview")) throw new IllegalArgumentException("找不到指定 pageId");
            result.put("pageIds",pageIds);
        }
        return result.put("controls",controls).put("buttons",buttons);
    }

    private static final class PageStats {
        private final JSONArray items;
        private final int offset, limit;
        private int count, buttons;

        PageStats(JSONArray items, int offset, int limit) {
            this.items = items;
            this.offset = offset;
            this.limit = limit;
        }

        void visit(JSONObject parent,int left,int top,boolean parentHidden) throws JSONException {
            JSONArray children = parent.getJSONArray("children");
            StudioLayout.Insets pad = new StudioLayout.Insets(parent);
            left += pad.left;
            top += pad.top;
            for (int i = 0; i < children.length(); i++) {
                JSONObject node = children.getJSONObject(i);
                String type = node.getString("type");
                boolean hidden = parentHidden || node.optBoolean("hidden");
                if ("button".equals(type) || "fab".equals(type) || "materialButton".equals(type)) buttons++;
                if (items != null && count >= offset && items.length() < limit) {
                    JSONObject entry = new JSONObject().put("id",node.getString("id")).put("parent",parent.getString("id"))
                            .put("type",type).put("x",node.getInt("x")).put("y",node.getInt("y"))
                            .put("absoluteX",left+node.getInt("x")).put("absoluteY",top+node.getInt("y"))
                            .put("width",node.getInt("width")).put("height",node.getInt("height"));
                    imageInfo(entry, node);
                    if (node.has("text")) entry.put("text",brief(node.getString("text")));
                    if (node.has("size")) entry.put("size", Math.round(node.getDouble("size") * 100.0) / 100.0);
                    if (node.has("radius")) entry.put("radius", node.getInt("radius"));
                    if (node.has("maxLines") || node.has("ellipsize")) {
                        entry.put("maxLines",node.opt("maxLines"));
                        entry.put("ellipsize",node.optString("ellipsize","end"));
                    }
                    if (node.has("value")) {
                        if ("input".equals(type)) entry.put("value", brief(StudioPreviewData.displayValue(node)));
                        else entry.put("value",node.getInt("value"));
                    }
                    if (node.has("checked")) entry.put("checked",node.getBoolean("checked"));
                    if (hidden) entry.put("hidden",true);
                    if (node.optBoolean("locked")) entry.put("locked",true);
                    JSONObject action = node.optJSONObject("action");
                    if (action != null) entry.put("action",action.getString("type")).put("target",action.opt("target"));
                    items.put(entry);
                }
                count++;
                if (node.has("children")) visit(node,left+node.getInt("x"),top+node.getInt("y"),hidden);
            }
        }
    }

    /** Keep even includeDocument=false useful without echoing a whole subtree. */
    private static JSONObject changeSummary(JSONObject before, JSONObject after, JSONObject op) throws JSONException {
        JSONObject info = new JSONObject().put("op",op.getString("op"));
        String id = op.optString("id","");
        JSONObject added = op.optJSONObject("node");
        if (added == null) added = op.optJSONObject("page");
        if ("setSymbol".equals(op.optString("op")) || "deleteSymbol".equals(op.optString("op")))
            return info.put("id",id).put("removed","deleteSymbol".equals(op.optString("op")));
        if ("detach".equals(op.optString("op")) || "makeSymbol".equals(op.optString("op")))
            return info.put("id",id).put("symbol",op.opt("symbol"));
        if (added != null) id = added.getString("id");
        if ("duplicate".equals(op.getString("op"))) {
            info.put("sourceId",id);
            id = firstNewId(before,after.getJSONArray("pages"));
        }
        if (!id.isEmpty()) info.put("id",id);
        if (op.has("parent")) info.put("parent",op.get("parent"));
        if (op.has("index")) info.put("index",op.get("index"));
        JSONObject item = StudioV2.find(after,id);
        if (id.isEmpty()) item = after.optJSONObject("theme");
        if (item == null && !id.isEmpty()) return info.put("removed",true);
        JSONObject fields = new JSONObject(), props = op.optJSONObject("props");
        if (props != null) {
            JSONObject display=item;
            if (item != null && props.has("value") && StudioPatterns.uses(after))
                display=StudioV2.find(StudioPatterns.expand(after),id+(item.has("repeat")?"_0":""));
            java.util.Iterator<String> keys = props.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                if ("repeat".equals(k) || "props".equals(k)) {
                    JSONObject spec=item == null ? null : item.optJSONObject(k);
                    if (spec==null) fields.put(k,JSONObject.NULL);
                    else if ("repeat".equals(k)) fields.put(k,new JSONObject().put("count",
                            spec.has("count") ? spec.getInt("count") : spec.getJSONArray("data").length()));
                    else fields.put(k,new JSONObject().put("keys",spec.names()));
                } else if ("value".equals(k) && item != null && item.has(k) &&
                        (display == null || display.optBoolean("password")))
                    fields.put(k,display == null ? JSONObject.NULL : StudioPreviewData.displayValue(display));
                else fields.put(k,item == null || !item.has(k) ? JSONObject.NULL : item.get(k));
            }
        } else if (item != null) {
            for (String key : new String[]{"type","x","y","width","height"})
                if (item.has(key)) fields.put(key,item.get(key));
        }
        return info.put("values",fields);
    }

    private static String firstNewId(JSONObject before,JSONArray list) throws JSONException {
        for (int i=0;i<list.length();i++) {
            JSONObject n=list.getJSONObject(i);
            String id=n.getString("id");
            if (StudioV2.find(before,id)==null) return id;
            if (n.has("children")) {
                String found=firstNewId(before,n.getJSONArray("children"));
                if (!found.isEmpty()) return found;
            }
        }
        return "";
    }

    static JSONObject slice(String code, String engine, int offset, int limit) throws JSONException {
        int n = code.length();
        if (offset < 0 || offset > n || (offset < n && Character.isLowSurrogate(code.charAt(offset))))
            throw new IllegalArgumentException("offset 不在有效的字符边界内");
        if (limit < 1 || limit > 8192) throw new IllegalArgumentException("limit 需要在 1..8192 范围内");
        int end = offset + Math.min(limit,n-offset);
        if (end < n && Character.isLowSurrogate(code.charAt(end))) end += end == offset+1 ? 1 : -1;
        return new JSONObject().put("code",code.substring(offset,end)).put("engine",engine)
                .put("offset",offset).put("total",n).put("nextOffset",end == n ? JSONObject.NULL : end);
    }

    private static SharedPreferences storage(Context context) {
        return context.getSharedPreferences("studio_mcp_v1", Context.MODE_PRIVATE);
    }

    static synchronized JSONArray inbox(Context context) throws JSONException {
        return new JSONArray(storage(context).getString("pending","[]"));
    }

    static synchronized void update(Context context, JSONObject add, String remove) throws JSONException {
        JSONArray before = inbox(context);
        JSONArray after = new JSONArray();
        if (add != null) after.put(add);
        for (int i = 0; i < before.length(); i++) {
            JSONObject item = before.getJSONObject(i);
            if (!item.getString("id").equals(remove)) after.put(item);
        }
        if (after.length() > 8) throw new IllegalArgumentException("工作室收件箱已满，请先处理已有设计稿");
        if (!storage(context).edit().putString("pending", after.toString()).commit())
            throw new IllegalArgumentException("无法写入收件箱，请检查可用存储空间");
    }
}
