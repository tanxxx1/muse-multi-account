package com.lzl.musemulti.ui

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Message
import android.view.View
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.drawerlayout.widget.DrawerLayout
import com.lzl.musemulti.MuseMultiApp
import com.lzl.musemulti.R
import com.lzl.musemulti.data.Account
import com.lzl.musemulti.data.AccountRepository
import com.lzl.musemulti.data.ExternalUrlPolicy
import com.lzl.musemulti.data.SlotOwner
import com.lzl.musemulti.web.MuseWebView

/**
 * 单个账号的浏览界面，运行在该账号的独立进程 :acc<slot> 中。
 * 左侧抽屉为账号列表（宽屏时抽屉常开逻辑由 DrawerLayout 统一处理，窄屏滑动/按钮打开），
 * 右侧为本账号 Profile 的 WebView。切换账号 = 启动另一槽位的 Activity（另一进程），
 * 绝不在同一 WebView 里换 Cookie。
 */
abstract class AccountActivity : AppCompatActivity() {

    abstract val slot: Int

    private lateinit var repository: AccountRepository
    private lateinit var drawer: DrawerLayout
    private lateinit var webView: WebView
    private lateinit var progress: ProgressBar
    private lateinit var errorView: LinearLayout
    private lateinit var titleView: TextView
    private lateinit var accountList: ListView
    private var accounts: List<Account> = emptyList()
    private var current: Account? = null
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private var popupDialog: AlertDialog? = null
    private var popupView: WebView? = null
    private var commanderDone = false
    private val renderGoneTimes = mutableListOf<Long>()
    private var webViewDestroyed = false

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uris = WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
        fileChooserCallback?.onReceiveValue(uris)
        fileChooserCallback = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_account)
        findViewById<TextView>(R.id.error_title).text = L.t("页面加载失败", "Page failed to load")
        findViewById<TextView>(R.id.error_desc).text =
            L.t("检查网络或梯子后重试，登录态不会丢", "Check your network or proxy and retry — your login is safe")
        findViewById<TextView>(R.id.btn_retry).text = L.t("重试", "Retry")
        findViewById<TextView>(R.id.drawer_title).text = L.t("账号", "Accounts")
        findViewById<TextView>(R.id.drawer_subtitle).text =
            L.t("点按切换 · 长按删除", "Tap to switch · Long-press to delete")
        findViewById<TextView>(R.id.btn_add).text = L.t("＋  添加账号", "＋  Add account")
        repository = AccountRepository(this)
        drawer = findViewById(R.id.drawer)
        drawer.setScrimColor(0x99000000.toInt()) // fix13: 抽屉打开时压暗网页，防叠影透字
        // fix15: 抽屉滑动/沉降动画期间冻结 WebView 渲染，消除开合瞬间重影叠字；
        // 程序化开关已改即时（animate=false），手势滑动仍走此冻结，动画结束恢复。
        drawer.addDrawerListener(object : DrawerLayout.DrawerListener {
            override fun onDrawerSlide(drawerView: View, slideOffset: Float) {}
            override fun onDrawerOpened(drawerView: View) {}
            override fun onDrawerClosed(drawerView: View) {}
            override fun onDrawerStateChanged(newState: Int) {
                if (!::webView.isInitialized || webViewDestroyed) return
                if (newState == DrawerLayout.STATE_IDLE) webView.onResume() else webView.onPause()
            }
        })
        progress = findViewById(R.id.progress)
        errorView = findViewById(R.id.error_view)
        titleView = findViewById(R.id.title)
        accountList = findViewById(R.id.account_list)

        val accountId = intent.getStringExtra(EXTRA_ACCOUNT_ID)
        accounts = when (val listed = repository.listResult()) {
            is AccountRepository.ListResult.Ok -> listed.accounts
            is AccountRepository.ListResult.Error -> {
                Toast.makeText(this, listed.message, Toast.LENGTH_LONG).show()
                emptyList()
            }
        }
        // 必须 ID 与槽号同时对上：旧任务在槽位被删后复用给新账号时恢复，
        // 只按槽号选会误开新账号的会话。ID 缺失或不匹配一律回主界面。
        current = accounts.firstOrNull { it.id == accountId && it.slot == slot }
        if (current == null) {
            // 账号已被删除或槽位已复用（例如进程回收后从旧任务恢复）：回主界面，不误开他人 Profile。
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return
        }
        // 打开/恢复 WebView 前独立交叉校验槽位归属标记（GPT 审查 01）：
        // 索引槽号与标记对不上时绝不打开该槽 Cookie 目录，回主界面暂停处理。
        if (!SlotOwner.verify(this, current!!)) {
            Toast.makeText(
                this, L.t("账号归属校验失败，已暂停打开以防串号。请勿卸载或清除应用数据。", "Ownership check failed; opening paused to prevent mix-ups. Do not uninstall or clear app data."),
                Toast.LENGTH_LONG
            ).show()
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return
        }
        if (!repository.touch(current!!.id)) {
            Toast.makeText(this, L.t("保存最近使用时间失败", "Failed to save last-used time"), Toast.LENGTH_SHORT).show()
        }
        titleView.text = current!!.name
        // fix12 保活：账号页存活期间跑前台服务，防切后台看验证码时进程被回收。
        // 通知权限只请求一次，未授予服务照常运行、通知隐藏，降级不崩。
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1001)
        }
        KeepAliveService.start(this, slot, current!!.id, current!!.name)
        // 数据目录后缀设置失败时绝不创建 WebView（会串号或崩溃），回主界面提示重启。
        if (MuseMultiApp.suffixFailed) {
            Toast.makeText(
                this, L.t("账号进程初始化失败，请强行停止应用后重试。登录态不会丢。", "Account process init failed; force-stop the app and retry. Your login is safe."),
                Toast.LENGTH_LONG
            ).show()
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return
        }
        Features.applyProxy(current!!.proxy)
        setupWebView()
        if (intent.getBooleanExtra(EXTRA_CLEAR_CACHE, false)) {
            webView.clearCache(true)
            Toast.makeText(this, L.t("已清理「${current!!.name}」的缓存（登录态保留）", "Cleared cache for \"${current!!.name}\" (login kept)"), Toast.LENGTH_LONG).show()
        }
        setupDrawer()
        findViewById<View>(R.id.btn_menu).setOnClickListener { drawer.openDrawer(GravityCompat.START, false) }
        findViewById<View>(R.id.btn_refresh).setOnClickListener { webView.reload() }
        findViewById<View>(R.id.btn_home).setOnClickListener { webView.loadUrl(MuseWebView.HOME_URL) }
        findViewById<View>(R.id.btn_retry).setOnClickListener {
            errorView.visibility = View.GONE
            if (webViewDestroyed) {
                // 渲染进程反复死亡后手动重试：清计数并重建 WebView。
                renderGoneTimes.clear()
                webViewDestroyed = false
                setupWebView()
                webView.loadUrl(lastUrl() ?: MuseWebView.HOME_URL)
            } else {
                webView.reload()
            }
        }
        findViewById<View>(R.id.btn_add).setOnClickListener { showAddDialog() }
        listOf(R.id.btn_menu, R.id.btn_home, R.id.btn_refresh, R.id.btn_add, R.id.btn_retry)
            .forEach { GlassUi.pressScale(findViewById(it)) }

        // fix16: 非浮动纵向布局，工具栏与 WebView 不重叠；
        // 根容器吃状态栏/导航栏/键盘(IME) inset。targetSdk 35 强制边到边后
        // adjustResize 不再自动缩窗口，必须手动把 IME 高度加到底部内边距，
        // 键盘弹出时网页区上缩、输入框完整露在键盘上方，收起自动恢复。
        val rootContent = findViewById<View>(R.id.root_content)
        ViewCompat.setOnApplyWindowInsetsListener(rootContent) { v, insets ->
            val statusTop = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            val imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            v.setPadding(v.paddingLeft, statusTop, v.paddingRight, maxOf(navBottom, imeBottom))
            insets
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    drawer.isDrawerOpen(GravityCompat.START) -> drawer.closeDrawer(GravityCompat.START, false)
                    webView.canGoBack() -> webView.goBack()
                    else -> {
                        startActivity(Intent(this@AccountActivity, MainActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
                        finish()
                    }
                }
            }
        })

        // 保活：进程还在时 Activity 不重建、页面原样保留（见 onPause 不暂停 WebView）。
        // 只有进程被系统回收后才走到这里：先恢复历史栈，失败则回到上次页面而非首页，
        // 避免登录/验证码流程被打回起点。
        if (savedInstanceState != null) {
            // restoreState 后页面异步恢复，url 此刻可能为空，不能再叠加 loadUrl 冲掉恢复。
            if (webView.restoreState(savedInstanceState) == null) {
                // 历史栈恢复失败时回到切后台前那一页的完整地址（含登录流程参数，
                // 只存系统 Bundle 不落盘），而不是被剥过参数的 lastUrl。
                webView.loadUrl(
                    savedInstanceState.getString(KEY_CURRENT_URL)
                        ?: lastUrl() ?: MuseWebView.HOME_URL
                )
            }
            // 登录弹窗切后台被系统回收时，回来把弹窗和它那一页一起恢复。
            savedInstanceState.getString(KEY_POPUP_URL)?.let { restorePopup(it) }
        } else {
            webView.loadUrl(lastUrl() ?: MuseWebView.HOME_URL)
        }
    }

    private fun setupDrawer() {
        refreshAccountList()
        accountList.setOnItemClickListener { _, _, position, _ ->
            val target = accounts[position]
            drawer.closeDrawer(GravityCompat.START, false)
            if (target.id != current?.id) openAccount(target)
        }
        accountList.setOnItemLongClickListener { _, _, position, _ ->
            showDeleteDialog(accounts[position])
            true
        }
    }

    private fun refreshAccountList() {
        accounts = repository.list()
        accountList.adapter = AccountListAdapter(this, accounts, current?.id)
    }

    private fun openAccount(account: Account) {
        val cls = Class.forName("com.lzl.musemulti.ui.Acc${account.slot}Activity")
        startActivity(Intent(this, cls)
            .putExtra(EXTRA_ACCOUNT_ID, account.id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS))
        // 当前账号进程保留在后台，系统内存不足时自行回收；登录态已落盘，回收不丢。
    }

    private fun showAddDialog() = Dialogs.showAdd(this, repository) { refreshAccountList(); openAccount(it) }

    private fun showDeleteDialog(account: Account) {
        Dialogs.showDelete(this, account) {
            // 清除必须在该账号自己的进程里做（CookieManager 是进程级的）。
            val cls = Class.forName("com.lzl.musemulti.ui.Clear${account.slot}Activity")
            startActivity(Intent(this, cls)
                .putExtra(EXTRA_ACCOUNT_ID, account.id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            if (account.id == current?.id) finish()
        }
    }

    /**
     * 导航策略（GPT 审查 04）：http/https 与内部 scheme 留在本 Profile；
     * 跳外部应用只允许用户在主框架主动点出的必要协议（tel/mailto/sms/geo），
     * 子框架、无手势跳转与 intent/file/content/javascript 等一律拦截。
     * 主窗口与登录弹窗共用同一策略。
     */
    private fun handleOverrideUrl(request: WebResourceRequest): Boolean {
        val url = request.url
        return when (url.scheme?.lowercase()) {
            "http", "https", "about", "data", "blob" -> false
            else -> {
                if (ExternalUrlPolicy.isAllowed(
                        url.scheme, request.isForMainFrame, request.hasGesture()
                    )
                ) {
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, url)) }
                }
                true
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        webView = MuseWebView.create(this)
        // 插到最底层，错误提示层（布局中已声明）保持在上层可点击。
        findViewById<android.widget.FrameLayout>(R.id.web_container).addView(webView, 0)
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                handleOverrideUrl(request)

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                progress.visibility = View.VISIBLE
                errorView.visibility = View.GONE
            }

            override fun onPageFinished(view: WebView, url: String?) {
                progress.visibility = View.GONE
                findViewById<View>(R.id.loading_view).visibility = View.GONE // fix14 切号加载占位，页面就绪才撤
                CookieManager.getInstance().flush() // 登录态及时落盘，进程被杀不丢
                saveLastUrl(url)
                maybeRunCommander()
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                // SPA 内部跳转（pushState）不触发 onPageFinished，
                // 在这里同步记录当前页，进程被回收后才能回到这一页。
                if (!isReload) saveLastUrl(url)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) {
                    progress.visibility = View.GONE
                    findViewById<View>(R.id.loading_view).visibility = View.GONE
                    errorView.visibility = View.VISIBLE
                }
            }

            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                // 渲染进程被系统回收：重建 WebView 并回到上次页面，登录态在磁盘上不丢，
                // 返回 true 阻止系统直接杀掉整个 App 进程。
                // 60 秒内超过 2 次则停在错误页提示，不再无限重建（防白屏-重建-再死循环）。
                val now = System.currentTimeMillis()
                renderGoneTimes.removeAll { now - it > 60_000 }
                renderGoneTimes.add(now)
                val container = findViewById<android.widget.FrameLayout>(R.id.web_container)
                container.removeView(view)
                view.destroy()
                if (renderGoneTimes.size > 2) {
                    webViewDestroyed = true
                    progress.visibility = View.GONE
                    errorView.visibility = View.VISIBLE
                    Toast.makeText(
                        this@AccountActivity,
                        L.t("页面渲染进程反复停止，已暂停自动恢复。请更新系统 WebView 后重试，登录态不会丢。", "Renderer keeps stopping; auto-recovery paused. Update System WebView and retry — your login is safe."),
                        Toast.LENGTH_LONG
                    ).show()
                    return true
                }
                setupWebView()
                webView.loadUrl(lastUrl() ?: MuseWebView.HOME_URL)
                return true
            }

            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                handler.cancel() // 绝不忽略 SSL 错误继续加载
                Toast.makeText(this@AccountActivity, L.t("证书校验失败，已停止加载", "Certificate check failed; loading stopped"), Toast.LENGTH_LONG).show()
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                progress.progress = newProgress
                if (newProgress in 1..99) progress.visibility = View.VISIBLE // fix13: 100 时等 onPageFinished 再隐藏，防白屏无指示
                if (newProgress >= 40) findViewById<View>(R.id.loading_view).visibility = View.GONE // fix14 内容已开始绘制，撤占位防白屏感
            }

            override fun onShowFileChooser(
                view: WebView,
                callback: ValueCallback<Array<Uri>>,
                params: FileChooserParams
            ): Boolean {
                fileChooserCallback?.onReceiveValue(null)
                fileChooserCallback = callback
                return runCatching {
                    fileChooserLauncher.launch(params.createIntent())
                    true
                }.getOrElse {
                    fileChooserCallback = null
                    false
                }
            }

            override fun onCreateWindow(
                view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message
            ): Boolean {
                // 无用户手势的脚本开窗默认拒绝（GPT 审查 04），
                // 只放行用户主动点出的登录/OAuth 弹窗。
                if (!isUserGesture) return false
                // 弹窗 WebView 与主 WebView 同进程，共享本账号 Profile。
                // 统一经 closePopup(实例) 移除释放：每个回调只关自己所属的
                // 窗口，旧窗口迟到的 onDismiss 不会误关新窗口（GPT 审查 03）。
                val (popup, dialog) = createPopup()
                return runCatching {
                    dialog.show()
                    (resultMsg.obj as WebView.WebViewTransport).webView = popup
                    resultMsg.sendToTarget()
                    true
                }.getOrElse {
                    closePopup(dialog, popup)
                    false
                }
            }

            override fun onPermissionRequest(request: PermissionRequest) {
                request.deny() // 未声明摄像头/麦克风权限，一律拒绝
            }

            override fun onGeolocationPermissionsShowPrompt(
                origin: String, callback: GeolocationPermissions.Callback
            ) {
                callback.invoke(origin, false, false)
            }
        }
        webView.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            runCatching {
                val uri = Uri.parse(url)
                // 只下载 http/https；不手工附带 Cookie：系统下载器会把请求头
                // 存入下载数据库并在重定向时原样重发，跨域跳转会把登录凭据
                // 带给其他域名。需鉴权的文件请用网站给的短期下载链接。
                require(uri.scheme == "https" || uri.scheme == "http") { L.t("不支持的下载地址", "Unsupported download address") }
                val request = DownloadManager.Request(uri).apply {
                    setMimeType(mimeType)
                    addRequestHeader("User-Agent", userAgent)
                    setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    setDestinationInExternalPublicDir(
                        Environment.DIRECTORY_DOWNLOADS,
                        android.webkit.URLUtil.guessFileName(url, contentDisposition, mimeType)
                    )
                }
                (getSystemService(DOWNLOAD_SERVICE) as DownloadManager).enqueue(request)
                Toast.makeText(this, L.t("已开始下载", "Download started"), Toast.LENGTH_SHORT).show()
            }.onFailure {
                Toast.makeText(this, L.t("下载失败", "Download failed"), Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** 创建登录弹窗 WebView（同进程同 Profile），调用方负责 show。 */
    private fun createPopup(): Pair<WebView, AlertDialog> {
                closePopup()
                val popup = MuseWebView.create(this)
                lateinit var dialog: AlertDialog
                dialog = AlertDialog.Builder(this@AccountActivity)
                    .setView(popup)
                    .setNegativeButton(L.t("关闭", "Close")) { _, _ -> closePopup(dialog, popup) }
                    .create()
                popupDialog = dialog
                popupView = popup
                dialog.setOnDismissListener { closePopup(dialog, popup) }
                popup.webChromeClient = object : WebChromeClient() {
                    override fun onCloseWindow(window: WebView) {
                        if (window === popup) closePopup(dialog, popup)
                    }

                    // 弹窗内不再嵌套开窗，避免窗口链失控。
                    override fun onCreateWindow(
                        view: WebView, isDialog: Boolean,
                        isUserGesture: Boolean, resultMsg: Message
                    ): Boolean = false

                    override fun onPermissionRequest(request: PermissionRequest) {
                        request.deny()
                    }

                    override fun onGeolocationPermissionsShowPrompt(
                        origin: String, callback: GeolocationPermissions.Callback
                    ) {
                        callback.invoke(origin, false, false)
                    }
                }
                popup.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView, request: WebResourceRequest
                    ): Boolean = handleOverrideUrl(request)

                    override fun onReceivedSslError(
                        view: WebView, handler: SslErrorHandler, error: SslError
                    ) {
                        handler.cancel() // 弹窗同样绝不忽略 SSL 错误
                        Toast.makeText(
                            this@AccountActivity, L.t("证书校验失败，已停止加载", "Certificate check failed; loading stopped"),
                            Toast.LENGTH_LONG
                        ).show()
                    }

                    override fun onRenderProcessGone(
                        view: WebView, detail: android.webkit.RenderProcessGoneDetail
                    ): Boolean {
                        if (view === popup) closePopup(dialog, popup)
                        Toast.makeText(
                            this@AccountActivity, L.t("登录窗口已中断，请重新打开验证。", "Sign-in window interrupted. Please reopen to verify."),
                            Toast.LENGTH_LONG
                        ).show()
                        return true
                    }
                }
                return popup to dialog
    }

    /** 进程被回收后恢复登录弹窗：重建弹窗并回到它切后台前那一页。 */
    private fun restorePopup(url: String) {
        val (popup, dialog) = createPopup()
        runCatching {
            dialog.show()
            popup.loadUrl(url)
        }.onFailure { closePopup(dialog, popup) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // 从主界面/桌面切回来时只把已有页面带到前台，绝不重载：
        // 登录/验证码流程和已输入内容原样保留。
        if (::accountList.isInitialized) refreshAccountList()
    }

    override fun onResume() {
        super.onResume()
        // 保活服务若此前启动被拒/被系统停掉，前台时补启动（已启动则内部跳过，不重复）。
        current?.let { KeepAliveService.start(this, slot, it.id, it.name) }
        if (::webView.isInitialized) {
            webView.onResume()
            webView.resumeTimers()
        }
        if (::accountList.isInitialized) refreshAccountList()
    }

    override fun onPause() {
        // 关键保活：切后台（去邮箱看验证码）时不调用 webView.onPause()/pauseTimers()，
        // 页面 JS、倒计时和登录流程继续跑，回来原样继续，不重载、不掉流程。
        // 只把 Cookie 落盘并记下当前页，防进程被系统回收后无处恢复。
        if (::webView.isInitialized) {
            CookieManager.getInstance().flush()
            saveLastUrl(webView.url)
        }
        super.onPause()
    }

    override fun onTrimMemory(level: Int) {
        // 不清缓存、不销毁 WebView：内存紧张时宁可让系统回收整个进程，
        // 也不主动把页面状态弄丢。
        super.onTrimMemory(level)
    }

    /** 指挥官模式执行端：页面加载后自动填入指令并发送，然后跳下一个账号。 */
    private fun maybeRunCommander() {
        if (commanderDone) return
        val command = intent.getStringExtra(EXTRA_COMMANDER_COMMAND) ?: return
        commanderDone = true
        val idx = intent.getIntExtra(EXTRA_COMMANDER_INDEX, 1)
        val total = intent.getIntExtra(EXTRA_COMMANDER_TOTAL, 1)
        Toast.makeText(this, L.t("指挥官进度 $idx/$total：正在发送给「${current?.name}」", "Commander $idx/$total: sending to \"${current?.name}\""), Toast.LENGTH_SHORT).show()
        val escaped = org.json.JSONObject.quote(command)
        val js = """
            (function(){
              var text = $escaped;
              var el = document.querySelector('textarea') ||
                document.querySelector('[contenteditable="true"]') ||
                document.querySelector('input[type="text"]');
              if(!el) return 'no-input';
              el.focus();
              if(el.tagName==='TEXTAREA' || el.tagName==='INPUT'){
                var setter = Object.getOwnPropertyDescriptor(
                  el.tagName==='TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype,
                  'value').set;
                setter.call(el, text);
              } else {
                document.execCommand('selectAll', false, null);
                document.execCommand('insertText', false, text);
              }
              el.dispatchEvent(new Event('input', {bubbles:true}));
              el.dispatchEvent(new Event('change', {bubbles:true}));
              return 'filled';
            })()
        """.trimIndent()
        webView.postDelayed({
            webView.evaluateJavascript(js) {
                webView.postDelayed({
                    val clickJs = """
                        (function(){
                          var btns = Array.from(document.querySelectorAll('button'));
                          var btn = btns.find(function(b){
                            var t = (b.getAttribute('aria-label')||'') + (b.textContent||'');
                            return /send|发送/i.test(t) && !b.disabled;
                          }) || document.querySelector('button[type="submit"]:not([disabled])');
                          if(btn){ btn.click(); return 'sent'; }
                          return 'no-button';
                        })()
                    """.trimIndent()
                    webView.evaluateJavascript(clickJs) { result ->
                        Toast.makeText(
                            this,
                            if (result?.contains("sent") == true) L.t("指挥官进度 $idx/$total：已发送给「${current?.name}」", "Commander $idx/$total: sent to \"${current?.name}\"")
                            else L.t("指挥官进度 $idx/$total：「${current?.name}」没找到发送按钮，请手动发送", "Commander $idx/$total: no send button found for \"${current?.name}\", please send manually"),
                            Toast.LENGTH_SHORT
                        ).show()
                        webView.postDelayed({ nextCommander() }, 1800)
                    }
                }, 900)
            }
        }, 2200)
    }

    private fun nextCommander() {
        val idx = intent.getIntExtra(EXTRA_COMMANDER_INDEX, 1)
        val total = intent.getIntExtra(EXTRA_COMMANDER_TOTAL, 1)
        val queueJson = intent.getStringExtra(EXTRA_COMMANDER_QUEUE_JSON)
        val queue = runCatching { org.json.JSONArray(queueJson ?: "[]") }
            .getOrDefault(org.json.JSONArray())
        if (queue.length() == 0) {
            Toast.makeText(this, L.t("指挥官：全部 $total 段派活完成", "Commander: all $total parts sent"), Toast.LENGTH_LONG).show()
            startActivity(Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
            return
        }
        val next = queue.getJSONObject(0)
        val rest = org.json.JSONArray()
        for (i in 1 until queue.length()) rest.put(queue.getJSONObject(i))
        val slot = next.optInt("slot", -1); if (slot < 0) return
        val cls = Class.forName("com.lzl.musemulti.ui.Acc${slot}Activity")
        Toast.makeText(this, L.t("指挥官进度 ${idx + 1}/$total：下一段发给「${next.optString("name")}」", "Commander ${idx + 1}/$total: next part goes to \"${next.optString("name")}\""), Toast.LENGTH_SHORT).show()
        startActivity(Intent(this, cls)
            .putExtra(EXTRA_ACCOUNT_ID, next.optString("id"))
            .putExtra(EXTRA_COMMANDER_COMMAND, next.optString("prompt"))
            .putExtra(EXTRA_COMMANDER_QUEUE_JSON, rest.toString())
            .putExtra(EXTRA_COMMANDER_INDEX, idx + 1)
            .putExtra(EXTRA_COMMANDER_TOTAL, total)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS))
    }

    private fun saveLastUrl(url: String?) {
        // 只记 muse.ai 的路径（不存 query，避免把验证码/令牌类参数落盘）。
        val uri = url?.let { Uri.parse(it) } ?: return
        if (uri.scheme != "https") return
        val host = uri.host?.lowercase(java.util.Locale.ROOT) ?: return
        // 备用地址只保留 Muse 主域/子域（第三方登录页不落盘冷启动重开），
        // 读写核对账号 ID，槽位复用不串到旧账号页面。
        if (host != "muse.ai" && !host.endsWith(".muse.ai")) return
        // 登录流程页（auth.*）不作冷启动目标：它带 origin 等参数，
        // 剥掉参数重开必然报错/掉流程。冷启动回主站，由主站重新发起登录跳转。
        if (host.startsWith("auth.")) return
        // 用 encodedPath：uri.path 会把 %3F/%23 解码成 ?/#，
        // 可能把路径里编码的参数变成 query 落盘。
        val clean = "https://$host${uri.encodedPath ?: "/"}"
        val id = current?.id ?: return
        com.lzl.musemulti.data.AccountState.saveLastUrl(this, slot, id, clean)
    }

    private fun lastUrl(): String? =
        current?.id?.let { com.lzl.musemulti.data.AccountState.lastUrl(this, slot, it) }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::webView.isInitialized) {
            webView.saveState(outState)
            // 完整当前地址只进系统 Bundle（不落盘）：进程被回收后
            // 历史栈恢复失败时也能回到登录流程那一页（含参数）。
            webView.url?.let { outState.putString(KEY_CURRENT_URL, it) }
        }
        popupView?.url?.let { outState.putString(KEY_POPUP_URL, it) }
    }

    /**
     * 关闭当前弹窗；传入期望实例时只关该实例（GPT 审查 03）：
     * 旧窗口迟到的 onDismiss/onCloseWindow 发现当前已是新窗口就直接返回，
     * 不会把新登录窗口一起关掉。先清字段再 dismiss，防回调重入。
     */
    private fun closePopup(
        expectedDialog: AlertDialog? = null,
        expectedView: WebView? = null
    ) {
        if (expectedDialog != null && popupDialog !== expectedDialog) return
        if (expectedView != null && popupView !== expectedView) return
        val popup = popupView ?: run { popupDialog = null; return }
        popupView = null
        val dialog = popupDialog
        popupDialog = null
        (popup.parent as? android.view.ViewGroup)?.removeView(popup)
        if (dialog?.isShowing == true) dialog.dismiss()
        popup.destroy()
    }

    override fun onDestroy() {
        // 真正退出（返回主界面/删除当前账号）才停保活；切号时本页不 finish，
        // 旧进程继续保活。配置变更重建 isFinishing=false，不误停。
        if (isFinishing) KeepAliveService.stop(this, slot)
        closePopup()
        if (::webView.isInitialized) {
            (webView.parent as? android.view.ViewGroup)?.removeView(webView)
            webView.destroy()
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_ACCOUNT_ID = "account_id"
        const val EXTRA_COMMANDER_COMMAND = "commander_command"
        const val EXTRA_COMMANDER_QUEUE = "commander_queue"
        const val EXTRA_COMMANDER_QUEUE_JSON = "commander_queue_json"
        const val EXTRA_COMMANDER_INDEX = "commander_index"
        const val EXTRA_COMMANDER_TOTAL = "commander_total"
        const val EXTRA_CLEAR_CACHE = "clear_cache"
        private const val KEY_CURRENT_URL = "state_current_url"
        private const val KEY_POPUP_URL = "state_popup_url"
    }
}
