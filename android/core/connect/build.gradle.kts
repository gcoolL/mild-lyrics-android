plugins {
    kotlin("jvm")
    `java-library`
}

kotlin { jvmToolchain(21) }

// Mild Connect: the paired-device protocol (sealing, the LAN link, the Worker
// link, the session), with no Android in it, so it is tested on the JVM --
// and against the desktop's own Python over loopback.
dependencies {
    // The JsonElement tree only (no @Serializable), as core:document.
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    api("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
    testLogging { showStandardStreams = true }
}
