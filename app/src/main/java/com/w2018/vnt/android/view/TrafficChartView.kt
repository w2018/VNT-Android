package com.w2018.vnt.android.view

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.w2018.vnt.android.R
import com.w2018.vnt.android.core.Fmt
import com.w2018.vnt.android.core.Ui
import java.util.Locale
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * 实时网速曲线（对齐原型 buildTrafficChart）：
 * - 网格线 0 / 0.5 / niceMax（虚线）+ Y 轴单位自适应 B/s · KB/s · MB/s
 * - 下行面积 + 主色折线；上行绿线
 * - 点按 / 滑动选中采样点：虚线 + 双圆点 + 顶部气泡（x 秒/分钟前，↓ rx · ↑ tx）
 */
class TrafficChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var onUnitChanged: ((String) -> Unit)? = null

    private var rx = FloatArray(0)
    private var tx = FloatArray(0)
    private var labels: Array<String> = emptyArray()
    private var stepSec = 1
    /** 选中点相对末尾的偏移（0=现在，1=上一采样点…），-1 表示未选中 */
    private var selectedOffset = -1
    private var unitName = ""

    private val density = resources.displayMetrics.density
    private val sp = resources.displayMetrics.scaledDensity
    private fun dp(v: Float) = v * density

    private val cAccent = Ui.color(context, R.color.accent)
    private val cGreenDot = Ui.color(context, R.color.green_dot)
    private val cLine = Ui.color(context, R.color.line)
    private val cText3 = Ui.color(context, R.color.text3)
    private val cCard = Ui.color(context, R.color.card)
    private val cToastBg = Ui.color(context, R.color.toast_bg)
    private val cToastFg = Ui.color(context, R.color.toast_fg)

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = cLine
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        pathEffect = DashPathEffect(floatArrayOf(dp(3f), dp(4f)), 0f)
    }
    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = cLine
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
    }
    private val yTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = cText3
        textSize = sp * 9.5f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val xTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = cText3
        textSize = sp * 9.5f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val rxLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = cAccent
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val txLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = cGreenDot
        style = Paint.Style.STROKE
        strokeWidth = dp(1.6f)
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val areaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = cAccent
        alpha = 33 // ~13%
        style = Paint.Style.FILL
    }
    private val selPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = cText3
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        pathEffect = DashPathEffect(floatArrayOf(dp(2f), dp(3f)), 0f)
    }
    private val rxDotFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cAccent; style = Paint.Style.FILL }
    private val txDotFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cGreenDot; style = Paint.Style.FILL }
    private val dotEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = cCard
        style = Paint.Style.STROKE
        strokeWidth = dp(1.6f)
    }
    private val tipBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cToastBg; style = Paint.Style.FILL }
    private val tipFgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = cToastFg
        textSize = sp * 11f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val tipSmallPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = cToastFg
        alpha = 184
        textSize = sp * 10f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val tipRect = RectF()
    private val path = Path()

    fun setData(rxIn: FloatArray, txIn: FloatArray, labelsIn: Array<String>, step: Int) {
        rx = rxIn
        tx = txIn
        labels = labelsIn
        stepSec = step
        val nice = computeNice()
        val u = if (nice >= 1048576f) "MB/s" else if (nice >= 1024f) "KB/s" else "B/s"
        if (u != unitName) {
            unitName = u
            onUnitChanged?.invoke(u)
        }
        if (selectedOffset >= rx.size) selectedOffset = -1
        invalidate()
    }

    fun clearSelection() {
        selectedOffset = -1
        invalidate()
    }

    private fun computeNice(): Float {
        var mx = 1f
        for (i in rx.indices) {
            mx = max(mx, rx[i])
            if (i < tx.size) mx = max(mx, tx[i])
        }
        if (!(mx > 0f)) return 1024f
        val exp = 10.0.pow(floor(log10(mx.toDouble()))).toFloat()
        val f = mx / exp
        val nf = when {
            f <= 1f -> 1f
            f <= 2f -> 2f
            f <= 5f -> 5f
            else -> 10f
        }
        return nf * exp
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val x0 = dp(44f)
        val x1 = w - dp(8f)
        val y0 = h - dp(20f)
        val y1 = dp(10f)
        val n = rx.size
        val nice = computeNice()
        val unit = if (nice >= 1048576f) 1048576f else if (nice >= 1024f) 1024f else 1f

        fun xs(i: Int): Float = if (n > 1) x0 + (x1 - x0) * i / (n - 1) else x1
        fun ys(v: Float): Float = y0 - (y0 - y1) * (v / nice)

        // 网格 + Y 轴标签
        yTextPaint.textAlign = Paint.Align.RIGHT
        for (k in floatArrayOf(0f, 0.5f, 1f)) {
            val y = ys(nice * k)
            canvas.drawLine(x0, y, x1, y, if (k == 0f) basePaint else gridPaint)
            val q = nice * k / unit
            val lab = when {
                q == 0f -> "0"
                q >= 10f -> Math.round(q).toString()
                else -> String.format(Locale.US, "%.1f", q)
            }
            canvas.drawText(lab, x0 - dp(6f), y + yTextPaint.textSize * 0.34f, yTextPaint)
        }

        // X 轴标签
        val lc = labels.size
        if (lc > 0) {
            for (k in 0 until lc) {
                xTextPaint.textAlign = when (k) {
                    0 -> Paint.Align.LEFT
                    lc - 1 -> Paint.Align.RIGHT
                    else -> Paint.Align.CENTER
                }
                val x = if (lc == 1) x0 else x0 + (x1 - x0) * k / (lc - 1)
                canvas.drawText(labels[k], x, y0 + dp(15f), xTextPaint)
            }
        }

        if (n == 0) return

        // 下行面积
        path.reset()
        path.moveTo(xs(0), y0)
        for (i in 0 until n) path.lineTo(xs(i), ys(rx[i]))
        path.lineTo(xs(n - 1), y0)
        path.close()
        canvas.drawPath(path, areaPaint)

        // 上行折线
        path.reset()
        for (i in 0 until n) {
            val px = xs(i)
            val py = ys(if (i < tx.size) tx[i] else 0f)
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        canvas.drawPath(path, txLinePaint)

        // 下行折线
        path.reset()
        for (i in 0 until n) {
            val px = xs(i)
            val py = ys(rx[i])
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        canvas.drawPath(path, rxLinePaint)

        // 选中点
        val off = selectedOffset
        if (off in 0 until n) {
            val idx = n - 1 - off
            val px = xs(idx)
            val py = ys(rx[idx])
            val tv = if (idx < tx.size) tx[idx] else 0f
            val qy = ys(tv)
            canvas.drawLine(px, y1, px, y0, selPaint)
            canvas.drawCircle(px, py, dp(3.4f), rxDotFill)
            canvas.drawCircle(px, py, dp(3.4f), dotEdge)
            canvas.drawCircle(px, qy, dp(3f), txDotFill)
            canvas.drawCircle(px, qy, dp(3f), dotEdge)
            drawTooltip(canvas, w, px, off, rx[idx], tv)
        }
    }

    private fun drawTooltip(canvas: Canvas, viewW: Float, px: Float, off: Int, rxVal: Float, txVal: Float) {
        val l1 = when {
            off == 0 -> "现在"
            stepSec == 1 -> "$off 秒前"
            else -> "$off 分钟前"
        }
        val l2 = "↓ ${Fmt.speed(rxVal.toLong())} · ↑ ${Fmt.speed(txVal.toLong())}"
        val w1 = tipSmallPaint.measureText(l1)
        val w2 = tipFgPaint.measureText(l2)
        val bw = max(w1, w2) + dp(18f)
        val bh = dp(5f) + tipSmallPaint.textSize + dp(2f) + tipFgPaint.textSize + dp(5f)
        val cx = px.coerceIn(dp(4f) + bw / 2f, max(dp(4f) + bw / 2f, viewW - dp(4f) - bw / 2f))
        tipRect.set(cx - bw / 2f, 0f, cx + bw / 2f, bh)
        canvas.drawRoundRect(tipRect, dp(9f), dp(9f), tipBgPaint)
        val tx = cx - bw / 2f + dp(9f)
        val base1 = dp(5f) + tipSmallPaint.textSize * 0.84f
        canvas.drawText(l1, tx, base1, tipSmallPaint)
        val base2 = dp(5f) + tipSmallPaint.textSize + dp(2f) + tipFgPaint.textSize * 0.84f
        canvas.drawText(l2, tx, base2, tipFgPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val n = rx.size
        if (n == 0) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val x0 = dp(44f)
                val x1 = width - dp(8f)
                if (x1 <= x0) return true
                val rel = ((event.x - x0) / (x1 - x0)).coerceIn(0f, 1f)
                val idx = (rel * (n - 1)).roundToInt().coerceIn(0, n - 1)
                val off = (n - 1) - idx
                if (off != selectedOffset) {
                    selectedOffset = off
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}