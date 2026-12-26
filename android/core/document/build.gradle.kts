plugins {
    kotlin("jvm")
    // `java-library` for `api`: the document envelope is a JsonObject and it
    // appears in this module's public signatures, so anything calling
    // `fromBody` needs the type too.
    `java-library`
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    // Only the JsonElement tree API is used, never @Serializable, so the
    // compiler plugin is not needed -- and the document envelope is a shape
    // that changes per source, which a generated serialiser would fight.
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
    // The recorded answers are tens of megabytes of JSON.
    maxHeapSize = "1536m"
    testLogging { showStandardStreams = true }
}
