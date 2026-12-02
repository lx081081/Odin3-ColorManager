// SPDX-License-Identifier: GPL-3.0-only
package com.odin3.palette;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.ColorSpace;
import android.graphics.ImageDecoder;
import android.graphics.Outline;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Odin3 Color Manager (奥丁3色彩管家) — Three-pane handheld landscape color management studio
 * for AYN Odin 3 (SM8750 CQ8725S / icna3520 120Hz AMOLED):
 * - Left navigation rail: Tone / Color / Hardware Profile / Audit & System
 * - Center focused parameter panel (7 Odin 3 hardware modes: Mode 0 / 256 / 257 / 258 / 259 / 3 / 260)
 * - Right live preview panel: Photo, Game, 24-patch Chart, true 10-bit 725 nit HDR10,
 *   and custom Album import (Ultra HDR aware), with tap-to-fullscreen & press-and-hold A/B.
 */
public final class MainActivity extends Activity {

    private static final int TAB_BASIC = 0;
    private static final int TAB_RGB = 1;
    private static final int TAB_CALIB = 2;
    private static final int TAB_SYSTEM = 3;

    private static final int SCENE_NATURAL = 0;
    private static final int SCENE_GAME = 1;
    private static final int SCENE_CHART = 2;
    private static final int SCENE_HDR = 3;
    private static final int SCENE_CUSTOM = 4;
    private static final int SCENE_COUNT = 5;

    private static final int[] TAB_LABELS = new int[] {
            R.string.tab_basic, R.string.tab_rgb, R.string.tab_calib, R.string.tab_system
    };
    private static final int[] TAB_ICONS = new int[] {
            R.drawable.ic_tab_temp, R.drawable.ic_tab_rgb, R.drawable.ic_tab_calib, R.drawable.ic_tab_sys
    };

    private static final int[] CCT_PRESETS = new int[] { 6000, 6500, 6800, 7100 };
    private static final int[] CCT_PRESET_TAGS = new int[] {
            R.string.preset_6000_tag, R.string.preset_6500_tag, R.string.preset_6800_tag, R.string.preset_7100_tag
    };

    // 7 AYN Odin 3 hardware QDCM V3 3D LUT modes:
    // Row 1: 0 = Natural
    // Row 2: 256 = sRGB, 257 = Vivid (Native D65), 258 = Cinema (P3 Gamma 2.6)
    // Row 3: 259 = Retro (BT.1886 sRGB 2.4), 3 = Enhance (OKLab +20%), 260 = HDR (Per-layer 1.8x +20%)
    private static final int[] HW_MODE_IDS = new int[] { 0, 256, 257, 258, 259, 3, 260 };
    private static final int[] HW_MODE_LABELS = new int[] {
            R.string.mode_0, R.string.mode_256, R.string.mode_257, R.string.mode_258,
            R.string.mode_259, R.string.mode_3, R.string.mode_260
    };
    private static final int[] HW_MODE_DESCS = new int[] {
            R.string.mode_0_desc, R.string.mode_256_desc, R.string.mode_257_desc, R.string.mode_258_desc,
            R.string.mode_259_desc, R.string.mode_3_desc, R.string.mode_260_desc
    };
    private static final int[] HW_MODE_GAMUTS = new int[] {
            R.string.mode_gamut_auto, R.string.mode_gamut_clamp_srgb, R.string.mode_gamut_native_d65,
            R.string.mode_gamut_cinema_p3, R.string.mode_gamut_bt1886,
            R.string.mode_gamut_adaptive_plus, R.string.mode_gamut_hdr_bright_enh
    };
    private static final int[] SCENE_LABELS = new int[] {
            R.string.preview_scene_natural, R.string.preview_scene_game,
            R.string.preview_scene_chart, R.string.preview_scene_hdr,
            R.string.preview_scene_custom
    };

    private static final int REQ_PICK_JSON = 1001;
    private static final int REQ_PICK_PREVIEW = 1002;
    private static final String CUSTOM_PREVIEW_FILE = "custom_preview.img";
    private static final int MAX_PREVIEW_BYTES = 20 * 1024 * 1024;

    private final ExecutorService probeExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService calibExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();

    private TunerPrefs.Config config;
    private InterferenceAuditor.AuditReport lastReport = null;
    private int activeTab = TAB_BASIC;
    private int previewScene = SCENE_NATURAL;
    private int hdrSubMode = Hdr10TestSurfaceView.MODE_PHOTO;
    private int activeHwMode = -1;
    private boolean backendReady = false;
    private boolean selinuxBlocked = false;
    private boolean calibProbed = false;
    private boolean calibActive = false;
    private boolean extendedModesActive = false;
    private boolean hdrBrightModesActive = false;
    private boolean calibFilePresent = false;
    private boolean sessionPendingReboot = false;
    private boolean calibBusy = false;
    private boolean pendingForcePanel = false;
    private boolean comparingOriginal = false;
    private boolean bindingUi = false;
    private boolean landscapeMode = true;
    private boolean compactLayout = false;
    private Bitmap customPreviewBitmap = null;
    private boolean customPreviewIsHdr = false;

    private Dialog activeFullscreenDialog = null;
    private Runnable refreshFullscreenPreview = null;

    // Header UI
    private TextView statusPill;
    private TextView headerCalibPill;
    private TextView headerAuditPill;
    private TextView btnResetTop;
    private TextView masterLabel;
    private Switch masterSwitch;

    // Navigation rail / strip UI
    private final LinearLayout[] tabNavItems = new LinearLayout[4];
    private final ImageView[] tabNavIcons = new ImageView[4];
    private final TextView[] tabNavLabels = new TextView[4];
    private View railSwatchDot;
    private TextView railCctText;
    private final View[] tabPages = new View[4];

    // Tab 0: Basic Tone & Odin 3 Hardware Modes (7-mode 3D LUT suite)
    private View swatchDot;
    private TextView cctReadout;
    private TextView lumChip;
    private TextView tintReadout;
    private final LinearLayout[] presetChips = new LinearLayout[4];
    private final TextView[] presetChipCct = new TextView[4];
    private final TextView[] presetChipTag = new TextView[4];
    private GradientSliderView cctSlider;
    private GradientSliderView tintSlider;
    private final LinearLayout[] modeChips = new LinearLayout[7];
    private final TextView[] modeChipTitle = new TextView[7];
    private final TextView[] modeChipDesc = new TextView[7];

    // Tab 1: RGB, Saturation & Hardware Gamma (PostBlendIGC 385-pt 16-bit HPM)
    private TextView rgbSummaryChip;
    private TextView rValText, gValText, bValText;
    private GradientSliderView rSlider, gSlider, bSlider;
    private TextView satValText;
    private GradientSliderView satSlider;
    private TextView gammaValText;
    private GradientSliderView gammaSlider;

    // Tab 2: Hardware Calibration Profile Manager
    private TextView calibStatusPill;
    private TextView calibDevLine;
    private TextView calibProfLine;
    private CheckBox calibForceBox;
    private TextView calibMsgBanner;
    private TextView calibBtnD65;
    private TextView calibBtnCustom;
    private TextView calibBtnUninstall;
    private TextView calibBtnReboot;

    // Tab 3: Odin 3 Interference Audit, Startup & Diagnostics
    private TextView auditBadge;
    private TextView auditSummaryLine;
    private TextView btnCleanInterf;
    private TextView btnAuditDetail;
    private Switch bootSwitch;
    private TextView batteryBadge;
    private TextView sysMetaText;
    private TextView btnReset;

