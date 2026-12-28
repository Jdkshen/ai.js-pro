package com.stardust.autojs.runtime.api;

import com.stardust.autojs.execution.ScriptDisplayKey;
import org.junit.Test;
import static com.stardust.autojs.runtime.api.DisplayShellCommand.Op.*;
import static org.junit.Assert.*;

public class DisplayShellCommandTest {
    private static DisplayShellCommand parse(String command) {
        return DisplayShellCommand.parse(command, 12);
    }

    private static void reject(String... commands) {
        for (String command : commands) {
            try {
                parse(command);
                fail("Should reject: " + command);
            } catch (IllegalArgumentException expected) {
                assertTrue(expected.getMessage().startsWith("VD_"));
            }
        }
    }

    @Test public void actionsStayBoundToTheOwnedDisplay() {
        DisplayShellCommand cmd = parse("/system/bin/input touchscreen -d 12 tap '51' '72'");
        assertEquals(TAP, cmd.op);
        assertArrayEquals(new int[]{51, 72}, cmd.numbers);
        assertArrayEquals(new int[]{10, 20, 10, 20, 500}, parse("input press 10 20").numbers);
        assertArrayEquals(new int[]{10, 20, 10, 20, 900}, parse("input press 10 20 900").numbers);
        assertArrayEquals(new int[]{10, 20, 30, 40, 300}, parse("input swipe 10 20 30 40").numbers);
        assertArrayEquals(new int[]{10, 20, 30, 40, 500}, parse("input swipe '10' '20' '30' '40' '500'").numbers);
        assertEquals("home", parse("input keyevent 3").value);
        assertEquals("back", parse("input keyevent KEYCODE_BACK").value);
        assertEquals("enter", parse("input keyevent ENTER").value);
        assertEquals("del", parse("input keyevent 67").value);
        assertEquals("名字 A B", parse("input text \"名字 A%sB\"").value);
        assertEquals("演示 截屏.png", parse("screencap -p '演示 截屏.png'").value);
    }

    @Test public void launchIsRestrictedToLauncherSyntax() {
        assertEquals(COMPONENT, parse("am start --display 12 -n com.example.app/.Main").op);
        assertEquals("com.example.app/.Main", parse("am start -a android.intent.action.MAIN " +
                "-c android.intent.category.LAUNCHER -n com.example.app/.Main").value);
        assertEquals(LAUNCH, parse("am start -p com.example.app").op);
        reject("am start -n com.example", "am start -p com.example/.Main", "am start -n com.example/.A/.B",
                "am start -a android.settings.SETTINGS", "am start -n com.example/.A --user 10",
                "am start --display 12 --display 12 com.example", "am force-stop com.example");
    }

    @Test public void dpadKeysRoundTripOnlyToTheRequestedDisplay() {
        String[] directions = {"up", "down", "left", "right", "center"};
        for (int i = 0; i < directions.length; i++) {
            String wire = "dpad_" + directions[i];
            String label = wire.toUpperCase(java.util.Locale.ROOT);
            for (String token : new String[]{String.valueOf(19 + i), wire, "KEYCODE_" + label}) {
                DisplayShellCommand cmd = parse("input -d 12 keyevent " + token);
                assertEquals(KEY, cmd.op);
                assertEquals(wire, cmd.value);
                ScriptDisplayKey key = ScriptDisplayKey.fromWire(cmd.value);
                assertNotNull(key);
                assertEquals("input -d 12 keyevent KEYCODE_" + label, key.command(12));
                for (int id : new int[]{0, -1}) {
                    try {
                        key.command(id);
                        fail("Accepted an invalid display");
                    } catch (IllegalArgumentException expected) {
                        assertEquals("VD_INVALID_DISPLAY", expected.getMessage());
                    }
                }
            }
        }
    }

    @Test public void otherKeysCannotBecomeBackOrEscapeToTheDefaultDisplay() {
        for (int code = 0; code <= 512; code++) {
            boolean supported = code == 3 || code == 4 || code == 66 || code == 67 ||
                    (code >= 19 && code <= 23);
            assertEquals("code " + code, supported, ScriptDisplayKey.fromInput(String.valueOf(code)) != null);
        }
        for (String name : new String[]{"volume_up", "volume_down", "power", "menu", "camera",
                "dpad_up_left", "dpad_center;id", "unknown", ""}) {
            assertNull(ScriptDisplayKey.fromWire(name));
            reject("input keyevent " + name, "input keyevent KEYCODE_" + name);
        }
        assertNull(ScriptDisplayKey.fromWire(null));
        assertNull(ScriptDisplayKey.fromWire("19"));
        reject("input -d 0 keyevent 19", "input -d 11 keyevent DPAD_CENTER",
                "input keyevent 23 26", "input keyevent 1", "input keyevent 82",
                "input keyevent 24", "input keyevent 25", "input keyevent 26", "input keyevent 27");
    }

    @Test public void noArbitraryCommandsOrDisplayChanges() {
        reject(null, "", " ", "id", "su -c id", "input -d 0 tap 1 2", "input -d 2 keyevent BACK",
                "input tap 1 2 &", "input tap 1 2; id", "input tap 1 2\nid", "input text $(id)",
                "input text 'a|b'", "input text a b", "input text 'ok'bad", "input text \"ok",
                "input press", "input keyevent POWER", "input keyevent 66 4", "input keyevent 26",
                "input tap -1 1", "input tap 1 2147483648", "input swipe 1 2 3 4 60001",
                "am start --display 0 -n com.example/.Main", "screencap -d 12 -p test.png",
                "screencap -p test.jpg", "screencap -p > test.png", "screencap -p");
    }
}
