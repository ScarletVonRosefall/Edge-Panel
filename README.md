# Edge Panel (Android 9 / ColorOS 6)

Build (Android Studio): open this folder, Build > Build APK.
Build (CLI): needs JDK 17, Android SDK (platform 34), Gradle 8.7+
    ./gradlew assembleDebug
    ./gradlew assembleRelease

For testing, attach `app/build/outputs/apk/debug/Edge-Panel-debug.apk` to a
GitHub pre-release. Download the APK on-device and allow installs from that
download source.

Then open the app and enable the Accessibility service. Tap the edge handle to
open the panel; long-press and drag vertically to reposition it.
Drag handle across screen; release on left/right half to switch edges.

Screenshot button uses Android's normal screenshot flow.
Portrait panel shows vertical media volume pill by default; expand for notification + alarm.
Portrait power menu sits above volume controls.
Landscape slider shows volume percentage; power menu shares action row.
Ringer button cycles sound, vibrate-only, silent, + sound with call vibration.
Button tint: green=Sound; amber=Vibrate; red=Silent; blue=Call vibration.
Sound presets restore exact previous ring volume after mute/vibrate.
Silent preset mutes ringtone + notification streams without Do Not Disturb access.
System ringer mode remains normal while silent preset stays active.
All action buttons use matching `26dp` sizing.
Volume readout tracks system changes and rounds percentages to `5%` steps.
Compact controls apply in both orientations; landscape touch area matches portrait.
Handle watchdog retries detached overlays while Accessibility service remains connected.
Handle side changes by dragging + dropping on either screen half.

If ColorOS does not reconnect the enabled Accessibility service after reboot,
open Accessibility settings and toggle Edge Panel off and on. Android does not
allow apps to force-enable or bind their own Accessibility service.
