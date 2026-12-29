package com.duan.lynkmusic;

/**
 * 全应用统一色板与质感常量：深曜墨蓝 + 玉石青绿（旗舰车机暗色座舱风格）。
 *
 * 低反光深海黑底 + 冷白文字层级 + 通透青绿强调色 + 珊瑚红收藏反馈；
 * 以克制的环境微光、细腻发丝描边和圆润几何层次提升整体高级感。
 * 所有界面 View / Activity 统一引用这里，不在各文件内散落颜色值。
 */
public final class UiTheme {
    private UiTheme() { }

    // 背景 / 面板 / 次级面
    public static final int BG = 0xFF070B11;
    public static final int PANEL = 0xFF0C131C;
    public static final int CARD = PANEL;       // 兼容旧布局命名：大面积面板
    public static final int SURFACE = 0xFF14212E;
    public static final int SURFACE_HI = 0xFF1B2C3D;
    public static final int CARD_HI = SURFACE;  // 兼容旧布局命名：次级面 / 按钮底

    // 文字与分隔
    public static final int LINE = 0xFF1D2E3F;
    public static final int HAIRLINE = 0x1AFFFFFF;
    public static final int TEXT = 0xFFF3F7FB;
    public static final int MUTED = 0xFF93A8BA;
    public static final int DIM = 0xFF5D7387;

    // 强调 / 状态
    public static final int ACCENT = 0xFF35D0BA;
    public static final int ACCENT_HI = 0xFF6FF2DF;
    public static final int ACCENT_DK = 0xFF04221E;
    public static final int LIKE = 0xFFFF5E7E;
    public static final int DANGER = 0xFFFF6B6B;
    public static final int WARN = 0xFFF5C451;
    public static final int DANGER_BG = 0xFF2B1A1E;
    public static final int SWITCH_OFF = 0xFF223344;

    // 圆角层级：面板/抽屉 22px，大封面 24px，卡片 14px，按钮 12px
    public static final float R_CARD = 14f;
    public static final float R_BTN = 12f;
    public static final float R_HERO = 24f;
    public static final float R_SHEET = 22f;

    // 无封面渐变占位 & 黑胶盘面
    public static final int PH_TOP = 0xFF1B3345;
    public static final int PH_MID = 0xFF10202D;
    public static final int PH_BOT = 0xFF09121B;
    public static final int VINYL_TOP = 0xFF22394C;
    public static final int VINYL_MID = 0xFF111E2A;
    public static final int VINYL_BOT = 0xFF060B10;

    // 通用半透明遮罩 / 渐变节点
    public static final int SCRIM = 0xC2000000;
    public static final int SCRIM_SOFT = 0xA6000000;
    public static final int COVER_SHADE = 0xA6000000;
    public static final int BG_TOP = 0xFF0E1926;
    public static final int TRANSPARENT = 0x00000000;
    public static final int VINYL_LABEL = 0xFF172734;
    public static final int VINYL_RIM = 0xFF3E5E72;
    /** 二维码白底（保持足够对比度以便扫码识别）。 */
    public static final int QR_WHITE = 0xFFFFFFFF;

    /** 给色板颜色附加透明度（0-255），避免在各界面里写散装十六进制颜色。 */
    public static int alpha(int color, int a) {
        return (color & 0x00FFFFFF) | ((a & 0xFF) << 24);
    }
}
