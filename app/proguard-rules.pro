# Keep Vaultix JavaScript bridge methods called from WebView
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# AdMob / R8 missing class workaround for Android 15 LoudnessCodecController
-dontwarn android.media.LoudnessCodecController
-dontwarn android.media.LoudnessCodecController$OnLoudnessCodecUpdateListener
