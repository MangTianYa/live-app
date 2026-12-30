package cn.chinesetv.app;

import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

final class AppUpdater {
    private static final int CONNECT_TIMEOUT_MS = 8000;
    private static final int READ_TIMEOUT_MS = 15000;
    private static final int DOWNLOAD_READ_TIMEOUT_MS = 25000;
    private static final int MAX_REDIRECTS = 5;

    private static final String REPO = "MangTianYa/live-app";
    private static final String LATEST_API_URL =
            "https://api.github.com/repos/" + REPO + "/releases/latest";
    private static final String[] GRADLE_FALLBACK_URLS = new String[] {
            "https://gh-proxy.com/https://raw.githubusercontent.com/" + REPO + "/main/app/build.gradle",
            "https://hk.gh-proxy.org/https://raw.githubusercontent.com/" + REPO + "/main/app/build.gradle",
            "https://gh-proxy.org/https://raw.githubusercontent.com/" + REPO + "/main/app/build.gradle",
            "https://cdn.jsdelivr.net/gh/" + REPO + "@main/app/build.gradle"
    };
    private static final String[] DOWNLOAD_PROXIES = new String[] {
            "https://gh-proxy.com/",
            "https://hk.gh-proxy.org/",
            "https://gh-proxy.org/",
            ""
    };
    private static final Pattern VERSION_NAME_PATTERN =
            Pattern.compile("versionName\\s+['\"]([^'\"]+)['\"]");

    static final class ReleaseInfo {
        final String versionName;
        final String tagName;
        final String releaseNotes;
        final String apkUrl;
        final String releasePageUrl;
        final long apkSizeBytes;
        final boolean hasUpdate;

        ReleaseInfo(String versionName, String tagName, String releaseNotes,
                    String apkUrl, String releasePageUrl, long apkSizeBytes, boolean hasUpdate) {
            this.versionName = versionName;
            this.tagName = tagName;
            this.releaseNotes = releaseNotes;
            this.apkUrl = apkUrl;
            this.releasePageUrl = releasePageUrl;
            this.apkSizeBytes = apkSizeBytes;
            this.hasUpdate = hasUpdate;
        }

        String preferredBrowserDownloadUrl() {
            if (apkUrl != null && apkUrl.startsWith("https://github.com/")) {
                return DOWNLOAD_PROXIES[0] + apkUrl;
            }
            return apkUrl != null && apkUrl.length() > 0 ? apkUrl : releasePageUrl;
        }
    }

    interface DownloadProgressListener {
        void onProgress(int percent, long downloadedBytes, long totalBytes);
    }

    private AppUpdater() {
    }

