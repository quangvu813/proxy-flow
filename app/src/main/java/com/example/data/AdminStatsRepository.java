package com.example.data;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import com.example.R;
import com.example.ads.AdsConfigManager;
import com.example.auth.AdminConfig;
import com.example.auth.GoogleAuthManager;
import com.google.android.gms.tasks.Tasks;
import com.google.firebase.Timestamp;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.FirebaseFirestoreException;
import com.google.firebase.firestore.QuerySnapshot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Fetches live Firebase Firestore statistics for authorized Admin users.
 */
public final class AdminStatsRepository {

    private static final long DAY_MS = 24L * 60L * 60L * 1000L;
    private static final ExecutorService STATS_EXECUTOR = Executors.newSingleThreadExecutor();
    private static volatile Handler mainHandler;

    private static void postToMain(@NonNull Runnable runnable) {
        if (mainHandler == null) {
            mainHandler = new Handler(Looper.getMainLooper());
        }
        mainHandler.post(runnable);
    }

    public static final class UserStatsItem {
        private final String uid;
        private final String displayName;
        private final String email;
        private final int proxyCount;
        private final long lastActiveMs;
        private final boolean admin;

        public UserStatsItem(
                String uid,
                String displayName,
                String email,
                int proxyCount,
                long lastActiveMs,
                boolean admin) {
            this.uid = uid;
            this.displayName = displayName;
            this.email = email;
            this.proxyCount = proxyCount;
            this.lastActiveMs = lastActiveMs;
            this.admin = admin;
        }

        public String getUid() { return uid; }
        public String getDisplayName() { return displayName; }
        public String getEmail() { return email; }
        public int getProxyCount() { return proxyCount; }
        public long getLastActiveMs() { return lastActiveMs; }
        public boolean isAdmin() { return admin; }
    }

    public static final class AdminDashboardData {
        private final int totalUsers;
        private final int activeUsers24h;
        private final int totalSyncedProxies;
        private final long fetchedAtMs;
        private final List<UserStatsItem> users;
        private final boolean adsEnabled;

        public AdminDashboardData(
                int totalUsers,
                int activeUsers24h,
                int totalSyncedProxies,
                long fetchedAtMs,
                List<UserStatsItem> users) {
            this(totalUsers, activeUsers24h, totalSyncedProxies, fetchedAtMs, users, true);
        }

        public AdminDashboardData(
                int totalUsers,
                int activeUsers24h,
                int totalSyncedProxies,
                long fetchedAtMs,
                List<UserStatsItem> users,
                boolean adsEnabled) {
            this.totalUsers = totalUsers;
            this.activeUsers24h = activeUsers24h;
            this.totalSyncedProxies = totalSyncedProxies;
            this.fetchedAtMs = fetchedAtMs;
            this.users = users;
            this.adsEnabled = adsEnabled;
        }

        public int getTotalUsers() { return totalUsers; }
        public int getActiveUsers24h() { return activeUsers24h; }
        public int getTotalSyncedProxies() { return totalSyncedProxies; }
        public long getFetchedAtMs() { return fetchedAtMs; }
        public List<UserStatsItem> getUsers() { return users; }
        public boolean isAdsEnabled() { return adsEnabled; }
    }

    public interface StatsCallback {
        void onLoaded(@NonNull AdminDashboardData data);

        void onError(@NonNull String message);
    }

    private AdminStatsRepository() {
    }

