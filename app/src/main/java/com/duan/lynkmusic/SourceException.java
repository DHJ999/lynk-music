package com.duan.lynkmusic;

/**
 * 音源级异常。kind 用于区分「断网 / 超时 / 接口失效 / 无结果 / 无直链 / 需要会员」，
 * 上层据此生成明确的中文提示，而不是把所有失败都说成「搜歌失败」。
 */
public final class SourceException extends Exception {
    public static final int NETWORK = 0;
    public static final int TIMEOUT = 1;
    public static final int API = 2;
    public static final int PARSE = 3;
    public static final int EMPTY = 4;
    public static final int NO_URL = 5;
    public static final int VIP = 6;

    private final int kind;

    public SourceException(int kind, String message) {
        super(message);
        this.kind = kind;
    }

    public SourceException(int kind, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind;
    }

    public int kind() { return kind; }

    /** 是否属于网络/超时类失败（用于区分「接口失效」与「断网」）。 */
    public boolean isTransport() {
        return kind == NETWORK || kind == TIMEOUT;
    }
}
