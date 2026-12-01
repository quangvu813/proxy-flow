package com.example.ui;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.R;
import com.example.ads.AppOpenAdManager;
import com.example.auth.GoogleAuthManager;
import com.example.data.CloudSyncManager;
import com.example.data.ProxyFileHelper;
import com.example.data.ProxyRepository;
import com.example.model.ProxyConfig;
import com.example.model.ProxyLogEntry;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textfield.TextInputEditText;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Fragment managing the saved HTTP/SOCKS proxy list: search, 3 primary tabs
 * (All, Pinned, Cloud), multi-select status filter (Active, Failed, Unverified),
 * add/edit, bulk import/export, live latency testing, and 1-tap connection.
 */
public class ProxyListFragment extends Fragment implements ProxyListAdapter.OnProxyActionListener {

    private ProxyViewModel viewModel;
    private ProxyListAdapter adapter;
    private final ExecutorService fileIoExecutor = Executors.newSingleThreadExecutor();

    private static final String BUY_PROXY_URL = "https://topproxy.vn/";
    private static final int TAB_ALL = 0;
    private static final int TAB_PINNED = 1;
    private static final int TAB_CLOUD = 2;

    private TextInputEditText etSearch;
    private ChipGroup chipGroupFilter;
    private MaterialButton btnStatusFilter;
    private MaterialCardView cardCloudProxiesBar;
    private TextView tvCloudProxiesStatus;
    private MaterialButton btnCloudImportLocal;
    private MaterialButton btnCloudSignIn;
    private ImageButton btnCloudRefresh;
    private MaterialButton btnBuyProxy;
    private MaterialButton btnTestAll;
    private MaterialButton btnImportBulk;
    private MaterialButton btnExportAll;
    private LinearProgressIndicator progressBatchTest;
    private MaterialCardView cardBatchTestSummary;
    private TextView tvBatchTestSummary;
    private RecyclerView recyclerProxies;
    private LinearLayout layoutEmpty;
    private ExtendedFloatingActionButton fabAddProxy;

    @Nullable
    private TextInputEditText activeBulkImportInput;

    private List<ProxyConfig> allProxies = new ArrayList<>();
    private List<ProxyConfig> rawCloudProxies = new ArrayList<>();
    private String searchQuery = "";
    private int primaryTab = TAB_ALL;
    private boolean filterStatusActive = false;
    private boolean filterStatusError = false;
    private boolean filterStatusUnverified = false;
    private boolean isCloudLoading = false;
    private boolean hasLoadedCloudOnce = false;
    private boolean cloudRequiresLogin = false;
    @Nullable
    private String cloudErrorMessage = null;
    private int lastShownBatchEventId = 0;

