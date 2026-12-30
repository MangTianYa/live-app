package cn.chinesetv.app;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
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

final class GuangdongChannelSyncer {
    private static final long CACHE_TTL_MS = 15L * 60L * 1000L;
    private static final int PROBE_CONNECT_TIMEOUT_MS = 2500;
    private static final int PROBE_READ_TIMEOUT_MS = 3000;
    private static final int MAX_PROBE_CANDIDATES_PER_CHANNEL = 6;
    private static final int MAX_BACKUPS_PER_CHANNEL = 3;
    private static final int MAX_PROBE_REDIRECTS = 3;
    private static final int MIN_TS_SEGMENT_BYTES = 1024;
    private static final int SEGMENT_SPEED_SAMPLE_BYTES = 262144; // 256 KB throughput sample
    private static final long SOURCE_FETCH_TIMEOUT_MS = 10000L;
    private static final long PROBE_TASK_TIMEOUT_MS = 6000L;

    private static final Pattern NUMERIC_IPV4_HOST_PATTERN =
            Pattern.compile("^https?://\\d+\\.\\d+\\.\\d+\\.\\d+(:\\d+)?(/|$)");
    private static final Pattern EXTINF_DURATION_PATTERN =
            Pattern.compile("#EXTINF:([0-9]+(?:\\.[0-9]+)?)");

    // Daily auto-tested supplemental feeds rich in Guangdong, Guangzhou & Shenzhen channels.
    private static final String[][] SUPPLEMENTAL_GUANGDONG_FEEDS = new String[][] {
            {
                    "https://gh-proxy.com/https://raw.githubusercontent.com/fang-muse/fang-tv/main/fang-tv.txt",
                    "https://hk.gh-proxy.org/https://raw.githubusercontent.com/fang-muse/fang-tv/main/fang-tv.txt",
                    "https://gh-proxy.org/https://raw.githubusercontent.com/fang-muse/fang-tv/main/fang-tv.txt",
                    "https://raw.githubusercontent.com/fang-muse/fang-tv/main/fang-tv.txt"
            },
            {
                    "https://gh-proxy.com/https://raw.githubusercontent.com/CCSH/IPTV/main/live.m3u",
                    "https://hk.gh-proxy.org/https://raw.githubusercontent.com/CCSH/IPTV/main/live.m3u",
                    "https://gh-proxy.org/https://raw.githubusercontent.com/CCSH/IPTV/main/live.m3u",
                    "https://raw.githubusercontent.com/CCSH/IPTV/main/live.m3u"
            },
            {
                    "https://gh-proxy.com/https://raw.githubusercontent.com/CCSH/IPTV/main/others.txt",
                    "https://hk.gh-proxy.org/https://raw.githubusercontent.com/CCSH/IPTV/main/others.txt",
                    "https://gh-proxy.org/https://raw.githubusercontent.com/CCSH/IPTV/main/others.txt",
                    "https://raw.githubusercontent.com/CCSH/IPTV/main/others.txt"
            }
    };

    private static final Object CACHE_LOCK = new Object();
    private static List<Channel> cachedChannels;
    private static long cacheExpiresAt;

    private static final class Candidate {
        final Channel channel;
        final int staticScore;

        Candidate(Channel channel, int staticScore) {
            this.channel = channel;
            this.staticScore = staticScore;
        }
    }

    private static final class ProbeResult {
        final Candidate candidate;
        final boolean reachable;
        final boolean smoothThroughput;
        final boolean hasAacAudio;
        final int latencyMs;

        ProbeResult(Candidate candidate, boolean reachable, boolean smoothThroughput,
                    boolean hasAacAudio, int latencyMs) {
            this.candidate = candidate;
            this.reachable = reachable;
            this.smoothThroughput = smoothThroughput;
            this.hasAacAudio = hasAacAudio;
            this.latencyMs = latencyMs;
        }

