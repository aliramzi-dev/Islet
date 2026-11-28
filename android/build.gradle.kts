plugins {
    id("com.android.application") version "8.7.2"
}

android {
    namespace = "com.islet.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.islet.app"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// Google OAuth client (docs/SYNC-DRIVE.md): ../secrets/oauth-client.json is copied into the APK assets at build time,
// never into src/. Missing file -> the app shows "Sync not configured" and works offline.
val isletAssets = layout.buildDirectory.dir("generated/isletAssets")
val copyOauthClient by tasks.registering(Copy::class) {
    from(rootProject.file("../secrets/oauth-client.json"))
    into(isletAssets)
}
android.sourceSets.getByName("main").assets.srcDir(isletAssets)
tasks.named("preBuild") { dependsOn(copyOauthClient) }
