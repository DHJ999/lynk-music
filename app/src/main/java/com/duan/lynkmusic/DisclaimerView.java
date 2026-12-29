package com.duan.lynkmusic;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import java.util.ArrayList;
import java.util.List;

import static com.duan.lynkmusic.UiTheme.*;

/**
 * 首次启动 / 重新查看的协议页：可滚动的「使用条款 + 隐私说明 + 开源致谢」，
 * 底部固定「不同意并退出 / 同意并继续」（只读查看时为「返回」）。
 * 文本在 onSizeChanged 时预先折行缓存，onDraw 不分配对象。
 */
public final class DisclaimerView extends View {
    interface Actions {
        void onAgree();
        void onDecline();
        void openUrl(String url);
    }

    private static final int ST_TITLE = 0;
    private static final int ST_SUB = 1;
    private static final int ST_SECTION = 2;
    private static final int ST_BODY = 3;
    private static final int ST_LINK = 4;
    private static final int ST_SMALL = 5;

    private static final class RawBlock {
        final String text;
        final int style;
        final String url;

        RawBlock(String text, int style, String url) {
            this.text = text;
            this.style = style;
            this.url = url;
        }
    }

    private static final class Line {
        String text;
        int style;
        String url;
        float y;
        float height;
        float width;
    }

    private static final class LinkHit {
        float l, t, r, b;
        String url;
    }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Typeface tfRegular = Typeface.create("sans-serif", Typeface.NORMAL);
    private final Typeface tfBold = Typeface.create("sans-serif", Typeface.BOLD);
    private final List<RawBlock> raw = new ArrayList<>();
    private final List<Line> lines = new ArrayList<>();
    private final List<LinkHit> linkHits = new ArrayList<>();
    private final Actions actions;
    private final boolean readOnly;
    private final int touchSlop;

    private float s = 1f;
    private float pad;
    private float contentTop;
    private float contentBottom;
    private float totalHeight;
    private float scroll;
    private float maxScroll;
    private float downY;
    private float lastY;
    private boolean dragging;
    private float btnTop, btnBottom;
    private float declineL, declineR, agreeL, agreeR;
    private boolean layoutBuilt;

    public DisclaimerView(Context context, Actions actions) {
        this(context, actions, false);
    }

    public DisclaimerView(Context context, Actions actions, boolean readOnly) {
        super(context);
        this.actions = actions;
        this.readOnly = readOnly;
        this.touchSlop = Math.max(ViewConfiguration.get(context).getScaledTouchSlop(), 16);
        buildRaw();
        setBackgroundColor(BG);
        setFocusable(true);
        setFocusableInTouchMode(true);
    }

    private void buildRaw() {
        raw.add(new RawBlock("使用条款与隐私说明", ST_TITLE, null));
        raw.add(new RawBlock("云朵音乐 · 协议版本 " + Policies.CONSENT_VERSION_NAME, ST_SUB, null));
        raw.add(new RawBlock("一、使用条款", ST_SECTION, null));
        for (String term : Policies.TERMS) raw.add(new RawBlock(term, ST_BODY, null));
        raw.add(new RawBlock("二、隐私说明", ST_SECTION, null));
        for (String item : Policies.PRIVACY) raw.add(new RawBlock(item, ST_BODY, null));
        raw.add(new RawBlock("三、开源致谢", ST_SECTION, null));
        raw.add(new RawBlock("以下开源项目采用 MIT License，本项目借鉴其接口思路并已用 Java 重写，完整许可见设置-关于或 THIRD_PARTY.md：", ST_BODY, null));
        for (Policies.Project project : Policies.PROJECTS) {
            raw.add(new RawBlock(project.name + "  ·  " + project.license, ST_BODY, null));
            raw.add(new RawBlock(project.copyright, ST_SMALL, null));
            raw.add(new RawBlock(project.url, ST_LINK, project.url));
            raw.add(new RawBlock(project.borrowNote, ST_BODY, null));
        }
        raw.add(new RawBlock("MIT 许可证全文可在「设置 → 关于 → 开源致谢 → 查看 MIT 许可证全文」中查看。", ST_SMALL, null));
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        rebuildLayout(w, h);
    }

    private float px(float base) {
        return base * s;
    }

