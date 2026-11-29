// SPDX-License-Identifier: GPL-3.0-only
package com.odin3.palette;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

/**
 * Tactile, hardware-accelerated gradient slider with smooth pill track,
 * neutral anchor tick, crisp circular thumb, double-tap reset, and D-pad support.
 */
public final class GradientSliderView extends View {

    public interface OnChangeListener {
        void onValueChanged(int value, boolean fromUser, boolean finished);
    }

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint focusPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF trackRect = new RectF();

    private int min = 0;
    private int max = 100;
    private int step = 1;
    private int value = 50;
    private int defaultValue = 50;
    private boolean hasTick = true;

    private int[] gradientColors = new int[] { 0xFFE2E8F0, 0xFF94A3B8, 0xFF2563EB };
    private int disabledColor = 0xFFDCE2EC;
    private int ringColor = 0xFF2563EB;
    private int thumbFillColor = Color.WHITE;
    private int tickColor = 0xFF94A3B8;
    private int trackBorderColor = 0x22000000;

    private boolean pressed = false;
    private boolean compact = false;
    private long lastTapUpMs = 0L;
    private float lastTapX = 0f;
    private OnChangeListener listener;

    public GradientSliderView(Context context) {
        super(context);
        setFocusable(true);
        setClickable(true);

        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(dp(1f));

        tickPaint.setStyle(Paint.Style.STROKE);
        tickPaint.setStrokeCap(Paint.Cap.ROUND);
        tickPaint.setStrokeWidth(dp(1.5f));

        thumbFillPaint.setStyle(Paint.Style.FILL);

        thumbRingPaint.setStyle(Paint.Style.STROKE);
        thumbRingPaint.setStrokeWidth(dp(2.5f));

        focusPaint.setStyle(Paint.Style.STROKE);
        focusPaint.setStrokeWidth(dp(1.5f));
    }

    private float dp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    public void configure(int min, int max, int step, int defaultValue, boolean showTick) {
        this.min = min;
        this.max = max;
        this.step = Math.max(1, step);
        this.defaultValue = defaultValue;
        this.hasTick = showTick;
        this.value = snap(this.value);
        invalidate();
    }

    public void setColors(int[] trackGradient, int ringColor, int thumbFill,
                          int tickColor, int disabledColor, int borderColor) {
        this.gradientColors = trackGradient;
        this.ringColor = ringColor;
        this.thumbFillColor = thumbFill;
        this.tickColor = tickColor;
        this.disabledColor = disabledColor;
        this.trackBorderColor = borderColor;
        rebuildShader();
        invalidate();
    }

    public void setOnChangeListener(OnChangeListener l) {
        this.listener = l;
    }

    public void setValue(int v) {
        int s = snap(v);
        if (s != value) {
            value = s;
            invalidate();
        }
    }

    public int getValue() {
        return value;
    }

    private int snap(int raw) {
        int clamped = Math.max(min, Math.min(max, raw));
        int offset = Math.round((clamped - min) / (float) step) * step;
        return Math.max(min, Math.min(max, min + offset));
    }

    public void setCompact(boolean compact) {
        this.compact = compact;
        requestLayout();
        invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int desiredH = Math.round(dp(compact ? 28f : 38f));
        int w = MeasureSpec.getSize(widthMeasureSpec);
        int h = resolveSize(desiredH, heightMeasureSpec);
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        rebuildShader();
    }

