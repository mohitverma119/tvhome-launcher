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
system to show that dialog. It never reads window content; on the Sony it also hosts the picture tuner below.

`build-and-install.sh` and `../sony_tv_debloat.sh` enable it (`--undo` / `--uninstall` switch it off). By hand:

    adb shell settings put secure enabled_accessibility_services com.mihir.tvhome/com.mihir.tvhome.PowerService
    adb shell settings put secure accessibility_enabled 1

Android switches the service off if the launcher is force-stopped; re-run the script to turn it back on.
While it is off the Power button only shows a message.

## HDR picture guard and Dark Boost (Sony only)
`PictureTuner` keeps dark HDR scenes watchable. Sony's picture values sit in the Realtek TV HAL
(`vendor.realtek.tv@1.0::IRtkTvService`), which SELinux lets only Sony's system-signed apps reach, so no app or adb
shell can set them directly. Instead it drives the TV's own Settings panel over the playing video through the local adb
connection (`LocalAdb`): open Picture > Advanced > Brightness, read the rows with `uiautomator`, step the values with
remote keys, read them back, close Settings. HDR has its own picture settings, so this only runs while HDR is on screen.

- **Guard**: the first time HDR plays after a firmware change (or once a week), it checks that Adv. contrast enhancer is
  Off and Gamma / Black level match the active preset, and fixes them if an update or reset changed them. About 10 s
  if nothing changed (the panel flashes once), about 20 s if it had to fix something.
- **Dark Boost** (default): every HDR video plays with Gamma -2 / Black level 58, because HDR keeps its own picture
  settings and the guard keeps Boost there; nothing switches per playback. Hold OK ~1 s during HDR to switch to
  Normal (Gamma 0 / Black level 55) for a film that looks washed out, and again to go back. ACE is Off in both. A short
  OK still goes to the app. A toast confirms.

`PowerService` sees only which app is in front (window-state events) and filters only the OK key, only while an app is
playing. adb triggers (DUMP permission, so the shell and system only):

    adb shell am broadcast -a com.mihir.tvhome.DARK_BOOST -n com.mihir.tvhome/.PictureReceiver
    adb shell am broadcast -a com.mihir.tvhome.PICTURE_CHECK -n com.mihir.tvhome/.PictureReceiver
