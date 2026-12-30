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


/** Identify the checked-out source, not the branch or the last release tag. */
fun gitOutput(vararg args: String): String? = runCatching {
    val result = providers.exec {
        workingDir(rootProject.projectDir)
        commandLine("git", *args)
        isIgnoreExitValue = true
    }
    if (result.result.get().exitValue == 0) result.standardOutput.asText.get().trim() else null
}.getOrNull()

val checkoutRoot = gitOutput("rev-parse", "--show-toplevel")?.let { file(it).canonicalFile }
val commitSha = if (checkoutRoot == rootProject.projectDir.canonicalFile) {
    gitOutput("rev-parse", "--verify", "HEAD")?.takeIf { it.matches(Regex("[0-9a-f]{40}")) }
} else null
val checkoutStatus = if (commitSha != null) gitOutput("status", "--porcelain", "--untracked-files=normal") else null
// 版番号: main の履歴にあるコミット数。main では一意かつ単調増加で、同じコミットから常に同じ値になる。
// CI は全履歴を取得する(shallow clone だと数が狂うため)。Git 外のビルドは 1 とする。
// v1.0.346 (82c34f4) まで第一親は84件。PR内のコミット数に依存しない表示版。
val patchNumber = if (commitSha != null) {
    gitOutput("rev-list", "--first-parent", "--count", "HEAD")?.toIntOrNull()?.minus(84)?.coerceAtLeast(0)
} else null
val versionBase = "1.1"
val commitCount = if (commitSha != null) gitOutput("rev-list", "--count", "HEAD")?.toIntOrNull() else null
val buildIdentity = when {
    commitSha == null || checkoutStatus == null -> "local"
    checkoutStatus.isNotEmpty() -> "${commitSha.take(7)}-dirty"
    else -> commitSha.take(7)
}

android {
    namespace = "ai.muse.archproto"
    compileSdk = 34

    defaultConfig {
        applicationId = "ai.muse.archproto"
        minSdk = 26
        targetSdk = 34
        versionCode = commitCount ?: 1
        versionName = "$versionBase.${patchNumber ?: 0} ($buildIdentity)"
        testInstrumentationRunner = "ai.muse.archproto.OfflineRunner"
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
        unitTests.isReturnDefaultValues = true
    }
}

// CI ではコンパイル結果をキャッシュするが、単体テストは毎回実行する。
tasks.withType<Test>().configureEach {
    outputs.doNotCacheIf("Unit tests must execute in CI") { System.getenv("CI") != null }
}

dependencies {
    // The tab list's RecyclerView. Gradle resolves its transitive
    // AndroidX closure (collection, core, customview, ...) from Google
    // Maven; the manual pipeline has to vendor the same set by hand
    // under app/libs-manual/ (see manual-build.sh), which is exactly
    // where the v11 startup crash came from (androidx.collection was
    // missing from the dex). Declaring the dependency here is the fix.
    implementation("androidx.recyclerview:recyclerview:1.3.2")

    // Enable WebAuthn / passkeys inside WebView via Android Credential Manager.
    implementation("androidx.webkit:webkit:1.12.1")

    // Fast JVM unit tests for pure state, search, and ad-block logic.
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")

    // Gesture journey tests (androidTest): black-box, driven through
    // UiAutomator exactly like a finger, with verdicts read back from
    // the app's own state file. No Espresso: the UI is built entirely
    // in code and carries no view IDs for matchers to hold on to.
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}
