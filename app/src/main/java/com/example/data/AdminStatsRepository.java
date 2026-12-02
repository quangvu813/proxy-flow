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

        public boolean isActiveWithin24h(long nowMs) {
            return lastActiveMs > 0L && lastActiveMs >= nowMs - DAY_MS;
        }
    }

    public static final class AdminRoleItem {
        private final String uid;
        private final String displayName;
        private final String email;
        private final String role;
        private final boolean active;
        private final List<String> permissions;
        private final int proxyCount;
        private final long lastActiveMs;

        public AdminRoleItem(
                @NonNull String uid,
                @NonNull String displayName,
                @NonNull String email,
                @NonNull String role,
                boolean active,
                @NonNull List<String> permissions,
                int proxyCount,
                long lastActiveMs) {
            this.uid = uid;
            this.displayName = displayName;
            this.email = email;
            this.role = role;
            this.active = active;
            this.permissions = Collections.unmodifiableList(new ArrayList<>(permissions));
            this.proxyCount = Math.max(0, proxyCount);
            this.lastActiveMs = lastActiveMs;
        }

        @NonNull public String getUid() { return uid; }
        @NonNull public String getDisplayName() { return displayName; }
        @NonNull public String getEmail() { return email; }
        @NonNull public String getRole() { return role; }
        public boolean isActive() { return active; }
        @NonNull public List<String> getPermissions() { return permissions; }
        public int getProxyCount() { return proxyCount; }
        public long getLastActiveMs() { return lastActiveMs; }
    }

    public static final class AdminDashboardData {
        private final int totalUsers;
        private final int activeUsers24h;
        private final int totalSyncedProxies;
        private final long fetchedAtMs;
        private final List<UserStatsItem> users;
        private final List<AdminRoleItem> adminRoles;
        private final boolean adsEnabled;

        public AdminDashboardData(
                int totalUsers,
                int activeUsers24h,
                int totalSyncedProxies,
                long fetchedAtMs,
                List<UserStatsItem> users) {
            this(totalUsers, activeUsers24h, totalSyncedProxies, fetchedAtMs, users, Collections.emptyList(), true);
        }

        public AdminDashboardData(
                int totalUsers,
                int activeUsers24h,
                int totalSyncedProxies,
                long fetchedAtMs,
                List<UserStatsItem> users,
                boolean adsEnabled) {
            this(totalUsers, activeUsers24h, totalSyncedProxies, fetchedAtMs, users, Collections.emptyList(), adsEnabled);
        }

        public AdminDashboardData(
                int totalUsers,
                int activeUsers24h,
                int totalSyncedProxies,
                long fetchedAtMs,
                @NonNull List<UserStatsItem> users,
                @NonNull List<AdminRoleItem> adminRoles,
                boolean adsEnabled) {
            this.totalUsers = totalUsers;
            this.activeUsers24h = activeUsers24h;
            this.totalSyncedProxies = totalSyncedProxies;
            this.fetchedAtMs = fetchedAtMs;
            this.users = users;
            this.adminRoles = adminRoles;
            this.adsEnabled = adsEnabled;
        }

        public int getTotalUsers() { return totalUsers; }
        public int getActiveUsers24h() { return activeUsers24h; }
        public int getOfflineUsersCount() { return Math.max(0, totalUsers - activeUsers24h); }
        public int getTotalSyncedProxies() { return totalSyncedProxies; }
        public long getFetchedAtMs() { return fetchedAtMs; }
        @NonNull public List<UserStatsItem> getUsers() { return users; }
        @NonNull public List<AdminRoleItem> getAdminRoles() { return adminRoles; }
        public boolean isAdsEnabled() { return adsEnabled; }

        public int getActiveAdminCount() {
            int count = 0;
            for (AdminRoleItem item : adminRoles) {
                if (item.isActive()) {
                    count++;
                }
            }
            return count;
        }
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

                    List<AdminRoleItem> adminRoleItems = buildAdminRoleItems(rolesByUid, userItems);
                    AdminDashboardData dashboardData = aggregateStats(
                            userItems,
                            adminRoleItems,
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

            List<AdminRoleItem> adminRoleItems = buildAdminRoleItems(rolesByUid, userItems);
            AdminDashboardData dashboardData = aggregateStats(
                    userItems,
                    adminRoleItems,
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
        return aggregateStats(users, Collections.emptyList(), nowMs, true);
    }

    @VisibleForTesting
    @NonNull
    public static AdminDashboardData aggregateStats(
            @NonNull List<UserStatsItem> users,
            long nowMs,
            boolean adsEnabled) {
        return aggregateStats(users, Collections.emptyList(), nowMs, adsEnabled);
    }

    @VisibleForTesting
    @NonNull
    public static AdminDashboardData aggregateStats(
            @NonNull List<UserStatsItem> users,
            @NonNull List<AdminRoleItem> adminRoles,
            long nowMs,
            boolean adsEnabled) {
        int active24h = 0;
        int totalProxies = 0;

        for (UserStatsItem u : users) {
            if (u.isActiveWithin24h(nowMs)) {
                active24h++;
            }
            totalProxies += Math.max(0, u.getProxyCount());
        }

        List<UserStatsItem> sortedUsers = new ArrayList<>(users);
        Collections.sort(sortedUsers, (a, b) -> {
            int timeCmp = Long.compare(b.getLastActiveMs(), a.getLastActiveMs());
            return timeCmp != 0 ? timeCmp : a.getUid().compareTo(b.getUid());
        });

        List<AdminRoleItem> sortedRoles = new ArrayList<>(adminRoles);
        Collections.sort(sortedRoles, (a, b) -> {
            int activeCmp = Boolean.compare(b.isActive(), a.isActive());
            if (activeCmp != 0) {
                return activeCmp;
            }
            int roleCmp = Integer.compare(rolePriority(a.getRole()), rolePriority(b.getRole()));
            if (roleCmp != 0) {
                return roleCmp;
            }
            int timeCmp = Long.compare(b.getLastActiveMs(), a.getLastActiveMs());
            return timeCmp != 0 ? timeCmp : a.getUid().compareTo(b.getUid());
        });

        return new AdminDashboardData(
                sortedUsers.size(),
                active24h,
                totalProxies,
                nowMs,
                Collections.unmodifiableList(sortedUsers),
                Collections.unmodifiableList(sortedRoles),
                adsEnabled
        );
    }

    @VisibleForTesting
    @NonNull
    public static List<AdminRoleItem> buildAdminRoleItems(
            @NonNull Map<String, AdminConfig.RbacAccess> rolesByUid,
            @NonNull List<UserStatsItem> userItems) {
        Map<String, UserStatsItem> usersByUid = new HashMap<>();
        for (UserStatsItem u : userItems) {
            if (u.getUid() != null && !u.getUid().isEmpty()) {
                usersByUid.put(u.getUid(), u);
            }
        }
        List<AdminRoleItem> result = new ArrayList<>();
        for (Map.Entry<String, AdminConfig.RbacAccess> entry : rolesByUid.entrySet()) {
            String uid = entry.getKey();
            AdminConfig.RbacAccess access = entry.getValue();
            if (uid == null || uid.isEmpty() || access == null) {
                continue;
            }
            UserStatsItem matchedUser = usersByUid.get(uid);
            String displayName = matchedUser != null ? matchedUser.getDisplayName() : "";
            String email = matchedUser != null ? matchedUser.getEmail() : "";
            int proxyCount = matchedUser != null ? matchedUser.getProxyCount() : 0;
            long lastActiveMs = matchedUser != null ? matchedUser.getLastActiveMs() : 0L;

            List<String> perms = new ArrayList<>(access.getPermissions());
            Collections.sort(perms);

            result.add(new AdminRoleItem(
                    uid,
                    displayName,
                    email,
                    access.getRole(),
                    access.isActive(),
                    perms,
                    proxyCount,
                    lastActiveMs
            ));
        }
        return result;
    }

    public static final int USER_FILTER_ALL = 0;
    public static final int USER_FILTER_USING = 1;
    public static final int USER_FILTER_OFFLINE = 2;

    public static final int ROLE_FILTER_ALL = 0;
    public static final int ROLE_FILTER_ACTIVE = 1;
    public static final int ROLE_FILTER_DISABLED = 2;

    @NonNull
    public static List<UserStatsItem> filterUsers(
            @NonNull List<UserStatsItem> users,
            int filterMode,
            @Nullable String rawQuery,
            long nowMs) {
        String query = rawQuery != null ? rawQuery.trim().toLowerCase(java.util.Locale.ROOT) : "";
        List<UserStatsItem> filtered = new ArrayList<>();
        for (UserStatsItem item : users) {
            boolean active = item.isActiveWithin24h(nowMs);
            if (filterMode == USER_FILTER_USING && !active) {
                continue;
            }
            if (filterMode == USER_FILTER_OFFLINE && active) {
                continue;
            }
            if (!query.isEmpty()) {
                String hay = (safeLower(item.getDisplayName()) + " "
                        + safeLower(item.getEmail()) + " "
                        + safeLower(item.getUid()));
                if (!hay.contains(query)) {
                    continue;
                }
            }
            filtered.add(item);
        }
        return filtered;
    }

    @NonNull
    public static List<AdminRoleItem> filterAdminRoles(
            @NonNull List<AdminRoleItem> roles,
            int filterMode) {
        if (filterMode == ROLE_FILTER_ALL) {
            return new ArrayList<>(roles);
        }
        List<AdminRoleItem> filtered = new ArrayList<>();
        for (AdminRoleItem item : roles) {
            if (filterMode == ROLE_FILTER_ACTIVE && item.isActive()) {
                filtered.add(item);
            } else if (filterMode == ROLE_FILTER_DISABLED && !item.isActive()) {
                filtered.add(item);
            }
        }
        return filtered;
    }

    @NonNull
    private static String safeLower(@Nullable String value) {
        return value != null ? value.trim().toLowerCase(java.util.Locale.ROOT) : "";
    }

    private static int rolePriority(@Nullable String role) {
        if (AdminConfig.ROLE_ADMIN.equalsIgnoreCase(role)) {
            return 0;
        }
        if (AdminConfig.ROLE_MODERATOR.equalsIgnoreCase(role)) {
            return 1;
        }
        if (AdminConfig.ROLE_VIEWER.equalsIgnoreCase(role)) {
            return 2;
        }
        return 3;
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
