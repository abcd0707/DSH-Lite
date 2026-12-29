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

    private val jsonType = "application/json; charset=utf-8".toMediaType()
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()
    private val wsClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private val lock = Any()
    private val wsLock = Any()
    private val nextId = AtomicLong(1)

    @Volatile private var currentReady: ReadyInfo? = null
    @Volatile private var sessionId: String? = null
    @Volatile private var connectJob: Job? = null
    @Volatile private var reconnectJob: Job? = null
    @Volatile private var reconnectAttempts: Int = 0
    @Volatile private var createRequestId: String? = null
    @Volatile private var wsGeneration: Int = 0
    @Volatile private var currentWs: WebSocket? = null

    private fun newId(): Long = nextId.getAndIncrement()

    private val maxReconnectAttempts = 6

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
            )
        }
        startConnect(ready, createNew = true)
    }

    /** 返回 true 表示请求已发出；用户消息通过 WebSocket 事件回来。 */
    fun send(text: String): Boolean {
        val ready = currentReady ?: return false
        val sid = sessionId ?: return false
        if (!_state.value.connected) return false
        _state.update { it.copy(error = null) }
        val requestId = UUID.randomUUID().toString()
        scope.launch {
            try {
                val response = request(
                    ready,
                    "POST",
                    "/v1/sessions/${URLEncoder.encode(sid, "UTF-8")}/prompt",
                    JSONObject()
                        .put("text", text)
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
        if (reconnectAttempts >= maxReconnectAttempts) {
            _state.update { it.copy(error = "连接断开，请点击重连") }
            return
        }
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
            it.copy(error = "连接断开，正在自动重连（$attempt/$maxReconnectAttempts）…")
        }
        reconnectJob = scope.launch {
            delay(waitMs)
            reconnectJob = null
            val current = currentReady ?: return@launch
            if (current.port != ready.port || current.token != ready.token) return@launch
            startConnect(ready, createNew = false)
        }
    }

    /** 选择当前会话的模型；DSH 会同时把它保存为新会话的默认模型。 */
    fun selectModel(selection: ModelSelection) {
        val ready = currentReady ?: return
        val sid = sessionId
        _state.update { it.copy(error = null) }
        scope.launch {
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
                if (response.code == 200) {
                    val selected = response.json?.optJSONObject("selected")
                        ?.let { ModelSelection.fromJson(it) }
                        ?: response.json?.optJSONObject("selection")?.let { ModelSelection.fromJson(it) }
                        ?: selection
                    _state.update { s ->
                        // selectModel 在 DSH 里会同时把当前模型保存为新会话默认。
                        s.copy(
                            selection = selected,
                            catalog = s.catalog?.copy(default = selected),
                            modelReady = true,
                        )
                    }
                } else {
                    _state.update { it.copy(error = response.message()) }
                }
            } catch (t: Throwable) {
                _state.update { it.copy(error = "切换模型失败：${t.message ?: t.javaClass.simpleName}") }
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

                // 重新打开 App 时，DSH 里已经有上次对话；默认恢复最近的非空主会话。
                // createNew=true 只用于用户明确点“新对话”的时候。
                if (!createNew) {
                    val restored = resolveSession(ready, sessionId)
                    synchronized(lock) { sessionId = restored }
                }
                val sid = sessionId ?: createSession(ready, selected)
                if (!coroutineContext.isActive) return@launch
                synchronized(lock) { sessionId = sid }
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
        val result = mutableListOf<SessionBrief>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val id = item.optString("sessionId").ifBlank { item.optString("id") }
            if (id.isBlank()) continue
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
            delay(12000)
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
            "connected" -> _state.update { it.copy(error = null) }
            "snapshot.started" -> _state.update {
                it.copy(
                    messages = emptyList(),
                    running = false,
                    connected = false,
                    error = null,
                    retryStatus = null,
                )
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
                s.copy(messages = cleaned, running = false, retryStatus = null)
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
                _state.update { it.copy(retryStatus = null) }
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
