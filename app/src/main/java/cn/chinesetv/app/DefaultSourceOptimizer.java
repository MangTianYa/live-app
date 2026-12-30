package cn.chinesetv.app;

import android.os.Build;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Keeps the default Migu channel list intact while automatically selecting the
 * highest-definition, most-stable playback route across verified CDNs and remote
 * high-definition playlists, with automatic multi-route failover down to Migu Direct.
 */
final class DefaultSourceOptimizer {
    private static final long POOL_CACHE_TTL_MS = 20L * 60L * 1000L;
    private static final long ROUTE_CACHE_TTL_MS = 15L * 60L * 1000L;
    private static final int PROBE_CONNECT_TIMEOUT_MS = 1800;
    private static final int PROBE_READ_TIMEOUT_MS = 2200;
    private static final long PROBE_TASK_TIMEOUT_MS = 3200L;
    private static final int MAX_PROBE_CANDIDATES = 5;
    private static final int MAX_RETURNED_ROUTES = 5;
    private static final int MAX_PROBE_REDIRECTS = 3;
    private static final int MIN_TS_SEGMENT_BYTES = 1024;
    private static final int SEGMENT_SAMPLE_BYTES = 98304; // 96 KB speed + PMT sample

    private static final String GITV_PRIMARY = "http://shangyan-livod-cdn.cmsrict.com/gitv_live/";
    private static final String GITV_BACKUP = "http://yncbn.ks-cdn.gitv.tv/gitv_live/";

    private static final Pattern CCTV_NUMBER_PATTERN =
            Pattern.compile("^CCTV(\\d{1,2})(\\+?)");
    private static final Pattern CETV_NUMBER_PATTERN =
            Pattern.compile("^CETV(\\d)");
    private static final Pattern NUMERIC_IPV4_HOST_PATTERN =
            Pattern.compile("^https?://\\d+\\.\\d+\\.\\d+\\.\\d+(:\\d+)?(/|$)");
    private static final Pattern EXTINF_DURATION_PATTERN =
            Pattern.compile("#EXTINF:([0-9]+(?:\\.[0-9]+)?)");
    private static final Pattern STREAM_INF_RESOLUTION_PATTERN =
            Pattern.compile("RESOLUTION=(\\d+)x(\\d+)", Pattern.CASE_INSENSITIVE);

    // Extra remote high-definition sources indexed in background to supplement built-in routes.
    private static final String[] EXTRA_SOURCE_IDS = new String[] {
            "mytvb_hd",
            "best_fan_tri",
            "iptv_4k"
    };

    // Verified live GITV 1080p (H.264 1920x1080 + AAC, plain HTTP, Android 4.0-15) slugs.
    private static final Map<String, String> VERIFIED_GITV_SLUGS = new HashMap<String, String>();