    private void rebuildShader() {
        int w = getWidth();
        if (w <= 0) return;
        float pad = dp(13f);
        if (isEnabled() && gradientColors != null && gradientColors.length >= 2) {
            trackPaint.setShader(new LinearGradient(
                    pad, 0f, Math.max(pad + 1f, w - pad), 0f,
                    gradientColors, null, Shader.TileMode.CLAMP));
        } else {
            trackPaint.setShader(null);
            trackPaint.setColor(disabledColor);
        }
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        rebuildShader();
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        float pad = dp(13f);
        float cy = h * 0.5f;
        float trackH = dp(8f);
        float radius = trackH * 0.5f;
        float x0 = pad;
        float x1 = w - pad;
        float span = Math.max(1f, x1 - x0);

        if (isFocused()) {
            focusPaint.setColor((ringColor & 0x00FFFFFF) | 0x66000000);
            canvas.drawRoundRect(dp(2f), dp(3f), w - dp(2f), h - dp(3f), dp(12f), dp(12f), focusPaint);
        }

        trackRect.set(x0, cy - radius, x1, cy + radius);
        if (!isEnabled()) {
            trackPaint.setShader(null);
            trackPaint.setColor(disabledColor);
        } else if (trackPaint.getShader() == null) {
            rebuildShader();
        }
        canvas.drawRoundRect(trackRect, radius, radius, trackPaint);

        borderPaint.setColor(trackBorderColor);
        canvas.drawRoundRect(trackRect, radius, radius, borderPaint);

        if (hasTick && defaultValue > min && defaultValue < max) {
            float fracTick = (defaultValue - min) / (float) (max - min);
            float tx = x0 + fracTick * span;
            tickPaint.setColor(tickColor);
            canvas.drawLine(tx, cy - radius - dp(3f), tx, cy + radius + dp(3f), tickPaint);
        }

        float frac = (value - min) / (float) Math.max(1, (max - min));
        float thumbX = x0 + frac * span;
        float baseR = compact ? 8.4f : 9.6f;
        float thumbR = dp(pressed ? (baseR + 1.4f) : baseR);

        shadowPaint.setColor(isEnabled() ? 0x22000000 : 0x11000000);
        canvas.drawCircle(thumbX, cy + dp(1.5f), thumbR + dp(2.0f), shadowPaint);

        thumbFillPaint.setColor(thumbFillColor);
        canvas.drawCircle(thumbX, cy, thumbR, thumbFillPaint);

        thumbRingPaint.setColor(isEnabled() ? ringColor : 0xFF9CA3AF);
        canvas.drawCircle(thumbX, cy, thumbR - dp(1.25f), thumbRingPaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled()) return false;
        int action = event.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                pressed = true;
                updateFromX(event.getX(), false);
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                updateFromX(event.getX(), false);
                return true;
            case MotionEvent.ACTION_UP:
                getParent().requestDisallowInterceptTouchEvent(false);
                pressed = false;
                long now = SystemClock.uptimeMillis();
                if (now - lastTapUpMs < 280 && Math.abs(event.getX() - lastTapX) < dp(24f)) {
                    lastTapUpMs = 0L;
                    value = defaultValue;
                    invalidate();
                    if (listener != null) {
                        listener.onValueChanged(value, true, true);
                    }
                } else {
                    lastTapUpMs = now;
                    lastTapX = event.getX();
                    updateFromX(event.getX(), true);
                }
                invalidate();
                return true;
            case MotionEvent.ACTION_CANCEL:
                getParent().requestDisallowInterceptTouchEvent(false);
                pressed = false;
                invalidate();
                if (listener != null) {
                    listener.onValueChanged(value, true, true);
                }
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    private void updateFromX(float x, boolean finished) {
        float pad = dp(13f);
        float span = Math.max(1f, getWidth() - 2f * pad);
        float frac = Math.max(0f, Math.min(1f, (x - pad) / span));
        int next = snap(Math.round(min + frac * (max - min)));
        boolean changed = (next != value);
        value = next;
        if (changed) {
            invalidate();
        }
        if (listener != null && (changed || finished)) {
            listener.onValueChanged(value, true, finished);
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (!isEnabled()) return super.onKeyDown(keyCode, event);
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
            int next = snap(value - step);
            if (next != value) {
                value = next;
                invalidate();
                if (listener != null) listener.onValueChanged(value, true, true);
            }
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            int next = snap(value + step);
            if (next != value) {
                value = next;
                invalidate();
                if (listener != null) listener.onValueChanged(value, true, true);
            }
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }
}
