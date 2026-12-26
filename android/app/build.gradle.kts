import java.util.Properties

plugins {
    id("com.android.application")
    kotlin("android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The release key lives outside the project (it must never be published): a
// properties file with storeFile, storePassword, keyAlias and keyPassword.
// Every release must be signed with this same key, or Android refuses the
// update over an installed copy -- and so does the app's own updater.
// Without the file the release build comes out unsigned.
val signing = Properties().apply {
    val f = file((findProperty("mild.signing") as String?)
                 ?: "${System.getProperty("user.home")}/.config/mild-lyrics-android/signing.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}

android {
    namespace = "lyrics.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.mildlyrics"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        minSdk = 26
        targetSdk = 36
        versionCode = 25
        versionName = "1.0.1"
    }

    buildFeatures { compose = true }

    packaging {
        resources {
            // Kuromoji ships the same notice files in two of its jars, and a
            // duplicate is an error rather than a choice.
            excludes += setOf("META-INF/CONTRIBUTORS.md", "META-INF/LICENSE.md",
                              "META-INF/NOTICE.md", "META-INF/DEPENDENCIES",
                              "META-INF/{AL2.0,LGPL2.1}")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    kotlin { jvmToolchain(21) }

    signingConfigs {
        if (signing.getProperty("storeFile") != null) create("release") {
            storeFile = file(signing.getProperty("storeFile"))
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            signingConfigs.findByName("release")?.let { signingConfig = it }
            // Shrunk: the extractor and its JavaScript engine are most of the
            // APK and almost none of either is reached. What IS reached is
            // reached by name, so the rules file is what keeps it alive.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro")
        }
    }
}

// The licence texts the APK must carry (Kuromoji's dictionary asks for its
// NO WARRANTY section to go with the program; the META-INF copies are
// dropped by the packaging rule above): the repository's own files, packed
// as assets/licences/.
abstract class Licences : DefaultTask() {
    @get:InputFiles abstract val texts: ConfigurableFileCollection
    @get:OutputDirectory abstract val out: DirectoryProperty
    @TaskAction fun copy() {
        val dir = out.get().asFile.resolve("licences").apply { deleteRecursively(); mkdirs() }
        texts.files.forEach { it.copyTo(dir.resolve(it.name)) }
    }
}
val licences = tasks.register<Licences>("licences") {
    texts.from(rootProject.file("../LICENSE"), rootProject.file("../THIRD_PARTY_NOTICES.md"))
}
androidComponents {
    onVariants { v -> v.sources.assets?.addGeneratedSourceDirectory(licences, Licences::out) }
}

dependencies {
    implementation(project(":core:document"))
    implementation(project(":media"))
    implementation(project(":core:syllables"))
    implementation(project(":feature:viewer"))
    implementation(project(":feature:editor"))
    implementation(project(":player"))
    implementation(project(":core:sources"))
    implementation(project(":core:tags"))
    implementation(project(":core:connect"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // The Compose runtime has to match the Compose COMPILER, which is tied to
    // the Kotlin version (2.2.0). A stale BOM pins a runtime the compiler
    // emits calls the runtime does not have, and the app dies the moment it
    // composes -- which is exactly what the first build did.
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    // The daily cache sweep, and nothing else: one periodic job.
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    // A real blur behind the tab bar and the mini player (RenderEffect on 12+, a scrim before).
    implementation("dev.chrisbanes.haze:haze:1.0.2")
    // Mild Connect's pairing: scanning a computer's QR code (Google's scanner, no camera
    // permission asked here), and drawing this phone's own for another phone.
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    implementation("com.google.zxing:core:3.5.3")

    // On-device tests. The media reader is entirely Android API and nothing
    // about it can be checked on the JVM -- which is how two faults reached a
    // phone before anything here noticed. They live in :app because that is
    // the package that actually owns the declared notification listener.
    testImplementation(kotlin("test"))
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
}
