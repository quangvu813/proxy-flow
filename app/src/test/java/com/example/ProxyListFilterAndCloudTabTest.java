package com.example;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.res.ColorStateList;
import android.os.Looper;
import android.view.View;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ApplicationProvider;

import com.example.data.CloudSyncManager;
import com.example.data.ProxyRepository;
import com.example.data.SettingsPreferences;
import com.example.model.ProxyConfig;
import com.example.ui.ProxyListFragment;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowDialog;

import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

@RunWith(RobolectricTestRunner.class)
public class ProxyListFilterAndCloudTabTest {

    @After
    public void tearDown() {
        CloudSyncManager.clearCloudProxiesSeedForTesting();
    }

    @Test
    public void proxyList_hasOnlyThreeTabs_allPinnedCloud_andStatusFilterButtonChangesColorWhenFiltering() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        SettingsPreferences prefs = new SettingsPreferences(context);
        prefs.setAppLanguage(SettingsPreferences.AppLanguage.VI);
        SettingsPreferences.applyLanguage(SettingsPreferences.AppLanguage.VI);

        ProxyRepository repo = ProxyRepository.getInstance(context);
        // Clear existing proxies if any
        if (repo.getProxies().getValue() != null) {
            for (ProxyConfig existing : repo.getProxies().getValue()) {
                repo.deleteProxy(existing.getId());
            }
        }

        ProxyConfig activePinned = new ProxyConfig();
        activePinned.setName("Active Pinned");
        activePinned.setProtocol(ProxyConfig.Protocol.SOCKS5);
        activePinned.setHost("10.0.0.1");
        activePinned.setPort(1080);
        activePinned.setPinned(true);
        activePinned.setLatencyMs(42L);

        ProxyConfig failedProxy = new ProxyConfig();
        failedProxy.setName("Failed Local");
        failedProxy.setProtocol(ProxyConfig.Protocol.HTTP);
        failedProxy.setHost("10.0.0.2");
        failedProxy.setPort(8080);
        failedProxy.setPinned(false);
        failedProxy.setLatencyMs(ProxyConfig.LATENCY_FAILED);

        ProxyConfig unverifiedProxy = new ProxyConfig();
        unverifiedProxy.setName("Unverified Local");
        unverifiedProxy.setProtocol(ProxyConfig.Protocol.HTTP);
        unverifiedProxy.setHost("10.0.0.3");
        unverifiedProxy.setPort(3128);
        unverifiedProxy.setPinned(false);
        unverifiedProxy.setLatencyMs(ProxyConfig.LATENCY_UNTESTED);

        CountDownLatch insertLatch = new CountDownLatch(3);
        repo.addOrUpdateProxy(activePinned, insertLatch::countDown);
        repo.addOrUpdateProxy(failedProxy, insertLatch::countDown);
        repo.addOrUpdateProxy(unverifiedProxy, insertLatch::countDown);
        assertTrue(insertLatch.await(3, TimeUnit.SECONDS));

        // Seed Cloud proxies: one matching failed local (to verify telemetry merge) + one cloud-only unverified
        ProxyConfig cloudOnly = new ProxyConfig();
        cloudOnly.setName("Cloud Node US");
        cloudOnly.setProtocol(ProxyConfig.Protocol.SOCKS5);
        cloudOnly.setHost("cloud.example.net");
        cloudOnly.setPort(9050);
        CloudSyncManager.seedCloudProxiesForTesting(Arrays.asList(failedProxy.copy(), cloudOnly));

        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get();
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            activity.onNavigateToTab(R.id.nav_proxies);
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            ProxyListFragment listFragment = findProxyListFragment(activity);
            assertNotNull(listFragment);
            View root = listFragment.getView();
            assertNotNull(root);

            ChipGroup chipGroup = root.findViewById(R.id.chip_group_filter);
            assertNotNull(chipGroup);
            assertEquals("Only All, Pinned, and Cloud tabs should exist", 3, chipGroup.getChildCount());
            Chip chipAll = root.findViewById(R.id.chip_filter_all);
            Chip chipPinned = root.findViewById(R.id.chip_filter_pinned);
            Chip chipCloud = root.findViewById(R.id.chip_filter_cloud);
            assertNotNull(chipAll);
            assertNotNull(chipPinned);
            assertNotNull(chipCloud);
            assertTrue(chipAll.isChecked());

            RecyclerView recycler = root.findViewById(R.id.recycler_proxies);
            assertNotNull(recycler.getAdapter());
            waitForItemCount(recycler.getAdapter(), 3);
            assertEquals(3, recycler.getAdapter().getItemCount());

            MaterialButton btnFilter = root.findViewById(R.id.btn_status_filter);
            assertNotNull(btnFilter);
            int defaultBg = ContextCompat.getColor(activity, R.color.md_theme_surface);
            int activeBg = ContextCompat.getColor(activity, R.color.md_theme_primary);
            assertFalse(btnFilter.isSelected());
            ColorStateList initialTint = btnFilter.getBackgroundTintList();
            assertNotNull(initialTint);
            assertEquals(defaultBg, initialTint.getDefaultColor());

            // Open Status Filter dialog -> check Failed + Unverified (multi-select)
            btnFilter.performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            Dialog dialog = ShadowDialog.getLatestDialog();
            assertNotNull(dialog);
            assertTrue(dialog instanceof AlertDialog);
            AlertDialog alert = (AlertDialog) dialog;

