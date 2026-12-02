package com.example.data;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import com.example.R;
import com.example.auth.GoogleAuthManager;
import com.example.model.ProxyConfig;
import com.example.model.ProxyLogEntry;
import com.google.android.gms.security.ProviderInstaller;
import com.google.android.gms.tasks.Tasks;
import com.google.firebase.FirebaseApp;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.auth.GetTokenResult;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseException;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ServerValue;
import com.google.firebase.firestore.FieldValue;
import com.google.firebase.firestore.FirebaseFirestore;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Coordinates saving the user's current proxy list into Firebase Realtime Database
 * under /users/{uid} (userId, proxyCount, updatedAt, proxies/{proxyKey}).
 * Also provides the shared FirebaseFirestore initializer used by Admin RBAC and AdsConfigManager.
 */
public final class CloudSyncManager {

    private static final String TAG = "CloudSyncManager";
    private static final String KEY_LAST_SYNC_PREFIX = "last_cloud_sync_at_";
    private static final long TASK_TIMEOUT_SECONDS = 12L;
    private static final int REST_TIMEOUT_MS = 12_000;
    private static final ExecutorService SYNC_EXECUTOR = Executors.newSingleThreadExecutor();
    private static volatile Handler mainHandler;
    private static volatile String lastFirestoreInitError = "";
    private static volatile String lastRealtimeInitError = "";
    @Nullable
    private static volatile List<ProxyConfig> seededCloudProxiesForTesting = null;

    private static void postToMain(@NonNull Runnable runnable) {
        if (mainHandler == null) {
            mainHandler = new Handler(Looper.getMainLooper());
        }
        mainHandler.post(runnable);
    }

    public static final class SyncResult {
        private final int uploadedCount;
        private final int downloadedCount;
        private final int totalProxies;
        private final long syncedAtMs;

        public SyncResult(int uploadedCount, int downloadedCount, int totalProxies, long syncedAtMs) {
            this.uploadedCount = uploadedCount;
            this.downloadedCount = downloadedCount;
            this.totalProxies = totalProxies;
            this.syncedAtMs = syncedAtMs;
        }

        public int getUploadedCount() {
            return uploadedCount;
        }

        public int getDownloadedCount() {
            return downloadedCount;
        }

        public int getTotalProxies() {
            return totalProxies;
        }

        public long getSyncedAtMs() {
            return syncedAtMs;
        }
    }

    public interface SyncCallback {
        void onSuccess(@NonNull SyncResult result);

        void onError(@NonNull String message);
    }

    public interface FetchCloudProxiesCallback {
        void onLoaded(@NonNull List<ProxyConfig> proxies);

        void onError(@NonNull String message);
    }

    public interface DeleteCloudProxyCallback {
        void onDeleted();

        void onError(@NonNull String message);
    }

    @VisibleForTesting
    public static void seedCloudProxiesForTesting(@Nullable List<ProxyConfig> proxies) {
        if (proxies == null) {
            seededCloudProxiesForTesting = null;
            return;
        }
        List<ProxyConfig> copy = new ArrayList<>(proxies.size());
        for (ProxyConfig p : proxies) {
            if (p != null) {
                copy.add(p.copy());
            }
        }
        seededCloudProxiesForTesting = copy;
    }

    @VisibleForTesting
    public static void clearCloudProxiesSeedForTesting() {
        seededCloudProxiesForTesting = null;
    }

    private CloudSyncManager() {
    }

    @Nullable
    public static FirebaseFirestore getFirestore(@NonNull Context context) {
        try {
            Context appCtx = context.getApplicationContext() != null
                    ? context.getApplicationContext()
                    : context;
            FirebaseApp app = GoogleAuthManager.ensureFirebaseApp(appCtx);
            if (app == null) {
                lastFirestoreInitError = "FirebaseApp not initialized";
                return null;
            }
            String databaseId = appCtx.getString(R.string.firestore_database_id);
            if (TextUtils.isEmpty(databaseId)) {
                lastFirestoreInitError = "Missing firestore_database_id";
                return null;
            }
            lastFirestoreInitError = "";
            return FirebaseFirestore.getInstance(app, databaseId.trim());
        } catch (Throwable e) {
            lastFirestoreInitError = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            Log.w(TAG, "FirebaseFirestore unavailable: " + lastFirestoreInitError, e);
            return null;
        }
    }

    @NonNull
    public static String getLastFirestoreInitError() {
        return lastFirestoreInitError;
    }

    @Nullable
    public static FirebaseDatabase getRealtimeDatabase(@NonNull Context context) {
        try {
            Context appCtx = context.getApplicationContext() != null
                    ? context.getApplicationContext()
                    : context;
            FirebaseApp app = GoogleAuthManager.ensureFirebaseApp(appCtx);
            if (app == null) {
                lastRealtimeInitError = "FirebaseApp not initialized";
                return null;
            }
            String databaseUrl = resolveRealtimeDatabaseUrl(appCtx, app);
            if (TextUtils.isEmpty(databaseUrl)) {
                lastRealtimeInitError = "Missing Realtime Database URL";
                return null;
            }
            lastRealtimeInitError = "";
            return FirebaseDatabase.getInstance(app, databaseUrl);
        } catch (Throwable e) {
            lastRealtimeInitError = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            Log.w(TAG, "FirebaseDatabase unavailable: " + lastRealtimeInitError, e);
            return null;
        }
    }