    static {
        VERIFIED_GITV_SLUGS.put("CCTV1", "G_CCTV-1-HQ");
        VERIFIED_GITV_SLUGS.put("CCTV2", "G_CCTV-2-HQ");
        VERIFIED_GITV_SLUGS.put("CCTV3", "G_CCTV-3-HQ");
        VERIFIED_GITV_SLUGS.put("CCTV4", "G_CCTV-4-HQ");
        VERIFIED_GITV_SLUGS.put("CCTV5", "G_CCTV-5-HQ");
        VERIFIED_GITV_SLUGS.put("CCTV5+", "G_CCTV-5PLUS");
        VERIFIED_GITV_SLUGS.put("CCTV6", "G_CCTV-6-HQ");
        VERIFIED_GITV_SLUGS.put("CCTV7", "G_CCTV-7-HQ");
        VERIFIED_GITV_SLUGS.put("CCTV8", "G_CCTV-8-HQ");
        VERIFIED_GITV_SLUGS.put("CCTV10", "G_CCTV-10-HQ");
        VERIFIED_GITV_SLUGS.put("CCTV11", "G_CCTV-11-HQ");
        VERIFIED_GITV_SLUGS.put("CCTV12", "G_CCTV-12-HQ");
        VERIFIED_GITV_SLUGS.put("CCTV13", "G_CCTV-13-HQ");
        VERIFIED_GITV_SLUGS.put("CCTV14", "G_CCTV-14-HQ");
        VERIFIED_GITV_SLUGS.put("CCTV15", "G_CCTV-15-HQ");
        VERIFIED_GITV_SLUGS.put("CCTV17", "G_CCTV-17-HQ");

        VERIFIED_GITV_SLUGS.put("北京卫视", "G_BEIJING-HQ");
        VERIFIED_GITV_SLUGS.put("东方卫视", "G_DONGFANG-HQ");
        VERIFIED_GITV_SLUGS.put("江苏卫视", "G_JIANGSU-HQ");
        VERIFIED_GITV_SLUGS.put("浙江卫视", "G_ZHEJIANG-HQ");
        VERIFIED_GITV_SLUGS.put("湖南卫视", "G_HUNAN-HQ");
        VERIFIED_GITV_SLUGS.put("广东卫视", "G_GUANGDONG-HQ");
        VERIFIED_GITV_SLUGS.put("深圳卫视", "G_SHENZHEN-HQ");
        VERIFIED_GITV_SLUGS.put("安徽卫视", "G_ANHUI-HQ");
        VERIFIED_GITV_SLUGS.put("山东卫视", "G_SHANDONG-HQ");
        VERIFIED_GITV_SLUGS.put("湖北卫视", "G_HUBEI-HQ");
        VERIFIED_GITV_SLUGS.put("天津卫视", "G_TIANJIN-HQ");
        VERIFIED_GITV_SLUGS.put("辽宁卫视", "G_LIAONING-HQ");
        VERIFIED_GITV_SLUGS.put("黑龙江卫视", "G_HEILONGJIANG-HQ");
        VERIFIED_GITV_SLUGS.put("四川卫视", "G_SICHUAN-HQ");
        VERIFIED_GITV_SLUGS.put("重庆卫视", "G_CHONGQING-HQ");
        VERIFIED_GITV_SLUGS.put("河南卫视", "G_HENAN-HQ");
        VERIFIED_GITV_SLUGS.put("河北卫视", "G_HEBEI-HQ");
        VERIFIED_GITV_SLUGS.put("江西卫视", "G_JIANGXI-HQ");
        VERIFIED_GITV_SLUGS.put("广西卫视", "G_GUANGXI-HQ");
        VERIFIED_GITV_SLUGS.put("云南卫视", "G_YUNNAN-HQ");
        VERIFIED_GITV_SLUGS.put("贵州卫视", "G_GUIZHOU-HQ");
        VERIFIED_GITV_SLUGS.put("吉林卫视", "G_JILIN-HQ");
        VERIFIED_GITV_SLUGS.put("山西卫视", "G_SHANXI-HQ");
        VERIFIED_GITV_SLUGS.put("甘肃卫视", "G_GANSU-HQ");
        VERIFIED_GITV_SLUGS.put("东南卫视", "G_DONGNAN-HQ");
        VERIFIED_GITV_SLUGS.put("海南卫视", "G_HAINAN-HQ");
        VERIFIED_GITV_SLUGS.put("青海卫视", "G_QINGHAI");
        VERIFIED_GITV_SLUGS.put("宁夏卫视", "G_NINGXIA");
        VERIFIED_GITV_SLUGS.put("兵团卫视", "G_BINGTUAN");
        VERIFIED_GITV_SLUGS.put("新疆卫视", "G_XINJIANG");
        VERIFIED_GITV_SLUGS.put("西藏卫视", "G_XIZANG");
        VERIFIED_GITV_SLUGS.put("内蒙古卫视", "G_NEIMENGGU");
        VERIFIED_GITV_SLUGS.put("CETV1", "G_CETV-1-HQ");
    }

    private static final Object POOL_LOCK = new Object();
    private static Map<String, List<Channel>> extraRoutePool = new HashMap<String, List<Channel>>();
    private static long poolExpiresAt;
    private static boolean poolLoading;

    private static final Object ROUTE_CACHE_LOCK = new Object();
    private static final Map<String, CachedRoutes> ROUTE_CACHE = new HashMap<String, CachedRoutes>();

    private static final class CachedRoutes {
        final List<Channel> routes;
        final long expiresAt;

        CachedRoutes(List<Channel> routes, long expiresAt) {
            this.routes = routes;
            this.expiresAt = expiresAt;
        }
    }

    private static final class RouteCandidate {
        final Channel route;
        final int resolutionTier; // 2160, 1080, 720, 576
        final int staticScore;

        RouteCandidate(Channel route, int resolutionTier, int staticScore) {
            this.route = route;
            this.resolutionTier = resolutionTier;
            this.staticScore = staticScore;
        }
    }

    private static final class ProbeOutcome {
        final RouteCandidate candidate;
        final boolean reachable;
        final boolean smooth;
        final boolean hasAac;
        final int detectedHeight;
        final double estimatedMbps;
        final int latencyMs;

