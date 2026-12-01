package com.example.ui;

import android.content.res.ColorStateList;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.example.R;
import com.example.ads.AdsConfigManager;
import com.example.auth.GoogleAuthManager;
import com.example.data.AdminStatsRepository;
import com.example.data.AdminStatsRepository.AdminDashboardData;
import com.example.data.AdminStatsRepository.UserStatsItem;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.firebase.auth.FirebaseUser;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Pure Java Admin Dashboard displaying live user and synced proxy counts
 * retrieved from Firebase Firestore. Authorized dynamically via Firestore RBAC (/roles/{uid}).
 */
public class AdminDashboardActivity extends AppCompatActivity {

    private View progressStats;
    private SwipeRefreshLayout swipeRefresh;
    private View cardError;
    private TextView tvError;

    private TextView tvUpdatedAt;
    private TextView tvTotalUsers;
    private TextView tvTotalProxies;
    private TextView tvActive24h;

    private TextView tvAdsStatusBadge;
    private TextView tvAdsMeta;
    private ProgressBar progressAds;
    private MaterialSwitch switchAdminAds;

    private TextView tvUsersSectionTitle;
    private TextView tvUsersEmpty;

    private final AdminUsersAdapter usersAdapter = new AdminUsersAdapter();

    private boolean isLoading = false;
    private boolean isUpdatingAds = false;
    private boolean suppressAdsSwitchCallback = false;

    private final AdsConfigManager.AdsConfigListener adsConfigListener = enabled -> {
        if (!isFinishing() && !isDestroyed() && !isUpdatingAds) {
            renderAdsControlUi(enabled, false);
        }
    };

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        EdgeToEdge.enable(this);
        super.onCreate(savedInstanceState);

        FirebaseUser currentUser = GoogleAuthManager.getCurrentUser(this);
        if (currentUser == null || TextUtils.isEmpty(currentUser.getUid())) {
            Toast.makeText(this, R.string.msg_admin_access_denied, Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        setContentView(R.layout.activity_admin_dashboard);

        MaterialToolbar toolbar = findViewById(R.id.admin_toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());

        View root = findViewById(R.id.admin_dashboard_root);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            toolbar.setPadding(toolbar.getPaddingLeft(), sysBars.top, toolbar.getPaddingRight(), toolbar.getPaddingBottom());
            root.setPadding(sysBars.left, 0, sysBars.right, sysBars.bottom);
            return WindowInsetsCompat.CONSUMED;
        });

        progressStats = findViewById(R.id.progress_admin_stats);
        swipeRefresh = findViewById(R.id.swipe_admin_refresh);
        cardError = findViewById(R.id.card_admin_error);
        tvError = findViewById(R.id.tv_admin_error);
        ImageButton btnRefresh = findViewById(R.id.btn_admin_refresh);

        tvUpdatedAt = findViewById(R.id.tv_admin_updated_at);
        tvTotalUsers = findViewById(R.id.tv_admin_total_users);
        tvTotalProxies = findViewById(R.id.tv_admin_total_proxies);
        tvActive24h = findViewById(R.id.tv_admin_active_24h);

        tvAdsStatusBadge = findViewById(R.id.tv_admin_ads_status_badge);
        tvAdsMeta = findViewById(R.id.tv_admin_ads_meta);
        progressAds = findViewById(R.id.progress_admin_ads);
        switchAdminAds = findViewById(R.id.switch_admin_ads);

