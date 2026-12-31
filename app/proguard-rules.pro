# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# Keep all WebView @JavascriptInterface classes & methods (Downloads)
-keepattributes JavascriptInterface, Annotation, Signature, InnerClasses, EnclosingMethod
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class com.example.StudioDownloadBridge { *; }
# Reserved ProGuard slot for custom bot @JavascriptInterface classes

# Keep Room Database, DAOs, and Entities
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao class * { *; }
-keep class com.example.data.** { *; }
-keep class com.example.bot.** { *; }

# Keep AndroidX WebKit & silence harmless annotation warnings
-keep class androidx.webkit.** { *; }
-dontwarn org.jetbrains.annotations.*
-dontwarn javax.annotation.*
