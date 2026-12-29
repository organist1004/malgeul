package com.jaewon.updatechecker;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;

/**
 * Reusable Android update & notice checker (v1 spec).
 *
 * Strictly NO background periodic checks: callers invoke only
 *  - {@link #checkOnLaunchIfDue} at app launch (throttled to 24h), and
 *  - {@link #checkNow} from an explicit Settings button.
 */
public final class UpdateChecker {

    public static final String FOLDERSYNC_MANIFEST_URL =
            "https://organist.kr/updates/foldersync.json";
    public static final String MALGEUL_MANIFEST_URL =
            "https://organist.kr/updates/malgeul.json";
    public static final String PLATFORM_ANDROID = "android";
    public static final long AUTO_CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L;

    private static final String PREFS = "update_checker_prefs";
    private static final String KEY_LAST_CHECK_MS = "last_check_ms";
    private static final String KEY_SEEN_SET = "seen_notice_keys";

    public interface Callback {
        void onResult(UpdateManifest.UpdateDecision decision, Exception error);
    }

    private UpdateChecker() {}

    public static boolean isLaunchCheckDue(Context context, long nowMs) {
        long last = prefs(context).getLong(KEY_LAST_CHECK_MS, 0L);
        return (nowMs - last) >= AUTO_CHECK_INTERVAL_MS;
    }

    public static void checkOnLaunchIfDue(Context context, String manifestUrl,
                                          String platformKey, String currentVersion,
                                          int currentBuild, Callback callback) {
        if (!isLaunchCheckDue(context, System.currentTimeMillis())) return;
        checkNow(context, manifestUrl, platformKey, currentVersion, currentBuild, callback);
    }

    public static void checkNow(Context context, String manifestUrl,
                                String platformKey, String currentVersion,
                                int currentBuild, Callback callback) {
        final Context appCtx = context.getApplicationContext();
        new Thread(() -> {
            try {
                String json = fetchUrl(manifestUrl);
                prefs(appCtx).edit()
                        .putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis())
                        .apply();
                UpdateManifest manifest = UpdateManifest.parseJson(json);
                UpdateManifest.PlatformEntry p = manifest.platform(platformKey);
                int build = p != null ? p.latestBuild : 0;
                boolean seen = isSeen(appCtx, manifest.noticeId, build);
                UpdateManifest.UpdateDecision d = manifest.evaluate(
                        platformKey, currentVersion, currentBuild, seen, Instant.now());
                if (callback != null) callback.onResult(d, null);
            } catch (Exception e) {
                if (callback != null) callback.onResult(null, e);
            }
        }, "UpdateChecker").start();
    }

    public static boolean isSeen(Context context, String noticeId, int platformBuild) {
        Set<String> set = prefs(context).getStringSet(KEY_SEEN_SET, null);
        return set != null && set.contains(UpdateManifest.seenKey(noticeId, platformBuild));
    }

    public static void markSeen(Context context, String noticeId, int platformBuild) {
        SharedPreferences sp = prefs(context);
        Set<String> copy = new HashSet<>(sp.getStringSet(KEY_SEEN_SET, new HashSet<>()));
        copy.add(UpdateManifest.seenKey(noticeId, platformBuild));
        sp.edit().putStringSet(KEY_SEEN_SET, copy).apply();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String fetchUrl(String urlStr) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(10_000);
        conn.setReadTimeout(10_000);
        conn.setRequestProperty("Accept", "application/json");
        int code = conn.getResponseCode();
        if (code < 200 || code >= 300) {
            throw new IllegalStateException("HTTP " + code + " fetching " + urlStr);
        }
        try (InputStream in = conn.getInputStream();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            return out.toString("UTF-8");
        } finally {
            conn.disconnect();
        }
    }
}
