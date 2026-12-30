package cn.chinesetv.app;

import java.util.HashMap;
import java.util.Map;

final class Channel {
    static final String MIGU_SCHEME_PREFIX = "migu://";

    final String name;
    final String url;
    final String miguPid;
    final String userAgent;
    final String referer;

    Channel(String name, String url) {
        this(name, url, null, null, null);
    }

    Channel(String name, String url, String userAgent, String referer) {
        this(name, url, null, userAgent, referer);
    }

    private Channel(String name, String url, String miguPid, String userAgent, String referer) {
        this.name = name;
        this.url = url;
        this.miguPid = miguPid;
        this.userAgent = userAgent;
        this.referer = referer;
    }

    static Channel forMigu(String name, String pid) {
        return new Channel(name, MIGU_SCHEME_PREFIX + pid, pid, null, null);
    }

    boolean isMiguDirect() {
        return miguPid != null && miguPid.length() > 0;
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
