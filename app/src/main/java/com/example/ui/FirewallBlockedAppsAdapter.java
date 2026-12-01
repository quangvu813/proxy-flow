package com.example.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.example.R;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.materialswitch.MaterialSwitch;

import java.util.ArrayList;
import java.util.List;

/**
 * RecyclerView adapter displaying the user's blocked apps list, where each app
 * can be individually toggled ON/OFF or removed from the list.
 */
public class FirewallBlockedAppsAdapter extends RecyclerView.Adapter<FirewallBlockedAppsAdapter.BlockedAppViewHolder> {

    public static final class BlockedAppRow {
        private final String packageName;
        private final String appName;
        @Nullable
        private final Drawable icon;
        private boolean enabled;

        public BlockedAppRow(@NonNull String packageName,
                             @NonNull String appName,
                             @Nullable Drawable icon,
                             boolean enabled) {
            this.packageName = packageName;
            this.appName = appName;
            this.icon = icon;
            this.enabled = enabled;
        }

        @NonNull
        public String getPackageName() {
            return packageName;
        }

        @NonNull
        public String getAppName() {
            return appName;
        }

        @Nullable
        public Drawable getIcon() {
            return icon;
        }

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }

    public interface Listener {
        void onToggleBlockedApp(@NonNull BlockedAppRow item, boolean enabled);

        void onRemoveBlockedApp(@NonNull BlockedAppRow item);
    }

    private final List<BlockedAppRow> items = new ArrayList<>();
    private final Listener listener;

    public FirewallBlockedAppsAdapter(@NonNull Listener listener) {
        this.listener = listener;
    }

    public void submitList(@NonNull List<BlockedAppRow> newItems) {
        items.clear();
        items.addAll(newItems);
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public BlockedAppViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_firewall_blocked_app, parent, false);
        return new BlockedAppViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull BlockedAppViewHolder holder, int position) {
        holder.bind(items.get(position), listener);
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class BlockedAppViewHolder extends RecyclerView.ViewHolder {
        private final MaterialCardView cardView;
        private final ImageView ivIcon;
        private final TextView tvName;
        private final TextView tvPackage;
        private final TextView tvStatus;
        private final MaterialSwitch switchEnabled;
        private final ImageButton btnDelete;

        BlockedAppViewHolder(@NonNull View itemView) {
            super(itemView);
            cardView = itemView.findViewById(R.id.card_blocked_app_item);
            ivIcon = itemView.findViewById(R.id.iv_blocked_app_icon);
            tvName = itemView.findViewById(R.id.tv_blocked_app_name);
            tvPackage = itemView.findViewById(R.id.tv_blocked_app_package);
            tvStatus = itemView.findViewById(R.id.tv_blocked_app_status);
            switchEnabled = itemView.findViewById(R.id.switch_blocked_app_enabled);
            btnDelete = itemView.findViewById(R.id.btn_delete_blocked_app);
        }

        void bind(@NonNull BlockedAppRow item, @NonNull Listener listener) {
            Context ctx = itemView.getContext();
            tvName.setText(item.getAppName());
            tvPackage.setText(item.getPackageName());
            if (item.getIcon() != null) {
                ivIcon.setImageDrawable(item.getIcon());
            } else {
                ivIcon.setImageResource(R.drawable.ic_apps);
            }

            renderStatus(ctx, item.isEnabled());

            switchEnabled.setContentDescription(item.getAppName());
            switchEnabled.setOnCheckedChangeListener(null);
            switchEnabled.setChecked(item.isEnabled());
            switchEnabled.setOnCheckedChangeListener((buttonView, isChecked) -> {
                if (!buttonView.isPressed() && isChecked == item.isEnabled()) {
                    return;
                }
                item.setEnabled(isChecked);
                renderStatus(ctx, isChecked);
                listener.onToggleBlockedApp(item, isChecked);
            });

            btnDelete.setOnClickListener(v -> listener.onRemoveBlockedApp(item));
            cardView.setOnClickListener(v -> switchEnabled.toggle());
        }

        private void renderStatus(@NonNull Context ctx, boolean enabled) {
            cardView.setAlpha(enabled ? 1.0f : 0.72f);
            if (enabled) {
                tvStatus.setText(R.string.status_firewall_app_blocking);
                tvStatus.setTextColor(ContextCompat.getColor(ctx, R.color.status_error));
                tvStatus.setBackgroundTintList(
                        ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.status_error_bg)));
            } else {
                tvStatus.setText(R.string.status_firewall_app_paused);
                tvStatus.setTextColor(ContextCompat.getColor(ctx, R.color.md_theme_onSurfaceVariant));
                tvStatus.setBackgroundTintList(
                        ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.md_theme_surfaceVariant)));
            }
        }
    }
}
