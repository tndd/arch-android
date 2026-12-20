plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// CI restores the project's shared debug keystore from a GitHub Secret
// and points KEYSTORE_FILE at it, so CI-built APKs are signed with the
// same key as the manually built ones (~/.android/debug.keystore) and
// stay overwrite-installable over them. When the variable is unset
// (ordinary local builds), Gradle's default debug key is used instead.
val keystoreFile = System.getenv("KEYSTORE_FILE")

android {
    namespace = "ai.muse.archproto"
    compileSdk = 34

    defaultConfig {
        applicationId = "ai.muse.archproto"
        minSdk = 26
        targetSdk = 34
        versionCode = 15
        versionName = "0.1-prototype.15"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (keystoreFile != null) {
            create("shared") {
                storeFile = file(keystoreFile)
                storePassword = System.getenv("KEYSTORE_PASSWORD") ?: "android"
                keyAlias = System.getenv("KEY_ALIAS") ?: "androiddebugkey"
                keyPassword = System.getenv("KEY_PASSWORD") ?: "android"
            }
        }
    }

    buildTypes {
        getByName("debug") {
            isMinifyEnabled = false
            if (keystoreFile != null) {
                signingConfig = signingConfigs.getByName("shared")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    testOptions {
        // Each test in its own process, with the app's data cleared
        // between tests by the orchestrator. This is load-bearing for
        // the gesture suite: the tests reset the app by relaunching
        // from the seed state, and the seemingly obvious in-test
        // alternative — `pm clear` on our own package — force-stops
        // the very process the instrumentation runs in and kills the
        // test run ("Process crashed"). The orchestrator issues the
        // clear from outside the app process, which is the only place
        // it can safely be done.
        execution = "ANDROIDX_TEST_ORCHESTRATOR"
    }
}

dependencies {
    // The tab list's RecyclerView. Gradle resolves its transitive
    // AndroidX closure (collection, core, customview, ...) from Google
    // Maven; the manual pipeline has to vendor the same set by hand
    // under app/libs-manual/ (see manual-build.sh), which is exactly
    // where the v11 startup crash came from (androidx.collection was
    // missing from the dex). Declaring the dependency here is the fix.
    implementation("androidx.recyclerview:recyclerview:1.3.2")

    // Gesture journey tests (androidTest): black-box, driven through
    // UiAutomator exactly like a finger, with verdicts read back from
    // the app's own state file. No Espresso: the UI is built entirely
    // in code and carries no view IDs for matchers to hold on to.
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:orchestrator:1.5.1")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}
