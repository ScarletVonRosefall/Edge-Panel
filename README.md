# Edge Panel (Android 9 / ColorOS 6)

Build (Android Studio): open this folder, Build > Build APK.
Build (CLI): needs JDK 17, Android SDK (platform 34), Gradle 8.7+
    ./gradlew assembleRelease
    adb install -r app/build/outputs/apk/release/Edge-Panel-release.apk

Then open the app and enable the Accessibility service. Optionally grant Do Not
Disturb access to allow Ring volume to reach silent. Tap the edge handle to open
the panel; long-press and drag the handle to reposition it.
