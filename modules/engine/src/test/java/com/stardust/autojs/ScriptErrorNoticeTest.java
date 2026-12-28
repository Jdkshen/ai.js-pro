package com.stardust.autojs;

import org.junit.Test;
import java.util.Arrays;
import static org.junit.Assert.*;

public class ScriptErrorNoticeTest {
    @Test public void oversizedErrorNeverReachesToastOrSplitsACharacter() {
        assertNull(ScriptErrorNotice.summary(null));
        assertEquals("脚本错误", ScriptErrorNotice.summary("脚本错误"));
        char[] body = new char[610000];
        Arrays.fill(body, 'Z');
        assertEquals(256, ScriptErrorNotice.summary(new String(body)).length());
        assertEquals(new String(body, 0, 254) + "…",
                ScriptErrorNotice.summary(new String(body, 0, 254) + "🔥尾"));
    }
}