    static String getCurrentVersionName(Context context) {
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            if (info != null && info.versionName != null && info.versionName.length() > 0) {
                return info.versionName;
            }
        } catch (Exception ignored) {
            // Fall through to default version.
        }
        return "1.0.0";
    }

    static int getCurrentVersionCode(Context context) {
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            if (info != null) {
                return info.versionCode;
            }
        } catch (Exception ignored) {
            // Fall through.
        }
        return 1;
    }

    static ReleaseInfo checkForUpdate(String currentVersionName) throws IOException {
        IOException apiError = null;
        try {
            return fetchFromGitHubApi(currentVersionName);
        } catch (IOException e) {
            apiError = e;
        }

        for (String fallbackUrl : GRADLE_FALLBACK_URLS) {
            try {
                ReleaseInfo info = fetchFromBuildGradle(fallbackUrl, currentVersionName);
                if (info != null) {
                    return info;
                }
            } catch (Exception ignored) {
                // Try next mainland mirror.
            }
        }
        throw apiError != null ? apiError : new IOException("Unable to check latest version");
    }

    private static ReleaseInfo fetchFromGitHubApi(String currentVersionName) throws IOException {
        HttpURLConnection connection = openFollowingRedirects(LATEST_API_URL, READ_TIMEOUT_MS);
        try {
            String jsonText = readUtf8(connection.getInputStream());
            JSONObject root = new JSONObject(jsonText);
            String tagName = root.optString("tag_name", "").trim();
            if (tagName.length() == 0) {
                throw new IOException("Missing tag_name in release API response");
            }
            String latestVersion = stripVersionPrefix(tagName);
            String body = summarizeReleaseNotes(root.optString("body", ""));
            String htmlUrl = root.optString(
                    "html_url",
                    "https://github.com/" + REPO + "/releases/tag/" + tagName);

            String apkUrl = "";
            long apkSize = 0L;
            JSONArray assets = root.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject asset = assets.optJSONObject(i);
                    if (asset == null) {
                        continue;
                    }
                    String name = asset.optString("name", "");
                    if (name.toLowerCase(Locale.US).endsWith(".apk")) {
                        apkUrl = asset.optString("browser_download_url", "");
                        apkSize = asset.optLong("size", 0L);
                        break;
                    }
                }
            }
            if (apkUrl.length() == 0) {
                apkUrl = "https://github.com/" + REPO + "/releases/download/" + tagName
                        + "/ChineseTV-" + tagName + ".apk";
            }

            boolean hasUpdate = compareVersions(latestVersion, currentVersionName) > 0;
            return new ReleaseInfo(latestVersion, tagName, body, apkUrl, htmlUrl, apkSize, hasUpdate);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Release API parse error: " + e.getMessage());
        } finally {
            connection.disconnect();
        }
    }

    private static ReleaseInfo fetchFromBuildGradle(String url, String currentVersionName)
            throws IOException {
        HttpURLConnection connection = openFollowingRedirects(url, READ_TIMEOUT_MS);
        try {
            String text = readUtf8(connection.getInputStream());
            Matcher matcher = VERSION_NAME_PATTERN.matcher(text);
            if (!matcher.find()) {
                return null;
            }
            String latestVersion = stripVersionPrefix(matcher.group(1).trim());
            String tagName = "v" + latestVersion;
            String apkUrl = "https://github.com/" + REPO + "/releases/download/" + tagName
                    + "/ChineseTV-" + tagName + ".apk";
            String pageUrl = "https://github.com/" + REPO + "/releases/tag/" + tagName;
            boolean hasUpdate = compareVersions(latestVersion, currentVersionName) > 0;
            return new ReleaseInfo(
                    latestVersion,
                    tagName,
                    "检测到新版本 " + tagName + "，包含最新直播源与稳定性优化。",
                    apkUrl,
                    pageUrl,
                    0L,
                    hasUpdate);
        } finally {
            connection.disconnect();
        }
    }

    static File downloadApk(Context context, ReleaseInfo info, DownloadProgressListener listener)
            throws IOException {
        if (info == null || info.apkUrl == null || info.apkUrl.length() == 0) {
            throw new IOException("Missing APK download URL");
        }
        File targetFile = ApkFileProvider.getUpdateApkFile(context);
        File parentDir = targetFile.getParentFile();
        if (parentDir != null && !parentDir.exists()) {
            parentDir.mkdirs();
        }
        File tempFile = new File(parentDir, ApkFileProvider.UPDATE_FILE_NAME + ".tmp");

        IOException lastError = null;
        for (String prefix : DOWNLOAD_PROXIES) {
            String candidateUrl = prefix.length() > 0 && info.apkUrl.startsWith("https://github.com/")
                    ? prefix + info.apkUrl
                    : info.apkUrl;
            try {
                downloadToFile(candidateUrl, tempFile, info.apkSizeBytes, listener);
                if (!isValidApkFile(context, tempFile, info.apkSizeBytes)) {
                    tempFile.delete();
                    throw new IOException("Downloaded file is not a valid APK");
                }
                if (targetFile.exists()) {
                    targetFile.delete();
                }
                if (!tempFile.renameTo(targetFile)) {
                    throw new IOException("Failed to finalize downloaded APK");
                }
                ensureReadableForLegacyInstaller(targetFile);
                return targetFile;
            } catch (IOException e) {
                lastError = e;
                tempFile.delete();
                if (prefix.length() == 0 || !info.apkUrl.startsWith("https://github.com/")) {
                    break;
                }
            }
        }
        throw lastError != null ? lastError : new IOException("APK download failed");
    }

    private static void downloadToFile(String url, File outputFile, long expectedSize,
                                       DownloadProgressListener listener) throws IOException {
        HttpURLConnection connection = openFollowingRedirects(url, DOWNLOAD_READ_TIMEOUT_MS);
        InputStream input = null;
        FileOutputStream output = null;
        try {
            long contentLength = connection.getContentLength();
            long total = contentLength > 0 ? contentLength : expectedSize;
            input = connection.getInputStream();
            output = new FileOutputStream(outputFile);
            byte[] buffer = new byte[8192];
            long downloaded = 0L;
            int lastPercent = -1;
            int count;
            while ((count = input.read(buffer)) != -1) {
                output.write(buffer, 0, count);
                downloaded += count;
                if (listener != null) {
                    int percent = total > 0 ? (int) Math.min(100L, (downloaded * 100L) / total) : -1;
                    if (percent != lastPercent || total <= 0) {
                        lastPercent = percent;
                        listener.onProgress(percent, downloaded, total);
                    }
                }
            }
            output.flush();
            if (contentLength > 0 && downloaded != contentLength) {
                throw new IOException("Incomplete APK download: " + downloaded + "/" + contentLength);
            }
            if (expectedSize > 0 && downloaded < expectedSize) {
                throw new IOException("Truncated APK download: " + downloaded + "/" + expectedSize);
            }
        } finally {
            if (output != null) {
                try {
                    output.close();
                } catch (IOException ignored) {
                }
            }
            if (input != null) {
                try {
                    input.close();
                } catch (IOException ignored) {
                }
            }
            connection.disconnect();
        }
    }

    private static boolean isValidApkFile(Context context, File file, long expectedSize) {
        if (file == null || !file.exists() || file.length() < 4096L) {
            return false;
        }
        if (expectedSize > 0 && file.length() != expectedSize) {
            return false;
        }
        ZipFile zipFile = null;
        try {
            zipFile = new ZipFile(file);
            if (zipFile.getEntry("AndroidManifest.xml") == null
                    || zipFile.getEntry("classes.dex") == null) {
                return false;
            }
        } catch (IOException e) {
            return false;
        } finally {
            if (zipFile != null) {
                try {
                    zipFile.close();
                } catch (IOException ignored) {
                }
            }
        }
        if (context != null) {
            try {
                PackageInfo archiveInfo = context.getPackageManager()
                        .getPackageArchiveInfo(file.getAbsolutePath(), 0);
                if (archiveInfo == null
                        || !context.getPackageName().equals(archiveInfo.packageName)) {
                    return false;
                }
            } catch (Exception ignored) {
                return false;
            }
        }
        return true;
    }

    private static void ensureReadableForLegacyInstaller(File apkFile) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N || apkFile == null) {
            return;
        }
        try {
            File parent = apkFile.getParentFile();
            if (parent != null) {
                File grandParent = parent.getParentFile();
                if (grandParent != null) {
                    grandParent.setExecutable(true, false);
                }
                parent.setExecutable(true, false);
                parent.setReadable(true, false);
            }
            apkFile.setReadable(true, false);
            try {
                Process process = Runtime.getRuntime().exec(
                        new String[] { "chmod", "644", apkFile.getAbsolutePath() });
                process.waitFor();
            } catch (Exception ignored) {
                // File.setReadable already attempted.
            }
        } catch (Exception ignored) {
            // Best-effort permission setup for Android 4.0-6.0 file:// installer URIs.
        }
    }

    static boolean canInstallPackages(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return true;
        }
        try {
            return context.getPackageManager().canRequestPackageInstalls();
        } catch (Exception ignored) {
            return true;
        }
    }

    static Intent buildUnknownAppSourcesIntent(Context context) {
        return new Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + context.getPackageName()));
    }

    static void cleanupApkFiles(Context context) {
        cleanupApkFiles(context, 0L);
    }

    static void cleanupStaleApkFiles(Context context) {
        // Avoid deleting a freshly downloaded APK if MainActivity recreates while installer is open.
        cleanupApkFiles(context, 10L * 60L * 1000L);
    }

    private static void cleanupApkFiles(Context context, long minAgeMs) {
        if (context == null) {
            return;
        }
        cleanupDirApkFiles(context.getExternalCacheDir(), minAgeMs);
        cleanupDirApkFiles(context.getCacheDir(), minAgeMs);
    }

    private static void cleanupDirApkFiles(File dir, long minAgeMs) {
        if (dir == null) {
            return;
        }
        try {
            long now = System.currentTimeMillis();
            File targetFile = new File(dir, ApkFileProvider.UPDATE_FILE_NAME);
            if (targetFile.exists()
                    && (minAgeMs <= 0L || now - targetFile.lastModified() >= minAgeMs)) {
                targetFile.delete();
            }
            File tempFile = new File(dir, ApkFileProvider.UPDATE_FILE_NAME + ".tmp");
            if (tempFile.exists()
                    && (minAgeMs <= 0L || now - tempFile.lastModified() >= minAgeMs)) {
                tempFile.delete();
            }
        } catch (Exception ignored) {
            // Best-effort cache cleanup.
        }
    }

    static Intent buildInstallIntent(Context context, File apkFile) {
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            Uri apkUri = ApkFileProvider.getUpdateApkUri();
            intent.setDataAndType(apkUri, "application/vnd.android.package-archive");
            intent.setClipData(ClipData.newRawUri("", apkUri));
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            grantInstallUriPermissions(context, intent, apkUri);
        } else {
            ensureReadableForLegacyInstaller(apkFile);
            intent.setDataAndType(Uri.fromFile(apkFile), "application/vnd.android.package-archive");
        }
        return intent;
    }

    private static void grantInstallUriPermissions(Context context, Intent intent, Uri apkUri) {
        try {
            List<ResolveInfo> resolved = context.getPackageManager()
                    .queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY);
            if (resolved != null) {
                for (ResolveInfo info : resolved) {
                    if (info != null && info.activityInfo != null
                            && info.activityInfo.packageName != null) {
                        context.grantUriPermission(
                                info.activityInfo.packageName,
                                apkUri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    }
                }
            }
        } catch (Exception ignored) {
            // FLAG_GRANT_READ_URI_PERMISSION + ClipData still apply.
        }
    }

    static int compareVersions(String left, String right) {
        String[] a = stripVersionPrefix(left).split("\\.");
        String[] b = stripVersionPrefix(right).split("\\.");
        int max = Math.max(a.length, b.length);
        for (int i = 0; i < max; i++) {
            int av = i < a.length ? parseLeadingInt(a[i]) : 0;
            int bv = i < b.length ? parseLeadingInt(b[i]) : 0;
            if (av != bv) {
                return av < bv ? -1 : 1;
            }
        }
        return 0;
    }

    private static String stripVersionPrefix(String version) {
        if (version == null) {
            return "0";
        }
        String trimmed = version.trim();
        if (trimmed.startsWith("v") || trimmed.startsWith("V")) {
            return trimmed.substring(1);
        }
        return trimmed;
    }

    private static int parseLeadingInt(String segment) {
        int value = 0;
        for (int i = 0; i < segment.length(); i++) {
            char ch = segment.charAt(i);
            if (ch >= '0' && ch <= '9') {
                value = value * 10 + (ch - '0');
            } else {
                break;
            }
        }
        return value;
    }

    private static String summarizeReleaseNotes(String rawBody) {
        if (rawBody == null || rawBody.trim().length() == 0) {
            return "包含最新直播源维护与体验优化。";
        }
        String[] lines = rawBody.replace("\r", "").split("\n");
        StringBuilder out = new StringBuilder();
        int count = 0;
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.length() == 0
                    || trimmed.startsWith("|")
                    || trimmed.startsWith("---")
                    || trimmed.startsWith("完整代码对比")) {
                continue;
            }
            if (trimmed.startsWith("### 构建与安装包信息") || trimmed.startsWith("### 文件变更统计")) {
                break;
            }
            String cleaned = trimmed
                    .replace("### ", "")
                    .replace("## ", "")
                    .replace("**", "")
                    .replace("`", "");
            if (out.length() > 0) {
                out.append('\n');
            }
            out.append(cleaned);
            count++;
            if (count >= 12) {
                break;
            }
        }
        return out.length() > 0 ? out.toString() : "包含最新直播源维护与体验优化。";
    }

    private static HttpURLConnection openFollowingRedirects(String initialUrl, int readTimeoutMs)
            throws IOException {
        String currentUrl = initialUrl;
        for (int redirect = 0; redirect <= MAX_REDIRECTS; redirect++) {
            HttpURLConnection connection = (HttpURLConnection) new URL(currentUrl).openConnection();
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(readTimeoutMs);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("User-Agent", "ChineseTV-Updater/1.0");
            connection.setRequestProperty("Accept", "application/vnd.github+json, */*");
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
}
