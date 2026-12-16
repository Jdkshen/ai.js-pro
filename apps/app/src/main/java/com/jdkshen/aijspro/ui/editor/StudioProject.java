package com.jdkshen.aijspro.ui.editor;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** The editor and MCP discover the same source ranges without evaluating the entry point. */
public final class StudioProject {
    private static final int MAX_LAYOUTS = 128;
    final File root, entry;
    final int fileCount;
    final String engine;
    final List<String> warnings;
    final List<Match> layouts = new ArrayList<>();

    static final class Match {
        final File file;
        final String text, path, id, engine, title, location;
        final StudioLegacy legacy;
        final boolean module;
        final int line;

        Match(StudioProject project, StudioProjectGraph.Source src, StudioLegacy legacy,
              String revision, int index, String title) {
            this.legacy = legacy;
            file = src.file;
            text = src.text;
            path = relative(project.root, file);
            this.title = title;
            line = legacy == null ? 2 : legacy.lineNumber();
            location = legacy == null ? "工作室源稿" : legacy.location();
            module = !file.equals(project.entry);
            engine = legacy == null ? StudioSession.inferEngine(file.getName(), text) : project.engine;
            // File contents and the selected occurrence are both part of the identity.
            id = "l_" + NativeLayoutFiles.sha(file.getPath() + "\0" + revision + "\0" + index);
        }

        JSONObject brief(File base) throws JSONException {
            return new JSONObject().put("layoutId",id).put("path",relative(base,file))
                    .put("line",line).put("location",location).put("summary",title).put("engine",engine);
        }

        JSONObject document(int version) {
            JSONObject doc = legacy == null
                    ? StudioDocument.parseAny(StudioFiles.sourceData(file.getName(),text)) : legacy.document();
            if (version == 2 && doc.optInt("version") == 1)
                return legacy == null ? StudioV2.upgrade(doc) : legacy.canvas(doc);
            return doc;
        }
    }

    private StudioProject(StudioProjectGraph.Result graph) {
        root = graph.root;
        entry = graph.entry;
        fileCount = graph.sources.size();
        warnings = new ArrayList<>(graph.warnings);
        String entrySource = "";
        for (StudioProjectGraph.Source src : graph.sources)
            if (src.file.equals(entry)) entrySource = src.text;
        engine = StudioSession.inferEngine(entry.getName(), entrySource);
        for (StudioProjectGraph.Source src : graph.sources) {
            if (layouts.size() >= MAX_LAYOUTS) {
                warnings.add("布局较多，仅列出前 " + MAX_LAYOUTS + " 处");
                break;
            }
            String name = src.file.getName();
            try {
                String metadata = StudioFiles.sourceData(name,src.text);
                if (metadata != null) {
                    JSONObject doc = StudioDocument.parseAny(metadata);
                    layouts.add(new Match(this,src,null,NativeLayoutFiles.sha(src.text),0,
                            "工作室 v" + doc.optInt("version") + " 源稿"));
                    continue;
                }
                List<StudioLegacy> found = StudioLegacy.parseAll(src.text);
                if (found.isEmpty()) {
                    if (src.text.contains("ui.layout(") || src.text.contains("ui.inflate(")
                            || src.text.contains("floaty.rawWindow(") || src.text.contains("floaty.window(")
                            || src.text.contains("setContentView("))
                        warnings.add(relative(root,src.file) + " 未找到可静态编辑的布局");
                    continue;
                }
                String revision = NativeLayoutFiles.sha(src.text);
                for (int i = 0; i < found.size(); i++) {
                    if (layouts.size() >= MAX_LAYOUTS) {
                        warnings.add("布局较多，仅列出前 " + MAX_LAYOUTS + " 处");
                        break;
                    }
                    StudioLegacy item = found.get(i);
                    JSONArray rows = item.document().optJSONObject("root").optJSONArray("children");
                    String title = "";
                    for (int j=0; j<rows.length() && title.isEmpty(); j++) {
                        title = rows.optJSONObject(j).optString("text").trim();
                        if (title.startsWith("{{")) title = "";
                    }
                    if (title.length()>32) title = title.substring(0,31) + "…";
                    layouts.add(new Match(this,src,item,revision,i,title.isEmpty() ? name :
                            title.replace('\n',' ').replace('\r',' ')));
                }
            } catch (IllegalArgumentException e) {
                warnings.add(relative(root,src.file) + " · " + e.getMessage());
            }
        }
    }

    static StudioProject discover(File active, String source, File allowedRoot, Map<File,String> buffers)
            throws IOException {
        return new StudioProject(StudioProjectGraph.scan(active,source,allowedRoot,buffers));
    }

