package com.nayem.dynamicnotch;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;

import java.util.Locale;

/**
 * Watches for Samsung's notification shade / quick settings opening and
 * swaps it for our iOS Notification Center ({@link ShadeActivity}).
 *
 * How: when SystemUI reports a shade-like window while the screen is on,
 * we send BACK to collapse the Samsung shade, then launch ShadeActivity
 * 140ms later. Event-driven only — no polling, no window-content reads
 * (canRetrieveWindowContent=false in the config), and events are scoped
 * to com.android.systemui.
 *
 * Honest limit: Android gives no way to intercept the shade gesture
 * itself, so a one-frame flash of the Samsung shade can occur before
 * BACK lands and our panel slides in. Debounce + post-launch guards
 * keep the swap from looping (our own launch, and the BACK we send,
 * both generate SystemUI window events).
 *
 * Controlled by prefs "shadeReplace" (default true); when off, this
 * service does nothing.
 */
public class ShadeAccessibilityService extends AccessibilityService {

    private static volatile ShadeAccessibilityService instance;

    private static final long DEBOUNCE_MS = 1200;
    private static final long POST_LAUNCH_GUARD_MS = 1500;
    private static final long LAUNCH_DELAY_MS = 140;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private long lastTriggerAt = 0;
    private long lastLaunchAt = 0;

    public static boolean isRunning() {
        return instance != null;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        try {
            AccessibilityServiceInfo info = getServiceInfo();
            if (info == null) info = new AccessibilityServiceInfo();
            info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                    | AccessibilityEvent.TYPE_WINDOWS_CHANGED
                    | AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED;
            info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC;
            info.notificationTimeout = 100;
            info.flags = 0; // minimal: no view-id / content reporting
            // Only SystemUI can open the shade; ignore everything else.
            info.packageNames = new String[]{"com.android.systemui"};
            setServiceInfo(info);
        } catch (Exception ignored) {}
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        try {
            if (!Ui.prefs(this).getBoolean("shadeReplace", true)) return;
            if (ShadeActivity.isOpen) return;

            int type = event.getEventType();
            if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                    && type != AccessibilityEvent.TYPE_WINDOWS_CHANGED
                    && type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
                return;
            }

            CharSequence pkgCs = event.getPackageName();
            String pkg = pkgCs != null ? pkgCs.toString() : "";
            if (getPackageName().equals(pkg)) return; // never our own UI
            if (!"com.android.systemui".equals(pkg)) return;

            CharSequence classCs = event.getClassName();
            String cls = classCs != null
                    ? classCs.toString().toLowerCase(Locale.US) : "";
            boolean shadeLike = cls.contains("notificationshade")
                    || cls.contains("quicksettings")
                    || cls.contains("statusbar")
                    || cls.contains("shade");
            if (!shadeLike) return;

            if (!screenOn()) return;

            long now = SystemClock.uptimeMillis();
            if (now - lastTriggerAt < DEBOUNCE_MS) return;
            if (now - lastLaunchAt < POST_LAUNCH_GUARD_MS) return;
            lastTriggerAt = now;

            // Collapse Samsung's shade, then bring up ours.
            performGlobalAction(GLOBAL_ACTION_BACK);
            handler.postDelayed(() -> {
                try {
                    if (ShadeActivity.isOpen) return;
                    if (!Ui.prefs(this).getBoolean("shadeReplace", true)) return;
                    if (!screenOn()) return;
                    lastLaunchAt = SystemClock.uptimeMillis();
                    ShadeActivity.launch(this, "nc");
                } catch (Exception ignored) {}
            }, LAUNCH_DELAY_MS);
        } catch (Exception ignored) {}
    }

    private boolean screenOn() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            return pm == null || pm.isInteractive();
        } catch (Exception e) {
            return true;
        }
    }

    @Override
    public void onInterrupt() {
        // Nothing to interrupt: we never speak or vibrate.
    }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        if (instance == this) instance = null;
        handler.removeCallbacksAndMessages(null);
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        if (instance == this) instance = null;
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
