package com.lzl.musemulti.ui

import android.content.Intent
import android.os.Bundle
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.text.Editable
import android.text.TextWatcher
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.lzl.musemulti.CrashLog
import com.lzl.musemulti.R
import com.lzl.musemulti.data.Account
import com.lzl.musemulti.data.AccountRepository

/**
 * 主进程界面：账号选择列表。主进程从不创建 WebView，
 * 避免产生未隔离的默认 Profile。点账号进入其独立进程界面。
 */
class MainActivity : AppCompatActivity() {

    private lateinit var repository: AccountRepository
    private lateinit var listView: ListView
    private lateinit var emptyView: View
    private var accounts: List<Account> = emptyList()
    private var accountsLoaded: Boolean = false
    private var loadError: String? = null
    private var displayed: List<Account> = emptyList()
    private var searchQuery: String = ""
    private var pendingExport: ByteArray? = null
    private val exportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val bytes = pendingExport; pendingExport = null
        if (uri != null && bytes != null) {
            runCatching { contentResolver.openOutputStream(uri)?.use { it.write(bytes) } }
                .onSuccess { Toast.makeText(this, L.t("加密备份已导出", "Encrypted backup exported"), Toast.LENGTH_LONG).show() }
                .onFailure { Toast.makeText(this, L.t("导出失败", "Export failed"), Toast.LENGTH_LONG).show() }
        }
    }
    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val bytes = runCatching { contentResolver.openInputStream(uri)?.readBytes() }.getOrNull()
            if (bytes == null) Toast.makeText(this, L.t("读取备份失败", "Failed to read backup"), Toast.LENGTH_LONG).show()
            else showBackupPassword(importBytes = bytes)
        }
    }

    private fun showBackupPassword(importBytes: ByteArray? = null) {
        val input = Dialogs.glassInput(this, L.t("备份密码", "Backup password"))
        AppleDialog.show(this,
            title = if (importBytes == null) L.t("加密备份", "Encrypted backup") else L.t("导入备份", "Import backup"),
            message = if (importBytes == null)
                L.t("备份含账号名称/备注/额度/代理和看板，不含登录态。\n设个密码，忘了找不回来。", "Backup includes account names/notes/quota/proxies and the board, not logins.\nSet a password — it cannot be recovered.")
            else L.t("输入导出时设的密码。同名账号跳过，新账号需自己重新登录。", "Enter the password set at export. Same-name accounts are skipped; new accounts need to sign in again."),
            content = input,
            buttons = listOf(AppleDialog.Button(L.t("取消", "Cancel")), AppleDialog.Button(L.t("确定", "OK"), bold = true) {
                val pw = input.text.toString()
                if (pw.length < 4) { Toast.makeText(this, L.t("密码至少4位", "Password needs at least 4 characters"), Toast.LENGTH_SHORT).show(); return@Button }
                if (importBytes == null) {
                    pendingExport = Features.encrypt(
                        Features.exportPlaintext(this, accounts), pw)
                    exportLauncher.launch("muse-multi-backup.mmbak")
                } else {
                    runCatching {
                        val n = Features.importPlaintext(this, repository,
                            Features.decrypt(importBytes, pw))
                        Toast.makeText(this, L.t("导入完成，新建 $n 个账号", "Import done, $n new accounts created"), Toast.LENGTH_LONG).show()
                        onResume()
                    }.onFailure { Toast.makeText(this, L.t("密码不对或文件损坏", "Wrong password or corrupted file"), Toast.LENGTH_LONG).show() }
                }
            }))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repository = AccountRepository(this)
        // fix11：桌面图标启动直接进上次使用的账号，不先停账号列表页。
        // 先读账号再决定是否直达，避免列表页闪现；无账号/读取异常/有崩溃日志时才显示列表页。
        reloadAccounts()
        if (maybeAutoOpenAccount(intent)) {
            finish()
            return
        }
        setContentView(R.layout.activity_main)
        applyTexts()
        findViewById<EditText>(R.id.search_input).apply {
            background = AppleDialog.glassBackground(this@MainActivity, 24, alpha = 0xB3)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(c: CharSequence?, a: Int, b: Int, n: Int) {}
                override fun onTextChanged(c: CharSequence?, a: Int, b: Int, n: Int) {
                    searchQuery = c?.toString()?.trim().orEmpty(); refreshList()
                }
                override fun afterTextChanged(e: Editable?) {}
            })
        }
        listView = findViewById(R.id.account_list)
        emptyView = findViewById(R.id.empty_view)
        val density = resources.displayMetrics.density
        findViewById<View>(R.id.btn_add).apply {
            // 玻璃按钮：同色半透明底+高光/阴影渐变+大圆角+微磨砂（LiquidGlassDrawable）
            background = AppleDialog.glassBackground(this@MainActivity, 28,
                alpha = 0xD9, tint = 0xFF2E6BFF.toInt())
            // 彻底扣干净：outline 按胶囊圆角裁，阴影和水波都不能露方角
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, 28f * density)
                }
            }
            clipToOutline = true
            // 纯胶囊无黑边：彻底去掉 elevation 阴影（黑边就是它投的）
            elevation = 0f; translationZ = 0f
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                outlineAmbientShadowColor = Color.TRANSPARENT
                outlineSpotShadowColor = Color.TRANSPARENT
            }
            GlassUi.pressScale(this); GlassUi.popIn(this, 140); setOnClickListener { showAddDialog() }
        }
        listView.setOnItemClickListener { _, _, position, _ -> displayed.getOrNull(position)?.let { openAccount(it) } }
        listView.setOnItemLongClickListener { _, _, position, _ ->
            displayed.getOrNull(position)?.let { showAccountMenu(it) }; true
        }
        // 指引/语言切换前先把账号读进来，避免底下列表还是初始空状态
        reloadAccounts()
        showDeleteResult(intent)
        showCrashLogIfAny()
    }

    private var crashDialogShowing = false

    /** fix2 诊断：上次崩溃（含账号子进程）堆栈落盘后，在主界面弹窗显示全文，可复制，关闭后删除。 */
    private fun showCrashLogIfAny() {
        if (crashDialogShowing || isFinishing || isDestroyed) return
        val text = CrashLog.read(this) ?: return
        crashDialogShowing = true
        val density = resources.displayMetrics.density
        val textView = TextView(this).apply {
            this.text = text
            setTextIsSelectable(true)
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setPadding((16 * density).toInt(), (12 * density).toInt(), (16 * density).toInt(), (12 * density).toInt())
        }
        val scroll = android.widget.ScrollView(this).apply {
            addView(textView)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (420 * density).toInt())
        }
        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle(L.t("上次崩溃日志（请复制发给小二）", "Last crash log (copy and send)"))
            .setView(scroll)
            .setNeutralButton(L.t("复制全文", "Copy all"), null)
            .setPositiveButton(L.t("关闭", "Close"), null)
            .setCancelable(false)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                val clipboard = getSystemService(android.content.ClipboardManager::class.java)
                clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("crash-log", text))
                Toast.makeText(this, L.t("崩溃日志已复制", "Crash log copied"), Toast.LENGTH_SHORT).show()
            }
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                CrashLog.clear(this)
                crashDialogShowing = false
                dialog.dismiss()
            }
        }
        dialog.setOnDismissListener { crashDialogShowing = false }
        dialog.show()
    }

    /** 主界面全部文案按当前语言赋值。 */
    private fun applyTexts() {
        findViewById<TextView>(R.id.main_title).text = L.t("账号", "Accounts")
        findViewById<TextView>(R.id.main_subtitle).text =
            L.t("点名字切换 · 登录态只存本机", "Tap a name to switch · Logins stay on device")
        findViewById<TextView>(R.id.empty_title).text = L.t("还没有账号", "No accounts yet")
        findViewById<TextView>(R.id.empty_desc).text =
            L.t("点下面「添加账号」，起个名字后登录", "Tap \"Add account\" below, name it and sign in")
        findViewById<TextView>(R.id.btn_add).text = L.t("＋ 添加账号", "＋ Add account")
        findViewById<EditText>(R.id.search_input).hint = L.t("🔍 搜索账号", "🔍 Search accounts")
    }

    /** 引导里刚选完语言就立刻刷新底下主界面，不等重进 App（旧版选中文后主界面还残留英文）。 */
    fun onLanguageChanged() {
        applyTexts()
        // 重新读索引再刷列表，绝不拿初始空列表把已有账号刷没
        if (::repository.isInitialized) reloadAccounts()
    }

    /** 读账号索引：异常时保留上次列表并显示错误态，绝不置空装成「还没有账号」。 */
    private fun reloadAccounts() {
        when (val listed = repository.listResult()) {
            is AccountRepository.ListResult.Ok -> {
                accounts = listed.accounts; accountsLoaded = true; loadError = null
            }
            is AccountRepository.ListResult.Error -> {
                loadError = listed.message
                Toast.makeText(this, listed.message, Toast.LENGTH_LONG).show()
            }
        }
        refreshList()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // 开屏强制引导期间返回键无效，必须走完点「完成」。
        @Suppress("DEPRECATION") super.onBackPressed()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // fix11：主界面已存在时再点桌面图标，同样直达上次账号。
        // 从账号页返回/删除结果等内部跳转不是 ACTION_MAIN，不会触发直达，避免回退循环。
        reloadAccounts()
        if (maybeAutoOpenAccount(intent)) {
            finish()
            return
        }
        // singleTask 主界面已存在时删除结果走这里，不处理就看不到失败原因。
        showDeleteResult(intent)
    }

    /**
     * fix11 直达：仅桌面图标启动（ACTION_MAIN）时，打开最近使用过的账号；
     * 从未使用过（lastUsedAt 全为 0）则打开列表第一个账号。
     * 无账号（显示添加引导）、账号读取异常、待展示崩溃日志或删除结果时不直达。
     * 账号列表与添加账号仍在账号页顶部「账号」抽屉里。
     */
    private fun maybeAutoOpenAccount(intent: Intent): Boolean {
        if (intent.action != Intent.ACTION_MAIN) return false
        if (!accountsLoaded || accounts.isEmpty()) return false
        if (intent.hasExtra(EXTRA_DELETED_NAME) || intent.hasExtra(EXTRA_DELETE_FAILED_NAME)) return false
        if (CrashLog.read(this) != null) return false
        val target = accounts.maxByOrNull { it.lastUsedAt }
            ?.takeIf { it.lastUsedAt > 0 } ?: accounts.first()
        openAccount(target)
        return true
    }


    private fun showDeleteResult(intent: Intent) {
        // 展示后清掉 extra，进程重建恢复旧 Intent 时不重复弹同一结果。
        intent.getStringExtra(EXTRA_DELETED_NAME)?.let {
            Toast.makeText(this, L.t("已删除账号「$it」及其登录态", "Deleted account \"$it\" and its login"), Toast.LENGTH_LONG).show()
        }
        intent.getStringExtra(EXTRA_DELETE_FAILED_NAME)?.let {
            Toast.makeText(
                this,
                L.t("账号「$it」数据未清理干净，已保留该账号防串号，请重试删除", "Data for \"$it\" was not fully cleared; account kept to prevent mix-ups. Please retry deleting."),
                Toast.LENGTH_LONG
            ).show()
        }
        intent.removeExtra(EXTRA_DELETED_NAME)
        intent.removeExtra(EXTRA_DELETE_FAILED_NAME)
    }

    override fun onResume() {
        super.onResume()
        reloadAccounts()
        // 子进程崩溃后回到已存在的主界面时也能看到日志（onCreate 不会重走）。
        showCrashLogIfAny()
    }

    private fun refreshList() {
        displayed = if (searchQuery.isEmpty()) accounts else accounts.filter {
            it.name.contains(searchQuery, true) || it.note.contains(searchQuery, true)
        }
        if (::listView.isInitialized) {
            listView.adapter = AccountListAdapter(this, displayed, null)
            // 没读完/读出错时不许显示「还没有账号」吓人：错误态单独文案
            val showEmpty = accounts.isEmpty() && (accountsLoaded || loadError != null)
            if (showEmpty && loadError != null) {
                findViewById<TextView>(R.id.empty_title).text =
                    L.t("账号读取异常", "Could not load accounts")
                findViewById<TextView>(R.id.empty_desc).text =
                    (loadError ?: "") + L.t("\n请勿卸载或清除应用数据，账号数据还在本机。", "\nDo not uninstall or clear app data — your account data is still on this device.")
            } else if (showEmpty) {
                applyTexts()
            }
            emptyView.visibility = if (showEmpty) View.VISIBLE else View.GONE
            listView.visibility = if (showEmpty) View.GONE else View.VISIBLE
        }
    }

    private fun openAccount(account: Account) {
        val cls = Class.forName("com.lzl.musemulti.ui.Acc${account.slot}Activity")
        startActivity(Intent(this, cls)
            .putExtra(AccountActivity.EXTRA_ACCOUNT_ID, account.id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS))
    }

    private fun showAccountMenu(account: Account) {
        val options = arrayOf(
            L.t("备注", "Note"),
            if (account.pinned) L.t("取消置顶", "Unpin") else L.t("置顶", "Pin"), L.t("清理缓存", "Clear cache"), L.t("删除账号", "Delete account")
        )
        AppleDialog.show(this,
            title = account.name,
            buttons = options.mapIndexed { which, label ->
                AppleDialog.Button(label, destructive = which == 3) {
                when (which) {
                    0 -> showNoteDialog(account)
                    1 -> {
                        if (repository.update(account.id, pinned = !account.pinned)) onResume()
                        else Toast.makeText(this, L.t("保存失败", "Save failed"), Toast.LENGTH_SHORT).show()
                    }
                    2 -> {
                        val cls = Class.forName("com.lzl.musemulti.ui.Acc${account.slot}Activity")
                        startActivity(Intent(this, cls)
                            .putExtra(AccountActivity.EXTRA_ACCOUNT_ID, account.id)
                            .putExtra(AccountActivity.EXTRA_CLEAR_CACHE, true)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS))
                    }
                    3 -> showDeleteDialog(account)
                }
                }
            } + AppleDialog.Button(L.t("取消", "Cancel")))
    }

    private fun showNoteDialog(account: Account) {
        val input = Dialogs.glassInput(this, L.t("备注（只存本机）", "Note (stored on device only)")).apply {
            setText(account.note)
        }
        AppleDialog.show(this,
            title = L.t("备注「${account.name}」", "Note \"${account.name}\""),
            content = input,
            buttons = listOf(
                AppleDialog.Button(L.t("取消", "Cancel")),
                AppleDialog.Button(L.t("保存", "Save"), bold = true) {
                    if (repository.update(account.id, note = input.text.toString().trim())) onResume()
                    else Toast.makeText(this, L.t("保存失败", "Save failed"), Toast.LENGTH_SHORT).show()
                }
            ))
    }

    private fun showAddDialog() = Dialogs.showAdd(this, repository) { openAccount(it) }

    private fun showDeleteDialog(account: Account) {
        Dialogs.showDelete(this, account) {
            val cls = Class.forName("com.lzl.musemulti.ui.Clear${account.slot}Activity")
            startActivity(Intent(this, cls)
                .putExtra(AccountActivity.EXTRA_ACCOUNT_ID, account.id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        }
    }

    companion object {
        const val EXTRA_DELETED_NAME = "deleted_name"
        const val EXTRA_DELETE_FAILED_NAME = "delete_failed_name"
    }
}
