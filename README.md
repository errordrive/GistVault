# Dynamic Notch

iPhone Dynamic Island for Nayem's Samsung Galaxy M53 5G (center
punch-hole camera, 1080x2400, Android 16 / One UI 8). Standalone
app — not a launcher. Package `com.nayem.dynamicnotch`, v1.0.0.
No root. Debug-signed. Built only on GitHub Actions.

## Rust core — real work, not decoration

`rust/notchcore` → `libnotchcore.so` (arm64-v8a, zero external
crates, hand-written JNI `extern "C"` exports with primitive args).
Java (`NotchCore.java`) calls Rust for:

- **Island geometry** — pill width/height/center/top for idle and
  every expanded state, symmetric around the measured camera
  center, top anchored so the lens stays centered in the idle band
  while the pill grows downward (iPhone behaviour), calibration
  deltas applied, screen-clamped.
- **Spring physics** — damped-spring integrator stepped every
  animation frame (semi-implicit Euler, substeps, settle snap so
  idle = zero redraws). This is the iPhone spring-morph feel.
- **Notification classification + priority** — category + flags +
  keyword heuristics → live-activity type and 0–100 priority
  (call > alarm > message > navigation > media > charging > mail).
  Decides what wins the island vs. the detached mini circle.
- **Waveform amplitude** for the music bars.

Rust unit tests (geometry centering on M53 geometry, spring
convergence, classifier ordering, waveform bounds) run on the CI
host with `cargo test` **before** the Android build; CI fails if
they fail. If the `.so` ever fails to load on-device, Java fallback
math (same formulas) keeps the app working and Home tab says so —
but CI verifies `lib/arm64-v8a/libnotchcore.so` is inside the APK.

Java side: overlay window + Canvas drawing, notification listener,
media sessions, telephony/battery/Bluetooth receivers, settings UI,
Notification Center / Control Center, accessibility shade swap.

## Camera-perfect fit (M53)

Real punch-hole measured via `WindowInsets.getDisplayCutout()`
bounding rects in the foreground settings activity, cached for the
overlay service. Fallback: M53 proportions (~30dp hole, center
~24dp from top). Idle pill ~118dp wide (iPhone proportion), height
wraps the cutout so the lens sits inside the black pill.
Calibration tab: X/Y/width/height sliders with live preview (lens
ring marker) + reset, persisted, applied to the live island.

## Notification replacement (no-root maximum)

- Real notifications expand the island (icon, title, text, time,
  action buttons, tap opens app, swipe dismisses).
- Swipe down on island / top-edge strip (left = Notification
  Center, right = Control Center), or pull Samsung's shade with
  accessibility on → iOS panel replaces it (grouped by app,
  stacked cards, clear-all, inline reply via RemoteInput).
- Control Center: flashlight, brightness/volume sliders, Wi-Fi /
  Bluetooth / airplane system panels, DND, rotation lock, camera.

**Honest limits:** Samsung's shade still exists underneath; the
accessibility swap can flash it for one frame. Android forbids
direct Wi-Fi/Bluetooth/airplane toggles and global heads-up
suppression for normal apps. Call answer/decline uses Telecom
APIs and may fall back to opening the dialer. Secure lock screen
is never bypassed.

## Live activities (real data)

Music (MediaSession: art, waveform, controls, progress; minimal +
expanded), calls (state + timer, answer/decline where permitted),
charging/battery %, next-alarm countdown, silent/ringer, volume,
Bluetooth connect, second-activity detached mini circle.
Demo states exist only in the Test tab, labelled demo.

## Permissions — two tiers, only 2 required

### Tier 1 — REQUIRED (only these gate the core island)
| Permission | Why |
|---|---|
| Draw over other apps (`SYSTEM_ALERT_WINDOW`) | draw the island over any app |
| Notification access (`NotificationListenerService`) | real notifications + media sessions for the music island |

With only these two: island, notifications, music, charging and
Notification Center (tap / swipe down on the island) all work.

### Tier 2 — OPTIONAL (never block setup, each with Skip)
| Permission | Only for |
|---|---|
| Accessibility service | intercepting Samsung shade pull-down to replace it with the iOS panel. Without it, island tap/swipe still opens Notification Center; Samsung shade works normally |
| `READ_PHONE_STATE` + `ANSWER_PHONE_CALLS` | call island state/timer + answer/decline |
| `BLUETOOTH_CONNECT` | Bluetooth-device island (device name) |
| `WRITE_SETTINGS` | brightness slider + rotation lock in Control Center |
| Battery-optimization exemption / Never sleeping apps | guidance only — stops One UI killing the island |
| `POST_NOTIFICATIONS` | the small "island active" foreground notice keeping the island alive on Android 13+; no ads/spam |

No runtime permission is requested before the user enables that
feature. Wizard: required steps first, then an "Optional features"
card with a one-line why per item and a **Skip all** button.
Manifest also carries install-time declarations tied to shipped
features (`FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`,
`RECEIVE_BOOT_COMPLETED`, `VIBRATE`, `ACCESS_WIFI_STATE` for the
Wi-Fi tile state, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` for the
guidance deep link) — none of these prompt the user.

## Build / deliver

GitHub Actions `workflow_dispatch` only: `cargo test` (host) →
rustup `aarch64-linux-android` + NDK 26 clang linker → `.so` into
`jniLibs/arm64-v8a` → Gradle 8.9 `assembleDebug` (SDK 34) →
verify `.so` in APK → publish `Dynamic-Notch-v1.0.0.apk` as a
GitHub Release asset (Actions artifact quota was full).

## Phone test checklist (M53)

1. Install APK, open app once (camera measurement), complete the
   2 required Home steps (draw over apps + notification access),
   Start island. Optional features can be skipped entirely.
2. Idle pill wraps the lens with equal black both sides —
   Calibrate tab sliders if a hair off.
3. WhatsApp message → island expands; tap opens chat; swipe
   sideways/up dismisses; action buttons work.
4. Play music → art + waveform minimal; tap → expanded controls
   (play/pause/next/prev, progress); long-press also expands.
5. Plug charger → percent + bolt. Toggle silent → indicator.
   Change volume → indicator.
6. Swipe down from top edge → iOS Notification Center;
   top-right → Control Center. Pull Samsung shade → ours replaces.
7. Music + message together → detached mini circle beside pill.
8. Incoming call → call island with answer/decline.