    public static void loadDashboardStats(@NonNull Context context, @NonNull StatsCallback callback) {
        Context appCtx = context.getApplicationContext();
        FirebaseUser currentUser = GoogleAuthManager.getCurrentUser(appCtx);
        if (currentUser == null || TextUtils.isEmpty(currentUser.getUid())) {
            AdminConfig.clearCache();
            postToMain(() -> callback.onError(appCtx.getString(R.string.msg_admin_access_denied)));
            return;
        }

        final String currentUid = currentUser.getUid().trim();
        STATS_EXECUTOR.execute(() -> {
            String currentPath = AdminConfig.COLLECTION_ROLES + "/" + currentUid;
            FirebaseFirestore db = CloudSyncManager.getFirestore(appCtx);
            if (db != null) {
                try {
                    DocumentSnapshot myRoleDoc = Tasks.await(
                            db.collection(AdminConfig.COLLECTION_ROLES).document(currentUid).get(),
                            10L,
                            TimeUnit.SECONDS
                    );
                    AdminConfig.RbacAccess access = AdminConfig.RbacAccess.fromDocument(currentUid, myRoleDoc);
                    AdminConfig.cacheAccess(access);
                    if (!access.canAccessAdminDashboard()) {
                        postToMain(() -> callback.onError(appCtx.getString(R.string.msg_admin_access_denied)));
                        return;
                    }

                    currentPath = AdsConfigManager.COLLECTION_APP_CONFIG + "/" + AdsConfigManager.DOC_ADS;
                    boolean adsEnabled = AdsConfigManager.getInstance(appCtx).isAdsEnabled();
                    try {
                        DocumentSnapshot adsDoc = Tasks.await(
                                db.collection(AdsConfigManager.COLLECTION_APP_CONFIG)
                                        .document(AdsConfigManager.DOC_ADS)
                                        .get(),
                                10L,
                                TimeUnit.SECONDS
                        );
                        if (adsDoc.exists()) {
                            Boolean rawAds = adsDoc.getBoolean(AdsConfigManager.FIELD_ADS_ENABLED);
                            if (rawAds != null) {
                                adsEnabled = rawAds;
                                AdsConfigManager.getInstance(appCtx).updateFromRemoteSnapshot(adsEnabled);
                            }
                        }
                    } catch (Exception adsReadError) {
                        if (FirestoreErrorHelper.isTransientRetryable(adsReadError)) {
                            throw adsReadError;
                        }
                        FirestoreErrorHelper.handleFirestoreError(
                                adsReadError,
                                FirestoreErrorHelper.OperationType.GET,
                                currentPath
                        );
                    }

                    Map<String, AdminConfig.RbacAccess> rolesByUid = new HashMap<>();
                    rolesByUid.put(currentUid, access);
                    List<UserStatsItem> userItems = new ArrayList<>();

                    try {
                        if (access.isAdmin()) {
                            currentPath = AdminConfig.COLLECTION_ROLES;
                            QuerySnapshot rolesSnapshot = Tasks.await(
                                    db.collection(AdminConfig.COLLECTION_ROLES).get(),
                                    10L,
                                    TimeUnit.SECONDS
                            );
                            for (DocumentSnapshot roleDoc : rolesSnapshot.getDocuments()) {
                                String roleUid = nonNull(roleDoc.getString("userId"), roleDoc.getId());
                                AdminConfig.RbacAccess parsedRole = AdminConfig.RbacAccess.fromDocument(roleUid, roleDoc);
                                rolesByUid.put(roleUid, parsedRole);
                            }
                        }

                        currentPath = "users";
                        QuerySnapshot usersSnapshot = Tasks.await(
                                db.collection("users").get(),
                                10L,
                                TimeUnit.SECONDS
                        );
                        for (DocumentSnapshot doc : usersSnapshot.getDocuments()) {
                            String uid = nonNull(doc.getString("userId"), doc.getId());
                            AdminConfig.RbacAccess userRole = rolesByUid.get(uid);
                            boolean isDashboardRole = userRole != null && userRole.canAccessAdminDashboard();
                            userItems.add(parseUserDoc(doc, isDashboardRole));
                        }
                    } catch (Exception statsError) {
                        if (FirestoreErrorHelper.isTransientRetryable(statsError)) {
                            throw statsError;
                        }
                        FirestoreErrorHelper.handleFirestoreError(
                                statsError,
                                FirestoreErrorHelper.OperationType.LIST,
                                currentPath
                        );
                    }

                    AdminDashboardData dashboardData = aggregateStats(
                            userItems,
                            System.currentTimeMillis(),
                            adsEnabled
                    );
                    postToMain(() -> callback.onLoaded(dashboardData));
                    return;
                } catch (Exception e) {
                    Throwable root = FirestoreErrorHelper.unwrapRootCause(e);
                    if (root instanceof FirebaseFirestoreException
                            && ((FirebaseFirestoreException) root).getCode() == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                        AdminConfig.clearCache();
                        postToMain(() -> callback.onError(appCtx.getString(R.string.msg_admin_access_denied)));
                        return;
                    }
                    if (!FirestoreErrorHelper.isTransientRetryable(e)) {
                        FirestoreErrorHelper.handleFirestoreError(
                                e,
                                FirestoreErrorHelper.OperationType.GET,
                                currentPath
                        );
                        String friendly = FirestoreErrorHelper.getFriendlyErrorMessage(appCtx, e);
                        postToMain(() -> callback.onError(friendly));
                        return;
                    }
                }
            }

            loadDashboardStatsViaRest(appCtx, currentUser, currentUid, callback);
        });
    }

