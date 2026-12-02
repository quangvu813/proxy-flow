package com.example;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.test.core.app.ApplicationProvider;

import com.example.ads.AdsConfigManager;
import com.example.ads.ConnectInterstitialAdManager;
import com.example.data.ProxyRepository;
import com.example.model.ConnectionStatus;
import com.example.model.ProxyConfig;
import com.example.network.ProxyRuntimeManager;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Verifies AdMob App ID, Connect Ad Unit ID (ca-app-pub-4297682558932045/9135430936),
 * 3rd-time connect gating, AdsConfigManager disable behavior, and MainActivity connect/disconnect flow.
 */
@RunWith(RobolectricTestRunner.class)
public class ConnectInterstitialAdManagerTest {

    @After
    public void tearDown() {
        Context context = ApplicationProvider.getApplicationContext();
        ConnectInterstitialAdManager.getInstance(context).resetStateForTesting();
        AdsConfigManager.getInstance(context).resetForTesting();
        ProxyRuntimeManager.getInstance().postDisconnected(null, "");
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    @Test
    public void manifestAppId_andConnectAdUnitId_matchRequestedIds() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        ApplicationInfo appInfo = context.getPackageManager()
                .getApplicationInfo(context.getPackageName(), PackageManager.GET_META_DATA);
        assertEquals(
                "ca-app-pub-4297682558932045~6174032153",
                appInfo.metaData.getString("com.google.android.gms.ads.APPLICATION_ID")
        );
        assertEquals(
                "ca-app-pub-4297682558932045~6174032153",
                ConnectInterstitialAdManager.ADMOB_APP_ID
        );
        assertEquals(
                "ca-app-pub-4297682558932045/9135430936",
                ConnectInterstitialAdManager.CONNECT_INTERSTITIAL_AD_UNIT_ID
        );
    }

    @Test
    public void connectSchedule_firstTwoNeverShow_thirdAndBeyondShow() {
        Context context = ApplicationProvider.getApplicationContext();
        ConnectInterstitialAdManager manager = ConnectInterstitialAdManager.getInstance(context);
        manager.resetStateForTesting();

        ConnectInterstitialAdManager.ConnectDecision d1 = manager.recordConnectAndEvaluate();
        assertEquals(1, d1.getConnectCount());
        assertFalse(d1.isShouldShowAd());

        ConnectInterstitialAdManager.ConnectDecision d2 = manager.recordConnectAndEvaluate();
        assertEquals(2, d2.getConnectCount());
        assertFalse(d2.isShouldShowAd());

        for (int expectedCount = 3; expectedCount <= 10; expectedCount++) {
            ConnectInterstitialAdManager.ConnectDecision d = manager.recordConnectAndEvaluate();
            assertEquals(expectedCount, d.getConnectCount());
            assertTrue("Connect #" + expectedCount + " must show interstitial ad", d.isShouldShowAd());
        }
    }

    @Test
    public void maybeShowAdBeforeConnect_showsOnThirdConnectAndDefersProceedUntilClosed() {
        Context context = ApplicationProvider.getApplicationContext();
        AdsConfigManager.getInstance(context).setAdsEnabledForTesting(true);
        ConnectInterstitialAdManager manager = ConnectInterstitialAdManager.getInstance(context);
        manager.resetStateForTesting();

        AtomicInteger shownCount = new AtomicInteger(0);
        AtomicInteger proceedCount = new AtomicInteger(0);
        List<Runnable> pendingAdClosures = new ArrayList<>();

        manager.setTestAdPresenter(new ConnectInterstitialAdManager.TestAdPresenter() {
            @Override
            public boolean isAdReady() {
                return true;
            }

            @Override
            public void showAd(@NonNull Activity activity, @NonNull Runnable onClosed) {
                shownCount.incrementAndGet();
                pendingAdClosures.add(onClosed);
            }
        });

        try (ActivityController<MainActivity> controller =
                     Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get();

            // 1st connect -> immediate proceed, no ad
            manager.maybeShowAdBeforeConnect(activity, proceedCount::incrementAndGet);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(1, manager.getConnectCount());
            assertEquals(0, shownCount.get());
            assertEquals(1, proceedCount.get());

            // 2nd connect -> immediate proceed, no ad
            manager.maybeShowAdBeforeConnect(activity, proceedCount::incrementAndGet);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(2, manager.getConnectCount());
            assertEquals(0, shownCount.get());
            assertEquals(2, proceedCount.get());

            // 3rd connect -> shows ad and defers connection until user closes the ad
            manager.maybeShowAdBeforeConnect(activity, proceedCount::incrementAndGet);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(3, manager.getConnectCount());
            assertEquals(1, shownCount.get());
            assertEquals(2, proceedCount.get());

            pendingAdClosures.get(0).run();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(3, proceedCount.get());

            // 4th connect -> also shows ad
            manager.maybeShowAdBeforeConnect(activity, proceedCount::incrementAndGet);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(4, manager.getConnectCount());
            assertEquals(2, shownCount.get());
            assertEquals(3, proceedCount.get());

            pendingAdClosures.get(1).run();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(4, proceedCount.get());
        }
    }

