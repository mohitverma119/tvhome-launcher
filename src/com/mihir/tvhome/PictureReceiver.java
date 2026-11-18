package com.mihir.tvhome;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * adb triggers for {@link PictureTuner}, guarded by android.permission.DUMP so only the shell / system can send them:
 *   adb shell am broadcast -a com.mihir.tvhome.DARK_BOOST -n com.mihir.tvhome/.PictureReceiver      (toggle)
 *   adb shell am broadcast -a com.mihir.tvhome.PICTURE_CHECK -n com.mihir.tvhome/.PictureReceiver   (guard now)
 */
public class PictureReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        Context app = context.getApplicationContext();
        String a = intent.getAction();
        if ("com.mihir.tvhome.DARK_BOOST".equals(a)) PictureTuner.toggleBoost(app);
        else if ("com.mihir.tvhome.PICTURE_CHECK".equals(a)) PictureTuner.checkNow(app);
    }
}