    private final ActivityResultLauncher<Intent> detailLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == Activity.RESULT_OK && result.getData() != null) {
                    long connectProxyId = result.getData().getLongExtra(
                            ProxyDetailActivity.EXTRA_CONNECT_PROXY_ID, -1L);
                    if (connectProxyId > 0) {
                        if (getActivity() instanceof ConnectFragment.HostActions) {
                            ((ConnectFragment.HostActions) getActivity()).onRequestConnectProxy(connectProxyId);
                        }
                    }
                }
            });

    private final ActivityResultLauncher<String[]> importTxtLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri != null) {
                    readProxiesFromTxtUri(uri);
                }
            });

    private final ActivityResultLauncher<String> exportTxtLauncher =
            registerForActivityResult(new ActivityResultContracts.CreateDocument("text/plain"), uri -> {
                if (uri != null) {
                    writeProxiesToTxtUri(uri);
                }
            });

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_proxy_list, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        viewModel = new ViewModelProvider(requireActivity()).get(ProxyViewModel.class);

        etSearch = view.findViewById(R.id.et_search_proxy);
        chipGroupFilter = view.findViewById(R.id.chip_group_filter);
        btnStatusFilter = view.findViewById(R.id.btn_status_filter);
        cardCloudProxiesBar = view.findViewById(R.id.card_cloud_proxies_bar);
        tvCloudProxiesStatus = view.findViewById(R.id.tv_cloud_proxies_status);
        btnCloudImportLocal = view.findViewById(R.id.btn_cloud_import_local);
        btnCloudSignIn = view.findViewById(R.id.btn_cloud_sign_in);
        btnCloudRefresh = view.findViewById(R.id.btn_cloud_refresh);
        btnBuyProxy = view.findViewById(R.id.btn_buy_proxy);
        btnTestAll = view.findViewById(R.id.btn_test_all);
        btnImportBulk = view.findViewById(R.id.btn_import_bulk);
        btnExportAll = view.findViewById(R.id.btn_export_all);
        progressBatchTest = view.findViewById(R.id.progress_batch_test);
        cardBatchTestSummary = view.findViewById(R.id.card_batch_test_summary);
        tvBatchTestSummary = view.findViewById(R.id.tv_batch_test_summary);
        recyclerProxies = view.findViewById(R.id.recycler_proxies);
        layoutEmpty = view.findViewById(R.id.layout_empty_proxies);
        fabAddProxy = view.findViewById(R.id.fab_add_proxy);

        adapter = new ProxyListAdapter(this);
        recyclerProxies.setLayoutManager(new LinearLayoutManager(requireContext()));
        recyclerProxies.setAdapter(adapter);

        etSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                searchQuery = s != null ? s.toString().trim().toLowerCase(Locale.ROOT) : "";
                applyFilter();
            }
            @Override public void afterTextChanged(Editable s) {}
        });

        chipGroupFilter.setOnCheckedStateChangeListener((group, checkedIds) -> {
            if (checkedIds.contains(R.id.chip_filter_pinned)) {
                primaryTab = TAB_PINNED;
            } else if (checkedIds.contains(R.id.chip_filter_cloud)) {
                primaryTab = TAB_CLOUD;
                if (!hasLoadedCloudOnce && !isCloudLoading) {
                    loadCloudProxies();
                }
            } else {
                primaryTab = TAB_ALL;
            }
            updateCloudBarUi();
            applyFilter();
        });

        if (btnStatusFilter != null) {
            btnStatusFilter.setOnClickListener(v -> showStatusFilterDialog());
            updateStatusFilterButtonUi();
        }
        if (btnCloudRefresh != null) {
            btnCloudRefresh.setOnClickListener(v -> loadCloudProxies());
        }
        if (btnCloudSignIn != null) {
            btnCloudSignIn.setOnClickListener(v ->
                    startActivity(new Intent(requireContext(), GoogleLoginActivity.class)));
        }
        if (btnCloudImportLocal != null) {
            btnCloudImportLocal.setOnClickListener(v -> importAllCloudProxiesLocally());
        }

        fabAddProxy.setOnClickListener(v -> openAddEditProxyScreen(-1L));

        btnTestAll.setOnClickListener(v -> {
            if (allProxies.isEmpty()) {
                if (cardBatchTestSummary != null && tvBatchTestSummary != null) {
                    cardBatchTestSummary.setVisibility(View.VISIBLE);
                    cardBatchTestSummary.setStrokeColor(ContextCompat.getColor(requireContext(), R.color.md_theme_outline));
                    tvBatchTestSummary.setText(R.string.msg_no_proxy_to_connect);
                    tvBatchTestSummary.setTextColor(ContextCompat.getColor(requireContext(), R.color.md_theme_onSurfaceVariant));
                }
                return;
            }
            if (cardBatchTestSummary != null && tvBatchTestSummary != null) {
                cardBatchTestSummary.setVisibility(View.VISIBLE);
                cardBatchTestSummary.setStrokeColor(ContextCompat.getColor(requireContext(), R.color.md_theme_outline));
                tvBatchTestSummary.setText(getString(R.string.msg_testing_all, allProxies.size()));
                tvBatchTestSummary.setTextColor(ContextCompat.getColor(requireContext(), R.color.md_theme_onSurface));
            }
            viewModel.testAllProxies();
        });

        if (btnBuyProxy != null) {
            btnBuyProxy.setOnClickListener(v -> openBuyProxyPage());
        }
        btnImportBulk.setOnClickListener(v -> showBulkImportDialog());
        btnExportAll.setOnClickListener(v -> startExportProxiesToTxt());

        viewModel.getProxies().observe(getViewLifecycleOwner(), list -> {
            allProxies = list != null ? list : new ArrayList<>();
            applyFilter();
        });

        viewModel.getSelectedProxy().observe(getViewLifecycleOwner(), selected -> {
            if (selected != null) {
                adapter.setActiveProxyId(selected.getId());
            } else {
                adapter.setActiveProxyId(-1L);
            }
        });

        viewModel.isBatchTesting().observe(getViewLifecycleOwner(), testing -> {
            boolean running = testing != null && testing;
            progressBatchTest.setVisibility(running ? View.VISIBLE : View.GONE);
            btnTestAll.setEnabled(!running);
        });

        ProxyRepository.BatchTestSummary currentSummary = viewModel.getBatchTestSummary().getValue();
        if (currentSummary != null) {
            lastShownBatchEventId = currentSummary.getEventId();
        }
        viewModel.getBatchTestSummary().observe(getViewLifecycleOwner(), summary -> {
            if (summary != null && summary.getEventId() > lastShownBatchEventId) {
                lastShownBatchEventId = summary.getEventId();
                if (cardBatchTestSummary != null && tvBatchTestSummary != null) {
                    boolean hasErrors = summary.getFailedCount() > 0;
                    int color = ContextCompat.getColor(
                            requireContext(),
                            hasErrors ? R.color.status_error : R.color.status_connected
                    );
                    cardBatchTestSummary.setVisibility(View.VISIBLE);
                    cardBatchTestSummary.setStrokeColor(color);
                    tvBatchTestSummary.setTextColor(color);
                    tvBatchTestSummary.setText(getString(R.string.msg_batch_test_summary,
                            summary.getTotalCount(), summary.getWorkingCount(), summary.getFailedCount()));
                }
            }
        });

        updateCloudBarUi();
    }

    @Override
    public void onResume() {
        super.onResume();
        if (primaryTab == TAB_CLOUD && !isCloudLoading
                && (cloudRequiresLogin || !hasLoadedCloudOnce)
                && GoogleAuthManager.getCurrentUser(requireContext()) != null) {
            loadCloudProxies();
        }
    }

    private boolean hasActiveStatusFilter() {
        return filterStatusActive || filterStatusError || filterStatusUnverified;
    }

    private void showStatusFilterDialog() {
        View dialogView = LayoutInflater.from(requireContext())
                .inflate(R.layout.dialog_proxy_status_filter, null);
        View rowActive = dialogView.findViewById(R.id.row_filter_status_active);
        View rowError = dialogView.findViewById(R.id.row_filter_status_error);
        View rowUnverified = dialogView.findViewById(R.id.row_filter_status_unverified);
        MaterialCheckBox cbActive = dialogView.findViewById(R.id.cb_filter_status_active);
        MaterialCheckBox cbError = dialogView.findViewById(R.id.cb_filter_status_error);
        MaterialCheckBox cbUnverified = dialogView.findViewById(R.id.cb_filter_status_unverified);

        cbActive.setChecked(filterStatusActive);
        cbError.setChecked(filterStatusError);
        cbUnverified.setChecked(filterStatusUnverified);

        rowActive.setOnClickListener(v -> cbActive.toggle());
        rowError.setOnClickListener(v -> cbError.toggle());
        rowUnverified.setOnClickListener(v -> cbUnverified.toggle());

        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.title_filter_proxy_status)
                .setView(dialogView)
                .setNeutralButton(R.string.action_clear_filter, (d, which) ->
                        setStatusFilters(false, false, false))
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_apply_filter, (d, which) ->
                        setStatusFilters(cbActive.isChecked(), cbError.isChecked(), cbUnverified.isChecked()))
                .show();
    }

    private void setStatusFilters(boolean active, boolean error, boolean unverified) {
        this.filterStatusActive = active;
        this.filterStatusError = error;
        this.filterStatusUnverified = unverified;
        updateStatusFilterButtonUi();
        applyFilter();
    }

    private void updateStatusFilterButtonUi() {
        if (btnStatusFilter == null || !isAdded()) {
            return;
        }
        Context ctx = requireContext();
        boolean active = hasActiveStatusFilter();
        btnStatusFilter.setSelected(active);
        if (active) {
            int bg = ContextCompat.getColor(ctx, R.color.md_theme_primary);
            int fg = ContextCompat.getColor(ctx, R.color.md_theme_onPrimary);
            btnStatusFilter.setBackgroundTintList(ColorStateList.valueOf(bg));
            btnStatusFilter.setStrokeColor(ColorStateList.valueOf(bg));
            btnStatusFilter.setTextColor(fg);
            btnStatusFilter.setIconTint(ColorStateList.valueOf(fg));
            int count = (filterStatusActive ? 1 : 0)
                    + (filterStatusError ? 1 : 0)
                    + (filterStatusUnverified ? 1 : 0);
            btnStatusFilter.setText(getString(R.string.action_filter_active, count));
        } else {
            int bg = ContextCompat.getColor(ctx, R.color.md_theme_surface);
            int stroke = ContextCompat.getColor(ctx, R.color.md_theme_outline);
            int fg = ContextCompat.getColor(ctx, R.color.md_theme_onSurfaceVariant);
            btnStatusFilter.setBackgroundTintList(ColorStateList.valueOf(bg));
            btnStatusFilter.setStrokeColor(ColorStateList.valueOf(stroke));
            btnStatusFilter.setTextColor(fg);
            btnStatusFilter.setIconTint(ColorStateList.valueOf(fg));
            btnStatusFilter.setText(R.string.action_filter);
        }
    }

    private void loadCloudProxies() {
        if (!isAdded() || isCloudLoading) {
            return;
        }
        isCloudLoading = true;
        cloudRequiresLogin = false;
        cloudErrorMessage = null;
        updateCloudBarUi();

        Context appCtx = requireContext().getApplicationContext();
        CloudSyncManager.fetchCloudProxies(appCtx, new CloudSyncManager.FetchCloudProxiesCallback() {
            @Override
            public void onLoaded(@NonNull List<ProxyConfig> proxies) {
                isCloudLoading = false;
                hasLoadedCloudOnce = true;
                cloudRequiresLogin = false;
                cloudErrorMessage = null;
                rawCloudProxies = proxies;
                if (isAdded()) {
                    updateCloudBarUi();
                    applyFilter();
                }
            }

            @Override
            public void onError(@NonNull String message) {
                isCloudLoading = false;
                cloudErrorMessage = message;
                cloudRequiresLogin = GoogleAuthManager.getCurrentUser(appCtx) == null;
                if (isAdded()) {
                    updateCloudBarUi();
                    applyFilter();
                }
            }
        });
    }

    private void importAllCloudProxiesLocally() {
        if (rawCloudProxies.isEmpty() || !isAdded()) {
            return;
        }
        viewModel.importCloudProxies(rawCloudProxies, count -> {
            if (!isAdded()) {
                return;
            }
            requireActivity().runOnUiThread(() -> Toast.makeText(
                    requireContext(),
                    count > 0
                            ? getString(R.string.msg_cloud_imported_count, count)
                            : getString(R.string.msg_cloud_all_already_local),
                    Toast.LENGTH_SHORT
            ).show());
        });
    }

    private void updateCloudBarUi() {
        if (cardCloudProxiesBar == null || !isAdded()) {
            return;
        }
        if (primaryTab != TAB_CLOUD) {
            cardCloudProxiesBar.setVisibility(View.GONE);
            return;
        }
        cardCloudProxiesBar.setVisibility(View.VISIBLE);
        if (isCloudLoading) {
            tvCloudProxiesStatus.setText(R.string.msg_cloud_proxies_loading);
            tvCloudProxiesStatus.setTextColor(ContextCompat.getColor(requireContext(), R.color.md_theme_onSurface));
            btnCloudSignIn.setVisibility(View.GONE);
            btnCloudImportLocal.setVisibility(View.GONE);
            btnCloudRefresh.setEnabled(false);
        } else if (cloudRequiresLogin) {
            tvCloudProxiesStatus.setText(R.string.msg_cloud_proxies_requires_login);
            tvCloudProxiesStatus.setTextColor(ContextCompat.getColor(requireContext(), R.color.md_theme_onSurfaceVariant));
            btnCloudSignIn.setVisibility(View.VISIBLE);
            btnCloudImportLocal.setVisibility(View.GONE);
            btnCloudRefresh.setEnabled(true);
        } else if (cloudErrorMessage != null && !cloudErrorMessage.isEmpty()) {
            tvCloudProxiesStatus.setText(cloudErrorMessage);
            tvCloudProxiesStatus.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_error));
            btnCloudSignIn.setVisibility(View.GONE);
            btnCloudImportLocal.setVisibility(View.GONE);
            btnCloudRefresh.setEnabled(true);
        } else {
            int count = rawCloudProxies.size();
            tvCloudProxiesStatus.setText(count > 0
                    ? getString(R.string.msg_cloud_proxies_count, count)
                    : getString(R.string.msg_cloud_proxies_empty));
            tvCloudProxiesStatus.setTextColor(ContextCompat.getColor(requireContext(), R.color.md_theme_onSurface));
            btnCloudSignIn.setVisibility(View.GONE);
            btnCloudImportLocal.setVisibility(count > 0 ? View.VISIBLE : View.GONE);
            btnCloudRefresh.setEnabled(true);
        }
    }

    private void applyFilter() {
        List<ProxyConfig> baseList;
        if (primaryTab == TAB_CLOUD) {
            baseList = CloudSyncManager.mergeCloudWithLocalTelemetry(rawCloudProxies, allProxies);
        } else if (primaryTab == TAB_PINNED) {
            baseList = new ArrayList<>();
            for (ProxyConfig p : allProxies) {
                if (p.isPinned()) {
                    baseList.add(p);
                }
            }
        } else {
            baseList = allProxies;
        }

        boolean statusFiltering = hasActiveStatusFilter();
        List<ProxyConfig> filtered = new ArrayList<>();
        for (ProxyConfig p : baseList) {
            if (statusFiltering && !matchesStatusFilter(p)) {
                continue;
            }
            if (!searchQuery.isEmpty()) {
                String hay = (p.getName() + " " + p.getHost() + ":" + p.getPort() + " " + p.getCountry() + " " + p.getExitIp())
                        .toLowerCase(Locale.ROOT);
                if (!hay.contains(searchQuery)) {
                    continue;
                }
            }
            filtered.add(p);
        }

        adapter.submitList(filtered);
        boolean isEmpty = filtered.isEmpty();
        layoutEmpty.setVisibility(isEmpty ? View.VISIBLE : View.GONE);
        recyclerProxies.setVisibility(isEmpty ? View.GONE : View.VISIBLE);
    }

    private boolean matchesStatusFilter(@NonNull ProxyConfig p) {
        long lat = p.getLatencyMs();
        boolean isFailed = lat == ProxyConfig.LATENCY_FAILED;
        boolean isUntested = lat == ProxyConfig.LATENCY_UNTESTED;
        boolean isActive = !isFailed && !isUntested && lat >= 0;
        return (filterStatusActive && isActive)
                || (filterStatusError && isFailed)
                || (filterStatusUnverified && isUntested);
    }

    private void openBuyProxyPage() {
        try {
            AppOpenAdManager.getInstance(requireContext()).suppressNextForegroundOpen();
            Intent browserIntent = new Intent(Intent.ACTION_VIEW, Uri.parse(BUY_PROXY_URL));
            startActivity(browserIntent);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(requireContext(), R.string.msg_no_browser_found, Toast.LENGTH_SHORT).show();
        }
    }

    private void openAddEditProxyScreen(long proxyId) {
        Intent intent = new Intent(requireContext(), AddEditProxyActivity.class);
        if (proxyId > 0) {
            intent.putExtra(AddEditProxyActivity.EXTRA_PROXY_ID, proxyId);
        }
        startActivity(intent);
    }

    @SuppressLint("ClickableViewAccessibility")
    private void showBulkImportDialog() {
        BottomSheetDialog sheet = new BottomSheetDialog(requireContext());
        View sheetView = LayoutInflater.from(requireContext()).inflate(R.layout.dialog_bulk_import, null);
        sheet.setContentView(sheetView);

        TextInputEditText etBulk = sheetView.findViewById(R.id.et_bulk_proxies);
        TextView tvValidCount = sheetView.findViewById(R.id.tv_bulk_valid_count);
        MaterialButton btnPickFile = sheetView.findViewById(R.id.btn_bulk_pick_file);
        MaterialButton btnPaste = sheetView.findViewById(R.id.btn_bulk_paste);
        MaterialButton btnClear = sheetView.findViewById(R.id.btn_bulk_clear);
        MaterialButton btnCancel = sheetView.findViewById(R.id.btn_bulk_cancel);
        MaterialButton btnConfirm = sheetView.findViewById(R.id.btn_bulk_confirm);

        activeBulkImportInput = etBulk;
        sheet.setOnDismissListener(d -> {
            if (activeBulkImportInput == etBulk) {
                activeBulkImportInput = null;
            }
        });

        Runnable updateCounter = () -> {
            String raw = etBulk.getText() != null ? etBulk.getText().toString() : "";
            int valid = ProxyFileHelper.countValidProxyLines(raw);
            tvValidCount.setText(getString(R.string.label_valid_proxy_lines, valid));
        };
        updateCounter.run();

        etBulk.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                updateCounter.run();
            }
            @Override public void afterTextChanged(Editable s) {}
        });

        // Allow vertical scrolling inside the large editor without dragging the BottomSheet
        etBulk.setOnTouchListener((v, event) -> {
            v.getParent().requestDisallowInterceptTouchEvent(true);
            if ((event.getAction() & MotionEvent.ACTION_MASK) == MotionEvent.ACTION_UP) {
                v.getParent().requestDisallowInterceptTouchEvent(false);
            }
            return false;
        });

        btnPickFile.setOnClickListener(v -> launchImportTxtPicker());

        btnPaste.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) requireContext().getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null && cm.getPrimaryClip().getItemCount() > 0) {
                CharSequence pasted = cm.getPrimaryClip().getItemAt(0).coerceToText(requireContext());
                if (pasted != null && pasted.length() > 0) {
                    String existing = etBulk.getText() != null ? etBulk.getText().toString().trim() : "";
                    String next = existing.isEmpty() ? pasted.toString() : (existing + "\n" + pasted);
                    etBulk.setText(next);
                    etBulk.setSelection(next.length());
                }
            }
        });

        btnClear.setOnClickListener(v -> etBulk.setText(""));
        btnCancel.setOnClickListener(v -> sheet.dismiss());
        btnConfirm.setOnClickListener(v -> {
            String raw = etBulk.getText() != null ? etBulk.getText().toString() : "";
            viewModel.importBulk(raw, count -> {
                if (isAdded()) {
                    requireActivity().runOnUiThread(() ->
                            Toast.makeText(requireContext(),
                                    getString(R.string.msg_imported_count, count),
                                    Toast.LENGTH_SHORT).show());
                }
            });
            sheet.dismiss();
        });

        sheet.setOnShowListener(dialogInterface -> {
            FrameLayout bottomSheet = sheet.findViewById(com.google.android.material.R.id.design_bottom_sheet);
            if (bottomSheet != null) {
                BottomSheetBehavior<FrameLayout> behavior = BottomSheetBehavior.from(bottomSheet);
                behavior.setSkipCollapsed(true);
                behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
            }
        });

        sheet.show();
    }

    private void launchImportTxtPicker() {
        try {
            importTxtLauncher.launch(new String[]{"text/plain", "text/*", "*/*"});
        } catch (ActivityNotFoundException e) {
            Toast.makeText(requireContext(),
                    getString(R.string.msg_import_file_failed, "No file picker"),
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void readProxiesFromTxtUri(@NonNull Uri uri) {
        Context appCtx = requireContext().getApplicationContext();
        fileIoExecutor.execute(() -> {
            try (InputStream in = appCtx.getContentResolver().openInputStream(uri)) {
                String content = ProxyFileHelper.readTextFromStream(in);
                int validCount = ProxyFileHelper.countValidProxyLines(content);
                if (!isAdded()) return;
                requireActivity().runOnUiThread(() -> {
                    if (validCount <= 0) {
                        Toast.makeText(requireContext(), R.string.msg_no_valid_proxy_in_file, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (activeBulkImportInput != null) {
                        String existing = activeBulkImportInput.getText() != null
                                ? activeBulkImportInput.getText().toString().trim()
                                : "";
                        String merged = existing.isEmpty() ? content.trim() : (existing + "\n" + content.trim());
                        activeBulkImportInput.setText(merged);
                        activeBulkImportInput.setSelection(merged.length());
                        Toast.makeText(requireContext(),
                                getString(R.string.msg_loaded_from_txt, validCount),
                                Toast.LENGTH_SHORT).show();
                    } else {
                        viewModel.importBulk(content, imported -> {
                            if (isAdded()) {
                                requireActivity().runOnUiThread(() ->
                                        Toast.makeText(requireContext(),
                                                getString(R.string.msg_imported_count, imported),
                                                Toast.LENGTH_SHORT).show());
                            }
                        });
                    }
                });
            } catch (Exception e) {
                if (!isAdded()) return;
                String err = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                requireActivity().runOnUiThread(() ->
                        Toast.makeText(requireContext(),
                                getString(R.string.msg_import_file_failed, err),
                                Toast.LENGTH_LONG).show());
            }
        });
    }

    private void startExportProxiesToTxt() {
        if (allProxies.isEmpty()) {
            Toast.makeText(requireContext(), R.string.msg_no_proxies_to_export, Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            exportTxtLauncher.launch(ProxyFileHelper.buildDefaultExportFileName());
        } catch (ActivityNotFoundException e) {
            Toast.makeText(requireContext(),
                    getString(R.string.msg_export_file_failed, "No file saver"),
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void writeProxiesToTxtUri(@NonNull Uri uri) {
        Context appCtx = requireContext().getApplicationContext();
        fileIoExecutor.execute(() -> {
            try {
                String exportText = viewModel.exportAllProxiesText();
                if (exportText == null || exportText.trim().isEmpty()) {
                    if (isAdded()) {
                        requireActivity().runOnUiThread(() ->
                                Toast.makeText(requireContext(), R.string.msg_no_proxies_to_export, Toast.LENGTH_SHORT).show());
                    }
                    return;
                }
                int exportedCount = ProxyFileHelper.countValidProxyLines(exportText);
                try (OutputStream out = openSafeOutputStream(appCtx, uri)) {
                    ProxyFileHelper.writeTextToStream(out, exportText);
                }
                viewModel.addLog(ProxyLogEntry.Level.INFO,
                        com.example.data.ProxyLogFormatter.getString(
                                appCtx, R.string.log_proxy_exported_txt, exportedCount));
                if (isAdded()) {
                    requireActivity().runOnUiThread(() ->
                            Toast.makeText(requireContext(),
                                    getString(R.string.msg_exported_txt_success, exportedCount),
                                    Toast.LENGTH_LONG).show());
                }
            } catch (Exception e) {
                if (!isAdded()) return;
                String err = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                requireActivity().runOnUiThread(() ->
                        Toast.makeText(requireContext(),
                                getString(R.string.msg_export_file_failed, err),
                                Toast.LENGTH_LONG).show());
            }
        });
    }

    private static OutputStream openSafeOutputStream(Context context, Uri uri) throws Exception {
        try {
            OutputStream stream = context.getContentResolver().openOutputStream(uri, "wt");
            if (stream != null) return stream;
        } catch (UnsupportedOperationException | IllegalArgumentException ignored) {
            // Fall back to default write mode for providers that do not support "wt"
        }
        return context.getContentResolver().openOutputStream(uri);
    }

    @Override
    public void onDestroyView() {
        activeBulkImportInput = null;
        super.onDestroyView();
    }

    @Override
    public void onDestroy() {
        fileIoExecutor.shutdownNow();
        super.onDestroy();
    }

    private void ensureLocalProxyAndRun(@NonNull ProxyConfig proxy, @NonNull java.util.function.Consumer<ProxyConfig> action) {
        if (proxy.getId() > 0) {
            action.accept(proxy);
            return;
        }
        ProxyConfig copy = proxy.copy();
        copy.setId(0L);
        viewModel.saveProxy(copy, () -> {
            if (isAdded()) {
                requireActivity().runOnUiThread(() -> action.accept(copy));
            }
        });
    }

    @Override
    public void onConnectProxy(ProxyConfig proxy) {
        if (proxy == null) return;
        ensureLocalProxyAndRun(proxy, saved -> {
            if (getActivity() instanceof ConnectFragment.HostActions) {
                ((ConnectFragment.HostActions) getActivity()).onRequestConnectProxy(saved.getId());
            }
        });
    }

    @Override
    public void onTestProxy(ProxyConfig proxy) {
        if (proxy == null) return;
        ensureLocalProxyAndRun(proxy, saved -> {
            Intent intent = new Intent(requireContext(), ProxyDetailActivity.class);
            intent.putExtra(ProxyDetailActivity.EXTRA_PROXY_ID, saved.getId());
            detailLauncher.launch(intent);
        });
    }

    @Override
    public void onEditProxy(ProxyConfig proxy) {
        if (proxy == null) return;
        ensureLocalProxyAndRun(proxy, saved -> openAddEditProxyScreen(saved.getId()));
    }

    @Override
    public void onDeleteProxy(ProxyConfig proxy) {
        if (proxy == null) return;
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.msg_delete_confirm_title)
                .setMessage(getString(R.string.msg_delete_confirm_body, proxy.getAddressDisplay()))
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_delete, (d, which) -> {
                    if (proxy.getId() > 0) {
                        viewModel.deleteProxy(proxy.getId());
                    } else {
                        CloudSyncManager.deleteCloudProxy(requireContext(), proxy, new CloudSyncManager.DeleteCloudProxyCallback() {
                            @Override
                            public void onDeleted() {
                                String targetKey = CloudSyncManager.buildProxyDocKey(proxy);
                                List<ProxyConfig> next = new ArrayList<>();
                                for (ProxyConfig item : rawCloudProxies) {
                                    if (!CloudSyncManager.buildProxyDocKey(item).equals(targetKey)) {
                                        next.add(item);
                                    }
                                }
                                rawCloudProxies = next;
                                if (isAdded()) {
                                    updateCloudBarUi();
                                    applyFilter();
                                    Toast.makeText(requireContext(), R.string.msg_cloud_proxy_deleted, Toast.LENGTH_SHORT).show();
                                }
                            }

                            @Override
                            public void onError(@NonNull String message) {
                                if (isAdded()) {
                                    Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show();
                                }
                            }
                        });
                    }
                })
                .show();
    }

    @Override
    public void onTogglePinProxy(ProxyConfig proxy) {
        if (proxy == null) return;
        boolean nextPinned = !proxy.isPinned();
        if (proxy.getId() > 0) {
            viewModel.setProxyPinned(proxy.getId(), nextPinned);
        } else {
            ProxyConfig copy = proxy.copy();
            copy.setId(0L);
            copy.setPinned(nextPinned);
            viewModel.saveProxy(copy, null);
        }
        Toast.makeText(
                requireContext(),
                getString(nextPinned ? R.string.msg_proxy_pinned : R.string.msg_proxy_unpinned,
                        proxy.getDisplayTitle()),
                Toast.LENGTH_SHORT
        ).show();
        if (nextPinned && recyclerProxies != null) {
            recyclerProxies.post(() -> recyclerProxies.scrollToPosition(0));
        }
    }
}
