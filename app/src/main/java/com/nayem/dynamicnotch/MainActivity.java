package com.nayem.dynamicnotch;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Settings app. Each section is its own tab/view (never all on one
 * page): Home (status + setup wizard), Calibration (camera fit),
 * Activities, Appearance, Test (labelled demos).
 */
public class MainActivity extends Activity {

    private LinearLayout content;
    private LinearLayout tabBar;
    private String tab = "home";
    private View rootView;

    private SharedPreferences prefs() { return Ui.prefs(this); }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        buildUi();
        // Measure the real M53 punch-hole once layout/insets are ready.
        rootView.post(() -> {
            IslandGeom.cutout(this, rootView);
            if ("home".equals(tab) || "calibration".equals(tab)) render();
        });
    }

    @Override protected void onResume() { super.onResume(); render(); }

    /** Runtime permissions are requested ONLY when the user enables
     *  that optional feature — never at startup. */
    private void requestPerms(String... perms) {
        java.util.List<String> want = new java.util.ArrayList<>();
        for (String perm : perms) {
            if (checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) {
                want.add(perm);
            }
        }
        if (!want.isEmpty()) {
            try { requestPermissions(want.toArray(new String[0]), 7); }
            catch (Exception ignored) {}
        }
    }

    private boolean hasPerm(String perm) {
        return checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED;
    }

    private void buildUi() {
        LinearLayout root = Ui.column(this);
        root.setBackgroundColor(Color.rgb(10, 11, 16));
        rootView = root;

        TextView title = Ui.text(this, "Dynamic Notch", 26, Ui.WHITE, true);
        title.setPadding(Ui.dp(this, 20), Ui.dp(this, 44), Ui.dp(this, 20), 0);
        root.addView(title);
        TextView sub = Ui.text(this, "iPhone Dynamic Island for your Galaxy M53 5G",
                13.5f, Ui.DIM, false);
        sub.setPadding(Ui.dp(this, 20), Ui.dp(this, 2), Ui.dp(this, 20), Ui.dp(this, 12));
        root.addView(sub);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        content = Ui.column(this);
        content.setPadding(Ui.dp(this, 16), Ui.dp(this, 4), Ui.dp(this, 16), Ui.dp(this, 24));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        tabBar = Ui.row(this);
        tabBar.setBackgroundColor(Color.rgb(18, 19, 26));
        tabBar.setPadding(Ui.dp(this, 6), Ui.dp(this, 8), Ui.dp(this, 6), Ui.dp(this, 14));
        String[][] tabs = {{"home", "Home"}, {"calibration", "Calibrate"},
                {"activities", "Activities"}, {"appearance", "Appearance"},
                {"test", "Test"}};
        for (String[] t : tabs) {
            TextView b = Ui.text(this, t[1], 13, Ui.DIM, true);
            b.setGravity(Gravity.CENTER);
            b.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
            b.setTag(t[0]);
            b.setOnClickListener(v -> { tab = t[0]; render(); });
            tabBar.addView(b, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        root.addView(tabBar);
        setContentView(root);
        render();
    }

    private void render() {
        if (content == null) return;
        for (int i = 0; i < tabBar.getChildCount(); i++) {
            TextView b = (TextView) tabBar.getChildAt(i);
            boolean active = tab.equals(b.getTag());
            b.setTextColor(active ? Ui.WHITE : Ui.FAINT);
            b.setBackground(active
                    ? Ui.rounded(Color.argb(52, 255, 255, 255), 12, this) : null);
        }
        content.removeAllViews();
        switch (tab) {
            case "calibration": renderCalibration(); break;
            case "activities": renderActivities(); break;
            case "appearance": renderAppearance(); break;
            case "test": renderTest(); break;
            default: renderHome(); break;
        }
    }

    // ---- shared building blocks -----------------------------------------
    private LinearLayout card(String heading) {
        LinearLayout c = Ui.column(this);
        c.setBackground(Ui.rounded(Color.argb(30, 255, 255, 255), 22, this));
        c.setPadding(Ui.dp(this, 18), Ui.dp(this, 16), Ui.dp(this, 18), Ui.dp(this, 16));
        Ui.margins(c, this, 0, 0, 0, 12);
        if (heading != null) {
            TextView h = Ui.text(this, heading, 16, Ui.WHITE, true);
            h.setPadding(0, 0, 0, Ui.dp(this, 8));
            c.addView(h);
        }
        content.addView(c);
        return c;
    }

    private Button primaryButton(String label, Runnable action) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(15);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setBackground(Ui.rounded(Ui.ACCENT, 16, this));
        b.setPadding(Ui.dp(this, 18), Ui.dp(this, 12), Ui.dp(this, 18), Ui.dp(this, 12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, Ui.dp(this, 6), 0, Ui.dp(this, 6));
        b.setLayoutParams(lp);
        b.setOnClickListener(v -> action.run());
        return b;
    }

    private Button ghostButton(String label, Runnable action) {
        Button b = primaryButton(label, action);
        b.setBackground(Ui.rounded(Color.argb(44, 255, 255, 255), 16, this));
        b.setTextColor(Ui.WHITE);
        return b;
    }

    private void body(LinearLayout parent, String s) {
        TextView t = Ui.text(this, s, 14, Ui.DIM, false);
        t.setLineSpacing(0, 1.25f);
        parent.addView(t);
    }

    private void toggleRow(LinearLayout parent, String label, String desc,
                           String key, boolean def) {
        toggleRow(parent, label, desc, key, def, null);
    }

    private void toggleRow(LinearLayout parent, String label, String desc,
                           String key, boolean def, Runnable onEnable) {
        LinearLayout row = Ui.row(this);
        row.setPadding(0, Ui.dp(this, 9), 0, Ui.dp(this, 9));
        LinearLayout texts = Ui.column(this);
        texts.addView(Ui.text(this, label, 15, Ui.WHITE, true));
        if (desc != null) texts.addView(Ui.text(this, desc, 12.5f, Ui.FAINT, false));
        row.addView(texts, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Switch sw = new Switch(this);
        sw.setChecked(prefs().getBoolean(key, def));
        sw.setOnCheckedChangeListener((v, checked) -> {
            prefs().edit().putBoolean(key, checked).apply();
            if (checked && onEnable != null) onEnable.run();
            refreshService();
        });
        row.addView(sw);
        parent.addView(row);
    }

    private void sliderRow(LinearLayout parent, String label, String key,
                           float min, float max, float def, String unit) {
        LinearLayout head = Ui.row(this);
        head.addView(Ui.text(this, label, 15, Ui.WHITE, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView value = Ui.text(this, "", 14, Ui.ACCENT, true);
        head.addView(value);
        parent.addView(head);
        SeekBar bar = new SeekBar(this);
        bar.setMax(200);
        float cur = prefs().getFloat(key, def);
        bar.setProgress(Math.round((cur - min) / (max - min) * 200f));
        value.setText(fmt(cur) + unit);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                float v = min + (max - min) * p / 200f;
                v = Math.round(v * 2f) / 2f;
                value.setText(fmt(v) + unit);
                if (fromUser) {
                    prefs().edit().putFloat(key, v).apply();
                    refreshService();
                    if ("calibration".equals(tab)) renderPreviewOnly();
                }
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {}
        });
        parent.addView(bar);
    }

    private String fmt(float v) {
        return v == Math.round(v) ? String.valueOf(Math.round(v))
                : String.format(java.util.Locale.US, "%.1f", v);
    }

    private void refreshService() {
        if (!IslandOverlayService.running) return;
        try {
            Intent i = new Intent(this, IslandOverlayService.class);
            i.setAction(IslandOverlayService.ACTION_REFRESH);
            startService(i);
        } catch (Exception ignored) {}
    }

    // ---- Home -------------------------------------------------------------
    private boolean overlayOk() { return Settings.canDrawOverlays(this); }

    private boolean notifAccessOk() {
        String s = Settings.Secure.getString(getContentResolver(),
                "enabled_notification_listeners");
        return s != null && s.contains(getPackageName());
    }

    private boolean accessibilityOk() {
        String s = Settings.Secure.getString(getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return s != null && s.contains(getPackageName());
    }

    private boolean batteryOk() {
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
    }

    private void renderHome() {
        boolean coreReady = overlayOk() && notifAccessOk();
        LinearLayout status = card("Island status");
        body(status, IslandOverlayService.running
                ? "Running — the island is live around your camera."
                : "Stopped. Grant the permissions below, then start the island.");
        body(status, "Required permissions: " + (overlayOk() ? 1 : 0)
                + (notifAccessOk() ? 1 : 0) + "/2 granted. Optional features "
                + "never block the island — see below.");
        body(status, IslandGeom.describe(this, rootView));
        body(status, NotchCore.RUST_OK
                ? "Rust core: libnotchcore.so loaded (v" + (NotchCore.RUST_VERSION / 100)
                        + "." + (NotchCore.RUST_VERSION % 100) + ") — geometry, spring "
                        + "physics and notification priority run in Rust."
                : "Rust core: FAILED to load — Java fallback active. Reinstall the APK.");
        if (IslandOverlayService.running) {
            status.addView(ghostButton("Stop island", () -> {
                prefs().edit().putBoolean("islandEnabled", false).apply();
                Intent i = new Intent(this, IslandOverlayService.class);
                i.setAction(IslandOverlayService.ACTION_STOP);
                try { startService(i); } catch (Exception ignored) {}
                content.postDelayed(this::render, 400);
            }));
        } else {
            status.addView(primaryButton("Start island", () -> {
                if (!overlayOk()) {
                    toast("First grant 'Display over other apps' below");
                    return;
                }
                prefs().edit().putBoolean("islandEnabled", true).apply();
                IslandOverlayService.start(this);
                content.postDelayed(this::render, 600);
            }));
        }
        LinearLayout quick = Ui.row(this);
        Button nc = ghostButton("Notification Center",
                () -> ShadeActivity.launch(this, "nc"));
        Button cc = ghostButton("Control Center",
                () -> ShadeActivity.launch(this, "cc"));
        quick.addView(nc, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        quick.addView(cc, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        status.addView(quick);

        // TIER 1 — required: only these 2 gate the core island.
        LinearLayout setup = card(coreReady
                ? "Required — done (2/2)" : "Required — only these 2");
        body(setup, "With only these two, the island, notifications, music, "
                + "charging and Notification Center (tap / swipe down on the "
                + "island) all work. Everything else is optional.");
        permRow(setup, "1. Draw over other apps",
                "Draws the island over any app",
                overlayOk(), () -> openSettings(new Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName()))));
        permRow(setup, "2. Notification access",
                "Reads real notifications + media sessions for the music island",
                notifAccessOk(), () -> openSettings(new Intent(
                        Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
        body(setup, "Optional: to hide Samsung heads-up banners, long-press a banner "
                + "when it appears > turn off 'Show as pop-up' for that app. Android "
                + "does not let one app hide another app's heads-ups globally.");

        // TIER 2 — optional, never blocks setup.
        boolean skipped = prefs().getBoolean("optionalSkipped", false);
        LinearLayout optional = card("Optional features — skip any or all");
        if (skipped) {
            body(optional, "Skipped. The core island works without these. "
                    + "You can enable them any time from here or Activities.");
            optional.addView(ghostButton("Show optional features", () -> {
                prefs().edit().putBoolean("optionalSkipped", false).apply();
                render();
            }));
        } else {
            permRow(optional, "Accessibility — shade replace",
                    "Only intercepts Samsung shade pull-down to show our iOS panel. "
                            + "Without it, island tap/swipe still opens Notification "
                            + "Center and Samsung shade works normally.",
                    accessibilityOk(), () -> openSettings(new Intent(
                            Settings.ACTION_ACCESSIBILITY_SETTINGS)));
            permRow(optional, "Phone — call island",
                    "Only for call state/timer in the island.",
                    hasPerm("android.permission.READ_PHONE_STATE"),
                    () -> requestPerms("android.permission.READ_PHONE_STATE",
                            "android.permission.ANSWER_PHONE_CALLS"));
            permRow(optional, "Bluetooth — device island",
                    "Only to show the connected Bluetooth device name.",
                    hasPerm("android.permission.BLUETOOTH_CONNECT"),
                    () -> requestPerms("android.permission.BLUETOOTH_CONNECT"));
            permRow(optional, "Modify system settings",
                    "Only for the brightness slider + rotation lock in Control Center.",
                    Settings.System.canWrite(this), () -> openSettings(new Intent(
                            Settings.ACTION_MANAGE_WRITE_SETTINGS,
                            Uri.parse("package:" + getPackageName()))));
            permRow(optional, "Battery unrestricted",
                    "Guidance only — stops Samsung killing the island. Also add "
                            + "Dynamic Notch to Settings > Battery > Never sleeping apps.",
                    batteryOk(), () -> {
                        try {
                            startActivity(new Intent(
                                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                    Uri.parse("package:" + getPackageName())));
                        } catch (Exception e) {
                            openSettings(new Intent(
                                    Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                        }
                    });
            permRow(optional, "Notifications (system)",
                    "Only for the small 'island active' foreground notice that keeps "
                            + "the island alive on Android 13+. No ads, no spam.",
                    Build.VERSION.SDK_INT < 33
                            || hasPerm("android.permission.POST_NOTIFICATIONS"),
                    () -> requestPerms("android.permission.POST_NOTIFICATIONS"));
            optional.addView(primaryButton("Skip all optional", () -> {
                prefs().edit().putBoolean("optionalSkipped", true).apply();
                render();
            }));
        }

        LinearLayout limits = card("Honest limits (no root)");
        body(limits, "• The island, Notification Center and Control Center fully "
                + "replace the experience, but Samsung's shade still exists underneath. "
                + "With accessibility on, pulling it down swaps to ours — a one-frame "
                + "flash of Samsung's panel can happen.\n"
                + "• Call answer/decline uses Android Telecom APIs; if Samsung blocks "
                + "it for non-dialer apps, tapping opens the dialer instead.\n"
                + "• Wi-Fi/Bluetooth/airplane toggles open system panels — Android "
                + "forbids direct radio toggles for normal apps.\n"
                + "• Secure lock screen is never bypassed.");
    }

    private void permRow(LinearLayout parent, String label, String desc,
                         boolean ok, Runnable action) {
        LinearLayout row = Ui.row(this);
        row.setPadding(0, Ui.dp(this, 9), 0, Ui.dp(this, 9));
        TextView mark = Ui.text(this, ok ? "✓" : "○", 18,
                ok ? Ui.GREEN : Ui.FAINT, true);
        mark.setPadding(0, 0, Ui.dp(this, 12), 0);
        row.addView(mark);
        LinearLayout texts = Ui.column(this);
        texts.addView(Ui.text(this, label, 15, Ui.WHITE, true));
        texts.addView(Ui.text(this, desc, 12.5f, Ui.FAINT, false));
        row.addView(texts, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (!ok) {
            Button b = new Button(this);
            b.setText("Grant");
            b.setAllCaps(false);
            b.setTextColor(Color.WHITE);
            b.setBackground(Ui.rounded(Ui.ACCENT, 12, this));
            b.setOnClickListener(v -> action.run());
            row.addView(b);
        }
        parent.addView(row);
    }

    private void openSettings(Intent i) {
        try { startActivity(i); }
        catch (Exception e) { toast("Could not open that settings page"); }
    }

    // ---- Calibration ------------------------------------------------------
    private CalibrationPreview preview;

    private void renderCalibration() {
        LinearLayout c = card("Camera fit — Galaxy M53 5G");
        body(c, IslandGeom.describe(this, rootView));
        body(c, "The black pill is centered on your real punch-hole camera. "
                + "If it looks off by a hair on your phone, nudge these sliders — "
                + "the island updates live. The ring marks the camera lens.");
        preview = new CalibrationPreview(this);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 150));
        lp.setMargins(0, Ui.dp(this, 12), 0, Ui.dp(this, 12));
        preview.setLayoutParams(lp);
        c.addView(preview);
        sliderRow(c, "X offset", "calX", -20, 20, 0, " dp");
        sliderRow(c, "Y offset", "calY", -10, 20, 0, " dp");
        sliderRow(c, "Width", "calW", -40, 60, 0, " dp");
        sliderRow(c, "Height", "calH", -6, 16, 0, " dp");
        c.addView(ghostButton("Reset calibration", () -> {
            prefs().edit().putFloat("calX", 0).putFloat("calY", 0)
                    .putFloat("calW", 0).putFloat("calH", 0).apply();
            refreshService();
            render();
        }));
        LinearLayout tips = card("Perfect-fit tips");
        body(tips, "1. Open this app once after install so the camera is measured "
                + "(status above should say 'Camera detected').\n"
                + "2. Idle pill should wrap the lens with equal black on both sides.\n"
                + "3. If Samsung display size / zoom is changed, re-open this tab "
                + "and re-check — geometry re-measures automatically.");
    }

    private void renderPreviewOnly() {
        if (preview != null) preview.invalidate();
    }

    private class CalibrationPreview extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        CalibrationPreview(android.content.Context ctx) { super(ctx); }

        @Override
        protected void onDraw(Canvas cv) {
            super.onDraw(cv);
            float vw = getWidth(), vh = getHeight();
            // phone top backdrop
            paint.setColor(Color.rgb(28, 32, 48));
            cv.drawRoundRect(new RectF(0, 0, vw, vh), Ui.dp(getContext(), 24),
                    Ui.dp(getContext(), 24), paint);
            int screenW = getResources().getDisplayMetrics().widthPixels;
            float scale = vw / screenW;
            Rect cut = IslandGeom.cutout(getContext(), rootView);
            SharedPreferences p = prefs();
            int[] g = NotchCore.geometry(NotchCore.STATE_IDLE,
                    cut.left, cut.top, cut.right, cut.bottom, screenW,
                    Ui.density(getContext()),
                    p.getFloat("calX", 0), p.getFloat("calY", 0),
                    p.getFloat("calW", 0), p.getFloat("calH", 0));
            float pillW = g[0] * scale, pillH = g[1] * scale;
            float cx = g[2] * scale;
            float top = Ui.dp(getContext(), 26) + g[3] * scale;
            paint.setColor(Color.BLACK);
            cv.drawRoundRect(new RectF(cx - pillW / 2f, top, cx + pillW / 2f, top + pillH),
                    pillH / 2f, pillH / 2f, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1f);
            paint.setColor(Color.argb(70, 255, 255, 255));
            cv.drawRoundRect(new RectF(cx - pillW / 2f, top, cx + pillW / 2f, top + pillH),
                    pillH / 2f, pillH / 2f, paint);
            // camera lens marker
            float camCx = cut.centerX() * scale;
            float camCy = top + (cut.centerY() - g[3]) * scale;
            float camR = Math.max(Ui.dp(getContext(), 7), cut.width() * scale / 2f);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.rgb(38, 44, 64));
            cv.drawCircle(camCx, camCy, camR, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Ui.dp(getContext(), 1.6f));
            paint.setColor(Ui.ACCENT);
            cv.drawCircle(camCx, camCy, camR, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.rgb(90, 140, 220));
            cv.drawCircle(camCx - camR * 0.3f, camCy - camR * 0.3f, camR * 0.28f, paint);
        }
    }

    // ---- Activities ---------------------------------------------------------
    private void renderActivities() {
        LinearLayout c = card("Live activities");
        toggleRow(c, "Notifications", "Messages and alerts expand the island",
                "actNotifications", true);
        toggleRow(c, "Music", "Art + waveform, tap to expand controls",
                "actMusic", true);
        toggleRow(c, "Calls", "Incoming / ongoing call with timer (optional phone permission)",
                "actCall", true, () -> requestPerms(
                        "android.permission.READ_PHONE_STATE",
                        "android.permission.ANSWER_PHONE_CALLS"));
        toggleRow(c, "Charging & battery", "Plug-in percent, low-battery alert",
                "actCharging", true);
        toggleRow(c, "Timer / alarm", "Next alarm countdown when close",
                "actTimer", true);
        toggleRow(c, "Silent / ringer", "Mode change indicator", "actSilent", true);
        toggleRow(c, "Volume", "Volume change indicator", "actVolume", true);
        toggleRow(c, "Bluetooth", "Device connected indicator (optional Bluetooth permission)",
                "actBluetooth", true, () -> requestPerms(
                        "android.permission.BLUETOOTH_CONNECT"));
        toggleRow(c, "Second activity circle",
                "Detached mini circle when two activities compete (iPhone style)",
                "secondCircle", true);

        LinearLayout shade = card("Notification replacement");
        toggleRow(shade, "Replace Samsung shade",
                "Accessibility swaps Samsung panel for iOS Notification Center",
                "shadeReplace", true);
        toggleRow(shade, "Top-edge swipe strip",
                "Swipe down from the very top edge: left = Notifications, right = Control Center",
                "topStrip", true);
        body(shade, "Priority (which activity wins the island) is decided by the "
                + "Rust classifier: call > alarm > message > navigation > media > "
                + "charging > mail. The runner-up becomes the mini circle.");
    }

    // ---- Appearance ---------------------------------------------------------
    private void renderAppearance() {
        LinearLayout c = card("Island appearance");
        sliderRow(c, "Pill width", "calW", -40, 60, 0, " dp");
        sliderRow(c, "Pill height", "calH", -6, 16, 0, " dp");
        sliderRow(c, "Expanded corner radius", "cornerRadius", 12, 44, 36, " dp");
        toggleRow(c, "Always show idle pill", "iPhone keeps the pill visible",
                "alwaysShow", true);
        toggleRow(c, "Auto-hide when idle", "Hide after 5s with no activity",
                "autoHideIdle", false);
        toggleRow(c, "Hide in landscape", "Games and video stay clean",
                "hideLandscape", true);
        body(c, "The pill is solid black like a real iPhone — that is what makes "
                + "the camera disappear into it, and it costs zero blur/lag.");
    }

    // ---- Test -----------------------------------------------------------------
    private void renderTest() {
        LinearLayout c = card("Test on your phone");
        body(c, "Start the island first (Home tab). Then:");
        c.addView(primaryButton("Send real test notification", this::sendTestNotification));
        body(c, "Fires a real Android notification plus the island preview. For the "
                + "full real test, message yourself on WhatsApp — that expands the "
                + "island, lands in Notification Center, tap opens the chat, "
                + "swipe sideways/up dismisses.");
        LinearLayout demos = card("Demo island states (labelled demo)");
        body(demos, "These only preview the look — real data comes from your apps.");
        demos.addView(ghostButton("Demo: notification", () -> demo("notification")));
        demos.addView(ghostButton("Demo: music (expanded)", () -> demo("music")));
        demos.addView(ghostButton("Demo: charging", () -> demo("charging")));
        demos.addView(ghostButton("Demo: incoming call", () -> demo("call")));
        demos.addView(ghostButton("Demo: timer", () -> demo("timer")));
        demos.addView(ghostButton("Demo: silent mode", () -> demo("silent")));

        LinearLayout checklist = card("Phone test checklist");
        body(checklist, "1. Idle pill wraps the camera lens perfectly (Calibrate tab if not)\n"
                + "2. WhatsApp / test notification expands island, tap opens app\n"
                + "3. Play music (Spotify/YouTube): art + waveform, tap = controls\n"
                + "4. Plug charger: percent + bolt\n"
                + "5. Swipe down from top edge: iOS Notification Center; top-right: Control Center\n"
                + "6. Pull Samsung shade: ours replaces it (accessibility on)\n"
                + "7. Music + message together: mini circle appears beside pill");
    }

    private void demo(String kind) {
        if (!IslandOverlayService.running) {
            toast("Start the island first (Home tab)");
            return;
        }
        Intent i = new Intent(this, IslandOverlayService.class);
        i.setAction(IslandOverlayService.ACTION_DEMO);
        i.putExtra("kind", kind);
        try { startService(i); } catch (Exception ignored) {}
        toast("Demo sent — look at the island");
    }

    private void sendTestNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel(
                    "test", "Test", NotificationManager.IMPORTANCE_HIGH));
        }
        Intent open = new Intent(this, MainActivity.class);
        android.app.PendingIntent pi = android.app.PendingIntent.getActivity(this, 1, open,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT
                        | android.app.PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, "test")
                .setSmallIcon(android.R.drawable.ic_dialog_email)
                .setContentTitle("Dynamic Notch test")
                .setContentText("Real notification — island should expand now.")
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build();
        // Note: our listener ignores our own package in the NC list,
        // so also fire the island demo path for instant visual proof.
        try { nm.notify(42, n); } catch (Exception ignored) {}
        demo("notification");
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
}
