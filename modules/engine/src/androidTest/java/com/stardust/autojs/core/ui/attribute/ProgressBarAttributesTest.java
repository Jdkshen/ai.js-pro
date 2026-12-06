package com.stardust.autojs.core.ui.attribute;

import android.os.Build;
import android.widget.SeekBar;

import androidx.test.InstrumentationRegistry;
import androidx.test.runner.AndroidJUnit4;

import com.stardust.autojs.core.ui.ViewExtras;
import com.stardust.autojs.core.ui.inflater.DynamicLayoutInflater;
import com.stardust.autojs.core.ui.inflater.ResourceParser;
import com.stardust.autojs.core.ui.inflater.util.Drawables;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.HashMap;
import java.util.concurrent.FutureTask;

import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeTrue;

@RunWith(AndroidJUnit4.class)
public class ProgressBarAttributesTest {

    @Test
    public void appliesXmlBoundsBeforeProgressAndSupportsRuntimeAttributes() throws Exception {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O);
        onMainThread(() -> {
            DynamicLayoutInflater inflater = inflater();
            SeekBar bar = (SeekBar) inflater.inflate("<seekbar progress=\"170\" min=\"150\" "
                    + "max=\"220\" secondaryProgress=\"300\"/>");
            assertEquals(150, bar.getMin());
            assertEquals(220, bar.getMax());
            assertEquals(170, bar.getProgress());
            assertEquals(220, bar.getSecondaryProgress());

            ViewAttributes attrs = ViewExtras.getViewAttributes(bar, inflater.getResourceParser());
            attrs.get("min").set("160");
            attrs.get("progress").set("1");
            assertEquals("160", attrs.get("min").get());
            assertEquals("160", attrs.get("progress").get());

            HashMap<String, String> lowerRange = new HashMap<>();
            lowerRange.put("android:min", "-50");
            lowerRange.put("android:max", "-10");
            lowerRange.put("android:progress", "-30");
            inflater.applyAttributes(inflater.newInflateContext(), bar, lowerRange, null);
            assertEquals(-50, bar.getMin());
            assertEquals(-10, bar.getMax());
            assertEquals(-30, bar.getProgress());
        });
    }

    @Test
    public void zeroMinimumRemainsAvailableBeforeNativeMinApi() throws Exception {
        onMainThread(() -> {
            DynamicLayoutInflater inflater = inflater();
            SeekBar bar = (SeekBar) inflater.inflate("<seekbar min=\"0\" max=\"25\" progress=\"5\"/>");
            ViewAttributes attrs = ViewExtras.getViewAttributes(bar, inflater.getResourceParser());
            assertEquals("0", attrs.get("min").get());
            assertEquals(25, bar.getMax());
            assertEquals(5, bar.getProgress());
        });
    }

    private static DynamicLayoutInflater inflater() {
        DynamicLayoutInflater inflater = new DynamicLayoutInflater(new ResourceParser(new Drawables()));
        inflater.setContext(InstrumentationRegistry.getTargetContext());
        return inflater;
    }

    private static void onMainThread(Runnable action) throws Exception {
        FutureTask<Void> task = new FutureTask<>(action, null);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(task);
        task.get();
    }
}
