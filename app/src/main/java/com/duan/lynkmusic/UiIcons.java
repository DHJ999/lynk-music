package com.duan.lynkmusic;

import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.SystemClock;

/**
 * 统一矢量图标绘制工具（零每帧分配：全部复用调用方的 Paint 与 Path）。
 */
final class UiIcons {
    private UiIcons() { }

    /** 100x100 归一化双音符，供无封面占位复用（不依赖字体里的 ♪/♫ 字形）。 */
    static Path buildMusicNotePath() {
        Path p = new Path();
        Matrix m = new Matrix();
        RectF oval = new RectF(-11f, -8.5f, 11f, 8.5f);

        Path head = new Path();
        head.addOval(oval, Path.Direction.CW);
        m.setRotate(-22f, 0f, 0f);
        head.transform(m);
        m.setTranslate(28.5f, 77f);
        head.transform(m);
        p.addPath(head);

        head = new Path();
        head.addOval(oval, Path.Direction.CW);
        m.setRotate(-22f, 0f, 0f);
        head.transform(m);
        m.setTranslate(72.5f, 67f);
        head.transform(m);
        p.addPath(head);

        p.addRect(35f, 25f, 41f, 77f, Path.Direction.CW);
        p.addRect(79f, 15f, 85f, 67f, Path.Direction.CW);
        p.moveTo(35f, 23f);
        p.lineTo(85f, 12f);
        p.lineTo(85f, 26f);
        p.lineTo(35f, 37f);
        p.close();
        return p;
    }

    static void drawMusicSymbol(Canvas c, Paint paint, Path musicNotePath,
                                float cx, float cy, float box, int color) {
        if (box <= 0f) return;
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(null);
        paint.setColor(color);
        float k = box / 100f;
        c.save();
        c.translate(cx - box / 2f, cy - box / 2f);
        c.scale(k, k);
        c.drawPath(musicNotePath, paint);
        c.restore();
    }

    static void search(Canvas c, Paint strokePaint, float s, float cx, float cy, float r, int color) {
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(2.4f * s);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setColor(color);
        c.drawCircle(cx - r * 0.15f, cy - r * 0.15f, r * 0.62f, strokePaint);
        c.drawLine(cx + r * 0.32f, cy + r * 0.32f, cx + r * 0.9f, cy + r * 0.9f, strokePaint);
        strokePaint.setStrokeCap(Paint.Cap.BUTT);
    }

    static void gear(Canvas c, Paint paint, Path iconPath, float cx, float cy, float r, int color) {
        float outerR = r * 1.02f;
        float rootR = r * 0.72f;
        int teeth = 8;
        double pitch = Math.PI * 2 / teeth;
        iconPath.reset();
        iconPath.setFillType(Path.FillType.EVEN_ODD);
        for (int i = 0; i < teeth; i++) {
            double base = i * pitch;
            double aRoot1 = base - pitch * 0.30;
            double aTip1 = base - pitch * 0.16;
            double aTip2 = base + pitch * 0.16;
            double aRoot2 = base + pitch * 0.30;
            double aGap = base + pitch * 0.50;
            float x1 = cx + (float) Math.cos(aRoot1) * rootR;
            float y1 = cy + (float) Math.sin(aRoot1) * rootR;
            if (i == 0) iconPath.moveTo(x1, y1);
            else iconPath.lineTo(x1, y1);
            iconPath.lineTo(cx + (float) Math.cos(aTip1) * outerR,
                    cy + (float) Math.sin(aTip1) * outerR);
            iconPath.lineTo(cx + (float) Math.cos(aTip2) * outerR,
                    cy + (float) Math.sin(aTip2) * outerR);
            iconPath.lineTo(cx + (float) Math.cos(aRoot2) * rootR,
                    cy + (float) Math.sin(aRoot2) * rootR);
            iconPath.lineTo(cx + (float) Math.cos(aGap) * rootR,
                    cy + (float) Math.sin(aGap) * rootR);
        }
        iconPath.close();
        iconPath.addCircle(cx, cy, r * 0.30f, Path.Direction.CCW);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
        c.drawPath(iconPath, paint);
    }

