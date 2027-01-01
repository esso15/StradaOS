/*
 * StradaOS PX5 Custom Build — TPMS Manager, Provider Architecture & 4-Wheel Mini-Widget.
 * Pure Java, zero third-party dependencies, GPL-3.0.
 *
 * NOTE: Does NOT guess USB serial chipsets or fake live readings. Both BroadcastTpmsProvider
 * and UsbTpmsProvider are clean placeholders until the actual dongle VID:PID / broadcast
 * protocol on MTCE_HA_V3.40_2 is captured on-device.
 */
package com.stradaos.launcher;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Hardware-agnostic TPMS manager with pre-seeded 4-wheel hex sensor IDs,
 * clean provider placeholders (Broadcast + USB), bound companion app quick-launch,
 * and a lightweight 1024x600 4-wheel Canvas mini-widget.
 */
final class TpmsManager {

    static final int FL = 0, FR = 1, RL = 2, RR = 3;
    static final String[] WHEEL_KEYS = {"tpms_id_fl", "tpms_id_fr", "tpms_id_rl", "tpms_id_rr"};
    static final String[] WHEEL_LABELS = {"FL", "FR", "RL", "RR"};
    /** Confirmed hex sensor IDs (car facing UP). */
    static final String[] DEFAULT_IDS = {"C3804B02", "C3503698", "C350B268", "C3830A70"};

    static final String PREF_UNIT = "tpms_unit";            // "bar" or "psi"
    static final String PREF_LOW_BAR = "tpms_low_bar";      // default 2.0 bar (~29 PSI)
    static final String PREF_HIGH_C = "tpms_high_c";        // default 65 °C
    static final String PREF_APP_PKG = "tpms_app_pkg";      // bound companion TPMS app package
    static final String PREF_KEEPALIVE = "tpms_keepalive";  // warn when bound app is closed

    static final float BAR_TO_PSI = 14.50377f;
    static final long STALE_MS = 10L * 60000L;              // >10 min = stale reading

    private static final int COL_OK = 0xFF10B981;
    private static final int COL_WARN = 0xFFFFB74D;
    private static final int COL_CRIT = 0xFFFF5252;

    /** Single tire reading in SI units (Bar + Celsius). */
    static final class WheelReading {
        final float bar;
        final float tempC;
        final long updatedAtMs;
        final boolean lowBatt;
        final boolean fastLeak;

        WheelReading(float bar, float tempC, long updatedAtMs, boolean lowBatt, boolean fastLeak) {
            this.bar = bar;
            this.tempC = tempC;
            this.updatedAtMs = updatedAtMs;
            this.lowBatt = lowBatt;
            this.fastLeak = fastLeak;
        }

        boolean isStale(long nowMs) {
            return updatedAtMs <= 0L || (nowMs - updatedAtMs) > STALE_MS;
        }
    }

    /** Clean abstraction for any verified live TPMS data source. */
    interface TpmsProvider {
        WheelReading readWheel(int pos);
        String sourceName();
        boolean isLive();
        long lastUpdateMs();
    }

    /**
     * Placeholder for Android broadcast-based TPMS companion feeds.
     * Intentionally registers NO guessed broadcast actions until verified on-device.
     */
    static final class BroadcastTpmsProvider implements TpmsProvider {
        public WheelReading readWheel(int pos) { return null; }
        public String sourceName() { return "Broadcast (unconfigured)"; }
        public boolean isLive() { return false; }
        public long lastUpdateMs() { return 0L; }
    }

    /**
     * Placeholder for direct USB serial TPMS receivers.
     * Intentionally opens NO guessed USB VID:PID or baud rate until verified on-device.
     */
    static final class UsbTpmsProvider implements TpmsProvider {
        public WheelReading readWheel(int pos) { return null; }
        public String sourceName() { return "USB (unconfigured)"; }
        public boolean isLive() { return false; }
        public long lastUpdateMs() { return 0L; }
    }

    private final SharedPreferences prefs;
    private final TpmsProvider[] providers;

    TpmsManager(SharedPreferences prefs) {
        this.prefs = prefs;
        ensurePreseeded(prefs);
        this.providers = new TpmsProvider[]{
            new UsbTpmsProvider(),
            new BroadcastTpmsProvider()
        };
    }

