package com.jdkshen.aijspro.ui.editor;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;
import com.google.gson.JsonObject;
import com.jdkshen.aijspro.Pref;
import com.jdkshen.aijspro.autojs.build.NativeApkCompiler;
import com.jdkshen.aijspro.mcp.McpVdTool;
import com.jdkshen.aijspro.vd.VdHost;
import org.json.JSONObject;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import static com.jdkshen.aijspro.ui.editor.StudioDesign.obj;

/** A layout never executes code on open. Building explicitly runs the project's own build files. */
public final class NativeLayoutBuild {
    private static final ExecutorService worker=Executors.newSingleThreadExecutor();
    private static final Map<String,Job> jobs=new LinkedHashMap<>();
    private static boolean compiling;
    private NativeLayoutBuild(){}

    private static final class Job {
        final String id=UUID.randomUUID().toString();
        final File project, xml;
        final String sha,route;
        final StringBuilder tail=new StringBuilder();
        String state="queued",error="",pkg="",apkSha="";
        File apk;
        Job(File directory,File file,String version) {
            project=directory;xml=file;sha=version;route=NativeApkCompiler.detect(directory).name();
        }
        synchronized void log(String line) {
            tail.append(line).append('\n');
            if(tail.length()>2000) tail.delete(0,tail.length()-2000);
        }
        synchronized JSONObject info() {
            JSONObject data=obj("jobId",id,"project",project.getPath(),"route",route,"status",state,
                    "sha256",sha,"log",tail.toString());
            try {
                if ("GRADLE".equals(route)) data.put("variantNotice", "按工程任务构建，默认 assembleDebug。请确认任务包含当前模块和资源变体。");
                if("failed".equals(state)) data.put("error",error);
                if("succeeded".equals(state)) data.put("packageName",pkg).put("apkPath",apk.getPath()).put("apkSha256",apkSha);
                return data;
            } catch(org.json.JSONException e){throw new IllegalStateException(e);}
        }
        void build(Context context,File outputDir) {
            File tmp=new File(context.getCacheDir(),"studio-build-"+id);
            try {
                synchronized(this){state="running";}
                NativeLayoutFiles.requireVersion(NativeLayoutFiles.read(xml),sha);
                File file=new File(outputDir,project.getName()+"-"+id+".apk");
                File result=NativeApkCompiler.build(context,project,tmp,file,this::log);
                PackageInfo info=context.getPackageManager().getPackageArchiveInfo(result.getAbsolutePath(),0);
                if (info==null || info.packageName==null) throw new IOException("无法解析编译后的 APK");
                String hash=hashFile(result);
                NativeLayoutFiles.requireVersion(NativeLayoutFiles.read(xml),sha);
                synchronized(this) { apk=result;pkg=info.packageName;apkSha=hash;state="succeeded"; }
            } catch(Exception | LinkageError e) {
                synchronized(this) {
                    error=e.getMessage()==null?e.getClass().getSimpleName():e.getMessage();
                    if(error.length()>1500)error=error.substring(0,1500);
                    state="failed";
                }
            } finally {
                synchronized(NativeLayoutBuild.class) {compiling=false;}
                try { if(Build.VERSION.SDK_INT>=26 && tmp.exists()) deleteScratch(tmp); }
                catch (IOException | RuntimeException ignored) { /* Only this SDK cache directory is eligible. */ }
            }
        }
    }

    @androidx.annotation.RequiresApi(26)
    private static void deleteScratch(File dir) throws IOException {
        // walkFileTree does not follow symlinks created by build logic.
        java.nio.file.Files.walkFileTree(dir.toPath(),new java.nio.file.SimpleFileVisitor<java.nio.file.Path>() {
            @Override public java.nio.file.FileVisitResult visitFile(java.nio.file.Path f,java.nio.file.attribute.BasicFileAttributes attrs) throws IOException {
                java.nio.file.Files.delete(f);return java.nio.file.FileVisitResult.CONTINUE;
            }
            @Override public java.nio.file.FileVisitResult postVisitDirectory(java.nio.file.Path d,IOException error) throws IOException {
                if(error!=null)throw error;
                java.nio.file.Files.delete(d);return java.nio.file.FileVisitResult.CONTINUE;
            }
        });
    }

