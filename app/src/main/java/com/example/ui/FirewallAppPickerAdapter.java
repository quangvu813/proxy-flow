package com.example.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.example.R;
import com.example.model.InstalledAppInfo;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.checkbox.MaterialCheckBox;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * RecyclerView adapter inside the Firewall dialog allowing the user to check apps
 * to block from accessing the internet.
 */
public class FirewallAppPickerAdapter extends RecyclerView.Adapter<FirewallAppPickerAdapter.AppHolder> {

    public interface OnSelectionChangedListener {
        void onSelectionChanged(int selectedCount);
    }

    private final List<InstalledAppInfo> allApps = new ArrayList<>();
    private final List<InstalledAppInfo> visibleApps = new ArrayList<>();
    private final Set<String> blockedPackages;
    private final OnSelectionChangedListener listener;
    private String currentQuery = "";

    public FirewallAppPickerAdapter(@NonNull Set<String> blockedPackages,
                                    @NonNull OnSelectionChangedListener listener) {
        this.blockedPackages = blockedPackages;
        this.listener = listener;
    }

    public void setApps(@NonNull List<InstalledAppInfo> apps) {
        allApps.clear();
        allApps.addAll(apps);
        allApps.sort((a, b) -> {
            boolean aBlocked = blockedPackages.contains(a.getPackageName());
            boolean bBlocked = blockedPackages.contains(b.getPackageName());
            if (aBlocked != bBlocked) {
                return aBlocked ? -1 : 1;
            }
            return 0;
        });
        applyFilter();
    }

    public void filter(String query) {
        this.currentQuery = query != null ? query.trim().toLowerCase(Locale.ROOT) : "";
        applyFilter();
    }

    public void notifySelectionReset() {
        notifyDataSetChanged();
        listener.onSelectionChanged(blockedPackages.size());
    }

    private void applyFilter() {
        visibleApps.clear();
        if (currentQuery.isEmpty()) {
            visibleApps.addAll(allApps);
        } else {
            for (InstalledAppInfo app : allApps) {
                String name = app.getAppName().toLowerCase(Locale.ROOT);
                String pkg = app.getPackageName().toLowerCase(Locale.ROOT);
                if (name.contains(currentQuery) || pkg.contains(currentQuery)) {
                    visibleApps.add(app);
                }
            }
        }
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public AppHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_installed_app, parent, false);
        return new AppHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull AppHolder holder, int position) {
        holder.bind(visibleApps.get(position));
    }

    @Override
    public int getItemCount() {
        return visibleApps.size();
    }

    final class AppHolder extends RecyclerView.ViewHolder {
        private final MaterialCardView cardView;
        private final ImageView ivIcon;
        private final TextView tvName;
        private final TextView tvPackage;
        private final TextView tvBadge;
        private final MaterialCheckBox cbSelected;

        AppHolder(@NonNull View itemView) {
            super(itemView);
            cardView = itemView.findViewById(R.id.card_installed_app);
            ivIcon = itemView.findViewById(R.id.iv_app_icon);
            tvName = itemView.findViewById(R.id.tv_app_name);
            tvPackage = itemView.findViewById(R.id.tv_app_package);
            tvBadge = itemView.findViewById(R.id.tv_app_routing_badge);
            cbSelected = itemView.findViewById(R.id.cb_app_selected);
        }

        void bind(InstalledAppInfo app) {
            Context ctx = itemView.getContext();
            String pkg = app.getPackageName();
            tvName.setText(app.getAppName());
            tvPackage.setText(pkg);
            if (app.getIcon() != null) {
                ivIcon.setImageDrawable(app.getIcon());
            } else {
                ivIcon.setImageResource(R.drawable.ic_apps);
            }

            boolean blocked = blockedPackages.contains(pkg);
            renderBadge(ctx, blocked);

            cbSelected.setContentDescription(app.getAppName());
            cbSelected.setOnCheckedChangeListener(null);
            cbSelected.setChecked(blocked);
            cbSelected.setOnCheckedChangeListener((buttonView, isChecked) -> {
                if (isChecked) {
                    blockedPackages.add(pkg);
                } else {
                    blockedPackages.remove(pkg);
                }
                renderBadge(ctx, isChecked);
                listener.onSelectionChanged(blockedPackages.size());
            });

            cardView.setOnClickListener(v -> cbSelected.performClick());
        }

        private void renderBadge(Context ctx, boolean blocked) {
            if (blocked) {
                tvBadge.setVisibility(View.VISIBLE);
                tvBadge.setText(R.string.badge_firewall_blocked);
                tvBadge.setTextColor(ContextCompat.getColor(ctx, R.color.status_error));
                tvBadge.setBackgroundTintList(
                        ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.status_error_bg)));
            } else {
                tvBadge.setVisibility(View.GONE);
            }
        }
    }
}