        ProbeOutcome(RouteCandidate candidate, boolean reachable, boolean smooth,
                     boolean hasAac, int detectedHeight, double estimatedMbps, int latencyMs) {
            this.candidate = candidate;
            this.reachable = reachable;
            this.smooth = smooth;
            this.hasAac = hasAac;
            this.detectedHeight = detectedHeight;
            this.estimatedMbps = estimatedMbps;
            this.latencyMs = latencyMs;
        }

        int finalScore() {
            if (!reachable || !smooth) {
                return -1;
            }
            int effectiveHeight = detectedHeight > 0 ? detectedHeight : candidate.resolutionTier;
            int resolutionScore;
            if (effectiveHeight >= 2160 || estimatedMbps >= 9.0) {
                resolutionScore = 180;
            } else if (effectiveHeight >= 1080 || estimatedMbps >= 3.2) {
                resolutionScore = 140;
            } else if (effectiveHeight >= 720 || estimatedMbps >= 1.4) {
                resolutionScore = 100;
            } else {
                resolutionScore = 60;
            }
            int score = resolutionScore + candidate.staticScore;
            if (hasAac) {
                score += 30;
            }
            int latencyPenalty = latencyMs / 60;
            if (latencyPenalty > 25) {
                latencyPenalty = 25;
            }
            return score - latencyPenalty;
        }
    }

    private DefaultSourceOptimizer() {
    }

    static void clearCache() {
        synchronized (POOL_LOCK) {
            extraRoutePool.clear();
            poolExpiresAt = 0L;
        }
        synchronized (ROUTE_CACHE_LOCK) {
            ROUTE_CACHE.clear();
        }
    }

    static void invalidateChannelCache(Channel channel) {
        if (channel == null) {
            return;
        }
        String cacheKey = canonicalKey(channel.name) + "#"
                + (channel.url != null ? channel.url : "");
        synchronized (ROUTE_CACHE_LOCK) {
            ROUTE_CACHE.remove(cacheKey);
        }
    }

    /**
     * Background preload of domain-hosted high-definition routes from extra playlists.
     * Does not alter the displayed default channel list; only supplies candidate streams.
     */
    static void warmExtraRoutePool(boolean forceRefresh) {
        synchronized (POOL_LOCK) {
            if (!forceRefresh
                    && !extraRoutePool.isEmpty()
                    && System.currentTimeMillis() < poolExpiresAt) {
                return;
            }
            if (poolLoading) {
                return;
            }
            poolLoading = true;
        }

        try {
            Map<String, List<Channel>> built = new HashMap<String, List<Channel>>();
            Map<String, Set<String>> seenUrls = new HashMap<String, Set<String>>();
            boolean legacyTls = Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP;

            for (String sourceId : EXTRA_SOURCE_IDS) {
                PlaylistSource source = PlaylistSource.findById(sourceId);
                if (source == null || source.isAuto() || source.isMiguDirect()) {
                    continue;
                }
                List<Channel> loaded = M3uLoader.tryLoadSource(source);
                if (loaded == null || loaded.isEmpty()) {
                    continue;
                }
                for (Channel ch : loaded) {
                    if (ch == null || !isEligibleExtraRoute(ch.url, legacyTls)) {
                        continue;
                    }
                    String key = canonicalKey(ch.name);
                    if (key.length() == 0) {
                        continue;
                    }
                    Set<String> urls = seenUrls.get(key);
                    if (urls == null) {
                        urls = new HashSet<String>();
                        seenUrls.put(key, urls);
                    }
                    if (!urls.add(ch.url)) {
                        continue;
                    }
                    List<Channel> list = built.get(key);
                    if (list == null) {
                        list = new ArrayList<Channel>();
                        built.put(key, list);
                    }
                    if (list.size() < 4) {
                        list.add(ch);
                    }
                }
            }

            synchronized (POOL_LOCK) {
                extraRoutePool = built;
                poolExpiresAt = System.currentTimeMillis() + POOL_CACHE_TTL_MS;
                poolLoading = false;
            }
        } catch (Exception ignored) {
            synchronized (POOL_LOCK) {
                poolLoading = false;
            }
        }
    }

