# Keep JavaScript bridge interface methods
-keepclassmembers class com.votube.app.bridge.VotJsBridge {
    @android.webkit.JavascriptInterface <methods>;
}
