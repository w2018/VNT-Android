package com.w2018.vnt.android.ui

import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import com.w2018.vnt.android.R
import com.w2018.vnt.android.core.Fmt
import com.w2018.vnt.android.core.Ui
import com.w2018.vnt.android.core.UpdateManager
import com.w2018.vnt.android.core.UpdateState
import com.w2018.vnt.android.databinding.DialogUpdateBinding
import com.w2018.vnt.android.databinding.ItemReleaseNoteBinding

/**
 * 更新弹窗（GitHub Releases 检测 / 下载 / 安装）：
 * 覆盖 checking / error / latest / available / downloading / downloaded 各状态
 */
class UpdateDialog : DialogFragment(), UpdateManager.Listener {

    companion object {
        const val TAG = "vnt_update_dialog"

        fun show(fm: FragmentManager) {
            if (fm.findFragmentByTag(TAG) != null) return
            UpdateDialog().show(fm, TAG)
        }
    }

    private var _binding: DialogUpdateBinding? = null
    private val binding get() = _binding!!
    private lateinit var update: UpdateManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_TITLE, R.style.Theme_VNT_Dialog)
        update = UpdateManager.get(requireContext())
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = DialogUpdateBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onStart() {
        super.onStart()
        val d: Dialog? = dialog
        d?.window?.let { w ->
            w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val width = (resources.displayMetrics.widthPixels * 0.88f).toInt()
            w.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        update.addListener(this)
        render()
    }

    override fun onStop() {
        update.removeListener(this)
        super.onStop()
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    override fun onUpdateStateChanged() {
        if (_binding != null) render()
    }

    // ==================== 渲染 ====================

    private fun render() {
        val b = _binding ?: return
        val ctx = requireContext()
        val cAccent = Ui.color(ctx, R.color.accent)
        val cGreen = Ui.color(ctx, R.color.green)
        val cRed = Ui.color(ctx, R.color.red)
        val cOnAccent = Ui.color(ctx, R.color.on_accent)
        val cAccentSoft = Ui.color(ctx, R.color.accent_soft)
        val cGreenSoft = Ui.color(ctx, R.color.green_soft)
        val cRedSoft = Ui.color(ctx, R.color.red_soft)
        val curVer = "v${update.currentVersion}"
        val info = update.info

        // 重置动态区域
        b.tvUpMeta.visibility = View.GONE
        b.notesScroll.visibility = View.GONE
        b.upProgress.visibility = View.GONE
        b.upInfoRow.visibility = View.GONE
        b.upOkRow.visibility = View.GONE
        b.tvUpAsset.visibility = View.GONE
        b.tvUpSrc.visibility = View.GONE
        b.tvUpPrimary.visibility = View.VISIBLE
        b.tvUpSecondary.visibility = View.VISIBLE

        fun setIcon(iconRes: Int, tint: Int, boxBg: Int) {
            b.ivUpIcon.setImageResource(iconRes)
            Ui.tint(b.ivUpIcon, tint)
            b.icBox.backgroundTintList = android.content.res.ColorStateList.valueOf(boxBg)
        }

        fun setPrimary(text: String, downloadIcon: Boolean, dangerSoft: Boolean) {
            val btn = b.tvUpPrimary
            btn.text = text
            if (dangerSoft) {
                btn.setBackgroundResource(R.drawable.bg_btn_danger_soft)
                btn.setTextColor(cRed)
                btn.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, 0, 0)
            } else {
                btn.setBackgroundResource(R.drawable.bg_btn_primary_sm)
                btn.setTextColor(cOnAccent)
                if (downloadIcon) {
                    btn.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_download, 0, 0, 0)
                    btn.compoundDrawablesRelative[0]?.setTint(cOnAccent)
                } else {
                    btn.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, 0, 0)
                }
            }
        }

        when (update.state) {
            UpdateState.CHECKING -> {
                setIcon(R.drawable.ic_refresh, cAccent, cAccentSoft)
                b.tvUpTitle.text = "正在检测更新…"
                b.tvUpSub.text = "后台请求 GitHub Releases API（仅最新的正式发布）"
                b.tvUpSub.visibility = View.VISIBLE
                b.tvUpSrc.visibility = View.VISIBLE
                b.tvUpSrc.text = "api.github.com/repos/w2018/VNT-Android/releases/latest"
                b.tvUpSecondary.text = "取消"
                b.tvUpSecondary.setOnClickListener { dismissAllowingStateLoss() }
                b.tvUpPrimary.visibility = View.GONE
            }
            UpdateState.ERROR -> {
                setIcon(R.drawable.ic_alert, cRed, cRedSoft)
                b.tvUpTitle.text = "检测更新失败"
                b.tvUpSub.text = update.error ?: "无法连接 GitHub API，请检查网络后重试"
                b.tvUpSub.visibility = View.VISIBLE
                b.tvUpSecondary.text = "关闭"
                b.tvUpSecondary.setOnClickListener { dismissAllowingStateLoss() }
                setPrimary("重试", false, false)
                b.tvUpPrimary.setOnClickListener { update.checkLatest(false) }
            }
            UpdateState.LATEST -> {
                setIcon(R.drawable.ic_check, cGreen, cGreenSoft)
                b.tvUpTitle.text = "已是最新版本"
                b.tvUpSub.text = "当前 $curVer，GitHub 上没有更新的正式发布。"
                b.tvUpSub.visibility = View.VISIBLE
                b.tvUpSrc.visibility = View.VISIBLE
                b.tvUpSrc.text = "来源 GitHub Releases · w2018/VNT-Android"
                b.tvUpSecondary.visibility = View.GONE
                setPrimary("好的", false, false)
                b.tvUpPrimary.setOnClickListener { dismissAllowingStateLoss() }
            }
            UpdateState.AVAILABLE -> {
                setIcon(R.drawable.ic_download, cAccent, cAccentSoft)
                b.tvUpTitle.text = "发现新版本 ${info?.tagName ?: ""}"
                b.tvUpSub.visibility = View.GONE
                val dot = " · "
                b.tvUpMeta.visibility = View.VISIBLE
                b.tvUpMeta.text = "当前 $curVer$dot${info?.publishedAt ?: ""}$dot${Fmt.bytes(info?.apkSize ?: 0L)}"
                showNotes(b, info?.notes)
                b.tvUpAsset.visibility = View.VISIBLE
                b.tvUpAsset.text = info?.apkName ?: "vnt-${info?.version ?: ""}.apk"
                b.tvUpSecondary.text = "稍后"
                b.tvUpSecondary.setOnClickListener { dismissAllowingStateLoss() }
                setPrimary("下载更新", true, false)
                b.tvUpPrimary.setOnClickListener {
                    if (update.state == UpdateState.AVAILABLE) update.startDownload()
                }
            }
            UpdateState.DOWNLOADING -> {
                setIcon(R.drawable.ic_download, cAccent, cAccentSoft)
                b.tvUpTitle.text = "发现新版本 ${info?.tagName ?: ""}"
                b.tvUpSub.visibility = View.GONE
                val dot = " · "
                b.tvUpMeta.visibility = View.VISIBLE
                b.tvUpMeta.text = "当前 $curVer$dot${info?.publishedAt ?: ""}$dot${Fmt.bytes(info?.apkSize ?: 0L)}"
                showNotes(b, info?.notes)
                val pct = (update.progress * 100).toInt().coerceIn(0, 100)
                b.upProgress.visibility = View.VISIBLE
                b.upProgress.progress = pct * 10
                b.upInfoRow.visibility = View.VISIBLE
                b.tvUpProgressLeft.text = "正在下载 $pct%"
                val tot = if (update.total > 0) update.total else (info?.apkSize ?: 0L)
                b.tvUpProgressRight.text = "${Fmt.bytes(update.downloaded)} / ${Fmt.bytes(tot)} · ${Fmt.speed(update.speed)}"
                b.tvUpSecondary.text = "后台下载"
                b.tvUpSecondary.setOnClickListener { dismissAllowingStateLoss() }
                setPrimary("取消下载", false, true)
                b.tvUpPrimary.setOnClickListener { update.cancelDownload() }
            }
            UpdateState.DOWNLOADED -> {
                setIcon(R.drawable.ic_download, cAccent, cAccentSoft)
                b.tvUpTitle.text = "发现新版本 ${info?.tagName ?: ""}"
                b.tvUpSub.visibility = View.GONE
                val dot = " · "
                b.tvUpMeta.visibility = View.VISIBLE
                b.tvUpMeta.text = "当前 $curVer$dot${info?.publishedAt ?: ""}$dot${Fmt.bytes(info?.apkSize ?: 0L)}"
                showNotes(b, info?.notes)
                b.upOkRow.visibility = View.VISIBLE
                val size = if (update.total > 0) update.total else (info?.apkSize ?: 0L)
                b.tvUpOk.text = "下载完成 · ${Fmt.bytes(size)} · ${info?.apkName ?: update.downloadFileName()}"
                b.tvUpSecondary.text = "稍后"
                b.tvUpSecondary.setOnClickListener { dismissAllowingStateLoss() }
                setPrimary("安装更新", false, false)
                b.tvUpPrimary.setOnClickListener {
                    val ctx = requireContext()
                    val f = update.downloadedFile()
                    if (f == null) {
                        Ui.toast(ctx, "安装包不存在，请重新下载")
                        return@setOnClickListener
                    }
                    val ok = UpdateManager.installApk(ctx, f)
                    if (!ok) Ui.toast(ctx, "请允许「安装未知应用」后返回继续安装")
                }
            }
            UpdateState.IDLE -> {
                setIcon(R.drawable.ic_refresh, cAccent, cAccentSoft)
                b.tvUpTitle.text = "检查更新"
                b.tvUpSub.text = "从 GitHub Releases 获取最新版本"
                b.tvUpSub.visibility = View.VISIBLE
                b.tvUpSecondary.text = "关闭"
                b.tvUpSecondary.setOnClickListener { dismissAllowingStateLoss() }
                setPrimary("检查更新", false, false)
                b.tvUpPrimary.setOnClickListener { update.checkLatest(false) }
            }
        }
    }

    private fun showNotes(b: DialogUpdateBinding, body: String?) {
        val notes = UpdateManager.parseReleaseNotes(body)
        b.notesBox.removeAllViews()
        if (notes.isEmpty()) {
            b.notesScroll.visibility = View.GONE
            return
        }
        b.notesScroll.visibility = View.VISIBLE
        val ctx = requireContext()
        val inflater = LayoutInflater.from(ctx)
        val cAccent = Ui.color(ctx, R.color.accent)
        val cGreen = Ui.color(ctx, R.color.green)
        val cAmber = Ui.color(ctx, R.color.amber)
        val cText2 = Ui.color(ctx, R.color.text2)
        for (n in notes) {
            val row = ItemReleaseNoteBinding.inflate(inflater, b.notesBox, false)
            if (n.cat.isBlank()) {
                row.tvRnTag.visibility = View.GONE
            } else {
                row.tvRnTag.visibility = View.VISIBLE
                row.tvRnTag.text = n.cat
                when (n.cat) {
                    "新增" -> {
                        row.tvRnTag.backgroundTintList = android.content.res.ColorStateList.valueOf(Ui.color(ctx, R.color.accent_soft))
                        row.tvRnTag.setTextColor(cAccent)
                    }
                    "优化" -> {
                        row.tvRnTag.backgroundTintList = android.content.res.ColorStateList.valueOf(Ui.color(ctx, R.color.green_soft))
                        row.tvRnTag.setTextColor(cGreen)
                    }
                    "修复" -> {
                        row.tvRnTag.backgroundTintList = android.content.res.ColorStateList.valueOf(Ui.color(ctx, R.color.amber_soft))
                        row.tvRnTag.setTextColor(cAmber)
                    }
                    else -> {
                        row.tvRnTag.backgroundTintList = android.content.res.ColorStateList.valueOf(Ui.color(ctx, R.color.seg))
                        row.tvRnTag.setTextColor(cText2)
                    }
                }
            }
            row.tvRnText.text = n.text
            b.notesBox.addView(row.root)
        }
        // 限制说明区域最大高度（148dp），超出滚动
        b.notesScroll.post {
            val binding = _binding ?: return@post
            val maxH = (148 * resources.displayMetrics.density).toInt()
            if (binding.notesScroll.height > maxH) {
                val lp = binding.notesScroll.layoutParams
                lp.height = maxH
                binding.notesScroll.layoutParams = lp
            }
        }
    }
}