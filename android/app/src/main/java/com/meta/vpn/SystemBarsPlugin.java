package com.meta.vpn;

import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.Window;
import android.view.WindowManager;

import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

/**
 * SystemBars — paints the Android status bar and navigation bar to match the
 * app theme (BUG 2). There is no official Capacitor plugin for the navigation
 * bar, so this tiny app-local plugin does both bars in one call, plus the
 * light/dark icon contrast and the window background (on Android 15 the bars
 * are transparent under edge-to-edge, so the window background is what shows
 * through behind them).
 *
 * Registered from MainActivity. Called from www/app.js (applySystemBars);
 * if the bridge is unavailable the call is a no-op and the static colors in
 * styles.xml apply instead.
 */
@CapacitorPlugin(name = "SystemBars")
public class SystemBarsPlugin extends Plugin {

    @PluginMethod
    public void setColors(PluginCall call) {
        String statusBar = call.getString("statusBar", "#0b1512");
        String navBar = call.getString("navigationBar", "#0b1512");
        boolean lightIcons = call.getBoolean("lightIcons", true);
        getActivity().runOnUiThread(() -> {
            try {
                Window window = getActivity().getWindow();
                window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
                int statusColor = Color.parseColor(statusBar);
                int navColor = Color.parseColor(navBar);
                window.setStatusBarColor(statusColor);
                window.setNavigationBarColor(navColor);
                // Android 15 edge-to-edge: bars are transparent, the window
                // background shows through behind them.
                window.setBackgroundDrawable(new ColorDrawable(statusColor));
                WindowInsetsControllerCompat controller =
                        WindowCompat.getInsetsController(window, window.getDecorView());
                controller.setAppearanceLightStatusBars(!lightIcons);
                controller.setAppearanceLightNavigationBars(!lightIcons);
                call.resolve();
            } catch (Exception e) {
                call.reject("Failed to set system bar colors: " + e.getMessage());
            }
        });
    }
}
