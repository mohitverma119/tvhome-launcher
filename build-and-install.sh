#!/usr/bin/env bash
# Build the launcher APK with the bare SDK tools (no Gradle) and install it on the Sony TV over adb.
# Adapted from github.com/mihirgupta0900/tv-home (MIT, see LICENSE-tv-home).
#
# This only installs the app and makes it the preferred Home; it does not disable anything. The system still
# opens the stock Google TV launcher (higher priority). To make this the real Home, disable the stock one:
#   adb shell pm disable-user --user 0 com.google.android.apps.tv.launcherx
# --uninstall re-enables it and restores it as Home.
#
#   build-and-install.sh              build + install + set as Home
#   build-and-install.sh --build      build only
#   build-and-install.sh --uninstall  stock launcher back as Home, remove this launcher
#
# Env: TV=192.168.29.214:5555  JAVA_HOME  ANDROID_HOME
set -euo pipefail
cd "$(dirname "$0")"

TV="${TV:-192.168.1.14:5555}"
STOCK_HOME="${STOCK_HOME:-com.google.android.tvlauncher/.MainActivity}"   # realme/Changhong TV
PKG=com.mihir.tvhome
ADB=(adb -s "$TV")

if [ "${1:-}" = "--uninstall" ]; then
  "${ADB[@]}" shell settings delete secure enabled_accessibility_services || true
  "${ADB[@]}" shell settings put secure accessibility_enabled 0 || true
  "${ADB[@]}" shell pm enable "${STOCK_HOME%%/*}"
  "${ADB[@]}" shell cmd package set-home-activity --user 0 "$STOCK_HOME"
  "${ADB[@]}" uninstall "$PKG" || true
  "${ADB[@]}" shell input keyevent KEYCODE_HOME
  echo "Stock launcher restored."
  exit 0
fi

# JDK 17 (brew openjdk@17, or any JDK on the path); Android SDK from Android Studio or brew.
if [ -z "${JAVA_HOME:-}" ]; then
  for j in /opt/homebrew/opt/openjdk@17 /usr/local/opt/openjdk@17 \
           "/Applications/Android Studio.app/Contents/jbr/Contents/Home"; do
    [ -x "$j/bin/javac" ] && JAVA_HOME="$j" && break
  done
fi
[ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/javac" ] || { echo "No JDK found. Install one: brew install openjdk@17"; exit 1; }
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
[ -d "$SDK/build-tools/34.0.0" ] || SDK=/opt/homebrew/share/android-commandlinetools
BT="$SDK/build-tools/34.0.0"
JAR="$SDK/platforms/android-34/android.jar"
B=build

rm -rf "$B" && mkdir -p "$B/gen" "$B/classes" "$B/dex"
"$BT/aapt2" compile --dir res -o "$B/res.zip"
"$BT/aapt2" link -o "$B/base.apk" -I "$JAR" --manifest AndroidManifest.xml --java "$B/gen" \
  -A assets --min-sdk-version 30 --target-sdk-version 30 "$B/res.zip"
javac -nowarn -Xlint:-options --release 11 -classpath "$JAR" -d "$B/classes" \
  $(find src "$B/gen" -name '*.java')
"$BT/d8" --min-api 30 --lib "$JAR" --output "$B/dex" $(find "$B/classes" -name '*.class')
cp "$B/base.apk" "$B/unsigned.apk"
(cd "$B/dex" && zip -q -u ../unsigned.apk classes.dex)
"$BT/zipalign" -f 4 "$B/unsigned.apk" "$B/aligned.apk"
[ -f debug.keystore ] || keytool -genkeypair -keystore debug.keystore -storepass android -keypass android \
  -alias tvhome -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=tvhome" >/dev/null 2>&1
"$BT/apksigner" sign --ks debug.keystore --ks-pass pass:android --out "$B/tvhome.apk" "$B/aligned.apk"
echo "built $B/tvhome.apk ($(wc -c < "$B/tvhome.apk") bytes)"

# ART on Android 12+ accepts a Baseline Profile in matching dex metadata at install.
PROFGEN="$SDK/cmdline-tools/latest/bin/profgen"
if [ ! -x "$PROFGEN" ]; then
  PROFGEN=$(command -v profgen || true)
fi
if [ -n "$PROFGEN" ] && [ -x "$PROFGEN" ]; then
  "$PROFGEN" bin baseline-prof.txt --apk "$B/tvhome.apk" --profile-format v0_1_5_s --output "$B/primary.prof"
  (cd "$B" && zip -q tvhome.dm primary.prof)
  echo "built $B/tvhome.dm"
fi
[ "${1:-}" = "--build" ] && exit 0

API=$("${ADB[@]}" shell getprop ro.build.version.sdk | tr -d '\r')
if [ -f "$B/tvhome.dm" ] && [ "${API:-0}" -ge 31 ]; then
  if ! "${ADB[@]}" install-multiple -r --no-incremental "$B/tvhome.apk" "$B/tvhome.dm"; then
    echo "Dex metadata install failed. Retrying the APK on its own."
    "${ADB[@]}" install -r "$B/tvhome.apk"
  fi
else
  "${ADB[@]}" install -r "$B/tvhome.apk"
fi
"${ADB[@]}" shell pm grant "$PKG" android.permission.ACCESS_FINE_LOCATION
SVC="$PKG/$PKG.PowerService"   # Power button: opens the system power dialog (see README.md)
CUR=$("${ADB[@]}" shell settings get secure enabled_accessibility_services | tr -d '\r')
case "$CUR" in *"$SVC"*) ;; ""|null) CUR="$SVC" ;; *) CUR="$CUR:$SVC" ;; esac
"${ADB[@]}" shell settings put secure enabled_accessibility_services "$CUR"
"${ADB[@]}" shell settings put secure accessibility_enabled 1
"${ADB[@]}" shell cmd package set-home-activity --user 0 "$PKG/.MainActivity"
"${ADB[@]}" shell input keyevent KEYCODE_HOME
echo "Installed. Press Home on the remote. Undo: $0 --uninstall"
