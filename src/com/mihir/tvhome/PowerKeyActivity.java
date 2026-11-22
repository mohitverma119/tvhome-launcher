package com.mihir.tvhome;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
import android.widget.Toast;

/**
 * Makes one click of the remote's Power key open the power dialog (Power off / Restart) instead of sleeping.
 *
 * The key never reaches apps or accessibility services, and Android 14 has no short-press option for the dialog,
 * so the TV is set up (by the debloat script) to treat a click as a long press that "opens the assistant":
 * {@code power_button_long_press=5} plus {@code power_button_long_press_duration_ms=50}. On a TV the system then
 * starts whichever activity handles ACTION_ASSIST, which is this one (Google Assistant is disabled on the Sony).
 * Android ignores long presses while the TV is asleep, so Power still just wakes it.
 *
 * Only Power-button invocations open the dialog; any other assist request is ignored, as it was with no assistant.
 */
public class PowerKeyActivity extends Activity {
    private static final String TAG = "tvhome";
    private static final String INVOCATION_TYPE = "invocation_type";   // AssistUtils.INVOCATION_TYPE_KEY
    private static final int POWER_LONG_PRESS = 6;                      // AssistUtils.INVOCATION_TYPE_POWER_BUTTON_LONG_PRESS

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Bundle x = getIntent().getExtras();
        int type = x == null ? -1 : x.getInt(INVOCATION_TYPE, -1);
        Log.i(TAG, "assist invocation_type=" + type);
        if (type == POWER_LONG_PRESS || type == -1) {
            if (!PowerService.open()) {
                Toast.makeText(this, "Power menu needs the Home accessibility service (re-run the debloat script)",
                        Toast.LENGTH_LONG).show();
            }
        }
        finish();
    }
}
