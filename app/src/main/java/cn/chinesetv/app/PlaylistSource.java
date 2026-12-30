package cn.chinesetv.app;

final class PlaylistSource {
    static final String ID_AUTO = "auto";
    static final int TYPE_AUTO = 0;
    static final int TYPE_MIGU_DIRECT = 1;
    static final int TYPE_M3U = 2;

    static final PlaylistSource AUTO = new PlaylistSource(
            ID_AUTO,
            "自动（画质优先·多源优选）",
            "自动",
            TYPE_AUTO,
            false,
            false,
            new String[0]);

    static final PlaylistSource[] REMOTE_SOURCES = new PlaylistSource[] {
            new PlaylistSource(
                    "migu_direct",
                    "咪咕高清（直连 IPv4）",
                    "咪咕高清",
                    TYPE_MIGU_DIRECT,
                    true,
                    false,
                    new String[0]),
            new PlaylistSource(
                    "migu_dj",
                    "咪咕央卫（高频 IPv4）",
                    "咪咕央卫",
                    TYPE_M3U,
                    true,
                    false,
                    new String[] {
                            "https://gh-proxy.com/https://raw.githubusercontent.com/djshxjsh233/migu/main/live.m3u",
                            "https://hk.gh-proxy.org/https://raw.githubusercontent.com/djshxjsh233/migu/main/live.m3u",
                            "https://gh-proxy.org/https://raw.githubusercontent.com/djshxjsh233/migu/main/live.m3u",
                            "https://raw.githubusercontent.com/djshxjsh233/migu/main/live.m3u"
                    }),
            new PlaylistSource(
                    "migu_willis",
                    "咪咕全频（高清 IPv4）",
                    "咪咕全频",
                    TYPE_M3U,
                    true,
                    false,
                    new String[] {
                            "https://gh-proxy.com/https://raw.githubusercontent.com/willisfeng/migu/main/migu.m3u",
                            "https://hk.gh-proxy.org/https://raw.githubusercontent.com/willisfeng/migu/main/migu.m3u",
                            "https://gh-proxy.org/https://raw.githubusercontent.com/willisfeng/migu/main/migu.m3u",
                            "https://raw.githubusercontent.com/willisfeng/migu/main/migu.m3u"
                    }),
            new PlaylistSource(
                    "mytvb_hd",
                    "1080P 精选（IPv4）",
                    "1080P精选",
                    TYPE_M3U,
                    true,
                    true,
                    new String[] {
                            "https://gh-proxy.com/https://raw.githubusercontent.com/qianxuntudou-ops/MyTVB-live-sources/main/output/channels.m3u8",
                            "https://hk.gh-proxy.org/https://raw.githubusercontent.com/qianxuntudou-ops/MyTVB-live-sources/main/output/channels.m3u8",
                            "https://gh-proxy.org/https://raw.githubusercontent.com/qianxuntudou-ops/MyTVB-live-sources/main/output/channels.m3u8",
                            "https://cdn.jsdelivr.net/gh/qianxuntudou-ops/MyTVB-live-sources@main/output/channels.m3u8",
                            "https://raw.githubusercontent.com/qianxuntudou-ops/MyTVB-live-sources/main/output/channels.m3u8"
                    }),
            new PlaylistSource(
                    "iptv_4k",
                    "4K 超高清（CCTV4K/卫视）",
                    "4K超清",
                    TYPE_M3U,
                    true,
                    false,
                    new String[] {
                            "https://gh-proxy.org/https://raw.githubusercontent.com/1115yt/iptv-4k-gd-gz/main/m3u/4k-all.m3u",
                            "https://gh-proxy.com/https://raw.githubusercontent.com/1115yt/iptv-4k-gd-gz/main/m3u/4k-all.m3u",
                            "https://hk.gh-proxy.org/https://raw.githubusercontent.com/1115yt/iptv-4k-gd-gz/main/m3u/4k-all.m3u",
                            "https://raw.githubusercontent.com/1115yt/iptv-4k-gd-gz/main/m3u/4k-all.m3u"
                    }),
            new PlaylistSource(
                    "best_fan_tri",
                    "三网央卫（best-fan IPv4）",
                    "三网央卫",
                    TYPE_M3U,
                    true,
                    false,
                    new String[] {
                            "https://gh-proxy.org/https://raw.githubusercontent.com/best-fan/iptv-sources/main/cn_all.m3u8",
                            "https://gh-proxy.com/https://raw.githubusercontent.com/best-fan/iptv-sources/main/cn_all.m3u8",
                            "https://hk.gh-proxy.org/https://raw.githubusercontent.com/best-fan/iptv-sources/main/cn_all.m3u8",
                            "https://cdn.jsdelivr.net/gh/best-fan/iptv-sources@main/cn_all.m3u8",
                            "https://raw.githubusercontent.com/best-fan/iptv-sources/main/cn_all.m3u8"
                    }),
            new PlaylistSource(
                    "vbskycn_tri",
                    "三网综合（国内直连 IPv4）",
                    "三网综合",
                    TYPE_M3U,
                    true,
                    false,
                    new String[] {
                            "https://live.zbds.top/tv/iptv4.m3u",
                            "https://gh-proxy.org/https://raw.githubusercontent.com/vbskycn/iptv/master/tv/iptv4.m3u",
                            "https://gh-proxy.com/https://raw.githubusercontent.com/vbskycn/iptv/master/tv/iptv4.m3u",
                            "https://cdn.jsdelivr.net/gh/vbskycn/iptv@master/tv/iptv4.m3u"
                    }),
            new PlaylistSource(
                    "gd_sz_local",
                    "广东/深圳地方（每日测活 IPv4）",
                    "粤深地方",
                    TYPE_M3U,
                    true,
                    false,
                    new String[] {
                            "https://gh-proxy.org/https://raw.githubusercontent.com/1115yt/iptv-4k-gd-gz/main/m3u/gd-gz-all.m3u",
                            "https://gh-proxy.com/https://raw.githubusercontent.com/1115yt/iptv-4k-gd-gz/main/m3u/gd-gz-all.m3u",
                            "https://hk.gh-proxy.org/https://raw.githubusercontent.com/1115yt/iptv-4k-gd-gz/main/m3u/gd-gz-all.m3u",
                            "https://raw.githubusercontent.com/1115yt/iptv-4k-gd-gz/main/m3u/gd-gz-all.m3u"
                    }),
            new PlaylistSource(
                    "migu_itv_4k",
                    "咪咕移动4K（限移动网）",
                    "移动4K",
                    TYPE_M3U,
                    false,
                    false,
                    new String[] {
                            "https://cdn.jsdelivr.net/gh/zhanlala/migu-iptv@main/migu.m3u",
                            "https://gh-proxy.com/https://raw.githubusercontent.com/zhanlala/migu-iptv/main/migu.m3u",
                            "https://raw.githubusercontent.com/zhanlala/migu-iptv/main/migu.m3u"
                    })
    };

