package com.example.ads;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import com.google.android.gms.ads.AdError;
import com.google.android.gms.ads.AdRequest;
import com.google.android.gms.ads.FullScreenContentCallback;
import com.google.android.gms.ads.LoadAdError;
import com.google.android.gms.ads.interstitial.InterstitialAd;
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback;

import java.lang.ref.WeakReference;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Manages the AdMob Interstitial Ad shown when the user connects to a proxy,
 * using the same 3rd-time activation rule as AppOpenAdManager:
 * - 1st connect: never show
 * - 2nd connect: never show
 * - 3rd+ connect: show interstitial ad before completing connection (when ads_enabled == true)
 */
public final class ConnectInterstitialAdManager {

    public static final String ADMOB_APP_ID = AdMobBannerHelper.ADMOB_APP_ID;
    public static final String CONNECT_INTERSTITIAL_AD_UNIT_ID = "ca-app-pub-4297682558932045/9135430936";

    private static final String TAG = "ConnectInterstitialAd";
    private static final String PREFS_NAME = "proxyflow_connect_ads";
    private static final String KEY_CONNECT_COUNT = "connect_count";
    private static final long DEFAULT_WAIT_FOR_AD_TIMEOUT_MS = 1800L;
    private static final int MAX_LOAD_RETRIES = 2;
    private static final long RETRY_BASE_DELAY_MS = 2500L;

    public static final class ConnectDecision {
        private final int connectCount;
        private final boolean shouldShowAd;

        public ConnectDecision(int connectCount, boolean shouldShowAd) {
            this.connectCount = connectCount;
            this.shouldShowAd = shouldShowAd;
        }

        public int getConnectCount() {
            return connectCount;
        }

        public boolean isShouldShowAd() {
            return shouldShowAd;
        }
    }

    @VisibleForTesting
    public interface TestAdPresenter {
        boolean isAdReady();

        void showAd(@NonNull Activity activity, @NonNull Runnable onClosed);
    }

    private static volatile ConnectInterstitialAdManager instance;

    private final Context appContext;
    private final SharedPreferences prefs;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    @Nullable
    private InterstitialAd interstitialAd;
    private boolean isLoadingAd = false;
    private boolean isShowingAd = false;
    private int consecutiveLoadFailures = 0;

    @Nullable
    private Runnable pendingRetryRunnable;
    @Nullable
    private WeakReference<Activity> pendingActivityRef;
    @Nullable
    private Runnable pendingWaitProceed;
    @Nullable
    private Runnable pendingWaitTimeoutRunnable;

    private long waitForAdTimeoutMs = DEFAULT_WAIT_FOR_AD_TIMEOUT_MS;
    @Nullable
    private TestAdPresenter testAdPresenter;

    private ConnectInterstitialAdManager(@NonNull Context appContext) {
        this.appContext = appContext;
        this.prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        AdsConfigManager.getInstance(appContext).addListener(enabled -> {
            if (!enabled) {
                clearCachedAndPendingAd();
            } else {
                loadAdIfNeeded();
            }
        });
    }

    @NonNull
    public static ConnectInterstitialAdManager getInstance(@NonNull Context context) {
        Context appCtx = context.getApplicationContext();
        if (appCtx == null) {
            appCtx = context;
        }
        ConnectInterstitialAdManager current = instance;
        if (current == null || current.appContext != appCtx) {
            synchronized (ConnectInterstitialAdManager.class) {
                current = instance;
                if (current == null || current.appContext != appCtx) {
                    instance = new ConnectInterstitialAdManager(appCtx);
                }
            }
        }
        return instance;
    }

    public static boolean evaluateShowPolicy(int connectCount) {
        return connectCount >= 3;
    }

    public int getConnectCount() {
        return prefs.getInt(KEY_CONNECT_COUNT, 0);
    }

    public synchronized ConnectDecision recordConnectAndEvaluate() {
        int nextCount = prefs.getInt(KEY_CONNECT_COUNT, 0) + 1;
        prefs.edit().putInt(KEY_CONNECT_COUNT, nextCount).commit();
        boolean shouldShow = evaluateShowPolicy(nextCount);
        return new ConnectDecision(nextCount, shouldShow);
    }

    public boolean isAdAvailable() {
        if (testAdPresenter != null) {
            return testAdPresenter.isAdReady();
        }
        return interstitialAd != null;
    }

