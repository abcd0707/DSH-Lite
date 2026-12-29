package com.example.dshlite

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** 与 preload /v1 通信的小工具；所有调用都是阻塞的，调用方放到 IO 线程。 */
object BridgeClient {
    private val jsonType = "application/json; charset=utf-8".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(65, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    data class HttpResult(val code: Int, val json: JSONObject?, val raw: String) {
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

    fun get(ready: ReadyInfo, path: String, attempts: Int = 3): HttpResult {
        val request = Request.Builder()
            .url("http://127.0.0.1:${ready.port}$path")
            .header("Authorization", "Bearer ${ready.token}")
            .get()
            .build()
        return executeWithRetry(request, attempts)
    }

    /**
     * attempts > 1 只用于幂等 POST（发现模型、保存 Key、设置默认模型、已有渠道编辑等）；
     * 新渠道创建默认不自动重试，避免响应丢失后重复建渠道。
     */
    fun post(ready: ReadyInfo, path: String, body: JSONObject, attempts: Int = 1): HttpResult {
        val request = Request.Builder()
            .url("http://127.0.0.1:${ready.port}$path")
            .header("Authorization", "Bearer ${ready.token}")
            .post(body.toString().toRequestBody(jsonType))
            .build()
        return executeWithRetry(request, attempts)
    }

    private fun executeWithRetry(request: Request, attempts: Int): HttpResult {
        var last: HttpResult? = null
        var lastError: IOException? = null
        val total = attempts.coerceAtLeast(1)
        for (attempt in 1..total) {
            try {
                val result = execute(request)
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

    private fun isTransientStatus(code: Int): Boolean =
        code == 408 || code == 429 || code in 500..599

    private fun execute(request: Request): HttpResult {
        client.newCall(request).execute().use { response ->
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
