package com.duan.lynkmusic;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * 纯 Java 写入最小 ID3v2.3 标签（TIT2 / TPE1 / TALB，UTF-16LE + BOM）。
 * 仅用于下载完成的 MP3，修正部分音源文件缺少标签或带 "kuwo" 之类错误 ID3 导致
 * MediaStore 入库后歌名/歌手显示错误的问题。不依赖任何第三方库。
 */
final class Id3TagWriter {
    private Id3TagWriter() { }

    /** 重写 file 的 ID3v2 头（剥离旧标签后前置新标签）；成功返回 true。 */
    static boolean write(File file, String title, String artist, String album) {
        if (file == null || !file.exists() || file.length() <= 0) return false;
        File tmp = new File(file.getParentFile(), file.getName() + ".tagtmp");
        File bak = new File(file.getParentFile(), file.getName() + ".id3bak");
        try {
            long skip = existingTagSize(file);
            byte[] tag = buildTag(title, artist, album);
            FileInputStream in = new FileInputStream(file);
            FileOutputStream out = new FileOutputStream(tmp);
            try {
                long toSkip = skip;
                byte[] buf = new byte[64 * 1024];
                while (toSkip > 0) {
                    long s = in.skip(toSkip);
                    if (s <= 0) break;
                    toSkip -= s;
                }
                out.write(tag);
                int n;
                while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                out.flush();
            } finally {
                try { in.close(); } catch (Exception ignored) { }
                try { out.close(); } catch (Exception ignored) { }
            }
            if (bak.exists()) bak.delete();
            if (!file.renameTo(bak)) {
                tmp.delete();
                return false;
            }
            if (!tmp.renameTo(file)) {
                bak.renameTo(file);
                tmp.delete();
                return false;
            }
            bak.delete();
            return true;
        } catch (Exception e) {
            try { if (tmp.exists()) tmp.delete(); } catch (Exception ignored) { }
            try { if (!file.exists() && bak.exists()) bak.renameTo(file); } catch (Exception ignored) { }
            return false;
        }
    }

    /** 读取已有 ID3v2 标签总长度（含头），用于避免重复前置造成旧标签覆盖新标签。 */
    private static long existingTagSize(File file) {
        FileInputStream in = null;
        try {
            in = new FileInputStream(file);
            byte[] head = new byte[10];
            int n = in.read(head);
            if (n < 10) return 0;
            if (head[0] != 'I' || head[1] != 'D' || head[2] != '3') return 0;
            int version = head[3] & 0xFF;
            int flags = head[5] & 0xFF;
            int size = ((head[6] & 0x7F) << 21) | ((head[7] & 0x7F) << 14)
                    | ((head[8] & 0x7F) << 7) | (head[9] & 0x7F);
            long total = 10L + size;
            if (version == 4 && (flags & 0x10) != 0) total += 10L; // footer
            return total;
        } catch (Exception e) {
            return 0;
        } finally {
            if (in != null) try { in.close(); } catch (Exception ignored) { }
        }
    }

    private static byte[] buildTag(String title, String artist, String album) {
        byte[] tit2 = frame("TIT2", title);
        byte[] tpe1 = frame("TPE1", artist);
        byte[] talb = frame("TALB", album);
        int framesLen = tit2.length + tpe1.length + talb.length;
        byte[] tag = new byte[10 + framesLen];
        tag[0] = 'I'; tag[1] = 'D'; tag[2] = '3';
        tag[3] = 3; // ID3v2.3
        tag[4] = 0;
        tag[5] = 0;
        tag[6] = (byte) ((framesLen >> 21) & 0x7F);
        tag[7] = (byte) ((framesLen >> 14) & 0x7F);
        tag[8] = (byte) ((framesLen >> 7) & 0x7F);
        tag[9] = (byte) (framesLen & 0x7F);
        int pos = 10;
        System.arraycopy(tit2, 0, tag, pos, tit2.length); pos += tit2.length;
        System.arraycopy(tpe1, 0, tag, pos, tpe1.length); pos += tpe1.length;
        System.arraycopy(talb, 0, tag, pos, talb.length);
        return tag;
    }

    private static byte[] frame(String id, String value) {
        String text = value == null ? "" : value.trim();
        byte[] body = text.getBytes(StandardCharsets.UTF_16LE);
        byte[] payload = new byte[3 + body.length + 2];
        payload[0] = 0x01; // ISO-8859-1 + UTF-16 with BOM
        payload[1] = (byte) 0xFF;
        payload[2] = (byte) 0xFE;
        System.arraycopy(body, 0, payload, 3, body.length);
        payload[payload.length - 2] = 0;
        payload[payload.length - 1] = 0;
        byte[] frame = new byte[10 + payload.length];
        for (int i = 0; i < 4; i++) frame[i] = (byte) id.charAt(i);
        int len = payload.length;
        frame[4] = (byte) ((len >> 24) & 0xFF);
        frame[5] = (byte) ((len >> 16) & 0xFF);
        frame[6] = (byte) ((len >> 8) & 0xFF);
        frame[7] = (byte) (len & 0xFF);
        frame[8] = 0;
        frame[9] = 0;
        System.arraycopy(payload, 0, frame, 10, payload.length);
        return frame;
    }
}