    private void rebuildLayout(int w, int h) {
        if (w <= 0 || h <= 0) return;
        s = Math.min(w / 2560f, h / 1600f);
        if (s < 0.35f) s = 0.35f;
        pad = px(56f);
        contentTop = px(28f);
        float buttonBarH = px(126f);
        contentBottom = h - buttonBarH - px(12f);
        btnBottom = h - px(26f);
        btnTop = btnBottom - px(78f);
        float gap = px(22f);
        float declineW = px(260f);
        float agreeW = px(320f);
        declineL = pad;
        declineR = pad + declineW;
        agreeR = w - pad;
        agreeL = agreeR - agreeW;
        if (readOnly) {
            agreeL = w / 2f - px(160f);
            agreeR = w / 2f + px(160f);
        }

        lines.clear();
        linkHits.clear();
        float maxWidth = w - pad * 2f;
        float y = 0f;
        for (RawBlock block : raw) {
            float size;
            Typeface tf;
            int color;
            float lineHeight;
            switch (block.style) {
                case ST_TITLE:
                    size = px(42f); tf = tfBold; color = TEXT; lineHeight = px(58f); break;
                case ST_SUB:
                    size = px(23f); tf = tfRegular; color = MUTED; lineHeight = px(38f); break;
                case ST_SECTION:
                    size = px(32f); tf = tfBold; color = TEXT; lineHeight = px(58f); break;
                case ST_LINK:
                    size = px(24f); tf = tfRegular; color = MUTED; lineHeight = px(40f); break;
                case ST_SMALL:
                    size = px(21f); tf = tfRegular; color = DIM; lineHeight = px(36f); break;
                default:
                    size = px(26f); tf = tfRegular; color = TEXT; lineHeight = px(42f); break;
            }
            if (block.style == ST_SECTION || block.style == ST_TITLE) y += px(14f);
            List<String> wrapped = wrap(block.text, size, tf, maxWidth);
            for (String piece : wrapped) {
                Line line = new Line();
                line.text = piece;
                line.style = block.style;
                line.url = block.url;
                line.y = y;
                line.height = lineHeight;
                text.setTextSize(size);
                text.setTypeface(tf);
                line.width = text.measureText(piece);
                lines.add(line);
                if (block.style == ST_LINK) {
                    LinkHit hit = new LinkHit();
                    hit.l = pad;
                    hit.t = y - lineHeight * 0.2f;
                    hit.r = pad + Math.min(maxWidth, line.width + px(8f));
                    hit.b = y + lineHeight * 0.9f;
                    hit.url = block.url;
                    linkHits.add(hit);
                }
                y += lineHeight;
            }
            y += gap * 0.45f;
        }
        totalHeight = y + px(30f);
        maxScroll = Math.max(0, totalHeight - (contentBottom - contentTop));
        if (scroll > maxScroll) scroll = maxScroll;
        if (scroll < 0) scroll = 0;
        layoutBuilt = true;
    }

