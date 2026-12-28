package com.stardust.autojs.runtime.api;

import android.content.Context;
import android.graphics.Bitmap;

import com.stardust.autojs.execution.ScriptUiDisplay;
import com.stardust.autojs.runtime.exception.ScriptInterruptedException;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/** A per-run command adapter. Never starts a shell or falls back to the default display. */
public final class DisplayShell extends AbstractShell {
    private final ScriptUiDisplay display;
    private final String directory;

    public DisplayShell(Context context, ScriptUiDisplay display, String directory) {
        // AbstractShell(Context, ...) probes a physical input device. Do not supply context to super.
        super(false);
        mContext = context;
        this.display = display;
        this.directory = directory;
    }

    @Override protected void init(String command) { }
    @Override public void exit() { }
    @Override public void exitAndWaitFor() { }

    // The legacy Rhino helpers have no exit code, so surface failures to the script.
    @Override public void exec(String command) {
        Result result = execute(mContext, display, directory, command);
        if (result.code != 0) throw new IllegalStateException(result.error);
    }

    @Override public void Input(String text) {
        if (!display.text(mContext, text)) throw new IllegalStateException("VD_TEXT_FAILED");
    }

    @Override public void Screencap(String path) {
        exec("screencap -p \"" + path + "\"");
    }

    public static Result execute(Context context, ScriptUiDisplay display, String directory, String command) {
        Result result = new Result();
        result.result = "";
        result.error = "";
        try {
            DisplayShellCommand cmd = DisplayShellCommand.parse(command, display.getId());
            int[] n = cmd.numbers;
            boolean ok;
            switch (cmd.op) {
                case TAP: ok = display.tap(context, n[0], n[1]); break;
                case SWIPE: ok = display.swipe(context, n[0], n[1], n[2], n[3], n[4]); break;
                case KEY: ok = display.key(context, cmd.value); break;
                case TEXT: ok = display.text(context, cmd.value); break;
                case LAUNCH: ok = display.launch(context, cmd.value); break;
                case COMPONENT: ok = display.launchComponent(context, cmd.value); break;
                case PNG:
                    savePng(context, display, directory, cmd.value);
                    ok = true;
                    break;
                default: throw new UnsupportedOperationException("VD_SHELL_UNSUPPORTED");
            }
            if (!ok) throw new IllegalStateException("VD_ACTION_FAILED");
            result.code = 0;
        } catch (Exception error) {
            if (ScriptInterruptedException.causedByInterrupted(error)) throw new ScriptInterruptedException(error);
            result.code = -1;
            result.error = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
        }
        return result;
    }

    private static void savePng(Context context, ScriptUiDisplay display, String directory, String path) throws IOException {
        File target = new File(path);
        if (!target.isAbsolute()) {
            if (directory == null || !new File(directory).isAbsolute()) throw new IOException("VD_MISSING_CWD");
            target = new File(directory, path);
        }
        File parent = target.getParentFile();
        if (parent == null || !parent.isDirectory() || target.isDirectory()) throw new IOException("VD_INVALID_PNG_PATH");
        Bitmap image = display.capture(context);
        File temp = null;
        try {
            temp = File.createTempFile(".vd-shot-", ".tmp", parent);
            try (FileOutputStream output = new FileOutputStream(temp)) {
                if (!image.compress(Bitmap.CompressFormat.PNG, 100, output)) throw new IOException("VD_PNG_ENCODE_FAILED");
            }
            display.checkAvailable(context);
            if (temp.length() <= 0 || !temp.renameTo(target)) throw new IOException("VD_PNG_WRITE_FAILED");
            temp = null;
        } finally {
            image.recycle();
            if (temp != null) temp.delete();
        }
    }
}