    /** Deliberately bounded, even for a minified single-line layout. */
    static String changes(String before, String after) {
        int prefix=0, line=1;
        while (prefix<before.length() && prefix<after.length() && before.charAt(prefix)==after.charAt(prefix)) {
            if (before.charAt(prefix++)=='\n') line++;
        }
        int oldEnd=before.length(), newEnd=after.length();
        while (oldEnd>prefix && newEnd>prefix && before.charAt(oldEnd-1)==after.charAt(newEnd-1)) {
            oldEnd--; newEnd--;
        }
        return "第 "+line+" 行起\n− "+excerpt(before,prefix,oldEnd)+"\n+ "+excerpt(after,prefix,newEnd);
    }

    private static String excerpt(String text,int start,int end) {
        int from=Math.max(start-44,text.lastIndexOf('\n',start-1)+1);
        int next=text.indexOf('\n',end);
        int to=Math.min(end+44,next<0 ? text.length() : next);
        if (to-from>420) return text.substring(from,from+210)+"\n… 中间省略 …\n"+text.substring(to-210,to);
        return text.substring(from,to);
    }

    static String relative(File base, File file) {
        String path = file.getPath();
        String prefix = base.getPath() + File.separator;
        if (!path.startsWith(prefix)) throw new IllegalArgumentException("文件超出工作目录");
        return path.substring(prefix.length()).replace(File.separatorChar,'/');
    }

    public static JSONObject call(File root, File active, JSONObject request) {
        return call(root,active,request,null);
    }

    /** The history directory is always supplied locally. Never take it from an MCP request. */
    public static JSONObject call(File root, File active, JSONObject request, Context context) {
        String action = request.optString("action");
        boolean write = "project_apply".equals(action) || "project_rollback".equals(action);
        return call(root,active,request,context,write && context!=null ? context.getFilesDir() : null);
    }

    static JSONObject call(File root, File active, JSONObject request, Context context, File home) {
        try {
            File base = root.getCanonicalFile();
            String action = request.getString("action");
            if (request.has("source")) {
                if (!"project_preview".equals(action) || request.has("path") || active!=null || request.has("layoutId"))
                    throw new IllegalArgumentException("预览单段 source 时请勿传 path 或 layoutId");
                String source = request.getString("source");
                JSONObject imported = StudioBridge.call(context,new JSONObject().put("action","import_script")
                        .put("version",2).put("source",source));
                if (StudioFiles.sourceData(source.trim().startsWith("{") ? "input.ui.json" : "input.js",source)==null
                        && StudioLegacy.parseAll(source).size()>1)
                    throw new IllegalArgumentException("source 含多个布局，请改用工程 path 并通过 project_scan 选择 layoutId");
                return preview(context,request,imported.getJSONObject("document"))
                        .put("summary",imported.optString("summary"));
            }
            if (active==null) throw new IllegalArgumentException("请提供工程 path 或预览 source");
            // Rollback addresses the actual module. Its import or layout may no longer exist.
            if ("project_rollback".equals(action))
                return save(home,base,active,expected(request),null);
            StudioProject project = discover(active,null,base,Collections.emptyMap());
            return project.reply(base,request,context,home);
        } catch (IllegalArgumentException | StudioBridge.PreviewBusyException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("处理项目界面失败，" + e.getMessage(),e);
        }
    }

    private static JSONObject preview(Context context, JSONObject request, JSONObject document) throws JSONException {
        String output = request.optString("output","image");
        if (!"image".equals(output) && !"table".equals(output))
            throw new IllegalArgumentException("project_preview 的 output 只支持 image 或 table");
        JSONObject args = new JSONObject().put("action","preview").put("document",document).put("output",output);
        for (String key : new String[]{"widthDp","pageId","offset","limit"})
            if (request.has(key)) args.put(key,request.get(key));
        // Preserve the renderer's path. The MCP image encoder reads the PNG from this field.
        return StudioBridge.call(context,args).put("output",output).put("executed",false).put("written",false);
    }

    private static String expected(JSONObject request) {
        String hash = request.optString("expectedSha256");
        if (!hash.matches("[a-fA-F0-9]{64}"))
            throw new IllegalArgumentException("请传入当前模块的 expectedSha256（64 位十六进制）");
        return hash.toLowerCase(java.util.Locale.ROOT);
    }

