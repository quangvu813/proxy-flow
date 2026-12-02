package com.example.ui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.widget.NestedScrollView;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.example.R;
import com.example.ads.AdsConfigManager;
import com.example.auth.AdminConfig;
import com.example.auth.GoogleAuthManager;
import com.example.data.AdminStatsRepository;
import com.example.data.AdminStatsRepository.AdminDashboardData;
import com.example.data.AdminStatsRepository.AdminRoleItem;
import com.example.data.AdminStatsRepository.UserStatsItem;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.tabs.TabLayout;
import com.google.android.material.textfield.TextInputEditText;
import com.google.firebase.auth.FirebaseUser;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Pure Java Multi-Page Admin Console displaying live Firebase overview metrics,
 * AdMob remote switch, searchable User list with Active/Offline tabs, and
 * Admin/Moderator RBAC accounts from /roles.
 */
public class AdminDashboardActivity extends AppCompatActivity {

    private static final int PAGE_OVERVIEW = 0;
    private static final int PAGE_USERS = 1;
    private static final int PAGE_ROLES = 2;

    private View progressStats;
    private SwipeRefreshLayout swipeRefresh;
    private View cardError;
    private TextView tvError;

    private NestedScrollView pageOverview;
    private View pageUsers;
    private View pageRoles;
    private BottomNavigationView bottomNav;

    // Overview views
    private TextView tvUpdatedAt;
    private TextView tvTotalUsers;
    private TextView tvTotalProxies;
    private TextView tvActive24h;
    private TextView tvOfflineUsers;
    private TextView tvAdminAccounts;
    private MaterialButton btnGotoUsers;
    private MaterialButton btnGotoRoles;

    // Ads control views
    private TextView tvAdsStatusBadge;
    private TextView tvAdsMeta;
    private ProgressBar progressAds;
    private MaterialSwitch switchAdminAds;

    // Users page views
    private TextInputEditText etUserSearch;
    private TabLayout tabUsersStatus;
    private TextView tvUsersSectionTitle;
    private TextView tvUsersEmpty;
    private RecyclerView rvUsers;

    // Roles page views
    private TabLayout tabRolesFilter;
    private TextView tvRolesEmpty;
    private RecyclerView rvRoles;

    private final AdminUsersAdapter usersAdapter = new AdminUsersAdapter(this::copyUidToClipboard);
    private final AdminRolesAdapter rolesAdapter = new AdminRolesAdapter(this::copyUidToClipboard);

    private List<UserStatsItem> allUsers = Collections.emptyList();
    private List<AdminRoleItem> allRoles = Collections.emptyList();
    private long lastFetchedAtMs = 0L;

