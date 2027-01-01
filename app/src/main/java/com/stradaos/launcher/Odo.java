// Cherry-picked from MarouaneAI/CarLinkrOS (6512a89, b77f71b, GPL-3.0) with RTC elapsedRealtimeNanos jump fix.
package com.stradaos.launcher;

import android.content.Context;
import android.content.SharedPreferences;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;

/**
 * Background-capable odometer tracker backed by {@link OdoService}.
 * Counts once an odometer base (or any km reminder) is set, uses monotonic elapsedRealtimeNanos()
 * to avoid false spikes when head-unit RTC clocks jump on cold boot, and prefers OBD-II distance/ODO when live.
 */
final class Odo {
    private Odo() { }

    private static float pending;
    private static Location last;
    private static long savedAt;
    private static boolean running;
    static boolean demoCounts;
    static Runnable onChange;

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("launcher", 0); }

    static float km(SharedPreferences p) { return p.getFloat("odo_base_km", 0) + (p.getFloat("odo_gps_m", 0) + pending) / 1000f; }

    /** Start counting whenever an odometer base or km-based maintenance reminder is configured. */
    static boolean needed(SharedPreferences p) {
        if (p.contains("odo_base_km") || p.getBoolean("oil_on", false)) return true;
        try {
            org.json.JSONArray a = new org.json.JSONArray(p.getString("maint", "[]"));
            for (int i = 0; i < a.length(); i++) if (a.getJSONObject(i).optDouble("km", 0) > 0) return true;
        } catch (Throwable ignored) { }
        return false;
    }

    static boolean allowed(Context c) {
        return Build.VERSION.SDK_INT < 23
            || c.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    /** Called by {@link OdoService} to start listening for GPS fixes on the main looper. */
    static boolean listen(Context c) {
        if (running) return true;
        try {
            lm(c).requestLocationUpdates(LocationManager.GPS_PROVIDER, 2000, 10, listener(c.getApplicationContext()), android.os.Looper.getMainLooper());
            running = true;
        } catch (Throwable e) { Guard.log("odo: " + e); }
        last = null;
        return running;
    }

    static void unlisten(Context c) {
        try { if (gps != null) lm(c).removeUpdates(gps); } catch (Throwable ignored) { }
        running = false;
        last = null;
        flush(prefs(c));
    }

    private static LocationManager lm(Context c) { return (LocationManager) c.getSystemService(Context.LOCATION_SERVICE); }

    private static LocationListener gps;
    private static LocationListener listener(final Context app) {
        if (gps == null) gps = new LocationListener() {
            public void onLocationChanged(Location l) { try { step(app, l); } catch (Throwable ignored) { } }
            public void onStatusChanged(String p, int st, Bundle e) { }
            public void onProviderEnabled(String p) { }
            public void onProviderDisabled(String p) { }
        };
        return gps;
    }

    private static boolean validLoc(Location l) {
        if (l == null) return false;
        double la = l.getLatitude(), lo = l.getLongitude();
        return !Double.isNaN(la) && !Double.isNaN(lo) && Math.abs(la) <= 90 && Math.abs(lo) <= 180
            && (Math.abs(la) > 0.01 || Math.abs(lo) > 0.01);
    }

    static void step(Context c, Location l) {
        if (!validLoc(l)) return;
        SharedPreferences p = prefs(c);
        if (!needed(p)) return;
        if (obdDistOn(c)) { last = l; return; }
        if (l.hasAccuracy() && l.getAccuracy() > 40) return;
        if (last == null) { last = l; return; }
        float d = last.distanceTo(l);
        float dt = Math.max(1, secs(last, l));
        if (d < 20) return;
        if (d / dt > 70) { last = l; return; }
        last = l;
        add(p, d);
    }

    /** Monotonic elapsed seconds between fixes so RTC clock adjustments after boot never cause GPS-jump miscalculations. */
    private static float secs(Location a, Location b) {
        if (Build.VERSION.SDK_INT >= 17 && a.getElapsedRealtimeNanos() > 0 && b.getElapsedRealtimeNanos() > 0)
            return (b.getElapsedRealtimeNanos() - a.getElapsedRealtimeNanos()) / 1e9f;
        return (b.getTime() - a.getTime()) / 1000f;
    }

    private static void add(SharedPreferences p, float d) {
        pending += d;
        if (pending >= 100 || SystemClock.elapsedRealtime() - savedAt > 30000) flush(p);
    }

    static void flush(SharedPreferences p) {
        if (pending <= 0) return;
        p.edit().putFloat("odo_gps_m", p.getFloat("odo_gps_m", 0) + pending).apply();
        pending = 0;
        savedAt = SystemClock.elapsedRealtime();
        changed();
    }

    static void drop() { pending = 0; }
    static void forget() { last = null; }

    private static void changed() {
        Runnable r = onChange;
        if (r != null) try { r.run(); } catch (Throwable ignored) { }
    }

    private static boolean obdOn(SharedPreferences p) { return p.getBoolean("obd_on", false); }

    static boolean demoAddr(Context c) {
        SharedPreferences p = prefs(c);
        return "demo".equals(p.getString("obd_addr", "demo")) && !demoCounts
            && !(c.getPackageName().endsWith(".debug") && p.getBoolean("obd_speed_demo", false));
    }

    static boolean obdDistOn(Context c) {
        return obdOn(prefs(c)) && Obd.status == Obd.LIVE && Obd.SPEED.has()
            && SystemClock.elapsedRealtime() - Obd.SPEED.at <= Obd.DIST_GAP_MS && !demoAddr(c);
    }

    static boolean fromCar(Context c) {
        return obdOn(prefs(c)) && Obd.ODO.has() && Obd.ODO.value > 0
            && SystemClock.elapsedRealtime() - Obd.ODO.at < 120000 && !demoAddr(c);
    }

    static void obd(Context c) {
        double m = Obd.takeDistance();
        SharedPreferences p = prefs(c);
        if (!obdOn(p) || demoAddr(c)) return;
        if (fromCar(c)) {
            float km = Obd.ODO.value;
            if (Math.abs(km - p.getFloat("odo_base_km", -1)) >= 0.1f || p.getFloat("odo_gps_m", 0) != 0 || pending != 0) {
                pending = 0;
                p.edit().putFloat("odo_base_km", km).putFloat("odo_gps_m", 0).apply();
                changed();
            }
            return;
        }
        if (m > 0 && needed(p)) add(p, (float) m);
    }
}