    public static void disconnectRealtimeDatabase(@Nullable FirebaseDatabase rtdb) {
        if (rtdb == null) {
            return;
        }
        try {
            rtdb.goOffline();
        } catch (Throwable ignored) {
        }
    }

    public static void disconnectRealtimeDatabase(@NonNull Context context) {
        try {
            Context appCtx = context.getApplicationContext() != null
                    ? context.getApplicationContext()
                    : context;
            FirebaseApp app = GoogleAuthManager.ensureFirebaseApp(appCtx);
            if (app == null) {
                return;
            }
            String databaseUrl = resolveRealtimeDatabaseUrl(appCtx, app);
            if (TextUtils.isEmpty(databaseUrl)) {
                return;
            }
            disconnectRealtimeDatabase(FirebaseDatabase.getInstance(app, databaseUrl));
        } catch (Throwable ignored) {
        }
    }

    @NonNull
    public static String getLastRealtimeInitError() {
        return lastRealtimeInitError;
    }

    @VisibleForTesting
    @NonNull
    public static String resolveRealtimeDatabaseUrl(@NonNull Context context, @Nullable FirebaseApp app) {
        if (app != null && app.getOptions() != null) {
            String optionUrl = app.getOptions().getDatabaseUrl();
            if (!TextUtils.isEmpty(optionUrl)) {
                return trimTrailingSlash(optionUrl.trim());
            }
        }
        try {
            String configured = context.getString(R.string.realtime_database_url);
            if (!TextUtils.isEmpty(configured)) {
                return trimTrailingSlash(configured.trim());
            }
        } catch (Exception ignored) {
        }
        if (app != null && app.getOptions() != null && !TextUtils.isEmpty(app.getOptions().getProjectId())) {
            return "https://" + app.getOptions().getProjectId().trim() + "-default-rtdb.firebaseio.com";
        }
        return "";
    }

    @NonNull
    private static String trimTrailingSlash(@NonNull String url) {
        int end = url.length();
        while (end > 0 && url.charAt(end - 1) == '/') {
            end--;
        }
        return url.substring(0, end);
    }