        renderAdsControlUi(AdsConfigManager.getInstance(this).isAdsEnabled(), false);
        switchAdminAds.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (suppressAdsSwitchCallback) {
                return;
            }
            onAdminToggledAds(isChecked);
        });

        tvUsersSectionTitle = findViewById(R.id.tv_admin_users_section_title);
        tvUsersEmpty = findViewById(R.id.tv_admin_users_empty);

        RecyclerView rvUsers = findViewById(R.id.rv_admin_users);
        rvUsers.setLayoutManager(new LinearLayoutManager(this));
        rvUsers.setAdapter(usersAdapter);

        swipeRefresh.setColorSchemeResources(R.color.md_theme_primary, R.color.md_theme_secondary);
        swipeRefresh.setOnRefreshListener(this::loadStats);
        btnRefresh.setOnClickListener(v -> loadStats());

        loadStats();
    }

    @Override
    protected void onStart() {
        super.onStart();
        FirebaseUser currentUser = GoogleAuthManager.getCurrentUser(this);
        if (currentUser == null || TextUtils.isEmpty(currentUser.getUid())) {
            finish();
            return;
        }
        AdsConfigManager adsConfig = AdsConfigManager.getInstance(this);
        adsConfig.startListening();
        adsConfig.addListener(adsConfigListener);
    }

    @Override
    protected void onStop() {
        AdsConfigManager.getInstance(this).removeListener(adsConfigListener);
        super.onStop();
    }

    private void loadStats() {
        if (isLoading) {
            return;
        }
        FirebaseUser currentUser = GoogleAuthManager.getCurrentUser(this);
        if (currentUser == null || TextUtils.isEmpty(currentUser.getUid())) {
            Toast.makeText(this, R.string.msg_admin_access_denied, Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        isLoading = true;
        cardError.setVisibility(View.GONE);
        progressStats.setVisibility(View.VISIBLE);

        AdminStatsRepository.loadDashboardStats(this, new AdminStatsRepository.StatsCallback() {
            @Override
            public void onLoaded(@NonNull AdminDashboardData data) {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                isLoading = false;
                progressStats.setVisibility(View.INVISIBLE);
                swipeRefresh.setRefreshing(false);
                bindDashboardData(data);
            }

            @Override
            public void onError(@NonNull String message) {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                isLoading = false;
                progressStats.setVisibility(View.INVISIBLE);
                swipeRefresh.setRefreshing(false);
                if (getString(R.string.msg_admin_access_denied).equals(message)) {
                    Toast.makeText(AdminDashboardActivity.this, message, Toast.LENGTH_SHORT).show();
                    finish();
                    return;
                }
                tvError.setText(message);
                cardError.setVisibility(View.VISIBLE);
            }
        });
    }

    private void onAdminToggledAds(boolean targetEnabled) {
        if (isUpdatingAds) {
            return;
        }
        FirebaseUser currentUser = GoogleAuthManager.getCurrentUser(this);
        if (currentUser == null || TextUtils.isEmpty(currentUser.getUid())) {
            renderAdsControlUi(!targetEnabled, false);
            Toast.makeText(this, R.string.msg_admin_access_denied, Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        isUpdatingAds = true;
        renderAdsControlUi(targetEnabled, true);
        AdsConfigManager.getInstance(this).setAdsEnabled(this, targetEnabled, new AdsConfigManager.UpdateCallback() {
            @Override
            public void onSuccess(boolean adsEnabled) {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                isUpdatingAds = false;
                renderAdsControlUi(adsEnabled, false);
                Toast.makeText(
                        AdminDashboardActivity.this,
                        adsEnabled ? R.string.msg_admin_ads_enabled : R.string.msg_admin_ads_disabled,
                        Toast.LENGTH_SHORT
                ).show();
            }

            @Override
            public void onError(@NonNull String message) {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                isUpdatingAds = false;
                boolean actualState = AdsConfigManager.getInstance(AdminDashboardActivity.this).isAdsEnabled();
                renderAdsControlUi(actualState, false);
                if (getString(R.string.msg_admin_access_denied).equals(message)) {
                    Toast.makeText(AdminDashboardActivity.this, message, Toast.LENGTH_SHORT).show();
                    finish();
                    return;
                }
                Toast.makeText(
                        AdminDashboardActivity.this,
                        getString(R.string.msg_admin_ads_update_failed, message),
                        Toast.LENGTH_LONG
                ).show();
            }
        });
    }

    private void renderAdsControlUi(boolean adsEnabled, boolean saving) {
        if (switchAdminAds != null) {
            suppressAdsSwitchCallback = true;
            switchAdminAds.setChecked(adsEnabled);
            switchAdminAds.setEnabled(!saving);
            suppressAdsSwitchCallback = false;
        }
        if (progressAds != null) {
            progressAds.setVisibility(saving ? View.VISIBLE : View.GONE);
        }
        if (tvAdsStatusBadge != null) {
            tvAdsStatusBadge.setText(adsEnabled ? R.string.admin_ads_status_on : R.string.admin_ads_status_off);
            int fg = ContextCompat.getColor(this, adsEnabled ? R.color.status_connected : R.color.status_error);
            int bg = ContextCompat.getColor(this, adsEnabled ? R.color.status_connected_bg : R.color.status_error_bg);
            tvAdsStatusBadge.setTextColor(fg);
            tvAdsStatusBadge.setBackgroundTintList(ColorStateList.valueOf(bg));
        }
        if (tvAdsMeta != null) {
            if (saving) {
                tvAdsMeta.setText(R.string.admin_ads_updating);
            } else {
                tvAdsMeta.setText(adsEnabled ? R.string.admin_ads_meta_on : R.string.admin_ads_meta_off);
            }
        }
    }

    private void bindDashboardData(@NonNull AdminDashboardData data) {
        renderAdsControlUi(data.isAdsEnabled(), isUpdatingAds);

        String timeStr = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, Locale.getDefault())
                .format(new Date(data.getFetchedAtMs()));
        tvUpdatedAt.setText(getString(R.string.admin_hero_updated_at, timeStr));

        tvTotalUsers.setText(String.valueOf(data.getTotalUsers()));
        tvTotalProxies.setText(String.valueOf(data.getTotalSyncedProxies()));
        tvActive24h.setText(String.valueOf(data.getActiveUsers24h()));

        List<UserStatsItem> users = data.getUsers();
        tvUsersSectionTitle.setText(getString(R.string.admin_section_users, users.size()));
        tvUsersEmpty.setVisibility(users.isEmpty() ? View.VISIBLE : View.GONE);
        usersAdapter.submitList(users);
    }

    private static final class AdminUsersAdapter extends RecyclerView.Adapter<AdminUsersAdapter.UserViewHolder> {

        private final List<UserStatsItem> items = new ArrayList<>();

        void submitList(@NonNull List<UserStatsItem> newItems) {
            items.clear();
            items.addAll(newItems);
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public UserViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_admin_user, parent, false);
            return new UserViewHolder(view);
        }

        @Override
        public void onBindViewHolder(@NonNull UserViewHolder holder, int position) {
            UserStatsItem item = items.get(position);
            String title = !TextUtils.isEmpty(item.getDisplayName())
                    ? item.getDisplayName()
                    : holder.itemView.getContext().getString(R.string.label_account_uid, item.getUid());
            String initial = !TextUtils.isEmpty(title)
                    ? title.substring(0, 1).toUpperCase(Locale.getDefault())
                    : "U";
            holder.tvInitial.setText(initial);
            holder.tvName.setText(title);
            holder.tvRolePill.setVisibility(item.isAdmin() ? View.VISIBLE : View.GONE);

            holder.tvEmail.setText(item.getEmail());
            holder.tvEmail.setVisibility(TextUtils.isEmpty(item.getEmail()) ? View.GONE : View.VISIBLE);

            holder.tvProxies.setText(holder.itemView.getContext().getString(
                    R.string.admin_user_proxy_summary,
                    item.getProxyCount()
            ));

            if (item.getLastActiveMs() > 0L) {
                String ts = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, Locale.getDefault())
                        .format(new Date(item.getLastActiveMs()));
                holder.tvMeta.setText(holder.itemView.getContext().getString(R.string.label_last_sync_at, ts));
                holder.tvMeta.setVisibility(View.VISIBLE);
            } else {
                holder.tvMeta.setVisibility(View.GONE);
            }
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        static final class UserViewHolder extends RecyclerView.ViewHolder {
            final TextView tvInitial;
            final TextView tvName;
            final TextView tvRolePill;
            final TextView tvEmail;
            final TextView tvProxies;
            final TextView tvMeta;

            UserViewHolder(@NonNull View itemView) {
                super(itemView);
                tvInitial = itemView.findViewById(R.id.tv_admin_user_initial);
                tvName = itemView.findViewById(R.id.tv_admin_user_name);
                tvRolePill = itemView.findViewById(R.id.tv_admin_user_role_pill);
                tvEmail = itemView.findViewById(R.id.tv_admin_user_email);
                tvProxies = itemView.findViewById(R.id.tv_admin_user_proxies);
                tvMeta = itemView.findViewById(R.id.tv_admin_user_meta);
            }
        }
    }
}
