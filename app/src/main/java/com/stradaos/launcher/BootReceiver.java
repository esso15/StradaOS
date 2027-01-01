package com.stradaos.launcher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** «Abrir StradaOS al encender»: para pantallas que siempre arrancan en su menú de fábrica (funciona en Android 4 a 9). */
public class BootReceiver extends BroadcastReceiver {
    /** Set once the launcher has opened another app (e.g. CarPlay/nav); prevents delayed BOOT_COMPLETED from stealing focus. */
    static volatile boolean appOpened;

    @Override public void onReceive(Context c, Intent i) {
        OdoService.sync(c);
        if (!c.getSharedPreferences("launcher", 0).getBoolean("boot_open", false)) return;
        if (appOpened && i != null && Intent.ACTION_BOOT_COMPLETED.equals(i.getAction())) return;
        try {
            c.startActivity(new Intent(c, Main.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
        } catch (Throwable ignored) { }
    }
}
