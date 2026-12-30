package com.lzl.musemulti.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.content.ContextCompat
import com.lzl.musemulti.R
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * 底部导航「磨砂透镜」动效（动效 04）：横拖一颗磨砂玻璃透镜，
 * 透镜下的图标被放大（镜内以放大比例重绘并裁剪到透镜内），
 * 松手后透镜以弹簧动画吸附到最近入口并触发动作；点按同样触发。
 *
 * 动效灵感与参数源自开源动效库 xiaxia-motion-library（MIT 许可），
 * 原实现为网页 JS + Canvas，无法直接引入安卓，此为照其动画参数
 * （透镜跟随、图标放大曲线、松手吸附）的原生重写。
 * 版权说明见工程根目录 THIRD_PARTY_NOTICES.md。
 */
class FrostedLensNavView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    data class Item(val glyph: String, val label: String)

    var items: List<Item> = emptyList()
        set(value) {
            field = value
            selectedIndex = selectedIndex.coerceIn(0, max(0, value.size - 1))
            lensCenterX = -1f // 布局后按选中项定位
            requestLayout(); invalidate()
        }

    /** 松手吸附完成（或点按）后回调入口下标。 */
    var onItemSelected: ((Int) -> Unit)? = null

    var selectedIndex: Int = 0
        private set

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    // 透镜几何：胶囊形，宽约一个入口的 0.92 倍，高为栏高减内边距。
    private var lensCenterX = -1f
    private var dragging = false
    private var downX = 0f
    private var downTime = 0L
    private var lastHapticIndex = -1
    private var springAnimator: ValueAnimator? = null
    // 多点触控（GPT 审查 05）：只跟踪按下时的活动指针；
    // 第二指加入或活动指针先抬起，本轮手势直接取消，绝不把
    // 另一根手指的坐标当成本次选择（曾可能误触发刷新）。
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var gestureCancelled = false
    // 动画代次：被新触摸/新动画取代的旧动画结束回调不得再派发选择。
    private var animatorToken = 0

    private val barRect = RectF()
    private val lensRect = RectF()
    private val lensPath = Path()

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val barStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = dp(1f)
    }
    private val lensPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val lensStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = dp(1f)
    }
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }

    // 颜色可刷新：Manifest 用 configChanges 处理深色切换、Activity 不重建，
    // 构造时缓存的颜色会过期，必须在配置变化时重新取色。
    private var primary = 0
    private var onSurface = 0
    private var muted = 0
    private var glassTop = 0
    private var glassBottom = 0
    private var glassStroke = 0
    private var isDark = false

    init { refreshColors() }

    private fun refreshColors() {
        primary = ContextCompat.getColor(context, R.color.primary)
        onSurface = ContextCompat.getColor(context, R.color.on_surface)
        muted = ContextCompat.getColor(context, R.color.muted)
        glassTop = ContextCompat.getColor(context, R.color.glass_fill_top)
        glassBottom = ContextCompat.getColor(context, R.color.glass_fill_bottom)
        glassStroke = ContextCompat.getColor(context, R.color.glass_stroke)
        isDark = (resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshColors(); invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (items.isEmpty() || w <= 0) return
        // 旋转/分屏改宽（GPT 审查 06）：吸附动画按归一化位置插值，
        // 每帧按当前宽度换算，不会把旧像素坐标写回；拖动中按比例缩放
        // 当前位置；静止时按新宽度回选中项中心。
        when {
            springAnimator?.isRunning == true -> Unit // 归一化动画自动适配新宽度
            dragging && oldw > 0 && lensCenterX >= 0f ->
                lensCenterX = (lensCenterX / oldw * w)
                    .coerceIn(w.toFloat() / items.size * 0.5f,
                        w.toFloat() / items.size * (items.size - 0.5f))
            !dragging ->
                lensCenterX = w.toFloat() / items.size * (selectedIndex + 0.5f)
        }
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, dp(76f).toInt())
    }

    private fun itemWidth(): Float =
        if (items.isEmpty()) width.toFloat() else width.toFloat() / items.size

    private fun centerOf(index: Int): Float = itemWidth() * (index + 0.5f)

    private fun nearestIndex(x: Float): Int =
        (x / itemWidth()).toInt().coerceIn(0, max(0, items.size - 1))

    /** 图标放大曲线：距透镜中心越近放大越多（高斯衰减，峰值约 1.45 倍）。 */
    private fun magnification(itemCenterX: Float): Float {
        val d = abs(itemCenterX - lensCenterX) / max(1f, itemWidth())
        return 1f + 0.45f * exp(-d * d * 2.2f).toFloat()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (items.isEmpty()) return
        if (lensCenterX < 0f) lensCenterX = centerOf(selectedIndex)

        val pad = dp(6f)
        barRect.set(pad, pad, width - pad, height - pad)
        val barRadius = barRect.height() / 2f

        // 栏体：液态玻璃渐变 + 描边（与现有工具栏同一套语义色）。
        barPaint.shader = LinearGradient(
            0f, barRect.top, 0f, barRect.bottom, glassTop, glassBottom, Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(barRect, barRadius, barRadius, barPaint)
        barStrokePaint.color = glassStroke
        canvas.drawRoundRect(barRect, barRadius, barRadius, barStrokePaint)

        // 底层图标（未放大，透镜外可见）。
        items.forEachIndexed { i, item -> drawItem(canvas, i, item, magnified = false) }

        // 磨砂透镜：半透明填充 + 顶部镜面高光 + 描边，镜内放大重绘图标。
        val lensW = min(itemWidth() * 0.92f, dp(96f))
        val lensH = barRect.height() - dp(8f)
        lensRect.set(
            lensCenterX - lensW / 2f, barRect.centerY() - lensH / 2f,
            lensCenterX + lensW / 2f, barRect.centerY() + lensH / 2f
        )
        val lensRadius = lensH / 2f
        lensPath.reset()
        lensPath.addRoundRect(lensRect, lensRadius, lensRadius, Path.Direction.CW)

        // 透镜投影（轻微浮起感）。
        lensPaint.shader = null
        lensPaint.color = if (isDark) 0x40000000 else 0x1A000000
        canvas.save()
        canvas.translate(0f, dp(2f))
        canvas.drawPath(lensPath, lensPaint)
        canvas.restore()

        lensPaint.shader = LinearGradient(
            0f, lensRect.top, 0f, lensRect.bottom,
            (if (isDark) 0x59FFFFFF else 0xB3FFFFFF).toInt(),
            (if (isDark) 0x1AFFFFFF else 0x40FFFFFF).toInt(),
            Shader.TileMode.CLAMP
        )
        canvas.drawPath(lensPath, lensPaint)

        // 镜内放大：裁剪到透镜，把每个图标按放大倍率绕透镜中心重绘，
        // 形成「透镜下图标变大」的真实放大镜效果。
        canvas.save()
        canvas.clipPath(lensPath)
        items.forEachIndexed { i, item -> drawItem(canvas, i, item, magnified = true) }
        canvas.restore()

        lensStrokePaint.color = (if (isDark) 0x66FFFFFF else 0x99FFFFFF).toInt()
        canvas.drawPath(lensPath, lensStrokePaint)

        // 顶部镜面高光线。
        highlightPaint.shader = LinearGradient(
            lensRect.left + lensW * 0.18f, 0f, lensRect.right - lensW * 0.18f, 0f,
            intArrayOf(Color.TRANSPARENT, 0xCCFFFFFF.toInt(), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(
            lensRect.left + lensW * 0.18f, lensRect.top + dp(1.5f),
            lensRect.right - lensW * 0.18f, lensRect.top + dp(2.5f),
            dp(1f), dp(1f), highlightPaint
        )
    }

    private fun drawItem(canvas: Canvas, index: Int, item: Item, magnified: Boolean) {
        val cx = centerOf(index)
        val mag = if (magnified) magnification(cx) else 1f
        // 放大时图标位置向透镜中心靠拢（折射感），倍率越大靠拢越多。
        val drawX = if (magnified) cx + (lensCenterX - cx) * 0.12f * (mag - 1f) / 0.45f else cx
        val nearLens = abs(cx - lensCenterX) < itemWidth() * 0.55f
        val color = when {
            magnified && nearLens -> primary
            index == selectedIndex && !dragging -> primary
            else -> if (magnified) onSurface else muted
        }
        // 图标与文字上下分行排布（fix4）：图标中心上移、文字基线下移，
        // 放大时文字只轻微放大，避免选中态图标压住文字。
        val iconSize = dp(19f) * mag
        val labelSize = dp(11f) * (1f + (mag - 1f) * 0.25f)
        val centerY = height / 2f

        iconPaint.color = color
        iconPaint.textSize = iconSize
        iconPaint.isFakeBoldText = magnified && nearLens
        val iconBaseline = centerY - dp(11f) -
            (iconPaint.fontMetrics.ascent + iconPaint.fontMetrics.descent) / 2f
        canvas.drawText(item.glyph, drawX, iconBaseline, iconPaint)

        labelPaint.color = color
        labelPaint.textSize = labelSize
        labelPaint.isFakeBoldText = magnified && nearLens
        canvas.drawText(item.label, drawX, centerY + dp(20f), labelPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (items.isEmpty()) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                springAnimator?.cancel()
                dragging = true
                gestureCancelled = false
                activePointerId = event.getPointerId(0)
                downX = event.x
                downTime = event.eventTime
                lastHapticIndex = nearestIndex(event.x)
                parent?.requestDisallowInterceptTouchEvent(true)
                animateLensTo(event.x.coerceIn(centerOf(0), centerOf(items.size - 1)), 120L)
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                // 第二指加入：取消本轮选择，透镜回原选中项，
                // 等所有手指离开后才接受下一次手势。
                cancelGesture()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging || gestureCancelled) return true
                val index = event.findPointerIndex(activePointerId)
                if (index < 0) return true
                val x = event.getX(index)
                // 取消按下时的跟随动画，否则动画每帧覆盖手指位置、拖动打架。
                springAnimator?.cancel(); springAnimator = null
                lensCenterX = x.coerceIn(centerOf(0), centerOf(items.size - 1))
                val idx = nearestIndex(lensCenterX)
                if (idx != lastHapticIndex) {
                    lastHapticIndex = idx
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                // 活动指针先抬起、另一指还按着：同样取消本轮，
                // 不让剩下的手指坐标变成一次选择。
                if (event.getPointerId(event.actionIndex) == activePointerId) {
                    cancelGesture()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                // 手势被系统取消（来电/边缘手势等）绝不触发入口，透镜回原选中项。
                val wasCancelled = gestureCancelled
                dragging = false
                gestureCancelled = false
                activePointerId = MotionEvent.INVALID_POINTER_ID
                if (!wasCancelled) springLensTo(centerOf(selectedIndex)) {}
                return true
            }
            MotionEvent.ACTION_UP -> {
                val index = event.findPointerIndex(activePointerId)
                val upX = if (index >= 0) event.getX(index) else downX
                val cancelled = gestureCancelled
                dragging = false
                gestureCancelled = false
                activePointerId = MotionEvent.INVALID_POINTER_ID
                if (cancelled) return true // 双指取消过的手势不派发选择
                val isTap = abs(upX - downX) < dp(10f) &&
                    event.eventTime - downTime < 300L
                val target = nearestIndex(if (isTap) upX else lensCenterX)
                selectedIndex = target
                springLensTo(centerOf(target)) { onItemSelected?.invoke(target) }
                performClick()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    /** 双指交接取消：透镜回原选中项，本轮不再派发任何选择。 */
    private fun cancelGesture() {
        if (gestureCancelled) return
        gestureCancelled = true
        dragging = false
        springLensTo(centerOf(selectedIndex)) {}
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    /** 当前透镜位置的归一化横坐标（0..1），宽度变化时不失效。 */
    private fun lensFraction(): Float =
        if (width > 0 && lensCenterX >= 0f) lensCenterX / width
        else if (items.isEmpty()) 0.5f
        else (selectedIndex + 0.5f) / items.size

    /** 按下时透镜快速跟到手指位置（归一化插值，变宽不变形）。 */
    private fun animateLensTo(targetX: Float, durationMs: Long) {
        if (width <= 0) { lensCenterX = targetX; return }
        val startFraction = lensFraction()
        val targetFraction = targetX / width
        springAnimator?.cancel()
        val token = ++animatorToken
        springAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                if (token != animatorToken) return@addUpdateListener
                val f = startFraction +
                    (targetFraction - startFraction) * (it.animatedValue as Float)
                lensCenterX = f * width
                invalidate()
            }
            start()
        }
    }

    /**
     * 松手吸附：带轻微过冲的弹簧（阻尼振荡），落稳后回调。
     * 按归一化位置插值、每帧按当前宽度换算（GPT 审查 06）：
     * 吸附途中窗口变窄/旋转，终点自动落到新宽度的入口中心，
     * 不会写回旧像素坐标；有效操作只派发一次。
     */
    private fun springLensTo(targetX: Float, onDone: () -> Unit) {
        if (width <= 0) { lensCenterX = targetX; onDone(); return }
        val startFraction = lensFraction()
        val targetFraction = targetX / width
        if (abs(startFraction - targetFraction) * width < 1f) {
            lensCenterX = targetFraction * width; invalidate(); onDone(); return
        }
        springAnimator?.cancel()
        val token = ++animatorToken
        springAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 420L
            interpolator = android.animation.TimeInterpolator { t ->
                // 阻尼弹簧曲线：快速接近、轻微过冲、收敛停稳。
                val zeta = 0.62f
                val omega = 9.5f
                (1f - exp(-zeta * omega * t).toFloat() *
                    kotlin.math.cos(omega * kotlin.math.sqrt(1f - zeta * zeta) * t))
            }
            addUpdateListener {
                if (token != animatorToken) return@addUpdateListener
                val f = startFraction +
                    (targetFraction - startFraction) * (it.animatedValue as Float)
                lensCenterX = f * width
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: android.animation.Animator) {
                    // cancel 后系统仍会回调 onAnimationEnd：被新触摸打断的
                    // 吸附不得再触发旧入口。
                    cancelled = true
                }
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (!cancelled && token == animatorToken) {
                        lensCenterX = targetFraction * width; invalidate(); onDone()
                    }
                }
            })
            start()
        }
    }

    /** 外部同步选中态（如抽屉切换后），透镜滑到对应入口但不触发回调。 */
    fun setSelected(index: Int, animate: Boolean = true) {
        if (items.isEmpty()) return
        selectedIndex = index.coerceIn(0, items.size - 1)
        if (width == 0) { lensCenterX = -1f; return }
        if (animate) springLensTo(centerOf(selectedIndex)) {} else {
            lensCenterX = centerOf(selectedIndex); invalidate()
        }
    }

    override fun onDetachedFromWindow() {
        springAnimator?.cancel()
        super.onDetachedFromWindow()
    }
}
