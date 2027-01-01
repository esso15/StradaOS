/*
 * StradaOS PX5 Custom Build — Music Card Enhancements (Album Art Pipeline, Dynamic Tint,
 * Source Switcher Dropdown, Inline Playlist Queue Drawer, Favorites, Local Library Dialog).
 * Pure Java, zero third-party dependencies (no AndroidX Palette), GPL-3.0.
 */
package com.stradaos.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Notification;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.media.MediaMetadataRetriever;
import android.media.session.MediaSession;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MenuItem;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Isolated music UI & album art helpers so Main.java edits stay minimal and clean.
 */
final class MusicUi {
    private MusicUi() { }

    static final int MAX_ART_PX = 288;

    /** Small LRU cache for decoded local/URI album art (PX5 RAM-safe). */
    private static final LinkedHashMap<String, Bitmap> ART_CACHE = new LinkedHashMap<String, Bitmap>(8, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Bitmap> eldest) {
            return size() > 8;
        }
    };

    static String favKey(String title, String artist) {
        String t = title != null ? title.trim().toLowerCase(Locale.ROOT) : "";
        String a = artist != null ? artist.trim().toLowerCase(Locale.ROOT) : "";
        if (t.length() == 0) return "";
        return t + "|" + a;
    }

    /** Safely downsamples a bitmap to fit within maxPx x maxPx without wasting PX5 RAM. */
    static Bitmap downsample(Bitmap src, int maxPx) {
        if (src == null || src.isRecycled()) return null;
        int w = src.getWidth(), h = src.getHeight();
        if (w <= 0 || h <= 0) return null;
        if (w <= maxPx && h <= maxPx) return src;
        float sc = Math.min((float) maxPx / w, (float) maxPx / h);
        int nw = Math.max(1, Math.round(w * sc));
        int nh = Math.max(1, Math.round(h * sc));
        try {
            return Bitmap.createScaledBitmap(src, nw, nh, true);
        } catch (Throwable e) {
            return src;
        }
    }

    /**
     * Safely decodes a local content:// or file:// artwork URI (skips remote http/https URIs
     * so we never block offline head units).
     */
    static Bitmap decodeLocalUri(Context c, String uriStr, int maxPx) {
        if (c == null || uriStr == null || uriStr.trim().length() == 0) return null;
        String u = uriStr.trim();
        String low = u.toLowerCase(Locale.US);
        if (low.startsWith("http://") || low.startsWith("https://")) return null;
        synchronized (ART_CACHE) {
            Bitmap cached = ART_CACHE.get(u);
            if (cached != null && !cached.isRecycled()) return cached;
        }
        Bitmap bmp = null;
        try {
            Uri uri = u.startsWith("/") ? Uri.fromFile(new File(u)) : Uri.parse(u);
            ContentResolver cr = c.getContentResolver();
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            InputStream in1 = cr.openInputStream(uri);
            if (in1 != null) {
                try { BitmapFactory.decodeStream(in1, null, opts); } finally { try { in1.close(); } catch (Throwable ignored) { } }
            }
            if (opts.outWidth > 0 && opts.outHeight > 0) {
                int sample = 1;
                while (opts.outWidth / sample > maxPx * 2 || opts.outHeight / sample > maxPx * 2) sample *= 2;
                BitmapFactory.Options dec = new BitmapFactory.Options();
                dec.inSampleSize = sample;
                dec.inPreferredConfig = Bitmap.Config.RGB_565;
                InputStream in2 = cr.openInputStream(uri);
                if (in2 != null) {
                    try { bmp = downsample(BitmapFactory.decodeStream(in2, null, dec), maxPx); }
                    finally { try { in2.close(); } catch (Throwable ignored) { } }
                }
            }
        } catch (Throwable ignored) { }
        if (bmp != null) {
            synchronized (ART_CACHE) { ART_CACHE.put(u, bmp); }
        }
        return bmp;
    }

    /** Extracts a downsampled artwork bitmap from a media Notification (EXTRA_PICTURE / EXTRA_LARGE_ICON / getLargeIcon). */
    static Bitmap extractNotificationArt(Context c, Notification n, int maxPx) {
        if (n == null) return null;
        try {
            Bundle ex = n.extras;
            if (ex != null) {
                Object pic = ex.get(Notification.EXTRA_PICTURE);
                if (pic instanceof Bitmap) return downsample((Bitmap) pic, maxPx);
                Object big = ex.get("android.largeIcon.big");
                Bitmap b = iconOrBitmap(c, big, maxPx);
                if (b != null) return b;
                Object li = ex.get(Notification.EXTRA_LARGE_ICON);
                b = iconOrBitmap(c, li, maxPx);
                if (b != null) return b;
            }
            if (Build.VERSION.SDK_INT >= 23 && n.getLargeIcon() != null) {
                Bitmap b = iconOrBitmap(c, n.getLargeIcon(), maxPx);
                if (b != null) return b;
            }
            if (n.largeIcon != null) return downsample(n.largeIcon, maxPx);
        } catch (Throwable ignored) { }
        return null;
    }

    private static Bitmap iconOrBitmap(Context c, Object obj, int maxPx) {
        if (obj == null) return null;
        if (obj instanceof Bitmap) return downsample((Bitmap) obj, maxPx);
        if (Build.VERSION.SDK_INT >= 23 && obj instanceof Icon && c != null) {
            try {
                Drawable d = ((Icon) obj).loadDrawable(c);
                if (d instanceof BitmapDrawable && ((BitmapDrawable) d).getBitmap() != null) {
                    return downsample(((BitmapDrawable) d).getBitmap(), maxPx);
                }
            } catch (Throwable ignored) { }
        }
        return null;
    }

    /** Loads album art for a local audio track via MediaStore albumart URI or embedded ID3 APIC tag. */
    static Bitmap loadSongArt(Context c, long albumId, String dataPath, int maxPx) {
        if (c == null) return null;
        if (albumId > 0) {
            Uri albUri = ContentUris.withAppendedId(Uri.parse("content://media/external/audio/albumart"), albumId);
            Bitmap b = decodeLocalUri(c, albUri.toString(), maxPx);
            if (b != null) return b;
        }
        if (dataPath != null && dataPath.length() > 0) {
            String key = "id3:" + dataPath;
            synchronized (ART_CACHE) {
                Bitmap cached = ART_CACHE.get(key);
                if (cached != null && !cached.isRecycled()) return cached;
            }
            MediaMetadataRetriever mmr = null;
            try {
                mmr = new MediaMetadataRetriever();
                mmr.setDataSource(dataPath);
                byte[] raw = mmr.getEmbeddedPicture();
                if (raw != null && raw.length > 0) {
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inJustDecodeBounds = true;
                    BitmapFactory.decodeByteArray(raw, 0, raw.length, o);
                    int sample = 1;
                    while (o.outWidth / sample > maxPx * 2 || o.outHeight / sample > maxPx * 2) sample *= 2;
                    BitmapFactory.Options dec = new BitmapFactory.Options();
                    dec.inSampleSize = sample;
                    dec.inPreferredConfig = Bitmap.Config.RGB_565;
                    Bitmap bmp = downsample(BitmapFactory.decodeByteArray(raw, 0, raw.length, dec), maxPx);
                    if (bmp != null) {
                        synchronized (ART_CACHE) { ART_CACHE.put(key, bmp); }
                        return bmp;
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (mmr != null) try { mmr.release(); } catch (Throwable ignored) { }
            }
        }
        return null;
    }

    /**
     * Fallback lookup in local MediaStore for third-party local players (e.g. VIVID) that publish
     * title/artist via MediaSession without attaching the album art Bitmap or URI.
     * Call ONLY from a background thread.
     */
    static Bitmap lookupLocalTrackArt(Context c, String title, String artist, int maxPx) {
        if (c == null || title == null || title.trim().length() == 0) return null;
        String t = title.trim();
        String cacheKey = "ms_lookup:" + favKey(t, artist);
        synchronized (ART_CACHE) {
            if (ART_CACHE.containsKey(cacheKey)) return ART_CACHE.get(cacheKey);
        }
        Cursor cur = null;
        Bitmap found = null;
        try {
            ContentResolver cr = c.getContentResolver();
            String[] cols = {MediaStore.Audio.Media.ALBUM_ID, MediaStore.Audio.Media.DATA, MediaStore.Audio.Media.ARTIST};
            cur = cr.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cols,
                MediaStore.Audio.Media.TITLE + "=? COLLATE NOCASE", new String[]{t}, null);
            if (cur != null) {
                long bestAlbId = -1;
                String bestPath = null;
                while (cur.moveToNext()) {
                    long albId = cur.getLong(0);
                    String path = cur.getString(1);
                    String art = cur.getString(2);
                    if (bestPath == null) { bestAlbId = albId; bestPath = path; }
                    if (artist != null && art != null && art.toLowerCase(Locale.ROOT).contains(artist.trim().toLowerCase(Locale.ROOT))) {
                        bestAlbId = albId;
                        bestPath = path;
                        break;
                    }
                }
                if (bestAlbId > 0 || bestPath != null) {
                    found = loadSongArt(c, bestAlbId, bestPath, maxPx);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (cur != null) try { cur.close(); } catch (Throwable ignored) { }
        }
        if (found != null) {
            synchronized (ART_CACHE) { ART_CACHE.put(cacheKey, found); }
        }
        return found;
    }

    /**
     * Lightweight dominant/average color sampler (no AndroidX Palette dependency).
     * Samples a 12x12 grid, weighting more colorful pixels higher for a Vivid-style subtle card tint.
     */
    static int extractTintColor(Bitmap bmp) {
        if (bmp == null || bmp.isRecycled()) return 0;
        int w = bmp.getWidth(), h = bmp.getHeight();
        if (w <= 0 || h <= 0) return 0;
        int stepX = Math.max(1, w / 12), stepY = Math.max(1, h / 12);
        long rSum = 0, gSum = 0, bSum = 0, wSum = 0;
        for (int y = stepY / 2; y < h; y += stepY) {
            for (int x = stepX / 2; x < w; x += stepX) {
                int px = bmp.getPixel(x, y);
                int r = Color.red(px), g = Color.green(px), b = Color.blue(px);
                int max = Math.max(r, Math.max(g, b));
                int min = Math.min(r, Math.min(g, b));
                int sat = max - min;
                // Ignore near-black / pure-white borders slightly while keeping colorful regions prominent
                int weight = (max < 20 || min > 240) ? 1 : (2 + sat / 16);
                rSum += (long) r * weight;
                gSum += (long) g * weight;
                bSum += (long) b * weight;
                wSum += weight;
            }
        }
        if (wSum <= 0) return 0;
        int r = (int) (rSum / wSum), g = (int) (gSum / wSum), b = (int) (bSum / wSum);
        return Color.rgb(r, g, b);
    }

    /** Applies a subtle Vivid-inspired top-to-bottom album-art gradient tint onto a background overlay view. */
    static void applyCardTint(View tintView, Bitmap art, boolean light, float radiusPx) {
        if (tintView == null) return;
        int col = extractTintColor(art);
        if (col == 0) {
            tintView.setBackground(null);
            tintView.setVisibility(View.GONE);
            return;
        }
        int topAlpha = light ? 0x26 : 0x42;
        int midAlpha = light ? 0x10 : 0x1A;
        int cTop = (topAlpha << 24) | (col & 0x00FFFFFF);
        int cMid = (midAlpha << 24) | (col & 0x00FFFFFF);
        GradientDrawable gd = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{cTop, cMid, 0x00000000});
        gd.setCornerRadius(radiusPx);
        tintView.setBackground(gd);
        tintView.setVisibility(View.VISIBLE);
    }

    /** Opens the top-right Source Switcher popup menu (Local Music / FM Radio / Bluetooth Music / Local Library). */
    static void showSourceMenu(final Activity a, View anchor, final Runnable onLocalApp,
                               final Runnable onLocalLibrary, final Runnable onRadio, final Runnable onBtMusic) {
        if (a == null || anchor == null) return;
        PopupMenu pm = new PopupMenu(a, anchor);
        pm.getMenu().add(0, 1, 0, I18n.t("Música local (biblioteca)"));
        pm.getMenu().add(0, 2, 1, I18n.t("App de música"));
        pm.getMenu().add(0, 3, 2, I18n.t("Radio FM"));
        pm.getMenu().add(0, 4, 3, I18n.t("Música Bluetooth"));
        pm.setOnMenuItemClickListener(new PopupMenu.OnMenuItemClickListener() {
            public boolean onMenuItemClick(MenuItem item) {
                int id = item.getItemId();
                if (id == 1 && onLocalLibrary != null) onLocalLibrary.run();
                else if (id == 2 && onLocalApp != null) onLocalApp.run();
                else if (id == 3 && onRadio != null) onRadio.run();
                else if (id == 4 && onBtMusic != null) onBtMusic.run();
                return true;
            }
        });
        pm.show();
    }

    /**
     * Populates the inline Playlist Queue drawer overlaid on the music card.
     * Shows live MediaController.getQueue() when available, or LocalMusic's queue, or a clean
     * fallback trigger to StradaOS's Local Library & Favorites.
     */
    static void populateQueueDrawer(final Activity a, final FrameLayout drawer, final float s,
                                    final MediaWatcher watcher, final LocalMusic local,
                                    final String curTitle, final Runnable onOpenLibrary, final Runnable onClose) {
        if (drawer == null || a == null) return;
        drawer.removeAllViews();
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Main.LIGHT ? 0xF5FFFFFF : 0xF21A1B1F);
        bg.setCornerRadius(16 * s);
        drawer.setBackground(bg);

        LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (12 * s);
        root.setPadding(pad, (int) (10 * s), pad, (int) (10 * s));
        drawer.addView(root, new FrameLayout.LayoutParams(-1, -1));

        // Header
        LinearLayout hdr = new LinearLayout(a);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        TextView titleTv = makeTv(a, I18n.t("Lista de reproducción"), 13.5f, Main.TEXT, true);
        hdr.addView(titleTv, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView libBtn = makeTv(a, I18n.t("Biblioteca"), 11.5f, Main.RED, true);
        libBtn.setPadding((int) (8 * s), (int) (4 * s), (int) (8 * s), (int) (4 * s));
        libBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { if (onClose != null) onClose.run(); if (onOpenLibrary != null) onOpenLibrary.run(); }
        });
        hdr.addView(libBtn);
        TextView closeBtn = makeTv(a, "✕", 14, Main.MUTED, true);
        closeBtn.setPadding((int) (8 * s), (int) (4 * s), (int) (4 * s), (int) (4 * s));
        closeBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { if (onClose != null) onClose.run(); }
        });
        hdr.addView(closeBtn);
        root.addView(hdr, new LinearLayout.LayoutParams(-1, -2));

        ScrollView sc = new ScrollView(a);
        LinearLayout list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, (int) (6 * s), 0, 0);
        sc.addView(list);
        root.addView(sc, new LinearLayout.LayoutParams(-1, 0, 1f));

        // 1) Built-in LocalMusic queue when active
        if (local != null && local.isActive()) {
            List<LocalMusic.Song> lq = local.getQueue();
            int activeIdx = local.getQueueIndex();
            for (int i = 0; i < lq.size() && i < 120; i++) {
                final int idx = i;
                LocalMusic.Song song = lq.get(i);
                boolean cur = (i == activeIdx);
                addQueueRow(a, list, s, (i + 1) + ". " + song.title, song.artist, cur, new Runnable() {
                    public void run() { local.playIndex(idx); if (onClose != null) onClose.run(); }
                });
            }
            return;
        }

        // 2) External MediaController live queue (when player exposes MediaSession.QueueItem list)
        List<MediaSession.QueueItem> mq = watcher != null ? watcher.getQueue() : null;
        if (mq != null && !mq.isEmpty()) {
            for (int i = 0; i < mq.size() && i < 120; i++) {
                final MediaSession.QueueItem qi = mq.get(i);
                if (qi == null || qi.getDescription() == null) continue;
                CharSequence tcs = qi.getDescription().getTitle();
                CharSequence scs = qi.getDescription().getSubtitle();
                String qt = tcs != null ? tcs.toString() : ("#" + (i + 1));
                String qs = scs != null ? scs.toString() : "";
                boolean cur = curTitle != null && curTitle.equalsIgnoreCase(qt);
                addQueueRow(a, list, s, qt, qs, cur, new Runnable() {
                    public void run() {
                        if (watcher != null) watcher.skipToQueueItem(qi.getQueueId());
                        if (onClose != null) onClose.run();
                    }
                });
            }
            return;
        }

        // 3) Graceful fallback when external player hides its private queue
        TextView empty = makeTv(a, I18n.t("El reproductor externo no comparte su lista. Puedes usar la biblioteca local de StradaOS."), 12, Main.MUTED, false);
        empty.setSingleLine(false);
        empty.setPadding((int) (4 * s), (int) (14 * s), (int) (4 * s), (int) (14 * s));
        list.addView(empty);

        TextView openBtn = makeTv(a, I18n.t("Abrir biblioteca local"), 12.5f, Color.WHITE, true);
        openBtn.setGravity(Gravity.CENTER);
        openBtn.setBackground(pillBg(Main.RED, 12 * s));
        openBtn.setPadding((int) (14 * s), (int) (10 * s), (int) (14 * s), (int) (10 * s));
        openBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { if (onClose != null) onClose.run(); if (onOpenLibrary != null) onOpenLibrary.run(); }
        });
        list.addView(openBtn);
    }

    private static void addQueueRow(Context c, LinearLayout parent, float s, String title, String sub,
                                    boolean active, final Runnable onTap) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.VERTICAL);
        r.setBackground(pillBg(active ? (Main.LIGHT ? 0x1E000000 : 0x26FFFFFF) : 0x00000000, 8 * s));
        r.setPadding((int) (8 * s), (int) (7 * s), (int) (8 * s), (int) (7 * s));
        TextView t1 = makeTv(c, title, 12.5f, active ? Main.RED : Main.TEXT, active);
        r.addView(t1);
        if (sub != null && sub.length() > 0) {
            TextView t2 = makeTv(c, sub, 10.5f, Main.MUTED, false);
            r.addView(t2);
        }
        r.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { if (onTap != null) onTap.run(); } });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = (int) (3 * s);
        parent.addView(r, lp);
    }

    /** 1024x600 Local Music Library Dialog (Tracks / Folders / Favorites). */
    static void showLibraryDialog(final Activity a, final LocalMusic local, final SharedPreferences prefs,
                                  final float s, final float uiScale, final int dlgStyle) {
        if (a == null || local == null) return;
        final LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (14 * s);
        root.setPadding(pad, (int) (8 * s), pad, (int) (8 * s));

        // 3 Tabs: Tracks | Folders | Favorites
        final int[] tab = {0};
        final String[] selFolder = {null};
        LinearLayout tabBar = new LinearLayout(a);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        final TextView[] tabBtns = new TextView[3];
        String[] tabNames = {I18n.t("Canciones"), I18n.t("Carpetas"), I18n.t("Favoritos")};
        final LinearLayout body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        final AlertDialog[] dlgRef = new AlertDialog[1];

        final Runnable[] render = new Runnable[1];
        render[0] = new Runnable() {
            public void run() {
                for (int i = 0; i < 3; i++) {
                    boolean on = (i == tab[0]);
                    tabBtns[i].setBackground(pillBg(on ? Main.RED : Main.INNER, 10 * s));
                    tabBtns[i].setTextColor(on ? Color.WHITE : Main.TEXT);
                }
                body.removeAllViews();
                List<LocalMusic.Song> all = local.getLibrary();
                if (all.isEmpty()) {
                    TextView msg = makeTv(a, I18n.t("No se encontraron archivos de audio locales (verifica el permiso de almacenamiento)."), 12.5f, Main.MUTED, false);
                    msg.setSingleLine(false);
                    msg.setPadding((int) (6 * s), (int) (16 * s), (int) (6 * s), (int) (16 * s));
                    body.addView(msg);
                    return;
                }
                if (tab[0] == 1 && selFolder[0] == null) {
                    Map<String, List<LocalMusic.Song>> folders = local.getFolders();
                    for (final Map.Entry<String, List<LocalMusic.Song>> e : folders.entrySet()) {
                        addQueueRow(a, body, s, "📁  " + e.getKey(), e.getValue().size() + " " + I18n.t("pistas"), false, new Runnable() {
                            public void run() { selFolder[0] = e.getKey(); render[0].run(); }
                        });
                    }
                    return;
                }
                final List<LocalMusic.Song> list;
                if (tab[0] == 1 && selFolder[0] != null) {
                    TextView back = makeTv(a, "←  " + selFolder[0], 12.5f, Main.RED, true);
                    back.setPadding((int) (6 * s), (int) (6 * s), (int) (6 * s), (int) (8 * s));
                    back.setOnClickListener(new View.OnClickListener() {
                        public void onClick(View v) { selFolder[0] = null; render[0].run(); }
                    });
                    body.addView(back);
                    List<LocalMusic.Song> fl = local.getFolders().get(selFolder[0]);
                    list = fl != null ? fl : new ArrayList<LocalMusic.Song>();
                } else if (tab[0] == 2) {
                    Set<String> favs = LocalMusic.loadFavorites(prefs);
                    list = new ArrayList<LocalMusic.Song>();
                    for (int i = 0; i < all.size(); i++) {
                        if (favs.contains(all.get(i).favKey())) list.add(all.get(i));
                    }
                    if (list.isEmpty()) {
                        TextView msg = makeTv(a, I18n.t("Aún no tienes favoritos. Toca ♡ en una canción."), 12.5f, Main.MUTED, false);
                        msg.setSingleLine(false);
                        msg.setPadding((int) (6 * s), (int) (16 * s), (int) (6 * s), (int) (16 * s));
                        body.addView(msg);
                        return;
                    }
                } else {
                    list = all;
                }

                LocalMusic.Song curSong = local.currentSong();
                for (int i = 0; i < list.size() && i < 200; i++) {
                    final int idx = i;
                    final LocalMusic.Song sg = list.get(i);
                    boolean cur = curSong != null && curSong.id == sg.id && local.isActive();
                    LinearLayout row = new LinearLayout(a);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setBackground(pillBg(cur ? (Main.LIGHT ? 0x1E000000 : 0x26FFFFFF) : 0x00000000, 8 * s));
                    row.setPadding((int) (8 * s), (int) (7 * s), (int) (8 * s), (int) (7 * s));

                    LinearLayout col = new LinearLayout(a);
                    col.setOrientation(LinearLayout.VERTICAL);
                    col.addView(makeTv(a, sg.title, 13, cur ? Main.RED : Main.TEXT, cur));
                    String sub = sg.artist.length() > 0 ? sg.artist : sg.folder;
                    if (sub.length() > 0) col.addView(makeTv(a, sub, 11, Main.MUTED, false));
                    row.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));

                    final boolean fav = LocalMusic.isFavorite(prefs, sg.title, sg.artist);
                    final TextView favTv = makeTv(a, fav ? "♥" : "♡", 16, fav ? Main.RED : Main.MUTED, true);
                    favTv.setPadding((int) (12 * s), (int) (4 * s), (int) (6 * s), (int) (4 * s));
                    favTv.setOnClickListener(new View.OnClickListener() {
                        public void onClick(View v) {
                            boolean nowF = LocalMusic.toggleFavorite(prefs, sg.title, sg.artist);
                            favTv.setText(nowF ? "♥" : "♡");
                            favTv.setTextColor(nowF ? Main.RED : Main.MUTED);
                            if (tab[0] == 2) render[0].run();
                        }
                    });
                    row.addView(favTv);

                    row.setOnClickListener(new View.OnClickListener() {
                        public void onClick(View v) {
                            local.playQueue(list, idx);
                            if (dlgRef[0] != null) try { dlgRef[0].dismiss(); } catch (Throwable ignored) { }
                        }
                    });
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
                    rlp.bottomMargin = (int) (3 * s);
                    body.addView(row, rlp);
                }
            }
        };

        for (int i = 0; i < 3; i++) {
            final int ti = i;
            TextView tb = makeTv(a, tabNames[i], 12.5f, Main.TEXT, true);
            tb.setGravity(Gravity.CENTER);
            tb.setPadding((int) (10 * s), (int) (8 * s), (int) (10 * s), (int) (8 * s));
            tb.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { tab[0] = ti; selFolder[0] = null; render[0].run(); }
            });
            tabBtns[i] = tb;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (i < 2) lp.rightMargin = (int) (6 * s);
            tabBar.addView(tb, lp);
        }
        root.addView(tabBar, new LinearLayout.LayoutParams(-1, -2));

        ScrollView sc = new ScrollView(a);
        sc.setPadding(0, (int) (8 * s), 0, 0);
        sc.addView(body);
        root.addView(sc, new LinearLayout.LayoutParams(-1, (int) (330 * s)));

        TextView loading = makeTv(a, I18n.t("Cargando…"), 12.5f, Main.MUTED, false);
        loading.setPadding((int) (6 * s), (int) (16 * s), (int) (6 * s), (int) (16 * s));
        body.addView(loading);

        AlertDialog dlg = new AlertDialog.Builder(a, dlgStyle)
            .setTitle(I18n.t("Biblioteca local"))
            .setView(root)
            .setNegativeButton(I18n.t("Cerrar"), null)
            .setNeutralButton(I18n.t("Actualizar"), null)
            .show();
        dlgRef[0] = dlg;
        try {
            if (dlg.getWindow() != null) {
                int maxW = (int) (640 * s * Math.max(0.8f, Math.min(1.25f, uiScale)));
                int screenW = a.getResources().getDisplayMetrics().widthPixels;
                dlg.getWindow().setLayout(Math.min(maxW, (int) (screenW * 0.88f)), -2);
            }
            View nb = dlg.getButton(AlertDialog.BUTTON_NEUTRAL);
            if (nb != null) nb.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    Toast.makeText(a, I18n.t("Escaneando…"), Toast.LENGTH_SHORT).show();
                    local.scanAsync(true, render[0]);
                }
            });
        } catch (Throwable ignored) { }

        local.scanAsync(false, render[0]);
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
