package io.github.yixing233.hyperduo;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * AOSP / LineageOS SystemUI hooks powered by HyperDuo's Miuix config & renderer:
 *
 * <ul>
 *   <li>{@code BatteryMeterView}: replaces {@code mBatteryIconView} drawable with our live glyph
 *       drawn via {@link TrioRenderer#drawInto} and driven by {@link TrioConfig}.</li>
 *   <li>{@code StatusIconContainer}: adds/removes "wifi" and "mobile" ignored slots in sync with
 *       {@link TrioAppearance}, restoring native icons immediately when disabled.</li>
 * </ul>
 */
final class TrioHooks {

    private static final String TAG = "TrioAosp";
    private static final String PKG = "com.android.systemui.";
    private static final float SIZE_DP = 22f;

    static final int LOG_INFO = 4;
    static final int LOG_WARN = 5;
    static final int LOG_ERROR = 6;
    static final boolean DEBUG_DUMP = false;

    private static final Map<View, Glyph> GLYPHS = new WeakHashMap<View, Glyph>();
    private static final Map<View, Integer> TINTS = new WeakHashMap<View, Integer>();
    private static final Map<View, boolean[]> CONTAINERS = new WeakHashMap<View, boolean[]>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static volatile XposedModule sModule;
    private static Field sIconField;
    private static Field sPercentField;
    private static Field sLevelField;
    private static Field sChargingField;
    private static Method sUpdateDrawable;
    private static Method sScaleLegacy;
    private static Method sScaleViews;
    private static Method sUpdateShowPercentLegacy;
    private static Method sUpdateShowPercent;
    private static Method sAddSlot;
    private static Method sRemoveSlot;
    private static boolean sBusy;
    private static boolean sStarted;

    private TrioHooks() {
    }

    static boolean debugLog() {
        return DEBUG_DUMP || TrioConfig.debugLog();
    }

    static void log(int priority, String msg) {
        final XposedModule module = sModule;
        if (module == null) {
            return;
        }
        try {
            module.log(priority, TAG, msg);
        } catch (Throwable ignored) {
            // logging must never break SystemUI
        }
    }

    static View rowOf(View host) {
        return null;
    }

    static int rowInk(View row) {
        return 0;
    }

    static void invalidateHosts() {
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                invalidateAll();
            }
        });
    }

    // ---- install --------------------------------------------------------

    static int install(XposedModule module, ClassLoader cl) {
        sModule = module;
        TrioConfig.install(module);
        TrioConfig.addListener(new TrioConfig.Listener() {
            @Override
            public void onConfigChanged() {
                MAIN.post(new Runnable() {
                    @Override
                    public void run() {
                        ClockTicker.refreshNow();
                        refreshAll();
                    }
                });
            }
        });

        int n = 0;
        final Class<?> meter = Refl.cls(PKG + "battery.BatteryMeterView", cl);
        if (meter == null) {
            log(LOG_WARN, "BatteryMeterView not found");
        } else {
            sIconField = Refl.field(meter, "mBatteryIconView");
            sPercentField = Refl.field(meter, "mBatteryPercentView");
            sLevelField = Refl.field(meter, "mLevel");
            sChargingField = Refl.field(meter, "mCharging");
            sUpdateDrawable = Refl.methodDeep(meter, "updateDrawable");
            sScaleLegacy = Refl.methodDeep(meter, "scaleBatteryMeterViewsLegacy");
            sScaleViews = Refl.methodDeep(meter, "scaleBatteryMeterViews");
            sUpdateShowPercentLegacy = Refl.methodDeep(meter, "updateShowPercentLegacy");
            sUpdateShowPercent = Refl.methodDeep(meter, "updateShowPercent");

            Method levelMethod = Refl.methodDeep(meter, "onBatteryLevelChanged", int.class, boolean.class);
            if (levelMethod == null) {
                levelMethod = Refl.methodDeep(meter, "onBatteryLevelChanged",
                        int.class, boolean.class, boolean.class);
            }
            n += hook(module, levelMethod, "level", new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    final Object r = chain.proceed();
                    final View v = (View) chain.getThisObject();
                    start(v.getContext());
                    final Glyph g = glyph(v);
                    g.level = (Integer) chain.getArg(0);
                    final Object arg1 = chain.getArg(1);
                    boolean charging = arg1 instanceof Boolean && (Boolean) arg1;
                    if (!charging) {
                        try {
                            final Object arg2 = chain.getArg(2);
                            if (arg2 instanceof Boolean) {
                                charging = (Boolean) arg2;
                            }
                        } catch (Throwable ignored) {
                            // 2-arg overload
                        }
                    }
                    g.charging = charging;
                    apply(v);
                    return r;
                }
            });

            n += hook(module, Refl.methodDeep(meter, "onPowerSaveChanged", boolean.class),
                    "powersave", new XposedInterface.Hooker() {
                        @Override
                        public Object intercept(XposedInterface.Chain chain) throws Throwable {
                            final Object r = chain.proceed();
                            final View v = (View) chain.getThisObject();
                            start(v.getContext());
                            glyph(v).powerSave = (Boolean) chain.getArg(0);
                            apply(v);
                            return r;
                        }
                    });

            n += hook(module, Refl.methodDeep(meter, "updateColors", int.class, int.class, int.class),
                    "colors", new XposedInterface.Hooker() {
                        @Override
                        public Object intercept(XposedInterface.Chain chain) throws Throwable {
                            final Object r = chain.proceed();
                            final View v = (View) chain.getThisObject();
                            int tint = (Integer) chain.getArg(2);
                            if (tint == 0) {
                                tint = (Integer) chain.getArg(0);
                            }
                            TINTS.put(v, tint);
                            glyph(v).tint = tint;
                            invalidate(v);
                            return r;
                        }
                    });

            n += hookReapply(module, meter, "updateDrawable");
            n += hookReapply(module, meter, "scaleBatteryMeterViewsLegacy");
            n += hookReapply(module, meter, "scaleBatteryMeterViews");
            n += hookReapply(module, meter, "updateShowPercentLegacy");
            n += hookReapply(module, meter, "updateShowPercent");
            n += hookReapply(module, meter, "onBatteryUnknownStateChanged", boolean.class);
            n += hookReapply(module, meter, "onAttachedToWindow");
        }

        Class<?> container = Refl.cls(PKG + "statusbar.phone.StatusIconContainer", cl);
        if (container == null) {
            container = Refl.cls(PKG + "statusbar.phone.ui.StatusIconContainer", cl);
        }
        if (container == null) {
            log(LOG_WARN, "StatusIconContainer not found");
        } else {
            sAddSlot = Refl.methodDeep(container, "addIgnoredSlot", String.class);
            sRemoveSlot = Refl.methodDeep(container, "removeIgnoredSlot", String.class);
            n += hook(module, Refl.methodDeep(container, "onFinishInflate"),
                    "container", new XposedInterface.Hooker() {
                        @Override
                        public Object intercept(XposedInterface.Chain chain) throws Throwable {
                            final Object r = chain.proceed();
                            final View v = (View) chain.getThisObject();
                            start(v.getContext());
                            if (!CONTAINERS.containsKey(v)) {
                                CONTAINERS.put(v, new boolean[2]);
                            }
                            syncSlots(v);
                            return r;
                        }
                    });
            n += hook(module, Refl.methodDeep(container, "onAttachedToWindow"),
                    "container-attach", new XposedInterface.Hooker() {
                        @Override
                        public Object intercept(XposedInterface.Chain chain) throws Throwable {
                            final Object r = chain.proceed();
                            final View v = (View) chain.getThisObject();
                            start(v.getContext());
                            if (!CONTAINERS.containsKey(v)) {
                                CONTAINERS.put(v, new boolean[2]);
                            }
                            syncSlots(v);
                            return r;
                        }
                    });
        }

        log(LOG_INFO, "AOSP TrioHooks installed, count=" + n);
        return n;
    }

    private static int hookReapply(XposedModule module, Class<?> meter, String name,
                                   Class<?>... sig) {
        return hook(module, Refl.methodDeep(meter, name, sig), name,
                new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        final Object r = chain.proceed();
                        if (!sBusy) {
                            final View v = (View) chain.getThisObject();
                            start(v.getContext());
                            apply(v);
                        }
                        return r;
                    }
                });
    }

    private static int hook(XposedModule module, Method m, String id,
                            XposedInterface.Hooker hooker) {
        if (m == null) {
            log(LOG_INFO, "skip " + id + ": method not found");
            return 0;
        }
        try {
            module.hook(m).setId("trio-" + id).intercept(hooker);
            return 1;
        } catch (Throwable t) {
            log(LOG_WARN, "skip " + id + ": " + t);
            return 0;
        }
    }

    /** Starts broadcast receiver & AOSP signal tracking once from the first hooked SystemUI view. */
    private static void start(Context ctx) {
        if (ctx == null) {
            return;
        }
        TrioConfig.installReceiver(ctx);
        if (sStarted) {
            return;
        }
        sStarted = true;
        try {
            // The capsule's clock has no event behind it; AOSP never calls TrioState.attachContext,
            // so nothing else would ever start the ticker and sClockText would stay empty.
            ClockTicker.start(ctx);
        } catch (Throwable t) {
            log(LOG_WARN, "clock ticker start failed: " + t);
        }
        try {
            AospSignalTracker.start(ctx);
        } catch (Throwable t) {
            log(LOG_WARN, "signal tracker start failed: " + t);
        }
    }

    // ---- battery view ---------------------------------------------------

    private static Glyph glyph(View meter) {
        Glyph g = GLYPHS.get(meter);
        if (g == null) {
            g = new Glyph();
            final Integer tint = TINTS.get(meter);
            if (tint != null) {
                g.tint = tint;
            }
            if (sLevelField != null) {
                final int initialLevel = Refl.getInt(sLevelField, meter, -1);
                if (initialLevel >= 0) {
                    g.level = initialLevel;
                }
            }
            if (sChargingField != null) {
                g.charging = Refl.getBool(sChargingField, meter, false);
            }
            GLYPHS.put(meter, g);
        }
        return g;
    }

    private static void apply(final View meter) {
        if (meter == null) {
            return;
        }
        // Battery callbacks can arrive on a worker thread; touching views there throws
        // CalledFromWrongThreadException and the icon's size is never set. Hop to main.
        if (Looper.myLooper() != Looper.getMainLooper()) {
            MAIN.post(new Runnable() {
                @Override
                public void run() {
                    apply(meter);
                }
            });
            return;
        }
        if (sBusy) {
            return;
        }
        sBusy = true;
        try {
            final Object o = Refl.get(sIconField, meter);
            if (!(o instanceof ImageView)) {
                return;
            }
            final ImageView icon = (ImageView) o;
            final Glyph g = glyph(meter);
            final TrioSettings cfg = TrioConfig.get();
            final TrioAppearance app = TrioAppearance.of(cfg);

            if (app.glyph) {
                if (g.level < 0 && sLevelField != null) {
                    final int curLevel = Refl.getInt(sLevelField, meter, 100);
                    g.level = Math.max(0, curLevel);
                }
                if (icon.getDrawable() != g) {
                    icon.setImageDrawable(g);
                }
                icon.setVisibility(View.VISIBLE);
                final int[] size = desiredSize(meter, app);
                final int wPx = size[0];
                final int hPx = size[1];
                final ViewGroup.LayoutParams lp = icon.getLayoutParams();
                if (lp == null || lp.width != wPx || lp.height != hPx) {
                    icon.setLayoutParams(new LinearLayout.LayoutParams(wPx, hPx));
                }
                final Object pct = Refl.get(sPercentField, meter);
                if (pct instanceof View) {
                    ((View) pct).setVisibility(View.GONE);
                }
                watchIcon(meter, icon);
                g.invalidateSelf();
                icon.invalidate();
            } else if (icon.getDrawable() == g) {
                // Hand the icon back cleanly: clear our glyph first, then let BatteryMeterView rebuild.
                icon.setImageDrawable(null);
                Refl.invoke(sUpdateDrawable, meter);
                Refl.invoke(sScaleLegacy, meter);
                Refl.invoke(sScaleViews, meter);
                final Object pct = Refl.get(sPercentField, meter);
                if (pct instanceof View) {
                    ((View) pct).setVisibility(View.VISIBLE);
                }
                Refl.invoke(sUpdateShowPercentLegacy, meter);
                Refl.invoke(sUpdateShowPercent, meter);
                meter.requestLayout();
                icon.invalidate();
                meter.invalidate();
            }
        } catch (Throwable t) {
            log(LOG_WARN, "apply failed: " + t);
        } finally {
            sBusy = false;
        }
    }

    private static final Map<View, Boolean> WATCHED = new WeakHashMap<View, Boolean>();

    /** The width and height (px) the glyph wants; the system may reset them at any time. */
    private static int[] desiredSize(View meter, TrioAppearance app) {
        final float d = meter.getResources().getDisplayMetrics().density;
        final int hPx = Math.max(1, Math.round(SIZE_DP * d));
        final int wPx;
        if (app.capsule) {
            TrioGeometry.setCapsuleLength(app.capsuleLength);
            final float capH = TrioGeometry.CAP_INK_BOTTOM - TrioGeometry.CAP_INK_TOP;
            wPx = Math.max(hPx, Math.round(hPx * (TrioGeometry.capInkW() / capH)));
        } else if (app.rect) {
            wPx = Math.max(hPx, Math.round(hPx * (TrioGeometry.RECT_INK_W / TrioGeometry.RECT_INK_H)));
        } else {
            wPx = hPx;
        }
        return new int[]{wPx, hPx};
    }

    /**
     * SystemUI resets the icon's size from code paths we do not hook (the charge/unplug
     * animation, for one). After any layout, if the size is no longer ours, put it back.
     */
    private static void watchIcon(final View meter, final ImageView icon) {
        if (WATCHED.containsKey(icon)) {
            return;
        }
        WATCHED.put(icon, Boolean.TRUE);
        icon.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b,
                                       int ol, int ot, int or, int ob) {
                if (sBusy) {
                    return;
                }
                try {
                    final TrioAppearance app = TrioAppearance.of(TrioConfig.get());
                    if (!app.glyph || icon.getDrawable() == null) {
                        return;
                    }
                    final int[] size = desiredSize(meter, app);
                    final ViewGroup.LayoutParams lp = icon.getLayoutParams();
                    if (lp == null || lp.width != size[0] || lp.height != size[1]) {
                        MAIN.post(new Runnable() {
                            @Override
                            public void run() {
                                apply(meter);
                            }
                        });
                    }
                } catch (Throwable ignored) {
                    // never break SystemUI layout
                }
            }
        });
    }

    private static void invalidate(final View meter) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            MAIN.post(new Runnable() {
                @Override
                public void run() {
                    invalidate(meter);
                }
            });
            return;
        }
        final Glyph g = GLYPHS.get(meter);
        if (g != null) {
            g.invalidateSelf();
        }
    }

    // ---- native icons ---------------------------------------------------

    private static void syncSlots(View container) {
        final boolean[] added = CONTAINERS.get(container);
        if (added == null) {
            return;
        }
        final TrioAppearance app = TrioConfig.appearance();
        final boolean wantWifi = app.glyph && app.wifi;
        final boolean wantMobile = app.glyph && app.mobile;
        final boolean prevWifi = added[0];
        final boolean prevMobile = added[1];
        added[0] = syncOne(container, "wifi", wantWifi, added[0]);
        added[1] = syncOne(container, "mobile", wantMobile, added[1]);
        if (prevWifi != added[0] || prevMobile != added[1]) {
            container.requestLayout();
            container.invalidate();
        }
    }

    private static boolean syncOne(View container, String slot, boolean want, boolean ours) {
        if (want && !ours) {
            Refl.invokeArgs(sAddSlot, container, new Object[]{slot});
            return true;
        }
        if (!want && ours) {
            Refl.invokeArgs(sRemoveSlot, container, new Object[]{slot});
            return false;
        }
        return ours;
    }

    // ---- refresh --------------------------------------------------------

    static void refreshAll() {
        for (View v : new ArrayList<View>(GLYPHS.keySet())) {
            apply(v);
        }
        for (View c : new ArrayList<View>(CONTAINERS.keySet())) {
            syncSlots(c);
        }
    }

    static void invalidateAll() {
        final List<Glyph> all = new ArrayList<Glyph>(GLYPHS.values());
        for (Glyph g : all) {
            g.invalidateSelf();
        }
        for (View v : new ArrayList<View>(GLYPHS.keySet())) {
            final Object o = Refl.get(sIconField, v);
            if (o instanceof View) {
                ((View) o).invalidate();
            }
        }
    }

    // ---- drawable -------------------------------------------------------

    private static final class Glyph extends Drawable {
        volatile int level = -1;
        volatile boolean charging;
        volatile boolean powerSave;
        volatile int tint = 0xFFFFFFFF;

        @Override
        public void draw(Canvas canvas) {
            final int w = getBounds().width();
            final int h = getBounds().height();
            if (w <= 0 || h <= 0) {
                return;
            }
            final TrioSettings cfg = TrioConfig.get();
            final int safeLevel = level >= 0 ? level : 100;
            final int wifiLevel = AospSignalTracker.wifiLevel;
            final boolean wifiConnected = wifiLevel >= 0;
            final int saved = canvas.save();
            canvas.translate(getBounds().left, getBounds().top);
            TrioRenderer.drawInto(
                    canvas,
                    w,
                    h,
                    safeLevel,
                    charging,
                    false,
                    powerSave,
                    safeLevel <= cfg.lowThreshold,
                    wifiLevel,
                    AospSignalTracker.signalLevel,
                    null,
                    AospSignalTracker.netType,
                    tint,
                    cfg,
                    false,
                    wifiConnected
            );
            canvas.restoreToCount(saved);
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(ColorFilter filter) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