    /**
     * Resolves an ordered playback route queue for a channel in the default list:
     * highest-definition, verified smooth + AAC routes first, followed by backup CDNs,
     * with the channel's original route (e.g. Migu Direct) always preserved as final fallback.
     */
    static List<Channel> resolveBestRoutes(Channel displayChannel, int qualityMode) {
        List<Channel> fallbackOnly = new ArrayList<Channel>();
        if (displayChannel == null) {
            return fallbackOnly;
        }
        if (qualityMode == AppPreferences.QUALITY_SD) {
            appendChannelAndBackups(fallbackOnly, displayChannel);
            return fallbackOnly;
        }

        String key = canonicalKey(displayChannel.name);
        String cacheKey = key + "#" + (displayChannel.url != null ? displayChannel.url : "");
        long now = System.currentTimeMillis();
        synchronized (ROUTE_CACHE_LOCK) {
            CachedRoutes cached = ROUTE_CACHE.get(cacheKey);
            if (cached != null && cached.expiresAt > now && !cached.routes.isEmpty()) {
                return new ArrayList<Channel>(cached.routes);
            }
        }

        List<RouteCandidate> candidates = gatherCandidates(displayChannel, key);
        if (candidates.isEmpty()) {
            appendChannelAndBackups(fallbackOnly, displayChannel);
            return fallbackOnly;
        }

        Collections.sort(candidates, new Comparator<RouteCandidate>() {
            @Override
            public int compare(RouteCandidate a, RouteCandidate b) {
                if (b.resolutionTier != a.resolutionTier) {
                    return b.resolutionTier < a.resolutionTier ? -1 : 1;
                }
                return b.staticScore < a.staticScore ? -1
                        : (b.staticScore > a.staticScore ? 1 : 0);
            }
        });

        int probeCount = Math.min(candidates.size(), MAX_PROBE_CANDIDATES);
        List<ProbeOutcome> liveOutcomes = new ArrayList<ProbeOutcome>();
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(probeCount, 4));
        try {
            List<Future<ProbeOutcome>> futures = new ArrayList<Future<ProbeOutcome>>(probeCount);
            for (int i = 0; i < probeCount; i++) {
                final RouteCandidate candidate = candidates.get(i);
                futures.add(pool.submit(new Callable<ProbeOutcome>() {
                    @Override
                    public ProbeOutcome call() {
                        return probeRoute(candidate);
                    }
                }));
            }
            for (Future<ProbeOutcome> future : futures) {
                try {
                    ProbeOutcome outcome = future.get(PROBE_TASK_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    if (outcome != null && outcome.reachable && outcome.smooth) {
                        liveOutcomes.add(outcome);
                    }
                } catch (Exception ignored) {
                    // Timed out or failed probe; try other candidates.
                }
            }
        } finally {
            pool.shutdownNow();
        }

        Collections.sort(liveOutcomes, new Comparator<ProbeOutcome>() {
            @Override
            public int compare(ProbeOutcome a, ProbeOutcome b) {
                int scoreA = a.finalScore();
                int scoreB = b.finalScore();
                return scoreB < scoreA ? -1 : (scoreB > scoreA ? 1 : 0);
            }
        });

        List<Channel> ordered = new ArrayList<Channel>();
        Set<String> usedUrls = new HashSet<String>();
        for (ProbeOutcome outcome : liveOutcomes) {
            if (ordered.size() >= MAX_RETURNED_ROUTES - 1) {
                break;
            }
            if (usedUrls.add(outcome.candidate.route.url)) {
                ordered.add(outcome.candidate.route);
            }
        }

        // Always keep the original channel (Migu Direct) & its backups as guaranteed safety net.
        if (usedUrls.add(displayChannel.url)) {
            ordered.add(displayChannel);
        }
        if (displayChannel.backups != null) {
            for (Channel backup : displayChannel.backups) {
                if (ordered.size() >= MAX_RETURNED_ROUTES) {
                    break;
                }
                if (backup != null && usedUrls.add(backup.url)) {
                    ordered.add(backup);
                }
            }
        }

        if (!ordered.isEmpty()) {
            synchronized (ROUTE_CACHE_LOCK) {
                ROUTE_CACHE.put(cacheKey, new CachedRoutes(
                        new ArrayList<Channel>(ordered),
                        System.currentTimeMillis() + ROUTE_CACHE_TTL_MS));
            }
        }
        return ordered;
    }

