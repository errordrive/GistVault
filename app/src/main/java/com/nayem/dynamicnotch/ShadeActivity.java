package com.nayem.dynamicnotch;

import android.app.Activity;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * iOS Notification Center + Control Center (separate tabs/views).
 * Real notifications grouped by app, stacked cards, clear-all,
 * tap-to-open, dismiss, action buttons, inline reply.
 * Control Center: flashlight, brightness/volume sliders, Wi-Fi /
 * Bluetooth panels, airplane + DND state, rotation lock, camera.
 * Translucent dark panels (no heavy live blur = no lag on M53).
 */
public class ShadeActivity extends Activity {

    static volatile boolean isOpen = false;
    private String mode = "nc";
    private LinearLayout content;
    private TextView tabNc, tabCc;
    private static boolean torchOn = false;
    private float touchDownY;

    static void launch(Context c, String mode) {
        try {
            Intent i = new Intent(c, ShadeActivity.class);
            i.putExtra("mode", mode);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            c.startActivity(i);
        } catch (Exception ignored) {}
    }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        mode = getIntent() != null && "cc".equals(getIntent().getStringExtra("mode"))
                ? "cc" : "nc";
        buildUi();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && intent.getStringExtra("mode") != null) {
            mode = intent.getStringExtra("mode");
        }
        render();
    }

    @Override protected void onResume() { super.onResume(); isOpen = true; render(); }
    @Override protected void onPause() { super.onPause(); isOpen = false; }

    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        // Swipe up anywhere on empty area closes, like iOS.
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) touchDownY = e.getRawY();
        if (e.getActionMasked() == MotionEvent.ACTION_UP
                && touchDownY - e.getRawY() > Ui.dp(this, 110)) {
            finish();
            return true;
        }
        return super.dispatchTouchEvent(e);
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        // Deep iOS-style backdrop (solid, cheap to draw).
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.rgb(24, 28, 44), Color.rgb(8, 10, 18)});
        root.setBackground(bg);

        LinearLayout col = Ui.column(this);
        col.setPadding(Ui.dp(this, 18), Ui.dp(this, 54),
                Ui.dp(this, 18), Ui.dp(this, 18));

        // Clock header
        TextView clock = Ui.text(this,
                new SimpleDateFormat("h:mm", Locale.US).format(new Date()),
                52, Ui.WHITE, true);
        clock.setGravity(Gravity.CENTER);
        col.addView(clock);
        TextView date = Ui.text(this,
                new SimpleDateFormat("EEEE, MMMM d", Locale.US).format(new Date()),
                15, Ui.DIM, false);
        date.setGravity(Gravity.CENTER);
        col.addView(date);

        // Segmented tabs: Notification Center | Control Center
        LinearLayout tabs = Ui.row(this);
        tabs.setBackground(Ui.rounded(Color.argb(36, 255, 255, 255), 14, this));
        tabs.setPadding(Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4));
        tabNc = tabButton("Notifications", "nc");
        tabCc = tabButton("Control Center", "cc");
        tabs.addView(tabNc, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tabs.addView(tabCc, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Ui.margins(tabs, this, 0, 18, 0, 14);
        col.addView(tabs);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        content = Ui.column(this);
        scroll.addView(content);
        col.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        TextView hint = Ui.text(this, "Swipe up to close", 12, Ui.FAINT, false);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, Ui.dp(this, 10), 0, 0);
        col.addView(hint);

        root.addView(col, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
        render();
    }

    private TextView tabButton(String label, String m) {
        TextView t = Ui.text(this, label, 14, Ui.WHITE, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 10));
        t.setOnClickListener(v -> { mode = m; render(); });
        return t;
    }

    private void render() {
        if (content == null) return;
        boolean nc = "nc".equals(mode);
        tabNc.setBackground(nc ? Ui.rounded(Color.argb(70, 255, 255, 255), 11, this) : null);
        tabCc.setBackground(!nc ? Ui.rounded(Color.argb(70, 255, 255, 255), 11, this) : null);
        content.removeAllViews();
        if (nc) renderNotifications();
        else renderControlCenter();
    }

    // ---- Notification Center -------------------------------------------
    private void renderNotifications() {
        List<IslandNotificationListener.Note> notes =
                IslandNotificationListener.snapshot();
        if (!IslandNotificationListener.isConnected()) {
            content.addView(cardText(
                    "Notification access is off.\nOpen Dynamic Notch > Home and grant "
                            + "Notification Access so real notifications appear here."));
            return;
        }
        if (notes.isEmpty()) {
            TextView empty = Ui.text(this, "No notifications", 17, Ui.DIM, true);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, Ui.dp(this, 60), 0, 0);
            content.addView(empty);
            return;
        }
        // Clear all
        LinearLayout head = Ui.row(this);
        TextView count = Ui.text(this, notes.size() + " notifications", 14, Ui.DIM, true);
        head.addView(count, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView clear = Ui.text(this, "Clear All", 14, Ui.ACCENT, true);
        clear.setPadding(Ui.dp(this, 12), Ui.dp(this, 6), Ui.dp(this, 4), Ui.dp(this, 6));
        clear.setOnClickListener(v -> {
            IslandNotificationListener.dismissAll();
            content.postDelayed(this::render, 350);
        });
        head.addView(clear);
        Ui.margins(head, this, 2, 0, 2, 8);
        content.addView(head);

        // Group by app, newest first (snapshot already sorted).
        Map<String, List<IslandNotificationListener.Note>> groups = new LinkedHashMap<>();
        for (IslandNotificationListener.Note n : notes) {
            groups.computeIfAbsent(n.app, k -> new ArrayList<>()).add(n);
        }
        for (Map.Entry<String, List<IslandNotificationListener.Note>> e : groups.entrySet()) {
            TextView g = Ui.text(this, e.getKey().toUpperCase(Locale.US), 11.5f, Ui.FAINT, true);
            Ui.margins(g, this, 6, 12, 0, 6);
            content.addView(g);
            for (IslandNotificationListener.Note n : e.getValue()) {
                content.addView(noteCard(n));
            }
        }
    }

    private View noteCard(IslandNotificationListener.Note n) {
        LinearLayout card = Ui.column(this);
        card.setBackground(Ui.rounded(Color.argb(46, 255, 255, 255), 24, this));
        card.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 12));
        Ui.margins(card, this, 0, 0, 0, 8);

        LinearLayout top = Ui.row(this);
        if (n.icon != null) {
            ImageView iv = new ImageView(this);
            iv.setImageBitmap(n.icon);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    Ui.dp(this, 40), Ui.dp(this, 40));
            lp.setMargins(0, 0, Ui.dp(this, 11), 0);
            top.addView(iv, lp);
        }
        LinearLayout texts = Ui.column(this);
        LinearLayout titleRow = Ui.row(this);
        TextView title = Ui.text(this, n.title, 15.5f, Ui.WHITE, true);
        title.setSingleLine(true);
        titleRow.addView(title, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView when = Ui.text(this, n.when, 12, Ui.FAINT, false);
        titleRow.addView(when);
        texts.addView(titleRow);
        if (!n.text.isEmpty()) {
            TextView body = Ui.text(this, n.text, 14, Ui.DIM, false);
            body.setMaxLines(3);
            texts.addView(body);
        }
        top.addView(texts, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (n.clearable) {
            TextView x = Ui.text(this, "✕", 15, Ui.FAINT, true);
            x.setPadding(Ui.dp(this, 10), Ui.dp(this, 2), Ui.dp(this, 2), Ui.dp(this, 8));
            x.setOnClickListener(v -> {
                IslandNotificationListener.dismiss(n);
                content.postDelayed(this::render, 300);
            });
            top.addView(x);
        }
        card.addView(top);
        card.setOnClickListener(v -> {
            if (IslandNotificationListener.open(n)) finish();
        });
        card.setOnLongClickListener(v -> {
            IslandNotificationListener.dismiss(n);
            content.postDelayed(this::render, 300);
            return true;
        });

        // Actions + inline reply
        IslandNotificationListener.ActionItem replyAction = null;
        LinearLayout actions = Ui.row(this);
        boolean hasActions = false;
        for (IslandNotificationListener.ActionItem a : n.actions) {
            if (a.remoteInputs != null && a.remoteInputs.length > 0) {
                replyAction = a;
                continue;
            }
            Button b = smallButton(a.label);
            b.setOnClickListener(v -> {
                try { if (a.intent != null) a.intent.send(); } catch (Exception ignored) {}
                content.postDelayed(this::render, 350);
            });
            actions.addView(b);
            hasActions = true;
        }
        if (hasActions) {
            Ui.margins(actions, this, 51, 8, 0, 0);
            contentMarginFix(actions);
            card.addView(actions);
        }
        if (replyAction != null) {
            final IslandNotificationListener.ActionItem ra = replyAction;
            LinearLayout replyRow = Ui.row(this);
            EditText input = new EditText(this);
            input.setHint("Reply…");
            input.setHintTextColor(Ui.FAINT);
            input.setTextColor(Ui.WHITE);
            input.setTextSize(14);
            input.setBackground(Ui.rounded(Color.argb(36, 255, 255, 255), 18, this));
            input.setPadding(Ui.dp(this, 14), Ui.dp(this, 8), Ui.dp(this, 14), Ui.dp(this, 8));
            replyRow.addView(input, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            Button send = smallButton("Send");
            send.setOnClickListener(v -> {
                String msg = input.getText().toString().trim();
                if (msg.isEmpty()) return;
                boolean ok = IslandNotificationListener.reply(n, ra, msg);
                Toast.makeText(this, ok ? "Reply sent" : "Reply failed",
                        Toast.LENGTH_SHORT).show();
                if (ok) content.postDelayed(this::render, 400);
            });
            replyRow.addView(send);
            Ui.margins(replyRow, this, 51, 8, 0, 0);
            contentMarginFix(replyRow);
            card.addView(replyRow);
        }
        return card;
    }

    private void contentMarginFix(View v) {
        // Ui.margins sets MATCH_PARENT; keep it, just ensure params type ok.
        if (v.getLayoutParams() == null) {
            v.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    private Button smallButton(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(13);
        b.setTextColor(Ui.ACCENT);
        b.setAllCaps(false);
        b.setBackground(Ui.rounded(Color.argb(40, 255, 255, 255), 16, this));
        b.setPadding(Ui.dp(this, 16), Ui.dp(this, 6), Ui.dp(this, 16), Ui.dp(this, 6));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, Ui.dp(this, 8), 0);
        b.setLayoutParams(lp);
        return b;
    }

    private View cardText(String s) {
        TextView t = Ui.text(this, s, 15, Ui.DIM, false);
        t.setBackground(Ui.rounded(Color.argb(46, 255, 255, 255), 24, this));
        t.setPadding(Ui.dp(this, 18), Ui.dp(this, 18), Ui.dp(this, 18), Ui.dp(this, 18));
        Ui.margins(t, this, 0, 8, 0, 8);
        return t;
    }

    // ---- Control Center --------------------------------------------------
    private void renderControlCenter() {
        // Connectivity grid
        LinearLayout grid1 = Ui.row(this);
        grid1.addView(tile("Wi-Fi", wifiOn(), () -> openPanel(Settings.Panel.ACTION_WIFI)));
        grid1.addView(tile("Bluetooth", null, () -> {
            try { startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)); }
            catch (Exception ignored) {}
        }));
        content.addView(grid1);
        LinearLayout grid2 = Ui.row(this);
        grid2.addView(tile("Airplane", airplaneOn(), () -> {
            try { startActivity(new Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS)); }
            catch (Exception ignored) {}
        }));
        grid2.addView(tile("Focus / DND", dndOn(), this::toggleDnd));
        content.addView(grid2);
        LinearLayout grid3 = Ui.row(this);
        grid3.addView(tile("Flashlight", torchOn, this::toggleTorch));
        grid3.addView(tile("Rotation Lock", rotationLocked(), this::toggleRotation));
        content.addView(grid3);
        LinearLayout grid4 = Ui.row(this);
        grid4.addView(tile("Camera", null, () -> {
            try {
                Intent i = new Intent("android.media.action.IMAGE_CAPTURE");
                startActivity(i);
                finish();
            } catch (Exception ignored) {}
        }));
        grid4.addView(tile("Settings", null, () -> {
            try { startActivity(new Intent(this, MainActivity.class)); finish(); }
            catch (Exception ignored) {}
        }));
        content.addView(grid4);

        // Brightness
        content.addView(sliderCard("Brightness", brightnessPct(), pct -> {
            if (!Settings.System.canWrite(this)) {
                toast("Grant 'Modify system settings' in Dynamic Notch > Home");
                return;
            }
            try {
                Settings.System.putInt(getContentResolver(),
                        Settings.System.SCREEN_BRIGHTNESS_MODE,
                        Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
                Settings.System.putInt(getContentResolver(),
                        Settings.System.SCREEN_BRIGHTNESS,
                        Math.max(4, Math.round(pct * 255f / 100f)));
            } catch (Exception ignored) {}
        }));
        // Volume
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        int volPct = 50;
        if (am != null) {
            int max = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
            volPct = am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / max;
        }
        content.addView(sliderCard("Volume", volPct, pct -> {
            if (am == null) return;
            int max = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
            am.setStreamVolume(AudioManager.STREAM_MUSIC,
                    Math.round(pct * max / 100f), 0);
        }));

        TextView note = Ui.text(this,
                "Wi-Fi / Bluetooth / Airplane open the system panel — Android does not "
                        + "let a normal app toggle those radios directly (no root).",
                12.5f, Ui.FAINT, false);
        Ui.margins(note, this, 4, 14, 4, 0);
        content.addView(note);
    }

    private View tile(String label, Boolean on, Runnable action) {
        LinearLayout t = Ui.column(this);
        boolean active = on != null && on;
        t.setBackground(Ui.rounded(active
                ? Color.argb(200, 10, 132, 255) : Color.argb(46, 255, 255, 255), 24, this));
        t.setPadding(Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16));
        TextView l = Ui.text(this, label, 15.5f, Ui.WHITE, true);
        t.addView(l);
        TextView s = Ui.text(this, on == null ? "Tap to open" : (on ? "On" : "Off"),
                13, active ? Ui.WHITE : Ui.DIM, false);
        t.addView(s);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4));
        t.setLayoutParams(lp);
        t.setOnClickListener(v -> action.run());
        return t;
    }

    private interface PctListener { void onPct(int pct); }

    private View sliderCard(String label, int pct, PctListener listener) {
        LinearLayout card = Ui.column(this);
        card.setBackground(Ui.rounded(Color.argb(46, 255, 255, 255), 24, this));
        card.setPadding(Ui.dp(this, 18), Ui.dp(this, 14), Ui.dp(this, 18), Ui.dp(this, 10));
        Ui.margins(card, this, 4, 8, 4, 0);
        card.addView(Ui.text(this, label, 15, Ui.WHITE, true));
        SeekBar bar = new SeekBar(this);
        bar.setMax(100);
        bar.setProgress(Math.max(0, Math.min(100, pct)));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                if (fromUser) listener.onPct(p);
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {}
        });
        card.addView(bar);
        return card;
    }

    private Boolean wifiOn() {
        try {
            WifiManager wm = (WifiManager) getApplicationContext()
                    .getSystemService(WIFI_SERVICE);
            return wm != null && wm.isWifiEnabled();
        } catch (Exception e) { return null; }
    }

    private Boolean airplaneOn() {
        try {
            return Settings.Global.getInt(getContentResolver(),
                    Settings.Global.AIRPLANE_MODE_ON, 0) != 0;
        } catch (Exception e) { return null; }
    }

    private Boolean dndOn() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            return nm != null && nm.getCurrentInterruptionFilter()
                    != NotificationManager.INTERRUPTION_FILTER_ALL;
        } catch (Exception e) { return null; }
    }

    private void toggleDnd() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (!nm.isNotificationPolicyAccessGranted()) {
            try {
                startActivity(new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS));
            } catch (Exception ignored) {}
            toast("Allow Do Not Disturb access, then come back");
            return;
        }
        boolean on = Boolean.TRUE.equals(dndOn());
        nm.setInterruptionFilter(on
                ? NotificationManager.INTERRUPTION_FILTER_ALL
                : NotificationManager.INTERRUPTION_FILTER_PRIORITY);
        content.postDelayed(this::render, 300);
    }

    private Boolean rotationLocked() {
        try {
            return Settings.System.getInt(getContentResolver(),
                    Settings.System.ACCELEROMETER_ROTATION, 1) == 0;
        } catch (Exception e) { return null; }
    }

    private void toggleRotation() {
        if (!Settings.System.canWrite(this)) {
            toast("Grant 'Modify system settings' in Dynamic Notch > Home");
            return;
        }
        boolean locked = Boolean.TRUE.equals(rotationLocked());
        try {
            Settings.System.putInt(getContentResolver(),
                    Settings.System.ACCELEROMETER_ROTATION, locked ? 1 : 0);
        } catch (Exception ignored) {}
        content.postDelayed(this::render, 250);
    }

    private void toggleTorch() {
        try {
            CameraManager cm = (CameraManager) getSystemService(CAMERA_SERVICE);
            if (cm == null) return;
            String id = null;
            for (String cid : cm.getCameraIdList()) {
                Boolean flash = cm.getCameraCharacteristics(cid)
                        .get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE);
                if (flash != null && flash) { id = cid; break; }
            }
            if (id == null) { toast("No flashlight found"); return; }
            torchOn = !torchOn;
            cm.setTorchMode(id, torchOn);
            render();
        } catch (CameraAccessException e) {
            toast("Flashlight busy (camera in use?)");
        } catch (Exception ignored) {}
    }

    private int brightnessPct() {
        try {
            int v = Settings.System.getInt(getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS, 128);
            return Math.round(v * 100f / 255f);
        } catch (Exception e) { return 50; }
    }

    private void openPanel(String action) {
        try { startActivity(new Intent(action)); }
        catch (Exception e) {
            try { startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS)); }
            catch (Exception ignored) {}
        }
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
}
