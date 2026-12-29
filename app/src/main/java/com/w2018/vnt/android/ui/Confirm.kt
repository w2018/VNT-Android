package com.w2018.vnt.android.ui

import android.app.Dialog
import android.content.Context
import android.view.LayoutInflater
import android.view.ViewGroup
import com.w2018.vnt.android.R
import com.w2018.vnt.android.databinding.DialogConfirmBinding

/**
 * 危险操作二次确认弹窗（删除 / 清空 / 移除 等）：
 * 统一样式（红色警示图标 + 标题 + 说明 + 取消/确认），确认按钮文案可定制。
 */
object Confirm {

    fun show(
        context: Context,
        title: String,
        message: String,
        confirmText: String = "删除",
        iconRes: Int = R.drawable.ic_trash,
        onConfirm: () -> Unit
    ) {
        val ctx = context
        val dialog = Dialog(ctx, R.style.Theme_VNT_Dialog)
        val db = DialogConfirmBinding.inflate(LayoutInflater.from(ctx))
        dialog.setContentView(db.root)
        db.ivDialogIcon.setImageResource(iconRes)
        db.tvDialogTitle.text = title
        db.tvDialogMsg.text = message
        db.tvDialogConfirm.text = confirmText
        db.tvDialogCancel.setOnClickListener { dialog.dismiss() }
        db.tvDialogConfirm.setOnClickListener {
            dialog.dismiss()
            onConfirm()
        }
        dialog.setOnShowListener {
            dialog.window?.setLayout(
                (ctx.resources.displayMetrics.widthPixels * 0.88f).toInt(),
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        dialog.show()
    }
}