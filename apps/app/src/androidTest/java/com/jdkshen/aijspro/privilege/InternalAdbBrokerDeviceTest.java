package com.jdkshen.aijspro.privilege;

import android.app.UiAutomation;
import android.content.Context;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import androidx.test.platform.app.InstrumentationRegistry;
import com.stardust.autojs.runtime.api.shizuku.IShizukuProcess;
import com.stardust.autojs.runtime.api.shizuku.IShizukuUserService;
import com.stardust.autojs.runtime.api.shizuku.InternalAdbBroker;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import java.io.ByteArrayOutputStream;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeFalse;
import static org.junit.Assume.assumeTrue;

/**
 * Dedicated real-Binder checks. Run only this class while the phone is idle.
 * UiAutomation supplies a real shell-UID test transport; no Shizuku manager,
 * wireless pairing secrets, permission clicks or downloadable component is used.
 * Commands containing one-use tokens stay in memory and are never reported.
 */
public class InternalAdbBrokerDeviceTest {
    private Context context;
    private boolean originalSelection;
    private boolean ownsFixture;

    @Before public void setUp() {
        assumeTrue("本测试的无日志stdin transport需要Android12公共UiAutomation API", Build.VERSION.SDK_INT >= 31);
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        JSONObject state = InternalAdbBroker.status(context);
        assumeFalse("已有内置ADB服务正在使用，本测试不打断它", state.optBoolean("active") || state.optBoolean("starting"));
        originalSelection = InternalAdbBroker.isSelected(context);
        ownsFixture = true;
    }

    @After public void tearDown() {
        if (!ownsFixture) return;
        InternalAdbBroker.stop(context);
        InternalAdbBroker.setSelected(context, originalSelection);
    }

    @Test public void realShellBootstrapSurvivesTransportEofAndExecutesAsUid2000() throws Exception {
        JSONObject result = InternalAdbBroker.activate(context, (command, timeout) -> shell(command), 10_000);
        assertTrue(result.toString(), result.optBoolean("available"));
        assertEquals("internal-adb", result.optString("provider"));
        assertEquals(2000, result.getInt("backendUid"));
        assertTrue(result.optBoolean("permissionGranted"));
        IShizukuUserService first = InternalAdbBroker.connect(context, 1000);
        IShizukuUserService second = InternalAdbBroker.connect(context, 1000);
        assertEquals(first.asBinder(), second.asBinder());
        // The shell transport already reached EOF; this runs through the durable broker.
        IShizukuProcess process = first.start(new String[]{"/system/bin/sh", "-c", "id -u"}, null, null, true, new Binder());
        try {
            String output;
            try (InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(process.stdout())) { output = read(input); }
            long end = SystemClock.elapsedRealtime() + 3000;
            while (process.exitValue() == Integer.MIN_VALUE && SystemClock.elapsedRealtime() < end) Thread.sleep(20);
            assertEquals(0, process.exitValue());
            assertEquals("2000", output.trim());
        } finally { process.destroy(); }
        CountDownLatch died = new CountDownLatch(1);
        android.os.IBinder.DeathRecipient death = died::countDown;
        first.asBinder().linkToDeath(death, 0);
        try {
            InternalAdbBroker.stop(context);
            assertFalse(InternalAdbBroker.status(context).optBoolean("available"));
            assertTrue("停止必须在5秒内回收shell broker进程", died.await(5, TimeUnit.SECONDS));
            assertFalse(first.asBinder().isBinderAlive());
            assertFalse(InternalAdbBroker.status(context).optBoolean("stopping"));
        } finally { first.asBinder().unlinkToDeath(death, 0); }
    }

