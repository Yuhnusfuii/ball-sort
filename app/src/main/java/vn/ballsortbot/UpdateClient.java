package vn.ballsortbot;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Arrays;

final class UpdateClient {
    static final String APK_NAME = "BallSortBot.apk";
    private static final String REPOSITORY = "Yuhnusfuii/ball-sort";
    private static final long MAX_APK_SIZE = 25L * 1024 * 1024;

    record Release(String version, URL download, long size, byte[] digest) {}

    static Release check(Context context) throws Exception {
        URL endpoint = new URL("https://api.github.com/repos/" + REPOSITORY + "/releases/latest");
        HttpURLConnection connection = connect(endpoint);
        try {
            connection.setRequestProperty("Accept", "application/vnd.github+json");
            int status = connection.getResponseCode();
            if (status == HttpURLConnection.HTTP_NOT_FOUND) return null;
            if (status != HttpURLConnection.HTTP_OK) throw new IOException("GitHub HTTP " + status);
            byte[] bytes;
            try (InputStream input = connection.getInputStream()) {
                ByteArrayOutputStream metadata = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (metadata.size() + count > 256 * 1024) throw new IOException("Release metadata too large");
                    metadata.write(buffer, 0, count);
                }
                bytes = metadata.toByteArray();
            }
            JSONObject release = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
            String tag = release.getString("tag_name");
            if (!tag.matches("v[0-9]{1,6}\\.[0-9]{1,6}(\\.[0-9]{1,6})?")) {
                throw new IOException("Invalid release tag");
            }
            String version = tag.substring(1);
            if (compareVersions(version, installed(context).versionName) <= 0) return null;

            JSONArray assets = release.getJSONArray("assets");
            String expectedUrl = "https://github.com/" + REPOSITORY + "/releases/download/" + tag + "/" + APK_NAME;
            for (int i = 0; i < assets.length(); i++) {
                JSONObject asset = assets.getJSONObject(i);
                if (!APK_NAME.equals(asset.optString("name")) || !"uploaded".equals(asset.optString("state"))) continue;
                long size = asset.getLong("size");
                String digest = asset.optString("digest");
                if (size <= 0 || size > MAX_APK_SIZE || !digest.matches("sha256:[0-9a-f]{64}")
                        || !expectedUrl.equals(asset.optString("browser_download_url"))) {
                    throw new IOException("Invalid release asset");
                }
                return new Release(version, new URL(expectedUrl), size, parseDigest(digest.substring(7)));
            }
            throw new IOException("Release APK not available");
        } finally {
            connection.disconnect();
        }
    }

    static void download(Context context, Release release) throws Exception {
        File temporary = File.createTempFile("ballsort-update-", ".apk", context.getCacheDir());
        try {
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            HttpURLConnection connection = openAsset(release.download);
            try (InputStream input = connection.getInputStream(); FileOutputStream output = new FileOutputStream(temporary)) {
                byte[] buffer = new byte[8192];
                long size = 0;
                int count;
                while ((count = input.read(buffer)) != -1) {
                    size += count;
                    if (size > release.size) throw new IOException("APK size exceeds metadata");
                    hash.update(buffer, 0, count);
                    output.write(buffer, 0, count);
                }
                if (size != release.size || !MessageDigest.isEqual(hash.digest(), release.digest)) {
                    throw new IOException("APK integrity check failed");
                }
            } finally {
                connection.disconnect();
            }
            PackageInfo current = installed(context);
            PackageInfo candidate = context.getPackageManager().getPackageArchiveInfo(
                    temporary.getPath(), PackageManager.GET_SIGNING_CERTIFICATES);
            if (candidate == null || !context.getPackageName().equals(candidate.packageName)
                    || candidate.getLongVersionCode() <= current.getLongVersionCode()
                    || compareVersions(candidate.versionName, release.version) != 0
                    || candidate.signingInfo == null || current.signingInfo == null) {
                throw new IOException("APK does not match installed app");
            }
            Signature[] candidateSigners = candidate.signingInfo.getApkContentsSigners();
            Signature[] currentSigners = current.signingInfo.getApkContentsSigners();
            if (candidateSigners == null || candidateSigners.length != 1 || !Arrays.equals(candidateSigners, currentSigners)) {
                throw new IOException("APK signing certificate mismatch");
            }
            Files.move(temporary.toPath(), new File(context.getCacheDir(), APK_NAME).toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary.toPath());
        }
    }

    private static PackageInfo installed(Context context) throws PackageManager.NameNotFoundException {
        return context.getPackageManager().getPackageInfo(context.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
    }

    private static HttpURLConnection openAsset(URL url) throws IOException {
        for (int i = 0; i < 5; i++) {
            String host = url.getHost();
            if (!"https".equals(url.getProtocol()) || !(host.equals("github.com")
                    || host.equals("release-assets.githubusercontent.com") || host.equals("objects.githubusercontent.com"))) {
                throw new IOException("Unexpected download host");
            }
            HttpURLConnection connection = connect(url);
            try {
                int status = connection.getResponseCode();
                if (status == HttpURLConnection.HTTP_OK) return connection;
                if (status < 300 || status >= 400) throw new IOException("Download HTTP " + status);
                String location = connection.getHeaderField("Location");
                if (location == null) throw new IOException("Missing download redirect");
                url = new URL(url, location);
            } catch (IOException error) {
                connection.disconnect();
                throw error;
            }
            connection.disconnect();
        }
        throw new IOException("Too many download redirects");
    }

    private static HttpURLConnection connect(URL url) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(10_000);
        connection.setReadTimeout(15_000);
        connection.setRequestProperty("User-Agent", "BallSortBot");
        return connection;
    }

    private static byte[] parseDigest(String hex) {
        byte[] bytes = new byte[32];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
        }
        return bytes;
    }

    static int compareVersions(String left, String right) {
        String[] a = left.split("\\."), b = right.split("\\.");
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            int first = i < a.length ? Integer.parseInt(a[i]) : 0;
            int second = i < b.length ? Integer.parseInt(b[i]) : 0;
            if (first != second) return Integer.compare(first, second);
        }
        return 0;
    }
}
