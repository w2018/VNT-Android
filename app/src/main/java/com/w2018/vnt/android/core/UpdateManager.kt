package com.w2018.vnt.android.core

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

data class UpdateInfo(
    val tagName: String,
    val version: String,
    val notes: String,
    val htmlUrl: String,
    val apkUrl: String?,
    val apkName: String?,
    val apkSize: Long,
    val publishedAt: String
)

/** 一条 Release 说明 */
data class ReleaseNote(val cat: String, val text: String)

enum class UpdateState { IDLE, CHECKING, AVAILABLE, DOWNLOADING, DOWNLOADED, LATEST, ERROR }

/**
 * 更新中心（应用内单例）：
 * - 启动后后台异步调用 GitHub Releases API（releases/latest）比对版本
 * - 状态机：IDLE → CHECKING → AVAILABLE / LATEST / ERROR；AVAILABLE → DOWNLOADING → DOWNLOADED
 * - 下载走系统 DownloadManager（应用专属外部目录），轮询进度并通知监听者
 * - 下载完成后用 FileProvider 拉起系统安装器
 */
class UpdateManager private constructor(context: Context) {
    private val app = context.applicationContext
    private val prefs: SharedPreferences = app.getSharedPreferences("vnt_update", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val dm = app.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    private val listeners = CopyOnWriteArrayList<Listener>()

    interface Listener {
        fun onUpdateStateChanged() {}
    }

    @Volatile
    var state: UpdateState = UpdateState.IDLE
        private set
    @Volatile
    var info: UpdateInfo? = null
        private set
    @Volatile
    var error: String? = null
        private set

    var downloaded: Long = 0L
        private set
    var total: Long = 0L
        private set
    var speed: Long = 0L
        private set
    var bannerDismissed: Boolean = false

    private var lastBytes: Long = 0L
    private var lastBytesAt: Long = 0L
    private var pollScheduled = false
    @Volatile
    private var downloadCandidates: List<String> = emptyList()
    @Volatile
    private var candidateIndex: Int = 0
    @Volatile
    private var candidateSwitchInProgress: Boolean = false
    @Volatile
    private var candidateLastProgressAt: Long = 0L
    @Volatile
    private var candidateLastProgressBytes: Long = 0L
    @Volatile
    private var downloadGeneration: Int = 0

    @Volatile
    private var downloadId: Long = prefs.getLong("dl_id", -1L)

    private val pollRunnable = object : Runnable {
        override fun run() {
            pollScheduled = false
            if (state != UpdateState.DOWNLOADING) return
            pollDownload()
            if (state == UpdateState.DOWNLOADING) schedulePoll()
        }
    }

    fun addListener(listener: Listener) {
        if (!listeners.contains(listener)) listeners.add(listener)
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    private fun notifyListeners() {
        for (l in listeners) {
            try {
                l.onUpdateStateChanged()
            } catch (_: Exception) {
            }
        }
    }

    private fun postNotify() {
        main.post { notifyListeners() }
    }

    val currentVersion: String
        get() = appVersionName(app)

    val hasNotice: Boolean
        get() = state == UpdateState.AVAILABLE || state == UpdateState.DOWNLOADING || state == UpdateState.DOWNLOADED

    val progress: Float
        get() {
            val t = if (total > 0) total else (info?.apkSize ?: 0L)
            return if (t > 0) (downloaded.toFloat() / t).coerceIn(0f, 1f) else 0f
        }

    fun noticeText(): String {
        val tag = info?.tagName ?: ""
        return when (state) {
            UpdateState.DOWNLOADING -> "正在下载新版本 $tag · ${(progress * 100).toInt()}%"
            UpdateState.DOWNLOADED -> "新版本 $tag 已下载，可安装"
            UpdateState.AVAILABLE -> "发现新版本 $tag"
            else -> ""
        }
    }

    /** 启动时后台静默检测（auto=true 失败不弹窗）；手动检测 auto=false */
    fun checkLatest(auto: Boolean) {
        if (state == UpdateState.CHECKING || state == UpdateState.DOWNLOADING) return
        if (state == UpdateState.DOWNLOADED) {
            postNotify()
            return
        }
        state = UpdateState.CHECKING
        error = null
        postNotify()
        io.execute {
            try {
                val text = httpGet(RELEASE_API)
                val o = JSONObject(text)
                val tag = o.optString("tag_name").ifBlank { o.optString("name") }
                val version = tag.trim().removePrefix("v").removePrefix("V")
                var apkUrl: String? = null
                var apkName: String? = null
                var apkSize = 0L
                val assets = o.optJSONArray("assets")
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val a = assets.optJSONObject(i) ?: continue
                        val n = a.optString("name")
                        if (n.endsWith(".apk", ignoreCase = true)) {
                            apkUrl = a.optString("browser_download_url")
                            apkName = n
                            apkSize = a.optLong("size")
                            break
                        }
                    }
                }
                val parsed = UpdateInfo(
                    tagName = tag.ifBlank { "v$version" },
                    version = version,
                    notes = o.optString("body"),
                    htmlUrl = o.optString("html_url"),
                    apkUrl = apkUrl,
                    apkName = apkName,
                    apkSize = apkSize,
                    publishedAt = o.optString("published_at").take(10)
                )
                info = parsed
                bannerDismissed = false
                if (isNewer(version, currentVersion)) {
                    val local = downloadedFile()
                    state = if (local != null && apkSize > 0 && local.length() == apkSize && downloadTag() == parsed.tagName) {
                        downloaded = local.length()
                        total = apkSize
                        UpdateState.DOWNLOADED
                    } else {
                        UpdateState.AVAILABLE
                    }
                } else {
                    state = UpdateState.LATEST
                }
            } catch (e: Exception) {
                if (auto) {
                    state = UpdateState.IDLE
                } else {
                    error = e.message ?: "检测更新失败"
                    state = UpdateState.ERROR
                }
            }
            postNotify()
        }
    }

