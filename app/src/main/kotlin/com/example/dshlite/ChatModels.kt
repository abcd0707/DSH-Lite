package com.example.dshlite

import org.json.JSONObject

enum class ToolStatus { RUNNING, SUCCEEDED, FAILED, CANCELLED }

data class TokenUsage(
    val inputTokens: Int = 0,
    val outputTokens: Int = 0,
    val totalTokens: Int = 0,
)

data class PermissionOption(
    val value: String,
    val name: String,
    val description: String? = null,
)

data class PermissionCatalog(
    val options: List<PermissionOption> = emptyList(),
    val defaultPreset: String? = null,
)

data class QuestionOption(
    val label: String,
    val description: String? = null,
)

data class QuestionItem(
    val id: String,
    val question: String,
    val detail: String? = null,
    val header: String? = null,
    val options: List<QuestionOption> = emptyList(),
    val multiSelect: Boolean = false,
    val intentKind: String? = null,
)

data class QuestionAnswer(
    val id: String,
    val selected: List<String> = emptyList(),
    val custom: String? = null,
)

sealed interface ChatInteraction {
    val id: String

    data class Approval(
        override val id: String,
        val toolName: String,
        val callId: String? = null,
        val title: String,
        val detail: String? = null,
    ) : ChatInteraction

    data class Questions(
        override val id: String,
        val questions: List<QuestionItem>,
        val waitCallId: String? = null,
    ) : ChatInteraction
}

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

    data class Deliverable(
        override val id: Long,
        val path: String,
        val description: String = "",
        val seq: Long? = null,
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
    val sessionId: String? = null,
    val sessionTitle: String? = null,
    val permissionCatalog: PermissionCatalog? = null,
    val permissionPreset: String? = null,
    val interactions: List<ChatInteraction> = emptyList(),
    val contextUsage: ContextUsage? = null,
)

data class ContextUsage(
    val inputTokens: Int = 0,
    val outputTokens: Int = 0,
    val totalTokens: Int = 0,
    val pressureTokens: Int = 0,
    val contextWindow: Int = 0,
)

data class PluginItem(
    val id: String,
    val name: String,
    val description: String = "",
    val version: String = "",
    val enabled: Boolean = true,
    val readOnly: Boolean = false,
)

data class SkillItem(
    val name: String,
    val description: String = "",
    val source: String = "",
    val path: String = "",
)

data class ExtensionState(
    val plugins: List<PluginItem> = emptyList(),
    val skills: List<SkillItem> = emptyList(),
    val errors: List<String> = emptyList(),
    val loading: Boolean = false,
)

data class AttachmentPayload(
    val name: String,
    val mimeType: String,
    val base64: String,
    val size: Long,
)

fun usageFromJson(o: JSONObject?): TokenUsage? {
    if (o == null) return null
    return TokenUsage(
        inputTokens = o.optInt("inputTokens", 0),
        outputTokens = o.optInt("outputTokens", 0),
        totalTokens = o.optInt("totalTokens", 0),
    )
}