    /**
     * Canonicalizes channel names so Migu's CCTV/satellite naming (e.g. "CCTV1综合",
     * "CCTV5+体育赛事") matches GITV and remote HD playlists ("CCTV-1", "CCTV5+").
     */
    static String canonicalKey(String rawName) {
        String base = ChannelCategory.dedupeKey(rawName);
        if (base.length() == 0) {
            return "";
        }
        if (base.startsWith("CCTV4欧洲") || base.startsWith("CCTV4美洲")
                || base.startsWith("CCTV4K") || base.startsWith("CCTV8K")) {
            return base;
        }
        Matcher cctvMatcher = CCTV_NUMBER_PATTERN.matcher(base);
        if (cctvMatcher.find()) {
            String num = cctvMatcher.group(1);
            String plus = cctvMatcher.group(2);
            try {
                int parsed = Integer.parseInt(num);
                return "CCTV" + parsed + plus;
            } catch (Exception ignored) {
                return "CCTV" + num + plus;
            }
        }
        Matcher cetvMatcher = CETV_NUMBER_PATTERN.matcher(base);
        if (cetvMatcher.find()) {
            return "CETV" + cetvMatcher.group(1);
        }
        return base;
    }

    private static List<RouteCandidate> gatherCandidates(Channel displayChannel, String key) {
        List<RouteCandidate> result = new ArrayList<RouteCandidate>();
        Set<String> seenUrls = new HashSet<String>();
        boolean legacyTls = Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP;

        // 1. Verified ultra-HD / official direct CDN routes (plain HTTP, Android 4.0-15)
        if ("深圳卫视".equals(key)) {
            addHttpCandidate(result, seenUrls,
                    new Channel(displayChannel.name, "http://livepull-tcyzb.sztv.com.cn/4KBack.m3u8", displayChannel.groupTitle),
                    2160, 110);
        } else if ("东方卫视".equals(key)) {
            addHttpCandidate(result, seenUrls,
                    new Channel(displayChannel.name, "http://bp-resource-dfl.bestv.cn/148/3/video.m3u8", displayChannel.groupTitle),
                    1080, 102);
        } else if ("浙江卫视".equals(key)) {
            addHttpCandidate(result, seenUrls,
                    new Channel(displayChannel.name, "http://ali-m-l.cztv.com/channels/lantian/channel001/1080p.m3u8", displayChannel.groupTitle),
                    1080, 102);
        } else if ("三沙卫视".equals(key)) {
            addHttpCandidate(result, seenUrls,
                    new Channel(displayChannel.name, "http://livessws.hnntv.cn/live/ssws_260111hnntv.m3u8", displayChannel.groupTitle),
                    1080, 96);
        }

        // 2. Verified live GITV dual-CDN 1080p (H.264 1920x1080 + AAC, plain HTTP)
        String gitvSlug = VERIFIED_GITV_SLUGS.get(key);
        if (gitvSlug != null) {
            int tier = gitvSlug.endsWith("-HQ") || gitvSlug.endsWith("PLUS") ? 1080 : 720;
            addHttpCandidate(result, seenUrls,
                    new Channel(displayChannel.name, GITV_PRIMARY + gitvSlug + "/" + gitvSlug + ".m3u8", displayChannel.groupTitle),
                    tier, 98);
            addHttpCandidate(result, seenUrls,
                    new Channel(displayChannel.name, GITV_BACKUP + gitvSlug + "/" + gitvSlug + ".m3u8", displayChannel.groupTitle),
                    tier, 92);
        }

        // 3. Extra verified-domain routes from background multi-source pool
        List<Channel> pooled = null;
        synchronized (POOL_LOCK) {
            List<Channel> raw = extraRoutePool.get(key);
            if (raw != null && !raw.isEmpty()) {
                pooled = new ArrayList<Channel>(raw);
            }
        }
        if (pooled != null) {
            for (Channel extra : pooled) {
                if (extra != null && isEligibleExtraRoute(extra.url, legacyTls)) {
                    int tier = inferResolutionTier(extra.name, extra.url);
                    int score = scoreExtraUrl(extra.url, legacyTls);
                    addHttpCandidate(result, seenUrls,
                            new Channel(displayChannel.name, extra.url, displayChannel.groupTitle,
                                    extra.userAgent, extra.referer),
                            tier, score);
                }
            }
        }

        return result;
    }

    private static void addHttpCandidate(List<RouteCandidate> out, Set<String> seenUrls,
                                         Channel route, int resolutionTier, int staticScore) {
        if (route == null || route.url == null || !seenUrls.add(route.url)) {
            return;
        }
        out.add(new RouteCandidate(route, resolutionTier, staticScore));
    }

    private static void appendChannelAndBackups(List<Channel> out, Channel channel) {
        if (channel == null) {
            return;
        }
        out.add(channel);
        if (channel.backups != null) {
            for (Channel b : channel.backups) {
                if (b != null) {
                    out.add(b);
                }
            }
        }
    }

