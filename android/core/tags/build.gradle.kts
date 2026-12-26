plugins {
    kotlin("jvm")
    `java-library`
}

// What a song's own file says: its names, the lyrics in its tags, its cover and what its sound
// is. No Android and no dependency in here, so it is tested against files the desktop's own
// tag library wrote.
kotlin { jvmToolchain(21) }

dependencies {
    testImplementation(kotlin("test"))
    testImplementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
}

tasks.test {
    useJUnitPlatform()
    testLogging { showStandardStreams = true }
}
