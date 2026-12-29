package com.w2018.vnt.android.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.w2018.vnt.android.R
import com.w2018.vnt.android.databinding.ItemConfigBinding
import com.w2018.vnt.android.model.VntProfile

class ConfigAdapter(
    private val onClickEdit: (VntProfile) -> Unit,
    private val onClickDup: (VntProfile) -> Unit,
    private val onClickDelete: (VntProfile) -> Unit,
    private val onClickSetCurrent: (VntProfile) -> Unit
) : RecyclerView.Adapter<ConfigAdapter.VH>() {

    private var items: List<VntProfile> = emptyList()
    private var currentId: String? = null

    fun submit(list: List<VntProfile>, current: String?) {
        items = list
        currentId = current
        notifyDataSetChanged()
    }

    class VH(val b: ItemConfigBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemConfigBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val b = holder.b
        val p = items[position]
        val cur = p.id == currentId

        b.root.setBackgroundResource(if (cur) R.drawable.bg_card_cur else R.drawable.bg_card)
        b.tvName.text = p.displayName()
        b.tvBadgeCur.visibility = if (cur) View.VISIBLE else View.GONE
        b.tvBadgeSub.visibility = if (p.subscription.isNotBlank()) View.VISIBLE else View.GONE
        b.tvSetCurrent.visibility = if (cur) View.GONE else View.VISIBLE
        b.tvCfgCode.text = p.networkCode.ifBlank { "未设置网络编号" }

        val srvs = p.serversClean()
        b.tvCfgServer.text = when {
            srvs.isNotEmpty() -> srvs[0] + (if (srvs.size > 1) " 等 ${srvs.size} 个" else "")
            p.ip.isNotBlank() -> "固定 IP ${p.ip}"
            else -> "未设置服务器"
        }

        b.tvSetCurrent.setOnClickListener { onClickSetCurrent(p) }
        b.actEdit.setOnClickListener { onClickEdit(p) }
        b.actDup.setOnClickListener { onClickDup(p) }
        b.actDelete.setOnClickListener { onClickDelete(p) }
    }
}