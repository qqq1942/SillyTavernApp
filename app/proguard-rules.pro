# 保留 WebView JavascriptInterface 注解方法不被混淆
-keepclassmembers class top.qqq1942.sillytavern.MainActivity$AndroidBridge {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes JavascriptInterface
-keepattributes *Annotation*
