//! notchcore — the Rust brain of Dynamic Notch (com.nayem.dynamicnotch).
//!
//! Real work done here, called from Java every frame / every event:
//!   1. Island geometry — pill width/height/center/top for idle and
//!      every expanded state, symmetric around the measured M53
//!      punch-hole camera center, with calibration deltas applied.
//!   2. Spring physics — damped-spring integrator stepped per frame;
//!      this is what gives the iPhone spring-morph feel (no bounce,
//!      critically-damped-ish, symmetric expansion).
//!   3. Notification classification + priority — decides the live
//!      activity type (call/message/media/charging/timer/…) and which
//!      activity wins the island vs. the detached mini circle / queue.
//!   4. Waveform amplitude for the music bars.
//!
//! JNI surface is hand-written `extern "C"` with primitive args only
//! (no jni crate, zero dependencies). Multi-value results are packed
//! into a single i64.

use std::os::raw::c_void;

// ---------------------------------------------------------------------
// States (must match NotchCore.java)
// ---------------------------------------------------------------------
pub const STATE_IDLE: i32 = 0;
pub const STATE_MINIMAL: i32 = 1; // music minimal / timer minimal
pub const STATE_NOTIFICATION: i32 = 2;
pub const STATE_EXPANDED: i32 = 3; // expanded music / controls
pub const STATE_CALL: i32 = 4;
pub const STATE_CHARGING: i32 = 5;
pub const STATE_ALERT: i32 = 6; // silent / volume / bluetooth / alarm

// Activity types (must match NotchCore.java)
pub const TYPE_OTHER: i32 = 0;
pub const TYPE_CALL: i32 = 1;
pub const TYPE_MESSAGE: i32 = 2;
pub const TYPE_MEDIA: i32 = 3;
pub const TYPE_CHARGING: i32 = 4;
pub const TYPE_TIMER: i32 = 5;
pub const TYPE_MAIL: i32 = 6;
pub const TYPE_NAVIGATION: i32 = 7;
pub const TYPE_DOWNLOAD: i32 = 8;
pub const TYPE_ALERT: i32 = 9;

// Category codes (Java maps Notification.CATEGORY_* strings to these)
pub const CAT_NONE: i32 = 0;
pub const CAT_CALL: i32 = 1;
pub const CAT_MESSAGE: i32 = 2;
pub const CAT_EMAIL: i32 = 3;
pub const CAT_TRANSPORT: i32 = 4; // media playback
pub const CAT_ALARM: i32 = 5;
pub const CAT_NAVIGATION: i32 = 6;
pub const CAT_PROGRESS: i32 = 7;
pub const CAT_SOCIAL: i32 = 8;
pub const CAT_PROMO: i32 = 9;
pub const CAT_ERROR: i32 = 10;
pub const CAT_REMINDER: i32 = 11;

// Keyword mask bits (Java scans package + title, sets bits)
pub const KW_CALL: i32 = 1 << 0;
pub const KW_MESSAGE: i32 = 1 << 1;
pub const KW_MAIL: i32 = 1 << 2;
pub const KW_TIMER: i32 = 1 << 3;
pub const KW_MEDIA: i32 = 1 << 4;
pub const KW_CHARGING: i32 = 1 << 5;
pub const KW_NAV: i32 = 1 << 6;
pub const KW_SOCIAL: i32 = 1 << 7;
pub const KW_SECURITY: i32 = 1 << 8;

// Notification flags we care about (mirrors android.app.Notification)
pub const FLAG_ONGOING: i32 = 0x02;
pub const FLAG_GROUP_SUMMARY: i32 = 0x200;

// ---------------------------------------------------------------------
// 1. Geometry
// ---------------------------------------------------------------------

