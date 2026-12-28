package com.jdkshen.aijspro.flutterpoc.scriptproc;

import com.jdkshen.aijspro.log.ConsoleLogBuffer;
import com.jdkshen.aijspro.flutterpoc.scriptproc.HostConsoleSink.Entry;

import java.util.List;

/** Limits the variable-size part of a liveLogs reply, outside the ring buffer lock. */
public final class FlutterLogWindow {
    private static final int MAX_BYTES = 1024 * 1024;
    public final List<Entry> entries;
    public final long version;
    public final boolean more;
    public final boolean truncated;

    public FlutterLogWindow(ConsoleLogBuffer.Page<Entry> page, long since, boolean textOnly) {
        boolean tail = page.reset || since == 0;
        int size = page.entries.size();
        int count = 0;
        long remaining = MAX_BYTES;
        while (count < size) {
            Entry row = page.entries.get(tail ? size - 1 - count : count);
            // JSON escaping uses at most six bytes per UTF-16 unit. Include the
            // optional duplicate structured row and reserve space for metadata.
            long chars = (long) row.name.length() + row.token.length() + row.line.length();
            long bytes = (textOnly ? 48 : 256) + chars * (textOnly ? 6 : 12);
            if (bytes > remaining) {
                // The sink already caps a single line at 64 KiB characters. Fail
                // explicitly if malformed names or tokens ever exceed the budget.
                if (count == 0) throw new IllegalStateException("单条日志超出传输上限");
                break;
            }
            remaining -= bytes;
            count++;
        }
        entries = tail ? page.entries.subList(size - count, size) : page.entries.subList(0, count);
        version = !tail && count < size ? entries.get(count - 1).seq : page.version;
        more = page.more || (!tail && count < size);
        truncated = page.truncated || (tail && count < size);
    }
}
