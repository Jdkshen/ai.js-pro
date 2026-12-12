package com.stardust.autojs.core.ui.attribute;

import android.util.Log;
import android.view.View;

import com.google.android.material.slider.Slider;
import com.stardust.autojs.core.ui.inflater.ResourceParser;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.function.Consumer;

/** Applies the resolved Material Slider range before the initial value. */
public final class SliderAttributes extends ViewAttributes {
    private static final String TAG = "SliderAttributes";
    private static final double TICK_TOLERANCE = 1e-4;
    private Range pending;

    public SliderAttributes(ResourceParser resourceParser, View view) {
        super(resourceParser, view);
    }

    @Override
    public Slider getView() {
        return (Slider) super.getView();
    }

    @Override
    protected void onRegisterAttrs() {
        super.onRegisterAttrs();
        registerAttr("valueFrom", () -> Float.toString(getView().getValueFrom()), value -> {
            float number = parseFinite(value);
            change(range -> range.from = number);
        });
        registerAttr("valueTo", () -> Float.toString(getView().getValueTo()), value -> {
            float number = parseFinite(value);
            change(range -> range.to = number);
        });
        registerAttr("stepSize", () -> Float.toString(getView().getStepSize()), value -> {
            float number = parseFinite(value);
            if (number < 0) throw new IllegalArgumentException("Slider stepSize must be non-negative");
            change(range -> range.step = number);
        });
        registerAttr("value", () -> Float.toString(getView().getValue()), value -> {
            float number = parseFinite(value);
            change(range -> range.value = number);
        });
    }

    public void applyLayoutAttributes(Runnable applyAttributes) {
        if (pending != null) {
            applyAttributes.run();
            return;
        }
        Range range = new Range();
        pending = range;
        try {
            applyAttributes.run();
        } finally {
            pending = null;
        }
        applyRange(range);
    }

    private void change(Consumer<Range> update) {
        if (pending != null) {
            update.accept(pending);
        } else {
            Range range = new Range();
            update.accept(range);
            applyRange(range);
        }
    }

    private void applyRange(Range range) {
        if (range.from == null && range.to == null && range.step == null && range.value == null) return;

        Slider slider = getView();
        float currentFrom = slider.getValueFrom();
        float currentTo = slider.getValueTo();
        float from = range.from == null ? currentFrom : range.from;
        float to = range.to == null ? currentTo : range.to;
        if (from >= to || Float.isInfinite(to - from)) {
            Log.w(TAG, "Ignoring invalid Slider bounds: " + from + ".." + to);
            from = currentFrom;
            to = currentTo;
        }
        float currentStep = slider.getStepSize();
        float step = range.step == null ? currentStep : range.step;
        if (step > 0 && !isTick(ticks(from, to, step))) {
            Log.w(TAG, "Ignoring Slider stepSize that does not divide its range: " + step);
            step = currentStep;
            if (step > 0 && !isTick(ticks(from, to, step))) step = 0;
        }
        float currentValue = slider.getValue();
        float value = range.value == null ? currentValue : range.value;
        value = Math.max(from, Math.min(to, value));
        if (step > 0) {
            double count = ticks(from, value, step);
            if (!isTick(count)) {
                float snapped = decimal(from).add(decimal(step).multiply(
                        BigDecimal.valueOf(Math.round(count)))).floatValue();
                value = Math.max(from, Math.min(to, snapped));
                if (!isTick(ticks(from, value, step))) value = from;
            }
        }

        if (from != currentFrom) slider.setValueFrom(from);
        if (to != currentTo) slider.setValueTo(to);
        if (step != currentStep) slider.setStepSize(step);
        if (value != currentValue) slider.setValue(value);
    }

    private static float parseFinite(String value) {
        float number = Float.parseFloat(value.trim());
        if (Float.isNaN(number) || Float.isInfinite(number)) {
            throw new IllegalArgumentException("Slider attributes must be finite");
        }
        return number;
    }

    // Material checks the decimal representation of each float against the tick grid.
    private static BigDecimal decimal(float value) {
        return new BigDecimal(Float.toString(value));
    }

    private static double ticks(float from, float to, float step) {
        return decimal(to).subtract(decimal(from), MathContext.DECIMAL64)
                .divide(decimal(step), MathContext.DECIMAL64).doubleValue();
    }

    private static boolean isTick(double count) {
        return Math.abs(Math.round(count) - count) < TICK_TOLERANCE;
    }

    private static final class Range {
        Float from;
        Float to;
        Float step;
        Float value;
    }
}
