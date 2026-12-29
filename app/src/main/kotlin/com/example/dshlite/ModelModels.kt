package com.example.dshlite

import org.json.JSONArray
import org.json.JSONObject

data class EffortInfo(
    val id: String,
    val name: String,
    val description: String? = null,
)

data class ModelEntry(
    val provider: String,
    val id: String,
    val name: String,
    val description: String? = null,
    val efforts: List<EffortInfo> = emptyList(),
    val defaultEffort: String? = null,
) {
    companion object {
        fun fromJson(provider: String, o: JSONObject): ModelEntry {
            val efforts = mutableListOf<EffortInfo>()
            val array = o.optJSONArray("efforts")
            if (array != null) {
                for (i in 0 until array.length()) {
                    val e = array.optJSONObject(i) ?: continue
                    val id = e.optString("id")
                    if (id.isBlank()) continue
                    efforts += EffortInfo(
                        id = id,
                        name = e.optString("name").ifBlank { id },
                        description = e.optString("description").takeIf { it.isNotBlank() },
                    )
                }
            }
            return ModelEntry(
                provider = provider,
                id = o.optString("id"),
                name = o.optString("name").ifBlank { o.optString("id") },
                description = o.optString("description").takeIf { it.isNotBlank() },
                efforts = efforts,
                defaultEffort = o.optString("defaultEffort").takeIf { it.isNotBlank() && it != "null" },
            )
        }
    }
}

data class ModelGroup(
    val id: String,
    val name: String,
    val models: List<ModelEntry>,
)

data class ModelFailure(
    val id: String,
    val name: String,
    val message: String,
)

data class ModelSelection(
    val provider: String,
    val model: String,
    val reasoningEffort: String? = null,
) {
    companion object {
        fun fromJson(o: JSONObject?): ModelSelection? {
            if (o == null) return null
            val provider = o.optString("provider")
            val model = o.optString("model")
            if (provider.isBlank() || model.isBlank()) return null
            return ModelSelection(
                provider = provider,
                model = model,
                reasoningEffort = o.optString("reasoningEffort").takeIf { it.isNotBlank() && it != "null" },
            )
        }
    }
}

data class ModelCatalog(
    val default: ModelSelection? = null,
    val routableProviders: List<String> = emptyList(),
    val groups: List<ModelGroup> = emptyList(),
    val failures: List<ModelFailure> = emptyList(),
) {
    fun find(selection: ModelSelection?): ModelEntry? {
        if (selection == null) return null
        return groups.firstOrNull { it.id == selection.provider }
            ?.models?.firstOrNull { it.id == selection.model }
    }

    fun providerName(provider: String): String =
        groups.firstOrNull { it.id == provider }?.name ?: provider

    fun label(selection: ModelSelection?): String {
        if (selection == null) return "未选择模型"
        val group = groups.firstOrNull { it.id == selection.provider }
        val model = group?.models?.firstOrNull { it.id == selection.model }
        val providerLabel = group?.name ?: selection.provider
        val modelLabel = model?.name ?: selection.model
        val effort = model?.efforts?.firstOrNull { it.id == selection.reasoningEffort }?.name
        return buildString {
            append(modelLabel)
            append(" · ")
            append(providerLabel)
            if (effort != null) {
                append(" · ")
                append(effort)
            }
        }
    }

    /** 优先用 DSH 默认选择；默认路由没配置时退回第一个可用模型。 */
    fun effectiveSelection(preferred: ModelSelection? = null): ModelSelection? {
        val candidates = listOfNotNull(preferred, default)
        for (candidate in candidates) {
            val model = find(candidate) ?: continue
            return ModelSelection(
                provider = candidate.provider,
                model = candidate.model,
                reasoningEffort = startingEffort(model, candidate.reasoningEffort),
            )
        }
        val first = groups.firstOrNull()?.models?.firstOrNull() ?: return null
        val group = groups.first { it.models.any { it.id == first.id && it.provider == first.provider } }
        return ModelSelection(
            provider = group.id,
            model = first.id,
            reasoningEffort = startingEffort(first, null),
        )
    }

    companion object {
        fun parse(o: JSONObject): ModelCatalog {
            val groups = mutableListOf<ModelGroup>()
            val groupArray = o.optJSONArray("groups")
            if (groupArray != null) {
                for (i in 0 until groupArray.length()) {
                    val g = groupArray.optJSONObject(i) ?: continue
                    val id = g.optString("id")
                    if (id.isBlank()) continue
                    val models = mutableListOf<ModelEntry>()
                    val modelArray = g.optJSONArray("models")
                    if (modelArray != null) {
                        for (j in 0 until modelArray.length()) {
                            val m = modelArray.optJSONObject(j) ?: continue
                            models += ModelEntry.fromJson(id, m)
                        }
                    }
                    groups += ModelGroup(
                        id = id,
                        name = g.optString("name").ifBlank { id },
                        models = models,
                    )
                }
            }
            val failures = mutableListOf<ModelFailure>()
            val failureArray = o.optJSONArray("failures")
            if (failureArray != null) {
                for (i in 0 until failureArray.length()) {
                    val f = failureArray.optJSONObject(i) ?: continue
                    failures += ModelFailure(
                        id = f.optString("id"),
                        name = f.optString("name").ifBlank { f.optString("id") },
                        message = f.optString("message"),
                    )
                }
            }
            val routable = mutableListOf<String>()
            val routableArray = o.optJSONArray("routableProviders")
            if (routableArray != null) {
                for (i in 0 until routableArray.length()) routable += routableArray.optString(i)
            }
            return ModelCatalog(
                default = ModelSelection.fromJson(o.optJSONObject("default")),
                routableProviders = routable,
                groups = groups,
                failures = failures,
            )
        }
    }
}

