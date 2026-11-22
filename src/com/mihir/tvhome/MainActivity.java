package com.mihir.tvhome;

import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.res.Resources;
import android.util.DisplayMetrics;
import android.util.Log;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Apple TV style home screen: clock top-left, pills top-right, the focused dock app's name over an
 * ambient glow, a dock of pinned apps, and every other app in a grid that scrolls up on Down.
 * Plain framework views only (no AndroidX), no network, no background work.
 */
public class MainActivity extends Activity {

    // Dock, hidden apps, Live TV and grid width come from res/values/config.xml.
    private String[] dockApps;
    private final Set<String> hidden = new HashSet<>();
    private int cols;

    static final class App {
        String pkg, label;
        ComponentName component;
        Drawable art;
        boolean isBanner;
        int color;
    }

    private final Map<String, Integer> colorCache = new HashMap<>();
    private final List<View> dockCards = new ArrayList<>();
    private final List<View> gridCards = new ArrayList<>();
    private final List<View> pills = new ArrayList<>();

    private HomeScrollView scroll;
    private LinearLayout content, dockRow;
    private FrameLayout hero;
    private LinearLayout grid;
    private View glow;
    private ImageView wallBack, wallFront;
    private String[] wallpapers = new String[0];
    private int wallIndex = -1;
    private long wallChangedAt;
    /** Apple-style ease-out: fast start, long soft landing, no bounce. */
    private static final Interpolator EASE = new PathInterpolator(0.2f, 0f, 0f, 1f);
    // Reorder: hold OK on a tile, move with the arrows, OK to place. The order is saved in preferences.
    private final List<App> ordered = new ArrayList<>();
    private String movingPkg;
    private boolean ignoreCenterUp;
    private TextView hint;
    private View glow2;
    private FrameLayout wallGroup;
    private float glowAlpha = 1f;
    private ValueAnimator scrollAnim;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable rotateWallpaper = this::nextWallpaper;
    static final long WALLPAPER_INTERVAL_MS = 10 * 60 * 1000;
    private TextView greeting, clock, ampm, date, title, appsLabel;
    private String ownerName = "", ownerNameAlt = "";
    private PillView wifiPill;
    private TextView vpnChip;
    private int glowColor = 0xFF3A3A3A;
    private ValueAnimator glowAnim;
    private int lastFocusedId = View.NO_ID;
    private boolean firstShow = true;
    private int packageSeq;

