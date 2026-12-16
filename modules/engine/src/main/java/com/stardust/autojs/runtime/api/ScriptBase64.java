package com.stardust.autojs.runtime.api;

import android.util.Base64;
import androidx.annotation.Keep;
import java.nio.charset.Charset;

/** Avoid passing Java byte[] through a string/JS proxy (including embedded NUL). */
@Keep
public final class ScriptBase64 {
    private ScriptBase64() {}

    public static String encode(String text, String charset) {
        return Base64.encodeToString(text.getBytes(Charset.forName(charset)), Base64.NO_WRAP);
    }

    public static String decode(String text, String charset) {
        return new String(Base64.decode(text, Base64.NO_WRAP), Charset.forName(charset));
    }
}
