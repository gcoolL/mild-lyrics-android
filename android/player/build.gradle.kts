plugins {
    id("com.android.library")
    kotlin("android")
}

android {
    namespace = "lyrics.player"
    compileSdk = 36
    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    kotlinOptions { jvmTarget = "21" }
    testOptions { unitTests.isReturnDefaultValues = true }
    // A stand-in speaker, for the tests here and on a device.
    sourceSets { for (t in listOf("test", "androidTest")) getByName(t).java.srcDir("src/fake/kotlin") }
}

dependencies {
    api(project(":core:document"))
    implementation(project(":core:clock"))
    // Media3 is the player and the session in one: ExoPlayer for the audio,
    // MediaLibraryService for the lock screen -- and, because the viewer reads
    // whatever is playing through MediaSessionManager, publishing a session is
    // also how the built-in player is detected by our own viewer. One code
    // path in the viewer for every player, ours included.
    api("androidx.media3:media3-exoplayer:1.4.1")
    api("androidx.media3:media3-session:1.4.1")
    api("androidx.media3:media3-common:1.4.1")
    // Animated album covers are an HLS stream.
    api("androidx.media3:media3-exoplayer-hls:1.4.1")
    // Casting to a Chromecast or a Cast speaker: the session's player swaps to
    // a CastPlayer while a Cast session is up.
    api("androidx.media3:media3-cast:1.4.1")
    api("androidx.mediarouter:mediarouter:1.7.0")
    // The streaming half: resolving a track to an audio URL without an API
    // key. Rhino comes with it -- the sites' own JavaScript has to be run to
    // work out the stream URL -- which is most of its size.
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.26.5")
    testImplementation(kotlin("test"))
    androidTestImplementation(kotlin("test"))
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    // Android's own org.json is a stub under a JVM test.
    testImplementation("org.json:json:20240303")
}
