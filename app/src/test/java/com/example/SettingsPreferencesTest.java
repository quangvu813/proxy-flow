package com.example;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatDelegate;
import androidx.test.core.app.ApplicationProvider;

import com.example.data.ProxyDatabaseHelper;
import com.example.data.SettingsPreferences;
import com.example.data.SettingsPreferences.AppLanguage;
import com.example.data.SettingsPreferences.BatteryMode;
import com.example.data.SettingsPreferences.ThemeMode;
import com.example.ui.SettingsUiHelper;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.Locale;

/**
 * Unit tests verifying system-time theme mode, system language default,
 * multi-language localization resolution, and SQLite persistence in SettingsPreferences.
 */
@RunWith(RobolectricTestRunner.class)
public class SettingsPreferencesTest {

    @Test
    public void themeMode_defaultsToSystemTimeAndPersistsInSqlite() {
        Context context = ApplicationProvider.getApplicationContext();
        ProxyDatabaseHelper db = ProxyDatabaseHelper.getInstance(context);
        db.deleteSetting(SettingsPreferences.SQLITE_KEY_THEME_MODE);

        SettingsPreferences prefs = new SettingsPreferences(context);
        assertEquals(ThemeMode.SYSTEM_TIME, prefs.getThemeMode());

        // Daytime 06:00 - 17:59 -> Light
        assertEquals(AppCompatDelegate.MODE_NIGHT_NO,
                SettingsPreferences.resolveNightMode(ThemeMode.SYSTEM_TIME, 6));
        assertEquals(AppCompatDelegate.MODE_NIGHT_NO,
                SettingsPreferences.resolveNightMode(ThemeMode.SYSTEM_TIME, 14));
        assertEquals(AppCompatDelegate.MODE_NIGHT_NO,
                SettingsPreferences.resolveNightMode(ThemeMode.SYSTEM_TIME, 17));

        // Nighttime 18:00 - 05:59 -> Dark
        assertEquals(AppCompatDelegate.MODE_NIGHT_YES,
                SettingsPreferences.resolveNightMode(ThemeMode.SYSTEM_TIME, 18));
        assertEquals(AppCompatDelegate.MODE_NIGHT_YES,
                SettingsPreferences.resolveNightMode(ThemeMode.SYSTEM_TIME, 23));
        assertEquals(AppCompatDelegate.MODE_NIGHT_YES,
                SettingsPreferences.resolveNightMode(ThemeMode.SYSTEM_TIME, 5));

        prefs.setThemeMode(ThemeMode.DARK);
        assertEquals(ThemeMode.DARK, prefs.getThemeMode());
        assertTrue(db.hasSetting(SettingsPreferences.SQLITE_KEY_THEME_MODE));
        assertEquals("DARK", db.getSetting(SettingsPreferences.SQLITE_KEY_THEME_MODE, ""));

        prefs.setThemeMode(ThemeMode.LIGHT);
        assertEquals(ThemeMode.LIGHT, prefs.getThemeMode());
        assertEquals("LIGHT", db.getSetting(SettingsPreferences.SQLITE_KEY_THEME_MODE, ""));
    }