            MaterialCheckBox cbActive = alert.findViewById(R.id.cb_filter_status_active);
            MaterialCheckBox cbError = alert.findViewById(R.id.cb_filter_status_error);
            MaterialCheckBox cbUnverified = alert.findViewById(R.id.cb_filter_status_unverified);
            assertNotNull(cbActive);
            assertNotNull(cbError);
            assertNotNull(cbUnverified);
            assertFalse(cbActive.isChecked());
            assertFalse(cbError.isChecked());
            assertFalse(cbUnverified.isChecked());

            cbError.setChecked(true);
            cbUnverified.setChecked(true);
            alert.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            assertTrue(btnFilter.isSelected());
            ColorStateList filteredTint = btnFilter.getBackgroundTintList();
            assertNotNull(filteredTint);
            assertEquals("Filter button must switch to primary color when filtering",
                    activeBg, filteredTint.getDefaultColor());
            assertEquals(2, recycler.getAdapter().getItemCount());

            // Switch to Cloud tab while filter (Failed + Unverified) is active
            chipCloud.performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            View cloudBar = root.findViewById(R.id.card_cloud_proxies_bar);
            assertEquals(View.VISIBLE, cloudBar.getVisibility());
            assertEquals(2, recycler.getAdapter().getItemCount());

            // Clear status filter via "Bỏ lọc" (Clear filter)
            btnFilter.performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            AlertDialog alert2 = (AlertDialog) ShadowDialog.getLatestDialog();
            assertNotNull(alert2);
            alert2.getButton(DialogInterface.BUTTON_NEUTRAL).performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            assertFalse(btnFilter.isSelected());
            ColorStateList clearedTint = btnFilter.getBackgroundTintList();
            assertNotNull(clearedTint);
            assertEquals("Filter button must return to default color when cleared",
                    defaultBg, clearedTint.getDefaultColor());
            assertEquals(2, recycler.getAdapter().getItemCount());

            // Switch to Pinned tab -> shows only the pinned proxy
            chipPinned.performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(View.GONE, cloudBar.getVisibility());
            assertEquals(1, recycler.getAdapter().getItemCount());

            // Filter by Active vs Error inside Pinned tab
            btnFilter.performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            AlertDialog alert3 = (AlertDialog) ShadowDialog.getLatestDialog();
            assertNotNull(alert3);
            ((MaterialCheckBox) alert3.findViewById(R.id.cb_filter_status_error)).setChecked(true);
            alert3.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(0, recycler.getAdapter().getItemCount());
        }
    }

    private static ProxyListFragment findProxyListFragment(MainActivity activity) {
        for (Fragment f : activity.getSupportFragmentManager().getFragments()) {
            if (f instanceof ProxyListFragment) {
                return (ProxyListFragment) f;
            }
        }
        return null;
    }

    private static void waitForItemCount(RecyclerView.Adapter<?> adapter, int expected) throws InterruptedException {
        for (int i = 0; i < 40 && adapter.getItemCount() != expected; i++) {
            Thread.sleep(25);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
        }
    }

    @Test
    public void cloudSyncManager_parsesRealtimeJsonAndMergesLocalTelemetry() {
        String rawJson = "{"
                + "\"SOCKS5_jp_example_com_1080_1234\":{\"name\":\"JP Cloud\",\"protocol\":\"SOCKS5\",\"host\":\"jp.example.com\",\"port\":1080,\"authMethod\":\"USER_PASS\",\"username\":\"u1\",\"password\":\"p1\",\"dnsMode\":\"CLOUDFLARE\",\"customDns\":\"\",\"enabled\":true,\"pinned\":false,\"sortOrder\":1},"
                + "\"invalid_entry\":{\"name\":\"Bad\",\"host\":\"\",\"port\":0}"
                + "}";
        java.util.List<ProxyConfig> parsed = CloudSyncManager.parseRealtimeProxiesJson(rawJson);
        assertEquals(1, parsed.size());
        ProxyConfig cloudItem = parsed.get(0);
        assertEquals("JP Cloud", cloudItem.getName());
        assertEquals(ProxyConfig.Protocol.SOCKS5, cloudItem.getProtocol());
        assertEquals("jp.example.com", cloudItem.getHost());
        assertEquals(1080, cloudItem.getPort());
        assertTrue(cloudItem.getId() < 0);

        ProxyConfig localMatch = cloudItem.copy();
        localMatch.setId(77L);
        localMatch.setLatencyMs(58L);
        localMatch.setExitIp("203.0.113.5");
        localMatch.setCountry("JP");
        localMatch.setPinned(true);

        java.util.List<ProxyConfig> merged = CloudSyncManager.mergeCloudWithLocalTelemetry(
                parsed,
                Collections.singletonList(localMatch)
        );
        assertEquals(1, merged.size());
        ProxyConfig mergedItem = merged.get(0);
        assertEquals(77L, mergedItem.getId());
        assertEquals(58L, mergedItem.getLatencyMs());
        assertEquals("203.0.113.5", mergedItem.getExitIp());
        assertEquals("JP", mergedItem.getCountry());
        assertTrue(mergedItem.isPinned());

        assertTrue(CloudSyncManager.parseRealtimeProxiesJson("null").isEmpty());
        assertTrue(CloudSyncManager.parseRealtimeProxiesJson("").isEmpty());
    }
}
