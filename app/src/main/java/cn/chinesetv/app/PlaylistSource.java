package cn.chinesetv.app;

final class PlaylistSource {
    static final String ID_AUTO = "auto";

    static final PlaylistSource AUTO = new PlaylistSource(
            ID_AUTO,
            "自动（推荐）",
            "自动",
            new String[0]);

    static final PlaylistSource[] REMOTE_SOURCES = new PlaylistSource[] {
            new PlaylistSource(
                    "xiaotian",
                    "综合高清（IPv4）",
                    "综合高清",
                    new String[] {
                            "https://cdn.jsdelivr.net/gh/xiaotian112233/iptv-m3u@main/live.m3u",
                            "https://raw.githubusercontent.com/xiaotian112233/iptv-m3u/main/live.m3u"
                    }),
            new PlaylistSource(
                    "guovin",
                    "央卫聚合（IPv4）",
                    "央卫聚合",
                    new String[] {
                            "https://cdn.jsdelivr.net/gh/Guovin/iptv-api@gd/output/ipv4/result.m3u",
                            "https://raw.githubusercontent.com/Guovin/iptv-api/gd/output/ipv4/result.m3u"
                    }),
            new PlaylistSource(
                    "iptv_org_cn",
                    "国际中文（iptv-org）",
                    "国际中文",
                    new String[] {
                            "https://iptv-org.github.io/iptv/countries/cn.m3u"
                    }),
            new PlaylistSource(
                    "vbskycn",
                    "地方补充（vbskycn）",
                    "地方补充",
                    new String[] {
                            "https://live.zbds.top/tv/iptv4.m3u",
                            "https://cdn.jsdelivr.net/gh/vbskycn/iptv@master/tv/iptv4.m3u"
                    }),
            new PlaylistSource(
                    "fanmingming_v6",
                    "IPv6 直播源（fanmingming）",
                    "IPv6源",
                    new String[] {
                            "https://cdn.jsdelivr.net/gh/fanmingming/live@main/tv/m3u/ipv6.m3u",
                            "https://raw.githubusercontent.com/fanmingming/live/main/tv/m3u/ipv6.m3u"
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
    final String[] urls;

    private PlaylistSource(String id, String label, String shortLabel, String[] urls) {
        this.id = id;
        this.label = label;
        this.shortLabel = shortLabel;
        this.urls = urls;
    }

    boolean isAuto() {
        return ID_AUTO.equals(id);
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