    @Test
    public void appLanguage_defaultsToSystemAndPersistsAllLanguagesInSqlite() {
        Context context = ApplicationProvider.getApplicationContext();
        ProxyDatabaseHelper db = ProxyDatabaseHelper.getInstance(context);
        db.deleteSetting(SettingsPreferences.SQLITE_KEY_LANGUAGE_TAG);

        SettingsPreferences prefs = new SettingsPreferences(context);
        assertEquals(AppLanguage.SYSTEM, prefs.getAppLanguage());
        assertEquals(AppLanguage.ID, AppLanguage.fromTag("in"));
        assertEquals(AppLanguage.ID, AppLanguage.fromTag("ID"));

        AppLanguage[] allLanguages = new AppLanguage[]{
                AppLanguage.VI,
                AppLanguage.EN,
                AppLanguage.KO,
                AppLanguage.JA,
                AppLanguage.DE,
                AppLanguage.ES,
                AppLanguage.ID,
                AppLanguage.IT,
                AppLanguage.AR,
                AppLanguage.HI,
                AppLanguage.PT
        };

        for (AppLanguage lang : allLanguages) {
            prefs.setAppLanguage(lang);
            assertEquals(lang, prefs.getAppLanguage());
            assertEquals(lang.getTag(), db.getSetting(SettingsPreferences.SQLITE_KEY_LANGUAGE_TAG, ""));
            assertFalse(SettingsUiHelper.formatLanguageLabel(context, lang).trim().isEmpty());

            Locale resolved = SettingsPreferences.resolveEffectiveLocale(context);
            assertEquals(Locale.forLanguageTag(lang.getTag()).getLanguage(), resolved.getLanguage());
        }

        prefs.setAppLanguage(AppLanguage.KO);
        assertEquals("설정", SettingsPreferences.getLocalizedContext(context).getString(R.string.title_settings));
        prefs.setAppLanguage(AppLanguage.JA);
        assertEquals("設定", SettingsPreferences.getLocalizedContext(context).getString(R.string.title_settings));
        prefs.setAppLanguage(AppLanguage.DE);
        assertEquals("Einstellungen", SettingsPreferences.getLocalizedContext(context).getString(R.string.title_settings));
        prefs.setAppLanguage(AppLanguage.ES);
        assertEquals("Ajustes", SettingsPreferences.getLocalizedContext(context).getString(R.string.title_settings));
        prefs.setAppLanguage(AppLanguage.ID);
        assertEquals("Pengaturan", SettingsPreferences.getLocalizedContext(context).getString(R.string.title_settings));
        prefs.setAppLanguage(AppLanguage.IT);
        assertEquals("Impostazioni", SettingsPreferences.getLocalizedContext(context).getString(R.string.title_settings));
        prefs.setAppLanguage(AppLanguage.AR);
        assertEquals("الإعدادات", SettingsPreferences.getLocalizedContext(context).getString(R.string.title_settings));
        prefs.setAppLanguage(AppLanguage.HI);
        assertEquals("सेटिंग्स", SettingsPreferences.getLocalizedContext(context).getString(R.string.title_settings));
        prefs.setAppLanguage(AppLanguage.PT);
        assertEquals("Definições", SettingsPreferences.getLocalizedContext(context).getString(R.string.title_settings));
    }

    @Test
    public void autoStopOnDisconnect_defaultsToFalseAndPersistsInSqlite() {
        Context context = ApplicationProvider.getApplicationContext();
        ProxyDatabaseHelper db = ProxyDatabaseHelper.getInstance(context);
        db.deleteSetting(SettingsPreferences.SQLITE_KEY_AUTO_STOP_DISCONNECT);

        SettingsPreferences prefs = new SettingsPreferences(context);
        assertFalse(prefs.isAutoStopOnDisconnectEnabled());

        prefs.setAutoStopOnDisconnectEnabled(true);
        assertTrue(prefs.isAutoStopOnDisconnectEnabled());
        assertEquals("true", db.getSetting(SettingsPreferences.SQLITE_KEY_AUTO_STOP_DISCONNECT, ""));

        prefs.setAutoStopOnDisconnectEnabled(false);
        assertFalse(prefs.isAutoStopOnDisconnectEnabled());
        assertEquals("false", db.getSetting(SettingsPreferences.SQLITE_KEY_AUTO_STOP_DISCONNECT, ""));
    }

