package com.w2018.vnt.android.core

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.annotation.ColorRes
import androidx.core.content.ContextCompat
import com.w2018.vnt.android.R

/** 轻量 UI 工具 + Spannable 拼装 */
object Ui {

    private const val TAG_TOAST = "vnt_app_toast"
    private const val TOAST_SHOW_MS = 1900L

    /**
     * 应用内自定义 Toast（替代系统 Toast）：
     * 悬浮在当前 Activity 内容底部，深色胶囊 + 勾选图标 + 白字，淡入上浮，约 1.9s 后淡出；
     * 连续触发时替换旧提示并重新计时，点击可立即收起。
     */
    fun toast(context: Context, msg: String) {
        val activity = unwrapActivity(context) ?: return
        if (activity.isFinishing || activity.isDestroyed) return
        val root = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        root.findViewWithTag<View>(TAG_TOAST)?.let { old ->
            old.animate().cancel()
            root.removeView(old)
        }
        val view = LayoutInflater.from(activity).inflate(R.layout.view_toast, root, false)
        view.tag = TAG_TOAST
        view.findViewById<TextView>(R.id.tvToastMsg).text = msg
        val lp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        )
        lp.bottomMargin = activity.dp(96)
        lp.leftMargin = activity.dp(24)
        lp.rightMargin = activity.dp(24)
        root.addView(view, lp)
        view.alpha = 0f
        view.translationY = activity.dp(16).toFloat()
        view.animate().alpha(1f).translationY(0f).setDuration(180L).start()
        val dismiss = Runnable {
            if (view.parent === root) {
                view.animate()
                    .alpha(0f)
                    .translationY(activity.dp(10).toFloat())
                    .setDuration(200L)
                    .withEndAction { root.removeView(view) }
                    .start()
            }
        }
        view.setOnClickListener {
            view.animate().cancel()
            root.removeView(view)
        }
        view.postDelayed(dismiss, TOAST_SHOW_MS)
    }

    private fun unwrapActivity(context: Context): Activity? {
        var c: Context? = context
        while (c is ContextWrapper) {
            if (c is Activity) return c
            c = c.baseContext
        }
        return null
    }

    fun color(context: Context, @ColorRes id: Int): Int = ContextCompat.getColor(context, id)

    /** 复制文本到系统剪贴板并给出应用内 Toast 提示（长按复制用） */
    fun copy(context: Context, label: String, text: String, toastMsg: String) {
        if (text.isBlank()) return
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        toast(context, toastMsg)
    }

    /** 筛选 chip 的选中态 */
    fun setChip(tv: TextView, on: Boolean) {
        val ctx = tv.context
        tv.background = ContextCompat.getDrawable(ctx, if (on) R.drawable.bg_pill_selected else R.drawable.bg_pill)
        tv.setTextColor(ContextCompat.getColor(ctx, if (on) R.color.on_accent else R.color.text2))
        tv.setTypeface(null, if (on) Typeface.BOLD else Typeface.NORMAL)
    }

    /** 分段控件按钮选中态 */
    fun setSeg(btn: TextView, on: Boolean) {
        val ctx = btn.context
        btn.background = ContextCompat.getDrawable(ctx, if (on) R.drawable.bg_seg_on else android.R.color.transparent)
        btn.setTextColor(ContextCompat.getColor(ctx, if (on) R.color.accent else R.color.text2))
        btn.setTypeface(null, if (on) Typeface.BOLD else Typeface.NORMAL)
    }

    fun tint(view: View, color: Int) {
        if (view is android.widget.ImageView) {
            view.imageTintList = ColorStateList.valueOf(color)
        }
    }

    /** Spannable 拼装器：按段追加不同字号/颜色/粗细 */
    class Sp(private val sb: SpannableStringBuilder) {
        fun add(text: String, sizeSp: Float? = null, color: Int? = null, bold: Boolean = false): Sp {
            val start = sb.length
            sb.append(text)
            val end = sb.length
            if (sizeSp != null) sb.setSpan(AbsoluteSizeSpan(sizeSp.toInt(), true), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (color != null) sb.setSpan(ForegroundColorSpan(color), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (bold) sb.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            return this
        }

        fun build(): CharSequence = sb
    }

    fun sp(): Sp = Sp(SpannableStringBuilder())
}

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()