    private static boolean isEligibleExtraRoute(String url, boolean legacyTls) {
        if (url == null || url.length() == 0) {
            return false;
        }
        String lower = url.toLowerCase(Locale.US);
        if (lower.startsWith("http://[") || lower.startsWith("https://[")) {
            return false; // IPv4 priority
        }
        if (legacyTls && lower.startsWith("https://")) {
            return false; // Android 4.x lacks TLS 1.2 by default
        }
        if (NUMERIC_IPV4_HOST_PATTERN.matcher(lower).find()) {
            return false; // Exclude bare-IP hotel/multicast relays (often MP2/AC-3 silent or unstable)
        }
        return !lower.contains("/tsfile/live/")
                && !lower.contains("gslbmgsplive.miguvideo.com")
                && !lower.contains("sagrad.org")
                && !lower.contains("dash2.antik.sk")
                && !lower.contains("streamlock.net")
                && !lower.contains("xhyx.gz.cn");
    }

    private static int inferResolutionTier(String name, String url) {
        String upperName = name != null ? name.toUpperCase(Locale.US) : "";
        String lowerUrl = url != null ? url.toLowerCase(Locale.US) : "";
        if (upperName.contains("4K") || upperName.contains("2160") || lowerUrl.contains("4k")) {
            return 2160;
        }
        if (lowerUrl.contains("-hq") || lowerUrl.contains("1080")
                || lowerUrl.contains("5plus") || lowerUrl.contains("bestv.cn")) {
            return 1080;
        }
        return 720;
    }

    private static int scoreExtraUrl(String url, boolean legacyTls) {
        String lower = url.toLowerCase(Locale.US);
        int score = 75;
        if (lower.contains("cmsrict.com")
                || lower.contains("gitv.tv")
                || lower.contains("sztv.com.cn")
                || lower.contains("bestv.cn")
                || lower.contains("cztv.com")
                || lower.contains("gztv.com")) {
            score = 92;
        }
        if (legacyTls && lower.startsWith("http://")) {
            score += 10;
        }
        if (lower.contains(".m3u8")) {
            score += 5;
        }
        return score;
    }

    private static ProbeOutcome probeRoute(RouteCandidate candidate) {
        long start = System.currentTimeMillis();
        String ua = (candidate.route.userAgent != null && candidate.route.userAgent.length() > 0)
                ? candidate.route.userAgent
                : MiguLiveLoader.ANDROID_USER_AGENT;
        String referer = candidate.route.referer;

        FetchSample playlist = fetchSample(candidate.route.url, ua, referer, 8192, false);
        int latencyMs = (int) Math.max(1L, System.currentTimeMillis() - start);
        if (playlist == null || playlist.data.length == 0
                || playlist.lowerContentType.contains("text/html")) {
            return new ProbeOutcome(candidate, false, false, false, 0, 0.0, latencyMs);
        }

        String text;
        try {
            text = new String(playlist.data, "UTF-8");
        } catch (Exception ignored) {
            return new ProbeOutcome(candidate, false, false, false, 0, 0.0, latencyMs);
        }
        if (!text.contains("#EXTM3U")) {
            return new ProbeOutcome(candidate, false, false, false, 0, 0.0, latencyMs);
        }

        int detectedHeight = parseMaxMasterHeight(text);
        PlaylistSegmentInfo segInfo = extractLatestSegment(playlist.finalUrl, text);
        if (segInfo == null || segInfo.url == null) {
            return new ProbeOutcome(candidate, false, false, false, detectedHeight, 0.0, latencyMs);
        }

        if (segInfo.url.toLowerCase(Locale.US).contains(".m3u8")) {
            FetchSample sub = fetchSample(segInfo.url, ua, referer, 8192, false);
            if (sub == null || sub.data.length == 0) {
                return new ProbeOutcome(candidate, false, false, false, detectedHeight, 0.0, latencyMs);
            }
            try {
                String subText = new String(sub.data, "UTF-8");
                if (!subText.contains("#EXTM3U")) {
                    return new ProbeOutcome(candidate, false, false, false, detectedHeight, 0.0, latencyMs);
                }
                segInfo = extractLatestSegment(sub.finalUrl, subText);
                if (segInfo == null || segInfo.url == null) {
                    return new ProbeOutcome(candidate, false, false, false, detectedHeight, 0.0, latencyMs);
                }
            } catch (Exception ignored) {
                return new ProbeOutcome(candidate, false, false, false, detectedHeight, 0.0, latencyMs);
            }
        }

        FetchSample segment = fetchSample(segInfo.url, ua, referer, SEGMENT_SAMPLE_BYTES, true);
        int totalLatency = (int) Math.max(1L, System.currentTimeMillis() - start);
        if (segment == null || segment.data.length < MIN_TS_SEGMENT_BYTES
                || segment.lowerContentType.contains("text/html")) {
            return new ProbeOutcome(candidate, false, false, false, detectedHeight, 0.0, totalLatency);
        }

        double safeDur = segInfo.durationSec > 0.5 ? segInfo.durationSec : 4.0;
        double readSec = Math.max(0.05, segment.readElapsedMs / 1000.0);
        double downloadBps = segment.data.length / readSec;
        double estimatedMbps = 0.0;
        boolean smooth;
        if (segment.totalContentLength > 0L) {
            double requiredBps = segment.totalContentLength / safeDur;
            estimatedMbps = (requiredBps * 8.0) / 1000000.0;
            smooth = downloadBps >= requiredBps * 1.1;
        } else {
            smooth = downloadBps >= 200.0 * 1024.0;
        }
        boolean hasAac = hasAacAudioTrack(segment.data);
        return new ProbeOutcome(candidate, true, smooth, hasAac, detectedHeight, estimatedMbps, totalLatency);
    }

