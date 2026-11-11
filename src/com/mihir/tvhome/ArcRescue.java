package com.mihir.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.SystemClock;
import android.util.Log;

/**
 * Cold-boot fix for an HDMI-ARC soundbar that is not picked up: after power is cut, the TV boots faster than the
 * soundbar, asks for ARC once while the soundbar is still starting, and never asks again (a restart fixes it).
 *
 * About a minute after boot, if ARC was working on an earlier boot but is missing now, switch HDMI-CEC off and on,
 * which makes the TV negotiate ARC again. An app may not change that setting, so it goes through {@link LocalAdb}.
 * It never acts if ARC was never seen (no soundbar), and tries at most twice per boot.
 */
final class ArcRescue {
    private static final String TAG = "ArcRescue";
    private static final long BOOT_WINDOW_MS = 10 * 60_000;   // only right after a boot, never when the process merely restarts later
    private static final long FIRST_CHECK_UPTIME_MS = 60_000;
    private static final long RETRY_GAP_MS = 30_000;
    private static final int MAX_TOGGLES = 2;
    private static boolean started;

    private ArcRescue() { }

    static synchronized void start(Context app) {
        if (started) return;
        started = true;
        new Thread(() -> run(app), "arc-rescue").start();
    }

    private static void run(Context app) {
        SharedPreferences p = app.getSharedPreferences("arc", Context.MODE_PRIVATE);
        try {
            if (!p.getBoolean("adb_ok", false)) {
                // One time: ask adbd to trust this app. The TV shows a prompt; pick "Always allow".
                LocalAdb.shell(app, "true", 5 * 60_000);
                p.edit().putBoolean("adb_ok", true).apply();
                Log.i(TAG, "local adb authorized");
            }
        } catch (Exception e) {
            Log.w(TAG, "local adb not available: " + e);
        }

        if (SystemClock.elapsedRealtime() > BOOT_WINDOW_MS) return;
        sleepUntilUptime(FIRST_CHECK_UPTIME_MS);
        for (int attempt = 0; attempt <= MAX_TOGGLES; attempt++) {
            if (hasArc(app)) {
                if (!p.getBoolean("seen", false)) p.edit().putBoolean("seen", true).apply();
                Log.i(TAG, "ARC is up");
                return;
            }
            if (!p.getBoolean("seen", false)) { Log.i(TAG, "no ARC and none ever seen: leaving it alone"); return; }
            if (attempt == MAX_TOGGLES) { Log.w(TAG, "ARC still missing after " + MAX_TOGGLES + " tries"); return; }
            try {
                Log.i(TAG, "ARC missing: toggling HDMI-CEC");
                LocalAdb.shell(app, "cmd hdmi_control cec_setting set hdmi_cec_enabled 0", 5000);
                Thread.sleep(3000);
                LocalAdb.shell(app, "cmd hdmi_control cec_setting set hdmi_cec_enabled 1", 5000);
            } catch (Exception e) {
                Log.w(TAG, "toggle failed: " + e);
                try {   // never leave CEC off
                    LocalAdb.shell(app, "cmd hdmi_control cec_setting set hdmi_cec_enabled 1", 5000);
                } catch (Exception ignored) { }
            }
            try { Thread.sleep(RETRY_GAP_MS); } catch (InterruptedException ie) { return; }
        }
    }

    private static void sleepUntilUptime(long uptimeMs) {
        long left = uptimeMs - SystemClock.elapsedRealtime();
        if (left > 0) try { Thread.sleep(left); } catch (InterruptedException ignored) { }
    }

    private static boolean hasArc(Context app) {
        AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return false;
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            int t = d.getType();
            if (t == AudioDeviceInfo.TYPE_HDMI_ARC || t == 29 /* TYPE_HDMI_EARC */) return true;
        }
        return false;
    }
}
