// SPDX-License-Identifier: GPL-3.0-only
package com.odin3.palette;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorSpace;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.hardware.DataSpace;
import android.hardware.HardwareBuffer;
import android.os.Build;
import android.util.TypedValue;
import android.view.Display;
import android.view.Surface;
import android.view.SurfaceControl;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import java.nio.IntBuffer;

/**
 * Genuine 10-bit hardware HDR10 (SMPTE ST 2084 PQ / ITU-R BT.2020) preview view
 * tuned for AYN Odin 3's 725 nit icna3520 120 Hz AMOLED panel.
 *
 * Submits a real RGBA_1010102 HardwareBuffer tagged with DataSpace.DATASPACE_BT2020_PQ
 * through a child SurfaceControl attached to a SurfaceView, engaging SurfaceFlinger / HWC's
 * native HDR10 hardware pipeline (tone mapping, wide gamut mapping, and 10-bit output).
 */
public final class Hdr10TestSurfaceView extends FrameLayout {

    public static final int MODE_PHOTO = 0;
    public static final int MODE_CHART = 1;

    // SMPTE ST 2084 PQ constants (ITU-R BT.2100)
    private static final double PQ_M1 = 2610.0 / 16384.0;
    private static final double PQ_M2 = (2523.0 / 4096.0) * 128.0;
    private static final double PQ_C1 = 3424.0 / 4096.0;
    private static final double PQ_C2 = (2413.0 / 4096.0) * 32.0;
    private static final double PQ_C3 = (2392.0 / 4096.0) * 32.0;

    private static final double[] SRGB_TO_LIN = new double[256];
    static {
        for (int i = 0; i < 256; i++) {
            double c = i / 255.0;
            SRGB_TO_LIN[i] = c <= 0.04045 ? (c / 12.92) : Math.pow((c + 0.055) / 1.055, 2.4);
        }
    }

    private static final double[] HIGHLIGHT_NITS = new double[] {
            50, 100, 203, 350, 500, 725, 1000, 4000
    };
    private static final String[] HIGHLIGHT_LABELS = new String[] {
            "50", "100", "203*", "350", "500", "725", "1K", "4K"
    };
    private static final double[] SHADOW_NITS = new double[] {
            0.0, 0.5, 1.0, 2.0, 5.0, 15.0
    };
    private static final String[] SHADOW_LABELS = new String[] {
            "0", "0.5", "1", "2", "5", "15"
    };
    private static final double[][] CHROMA_RGB = new double[][] {
            { 1.0, 0.0, 0.0 },
            { 0.0, 1.0, 0.0 },
            { 0.0, 0.0, 1.0 },
            { 0.0, 1.0, 1.0 },
            { 1.0, 0.0, 1.0 },
            { 1.0, 1.0, 0.0 }
    };
    private static final String[] CHROMA_LABELS = new String[] {
            "R", "G", "B", "C", "M", "Y"
    };

    private final SurfaceView surfaceView;
    private final LabelOverlayView overlayView;
    private final float cornerRadiusPx;
    private final boolean centerCropPhoto;

    private SurfaceControl hdrLayer = null;
    private Bitmap activeHwBitmap = null;
    private boolean surfaceReady = false;
    private boolean activeVisible = false;
    private int hdrMode = MODE_PHOTO;
    private int lastW = 0;
    private int lastH = 0;

