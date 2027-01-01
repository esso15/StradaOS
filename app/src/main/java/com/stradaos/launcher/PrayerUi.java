// Dedicated 1024x600-friendly Prayer Times / Faith Companion UI & alert helper.
// Derived from nothanks91/Crux (GPL-3.0) for StradaOS PX5 custom build.
package com.stradaos.launcher;

import android.app.Activity;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Calendar;
import java.util.Locale;

/**
 * Compact Prayer Times / Faith Companion UI, top-bar pill, opt-in alert runner, and settings dialog.
 * Kept outside Main.java so upstream StradaOS merges remain clean.
 */
final class PrayerUi {
    private PrayerUi() { }

    private static String lastAlertKey = "";

    private static GradientDrawable pillBg(int color, float radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radiusPx);
        return d;
    }

    private static TextView makeTv(Context c, String text, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    /** Adds a compact Prayer countdown pill to the launcher top bar when enabled. */
    static TextView addTopPill(final Activity a, LinearLayout row, final float s, final SharedPreferences prefs,
                               final int bgColor, final int textColor, final int dlgStyle,
                               final double lat, final double lon, final Runnable onChanged) {
        if (!Faith.showInTop(prefs)) return null;
        TextView tv = makeTv(a, "", 12, textColor, true);
        tv.setBackground(pillBg(bgColor, 14 * s));
        tv.setPadding((int) (10 * s), (int) (4 * s), (int) (10 * s), (int) (4 * s));
        tv.setSingleLine(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.leftMargin = (int) (12 * s);
        lp.gravity = Gravity.CENTER_VERTICAL;
        row.addView(tv, lp);
        tv.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showDialog(a, prefs, s, dlgStyle, lat, lon, onChanged); }
        });
        tv.setOnLongClickListener(new View.OnLongClickListener() {
            public boolean onLongClick(View v) { showSettings(a, prefs, dlgStyle, onChanged); return true; }
        });
        refreshTopPill(a, prefs, tv, lat, lon);
        return tv;
    }

    /** Refreshes the compact top-bar prayer pill (zero work when disabled). */
    static void refreshTopPill(Context c, SharedPreferences prefs, TextView tv, double liveLat, double liveLon) {
        if (tv == null || prefs == null) return;
        if (!Faith.showInTop(prefs)) { tv.setVisibility(View.GONE); return; }
        double[] xy = Prayer.effectiveCoord(prefs, liveLat, liveLon);
        Faith.Snapshot sn = Faith.snapshot(c, prefs, xy[0], xy[1]);
        if (sn == null) { tv.setVisibility(View.GONE); return; }
        String title = sn.topShortTitle != null && sn.topShortTitle.length() > 0 ? sn.topShortTitle : sn.nextTitle;
        String cd = sn.countdown != null ? sn.countdown : "";
        // Strip seconds for compact 1024x600 top bar (HH:MM:SS -> HH:MM)
        if (cd.length() >= 8 && cd.charAt(2) == ':' && cd.charAt(5) == ':') cd = cd.substring(0, 5);
        tv.setText(cd.length() > 0 ? (title + " · " + cd) : title);
        tv.setVisibility(View.VISIBLE);
    }

    /**
     * Opt-in prayer alert check (called on minute tick).
     * prayer_alert defaults to 0 (Off); 1 = Chime (ducks audio), 2 = Voice (ducks audio).
     */
    static void checkAlert(Context c, SharedPreferences prefs, double liveLat, double liveLon) {
        if (c == null || prefs == null || !Faith.ISLAM.equals(Faith.mode(prefs))) return;
        int alertMode = prefs.getInt("prayer_alert", 0);   // opt-in by default
        if (alertMode <= 0) return;
        int preMin = prefs.getInt("prayer_pre_min", 0);
        double[] xy = Prayer.effectiveCoord(prefs, liveLat, liveLon);
        Prayer.DayTimes dt = Prayer.today(prefs, xy[0], xy[1]);
        if (dt == null) return;
        Calendar now = Prayer.prayerCalendar(prefs);
        int nowMin = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE);
        int dayKey = now.get(Calendar.YEAR) * 1000 + now.get(Calendar.DAY_OF_YEAR);
        for (int i = 0; i < 6; i++) {
            if (i == 1) continue;   // skip Sunrise alert
            int target = dt.mins[i] - preMin;
            if (target == nowMin) {
                String key = dayKey + ":" + i + ":" + preMin;
                if (!key.equals(lastAlertKey)) {
                    lastAlertKey = key;
                    String pName = I18n.t(Prayer.PRAYER_KEYS[i]);
                    String spoken = preMin > 0
                            ? (preMin + " " + I18n.t("minutes until") + " " + pName)
                            : (I18n.t("Time for") + " " + pName);
                    Prayer.playPrayerAlert(c, alertMode, spoken);
                }
                break;
            }
        }
    }

    /** Full 1024x600-optimized 2-column landscape Prayer Times & Qibla dialog. */
    static void showDialog(final Activity a, final SharedPreferences prefs, final float s,
                           final int dlgStyle, final double liveLat, final double liveLon, final Runnable onChanged) {
        double[] xy = Prayer.effectiveCoord(prefs, liveLat, liveLon);
        boolean usingFallback = Double.isNaN(liveLat) && Prayer.savedCoord(prefs) == null;
        final Faith.Snapshot sn = Faith.snapshot(a, prefs, xy[0], xy[1]);
        if (sn == null) { showSettings(a, prefs, dlgStyle, onChanged); return; }

        LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.HORIZONTAL);
        int pad = (int) (12 * s);
        root.setPadding(pad, pad, pad, pad);

        // Left column: Mihrab header + countdown + Hijri + Qibla compass
        LinearLayout left = new LinearLayout(a);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setGravity(Gravity.CENTER_HORIZONTAL);
        left.setPadding(0, 0, (int) (12 * s), 0);

        FrameLayout archCard = new FrameLayout(a);
        if (Faith.ISLAM.equals(sn.mode)) {
            Prayer.MihrabView mv = new Prayer.MihrabView(a);
            mv.setColors(Main.RED, Main.INNER);
            archCard.addView(mv, new FrameLayout.LayoutParams(-1, -1));
        } else {
            archCard.setBackground(pillBg(Main.INNER, 14 * s));
        }
        LinearLayout archInner = new LinearLayout(a);
        archInner.setOrientation(LinearLayout.VERTICAL);
        archInner.setGravity(Gravity.CENTER);
        archInner.setPadding((int) (10 * s), (int) (12 * s), (int) (10 * s), (int) (10 * s));

        TextView badgeTv = makeTv(a, sn.badge != null ? sn.badge : Faith.modeDisplayName(sn.mode), 11, Main.RED, true);
        badgeTv.setGravity(Gravity.CENTER);
        archInner.addView(badgeTv);

        TextView nextTv = makeTv(a, sn.nextTitle != null ? sn.nextTitle : "", 15, Main.TEXT, true);
        nextTv.setGravity(Gravity.CENTER);
        archInner.addView(nextTv);

        TextView cdTv = makeTv(a, sn.countdown != null ? sn.countdown : "--:--", 24, Main.TEXT, true);
        cdTv.setGravity(Gravity.CENTER);
        archInner.addView(cdTv);

        if (sn.calendarLine != null && sn.calendarLine.length() > 0) {
            TextView calTv = makeTv(a, sn.calendarLine, 11, Main.MUTED, false);
            calTv.setGravity(Gravity.CENTER);
            archInner.addView(calTv);
        }
        archCard.addView(archInner, new FrameLayout.LayoutParams(-1, -1));
        left.addView(archCard, new LinearLayout.LayoutParams(-1, (int) (136 * s)));

        if (sn.hasCompass) {
            LinearLayout qRow = new LinearLayout(a);
            qRow.setOrientation(LinearLayout.HORIZONTAL);
            qRow.setGravity(Gravity.CENTER_VERTICAL);
            qRow.setBackground(pillBg(Main.INNER, 12 * s));
            qRow.setPadding((int) (10 * s), (int) (6 * s), (int) (10 * s), (int) (6 * s));
            Prayer.QiblaCompassView qv = new Prayer.QiblaCompassView(a);
            qv.setState((float) sn.compassDeg, Main.RED, Main.MUTED, Main.CARD);
            qRow.addView(qv, new LinearLayout.LayoutParams((int) (40 * s), (int) (40 * s)));
            String qTxt = I18n.t(sn.compassTargetName) + " " + Math.round(sn.compassDeg) + "° "
                    + Prayer.compassText(sn.compassDeg) + "\n"
                    + String.format(Locale.US, "%.0f km", sn.compassDistKm);
            TextView qt = makeTv(a, qTxt, 11, Main.TEXT, false);
            qt.setPadding((int) (8 * s), 0, 0, 0);
            qRow.addView(qt, new LinearLayout.LayoutParams(0, -2, 1));
            LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(-1, -2);
            qlp.topMargin = (int) (8 * s);
            left.addView(qRow, qlp);
        }

        int mIdx = Math.max(0, Math.min(Prayer.METHOD_NAMES.length - 1, prefs.getInt("prayer_method", Prayer.METHOD_EGYPT)));
        String srcNote = Prayer.METHOD_NAMES[mIdx] + (usingFallback ? " · Cairo (offline)" : "");
        TextView noteTv = makeTv(a, srcNote, 10, Main.MUTED, false);
        noteTv.setGravity(Gravity.CENTER);
        noteTv.setPadding(0, (int) (6 * s), 0, 0);
        left.addView(noteTv);

        root.addView(left, new LinearLayout.LayoutParams(0, -2, 1.0f));

        // Right column: compact prayer schedule rows
        LinearLayout right = new LinearLayout(a);
        right.setOrientation(LinearLayout.VERTICAL);
        if (sn.rows != null) {
            for (int i = 0; i < sn.rows.size(); i++) {
                Faith.Row r = sn.rows.get(i);
                LinearLayout rr = new LinearLayout(a);
                rr.setOrientation(LinearLayout.HORIZONTAL);
                rr.setGravity(Gravity.CENTER_VERTICAL);
                rr.setPadding((int) (10 * s), (int) (6 * s), (int) (10 * s), (int) (6 * s));
                if (r.active) rr.setBackground(pillBg(Main.INNER, 10 * s));
                String lbl = r.label + (r.note != null && r.note.length() > 0 ? "  ·  " + r.note : "");
                TextView lt = makeTv(a, lbl, 13, r.active ? Main.RED : Main.TEXT, r.active);
                rr.addView(lt, new LinearLayout.LayoutParams(0, -2, 1));
                TextView tt = makeTv(a, r.time, 14, r.active ? Main.RED : Main.TEXT, true);
                rr.addView(tt);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
                rlp.bottomMargin = (int) (4 * s);
                right.addView(rr, rlp);
            }
        }
        ScrollView sv = new ScrollView(a);
        sv.addView(right);
        root.addView(sv, new LinearLayout.LayoutParams(0, -2, 1.1f));

        TB b = (TB) new TB(a, dlgStyle).raw().wide()
                .setTitle(sn.badge != null ? sn.badge : I18n.t("Prayer times"))
                .setView(root)
                .setPositiveButton(I18n.t("OK"), null)
                .setNeutralButton(I18n.t("Settings"), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { showSettings(a, prefs, dlgStyle, onChanged); }
                });
        if (sn.prayerScript != null && sn.prayerScript.length() > 0) {
            b.setNegativeButton(I18n.t(sn.travelBtnLabel != null ? sn.travelBtnLabel : "Travel prayer"), new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) {
                    String body = sn.prayerScript + "\n\n" + (sn.prayerTranslit != null ? sn.prayerTranslit + "\n\n" : "")
                            + (sn.prayerTranslation != null ? sn.prayerTranslation : "");
                    new TB(a, dlgStyle).raw().wide()
                            .setTitle(I18n.t(sn.prayerTitle != null ? sn.prayerTitle : "Travel prayer"))
                            .setMessage(body.trim())
                            .setPositiveButton(I18n.t("OK"), null).show();
                }
            });
        }
        b.show();
    }

    /** Clean settings picker for Prayer Times / Faith Companion. */
    static void showSettings(final Activity a, final SharedPreferences prefs, final int dlgStyle, final Runnable onChanged) {
        final String mode = Faith.mode(prefs);
        final int method = Math.max(0, Math.min(Prayer.METHOD_NAMES.length - 1, prefs.getInt("prayer_method", Prayer.METHOD_EGYPT)));
        final boolean hanafi = prefs.getBoolean("prayer_hanafi", false);
        final String tz = prefs.getString("prayer_tz", "device");
        final int alert = prefs.getInt("prayer_alert", 0);
        final int pre = prefs.getInt("prayer_pre_min", 0);
        final boolean topOn = Faith.showInTop(prefs);
        final int hijriAdj = prefs.getInt("hijri_adj", 0);

        final String[] alertLabels = {I18n.t("Off"), I18n.t("Chime (ducks audio)"), I18n.t("Voice (ducks audio)")};
        final String[] items = {
            I18n.t("Mode") + ": " + Faith.modeDisplayName(mode),
            I18n.t("Calculation method") + ": " + Prayer.METHOD_NAMES[method],
            I18n.t("Asr madhab") + ": " + I18n.t(hanafi ? "Hanafi" : "Standard (Shafi'i / Maliki / Hanbali)"),
            I18n.t("Timezone") + ": " + ("cairo".equals(tz) ? "Africa/Cairo" : I18n.t("Device timezone")),
            I18n.t("Prayer alert (opt-in)") + ": " + alertLabels[Math.max(0, Math.min(2, alert))],
            I18n.t("Pre-alert") + ": " + (pre == 0 ? I18n.t("At prayer time") : pre + " min"),
            I18n.t("Top bar pill") + ": " + I18n.t(topOn ? "On" : "Off"),
            I18n.t("Hijri date offset") + ": " + (hijriAdj >= 0 ? "+" : "") + hijriAdj + " d"
        };

        new TB(a, dlgStyle).raw().wide()
            .setTitle(I18n.t("Prayer times"))
            .setItems(items, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) {
                    if (w == 0) {
                        new TB(a, dlgStyle).raw().setTitle(I18n.t("Mode"))
                            .setItems(Faith.MODE_NAMES, new DialogInterface.OnClickListener() {
                                public void onClick(DialogInterface d2, int i) {
                                    prefs.edit().putString("companion_mode", Faith.MODE_KEYS[i]).apply();
                                    if (onChanged != null) onChanged.run();
                                    showSettings(a, prefs, dlgStyle, onChanged);
                                }
                            }).show();
                    } else if (w == 1) {
                        new TB(a, dlgStyle).raw().setTitle(I18n.t("Calculation method"))
                            .setItems(Prayer.METHOD_NAMES, new DialogInterface.OnClickListener() {
                                public void onClick(DialogInterface d2, int i) {
                                    prefs.edit().putInt("prayer_method", i).apply();
                                    if (onChanged != null) onChanged.run();
                                    showSettings(a, prefs, dlgStyle, onChanged);
                                }
                            }).show();
                    } else if (w == 2) {
                        prefs.edit().putBoolean("prayer_hanafi", !hanafi).apply();
                        if (onChanged != null) onChanged.run();
                        showSettings(a, prefs, dlgStyle, onChanged);
                    } else if (w == 3) {
                        prefs.edit().putString("prayer_tz", "cairo".equals(tz) ? "device" : "cairo").apply();
                        if (onChanged != null) onChanged.run();
                        showSettings(a, prefs, dlgStyle, onChanged);
                    } else if (w == 4) {
                        new TB(a, dlgStyle).raw().setTitle(I18n.t("Prayer alert (opt-in)"))
                            .setItems(alertLabels, new DialogInterface.OnClickListener() {
                                public void onClick(DialogInterface d2, int i) {
                                    prefs.edit().putInt("prayer_alert", i).apply();
                                    showSettings(a, prefs, dlgStyle, onChanged);
                                }
                            }).show();
                    } else if (w == 5) {
                        final int[] vals = {0, 5, 10, 15};
                        String[] lbls = {I18n.t("At prayer time"), "5 min", "10 min", "15 min"};
                        new TB(a, dlgStyle).raw().setTitle(I18n.t("Pre-alert"))
                            .setItems(lbls, new DialogInterface.OnClickListener() {
                                public void onClick(DialogInterface d2, int i) {
                                    prefs.edit().putInt("prayer_pre_min", vals[i]).apply();
                                    showSettings(a, prefs, dlgStyle, onChanged);
                                }
                            }).show();
                    } else if (w == 6) {
                        prefs.edit().putString("companion_countdown", topOn ? "off" : "both").apply();
                        if (onChanged != null) onChanged.run();
                        showSettings(a, prefs, dlgStyle, onChanged);
                    } else if (w == 7) {
                        final int[] adj = {-2, -1, 0, 1, 2};
                        String[] lbls = {"-2", "-1", "0", "+1", "+2"};
                        new TB(a, dlgStyle).raw().setTitle(I18n.t("Hijri date offset"))
                            .setItems(lbls, new DialogInterface.OnClickListener() {
                                public void onClick(DialogInterface d2, int i) {
                                    prefs.edit().putInt("hijri_adj", adj[i]).apply();
                                    if (onChanged != null) onChanged.run();
                                    showSettings(a, prefs, dlgStyle, onChanged);
                                }
                            }).show();
                    }
                }
            })
            .setPositiveButton(I18n.t("OK"), null)
            .show();
    }
}