    /** 对当前 Available 状态开始下载：代理前缀依次尝试，最后官方地址兜底 */
    fun startDownload() {
        val cur = info ?: return
        if (state != UpdateState.AVAILABLE && state != UpdateState.ERROR) return
        val official = cur.apkUrl
        if (official.isNullOrBlank()) {
            error = "该 Release 没有可下载的 APK 资源"
            notifyListeners()
            return
        }
        val generation = ++downloadGeneration
        downloadCandidates = buildDownloadCandidates(official)
        candidateIndex = 0
        candidateSwitchInProgress = false
        candidateLastProgressBytes = 0L
        candidateLastProgressAt = System.currentTimeMillis()
        state = UpdateState.DOWNLOADING
        error = null
        downloaded = 0L
        total = cur.apkSize
        speed = 0L
        lastBytes = 0L
        lastBytesAt = 0L
        postNotify()
        io.execute { startCandidate(0, generation) }
    }

    private fun buildDownloadCandidates(officialUrl: String): List<String> {
        val out = ArrayList<String>()
        for (prefix in PROXY_PREFIXES) {
            val normalized = if (prefix.endsWith("/")) prefix else "$prefix/"
            out.add(normalized + officialUrl)
        }
        out.add(officialUrl)
        return out
    }

    /** 启动指定候选地址的下载（IO 线程执行） */
    private fun startCandidate(index: Int, generation: Int) {
        if (generation != downloadGeneration || state != UpdateState.DOWNLOADING) return
        val cur = info ?: return
        val list = downloadCandidates
        if (index >= list.size) {
            failDownload("下载失败：代理与官方地址均不可用")
            return
        }
        try {
            val oldId = downloadId
            if (oldId > 0) {
                try {
                    dm.remove(oldId)
                } catch (_: Exception) {
                }
            }
            val name = safeFileName(cur)
            val dir = downloadDir()
            dir.mkdirs()
            val old = File(dir, name)
            if (old.exists()) {
                old.delete()
                if (old.exists()) {
                    try {
                        Thread.sleep(200)
                    } catch (_: InterruptedException) {
                    }
                    old.delete()
                }
            }
            val req = DownloadManager.Request(Uri.parse(list[index]))
                .setTitle("VNT ${cur.tagName}")
                .setDescription("正在下载更新安装包")
                .setMimeType("application/vnd.android.package-archive")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalFilesDir(app, Environment.DIRECTORY_DOWNLOADS, name)
                .setAllowedOverMetered(true)
                .setAllowedOverRoaming(true)
            val newId = dm.enqueue(req)
            if (generation != downloadGeneration || state != UpdateState.DOWNLOADING) {
                try {
                    dm.remove(newId)
                } catch (_: Exception) {
                }
                return
            }
            candidateIndex = index
            candidateLastProgressBytes = 0L
            candidateLastProgressAt = System.currentTimeMillis()
            downloadId = newId
            prefs.edit()
                .putLong("dl_id", newId)
                .putString("dl_tag", cur.tagName)
                .putString("dl_name", name)
                .putLong("dl_size", cur.apkSize)
                .apply()
            main.post {
                if (generation != downloadGeneration || state != UpdateState.DOWNLOADING) return@post
                candidateSwitchInProgress = false
                lastBytes = 0L
                lastBytesAt = 0L
                speed = 0L
                schedulePoll()
                notifyListeners()
            }
        } catch (e: Exception) {
            if (generation != downloadGeneration || state != UpdateState.DOWNLOADING) return
            val next = index + 1
            if (next < list.size) {
                startCandidate(next, generation)
            } else {
                failDownload(e.message ?: "下载启动失败")
            }
        }
    }