    /** Pre-seeds the 4 confirmed sensor IDs once without overwriting user edits. */
    static void ensurePreseeded(SharedPreferences sp) {
        if (sp == null) return;
        SharedPreferences.Editor ed = null;
        for (int i = 0; i < 4; i++) {
            if (!sp.contains(WHEEL_KEYS[i])) {
                if (ed == null) ed = sp.edit();
                ed.putString(WHEEL_KEYS[i], DEFAULT_IDS[i]);
            }
        }
        if (ed != null) ed.apply();
    }

    static String sensorId(SharedPreferences sp, int pos) {
        if (pos < 0 || pos >= 4) return "";
        if (sp == null) return DEFAULT_IDS[pos];
        String v = sp.getString(WHEEL_KEYS[pos], DEFAULT_IDS[pos]);
        return v != null ? v.trim().toUpperCase(Locale.US) : DEFAULT_IDS[pos];
    }

    static boolean usePsi(SharedPreferences sp) {
        return sp != null && "psi".equals(sp.getString(PREF_UNIT, "bar"));
    }

    static float lowBar(SharedPreferences sp) {
        return sp != null ? sp.getFloat(PREF_LOW_BAR, 2.0f) : 2.0f;
    }

    static float highTempC(SharedPreferences sp) {
        return sp != null ? sp.getFloat(PREF_HIGH_C, 65.0f) : 65.0f;
    }

    static String boundPkg(SharedPreferences sp) {
        if (sp == null) return "";
        String p = sp.getString(PREF_APP_PKG, "");
        return p != null ? p.trim() : "";
    }

    static String formatPressure(SharedPreferences sp, float bar) {
        if (Float.isNaN(bar) || bar < 0f) return "--";
        if (usePsi(sp)) return String.format(Locale.US, "%.0f", bar * BAR_TO_PSI);
        return String.format(Locale.US, "%.1f", bar);
    }

    static String unitLabel(SharedPreferences sp) {
        return usePsi(sp) ? "PSI" : "bar";
    }

    WheelReading reading(int pos) {
        for (int i = 0; i < providers.length; i++) {
            TpmsProvider p = providers[i];
            if (!p.isLive()) continue;
            WheelReading r = p.readWheel(pos);
            if (r != null) return r;
        }
        return null;
    }

    boolean hasLiveFeed() {
        for (int i = 0; i < providers.length; i++) {
            if (providers[i].isLive()) return true;
        }
        return false;
    }

    /** Checks whether the bound TPMS companion app currently has an active process (best-effort on API 28). */
    static boolean isBoundAppRunning(Context c, String pkg) {
        if (c == null || pkg == null || pkg.length() == 0) return false;
        try {
            ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return false;
            List<ActivityManager.RunningAppProcessInfo> procs = am.getRunningAppProcesses();
            if (procs != null) {
                for (int i = 0; i < procs.size(); i++) {
                    ActivityManager.RunningAppProcessInfo p = procs.get(i);
                    if (pkg.equals(p.processName)) return true;
                    if (p.pkgList != null) {
                        for (int j = 0; j < p.pkgList.length; j++) {
                            if (pkg.equals(p.pkgList[j])) return true;
                        }
                    }
                }
            }
        } catch (Throwable ignored) { }
        return false;
    }

