package dev.mnemo.gateway.data

import java.net.HttpURLConnection
import java.net.URLEncoder
import java.net.URL
import org.json.JSONArray
import org.json.JSONObject

data class RemoteEvent(
    val id: String,
    val title: String,
    val summary: String,
    val startedAt: String,
    val people: List<String>,
    val topics: List<String>,
    val sourceChunkIds: List<String>,
)

data class MemoryAnswer(
    val answer: String,
    val citations: List<String>,
    val inference: Boolean,
    val degraded: Boolean,
)

data class RemoteTask(
    val id: String,
    val text: String,
    val dueAt: String?,
    val evidenceQuote: String,
    val state: String,
)

data class RemoteSummary(
    val period: String,
    val start: String,
    val end: String,
    val summary: String,
    val eventIds: List<String>,
)

class BackendMemoryClient(
    private val preferences: GatewayPreferences,
    private val secrets: SecretStore,
) {
    suspend fun events(query: String = ""): List<RemoteEvent> {
        val config = preferences.current()
        val token = secrets.memoryToken() ?: error("Kein Memory-Lesetoken gespeichert")
        val suffix = if (query.isBlank()) "?limit=100" else
            "?limit=100&q=${URLEncoder.encode(query, Charsets.UTF_8.name())}"
        val payload = request("GET", "${config.backendUrl}/v1/events$suffix", token)
        val array = JSONArray(payload)
        return (0 until array.length()).map { index ->
            val item = array.getJSONObject(index)
            RemoteEvent(
                id = item.getString("id"),
                title = item.optString("title", "Ereignis"),
                summary = item.optString("summary"),
                startedAt = item.optString("started_at"),
                people = item.optJSONArray("people").strings(),
                topics = item.optJSONArray("topics").strings(),
                sourceChunkIds = item.optJSONArray("source_chunk_ids").strings(),
            )
        }
    }

    suspend fun ask(question: String): MemoryAnswer {
        val config = preferences.current()
        val token = secrets.memoryToken() ?: error("Kein Memory-Lesetoken gespeichert")
        val payload = request(
            "POST",
            "${config.backendUrl}/v1/chat",
            token,
            JSONObject().put("question", question).toString(),
        )
        val json = JSONObject(payload)
        val citations = json.optJSONArray("citations")
        return MemoryAnswer(
            answer = json.getString("answer"),
            citations = (0 until (citations?.length() ?: 0)).map { index ->
                citations!!.getJSONObject(index).getString("event_id")
            },
            inference = json.optBoolean("inference"),
            degraded = json.optBoolean("degraded"),
        )
    }

    suspend fun tasks(): List<RemoteTask> {
        val config = preferences.current()
        val token = secrets.memoryToken() ?: error("Kein Memory-Lesetoken gespeichert")
        val array = JSONArray(request("GET", "${config.backendUrl}/v1/tasks?state=open", token))
        return (0 until array.length()).map { index ->
            val item = array.getJSONObject(index)
            RemoteTask(
                id = item.getString("id"),
                text = item.getString("text"),
                dueAt = item.optString("due_at").takeUnless { it.isBlank() || it == "null" },
                evidenceQuote = item.optString("evidence_quote"),
                state = item.optString("state", "open"),
            )
        }
    }

    suspend fun summary(period: String): RemoteSummary {
        require(period == "day" || period == "week")
        val config = preferences.current()
        val token = secrets.memoryToken() ?: error("Kein Memory-Lesetoken gespeichert")
        val item = JSONObject(
            request("GET", "${config.backendUrl}/v1/summaries/$period", token),
        )
        return RemoteSummary(
            period = item.getString("period"),
            start = item.getString("start"),
            end = item.getString("end"),
            summary = item.getString("summary"),
            eventIds = item.optJSONArray("event_ids").strings(),
        )
    }

    suspend fun completeTask(taskId: String) {
        val config = preferences.current()
        val token = secrets.memoryToken() ?: error("Kein Memory-Token gespeichert")
        request(
            "PATCH",
            "${config.backendUrl}/v1/tasks/${URLEncoder.encode(taskId, Charsets.UTF_8.name())}",
            token,
            JSONObject().put("state", "done").toString(),
        )
    }

    suspend fun deleteEvent(eventId: String) {
        val config = preferences.current()
        val token = secrets.memoryToken() ?: error("Kein Memory-Schreibtoken gespeichert")
        request(
            "DELETE",
            "${config.backendUrl}/v1/events/${URLEncoder.encode(eventId, Charsets.UTF_8.name())}",
            token,
        )
    }

    private fun request(method: String, url: String, token: String, body: String? = null): String {
        require(url.startsWith("https://", ignoreCase = true)) {
            "Das Backend muss über HTTPS erreichbar sein"
        }
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 15_000
            connection.readTimeout = 60_000
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty("Accept", "application/json")
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            check(code in 200..299) { "Backend antwortet mit HTTP $code: ${response.take(300)}" }
            return response
        } finally {
            connection.disconnect()
        }
    }

    private fun JSONArray?.strings(): List<String> {
        if (this == null) return emptyList()
        return (0 until length()).map { getString(it) }
    }
}
