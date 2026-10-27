# Sony BRAVIA home screen

Apple TV-style launcher adapted for the Sony BRAVIA VU31 (Realtek, Android 14 Google TV) from
[mihirgupta0900/tv-home](https://github.com/mihirgupta0900/tv-home) (MIT, see `LICENSE-tv-home`;
wallpaper credits in `WALLPAPER-CREDITS.md`).

Changes for this TV:
- `res/values/config.xml`: dock and hidden apps for Sony.
- No Inputs button: switching inputs is left to the remote's own Input / TV key.
- `build-and-install.sh` installs and sets Home. To make it the real Home screen (boot + Home key) also run `adb shell pm disable-user --user 0 com.google.android.apps.tv.launcherx` (tested on this TV).
  `--uninstall` restores the stock launcher as Home.

Build needs JDK 17 and the Android SDK (platform 34, build-tools 34.0.0).

## Power button
The top-right Power button opens the TV's own power dialog (the one the remote's power key shows: Power off / Restart).
A normal app can't do that itself, so `PowerService` is a minimal accessibility service whose only job is to ask the
system to show that dialog. It has no event types and no access to window content.

`build-and-install.sh` and `../sony_tv_debloat.sh` enable it (`--undo` / `--uninstall` switch it off). By hand:

    adb shell settings put secure enabled_accessibility_services com.mihir.tvhome/com.mihir.tvhome.PowerService
    adb shell settings put secure accessibility_enabled 1

Android switches the service off if the launcher is force-stopped; re-run the script to turn it back on.
While it is off the Power button only shows a message.