    @Test
    public void vpnTimerMinutes_defaultsToAlwaysAndPersistsInSqlite() {
        Context context = ApplicationProvider.getApplicationContext();
        ProxyDatabaseHelper db = ProxyDatabaseHelper.getInstance(context);
        db.deleteSetting(SettingsPreferences.SQLITE_KEY_VPN_TIMER_MINUTES);

        SettingsPreferences prefs = new SettingsPreferences(context);
        assertEquals(SettingsPreferences.VPN_TIMER_ALWAYS, prefs.getVpnTimerMinutes());

        prefs.setVpnTimerMinutes(30);
        assertEquals(30, prefs.getVpnTimerMinutes());
        assertEquals("30", db.getSetting(SettingsPreferences.SQLITE_KEY_VPN_TIMER_MINUTES, ""));

        prefs.setVpnTimerMinutes(9999);
        assertEquals(SettingsPreferences.VPN_TIMER_MAX_MINUTES, prefs.getVpnTimerMinutes());

        prefs.setVpnTimerMinutes(SettingsPreferences.VPN_TIMER_ALWAYS);
        assertEquals(SettingsPreferences.VPN_TIMER_ALWAYS, prefs.getVpnTimerMinutes());
        assertEquals("0", db.getSetting(SettingsPreferences.SQLITE_KEY_VPN_TIMER_MINUTES, ""));
    }

    @Test
    public void batteryMode_defaultsToBalancePersistsAndScalesOnlyTelemetryAndLogging() {
        Context context = ApplicationProvider.getApplicationContext();
        ProxyDatabaseHelper db = ProxyDatabaseHelper.getInstance(context);
        db.deleteSetting(SettingsPreferences.SQLITE_KEY_BATTERY_MODE);

        SettingsPreferences prefs = new SettingsPreferences(context);
        assertEquals(BatteryMode.BALANCE, prefs.getBatteryMode());
        assertEquals(BatteryMode.PERFORMANCE, BatteryMode.fromStoredValue("perform"));
        assertEquals(BatteryMode.BATTERY_SAVER, BatteryMode.fromStoredValue("saver_battery"));
        assertEquals(BatteryMode.BALANCE, BatteryMode.fromStoredValue("unknown_value"));

        // Verify telemetry & logging scaling across all 3 modes
        assertEquals(1, BatteryMode.PERFORMANCE.getTelemetryPublishIntervalSeconds());
        assertTrue(BatteryMode.PERFORMANCE.shouldInspectTunPackets());
        assertTrue(BatteryMode.PERFORMANCE.shouldLogVerboseTraffic());

        assertEquals(2, BatteryMode.BALANCE.getTelemetryPublishIntervalSeconds());
        assertTrue(BatteryMode.BALANCE.shouldInspectTunPackets());
        assertTrue(BatteryMode.BALANCE.shouldLogVerboseTraffic());
        assertTrue(BatteryMode.BALANCE.getDnsLogDedupeMs() > BatteryMode.PERFORMANCE.getDnsLogDedupeMs());

        assertEquals(5, BatteryMode.BATTERY_SAVER.getTelemetryPublishIntervalSeconds());
        assertFalse(BatteryMode.BATTERY_SAVER.shouldInspectTunPackets());
        assertFalse(BatteryMode.BATTERY_SAVER.shouldLogVerboseTraffic());

        for (BatteryMode mode : BatteryMode.values()) {
            prefs.setBatteryMode(mode);
            assertEquals(mode, prefs.getBatteryMode());
            assertEquals(mode.name(), db.getSetting(SettingsPreferences.SQLITE_KEY_BATTERY_MODE, ""));
            assertFalse(SettingsUiHelper.formatBatteryModeTitle(context, mode).trim().isEmpty());
            assertFalse(SettingsUiHelper.formatBatteryModeDetail(context, mode).trim().isEmpty());
            assertFalse(SettingsUiHelper.formatBatteryModeSummary(context, mode).trim().isEmpty());
        }

        // Reset to default BALANCE and verify Settings UI binds both sub-rows cleanly
        db.deleteSetting(SettingsPreferences.SQLITE_KEY_BATTERY_MODE);
        context.setTheme(R.style.Theme_ProxyFlow);
        View settingsRoot = LayoutInflater.from(context).inflate(R.layout.fragment_settings, null);
        SettingsUiHelper.bind(context, settingsRoot);

        View rowMode = settingsRoot.findViewById(R.id.row_battery_saver_mode);
        View rowDesc = settingsRoot.findViewById(R.id.row_battery_saver_description);
        TextView tvModeValue = settingsRoot.findViewById(R.id.tv_battery_mode_value);

        assertTrue(rowMode != null && rowMode.isClickable());
        assertTrue(rowDesc != null && rowDesc.isClickable());
        assertEquals(
                SettingsUiHelper.formatBatteryModeSummary(context, BatteryMode.BALANCE),
                tvModeValue.getText().toString()
        );

        // Verify full-screen Battery Saver picker renders 3 modes and persists selection on tap
        com.example.ui.AppearancePickerActivity activity = org.robolectric.Robolectric.buildActivity(
                com.example.ui.AppearancePickerActivity.class,
                com.example.ui.AppearancePickerActivity.createIntent(
                        context, com.example.ui.AppearancePickerActivity.MODE_BATTERY_SAVER)
        ).setup().get();
        android.widget.LinearLayout container = activity.findViewById(R.id.container_picker_options);
        assertEquals(3, container.getChildCount());
        container.getChildAt(2).performClick();
        assertEquals(BatteryMode.BATTERY_SAVER, prefs.getBatteryMode());
        assertTrue(activity.isFinishing());
    }