    static final PlaylistSource[] ALL_OPTIONS;

    static {
        ALL_OPTIONS = new PlaylistSource[REMOTE_SOURCES.length + 1];
        ALL_OPTIONS[0] = AUTO;
        System.arraycopy(REMOTE_SOURCES, 0, ALL_OPTIONS, 1, REMOTE_SOURCES.length);
    }

    final String id;
    final String label;
    final String shortLabel;
    final int type;
    final boolean autoCandidate;
    final boolean domainAacOnly;
    final String[] urls;

    private PlaylistSource(String id, String label, String shortLabel, int type,
                           boolean autoCandidate, boolean domainAacOnly, String[] urls) {
        this.id = id;
        this.label = label;
        this.shortLabel = shortLabel;
        this.type = type;
        this.autoCandidate = autoCandidate;
        this.domainAacOnly = domainAacOnly;
        this.urls = urls;
    }

    boolean isAuto() {
        return type == TYPE_AUTO;
    }

    boolean isMiguDirect() {
        return type == TYPE_MIGU_DIRECT;
    }

    static PlaylistSource findById(String id) {
        if (id == null) {
            return AUTO;
        }
        for (PlaylistSource source : ALL_OPTIONS) {
            if (source.id.equals(id)) {
                return source;
            }
        }
        return AUTO;
    }

    static int indexOf(PlaylistSource target) {
        for (int i = 0; i < ALL_OPTIONS.length; i++) {
            if (ALL_OPTIONS[i] == target) {
                return i;
            }
        }
        return 0;
    }

    static String[] optionLabels() {
        String[] labels = new String[ALL_OPTIONS.length];
        for (int i = 0; i < ALL_OPTIONS.length; i++) {
            labels[i] = ALL_OPTIONS[i].label;
        }
        return labels;
    }
}
