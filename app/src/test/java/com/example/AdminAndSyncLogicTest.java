package com.example;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.example.auth.AdminConfig;
import com.example.auth.AdminConfig.RbacAccess;
import com.example.data.AdminStatsRepository;
import com.example.data.AdminStatsRepository.AdminDashboardData;
import com.example.data.AdminStatsRepository.UserStatsItem;
import com.example.data.CloudSyncManager;
import com.example.model.ProxyConfig;

import org.junit.After;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class AdminAndSyncLogicTest {

    @After
    public void tearDown() {
        AdminConfig.clearCache();
    }

    @Test
    public void rbacAccess_evaluatesFirestoreRolesAndGranularPermissionsWithoutHardcoding() {
        RbacAccess admin = RbacAccess.fromRaw("uid_admin", "ADMIN", Collections.emptyList());
        assertTrue(admin.isAdmin());
        assertTrue(admin.canAccessAdminDashboard());
        assertTrue(admin.hasPermission(AdminConfig.PERM_ADMIN_USERS_LIST));
        assertTrue(admin.hasPermission(AdminConfig.PERM_ADMIN_ROLES_MANAGE));

        RbacAccess moderator = RbacAccess.fromRaw(
                "uid_mod",
                "moderator",
                Arrays.asList(
                        AdminConfig.PERM_ADMIN_DASHBOARD_VIEW,
                        AdminConfig.PERM_ADMIN_USERS_LIST
                )
        );
        assertFalse(moderator.isAdmin());
        assertTrue(moderator.canAccessAdminDashboard());
        assertTrue(moderator.hasPermission(AdminConfig.PERM_ADMIN_USERS_LIST));
        assertFalse(moderator.hasPermission(AdminConfig.PERM_ADMIN_ROLES_MANAGE));

        RbacAccess regularUser = RbacAccess.fromRaw("uid_user", "user", Collections.emptyList());
        assertFalse(regularUser.isAdmin());
        assertFalse(regularUser.canAccessAdminDashboard());
        assertFalse(regularUser.hasPermission(AdminConfig.PERM_ADMIN_DASHBOARD_VIEW));

        RbacAccess inactiveAdmin = RbacAccess.fromRaw("uid_inactive_admin", "admin", false, Collections.emptyList());
        assertFalse(inactiveAdmin.isActive());
        assertFalse(inactiveAdmin.isAdmin());
        assertFalse(inactiveAdmin.canAccessAdminDashboard());
        assertFalse(inactiveAdmin.hasPermission(AdminConfig.PERM_ADMIN_DASHBOARD_VIEW));
        assertFalse(inactiveAdmin.hasPermission(AdminConfig.PERM_ADMIN_ROLES_MANAGE));

        RbacAccess missingRole = RbacAccess.none("uid_none");
        assertFalse(missingRole.canAccessAdminDashboard());
    }

    @Test
    public void adminConfig_cachesAndClearsDynamicRbacRoles() {
        AdminConfig.clearCache();
        assertFalse(AdminConfig.getCachedAccess("uid_dynamic_1").canAccessAdminDashboard());

        AdminConfig.seedAccessForTesting(
                "uid_dynamic_1",
                AdminConfig.ROLE_ADMIN,
                Collections.singletonList(AdminConfig.PERM_ADMIN_DASHBOARD_VIEW)
        );
        assertTrue(AdminConfig.getCachedAccess("uid_dynamic_1").canAccessAdminDashboard());

        AdminConfig.seedAccessForTesting(
                "uid_dynamic_inactive",
                AdminConfig.ROLE_ADMIN,
                false,
                Collections.singletonList(AdminConfig.PERM_ADMIN_DASHBOARD_VIEW)
        );
        assertFalse(AdminConfig.getCachedAccess("uid_dynamic_inactive").isAdmin());
        assertFalse(AdminConfig.getCachedAccess("uid_dynamic_inactive").canAccessAdminDashboard());

        AdminConfig.clearCache();
        assertFalse(AdminConfig.getCachedAccess("uid_dynamic_1").canAccessAdminDashboard());
    }

    @Test
    public void adminStatsRepository_aggregatesMinimalUsersAccurately() {
        long now = 1_750_000_000_000L;
        List<UserStatsItem> users = Arrays.asList(
                new UserStatsItem("rbac_admin_1", "", "", 5, now - 3600_000L, true),
                new UserStatsItem("user_2", "", "", 2, now - 100_000_000L, false)
        );

        AdminDashboardData data = AdminStatsRepository.aggregateStats(users, now);

        assertEquals(2, data.getTotalUsers());
        assertEquals(1, data.getActiveUsers24h());
        assertEquals(7, data.getTotalSyncedProxies());
        assertEquals("rbac_admin_1", data.getUsers().get(0).getUid());
    }

    @Test
    public void cloudSyncManager_buildsMinimalUserSummaryAndProxyPayloadsWithoutRedundantFields() {
        Map<String, Object> userSummary = CloudSyncManager.buildUserSummaryMap("uid_abc", 4);
        assertEquals(
                new HashSet<>(Arrays.asList("userId", "proxyCount", "updatedAt")),
                userSummary.keySet()
        );
        assertEquals("uid_abc", userSummary.get("userId"));
        assertEquals(4, userSummary.get("proxyCount"));

        ProxyConfig p = new ProxyConfig();
        p.setName("SG Node");
        p.setProtocol(ProxyConfig.Protocol.SOCKS5);
        p.setHost("proxy.example.com");
        p.setPort(1080);
        p.setAuthMethod(ProxyConfig.AuthMethod.USER_PASS);
        p.setUsername("u1");
        p.setPassword("p1");
        p.setDnsMode(ProxyConfig.DnsMode.CLOUDFLARE);
        p.setCustomDns("");
        p.setEnabled(true);
        p.setLatencyMs(45L);
        p.setExitIp("1.2.3.4");
        p.setCountry("SG");
        p.setSortOrder(1);

        Map<String, Object> proxyMap = CloudSyncManager.buildCloudProxyMap(p);
        Set<String> expectedProxyKeys = new HashSet<>(Arrays.asList(
                "name", "protocol", "host", "port", "authMethod", "username",
                "password", "dnsMode", "customDns", "enabled", "sortOrder", "updatedAt"
        ));
        assertEquals(expectedProxyKeys, proxyMap.keySet());
        assertFalse(proxyMap.containsKey("latencyMs"));
        assertFalse(proxyMap.containsKey("exitIp"));
        assertFalse(proxyMap.containsKey("country"));
        assertFalse(proxyMap.containsKey("createdAt"));

        String key1 = CloudSyncManager.buildProxyDocKey(p);
        String key2 = CloudSyncManager.buildProxyDocKey(p);

        assertEquals(key1, key2);
        assertTrue(key1.length() <= 128);
        assertTrue(key1.matches("^[a-zA-Z0-9_\\-]+$"));
    }

    @Test
    public void cloudSyncManager_buildsMinimalRealtimeDatabasePayloadAndRestEndpoint() throws Exception {
        ProxyConfig p = new ProxyConfig();
        p.setName("Pinned JP Node");
        p.setProtocol(ProxyConfig.Protocol.SOCKS5);
        p.setHost("jp.example.com");
        p.setPort(1080);
        p.setAuthMethod(ProxyConfig.AuthMethod.USER_PASS);
        p.setUsername("jp_user");
        p.setPassword("jp_pass");
        p.setDnsMode(ProxyConfig.DnsMode.CLOUDFLARE);
        p.setCustomDns("");
        p.setEnabled(true);
        p.setPinned(true);
        p.setLatencyMs(32L);
        p.setExitIp("203.0.113.10");
        p.setCountry("JP");
        p.setSortOrder(0);

        Map<String, Object> rtdbPayload = CloudSyncManager.buildRealtimeUserPayload(
                "uid_rtdb_1",
                Collections.singletonList(p),
                true
        );
        assertEquals("uid_rtdb_1", rtdbPayload.get("userId"));
        assertEquals(1, rtdbPayload.get("proxyCount"));
        assertTrue(rtdbPayload.containsKey("updatedAt"));
        assertTrue(rtdbPayload.containsKey("proxies"));

        @SuppressWarnings("unchecked")
        Map<String, Object> proxiesMap = (Map<String, Object>) rtdbPayload.get("proxies");
        assertEquals(1, proxiesMap.size());
        String key = CloudSyncManager.buildProxyDocKey(p);
        @SuppressWarnings("unchecked")
        Map<String, Object> savedProxy = (Map<String, Object>) proxiesMap.get(key);
        assertEquals("Pinned JP Node", savedProxy.get("name"));
        assertEquals("jp.example.com", savedProxy.get("host"));
        assertEquals(1080, savedProxy.get("port"));
        assertEquals(Boolean.TRUE, savedProxy.get("pinned"));
        assertFalse(savedProxy.containsKey("latencyMs"));
        assertFalse(savedProxy.containsKey("exitIp"));
        assertFalse(savedProxy.containsKey("country"));

        Map<String, Object> emptyPayload = CloudSyncManager.buildRealtimeUserPayload(
                "uid_rtdb_empty",
                Collections.emptyList(),
                false
        );
        assertEquals(0, emptyPayload.get("proxyCount"));
        assertFalse(emptyPayload.containsKey("proxies"));

        String endpoint = CloudSyncManager.buildRealtimeRestEndpoint(
                "https://keen-incline-470700-p4-default-rtdb.asia-southeast1.firebasedatabase.app/",
                "uid_rtdb_1",
                "tok_abc"
        );
        assertEquals(
                "https://keen-incline-470700-p4-default-rtdb.asia-southeast1.firebasedatabase.app/users/uid_rtdb_1.json?auth=tok_abc",
                endpoint
        );

        String proxiesEndpoint = CloudSyncManager.buildRealtimeProxiesRestEndpoint(
                "https://keen-incline-470700-p4-default-rtdb.asia-southeast1.firebasedatabase.app/",
                "uid_rtdb_1",
                "tok_abc"
        );
        assertEquals(
                "https://keen-incline-470700-p4-default-rtdb.asia-southeast1.firebasedatabase.app/users/uid_rtdb_1/proxies.json?auth=tok_abc",
                proxiesEndpoint
        );
    }
}
