package com.lzl.musemulti

import android.app.Application
import android.content.Context
import android.webkit.WebView
import com.lzl.musemulti.ui.Extras
import com.lzl.musemulti.ui.L

/**
 * 隔离核心：
 * Android 同一进程内所有 WebView 共享同一套 Cookie/Storage（CookieManager 是进程级单例），
 * 无法靠切换 Cookie 实现真隔离。因此每个账号跑在独立进程 :accN 中，
 * 并在该进程创建任何 WebView 之前调用 WebView.setDataDirectorySuffix("accN")，
 * 使该进程的 WebView 数据（Cookie、LocalStorage、IndexedDB、Cache、Service Worker 等）
 * 落入独立目录 app_webview_accN，与其他账号物理隔离。
 *
 * 约束处理：
 * - setDataDirectorySuffix 每个进程只能调用一次、且必须在首个 WebView 创建前，
 *   所以放在 attachBaseContext 最前面（早于 ContentProvider / AndroidX Startup
 *   在子进程中的任何初始化，避免它们先触碰 WebView 引擎使后缀失效或抛异常）。
 * - 后缀与槽位绑定而非账号 id：Application 阶段拿不到 Intent，不知道是哪个账号，
 *   但槽位与进程一一对应；槽位复用前，旧账号数据已由 ClearAccountActivity 清除并验证，
 *   清除完成前元数据不删除、槽位不释放，不会串号。
 * - 主进程不创建 WebView（fix2 起不再调用 disableWebView：它虽只作用于
 *   当前进程、理论上不影响子进程，但进程内不可逆且非必需，去掉以减少变量）。
 * - 后缀设置失败时置 [suffixFailed] 并写崩溃日志，AccountActivity 据此
 *   阻止创建 WebView、回主界面提示，而不是白屏崩溃。
 * - fix2：attachBaseContext 最早期安装崩溃日志捕获（CrashLog），
 *   子进程崩溃堆栈落盘，主界面弹窗可复制。
 */
class MuseMultiApp : Application() {

    companion object {
        /** 账号进程后缀设置是否失败；失败时禁止创建 WebView。 */
        @Volatile
        var suffixFailed: Boolean = false
            private set
    }

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        // 崩溃捕获最先装：后缀设置等后续初始化若抛未捕获异常也能落盘。
        CrashLog.install(base)
        val suffix = getProcessName().substringAfterLast(':', "") // API 28+
        if (suffix.startsWith("acc")) {
            try {
                WebView.setDataDirectorySuffix(suffix)
            } catch (e: Throwable) {
                suffixFailed = true
                CrashLog.record(base, Thread.currentThread(), e)
            }
        }
        // 主进程不碰 WebView 即可，不调用 disableWebView()（见类注释）。
    }

    override fun onCreate() {
        super.onCreate()
        L.init(this)
        Extras.applyTheme(this)
        val suffix = getProcessName().substringAfterLast(':', "")
        if (suffix.startsWith("acc") && !suffixFailed) {
            // 正式版关闭 WebView 调试：debuggable 构建默认开启网页调试，
            // 有设备调试权限的一方能查看/修改页面。登录态应用不需要它。
            // 只在账号进程、设好独立目录之后调用；主进程不碰 WebView，
            // 避免主进程先按默认目录初始化 WebView 引擎。
            WebView.setWebContentsDebuggingEnabled(false)
        }
    }
}
