# BetterYAMF is an Xposed/LSPosed module loaded by the framework and launcher
# processes. Keep the module package, its AIDL stubs/proxies, Hilt/Room
# generated classes, Gson models and third-party reflection helpers intact.
-keep class com.buildsession.betterYAMF.** { *; }
-keep class com.qauxv.** { *; }
-keep class rikka.** { *; }
-keep class com.github.kyuubiran.** { *; }
-keep class de.robv.android.xposed.** { *; }
-keep class dev.rikka.** { *; }

-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,Exceptions,SourceFile,LineNumberTable
-keepclassmembers class * {
    @androidx.room.** <fields>;
}
-keepclassmembers enum * { *; }
-keep class * extends android.content.ContentProvider { *; }
-dontwarn edu.umd.cs.findbugs.annotations.SuppressFBWarnings
-dontwarn javax.annotation.Nonnull
