# Keep Xray-core gomobile classes
-keep class libv2ray.** { *; }
-keep class go.** { *; }
-dontwarn libv2ray.**
-dontwarn go.**

# Keep Gson data models
-keep class com.xraytv.android.model.** { *; }
-keep class com.xraytv.android.core.GeoAssetInfo { *; }
-keep class com.xraytv.android.core.RoutingTestResult { *; }
-keep class com.xraytv.android.util.InstalledAppItem { *; }
-keepattributes Signature, InnerClasses, EnclosingMethod, *Annotation*

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
