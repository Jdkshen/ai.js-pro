package com.stardust.autojs.core.pref

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ScriptSettingsTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun builtinsHaveStableIdentities() {
        listOf(
            listOf("stable_mode", "stableMode", "key_stable_mode"),
            listOf("enable_accessibility_service_by_root", "enableAccessibilityServiceByRoot", "key_enable_accessibility_service_by_root"),
            listOf("not_show_console", "noConsoleOnLaunch", "key_dont_show_main_activity", "notShowConsole"),
            listOf("stop_all_on_volume_up", "stopAllOnVolumeUp", "key_use_volume_control_running"),
            listOf("foreground_service", "foregroundService", "key_foreground_service")
        ).forEach { names ->
            for (name in names) {
                assertFalse(ScriptSettings.isCustom(name))
                assertEquals(names[0], ScriptSettings.canonical(name))
                assertEquals(names[1], ScriptSettings.nodeName(name))
                assertEquals(names[0], ScriptSettings.canonical(" " + name.uppercase() + " "))
            }
        }
    }

    @Test fun customBooleanKeysAreExactAndSurviveReopen() {
        val a = ScriptBooleanPrefs(tmp.root)
        val b = ScriptBooleanPrefs(tmp.root)
        assertFalse(a.get("stayAwake"))
        b.set("stayAwake", true)
        assertTrue(a.get("stayAwake"))
        for (key in listOf("stay_awake", "stayawake", "StayAwake", " stayAwake ")) {
            assertFalse(a.get(key))
        }
        assertTrue(ScriptBooleanPrefs(tmp.root).get("stayAwake"))
        a.set("stayAwake", false)
        assertFalse(b.get("stayAwake"))
    }

    @Test fun flagsNeverAddressHostStoreOrFiles() {
        val host = CrossProcessPrefs(FileCrossProcessPrefsStore(File(tmp.root, "pref-sync")), "aijspro-settings.pref")
        val flags = ScriptBooleanPrefs(tmp.root)
        val key = "key_cross_process_prefs_enabled"
        host.put(key, true)
        assertFalse(flags.get(key))
        flags.set(key, false)
        assertTrue(host.boolean(key))
        for (name in listOf("../abc", "示例.自定义", "a\nb\u0001c", "key_script_dir_path")) {
            flags.set(name, true)
            assertTrue(ScriptBooleanPrefs(tmp.root).get(name))
            assertNull(host.string(name))
        }
        assertFalse(File(tmp.root, "abc").exists())
    }

    @Test fun emptyAndReservedKeysCannotReachScriptStore() {
        val flags = ScriptBooleanPrefs(tmp.root)
        for (key in listOf(null, "", " \t", "stableMode", "key_dont_show_main_activity", "foreground_service")) {
            try {
                flags.set(key, true)
                fail("accepted $key")
            } catch (expected: IllegalArgumentException) { }
            try {
                flags.get(key)
                fail("accepted $key")
            } catch (expected: IllegalArgumentException) { }
        }
        assertFalse(File(tmp.root, "pref-sync").exists())
    }

    @Test fun interleavedWritersDoNotDropFlags() {
        val a = ScriptBooleanPrefs(tmp.root)
        val b = ScriptBooleanPrefs(tmp.root)
        assertFalse(b.get("first"))
        a.set("first", true)
        b.set("second", true)
        assertTrue(b.get("first"))
        assertTrue(a.get("second"))
        a.set("first", false)
        assertFalse(b.get("first"))
        assertTrue(b.get("second"))
    }
}
