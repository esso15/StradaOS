/*
 * StradaOS PX5 Custom Build — Battery Voltage Monitor & Sustained Low-Voltage Alert.
 *
 * 60-second sustained low-voltage alert logic (ignoring starter crank dip) adapted from
 * MarouaneAI/CarLinkrOS (GPL-3.0), refactored behind a hardware-agnostic Provider interface.
 *
 * NOTE: Strictly decoupled from FYT (fyt.voltDeci / fyt.tempDeci). Uses verified StradaOS
 * OBD-II telemetry (Obd.VOLT) today and includes a cleanly stubbed MTCE_HA provider disabled
 * by default until the exact MTCE_HA_V3.40_2 voltage source (e.g. Vivid Launcher's source)
 * is confirmed on-device.
 */
package com.stradaos.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

/**
 * Hardware-agnostic battery voltage readout and 60-second sustained low-voltage alert monitor.
 * Keeps all voltage monitoring logic isolated outside Main.java for clean upstream merges.
 */
final class VoltageMonitor {

    /** Minimum valid battery reading (Volts) to filter out disconnected/unpowered sensor noise. */
    static final float MIN_VALID_VOLTS = 6.0f;
    /** Maximum valid 12V vehicle battery reading (Volts). */
    static final float MAX_VALID_VOLTS = 20.0f;
    /** Sustained low-voltage alert threshold (Volts), matching CarLinkrOS VOLT_LOW = 118 (11.8 V). */
    static final float VOLT_LOW = 11.8f;
    /** Amber caution band thresholds for top-bar pill coloring. */
    static final float VOLT_WARN_LOW = 12.2f;
    static final float VOLT_WARN_HIGH = 15.0f;
    /** Low voltage must persist continuously for 60 s so starter cranking dips are ignored. */
    static final long SUSTAIN_MS = 60000L;
    /** Minimum cooldown between repeated low-voltage alerts (12 hours). */
    static final long COOLDOWN_MS = 12L * 3600000L;

    static final String PREF_WARN_VOLT = "warn_volt";
    static final String PREF_WARN_AT = "warnat_volt";
    static final String PREF_TOP_PILL = "top_volt_pill";
    static final String PREF_MTCE_STUB = "mtce_volt_stub";

    private static final int COLOR_LOW = 0xFFFF5252;
    private static final int COLOR_WARN = 0xFFFFB74D;

    /** Clean abstraction over any verified vehicle battery voltage source. */
    interface Provider {
        /** Returns current battery voltage in Volts, or Float.NaN if unavailable. */
        float readVolts();
        /** Human-readable provider label (e.g. "OBD-II", "MTCE_HA (stub)"). */
        String sourceName();
        /** True when this provider is active and reporting a verified voltage reading. */
        boolean isLive();
    }

    /** Verified non-FYT provider backed by StradaOS's built-in OBD-II voltage sensor (ELM327 ATRV / PID 0x42). */
    static final class ObdProvider implements Provider {
        public float readVolts() {
            if (Obd.status != Obd.LIVE || !Obd.VOLT.has()) return Float.NaN;
            float v = Obd.VOLT.value;
            if (Float.isNaN(v) || v < MIN_VALID_VOLTS || v > MAX_VALID_VOLTS) return Float.NaN;
            return v;
        }

        public String sourceName() { return "OBD-II"; }

        public boolean isLive() { return !Float.isNaN(readVolts()); }
    }

    /**
     * Stubbed MTCE_HA provider (disabled by default behind PREF_MTCE_STUB).
     * Intentionally performs NO unverified MTCE broadcasts, Binder calls, or sysprop guesses.
     * Once on-device diagnostics confirm how Vivid Launcher reads battery voltage on
     * MTCE_HA_V3.40_2, wire that verified source here without touching Main.java.
     */
    static final class MtceProvider implements Provider {
        private final SharedPreferences prefs;

        MtceProvider(SharedPreferences prefs) { this.prefs = prefs; }

        boolean isEnabled() { return prefs != null && prefs.getBoolean(PREF_MTCE_STUB, false); }

        public float readVolts() {
            // Stub: returns NaN until a verified MTCE_HA_V3.40_2 voltage source is confirmed on-device.
            return Float.NaN;
        }