/// Pill geometry in px: (width, height, center_x, top).
///
/// The pill is always symmetric around the camera center_x (plus the
/// user's calibration X delta), and its top is anchored so the camera
/// lens sits vertically centered inside the *idle* pill; expanded
/// states grow downward from that same top edge, exactly like a real
/// iPhone Dynamic Island.
#[allow(clippy::too_many_arguments)]
pub fn geometry(
    state: i32,
    cut_l: i32,
    cut_t: i32,
    cut_r: i32,
    cut_b: i32,
    screen_w: i32,
    density: f32,
    cal_x_dp: f32,
    cal_y_dp: f32,
    cal_w_dp: f32,
    cal_h_dp: f32,
) -> (i32, i32, i32, i32) {
    let d = if density > 0.5 { density } else { 2.75 }; // M53 ~2.75
    let dp = |v: f32| -> f32 { v * d };

    let cut_w = (cut_r - cut_l).max(1) as f32;
    let cut_h = (cut_b - cut_t).max(1) as f32;
    let cam_cx = (cut_l + cut_r) as f32 / 2.0;
    let cam_cy = (cut_t + cut_b) as f32 / 2.0;

    // Idle pill: iPhone proportion (~118dp wide), height wraps the
    // real cutout with a small pad so the lens sits inside the pill.
    let idle_w = (dp(118.0) + cal_w_dp * d).max(cut_w + dp(56.0));
    let idle_h = (cut_h + dp(8.0) + cal_h_dp * d).max(dp(30.0));

    let max_w = (screen_w as f32 - dp(20.0)).max(idle_w);
    let (w, h) = match state {
        STATE_MINIMAL => ((dp(196.0) + cal_w_dp * d).min(max_w), idle_h),
        STATE_NOTIFICATION => (max_w, dp(86.0)),
        STATE_EXPANDED => (max_w, dp(176.0)),
        STATE_CALL => ((dp(300.0)).min(max_w), dp(86.0)),
        STATE_CHARGING => ((dp(210.0) + cal_w_dp * d).min(max_w), idle_h.max(dp(44.0))),
        STATE_ALERT => ((dp(230.0) + cal_w_dp * d).min(max_w), idle_h.max(dp(44.0))),
        _ => (idle_w, idle_h),
    };

    let center_x = cam_cx + cal_x_dp * d;
    // Top anchored on idle height: camera stays centered in the idle
    // band even while the pill grows downward.
    let mut top = cam_cy - idle_h / 2.0 + cal_y_dp * d;
    if top < dp(2.0) {
        top = dp(2.0);
    }
    // Keep the whole pill on screen without breaking symmetry unless
    // it physically cannot fit (expanded states are screen-clamped).
    let half = w / 2.0;
    let cx = center_x.clamp(half + dp(4.0), screen_w as f32 - half - dp(4.0));

    (w.round() as i32, h.round() as i32, cx.round() as i32, top.round() as i32)
}

fn pack_geom(w: i32, h: i32, cx: i32, top: i32) -> i64 {
    // Each field < 4096 on any phone panel (M53: 1080x2400).
    let m = |v: i32| -> i64 { (v.clamp(0, 4095) as i64) & 0xFFF };
    (m(w) << 36) | (m(h) << 24) | (m(cx) << 12) | m(top)
}

// ---------------------------------------------------------------------
// 2. Spring physics
// ---------------------------------------------------------------------

/// One damped-spring step. Returns (new_position, new_velocity).
/// Semi-implicit Euler with substeps so a dropped frame (large dt)
/// cannot explode. Stiffness/damping are tuned by the caller:
/// iPhone morph ≈ stiffness 170, damping 26 (near-critical, a hint
/// of overshoot on width, none of the cheap Android bounce).
pub fn spring_step(pos: f32, vel: f32, target: f32, stiffness: f32, damping: f32, dt_ms: f32) -> (f32, f32) {
    let mut p = pos;
    let mut v = vel;
    let dt = (dt_ms / 1000.0).clamp(0.001, 0.05);
    let steps = 4;
    let h = dt / steps as f32;
    for _ in 0..steps {
        let force = -stiffness * (p - target) - damping * v;
        v += force * h;
        p += v * h;
    }
    // Settle snap: avoid endless micro-redraws (idle = zero frames).
    if (p - target).abs() < 0.35 && v.abs() < 6.0 {
        return (target, 0.0);
    }
    (p, v)
}

