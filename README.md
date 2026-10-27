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

## Power menu (Power off / Restart)
The top-right Power button opens a dropdown. A normal app cannot shut the TV down, so choosing an option uses
`PowerService`, a minimal accessibility service that opens the system power dialog (the one the remote's power key
shows) and presses the matching button. It receives no events and only reads System UI windows.
`build-and-install.sh` and `../sony_tv_debloat.sh` enable it (and `--undo` / `--uninstall` switch it off). By hand:

    adb shell settings put secure enabled_accessibility_services com.mihir.tvhome/com.mihir.tvhome.PowerService
    adb shell settings put secure accessibility_enabled 1

While it is off the options just show a message. Switch it off by clearing that setting.
