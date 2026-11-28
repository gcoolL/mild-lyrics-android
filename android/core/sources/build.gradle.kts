plugins {
    kotlin("jvm")
    `java-library`
}

kotlin { jvmToolchain(21) }

dependencies {
    api(project(":core:document"))
    // OkHttp rather than HttpURLConnection: the per-host limit the chain
    // relies on is a Dispatcher setting here, and it is the same library on
    // Android and on the JVM, so the providers are tested where they run.
    api("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
    testLogging { showStandardStreams = true }
}
