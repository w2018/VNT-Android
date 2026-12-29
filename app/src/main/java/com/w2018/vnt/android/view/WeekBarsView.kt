package com.w2018.vnt.android.view

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.w2018.vnt.android.R
import com.w2018.vnt.android.core.Fmt
import com.w2018.vnt.android.core.Ui
import com.w2018.vnt.android.data.DayBucket
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 近 7 天堆叠柱状图（对齐原型 .bars）：
 * 每列 上行 tx 在上（圆角在上）、下行 rx 在下，选中列高亮不透明，未选中 38% 透明；
 * 柱高 = sum / dmax * 64dp（最小 4dp，无流量 2dp），下方为星期标签（周一..周日）。
 */
class WeekBarsView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var onPick: ((Int) -> Unit)? = null

    private var days: List<DayBucket> = emptyList()
    private var selected = 6

    private val density = resources.displayMetrics.density
    private val sp = resources.displayMetrics.scaledDensity
    private fun dp(v: Float) = v * density

    private val cAccent = Ui.color(context, R.color.accent)
    private val cGreenDot = Ui.color(context, R.color.green_dot)
    private val cText3 = Ui.color(context, R.color.text3)

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp * 10.5f
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val normalLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp * 10.5f
        textAlign = Paint.Align.CENTER
        color = cText3
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val path = Path()

    fun setData(list: List<DayBucket>, sel: Int) {
        days = list
        selected = if (list.isEmpty()) 0 else sel.coerceIn(0, list.size - 1)
        invalidate()
    }

    private fun roundedBar(l: Float, t: Float, r: Float, b: Float, tl: Float, tr: Float, br: Float, bl: Float) {
        if (r <= l || b <= t) return
        path.reset()
        path.moveTo(l + tl, t)
        path.lineTo(r - tr, t)
        if (tr > 0f) path.quadTo(r, t, r, t + tr) else path.lineTo(r, t)
        path.lineTo(r, b - br)
        if (br > 0f) path.quadTo(r, b, r - br, b) else path.lineTo(r, b)
        path.lineTo(l + bl, b)
        if (bl > 0f) path.quadTo(l, b, l, b - bl) else path.lineTo(l, b)
        path.lineTo(l, t + tl)
        if (tl > 0f) path.quadTo(l, t, l + tl, t)
        path.close()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val n = days.size
        if (n == 0) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val baseline = h - dp(22f)
        val maxH = dp(64f)
        val gap = dp(1f)
        val radius = dp(3f)

        var dmax = 1L
        for (d in days) dmax = max(dmax, d.rx + d.tx)

        val colW = w / n
        val barW = (colW - dp(8f)).coerceAtLeast(dp(6f))

        for (i in 0 until n) {
            val d = days[i]
            val sum = d.rx + d.tx
            val on = i == selected
            val cx = colW * i + colW / 2f
            val l = cx - barW / 2f
            val r = cx + barW / 2f

            val hPx = if (sum > 0L) max(dp(4f), (sum.toFloat() / dmax * maxH).roundToInt().toFloat()) else dp(2f)
            var th = if (sum > 0L) max(dp(2f), (hPx * d.tx / sum).roundToInt().toFloat()) else 0f
            if (sum > 0L && th > hPx - dp(2f)) th = max(0f, hPx - dp(2f))
            val rh = (hPx - th).coerceAtLeast(0f)

            val alpha = if (on) 255 else 97 // ~38%

            // 下行 rx（在下，底部圆角）
            if (rh > 0f) {
                barPaint.color = cAccent
                barPaint.alpha = alpha
                roundedBar(l, baseline - rh, r, baseline, 0f, 0f, radius, radius)
                canvas.drawPath(path, barPaint)
            }
            // 上行 tx（在上，顶部圆角，与 rx 之间 1dp 间隙）
            if (th > 0f) {
                val txBottom = baseline - rh - (if (rh > 0f) gap else 0f)
                val txTop = txBottom - th
                barPaint.color = cGreenDot
                barPaint.alpha = alpha
                roundedBar(l, txTop, r, txBottom, radius, radius, 0f, 0f)
                canvas.drawPath(path, barPaint)
            }

            // 星期标签
            val label = Fmt.weekday(d.date)
            canvas.drawText(label, cx, h - dp(4f), if (on) labelPaint.apply { color = cAccent } else normalLabelPaint)
        }
        barPaint.alpha = 255
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val n = days.size
        if (n == 0) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val i = (event.x / width * n).toInt().coerceIn(0, n - 1)
                if (i != selected) {
                    selected = i
                    invalidate()
                    onPick?.invoke(i)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                performClick()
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