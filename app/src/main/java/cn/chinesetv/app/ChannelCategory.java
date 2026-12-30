package cn.chinesetv.app;

import java.util.Locale;

final class ChannelCategory {
    static final int ALL = 0;
    static final int CCTV = 1;
    static final int SATELLITE = 2;
    static final int GUANGDONG = 3;
    static final int OTHER = 4;
    static final int COUNT = 5;

    static final String[] LABELS = new String[] {
            "全部",
            "CCTV",
            "地方卫视",
            "广东地区",
            "其他"
    };

    private static final String[] GUANGDONG_KEYWORDS = new String[] {
            "广东", "广州", "深圳", "珠江", "大湾区", "南方", "嘉佳卡通", "岭南",
            "佛山", "东莞", "珠海", "中山", "惠州", "汕头", "江门", "湛江", "茂名",
            "肇庆", "梅州", "汕尾", "河源", "阳江", "清远", "潮州", "揭阳", "云浮",
            "韶关", "顺德", "南海", "番禺", "花都", "增城", "从化", "龙岗", "宝安",
            "潮汕", "客家", "粤语", "粤视", "GRT", "TVS"
    };

    private static final String[] GUANGDONG_GROUP_KEYWORDS = new String[] {
            "广东", "广州", "深圳", "大湾区", "粤"
    };

    private static final String[] DEDUPE_SUFFIXES = new String[] {
            "超高清", "超清", "高清", "标清", "蓝光", "频道",
            "1080P", "720P", "4K", "8K", "UHD", "FHD", "HD", "SD"
    };

    private ChannelCategory() {
    }

    static boolean matches(Channel channel, int category) {
        if (channel == null) {
            return false;
        }
        switch (category) {
            case ALL:
                return true;
            case CCTV:
                return isCctv(channel);
            case SATELLITE:
                return isSatellite(channel);
            case GUANGDONG:
                return isGuangdong(channel);
            case OTHER:
                return !isCctv(channel) && !isSatellite(channel) && !isGuangdong(channel);
            default:
                return true;
        }
    }

    static boolean isCctv(Channel channel) {
        String cleanName = stripBracketTags(channel.name);
        if (cleanName.contains("卫视")) {
            return false;
        }
        String upper = cleanName.toUpperCase(Locale.US);
        if (upper.contains("CCTV")
                || upper.contains("CGTN")
                || cleanName.contains("央视")
                || cleanName.contains("中央")) {
            return true;
        }
        String cleanGroup = stripBracketTags(channel.groupTitle);
        if (cleanGroup.length() > 0) {
            String upperGroup = cleanGroup.toUpperCase(Locale.US);
            if (cleanGroup.contains("央视") || upperGroup.contains("CCTV")) {
                return true;
            }
        }
        return false;
    }

    static boolean isSatellite(Channel channel) {
        if (isCctv(channel)) {
            return false;
        }
        String cleanName = stripBracketTags(channel.name);
        if (cleanName.contains("卫视")) {
            return true;
        }
        String cleanGroup = stripBracketTags(channel.groupTitle);
        return cleanGroup.contains("卫视");
    }

    static boolean isExcludedChannelName(String name) {
        if (name == null || name.length() == 0) {
            return false;
        }
        String cleanName = stripBracketTags(name);
        return cleanName.contains("深圳都市")
                || cleanName.contains("深圳电视剧")
                || cleanName.contains("深圳移动")
                || cleanName.contains("深圳国际")
                || cleanName.contains("深圳國際");
    }

    static boolean isShenzhen(Channel channel) {
        if (channel == null || isScenicWebcam(channel) || isExcludedChannelName(channel.name)) {
            return false;
        }
        String cleanName = stripBracketTags(channel.name);
        return cleanName.contains("深圳") || cleanName.contains("深视");
    }

    static boolean isGuangdong(Channel channel) {
        if (channel == null || isScenicWebcam(channel) || isExcludedChannelName(channel.name)) {
            return false;
        }
        String cleanName = stripBracketTags(channel.name);
        String upper = cleanName.toUpperCase(Locale.US);
        for (String keyword : GUANGDONG_KEYWORDS) {
            if (cleanName.contains(keyword) || upper.contains(keyword)) {
                return true;
            }
        }
        String cleanGroup = stripBracketTags(channel.groupTitle);
        if (cleanGroup.length() > 0) {
            for (String keyword : GUANGDONG_GROUP_KEYWORDS) {
                if (cleanGroup.contains(keyword)) {
                    return true;
                }
            }
        }
        return false;
    }

