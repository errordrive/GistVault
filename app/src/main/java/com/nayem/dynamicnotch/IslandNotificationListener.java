package com.nayem.dynamicnotch;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Real notifications -> Dynamic Island + iOS Notification Center.
 * Classification/priority comes from the Rust core.
 */
public class IslandNotificationListener extends NotificationListenerService {

    public static class ActionItem {
        public String label;
        public PendingIntent intent;
        public RemoteInput[] remoteInputs;
    }

    public static class Note {
        public String key, pkg, app, title, text, when, category;
        public long postTime;
        public Bitmap icon;
        public PendingIntent contentIntent;
        public boolean clearable, ongoing;
        public int type, priority;
        public List<ActionItem> actions = new ArrayList<>();
    }

    interface Callback { void onPosted(Note n); void onChanged(); }

    private static final List<Note> NOTES = new ArrayList<>();
    private static volatile IslandNotificationListener instance;
    static volatile Callback callback;

    public static synchronized List<Note> snapshot() { return new ArrayList<>(NOTES); }
    public static boolean isConnected() { return instance != null; }

    public static boolean open(Note n) {
        if (n == null || n.contentIntent == null) return false;
        try { n.contentIntent.send(); return true; } catch (Exception e) { return false; }
    }

    public static boolean dismiss(Note n) {
        IslandNotificationListener self = instance;
        if (self == null || n == null || n.key == null) return false;
        try { self.cancelNotification(n.key); return true; } catch (Exception e) { return false; }
    }

    public static void dismissAll() {
        IslandNotificationListener self = instance;
        if (self == null) return;
        try { self.cancelAllNotifications(); } catch (Exception ignored) {}
    }

    /** Inline reply via the notification's RemoteInput action. */
    public static boolean reply(Note n, ActionItem a, String message) {
        if (n == null || a == null || a.intent == null || a.remoteInputs == null
                || a.remoteInputs.length == 0) return false;
        try {
            Intent fill = new Intent();
            Bundle results = new Bundle();
            for (RemoteInput ri : a.remoteInputs) {
                results.putCharSequence(ri.getResultKey(), message);
            }
            RemoteInput.addResultsToIntent(a.remoteInputs, fill, results);
            a.intent.send(instance, 0, fill);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    @Override public void onListenerConnected() { instance = this; refresh(null); }
    @Override public void onListenerDisconnected() { if (instance == this) instance = null; }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        Note posted = sbn == null ? null : toNote(sbn);
        refresh(posted);
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) { refresh(null); }

    private void refresh(Note posted) {
        try {
            StatusBarNotification[] active = getActiveNotifications();
            List<Note> fresh = new ArrayList<>();
            if (active != null) {
                for (StatusBarNotification sbn : active) {
                    if (sbn == null || sbn.getNotification() == null) continue;
                    if (getPackageName().equals(sbn.getPackageName())) continue;
                    if ((sbn.getNotification().flags
                            & Notification.FLAG_GROUP_SUMMARY) != 0) continue;
                    Note n = toNote(sbn);
                    if (n == null) continue;
                    fresh.add(n);
                    if (fresh.size() >= 40) break;
                }
            }
            fresh.sort((x, y) -> Long.compare(y.postTime, x.postTime));
            synchronized (NOTES) { NOTES.clear(); NOTES.addAll(fresh); }
            Callback cb = callback;
            if (cb != null) {
                if (posted != null && !getPackageName().equals(posted.pkg)) cb.onPosted(posted);
                cb.onChanged();
            }
        } catch (Exception ignored) {}
    }

    private Note toNote(StatusBarNotification sbn) {
        try {
            Notification notif = sbn.getNotification();
            Bundle extras = notif.extras;
            CharSequence title = extras != null
                    ? extras.getCharSequence(Notification.EXTRA_TITLE) : null;
            CharSequence text = extras != null
                    ? extras.getCharSequence(Notification.EXTRA_BIG_TEXT) : null;
            if (text == null && extras != null) {
                text = extras.getCharSequence(Notification.EXTRA_TEXT);
            }
            if (text == null && extras != null) {
                CharSequence[] lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
                if (lines != null && lines.length > 0) text = lines[lines.length - 1];
            }
            String t = title != null ? title.toString().trim() : "";
            String b = text != null ? text.toString().trim() : "";
            if (t.isEmpty() && b.isEmpty()) return null;

            Note n = new Note();
            n.key = sbn.getKey();
            n.pkg = sbn.getPackageName();
            n.app = appLabel(n.pkg);
            n.title = t.isEmpty() ? n.app : t;
            n.text = b;
            n.postTime = sbn.getPostTime();
            n.when = new SimpleDateFormat("h:mm a", Locale.US).format(new Date(n.postTime));
            n.contentIntent = notif.contentIntent;
            n.clearable = sbn.isClearable();
            n.ongoing = sbn.isOngoing();
            n.category = notif.category;
            int[] cls = NotchCore.classify(n.category, notif.flags, n.pkg, n.title);
            n.type = cls[0];
            n.priority = cls[1];

            // Icon: large icon first, then small icon, then app icon.
            int sz = Ui.dp(this, 44);
            try {
                Icon large = notif.getLargeIcon();
                if (large != null) {
                    n.icon = Ui.drawableToBitmap(large.loadDrawable(this), sz);
                }
            } catch (Exception ignored) {}
            if (n.icon == null) {
                try {
                    Drawable d = getPackageManager().getApplicationIcon(n.pkg);
                    n.icon = Ui.drawableToBitmap(d, sz);
                } catch (Exception ignored) {}
            }

            if (notif.actions != null) {
                for (Notification.Action a : notif.actions) {
                    if (a == null || a.title == null) continue;
                    ActionItem ai = new ActionItem();
                    ai.label = a.title.toString();
                    ai.intent = a.actionIntent;
                    ai.remoteInputs = a.getRemoteInputs();
                    n.actions.add(ai);
                    if (n.actions.size() >= 3) break;
                }
            }
            return n;
        } catch (Exception e) {
            return null;
        }
    }

    private String appLabel(String pkg) {
        try {
            PackageManager pm = getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            return String.valueOf(pm.getApplicationLabel(ai));
        } catch (Exception e) {
            return pkg;
        }
    }
}