        public String sourceName() { return "MTCE_HA (stub)"; }

        public boolean isLive() { return false; }
    }

    /** Snapshot of the currently active provider and reading. */
    static final class Reading {
        final float volts;
        final String source;
        Reading(float volts, String source) { this.volts = volts; this.source = source; }
        boolean valid() { return !Float.isNaN(volts); }
    }

    private final Activity activity;
    private final SharedPreferences prefs;
    private final Handler handler;
    private final Provider[] providers;
    private final MtceProvider mtceProvider;

    private boolean voltWait;
    private boolean lastResumed;
    private float lastSpeedKmh;
    private int lastDlgStyle;

    private final Runnable voltCheck = new Runnable() {
        public void run() {
            voltWait = false;
            if (activity.isFinishing()) return;
            Reading r = read();
            if (!isLow(r)) return;
            prefs.edit().putLong(PREF_WARN_AT, System.currentTimeMillis()).apply();
            String msg = I18n.t("La batería está en {} V. Arranca el motor o apaga la pantalla. Si pasa seguido, haz revisar la batería.")
                .replace("{}", String.format(I18n.loc, "%.1f", r.volts));
            if (lastResumed && activity.hasWindowFocus() && lastSpeedKmh < 5f) {
                try {
                    new AlertDialog.Builder(activity, lastDlgStyle)
                        .setTitle(I18n.t("Batería baja"))
                        .setMessage(msg)
                        .setPositiveButton("OK", null)
                        .show();
                } catch (Throwable ignored) {
                    Toast.makeText(activity.getApplicationContext(), msg, Toast.LENGTH_LONG).show();
                }
            } else {
                Toast.makeText(activity.getApplicationContext(), msg, Toast.LENGTH_LONG).show();
            }
        }
    };

    VoltageMonitor(Activity activity, SharedPreferences prefs, Handler handler) {
        this.activity = activity;
        this.prefs = prefs;
        this.handler = handler;
        this.mtceProvider = new MtceProvider(prefs);
        // Priority order: enabled MTCE provider (once verified) -> built-in OBD-II telemetry.
        this.providers = new Provider[]{ mtceProvider, new ObdProvider() };
    }

    /** Reads the first live verified battery voltage across configured providers. */
    Reading read() {
        for (int i = 0; i < providers.length; i++) {
            Provider p = providers[i];
            if (p == mtceProvider && !mtceProvider.isEnabled()) continue;
            float v = p.readVolts();
            if (!Float.isNaN(v) && v >= MIN_VALID_VOLTS && v <= MAX_VALID_VOLTS) {
                return new Reading(v, p.sourceName());
            }
        }
        return new Reading(Float.NaN, null);
    }

    private boolean isLow(Reading r) {
        return r != null && r.valid() && r.volts >= MIN_VALID_VOLTS && r.volts < VOLT_LOW
            && prefs.getBoolean(PREF_WARN_VOLT, true);
    }

    /**
     * Evaluates sustained low-voltage state (60 s continuous hold, 12 h cooldown) and refreshes
     * the optional top-bar voltage pill. Safe to call on every OBD update or clock tick.
     */
    void check(boolean resumed, float speedKmh, int dlgStyle, TextView topPill, int normalTextColor) {
        this.lastResumed = resumed;
        this.lastSpeedKmh = speedKmh;
        this.lastDlgStyle = dlgStyle;
        Reading r = read();
        refreshTopPill(prefs, topPill, r, normalTextColor);
        long now = System.currentTimeMillis();
        if (!isLow(r)) {
            handler.removeCallbacks(voltCheck);
            voltWait = false;
        } else if (!voltWait && Math.abs(now - prefs.getLong(PREF_WARN_AT, 0L)) > COOLDOWN_MS) {
            voltWait = true;
            handler.postDelayed(voltCheck, SUSTAIN_MS);
        }
    }

    /** Cancels any pending 60 s sustained low-voltage callback (call from Activity.onDestroy). */
    void stop() {
        handler.removeCallbacks(voltCheck);
        voltWait = false;
    }

