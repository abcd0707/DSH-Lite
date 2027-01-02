package com.example.dshlite

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/**
 * DSH 对话的 App 侧客户端。
 *
 * 模型目录来自桥的 /v1/models（等价 DSH 的 models/catalog）。会话创建时把选中的
 * provider/model/effort 一起交给 DSH；模型切换走 /v1/sessions/{id}/model。
 * 事件流仍是 follow WebSocket，但桥已带上 reasoning、工具 arguments/meta/parts 和用量。
 */
object ChatController {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(ChatUiState())
    val state: StateFlow<ChatUiState> = _state
    private val _extensions = MutableStateFlow(ExtensionState())
    val extensions: StateFlow<ExtensionState> = _extensions

    private val jsonType = "application/json; charset=utf-8".toMediaType()
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()
    private val wsClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(10, TimeUnit.SECONDS)
        .build()

    private val lock = Any()
    private val wsLock = Any()
    private val nextId = AtomicLong(1)
    // AI 交付文件先缓存，等到 turn.finished 再一次性追加到对话末尾。
    private val pendingDeliverables = mutableListOf<ChatItem.Deliverable>()

    @Volatile private var currentReady: ReadyInfo? = null
    @Volatile private var sessionId: String? = null
    @Volatile private var connectJob: Job? = null
    @Volatile private var reconnectJob: Job? = null
    @Volatile private var reconnectAttempts: Int = 0
    @Volatile private var createRequestId: String? = null
    @Volatile private var wsGeneration: Int = 0
    @Volatile private var currentWs: WebSocket? = null
    private val modelSelectLock = Any()
    @Volatile private var pendingModelSelection: ModelSelection? = null
    @Volatile private var modelSelectJob: Job? = null

    private fun newId(): Long = nextId.getAndIncrement()

    // 不设有限次数：引擎健康时 WS 应持续尝试恢复，避免退避耗尽后永久掉线。
    private val maxReconnectAttempts = Int.MAX_VALUE

    /** 引擎就绪后调用；引擎端口/令牌变化会重置会话。 */
    fun attach(ready: ReadyInfo) {
        val changed = synchronized(lock) {
            if (currentReady?.port != ready.port || currentReady?.token != ready.token) {
                currentReady = ready
                true
            } else false
        }
        if (changed) {
            cancelAutoReconnect()
            closeWs()
            // husk-init 可能在后台重启 DSH；会话本身持久化在 rootfs 里。
            // 保留 sessionId 和已显示的消息，用新的端口/token 重新 follow 同一个会话。
            _state.update { s ->
                s.copy(
                    messages = interruptedMessages(s.messages),
                    running = false,
                    connected = false,
                    error = null,
                    retryStatus = null,
                    interactions = emptyList(),
                )
            }
            startConnect(ready, createNew = false)
            return
        }
        if (_state.value.connected) return
        if (connectJob?.isActive == true) return
        startConnect(ready, createNew = false)
    }

    fun engineUnavailable() {
        cancelAutoReconnect()
        connectJob?.cancel()
        connectJob = null
        closeWs()
        synchronized(lock) {
            currentReady = null
            sessionId = null
            createRequestId = null
        }
        _state.update { ChatUiState() }
    }

    fun reconnect() {
        val ready = currentReady ?: return
        cancelAutoReconnect()
        synchronized(lock) { createRequestId = null }
        startConnect(ready, createNew = false)
    }

    fun newSession() {
        val ready = currentReady ?: return
        if (_state.value.running) {
            _state.update { it.copy(error = "请先停止当前回复") }
            return
        }
        // DSH Go 的“新对话默认模型”独立于当前会话；/v1/models 的 default 就是它。
        val nextSelection = _state.value.catalog?.let { it.effectiveSelection(it.default) }
            ?: _state.value.selection
        cancelAutoReconnect()
        closeWs()
        synchronized(lock) {
            sessionId = null
            createRequestId = null
        }
        _state.update {
            it.copy(
                messages = emptyList(),
                running = false,
                connected = false,
                error = null,
                selection = nextSelection,
                sessionId = null,
                sessionTitle = null,
                permissionPreset = null,
                interactions = emptyList(),
            )
        }
        startConnect(ready, createNew = true)
    }

    /** 从会话列表切换到另一个已有会话。当前回复未结束时拒绝，避免丢事件。 */
    fun openSession(target: String) {
        val ready = currentReady ?: return
        if (target == sessionId) return
        if (_state.value.running) {
            _state.update { it.copy(error = "请先停止当前回复再切换会话") }
            return
        }
        cancelAutoReconnect()
        closeWs()
        synchronized(lock) {
            sessionId = target
            createRequestId = null
        }
        _state.update {
            it.copy(
                messages = emptyList(),
                running = false,
                connected = false,
                error = null,
                retryStatus = null,
                sessionId = target,
                sessionTitle = null,
                permissionPreset = null,
                interactions = emptyList(),
            )
        }
        startConnect(ready, createNew = false)
    }

