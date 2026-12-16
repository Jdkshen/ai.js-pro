package com.jdkshen.aijspro.ui.editor;

import com.jdkshen.aijspro.ui.editor.NativeLayoutDocument.Node;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Per-preview resource snapshot. No Android ClassLoader, project code, URI resolver or
 * network is involved. All filesystem access happens in prepare(), never while drawing.
 */
final class NativePreviewResources {
    private static final int MAX_FILES = 80;
    private static final int MAX_BYTES = 8 * 1024 * 1024;
    private static final int MAX_XML = 2 * 1024 * 1024;
    private static final Pattern REF = Pattern.compile("@(color|drawable|mipmap|layout)/[a-z0-9_]{1,128}");
    private final File res;
    private final boolean dark, land;
    private final Map<String,String> values = new HashMap<>();
    private final Map<String,Map<String,String>> styles = new LinkedHashMap<>();
    private final Map<String,String> parents = new HashMap<>();
    private final Map<String,String> theme = new HashMap<>();
    private final Set<String> visited = new HashSet<>();
    private final Map<Node,Map<String,String>> styled = new IdentityHashMap<>();
    private final Map<String,Node> xml = new HashMap<>();
    final Map<String,byte[]> images = new HashMap<>();
    final Set<String> notes = new LinkedHashSet<>();
    private int files, bytes, xmlBytes, scanCount;

    NativePreviewResources(File file, NativeLayoutDocument doc, boolean dark, boolean landscape) {
        this.dark = dark;
        land = landscape;
        res = root(file);
        if (res != null) {
            loadValues("values");
            if (land) loadValues("values-land");
            if (dark) loadValues("values-night");
            if (dark && land) loadValues("values-land-night");
        }
        String name = doc.root.attrs.get("android:theme");
        if (name == null) {
            if (styles.containsKey("@style/AppTheme")) name = "@style/AppTheme";
            else for (String candidate : styles.keySet()) {
                if (candidate.startsWith("@style/Theme.") && !candidate.endsWith(".Overlay")) {
                    name = candidate;
                    break;
                }
            }
            if (name != null) note("预览使用推断主题 " + name);
        }
        merge(name, theme, new HashSet<>());
        scan(doc.root, 0);
        collect(resolve("?android:attr/windowBackground"), 0);
    }

    private static File root(File layout) {
        if (layout == null) return null;
        File parent = layout.getAbsoluteFile().getParentFile();
        if (parent == null || !parent.getName().matches("layout(-[a-zA-Z0-9_+]+)*")) return null;
        File root = parent.getParentFile();
        if (root == null || !"res".equals(root.getName())) return null;
        try {
            // A symlink named "res" or "layout" must not silently extend the read boundary.
            File module = root.getParentFile();
            if (module != null && root.getCanonicalFile().equals(new File(module.getCanonicalFile(),"res"))
                    && layout.getCanonicalFile().equals(new File(new File(root.getCanonicalFile(),
                            parent.getName()),layout.getName()))) return root.getCanonicalFile();
        } catch (IOException | SecurityException ignored) {}
        return null;
    }

    private File safe(File f) throws IOException {
        if (res == null || !f.getCanonicalFile().equals(f)
                || !f.getPath().startsWith(res.getPath()+File.separator))
            throw new IOException("资源路径越界");
        return f;
    }

    private byte[] read(File file, boolean isXml) throws IOException {
        if (++files > MAX_FILES) throw new IOException("资源文件数量超过预览上限");
        int max = Math.min(MAX_BYTES-bytes, isXml ? Math.min(1024*1024,MAX_XML-xmlBytes) : 4*1024*1024);
        long length = safe(file).length();
        if (length > max || max <= 0) throw new IOException("资源体积超过预览上限");
        try (FileInputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream((int)length);
            byte[] block = new byte[8192];
            for (int n; (n=in.read(block)) != -1;) {
                if (out.size() + n > max) throw new IOException("资源体积超过预览上限");
                out.write(block,0,n);
            }
            bytes += out.size();
            if (isXml) xmlBytes += out.size();
            return out.toByteArray();
        }
    }

    private Node parse(File f) throws IOException {
        return NativeLayoutDocument.parse(new String(read(f,true),StandardCharsets.UTF_8)).root;
    }