    private static int parseMaxMasterHeight(String m3uText) {
        int maxH = 0;
        Matcher m = STREAM_INF_RESOLUTION_PATTERN.matcher(m3uText);
        while (m.find()) {
            try {
                int h = Integer.parseInt(m.group(2));
                if (h > maxH) {
                    maxH = h;
                }
            } catch (Exception ignored) {
            }
        }
        return maxH;
    }

    private static boolean hasAacAudioTrack(byte[] data) {
        if (data == null || data.length < 376) {
            return false;
        }
        int limit = Math.min(data.length, 65536);
        int pos = -1;
        for (int i = 0; i + 188 <= limit; i++) {
            if ((data[i] & 0xFF) == 0x47
                    && (i + 188 >= limit || (data[i + 188] & 0xFF) == 0x47)) {
                pos = i;
                break;
            }
        }
        if (pos < 0) {
            return false;
        }
        Set<Integer> pmtPids = new HashSet<Integer>();
        while (pos + 188 <= limit) {
            if ((data[pos] & 0xFF) != 0x47) {
                pos++;
                continue;
            }
            int pid = ((data[pos + 1] & 0x1F) << 8) | (data[pos + 2] & 0xFF);
            int pusi = (data[pos + 1] >> 6) & 1;
            int afc = (data[pos + 3] >> 4) & 3;
            int off = 4;
            if (afc == 2 || afc == 3) {
                off += 1 + (data[pos + 4] & 0xFF);
            }
            if (off < 188 && pusi == 1) {
                int ptr = data[pos + off] & 0xFF;
                int sec = pos + off + 1 + ptr;
                if (sec + 8 < pos + 188) {
                    int tableId = data[sec] & 0xFF;
                    int secLen = ((data[sec + 1] & 0x0F) << 8) | (data[sec + 2] & 0xFF);
                    int end = Math.min(pos + 188, sec + 3 + secLen - 4);
                    if (pid == 0 && tableId == 0x00) {
                        int i = sec + 8;
                        while (i + 4 <= end) {
                            int prog = ((data[i] & 0xFF) << 8) | (data[i + 1] & 0xFF);
                            int pmtPid = ((data[i + 2] & 0x1F) << 8) | (data[i + 3] & 0xFF);
                            if (prog != 0) {
                                pmtPids.add(Integer.valueOf(pmtPid));
                            }
                            i += 4;
                        }
                    } else if (tableId == 0x02 && pmtPids.contains(Integer.valueOf(pid))) {
                        int progInfoLen = ((data[sec + 10] & 0x0F) << 8) | (data[sec + 11] & 0xFF);
                        int i = sec + 12 + progInfoLen;
                        while (i + 5 <= end) {
                            int streamType = data[i] & 0xFF;
                            if (streamType == 0x0F || streamType == 0x11) {
                                return true;
                            }
                            int esInfoLen = ((data[i + 3] & 0x0F) << 8) | (data[i + 4] & 0xFF);
                            i += 5 + esInfoLen;
                        }
                    }
                }
            }
            pos += 188;
        }
        return false;
    }

    private static final class PlaylistSegmentInfo {
        final String url;
        final double durationSec;

        PlaylistSegmentInfo(String url, double durationSec) {
            this.url = url;
            this.durationSec = durationSec;
        }
    }

