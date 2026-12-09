# kotlinx.serialization models
-keepclassmembers class app.bingepilot.plex.** { *** Companion; }
-keepclasseswithmembers class app.bingepilot.plex.** { kotlinx.serialization.KSerializer serializer(...); }
-dontwarn org.slf4j.**
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