    /** 切换当前会话的权限档位；完全权限只作为显式选择，不再默认写入。 */
    fun refreshExtensions() {
        val ready = currentReady ?: return
        _extensions.update { it.copy(loading = true) }
        scope.launch {
            try {
                val response = request(ready, "GET", "/v1/extensions", null)
                val json = response.json
                if (response.code == 200 && json != null) {
                    val plugins = mutableListOf<PluginItem>()
                    json.optJSONArray("plugins")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            val o = arr.optJSONObject(i) ?: continue
                            plugins += PluginItem(
                                id = o.optString("id"),
                                name = o.optString("name"),
                                description = o.optString("description"),
                                version = o.optString("version"),
                                enabled = o.optBoolean("enabled", true),
                                readOnly = o.optBoolean("readOnly", false),
                            )
                        }
                    }
                    val skills = mutableListOf<SkillItem>()
                    json.optJSONArray("skills")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            val o = arr.optJSONObject(i) ?: continue
                            skills += SkillItem(
                                name = o.optString("name"),
                                description = o.optString("description"),
                                source = o.optString("source"),
                                path = o.optString("path"),
                            )
                        }
                    }
                    val errors = mutableListOf<String>()
                    json.optJSONArray("errors")?.let { arr ->
                        for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let { errors += it }
                    }
                    _extensions.value = ExtensionState(plugins, skills, errors, false)
                } else {
                    _extensions.update { it.copy(loading = false, errors = listOf("读取失败：${response.code}")) }
                }
            } catch (t: Throwable) {
                _extensions.update { it.copy(loading = false, errors = listOf(t.message ?: "读取失败")) }
            }
        }
    }

    fun setPluginEnabled(id: String, enabled: Boolean, onDone: (String?) -> Unit) {
        val ready = currentReady ?: return onDone("引擎未就绪")
        scope.launch {
            try {
                val response = request(
                    ready,
                    "POST",
                    "/v1/extensions/plugin",
                    JSONObject().put("id", id).put("enabled", enabled),
                )
                if (response.code == 200) {
                    refreshExtensions()
                    onDone(null)
                } else {
                    onDone(response.json?.optString("error")?.takeIf { it.isNotBlank() } ?: "切换失败：${response.code}")
                }
            } catch (t: Throwable) {
                onDone(t.message)
            }
        }
    }

    fun setPermission(preset: String) {
        val ready = currentReady ?: return
        val sid = sessionId ?: return
        if (preset.isBlank()) return
        scope.launch {
            try {
                val response = request(
                    ready,
                    "POST",
                    "/v1/sessions/${URLEncoder.encode(sid, "UTF-8")}/permission",
                    JSONObject().put("preset", preset),
                )
                if (response.code == 200) {
                    val current = response.json?.optString("currentValue")
                        ?.takeIf { it.isNotBlank() && it != "null" } ?: preset
                    _state.update { it.copy(permissionPreset = current, error = null) }
                } else {
                    _state.update { it.copy(error = response.message()) }
                }
            } catch (t: Throwable) {
                _state.update { it.copy(error = "切换权限失败：${t.message ?: t.javaClass.simpleName}") }
            }
        }
    }

    fun answerApproval(interactionId: String, allow: Boolean) {
        submitInteraction(
            interactionId,
            JSONObject().put("outcome", if (allow) "allowed-once" else "rejected"),
        )
    }

    fun answerQuestion(interactionId: String, answers: List<QuestionAnswer>) {
        val array = JSONArray()
        for (answer in answers) {
            val item = JSONObject()
                .put("id", answer.id)
                .put("selected", JSONArray(answer.selected))
            if (!answer.custom.isNullOrBlank()) item.put("custom", answer.custom)
            array.put(item)
        }
        submitInteraction(interactionId, JSONObject().put("answers", array))
    }

    private fun submitInteraction(interactionId: String, fields: JSONObject) {
        val ready = currentReady ?: return
        val sid = sessionId ?: return
        scope.launch {
            try {
                val body = JSONObject().put("requestId", interactionId)
                val keys = fields.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    body.put(key, fields.get(key))
                }
                val response = request(
                    ready,
                    "POST",
                    "/v1/sessions/${URLEncoder.encode(sid, "UTF-8")}/interaction",
                    body,
                )
                if (response.code == 200) {
                    removeInteraction(interactionId)
                } else {
                    if (response.code == 404) removeInteraction(interactionId)
                    _state.update { it.copy(error = response.message()) }
                }
            } catch (t: Throwable) {
                _state.update { it.copy(error = "提交失败：${t.message ?: t.javaClass.simpleName}") }
            }
        }
    }

    /** 返回 true 表示请求已发出；用户消息通过 WebSocket 事件回来。 */
    fun send(text: String, attachments: List<AttachmentPayload> = emptyList()): Boolean {
        val ready = currentReady ?: return false
        val sid = sessionId ?: return false
        if (text.isBlank() && attachments.isEmpty()) return false
        if (_state.value.running) return false
        _state.update { it.copy(error = null) }
        // 发送消息走 HTTP，不依赖 WebSocket；WS 断开时发送同时拉起重连以恢复事件流。
        if (!_state.value.connected) {
            cancelAutoReconnect()
            reconnectAttempts = 0
            startConnect(ready, createNew = false)
        }
        val requestId = UUID.randomUUID().toString()
        scope.launch {
            try {
                val attachArray = JSONArray()
                for (item in attachments) {
                    attachArray.put(
                        JSONObject()
                            .put("name", item.name)
                            .put("mimeType", item.mimeType)
                            .put("data", item.base64),
                    )
                }
                val response = request(
                    ready,
                    "POST",
                    "/v1/sessions/${URLEncoder.encode(sid, "UTF-8")}/prompt",
                    JSONObject()
                        .put("text", text)
                        .put("attachments", attachArray)
                        .put("requestId", requestId),
                    attempts = 3,
                )
                if (response.code == 200) {
                    _state.update { it.copy(running = true) }
                } else {
                    _state.update { it.copy(error = response.message()) }
                }
            } catch (t: Throwable) {
                _state.update { it.copy(error = "发送失败：${t.message ?: t.javaClass.simpleName}") }
            }
        }
        return true
    }

    fun stop() {
        val ready = currentReady ?: return
        val sid = sessionId ?: return
        scope.launch {
            try {
                val response = request(
                    ready,
                    "POST",
                    "/v1/sessions/${URLEncoder.encode(sid, "UTF-8")}/cancel",
                    JSONObject(),
                )
                if (response.code != 200) {
                    _state.update { it.copy(error = response.message()) }
                    if (!_state.value.connected) stopLocally(error = response.message())
                } else if (!_state.value.connected) {
                    stopLocally(notice = "回复已停止")
                }
            } catch (t: Throwable) {
                val message = "停止失败：${t.message ?: t.javaClass.simpleName}"
                _state.update { it.copy(error = message) }
                if (!_state.value.connected) stopLocally(error = message)
            }
        }
    }

    fun clearError() {
        _state.update { it.copy(error = null) }
    }

    private fun interruptedMessages(messages: List<ChatItem>): List<ChatItem> = messages.map { item ->
        when {
            item is ChatItem.Assistant && item.streaming -> item.copy(streaming = false, interrupted = true)
            item is ChatItem.Tool && item.status == ToolStatus.RUNNING -> item.copy(status = ToolStatus.CANCELLED)
            else -> item
        }
    }

    /** 本地收尾一次正在进行的回复；用于停止接口成功但 WebSocket 已经断开的情况。 */
    private fun stopLocally(notice: String? = null, error: String? = null) {
        _state.update { s ->
            val list = interruptedMessages(s.messages).toMutableList()
            if (notice != null) list += ChatItem.Notice(newId(), notice, kind = "aborted")
            s.copy(
                messages = list,
                running = false,
                connected = if (error != null) false else s.connected,
                error = error,
                retryStatus = null,
                interactions = emptyList(),
            )
        }
    }

    /** WebSocket 断开时不能继续显示“正在生成”；立即把流和工具收尾并开始自动重连。 */
    private fun handleConnectionLost(message: String, autoReconnect: Boolean = true) {
        _state.update { s ->
            s.copy(
                messages = interruptedMessages(s.messages),
                running = false,
                connected = false,
                error = message,
                retryStatus = null,
                interactions = emptyList(),
            )
        }
        if (autoReconnect) scheduleAutoReconnect()
    }

    private fun cancelAutoReconnect() {
        reconnectJob?.cancel()
        reconnectJob = null
        reconnectAttempts = 0
    }

    private fun scheduleAutoReconnect() {
        if (reconnectJob?.isActive == true) return
        val ready = currentReady ?: return
        reconnectAttempts += 1
        val attempt = reconnectAttempts
        val waitMs = when (attempt) {
            1 -> 1000L
            2 -> 2000L
            3 -> 4000L
            4 -> 8000L
            5 -> 15000L
            else -> 30000L
        }
        _state.update {
            it.copy(error = if (attempt <= 2) "事件流断开，正在自动重连…" else null)
        }
        reconnectJob = scope.launch {
            delay(waitMs)
            reconnectJob = null
            val current = currentReady ?: return@launch
            if (current.port != ready.port || current.token != ready.token) return@launch
            // 引擎仍健康才重连，避免引擎已停时反复刷错误。
            if (!runCatching { request(current, "GET", "/v1/meta", null, attempts = 1).code == 200 }.getOrDefault(false)) return@launch
            startConnect(ready, createNew = false)
        }
    }

    /**
     * 选择当前会话的模型，并保存为新会话默认。
     *
     * 模型选择面板允许先点模型、马上再点思考深度；两个请求如果并发返回，
     * 先发的模型请求可能晚到并覆盖后发的思考深度。这里用单条队列按点击顺序
     * 提交，保证最后一次选择既落到当前会话，也落到默认设置。
     */
    fun selectModel(selection: ModelSelection) {
        val ready = currentReady ?: return
        _state.update { it.copy(error = null) }
        // 先乐观更新 UI：思考深度按钮马上显示新档位，不必等 HTTP/事件流返回。
        _state.update { s ->
            s.copy(
                selection = selection,
                catalog = s.catalog?.copy(default = selection),
            )
        }
        synchronized(modelSelectLock) {
            pendingModelSelection = selection
            if (modelSelectJob?.isActive == true) return
            modelSelectJob = scope.launch {
                while (true) {
                    val next = synchronized(modelSelectLock) {
                        val value = pendingModelSelection
                        pendingModelSelection = null
                        value
                    } ?: break
                    applyModelSelection(ready, next)
                }
            }
        }
    }

    private suspend fun applyModelSelection(ready: ReadyInfo, selection: ModelSelection) {
        val sid = sessionId
        try {
            val response = if (sid != null) {
                request(
                    ready,
                    "POST",
                    "/v1/sessions/${URLEncoder.encode(sid, "UTF-8")}/model",
                    selectionJson(selection),
                )
            } else {
                request(ready, "POST", "/v1/default-model", selectionJson(selection))
            }
            if (response.code != 200) {
                _state.update { it.copy(error = response.message()) }
                return
            }
            val selected = response.json?.optJSONObject("selected")
                ?.let { ModelSelection.fromJson(it) }
                ?: response.json?.optJSONObject("selection")?.let { ModelSelection.fromJson(it) }
                ?: selection
            _state.update { s ->
                s.copy(
                    selection = selected,
                    catalog = s.catalog?.copy(default = selected),
                    modelReady = true,
                )
            }
            if (sid != null) {
                // DSH 的 session/model 会尝试保存默认设置，但不同 profile 下
                // defaultSave 可能失败或跳过；再显式保存一次，确保思考深度
                // 跟模型一起成为新对话默认。
                val saved = request(ready, "POST", "/v1/default-model", selectionJson(selected))
                if (saved.code != 200) {
                    _state.update {
                        it.copy(
                            error = "已切换当前会话，但保存默认模型失败：${saved.message()}",
                            selection = selection,
                            catalog = it.catalog?.copy(default = selection),
                        )
                    }
                }
            }
        } catch (t: Throwable) {
            _state.update {
                it.copy(
                    error = "切换模型失败：${t.message ?: t.javaClass.simpleName}",
                    selection = selection,
                    catalog = it.catalog?.copy(default = selection),
                )
            }
        }
    }

    /** 模型渠道保存/删除后刷新目录；如果还没有会话且已有可用模型，会自动建会话连接。 */
    fun refreshCatalog() {
        val ready = currentReady ?: return
        scope.launch {
            try {
                val catalog = fetchModels(ready)
                val selected = catalog.effectiveSelection(_state.value.selection)
                _state.update {
                    it.copy(
                        catalog = catalog,
                        selection = selected,
                        modelReady = selected != null,
                    )
                }
                if (sessionId == null && selected != null) {
                    startConnect(ready, createNew = false)
                }
            } catch (t: Throwable) {
                _state.update { it.copy(error = "读取模型目录失败：${t.message ?: t.javaClass.simpleName}") }
            }
        }
    }

    private fun startConnect(ready: ReadyInfo, createNew: Boolean) {
        connectJob?.cancel()
        closeWs()
        if (createNew) {
            synchronized(lock) { sessionId = null }
            _state.update {
                it.copy(
                    messages = emptyList(),
                    running = false,
                    connected = false,
                    error = null,
                    sessionId = null,
                    sessionTitle = null,
                    permissionPreset = null,
                    interactions = emptyList(),
                )
            }
        } else {
            _state.update { it.copy(connected = false, error = null) }
        }
        connectJob = scope.launch {
            try {
                val catalog = fetchModels(ready)
                if (!coroutineContext.isActive) return@launch
                val selected = catalog.effectiveSelection(_state.value.selection)
                _state.update {
                    it.copy(
                        catalog = catalog,
                        selection = selected,
                        modelReady = selected != null,
                    )
                }
                if (selected == null) return@launch

                runCatching { fetchPermissionCatalog(ready) }.getOrNull()?.let { permissionCatalog ->
                    _state.update {
                        it.copy(
                            permissionCatalog = permissionCatalog,
                            permissionPreset = it.permissionPreset ?: permissionCatalog.defaultPreset,
                        )
                    }
                }

                // 重新打开 App 时，DSH 里已经有上次对话；默认恢复最近的非空主会话。
                // createNew=true 只用于用户明确点“新对话”的时候。
                if (!createNew) {
                    val restored = resolveSession(ready, sessionId)
                    synchronized(lock) { sessionId = restored }
                }
                val sid = sessionId ?: createSession(ready, selected)
                if (!coroutineContext.isActive) return@launch
                synchronized(lock) { sessionId = sid }
                _state.update { it.copy(sessionId = sid) }
                runCatching { fetchSessionPermission(ready, sid) }.getOrNull()?.let { permission ->
                    _state.update {
                        it.copy(
                            permissionCatalog = permission.catalog ?: it.permissionCatalog,
                            permissionPreset = permission.current ?: it.permissionPreset,
                        )
                    }
                }
                connectWs(ready, sid)
            } catch (t: Throwable) {
                if (coroutineContext.isActive) {
                    _state.update {
                        it.copy(
                            connected = false,
                            error = "连接引擎失败：${t.message ?: t.javaClass.simpleName}",
                        )
                    }
                    scheduleAutoReconnect()
                }
            }
        }
    }

    private fun fetchModels(ready: ReadyInfo): ModelCatalog {
        val response = request(ready, "GET", "/v1/models", null)
        if (response.code == 404) {
            throw IllegalStateException("旧引擎还没加载模型桥，请到设置里的运行环境停止后再启动一次")
        }
        if (response.code != 200) throw IllegalStateException(response.message())
        return ModelCatalog.parse(response.json ?: JSONObject())
    }

    private data class PermissionState(
        val current: String?,
        val catalog: PermissionCatalog?,
    )

    private fun parsePermissionCatalog(o: JSONObject): PermissionCatalog {
        val options = mutableListOf<PermissionOption>()
        val array = o.optJSONArray("options")
        if (array != null) {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val value = item.optString("value").trim()
                if (value.isEmpty()) continue
                options += PermissionOption(
                    value = value,
                    name = item.optString("name").takeIf { it.isNotBlank() } ?: value,
                    description = item.optString("description").takeIf { it.isNotBlank() && it != "null" },
                )
            }
        }
        return PermissionCatalog(
            options = options,
            defaultPreset = o.optString("defaultPreset").takeIf { it.isNotBlank() && it != "null" },
        )
    }

    private fun fetchPermissionCatalog(ready: ReadyInfo): PermissionCatalog? {
        val response = request(ready, "GET", "/v1/permissions", null)
        if (response.code != 200) return null
        return response.json?.let { parsePermissionCatalog(it) }
    }

    private fun fetchSessionPermission(ready: ReadyInfo, sid: String): PermissionState? {
        val response = request(
            ready,
            "GET",
            "/v1/sessions/${URLEncoder.encode(sid, "UTF-8")}/permission",
            null,
        )
        if (response.code != 200) return null
        val current = response.json?.optString("currentValue")
            ?.takeIf { it.isNotBlank() && it != "null" }
        val catalog = response.json?.optJSONObject("catalog")?.let { parsePermissionCatalog(it) }
        return PermissionState(current, catalog)
    }

    private data class SessionBrief(
        val id: String,
        val blank: Boolean,
        val parentId: String?,
        val cwd: String?,
        val updatedAt: Long,
    )

    /**
     * 优先保留当前会话；没有当前会话时选择最近的非空主会话。
     * 这样升级 APK、App 进程重启或引擎重启后都能回到用户刚才的对话，
     * 而不是每次都新建一个空白会话。用户点“新对话”时走 createNew=true，不会恢复。
     */
    private fun resolveSession(ready: ReadyInfo, requested: String?): String? {
        val items = try {
            fetchSessions(ready)
        } catch (_: Throwable) {
            return requested
        }
        if (requested != null && items.any { it.id == requested }) return requested
        val main = items.filter { !it.blank && it.parentId.isNullOrBlank() }
        val preferred = main.filter { it.cwd.isNullOrBlank() || it.cwd == "/root/work" }
        val candidates = preferred.ifEmpty { main }
        return candidates.maxByOrNull { it.updatedAt }?.id
    }

    private fun fetchSessions(ready: ReadyInfo): List<SessionBrief> {
        val response = request(ready, "GET", "/v1/sessions", null)
        if (response.code != 200) throw IllegalStateException(response.message())
        val array = response.json?.optJSONArray("items") ?: return emptyList()
        val archived = mutableSetOf<String>()
        val archivedArray = response.json?.optJSONArray("archivedSessionIds")
        if (archivedArray != null) {
            for (i in 0 until archivedArray.length()) {
                val id = archivedArray.optString(i)
                if (id.isNotBlank()) archived += id
            }
        }
        val result = mutableListOf<SessionBrief>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val id = item.optString("sessionId").ifBlank { item.optString("id") }
            if (id.isBlank()) continue
            if (id in archived) continue
            result += SessionBrief(
                id = id,
                blank = item.optBoolean("blank", false),
                parentId = item.optString("parentId").takeIf { it.isNotBlank() && it != "null" },
                cwd = item.optString("cwd").takeIf { it.isNotBlank() && it != "null" },
                updatedAt = item.optLong("updatedAt", 0L),
            )
        }
        return result
    }

    private fun createSession(ready: ReadyInfo, selection: ModelSelection): String {
        val requestId = createRequestId ?: UUID.randomUUID().toString().also { createRequestId = it }
        val response = request(
            ready,
            "POST",
            "/v1/sessions",
            JSONObject()
                .put("cwd", "/root/work")
                .put("clientRequestId", requestId)
                .put("provider", selection.provider)
                .put("model", selection.model)
                .apply {
                    if (selection.reasoningEffort != null) put("reasoningEffort", selection.reasoningEffort)
                },
        )
        if (response.code != 200) throw IllegalStateException(response.message())
        val sid = response.json?.optString("sessionId").orEmpty()
        if (sid.isEmpty()) throw IllegalStateException("会话创建未返回 sessionId")
        createRequestId = null
        return sid
    }

    private fun selectionJson(selection: ModelSelection): JSONObject =
        JSONObject().put("provider", selection.provider).put("model", selection.model).apply {
            if (selection.reasoningEffort != null) put("reasoningEffort", selection.reasoningEffort)
        }

    private fun connectWs(ready: ReadyInfo, sid: String) {
        val gen = synchronized(wsLock) {
            wsGeneration += 1
            wsGeneration
        }
        val old = synchronized(wsLock) { currentWs.also { currentWs = null } }
        old?.close(1000, "reconnect")

        val url = "ws://127.0.0.1:${ready.port}/v1/events?sessionId=${URLEncoder.encode(sid, "UTF-8")}"
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${ready.token}")
            .build()
        val listener = object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!isCurrent(gen)) return
                handleFrame(text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!isCurrent(gen)) return
                val code = response?.code
                val message = if (code != null) "连接断开（HTTP $code）" else "连接断开：${t.message ?: "未知错误"}"
                handleConnectionLost(message, autoReconnect = code != 401 && code != 403)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!isCurrent(gen)) return
                handleConnectionLost("与引擎的连接已断开")
            }
        }
        val ws = wsClient.newWebSocket(request, listener)
        synchronized(wsLock) {
            if (wsGeneration == gen) currentWs = ws else ws.close(1000, "stale")
        }
        scope.launch {
            delay(20000)
            if (isCurrent(gen) && !_state.value.connected) {
                closeWs()
                handleConnectionLost("连接超时，正在自动重连…")
            }
        }
    }

    private fun closeWs() {
        val old = synchronized(wsLock) {
            wsGeneration += 1
            currentWs.also { currentWs = null }
        }
        try {
            old?.close(1000, "reset")
        } catch (_: Throwable) {
            // ignore
        }
    }

    private fun isCurrent(gen: Int): Boolean = synchronized(wsLock) { gen == wsGeneration }

    private fun handleFrame(text: String) {
        val obj = try {
            JSONObject(text)
        } catch (_: Throwable) {
            return
        }
        when (obj.optString("type")) {
            "connected" -> {
                val sid = obj.optString("sessionId")
                _state.update {
                    it.copy(
                        error = null,
                        sessionId = sid.takeIf { value -> value.isNotBlank() } ?: it.sessionId,
                    )
                }
            }
            "snapshot.started" -> {
                synchronized(pendingDeliverables) { pendingDeliverables.clear() }
                _state.update {
                it.copy(
                    messages = emptyList(),
                    running = false,
                    connected = false,
                    error = null,
                    retryStatus = null,
                )
                }
            }
            "snapshot.finished" -> {
                cancelAutoReconnect()
                _state.update { it.copy(connected = true, error = null, retryStatus = null) }
            }
            "turn.started" -> _state.update { it.copy(running = true) }
            "turn.finished" -> _state.update { s ->
                val cleaned = s.messages
                    .filterNot { it is ChatItem.Assistant && it.streaming && it.text.isBlank() && it.reasoning.isBlank() }
                    .map { item ->
                        when {
                            item is ChatItem.Assistant && item.streaming -> item.copy(streaming = false)
                            item is ChatItem.Tool && item.status == ToolStatus.RUNNING -> item.copy(status = ToolStatus.CANCELLED)
                            else -> item
                        }
                    }
                // 交付文件在对话结束后统一显示在底部，避免在生成过程中插入打断阅读。
                val pending = synchronized(pendingDeliverables) {
                    val items = pendingDeliverables.toList()
                    pendingDeliverables.clear()
                    items
                }
                s.copy(
                    messages = cleaned + pending,
                    running = false,
                    retryStatus = null,
                    interactions = emptyList(),
                )
            }
            "user.message" -> {
                val textValue = obj.optString("text")
                if (textValue.isNotBlank()) append(ChatItem.User(newId(), textValue))
            }
            "assistant.start" -> {
                removeStreaming()
                _state.update { it.copy(retryStatus = null) }
                append(ChatItem.Assistant(newId(), "", streaming = true))
            }
            "assistant.delta" -> {
                val delta = obj.optString("text")
                if (delta.isNotEmpty()) appendTextDelta(delta)
            }
            "assistant.reasoning.delta" -> {
                val delta = obj.optString("text")
                if (delta.isNotEmpty()) appendReasoningDelta(delta)
            }
            "assistant.end" -> {
                val outcome = obj.optJSONObject("outcome")
                val kind = outcome?.optString("kind").orEmpty()
                val eventType = outcome?.optString("eventType").orEmpty()
                if (kind == "abandoned" || (kind == "committed" && eventType == "assistant/attempt")) {
                    removeStreaming()
                }
            }
            "assistant.message" -> {
                val finalText = obj.optString("text")
                val reasoning = obj.optString("reasoning")
                val usage = usageFromJson(obj.optJSONObject("usage"))
                val interrupted = obj.optBoolean("interrupted", false)
                val usageUpdate = buildContextUsage(usage, obj.optJSONObject("contextPressure"))
                _state.update { it.copy(retryStatus = null, contextUsage = usageUpdate ?: it.contextUsage) }
                if (finalText.isBlank() && reasoning.isBlank()) removeStreaming()
                else finalizeAssistant(finalText, reasoning, usage, interrupted)
            }
            "tool.call" -> append(
                ChatItem.Tool(
                    id = newId(),
                    callId = obj.optString("callId").takeIf { it.isNotEmpty() && it != "null" },
                    name = obj.optString("name").takeIf { it.isNotEmpty() } ?: "工具",
                    arguments = obj.optString("arguments"),
                    status = ToolStatus.RUNNING,
                    seq = obj.optLong("seq").takeIf { obj.has("seq") },
                    time = obj.optLong("time").takeIf { obj.has("time") },
                ),
            )
            "tool.result" -> {
                val callId = obj.optString("callId").takeIf { it.isNotEmpty() && it != "null" }
                val resultText = obj.optString("text")
                val isError = obj.optBoolean("isError", false)
                val error = obj.optJSONObject("error")
                val meta = obj.optJSONObject("meta")
                val parts = mutableListOf<JSONObject>()
                val array = obj.optJSONArray("parts")
                if (array != null) {
                    for (i in 0 until array.length()) array.optJSONObject(i)?.let { parts += it }
                }
                updateToolResult(
                    callId = callId,
                    resultText = resultText,
                    isError = isError,
                    error = error,
                    meta = meta,
                    parts = parts,
                    seq = obj.optLong("seq").takeIf { obj.has("seq") },
                    time = obj.optLong("time").takeIf { obj.has("time") },
                )
            }
            "model.changed" -> {
                val selected = ModelSelection.fromJson(obj.optJSONObject("selection"))
                if (selected != null) _state.update { it.copy(selection = selected, modelReady = true) }
            }
            "llm.retry" -> {
                val failure = obj.optJSONObject("failure")
                val code = failure?.optString("code").orEmpty()
                val message = failure?.optString("message").orEmpty()
                val retry = obj.optInt("retry", 0)
                val maxRetries = obj.optInt("maxRetries", 0)
                val mode = obj.optString("mode")
                val text = buildString {
                    append("模型请求失败")
                    if (code.isNotBlank()) append("（").append(code).append("）")
                    if (message.isNotBlank() && message != "null") {
                        append("：").append(message.take(120))
                    }
                    if (mode == "normal" && maxRetries > 0) {
                        append("，正在自动重试 ").append(retry).append("/").append(maxRetries)
                    } else {
                        append("，正在自动重试（第 ").append(retry).append(" 次）")
                    }
                    append("…")
                }
                _state.update { it.copy(retryStatus = text) }
            }
            "permission.changed" -> {
                val preset = obj.optString("preset")
                if (preset.isNotBlank()) {
                    _state.update { it.copy(permissionPreset = preset) }
                }
            }
            "session.title" -> {
                val title = obj.optString("title")
                if (title.isNotBlank()) {
                    _state.update { it.copy(sessionTitle = title) }
                }
            }
            "deliverables.presented" -> {
                val files = obj.optJSONArray("files") ?: return
                val seq = obj.optLong("seq").takeIf { obj.has("seq") }
                for (i in 0 until files.length()) {
                    val file = files.optJSONObject(i) ?: continue
                    val path = file.optString("path")
                    if (path.isBlank()) continue
                    val item =
                        ChatItem.Deliverable(
                            id = newId(),
                            path = path,
                            description = file.optString("description").orEmpty(),
                            seq = seq,
                        )
                    synchronized(pendingDeliverables) { pendingDeliverables += item }
                }
            }
            "interaction.request" -> handleInteractionRequest(obj)
            "interaction.cancelled" -> {
                val id = obj.optString("id")
                if (id.isNotBlank()) removeInteraction(id)
            }
            "error" -> {
                val message = obj.optString("message")
                _state.update { it.copy(retryStatus = null) }
                if (message.isNotEmpty()) append(ChatItem.Notice(newId(), message))
            }
        }
    }

    private fun append(item: ChatItem) {
        _state.update { it.copy(messages = it.messages + item) }
    }

    fun appendNotice(message: String) {
        if (message.isNotBlank()) append(ChatItem.Notice(newId(), message))
    }

    private fun buildContextUsage(usage: TokenUsage?, pressure: JSONObject?): ContextUsage? {
        if (usage == null && pressure == null) return null
        val input = usage?.inputTokens ?: 0
        val output = usage?.outputTokens ?: 0
        val pressureTokens = pressure?.optInt("pressureTokens", 0) ?: 0
        val window = pressure?.optInt("contextWindow", 0) ?: 0
        return ContextUsage(
            inputTokens = input,
            outputTokens = output,
            totalTokens = usage?.totalTokens ?: (input + output),
            pressureTokens = pressureTokens,
            contextWindow = window,
        )
    }

    private fun handleInteractionRequest(obj: JSONObject) {
        val id = obj.optString("id")
        if (id.isBlank()) return
        val session = obj.optString("sessionId")
        if (session.isNotBlank() && sessionId != null && session != sessionId) return
        val interaction = when (obj.optString("kind")) {
            "approval" -> {
                val toolName = obj.optString("toolName").takeIf { it.isNotBlank() && it != "null" } ?: "工具"
                val display = localizedText(obj.optJSONObject("displayReason"))
                val reason = obj.optString("reason").takeIf { it.isNotBlank() && it != "null" }
                val title = display ?: reason ?: "工具 $toolName 请求执行权限"
                val detail = if (!display.isNullOrBlank() && reason != null && reason != display) reason else null
                ChatInteraction.Approval(
                    id = id,
                    toolName = toolName,
                    callId = obj.optString("callId").takeIf { it.isNotBlank() && it != "null" },
                    title = title,
                    detail = detail,
                )
            }
            "question" -> {
                val questions = mutableListOf<QuestionItem>()
                val array = obj.optJSONArray("questions")
                if (array != null) {
                    for (i in 0 until array.length()) {
                        val q = array.optJSONObject(i) ?: continue
                        val qid = q.optString("id")
                        if (qid.isBlank()) continue
                        val options = mutableListOf<QuestionOption>()
                        val optionArray = q.optJSONArray("options")
                        if (optionArray != null) {
                            for (j in 0 until optionArray.length()) {
                                val option = optionArray.optJSONObject(j) ?: continue
                                val label = option.optString("label")
                                if (label.isBlank()) continue
                                options += QuestionOption(
                                    label = label,
                                    description = option.optString("description")
                                        .takeIf { it.isNotBlank() && it != "null" },
                                )
                            }
                        }
                        questions += QuestionItem(
                            id = qid,
                            question = q.optString("question").ifBlank { "请回答这个问题" },
                            detail = q.optString("detail").takeIf { it.isNotBlank() && it != "null" },
                            header = q.optString("header").takeIf { it.isNotBlank() && it != "null" },
                            options = options,
                            multiSelect = q.optBoolean("multiSelect", false),
                            intentKind = q.optJSONObject("intent")?.optString("kind")
                                ?.takeIf { it.isNotBlank() && it != "null" },
                        )
                    }
                }
                if (questions.isEmpty()) null else ChatInteraction.Questions(
                    id = id,
                    questions = questions,
                    waitCallId = obj.optJSONObject("wait")?.optString("callId")
                        ?.takeIf { it.isNotBlank() && it != "null" },
                )
            }
            else -> null
        }
        if (interaction == null) return
        _state.update { s ->
            if (s.interactions.any { it.id == id }) s
            else s.copy(interactions = s.interactions + interaction)
        }
    }

    private fun removeInteraction(id: String) {
        _state.update { s ->
            if (s.interactions.none { it.id == id }) s
            else s.copy(interactions = s.interactions.filterNot { it.id == id })
        }
    }

    private fun localizedText(obj: JSONObject?): String? {
        if (obj == null) return null
        for (key in listOf("zh", "zh-CN", "zh-Hans", "en")) {
            val value = obj.optString(key)
            if (value.isNotBlank() && value != "null") return value
        }
        val keys = obj.keys()
        while (keys.hasNext()) {
            val value = obj.optString(keys.next())
            if (value.isNotBlank() && value != "null") return value
        }
        return null
    }

    private fun appendTextDelta(delta: String) {
        _state.update { s ->
            val index = s.messages.indexOfLast { it is ChatItem.Assistant && it.streaming }
            if (index < 0) {
                s.copy(messages = s.messages + ChatItem.Assistant(newId(), delta, streaming = true))
            } else {
                val list = s.messages.toMutableList()
                val item = list[index] as ChatItem.Assistant
                list[index] = item.copy(text = item.text + delta)
                s.copy(messages = list)
            }
        }
    }

    private fun appendReasoningDelta(delta: String) {
        _state.update { s ->
            val index = s.messages.indexOfLast { it is ChatItem.Assistant && it.streaming }
            if (index < 0) {
                s.copy(messages = s.messages + ChatItem.Assistant(newId(), "", reasoning = delta, streaming = true))
            } else {
                val list = s.messages.toMutableList()
                val item = list[index] as ChatItem.Assistant
                list[index] = item.copy(reasoning = item.reasoning + delta)
                s.copy(messages = list)
            }
        }
    }

    private fun removeStreaming() {
        _state.update { s ->
            s.copy(messages = s.messages.filterNot { it is ChatItem.Assistant && it.streaming })
        }
    }

    private fun finalizeAssistant(
        text: String,
        reasoning: String,
        usage: TokenUsage?,
        interrupted: Boolean,
    ) {
        _state.update { s ->
            val index = s.messages.indexOfLast { it is ChatItem.Assistant && it.streaming }
            if (index < 0) {
                s.copy(
                    messages = s.messages + ChatItem.Assistant(
                        id = newId(),
                        text = text,
                        reasoning = reasoning,
                        usage = usage,
                        interrupted = interrupted,
                    ),
                )
            } else {
                val list = s.messages.toMutableList()
                val item = list[index] as ChatItem.Assistant
                list[index] = item.copy(
                    text = text,
                    reasoning = reasoning,
                    streaming = false,
                    usage = usage,
                    interrupted = interrupted,
                )
                s.copy(messages = list)
            }
        }
    }

    private fun updateToolResult(
        callId: String?,
        resultText: String,
        isError: Boolean,
        error: JSONObject?,
        meta: JSONObject?,
        parts: List<JSONObject>,
        seq: Long?,
        time: Long?,
    ) {
        _state.update { s ->
            val index = s.messages.indexOfLast {
                it is ChatItem.Tool && it.status == ToolStatus.RUNNING &&
                    (callId == null || it.callId == callId)
            }
            if (index < 0) {
                s.copy(
                    messages = s.messages + ChatItem.Tool(
                        id = newId(),
                        callId = callId,
                        name = "工具结果",
                        arguments = "",
                        status = if (isError) ToolStatus.FAILED else ToolStatus.SUCCEEDED,
                        resultText = resultText,
                        error = error,
                        meta = meta,
                        parts = parts,
                        seq = seq,
                        resultTime = time,
                    ),
                )
            } else {
                val list = s.messages.toMutableList()
                val item = list[index] as ChatItem.Tool
                list[index] = item.copy(
                    status = if (isError) ToolStatus.FAILED else ToolStatus.SUCCEEDED,
                    resultText = resultText,
                    error = error,
                    meta = meta,
                    parts = parts,
                    resultTime = time,
                )
                s.copy(messages = list)
            }
        }
    }

    private data class HttpResult(val code: Int, val json: JSONObject?, val raw: String) {
        fun message(): String {
            val message = json?.optString("message").orEmpty()
            if (message.isNotEmpty()) return message
            val error = json?.optString("error").orEmpty()
            if (error.isNotEmpty()) {
                return when (error) {
                    "bridge_not_ready" -> "运行时桥尚未就绪"
                    "missing_deepseek_key" -> "请先设置 DeepSeek API Key"
                    "empty_prompt" -> "不能发送空消息"
                    else -> error
                }
            }
            return raw.takeIf { it.isNotBlank() } ?: "HTTP $code"
        }
    }

    private fun isTransientStatus(code: Int): Boolean =
        code == 408 || code == 429 || code in 500..599

    /** 对网络错误和 5xx/429 做有限次退避重试；4xx 参数/权限错误立即返回。 */
    private fun request(
        ready: ReadyInfo,
        method: String,
        path: String,
        body: JSONObject?,
        attempts: Int = 3,
    ): HttpResult {
        var last: HttpResult? = null
        var lastError: IOException? = null
        val total = attempts.coerceAtLeast(1)
        for (attempt in 1..total) {
            try {
                val result = requestOnce(ready, method, path, body)
                last = result
                if (!isTransientStatus(result.code) || attempt == total) return result
            } catch (t: IOException) {
                lastError = t
                if (attempt == total) throw t
            }
            Thread.sleep((500L * attempt).coerceAtMost(2000L))
        }
        return last ?: throw (lastError ?: IOException("request failed"))
    }

    private fun requestOnce(ready: ReadyInfo, method: String, path: String, body: JSONObject?): HttpResult {
        val builder = Request.Builder()
            .url("http://127.0.0.1:${ready.port}$path")
            .header("Authorization", "Bearer ${ready.token}")
        if (method == "GET") {
            builder.get()
        } else {
            builder.method(method, (body ?: JSONObject()).toString().toRequestBody(jsonType))
        }
        httpClient.newCall(builder.build()).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            val json = try {
                JSONObject(raw)
            } catch (_: Throwable) {
                null
            }
            return HttpResult(response.code, json, raw)
        }
    }
}
