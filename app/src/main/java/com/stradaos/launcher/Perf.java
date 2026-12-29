// Cherry-picked from MarouaneAI/CarLinkrOS (229fa39, GPL-3.0) — startup & FrameMetrics diagnostics.
package com.stradaos.launcher;

import android.annotation.TargetApi;
import android.app.Activity;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.view.FrameMetrics;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.Window;

/**
 * Startup-time and FrameMetrics diagnostic helper. Measures time to first home-screen draw and late frame ratio.
 * Stops automatically after MAX frames and resets whenever the home screen rebuilds (e.g. theme change).
 */
final class Perf {
    private static final int MAX = 3000, MIN = 60;
    private static final long SKIP = 5000;   // initial layout/build frames do not count as jank

    private static long t0;
    static long startMs = -1;
    static volatile int frames, late;
    private static Object meter;   // Meter, API 24+ only

    private Perf() { }

    static void begin() { t0 = SystemClock.elapsedRealtime(); startMs = -1; }

    /** Call once the home screen view tree is built: locks in startup time on the first pre-draw frame. */
    static void built(final Activity a, final View root) {
        if (startMs < 0 && t0 > 0) {
            root.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
                public boolean onPreDraw() {
                    root.getViewTreeObserver().removeOnPreDrawListener(this);
                    if (startMs < 0) startMs = SystemClock.elapsedRealtime() - t0;
                    return true;
                }
            });
        }
        if (Build.VERSION.SDK_INT < 24) return;
        try { stop(); frames = late = 0; meter = Meter.start(a); } catch (Throwable ignored) { }
    }

    static void stop() {
        if (Build.VERSION.SDK_INT < 24 || meter == null) return;
        try { ((Meter) meter).end(); } catch (Throwable ignored) { }
        meter = null;
    }

    static boolean known() { return frames >= MIN; }
    /** Late frames in tenths of a percent. */
    static int lateTenths() { int n = frames; return n == 0 ? 0 : Math.round(late * 1000f / n); }

    @TargetApi(24)
    private static final class Meter implements Window.OnFrameMetricsAvailableListener {
        private Window w;
        private HandlerThread t;
        private final Handler ui = new Handler();
        private final long from = SystemClock.elapsedRealtime() + SKIP;
        private long limitNs;
        private volatile boolean done;

        static Meter start(Activity a) {
            Meter m = new Meter();
            float hz = a.getWindowManager().getDefaultDisplay().getRefreshRate();
            m.limitNs = (long) (2e9 / (hz < 20 ? 60 : hz));   // >2 frame intervals = visibly late
            m.w = a.getWindow();
            m.t = new HandlerThread("perf", android.os.Process.THREAD_PRIORITY_BACKGROUND);
            m.t.start();
            m.w.addOnFrameMetricsAvailableListener(m, new Handler(m.t.getLooper()));
            return m;
        }

        @Override public void onFrameMetricsAvailable(Window win, FrameMetrics f, int dropped) {
            if (done || SystemClock.elapsedRealtime() < from) return;
            if (f.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1) return;
            frames++;
            if (f.getMetric(FrameMetrics.TOTAL_DURATION) > limitNs) late++;
            if (frames >= MAX) {
                done = true;
                ui.post(new Runnable() { public void run() { end(); } });
            }
        }

        void end() {
            done = true;
            if (w != null) try { w.removeOnFrameMetricsAvailableListener(this); } catch (Throwable ignored) { }
            w = null;
            if (t != null) t.quit();
            t = null;
        }
    }
}
