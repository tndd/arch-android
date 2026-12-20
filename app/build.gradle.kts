plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "ai.muse.archproto"
    compileSdk = 34

    defaultConfig {
        applicationId = "ai.muse.archproto"
        minSdk = 26
        targetSdk = 34
        versionCode = 3
        versionName = "0.1-prototype.3"
    }

    buildTypes {
        getByName("debug") {
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    // The tab list's RecyclerView (v10). Its transitive AndroidX
    // closure (core, customview, ...) resolves from Google Maven
    // under Gradle; the manual pipeline vendors the same set under
    // app/libs-manual/ instead (see manual-build.sh).
    implementation("androidx.recyclerview:recyclerview:1.3.2")
}
