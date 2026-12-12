package com.stardust.autojs.core.ui.attribute;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.ContextThemeWrapper;
import android.view.View;

import androidx.test.InstrumentationRegistry;
import androidx.test.runner.AndroidJUnit4;

import com.google.android.material.slider.Slider;
import com.stardust.autojs.core.ui.ViewExtras;
import com.stardust.autojs.core.ui.inflater.DynamicLayoutInflater;
import com.stardust.autojs.core.ui.inflater.ResourceParser;
import com.stardust.autojs.core.ui.inflater.util.Drawables;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.HashMap;
import java.util.concurrent.FutureTask;

import static org.junit.Assert.assertEquals;

@RunWith(AndroidJUnit4.class)
public class SliderAttributesTest {
    private static final float EPSILON = 0.0001f;

    @Test
    public void logDialogSliderAcceptsItsScriptDefaultAndDraws() throws Exception {
        onMainThread(() -> {
            DynamicLayoutInflater inflater = inflater();
            Slider slider = (Slider) inflater.inflate("<com.google.android.material.slider.Slider "
                    + "id=\"messageMax\" stepSize=\"1\" value=\"1\" valueFrom=\"1\" valueTo=\"20\"/>");

            assertEquals(1f, slider.getValueFrom(), EPSILON);
            assertEquals(20f, slider.getValueTo(), EPSILON);
            assertEquals(1f, slider.getStepSize(), EPSILON);
            slider.setValue(10f);
            assertEquals(10f, slider.getValue(), EPSILON);
            draw(slider);
        });
    }

    @Test
    public void groupsPrefixedBoundsStepAndValueForLayoutUpdates() throws Exception {
        onMainThread(() -> {
            DynamicLayoutInflater inflater = inflater();
            Slider slider = (Slider) inflater.inflate("<com.google.android.material.slider.Slider "
                    + "xmlns:app=\"http://schemas.android.com/apk/res-auto\" "
                    + "xmlns:android=\"http://schemas.android.com/apk/res/android\" "
                    + "app:valueFrom=\"-2\" android:valueTo=\"3\" app:stepSize=\"0.5\" "
                    + "android:value=\"-1.5\"/>");
            assertEquals(-2f, slider.getValueFrom(), EPSILON);
            assertEquals(3f, slider.getValueTo(), EPSILON);
            assertEquals(0.5f, slider.getStepSize(), EPSILON);
            assertEquals(-1.5f, slider.getValue(), EPSILON);
            draw(slider);

            HashMap<String, String> attrs = new HashMap<>();
            attrs.put("android:value", "150");
            attrs.put("app:valueTo", "200");
            attrs.put("android:stepSize", "25");
            attrs.put("app:valueFrom", "100");
            inflater.applyAttributes(inflater.newInflateContext(), slider, attrs, null);
            assertEquals(100f, slider.getValueFrom(), EPSILON);
            assertEquals(200f, slider.getValueTo(), EPSILON);
            assertEquals(25f, slider.getStepSize(), EPSILON);
            assertEquals(150f, slider.getValue(), EPSILON);
            draw(slider);
        });
    }

    @Test
    public void ignoresAnIncompatibleStepAndKeepsValuesWithinBounds() throws Exception {
        onMainThread(() -> {
            DynamicLayoutInflater inflater = inflater();
            Slider slider = (Slider) inflater.inflate("<com.google.android.material.slider.Slider "
                    + "valueFrom=\"1\" valueTo=\"5\" stepSize=\"3\" value=\"10\"/>");

            assertEquals(0f, slider.getStepSize(), EPSILON);
            assertEquals(5f, slider.getValue(), EPSILON);
            draw(slider);

            ViewAttributes attrs = ViewExtras.getViewAttributes(slider, inflater.getResourceParser());
            attrs.get("value").set("-1");
            assertEquals(1f, slider.getValue(), EPSILON);
            draw(slider);
        });
    }

    private static DynamicLayoutInflater inflater() {
        DynamicLayoutInflater inflater = new DynamicLayoutInflater(new ResourceParser(new Drawables()));
        inflater.setContext(new ContextThemeWrapper(InstrumentationRegistry.getTargetContext(),
                com.google.android.material.R.style.Theme_MaterialComponents_DayNight_NoActionBar));
        return inflater;
    }

    private static void draw(Slider slider) {
        int width = 480;
        int height = 128;
        slider.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        slider.layout(0, 0, width, height);
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        try {
            slider.draw(new Canvas(bitmap));
        } finally {
            bitmap.recycle();
        }
    }

    private static void onMainThread(Runnable action) throws Exception {
        FutureTask<Void> task = new FutureTask<>(action, null);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(task);
        task.get();
    }
}
