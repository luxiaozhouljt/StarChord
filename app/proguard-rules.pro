# Kotlinx Serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.starchord.app.**$$serializer { *; }
-keepclassmembers class com.starchord.app.** {
    *** Companion;
}
-keepclasseswithmembers class com.starchord.app.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# AndroidX Media3 & Notification Support
-keep class androidx.media3.** { *; }
-keep class androidx.media.** { *; }
-keep class android.support.v4.media.** { *; }
-keep public class com.starchord.app.player.VinylPlaybackService { *; }
-keep public class com.starchord.app.player.OfflineDownloadService { *; }
-dontwarn androidx.media3.**
-dontwarn androidx.media.**

# Android AudioFX Equalizer
-keep class android.media.audiofx.** { *; }
