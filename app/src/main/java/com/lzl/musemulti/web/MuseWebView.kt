package com.lzl.musemulti.web

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.view.View
import android.webkit.WebView
import androidx.core.content.ContextCompat
import com.lzl.musemulti.R

object MuseWebView {
    const val HOME_URL = "https://muse.ai"

    /**
     * 创建配置安全的 WebView。必须在账号独立进程中调用
     * （Application 已按槽位设置 dataDirectorySuffix），否则隔离不成立。
     */
    @SuppressLint("SetJavaScriptEnabled")
    fun create(context: Context): WebView {
        val webView = WebView(context)
        with(webView.settings) {
            // muse.ai 是重 JS 的 Web 应用，必须开启；不注入任何 JS 接口。
            javaScriptEnabled = true
            domStorageEnabled = true
            // 登录态持久化依赖 Cookie + DOM Storage；数据库存储保持开启兼容旧页面。
            @Suppress("DEPRECATION")
            databaseEnabled = true
            cacheMode = WebSettings.LOAD_DEFAULT
            // 安全默认：禁止文件/内容访问、禁止混合内容、开启安全浏览。
            allowFileAccess = false
            allowContentAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            safeBrowsingEnabled = true
            // 弹窗（如 OAuth）由 WebChromeClient 在同进程内处理，保证同一 Profile。
            setSupportMultipleWindows(true)
            // 脚本自动开窗关闭：只有用户手势触发的 window.open 才走
            // onCreateWindow，回调里再核对 isUserGesture（GPT 审查 04）。
            javaScriptCanOpenWindowsAutomatically = false
            builtInZoomControls = true
            displayZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = true
            mediaPlaybackRequiresUserGesture = true
            // 切后台/小窗时预渲染并保持页面状态，回来不白屏不重载。
            offscreenPreRaster = true
        }
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            // 第三方 Cookie 仅在本账号 Profile 内生效，Google 登录跳转需要。
            setAcceptThirdPartyCookies(webView, true)
        }
        // fix16 滑动重影根治：去掉 fix14 强制硬件层（红魔上合成残影叠字），
        // 改默认层 LAYER_TYPE_NONE + 不透明底色 + 关 overScroll 回弹，
        // 工具栏已改非浮动布局，不再有半透明层压在 WebView 上合成。
        webView.setLayerType(View.LAYER_TYPE_NONE, null)
        webView.setBackgroundColor(ContextCompat.getColor(context, R.color.surface))
        webView.overScrollMode = View.OVER_SCROLL_NEVER
        webView.isVerticalScrollBarEnabled = false
        webView.isHorizontalScrollBarEnabled = false
        // 渲染进程保活：切到邮箱看验证码时系统优先不回收本页渲染进程，
        // 页面状态（登录/验证码流程）回来还在。false = 不因不可见自动降级。
        webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        return webView
    }
}
