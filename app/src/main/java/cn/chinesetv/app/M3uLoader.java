package cn.chinesetv.app;

import android.net.Uri;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class M3uLoader {
    private static final int CONNECT_TIMEOUT_MS = 8000;
    private static final int READ_TIMEOUT_MS = 10000;
    private static final int MAX_REDIRECTS = 5;
    private static final int MIN_VALID_CHANNELS = 5;
    private static final Pattern TVG_ID_PATTERN = Pattern.compile("tvg-id=\"([^\"]+)\"");
    private static final Pattern GROUP_TITLE_PATTERN = Pattern.compile("group-title=\"([^\"]+)\"");
    private static final Pattern USER_AGENT_PATTERN = Pattern.compile("http-user-agent=\"([^\"]+)\"");
    private static final Pattern REFERER_PATTERN = Pattern.compile("http-referr?er=\"([^\"]+)\"");
    private static final Pattern NUMERIC_IPV4_HOST_PATTERN =
            Pattern.compile("^https?://\\d+\\.\\d+\\.\\d+\\.\\d+(:\\d+)?(/|$)");

    static final class LoadResult {
        final List<Channel> channels;
        final PlaylistSource activeSource;
        final boolean fallbackUsed;

        LoadResult(List<Channel> channels, PlaylistSource activeSource, boolean fallbackUsed) {
            this.channels = channels;
            this.activeSource = activeSource;
            this.fallbackUsed = fallbackUsed;
        }
    }

    private M3uLoader() {
    }

    static LoadResult loadSelected(PlaylistSource selectedSource) {
        if (selectedSource == null || selectedSource.isAuto()) {
            for (PlaylistSource candidate : PlaylistSource.REMOTE_SOURCES) {
                if (!candidate.autoCandidate) {
                    continue;
                }
                List<Channel> channels = tryLoadSource(candidate);
                if (channels != null) {
                    return new LoadResult(channels, candidate, false);
                }
            }
            return new LoadResult(fallbackChannels(), null, true);
        }

        List<Channel> channels = tryLoadSource(selectedSource);
        if (channels != null) {
            return new LoadResult(channels, selectedSource, false);
        }
        return new LoadResult(fallbackChannels(), null, true);
    }

    static List<Channel> tryLoadSource(PlaylistSource source) {
        if (source.isMiguDirect()) {
            try {
                return MiguLiveLoader.loadChannels();
            } catch (Exception ignored) {
                return null;
            }
        }
        for (String url : source.urls) {
            try {
                return load(url, source.domainAacOnly);
            } catch (Exception ignored) {
                // Try the next mirror URL for this source.
            }
        }
        return null;
    }

    static List<Channel> load(String playlistUrl, boolean domainAacOnly) throws IOException {
        return load(playlistUrl, domainAacOnly, false);
    }

    static List<Channel> loadGuangdongOnly(String playlistUrl) throws IOException {
        return load(playlistUrl, false, true);
    }

    private static List<Channel> load(String playlistUrl, boolean domainAacOnly,
                                      boolean guangdongOnly) throws IOException {
        HttpURLConnection connection = openFollowingRedirects(playlistUrl);
        InputStream input = null;
        try {
            input = connection.getInputStream();
            return parse(input, domainAacOnly, guangdongOnly);
        } finally {
            if (input != null) {
                input.close();
            }
            connection.disconnect();
        }
    }

    private static HttpURLConnection openFollowingRedirects(String initialUrl) throws IOException {
        String currentUrl = initialUrl;
        for (int redirect = 0; redirect <= MAX_REDIRECTS; redirect++) {
            HttpURLConnection connection = (HttpURLConnection) new URL(currentUrl).openConnection();
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("User-Agent", "ChineseTV/1.3");
            int responseCode = connection.getResponseCode();
            if (responseCode >= 300 && responseCode < 400) {
                String location = connection.getHeaderField("Location");
                connection.disconnect();
                if (location == null || location.length() == 0) {
                    throw new IOException("Redirect without Location: HTTP " + responseCode);
                }
                currentUrl = new URL(new URL(currentUrl), location).toString();
                continue;
            }
            if (responseCode < 200 || responseCode >= 300) {
                connection.disconnect();
                throw new IOException("HTTP " + responseCode);
            }
            return connection;
        }
        throw new IOException("Too many redirects");
    }

    static List<Channel> fallbackChannels() {
        List<Channel> channels = new ArrayList<Channel>();
        channels.add(Channel.forMigu("CCTV-1 综合", "608807420", "央视"));
        channels.add(Channel.forMigu("CCTV-5 体育", "641886683", "央视"));
        channels.add(Channel.forMigu("CCTV-13 新闻", "608807423", "央视"));
        channels.add(Channel.forMigu("东方卫视", "651632648", "卫视"));
        channels.add(Channel.forMigu("北京卫视", "630287636", "卫视"));
        channels.add(Channel.forMigu("江苏卫视", "623899368", "卫视"));
        channels.add(Channel.forMigu("广东卫视", "608831231", "卫视"));
        channels.add(new Channel("浙江卫视", "http://ali-m-l.cztv.com/channels/lantian/channel001/1080p.m3u8", "卫视"));
        return channels;
    }

    private static List<Channel> parse(InputStream input, boolean domainAacOnly,
                                       boolean guangdongOnly) throws IOException {
        List<Channel> ipv4Channels = new ArrayList<Channel>();
        List<Channel> ipv6Channels = new ArrayList<Channel>();
        BufferedReader reader = new BufferedReader(new InputStreamReader(input, "UTF-8"));
        String pendingName = null;
        String pendingId = null;
        String pendingGroupTitle = null;
        String pendingUserAgent = null;
        String pendingReferer = null;
        String currentTxtGroup = "";
        boolean skipPending = false;
        String line;
        while ((line = reader.readLine()) != null) {
            line = line.trim();
            if (line.length() == 0) {
                continue;
            }
            if (line.startsWith("#EXTINF:")) {
                int comma = line.lastIndexOf(',');
                pendingName = comma >= 0 ? line.substring(comma + 1).trim() : "未命名频道";
                pendingId = extractGroup(TVG_ID_PATTERN, line);
                pendingGroupTitle = extractGroup(GROUP_TITLE_PATTERN, line);
                pendingUserAgent = extractGroup(USER_AGENT_PATTERN, line);
                pendingReferer = extractGroup(REFERER_PATTERN, line);
                skipPending = isPlaceholderEntry(pendingId, pendingGroupTitle, pendingName);
            } else if (pendingName != null && line.startsWith("#EXTVLCOPT:")) {
                String option = line.substring("#EXTVLCOPT:".length()).trim();
                if (option.startsWith("http-user-agent=")) {
                    pendingUserAgent = option.substring("http-user-agent=".length()).trim();
                } else if (option.startsWith("http-referrer=")) {
                    pendingReferer = option.substring("http-referrer=".length()).trim();
                } else if (option.startsWith("http-referer=")) {
                    pendingReferer = option.substring("http-referer=".length()).trim();
                }
            } else if (pendingName != null && (line.startsWith("http://") || line.startsWith("https://"))) {
                String streamUrl = normalizeStreamUrl(line);
                if (!skipPending
                        && streamUrl != null
                        && !isNonStreamUrl(streamUrl)
                        && (!domainAacOnly || isCompatibleDomainAacUrl(streamUrl))) {
                    Channel channel = new Channel(
                            ChannelNameTranslator.translate(pendingId, pendingName),
                            streamUrl,
                            pendingGroupTitle,
                            pendingUserAgent,
                            pendingReferer);
                    if (!guangdongOnly || ChannelCategory.isGuangdong(channel)) {
                        if (isIpv6LiteralUrl(streamUrl)) {
                            ipv6Channels.add(channel);
                        } else {
                            ipv4Channels.add(channel);
                        }
                    }
                }
                pendingName = null;
                pendingId = null;
                pendingGroupTitle = null;
                pendingUserAgent = null;
                pendingReferer = null;
                skipPending = false;
            } else if (pendingName == null && !line.startsWith("#")) {
                if (line.endsWith(",#genre#")) {
                    currentTxtGroup = line.substring(0, line.length() - ",#genre#".length()).trim();
                    continue;
                }
                int comma = line.indexOf(',');
                if (comma > 0 && comma < line.length() - 1) {
                    String txtName = line.substring(0, comma).trim();
                    String txtUrlPart = line.substring(comma + 1).trim();
                    int hash = txtUrlPart.indexOf('#');
                    if (hash > 0) {
                        txtUrlPart = txtUrlPart.substring(0, hash).trim();
                    }
                    String streamUrl = normalizeStreamUrl(txtUrlPart);
                    if (txtName.length() > 0
                            && !isPlaceholderEntry(null, currentTxtGroup, txtName)
                            && streamUrl != null
                            && !isNonStreamUrl(streamUrl)
                            && (!domainAacOnly || isCompatibleDomainAacUrl(streamUrl))) {
                        Channel channel = new Channel(
                                ChannelNameTranslator.translate(null, txtName),
                                streamUrl,
                                currentTxtGroup,
                                null,
                                null);
                        if (!guangdongOnly || ChannelCategory.isGuangdong(channel)) {
                            if (isIpv6LiteralUrl(streamUrl)) {
                                ipv6Channels.add(channel);
                            } else {
                                ipv4Channels.add(channel);
                            }
                        }
                    }
                }
            }
        }

        List<Channel> channels = new ArrayList<Channel>(ipv4Channels.size() + ipv6Channels.size());
        channels.addAll(ipv4Channels);
        channels.addAll(ipv6Channels);
        if (!guangdongOnly && channels.size() < MIN_VALID_CHANNELS) {
            throw new IOException("Too few channels in playlist: " + channels.size());
        }
        return channels;
    }

    private static String extractGroup(Pattern pattern, String line) {
        Matcher matcher = pattern.matcher(line);
        return matcher.find() ? matcher.group(1).trim() : null;
    }

    private static String normalizeStreamUrl(String rawLine) {
        String candidate = rawLine;
        int semicolon = candidate.indexOf(';');
        if (semicolon > 0) {
            candidate = candidate.substring(0, semicolon).trim();
        }
        int dollar = candidate.indexOf('$');
        if (dollar > 0) {
            candidate = candidate.substring(0, dollar).trim();
        }
        if (candidate.startsWith("http://") || candidate.startsWith("https://")) {
            return Uri.encode(candidate, "@#&=*+-_.,:!?()/~'%[]");
        }
        return null;
    }

    private static boolean isNonStreamUrl(String url) {
        String lower = url.toLowerCase(Locale.US);
        return lower.endsWith(".txt")
                || lower.endsWith(".md")
                || lower.endsWith(".flv")
                || lower.contains("/rtp/")
                || lower.contains("/udp/")
                || lower.contains("txmov2.a.kwimgs.com")
                || lower.contains("vd2.bdstatic.com");
    }

    private static boolean isCompatibleDomainAacUrl(String url) {
        String lower = url.toLowerCase(Locale.US);
        // Filter out hotel/telecom bare-IP streams (mostly MP2/AC-3 silent on native Android VideoView
        // or dead overseas IPs) and known broken/non-mainland hosts so 1080P精选 stays 100% AAC audible.
        if (NUMERIC_IPV4_HOST_PATTERN.matcher(lower).find()) {
            return false;
        }
        if (lower.contains("/tsfile/live/")
                || lower.contains("sagrad.org")
                || lower.contains("dash2.antik.sk")
                || lower.contains("streamlock.net")) {
            return false;
        }
        return true;
    }

    private static boolean isIpv6LiteralUrl(String url) {
        return url.startsWith("http://[") || url.startsWith("https://[");
    }

    private static boolean isPlaceholderEntry(String tvgId, String groupTitle, String name) {
        return "更新时间".equals(tvgId)
                || "更新时间".equals(groupTitle)
                || "SkylineWebcams".equalsIgnoreCase(groupTitle)
                || "支持作者".equals(name)
                || ChannelCategory.isExcludedChannelName(name)
                || (name != null && name.contains("使用说明"));
    }
}
