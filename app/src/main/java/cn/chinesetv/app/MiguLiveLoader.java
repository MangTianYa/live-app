package cn.chinesetv.app;

import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TimeZone;

final class MiguLiveLoader {
    private static final int CONNECT_TIMEOUT_MS = 8000;
    private static final int READ_TIMEOUT_MS = 10000;
    private static final int MIN_VALID_CHANNELS = 5;
    private static final long URL_CACHE_TTL_MS = 20L * 60L * 1000L;

    private static final String APP_VERSION = "2600034600";
    private static final String CHANNEL_ID = APP_VERSION + "-99000-201600010010028";
    private static final String GUANGDONG_TV_PID = "608831231";
    private static final String DD_KEYS = "cdabyzwxkl";
    private static final String H5_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    static final String ANDROID_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";

    private static final String[][] CATEGORIES = new String[][] {
            {"1ff892f2b5ab4a79be6e25b69d2f5d05", "央视"},
            {"0847b3f6c08a4ca28f85ba5701268424", "卫视"},
            {"7538163cdac044398cb292ecf75db4e0", "体育"},
            {"855e9adc91b04ea18ef3f2dbd43f495b", "地方"},
            {"10b0d04cb23d4ac5945c4bc77c7ac44e", "影视"},
            {"fc2f5b8fd7db43ff88c4243e731ecede", "少儿"},
            {"c584f67ad63f4bc983c31de3a9be977c", "新闻"},
            {"e1165138bdaa44b9a3138d74af6c6673", "纪实"},
            {"af72267483d94275995a4498b2799ecd", "教育"}
    };

    private static final Set<String> EXCLUDED_NAMES = new HashSet<String>();
    private static final Set<String> EXCLUDED_PIDS = new HashSet<String>();
    private static final Map<String, CachedUrl> URL_CACHE = new HashMap<String, CachedUrl>();
    private static final Random RANDOM = new Random();
    private static final String CLIENT_ID = md5("chinesetv-" + System.currentTimeMillis());

    static {
        EXCLUDED_NAMES.add("CHC动作电影");
        EXCLUDED_NAMES.add("CHC家庭影院");
        EXCLUDED_NAMES.add("海南广播电视总台自贸频道");
        EXCLUDED_NAMES.add("海南广播电视总台社会与法频道");
        EXCLUDED_NAMES.add("海南广播电视总台新闻频道");
        EXCLUDED_NAMES.add("海南广播电视总台文旅频道");
        EXCLUDED_NAMES.add("海南广播电视总台少儿频道");
        // 东南卫视在咪咕接口返回 COPYRIGHT_SHIELD_INVALID，无法匿名播放
        EXCLUDED_PIDS.add("849116810");
        // 海峡卫视、上视东方影视在咪咕接口返回 403「节目播出调整」，暂不可播放
        EXCLUDED_PIDS.add("849119120");
        EXCLUDED_PIDS.add("617290047");
    }

