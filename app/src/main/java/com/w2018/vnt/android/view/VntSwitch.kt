package com.w2018.vnt.android.view

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import com.w2018.vnt.android.R
import com.w2018.vnt.android.core.Ui

/**
 * 原型同款开关：46×27dp 圆角轨道 + 21dp 白色滑块（checked 轨道填充 accent）
 */
class VntSwitch @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var onCheckedChange: ((Boolean) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val trackW = 46 * density
    private val trackH = 27 * density
    private val radius = trackH / 2f
    private val thumbR = 10.5f * density
    private val inset = (trackH - thumbR * 2) / 2f
    private val travel = trackW - inset * 2 - thumbR * 2

    private val trackColor = Ui.color(context, R.color.track)
    private val onColor = Ui.color(context, R.color.accent)
    private val thumbColor = Ui.color(context, R.color.white)

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var anim = 0f
    private var animator: ValueAnimator? = null

    var isChecked: Boolean = false
        private set

    init {
        isClickable = true
        isFocusable = true
        thumbPaint.color = Color.WHITE
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    fun setChecked(checked: Boolean, animate: Boolean = false) {
        if (isChecked == checked && !animate) {
            anim = if (checked) 1f else 0f
            invalidate()
            return
        }
        if (isChecked == checked) return
        isChecked = checked
        val target = if (checked) 1f else 0f
        animator?.cancel()
        if (!animate) {
            anim = target
            invalidate()
            return
        }
        animator = ValueAnimator.ofFloat(anim, target).apply {
            duration = 170
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                anim = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(trackW.toInt(), trackH.toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val cy = height / 2f
        val top = cy - trackH / 2f
        rect.set(0f, top, trackW, top + trackH)

        trackPaint.color = lerpColor(trackColor, onColor, anim)
        canvas.drawRoundRect(rect, radius, radius, trackPaint)

        val cx = inset + thumbR + travel * anim
        thumbPaint.color = thumbColor
        thumbPaint.setShadowLayer(1.6f * density, 0f, 0.8f * density, 0x48000000)
        canvas.drawCircle(cx, cy, thumbR, thumbPaint)
    }

    private fun lerpColor(a: Int, b: Int, t: Float): Int {
        val tt = t.coerceIn(0f, 1f)
        val ar = Color.red(a); val ag = Color.green(a); val ab = Color.blue(a)
        val br = Color.red(b); val bg = Color.green(b); val bb = Color.blue(b)
        return Color.rgb(
            (ar + (br - ar) * tt).toInt(),
            (ag + (bg - ag) * tt).toInt(),
            (ab + (bb - ab) * tt).toInt()
        )
    }

    override fun performClick(): Boolean {
        val toggled = !isChecked
        setChecked(toggled, animate = true)
        onCheckedChange?.invoke(toggled)
        return super.performClick()
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }
}