    private static void loadDashboardStatsViaRest(
            @NonNull Context appCtx,
            @NonNull FirebaseUser currentUser,
            @NonNull String currentUid,
            @NonNull StatsCallback callback) {
        String currentPath = AdminConfig.COLLECTION_ROLES + "/" + currentUid;
        try {
            FirestoreRestClient.RestDocument myRoleDoc =
                    FirestoreRestClient.getDocument(appCtx, currentUser, currentPath);
            AdminConfig.RbacAccess access = AdminConfig.RbacAccess.fromRestDocument(currentUid, myRoleDoc);
            AdminConfig.cacheAccess(access);
            if (!access.canAccessAdminDashboard()) {
                postToMain(() -> callback.onError(appCtx.getString(R.string.msg_admin_access_denied)));
                return;
            }

            currentPath = AdsConfigManager.COLLECTION_APP_CONFIG + "/" + AdsConfigManager.DOC_ADS;
            boolean adsEnabled = AdsConfigManager.getInstance(appCtx).isAdsEnabled();
            try {
                FirestoreRestClient.RestDocument adsDoc =
                        FirestoreRestClient.getDocument(appCtx, currentUser, currentPath);
                if (adsDoc.exists()) {
                    Boolean rawAds = adsDoc.getBoolean(AdsConfigManager.FIELD_ADS_ENABLED);
                    if (rawAds != null) {
                        adsEnabled = rawAds;
                        AdsConfigManager.getInstance(appCtx).updateFromRemoteSnapshot(adsEnabled);
                    }
                }
            } catch (Exception adsReadError) {
                FirestoreErrorHelper.handleFirestoreError(
                        adsReadError,
                        FirestoreErrorHelper.OperationType.GET,
                        currentPath
                );
            }

            Map<String, AdminConfig.RbacAccess> rolesByUid = new HashMap<>();
            rolesByUid.put(currentUid, access);
            List<UserStatsItem> userItems = new ArrayList<>();

            try {
                if (access.isAdmin()) {
                    currentPath = AdminConfig.COLLECTION_ROLES;
                    List<FirestoreRestClient.RestDocument> roleDocs =
                            FirestoreRestClient.listDocuments(appCtx, currentUser, currentPath);
                    for (FirestoreRestClient.RestDocument roleDoc : roleDocs) {
                        String roleUid = nonNull(roleDoc.getString("userId"), roleDoc.getId());
                        rolesByUid.put(roleUid, AdminConfig.RbacAccess.fromRestDocument(roleUid, roleDoc));
                    }
                }

                currentPath = "users";
                List<FirestoreRestClient.RestDocument> userDocs =
                        FirestoreRestClient.listDocuments(appCtx, currentUser, currentPath);
                for (FirestoreRestClient.RestDocument doc : userDocs) {
                    String uid = nonNull(doc.getString("userId"), doc.getId());
                    AdminConfig.RbacAccess userRole = rolesByUid.get(uid);
                    boolean isDashboardRole = userRole != null && userRole.canAccessAdminDashboard();
                    userItems.add(parseUserDocFromRest(doc, isDashboardRole));
                }
            } catch (Exception statsError) {
                FirestoreErrorHelper.handleFirestoreError(
                        statsError,
                        FirestoreErrorHelper.OperationType.LIST,
                        currentPath
                );
            }

            AdminDashboardData dashboardData = aggregateStats(
                    userItems,
                    System.currentTimeMillis(),
                    adsEnabled
            );
            postToMain(() -> callback.onLoaded(dashboardData));
        } catch (Exception restErr) {
            Throwable root = FirestoreErrorHelper.unwrapRootCause(restErr);
            if (root instanceof FirebaseFirestoreException
                    && ((FirebaseFirestoreException) root).getCode() == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                AdminConfig.clearCache();
                postToMain(() -> callback.onError(appCtx.getString(R.string.msg_admin_access_denied)));
                return;
            }
            FirestoreErrorHelper.handleFirestoreError(
                    restErr,
                    FirestoreErrorHelper.OperationType.GET,
                    currentPath
            );
            String friendly = FirestoreErrorHelper.getFriendlyErrorMessage(appCtx, restErr);
            postToMain(() -> callback.onError(friendly));
        }
    }