    private List<String> wrap(String value, float size, Typeface tf, float maxWidth) {
        List<String> out = new ArrayList<>();
        text.setTextSize(size);
        text.setTypeface(tf);
        if (text.measureText(value) <= maxWidth) {
            out.add(value);
            return out;
        }
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch == '\n') {
                out.add(current.toString());
                current.setLength(0);
                continue;
            }
            current.append(ch);
            if (text.measureText(current.toString()) > maxWidth) {
                current.deleteCharAt(current.length() - 1);
                if (current.length() > 0) out.add(current.toString());
                current.setLength(0);
                current.append(ch);
            }
        }
        if (current.length() > 0) out.add(current.toString());
        return out;
    }

    @Override protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (!layoutBuilt) rebuildLayout(w, h);

        paint.setStyle(Paint.Style.FILL);
        paint.setColor(BG);
        c.drawRect(0, 0, w, h, paint);

        // 顶部标题条
        paint.setColor(PANEL);
        c.drawRect(0, 0, w, px(12f), paint);

        c.save();
        c.clipRect(0, contentTop - px(6f), w, contentBottom);
        for (int i = 0; i < lines.size(); i++) {
            Line line = lines.get(i);
            float y = contentTop + line.y - scroll;
            if (y + line.height < contentTop - px(20f) || y > contentBottom + px(20f)) continue;
            drawLine(c, line, y);
        }
        c.restore();

        if (maxScroll > 0) {
            float trackTop = contentTop;
            float trackBottom = contentBottom;
            float viewport = trackBottom - trackTop;
            float thumbH = Math.max(px(60f), viewport * viewport / (totalHeight + viewport));
            float thumbY = trackTop + (viewport - thumbH) * scroll / maxScroll;
            paint.setColor(LINE);
            c.drawRoundRect(w - px(14f), thumbY, w - px(7f), thumbY + thumbH, px(3.5f), px(3.5f), paint);
        }

        // 底部固定按钮区
        paint.setColor(PANEL);
        c.drawRect(0, h - px(126f), w, h, paint);
        paint.setColor(HAIRLINE);
        c.drawRect(0, h - px(126f), w, h - px(126f) + Math.max(1f, px(1f)), paint);

        if (readOnly) {
            drawButton(c, agreeL, btnTop, agreeR, btnBottom, ACCENT, ACCENT_DK, "返回");
        } else {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(SURFACE);
            c.drawRoundRect(declineL, btnTop, declineR, btnBottom, px(R_BTN), px(R_BTN), paint);
            strokePaint();
            c.drawRoundRect(declineL, btnTop, declineR, btnBottom, px(R_BTN), px(R_BTN), strokePaintObj);
            setText(px(26f), DANGER, tfBold);
            float tw = text.measureText("不同意并退出");
            c.drawText("不同意并退出", (declineL + declineR - tw) / 2f,
                    (btnTop + btnBottom) / 2f + px(9f), text);
            drawButton(c, agreeL, btnTop, agreeR, btnBottom, ACCENT, ACCENT_DK, "同意并继续");
        }
    }

    private final Paint strokePaintObj = new Paint(Paint.ANTI_ALIAS_FLAG);

    private void strokePaint() {
        strokePaintObj.setStyle(Paint.Style.STROKE);
        strokePaintObj.setStrokeWidth(Math.max(1f, px(1f)));
        strokePaintObj.setColor(HAIRLINE);
    }

    private void drawButton(Canvas c, float l, float t, float r, float b, int bg, int fg, String label) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(bg);
        c.drawRoundRect(l, t, r, b, px(R_BTN), px(R_BTN), paint);
        setText(px(27f), fg, tfBold);
        float tw = text.measureText(label);
        c.drawText(label, (l + r - tw) / 2f, (t + b) / 2f + px(9f), text);
    }

    private void drawLine(Canvas c, Line line, float baseline) {
        float size;
        Typeface tf;
        int color;
        switch (line.style) {
            case ST_TITLE: size = px(42f); tf = tfBold; color = TEXT; break;
            case ST_SUB: size = px(23f); tf = tfRegular; color = MUTED; break;
            case ST_SECTION: size = px(32f); tf = tfBold; color = TEXT; break;
            case ST_LINK: size = px(24f); tf = tfRegular; color = ACCENT; break;
            case ST_SMALL: size = px(21f); tf = tfRegular; color = DIM; break;
            default: size = px(26f); tf = tfRegular; color = TEXT; break;
        }
        setText(size, color, tf);
        float baselineY = baseline + line.height * 0.72f;
        float tx = pad;
        if (line.style == ST_SECTION) {
            float barW = Math.max(4f, px(4f));
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(ACCENT);
            c.drawRoundRect(pad, baselineY - size * 0.80f, pad + barW, baselineY + size * 0.12f,
                    barW / 2f, barW / 2f, paint);
            tx = pad + px(16f);
        }
        c.drawText(line.text, tx, baselineY, text);
        if (line.style == ST_LINK) {
            paint.setColor(alpha(ACCENT, 0x66));
            c.drawRect(pad, baselineY + px(4f), pad + line.width,
                    baselineY + px(4f) + Math.max(1f, px(1.5f)), paint);
        }
    }

    private void setText(float size, int color, Typeface tf) {
        text.setTextSize(size);
        text.setColor(color);
        text.setTypeface(tf);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        float x = event.getX(), y = event.getY();
        int action = event.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                downY = y;
                lastY = y;
                dragging = false;
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dy = y - lastY;
                if (Math.abs(y - downY) > touchSlop) dragging = true;
                if (dragging) {
                    scroll = Math.max(0, Math.min(maxScroll, scroll - dy));
                    invalidate();
                }
                lastY = y;
                return true;
            }
            case MotionEvent.ACTION_UP:
                if (!dragging) handleClick(x, y);
                dragging = false;
                return true;
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                return true;
            default:
                return true;
        }
    }

    private void handleClick(float x, float y) {
        if (y >= btnTop && y <= btnBottom) {
            if (readOnly) {
                actions.onAgree();
                return;
            }
            if (x >= declineL && x <= declineR) {
                actions.onDecline();
                return;
            }
            if (x >= agreeL && x <= agreeR) {
                actions.onAgree();
                return;
            }
        }
        if (y >= contentTop && y <= contentBottom) {
            float contentY = y - contentTop + scroll;
            for (int i = 0; i < linkHits.size(); i++) {
                LinkHit hit = linkHits.get(i);
                if (x >= hit.l && x <= hit.r && contentY >= hit.t && contentY <= hit.b) {
                    actions.openUrl(hit.url);
                    return;
                }
            }
        }
    }
}