    private final BroadcastReceiver tick = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { updateClock(); updateWifi(); }
    };
    private final BroadcastReceiver packages = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { buildApps(); }
    };

    // ---------------------------------------------------------------- lifecycle

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        dockApps = getResources().getStringArray(R.array.dock_apps);
        hidden.addAll(Arrays.asList(getResources().getStringArray(R.array.hidden_apps)));
        hidden.add(getPackageName());
        cols = getResources().getInteger(R.integer.columns);
        ownerName = getString(R.string.owner_name).trim();
        ownerNameAlt = getString(R.string.owner_name_alt).trim();
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        setContentView(buildUi());
        buildApps();
        ArcRescue.start(getApplicationContext());

        IntentFilter pf = new IntentFilter();
        pf.addAction(Intent.ACTION_PACKAGE_ADDED);
        pf.addAction(Intent.ACTION_PACKAGE_REMOVED);
        pf.addAction(Intent.ACTION_PACKAGE_CHANGED);
        pf.addDataScheme("package");
        registerReceiver(packages, pf);
    }

    @Override
    protected void onResume() {
        super.onResume();
        IntentFilter tf = new IntentFilter(Intent.ACTION_TIME_TICK);
        tf.addAction(Intent.ACTION_TIME_CHANGED);
        tf.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        tf.addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION);
        tf.addAction(ConnectivityManager.CONNECTIVITY_ACTION);
        registerReceiver(tick, tf);
        updateClock();
        updateWifi();
        // Every return to home (from an app or anywhere) starts on the first dock app.
        if (!dockCards.isEmpty()) {
            dockCards.get(0).requestFocus();
            smoothScrollY(0);
        }
        // Catch installs/removals that happened while another app was in front.
        if (getPackageManager().getChangedPackages(packageSeq) != null) buildApps();
        if (firstShow) { firstShow = false; playEntrance(); }
        // New photo on return if the current one has been up for the full interval.
        if (wallIndex < 0 || SystemClock.elapsedRealtime() - wallChangedAt >= WALLPAPER_INTERVAL_MS) nextWallpaper();
        else scheduleWallpaper(WALLPAPER_INTERVAL_MS - (SystemClock.elapsedRealtime() - wallChangedAt));
    }

    private boolean initialFocusDone;

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        // First time the window is really up (e.g. launched as Home at boot) start on the first app, not the top bar.
        if (hasFocus && !initialFocusDone) {
            initialFocusDone = true;
            if (!dockCards.isEmpty() && movingPkg == null) {
                dockCards.get(0).requestFocus();
                // Boot: the system can hand focus to the top bar after this; re-assert once the first frame is up.
                handler.postDelayed(() -> {
                    View f = getCurrentFocus();
                    if (movingPkg == null && !dockCards.isEmpty() && (f == null || pills.contains(f))) dockCards.get(0).requestFocus();
                }, 1500);
            }
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (movingPkg != null) endMove();
        handler.removeCallbacks(rotateWallpaper);
        unregisterReceiver(tick);
    }

    @Override
    protected void onDestroy() {
        unregisterReceiver(packages);
        super.onDestroy();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (movingPkg != null) endMove();
        // Home pressed while already home: jump back to the first dock app.
        if (!dockCards.isEmpty()) dockCards.get(0).requestFocus();
        smoothScrollY(0);
    }

    @Override
    public void onBackPressed() {
        // Home has nowhere to go back to; Back from the top bar, any other tile or the grid returns to the first tile.
        if (dockCards.isEmpty()) return;
        View first = dockCards.get(0);
        if (getCurrentFocus() != first || scroll.getScrollY() > 0) first.requestFocus();
    }

    // ---------------------------------------------------------------- layout

    private View buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        // Wallpaper: two stacked layers so a new photo can crossfade in over the old one. The group's alpha
        // dims the photo while browsing the grid (black root shows through), instead of a full-screen overlay.
        // The darkening scrim is baked into each photo when it is decoded: every full-screen blended layer costs
        // ~10 ms per frame on this TV's Mali-G31.
        wallGroup = new FrameLayout(this) {
            @Override public boolean hasOverlappingRendering() { return false; }
        };
        wallBack = wallpaperLayer();
        wallFront = wallpaperLayer();
        wallGroup.addView(wallBack, new FrameLayout.LayoutParams(-1, -1));
        wallGroup.addView(wallFront, new FrameLayout.LayoutParams(-1, -1));
        root.addView(wallGroup, new FrameLayout.LayoutParams(-1, -1));
        try {
            wallpapers = getAssets().list("wallpapers");
        } catch (java.io.IOException ignored) { }

        glow2 = new View(this);
        glow2.setAlpha(0f);
        root.addView(glow2, glowParams());
        glow2.setScaleX(GLOW_STRETCH);
        glow = new View(this);
        root.addView(glow, glowParams());
        glow.setScaleX(GLOW_STRETCH);
        setGlow(glowColor);

        scroll = new HomeScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setFillViewport(true);
        root.addView(scroll, new FrameLayout.LayoutParams(-1, -1));

        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setClipChildren(false);
        content.setClipToPadding(false);
        scroll.addView(content, new FrameLayout.LayoutParams(-1, -2));

        // Hero: exactly one screen tall, header on top, title + dock at the bottom.
        hero = new FrameLayout(this);
        hero.setClipChildren(false);
        int screenH = getResources().getDisplayMetrics().heightPixels;
        content.addView(hero, new LinearLayout.LayoutParams(-1, screenH));

        hero.addView(buildHeader(), lp(-1, -2, Gravity.TOP, dp(48), dp(36), dp(48), 0));

        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setClipChildren(false);
        bottom.setClipToPadding(false);
        hero.addView(bottom, lp(-1, -2, Gravity.BOTTOM, dp(48), 0, dp(48), dp(30)));

        title = text(34, "sans-serif-light", Color.WHITE);
        title.setShadowLayer(dp(18), 0, 0, 0x66000000);
        title.setSingleLine(true);
        bottom.addView(title, new LinearLayout.LayoutParams(-2, -2));
        ((LinearLayout.LayoutParams) title.getLayoutParams()).setMargins(dp(8), 0, 0, dp(14));
        title.setVisibility(View.GONE); // names show under the focused tile, like Apple TV

        dockRow = new LinearLayout(this);
        dockRow.setOrientation(LinearLayout.HORIZONTAL);
        dockRow.setGravity(Gravity.CENTER);
        dockRow.setClipChildren(false);
        dockRow.setClipToPadding(false);
        dockRow.setPadding(dp(20), dp(22), dp(20), dp(40));
        GradientDrawable band = new GradientDrawable();
        band.setCornerRadius(dp(30));
        band.setColor(0x4D000000);
        band.setStroke(dp(1), 0x14FFFFFF);
        dockRow.setBackground(band);
        bottom.addView(dockRow, new LinearLayout.LayoutParams(-1, -2));

        appsLabel = text(11, "sans-serif-medium", 0x99FFFFFF);
        appsLabel.setText("ALL APPS");
        appsLabel.setLetterSpacing(0.22f);
        content.addView(appsLabel, llp(-2, -2, dp(68), dp(8), 0, dp(18)));

        grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setClipChildren(false);
        grid.setClipToPadding(false);
        content.addView(grid, llp(-1, -2, dp(68), 0, dp(68), dp(160)));

        hint = text(13, "sans-serif-medium", Color.WHITE);
        hint.setText("Move with the arrow keys    \u2022    OK to place");
        hint.setPadding(dp(22), dp(10), dp(22), dp(10));
        GradientDrawable hintBg = new GradientDrawable();
        hintBg.setCornerRadius(dp(20));
        hintBg.setColor(0xCC000000);
        hint.setBackground(hintBg);
        hint.setVisibility(View.GONE);
        root.addView(hint, lp(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, dp(12), 0, 0));
        return root;
    }

    private View buildHeader() {
        FrameLayout header = new FrameLayout(this);
        header.setClipChildren(false);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        greeting = text(10, "sans-serif-medium", 0xB3FFFFFF);
        greeting.setLetterSpacing(0.25f);
        greeting.setSingleLine(true);
        greeting.setPadding(0, 0, dp(16), 0);
        left.addView(greeting);

        LinearLayout clockRow = new LinearLayout(this);
        clockRow.setGravity(Gravity.BOTTOM);
        clock = text(54, "sans-serif-thin", Color.WHITE);
        clock.setIncludeFontPadding(false);
        clockRow.addView(clock);
        ampm = text(12, "sans-serif-light", 0xCCFFFFFF);
        clockRow.addView(ampm, llp(-2, -2, dp(6), 0, 0, dp(8)));
        left.addView(clockRow, llp(-2, -2, 0, dp(2), 0, dp(2)));

        date = text(10, "sans-serif-medium", 0x99FFFFFF);
        date.setSingleLine(true);
        date.setPadding(0, 0, dp(16), 0); // letterSpacing is not counted in the measured width
        date.setLetterSpacing(0.22f);
        left.addView(date);
        for (TextView t : new TextView[]{greeting, clock, ampm, date}) t.setShadowLayer(dp(10), 0, dp(1), 0xB3000000);
        header.addView(left, new FrameLayout.LayoutParams(dp(420), -2, Gravity.START | Gravity.TOP));

        LinearLayout right = new LinearLayout(this);
        right.setGravity(Gravity.CENTER_VERTICAL);
        right.setClipChildren(false);
        wifiPill = pill("Wi-Fi", R.drawable.ic_wifi_off);
        wifiPill.setOnClickListener(v -> launch(new Intent(Settings.ACTION_WIFI_SETTINGS)));
        PillView settings = pill("Settings", R.drawable.ic_settings);
        settings.setOnClickListener(v -> launch(new Intent(Settings.ACTION_SETTINGS)));
        PillView power = pill("Power", R.drawable.ic_power);
        power.setOnClickListener(v -> openPowerDialog());
        // VPN status: green when any VPN network is up. Focusable; click opens the VPN page (see openVpn).
        vpnChip = text(12, "sans-serif-medium", 0xF2FFFFFF);
        vpnChip.setGravity(Gravity.CENTER);
        vpnChip.setPadding(dp(9), 0, dp(9), 0); // icon only: 9 + 20 + 9 = 38dp wide = 38dp tall, exactly round like the pills
        vpnChip.setMinWidth(dp(38));
        GradientDrawable vpnBg = new GradientDrawable();
        vpnBg.setCornerRadius(dp(19));
        vpnBg.setColor(0x66000000);
        vpnBg.setStroke(dp(1), 0x33FFFFFF);
        vpnChip.setBackground(vpnBg);
        vpnChip.setId(View.generateViewId());
        vpnChip.setFocusable(true);
        vpnChip.setOnClickListener(v -> openVpn());
        vpnChip.setOnFocusChangeListener((v, has) -> {
            vpnBg.setColor(has ? 0xF2FFFFFF : 0x66000000);
            v.animate().scaleX(has ? 1.08f : 1f).scaleY(has ? 1.08f : 1f).setInterpolator(EASE).setDuration(240).start();
            if (has) { smoothScrollY(0); fadeGlow(1f); }
        });
        pills.add(vpnChip);   // visually the leftmost of the top bar
        right.addView(vpnChip, llp(-2, dp(38), 0, 0, 0, 0));
        for (PillView p : new PillView[]{wifiPill, settings, power}) {
            right.addView(p, llp(-2, dp(38), dp(10), 0, 0, 0));
            pills.add(p);
        }
        header.addView(right, new FrameLayout.LayoutParams(-2, -2, Gravity.END | Gravity.TOP));
        return header;
    }

    private PillView pill(String label, int iconRes) {
        PillView p = new PillView(this);
        p.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        p.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        p.setGravity(Gravity.CENTER);
        p.setFocusable(true);
        p.setId(View.generateViewId());
        p.label = label;
        p.iconRes = iconRes;
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(19));
        bg.setColor(0x66000000);
        bg.setStroke(dp(1), 0x33FFFFFF);
        p.setBackground(bg);
        p.apply();
        p.setOnFocusChangeListener((v, has) -> {
            p.focused = has;
            p.apply();
            bg.setColor(has ? 0xF2FFFFFF : 0x66000000);
            v.animate().scaleX(has ? 1.08f : 1f).scaleY(has ? 1.08f : 1f)
                    .setInterpolator(EASE).setDuration(240).start();
            if (has) { lastFocusedId = v.getId(); smoothScrollY(0); fadeGlow(1f); }
        });
        return p;
    }

    // ---------------------------------------------------------------- apps

    private void buildApps() {
        PackageManager pm = getPackageManager();
        android.content.pm.ChangedPackages changed = pm.getChangedPackages(packageSeq);
        if (changed != null) packageSeq = changed.getSequenceNumber();
        Intent q = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
        Map<String, App> byPkg = new HashMap<>();
        for (ResolveInfo ri : pm.queryIntentActivities(q, 0)) {
            ActivityInfo ai = ri.activityInfo;
            if (hidden.contains(ai.packageName) || byPkg.containsKey(ai.packageName)) continue;
            App a = new App();
            a.pkg = ai.packageName;
            a.label = String.valueOf(ri.loadLabel(pm));
            a.component = new ComponentName(ai.packageName, ai.name);
            int bannerRes = ai.banner != 0 ? ai.banner : ai.applicationInfo.banner;
            Drawable banner = hiRes(pm, ai.applicationInfo, bannerRes, DisplayMetrics.DENSITY_XXHIGH);
            if (banner == null) banner = ai.loadBanner(pm);
            if (banner == null) banner = ai.applicationInfo.loadBanner(pm);
            a.isBanner = banner != null;
            Drawable icon = banner != null ? banner
                    : hiRes(pm, ai.applicationInfo, ai.getIconResource(), DisplayMetrics.DENSITY_XXXHIGH);
            a.art = icon != null ? icon : ri.loadIcon(pm);
            Log.d("tvhome", a.pkg + (a.isBanner ? " banner " : " icon ")
                    + a.art.getIntrinsicWidth() + "x" + a.art.getIntrinsicHeight());
            a.color = sampleColor(a.pkg, a.art);
            byPkg.put(a.pkg, a);
        }

        // Order: the saved order, then (first run) the configured dock apps, then everything else A-Z.
        ordered.clear();
        boolean hasSaved = false;
        for (String p : getPreferences(MODE_PRIVATE).getString("order", "").split(",")) {
            if (!p.isEmpty() && byPkg.containsKey(p)) { ordered.add(byPkg.remove(p)); hasSaved = true; }
        }
        if (!hasSaved) for (String p : dockApps) if (byPkg.containsKey(p)) ordered.add(byPkg.remove(p));
        List<App> rest = new ArrayList<>(byPkg.values());
        Collections.sort(rest, (x, y) -> x.label.compareToIgnoreCase(y.label));
        ordered.addAll(rest);
        layoutApps();
    }

    /** First `cols` apps fill the dock band, the rest the grid: one tile size everywhere. */
    private void layoutApps() {
        int dockN = Math.min(cols, ordered.size());
        dockRow.removeAllViews();
        grid.removeAllViews();
        dockCards.clear();
        gridCards.clear();

        for (int i = 0; i < cols; i++) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1f);
            p.setMargins(i == 0 ? 0 : dp(10), 0, i == cols - 1 ? 0 : dp(10), 0);
            dockRow.addView(i < dockN ? tile(ordered.get(i), true) : new View(this), p);
        }

        List<App> rest = ordered.subList(dockN, ordered.size());
        LinearLayout row = null;
        for (int i = 0; i < rest.size(); i++) {
            if (i % cols == 0) {
                row = new LinearLayout(this);
                row.setClipChildren(false);
                row.setClipToPadding(false);
                grid.addView(row, llp(-1, -2, 0, 0, 0, dp(48)));
            }
            View tile = tile(rest.get(i), false);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1f);
            p.setMargins(i % cols == 0 ? 0 : dp(10), 0, i % cols == cols - 1 ? 0 : dp(10), 0);
            row.addView(tile, p);
        }
        // Pad the last row so tiles keep their width.
        if (row != null) for (int i = rest.size() % cols; i != 0 && i < cols; i++) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, 1, 1f);
            p.setMargins(dp(10), 0, i == cols - 1 ? 0 : dp(10), 0);
            row.addView(new View(this), p);
        }
        appsLabel.setVisibility(rest.isEmpty() ? View.GONE : View.VISIBLE);
        wireFocus();

        if (movingPkg != null) {
            View c = cardFor(movingPkg);
            if (c != null) afterLayout(c::requestFocus);
            return;
        }
        if (dockN > 0) setGlow(ordered.get(0).color);
        View last = lastFocusedId == View.NO_ID ? null : findViewById(lastFocusedId);
        // Only restore focus onto an app tile. At boot the framework's default focus lands on the first view in
        // the tree (the Wi-Fi pill); that must not be remembered and restored after the apps load.
        if (last != null && last.getTag() instanceof App) last.requestFocus();
        else if (!dockCards.isEmpty()) dockCards.get(0).requestFocus();
    }

    private View cardFor(String pkg) {
        for (View c : dockCards) if (((App) c.getTag()).pkg.equals(pkg)) return c;
        for (View c : gridCards) if (((App) c.getTag()).pkg.equals(pkg)) return c;
        return null;
    }

    /** New views have no size until the next layout pass; scrolling/focus maths must wait for it. */
    private void afterLayout(Runnable r) {
        content.getViewTreeObserver().addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
            @Override public void onGlobalLayout() {
                content.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                r.run();
            }
        });
    }

    // ---------------------------------------------------------------- reorder

    private void startMove(App app, View card) {
        movingPkg = app.pkg;
        ignoreCenterUp = true; // the key-up of the long press that got us here
        card.setPressed(false);
        layoutApps(); // rebuild so the moving tile gets its left/right arrows right away
        hint.setAlpha(0f);
        hint.setVisibility(View.VISIBLE);
        hint.animate().alpha(1f).setDuration(200).start();
    }

    private void moveBy(int delta) {
        int i = -1;
        for (int k = 0; k < ordered.size(); k++) if (ordered.get(k).pkg.equals(movingPkg)) i = k;
        int j = Math.max(0, Math.min(ordered.size() - 1, i + delta));
        if (i < 0 || j == i) return;
        ordered.add(j, ordered.remove(i));
        layoutApps();
    }

    private void endMove() {
        String keep = movingPkg;
        movingPkg = null;
        hint.setVisibility(View.GONE);
        StringBuilder sb = new StringBuilder();
        for (App a : ordered) sb.append(a.pkg).append(',');
        getPreferences(MODE_PRIVATE).edit().putString("order", sb.toString()).apply();
        layoutApps();
        View c = keep == null ? null : cardFor(keep);
        if (c != null) afterLayout(c::requestFocus);
    }

    private boolean handleMoveKey(KeyEvent e) {
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        switch (e.getKeyCode()) {
            case KeyEvent.KEYCODE_DPAD_LEFT: if (down) moveBy(-1); return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT: if (down) moveBy(1); return true;
            case KeyEvent.KEYCODE_DPAD_UP: if (down) moveBy(-cols); return true;
            case KeyEvent.KEYCODE_DPAD_DOWN: if (down) moveBy(cols); return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (e.getAction() == KeyEvent.ACTION_UP) {
                    if (ignoreCenterUp) ignoreCenterUp = false; else endMove();
                }
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (e.getAction() == KeyEvent.ACTION_UP) endMove();
                return true;
            default:
                return true;
        }
    }

    /** A 16:9 card with the app's banner; the name shows under it while focused. */
    private View tile(App app, boolean inDock) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setClipChildren(false);
        box.setClipToPadding(false);

        FrameLayout card = new AspectFrame(this);
        card.setId(View.generateViewId());
        card.setFocusable(true);
        card.setClickable(true);
        card.setTag(app);
        if (app.pkg.equals(movingPkg)) { card.setScaleX(1.1f); card.setScaleY(1.1f); }
        card.setLongClickable(true);
        card.setOnLongClickListener(v -> { startMove(app, v); return true; });
        card.setClipToOutline(true);
        card.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), dp(14));
            }
        });
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(app.isBanner ? 0xFF1C1C1E : darken(app.color, 0.45f));
        card.setBackground(bg);

        ImageView img = new ImageView(this);
        img.setImageDrawable(app.art);
        if (app.isBanner) {
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            card.addView(img, new FrameLayout.LayoutParams(-1, -1));
        } else {
            img.setScaleType(ImageView.ScaleType.FIT_CENTER);
            card.addView(img, new FrameLayout.LayoutParams(-1, -1));
            img.setPadding(dp(22), dp(14), dp(22), dp(14));
        }

        // Focus ring and sheen, drawn above the art.
        GradientDrawable ring = new GradientDrawable();
        ring.setCornerRadius(dp(14));
        ring.setStroke(dp(2), 0xFFFFFFFF);
        ring.setOrientation(GradientDrawable.Orientation.TL_BR);
        ring.setColors(new int[]{0x26FFFFFF, 0x00FFFFFF, 0x00FFFFFF});
        View shine = new View(this);
        shine.setBackground(ring);
        shine.setAlpha(0f);
        card.addView(shine, new FrameLayout.LayoutParams(-1, -1));

        // Move mode: left/right chevrons just outside the tile, in the gap to its neighbours (none at the list ends).
        FrameLayout holder = new FrameLayout(this);
        holder.setClipChildren(false);
        holder.setClipToPadding(false);
        holder.addView(card, new FrameLayout.LayoutParams(-1, -2));
        if (app.pkg.equals(movingPkg)) {
            int at = ordered.indexOf(app);
            if (at > 0) holder.addView(moveArrow("\u2039", Gravity.START, -dp(21)));
            if (at < ordered.size() - 1) holder.addView(moveArrow("\u203A", Gravity.END, dp(21)));
        }
        box.addView(holder, new LinearLayout.LayoutParams(-1, -2));

        TextView label = text(11, "sans-serif-medium", Color.WHITE);
        label.setText(app.label);
        label.setSingleLine(true);
        label.setGravity(Gravity.CENTER);
        label.setAlpha(0f);
        // Reserve no height: the name is drawn just below the tile, inside the band's bottom padding / the row gap.
        box.addView(label, llp(-1, dp(20), 0, dp(10), 0, -dp(30)));

        card.setOnClickListener(v -> launch(new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
                .setComponent(app.component)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)));
        card.setOnFocusChangeListener((v, has) -> {
            float s = has ? (app.pkg.equals(movingPkg) ? 1.1f : 1.08f) : 1f;
            v.animate().scaleX(s).scaleY(s)
                    .setInterpolator(EASE).setDuration(has ? 280 : 220).start();
            shine.animate().alpha(has ? 1f : 0f).setDuration(160).start();
            label.animate().alpha(has ? 1f : 0f).translationY(has ? dp(4) : 0).setDuration(200).start();
            if (!has) return;
            lastFocusedId = v.getId();
            if (inDock) {
                title.setText(app.label);
                title.animate().alpha(1f).setDuration(200).start();
                animateGlow(app.color);
                fadeGlow(1f);
                smoothScrollY(0);
            } else {
                fadeGlow(0.35f);
                title.animate().alpha(0f).setDuration(200).start();
                scrollToRow(box);
            }
        });

        (inDock ? dockCards : gridCards).add(card);
        return box;
    }

    /** White chevron with a dark halo, placed `shift` px outside the tile edge. */
    private TextView moveArrow(String glyph, int side, int shift) {
        TextView t = text(30, "sans-serif-medium", Color.WHITE);
        t.setText(glyph);
        t.setGravity(Gravity.CENTER);
        t.setIncludeFontPadding(false);
        t.setShadowLayer(dp(2), 0, 0, 0xFF000000);
        t.setTranslationX(shift);
        t.setLayoutParams(new FrameLayout.LayoutParams(dp(14), -2, side | Gravity.CENTER_VERTICAL));
        return t;
    }

    /** Explicit D-pad targets: one row per press, ends of rows and of the top bar don't wrap. */
    private void wireFocus() {
        int d = dockCards.size(), g = gridCards.size();
        for (int i = 0; i < pills.size(); i++) {
            View p = pills.get(i);
            p.setNextFocusLeftId(i == 0 ? p.getId() : pills.get(i - 1).getId());
            p.setNextFocusRightId(i == pills.size() - 1 ? p.getId() : pills.get(i + 1).getId());
            p.setNextFocusUpId(p.getId());
            p.setNextFocusDownId(d > 0 ? dockCards.get(Math.min(d - 1, d / 2)).getId() : p.getId());
        }
        int topId = wifiPill.getId();   // the VPN chip before it only exists while a VPN is up
        for (int i = 0; i < d; i++) {
            View c = dockCards.get(i);
            c.setNextFocusUpId(topId);
            c.setNextFocusLeftId(i == 0 ? c.getId() : dockCards.get(i - 1).getId());
            c.setNextFocusRightId(i == d - 1 ? c.getId() : dockCards.get(i + 1).getId());
            c.setNextFocusDownId(g > 0 ? gridCards.get(Math.min(i, g - 1)).getId() : c.getId());
        }
        int lastRow = (g - 1) / cols;
        for (int j = 0; j < g; j++) {
            View c = gridCards.get(j);
            int r = j / cols, col = j % cols;
            c.setNextFocusUpId(r == 0
                    ? (d > 0 ? dockCards.get(Math.min(col, d - 1)).getId() : topId)
                    : gridCards.get(j - cols).getId());
            c.setNextFocusDownId(j + cols < g ? gridCards.get(j + cols).getId()
                    : r < lastRow ? gridCards.get(g - 1).getId() : c.getId());
            c.setNextFocusLeftId(col == 0 ? c.getId() : gridCards.get(j - 1).getId());
            c.setNextFocusRightId(col == cols - 1 || j == g - 1 ? c.getId() : gridCards.get(j + 1).getId());
        }
    }

    private void scrollToRow(View tileBox) {
        View row = (View) tileBox.getParent();
        int y = grid.getTop() + row.getTop();
        int screenH = getResources().getDisplayMetrics().heightPixels;
        // First grid row: slide the dock band up to the top edge; later rows centre on screen.
        View band = (View) dockRow.getParent();
        int target = grid.indexOfChild(row) == 0
                ? hero.getTop() + band.getTop() + dockRow.getTop() - dp(22)
                : y - (int) (screenH * 0.42f);
        int max = Math.max(0, content.getHeight() - scroll.getHeight());
        smoothScrollY(Math.max(0, Math.min(target, max)));
    }

    // ---------------------------------------------------------------- inputs

    /** Opens the TV's own power dialog (Power off / Restart); a normal app can't power the TV down itself. */
    private void openPowerDialog() {
        if (!PowerService.open()) {
            Toast.makeText(this, "Power menu needs its accessibility service enabled (see tvhome-launcher/README.md)", Toast.LENGTH_LONG).show();
        }
    }

    // ---------------------------------------------------------------- status

    private void updateClock() {
        Calendar now = Calendar.getInstance();
        int h = now.get(Calendar.HOUR_OF_DAY);
        String hello = h < 5 ? "GOOD NIGHT" : h < 12 ? "GOOD MORNING" : h < 17 ? "GOOD AFTERNOON" : "GOOD EVENING";
        // Alternate names day by day (local calendar day), e.g. Pravya one day, Ritika the next.
        long day = (now.getTimeInMillis() + now.get(Calendar.ZONE_OFFSET) + now.get(Calendar.DST_OFFSET)) / 86_400_000L;
        String who = !ownerNameAlt.isEmpty() && day % 2 == 1 ? ownerNameAlt : ownerName;
        greeting.setText(who.isEmpty() ? hello : hello + ", " + who.toUpperCase(Locale.getDefault()));
        boolean is24 = android.text.format.DateFormat.is24HourFormat(this);
        clock.setText(new SimpleDateFormat(is24 ? "H:mm" : "h:mm", Locale.getDefault()).format(now.getTime()));
        ampm.setText(is24 ? "" : (h < 12 ? "AM" : "PM"));
        date.setText(new SimpleDateFormat("EEEE  d MMMM", Locale.getDefault()).format(now.getTime()).toUpperCase(Locale.getDefault()));
    }

    private void updateWifi() {
        String name = "Wi-Fi";
        int icon = R.drawable.ic_wifi_off;
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            Network net = cm == null ? null : cm.getActiveNetwork();
            NetworkCapabilities caps = net == null ? null : cm.getNetworkCapabilities(net);
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                name = "Ethernet";
                icon = R.drawable.ic_lan;
            } else {
                // realme TV: Location is off, so Android redacts WifiInfo (networkId -1, rssi -127, ssid unknown) even
                // while connected. Decide "connected" from the network's transport instead, which needs no location.
                NetworkCapabilities wifiCaps = findWifiCaps(cm, caps);
                if (wifiCaps != null) {
                    int rssi = Integer.MIN_VALUE;
                    WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
                    WifiInfo wi = wm == null ? null : wm.getConnectionInfo();
                    if (wi != null && wi.getNetworkId() != -1) {   // location on: SSID and RSSI are available
                        String s = wi.getSSID();
                        if (s != null && !s.contains("unknown ssid")) name = s.replace("\"", "");
                        rssi = wi.getRssi();
                    }
                    if (rssi <= -127) rssi = wifiCaps.getSignalStrength();   // NetworkCapabilities is not redacted
                    // Unknown strength (MIN_VALUE): connected, show full bars rather than a misleading "off"
                    int lvl = rssi == Integer.MIN_VALUE ? 3 : WifiManager.calculateSignalLevel(rssi, 4);
                    icon = lvl >= 3 ? R.drawable.ic_wifi_3 : lvl == 2 ? R.drawable.ic_wifi_2 : R.drawable.ic_wifi_1;
                } else {
                    name = "Offline";
                }
            }
        } catch (SecurityException ignored) { }
        wifiPill.label = name;
        wifiPill.setIconRes(icon);
        updateVpn();
    }

    /** Capabilities of the connected Wi-Fi network (the default one, or any non-VPN Wi-Fi when a VPN is default), else null. */
    private NetworkCapabilities findWifiCaps(ConnectivityManager cm, NetworkCapabilities active) {
        if (active != null && active.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                && active.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return active;
        if (cm == null) return null;
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities c = cm.getNetworkCapabilities(n);
            if (c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    && !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return c;
        }
        return null;
    }

    /** This TV has no VPN settings screen, so: the system VPN page if there is one, else the app providing the VPN, else Settings. */
    private void openVpn() {
        try {
            startActivity(new Intent("android.settings.VPN_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return;
        } catch (RuntimeException ignored) { }
        PackageManager pm = getPackageManager();
        for (ResolveInfo ri : pm.queryIntentServices(new Intent("android.net.VpnService"), 0)) {
            String pkg = ri.serviceInfo.packageName;
            Intent li = pm.getLeanbackLaunchIntentForPackage(pkg);
            if (li == null) li = pm.getLaunchIntentForPackage(pkg);
            if (li == null) continue;
            try { startActivity(li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return; } catch (RuntimeException ignored) { }
        }
        try { startActivity(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (RuntimeException ignored) { }
    }

    private void updateVpn() {
        boolean on = false;
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            if (cm != null) for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities c = cm.getNetworkCapabilities(n);
                if (c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) { on = true; break; }
            }
        } catch (RuntimeException ignored) { }
        // Shown only while a VPN is connected.
        vpnChip.setVisibility(on ? View.VISIBLE : View.GONE);
        if (!on) return;
        Drawable d = getResources().getDrawable(R.drawable.ic_vpn, getTheme()).mutate();
        d.setTint(0xFF4ADE80);
        d.setBounds(0, 0, dp(20), dp(20));
        vpnChip.setCompoundDrawablesRelative(d, null, null, null);
        vpnChip.setContentDescription("VPN connected");
    }

    // ---------------------------------------------------------------- glow

    static final float GLOW_STRETCH = 2.5f;

    /** The glow only needs the bottom strip around the dock; stretching a narrow view keeps the filled area small. */
    private FrameLayout.LayoutParams glowParams() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        return new FrameLayout.LayoutParams((int) (dm.widthPixels / GLOW_STRETCH), (int) (dm.heightPixels * 0.42f),
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
    }

    private GradientDrawable glowDrawable(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        g.setGradientCenter(0.5f, 0.667f);
        g.setGradientRadius(getResources().getDisplayMetrics().heightPixels * 0.42f * 0.73f);
        g.setColors(new int[]{withAlpha(color, 0.5f), withAlpha(color, 0.14f), Color.TRANSPARENT});
        return g;
    }

    private void setGlow(int color) {
        glowColor = color;
        glow.setBackground(glowDrawable(color));
    }

    /** Crossfade to a new colour between two static gradients: only alpha animates, nothing is re-drawn per frame. */
    private void animateGlow(int to) {
        if (to == glowColor) return;
        glowColor = to;
        glow2.setBackground(glowDrawable(to));
        glow2.animate().cancel();
        glow.animate().cancel();
        glow2.setAlpha(0f);
        glow2.animate().alpha(glowAlpha).setInterpolator(EASE).setDuration(420).start();
        glow.animate().alpha(0f).setInterpolator(EASE).setDuration(420).start();
        View t = glow; glow = glow2; glow2 = t;
    }

    private void fadeGlow(float alpha) {
        glowAlpha = alpha;
        glow.animate().alpha(alpha).setInterpolator(EASE).setDuration(300).start();
        // The grid sits over the photo's busiest middle part, so dim it while browsing apps.
        wallGroup.animate().alpha(alpha < 1f ? 0.45f : 1f).setInterpolator(EASE).setDuration(300).start();
    }

    /** One eased scroll animator, replaces ScrollView.smoothScrollTo (abrupt start, fixed short duration). */
    private void smoothScrollY(int y) {
        if (scrollAnim != null) scrollAnim.cancel();
        int from = scroll.getScrollY();
        if (from == y) return;
        scrollAnim = ValueAnimator.ofInt(from, y);
        scrollAnim.setDuration(Math.min(480, 260 + Math.abs(y - from) / 4));
        scrollAnim.setInterpolator(EASE);
        scrollAnim.addUpdateListener(a -> scroll.scrollTo(0, (int) a.getAnimatedValue()));
        scrollAnim.start();
    }

    // ---------------------------------------------------------------- wallpaper

    private ImageView wallpaperLayer() {
        ImageView v = new ImageView(this);
        v.setScaleType(ImageView.ScaleType.CENTER_CROP);
        return v;
    }

    /** Decode the next photo off the main thread, then crossfade it in over the current one. */
    private void nextWallpaper() {
        handler.removeCallbacks(rotateWallpaper);
        if (wallpapers.length == 0) return;
        if (wallIndex < 0) wallIndex = getPreferences(MODE_PRIVATE).getInt("wallpaper", -1);
        wallIndex = (wallIndex + 1) % wallpapers.length;
        getPreferences(MODE_PRIVATE).edit().putInt("wallpaper", wallIndex).apply();
        wallChangedAt = SystemClock.elapsedRealtime();
        String name = "wallpapers/" + wallpapers[wallIndex];
        new Thread(() -> {
            Bitmap bm = null;
            try (java.io.InputStream in = getAssets().open(name)) {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inPreferredConfig = Bitmap.Config.RGB_565;
                o.inMutable = true;
                bm = BitmapFactory.decodeStream(in, null, o);
                if (bm != null) bakeScrim(bm);
            } catch (java.io.IOException ignored) { }
            Bitmap result = bm;
            runOnUiThread(() -> showWallpaper(result));
        }).start();
        scheduleWallpaper(WALLPAPER_INTERVAL_MS);
    }

    /** Darker at the top (clock, pills) and bottom (dock) so text stays readable; drawn once, not per frame. */
    private void bakeScrim(Bitmap bm) {
        GradientDrawable scrim = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xB3000000, 0x40000000, 0x26000000, 0x8C000000, 0xE6000000});
        scrim.setBounds(0, 0, bm.getWidth(), bm.getHeight());
        scrim.draw(new Canvas(bm));
    }

    private void showWallpaper(Bitmap bm) {
        if (bm == null || isDestroyed()) return;
        // Swap roles: the old front becomes the back, the new photo fades in on top.
        ImageView old = wallFront;
        wallFront = wallBack;
        wallBack = old;
        ViewGroup root = (ViewGroup) wallFront.getParent();
        root.removeView(wallFront);
        root.addView(wallFront, 1, new FrameLayout.LayoutParams(-1, -1));
        wallFront.setImageBitmap(bm);
        wallFront.setAlpha(0f);
        wallFront.animate().alpha(1f).setDuration(firstWallpaper ? 600 : 2000).withEndAction(() -> {
            wallBack.setImageDrawable(null); // release the previous photo
        }).start();
        firstWallpaper = false;
    }

    private boolean firstWallpaper = true;

    private void scheduleWallpaper(long delay) {
        handler.removeCallbacks(rotateWallpaper);
        handler.postDelayed(rotateWallpaper, Math.max(1000, delay));
    }

    /** Average the banner's vivid pixels, then push saturation so the glow reads as a colour. */
    private int sampleColor(String pkg, Drawable d) {
        Integer cached = colorCache.get(pkg);
        if (cached != null) return cached;
        int color = 0xFF3A3A3A;
        try {
            Bitmap bm = Bitmap.createBitmap(24, 14, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bm);
            d.setBounds(0, 0, 24, 14);
            d.draw(c);
            float[] hsv = new float[3];
            double r = 0, g = 0, b = 0, w = 0;
            for (int y = 0; y < 14; y++) for (int x = 0; x < 24; x++) {
                int p = bm.getPixel(x, y);
                if (Color.alpha(p) < 128) continue;
                Color.colorToHSV(p, hsv);
                double weight = 0.05 + hsv[1] * hsv[2];
                r += Color.red(p) * weight; g += Color.green(p) * weight; b += Color.blue(p) * weight; w += weight;
            }
            bm.recycle();
            if (w > 0) {
                Color.colorToHSV(Color.rgb((int) (r / w), (int) (g / w), (int) (b / w)), hsv);
                if (hsv[1] > 0.12f) { hsv[1] = Math.max(hsv[1], 0.75f); hsv[2] = 0.85f; }
                else { hsv[1] = 0f; hsv[2] = 0.45f; }
                color = Color.HSVToColor(hsv);
            }
        } catch (RuntimeException ignored) { }
        colorCache.put(pkg, color);
        return color;
    }

    // ---------------------------------------------------------------- entrance

    private void playEntrance() {
        View header = hero.getChildAt(0);
        header.setAlpha(0f);
        header.setTranslationY(-dp(12));
        header.animate().alpha(1f).translationY(0).setDuration(500).setStartDelay(80).start();
        title.setAlpha(0f);
        title.animate().alpha(1f).setDuration(500).setStartDelay(200).start();
        for (int i = 0; i < dockRow.getChildCount(); i++) {
            View t = dockRow.getChildAt(i);
            t.setAlpha(0f);
            t.setTranslationY(dp(24));
            t.animate().alpha(1f).translationY(0).setInterpolator(new DecelerateInterpolator(2f))
                    .setDuration(450).setStartDelay(160 + i * 60L).start();
        }
    }

    // ---------------------------------------------------------------- helpers

    private boolean launch(Intent i) {
        try {
            if (!i.hasCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Load a drawable at a chosen (high) density so tiles stay sharp; null if the app doesn't have one. */
    private Drawable hiRes(PackageManager pm, ApplicationInfo app, int resId, int density) {
        if (resId == 0) return null;
        try {
            Resources r = pm.getResourcesForApplication(app);
            return r.getDrawableForDensity(resId, density, null);
        } catch (Exception e) {
            return null;
        }
    }

    private TextView text(float sp, String family, int color) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTypeface(Typeface.create(family, Typeface.NORMAL));
        t.setTextColor(color);
        return t;
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private static FrameLayout.LayoutParams lp(int w, int h, int gravity, int l, int t, int r, int b) {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(w, h, gravity);
        p.setMargins(l, t, r, b);
        return p;
    }

    private static LinearLayout.LayoutParams llp(int w, int h, int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(l, t, r, b);
        return p;
    }

    private static int withAlpha(int c, float a) {
        return Color.argb(Math.round(a * 255), Color.red(c), Color.green(c), Color.blue(c));
    }

    private static int darken(int c, float f) {
        return Color.rgb((int) (Color.red(c) * f), (int) (Color.green(c) * f), (int) (Color.blue(c) * f));
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (movingPkg != null) return handleMoveKey(e);
        return super.dispatchKeyEvent(e);
    }

    /** Round icon button that grows into a labelled pill while focused (Apple TV top bar). */
    final class PillView extends TextView {
        String label = "";
        int iconRes;
        boolean focused;

        PillView(Context c) { super(c); }

        void setIconRes(int res) { iconRes = res; apply(); }

        void apply() {
            int fg = focused ? 0xFF111111 : 0xF2FFFFFF;
            Drawable d = getResources().getDrawable(iconRes, MainActivity.this.getTheme()).mutate();
            d.setTint(fg);
            d.setBounds(0, 0, dp(20), dp(20));
            setCompoundDrawablesRelative(d, null, null, null);
            setText(focused ? label : "");
            setCompoundDrawablePadding(focused ? dp(8) : 0);
            setPadding(focused ? dp(16) : dp(9), 0, focused ? dp(18) : dp(9), 0);
            setTextColor(fg);
        }
    }

    /** 16:9 container. */
    static final class AspectFrame extends FrameLayout {
        AspectFrame(Context c) { super(c); }
        @Override protected void onMeasure(int w, int h) {
            int width = MeasureSpec.getSize(w);
            super.onMeasure(w, MeasureSpec.makeMeasureSpec(width * 9 / 16, MeasureSpec.EXACTLY));
        }
    }

    /** ScrollView that never auto-scrolls to the focused child; the activity scrolls it by row. */
    static final class HomeScrollView extends android.widget.ScrollView {
        HomeScrollView(Context c) { super(c); }
        @Override protected int computeScrollDeltaToGetChildRectOnScreen(android.graphics.Rect r) { return 0; }
    }
}