    // Right Preview Panel
    private final TextView[] previewSceneChips = new TextView[SCENE_COUNT];
    private TextView previewCompareBtn;
    private ImageView previewImageView;
    private ColorTestChartView previewChartView;
    private Hdr10TestSurfaceView previewHdrView;
    private TextView previewEmptyPrompt;
    private TextView previewCompareOverlay;
    private TextView previewSummaryText;
    private TextView previewHdrToggleText;
    private TextView previewActionText;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        SurfaceFlingerEngine.initStorage(this);
        SurfaceFlingerEngine.setCalibratedProfileHint(TunerPrefs.loadCalibratedHint(this));
        config = TunerPrefs.load(this);
        previewScene = TunerPrefs.loadPreviewScene(this);
        TunerPrefs.syncBootReceiver(this, config.bootAutoApply);
        loadSavedCustomPreviewAsync();
        buildLayout();
        configureSystemBars();
        bindStateToUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateBatteryStatus();
        updatePreviewSceneUi();
        refreshProbeAsync(true);
    }

    @Override
    protected void onPause() {
        if (comparingOriginal) {
            setCompareBypass(false);
        }
        if (previewHdrView != null) {
            previewHdrView.releaseHdrLayer();
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (comparingOriginal) {
            setCompareBypass(false);
        }
        if (previewHdrView != null) {
            previewHdrView.releaseHdrLayer();
        }
        if (activeFullscreenDialog != null && activeFullscreenDialog.isShowing()) {
            activeFullscreenDialog.dismiss();
        }
        probeExecutor.shutdownNow();
        calibExecutor.shutdownNow();
        ioExecutor.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (previewHdrView != null) {
            previewHdrView.releaseHdrLayer();
        }
        buildLayout();
        configureSystemBars();
        bindStateToUi();
        updateBatteryStatus();
        if (lastReport != null) {
            applyReportToUi(lastReport);
        }
        refreshProbeAsync(false);
    }

    private boolean isAlive() {
        return !isFinishing() && !isDestroyed();
    }

    private void runBg(ExecutorService exec, Runnable task) {
        if (!exec.isShutdown()) {
            try {
                exec.execute(task);
            } catch (Throwable ignored) {}
        }
    }

    private boolean isNightMode() {
        int ui = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return ui == Configuration.UI_MODE_NIGHT_YES;
    }

    private boolean isChineseLocale() {
        return "zh".equalsIgnoreCase(Locale.getDefault().getLanguage());
    }

    @SuppressWarnings("deprecation")
    private void configureSystemBars() {
        Window w = getWindow();
        if (w == null) return;
        w.setDecorFitsSystemWindows(false);
        w.getDecorView();
        WindowInsetsController ctrl = w.getInsetsController();
        if (ctrl != null) {
            int lightFlags = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            ctrl.setSystemBarsAppearance(isNightMode() ? 0 : lightFlags, lightFlags);
        }
    }

    private int c(int colorRes) {
        return getColor(colorRes);
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private GradientDrawable roundRect(int fillColor, int strokeColor, float strokeDp, float radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setCornerRadius(dp(radiusDp));
        if (strokeDp > 0f) {
            gd.setStroke(Math.max(1, dp(strokeDp)), strokeColor);
        }
        return gd;
    }

    private String getAppVersionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Throwable ignored) {
            return "1.0.1";
        }
    }

    // =========================================================================
    // Root Layout Construction (3-Pane Landscape Studio / Compact Portrait)
    // =========================================================================
    private void buildLayout() {
        Configuration cfg = getResources().getConfiguration();
        landscapeMode = cfg.orientation == Configuration.ORIENTATION_LANDSCAPE
                || cfg.screenWidthDp >= 640;
        compactLayout = landscapeMode && cfg.screenHeightDp <= 600;

        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackgroundColor(c(R.color.bg_canvas));
        outer.setFocusableInTouchMode(true);
        outer.requestFocus();

        outer.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });

        outer.addView(buildHeader(),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View div = new View(this);
        div.setBackgroundColor(c(R.color.border_card));
        outer.addView(div, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));

        tabPages[TAB_BASIC] = buildBasicTonePage();
        tabPages[TAB_RGB] = buildRgbSatPage();
        tabPages[TAB_CALIB] = buildCalibPage();
        tabPages[TAB_SYSTEM] = buildSystemPage();

        View previewCard = buildPreviewCard();

        if (landscapeMode) {
            LinearLayout body = new LinearLayout(this);
            body.setOrientation(LinearLayout.HORIZONTAL);
            body.setBaselineAligned(false);
            int padH = dp(10);
            int padV = dp(9);
            body.setPadding(padH, padV, padH, padV);
            outer.addView(body, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            View navRail = buildLeftNavRail();
            LinearLayout.LayoutParams navLp = new LinearLayout.LayoutParams(dp(90), ViewGroup.LayoutParams.MATCH_PARENT);
            navLp.rightMargin = dp(9);
            body.addView(navRail, navLp);

            FrameLayout paramCard = new FrameLayout(this);
            paramCard.setBackground(roundRect(c(R.color.bg_card), c(R.color.border_card), 1f, 16f));
            paramCard.setPadding(dp(14), dp(12), dp(14), dp(12));
            for (int i = 0; i < 4; i++) {
                paramCard.addView(tabPages[i], new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
            LinearLayout.LayoutParams midLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.96f);
            midLp.rightMargin = dp(9);
            body.addView(paramCard, midLp);

            LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.04f);
            body.addView(previewCard, rightLp);
        } else {
            railSwatchDot = null;
            railCctText = null;
            ScrollView scroll = new ScrollView(this);
            scroll.setFillViewport(true);
            outer.addView(scroll, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            LinearLayout stack = new LinearLayout(this);
            stack.setOrientation(LinearLayout.VERTICAL);
            stack.setPadding(dp(12), dp(10), dp(12), dp(16));
            scroll.addView(stack, new ScrollView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            LinearLayout.LayoutParams pvLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(220));
            pvLp.bottomMargin = dp(10);
            stack.addView(previewCard, pvLp);

            View topTabs = buildHorizontalTabStrip();
            LinearLayout.LayoutParams tabLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tabLp.bottomMargin = dp(10);
            stack.addView(topTabs, tabLp);

            FrameLayout paramCard = new FrameLayout(this);
            paramCard.setBackground(roundRect(c(R.color.bg_card), c(R.color.border_card), 1f, 16f));
            paramCard.setPadding(dp(14), dp(12), dp(14), dp(12));
            for (int i = 0; i < 4; i++) {
                paramCard.addView(tabPages[i], new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            stack.addView(paramCard, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        setContentView(outer);
        applyActiveTabVisibility();
        updatePreviewSceneUi();
    }

    // =========================================================================
    // Top Header Bar
    // =========================================================================
    private View buildHeader() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(c(R.color.bg_card));
        bar.setPadding(dp(14), dp(compactLayout ? 5 : 8), dp(14), dp(compactLayout ? 5 : 8));

        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_launcher_fg);
        int iconSz = dp(compactLayout ? 26 : 30);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(iconSz, iconSz);
        iconLp.rightMargin = dp(8);
        bar.addView(icon, iconLp);

        TextView title = new TextView(this);
        title.setText(R.string.app_name);
        title.setTextColor(c(R.color.text_primary));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, compactLayout ? 15f : 16.5f);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        bar.addView(title);

        statusPill = new TextView(this);
        statusPill.setText(R.string.status_checking);
        statusPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        statusPill.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        statusPill.setPadding(dp(8), dp(2), dp(8), dp(2));
        statusPill.setBackground(roundRect(c(R.color.bg_card_subtle), 0, 0, 100));
        statusPill.setTextColor(c(R.color.text_muted));
        statusPill.setFocusable(true);
        statusPill.setOnClickListener(v -> {
            if (selinuxBlocked) {
                showEnforcingDialog();
            } else {
                refreshProbeAsync(false);
            }
        });
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pillLp.leftMargin = dp(8);
        bar.addView(statusPill, pillLp);

        headerCalibPill = new TextView(this);
        headerCalibPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        headerCalibPill.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        headerCalibPill.setPadding(dp(8), dp(2), dp(8), dp(2));
        headerCalibPill.setFocusable(true);
        headerCalibPill.setClickable(true);
        headerCalibPill.setOnClickListener(v -> selectTab(TAB_CALIB));
        headerCalibPill.setVisibility(View.GONE);
        LinearLayout.LayoutParams cpLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cpLp.leftMargin = dp(6);
        bar.addView(headerCalibPill, cpLp);

        headerAuditPill = new TextView(this);
        headerAuditPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        headerAuditPill.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        headerAuditPill.setPadding(dp(8), dp(2), dp(8), dp(2));
        headerAuditPill.setFocusable(true);
        headerAuditPill.setClickable(true);
        headerAuditPill.setOnClickListener(v -> showAuditDetailDialog());
        headerAuditPill.setVisibility(View.GONE);
        LinearLayout.LayoutParams apLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        apLp.leftMargin = dp(6);
        bar.addView(headerAuditPill, apLp);

        View spacer = new View(this);
        bar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        btnResetTop = new TextView(this);
        btnResetTop.setText(R.string.btn_reset_short);
        btnResetTop.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        btnResetTop.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        btnResetTop.setTextColor(c(R.color.text_secondary));
        btnResetTop.setPadding(dp(11), dp(4), dp(11), dp(4));
        btnResetTop.setBackground(roundRect(c(R.color.bg_card_subtle), c(R.color.border_subtle), 1, 100));
        btnResetTop.setFocusable(true);
        btnResetTop.setOnClickListener(v -> performResetAll());
        LinearLayout.LayoutParams rstLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rstLp.rightMargin = dp(8);
        bar.addView(btnResetTop, rstLp);

        LinearLayout toggleWrap = new LinearLayout(this);
        toggleWrap.setOrientation(LinearLayout.HORIZONTAL);
        toggleWrap.setGravity(Gravity.CENTER_VERTICAL);
        toggleWrap.setPadding(dp(10), dp(2), dp(5), dp(2));
        toggleWrap.setBackground(roundRect(c(R.color.bg_card_subtle), c(R.color.border_subtle), 1, 100));

        masterLabel = new TextView(this);
        masterLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        masterLabel.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams mlLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlLp.rightMargin = dp(5);
        toggleWrap.addView(masterLabel, mlLp);

        masterSwitch = new Switch(this);
        masterSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (bindingUi) return;
            config = config.withEnabled(isChecked);
            TunerPrefs.save(this, config);
            bindStateToUi();
            applyCurrent(true);
        });
        toggleWrap.addView(masterSwitch);
        bar.addView(toggleWrap);

        return bar;
    }

    // =========================================================================
    // Pane 1: Left Navigation Rail (Landscape) / Horizontal Strip (Portrait)
    // =========================================================================
    private View buildLeftNavRail() {
        LinearLayout rail = new LinearLayout(this);
        rail.setOrientation(LinearLayout.VERTICAL);
        rail.setBackground(roundRect(c(R.color.bg_card), c(R.color.border_card), 1f, 16f));
        rail.setPadding(dp(6), dp(7), dp(6), dp(7));

        for (int i = 0; i < 4; i++) {
            final int tabIdx = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setPadding(dp(4), dp(8), dp(4), dp(7));
            item.setFocusable(true);
            item.setClickable(true);
            item.setOnClickListener(v -> selectTab(tabIdx));

            FrameLayout iconBox = new FrameLayout(this);
            ImageView iv = new ImageView(this);
            iv.setImageResource(TAB_ICONS[i]);
            int sz = dp(20);
            iconBox.addView(iv, new FrameLayout.LayoutParams(sz, sz, Gravity.CENTER));

            LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(dp(30), dp(22));
            boxLp.bottomMargin = dp(3);
            item.addView(iconBox, boxLp);

            TextView lbl = new TextView(this);
            lbl.setText(TAB_LABELS[i]);
            lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            lbl.setGravity(Gravity.CENTER);
            lbl.setSingleLine(true);
            lbl.setEllipsize(TextUtils.TruncateAt.END);
            item.addView(lbl);

            LinearLayout.LayoutParams itemLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            if (i < 3) itemLp.bottomMargin = dp(5);
            rail.addView(item, itemLp);

            tabNavItems[i] = item;
            tabNavIcons[i] = iv;
            tabNavLabels[i] = lbl;
        }

        View footDiv = new View(this);
        footDiv.setBackgroundColor(c(R.color.border_subtle));
        LinearLayout.LayoutParams fdLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1);
        fdLp.topMargin = dp(6);
        fdLp.bottomMargin = dp(6);
        rail.addView(footDiv, fdLp);

        LinearLayout foot = new LinearLayout(this);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        foot.setGravity(Gravity.CENTER);
        foot.setPadding(dp(4), dp(3), dp(4), dp(3));
        foot.setBackground(roundRect(c(R.color.bg_card_subtle), 0, 0, 9f));

        railSwatchDot = new View(this);
        LinearLayout.LayoutParams sdLp = new LinearLayout.LayoutParams(dp(10), dp(10));
        sdLp.rightMargin = dp(5);
        foot.addView(railSwatchDot, sdLp);

        railCctText = new TextView(this);
        railCctText.setTextColor(c(R.color.text_secondary));
        railCctText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        railCctText.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        foot.addView(railCctText);

        rail.addView(foot, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        return rail;
    }

    private View buildHorizontalTabStrip() {
        LinearLayout strip = new LinearLayout(this);
        strip.setOrientation(LinearLayout.HORIZONTAL);
        strip.setBackground(roundRect(c(R.color.bg_card), c(R.color.border_card), 1f, 14f));
        strip.setPadding(dp(5), dp(5), dp(5), dp(5));

        for (int i = 0; i < 4; i++) {
            final int tabIdx = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setPadding(dp(4), dp(6), dp(4), dp(6));
            item.setFocusable(true);
            item.setClickable(true);
            item.setOnClickListener(v -> selectTab(tabIdx));

            FrameLayout iconBox = new FrameLayout(this);
            ImageView iv = new ImageView(this);
            iv.setImageResource(TAB_ICONS[i]);
            iconBox.addView(iv, new FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER));
            item.addView(iconBox, new LinearLayout.LayoutParams(dp(26), dp(20)));

            TextView lbl = new TextView(this);
            lbl.setText(TAB_LABELS[i]);
            lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            lbl.setGravity(Gravity.CENTER);
            lbl.setSingleLine(true);
            item.addView(lbl);

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i < 3) lp.rightMargin = dp(4);
            strip.addView(item, lp);

            tabNavItems[i] = item;
            tabNavIcons[i] = iv;
            tabNavLabels[i] = lbl;
        }
        return strip;
    }

    private void selectTab(int tabIdx) {
        if (tabIdx < 0 || tabIdx > 3) return;
        activeTab = tabIdx;
        applyActiveTabVisibility();
        if (tabIdx == TAB_CALIB || tabIdx == TAB_SYSTEM) {
            refreshProbeAsync(false);
        }
    }

    private void applyActiveTabVisibility() {
        for (int i = 0; i < 4; i++) {
            if (tabPages[i] != null) {
                tabPages[i].setVisibility(i == activeTab ? View.VISIBLE : View.GONE);
            }
            LinearLayout item = tabNavItems[i];
            ImageView iv = tabNavIcons[i];
            TextView lbl = tabNavLabels[i];
            if (item == null || iv == null || lbl == null) continue;

            boolean selected = (i == activeTab);
            if (selected) {
                item.setBackground(roundRect(c(R.color.accent_soft), c(R.color.accent_border), 1.2f, 12f));
                iv.setColorFilter(c(R.color.accent), PorterDuff.Mode.SRC_IN);
                lbl.setTextColor(c(R.color.accent));
                lbl.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            } else {
                item.setBackground(roundRect(Color.TRANSPARENT, 0, 0, 12f));
                iv.setColorFilter(c(R.color.text_muted), PorterDuff.Mode.SRC_IN);
                lbl.setTextColor(c(R.color.text_secondary));
                lbl.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            }
        }
    }

    // =========================================================================
    // Tab 0: Basic Tone & Odin 3 Hardware Modes (1+2 Bento Grid: 0 / 1 / 3)
    // =========================================================================
    private View buildBasicTonePage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        LinearLayout rightInfo = new LinearLayout(this);
        rightInfo.setOrientation(LinearLayout.HORIZONTAL);
        rightInfo.setGravity(Gravity.CENTER_VERTICAL);

        swatchDot = new View(this);
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(dp(14), dp(14));
        swLp.rightMargin = dp(6);
        rightInfo.addView(swatchDot, swLp);

        cctReadout = new TextView(this);
        cctReadout.setTextColor(c(R.color.text_primary));
        cctReadout.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        cctReadout.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        LinearLayout.LayoutParams crLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        crLp.rightMargin = dp(7);
        rightInfo.addView(cctReadout, crLp);

        lumChip = new TextView(this);
        lumChip.setTextColor(c(R.color.text_secondary));
        lumChip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        lumChip.setPadding(dp(7), dp(2), dp(7), dp(2));
        lumChip.setBackground(roundRect(c(R.color.bg_card_subtle), 0, 0, 100));
        rightInfo.addView(lumChip);

        page.addView(buildSectionHeader(R.string.sec_whitepoint, rightInfo), marginBottom(compactLayout ? 4 : 6));

        // 4 clean 2-line CCT preset chips
        LinearLayout presetRow = new LinearLayout(this);
        presetRow.setOrientation(LinearLayout.HORIZONTAL);
        page.addView(presetRow, marginBottom(compactLayout ? 5 : 7));

        for (int i = 0; i < CCT_PRESETS.length; i++) {
            final int targetCct = CCT_PRESETS[i];
            LinearLayout chip = new LinearLayout(this);
            chip.setOrientation(LinearLayout.VERTICAL);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(4), dp(compactLayout ? 3 : 5), dp(4), dp(compactLayout ? 3 : 5));
            chip.setFocusable(true);
            chip.setClickable(true);
            chip.setOnClickListener(v -> {
                if (!config.enabled) return;
                config = config.withCctAndTint(targetCct, 0);
                TunerPrefs.save(this, config);
                bindStateToUi();
                applyCurrent(true);
            });

            TextView tCct = new TextView(this);
            tCct.setText(targetCct + "K");
            tCct.setGravity(Gravity.CENTER);
            tCct.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            tCct.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            chip.addView(tCct);

            TextView tTag = new TextView(this);
            tTag.setText(CCT_PRESET_TAGS[i]);
            tTag.setGravity(Gravity.CENTER);
            tTag.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
            chip.addView(tTag);

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i < CCT_PRESETS.length - 1) lp.rightMargin = dp(6);
            presetRow.addView(chip, lp);
            presetChips[i] = chip;
            presetChipCct[i] = tCct;
            presetChipTag[i] = tTag;
        }

        page.addView(buildSliderLabelRow(getString(R.string.lbl_cct),
                getString(R.string.lbl_warm) + " ↔ " + getString(R.string.lbl_cool), null), marginBottom(2));

        cctSlider = new GradientSliderView(this);
        cctSlider.setCompact(compactLayout);
        cctSlider.configure(5000, 8500, 50, 6500, true);
        cctSlider.setColors(
                new int[] { 0xFFFDBA74, 0xFFF8FAFC, 0xFF93C5FD },
                c(R.color.accent), c(R.color.slider_thumb_fill),
                c(R.color.slider_tick), c(R.color.slider_disabled), c(R.color.border_card));
        cctSlider.setOnChangeListener((val, fromUser, finished) -> {
            if (!fromUser || bindingUi) return;
            config = config.withCct(val);
            if (finished) TunerPrefs.save(this, config);
            updateComputedReadouts();
            updatePresetChipStyles();
            applyCurrent(finished);
        });
        page.addView(cctSlider, marginBottom(compactLayout ? 3 : 5));

        tintReadout = new TextView(this);
        page.addView(buildSliderLabelRow(getString(R.string.lbl_tint), null, tintReadout), marginBottom(1));

        tintSlider = new GradientSliderView(this);
        tintSlider.setCompact(compactLayout);
        tintSlider.configure(-10, 10, 1, 0, true);
        tintSlider.setColors(
                new int[] { 0xFFF472B6, 0xFFF8FAFC, 0xFF34D399 },
                c(R.color.accent), c(R.color.slider_thumb_fill),
                c(R.color.slider_tick), c(R.color.slider_disabled), c(R.color.border_card));
        tintSlider.setOnChangeListener((val, fromUser, finished) -> {
            if (!fromUser || bindingUi) return;
            config = config.withTint(val);
            if (finished) TunerPrefs.save(this, config);
            updateComputedReadouts();
            updatePresetChipStyles();
            applyCurrent(finished);
        });
        page.addView(tintSlider, marginBottom(compactLayout ? 2 : 4));

        if (landscapeMode) {
            page.addView(new View(this), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }

        View div = new View(this);
        div.setBackgroundColor(c(R.color.border_subtle));
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1);
        divLp.topMargin = dp(1);
        divLp.bottomMargin = dp(compactLayout ? 4 : 6);
        page.addView(div, divLp);

        TextView modeTitle = new TextView(this);
        modeTitle.setText(R.string.lbl_hw_mode);
        modeTitle.setTextColor(c(R.color.text_primary));
        modeTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, compactLayout ? 11.8f : 13f);
        modeTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        page.addView(modeTitle, marginBottom(compactLayout ? 4 : 5));

        // 1 + 3 + 3 Bento Grid for Odin 3's 7 hardware 3D LUT modes (fits zero-scroll on 1080p landscape):
        // Row 1 (hero):    Mode 0   (Natural)
        // Row 2 (3 cards): Mode 256 (sRGB)              | Mode 257 (Vivid Native D65) | Mode 258 (Cinema P3 2.6)
        // Row 3 (3 cards): Mode 259 (Retro BT.1886 2.4) | Mode 3   (Adaptive +20%)    | Mode 260 (HDR 1.8x +20%)
        LinearLayout heroCard = buildModeCard(0);
        page.addView(heroCard, marginBottom(compactLayout ? 4 : 5));

        LinearLayout midRow = new LinearLayout(this);
        midRow.setOrientation(LinearLayout.HORIZONTAL);
        page.addView(midRow, marginBottom(compactLayout ? 4 : 5));
        for (int i = 1; i <= 3; i++) {
            LinearLayout card = buildModeCard(i);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i < 3) lp.rightMargin = dp(5);
            midRow.addView(card, lp);
        }

        LinearLayout bottomRow = new LinearLayout(this);
        bottomRow.setOrientation(LinearLayout.HORIZONTAL);
        page.addView(bottomRow);
        for (int i = 4; i <= 6; i++) {
            LinearLayout card = buildModeCard(i);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i < 6) lp.rightMargin = dp(5);
            bottomRow.addView(card, lp);
        }

        return page;
    }

    private boolean isHwModeReady(int modeId) {
        if (!calibActive) return false;
        if (modeId == 259 || modeId == 260) return hdrBrightModesActive;
        if (modeId >= 256 && modeId <= 258) return extendedModesActive;
        return true;
    }

    private LinearLayout buildModeCard(final int idx) {
        final int modeId = HW_MODE_IDS[idx];
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER);
        card.setPadding(dp(idx == 0 ? 7 : 4), dp(compactLayout ? 4 : 5), dp(idx == 0 ? 7 : 4), dp(compactLayout ? 4 : 5));
        card.setFocusable(true);
        card.setClickable(true);
        card.setOnClickListener(v -> {
            if (selinuxBlocked) {
                showEnforcingDialog();
                return;
            }
            if (!backendReady || !calibProbed) return;
            if (!calibActive) {
                int msgRes = calibFilePresent ? R.string.toast_need_reboot : R.string.toast_need_calib;
                Toast.makeText(this, msgRes, Toast.LENGTH_SHORT).show();
                if (!calibFilePresent) selectTab(TAB_CALIB);
                return;
            }
            if (!isHwModeReady(modeId)) {
                boolean upgradedPendingReboot = lastReport != null && lastReport.isBuiltinD65;
                Toast.makeText(this,
                        upgradedPendingReboot ? R.string.toast_need_reboot : R.string.toast_need_upgrade,
                        Toast.LENGTH_SHORT).show();
                selectTab(TAB_CALIB);
                return;
            }
            activeHwMode = modeId;
            SurfaceFlingerEngine.setCurrentHwModeHint(modeId);
            syncGammaSliderForMode();
            updateModeChipStyles();
            updateComputedReadouts();
            updatePreviewSummary();
            SurfaceFlingerEngine.setHardwareColorModeAsync(modeId, config, (ok, detail) ->
                    runOnUiThread(() -> {
                        if (!isAlive()) return;
                        if (ok) {
                            Toast.makeText(this,
                                    getString(R.string.toast_mode_set, getString(HW_MODE_LABELS[idx])),
                                    Toast.LENGTH_SHORT).show();
                            refreshProbeAsync(false);
                        } else {
                            Toast.makeText(this, getString(R.string.toast_failed, detail), Toast.LENGTH_SHORT).show();
                        }
                    }));
        });

        TextView tTitle = new TextView(this);
        tTitle.setText(HW_MODE_LABELS[idx]);
        tTitle.setGravity(Gravity.CENTER);
        tTitle.setSingleLine(true);
        tTitle.setEllipsize(TextUtils.TruncateAt.END);
        tTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, idx == 0 ? 11.8f : 11.2f);
        tTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        card.addView(tTitle);

        TextView tDesc = new TextView(this);
        tDesc.setText(HW_MODE_DESCS[idx]);
        tDesc.setGravity(Gravity.CENTER);
        tDesc.setMaxLines(1);
        tDesc.setEllipsize(TextUtils.TruncateAt.END);
        if (idx == 0) {
            tDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.2f);
        } else {
            int maxPx = Math.max(10, Math.round(TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_SP, 8.6f, getResources().getDisplayMetrics())));
            int minPx = Math.max(8, Math.round(TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_SP, 5.5f, getResources().getDisplayMetrics())));
            tDesc.setAutoSizeTextTypeUniformWithConfiguration(
                    minPx, maxPx, 1, TypedValue.COMPLEX_UNIT_PX);
        }
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                idx == 0 ? ViewGroup.LayoutParams.WRAP_CONTENT : ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        dLp.topMargin = dp(1);
        card.addView(tDesc, dLp);

        modeChips[idx] = card;
        modeChipTitle[idx] = tTitle;
        modeChipDesc[idx] = tDesc;
        return card;
    }

    // =========================================================================
    // Tab 1: RGB Channel Gain, Global Saturation & Hardware Gamma (PostBlendIGC)
    // =========================================================================
    private View buildRgbSatPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        rgbSummaryChip = new TextView(this);
        rgbSummaryChip.setTextColor(c(R.color.text_secondary));
        rgbSummaryChip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        rgbSummaryChip.setTypeface(Typeface.MONOSPACE);
        rgbSummaryChip.setPadding(dp(8), dp(2), dp(8), dp(2));
        rgbSummaryChip.setBackground(roundRect(c(R.color.bg_card_subtle), 0, 0, 100));

        page.addView(buildSectionHeader(R.string.sec_rgb, rgbSummaryChip), marginBottom(8));

        rValText = new TextView(this);
        rSlider = new GradientSliderView(this);
        rSlider.setCompact(compactLayout);
        rSlider.configure(50, 100, 1, 100, false);
        rSlider.setColors(
                new int[] { 0xFF9F1239, 0xFFF43F5E, 0xFFFDA4AF },
                0xFFE11D48, c(R.color.slider_thumb_fill),
                c(R.color.slider_tick), c(R.color.slider_disabled), c(R.color.border_card));
        rSlider.setOnChangeListener((val, fromUser, finished) -> {
            if (!fromUser || bindingUi) return;
            config = config.withRed(val);
            if (finished) TunerPrefs.save(this, config);
            updateComputedReadouts();
            applyCurrent(finished);
        });
        page.addView(buildInlineSliderRow(getString(R.string.lbl_red), 0xFFE11D48, rSlider, rValText), marginBottom(6));

        gValText = new TextView(this);
        gSlider = new GradientSliderView(this);
        gSlider.setCompact(compactLayout);
        gSlider.configure(50, 100, 1, 100, false);
        gSlider.setColors(
                new int[] { 0xFF065F46, 0xFF10B981, 0xFF6EE7B7 },
                0xFF059669, c(R.color.slider_thumb_fill),
                c(R.color.slider_tick), c(R.color.slider_disabled), c(R.color.border_card));
        gSlider.setOnChangeListener((val, fromUser, finished) -> {
            if (!fromUser || bindingUi) return;
            config = config.withGreen(val);
            if (finished) TunerPrefs.save(this, config);
            updateComputedReadouts();
            applyCurrent(finished);
        });
        page.addView(buildInlineSliderRow(getString(R.string.lbl_green), 0xFF059669, gSlider, gValText), marginBottom(6));

        bValText = new TextView(this);
        bSlider = new GradientSliderView(this);
        bSlider.setCompact(compactLayout);
        bSlider.configure(50, 100, 1, 100, false);
        bSlider.setColors(
                new int[] { 0xFF1E3A8A, 0xFF3B82F6, 0xFF93C5FD },
                0xFF2563EB, c(R.color.slider_thumb_fill),
                c(R.color.slider_tick), c(R.color.slider_disabled), c(R.color.border_card));
        bSlider.setOnChangeListener((val, fromUser, finished) -> {
            if (!fromUser || bindingUi) return;
            config = config.withBlue(val);
            if (finished) TunerPrefs.save(this, config);
            updateComputedReadouts();
            applyCurrent(finished);
        });
        page.addView(buildInlineSliderRow(getString(R.string.lbl_blue), 0xFF2563EB, bSlider, bValText), marginBottom(8));

        if (landscapeMode) {
            page.addView(new View(this), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }

        View div = new View(this);
        div.setBackgroundColor(c(R.color.border_subtle));
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1);
        divLp.bottomMargin = dp(10);
        page.addView(div, divLp);

        satValText = new TextView(this);
        satValText.setTextColor(c(R.color.text_primary));
        satValText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        satValText.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        page.addView(buildSliderLabelRow(getString(R.string.lbl_sat), null, satValText), marginBottom(2));

        satSlider = new GradientSliderView(this);
        satSlider.setCompact(false);
        satSlider.configure(0, 150, 1, 100, true);
        satSlider.setColors(
                new int[] { 0xFF94A3B8, 0xFF38BDF8, 0xFF8B5CF6, 0xFFEC4899 },
                c(R.color.accent), c(R.color.slider_thumb_fill),
                c(R.color.slider_tick), c(R.color.slider_disabled), c(R.color.border_card));
        satSlider.setOnChangeListener((val, fromUser, finished) -> {
            if (!fromUser || bindingUi) return;
            config = config.withSat(val);
            if (finished) TunerPrefs.save(this, config);
            satValText.setText(val + "%");
            updateComputedReadouts();
            applyCurrent(finished);
        });
        page.addView(satSlider, marginBottom(10));

        gammaValText = new TextView(this);
        gammaValText.setTextColor(c(R.color.text_primary));
        gammaValText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        gammaValText.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        page.addView(buildSliderLabelRow(getString(R.string.lbl_gamma), null, gammaValText), marginBottom(2));

        gammaSlider = new GradientSliderView(this);
        gammaSlider.setCompact(false);
        gammaSlider.configure(TunerPrefs.MIN_GAMMA, TunerPrefs.MAX_GAMMA, 1,
                ColorMath.modeDefaultGammaX100(activeHwMode), true);
        gammaSlider.setColors(
                new int[] { 0xFFE2E8F0, 0xFF94A3B8, 0xFF1E293B },
                c(R.color.accent), c(R.color.slider_thumb_fill),
                c(R.color.slider_tick), c(R.color.slider_disabled), c(R.color.border_card));
        gammaSlider.setOnChangeListener((val, fromUser, finished) -> {
            if (!fromUser || bindingUi) return;
            int modeDef = ColorMath.modeDefaultGammaX100(activeHwMode);
            int stored = (val == modeDef) ? TunerPrefs.DEFAULT_GAMMA : val;
            config = config.withGamma(stored);
            if (finished) TunerPrefs.save(this, config);
            gammaValText.setText(ColorMath.formatGamma(val));
            updateComputedReadouts();
            updatePreviewSummary();
            applyCurrent(finished);
        });
        page.addView(gammaSlider);

        return page;
    }

    // =========================================================================
    // Tab 2: Odin 3 Hardware QDCM V3 Calibration Profile Manager
    // =========================================================================
    @SuppressWarnings("deprecation")
    private View buildCalibPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        calibStatusPill = new TextView(this);
        calibStatusPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        calibStatusPill.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        calibStatusPill.setPadding(dp(8), dp(2), dp(8), dp(2));

        page.addView(buildSectionHeader(R.string.dlg_calib_title, calibStatusPill), marginBottom(9));

        LinearLayout infoBox = new LinearLayout(this);
        infoBox.setOrientation(LinearLayout.VERTICAL);
        infoBox.setBackground(roundRect(c(R.color.bg_card_subtle), c(R.color.border_subtle), 1f, 12f));
        infoBox.setPadding(dp(12), dp(10), dp(12), dp(10));
        page.addView(infoBox, marginBottom(8));

        calibDevLine = new TextView(this);
        calibDevLine.setTextColor(c(R.color.text_primary));
        calibDevLine.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        calibDevLine.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        infoBox.addView(calibDevLine, marginBottom(5));

        calibProfLine = new TextView(this);
        calibProfLine.setTextColor(c(R.color.text_secondary));
        calibProfLine.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f);
        infoBox.addView(calibProfLine);

        LinearLayout noteBox = new LinearLayout(this);
        noteBox.setOrientation(LinearLayout.VERTICAL);
        noteBox.setBackground(roundRect(c(R.color.bg_card_subtle), c(R.color.border_subtle), 1f, 12f));
        noteBox.setPadding(dp(12), dp(9), dp(12), dp(9));
        page.addView(noteBox, marginBottom(8));

        TextView noteLine = new TextView(this);
        noteLine.setText(R.string.dlg_calib_note);
        noteLine.setTextColor(c(R.color.text_muted));
        noteLine.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        noteLine.setLineSpacing(dp(2), 1f);
        noteBox.addView(noteLine);

        calibForceBox = new CheckBox(this);
        calibForceBox.setText(R.string.dlg_force_panel);
        calibForceBox.setTextColor(c(R.color.text_primary));
        calibForceBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        calibForceBox.setVisibility(View.GONE);
        calibForceBox.setOnCheckedChangeListener((btn, checked) -> bindCalibTab());
        page.addView(calibForceBox, marginBottom(6));

        calibMsgBanner = new TextView(this);
        calibMsgBanner.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        calibMsgBanner.setPadding(dp(10), dp(7), dp(10), dp(7));
        calibMsgBanner.setVisibility(View.GONE);
        page.addView(calibMsgBanner, marginBottom(6));

        if (landscapeMode) {
            page.addView(new View(this), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        page.addView(row1, marginBottom(7));

        calibBtnD65 = makeActionButton(R.string.dlg_btn_install_d65, Color.WHITE,
                roundRect(c(R.color.accent), 0, 0, 11f));
        calibBtnD65.setOnClickListener(v -> {
            if (selinuxBlocked) {
                showEnforcingDialog();
                return;
            }
            confirmAndRunCalib(
                    getString(R.string.dlg_confirm_d65_title),
                    getString(R.string.dlg_confirm_d65_msg),
                    getString(R.string.dlg_working_install),
                    () -> CalibrationManager.installBundledD65(getApplicationContext(), calibForceBox.isChecked()));
        });
        LinearLayout.LayoutParams r1L = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        r1L.rightMargin = dp(7);
        row1.addView(calibBtnD65, r1L);

        calibBtnCustom = makeActionButton(R.string.dlg_btn_import_json, c(R.color.text_primary),
                roundRect(c(R.color.bg_card_subtle), c(R.color.border_card), 1f, 11f));
        calibBtnCustom.setOnClickListener(v -> {
            if (selinuxBlocked) {
                showEnforcingDialog();
                return;
            }
            pendingForcePanel = calibForceBox.isChecked();
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            pick.addCategory(Intent.CATEGORY_OPENABLE);
            pick.setType("*/*");
            pick.putExtra(Intent.EXTRA_MIME_TYPES, new String[] { "application/json", "text/plain", "application/octet-stream" });
            try {
                startActivityForResult(pick, REQ_PICK_JSON);
            } catch (Throwable t) {
                Toast.makeText(this, String.valueOf(t.getMessage()), Toast.LENGTH_SHORT).show();
            }
        });
        row1.addView(calibBtnCustom, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        page.addView(row2);

        calibBtnUninstall = makeActionButton(R.string.dlg_btn_uninstall, c(R.color.err_text),
                roundRect(c(R.color.err_bg), (c(R.color.err_text) & 0x00FFFFFF) | 0x44000000, 1f, 11f));
        calibBtnUninstall.setOnClickListener(v -> {
            if (selinuxBlocked) {
                showEnforcingDialog();
                return;
            }
            confirmAndRunCalib(
                    getString(R.string.dlg_confirm_uninstall_title),
                    getString(R.string.dlg_confirm_uninstall_msg),
                    getString(R.string.dlg_working_uninstall),
                    () -> CalibrationManager.uninstallAndRestore(getApplicationContext(), calibForceBox.isChecked()));
        });
        LinearLayout.LayoutParams r2L = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        r2L.rightMargin = dp(7);
        row2.addView(calibBtnUninstall, r2L);

        calibBtnReboot = makeActionButton(R.string.dlg_btn_reboot, c(R.color.text_secondary),
                roundRect(c(R.color.bg_card_subtle), c(R.color.border_card), 1f, 11f));
        calibBtnReboot.setOnClickListener(v -> confirmReboot());
        row2.addView(calibBtnReboot, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        return page;
    }

    // =========================================================================
    // Tab 3: Odin 3 Color Interference Audit, Startup & Diagnostics
    // =========================================================================
    private View buildSystemPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        page.addView(buildSectionHeader(R.string.sec_system, null), marginBottom(compactLayout ? 7 : 9));

        // Card 1: Odin 3 Internal Color Interference Audit
        LinearLayout auditBox = new LinearLayout(this);
        auditBox.setOrientation(LinearLayout.VERTICAL);
        auditBox.setBackground(roundRect(c(R.color.bg_card_subtle), c(R.color.border_subtle), 1, 12));
        auditBox.setPadding(dp(10), dp(compactLayout ? 7 : 9), dp(9), dp(compactLayout ? 7 : 9));
        page.addView(auditBox, marginBottom(compactLayout ? 6 : 8));

        LinearLayout auditTop = new LinearLayout(this);
        auditTop.setOrientation(LinearLayout.HORIZONTAL);
        auditTop.setGravity(Gravity.CENTER_VERTICAL);
        auditBox.addView(auditTop, marginBottom(4));

        TextView auditLbl = new TextView(this);
        auditLbl.setText(R.string.lbl_audit_card);
        auditLbl.setTextColor(c(R.color.text_primary));
        auditLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        auditLbl.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        auditTop.addView(auditLbl);

        auditBadge = new TextView(this);
        auditBadge.setText("…");
        auditBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        auditBadge.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        auditBadge.setPadding(dp(7), dp(2), dp(7), dp(2));
        auditBadge.setBackground(roundRect(c(R.color.bg_card), 0, 0, 100));
        auditBadge.setTextColor(c(R.color.text_muted));
        LinearLayout.LayoutParams abLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        abLp.leftMargin = dp(6);
        auditTop.addView(auditBadge, abLp);

        auditTop.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        btnCleanInterf = buildCompactPillButton(
                R.string.btn_clean_interf,
                c(R.color.bg_card), c(R.color.border_card), c(R.color.text_secondary),
                v -> onCleanInterferenceClicked());
        LinearLayout.LayoutParams ciLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ciLp.leftMargin = dp(5);
        auditTop.addView(btnCleanInterf, ciLp);

        btnAuditDetail = buildCompactPillButton(
                R.string.btn_audit_detail,
                c(R.color.bg_card), c(R.color.border_card), c(R.color.text_primary),
                v -> showAuditDetailDialog());
        LinearLayout.LayoutParams adLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        adLp.leftMargin = dp(5);
        auditTop.addView(btnAuditDetail, adLp);

        auditSummaryLine = new TextView(this);
        auditSummaryLine.setText(R.string.status_checking);
        auditSummaryLine.setTextColor(c(R.color.text_muted));
        auditSummaryLine.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        auditSummaryLine.setSingleLine(true);
        auditSummaryLine.setEllipsize(TextUtils.TruncateAt.END);
        auditBox.addView(auditSummaryLine);

        // Card 2: Boot auto-apply switch
        LinearLayout bootRow = new LinearLayout(this);
        bootRow.setOrientation(LinearLayout.HORIZONTAL);
        bootRow.setGravity(Gravity.CENTER_VERTICAL);
        bootRow.setPadding(dp(10), dp(compactLayout ? 6 : 8), dp(10), dp(compactLayout ? 6 : 8));
        bootRow.setBackground(roundRect(c(R.color.bg_card_subtle), c(R.color.border_subtle), 1, 12));
        page.addView(bootRow, marginBottom(compactLayout ? 6 : 8));

        LinearLayout bootTextCol = new LinearLayout(this);
        bootTextCol.setOrientation(LinearLayout.VERTICAL);
        bootRow.addView(bootTextCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView bootTitle = new TextView(this);
        bootTitle.setText(R.string.lbl_boot_toggle);
        bootTitle.setTextColor(c(R.color.text_primary));
        bootTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        bootTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        bootTextCol.addView(bootTitle);

        TextView bootDesc = new TextView(this);
        bootDesc.setText(R.string.desc_boot_toggle);
        bootDesc.setTextColor(c(R.color.text_muted));
        bootDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.8f);
        bootDesc.setSingleLine(true);
        bootDesc.setEllipsize(TextUtils.TruncateAt.END);
        bootTextCol.addView(bootDesc);

        bootSwitch = new Switch(this);
        bootSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (bindingUi) return;
            config = config.withBootAutoApply(isChecked);
            TunerPrefs.save(this, config);
            TunerPrefs.syncBootReceiver(this, isChecked);
        });
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        swLp.leftMargin = dp(8);
        bootRow.addView(bootSwitch, swLp);

        // Card 3: Battery optimization shortcut
        LinearLayout batRow = new LinearLayout(this);
        batRow.setOrientation(LinearLayout.HORIZONTAL);
        batRow.setGravity(Gravity.CENTER_VERTICAL);
        batRow.setPadding(dp(10), dp(compactLayout ? 7 : 9), dp(10), dp(compactLayout ? 7 : 9));
        batRow.setBackground(roundRect(c(R.color.bg_card_subtle), c(R.color.border_subtle), 1, 12));
        batRow.setFocusable(true);
        batRow.setOnClickListener(v -> requestIgnoreBatteryOptimization());
        page.addView(batRow, marginBottom(compactLayout ? 6 : 8));

        TextView batTitle = new TextView(this);
        batTitle.setText(R.string.lbl_battery);
        batTitle.setTextColor(c(R.color.text_primary));
        batTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        batRow.addView(batTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        batteryBadge = new TextView(this);
        batteryBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        batteryBadge.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        batteryBadge.setPadding(dp(8), dp(2), dp(8), dp(2));
        batRow.addView(batteryBadge);

        // Card 4: Hardware diagnostics box
        LinearLayout diagBox = new LinearLayout(this);
        diagBox.setOrientation(LinearLayout.VERTICAL);
        diagBox.setBackground(roundRect(c(R.color.bg_card_subtle), c(R.color.border_subtle), 1, 12));
        diagBox.setPadding(dp(10), dp(7), dp(10), dp(7));
        page.addView(diagBox, marginBottom(compactLayout ? 6 : 8));

        TextView diagTitle = new TextView(this);
        diagTitle.setText(R.string.sys_diag_title);
        diagTitle.setTextColor(c(R.color.text_secondary));
        diagTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.2f);
        diagTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        diagBox.addView(diagTitle, marginBottom(2));

        sysMetaText = new TextView(this);
        sysMetaText.setTextColor(c(R.color.text_muted));
        sysMetaText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.6f);
        sysMetaText.setTypeface(Typeface.MONOSPACE);
        sysMetaText.setMaxLines(2);
        sysMetaText.setLineSpacing(dp(1.5f), 1f);
        sysMetaText.setEllipsize(TextUtils.TruncateAt.END);
        diagBox.addView(sysMetaText, marginBottom(3));

        TextView verLine = new TextView(this);
        verLine.setText(getString(R.string.ver_footer_fmt, getAppVersionName()));
        verLine.setTextColor(c(R.color.text_muted));
        verLine.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.6f);
        diagBox.addView(verLine);

        if (landscapeMode) {
            page.addView(new View(this), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }

        btnReset = makeActionButton(R.string.btn_reset, c(R.color.err_text),
                roundRect(c(R.color.err_bg), (c(R.color.err_text) & 0x00FFFFFF) | 0x44000000, 1, 11));
        btnReset.setOnClickListener(v -> performResetAll());
        page.addView(btnReset, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        return page;
    }

    // =========================================================================
    // Pane 3: Live Multi-Scene Reference Preview Card (Right Column)
    // =========================================================================
    private View buildPreviewCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundRect(c(R.color.bg_card), c(R.color.border_card), 1f, 16f));
        card.setPadding(dp(9), dp(9), dp(9), dp(8));

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(topRow, marginBottom(7));

        LinearLayout segWrap = new LinearLayout(this);
        segWrap.setOrientation(LinearLayout.HORIZONTAL);
        segWrap.setBackground(roundRect(c(R.color.bg_card_subtle), c(R.color.border_subtle), 1f, 10f));
        segWrap.setPadding(dp(2), dp(2), dp(2), dp(2));
        LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        segLp.rightMargin = dp(6);
        topRow.addView(segWrap, segLp);

        for (int i = 0; i < SCENE_COUNT; i++) {
            final int sceneIdx = i;
            TextView pill = new TextView(this);
            pill.setText(SCENE_LABELS[i]);
            pill.setGravity(Gravity.CENTER);
            pill.setSingleLine(true);
            pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
            pill.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            pill.setPadding(dp(1), dp(4), dp(1), dp(4));
            pill.setFocusable(true);
            pill.setOnClickListener(v -> {
                if (sceneIdx == SCENE_CUSTOM && customPreviewBitmap == null) {
                    launchPreviewPhotoPicker();
                    return;
                }
                setPreviewScene(sceneIdx);
            });
            segWrap.addView(pill, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            previewSceneChips[i] = pill;
        }

        previewCompareBtn = new TextView(this);
        previewCompareBtn.setText(R.string.preview_compare);
        previewCompareBtn.setGravity(Gravity.CENTER);
        previewCompareBtn.setSingleLine(true);
        previewCompareBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        previewCompareBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        previewCompareBtn.setPadding(dp(8), dp(5), dp(8), dp(5));
        previewCompareBtn.setFocusable(true);
        bindCompareTouchListener(previewCompareBtn);
        topRow.addView(previewCompareBtn);

        FrameLayout viewport = new FrameLayout(this);
        viewport.setBackgroundColor(0xFF15181F);
        final float radiusPx = dp(12);
        viewport.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radiusPx);
            }
        });
        viewport.setClipToOutline(true);
        viewport.setClickable(true);
        viewport.setFocusable(true);
        viewport.setOnClickListener(v -> {
            if (previewScene == SCENE_CUSTOM && customPreviewBitmap == null) {
                launchPreviewPhotoPicker();
            } else {
                showFullscreenPreview();
            }
        });

        previewImageView = new ImageView(this);
        previewImageView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        viewport.addView(previewImageView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        previewChartView = new ColorTestChartView(this);
        previewChartView.setVisibility(View.GONE);
        viewport.addView(previewChartView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        previewHdrView = new Hdr10TestSurfaceView(this, 12f, true);
        previewHdrView.setHdrMode(hdrSubMode);
        previewHdrView.setHdrActive(false);
        viewport.addView(previewHdrView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        previewEmptyPrompt = new TextView(this);
        previewEmptyPrompt.setText(R.string.preview_pick_prompt);
        previewEmptyPrompt.setGravity(Gravity.CENTER);
        previewEmptyPrompt.setTextColor(0xFFCBD5E1);
        previewEmptyPrompt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        previewEmptyPrompt.setPadding(dp(16), dp(16), dp(16), dp(16));
        previewEmptyPrompt.setVisibility(View.GONE);
        viewport.addView(previewEmptyPrompt, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        previewCompareOverlay = new TextView(this);
        previewCompareOverlay.setText(R.string.preview_comparing);
        previewCompareOverlay.setTextColor(Color.WHITE);
        previewCompareOverlay.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        previewCompareOverlay.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        previewCompareOverlay.setPadding(dp(10), dp(4), dp(10), dp(4));
        previewCompareOverlay.setBackground(roundRect(0xCC111827, 0x55FFFFFF, 1f, 100f));
        previewCompareOverlay.setVisibility(View.GONE);
        FrameLayout.LayoutParams ovLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START);
        ovLp.leftMargin = dp(8);
        ovLp.topMargin = dp(8);
        viewport.addView(previewCompareOverlay, ovLp);

        card.addView(viewport, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout foot = new LinearLayout(this);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        foot.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams ftLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ftLp.topMargin = dp(6);
        card.addView(foot, ftLp);

        previewSummaryText = new TextView(this);
        previewSummaryText.setTextColor(c(R.color.text_muted));
        previewSummaryText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        previewSummaryText.setSingleLine(true);
        previewSummaryText.setEllipsize(TextUtils.TruncateAt.END);
        foot.addView(previewSummaryText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        previewHdrToggleText = new TextView(this);
        previewHdrToggleText.setTextColor(c(R.color.accent));
        previewHdrToggleText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        previewHdrToggleText.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        previewHdrToggleText.setPadding(dp(7), dp(2), dp(7), dp(2));
        previewHdrToggleText.setBackground(roundRect(c(R.color.accent_soft), c(R.color.accent_border), 0.8f, 100f));
        previewHdrToggleText.setFocusable(true);
        previewHdrToggleText.setVisibility(View.GONE);
        previewHdrToggleText.setOnClickListener(v -> toggleHdrSubMode());
        LinearLayout.LayoutParams htLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        htLp.rightMargin = dp(6);
        foot.addView(previewHdrToggleText, htLp);

        previewActionText = new TextView(this);
        previewActionText.setTextColor(c(R.color.accent));
        previewActionText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        previewActionText.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        previewActionText.setPadding(dp(6), dp(1), dp(2), dp(1));
        previewActionText.setFocusable(true);
        previewActionText.setOnClickListener(v -> {
            if (previewScene == SCENE_CUSTOM) {
                launchPreviewPhotoPicker();
            } else {
                showFullscreenPreview();
            }
        });
        foot.addView(previewActionText);

        return card;
    }

    private void bindCompareTouchListener(View view) {
        view.setOnTouchListener((v, event) -> {
            if (!canCompareNow()) return false;
            int act = event.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                v.getParent().requestDisallowInterceptTouchEvent(true);
                setCompareBypass(true);
                return true;
            }
            if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                v.getParent().requestDisallowInterceptTouchEvent(false);
                setCompareBypass(false);
                return true;
            }
            return true;
        });
    }

    private boolean canCompareNow() {
        return backendReady && config != null && config.enabled && !config.isNeutral(activeHwMode);
    }

    private void setCompareBypass(boolean bypass) {
        if (comparingOriginal == bypass) return;
        comparingOriginal = bypass;
        if (bypass) {
            SurfaceFlingerEngine.applyAsync(config.withEnabled(false), true, null);
        } else {
            SurfaceFlingerEngine.applyAsync(config, true, null);
        }
        updateCompareButtonUi();
        if (refreshFullscreenPreview != null) {
            refreshFullscreenPreview.run();
        }
    }

    private void updateCompareButtonUi() {
        boolean usable = canCompareNow();
        if (previewCompareBtn != null) {
            previewCompareBtn.setAlpha(usable || comparingOriginal ? 1f : 0.42f);
            if (comparingOriginal) {
                previewCompareBtn.setText(R.string.preview_comparing);
                previewCompareBtn.setTextColor(Color.WHITE);
                previewCompareBtn.setBackground(roundRect(c(R.color.accent), 0, 0, 10f));
            } else {
                previewCompareBtn.setText(R.string.preview_compare);
                previewCompareBtn.setTextColor(usable ? c(R.color.accent) : c(R.color.text_muted));
                previewCompareBtn.setBackground(roundRect(
                        usable ? c(R.color.accent_soft) : c(R.color.bg_card_subtle),
                        usable ? c(R.color.accent_border) : c(R.color.border_subtle), 1f, 10f));
            }
        }
        if (previewCompareOverlay != null) {
            previewCompareOverlay.setVisibility(comparingOriginal ? View.VISIBLE : View.GONE);
        }
        updatePreviewSummary();
    }

    private void toggleHdrSubMode() {
        hdrSubMode = (hdrSubMode == Hdr10TestSurfaceView.MODE_PHOTO)
                ? Hdr10TestSurfaceView.MODE_CHART
                : Hdr10TestSurfaceView.MODE_PHOTO;
        updatePreviewSceneUi();
        if (refreshFullscreenPreview != null) {
            refreshFullscreenPreview.run();
        }
    }

    private void setPreviewScene(int sceneIdx) {
        previewScene = Math.max(0, Math.min(SCENE_COUNT - 1, sceneIdx));
        TunerPrefs.savePreviewScene(this, previewScene);
        updatePreviewSceneUi();
        if (refreshFullscreenPreview != null) {
            refreshFullscreenPreview.run();
        }
    }

    private void updateWindowHdrMode(Window w) {
        if (w == null) return;
        boolean wantHdr = (previewScene == SCENE_HDR)
                || (previewScene == SCENE_CUSTOM && customPreviewIsHdr);
        try {
            w.setColorMode(wantHdr ? ActivityInfo.COLOR_MODE_HDR : ActivityInfo.COLOR_MODE_DEFAULT);
        } catch (Throwable ignored) {}
    }

    private void updatePreviewSceneUi() {
        for (int i = 0; i < SCENE_COUNT; i++) {
            TextView pill = previewSceneChips[i];
            if (pill == null) continue;
            boolean sel = (i == previewScene);
            if (sel) {
                pill.setBackground(roundRect(c(R.color.bg_card), c(R.color.border_card), 0.8f, 8f));
                pill.setTextColor(c(R.color.accent));
                pill.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            } else {
                pill.setBackground(null);
                pill.setTextColor(c(R.color.text_secondary));
                pill.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            }
        }

        if (previewImageView == null || previewChartView == null
                || previewHdrView == null || previewEmptyPrompt == null) return;

        boolean fsOpen = activeFullscreenDialog != null && activeFullscreenDialog.isShowing();

        if (previewScene == SCENE_HDR) {
            previewImageView.setVisibility(View.GONE);
            previewChartView.setVisibility(View.GONE);
            previewEmptyPrompt.setVisibility(View.GONE);
            previewHdrView.setHdrMode(hdrSubMode);
            previewHdrView.setHdrActive(!fsOpen);
        } else if (previewScene == SCENE_CHART) {
            previewHdrView.setHdrActive(false);
            previewImageView.setVisibility(View.GONE);
            previewEmptyPrompt.setVisibility(View.GONE);
            previewChartView.setVisibility(View.VISIBLE);
        } else if (previewScene == SCENE_CUSTOM) {
            previewHdrView.setHdrActive(false);
            previewChartView.setVisibility(View.GONE);
            if (customPreviewBitmap != null) {
                previewEmptyPrompt.setVisibility(View.GONE);
                previewImageView.setVisibility(View.VISIBLE);
                previewImageView.setImageBitmap(customPreviewBitmap);
            } else {
                previewImageView.setVisibility(View.GONE);
                previewEmptyPrompt.setVisibility(View.VISIBLE);
            }
        } else {
            previewHdrView.setHdrActive(false);
            previewChartView.setVisibility(View.GONE);
            previewEmptyPrompt.setVisibility(View.GONE);
            previewImageView.setVisibility(View.VISIBLE);
            previewImageView.setImageResource(previewScene == SCENE_GAME
                    ? R.drawable.preview_game
                    : R.drawable.preview_natural);
        }

        if (previewHdrToggleText != null) {
            previewHdrToggleText.setVisibility(previewScene == SCENE_HDR ? View.VISIBLE : View.GONE);
            previewHdrToggleText.setText(hdrSubMode == Hdr10TestSurfaceView.MODE_PHOTO
                    ? R.string.hdr_to_chart
                    : R.string.hdr_to_photo);
        }
        if (previewActionText != null) {
            previewActionText.setText(previewScene == SCENE_CUSTOM
                    ? R.string.preview_change_img
                    : R.string.preview_fullscreen_hint);
        }
        updateWindowHdrMode(getWindow());
        updatePreviewSummary();
    }

    private void showFullscreenPreview() {
        if (!isAlive()) return;
        if (activeFullscreenDialog != null && activeFullscreenDialog.isShowing()) {
            activeFullscreenDialog.dismiss();
        }
        if (previewHdrView != null) {
            previewHdrView.setHdrActive(false);
        }
        Dialog dlg = new Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        activeFullscreenDialog = dlg;

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF0B0E14);

        ImageView fullImg = new ImageView(this);
        fullImg.setScaleType(ImageView.ScaleType.FIT_CENTER);
        fullImg.setOnClickListener(v -> dlg.dismiss());
        root.addView(fullImg, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        ColorTestChartView fullChart = new ColorTestChartView(this);
        fullChart.setOnClickListener(v -> dlg.dismiss());
        root.addView(fullChart, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        Hdr10TestSurfaceView fullHdr = new Hdr10TestSurfaceView(this, 0f, false);
        fullHdr.setHdrMode(hdrSubMode);
        fullHdr.setOnClickListener(v -> dlg.dismiss());
        root.addView(fullHdr, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView cmpOverlay = new TextView(this);
        cmpOverlay.setText(R.string.preview_comparing);
        cmpOverlay.setTextColor(Color.WHITE);
        cmpOverlay.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        cmpOverlay.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        cmpOverlay.setPadding(dp(12), dp(5), dp(12), dp(5));
        cmpOverlay.setBackground(roundRect(0xCC111827, 0x55FFFFFF, 1f, 100f));
        FrameLayout.LayoutParams ovLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START);
        ovLp.leftMargin = dp(18);
        ovLp.topMargin = dp(18);
        root.addView(cmpOverlay, ovLp);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), dp(6), dp(8), dp(6));
        bar.setBackground(roundRect(0xCC161B24, 0x33FFFFFF, 1f, 100f));

        final TextView[] fsPills = new TextView[SCENE_COUNT];
        for (int i = 0; i < SCENE_COUNT; i++) {
            final int idx = i;
            TextView p = new TextView(this);
            p.setText(SCENE_LABELS[i]);
            p.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            p.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            p.setPadding(dp(10), dp(5), dp(10), dp(5));
            p.setOnClickListener(v -> {
                if (idx == SCENE_CUSTOM && customPreviewBitmap == null) {
                    dlg.dismiss();
                    launchPreviewPhotoPicker();
                    return;
                }
                setPreviewScene(idx);
            });
            bar.addView(p);
            fsPills[i] = p;
        }

        View vDiv = new View(this);
        vDiv.setBackgroundColor(0x33FFFFFF);
        LinearLayout.LayoutParams vdLp = new LinearLayout.LayoutParams(1, dp(16));
        vdLp.leftMargin = dp(6);
        vdLp.rightMargin = dp(6);
        bar.addView(vDiv, vdLp);

        TextView fsHdrToggle = new TextView(this);
        fsHdrToggle.setTextColor(0xFF93C5FD);
        fsHdrToggle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        fsHdrToggle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        fsHdrToggle.setPadding(dp(10), dp(5), dp(10), dp(5));
        fsHdrToggle.setOnClickListener(v -> toggleHdrSubMode());
        bar.addView(fsHdrToggle);

        TextView fsCompare = new TextView(this);
        fsCompare.setText(R.string.preview_compare);
        fsCompare.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        fsCompare.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        fsCompare.setPadding(dp(10), dp(5), dp(10), dp(5));
        bindCompareTouchListener(fsCompare);
        bar.addView(fsCompare);

        TextView fsClose = new TextView(this);
        fsClose.setText(R.string.dlg_btn_close);
        fsClose.setTextColor(0xFFE2E8F0);
        fsClose.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        fsClose.setPadding(dp(10), dp(5), dp(10), dp(5));
        fsClose.setOnClickListener(v -> dlg.dismiss());
        LinearLayout.LayoutParams clLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clLp.leftMargin = dp(4);
        bar.addView(fsClose, clLp);

        FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        barLp.bottomMargin = dp(18);
        root.addView(bar, barLp);

        Runnable syncFs = () -> {
            if (previewScene == SCENE_HDR) {
                fullImg.setVisibility(View.GONE);
                fullChart.setVisibility(View.GONE);
                fullHdr.setHdrMode(hdrSubMode);
                fullHdr.setHdrActive(true);
            } else if (previewScene == SCENE_CHART) {
                fullHdr.setHdrActive(false);
                fullImg.setVisibility(View.GONE);
                fullChart.setVisibility(View.VISIBLE);
            } else {
                fullHdr.setHdrActive(false);
                fullChart.setVisibility(View.GONE);
                fullImg.setVisibility(View.VISIBLE);
                if (previewScene == SCENE_CUSTOM && customPreviewBitmap != null) {
                    fullImg.setImageBitmap(customPreviewBitmap);
                } else {
                    fullImg.setImageResource(previewScene == SCENE_GAME
                            ? R.drawable.preview_game
                            : R.drawable.preview_natural);
                }
            }
            fsHdrToggle.setVisibility(previewScene == SCENE_HDR ? View.VISIBLE : View.GONE);
            fsHdrToggle.setText(hdrSubMode == Hdr10TestSurfaceView.MODE_PHOTO
                    ? R.string.hdr_to_chart
                    : R.string.hdr_to_photo);
            updateWindowHdrMode(dlg.getWindow());
            for (int i = 0; i < SCENE_COUNT; i++) {
                boolean sel = (i == previewScene);
                fsPills[i].setTextColor(sel ? Color.WHITE : 0xFF94A3B8);
                fsPills[i].setBackground(sel ? roundRect(c(R.color.accent), 0, 0, 100f) : null);
            }
            boolean usable = canCompareNow();
            fsCompare.setAlpha(usable || comparingOriginal ? 1f : 0.4f);
            fsCompare.setText(comparingOriginal ? R.string.preview_comparing : R.string.preview_compare);
            fsCompare.setTextColor(comparingOriginal ? Color.WHITE : 0xFF93C5FD);
            fsCompare.setBackground(comparingOriginal ? roundRect(c(R.color.accent), 0, 0, 100f) : null);
            cmpOverlay.setVisibility(comparingOriginal ? View.VISIBLE : View.GONE);
        };

        refreshFullscreenPreview = syncFs;
        dlg.setOnDismissListener(d -> {
            fullHdr.releaseHdrLayer();
            if (comparingOriginal) setCompareBypass(false);
            refreshFullscreenPreview = null;
            if (activeFullscreenDialog == dlg) activeFullscreenDialog = null;
            updatePreviewSceneUi();
        });

        dlg.setContentView(root);
        Window w = dlg.getWindow();
        if (w != null) {
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            w.setBackgroundDrawable(new ColorDrawable(0xFF0B0E14));
        }
        syncFs.run();
        dlg.show();
    }

    @SuppressWarnings("deprecation")
    private void launchPreviewPhotoPicker() {
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        pick.addCategory(Intent.CATEGORY_OPENABLE);
        pick.setType("image/*");
        try {
            startActivityForResult(pick, REQ_PICK_PREVIEW);
        } catch (Throwable t) {
            Toast.makeText(this, String.valueOf(t.getMessage()), Toast.LENGTH_SHORT).show();
        }
    }

    private static boolean detectHdrBitmap(Bitmap bmp) {
        if (bmp == null) return false;
        if (Build.VERSION.SDK_INT >= 34 && bmp.hasGainmap()) return true;
        ColorSpace cs = bmp.getColorSpace();
        if (cs != null) {
            String name = cs.getName();
            if (name != null && (name.contains("PQ") || name.contains("HLG") || name.contains("2020"))) {
                return true;
            }
        }
        return false;
    }

    private Bitmap decodePreviewFile(File file) {
        try {
            ImageDecoder.Source src = ImageDecoder.createSource(file);
            return ImageDecoder.decodeBitmap(src, (decoder, info, s) -> {
                int w = info.getSize().getWidth();
                int h = info.getSize().getHeight();
                int maxDim = Math.max(w, h);
                if (maxDim > 1440) {
                    float scale = 1440f / maxDim;
                    decoder.setTargetSize(Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)));
                }
            });
        } catch (Throwable ignored) {
            return BitmapFactory.decodeFile(file.getAbsolutePath());
        }
    }

    private void loadSavedCustomPreviewAsync() {
        runBg(ioExecutor, () -> {
            File f = new File(getFilesDir(), CUSTOM_PREVIEW_FILE);
            if (!f.exists()) return;
            Bitmap bmp = decodePreviewFile(f);
            if (bmp != null) {
                boolean isHdr = detectHdrBitmap(bmp);
                runOnUiThread(() -> {
                    if (!isAlive()) return;
                    customPreviewBitmap = bmp;
                    customPreviewIsHdr = isHdr;
                    updatePreviewSceneUi();
                });
            }
        });
    }

    private void importCustomPreviewImage(Uri uri) {
        runBg(ioExecutor, () -> {
            Bitmap decoded = null;
            boolean isHdr = false;
            try {
                File dst = new File(getFilesDir(), CUSTOM_PREVIEW_FILE);
                File tmp = new File(getFilesDir(), CUSTOM_PREVIEW_FILE + ".tmp");
                int total = 0;
                try (InputStream in = getContentResolver().openInputStream(uri);
                     FileOutputStream fos = new FileOutputStream(tmp)) {
                    if (in == null) throw new IllegalStateException("null stream");
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        total += n;
                        if (total > MAX_PREVIEW_BYTES) {
                            throw new IllegalStateException("Image exceeds 20 MB");
                        }
                        fos.write(buf, 0, n);
                    }
                }
                //noinspection ResultOfMethodCallIgnored
                dst.delete();
                //noinspection ResultOfMethodCallIgnored
                tmp.renameTo(dst);
                decoded = decodePreviewFile(dst);
                isHdr = detectHdrBitmap(decoded);
            } catch (Throwable ignored) {}

            final Bitmap result = decoded;
            final boolean hdrFlag = isHdr;
            runOnUiThread(() -> {
                if (!isAlive()) return;
                if (result != null) {
                    customPreviewBitmap = result;
                    customPreviewIsHdr = hdrFlag;
                    setPreviewScene(SCENE_CUSTOM);
                } else {
                    Toast.makeText(this, R.string.preview_pick_failed, Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    // =========================================================================
    // Shared UI Builders
    // =========================================================================
    private LinearLayout buildSectionHeader(int titleRes, View rightAccessory) {
        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText(titleRes);
        title.setTextColor(c(R.color.text_primary));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, compactLayout ? 13f : 14f);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        hdr.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (rightAccessory != null) {
            hdr.addView(rightAccessory);
        }
        return hdr;
    }

    private LinearLayout buildInlineSliderRow(String label, int badgeColor, GradientSliderView slider, TextView valueView) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        TextView lbl = new TextView(this);
        lbl.setText(label);
        lbl.setTextColor(badgeColor);
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        lbl.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        LinearLayout.LayoutParams lblLp = new LinearLayout.LayoutParams(dp(36), ViewGroup.LayoutParams.WRAP_CONTENT);
        lblLp.rightMargin = dp(4);
        row.addView(lbl, lblLp);

        row.addView(slider, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        valueView.setTextColor(c(R.color.text_primary));
        valueView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        valueView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        valueView.setGravity(Gravity.END);
        LinearLayout.LayoutParams valLp = new LinearLayout.LayoutParams(dp(40), ViewGroup.LayoutParams.WRAP_CONTENT);
        valLp.leftMargin = dp(4);
        row.addView(valueView, valLp);

        return row;
    }

    private LinearLayout buildSliderLabelRow(String leftLabel, String rightHint, TextView rightValueView) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        TextView left = new TextView(this);
        left.setText(leftLabel);
        left.setTextColor(c(R.color.text_secondary));
        left.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        row.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (rightValueView != null) {
            rightValueView.setTextColor(c(R.color.text_primary));
            rightValueView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            rightValueView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            row.addView(rightValueView);
        } else if (rightHint != null) {
            TextView hint = new TextView(this);
            hint.setText(rightHint);
            hint.setTextColor(c(R.color.text_muted));
            hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            row.addView(hint);
        }
        return row;
    }

    private TextView buildCompactPillButton(int textRes, int bgColor, int strokeColor, int textColor, View.OnClickListener onClick) {
        TextView btn = new TextView(this);
        btn.setText(textRes);
        btn.setGravity(Gravity.CENTER);
        btn.setSingleLine(true);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.2f);
        btn.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        btn.setTextColor(textColor);
        btn.setBackground(roundRect(bgColor, strokeColor, strokeColor != 0 ? 1f : 0f, 8f));
        btn.setPadding(dp(8), dp(compactLayout ? 4 : 5), dp(8), dp(compactLayout ? 4 : 5));
        btn.setFocusable(true);
        btn.setOnClickListener(onClick);
        return btn;
    }

    private TextView makeActionButton(int textRes, int textColor, GradientDrawable bg) {
        TextView b = new TextView(this);
        b.setText(textRes);
        b.setGravity(Gravity.CENTER);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        b.setTextColor(textColor);
        b.setBackground(bg);
        b.setPadding(dp(8), dp(compactLayout ? 8 : 10), dp(8), dp(compactLayout ? 8 : 10));
        b.setFocusable(true);
        return b;
    }

    private LinearLayout.LayoutParams marginBottom(int dpVal) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(dpVal);
        return lp;
    }

    // =========================================================================
    // State Binding & Hardware Sync
    // =========================================================================
    private void performResetAll() {
        boolean hadGamma = config.isGammaOverride(activeHwMode);
        config = TunerPrefs.Config.defaults(config.bootAutoApply).withEnabled(config.enabled);
        TunerPrefs.save(this, config);
        bindStateToUi();
        applyCurrent(true, hadGamma);
        Toast.makeText(this, R.string.toast_reset, Toast.LENGTH_SHORT).show();
    }

    private void syncGammaSliderForMode() {
        if (gammaSlider == null || gammaValText == null || config == null) return;
        int modeDef = ColorMath.modeDefaultGammaX100(activeHwMode);
        int effGamma = config.effectiveGammaX100(activeHwMode);
        boolean prevBinding = bindingUi;
        bindingUi = true;
        try {
            gammaSlider.configure(TunerPrefs.MIN_GAMMA, TunerPrefs.MAX_GAMMA, 1, modeDef, true);
            gammaSlider.setValue(effGamma);
            gammaValText.setText(ColorMath.formatGamma(effGamma));
        } finally {
            bindingUi = prevBinding;
        }
    }

    private void bindStateToUi() {
        bindingUi = true;
        try {
            masterSwitch.setChecked(config.enabled);
            masterLabel.setText(config.enabled ? R.string.master_on : R.string.master_off);
            masterLabel.setTextColor(config.enabled ? c(R.color.accent) : c(R.color.text_muted));

            cctSlider.setEnabled(config.enabled);
            tintSlider.setEnabled(config.enabled);
            rSlider.setEnabled(config.enabled);
            gSlider.setEnabled(config.enabled);
            bSlider.setEnabled(config.enabled);
            satSlider.setEnabled(config.enabled);
            gammaSlider.setEnabled(config.enabled);

            cctSlider.setValue(config.cct);
            tintSlider.setValue(config.tint);
            rSlider.setValue(config.redPct);
            gSlider.setValue(config.greenPct);
            bSlider.setValue(config.bluePct);
            satSlider.setValue(config.satPct);
            satValText.setText(config.satPct + "%");
            syncGammaSliderForMode();

            bootSwitch.setChecked(config.bootAutoApply);

            updateComputedReadouts();
            updatePresetChipStyles();
            updateModeChipStyles();
            bindCalibTab();
        } finally {
            bindingUi = false;
        }
    }

    private static String formatShortPanel(String panel) {
        if (panel == null || panel.isEmpty()) return "panel?";
        if (panel.toLowerCase(Locale.US).contains("icna3520")) return "icna3520";
        return panel.length() > 16 ? panel.substring(0, 16) : panel;
    }

    private void updateComputedReadouts() {
        ColorMath.Result cm = ColorMath.compute(
                config.cct, config.tint, config.redPct, config.greenPct, config.bluePct);
        cctReadout.setText(config.cct + " K");
        lumChip.setText(getString(R.string.lum_fmt, cm.lumRetentionPct));

        if (config.tint == 0) {
            tintReadout.setText(R.string.tint_zero);
        } else if (config.tint < 0) {
            tintReadout.setText(getString(R.string.tint_mag, config.tint));
        } else {
            tintReadout.setText(getString(R.string.tint_grn, config.tint));
        }

        swatchDot.setBackground(roundRect(cm.swatchColor, c(R.color.border_card), 1f, 100f));
        if (railSwatchDot != null) {
            railSwatchDot.setBackground(roundRect(cm.swatchColor, c(R.color.border_card), 0.8f, 100f));
        }
        if (railCctText != null) {
            railCctText.setText(config.enabled ? (config.cct + "K") : getString(R.string.master_off));
        }

        rValText.setText(config.redPct + "%");
        gValText.setText(config.greenPct + "%");
        bValText.setText(config.bluePct + "%");
        rgbSummaryChip.setText(String.format(Locale.US, "R %.3f · G %.3f · B %.3f", cm.r, cm.g, cm.b));

        if (sysMetaText != null && lastReport != null && backendReady) {
            String mat;
            boolean gammaOvr = config.isGammaOverride(activeHwMode);
            if (!config.enabled || (cm.isIdentity && !gammaOvr)) {
                mat = "1.000 / 1.000 / 1.000";
            } else if (gammaOvr) {
                mat = String.format(Locale.US, "%.3f / %.3f / %.3f (γ%s)",
                        cm.r, cm.g, cm.b, ColorMath.formatGamma(config.effectiveGammaX100(activeHwMode)));
            } else {
                mat = String.format(Locale.US, "%.3f / %.3f / %.3f", cm.r, cm.g, cm.b);
            }
            sysMetaText.setText(getString(R.string.sys_meta_fmt,
                    lastReport.backendLabel, lastReport.selinuxMode, formatShortPanel(lastReport.panel), mat));
        }

        if (btnResetTop != null) {
            boolean tuned = !config.isNeutral(activeHwMode);
            btnResetTop.setEnabled(tuned);
            btnResetTop.setAlpha(tuned ? 1f : 0.42f);
            btnResetTop.setTextColor(tuned ? c(R.color.err_text) : c(R.color.text_muted));
            btnResetTop.setBackground(roundRect(
                    tuned ? c(R.color.err_bg) : c(R.color.bg_card_subtle),
                    tuned ? ((c(R.color.err_text) & 0x00FFFFFF) | 0x44000000) : c(R.color.border_subtle),
                    1f, 100f));
        }

        updateCompareButtonUi();
    }

    private String getActiveGamutLabel() {
        if (!calibActive) return null;
        for (int i = 0; i < HW_MODE_IDS.length; i++) {
            if (HW_MODE_IDS[i] == activeHwMode) {
                return getString(HW_MODE_GAMUTS[i]);
            }
        }
        return null;
    }

    private void updatePreviewSummary() {
        if (previewSummaryText == null || config == null) return;
        if (comparingOriginal) {
            previewSummaryText.setText(R.string.preview_comparing);
            previewSummaryText.setTextColor(c(R.color.accent));
            return;
        }
        previewSummaryText.setTextColor(c(R.color.text_muted));
        String gamutStr = getActiveGamutLabel();
        if (!config.enabled) {
            if (gamutStr != null) {
                previewSummaryText.setText(getString(R.string.preview_summary_off_fmt, gamutStr));
            } else {
                previewSummaryText.setText(R.string.preview_summary_off);
            }
            return;
        }
        previewSummaryText.setText(getString(R.string.preview_summary_fmt,
                config.cct, config.satPct,
                ColorMath.formatGamma(config.effectiveGammaX100(activeHwMode)),
                gamutStr != null ? gamutStr : "-"));
    }

    private void updatePresetChipStyles() {
        for (int i = 0; i < CCT_PRESETS.length; i++) {
            LinearLayout chip = presetChips[i];
            if (chip == null) continue;
            boolean active = config.enabled && config.cct == CCT_PRESETS[i] && config.tint == 0;
            chip.setAlpha(config.enabled ? 1.0f : 0.48f);
            if (active) {
                chip.setBackground(roundRect(c(R.color.accent_soft), c(R.color.accent_border), 1.2f, 10f));
                presetChipCct[i].setTextColor(c(R.color.accent));
                presetChipTag[i].setTextColor(c(R.color.accent));
            } else {
                chip.setBackground(roundRect(c(R.color.bg_card_subtle), c(R.color.border_subtle), 1f, 10f));
                presetChipCct[i].setTextColor(c(R.color.text_primary));
                presetChipTag[i].setTextColor(c(R.color.text_muted));
            }
        }
    }

    private void updateModeChipStyles() {
        boolean wrongDevice = lastReport != null && lastReport.backendReady && !lastReport.hardwareOk;
        boolean pendingReboot = sessionPendingReboot
                || (lastReport != null && ("pending".equals(lastReport.activation)
                || (lastReport.isBuiltinD65 && !lastReport.hdrBrightModesActive)))
                || (calibFilePresent && !calibActive);
        boolean modesUsable = backendReady && calibProbed && calibActive;

        if (headerCalibPill != null) {
            if (!calibProbed || !backendReady) {
                headerCalibPill.setVisibility(View.GONE);
            } else if (wrongDevice) {
                headerCalibPill.setVisibility(View.VISIBLE);
                headerCalibPill.setText(R.string.calib_unsupported);
                headerCalibPill.setTextColor(c(R.color.text_muted));
                headerCalibPill.setBackground(roundRect(c(R.color.bg_card_subtle), c(R.color.border_subtle), 1f, 100));
            } else if (pendingReboot) {
                headerCalibPill.setVisibility(View.VISIBLE);
                headerCalibPill.setText(R.string.calib_reboot);
                headerCalibPill.setTextColor(c(R.color.warn_text));
                headerCalibPill.setBackground(roundRect(c(R.color.warn_bg), 0, 0, 100));
            } else if (calibActive) {
                headerCalibPill.setVisibility(View.VISIBLE);
                headerCalibPill.setText(R.string.calib_active);
                headerCalibPill.setTextColor(c(R.color.ok_text));
                headerCalibPill.setBackground(roundRect(c(R.color.ok_bg), 0, 0, 100));
            } else {
                headerCalibPill.setVisibility(View.VISIBLE);
                headerCalibPill.setText(R.string.calib_missing);
                headerCalibPill.setTextColor(c(R.color.accent));
                headerCalibPill.setBackground(roundRect(c(R.color.accent_soft), c(R.color.accent_border), 1f, 100));
            }
        }

        for (int i = 0; i < HW_MODE_IDS.length; i++) {
            LinearLayout card = modeChips[i];
            if (card == null) continue;
            boolean cardUsable = modesUsable && isHwModeReady(HW_MODE_IDS[i]);
            card.setAlpha(cardUsable ? 1.0f : 0.45f);
            boolean active = cardUsable && (HW_MODE_IDS[i] == activeHwMode);
            if (active) {
                card.setBackground(roundRect(c(R.color.accent_soft), c(R.color.accent_border), 1.3f, 12f));
                if (modeChipTitle[i] != null) modeChipTitle[i].setTextColor(c(R.color.accent));
                if (modeChipDesc[i] != null) modeChipDesc[i].setTextColor(c(R.color.accent));
            } else {
                card.setBackground(roundRect(c(R.color.bg_card_subtle), c(R.color.border_subtle), 1f, 12f));
                if (modeChipTitle[i] != null) {
                    modeChipTitle[i].setTextColor(cardUsable ? c(R.color.text_primary) : c(R.color.text_muted));
                }
                if (modeChipDesc[i] != null) modeChipDesc[i].setTextColor(c(R.color.text_muted));
            }
        }
        updatePreviewSummary();
    }

    private void bindCalibTab() {
        if (calibStatusPill == null) return;
        InterferenceAuditor.AuditReport st = lastReport;
        boolean forceChecked = calibForceBox != null && calibForceBox.isChecked();
        boolean canOp = !calibBusy && backendReady && st != null && st.canOperate(forceChecked);

        if (st == null || !st.backendReady) {
            calibStatusPill.setText(selinuxBlocked ? R.string.status_enforcing : R.string.status_checking);
            calibStatusPill.setTextColor(selinuxBlocked ? c(R.color.warn_text) : c(R.color.text_muted));
            calibStatusPill.setBackground(roundRect(
                    selinuxBlocked ? c(R.color.warn_bg) : c(R.color.bg_card_subtle), 0, 0, 100));
            calibDevLine.setText(selinuxBlocked ? R.string.audit_desc_enforcing : R.string.status_checking);
            calibProfLine.setText(R.string.dlg_prof_none);
            calibForceBox.setVisibility(View.GONE);
        } else {
            String panelBadge;
            if ("match".equals(st.panelState)) {
                panelBadge = getString(R.string.dlg_panel_match);
            } else if ("unknown".equals(st.panelState)) {
                panelBadge = getString(R.string.dlg_panel_unknown);
            } else {
                panelBadge = (st.panel.isEmpty() ? "?" : st.panel) + " (" + getString(R.string.dlg_panel_mismatch) + ")";
            }
            calibDevLine.setText(getString(R.string.dlg_dev_fmt,
                    st.model.isEmpty() ? st.device : st.model,
                    st.soc.isEmpty() ? "-" : st.soc,
                    panelBadge));

            if (!st.calibFilePresent) {
                calibProfLine.setText(R.string.dlg_prof_none);
            } else if (st.isBuiltinD65) {
                calibProfLine.setText(R.string.dlg_prof_builtin);
            } else if (st.isLegacyBuiltinD65) {
                calibProfLine.setText(R.string.dlg_prof_legacy);
            } else {
                String shortMd5 = st.dataMd5.length() >= 10 ? st.dataMd5.substring(0, 10) : st.dataMd5;
                calibProfLine.setText(getString(R.string.dlg_prof_custom, shortMd5));
            }

            calibForceBox.setVisibility(st.hardwareOk && "unknown".equals(st.panelState) ? View.VISIBLE : View.GONE);

            boolean pendingReboot = sessionPendingReboot
                    || "pending".equals(st.activation)
                    || (st.calibFilePresent && !st.calibActive)
                    || (st.isBuiltinD65 && !st.hdrBrightModesActive);
            if (!st.hardwareOk) {
                calibStatusPill.setText(R.string.dlg_st_wrong_dev);
                calibStatusPill.setTextColor(c(R.color.err_text));
                calibStatusPill.setBackground(roundRect(c(R.color.err_bg), 0, 0, 100));
            } else if ("mismatch".equals(st.panelState)) {
                calibStatusPill.setText(R.string.dlg_st_panel_mismatch);
                calibStatusPill.setTextColor(c(R.color.err_text));
                calibStatusPill.setBackground(roundRect(c(R.color.err_bg), 0, 0, 100));
            } else if (pendingReboot) {
                calibStatusPill.setText(R.string.dlg_st_pending);
                calibStatusPill.setTextColor(c(R.color.warn_text));
                calibStatusPill.setBackground(roundRect(c(R.color.warn_bg), 0, 0, 100));
            } else if (st.calibActive) {
                calibStatusPill.setText(R.string.dlg_st_active);
                calibStatusPill.setTextColor(c(R.color.ok_text));
                calibStatusPill.setBackground(roundRect(c(R.color.ok_bg), 0, 0, 100));
            } else if (st.calibFilePresent) {
                calibStatusPill.setText(R.string.dlg_st_unconfirmed);
                calibStatusPill.setTextColor(c(R.color.warn_text));
                calibStatusPill.setBackground(roundRect(c(R.color.warn_bg), 0, 0, 100));
            } else {
                calibStatusPill.setText(R.string.dlg_st_stock);
                calibStatusPill.setTextColor(c(R.color.text_secondary));
                calibStatusPill.setBackground(roundRect(c(R.color.bg_card_subtle), 0, 0, 100));
            }

            if (pendingReboot) {
                calibBtnReboot.setTextColor(c(R.color.warn_text));
                calibBtnReboot.setBackground(roundRect(c(R.color.warn_bg),
                        (c(R.color.warn_text) & 0x00FFFFFF) | 0x55000000, 1f, 11f));
            } else {
                calibBtnReboot.setTextColor(c(R.color.text_secondary));
                calibBtnReboot.setBackground(roundRect(c(R.color.bg_card_subtle), c(R.color.border_card), 1f, 11f));
            }
        }

        calibBtnD65.setEnabled(canOp);
        calibBtnD65.setAlpha(canOp ? 1f : 0.42f);
        calibBtnCustom.setEnabled(canOp);
        calibBtnCustom.setAlpha(canOp ? 1f : 0.42f);

        boolean canUninstall = canOp && st != null && st.calibFilePresent;
        calibBtnUninstall.setEnabled(canUninstall);
        calibBtnUninstall.setAlpha(canUninstall ? 1f : 0.42f);

        boolean canReboot = !calibBusy && backendReady;
        calibBtnReboot.setEnabled(canReboot);
        calibBtnReboot.setAlpha(canReboot ? 1f : 0.42f);
    }

    private void updateBatteryStatus() {
        if (batteryBadge == null) return;
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        boolean ignored = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        if (ignored) {
            batteryBadge.setText(R.string.battery_ignored);
            batteryBadge.setTextColor(c(R.color.ok_text));
            batteryBadge.setBackground(roundRect(c(R.color.ok_bg), 0, 0, 100));
        } else {
            batteryBadge.setText(R.string.battery_restricted);
            batteryBadge.setTextColor(c(R.color.warn_text));
            batteryBadge.setBackground(roundRect(c(R.color.warn_bg), 0, 0, 100));
        }
    }

    private void requestIgnoreBatteryOptimization() {
        try {
            Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            intent.setData(Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Throwable ignored) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Throwable ignored2) {}
        }
    }

    private void applyCurrent(boolean immediate) {
        applyCurrent(immediate, false);
    }

    private void applyCurrent(boolean immediate, boolean forceIgc) {
        final TunerPrefs.Config snapshot = config;
        SurfaceFlingerEngine.applyAsync(snapshot, immediate, forceIgc, (ok, detail) -> runOnUiThread(() -> {
            if (!isAlive()) return;
            if (!ok && immediate) {
                if (PServerExecutor.isBlockedBySelinux()) {
                    showEnforcingDialog();
                } else {
                    Toast.makeText(this, getString(R.string.toast_failed, detail), Toast.LENGTH_SHORT).show();
                }
            }
        }));
    }

    private void refreshProbeAsync(boolean reapplyIfActive) {
        runBg(probeExecutor, () -> {
            InterferenceAuditor.AuditReport report = CalibrationManager.probe(getApplicationContext(), config);
            if (report.backendReady) {
                SurfaceFlingerEngine.setCurrentHwModeHint(report.displayColorMode);
                SurfaceFlingerEngine.setCalibratedProfileHint(report.calibActive);
                TunerPrefs.saveCalibratedHint(getApplicationContext(), report.calibActive);
                if (reapplyIfActive && config.enabled && !config.isNeutral(report.displayColorMode)) {
                    SurfaceFlingerEngine.applySync(config, config.isGammaOverride(report.displayColorMode));
                    report = CalibrationManager.probe(getApplicationContext(), config);
                }
            }
            final InterferenceAuditor.AuditReport finalReport = report;
            runOnUiThread(() -> {
                if (!isAlive()) return;
                applyReportToUi(finalReport);
            });
        });
    }

    private void applyReportToUi(InterferenceAuditor.AuditReport r) {
        lastReport = r;
        backendReady = r.backendReady;
        selinuxBlocked = r.selinuxBlocked;
        calibProbed = true;
        calibActive = r.calibActive;
        SurfaceFlingerEngine.setCalibratedProfileHint(r.calibActive);
        extendedModesActive = r.extendedModesActive;
        hdrBrightModesActive = r.hdrBrightModesActive;
        calibFilePresent = r.calibFilePresent;
        if (SurfaceFlingerEngine.isSupportedHwMode(r.displayColorMode)) {
            activeHwMode = r.displayColorMode;
            SurfaceFlingerEngine.setCurrentHwModeHint(r.displayColorMode);
        }
        syncGammaSliderForMode();
        updateComputedReadouts();
        updatePreviewSummary();

        // Header Pill 1: PServer / su / Enforcing status
        if (r.backendReady) {
            statusPill.setText(getString(R.string.status_ready_fmt, r.backendLabel));
            statusPill.setTextColor(c(R.color.ok_text));
            statusPill.setBackground(roundRect(c(R.color.ok_bg), 0, 0, 100));
        } else if (r.selinuxBlocked) {
            statusPill.setText(R.string.status_enforcing);
            statusPill.setTextColor(c(R.color.warn_text));
            statusPill.setBackground(roundRect(c(R.color.warn_bg), 0, 0, 100));
        } else {
            statusPill.setText(R.string.status_unavailable);
            statusPill.setTextColor(c(R.color.err_text));
            statusPill.setBackground(roundRect(c(R.color.err_bg), 0, 0, 100));
        }

        // Header Pill 3 & Tab 3 Audit Card
        int issueCount = r.issues.size();
        if (!r.backendReady) {
            if (headerAuditPill != null) headerAuditPill.setVisibility(View.GONE);
            if (auditBadge != null) {
                auditBadge.setText(r.selinuxBlocked ? "SELinux" : "-");
                auditBadge.setTextColor(c(R.color.warn_text));
                auditBadge.setBackground(roundRect(c(R.color.warn_bg), 0, 0, 100));
            }
            if (auditSummaryLine != null) {
                auditSummaryLine.setText(r.selinuxBlocked ? R.string.audit_desc_enforcing : R.string.status_unavailable);
            }
            if (btnCleanInterf != null) btnCleanInterf.setAlpha(0.45f);
        } else if (issueCount == 0) {
            if (headerAuditPill != null) {
                headerAuditPill.setVisibility(View.VISIBLE);
                headerAuditPill.setText(R.string.audit_clean);
                headerAuditPill.setTextColor(c(R.color.ok_text));
                headerAuditPill.setBackground(roundRect(c(R.color.ok_bg), 0, 0, 100));
            }
            if (auditBadge != null) {
                auditBadge.setText(R.string.audit_clean);
                auditBadge.setTextColor(c(R.color.ok_text));
                auditBadge.setBackground(roundRect(c(R.color.ok_bg), 0, 0, 100));
            }
            if (auditSummaryLine != null) {
                auditSummaryLine.setText(R.string.audit_desc_clean);
            }
            if (btnCleanInterf != null) {
                btnCleanInterf.setAlpha(calibBusy ? 0.45f : 0.85f);
                btnCleanInterf.setTextColor(c(R.color.text_secondary));
                btnCleanInterf.setBackground(roundRect(c(R.color.bg_card), c(R.color.border_card), 1f, 8f));
            }
        } else {
            String issueText = getString(R.string.audit_issues_fmt, issueCount);
            if (headerAuditPill != null) {
                headerAuditPill.setVisibility(View.VISIBLE);
                headerAuditPill.setText(issueText);
                headerAuditPill.setTextColor(c(R.color.warn_text));
                headerAuditPill.setBackground(roundRect(c(R.color.warn_bg), 0, 0, 100));
            }
            if (auditBadge != null) {
                auditBadge.setText(issueText);
                auditBadge.setTextColor(c(R.color.warn_text));
                auditBadge.setBackground(roundRect(c(R.color.warn_bg), 0, 0, 100));
            }
            if (auditSummaryLine != null) {
                InterferenceAuditor.Issue first = r.issues.get(0);
                auditSummaryLine.setText(isChineseLocale() ? first.titleZh : first.titleEn);
            }
            if (btnCleanInterf != null) {
                btnCleanInterf.setAlpha(calibBusy ? 0.45f : 1.0f);
                if (r.cleanableCount > 0) {
                    btnCleanInterf.setTextColor(c(R.color.warn_text));
                    btnCleanInterf.setBackground(roundRect(c(R.color.warn_bg),
                            (c(R.color.warn_text) & 0x00FFFFFF) | 0x55000000, 1f, 8f));
                } else {
                    btnCleanInterf.setTextColor(c(R.color.text_secondary));
                    btnCleanInterf.setBackground(roundRect(c(R.color.bg_card), c(R.color.border_card), 1f, 8f));
                }
            }
        }

        if (sysMetaText != null) {
            sysMetaText.setText(getString(R.string.sys_meta_fmt,
                    r.backendLabel, r.selinuxMode, formatShortPanel(r.panel), r.matrixDiagSummary));
        }

        updateModeChipStyles();
        bindCalibTab();
        updateCompareButtonUi();
    }

    // =========================================================================
    // Calibration, Cleanup & Dialogs
    // =========================================================================
    private interface CalibTask {
        CalibrationManager.OpResult run();
    }

    private void confirmAndRunCalib(String title, String message, String workingText, CalibTask task) {
        if (!isAlive()) return;
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton(R.string.dlg_btn_continue, (d, which) -> runCalibTask(workingText, task))
                .setNegativeButton(R.string.dlg_btn_cancel, null)
                .show();
    }

    private void runCalibTask(String workingText, CalibTask task) {
        if (calibBusy) return;
        calibBusy = true;
        if (calibMsgBanner != null) {
            calibMsgBanner.setVisibility(View.VISIBLE);
            calibMsgBanner.setText(workingText);
            calibMsgBanner.setTextColor(c(R.color.accent));
            calibMsgBanner.setBackground(roundRect(c(R.color.accent_soft), 0, 0, 10f));
        }
        bindCalibTab();

        runBg(calibExecutor, () -> {
            CalibrationManager.OpResult res = task.run();
            runOnUiThread(() -> {
                if (!isAlive()) return;
                calibBusy = false;
                if (res.ok && !res.unchanged) {
                    sessionPendingReboot = true;
                }
                if (calibMsgBanner != null) {
                    calibMsgBanner.setVisibility(View.VISIBLE);
                    String bannerText = res.ok
                            ? (res.unchanged ? res.output : getString(R.string.dlg_ok_need_reboot))
                            : res.output;
                    calibMsgBanner.setText(bannerText);
                    calibMsgBanner.setTextColor(res.ok ? c(R.color.ok_text) : c(R.color.err_text));
                    calibMsgBanner.setBackground(roundRect(res.ok ? c(R.color.ok_bg) : c(R.color.err_bg), 0, 0, 10f));
                }
                bindCalibTab();
                refreshProbeAsync(false);
                if (res.ok && !res.unchanged) {
                    new AlertDialog.Builder(this)
                            .setTitle(R.string.dlg_calib_title)
                            .setMessage(R.string.dlg_ok_need_reboot)
                            .setPositiveButton(R.string.dlg_btn_reboot, (d, w) -> confirmReboot())
                            .setNegativeButton(R.string.dlg_btn_reboot_later, null)
                            .show();
                } else if (!res.ok) {
                    Toast.makeText(this, res.output, Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    private void onCleanInterferenceClicked() {
        if (calibBusy) return;
        if (selinuxBlocked) {
            showEnforcingDialog();
            return;
        }
        if (!backendReady) {
            Toast.makeText(this, R.string.status_unavailable, Toast.LENGTH_SHORT).show();
            return;
        }
        calibBusy = true;
        if (btnCleanInterf != null) btnCleanInterf.setEnabled(false);
        runBg(calibExecutor, () -> {
            CalibrationManager.OpResult res = CalibrationManager.cleanSystemInterference(getApplicationContext());
            if (res.ok && config.enabled && !config.isNeutral()) {
                SurfaceFlingerEngine.applySync(config);
            }
            if (res.ok) {
                try {
                    Thread.sleep(500);
                } catch (InterruptedException ignored) {}
            }
            InterferenceAuditor.AuditReport report = CalibrationManager.probe(getApplicationContext(), config);
            runOnUiThread(() -> {
                if (!isAlive()) return;
                calibBusy = false;
                if (btnCleanInterf != null) btnCleanInterf.setEnabled(true);
                applyReportToUi(report);
                if (res.ok) {
                    Toast.makeText(this, R.string.toast_cleaned, Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(this, getString(R.string.toast_failed, res.output), Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    private void confirmReboot() {
        if (!isAlive()) return;
        new AlertDialog.Builder(this)
                .setTitle(R.string.dlg_confirm_reboot_title)
                .setMessage(R.string.dlg_confirm_reboot_msg)
                .setPositiveButton(R.string.dlg_btn_reboot, (d, w) ->
                        runBg(calibExecutor, () -> {
                            CalibrationManager.OpResult r = CalibrationManager.rebootDevice();
                            if (!r.ok) {
                                runOnUiThread(() -> {
                                    if (!isAlive()) return;
                                    Toast.makeText(this,
                                            getString(R.string.toast_failed, r.output), Toast.LENGTH_LONG).show();
                                });
                            }
                        }))
                .setNegativeButton(R.string.dlg_btn_cancel, null)
                .show();
    }

    private void showEnforcingDialog() {
        if (!isAlive()) return;
        new AlertDialog.Builder(this)
                .setTitle(R.string.dlg_enforcing_title)
                .setMessage(R.string.dlg_enforcing_msg)
                .setNegativeButton(R.string.dlg_btn_close, null)
                .setPositiveButton(R.string.btn_open_odin_settings, (d, w) -> openOdinSettings())
                .show();
    }

    private void showAuditDetailDialog() {
        if (!isAlive()) return;
        boolean zh = isChineseLocale();
        StringBuilder sb = new StringBuilder();
        InterferenceAuditor.AuditReport r = lastReport;

        if (r == null || !r.backendReady) {
            sb.append(zh
                    ? "当前尚未连接到 PServer 硬件通道。\n\n如开启了「Odin 设置 → 强制 SELinux」，请点击下方按钮前往关闭后返回本应用。"
                    : "PServer hardware channel is not ready yet.\n\nIf Force SeLinux is ON in Odin Settings, turn it OFF and return.");
        } else {
            sb.append(zh ? "设备：" : "Device: ")
                    .append(r.model).append(" (").append(r.soc).append(")\n");
            sb.append(zh ? "面板：" : "Panel: ")
                    .append(r.panel.isEmpty() ? "unknown" : r.panel)
                    .append(" [").append(r.panelState).append("]\n");
            sb.append("QDCM: ")
                    .append(r.calibActive ? (zh ? "已生效" : "Active")
                            : (r.calibFilePresent ? (zh ? "已写入，待重启" : "Installed, reboot needed")
                            : (zh ? "原厂未校色" : "Stock (uncalibrated)")))
                    .append(" · Mode ").append(r.displayColorMode).append("\n");
            sb.append("SELinux: ").append(r.selinuxMode)
                    .append(" · ").append(zh ? "矩阵 " : "Matrix ").append(r.matrixDiagSummary).append("\n\n");

            if (r.issues.isEmpty()) {
                sb.append(zh
                        ? "✅ 未发现奥丁3内部色彩干扰项！\n\n• 隐藏自定义色温色轮：中性\n• 护眼 / 极暗 / 色彩校正 / 颜色反转：全部关闭\n• SurfaceFlinger 饱和度矩阵：与当前模式及本应用一致"
                        : "OK — No internal Odin 3 color interference detected!\n\n• Hidden AYN color temperature wheel: Neutral\n• Night Light / Extra Dim / Color Correction / Inversion: All OFF\n• SurfaceFlinger saturation matrix: Clean");
                if (r.odinToolsInstalled) {
                    sb.append(zh
                            ? "\n• 已检测到奥丁工具箱（当前饱和度未冲突，请保持其显示饱和度 = 1.0）"
                            : "\n• OdinTools detected (currently clean; keep Display Saturation at 1.0)");
                }
                if (r.odinConsoleInstalled) {
                    sb.append(zh
                            ? "\n• 已检测到奥丁控制台（当前未冲突，请勿使用其「色彩调节 / 校准」模块）"
                            : "\n• Odin Console detected (currently clean; avoid using its Color / Calibration module)");
                }
            } else {
                sb.append(zh ? "⚠️ 检测到以下色彩干扰项：\n\n" : "Detected color interference item(s):\n\n");
                for (int i = 0; i < r.issues.size(); i++) {
                    InterferenceAuditor.Issue it = r.issues.get(i);
                    sb.append(i + 1).append(". ")
                            .append(zh ? it.titleZh : it.titleEn).append("\n   ")
                            .append(zh ? it.detailZh : it.detailEn).append("\n\n");
                }
            }
        }

        boolean hasOdinToolsIssue = false;
        boolean hasOdinConsoleIssue = false;
        boolean hasSelinuxIssue = false;
        if (r != null) {
            for (InterferenceAuditor.Issue it : r.issues) {
                if (it.action == InterferenceAuditor.ActionType.ODINTOOLS) hasOdinToolsIssue = true;
                if (it.action == InterferenceAuditor.ActionType.ODINCONSOLE) hasOdinConsoleIssue = true;
                if (it.action == InterferenceAuditor.ActionType.SELINUX) hasSelinuxIssue = true;
            }
        }

        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(R.string.dlg_audit_title)
                .setMessage(sb.toString().trim());

        if (r != null && (r.selinuxBlocked || (!r.backendReady && hasSelinuxIssue))) {
            b.setPositiveButton(R.string.btn_open_odin_settings, (d, w) -> openOdinSettings());
            b.setNegativeButton(R.string.dlg_btn_close, null);
        } else if (r != null && r.backendReady && r.cleanableCount > 0) {
            b.setPositiveButton(R.string.btn_clean_interf, (d, w) -> onCleanInterferenceClicked());
            b.setNegativeButton(R.string.dlg_btn_close, null);
            if (hasOdinConsoleIssue && r.odinConsoleInstalled) {
                b.setNeutralButton(R.string.btn_open_odinconsole, (d, w) -> openOdinConsole());
            } else if (hasOdinToolsIssue && r.odinToolsInstalled) {
                b.setNeutralButton(R.string.btn_open_odintools, (d, w) -> openOdinTools());
            } else {
                b.setNeutralButton(R.string.btn_open_display_settings, (d, w) -> openDisplaySettings());
            }
        } else if (r != null && hasOdinConsoleIssue && r.odinConsoleInstalled) {
            b.setPositiveButton(R.string.btn_open_odinconsole, (d, w) -> openOdinConsole());
            b.setNeutralButton(R.string.btn_open_display_settings, (d, w) -> openDisplaySettings());
            b.setNegativeButton(R.string.dlg_btn_close, null);
        } else if (r != null && hasOdinToolsIssue && r.odinToolsInstalled) {
            b.setPositiveButton(R.string.btn_open_odintools, (d, w) -> openOdinTools());
            if (r.odinConsoleInstalled) {
                b.setNeutralButton(R.string.btn_open_odinconsole, (d, w) -> openOdinConsole());
            } else {
                b.setNeutralButton(R.string.btn_open_display_settings, (d, w) -> openDisplaySettings());
            }
            b.setNegativeButton(R.string.dlg_btn_close, null);
        } else if (r != null && hasSelinuxIssue) {
            b.setPositiveButton(R.string.btn_open_odin_settings, (d, w) -> openOdinSettings());
            b.setNegativeButton(R.string.dlg_btn_close, null);
        } else {
            b.setPositiveButton(R.string.dlg_btn_close, null);
            if (r != null && r.odinConsoleInstalled) {
                b.setNeutralButton(R.string.btn_open_odinconsole, (d, w) -> openOdinConsole());
                b.setNegativeButton(R.string.btn_open_display_settings, (d, w) -> openDisplaySettings());
            } else if (r != null && r.odinToolsInstalled) {
                b.setNeutralButton(R.string.btn_open_odintools, (d, w) -> openOdinTools());
                b.setNegativeButton(R.string.btn_open_display_settings, (d, w) -> openDisplaySettings());
            } else {
                b.setNeutralButton(R.string.btn_open_display_settings, (d, w) -> openDisplaySettings());
            }
        }
        b.show();
    }

    private void openOdinSettings() {
        try {
            Intent intent = new Intent();
            intent.setComponent(new ComponentName(
                    "com.odin.settings", "com.ro.settings.activity.MainSettingsActivity"));
            startActivity(intent);
        } catch (Throwable t) {
            try {
                Intent launch = getPackageManager().getLaunchIntentForPackage("com.odin.settings");
                if (launch != null) {
                    startActivity(launch);
                    return;
                }
            } catch (Throwable ignored) {}
            openDisplaySettings();
        }
    }

    private void openOdinTools() {
        try {
            Intent launch = getPackageManager().getLaunchIntentForPackage("de.langerhans.odintools");
            if (launch != null) {
                startActivity(launch);
                return;
            }
        } catch (Throwable ignored) {}
        Toast.makeText(this, "OdinTools not found", Toast.LENGTH_SHORT).show();
    }

    private void openOdinConsole() {
        try {
            Intent launch = getPackageManager().getLaunchIntentForPackage("com.panghu.Odinthor");
            if (launch != null) {
                startActivity(launch);
                return;
            }
        } catch (Throwable ignored) {}
        Toast.makeText(this, "Odin Console not found", Toast.LENGTH_SHORT).show();
    }

    private void openDisplaySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_DISPLAY_SETTINGS));
        } catch (Throwable ignored) {}
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        final Uri uri = data.getData();
        if (requestCode == REQ_PICK_PREVIEW) {
            importCustomPreviewImage(uri);
            return;
        }
        if (requestCode == REQ_PICK_JSON) {
            final String displayName = queryDisplayName(uri);
            new AlertDialog.Builder(this)
                    .setTitle(R.string.dlg_confirm_custom_title)
                    .setMessage(getString(R.string.dlg_confirm_custom_msg, displayName))
                    .setPositiveButton(R.string.dlg_btn_continue, (d, which) ->
                            runCalibTask(getString(R.string.dlg_working_install),
                                    () -> CalibrationManager.installCustomUri(
                                            getApplicationContext(), uri, pendingForcePanel)))
                    .setNegativeButton(R.string.dlg_btn_cancel, null)
                    .show();
        }
    }

    private String queryDisplayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[] { OpenableColumns.DISPLAY_NAME },
                null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null && !n.isEmpty()) return n;
            }
        } catch (Throwable ignored) {}
        String seg = uri.getLastPathSegment();
        return seg != null ? seg : "profile.json";
    }
}
