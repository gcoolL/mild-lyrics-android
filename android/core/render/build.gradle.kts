plugins {
    id("com.android.library")
    kotlin("android")
}

android {
    namespace = "lyrics.render"
    compileSdk = 36
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    kotlinOptions { jvmTarget = "21" }
    testOptions { unitTests.isReturnDefaultValues = true }
}

dependencies {
    // The lyric column draws a timeline, which is where the rows and their
    // readings come from.
    api(project(":core:syllables"))
    testImplementation(kotlin("test"))
}