pub fn spring_settled(pos: f32, vel: f32, target: f32) -> bool {
    (pos - target).abs() < 0.35 && vel.abs() < 6.0
}

// ---------------------------------------------------------------------
// 3. Classification + priority
// ---------------------------------------------------------------------

/// Returns (activity_type, priority 0..=100). Higher wins the island;
/// the runner-up becomes the detached mini circle.
pub fn classify(category: i32, flags: i32, keyword_mask: i32) -> (i32, i32) {
    if flags & FLAG_GROUP_SUMMARY != 0 {
        return (TYPE_OTHER, 1); // summaries never take the island
    }
    let kw = keyword_mask;
    let (ty, mut prio) = match category {
        CAT_CALL => (TYPE_CALL, 100),
        CAT_ALARM => (TYPE_TIMER, 95),
        CAT_MESSAGE => (TYPE_MESSAGE, 82),
        CAT_TRANSPORT => (TYPE_MEDIA, 62),
        CAT_NAVIGATION => (TYPE_NAVIGATION, 70),
        CAT_EMAIL => (TYPE_MAIL, 46),
        CAT_REMINDER => (TYPE_ALERT, 58),
        CAT_SOCIAL => (TYPE_MESSAGE, 66),
        CAT_PROGRESS => (TYPE_DOWNLOAD, 34),
        CAT_ERROR => (TYPE_ALERT, 74),
        CAT_PROMO => (TYPE_OTHER, 8),
        _ => {
            // No useful category: fall back to keyword heuristics.
            if kw & KW_CALL != 0 {
                (TYPE_CALL, 96)
            } else if kw & KW_TIMER != 0 {
                (TYPE_TIMER, 90)
            } else if kw & KW_MESSAGE != 0 {
                (TYPE_MESSAGE, 80)
            } else if kw & KW_NAV != 0 {
                (TYPE_NAVIGATION, 68)
            } else if kw & KW_MEDIA != 0 {
                (TYPE_MEDIA, 60)
            } else if kw & KW_CHARGING != 0 {
                (TYPE_CHARGING, 52)
            } else if kw & KW_SOCIAL != 0 {
                (TYPE_MESSAGE, 64)
            } else if kw & KW_MAIL != 0 {
                (TYPE_MAIL, 44)
            } else if kw & KW_SECURITY != 0 {
                (TYPE_ALERT, 72)
            } else {
                (TYPE_OTHER, 40)
            }
        }
    };
    if flags & FLAG_ONGOING != 0 && ty != TYPE_CALL {
        prio = (prio - 6).max(5); // ongoing = persistent, less urgent
    }
    (ty, prio.clamp(0, 100))
}

// ---------------------------------------------------------------------
// 4. Waveform
// ---------------------------------------------------------------------

/// Music bar amplitude 0..=1 for bar `index` at time `t_ms`.
/// Layered sines per bar give the organic iPhone waveform motion;
/// paused = flat low bars.
pub fn waveform(t_ms: i64, index: i32, playing: bool) -> f32 {
    if !playing {
        return 0.18;
    }
    let t = t_ms as f32 / 1000.0;
    let i = index as f32;
    let a = (t * 7.3 + i * 1.7).sin().abs();
    let b = (t * 3.1 + i * 0.9).sin().abs();
    let c = (t * 11.7 + i * 2.9).sin().abs();
    (0.22 + 0.78 * (0.5 * a + 0.3 * b + 0.2 * c)).clamp(0.12, 1.0)
}

// ---------------------------------------------------------------------
// JNI exports (Java: com.nayem.dynamicnotch.NotchCore)
// ---------------------------------------------------------------------

