# Edge Panel

A lightweight edge panel for **Android 9 / ColorOS 6**. Tap a small handle on
the screen edge for volume sliders, screenshot, lock screen, and system power menu.

I built it because my phone's physical volume and power buttons broke and I
couldn't afford a repair. It targets entry-level devices, with no dependencies
or foreground service. The panel exists in memory only while open.

<!-- Add a screenshot or short screen recording here: ![Edge Panel](docs/screenshot.png) -->

## Features

- Media, notification, and alarm volume controls.
- Portrait media slider; expandable notification + alarm sliders.
- Landscape volume percentage indicator.
- Screenshot, lock screen, and system power menu actions.
- Portrait power menu above volume; landscape power control in action row.
- Long-press drag for vertical handle positioning.
- Drag handle across screen; release left/right half to switch edges.
- Color-coded sound modes:
  - Green: sound; previous ring + notification volumes restored.
  - Amber: vibrate-only; calls + notifications vibrate.
  - Red: silent; ring + notification volumes muted; vibration off.
  - Blue: sound + incoming-call vibration.
- Silent preset requires no Do Not Disturb access; system ringer indicator stays `Normal`.
- Volume percentages rounded to `5%` increments.
- Matching `26dp` action buttons.
- Overlay watchdog retries detached handle while Accessibility service remains active.

## How it works

Everything runs inside one `AccessibilityService`:

- Handle + panel use `TYPE_ACCESSIBILITY_OVERLAY`; no draw-over-apps permission needed.
- Screenshot, lock screen, and power menu use Accessibility global actions.
- Volume uses `AudioManager`; app reads back applied values and steps when needed.
- No accessibility events or window-content access; low idle CPU use.
- Plain `android.view` views + custom pill slider; no AndroidX or Compose.

## Install

1. Download APK from [Releases](../../releases).
2. Install APK; allow installs from that download source.
3. Open **Edge Panel**; enable service in Accessibility settings.
4. Tap handle on screen edge to open panel.
5. Long-press + drag handle; drop on opposite screen half to switch sides.

Updating may disable Accessibility service. Re-enable service if handle disappears.

## ColorOS tips

- Allow auto-start; exclude app from battery optimization; lock app in recents.
- Enable double-tap-to-wake if using Lock screen without working power button.
- If service stops after reboot, toggle Edge Panel service off/on in Accessibility settings.

## Build from source

Requires JDK 17, Android SDK platform 34, and included Gradle wrapper.

```sh
./gradlew assembleDebug
./gradlew assembleRelease
```

Debug APK: `app/build/outputs/apk/debug/Edge-Panel-debug.apk`
Release APK: `app/build/outputs/apk/release/Edge-Panel-release.apk`

Release build currently uses debug signing; sideload use only.

## Configuration

Constants near top of `PanelService.kt`:

| Setting | Purpose |
|---|---|
| `edgeInsetDp` | Gap between screen edge + handle |
| `handleWidthDp` / `handleHeightDp` | Handle touch area size |
| `openOnSwipe` | Also open panel on inward swipe |
| `panelMinWidthDp` / `panelMaxWidthDp` | Landscape panel width bounds |
| `color*` | Panel, slider, button, and handle colors |

## Known limitations

- Android 9 has no API for excluding screen regions from system back gestures.
- Power menu contents depend on device ROM.
- Silent preset mutes ring + notification streams; Android ringer mode remains `Normal`.
- Device-specific ringer + vibration behavior requires testing.
- Tested on ColorOS 6.1.2 / Android 9.

## Contributing

Open an issue with phone model + ROM version when reporting device problems.

## License

MIT; see [LICENSE](LICENSE).
