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
import java.util.regex.Pattern;

final class GuangdongChannelSyncer {
    private static final long CACHE_TTL_MS = 15L * 60L * 1000L;
    private static final int PROBE_CONNECT_TIMEOUT_MS = 2500;
    private static final int PROBE_READ_TIMEOUT_MS = 2500;
    private static final int MAX_PROBE_CANDIDATES_PER_CHANNEL = 6;
    private static final int MAX_BACKUPS_PER_CHANNEL = 3;
    private static final int MAX_PROBE_REDIRECTS = 3;
    private static final int MIN_TS_SEGMENT_BYTES = 1024;
    private static final long SOURCE_FETCH_TIMEOUT_MS = 10000L;
    private static final long PROBE_TASK_TIMEOUT_MS = 5000L;

    private static final Pattern NUMERIC_IPV4_HOST_PATTERN =
            Pattern.compile("^https?://\\d+\\.\\d+\\.\\d+\\.\\d+(:\\d+)?(/|$)");

    // Daily auto-tested supplemental feeds rich in Shenzhen & Guangdong local terrestrial channels.
    private static final String[][] SUPPLEMENTAL_GUANGDONG_FEEDS = new String[][] {
            {
                    "https://gh-proxy.org/https://raw.githubusercontent.com/CCSH/IPTV/main/live.m3u",
                    "https://gh-proxy.com/https://raw.githubusercontent.com/CCSH/IPTV/main/live.m3u",
                    "https://hk.gh-proxy.org/https://raw.githubusercontent.com/CCSH/IPTV/main/live.m3u",
                    "https://raw.githubusercontent.com/CCSH/IPTV/main/live.m3u"
            },
            {
                    "https://gh-proxy.org/https://raw.githubusercontent.com/CCSH/IPTV/main/others.txt",
                    "https://gh-proxy.com/https://raw.githubusercontent.com/CCSH/IPTV/main/others.txt",
                    "https://hk.gh-proxy.org/https://raw.githubusercontent.com/CCSH/IPTV/main/others.txt",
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
        final boolean verifiedSegment;
        final int latencyMs;

        ProbeResult(Candidate candidate, boolean reachable, boolean verifiedSegment, int latencyMs) {
            this.candidate = candidate;
            this.reachable = reachable;
            this.verifiedSegment = verifiedSegment;
            this.latencyMs = latencyMs;
        }

        int finalScore() {
            if (!reachable) {
                return -1;
            }
            int score = candidate.staticScore;
            if (verifiedSegment) {
                score += 25;
            }
            int latencyPenalty = latencyMs / 40;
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

            // Seed built-in verified multi-route Shenzhen local terrestrial channels so they are always
            // probed and available even if a third-party mirror is temporarily slow.
            collectGuangdongCandidates(
                    shenzhenVerifiedSeeds(),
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

            // Submit concurrent fetches for supplemental daily-tested Shenzhen/Guangdong feeds.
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

            // Probe non-Migu-direct groups concurrently to pick highest-availability stream + verified backups.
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
                            if (res != null && res.reachable) {
                                liveResults.add(res);
                            }
                        } catch (Exception ignored) {
                            // Treat timed-out probe as unreachable.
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

    private static List<Channel> shenzhenVerifiedSeeds() {
        List<Channel> seeds = new ArrayList<Channel>();
        // Official SZTV direct streams (H.264 + AAC)
        seeds.add(new Channel("深圳卫视4K", "http://livepull-tcyzb.sztv.com.cn/4KBack.m3u8", "广东"));
        seeds.add(new Channel("深圳直播（第一现场）", "https://livepull-tcyzb.sztv.com.cn/live/YSZ_regularlive.m3u8", "广东"));
        // Shenzhen Urban (深圳都市频道) - 3 independent Mainland routes
        seeds.add(new Channel("深圳都市频道", "http://xhyx.gz.cn:1698/hls/69/index.m3u8", "广东"));
        seeds.add(new Channel("深圳都市频道", "http://183.11.239.36:808/hls/140/index.m3u8", "广东"));
        seeds.add(new Channel("深圳都市频道", "http://120.237.39.10:9901/tsfile/live/1042_1.m3u8?key=txiptv&playlive=1&down=1", "广东"));
        // Shenzhen Drama (深圳电视剧频道) - 2 independent Mainland routes
        seeds.add(new Channel("深圳电视剧频道", "http://xhyx.gz.cn:1698/hls/68/index.m3u8", "广东"));
        seeds.add(new Channel("深圳电视剧频道", "http://183.11.239.36:808/hls/141/index.m3u8", "广东"));
        // Shenzhen Kids (深圳少儿频道) - 4 independent routes (H.264 + AAC preferred)
        seeds.add(new Channel("深圳少儿频道", "http://173.208.212.130:8181/720p/gdszse.m3u8", "广东"));
        seeds.add(new Channel("深圳少儿频道", "http://198.204.228.26/live/gdszse.m3u8", "广东"));
        seeds.add(new Channel("深圳少儿频道", "http://38.75.136.137:98/gslb/dsdqbv/gdszse.m3u8?auth=test20251009", "广东"));
        seeds.add(new Channel("深圳少儿频道", "http://183.11.239.36:808/hls/157/index.m3u8", "广东"));
        // Shenzhen Finance & Life (深圳财经生活) - kept if upstream stream remains active
        seeds.add(new Channel("深圳财经生活", "http://116.77.33.98:44330/tsfile/live/1003_1.m3u8?key=txiptv&playlive=0&authid=0", "广东"));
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
            if (!ChannelCategory.isGuangdong(channel)) {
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
            score = 35;
        } else if (NUMERIC_IPV4_HOST_PATTERN.matcher(lowerUrl).find()) {
            score = 52;
        } else if (lowerUrl.contains("miguvideo.com")
                || lowerUrl.contains("sztv.com.cn")
                || lowerUrl.contains("gitv.tv")
                || lowerUrl.contains("gztv.com")
                || lowerUrl.contains("sun0769.com")
                || lowerUrl.contains("ysp.cctv.cn")
                || lowerUrl.contains("cmsrict.com")
                || lowerUrl.contains("xhyx.gz.cn")
                || lowerUrl.contains("cztv.com")) {
            score = 88;
        } else {
            score = 68;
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

        FetchSample playlist = fetchSample(candidate.channel.url, ua, referer, 4096);
        int latencyMs = (int) Math.max(1L, System.currentTimeMillis() - start);
        if (playlist == null || playlist.data.length == 0) {
            return new ProbeResult(candidate, false, false, latencyMs);
        }
        if (playlist.lowerContentType.contains("text/html")) {
            return new ProbeResult(candidate, false, false, latencyMs);
        }

        String text;
        try {
            text = new String(playlist.data, "UTF-8");
        } catch (Exception ignored) {
            return new ProbeResult(candidate, false, false, latencyMs);
        }

        if (text.contains("#EXTM3U")) {
            String firstMediaUrl = extractFirstMediaUrl(playlist.finalUrl, text);
            if (firstMediaUrl == null) {
                return new ProbeResult(candidate, false, false, latencyMs);
            }
            // If master playlist points to a sub-playlist, resolve one level down.
            if (firstMediaUrl.toLowerCase(Locale.US).contains(".m3u8")) {
                FetchSample sub = fetchSample(firstMediaUrl, ua, referer, 4096);
                if (sub == null || sub.data.length == 0) {
                    return new ProbeResult(candidate, false, false, latencyMs);
                }
                try {
                    String subText = new String(sub.data, "UTF-8");
                    if (!subText.contains("#EXTM3U")) {
                        return new ProbeResult(candidate, false, false, latencyMs);
                    }
                    String subSeg = extractFirstMediaUrl(sub.finalUrl, subText);
                    if (subSeg == null) {
                        return new ProbeResult(candidate, false, false, latencyMs);
                    }
                    firstMediaUrl = subSeg;
                } catch (Exception ignored) {
                    return new ProbeResult(candidate, false, false, latencyMs);
                }
            }

            // Verify the actual media segment is real MPEG-TS / video data (rejects fake 300B error segments).
            FetchSample segment = fetchSample(firstMediaUrl, ua, referer, 8192);
            int totalLatency = (int) Math.max(1L, System.currentTimeMillis() - start);
            if (segment == null || segment.data.length < MIN_TS_SEGMENT_BYTES) {
                return new ProbeResult(candidate, false, false, totalLatency);
            }
            if (segment.lowerContentType.contains("text/html")) {
                return new ProbeResult(candidate, false, false, totalLatency);
            }
            return new ProbeResult(candidate, true, true, totalLatency);
        }

        boolean isMedia = playlist.lowerContentType.contains("mpegurl")
                || playlist.lowerContentType.contains("video/")
                || playlist.lowerContentType.contains("mp2t")
                || playlist.lowerContentType.contains("octet-stream");
        if (!isMedia || playlist.data.length < MIN_TS_SEGMENT_BYTES) {
            return new ProbeResult(candidate, false, false, latencyMs);
        }
        return new ProbeResult(candidate, true, false, latencyMs);
    }

    private static String extractFirstMediaUrl(String baseUrl, String m3uText) {
        String[] lines = m3uText.split("\n");
        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.length() == 0 || line.startsWith("#")) {
                continue;
            }
            try {
                return new URL(new URL(baseUrl), line).toString();
            } catch (Exception ignored) {
                return null;
            }
        }
        return null;
    }

    private static final class FetchSample {
        final String finalUrl;
        final String lowerContentType;
        final byte[] data;

        FetchSample(String finalUrl, String lowerContentType, byte[] data) {
            this.finalUrl = finalUrl;
            this.lowerContentType = lowerContentType;
            this.data = data;
        }
    }

    private static FetchSample fetchSample(String initialUrl, String userAgent,
                                           String referer, int maxBytes) {
        String currentUrl = initialUrl;
        for (int redirect = 0; redirect <= MAX_PROBE_REDIRECTS; redirect++) {
            HttpURLConnection connection = null;
            InputStream input = null;
            try {
                connection = (HttpURLConnection) new URL(currentUrl).openConnection();
                connection.setConnectTimeout(PROBE_CONNECT_TIMEOUT_MS);
                connection.setReadTimeout(PROBE_READ_TIMEOUT_MS);
                connection.setInstanceFollowRedirects(false);
                connection.setRequestProperty("Range", "bytes=0-" + (maxBytes - 1));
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

                String contentType = connection.getContentType();
                String lowerType = contentType != null ? contentType.toLowerCase(Locale.US) : "";
                input = connection.getInputStream();
                ByteArrayOutputStream buffer = new ByteArrayOutputStream(Math.min(maxBytes, 4096));
                byte[] chunk = new byte[1024];
                int total = 0;
                int read;
                while (total < maxBytes
                        && (read = input.read(chunk, 0, Math.min(chunk.length, maxBytes - total))) != -1) {
                    buffer.write(chunk, 0, read);
                    total += read;
                }
                return new FetchSample(currentUrl, lowerType, buffer.toByteArray());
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
}
