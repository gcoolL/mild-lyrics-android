plugins {
    kotlin("jvm")
    `java-library`
}

kotlin { jvmToolchain(21) }

dependencies {
    api(project(":core:sources"))

    // Japanese and Chinese cannot be read a character at a time -- the
    // desktop's own note says it: the reading of a han character depends on
    // the word around it, which is a segmenter and a dictionary rather than a
    // table. These are the Android-usable equivalents of pykakasi and
    implementation("com.atilika.kuromoji:kuromoji-ipadic:0.9.0")

    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
    // The recorded answers are tens of megabytes of JSON.
    maxHeapSize = "1536m"
    testLogging { showStandardStreams = true }
}
