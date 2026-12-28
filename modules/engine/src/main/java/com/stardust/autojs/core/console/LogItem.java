package com.stardust.autojs.core.console;

import androidx.annotation.Keep;

/** Read-only snapshot for script predicates. The writer keeps its numeric Android log level. */
@Keep
public final class LogItem {
    public final String level;
    public final String content;
    public final long time;

    LogItem(ConsoleImpl.LogEntry entry) {
        level = ConsoleLogStyle.levelName(entry.level);
        content = entry.content == null ? "" : entry.content.toString();
        time = entry.time;
    }

    public String getLevel() { return level; }
    public String getContent() { return content; }
    public long getTime() { return time; }
}
