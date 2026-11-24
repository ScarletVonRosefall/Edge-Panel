plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.inori.edgepanel"
    compileSdk = 34

    defaultConfig {
        applicationId = "dev.inori.edgepanel"
        minSdk = 28
        targetSdk = 28          // Android 9; avoids newer restrictions
        versionCode = 4
        versionName = "1.5"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName("debug") // fine for sideloading
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

android.applicationVariants.all {
    val variant = this
    outputs.all {
        val apkOutput = this as com.android.build.gradle.internal.api.BaseVariantOutputImpl
        apkOutput.outputFileName = "Edge-Panel-${variant.name}.apk"
    }
}

dependencies {
    // none on purpose: smaller APK, less RAM
}
