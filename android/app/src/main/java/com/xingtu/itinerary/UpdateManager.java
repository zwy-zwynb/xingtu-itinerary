package com.xingtu.itinerary;

import android.app.DownloadManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.provider.Settings;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public final class UpdateManager {
    private static final String TAG = "XingtuUpdate";
    private static final String PREFS = "xingtu_update";
    private static final String PENDING_INSTALL_KEY = "pending_install_path";
    private static final String PENDING_INSTALL_VERSION_KEY = "pending_install_version";
    private static final String API_URL = "https://api.github.com/repos/";

    // 国内可直连的 GitHub 代理前缀，用于更新检查和安装包下载加速。
    // 下载时会同时向多个线路发起请求，最先通过 SHA256 校验的线路胜出。
    private static final String[] API_MIRRORS = new String[]{
            "https://gh-proxy.cn/",
            "https://gh-proxy.org/"
    };
    private static final String[] DOWNLOAD_MIRRORS = new String[]{
            "https://gh-proxy.cn/",
            "https://ghproxy.imciel.com/",
            "https://gh-proxy.org/",
            "https://ghproxy.net/"
    };
    private static final int CHECK_TIMEOUT_MS = 9000;
    private static final int DOWNLOAD_TIMEOUT_MS = 20000;
    private static final int MAX_APK_BYTES = 30 * 1024 * 1024;
    private static final int CONNECT_TIMEOUT_MS = 5000;
    private static final int READ_TIMEOUT_MS = 6000;

    private static final AtomicBoolean downloadRunning = new AtomicBoolean(false);

    private UpdateManager() {
    }

    public static String checkForUpdates(final Context context, String repository, final String currentVersion) {
        final JSONObject result = new JSONObject();
        if (repository == null || !repository.matches("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) {
            return error("请先填写 GitHub 仓库，格式：用户名/仓库名");
        }

        final String apiPath = API_URL + repository + "/releases/latest";
        final List<String> sources = new ArrayList<>();
        sources.add(apiPath);
        for (String mirror : API_MIRRORS) {
            sources.add(mirror + apiPath);
        }

        ExecutorService executor = Executors.newFixedThreadPool(sources.size(), daemonThreadFactory("xingtu-check"));
        CompletionService<CheckOutcome> completion = new ExecutorCompletionService<>(executor);
        List<Future<CheckOutcome>> futures = new ArrayList<>();
        for (final String source : sources) {
            futures.add(completion.submit(new Callable<CheckOutcome>() {
                @Override
                public CheckOutcome call() {
                    return fetchRelease(source);
                }
            }));
        }

        CheckOutcome winner = null;
        CheckOutcome lastFailure = null;
        boolean sawNotFound = false;
        boolean sawForbidden = false;
        boolean sawNoAsset = false;
        int finished = 0;
        long deadline = SystemClock.uptimeMillis() + CHECK_TIMEOUT_MS;
        try {
            while (finished < sources.size()) {
                long remaining = deadline - SystemClock.uptimeMillis();
                if (remaining <= 0) break;
                Future<CheckOutcome> future = completion.poll(remaining, TimeUnit.MILLISECONDS);
                if (future == null) break;
                finished++;
                CheckOutcome outcome;
                try {
                    outcome = future.get();
                } catch (Exception exception) {
                    continue;
                }
                if (outcome == null) continue;
                if (outcome.release != null) {
                    winner = outcome;
                    break;
                }
                if (outcome.notFound) sawNotFound = true;
                if (outcome.forbidden) sawForbidden = true;
                if (outcome.noAsset) sawNoAsset = true;
                lastFailure = outcome;
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        } finally {
            for (Future<CheckOutcome> future : futures) future.cancel(true);
            executor.shutdownNow();
        }

        if (winner == null) {
            if (sawNotFound) return error("未找到仓库或发布版本，请确认仓库是公开仓库");
            if (sawForbidden) return error("GitHub 暂时限制了访问，请稍后再试");
            if (sawNoAsset) return error("最新版本还没有上传 APK 文件");
            if (lastFailure != null && lastFailure.message != null) return error(lastFailure.message);
            return error("无法连接更新服务器，请检查网络后重试");
        }

        try {
            JSONObject release = winner.release;
            String version = cleanVersion(release.optString("tag_name", ""));
            if (version.isEmpty()) return error("最新版本没有有效的版本号");
            Log.i(TAG, "check winner=" + winner.sourceUrl + " version=" + version
                    + " costMs=" + (SystemClock.uptimeMillis() - (deadline - CHECK_TIMEOUT_MS)));

            if (compareVersions(version, currentVersion) <= 0) {
                result.put("status", "current");
                result.put("version", currentVersion);
                return result.toString();
            }

            String notes = release.optString("body", "").trim();
            if (notes.isEmpty()) notes = release.optString("name", "修复问题并提升稳定性");
            result.put("status", "update");
            result.put("version", version);
            result.put("notes", notes);
            result.put("url", release.optString("_download_url", ""));
            result.put("size", release.optLong("_size", 0));
            result.put("sha256", release.optString("_sha256", ""));
            result.put("publishedAt", release.optString("published_at", ""));
            return result.toString();
        } catch (Exception exception) {
            return error("检查更新失败，请稍后再试");
        }
    }

    private static CheckOutcome fetchRelease(String sourceUrl) {
        HttpURLConnection connection = null;
        try {
            URL url = new URL(sourceUrl);
            connection = (HttpURLConnection) url.openConnection();
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setRequestProperty("Accept", "application/vnd.github+json");
            connection.setRequestProperty("User-Agent", "Xingtu-Android-Updater");

            int code = connection.getResponseCode();
            if (code == HttpURLConnection.HTTP_NOT_FOUND) {
                return CheckOutcome.failure(sourceUrl, "未找到仓库或发布版本，请确认仓库是公开仓库", true, false, false);
            }
            if (code == HttpURLConnection.HTTP_FORBIDDEN) {
                return CheckOutcome.failure(sourceUrl, "GitHub 暂时限制了访问，请稍后再试", false, true, false);
            }
            if (code != HttpURLConnection.HTTP_OK) {
                return CheckOutcome.failure(sourceUrl, "检查更新失败，请稍后再试", false, false, false);
            }

            JSONObject release = new JSONObject(readResponse(connection));
            JSONArray assets = release.optJSONArray("assets");
            JSONObject apk = null;
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject asset = assets.optJSONObject(i);
                    if (asset != null && asset.optString("name", "").toLowerCase(Locale.ROOT).endsWith(".apk")) {
                        apk = asset;
                        break;
                    }
                }
            }
            if (apk == null) {
                return CheckOutcome.failure(sourceUrl, "最新版本还没有上传 APK 文件", false, false, true);
            }

            release.put("_download_url", apk.optString("browser_download_url", ""));
            release.put("_size", apk.optLong("size", 0));
            release.put("_sha256", normalizeSha256(apk.optString("digest", "")));
            return CheckOutcome.success(sourceUrl, release);
        } catch (Exception exception) {
            return CheckOutcome.failure(sourceUrl, "无法连接更新服务器，请检查网络后重试", false, false, false);
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    public static String downloadUpdate(final Context context, String url, final String version, String sha256) {
        JSONObject result = new JSONObject();
        try {
            if (url == null || !url.startsWith("https://")) {
                return error("更新地址无效");
            }
            if (!downloadRunning.compareAndSet(false, true)) {
                return error("更新正在下载中，请稍候");
            }
            final Context appContext = context.getApplicationContext();
            appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .remove(PENDING_INSTALL_KEY)
                    .remove(PENDING_INSTALL_VERSION_KEY)
                    .apply();
            File directory = appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            if (directory == null) {
                downloadRunning.set(false);
                return error("无法创建下载目录");
            }
            if (!directory.exists() && !directory.mkdirs()) {
                downloadRunning.set(false);
                return error("无法创建下载目录");
            }

            final String safeVersion = version.replaceAll("[^A-Za-z0-9._-]", "_");
            final String filename = "xingtu-" + safeVersion + ".apk";
            final File target = new File(directory, filename);
            cleanupParts(directory, filename);
            final List<String> candidates = buildDownloadCandidates(url);
            final String expectedSha = normalizeSha256(sha256);
            final String expectedVersion = version;

            startDownloadRace(appContext, candidates, expectedVersion, filename, expectedSha, target);

            result.put("status", "downloading");
            result.put("sources", candidates.size());
            return result.toString();
        } catch (Exception exception) {
            downloadRunning.set(false);
            return error("无法开始下载，请稍后再试");
        }
    }

    private static List<String> buildDownloadCandidates(String officialUrl) {
        List<String> candidates = new ArrayList<>();
        if (officialUrl.startsWith("https://github.com/")) {
            for (String mirror : DOWNLOAD_MIRRORS) {
                candidates.add(mirror + officialUrl);
            }
        }
        candidates.add(officialUrl);
        return candidates;
    }

    private static void startDownloadRace(final Context context, final List<String> candidates, final String version,
                                          final String filename, final String expectedSha, final File target) {
        final Handler mainHandler = new Handler(Looper.getMainLooper());
        final long startedAt = SystemClock.uptimeMillis();
        new Thread(new Runnable() {
            @Override
            public void run() {
                ExecutorService executor = Executors.newFixedThreadPool(candidates.size(), daemonThreadFactory("xingtu-download"));
                CompletionService<DownloadOutcome> completion = new ExecutorCompletionService<>(executor);
                List<Future<DownloadOutcome>> futures = new ArrayList<>();
                for (int i = 0; i < candidates.size(); i++) {
                    final String candidate = candidates.get(i);
                    final File tempFile = new File(target.getParentFile(), filename + ".part" + i);
                    futures.add(completion.submit(new Callable<DownloadOutcome>() {
                        @Override
                        public DownloadOutcome call() {
                            return downloadCandidate(context, candidate, tempFile, expectedSha, version);
                        }
                    }));
                }

                DownloadOutcome winner = null;
                String lastError = "更新下载失败，请检查网络后重试";
                int finished = 0;
                long deadline = startedAt + DOWNLOAD_TIMEOUT_MS;
                try {
                    while (finished < candidates.size()) {
                        long remaining = deadline - SystemClock.uptimeMillis();
                        if (remaining <= 0) break;
                        Future<DownloadOutcome> future = completion.poll(remaining, TimeUnit.MILLISECONDS);
                        if (future == null) break;
                        finished++;
                        DownloadOutcome outcome = null;
                        try {
                            outcome = future.get();
                        } catch (Exception ignored) {
                        }
                        if (outcome != null && outcome.success) {
                            winner = outcome;
                            break;
                        }
                        if (outcome != null && outcome.message != null) {
                            lastError = outcome.message;
                        }
                    }
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                } finally {
                    for (Future<DownloadOutcome> future : futures) future.cancel(true);
                    executor.shutdownNow();
                }

                if (winner == null) {
                    cleanupParts(target.getParentFile(), filename);
                    if (target.exists()) target.delete();
                    downloadRunning.set(false);
                    Log.w(TAG, "download failed from " + candidates.size() + " sources; last=" + lastError);
                    notifyDownloadFailed(context, version, lastError, mainHandler);
                    return;
                }

                File winnerTemp = winner.tempFile;
                if (target.exists()) target.delete();
                boolean moved = winnerTemp.renameTo(target);
                if (!moved) {
                    try {
                        copyFile(winnerTemp, target);
                        winnerTemp.delete();
                        moved = target.exists();
                    } catch (Exception exception) {
                        moved = false;
                    }
                }
                cleanupParts(target.getParentFile(), filename);
                if (!moved) {
                    if (target.exists()) target.delete();
                    downloadRunning.set(false);
                    notifyDownloadFailed(context, version, "无法保存更新文件，请重试", mainHandler);
                    return;
                }

                String verifyError = verifyApkFile(context, target, expectedSha, version);
                if (verifyError != null) {
                    target.delete();
                    downloadRunning.set(false);
                    notifyDownloadFailed(context, version, verifyError, mainHandler);
                    return;
                }

                downloadRunning.set(false);
                Log.i(TAG, "download winner=" + winner.sourceUrl + " bytes=" + target.length()
                        + " costMs=" + (SystemClock.uptimeMillis() - startedAt));
                notifyDownloadSuccess(context, version, target, mainHandler);
            }
        }, "xingtu-download-race").start();
    }

    private static DownloadOutcome downloadCandidate(Context context, String sourceUrl, File tempFile,
                                                     String expectedSha, String version) {
        HttpURLConnection connection = null;
        InputStream input = null;
        OutputStream output = null;
        try {
            String currentUrl = sourceUrl;
            URL url = null;
            for (int hop = 0; hop < 6; hop++) {
                if (Thread.currentThread().isInterrupted()) return DownloadOutcome.failure(sourceUrl, "已取消");
                url = new URL(currentUrl);
                if (!"https".equalsIgnoreCase(url.getProtocol())) {
                    return DownloadOutcome.failure(sourceUrl, "不安全的下载地址");
                }
                HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
                conn.setReadTimeout(READ_TIMEOUT_MS);
                conn.setRequestProperty("User-Agent", "Xingtu-Android-Updater");
                conn.setRequestProperty("Accept", "application/vnd.android.package-archive, */*");
                conn.setRequestProperty("Accept-Encoding", "identity");
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String location = conn.getHeaderField("Location");
                    conn.disconnect();
                    if (location == null || location.isEmpty()) {
                        return DownloadOutcome.failure(sourceUrl, "下载跳转无效");
                    }
                    if (location.startsWith("/")) {
                        location = url.getProtocol() + "://" + url.getHost()
                                + (url.getPort() != -1 ? ":" + url.getPort() : "") + location;
                    }
                    currentUrl = location;
                    continue;
                }
                if (code != HttpURLConnection.HTTP_OK) {
                    conn.disconnect();
                    return DownloadOutcome.failure(sourceUrl, "HTTP " + code);
                }
                connection = conn;
                input = new BufferedInputStream(conn.getInputStream());
                break;
            }
            if (connection == null || input == null) {
                return DownloadOutcome.failure(sourceUrl, "下载跳转过多");
            }

            MessageDigest digest = null;
            if (expectedSha != null && expectedSha.length() == 64) {
                digest = MessageDigest.getInstance("SHA-256");
            }
            if (tempFile.exists()) tempFile.delete();
            output = new FileOutputStream(tempFile);
            byte[] buffer = new byte[16384];
            int read;
            long total = 0;
            while ((read = input.read(buffer)) != -1) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new IOException("已取消");
                }
                total += read;
                if (total > MAX_APK_BYTES) {
                    throw new IOException("更新文件过大");
                }
                output.write(buffer, 0, read);
                if (digest != null) digest.update(buffer, 0, read);
            }
            output.flush();
            closeQuietly(output);
            output = null;
            closeQuietly(input);
            input = null;

            if (total < 10240) {
                tempFile.delete();
                return DownloadOutcome.failure(sourceUrl, "下载文件不完整");
            }
            if (digest != null) {
                String actualSha = toHex(digest.digest());
                if (!actualSha.equalsIgnoreCase(expectedSha)) {
                    tempFile.delete();
                    Log.w(TAG, "sha256 mismatch from " + sourceUrl + " bytes=" + total + " actual=" + actualSha);
                    return DownloadOutcome.failure(sourceUrl, "更新包校验失败");
                }
            } else {
                String apkError = validateApkMetadata(context, tempFile, version);
                if (apkError != null) {
                    tempFile.delete();
                    Log.w(TAG, "apk invalid from " + sourceUrl + ": " + apkError);
                    return DownloadOutcome.failure(sourceUrl, apkError);
                }
            }
            return DownloadOutcome.success(sourceUrl, tempFile);
        } catch (Exception exception) {
            if (tempFile.exists()) tempFile.delete();
            String message = exception.getMessage();
            if (message == null || message.isEmpty()) message = "网络异常";
            return DownloadOutcome.failure(sourceUrl, message);
        } finally {
            closeQuietly(output);
            closeQuietly(input);
            if (connection != null) connection.disconnect();
        }
    }

    private static String verifyApkFile(Context context, File file, String expectedSha, String version) {
        if (file == null || !file.exists() || file.length() < 10240) {
            return "更新文件不完整，请重试";
        }
        if (expectedSha != null && expectedSha.length() == 64) {
            InputStream input = null;
            try {
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                input = new FileInputStream(file);
                byte[] buffer = new byte[16384];
                int read;
                while ((read = input.read(buffer)) != -1) digest.update(buffer, 0, read);
                String actual = toHex(digest.digest());
                if (!actual.equalsIgnoreCase(expectedSha)) {
                    Log.w(TAG, "final sha256 mismatch actual=" + actual + " expected=" + expectedSha);
                    return "更新包校验失败，已阻止安装";
                }
                return validateApkMetadata(context, file, version);
            } catch (Exception exception) {
                return "更新包校验失败，请重试";
            } finally {
                closeQuietly(input);
            }
        }
        return validateApkMetadata(context, file, version);
    }

    @SuppressWarnings("deprecation")
    private static String validateApkMetadata(Context context, File file, String version) {
        try {
            PackageManager packageManager = context.getPackageManager();
            int flags = Build.VERSION.SDK_INT >= 28
                    ? PackageManager.GET_SIGNING_CERTIFICATES
                    : PackageManager.GET_SIGNATURES;
            PackageInfo info = packageManager.getPackageArchiveInfo(file.getAbsolutePath(), flags);
            if (info == null) return "更新包格式无效";
            if (!context.getPackageName().equals(info.packageName)) return "更新包签名应用不匹配";
            if (info.versionName == null || info.versionName.isEmpty()) return "更新包版本信息无效";
            if (version != null && !version.isEmpty() && !cleanVersion(version).equals(cleanVersion(info.versionName))) {
                return "更新包版本与发布信息不一致";
            }
            PackageInfo current = packageManager.getPackageInfo(context.getPackageName(), flags);
            List<String> archiveSigners = signerDigests(info);
            List<String> currentSigners = signerDigests(current);
            boolean matched = false;
            for (String signer : archiveSigners) {
                if (currentSigners.contains(signer)) {
                    matched = true;
                    break;
                }
            }
            if (!matched) return "更新包签名与当前应用不一致，已阻止安装";
            return null;
        } catch (Exception exception) {
            return "更新包格式无效";
        }
    }

    @SuppressWarnings("deprecation")
    private static List<String> signerDigests(PackageInfo info) {
        List<String> digests = new ArrayList<>();
        if (info == null) return digests;
        Signature[] signatures = null;
        try {
            if (Build.VERSION.SDK_INT >= 28 && info.signingInfo != null) {
                signatures = info.signingInfo.hasMultipleSigners()
                        ? info.signingInfo.getApkContentsSigners()
                        : info.signingInfo.getSigningCertificateHistory();
            }
        } catch (Exception ignored) {
        }
        if (signatures == null) signatures = info.signatures;
        if (signatures == null) return digests;
        for (Signature signature : signatures) {
            if (signature == null) continue;
            try {
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                digests.add(toHex(digest.digest(signature.toByteArray())));
            } catch (Exception ignored) {
            }
        }
        return digests;
    }

    private static boolean needsInstallPermission(Context context) {
        if (Build.VERSION.SDK_INT < 26) return false;
        try {
            return !context.getPackageManager().canRequestPackageInstalls();
        } catch (Exception exception) {
            return false;
        }
    }

    private static void notifyDownloadSuccess(final Context context, final String version, final File file, final Handler mainHandler) {
        if (MainActivity.isForeground() && Build.VERSION.SDK_INT >= 26 && needsInstallPermission(context)) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putString(PENDING_INSTALL_KEY, file.getAbsolutePath())
                    .putString(PENDING_INSTALL_VERSION_KEY, version)
                    .apply();
            MainActivity.dispatchUpdateJs("window.xingtuOnUpdatePermissionNeeded && window.xingtuOnUpdatePermissionNeeded("
                    + JSONObject.quote(version) + ");");
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    Toast.makeText(context, "请允许星途安装未知应用，返回后自动继续安装", Toast.LENGTH_LONG).show();
                    try {
                        Intent settingsIntent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + context.getPackageName()))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        context.startActivity(settingsIntent);
                    } catch (Exception exception) {
                        Toast.makeText(context, "请到系统设置中允许星途安装未知应用", Toast.LENGTH_LONG).show();
                    }
                }
            });
            return;
        }
        launchInstaller(context, version, file, mainHandler, MainActivity.isForeground());
    }

    public static void resumePendingInstall(Context context) {
        if (context == null) return;
        SharedPreferences preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String path = preferences.getString(PENDING_INSTALL_KEY, "");
        if (path == null || path.isEmpty()) return;
        if (Build.VERSION.SDK_INT >= 26 && needsInstallPermission(context)) return;
        String version = preferences.getString(PENDING_INSTALL_VERSION_KEY, "");
        File file = new File(path);
        preferences.edit().remove(PENDING_INSTALL_KEY).remove(PENDING_INSTALL_VERSION_KEY).apply();
        if (!file.exists()) return;
        launchInstaller(context, version, file, new Handler(Looper.getMainLooper()), MainActivity.isForeground());
    }

    private static void launchInstaller(final Context context, final String version, final File file, Handler mainHandler, boolean foreground) {
        final Uri contentUri = ApkFileProvider.getUriForFile(context, file);
        final Intent installIntent = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(contentUri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if (foreground) {
            MainActivity.dispatchUpdateJs("window.xingtuOnUpdateDownloaded && window.xingtuOnUpdateDownloaded("
                    + JSONObject.quote(version) + ");");
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        context.startActivity(installIntent);
                    } catch (Exception exception) {
                        showInstallNotification(context, contentUri, version, "点击安装最新版本");
                    }
                }
            });
        } else {
            showInstallNotification(context, contentUri, version, "点击安装最新版本");
        }
    }

    private static void notifyDownloadFailed(final Context context, final String version, final String message, Handler mainHandler) {
        if (MainActivity.isForeground()) {
            MainActivity.dispatchUpdateJs("window.xingtuOnUpdateDownloadError && window.xingtuOnUpdateDownloadError("
                    + JSONObject.quote(message) + ");");
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    toast(context, message);
                }
            });
        } else {
            showFailureNotification(context, message);
        }
    }

    private static void ensureUpdateChannel(NotificationManager manager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    "app_updates",
                    "软件更新",
                    NotificationManager.IMPORTANCE_HIGH
            );
            channel.setDescription("下载完成后提醒安装新版本");
            manager.createNotificationChannel(channel);
        }
    }

    private static void showInstallNotification(Context context, Uri apkUri, String version, String message) {
        String channelId = "app_updates";
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) return;
        ensureUpdateChannel(manager);

        Intent installIntent = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(apkUri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        PendingIntent pendingIntent = PendingIntent.getActivity(
                context,
                2001,
                installIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder = new Notification.Builder(context, channelId);
        } else {
            builder = new Notification.Builder(context);
        }
        builder.setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("星途更新已下载")
                .setContentText(message == null ? "点击安装最新版本" : message)
                .setAutoCancel(true)
                .setPriority(Notification.PRIORITY_HIGH)
                .setCategory(Notification.CATEGORY_PROGRESS)
                .setContentIntent(pendingIntent);
        manager.notify(2001, builder.build());
    }

    private static void showFailureNotification(Context context, String message) {
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) return;
        ensureUpdateChannel(manager);

        Intent launchIntent = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
        if (launchIntent == null) launchIntent = new Intent();
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pendingIntent = PendingIntent.getActivity(
                context,
                2002,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder = new Notification.Builder(context, "app_updates");
        } else {
            builder = new Notification.Builder(context);
        }
        builder.setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle("星途更新下载失败")
                .setContentText(message == null ? "点击重试" : message + "，点击重试")
                .setAutoCancel(true)
                .setPriority(Notification.PRIORITY_HIGH)
                .setContentIntent(pendingIntent);
        manager.notify(2002, builder.build());
    }

    // 兼容 1.3.3 及之前的系统 DownloadManager 下载完成回调。
    public static void installDownloaded(Context context, long downloadId) {
        DownloadManager manager = (DownloadManager) context.getSystemService(Context.DOWNLOAD_SERVICE);
        if (manager == null) {
            toast(context, "无法打开安装器");
            return;
        }
        try {
            DownloadManager.Query query = new DownloadManager.Query().setFilterById(downloadId);
            android.database.Cursor cursor = manager.query(query);
            if (cursor == null || !cursor.moveToFirst()) {
                if (cursor != null) cursor.close();
                toast(context, "未找到下载文件");
                return;
            }
            int statusIndex = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS);
            int uriIndex = cursor.getColumnIndex(DownloadManager.COLUMN_LOCAL_URI);
            int status = statusIndex >= 0 ? cursor.getInt(statusIndex) : DownloadManager.STATUS_FAILED;
            String localUri = uriIndex >= 0 ? cursor.getString(uriIndex) : null;
            cursor.close();
            if (status != DownloadManager.STATUS_SUCCESSFUL) {
                toast(context, "更新下载失败，请重试");
                return;
            }
            File file = null;
            if (localUri != null && localUri.startsWith("file://")) {
                file = new File(Uri.parse(localUri).getPath());
            }
            if ((file == null || !file.exists()) && context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) != null) {
                String filename = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .getString("download_" + downloadId, "");
                if (!filename.isEmpty()) {
                    file = new File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), filename);
                }
            }
            if (file == null || !file.exists()) {
                toast(context, "更新文件已失效，请重新下载");
                return;
            }
            Uri contentUri = ApkFileProvider.getUriForFile(context, file);
            showInstallNotification(context, contentUri, "", "点击安装最新版本");
        } catch (Exception exception) {
            toast(context, "无法打开安装器，请手动安装下载的 APK");
        }
    }

    private static void cleanupParts(File directory, String filename) {
        if (directory == null || !directory.isDirectory()) return;
        File[] files = directory.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (file.isFile() && file.getName().startsWith(filename + ".part")) {
                file.delete();
            }
        }
    }

    private static void copyFile(File source, File destination) throws IOException {
        InputStream input = null;
        OutputStream output = null;
        try {
            input = new BufferedInputStream(new FileInputStream(source));
            output = new FileOutputStream(destination);
            byte[] buffer = new byte[16384];
            int read;
            while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
            output.flush();
        } finally {
            closeQuietly(output);
            closeQuietly(input);
        }
    }

    private static String normalizeSha256(String value) {
        if (value == null) return "";
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        if (normalized.startsWith("sha256:")) normalized = normalized.substring(7).trim();
        return normalized.matches("[0-9a-f]{64}") ? normalized : "";
    }

    private static String toHex(byte[] bytes) {
        StringBuilder builder = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            String hex = Integer.toHexString(value & 0xff);
            if (hex.length() == 1) builder.append('0');
            builder.append(hex);
        }
        return builder.toString();
    }

    private static ThreadFactory daemonThreadFactory(final String prefix) {
        final AtomicInteger counter = new AtomicInteger(1);
        return new ThreadFactory() {
            @Override
            public Thread newThread(Runnable runnable) {
                Thread thread = new Thread(runnable, prefix + "-" + counter.getAndIncrement());
                thread.setDaemon(true);
                return thread;
            }
        };
    }

    private static String cleanVersion(String value) {
        return value == null ? "" : value.trim().replaceFirst("^[vV]", "");
    }

    private static int compareVersions(String remote, String current) {
        String[] remoteParts = remote.split("[^0-9]+");
        String[] currentParts = current.split("[^0-9]+");
        int length = Math.max(remoteParts.length, currentParts.length);
        for (int i = 0; i < length; i++) {
            int remotePart = i < remoteParts.length && !remoteParts[i].isEmpty() ? Integer.parseInt(remoteParts[i]) : 0;
            int currentPart = i < currentParts.length && !currentParts[i].isEmpty() ? Integer.parseInt(currentParts[i]) : 0;
            if (remotePart != currentPart) return remotePart > currentPart ? 1 : -1;
        }
        return 0;
    }

    private static String readResponse(HttpURLConnection connection) throws IOException {
        InputStream stream = connection.getInputStream();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = stream.read(buffer)) != -1) output.write(buffer, 0, read);
        stream.close();
        return new String(output.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void closeQuietly(java.io.Closeable closeable) {
        if (closeable == null) return;
        try {
            closeable.close();
        } catch (Exception ignored) {
        }
    }

    private static String error(String message) {
        try {
            return new JSONObject().put("status", "error").put("message", message).toString();
        } catch (Exception ignored) {
            return "{\"status\":\"error\",\"message\":\"更新失败\"}";
        }
    }

    private static void toast(Context context, String message) {
        Toast.makeText(context, message, Toast.LENGTH_LONG).show();
    }

    private static final class CheckOutcome {
        final String sourceUrl;
        final JSONObject release;
        final String message;
        final boolean notFound;
        final boolean forbidden;
        final boolean noAsset;

        private CheckOutcome(String sourceUrl, JSONObject release, String message, boolean notFound, boolean forbidden, boolean noAsset) {
            this.sourceUrl = sourceUrl;
            this.release = release;
            this.message = message;
            this.notFound = notFound;
            this.forbidden = forbidden;
            this.noAsset = noAsset;
        }

        static CheckOutcome success(String sourceUrl, JSONObject release) {
            return new CheckOutcome(sourceUrl, release, null, false, false, false);
        }

        static CheckOutcome failure(String sourceUrl, String message, boolean notFound, boolean forbidden, boolean noAsset) {
            return new CheckOutcome(sourceUrl, null, message, notFound, forbidden, noAsset);
        }
    }

    private static final class DownloadOutcome {
        final boolean success;
        final String sourceUrl;
        final File tempFile;
        final String message;

        private DownloadOutcome(boolean success, String sourceUrl, File tempFile, String message) {
            this.success = success;
            this.sourceUrl = sourceUrl;
            this.tempFile = tempFile;
            this.message = message;
        }

        static DownloadOutcome success(String sourceUrl, File tempFile) {
            return new DownloadOutcome(true, sourceUrl, tempFile, null);
        }

        static DownloadOutcome failure(String sourceUrl, String message) {
            return new DownloadOutcome(false, sourceUrl, null, message);
        }
    }
}