package com.mihir.tvhome;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.view.accessibility.AccessibilityEvent;

/** Opens the system power dialog for the launcher's power controls. */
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