    private static boolean useLegacyHttp() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP;
    }

    private static final class CachedUrl {
        final String url;
        final long expiresAt;

        CachedUrl(String url, long expiresAt) {
            this.url = url;
            this.expiresAt = expiresAt;
        }
    }

    private MiguLiveLoader() {
    }

    static List<Channel> loadChannels() throws IOException {
        List<Channel> channels = new ArrayList<Channel>();
        Set<String> seenPids = new HashSet<String>();
        IOException lastError = null;

        for (String[] category : CATEGORIES) {
            try {
                fetchCategoryChannels(category[0], category[1], channels, seenPids);
            } catch (IOException e) {
                lastError = e;
            }
        }

        if (channels.size() < MIN_VALID_CHANNELS) {
            if (lastError != null) {
                throw lastError;
            }
            throw new IOException("Too few Migu channels: " + channels.size());
        }
        return channels;
    }

    private static void fetchCategoryChannels(String categoryId, String groupTitle,
                                              List<Channel> out, Set<String> seenPids)
            throws IOException {
        String scheme = useLegacyHttp() ? "http://" : "https://";
        String apiUrl = scheme + "program-sc.miguvideo.com/live/v2/tv-data/" + categoryId;
        HttpURLConnection connection = (HttpURLConnection) new URL(apiUrl).openConnection();
        connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
        connection.setReadTimeout(READ_TIMEOUT_MS);
        connection.setRequestProperty("Accept", "application/json, text/plain, */*");
        connection.setRequestProperty("Origin", "https://m.miguvideo.com");
        connection.setRequestProperty("Referer", "https://m.miguvideo.com/");
        connection.setRequestProperty("User-Agent", H5_USER_AGENT);
        connection.setRequestProperty("appCode", "miguvideo_default_h5");
        connection.setRequestProperty("appId", "miguvideo");
        connection.setRequestProperty("channel", "H5");
        connection.setRequestProperty("terminalId", "h5");

        try {
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) {
                throw new IOException("Migu list HTTP " + status);
            }
            String body = readUtf8(connection.getInputStream());
            JSONObject root = new JSONObject(body);
            JSONObject bodyObj = root.optJSONObject("body");
            if (bodyObj == null) {
                return;
            }
            JSONArray dataList = bodyObj.optJSONArray("dataList");
            if (dataList == null) {
                return;
            }
            for (int i = 0; i < dataList.length(); i++) {
                JSONObject item = dataList.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                String name = item.optString("name", "").trim();
                String pid = item.optString("pID", "").trim();
                if (name.length() == 0 || pid.length() == 0) {
                    continue;
                }
                if (EXCLUDED_NAMES.contains(name)
                        || EXCLUDED_PIDS.contains(pid)
                        || seenPids.contains(pid)) {
                    continue;
                }
                seenPids.add(pid);
                out.add(Channel.forMigu(name, pid, groupTitle));
            }
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Migu list parse error: " + e.getMessage());
        } finally {
            connection.disconnect();
        }
    }

    static String resolvePlayUrl(String pid) throws IOException {
        return resolvePlayUrl(pid, AppPreferences.QUALITY_AUTO);
    }

    static String resolvePlayUrl(String pid, int qualityMode) throws IOException {
        if (pid == null || pid.length() == 0) {
            throw new IOException("Empty Migu PID");
        }

        String cacheKey = pid + "#" + qualityMode;
        long now = System.currentTimeMillis();
        synchronized (URL_CACHE) {
            CachedUrl cached = URL_CACHE.get(cacheKey);
            if (cached != null && cached.expiresAt > now) {
                return cached.url;
            }
        }

        String resolved = null;
        if (qualityMode == AppPreferences.QUALITY_SD || GUANGDONG_TV_PID.equals(pid)) {
            resolved = requestSignedUrl(pid, "2", false);
        } else if (qualityMode == AppPreferences.QUALITY_UHD) {
            // Optional HEVC/4K mode with graceful H.264 fallback.
            resolved = requestSignedUrl(pid, "3", true);
            if (resolved == null) {
                resolved = requestSignedUrl(pid, "3", false);
            }
            if (resolved == null) {
                resolved = requestSignedUrl(pid, "2", false);
            }
        } else {
            // QUALITY_AUTO (default) and QUALITY_HD: use universal H.264 HD (107/107 verified)
            // to prevent black-screen audio-only playback on Migu kailu H.265 channels (e.g. CCTV1/2).
            resolved = requestSignedUrl(pid, "3", false);
            if (resolved == null) {
                resolved = requestSignedUrl(pid, "2", false);
            }
        }
        if (resolved == null || resolved.length() == 0) {
            throw new IOException("Failed to resolve Migu HD URL for PID " + pid);
        }

        String finalUrl = resolveRedirectUrl(resolved);
        synchronized (URL_CACHE) {
            URL_CACHE.put(cacheKey, new CachedUrl(finalUrl, System.currentTimeMillis() + URL_CACHE_TTL_MS));
        }
        return finalUrl;
    }

    static void invalidateCache(String pid) {
        if (pid == null) {
            return;
        }
        synchronized (URL_CACHE) {
            String prefix = pid + "#";
            List<String> keysToRemove = new ArrayList<String>();
            for (String key : URL_CACHE.keySet()) {
                if (key.startsWith(prefix)) {
                    keysToRemove.add(key);
                }
            }
            for (String key : keysToRemove) {
                URL_CACHE.remove(key);
            }
        }
    }

    static void clearCache() {
        synchronized (URL_CACHE) {
            URL_CACHE.clear();
        }
    }

    private static String requestSignedUrl(String pid, String rateType, boolean enableH265)
            throws IOException {
        String timestamp = String.valueOf(System.currentTimeMillis());
        int randomNum;
        synchronized (RANDOM) {
            randomNum = RANDOM.nextInt(1000000);
        }
        String salt = String.format(Locale.US, "%06d25", randomNum);
        String md = md5(timestamp + pid + APP_VERSION.substring(0, 8));
        String suffix = "2cac4f2c6c3346a5b34e085725ef7e33migu" + salt.substring(0, 4);
        String sign = md5(md + suffix);

        String scheme = useLegacyHttp() ? "http://" : "https://";
        String requestUrl = scheme + "play.miguvideo.com/playurl/v1/play/playurl"
                + "?sign=" + sign
                + "&rateType=" + rateType
                + "&contId=" + pid
                + "&timestamp=" + timestamp
                + "&salt=" + salt
                + "&flvEnable=true&super4k=true"
                + (enableH265 ? "&h265N=true&4kvivid=true&2Kvivid=true&vivid=2" : "");

        HttpURLConnection connection = (HttpURLConnection) new URL(requestUrl).openConnection();
        connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
        connection.setReadTimeout(READ_TIMEOUT_MS);
        connection.setRequestProperty("AppVersion", APP_VERSION);
        connection.setRequestProperty("TerminalId", "android");
        connection.setRequestProperty("X-UP-CLIENT-CHANNEL-ID", CHANNEL_ID);
        connection.setRequestProperty("ClientId", CLIENT_ID);
        connection.setRequestProperty("User-Agent", ANDROID_USER_AGENT);

        try {
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) {
                return null;
            }
            String body = readUtf8(connection.getInputStream());
            JSONObject root = new JSONObject(body);
            JSONObject bodyObj = root.optJSONObject("body");
            if (bodyObj == null) {
                return null;
            }
            JSONObject urlInfo = bodyObj.optJSONObject("urlInfo");
            if (urlInfo == null) {
                return null;
            }
            String rawUrl = urlInfo.optString("url", "").trim();
            if (rawUrl.length() == 0) {
                return null;
            }
            JSONObject content = bodyObj.optJSONObject("content");
            String realPid = content != null ? content.optString("contId", pid) : pid;
            if (realPid == null || realPid.length() == 0) {
                realPid = pid;
            }
            return buildDdCalcuUrl(rawUrl, realPid);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            return null;
        } finally {
            connection.disconnect();
        }
    }

    private static String buildDdCalcuUrl(String rawUrl, String realPid) {
        String playUrl = rawUrl;
        int puIndex = rawUrl.indexOf("&puData=");
        if (puIndex >= 0) {
            int valueStart = puIndex + "&puData=".length();
            int valueEnd = rawUrl.indexOf('&', valueStart);
            String puData = valueEnd >= 0
                    ? rawUrl.substring(valueStart, valueEnd)
                    : rawUrl.substring(valueStart);
            if (puData.length() >= 2) {
                String ddCalcu = computeDdCalcu(puData, realPid);
                playUrl = rawUrl + "&ddCalcu=" + ddCalcu + "&sv=10004&ct=android";
            }
        }
        if (useLegacyHttp()) {
            if (playUrl.startsWith("https://")) {
                playUrl = "http://" + playUrl.substring("https://".length());
            }
        } else if (playUrl.startsWith("http://")) {
            playUrl = "https://" + playUrl.substring("http://".length());
        }
        return playUrl;
    }

    private static String computeDdCalcu(String puData, String realPid) {
        SimpleDateFormat dateFormat = new SimpleDateFormat("yyyyMMdd", Locale.US);
        dateFormat.setTimeZone(TimeZone.getTimeZone("GMT+8"));
        String ymd = dateFormat.format(new Date());
        int yearDigit = ymd.length() > 2 ? digitAt(ymd, 2) : 2;
        int pidDigit = realPid.length() > 6 ? digitAt(realPid, 6) : 0;

        StringBuilder dd = new StringBuilder(puData.length() + 4);
        int half = puData.length() / 2;
        for (int i = 0; i < half; i++) {
            dd.append(puData.charAt(puData.length() - i - 1));
            dd.append(puData.charAt(i));
            if (i == 1) {
                dd.append('v');
            } else if (i == 2) {
                dd.append(DD_KEYS.charAt(yearDigit));
            } else if (i == 3) {
                dd.append(DD_KEYS.charAt(pidDigit));
            } else if (i == 4) {
                dd.append('a');
            }
        }
        return dd.toString();
    }

    private static int digitAt(String value, int index) {
        char ch = value.charAt(index);
        if (ch >= '0' && ch <= '9') {
            return ch - '0';
        }
        return 0;
    }

    private static String resolveRedirectUrl(String signedUrl) {
        for (int attempt = 0; attempt < 4; attempt++) {
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL(signedUrl).openConnection();
                connection.setConnectTimeout(6000);
                connection.setReadTimeout(6000);
                connection.setInstanceFollowRedirects(false);
                connection.setRequestProperty("User-Agent", ANDROID_USER_AGENT);
                int status = connection.getResponseCode();
                if (status >= 300 && status < 400) {
                    String location = connection.getHeaderField("Location");
                    if (location != null && location.length() > 0) {
                        if (!location.startsWith("http://bofang")
                                && !location.startsWith("https://bofang")) {
                            return location;
                        }
                    }
                } else if (status >= 200 && status < 300) {
                    return signedUrl;
                }
            } catch (Exception ignored) {
                // Retry or fall back to signed URL.
            } finally {
                if (connection != null) {
                    connection.disconnect();
                }
            }
            if (attempt < 3) {
                try {
                    Thread.sleep(150);
                } catch (InterruptedException ignored) {
                    break;
                }
            }
        }
        return signedUrl;
    }

    private static String readUtf8(InputStream input) throws IOException {
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int count;
            while ((count = input.read(chunk)) != -1) {
                buffer.write(chunk, 0, count);
            }
            return buffer.toString("UTF-8");
        } finally {
            input.close();
        }
    }

    private static String md5(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("MD5");
            byte[] bytes = digest.digest(input.getBytes("UTF-8"));
            StringBuilder hex = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                int value = b & 0xFF;
                if (value < 16) {
                    hex.append('0');
                }
                hex.append(Integer.toHexString(value));
            }
            return hex.toString();
        } catch (Exception e) {
            throw new IllegalStateException("MD5 unavailable", e);
        }
    }
}
