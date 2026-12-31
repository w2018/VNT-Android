package com.w2018.vnt.android.ui

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import com.w2018.vnt.android.PeerDetailActivity
import com.w2018.vnt.android.R
import com.w2018.vnt.android.core.PeerPingStore
import com.w2018.vnt.android.core.Ui
import com.w2018.vnt.android.core.VntController
import com.w2018.vnt.android.databinding.FragmentPeersBinding
import com.w2018.vnt.android.model.PeerItem
import com.w2018.vnt.android.model.VntSnapshot

/** 节点页（Tab 2） */
class PeersFragment : Fragment(), VntController.Listener, PeerPingStore.Listener {

    companion object {
        private const val FILTER_ALL = 0
        private const val FILTER_ONLINE = 1
        private const val FILTER_DIRECT = 2
    }

    private var _binding: FragmentPeersBinding? = null
    private val binding get() = _binding!!

    private lateinit var controller: VntController
    private lateinit var pingStore: PeerPingStore
    private lateinit var adapter: PeerAdapter
    private var filter = FILTER_ALL

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentPeersBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val ctx = requireContext()
        controller = VntController.get(ctx)
        pingStore = PeerPingStore.get(ctx)
        adapter = PeerAdapter { p -> openDetail(p) }
        binding.rvPeers.layoutManager = LinearLayoutManager(ctx)
        binding.rvPeers.adapter = adapter
        binding.rvPeers.itemAnimator = null

        binding.tvFilterAll.setOnClickListener { setFilter(FILTER_ALL) }
        binding.tvFilterOnline.setOnClickListener { setFilter(FILTER_ONLINE) }
        binding.tvFilterDirect.setOnClickListener { setFilter(FILTER_DIRECT) }
    }

    override fun onStart() {
        super.onStart()
        controller.addListener(this)
        pingStore.addListener(this)
        refreshNow()
    }

    override fun onResume() {
        super.onResume()
        if (_binding != null) refreshNow()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden) refreshNow()
    }

    /** 切到该页面 / 回到前台时立即渲染当前快照，并请求服务重新采样推送最新节点数据 */
    fun refreshNow() {
        if (_binding == null) return
        controller.refresh()
        render(controller.snapshot)
    }

    override fun onStop() {
        controller.removeListener(this)
        pingStore.removeListener(this)
        super.onStop()
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    private fun setFilter(f: Int) {
        filter = f
        render(controller.snapshot)
    }

    private fun openDetail(p: PeerItem) {
        val intent = Intent(requireContext(), PeerDetailActivity::class.java)
        intent.putExtra(PeerDetailActivity.EXTRA_IP, p.ip)
        intent.putExtra(PeerDetailActivity.EXTRA_NAME, p.name)
        startActivity(intent)
    }

    override fun onSnapshot(snapshot: VntSnapshot) {
        if (_binding != null) render(snapshot)
    }

    override fun onPingChanged() {
        if (_binding != null) render(controller.snapshot)
    }

    private fun render(snap: VntSnapshot) {
        val b = _binding ?: return
        val running = snap.status == VntSnapshot.STATUS_RUNNING
        val peers = if (running) snap.peers else emptyList()
        val online = peers.count { it.online }
        val direct = peers.count { it.online && it.direct }

        b.tvFilterAll.text = if (running) "全部 ${peers.size}" else "全部"
        b.tvFilterOnline.text = if (running) "在线 $online" else "在线"
        b.tvFilterDirect.text = if (running) "直连 $direct" else "直连"
        Ui.setChip(b.tvFilterAll, filter == FILTER_ALL)
        Ui.setChip(b.tvFilterOnline, filter == FILTER_ONLINE)
        Ui.setChip(b.tvFilterDirect, filter == FILTER_DIRECT)

        if (running) {
            b.tvOnlineCount.visibility = View.VISIBLE
            b.tvOnlineCount.text = "$online/${peers.size} 在线"
        } else {
            b.tvOnlineCount.visibility = View.INVISIBLE
        }

        val list = when (filter) {
            FILTER_ONLINE -> peers.filter { it.online }
            FILTER_DIRECT -> peers.filter { it.online && it.direct }
            else -> peers
        }
        adapter.submit(list)

        when {
            !running -> {
                b.rvPeers.visibility = View.GONE
                b.empty.root.visibility = View.VISIBLE
                b.empty.ivEmpty.setImageResource(R.drawable.ic_nodes)
                b.empty.tvEmptyTitle.text = "未启动组网"
                b.empty.tvEmptySub.text = "启动后显示虚拟网络中的节点"
                b.empty.tvEmptySub.visibility = View.VISIBLE
            }
            list.isEmpty() -> {
                b.rvPeers.visibility = View.GONE
                b.empty.root.visibility = View.VISIBLE
                b.empty.ivEmpty.setImageResource(R.drawable.ic_nodes)
                b.empty.tvEmptyTitle.text = "没有匹配的节点"
                b.empty.tvEmptySub.text = "切换筛选条件试试"
                b.empty.tvEmptySub.visibility = View.VISIBLE
            }
            else -> {
                b.empty.root.visibility = View.GONE
                b.rvPeers.visibility = View.VISIBLE
            }
        }
    }
}