#[no_mangle]
pub extern "C" fn Java_com_nayem_dynamicnotch_NotchCore_nativeVersion(
    _env: *mut c_void,
    _cls: *mut c_void,
) -> i32 {
    100 // 1.0.0
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "C" fn Java_com_nayem_dynamicnotch_NotchCore_nativeGeometry(
    _env: *mut c_void,
    _cls: *mut c_void,
    state: i32,
    cut_l: i32,
    cut_t: i32,
    cut_r: i32,
    cut_b: i32,
    screen_w: i32,
    density_milli: i32,
    cal_x_centi_dp: i32,
    cal_y_centi_dp: i32,
    cal_w_centi_dp: i32,
    cal_h_centi_dp: i32,
) -> i64 {
    let (w, h, cx, top) = geometry(
        state,
        cut_l,
        cut_t,
        cut_r,
        cut_b,
        screen_w,
        density_milli as f32 / 1000.0,
        cal_x_centi_dp as f32 / 100.0,
        cal_y_centi_dp as f32 / 100.0,
        cal_w_centi_dp as f32 / 100.0,
        cal_h_centi_dp as f32 / 100.0,
    );
    pack_geom(w, h, cx, top)
}

/// Packs (pos, vel) f32 bit patterns into one i64.
#[no_mangle]
pub extern "C" fn Java_com_nayem_dynamicnotch_NotchCore_nativeSpringStep(
    _env: *mut c_void,
    _cls: *mut c_void,
    pos: f32,
    vel: f32,
    target: f32,
    stiffness: f32,
    damping: f32,
    dt_ms: f32,
) -> i64 {
    let (p, v) = spring_step(pos, vel, target, stiffness, damping, dt_ms);
    ((p.to_bits() as i64) << 32) | (v.to_bits() as i64 & 0xFFFF_FFFF)
}

#[no_mangle]
pub extern "C" fn Java_com_nayem_dynamicnotch_NotchCore_nativeClassify(
    _env: *mut c_void,
    _cls: *mut c_void,
    category: i32,
    flags: i32,
    keyword_mask: i32,
) -> i32 {
    let (ty, prio) = classify(category, flags, keyword_mask);
    (ty << 8) | prio
}

#[no_mangle]
pub extern "C" fn Java_com_nayem_dynamicnotch_NotchCore_nativeWaveform(
    _env: *mut c_void,
    _cls: *mut c_void,
    t_ms: i64,
    index: i32,
    playing: i32,
) -> f32 {
    waveform(t_ms, index, playing != 0)
}

// ---------------------------------------------------------------------
// Tests (run on host in CI: cargo test — CI fails if these fail)
// ---------------------------------------------------------------------
#[cfg(test)]
mod tests {
    use super::*;

    // Galaxy M53 5G reference: 1080x2400, density 2.75, centered hole
    // ~30dp diameter, center ~24dp from top.
    fn m53(state: i32) -> (i32, i32, i32, i32) {
        let d = 2.75f32;
        let hole = (30.0 * d) as i32; // 82px
        let cx = 540;
        let cy = (24.0 * d) as i32; // 66px
        geometry(state, cx - hole / 2, cy - hole / 2, cx + hole / 2, cy + hole / 2,
                 1080, d, 0.0, 0.0, 0.0, 0.0)
    }

    #[test]
    fn idle_pill_centered_on_camera() {
        let (_w, _h, cx, _top) = m53(STATE_IDLE);
        assert_eq!(cx, 540, "idle pill must center exactly on M53 camera");
    }

    #[test]
    fn idle_pill_wraps_cutout() {
        let (w, h, _cx, top) = m53(STATE_IDLE);
        // width ~118dp = 324px, height = 82 + 8dp(22px) = 104px
        assert!((w - 324).abs() <= 2, "idle width {w}");
        assert!((h - 104).abs() <= 2, "idle height {h}");
        // camera center (66px) vertically centered in pill
        assert!((top + h / 2 - 66).abs() <= 1, "top {top} h {h}");
    }

    #[test]
    fn expanded_grows_down_top_anchored() {
        let (_w1, _h1, _c1, top_idle) = m53(STATE_IDLE);
        let (w2, h2, cx2, top2) = m53(STATE_EXPANDED);
        assert_eq!(top2, top_idle, "expanded top must stay anchored");
        assert_eq!(cx2, 540);
        assert!(w2 > 900 && h2 > 400, "expanded {w2}x{h2}");
    }

    #[test]
    fn notification_state_screen_clamped() {
        let (w, _h, cx, _t) = m53(STATE_NOTIFICATION);
        assert!(w <= 1080 - 40, "notif width {w} must leave margins");
        assert!(cx - w / 2 >= 0 && cx + w / 2 <= 1080);
    }

    #[test]
    fn calibration_shifts_pill() {
        let d = 2.75f32;
        let hole = 82;
        let base = geometry(STATE_IDLE, 540 - hole / 2, 25, 540 + hole / 2, 107,
                            1080, d, 0.0, 0.0, 0.0, 0.0);
        let moved = geometry(STATE_IDLE, 540 - hole / 2, 25, 540 + hole / 2, 107,
                             1080, d, 4.0, 2.0, 10.0, 2.0);
        assert_eq!(moved.2 - base.2, 11); // +4dp * 2.75
        assert_eq!(moved.3 - base.3, 6); // +2dp * 2.75, rounded
        assert!(moved.0 > base.0 && moved.1 > base.1);
    }

    #[test]
    fn spring_converges_without_exploding() {
        let (mut p, mut v) = (324.0f32, 0.0f32);
        for _ in 0..240 {
            // 240 frames at 60fps = 4s, target = expanded width
            let (np, nv) = spring_step(p, v, 1025.0, 170.0, 26.0, 16.7);
            p = np;
            v = nv;
            assert!(p.is_finite() && v.is_finite());
            assert!(p < 1400.0, "spring overshoot exploded: {p}");
        }
        assert!(spring_settled(p, v, 1025.0), "p={p} v={v}");
        assert_eq!(p, 1025.0);
    }

    #[test]
    fn spring_survives_dropped_frame() {
        let (p, v) = spring_step(100.0, 0.0, 900.0, 170.0, 26.0, 250.0);
        assert!(p.is_finite() && v.is_finite() && p < 1600.0);
    }

    #[test]
    fn spring_moves_toward_target_immediately() {
        let (p, _v) = spring_step(324.0, 0.0, 1025.0, 170.0, 26.0, 16.7);
        assert!(p > 324.0, "first frame must already move: {p}");
    }

    #[test]
    fn classify_call_beats_message_beats_media() {
        let call = classify(CAT_CALL, 0, 0);
        let msg = classify(CAT_MESSAGE, 0, 0);
        let media = classify(CAT_TRANSPORT, 0, 0);
        assert_eq!(call.0, TYPE_CALL);
        assert_eq!(msg.0, TYPE_MESSAGE);
        assert_eq!(media.0, TYPE_MEDIA);
        assert!(call.1 > msg.1 && msg.1 > media.1);
    }

    #[test]
    fn classify_keyword_fallback_whatsapp() {
        // WhatsApp-style: no category, message keyword from package scan
        let (ty, prio) = classify(CAT_NONE, 0, KW_MESSAGE);
        assert_eq!(ty, TYPE_MESSAGE);
        assert!(prio >= 75);
    }

    #[test]
    fn classify_group_summary_suppressed() {
        let (_ty, prio) = classify(CAT_MESSAGE, FLAG_GROUP_SUMMARY, KW_MESSAGE);
        assert!(prio <= 5);
    }

    #[test]
    fn classify_promo_low_priority() {
        let (_ty, prio) = classify(CAT_PROMO, 0, 0);
        assert!(prio <= 15);
    }

    #[test]
    fn waveform_bounds() {
        for t in (0..5000).step_by(37) {
            for i in 0..5 {
                let a = waveform(t, i, true);
                assert!((0.0..=1.0).contains(&a), "amp {a}");
            }
        }
        assert!(waveform(1000, 0, false) < 0.3, "paused bars stay low");
    }

    #[test]
    fn pack_roundtrip_fields() {
        let packed = pack_geom(324, 104, 540, 14);
        assert_eq!((packed >> 36) & 0xFFF, 324);
        assert_eq!((packed >> 24) & 0xFFF, 104);
        assert_eq!((packed >> 12) & 0xFFF, 540);
        assert_eq!(packed & 0xFFF, 14);
    }
}