fun startingEffort(model: ModelEntry, preferred: String?): String? {
    if (preferred != null && model.efforts.any { it.id == preferred }) return preferred
    val valid = model.efforts.filterNot { it.id == "off" || it.id == "none" }
    if (model.defaultEffort != null && valid.any { it.id == model.defaultEffort }) return model.defaultEffort
    if (valid.any { it.id == "medium" }) return "medium"
    return valid.firstOrNull()?.id ?: model.efforts.firstOrNull()?.id
}

data class ProviderModelSpec(
    val id: String,
    val name: String,
    val contextWindow: Int? = null,
    val maxTokens: Int? = null,
    val input: List<String> = listOf("text", "image"),
    val raw: JSONObject = JSONObject(),
) {
    fun toJson(): JSONObject {
        val o = JSONObject(raw.toString())
        o.put("id", id)
        o.put("name", name)
        if (contextWindow != null && contextWindow > 0) o.put("contextWindow", contextWindow) else o.remove("contextWindow")
        if (maxTokens != null && maxTokens > 0) o.put("maxTokens", maxTokens) else o.remove("maxTokens")
        if (input.isNotEmpty()) o.put("input", JSONArray(input)) else o.remove("input")
        return o
    }

    companion object {
        fun fromJson(o: JSONObject): ProviderModelSpec? {
            val id = o.optString("id").trim()
            if (id.isEmpty()) return null
            val input = mutableListOf<String>()
            val array = o.optJSONArray("input")
            if (array != null) {
                for (i in 0 until array.length()) {
                    val s = array.optString(i)
                    if (s == "text" || s == "image") input += s
                }
            }
            return ProviderModelSpec(
                id = id,
                name = o.optString("name").ifBlank { id },
                contextWindow = if (o.has("contextWindow")) o.optInt("contextWindow").takeIf { it > 0 } else null,
                maxTokens = if (o.has("maxTokens")) o.optInt("maxTokens").takeIf { it > 0 } else null,
                input = input.ifEmpty { listOf("text", "image") },
                raw = o,
            )
        }
    }
}

data class DiscoveredModel(
    val id: String,
    val name: String,
    val contextWindow: Int? = null,
    val maxTokens: Int? = null,
    val input: List<String> = emptyList(),
) {
    fun toSpec(): ProviderModelSpec = ProviderModelSpec(
        id = id,
        name = name.ifBlank { id },
        contextWindow = contextWindow,
        maxTokens = maxTokens,
        input = input.ifEmpty { listOf("text", "image") },
        raw = JSONObject()
            .put("id", id)
            .put("name", name.ifBlank { id })
            .apply {
                if (contextWindow != null) put("contextWindow", contextWindow)
                if (maxTokens != null) put("maxTokens", maxTokens)
                if (input.isNotEmpty()) put("input", JSONArray(input))
            },
    )

    companion object {
        fun fromJson(o: JSONObject): DiscoveredModel? {
            val id = o.optString("id").trim()
            if (id.isEmpty()) return null
            val input = mutableListOf<String>()
            val array = o.optJSONArray("input") ?: o.optJSONArray("inputModalities")
            if (array != null) {
                for (i in 0 until array.length()) {
                    val s = array.optString(i)
                    if (s == "text" || s == "image") input += s
                }
            }
            return DiscoveredModel(
                id = id,
                name = o.optString("name").ifBlank { id },
                contextWindow = if (o.has("contextWindow")) o.optInt("contextWindow").takeIf { it > 0 } else null,
                maxTokens = if (o.has("maxTokens")) o.optInt("maxTokens").takeIf { it > 0 } else null,
                input = input,
            )
        }
    }
}

