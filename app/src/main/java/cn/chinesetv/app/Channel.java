package cn.chinesetv.app;

import java.util.HashMap;
import java.util.Map;

final class Channel {
    static final String MIGU_SCHEME_PREFIX = "migu://";

    final String name;
    final String url;
    final String groupTitle;
    final String miguPid;
    final String userAgent;
    final String referer;

    Channel(String name, String url) {
        this(name, url, "", null, null, null);
    }

    Channel(String name, String url, String groupTitle) {
        this(name, url, groupTitle, null, null, null);
    }

    Channel(String name, String url, String groupTitle, String userAgent, String referer) {
        this(name, url, groupTitle, null, userAgent, referer);
    }

    private Channel(String name, String url, String groupTitle, String miguPid,
                    String userAgent, String referer) {
        this.name = name;
        this.url = url;
        this.groupTitle = groupTitle != null ? groupTitle : "";
        this.miguPid = miguPid;
        this.userAgent = userAgent;
        this.referer = referer;
    }

    static Channel forMigu(String name, String pid) {
        return forMigu(name, pid, "");
    }

    static Channel forMigu(String name, String pid, String groupTitle) {
        return new Channel(name, MIGU_SCHEME_PREFIX + pid, groupTitle, pid, null, null);
    }

    boolean isMiguDirect() {
        return miguPid != null && miguPid.length() > 0;
    }

    boolean sameStream(Channel other) {
        if (this == other) {
            return true;
        }
        if (other == null) {
            return false;
        }
        return url != null && url.equals(other.url);
    }

    Map<String, String> buildHeaders() {
        if ((userAgent == null || userAgent.length() == 0)
                && (referer == null || referer.length() == 0)) {
            return null;
        }
        Map<String, String> headers = new HashMap<String, String>();
        if (userAgent != null && userAgent.length() > 0) {
            headers.put("User-Agent", userAgent);
        }
        if (referer != null && referer.length() > 0) {
            headers.put("Referer", referer);
        }
        return headers;
    }
}