        int finalScore() {
            if (!reachable || !smoothThroughput) {
                return -1;
            }
            int score = candidate.staticScore + 25;
            if (hasAacAudio) {
                score += 20;
            }
            int latencyPenalty = latencyMs / 50;
            if (latencyPenalty > 25) {
                latencyPenalty = 25;
            }
            return score - latencyPenalty;
        }
    }

    private static final class RankedChannel {
        final String dedupeKey;
        final Channel channel;
        final int availabilityScore;

        RankedChannel(String dedupeKey, Channel channel, int availabilityScore) {
            this.dedupeKey = dedupeKey;
            this.channel = channel;
            this.availabilityScore = availabilityScore;
        }
    }

    private GuangdongChannelSyncer() {
    }

    static List<Channel> getCached() {
        synchronized (CACHE_LOCK) {
            if (cachedChannels != null && System.currentTimeMillis() < cacheExpiresAt) {
                return new ArrayList<Channel>(cachedChannels);
            }
            return null;
        }
    }

    static void clearCache() {
        synchronized (CACHE_LOCK) {
            cachedChannels = null;
            cacheExpiresAt = 0L;
        }
    }

    static List<Channel> syncAllSources(PlaylistSource alreadyLoadedSource,
                                        List<Channel> alreadyLoadedChannels,
                                        boolean forceRefresh) {
        if (!forceRefresh) {
            List<Channel> cached = getCached();
            if (cached != null && !cached.isEmpty()) {
                return cached;
            }
        }

        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            Map<String, List<Candidate>> grouped = new LinkedHashMap<String, List<Candidate>>();
            Map<String, Set<String>> seenUrlsByKey = new LinkedHashMap<String, Set<String>>();

            // Seed verified smooth (>= 4x realtime, H.264 + AAC) Guangdong/Guangzhou/Shenzhen streams.
            collectGuangdongCandidates(
                    verifiedSmoothSeeds(),
                    1,
                    grouped,
                    seenUrlsByKey);

            // Submit concurrent fetches for all auto-candidate remote sources not already loaded.
            List<Integer> sourcePriorities = new ArrayList<Integer>();
            List<Future<List<Channel>>> fetchFutures = new ArrayList<Future<List<Channel>>>();

            for (int i = 0; i < PlaylistSource.REMOTE_SOURCES.length; i++) {
                final PlaylistSource source = PlaylistSource.REMOTE_SOURCES[i];
                if (!source.autoCandidate) {
                    continue;
                }
                if (alreadyLoadedSource == source && alreadyLoadedChannels != null) {
                    collectGuangdongCandidates(alreadyLoadedChannels, i, grouped, seenUrlsByKey);
                    continue;
                }
                sourcePriorities.add(Integer.valueOf(i));
                fetchFutures.add(pool.submit(new Callable<List<Channel>>() {
                    @Override
                    public List<Channel> call() {
                        return M3uLoader.tryLoadSource(source);
                    }
                }));
            }

            // Submit concurrent fetches for supplemental daily-tested Guangdong/Shenzhen feeds.
            for (int f = 0; f < SUPPLEMENTAL_GUANGDONG_FEEDS.length; f++) {
                final String[] mirrors = SUPPLEMENTAL_GUANGDONG_FEEDS[f];
                sourcePriorities.add(Integer.valueOf(PlaylistSource.REMOTE_SOURCES.length + f));
                fetchFutures.add(pool.submit(new Callable<List<Channel>>() {
                    @Override
                    public List<Channel> call() {
                        return loadGuangdongMirrors(mirrors);
                    }
                }));
            }

            // Include channels from currently loaded non-auto source (e.g., China Mobile 4K) if selected.
            if (alreadyLoadedSource != null
                    && !alreadyLoadedSource.autoCandidate
                    && alreadyLoadedChannels != null) {
                collectGuangdongCandidates(
                        alreadyLoadedChannels,
                        PlaylistSource.REMOTE_SOURCES.length + SUPPLEMENTAL_GUANGDONG_FEEDS.length,
                        grouped,
                        seenUrlsByKey);
            }

            for (int i = 0; i < fetchFutures.size(); i++) {
                try {
                    List<Channel> loaded = fetchFutures.get(i).get(
                            SOURCE_FETCH_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    if (loaded != null) {
                        collectGuangdongCandidates(
                                loaded,
                                sourcePriorities.get(i).intValue(),
                                grouped,
                                seenUrlsByKey);
                    }
                } catch (Exception ignored) {
                    // Skip slow or failed source cleanly.
                }
            }

            if (grouped.isEmpty()) {
                return new ArrayList<Channel>();
            }

            // Sort candidates in each deduplicated channel group by static reliability score.
            for (List<Candidate> list : grouped.values()) {
                Collections.sort(list, new Comparator<Candidate>() {
                    @Override
                    public int compare(Candidate a, Candidate b) {
                        return b.staticScore < a.staticScore ? -1
                                : (b.staticScore > a.staticScore ? 1 : 0);
                    }
                });
            }

            // Probe non-Migu-direct groups concurrently with real segment throughput & AAC checks.
            Map<String, List<Future<ProbeResult>>> probeFuturesByKey =
                    new LinkedHashMap<String, List<Future<ProbeResult>>>();
            for (Map.Entry<String, List<Candidate>> entry : grouped.entrySet()) {
                String key = entry.getKey();
                List<Candidate> candidates = entry.getValue();
                if (candidates.isEmpty() || candidates.get(0).channel.isMiguDirect()) {
                    continue;
                }
                int limit = Math.min(candidates.size(), MAX_PROBE_CANDIDATES_PER_CHANNEL);
                List<Future<ProbeResult>> futures = new ArrayList<Future<ProbeResult>>(limit);
                for (int i = 0; i < limit; i++) {
                    final Candidate candidate = candidates.get(i);
                    futures.add(pool.submit(new Callable<ProbeResult>() {
                        @Override
                        public ProbeResult call() {
                            return probeCandidate(candidate);
                        }
                    }));
                }
                probeFuturesByKey.put(key, futures);
            }

            List<RankedChannel> verifiedResults = new ArrayList<RankedChannel>();
            List<RankedChannel> fallbackResults = new ArrayList<RankedChannel>();

            for (Map.Entry<String, List<Candidate>> entry : grouped.entrySet()) {
                String key = entry.getKey();
                List<Candidate> candidates = entry.getValue();
                if (candidates.isEmpty()) {
                    continue;
                }
                Candidate bestStatic = candidates.get(0);
                fallbackResults.add(new RankedChannel(
                        key,
                        attachStaticBackups(candidates),
                        bestStatic.staticScore));

                if (bestStatic.channel.isMiguDirect()) {
                    verifiedResults.add(new RankedChannel(
                            key,
                            attachStaticBackups(candidates),
                            bestStatic.staticScore));
                    continue;
                }

                List<Future<ProbeResult>> futures = probeFuturesByKey.get(key);
                List<ProbeResult> liveResults = new ArrayList<ProbeResult>();
                if (futures != null) {
                    for (Future<ProbeResult> future : futures) {
                        try {
                            ProbeResult res = future.get(PROBE_TASK_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                            if (res != null && res.reachable && res.smoothThroughput) {
                                liveResults.add(res);
                            }
                        } catch (Exception ignored) {
                            // Treat timed-out probe as unreachable or stalled.
                        }
                    }
                }
                if (!liveResults.isEmpty()) {
                    Collections.sort(liveResults, new Comparator<ProbeResult>() {
                        @Override
                        public int compare(ProbeResult a, ProbeResult b) {
                            int scoreA = a.finalScore();
                            int scoreB = b.finalScore();
                            return scoreB < scoreA ? -1 : (scoreB > scoreA ? 1 : 0);
                        }
                    });
                    ProbeResult winner = liveResults.get(0);
                    int backupCount = Math.min(liveResults.size() - 1, MAX_BACKUPS_PER_CHANNEL);
                    Channel primary = winner.candidate.channel;
                    if (backupCount > 0) {
                        Channel[] backups = new Channel[backupCount];
                        for (int b = 0; b < backupCount; b++) {
                            backups[b] = liveResults.get(b + 1).candidate.channel;
                        }
                        primary = primary.withBackups(backups);
                    }
                    verifiedResults.add(new RankedChannel(key, primary, winner.finalScore()));
                }
            }

            List<RankedChannel> chosen = !verifiedResults.isEmpty() ? verifiedResults : fallbackResults;

            // Guarantee all pinned Shenzhen channels are always present in the Guangdong list
            // regardless of which playback source is active or any transient probe hiccup.
            Set<String> presentKeys = new HashSet<String>();
            for (RankedChannel item : chosen) {
                presentKeys.add(item.dedupeKey);
            }
            for (Channel pinned : pinnedShenzhenChannels()) {
                String pinnedKey = ChannelCategory.dedupeKey(pinned.name);
                if (presentKeys.add(pinnedKey)) {
                    chosen.add(new RankedChannel(pinnedKey, pinned, 110));
                }
            }

            Collections.sort(chosen, new Comparator<RankedChannel>() {
                @Override
                public int compare(RankedChannel a, RankedChannel b) {
                    int rankA = ChannelCategory.guangdongSortRank(a.dedupeKey);
                    int rankB = ChannelCategory.guangdongSortRank(b.dedupeKey);
                    if (rankA != rankB) {
                        return rankA < rankB ? -1 : 1;
                    }
                    if (b.availabilityScore != a.availabilityScore) {
                        return b.availabilityScore < a.availabilityScore ? -1 : 1;
                    }
                    return a.channel.name.compareTo(b.channel.name);
                }
            });

            List<Channel> result = new ArrayList<Channel>(chosen.size());
            for (RankedChannel item : chosen) {
                result.add(item.channel);
            }

            if (!result.isEmpty()) {
                synchronized (CACHE_LOCK) {
                    cachedChannels = new ArrayList<Channel>(result);
                    cacheExpiresAt = System.currentTimeMillis() + CACHE_TTL_MS;
                }
            }
            return result;
        } finally {
            pool.shutdownNow();
        }
    }

    /**
     * Source-independent pinned Shenzhen channels fixed at the top of the Guangdong category.
     * Each entry carries verified multi-route backups and stays unchanged when switching sources.
     */
    static List<Channel> pinnedShenzhenChannels() {
        List<Channel> pinned = new ArrayList<Channel>();
        pinned.add(new Channel(
                "深圳卫视4K",
                "http://livepull-tcyzb.sztv.com.cn/4KBack.m3u8",
                "广东").withBackups(new Channel[] {
                        new Channel("深圳卫视", "http://yncbn.ks-cdn.gitv.tv/gitv_live/G_SHENZHEN-HQ/G_SHENZHEN-HQ.m3u8", "广东"),
                        new Channel("深圳卫视4K", "https://shangyan-livod-cdn.cmsrict.com/gitv_live/G_SHENZHEN-HQ/G_SHENZHEN-HQ.m3u8", "广东"),
                        new Channel("深圳卫视", "http://107.150.60.122/live/szwshd.m3u8", "广东")
                }));
        pinned.add(new Channel(
                "深圳直播（第一现场）",
                "https://livepull-tcyzb.sztv.com.cn/live/YSZ_regularlive.m3u8",
                "广东"));
        pinned.add(new Channel(
                "深圳少儿频道",
                "http://173.208.212.130:8181/720p/gdszse.m3u8",
                "广东").withBackups(new Channel[] {
                        new Channel("深圳少儿频道", "http://107.150.60.122/live/gdszse.m3u8", "广东"),
                        new Channel("深圳少儿频道", "http://38.75.136.137:98/gslb/dsdqbv/gdszse.m3u8?auth=test20251009", "广东")
                }));
        return pinned;
    }

    private static List<Channel> verifiedSmoothSeeds() {
        List<Channel> seeds = new ArrayList<Channel>();
        // Official SZTV direct streams (5.5x - 13.8x realtime, H.264 + AAC)
        seeds.add(new Channel("深圳卫视4K", "http://livepull-tcyzb.sztv.com.cn/4KBack.m3u8", "广东"));
        seeds.add(new Channel("深圳直播（第一现场）", "https://livepull-tcyzb.sztv.com.cn/live/YSZ_regularlive.m3u8", "广东"));
        // Shenzhen Kids (5.2x - 6.5x realtime, H.264 + AAC; excludes catch-all fake 198.204)
        seeds.add(new Channel("深圳少儿频道", "http://173.208.212.130:8181/720p/gdszse.m3u8", "广东"));
        seeds.add(new Channel("深圳少儿频道", "http://107.150.60.122/live/gdszse.m3u8", "广东"));
        seeds.add(new Channel("深圳少儿频道", "http://38.75.136.137:98/gslb/dsdqbv/gdszse.m3u8?auth=test20251009", "广东"));
        // Official Guangzhou TV HTTPS streams (9.9x - 41.5x realtime, H.264 + AAC, no expiring token)
        seeds.add(new Channel("广州综合", "https://tencentplaybusiness.gztv.com/live/zonghes.m3u8", "广东"));
        seeds.add(new Channel("广州新闻", "https://tencentplaybusiness.gztv.com/live/xinwen.m3u8", "广东"));
        seeds.add(new Channel("广州南国都市", "https://tencentplaybusiness.gztv.com/live/nanguodushi.m3u8", "广东"));
        // Guangdong TV full HTTPS CDN lineup (4.1x - 19.3x realtime, H.264 + AAC)
        seeds.add(new Channel("广东体育", "https://37rgxrlbwv370sk6f1s.traesite.cn/gdtv/gdty.m3u8", "广东"));
        seeds.add(new Channel("广东新闻", "https://37rgxrlbwv370sk6f1s.traesite.cn/gdtv/xwpd.m3u8", "广东"));
        seeds.add(new Channel("广东民生", "https://37rgxrlbwv370sk6f1s.traesite.cn/gdtv/gdgg.m3u8", "广东"));
        seeds.add(new Channel("广东少儿", "https://37rgxrlbwv370sk6f1s.traesite.cn/gdtv/gdse.m3u8", "广东"));
        seeds.add(new Channel("广东4K超高清", "https://37rgxrlbwv370sk6f1s.traesite.cn/gdtv/gdzy.m3u8", "广东"));
        seeds.add(new Channel("广东移动", "https://37rgxrlbwv370sk6f1s.traesite.cn/gdtv/ydpd.m3u8", "广东"));
        seeds.add(new Channel("广东珠江频道", "https://37rgxrlbwv370sk6f1s.traesite.cn/gdtv/gdzj.m3u8", "广东"));
        seeds.add(new Channel("南方影视", "https://37rgxrlbwv370sk6f1s.traesite.cn/gdtv/gdys.m3u8", "广东"));
        seeds.add(new Channel("嘉佳卡通", "https://37rgxrlbwv370sk6f1s.traesite.cn/gdtv/jjkt.m3u8", "广东"));
        // Dongguan official HTTPS stream (H.264 + AAC)
        seeds.add(new Channel("东莞新闻综合", "https://stream.sun0769.com/dgrtv1/mp4tv1_800/index.m3u8", "广东"));
        return seeds;
    }

    private static List<Channel> loadGuangdongMirrors(String[] mirrors) {
        for (String mirror : mirrors) {
            try {
                List<Channel> loaded = M3uLoader.loadGuangdongOnly(mirror);
                if (loaded != null && !loaded.isEmpty()) {
                    return loaded;
                }
            } catch (Exception ignored) {
                // Try next mirror.
            }
        }
        return null;
    }

    private static Channel attachStaticBackups(List<Candidate> candidates) {
        Channel primary = candidates.get(0).channel;
        int backupCount = Math.min(candidates.size() - 1, MAX_BACKUPS_PER_CHANNEL);
        if (backupCount <= 0) {
            return primary;
        }
        Channel[] backups = new Channel[backupCount];
        for (int i = 0; i < backupCount; i++) {
            backups[i] = candidates.get(i + 1).channel;
        }
        return primary.withBackups(backups);
    }

    private static void collectGuangdongCandidates(List<Channel> channels,
                                                   int sourceIndex,
                                                   Map<String, List<Candidate>> grouped,
                                                   Map<String, Set<String>> seenUrlsByKey) {
        for (Channel channel : channels) {
            if (!ChannelCategory.isGuangdong(channel) || isKnownBadHost(channel.url)) {
                continue;
            }
            String key = ChannelCategory.dedupeKey(channel.name);
            if (key.length() == 0) {
                continue;
            }
            Set<String> seenUrls = seenUrlsByKey.get(key);
            if (seenUrls == null) {
                seenUrls = new HashSet<String>();
                seenUrlsByKey.put(key, seenUrls);
            }
            if (!seenUrls.add(channel.url)) {
                continue;
            }
            List<Candidate> list = grouped.get(key);
            if (list == null) {
                list = new ArrayList<Candidate>();
                grouped.put(key, list);
            }
            list.add(new Candidate(channel, computeStaticScore(channel, sourceIndex)));
        }
    }

    private static boolean isKnownBadHost(String url) {
        if (url == null) {
            return true;
        }
        String lower = url.toLowerCase(Locale.US);
        // 198.204.228.26 returns a catch-all placeholder loop video even for nonexistent channels.
        return lower.contains("://198.204.228.26/");
    }

    private static int computeStaticScore(Channel channel, int sourceIndex) {
        if (channel.isMiguDirect()) {
            return 120;
        }
        String url = channel.url != null ? channel.url : "";
        String lowerUrl = url.toLowerCase(Locale.US);

        int score;
        if (lowerUrl.startsWith("http://[") || lowerUrl.startsWith("https://[")) {
            score = 20;
        } else if (lowerUrl.contains("/tsfile/live/")) {
            score = 30;
        } else if (NUMERIC_IPV4_HOST_PATTERN.matcher(lowerUrl).find()) {
            score = 50;
        } else if (lowerUrl.contains("miguvideo.com")
                || lowerUrl.contains("sztv.com.cn")
                || lowerUrl.contains("gztv.com")
                || lowerUrl.contains("traesite.cn")
                || lowerUrl.contains("gitv.tv")
                || lowerUrl.contains("sun0769.com")
                || lowerUrl.contains("ysp.cctv.cn")
                || lowerUrl.contains("cmsrict.com")
                || lowerUrl.contains("cztv.com")) {
            score = 90;
        } else {
            score = 65;
        }

        if (lowerUrl.startsWith("https://")) {
            score += 5;
        }
        if (lowerUrl.contains(".m3u8")) {
            score += 5;
        }
        if (lowerUrl.contains("gslbmgsplive.miguvideo.com")) {
            score -= 20;
        }
        int sourceBonus = Math.max(0, 8 - sourceIndex);
        return score + sourceBonus;
    }

    private static ProbeResult probeCandidate(Candidate candidate) {
        long start = System.currentTimeMillis();
        String ua = (candidate.channel.userAgent != null
                && candidate.channel.userAgent.length() > 0)
                ? candidate.channel.userAgent
                : MiguLiveLoader.ANDROID_USER_AGENT;
        String referer = candidate.channel.referer;

        FetchSample playlist = fetchSample(candidate.channel.url, ua, referer, 8192, false);
        int latencyMs = (int) Math.max(1L, System.currentTimeMillis() - start);
        if (playlist == null || playlist.data.length == 0) {
            return new ProbeResult(candidate, false, false, false, latencyMs);
        }
        if (playlist.lowerContentType.contains("text/html")) {
            return new ProbeResult(candidate, false, false, false, latencyMs);
        }

        String text;
        try {
            text = new String(playlist.data, "UTF-8");
        } catch (Exception ignored) {
            return new ProbeResult(candidate, false, false, false, latencyMs);
        }

        if (text.contains("#EXTM3U")) {
            PlaylistSegmentInfo segInfo = extractLatestSegment(playlist.finalUrl, text);
            if (segInfo == null || segInfo.url == null) {
                return new ProbeResult(candidate, false, false, false, latencyMs);
            }
            if (segInfo.url.toLowerCase(Locale.US).contains(".m3u8")) {
                FetchSample sub = fetchSample(segInfo.url, ua, referer, 8192, false);
                if (sub == null || sub.data.length == 0) {
                    return new ProbeResult(candidate, false, false, false, latencyMs);
                }
                try {
                    String subText = new String(sub.data, "UTF-8");
                    if (!subText.contains("#EXTM3U")) {
                        return new ProbeResult(candidate, false, false, false, latencyMs);
                    }
                    segInfo = extractLatestSegment(sub.finalUrl, subText);
                    if (segInfo == null || segInfo.url == null) {
                        return new ProbeResult(candidate, false, false, false, latencyMs);
                    }
                } catch (Exception ignored) {
                    return new ProbeResult(candidate, false, false, false, latencyMs);
                }
            }

            // Measure real download throughput on a 256 KB slice of the actual TS segment and
            // reject severely throttled relays that cannot sustain >= 1.1x realtime playback bitrate.
            FetchSample segment = fetchSample(
                    segInfo.url, ua, referer, SEGMENT_SPEED_SAMPLE_BYTES, true);
            int totalLatency = (int) Math.max(1L, System.currentTimeMillis() - start);
            if (segment == null || segment.data.length < MIN_TS_SEGMENT_BYTES) {
                return new ProbeResult(candidate, false, false, false, totalLatency);
            }
            if (segment.lowerContentType.contains("text/html")) {
                return new ProbeResult(candidate, false, false, false, totalLatency);
            }

            boolean smooth = isThroughputSmooth(segment, segInfo.durationSec);
            boolean hasAac = hasAacAudioTrack(segment.data);
            return new ProbeResult(candidate, true, smooth, hasAac, totalLatency);
        }

        boolean isMedia = playlist.lowerContentType.contains("mpegurl")
                || playlist.lowerContentType.contains("video/")
                || playlist.lowerContentType.contains("mp2t")
                || playlist.lowerContentType.contains("octet-stream");
        if (!isMedia || playlist.data.length < MIN_TS_SEGMENT_BYTES) {
            return new ProbeResult(candidate, false, false, false, latencyMs);
        }
        return new ProbeResult(candidate, true, true, hasAacAudioTrack(playlist.data), latencyMs);
    }

    private static boolean isThroughputSmooth(FetchSample segment, double durationSec) {
        double safeDuration = durationSec > 0.5 ? durationSec : 4.0;
        double readSec = Math.max(0.05, segment.readElapsedMs / 1000.0);
        double downloadBytesPerSec = segment.data.length / readSec;

        if (segment.totalContentLength > 0L) {
            double requiredBytesPerSec = segment.totalContentLength / safeDuration;
            // Require download speed >= 1.1x realtime stream bitrate to prevent constant buffering.
            return downloadBytesPerSec >= requiredBytesPerSec * 1.1;
        }
        // Without Content-Length, require at least 180 KB/s sustained sample speed.
        return downloadBytesPerSec >= 180.0 * 1024.0;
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
                // Skip malformed entry.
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
                        // Fall through to Content-Length.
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