    @Test
    public void vpnTimerDialog_rendersEnlargedCardsAndBlueSystemVpnLink() {
        com.example.ui.SettingsActivity activity = org.robolectric.Robolectric.buildActivity(
                com.example.ui.SettingsActivity.class).setup().get();
        SettingsPreferences prefs = new SettingsPreferences(activity);
        TextView tvTimerValue = activity.findViewById(R.id.tv_vpn_timer_value);

        activity.findViewById(R.id.row_setting_vpn_timer).performClick();

        android.app.Dialog latestDialog = org.robolectric.shadows.ShadowDialog.getLatestDialog();
        assertTrue(latestDialog instanceof androidx.appcompat.app.AlertDialog);
        assertTrue(latestDialog.isShowing());

        android.widget.LinearLayout optionsContainer = latestDialog.findViewById(R.id.ll_vpn_timer_options);
        android.view.View rowAdvanced = latestDialog.findViewById(R.id.row_vpn_timer_advanced_settings);
        TextView tvAdvanced = latestDialog.findViewById(R.id.tv_vpn_timer_advanced_settings);

        assertTrue(optionsContainer != null && optionsContainer.getChildCount() == 7);
        assertTrue(rowAdvanced != null && rowAdvanced.isClickable());
        assertTrue(tvAdvanced != null);
        assertEquals(
                activity.getString(R.string.action_go_to_advanced_settings),
                tvAdvanced.getText().toString()
        );
        assertEquals(
                androidx.core.content.ContextCompat.getColor(activity, R.color.md_theme_secondary),
                tvAdvanced.getCurrentTextColor()
        );

        // Select 30-minute card (index 2: ALWAYS, 15, 30)
        optionsContainer.getChildAt(2).performClick();
        assertEquals(30, prefs.getVpnTimerMinutes());
        assertEquals(SettingsUiHelper.formatTimerLabel(activity, 30), tvTimerValue.getText().toString());
        assertFalse(latestDialog.isShowing());

        // Reopen and tap blue "Đến cài đặt nâng cao" -> launches Android system VPN settings
        activity.findViewById(R.id.row_setting_vpn_timer).performClick();
        android.app.Dialog reopened = org.robolectric.shadows.ShadowDialog.getLatestDialog();
        reopened.findViewById(R.id.row_vpn_timer_advanced_settings).performClick();
        assertFalse(reopened.isShowing());

        android.content.Intent started = org.robolectric.Shadows.shadowOf(activity).getNextStartedActivity();
        assertTrue(started != null);
        assertEquals(android.provider.Settings.ACTION_VPN_SETTINGS, started.getAction());
    }
}
