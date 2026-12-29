package com.duan.lynkmusic;

/** 协议、隐私、开源致谢与赞赏相关的统一文案与常量。 */
final class Policies {
    private Policies() { }

    static final int CONSENT_VERSION = 1;
    static final String CONSENT_VERSION_NAME = "1.0";

    static final String[] TERMS = {
            "1. 本软件仅供学习研究与个人非商业使用，请勿用于任何商业用途。",
            "2. 通过本软件下载或播放的音频内容，其著作权归各自权利人所有。",
            "3. 本软件不存储、不镜像、不分发任何音频内容，仅提供访问公开网络接口的工具。",
            "4. 请勿下载、传播无授权内容；因使用本软件产生的一切后果由使用者自行承担。",
            "5. 网易云、酷我、QQ音乐、酷狗、咪咕等平台名称仅作为音源标识，不代表任何合作、授权或认可关系。",
    };

    static final String[] PRIVACY = {
            "1. 本软件无账号体系、无广告、无统计 SDK，不收集、不上传任何个人身份信息。",
            "2. 本地曲库与 U 盘歌曲只在本机通过 MediaStore 建立索引，不会上传文件列表或音频内容。",
            "3. 播放记录、喜欢、歌单、设置等数据只保存在本机应用私有存储中。",
            "4. 仅当你在搜索页主动发起在线搜索时，搜索关键词才会发送到网易云、酷我、QQ音乐、酷狗、咪咕等第三方接口。第三方服务器可能看到你的网络 IP 地址，其数据处理适用第三方各自的隐私政策。",
            "5. 下载完成的文件保存到 Download/Music，未完成的缓存文件保存到 Download/MusicTemp。",
            "6. 权限用途逐项说明：",
            "· 存储权限：读取本机 / U 盘音乐并写入 Download/Music 下载文件；",
            "· 网络权限：在线搜索、解析播放直链、下载音频以及加载在线歌词 / 封面；",
            "· 网络状态权限：判断当前是否联网，用于区分断网、无结果与接口失效；",
            "· 前台服务权限：界面退出后继续播放音乐并显示媒体通知；",
            "· 唤醒锁权限：播放期间保持 CPU 运行，暂停时释放。",
            "7. 你可以在设置中清空缓存（Download/MusicTemp）或清空下载目录（Download/Music）；卸载应用即删除应用私有数据。",
            "8. 本软件不会在后台自动上传任何数据，也不内置邮箱密码、不使用 SMTP，不会在应用内调起邮件 App。",
    };

    static final class Project {
        final String name;
        final String license;
        final String copyright;
        final String url;
        final String note;
        /** 预拼接文案，避免设置页 onDraw 每次重绘都创建字符串。 */
        final String borrowNote;

        Project(String name, String license, String copyright, String url, String note) {
            this.name = name;
            this.license = license;
            this.copyright = copyright;
            this.url = url;
            this.note = note;
            this.borrowNote = "借鉴：" + (note.startsWith("借鉴") ? note.substring(2) : note);
        }
    }

    static final Project[] PROJECTS = {
            new Project(
                    "RuiC-MusicDock",
                    "MIT License",
                    "Copyright (c) 2026 HRuiCcc",
                    "https://github.com/HRuiCcc/RuiC-MusicDock",
                    "借鉴网易云 / 酷我 / 酷狗公开接口与音频探测思路，已用 Java + HttpURLConnection 重写，未引入第三方库。"),
            new Project(
                    "Meting",
                    "MIT License",
                    "Copyright (c) 2018 METO <i@i-meto.com>",
                    "https://github.com/metowolf/Meting",
                    "借鉴 Provider 分层与「搜索 / 播放直链 / 歌词 / 封面」统一接口设计，已用 Java 重写，未复制加密登录逻辑。"),
            new Project(
                    "CoCo Downloader",
                    "MIT License",
                    "Copyright (c) markcxx",
                    "https://github.com/markcxx/coco-downloader",
                    "借鉴 QQ / 酷狗 / 咪咕渠道清单、煎饼会话流程与错误分类提示思路，已用 Java 重写，未引入 axios / cheerio 等依赖。"),
    };

    static final String SUPPORT_TITLE = "赞赏支持";
    static final String SUPPORT_NOTICE = "自愿支持开发，赞赏不解锁任何功能，也不代表购买音乐版权。";

    static final String[] MIT_FULL = {
            "MIT License",
            "",
            "Copyright (c) 2026 HRuiCcc",
            "Copyright (c) 2018 METO <i@i-meto.com>",
            "Copyright (c) markcxx",
            "",
            "Permission is hereby granted, free of charge, to any person obtaining a copy",
            "of this software and associated documentation files (the \"Software\"), to deal",
            "in the Software without restriction, including without limitation the rights",
            "to use, copy, modify, merge, publish, distribute, sublicense, and/or sell",
            "copies of the Software, and to permit persons to whom the Software is",
            "furnished to do so, subject to the following conditions:",
            "",
            "The above copyright notice and this permission notice shall be included in all",
            "copies or substantial portions of the Software.",
            "",
            "THE SOFTWARE IS PROVIDED \"AS IS\", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR",
            "IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,",
            "FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE",
            "AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER",
            "LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,",
            "OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE",
            "SOFTWARE.",
    };
}
