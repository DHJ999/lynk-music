package com.duan.lynkmusic;

import android.content.ContentUris;
import android.content.res.AssetFileDescriptor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.provider.MediaStore;
import android.util.LruCache;

import java.io.ByteArrayOutputStream;
import java.io.FileDescriptor;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** 封面先走 MediaStore 缩略图，再读内嵌标签，最后可由调用方按需加载在线封面；列表永远不等待解码。 */
public final class CoverStore {
    private static final int MAX_THUMBS = 96;
    private static final int MAX_HERO = 16;
    private static final int MAX_COVER_BYTES = 8 * 1024 * 1024;
    private final HandlerThread worker = new HandlerThread("lynk-cover", android.os.Process.THREAD_PRIORITY_BACKGROUND);
    private final Handler handler;
    private final Handler main = new Handler(android.os.Looper.getMainLooper());
    private final android.content.Context context;
    /** 区分列表缩略图缓存与播放页高清大图缓存；使用 LruCache 不在淘汰时强制 recycle，避免绘制中崩溃。 */
    private final LruCache<Long, Bitmap> thumbCache = new LruCache<>(MAX_THUMBS);
    private final LruCache<Long, Bitmap> heroCache = new LruCache<>(MAX_HERO);
    private volatile boolean destroyed;

    public interface Callback { void onCover(Bitmap bitmap); }

    public CoverStore(android.content.Context context) {
        this.context = context.getApplicationContext();
        worker.start();
        handler = new Handler(worker.getLooper());
    }

    public Bitmap cached(long trackId) { return thumbCache.get(trackId); }

    public Bitmap cachedHero(long trackId) {
        Bitmap hero = heroCache.get(trackId);
        return hero != null ? hero : thumbCache.get(trackId);
    }

    public boolean hasHero(long trackId) { return heroCache.get(trackId) != null; }

    /** 仅主线程调用：解码结果统一回到主线程再入缓存和回调。 */
    private void putThumb(long id, Bitmap bitmap) {
        if (bitmap == null) return;
        thumbCache.put(id, bitmap);
    }

    private void putHero(long id, Bitmap bitmap) {
        if (bitmap == null) return;
        heroCache.put(id, bitmap);
    }

    public void load(Track track, int pixels, Callback callback) {
        if (destroyed || track == null) return;
        Bitmap hit = thumbCache.get(track.id);
        if (hit != null) { callback.onCover(hit); return; }
        handler.post(() -> {
            if (destroyed) return;
            Bitmap decoded = decode(track, pixels);
            main.post(() -> {
                if (destroyed) {
                    if (decoded != null && !decoded.isRecycled()) decoded.recycle();
                    return;
                }
                if (decoded != null) putThumb(track.id, decoded);
                callback.onCover(decoded);
            });
        });
    }

    public void loadHero(Track track, int pixels, Callback callback) {
        if (destroyed || track == null) return;
        Bitmap hit = heroCache.get(track.id);
        if (hit != null) { callback.onCover(hit); return; }
        handler.post(() -> {
            if (destroyed) return;
            Bitmap decoded = decode(track, pixels);
            main.post(() -> {
                if (destroyed) {
                    if (decoded != null && !decoded.isRecycled()) decoded.recycle();
                    return;
                }
                if (decoded != null) putHero(track.id, decoded);
                callback.onCover(decoded);
            });
        });
    }

    /** 在线封面按 url 下载解码；pixels >= 256 存入大图缓存，否则存入缩略图缓存。 */
    public void loadUrl(final long trackId, final String url, final int pixels, final Callback callback) {
        if (destroyed) return;
        if (url == null || url.length() == 0) { callback.onCover(null); return; }
        final boolean asHero = pixels >= 256;
        Bitmap hit = asHero ? heroCache.get(trackId) : thumbCache.get(trackId);
        if (hit != null) { callback.onCover(hit); return; }
        handler.post(() -> {
            if (destroyed) return;
            Bitmap decoded = decodeUrl(url, pixels);
            main.post(() -> {
                if (destroyed) {
                    if (decoded != null && !decoded.isRecycled()) decoded.recycle();
                    return;
                }
                if (decoded != null) {
                    if (asHero) putHero(trackId, decoded);
                    else putThumb(trackId, decoded);
                }
                callback.onCover(decoded);
            });
        });
    }

    private Bitmap decodeUrl(String url, int pixels) {
        HttpURLConnection conn = null;
        InputStream in = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(OnlineConfig.CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(15000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", Http.UA_MOBILE);
            int code = conn.getResponseCode();
            if (code < 200 || code >= 400) return null;
            in = conn.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) {
                if (out.size() + n > MAX_COVER_BYTES) return null;
                out.write(buf, 0, n);
            }
            byte[] data = out.toByteArray();
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            int sample = 1;
            while (bounds.outWidth / (sample * 2) >= pixels && bounds.outHeight / (sample * 2) >= pixels) {
                sample *= 2;
            }
            opts.inSampleSize = sample;
            Bitmap bitmap = BitmapFactory.decodeByteArray(data, 0, data.length, opts);
            return bitmap == null ? null : scale(bitmap, pixels);
        } catch (Exception e) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Exception ignored) { }
            if (conn != null) conn.disconnect();
        }
    }

    private Bitmap decode(Track track, int pixels) {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = 2; // 原图常是 1400px，车机只需 80~240px。
        options.inPreferredConfig = Bitmap.Config.RGB_565;
        AssetFileDescriptor afd = null;
        try {
            Uri uri = ContentUris.withAppendedId(Uri.parse("content://media/external/audio/albumart"), track.albumId);
            afd = context.getContentResolver().openAssetFileDescriptor(uri, "r");
            if (afd != null) {
                FileDescriptor fd = afd.getFileDescriptor();
                Bitmap bitmap = BitmapFactory.decodeFileDescriptor(fd, null, options);
                if (bitmap != null) return scale(bitmap, pixels);
            }
        } catch (Exception ignored) {
        } finally {
            if (afd != null) try { afd.close(); } catch (Exception ignored) { }
        }

        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(context, track.uri);
            byte[] art = retriever.getEmbeddedPicture();
            if (art != null) {
                options.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(art, 0, art.length, options);
                options.inSampleSize = 1;
                while (options.outWidth / (options.inSampleSize * 2) >= pixels
                        && options.outHeight / (options.inSampleSize * 2) >= pixels) {
                    options.inSampleSize *= 2;
                }
                options.inJustDecodeBounds = false;
                Bitmap bitmap = BitmapFactory.decodeByteArray(art, 0, art.length, options);
                if (bitmap != null) return scale(bitmap, pixels);
            }
        } catch (Exception ignored) {
        } finally {
            try { retriever.release(); } catch (Exception ignored) { }
        }
        return null;
    }

    private static Bitmap scale(Bitmap source, int pixels) {
        if (source.getWidth() <= pixels && source.getHeight() <= pixels) return source;
        float ratio = Math.min((float) pixels / source.getWidth(), (float) pixels / source.getHeight());
        int w = Math.max(1, Math.round(source.getWidth() * ratio));
        int h = Math.max(1, Math.round(source.getHeight() * ratio));
        Bitmap scaled = Bitmap.createScaledBitmap(source, w, h, true);
        if (scaled != source) source.recycle();
        return scaled;
    }

    public void destroy() {
        destroyed = true;
        handler.removeCallbacksAndMessages(null);
        main.removeCallbacksAndMessages(null);
        worker.quitSafely();
        thumbCache.evictAll();
        heroCache.evictAll();
    }
}
