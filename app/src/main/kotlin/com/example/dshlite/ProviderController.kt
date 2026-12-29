package com.example.dshlite

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class ProvidersUiState(
    val snapshot: ProvidersSnapshot? = null,
    val loading: Boolean = false,
    val error: String? = null,
)

/** DSH Go 风格“模型渠道”页面背后的数据操作。 */
object ProviderController {
    private val _state = MutableStateFlow(ProvidersUiState())
    val state: StateFlow<ProvidersUiState> = _state

    suspend fun refresh(ready: ReadyInfo, showLoading: Boolean = true) {
        if (showLoading) _state.update { it.copy(loading = true, error = null) }
        try {
            val snapshot = withContext(Dispatchers.IO) {
                val response = BridgeClient.get(ready, "/v1/providers")
                if (response.code != 200) throw IllegalStateException(response.message())
                ProvidersSnapshot.parse(response.json ?: JSONObject())
            }
            _state.update { it.copy(snapshot = snapshot, loading = false, error = null) }
        } catch (t: Throwable) {
            _state.update { it.copy(loading = false, error = t.message ?: "读取模型渠道失败") }
        }
    }

    suspend fun saveProvider(
        ready: ReadyInfo,
        id: String?,
        name: String,
        api: String,
        baseURL: String,
        apiKey: String,
        models: List<ProviderModelSpec>,
    ): ProviderItem = withContext(Dispatchers.IO) {
        val body = JSONObject()
            .put("name", name)
            .put("api", api)
            .put("baseURL", baseURL)
            .put("apiKey", apiKey)
            .put("models", JSONArray().apply { models.forEach { put(it.toJson()) } })
        if (!id.isNullOrBlank()) body.put("id", id)
        val response = BridgeClient.post(ready, "/v1/providers", body, attempts = if (id.isNullOrBlank()) 1 else 3)
        if (response.code != 200) throw IllegalStateException(response.message())
        val provider = response.json?.optJSONObject("provider")?.let { ProviderItem.fromJson(it) }
            ?: throw IllegalStateException("保存后没有返回提供商配置")
        refresh(ready, showLoading = false)
        provider
    }

    suspend fun deleteProvider(ready: ReadyInfo, id: String) = withContext(Dispatchers.IO) {
        val response = BridgeClient.post(ready, "/v1/providers/delete", JSONObject().put("id", id), attempts = 3)
        if (response.code != 200 && response.code != 404) throw IllegalStateException(response.message())
        refresh(ready, showLoading = false)
    }

    suspend fun discover(
        ready: ReadyInfo,
        provider: String?,
        baseURL: String?,
        api: String,
        apiKey: String,
    ): List<DiscoveredModel> = withContext(Dispatchers.IO) {
        val body = JSONObject().put("api", api)
        if (!provider.isNullOrBlank()) body.put("provider", provider)
        if (!baseURL.isNullOrBlank()) body.put("baseURL", baseURL)
        if (apiKey.isNotBlank()) body.put("apiKey", apiKey)
        val response = BridgeClient.post(ready, "/v1/providers/discover", body, attempts = 3)
        if (response.code != 200) throw IllegalStateException(response.message())
        val discoverError = response.json?.optString("error").orEmpty()
        if (discoverError.isNotBlank()) throw IllegalStateException(discoverError)
        val models = mutableListOf<DiscoveredModel>()
        val array = response.json?.optJSONArray("models")
        if (array != null) {
            for (i in 0 until array.length()) {
                val m = array.optJSONObject(i) ?: continue
                DiscoveredModel.fromJson(m)?.let { models += it }
            }
        }
        models
    }

    suspend fun saveDeepSeekKey(ready: ReadyInfo, key: String) = withContext(Dispatchers.IO) {
        val response = BridgeClient.post(
            ready,
            "/v1/settings/deepseek",
            JSONObject().put("apiKey", key.trim()),
            attempts = 3,
        )
        if (response.code != 200) throw IllegalStateException(response.message())
        refresh(ready, showLoading = false)
    }

    suspend fun loadCatalog(ready: ReadyInfo): ModelCatalog = withContext(Dispatchers.IO) {
        val response = BridgeClient.get(ready, "/v1/models")
        if (response.code != 200) throw IllegalStateException(response.message())
        ModelCatalog.parse(response.json ?: JSONObject())
    }

    suspend fun setDefaultModel(ready: ReadyInfo, selection: ModelSelection) = withContext(Dispatchers.IO) {
        val body = JSONObject().put("provider", selection.provider).put("model", selection.model)
        if (selection.reasoningEffort != null) body.put("reasoningEffort", selection.reasoningEffort)
        val response = BridgeClient.post(ready, "/v1/default-model", body, attempts = 3)
        if (response.code != 200) throw IllegalStateException(response.message())
    }
}
