package com.antest1.gotobrowser.Helpers;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONObject;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class KcCloudSyncBridge {
    private static final String TAG = "KcCloudSyncBridge";
    private static final String SYNC_ENDPOINT_PATH = "/api/mobile-sync";

    private static final ExecutorService IO_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    // 由 GitHub Actions 編譯期自動注入；若本地測試未注入則為空字串
    private static final String LAB_BASE_URL = "__KC_LAB_URL__";
    private static final String USER_EMAIL = "__KC_USER_EMAIL__";
    private static final String USER_PASSWORD = "__KC_USER_PASSWORD__";

    private static volatile String cachedToken = null;
    private static volatile long tokenExpiresAtMs = 0L;

    private KcCloudSyncBridge() {}

    public static void forwardKcsApi(final String url, final String postBody, final String responseBody) {
        if (url == null || !url.contains("/kcsapi/")) return;
        if (responseBody == null || !responseBody.startsWith("svdata=")) return;

        final String apiPath = extractApiPath(url);
        if (apiPath.isEmpty()) return;

        final String cleanBaseUrl = normalizeBaseUrl(LAB_BASE_URL);
        if (cleanBaseUrl.isEmpty() || USER_EMAIL.isEmpty() || USER_PASSWORD.isEmpty()) {
            return;
        }

        IO_EXECUTOR.execute(() -> {
            try {
                String token = ensureAuthToken(cleanBaseUrl);
                if (token == null || token.isEmpty()) return;

                JSONObject payload = new JSONObject();
                payload.put("api", apiPath);
                payload.put("url", url);
                payload.put("post_params", postBody != null ? postBody : "");
                payload.put("svdata", responseBody);
                payload.put("source", "gotobrowser-android");
                payload.put("recorded_at", System.currentTimeMillis());

                postJson(cleanBaseUrl + SYNC_ENDPOINT_PATH, payload.toString(), token);
            } catch (Exception e) {
                Log.d(TAG, "Forward skipped: " + e.getMessage());
            }
        });
    }

    private static String extractApiPath(String url) {
        int idx = url.indexOf("/kcsapi/");
        if (idx < 0) return "";
        String sub = url.substring(idx + 8);
        int qIdx = sub.indexOf('?');
        return qIdx >= 0 ? sub.substring(0, qIdx) : sub;
    }

    private static String normalizeBaseUrl(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty() || s.startsWith("__KC_")) return "";
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    private static synchronized String ensureAuthToken(String baseUrl) {
        long now = System.currentTimeMillis();
        if (cachedToken != null && now < tokenExpiresAtMs) {
            return cachedToken;
        }
        try {
            JSONObject body = new JSONObject();
            body.put("email", USER_EMAIL);
            body.put("password", USER_PASSWORD);

            String resp = postJson(baseUrl + SYNC_ENDPOINT_PATH + "?action=login", body.toString(), null);
            if (resp != null && !resp.isEmpty()) {
                JSONObject json = new JSONObject(resp);
                String tk = json.optString("access_token", "");
                long expIn = json.optLong("expires_in", 3000L);
                if (!tk.isEmpty()) {
                    cachedToken = tk;
                    tokenExpiresAtMs = now + Math.max(60L, expIn - 60L) * 1000L;
                    return cachedToken;
                }
            }
        } catch (Exception e) {
            Log.d(TAG, "Auth token error: " + e.getMessage());
        }
        return null;
    }

    private static String postJson(String targetUrl, String jsonBody, String bearerToken) throws Exception {
        HttpURLConnection conn = null;
        try {
            URL u = new URL(targetUrl);
            conn = (HttpURLConnection) u.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(8000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            if (bearerToken != null && !bearerToken.isEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + bearerToken);
            }

            byte[] raw = jsonBody.getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(raw.length);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(raw);
            }

            int code = conn.getResponseCode();
            if (code >= 200 && code < 300) {
                java.io.InputStream is = conn.getInputStream();
                byte[] buf = is.readAllBytes();
                return new String(buf, StandardCharsets.UTF_8);
            }
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public static void runOnUi(Runnable r) {
        if (r != null) MAIN_HANDLER.post(r);
    }
}