    @Test
    public void maybeShowAdBeforeConnect_skipsWhenAdsDisabled() {
        Context context = ApplicationProvider.getApplicationContext();
        AdsConfigManager.getInstance(context).setAdsEnabledForTesting(false);
        ConnectInterstitialAdManager manager = ConnectInterstitialAdManager.getInstance(context);
        manager.resetStateForTesting();

        AtomicInteger shownCount = new AtomicInteger(0);
        AtomicInteger proceedCount = new AtomicInteger(0);
        manager.setTestAdPresenter(new ConnectInterstitialAdManager.TestAdPresenter() {
            @Override
            public boolean isAdReady() {
                return true;
            }

            @Override
            public void showAd(@NonNull Activity activity, @NonNull Runnable onClosed) {
                shownCount.incrementAndGet();
                onClosed.run();
            }
        });

        try (ActivityController<MainActivity> controller =
                     Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get();
            for (int i = 0; i < 4; i++) {
                manager.maybeShowAdBeforeConnect(activity, proceedCount::incrementAndGet);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
            }
            assertEquals(0, manager.getConnectCount());
            assertEquals(0, shownCount.get());
            assertEquals(4, proceedCount.get());
        }
    }

    @Test
    public void mainActivity_connectTriggersCountAndAdOnThirdTap_whileDisconnectDoesNot() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        AdsConfigManager.getInstance(context).setAdsEnabledForTesting(true);
        ConnectInterstitialAdManager manager = ConnectInterstitialAdManager.getInstance(context);
        manager.resetStateForTesting();

        ProxyConfig proxy = new ProxyConfig();
        proxy.setName("Ad Test Proxy");
        proxy.setProtocol(ProxyConfig.Protocol.HTTP);
        proxy.setHost("203.0.113.77");
        proxy.setPort(8080);

        CountDownLatch addLatch = new CountDownLatch(1);
        ProxyRepository.getInstance(context).addOrUpdateProxy(proxy, addLatch::countDown);
        assertTrue(addLatch.await(3, TimeUnit.SECONDS));
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        AtomicInteger shownCount = new AtomicInteger(0);
        manager.setTestAdPresenter(new ConnectInterstitialAdManager.TestAdPresenter() {
            @Override
            public boolean isAdReady() {
                return true;
            }

            @Override
            public void showAd(@NonNull Activity activity, @NonNull Runnable onClosed) {
                shownCount.incrementAndGet();
                onClosed.run();
            }
        });

        try (ActivityController<MainActivity> controller =
                     Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get();

            // 1st connect -> count=1, no ad
            activity.onRequestToggleVpn(proxy);
            for (int i = 0; i < 20 && manager.getConnectCount() < 1; i++) {
                Thread.sleep(20);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
            }
            assertEquals(1, manager.getConnectCount());
            assertEquals(0, shownCount.get());

            // Simulate VPN connected, then tap Disconnect -> must NOT increment count or show ad
            ProxyRuntimeManager.getInstance().postStatus(new ConnectionStatus(
                    ConnectionStatus.State.CONNECTED, proxy, 10808, 0L, 0L, 1, "", System.currentTimeMillis()));
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            activity.onRequestToggleVpn(proxy);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(1, manager.getConnectCount());
            assertEquals(0, shownCount.get());

            // Back to disconnected -> 2nd connect -> count=2, no ad
            ProxyRuntimeManager.getInstance().postDisconnected(proxy, "");
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            activity.onRequestToggleVpn(proxy);
            for (int i = 0; i < 40 && manager.getConnectCount() < 2; i++) {
                Thread.sleep(20);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
            }
            assertEquals(2, manager.getConnectCount());
            assertEquals(0, shownCount.get());

            // 3rd connect -> count=3, ad MUST show
            ProxyRuntimeManager.getInstance().postDisconnected(proxy, "");
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            activity.onRequestToggleVpn(proxy);
            for (int i = 0; i < 40 && manager.getConnectCount() < 3; i++) {
                Thread.sleep(20);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(3, manager.getConnectCount());
            assertEquals(1, shownCount.get());
        }
    }
}
