package com.example;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;

import com.example.data.ProxyDatabaseHelper;
import com.example.model.ProxyConfig;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.List;

/**
 * Robolectric persistence tests verifying SQLite proxy list storage in 100% Java.
 */
@RunWith(RobolectricTestRunner.class)
public class ProxyDatabaseTest {

    @Test
    public void insertQueryAndDeleteProxy_persistsCorrectly() {
        Context context = ApplicationProvider.getApplicationContext();
        ProxyDatabaseHelper db = new ProxyDatabaseHelper(context);

        ProxyConfig p = new ProxyConfig();
        p.setName("SG Node");
        p.setHost("10.20.30.40");
        p.setPort(8080);
        p.setUsername("user1");
        p.setPassword("pass1");

        long id = db.insertProxy(p);
        assertTrue(id > 0);

        List<ProxyConfig> all = db.getAllProxies();
        assertEquals(1, all.size());
        ProxyConfig loaded = db.getProxyById(id);
        assertNotNull(loaded);
        assertEquals("SG Node", loaded.getName());
        assertEquals("10.20.30.40", loaded.getHost());
        assertEquals(8080, loaded.getPort());
        assertEquals("user1", loaded.getUsername());
        assertEquals("pass1", loaded.getPassword());

        db.deleteProxy(id);
        assertTrue(db.getAllProxies().isEmpty());
        db.close();
    }

    @Test
    public void appSettingsTable_persistsAndUpdatesValues() {
        Context context = ApplicationProvider.getApplicationContext();
        ProxyDatabaseHelper db = new ProxyDatabaseHelper(context);

        assertEquals("default", db.getSetting("custom_key", "default"));
        db.putSetting("custom_key", "DARK");
        assertTrue(db.hasSetting("custom_key"));
        assertEquals("DARK", db.getSetting("custom_key", "default"));

        db.putSetting("custom_key", "LIGHT");
        assertEquals("LIGHT", db.getSetting("custom_key", "default"));

        db.deleteSetting("custom_key");
        assertEquals("default", db.getSetting("custom_key", "default"));
        db.close();
    }

    @Test
    public void protocolAuthAndDnsFields_persistAndReloadCorrectly() {
        Context context = ApplicationProvider.getApplicationContext();
        ProxyDatabaseHelper db = new ProxyDatabaseHelper(context);

        ProxyConfig p = new ProxyConfig();
        p.setName("Custom SOCKS5 TLS");
        p.setProtocol(ProxyConfig.Protocol.SOCKS5_TLS);
        p.setHost("198.51.100.77");
        p.setPort(4433);
        p.setAuthMethod(ProxyConfig.AuthMethod.NONE);
        p.setUsername("");
        p.setPassword("");
        p.setDnsMode(ProxyConfig.DnsMode.CUSTOM);
        p.setCustomDns("9.9.9.9");

        long id = db.insertProxy(p);
        assertTrue(id > 0);

        ProxyConfig loaded = db.getProxyById(id);
        assertNotNull(loaded);
        assertEquals("Custom SOCKS5 TLS", loaded.getName());
        assertEquals(ProxyConfig.Protocol.SOCKS5_TLS, loaded.getProtocol());
        assertEquals(ProxyConfig.AuthMethod.NONE, loaded.getAuthMethod());
        assertEquals(ProxyConfig.DnsMode.CUSTOM, loaded.getDnsMode());
        assertEquals("9.9.9.9", loaded.getCustomDns());

        loaded.setProtocol(ProxyConfig.Protocol.SOCKS5_UDP);
        loaded.setAuthMethod(ProxyConfig.AuthMethod.USER_PASS);
        loaded.setUsername("u1");
        loaded.setPassword("p1");
        loaded.setDnsMode(ProxyConfig.DnsMode.CLOUDFLARE);
        loaded.setCustomDns("");
        db.updateProxy(loaded);

        ProxyConfig updated = db.getProxyById(id);
        assertNotNull(updated);
        assertEquals(ProxyConfig.Protocol.SOCKS5_UDP, updated.getProtocol());
        assertEquals(ProxyConfig.AuthMethod.USER_PASS, updated.getAuthMethod());
        assertEquals("u1", updated.getUsername());
        assertEquals("p1", updated.getPassword());
        assertEquals(ProxyConfig.DnsMode.CLOUDFLARE, updated.getDnsMode());

        db.deleteProxy(id);
        db.close();
    }

    @Test
    public void pinnedProxies_persistAndSortToTopInOrder() {
        Context context = ApplicationProvider.getApplicationContext();
        ProxyDatabaseHelper db = new ProxyDatabaseHelper(context);

        ProxyConfig p1 = new ProxyConfig();
        p1.setName("Node A");
        p1.setHost("10.0.0.1");
        p1.setPort(8080);
        p1.setSortOrder(1);

        ProxyConfig p2 = new ProxyConfig();
        p2.setName("Node B");
        p2.setHost("10.0.0.2");
        p2.setPort(8080);
        p2.setSortOrder(2);

        ProxyConfig p3 = new ProxyConfig();
        p3.setName("Node C");
        p3.setHost("10.0.0.3");
        p3.setPort(8080);
        p3.setSortOrder(3);

        long id1 = db.insertProxy(p1);
        long id2 = db.insertProxy(p2);
        long id3 = db.insertProxy(p3);

        db.setProxyPinned(id3, true, 1000L);
        db.setProxyPinned(id2, true, 2000L);

        List<ProxyConfig> sorted = db.getAllProxies();
        assertEquals(3, sorted.size());
        assertEquals(id2, sorted.get(0).getId());
        assertTrue(sorted.get(0).isPinned());
        assertEquals(2000L, sorted.get(0).getPinnedAt());
        assertEquals(id3, sorted.get(1).getId());
        assertTrue(sorted.get(1).isPinned());
        assertEquals(id1, sorted.get(2).getId());
        assertFalse(sorted.get(2).isPinned());

        List<ProxyConfig> enabledSorted = db.getEnabledProxies();
        assertEquals(id2, enabledSorted.get(0).getId());
        assertEquals(id3, enabledSorted.get(1).getId());
        assertEquals(id1, enabledSorted.get(2).getId());

        ProxyConfig copy = sorted.get(0).copy();
        assertTrue(copy.isPinned());
        assertEquals(2000L, copy.getPinnedAt());

        ProxyConfig editedP3 = db.getProxyById(id3);
        assertNotNull(editedP3);
        editedP3.setName("Node C Updated");
        db.updateProxy(editedP3);
        ProxyConfig reloadedP3 = db.getProxyById(id3);
        assertNotNull(reloadedP3);
        assertTrue(reloadedP3.isPinned());
        assertEquals(1000L, reloadedP3.getPinnedAt());

        db.setProxyPinned(id2, false, 0L);
        List<ProxyConfig> afterUnpin = db.getAllProxies();
        assertEquals(id3, afterUnpin.get(0).getId());
        assertEquals(id1, afterUnpin.get(1).getId());
        assertEquals(id2, afterUnpin.get(2).getId());
        assertFalse(afterUnpin.get(2).isPinned());

        db.deleteProxy(id1);
        db.deleteProxy(id2);
        db.deleteProxy(id3);
        db.close();
    }
}
