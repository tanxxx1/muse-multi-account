# Muse 多账号管理器混淆规则
# 本工程无反射调用自有类、无序列化框架，默认规则足够。
# 保留 WebView JS 接口相关（如将来添加 @JavascriptInterface 需在此 keep）。
# 账号槽位 Activity 通过 Class.forName("...Acc${slot}Activity") 反射启动，类名必须保留。
-keep class com.lzl.musemulti.ui.Acc*Activity { *; }
-keep class com.lzl.musemulti.ui.Clear*Activity { *; }
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
