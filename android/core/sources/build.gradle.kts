plugins {
    kotlin("jvm")
    `java-library`
}

kotlin { jvmToolchain(21) }

dependencies {
    api(project(":core:document"))
    implementation(project(":core:clock"))
    // OkHttp rather than HttpURLConnection: the per-host limit the chain
    // relies on is a Dispatcher setting here, and it is the same library on
    // Android and on the JVM, so the providers are tested where they run.
    api("com.squareup.okhttp3:okhttp:4.12.0")
    // LRCLIB's word syncs are YAML files (Lyricsfile).
    implementation("org.snakeyaml:snakeyaml-engine:2.10")
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
    // The recorded answers are tens of megabytes of JSON.
    maxHeapSize = "1536m"
    testLogging { showStandardStreams = true }
}
