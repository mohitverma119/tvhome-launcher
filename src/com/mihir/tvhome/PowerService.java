package com.mihir.tvhome;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.List;

/**
 * A normal app can't shut the TV down or reboot it. This service opens the system power dialog
 * (the one the remote's power key shows) and presses the button whose text matches.
 * It listens to no events and only ever reads System UI windows.
 */
public class PowerService extends AccessibilityService {
    private static PowerService instance;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private String[] pending;
    private int tries;

    @Override protected void onServiceConnected() { instance = this; }

    @Override public boolean onUnbind(Intent intent) { instance = null; return super.onUnbind(intent); }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) { }

    @Override public void onInterrupt() { }

    /** @return false if the service isn't enabled or the dialog couldn't be opened. */
    static boolean request(String... labels) {
        PowerService s = instance;
        if (s == null) return false;
        s.pending = labels;
        s.tries = 0;
        s.handler.removeCallbacksAndMessages(null);
        boolean ok = s.performGlobalAction(GLOBAL_ACTION_POWER_DIALOG);
        if (ok) s.handler.postDelayed(s::press, 400);
        return ok;
    }

    private void press() {
        if (pending == null) return;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root != null && "com.android.systemui".contentEquals(root.getPackageName())) {
            for (String label : pending) {
                List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByText(label);
                for (AccessibilityNodeInfo n : nodes) {
                    for (AccessibilityNodeInfo c = n; c != null; c = c.getParent()) {
                        if (c.isClickable()) {
                            Log.d("tvhome", "power: pressing '" + label + "'");
                            c.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                            pending = null;
                            return;
                        }
                    }
                }
            }
        }
        if (++tries < 12) handler.postDelayed(this::press, 300);
        else { Log.d("tvhome", "power: button not found"); pending = null; }
    }
}
