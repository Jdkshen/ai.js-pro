package com.jdkshen.aijspro.ui.floating;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;

public class FloatingTaskPanelTest {
    @Test
    public void stopAllTargetsEachRunningTokenAndPreservesLaterStarts() throws Exception {
        JSONArray snapshot = new JSONArray()
                .put(task("script:rhino", "运行中"))
                .put(task("script:rhino", "运行中"))
                .put(task("native:quickjs", "运行中"))
                .put(task("node24:node", "运行中"))
                .put(task("timed:future", "定时任务"))
                .put(task("intent:broadcast", "事件任务"))
                .put(task("script:finished", "已结束"));
        Set<String> active = new LinkedHashSet<>(Arrays.asList("script:rhino", "native:quickjs",
                "node24:node", "timed:future", "intent:broadcast"));

        int notStopped = FloatingTaskPanel.stopSnapshot(snapshot, token -> {
            active.add("script:started-after-snapshot");
            return active.remove(token);
        });

        assertEquals(0, notStopped);
        assertEquals(new LinkedHashSet<>(Arrays.asList("timed:future", "intent:broadcast",
                "script:started-after-snapshot")), active);
    }

    @Test
    public void stopAllReportsAnUnacceptedTokenAndContinues() throws Exception {
        JSONArray snapshot = new JSONArray()
                .put(task("1", "运行中"))
                .put(task("script:second", "运行中"));
        Set<String> requested = new LinkedHashSet<>();

        int notStopped = FloatingTaskPanel.stopSnapshot(snapshot, token -> {
            requested.add(token);
            return !"1".equals(token);
        });

        assertEquals(1, notStopped);
        assertEquals(new LinkedHashSet<>(Arrays.asList("1", "script:second")), requested);
    }

    @Test
    public void stopAllFeedbackDistinguishesEmptyAcceptedAndRejectedRequests() {
        assertEquals("没有正在运行的脚本", FloatingTaskPanel.stopSummary(0, 0));
        assertEquals("已请求停止 2 个脚本", FloatingTaskPanel.stopSummary(2, 0));
        assertEquals("已请求停止 1 个脚本，1 个未提交", FloatingTaskPanel.stopSummary(2, 1));
        assertEquals("未能提交停止请求，请重试", FloatingTaskPanel.stopSummary(2, 2));
    }

    private static JSONObject task(String token, String status) throws Exception {
        return new JSONObject().put("token", token).put("detail", status).put("name", "same-path.js");
    }
}
