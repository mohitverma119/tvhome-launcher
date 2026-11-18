package com.mihir.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * HDR picture fixes for the Sony BRAVIA (Realtek), done through the TV's own Settings panel.
 *
 * Why the detour: Sony's picture values live in the Realtek TV HAL (vendor.realtek.tv IRtkTvService), which SELinux
 * only lets Sony's system-signed apps reach. Neither an app nor the adb shell may call it. What the shell may do is
 * open Settings over the playing video, press remote keys and read the screen (uiautomator), so that is what this
 * does, through {@link LocalAdb}. HDR keeps its own picture settings, so it only works while HDR is on screen.
 *
 * Two features:
 *  - Guard: the first time HDR plays after a firmware change (or once a week), check that Adv. contrast enhancer is
 *    Off and Gamma / Black level match the active preset, and put them back if an update or reset changed them.
 *    (ACE dims the backlight in dark scenes; Gamma +3 crushed shadows.)
 *  - Dark Boost: long-press OK during HDR playback toggles a brighter-shadows preset for very dark films.
 */
final class PictureTuner {
    private static final String TAG = "PictureTuner";

    static final class Preset {
        final String name, ace; final int gamma, black;
        Preset(String name, String ace, int gamma, int black) { this.name = name; this.ace = ace; this.gamma = gamma; this.black = black; }
    }
    static final Preset NORMAL = new Preset("Normal", "Off", 0, 55);
    static final Preset BOOST = new Preset("Dark Boost", "Off", -2, 58);
    /** HDR keeps its own picture settings, so the preset kept there is what every HDR video plays with: no per-playback
     *  switching needed. Boost is the default; long-press OK drops back to Normal for a film that looks washed out. */
    private static final boolean BOOST_BY_DEFAULT = true;

    private static final String ROW_ACE = "Adv. contrast enhancer", ROW_GAMMA = "Gamma", ROW_BLACK = "Black level";
    private static final List<String> ACE_LEVELS = Arrays.asList("Off", "Low", "Medium", "High");
    private static final List<String> TOP_MENU = Arrays.asList("Picture mode", "Auto picture mode", "Brightness", "Color", "Advanced");

    /** Windows that are not "the app being watched". */
    private static final Set<String> NOT_VIDEO = new HashSet<>(Arrays.asList(
            "com.mihir.tvhome", "com.android.systemui", "android", "com.android.tv.settings",
            "com.realtek.advancesetting", "com.google.android.apps.tv.launcherx", "com.google.android.tvlauncher",
            "com.android.vending", "com.google.android.katniss", "com.google.android.apps.tv.dreamx"));

