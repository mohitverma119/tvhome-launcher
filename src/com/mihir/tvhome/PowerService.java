package com.mihir.tvhome;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.view.accessibility.AccessibilityEvent;

/**
 * A normal app can't shut the TV down or reboot it, but an accessibility service may ask the system to show
 * its power dialog (the one the remote's power key opens, with Power off / Restart). That is all this does:
 * it has no event types and no access to window content.
 */
public class PowerService extends AccessibilityService {
    private static PowerService instance;

    @Override protected void onServiceConnected() { instance = this; }

    @Override public boolean onUnbind(Intent intent) { instance = null; return super.onUnbind(intent); }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) { }

    @Override public void onInterrupt() { }

    /** @return false if the service isn't enabled or the dialog couldn't be opened. */
    static boolean open() {
        PowerService s = instance;
        return s != null && s.performGlobalAction(GLOBAL_ACTION_POWER_DIALOG);
    }
}
