package cn.chinesetv.app;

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
    private static final int MAX_PROBE_CANDIDATES_PER_CHANNEL = 5;
    private static final int MAX_PROBE_REDIRECTS = 3;
    private static final long SOURCE_FETCH_TIMEOUT_MS = 10000L;
    private static final long PROBE_TASK_TIMEOUT_MS = 4000L;

    private static final Pattern NUMERIC_IPV4_HOST_PATTERN =
            Pattern.compile("^https?://\\d+\\.\\d+\\.\\d+\\.\\d+(:\\d+)?(/|$)");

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
        final boolean verifiedM3u8;
        final int latencyMs;

        ProbeResult(Candidate candidate, boolean reachable, boolean verifiedM3u8, int latencyMs) {
            this.candidate = candidate;
            this.reachable = reachable;
            this.verifiedM3u8 = verifiedM3u8;
            this.latencyMs = latencyMs;
        }

        int finalScore() {
            if (!reachable) {
                return -1;
            }
            int score = candidate.staticScore;
            if (verifiedM3u8) {
                score += 20;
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

            // Include channels from currently loaded non-auto source (e.g., China Mobile 4K) if selected.
            if (alreadyLoadedSource != null
                    && !alreadyLoadedSource.autoCandidate
                    && alreadyLoadedChannels != null) {
                collectGuangdongCandidates(
                        alreadyLoadedChannels,
                        PlaylistSource.REMOTE_SOURCES.length,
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

            // Probe non-Migu-direct groups concurrently to pick the genuinely highest-availability stream.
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
                fallbackResults.add(new RankedChannel(key, bestStatic.channel, bestStatic.staticScore));

                if (bestStatic.channel.isMiguDirect()) {
                    verifiedResults.add(new RankedChannel(key, bestStatic.channel, bestStatic.staticScore));
                    continue;
                }

                List<Future<ProbeResult>> futures = probeFuturesByKey.get(key);
                ProbeResult bestLive = null;
                if (futures != null) {
                    for (Future<ProbeResult> future : futures) {
                        try {
                            ProbeResult res = future.get(PROBE_TASK_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                            if (res != null && res.reachable) {
                                if (bestLive == null || res.finalScore() > bestLive.finalScore()) {
                                    bestLive = res;
                                }
                            }
                        } catch (Exception ignored) {
                            // Treat timed-out probe as unreachable.
                        }
                    }
                }
                if (bestLive != null) {
                    verifiedResults.add(new RankedChannel(
                            key, bestLive.candidate.channel, bestLive.finalScore()));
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
        String upperName = channel.name != null ? channel.name.toUpperCase(Locale.US) : "";

        int score;
        if (lowerUrl.startsWith("http://[") || lowerUrl.startsWith("https://[")) {
            score = 20;
        } else if (lowerUrl.contains("/tsfile/live/")) {
            score = 25;
        } else if (NUMERIC_IPV4_HOST_PATTERN.matcher(lowerUrl).find()) {
            score = 45;
        } else if (lowerUrl.contains("miguvideo.com")
                || lowerUrl.contains("gitv.tv")
                || lowerUrl.contains("sztv.com.cn")
                || lowerUrl.contains("gztv.com")
                || lowerUrl.contains("sun0769.com")
                || lowerUrl.contains("ysp.cctv.cn")
                || lowerUrl.contains("cmsrict.com")
                || lowerUrl.contains("cztv.com")) {
            score = 85;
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
            // Unencrypted Migu GSLB often expires or returns HTTP 661.
            score -= 20;
        }
        // Slight preference for universal H.264 1080p over HEVC 4K on Android 4.0-15 native VideoView
        // when both are live Mainland domain CDNs.
        if (upperName.contains("4K") && lowerUrl.contains("4kback")) {
            score -= 4;
        }
        int sourceBonus = Math.max(0, 7 - sourceIndex);
        return score + sourceBonus;
    }

    private static ProbeResult probeCandidate(Candidate candidate) {
        long start = System.currentTimeMillis();
        String currentUrl = candidate.channel.url;
        for (int redirect = 0; redirect <= MAX_PROBE_REDIRECTS; redirect++) {
            HttpURLConnection connection = null;
            InputStream input = null;
            try {
                connection = (HttpURLConnection) new URL(currentUrl).openConnection();
                connection.setConnectTimeout(PROBE_CONNECT_TIMEOUT_MS);
                connection.setReadTimeout(PROBE_READ_TIMEOUT_MS);
                connection.setInstanceFollowRedirects(false);
                connection.setRequestProperty("Range", "bytes=0-1023");
                String ua = (candidate.channel.userAgent != null
                        && candidate.channel.userAgent.length() > 0)
                        ? candidate.channel.userAgent
                        : MiguLiveLoader.ANDROID_USER_AGENT;
                connection.setRequestProperty("User-Agent", ua);
                if (candidate.channel.referer != null && candidate.channel.referer.length() > 0) {
                    connection.setRequestProperty("Referer", candidate.channel.referer);
                }

                int code = connection.getResponseCode();
                if (code >= 300 && code < 400) {
                    String location = connection.getHeaderField("Location");
                    if (location == null || location.length() == 0) {
                        return new ProbeResult(candidate, false, false, PROBE_CONNECT_TIMEOUT_MS);
                    }
                    currentUrl = new URL(new URL(currentUrl), location).toString();
                    continue;
                }
                if (code < 200 || code >= 300) {
                    return new ProbeResult(candidate, false, false, PROBE_CONNECT_TIMEOUT_MS);
                }

                String contentType = connection.getContentType();
                String lowerType = contentType != null ? contentType.toLowerCase(Locale.US) : "";
                if (lowerType.contains("text/html")) {
                    return new ProbeResult(candidate, false, false, PROBE_CONNECT_TIMEOUT_MS);
                }

                input = connection.getInputStream();
                byte[] buffer = new byte[256];
                int read = input.read(buffer);
                int latencyMs = (int) Math.max(1L, System.currentTimeMillis() - start);
                if (read <= 0) {
                    return new ProbeResult(candidate, false, false, latencyMs);
                }

                String head = new String(buffer, 0, read, "UTF-8");
                boolean isM3u8 = head.contains("#EXTM3U");
                boolean isMedia = lowerType.contains("mpegurl")
                        || lowerType.contains("video/")
                        || lowerType.contains("mp2t")
                        || lowerType.contains("octet-stream");
                if (!isM3u8 && !isMedia) {
                    return new ProbeResult(candidate, false, false, latencyMs);
                }
                return new ProbeResult(candidate, true, isM3u8, latencyMs);
            } catch (Exception ignored) {
                return new ProbeResult(candidate, false, false, PROBE_CONNECT_TIMEOUT_MS);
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
        return new ProbeResult(candidate, false, false, PROBE_CONNECT_TIMEOUT_MS);
    }
}
