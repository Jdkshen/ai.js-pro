package com.jdkshen.aijspro.owndisplay.component;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.View;

import java.util.function.Consumer;

/** The only content installed on the private display. Coordinates are in card pixels. */
final class OwnDisplayCard extends View {
    private static final int BG = 0xfff1f5f8;
    private static final int TITLE = 0xff142e43;
    private static final int MUTED = 0xff506d80;
    private static final int WHITE = 0xffffffff;
    private static final int[] START = {0xff223ba2, 0xff05554f, 0xff862f37, 0xff4f2c91};
    private static final int[] END = {0xff2466cc, 0xff008276, 0xffbd4f33, 0xff8053c1};
    private static final String[] COLORS = {"蓝色", "青绿", "朱红", "紫色"};
    private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final String uid, screen;
    private final int[] location = new int[2];
    private final Consumer<FramePixels.Stamp> drawn;
    private int round;
    private LinearGradient gradient;

    OwnDisplayCard(Context context, int uid, int screen, Consumer<FramePixels.Stamp> drawn) {
        super(context);
        this.uid = Integer.toString(uid);
        this.screen = Integer.toString(screen);
        this.drawn = drawn;
        setRound(0);
    }

    void setRound(int value) {
        round = value;
        int color = value % START.length;
        gradient = new LinearGradient(38, 96, 502, 410, START[color], END[color],
                Shader.TileMode.CLAMP);
        invalidate();
    }

    private void text(Canvas canvas, String value, float x, float baseline, float size,
                      int color, boolean bold, Paint.Align align) {
        pen.setColor(color);
        pen.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        pen.setTextAlign(align);
        pen.setTextSize(size);
        canvas.drawText(value, x, baseline, pen);
    }

    private void row(Canvas canvas, String label, String value, int baseline) {
        text(canvas, label, 56, baseline, 23, MUTED, false, Paint.Align.LEFT);
        text(canvas, value, 484, baseline, 24, TITLE, true, Paint.Align.RIGHT);
    }

    @Override protected void onDraw(Canvas canvas) {
        int index = round % START.length;
        canvas.drawColor(BG);
        canvas.save();
        canvas.scale(getWidth() / (float) FramePixels.WIDTH, getHeight() / (float) FramePixels.HEIGHT);

        pen.setColor(END[index]);
        canvas.drawRoundRect(32, 32, 68, 68, 11, 11, pen);
        pen.setColor(WHITE);
        canvas.drawCircle(50, 50, 8, pen);
        text(canvas, "AI.js Pro", 82, 60, 29, TITLE, true, Paint.Align.LEFT);
        text(canvas, "单屏验证", 506, 58, 23, MUTED, false, Paint.Align.RIGHT);

        pen.setColor(WHITE);
        pen.setShader(gradient);
        canvas.drawRoundRect(28, 96, 512, 410, 34, 34, pen);
        pen.setShader(null);
        pen.setStyle(Paint.Style.STROKE);
        pen.setStrokeWidth(2);
        pen.setColor(0x38ffffff);
        for (int i = 0; i < 4; i++) canvas.drawCircle(410, 193, 30 + i * 18, pen);
        pen.setStyle(Paint.Style.FILL);
        pen.setColor(0x44ffffff);
        canvas.drawCircle(410, 193, 23, pen);
        pen.setColor(WHITE);
        canvas.drawCircle(410, 193, 11, pen);
        text(canvas, "验证轮次", 60, 160, 29, WHITE, true, Paint.Align.LEFT);
        // The bridge uses zero-based steps. Both user-facing labels start at one.
        long displayed = (long) round + 1;
        String number = displayed < 10 ? "0" + displayed : Long.toString(displayed);
        float size = Math.min(118f, 385f / number.length());
        text(canvas, number, 55, 285, size, WHITE, true, Paint.Align.LEFT);
        text(canvas, COLORS[index], 60, 369, 25, WHITE, true, Paint.Align.LEFT);
        for (int i = 0; i < START.length; i++) {
            float left = 322 + 41 * i;
            pen.setColor(i == index ? WHITE : 0x55ffffff);
            canvas.drawRoundRect(left, 354, left + 31, 364, 5, 5, pen);
        }

        text(canvas, "屏幕信息", 34, 468, 28, TITLE, true, Paint.Align.LEFT);
        pen.setColor(WHITE);
        canvas.drawRoundRect(28, 490, 512, 710, 28, 28, pen);
        row(canvas, "应用 UID", uid, 536);
        row(canvas, "屏幕 ID", screen, 609);
        row(canvas, "画面规格", "540 × 840  ·  240 dpi", 682);
        pen.setColor(0xffe0e9f0);
        canvas.drawRect(56, 562, 484, 564, pen);
        canvas.drawRect(56, 635, 484, 637, pen);

        for (int i = 0; i < FramePixels.MARKS; i++) {
            pen.setColor(FramePixels.ink(round, i));
            int x = FramePixels.x(i), y = FramePixels.Y;
            canvas.drawRoundRect(x - 8, y - 5, x + 8, y + 5, 5, 5, pen);
        }
        text(canvas, "私有屏幕  ·  仅显示本组件内容", 270, 808, 22,
                MUTED, false, Paint.Align.CENTER);
        canvas.restore();
        getLocationOnScreen(location);
        drawn.accept(new FramePixels.Stamp(round, location[0], location[1], getWidth(), getHeight()));
    }
}
