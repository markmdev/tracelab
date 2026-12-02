package com.tracelab.engine.ai

import com.tracelab.engine.json.Json
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

class RelayTransport(private val baseUrl: String, private val model: String = DEFAULT_MODEL, private val timeoutMillis: Int = 19_000) : ModelTransport {
    override val label = "live via capped relay"

    override fun send(system: String, messages: List<ChatMessage>, maxTokens: Int): ModelReply {
        val started = System.nanoTime()
        val body = Json.write(
            linkedMapOf(
                "model" to model,
                "system" to system,
                "max_tokens" to maxTokens,
                "messages" to messages.map { linkedMapOf("role" to it.role, "content" to it.content) },
            ),
        )
        val conn = URI("$baseUrl/v1/repair").toURL().openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 3_000
            conn.readTimeout = timeoutMillis
            conn.doOutput = true
            conn.setRequestProperty("content-type", "application/json")
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw ProviderRefused("relay HTTP $code: ${text.take(300)}")
            val obj = Json.obj(text)
            return ModelReply(
                text = obj["text"] as String,
                model = obj["model"] as String,
                requestId = obj["request_id_masked"] as String,
                inputTokens = (obj["input_tokens"] as Number).toInt(),
                outputTokens = (obj["output_tokens"] as Number).toInt(),
                costUsd = (obj["cost_usd"] as Number).toDouble(),
                millis = (System.nanoTime() - started) / 1e6,
                stopReason = obj["stop_reason"] as? String ?: "unknown",
            )
        } catch (e: IOException) {
            throw ProviderRefused("relay unreachable: ${e.message}")
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        const val DEFAULT_MODEL = "claude-sonnet-5-5"
    }
}

class ReplayTransport(private val replies: List<ModelReply>) : ModelTransport {
    override val label = "recorded AI run"
    private var next = 0

    override fun send(system: String, messages: List<ChatMessage>, maxTokens: Int): ModelReply {
        if (next >= replies.size) throw ProviderRefused("recording has no more replies")
        return replies[next++]
    }
}