    static boolean isScenicWebcam(Channel channel) {
        if (channel == null) {
            return false;
        }
        String group = channel.groupTitle != null ? channel.groupTitle : "";
        if (group.contains("景观") || group.contains("熊猫") || "iPanda".equalsIgnoreCase(group)) {
            return true;
        }
        String url = channel.url != null ? channel.url.toLowerCase(Locale.US) : "";
        return url.contains("/livechina/");
    }

    static String dedupeKey(String name) {
        String clean = stripAllBracketTags(name).toUpperCase(Locale.US);
        StringBuilder compact = new StringBuilder(clean.length());
        for (int i = 0; i < clean.length(); i++) {
            char ch = clean.charAt(i);
            if (!Character.isWhitespace(ch) && ch != '-' && ch != '_' && ch != '｜' && ch != '|') {
                compact.append(ch);
            }
        }
        String key = compact.toString();
        if ("广东4K超高清".equals(key) || "广东4K".equals(key)) {
            return "广东4K";
        }
        boolean stripped = true;
        while (stripped && key.length() > 2) {
            stripped = false;
            for (String suffix : DEDUPE_SUFFIXES) {
                if (key.endsWith(suffix) && key.length() > suffix.length() + 1) {
                    key = key.substring(0, key.length() - suffix.length());
                    stripped = true;
                    break;
                }
            }
        }
        if ("珠江".equals(key) || "珠江台".equals(key)) {
            return "广东珠江";
        }
        if ("南方卫视".equals(key)) {
            return "大湾区卫视";
        }
        if ("广东影视".equals(key)) {
            return "南方影视";
        }
        if ("深圳财经".equals(key)) {
            return "深圳财经生活";
        }
        if ("深圳移动电视".equals(key)) {
            return "深圳移动";
        }
        if ("深圳國際".equals(key)) {
            return "深圳国际";
        }
        return key;
    }

    static int guangdongSortRank(String dedupeKey) {
        // Pin all Shenzhen-related channels at the top of the Guangdong category.
        if ("深圳卫视".equals(dedupeKey)) {
            return 0;
        }
        if ("深圳直播".equals(dedupeKey)) {
            return 1;
        }
        if ("深圳少儿".equals(dedupeKey)) {
            return 2;
        }
        if ("深圳财经生活".equals(dedupeKey)) {
            return 3;
        }
        if (dedupeKey.startsWith("深圳") || dedupeKey.startsWith("深视")) {
            return 4;
        }
        if ("广东卫视".equals(dedupeKey)) {
            return 7;
        }
        if ("大湾区卫视".equals(dedupeKey)) {
            return 8;
        }
        if ("广东珠江".equals(dedupeKey)) {
            return 9;
        }
        if ("广东体育".equals(dedupeKey)) {
            return 10;
        }
        if (dedupeKey.startsWith("广东")) {
            return 11;
        }
        if (dedupeKey.startsWith("广州")) {
            return 12;
        }
        if (dedupeKey.startsWith("南方") || dedupeKey.contains("嘉佳")) {
            return 13;
        }
        return 14;
    }

    static String stripBracketTags(String text) {
        if (text == null || text.length() == 0) {
            return "";
        }
        StringBuilder result = new StringBuilder(text.length());
        int squareDepth = 0;
        int cjkBracketDepth = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '[') {
                squareDepth++;
            } else if (ch == ']') {
                if (squareDepth > 0) {
                    squareDepth--;
                }
            } else if (ch == '【') {
                cjkBracketDepth++;
            } else if (ch == '】') {
                if (cjkBracketDepth > 0) {
                    cjkBracketDepth--;
                }
            } else if (squareDepth == 0 && cjkBracketDepth == 0) {
                result.append(ch);
            }
        }
        String trimmed = result.toString().trim();
        return trimmed.length() > 0 ? trimmed : text.trim();
    }

    private static String stripAllBracketTags(String text) {
        String first = stripBracketTags(text);
        StringBuilder result = new StringBuilder(first.length());
        int parenDepth = 0;
        int cjkParenDepth = 0;
        for (int i = 0; i < first.length(); i++) {
            char ch = first.charAt(i);
            if (ch == '(') {
                parenDepth++;
            } else if (ch == ')') {
                if (parenDepth > 0) {
                    parenDepth--;
                }
            } else if (ch == '（') {
                cjkParenDepth++;
            } else if (ch == '）') {
                if (cjkParenDepth > 0) {
                    cjkParenDepth--;
                }
            } else if (parenDepth == 0 && cjkParenDepth == 0) {
                result.append(ch);
            }
        }
        String trimmed = result.toString().trim();
        return trimmed.length() > 0 ? trimmed : first;
    }
}