    @Test public void appUidCannotForgeShellAttachEvenWithCorrectToken() {
        AtomicReference<Bundle> rejected = new AtomicReference<>();
        JSONObject result = InternalAdbBroker.activate(context, (command, timeout) -> {
            Matcher matcher = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}").matcher(command);
            assertTrue(matcher.find());
            Bundle request = new Bundle(); request.putString("token", matcher.group());
            request.putInt("appUid", context.getApplicationInfo().uid); request.putInt("backendUid", 2000);
            request.putBinder("service", new Binder());
            rejected.set(context.getContentResolver().call(Uri.parse("content://" + context.getPackageName() + ".shizuku.exec"), "internal_attach", null, request));
        }, 400);
        assertNotNull("transport必须实际尝试交接", rejected.get());
        assertNull("必须核验Binder真实调用者UID", rejected.get().getBinder("owner"));
        assertFalse(result.optBoolean("active"));
        assertFalse(result.optBoolean("available"));
        assertTrue("激活失败不能偷偷切回其他后端", InternalAdbBroker.isSelected(context));
    }

    @Test public void stoppingAnActiveJobReapsItsShellProcessGroup() throws Exception {
        JSONObject result = InternalAdbBroker.activate(context, (command, timeout) -> shell(command), 10_000);
        assertTrue(result.toString(), result.optBoolean("available"));
        IShizukuUserService service = InternalAdbBroker.connect(context, 1000);
        IShizukuProcess process = service.start(new String[]{"/system/bin/sh", "-c",
                "sleep 60 & child=$!; printf '%s:%s\\n' \"$$\" \"$child\"; wait"}, null, null, true, new Binder());
        CountDownLatch died = new CountDownLatch(1);
        android.os.IBinder.DeathRecipient death = died::countDown;
        service.asBinder().linkToDeath(death, 0);
        try {
            String line;
            try (BufferedReader output = new BufferedReader(new InputStreamReader(
                    new ParcelFileDescriptor.AutoCloseInputStream(process.stdout()), StandardCharsets.UTF_8))) {
                line = output.readLine();
            }
            assertNotNull("命令进程必须先启动", line);
            String[] pids = line.split(":"); assertEquals(line, 2, pids.length);
            for (String pid : pids) assertTrue(Integer.parseInt(pid) > 1);
            InternalAdbBroker.stop(context);
            assertTrue("运行中任务停止后broker必须在5秒内真正退出", died.await(5, TimeUnit.SECONDS));
            for (String pid : pids) {
                String state = shell("if [ -r /proc/" + pid + "/stat ]; then cut -d ' ' -f 3 /proc/" + pid + "/stat; else echo gone; fi").trim();
                assertTrue("停止后仍有运行中的命令进程 " + pid + ":" + state, "gone".equals(state) || "Z".equals(state));
            }
            assertFalse(InternalAdbBroker.status(context).optBoolean("stopping"));
        } finally {
            try { process.destroy(); } catch (android.os.RemoteException ignored) { }
            service.asBinder().unlinkToDeath(death, 0);
        }
    }

    @Test public void timedOutBootstrapCannotAttachLater() throws Exception {
        AtomicReference<String> lateCommand = new AtomicReference<>();
        JSONObject result = InternalAdbBroker.activate(context, (command, timeout) -> lateCommand.set(command), 200);
        assertFalse(result.optBoolean("available"));
        assertNotNull(lateCommand.get());
        shell(lateCommand.get());
        Thread.sleep(500);
        assertFalse("超时后到达的Binder不得复活租约", InternalAdbBroker.status(context).optBoolean("active"));
        assertTrue(InternalAdbBroker.isSelected(context));
        try { InternalAdbBroker.connect(context, 100); fail("未激活不得回落"); }
        catch (IOException expected) { }
    }

    @Test public void shellCannotFetchTheAppOnlyServiceBinderOrChangeSelection() throws Exception {
        String authority = "content://" + context.getPackageName() + ".shizuku.exec";
        String status = shell("content call --uri " + authority + " --method internal_get 2>&1");
        assertTrue(status, status.contains("SecurityException"));
        String selection = shell("content call --uri " + authority + " --method internal_select --extra selected:b:true 2>&1");
        assertTrue(selection, selection.contains("SecurityException"));
        assertEquals(originalSelection, InternalAdbBroker.isSelected(context));
    }

    @Test public void uiThreadCanReadStatusButCannotWaitForAConnection() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            assertEquals("internal-adb", InternalAdbBroker.status(context).optString("provider"));
            try { InternalAdbBroker.connect(context, 30_000); fail("UI等待被接受"); }
            catch (IOException expected) { assertTrue(expected.getMessage().contains("工作线程")); }
        });
    }

    private static String shell(String command) throws IOException {
        // UiAutomation uses Runtime.exec(String), which does not parse shell quoting.
        // Send the private script through stdin so even platform command-error logs
        // contain only /system/bin/sh, never the one-use token (encoded or plaintext).
        UiAutomation automation = InstrumentationRegistry.getInstrumentation()
                .getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        ParcelFileDescriptor[] pipes = automation.executeShellCommandRw("/system/bin/sh");
        try (InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(pipes[0])) {
            try (OutputStream output = new ParcelFileDescriptor.AutoCloseOutputStream(pipes[1])) {
                output.write((command + "\n").getBytes(StandardCharsets.UTF_8));
            }
            return read(input);
        }
    }

    private static String read(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096]; int count;
        while ((count = input.read(buffer)) != -1) {
            if (output.size() + count > 65536) throw new IOException("测试输出超过上限");
            output.write(buffer, 0, count);
        }
        return new String(output.toByteArray(), StandardCharsets.UTF_8);
    }
}
