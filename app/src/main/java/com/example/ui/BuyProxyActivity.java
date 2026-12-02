package com.example.ui;

import android.animation.ObjectAnimator;
import android.animation.PropertyValuesHolder;
import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.OvershootInterpolator;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.example.R;
import com.example.ads.AppOpenAdManager;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;

/**
 * Dedicated screen presenting recommended proxy providers (TopProxy.vn and ProxyScrape)
 * with smooth staggered entrance and micro-interaction animations.
 */
public class BuyProxyActivity extends AppCompatActivity {

    public static final String URL_TOPPROXY = "https://topproxy.vn/";
    public static final String URL_PROXYSCRAPE = "https://vi.proxyscrape.com/";

    @Nullable
    private ObjectAnimator pulseAnimator;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        EdgeToEdge.enable(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_buy_proxy);

        MaterialToolbar toolbar = findViewById(R.id.buy_proxy_toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());

        View root = findViewById(R.id.buy_proxy_root);
        View scroll = findViewById(R.id.buy_proxy_scroll);
        final int initialBottomPad = scroll.getPaddingBottom();

        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            toolbar.setPadding(toolbar.getPaddingLeft(), sysBars.top, toolbar.getPaddingRight(), toolbar.getPaddingBottom());
            root.setPadding(sysBars.left, 0, sysBars.right, 0);
            scroll.setPadding(scroll.getPaddingLeft(), scroll.getPaddingTop(), scroll.getPaddingRight(), initialBottomPad + sysBars.bottom);
            return WindowInsetsCompat.CONSUMED;
        });

        MaterialCardView cardHero = findViewById(R.id.card_buy_hero);
        MaterialCardView cardTopProxy = findViewById(R.id.card_provider_topproxy);
        MaterialCardView cardProxyScrape = findViewById(R.id.card_provider_proxyscrape);
        MaterialCardView cardTip = findViewById(R.id.card_buy_tip);
        View pulseDot = findViewById(R.id.view_buy_pulse_dot);

        MaterialButton btnTopProxy = findViewById(R.id.btn_buy_topproxy);
        MaterialButton btnProxyScrape = findViewById(R.id.btn_buy_proxyscrape);

        btnTopProxy.setOnClickListener(v -> openExternalUrl(URL_TOPPROXY));
        cardTopProxy.setOnClickListener(v -> openExternalUrl(URL_TOPPROXY));

        btnProxyScrape.setOnClickListener(v -> openExternalUrl(URL_PROXYSCRAPE));
        cardProxyScrape.setOnClickListener(v -> openExternalUrl(URL_PROXYSCRAPE));

        attachPressScale(cardTopProxy);
        attachPressScale(cardProxyScrape);
        attachPressScale(btnTopProxy);
        attachPressScale(btnProxyScrape);

        runStaggeredEntrance(cardHero, cardTopProxy, cardProxyScrape, cardTip);
        startPulseAnimation(pulseDot);
    }

    private void runStaggeredEntrance(@NonNull View... views) {
        OvershootInterpolator interpolator = new OvershootInterpolator(0.75f);
        for (int i = 0; i < views.length; i++) {
            View v = views[i];
            if (v == null) {
                continue;
            }
            v.setAlpha(0f);
            v.setTranslationY(48f);
            v.setScaleX(0.96f);
            v.setScaleY(0.96f);
            v.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setStartDelay(i * 85L)
                    .setDuration(420L)
                    .setInterpolator(interpolator)
                    .start();
        }
    }

    private void startPulseAnimation(@Nullable View dot) {
        if (dot == null) {
            return;
        }
        PropertyValuesHolder sx = PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.45f, 1f);
        PropertyValuesHolder sy = PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.45f, 1f);
        PropertyValuesHolder alpha = PropertyValuesHolder.ofFloat(View.ALPHA, 1f, 0.45f, 1f);
        pulseAnimator = ObjectAnimator.ofPropertyValuesHolder(dot, sx, sy, alpha);
        pulseAnimator.setDuration(1500L);
        pulseAnimator.setRepeatCount(ValueAnimator.INFINITE);
        pulseAnimator.start();
    }

    @SuppressLint("ClickableViewAccessibility")
    private void attachPressScale(@Nullable View target) {
        if (target == null) {
            return;
        }
        target.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                v.animate().scaleX(0.97f).scaleY(0.97f).setDuration(90L).start();
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                v.animate().scaleX(1f).scaleY(1f).setDuration(140L).start();
            }
            return false;
        });
    }

    private void openExternalUrl(@NonNull String url) {
        try {
            AppOpenAdManager.getInstance(this).suppressNextForegroundOpen();
            Intent browserIntent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            startActivity(browserIntent);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.msg_no_browser_found, Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onDestroy() {
        if (pulseAnimator != null) {
            pulseAnimator.cancel();
            pulseAnimator = null;
        }
        super.onDestroy();
    }
}
