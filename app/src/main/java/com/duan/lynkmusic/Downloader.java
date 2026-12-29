package com.duan.lynkmusic;

import android.content.Context;
import android.media.MediaScannerConnection;
import android.os.Environment;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 在线音乐下载器。
 *
 * 两个目录各司其职：
 *   Download/MusicTemp —— 下载过程中的临时文件（.part），未完成的都留在这里
 *   Download/Music     —— 校验通过后转正，正式曲库，会被 MediaStore 收录
 *
 * 三个必须遵守的细节：
 *   1) 先写 MusicTemp 下的 .part，完整收完才移动到 Music，
 *      避免半截文件进入曲库；
 *   2) 必须调 MediaScannerConnection.scanFile 通知系统重建索引，
 *      否则文件写进去了但 MediaStore 查不到，界面上永远「搜不到」；
 *   3) 全程在工作线程执行，绝不碰主线程。
 */
public final class Downloader {

    public interface Callback {
        /** 已下载字节 / 总字节。total <= 0 表示服务端没给长度。 */
        void onProgress(long downloaded, long total);
        void onDone(File file, String error);
    }

    private boolean scanAfterDownload = true;
    private boolean overwrite = true;

    public void setScanAfterDownload(boolean v) { scanAfterDownload = v; }
    public void setOverwrite(boolean v) { overwrite = v; }

    private volatile HttpURLConnection connection;
    private volatile boolean cancelled;

    public boolean isCancelled() { return cancelled; }

    public void cancel() {
        cancelled = true;
        HttpURLConnection c = connection;
        if (c != null) {
            try { c.disconnect(); } catch (Exception ignored) { }
        }
        // 临时 .part 文件统一由下载线程 finally 块关闭流后再删除，避免跨线程删写竞态。
    }

    private static File downloadRoot() {
        return Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
    }

