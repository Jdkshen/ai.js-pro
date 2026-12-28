package com.stardust.autojs.script;

import com.stardust.pio.PFiles;

import java.io.File;
import java.io.IOException;
import java.util.List;
import android.content.Context;
import android.graphics.Point;
import android.hardware.display.DisplayManager;
import android.view.Display;
import com.stardust.autojs.engine.AdbAutoRecording;
import com.stardust.autojs.runtime.exception.ScriptException;

/**
 * Created by Stardust on 2017/8/2.
 */

public class AutoFileSource extends ScriptSource {

    public static final String ENGINE = AutoFileSource.class.getName() + ".Engine";
    private final File mFile;
    private List<AdbAutoRecording.Tap> adbTaps;
    private int adbWidth, adbHeight;

    /** Snapshot the fully validated sequence before scheduling, never reopen a changed file. */
    public static AutoFileSource forAdb(File file, Context context) {
        AutoFileSource source = new AutoFileSource(file);
        Point size = defaultSize(context);
        try {
            source.adbTaps = AdbAutoRecording.read(file, size.x, size.y);
        } catch (IOException e) {
            throw new ScriptException("ADB .auto: " + e.getMessage(), e);
        }
        source.adbWidth = size.x;
        source.adbHeight = size.y;
        return source;
    }

    private static Point defaultSize(Context context) {
        DisplayManager dm = (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
        Display screen = dm == null ? null : dm.getDisplay(Display.DEFAULT_DISPLAY);
        if (screen == null || screen.getRotation() != android.view.Surface.ROTATION_0 ||
                screen.getState() != Display.STATE_ON) {
            throw new ScriptException("ADB .auto 需要主屏亮屏且处于默认方向");
        }
        Point size = new Point();
        screen.getRealSize(size);
        return size;
    }

    public void checkAdbScreen(Context context) {
        Point size = defaultSize(context);
        if (size.x != adbWidth || size.y != adbHeight) throw new ScriptException("ADB .auto 主屏尺寸已改变");
    }

    public List<AdbAutoRecording.Tap> getAdbTaps() {
        return adbTaps == null ? null : java.util.Collections.unmodifiableList(adbTaps);
    }

    public AutoFileSource(File file) {
        super(PFiles.getNameWithoutExtension(file.getAbsolutePath()));
        mFile = file;
    }

    public AutoFileSource(String path) {
        this(new File(path));
    }


    @Override
    public String getEngineName() {
        return ENGINE;
    }

    public File getFile() {
        return mFile;
    }

    @Override
    public String toString() {
        return mFile.toString();
    }
}
