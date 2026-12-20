package com.duan.lynkmusic;

/**
 * 在线音乐配置。
 *
 * 车机直连聚合接口，不依赖电脑后端，也不需要配置服务器地址。
 */
public final class OnlineConfig {
    /** 搜索超时。每条结果还要额外解析一次直链，给宽一点。 */
    public static final int SEARCH_TIMEOUT_MS = 20000;
    /** 下载连接/读取超时。 */
    public static final int CONNECT_TIMEOUT_MS = 15000;
    public static final int READ_TIMEOUT_MS = 30000;
    /** 每个音源取多少条结果。 */
    public static final int SEARCH_COUNT = 8;

    private OnlineConfig() { }
}
