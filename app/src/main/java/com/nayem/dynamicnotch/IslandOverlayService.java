package com.nayem.dynamicnotch;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.os.Vibrator;
import android.provider.Settings;
import android.telecom.TelecomManager;
import android.telephony.PhoneStateListener;
import android.telephony.TelephonyManager;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The Dynamic Island itself: a TYPE_APPLICATION_OVERLAY pill centered
 * on the measured M53 punch-hole camera. Geometry + spring physics +
 * classification come from the Rust core (NotchCore). Solid black
 * pill like a real iPhone — no blur over the live screen, idle =
 * zero redraws, animation frames only while the spring moves or the
 * music waveform plays.
 */
public class IslandOverlayService extends Service {

    static final String ACTION_DEMO = "com.nayem.dynamicnotch.DEMO";
    static final String ACTION_REFRESH = "com.nayem.dynamicnotch.REFRESH";
    static final String ACTION_STOP = "com.nayem.dynamicnotch.STOP";
    static volatile boolean running = false;

    static void start(Context c) {
        Intent i = new Intent(c, IslandOverlayService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Exception ignored) {}
    }

    // ---- activity model ------------------------------------------------
    static class Act {
        int type;          // NotchCore.TYPE_*
        String title = "", sub = "", detail = "";
        Bitmap icon, art;
        int priority;
        long expiry;       // 0 = persistent while source active
        IslandNotificationListener.Note note;
        boolean demo;
    }

    private WindowManager wm;
    private IslandView islandView;
    private View stripView;
    private WindowManager.LayoutParams islandLp, stripLp;
    private final Handler handler = new Handler(Looper.getMainLooper());

    // spring state (px)
    private float curW, curH, velW, velH, curSecond, velSecond;
    private int targetW, targetH, centerX, topY, idleH;
    private boolean animating = false;
    private long lastFrameNs = 0;

    private Act current, second;
    private boolean userExpanded = false;
    private long idleSince = SystemClock.uptimeMillis();

    // sources
    private Act notifAct, alertAct, chargingAct, demoAct;
    private MediaController media;
    private String mediaTitle = "", mediaArtist = "";
    private Bitmap mediaArt;
    private boolean mediaPlaying = false;
    private long mediaDuration = 0, mediaPosition = 0;
    private int callState = TelephonyManager.CALL_STATE_IDLE;
    private String callNumber = "";
    private long callStartedAt = 0;
    private int batteryPct = -1;
    private boolean plugged = false, wasPlugged = false, lowWarned = false;
    private int lastRinger = -1, lastVolume = -1;
    private long nextAlarmAt = 0;
    private boolean receiversOn = false;

    private SharedPreferences prefs() { return Ui.prefs(this); }
    private boolean pref(String k, boolean def) { return prefs().getBoolean(k, def); }

    // ---- lifecycle -----------------------------------------------------
    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        startForegroundCompat();
        buildWindows();
        registerSources();
        IslandNotificationListener.callback = new IslandNotificationListener.Callback() {
            @Override public void onPosted(IslandNotificationListener.Note n) {
                handler.post(() -> onNotification(n));
            }
            @Override public void onChanged() { handler.post(() -> resolve()); }
        };
        handler.post(tick);
        resolve();
        snapToTarget();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            String a = intent.getAction();
            if (ACTION_STOP.equals(a)) { stopSelf(); return START_NOT_STICKY; }
            if (ACTION_REFRESH.equals(a)) { refreshStrip(); resolve(); }
            if (ACTION_DEMO.equals(a)) showDemo(intent.getStringExtra("kind"));
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        handler.removeCallbacksAndMessages(null);
        if (IslandNotificationListener.callback != null) {
            IslandNotificationListener.callback = null;
        }
        try { if (receiversOn) unregisterReceiver(batteryReceiver); } catch (Exception ignored) {}
        try { unregisterReceiver(btReceiver); } catch (Exception ignored) {}
        try {
            TelephonyManager tm = (TelephonyManager) getSystemService(TELEPHONY_SERVICE);
            if (tm != null) tm.listen(phoneListener, PhoneStateListener.LISTEN_NONE);
        } catch (Exception ignored) {}
        removeWindow(islandView);
        removeWindow(stripView);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override
    public void onConfigurationChanged(Configuration cfg) {
        super.onConfigurationChanged(cfg);
        handler.postDelayed(this::resolve, 150);
    }