    static void heart(Canvas c, Paint paint, Paint strokePaint, Path iconPath,
                      float s, float cx, float cy, float size, int color, boolean filled) {
        iconPath.reset();
        float x = cx, y = cy;
        iconPath.moveTo(x, y + size * 0.78f);
        iconPath.cubicTo(x - size * 1.25f, y - size * 0.05f, x - size * 0.62f, y - size * 1.02f, x, y - size * 0.36f);
        iconPath.cubicTo(x + size * 0.62f, y - size * 1.02f, x + size * 1.25f, y - size * 0.05f, x, y + size * 0.78f);
        iconPath.close();
        if (filled) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(color);
            c.drawPath(iconPath, paint);
        } else {
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(2.2f * s);
            strokePaint.setStrokeJoin(Paint.Join.ROUND);
            strokePaint.setColor(color);
            c.drawPath(iconPath, strokePaint);
        }
    }

    static void plus(Canvas c, Paint strokePaint, float s, float cx, float cy, float r, int color) {
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(2.6f * s);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setColor(color);
        c.drawLine(cx - r, cy, cx + r, cy, strokePaint);
        c.drawLine(cx, cy - r, cx, cy + r, strokePaint);
        strokePaint.setStrokeCap(Paint.Cap.BUTT);
    }

    static void close(Canvas c, Paint strokePaint, float s, float cx, float cy, float r, int color) {
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(2.8f * s);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setColor(color);
        c.drawLine(cx - r, cy - r, cx + r, cy + r, strokePaint);
        c.drawLine(cx + r, cy - r, cx - r, cy + r, strokePaint);
        strokePaint.setStrokeCap(Paint.Cap.BUTT);
    }

    static void play(Canvas c, Paint paint, Path iconPath, float cx, float cy, float size, int color) {
        iconPath.reset();
        iconPath.moveTo(cx - size * 0.52f, cy - size * 0.86f);
        iconPath.lineTo(cx + size * 0.86f, cy);
        iconPath.lineTo(cx - size * 0.52f, cy + size * 0.86f);
        iconPath.close();
        // 填充 + 同色圆角描边：三角形顶点更圆润，不再显得尖锐
        paint.setStyle(Paint.Style.FILL_AND_STROKE);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeWidth(size * 0.16f);
        paint.setColor(color);
        c.drawPath(iconPath, paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setStrokeJoin(Paint.Join.MITER);
        paint.setStrokeWidth(0f);
    }

    /** 实心上一首/下一首：圆角实心三角 + 圆角竖条，远距离识别度高于线框。 */
    static void skipFilled(Canvas c, Paint paint, Path iconPath,
                           float cx, float cy, float size, int color, boolean forward) {
        float dir = forward ? 1f : -1f;
        float round = size * 0.14f;
        iconPath.reset();
        float apex = cx + dir * size * 0.62f;
        float base = cx - dir * size * 0.78f;
        iconPath.moveTo(apex, cy);
        iconPath.lineTo(base, cy - size * 0.74f);
        iconPath.lineTo(base, cy + size * 0.74f);
        iconPath.close();
        paint.setStyle(Paint.Style.FILL_AND_STROKE);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeWidth(round);
        paint.setColor(color);
        c.drawPath(iconPath, paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setStrokeJoin(Paint.Join.MITER);
        paint.setStrokeWidth(0f);
        float barW = size * 0.22f;
        float barX = cx + dir * size * 0.80f;
        float l = forward ? barX : barX - barW;
        c.drawRoundRect(l, cy - size * 0.80f, l + barW, cy + size * 0.80f,
                barW / 2f, barW / 2f, paint);
    }

    /** 更多操作：水平三点。 */
    static void more(Canvas c, Paint paint, float cx, float cy, float size, int color) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
        float r = size * 0.17f;
        float gap = size * 0.62f;
        c.drawCircle(cx - gap, cy, r, paint);
        c.drawCircle(cx, cy, r, paint);
        c.drawCircle(cx + gap, cy, r, paint);
    }

    /** 正在播放的均衡器条（4 根圆角竖条，heights 为 0..1 相对高度）。 */
    static void equalizer(Canvas c, Paint paint, float cx, float cy, float box, int color,
                          float h0, float h1, float h2, float h3) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
        float barW = box * 0.15f;
        float gap = box * 0.11f;
        float total = barW * 4f + gap * 3f;
        float x = cx - total / 2f;
        float bottom = cy + box * 0.40f;
        float maxH = box * 0.80f;
        float[] hs = EQ_TMP;
        hs[0] = h0; hs[1] = h1; hs[2] = h2; hs[3] = h3;
        for (int i = 0; i < 4; i++) {
            float bh = Math.max(barW, maxH * hs[i]);
            c.drawRoundRect(x, bottom - bh, x + barW, bottom, barW / 2f, barW / 2f, paint);
            x += barW + gap;
        }
    }

    private static final float[] EQ_TMP = new float[4];

    static void pause(Canvas c, Paint paint, float cx, float cy, float size, int color) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
        float barW = size * 0.34f;
        c.drawRoundRect(cx - size * 0.62f, cy - size * 0.85f, cx - size * 0.62f + barW, cy + size * 0.85f,
                barW * 0.25f, barW * 0.25f, paint);
        c.drawRoundRect(cx + size * 0.62f - barW, cy - size * 0.85f, cx + size * 0.62f, cy + size * 0.85f,
                barW * 0.25f, barW * 0.25f, paint);
    }

    static void skip(Canvas c, Paint strokePaint, Path iconPath, float s,
                     float cx, float cy, float size, int color, boolean forward) {
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(2.8f * s);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        strokePaint.setColor(color);
        float dir = forward ? 1f : -1f;
        float barX = cx + dir * size * 1.02f;
        c.drawLine(barX, cy - size * 0.78f, barX, cy + size * 0.78f, strokePaint);
        iconPath.reset();
        float apex = cx + dir * size * 0.78f;
        float base = cx - dir * size * 0.72f;
        iconPath.moveTo(apex, cy);
        iconPath.lineTo(base, cy - size * 0.78f);
        iconPath.lineTo(base, cy + size * 0.78f);
        iconPath.close();
        c.drawPath(iconPath, strokePaint);
        strokePaint.setStrokeCap(Paint.Cap.BUTT);
        strokePaint.setStrokeJoin(Paint.Join.MITER);
    }

    static void modeArrows(Canvas c, Paint paint, Paint strokePaint, Path iconPath,
                           float s, float cx, float cy, float size, int color, int mode) {
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(2.2f * s);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        strokePaint.setColor(color);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
        if (mode == 3) {
            c.drawLine(cx - size, cy - size * 0.52f, cx + size * 0.35f, cy + size * 0.52f, strokePaint);
            c.drawLine(cx - size, cy + size * 0.52f, cx + size * 0.35f, cy - size * 0.52f, strokePaint);
            iconPath.reset();
            iconPath.moveTo(cx + size * 0.95f, cy - size * 0.52f);
            iconPath.lineTo(cx + size * 0.35f, cy - size * 0.80f);
            iconPath.lineTo(cx + size * 0.35f, cy - size * 0.24f);
            iconPath.close();
            c.drawPath(iconPath, paint);
            iconPath.reset();
            iconPath.moveTo(cx + size * 0.95f, cy + size * 0.52f);
            iconPath.lineTo(cx + size * 0.35f, cy + size * 0.80f);
            iconPath.lineTo(cx + size * 0.35f, cy + size * 0.24f);
            iconPath.close();
            c.drawPath(iconPath, paint);
        } else if (mode == 0) {
            c.drawLine(cx - size * 0.85f, cy, cx + size * 0.62f, cy, strokePaint);
            iconPath.reset();
            iconPath.moveTo(cx + size * 0.96f, cy);
            iconPath.lineTo(cx + size * 0.28f, cy - size * 0.58f);
            iconPath.lineTo(cx + size * 0.28f, cy + size * 0.58f);
            iconPath.close();
            c.drawPath(iconPath, paint);
        } else {
            c.drawArc(cx - size * 0.9f, cy - size * 0.62f, cx + size * 0.9f, cy + size * 0.62f,
                    200f, 300f, false, strokePaint);
            iconPath.reset();
            iconPath.moveTo(cx + size * 0.95f, cy - size * 0.70f);
            iconPath.lineTo(cx + size * 0.95f, cy - size * 0.12f);
            iconPath.lineTo(cx + size * 0.38f, cy - size * 0.28f);
            iconPath.close();
            c.drawPath(iconPath, paint);
        }
    }

    static void queue(Canvas c, Paint strokePaint, Path iconPath, float s,
                      float cx, float cy, float size, int color) {
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(2.3f * s);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setColor(color);
        c.drawLine(cx - size, cy - size * 0.52f, cx + size * 0.15f, cy - size * 0.52f, strokePaint);
        c.drawLine(cx - size, cy, cx + size * 0.15f, cy, strokePaint);
        c.drawLine(cx - size, cy + size * 0.52f, cx + size * 0.15f, cy + size * 0.52f, strokePaint);
        iconPath.reset();
        iconPath.moveTo(cx + size * 0.45f, cy - size * 0.32f);
        iconPath.lineTo(cx + size * 0.98f, cy);
        iconPath.lineTo(cx + size * 0.45f, cy + size * 0.32f);
        iconPath.close();
        c.drawPath(iconPath, strokePaint);
        strokePaint.setStrokeCap(Paint.Cap.BUTT);
    }

    /** 下一首播放：空心播放三角 + 右侧顺时针弯箭头。 */
    static void playNext(Canvas c, Paint paint, Paint strokePaint, Path iconPath,
                         float s, float cx, float cy, float size, int color) {
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(2.3f * s);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        strokePaint.setColor(color);
        iconPath.reset();
        iconPath.moveTo(cx - size * 1.05f, cy - size * 1.02f);
        iconPath.lineTo(cx - size * 0.10f, cy);
        iconPath.lineTo(cx - size * 1.05f, cy + size * 1.02f);
        iconPath.close();
        c.drawPath(iconPath, strokePaint);

        float ox = cx + size * 0.55f;
        float oy = cy - size * 0.05f;
        float r = size * 0.72f;
        float start = -55f;
        float sweep = 175f;
        c.drawArc(ox - r, oy - r, ox + r, oy + r, start, sweep, false, strokePaint);
        double end = Math.toRadians(start + sweep);
        float ex = ox + (float) Math.cos(end) * r;
        float ey = oy + (float) Math.sin(end) * r;
        float tx = (float) Math.cos(end + Math.PI / 2.0);
        float ty = (float) Math.sin(end + Math.PI / 2.0);
        float nx = -ty;
        float ny = tx;
        float bx = ex - tx * size * 0.58f;
        float by = ey - ty * size * 0.58f;
        iconPath.reset();
        iconPath.moveTo(ex + tx * size * 0.16f, ey + ty * size * 0.16f);
        iconPath.lineTo(bx + nx * size * 0.38f, by + ny * size * 0.38f);
        iconPath.lineTo(bx - nx * size * 0.38f, by - ny * size * 0.38f);
        iconPath.close();
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
        c.drawPath(iconPath, paint);
        strokePaint.setStrokeCap(Paint.Cap.BUTT);
        strokePaint.setStrokeJoin(Paint.Join.MITER);
    }

    static void download(Canvas c, Paint strokePaint, float s, float cx, float cy, float size, int color) {
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(2.4f * s);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setColor(color);
        c.drawLine(cx, cy - size * 0.85f, cx, cy + size * 0.28f, strokePaint);
        c.drawLine(cx - size * 0.48f, cy - size * 0.12f, cx, cy + size * 0.32f, strokePaint);
        c.drawLine(cx + size * 0.48f, cy - size * 0.12f, cx, cy + size * 0.32f, strokePaint);
        c.drawLine(cx - size * 0.72f, cy + size * 0.78f, cx + size * 0.72f, cy + size * 0.78f, strokePaint);
        strokePaint.setStrokeCap(Paint.Cap.BUTT);
    }

    static void layers(Canvas c, Paint strokePaint, Path iconPath, float s,
                       float cx, float cy, float size, int color) {
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(2.1f * s);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        strokePaint.setColor(color);
        iconPath.reset();
        iconPath.moveTo(cx, cy - size);
        iconPath.lineTo(cx + size, cy - size * 0.35f);
        iconPath.lineTo(cx, cy + size * 0.3f);
        iconPath.lineTo(cx - size, cy - size * 0.35f);
        iconPath.close();
        c.drawPath(iconPath, strokePaint);
        iconPath.reset();
        iconPath.moveTo(cx - size, cy + size * 0.35f);
        iconPath.lineTo(cx, cy + size);
        iconPath.lineTo(cx + size, cy + size * 0.35f);
        c.drawPath(iconPath, strokePaint);
    }
}
