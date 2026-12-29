package cn.qaiu.nfd.android

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Environment
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import cn.qaiu.nfd.android.daemon.AuthProvider
import cn.qaiu.nfd.android.daemon.DaemonException
import cn.qaiu.nfd.android.daemon.DaemonSettings
import cn.qaiu.nfd.android.daemon.Entry
import cn.qaiu.nfd.android.daemon.Health
import cn.qaiu.nfd.android.daemon.Listing
import cn.qaiu.nfd.android.daemon.Task
import cn.qaiu.nfd.android.daemon.TaskStatus
import cn.qaiu.nfd.android.daemon.webLoginClient
import cn.qaiu.nfd.android.history.HistoryItem
import cn.qaiu.nfd.android.runtime.ParserService
import cn.qaiu.nfd.android.termux.BootstrapService
import cn.qaiu.nfd.android.termux.DownloadFolders
import cn.qaiu.nfd.android.termux.TermuxBridge
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

sealed interface Connection {
    data object Checking : Connection
    data object TermuxMissing : Connection
    data class Offline(val reason: String) : Connection
    data object Unauthorized : Connection
    data class Online(val health: Health) : Connection
}

enum class Tab { BROWSE, TASKS, HISTORY, SETUP }

/** One level of the folder stack; listings are kept so going back is instant. */
data class Level(val title: String, val folder: Entry?, val listing: Listing)