    private void startForegroundCompat() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null && Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(
                    "island", "Dynamic Island", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        PendingIntent pi = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, "island")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Dynamic Notch active")
                .setContentText("Tap for settings and calibration")
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(1, n);
            }
        } catch (Exception e) {
            try { startForeground(1, n); } catch (Exception ignored) {}
        }
    }

    // ---- windows -------------------------------------------------------
    private void buildWindows() {
        int[] idle = IslandGeom.pill(this, null, NotchCore.STATE_IDLE);
        curW = targetW = idle[0];
        curH = targetH = idle[1];
        centerX = idle[2];
        topY = idle[3];
        idleH = idle[1];

        islandView = new IslandView(this);
        islandLp = new WindowManager.LayoutParams(
                targetW, targetH,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        islandLp.gravity = Gravity.TOP | Gravity.START;
        islandLp.x = centerX - targetW / 2;
        islandLp.y = topY;
        try { wm.addView(islandView, islandLp); } catch (Exception ignored) {}

        stripView = new View(this);
        stripView.setBackgroundColor(Color.TRANSPARENT);
        stripLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, Ui.dp(this, 20),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        stripLp.gravity = Gravity.TOP | Gravity.START;
        stripLp.x = 0;
        stripLp.y = 0;
        stripView.setOnTouchListener(new StripTouch());
        try { wm.addView(stripView, stripLp); } catch (Exception ignored) {}
        refreshStrip();
    }

    private void refreshStrip() {
        if (stripView == null) return;
        stripView.setVisibility(pref("topStrip", true) ? View.VISIBLE : View.GONE);
    }

    private void removeWindow(View v) {
        try { if (v != null && wm != null) wm.removeView(v); } catch (Exception ignored) {}
    }

    /** Top-edge swipe: left/middle = Notification Center, right = Control Center. */
    private class StripTouch implements View.OnTouchListener {
        private float downX, downY;
        @Override public boolean onTouch(View v, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getRawX(); downY = e.getRawY();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (e.getRawY() - downY > Ui.dp(IslandOverlayService.this, 28)) {
                        int w = getResources().getDisplayMetrics().widthPixels;
                        ShadeActivity.launch(IslandOverlayService.this,
                                downX > w * 0.7f ? "cc" : "nc");
                        downY = Float.MAX_VALUE; // fire once
                    }
                    return true;
                default:
                    return true;
            }
        }
    }

    // ---- sources -------------------------------------------------------
    private final BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { onBattery(i); }
    };
    private final BroadcastReceiver btReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (!pref("actBluetooth", true)) return;
            try {
                BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                String name = "Bluetooth";
                if (d != null) {
                    if (Build.VERSION.SDK_INT < 31 || checkSelfPermission(
                            "android.permission.BLUETOOTH_CONNECT")
                            == PackageManager.PERMISSION_GRANTED) {
                        String n = d.getName();
                        if (n != null && !n.isEmpty()) name = n;
                    }
                }
                Act a = new Act();
                a.type = NotchCore.TYPE_ALERT;
                a.title = name;
                a.sub = "Connected";
                a.priority = 72;
                a.expiry = SystemClock.uptimeMillis() + 3500;
                alertAct = a;
                resolve();
            } catch (Exception ignored) {}
        }
    };

    private final PhoneStateListener phoneListener = new PhoneStateListener() {
        @Override public void onCallStateChanged(int state, String number) {
            callState = state;
            if (number != null && !number.isEmpty()) callNumber = number;
            if (state == TelephonyManager.CALL_STATE_OFFHOOK && callStartedAt == 0) {
                callStartedAt = SystemClock.uptimeMillis();
            }
            if (state == TelephonyManager.CALL_STATE_IDLE) {
                callStartedAt = 0;
                callNumber = "";
            }
            handler.post(() -> resolve());
        }
    };

    private void registerSources() {
        try {
            Intent sticky = registerReceiver(batteryReceiver,
                    new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            receiversOn = true;
            if (sticky != null) onBattery(sticky);
        } catch (Exception ignored) {}
        try {
            registerReceiver(btReceiver,
                    new IntentFilter(BluetoothDevice.ACTION_ACL_CONNECTED));
        } catch (Exception ignored) {}
        try {
            if (checkSelfPermission("android.permission.READ_PHONE_STATE")
                    == PackageManager.PERMISSION_GRANTED) {
                TelephonyManager tm = (TelephonyManager) getSystemService(TELEPHONY_SERVICE);
                if (tm != null) tm.listen(phoneListener, PhoneStateListener.LISTEN_CALL_STATE);
            }
        } catch (Exception ignored) {}
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (am != null) {
            lastRinger = am.getRingerMode();
            lastVolume = am.getStreamVolume(AudioManager.STREAM_MUSIC);
        }
    }

    private void onBattery(Intent i) {
        int level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        if (level >= 0 && scale > 0) batteryPct = Math.round(level * 100f / scale);
        int plug = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
        plugged = plug != 0;
        if (plugged && !wasPlugged && pref("actCharging", true)) {
            Act a = new Act();
            a.type = NotchCore.TYPE_CHARGING;
            a.title = batteryPct + "%";
            a.sub = "Charging";
            a.priority = 76;
            a.expiry = SystemClock.uptimeMillis() + 4000;
            chargingAct = a;
        }
        if (!plugged && batteryPct > 0 && batteryPct <= 20 && !lowWarned
                && pref("actCharging", true)) {
            lowWarned = true;
            Act a = new Act();
            a.type = NotchCore.TYPE_CHARGING;
            a.title = batteryPct + "%";
            a.sub = "Low battery";
            a.priority = 78;
            a.expiry = SystemClock.uptimeMillis() + 4000;
            chargingAct = a;
        }
        if (batteryPct > 25) lowWarned = false;
        wasPlugged = plugged;
        resolve();
    }

    private void onNotification(IslandNotificationListener.Note n) {
        if (!pref("actNotifications", true)) return;
        if (n.priority <= 5) return; // summaries / promo never take island
        if (n.type == NotchCore.TYPE_MEDIA) return; // media session owns it
        if (n.type == NotchCore.TYPE_CALL
                && callState != TelephonyManager.CALL_STATE_IDLE) return;
        Act a = new Act();
        a.type = n.type;
        a.title = n.title;
        a.sub = n.text;
        a.detail = n.app + "  ·  " + n.when;
        a.icon = n.icon;
        a.priority = n.priority;
        a.note = n;
        a.expiry = SystemClock.uptimeMillis()
                + (n.type == NotchCore.TYPE_CALL ? 30000 : 6500);
        notifAct = a;
        userExpanded = false;
        vibrate(18);
        resolve();
    }

    private void showDemo(String kind) {
        if (kind == null) kind = "notification";
        Act a = new Act();
        a.demo = true;
        a.expiry = SystemClock.uptimeMillis() + 8000;
        switch (kind) {
            case "music":
                a.type = NotchCore.TYPE_MEDIA;
                a.title = "Demo Song";
                a.sub = "Demo Artist";
                a.priority = 62;
                userExpanded = true;
                break;
            case "charging":
                a.type = NotchCore.TYPE_CHARGING;
                a.title = (batteryPct >= 0 ? batteryPct : 82) + "%";
                a.sub = "Charging (demo)";
                a.priority = 76;
                break;
            case "call":
                a.type = NotchCore.TYPE_CALL;
                a.title = "Demo Caller";
                a.sub = "mobile (demo)";
                a.priority = 100;
                break;
            case "timer":
                a.type = NotchCore.TYPE_TIMER;
                a.title = "Timer (demo)";
                a.sub = "04:59";
                a.priority = 90;
                break;
            case "silent":
                a.type = NotchCore.TYPE_ALERT;
                a.title = "Silent Mode";
                a.sub = "On (demo)";
                a.priority = 85;
                break;
            default:
                a.type = NotchCore.TYPE_MESSAGE;
                a.title = "Demo Message";
                a.sub = "This is how a notification looks in the island.";
                a.detail = "Dynamic Notch  ·  now";
                a.priority = 82;
        }
        demoAct = a;
        resolve();
    }

    // ---- periodic refresh (media, volume, alarm, expiry) ---------------
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            try {
                refreshMedia();
                pollAudio();
                pollAlarm();
                long now = SystemClock.uptimeMillis();
                boolean changed = false;
                if (notifAct != null && notifAct.expiry > 0 && now > notifAct.expiry) {
                    notifAct = null; changed = true;
                }
                if (alertAct != null && now > alertAct.expiry) { alertAct = null; changed = true; }
                if (chargingAct != null && now > chargingAct.expiry) { chargingAct = null; changed = true; }
                if (demoAct != null && now > demoAct.expiry) { demoAct = null; changed = true; }
                if (changed || callState != TelephonyManager.CALL_STATE_IDLE
                        || media != null || nextAlarmSoon()) {
                    resolve();
                    if (islandView != null) islandView.invalidate();
                }
                applyVisibility();
            } catch (Exception ignored) {}
            handler.postDelayed(this, 700);
        }
    };

    private void refreshMedia() {
        if (!pref("actMusic", true)) { media = null; return; }
        try {
            MediaSessionManager msm =
                    (MediaSessionManager) getSystemService(MEDIA_SESSION_SERVICE);
            if (msm == null) return;
            ComponentName listener = new ComponentName(
                    this, IslandNotificationListener.class);
            List<MediaController> sessions = msm.getActiveSessions(listener);
            MediaController pick = null;
            for (MediaController mc : sessions) {
                PlaybackState ps = mc.getPlaybackState();
                if (ps != null && ps.getState() == PlaybackState.STATE_PLAYING) {
                    pick = mc; break;
                }
                if (pick == null) pick = mc;
            }
            // Drop stale paused sessions with no metadata.
            if (pick != null && pick.getMetadata() == null) pick = null;
            boolean wasNull = media == null;
            media = pick;
            if (media != null) {
                MediaMetadata md = media.getMetadata();
                PlaybackState ps = media.getPlaybackState();
                mediaPlaying = ps != null
                        && ps.getState() == PlaybackState.STATE_PLAYING;
                if (md != null) {
                    String t = md.getString(MediaMetadata.METADATA_KEY_TITLE);
                    String ar = md.getString(MediaMetadata.METADATA_KEY_ARTIST);
                    if (ar == null) ar = md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
                    mediaTitle = t == null ? "" : t;
                    mediaArtist = ar == null ? "" : ar;
                    Bitmap art = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
                    if (art == null) art = md.getBitmap(MediaMetadata.METADATA_KEY_ART);
                    if (art != null) mediaArt = art;
                    mediaDuration = md.getLong(MediaMetadata.METADATA_KEY_DURATION);
                }
                if (ps != null) {
                    long pos = ps.getPosition();
                    if (mediaPlaying) {
                        pos += (long) ((SystemClock.elapsedRealtime()
                                - ps.getLastPositionUpdateTime()) * ps.getPlaybackSpeed());
                    }
                    mediaPosition = Math.max(0, pos);
                }
                if (wasNull) resolve();
            } else if (!wasNull) {
                resolve();
            }
        } catch (SecurityException e) {
            media = null; // notification access not granted yet
        } catch (Exception ignored) {}
    }

    private void pollAudio() {
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (am == null) return;
        int ringer = am.getRingerMode();
        int vol = am.getStreamVolume(AudioManager.STREAM_MUSIC);
        int max = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        if (lastRinger >= 0 && ringer != lastRinger && pref("actSilent", true)) {
            Act a = new Act();
            a.type = NotchCore.TYPE_ALERT;
            a.title = ringer == AudioManager.RINGER_MODE_SILENT ? "Silent Mode"
                    : ringer == AudioManager.RINGER_MODE_VIBRATE ? "Vibrate" : "Ring";
            a.sub = ringer == AudioManager.RINGER_MODE_NORMAL ? "On" : "On";
            a.priority = 85;
            a.expiry = SystemClock.uptimeMillis() + 2500;
            alertAct = a;
            resolve();
        } else if (lastVolume >= 0 && vol != lastVolume && pref("actVolume", true)
                && notifAct == null) {
            Act a = new Act();
            a.type = NotchCore.TYPE_ALERT;
            a.title = "Volume";
            a.sub = Math.round(vol * 100f / max) + "%";
            a.detail = "VOL:" + (vol * 100 / max);
            a.priority = 70;
            a.expiry = SystemClock.uptimeMillis() + 1800;
            alertAct = a;
            resolve();
        }
        lastRinger = ringer;
        lastVolume = vol;
    }

    private void pollAlarm() {
        try {
            AlarmManager am = (AlarmManager) getSystemService(ALARM_SERVICE);
            AlarmManager.AlarmClockInfo info = am == null ? null : am.getNextAlarmClock();
            nextAlarmAt = info == null ? 0 : info.getTriggerTime();
        } catch (Exception ignored) { nextAlarmAt = 0; }
    }

    private boolean nextAlarmSoon() {
        if (!pref("actTimer", true) || nextAlarmAt == 0) return false;
        long diff = nextAlarmAt - System.currentTimeMillis();
        return diff > 0 && diff < 15 * 60 * 1000L;
    }

    // ---- resolve current/second + target geometry ----------------------
    private void resolve() {
        List<Act> candidates = new ArrayList<>();
        long now = SystemClock.uptimeMillis();

        if (pref("actCall", true) && callState != TelephonyManager.CALL_STATE_IDLE) {
            Act a = new Act();
            a.type = NotchCore.TYPE_CALL;
            a.title = callNumber.isEmpty() ? "Call" : callNumber;
            a.sub = callState == TelephonyManager.CALL_STATE_RINGING
                    ? "incoming call" : callDuration();
            a.priority = 100;
            candidates.add(a);
        }
        if (demoAct != null && now < demoAct.expiry) candidates.add(demoAct);
        if (notifAct != null && now < notifAct.expiry) candidates.add(notifAct);
        if (alertAct != null && now < alertAct.expiry) candidates.add(alertAct);
        if (chargingAct != null && now < chargingAct.expiry) candidates.add(chargingAct);
        if (media != null && pref("actMusic", true) && !mediaTitle.isEmpty()) {
            Act a = new Act();
            a.type = NotchCore.TYPE_MEDIA;
            a.title = mediaTitle;
            a.sub = mediaArtist;
            a.art = mediaArt;
            a.priority = mediaPlaying ? 62 : 48;
            candidates.add(a);
        }
        if (nextAlarmSoon()) {
            long diff = nextAlarmAt - System.currentTimeMillis();
            Act a = new Act();
            a.type = NotchCore.TYPE_TIMER;
            a.title = "Alarm";
            a.sub = String.format(Locale.US, "%d:%02d", diff / 60000, (diff / 1000) % 60);
            a.priority = 55;
            candidates.add(a);
        }

        candidates.sort((x, y) -> Integer.compare(y.priority, x.priority));
        Act newCurrent = candidates.isEmpty() ? null : candidates.get(0);
        Act newSecond = null;
        if (pref("secondCircle", true) && candidates.size() > 1) {
            for (int i = 1; i < candidates.size(); i++) {
                if (candidates.get(i).type != newCurrent.type) {
                    newSecond = candidates.get(i);
                    break;
                }
            }
        }
        boolean identityChanged = (current == null) != (newCurrent == null)
                || (current != null && newCurrent != null
                    && (current.type != newCurrent.type
                        || !current.title.equals(newCurrent.title)));
        current = newCurrent;
        second = newSecond;
        if (current == null) {
            userExpanded = false;
            if (idleSince == 0) idleSince = now;
        } else {
            idleSince = 0;
        }
        if (identityChanged) { /* keep userExpanded only for same activity */ }

        int state = stateFor(current);
        int[] g = IslandGeom.pill(this, null, state);
        targetW = g[0]; targetH = g[1]; centerX = g[2]; topY = g[3];
        idleH = IslandGeom.pill(this, null, NotchCore.STATE_IDLE)[1];
        startAnimation();
        applyVisibility();
        if (islandView != null) islandView.invalidate();
    }

    private int stateFor(Act a) {
        if (a == null) return NotchCore.STATE_IDLE;
        switch (a.type) {
            case NotchCore.TYPE_MEDIA:
                return userExpanded ? NotchCore.STATE_EXPANDED : NotchCore.STATE_MINIMAL;
            case NotchCore.TYPE_CALL:
                return userExpanded ? NotchCore.STATE_EXPANDED : NotchCore.STATE_CALL;
            case NotchCore.TYPE_CHARGING:
                return NotchCore.STATE_CHARGING;
            case NotchCore.TYPE_ALERT:
                return NotchCore.STATE_ALERT;
            case NotchCore.TYPE_TIMER:
                return userExpanded ? NotchCore.STATE_ALERT : NotchCore.STATE_MINIMAL;
            default:
                return NotchCore.STATE_NOTIFICATION;
        }
    }

    private String callDuration() {
        if (callStartedAt == 0) return "call";
        long s = (SystemClock.uptimeMillis() - callStartedAt) / 1000;
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    private void applyVisibility() {
        if (islandView == null) return;
        boolean landscape = getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
        boolean hide = landscape && pref("hideLandscape", true);
        if (!hide && current == null && pref("autoHideIdle", false)
                && !pref("alwaysShow", true) && idleSince > 0
                && SystemClock.uptimeMillis() - idleSince > 5000) {
            hide = true;
        }
        islandView.setVisibility(hide ? View.GONE : View.VISIBLE);
        if (stripView != null) {
            stripView.setVisibility(!hide && pref("topStrip", true)
                    ? View.VISIBLE : View.GONE);
        }
    }

    // ---- spring animation (Rust) ---------------------------------------
    private void snapToTarget() {
        curW = targetW; curH = targetH; velW = velH = 0;
        updateWindow();
    }

    private void startAnimation() {
        if (animating) return;
        if (NotchCore.springSettled(curW, velW, targetW)
                && NotchCore.springSettled(curH, velH, targetH)
                && second == null && curSecond < 1) {
            curW = targetW; curH = targetH;
            updateWindow();
            return;
        }
        animating = true;
        lastFrameNs = 0;
        Choreographer.getInstance().postFrameCallback(frameCallback);
    }

    private final Choreographer.FrameCallback frameCallback = new Choreographer.FrameCallback() {
        @Override public void doFrame(long frameTimeNs) {
        float dtMs = lastFrameNs == 0 ? 16.7f
                : Math.min(50f, (frameTimeNs - lastFrameNs) / 1_000_000f);
        lastFrameNs = frameTimeNs;
        // iPhone morph tuning: near-critical damping, hint of overshoot.
        float[] sw = NotchCore.springStep(curW, velW, targetW, 170f, 26f, dtMs);
        curW = sw[0]; velW = sw[1];
        float[] sh = NotchCore.springStep(curH, velH, targetH, 190f, 28f, dtMs);
        curH = sh[0]; velH = sh[1];
        float secondTarget = second != null ? Ui.dp(IslandOverlayService.this, 52) : 0f;
        float[] ss = NotchCore.springStep(curSecond, velSecond, secondTarget, 170f, 26f, dtMs);
        curSecond = Math.max(0, ss[0]); velSecond = ss[1];

        updateWindow();
        if (islandView != null) islandView.invalidate();

        boolean settled = NotchCore.springSettled(curW, velW, targetW)
                && NotchCore.springSettled(curH, velH, targetH)
                && NotchCore.springSettled(curSecond, velSecond, secondTarget);
        boolean waveformLive = current != null
                && current.type == NotchCore.TYPE_MEDIA && mediaPlaying;
        if (!settled || waveformLive) {
            Choreographer.getInstance().postFrameCallback(this);
        } else {
            animating = false;
            curW = targetW; curH = targetH;
            updateWindow();
            if (islandView != null) islandView.invalidate();
        }
        }
    };

    private void updateWindow() {
        if (islandView == null || islandLp == null) return;
        int w = Math.round(curW + curSecond);
        int h = Math.round(curH);
        islandLp.width = Math.max(1, w);
        islandLp.height = Math.max(1, h);
        islandLp.x = centerX - Math.round(curW) / 2;
        islandLp.y = topY;
        try { wm.updateViewLayout(islandView, islandLp); } catch (Exception ignored) {}
    }

    private void vibrate(long ms) {
        try {
            Vibrator v = (Vibrator) getSystemService(VIBRATOR_SERVICE);
            if (v != null) v.vibrate(ms);
        } catch (Exception ignored) {}
    }

    // ---- island view ---------------------------------------------------
    private class Hit {
        final RectF r; final String id; final int index;
        Hit(RectF r, String id, int index) { this.r = r; this.id = id; this.index = index; }
    }

    private class IslandView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final List<Hit> hits = new ArrayList<>();
        private float downX, downY;
        private long downAt;
        private boolean longFired;
        private final Runnable longPress = () -> {
            longFired = true;
            vibrate(25);
            if (current != null) { userExpanded = true; resolve(); }
            else ShadeActivity.launch(IslandOverlayService.this, "nc");
        };

        IslandView(Context c) { super(c); setWillNotDraw(false); }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getX(); downY = e.getY();
                    downAt = SystemClock.uptimeMillis();
                    longFired = false;
                    handler.postDelayed(longPress, 450);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (Math.abs(e.getX() - downX) > Ui.dp(getContext(), 18)
                            || Math.abs(e.getY() - downY) > Ui.dp(getContext(), 18)) {
                        handler.removeCallbacks(longPress);
                    }
                    return true;
                case MotionEvent.ACTION_UP: {
                    handler.removeCallbacks(longPress);
                    if (longFired) return true;
                    float dx = e.getX() - downX, dy = e.getY() - downY;
                    int swipe = Ui.dp(getContext(), 36);
                    if (dy > swipe) { // swipe down -> Notification Center
                        ShadeActivity.launch(IslandOverlayService.this, "nc");
                        return true;
                    }
                    if (dy < -swipe) { // swipe up -> collapse / dismiss
                        if (userExpanded) { userExpanded = false; resolve(); }
                        else if (notifAct != null && current == notifAct) {
                            notifAct = null; resolve();
                        }
                        return true;
                    }
                    if (Math.abs(dx) > swipe && notifAct != null && current == notifAct) {
                        if (notifAct.note != null) {
                            IslandNotificationListener.dismiss(notifAct.note);
                        }
                        notifAct = null; resolve();
                        return true;
                    }
                    onTap(e.getX(), e.getY());
                    return true;
                }
                case MotionEvent.ACTION_CANCEL:
                    handler.removeCallbacks(longPress);
                    return true;
                default:
                    return true;
            }
        }

        private void onTap(float x, float y) {
            for (Hit h : hits) {
                if (h.r.contains(x, y)) {
                    handleHit(h);
                    return;
                }
            }
            if (current == null) {
                // Idle tap opens our Notification Center — core path
                // that works with only the 2 required permissions.
                ShadeActivity.launch(IslandOverlayService.this, "nc");
                return;
            }
            if (current.note != null && current.type != NotchCore.TYPE_MEDIA) {
                IslandNotificationListener.open(current.note);
                notifAct = null;
                resolve();
                return;
            }
            userExpanded = !userExpanded;
            resolve();
        }

        private void handleHit(Hit h) {
            switch (h.id) {
                case "media_play":
                    if (media != null) {
                        if (mediaPlaying) media.getTransportControls().pause();
                        else media.getTransportControls().play();
                    } else if (demoAct != null) {
                        demoAct = null; userExpanded = false; resolve();
                    }
                    handler.postDelayed(IslandOverlayService.this::resolve, 250);
                    break;
                case "media_next":
                    if (media != null) media.getTransportControls().skipToNext();
                    break;
                case "media_prev":
                    if (media != null) media.getTransportControls().skipToPrevious();
                    break;
                case "notif_action":
                    if (current != null && current.note != null
                            && h.index < current.note.actions.size()) {
                        IslandNotificationListener.ActionItem ai =
                                current.note.actions.get(h.index);
                        if (ai.remoteInputs != null && ai.remoteInputs.length > 0) {
                            ShadeActivity.launch(IslandOverlayService.this, "nc");
                        } else if (ai.intent != null) {
                            try { ai.intent.send(); } catch (Exception ignored) {}
                            notifAct = null; resolve();
                        }
                    }
                    break;
                case "call_answer":
                    try {
                        TelecomManager tm = (TelecomManager) getSystemService(TELECOM_SERVICE);
                        if (tm != null) tm.acceptRingingCall();
                    } catch (Exception ex) { openDialer(); }
                    break;
                case "call_decline":
                    try {
                        TelecomManager tm = (TelecomManager) getSystemService(TELECOM_SERVICE);
                        if (tm == null || !tm.endCall()) openDialer();
                    } catch (Exception ex) { openDialer(); }
                    if (demoAct != null && demoAct.type == NotchCore.TYPE_CALL) {
                        demoAct = null; resolve();
                    }
                    break;
                default:
                    break;
            }
        }

        private void openDialer() {
            try {
                Intent i = new Intent(Intent.ACTION_DIAL);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
            } catch (Exception ignored) {}
        }

        // ---- drawing ----
        @Override
        protected void onDraw(Canvas cv) {
            super.onDraw(cv);
            hits.clear();
            float w = curW, h = curH;
            float cornerPref = prefs().getFloat("cornerRadius", 36f);
            float radius = h <= Ui.dp(getContext(), 52)
                    ? h / 2f : Math.min(Ui.dp(getContext(), cornerPref), h / 2f);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.BLACK);
            cv.drawRoundRect(new RectF(0, 0, w, h), radius, radius, paint);
            // hairline edge so the pill reads on black wallpapers
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1f);
            paint.setColor(Color.argb(46, 255, 255, 255));
            cv.drawRoundRect(new RectF(0.5f, 0.5f, w - 0.5f, h - 0.5f), radius, radius, paint);
            paint.setStyle(Paint.Style.FILL);

            if (current != null) drawAct(cv, current, w, h);
            drawSecond(cv, w);
        }

        private void drawSecond(Canvas cv, float pillW) {
            if (second == null || curSecond < Ui.dp(getContext(), 20)) return;
            float d = Math.min(idleH, curSecond - Ui.dp(getContext(), 8));
            if (d <= 0) return;
            float cx = pillW + Ui.dp(getContext(), 8) + d / 2f;
            float cy = idleH / 2f;
            paint.setColor(Color.BLACK);
            cv.drawCircle(cx, cy, d / 2f, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(Color.argb(46, 255, 255, 255));
            cv.drawCircle(cx, cy, d / 2f - 0.5f, paint);
            paint.setStyle(Paint.Style.FILL);
            Bitmap bmp = second.art != null ? second.art : second.icon;
            if (bmp != null) {
                drawBitmapCircle(cv, bmp, cx, cy, d * 0.72f);
            } else {
                paint.setColor(accentFor(second.type));
                cv.drawCircle(cx, cy, d * 0.16f, paint);
            }
        }

        private int accentFor(int type) {
            switch (type) {
                case NotchCore.TYPE_CALL: return Ui.GREEN;
                case NotchCore.TYPE_MESSAGE: return Ui.GREEN;
                case NotchCore.TYPE_MEDIA: return Color.rgb(250, 45, 85);
                case NotchCore.TYPE_CHARGING: return Ui.GREEN;
                case NotchCore.TYPE_TIMER: return Ui.ORANGE;
                case NotchCore.TYPE_MAIL: return Ui.ACCENT;
                default: return Ui.ACCENT;
            }
        }

        private void drawAct(Canvas cv, Act a, float w, float h) {
            // Fade content in only once the pill has grown past idle.
            int[] idle = IslandGeom.pill(getContext(), null, NotchCore.STATE_IDLE);
            float grow = (w - idle[0]) / (float) Math.max(1, Ui.dp(getContext(), 60));
            int alpha = (int) (255 * Math.max(0f, Math.min(1f, grow)));
            if (alpha < 12) return;
            switch (a.type) {
                case NotchCore.TYPE_MEDIA: drawMedia(cv, a, w, h, alpha); break;
                case NotchCore.TYPE_CALL: drawCall(cv, a, w, h, alpha); break;
                case NotchCore.TYPE_CHARGING: drawCharging(cv, a, w, h, alpha); break;
                case NotchCore.TYPE_TIMER:
                    if (userExpanded) drawAlert(cv, a, w, h, alpha);
                    else drawMinimalTimer(cv, a, w, h, alpha);
                    break;
                case NotchCore.TYPE_ALERT: drawAlert(cv, a, w, h, alpha); break;
                default: drawNotification(cv, a, w, h, alpha); break;
            }
        }

        private void drawNotification(Canvas cv, Act a, float w, float h, int alpha) {
            float pad = Ui.dp(getContext(), 16);
            float iconSize = Ui.dp(getContext(), 42);
            if (a.icon != null) {
                drawBitmapRounded(cv, a.icon, pad, pad, iconSize, Ui.dp(getContext(), 11), alpha);
            } else {
                paint.setColor(accentFor(a.type));
                paint.setAlpha(alpha);
                cv.drawRoundRect(new RectF(pad, pad, pad + iconSize, pad + iconSize),
                        Ui.dp(getContext(), 11), Ui.dp(getContext(), 11), paint);
                paint.setAlpha(255);
            }
            float tx = pad + iconSize + Ui.dp(getContext(), 12);
            drawText(cv, a.title, tx, pad + Ui.dp(getContext(), 17),
                    w - tx - pad, 16f, Color.WHITE, true, alpha);
            drawText(cv, a.sub, tx, pad + Ui.dp(getContext(), 38),
                    w - tx - pad, 14f, Ui.DIM, false, alpha);
            if (!a.detail.isEmpty()) {
                drawText(cv, a.detail, tx, pad + Ui.dp(getContext(), 56),
                        w - tx - pad, 11.5f, Ui.FAINT, false, alpha);
            }
            // Action buttons row (if the notification has actions)
            if (a.note != null && !a.note.actions.isEmpty() && h > Ui.dp(getContext(), 78)) {
                float by = h - Ui.dp(getContext(), 30);
                float bx = tx;
                for (int i = 0; i < a.note.actions.size() && i < 3; i++) {
                    String label = a.note.actions.get(i).label;
                    paint.setTextSize(Ui.dp(getContext(), 13));
                    float bw = paint.measureText(label) + Ui.dp(getContext(), 24);
                    if (bx + bw > w - pad) break;
                    RectF r = new RectF(bx, by, bx + bw, by + Ui.dp(getContext(), 24));
                    paint.setColor(Color.argb(44, 255, 255, 255));
                    paint.setAlpha(alpha);
                    cv.drawRoundRect(r, r.height() / 2f, r.height() / 2f, paint);
                    paint.setAlpha(255);
                    drawText(cv, label, bx + Ui.dp(getContext(), 12),
                            by + Ui.dp(getContext(), 16.5f), bw, 13f,
                            Ui.ACCENT, true, alpha);
                    hits.add(new Hit(r, "notif_action", i));
                    bx += bw + Ui.dp(getContext(), 8);
                }
            }
        }

        private void drawMedia(Canvas cv, Act a, float w, float h, int alpha) {
            if (!userExpanded) {
                // Minimal: art left of camera, waveform right of camera.
                float pad = Ui.dp(getContext(), 10);
                float size = Math.min(h - Ui.dp(getContext(), 14), Ui.dp(getContext(), 30));
                float iy = (h - size) / 2f;
                if (a.art != null) {
                    drawBitmapRounded(cv, a.art, pad, iy, size, Ui.dp(getContext(), 8), alpha);
                } else {
                    paint.setColor(Color.rgb(250, 45, 85));
                    paint.setAlpha(alpha);
                    cv.drawRoundRect(new RectF(pad, iy, pad + size, iy + size),
                            Ui.dp(getContext(), 8), Ui.dp(getContext(), 8), paint);
                    paint.setAlpha(255);
                    drawNoteGlyph(cv, pad + size / 2f, iy + size / 2f, size * 0.32f, alpha);
                }
                drawWaveform(cv, w - Ui.dp(getContext(), 46), h / 2f,
                        Ui.dp(getContext(), 30), alpha);
                return;
            }
            // Expanded: art + title/artist, progress, controls.
            float pad = Ui.dp(getContext(), 20);
            float artSize = Ui.dp(getContext(), 56);
            if (a.art != null) {
                drawBitmapRounded(cv, a.art, pad, pad, artSize, Ui.dp(getContext(), 13), alpha);
            } else {
                paint.setColor(Color.rgb(250, 45, 85));
                paint.setAlpha(alpha);
                cv.drawRoundRect(new RectF(pad, pad, pad + artSize, pad + artSize),
                        Ui.dp(getContext(), 13), Ui.dp(getContext(), 13), paint);
                paint.setAlpha(255);
                drawNoteGlyph(cv, pad + artSize / 2f, pad + artSize / 2f,
                        artSize * 0.3f, alpha);
            }
            float tx = pad + artSize + Ui.dp(getContext(), 14);
            drawText(cv, a.title, tx, pad + Ui.dp(getContext(), 24),
                    w - tx - Ui.dp(getContext(), 70), 17f, Color.WHITE, true, alpha);
            drawText(cv, a.sub, tx, pad + Ui.dp(getContext(), 46),
                    w - tx - Ui.dp(getContext(), 70), 15f, Ui.DIM, false, alpha);
            drawWaveform(cv, w - Ui.dp(getContext(), 58), pad + Ui.dp(getContext(), 26),
                    Ui.dp(getContext(), 34), alpha);

            // progress
            float py = pad + artSize + Ui.dp(getContext(), 24);
            float pw = w - pad * 2;
            float frac = mediaDuration > 0
                    ? Math.max(0f, Math.min(1f, mediaPosition / (float) mediaDuration))
                    : 0f;
            paint.setColor(Color.argb(56, 255, 255, 255));
            paint.setAlpha(alpha);
            cv.drawRoundRect(new RectF(pad, py, pad + pw, py + Ui.dp(getContext(), 5)),
                    Ui.dp(getContext(), 3), Ui.dp(getContext(), 3), paint);
            paint.setColor(Color.WHITE);
            cv.drawRoundRect(new RectF(pad, py, pad + pw * frac, py + Ui.dp(getContext(), 5)),
                    Ui.dp(getContext(), 3), Ui.dp(getContext(), 3), paint);
            paint.setAlpha(255);
            drawText(cv, fmtTime(mediaPosition), pad, py + Ui.dp(getContext(), 20),
                    Ui.dp(getContext(), 60), 11.5f, Ui.FAINT, false, alpha);
            String remain = "-" + fmtTime(Math.max(0, mediaDuration - mediaPosition));
            paint.setTextSize(Ui.dp(getContext(), 11.5f));
            drawText(cv, remain, w - pad - paint.measureText(remain),
                    py + Ui.dp(getContext(), 20), Ui.dp(getContext(), 60),
                    11.5f, Ui.FAINT, false, alpha);

            // controls: prev / play-pause / next
            float cy = h - Ui.dp(getContext(), 34);
            float cx = w / 2f;
            float gap = Ui.dp(getContext(), 74);
            drawSkip(cv, cx - gap, cy, Ui.dp(getContext(), 17), true, alpha);
            hits.add(new Hit(new RectF(cx - gap - Ui.dp(getContext(), 30),
                    cy - Ui.dp(getContext(), 30), cx - gap + Ui.dp(getContext(), 30),
                    cy + Ui.dp(getContext(), 30)), "media_prev", 0));
            if (mediaPlaying && !a.demo) drawPause(cv, cx, cy, Ui.dp(getContext(), 19), alpha);
            else drawPlay(cv, cx, cy, Ui.dp(getContext(), 19), alpha);
            hits.add(new Hit(new RectF(cx - Ui.dp(getContext(), 34), cy - Ui.dp(getContext(), 34),
                    cx + Ui.dp(getContext(), 34), cy + Ui.dp(getContext(), 34)),
                    "media_play", 0));
            drawSkip(cv, cx + gap, cy, Ui.dp(getContext(), 17), false, alpha);
            hits.add(new Hit(new RectF(cx + gap - Ui.dp(getContext(), 30),
                    cy - Ui.dp(getContext(), 30), cx + gap + Ui.dp(getContext(), 30),
                    cy + Ui.dp(getContext(), 30)), "media_next", 0));
        }

        private void drawCall(Canvas cv, Act a, float w, float h, int alpha) {
            float pad = Ui.dp(getContext(), 18);
            float cy = h / 2f;
            // green phone glyph in circle, left
            paint.setColor(Ui.GREEN);
            paint.setAlpha(alpha);
            cv.drawCircle(pad + Ui.dp(getContext(), 21), cy, Ui.dp(getContext(), 21), paint);
            paint.setAlpha(255);
            drawPhoneGlyph(cv, pad + Ui.dp(getContext(), 21), cy, Ui.dp(getContext(), 11),
                    Color.WHITE, alpha);
            float tx = pad + Ui.dp(getContext(), 56);
            drawText(cv, a.title, tx, cy - Ui.dp(getContext(), 2),
                    w - tx - Ui.dp(getContext(), 120), 17f, Color.WHITE, true, alpha);
            drawText(cv, a.sub, tx, cy + Ui.dp(getContext(), 19),
                    w - tx - Ui.dp(getContext(), 120), 13.5f, Ui.GREEN, false, alpha);
            boolean ringing = callState == TelephonyManager.CALL_STATE_RINGING || a.demo;
            if (ringing) {
                float r = Ui.dp(getContext(), 23);
                float declineCx = w - pad - r * 2 - Ui.dp(getContext(), 14);
                float answerCx = w - pad - r;
                paint.setColor(Ui.RED);
                paint.setAlpha(alpha);
                cv.drawCircle(declineCx, cy, r, paint);
                paint.setColor(Ui.GREEN);
                cv.drawCircle(answerCx, cy, r, paint);
                paint.setAlpha(255);
                drawPhoneGlyph(cv, declineCx, cy, Ui.dp(getContext(), 12), Color.WHITE, alpha);
                drawPhoneGlyph(cv, answerCx, cy, Ui.dp(getContext(), 12), Color.WHITE, alpha);
                hits.add(new Hit(new RectF(declineCx - r, cy - r, declineCx + r, cy + r),
                        "call_decline", 0));
                hits.add(new Hit(new RectF(answerCx - r, cy - r, answerCx + r, cy + r),
                        "call_answer", 0));
            } else {
                // ongoing: duration right
                String dur = callDuration();
                paint.setTextSize(Ui.dp(getContext(), 16));
                drawText(cv, dur, w - pad - paint.measureText(dur),
                        cy + Ui.dp(getContext(), 6), Ui.dp(getContext(), 90),
                        16f, Ui.GREEN, true, alpha);
            }
        }

        private void drawCharging(Canvas cv, Act a, float w, float h, int alpha) {
            float cy = h / 2f;
            // bolt left of camera, percent right — iPhone layout
            drawBolt(cv, Ui.dp(getContext(), 34), cy, Ui.dp(getContext(), 13),
                    Ui.GREEN, alpha);
            paint.setTextSize(Ui.dp(getContext(), 17));
            float tw = paint.measureText(a.title);
            drawText(cv, a.title, w - Ui.dp(getContext(), 26) - tw,
                    cy + Ui.dp(getContext(), 6), tw + 4, 17f, Ui.GREEN, true, alpha);
            if (userExpanded || a.sub.contains("Low")) {
                drawText(cv, a.sub, Ui.dp(getContext(), 56), cy + Ui.dp(getContext(), 5),
                        w * 0.4f, 13f, Ui.DIM, false, alpha);
            }
        }

        private void drawAlert(Canvas cv, Act a, float w, float h, int alpha) {
            float pad = Ui.dp(getContext(), 20);
            float cy = h / 2f;
            boolean isVol = a.detail != null && a.detail.startsWith("VOL:");
            drawText(cv, a.title, pad, cy + Ui.dp(getContext(), 6),
                    w * 0.45f, 16f, Color.WHITE, true, alpha);
            if (isVol) {
                int pct = 0;
                try { pct = Integer.parseInt(a.detail.substring(4)); } catch (Exception ignored) {}
                float bx = w * 0.52f, bw = w - bx - pad;
                paint.setColor(Color.argb(56, 255, 255, 255));
                paint.setAlpha(alpha);
                cv.drawRoundRect(new RectF(bx, cy - Ui.dp(getContext(), 4),
                        bx + bw, cy + Ui.dp(getContext(), 4)),
                        Ui.dp(getContext(), 4), Ui.dp(getContext(), 4), paint);
                paint.setColor(Color.WHITE);
                cv.drawRoundRect(new RectF(bx, cy - Ui.dp(getContext(), 4),
                        bx + bw * pct / 100f, cy + Ui.dp(getContext(), 4)),
                        Ui.dp(getContext(), 4), Ui.dp(getContext(), 4), paint);
                paint.setAlpha(255);
            } else {
                paint.setTextSize(Ui.dp(getContext(), 15));
                float tw = paint.measureText(a.sub);
                drawText(cv, a.sub, w - pad - tw, cy + Ui.dp(getContext(), 5),
                        tw + 4, 15f, accentFor(a.type), true, alpha);
            }
        }

        private void drawMinimalTimer(Canvas cv, Act a, float w, float h, int alpha) {
            float cy = h / 2f;
            paint.setColor(Ui.ORANGE);
            paint.setAlpha(alpha);
            cv.drawCircle(Ui.dp(getContext(), 30), cy, Ui.dp(getContext(), 5), paint);
            paint.setAlpha(255);
            paint.setTextSize(Ui.dp(getContext(), 15));
            float tw = paint.measureText(a.sub);
            drawText(cv, a.sub, w - Ui.dp(getContext(), 24) - tw,
                    cy + Ui.dp(getContext(), 5), tw + 4, 15f, Ui.ORANGE, true, alpha);
        }

        // ---- glyphs (drawn, never emoji) ----
        private void drawWaveform(Canvas cv, float x, float cy, float maxH, int alpha) {
            long t = SystemClock.uptimeMillis();
            float barW = Ui.dp(getContext(), 3.4f);
            float gap = Ui.dp(getContext(), 3.2f);
            paint.setColor(Color.rgb(250, 45, 85));
            paint.setAlpha(alpha);
            for (int i = 0; i < 5; i++) {
                float amp = NotchCore.waveform(t, i, mediaPlaying);
                float bh = Math.max(Ui.dp(getContext(), 4), maxH * amp);
                float bx = x + i * (barW + gap);
                cv.drawRoundRect(new RectF(bx, cy - bh / 2f, bx + barW, cy + bh / 2f),
                        barW / 2f, barW / 2f, paint);
            }
            paint.setAlpha(255);
        }

        private void drawPlay(Canvas cv, float cx, float cy, float r, int alpha) {
            Path p = new Path();
            p.moveTo(cx - r * 0.55f, cy - r);
            p.lineTo(cx - r * 0.55f, cy + r);
            p.lineTo(cx + r * 0.95f, cy);
            p.close();
            paint.setColor(Color.WHITE);
            paint.setAlpha(alpha);
            cv.drawPath(p, paint);
            paint.setAlpha(255);
        }

        private void drawPause(Canvas cv, float cx, float cy, float r, int alpha) {
            paint.setColor(Color.WHITE);
            paint.setAlpha(alpha);
            float bw = r * 0.52f;
            cv.drawRoundRect(new RectF(cx - bw - r * 0.28f, cy - r,
                    cx - r * 0.28f, cy + r), bw / 2f, bw / 2f, paint);
            cv.drawRoundRect(new RectF(cx + r * 0.28f, cy - r,
                    cx + bw + r * 0.28f, cy + r), bw / 2f, bw / 2f, paint);
            paint.setAlpha(255);
        }

        private void drawSkip(Canvas cv, float cx, float cy, float r,
                              boolean prev, int alpha) {
            paint.setColor(Color.WHITE);
            paint.setAlpha(alpha);
            float dir = prev ? -1 : 1;
            for (int i = 0; i < 2; i++) {
                float ox = cx + dir * (i * r * 0.85f - r * 0.42f);
                Path p = new Path();
                p.moveTo(ox - dir * r * 0.55f, cy - r * 0.85f);
                p.lineTo(ox - dir * r * 0.55f, cy + r * 0.85f);
                p.lineTo(ox + dir * r * 0.65f, cy);
                p.close();
                cv.drawPath(p, paint);
            }
            paint.setAlpha(255);
        }

        private void drawBolt(Canvas cv, float cx, float cy, float r, int color, int alpha) {
            Path p = new Path();
            p.moveTo(cx + r * 0.35f, cy - r);
            p.lineTo(cx - r * 0.55f, cy + r * 0.15f);
            p.lineTo(cx - r * 0.02f, cy + r * 0.15f);
            p.lineTo(cx - r * 0.35f, cy + r);
            p.lineTo(cx + r * 0.55f, cy - r * 0.15f);
            p.lineTo(cx + r * 0.02f, cy - r * 0.15f);
            p.close();
            paint.setColor(color);
            paint.setAlpha(alpha);
            cv.drawPath(p, paint);
            paint.setAlpha(255);
        }

        private void drawPhoneGlyph(Canvas cv, float cx, float cy, float r,
                                    int color, int alpha) {
            // Simple handset arc glyph.
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(r * 0.42f);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setColor(color);
            paint.setAlpha(alpha);
            cv.drawArc(new RectF(cx - r, cy - r * 0.4f, cx + r, cy + r * 1.15f),
                    200f, 140f, false, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setAlpha(255);
        }

        private void drawNoteGlyph(Canvas cv, float cx, float cy, float r, int alpha) {
            paint.setColor(Color.WHITE);
            paint.setAlpha(alpha);
            cv.drawCircle(cx - r * 0.45f, cy + r * 0.55f, r * 0.42f, paint);
            paint.setStrokeWidth(r * 0.28f);
            paint.setStyle(Paint.Style.STROKE);
            cv.drawLine(cx - r * 0.05f, cy + r * 0.55f, cx - r * 0.05f, cy - r * 0.8f, paint);
            cv.drawLine(cx - r * 0.05f, cy - r * 0.8f, cx + r * 0.7f, cy - r * 0.45f, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setAlpha(255);
        }

        private void drawBitmapRounded(Canvas cv, Bitmap bmp, float x, float y,
                                       float size, float radius, int alpha) {
            cv.save();
            Path clip = new Path();
            clip.addRoundRect(new RectF(x, y, x + size, y + size), radius, radius,
                    Path.Direction.CW);
            cv.clipPath(clip);
            paint.setAlpha(alpha);
            cv.drawBitmap(bmp, null, new RectF(x, y, x + size, y + size), paint);
            paint.setAlpha(255);
            cv.restore();
        }

        private void drawBitmapCircle(Canvas cv, Bitmap bmp, float cx, float cy, float d) {
            cv.save();
            Path clip = new Path();
            clip.addCircle(cx, cy, d / 2f, Path.Direction.CW);
            cv.clipPath(clip);
            cv.drawBitmap(bmp, null,
                    new RectF(cx - d / 2f, cy - d / 2f, cx + d / 2f, cy + d / 2f), paint);
            cv.restore();
        }

        private void drawText(Canvas cv, String s, float x, float baseline,
                              float maxW, float sp, int color, boolean bold, int alpha) {
            if (s == null || s.isEmpty() || maxW <= 0) return;
            paint.setTextSize(Ui.dp(getContext(), sp));
            paint.setFakeBoldText(bold);
            paint.setColor(color);
            paint.setAlpha(alpha);
            String out = s;
            if (paint.measureText(out) > maxW) {
                int n = paint.breakText(out, true, maxW - paint.measureText("…"), null);
                out = out.substring(0, Math.max(0, n)) + "…";
            }
            cv.drawText(out, x, baseline, paint);
            paint.setFakeBoldText(false);
            paint.setAlpha(255);
        }

        private String fmtTime(long ms) {
            long s = Math.max(0, ms / 1000);
            return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
        }
    }
}