    public Hdr10TestSurfaceView(Context context, float cornerRadiusDp, boolean centerCropPhoto) {
        super(context);
        this.cornerRadiusPx = dp(cornerRadiusDp);
        this.centerCropPhoto = centerCropPhoto;
        setBackgroundColor(0xFF0A0C10);

        surfaceView = new SurfaceView(context);
        surfaceView.setZOrderOnTop(false);
        // Keep SurfaceView strictly rectangular (rounded corners are masked by LabelOverlayView on
        // the SDR UI layer above) so Qualcomm SM8750 SDM routes the HDR10 buffer onto a true 10-bit
        // hardware SDE VIG pipe (VigToneMap 3D LUT) instead of falling back to 8-bit GPU_TARGET.
        surfaceView.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
                surfaceReady = true;
                if (activeVisible && lastW > 0 && lastH > 0) {
                    renderAndSubmit(lastW, lastH);
                }
            }

            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                surfaceReady = true;
                lastW = width;
                lastH = height;
                if (activeVisible && width > 0 && height > 0) {
                    renderAndSubmit(width, height);
                }
            }

            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                surfaceReady = false;
                releaseHdrLayer();
            }
        });
        addView(surfaceView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        overlayView = new LabelOverlayView(context);
        addView(overlayView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private float dp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private float sp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, getResources().getDisplayMetrics());
    }

    public void setHdrMode(int mode) {
        int next = (mode == MODE_CHART) ? MODE_CHART : MODE_PHOTO;
        if (this.hdrMode == next) return;
        this.hdrMode = next;
        overlayView.invalidate();
        if (activeVisible && surfaceReady && lastW > 0 && lastH > 0) {
            renderAndSubmit(lastW, lastH);
        }
    }

    public void setHdrActive(boolean active) {
        this.activeVisible = active;
        if (!active) {
            releaseHdrLayer();
            setVisibility(View.GONE);
            surfaceView.setVisibility(View.GONE);
        } else {
            setVisibility(View.VISIBLE);
            surfaceView.setVisibility(View.VISIBLE);
            overlayView.invalidate();
            if (surfaceReady && lastW > 0 && lastH > 0) {
                renderAndSubmit(lastW, lastH);
            }
        }
    }

    public void releaseHdrLayer() {
        if (hdrLayer != null) {
            try {
                new SurfaceControl.Transaction()
                        .setVisibility(hdrLayer, false)
                        .reparent(hdrLayer, null)
                        .apply();
            } catch (Throwable ignored) {}
            try {
                hdrLayer.release();
            } catch (Throwable ignored) {}
            hdrLayer = null;
        }
        if (activeHwBitmap != null) {
            try {
                activeHwBitmap.recycle();
            } catch (Throwable ignored) {}
            activeHwBitmap = null;
        }
    }

    private void renderAndSubmit(int viewW, int viewH) {
        if (viewW <= 0 || viewH <= 0 || Build.VERSION.SDK_INT < 33) return;
        SurfaceControl parentSc = surfaceView.getSurfaceControl();
        if (parentSc == null || !parentSc.isValid()) return;

        // Render 1:1 native view resolution (capped only above 1920px) and pre-rotate pixels to
        // cancel the portrait-panel landscape display transform (ROT_90 / ROT_270 -> HWC 0/0/0).
        // With transform=0/0/0, SM8750 SDM routes RGBA_1010102 directly onto hardware SDE VIG pipe.
        int bufW = Math.min(viewW, 1920);
        int bufH = (bufW == viewW)
                ? viewH
                : Math.max(120, Math.round(bufW * (viewH / (float) viewW)));

        int[] uprightPx = (hdrMode == MODE_PHOTO)
                ? buildPqPhotoPixels(bufW, bufH)
                : buildPqChartPixels(bufW, bufH);
        if (uprightPx == null) return;

        Display dpy = getDisplay();
        int displayRot = (dpy != null) ? dpy.getRotation() : Surface.ROTATION_0;
        int bufTransform;
        int rotW;
        int rotH;
        int[] physPx;
        if (displayRot == Surface.ROTATION_90) {
            // Display rotates 90 deg CW onto portrait panel -> apply BUFFER_TRANSFORM_ROTATE_270
            // so composed HWC transform is identity (0/0/0), and pre-rotate pixels 90 deg CW.
            bufTransform = SurfaceControl.BUFFER_TRANSFORM_ROTATE_270;
            rotW = bufH;
            rotH = bufW;
            physPx = new int[rotW * rotH];
            for (int y = 0; y < bufH; y++) {
                int dstX = bufH - 1 - y;
                int rowOff = y * bufW;
                for (int x = 0; x < bufW; x++) {
                    physPx[x * rotW + dstX] = uprightPx[rowOff + x];
                }
            }
        } else if (displayRot == Surface.ROTATION_270) {
            bufTransform = SurfaceControl.BUFFER_TRANSFORM_ROTATE_90;
            rotW = bufH;
            rotH = bufW;
            physPx = new int[rotW * rotH];
            for (int y = 0; y < bufH; y++) {
                int rowOff = y * bufW;
                for (int x = 0; x < bufW; x++) {
                    physPx[(bufW - 1 - x) * rotW + y] = uprightPx[rowOff + x];
                }
            }
        } else if (displayRot == Surface.ROTATION_180) {
            bufTransform = SurfaceControl.BUFFER_TRANSFORM_ROTATE_180;
            rotW = bufW;
            rotH = bufH;
            physPx = new int[rotW * rotH];
            int total = rotW * rotH;
            for (int i = 0; i < total; i++) {
                physPx[total - 1 - i] = uprightPx[i];
            }
        } else {
            bufTransform = SurfaceControl.BUFFER_TRANSFORM_IDENTITY;
            rotW = bufW;
            rotH = bufH;
            physPx = uprightPx;
        }

        ColorSpace cs = Build.VERSION.SDK_INT >= 34
                ? ColorSpace.get(ColorSpace.Named.BT2020_PQ)
                : ColorSpace.get(ColorSpace.Named.BT2020);
        Bitmap swBmp = Bitmap.createBitmap(rotW, rotH, Bitmap.Config.RGBA_1010102, false, cs);
        swBmp.copyPixelsFromBuffer(IntBuffer.wrap(physPx));

        Bitmap hwBmp = null;
        try {
            hwBmp = swBmp.copy(Bitmap.Config.HARDWARE, false);
        } finally {
            swBmp.recycle();
        }
        if (hwBmp == null) return;

        HardwareBuffer hb = hwBmp.getHardwareBuffer();
        if (hb == null) {
            hwBmp.recycle();
            return;
        }

        if (hdrLayer == null || !hdrLayer.isValid()) {
            hdrLayer = new SurfaceControl.Builder()
                    .setName("Odin3HDR10")
                    .setParent(parentSc)
                    .build();
        }

        float sx = viewW / (float) bufW;
        float sy = viewH / (float) bufH;
        try {
            new SurfaceControl.Transaction()
                    .setBuffer(hdrLayer, hb)
                    .setDataSpace(hdrLayer, DataSpace.DATASPACE_BT2020_PQ)
                    .setBufferTransform(hdrLayer, bufTransform)
                    .setScale(hdrLayer, sx, sy)
                    .setCrop(hdrLayer, new Rect(0, 0, bufW, bufH))
                    .setVisibility(hdrLayer, true)
                    .apply();
        } catch (Throwable ignored) {
            hwBmp.recycle();
            return;
        }

        Bitmap prev = activeHwBitmap;
        activeHwBitmap = hwBmp;
        if (prev != null && prev != hwBmp) {
            try {
                prev.recycle();
            } catch (Throwable ignored) {}
        }
    }

    private int[] buildPqPhotoPixels(int dstW, int dstH) {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        opts.inScaled = false;
        Bitmap src = BitmapFactory.decodeResource(getResources(), R.drawable.preview_hdr_scene, opts);
        if (src == null) return buildPqChartPixels(dstW, dstH);

        Bitmap fitted = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(fitted);
        c.drawColor(Color.BLACK);

        int sw = src.getWidth();
        int sh = src.getHeight();
        float scale = centerCropPhoto
                ? Math.max(dstW / (float) sw, dstH / (float) sh)
                : Math.min(dstW / (float) sw, dstH / (float) sh);
        float rw = sw * scale;
        float rh = sh * scale;
        float left = (dstW - rw) * 0.5f;
        float top = (dstH - rh) * 0.5f;

        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        c.drawBitmap(src, null, new RectF(left, top, left + rw, top + rh), p);
        src.recycle();

        int[] argb = new int[dstW * dstH];
        fitted.getPixels(argb, 0, dstW, 0, 0, dstW, dstH);
        fitted.recycle();

        int[] pq = new int[dstW * dstH];
        for (int i = 0; i < argb.length; i++) {
            int px = argb[i];
            int r8 = (px >> 16) & 0xFF;
            int g8 = (px >> 8) & 0xFF;
            int b8 = px & 0xFF;
            if (r8 == 0 && g8 == 0 && b8 == 0) {
                pq[i] = pack1010102(0, 0, 0);
                continue;
            }

            double rl = SRGB_TO_LIN[r8];
            double gl = SRGB_TO_LIN[g8];
            double bl = SRGB_TO_LIN[b8];

            // Linear sRGB -> Linear BT.2020 (ITU-R BT.2087)
            double r20 = 0.627404 * rl + 0.329283 * gl + 0.043313 * bl;
            double g20 = 0.069097 * rl + 0.919540 * gl + 0.011362 * bl;
            double b20 = 0.016391 * rl + 0.088013 * gl + 0.895595 * bl;

            double lum = 0.2627 * r20 + 0.6780 * g20 + 0.0593 * b20;
            double maxCh = Math.max(r20, Math.max(g20, b20));

            double chromaSignal = Math.max(lum, 0.72 * maxCh);
            if (chromaSignal > 0.06) {
                double ct = Math.min(1.0, (chromaSignal - 0.06) / 0.50);
                double boost = 1.0 + 0.24 * ct;
                r20 = Math.max(0.0, lum + (r20 - lum) * boost);
                g20 = Math.max(0.0, lum + (g20 - lum) * boost);
                b20 = Math.max(0.0, lum + (b20 - lum) * boost);
            }

            // Smooth HDR10 inverse tone-map: 203 nit diffuse white -> 1000 nit specular highlights
            double peak = Math.max(lum, 0.82 * maxCh);
            double hdrScale = 203.0;
            if (peak > 0.42) {
                double t = Math.min(1.0, (peak - 0.42) / 0.58);
                double smooth = t * t * (3.0 - 2.0 * t);
                hdrScale = 203.0 * (1.0 + 3.92 * smooth);
            }

            pq[i] = packBt2020Nits(r20, g20, b20, hdrScale);
        }
        return pq;
    }

    private static int nitsToPq10(double nits) {
        if (nits <= 0.0) return 0;
        double y = Math.min(1.0, nits / 10000.0);
        double ym1 = Math.pow(y, PQ_M1);
        double v = Math.pow((PQ_C1 + PQ_C2 * ym1) / (1.0 + PQ_C3 * ym1), PQ_M2);
        return Math.max(0, Math.min(1023, (int) Math.round(v * 1023.0)));
    }

    private static int pack1010102(int r10, int g10, int b10) {
        return (3 << 30) | ((b10 & 0x3FF) << 20) | ((g10 & 0x3FF) << 10) | (r10 & 0x3FF);
    }

    private static int packGrayNits(double nits) {
        int q = nitsToPq10(nits);
        return pack1010102(q, q, q);
    }

    private static int packBt2020Nits(double rLin, double gLin, double bLin, double peakNits) {
        int r10 = nitsToPq10(Math.max(0.0, rLin) * peakNits);
        int g10 = nitsToPq10(Math.max(0.0, gLin) * peakNits);
        int b10 = nitsToPq10(Math.max(0.0, bLin) * peakNits);
        return pack1010102(r10, g10, b10);
    }

    private static int packSrgbIn2020(double r, double g, double b, double nits) {
        double r20 = 0.627404 * r + 0.329283 * g + 0.043313 * b;
        double g20 = 0.069097 * r + 0.919540 * g + 0.011362 * b;
        double b20 = 0.016391 * r + 0.088013 * g + 0.895595 * b;
        return packBt2020Nits(r20, g20, b20, nits);
    }

    private static int packP3In2020(double r, double g, double b, double nits) {
        double r20 = 0.753833 * r + 0.198597 * g + 0.047570 * b;
        double g20 = 0.045744 * r + 0.941777 * g + 0.012479 * b;
        double b20 = -0.001210 * r + 0.017602 * g + 0.983608 * b;
        return packBt2020Nits(r20, g20, b20, nits);
    }

    private static void fillRect(int[] px, int w, int h, int x0, int y0, int x1, int y1, int color) {
        int cx0 = Math.max(0, x0);
        int cy0 = Math.max(0, y0);
        int cx1 = Math.min(w, x1);
        int cy1 = Math.min(h, y1);
        for (int y = cy0; y < cy1; y++) {
            int row = y * w;
            for (int x = cx0; x < cx1; x++) {
                px[row + x] = color;
            }
        }
    }

    private static int[] buildPqChartPixels(int w, int h) {
        int[] px = new int[w * h];
        int bg = packGrayNits(0.0); // True OLED black surround
        for (int i = 0; i < px.length; i++) px[i] = bg;

        int padX = Math.max(8, Math.round(w * 0.03f));
        int padTop = Math.max(16, Math.round(h * 0.095f));
        int padBot = Math.max(8, Math.round(h * 0.035f));
        int secGap = Math.max(6, Math.round(h * 0.048f));
        int innerW = w - padX * 2;
        int availH = h - padTop - padBot - secGap * 3;

        int h1 = Math.round(availH * 0.27f);
        int h2 = Math.round(availH * 0.21f);
        int h3 = Math.round(availH * 0.34f);
        int h4 = Math.max(16, availH - h1 - h2 - h3);

        int y1 = padTop;
        int y2 = y1 + h1 + secGap;
        int y3 = y2 + h2 + secGap;
        int y4 = y3 + h3 + secGap;

        int gap = Math.max(3, Math.round(w * 0.008f));
        int nHi = HIGHLIGHT_NITS.length;
        int hiTileW = (innerW - gap * (nHi - 1)) / nHi;
        for (int i = 0; i < nHi; i++) {
            int x0 = padX + i * (hiTileW + gap);
            int x1 = (i == nHi - 1) ? (padX + innerW) : (x0 + hiTileW);
            fillRect(px, w, h, x0, y1, x1, y1 + h1, packGrayNits(HIGHLIGHT_NITS[i]));
        }

        int splitGap = Math.max(6, Math.round(w * 0.018f));
        int halfW = (innerW - splitGap) / 2;
        int nSh = SHADOW_NITS.length;
        int shW = (halfW - gap * (nSh - 1)) / nSh;
        for (int i = 0; i < nSh; i++) {
            int x0 = padX + i * (shW + gap);
            int x1 = (i == nSh - 1) ? (padX + halfW) : (x0 + shW);
            fillRect(px, w, h, x0, y2, x1, y2 + h2, packGrayNits(SHADOW_NITS[i]));
        }

        int rampX0 = padX + halfW + splitGap;
        int rampW = padX + innerW - rampX0;
        int maxPq1000 = nitsToPq10(1000.0);
        for (int x = 0; x < rampW; x++) {
            int q = Math.round((x / (float) Math.max(1, rampW - 1)) * maxPq1000);
            int col = pack1010102(q, q, q);
            for (int y = y2; y < y2 + h2; y++) {
                px[y * w + rampX0 + x] = col;
            }
        }

        int nCh = CHROMA_RGB.length;
        int chW = (innerW - gap * (nCh - 1)) / nCh;
        for (int i = 0; i < nCh; i++) {
            int x0 = padX + i * (chW + gap);
            int x1 = (i == nCh - 1) ? (padX + innerW) : (x0 + chW);
            int cw = x1 - x0;
            double r = CHROMA_RGB[i][0], g = CHROMA_RGB[i][1], b = CHROMA_RGB[i][2];

            fillRect(px, w, h, x0, y3, x1, y3 + h3, packBt2020Nits(r, g, b, 203.0));

            int mX = Math.max(4, Math.round(cw * 0.16f));
            int mY = Math.max(4, Math.round(h3 * 0.16f));
            fillRect(px, w, h, x0 + mX, y3 + mY, x1 - mX, y3 + h3 - mY, packP3In2020(r, g, b, 203.0));

            int iX = Math.max(8, Math.round(cw * 0.33f));
            int iY = Math.max(8, Math.round(h3 * 0.33f));
            fillRect(px, w, h, x0 + iX, y3 + iY, x1 - iX, y3 + h3 - iY, packSrgbIn2020(r, g, b, 203.0));
        }

        for (int x = 0; x < innerW; x++) {
            float hue = (x / (float) Math.max(1, innerW - 1)) * 6.0f;
            int sector = Math.min(5, (int) Math.floor(hue));
            double f = hue - sector;
            double r = 0, g = 0, b = 0;
            switch (sector) {
                case 0: r = 1; g = f; b = 0; break;
                case 1: r = 1 - f; g = 1; b = 0; break;
                case 2: r = 0; g = 1; b = f; break;
                case 3: r = 0; g = 1 - f; b = 1; break;
                case 4: r = f; g = 0; b = 1; break;
                default: r = 1; g = 0; b = 1 - f; break;
            }
            for (int row = 0; row < h4; row++) {
                double t = 1.0 - (row / (double) Math.max(1, h4 - 1));
                double nits = 35.0 + Math.pow(t, 1.5) * 690.0;
                px[(y4 + row) * w + padX + x] = packBt2020Nits(r, g, b, nits);
            }
        }

        return px;
    }

    private final class LabelOverlayView extends View {
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint badgeBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint badgeBorder = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint cornerMaskPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path cornerMaskPath = new Path();
        private final RectF pillRect = new RectF();
        private final RectF maskRect = new RectF();

        LabelOverlayView(Context context) {
            super(context);
            textPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            badgeBg.setColor(0x9E0B1018);
            badgeBorder.setStyle(Paint.Style.STROKE);
            badgeBorder.setStrokeWidth(dp(0.8f));
            badgeBorder.setColor(0x44FFFFFF);
            cornerMaskPaint.setStyle(Paint.Style.FILL);
            cornerMaskPaint.setColor(context.getColor(R.color.bg_card));
        }

        private void drawCornerMask(Canvas canvas, int w, int h) {
            if (cornerRadiusPx <= 0f) return;
            cornerMaskPath.reset();
            cornerMaskPath.setFillType(Path.FillType.EVEN_ODD);
            maskRect.set(0f, 0f, w, h);
            cornerMaskPath.addRect(maskRect, Path.Direction.CW);
            cornerMaskPath.addRoundRect(maskRect, cornerRadiusPx, cornerRadiusPx, Path.Direction.CW);
            canvas.drawPath(cornerMaskPath, cornerMaskPaint);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;

            if (hdrMode == MODE_PHOTO) {
                String badge = getContext().getString(R.string.hdr_badge_photo);
                textPaint.setTextAlign(Paint.Align.LEFT);
                textPaint.setTextSize(sp(9f));
                textPaint.setColor(0xF0F1F5F9);
                float tw = textPaint.measureText(badge);
                float ph = dp(19f);
                float px0 = dp(8f);
                float py0 = h - dp(8f) - ph;
                pillRect.set(px0, py0, px0 + tw + dp(14f), py0 + ph);
                canvas.drawRoundRect(pillRect, ph * 0.5f, ph * 0.5f, badgeBg);
                canvas.drawRoundRect(pillRect, ph * 0.5f, ph * 0.5f, badgeBorder);
                canvas.drawText(badge, px0 + dp(7f), py0 + ph * 0.5f + dp(3.1f), textPaint);
                drawCornerMask(canvas, w, h);
                return;
            }

            float padX = Math.max(dp(6), w * 0.03f);
            float padTop = Math.max(dp(14), h * 0.095f);
            float padBot = Math.max(dp(6), h * 0.035f);
            float secGap = Math.max(dp(5), h * 0.048f);
            float innerW = w - padX * 2f;
            float availH = h - padTop - padBot - secGap * 3f;

            float h1 = availH * 0.27f;
            float h2 = availH * 0.21f;
            float h3 = availH * 0.34f;

            float y1 = padTop;
            float y2 = y1 + h1 + secGap;
            float y3 = y2 + h2 + secGap;

            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setTextSize(sp(8.5f));
            textPaint.setColor(0xFFD0D9E8);
            canvas.drawText("HDR10 · 10-bit BT.2020 PQ (nit)", padX, padTop - dp(4f), textPaint);

            textPaint.setTextAlign(Paint.Align.RIGHT);
            textPaint.setColor(0xFF94A3B8);
            canvas.drawText("203* Ref · 725 Odin 3", w - padX, padTop - dp(4f), textPaint);

            float gap = Math.max(dp(2), w * 0.008f);
            int nHi = HIGHLIGHT_LABELS.length;
            float hiW = (innerW - gap * (nHi - 1)) / nHi;
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setTextSize(sp(7.8f));
            textPaint.setColor(0xFFB8C4D8);
            float lblY1 = y1 + h1 + secGap * 0.72f;
            for (int i = 0; i < nHi; i++) {
                float cx = padX + i * (hiW + gap) + hiW * 0.5f;
                canvas.drawText(HIGHLIGHT_LABELS[i], cx, lblY1, textPaint);
            }

            float splitGap = Math.max(dp(5), w * 0.018f);
            float halfW = (innerW - splitGap) * 0.5f;
            int nSh = SHADOW_LABELS.length;
            float shW = (halfW - gap * (nSh - 1)) / nSh;
            float lblY2 = y2 + h2 + secGap * 0.72f;
            textPaint.setColor(0xFF94A3B8);
            for (int i = 0; i < nSh; i++) {
                float cx = padX + i * (shW + gap) + shW * 0.5f;
                canvas.drawText(SHADOW_LABELS[i], cx, lblY2, textPaint);
            }
            textPaint.setTextAlign(Paint.Align.LEFT);
            canvas.drawText("0 nit", padX + halfW + splitGap, lblY2, textPaint);
            textPaint.setTextAlign(Paint.Align.RIGHT);
            canvas.drawText("10-bit PQ → 1000 nit", w - padX, lblY2, textPaint);

            float lblY3 = y3 + h3 + secGap * 0.72f;
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(0xFFB8C4D8);
            canvas.drawText("外 BT.2020 · 中 P3 · 内 sRGB (203 nit)", padX, lblY3, textPaint);

            textPaint.setTextAlign(Paint.Align.RIGHT);
            textPaint.setColor(0xFF94A3B8);
            canvas.drawText("OLED 725 nit ↓", w - padX, lblY3, textPaint);

            int nCh = CHROMA_LABELS.length;
            float chW = (innerW - gap * (nCh - 1)) / nCh;
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setTextSize(sp(7.8f));
            for (int i = 0; i < nCh; i++) {
                float cx = padX + i * (chW + gap) + chW * 0.5f;
                textPaint.setColor(i == 2 ? Color.WHITE : 0xCC0F172A);
                canvas.drawText(CHROMA_LABELS[i], cx, y3 + h3 * 0.5f + dp(3f), textPaint);
            }
            drawCornerMask(canvas, w, h);
        }
    }
}