    private static final long GUARD_EVERY_MS = 7L * 24 * 3600_000;
    private static final int KEY_UP = 19, KEY_DOWN = 20, KEY_LEFT = 21, KEY_RIGHT = 22, KEY_CENTER = 23;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> new Thread(r, "picture-tuner"));
    private static final AtomicBoolean BUSY = new AtomicBoolean();
    private static int guardGen;

    private PictureTuner() { }

    static boolean supported() { return "Sony".equalsIgnoreCase(Build.MANUFACTURER); }

    static boolean busy() { return BUSY.get(); }

    /** True while an app (not Home / Settings) is in front and playing sound: the only time long-press OK is taken. */
    static boolean watching(Context c, String fgPkg) {
        if (!supported() || fgPkg == null || NOT_VIDEO.contains(fgPkg) || BUSY.get()) return false;
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        return am != null && am.isMusicActive();
    }

    // ------------------------------------------------------------------ Dark Boost

    static void toggleBoost(Context app) {
        if (!BUSY.compareAndSet(false, true)) return;
        SharedPreferences p = prefs(app);
        boolean on = !p.getBoolean("boost", BOOST_BY_DEFAULT);
        Preset target = on ? BOOST : NORMAL;
        toast(app, on ? "Dark Boost: turning on…" : "Dark Boost: turning off…");
        WORKER.execute(() -> {
            try {
                Result r = apply(app, target, true);
                if (r == Result.NOT_HDR) toast(app, "Dark Boost works on HDR video only");
                else if (r == Result.OK) {
                    p.edit().putBoolean("boost", on).putLong("at", System.currentTimeMillis())
                            .putString("fp", Build.FINGERPRINT).apply();
                    toast(app, on ? "Dark Boost ON (Gamma " + BOOST.gamma + ", Black level " + BOOST.black + ")"
                                  : "Dark Boost OFF (Gamma " + NORMAL.gamma + ", Black level " + NORMAL.black + ")");
                } else toast(app, "Couldn't change the picture settings");
            } finally { BUSY.set(false); }
        });
    }

    // ------------------------------------------------------------------ Guard

    /** Called when a new app comes to the front. Schedules the HDR check if one is due. */
    static void onForeground(Context app, String pkg, Supplier<String> currentPkg) {
        if (!supported() || pkg == null || NOT_VIDEO.contains(pkg) || !guardDue(app)) return;
        int gen = ++guardGen;
        scheduleGuard(app, pkg, currentPkg, gen, 0);
    }

    private static boolean guardDue(Context app) {
        SharedPreferences p = prefs(app);
        return !Build.FINGERPRINT.equals(p.getString("fp", ""))
                || System.currentTimeMillis() - p.getLong("at", 0) > GUARD_EVERY_MS;
    }

    private static void scheduleGuard(Context app, String pkg, Supplier<String> currentPkg, int gen, int attempt) {
        if (attempt > 20) return;   // ~10 minutes of looking for HDR in this app, then wait for the next app start
        MAIN.postDelayed(() -> {
            if (gen != guardGen || !pkg.equals(currentPkg.get()) || !guardDue(app)) return;
            if (!watching(app, pkg)) { scheduleGuard(app, pkg, currentPkg, gen, attempt + 1); return; }
            if (!BUSY.compareAndSet(false, true)) { scheduleGuard(app, pkg, currentPkg, gen, attempt + 1); return; }
            WORKER.execute(() -> {
                boolean retry = true;
                try {
                    if (!hdrOnScreen(app)) return;
                    retry = false;
                    Preset target = prefs(app).getBoolean("boost", BOOST_BY_DEFAULT) ? BOOST : NORMAL;
                    toast(app, "Checking HDR picture settings…");
                    Result r = apply(app, target, true);
                    if (r == Result.OK) {
                        prefs(app).edit().putLong("at", System.currentTimeMillis()).putString("fp", Build.FINGERPRINT).apply();
                        if (lastChanged) toast(app, "HDR picture fix re-applied (" + target.name + ")");
                    } else retry = true;
                } catch (Exception e) {
                    Log.w(TAG, "guard: " + e);
                } finally {
                    BUSY.set(false);
                    if (retry) MAIN.post(() -> scheduleGuard(app, pkg, currentPkg, gen, attempt + 1));
                }
            });
        }, attempt == 0 ? 20_000 : 30_000);
    }

    private static boolean hdrOnScreen(Context app) {
        try {
            String n = sh(app, "dumpsys SurfaceFlinger | grep -cE 'isOpaque=.*dataspace=BT2020_(ITU_)?(PQ|HLG)'").trim();
            return !n.isEmpty() && Integer.parseInt(n) > 0;
        } catch (Exception e) {
            Log.w(TAG, "hdr check: " + e);
            return false;
        }
    }

    // ------------------------------------------------------------------ Settings automation

    enum Result { OK, NOT_HDR, FAILED }
    private static volatile boolean lastChanged;

    /** Opens Picture settings over the video, sets ACE / Gamma / Black level, verifies, and closes Settings. */
    private static Result apply(Context c, Preset t, boolean requireHdr) {
        lastChanged = false;
        try {
            // Each screen read costs ~3 s, so walk the menus blind (the layout is fixed) and verify everything with one
            // read before touching a value. Moving focus and opening menus changes nothing; only LEFT/RIGHT in a row does.
            sh(c, "am start -a android.settings.DISPLAY_SETTINGS");
            pause(1500);
            keys(c, KEY_UP, 6);                                    // top: Picture mode
            keys(c, KEY_DOWN, TOP_MENU.indexOf("Advanced"));
            keys(c, KEY_CENTER, 1);
            pause(1200);
            keys(c, KEY_UP, 3);
            keys(c, KEY_DOWN, 1);                                  // left column: Brightness
            keys(c, KEY_RIGHT, 1);                                 // first row of the Brightness list
            pause(800);
            Ui u = dump(c);
            List<String[]> rows = rows(u);
            List<String> labels = new ArrayList<>();
            for (String[] r : rows) labels.add(r[0]);
            if (!u.texts.contains("Video options") || !labels.contains(ROW_ACE) || !labels.contains(ROW_GAMMA)
                    || !labels.contains(ROW_BLACK) || labels.indexOf(u.focused) != 0)
                throw new IOException("not on the Brightness list: " + labels + " focus=" + u.focused);
            boolean hdr = u.texts.subList(0, Math.min(4, u.texts.size())).contains("HDR");   // header: "Advanced / Apps / HDR"
            if (requireHdr && !hdr) { close(c); return Result.NOT_HDR; }

            int at = 0;
            int aceNow = ACE_LEVELS.indexOf(value(rows, ROW_ACE));
            at = setRow(c, rows, labels, at, ROW_ACE, aceNow < 0 ? Integer.MIN_VALUE : aceNow, ACE_LEVELS.indexOf(t.ace));
            at = setRow(c, rows, labels, at, ROW_GAMMA, parse(value(rows, ROW_GAMMA)), t.gamma);
            setRow(c, rows, labels, at, ROW_BLACK, parse(value(rows, ROW_BLACK)), t.black);

            if (lastChanged) rows = rows(dump(c));
            boolean ok = t.ace.equals(value(rows, ROW_ACE)) && String.valueOf(t.gamma).equals(value(rows, ROW_GAMMA))
                    && String.valueOf(t.black).equals(value(rows, ROW_BLACK));
            close(c);
            Log.i(TAG, "applied " + t.name + " ok=" + ok + " changed=" + lastChanged);
            return ok ? Result.OK : Result.FAILED;
        } catch (Exception e) {
            Log.w(TAG, "apply " + t.name + ": " + e);
            try { close(c); } catch (Exception ignored) { }
            return Result.FAILED;
        }
    }

    /** Moves from row {@code at} to {@code label}, opens it and steps the value from {@code cur} to {@code want}. */
    private static int setRow(Context c, List<String[]> rows, List<String> labels, int at, String label, int cur, int want)
            throws Exception {
        if (cur == want) return at;
        if (cur == Integer.MIN_VALUE || want < -1000) throw new IOException("unknown value for " + label);
        int to = labels.indexOf(label);
        if (to != at) keys(c, to > at ? KEY_DOWN : KEY_UP, Math.abs(to - at));
        keys(c, KEY_CENTER, 1);
        pause(900);
        keys(c, want > cur ? KEY_RIGHT : KEY_LEFT, Math.abs(want - cur));
        pause(400);
        sh(c, "input keyevent 4");   // back to the list; the row keeps focus
        pause(900);
        lastChanged = true;
        return to;
    }

    /** Back out of Settings until the video app is in front again (never presses Back on the video itself). */
    private static void close(Context c) throws Exception {
        sh(c, "for i in 1 2 3 4 5 6; do dumpsys window | grep mCurrentFocus | grep -qE 'advancesetting|tv\\.settings' || break; "
                + "input keyevent 4; sleep 0.8; done");
    }

    // ------------------------------------------------------------------ screen reading

    private static final class Ui { final List<String> texts = new ArrayList<>(); String focused; }
    private static final Pattern NODE = Pattern.compile("<node ([^>]*)>");
    private static final Pattern TEXT = Pattern.compile("\\btext=\"([^\"]*)\"");

    private static Ui dump(Context c) throws Exception {
        for (int i = 0; i < 3; i++) {
            String x = sh(c, "uiautomator dump /sdcard/tvhome_pt.xml >/dev/null 2>&1; cat /sdcard/tvhome_pt.xml");
            if (x.contains("<hierarchy")) {
                Ui u = new Ui();
                boolean inFocus = false;
                Matcher m = NODE.matcher(x);
                while (m.find()) {
                    String a = m.group(1);
                    if (a.contains("focused=\"true\"")) inFocus = true;
                    Matcher t = TEXT.matcher(a);
                    String s = t.find() ? unescape(t.group(1)).trim() : "";
                    if (s.isEmpty()) continue;
                    u.texts.add(s);
                    if (inFocus && u.focused == null) u.focused = s;
                }
                return u;
            }
            pause(500);
        }
        throw new IOException("ui dump failed");
    }

    /** Brightness list: after the left column (ending in "Reset") come label/value pairs. */
    private static List<String[]> rows(Ui u) {
        List<String[]> out = new ArrayList<>();
        int i = u.texts.lastIndexOf("Reset");
        if (i < 0) return out;
        for (int k = i + 1; k + 1 < u.texts.size(); k += 2) out.add(new String[]{u.texts.get(k), u.texts.get(k + 1)});
        return out;
    }

    private static String value(List<String[]> rows, String label) {
        for (String[] r : rows) if (r[0].equals(label)) return r[1];
        return null;
    }

    private static int parse(String s) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return Integer.MIN_VALUE; }
    }

    private static String unescape(String s) {
        return s.replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
    }

    // ------------------------------------------------------------------ helpers

    private static void keys(Context c, int code, int times) throws Exception {
        if (times <= 0) return;
        StringBuilder b = new StringBuilder("input keyevent");
        for (int i = 0; i < times; i++) b.append(' ').append(code);
        sh(c, b.toString());
        pause(350);
    }

    private static String sh(Context c, String cmd) throws Exception {
        long t0 = System.currentTimeMillis();
        try { return LocalAdb.shell(c, cmd, 5000); }
        finally { Log.d(TAG, (System.currentTimeMillis() - t0) + " ms: " + (cmd.length() > 60 ? cmd.substring(0, 60) : cmd)); }
    }

    /** Runs the guard check right now (adb: am broadcast -a com.mihir.tvhome.PICTURE_CHECK). */
    static void checkNow(Context app) {
        if (!supported() || !BUSY.compareAndSet(false, true)) return;
        WORKER.execute(() -> {
            try {
                if (!hdrOnScreen(app)) { toast(app, "No HDR video on screen"); return; }
                Preset target = prefs(app).getBoolean("boost", BOOST_BY_DEFAULT) ? BOOST : NORMAL;
                Result r = apply(app, target, true);
                if (r == Result.OK) prefs(app).edit().putLong("at", System.currentTimeMillis()).putString("fp", Build.FINGERPRINT).apply();
                toast(app, r == Result.OK ? "HDR picture: " + target.name + (lastChanged ? " (fixed)" : " (already set)")
                                          : "Couldn't check the picture settings");
            } finally { BUSY.set(false); }
        });
    }

    private static void pause(long ms) { try { Thread.sleep(ms); } catch (InterruptedException ignored) { } }

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("picture", Context.MODE_PRIVATE); }

    private static void toast(Context app, String msg) {
        MAIN.post(() -> Toast.makeText(app, msg, Toast.LENGTH_LONG).show());
    }
}
