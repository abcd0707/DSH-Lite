package com.example.dshlite

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

data class SessionRow(
    val id: String,
    val title: String,
    val updatedAt: Long,
    val running: Boolean = false,
    val archived: Boolean = false,
    val snippet: String? = null,
)

data class SessionListState(
    val items: List<SessionRow> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val query: String = "",
    val includeArchived: Boolean = false,
)

/** DSH 会话列表、搜索、重命名和归档。删除采用 DSH 官方归档语义，日志仍可恢复。 */
object SessionController {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(SessionListState())
    val state: StateFlow<SessionListState> = _state

    @Volatile
    private var job: Job? = null

    fun refresh(ready: ReadyInfo, query: String, includeArchived: Boolean) {
        val q = query.trim()
        job?.cancel()
        _state.update {
            it.copy(loading = true, error = null, query = q, includeArchived = includeArchived)
        }
        job = scope.launch {
            try {
                val listResult = BridgeClient.get(ready, "/v1/sessions")
                if (listResult.code != 200) throw IllegalStateException(listResult.message())
                val all = parseList(listResult.json ?: JSONObject())
                val snippets = if (q.isNotEmpty()) {
                    val searchResult = BridgeClient.get(
                        ready,
                        "/v1/sessions/search?q=${URLEncoder.encode(q, "UTF-8")}",
                    )
                    if (searchResult.code != 200) throw IllegalStateException(searchResult.message())
                    parseSearch(searchResult.json ?: JSONObject())
                } else emptyMap()
                val filtered = all.asSequence()
                    .filter { it.title.isNotBlank() }
                    .filter { if (q.isEmpty()) true else snippets.containsKey(it.id) }
                    .filter { includeArchived || !it.archived }
                    .map { row ->
                        if (q.isEmpty()) row else row.copy(snippet = snippets[row.id])
                    }
                    .sortedByDescending { it.updatedAt }
                    .toList()
                _state.update { it.copy(items = filtered, loading = false) }
            } catch (t: Throwable) {
                _state.update {
                    it.copy(loading = false, error = "读取会话失败：${t.message ?: t.javaClass.simpleName}")
                }
            }
        }
    }

    suspend fun rename(ready: ReadyInfo, id: String, title: String): String? {
        val result = withContext(Dispatchers.IO) {
            BridgeClient.post(
                ready,
                "/v1/sessions/${URLEncoder.encode(id, "UTF-8")}/rename",
                JSONObject().put("title", title),
                attempts = 3,
            )
        }
        return if (result.code == 200) null else result.message()
    }

    suspend fun archive(ready: ReadyInfo, id: String, restore: Boolean): String? {
        val result = withContext(Dispatchers.IO) {
            BridgeClient.post(
                ready,
                "/v1/sessions/${URLEncoder.encode(id, "UTF-8")}/" + if (restore) "unarchive" else "archive",
                JSONObject().apply { if (!restore) put("stopActivity", true) },
                attempts = 2,
            )
        }
        return if (result.code == 200) null else result.message()
    }

    private fun parseList(o: JSONObject): List<SessionRow> {
        val archived = mutableSetOf<String>()
        val archivedArray = o.optJSONArray("archivedSessionIds")
        if (archivedArray != null) {
            for (i in 0 until archivedArray.length()) {
                val id = archivedArray.optString(i)
                if (id.isNotBlank()) archived += id
            }
        }
        val items = o.optJSONArray("items") ?: return emptyList()
        val result = mutableListOf<SessionRow>()
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val id = item.optString("sessionId").ifBlank { item.optString("id") }
            if (id.isBlank()) continue
            val parent = item.optString("parentSessionId").ifBlank { item.optString("parentId") }
            if (parent.isNotBlank() && parent != "null") continue
            val blank = item.optBoolean("blank", false)
            if (blank) continue
            val projections = item.optJSONObject("projections")
            val values = projections?.optJSONObject("values")
            val title = item.optString("title")
                .ifBlank { item.optString("displayTitle") }
                .ifBlank {
                    when (val raw = values?.opt("title")) {
                        is String -> raw
                        is JSONObject -> raw.optString("title")
                        else -> ""
                    }
                }
                .ifBlank { "未命名会话" }
            result += SessionRow(
                id = id,
                title = title,
                updatedAt = item.optLong("updatedAt", 0L),
                running = item.optBoolean("running", false),
                archived = id in archived,
            )
        }
        return result
    }

    private fun parseSearch(o: JSONObject): Map<String, String> {
        val result = mutableMapOf<String, String>()
        val items: JSONArray = o.optJSONArray("items") ?: return result
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val id = item.optString("sessionId").ifBlank { item.optString("id") }
            if (id.isBlank()) continue
            val snippet = item.optString("snippet")
                .ifBlank { item.optString("text") }
                .takeIf { it.isNotBlank() && it != "null" }
            result[id] = snippet ?: ""
        }
        return result
    }
}
