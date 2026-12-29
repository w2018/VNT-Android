package com.w2018.vnt.android

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.w2018.vnt.android.core.Ui
import com.w2018.vnt.android.core.VntController
import com.w2018.vnt.android.core.dp
import com.w2018.vnt.android.data.LogStore
import com.w2018.vnt.android.databinding.ActivityLogsBinding
import com.w2018.vnt.android.model.LogItem
import com.w2018.vnt.android.model.VntSnapshot
import com.w2018.vnt.android.ui.Confirm

/** 日志页：持久化日志（实例日志 + 服务日志，最多 800 条），级别筛选 + 刷新 + 复制 + 清空（二次确认） */
class LogsActivity : AppCompatActivity(), VntController.Listener {

    companion object {
        private const val FILTER_ALL = "all"
        private const val FILTER_INFO = "info"
        private const val FILTER_WARN = "warn"
        private const val FILTER_ERROR = "error"
    }

    private lateinit var binding: ActivityLogsBinding
    private lateinit var controller: VntController
    private var filter = FILTER_ALL
    private var lastLogs: List<LogItem> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLogsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        controller = VntController.get(this)

        binding.btnBack.setOnClickListener { finish() }
        binding.btnRefresh.setOnClickListener {
            controller.refresh()
            Ui.toast(this, "已刷新实例日志")
        }
        binding.btnCopy.setOnClickListener {
            val text = lastLogs.joinToString("\n") { "${it.time} ${it.level.uppercase()} ${it.message}" }
            if (text.isBlank()) {
                Ui.toast(this, "暂无可复制的日志")
            } else {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("VNT 日志", text))
                Ui.toast(this, "已复制全部日志")
            }
        }
        binding.btnClear.setOnClickListener {
            if (lastLogs.isEmpty()) {
                Ui.toast(this, "暂无日志可清空")
            } else {
                Confirm.show(
                    this,
                    "清空日志？",
                    "将清空已保存的全部历史日志（含当前会话），此操作不可恢复。",
                    confirmText = "清空"
                ) {
                    LogStore.get(this).clear()
                    Ui.toast(this, "日志已清空")
                    render(controller.snapshot)
                }
            }
        }
        binding.chipAll.setOnClickListener { setFilter(FILTER_ALL) }
        binding.chipInfo.setOnClickListener { setFilter(FILTER_INFO) }
        binding.chipWarn.setOnClickListener { setFilter(FILTER_WARN) }
        binding.chipError.setOnClickListener { setFilter(FILTER_ERROR) }
    }

    override fun onStart() {
        super.onStart()
        controller.addListener(this)
        controller.bind()
        render(controller.snapshot)
    }

    override fun onStop() {
        controller.removeListener(this)
        controller.unbind()
        super.onStop()
    }

    override fun onSnapshot(snapshot: VntSnapshot) {
        render(snapshot)
    }

    private fun setFilter(f: String) {
        filter = f
        render(controller.snapshot)
    }

    private fun render(snap: VntSnapshot) {
        val running = snap.status == VntSnapshot.STATUS_RUNNING
        val now = System.currentTimeMillis()
        val logs = LogStore.get(this).all().map { LogItem(it.level, it.displayTime(now), it.message) }
        lastLogs = logs

        val cAll = logs.size
        val cInfo = logs.count { it.level.equals("info", true) || it.level.isBlank() }
        val cWarn = logs.count { it.level.equals("warn", true) || it.level.equals("warning", true) }
        val cError = logs.count { it.level.equals("error", true) }
        binding.chipAll.text = "全部 $cAll"
        binding.chipInfo.text = "信息 $cInfo"
        binding.chipWarn.text = "警告 $cWarn"
        binding.chipError.text = "错误 $cError"
        Ui.setChip(binding.chipAll, filter == FILTER_ALL)
        Ui.setChip(binding.chipInfo, filter == FILTER_INFO)
        Ui.setChip(binding.chipWarn, filter == FILTER_WARN)
        Ui.setChip(binding.chipError, filter == FILTER_ERROR)

        binding.btnRefresh.visibility = if (running) View.VISIBLE else View.GONE
        binding.btnCopy.visibility = if (logs.isNotEmpty()) View.VISIBLE else View.GONE
        binding.btnClear.visibility = if (logs.isNotEmpty()) View.VISIBLE else View.GONE

        if (logs.isEmpty()) {
            binding.logsScroll.visibility = View.GONE
            binding.empty.root.visibility = View.VISIBLE
            binding.empty.ivEmpty.setImageResource(R.drawable.ic_doc)
            binding.empty.tvEmptyTitle.text = "暂无日志"
            binding.empty.tvEmptySub.text = "启动组网后产生的日志会保存在这里"
            binding.empty.tvEmptySub.visibility = View.VISIBLE
            return
        }

        val list = logs.filter { l ->
            when (filter) {
                FILTER_INFO -> l.level.equals("info", true) || l.level.isBlank()
                FILTER_WARN -> l.level.equals("warn", true) || l.level.equals("warning", true)
                FILTER_ERROR -> l.level.equals("error", true)
                else -> true
            }
        }

        if (list.isEmpty()) {
            binding.logsScroll.visibility = View.GONE
            binding.empty.root.visibility = View.VISIBLE
            binding.empty.ivEmpty.setImageResource(R.drawable.ic_doc)
            binding.empty.tvEmptyTitle.text = "没有该级别的日志"
            binding.empty.tvEmptySub.text = "切换筛选查看其他级别"
            binding.empty.tvEmptySub.visibility = View.VISIBLE
            return
        }
        binding.empty.root.visibility = View.GONE
        binding.logsScroll.visibility = View.VISIBLE
        buildRows(list, scrollToBottom = true)
    }

    private fun buildRows(list: List<LogItem>, scrollToBottom: Boolean) {
        val cText = Ui.color(this, R.color.text)
        val cText2 = Ui.color(this, R.color.text2)
        val cText3 = Ui.color(this, R.color.text3)
        val cAmber = Ui.color(this, R.color.amber)
        val cAmberSoft = Ui.color(this, R.color.amber_soft)
        val cRed = Ui.color(this, R.color.red)
        val cRedSoft = Ui.color(this, R.color.red_soft)
        val cSeg = Ui.color(this, R.color.seg)

        binding.logsBox.removeAllViews()
        list.forEachIndexed { idx, l ->
            val lvl = l.level.lowercase()
            val isWarn = lvl == "warn" || lvl == "warning"
            val isError = lvl == "error"
            val msgColor = when {
                isError -> cRed
                isWarn -> cAmber
                else -> cText
            }

            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(dp(12), dp(9), dp(12), dp(9))

            val tvTime = TextView(this)
            tvTime.text = l.time
            tvTime.typeface = Typeface.MONOSPACE
            tvTime.textSize = 11.5f
            tvTime.setTextColor(cText3)
            row.addView(tvTime, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))

            val tvLv = TextView(this)
            tvLv.text = lvl.uppercase()
            tvLv.typeface = Typeface.DEFAULT_BOLD
            tvLv.textSize = 10f
            tvLv.setPadding(dp(5), dp(1), dp(5), dp(1))
            tvLv.setBackgroundResource(R.drawable.bg_rn_tag)
            val lvLp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lvLp.marginStart = dp(8)
            row.addView(tvLv, lvLp)

            when {
                isError -> {
                    tvLv.backgroundTintList = ColorStateList.valueOf(cRedSoft)
                    tvLv.setTextColor(cRed)
                }
                isWarn -> {
                    tvLv.backgroundTintList = ColorStateList.valueOf(cAmberSoft)
                    tvLv.setTextColor(cAmber)
                }
                else -> {
                    tvLv.backgroundTintList = ColorStateList.valueOf(cSeg)
                    tvLv.setTextColor(cText2)
                }
            }

            val tvMsg = TextView(this)
            tvMsg.text = l.message
            tvMsg.typeface = Typeface.MONOSPACE
            tvMsg.textSize = 11.5f
            tvMsg.setLineSpacing(dp(2).toFloat(), 1f)
            tvMsg.setTextColor(msgColor)
            val mLp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            mLp.marginStart = dp(8)
            row.addView(tvMsg, mLp)

            binding.logsBox.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

            if (idx < list.size - 1) {
                val div = View(this)
                div.setBackgroundColor(Ui.color(this, R.color.line))
                val dLp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)
                binding.logsBox.addView(div, dLp)
            }
        }
        if (scrollToBottom) {
            binding.logsScroll.post { binding.logsScroll.fullScroll(View.FOCUS_DOWN) }
        }
    }
}