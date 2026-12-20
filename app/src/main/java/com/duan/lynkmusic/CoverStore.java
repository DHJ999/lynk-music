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

import java.io.FileDescriptor;

/** 封面先走 MediaStore 缩略图，再读内嵌标签；列表永远不等待解码。 */
public final class CoverStore {
    private final HandlerThread worker = new HandlerThread("lynk-cover", android.os.Process.THREAD_PRIORITY_BACKGROUND);
    private final Handler handler;
    private final Handler main = new Handler(android.os.Looper.getMainLooper());
    private final android.content.Context context;
    private final LruCache<Long, Bitmap> cache = new LruCache<Long, Bitmap>(6 * 1024) {
        @Override protected int sizeOf(Long key, Bitmap value) {
            return value.getAllocationByteCount() / 1024;
        }
    };

    public interface Callback { void onCover(Bitmap bitmap); }

    public CoverStore(android.content.Context context) {
        this.context = context.getApplicationContext();
        worker.start();
        handler = new Handler(worker.getLooper());
    }

    public Bitmap cached(long trackId) { return cache.get(trackId); }

    public void load(Track track, int pixels, Callback callback) {
        Bitmap hit = cache.get(track.id);
        if (hit != null) { callback.onCover(hit); return; }
        handler.post(() -> {
            Bitmap again = cache.get(track.id);
            if (again != null) { main.post(() -> callback.onCover(again)); return; }
            Bitmap decoded = decode(track, pixels);
            if (decoded != null) cache.put(track.id, decoded);
            main.post(() -> callback.onCover(decoded));
        });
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
        handler.removeCallbacksAndMessages(null);
        worker.quitSafely();
        cache.evictAll();
    }
}
