package com.lzl.musemulti.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.lzl.musemulti.data.Account
import org.json.JSONArray
import org.json.JSONObject

/**
 * 指挥官 · 分段派活：贴多段提示词，每段选一个账号，
 * 点开始后依次打开每个账号自动填入发送，进度以提示显示。
 * 默认关闭；首次打开红字警告，确认后才启用，可随时关闭。
 */
object Commander {
    private const val PREFS = "commander"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_WARNED = "warned"
    private var overlay: View? = null

    fun enabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)

    private fun setEnabled(context: Context, value: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ENABLED, value).putBoolean(KEY_WARNED, true).apply()
    }

    fun closePage(): Boolean {
        val o = overlay ?: return false
        overlay = null
        (o.parent as? ViewGroup)?.removeView(o)
        return true
    }

    fun show(activity: Activity, accounts: List<Account>) {
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_WARNED, false) || !enabled(activity)) {
            AppleDialog.show(activity,
                title = L.t("指挥官模式", "Commander mode"),
                message = L.t("⚠️ 风险提示\n\n指挥官会自动化操作网页：依次打开所选账号，自动填入提示词并发送。\n\n自动化操作可能触发平台风控，导致账号被限制甚至封号。后果自负。\n\n默认关闭，确认后才启用，之后可随时关闭。", "⚠️ Risk warning\n\nCommander automates the web page: it opens each selected account, fills in your prompt and sends it.\n\nAutomation may trigger platform risk controls and get accounts restricted or banned. Use at your own risk.\n\nOff by default; only enabled after you confirm, and can be turned off anytime."),
                messageColor = Color.RED,
                buttons = listOf(
                    AppleDialog.Button(L.t("取消", "Cancel")),
                    AppleDialog.Button(L.t("我知道了，启用", "Got it, enable"), bold = true) {
                        setEnabled(activity, true); showPage(activity, accounts)
                    }))
        } else showPage(activity, accounts)
    }

    private class Segment(val input: EditText, var account: Account, val card: View)

    private fun showPage(activity: Activity, accounts: List<Account>) {
        if (accounts.isEmpty()) {
            Toast.makeText(activity, L.t("先添加账号", "Add an account first"), Toast.LENGTH_SHORT).show(); return
        }
        closePage()
        val d = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val dark = AppleDialog.isDark(activity)
        val root = activity.findViewById<ViewGroup>(android.R.id.content)
        val segments = mutableListOf<Segment>()

        val ov = FrameLayout(activity).apply { isClickable = true }
        overlay = ov
        ov.addView(View(activity).apply { setBackgroundColor(0x8C000000.toInt()) },
            FrameLayout.LayoutParams(-1, -1))
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL; isClickable = true
            setPadding(dp(20), dp(52), dp(20), dp(20))
            background = AppleDialog.glassBackground(activity, 28, alpha = 0xE6,
                radii = floatArrayOf(dp(28).toFloat(),dp(28).toFloat(), dp(28).toFloat(),dp(28).toFloat(), 0f,0f, 0f,0f))
        }
        // 头部：返回圆钮 + 标题
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(activity).apply {
            text = "‹"; textSize = 26f; gravity = Gravity.CENTER
            setTextColor(AppleDialog.titleColor(activity))
            background = AppleDialog.glassBackground(activity, 22, alpha = 0xB3)
            GlassUi.pressScale(this)
            setOnClickListener { closePage() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        val titles = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(TextView(activity).apply {
            text = L.t("指挥官", "Commander"); textSize = 24f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(AppleDialog.titleColor(activity))
        })
        titles.addView(TextView(activity).apply {
            text = L.t("不用一个个切号粘贴了", "No more switching accounts to paste one by one"); textSize = 13f
            setTextColor(AppleDialog.bodyColor(activity))
        })
        header.addView(titles, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12) })
        panel.addView(header)

        // 三步说明
        val steps = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        val stepViews = mutableListOf<TextView>()
        listOf(L.t("① 每段贴提示词", "① Paste a prompt per part"), L.t("② 选发给哪个号", "② Pick which account gets it"), L.t("③ 点开始自动发", "③ Tap Start to auto-send")).forEach { s ->
            steps.addView(TextView(activity).apply {
                text = s; textSize = 12f; gravity = Gravity.CENTER
                setTextColor(AppleDialog.bodyColor(activity))
                setPadding(dp(6), dp(8), dp(6), dp(8))
                background = AppleDialog.glassBackground(activity, 14, alpha = 0x99)
            }.also { stepViews += it }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
        }
        panel.addView(steps, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })

        var broadcastMode = false
        val modeRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = AppleDialog.glassBackground(activity, 20, alpha = 0x99)
        }
        val modeSegBtn = TextView(activity)
        val modeBcBtn = TextView(activity)
        panel.addView(modeRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })

        val scroll = ScrollView(activity)
        val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val segBody = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val bcBody = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        body.addView(segBody); body.addView(bcBody)
        scroll.addView(body)
        panel.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(14) })

        val status = TextView(activity).apply {
            textSize = 13f; gravity = Gravity.CENTER
            setTextColor(AppleDialog.bodyColor(activity))
        }
        val bcInputRef = arrayOfNulls<EditText>(1)
        val bcSelected = accounts.map { it.id }.toMutableSet()
        fun refreshStatus() {
            if (broadcastMode) {
                val filled = if (bcInputRef[0]?.text?.toString()?.isNotBlank() == true) 1 else 0
                status.text = L.t("一段提示词发给选中的 ${bcSelected.size} 个号（已填 $filled）· 依次打开发送，进度会提示", "One prompt to ${bcSelected.size} selected accounts ($filled filled) · sent one by one with progress updates")
            } else {
                val filled = segments.count { it.input.text.toString().isNotBlank() }
                status.text = L.t("共 ${segments.size} 段，已填 $filled 段 · 发送时依次打开每个号，进度会提示", "${segments.size} parts, $filled filled · each account opens in turn, with progress updates")
            }
        }

        fun addSegment(prefill: String = "") {
            val idx = segments.size
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(14))
                background = AppleDialog.glassBackground(activity, 22, alpha = 0xB3)
            }
            val top = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            }
            val label = TextView(activity).apply {
                text = L.t("第 ${idx + 1} 段", "Part ${idx + 1}"); textSize = 16f; typeface = Typeface.DEFAULT_BOLD
                setTextColor(AppleDialog.titleColor(activity))
            }
            top.addView(label, LinearLayout.LayoutParams(0, -2, 1f))
            top.addView(TextView(activity).apply {
                text = L.t("删除", "Delete"); textSize = 13f; setTextColor(0xFFFF3B30.toInt())
                setPadding(dp(10), dp(6), dp(10), dp(6)); GlassUi.pressScale(this)
                setOnClickListener {
                    if (segments.size <= 1) { Toast.makeText(activity, L.t("至少留一段", "Keep at least one part"), Toast.LENGTH_SHORT).show(); return@setOnClickListener }
                    segments.removeAll { it.card === card }
                    segBody.removeView(card)
                    segments.forEachIndexed { i, s ->
                        ((s.card as LinearLayout).getChildAt(0) as LinearLayout)
                            .getChildAt(0).let { (it as TextView).text = L.t("第 ${i + 1} 段", "Part ${i + 1}") }
                    }
                    refreshStatus()
                }
            })
            card.addView(top)
            val input = Dialogs.glassInput(activity, L.t("把这一段的提示词贴进来", "Paste the prompt for this part"), multi = true).apply {
                minLines = 3; textSize = 15f; setText(prefill)
                addTextChangedListener(object : android.text.TextWatcher {
                    override fun afterTextChanged(s: android.text.Editable?) = refreshStatus()
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                })
            }
            card.addView(input, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
            card.addView(TextView(activity).apply {
                text = L.t("发给哪个号：", "Send to:"); textSize = 12.5f
                setTextColor(AppleDialog.bodyColor(activity))
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12); bottomMargin = dp(8) })
            val chipsRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            val segRef = arrayOfNulls<Segment>(1)
            fun renderChips() {
                chipsRow.removeAllViews()
                accounts.forEach { acc ->
                    val selected = segRef[0]?.account?.id == acc.id
                    chipsRow.addView(TextView(activity).apply {
                        text = (if (selected) "✓ " else "") + acc.name
                        textSize = 14f; gravity = Gravity.CENTER
                        typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                        setTextColor(if (selected) Color.WHITE else AppleDialog.titleColor(activity))
                        setPadding(dp(16), dp(9), dp(16), dp(9))
                        background = if (selected) GradientDrawable().apply {
                            cornerRadius = dp(18).toFloat()
                            colors = intArrayOf(0xFF0A84FF.toInt(), 0xFF5E5CE6.toInt())
                            orientation = GradientDrawable.Orientation.LEFT_RIGHT
                        } else AppleDialog.glassBackground(activity, 18, alpha = 0x99)
                        GlassUi.pressScale(this)
                        setOnClickListener { segRef[0]?.account = acc; renderChips() }
                    }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
                }
            }
            val seg = Segment(input, accounts[idx % accounts.size], card)
            segRef[0] = seg; segments += seg
            renderChips()
            card.addView(HorizontalScrollView(activity).apply {
                isHorizontalScrollBarEnabled = false; addView(chipsRow)
            })
            segBody.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
            card.alpha = 0f; card.translationY = dp(18).toFloat()
            card.animate().alpha(1f).translationY(0f).setDuration(380)
                .setInterpolator(OvershootInterpolator(1.3f)).start()
            refreshStatus()
        }
        repeat(minOf(3, accounts.size.coerceAtLeast(1))) { addSegment() }

        // 一段群发：一张卡，一段提示词 + 多选账号
        val bcCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = AppleDialog.glassBackground(activity, 22, alpha = 0xB3)
        }
        bcCard.addView(TextView(activity).apply {
            text = L.t("同一段提示词，发给所有选中的号", "Same prompt, sent to all selected accounts"); textSize = 16f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(AppleDialog.titleColor(activity))
        })
        val bcInput = Dialogs.glassInput(activity, L.t("把提示词贴进来", "Paste your prompt"), multi = true).apply {
            minLines = 4; textSize = 15f
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(s: android.text.Editable?) = refreshStatus()
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        bcInputRef[0] = bcInput
        bcCard.addView(bcInput, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        bcCard.addView(TextView(activity).apply {
            text = L.t("发给哪些号（可多选）：", "Send to (multi-select):"); textSize = 12.5f
            setTextColor(AppleDialog.bodyColor(activity))
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12); bottomMargin = dp(8) })
        val bcChips = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        fun renderBcChips() {
            bcChips.removeAllViews()
            accounts.forEach { acc ->
                val selected = acc.id in bcSelected
                bcChips.addView(TextView(activity).apply {
                    text = (if (selected) "✓ " else "") + acc.name
                    textSize = 14f; gravity = Gravity.CENTER
                    typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    setTextColor(if (selected) Color.WHITE else AppleDialog.titleColor(activity))
                    setPadding(dp(16), dp(9), dp(16), dp(9))
                    background = if (selected) GradientDrawable().apply {
                        cornerRadius = dp(18).toFloat()
                        colors = intArrayOf(0xFF0A84FF.toInt(), 0xFF5E5CE6.toInt())
                        orientation = GradientDrawable.Orientation.LEFT_RIGHT
                    } else AppleDialog.glassBackground(activity, 18, alpha = 0x99)
                    GlassUi.pressScale(this)
                    setOnClickListener {
                        if (selected) bcSelected.remove(acc.id) else bcSelected.add(acc.id)
                        renderBcChips(); refreshStatus()
                    }
                }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
            }
        }
        renderBcChips()
        bcCard.addView(HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false; addView(bcChips)
        })
        bcBody.addView(bcCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })

        val addBtn = TextView(activity).apply {
            text = L.t("＋ 添加一段", "＋ Add a part"); textSize = 15f; typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER; setTextColor(0xFF0A84FF.toInt())
            setPadding(dp(16), dp(13), dp(16), dp(13))
            background = AppleDialog.glassBackground(activity, 20, alpha = 0xB3)
            GlassUi.pressScale(this)
            setOnClickListener { addSegment() }
        }
        panel.addView(addBtn, LinearLayout.LayoutParams(-1, -2))
        fun renderMode() {
            listOf(modeSegBtn to !broadcastMode, modeBcBtn to broadcastMode).forEach { (btn, sel) ->
                btn.apply {
                    textSize = 15f; gravity = Gravity.CENTER
                    typeface = if (sel) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    setTextColor(if (sel) Color.WHITE else AppleDialog.titleColor(activity))
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    background = if (sel) GradientDrawable().apply {
                        cornerRadius = dp(16).toFloat()
                        colors = intArrayOf(0xFF0A84FF.toInt(), 0xFF5E5CE6.toInt())
                        orientation = GradientDrawable.Orientation.LEFT_RIGHT
                    } else null
                }
            }
            segBody.visibility = if (broadcastMode) View.GONE else View.VISIBLE
            bcBody.visibility = if (broadcastMode) View.VISIBLE else View.GONE
            addBtn.visibility = if (broadcastMode) View.GONE else View.VISIBLE
            val labels = if (broadcastMode)
                listOf(L.t("① 贴一段提示词", "① Paste one prompt"), L.t("② 选要发的号", "② Pick accounts"), L.t("③ 点开始群发", "③ Tap Start to broadcast"))
            else listOf(L.t("① 每段贴提示词", "① Paste a prompt per part"), L.t("② 选发给哪个号", "② Pick which account gets it"), L.t("③ 点开始自动发", "③ Tap Start to auto-send"))
            stepViews.forEachIndexed { i, v -> v.text = labels[i] }
            refreshStatus()
        }
        modeSegBtn.text = L.t("分段派活", "Split tasks"); modeBcBtn.text = L.t("一段群发", "Broadcast")
        GlassUi.pressScale(modeSegBtn); GlassUi.pressScale(modeBcBtn)
        modeSegBtn.setOnClickListener { broadcastMode = false; renderMode() }
        modeBcBtn.setOnClickListener { broadcastMode = true; renderMode() }
        modeRow.addView(modeSegBtn, LinearLayout.LayoutParams(0, -2, 1f))
        modeRow.addView(modeBcBtn, LinearLayout.LayoutParams(0, -2, 1f))
        renderMode()
        panel.addView(status, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

        val startBtn = TextView(activity).apply {
            text = L.t("开始", "Start"); textSize = 17f; typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER; setTextColor(Color.WHITE)
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                colors = intArrayOf(0xFF0A84FF.toInt(), 0xFF5E5CE6.toInt())
                orientation = GradientDrawable.Orientation.LEFT_RIGHT
            }
            GlassUi.pressScale(this)
            setOnClickListener {
                val jobs = mutableListOf<Pair<Account, String>>()
                if (broadcastMode) {
                    val prompt = bcInput.text.toString().trim()
                    if (prompt.isEmpty()) {
                        Toast.makeText(activity, L.t("先贴提示词", "Paste a prompt first"), Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    accounts.filter { it.id in bcSelected }.forEach { jobs += it to prompt }
                    if (jobs.isEmpty()) {
                        Toast.makeText(activity, L.t("至少选一个号", "Select at least one account"), Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    closePage(); launchChain(activity, jobs)
                    return@setOnClickListener
                }
                // 一段里用 --- 分隔可自动拆成多段
                segments.forEach { seg ->
                    seg.input.text.toString().split(Regex("""(?m)^\s*---\s*$"""))
                        .map { it.trim() }.filter { it.isNotEmpty() }
                        .forEach { jobs += seg.account to it }
                }
                if (jobs.isEmpty()) {
                    Toast.makeText(activity, L.t("先贴至少一段提示词", "Paste at least one prompt"), Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                closePage(); launchChain(activity, jobs)
            }
        }
        panel.addView(startBtn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        panel.addView(TextView(activity).apply {
            text = L.t("关闭指挥官模式", "Turn off Commander mode"); textSize = 13f; gravity = Gravity.CENTER
            setTextColor(0xFFFF3B30.toInt()); setPadding(dp(10), dp(12), dp(10), dp(4))
            GlassUi.pressScale(this)
            setOnClickListener {
                setEnabled(activity, false); closePage()
                Toast.makeText(activity, L.t("指挥官模式已关闭", "Commander mode off"), Toast.LENGTH_SHORT).show()
            }
        })

        ov.addView(panel, FrameLayout.LayoutParams(-1, -1))
        root.addView(ov, ViewGroup.LayoutParams(-1, -1))
        panel.translationY = dp(60).toFloat(); panel.alpha = 0f
        panel.animate().translationY(0f).alpha(1f).setDuration(460)
            .setInterpolator(OvershootInterpolator(1.05f)).start()
    }

    private fun launchChain(activity: Activity, jobs: List<Pair<Account, String>>) {
        val queue = JSONArray()
        jobs.drop(1).forEach { (acc, prompt) ->
            queue.put(JSONObject().put("slot", acc.slot).put("id", acc.id)
                .put("name", acc.name).put("prompt", prompt))
        }
        val (first, prompt) = jobs.first()
        val cls = Class.forName("com.lzl.musemulti.ui.Acc${first.slot}Activity")
        activity.startActivity(Intent(activity, cls)
            .putExtra(AccountActivity.EXTRA_ACCOUNT_ID, first.id)
            .putExtra(AccountActivity.EXTRA_COMMANDER_COMMAND, prompt)
            .putExtra(AccountActivity.EXTRA_COMMANDER_QUEUE_JSON, queue.toString())
            .putExtra(AccountActivity.EXTRA_COMMANDER_INDEX, 1)
            .putExtra(AccountActivity.EXTRA_COMMANDER_TOTAL, jobs.size)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS))
        Toast.makeText(activity, L.t("指挥官：共 ${jobs.size} 段，第 1 段发给「${first.name}」", "Commander: ${jobs.size} parts, part 1 goes to \"${first.name}\""), Toast.LENGTH_LONG).show()
    }
}
