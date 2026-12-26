// The Android-free modules build anywhere a JDK is; :app needs the SDK. Both
// are here now, and `gradle :core:document:test` still works on a machine
// without the SDK because nothing in core/* asks for it.
rootProject.name = "mild-lyrics-android"

pluginManagement {
    repositories {
        google()
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        // NewPipeExtractor publishes nowhere else. Narrowed to that one group
        // so a typo in any other dependency cannot silently resolve against
        // a service that builds whatever a GitHub tag happens to contain.
        maven("https://jitpack.io") {
            // Its own submodules are published under a longer group of the
            // same name, so the filter has to be a prefix rather than one
            // exact group -- with just the short one the parent pom resolves
            // and every artifact under it does not.
            content { includeGroupByRegex("com\\.github\\.TeamNewPipe.*") }
        }
    }
}

include(":core:document")
include(":core:clock")
include(":core:sources")
include(":core:syllables")
include(":core:render")
include(":core:edit")
include(":core:connect")
include(":core:tags")
include(":feature:viewer")
include(":feature:editor")
include(":player")
include(":media")
include(":app")