    public void loadAdIfNeeded() {
        if (!AdsConfigManager.getInstance(appContext).isAdsEnabled()) {
            clearCachedAndPendingAd();
            return;
        }
        if (testAdPresenter != null || isLoadingAd || interstitialAd != null) {
            return;
        }
        if (pendingRetryRunnable != null) {
            mainHandler.removeCallbacks(pendingRetryRunnable);
            pendingRetryRunnable = null;
        }
        isLoadingAd = true;
        AdMobBannerHelper.runWhenInitialized(appContext, () -> {
            if (!AdsConfigManager.getInstance(appContext).isAdsEnabled() || interstitialAd != null) {
                isLoadingAd = false;
                return;
            }
            try {
                AdRequest request = new AdRequest.Builder().build();
                InterstitialAd.load(
                        appContext,
                        CONNECT_INTERSTITIAL_AD_UNIT_ID,
                        request,
                        new InterstitialAdLoadCallback() {
                            @Override
                            public void onAdLoaded(@NonNull InterstitialAd ad) {
                                Log.d(TAG, "Connect InterstitialAd loaded successfully");
                                interstitialAd = ad;
                                isLoadingAd = false;
                                consecutiveLoadFailures = 0;
                                tryFulfillPendingConnectAd();
                            }

                            @Override
                            public void onAdFailedToLoad(@NonNull LoadAdError loadAdError) {
                                isLoadingAd = false;
                                consecutiveLoadFailures++;
                                Log.w(TAG, "Connect InterstitialAd failed to load (code="
                                        + loadAdError.getCode() + "): " + loadAdError.getMessage());
                                flushPendingWaitAndProceed();
                                if (consecutiveLoadFailures <= MAX_LOAD_RETRIES
                                        && AdsConfigManager.getInstance(appContext).isAdsEnabled()) {
                                    long delayMs = RETRY_BASE_DELAY_MS * consecutiveLoadFailures;
                                    pendingRetryRunnable = () -> {
                                        pendingRetryRunnable = null;
                                        if (interstitialAd == null) {
                                            loadAdIfNeeded();
                                        }
                                    };
                                    mainHandler.postDelayed(pendingRetryRunnable, delayMs);
                                }
                            }
                        }
                );
            } catch (Throwable t) {
                isLoadingAd = false;
                Log.w(TAG, "InterstitialAd.load threw exception: " + t.getMessage());
                flushPendingWaitAndProceed();
            }
        });
    }

    /**
     * Evaluates whether connecting to a proxy should display the Connect Interstitial Ad
     * (shown on the 3rd+ connect attempt when ads are enabled) and guarantees {@code onProceed}
     * executes once on the main thread after the ad closes or immediately if skipped/unavailable.
     */
    public void maybeShowAdBeforeConnect(@NonNull Activity activity, @NonNull Runnable onProceed) {
        Runnable run = () -> executeOnMain(activity, onProceed);
        if (Looper.myLooper() == Looper.getMainLooper()) {
            run.run();
        } else {
            mainHandler.post(run);
        }
    }

    private void executeOnMain(@NonNull Activity activity, @NonNull Runnable onProceed) {
        AtomicBoolean proceeded = new AtomicBoolean(false);
        Runnable proceedOnce = () -> {
            if (proceeded.compareAndSet(false, true)) {
                onProceed.run();
            }
        };

        if (!AdsConfigManager.getInstance(appContext).isAdsEnabled()) {
            clearCachedAndPendingAd();
            proceedOnce.run();
            return;
        }

        ConnectDecision decision = recordConnectAndEvaluate();
        Log.d(TAG, "Proxy connect #" + decision.getConnectCount()
                + ", shouldShowAd=" + decision.isShouldShowAd());

        if (!decision.isShouldShowAd()) {
            loadAdIfNeeded();
            proceedOnce.run();
            return;
        }

        if (activity.isFinishing() || activity.isDestroyed()) {
            proceedOnce.run();
            return;
        }

        if (testAdPresenter != null) {
            if (testAdPresenter.isAdReady() && !isShowingAd) {
                isShowingAd = true;
                testAdPresenter.showAd(activity, () -> {
                    isShowingAd = false;
                    proceedOnce.run();
                });
            } else {
                proceedOnce.run();
            }
            return;
        }

        InterstitialAd readyAd = interstitialAd;
        if (readyAd != null && !isShowingAd) {
            showLoadedAd(activity, readyAd, proceedOnce);
            return;
        }

        if (waitForAdTimeoutMs <= 0L) {
            loadAdIfNeeded();
            proceedOnce.run();
            return;
        }

        cancelPendingWaitCallbacksOnly();
        pendingActivityRef = new WeakReference<>(activity);
        pendingWaitProceed = proceedOnce;
        pendingWaitTimeoutRunnable = () -> {
            pendingWaitTimeoutRunnable = null;
            pendingActivityRef = null;
            Runnable fallback = pendingWaitProceed;
            pendingWaitProceed = null;
            if (fallback != null) {
                fallback.run();
            }
        };
        mainHandler.postDelayed(pendingWaitTimeoutRunnable, waitForAdTimeoutMs);
        loadAdIfNeeded();
    }

