package com.jdkshen.aijspro.flutterpoc;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

/** Compile the real sender against a deterministic fake Binder, including non-Flutter builds. */
public class HostReceiptTest {
    @Rule public final TemporaryFolder temp = new TemporaryFolder();

    @Test public void boundedRepliesPreserveIdentityAndRetryOnlyOversize() throws Exception {
        Path root = Paths.get("src/flutterpoc/java/com/jdkshen/aijspro/flutterpoc");
        if (!Files.isDirectory(root)) root = Paths.get("apps/app").resolve(root);
        for (String path : new String[]{"scriptproc/ScriptHostService.java", "nativeproc/NativeScriptService.java"}) {
            String service = new String(Files.readAllBytes(root.resolve(path)), StandardCharsets.UTF_8);
            assertTrue(service.contains("HostReceipt.send(replyTo, what, data)"));
            assertTrue(service.contains("mLedger.record(state, what, data, what != REPLY_STARTED)"));
            assertFalse(service.contains("mRuns.remove(state.token)"));
            assertTrue(service.contains("what == REPLY_FINISHED && state.stopRequested"));
        }
        Path dir = temp.getRoot().toPath();
        List<String> args = new ArrayList<>();
        args.add("-encoding"); args.add("UTF-8"); args.add("-proc:none");
        args.add("-d"); args.add(dir.toString());
        for (String file : new String[]{"HostReceipt", "HostLedger", "HostMonitor", "HostRun"}) {
            args.add(root.resolve("scriptproc/" + file + ".java").toString());
        }
        Path app = Files.isDirectory(Paths.get("src/flutterpoc")) ? Paths.get("") : Paths.get("apps/app");
        Path contract = app.toAbsolutePath().getParent().getParent()
                .resolve("modules/runtime-contract/src/main/java/com/jdkshen/runtime/contract");
        for (String file : new String[]{"RunState", "RunMetrics", "RunRequest"}) {
            args.add(contract.resolve(file + ".java").toString());
        }
        args.add(app.resolve("src/test/host/RecoveryProbe.java").toString());
        Path config = dir.resolve("ExecutionConfig.java");
        Files.write(config, ("package com.stardust.autojs.execution; public class ExecutionConfig { " +
                "public void forwardRun(com.jdkshen.runtime.contract.RunRequest r){} }").getBytes(StandardCharsets.UTF_8));
        args.add(config.toString());
        Path log = dir.resolve("Log.java");
        Files.write(log, ("package android.util; public class Log { " +
                "public static int w(String t,String m,Throwable e){return 0;} }").getBytes(StandardCharsets.UTF_8));
        args.add(log.toString());
        String[] stubs = {
            "RemoteException extends Exception {}",
            "SystemClock { public static long time,nanos; public static long elapsedRealtimeNanos(){return ++nanos;} public static long elapsedRealtime(){return time;} " +
                "public static long uptimeMillis(){return time;} }",
            "Handler { public Runnable next; public void removeCallbacks(Runnable r){if(next==r)next=null;} " +
                "public void postDelayed(Runnable r,long ms){next=r;} public void fire(){Runnable r=next;next=null;r.run();} }",
            "TransactionTooLargeException extends RemoteException {}",
            "Bundle extends java.util.HashMap<String,Object> { public Bundle(){} public Bundle(Bundle b){super(b);} " +
                "public String getString(String k){return (String)get(k);} public void putString(String k,String v){put(k,v);} " +
                "public boolean getBoolean(String k){return Boolean.TRUE.equals(get(k));} " +
                "public long getLong(String k,long f){return (Long)getOrDefault(k,f);} public long getLong(String k){return getLong(k,0L);} " +
                "public int getInt(String k,int f){return (Integer)getOrDefault(k,f);} public void putInt(String k,int v){put(k,v);} " +
                "public void putLong(String k,long v){put(k,v);} public void putBoolean(String k,boolean v){put(k,v);} }",
            "Message { public int what; public Messenger replyTo; Bundle data=new Bundle(); public Bundle getData(){return data;} public static Message obtain(Object h,int w){Message m=new Message();m.what=w;return m;} " +
                "public void setData(Bundle d){data=d;} }",
            "Messenger { public java.util.List<Message> attempts=new java.util.ArrayList<>(); " +
                "int failures; public void send(Message m) throws RemoteException { attempts.add(m); " +
                "if(failures<0) throw new RemoteException(); if(failures>0 && failures-->0) throw new TransactionTooLargeException(); } }",
            "Probe { public static void run() throws Exception {" +
                "String s=new String(new char[8190]).replace('\\0','字')+\"😀\"+new String(new char[600000]);" +
                "for(int fail : new int[]{0,1,2,-1}){" +
                "Messenger m=new Messenger(); m.failures=fail; Bundle b=new Bundle(); " +
                "b.put(\"token\",\"t\"); b.put(\"runId\",\"r\"); b.put(\"eventSequence\",3L); b.put(\"interrupted\",true);" +
                "b.put(\"message\",s); b.put(\"errorStack\",s); b.put(\"name\",s);" +
                "try { com.jdkshen.aijspro.flutterpoc.scriptproc.HostReceipt.send(m,102,b);" +
                "if(fail==2 || fail==-1)throw new AssertionError(); } catch(RemoteException e){if(fail==0 || fail==1)throw e;}" +
                "if(m.attempts.size()!=(fail>0?2:1))throw new AssertionError();" +
                "for(Message msg:m.attempts){ Bundle d=msg.data; String text=d.getString(\"message\");" +
                "if(msg.what!=102 || !\"t\".equals(d.get(\"token\")) || !\"r\".equals(d.get(\"runId\")) || " +
                "!Long.valueOf(3).equals(d.get(\"eventSequence\")) || !Boolean.TRUE.equals(d.get(\"interrupted\")) || " +
                "text.length()>8192 || !java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(text) || " +
                "d.getString(\"name\").length()>512)throw new AssertionError(); }" +
                "if(b.getString(\"errorStack\").length()>16384)throw new AssertionError();" +
                "if(fail>0){Bundle c=m.attempts.get(1).data; if(c.containsKey(\"errorStack\") || c.getString(\"message\").length()>256)throw new AssertionError();}" +
                "}}}"
        };
        for (String stub : stubs) {
            Path file = dir.resolve(stub.substring(0, stub.indexOf(' ')) + ".java");
            Files.write(file, ("package android.os; public class " + stub).getBytes(StandardCharsets.UTF_8));
            args.add(file.toString());
        }
        String compiler = System.getProperty("os.name").startsWith("Windows") ? "javac.exe" : "javac";
        args.add(0, Paths.get(System.getProperty("java.home"), "bin", compiler).toString());
        assertEquals(0, new ProcessBuilder(args).inheritIO().start().waitFor());
        try (URLClassLoader loader = new URLClassLoader(new URL[]{dir.toUri().toURL()}, null)) {
            loader.loadClass("android.os.Probe").getMethod("run").invoke(null);
            loader.loadClass("com.jdkshen.aijspro.flutterpoc.scriptproc.RecoveryProbe")
                    .getMethod("run").invoke(null);
        }
    }
}