    private void loadValues(String folder) {
        try {
            File dir = safe(new File(res,folder));
            String[] list = dir.list((d,n) -> n.endsWith(".xml"));
            if (list == null) return;
            Arrays.sort(list);
            for (String file : list) {
                if (files >= MAX_FILES || xmlBytes >= MAX_XML) { note("仅载入部分资源，超过预览上限"); break; }
                try {
                    Node root = parse(new File(dir,file));
                    if (!"resources".equals(root.tag)) continue;
                    for (Node item : root.children) {
                        String name = item.attrs.get("name");
                        if (name == null) continue;
                        String type = "item".equals(item.tag) ? item.attrs.get("type") : item.tag;
                        String ref = "@"+type+"/"+name;
                        if ("style".equals(type)) {
                            Map<String,String> m = new LinkedHashMap<>();
                            for (Node child : item.children) {
                                if (m.size()>=128) { note("样式过长，仅显示前 128 项 "+name); break; }
                                String key = child.attrs.get("name");
                                if (key != null && "item".equals(child.tag)) m.put(key,child.text.trim());
                            }
                            styles.put(ref,m);
                            String parent = item.attrs.get("parent");
                            if (parent == null && name.contains(".")) parent = name.substring(0,name.lastIndexOf('.'));
                            if (parent != null && !parent.isEmpty())
                                parents.put(ref,parent.startsWith("@") ? parent : "@style/"+parent);
                            else parents.remove(ref);
                        } else if ("string".equals(type) || "dimen".equals(type) || "color".equals(type)
                                || "integer".equals(type) || "bool".equals(type) || "drawable".equals(type)) {
                            String text = item.text.trim();
                            if ("string".equals(type)) {
                                text = text.replace("\\n","\n").replace("\\'","'").replace("\\\"","\"");
                                if (!item.children.isEmpty()) note(ref+" 含富文本，仅显示纯文本");
                            }
                            values.put(ref,text);
                        }
                    }
                } catch (IOException | RuntimeException e) { note("未解析 "+folder+"/"+file); }
            }
        } catch (IOException | SecurityException ignored) { note("无法读取 "+folder); }
    }

    private void merge(String style, Map<String,String> out, Set<String> seen) {
        if (style == null || seen.size()>=12 || !seen.add(style)) return;
        Map<String,String> vals = styles.get(style);
        if (vals == null) return;
        merge(parents.get(style),out,seen);
        out.putAll(vals);
    }

    Map<String,String> attrs(Node n) {
        Map<String,String> m = styled.get(n);
        return m != null ? m : n.attrs;
    }

    private void scan(Node node, int level) {
        if (level > 64 || ++scanCount > 1600) { note("布局资源嵌套过多，部分以占位显示"); return; }
        String style = node.attrs.get("style");
        Map<String,String> attrs = node.attrs;
        String appearance = node.attrs.get("android:textAppearance");
        if (style != null && styles.containsKey(style) || appearance != null && styles.containsKey(appearance)) {
            attrs = new LinkedHashMap<>();
            merge(appearance,attrs,new HashSet<>());
            merge(style,attrs,new HashSet<>());
            attrs.putAll(node.attrs);
            styled.put(node,attrs);
        }
        for (String value : attrs.values()) collect(resolve(value),level);
        for (Node child : node.children) scan(child,level+1);
    }

    private void collect(String ref,int level) {
        if (ref==null || !ref.startsWith("@") || !REF.matcher(ref).matches() || !visited.add(ref)) return;
        if (res == null || visited.size()>64 || files>=MAX_FILES || level>64) {
            note("资源不可用 "+ref);
            return;
        }
        int slash=ref.indexOf('/');
        String type=ref.substring(1,slash), name=ref.substring(slash+1);
        boolean image="drawable".equals(type) || "mipmap".equals(type);
        String[] suffixes=image?new String[]{".xml",".png",".webp",".jpg",".jpeg",".9.png"}:new String[]{".xml"};
        String[] variants=image?new String[]{"","-nodpi","-anydpi","-xhdpi","-xxhdpi","-xxxhdpi","-hdpi","-mdpi"}
                :new String[]{""};
        try {
            for (String mode : new String[]{"-land-night","-night","-land",""}) {
                if ((!dark && mode.contains("night")) || (!land && mode.contains("land"))) continue;
                for (String variant : variants) {
                    File dir = new File(res,type+mode+variant);
                    if (!dir.isDirectory()) continue;
                    for (String ext:suffixes) {
                        File f=new File(dir,name+ext);
                        if (!f.isFile()) continue;
                        if (".xml".equals(ext)) {
                            Node root=parse(f);
                            xml.put(ref,root);
                            scan(root,level+1);
                        } else images.put(ref,read(f,false));
                        return;
                    }
                }
            }
        } catch (IOException | RuntimeException e) { note(ref+" 无法解析或已超过预览上限"); return; }
        note("未找到 "+ref);
    }

    Node resource(String ref) { return xml.get(resolve(ref)); }

    String resolve(String value) {
        for (int i=0;i<14 && value!=null && !value.isEmpty();i++) {
            String next;
            if (value.charAt(0)=='?') {
                String key=value.substring(1).replace("attr/","");
                next=theme.get(key);
                if (next==null && key.startsWith("android:")) next=theme.get(key.substring(8));
            } else if (value.charAt(0)=='@') next=values.get(value);
            else return value;
            if (next==null) return value;
            value=next;
        }
        return value;
    }

    void note(String message) {
        if (notes.size()<32) notes.add(message.length()>150 ? message.substring(0,150)+"…" : message);
    }
}