    /** 正式曲库目录：Download/Music。 */
    public static File targetDir() {
        File dir = new File(downloadRoot(), "Music");
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    /** 下载临时目录：Download/MusicTemp。 */
    public static File tempDir() {
        File dir = new File(downloadRoot(), "MusicTemp");
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    /** 清空 MusicTemp 里所有残留的临时文件。 */
    public static int clearTemp() {
        File dir = tempDir();
        File[] files = dir.listFiles();
        if (files == null) return 0;
        int removed = 0;
        for (File f : files) {
            if (f.isFile() && f.delete()) removed++;
        }
        return removed;
    }

    public void download(final Context context, final OnlineTrack track, final Callback callback) {
        if (cancelled) {
            callback.onDone(null, "");
            return;
        }
        File part = null;
        File dst = null;
        File backup = null;
        boolean success = false;
        HttpURLConnection conn = null;
        InputStream input = null;
        FileOutputStream output = null;
        String error = "";
        try {
            File tmpDir = tempDir();
            File finalDir = targetDir();
            if (!tmpDir.exists() || !tmpDir.canWrite()) {
                callback.onDone(null, "无法写入 " + tmpDir.getAbsolutePath() + "，检查存储权限");
                return;
            }
            if (!finalDir.exists() || !finalDir.canWrite()) {
                callback.onDone(null, "无法写入 " + finalDir.getAbsolutePath() + "，检查存储权限");
                return;
            }
            if (!track.hasDirectUrl()) {
                callback.onDone(null, "该条目没有可用直链，请重新搜索");
                return;
            }
            dst = new File(finalDir, track.fileName());
            part = new File(tmpDir, track.fileName() + ".part");

            // 车机直连音频 CDN，不再经过电脑后端。
            String url = track.directUrl;
            conn = (HttpURLConnection) new URL(url).openConnection();
            connection = conn;
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(OnlineConfig.CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(OnlineConfig.READ_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 11)");
            conn.setRequestProperty("Accept", "*/*");
            conn.setInstanceFollowRedirects(true);

            int code = conn.getResponseCode();
            if (cancelled) {
                callback.onDone(null, "");
                return;
            }
            if (code != 200 && code != 206) {
                callback.onDone(null, "下载失败：音频服务器 HTTP " + code);
                return;
            }

            long total = android.os.Build.VERSION.SDK_INT >= 24
                    ? conn.getContentLengthLong() : conn.getContentLength();
            long downloaded = 0;
            byte[] buffer = new byte[64 * 1024];
            input = conn.getInputStream();
            output = new FileOutputStream(part);
            int read;
            long lastNotify = 0;
            while (!cancelled && (read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
                downloaded += read;
                long now = System.currentTimeMillis();
                // 限流回调，避免每 64KB 都刷一次界面。
                if (now - lastNotify > 200) {
                    lastNotify = now;
                    callback.onProgress(downloaded, total);
                }
            }
            output.flush();
            output.close();
            output = null;

            if (cancelled) {
                callback.onDone(null, "");
                return;
            }
            if (total > 0 && downloaded != total) {
                callback.onDone(null, "下载不完整：" + downloaded + "/" + total + " 字节");
                return;
            }

            // 写入真实 ID3 标签（MP3）：部分音源文件自带错误标签（如歌名/歌手为 kuwo），
            // MediaStore 入库后会显示错误，这里在落盘前统一重写 TIT2/TPE1/TALB。
            try {
                String lowerName = track.fileName().toLowerCase(java.util.Locale.ROOT);
                if (lowerName.endsWith(".mp3")) {
                    String tagAlbum = "未知专辑".equals(track.album) ? "" : track.album;
                    Id3TagWriter.write(part, track.songName, track.singers, tagAlbum);
                }
            } catch (Exception ignored) {
                // 标签写入失败不阻断下载，后续仍有 DownloadMetaStore / 文件名纠正兜底
            }

            // 依设置决定覆盖或重命名。覆盖时不能先删原文件：先把原文件改名为 .bak，
            // 新文件完整落盘后再删备份；中途失败/取消则把备份还原，原文件不丢。
            if (dst.exists()) {
                if (overwrite) {
                    backup = new File(finalDir, dst.getName() + ".bak");
                    if (backup.exists()) {
                        //noinspection ResultOfMethodCallIgnored
                        backup.delete();
                    }
                    if (!dst.renameTo(backup)) {
                        backup = null;
                        callback.onDone(null, "无法替换已有文件（原文件备份失败）");
                        return;
                    }
                } else {
                    String base = track.fileName();
                    int dot = base.lastIndexOf('.');
                    String stem = dot > 0 ? base.substring(0, dot) : base;
                    String suffix = dot > 0 ? base.substring(dot) : "";
                    for (int k = 1; k < 100 && dst.exists(); k++) {
                        dst = new File(finalDir, stem + " (" + k + ")" + suffix);
                    }
                }
            }
            // 跨目录移动：MusicTemp -> Music。同属 fuse 挂载，rename 可能失败，
            // 必须有复制回退，否则文件会卡在 MusicTemp 里。
            boolean moved = false;
            try {
                moved = part.renameTo(dst);
            } catch (Exception ignored) {
                moved = false;
            }
            if (!moved) {
                java.io.FileInputStream in = new java.io.FileInputStream(part);
                try {
                    FileOutputStream out = new FileOutputStream(dst);
                    try {
                        byte[] buf = new byte[64 * 1024];
                        int n;
                        while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                        out.flush();
                    } finally {
                        out.close();
                    }
                } finally {
                    in.close();
                }
                //noinspection ResultOfMethodCallIgnored
                part.delete();
            }
            part = null;

            // 最终确认：文件必须真的落了盘，否则不能报成功。
            if (!dst.exists() || dst.length() <= 0) {
                restoreBackup(backup, dst);
                backup = null;
                callback.onDone(null, "文件写入失败，请检查存储空间");
                return;
            }
            if (backup != null && backup.exists()) {
                //noinspection ResultOfMethodCallIgnored
                backup.delete();
            }
            backup = null;
            success = true;

            // 记录真实元数据，供 MusicLibrary 扫描时纠正 MediaStore 标签（尤其非 MP3 或标签未生效的情况）
            try {
                String metaAlbum = "未知专辑".equals(track.album) ? "" : track.album;
                DownloadMetaStore.record(context, dst, track.songName, track.singers, metaAlbum);
            } catch (Exception ignored) { }

            // 关键一步：不通知扫描，MediaStore 不会有这条记录，曲库里就看不到。
            try {
                if (scanAfterDownload) {
                    MediaScannerConnection.scanFile(context,
                            new String[]{dst.getAbsolutePath()}, null, null);
                }
            } catch (Exception ignored) {
                // 扫描失败不影响文件本身，下次手动刷新曲库还能扫到。
            }

            callback.onProgress(downloaded, downloaded);
            callback.onDone(dst, "");
        } catch (Exception e) {
            error = OnlineSearch.describe(e);
            callback.onDone(null, cancelled ? "" : error);
        } finally {
            if (output != null) { try { output.close(); } catch (Exception ignored) { } }
            if (input != null) { try { input.close(); } catch (Exception ignored) { } }
            if (conn != null) conn.disconnect();
            connection = null;
            // 失败或取消时清掉半成品，不留垃圾在 MusicTemp 里。
            if (part != null && part.exists()) {
                //noinspection ResultOfMethodCallIgnored
                part.delete();
            }
            // 覆盖过程中失败/取消：还原已备份的原文件
            if (!success && backup != null && backup.exists()) {
                restoreBackup(backup, dst);
            }
        }
    }

    private static void restoreBackup(File backup, File dst) {
        if (backup == null || !backup.exists()) return;
        try {
            if (dst != null && dst.exists()) {
                //noinspection ResultOfMethodCallIgnored
                dst.delete();
            }
            //noinspection ResultOfMethodCallIgnored
            backup.renameTo(dst);
        } catch (Exception ignored) { }
    }

    public static String humanSize(long bytes) {
        if (bytes <= 0) return "";
        double mb = bytes / (1024.0 * 1024.0);
        if (mb >= 1) return String.format(java.util.Locale.US, "%.1f MB", mb);
        double kb = bytes / 1024.0;
        return String.format(java.util.Locale.US, "%.0f KB", kb);
    }
}