    @VisibleForTesting
    @NonNull
    public static AdminDashboardData aggregateStats(
            @NonNull List<UserStatsItem> users,
            long nowMs) {
        return aggregateStats(users, nowMs, true);
    }

    @VisibleForTesting
    @NonNull
    public static AdminDashboardData aggregateStats(
            @NonNull List<UserStatsItem> users,
            long nowMs,
            boolean adsEnabled) {
        long cutoff24h = nowMs - DAY_MS;

        int active24h = 0;
        int totalProxies = 0;

        for (UserStatsItem u : users) {
            if (u.getLastActiveMs() >= cutoff24h) {
                active24h++;
            }
            totalProxies += Math.max(0, u.getProxyCount());
        }

        List<UserStatsItem> sortedUsers = new ArrayList<>(users);
        Collections.sort(sortedUsers, (a, b) -> Long.compare(b.getLastActiveMs(), a.getLastActiveMs()));

        return new AdminDashboardData(
                sortedUsers.size(),
                active24h,
                totalProxies,
                nowMs,
                Collections.unmodifiableList(sortedUsers),
                adsEnabled
        );
    }

    private static UserStatsItem parseUserDoc(@NonNull DocumentSnapshot doc, boolean isDashboardAdmin) {
        String uid = nonNull(doc.getString("userId"), doc.getId());
        String displayName = nonNull(doc.getString("displayName"), "");
        String email = nonNull(doc.getString("email"), "");
        int proxyCount = getInt(doc, "proxyCount");

        long updatedMs = getTimestampMs(doc, "updatedAt");
        long lastSyncMs = getTimestampMs(doc, "lastSyncAt");
        long lastActiveMs = Math.max(updatedMs, lastSyncMs);

        return new UserStatsItem(
                uid,
                displayName,
                email,
                proxyCount,
                lastActiveMs,
                isDashboardAdmin
        );
    }

    private static UserStatsItem parseUserDocFromRest(
            @NonNull FirestoreRestClient.RestDocument doc,
            boolean isDashboardAdmin) {
        String uid = nonNull(doc.getString("userId"), doc.getId());
        String displayName = nonNull(doc.getString("displayName"), "");
        String email = nonNull(doc.getString("email"), "");
        int proxyCount = doc.getInt("proxyCount");

        long updatedMs = doc.getTimestampMs("updatedAt");
        long lastSyncMs = doc.getTimestampMs("lastSyncAt");
        long lastActiveMs = Math.max(updatedMs, lastSyncMs);

        return new UserStatsItem(
                uid,
                displayName,
                email,
                proxyCount,
                lastActiveMs,
                isDashboardAdmin
        );
    }

    private static int getInt(@NonNull DocumentSnapshot doc, @NonNull String key) {
        Object val = doc.get(key);
        return val instanceof Number ? Math.max(0, ((Number) val).intValue()) : 0;
    }

    private static long getTimestampMs(@NonNull DocumentSnapshot doc, @NonNull String key) {
        Timestamp ts = doc.getTimestamp(key, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE);
        return ts != null ? ts.toDate().getTime() : 0L;
    }

    @NonNull
    private static String nonNull(@Nullable String val, @NonNull String fallback) {
        return val != null && !val.trim().isEmpty() ? val.trim() : fallback;
    }
}