data class UiState(
    val tab: Tab = Tab.BROWSE,
    val connection: Connection = Connection.Checking,
    val link: String = "",
    val password: String = "",
    val levels: List<Level> = emptyList(),
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val selected: Set<String> = emptySet(),
    val tasks: List<Task> = emptyList(),
    val settings: DaemonSettings? = null,
    val message: String? = null,
    val allowAppControl: Boolean = true,
    val useChinaMirror: Boolean = false,
    val history: List<HistoryItem> = emptyList(),
    /** Null until loaded from the daemon, which is where login data lives. */
    val auths: List<AuthProvider>? = null,
    /** User-facing download location, which may be a SAF folder rather than the daemon path. */
    val downloadFolderDisplay: String? = null,
    val downloadFolderSaf: Boolean = false,
) {
    val current: Level? get() = levels.lastOrNull()
    val activeTasks: Int get() = tasks.count { it.status.active }

    fun downloadLocation(fallback: DaemonSettings? = settings): String =
        downloadFolderDisplay?.takeIf { it.isNotBlank() } ?: fallback?.downloadDir.orEmpty()
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as NfdApp
    private val daemon = app.daemon
    private val mutable = MutableStateFlow(
        UiState(
            link = app.prefs.lastLink,
            useChinaMirror = app.prefs.useChinaMirror,
            history = app.history.items(),
            downloadFolderDisplay = app.prefs.downloadFolderPath.takeIf { it.isNotBlank() },
            downloadFolderSaf = app.prefs.downloadViaSaf,
        ),
    )
    private val publishAttempted = mutableSetOf<String>()
    private val publishFailedToast = mutableSetOf<String>()
    val state: StateFlow<UiState> = mutable.asStateFlow()

    /** Bumped on every new parse so late results from an older link are dropped. */
    private var generation = 0
    private var browseJob: Job? = null
    private var pollJob: Job? = null
    private var parseWhenReady = false
    /** The setup tab opens by itself once, the first time the daemon is unreachable. */
    private var setupShown = false

    fun onForeground() {
        if (pollJob?.isActive == true) return
        pollJob = viewModelScope.launch {
            var tick = 0
            while (isActive) {
                val online = mutable.value.connection is Connection.Online
                if (!online || tick % 10 == 0) {
                    checkConnection()
                }
                if (mutable.value.connection is Connection.Online) {
                    refreshTasks()
                }
                tick++
                val busy = mutable.value.activeTasks > 0 || mutable.value.tab == Tab.TASKS
                delay(if (mutable.value.connection is Connection.Online && busy) 1000 else 3000)
            }
        }
    }

    fun onBackground() {
        pollJob?.cancel()
        pollJob = null
    }

    fun select(tab: Tab) {
        mutable.update { it.copy(tab = tab) }
        if (tab == Tab.SETUP && mutable.value.connection is Connection.Online) loadAuths()
    }

    fun setLink(value: String) {
        parseWhenReady = false
        mutable.update { it.copy(link = value) }
        app.prefs.lastLink = value
    }

    fun setPassword(value: String) = mutable.update { it.copy(password = value) }

    fun consumeMessage() = mutable.update { it.copy(message = null) }

    fun toast(message: String) = mutable.update { it.copy(message = message) }

    /** Text shared from another app: pick the URL out of it and parse right away. */
    fun onSharedText(text: String) {
        val url = Regex("https?://[^\\s，。）】]+").find(text)?.value ?: text.trim()
        val password = Regex("(?:提取码|密码|访问码|pwd)[:：\\s]*([A-Za-z0-9]{3,8})").find(text)?.groupValues?.get(1)
        setLink(url)
        mutable.update { it.copy(tab = Tab.BROWSE, password = password.orEmpty()) }
        if (BuildConfig.EMBEDDED_RUNTIME && mutable.value.connection !is Connection.Online) {
            parseWhenReady = true
        } else {
            parse()
        }
    }

    fun parse() {
        val link = mutable.value.link.trim()
        if (link.isEmpty()) {
            toast("请先粘贴分享链接")
            return
        }
        val password = mutable.value.password.trim()
        val token = ++generation
        browseJob?.cancel()
        mutable.update { it.copy(levels = emptyList(), selected = emptySet(), loading = true) }
        browseJob = viewModelScope.launch {
            try {
                val listing = daemon.list(link, password, null)
                if (token != generation) return@launch
                record(HistoryItem.succeeded(link, password, listing))
                if (listing.entries.isEmpty()) {
                    mutable.update { it.copy(loading = false, message = "没有列出文件，可尝试「直接下载」单文件分享") }
                } else {
                    mutable.update { it.copy(loading = false, levels = listOf(Level(listing.panName.ifBlank { "根目录" }, null, listing))) }
                }
            } catch (ex: DaemonException) {
                if (token != generation) return@launch
                if (ex.kind == DaemonException.Kind.REJECTED) {
                    record(HistoryItem.failed(link, password, ex.message ?: "解析失败"))
                }
                fail(ex)
            }
        }
    }

    /** Next page of the current folder (Lanzou and a few others return folders 50 rows at a time). */
    fun loadMore() {
        val state = mutable.value
        val level = state.current ?: return
        if (!level.listing.hasMore || state.loading || state.loadingMore) return
        val token = generation
        val link = state.link.trim()
        val password = state.password.trim()
        mutable.update { it.copy(loadingMore = true) }
        viewModelScope.launch {
            try {
                val next = daemon.list(link, password, level.folder, level.listing.page + 1, level.listing.nextCursor)
                if (token != generation) return@launch
                val merged = level.listing.append(next)
                mutable.update { s ->
                    s.copy(loadingMore = false, levels = s.levels.map { if (it === level) it.copy(listing = merged) else it })
                }
                if (level.folder == null) {
                    val history = app.history.update(link, password, merged)
                    mutable.update { it.copy(history = history) }
                }
            } catch (ex: DaemonException) {
                mutable.update { it.copy(loadingMore = false) }
                if (token == generation) fail(ex)
            }
        }
    }

    fun reopen(item: HistoryItem) {
        setLink(item.link)
        mutable.update { it.copy(password = item.password, tab = Tab.BROWSE) }
        if (mutable.value.connection is Connection.Online) {
            parse()
        } else {
            toast("尚未连接 Termux 守护进程，连接后点「解析」")
        }
    }

    fun removeHistory(item: HistoryItem) = mutable.update { it.copy(history = app.history.remove(item)) }

    fun clearHistory() = mutable.update { it.copy(history = app.history.clear()) }

    private fun record(item: HistoryItem) = mutable.update { it.copy(history = app.history.record(item)) }

    fun openFolder(entry: Entry) {
        val state = mutable.value
        if (!entry.folder || state.loading) return
        val token = generation
        mutable.update { it.copy(loading = true) }
        browseJob = viewModelScope.launch {
            try {
                val listing = daemon.list(state.link.trim(), state.password, entry)
                if (token != generation) return@launch
                mutable.update { it.copy(loading = false, selected = emptySet(), levels = it.levels + Level(entry.fileName, entry, listing)) }
            } catch (ex: DaemonException) {
                if (token == generation) fail(ex)
            }
        }
    }

    /** Returns false when already at the root so the activity can handle system back. */
    fun back(): Boolean {
        val state = mutable.value
        if (state.loading) {
            browseJob?.cancel()
            generation++
            mutable.update { it.copy(loading = false) }
            return true
        }
        if (state.levels.size <= 1) return false
        mutable.update { it.copy(levels = it.levels.dropLast(1), selected = emptySet()) }
        return true
    }

    fun toggle(entry: Entry) = mutable.update {
        it.copy(selected = if (entry.key in it.selected) it.selected - entry.key else it.selected + entry.key)
    }

    fun selectAll() = mutable.update { state ->
        val files = state.current?.listing?.entries?.filterNot { it.folder }?.map { it.key }?.toSet().orEmpty()
        state.copy(selected = if (state.selected.containsAll(files)) emptySet() else files)
    }

    fun download(entries: List<Entry>) {
        val state = mutable.value
        if (entries.isEmpty()) return
        // Queue the rows with the parser that listed them: the user may have switched the setting
        // while this folder was open, and the rows only mean something to their own parser.
        // Folder rows are passed through: the daemon expands them into files under the same folders.
        val mode = state.levels.lastOrNull { level ->
            entries.any { row -> level.listing.entries.any { it.key == row.key } }
        }?.listing?.mode.orEmpty()
        launchAction {
            val before = state.tasks.map { it.id }.toSet()
            val tasks = daemon.downloadEntries(state.link.trim(), state.password, entries, mode)
            val added = tasks.count { it.id !in before }
            val folders = entries.count { it.folder }
            val text = "已加入 $added 个下载任务" + if (folders > 0) "（含 $folders 个文件夹，按原目录结构保存）" else ""
            mutable.update { it.copy(tasks = tasks, selected = emptySet(), message = text) }
        }
    }

    fun downloadSelected() {
        val state = mutable.value
        download(state.current?.listing?.entries.orEmpty().filter { it.key in state.selected })
    }

    fun downloadDirect() {
        val state = mutable.value
        if (state.link.isBlank()) {
            toast("请先粘贴分享链接")
            return
        }
        val link = state.link.trim()
        val password = state.password.trim()
        mutable.update { it.copy(loading = true) }
        viewModelScope.launch {
            try {
                val tasks = daemon.downloadDirect(link, password)
                val name = tasks.firstOrNull()?.fileName.orEmpty()
                record(
                    HistoryItem(
                        link = link, password = password, time = System.currentTimeMillis(), success = true,
                        title = name, fileCount = 1, sizeComplete = false, singleFile = true,
                    ),
                )
                mutable.update { it.copy(tasks = tasks, tab = Tab.TASKS, message = "已加入下载") }
            } catch (ex: DaemonException) {
                if (ex.kind == DaemonException.Kind.REJECTED) {
                    record(HistoryItem.failed(link, password, ex.message ?: "解析失败"))
                }
                fail(ex)
            } finally {
                mutable.update { it.copy(loading = false) }
            }
        }
    }

    fun pause(task: Task) = launchAction { mutable.update { it.copy(tasks = daemon.pause(task.id)) } }

    fun resume(task: Task) = launchAction { mutable.update { it.copy(tasks = daemon.resume(task.id)) } }

    fun remove(task: Task, deleteFile: Boolean) = launchAction {
        mutable.update { it.copy(tasks = daemon.remove(task.id, deleteFile)) }
    }

    fun pauseAll() = launchAction { mutable.update { it.copy(tasks = daemon.pauseAll()) } }

    fun resumeAll() = launchAction { mutable.update { it.copy(tasks = daemon.resumeAll()) } }

    fun clearFinished() = launchAction { mutable.update { it.copy(tasks = daemon.clearFinished()) } }

    fun exportDownload(task: Task, uri: Uri) = viewModelScope.launch {
        try {
            withContext(Dispatchers.IO) {
                File(task.destination).inputStream().use { source ->
                    val output = app.contentResolver.openOutputStream(uri, "wt")
                        ?: throw IOException("无法写入选择的位置")
                    output.use { source.copyTo(it) }
                }
            }
            toast("已导出 ${task.fileName}")
        } catch (ex: IOException) {
            toast("导出失败：${ex.message ?: task.fileName}")
        } catch (ex: SecurityException) {
            toast("无法写入选择的位置")
        }
    }

    fun updateSettings(maxConcurrent: Int, connections: Int) = launchAction {
        mutable.update { it.copy(settings = daemon.updateSettings(maxConcurrent, connections), message = "已保存") }
    }

    /** Hosted parser at 189.qaiu.top; [key] null keeps the stored key, blank clears it. */
    fun updateApiSettings(enabled: Boolean, key: String?) = launchAction {
        val settings = daemon.updateApiSettings(enabled, key)
        val message = when {
            !settings.apiMode -> "已切换为本机解析"
            settings.apiKeySet -> "在线解析已开启"
            else -> "请填写 API Key"
        }
        // Rows listed by the other parser cannot be downloaded by this one (their parserUrl means
        // something else); dropping them is safer than letting a tap queue a task that cannot work.
        val switched = settings.apiMode != (mutable.value.settings?.apiMode ?: false)
        mutable.update {
            it.copy(
                settings = settings,
                message = if (switched) "$message，已清空当前目录，请重新解析" else message,
                levels = if (switched) emptyList() else it.levels,
                selected = if (switched) emptySet() else it.selected,
            )
        }
    }

    /** [path] blank restores the default (Download/nfd once Termux has storage access). */
    fun setDownloadDir(path: String) = launchAction {
        val settings = daemon.setDownloadDir(path.trim())
        if (path.isBlank()) {
            clearPickedFolder()
            mutable.update {
                it.copy(
                    settings = settings,
                    downloadFolderDisplay = settings.downloadDir,
                    downloadFolderSaf = false,
                    message = "已恢复默认下载位置",
                )
            }
        } else {
            app.prefs.rememberDownloadFolder(app.prefs.downloadTreeUri, settings.downloadDir, viaSaf = false)
            mutable.update {
                it.copy(
                    settings = settings,
                    downloadFolderDisplay = settings.downloadDir,
                    downloadFolderSaf = false,
                    message = "新任务将保存到 ${settings.downloadDir}",
                )
            }
        }
    }

    fun resetDownloadFolder() = setDownloadDir("")

    fun onDownloadFolderPicked(uri: Uri) = launchAction {
        if (!DownloadFolders.persist(app, uri)) {
            toast("无法授权访问该文件夹，请重新选择")
            return@launchAction
        }
        @Suppress("DEPRECATION")
        val root = Environment.getExternalStorageDirectory().absolutePath
        val path = DownloadFolders.pathFromTree(uri, root)
        if (path != null) {
            try {
                val settings = daemon.setDownloadDir(path)
                replacePickedFolder(uri)
                app.prefs.rememberDownloadFolder(uri, settings.downloadDir, viaSaf = false)
                mutable.update {
                    it.copy(
                        settings = settings,
                        downloadFolderDisplay = settings.downloadDir,
                        downloadFolderSaf = false,
                        message = "新任务将保存到 ${settings.downloadDir}",
                    )
                }
                return@launchAction
            } catch (ex: DaemonException) {
                if (!(BuildConfig.EMBEDDED_RUNTIME && (ex.message ?: "").startsWith("无法写入"))) {
                    throw ex
                }
            }
        }
        if (BuildConfig.EMBEDDED_RUNTIME && DownloadFolders.canWrite(app, uri)) {
            val settings = daemon.setDownloadDir("")
            replacePickedFolder(uri)
            val label = path ?: "已选择的文件夹"
            app.prefs.rememberDownloadFolder(uri, label, viaSaf = true)
            mutable.update {
                it.copy(
                    settings = settings,
                    downloadFolderDisplay = label,
                    downloadFolderSaf = true,
                    message = "已选择 $label。受系统分区存储限制，文件会先下载到应用目录，完成后再保存到该文件夹。",
                )
            }
        } else {
            releaseIfUnused(uri)
            toast(
                if (path == null) "无法使用该位置：请选择手机内部存储中的文件夹"
                else "无法写入该位置，请另选一个文件夹或恢复默认",
            )
        }
    }

    fun openDownloadFolder(): Intent? {
        val tree = app.prefs.downloadTreeUri
        if (tree != null) {
            return DownloadFolders.openIntent(tree)
        }
        return null
    }

    private fun replacePickedFolder(uri: Uri) {
        val previous = app.prefs.downloadTreeUri
        if (previous != null && previous != uri) {
            DownloadFolders.release(app, previous)
        }
    }

    private fun clearPickedFolder() {
        app.prefs.downloadTreeUri?.let { DownloadFolders.release(app, it) }
        app.prefs.clearDownloadFolder()
    }

    private fun releaseIfUnused(uri: Uri) {
        if (app.prefs.downloadTreeUri != uri) {
            DownloadFolders.release(app, uri)
        }
    }

    fun loadAuths() = viewModelScope.launch {
        try {
            val auths = daemon.auths()
            mutable.update { it.copy(auths = auths) }
        } catch (ex: DaemonException) {
            // An older daemon has no /api/auths; the settings card explains that an update is needed.
            mutable.update { it.copy(auths = emptyList()) }
        }
    }

    fun saveAuth(type: String, fields: Map<String, String>) = launchAction {
        mutable.update { it.copy(auths = daemon.saveAuth(type, fields), message = "已保存登录信息") }
    }

    fun canSaveWebLogin(): Boolean = app.prefs.endpoint.localLoginEndpoint() != null

    fun saveWebLogin(type: String, field: String, credential: String, onResult: (Boolean) -> Unit) {
        val target = app.prefs.endpoint.localLoginEndpoint()
        if (target == null) {
            onResult(false)
            return
        }
        viewModelScope.launch {
            try {
                val auths = webLoginClient(target).saveAuth(type, mapOf(field to credential))
                mutable.update { it.copy(auths = auths, message = "已保存网页登录信息") }
                onResult(true)
            } catch (_: DaemonException) {
                onResult(false)
            }
        }
    }

    fun clearAuth(type: String) = launchAction {
        mutable.update { it.copy(auths = daemon.clearAuth(type), message = "已清除登录信息") }
    }

    fun setUseChinaMirror(value: Boolean) {
        app.prefs.useChinaMirror = value
        mutable.update { it.copy(useChinaMirror = value) }
    }

    fun saveEndpoint(host: String, port: Int, token: String) {
        app.prefs.host = host
        app.prefs.port = port
        if (token.isNotBlank()) app.prefs.token = token
        recheck()
    }

    fun regenerateToken() {
        app.prefs.regenerateToken()
        toast("已生成新令牌，请重新在 Termux 中运行安装命令或 nfd-termux token")
        recheck()
    }

    fun setAllowAppControl(value: Boolean) = mutable.update { it.copy(allowAppControl = value) }

    fun startBootstrap() = BootstrapService.start(getApplication())

    fun stopBootstrap() = BootstrapService.stop(getApplication())

    fun installCommand(): String? = BootstrapService.state.value?.let {
        BootstrapService.installCommand(it, app.prefs.token, app.prefs.port, mutable.value.allowAppControl, mutable.value.useChinaMirror)
    }

    fun tokenCommand(): String = "nfd-termux token ${app.prefs.token}"

    fun currentHost(): String = app.prefs.host

    fun currentPort(): Int = app.prefs.port

    fun currentToken(): String = app.prefs.token

    fun startDaemon() {
        if (BuildConfig.EMBEDDED_RUNTIME) {
            ParserService.start(app)
            recheck()
            return
        }
        val error = TermuxBridge.runDaemonCommand(getApplication(), "start")
        if (error != null) {
            toast(error + "。也可以在 Termux 中手动运行 nfd-termux start")
        } else {
            toast("已请求 Termux 启动守护进程…")
            viewModelScope.launch {
                repeat(20) {
                    delay(1500)
                    checkConnection()
                    if (mutable.value.connection is Connection.Online) return@launch
                }
            }
        }
    }

    fun stopDaemon() = launchAction {
        daemon.shutdown()
        mutable.update { it.copy(connection = Connection.Offline("守护进程已停止")) }
    }

    fun recheck() {
        mutable.update { it.copy(connection = Connection.Checking) }
        viewModelScope.launch { checkConnection() }
    }

    private suspend fun checkConnection() {
        val connection = try {
            val health = daemon.health()
            if (health.authorized) Connection.Online(health) else Connection.Unauthorized
        } catch (ex: DaemonException) {
            when {
                BuildConfig.EMBEDDED_RUNTIME -> {
                    val error = ParserService.error.value
                    if (error == null) Connection.Checking else Connection.Offline(error)
                }
                app.prefs.host == Prefs.DEFAULT_HOST && !TermuxBridge.installed(app) -> Connection.TermuxMissing
                ex.kind == DaemonException.Kind.UNAUTHORIZED -> Connection.Unauthorized
                else -> Connection.Offline(ex.message ?: "未连接")
            }
        }
        val wasOnline = mutable.value.connection is Connection.Online
        mutable.update { it.copy(connection = connection) }
        if (connection is Connection.Online) {
            if (parseWhenReady) {
                parseWhenReady = false
                mutable.update { it.copy(tab = Tab.BROWSE) }
                parse()
            }
            if (!wasOnline) {
                runCatching { daemon.settings() }.onSuccess { s -> mutable.update { it.copy(settings = s) } }
                if (mutable.value.tab == Tab.SETUP) loadAuths()
                if (BootstrapService.state.value?.bundleServed == true) {
                    BootstrapService.stop(getApplication())
                }
            }
        } else if (!setupShown && connection !is Connection.Checking) {
            setupShown = true
            mutable.update { it.copy(tab = Tab.SETUP) }
        }
    }

    private suspend fun refreshTasks() {
        try {
            val tasks = daemon.tasks()
            mutable.update { it.copy(tasks = tasks) }
            publishCompleted(tasks)
        } catch (ex: DaemonException) {
            if (ex.kind != DaemonException.Kind.REJECTED) checkConnection()
        }
    }

    private suspend fun publishCompleted(tasks: List<Task>) {
        if (!app.prefs.downloadViaSaf) return
        val tree = app.prefs.downloadTreeUri ?: return
        for (task in tasks) {
            if (task.status != TaskStatus.COMPLETED || task.destination.isBlank()) continue
            if (task.id in publishAttempted || app.prefs.wasPublished(task.id)) {
                publishAttempted += task.id
                continue
            }
            publishAttempted += task.id
            try {
                withContext(Dispatchers.IO) {
                    DownloadFolders.copyIntoTree(app, tree, File(task.destination), task.fileName, task.relativeDir)
                }
                app.prefs.markPublished(task.id)
                toast("已保存 ${task.fileName} 到所选文件夹")
            } catch (ex: IOException) {
                publishAttempted.remove(task.id)
                if (publishFailedToast.add(task.id)) {
                    toast("无法保存 ${task.fileName} 到所选文件夹，可使用「另存为」")
                }
            } catch (ex: SecurityException) {
                publishAttempted.remove(task.id)
                if (publishFailedToast.add(task.id)) {
                    toast("所选文件夹的访问授权已失效，请在设置里重新选择")
                }
            }
        }
    }

    private fun launchAction(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (ex: DaemonException) {
                fail(ex)
            }
        }
    }

    private fun fail(ex: DaemonException) {
        mutable.update { it.copy(loading = false, message = ex.message) }
        if (ex.kind != DaemonException.Kind.REJECTED) {
            viewModelScope.launch { checkConnection() }
        }
    }
}
