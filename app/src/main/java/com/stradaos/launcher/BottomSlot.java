/*
 * StradaOS PX5 Custom Build — Customizable Bottom-Right Widget Slot for Premium Cards.
 * Pure Java, zero third-party dependencies, GPL-3.0.
 *
 * Replaces the fixed Maintenance region (above the 3 '+' quick-launch tiles) with a persistent,
 * long-press configurable slot supporting: Maintenance, TPMS, Prayer Times, Battery Voltage/OBD-II,
 * and App Shortcut — respecting light/dark mode, RTL/LTR, and uiScale() at 1024x600.
 */
package com.stradaos.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Modular bottom-right slot manager kept outside Main.java for clean upstream merges.
 */
final class BottomSlot {
    private BottomSlot() { }

    static final String PREF_MODE = "cards_bottom_slot";
    static final String PREF_APP = "cards_bottom_slot_app";

    static final String MODE_MAINT = "maint";
    static final String MODE_TPMS = "tpms";
    static final String MODE_PRAYER = "prayer";
    static final String MODE_VOLT = "volt";
    static final String MODE_APP = "app";

    static final String[] MODES = {MODE_MAINT, MODE_TPMS, MODE_PRAYER, MODE_VOLT, MODE_APP};
    static final String[] LABELS = {
        "Mantenimiento",
        "TPMS (Presión de llantas)",
        "Horarios de oración",
        "Voltaje de batería / OBD-II",
        "Acceso directo de app"
    };

    /** Callback bridge back to Main for launching vehicle panel / picker / rebuild. */
    interface Host {
        void openVehiclePanel();
        void onSlotChanged();
        int dlgStyle();
        float uiScale();
        double liveLat();
        double liveLon();
        TpmsManager tpms();
        VoltageMonitor volt();
    }

    static String mode(SharedPreferences prefs) {
        if (prefs == null) return MODE_MAINT;
        String m = prefs.getString(PREF_MODE, MODE_MAINT);
        for (int i = 0; i < MODES.length; i++) if (MODES[i].equals(m)) return m;
        return MODE_MAINT;
    }

    static String modeLabel(SharedPreferences prefs) {
        String m = mode(prefs);
        for (int i = 0; i < MODES.length; i++) if (MODES[i].equals(m)) return I18n.t(LABELS[i]);
        return I18n.t(LABELS[0]);
    }

