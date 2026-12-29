# Keep org.json (available on device, used by unit tests and the rule engine).
-keep class org.json.** { *; }

# OkHttp / Okio
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Jsoup
-keep class org.jsoup.** { *; }
-dontwarn org.jsoup.**

# Media3 keeps its own rules; reflectively created renderers.
-dontwarn androidx.media3.**

# Data models are only used in-process, but keep names for readable logs.
-keep class com.jmcomic.android.data.model.** { *; }
