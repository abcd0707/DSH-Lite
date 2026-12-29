package com.example.dshlite

import org.json.JSONObject

enum class ToolStatus { RUNNING, SUCCEEDED, FAILED, CANCELLED }

data class TokenUsage(
    val inputTokens: Int = 0,
    val outputTokens: Int = 0,
    val totalTokens: Int = 0,
)

/** 聊天记录中的一条内容。id 用于 Compose LazyColumn 的稳定 key。 */
sealed interface ChatItem {
    val id: Long

    data class User(override val id: Long, val text: String) : ChatItem

    data class Assistant(
        override val id: Long,
        val text: String,
        val reasoning: String = "",
        val streaming: Boolean = false,
        val usage: TokenUsage? = null,
        val interrupted: Boolean = false,
    ) : ChatItem

    data class Tool(
        override val id: Long,
        val callId: String?,
        val name: String,
        val arguments: String,
        val status: ToolStatus = ToolStatus.RUNNING,
        val resultText: String = "",
        val error: JSONObject? = null,
        val meta: JSONObject? = null,
        val parts: List<JSONObject> = emptyList(),
        val seq: Long? = null,
        val time: Long? = null,
        val resultTime: Long? = null,
    ) : ChatItem

    data class Notice(
        override val id: Long,
        val text: String,
        val kind: String = "error",
    ) : ChatItem
}

data class ChatUiState(
    val messages: List<ChatItem> = emptyList(),
    val running: Boolean = false,
    val connected: Boolean = false,
    val catalog: ModelCatalog? = null,
    val selection: ModelSelection? = null,
    val modelReady: Boolean? = null,
    val error: String? = null,
    val retryStatus: String? = null,
)

fun usageFromJson(o: JSONObject?): TokenUsage? {
    if (o == null) return null
    return TokenUsage(
        inputTokens = o.optInt("inputTokens", 0),
        outputTokens = o.optInt("outputTokens", 0),
        totalTokens = o.optInt("totalTokens", 0),
    )
}
