# ProGuard / R8 rules for Muse Multi (with obfuscation enabled for internal classes)
-keep public class com.museai.container.MainActivity { *; }

# Keep AndroidX WebKit multi-profile interfaces & boundary classes
-keep class androidx.webkit.** { *; }
-dontwarn androidx.webkit.**

# Keep WebView JS/ChromeClient callbacks and @JavascriptInterface bridge invoked by framework
-keepattributes JavascriptInterface,RuntimeVisibleAnnotations
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keepclassmembers class * extends android.webkit.WebChromeClient {
    public *;
}
-keepclassmembers class * extends android.webkit.WebViewClient {
    public *;
}
