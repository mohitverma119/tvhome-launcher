package com.mihir.tvhome;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

/**
 * A normal app can't shut the TV down or reboot it, but an accessibility service may ask the system to show
 * its power dialog (the one the remote's power key opens, with Power off / Restart).
 *
 * On the Sony it also hosts {@link PictureTuner}: it notes which app is in front (window-state events, package name
 * only; it never reads window content) and, only while an app is playing, takes a long press of OK to toggle
 * Dark Boost. A short OK press is passed straight back to the app. Every other key is untouched.
 */
public class PowerService extends AccessibilityService {
    private static final long LONG_PRESS_MS = 700;
    private static PowerService instance;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private volatile String fgPkg;
    private boolean okHeld, longFired;
    private final Runnable longPress = () -> {
        longFired = true;
        PictureTuner.toggleBoost(getApplicationContext());
    };

    @Override protected void onServiceConnected() { instance = this; }

    @Override public boolean onUnbind(Intent intent) { instance = null; return super.onUnbind(intent); }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || event.getPackageName() == null) return;
        String pkg = event.getPackageName().toString();
        if (pkg.equals("com.android.systemui") || pkg.equals("android")) return;   // toasts, volume bar, dialogs
        if (pkg.equals(fgPkg)) return;
        fgPkg = pkg;
        PictureTuner.onForeground(getApplicationContext(), pkg, () -> fgPkg);
    }

    @Override protected boolean onKeyEvent(KeyEvent e) {
        if (e.getKeyCode() != KeyEvent.KEYCODE_DPAD_CENTER) return false;
        // Keys we (or PictureTuner, via `input keyevent`) inject come from the virtual keyboard: never touch them.
        if (e.getDeviceId() == KeyCharacterMap.VIRTUAL_KEYBOARD) return false;
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            if (e.getRepeatCount() == 0) {
                okHeld = PictureTuner.watching(this, fgPkg);
                if (!okHeld) return false;
                longFired = false;
                handler.postDelayed(longPress, LONG_PRESS_MS);
            }
            return okHeld;
        }
        if (e.getAction() == KeyEvent.ACTION_UP && okHeld) {
            okHeld = false;
            handler.removeCallbacks(longPress);
            if (!longFired) replayOk();
            return true;
        }
        return false;
    }

    /** The app never saw the short press (we held it back to time it): hand it over now. */
    private void replayOk() {
        if (Build.VERSION.SDK_INT >= 33 && performGlobalAction(GLOBAL_ACTION_DPAD_CENTER)) return;
        new Thread(() -> {
            try { LocalAdb.shell(getApplicationContext(), "input keyevent 23", 5000); } catch (Exception ignored) { }
        }).start();
    }

    @Override public void onInterrupt() { }

    /** @return false if the service isn't enabled or the dialog couldn't be opened. */
    static boolean open() {
        PowerService s = instance;
        return s != null && s.performGlobalAction(GLOBAL_ACTION_POWER_DIALOG);
    }
}