    public static long getLastSyncTimestampMs(@NonNull Context context, @Nullable String uid) {
        if (TextUtils.isEmpty(uid)) {
            return 0L;
        }
        String raw = ProxyDatabaseHelper.getInstance(context.getApplicationContext())
                .getSetting(KEY_LAST_SYNC_PREFIX + uid.trim(), "0");
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    /**
     * Backward-compatible alias that saves the current local proxy list to Firebase Realtime Database.
     */
    public static void syncAcrossDevices(@NonNull Context context, @NonNull SyncCallback callback) {
        saveCurrentProxiesToCloud(context, callback);
    }

    /**
     * Saves the user's current local proxy list directly into Firebase Realtime Database
     * under /users/{uid} (never Firestore).
     */
    public static void saveCurrentProxiesToCloud(@NonNull Context context, @NonNull SyncCallback callback) {
        Context appCtx = context.getApplicationContext() != null
                ? context.getApplicationContext()
                : context;
        FirebaseUser user = GoogleAuthManager.getCurrentUser(appCtx);
        if (user == null || TextUtils.isEmpty(user.getUid())) {
            postToMain(() -> callback.onError(appCtx.getString(R.string.msg_sync_requires_login)));
            return;
        }

        if (!hasActiveNetworkConnection(appCtx)) {
            postToMain(() -> callback.onError(appCtx.getString(R.string.msg_sync_no_network)));
            return;
        }

        SYNC_EXECUTOR.execute(() -> {
            String uid = user.getUid().trim();
            ProxyDatabaseHelper dbHelper = ProxyDatabaseHelper.getInstance(appCtx);
            List<ProxyConfig> localProxies = dbHelper.getAllProxies();

            try {
                ProviderInstaller.installIfNeeded(appCtx);
            } catch (Throwable ignored) {
            }

            try {
                Tasks.await(user.getIdToken(false), TASK_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } catch (Exception ignored) {
            }

            FirebaseDatabase rtdb = getRealtimeDatabase(appCtx);
            if (rtdb != null) {
                try {
                    try {
                        rtdb.goOnline();
                    } catch (Throwable ignored) {
                    }
                    DatabaseReference userRef = rtdb.getReference("users").child(uid);
                    Map<String, Object> sdkPayload = buildRealtimeUserPayload(uid, localProxies, false);
                    int savedCount = extractProxyCount(sdkPayload);
                    Tasks.await(userRef.setValue(sdkPayload), TASK_TIMEOUT_SECONDS, TimeUnit.SECONDS);

                    recordSaveSuccess(appCtx, dbHelper, uid, savedCount, localProxies.size(), callback);
                    return;
                } catch (Exception sdkError) {
                    if (isPermissionDeniedError(sdkError)) {
                        Log.w(TAG, "Realtime Database permission denied for /users/" + uid, sdkError);
                        postToMain(() -> callback.onError(appCtx.getString(R.string.msg_firestore_permission_denied)));
                        return;
                    }
                    Log.w(TAG, "Realtime Database SDK write failed, trying HTTPS REST fallback", sdkError);
                } finally {
                    disconnectRealtimeDatabase(rtdb);
                }
            } else {
                Log.w(TAG, "Realtime Database SDK null (" + lastRealtimeInitError + "), using HTTPS REST fallback");
            }

            saveViaRealtimeDatabaseRest(appCtx, user, uid, dbHelper, localProxies, callback);
        });
    }

    private static void saveViaRealtimeDatabaseRest(
            @NonNull Context appCtx,
            @NonNull FirebaseUser user,
            @NonNull String uid,
            @NonNull ProxyDatabaseHelper dbHelper,
            @NonNull List<ProxyConfig> localProxies,
            @NonNull SyncCallback callback) {
        try {
            FirebaseApp app = GoogleAuthManager.ensureFirebaseApp(appCtx);
            String dbUrl = resolveRealtimeDatabaseUrl(appCtx, app);
            if (TextUtils.isEmpty(dbUrl)) {
                postToMain(() -> callback.onError(appCtx.getString(R.string.msg_rtdb_not_found)));
                return;
            }

            GetTokenResult tokenResult = Tasks.await(user.getIdToken(false), TASK_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            String idToken = tokenResult != null ? tokenResult.getToken() : null;
            if (TextUtils.isEmpty(idToken)) {
                postToMain(() -> callback.onError(appCtx.getString(R.string.msg_sync_requires_login)));
                return;
            }

            Map<String, Object> restPayload = buildRealtimeUserPayload(uid, localProxies, true);
            int savedCount = extractProxyCount(restPayload);
            putRealtimeNodeViaRest(dbUrl, uid, idToken, restPayload);

            recordSaveSuccess(appCtx, dbHelper, uid, savedCount, localProxies.size(), callback);
        } catch (RealtimeRestException restEx) {
            Log.w(TAG, "Realtime Database REST write failed (HTTP " + restEx.statusCode + ")", restEx);
            String friendly;
            if (restEx.statusCode == 401 || restEx.statusCode == 403) {
                friendly = appCtx.getString(R.string.msg_firestore_permission_denied);
            } else if (restEx.statusCode == 404) {
                friendly = appCtx.getString(R.string.msg_rtdb_not_found);
            } else {
                friendly = appCtx.getString(R.string.msg_firestore_unavailable) + ": HTTP " + restEx.statusCode;
            }
            postToMain(() -> callback.onError(friendly));
        } catch (TimeoutException timeoutEx) {
            Log.w(TAG, "Realtime Database write timed out", timeoutEx);
            postToMain(() -> callback.onError(appCtx.getString(R.string.msg_firestore_timeout)));
        } catch (Exception e) {
            Log.w(TAG, "Realtime Database write failed", e);
            String msg = e.getMessage() != null && !e.getMessage().isEmpty()
                    ? appCtx.getString(R.string.msg_firestore_unavailable) + ": " + e.getMessage()
                    : appCtx.getString(R.string.msg_firestore_unavailable);
            postToMain(() -> callback.onError(msg));
        }
    }

    private static void recordSaveSuccess(
            @NonNull Context appCtx,
            @NonNull ProxyDatabaseHelper dbHelper,
            @NonNull String uid,
            int savedCount,
            int totalLocalCount,
            @NonNull SyncCallback callback) {
        long syncedAtMs = System.currentTimeMillis();
        dbHelper.putSetting(KEY_LAST_SYNC_PREFIX + uid, String.valueOf(syncedAtMs));
        ProxyRepository.getInstance(appCtx).addLog(
                ProxyLogEntry.Level.SUCCESS,
                ProxyLogFormatter.getString(appCtx, R.string.log_cloud_sync_done, savedCount)
        );
        SyncResult result = new SyncResult(savedCount, 0, totalLocalCount, syncedAtMs);
        postToMain(() -> callback.onSuccess(result));
    }

    @VisibleForTesting
    @NonNull
    public static String buildRealtimeRestEndpoint(@NonNull String databaseUrl, @NonNull String uid, @NonNull String idToken)
            throws Exception {
        String base = trimTrailingSlash(databaseUrl.trim());
        String encodedUid = URLEncoder.encode(uid, "UTF-8").replace("+", "%20");
        String encodedAuth = URLEncoder.encode(idToken, "UTF-8");
        return base + "/users/" + encodedUid + ".json?auth=" + encodedAuth;
    }

    private static void putRealtimeNodeViaRest(
            @NonNull String databaseUrl,
            @NonNull String uid,
            @NonNull String idToken,
            @NonNull Map<String, Object> payload) throws Exception {
        String endpoint = buildRealtimeRestEndpoint(databaseUrl, uid, idToken);
        HttpURLConnection conn = (HttpURLConnection) new URL(endpoint).openConnection();
        conn.setConnectTimeout(REST_TIMEOUT_MS);
        conn.setReadTimeout(REST_TIMEOUT_MS);
        conn.setRequestMethod("PUT");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        conn.setRequestProperty("Accept", "application/json");

        byte[] bodyBytes = new JSONObject(payload).toString().getBytes(StandardCharsets.UTF_8);
        conn.setFixedLengthStreamingMode(bodyBytes.length);
        try (OutputStream out = conn.getOutputStream()) {
            out.write(bodyBytes);
        }

        int code = conn.getResponseCode();
        if (code < 200 || code >= 300) {
            String detail = readErrorBody(conn);
            conn.disconnect();
            throw new RealtimeRestException(code, detail);
        }
        conn.disconnect();
    }

    /**
     * Loads the signed-in user's saved proxies from Firebase Realtime Database (/users/{uid}/proxies)
     * with automatic HTTPS REST fallback.
     */
    public static void fetchCloudProxies(@NonNull Context context, @NonNull FetchCloudProxiesCallback callback) {
        List<ProxyConfig> seeded = seededCloudProxiesForTesting;
        if (seeded != null) {
            List<ProxyConfig> copy = new ArrayList<>(seeded.size());
            for (ProxyConfig p : seeded) {
                copy.add(p.copy());
            }
            sortCloudProxies(copy);
            postToMain(() -> callback.onLoaded(copy));
            return;
        }

        Context appCtx = context.getApplicationContext() != null
                ? context.getApplicationContext()
                : context;
        FirebaseUser user = GoogleAuthManager.getCurrentUser(appCtx);
        if (user == null || TextUtils.isEmpty(user.getUid())) {
            postToMain(() -> callback.onError(appCtx.getString(R.string.msg_cloud_proxies_requires_login)));
            return;
        }
        if (!hasActiveNetworkConnection(appCtx)) {
            postToMain(() -> callback.onError(appCtx.getString(R.string.msg_sync_no_network)));
            return;
        }

        SYNC_EXECUTOR.execute(() -> {
            String uid = user.getUid().trim();
            try {
                ProviderInstaller.installIfNeeded(appCtx);
            } catch (Throwable ignored) {
            }
            try {
                Tasks.await(user.getIdToken(false), TASK_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } catch (Exception ignored) {
            }

            FirebaseDatabase rtdb = getRealtimeDatabase(appCtx);
            if (rtdb != null) {
                try {
                    try {
                        rtdb.goOnline();
                    } catch (Throwable ignored) {
                    }
                    DataSnapshot snapshot = Tasks.await(
                            rtdb.getReference("users").child(uid).child("proxies").get(),
                            TASK_TIMEOUT_SECONDS,
                            TimeUnit.SECONDS
                    );
                    List<ProxyConfig> parsed = parseRealtimeProxiesSnapshot(snapshot);
                    sortCloudProxies(parsed);
                    postToMain(() -> callback.onLoaded(parsed));
                    return;
                } catch (Exception sdkError) {
                    if (isPermissionDeniedError(sdkError)) {
                        postToMain(() -> callback.onError(appCtx.getString(R.string.msg_firestore_permission_denied)));
                        return;
                    }
                    Log.w(TAG, "Realtime Database SDK read failed, trying HTTPS REST fallback", sdkError);
                } finally {
                    disconnectRealtimeDatabase(rtdb);
                }
            }

            fetchCloudProxiesViaRest(appCtx, user, uid, callback);
        });
    }

    private static void fetchCloudProxiesViaRest(
            @NonNull Context appCtx,
            @NonNull FirebaseUser user,
            @NonNull String uid,
            @NonNull FetchCloudProxiesCallback callback) {
        try {
            FirebaseApp app = GoogleAuthManager.ensureFirebaseApp(appCtx);
            String dbUrl = resolveRealtimeDatabaseUrl(appCtx, app);
            if (TextUtils.isEmpty(dbUrl)) {
                postToMain(() -> callback.onError(appCtx.getString(R.string.msg_rtdb_not_found)));
                return;
            }
            GetTokenResult tokenResult = Tasks.await(user.getIdToken(false), TASK_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            String idToken = tokenResult != null ? tokenResult.getToken() : null;
            if (TextUtils.isEmpty(idToken)) {
                postToMain(() -> callback.onError(appCtx.getString(R.string.msg_cloud_proxies_requires_login)));
                return;
            }

            String endpoint = buildRealtimeProxiesRestEndpoint(dbUrl, uid, idToken);
            String rawJson = getRealtimeNodeViaRest(endpoint);
            List<ProxyConfig> parsed = parseRealtimeProxiesJson(rawJson);
            sortCloudProxies(parsed);
            postToMain(() -> callback.onLoaded(parsed));
        } catch (RealtimeRestException restEx) {
            String friendly;
            if (restEx.statusCode == 401 || restEx.statusCode == 403) {
                friendly = appCtx.getString(R.string.msg_firestore_permission_denied);
            } else if (restEx.statusCode == 404) {
                friendly = appCtx.getString(R.string.msg_rtdb_not_found);
            } else {
                friendly = appCtx.getString(R.string.msg_firestore_unavailable) + ": HTTP " + restEx.statusCode;
            }
            postToMain(() -> callback.onError(friendly));
        } catch (TimeoutException timeoutEx) {
            postToMain(() -> callback.onError(appCtx.getString(R.string.msg_firestore_timeout)));
        } catch (Exception e) {
            String msg = e.getMessage() != null && !e.getMessage().isEmpty()
                    ? appCtx.getString(R.string.msg_firestore_unavailable) + ": " + e.getMessage()
                    : appCtx.getString(R.string.msg_firestore_unavailable);
            postToMain(() -> callback.onError(msg));
        }
    }

    public static void deleteCloudProxy(
            @NonNull Context context,
            @NonNull ProxyConfig proxy,
            @NonNull DeleteCloudProxyCallback callback) {
        List<ProxyConfig> seeded = seededCloudProxiesForTesting;
        if (seeded != null) {
            String targetKey = buildProxyDocKey(proxy);
            List<ProxyConfig> next = new ArrayList<>();
            for (ProxyConfig p : seeded) {
                if (!buildProxyDocKey(p).equals(targetKey)) {
                    next.add(p);
                }
            }
            seededCloudProxiesForTesting = next;
            postToMain(callback::onDeleted);
            return;
        }

        Context appCtx = context.getApplicationContext() != null
                ? context.getApplicationContext()
                : context;
        FirebaseUser user = GoogleAuthManager.getCurrentUser(appCtx);
        if (user == null || TextUtils.isEmpty(user.getUid())) {
            postToMain(() -> callback.onError(appCtx.getString(R.string.msg_cloud_proxies_requires_login)));
            return;
        }
        if (!hasActiveNetworkConnection(appCtx)) {
            postToMain(() -> callback.onError(appCtx.getString(R.string.msg_sync_no_network)));
            return;
        }

        SYNC_EXECUTOR.execute(() -> {
            String uid = user.getUid().trim();
            String proxyKey = buildProxyDocKey(proxy);
            FirebaseDatabase rtdb = getRealtimeDatabase(appCtx);
            if (rtdb != null) {
                try {
                    try {
                        rtdb.goOnline();
                    } catch (Throwable ignored) {
                    }
                    Tasks.await(
                            rtdb.getReference("users").child(uid).child("proxies").child(proxyKey).removeValue(),
                            TASK_TIMEOUT_SECONDS,
                            TimeUnit.SECONDS
                    );
                    postToMain(callback::onDeleted);
                    return;
                } catch (Exception sdkError) {
                    if (isPermissionDeniedError(sdkError)) {
                        postToMain(() -> callback.onError(appCtx.getString(R.string.msg_firestore_permission_denied)));
                        return;
                    }
                    Log.w(TAG, "Realtime Database delete failed, trying REST fallback", sdkError);
                } finally {
                    disconnectRealtimeDatabase(rtdb);
                }
            }

            try {
                FirebaseApp app = GoogleAuthManager.ensureFirebaseApp(appCtx);
                String dbUrl = resolveRealtimeDatabaseUrl(appCtx, app);
                GetTokenResult tokenResult = Tasks.await(user.getIdToken(false), TASK_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                String idToken = tokenResult != null ? tokenResult.getToken() : null;
                if (TextUtils.isEmpty(dbUrl) || TextUtils.isEmpty(idToken)) {
                    postToMain(() -> callback.onError(appCtx.getString(R.string.msg_firestore_unavailable)));
                    return;
                }
                String base = trimTrailingSlash(dbUrl.trim());
                String endpoint = base + "/users/" + URLEncoder.encode(uid, "UTF-8").replace("+", "%20")
                        + "/proxies/" + URLEncoder.encode(proxyKey, "UTF-8").replace("+", "%20")
                        + ".json?auth=" + URLEncoder.encode(idToken, "UTF-8");
                HttpURLConnection conn = (HttpURLConnection) new URL(endpoint).openConnection();
                conn.setConnectTimeout(REST_TIMEOUT_MS);
                conn.setReadTimeout(REST_TIMEOUT_MS);
                conn.setRequestMethod("DELETE");
                int code = conn.getResponseCode();
                conn.disconnect();
                if (code >= 200 && code < 300) {
                    postToMain(callback::onDeleted);
                } else {
                    postToMain(() -> callback.onError(appCtx.getString(R.string.msg_firestore_unavailable) + ": HTTP " + code));
                }
            } catch (Exception e) {
                String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                postToMain(() -> callback.onError(msg));
            }
        });
    }

    @VisibleForTesting
    @NonNull
    public static String buildRealtimeProxiesRestEndpoint(
            @NonNull String databaseUrl,
            @NonNull String uid,
            @NonNull String idToken) throws Exception {
        String base = trimTrailingSlash(databaseUrl.trim());
        String encodedUid = URLEncoder.encode(uid, "UTF-8").replace("+", "%20");
        String encodedAuth = URLEncoder.encode(idToken, "UTF-8");
        return base + "/users/" + encodedUid + "/proxies.json?auth=" + encodedAuth;
    }

    @NonNull
    private static String getRealtimeNodeViaRest(@NonNull String endpoint) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(endpoint).openConnection();
        conn.setConnectTimeout(REST_TIMEOUT_MS);
        conn.setReadTimeout(REST_TIMEOUT_MS);
        conn.setRequestMethod("GET");
        conn.setRequestProperty("Accept", "application/json");

        int code = conn.getResponseCode();
        if (code < 200 || code >= 300) {
            String detail = readErrorBody(conn);
            conn.disconnect();
            throw new RealtimeRestException(code, detail);
        }
        String body = readStream(conn.getInputStream());
        conn.disconnect();
        return body;
    }

    @NonNull
    private static List<ProxyConfig> parseRealtimeProxiesSnapshot(@Nullable DataSnapshot snapshot) {
        List<ProxyConfig> list = new ArrayList<>();
        if (snapshot == null || !snapshot.exists()) {
            return list;
        }
        int idx = 0;
        for (DataSnapshot child : snapshot.getChildren()) {
            Object rawVal = child.getValue();
            if (!(rawVal instanceof Map)) {
                continue;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> map = (Map<String, Object>) rawVal;
            ProxyConfig parsed = parseRealtimeProxyMap(map, idx++);
            if (parsed != null) {
                list.add(parsed);
            }
        }
        return list;
    }

    @VisibleForTesting
    @NonNull
    public static List<ProxyConfig> parseRealtimeProxiesJson(@Nullable String rawJson) {
        List<ProxyConfig> list = new ArrayList<>();
        if (rawJson == null) {
            return list;
        }
        String trimmed = rawJson.trim();
        if (trimmed.isEmpty() || "null".equalsIgnoreCase(trimmed)) {
            return list;
        }
        try {
            JSONObject obj = new JSONObject(trimmed);
            Iterator<String> keys = obj.keys();
            int idx = 0;
            while (keys.hasNext()) {
                String key = keys.next();
                JSONObject item = obj.optJSONObject(key);
                if (item == null) {
                    continue;
                }
                Map<String, Object> map = new HashMap<>();
                map.put("name", item.optString("name", ""));
                map.put("protocol", item.optString("protocol", ProxyConfig.Protocol.HTTP.name()));
                map.put("host", item.optString("host", ""));
                map.put("port", item.optInt("port", 0));
                map.put("authMethod", item.optString("authMethod", ProxyConfig.AuthMethod.NONE.name()));
                map.put("username", item.optString("username", ""));
                map.put("password", item.optString("password", ""));
                map.put("dnsMode", item.optString("dnsMode", ProxyConfig.DnsMode.PROXY.name()));
                map.put("customDns", item.optString("customDns", ""));
                map.put("enabled", item.optBoolean("enabled", true));
                map.put("pinned", item.optBoolean("pinned", false));
                map.put("sortOrder", item.optInt("sortOrder", 0));
                ProxyConfig parsed = parseRealtimeProxyMap(map, idx++);
                if (parsed != null) {
                    list.add(parsed);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed to parse Realtime Database proxies JSON", e);
        }
        return list;
    }

    @Nullable
    private static ProxyConfig parseRealtimeProxyMap(@NonNull Map<String, Object> map, int index) {
        String host = asString(map.get("host")).trim();
        int port = asInt(map.get("port"), 0);
        if (host.isEmpty() || port < 1 || port > 65535) {
            return null;
        }
        ProxyConfig proxy = new ProxyConfig();
        proxy.setId(-1000L - index);
        proxy.setName(asString(map.get("name")));
        proxy.setProtocol(ProxyConfig.Protocol.fromString(asString(map.get("protocol"))));
        proxy.setHost(host);
        proxy.setPort(port);
        proxy.setAuthMethod(ProxyConfig.AuthMethod.fromString(asString(map.get("authMethod"))));
        proxy.setUsername(asString(map.get("username")));
        proxy.setPassword(asString(map.get("password")));
        proxy.setDnsMode(ProxyConfig.DnsMode.fromString(asString(map.get("dnsMode"))));
        proxy.setCustomDns(asString(map.get("customDns")));
        proxy.setEnabled(asBoolean(map.get("enabled"), true));
        proxy.setPinned(asBoolean(map.get("pinned"), false));
        proxy.setSortOrder(asInt(map.get("sortOrder"), 0));
        proxy.setLatencyMs(ProxyConfig.LATENCY_UNTESTED);
        return proxy;
    }

    /**
     * Merges proxies loaded from Cloud with matching local SQLite proxies so status/latency,
     * local ID, exit IP, and pin state stay accurate while keeping cloud-only entries visible.
     */
    @NonNull
    public static List<ProxyConfig> mergeCloudWithLocalTelemetry(
            @Nullable List<ProxyConfig> cloudProxies,
            @Nullable List<ProxyConfig> localProxies) {
        if (cloudProxies == null || cloudProxies.isEmpty()) {
            return Collections.emptyList();
        }
        Map<String, ProxyConfig> localByKey = new HashMap<>();
        if (localProxies != null) {
            for (ProxyConfig local : localProxies) {
                if (local != null) {
                    localByKey.put(buildProxyDocKey(local), local);
                }
            }
        }
        List<ProxyConfig> merged = new ArrayList<>(cloudProxies.size());
        for (int i = 0; i < cloudProxies.size(); i++) {
            ProxyConfig cloud = cloudProxies.get(i);
            if (cloud == null) {
                continue;
            }
            ProxyConfig item = cloud.copy();
            ProxyConfig local = localByKey.get(buildProxyDocKey(cloud));
            if (local != null) {
                item.setId(local.getId());
                item.setLatencyMs(local.getLatencyMs());
                item.setExitIp(local.getExitIp());
                item.setCountry(local.getCountry());
                item.setLastCheckedAt(local.getLastCheckedAt());
                item.setFailCount(local.getFailCount());
                item.setPinned(local.isPinned());
                item.setPinnedAt(local.getPinnedAt());
            } else if (item.getId() >= 0) {
                item.setId(-1000L - i);
            }
            merged.add(item);
        }
        sortCloudProxies(merged);
        return merged;
    }

    private static void sortCloudProxies(@NonNull List<ProxyConfig> list) {
        Collections.sort(list, Comparator
                .comparing(ProxyConfig::isPinned, Comparator.reverseOrder())
                .thenComparingInt(ProxyConfig::getSortOrder)
                .thenComparing(ProxyConfig::getDisplayTitle, String.CASE_INSENSITIVE_ORDER));
    }

    @NonNull
    private static String asString(@Nullable Object value) {
        return value != null ? String.valueOf(value) : "";
    }

    private static int asInt(@Nullable Object value, int fallback) {
        if (value instanceof Number) {
            return ((Number) value).intValue();
        }
        if (value != null) {
            try {
                return Integer.parseInt(String.valueOf(value).trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return fallback;
    }

    private static boolean asBoolean(@Nullable Object value, boolean fallback) {
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        if (value != null) {
            return Boolean.parseBoolean(String.valueOf(value).trim());
        }
        return fallback;
    }

    @NonNull
    private static String readStream(@Nullable InputStream stream) {
        if (stream == null) {
            return "";
        }
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line);
            }
            return sb.toString();
        } catch (Exception ignored) {
            return "";
        }
    }

    @NonNull
    private static String readErrorBody(@NonNull HttpURLConnection conn) {
        return readStream(conn.getErrorStream());
    }

    private static boolean isPermissionDeniedError(@Nullable Throwable error) {
        Throwable cur = error;
        while (cur != null) {
            if (cur instanceof DatabaseException) {
                String msg = cur.getMessage();
                if (msg != null && msg.toLowerCase(Locale.ROOT).contains("permission denied")) {
                    return true;
                }
            }
            String msg = cur.getMessage();
            if (msg != null && msg.toLowerCase(Locale.ROOT).contains("permission_denied")) {
                return true;
            }
            cur = cur.getCause();
        }
        return false;
    }

    private static final class RealtimeRestException extends Exception {
        final int statusCode;

        RealtimeRestException(int statusCode, String message) {
            super(message);
            this.statusCode = statusCode;
        }
    }

    @VisibleForTesting
    public static boolean hasActiveNetworkConnection(@NonNull Context context) {
        try {
            ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return true;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Network active = cm.getActiveNetwork();
                if (active == null) {
                    return false;
                }
                NetworkCapabilities caps = cm.getNetworkCapabilities(active);
                return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
            }
            @SuppressWarnings("deprecation")
            NetworkInfo info = cm.getActiveNetworkInfo();
            return info != null && info.isConnected();
        } catch (Exception e) {
            return true;
        }
    }

    @VisibleForTesting
    @NonNull
    public static String buildProxyDocKey(@NonNull ProxyConfig proxy) {
        String signature = proxy.getProtocol().name()
                + "|" + proxy.getHost().toLowerCase(Locale.ROOT)
                + "|" + proxy.getPort()
                + "|" + proxy.getAuthMethod().name()
                + "|" + proxy.getUsername();

        String rawPrefix = (proxy.getProtocol().name() + "_" + proxy.getHost() + "_" + proxy.getPort())
                .replaceAll("[^a-zA-Z0-9_\\-]", "_");
        if (rawPrefix.length() > 72) {
            rawPrefix = rawPrefix.substring(0, 72);
        }
        String hash = shortSha256(signature);
        String key = rawPrefix + "_" + hash;
        return key.isEmpty() ? "proxy_" + hash : key;
    }

    @VisibleForTesting
    @NonNull
    public static Map<String, Object> buildRealtimeUserPayload(
            @NonNull String uid,
            @Nullable List<ProxyConfig> proxies,
            boolean restServerTimestamp) {
        Map<String, Object> proxiesMap = new LinkedHashMap<>();
        if (proxies != null) {
            for (ProxyConfig local : proxies) {
                if (local == null || local.getHost().trim().isEmpty()
                        || local.getPort() < 1 || local.getPort() > 65535) {
                    continue;
                }
                String key = buildProxyDocKey(local);
                proxiesMap.put(key, buildRealtimeProxyMap(local, restServerTimestamp));
            }
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("userId", uid);
        root.put("proxyCount", Math.max(0, Math.min(5000, proxiesMap.size())));
        root.put("updatedAt", realtimeTimestampToken(restServerTimestamp));
        if (!proxiesMap.isEmpty()) {
            root.put("proxies", proxiesMap);
        }
        return root;
    }

    @VisibleForTesting
    @NonNull
    public static Map<String, Object> buildRealtimeProxyMap(
            @NonNull ProxyConfig proxy,
            boolean restServerTimestamp) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("name", truncate(proxy.getName(), 120));
        map.put("protocol", proxy.getProtocol().name());
        map.put("host", truncate(proxy.getHost(), 255));
        map.put("port", Math.max(1, Math.min(65535, proxy.getPort())));
        map.put("authMethod", proxy.getAuthMethod().name());
        map.put("username", truncate(proxy.getUsername(), 160));
        map.put("password", truncate(proxy.getPassword(), 256));
        map.put("dnsMode", proxy.getDnsMode().name());
        map.put("customDns", truncate(proxy.getCustomDns(), 256));
        map.put("enabled", proxy.isEnabled());
        map.put("pinned", proxy.isPinned());
        map.put("sortOrder", Math.max(0, Math.min(100_000, proxy.getSortOrder())));
        map.put("updatedAt", realtimeTimestampToken(restServerTimestamp));
        return map;
    }

    @NonNull
    private static Object realtimeTimestampToken(boolean restServerTimestamp) {
        if (restServerTimestamp) {
            Map<String, String> restSv = new HashMap<>(1);
            restSv.put(".sv", "timestamp");
            return restSv;
        }
        return ServerValue.TIMESTAMP;
    }

    private static int extractProxyCount(@NonNull Map<String, Object> root) {
        Object countObj = root.get("proxyCount");
        return countObj instanceof Number ? ((Number) countObj).intValue() : 0;
    }

    @VisibleForTesting
    @NonNull
    public static Map<String, Object> buildUserSummaryMap(@NonNull String uid, int proxyCount) {
        Map<String, Object> map = new HashMap<>();
        map.put("userId", uid);
        map.put("proxyCount", Math.max(0, Math.min(5000, proxyCount)));
        map.put("updatedAt", FieldValue.serverTimestamp());
        return map;
    }

    @VisibleForTesting
    @NonNull
    public static Map<String, Object> buildCloudProxyMap(@NonNull ProxyConfig proxy) {
        Map<String, Object> map = new HashMap<>();
        map.put("name", truncate(proxy.getName(), 120));
        map.put("protocol", proxy.getProtocol().name());
        map.put("host", truncate(proxy.getHost(), 255));
        map.put("port", Math.max(1, Math.min(65535, proxy.getPort())));
        map.put("authMethod", proxy.getAuthMethod().name());
        map.put("username", truncate(proxy.getUsername(), 160));
        map.put("password", truncate(proxy.getPassword(), 256));
        map.put("dnsMode", proxy.getDnsMode().name());
        map.put("customDns", truncate(proxy.getCustomDns(), 256));
        map.put("enabled", proxy.isEnabled());
        map.put("sortOrder", Math.max(0, Math.min(100_000, proxy.getSortOrder())));
        map.put("updatedAt", FieldValue.serverTimestamp());
        return map;
    }

    @NonNull
    private static String shortSha256(@NonNull String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(16);
            for (int i = 0; i < 8 && i < digest.length; i++) {
                sb.append(String.format(Locale.ROOT, "%02x", digest[i] & 0xFF));
            }
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(input.hashCode());
        }
    }

    @NonNull
    private static String truncate(@Nullable String val, int maxLen) {
        if (val == null) {
            return "";
        }
        String trimmed = val.trim();
        return trimmed.length() <= maxLen ? trimmed : trimmed.substring(0, maxLen);
    }
}
