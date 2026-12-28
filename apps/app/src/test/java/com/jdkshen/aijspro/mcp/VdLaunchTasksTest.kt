package com.jdkshen.aijspro.mcp

import com.jdkshen.aijspro.mcp.VdLaunchTasks.Resume
import org.junit.Assert.*
import org.junit.Test

class VdLaunchTasksTest {
    private val hidden = """
        RootTask id=41 bounds=[0,0][1080,2248] displayId=0 userId=0
          taskId=41: foo/foo.Main bounds=[] userId=0 visible=true
        RootTask id=42 bounds=[0,0][720,1591] displayId=19 userId=0
          taskId=42: foo/foo.Main bounds=[] userId=0 visible=false topActivity=ComponentInfo{foo/foo.Detail}
    """.trimIndent()
    private val shown = hidden.replace("visible=false", "visible=true")
    private fun plan(dump: String) = VdLaunchTasks.plan(dump, "foo/.Main", 0, 19, strict = true)

    @Test fun foregroundTaskWithNestedPageNeedsNoIntentOrFocus() {
        assertEquals(Resume.VISIBLE, VdLaunchTasks.resume(42, { plan(shown) }) { error("unexpected focus") })
    }

    @Test fun focusesTheSecondaryTaskJustOnceAndWaitsForItsOwnPage() {
        val reads = listOf(hidden, hidden, shown).iterator()
        val focused = mutableListOf<Int>()
        assertEquals(Resume.VISIBLE, VdLaunchTasks.resume(42, { plan(reads.next()) }) { focused.add(it) })
        assertEquals(listOf(42), focused)
    }

    @Test fun oldStackFormatWithSharedVisibilityRequiresMatchingTopApp() {
        val legacy = shown.replace("RootTask ", "Stack ")
        assertTrue(plan(legacy).visible)
        assertFalse(plan(legacy.replace("foo/foo.Detail", "other/other.Main")).visible)
    }

    @Test fun refusesMovedClosedReplacedAndWrongProfileBeforeFocus() {
        for (stale in listOf(
            hidden.replace("displayId=19", "displayId=0"),
            hidden.substringBefore("RootTask id=42"),
            hidden.replace("taskId=42", "taskId=142"),
            hidden.replace("userId=0 visible=false", "userId=999 visible=false"),
            hidden.replace("foo/foo.Main bounds=[] userId=0 visible=false", "foo/foo.Other bounds=[] userId=0 visible=false")
        )) {
            assertEquals(Resume.CHANGED, VdLaunchTasks.resume(42, { plan(stale) }) { error("unsafe focus") })
        }
    }

    @Test fun refusesUnrecognizedOutputAndAmbiguousDocumentTasks() {
        for (dump in listOf("unknown", "taskId=42: foo/foo.Main userId=0 visible=false",
            hidden.replace("displayId=19", "display=19"),
            hidden + "\n  taskId=43: foo/.Main bounds=[] userId=0 visible=true")) {
            assertEquals(Resume.UNAVAILABLE, VdLaunchTasks.resume(42, { plan(dump) }) { error("unsafe focus") })
        }
    }

    @Test fun refusedCommandOrNoVisibleChangeIsNotSuccess() {
        assertEquals(Resume.UNSUPPORTED, VdLaunchTasks.resume(42, { plan(hidden) }) { false })
        var reads = 0
        assertEquals(Resume.UNCONFIRMED, VdLaunchTasks.resume(42, { reads++; plan(hidden) }) { true })
        assertEquals(4, reads)
        val changed = listOf(hidden, shown.replace("taskId=42", "taskId=90")).iterator()
        assertEquals(Resume.CHANGED, VdLaunchTasks.resume(42, { plan(changed.next()) }) { true })
    }

    @Test fun unknownLaunchModeDoesNotRiskReparentingTheMainTask() {
        val onlyMain = hidden.substringBefore("RootTask id=42")
        assertTrue(plan(onlyMain).conflict)
        assertTrue(plan("launchMode=LAUNCH_SINGLE_TASK\n$onlyMain").conflict)
        assertFalse(plan("launchMode=LAUNCH_MULTIPLE\n$onlyMain").conflict)
        assertFalse(VdLaunchTasks.plan(onlyMain, "foo/.Main", 0, 19).conflict)
    }
    @Test fun pluginDoesNotReuseOrDuplicateOtherScreenTasks() {
        val both = "launchMode=0\n" + hidden
        fun check(input: String) = VdLaunchTasks.plan(input, "foo/.Main", 0, 19, strict = true, plugin = true)
        assertTrue(check(both).conflict)
        assertTrue(check(both.replaceFirst("foo/foo.Main", "foo/.Splash")).conflict)
        assertTrue(check(both.replaceFirst("foo/foo.Main", "app/.Parent")
            .replaceFirst("visible=true", "visible=true topActivity=ComponentInfo{foo/.Other}")).conflict)
        assertEquals(42, check(both.replaceFirst("foo/foo.Main", "foo.other/.Splash")).reuse)
        assertEquals(42, VdLaunchTasks.plan(both, "foo/.Main", 0, 19, strict = true).reuse)
    }

    @Test fun staleTaskOnRemovedDisplayDoesNotBlockLaunchOnLiveDisplay() {
        val dead = "launchMode=LAUNCH_SINGLE_TASK\n" +
            hidden.substringBefore("RootTask id=42").replace("displayId=0", "displayId=112")
        // Baseline: a task on another display conflicts when we cannot classify that display.
        assertTrue(VdLaunchTasks.plan(dead, "foo/.Main", 0, 19, strict = true).conflict)
        // The stopped/recreated virtual display 112 is gone: ignore its orphaned task.
        assertFalse(VdLaunchTasks.plan(dead, "foo/.Main", 0, 19, strict = true,
            liveDisplays = setOf(0, 19)).conflict)
        // A task on a display that still exists must keep the existing single-task guard.
        assertTrue(VdLaunchTasks.plan(dead, "foo/.Main", 0, 19, strict = true,
            liveDisplays = setOf(0, 19, 112)).conflict)
        assertFalse(VdLaunchTasks.plan(dead, "foo/.Main", 0, 19, strict = true, plugin = true,
            liveDisplays = setOf(0, 19)).conflict)
    }
}