data class OfficialProviderInfo(
    val id: String,
    val provider: String,
    val name: String,
    val keyRef: String,
    val configured: Boolean,
)

data class ProviderItem(
    val id: String,
    val name: String,
    val api: String?,
    val baseURL: String?,
    val apiKeyEnv: String?,
    val keyConfigured: Boolean?,
    val active: Boolean,
    val editable: Boolean,
    val removable: Boolean,
    val health: String,
    val error: String?,
    val models: List<ProviderModelSpec>,
) {
    val protocolLabel: String
        get() = when (api) {
            "openai-completions" -> "OpenAI"
            "openai-responses" -> "Responses"
            "anthropic-messages" -> "Anthropic"
            "google-generative-ai" -> "Gemini"
            else -> api ?: "—"
        }

    val host: String
        get() = baseURL?.let { runCatching { java.net.URI(it).host }.getOrNull() } ?: baseURL ?: ""

    companion object {
        fun fromJson(o: JSONObject): ProviderItem? {
            val id = o.optString("id").trim()
            if (id.isEmpty()) return null
            val models = mutableListOf<ProviderModelSpec>()
            val array = o.optJSONArray("models")
            if (array != null) {
                for (i in 0 until array.length()) {
                    val m = array.optJSONObject(i) ?: continue
                    ProviderModelSpec.fromJson(m)?.let { models += it }
                }
            }
            return ProviderItem(
                id = id,
                name = o.optString("name").ifBlank { id },
                api = o.optString("api").takeIf { it.isNotBlank() && it != "null" },
                baseURL = o.optString("baseURL").takeIf { it.isNotBlank() && it != "null" },
                apiKeyEnv = o.optString("apiKeyEnv").takeIf { it.isNotBlank() && it != "null" },
                keyConfigured = if (o.has("keyConfigured") && !o.isNull("keyConfigured")) o.optBoolean("keyConfigured") else null,
                active = o.optBoolean("active", false),
                editable = o.optBoolean("editable", false),
                removable = o.optBoolean("removable", true),
                health = o.optString("health").ifBlank { "unknown" },
                error = o.optString("error").takeIf { it.isNotBlank() && it != "null" },
                models = models,
            )
        }
    }
}

data class ProviderCatalogEntry(
    val provider: String,
    val displayName: String,
    val settingsNs: String,
    val error: String? = null,
)

data class ProvidersSnapshot(
    val official: List<OfficialProviderInfo> = emptyList(),
    val providers: List<ProviderItem> = emptyList(),
    val catalog: List<ProviderCatalogEntry> = emptyList(),
    val revision: Int = 0,
    val writable: Boolean = true,
) {
    companion object {
        fun parse(o: JSONObject): ProvidersSnapshot {
            val official = mutableListOf<OfficialProviderInfo>()
            val officialArray = o.optJSONArray("official")
            if (officialArray != null) {
                for (i in 0 until officialArray.length()) {
                    val p = officialArray.optJSONObject(i) ?: continue
                    val id = p.optString("id").ifBlank { p.optString("provider") }
                    if (id.isEmpty()) continue
                    official += OfficialProviderInfo(
                        id = id,
                        provider = p.optString("provider").ifBlank { id },
                        name = p.optString("name").ifBlank { id },
                        keyRef = p.optString("keyRef").ifBlank { "DEEPSEEK_API_KEY" },
                        configured = p.optBoolean("configured", false),
                    )
                }
            }
            val providers = mutableListOf<ProviderItem>()
            val providerArray = o.optJSONArray("providers")
            if (providerArray != null) {
                for (i in 0 until providerArray.length()) {
                    val p = providerArray.optJSONObject(i) ?: continue
                    ProviderItem.fromJson(p)?.let { providers += it }
                }
            }
            val catalog = mutableListOf<ProviderCatalogEntry>()
            val catalogArray = o.optJSONArray("catalog")
            if (catalogArray != null) {
                for (i in 0 until catalogArray.length()) {
                    val c = catalogArray.optJSONObject(i) ?: continue
                    val id = c.optString("provider")
                    if (id.isEmpty()) continue
                    catalog += ProviderCatalogEntry(
                        provider = id,
                        displayName = c.optString("displayName").ifBlank { id },
                        settingsNs = c.optString("settingsNs"),
                        error = c.optString("error").takeIf { it.isNotBlank() && it != "null" },
                    )
                }
            }
            return ProvidersSnapshot(
                official = official,
                providers = providers,
                catalog = catalog,
                revision = o.optInt("revision", 0),
                writable = o.optBoolean("writable", true),
            )
        }
    }
}