    /** Launches the bound TPMS companion app if configured. Returns true if launched. */
    static boolean launchBoundApp(Context c, SharedPreferences sp) {
        String pkg = boundPkg(sp);
        if (c == null || pkg.length() == 0) return false;
        try {
            Intent it = c.getPackageManager().getLaunchIntentForPackage(pkg);
            if (it == null) return false;
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            c.startActivity(it);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Lightweight 2D Canvas 4-wheel TPMS mini-widget (car facing UP + 4 corner pressure/temp badges).
     * Sized cleanly for the bottom-right configurable slot at 1024x600.
     */
    static final class MiniView extends View {
        private final TpmsManager mgr;
        private final SharedPreferences prefs;
        private final float s;
        private final boolean light;
        private final Paint carP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint badgeBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint badgeStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint valP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint subP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint footP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rf = new RectF();

        MiniView(Context c, TpmsManager mgr, SharedPreferences prefs, float scale, boolean light) {
            super(c);
            this.mgr = mgr;
            this.prefs = prefs;
            this.s = scale;
            this.light = light;
            carP.setStyle(Paint.Style.STROKE);
            carP.setStrokeWidth(Math.max(1.5f, 1.8f * s));
            badgeStroke.setStyle(Paint.Style.STROKE);
            badgeStroke.setStrokeWidth(Math.max(1f, 1.2f * s));
            valP.setTypeface(Typeface.DEFAULT_BOLD);
            valP.setTextAlign(Paint.Align.CENTER);
            subP.setTextAlign(Paint.Align.CENTER);
            footP.setTextAlign(Paint.Align.CENTER);
        }

        @Override
        protected void onDraw(Canvas c) {
            super.onDraw(c);
            float w = getWidth(), h = getHeight();
            if (w <= 4 || h <= 4) return;
            long now = System.currentTimeMillis();
            boolean live = mgr != null && mgr.hasLiveFeed();
            float footH = Math.max(13 * s, h * 0.17f);
            float bodyH = h - footH;

            // Minimalist top-down car silhouette facing UP in center
            float carW = Math.min(w * 0.22f, bodyH * 0.44f);
            float carH = Math.min(bodyH * 0.78f, carW * 2.05f);
            float cx = w / 2f, cy = bodyH / 2f;
            carP.setColor(light ? 0x55000000 : 0x66FFFFFF);
            rf.set(cx - carW / 2f, cy - carH / 2f, cx + carW / 2f, cy + carH / 2f);
            c.drawRoundRect(rf, carW * 0.36f, carW * 0.36f, carP);
            // Windshield arc indicator near top (car facing UP)
            float wsY = cy - carH * 0.24f;
            c.drawLine(cx - carW * 0.28f, wsY, cx + carW * 0.28f, wsY, carP);

            // 4 tire badges: FL (top-left), FR (top-right), RL (bottom-left), RR (bottom-right)
            float gapX = Math.max(4 * s, carW * 0.22f);
            float bw = Math.max(36 * s, (w - carW - 2f * gapX - 6 * s) / 2f);
            float bh = Math.max(24 * s, (bodyH - 8 * s) / 2f);
            float leftX = cx - carW / 2f - gapX - bw;
            float rightX = cx + carW / 2f + gapX;
            float topY = Math.max(2 * s, cy - bh - 3 * s);
            float botY = cy + 3 * s;

            float[] xs = {leftX, rightX, leftX, rightX};
            float[] ys = {topY, topY, botY, botY};
            float lowB = lowBar(prefs);
            float highC = highTempC(prefs);
            String unit = unitLabel(prefs);
            int textCol = light ? 0xFF181A1E : 0xFFF2F4F8;
            int mutedCol = light ? 0x99181A1E : 0x99FFFFFF;
            int tileCol = light ? 0x10000000 : 0x16FFFFFF;

            valP.setTextSize(Math.max(10 * s, Math.min(13.5f * s, bh * 0.44f)));
            subP.setTextSize(Math.max(8 * s, Math.min(10f * s, bh * 0.30f)));

            for (int i = 0; i < 4; i++) {
                WheelReading r = mgr != null ? mgr.reading(i) : null;
                boolean valid = r != null && !r.isStale(now);
                int accent = mutedCol;
                String pTxt = "-- " + unit;
                String tTxt = WHEEL_LABELS[i] + " · --°C";
                if (valid) {
                    pTxt = formatPressure(prefs, r.bar) + " " + unit;
                    tTxt = WHEEL_LABELS[i] + " · " + Math.round(r.tempC) + "°C";
                    if (r.fastLeak || r.bar < lowB) accent = COL_CRIT;
                    else if (r.tempC >= highC || r.lowBatt) accent = COL_WARN;
                    else accent = COL_OK;
                }
                rf.set(xs[i], ys[i], xs[i] + bw, ys[i] + bh);
                badgeBg.setColor(tileCol);
                c.drawRoundRect(rf, 7 * s, 7 * s, badgeBg);
                badgeStroke.setColor(valid ? accent : (light ? 0x22000000 : 0x26FFFFFF));
                c.drawRoundRect(rf, 7 * s, 7 * s, badgeStroke);

                float midX = rf.centerX();
                c.drawText(pTxt, midX, rf.top + bh * 0.48f, valPWithColor(valid ? (accent == COL_OK ? textCol : accent) : textCol));
                c.drawText(tTxt, midX, rf.top + bh * 0.84f, subPWithColor(mutedCol));
            }

            // Bottom status line
            footP.setTextSize(Math.max(9 * s, Math.min(11f * s, footH * 0.72f)));
            String pkg = boundPkg(prefs);
            String status;
            if (live) {
                status = I18n.t("TPMS en vivo");
                footP.setColor(COL_OK);
            } else if (pkg.length() > 0) {
                boolean warnClosed = prefs != null && prefs.getBoolean(PREF_KEEPALIVE, true) && !isBoundAppRunning(getContext(), pkg);
                status = warnClosed ? I18n.t("App TPMS cerrada · Toca para abrir") : I18n.t("Toca para abrir app TPMS");
                footP.setColor(warnClosed ? COL_WARN : mutedCol);
            } else {
                status = I18n.t("Sin señal TPMS configurada");
                footP.setColor(mutedCol);
            }
            c.drawText(status, cx, h - 2 * s, footP);
        }

        private Paint valPWithColor(int c) { valP.setColor(c); return valP; }
        private Paint subPWithColor(int c) { subP.setColor(c); return subP; }
    }

    /** Compact 1024x600 TPMS Status & Settings dialog (sensor IDs, units, thresholds, bound app). */
    static void showDialog(final Activity a, final TpmsManager mgr, final SharedPreferences prefs,
                           final float s, final int dlgStyle, final Runnable onChanged) {
        if (a == null || prefs == null) return;
        ensurePreseeded(prefs);
        ScrollView sc = new ScrollView(a);
        LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * s);
        root.setPadding(pad, (int) (10 * s), pad, (int) (10 * s));
        sc.addView(root);

        int textCol = Main.TEXT, mutedCol = Main.MUTED, cardCol = Main.INNER, acc = Main.RED;
        String pkg = boundPkg(prefs);
        boolean live = mgr != null && mgr.hasLiveFeed();
        boolean running = pkg.length() > 0 && isBoundAppRunning(a, pkg);

        // Status banner
        String statusLine = live
            ? I18n.t("TPMS en vivo")
            : I18n.t("Sin señal TPMS configurada") + " (" + I18n.t("USB / Broadcast en espera de diagnóstico") + ")";
        if (pkg.length() > 0) {
            statusLine += "\n" + I18n.t("App TPMS") + ": " + pkg + " · " + I18n.t(running ? "En ejecución" : "Cerrada");
        }
        TextView stTv = makeTv(a, statusLine, 12, live ? COL_OK : mutedCol, false);
        stTv.setPadding(0, 0, 0, (int) (10 * s));
        root.addView(stTv);

        // 2x2 Sensor ID editors (FL / FR / RL / RR, car facing UP)
        TextView idHdr = makeTv(a, I18n.t("IDs de sensores (auto mirando arriba)"), 12, acc, true);
        idHdr.setPadding(0, 0, 0, (int) (6 * s));
        root.addView(idHdr);

        final EditText[] idEdits = new EditText[4];
        for (int row = 0; row < 2; row++) {
            LinearLayout r = new LinearLayout(a);
            r.setOrientation(LinearLayout.HORIZONTAL);
            for (int col = 0; col < 2; col++) {
                int idx = row * 2 + col;
                LinearLayout cell = new LinearLayout(a);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setBackground(pillBg(cardCol, 10 * s));
                cell.setPadding((int) (10 * s), (int) (6 * s), (int) (10 * s), (int) (6 * s));
                TextView lbl = makeTv(a, WHEEL_LABELS[idx] + " (" + I18n.t(wheelFullName(idx)) + ")", 11, mutedCol, true);
                cell.addView(lbl);
                EditText et = new EditText(a);
                et.setSingleLine(true);
                et.setText(sensorId(prefs, idx));
                et.setTextColor(textCol);
                et.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
                cell.addView(et);
                idEdits[idx] = et;
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
                if (col == 0) lp.rightMargin = (int) (8 * s);
                lp.bottomMargin = (int) (8 * s);
                r.addView(cell, lp);
            }
            root.addView(r);
        }

        // Unit & Thresholds row
        LinearLayout cfgRow = new LinearLayout(a);
        cfgRow.setOrientation(LinearLayout.HORIZONTAL);
        cfgRow.setGravity(Gravity.CENTER_VERTICAL);

        final boolean[] psiFlag = {usePsi(prefs)};
        final TextView unitBtn = makeTv(a, I18n.t("Unidad") + ": " + (psiFlag[0] ? "PSI" : "bar"), 12, textCol, true);
        unitBtn.setBackground(pillBg(cardCol, 10 * s));
        unitBtn.setPadding((int) (12 * s), (int) (8 * s), (int) (12 * s), (int) (8 * s));
        unitBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                psiFlag[0] = !psiFlag[0];
                unitBtn.setText(I18n.t("Unidad") + ": " + (psiFlag[0] ? "PSI" : "bar"));
            }
        });
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(-2, -2);
        ulp.rightMargin = (int) (8 * s);
        cfgRow.addView(unitBtn, ulp);

        final EditText lowEt = new EditText(a);
        lowEt.setSingleLine(true);
        lowEt.setHint("bar");
        lowEt.setText(String.format(Locale.US, "%.1f", lowBar(prefs)));
        lowEt.setTextColor(textCol);
        lowEt.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        LinearLayout lowBox = wrapField(a, I18n.t("Alerta baja (bar)"), lowEt, cardCol, mutedCol, s);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(0, -2, 1f);
        llp.rightMargin = (int) (8 * s);
        cfgRow.addView(lowBox, llp);

        final EditText hiEt = new EditText(a);
        hiEt.setSingleLine(true);
        hiEt.setHint("°C");
        hiEt.setText(String.format(Locale.US, "%.0f", highTempC(prefs)));
        hiEt.setTextColor(textCol);
        hiEt.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        LinearLayout hiBox = wrapField(a, I18n.t("Temp. máx (°C)"), hiEt, cardCol, mutedCol, s);
        cfgRow.addView(hiBox, new LinearLayout.LayoutParams(0, -2, 1f));
        root.addView(cfgRow);

        // Bound TPMS App Picker + Keep-alive warning row
        LinearLayout appRow = new LinearLayout(a);
        appRow.setOrientation(LinearLayout.HORIZONTAL);
        appRow.setPadding(0, (int) (10 * s), 0, 0);
        final TextView pickBtn = makeTv(a, pkg.length() > 0 ? (I18n.t("App TPMS") + ": " + appShortName(a, pkg)) : I18n.t("Vincular app TPMS…"), 12, textCol, true);
        pickBtn.setBackground(pillBg(cardCol, 10 * s));
        pickBtn.setPadding((int) (12 * s), (int) (8 * s), (int) (12 * s), (int) (8 * s));
        final AlertDialog[] dlgRef = new AlertDialog[1];
        pickBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                pickTpmsApp(a, prefs, dlgStyle, new Runnable() {
                    public void run() {
                        String np = boundPkg(prefs);
                        pickBtn.setText(np.length() > 0 ? (I18n.t("App TPMS") + ": " + appShortName(a, np)) : I18n.t("Vincular app TPMS…"));
                        if (onChanged != null) onChanged.run();
                    }
                });
            }
        });
        LinearLayout.LayoutParams aplp = new LinearLayout.LayoutParams(0, -2, 1f);
        aplp.rightMargin = (int) (8 * s);
        appRow.addView(pickBtn, aplp);

        final boolean[] keepFlag = {prefs.getBoolean(PREF_KEEPALIVE, true)};
        final TextView keepBtn = makeTv(a, I18n.t("Aviso cierre") + ": " + I18n.t(keepFlag[0] ? "Sí" : "No"), 12, textCol, true);
        keepBtn.setBackground(pillBg(cardCol, 10 * s));
        keepBtn.setPadding((int) (12 * s), (int) (8 * s), (int) (12 * s), (int) (8 * s));
        keepBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                keepFlag[0] = !keepFlag[0];
                keepBtn.setText(I18n.t("Aviso cierre") + ": " + I18n.t(keepFlag[0] ? "Sí" : "No"));
            }
        });
        appRow.addView(keepBtn);
        root.addView(appRow);

        AlertDialog.Builder b = new AlertDialog.Builder(a, dlgStyle)
            .setTitle(I18n.t("TPMS (Presión de llantas)"))
            .setView(sc)
            .setPositiveButton(I18n.t("Guardar"), new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) {
                    SharedPreferences.Editor ed = prefs.edit();
                    for (int i = 0; i < 4; i++) {
                        String val = idEdits[i].getText().toString().trim().toUpperCase(Locale.US);
                        if (val.length() > 0) ed.putString(WHEEL_KEYS[i], val);
                    }
                    ed.putString(PREF_UNIT, psiFlag[0] ? "psi" : "bar");
                    ed.putBoolean(PREF_KEEPALIVE, keepFlag[0]);
                    try {
                        float lb = Float.parseFloat(lowEt.getText().toString().trim().replace(',', '.'));
                        if (lb >= 0.5f && lb <= 5.0f) ed.putFloat(PREF_LOW_BAR, lb);
                    } catch (Throwable ignored) { }
                    try {
                        float hc = Float.parseFloat(hiEt.getText().toString().trim().replace(',', '.'));
                        if (hc >= 35f && hc <= 120f) ed.putFloat(PREF_HIGH_C, hc);
                    } catch (Throwable ignored) { }
                    ed.apply();
                    if (onChanged != null) onChanged.run();
                }
            })
            .setNegativeButton(I18n.t("Cerrar"), null);
        if (pkg.length() > 0) {
            b.setNeutralButton(I18n.t("Abrir app TPMS"), new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) {
                    if (!launchBoundApp(a, prefs)) {
                        Toast.makeText(a, I18n.t("No se pudo abrir la app TPMS"), Toast.LENGTH_SHORT).show();
                    }
                }
            });
        }
        dlgRef[0] = b.show();
    }

    private static void pickTpmsApp(final Activity a, final SharedPreferences prefs, int dlgStyle, final Runnable onPicked) {
        PackageManager pm = a.getPackageManager();
        Intent q = new Intent(Intent.ACTION_MAIN);
        q.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> ris = pm.queryIntentActivities(q, 0);
        final List<String> pkgs = new ArrayList<String>();
        final List<String> names = new ArrayList<String>();
        if (ris != null) {
            Collections.sort(ris, new Comparator<ResolveInfo>() {
                public int compare(ResolveInfo r1, ResolveInfo r2) {
                    String a1 = String.valueOf(r1.loadLabel(a.getPackageManager()));
                    String a2 = String.valueOf(r2.loadLabel(a.getPackageManager()));
                    // Bubble likely TPMS apps to the top for convenience
                    boolean t1 = a1.toLowerCase(Locale.US).contains("tpms") || r1.activityInfo.packageName.toLowerCase(Locale.US).contains("tpms");
                    boolean t2 = a2.toLowerCase(Locale.US).contains("tpms") || r2.activityInfo.packageName.toLowerCase(Locale.US).contains("tpms");
                    if (t1 != t2) return t1 ? -1 : 1;
                    return a1.compareToIgnoreCase(a2);
                }
            });
            for (int i = 0; i < ris.size(); i++) {
                ResolveInfo ri = ris.get(i);
                String p = ri.activityInfo.packageName;
                if (pkgs.contains(p)) continue;
                pkgs.add(p);
                names.add(String.valueOf(ri.loadLabel(pm)) + " (" + p + ")");
            }
        }
        pkgs.add(0, "");
        names.add(0, I18n.t("Ninguna"));
        new AlertDialog.Builder(a, dlgStyle)
            .setTitle(I18n.t("Elegir app TPMS"))
            .setItems(names.toArray(new String[0]), new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int which) {
                    prefs.edit().putString(PREF_APP_PKG, pkgs.get(which)).apply();
                    if (onPicked != null) onPicked.run();
                }
            })
            .show();
    }

    private static String wheelFullName(int idx) {
        if (idx == FL) return "Delantera izq.";
        if (idx == FR) return "Delantera der.";
        if (idx == RL) return "Trasera izq.";
        return "Trasera der.";
    }

    private static String appShortName(Context c, String pkg) {
        try {
            return String.valueOf(c.getPackageManager().getApplicationLabel(c.getPackageManager().getApplicationInfo(pkg, 0)));
        } catch (Throwable e) {
            return pkg;
        }
    }

    private static LinearLayout wrapField(Context c, String label, EditText et, int bg, int muted, float s) {
        LinearLayout b = new LinearLayout(c);
        b.setOrientation(LinearLayout.VERTICAL);
        b.setBackground(pillBg(bg, 10 * s));
        b.setPadding((int) (8 * s), (int) (4 * s), (int) (8 * s), (int) (4 * s));
        b.addView(makeTv(c, label, 10, muted, false));
        b.addView(et);
        return b;
    }

    private static GradientDrawable pillBg(int color, float r) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(r);
        return d;
    }

    private static TextView makeTv(Context c, String text, float dp, int col, boolean bold) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, dp);
        t.setTextColor(col);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }
}