    private static PlaylistSegmentInfo extractLatestSegment(String baseUrl, String m3uText) {
        String[] lines = m3uText.split("\n");
        double lastDur = 4.0;
        String latestUrl = null;
        double latestDur = 4.0;
        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.length() == 0) {
                continue;
            }
            if (line.startsWith("#EXTINF:")) {
                Matcher matcher = EXTINF_DURATION_PATTERN.matcher(line);
                if (matcher.find()) {
                    try {
                        lastDur = Double.parseDouble(matcher.group(1));
                    } catch (Exception ignored) {
                        lastDur = 4.0;
                    }
                }
                continue;
            }
            if (line.startsWith("#")) {
                continue;
            }
            try {
                latestUrl = new URL(new URL(baseUrl), line).toString();
                latestDur = lastDur;
            } catch (Exception ignored) {
            }
        }
        return latestUrl != null ? new PlaylistSegmentInfo(latestUrl, latestDur) : null;
    }

    private static final class FetchSample {
        final String finalUrl;
        final String lowerContentType;
        final byte[] data;
        final long totalContentLength;
        final long readElapsedMs;

        FetchSample(String finalUrl, String lowerContentType, byte[] data,
                    long totalContentLength, long readElapsedMs) {
            this.finalUrl = finalUrl;
            this.lowerContentType = lowerContentType;
            this.data = data;
            this.totalContentLength = totalContentLength;
            this.readElapsedMs = readElapsedMs;
        }
    }

    private static FetchSample fetchSample(String initialUrl, String userAgent,
                                           String referer, int maxBytes, boolean useRange) {
        String currentUrl = initialUrl;
        for (int redirect = 0; redirect <= MAX_PROBE_REDIRECTS; redirect++) {
            HttpURLConnection connection = null;
            InputStream input = null;
            try {
                connection = (HttpURLConnection) new URL(currentUrl).openConnection();
                connection.setConnectTimeout(PROBE_CONNECT_TIMEOUT_MS);
                connection.setReadTimeout(PROBE_READ_TIMEOUT_MS);
                connection.setInstanceFollowRedirects(false);
                if (useRange) {
                    connection.setRequestProperty("Range", "bytes=0-" + (maxBytes - 1));
                }
                connection.setRequestProperty("User-Agent", userAgent);
                if (referer != null && referer.length() > 0) {
                    connection.setRequestProperty("Referer", referer);
                }
                int code = connection.getResponseCode();
                if (code >= 300 && code < 400) {
                    String location = connection.getHeaderField("Location");
                    if (location == null || location.length() == 0) {
                        return null;
                    }
                    currentUrl = new URL(new URL(currentUrl), location).toString();
                    continue;
                }
                if (code < 200 || code >= 300) {
                    return null;
                }
                long totalLength = parseTotalContentLength(connection);
                String contentType = connection.getContentType();
                String lowerType = contentType != null ? contentType.toLowerCase(Locale.US) : "";
                long readStart = System.currentTimeMillis();
                input = connection.getInputStream();
                ByteArrayOutputStream buffer = new ByteArrayOutputStream(Math.min(maxBytes, 16384));
                byte[] chunk = new byte[4096];
                int total = 0;
                int read;
                while (total < maxBytes
                        && (read = input.read(chunk, 0, Math.min(chunk.length, maxBytes - total))) != -1) {
                    buffer.write(chunk, 0, read);
                    total += read;
                }
                long readElapsed = Math.max(1L, System.currentTimeMillis() - readStart);
                return new FetchSample(
                        currentUrl, lowerType, buffer.toByteArray(), totalLength, readElapsed);
            } catch (Exception ignored) {
                return null;
            } finally {
                if (input != null) {
                    try {
                        input.close();
                    } catch (Exception ignored) {
                    }
                }
                if (connection != null) {
                    connection.disconnect();
                }
            }
        }
        return null;
    }

    private static long parseTotalContentLength(HttpURLConnection connection) {
        String contentRange = connection.getHeaderField("Content-Range");
        if (contentRange != null) {
            int slash = contentRange.lastIndexOf('/');
            if (slash > 0 && slash + 1 < contentRange.length()) {
                String totalStr = contentRange.substring(slash + 1).trim();
                if (!"*".equals(totalStr)) {
                    try {
                        return Long.parseLong(totalStr);
                    } catch (Exception ignored) {
                    }
                }
            }
        }
        String lengthHeader = connection.getHeaderField("Content-Length");
        if (lengthHeader != null && lengthHeader.length() > 0) {
            try {
                return Long.parseLong(lengthHeader.trim());
            } catch (Exception ignored) {
                return -1L;
            }
        }
        return -1L;
    }
}
