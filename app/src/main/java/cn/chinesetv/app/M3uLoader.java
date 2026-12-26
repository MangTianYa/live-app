package cn.chinesetv.app;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class M3uLoader {
    private static final int CONNECT_TIMEOUT_MS = 8000;
    private static final int READ_TIMEOUT_MS = 10000;
    private static final int MIN_VALID_CHANNELS = 5;
    private static final Pattern TVG_ID_PATTERN = Pattern.compile("tvg-id=\"([^\"]+)\"");
    private static final Pattern GROUP_TITLE_PATTERN = Pattern.compile("group-title=\"([^\"]+)\"");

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

    private static List<Channel> tryLoadSource(PlaylistSource source) {
        for (String url : source.urls) {
            try {
                return load(url);
            } catch (Exception ignored) {
                // Try the next mirror URL for this source.
            }
        }
        return null;
    }

    static List<Channel> load(String playlistUrl) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(playlistUrl).openConnection();
        connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
        connection.setReadTimeout(READ_TIMEOUT_MS);
        connection.setRequestProperty("User-Agent", "ChineseTV/1.0");
        connection.setInstanceFollowRedirects(true);

        InputStream input = null;
        try {
            int responseCode = connection.getResponseCode();
            if (responseCode < 200 || responseCode >= 300) {
                throw new IOException("HTTP " + responseCode);
            }
            input = connection.getInputStream();
            return parse(input);
        } finally {
            if (input != null) {
                input.close();
            }
            connection.disconnect();
        }
    }

    static List<Channel> fallbackChannels() {
        List<Channel> channels = new ArrayList<Channel>();
        channels.add(new Channel("CCTV-1 综合", "http://218.104.239.114:9901/tsfile/live/0001_1.m3u8?key=txiptv&playlive=1&authid=0"));
        channels.add(new Channel("CCTV-13 新闻", "http://218.104.239.114:9901/tsfile/live/0013_1.m3u8?key=txiptv&playlive=1&authid=0"));
        channels.add(new Channel("浙江卫视", "http://ali-m-l.cztv.com/channels/lantian/channel001/1080p.m3u8"));
        channels.add(new Channel("湖南卫视", "http://218.104.239.114:9901/tsfile/live/0128_1.m3u8?key=txiptv&playlive=1&authid=0"));
        return channels;
    }

    private static List<Channel> parse(InputStream input) throws IOException {
        List<Channel> channels = new ArrayList<Channel>();
        BufferedReader reader = new BufferedReader(new InputStreamReader(input, "UTF-8"));
        String pendingName = null;
        String pendingId = null;
        boolean skipPending = false;
        String line;
        while ((line = reader.readLine()) != null) {
            line = line.trim();
            if (line.startsWith("#EXTINF:")) {
                int comma = line.lastIndexOf(',');
                pendingName = comma >= 0 ? line.substring(comma + 1).trim() : "未命名频道";
                Matcher idMatcher = TVG_ID_PATTERN.matcher(line);
                pendingId = idMatcher.find() ? idMatcher.group(1) : null;
                Matcher groupMatcher = GROUP_TITLE_PATTERN.matcher(line);
                String groupTitle = groupMatcher.find() ? groupMatcher.group(1) : null;
                skipPending = isPlaceholderEntry(pendingId, groupTitle, pendingName);
            } else if (pendingName != null && (line.startsWith("http://") || line.startsWith("https://"))) {
                if (!skipPending) {
                    channels.add(new Channel(ChannelNameTranslator.translate(pendingId, pendingName), line));
                }
                pendingName = null;
                pendingId = null;
                skipPending = false;
            }
        }
        if (channels.size() < MIN_VALID_CHANNELS) {
            throw new IOException("Too few channels in playlist: " + channels.size());
        }
        return channels;
    }

    private static boolean isPlaceholderEntry(String tvgId, String groupTitle, String name) {
        return "更新时间".equals(tvgId)
                || "更新时间".equals(groupTitle)
                || "支持作者".equals(name);
    }
}
