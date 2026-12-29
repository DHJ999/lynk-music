package com.duan.lynkmusic;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.Cursor;
import android.os.Handler;
import android.os.HandlerThread;
import android.provider.MediaStore;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** MediaStore 单线程索引。磁盘 IO 永不进入主线程。 */
public final class MusicLibrary {
    public interface Listener {
        void onLibraryChanged(List<Track> tracks, boolean loading, String error);
    }

    private static final String[] PROJECTION = {
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DATA,
    };

    private final Context context;
    private final HandlerThread worker = new HandlerThread("lynk-library", android.os.Process.THREAD_PRIORITY_BACKGROUND);
    private final Handler workerHandler;
    private final Handler main = new Handler(android.os.Looper.getMainLooper());
    private final List<Listener> listeners = new ArrayList<>();
    private List<Track> tracks = Collections.emptyList();
    private boolean loading;
    private String error = "";
    private int generation;
    private boolean destroyed;
    private boolean receiverRegistered;
    /** U 盘/外置存储挂载、卸载、扫描完成时自动刷新曲库。 */
    private final BroadcastReceiver mediaReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context ctx, Intent intent) {
            scheduleRefresh(900);
        }
    };
    private final Runnable refreshTask = this::refresh;

    public MusicLibrary(Context context) {
        this.context = context.getApplicationContext();
        worker.start();
        workerHandler = new Handler(worker.getLooper());
        registerMediaReceiver();
    }

    private void registerMediaReceiver() {
        try {
            IntentFilter filter = new IntentFilter();
            filter.addAction(Intent.ACTION_MEDIA_MOUNTED);
            filter.addAction(Intent.ACTION_MEDIA_UNMOUNTED);
            filter.addAction(Intent.ACTION_MEDIA_EJECT);
            filter.addAction(Intent.ACTION_MEDIA_REMOVED);
            filter.addAction(Intent.ACTION_MEDIA_BAD_REMOVAL);
            filter.addAction(Intent.ACTION_MEDIA_SCANNER_FINISHED);
            filter.addDataScheme("file");
            context.registerReceiver(mediaReceiver, filter);
            receiverRegistered = true;
        } catch (Exception ignored) {
            receiverRegistered = false;
        }
    }

    private void scheduleRefresh(long delayMs) {
        main.removeCallbacks(refreshTask);
        main.postDelayed(refreshTask, delayMs);
    }

    public synchronized void addListener(Listener listener) {
        if (!listeners.contains(listener)) listeners.add(listener);
        listener.onLibraryChanged(tracks, loading, error);
    }

    public synchronized void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    public synchronized List<Track> getTracks() {
        return tracks;
    }

    public void refresh() {
        synchronized (this) {
            if (destroyed) return;
            generation++;
            loading = true;
            error = "";
        }
        dispatch();
        final int ticket;
        synchronized (this) { ticket = generation; }
        workerHandler.removeCallbacksAndMessages(null);
        workerHandler.post(() -> scan(ticket));
    }

    private void scan(int ticket) {
        ArrayList<Track> found = new ArrayList<>();
        String failure = "";
        Cursor cursor = null;
        try {
            // 捞取所有已挂载存储（本机 + U 盘/外置存储）里有音乐标记且时长够的条目；
            // 录音类文件在下面按命名规律再筛一遍。
            cursor = context.getContentResolver().query(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    PROJECTION,
                    MediaStore.Audio.Media.IS_MUSIC + "!=0 AND "
                            + MediaStore.Audio.Media.DURATION + ">=10000",
                    null,
                    MediaStore.Audio.Media.TITLE + " COLLATE NOCASE ASC");
            if (cursor != null) {
                int id = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID);
                int albumId = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID);
                int title = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE);
                int artist = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST);
                int album = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM);
                int duration = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION);
                int size = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE);
                int data = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA);
                while (cursor.moveToNext()) {
                    long trackSize = cursor.getLong(size);
                    String dataPath = cursor.getString(data);
                    String trackTitle = cursor.getString(title);
                    String trackArtist = cursor.getString(artist);
                    String trackAlbum = cursor.getString(album);
                    // 1) 优先使用下载时记录的真实元数据
                    String[] stored = DownloadMetaStore.lookup(context, dataPath, trackSize);
                    if (stored != null) {
                        if (stored[0] != null && stored[0].length() > 0) trackTitle = stored[0];
                        if (stored[1] != null && stored[1].length() > 0) trackArtist = stored[1];
                        if (stored[2] != null && stored[2].length() > 0) trackAlbum = stored[2];
                    }
                    // 2) 旧文件：MediaStore 标签异常（如歌名/歌手为 kuwo、未知、等于文件名）时按「歌名 - 歌手.ext」纠正
                    String[] fixed = correctMetadata(trackTitle, trackArtist, trackAlbum, dataPath);
                    Track candidate = new Track(cursor.getLong(id), cursor.getLong(albumId),
                            fixed[0], fixed[1], fixed[2],
                            cursor.getLong(duration), trackSize, dataPath);
                    if (isRecording(candidate)) continue;
                    found.add(candidate);
                }
            }
        } catch (SecurityException e) {
            failure = "没有存储读取权限";
        } catch (Exception e) {
            failure = "曲库扫描失败：" + e.getClass().getSimpleName();
        } finally {
            if (cursor != null) cursor.close();
        }

        final List<Track> result = Collections.unmodifiableList(found);
        final String resultError = failure;
        main.post(() -> {
            synchronized (MusicLibrary.this) {
                if (destroyed || ticket != generation) return;
                tracks = result;
                loading = false;
                error = resultError;
            }
            dispatch();
        });
    }

    /** 修正 MediaStore 的错误元数据：文件名含「歌名 - 歌手」时回退解析。 */
    private static String[] correctMetadata(String title, String artist, String album, String path) {
        String t = title == null ? "" : title.trim();
        String a = artist == null ? "" : artist.trim();
        String al = album == null ? "" : album.trim();
        String base = "";
        if (path != null) {
            String name = new java.io.File(path).getName();
            int dot = name.lastIndexOf('.');
            base = dot > 0 ? name.substring(0, dot) : name;
        }
        boolean badTitle = t.length() == 0 || t.equalsIgnoreCase("kuwo")
                || t.equalsIgnoreCase("<unknown>") || "未知曲目".equals(t)
                || (base.length() > 0 && t.equalsIgnoreCase(base));
        boolean badArtist = a.length() == 0 || a.equalsIgnoreCase("kuwo")
                || a.equalsIgnoreCase("<unknown>") || "未知艺术家".equals(a)
                || (base.length() > 0 && a.equalsIgnoreCase(base));
        if (badTitle || badArtist) {
            int sep = base.lastIndexOf(" - ");
            if (sep > 0 && sep < base.length() - 3) {
                String fileTitle = base.substring(0, sep).trim();
                String fileArtist = base.substring(sep + 3).trim();
                if (badTitle && fileTitle.length() > 0) t = fileTitle;
                if (badArtist && fileArtist.length() > 0) a = fileArtist;
                if (al.length() == 0 || al.equalsIgnoreCase("Music") || al.equalsIgnoreCase("<unknown>")
                        || al.equalsIgnoreCase(base) || "未知专辑".equals(al)) {
                    al = "未知专辑";
                }
            } else if (badTitle && base.length() > 0) {
                t = base;
            }
        }
        return new String[]{t, a, al};
    }

    /** 识别系统录音 / 语音备忘录：纯数字、或 date_time 形式的文件名，且没有有效音乐标签。 */
    private static boolean isRecording(Track track) {
        String name = track.displayTitle();
        if (name == null || name.length() == 0) return false;
        boolean hasTag = hasMeaningfulTag(track);
        // 纯数字：1716523534608
        if (name.matches("\\d{6,}")) return !hasTag;
        // 日期时间：20240505_101056 / 2024-05-05 10.10.56
        if (name.matches("\\d{8}[_\\- ]\\d{6}(_\\d+)?") || name.matches("\\d{4}-\\d{2}-\\d{2}.*")) {
            return !hasTag;
        }
        // 无标题标签的兜底：艺术家/专辑都缺失且标题等于文件名
        return !hasTag && name.matches("[0-9_\\-. ]+");
    }

    private static boolean hasMeaningfulTag(Track track) {
        boolean artistKnown = track.artist != null && track.artist.length() > 0
                && !"未知艺术家".equals(track.artist);
        boolean albumKnown = track.album != null && track.album.length() > 0
                && !"未知专辑".equals(track.album) && !"Music".equalsIgnoreCase(track.album);
        return artistKnown || albumKnown;
    }

    private void dispatch() {
        List<Listener> snapshot;
        List<Track> current;
        boolean isLoading;
        String currentError;
        synchronized (this) {
            snapshot = new ArrayList<>(listeners);
            current = tracks;
            isLoading = loading;
            currentError = error;
        }
        for (Listener listener : snapshot) listener.onLibraryChanged(current, isLoading, currentError);
    }

    public synchronized void destroy() {
        destroyed = true;
        listeners.clear();
        main.removeCallbacksAndMessages(null);
        if (receiverRegistered) {
            try { context.unregisterReceiver(mediaReceiver); } catch (Exception ignored) { }
            receiverRegistered = false;
        }
        workerHandler.removeCallbacksAndMessages(null);
        worker.quitSafely();
    }
}
