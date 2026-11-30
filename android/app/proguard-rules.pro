# Rules for the release build. The debug build does not shrink, so a missing
# rule here is a crash that only ever happens to somebody else -- which is why
# they are written when the dependency lands rather than when the release is.

# NewPipeExtractor works the stream URL out by RUNNING the site's own
# JavaScript, in Rhino, which reaches Java classes by name. Nothing reflective
# survives shrinking unless it is named.
-keep class org.schabi.newpipe.extractor.** { *; }
-dontwarn org.schabi.newpipe.extractor.**
-keep class org.mozilla.javascript.** { *; }
-dontwarn org.mozilla.javascript.**
-keep class org.mozilla.classfile.** { *; }
# Rhino optionally compiles to bytecode and optionally logs through these; it
# ships without either on Android and the references are dead.
-dontwarn org.mozilla.javascript.tools.**
-dontwarn javax.script.**

# The extractor parses JSON with nanojson and dates with these.
-dontwarn com.grack.nanojson.**
-dontwarn java.time.**
-dontwarn javax.annotation.**

# kotlinx.serialization keeps its serializers on the companion, found by name.
-keepclassmembers class **$$serializer { *; }
-keepclasseswithmembers class ** {
    public static ** Companion;
}

# The Cast framework finds its options provider by the class name in the
# manifest's meta-data, which R8 does not read.
-keep class lyrics.player.CastOptionsProvider { <init>(); *; }

# kuromoji finds its dictionary next to its own classes (a resource path
# relative to the Tokenizer's package). Renamed, it looks in a package that
# holds nothing, every Japanese line throws, and the song shows no lyrics.
-keep class com.atilika.kuromoji.** { *; }
-keeppackagenames com.atilika.kuromoji.**
