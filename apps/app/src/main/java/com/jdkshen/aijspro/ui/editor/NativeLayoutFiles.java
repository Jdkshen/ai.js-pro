package com.jdkshen.aijspro.ui.editor;

import android.content.Context;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Comparator;

/** Version-checked native layout writes. History is private and never becomes an Android resource. */
public final class NativeLayoutFiles {
    private static final int MAX_BYTES = 1024 * 1024;
    private NativeLayoutFiles() {}

    /** Distinguishes stale layout writes from validation or build failures. */
    public static final class VersionConflict extends IllegalArgumentException {
        public VersionConflict(String message) { super(message); }
    }

    public static File root(File layout) {
        try {
            File f=layout.getCanonicalFile(), folder=f.getParentFile();
            File res=folder==null?null:folder.getParentFile();
            if (res==null || res.getParentFile()==null || !"res".equals(res.getName())
                    || !folder.getName().matches("layout(?:-[a-zA-Z0-9_+]+)*")
                    || !f.getName().matches("[a-z_][a-z0-9_]*\\.xml")
                    || !f.getName().equals(layout.getName()))
                throw new IllegalArgumentException("请打开 Android 工程的 res/layout 或 layout-限定符 下的 XML 布局");
            return res.getParentFile();
        } catch (IOException e) { throw new IllegalArgumentException("无法识别布局路径",e); }
    }
    public static boolean accepts(File file) {
        if (file==null || !file.getName().endsWith(".xml")) return false;
        try { root(file); return true; } catch (IllegalArgumentException ignored) { return false; }
    }
    public static String read(File layout) {
        root(layout);
        try { return text(layout); }
        catch (IOException e) { throw new IllegalArgumentException("读取布局失败，请检查路径和 UTF-8 编码，"+e.getMessage(),e); }
    }
    private static String text(File file) throws IOException {
        if (!file.isFile()) throw new IOException("找不到文件 "+file.getName());
        try (InputStream in=new FileInputStream(file); ByteArrayOutputStream out=new ByteArrayOutputStream()) {
            byte[] block=new byte[8192];
            for (int n;(n=in.read(block))!=-1;) {
                if (out.size()+n>MAX_BYTES) throw new IOException("布局文件超过 1 MiB");
                out.write(block,0,n);
            }
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(out.toByteArray())).toString();
        }
    }
    static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    static String hex(byte[] data) {
        StringBuilder out=new StringBuilder(64);
        for(byte b:data) out.append(Character.forDigit((b&255)>>4,16)).append(Character.forDigit(b&15,16));
        return out.toString();
    }
    public static String sha(String source) {
        return hex(digest().digest(source.getBytes(StandardCharsets.UTF_8)));
    }
    public static String apply(Context ctx,File file,String expected,String source) {
        if (source==null) throw new IllegalArgumentException("缺少修改内容");
        return write(ctx.getFilesDir(),file,expected,source);
    }
    public static String rollback(Context ctx,File file,String expected) {
        return write(ctx.getFilesDir(),file,expected,null);
    }
    static void requireVersion(String source,String expected) {
        if (!sha(source).equals(expected))
            throw new VersionConflict("布局版本已变化，请重新读取并核对差异，原文件未覆盖");
    }
    static String write(File home,File path,String expected,String source) {
        root(path);
        return writeVersion(home,path,expected,source,false);
    }

    /** The editor and project_apply only pass copies produced by the layout rewriter. */
    static String scriptVersion(File home,File path,String expected,String source) {
        if (!path.getName().matches("(?i).+\\.(?:js|jsx|mjs|cjs|qjs|auto|ts|tsx|ui\\.json)"))
            throw new IllegalArgumentException("只能保存脚本或 .ui.json 设计稿");
        if (source!=null && (source.trim().isEmpty() || source.getBytes(StandardCharsets.UTF_8).length>512*1024))
            throw new IllegalArgumentException("脚本为空或超过 512 KiB，请另存副本");
        return writeVersion(home,path,expected,source,true);
    }

    private static synchronized String writeVersion(File home,File path,String expected,String source,boolean script) {
        try {
            File file=path.getCanonicalFile();
            if (script && !file.equals(path.getAbsoluteFile())) throw new IOException("文件路径已变化，请重新打开");
            String ext=script ? "src" : "xml";
            File history=new File(new File(home,script?"studio-script-history":"studio-layout-history"),sha(file.getPath()));
            if (!history.isDirectory() && !history.mkdirs() && !history.isDirectory())
                throw new IOException("无法创建私有历史目录");
            try (RandomAccessFile lockFile=new RandomAccessFile(new File(history,"lock"),"rw");
                 FileLock lock=lockFile.getChannel().lock()) {
                String current=text(file);
                requireVersion(current,expected);
                boolean undo=source==null;
                // Order by save, not content. A -> B -> C -> B must unwind all the way to A.
                File[] versions=history.listFiles((dir,n)->n.matches("[0-9]{19}-[0-9a-f]{64}[.]"+ext));
                if(versions==null) throw new IOException("无法读取布局历史");
                Arrays.sort(versions,Comparator.comparing(File::getName).reversed());
                File head=versions.length==0?null:versions[0];
                if (undo) {
                    if (head==null || !head.getName().endsWith("-"+expected+"."+ext))
                        throw new IllegalArgumentException("此文件的当前版本没有可回退记录");
                    source=text(head);
                }
                if (current.equals(source)) return current;
                if (source.getBytes(StandardCharsets.UTF_8).length>MAX_BYTES ||
                        !StandardCharsets.UTF_8.newEncoder().canEncode(source))
                    throw new IllegalArgumentException("布局需为有效 UTF-8，不能超过 1 MiB");
                if (!script) NativeLayoutDocument.parse(source);
                File added=null;
                if (!undo) {
                    long serial=head==null?1:Long.parseLong(head.getName().substring(0,19))+1;
                    added=new File(history,String.format(java.util.Locale.ROOT,"%019d-%s."+ext,serial,sha(source)));
                    atomic(added,current,null);
                }
                try {
                    atomic(file,source,expected);
                } catch (IOException | RuntimeException e) {
                    if (added!=null) added.delete();
                    throw e;
                }
                if(undo) head.delete();
                else for(int i=19;i<versions.length;i++) versions[i].delete();
                return source;
            }
        } catch(IOException e) { throw new IllegalArgumentException("写入布局失败，"+e.getMessage(),e); }
    }
    @android.annotation.SuppressLint("NewApi") // java.nio.file also exists on the Windows JVM used for local tests.
    private static void atomic(File dest,String source,String expected) throws IOException {
        File tmp=File.createTempFile(".studio-",".tmp",dest.getParentFile());
        try {
            try(FileOutputStream stream=new FileOutputStream(tmp)) {
                stream.write(source.getBytes(StandardCharsets.UTF_8));
                stream.getFD().sync();
            }
            if (expected!=null) requireVersion(text(dest),expected);
            // renameTo replaces on Android, but refuses an existing destination on Windows.
            if(!tmp.renameTo(dest)) {
                if (android.os.Build.VERSION.SDK_INT>=26 || File.separatorChar=='\\') {
                    java.nio.file.Files.move(tmp.toPath(),dest.toPath(),
                            java.nio.file.StandardCopyOption.ATOMIC_MOVE,java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                } else throw new IOException("无法原子替换文件");
            }
        } finally { if (tmp.exists()) tmp.delete(); }
    }
}
