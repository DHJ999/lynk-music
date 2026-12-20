package com.duan.lynkmusic;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.TextPaint;
import android.view.MotionEvent;
import android.view.View;

/**
 * 全屏免责声明页。
 *
 * 不用系统 AlertDialog：车机是 2560×1600，Dialog 只会占中间一小块，
 * 字号按默认缩放会小到看不清。这里自绘整屏，按屏幕高度决定字号，
 * 并且覆盖整个主页、不透明，未点「同意」无法进入任何功能。
 */
public final class DisclaimerView extends View {

    interface Actions {
        void onAgree();
        void onDecline();
    }

    private static final int BG = Color.rgb(8, 11, 16);
    private static final int PANEL = Color.rgb(18, 24, 33);
    private static final int TEXT = Color.rgb(240, 244, 248);
    private static final int MUTED = Color.rgb(150, 163, 178);
    private static final int ACCENT = Color.rgb(106, 220, 176);
    private static final int DANGER = Color.rgb(255, 138, 128);

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final RectF rect = new RectF();
    private final Actions actions;

    private float scale;
    private final String[] lines;
    private float contentTop;
    private float contentBottom;

    /** 分节：空字符串表示一个小间隔。 */
    private static final String[] BODY = {
            "lynk音乐 是 musicdl 的修改版本，按 PolyForm Noncommercial 1.0.0 发布，仅限非商业使用。",
            "下载内容的著作权归各自权利人。",
            "",
            "上游开源项目：",
            "https://github.com/CharlesPikachu/musicdl",
            "原作者：Charles 的皮卡丘（Zhenchao Jin）",
            "",
            "本项目在其基础上做了车机适配：",
            "· 纯 Java + Canvas，零第三方依赖",
            "· 本地曲库走 MediaStore 索引",
            "· 在线搜索直连公开聚合接口，无需电脑中转",
            "· 缓存写入 Download/MusicTemp，成品保存到 Download/Music",
            "",
            "用途声明：",
            "本软件仅供学习研究与个人非商业使用。搜索与下载能力来自公开网络接口，软件本身不存储、不镜像、不分发任何音频内容。",
            "请勿用于商业用途，请勿下载无授权内容。因使用本软件产生的一切后果由使用者自行承担。",
    };

    public DisclaimerView(Context context, Actions actions) {
        super(context);
        this.actions = actions;
        this.lines = BODY;
        setBackgroundColor(BG);
        setFocusable(true);
        setFocusableInTouchMode(true);
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        // 以高度为基准决定字号：2560×1600 上正文约 26sp，看得清。
        scale = Math.min(w / 1280f, h / 720f);
        scale = Math.max(scale, 0.6f);
    }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        // 整屏不透明背景：先铺满，主页不会透出来。
        paint.setColor(BG);
        c.drawRect(0, 0, w, h, paint);

        float pad = 72 * scale;
        float titleSize = 40 * scale;
        float bodySize = 23 * scale;
        float lineGap = bodySize * 1.62f;

        // 标题
        float y = 84 * scale;
        label(c, "使用条款与免责声明", pad, y, titleSize, TEXT, true);
        // 标题下的强调线
        paint.setColor(ACCENT);
        c.drawRect(pad, y + 14 * scale, pad + 132 * scale, y + 20 * scale, paint);

        float top = y + 52 * scale;

        // 正文面板
        float bottomY = h - 132 * scale;
        rect.set(pad - 20 * scale, top - 22 * scale, w - pad + 20 * scale, bottomY);
        paint.setColor(PANEL);
        c.drawRoundRect(rect, 18 * scale, 18 * scale, paint);

        float textX = pad;
        float maxWidth = w - pad * 2;
        float cursor = top + 16 * scale;
        contentTop = cursor;
        for (String line : lines) {
            if (line.length() == 0) {
                cursor += lineGap * 0.55f;
                continue;
            }
            // 超宽自动折行，避免长句被截断。
            java.util.List<String> wrapped = wrap(line, bodySize, maxWidth);
            for (String piece : wrapped) {
                if (cursor > bottomY - 20 * scale) break;
                boolean link = piece.startsWith("https://");
                label(c, piece, textX, cursor, bodySize, link ? ACCENT : TEXT, false);
                cursor += lineGap;
            }
        }
        contentBottom = cursor;

        // 底部按钮
        float btnH = 74 * scale;
        float btnY = h - btnH - 48 * scale;
        float declineW = 220 * scale;
        float agreeW = 320 * scale;

        rect.set(pad, btnY, pad + declineW, btnY + btnH);
        paint.setColor(Color.rgb(38, 46, 58));
        c.drawRoundRect(rect, btnH / 2, btnH / 2, paint);
        centered(c, "不同意并退出", rect.centerX(), btnY + btnH / 2 + 9 * scale,
                22 * scale, DANGER, true);

        rect.set(w - pad - agreeW, btnY, w - pad, btnY + btnH);
        paint.setColor(ACCENT);
        c.drawRoundRect(rect, btnH / 2, btnH / 2, paint);
        centered(c, "同意并继续", rect.centerX(), btnY + btnH / 2 + 9 * scale,
                22 * scale, Color.rgb(10, 18, 14), true);

        // 底部提示
        centered(c, "点击「同意并继续」后方可使用本软件",
                w / 2, h - 20 * scale, 15 * scale, MUTED, false);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (event.getActionMasked() != MotionEvent.ACTION_UP) return true;
        float w = getWidth(), h = getHeight();
        float pad = 72 * scale;
        float btnH = 74 * scale;
        float btnY = h - btnH - 48 * scale;
        float declineW = 220 * scale;
        float agreeW = 320 * scale;

        float x = event.getX(), y = event.getY();
        if (y < btnY - 10 * scale || y > btnY + btnH + 10 * scale) return true;

        if (x >= pad && x <= pad + declineW) {
            actions.onDecline();
            return true;
        }
        if (x >= w - pad - agreeW && x <= w - pad) {
            actions.onAgree();
            return true;
        }
        return true;
    }

    // ---------------- 绘制工具 ----------------
    private void label(Canvas c, String value, float x, float baseline, float sp, int color, boolean bold) {
        text.setTextSize(sp);
        text.setColor(color);
        text.setTypeface(android.graphics.Typeface.create("sans-serif",
                bold ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL));
        c.drawText(value, x, baseline, text);
    }

    private void centered(Canvas c, String value, float cx, float baseline, float sp, int color, boolean bold) {
        text.setTextSize(sp);
        text.setColor(color);
        text.setTypeface(android.graphics.Typeface.create("sans-serif",
                bold ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL));
        c.drawText(value, cx - text.measureText(value) / 2, baseline, text);
    }

    /** 按像素宽度折行，中文按字符断，英文尽量按空格断。 */
    private java.util.List<String> wrap(String value, float sp, float maxWidth) {
        text.setTextSize(sp);
        java.util.List<String> out = new java.util.ArrayList<>();
        if (text.measureText(value) <= maxWidth) {
            out.add(value);
            return out;
        }
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            current.append(ch);
            if (text.measureText(current.toString()) > maxWidth) {
                // 超宽了，回退一个字符再断行
                current.deleteCharAt(current.length() - 1);
                if (current.length() > 0) out.add(current.toString());
                current = new StringBuilder();
                current.append(ch);
            }
        }
        if (current.length() > 0) out.add(current.toString());
        return out;
    }
}
