// Cherry-picked from MarouaneAI/CarLinkrOS (6512a89, 14b4a55, GPL-3.0), debranded for StradaOS.
package com.stradaos.launcher;

import android.app.Notification;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

/**
 * Foreground location service that keeps {@link Odo} counting distance while other apps (Waze, Maps, CarPlay) are in front.
 * Shuts down cleanly if odometer tracking is not needed or if location permission is denied.
 */
public class OdoService extends Service implements Obd.Listener {
    private static final int ID = 7313;
    private static boolean on;
    private static long failedAt = -60000;

    static void sync(Context c) { sync(c, false); }

    static void renew(Context c) { sync(c, true); }

    private static void sync(Context c, boolean visible) {
        boolean want = Odo.needed(Odo.prefs(c)) && Odo.allowed(c);
        if ((want == on && !(want && visible)) || (want && android.os.SystemClock.elapsedRealtime() - failedAt < 60000)) return;
        try {
            Intent i = new Intent(c, OdoService.class);
            if (!want) c.stopService(i);
            else if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Throwable e) { Guard.log("odo-service: " + e); }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        I18n.init(this, Odo.prefs(this));
        startForeground(ID, note());
        if (!Odo.needed(Odo.prefs(this)) || !Odo.allowed(this) || !Odo.listen(this)) {
            failedAt = android.os.SystemClock.elapsedRealtime();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        on = true;
        Obd.addListener(this);
        return START_STICKY;
    }

    @Override public void onDestroy() {
        on = false;
        Obd.removeListener(this);
        Odo.unlisten(this);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onObd() { try { Odo.obd(this); } catch (Throwable ignored) { } }

    @SuppressWarnings("deprecation")
    private Notification note() {
        String title = I18n.t("Kilometraje"), text = I18n.t("StradaOS cuenta los kilómetros que recorres");
        if (Build.VERSION.SDK_INT >= 26) return FgNote.build(this, "odo", title, title, text);
        return new Notification.Builder(this).setSmallIcon(R.drawable.ic_launcher).setContentTitle(title)
            .setContentText(text).setOngoing(true).setPriority(Notification.PRIORITY_MIN).build();
    }
}
