package com.duan.lynkmusic;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.view.MotionEvent;
import android.view.View;

import java.io.InputStream;

import static com.duan.lynkmusic.UiTheme.*;

/** 赞赏支持页：微信 / 支付宝收款码左右并排等比显示（不裁切二维码）。 */
public final class SupportView extends View {
    interface Listener {
        void onBack();
    }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Typeface tfRegular = Typeface.create("sans-serif", Typeface.NORMAL);
    private final Typeface tfBold = Typeface.create("sans-serif", Typeface.BOLD);
    private final Rect srcRect = new Rect();
    private final Listener listener;
    private Bitmap wechat;
    private Bitmap alipay;

    private float s = 1f;
    private float backL, backT, backR, backB;
    private float cardL1, cardT1, cardR1, cardB1;
    private float cardL2, cardT2, cardR2, cardB2;
    private float qr1L, qr1T, qr1R, qr1B;
    private float qr2L, qr2T, qr2R, qr2B;
    private float label1Y, label2Y;

    public SupportView(Context context, Listener listener) {
        super(context);
        this.listener = listener;
        setBackgroundColor(BG);
        setFocusable(true);
        this.wechat = loadAsset(context, "qr_wechat.png");
        this.alipay = loadAsset(context, "qr_alipay.jpg");
    }

    private static Bitmap loadAsset(Context context, String name) {
        InputStream in = null;
        try {
            in = context.getAssets().open(name);
            return BitmapFactory.decodeStream(in);
        } catch (Exception e) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Exception ignored) { }
        }
    }

    public void destroy() {
        if (wechat != null && !wechat.isRecycled()) wechat.recycle();
        if (alipay != null && !alipay.isRecycled()) alipay.recycle();
        wechat = null;
        alipay = null;
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        s = Math.min(w / 2560f, h / 1600f);
        if (s < 0.35f) s = 0.35f;
        float pad = 40f * s;
        backL = pad;
        backT = 22f * s;
        backR = pad + 180f * s;
        backB = backT + 68f * s;

        float gap = 48f * s;
        float contentW = Math.min(w - pad * 2f, 1560f * s);
        float startX = (w - contentW) / 2f;
        float cardW = (contentW - gap) / 2f;
        float cardsTop = 190f * s;
        float cardsBottom = h - 44f * s;
        float cardH = Math.max(200f * s, cardsBottom - cardsTop);
        cardL1 = startX;
        cardT1 = cardsTop;
        cardR1 = startX + cardW;
        cardB1 = cardsTop + cardH;
        cardL2 = cardR1 + gap;
        cardT2 = cardsTop;
        cardR2 = cardL2 + cardW;
        cardB2 = cardsTop + cardH;

        float innerPad = 30f * s;
        float labelH = 54f * s;
        float availW = cardW - innerPad * 2f;
        float availH = cardH - innerPad * 2f - labelH;
        float qrSize = Math.max(80f * s, Math.min(availW, availH));
        float qx1 = (cardL1 + cardR1 - qrSize) / 2f;
        float qy1 = cardT1 + innerPad + (availH - qrSize) / 2f;
        qr1L = qx1;
        qr1T = qy1;
        qr1R = qx1 + qrSize;
        qr1B = qy1 + qrSize;
        float qx2 = (cardL2 + cardR2 - qrSize) / 2f;
        float qy2 = cardT2 + innerPad + (availH - qrSize) / 2f;
        qr2L = qx2;
        qr2T = qy2;
        qr2R = qx2 + qrSize;
        qr2B = qy2 + qrSize;
        label1Y = cardB1 - innerPad - 12f * s;
        label2Y = cardB2 - innerPad - 12f * s;
    }

    @Override protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (s <= 0) return;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(BG);
        c.drawRect(0, 0, w, h, paint);

        // 返回：圆角描边按钮
        round(c, backL, backT, backR, backB, R_BTN * s, SURFACE);
        roundStroke(c, backL, backT, backR, backB, R_BTN * s, Math.max(1f, 1f * s), HAIRLINE);
        textCentered(c, "‹ 返回", (backL + backR) / 2f, (backT + backB) / 2f + 9f * s, 26f * s, TEXT, tfBold);

        textCentered(c, Policies.SUPPORT_TITLE, w / 2f, 74f * s, 42f * s, TEXT, tfBold);
        textCentered(c, Policies.SUPPORT_NOTICE, w / 2f, 126f * s, 25f * s, MUTED, tfRegular);

        // 两栏采用深曜圆角面板 + 发丝描边
        round(c, cardL1, cardT1, cardR1, cardB1, R_SHEET * s, PANEL);
        roundStroke(c, cardL1, cardT1, cardR1, cardB1, R_SHEET * s, Math.max(1f, 1f * s), alpha(TEXT, 0x16));
        round(c, cardL2, cardT2, cardR2, cardB2, R_SHEET * s, PANEL);
        roundStroke(c, cardL2, cardT2, cardR2, cardB2, R_SHEET * s, Math.max(1f, 1f * s), alpha(TEXT, 0x16));

        drawQr(c, wechat, qr1L, qr1T, qr1R, qr1B, "微信支付");
        drawQr(c, alipay, qr2L, qr2T, qr2R, qr2B, "支付宝");
        textCentered(c, "微信支付", (cardL1 + cardR1) / 2f, label1Y, 28f * s, ACCENT_HI, tfBold);
        textCentered(c, "支付宝", (cardL2 + cardR2) / 2f, label2Y, 28f * s, ACCENT_HI, tfBold);
    }

    private void drawQr(Canvas c, Bitmap bmp, float l, float t, float r, float b, String name) {
        round(c, l - 14f * s, t - 14f * s, r + 14f * s, b + 14f * s, R_CARD * s, QR_WHITE);
        if (bmp == null || bmp.isRecycled()) {
            textCentered(c, "二维码缺失", (l + r) / 2f, (t + b) / 2f, 22f * s, DIM, tfBold);
            return;
        }
        // 等比缩放居中，不裁切
        float bw = bmp.getWidth(), bh = bmp.getHeight();
        float boxW = r - l, boxH = b - t;
        float scale = Math.min(boxW / bw, boxH / bh);
        float dw = bw * scale, dh = bh * scale;
        float dl = l + (boxW - dw) / 2f;
        float dt = t + (boxH - dh) / 2f;
        srcRect.set(0, 0, bmp.getWidth(), bmp.getHeight());
        android.graphics.RectF dst = dstRect;
        dst.set(dl, dt, dl + dw, dt + dh);
        c.drawBitmap(bmp, srcRect, dst, paint);
    }

    private final android.graphics.RectF dstRect = new android.graphics.RectF();

    private void round(Canvas c, float l, float t, float r, float b, float radius, int color) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
        c.drawRoundRect(l, t, r, b, radius, radius, paint);
    }

    private void roundStroke(Canvas c, float l, float t, float r, float b, float radius, float width, int color) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(width);
        paint.setColor(color);
        c.drawRoundRect(l, t, r, b, radius, radius, paint);
    }

    private void textCentered(Canvas c, String value, float cx, float baseline, float size, int color, Typeface tf) {
        text.setTextSize(size);
        text.setColor(color);
        text.setTypeface(tf);
        float w = text.measureText(value);
        c.drawText(value, cx - w / 2f, baseline, text);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_UP) {
            float x = event.getX(), y = event.getY();
            if (x >= backL && x <= backR && y >= backT && y <= backB) {
                listener.onBack();
            }
        }
        return true;
    }
}