    private static GradientDrawable pillBg(int color, float radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radiusPx);
        return d;
    }

    /**
     * Adds a lightweight 1024x600 top-bar voltage pill (e.g. "14.6V").
     * Hidden automatically until a verified live source reports a valid reading.
     */
    static TextView addTopPill(final Activity a, LinearLayout row, final float s,
                               final SharedPreferences prefs, final int bgColor, final int textColor,
                               final int dlgStyle, final VoltageMonitor mon, final Runnable onTap) {
        return addTopPill(a, row, s, prefs, bgColor, textColor, dlgStyle, mon, onTap, false);
    }

    static TextView addTopPill(final Activity a, LinearLayout row, final float s,
                               final SharedPreferences prefs, final int bgColor, final int textColor,
                               final int dlgStyle, final VoltageMonitor mon, final Runnable onTap,
                               boolean rightAlignedBar) {
        if (!prefs.getBoolean(PREF_TOP_PILL, true)) return null;
        TextView tv = new TextView(a);
        tv.setText("");
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        tv.setTextColor(textColor);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setBackground(pillBg(bgColor, 12 * s));
        tv.setPadding((int) (7 * s), (int) (3 * s), (int) (7 * s), (int) (3 * s));
        tv.setSingleLine(true);
        tv.setVisibility(View.GONE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        if (rightAlignedBar) lp.rightMargin = (int) (6 * s);
        else lp.leftMargin = (int) (6 * s);
        lp.gravity = Gravity.CENTER_VERTICAL;
        row.addView(tv, lp);
        tv.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { if (onTap != null) onTap.run(); }
        });
        tv.setOnLongClickListener(new View.OnLongClickListener() {
            public boolean onLongClick(View v) {
                if (mon != null) mon.showStatusDialog(dlgStyle);
                return true;
            }
        });
        if (mon != null) refreshTopPill(prefs, tv, mon.read(), textColor);
        return tv;
    }

    static void refreshTopPill(SharedPreferences prefs, TextView tv, Reading r, int normalTextColor) {
        if (tv == null || prefs == null) return;
        if (!prefs.getBoolean(PREF_TOP_PILL, true) || r == null || !r.valid()) {
            tv.setVisibility(View.GONE);
            return;
        }
        tv.setText(String.format(Locale.US, "%.1fV", r.volts));
        if (r.volts < VOLT_LOW) tv.setTextColor(COLOR_LOW);
        else if (r.volts < VOLT_WARN_LOW || r.volts > VOLT_WARN_HIGH) tv.setTextColor(COLOR_WARN);
        else tv.setTextColor(normalTextColor);
        tv.setVisibility(View.VISIBLE);
    }

    /** Compact status summary dialog (shown on long-press of the top-bar voltage pill). */
    void showStatusDialog(int dlgStyle) {
        Reading r = read();
        StringBuilder sb = new StringBuilder();
        if (r.valid()) {
            sb.append(I18n.t("Voltaje actual")).append(": ")
              .append(String.format(Locale.US, "%.1f V", r.volts))
              .append(" (").append(r.source).append(")\n");
        } else {
            sb.append(I18n.t("Voltaje actual")).append(": — (")
              .append(I18n.t("Sin lectura activa")).append(")\n");
        }
        sb.append(I18n.t("Alerta de batería baja (60 s)")).append(": ")
          .append(I18n.t(prefs.getBoolean(PREF_WARN_VOLT, true) ? "Sí" : "No"))
          .append(" (< ").append(String.format(Locale.US, "%.1f V", VOLT_LOW)).append(")\n");
        sb.append("OBD-II: ").append(Obd.status == Obd.LIVE && Obd.VOLT.has() ? I18n.t("En vivo") : I18n.t("Apagado")).append("\n");
        sb.append("MTCE_HA: ").append(I18n.t(mtceProvider.isEnabled() ? "Pendiente de diagnóstico" : "Desactivado (stub)"));
        try {
            new AlertDialog.Builder(activity, dlgStyle)
                .setTitle(I18n.t("Voltaje de batería"))
                .setMessage(sb.toString())
                .setPositiveButton("OK", null)
                .show();
        } catch (Throwable ignored) { }
    }
}
