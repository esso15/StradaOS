/*
 * StradaOS PX5 Custom Build — Built-in Opt-In Local Audio Player (MediaStore + MediaPlayer).
 * Pure Java, zero third-party dependencies, GPL-3.0.
 *
 * Provides read-only MediaStore folder/track browsing, SharedPreferences favorites, embedded/MediaStore
 * album art extraction, and direct in-launcher playback with proper AudioFocus handling.
 */
package com.stradaos.launcher;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;

import org.json.JSONArray;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Lightweight local audio player & MediaStore library browser for PX5 head units.
 */
final class LocalMusic {

    static final String ORIGIN = "local";
    private static final String PREF_FAVS = "local_music_favs_v1";

    static final class Song {
        final long id;
        final long albumId;
        final String title;
        final String artist;
        final String album;
        final String folder;
        final String dataPath;
        final long durationMs;

        Song(long id, long albumId, String title, String artist, String album, String folder, String dataPath, long durationMs) {
            this.id = id;
            this.albumId = albumId;
            this.title = title != null && title.trim().length() > 0 ? title.trim() : "Unknown";
            this.artist = artist != null && !"<unknown>".equalsIgnoreCase(artist.trim()) ? artist.trim() : "";
            this.album = album != null && !"<unknown>".equalsIgnoreCase(album.trim()) ? album.trim() : "";
            this.folder = folder != null ? folder : "";
            this.dataPath = dataPath != null ? dataPath : "";
            this.durationMs = durationMs;
        }

        Uri contentUri() {
            return ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id);
        }

