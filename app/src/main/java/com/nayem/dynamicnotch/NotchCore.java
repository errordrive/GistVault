package com.nayem.dynamicnotch;

import android.app.Notification;
import android.util.Log;

/**
 * Bridge to the Rust core (libnotchcore.so, rust/notchcore).
 * Rust does the real work: island geometry, spring physics stepped
 * per frame, notification classification/priority, waveform.
 * If the .so ever fails to load, Java fallback math (same formulas)
 * keeps the app working and the failure is logged + shown in Home.
 */
final class NotchCore {
    private NotchCore() {}

    // States — must match rust/notchcore/src/lib.rs
    static final int STATE_IDLE = 0;
    static final int STATE_MINIMAL = 1;
    static final int STATE_NOTIFICATION = 2;
    static final int STATE_EXPANDED = 3;
    static final int STATE_CALL = 4;
    static final int STATE_CHARGING = 5;
    static final int STATE_ALERT = 6;

    // Activity types — must match Rust
    static final int TYPE_OTHER = 0;
    static final int TYPE_CALL = 1;
    static final int TYPE_MESSAGE = 2;
    static final int TYPE_MEDIA = 3;
    static final int TYPE_CHARGING = 4;
    static final int TYPE_TIMER = 5;
    static final int TYPE_MAIL = 6;
    static final int TYPE_NAVIGATION = 7;
    static final int TYPE_DOWNLOAD = 8;
    static final int TYPE_ALERT = 9;

    static final boolean RUST_OK;
    static final int RUST_VERSION;
    static {
        boolean ok = false;
        int ver = 0;
        try {
            System.loadLibrary("notchcore");
            ver = nativeVersion();
            ok = ver > 0;
        } catch (Throwable t) {
            Log.e("DynamicNotch", "libnotchcore.so failed to load, Java fallback active", t);
        }
        RUST_OK = ok;
        RUST_VERSION = ver;
    }

    private static native int nativeVersion();
    private static native long nativeGeometry(int state, int cutL, int cutT, int cutR, int cutB,
                                              int screenW, int densityMilli,
                                              int calXCentiDp, int calYCentiDp,
                                              int calWCentiDp, int calHCentiDp);
    private static native long nativeSpringStep(float pos, float vel, float target,
                                                float stiffness, float damping, float dtMs);
    private static native int nativeClassify(int category, int flags, int keywordMask);
    private static native float nativeWaveform(long tMs, int index, int playing);

    /** {widthPx, heightPx, centerXPx, topPx} — symmetric around camera. */
    static int[] geometry(int state, int cutL, int cutT, int cutR, int cutB, int screenW,
                          float density, float calXdp, float calYdp, float calWdp, float calHdp) {
        if (RUST_OK) {
            try {
                long p = nativeGeometry(state, cutL, cutT, cutR, cutB, screenW,
                        Math.round(density * 1000f),
                        Math.round(calXdp * 100f), Math.round(calYdp * 100f),
                        Math.round(calWdp * 100f), Math.round(calHdp * 100f));
                return new int[]{(int) (p >> 36) & 0xFFF, (int) (p >> 24) & 0xFFF,
                        (int) (p >> 12) & 0xFFF, (int) p & 0xFFF};
            } catch (Throwable ignored) {}
        }
        return geometryFallback(state, cutL, cutT, cutR, cutB, screenW, density,
                calXdp, calYdp, calWdp, calHdp);
    }

    private static int[] geometryFallback(int state, int cutL, int cutT, int cutR, int cutB,
                                          int screenW, float density,
                                          float calXdp, float calYdp, float calWdp, float calHdp) {
        float d = density > 0.5f ? density : 2.75f;
        float cutW = Math.max(1, cutR - cutL), cutH = Math.max(1, cutB - cutT);
        float camCx = (cutL + cutR) / 2f, camCy = (cutT + cutB) / 2f;
        float idleW = Math.max(118f * d + calWdp * d, cutW + 56f * d);
        float idleH = Math.max(cutH + 8f * d + calHdp * d, 30f * d);
        float maxW = Math.max(screenW - 20f * d, idleW);
        float w, h;
        switch (state) {
            case STATE_MINIMAL: w = Math.min(196f * d + calWdp * d, maxW); h = idleH; break;
            case STATE_NOTIFICATION: w = maxW; h = 86f * d; break;
            case STATE_EXPANDED: w = maxW; h = 176f * d; break;
            case STATE_CALL: w = Math.min(300f * d, maxW); h = 86f * d; break;
            case STATE_CHARGING: w = Math.min(210f * d + calWdp * d, maxW); h = Math.max(idleH, 44f * d); break;
            case STATE_ALERT: w = Math.min(230f * d + calWdp * d, maxW); h = Math.max(idleH, 44f * d); break;
            default: w = idleW; h = idleH;
        }
        float top = Math.max(2f * d, camCy - idleH / 2f + calYdp * d);
        float cx = Math.max(w / 2f + 4f * d,
                Math.min(screenW - w / 2f - 4f * d, camCx + calXdp * d));
        return new int[]{Math.round(w), Math.round(h), Math.round(cx), Math.round(top)};
    }

