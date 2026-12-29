package com.w2018.vnt.android.view

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.w2018.vnt.android.R

/**
 * 首页实时流量迷你柱状图：最近 30 个采样（1s / 省电 5s）
 * 每根柱：下方绿色 = 上行，上方主色 = 下行（透明度区分），与原型 spark 一致
 */
class SparkView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val barCount = 30
    private var rx = FloatArray(0)
    private var tx = FloatArray(0)

    private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.accent)
        alpha = 210
    }
    private val greenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.green_dot)
        alpha = 218
    }
    private val rect = RectF()
    private val radius = 1.5f * resources.displayMetrics.density

    fun setData(rxSamples: FloatArray, txSamples: FloatArray) {
        rx = rxSamples
        tx = txSamples
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        var max = 1f
        val n = maxOf(rx.size, tx.size)
        for (i in 0 until n) {
            val v = rx.getOrElse(i) { 0f } + tx.getOrElse(i) { 0f }
            if (v > max) max = v
        }

        val gap = 2f * resources.displayMetrics.density
        val barW = (w - gap * (barCount - 1)) / barCount
        if (barW <= 0f) return
        val count = minOf(n, barCount)

        for (i in 0 until barCount) {
            val idx = i - (barCount - count)
            if (idx < 0) continue
            val rxH = rx.getOrElse(idx) { 0f } / max * h
            val txH = tx.getOrElse(idx) { 0f } / max * h
            val left = i * (barW + gap)
            val right = left + barW

            // 上行（底部）
            if (txH > 0f) {
                rect.set(left, h - txH, right, h)
                canvas.drawRoundRect(rect, radius, radius, greenPaint)
            }
            // 下行（顶部）
            if (rxH > 0f) {
                rect.set(left, h - txH - rxH, right, h - txH)
                canvas.drawRoundRect(rect, radius, radius, accentPaint)
            }
        }
    }
}