    /** 当前候选地址失败或超时后切换下一个；代理耗尽后由官方地址兜底 */
    private fun switchToNextCandidate(reason: String) {
        if (state != UpdateState.DOWNLOADING || candidateSwitchInProgress) return
        val list = downloadCandidates
        val next = candidateIndex + 1
        if (next >= list.size) {
            failDownload("下载失败：$reason；代理与官方地址均不可用")
            return
        }
        candidateSwitchInProgress = true
        candidateLastProgressBytes = 0L
        candidateLastProgressAt = System.currentTimeMillis()
        downloaded = 0L
        speed = 0L
        lastBytes = 0L
        lastBytesAt = 0L
        error = null
        notifyListeners()
        val generation = downloadGeneration
        io.execute { startCandidate(next, generation) }
    }

    private fun failDownload(message: String) {
        main.post {
            if (state != UpdateState.DOWNLOADING) return@post
            candidateSwitchInProgress = false
            speed = 0L
            downloaded = 0L
            error = message
            state = UpdateState.AVAILABLE
            notifyListeners()
        }
    }

    private fun schedulePoll() {
        if (pollScheduled) return
        pollScheduled = true
        main.postDelayed(pollRunnable, 350L)
    }

    private fun pollDownload() {
        if (candidateSwitchInProgress) return
        val id = downloadId
        if (id <= 0) return
        val q = DownloadManager.Query().setFilterById(id)
        try {
            dm.query(q)?.use { c ->
                if (!c.moveToFirst()) return
                val st = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                val bytes = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                val tot = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                if (tot > 0) total = tot
                val now = System.currentTimeMillis()
                if (bytes > candidateLastProgressBytes) {
                    candidateLastProgressBytes = bytes
                    candidateLastProgressAt = now
                }
                downloaded = bytes
                if (lastBytesAt > 0 && now > lastBytesAt) {
                    val delta = (bytes - lastBytes).coerceAtLeast(0L)
                    speed = delta * 1000L / (now - lastBytesAt)
                }
                lastBytes = bytes
                lastBytesAt = now
                when (st) {
                    DownloadManager.STATUS_SUCCESSFUL -> {
                        speed = 0L
                        val expected = info?.apkSize ?: 0L
                        val file = downloadedFile()
                        val actual = file?.length() ?: bytes
                        if (expected > 0 && actual != expected) {
                            switchToNextCandidate("下载文件大小校验失败（$actual/$expected）")
                        } else {
                            if (actual > 0) {
                                downloaded = actual
                                if (total <= 0) total = actual
                            } else if (total <= 0) {
                                total = bytes
                                downloaded = total
                            }
                            candidateSwitchInProgress = false
                            state = UpdateState.DOWNLOADED
                            notifyListeners()
                        }
                    }
                    DownloadManager.STATUS_FAILED -> {
                        speed = 0L
                        val reason = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                        switchToNextCandidate("下载失败（错误码 $reason）")
                    }
                    else -> {
                        // 代理地址 30 秒无有效进度则切换下一候选；最后一个官方地址交给系统下载器自身超时处理
                        if (candidateIndex < downloadCandidates.lastIndex &&
                            now - candidateLastProgressAt >= PROXY_TIMEOUT_MS
                        ) {
                            switchToNextCandidate("代理地址 30 秒无下载进度")
                        } else {
                            notifyListeners()
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    fun cancelDownload() {
        downloadGeneration++
        candidateSwitchInProgress = false
        downloadCandidates = emptyList()
        val id = downloadId
        if (id > 0) {
            try {
                dm.remove(id)
            } catch (_: Exception) {
            }
        }
        prefs.edit().putLong("dl_id", -1L).apply()
        downloadId = -1L
        val name = prefs.getString("dl_name", null)
        if (name != null) {
            val f = File(downloadDir(), name)
            if (f.exists()) f.delete()
        }
        downloaded = 0L
        speed = 0L
        if (state == UpdateState.DOWNLOADING) state = UpdateState.AVAILABLE
        notifyListeners()
    }

    /** 已下载完成的 APK 文件（存在且非空） */
    fun downloadedFile(): File? {
        val name = prefs.getString("dl_name", null) ?: return null
        val f = File(downloadDir(), name)
        return if (f.exists() && f.length() > 0) f else null
    }

    fun downloadTag(): String = prefs.getString("dl_tag", "") ?: ""

    fun downloadFileName(): String = prefs.getString("dl_name", "") ?: ""

    fun dismissBanner() {
        bannerDismissed = true
        notifyListeners()
    }

    private fun downloadDir(): File =
        app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: File(app.filesDir, "downloads")

    private fun safeFileName(info: UpdateInfo): String {
        val raw = info.apkName?.takeIf { it.isNotBlank() } ?: "vnt-${info.version}.apk"
        return raw.replace(Regex("[^A-Za-z0-9._-]"), "_")
    }

    companion object {
        const val RELEASE_API = "https://api.github.com/repos/w2018/VNT-Android/releases/latest"
        const val RELEASE_PAGE = "https://github.com/w2018/VNT-Android/releases/latest"
        const val APP_REPO = "https://github.com/w2018/VNT-Android"
        const val AUTHOR_URL = "https://github.com/w2018"
        const val VNT_REPO = "https://github.com/vnt-dev/vnt"
        const val VNT_CORE_VERSION = "2.0.13"
        private val PROXY_PREFIXES = listOf(
            "https://gh-proxy.org/",
            "https://v4.gh-proxy.org/"
        )
        private const val PROXY_TIMEOUT_MS = 30_000L

        @Volatile
        private var instance: UpdateManager? = null

        fun get(context: Context): UpdateManager {
            return instance ?: synchronized(this) {
                instance ?: UpdateManager(context).also { instance = it }
            }
        }

        fun appVersionName(context: Context): String {
            return try {
                val pm = context.packageManager
                pm.getPackageInfo(context.packageName, 0).versionName ?: "0.0.0"
            } catch (e: Exception) {
                "0.0.0"
            }
        }

        fun parseVersion(s: String): List<Int> {
            return s.trim().removePrefix("v").removePrefix("V")
                .split(Regex("[^0-9]+"))
                .filter { it.isNotEmpty() }
                .map { it.toIntOrNull() ?: 0 }
        }

        /** latest 是否比 current 新（按数字段逐段比较） */
        fun isNewer(latest: String, current: String): Boolean {
            val a = parseVersion(latest)
            val b = parseVersion(current)
            val n = maxOf(a.size, b.size)
            for (i in 0 until n) {
                val x = a.getOrElse(i) { 0 }
                val y = b.getOrElse(i) { 0 }
                if (x != y) return x > y
            }
            return false
        }

        /** 解析 GitHub Release Markdown 正文为条目列表（带 [新增]/[优化] 等分类标签） */
        fun parseReleaseNotes(body: String?): List<ReleaseNote> {
            if (body.isNullOrBlank()) return emptyList()
            val out = ArrayList<ReleaseNote>()
            val catRegex = Regex("^\\[([^\\]]{1,4})]\\s*")
            for (raw in body.lines()) {
                var line = raw.trim()
                if (line.isEmpty() || line.startsWith("#") || line.startsWith("版本：") || line.startsWith("版本:")) continue
                val m = Regex("^[-*•]\\s+").find(line)
                if (m == null) {
                    // 非列表行：跳过分隔线 / 引用块
                    if (line.startsWith("---") || line.startsWith(">")) continue
                    continue
                }
                line = line.substring(m.range.last + 1).trim()
                line = line.replace("**", "").replace("`", "")
                if (line.isEmpty()) continue
                var cat = ""
                val cm = catRegex.find(line)
                if (cm != null) {
                    cat = cm.groupValues[1]
                    line = line.substring(cm.range.last + 1).trim()
                }
                if (line.isEmpty()) continue
                out.add(ReleaseNote(cat, line))
            }
            return out
        }

        private fun httpGet(url: String): String {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            conn.requestMethod = "GET"
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", "VNT-Android")
            conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            try {
                val code = conn.responseCode
                if (code == 200) {
                    return conn.inputStream.bufferedReader().use { it.readText() }
                }
                when (code) {
                    404 -> throw IOException("仓库暂无 Release（HTTP 404）")
                    403, 429 -> throw IOException("GitHub API 请求受限（HTTP $code），请稍后再试")
                    else -> throw IOException("HTTP $code")
                }
            } finally {
                conn.disconnect()
            }
        }

        fun canInstallPackages(context: Context): Boolean =
            context.packageManager.canRequestPackageInstalls()

        fun openInstallPermission(context: Context) {
            try {
                val intent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
            } catch (_: Exception) {
            }
        }

        /** 使用 FileProvider 拉起系统安装器；未授权安装未知来源时跳到授权页并返回 false */
        fun installApk(context: Context, file: File): Boolean {
            if (!canInstallPackages(context)) {
                openInstallPermission(context)
                return false
            }
            return try {
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                true
            } catch (e: Exception) {
                false
            }
        }

        fun openUrl(context: Context, url: String) {
            try {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
            } catch (_: Exception) {
            }
        }
    }
}