    private static JSONObject save(File home, File base, File target, String expected, String copy)
            throws IOException, JSONException {
        if (home==null) throw new IllegalArgumentException("保存和回滚需要 Android 应用的私有历史目录");
        File file = target.getCanonicalFile();
        String module = relative(base,file);
        if (!file.equals(target.getAbsoluteFile()) || !file.isFile()
                || !file.getName().matches("(?i).+\\.(?:js|jsx|mjs|cjs|qjs|auto|ts|tsx)"))
            throw new IllegalArgumentException("只能写入或回滚脚本目录中的实际脚本文件");
        String saved = NativeLayoutFiles.scriptVersion(home,file,expected,copy);
        String sha = NativeLayoutFiles.sha(saved);
        boolean changed = !expected.equals(sha);
        return new JSONObject().put("path",module).put("written",changed).put("sha256",sha)
                .put("executed",false).put("rolledBack",copy==null && changed)
                .put("notes",changed ? "已更新模块，请重新 project_scan 并导入布局" : "模块内容未变化，未写入文件");
    }

    private JSONObject reply(File base, JSONObject request, Context context, File home) throws Exception {
        String action = request.getString("action");
        int offset = request.optInt("offset",0);
        if ("project_scan".equals(action)) {
            int limit = request.optInt("limit",24);
            if (offset<0 || offset>layouts.size() || limit<1 || limit>64)
                throw new IllegalArgumentException("请检查布局分页 offset 和 limit（1..64）");
            int end = Math.min(layouts.size(),offset+limit);
            JSONArray items = new JSONArray();
            for (int i=offset; i<end; i++) items.put(layouts.get(i).brief(base));
            return new JSONObject().put("entry",relative(base,entry)).put("engine",engine)
                    .put("fileCount",fileCount).put("layouts",items).put("offset",offset)
                    .put("total",layouts.size()).put("nextOffset",end<layouts.size() ? end : JSONObject.NULL)
                    .put("warnings",new JSONArray(warnings.subList(0,Math.min(warnings.size(),16))))
                    .put("warningCount",warnings.size()).put("executed",false)
                    .put("notes", layouts.isEmpty()
                            ? "未找到可静态编辑的布局。动态创建的界面可在运行后用 runtime_targets、runtime_import 读取独立底稿，或用 export(mode=component) 接入现有容器。扫描不会执行工程。"
                            : null);
        }
        String id = request.optString("layoutId");
        if ("project_preview".equals(action) && !request.has("layoutId")) {
            if (layouts.isEmpty()) throw new IllegalArgumentException("未找到可静态预览的布局，请用 project_scan 查看提示");
            if (layouts.size()!=1) throw new IllegalArgumentException("工程含多个布局，请用 project_scan 选择 layoutId");
            id = layouts.get(0).id;
        }
        if (id.isEmpty()) throw new IllegalArgumentException("请通过 project_scan 明确选择 layoutId");
        for (Match item : layouts) {
            if (!item.id.equals(id)) continue;
            String hash = NativeLayoutFiles.sha(item.text);
            if ("project_preview".equals(action)) {
                return preview(context,request,item.document(2))
                        .put("entry",relative(base,entry)).put("modulePath",relative(base,item.file))
                        .put("layoutId",id).put("line",item.line).put("engine",item.engine).put("sha256",hash);
            }
            if ("project_import".equals(action)) {
                JSONObject data = item.document(request.optInt("version",2));
                JSONObject out = item.brief(base).put("version",data.getInt("version"))
                        .put("entry",relative(base,entry)).put("executed",false).put("sha256",hash);
                if (request.optBoolean("includeDocument",true)) out.put("document",data);
                if (item.legacy!=null) out.put("notes",item.legacy.summary());
                return out;
            }
            if (!"project_rewrite".equals(action) && !"project_apply".equals(action))
                throw new IllegalArgumentException("未知工程操作");
            JSONObject edited = StudioDocument.parseAny(request.get("document").toString());
            if ("project_apply".equals(action)) {
                if (item.legacy==null)
                    throw new IllegalArgumentException("project_apply 仅回写静态内联布局。工作室生成的脚本请用 project_rewrite 生成副本");
                String expected = expected(request);
                NativeLayoutFiles.requireVersion(item.text,expected);
                // The non-reporting rewriter rejects edits that a copy may partially skip.
                return save(home,base,item.file,expected,item.legacy.rewrite(edited));
            }
            String copy;
            StudioRewrite.Changes changes = new StudioRewrite.Changes();
            if (item.legacy == null) copy = StudioGeneratedCopy.rewrite(context,item.text,edited,item.engine);
            else if (edited.optInt("version")==2) copy = StudioRewrite.apply(item.legacy,edited,changes);
            else copy = item.legacy.rewrite(edited);
            JSONObject result = StudioBridge.slice(copy,item.engine,offset,request.optInt("limit",4096))
                    .put("path",relative(base,item.file)).put("layoutId",id).put("sha256",hash)
                    .put("preserved",true).put("written",false);
            if (offset==0 && item.legacy!=null && edited.optInt("version")==2) changes.report(result);
            return result;
        }
        throw new NativeLayoutFiles.VersionConflict("布局已变更或不属于当前项目，请重新 project_scan 并导入");
    }
}