    /**
     * Populates the custom widget inside {@code item} when the slot mode is NOT Maintenance.
     * Returns true if handled (TPMS / Prayer / Voltage / App), or false to let Main render Maintenance.
     */
    static boolean renderCustom(final Activity a, FrameLayout item, float mw, float mh,
                                final float s, final SharedPreferences prefs, final Host host) {
        String m = mode(prefs);
        if (MODE_MAINT.equals(m)) return false;

        final View.OnLongClickListener onLong = new View.OnLongClickListener() {
            public boolean onLongClick(View v) {
                showPicker(a, prefs, s, host.uiScale(), host.dlgStyle(), new Runnable() {
                    public void run() { host.onSlotChanged(); }
                });
                return true;
            }
        };

        if (MODE_TPMS.equals(m)) {
            TpmsManager.MiniView mv = new TpmsManager.MiniView(a, host.tpms(), prefs, s, Main.LIGHT);
            item.addView(mv, new FrameLayout.LayoutParams(-1, -1));
            item.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    if (!TpmsManager.launchBoundApp(a, prefs)) {
                        TpmsManager.showDialog(a, host.tpms(), prefs, s, host.dlgStyle(), new Runnable() {
                            public void run() { host.onSlotChanged(); }
                        });
                    }
                }
            });
            item.setOnLongClickListener(onLong);
            return true;
        }

        if (MODE_PRAYER.equals(m)) {
            renderPrayer(a, item, mw, mh, s, prefs, host, onLong);
            return true;
        }

        if (MODE_VOLT.equals(m)) {
            renderVoltage(a, item, mw, mh, s, prefs, host, onLong);
            return true;
        }

        if (MODE_APP.equals(m)) {
            renderApp(a, item, mw, mh, s, prefs, host, onLong);
            return true;
        }

        return false;
    }

    private static void renderPrayer(final Activity a, FrameLayout item, float mw, float mh,
                                     final float s, final SharedPreferences prefs, final Host host,
                                     View.OnLongClickListener onLong) {
        double[] xy = Prayer.effectiveCoord(prefs, host.liveLat(), host.liveLon());
        Prayer.DayTimes dt = Prayer.today(prefs, xy[0], xy[1]);
        java.util.Calendar nowCal = Prayer.prayerCalendar(prefs);
        Prayer.NextInfo np = dt != null ? Prayer.nextPrayer(dt, nowCal, null) : null;

        LinearLayout row = makeHRow(a, s);
        TextView badge = makeBadge(a, "☪", 18, Main.RED, Faro.tile(Main.LIGHT), s);
        addBadge(row, badge, mh, s);

        LinearLayout col = makeCol(a);
        int methodIdx = prefs.getInt("prayer_method", Prayer.METHOD_EGYPT);
        String methodName = (methodIdx >= 0 && methodIdx < Prayer.METHOD_NAMES.length)
            ? Prayer.METHOD_NAMES[methodIdx] : Prayer.METHOD_NAMES[Prayer.METHOD_EGYPT];
        String title = np != null
            ? (I18n.t(Prayer.PRAYER_KEYS[np.idx]) + "  ·  " + Prayer.formatTime(a, prefs, np.targetMin))
            : I18n.t("Horarios de oración");
        String cd = np != null ? Prayer.formatCountdown(np.remSec) : "";
        if (cd.length() >= 7 && cd.lastIndexOf(':') > 0) cd = cd.substring(0, cd.lastIndexOf(':'));
        String sub = np != null
            ? (I18n.t("En") + " " + cd + " · " + methodName)
            : I18n.t("Toca para abrir");
        TextView t1 = makeTv(a, title, 14, Main.TEXT, true);
        TextView t2 = makeTv(a, sub, 11.5f, Main.MUTED, false);
        t2.setPadding(0, (int) (2 * s), 0, 0);
        col.addView(t1);
        col.addView(t2);
        row.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));
        item.addView(row, new FrameLayout.LayoutParams(-1, -1));

        item.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                PrayerUi.showDialog(a, prefs, s, host.dlgStyle(), host.liveLat(), host.liveLon(), new Runnable() {
                    public void run() { host.onSlotChanged(); }
                });
            }
        });
        item.setOnLongClickListener(onLong);
    }

    private static void renderVoltage(final Activity a, FrameLayout item, float mw, float mh,
                                      final float s, final SharedPreferences prefs, final Host host,
                                      View.OnLongClickListener onLong) {
        VoltageMonitor mon = host.volt();
        VoltageMonitor.Reading r = mon != null ? mon.read() : null;
        boolean valid = r != null && r.valid();

        int vCol = Main.TEXT;
        if (valid) {
            if (r.volts < VoltageMonitor.VOLT_LOW) vCol = 0xFFFF5252;
            else if (r.volts < VoltageMonitor.VOLT_WARN_LOW || r.volts > VoltageMonitor.VOLT_WARN_HIGH) vCol = 0xFFFFB74D;
            else vCol = 0xFF10B981;
        }

        LinearLayout row = makeHRow(a, s);
        TextView badge = makeBadge(a, "⚡", 18, valid ? vCol : Main.MUTED, Faro.tile(Main.LIGHT), s);
        addBadge(row, badge, mh, s);

        LinearLayout col = makeCol(a);
        String valStr = valid ? String.format(Locale.US, "%.1f V", r.volts) : "--.- V";
        String subStr = valid
            ? (r.source + " · " + I18n.t(r.volts < VoltageMonitor.VOLT_LOW ? "Batería baja" : "Voltaje normal"))
            : (I18n.t("Sin lectura activa") + " · OBD-II");
        TextView t1 = makeTv(a, valStr, 16, vCol, true);
        TextView t2 = makeTv(a, subStr, 11.5f, Main.MUTED, false);
        t2.setPadding(0, (int) (2 * s), 0, 0);
        col.addView(t1);
        col.addView(t2);
        row.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));
        item.addView(row, new FrameLayout.LayoutParams(-1, -1));

        item.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { host.openVehiclePanel(); }
        });
        item.setOnLongClickListener(onLong);
    }

    private static void renderApp(final Activity a, FrameLayout item, float mw, float mh,
                                  final float s, final SharedPreferences prefs, final Host host,
                                  View.OnLongClickListener onLong) {
        final String pkg = prefs.getString(PREF_APP, "");
        PackageManager pm = a.getPackageManager();
        Drawable ic = null;
        String appName = null;
        if (pkg != null && pkg.length() > 0) {
            try {
                ic = pm.getApplicationIcon(pkg);
                appName = String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)));
            } catch (Throwable ignored) { }
        }

        LinearLayout row = makeHRow(a, s);
        int sz = (int) (Math.min(40, Math.max(28, mh - 4)) * s);
        FrameLayout tile = new FrameLayout(a);
        tile.setBackground(pillBg(Faro.tile(Main.LIGHT), sz * 0.28f));
        if (ic != null) {
            ImageView iv = new ImageView(a);
            iv.setImageDrawable(ic);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            int p = (int) (5 * s);
            iv.setPadding(p, p, p, p);
            tile.addView(iv, new FrameLayout.LayoutParams(-1, -1));
        } else {
            TextView plus = makeTv(a, "+", 18, Main.MUTED, true);
            plus.setGravity(Gravity.CENTER);
            tile.addView(plus, new FrameLayout.LayoutParams(-1, -1));
        }
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(sz, sz);
        tlp.setMarginEnd((int) (10 * s));
        row.addView(tile, tlp);

        LinearLayout col = makeCol(a);
        TextView t1 = makeTv(a, appName != null ? appName : I18n.t("Acceso directo de app"), 14, Main.TEXT, true);
        TextView t2 = makeTv(a, appName != null ? I18n.t("Toca para abrir · Mantén para cambiar") : I18n.t("Toca para elegir una app"), 11.5f, appName != null ? Main.MUTED : Main.RED, appName == null);
        t2.setPadding(0, (int) (2 * s), 0, 0);
        col.addView(t1);
        col.addView(t2);
        row.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));
        item.addView(row, new FrameLayout.LayoutParams(-1, -1));

        item.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (pkg != null && pkg.length() > 0) {
                    try {
                        Intent it = a.getPackageManager().getLaunchIntentForPackage(pkg);
                        if (it != null) {
                            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                            a.startActivity(it);
                            return;
                        }
                    } catch (Throwable ignored) { }
                }
                pickShortcutApp(a, prefs, host.dlgStyle(), new Runnable() {
                    public void run() { host.onSlotChanged(); }
                });
            }
        });
        item.setOnLongClickListener(onLong);
    }

    /** Compact 1024x600 slot widget picker respecting uiScale(), light/dark, and RTL/LTR. */
    static void showPicker(final Activity a, final SharedPreferences prefs, float s, float uiScale,
                           final int dlgStyle, final Runnable onPicked) {
        if (a == null || prefs == null) return;
        final String cur = mode(prefs);
        String[] items = new String[MODES.length];
        int checked = 0;
        for (int i = 0; i < MODES.length; i++) {
            items[i] = I18n.t(LABELS[i]);
            if (MODES[i].equals(cur)) checked = i;
        }
        AlertDialog.Builder b = new AlertDialog.Builder(a, dlgStyle)
            .setTitle(I18n.t("Widget inferior derecho"))
            .setSingleChoiceItems(items, checked, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int which) {
                    String chosen = MODES[which];
                    prefs.edit().putString(PREF_MODE, chosen).apply();
                    d.dismiss();
                    if (MODE_APP.equals(chosen) && prefs.getString(PREF_APP, "").length() == 0) {
                        pickShortcutApp(a, prefs, dlgStyle, onPicked);
                    } else if (onPicked != null) {
                        onPicked.run();
                    }
                }
            })
            .setNegativeButton(I18n.t("Cancelar"), null);
        if (MODE_APP.equals(cur)) {
            b.setNeutralButton(I18n.t("Cambiar app"), new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) {
                    pickShortcutApp(a, prefs, dlgStyle, onPicked);
                }
            });
        }
        AlertDialog dlg = b.show();
        // Clamp width cleanly for 1024x600 with uiScale()
        try {
            if (dlg.getWindow() != null) {
                int maxW = (int) (460 * s * Math.max(0.8f, Math.min(1.3f, uiScale)));
                int screenW = a.getResources().getDisplayMetrics().widthPixels;
                dlg.getWindow().setLayout(Math.min(maxW, (int) (screenW * 0.85f)), -2);
            }
        } catch (Throwable ignored) { }
    }

    private static void pickShortcutApp(final Activity a, final SharedPreferences prefs, int dlgStyle, final Runnable onPicked) {
        PackageManager pm = a.getPackageManager();
        Intent q = new Intent(Intent.ACTION_MAIN);
        q.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> ris = pm.queryIntentActivities(q, 0);
        final List<String> pkgs = new ArrayList<String>();
        final List<String> names = new ArrayList<String>();
        if (ris != null) {
            Collections.sort(ris, new Comparator<ResolveInfo>() {
                public int compare(ResolveInfo r1, ResolveInfo r2) {
                    return String.valueOf(r1.loadLabel(a.getPackageManager()))
                        .compareToIgnoreCase(String.valueOf(r2.loadLabel(a.getPackageManager())));
                }
            });
            for (int i = 0; i < ris.size(); i++) {
                String p = ris.get(i).activityInfo.packageName;
                if (pkgs.contains(p)) continue;
                pkgs.add(p);
                names.add(String.valueOf(ris.get(i).loadLabel(pm)));
            }
        }
        new AlertDialog.Builder(a, dlgStyle)
            .setTitle(I18n.t("Elegir app"))
            .setItems(names.toArray(new String[0]), new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int which) {
                    prefs.edit().putString(PREF_APP, pkgs.get(which)).apply();
                    if (onPicked != null) onPicked.run();
                }
            })
            .show();
    }

    private static LinearLayout makeHRow(Context c, float s) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }

    private static LinearLayout makeCol(Context c) {
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_VERTICAL);
        return col;
    }

    private static TextView makeBadge(Context c, String glyph, float dp, int col, int bg, float s) {
        TextView t = new TextView(c);
        t.setText(glyph);
        t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, dp);
        t.setTextColor(col);
        t.setGravity(Gravity.CENTER);
        t.setBackground(pillBg(bg, 12 * s));
        return t;
    }

    private static void addBadge(LinearLayout row, View badge, float mh, float s) {
        int sz = (int) (Math.min(40, Math.max(28, mh - 4)) * s);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(sz, sz);
        lp.setMarginEnd((int) (10 * s));
        row.addView(badge, lp);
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
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }
}
