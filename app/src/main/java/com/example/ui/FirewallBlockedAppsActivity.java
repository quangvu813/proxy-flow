package com.example.ui;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.DisplayMetrics;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.R;
import com.example.data.ProxyRepository;
import com.example.model.InstalledAppInfo;
import com.example.network.ProxyRuntimeManager;
import com.example.network.ProxyVpnService;
import com.example.ui.FirewallBlockedAppsAdapter.BlockedAppRow;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;

import java.text.Collator;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Dedicated screen for managing the Firewall Internet Block List:
 * displays blocked apps, allows adding apps via an "Add app" button,
 * and allows toggling or removing individual apps.
 */
public class FirewallBlockedAppsActivity extends AppCompatActivity implements FirewallBlockedAppsAdapter.Listener {

    private ProxyRepository repository;
    private FirewallBlockedAppsAdapter adapter;

    private TextView tvSummary;
    private RecyclerView rvBlockedApps;
    private View layoutEmpty;

    private final Map<String, Boolean> blockedEntries = new LinkedHashMap<>();

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        EdgeToEdge.enable(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_firewall_blocked_apps);

        repository = ProxyRepository.getInstance(this);

        MaterialToolbar toolbar = findViewById(R.id.firewall_apps_toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());

        View root = findViewById(R.id.firewall_blocked_apps_root);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            toolbar.setPadding(toolbar.getPaddingLeft(), sysBars.top,
                    toolbar.getPaddingRight(), toolbar.getPaddingBottom());
            root.setPadding(sysBars.left, 0, sysBars.right, sysBars.bottom);
            return WindowInsetsCompat.CONSUMED;
        });

        tvSummary = findViewById(R.id.tv_firewall_apps_summary);
        rvBlockedApps = findViewById(R.id.rv_firewall_blocked_apps);
        layoutEmpty = findViewById(R.id.layout_firewall_empty);
        MaterialButton btnAddApp = findViewById(R.id.btn_add_firewall_app);

        adapter = new FirewallBlockedAppsAdapter(this);
        rvBlockedApps.setLayoutManager(new LinearLayoutManager(this));
        rvBlockedApps.setAdapter(adapter);

        btnAddApp.setOnClickListener(v -> showAddAppsPicker());

        loadAndRenderBlockedApps();
    }

    private void loadAndRenderBlockedApps() {
        blockedEntries.clear();
        blockedEntries.putAll(repository.getFirewallBlockedEntriesSync());
        renderListFromEntries();
    }

    private void renderListFromEntries() {
        PackageManager pm = getPackageManager();
        List<BlockedAppRow> rows = new ArrayList<>(blockedEntries.size());
        int activeCount = 0;

        for (Map.Entry<String, Boolean> entry : blockedEntries.entrySet()) {
            String pkg = entry.getKey();
            boolean enabled = Boolean.TRUE.equals(entry.getValue());
            if (enabled) activeCount++;

            String appName = pkg;
            Drawable icon = null;
            try {
                ApplicationInfo info = pm.getApplicationInfo(pkg, 0);
                CharSequence label = info.loadLabel(pm);
                if (label != null && !label.toString().trim().isEmpty()) {
                    appName = label.toString().trim();
                }
                icon = info.loadIcon(pm);
            } catch (PackageManager.NameNotFoundException ignored) {
            }
            rows.add(new BlockedAppRow(pkg, appName, icon, enabled));
        }

        Collator collator = Collator.getInstance(Locale.getDefault());
        rows.sort((a, b) -> collator.compare(a.getAppName(), b.getAppName()));

        adapter.submitList(rows);
        tvSummary.setText(getString(R.string.firewall_apps_summary_header, activeCount, rows.size()));
        boolean isEmpty = rows.isEmpty();
        layoutEmpty.setVisibility(isEmpty ? View.VISIBLE : View.GONE);
        rvBlockedApps.setVisibility(isEmpty ? View.GONE : View.VISIBLE);
    }

    private void updateSummaryHeaderOnly() {
        int active = 0;
        for (Boolean enabled : blockedEntries.values()) {
            if (Boolean.TRUE.equals(enabled)) {
                active++;
            }
        }
        tvSummary.setText(getString(R.string.firewall_apps_summary_header, active, blockedEntries.size()));
    }

    @Override
    public void onToggleBlockedApp(@NonNull BlockedAppRow item, boolean enabled) {
        blockedEntries.put(item.getPackageName(), enabled);
        updateSummaryHeaderOnly();
        persistEntriesAndReapply();
    }

    @Override
    public void onRemoveBlockedApp(@NonNull BlockedAppRow item) {
        blockedEntries.remove(item.getPackageName());
        renderListFromEntries();
        Toast.makeText(this,
                getString(R.string.msg_firewall_app_removed, item.getAppName()),
                Toast.LENGTH_SHORT).show();
        persistEntriesAndReapply();
    }

    private void persistEntriesAndReapply() {
        Map<String, Boolean> snapshot = new LinkedHashMap<>(blockedEntries);
        repository.saveFirewallBlockedEntries(snapshot, () -> runOnUiThread(() -> {
            if (ProxyRuntimeManager.getInstance().getCurrentStatus().isRunning()) {
                ProxyVpnService.reapplyFirewallAndRouting(this);
            }
        }));
    }

    private void showAddAppsPicker() {
        View dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_firewall_apps, null);
        TextView tvSelectedCount = dialogView.findViewById(R.id.tv_firewall_selected_count);
        MaterialButton btnClearAll = dialogView.findViewById(R.id.btn_firewall_clear_all);
        TextInputEditText etSearch = dialogView.findViewById(R.id.et_firewall_app_search);
        RecyclerView rvApps = dialogView.findViewById(R.id.rv_firewall_apps);
        ProgressBar progressBar = dialogView.findViewById(R.id.progress_firewall_apps);
        TextView tvEmpty = dialogView.findViewById(R.id.tv_firewall_apps_empty);

        Set<String> pendingAdditions = new LinkedHashSet<>();

        Runnable updateSelectedCountUi = () -> {
            int count = pendingAdditions.size();
            tvSelectedCount.setText(getString(R.string.firewall_selected_apps_count, count));
            btnClearAll.setVisibility(count > 0 ? View.VISIBLE : View.GONE);
        };
        updateSelectedCountUi.run();

        FirewallAppPickerAdapter pickerAdapter = new FirewallAppPickerAdapter(
                pendingAdditions, count -> updateSelectedCountUi.run());
        rvApps.setLayoutManager(new LinearLayoutManager(this));
        rvApps.setAdapter(pickerAdapter);

        btnClearAll.setOnClickListener(v -> {
            pendingAdditions.clear();
            pickerAdapter.notifySelectionReset();
        });

        etSearch.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                pickerAdapter.filter(s != null ? s.toString() : "");
                if (progressBar.getVisibility() != View.VISIBLE) {
                    tvEmpty.setVisibility(pickerAdapter.getItemCount() == 0 ? View.VISIBLE : View.GONE);
                }
            }
        });

        repository.loadInstalledAppsForPicker(apps -> runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            progressBar.setVisibility(View.GONE);
            List<InstalledAppInfo> availableApps = new ArrayList<>();
            for (InstalledAppInfo app : apps) {
                if (!blockedEntries.containsKey(app.getPackageName())) {
                    availableApps.add(app);
                }
            }
            pickerAdapter.setApps(availableApps);
            tvEmpty.setVisibility(pickerAdapter.getItemCount() == 0 ? View.VISIBLE : View.GONE);
        }));

        View listContainer = dialogView.findViewById(R.id.container_firewall_apps_list);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        if (listContainer != null) {
            ViewGroup.LayoutParams lp = listContainer.getLayoutParams();
            int minH = Math.round(280 * dm.density);
            int maxH = Math.round(620 * dm.density);
            lp.height = Math.max(minH, Math.min(maxH, (int) (dm.heightPixels * 0.54f)));
            listContainer.setLayoutParams(lp);
        }

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.action_add_firewall_app)
                .setView(dialogView)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_add_firewall_app, (d, which) -> {
                    if (pendingAdditions.isEmpty()) {
                        return;
                    }
                    int addedCount = 0;
                    for (String pkg : pendingAdditions) {
                        if (!blockedEntries.containsKey(pkg)) {
                            blockedEntries.put(pkg, Boolean.TRUE);
                            addedCount++;
                        }
                    }
                    if (addedCount > 0) {
                        renderListFromEntries();
                        Toast.makeText(this,
                                getString(R.string.msg_firewall_apps_added, addedCount),
                                Toast.LENGTH_SHORT).show();
                        persistEntriesAndReapply();
                    }
                })
                .create();
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            int maxW = Math.round(640 * dm.density);
            int targetW = Math.min(maxW, (int) (dm.widthPixels * 0.95f));
            window.setLayout(targetW, WindowManager.LayoutParams.WRAP_CONTENT);
        }
    }
}