    private int currentPage = PAGE_OVERVIEW;
    private int currentUserFilter = AdminStatsRepository.USER_FILTER_ALL;
    private int currentRoleFilter = AdminStatsRepository.ROLE_FILTER_ALL;
    private String userSearchQuery = "";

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
        toolbar.setNavigationOnClickListener(v -> handleBackNavigation());

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                handleBackNavigation();
            }
        });

        View root = findViewById(R.id.admin_dashboard_root);
        bottomNav = findViewById(R.id.admin_bottom_nav);

        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            toolbar.setPadding(toolbar.getPaddingLeft(), sysBars.top, toolbar.getPaddingRight(), toolbar.getPaddingBottom());
            root.setPadding(sysBars.left, 0, sysBars.right, 0);
            bottomNav.setPadding(bottomNav.getPaddingLeft(), bottomNav.getPaddingTop(), bottomNav.getPaddingRight(), sysBars.bottom);
            return WindowInsetsCompat.CONSUMED;
        });

        progressStats = findViewById(R.id.progress_admin_stats);
        swipeRefresh = findViewById(R.id.swipe_admin_refresh);
        cardError = findViewById(R.id.card_admin_error);
        tvError = findViewById(R.id.tv_admin_error);
        ImageButton btnRefresh = findViewById(R.id.btn_admin_refresh);

        pageOverview = findViewById(R.id.page_admin_overview);
        pageUsers = findViewById(R.id.page_admin_users);
        pageRoles = findViewById(R.id.page_admin_roles);

        tvUpdatedAt = findViewById(R.id.tv_admin_updated_at);
        tvTotalUsers = findViewById(R.id.tv_admin_total_users);
        tvTotalProxies = findViewById(R.id.tv_admin_total_proxies);
        tvActive24h = findViewById(R.id.tv_admin_active_24h);
        tvOfflineUsers = findViewById(R.id.tv_admin_offline_users);
        tvAdminAccounts = findViewById(R.id.tv_admin_admin_accounts);
        btnGotoUsers = findViewById(R.id.btn_admin_goto_users);
        btnGotoRoles = findViewById(R.id.btn_admin_goto_roles);

        tvAdsStatusBadge = findViewById(R.id.tv_admin_ads_status_badge);
        tvAdsMeta = findViewById(R.id.tv_admin_ads_meta);
        progressAds = findViewById(R.id.progress_admin_ads);
        switchAdminAds = findViewById(R.id.switch_admin_ads);

        etUserSearch = findViewById(R.id.et_admin_user_search);
        tabUsersStatus = findViewById(R.id.tab_admin_users_status);
        tvUsersSectionTitle = findViewById(R.id.tv_admin_users_section_title);
        tvUsersEmpty = findViewById(R.id.tv_admin_users_empty);
        rvUsers = findViewById(R.id.rv_admin_users);

        tabRolesFilter = findViewById(R.id.tab_admin_roles_filter);
        tvRolesEmpty = findViewById(R.id.tv_admin_roles_empty);
        rvRoles = findViewById(R.id.rv_admin_roles);

        renderAdsControlUi(AdsConfigManager.getInstance(this).isAdsEnabled(), false);
        switchAdminAds.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (suppressAdsSwitchCallback) {
                return;
            }
            onAdminToggledAds(isChecked);
        });

        rvUsers.setLayoutManager(new LinearLayoutManager(this));
        rvUsers.setAdapter(usersAdapter);

        rvRoles.setLayoutManager(new LinearLayoutManager(this));
        rvRoles.setAdapter(rolesAdapter);

        setupUsersFilterControls();
        setupRolesFilterControls();
        setupPageNavigation();

        swipeRefresh.setColorSchemeResources(R.color.md_theme_primary, R.color.md_theme_secondary);
        swipeRefresh.setOnChildScrollUpCallback((parent, child) -> {
            if (currentPage == PAGE_USERS && rvUsers != null) {
                return rvUsers.canScrollVertically(-1);
            }
            if (currentPage == PAGE_ROLES && rvRoles != null) {
                return rvRoles.canScrollVertically(-1);
            }
            return pageOverview != null && pageOverview.canScrollVertically(-1);
        });
        swipeRefresh.setOnRefreshListener(this::loadStats);
        btnRefresh.setOnClickListener(v -> loadStats());

        btnGotoUsers.setText(getString(R.string.admin_quick_users_btn, 0));
        btnGotoRoles.setText(getString(R.string.admin_quick_roles_btn, 0));
        btnGotoUsers.setOnClickListener(v -> bottomNav.setSelectedItemId(R.id.nav_admin_users));
        btnGotoRoles.setOnClickListener(v -> bottomNav.setSelectedItemId(R.id.nav_admin_roles));

        switchPage(PAGE_OVERVIEW, false);
        loadStats();
    }

    private void handleBackNavigation() {
        if (currentPage != PAGE_OVERVIEW && bottomNav != null) {
            bottomNav.setSelectedItemId(R.id.nav_admin_overview);
        } else {
            finish();
        }
    }

    private void setupPageNavigation() {
        bottomNav.setOnItemSelectedListener(item -> {
            int id = item.getItemId();
            if (id == R.id.nav_admin_users) {
                switchPage(PAGE_USERS, true);
                return true;
            }
            if (id == R.id.nav_admin_roles) {
                switchPage(PAGE_ROLES, true);
                return true;
            }
            switchPage(PAGE_OVERVIEW, true);
            return true;
        });
    }

    private void switchPage(int page, boolean animate) {
        currentPage = page;
        pageOverview.setVisibility(page == PAGE_OVERVIEW ? View.VISIBLE : View.GONE);
        pageUsers.setVisibility(page == PAGE_USERS ? View.VISIBLE : View.GONE);
        pageRoles.setVisibility(page == PAGE_ROLES ? View.VISIBLE : View.GONE);

        if (animate) {
            View target = page == PAGE_USERS ? pageUsers : (page == PAGE_ROLES ? pageRoles : pageOverview);
            target.setAlpha(0f);
            target.setTranslationY(20f);
            target.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(200L)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
        }
    }

    private void setupUsersFilterControls() {
        tabUsersStatus.addTab(tabUsersStatus.newTab().setText(getString(R.string.admin_tab_all, 0)));
        tabUsersStatus.addTab(tabUsersStatus.newTab().setText(getString(R.string.admin_tab_using, 0)));
        tabUsersStatus.addTab(tabUsersStatus.newTab().setText(getString(R.string.admin_tab_offline, 0)));

        tabUsersStatus.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override
            public void onTabSelected(TabLayout.Tab tab) {
                int pos = tab.getPosition();
                if (pos == 1) {
                    currentUserFilter = AdminStatsRepository.USER_FILTER_USING;
                } else if (pos == 2) {
                    currentUserFilter = AdminStatsRepository.USER_FILTER_OFFLINE;
                } else {
                    currentUserFilter = AdminStatsRepository.USER_FILTER_ALL;
                }
                applyUserFilters();
            }

            @Override
            public void onTabUnselected(TabLayout.Tab tab) {
            }

            @Override
            public void onTabReselected(TabLayout.Tab tab) {
            }
        });

        etUserSearch.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                userSearchQuery = s != null ? s.toString().trim() : "";
                applyUserFilters();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });

        applyUserFilters();
    }

    private void setupRolesFilterControls() {
        tabRolesFilter.addTab(tabRolesFilter.newTab().setText(getString(R.string.admin_tab_all, 0)));
        tabRolesFilter.addTab(tabRolesFilter.newTab().setText(getString(R.string.admin_tab_role_active, 0)));
        tabRolesFilter.addTab(tabRolesFilter.newTab().setText(getString(R.string.admin_tab_role_disabled, 0)));

        tabRolesFilter.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override
            public void onTabSelected(TabLayout.Tab tab) {
                int pos = tab.getPosition();
                if (pos == 1) {
                    currentRoleFilter = AdminStatsRepository.ROLE_FILTER_ACTIVE;
                } else if (pos == 2) {
                    currentRoleFilter = AdminStatsRepository.ROLE_FILTER_DISABLED;
                } else {
                    currentRoleFilter = AdminStatsRepository.ROLE_FILTER_ALL;
                }
                applyRoleFilters();
            }

            @Override
            public void onTabUnselected(TabLayout.Tab tab) {
            }

            @Override
            public void onTabReselected(TabLayout.Tab tab) {
            }
        });

        applyRoleFilters();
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

        lastFetchedAtMs = data.getFetchedAtMs();
        allUsers = data.getUsers();
        allRoles = data.getAdminRoles();

        String timeStr = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, Locale.getDefault())
                .format(new Date(lastFetchedAtMs));
        tvUpdatedAt.setText(getString(R.string.admin_hero_updated_at, timeStr));

        tvTotalUsers.setText(String.valueOf(data.getTotalUsers()));
        tvTotalProxies.setText(String.valueOf(data.getTotalSyncedProxies()));
        tvActive24h.setText(String.valueOf(data.getActiveUsers24h()));
        tvOfflineUsers.setText(String.valueOf(data.getOfflineUsersCount()));
        tvAdminAccounts.setText(String.valueOf(allRoles.size()));

        btnGotoUsers.setText(getString(R.string.admin_quick_users_btn, data.getTotalUsers()));
        btnGotoRoles.setText(getString(R.string.admin_quick_roles_btn, allRoles.size()));

        updateUserTabTitles(data.getTotalUsers(), data.getActiveUsers24h(), data.getOfflineUsersCount());
        int activeRolesCount = data.getActiveAdminCount();
        int disabledRolesCount = Math.max(0, allRoles.size() - activeRolesCount);
        updateRoleTabTitles(allRoles.size(), activeRolesCount, disabledRolesCount);

        applyUserFilters();
        applyRoleFilters();
    }

    private void updateUserTabTitles(int total, int active, int offline) {
        TabLayout.Tab t0 = tabUsersStatus.getTabAt(0);
        TabLayout.Tab t1 = tabUsersStatus.getTabAt(1);
        TabLayout.Tab t2 = tabUsersStatus.getTabAt(2);
        if (t0 != null) t0.setText(getString(R.string.admin_tab_all, total));
        if (t1 != null) t1.setText(getString(R.string.admin_tab_using, active));
        if (t2 != null) t2.setText(getString(R.string.admin_tab_offline, offline));
    }

    private void updateRoleTabTitles(int total, int active, int disabled) {
        TabLayout.Tab t0 = tabRolesFilter.getTabAt(0);
        TabLayout.Tab t1 = tabRolesFilter.getTabAt(1);
        TabLayout.Tab t2 = tabRolesFilter.getTabAt(2);
        if (t0 != null) t0.setText(getString(R.string.admin_tab_all, total));
        if (t1 != null) t1.setText(getString(R.string.admin_tab_role_active, active));
        if (t2 != null) t2.setText(getString(R.string.admin_tab_role_disabled, disabled));
    }

    private void applyUserFilters() {
        long referenceMs = lastFetchedAtMs > 0L ? lastFetchedAtMs : System.currentTimeMillis();
        List<UserStatsItem> filtered = AdminStatsRepository.filterUsers(
                allUsers,
                currentUserFilter,
                userSearchQuery,
                referenceMs
        );
        tvUsersSectionTitle.setText(getString(R.string.admin_section_users, filtered.size()));
        if (filtered.isEmpty()) {
            if (currentUserFilter == AdminStatsRepository.USER_FILTER_USING) {
                tvUsersEmpty.setText(R.string.admin_empty_users_using);
            } else if (currentUserFilter == AdminStatsRepository.USER_FILTER_OFFLINE) {
                tvUsersEmpty.setText(R.string.admin_empty_users_offline);
            } else {
                tvUsersEmpty.setText(R.string.admin_empty_users);
            }
            tvUsersEmpty.setVisibility(View.VISIBLE);
        } else {
            tvUsersEmpty.setVisibility(View.GONE);
        }
        usersAdapter.submitList(filtered, referenceMs);
    }

    private void applyRoleFilters() {
        long referenceMs = lastFetchedAtMs > 0L ? lastFetchedAtMs : System.currentTimeMillis();
        List<AdminRoleItem> filtered = AdminStatsRepository.filterAdminRoles(allRoles, currentRoleFilter);
        tvRolesEmpty.setVisibility(filtered.isEmpty() ? View.VISIBLE : View.GONE);
        rolesAdapter.submitList(filtered, referenceMs);
    }

    private void copyUidToClipboard(@NonNull String uid) {
        if (TextUtils.isEmpty(uid)) {
            return;
        }
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("uid", uid));
            Toast.makeText(this, getString(R.string.msg_uid_copied, uid), Toast.LENGTH_SHORT).show();
        }
    }

    private interface OnUidClickListener {
        void onUidClick(@NonNull String uid);
    }

    private static final class AdminUsersAdapter extends RecyclerView.Adapter<AdminUsersAdapter.UserViewHolder> {

        private final List<UserStatsItem> items = new ArrayList<>();
        private final OnUidClickListener clickListener;
        private long referenceNowMs = System.currentTimeMillis();

        AdminUsersAdapter(@NonNull OnUidClickListener clickListener) {
            this.clickListener = clickListener;
        }

        void submitList(@NonNull List<UserStatsItem> newItems, long nowMs) {
            this.referenceNowMs = nowMs;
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
            Context ctx = holder.itemView.getContext();
            UserStatsItem item = items.get(position);
            String title = !TextUtils.isEmpty(item.getDisplayName())
                    ? item.getDisplayName()
                    : ctx.getString(R.string.label_account_uid, item.getUid());
            String initial = !TextUtils.isEmpty(title)
                    ? title.substring(0, 1).toUpperCase(Locale.getDefault())
                    : "U";
            holder.tvInitial.setText(initial);
            holder.tvName.setText(title);
            holder.tvRolePill.setVisibility(item.isAdmin() ? View.VISIBLE : View.GONE);

            boolean isUsing = item.isActiveWithin24h(referenceNowMs);
            int statusFg = ContextCompat.getColor(ctx, isUsing ? R.color.status_connected : R.color.status_idle);
            int statusBg = ContextCompat.getColor(ctx, isUsing ? R.color.status_connected_bg : R.color.status_idle_bg);
            holder.viewStatusDot.setBackgroundTintList(ColorStateList.valueOf(statusFg));
            holder.tvStatusPill.setText(isUsing ? R.string.admin_status_using : R.string.admin_status_offline);
            holder.tvStatusPill.setTextColor(statusFg);
            holder.tvStatusPill.setBackgroundTintList(ColorStateList.valueOf(statusBg));

            holder.tvEmail.setText(item.getEmail());
            holder.tvEmail.setVisibility(TextUtils.isEmpty(item.getEmail()) ? View.GONE : View.VISIBLE);

            holder.tvUid.setText(ctx.getString(R.string.label_account_uid, item.getUid()));

            holder.tvProxies.setText(ctx.getString(
                    R.string.admin_user_proxy_summary,
                    item.getProxyCount()
            ));

            if (item.getLastActiveMs() > 0L) {
                String ts = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, Locale.getDefault())
                        .format(new Date(item.getLastActiveMs()));
                holder.tvMeta.setText(ctx.getString(R.string.label_last_sync_at, ts));
            } else {
                holder.tvMeta.setText(R.string.admin_status_never_synced);
            }

            holder.itemView.setOnClickListener(v -> clickListener.onUidClick(item.getUid()));
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        static final class UserViewHolder extends RecyclerView.ViewHolder {
            final TextView tvInitial;
            final View viewStatusDot;
            final TextView tvName;
            final TextView tvStatusPill;
            final TextView tvRolePill;
            final TextView tvEmail;
            final TextView tvUid;
            final TextView tvProxies;
            final TextView tvMeta;

            UserViewHolder(@NonNull View itemView) {
                super(itemView);
                tvInitial = itemView.findViewById(R.id.tv_admin_user_initial);
                viewStatusDot = itemView.findViewById(R.id.view_admin_user_status_dot);
                tvName = itemView.findViewById(R.id.tv_admin_user_name);
                tvStatusPill = itemView.findViewById(R.id.tv_admin_user_status_pill);
                tvRolePill = itemView.findViewById(R.id.tv_admin_user_role_pill);
                tvEmail = itemView.findViewById(R.id.tv_admin_user_email);
                tvUid = itemView.findViewById(R.id.tv_admin_user_uid);
                tvProxies = itemView.findViewById(R.id.tv_admin_user_proxies);
                tvMeta = itemView.findViewById(R.id.tv_admin_user_meta);
            }
        }
    }

    private static final class AdminRolesAdapter extends RecyclerView.Adapter<AdminRolesAdapter.RoleViewHolder> {

        private final List<AdminRoleItem> items = new ArrayList<>();
        private final OnUidClickListener clickListener;
        private long referenceNowMs = System.currentTimeMillis();

        AdminRolesAdapter(@NonNull OnUidClickListener clickListener) {
            this.clickListener = clickListener;
        }

        void submitList(@NonNull List<AdminRoleItem> newItems, long nowMs) {
            this.referenceNowMs = nowMs;
            items.clear();
            items.addAll(newItems);
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public RoleViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_admin_role, parent, false);
            return new RoleViewHolder(view);
        }

        @Override
        public void onBindViewHolder(@NonNull RoleViewHolder holder, int position) {
            Context ctx = holder.itemView.getContext();
            AdminRoleItem item = items.get(position);

            String title = !TextUtils.isEmpty(item.getDisplayName())
                    ? item.getDisplayName()
                    : ctx.getString(R.string.label_account_uid, item.getUid());
            holder.tvName.setText(title);

            String roleUpper = item.getRole().toUpperCase(Locale.ROOT);
            holder.tvRolePill.setText(roleUpper);
            boolean isTopAdmin = AdminConfig.ROLE_ADMIN.equalsIgnoreCase(item.getRole());
            int roleBg = ContextCompat.getColor(ctx, isTopAdmin ? R.color.md_theme_secondaryContainer : R.color.md_theme_primaryContainer);
            int roleFg = ContextCompat.getColor(ctx, isTopAdmin ? R.color.md_theme_onSecondaryContainer : R.color.md_theme_onPrimaryContainer);
            holder.tvRolePill.setBackgroundTintList(ColorStateList.valueOf(roleBg));
            holder.tvRolePill.setTextColor(roleFg);
            holder.ivIcon.setImageTintList(ColorStateList.valueOf(roleFg));
            holder.cardIcon.setCardBackgroundColor(roleBg);

            boolean active = item.isActive();
            int activeFg = ContextCompat.getColor(ctx, active ? R.color.status_connected : R.color.status_error);
            int activeBg = ContextCompat.getColor(ctx, active ? R.color.status_connected_bg : R.color.status_error_bg);
            holder.tvActivePill.setText(active ? R.string.admin_role_status_active : R.string.admin_role_status_disabled);
            holder.tvActivePill.setTextColor(activeFg);
            holder.tvActivePill.setBackgroundTintList(ColorStateList.valueOf(activeBg));

            holder.tvEmail.setText(item.getEmail());
            holder.tvEmail.setVisibility(TextUtils.isEmpty(item.getEmail()) ? View.GONE : View.VISIBLE);

            holder.tvUid.setText(ctx.getString(R.string.label_account_uid, item.getUid()));

            if (isTopAdmin || item.getPermissions().contains(AdminConfig.PERM_WILDCARD)) {
                holder.tvPermissions.setText(R.string.admin_role_permissions_full);
            } else if (!item.getPermissions().isEmpty()) {
                holder.tvPermissions.setText(ctx.getString(
                        R.string.admin_role_permissions_label,
                        TextUtils.join(", ", item.getPermissions())
                ));
            } else {
                holder.tvPermissions.setText(ctx.getString(
                        R.string.admin_role_permissions_label,
                        roleUpper
                ));
            }

            boolean online = item.getLastActiveMs() > 0L
                    && item.getLastActiveMs() >= referenceNowMs - (24L * 60L * 60L * 1000L);
            String stateText = ctx.getString(online ? R.string.admin_status_using : R.string.admin_status_offline);
            String proxyText = ctx.getString(R.string.admin_user_proxy_summary, item.getProxyCount());
            holder.tvActivity.setText(stateText + " • " + proxyText);

            holder.itemView.setOnClickListener(v -> clickListener.onUidClick(item.getUid()));
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        static final class RoleViewHolder extends RecyclerView.ViewHolder {
            final com.google.android.material.card.MaterialCardView cardIcon;
            final ImageView ivIcon;
            final TextView tvName;
            final TextView tvRolePill;
            final TextView tvActivePill;
            final TextView tvEmail;
            final TextView tvUid;
            final TextView tvPermissions;
            final TextView tvActivity;

            RoleViewHolder(@NonNull View itemView) {
                super(itemView);
                cardIcon = itemView.findViewById(R.id.card_admin_role_icon);
                ivIcon = itemView.findViewById(R.id.iv_admin_role_icon);
                tvName = itemView.findViewById(R.id.tv_admin_role_name);
                tvRolePill = itemView.findViewById(R.id.tv_admin_role_pill);
                tvActivePill = itemView.findViewById(R.id.tv_admin_role_active_pill);
                tvEmail = itemView.findViewById(R.id.tv_admin_role_email);
                tvUid = itemView.findViewById(R.id.tv_admin_role_uid);
                tvPermissions = itemView.findViewById(R.id.tv_admin_role_permissions);
                tvActivity = itemView.findViewById(R.id.tv_admin_role_activity);
            }
        }
    }
}
