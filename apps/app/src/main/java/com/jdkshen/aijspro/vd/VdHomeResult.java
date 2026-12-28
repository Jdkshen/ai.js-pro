package com.jdkshen.aijspro.vd;

/** HOME dispatch and a visible home task are separate outcomes. */
final class VdHomeResult {
    private VdHomeResult() {}

    interface Probe {
        boolean current();
        boolean homeVisible();
        long now();
        void pause(long ms);
    }

    static String verify(String dispatch, Probe probe) {
        if (dispatch.startsWith("ERR")) return dispatch;
        final long until = probe.now() + 450;
        while (probe.current()) {
            boolean visible = probe.homeVisible();
            if (!probe.current()) break;
            if (visible) return "OK";
            long left = until - probe.now();
            if (left <= 0 || Thread.currentThread().isInterrupted()) {
                return "ERR VD_HOME_NOT_CONFIRMED";
            }
            probe.pause(Math.min(left, 50));
        }
        return "ERR VD_DISPLAY_CHANGED";
    }
}