        String favKey() {
            return MusicUi.favKey(title, artist);
        }
    }

    private final Context ctx;
    private final SharedPreferences prefs;
    private final NowPlaying.Listener listener;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final AudioManager audioMgr;

    private MediaPlayer mp;
    private final List<Song> library = new ArrayList<Song>();
    private final List<Song> queue = new ArrayList<Song>();
    private int queueIdx = -1;
    private boolean scanning;
    private boolean scanned;
    private boolean hasFocus;
    private boolean active;

    private final AudioManager.OnAudioFocusChangeListener focusListener = new AudioManager.OnAudioFocusChangeListener() {
        public void onAudioFocusChange(int change) {
            if (mp == null) return;
            if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                try { if (mp.isPlaying()) { mp.pause(); emitCurrent(); } } catch (Throwable ignored) { }
                if (change == AudioManager.AUDIOFOCUS_LOSS) hasFocus = false;
            } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
                try { mp.setVolume(0.25f, 0.25f); } catch (Throwable ignored) { }
            } else if (change == AudioManager.AUDIOFOCUS_GAIN) {
                try { mp.setVolume(1f, 1f); } catch (Throwable ignored) { }
            }
        }
    };

    LocalMusic(Context c, SharedPreferences prefs, NowPlaying.Listener listener) {
        this.ctx = c.getApplicationContext();
        this.prefs = prefs;
        this.listener = listener;
        this.audioMgr = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
    }

    boolean isActive() { return active && queueIdx >= 0 && queueIdx < queue.size(); }

    boolean isPlaying() {
        try { return mp != null && mp.isPlaying(); } catch (Throwable e) { return false; }
    }

    List<Song> getLibrary() { synchronized (library) { return new ArrayList<Song>(library); } }

    List<Song> getQueue() { synchronized (queue) { return new ArrayList<Song>(queue); } }

    int getQueueIndex() { return queueIdx; }

    Song currentSong() {
        synchronized (queue) {
            return queueIdx >= 0 && queueIdx < queue.size() ? queue.get(queueIdx) : null;
        }
    }

    /** Groups library tracks by parent folder name. */
    Map<String, List<Song>> getFolders() {
        Map<String, List<Song>> map = new LinkedHashMap<String, List<Song>>();
        List<Song> all = getLibrary();
        for (int i = 0; i < all.size(); i++) {
            Song s = all.get(i);
            String f = s.folder.length() > 0 ? s.folder : "Music";
            List<Song> list = map.get(f);
            if (list == null) { list = new ArrayList<Song>(); map.put(f, list); }
            list.add(s);
        }
        return map;
    }

    /** Scans MediaStore.Audio.Media asynchronously (read-only). */
    void scanAsync(final boolean force, final Runnable onDone) {
        if (scanned && !force) {
            if (onDone != null) ui.post(onDone);
            return;
        }
        if (scanning) return;
        scanning = true;
        new Thread(new Runnable() {
            public void run() {
                List<Song> found = queryMediaStore();
                synchronized (library) {
                    library.clear();
                    library.addAll(found);
                }
                scanned = true;
                scanning = false;
                if (onDone != null) ui.post(onDone);
            }
        }, "StradaLocalScan").start();
    }

    private List<Song> queryMediaStore() {
        List<Song> out = new ArrayList<Song>();
        Cursor cur = null;
        try {
            ContentResolver cr = ctx.getContentResolver();
            String[] cols = {
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.ALBUM_ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM,
                MediaStore.Audio.Media.DATA,
                MediaStore.Audio.Media.DURATION
            };
            String sel = MediaStore.Audio.Media.IS_MUSIC + "!=0 OR " + MediaStore.Audio.Media.DURATION + ">15000";
            cur = cr.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cols, sel, null, MediaStore.Audio.Media.TITLE + " COLLATE NOCASE ASC");
            if (cur != null) {
                int iId = cur.getColumnIndex(MediaStore.Audio.Media._ID);
                int iAlbId = cur.getColumnIndex(MediaStore.Audio.Media.ALBUM_ID);
                int iTit = cur.getColumnIndex(MediaStore.Audio.Media.TITLE);
                int iArt = cur.getColumnIndex(MediaStore.Audio.Media.ARTIST);
                int iAlb = cur.getColumnIndex(MediaStore.Audio.Media.ALBUM);
                int iData = cur.getColumnIndex(MediaStore.Audio.Media.DATA);
                int iDur = cur.getColumnIndex(MediaStore.Audio.Media.DURATION);
                while (cur.moveToNext() && out.size() < 2500) {
                    long id = iId >= 0 ? cur.getLong(iId) : 0;
                    long albId = iAlbId >= 0 ? cur.getLong(iAlbId) : 0;
                    String tit = iTit >= 0 ? cur.getString(iTit) : null;
                    String art = iArt >= 0 ? cur.getString(iArt) : null;
                    String alb = iAlb >= 0 ? cur.getString(iAlb) : null;
                    String path = iData >= 0 ? cur.getString(iData) : "";
                    long dur = iDur >= 0 ? cur.getLong(iDur) : 0;
                    String folder = "";
                    if (path != null && path.length() > 0) {
                        File parent = new File(path).getParentFile();
                        if (parent != null) folder = parent.getName();
                        if (tit == null || tit.trim().length() == 0) {
                            String fn = new File(path).getName();
                            int dot = fn.lastIndexOf('.');
                            tit = dot > 0 ? fn.substring(0, dot) : fn;
                        }
                    }
                    out.add(new Song(id, albId, tit, art, alb, folder, path, dur));
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (cur != null) try { cur.close(); } catch (Throwable ignored) { }
        }
        Collections.sort(out, new Comparator<Song>() {
            public int compare(Song a, Song b) { return a.title.compareToIgnoreCase(b.title); }
        });
        return out;
    }

    /** Starts playback of a queue at the given index. */
    void playQueue(List<Song> list, int index) {
        if (list == null || list.isEmpty()) return;
        synchronized (queue) {
            queue.clear();
            queue.addAll(list);
            queueIdx = Math.max(0, Math.min(index, queue.size() - 1));
        }
        active = true;
        playCurrent();
    }

    void playIndex(int index) {
        synchronized (queue) {
            if (index < 0 || index >= queue.size()) return;
            queueIdx = index;
        }
        active = true;
        playCurrent();
    }

    /** Handles media button commands (1 = next, -1 = prev, 0 = play/pause) when local playback is active. */
    boolean command(int which) {
        if (!isActive()) return false;
        if (which > 0) {
            next();
            return true;
        }
        if (which < 0) {
            prev();
            return true;
        }
        togglePlayPause();
        return true;
    }

    void togglePlayPause() {
        if (mp == null) {
            if (isActive()) playCurrent();
            return;
        }
        try {
            if (mp.isPlaying()) {
                mp.pause();
            } else {
                requestFocus();
                mp.start();
            }
            emitCurrent();
        } catch (Throwable ignored) { }
    }

    void next() {
        synchronized (queue) {
            if (queue.isEmpty()) return;
            queueIdx = (queueIdx + 1) % queue.size();
        }
        playCurrent();
    }

    void prev() {
        try {
            if (mp != null && mp.getCurrentPosition() > 4000) {
                mp.seekTo(0);
                emitCurrent();
                return;
            }
        } catch (Throwable ignored) { }
        synchronized (queue) {
            if (queue.isEmpty()) return;
            queueIdx = (queueIdx - 1 + queue.size()) % queue.size();
        }
        playCurrent();
    }

    private void requestFocus() {
        if (audioMgr == null) return;
        try {
            int r = audioMgr.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
            hasFocus = (r == AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
        } catch (Throwable ignored) { }
    }

    private void playCurrent() {
        final Song s = currentSong();
        if (s == null) return;
        releasePlayerOnly();
        requestFocus();
        try {
            mp = new MediaPlayer();
            mp.setAudioStreamType(AudioManager.STREAM_MUSIC);
            mp.setDataSource(ctx, s.contentUri());
            mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                public void onCompletion(MediaPlayer m) { next(); }
            });
            mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                public boolean onError(MediaPlayer m, int what, int extra) {
                    emitCurrent();
                    return true;
                }
            });
            mp.prepare();
            mp.start();
        } catch (Throwable e) {
            releasePlayerOnly();
        }
        emitCurrent();
        // Decode album art off the UI thread so playback starts instantaneously on PX5
        new Thread(new Runnable() {
            public void run() {
                final Bitmap art = MusicUi.loadSongArt(ctx, s.albumId, s.dataPath, 288);
                if (art != null) {
                    ui.post(new Runnable() {
                        public void run() {
                            Song cur = currentSong();
                            if (cur != null && cur.id == s.id) emitTrack(cur, art, true);
                        }
                    });
                }
            }
        }, "StradaLocalArt").start();
    }

    private void emitCurrent() {
        Song s = currentSong();
        if (s != null) emitTrack(s, null, false);
    }

    private void emitTrack(Song s, Bitmap art, boolean hasArt) {
        if (listener == null || s == null) return;
        NowPlaying.Track t = new NowPlaying.Track();
        t.origin = ORIGIN;
        t.source = I18n.t("Música local");
        t.title = s.title;
        t.artist = s.artist.length() > 0 ? s.artist : s.folder;
        t.album = s.album;
        long dur = s.durationMs;
        long pos = 0;
        boolean playing = false;
        try {
            if (mp != null) {
                if (mp.getDuration() > 0) dur = mp.getDuration();
                pos = Math.max(0, mp.getCurrentPosition());
                playing = mp.isPlaying();
            }
        } catch (Throwable ignored) { }
        t.durationMs = dur > 0 ? dur : -1;
        t.positionMs = pos;
        t.playing = playing;
        if (hasArt) {
            t.art = art;
            t.artSet = true;
        }
        listener.onTrack(t);
    }

    private void releasePlayerOnly() {
        if (mp != null) {
            try { mp.stop(); } catch (Throwable ignored) { }
            try { mp.release(); } catch (Throwable ignored) { }
            mp = null;
        }
    }

    void stop() {
        active = false;
        releasePlayerOnly();
        if (hasFocus && audioMgr != null) {
            try { audioMgr.abandonAudioFocus(focusListener); } catch (Throwable ignored) { }
            hasFocus = false;
        }
    }

    // ── SharedPreferences Favorites (works for both local songs and external MediaSession tracks) ──

    static Set<String> loadFavorites(SharedPreferences sp) {
        Set<String> set = new HashSet<String>();
        if (sp == null) return set;
        try {
            JSONArray a = new JSONArray(sp.getString(PREF_FAVS, "[]"));
            for (int i = 0; i < a.length(); i++) {
                String k = a.optString(i, "");
                if (k.length() > 0) set.add(k);
            }
        } catch (Throwable ignored) { }
        return set;
    }

    static boolean isFavorite(SharedPreferences sp, String title, String artist) {
        String key = MusicUi.favKey(title, artist);
        return key.length() > 0 && loadFavorites(sp).contains(key);
    }

    static boolean toggleFavorite(SharedPreferences sp, String title, String artist) {
        String key = MusicUi.favKey(title, artist);
        if (sp == null || key.length() == 0) return false;
        Set<String> set = loadFavorites(sp);
        boolean nowFav;
        if (set.contains(key)) { set.remove(key); nowFav = false; }
        else { set.add(key); nowFav = true; }
        JSONArray a = new JSONArray();
        for (String k : set) a.put(k);
        sp.edit().putString(PREF_FAVS, a.toString()).apply();
        return nowFav;
    }
}
