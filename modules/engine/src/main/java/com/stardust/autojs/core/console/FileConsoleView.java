package com.stardust.autojs.core.console;

import android.content.Context;
import android.util.AttributeSet;
import com.stardust.autojs.engine.node24.NodeUiLocalSession;

/** Compatibility name for project XML, using the application's shared console renderer. */
public class FileConsoleView extends ConsoleView {
    public FileConsoleView(Context context) { super(context); bind(); }
    public FileConsoleView(Context context, AttributeSet attrs) { super(context, attrs); bind(); }
    public FileConsoleView(Context context, AttributeSet attrs, int style) { super(context, attrs, style); bind(); }
    private void bind() {
        setInputEnabled(false);
        NodeUiLocalSession.bindConsoleView(this);
    }
}