    public static File projectRoot(File layout) {
        File source=NativeLayoutFiles.root(layout);
        File src=source.getParentFile();
        boolean sourceSet=src!=null && "src".equals(src.getName()) && src.getParentFile()!=null;
        File module=sourceSet?src.getParentFile():source;
        // A variant may contain its own manifest. Never compile it as a separate app.
        if (NativeApkCompiler.detect(module)==NativeApkCompiler.Route.GRADLE) return module;
        if (new File(module,"build.gradle").isFile() || new File(module,"build.gradle.kts").isFile()) {
            File folder=module.getParentFile();
            for(int n=0;folder!=null && n<8;folder=folder.getParentFile(),n++)
                if (NativeApkCompiler.detect(folder)==NativeApkCompiler.Route.GRADLE) return folder;
            throw new IllegalArgumentException("未找到当前模块的 settings.gradle 或 Gradle Wrapper");
        }
        // Mirror NativeApkCompiler.javaLayout. Never build an unrelated parent
        // whose resource directory does not contain the selected file.
        File main=new File(module,"src/main");
        File actual=new File(main,"AndroidManifest.xml").isFile()?main:module;
        if(source.equals(actual) && new File(actual,"AndroidManifest.xml").isFile()) return module;
        throw new IllegalArgumentException("未找到与当前布局对应的 Gradle 模块或 AndroidManifest.xml");
    }
    public static synchronized JSONObject start(Context ctx,File file,String expected,File allowedRoot) {
        if (compiling) throw new IllegalArgumentException("已有原生布局工程在编译");
        if (Build.VERSION.SDK_INT<26) throw new IllegalArgumentException("Android 原生编译要求 Android 8 或更高版本");
        try {
            File xml=file.getCanonicalFile(),project=projectRoot(xml);
            File base=(allowedRoot==null?new File(Pref.getScriptDirPath()):allowedRoot).getCanonicalFile();
            if(allowedRoot!=null && !base.equals(project) && !project.getPath().startsWith(base.getPath()+File.separator))
                throw new IllegalArgumentException("Android 工程根目录超出授权目录");
            File output=new File(base,"APK输出");
            if (!output.getCanonicalFile().equals(output)) throw new IllegalArgumentException("APK 输出目录不能重定向");
            String source=NativeLayoutFiles.read(xml);
            NativeLayoutFiles.requireVersion(source,expected);
            NativeLayoutDocument.parse(source);
            Job job=new Job(project,xml,expected);
            jobs.put(job.id,job);
            if(jobs.size()>16) jobs.remove(jobs.keySet().iterator().next());
            compiling=true;
            worker.execute(()->job.build(ctx.getApplicationContext(),output));
            return job.info();
        } catch(IOException e){ throw new IllegalArgumentException("无法读取工程目录",e); }
    }
    public static synchronized JSONObject status(Context ctx,String id) {
        Job job=jobs.get(id);
        if(job==null) throw new IllegalArgumentException("任务不存在或宿主已重新启动");
        return job.info();
    }
    static String hashFile(File path) throws IOException {
        MessageDigest hash=NativeLayoutFiles.digest();
        try(InputStream in=new FileInputStream(path)) {
            byte[] chunk=new byte[65536];
            for(int n;(n=in.read(chunk))!=-1;)hash.update(chunk,0,n);
        }
        return NativeLayoutFiles.hex(hash.digest());
    }
    // Only run the exact signed candidate after manual Android installation.
    static String launch(Context ctx,JSONObject item) throws Exception {
        String pkg=item.getString("packageName");
        if(ctx.getPackageName().equals(pkg))throw new IllegalArgumentException("不能把宿主自身作为测试应用");
        android.content.pm.ApplicationInfo app;
        try {app=ctx.getPackageManager().getApplicationInfo(pkg,0);}
        catch(android.content.pm.PackageManager.NameNotFoundException e){throw new IllegalArgumentException("请先安装本次 APK，再选择虚拟屏运行");}
        if(!item.getString("apkSha256").equals(hashFile(new File(app.sourceDir))))
            throw new IllegalArgumentException("手机安装的不是本次编译产物，请先确认更新");
        JsonObject display=VdHost.INSTANCE.start();
        String value=display.has("result")?display.get("result").getAsString():"";
        if (!value.matches("OK [1-9][0-9]*")) throw new IllegalArgumentException(display.has("error")?
                display.get("error").getAsString():"无法启动内置虚拟屏，请检查 Shizuku");
        int id=Integer.parseInt(value.substring(3));
        JsonObject args=new JsonObject();
        args.addProperty("op","vdmulti");args.addProperty("package",pkg);args.addProperty("display",id);
        args.addProperty("user",android.os.Process.myUid()/100000);
        JsonObject response=McpVdTool.INSTANCE.call(args);
        if(!response.get("ok").getAsBoolean()) throw new IllegalArgumentException(response.toString());
        return "已提交至虚拟屏 "+id+"，请查看实际画面";
    }
}
