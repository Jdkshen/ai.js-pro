package com.stardust.autojs.runtime.api;

import org.junit.Test;

import static com.stardust.autojs.runtime.api.AdbSplitScreen.state;
import static com.stardust.autojs.runtime.api.AdbSplitScreen.target;
import static org.junit.Assert.assertEquals;

/** Reduced dumpsys fixtures. No Android services or real tasks are touched. */
public class AdbSplitScreenTest {
    private static final String FOCUS = "  mTopFocusedDisplayId=0\n"
            + "  mCurrentFocus=Window{1ac u0 org.example.primary/.Main}\n";
    private static final String PRIMARY = "Display #0 (activities from top to bottom):\n";
    private static final String SECONDARY = "Display #11 (activities from top to bottom):\n";
    private static final String TASK = "  * Task{78e #125 type=standard A=10215:org.example.primary"
            + " visible=true visibleRequested=true mode=fullscreen translucent=false}\n";
    private static final String ACTIVITY =
            "    topResumedActivity=ActivityRecord{afd u0 org.example.primary/.Main t125}\n";
    private static final String CURRENT = FOCUS + PRIMARY + TASK + ACTIVITY;

    private static String stages(boolean active, boolean visible) {
        return "    SplitScreenController\n"
                + "      StageCoordinator mDisplayId=0\n"
                + "        isSplitActive=" + active + "\n"
                + "        isSplitVisible=" + visible + "\n";
    }

    @Test public void enterAndExitUseDifferentWindowModes() {
        assertEquals(125, target(CURRENT, false));
        assertEquals(-1, target(CURRENT, true));
        String split = CURRENT.replace("fullscreen", "multi-window");
        assertEquals(125, target(split, true));
        assertEquals(-1, target(split, false));
        assertEquals(-1, target(CURRENT.replace("fullscreen", "freeform"), false));
    }

    @Test public void ignoresOtherDisplaysEvenForSamePackage() {
        String other = SECONDARY + (TASK + ACTIVITY).replace("125", "999");
        assertEquals(125, target(FOCUS + other + PRIMARY + TASK + ACTIVITY, false));
        assertEquals(125, target(CURRENT + other, false));
        assertEquals(-1, target(FOCUS + other, false));
        assertEquals(-1, target(FOCUS + PRIMARY + TASK + SECONDARY + ACTIVITY, false));
        assertEquals(-1, target(FOCUS + PRIMARY + ACTIVITY + SECONDARY + TASK, false));
    }

    @Test public void requiresUnambiguousFocusedPrimaryTask() {
        assertEquals(-1, target(CURRENT.replace("DisplayId=0", "DisplayId=11"), false));
        assertEquals(-1, target(CURRENT.replace("DisplayId=0", "DisplayId=01"), false));
        assertEquals(-1, target(FOCUS.replace("org.example.primary", "org.example.other")
                + PRIMARY + TASK + ACTIVITY, false));
        assertEquals(-1, target(FOCUS.replace("u0", "u10") + PRIMARY + TASK + ACTIVITY, false));
        assertEquals(-1, target(CURRENT + ACTIVITY.replace("t125", "t126"), false));
        assertEquals(125, target(CURRENT + ACTIVITY.replace("org.example.primary", "org.example.other")
                .replace("t125", "t126"), false));
    }

    @Test public void refusesNonStandardHiddenOrMismatchedTasks() {
        assertEquals(-1, target(CURRENT.replace("standard", "home"), false));
        assertEquals(-1, target(CURRENT.replace("visible=true", "visible=false"), false));
        assertEquals(-1, target(CURRENT.replace("#125", "#1250"), false));
        assertEquals(-1, target(CURRENT.replace("125", "9876543210"), false));
        assertEquals(-1, target(CURRENT.replace("125", "125;exit"), false));
    }

    @Test public void rejectsMoreThanOneWindowFocusRecord() {
        assertEquals(-1, target(CURRENT + "  mCurrentFocus=Window{b39 u0 org.example.secondary/.Main}\n", false));
        assertEquals(-1, target(CURRENT + "  mCurrentFocus=null\n", false));
    }

    @Test public void refusesMissingOrTruncatedDumpFields() {
        assertEquals(-1, target("", false));
        assertEquals(-1, target(PRIMARY + TASK + ACTIVITY, false));
        assertEquals(-1, target(FOCUS + PRIMARY + TASK, false));
        assertEquals(-1, target(FOCUS + PRIMARY + ACTIVITY, false));
        assertEquals(-1, target(CURRENT.substring(0, CURRENT.indexOf("t125}") + 3), false));
    }

    @Test public void acceptsOnlyStableStages() {
        assertEquals(0, state(stages(false, false)));
        assertEquals(1, state(stages(true, true)));
        assertEquals(-1, state(stages(false, true)));
        assertEquals(-1, state(stages(true, false)));
    }

    @Test public void rejectsConflictingFlagsOnOneCoordinator() {
        assertEquals(-1, state(stages(true, true) + "        isSplitActive=false\n"));
        assertEquals(-1, state(stages(false, false) + "        isSplitVisible=true\n"));
    }

    @Test public void rejectsUnknownStateAndAdditionalCoordinators() {
        String active = stages(true, true);
        String secondary = active.replace("mDisplayId=0", "mDisplayId=11");
        assertEquals(-1, state(""));
        assertEquals(-1, state(secondary));
        assertEquals(-1, state(active + secondary));
        assertEquals(-1, state(active + stages(false, false)));
        assertEquals(-1, state(active.replace("isSplitActive=true", "isSplitActive=unknown")));
        assertEquals(-1, state(active.replace("isSplitVisible=true", "visible=true")));
        assertEquals(-1, state(active.replace("StageCoordinator", "OemSplitController")));
    }
}
