-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-keep class com.skyfall.android.SkyfallApp { *; }
-keep class com.skyfall.android.ui.MainActivity { *; }
-keep class com.skyfall.android.accessibility.SkyfallAccessibilityService { *; }
-keep class com.skyfall.android.accessibility.SkyfallTileService { *; }

# Keep kotlinx.serialization serializers
-keepattributes RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations
-keepclassmembers class * {
    kotlinx.serialization.KSerializer serializer(...);
}

# OkHttp optional platform / TLS checks
-dontwarn kotlinx.serialization.**
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn org.codehaus.mojo.animal_sniffer.**
