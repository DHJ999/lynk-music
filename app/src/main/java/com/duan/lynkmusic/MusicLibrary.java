package com.duan.lynkmusic;

import android.content.Context;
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

    public MusicLibrary(Context context) {
        this.context = context.getApplicationContext();
        worker.start();
        workerHandler = new Handler(worker.getLooper());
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
            // 只捞有音乐标记且时长够的条目；录音类文件在下面按命名规律再筛一遍。
            // 只索引本应用的下载目录 Download/Music，
            // 不再把系统里其它音乐（录音、U 盘散落文件）混进曲库。
            String musicDir = Downloader.targetDir().getAbsolutePath();
            cursor = context.getContentResolver().query(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    PROJECTION,
                    MediaStore.Audio.Media.IS_MUSIC + "!=0 AND "
                            + MediaStore.Audio.Media.DURATION + ">=10000 AND "
                            + MediaStore.Audio.Media.DATA + " LIKE ?",
                    new String[]{musicDir + "/%"},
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
                    Track candidate = new Track(cursor.getLong(id), cursor.getLong(albumId),
                            cursor.getString(title), cursor.getString(artist), cursor.getString(album),
                            cursor.getLong(duration), cursor.getLong(size), cursor.getString(data));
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

    /** 识别系统录音 / 语音备忘录：纯数字、或 date_time 形式的文件名，且没有音乐标签。 */
    private static boolean isRecording(Track track) {
        String name = track.displayTitle();
        if (name == null || name.length() == 0) return false;
        // 纯数字：1716523534608
        if (name.matches("\\d{6,}")) return true;
        // 日期时间：20240505_101056 / 2024-05-05 10.10.56
        if (name.matches("\\d{8}[_\\- ]\\d{6}(_\\d+)?") || name.matches("\\d{4}-\\d{2}-\\d{2}.*")) return true;
        // 无标题标签的兜底：艺术家/专辑都缺失且标题等于文件名
        boolean noTag = "未知艺术家".equals(track.artist);
        return noTag && track.album.equals("未知专辑") && name.matches("[0-9_\\-. ]+");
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
        workerHandler.removeCallbacksAndMessages(null);
        worker.quitSafely();
    }
}
