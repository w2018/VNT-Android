package com.w2018.vnt.android.data

import android.content.Context
import android.content.SharedPreferences
import com.w2018.vnt.android.model.VntProfile
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** 多配置 + 当前配置 的持久化（UI 进程） */
class ProfileStore private constructor(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("vnt_profiles", Context.MODE_PRIVATE)

    private val profiles: MutableList<VntProfile> = ArrayList()
    private var currentId: String? = null

    init {
        load()
    }

    private fun load() {
        profiles.clear()
        val raw = prefs.getString("profiles", null)
        if (!raw.isNullOrBlank()) {
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    profiles.add(VntProfile.fromJson(o))
                }
            } catch (_: Exception) {
            }
        }
        currentId = prefs.getString("current_id", null)
        if (currentId != null && profiles.none { it.id == currentId }) currentId = null
        if (currentId == null && profiles.isNotEmpty()) currentId = profiles.first().id
    }

    private fun persist() {
        val arr = JSONArray()
        profiles.forEach { arr.put(it.toJson()) }
        prefs.edit()
            .putString("profiles", arr.toString())
            .putString("current_id", currentId)
            .apply()
    }

    @Synchronized
    fun list(): List<VntProfile> = profiles.map { VntProfile.fromJson(it.toJson()) }

    @Synchronized
    fun current(): VntProfile? {
        val id = currentId ?: return null
        return profiles.firstOrNull { it.id == id }?.let { VntProfile.fromJson(it.toJson()) }
    }

    @Synchronized
    fun currentId(): String? = currentId

    @Synchronized
    fun get(id: String): VntProfile? =
        profiles.firstOrNull { it.id == id }?.let { VntProfile.fromJson(it.toJson()) }

    @Synchronized
    fun save(profile: VntProfile) {
        if (profile.id.isBlank()) profile.id = UUID.randomUUID().toString()
        val idx = profiles.indexOfFirst { it.id == profile.id }
        if (idx >= 0) profiles[idx] = profile.copy()
        else profiles.add(profile.copy())
        if (currentId == null) currentId = profile.id
        persist()
    }

    @Synchronized
    fun delete(id: String) {
        profiles.removeAll { it.id == id }
        if (currentId == id) currentId = profiles.firstOrNull()?.id
        persist()
    }

    @Synchronized
    fun setCurrent(id: String) {
        if (profiles.any { it.id == id }) {
            currentId = id
            persist()
        }
    }

    @Synchronized
    fun duplicate(id: String): VntProfile? {
        val src = profiles.firstOrNull { it.id == id } ?: return null
        val copy = VntProfile.fromJson(src.toJson())
        copy.id = UUID.randomUUID().toString()
        copy.name = (src.displayName() + " 副本").take(40)
        copy.subscriptionInstanceId = ""
        profiles.add(copy)
        persist()
        return VntProfile.fromJson(copy.toJson())
    }

    companion object {
        @Volatile
        private var instance: ProfileStore? = null

        fun get(context: Context): ProfileStore {
            return instance ?: synchronized(this) {
                instance ?: ProfileStore(context).also { instance = it }
            }
        }
    }
}