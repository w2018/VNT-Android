package com.w2018.vnt.android.ui

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import com.w2018.vnt.android.ConfigEditorActivity
import com.w2018.vnt.android.R
import com.w2018.vnt.android.core.Ui
import com.w2018.vnt.android.core.VntController
import com.w2018.vnt.android.data.ProfileStore
import com.w2018.vnt.android.databinding.FragmentConfigsBinding
import com.w2018.vnt.android.model.VntSnapshot

/** 配置列表页（Tab 3）：多配置 + 当前配置 + 订阅徽标 */
class ConfigsFragment : Fragment() {

    private var _binding: FragmentConfigsBinding? = null
    private val binding get() = _binding!!

    private lateinit var profiles: ProfileStore
    private lateinit var controller: VntController
    private lateinit var adapter: ConfigAdapter

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentConfigsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val ctx = requireContext()
        profiles = ProfileStore.get(ctx)
        controller = VntController.get(ctx)

        adapter = ConfigAdapter(
            onClickEdit = { openEditor(it.id) },
            onClickDup = {
                val copy = profiles.duplicate(it.id)
                if (copy != null) {
                    Ui.toast(ctx, "已复制配置")
                    render()
                }
            },
            onClickDelete = { profile ->
                Confirm.show(
                    ctx,
                    "删除配置？",
                    "将删除配置「${profile.displayName()}」及其全部参数，此操作不可恢复。",
                    confirmText = "删除"
                ) {
                    profiles.delete(profile.id)
                    Ui.toast(ctx, "已删除配置")
                    render()
                }
            },
            onClickSetCurrent = { profile ->
                profiles.setCurrent(profile.id)
                val st = controller.snapshot.status
                val active = st == VntSnapshot.STATUS_RUNNING || st == VntSnapshot.STATUS_STARTING
                if (active) {
                    controller.restart(profile)
                    Ui.toast(ctx, "已设为当前配置，正在重启服务")
                } else {
                    Ui.toast(ctx, "已设为当前配置")
                }
                render()
            }
        )
        binding.rvConfigs.layoutManager = LinearLayoutManager(ctx)
        binding.rvConfigs.adapter = adapter
        binding.rvConfigs.itemAnimator = null
        binding.btnNew.setOnClickListener { openEditor(null) }
    }

    override fun onResume() {
        super.onResume()
        if (_binding != null) render()
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    fun refreshNow() {
        if (_binding != null) render()
    }

    private fun openEditor(id: String?) {
        val intent = Intent(requireContext(), ConfigEditorActivity::class.java)
        if (id != null) intent.putExtra(ConfigEditorActivity.EXTRA_ID, id)
        startActivity(intent)
    }

    private fun render() {
        val b = _binding ?: return
        val list = profiles.list()
        adapter.submit(list, profiles.currentId())
        if (list.isEmpty()) {
            b.rvConfigs.visibility = View.GONE
            b.empty.root.visibility = View.VISIBLE
            b.empty.ivEmpty.setImageResource(R.drawable.ic_sliders)
            b.empty.tvEmptyTitle.text = "还没有配置"
            b.empty.tvEmptySub.text = "点击上方「新建配置」创建第一个组网配置"
            b.empty.tvEmptySub.visibility = View.VISIBLE
        } else {
            b.empty.root.visibility = View.GONE
            b.rvConfigs.visibility = View.VISIBLE
        }
    }
}