    /** One spring frame. Returns {newPos, newVel}. */
    static float[] springStep(float pos, float vel, float target,
                              float stiffness, float damping, float dtMs) {
        if (RUST_OK) {
            try {
                long p = nativeSpringStep(pos, vel, target, stiffness, damping, dtMs);
                return new float[]{Float.intBitsToFloat((int) (p >> 32)),
                        Float.intBitsToFloat((int) p)};
            } catch (Throwable ignored) {}
        }
        float dt = Math.max(0.001f, Math.min(0.05f, dtMs / 1000f));
        float h = dt / 4f, p = pos, v = vel;
        for (int i = 0; i < 4; i++) {
            v += (-stiffness * (p - target) - damping * v) * h;
            p += v * h;
        }
        if (Math.abs(p - target) < 0.35f && Math.abs(v) < 6f) return new float[]{target, 0f};
        return new float[]{p, v};
    }

    static boolean springSettled(float pos, float vel, float target) {
        return Math.abs(pos - target) < 0.35f && Math.abs(vel) < 6f;
    }

    /** {type, priority 0..100} for a notification. */
    static int[] classify(String category, int flags, String pkg, String title) {
        int cat = categoryCode(category);
        int kw = keywordMask(pkg, title);
        if (RUST_OK) {
            try {
                int p = nativeClassify(cat, flags, kw);
                return new int[]{p >> 8, p & 0xFF};
            } catch (Throwable ignored) {}
        }
        // Fallback mirrors Rust priorities roughly.
        if ((flags & Notification.FLAG_GROUP_SUMMARY) != 0) return new int[]{TYPE_OTHER, 1};
        switch (cat) {
            case 1: return new int[]{TYPE_CALL, 100};
            case 5: return new int[]{TYPE_TIMER, 95};
            case 2: return new int[]{TYPE_MESSAGE, 82};
            case 4: return new int[]{TYPE_MEDIA, 62};
            case 6: return new int[]{TYPE_NAVIGATION, 70};
            case 3: return new int[]{TYPE_MAIL, 46};
            default:
                if ((kw & 2) != 0) return new int[]{TYPE_MESSAGE, 80};
                if ((kw & 8) != 0) return new int[]{TYPE_TIMER, 90};
                return new int[]{TYPE_OTHER, 40};
        }
    }

    private static int categoryCode(String c) {
        if (c == null) return 0;
        switch (c) {
            case Notification.CATEGORY_CALL: return 1;
            case Notification.CATEGORY_MESSAGE: return 2;
            case Notification.CATEGORY_EMAIL: return 3;
            case Notification.CATEGORY_TRANSPORT: return 4;
            case Notification.CATEGORY_ALARM: return 5;
            case Notification.CATEGORY_NAVIGATION: return 6;
            case Notification.CATEGORY_PROGRESS: return 7;
            case Notification.CATEGORY_SOCIAL: return 8;
            case Notification.CATEGORY_PROMO: return 9;
            case Notification.CATEGORY_ERROR: return 10;
            case Notification.CATEGORY_REMINDER: return 11;
            default: return 0;
        }
    }

    // Keyword bits must match Rust KW_* constants.
    private static int keywordMask(String pkg, String title) {
        String s = ((pkg == null ? "" : pkg) + " " + (title == null ? "" : title))
                .toLowerCase(java.util.Locale.US);
        int m = 0;
        if (containsAny(s, "dialer", "telecom", "incoming call", "voice call")) m |= 1;
        if (containsAny(s, "whatsapp", "telegram", "messenger", "signal", "viber",
                "imo", "messages", "chat")) m |= 2;
        if (containsAny(s, "gmail", "outlook", "mail", "yahoo")) m |= 4;
        if (containsAny(s, "clock", "alarm", "timer", "stopwatch")) m |= 8;
        if (containsAny(s, "spotify", "youtube music", "music", "player")) m |= 16;
        if (containsAny(s, "charging", "battery")) m |= 32;
        if (containsAny(s, "maps", "navigation", "waze")) m |= 64;
        if (containsAny(s, "facebook", "instagram", "twitter", "tiktok")) m |= 128;
        if (containsAny(s, "security", "verification", "otp", "code")) m |= 256;
        return m;
    }

    private static boolean containsAny(String s, String... needles) {
        for (String n : needles) if (s.contains(n)) return true;
        return false;
    }

    static float waveform(long tMs, int index, boolean playing) {
        if (RUST_OK) {
            try { return nativeWaveform(tMs, index, playing ? 1 : 0); }
            catch (Throwable ignored) {}
        }
        if (!playing) return 0.18f;
        double t = tMs / 1000.0;
        double a = Math.abs(Math.sin(t * 7.3 + index * 1.7));
        double b = Math.abs(Math.sin(t * 3.1 + index * 0.9));
        return (float) Math.max(0.12, Math.min(1.0, 0.22 + 0.78 * (0.65 * a + 0.35 * b)));
    }
}
