// SPDX-License-Identifier: GPL-3.0-only
package com.odin3.palette;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.View;

/**
 * Native-resolution hardware display test chart:
 * - 24-patch sRGB ColorChecker-inspired color & neutral grid
 * - Continuous grayscale ramp + 11-step neutral luminance bar
 * - D65 pure white & 50% neutral gray split card (ideal for CCT/tint checks)
 * - Continuous hue-saturation sweep (ideal for saturation & Mode 0/1/3 checks)
 */
public final class ColorTestChartView extends View {

    private static final int[] COLOR_PATCHES = new int[] {
            // Row 1: Skin, sky, foliage, accents
            0xFF735244, 0xFFC29682, 0xFF627A9D, 0xFF576C43, 0xFF8580B1, 0xFF67BDEA,
            // Row 2: Chromatic midtones
            0xFFD67E2C, 0xFF505BA6, 0xFFC15A63, 0xFF5E3C6C, 0xFF9DBC40, 0xFFE0A32E,
            // Row 3: Primaries & secondaries
            0xFF383D96, 0xFF469449, 0xFFAF363C, 0xFFE7C71F, 0xFFBB5695, 0xFF0885A1,
            // Row 4: 6-step calibrated neutral ramp
            0xFFF3F3F2, 0xFFC8C8C8, 0xFFA0A0A0, 0xFF7A7A7A, 0xFF555555, 0xFF202020
    };

    private static final int[] HUE_SWEEP = new int[] {
            0xFFFF2A2A, 0xFFFFD426, 0xFF22C55E, 0xFF06B6D4, 0xFF3B82F6, 0xFFD946EF, 0xFFFF2A2A
    };

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private Shader grayRampShader;
    private Shader hueSweepShader;
    private Shader satFadeShader;

    public ColorTestChartView(Context context) {
        super(context);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(dp(0.8f));
        labelPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        labelPaint.setTextSize(sp(8.5f));
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w <= 0 || h <= 0) {
            grayRampShader = null;
            hueSweepShader = null;
            satFadeShader = null;
            return;
        }
        float pad = dp(8f);
        float sectionGap = dp(7f);
        float innerW = Math.max(1f, w - pad * 2f);
        float innerH = Math.max(1f, h - pad * 2f);
        float gridH = innerH * 0.50f;
        float grayH = innerH * 0.16f;
        float bottomH = Math.max(dp(24f), innerH - gridH - grayH - sectionGap * 2f);
        float grayTop = pad + gridH + sectionGap;
        float botTop = grayTop + grayH + sectionGap;
        float halfW = (innerW - sectionGap) * 0.5f;
        float sweepX0 = pad + halfW + sectionGap;
        float sweepX1 = pad + innerW;

        grayRampShader = new LinearGradient(
                pad, grayTop, pad + innerW, grayTop,
                0xFF000000, 0xFFFFFFFF, Shader.TileMode.CLAMP);
        hueSweepShader = new LinearGradient(
                sweepX0, botTop, sweepX1, botTop,
                HUE_SWEEP, null, Shader.TileMode.CLAMP);
        satFadeShader = new LinearGradient(
                sweepX0, botTop, sweepX0, botTop + bottomH,
                0x00808080, 0xE6808080, Shader.TileMode.CLAMP);
    }

    private float dp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private float sp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, getResources().getDisplayMetrics());
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        canvas.drawColor(0xFF15181F);

        float pad = dp(8f);
        float gap = dp(4f);
        float sectionGap = dp(7f);
        float innerW = Math.max(1f, w - pad * 2f);
        float innerH = Math.max(1f, h - pad * 2f);
        float rSmall = dp(3.5f);

        float gridH = innerH * 0.50f;
        float grayH = innerH * 0.16f;
        float bottomH = Math.max(dp(24f), innerH - gridH - grayH - sectionGap * 2f);

        // 1. 24-Patch ColorChecker grid (6 cols x 4 rows)
        float cellW = (innerW - gap * 5f) / 6f;
        float cellH = (gridH - gap * 3f) / 4f;
        fillPaint.setShader(null);
        for (int row = 0; row < 4; row++) {
            for (int col = 0; col < 6; col++) {
                float x0 = pad + col * (cellW + gap);
                float y0 = pad + row * (cellH + gap);
                rect.set(x0, y0, x0 + cellW, y0 + cellH);
                fillPaint.setColor(COLOR_PATCHES[row * 6 + col]);
                canvas.drawRoundRect(rect, rSmall, rSmall, fillPaint);
            }
        }

        // 2. Continuous grayscale ramp + 11-step neutral luminance bar
        float grayTop = pad + gridH + sectionGap;
        float rampH = grayH * 0.52f;
        float stepsH = grayH - rampH - dp(2.5f);

        rect.set(pad, grayTop, pad + innerW, grayTop + rampH);
        fillPaint.setShader(grayRampShader);
        canvas.drawRoundRect(rect, rSmall, rSmall, fillPaint);
        fillPaint.setShader(null);

        float stepTop = grayTop + rampH + dp(2.5f);
        int steps = 11;
        float sw = innerW / steps;
        for (int i = 0; i < steps; i++) {
            int lum = Math.round(i * 255f / (steps - 1));
            fillPaint.setColor(Color.rgb(lum, lum, lum));
            float sx0 = pad + i * sw;
            float sx1 = (i == steps - 1) ? (pad + innerW) : (sx0 + sw + 0.5f);
            canvas.drawRect(sx0, stepTop, sx1, stepTop + stepsH, fillPaint);
        }
        strokePaint.setColor(0x33FFFFFF);
        canvas.drawRect(pad, stepTop, pad + innerW, stepTop + stepsH, strokePaint);

        // 3. Bottom band: D65 White + Gray 50% split card | Hue-Saturation sweep
        float botTop = grayTop + grayH + sectionGap;
        float halfW = (innerW - sectionGap) * 0.5f;

        float halfNeutral = halfW * 0.5f;
        rect.set(pad, botTop, pad + halfNeutral, botTop + bottomH);
        fillPaint.setColor(0xFFFFFFFF);
        canvas.drawRoundRect(rect, rSmall, rSmall, fillPaint);
        labelPaint.setColor(0xFF475569);
        canvas.drawText("D65 100%", pad + dp(5f), botTop + bottomH - dp(5f), labelPaint);

        float midX = pad + halfNeutral + dp(2.5f);
        rect.set(midX, botTop, pad + halfW, botTop + bottomH);
        fillPaint.setColor(0xFF808080);
        canvas.drawRoundRect(rect, rSmall, rSmall, fillPaint);
        labelPaint.setColor(0xFFE2E8F0);
        canvas.drawText("GRAY 50%", midX + dp(5f), botTop + bottomH - dp(5f), labelPaint);

        float sweepX0 = pad + halfW + sectionGap;
        float sweepX1 = pad + innerW;
        rect.set(sweepX0, botTop, sweepX1, botTop + bottomH);
        fillPaint.setShader(hueSweepShader);
        canvas.drawRoundRect(rect, rSmall, rSmall, fillPaint);

        fillPaint.setShader(satFadeShader);
        canvas.drawRoundRect(rect, rSmall, rSmall, fillPaint);
        fillPaint.setShader(null);

        strokePaint.setColor(0x28FFFFFF);
        canvas.drawRoundRect(rect, rSmall, rSmall, strokePaint);
    }
}
