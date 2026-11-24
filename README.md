# Edge Panel (Android 9 / ColorOS 6)

Build (Android Studio): open this folder, Build > Build APK.
Build (CLI): needs JDK 17, Android SDK (platform 34), Gradle 8.7+
    ./gradlew assembleDebug
    ./gradlew assembleRelease

For testing, attach `app/build/outputs/apk/debug/Edge-Panel-debug.apk` to a
GitHub pre-release. Download the APK on-device and allow installs from that
download source.

Then open the app and enable the Accessibility service. Tap the edge handle to
open the panel; long-press and drag the handle to reposition it.

Screenshot button uses Android's normal screenshot flow.
Portrait panel shows vertical media volume pill by default; expand for notification + alarm.
Do Not Disturb access allows notification volume to reach silent.
Compact controls apply in both orientations; landscape touch area matches portrait.

If ColorOS does not reconnect the enabled Accessibility service after reboot,
open Accessibility settings and toggle Edge Panel off and on. Android does not
allow apps to force-enable or bind their own Accessibility service.
