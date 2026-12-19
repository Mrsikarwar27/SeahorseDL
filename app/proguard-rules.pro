# --- SeahorseDL ---
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod

# Room entities / generated implementations
-keep class com.seahorsedl.app.data.db.** { *; }
-keep class com.seahorsedl.app.data.model.** { *; }
-keep class com.seahorsedl.app.engine.** { *; }
-keep class * extends androidx.room.RoomDatabase
-dontwarn androidx.room.paging.**

# Hilt / Dagger
-dontwarn dagger.hilt.**

# --- youtubedl-android (yt-dlp wrapper) ---
-keep class com.yausername.** { *; }
-keep class io.github.junkfood02.** { *; }
-keep class org.apache.commons.compress.** { *; }
-dontwarn com.yausername.**

# Jackson is used by youtubedl-android for JSON parsing of yt-dlp output.
-keep class com.fasterxml.jackson.** { *; }
-keepclassmembers class * {
    @com.fasterxml.jackson.annotation.* *;
}
-dontwarn com.fasterxml.jackson.**

# yt-dlp bundles python/ffmpeg/aria2c native executables; keep JNI entry points.
-keepclasseswithmembernames class * {
    native <methods>;
}

# Apache Commons IO/Compress used by the engine initializer.
-keep class org.apache.commons.** { *; }
-dontwarn org.apache.commons.**

# Keep kotlinx.serialization generated serializers (navigation routes).
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}
-if @kotlinx.serialization.Serializable class ** {
    static **$* *;
}
-keepclassmembers class <2>$<3> {
    kotlinx.serialization.KSerializer serializer(...);
}



# --- NewPipeExtractor (YouTube native extraction) ---
-keep class org.schabi.newpipe.extractor.** { *; }
-dontwarn org.schabi.newpipe.extractor.**
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.** { *; }
-dontwarn org.mozilla.javascript.**
-dontwarn org.mozilla.classfile.**
-keep class com.github.teamnewpipe.** { *; }
-dontwarn com.github.teamnewpipe.**
