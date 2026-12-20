pluginManagement {
    repositories {
        google()
        // Google's official mirror of Maven Central, listed before
        // mavenCentral() itself: Maven Central rate-limits (HTTP 429)
        // the shared egress IPs of hosted CI runners hard enough that
        // plugin resolution failed three attempts in a row, while the
        // mirror serves the same artifacts without the throttle.
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2") }
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        google()
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2") }
        mavenCentral()
    }
}
rootProject.name = "ArchAndroid"
include(":app")
