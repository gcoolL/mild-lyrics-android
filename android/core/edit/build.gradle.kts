plugins {
    kotlin("jvm")
    `java-library`
}

// The editor's pure half: every op, undo, and the drag-sync automaton. No
// Android in here on purpose -- it is goldened against the desktop the same
// way core/document is, and that only works where a plain JVM can run it.
kotlin { jvmToolchain(21) }

dependencies {
    api(project(":core:document"))
    testImplementation(kotlin("test"))
    // The dictionary the app gives the auto split, so the tests cut Japanese with it too.
    testImplementation(project(":core:syllables"))
}

tasks.test {
    useJUnitPlatform()
    // The recorded answers are tens of megabytes of JSON.
    maxHeapSize = "1536m"
    testLogging { showStandardStreams = true }
}