    private void tryFulfillPendingConnectAd() {
        Runnable proceedOnce = pendingWaitProceed;
        WeakReference<Activity> activityRef = pendingActivityRef;
        if (proceedOnce == null || activityRef == null) {
            return;
        }
        cancelPendingWaitCallbacksOnly();

        Activity activity = activityRef.get();
        InterstitialAd ad = interstitialAd;
        if (ad == null || activity == null || activity.isFinishing() || activity.isDestroyed() || isShowingAd) {
            proceedOnce.run();
            return;
        }
        showLoadedAd(activity, ad, proceedOnce);
    }

    private void flushPendingWaitAndProceed() {
        Runnable proceedOnce = pendingWaitProceed;
        cancelPendingWaitCallbacksOnly();
        if (proceedOnce != null) {
            proceedOnce.run();
        }
    }

    private void showLoadedAd(
            @NonNull Activity activity,
            @NonNull InterstitialAd ad,
            @NonNull Runnable proceedOnce) {
        interstitialAd = null;
        isShowingAd = true;
        try {
            ad.setFullScreenContentCallback(new FullScreenContentCallback() {
                @Override
                public void onAdDismissedFullScreenContent() {
                    isShowingAd = false;
                    loadAdIfNeeded();
                    proceedOnce.run();
                }

                @Override
                public void onAdFailedToShowFullScreenContent(@NonNull AdError adError) {
                    Log.w(TAG, "Connect InterstitialAd failed to show: " + adError.getMessage());
                    isShowingAd = false;
                    loadAdIfNeeded();
                    proceedOnce.run();
                }

                @Override
                public void onAdShowedFullScreenContent() {
                    isShowingAd = true;
                }
            });
            ad.show(activity);
        } catch (Throwable t) {
            Log.w(TAG, "Connect InterstitialAd.show threw exception: " + t.getMessage());
            isShowingAd = false;
            loadAdIfNeeded();
            proceedOnce.run();
        }
    }

    private void cancelPendingWaitCallbacksOnly() {
        if (pendingWaitTimeoutRunnable != null) {
            mainHandler.removeCallbacks(pendingWaitTimeoutRunnable);
            pendingWaitTimeoutRunnable = null;
        }
        pendingActivityRef = null;
        pendingWaitProceed = null;
    }

    private void clearCachedAndPendingAd() {
        if (pendingRetryRunnable != null) {
            mainHandler.removeCallbacks(pendingRetryRunnable);
            pendingRetryRunnable = null;
        }
        interstitialAd = null;
        isLoadingAd = false;
        flushPendingWaitAndProceed();
    }

    @VisibleForTesting
    public void setTestAdPresenter(@Nullable TestAdPresenter presenter) {
        this.testAdPresenter = presenter;
    }

    @VisibleForTesting
    public void setWaitForAdTimeoutMsForTesting(long timeoutMs) {
        this.waitForAdTimeoutMs = Math.max(0L, timeoutMs);
    }

    @VisibleForTesting
    public void resetStateForTesting() {
        prefs.edit().clear().commit();
        clearCachedAndPendingAd();
        isShowingAd = false;
        consecutiveLoadFailures = 0;
        waitForAdTimeoutMs = DEFAULT_WAIT_FOR_AD_TIMEOUT_MS;
        testAdPresenter = null;
    }
}
