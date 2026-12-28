package com.jdkshen.aijspro.adbkeepalive;

/** Stable bridge and IPC names. The timer is owned by the broker, never by a script. */
public enum KeepAliveMode {
    ECO("eco", 30_000L), SMART("smart", 900_000L), CONTINUOUS("continuous", 0L);

    public final String id;
    public final long idleMillis;

    KeepAliveMode(String id, long idleMillis) {
        this.id = id;
        this.idleMillis = idleMillis;
    }

    public static KeepAliveMode parse(String id) {
        for (KeepAliveMode value : values()) if (value.id.equals(id)) return value;
        throw new IllegalArgumentException("未知的内置 ADB 保活模式");
    }

    /** Read the selected mode independently of the current service session. */
    public static KeepAliveMode restore(String saved) {
        for (KeepAliveMode value : values()) if (value.id.equals(saved)) return value;
        return ECO;
    }

    /** No unlimited idle time without a confirmed, visible foreground notification. */
    public KeepAliveMode effective(boolean notificationVisible) {
        return this == CONTINUOUS && !notificationVisible ? ECO : this;
    }
}
